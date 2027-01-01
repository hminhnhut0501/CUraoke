package com.minsun.curaoke;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.LruCache;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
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
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/**
 * CUraoke: Ad-free Android TV Karaoke combining VXM's QR LAN remote + Tone shift
 * with Ctube's YouTube Login, full InnerTube search, Favorites & History.
 */
public class MainActivity extends Activity implements KaraokeServer.Controller, SurfaceHolder.Callback {

    private static final int REQ_YT_LOGIN = 101;
    private static final int TAB_SEARCH = 0;
    private static final int TAB_FAV = 1;
    private static final int TAB_HIST = 2;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> thumbCache = new LruCache<>(40);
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

    private LinearLayout overlayRoot;
    private LinearLayout listContainer;
    private LinearLayout queueContainer;
    private LinearLayout keyboardBox;
    private EditText searchInput;
    private TextView hudBanner;
    private TextView statusText;
    private TextView nowTitleView;
    private TextView toneLabelView;
    private TextView scoreCardView;
    private Button tabSearchBtn, tabFavBtn, tabHistBtn, loginBtn, scoringBtn;
    private ImageView qrImageView;
    private TextView qrUrlView;

    private int activeTab = TAB_SEARCH;
    private String lastSearchQuery = "";
    private String searchNextToken = "";
    private final List<YouTubeClient.Song> currentResults = new ArrayList<>();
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

