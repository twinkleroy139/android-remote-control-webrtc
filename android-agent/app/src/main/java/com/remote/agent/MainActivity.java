package com.remote.agent;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity {
    private static final int REQUEST_MEDIA_PROJECTION = 1001;
    private static final int REQUEST_RUNTIME_PERMS = 1002;
    private static final String BACKEND_BASE_URL = "https://android-remote-control-webrtc.onrender.com";
    private static final String PREFS_NAME = "nexus_agent_prefs";

    private BackendClient backendClient;
    private ScheduledExecutorService scheduler;
    private String currentGmail = "";
    private String currentDeviceId = "phone_1";
    private String currentRoomKey = "phone_1";

    private TextView connectionBadge;
    private TextView pairingInfoLabel;
    private TextView servicesStatusLabel;

    public static String normalizeUserKey(String email) {
        if (email == null) return "";
        return email.trim().toLowerCase().replaceAll("[^a-z0-9_-]", "_");
    }

    public static String buildRoomKey(String gmail, String deviceId) {
        String cleanDev = (deviceId == null || deviceId.trim().isEmpty()) ? "phone_1" : deviceId.trim();
        String userKey = normalizeUserKey(gmail);
        return userKey.isEmpty() ? cleanDev : (userKey + "__" + cleanDev);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        currentGmail = prefs.getString("gmail", "");
        currentDeviceId = prefs.getString("device_id", "phone_1");
        currentRoomKey = buildRoomKey(currentGmail, currentDeviceId);

        backendClient = new BackendClient(BACKEND_BASE_URL, currentRoomKey);
        attachCommandListener();
        requestRuntimePermissionsIfNeeded();
        startAgentLoop();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#090d16"));
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("NEXUS AGENT — LIVE MOBILE DASHBOARD");
        title.setTextColor(Color.parseColor("#22d3ee"));
        title.setTextSize(18f);
        root.addView(title);

        connectionBadge = new TextView(this);
        connectionBadge.setText("● DISCONNECTED");
        connectionBadge.setTextColor(Color.parseColor("#fb7185"));
        connectionBadge.setTextSize(14f);
        connectionBadge.setPadding(0, pad / 2, 0, pad / 3);
        root.addView(connectionBadge);

        pairingInfoLabel = new TextView(this);
        pairingInfoLabel.setTextColor(Color.parseColor("#e2e8f0"));
        pairingInfoLabel.setTextSize(13f);
        pairingInfoLabel.setPadding(0, 0, 0, pad / 3);
        root.addView(pairingInfoLabel);

        servicesStatusLabel = new TextView(this);
        servicesStatusLabel.setTextColor(Color.parseColor("#94a3b8"));
        servicesStatusLabel.setTextSize(12f);
        servicesStatusLabel.setPadding(0, 0, 0, pad);
        root.addView(servicesStatusLabel);

        refreshMobileDashboardText();

        EditText gmailInput = new EditText(this);
        gmailInput.setHint("Gmail (e.g. twinkleroy@gmail.com)");
        gmailInput.setText(currentGmail);
        gmailInput.setTextColor(Color.WHITE);
        gmailInput.setHintTextColor(Color.parseColor("#64748b"));
        root.addView(gmailInput);

        EditText deviceInput = new EditText(this);
        deviceInput.setHint("Device ID (e.g. phone_1, phone_2)");
        deviceInput.setText(currentDeviceId);
        deviceInput.setTextColor(Color.WHITE);
        deviceInput.setHintTextColor(Color.parseColor("#64748b"));
        root.addView(deviceInput);

        Button btnSave = new Button(this);
        btnSave.setText("Save & Pair Device");
        btnSave.setOnClickListener(v -> {
            String gmail = gmailInput.getText().toString().trim().toLowerCase();
            String dev = deviceInput.getText().toString().trim();
            if (dev.isEmpty()) dev = "phone_1";

            currentGmail = gmail;
            currentDeviceId = dev;
            currentRoomKey = buildRoomKey(currentGmail, currentDeviceId);

            prefs.edit()
                    .putString("gmail", currentGmail)
                    .putString("device_id", currentDeviceId)
                    .putString("room_key", currentRoomKey)
                    .apply();

            if (ScreenCaptureService.isRunning()) {
                Intent svcIntent = new Intent(this, ScreenCaptureService.class);
                svcIntent.putExtra("ROOM_KEY", currentRoomKey);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svcIntent);
                } else {
                    startService(svcIntent);
                }
            }

            refreshMobileDashboardText();
            Toast.makeText(this, "Paired to " + currentRoomKey, Toast.LENGTH_SHORT).show();

            if (scheduler != null && !scheduler.isShutdown()) {
                scheduler.execute(() -> {
                    try {
                        BackendClient oldClient = backendClient;
                        BackendClient nextClient = new BackendClient(BACKEND_BASE_URL, currentRoomKey);
                        backendClient = nextClient;
                        attachCommandListener();
                        if (oldClient != null) {
                            oldClient.closeWebSocket();
                        }
                        nextClient.connectWebSocket();
                        refreshMobileDashboardText();
                    } catch (Exception ignored) {
                    }
                });
            }
        });
        root.addView(btnSave);

        Button btnStart = new Button(this);
        btnStart.setText("Grant Remote Permissions & Activate");
        btnStart.setOnClickListener(v -> {
            requestAccessibilityPermission();
            requestScreenCapture();
        });
        root.addView(btnStart);

        setContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));
    }

    private void refreshMobileDashboardText() {
        final String shownGmail = currentGmail.isEmpty() ? "(Not set)" : currentGmail;
        final boolean wsOk = backendClient != null && backendClient.isWsConnected();
        final boolean accOk = InputInjectorService.getInstance() != null;
        final boolean capOk = ScreenCaptureService.isRunning();

        runOnUiThread(() -> {
            if (connectionBadge != null) {
                if (wsOk) {
                    connectionBadge.setText("● CONNECTED TO WEB");
                    connectionBadge.setTextColor(Color.parseColor("#34d399"));
                } else {
                    connectionBadge.setText("● CONNECTING / OFFLINE");
                    connectionBadge.setTextColor(Color.parseColor("#fbbf24"));
                }
            }
            if (pairingInfoLabel != null) {
                pairingInfoLabel.setText(
                        "Gmail: " + shownGmail +
                        "\nDevice ID: " + currentDeviceId +
                        "\nRoom: " + currentRoomKey
                );
            }
            if (servicesStatusLabel != null) {
                servicesStatusLabel.setText(
                        "Accessibility: " + (accOk ? "ACTIVE" : "OFF") +
                        "  |  Screen Capture: " + (capOk ? "RUNNING" : "STOPPED")
                );
            }
        });
    }

    private void attachCommandListener() {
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
            refreshMobileDashboardText();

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
            serviceIntent.putExtra("ROOM_KEY", currentRoomKey);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent);
            } else {
                startService(serviceIntent);
            }
            refreshMobileDashboardText();
            Toast.makeText(this, "Remote Agent Active (" + currentRoomKey + ")", Toast.LENGTH_SHORT).show();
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