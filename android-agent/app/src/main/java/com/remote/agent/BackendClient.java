package com.remote.agent;

import android.net.Uri;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

public class BackendClient {
    private static final String TAG = "NexusBackendClient";

    public interface Listener {
        void onWsOpen(String roomKey);
        void onWsClosed(String roomKey, String reason);
        void onCommandReceived(JSONObject command);
        void onTestResult(boolean ok, String detail);
    }

    private final String httpBaseUrl;
    private final String wsBaseUrl;
    private final String deviceId;
    private final String gmail;
    private final Listener listener;
    private final OkHttpClient client;
    private volatile WebSocket webSocket;
    private volatile boolean wsOpen = false;
    private volatile boolean closedIntentionally = false;
    private volatile long lastHeartbeatRttMs = -1L;

    public BackendClient(String httpBaseUrl, String wsBaseUrl, String deviceId, String gmail, Listener listener) {
        this.httpBaseUrl = trimSlash(httpBaseUrl);
        this.wsBaseUrl = trimSlash(wsBaseUrl);
        this.deviceId = sanitizeDeviceId(deviceId);
        this.gmail = gmail == null ? "" : gmail.trim().toLowerCase();
        this.listener = listener;
        this.client = new OkHttpClient.Builder()
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .connectTimeout(12, TimeUnit.SECONDS)
                .build();
    }