        buildUi();
        server = new KaraokeServer(this, this);
        server.start();
        refreshQrUi();
        refreshQueueUi();
        runDefaultSearch();
    }

    private void buildUi() {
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

        // HUD top-left banner (shown when overlay is hidden)
        hudBanner = new TextView(this);
        hudBanner.setTextColor(0xFFF2FBF9);
        hudBanner.setTextSize(15f);
        hudBanner.setPadding(dp(18), dp(10), dp(18), dp(10));
        hudBanner.setBackground(borderedCard(0xE6071714, 0xFF1B4D42, 14));
        hudBanner.setVisibility(View.GONE);
        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hudLp.leftMargin = dp(24);
        hudLp.topMargin = dp(20);
        root.addView(hudBanner, hudLp);

        // Score overlay card
        scoreCardView = new TextView(this);
        scoreCardView.setTextColor(0xFFF2FBF9);
        scoreCardView.setTextSize(26f);
        scoreCardView.setGravity(Gravity.CENTER);
        scoreCardView.setPadding(dp(40), dp(26), dp(40), dp(26));
        scoreCardView.setBackground(borderedCard(0xF20D2621, 0xFFDFEC2B, 22));
        scoreCardView.setVisibility(View.GONE);
        FrameLayout.LayoutParams scoreLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(scoreCardView, scoreLp);

        // Main Karaoke Hub Overlay (Emerald-Teal & Lime brand identity matching 2.svg)
        overlayRoot = new LinearLayout(this);
        overlayRoot.setOrientation(LinearLayout.VERTICAL);
        overlayRoot.setBackgroundColor(0xF2071714);
        overlayRoot.setPadding(dp(24), dp(18), dp(24), dp(18));

        // Top Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView brand = new TextView(this);
        brand.setText("CUraoke");
        brand.setTextColor(0xFFDFEC2B);
        brand.setTextSize(23f);
        brand.setTypeface(null, android.graphics.Typeface.BOLD);
        topBar.addView(brand);

        tabSearchBtn = makeTabButton("Tìm bài", v -> switchTab(TAB_SEARCH));
        tabFavBtn = makeTabButton("Yêu thích", v -> switchTab(TAB_FAV));
        tabHistBtn = makeTabButton("Lịch sử", v -> switchTab(TAB_HIST));
        loginBtn = makeTabButton("", v -> onLoginClicked());
        updateLoginButton();

        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabLp.leftMargin = dp(12);
        topBar.addView(tabSearchBtn, tabLp);
        topBar.addView(tabFavBtn, tabLp);
        topBar.addView(tabHistBtn, tabLp);

        View spacer = new View(this);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        topBar.addView(loginBtn, tabLp);

        overlayRoot.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Main split body
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        bodyLp.topMargin = dp(12);
        overlayRoot.addView(body, bodyLp);

        // Left column: Search + Chips + Keyboard + Song List
        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        body.addView(leftCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.63f));

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        searchInput = new EditText(this);
        searchInput.setHint("Nhập tên bài hát karaoke...");
        searchInput.setHintTextColor(0xFF8FB8AE);
        searchInput.setTextColor(0xFFF2FBF9);
        searchInput.setTextSize(15f);
        searchInput.setSingleLine(true);
        searchInput.setBackground(borderedCard(0xFF0D2621, 0xFF1B4D42, 12));
        searchInput.setPadding(dp(14), dp(8), dp(14), dp(8));
        searchRow.addView(searchInput, new LinearLayout.LayoutParams(0, dp(44), 1f));

        Button goSearchBtn = makePrimaryBtn("Tìm", v -> performSearch(searchInput.getText().toString()));
        LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        goLp.leftMargin = dp(8);
        searchRow.addView(goSearchBtn, goLp);

        Button toggleKbBtn = makeActionBtn("Bàn phím", 0xFF13352E, v ->
                keyboardBox.setVisibility(keyboardBox.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        searchRow.addView(toggleKbBtn, goLp);
        leftCol.addView(searchRow);

        // Filter chips
        LinearLayout chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] chips = {"Nhạc trẻ", "Trữ tình", "Tone nữ", "Tone nam", "Remix", "Song ca"};
        for (String ch : chips) {
            Button cb = makeActionBtn(ch, 0xFF0D2621, v -> {
                String base = searchInput.getText().toString().trim();
                String q = base.isEmpty() ? ("karaoke " + ch.toLowerCase()) : (base + " " + ch.toLowerCase());
                performSearch(q);
            });
            cb.setTextSize(12.5f);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
            clp.rightMargin = dp(8);
            chipsRow.addView(cb, clp);
        }
        LinearLayout.LayoutParams chipsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipsLp.topMargin = dp(8);
        leftCol.addView(chipsRow, chipsLp);

        // Compact D-pad Virtual Keyboard (hidden unless toggled or TV typing)
        keyboardBox = buildVirtualKeyboard();
        keyboardBox.setVisibility(View.GONE);
        leftCol.addView(keyboardBox);

        statusText = new TextView(this);
        statusText.setTextColor(0xFFA0A6B8);
        statusText.setTextSize(13f);
        statusText.setPadding(0, dp(6), 0, dp(4));
        leftCol.addView(statusText);

        ScrollView listScroll = new ScrollView(this);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(listContainer);
        leftCol.addView(listScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Right column: QR + Now Playing + Controls + Queue
        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setBackground(borderedCard(0xFF0D2621, 0xFF1B4D42, 16));
        rightCol.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.35f);
        rightLp.leftMargin = dp(18);
        body.addView(rightCol, rightLp);

        // QR Header
        LinearLayout qrRow = new LinearLayout(this);
        qrRow.setOrientation(LinearLayout.HORIZONTAL);
        qrRow.setGravity(Gravity.CENTER_VERTICAL);
        qrImageView = new ImageView(this);
        qrImageView.setBackgroundColor(Color.WHITE);
        qrImageView.setPadding(dp(2), dp(2), dp(2), dp(2));
        qrRow.addView(qrImageView, new LinearLayout.LayoutParams(dp(116), dp(116)));

        LinearLayout qrInfo = new LinearLayout(this);
        qrInfo.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams qiLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        qiLp.leftMargin = dp(12);
        TextView qrTitle = new TextView(this);
        qrTitle.setText("Quét QR chọn bài bằng điện thoại");
        qrTitle.setTextColor(Color.WHITE);
        qrTitle.setTextSize(14f);
        qrTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        qrUrlView = new TextView(this);
        qrUrlView.setTextColor(0xFF8C94A8);
        qrUrlView.setTextSize(11.5f);
        qrInfo.addView(qrTitle);
        qrInfo.addView(qrUrlView);
        qrRow.addView(qrInfo, qiLp);
        rightCol.addView(qrRow);

        nowTitleView = new TextView(this);
        nowTitleView.setText("Chưa có bài đang phát");
        nowTitleView.setTextColor(0xFF93E2E7);
        nowTitleView.setTextSize(13.5f);
        nowTitleView.setMaxLines(2);
        nowTitleView.setEllipsize(TextUtils.TruncateAt.END);
        nowTitleView.setPadding(0, dp(10), 0, dp(8));
        rightCol.addView(nowTitleView);

        // Quick playback & Tone controls
        LinearLayout ctlRow = new LinearLayout(this);
        ctlRow.setOrientation(LinearLayout.HORIZONTAL);
        ctlRow.setGravity(Gravity.CENTER_VERTICAL);
        Button pauseB = makeActionBtn("Dừng", 0xFF13352E, v -> togglePause());
        Button nextB = makeActionBtn("Qua bài", 0xFF13352E, v -> playNext());
        Button toneDownB = makeActionBtn("T−", 0xFF13352E, v -> setTone(toneSemitones - 0.5f));
        Button toneUpB = makeActionBtn("T+", 0xFF13352E, v -> setTone(toneSemitones + 0.5f));
        scoringBtn = makeActionBtn("Điểm", 0xFF066551, v -> setScoring(!scoringEnabled));

        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        cLp.rightMargin = dp(6);
        ctlRow.addView(pauseB, cLp);
        ctlRow.addView(nextB, cLp);
        ctlRow.addView(toneDownB, cLp);
        ctlRow.addView(toneUpB, cLp);
        ctlRow.addView(scoringBtn, cLp);
        rightCol.addView(ctlRow);

        toneLabelView = new TextView(this);
        toneLabelView.setText("Tone gốc: 0 · Nhấn OK khi hát để tạm dừng");
        toneLabelView.setTextColor(0xFF8C94A8);
        toneLabelView.setTextSize(11.5f);
        toneLabelView.setPadding(0, dp(6), 0, dp(8));
        rightCol.addView(toneLabelView);

        TextView qHead = new TextView(this);
        qHead.setText("DANH SÁCH CHỜ");
        qHead.setTextColor(0xFFB5BCCE);
        qHead.setTextSize(12.5f);
        qHead.setTypeface(null, android.graphics.Typeface.BOLD);
        rightCol.addView(qHead);

        ScrollView qScroll = new ScrollView(this);
        queueContainer = new LinearLayout(this);
        queueContainer.setOrientation(LinearLayout.VERTICAL);
        qScroll.addView(queueContainer);
        rightCol.addView(qScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(overlayRoot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
        highlightTabs();
    }

    private LinearLayout buildVirtualKeyboard() {
        LinearLayout kb = new LinearLayout(this);
        kb.setOrientation(LinearLayout.VERTICAL);
        kb.setBackground(roundBg(0xFF141824, 10));
        kb.setPadding(dp(6), dp(6), dp(6), dp(6));
        String[] rows = {
                "1 2 3 4 5 6 7 8 9 0",
                "Q W E R T Y U I O P",
                "A S D F G H J K L",
                "Z X C V B N M SPACE ⌫ TÌM"
        };
        for (String r : rows) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (String key : r.split(" ")) {
                Button b = makeActionBtn(key.equals("SPACE") ? "␣" : key, 0xFF23293B, v -> {
                    String cur = searchInput.getText().toString();
                    if ("⌫".equals(key)) {
                        if (!cur.isEmpty()) searchInput.setText(cur.substring(0, cur.length() - 1));
                    } else if ("SPACE".equals(key)) {
                        searchInput.setText(cur + " ");
                    } else if ("TÌM".equals(key)) {
                        keyboardBox.setVisibility(View.GONE);
                        performSearch(cur);
                    } else {
                        searchInput.setText(cur + key.toLowerCase());
                    }
                    searchInput.setSelection(searchInput.getText().length());
                });
                b.setTextSize(12f);
                b.setPadding(dp(6), 0, dp(6), 0);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, dp(32), key.length() > 1 ? 1.8f : 1f);
                lp.setMargins(dp(2), dp(2), dp(2), dp(2));
                row.addView(b, lp);
            }
            kb.addView(row);
        }
        return kb;
    }

    private Button makeTabButton(String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(13.5f);
        b.setPadding(dp(14), dp(6), dp(14), dp(6));
        b.setBackground(focusableBg(0xFF1F2536, 18));
        b.setOnClickListener(click);
        b.setFocusable(true);
        return b;
    }

    private Button makeActionBtn(String text, int bgColor, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(13f);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setPadding(dp(12), dp(4), dp(12), dp(4));
        b.setBackground(focusableBg(bgColor, 10));
        b.setOnClickListener(click);
        b.setFocusable(true);
        return b;
    }

    private Button makePrimaryBtn(String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(0xFF071714);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        b.setTextSize(13f);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setPadding(dp(14), dp(4), dp(14), dp(4));
        b.setBackground(focusableBg(0xFFDFEC2B, 10));
        b.setOnClickListener(click);
        b.setFocusable(true);
        return b;
    }

    private GradientDrawable borderedCard(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setStroke(dp(1), strokeColor);
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private StateListDrawable focusableBg(int normalColor, int radiusDp) {
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(normalColor);
        focused.setCornerRadius(dp(radiusDp));
        focused.setStroke(dp(2), Color.WHITE);

        GradientDrawable normal = roundBg(normalColor, radiusDp);
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    private GradientDrawable roundBg(int color, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void switchTab(int tab) {
        activeTab = tab;
        highlightTabs();
        if (tab == TAB_SEARCH) {
            renderSongList(currentResults);
        } else {
            loadLibraryTab(tab == TAB_FAV);
        }
    }

    private void highlightTabs() {
        tabSearchBtn.setBackground(focusableBg(activeTab == TAB_SEARCH ? 0xFF066551 : 0xFF0D2621, 18));
        tabFavBtn.setBackground(focusableBg(activeTab == TAB_FAV ? 0xFF066551 : 0xFF0D2621, 18));
        tabHistBtn.setBackground(focusableBg(activeTab == TAB_HIST ? 0xFF066551 : 0xFF0D2621, 18));
    }

    private void onLoginClicked() {
        if (YouTubeClient.isLoggedIn(this)) {
            YouTubeClient.logout(this);
            updateLoginButton();
            Toast.makeText(this, "Đã đăng xuất tài khoản YouTube", Toast.LENGTH_SHORT).show();
        } else {
            startActivityForResult(new Intent(this, YouTubeLoginActivity.class), REQ_YT_LOGIN);
        }
    }

    private void updateLoginButton() {
        boolean logged = YouTubeClient.isLoggedIn(this);
        loginBtn.setText(logged ? "YouTube: Đã đăng nhập ✓" : "Đăng nhập YouTube");
        loginBtn.setBackground(focusableBg(logged ? 0xFF066551 : 0xFF13352E, 18));
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateLoginButton();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_YT_LOGIN) {
            updateLoginButton();
            if (activeTab != TAB_SEARCH) loadLibraryTab(activeTab == TAB_FAV);
        }
    }

    private void runDefaultSearch() {
        performSearch("karaoke nhạc trẻ hit");
    }

    private void performSearch(final String rawQuery) {
        final String q = rawQuery == null ? "" : rawQuery.trim();
        if (q.isEmpty()) return;
        final String finalQ = q.toLowerCase().contains("karaoke") ? q : (q + " karaoke");
        lastSearchQuery = finalQ;
        searchNextToken = "";
        activeTab = TAB_SEARCH;
        highlightTabs();
        statusText.setText("Đang tìm: " + finalQ + "...");
        new Thread(() -> {
            YouTubeClient.SearchPage page = YouTubeClient.searchPage(finalQ, null);
            main.post(() -> {
                currentResults.clear();
                currentResults.addAll(page.songs);
                searchNextToken = page.nextToken;
                statusText.setText(page.songs.isEmpty() ? "Không tìm thấy kết quả" : ("Tìm thấy " + page.songs.size() + " bài"));
                if (activeTab == TAB_SEARCH) renderSongList(currentResults);
            });
        }, "curaoke-search").start();
    }

    private void loadMoreSearchResults() {
        if (searchNextToken == null || searchNextToken.isEmpty()) return;
        final String tok = searchNextToken;
        searchNextToken = "";
        statusText.setText("Đang tải thêm kết quả...");
        new Thread(() -> {
            YouTubeClient.SearchPage page = YouTubeClient.searchPage(lastSearchQuery, tok);
            main.post(() -> {
                currentResults.addAll(page.songs);
                searchNextToken = page.nextToken;
                statusText.setText("Đang hiển thị " + currentResults.size() + " bài");
                if (activeTab == TAB_SEARCH) renderSongList(currentResults);
            });
        }, "curaoke-more").start();
    }

    private void loadLibraryTab(final boolean fav) {
        statusText.setText(fav ? "Đang tải Yêu thích..." : "Đang tải Lịch sử...");
        new Thread(() -> {
            List<YouTubeClient.Song> list = YouTubeClient.getMergedLibrary(this, fav);
            main.post(() -> {
                statusText.setText(list.isEmpty()
                        ? (fav ? "Chưa có bài hát yêu thích" : "Chưa có lịch sử hát")
                        : (list.size() + " bài"));
                renderSongList(list);
            });
        }, "curaoke-lib").start();
    }

    private void renderSongList(List<YouTubeClient.Song> list) {
        listContainer.removeAllViews();
        for (YouTubeClient.Song s : list) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(8), dp(10), dp(8));
            row.setBackground(borderedCard(0xFF0D2621, 0x881B4D42, 12));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(8);

            ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackgroundColor(0xFF27273B);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(88), dp(50));
            tlp.rightMargin = dp(10);
            row.addView(thumb, tlp);
            loadThumbAsync(s.id, thumb);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            TextView tvT = new TextView(this);
            tvT.setText(s.title);
            tvT.setTextColor(0xFFF8FAFC);
            tvT.setTextSize(14f);
            tvT.setMaxLines(2);
            tvT.setEllipsize(TextUtils.TruncateAt.END);
            TextView tvSub = new TextView(this);
            String sub = (s.len.isEmpty() ? "" : s.len + " · ") + s.channel;
            tvSub.setText(sub);
            tvSub.setTextColor(0xFF94A3B8);
            tvSub.setTextSize(11.5f);
            info.addView(tvT);
            info.addView(tvSub);
            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            boolean isFav = YouTubeClient.isFavorite(this, s.id);
            Button favB = makeActionBtn(isFav ? "Đã lưu" : "Lưu", isFav ? 0xFF066551 : 0xFF13352E, null);
            favB.setOnClickListener(v -> {
                boolean nowFav = YouTubeClient.toggleFavorite(this, s);
                favB.setText(nowFav ? "Đã lưu" : "Lưu");
                favB.setBackground(focusableBg(nowFav ? 0xFF066551 : 0xFF13352E, 10));
            });

            Button addB = makeActionBtn("+ Chờ", 0xFF13352E, v -> {
                addSong(s);
                Toast.makeText(this, "Đã thêm vào hàng chờ", Toast.LENGTH_SHORT).show();
            });
            Button playB = makePrimaryBtn("Hát ngay", v -> playSongNow(s));

            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
            blp.leftMargin = dp(8);
            row.addView(favB, blp);
            row.addView(addB, blp);
            row.addView(playB, blp);
            listContainer.addView(row, rlp);
        }
        if (activeTab == TAB_SEARCH && searchNextToken != null && !searchNextToken.isEmpty()) {
            Button moreBtn = makeActionBtn("Tải thêm kết quả", 0xFF066551, v -> loadMoreSearchResults());
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
            mlp.topMargin = dp(4);
            mlp.bottomMargin = dp(10);
            listContainer.addView(moreBtn, mlp);
        }
    }

    private void loadThumbAsync(final String videoId, final ImageView target) {
        if (videoId == null || videoId.isEmpty()) return;
        Bitmap cached = thumbCache.get(videoId);
        if (cached != null && !cached.isRecycled()) {
            target.setImageBitmap(cached);
            return;
        }
        target.setTag(videoId);
        new Thread(() -> {
            try {
                java.net.URL u = new java.net.URL("https://i.ytimg.com/vi/" + videoId + "/mqdefault.jpg");
                java.net.HttpURLConnection conn = (java.net.HttpURLConnection) u.openConnection();
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(5000);
                if (conn.getResponseCode() == 200) {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = 2;
                    opts.inPreferredConfig = Bitmap.Config.RGB_565;
                    Bitmap bmp = BitmapFactory.decodeStream(conn.getInputStream(), null, opts);
                    conn.disconnect();
                    if (bmp != null) {
                        thumbCache.put(videoId, bmp);
                        main.post(() -> {
                            if (videoId.equals(target.getTag())) {
                                target.setImageBitmap(bmp);
                            }
                        });
                        return;
                    }
                }
                conn.disconnect();
            } catch (Throwable ignored) {
            }
        }, "curaoke-thumb").start();
    }

    private void refreshQrUi() {
        String url = server.getQrUrl();
        qrUrlView.setText(url);
        Bitmap bmp = QrGenerator.encode(url, dp(160));
        if (bmp != null) qrImageView.setImageBitmap(bmp);
    }

    private void refreshQueueUi() {
        main.post(() -> {
            nowTitleView.setText(currentSong != null ? ("Đang phát: " + currentSong.title) : "Chưa có bài đang phát");
            queueContainer.removeAllViews();
            List<YouTubeClient.Song> snap;
            synchronized (queue) {
                snap = new ArrayList<>(queue);
            }
            if (snap.isEmpty()) {
                TextView empty = new TextView(this);
                empty.setText("Trống — chọn bài hoặc quét QR");
                empty.setTextColor(0xFF70778A);
                empty.setTextSize(12.5f);
                empty.setPadding(0, dp(10), 0, 0);
                queueContainer.addView(empty);
                return;
            }
            for (int i = 0; i < snap.size(); i++) {
                final YouTubeClient.Song s = snap.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(6), 0, dp(6));
                TextView tv = new TextView(this);
                tv.setText((i + 1) + ". " + s.title);
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(12.5f);
                tv.setMaxLines(1);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                Button delB = makeActionBtn("✕", 0xFF282E42, v -> removeQueued(s.key));
                delB.setTextSize(11f);
                row.addView(delB, new LinearLayout.LayoutParams(dp(30), dp(28)));
                queueContainer.addView(row);
            }
        });
    }

    private void playSongNow(final YouTubeClient.Song song) {
        if (song == null) return;
        currentSong = song;
        YouTubeClient.recordHistory(this, song);
        main.post(() -> {
            overlayRoot.setVisibility(View.GONE);
            showHud("Đang tải: " + song.title, 3000);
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
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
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
                            null, new java.io.ByteArrayInputStream(new byte[0]));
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
        String h = host.toLowerCase(java.util.Locale.US);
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
                + "if(v.readyState>=2&&!v.muted&&v.videoWidth>0){CUraokeBridge.onVideoReady();}"
                + "CUraokeBridge.onTime(Math.floor((v.currentTime||0)*1000),Math.floor((v.duration||0)*1000),!!v.paused);"
                + "},500);}"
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
                fallbackWebView.setAlpha(1f);
            }
        }, 4000L);
        showHud("Đang tải HD: " + (currentSong != null ? currentSong.title : ""), 3500);
    }

    private final class WebBridge {
        @JavascriptInterface
        public void onVideoReady() {
            main.post(() -> {
                if (usingWebPlayer && fallbackWebView != null && fallbackWebView.getAlpha() < 1f) {
                    fallbackWebView.setAlpha(1f);
                    showHud("♪ " + (currentSong != null ? currentSong.title : "") + " · OK: Tạm dừng · ◀: Chọn bài", 3500);
                }
            });
        }

        @JavascriptInterface
        public void onTime(int pos, int dur, boolean paused) {
            webPosMs = pos;
            webDurMs = dur;
            webPaused = paused;
        }

        @JavascriptInterface
        public void onEnded() {
            main.post(() -> onSongCompleted());
        }

        @JavascriptInterface
        public void onEmbedError() {
            main.post(() -> {
                if (usingWebPlayer && currentSong != null && fallbackWebView != null) {
                    fallbackWebView.loadUrl("https://m.youtube.com/watch?v=" + currentSong.id);
                }
            });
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
                showHud("♪ " + (currentSong != null ? currentSong.title : "") + " · OK: Tạm dừng · ◀: Chọn bài", 4000);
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
            Toast.makeText(this, "Không phát được video", Toast.LENGTH_SHORT).show();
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
            try {
                mediaPlayer.stop();
            } catch (Throwable ignored) {
            }
            try {
                mediaPlayer.release();
            } catch (Throwable ignored) {
            }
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
                overlayRoot.setVisibility(View.VISIBLE);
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
            toneLabelView.setText("Tone hiện tại: " + label + " nửa cung");
            showHud("Tone: " + label, 2500);
        });
    }

    @Override
    public void setScoring(boolean on) {
        scoringEnabled = on;
        main.post(() -> scoringBtn.setBackground(focusableBg(on ? 0xFF066551 : 0xFF13352E, 10)));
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
            boolean overlayOpen = overlayRoot.getVisibility() == View.VISIBLE;
            if (kc == KeyEvent.KEYCODE_BACK) {
                if (overlayOpen && currentSong != null) {
                    overlayRoot.setVisibility(View.GONE);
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
            if (!overlayOpen) {
                if (kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER
                        || kc == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                    togglePause();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_UP
                        || kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    overlayRoot.setVisibility(View.VISIBLE);
                    return true;
                }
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
