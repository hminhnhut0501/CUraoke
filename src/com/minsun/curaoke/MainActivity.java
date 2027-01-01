package com.minsun.curaoke;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;

/**
 * CUraoke TV: Ultra-minimalist Karaoke receiver.
 * - Idle TV screen: Brand + Scannable QR Code + YouTube Login button (auto-hidden once signed in).
 * - Video loading: Pure black screen with centered loader until video is fullscreen 1280x720, unmuted & playing.
 * - All search, queue, tone, favorites, history & cheering controlled from phone Web Remote.
 */
public class MainActivity extends Activity implements KaraokeServer.Controller, SurfaceHolder.Callback {

    private static final int REQ_YT_LOGIN = 101;

    private final Handler main = new Handler(Looper.getMainLooper());
    private KaraokeServer server;

    private SurfaceView surfaceView;
    private SurfaceHolder surfaceHolder;
    private boolean surfaceReady = false;
    private MediaPlayer mediaPlayer;
    private volatile boolean playerPrepared = false;

    private WebView fallbackWebView;
    private boolean usingWebPlayer = false;
    private volatile int webPosMs = 0;
    private volatile int webDurMs = 0;
    private volatile boolean webPaused = true;
    private Bitmap emptyVideoPoster;

    private LinearLayout qrHomeOverlay;
    private LinearLayout videoLoaderOverlay;
    private TextView loaderTitleView;
    private TextView hudBanner;
    private TextView scoreCardView;
    private Button loginBtn;
    private ImageView qrImageView;
    private TextView qrUrlView;
    private TextView queueStatusView;

    private final List<YouTubeClient.Song> queue = Collections.synchronizedList(new ArrayList<>());
    private YouTubeClient.Song currentSong = null;
    private float toneSemitones = 0f;
    private boolean scoringEnabled = true;
    private long lastBackMs = 0L;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyFullscreen();

