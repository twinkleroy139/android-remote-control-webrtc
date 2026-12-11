package com.remote.agent;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.Toast;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity {
private static final int REQUEST_MEDIA_PROJECTION = 1001;
private static final int REQUEST_RUNTIME_PERMS = 1002;
private static final String BACKEND_URL = "https://android-remote-control-webrtc.onrender.com/api/heartbeat";
private static final String DEVICE_ID = "ANDROID_AGENT_01";

private ScheduledExecutorService scheduler;

@Override
protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);

    requestRuntimePermissionsIfNeeded();
    startHeartbeatLoop();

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

private void startHeartbeatLoop() {
    if (scheduler != null && !scheduler.isShutdown()) return;
    scheduler = Executors.newSingleThreadScheduledExecutor();
    scheduler.scheduleAtFixedRate(this::sendHeartbeatOnce, 0, 5, TimeUnit.SECONDS);
}

private void sendHeartbeatOnce() {
    HttpURLConnection conn = null;
    try {
        URL url = new URL(BACKEND_URL);
        conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setDoOutput(true);

        String payload = "{\"device_id\":\"" + DEVICE_ID + "\",\"model\":\"" + Build.MODEL.replace("\"", "") + "\",\"status\":\"online\"}";
        byte[] out = payload.getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(out);
        }
        conn.getResponseCode();
    } catch (Exception ignored) {
    } finally {
        if (conn != null) conn.disconnect();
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