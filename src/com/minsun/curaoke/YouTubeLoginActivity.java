package com.minsun.curaoke;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.KeyEvent;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

/**
 * Temporary WebView login screen for Google/YouTube account.
 * Closes and frees all WebView memory immediately once SAPISID cookie is captured.
 */
public class YouTubeLoginActivity extends Activity {

    private static final String LOGIN_URL =
            "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F";
    private WebView webView;
    private boolean finished = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        webView.setBackgroundColor(Color.BLACK);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setUserAgentString(
                "Mozilla/5.0 (Linux; Android 11; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                checkLoggedIn(url);
            }
        });
        setContentView(webView);
        webView.loadUrl(LOGIN_URL);
        Toast.makeText(this, "Đăng nhập YouTube xong sẽ tự quay lại CUraoke", Toast.LENGTH_LONG).show();
    }

    private void checkLoggedIn(String url) {
        if (finished || url == null) return;
        String ck = CookieManager.getInstance().getCookie("https://www.youtube.com");
        if (ck != null && (ck.contains("SAPISID=") || ck.contains("__Secure-3PAPISID="))
                && url.contains("youtube.com")) {
            finished = true;
            CookieManager.getInstance().flush();
            YouTubeClient.markLoggedIn(this, true);
            Toast.makeText(this, "Đã kết nối tài khoản YouTube!", Toast.LENGTH_SHORT).show();
            setResult(RESULT_OK);
            finish();
        }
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
        if (webView != null) {
            webView.stopLoading();
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
