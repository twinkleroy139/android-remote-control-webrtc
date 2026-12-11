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
            boolean accReady = InputInjectorService.getInstance() != null;
            boolean capReady = ScreenCaptureService.isRunning();
            backendClient.sendHeartbeat(accReady, capReady);

            String raw = backendClient.fetchNextCommand();
            if (raw != null && !raw.isEmpty() && !raw.equals("null")) {
                handleCommandJson(raw);
            }
        }, 0, 2, TimeUnit.SECONDS);
    }

    private void handleCommandJson(String raw) {
        try {
            JSONObject obj = new JSONObject(raw);
            String type = obj.optString("type", "");
            if ("tap".equalsIgnoreCase(type)) {
                DisplayMetrics dm = getResources().getDisplayMetrics();
                float xPct = (float) obj.optDouble("x_pct", 0.0);
                float yPct = (float) obj.optDouble("y_pct", 0.0);
                float xPx = (xPct / 100.0f) * dm.widthPixels;
                float yPx = (yPct / 100.0f) * dm.heightPixels;
                InputInjectorService.injectTap(xPx, yPx);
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
        if (requestCode == REQUEST_MEDIA_PROJECTION && resultCode == RESULT_OK) {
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
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }
}