    private static String trimSlash(String s) {
        if (s == null) return "";
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    public static String sanitizeDeviceId(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "ANDROID_AGENT_01";
        String cleaned = raw.trim().replaceAll("[^A-Za-z0-9_-]", "_");
        return cleaned.isEmpty() ? "ANDROID_AGENT_01" : cleaned;
    }

    public static String gmailToKey(String email) {
        if (email == null || email.trim().isEmpty()) return "";
        return email.trim().toLowerCase().replaceAll("[^a-z0-9_-]", "_");
    }

    public String getRoomKey() {
        String uk = gmailToKey(gmail);
        if (!uk.isEmpty()) {
            if (deviceId.startsWith(uk + "__")) return deviceId;
            return uk + "__" + deviceId;
        }
        return deviceId;
    }

    public boolean isWsOpen() {
        return wsOpen && webSocket != null && !closedIntentionally;
    }

    public boolean isClosedIntentionally() {
        return closedIntentionally;
    }

    public long getLastHeartbeatRttMs() {
        return lastHeartbeatRttMs;
    }

    private String withUserQuery(String base) {
        if (gmail.isEmpty()) return base;
        String sep = base.contains("?") ? "&" : "?";
        return base + sep + "user=" + Uri.encode(gmail);
    }

    public void connectWebSocket() {
        closedIntentionally = false;
        WebSocket prev = webSocket;
        webSocket = null;
        wsOpen = false;
        if (prev != null) {
            try { prev.close(1000, "reconnect"); } catch (Exception ignored) {}
        }
        String url = withUserQuery(wsBaseUrl + "/ws/device/" + Uri.encode(deviceId));
        Request request = new Request.Builder().url(url).build();
        final WebSocket[] socketHolder = new WebSocket[1];
        WebSocket socket = client.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket ws, Response response) {
                if (closedIntentionally || socketHolder[0] != ws) return;
                wsOpen = true;
                sendReady();
                if (listener != null) listener.onWsOpen(getRoomKey());
            }

            @Override
            public void onMessage(WebSocket ws, String text) {
                if (closedIntentionally || socketHolder[0] != ws) return;
                try {
                    JSONObject obj = new JSONObject(text);
                    String type = obj.optString("type", "");
                    if ("command".equals(type) && obj.has("command")) {
                        if (listener != null) listener.onCommandReceived(obj.getJSONObject("command"));
                    } else if (!type.isEmpty()) {
                        if (listener != null) listener.onCommandReceived(obj);
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Failed to parse WS message: " + e.getMessage());
                }
            }

            @Override
            public void onClosing(WebSocket ws, int code, String reason) {
                if (socketHolder[0] == ws) {
                    wsOpen = false;
                }
                ws.close(code, reason);
            }

            @Override
            public void onClosed(WebSocket ws, int code, String reason) {
                if (socketHolder[0] != ws) return;
                wsOpen = false;
                if (!closedIntentionally && listener != null) {
                    listener.onWsClosed(getRoomKey(), reason);
                }
            }

            @Override
            public void onFailure(WebSocket ws, Throwable t, Response response) {
                if (socketHolder[0] != ws) return;
                wsOpen = false;
                if (!closedIntentionally && listener != null) {
                    listener.onWsClosed(getRoomKey(), t != null ? t.getMessage() : "ws_error");
                }
            }
        });
        socketHolder[0] = socket;
        webSocket = socket;
    }

    public void sendReady() {
        if (!isWsOpen()) return;
        try {
            JSONObject ready = new JSONObject();
            ready.put("type", "ready");
            ready.put("device_id", deviceId);
            ready.put("user", gmail);
            ready.put("owner_gmail", gmail);
            webSocket.send(ready.toString());
        } catch (Exception ignored) {}
    }

    public void sendCommandResult(String cmdType, String detail, boolean executed) {
        if (!isWsOpen()) return;
        try {
            JSONObject msg = new JSONObject();
            msg.put("type", "cmd_result");
            msg.put("device_id", deviceId);
            msg.put("room_key", getRoomKey());
            msg.put("user", gmail);
            msg.put("owner_gmail", gmail);
            msg.put("cmd_type", cmdType);
            msg.put("detail", detail);
            msg.put("executed", executed);
            msg.put("ts", System.currentTimeMillis());
            webSocket.send(msg.toString());
        } catch (Exception ignored) {}
    }

    public void sendFrame(byte[] jpegBytes) {
        if (!isWsOpen() || jpegBytes == null || jpegBytes.length == 0) return;
        try {
            webSocket.send(ByteString.of(jpegBytes));
        } catch (Exception ignored) {}
    }

    public boolean sendHeartbeat(boolean accessibilityEnabled, boolean captureRunning) {
        long startMs = System.currentTimeMillis();
        try {
            JSONObject body = new JSONObject();
            body.put("device_id", deviceId);
            body.put("user", gmail);
            body.put("owner_gmail", gmail);
            body.put("model", Build.MODEL);
            body.put("sdk", Build.VERSION.SDK_INT);
            body.put("accessibility_enabled", accessibilityEnabled);
            body.put("capture_running", captureRunning);
            body.put("status", "online");

            if (isWsOpen()) {
                JSONObject wsMsg = new JSONObject(body.toString());
                wsMsg.put("type", "heartbeat");
                webSocket.send(wsMsg.toString());
            }

            String endpoint = withUserQuery(httpBaseUrl + "/api/heartbeat");
            URL url = new URL(endpoint);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
            int code = conn.getResponseCode();
            conn.disconnect();
            lastHeartbeatRttMs = Math.max(1L, System.currentTimeMillis() - startMs);
            return code >= 200 && code < 300;
        } catch (Exception e) {
            lastHeartbeatRttMs = -1L;
            return false;
        }
    }

    public void runLiveConnectionTest(boolean accessibilityEnabled, boolean captureRunning) {
        new Thread(() -> {
            long startMs = System.currentTimeMillis();
            connectWebSocket();
            boolean hbOk = sendHeartbeat(accessibilityEnabled, captureRunning);
            boolean wsActive = isWsOpen();
            long elapsedMs = Math.max(1L, System.currentTimeMillis() - startMs);
            String rttText = lastHeartbeatRttMs > 0 ? (lastHeartbeatRttMs + "ms") : (elapsedMs + "ms");
            if (listener != null) {
                listener.onTestResult(
                        hbOk || wsActive,
                        "Room=" + getRoomKey() + " | HB=" + (hbOk ? "OK" : "FAIL") + " | WS=" + (wsActive ? "OPEN" : "RETRYING") + " | RTT=" + rttText
                );
            }
        }).start();
    }

    public void close() {
        closedIntentionally = true;
        wsOpen = false;
        WebSocket current = webSocket;
        webSocket = null;
        if (current != null) {
            try { current.close(1000, "closed"); } catch (Exception ignored) {}
        }
    }
}