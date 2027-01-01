package com.minsun.curaoke;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.CookieManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * YouTube InnerTube API client with optional Google/YouTube Cookie auth:
 * - Full YouTube search (resilient recursive videoRenderer extraction)
 * - Logged-in YouTube Liked Videos (VLLL) & Watch History (FEhistory) + local persistence
 * - Hardware-friendly H.264 stream resolver (HLS 1080p / MP4 720p / MP4 360p)
 */
public final class YouTubeClient {

    public static final class SearchPage {
        public final List<Song> songs;
        public final String nextToken;

        public SearchPage(List<Song> songs, String nextToken) {
            this.songs = songs;
            this.nextToken = nextToken;
        }
    }

    public static final class Song {
        public final String id;
        public final String title;
        public final String channel;
        public final String len;
        public final String views;
        public String key;

        public Song(String id, String title, String channel, String len, String views) {
            this.id = id;
            this.title = title;
            this.channel = channel;
            this.len = len;
            this.views = views;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("title", title);
                o.put("channel", channel);
                o.put("len", len);
                o.put("views", views);
                if (key != null) o.put("key", key);
            } catch (Throwable ignored) {
            }
            return o;
        }

        public static Song fromJson(JSONObject o) {
            if (o == null) return null;
            String id = o.optString("id", "");
            if (id.isEmpty()) return null;
            Song s = new Song(
                    id,
                    o.optString("title", id),
                    o.optString("channel", ""),
                    o.optString("len", ""),
                    o.optString("views", ""));
            s.key = o.optString("key", null);
            return s;
        }
    }

    private static final String PREF = "curaoke_yt";
    private static final String KEY_FAVS = "favorites_json";
    private static final String KEY_HIST = "history_json";
    private static final String KEY_LOGGED_IN = "logged_in";
    private static final String KEY_OAUTH_TOKEN = "oauth_token";
    private static final String YT_ORIGIN = "https://www.youtube.com";
    private static volatile String cachedOAuthToken = null;
    private static final String WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private YouTubeClient() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static boolean isLoggedIn(Context c) {
        String ck = getCookie();
        if (ck != null && (ck.contains("SAPISID=") || ck.contains("__Secure-3PAPISID="))) {
            return true;
        }
        if (c != null && prefs(c).getBoolean(KEY_LOGGED_IN, false)) {
            if (cachedOAuthToken == null) {
                String t = prefs(c).getString(KEY_OAUTH_TOKEN, "");
                if (!t.isEmpty()) cachedOAuthToken = t;
            }
            return cachedOAuthToken != null;
        }
        return false;
    }

    public static void markLoggedIn(Context c, boolean loggedIn) {
        if (c == null) return;
        prefs(c).edit().putBoolean(KEY_LOGGED_IN, loggedIn).apply();
    }

    public static void saveOAuthToken(Context c, String token) {
        cachedOAuthToken = (token != null && !token.isEmpty()) ? token : null;
        if (c == null) return;
        prefs(c).edit()
                .putBoolean(KEY_LOGGED_IN, true)
                .putString(KEY_OAUTH_TOKEN, token != null ? token : "")
                .apply();
    }

    public static String getOAuthToken(Context c) {
        if (c == null) return null;
        String t = prefs(c).getString(KEY_OAUTH_TOKEN, "");
        return t.isEmpty() ? null : t;
    }

    public static void logout(Context c) {
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(null);
            cm.flush();
        } catch (Throwable ignored) {
        }
        if (c != null) {
            prefs(c).edit().putBoolean(KEY_LOGGED_IN, false).remove(KEY_OAUTH_TOKEN).apply();
        }
    }

    public static String getCookie() {
        try {
            return CookieManager.getInstance().getCookie(YT_ORIGIN);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String extractSapisid(String cookie) {
        if (cookie == null) return null;
        String[] parts = cookie.split(";");
        String fallback = null;
        for (String p : parts) {
            String kv = p.trim();
            if (kv.startsWith("SAPISID=")) return kv.substring(8);
            if (kv.startsWith("__Secure-3PAPISID=")) fallback = kv.substring(18);
        }
        return fallback;
    }

    private static String buildSapisidAuth(String cookie) {
        String sapisid = extractSapisid(cookie);
        if (sapisid == null || sapisid.isEmpty()) return null;
        try {
            long ts = System.currentTimeMillis() / 1000L;
            String raw = ts + " " + sapisid + " " + YT_ORIGIN;
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] dig = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : dig) hex.append(String.format(Locale.US, "%02x", b & 0xFF));
            return "SAPISIDHASH " + ts + "_" + hex;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static List<Song> search(String query) {
        return searchPage(query, null).songs;
    }

    public static SearchPage searchPage(String query, String continuation) {
        List<Song> out = new ArrayList<>();
        String nextTok = "";
        boolean hasCont = continuation != null && !continuation.trim().isEmpty();
        if (!hasCont && (query == null || query.trim().isEmpty())) {
            return new SearchPage(out, "");
        }
        try {
            JSONObject ctx = new JSONObject();
            JSONObject client = new JSONObject();
            client.put("clientName", "WEB");
            client.put("clientVersion", "2.20250101.00.00");
            client.put("hl", "vi");
            client.put("gl", "VN");
            ctx.put("client", client);

            JSONObject body = new JSONObject();
            body.put("context", ctx);
            if (hasCont) {
                body.put("continuation", continuation.trim());
            } else {
                body.put("query", query.trim());
            }

            String resp = postJson("https://www.youtube.com/youtubei/v1/search?prettyPrint=false", body.toString(), true, WEB_UA);
            if (resp != null) {
                JSONObject root = new JSONObject(resp);
                Map<String, Song> map = new LinkedHashMap<>();
                collectVideoRenderers(root, map, 60);
                out.addAll(map.values());
                String found = findContinuationToken(root);
                if (found != null) nextTok = found;
            }
        } catch (Throwable ignored) {
        }
        return new SearchPage(out, nextTok);
    }

    private static String findContinuationToken(Object node) {
        if (node == null) return null;
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject cc = o.optJSONObject("continuationCommand");
            if (cc != null) {
                String tok = cc.optString("token", "");
                if (!tok.isEmpty()) return tok;
            }
            JSONArray names = o.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String res = findContinuationToken(o.opt(names.optString(i)));
                    if (res != null) return res;
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                String res = findContinuationToken(arr.opt(i));
                if (res != null) return res;
            }
        }
        return null;
    }

    public static List<Song> fetchYouTubeBrowse(String browseId) {
        List<Song> out = new ArrayList<>();
        String ck = getCookie();
        if ((ck == null || extractSapisid(ck) == null) && cachedOAuthToken == null) return out;
        try {
            JSONObject ctx = new JSONObject();
            JSONObject client = new JSONObject();
            boolean useTv = cachedOAuthToken != null && (ck == null || extractSapisid(ck) == null);
            client.put("clientName", useTv ? "TVHTML5" : "WEB");
            client.put("clientVersion", useTv ? "7.20250101.00.00" : "2.20250101.00.00");
            client.put("hl", "vi");
            client.put("gl", "VN");
            ctx.put("client", client);

            JSONObject body = new JSONObject();
            body.put("context", ctx);
            body.put("browseId", browseId);

            String resp = postJson("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false", body.toString(), true, WEB_UA);
            if (resp != null) {
                JSONObject root = new JSONObject(resp);
                Map<String, Song> map = new LinkedHashMap<>();
                collectVideoRenderers(root, map, 60);
                out.addAll(map.values());
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static String resolveStreamUrl(String videoId) {
        if (videoId == null || videoId.isEmpty()) return null;
        // 1. Try IOS client (provides clean HLS manifest up to 1080p H.264+AAC)
        String hls = tryPlayerClient(videoId, "IOS", "19.29.1",
                "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X)", false);
        if (hls != null) return hls;

        // 2. Try ANDROID_VR / ANDROID client (provides progressive 720p/360p MP4)
        String androidUrl = tryPlayerClient(videoId, "ANDROID_VR", "1.57.29",
                "com.google.android.apps.youtube.vr.oculus/1.57.29 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip", false);
        if (androidUrl != null) return androidUrl;

        // 3. Fallback WEB / ANDROID with cookies
        return tryPlayerClient(videoId, "ANDROID", "19.29.37",
                "com.google.android.youtube/19.29.37 (Linux; U; Android 11) gzip", true);
    }

    private static String tryPlayerClient(String videoId, String clientName, String clientVer, String ua, boolean useCookies) {
        try {
            JSONObject ctx = new JSONObject();
            JSONObject client = new JSONObject();
            client.put("clientName", clientName);
            client.put("clientVersion", clientVer);
            client.put("hl", "vi");
            client.put("gl", "VN");
            ctx.put("client", client);

            JSONObject body = new JSONObject();
            body.put("context", ctx);
            body.put("videoId", videoId);
            body.put("contentCheckOk", true);
            body.put("racyCheckOk", true);

            String resp = postJson("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", body.toString(), useCookies, ua);
            if (resp == null) return null;
            JSONObject root = new JSONObject(resp);
            JSONObject sd = root.optJSONObject("streamingData");
            if (sd == null) return null;

            String hls = sd.optString("hlsManifestUrl", "");
            if (!hls.isEmpty()) return hls;

            JSONArray formats = sd.optJSONArray("formats");
            if (formats != null) {
                String best720 = null;
                String best360 = null;
                for (int i = 0; i < formats.length(); i++) {
                    JSONObject f = formats.optJSONObject(i);
                    if (f == null) continue;
                    String url = f.optString("url", "");
                    if (url.isEmpty()) continue;
                    int itag = f.optInt("itag", 0);
                    int h = f.optInt("height", 0);
                    if (itag == 22 || h >= 720) best720 = url;
                    else if (itag == 18 || best360 == null) best360 = url;
                }
                if (best720 != null) return best720;
                if (best360 != null) return best360;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static void likeVideoAsync(final String videoId) {
        sendLikeAction(videoId, true);
    }

    public static void unlikeVideoAsync(final String videoId) {
        sendLikeAction(videoId, false);
    }

    private static void sendLikeAction(final String videoId, final boolean like) {
        String ck = getCookie();
        if (videoId == null || videoId.isEmpty()) return;
        if ((ck == null || extractSapisid(ck) == null) && cachedOAuthToken == null) return;
        new Thread(() -> {
            try {
                boolean useTv = cachedOAuthToken != null && (ck == null || extractSapisid(ck) == null);
                JSONObject ctx = new JSONObject();
                JSONObject client = new JSONObject();
                client.put("clientName", useTv ? "TVHTML5" : "WEB");
                client.put("clientVersion", useTv ? "7.20250101.00.00" : "2.20250101.00.00");
                ctx.put("client", client);
                JSONObject target = new JSONObject();
                target.put("videoId", videoId);
                JSONObject body = new JSONObject();
                body.put("context", ctx);
                body.put("target", target);
                String ep = like ? "like/like" : "like/removelike";
                postJson("https://www.youtube.com/youtubei/v1/" + ep + "?prettyPrint=false", body.toString(), true, WEB_UA);
            } catch (Throwable ignored) {
            }
        }, "curaoke-like").start();
    }

    // ---- Local Favorites & History (merged with YouTube account when logged in) ----

    public static synchronized List<Song> getLocalList(Context c, boolean fav) {
        List<Song> list = new ArrayList<>();
        if (c == null) return list;
        String raw = prefs(c).getString(fav ? KEY_FAVS : KEY_HIST, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                Song s = Song.fromJson(arr.optJSONObject(i));
                if (s != null) list.add(s);
            }
        } catch (Throwable ignored) {
        }
        return list;
    }

    private static synchronized void saveLocalList(Context c, boolean fav, List<Song> list) {
        if (c == null) return;
        JSONArray arr = new JSONArray();
        int max = Math.min(list.size(), 80);
        for (int i = 0; i < max; i++) arr.put(list.get(i).toJson());
        prefs(c).edit().putString(fav ? KEY_FAVS : KEY_HIST, arr.toString()).apply();
    }

    public static synchronized boolean isFavorite(Context c, String id) {
        for (Song s : getLocalList(c, true)) {
            if (s.id.equals(id)) return true;
        }
        return false;
    }

    public static synchronized boolean toggleFavorite(Context c, Song song) {
        if (c == null || song == null) return false;
        List<Song> list = getLocalList(c, true);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(song.id)) {
                list.remove(i);
                saveLocalList(c, true, list);
                unlikeVideoAsync(song.id);
                return false;
            }
        }
        list.add(0, song);
        saveLocalList(c, true, list);
        likeVideoAsync(song.id);
        return true;
    }

    public static synchronized void recordHistory(Context c, Song song) {
        if (c == null || song == null) return;
        List<Song> list = getLocalList(c, false);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).id.equals(song.id)) list.remove(i);
        }
        list.add(0, song);
        saveLocalList(c, false, list);
    }

    public static List<Song> getMergedLibrary(Context c, boolean fav) {
        Map<String, Song> merged = new LinkedHashMap<>();
        for (Song s : getLocalList(c, fav)) {
            merged.put(s.id, s);
        }
        if (isLoggedIn(c)) {
            List<Song> yt = fetchYouTubeBrowse(fav ? "VLLL" : "FEhistory");
            for (Song s : yt) {
                if (!merged.containsKey(s.id)) merged.put(s.id, s);
            }
        }
        return new ArrayList<>(merged.values());
    }

    // ---- JSON parsing helpers ----

    private static void collectVideoRenderers(Object node, Map<String, Song> out, int limit) {
        if (out.size() >= limit || node == null) return;
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject vr = o.optJSONObject("videoRenderer");
            if (vr == null) vr = o.optJSONObject("playlistVideoRenderer");
            if (vr != null) {
                Song s = parseVideoRenderer(vr);
                if (s != null && !out.containsKey(s.id)) out.put(s.id, s);
            }
            JSONArray names = o.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    collectVideoRenderers(o.opt(names.optString(i)), out, limit);
                    if (out.size() >= limit) return;
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                collectVideoRenderers(arr.opt(i), out, limit);
                if (out.size() >= limit) return;
            }
        }
    }

    private static Song parseVideoRenderer(JSONObject vr) {
        String id = vr.optString("videoId", "");
        if (id.isEmpty()) return null;
        String title = readRuns(vr.optJSONObject("title"));
        if (title.isEmpty()) return null;
        String channel = readRuns(vr.optJSONObject("ownerText"));
        if (channel.isEmpty()) channel = readRuns(vr.optJSONObject("longBylineText"));
        if (channel.isEmpty()) channel = readRuns(vr.optJSONObject("shortBylineText"));
        String len = readRuns(vr.optJSONObject("lengthText"));
        String views = readRuns(vr.optJSONObject("shortViewCountText"));
        return new Song(id, title, channel, len, views);
    }

    private static String readRuns(JSONObject o) {
        if (o == null) return "";
        String simple = o.optString("simpleText", "");
        if (!simple.isEmpty()) return simple;
        JSONArray runs = o.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject r = runs.optJSONObject(i);
            if (r != null) sb.append(r.optString("text", ""));
        }
        return sb.toString();
    }

    private static String postJson(String urlStr, String jsonBody, boolean useCookies, String ua) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("User-Agent", ua);
            conn.setRequestProperty("Origin", YT_ORIGIN);
            if (useCookies) {
                String ck = getCookie();
                if (ck != null && !ck.isEmpty()) {
                    conn.setRequestProperty("Cookie", ck);
                    String auth = buildSapisidAuth(ck);
                    if (auth != null) {
                        conn.setRequestProperty("Authorization", auth);
                    } else if (cachedOAuthToken != null) {
                        conn.setRequestProperty("Authorization", "Bearer " + cachedOAuthToken);
                        conn.setRequestProperty("X-Goog-AuthUser", "0");
                    }
                } else if (cachedOAuthToken != null) {
                    conn.setRequestProperty("Authorization", "Bearer " + cachedOAuthToken);
                    conn.setRequestProperty("X-Goog-AuthUser", "0");
                }
            }
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
            if (conn.getResponseCode() != 200) return null;
            try (InputStream is = conn.getInputStream();
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
