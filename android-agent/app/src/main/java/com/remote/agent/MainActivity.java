package com.remote.agent;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

public class MainActivity extends Activity implements BackendClient.Listener {
    private static final String PREFS_NAME = "nexus_agent_prefs";
    private static final String DEFAULT_HTTP_URL = "https://android-remote-control-webrtc.onrender.com";
    private static final String DEFAULT_WS_URL = "wss://android-remote-control-webrtc.onrender.com";
    private static final int REQUEST_MEDIA_PROJECTION = 1001;

    private static MainActivity instance;

    private EditText gmailInput;
    private EditText deviceIdInput;
    private TextView statusBanner;
    private TextView infoView;
    private TextView diagView;
    private Button testLiveBtn;

    private BackendClient backendClient;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean isResumedState = false;
    private final Runnable wsReconnectRunnable = new Runnable() {
        @Override
        public void run() {
            if (isResumedState && backendClient != null && !backendClient.isClosedIntentionally() && !backendClient.isWsOpen()) {
                backendClient.connectWebSocket();
                mainHandler.post(() -> refreshStatusText());
            }
        }
    };
    private final Runnable heartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (backendClient != null) {
                if (!backendClient.isClosedIntentionally() && !backendClient.isWsOpen()) {
                    backendClient.connectWebSocket();
                }
                final boolean acc = InputInjectorService.isServiceRunning();
                final boolean cap = ScreenCaptureService.isRunning();
                new Thread(() -> {
                    backendClient.sendHeartbeat(acc, cap);
                    mainHandler.post(() -> refreshStatusText());
                }).start();
            }
            mainHandler.postDelayed(this, 4000L);
        }
    };

    public static MainActivity getInstance() {
        return instance;
    }

    public boolean isClientWsOpen() {
        return backendClient != null && backendClient.isWsOpen();
    }

    public void sendLiveFrame(byte[] jpeg) {
        if (backendClient != null && backendClient.isWsOpen()) {
            backendClient.sendFrame(jpeg);
        }
    }

    public void reportCommandExecution(String cmdType, String detail, boolean executed) {
        if (backendClient != null) {
            backendClient.sendCommandResult(cmdType, detail, executed);
        }
        mainHandler.post(() -> {
            if (diagView != null) {
                diagView.setText((executed ? "[EXEC OK] " : "[EXEC FAIL] ") + detail);
            }
        });
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instance = this;

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String savedGmail = prefs.getString("gmail", "twinkleroy139@gmail.com");
        String savedDev = prefs.getString("device_id", "phone_1");

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#070B14"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, pad, pad, pad);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        TextView title = new TextView(this);
        title.setText("NEXUS AGENT — LIVE MOBILE DASHBOARD");
        title.setTextColor(Color.parseColor("#22D3EE"));
        title.setTextSize(17f);
        root.addView(title);

        statusBanner = new TextView(this);
        statusBanner.setTextColor(Color.parseColor("#FBBF24"));
        statusBanner.setTextSize(13f);
        statusBanner.setPadding(0, dp(8), 0, dp(6));
        root.addView(statusBanner);

        infoView = new TextView(this);
        infoView.setTextColor(Color.parseColor("#CBD5E1"));
        infoView.setTextSize(12f);
        infoView.setPadding(0, dp(4), 0, dp(10));
        root.addView(infoView);

        gmailInput = makeInput("Gmail (e.g. yourname@gmail.com)", savedGmail);
        root.addView(gmailInput);

        deviceIdInput = makeInput("Device ID (e.g. phone_1)", savedDev);
        root.addView(deviceIdInput);

        Button savePairBtn = makeButton("Save & Pair Device", "#06B6D4", "#041016");
        savePairBtn.setOnClickListener(v -> saveAndConnect(true));
        root.addView(savePairBtn);

        testLiveBtn = makeButton("Test Live Connection", "#10B981", "#04160E");
        testLiveBtn.setOnClickListener(v -> {
            if (backendClient == null) saveAndConnect(false);
            if (backendClient != null) {
                diagView.setText("Testing live connection...");
                backendClient.runLiveConnectionTest(
                        InputInjectorService.isServiceRunning(),
                        ScreenCaptureService.isRunning()
                );
            }
        });
        root.addView(testLiveBtn);

        Button accBtn = makeButton("Grant Accessibility Service", "#1E293B", "#F8FAFC");
        accBtn.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        root.addView(accBtn);

        Button capBtn = makeButton("Start Live Screen Capture", "#2563EB", "#FFFFFF");
        capBtn.setOnClickListener(v -> requestScreenCapture());
        root.addView(capBtn);

        TextView powerHeader = new TextView(this);
        powerHeader.setText("FULL POWER ACCESS");
        powerHeader.setTextColor(Color.parseColor("#FBBF24"));
        powerHeader.setTextSize(12f);
        powerHeader.setPadding(0, dp(14), 0, dp(6));
        root.addView(powerHeader);

        Button lockBtn = makeButton("Lock Screen", "#78350F", "#FDE68A");
        lockBtn.setOnClickListener(v -> runPower("LOCK_SCREEN"));
        root.addView(lockBtn);

        Button pwrMenuBtn = makeButton("Open Power Menu", "#881337", "#FECDD3");
        pwrMenuBtn.setOnClickListener(v -> runPower("POWER_MENU"));
        root.addView(pwrMenuBtn);

        Button wakeBtn = makeButton("Wake Screen", "#164E63", "#A5F3FC");
        wakeBtn.setOnClickListener(v -> runPower("WAKE_SCREEN"));
        root.addView(wakeBtn);

        diagView = new TextView(this);
        diagView.setTextColor(Color.parseColor("#34D399"));
        diagView.setTextSize(12f);
        diagView.setPadding(0, dp(12), 0, dp(8));
        root.addView(diagView);

        scroll.addView(root);
        setContentView(scroll);

        saveAndConnect(false);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private EditText makeInput(String hint, String value) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(value);
        et.setTextColor(Color.WHITE);
        et.setHintTextColor(Color.parseColor("#64748B"));
        et.setTextSize(13f);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#0F172A"));
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), Color.parseColor("#334155"));
        et.setBackground(bg);
        int p = dp(10);
        et.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = dp(8);
        et.setLayoutParams(lp);
        return et;
    }

    private Button makeButton(String label, String bgHex, String textHex) {
        Button btn = new Button(this);
        btn.setAllCaps(false);
        btn.setText(label);
        btn.setTextColor(Color.parseColor(textHex));
        btn.setTextSize(13f);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(bgHex));
        bg.setCornerRadius(dp(8));
        btn.setBackground(bg);
        int p = dp(11);
        btn.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = dp(8);
        btn.setLayoutParams(lp);
        return btn;
    }

    private void saveAndConnect(boolean showToastMsg) {
        String gmail = gmailInput.getText().toString().trim().toLowerCase();
        String dev = BackendClient.sanitizeDeviceId(deviceIdInput.getText().toString());
        deviceIdInput.setText(dev);

        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString("gmail", gmail)
                .putString("device_id", dev)
                .apply();

        mainHandler.removeCallbacks(wsReconnectRunnable);
        if (backendClient != null) {
            backendClient.close();
        }
        backendClient = new BackendClient(DEFAULT_HTTP_URL, DEFAULT_WS_URL, dev, gmail, this);
        backendClient.connectWebSocket();

        final boolean acc = InputInjectorService.isServiceRunning();
        final boolean cap = ScreenCaptureService.isRunning();
        new Thread(() -> {
            backendClient.sendHeartbeat(acc, cap);
            mainHandler.post(() -> {
                refreshStatusText();
                if (showToastMsg && diagView != null) {
                    diagView.setText("Paired " + gmail + " / " + dev + " (" + backendClient.getRoomKey() + ")");
                }
            });
        }).start();
    }

    private void runPower(String action) {
        InputInjectorService svc = InputInjectorService.getInstance();
        boolean ok = false;
        if (svc != null) {
            ok = svc.performPowerAction(action);
        } else if ("WAKE_SCREEN".equals(action)) {
            try {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) {
                    @SuppressWarnings("deprecation")
                    android.os.PowerManager.WakeLock wl = pm.newWakeLock(
                            android.os.PowerManager.FULL_WAKE_LOCK | android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP | android.os.PowerManager.ON_AFTER_RELEASE,
                            "nexus:wake_local"
                    );
                    wl.acquire(2500L);
                    ok = true;
                }
            } catch (Exception ignored) {}
        }
        if (diagView != null) {
            diagView.setText("Power " + action + ": " + (ok ? "DISPATCHED" : "CHECK ACCESSIBILITY / OS"));
        }
    }

    private void requestScreenCapture() {
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        if (mpm != null) {
            startActivityForResult(mpm.createScreenCaptureIntent(), REQUEST_MEDIA_PROJECTION);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_MEDIA_PROJECTION && resultCode == RESULT_OK && data != null) {
            String gmail = gmailInput.getText().toString().trim().toLowerCase();
            String dev = BackendClient.sanitizeDeviceId(deviceIdInput.getText().toString());
            Intent svcIntent = new Intent(this, ScreenCaptureService.class);
            svcIntent.putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode);
            svcIntent.putExtra(ScreenCaptureService.EXTRA_DATA_INTENT, data);
            svcIntent.putExtra(ScreenCaptureService.EXTRA_DEVICE_ID, dev);
            svcIntent.putExtra(ScreenCaptureService.EXTRA_GMAIL, gmail);
            svcIntent.putExtra(ScreenCaptureService.EXTRA_API_URL, DEFAULT_HTTP_URL);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent);
            } else {
                startService(svcIntent);
            }
            refreshStatusText();
        }
    }

    private void refreshStatusText() {
        String gmail = gmailInput != null ? gmailInput.getText().toString().trim().toLowerCase() : "";
        String dev = backendClient != null ? backendClient.getRoomKey() : "unpaired";
        boolean ws = isClientWsOpen();
        boolean acc = InputInjectorService.isServiceRunning();
        boolean cap = ScreenCaptureService.isRunning();
        long rtt = backendClient != null ? backendClient.getLastHeartbeatRttMs() : -1L;
        String rttLabel = rtt > 0 ? (rtt + "ms") : "--";

        if (statusBanner != null) {
            statusBanner.setText(ws ? "• CONNECTED TO WEB (WS OPEN)" : "• CONNECTING / SYNCING");
            statusBanner.setTextColor(Color.parseColor(ws ? "#34D399" : "#FBBF24"));
        }
        if (infoView != null) {
            infoView.setText(
                    "Gmail: " + (TextUtils.isEmpty(gmail) ? "(none)" : gmail) + "\n" +
                    "Room: " + dev + "\n" +
                    "Accessibility: " + (acc ? "ACTIVE" : "OFF") + " | Screen Capture: " + (cap ? "RUNNING" : "STOPPED") + "\n" +
                    "Heartbeat RTT: " + rttLabel
            );
        }
    }

    @Override
    public void onWsOpen(String roomKey) {
        mainHandler.removeCallbacks(wsReconnectRunnable);
        mainHandler.post(() -> {
            refreshStatusText();
            if (diagView != null) diagView.setText("WebSocket connected: " + roomKey);
        });
    }

    @Override
    public void onWsClosed(String roomKey, String reason) {
        mainHandler.post(() -> {
            refreshStatusText();
            if (diagView != null) diagView.setText("WebSocket state (" + roomKey + "): " + reason);
            if (isResumedState && backendClient != null && !backendClient.isClosedIntentionally()) {
                mainHandler.removeCallbacks(wsReconnectRunnable);
                mainHandler.postDelayed(wsReconnectRunnable, 2000L);
            }
        });
    }

    @Override
    public void onCommandReceived(JSONObject command) {
        InputInjectorService svc = InputInjectorService.getInstance();
        if (svc != null) {
            svc.executeCommandJson(command);
        } else {
            String type = command != null ? command.optString("type", "unknown") : "unknown";
            reportCommandExecution(type, "accessibility_service_off", false);
        }
    }

    @Override
    public void onTestResult(boolean ok, String detail) {
        mainHandler.post(() -> {
            refreshStatusText();
            if (diagView != null) {
                diagView.setText((ok ? "[PASS] " : "[WARN] ") + detail);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        isResumedState = true;
        if (backendClient != null && !backendClient.isClosedIntentionally() && !backendClient.isWsOpen()) {
            backendClient.connectWebSocket();
        }
        refreshStatusText();
        mainHandler.removeCallbacks(heartbeatRunnable);
        mainHandler.post(heartbeatRunnable);
    }

    @Override
    protected void onPause() {
        isResumedState = false;
        mainHandler.removeCallbacks(wsReconnectRunnable);
        mainHandler.removeCallbacks(heartbeatRunnable);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        isResumedState = false;
        mainHandler.removeCallbacks(wsReconnectRunnable);
        mainHandler.removeCallbacks(heartbeatRunnable);
        if (backendClient != null) {
            backendClient.close();
        }
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }
}