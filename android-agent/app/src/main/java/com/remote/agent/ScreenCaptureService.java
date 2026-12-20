package com.remote.agent;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.DisplayMetrics;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class ScreenCaptureService extends Service {
    private static final String TAG = "NexusCapture";
    private static final String CHANNEL_ID = "nexus_agent_capture";
    private static final int NOTIFICATION_ID = 2001;
    private static final long MIN_FRAME_INTERVAL_MS = 150L;
    private static final String BACKEND_BASE_URL = "https://android-remote-control-webrtc.onrender.com";
    private static final String PREFS_NAME = "nexus_agent_prefs";
    private static volatile boolean running = false;

    private MediaProjection mediaProjection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread captureThread;
    private Handler captureHandler;
    private ExecutorService uploadExecutor;
    private BackendClient backendClient;
    private String activeRoomKey = "phone_1";
    private final AtomicBoolean uploading = new AtomicBoolean(false);
    private volatile long lastFrameUploadMs = 0L;
    private MediaProjection.Callback projectionCallback;

    public static boolean isRunning() {
        return running;
    }

    private String resolveRoomKey(Intent intent) {
        if (intent != null) {
            String fromIntent = intent.getStringExtra("ROOM_KEY");
            if (fromIntent != null && !fromIntent.trim().isEmpty()) {
                return fromIntent.trim();
            }
        }
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String savedRoom = prefs.getString("room_key", "");
        if (savedRoom != null && !savedRoom.trim().isEmpty()) {
            return savedRoom.trim();
        }
        String gmail = prefs.getString("gmail", "");
        String dev = prefs.getString("device_id", "phone_1");
        return MainActivity.buildRoomKey(gmail, dev);
    }

    private void ensureBackendClient(String roomKey) {
        if (backendClient == null || !roomKey.equals(activeRoomKey)) {
            if (backendClient != null) {
                backendClient.closeWebSocket();
            }
            activeRoomKey = roomKey;
            backendClient = new BackendClient(BACKEND_BASE_URL, activeRoomKey);
        }
        if (!backendClient.isWsConnected()) {
            backendClient.connectWebSocket();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureBackendClient(resolveRoomKey(null));
        uploadExecutor = Executors.newSingleThreadExecutor();
        ensureNotificationChannel();
        Log.d(TAG, "ScreenCaptureService onCreate for room=" + activeRoomKey);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        running = true;
        ensureBackendClient(resolveRoomKey(intent));
        Notification notification = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Throwable t) {
            Log.e(TAG, "startForeground failed", t);
        }

        if (intent != null) {
            int resultCode = intent.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED);
            Intent data = null;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    data = intent.getParcelableExtra("DATA", Intent.class);
                } else {
                    @SuppressWarnings("deprecation")
                    Intent legacyData = intent.getParcelableExtra("DATA");
                    data = legacyData;
                }
            } catch (Throwable t) {
                Log.e(TAG, "Failed to read DATA extra", t);
            }
            Log.d(TAG, "onStartCommand resultCode=" + resultCode + " hasData=" + (data != null) + " room=" + activeRoomKey);
            if (resultCode == Activity.RESULT_OK && data != null) {
                startProjection(resultCode, data);
            }
        }
        return START_STICKY;
    }

    private void startProjection(int resultCode, Intent data) {
        stopProjection();

        try {
            MediaProjectionManager mgr = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            if (mgr == null) {
                Log.e(TAG, "MediaProjectionManager is null");
                return;
            }
            mediaProjection = mgr.getMediaProjection(resultCode, data);
            if (mediaProjection == null) {
                Log.e(TAG, "getMediaProjection returned null");
                return;
            }

            captureThread = new HandlerThread("NexusScreenCapture");
            captureThread.start();
            captureHandler = new Handler(captureThread.getLooper());

            projectionCallback = new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    Log.w(TAG, "MediaProjection stopped by system");
                    stopProjection();
                }
            };
            mediaProjection.registerCallback(projectionCallback, captureHandler);

            DisplayMetrics dm = getResources().getDisplayMetrics();
            final int targetWidth = 360;
            final int targetHeight = Math.max(640, (int) ((dm.heightPixels * 1.0f / Math.max(1, dm.widthPixels)) * targetWidth));
            int densityDpi = dm.densityDpi > 0 ? dm.densityDpi : 240;

            imageReader = ImageReader.newInstance(targetWidth, targetHeight, PixelFormat.RGBA_8888, 2);
            imageReader.setOnImageAvailableListener(reader -> {
                Image image = null;
                try {
                    image = reader.acquireLatestImage();
                    if (image == null) return;

                    long now = System.currentTimeMillis();
                    if (now - lastFrameUploadMs < MIN_FRAME_INTERVAL_MS) {
                        return;
                    }

                    if (!uploading.compareAndSet(false, true)) {
                        return;
                    }
                    lastFrameUploadMs = now;

                    Image.Plane[] planes = image.getPlanes();
                    if (planes == null || planes.length == 0) {
                        uploading.set(false);
                        return;
                    }

                    Image.Plane plane = planes[0];
                    ByteBuffer buffer = plane.getBuffer();
                    buffer.rewind();

                    int pixelStride = plane.getPixelStride();
                    int rowStride = plane.getRowStride();
                    int rowPadding = Math.max(0, rowStride - pixelStride * targetWidth);
                    int paddedWidth = targetWidth + (pixelStride > 0 ? rowPadding / pixelStride : 0);

                    Bitmap rawBitmap = Bitmap.createBitmap(paddedWidth, targetHeight, Bitmap.Config.ARGB_8888);
                    rawBitmap.copyPixelsFromBuffer(buffer);

                    Bitmap cropped = Bitmap.createBitmap(rawBitmap, 0, 0, targetWidth, targetHeight);
                    if (cropped != rawBitmap) {
                        rawBitmap.recycle();
                    }

                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    cropped.compress(Bitmap.CompressFormat.JPEG, 55, baos);
                    cropped.recycle();
                    final byte[] jpegBytes = baos.toByteArray();

                    uploadExecutor.submit(() -> {
                        try {
                            ensureBackendClient(activeRoomKey);
                            boolean ok = backendClient.uploadFrame(jpegBytes);
                            Log.d(TAG, "Frame uploaded=" + ok + " bytes=" + jpegBytes.length + " room=" + activeRoomKey);
                        } catch (Exception ex) {
                            Log.e(TAG, "Upload error", ex);
                        } finally {
                            uploading.set(false);
                        }
                    });
                } catch (Throwable t) {
                    Log.e(TAG, "Frame capture error", t);
                    uploading.set(false);
                } finally {
                    if (image != null) {
                        image.close();
                    }
                }
            }, captureHandler);

            virtualDisplay = mediaProjection.createVirtualDisplay(
                    "NexusVirtualDisplay",
                    targetWidth,
                    targetHeight,
                    densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imageReader.getSurface(),
                    null,
                    captureHandler
            );
            Log.d(TAG, "VirtualDisplay created: " + targetWidth + "x" + targetHeight + " dpi=" + densityDpi + " vdNull=" + (virtualDisplay == null));
        } catch (Throwable t) {
            Log.e(TAG, "Failed to start projection", t);
        }
    }

    private void stopProjection() {
        if (virtualDisplay != null) {
            try { virtualDisplay.release(); } catch (Exception ignored) {}
            virtualDisplay = null;
        }
        if (imageReader != null) {
            try { imageReader.close(); } catch (Exception ignored) {}
            imageReader = null;
        }
        if (mediaProjection != null) {
            try {
                if (projectionCallback != null) {
                    mediaProjection.unregisterCallback(projectionCallback);
                }
                mediaProjection.stop();
            } catch (Exception ignored) {}
            mediaProjection = null;
        }
        if (captureThread != null) {
            try { captureThread.quitSafely(); } catch (Exception ignored) {}
            captureThread = null;
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        stopProjection();
        if (backendClient != null) {
            backendClient.closeWebSocket();
        }
        if (uploadExecutor != null) {
            uploadExecutor.shutdownNow();
        }
        super.onDestroy();
    }

    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Nexus Agent Screen Service",
                    NotificationManager.IMPORTANCE_LOW
            );
            NotificationManager mgr = getSystemService(NotificationManager.class);
            if (mgr != null) {
                mgr.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification() {
        Notification.Builder builder = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return builder
                .setContentTitle("Nexus Agent")
                .setContentText("Screen service ready (" + activeRoomKey + ")")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}