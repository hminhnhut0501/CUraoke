package com.minsun.curaoke;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

/**
 * YouTube Login Activity:
 * - Default: YouTube TV Sign-In (displays yt.be/activate code + QR/link for phone activation)
 * - Fallback toggle: Standard Google Web Login (email/password)
 * Polls CookieManager for SAPISID and closes WebView automatically once signed in.
 */
public class YouTubeLoginActivity extends Activity {

    private static final String TV_SIGNIN_URL = "https://www.youtube.com/tv#/sign_in";
    private static final String WEB_LOGIN_URL =
            "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F";
    private static final String TV_UA =
            "Mozilla/5.0 (Linux armeabi-v7a; Android 14) Cobalt/25.lts.30.1030633-gold "
                    + "(unlike Gecko) Starboard/16, Google_ATV_sabrina_2020/UTTC.250917.004 "
                    + "(Google, Chromecast, Wireless)";
    private static final String WEB_UA =
            "Mozilla/5.0 (Linux; Android 11; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView webView;
    private Button switchModeBtn;
    private boolean webMode = false;
    private boolean finished = false;

    private final Runnable pollCookies = new Runnable() {
        @Override
        public void run() {
            if (finished) return;
            checkLoggedIn();
            main.postDelayed(this, 1500L);
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        webView = new WebView(this);
        webView.setBackgroundColor(Color.BLACK);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setUserAgentString(TV_UA);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request != null && request.getRequestHeaders() != null) {
                    String auth = request.getRequestHeaders().get("Authorization");
                    if (auth == null) auth = request.getRequestHeaders().get("authorization");
                    if (auth != null && auth.startsWith("Bearer ")) {
                        final String tok = auth.substring(7).trim();
                        if (!tok.isEmpty()) {
                            main.post(() -> finishWithLogin(tok));
                        }
                    }
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                checkLoggedIn();
            }
        });
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top-right helper bar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button doneBtn = mkBtn("Đã xong ✓", v -> finishWithLogin(null));
        switchModeBtn = mkBtn("Đăng nhập Email/MK", v -> toggleMode());
        Button closeBtn = mkBtn("Quay lại", v -> finish());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = 16;
        bar.addView(doneBtn);
        bar.addView(switchModeBtn, lp);
        bar.addView(closeBtn, lp);

        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        barLp.topMargin = 20;
        barLp.rightMargin = 24;
        root.addView(bar, barLp);

        setContentView(root);
        webView.loadUrl(TV_SIGNIN_URL);
        main.postDelayed(pollCookies, 2000L);
        Toast.makeText(this, "Làm theo hướng dẫn trên màn hình để nhập mã / quét link trên điện thoại", Toast.LENGTH_LONG).show();
    }

    private Button mkBtn(String text, android.view.View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(0xFFF8FAFC);
        b.setTextSize(13f);
        b.setPadding(24, 10, 24, 10);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(0xDD1B1B30);
        gd.setStroke(2, 0xFF312E81);
        gd.setCornerRadius(16);
        b.setBackground(gd);
        b.setOnClickListener(click);
        return b;
    }

    private void toggleMode() {
        webMode = !webMode;
        if (webMode) {
            switchModeBtn.setText("Đăng nhập bằng Mã/Link");
            webView.getSettings().setUserAgentString(WEB_UA);
            webView.loadUrl(WEB_LOGIN_URL);
        } else {
            switchModeBtn.setText("Đăng nhập Email/MK");
            webView.getSettings().setUserAgentString(TV_UA);
            webView.loadUrl(TV_SIGNIN_URL);
        }
    }

    private void checkLoggedIn() {
        if (finished) return;
        String ck = CookieManager.getInstance().getCookie("https://www.youtube.com");
        if (ck != null && (ck.contains("SAPISID=") || ck.contains("__Secure-3PAPISID="))) {
            finishWithLogin(null);
            return;
        }
        if (!webMode && webView != null) {
            webView.evaluateJavascript(
                    "(function(){try{"
                            + "var h=(location.hash||'').toLowerCase();"
                            + "var cfg=window.ytcfg&&window.ytcfg.get?window.ytcfg.get('LOGGED_IN'):false;"
                            + "var hasProf=!!document.querySelector('ytlr-tile-renderer,ytlr-avatar,img[src*=\"yt3.ggpht\"]');"
                            + "var tok='';"
                            + "for(var i=0;i<localStorage.length;i++){"
                            + "var k=localStorage.key(i),v=localStorage.getItem(k)||'';"
                            + "if(v.indexOf('access_token')>=0){try{var p=JSON.parse(v);if(p.access_token)tok=p.access_token;}catch(e){}}"
                            + "}"
                            + "if(cfg||tok||(!h.includes('sign_in')&&hasProf)){return 'OK:'+tok;}"
                            + "return 'WAIT';"
                            + "}catch(e){return 'WAIT';}})();",
                    res -> {
                        if (!finished && res != null && res.contains("OK:")) {
                            String t = res.replace("\"", "");
                            int idx = t.indexOf("OK:");
                            String tok = idx >= 0 ? t.substring(idx + 3) : "";
                            finishWithLogin(tok.isEmpty() ? null : tok);
                        }
                    });
        }
    }

    private void finishWithLogin(String oauthToken) {
        if (finished) return;
        finished = true;
        main.removeCallbacks(pollCookies);
        CookieManager.getInstance().flush();
        if (oauthToken != null && !oauthToken.isEmpty()) {
            YouTubeClient.saveOAuthToken(this, oauthToken);
        } else {
            YouTubeClient.markLoggedIn(this, true);
        }
        Toast.makeText(this, "Đã kết nối tài khoản YouTube!", Toast.LENGTH_SHORT).show();
        setResult(RESULT_OK);
        finish();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && webView != null && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(pollCookies);
        if (webView != null) {
            webView.stopLoading();
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