        buildMinimalUi();
        server = new KaraokeServer(this, this);
        server.start();
        refreshQrUi();
        updateLoginButton();
    }

    private void buildMinimalUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surfaceView = new SurfaceView(this);
        surfaceHolder = surfaceView.getHolder();
        surfaceHolder.addCallback(this);
        root.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        fallbackWebView = createFallbackWebView();
        fallbackWebView.setVisibility(View.GONE);
        root.addView(fallbackWebView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Pure black loader overlay shown while video buffers & scales to fullscreen
        videoLoaderOverlay = new LinearLayout(this);
        videoLoaderOverlay.setOrientation(LinearLayout.VERTICAL);
        videoLoaderOverlay.setGravity(Gravity.CENTER);
        videoLoaderOverlay.setBackgroundColor(Color.BLACK);
        videoLoaderOverlay.setVisibility(View.GONE);

        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminate(true);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(0xFFDFEC2B));
        videoLoaderOverlay.addView(spinner, new LinearLayout.LayoutParams(dp(56), dp(56)));

        loaderTitleView = new TextView(this);
        loaderTitleView.setTextColor(0xFFF2FBF9);
        loaderTitleView.setTextSize(17f);
        loaderTitleView.setGravity(Gravity.CENTER);
        loaderTitleView.setMaxLines(2);
        loaderTitleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams ltLp = new LinearLayout.LayoutParams(dp(640), ViewGroup.LayoutParams.WRAP_CONTENT);
        ltLp.topMargin = dp(18);
        videoLoaderOverlay.addView(loaderTitleView, ltLp);
        root.addView(videoLoaderOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Subtle HUD banner during playback
        hudBanner = new TextView(this);
        hudBanner.setTextColor(0xFFF2FBF9);
        hudBanner.setTextSize(14.5f);
        hudBanner.setPadding(dp(18), dp(10), dp(18), dp(10));
        hudBanner.setBackground(borderedCard(0xE6071714, 0xFF1B4D42, 14));
        hudBanner.setVisibility(View.GONE);
        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hudLp.leftMargin = dp(24);
        hudLp.topMargin = dp(20);
        root.addView(hudBanner, hudLp);

        // End-of-song Score Card
        scoreCardView = new TextView(this);
        scoreCardView.setTextColor(0xFFF2FBF9);
        scoreCardView.setTextSize(26f);
        scoreCardView.setGravity(Gravity.CENTER);
        scoreCardView.setPadding(dp(40), dp(26), dp(40), dp(26));
        scoreCardView.setBackground(borderedCard(0xF20D2621, 0xFFDFEC2B, 22));
        scoreCardView.setVisibility(View.GONE);
        root.addView(scoreCardView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Ultra-minimalist QR Home Screen
        qrHomeOverlay = new LinearLayout(this);
        qrHomeOverlay.setOrientation(LinearLayout.VERTICAL);
        qrHomeOverlay.setGravity(Gravity.CENTER);
        qrHomeOverlay.setBackgroundColor(0xFF071714);
        qrHomeOverlay.setPadding(dp(32), dp(24), dp(32), dp(24));

        TextView brand = new TextView(this);
        brand.setText("CUraoke");
        brand.setTextColor(0xFFDFEC2B);
        brand.setTextSize(34f);
        brand.setTypeface(null, android.graphics.Typeface.BOLD);
        qrHomeOverlay.addView(brand);

        TextView sub = new TextView(this);
        sub.setText("Quét mã QR bằng điện thoại để chọn bài & điều khiển");
        sub.setTextColor(0xFF8FB8AE);
        sub.setTextSize(15f);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(6);
        subLp.bottomMargin = dp(24);
        qrHomeOverlay.addView(sub, subLp);

        // QR Card
        LinearLayout qrCard = new LinearLayout(this);
        qrCard.setOrientation(LinearLayout.VERTICAL);
        qrCard.setGravity(Gravity.CENTER);
        qrCard.setBackground(borderedCard(0xFF0D2621, 0xFF1B4D42, 24));
        qrCard.setPadding(dp(24), dp(24), dp(24), dp(20));

        qrImageView = new ImageView(this);
        qrImageView.setBackgroundColor(Color.WHITE);
        qrImageView.setPadding(dp(6), dp(6), dp(6), dp(6));
        qrCard.addView(qrImageView, new LinearLayout.LayoutParams(dp(210), dp(210)));

        qrUrlView = new TextView(this);
        qrUrlView.setTextColor(0xFF93E2E7);
        qrUrlView.setTextSize(13.5f);
        qrUrlView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        urlLp.topMargin = dp(14);
        qrCard.addView(qrUrlView, urlLp);

        qrHomeOverlay.addView(qrCard);

        queueStatusView = new TextView(this);
        queueStatusView.setTextColor(0xFF8FB8AE);
        queueStatusView.setTextSize(13.5f);
        queueStatusView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams qsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qsLp.topMargin = dp(18);
        qrHomeOverlay.addView(queueStatusView, qsLp);

        // YouTube Login Button (hidden automatically once logged in)
        loginBtn = new Button(this);
        loginBtn.setText("Đăng nhập YouTube");
        loginBtn.setAllCaps(false);
        loginBtn.setTextColor(0xFFF2FBF9);
        loginBtn.setTextSize(14f);
        loginBtn.setPadding(dp(22), dp(10), dp(22), dp(10));
        loginBtn.setBackground(focusableBg(0xFF066551, 20));
        loginBtn.setFocusable(true);
        loginBtn.setOnClickListener(v ->
                startActivityForResult(new Intent(this, YouTubeLoginActivity.class), REQ_YT_LOGIN));
        LinearLayout.LayoutParams lgLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lgLp.topMargin = dp(16);
        qrHomeOverlay.addView(loginBtn, lgLp);

        root.addView(qrHomeOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
    }

    private StateListDrawable focusableBg(int normalColor, int radiusDp) {
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(normalColor);
        focused.setCornerRadius(dp(radiusDp));
        focused.setStroke(dp(2), Color.WHITE);
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(normalColor);
        normal.setCornerRadius(dp(radiusDp));
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    private GradientDrawable borderedCard(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setStroke(dp(1), strokeColor);
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void updateLoginButton() {
        boolean logged = YouTubeClient.isLoggedIn(this);
        loginBtn.setVisibility(logged ? View.GONE : View.VISIBLE);
        if (!logged) loginBtn.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateLoginButton();
        applyFullscreen();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_YT_LOGIN) updateLoginButton();
    }

    private void refreshQrUi() {
        String url = server.getQrUrl();
        qrUrlView.setText(url);
        Bitmap bmp = QrGenerator.encode(url, dp(260));
        if (bmp != null) qrImageView.setImageBitmap(bmp);
    }

    private void refreshQueueUi() {
        main.post(() -> {
            int cnt;
            synchronized (queue) {
                cnt = queue.size();
            }
            queueStatusView.setText(cnt > 0
                    ? ("Đang có " + cnt + " bài trong hàng chờ")
                    : "Sẵn sàng — chọn bài trên điện thoại để bắt đầu");
            if (server != null) server.broadcastState();
        });
    }

    private void playSongNow(final YouTubeClient.Song song) {
        if (song == null) return;
        currentSong = song;
        YouTubeClient.recordHistory(this, song);
        main.post(() -> {
            qrHomeOverlay.setVisibility(View.GONE);
            loaderTitleView.setText(song.title);
            videoLoaderOverlay.setVisibility(View.VISIBLE);
            refreshQueueUi();
        });
        new Thread(() -> {
            String streamUrl = YouTubeClient.resolveStreamUrl(song.id);
            main.post(() -> {
                if (streamUrl != null) {
                    startMediaPlayer(streamUrl);
                } else {
                    startWebPlayer(song.id);
                }
            });
        }, "curaoke-play").start();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private WebView createFallbackWebView() {
        WebView wv = new WebView(this);
        wv.setBackgroundColor(Color.BLACK);
        wv.setFocusable(false);
        wv.setInitialScale(100);
        wv.setLayerType(View.LAYER_TYPE_NONE, null);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        }
        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setUserAgentString(
                "Mozilla/5.0 (Linux; Android 11; Pixel 5) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36");
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
        wv.addJavascriptInterface(new WebBridge(), "CUraokeBridge");
        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public Bitmap getDefaultVideoPoster() {
                if (emptyVideoPoster == null || emptyVideoPoster.isRecycled()) {
                    emptyVideoPoster = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
                    emptyVideoPoster.eraseColor(Color.TRANSPARENT);
                }
                return emptyVideoPoster;
            }
        });
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request != null ? request.getUrl() : null;
                if (uri != null && isBlockedAdUrl(uri)) {
                    return new WebResourceResponse("text/plain", "utf-8", 204, "No Content",
                            null, new ByteArrayInputStream(new byte[0]));
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (url != null && url.contains("youtube.com")) {
                    injectWebPlayerHooks(view);
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (url != null && url.contains("youtube.com")) {
                    injectWebPlayerHooks(view);
                }
            }
        });
        return wv;
    }

    private static boolean isBlockedAdUrl(Uri uri) {
        String host = uri.getHost();
        if (host == null) return false;
        String h = host.toLowerCase(Locale.US);
        if (h.contains("doubleclick.net") || h.contains("googlesyndication.com")
                || h.contains("googleadservices.com") || h.contains("adservice.google.")) {
            return true;
        }
        String path = uri.getPath();
        return path != null && (path.contains("/pagead/") || path.contains("/api/stats/ads")
                || path.contains("/ad_break") || path.contains("/get_midroll_info"));
    }

    private void injectWebPlayerHooks(WebView wv) {
        if (wv == null) return;
        String js = "(function(){try{"
                + "if(window.MediaSource&&MediaSource.isTypeSupported&&!window.__cuMs){window.__cuMs=true;"
                + "var o=MediaSource.isTypeSupported.bind(MediaSource);"
                + "MediaSource.isTypeSupported=function(t){if(t&&/av01|av1|vp09|vp9|vp8/i.test(t))return false;return o(t);};"
                + "var c=HTMLMediaElement.prototype.canPlayType;"
                + "HTMLMediaElement.prototype.canPlayType=function(t){if(t&&/av01|av1|vp09|vp9|vp8/i.test(t))return '';return c.call(this,t);};"
                + "if(navigator.mediaCapabilities&&navigator.mediaCapabilities.decodingInfo){"
                + "var d=navigator.mediaCapabilities.decodingInfo.bind(navigator.mediaCapabilities);"
                + "navigator.mediaCapabilities.decodingInfo=function(cfg){var v=cfg&&cfg.video;"
                + "if(v&&((v.contentType&&/av01|av1|vp09|vp9|vp8/i.test(v.contentType))||(v.height&&v.height>1080)||(v.height&&v.height<720))){"
                + "return Promise.resolve({supported:false,smooth:false,powerEfficient:false});}return d(cfg);};}"
                + "}"
                + "if(document.head){var vm=document.querySelector('meta[name=\"viewport\"]');"
                + "if(!vm){vm=document.createElement('meta');vm.name='viewport';document.head.appendChild(vm);}"
                + "vm.content='width=1280,initial-scale=1.0,maximum-scale=1.0,user-scalable=no';}"
                + "if(!document.getElementById('cu-fs-css')&&document.head){"
                + "var s=document.createElement('style');s.id='cu-fs-css';"
                + "s.textContent='html,body{margin:0!important;padding:0!important;background:#000!important;overflow:hidden!important;width:1280px!important;height:720px!important;}"
                + "#player-container-id,#movie_player,.html5-video-player,.html5-video-container,video{"
                + "position:fixed!important;left:0!important;top:0!important;width:1280px!important;height:720px!important;"
                + "max-width:1280px!important;max-height:720px!important;object-fit:contain!important;background:#000!important;}"
                + ".ytp-chrome-top,.ytp-chrome-bottom,.ytp-watermark,.ytp-pause-overlay,.ytp-unmute,"
                + "ytm-watch-metadata,ytm-item-section-renderer,ytm-comments-entry-point-header-renderer,"
                + "ytm-mobile-topbar-renderer,ytm-pivot-bar-renderer{display:none!important;}';"
                + "document.head.appendChild(s);}"
                + "if(!window.__cuHook){window.__cuHook=true;"
                + "setInterval(function(){var mp=document.getElementById('movie_player');"
                + "if(mp&&mp.setPlaybackQualityRange&&!window.__cuQ){try{mp.setPlaybackQualityRange('hd720','hd1080');mp.setPlaybackQuality&&mp.setPlaybackQuality('hd1080');window.__cuQ=true;}catch(e){}}"
                + "var v=document.querySelector('video');if(!v)return;"
                + "if(!v.__cuBound){v.__cuBound=true;v.addEventListener('ended',function(){CUraokeBridge.onEnded();});}"
                + "if(v.muted){"
                + "var bs=document.querySelectorAll('button');for(var i=0;i<bs.length;i++){"
                + "var tx=(bs[i].innerText||bs[i].getAttribute('aria-label')||'').toUpperCase();"
                + "if(tx.indexOf('TIẾNG')>=0||tx.indexOf('MUTE')>=0){bs[i].click();}}"
                + "v.muted=false;v.volume=1.0;}"
                + "if(v.paused&&!v.__cuUserPaused){v.play().catch(function(){});}"
                + "if(v.readyState>=2&&!v.muted&&!v.paused&&v.currentTime>0.1&&v.videoWidth>0&&document.getElementById('cu-fs-css')){"
                + "CUraokeBridge.onVideoReady();}"
                + "CUraokeBridge.onTime(Math.floor((v.currentTime||0)*1000),Math.floor((v.duration||0)*1000),!!v.paused);"
                + "},400);}"
                + "}catch(e){}})();";
        wv.evaluateJavascript(js, null);
    }

    private void startWebPlayer(String videoId) {
        releaseMediaPlayerOnly();
        usingWebPlayer = true;
        webPosMs = 0;
        webDurMs = 0;
        webPaused = false;
        surfaceView.setVisibility(View.GONE);
        fallbackWebView.setAlpha(0f);
        fallbackWebView.setVisibility(View.VISIBLE);
        fallbackWebView.loadUrl("https://m.youtube.com/watch?v=" + videoId);
        main.postDelayed(() -> {
            if (usingWebPlayer && fallbackWebView != null && fallbackWebView.getAlpha() < 1f) {
                revealWebPlayer();
            }
        }, 6000L);
    }

    private void revealWebPlayer() {
        if (!usingWebPlayer || fallbackWebView == null) return;
        videoLoaderOverlay.setVisibility(View.GONE);
        fallbackWebView.setAlpha(1f);
        showHud("♪ " + (currentSong != null ? currentSong.title : ""), 3500);
    }

    private final class WebBridge {
        @JavascriptInterface
        public void onVideoReady() {
            main.post(() -> {
                if (usingWebPlayer && fallbackWebView != null && fallbackWebView.getAlpha() < 1f) {
                    revealWebPlayer();
                }
            });
        }

        @JavascriptInterface
        public void onTime(int pos, int dur, boolean paused) {
            webPosMs = pos;
            webDurMs = dur;
            webPaused = paused;
            if (server != null) server.broadcastState();
        }

        @JavascriptInterface
        public void onEnded() {
            main.post(() -> onSongCompleted());
        }
    }

    private void startMediaPlayer(String url) {
        releasePlayer();
        usingWebPlayer = false;
        fallbackWebView.setVisibility(View.GONE);
        surfaceView.setVisibility(View.VISIBLE);
        try {
            playerPrepared = false;
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setDataSource(this, Uri.parse(url));
            if (surfaceReady && surfaceHolder != null) {
                mediaPlayer.setDisplay(surfaceHolder);
            }
            mediaPlayer.setOnPreparedListener(mp -> {
                playerPrepared = true;
                applyToneToPlayer();
                mp.start();
                videoLoaderOverlay.setVisibility(View.GONE);
                showHud("♪ " + (currentSong != null ? currentSong.title : ""), 3500);
            });
            mediaPlayer.setOnCompletionListener(mp -> onSongCompleted());
            mediaPlayer.setOnErrorListener((mp, what, extra) -> {
                if (currentSong != null) {
                    main.post(() -> startWebPlayer(currentSong.id));
                } else {
                    playNext();
                }
                return true;
            });
            mediaPlayer.prepareAsync();
        } catch (Throwable e) {
            if (currentSong != null) startWebPlayer(currentSong.id);
        }
    }

    private void onSongCompleted() {
        playerPrepared = false;
        if (scoringEnabled && currentSong != null) {
            int pts = 88 + new Random().nextInt(13);
            String praise = pts >= 96 ? "Ca sĩ chuyên nghiệp!" : (pts >= 92 ? "Giọng hát quá đỉnh!" : "Hát rất truyền cảm!");
            CheerEffects.play("score");
            scoreCardView.setText("🏆  " + pts + " ĐIỂM\n" + praise);
            scoreCardView.setVisibility(View.VISIBLE);
            main.postDelayed(() -> {
                scoreCardView.setVisibility(View.GONE);
                playNext();
            }, 3500);
        } else {
            playNext();
        }
    }

    private void applyToneToPlayer() {
        if (mediaPlayer == null || !playerPrepared) return;
        try {
            float pitch = (float) Math.pow(2.0, toneSemitones / 12.0);
            PlaybackParams pp = mediaPlayer.getPlaybackParams();
            pp.setPitch(pitch);
            pp.setSpeed(1.0f);
            mediaPlayer.setPlaybackParams(pp);
        } catch (Throwable ignored) {
        }
    }

    private void showHud(String text, long durationMs) {
        hudBanner.setText(text);
        hudBanner.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideHudRunnable);
        main.postDelayed(hideHudRunnable, durationMs);
    }

    private final Runnable hideHudRunnable = () -> hudBanner.setVisibility(View.GONE);

    private void releaseMediaPlayerOnly() {
        playerPrepared = false;
        if (mediaPlayer != null) {
            try { mediaPlayer.stop(); } catch (Throwable ignored) { }
            try { mediaPlayer.release(); } catch (Throwable ignored) { }
            mediaPlayer = null;
        }
    }

    private void releasePlayer() {
        releaseMediaPlayerOnly();
        if (usingWebPlayer && fallbackWebView != null) {
            usingWebPlayer = false;
            fallbackWebView.loadUrl("about:blank");
            fallbackWebView.setVisibility(View.GONE);
            surfaceView.setVisibility(View.VISIBLE);
        }
    }

    // ---- KaraokeServer.Controller ----

    @Override
    public JSONObject buildState(boolean isHost) {
        JSONObject j = new JSONObject();
        try {
            j.put("v", 1);
            j.put("host", isHost);
            j.put("tone", toneSemitones);
            j.put("scoring", scoringEnabled);
            if (currentSong != null) {
                j.put("current", currentSong.toJson());
                j.put("curFav", YouTubeClient.isFavorite(this, currentSong.id));
            }
            if (usingWebPlayer) {
                j.put("pos", webPosMs);
                j.put("dur", webDurMs);
                j.put("paused", webPaused);
            } else if (mediaPlayer != null && playerPrepared) {
                j.put("pos", mediaPlayer.getCurrentPosition());
                j.put("dur", mediaPlayer.getDuration());
                j.put("paused", !mediaPlayer.isPlaying());
            } else {
                j.put("pos", 0);
                j.put("dur", 0);
                j.put("paused", true);
            }
            JSONArray w = new JSONArray();
            synchronized (queue) {
                for (YouTubeClient.Song s : queue) w.put(s.toJson());
            }
            j.put("waiting", w);
        } catch (Throwable ignored) {
        }
        return j;
    }

    @Override
    public void addSong(YouTubeClient.Song song) {
        song.key = UUID.randomUUID().toString().substring(0, 8);
        if (currentSong == null) {
            playSongNow(song);
            return;
        }
        synchronized (queue) {
            queue.add(song);
        }
        refreshQueueUi();
    }

    @Override
    public void playQueued(String key) {
        YouTubeClient.Song found = null;
        synchronized (queue) {
            for (int i = 0; i < queue.size(); i++) {
                if (key.equals(queue.get(i).key)) {
                    found = queue.remove(i);
                    break;
                }
            }
        }
        if (found != null) playSongNow(found);
        refreshQueueUi();
    }

    @Override
    public void prioritizeQueued(String key) {
        synchronized (queue) {
            for (int i = 0; i < queue.size(); i++) {
                if (key.equals(queue.get(i).key)) {
                    YouTubeClient.Song s = queue.remove(i);
                    queue.add(0, s);
                    break;
                }
            }
        }
        refreshQueueUi();
    }

    @Override
    public void removeQueued(String key) {
        synchronized (queue) {
            for (int i = 0; i < queue.size(); i++) {
                if (key.equals(queue.get(i).key)) {
                    queue.remove(i);
                    break;
                }
            }
        }
        refreshQueueUi();
    }

    @Override
    public void togglePause() {
        main.post(() -> {
            if (usingWebPlayer && fallbackWebView != null) {
                fallbackWebView.evaluateJavascript(
                        "(function(){var v=document.querySelector('video');if(v){if(v.paused){v.__cuUserPaused=false;v.play();}else{v.__cuUserPaused=true;v.pause();}}})();",
                        null);
                showHud(webPaused ? "▶ TIẾP TỤC" : "⏸ TẠM DỪNG", 2500);
                return;
            }
            if (mediaPlayer == null || !playerPrepared) return;
            if (mediaPlayer.isPlaying()) {
                mediaPlayer.pause();
                showHud("⏸ TẠM DỪNG", 5000);
            } else {
                mediaPlayer.start();
                showHud("▶ TIẾP TỤC", 2000);
            }
        });
    }

    @Override
    public void playNext() {
        YouTubeClient.Song next = null;
        synchronized (queue) {
            if (!queue.isEmpty()) next = queue.remove(0);
        }
        if (next != null) {
            playSongNow(next);
        } else {
            main.post(() -> {
                releasePlayer();
                currentSong = null;
                videoLoaderOverlay.setVisibility(View.GONE);
                qrHomeOverlay.setVisibility(View.VISIBLE);
                updateLoginButton();
                refreshQueueUi();
            });
        }
    }

    @Override
    public void seekTo(long ms) {
        main.post(() -> {
            if (usingWebPlayer && fallbackWebView != null) {
                fallbackWebView.evaluateJavascript(
                        "(function(){var v=document.querySelector('video');if(v)v.currentTime=" + (ms / 1000.0) + ";})();",
                        null);
                return;
            }
            if (mediaPlayer != null && playerPrepared) {
                mediaPlayer.seekTo((int) ms);
            }
        });
    }

    @Override
    public void setTone(float semitones) {
        toneSemitones = Math.max(-6f, Math.min(6f, Math.round(semitones * 2f) / 2f));
        main.post(() -> {
            applyToneToPlayer();
            String label = (toneSemitones > 0 ? "+" : "") + toneSemitones;
            showHud("Tone: " + label, 2500);
            if (server != null) server.broadcastState();
        });
    }

    @Override
    public void setScoring(boolean on) {
        scoringEnabled = on;
        if (server != null) server.broadcastState();
    }

    @Override
    public void triggerCheer(String type) {
        CheerEffects.play(type);
    }

    @Override
    public boolean toggleFavorite(YouTubeClient.Song song) {
        return YouTubeClient.toggleFavorite(this, song);
    }

    @Override
    public List<YouTubeClient.Song> getLibrary(boolean liked) {
        return YouTubeClient.getMergedLibrary(this, liked);
    }

    // ---- SurfaceHolder.Callback ----

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (mediaPlayer != null) mediaPlayer.setDisplay(holder);
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
    }

    // ---- Key handling ----

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            if (kc == KeyEvent.KEYCODE_BACK) {
                if (currentSong != null) {
                    playNext();
                    return true;
                }
                long now = System.currentTimeMillis();
                if (now - lastBackMs >= 220L && now - lastBackMs < 1200L) {
                    finish();
                    return true;
                }
                lastBackMs = now;
                Toast.makeText(this, "Nhấn Back lần nữa để thoát CUraoke", Toast.LENGTH_SHORT).show();
                return true;
            }
            if (currentSong != null && (kc == KeyEvent.KEYCODE_DPAD_CENTER
                    || kc == KeyEvent.KEYCODE_ENTER || kc == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
                togglePause();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void applyFullscreen() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override
    protected void onDestroy() {
        if (server != null) server.stop();
        releasePlayer();
        if (emptyVideoPoster != null && !emptyVideoPoster.isRecycled()) {
            emptyVideoPoster.recycle();
            emptyVideoPoster = null;
        }
        if (fallbackWebView != null) {
            fallbackWebView.stopLoading();
            fallbackWebView.destroy();
            fallbackWebView = null;
        }
        super.onDestroy();
    }
}
