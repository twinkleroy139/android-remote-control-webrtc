package com.remote.agent;

import android.os.Build;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

public class BackendClient {
    private static final String TAG = "NexusBackend";
    private final String baseUrl;
    private final String wsBaseUrl;
    private final String deviceId;

    private volatile WebSocket webSocket;
    private final AtomicBoolean connecting = new AtomicBoolean(false);
    private final AtomicBoolean wsConnected = new AtomicBoolean(false);
    private CommandListener commandListener;

    public interface CommandListener {
        void onCommandReceived(String rawCommandJson);
    }

    public BackendClient(String baseUrl, String deviceId) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.wsBaseUrl = this.baseUrl.startsWith("https://")
                ? "wss://" + this.baseUrl.substring("https://".length())
                : (this.baseUrl.startsWith("http://") ? "ws://" + this.baseUrl.substring("http://".length()) : this.baseUrl);
        this.deviceId = deviceId;
    }

    public void setCommandListener(CommandListener listener) {
        this.commandListener = listener;
    }

    public boolean isWsConnected() {
        return wsConnected.get() && webSocket != null;
    }

    public void connectWebSocket() {
        if (isWsConnected() || !connecting.compareAndSet(false, true)) {
            return;
        }
        try {
            String wsUrl = wsBaseUrl + "/ws/device/" + deviceId;
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(6))
                    .build();

            client.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(6))
                    .buildAsync(URI.create(wsUrl), new WebSocket.Listener() {
                        @Override
                        public void onOpen(WebSocket ws) {
                            webSocket = ws;
                            wsConnected.set(true);
                            connecting.set(false);
                            Log.d(TAG, "WS connected: " + wsUrl);
                            ws.sendText("{\"type\":\"ready\"}", true);
                            WebSocket.Listener.super.onOpen(ws);
                        }

                        @Override
                        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                            String text = data != null ? data.toString() : "";
                            if (!text.isEmpty() && commandListener != null) {
                                commandListener.onCommandReceived(text);
                            }
                            return WebSocket.Listener.super.onText(ws, data, last);
                        }

                        @Override
                        public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
                            wsConnected.set(false);
                            connecting.set(false);
                            webSocket = null;
                            Log.d(TAG, "WS closed: " + statusCode);
                            return WebSocket.Listener.super.onClose(ws, statusCode, reason);
                        }

                        @Override
                        public void onError(WebSocket ws, Throwable error) {
                            wsConnected.set(false);
                            connecting.set(false);
                            webSocket = null;
                            Log.w(TAG, "WS error", error);
                        }
                    })
                    .whenComplete((ws, err) -> {
                        if (err != null) {
                            wsConnected.set(false);
                            connecting.set(false);
                            webSocket = null;
                        }
                    });
        } catch (Throwable t) {
            wsConnected.set(false);
            connecting.set(false);
            webSocket = null;
        }
    }

    public void closeWebSocket() {
        wsConnected.set(false);
        connecting.set(false);
        WebSocket ws = webSocket;
        webSocket = null;
        if (ws != null) {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
            } catch (Throwable ignored) {
            }
        }
    }

    public boolean sendHeartbeat(boolean accessibilityEnabled, boolean captureRunning) {
        String safeModel = Build.MODEL != null ? Build.MODEL.replace("\"", "") : "Android";
        String json = "{"
                + "\"type\":\"heartbeat\","
                + "\"device_id\":\"" + deviceId + "\","
                + "\"model\":\"" + safeModel + "\","
                + "\"sdk\":" + Build.VERSION.SDK_INT + ","
                + "\"accessibility_enabled\":" + accessibilityEnabled + ","
                + "\"capture_running\":" + captureRunning + ","
                + "\"status\":\"online\""
                + "}";

        WebSocket ws = webSocket;
        if (wsConnected.get() && ws != null) {
            try {
                ws.sendText(json, true);
                return true;
            } catch (Throwable t) {
                wsConnected.set(false);
            }
        }

        HttpURLConnection conn = null;
        try {
            URL url = new URL(baseUrl + "/api/heartbeat");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setDoOutput(true);

            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body);
            }
            int code = conn.getResponseCode();
            return code >= 200 && code < 300;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public String fetchNextCommand() {
        if (isWsConnected()) {
            return null;
        }
        HttpURLConnection conn = null;
        try {
            URL url = new URL(baseUrl + "/api/commands/" + deviceId);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestMethod("GET");

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return null;

            InputStream is = conn.getInputStream();
            BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            reader.close();
            return sb.toString().trim();
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public boolean uploadFrame(byte[] jpegBytes) {
        if (jpegBytes == null || jpegBytes.length == 0) return false;

        WebSocket ws = webSocket;
        if (wsConnected.get() && ws != null) {
            try {
                ws.sendBinary(ByteBuffer.wrap(jpegBytes), true);
                return true;
            } catch (Throwable t) {
                wsConnected.set(false);
            }
        }

        HttpURLConnection conn = null;
        try {
            URL url = new URL(baseUrl + "/api/frame/" + deviceId);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "image/jpeg");
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(jpegBytes.length);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(jpegBytes);
            }
            int code = conn.getResponseCode();
            return code >= 200 && code < 300;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}