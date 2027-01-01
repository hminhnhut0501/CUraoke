package com.minsun.curaoke;

import android.content.Context;
import android.content.res.AssetManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Lightweight embedded LAN HTTP server (port 8686) for phone QR remote control.
 */
public final class KaraokeServer {

    public interface Controller {
        JSONObject buildState(boolean isHost);
        void addSong(YouTubeClient.Song song);
        void playQueued(String key);
        void prioritizeQueued(String key);
        void removeQueued(String key);
        void togglePause();
        void playNext();
        void seekTo(long ms);
        void setTone(float semitones);
        void setScoring(boolean on);
        void triggerCheer(String type);
        boolean toggleFavorite(YouTubeClient.Song song);
        List<YouTubeClient.Song> getLibrary(boolean liked);
    }

    public static final int DEFAULT_PORT = 8686;
    private int boundPort = DEFAULT_PORT;
    private final Context ctx;
    private final Controller ctl;
    private final String token;
    private final Set<String> phones = new LinkedHashSet<>();
    private final CopyOnWriteArrayList<OutputStream> sseClients = new CopyOnWriteArrayList<>();
    private String hostPhone = null;
    private volatile boolean running = false;
    private ServerSocket serverSocket;
    private byte[] remoteHtmlBytes;

    public KaraokeServer(Context ctx, Controller ctl) {
        this.ctx = ctx.getApplicationContext();
        this.ctl = ctl;
        android.content.SharedPreferences sp = this.ctx.getSharedPreferences("curaoke_srv", Context.MODE_PRIVATE);
        String saved = sp.getString("token", "");
        if (saved.isEmpty()) {
            saved = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
            sp.edit().putString("token", saved).apply();
        }
        this.token = saved;
        this.remoteHtmlBytes = loadAssetBytes(this.ctx.getAssets(), "remote.html");
    }

    public String getToken() {
        return token;
    }

    public String getQrUrl() {
        String ip = getLocalIpAddress();
        if (ip == null) ip = "127.0.0.1";
        return "http://" + ip + ":" + boundPort + "/?token=" + token;
    }

    public void start() {
        if (running) return;
        running = true;
        for (int p = DEFAULT_PORT; p < DEFAULT_PORT + 10; p++) {
            try {
                serverSocket = new ServerSocket(p);
                boundPort = p;
                break;
            } catch (Throwable ignored) {
            }
        }
        if (serverSocket == null) return;
        new Thread(() -> {
            try {
                while (running) {
                    final Socket sock = serverSocket.accept();
                    new Thread(() -> handleClient(sock), "curaoke-http-req").start();
                }
            } catch (Throwable ignored) {
            }
        }, "curaoke-http").start();
    }

