package com.remote.agent;

import android.os.Build;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLSocketFactory;

public class BackendClient {
    private static final String TAG = "NexusBackend";
    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    private final String baseUrl;
    private final String wsBaseUrl;
    private final String deviceId;
    private final SecureRandom random = new SecureRandom();

    private volatile Socket wsSocket;
    private volatile OutputStream wsOut;
    private volatile Thread wsReaderThread;
    private final Object wsWriteLock = new Object();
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
        return wsConnected.get() && wsSocket != null && wsSocket.isConnected() && !wsSocket.isClosed();
    }

    public void connectWebSocket() {
        if (isWsConnected() || !connecting.compareAndSet(false, true)) {
            return;
        }
        new Thread(() -> {
            Socket sock = null;
            try {
                String wsUrl = wsBaseUrl + "/ws/device/" + deviceId;
                URI uri = URI.create(wsUrl);
                boolean isSecure = "wss".equalsIgnoreCase(uri.getScheme());
                String host = uri.getHost();
                int port = uri.getPort() > 0 ? uri.getPort() : (isSecure ? 443 : 80);
                String path = (uri.getRawPath() == null || uri.getRawPath().isEmpty()) ? "/" : uri.getRawPath();
                if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
                    path += "?" + uri.getRawQuery();
                }

                if (isSecure) {
                    sock = SSLSocketFactory.getDefault().createSocket();
                } else {
                    sock = new Socket();
                }
                sock.setSoTimeout(0);
                sock.connect(new InetSocketAddress(host, port), 5000);

                byte[] keyBytes = new byte[16];
                random.nextBytes(keyBytes);
                String secKey = Base64.getEncoder().encodeToString(keyBytes);

                String hostHeader = ((isSecure && port == 443) || (!isSecure && port == 80))
                        ? host
                        : (host + ":" + port);

                String handshake = "GET " + path + " HTTP/1.1\r\n"
                        + "Host: " + hostHeader + "\r\n"
                        + "Upgrade: websocket\r\n"
                        + "Connection: Upgrade\r\n"
                        + "Sec-WebSocket-Key: " + secKey + "\r\n"
                        + "Sec-WebSocket-Version: 13\r\n\r\n";

                OutputStream out = new BufferedOutputStream(sock.getOutputStream());
                out.write(handshake.getBytes(StandardCharsets.US_ASCII));
                out.flush();

                BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
                String statusLine = readLineCrLf(in);
                if (statusLine == null || !statusLine.contains("101")) {
                    throw new IOException("Bad WS handshake response: " + statusLine);
                }

                String expectedAccept = Base64.getEncoder().encodeToString(
                        MessageDigest.getInstance("SHA-1")
                                .digest((secKey + WS_GUID).getBytes(StandardCharsets.US_ASCII))
                );
                boolean acceptMatched = false;
                while (true) {
                    String line = readLineCrLf(in);
                    if (line == null || line.isEmpty()) break;
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        String name = line.substring(0, colon).trim().toLowerCase(Locale.US);
                        String val = line.substring(colon + 1).trim();
                        if ("sec-websocket-accept".equals(name) && expectedAccept.equals(val)) {
                            acceptMatched = true;
                        }
                    }
                }
                if (!acceptMatched) {
                    throw new IOException("WebSocket accept key mismatch");
                }

                wsSocket = sock;
                wsOut = out;
                wsConnected.set(true);
                connecting.set(false);
                Log.d(TAG, "WS connected: " + wsUrl);

                sendWsFrame(0x1, "{\"type\":\"ready\"}".getBytes(StandardCharsets.UTF_8));
                runReadLoop(in);
            } catch (Throwable t) {
                Log.w(TAG, "WS connect error: " + t.getMessage());
                closeWebSocket();
                if (sock != null) {
                    try { sock.close(); } catch (IOException ignored) {}
                }
            } finally {
                connecting.set(false);
            }
        }, "NexusWsClient").start();
    }

    private void runReadLoop(BufferedInputStream in) {
        try {
            while (wsConnected.get() && wsSocket != null && !wsSocket.isClosed()) {
                int b0 = in.read();
                if (b0 < 0) break;
                int b1 = in.read();
                if (b1 < 0) break;

                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long payloadLen = b1 & 0x7F;

                if (payloadLen == 126) {
                    int hi = in.read();
                    int lo = in.read();
                    if (hi < 0 || lo < 0) break;
                    payloadLen = ((hi & 0xFF) << 8) | (lo & 0xFF);
                } else if (payloadLen == 127) {
                    long len = 0;
                    for (int i = 0; i < 8; i++) {
                        int ch = in.read();
                        if (ch < 0) return;
                        len = (len << 8) | (ch & 0xFF);
                    }
                    payloadLen = len;
                }

                byte[] maskKey = null;
                if (masked) {
                    maskKey = new byte[4];
                    readExact(in, maskKey, 4);
                }

                if (payloadLen < 0 || payloadLen > 16 * 1024 * 1024L) {
                    break;
                }
                int lenInt = (int) payloadLen;
                byte[] payload = new byte[lenInt];
                readExact(in, payload, lenInt);

                if (masked && maskKey != null) {
                    for (int i = 0; i < lenInt; i++) {
                        payload[i] = (byte) (payload[i] ^ maskKey[i % 4]);
                    }
                }

                if (opcode == 0x8) {
                    break;
                } else if (opcode == 0x9) {
                    sendWsFrame(0xA, payload);
                } else if (opcode == 0x1) {
                    String text = new String(payload, StandardCharsets.UTF_8);
                    if (!text.isEmpty() && commandListener != null) {
                        commandListener.onCommandReceived(text);
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            closeWebSocket();
        }
    }

    private void sendWsFrame(int opcode, byte[] data) throws IOException {
        OutputStream out = wsOut;
        if (out == null || !isWsConnected()) {
            throw new IOException("WebSocket not open");
        }
        byte[] payload = data != null ? data : new byte[0];
        byte[] mask = new byte[4];
        random.nextBytes(mask);

        ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 14);
        frame.write(0x80 | (opcode & 0x0F));

        int len = payload.length;
        if (len <= 125) {
            frame.write(0x80 | len);
        } else if (len <= 65535) {
            frame.write(0x80 | 126);
            frame.write((len >>> 8) & 0xFF);
            frame.write(len & 0xFF);
        } else {
            frame.write(0x80 | 127);
            long l = payload.length;
            for (int shift = 56; shift >= 0; shift -= 8) {
                frame.write((int) ((l >>> shift) & 0xFF));
            }
        }

        frame.write(mask);
        for (int i = 0; i < payload.length; i++) {
            frame.write(payload[i] ^ mask[i % 4]);
        }

        synchronized (wsWriteLock) {
            out.write(frame.toByteArray());
            out.flush();
        }
    }

    private static String readLineCrLf(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        while (true) {
            int c = in.read();
            if (c < 0) {
                return buf.size() == 0 ? null : buf.toString(StandardCharsets.US_ASCII.name());
            }
            if (c == '\n') {
                String s = buf.toString(StandardCharsets.US_ASCII.name());
                if (s.endsWith("\r")) {
                    s = s.substring(0, s.length() - 1);
                }
                return s;
            }
            buf.write(c);
        }
    }

    private static void readExact(InputStream in, byte[] target, int len) throws IOException {
        int offset = 0;
        while (offset < len) {
            int read = in.read(target, offset, len - offset);
            if (read < 0) throw new IOException("Unexpected EOF");
            offset += read;
        }
    }

    public void closeWebSocket() {
        wsConnected.set(false);
        connecting.set(false);
        try {
            OutputStream out = wsOut;
            if (out != null) {
                try {
                    byte[] closeMask = new byte[4];
                    random.nextBytes(closeMask);
                    byte[] closeFrame = new byte[]{
                            (byte) 0x88, (byte) 0x80,
                            closeMask[0], closeMask[1], closeMask[2], closeMask[3]
                    };
                    synchronized (wsWriteLock) {
                        out.write(closeFrame);
                        out.flush();
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        wsOut = null;
        Socket sock = wsSocket;
        wsSocket = null;
        if (sock != null) {
            try { sock.close(); } catch (IOException ignored) {}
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

        if (isWsConnected()) {
            try {
                sendWsFrame(0x1, json.getBytes(StandardCharsets.UTF_8));
                return true;
            } catch (Throwable t) {
                closeWebSocket();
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

        if (isWsConnected()) {
            try {
                sendWsFrame(0x2, jpegBytes);
                return true;
            } catch (Throwable t) {
                closeWebSocket();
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