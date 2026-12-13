package com.remote.agent;

import android.os.Build;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class BackendClient {
    private final String baseUrl;
    private final String deviceId;

    public BackendClient(String baseUrl, String deviceId) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.deviceId = deviceId;
    }

    public boolean sendHeartbeat(boolean accessibilityEnabled, boolean captureRunning) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(baseUrl + "/api/heartbeat");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setDoOutput(true);

            String safeModel = Build.MODEL != null ? Build.MODEL.replace("\"", "") : "Android";
            String json = "{"
                    + "\"device_id\":\"" + deviceId + "\","
                    + "\"model\":\"" + safeModel + "\","
                    + "\"sdk\":" + Build.VERSION.SDK_INT + ","
                    + "\"accessibility_enabled\":" + accessibilityEnabled + ","
                    + "\"capture_running\":" + captureRunning + ","
                    + "\"status\":\"online\""
                    + "}";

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
        HttpURLConnection conn = null;
        try {
            URL url = new URL(baseUrl + "/api/commands/" + deviceId);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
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
        HttpURLConnection conn = null;
        try {
            URL url = new URL(baseUrl + "/api/frame/" + deviceId);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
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