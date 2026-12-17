package com.remote.agent;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.widget.Button;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity {
    private static final int REQUEST_MEDIA_PROJECTION = 1001;
    private static final int REQUEST_RUNTIME_PERMS = 1002;
    private static final String BACKEND_BASE_URL = "https://android-remote-control-webrtc.onrender.com";
    private static final String DEVICE_ID = "ANDROID_AGENT_01";

    private BackendClient backendClient;
    private ScheduledExecutorService scheduler;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        backendClient = new BackendClient(BACKEND_BASE_URL, DEVICE_ID);
        backendClient.setCommandListener(raw -> {
            try {
                JSONObject envelope = new JSONObject(raw);
                if ("command".equalsIgnoreCase(envelope.optString("type", "")) && envelope.has("command")) {
                    JSONObject cmdObj = envelope.optJSONObject("command");
                    if (cmdObj != null) {
                        handleCommandJson(cmdObj.toString());
                        return;
                    }
                }
            } catch (Exception ignored) {
            }
            handleCommandJson(raw);
        });

        requestRuntimePermissionsIfNeeded();
        startAgentLoop();

        Button btnStart = new Button(this);
        btnStart.setText("Grant Remote Permissions & Activate");
        btnStart.setOnClickListener(v -> {
            requestAccessibilityPermission();
            requestScreenCapture();
        });
        setContentView(btnStart);
    }

    private void requestRuntimePermissionsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_RUNTIME_PERMS);
            }
        }
    }

    private void startAgentLoop() {
        if (scheduler != null && !scheduler.isShutdown()) return;
        scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.scheduleAtFixedRate(() -> {
            backendClient.connectWebSocket();
            boolean accReady = InputInjectorService.getInstance() != null;
            boolean capReady = ScreenCaptureService.isRunning();
            backendClient.sendHeartbeat(accReady, capReady);

            if (!backendClient.isWsConnected()) {
                String raw = backendClient.fetchNextCommand();
                if (raw != null && !raw.isEmpty() && !raw.equals("null")) {
                    handleCommandJson(raw);
                }
            }
        }, 0, 1, TimeUnit.SECONDS);
    }

    private void handleCommandJson(String raw) {
        try {
            JSONObject obj = new JSONObject(raw);
            String type = obj.optString("type", "");
            DisplayMetrics dm = getResources().getDisplayMetrics();

            if ("tap".equalsIgnoreCase(type)) {
                float xPct = (float) obj.optDouble("x_pct", 0.0);
                float yPct = (float) obj.optDouble("y_pct", 0.0);
                float xPx = (xPct / 100.0f) * dm.widthPixels;
                float yPx = (yPct / 100.0f) * dm.heightPixels;
                InputInjectorService.injectTap(xPx, yPx);
            } else if ("swipe".equalsIgnoreCase(type)) {
                float x1Pct = (float) obj.optDouble("x1_pct", 0.0);
                float y1Pct = (float) obj.optDouble("y1_pct", 0.0);
                float x2Pct = (float) obj.optDouble("x2_pct", 0.0);
                float y2Pct = (float) obj.optDouble("y2_pct", 0.0);
                long durationMs = obj.optLong("duration_ms", 220L);

                float x1Px = (x1Pct / 100.0f) * dm.widthPixels;
                float y1Px = (y1Pct / 100.0f) * dm.heightPixels;
                float x2Px = (x2Pct / 100.0f) * dm.widthPixels;
                float y2Px = (y2Pct / 100.0f) * dm.heightPixels;
                InputInjectorService.injectSwipe(x1Px, y1Px, x2Px, y2Px, durationMs);
            } else if ("key".equalsIgnoreCase(type)) {
                String key = obj.optString("key", "");
                InputInjectorService.performKeyAction(key);
            }
        } catch (Exception ignored) {
        }
    }

    private void requestAccessibilityPermission() {
        Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
        startActivity(intent);
    }

    private void requestScreenCapture() {
        MediaProjectionManager mgr = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        if (mgr != null) {
            startActivityForResult(mgr.createScreenCaptureIntent(), REQUEST_MEDIA_PROJECTION);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_MEDIA_PROJECTION && resultCode == RESULT_OK && data != null) {
            Intent serviceIntent = new Intent(this, ScreenCaptureService.class);
            serviceIntent.putExtra("RESULT_CODE", resultCode);
            serviceIntent.putExtra("DATA", data);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent);
            } else {
                startService(serviceIntent);
            }
            Toast.makeText(this, "Remote Agent Active!", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (backendClient != null) {
            backendClient.closeWebSocket();
        }
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }
}