    public void stop() {
        running = false;
        for (OutputStream os : sseClients) {
            try { os.close(); } catch (Throwable ignored) { }
        }
        sseClients.clear();
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Throwable ignored) {
        }
    }

    public void broadcastState() {
        if (sseClients.isEmpty()) return;
        final String payload = "data: " + ctl.buildState(true).toString() + "\n\n";
        final byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        new Thread(() -> {
            for (OutputStream os : sseClients) {
                try {
                    synchronized (os) {
                        os.write(bytes);
                        os.flush();
                    }
                } catch (Throwable e) {
                    sseClients.remove(os);
                    try { os.close(); } catch (Throwable ignored) { }
                }
            }
        }, "curaoke-sse-push").start();
    }

    private void handleClient(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(6000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();

            String reqLine = readLine(in);
            if (reqLine == null || reqLine.isEmpty()) return;
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0];
            String fullPath = parts[1];

            int contentLen = 0;
            String hdr;
            while ((hdr = readLine(in)) != null && !hdr.isEmpty()) {
                int idx = hdr.indexOf(':');
                if (idx > 0 && hdr.substring(0, idx).trim().equalsIgnoreCase("Content-Length")) {
                    try {
                        contentLen = Integer.parseInt(hdr.substring(idx + 1).trim());
                    } catch (Throwable ignored) {
                    }
                }
            }

            byte[] bodyBytes = new byte[0];
            if (contentLen > 0 && contentLen < 65536) {
                bodyBytes = new byte[contentLen];
                int read = 0;
                while (read < contentLen) {
                    int n = in.read(bodyBytes, read, contentLen - read);
                    if (n < 0) break;
                    read += n;
                }
            }

            String path = fullPath;
            Map<String, String> query = new HashMap<>();
            int qIdx = fullPath.indexOf('?');
            if (qIdx >= 0) {
                path = fullPath.substring(0, qIdx);
                for (String kv : fullPath.substring(qIdx + 1).split("&")) {
                    int eq = kv.indexOf('=');
                    if (eq > 0) {
                        query.put(urlDec(kv.substring(0, eq)), urlDec(kv.substring(eq + 1)));
                    }
                }
            }

            String tok = query.get("token");
            if (!token.equals(tok)) {
                sendText(out, 403, "text/plain; charset=UTF-8", "Quét lại mã QR trên TV.");
                return;
            }

            if ("/".equals(path) || "/index.html".equals(path)) {
                if (remoteHtmlBytes == null) remoteHtmlBytes = new byte[0];
                sendRaw(out, 200, "text/html; charset=UTF-8", remoteHtmlBytes);
                return;
            }

            String phone = query.get("phone");
            boolean isHost = registerPhone(phone);
            if (phone != null && !phone.isEmpty() && !phones.contains(phone) && phones.size() >= 5) {
                sendJson(out, 200, "{\"full\":true}");
                return;
            }

            if ("/events".equals(path)) {
                s.setSoTimeout(0);
                String hdrs = "HTTP/1.1 200 OK\r\n"
                        + "Content-Type: text/event-stream; charset=UTF-8\r\n"
                        + "Cache-Control: no-store, no-cache\r\n"
                        + "Connection: keep-alive\r\n\r\n";
                out.write(hdrs.getBytes(StandardCharsets.US_ASCII));
                String init = "data: " + ctl.buildState(isHost).toString() + "\n\n";
                out.write(init.getBytes(StandardCharsets.UTF_8));
                out.flush();
                sseClients.add(out);
                try {
                    while (running && !s.isClosed()) {
                        Thread.sleep(15000L);
                        synchronized (out) {
                            out.write(": ping\n\n".getBytes(StandardCharsets.US_ASCII));
                            out.flush();
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    sseClients.remove(out);
                }
                return;
            }

            if ("/state".equals(path)) {
                JSONObject st = ctl.buildState(isHost);
                sendJson(out, 200, st.toString());
            } else if ("/search".equals(path)) {
                String q = query.get("q");
                String next = query.get("next");
                YouTubeClient.SearchPage page = YouTubeClient.searchPage(q, next);
                JSONArray arr = new JSONArray();
                for (YouTubeClient.Song sg : page.songs) arr.put(sg.toJson());
                JSONObject resp = new JSONObject();
                resp.put("results", arr);
                resp.put("next", page.nextToken);
                sendJson(out, 200, resp.toString());
            } else if ("/library".equals(path)) {
                boolean liked = "liked".equals(query.get("type"));
                List<YouTubeClient.Song> res = ctl.getLibrary(liked);
                JSONArray arr = new JSONArray();
                for (YouTubeClient.Song sg : res) arr.put(sg.toJson());
                JSONObject resp = new JSONObject();
                resp.put("results", arr);
                sendJson(out, 200, resp.toString());
            } else if ("POST".equalsIgnoreCase(method)) {
                JSONObject body = bodyBytes.length > 0
                        ? new JSONObject(new String(bodyBytes, StandardCharsets.UTF_8))
                        : new JSONObject();
                if ("/add".equals(path)) {
                    YouTubeClient.Song sg = YouTubeClient.Song.fromJson(body);
                    if (sg != null) ctl.addSong(sg);
                    sendJson(out, 200, "{\"ok\":true}");
                } else if ("/favorite".equals(path)) {
                    YouTubeClient.Song sg = YouTubeClient.Song.fromJson(body);
                    boolean fav = sg != null && ctl.toggleFavorite(sg);
                    sendJson(out, 200, "{\"ok\":true,\"fav\":" + fav + "}");
                } else if ("/cheer".equals(path)) {
                    ctl.triggerCheer(body.optString("type", "applause"));
                    sendJson(out, 200, "{\"ok\":true}");
                } else if ("/play".equals(path)) {
                    ctl.playQueued(body.optString("key", ""));
                    sendJson(out, 200, "{\"ok\":true}");
                } else if ("/priority".equals(path)) {
                    ctl.prioritizeQueued(body.optString("key", ""));
                    sendJson(out, 200, "{\"ok\":true}");
                } else if ("/remove".equals(path)) {
                    ctl.removeQueued(body.optString("key", ""));
                    sendJson(out, 200, "{\"ok\":true}");
                } else if ("/pause".equals(path)) {
                    ctl.togglePause();
                    sendJson(out, 200, "{\"ok\":true}");
                } else if ("/next".equals(path)) {
                    ctl.playNext();
                    sendJson(out, 200, "{\"ok\":true}");
                } else if ("/seek".equals(path)) {
                    ctl.seekTo(body.optLong("ms", 0L));
                    sendJson(out, 200, "{\"ok\":true}");
                } else if ("/tone".equals(path)) {
                    ctl.setTone((float) body.optDouble("tone", 0.0));
                    sendJson(out, 200, "{\"ok\":true}");
                } else if ("/scoring".equals(path)) {
                    ctl.setScoring(body.optBoolean("on", true));
                    sendJson(out, 200, "{\"ok\":true}");
                } else {
                    sendJson(out, 404, "{\"error\":\"Not found\"}");
                }
            } else {
                sendJson(out, 404, "{\"error\":\"Not found\"}");
            }
        } catch (Throwable ignored) {
        }
    }

    private synchronized boolean registerPhone(String phone) {
        if (phone == null || phone.isEmpty()) return true;
        if (!phones.contains(phone)) {
            if (phones.size() >= 5) return false;
            phones.add(phone);
            if (hostPhone == null) hostPhone = phone;
        }
        return phone.equals(hostPhone);
    }

    private static String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') bos.write(b);
        }
        if (b == -1 && bos.size() == 0) return null;
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void sendJson(OutputStream out, int code, String json) throws Exception {
        sendRaw(out, code, "application/json; charset=UTF-8", json.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendText(OutputStream out, int code, String ctype, String txt) throws Exception {
        sendRaw(out, code, ctype, txt.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendRaw(OutputStream out, int code, String ctype, byte[] body) throws Exception {
        String status = code == 200 ? "OK" : (code == 403 ? "Forbidden" : "Not Found");
        String hdr = "HTTP/1.1 " + code + " " + status + "\r\n"
                + "Content-Type: " + ctype + "\r\n"
                + "Cache-Control: no-store, no-cache, must-revalidate\r\n"
                + "Pragma: no-cache\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static String urlDec(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Throwable ignored) {
            return s;
        }
    }

    private static byte[] loadAssetBytes(AssetManager am, String name) {
        try (InputStream is = am.open(name);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static String getLocalIpAddress() {
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
