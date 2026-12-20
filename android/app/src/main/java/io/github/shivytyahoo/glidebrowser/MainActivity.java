package io.github.shivytyahoo.glidebrowser;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import io.github.shivytyahoo.glidebrowser.core.DashPlaylist;
import io.github.shivytyahoo.glidebrowser.core.HlsPlaylist;
import io.github.shivytyahoo.glidebrowser.core.PageSourceExtractor;
import io.github.shivytyahoo.glidebrowser.core.YouTubeExtractor;
import io.github.shivytyahoo.glidebrowser.vpn.PoolClient;
import io.github.shivytyahoo.glidebrowser.vpn.StealthLink;

import java.io.ByteArrayInputStream;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * GlideBrowser: a lightweight hand-written Android browser with built-in
 * video download (LinkGrab method). No libraries, programmatic UI.
 */
public class MainActivity extends Activity {
    private static final int COLOR_BG = 0xFF10131A;
    private static final int COLOR_SURFACE = 0xFF1B2029;
    private static final int COLOR_SURFACE2 = 0xFF252B37;
    private static final int COLOR_TEXT = 0xFFF2F4F8;
    private static final int COLOR_MUTED = 0xFF9AA3B2;
    private static final int COLOR_ACCENT = 0xFFFF7A1A;
    private static final int COLOR_ACCENT_TEXT = 0xFF1A1206;
    private static final int COLOR_TEAL = 0xFF2DD4BF;
    private static final String HOME = "about:home";
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final String[] ENGINES = {"Google", "DuckDuckGo", "Bing", "Brave"};
    private static final String[] ENGINE_URLS = {
            "https://www.google.com/search?q=",
            "https://duckduckgo.com/?q=",
            "https://www.bing.com/search?q=",
            "https://search.brave.com/search?q="};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Store store;
    private final List<Tab> tabs = new ArrayList<Tab>();
    private int currentTab;

    private FrameLayout webContainer;
    private LinearLayout homeView;
    private LinearLayout overlayPanel;
    private LinearLayout findBar;
    private LinearLayout suggestBox;
    private EditText omnibox;
    private TextView lockView;
    private TextView reloadView;
    private ProgressBar pageProgress;
    private TextView tabsButton;
    private TextView backButton;
    private TextView forwardButton;
    private Button videoChip;
    private LinearLayout downloadBar;
    private TextView downloadText;
    private ProgressBar downloadProgress;
    private Button pauseButton;
    private boolean vpnPanelOpen;
    private String vpnSearchQuery = "";
    private FrameLayout fullscreenContainer;
    private View fullscreenView;
    private WebChromeClient.CustomViewCallback fullscreenCallback;
    private ValueCallback<Uri[]> fileCallback;

    private static final class Tab {
        WebView web;
        String url = HOME;
        String title = "New tab";
        boolean incognito;
        boolean desktop;
        // Cached on the main thread at creation / UA toggle.
        // Background probe threads must NEVER touch the WebView
        // (getSettings() off-thread crashed 1.2.3: glide-derived /
        // glide-api); they read this volatile copy instead.
        volatile String userAgent;
        int blocked;
        // Sniff/probe threads add candidates while the UI thread
        // iterates them on download tap: this map MUST be
        // synchronized and every iteration must use a snapshot,
        // otherwise ConcurrentModificationException crashes the
        // app the moment download is tapped on a busy page.
        final Map<String, Candidate> candidates =
                Collections.synchronizedMap(
                        new LinkedHashMap<String, Candidate>());
        // Currently playing <video> binding (exact-video download).
        String playingSrc = "";
        String playingTitle = "";
        long playingDurationMs = -1;
        int playingWidth;
        int playingHeight;
        boolean videoPlaying;
        long playingUpdatedMs;
        String lastSegmentUrl = "";
        long lastSegmentMs;
        // LinkGrab-depth sniff state: dedupe for media-request logs,
        // segment-derived playlist probes, embed/API/page-source
        // probes, and rejected-candidate logs.
        final java.util.Set<String> mediaSeen =
                new java.util.HashSet<String>();
        final java.util.Set<String> probedSegmentDirs =
                new java.util.HashSet<String>();
        final java.util.Set<String> probedEmbeds =
                new java.util.HashSet<String>();
        final java.util.Set<String> probedApis =
                new java.util.HashSet<String>();
        final java.util.Set<String> pageSourceDone =
                new java.util.HashSet<String>();
        final java.util.Set<String> rejectedSeen =
                new java.util.HashSet<String>();
        String lastBindLog = "";
        int mseAppends;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        installCrashGuard();
        store = new Store(this);
        getWindow().setStatusBarColor(COLOR_BG);
        getWindow().setNavigationBarColor(COLOR_BG);
        buildUi();
        createNotificationChannel();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
        }
        String intentUrl = urlFromIntent(getIntent());
        if (intentUrl != null) {
            openTab(intentUrl, false);
        } else {
            List<String> saved = store.savedTabs();
            if (saved.isEmpty()) {
                openTab(HOME, false);
            } else {
                for (String u : saved) addTab(u, false, false);
                currentTab = Math.min(store.savedTabIndex(), tabs.size() - 1);
                if (currentTab < 0) currentTab = 0;
                showTab(currentTab);
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String action = intent.getStringExtra("glide_action");
        if ("pause".equals(action)) {
            DownloadEngine.pause();
            updateDownloadBar();
            return;
        }
        if ("resume".equals(action)) {
            DownloadEngine.resume();
            updateDownloadBar();
            return;
        }
        if ("cancel".equals(action)) {
            DownloadEngine.cancel();
            return;
        }
        if ("vpn_disconnect".equals(action)) {
            VpnController.disconnect(this);
            toast("VPN disconnected");
            return;
        }
        String url = urlFromIntent(intent);
        if (url != null) openTab(url, false);
    }

    private String urlFromIntent(Intent intent) {
        if (intent == null) return null;
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            return intent.getData().toString();
        }
        if ("android.intent.action.WEB_SEARCH".equals(intent.getAction())) {
            String q = intent.getStringExtra("query");
            if (q != null) return searchUrl(q);
        }
        return null;
    }

    @Override
    protected void onPause() {
        super.onPause();
        List<String> urls = new ArrayList<String>();
        for (Tab t : tabs) {
            if (!t.incognito) urls.add(t.url);
        }
        store.saveTabs(urls, currentTab);
        Tab t = tab();
        if (t != null && t.web != null) t.web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Tab t = tab();
        if (t != null && t.web != null) t.web.onResume();
    }

    @Override
    protected void onDestroy() {
        for (Tab t : tabs) {
            if (t.web != null) t.web.destroy();
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------ UI build

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable roundedStroke(int color, int radiusDp,
                                           int strokeColor) {
        GradientDrawable d = rounded(color, radiusDp);
        d.setStroke(Math.max(1, dp(1)), strokeColor);
        return d;
    }

    /** Small status pill, e.g. VPN On / Off, adblock count. */
    private TextView statusChip(String label, boolean on) {
        TextView chip = text(label, 11, on ? COLOR_TEAL : COLOR_MUTED, true);
        chip.setSingleLine(true);
        chip.setPadding(dp(9), dp(4), dp(9), dp(4));
        chip.setBackground(roundedStroke(on ? 0xFF123B36 : COLOR_SURFACE2,
                20, on ? 0xFF1F5C52 : COLOR_SURFACE2));
        return chip;
    }

    /** Rounded icon tile used across menu/settings/list rows. */
    private TextView iconTile(String glyph, int bgColor, int fgColor) {
        TextView tile = text(glyph, 19, fgColor, false);
        tile.setGravity(Gravity.CENTER);
        tile.setBackground(rounded(bgColor, 14));
        return tile;
    }

    private TextView sectionTitle(String title) {
        TextView t = text(title, 13, COLOR_MUTED, true);
        t.setLetterSpacing(0.08f);
        return t;
    }

    private LinearLayout emptyState(String glyph, String title,
                                    String subtitle) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(rounded(COLOR_SURFACE, 18));
        box.setPadding(dp(20), dp(26), dp(20), dp(26));
        TextView icon = text(glyph, 30, COLOR_TEAL, false);
        icon.setGravity(Gravity.CENTER);
        box.addView(icon);
        TextView head = text(title, 16, COLOR_TEXT, true);
        head.setGravity(Gravity.CENTER);
        box.addView(head, matchWrap(10));
        TextView sub = text(subtitle, 13, COLOR_MUTED, false);
        sub.setGravity(Gravity.CENTER);
        box.addView(sub, matchWrap(4));
        return box;
    }

    private void styleDialog(AlertDialog dialog) {
        if (dialog == null || dialog.getWindow() == null) return;
        dialog.getWindow().setBackgroundDrawable(
                rounded(COLOR_SURFACE, 20));
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String label, boolean primary) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setTextSize(15);
        b.setTextColor(primary ? COLOR_ACCENT_TEXT : COLOR_TEXT);
        b.setBackground(rounded(primary ? COLOR_ACCENT : COLOR_SURFACE2, 14));
        b.setPadding(dp(14), dp(11), dp(14), dp(11));
        b.setMinHeight(dp(44));
        return b;
    }

    private TextView iconButton(String glyph) {
        TextView t = text(glyph, 20, COLOR_TEXT, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(6), dp(8), dp(6), dp(8));
        return t;
    }

    private LinearLayout.LayoutParams matchWrap(int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(topDp);
        return p;
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(COLOR_BG);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);

        // Omnibox row
        LinearLayout omniRow = new LinearLayout(this);
        omniRow.setOrientation(LinearLayout.HORIZONTAL);
        omniRow.setGravity(Gravity.CENTER_VERTICAL);
        omniRow.setPadding(dp(10), dp(8), dp(10), dp(4));
        LinearLayout omniBox = new LinearLayout(this);
        omniBox.setOrientation(LinearLayout.HORIZONTAL);
        omniBox.setGravity(Gravity.CENTER_VERTICAL);
        omniBox.setBackground(roundedStroke(COLOR_SURFACE, 24, COLOR_SURFACE2));
        omniBox.setPadding(dp(14), 0, dp(6), 0);
        lockView = text("⌂", 15, COLOR_TEAL, false);
        omniBox.addView(lockView);
        omnibox = new EditText(this);
        omnibox.setHint("Search or type URL");
        omnibox.setHintTextColor(COLOR_MUTED);
        omnibox.setTextColor(COLOR_TEXT);
        omnibox.setTextSize(15);
        omnibox.setSingleLine(true);
        omnibox.setBackgroundColor(Color.TRANSPARENT);
        omnibox.setImeOptions(EditorInfo.IME_ACTION_GO);
        omnibox.setPadding(dp(8), dp(11), dp(4), dp(11));
        omnibox.setSelectAllOnFocus(true);
        omniBox.addView(omnibox, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        reloadView = iconButton("↻");
        reloadView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Tab t = tab();
                if (t == null || HOME.equals(t.url)) return;
                if (pageProgress.getVisibility() == View.VISIBLE) {
                    t.web.stopLoading();
                } else {
                    t.web.reload();
                }
            }
        });
        omniBox.addView(reloadView);
        omniRow.addView(omniBox, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView newTabBtn = iconButton("＋");
        newTabBtn.setTextSize(22);
        newTabBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openTab(HOME, false); }
        });
        omniRow.addView(newTabBtn);
        column.addView(omniRow);

        pageProgress = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        pageProgress.setMax(100);
        pageProgress.setVisibility(View.GONE);
        column.addView(pageProgress, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        suggestBox = new LinearLayout(this);
        suggestBox.setOrientation(LinearLayout.VERTICAL);
        suggestBox.setBackgroundColor(COLOR_SURFACE);
        suggestBox.setVisibility(View.GONE);
        column.addView(suggestBox);

        omnibox.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId,
                                                    KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_GO
                        || actionId == EditorInfo.IME_ACTION_SEARCH) {
                    navigate(omnibox.getText().toString());
                    return true;
                }
                return false;
            }
        });
        omnibox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                if (omnibox.hasFocus()) showSuggestions(s.toString());
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        omnibox.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean hasFocus) {
                if (!hasFocus) suggestBox.setVisibility(View.GONE);
            }
        });

        // Web area
        FrameLayout webArea = new FrameLayout(this);
        webContainer = new FrameLayout(this);
        webArea.addView(webContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        homeView = buildHome();
        webArea.addView(homeView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        videoChip = button("⬇ Video", true);
        videoChip.setBackground(roundedStroke(COLOR_ACCENT, 24, 0xFFFF9A4D));
        videoChip.setTextSize(15);
        videoChip.setPadding(dp(18), dp(10), dp(18), dp(10));
        videoChip.setVisibility(View.GONE);
        FrameLayout.LayoutParams chipParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        chipParams.gravity = Gravity.BOTTOM | Gravity.END;
        chipParams.setMargins(0, 0, dp(14), dp(14));
        videoChip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onVideoChip(); }
        });
        webArea.addView(videoChip, chipParams);
        column.addView(webArea, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Find bar
        findBar = new LinearLayout(this);
        findBar.setOrientation(LinearLayout.HORIZONTAL);
        findBar.setGravity(Gravity.CENTER_VERTICAL);
        findBar.setBackgroundColor(COLOR_SURFACE);
        findBar.setPadding(dp(10), dp(4), dp(6), dp(4));
        final EditText findInput = new EditText(this);
        findInput.setHint("Find in page");
        findInput.setHintTextColor(COLOR_MUTED);
        findInput.setTextColor(COLOR_TEXT);
        findInput.setSingleLine(true);
        findInput.setBackgroundColor(Color.TRANSPARENT);
        findInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                Tab t = tab();
                if (t != null && s.length() > 0) t.web.findAllAsync(s.toString());
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        findBar.addView(findInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView findPrev = iconButton("↑");
        findPrev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Tab t = tab(); if (t != null) t.web.findNext(false);
            }
        });
        TextView findNext = iconButton("↓");
        findNext.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Tab t = tab(); if (t != null) t.web.findNext(true);
            }
        });
        TextView findClose = iconButton("✕");
        findClose.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                findBar.setVisibility(View.GONE);
                Tab t = tab(); if (t != null) t.web.clearMatches();
            }
        });
        findBar.addView(findPrev);
        findBar.addView(findNext);
        findBar.addView(findClose);
        findBar.setVisibility(View.GONE);
        column.addView(findBar);

        // Download bar
        downloadBar = new LinearLayout(this);
        downloadBar.setOrientation(LinearLayout.VERTICAL);
        downloadBar.setBackgroundColor(COLOR_SURFACE);
        downloadBar.setPadding(dp(16), dp(12), dp(16), dp(12));
        downloadText = text("", 14, COLOR_TEXT, true);
        downloadText.setSingleLine(true);
        downloadBar.addView(downloadText);
        downloadProgress = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        downloadProgress.setMax(100);
        LinearLayout.LayoutParams dpParams = matchWrap(6);
        downloadBar.addView(downloadProgress, dpParams);
        LinearLayout dlButtons = new LinearLayout(this);
        dlButtons.setOrientation(LinearLayout.HORIZONTAL);
        pauseButton = button("Pause", false);
        pauseButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (DownloadEngine.isPaused()) DownloadEngine.resume();
                else DownloadEngine.pause();
                updateDownloadBar();
            }
        });
        Button cancelBtn = button("Cancel", false);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { DownloadEngine.cancel(); }
        });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        half.rightMargin = dp(8);
        dlButtons.addView(pauseButton, half);
        dlButtons.addView(cancelBtn, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        downloadBar.addView(dlButtons, matchWrap(8));
        downloadBar.setVisibility(View.GONE);
        column.addView(downloadBar);

        // Bottom bar
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setBackgroundColor(COLOR_SURFACE);
        bottom.setPadding(dp(6), dp(2), dp(6), dp(2));
        backButton = iconButton("‹");
        backButton.setTextSize(28);
        backButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { goBack(); }
        });
        forwardButton = iconButton("›");
        forwardButton.setTextSize(28);
        forwardButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Tab t = tab();
                if (t != null && t.web.canGoForward()) t.web.goForward();
            }
        });
        TextView homeBtn = iconButton("⌂");
        homeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { loadInTab(tab(), HOME); }
        });
        TextView menuBtn = iconButton("☰");
        menuBtn.setTextSize(22);
        menuBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMenu(); }
        });
        TextView downloadBtn = iconButton("⬇");
        downloadBtn.setTextSize(20);
        downloadBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showDownloadsPanel(); }
        });
        tabsButton = iconButton("1");
        tabsButton.setTextSize(15);
        tabsButton.setBackground(rounded(COLOR_SURFACE2, 8));
        tabsButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showTabSwitcher(); }
        });
        View[] bottomItems = {backButton, homeBtn, menuBtn, downloadBtn, tabsButton};
        for (View item : bottomItems) {
            bottom.addView(item, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        column.addView(bottom);

        root.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        overlayPanel = new LinearLayout(this);
        overlayPanel.setOrientation(LinearLayout.VERTICAL);
        overlayPanel.setBackgroundColor(COLOR_BG);
        overlayPanel.setVisibility(View.GONE);
        root.addView(overlayPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        fullscreenContainer = new FrameLayout(this);
        fullscreenContainer.setBackgroundColor(Color.BLACK);
        fullscreenContainer.setVisibility(View.GONE);
        root.addView(fullscreenContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // Keep the whole UI clear of the status bar (top) and the
        // navigation bar (bottom) on edge-to-edge devices.
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public android.view.WindowInsets onApplyWindowInsets(
                    View v, android.view.WindowInsets insets) {
                v.setPadding(insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
                return insets;
            }
        });
        setContentView(root);
    }

    private LinearLayout buildHome() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout home = new LinearLayout(this);
        home.setOrientation(LinearLayout.VERTICAL);
        home.setPadding(dp(22), dp(36), dp(22), dp(24));
        GradientDrawable gradient = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF1D7A8C, 0xFF173B4A, COLOR_BG});
        home.setBackground(gradient);
        TextView logo = text("GlideBrowser", 34, COLOR_TEXT, true);
        logo.setGravity(Gravity.CENTER);
        home.addView(logo);
        TextView sub = text("Fast, light, ad-blocked. Video download built in.",
                14, COLOR_MUTED, false);
        sub.setGravity(Gravity.CENTER);
        home.addView(sub, matchWrap(4));
        LinearLayout homeChips = new LinearLayout(this);
        homeChips.setOrientation(LinearLayout.HORIZONTAL);
        homeChips.setGravity(Gravity.CENTER);
        homeChips.addView(statusChip(VpnController.isConnected()
                ? "🛡 VPN On" : "🛡 VPN Off", VpnController.isConnected()));
        TextView adChip = statusChip(store.adBlock()
                ? "🚫 Adblock On" : "🚫 Adblock Off", store.adBlock());
        LinearLayout.LayoutParams adChipParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        adChipParams.leftMargin = dp(8);
        homeChips.addView(adChip, adChipParams);
        home.addView(homeChips, matchWrap(14));

        final EditText search = new EditText(this);
        search.setHint("🛡  Search the web");
        search.setHintTextColor(COLOR_MUTED);
        search.setTextColor(COLOR_TEXT);
        search.setTextSize(16);
        search.setSingleLine(true);
        search.setBackground(roundedStroke(COLOR_SURFACE, 26, COLOR_SURFACE2));
        search.setPadding(dp(20), dp(14), dp(20), dp(14));
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId,
                                                    KeyEvent event) {
                navigate(search.getText().toString());
                search.setText("");
                return true;
            }
        });
        home.addView(search, matchWrap(26));

        String[][] dials = {
                {"YouTube", "https://www.youtube.com"},
                {"Google", "https://www.google.com"},
                {"GitHub", "https://github.com"},
                {"X", "https://x.com"},
                {"Instagram", "https://www.instagram.com"},
                {"Wikipedia", "https://www.wikipedia.org"},
                {"Reddit", "https://www.reddit.com"},
                {"Amazon", "https://www.amazon.in"}};
        home.addView(sectionTitle("SPEED DIAL"), matchWrap(28));
        for (int row = 0; row < dials.length; row += 4) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = row; col < Math.min(row + 4, dials.length); col++) {
                final String[] dial = dials[col];
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER);
                int[] dialColors = {0xFFFF7A1A, 0xFF2DD4BF, 0xFF5B8DEF,
                        0xFFE8EAF0, 0xFFFF5C8A, 0xFF9AA3B2, 0xFFFF8A3D,
                        0xFFFFB84D};
                TextView circle = text(dial[0].substring(0, 1), 20,
                        COLOR_ACCENT_TEXT, true);
                circle.setGravity(Gravity.CENTER);
                circle.setBackground(rounded(
                        dialColors[col % dialColors.length], 16));
                cell.addView(circle, new LinearLayout.LayoutParams(dp(54), dp(54)));
                TextView name = text(dial[0], 12, COLOR_TEXT, false);
                name.setGravity(Gravity.CENTER);
                cell.addView(name, matchWrap(6));
                cell.setPadding(dp(4), dp(10), dp(4), dp(4));
                cell.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        loadInTab(tab(), dial[1]);
                    }
                });
                line.addView(cell, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
            home.addView(line, matchWrap(4));
        }

        home.addView(sectionTitle("BOOKMARKS"), matchWrap(24));
        final LinearLayout bookmarkRow = new LinearLayout(this);
        bookmarkRow.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView hscroll = new HorizontalScrollView(this);
        hscroll.setHorizontalScrollBarEnabled(false);
        hscroll.addView(bookmarkRow);
        home.addView(hscroll, matchWrap(8));
        home.setTag(bookmarkRow);
        scroll.addView(home);
        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        wrapper.setTag(bookmarkRow);
        return wrapper;
    }

    private void refreshHomeBookmarks() {
        Object tag = homeView.getTag();
        if (!(tag instanceof LinearLayout)) return;
        LinearLayout row = (LinearLayout) tag;
        row.removeAllViews();
        List<Store.Entry> marks = store.bookmarks();
        if (marks.isEmpty()) {
            row.addView(text("No bookmarks yet — tap ☆ in the menu on any page.",
                    13, COLOR_MUTED, false));
            return;
        }
        for (final Store.Entry e : marks) {
            Button b = button("★ " + shorten(e.title, 18), false);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.rightMargin = dp(8);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { loadInTab(tab(), e.url); }
            });
            row.addView(b, p);
        }
    }

    private static String shorten(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    // ------------------------------------------------------------ tabs

    private Tab tab() {
        if (tabs.isEmpty()) return null;
        if (currentTab < 0) currentTab = 0;
        if (currentTab >= tabs.size()) currentTab = tabs.size() - 1;
        return tabs.get(currentTab);
    }

    private void openTab(String url, boolean incognito) {
        addTab(url, incognito, true);
        showTab(tabs.size() - 1);
    }

    private void addTab(String url, boolean incognito, boolean loadNow) {
        final Tab t = new Tab();
        t.incognito = incognito;
        t.desktop = store.desktopDefault();
        t.url = url == null ? HOME : url;
        t.web = createWebView(t);
        tabs.add(t);
        if (loadNow) loadInTab(t, t.url);
    }

    private void showTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        currentTab = index;
        Tab t = tab();
        webContainer.removeAllViews();
        if (t.web.getParent() != null) {
            ((ViewGroup) t.web.getParent()).removeView(t.web);
        }
        webContainer.addView(t.web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        boolean home = HOME.equals(t.url);
        if (!home && t.web.getUrl() == null) {
            t.web.loadUrl(t.url);
        }
        homeView.setVisibility(home ? View.VISIBLE : View.GONE);
        webContainer.setVisibility(home ? View.GONE : View.VISIBLE);
        if (home) refreshHomeBookmarks();
        updateOmnibox();
        updateChrome();
    }

    private void closeTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        Tab t = tabs.remove(index);
        if (t.web != null) {
            t.web.stopLoading();
            t.web.destroy();
        }
        if (t.incognito) {
            CookieManager.getInstance().flush();
        }
        if (tabs.isEmpty()) {
            openTab(HOME, false);
            return;
        }
        if (currentTab >= tabs.size()) currentTab = tabs.size() - 1;
        showTab(currentTab);
    }

    private void loadInTab(Tab t, String url) {
        if (t == null) return;
        t.url = url;
        t.candidates.clear();
        t.blocked = 0;
        t.playingSrc = "";
        t.playingTitle = "";
        t.playingDurationMs = -1;
        t.videoPlaying = false;
        t.lastSegmentUrl = "";
        if (HOME.equals(url)) {
            t.title = t.incognito ? "Incognito" : "New tab";
            if (t == tab()) showTab(currentTab);
            updateChrome();
            return;
        }
        if (t == tab()) {
            homeView.setVisibility(View.GONE);
            webContainer.setVisibility(View.VISIBLE);
        }
        t.web.loadUrl(url);
        updateOmnibox();
        updateChrome();
    }

    private void navigate(String input) {
        if (input == null) return;
        String text = input.trim();
        if (text.length() == 0) return;
        hideKeyboard();
        suggestBox.setVisibility(View.GONE);
        loadInTab(tab(), toUrl(text));
    }

    private String searchUrl(String query) {
        try {
            return ENGINE_URLS[store.searchEngine()]
                    + URLEncoder.encode(query, "UTF-8");
        } catch (Exception e) {
            return ENGINE_URLS[0] + query;
        }
    }

    private String toUrl(String text) {
        if (text.startsWith("http://") || text.startsWith("https://")
                || text.startsWith("about:")) {
            return text;
        }
        boolean looksLikeHost = !text.contains(" ")
                && text.contains(".")
                && !text.startsWith(".") && !text.endsWith(".");
        if (looksLikeHost) return "https://" + text;
        return searchUrl(text);
    }

    private void updateOmnibox() {
        Tab t = tab();
        if (t == null || omnibox.hasFocus()) return;
        if (HOME.equals(t.url)) {
            omnibox.setText("");
            lockView.setText(t.incognito ? "🕶" : "⌂");
        } else {
            omnibox.setText(t.url);
            lockView.setText(t.url.startsWith("https://") ? "🔒" : "⚠");
        }
    }

    private void updateChrome() {
        Tab t = tab();
        tabsButton.setText(String.valueOf(tabs.size()));
        backButton.setTextColor(t != null && t.web.canGoBack()
                ? COLOR_TEXT : COLOR_MUTED);
        forwardButton.setTextColor(t != null && t.web.canGoForward()
                ? COLOR_TEXT : COLOR_MUTED);
        updateVideoChip();
    }

    private void updateVideoChip() {
        Tab t = tab();
        if (t == null || HOME.equals(t.url)) {
            videoChip.setVisibility(View.GONE);
            return;
        }
        boolean youtube = YouTubeExtractor.videoId(t.url) != null;
        // The chip shows immediately on strong sniffed candidates.
        // Background verification only ranks them for the download
        // choice; a failed/inconclusive probe never hides the chip
        // while a video is playing.
        int count = 0;
        Candidate bound = null;
        for (Candidate c : candidateSnapshot(t)) {
            if (c.chipWorthy()) count++;
            if (c.boundToPlaying && !candidateExcluded(c)) bound = c;
        }
        if (youtube || count > 0 || t.videoPlaying) {
            videoChip.setText(bound != null && bound.height > 0
                    ? "⬇ Video " + bound.height + "p"
                    : count > 1 ? "⬇ Video (" + count + ")" : "⬇ Video");
            videoChip.setVisibility(View.VISIBLE);
        } else {
            videoChip.setVisibility(View.GONE);
        }
    }

    /**
     * Bind candidates to the exact playing <video>: exact currentSrc
     * match first, then master/variant relationship, then fresh
     * segment activity (MSE/blob players), then duration match.
     * The bound stream ranks first for download, so an ad or another
     * video on the page is never chosen over the playing one.
     */
    /** Thread-safe snapshot of a tab's candidates for iteration. */
    private static List<Candidate> candidateSnapshot(Tab t) {
        if (t == null) return new ArrayList<Candidate>();
        synchronized (t.candidates) {
            return new ArrayList<Candidate>(t.candidates.values());
        }
    }

    private void rebindPlaying(Tab t) {
        if (t == null) return;
        Candidate best = null;
        String bestNote = "";
        int bestRank = -1;
        long now = System.currentTimeMillis();
        for (Candidate c : candidateSnapshot(t)) {
            if (candidateExcluded(c)) continue;
            int rank = -1;
            String note = "";
            if (t.playingSrc.length() > 0
                    && sameStream(c.url, t.playingSrc)) {
                rank = 100;
                note = "exact currentSrc";
            } else if (t.playingSrc.length() > 0) {
                for (String variant : new ArrayList<String>(c.variantUrls)) {
                    if (sameStream(variant, t.playingSrc)) {
                        rank = 90;
                        note = "master of playing variant";
                        break;
                    }
                }
            }
            if (rank < 0 && t.lastSegmentUrl.length() > 0
                    && now - t.lastSegmentMs < 20000
                    && t.lastSegmentUrl.startsWith(c.directoryPrefix())) {
                rank = 80;
                note = "segments feeding player (MSE/blob)";
            }
            if (rank < 0 && c.fromVideoElement) {
                rank = 60;
                note = "from playing video element";
            }
            if (t.playingDurationMs > 0 && c.durationMs > 0) {
                long diff = Math.abs(c.durationMs - t.playingDurationMs);
                long tolerance = Math.max(5000, t.playingDurationMs / 33);
                if (diff <= tolerance && rank >= 0) {
                    rank += 15;
                    note += " + duration match";
                } else if (diff > t.playingDurationMs / 5 && rank < 90) {
                    // A very different duration is another video/ad.
                    rank = -1;
                    note = "";
                }
            }
            if (rank > bestRank) {
                bestRank = rank;
                best = c;
                bestNote = note;
            }
        }
        if (best == null && (t.videoPlaying
                || t.playingSrc.length() > 0)) {
            String signature = t.playingSrc + "|" + t.candidates.size()
                    + "|" + t.lastSegmentUrl;
            if (!signature.equals(t.lastBindLog)) {
                t.lastBindLog = signature;
                DownloadEngine.logCandidate("BIND none candidates="
                        + t.candidates.size() + " playingSrc="
                        + t.playingSrc + " durationMs="
                        + t.playingDurationMs + " lastSegment="
                        + SniffLogic.mediaLogLine("segment",
                                t.lastSegmentUrl));
            }
        }
        for (Candidate c : candidateSnapshot(t)) {
            boolean bound = c == best && bestRank >= 0;
            if (bound && !c.boundToPlaying) {
                DownloadEngine.logCandidate("BIND playing video -> "
                        + c.url + " (" + bestNote + ") title="
                        + t.playingTitle + " durationMs="
                        + t.playingDurationMs + " " + t.playingWidth
                        + "x" + t.playingHeight);
            }
            c.boundToPlaying = bound;
            if (bound) c.bindNote = bestNote;
        }
    }

    private static boolean sameStream(String a, String b) {
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        return stripQuery(a).equals(stripQuery(b));
    }

    private static String stripQuery(String url) {
        int q = url.indexOf('?');
        return q >= 0 ? url.substring(0, q) : url;
    }

    private static String hostOf(String url) {
        try {
            String host = new java.net.URL(url).getHost();
            return host == null ? "" : host;
        } catch (Exception e) {
            return "";
        }
    }

    /** Ad host / ad-creative / popunder navigation target. */
    private static boolean isAdNavigation(String url) {
        return AdShield.isAdNavigation(url)
                || PageSourceExtractor.isAdCreativeUrl(url);
    }

    /**
     * Never downloadable / never "Playing now": hard-rejected,
     * proven short/tiny, or an ad-pattern URL that somehow became a
     * candidate. Logged once per candidate with the reason.
     */
    private boolean candidateExcluded(Candidate c) {
        if (c == null || c.url == null) return true;
        String reason = null;
        if (c.hardRejected()) {
            reason = "probe rejected: " + c.probeNote;
        } else if (c.provenShortOrTiny()) {
            reason = "proven short/tiny durationMs=" + c.durationMs
                    + " size=" + c.sizeBytes;
        } else if (DownloadEngine.isSampleOrAd(c.url)
                || AdBlock.isAd(c.url) || isAdNavigation(c.url)) {
            reason = "ad-pattern URL";
        }
        if (reason == null) return false;
        if (!c.exclusionLogged) {
            c.exclusionLogged = true;
            DownloadEngine.logCandidate("REJECT excluded (" + reason
                    + ") bound=" + c.boundToPlaying + " " + c.url);
        }
        return true;
    }

    private Candidate boundCandidate(Tab t) {
        for (Candidate c : candidateSnapshot(t)) {
            if (c.boundToPlaying && !candidateExcluded(c)) return c;
        }
        return null;
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager)
                getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(omnibox.getWindowToken(), 0);
        }
        omnibox.clearFocus();
    }

    private void showSuggestions(String query) {
        suggestBox.removeAllViews();
        String q = query == null ? "" : query.trim().toLowerCase();
        if (q.length() == 0) {
            suggestBox.setVisibility(View.GONE);
            return;
        }
        int shown = 0;
        List<Store.Entry> all = new ArrayList<Store.Entry>();
        all.addAll(store.bookmarks());
        all.addAll(store.history());
        Set<String> seen = new HashSet<String>();
        for (final Store.Entry e : all) {
            if (shown >= 6) break;
            if (!seen.add(e.url)) continue;
            if (!e.title.toLowerCase().contains(q)
                    && !e.url.toLowerCase().contains(q)) continue;
            TextView row = text("↗  " + shorten(e.title, 42) + "\n     "
                    + shorten(e.url, 52), 13, COLOR_TEXT, false);
            row.setPadding(dp(16), dp(9), dp(16), dp(9));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    hideKeyboard();
                    suggestBox.setVisibility(View.GONE);
                    loadInTab(tab(), e.url);
                }
            });
            suggestBox.addView(row);
            shown++;
        }
        suggestBox.setVisibility(shown > 0 ? View.VISIBLE : View.GONE);
    }

    // ------------------------------------------------------------ WebView

    private WebView createWebView(final Tab t) {
        WebView web = new WebView(this);
        web.setBackgroundColor(COLOR_BG);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setTextZoom(store.textZoom());
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setSupportMultipleWindows(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        if (Build.VERSION.SDK_INT >= 26) {
            s.setSafeBrowsingEnabled(true);
        }
        applyUserAgent(t, web);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, !t.incognito);
        if (t.incognito) {
            s.setCacheMode(WebSettings.LOAD_NO_CACHE);
            s.setDomStorageEnabled(false);
        }
        web.addJavascriptInterface(new Bridge(t), "GlideBridge");
        web.setWebViewClient(new GlideClient(t));
        web.setWebChromeClient(new GlideChrome(t));
        web.setDownloadListener(new DownloadListener() {
            @Override public void onDownloadStart(String url, String userAgent,
                                                  String contentDisposition,
                                                  String mimeType, long contentLength) {
                startFileDownload(url, userAgent, contentDisposition, mimeType);
            }
        });
        web.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                return onWebLongPress(t);
            }
        });
        return web;
    }

    /** Main thread only: sets UA and caches it for probe threads. */
    private void applyUserAgent(Tab t, WebView web) {
        if (t.desktop) {
            web.getSettings().setUserAgentString(DESKTOP_UA);
        } else {
            web.getSettings().setUserAgentString(null);
        }
        t.userAgent = web.getSettings().getUserAgentString();
    }

    public final class Bridge {
        private final Tab tab;
        Bridge(Tab tab) { this.tab = tab; }

        @JavascriptInterface
        public void addStream(final String url) {
            handler.post(new Runnable() {
                @Override public void run() { addCandidate(tab, url, false); }
            });
        }

        /** Stream taken straight from a <video> element. */
        @JavascriptInterface
        public void addVideoStream(final String url) {
            handler.post(new Runnable() {
                @Override public void run() { addCandidate(tab, url, true); }
            });
        }

        /**
         * Stream with its frame's URL as referer: an embed iframe's
         * stream needs the embed origin, not the top page (LinkGrab
         * candidate pageUrl rule).
         */
        @JavascriptInterface
        public void addStreamFrom(final String url, final String referer,
                                  final int fromVideo) {
            handler.post(new Runnable() {
                @Override public void run() {
                    addCandidate(tab, url, fromVideo != 0, referer);
                }
            });
        }

        /** Cross-origin embed iframe: probe it natively (source+API). */
        @JavascriptInterface
        public void addEmbed(final String url) {
            handler.post(new Runnable() {
                @Override public void run() {
                    probeEmbedPage(tab, url, tab.url);
                }
            });
        }

        /** MSE/blob player activity (playlist hidden behind blob:). */
        @JavascriptInterface
        public void reportMse(final String info) {
            handler.post(new Runnable() {
                @Override public void run() {
                    tab.mseAppends++;
                    if (tab.mseAppends <= 3 || tab.mseAppends % 20 == 0) {
                        DownloadEngine.logCandidate("MSE " + info
                                + " segment=" + SniffLogic.mediaLogLine(
                                        "segment", tab.lastSegmentUrl));
                    }
                    rebindPlaying(tab);
                    if (tab == tab()) updateVideoChip();
                }
            });
        }

        @JavascriptInterface
        public void logSniff(final String line) {
            if (line != null && line.length() > 0) {
                DownloadEngine.logCandidate("SNIFF " + line);
            }
        }

        /** Click-ad blocked in page JS (popup/overlay/redirect). */
        @JavascriptInterface
        public void reportBlocked(final String kind, final String url) {
            handler.post(new Runnable() {
                @Override public void run() {
                    tab.blocked++;
                    DownloadEngine.logCandidate("BLOCKED " + kind
                            + " host=" + hostOf(url) + " " + url);
                    if (tab == tab()) updateVideoChip();
                }
            });
        }

        /** Legit window.open allowed by page JS: open as a tab. */
        @JavascriptInterface
        public void openTab(final String url) {
            handler.post(new Runnable() {
                @Override public void run() {
                    if (url == null || !url.startsWith("http")) return;
                    if (store.adBlock() && isAdNavigation(url)) {
                        tab.blocked++;
                        DownloadEngine.logCandidate("BLOCKED popup host="
                                + hostOf(url) + " " + url);
                        return;
                    }
                    MainActivity.this.openTab(url, tab.incognito);
                }
            });
        }

        /** The exact playing video: src, title, duration, size. */
        @JavascriptInterface
        public void reportPlaying(final String src, final String title,
                                  final double durationSec,
                                  final int width, final int height,
                                  final boolean playing) {
            handler.post(new Runnable() {
                @Override public void run() {
                    boolean changed = !String.valueOf(src)
                            .equals(tab.playingSrc)
                            || tab.videoPlaying != playing;
                    tab.playingSrc = src == null ? "" : src;
                    if (title != null && title.trim().length() > 0) {
                        tab.playingTitle = title.trim();
                    }
                    tab.playingDurationMs = durationSec > 0
                            && durationSec != Double.POSITIVE_INFINITY
                            ? (long) (durationSec * 1000) : -1;
                    tab.playingWidth = width;
                    tab.playingHeight = height;
                    tab.videoPlaying = playing;
                    tab.playingUpdatedMs = System.currentTimeMillis();
                    if (changed) {
                        DownloadEngine.logCandidate("PLAYING src="
                                + tab.playingSrc + " title="
                                + tab.playingTitle + " durationMs="
                                + tab.playingDurationMs + " " + width
                                + "x" + height + " playing=" + playing);
                    }
                    if (tab.playingSrc.startsWith("http")) {
                        addCandidate(tab, tab.playingSrc, true);
                    }
                    rebindPlaying(tab);
                    if (tab == tab()) updateVideoChip();
                }
            });
        }
    }

    private static final String SNIFF_JS =
            "(function(){\n"
            + "function install(win){\n"
            + "  try{\n"
            + "    if(!win||win.__glideSniff)return;\n"
            + "    win.__glideSniff=1;\n"
            + "    var doc=win.document;\n"
            + "    function abs(u){try{return new win.URL(u,win.location.href).href;}catch(e){return u;}}\n"
            + "    function send(u,fromVideo){\n"
            + "      try{\n"
            + "        if(!u||typeof u!=='string')return;\n"
            + "        var a=abs(u);\n"
            + "        if(a.indexOf('http')!==0)return;\n"
            + "        GlideBridge.addStreamFrom(a,win.location.href,fromVideo?1:0);\n"
            + "      }catch(e){}\n"
            + "    }\n"
            + "    function sendEmbed(u){\n"
            + "      try{\n"
            + "        if(!u||typeof u!=='string')return;\n"
            + "        var a=abs(u);\n"
            + "        if(a.indexOf('http')===0)GlideBridge.addEmbed(a);\n"
            + "      }catch(e){}\n"
            + "    }\n"
            + "    function scanText(tx){\n"
            + "      try{\n"
            + "        if(!tx||typeof tx!=='string'||tx.length>3000000)return;\n"
            + "        var clean=tx.split('\\\\/').join('/');\n"
            + "        var re=/https?:\\/\\/[^\\s\"'<>\\\\]+?\\.(?:m3u8|mpd|mp4|webm|mov|m4v|mp3|m4a)(?:\\?[^\\s\"'<>\\\\]*)?/gi;\n"
            + "        var m;\n"
            + "        while((m=re.exec(clean))!==null)send(m[0],false);\n"
            + "        var re2=/https?:\\/\\/[^\\s\"'<>\\\\]+?\\/(?:playlist|index|master|manifest)\\.txt(?:\\?[^\\s\"'<>\\\\]*)?/gi;\n"
            + "        while((m=re2.exec(clean))!==null)send(m[0],false);\n"
            + "        var re3=/https?:\\/\\/[^\\s\"'<>\\\\]+?\\/(?:e|v|embed)\\/[^\\s\"'<>\\\\]+/gi;\n"
            + "        while((m=re3.exec(clean))!==null)sendEmbed(m[0]);\n"
            + "      }catch(e){}\n"
            + "    }\n"
            + "    // fetch / XHR hooks + response-body scan (LinkGrab method).\n"
            + "    try{\n"
            + "      var of=win.fetch;\n"
            + "      if(of&&!of.__glideWrapped){\n"
            + "        var wrappedFetch=function(){\n"
            + "          var a=arguments;\n"
            + "          try{send(typeof a[0]==='string'?a[0]:(a[0]&&a[0].url),false);}catch(e){}\n"
            + "          var pr=of.apply(this,a);\n"
            + "          try{\n"
            + "            pr.then(function(r){\n"
            + "              try{\n"
            + "                var c=r.clone();\n"
            + "                c.text().then(function(tx){scanText(tx);}).catch(function(){});\n"
            + "              }catch(e){}\n"
            + "            }).catch(function(){});\n"
            + "          }catch(e){}\n"
            + "          return pr;\n"
            + "        };\n"
            + "        wrappedFetch.__glideWrapped=1;\n"
            + "        win.fetch=wrappedFetch;\n"
            + "      }\n"
            + "    }catch(e){}\n"
            + "    try{\n"
            + "      var xo=win.XMLHttpRequest.prototype.open;\n"
            + "      if(xo&&!xo.__glideWrapped){\n"
            + "        var wrappedOpen=function(m,u){\n"
            + "          send(u,false);\n"
            + "          try{\n"
            + "            this.addEventListener('load',function(){\n"
            + "              try{scanText(this.responseText);}catch(e){}\n"
            + "            });\n"
            + "          }catch(e){}\n"
            + "          return xo.apply(this,arguments);\n"
            + "        };\n"
            + "        wrappedOpen.__glideWrapped=1;\n"
            + "        win.XMLHttpRequest.prototype.open=wrappedOpen;\n"
            + "      }\n"
            + "    }catch(e){}\n"
            + "    // MSE: blob: players hide the playlist; record MediaSource use so\n"
            + "    // native segment activity can bind/derive the real playlist.\n"
            + "    try{\n"
            + "      var co=win.URL.createObjectURL;\n"
            + "      if(co&&!co.__glideWrapped){\n"
            + "        var wrappedCo=function(obj){\n"
            + "          var url=co.apply(this,arguments);\n"
            + "          try{\n"
            + "            if(win.MediaSource&&obj instanceof win.MediaSource){\n"
            + "              GlideBridge.reportMse('mediasource '+url);\n"
            + "            }\n"
            + "          }catch(e){}\n"
            + "          return url;\n"
            + "        };\n"
            + "        wrappedCo.__glideWrapped=1;\n"
            + "        win.URL.createObjectURL=wrappedCo;\n"
            + "      }\n"
            + "    }catch(e){}\n"
            + "    try{\n"
            + "      if(win.SourceBuffer&&win.SourceBuffer.prototype.appendBuffer\n"
            + "          &&!win.SourceBuffer.prototype.appendBuffer.__glideWrapped){\n"
            + "        var ab=win.SourceBuffer.prototype.appendBuffer;\n"
            + "        var appends=0;\n"
            + "        var wrappedAb=function(){\n"
            + "          appends++;\n"
            + "          if(appends===1||appends%20===0){\n"
            + "            try{GlideBridge.reportMse('appendBuffer x'+appends);}catch(e){}\n"
            + "          }\n"
            + "          return ab.apply(this,arguments);\n"
            + "        };\n"
            + "        wrappedAb.__glideWrapped=1;\n"
            + "        win.SourceBuffer.prototype.appendBuffer=wrappedAb;\n"
            + "      }\n"
            + "    }catch(e){}\n"
            + "    function report(){\n"
            + "      try{\n"
            + "        var best=null,bestScore=-1;\n"
            + "        doc.querySelectorAll('video').forEach(function(v){\n"
            + "          send(v.currentSrc,true);send(v.src,true);\n"
            + "          v.querySelectorAll('source').forEach(function(el){send(el.src,true);});\n"
            + "          var area=(v.videoWidth||0)*(v.videoHeight||0);\n"
            + "          var playing=!v.paused&&!v.ended&&v.readyState>2;\n"
            + "          var score=area+(playing?1e12:0);\n"
            + "          if(score>bestScore){bestScore=score;best=v;}\n"
            + "        });\n"
            + "        doc.querySelectorAll('source').forEach(function(el){send(el.src,true);});\n"
            + "        if(best){\n"
            + "          var title=doc.title||'';\n"
            + "          try{\n"
            + "            if(win.navigator.mediaSession&&win.navigator.mediaSession.metadata\n"
            + "                &&win.navigator.mediaSession.metadata.title){\n"
            + "              title=win.navigator.mediaSession.metadata.title;\n"
            + "            }\n"
            + "          }catch(e){}\n"
            + "          GlideBridge.reportPlaying(best.currentSrc||best.src||'',title,\n"
            + "            best.duration||0,best.videoWidth||0,best.videoHeight||0,\n"
            + "            !best.paused&&!best.ended&&best.readyState>2);\n"
            + "        }\n"
            + "      }catch(e){}\n"
            + "    }\n"
            + "    function scanPlayers(){\n"
            + "      // JW Player: every instance, every playlist item/source.\n"
            + "      try{\n"
            + "        if(win.jwplayer){\n"
            + "          var ids=[null];\n"
            + "          doc.querySelectorAll('[id]').forEach(function(el){\n"
            + "            if(el.id)ids.push(el.id);\n"
            + "          });\n"
            + "          ids.forEach(function(id){\n"
            + "            try{\n"
            + "              var p=id?win.jwplayer(id):win.jwplayer();\n"
            + "              if(!p||!p.getPlaylist)return;\n"
            + "              var pl=p.getPlaylist();\n"
            + "              if(pl)pl.forEach(function(it){\n"
            + "                if(it.file)send(it.file,true);\n"
            + "                if(it.sources)it.sources.forEach(function(s){send(s.file,true);});\n"
            + "              });\n"
            + "              if(p.getPlaylistItem){\n"
            + "                var cur=p.getPlaylistItem();\n"
            + "                if(cur){\n"
            + "                  if(cur.file)send(cur.file,true);\n"
            + "                  if(cur.sources)cur.sources.forEach(function(s){send(s.file,true);});\n"
            + "                }\n"
            + "              }\n"
            + "            }catch(e){}\n"
            + "          });\n"
            + "        }\n"
            + "      }catch(e){}\n"
            + "      // video.js\n"
            + "      try{\n"
            + "        if(win.videojs){\n"
            + "          var players=[];\n"
            + "          try{\n"
            + "            if(win.videojs.getPlayers){\n"
            + "              var gp=win.videojs.getPlayers();\n"
            + "              Object.keys(gp).forEach(function(k){players.push(gp[k]);});\n"
            + "            }\n"
            + "          }catch(e){}\n"
            + "          try{\n"
            + "            if(win.videojs.players){\n"
            + "              Object.keys(win.videojs.players).forEach(function(k){\n"
            + "                players.push(win.videojs.players[k]);\n"
            + "              });\n"
            + "            }\n"
            + "          }catch(e){}\n"
            + "          players.forEach(function(p){\n"
            + "            try{\n"
            + "              if(!p)return;\n"
            + "              if(p.currentSrc)send(p.currentSrc(),true);\n"
            + "              if(p.src){var s=p.src();if(typeof s==='string')send(s,true);}\n"
            + "              if(p.currentSources)p.currentSources().forEach(function(s){send(s.src,true);});\n"
            + "            }catch(e){}\n"
            + "          });\n"
            + "        }\n"
            + "      }catch(e){}\n"
            + "      // Plyr\n"
            + "      try{\n"
            + "        doc.querySelectorAll('.plyr').forEach(function(el){\n"
            + "          try{\n"
            + "            var p=el.plyr;\n"
            + "            if(p&&p.source&&p.source.sources){\n"
            + "              p.source.sources.forEach(function(s){send(s.src,true);});\n"
            + "            }\n"
            + "          }catch(e){}\n"
            + "        });\n"
            + "        if(win.Plyr&&win.Plyr.instances){\n"
            + "          win.Plyr.instances.forEach(function(p){\n"
            + "            try{\n"
            + "              if(p.source&&p.source.sources){\n"
            + "                p.source.sources.forEach(function(s){send(s.src,true);});\n"
            + "              }\n"
            + "            }catch(e){}\n"
            + "          });\n"
            + "        }\n"
            + "      }catch(e){}\n"
            + "      // hls.js / dash.js / shaka / Clappr / Flowplayer globals.\n"
            + "      try{\n"
            + "        ['hls','player','dashPlayer','shakaPlayer','clapprPlayer','flowplayer']\n"
            + "        .forEach(function(name){\n"
            + "          try{\n"
            + "            var p=win[name];\n"
            + "            if(!p)return;\n"
            + "            if(typeof p==='function')return;\n"
            + "            if(p.url)send(p.url,true);\n"
            + "            if(p.src&&typeof p.src==='string')send(p.src,true);\n"
            + "            if(p.getSource)send(p.getSource(),true);\n"
            + "            if(p.source&&typeof p.source==='string')send(p.source,true);\n"
            + "            if(p._url)send(p._url,true);\n"
            + "            if(p.config&&p.config.source)send(p.config.source,true);\n"
            + "          }catch(e){}\n"
            + "        });\n"
            + "        if(win.flowplayer){\n"
            + "          try{\n"
            + "            var fp=win.flowplayer();\n"
            + "            if(fp&&fp.video&&fp.video.src)send(fp.video.src,true);\n"
            + "          }catch(e){}\n"
            + "        }\n"
            + "      }catch(e){}\n"
            + "      // data-api / data-player / data-file style player configs.\n"
            + "      try{\n"
            + "        doc.querySelectorAll('[data-api],[data-player],[data-file],[data-src],[data-url],[data-embed],[data-server],[data-link]')\n"
            + "        .forEach(function(el){\n"
            + "          try{\n"
            + "            ['data-file','data-src','data-url'].forEach(function(a){\n"
            + "              var v=el.getAttribute(a);\n"
            + "              if(v)send(v,true);\n"
            + "            });\n"
            + "            ['data-embed','data-server','data-link'].forEach(function(a){\n"
            + "              var v=el.getAttribute(a);\n"
            + "              if(v&&v.indexOf('http')===0)sendEmbed(v);\n"
            + "            });\n"
            + "            var api=el.getAttribute('data-api');\n"
            + "            if(api){\n"
            + "              var now=Date.now();\n"
            + "              if(el.__glideApiAt&&now-el.__glideApiAt<10000)return;\n"
            + "              el.__glideApiAt=now;\n"
            + "              win.fetch(abs(api),{credentials:'include'})\n"
            + "                .then(function(r){return r.text();})\n"
            + "                .then(function(tx){scanText(tx);})\n"
            + "                .catch(function(){});\n"
            + "            }\n"
            + "          }catch(e){}\n"
            + "        });\n"
            + "      }catch(e){}\n"
            + "    }\n"
            + "    function scanFrames(){\n"
            + "      try{\n"
            + "        doc.querySelectorAll('iframe').forEach(function(f){\n"
            + "          try{\n"
            + "            if(f.src)sendEmbed(f.src);\n"
            + "          }catch(e){}\n"
            + "          try{\n"
            + "            // Same-origin frame: install sniffing inside it too.\n"
            + "            // Cross-origin throws; native side probes the embed URL\n"
            + "            // (source + player API) and intercept sees its requests.\n"
            + "            if(f.contentWindow)install(f.contentWindow);\n"
            + "          }catch(e){}\n"
            + "          try{\n"
            + "            if(!f.__glideLoadHook){\n"
            + "              f.__glideLoadHook=1;\n"
            + "              f.addEventListener('load',function(){\n"
            + "                try{if(f.src)sendEmbed(f.src);}catch(e){}\n"
            + "                try{if(f.contentWindow)install(f.contentWindow);}catch(e){}\n"
            + "              });\n"
            + "            }\n"
            + "          }catch(e){}\n"
            + "        });\n"
            + "      }catch(e){}\n"
            + "    }\n"
            + "    var lastScan=0;\n"
            + "    function scan(){\n"
            + "      var now=Date.now();\n"
            + "      if(now-lastScan<700)return;\n"
            + "      lastScan=now;\n"
            + "      try{\n"
            + "        report();\n"
            + "        scanPlayers();\n"
            + "        scanFrames();\n"
            + "        try{\n"
            + "          win.performance.getEntriesByType('resource').forEach(function(r){\n"
            + "            send(r.name,false);\n"
            + "          });\n"
            + "        }catch(e){}\n"
            + "        try{\n"
            + "          var html=doc.documentElement.innerHTML;\n"
            + "          if(html&&html.length<3000000)scanText(html);\n"
            + "        }catch(e){}\n"
            + "      }catch(e){}\n"
            + "    }\n"
            + "    try{\n"
            + "      if(win.PerformanceObserver){\n"
            + "        var po=new win.PerformanceObserver(function(list){\n"
            + "          list.getEntries().forEach(function(r){send(r.name,false);});\n"
            + "        });\n"
            + "        po.observe({entryTypes:['resource']});\n"
            + "      }\n"
            + "    }catch(e){}\n"
            + "    try{\n"
            + "      if(win.MutationObserver&&doc.documentElement){\n"
            + "        var mo=new win.MutationObserver(function(){scan();});\n"
            + "        mo.observe(doc.documentElement,{childList:true,subtree:true});\n"
            + "      }\n"
            + "    }catch(e){}\n"
            + "    scan();\n"
            + "    win.setInterval(scan,1000);\n"
            + "    doc.addEventListener('play',scan,true);\n"
            + "    doc.addEventListener('playing',scan,true);\n"
            + "    doc.addEventListener('loadedmetadata',scan,true);\n"
            + "    doc.addEventListener('canplay',scan,true);\n"
            + "  }catch(e){}\n"
            + "}\n"
            + "install(window);\n"
            + "})();\n"
            + "\n";

    private String cleanCandidateUrl(String raw) {
        if (raw == null) return null;
        String url = raw.trim()
                .replace("&amp;", "&")
                .replace("\\u00253D", "%3D")
                .replace("\\u0026", "&")
                .replace("\\u003d", "=");
        url = url.replaceAll("(?i)\\\\u003c.*$", "");
        url = url.replaceAll("<.*$", "");
        url = url.replaceAll("\\\\+$", "");
        url = url.replaceAll("([?&])(bytestart|byteend)=[^&]*&?", "$1");
        url = url.replace("?&", "?");
        if (url.endsWith("?") || url.endsWith("&")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    private void addCandidate(Tab t, String rawUrl) {
        addCandidate(t, rawUrl, false, null);
    }

    private void addCandidate(Tab t, String rawUrl,
                              boolean fromVideoElement) {
        addCandidate(t, rawUrl, fromVideoElement, null);
    }

    private void addCandidate(final Tab t, String rawUrl,
                              boolean fromVideoElement,
                              String referer) {
        String url = cleanCandidateUrl(rawUrl);
        if (url == null || !url.startsWith("http")) return;
        int type = Candidate.typeFor(url);
        if (type == 0) {
            // LinkGrab routing: segments derive their playlist,
            // embeds get probed natively; neither is silently dropped.
            if (SniffLogic.isSegmentUrl(url)) {
                onSegmentSeen(t, url, referer);
            } else if (SniffLogic.isEmbedUrl(url)) {
                probeEmbedPage(t, url, referer != null ? referer : t.url);
            }
            return;
        }
        Candidate existing = t.candidates.get(url);
        if (existing != null) {
            existing.lastSeenMs = System.currentTimeMillis();
            if (fromVideoElement && !existing.fromVideoElement) {
                existing.fromVideoElement = true;
                DownloadEngine.logCandidate("UPGRADE from video element "
                        + url);
                postChipRefresh(t);
            }
            return;
        }
        if (DownloadEngine.isSampleOrAd(url) || AdBlock.isAd(url)
                || AdShield.isAd(url)) {
            if (t.rejectedSeen.add(url)) {
                DownloadEngine.logCandidate(
                        "REJECT ad/sample at sniff " + url);
            }
            return;
        }
        if (SniffLogic.isInitSegment(url)) {
            if (t.rejectedSeen.add(url)) {
                DownloadEngine.logCandidate(
                        "REJECT init segment at sniff " + url);
            }
            // An init segment still proves a DASH/HLS stream nearby.
            onSegmentSeen(t, url, referer);
            return;
        }
        String cookie = null;
        try { cookie = CookieManager.getInstance().getCookie(url); }
        catch (Exception ignored) { }
        if (cookie == null && t.url != null && t.url.length() > 0) {
            // LinkGrab: fall back to the page cookie for locked CDNs.
            try { cookie = CookieManager.getInstance().getCookie(t.url); }
            catch (Exception ignored) { }
        }
        String pageUrl = referer != null && referer.startsWith("http")
                ? referer : t.url;
        final Candidate candidate = new Candidate(url, type, pageUrl,
                t.userAgent, cookie);
        candidate.fromVideoElement = fromVideoElement;
        candidate.lastSeenMs = System.currentTimeMillis();
        t.candidates.put(url, candidate);
        DownloadEngine.logCandidate("ACCEPT candidate type=" + type
                + " score=" + candidate.score()
                + " fromVideo=" + fromVideoElement + " " + url);
        // Chip first, probe second: verification ranks the download
        // choice in the background and never gates visibility.
        postChipRefresh(t);
        new Thread(new Runnable() {
            @Override public void run() {
                DownloadEngine.probeCandidate(candidate);
                handler.post(new Runnable() {
                    @Override public void run() {
                        rebindPlaying(t);
                        if (t == tab()) updateVideoChip();
                    }
                });
            }
        }, "glide-validate").start();
    }

    /** rebindPlaying/updateVideoChip touch views: main thread only. */
    private void postChipRefresh(final Tab t) {
        handler.post(new Runnable() {
            @Override public void run() {
                try {
                    rebindPlaying(t);
                    if (t == tab()) updateVideoChip();
                } catch (Throwable e) {
                    DownloadEngine.logCandidate("CHIP refresh failed: " + e);
                }
            }
        });
    }

    // -------------------------------------- LinkGrab-depth sniff probes
    // Ported from LinkGrab 1.3.88 (same author): segment-derived
    // playlist probing, embed probing, player-API probing and the
    // native page-source scan that runs beside WebView sniffing.
    // GlideBrowser 1.2.1 had none of these, so a stream hiding in a
    // cross-origin embed / MSE player / disguised playlist was never
    // captured while the same link worked in LinkGrab.

    /** Segment feeding the player: bind MSE playback + derive playlist. */
    private void onSegmentSeen(final Tab t, final String segmentUrl,
                               final String referer) {
        t.lastSegmentUrl = segmentUrl;
        t.lastSegmentMs = System.currentTimeMillis();
        postChipRefresh(t);
        if (DownloadEngine.isSampleOrAd(segmentUrl)
                || AdShield.isAd(segmentUrl)) {
            return; // ad segment: never derive an ad playlist
        }
        final String dirKey = SniffLogic.segmentDirKey(segmentUrl);
        synchronized (t.probedSegmentDirs) {
            if (!t.probedSegmentDirs.add(dirKey)) return;
        }
        DownloadEngine.logCandidate("DERIVE playlist probe near "
                + SniffLogic.mediaLogLine("segment", segmentUrl));
        new Thread(new Runnable() {
            @Override public void run() {
                String ua = t.userAgent;
                String cookie = null;
                try {
                    cookie = CookieManager.getInstance()
                            .getCookie(segmentUrl);
                } catch (Exception ignored) { }
                String ref = referer != null && referer.startsWith("http")
                        ? referer : t.url;
                Map<String, String> headers =
                        io.github.shivytyahoo.glidebrowser.core.HttpUtil
                                .headers(ref, ua, cookie);
                for (String candidateUrl
                        : SniffLogic.derivedPlaylistUrls(segmentUrl)) {
                    if (t.candidates.containsKey(candidateUrl)) return;
                    try {
                        String text = io.github.shivytyahoo.glidebrowser
                                .core.HttpUtil.fetchText(candidateUrl,
                                        headers);
                        if (text.contains("#EXTM3U")
                                || text.contains("#EXT-X-")) {
                            DownloadEngine.logCandidate(
                                    "DERIVE found playlist "
                                            + candidateUrl);
                            final String found = candidateUrl;
                            handler.post(new Runnable() {
                                @Override public void run() {
                                    addCandidate(t, found, true, ref);
                                }
                            });
                            return;
                        }
                    } catch (Exception ignored) { }
                }
                DownloadEngine.logCandidate(
                        "DERIVE no playlist near " + dirKey);
            }
        }, "glide-derived").start();
    }

    /**
     * Cross-origin embed iframe: JS cannot enter it, so probe it
     * natively like LinkGrab — page source scan + player API — with
     * the embed URL as referer for whatever stream comes out.
     * Never navigates, never auto-clicks server buttons.
     */
    private void probeEmbedPage(final Tab t, final String embedUrl,
                                final String referer) {
        if (embedUrl == null || !embedUrl.startsWith("http")) return;
        if (embedUrl.equals(t.url)) return;
        if (DownloadEngine.isSampleOrAd(embedUrl)
                || AdShield.isAd(embedUrl)) {
            if (t.rejectedSeen.add(embedUrl)) {
                DownloadEngine.logCandidate(
                        "REJECT ad embed " + embedUrl);
            }
            return;
        }
        synchronized (t.probedEmbeds) {
            if (!t.probedEmbeds.add(embedUrl)) return;
            if (t.probedEmbeds.size() > 24) return;
        }
        DownloadEngine.logCandidate("EMBED probe "
                + SniffLogic.mediaLogLine("embed", embedUrl));
        probePlayerApi(t, embedUrl, referer);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String html = fetchPageSource(t, embedUrl, referer);
                    PageSourceExtractor.Result result =
                            PageSourceExtractor.extract(html, embedUrl);
                    DownloadEngine.logCandidate("EMBED source "
                            + SniffLogic.mediaLogLine("embed", embedUrl)
                            + " media=" + result.mediaUrls.size()
                            + " links=" + result.videoLinks.size());
                    for (String mediaUrl : result.mediaUrls) {
                        final String found = mediaUrl;
                        handler.post(new Runnable() {
                            @Override public void run() {
                                addCandidate(t, found, false, embedUrl);
                            }
                        });
                    }
                    for (String mediaUrl
                            : SniffLogic.extractMediaUrls(html)) {
                        final String found = mediaUrl;
                        handler.post(new Runnable() {
                            @Override public void run() {
                                addCandidate(t, found, false, embedUrl);
                            }
                        });
                    }
                    int probed = 0;
                    for (String link : result.videoLinks) {
                        if (probed++ >= 4) break;
                        final String next = link;
                        handler.post(new Runnable() {
                            @Override public void run() {
                                probeEmbedPage(t, next, embedUrl);
                            }
                        });
                    }
                } catch (Exception e) {
                    DownloadEngine.logCandidate("EMBED source failed "
                            + SniffLogic.mediaLogLine("embed", embedUrl)
                            + " " + e.getMessage());
                }
            }
        }, "glide-embed").start();
    }

    /**
     * Player API probe (LinkGrab probePlayerApi): f4-family embeds
     * expose GET /api/play/{id} -> {url, src}; ask directly with the
     * page Origin the locked link requires.
     */
    private void probePlayerApi(final Tab t, final String pageUrl,
                                final String referer) {
        for (final String apiUrl : SniffLogic.apiPlayUrls(pageUrl)) {
            synchronized (t.probedApis) {
                if (!t.probedApis.add(apiUrl)) continue;
            }
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        String ua = t.userAgent;
                        String cookie = null;
                        try {
                            cookie = CookieManager.getInstance()
                                    .getCookie(pageUrl);
                        } catch (Exception ignored) { }
                        Map<String, String> headers =
                                io.github.shivytyahoo.glidebrowser.core
                                        .HttpUtil.headers(pageUrl, ua,
                                                cookie);
                        String json = io.github.shivytyahoo.glidebrowser
                                .core.HttpUtil.fetchText(apiUrl, headers);
                        List<String> found =
                                SniffLogic.extractMediaUrls(json);
                        DownloadEngine.logCandidate("API probe "
                                + SniffLogic.mediaLogLine("api", apiUrl)
                                + " media=" + found.size());
                        for (String mediaUrl : found) {
                            final String url = io.github.shivytyahoo
                                    .glidebrowser.core.HttpUtil
                                    .resolve(pageUrl, mediaUrl);
                            handler.post(new Runnable() {
                                @Override public void run() {
                                    addCandidate(t, url, true, pageUrl);
                                }
                            });
                        }
                        if (!found.isEmpty()) return;
                    } catch (Exception e) {
                        DownloadEngine.logCandidate("API probe failed "
                                + SniffLogic.mediaLogLine("api", apiUrl)
                                + " " + e.getMessage());
                    }
                }
            }, "glide-api").start();
        }
    }

    /** Fetch page HTML the LinkGrab way: desktop UA + cookies. */
    private String fetchPageSource(Tab t, String url, String referer)
            throws Exception {
        Map<String, String> headers =
                new java.util.LinkedHashMap<String, String>();
        headers.put("User-Agent", DESKTOP_UA);
        headers.put("Accept-Language", "en-US,en;q=0.9");
        if (referer != null && referer.startsWith("http")) {
            headers.put("Referer", referer);
        }
        try {
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null && cookie.length() > 0) {
                headers.put("Cookie", cookie);
            }
        } catch (Exception ignored) { }
        return io.github.shivytyahoo.glidebrowser.core.HttpUtil
                .fetchText(url, headers);
    }

    /**
     * Native page-source scan beside WebView sniffing (LinkGrab
     * runSiteExtractors): meta tags + embedded JSON media URLs +
     * embed/video links, which then get probed natively.
     */
    private void pageSourceScan(final Tab t, final String url) {
        if (url == null || !url.startsWith("http")) return;
        synchronized (t.pageSourceDone) {
            if (!t.pageSourceDone.add(url)) return;
        }
        probePlayerApi(t, url, null);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String html = fetchPageSource(t, url, null);
                    PageSourceExtractor.Result result =
                            PageSourceExtractor.extract(html, url);
                    DownloadEngine.logCandidate("SOURCE scan "
                            + SniffLogic.mediaLogLine("page", url)
                            + " media=" + result.mediaUrls.size()
                            + " links=" + result.videoLinks.size());
                    for (String mediaUrl : result.mediaUrls) {
                        final String found = mediaUrl;
                        handler.post(new Runnable() {
                            @Override public void run() {
                                addCandidate(t, found, false, url);
                            }
                        });
                    }
                    for (String mediaUrl
                            : SniffLogic.extractMediaUrls(html)) {
                        final String found = mediaUrl;
                        handler.post(new Runnable() {
                            @Override public void run() {
                                addCandidate(t, found, false, url);
                            }
                        });
                    }
                    int probed = 0;
                    for (String link : result.videoLinks) {
                        if (probed++ >= 6) break;
                        final String next = link;
                        handler.post(new Runnable() {
                            @Override public void run() {
                                probeEmbedPage(t, next, url);
                            }
                        });
                    }
                    for (String embed
                            : SniffLogic.extractEmbedUrls(html)) {
                        if (probed++ >= 8) break;
                        final String next = embed;
                        handler.post(new Runnable() {
                            @Override public void run() {
                                probeEmbedPage(t, next, url);
                            }
                        });
                    }
                } catch (Exception e) {
                    DownloadEngine.logCandidate("SOURCE scan failed "
                            + SniffLogic.mediaLogLine("page", url)
                            + " " + e.getMessage());
                }
            }
        }, "glide-source").start();
    }

    /** Full rescan: JS sniff + page source + player API (chip/menu). */
    private void rescanSniff(Tab t, String why) {
        DownloadEngine.logCandidate("RESCAN " + why + " candidates="
                + t.candidates.size() + " playing=" + t.videoPlaying
                + " src=" + t.playingSrc);
        t.web.evaluateJavascript(SNIFF_JS, null);
        // Allow one fresh source/API pass per rescan.
        synchronized (t.pageSourceDone) { t.pageSourceDone.remove(t.url); }
        synchronized (t.probedApis) { t.probedApis.clear(); }
        pageSourceScan(t, t.url);
    }

    private final class GlideClient extends WebViewClient {
        private final Tab tab;
        GlideClient(Tab tab) { this.tab = tab; }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view,
                                                WebResourceRequest request) {
            String url = request.getUrl().toString();
            if ((url.startsWith("http://") || url.startsWith("https://"))
                    && Candidate.typeFor(url) != 0
                    && !SniffLogic.isSegmentUrl(url)) {
                // LinkGrab: main-frame navigation to a stream is a
                // candidate, not a page load.
                DownloadEngine.logCandidate(
                        SniffLogic.mediaLogLine("nav-stream", url));
                addCandidate(tab, url, true, tab.url);
                if (tab == tab()) updateVideoChip();
                return true;
            }
            if (url.startsWith("http://") || url.startsWith("https://")) {
                // Video/player click hijack: main-frame navigation to
                // an ad host / ad-creative / popunder target. Keep the
                // user on the page; no new tab, no redirect away.
                // Typed URLs use loadUrl and never reach here, and
                // real links / server buttons are not ad hosts, so
                // intentional navigation still works.
                if (store.adBlock() && request.isForMainFrame()
                        && isAdNavigation(url)) {
                    tab.blocked++;
                    DownloadEngine.logCandidate("BLOCKED redirect host="
                            + hostOf(url) + " gesture="
                            + request.hasGesture() + " redirect="
                            + request.isRedirect() + " " + url);
                    if (tab == tab()) updateVideoChip();
                    return true;
                }
                return false;
            }
            if (url.startsWith("about:") || url.startsWith("data:")
                    || url.startsWith("blob:")) {
                return false;
            }
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception e) {
                toast("No app can open this link");
            }
            return true;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(
                WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            // SNIFF FIRST, adblock second. GlideBrowser 1.2.1 ran the
            // AdShield surrogate before sniffing, so a media request
            // matching an ad pattern vanished unlogged and the real
            // stream was never captured. LinkGrab logs/classifies
            // every media-ish request from every frame (cross-origin
            // embed subresources included) — ported here.
            try {
                Map<String, String> reqHeaders = request.getRequestHeaders();
                String accept = reqHeaders == null ? null
                        : reqHeaders.get("Accept");
                String referer = reqHeaders == null ? null
                        : reqHeaders.get("Referer");
                final String kind = SniffLogic.mediaKind(url, accept);
                if (kind != null) {
                    final String sniffUrl = url;
                    final String sniffReferer = referer;
                    final boolean mainFrame = request.isForMainFrame();
                    handler.post(new Runnable() {
                        @Override public void run() {
                            String line = SniffLogic.mediaLogLine(
                                    kind, sniffUrl);
                            if (tab.mediaSeen.add(line)) {
                                DownloadEngine.logCandidate(line
                                        + (mainFrame ? " main" : " sub"));
                            }
                            if ("segment".equals(kind)) {
                                onSegmentSeen(tab, sniffUrl,
                                        sniffReferer);
                            } else if ("embed".equals(kind)
                                    && !mainFrame) {
                                probeEmbedPage(tab, sniffUrl,
                                        sniffReferer != null
                                                ? sniffReferer : tab.url);
                            } else if ("api".equals(kind)) {
                                // Body is covered by JS hooks (same
                                // origin) + native API probe; here we
                                // only log that the player asked.
                                if (tab.mediaSeen.add("api " + sniffUrl)) {
                                    DownloadEngine.logCandidate(
                                            "API seen " + line);
                                }
                            } else {
                                addCandidate(tab, sniffUrl, false,
                                        sniffReferer);
                            }
                        }
                    });
                }
            } catch (Exception ignored) { }
            if (store.adBlock()) {
                // Anti-detect surrogate: plausible 200 + correct MIME
                // instead of an obvious block/error. Runs after
                // sniffing so nothing media-ish disappears unlogged;
                // addCandidate already rejected ad-pattern streams.
                WebResourceResponse surrogate = AdShield.shouldIntercept(request);
                if (surrogate != null) {
                    tab.blocked++;
                    return surrogate;
                }
            }
            return null;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            if (!HOME.equals(url)) {
                if (!url.equals(tab.url)) {
                    tab.candidates.clear();
                    tab.blocked = 0;
                    tab.playingSrc = "";
                    tab.playingTitle = "";
                    tab.playingDurationMs = -1;
                    tab.videoPlaying = false;
                    tab.lastSegmentUrl = "";
                    tab.mediaSeen.clear();
                    tab.probedSegmentDirs.clear();
                    tab.probedEmbeds.clear();
                    tab.probedApis.clear();
                    tab.pageSourceDone.clear();
                    tab.rejectedSeen.clear();
                    tab.lastBindLog = "";
                    tab.mseAppends = 0;
                }
                tab.url = url;
            }
            if (store.adBlock() && !HOME.equals(url)) {
                view.evaluateJavascript(AdShield.injectJs(), null);
            }
            if (tab == tab()) {
                pageProgress.setVisibility(View.VISIBLE);
                reloadView.setText("✕");
                homeView.setVisibility(View.GONE);
                webContainer.setVisibility(View.VISIBLE);
                updateOmnibox();
                updateVideoChip();
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            tab.url = url;
            tab.title = view.getTitle() == null ? url : view.getTitle();
            if (!tab.incognito && !HOME.equals(url)) {
                store.addHistory(tab.title, url);
            }
            if (store.adBlock() && !HOME.equals(url)) {
                view.evaluateJavascript(AdShield.injectJs(), null);
            }
            view.evaluateJavascript(SNIFF_JS, null);
            if (!HOME.equals(url)) pageSourceScan(tab, url);
            if (tab == tab()) {
                pageProgress.setVisibility(View.GONE);
                reloadView.setText("↻");
                updateOmnibox();
                updateChrome();
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request,
                                    WebResourceError error) {
            if (!request.isForMainFrame()) return;
            String desc = Build.VERSION.SDK_INT >= 23
                    ? String.valueOf(error.getDescription()) : "Network error";
            String html = "<html><body style='background:#10131A;color:#F2F4F8;"
                    + "font-family:sans-serif;padding:32px'>"
                    + "<h2>Page could not load</h2><p style='color:#9AA3B2'>"
                    + desc + "</p><p style='color:#9AA3B2'>"
                    + request.getUrl() + "</p></body></html>";
            view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
        }

        @Override
        public void onReceivedSslError(WebView view,
                                       final SslErrorHandler handlerSsl,
                                       SslError error) {
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Security warning")
                    .setMessage("This site's certificate could not be verified. "
                            + "Continue anyway?")
                    .setPositiveButton("Continue",
                            new DialogInterface.OnClickListener() {
                                @Override public void onClick(DialogInterface d, int w) {
                                    handlerSsl.proceed();
                                }
                            })
                    .setNegativeButton("Go back",
                            new DialogInterface.OnClickListener() {
                                @Override public void onClick(DialogInterface d, int w) {
                                    handlerSsl.cancel();
                                }
                            })
                    .show();
        }
    }

    private final class GlideChrome extends WebChromeClient {
        private final Tab tab;
        GlideChrome(Tab tab) { this.tab = tab; }

        @Override
        public void onProgressChanged(WebView view, int progress) {
            if (tab == tab()) {
                pageProgress.setProgress(progress);
                pageProgress.setVisibility(progress >= 100
                        ? View.GONE : View.VISIBLE);
                if (progress >= 100) reloadView.setText("↻");
            }
        }

        @Override
        public void onReceivedTitle(WebView view, String title) {
            if (title != null) tab.title = title;
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog,
                                      boolean isUserGesture, Message resultMsg) {
            WebView.HitTestResult hit = view.getHitTestResult();
            String url = hit != null ? hit.getExtra() : null;
            if (store.adBlock()) {
                // Only a real link the user tapped (hit-test URL,
                // user gesture, not an ad target) opens a tab.
                // Everything else — popunder with no gesture, ad
                // target, or window.open from a video/player click
                // handler (no hit URL; legit opens go through the
                // page-JS bridge instead) — goes to a hidden ad sink
                // so the script believes a window opened but nothing
                // is shown and no ad page loads.
                if (isUserGesture && url != null && url.startsWith("http")
                        && !isAdNavigation(url)) {
                    openTab(url, tab.incognito);
                    return true;
                }
                tab.blocked++;
                DownloadEngine.logCandidate("BLOCKED popup host="
                        + hostOf(url == null ? "" : url)
                        + " gesture=" + isUserGesture + " "
                        + (url == null ? "(window.open)" : url));
                if (tab == tab()) updateVideoChip();
                sinkPopupWindow(resultMsg);
                return true;
            }
            if (url != null && url.startsWith("http")) {
                openTab(url, tab.incognito);
                return true;
            }
            final Tab newTab = new Tab();
            newTab.incognito = tab.incognito;
            newTab.desktop = tab.desktop;
            newTab.web = createWebView(newTab);
            tabs.add(newTab);
            showTab(tabs.size() - 1);
            WebView.WebViewTransport transport =
                    (WebView.WebViewTransport) resultMsg.obj;
            transport.setWebView(newTab.web);
            resultMsg.sendToTarget();
            return true;
        }

        /** Hidden sink for popunder windows: loads nothing, shows nothing. */
        private void sinkPopupWindow(Message resultMsg) {
            try {
                final WebView sink = new WebView(MainActivity.this);
                sink.getSettings().setJavaScriptEnabled(false);
                sink.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(
                            WebView view, WebResourceRequest request) {
                        return true;
                    }

                    @Override
                    public WebResourceResponse shouldInterceptRequest(
                            WebView view, WebResourceRequest request) {
                        return new WebResourceResponse("text/html", "utf-8",
                                new java.io.ByteArrayInputStream(
                                        new byte[0]));
                    }
                });
                WebView.WebViewTransport transport =
                        (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(sink);
                resultMsg.sendToTarget();
                handler.postDelayed(new Runnable() {
                    @Override public void run() {
                        try {
                            sink.stopLoading();
                            sink.destroy();
                        } catch (Exception ignored) { }
                    }
                }, 3000);
            } catch (Exception e) {
                DownloadEngine.logCandidate("BLOCKED popup sink failed: "
                        + e.getMessage());
            }
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            fullscreenView = view;
            fullscreenCallback = callback;
            fullscreenContainer.removeAllViews();
            fullscreenContainer.addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            fullscreenContainer.setVisibility(View.VISIBLE);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        @Override
        public void onHideCustomView() {
            exitFullscreen();
        }

        @Override
        public boolean onShowFileChooser(WebView view,
                                         ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            fileCallback = callback;
            Intent intent = params.createIntent();
            try {
                startActivityForResult(intent, 41);
            } catch (Exception e) {
                fileCallback = null;
                toast("No file picker available");
                return false;
            }
            return true;
        }

        @Override
        public void onPermissionRequest(final PermissionRequest request) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("Site permission")
                            .setMessage("Allow this site to use camera / microphone?")
                            .setPositiveButton("Allow",
                                    new DialogInterface.OnClickListener() {
                                        @Override public void onClick(
                                                DialogInterface d, int w) {
                                            if (checkSelfPermission(Manifest.permission.CAMERA)
                                                    != PackageManager.PERMISSION_GRANTED
                                                    || checkSelfPermission(
                                                            Manifest.permission.RECORD_AUDIO)
                                                    != PackageManager.PERMISSION_GRANTED) {
                                                requestPermissions(new String[]{
                                                        Manifest.permission.CAMERA,
                                                        Manifest.permission.RECORD_AUDIO}, 8);
                                            }
                                            request.grant(request.getResources());
                                        }
                                    })
                            .setNegativeButton("Block",
                                    new DialogInterface.OnClickListener() {
                                        @Override public void onClick(
                                                DialogInterface d, int w) {
                                            request.deny();
                                        }
                                    })
                            .show();
                }
            });
        }

        @Override
        public void onGeolocationPermissionsShowPrompt(
                final String origin,
                final GeolocationPermissions.Callback callback) {
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Location")
                    .setMessage(origin + " wants your location. Allow?")
                    .setPositiveButton("Allow", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            if (checkSelfPermission(
                                    Manifest.permission.ACCESS_FINE_LOCATION)
                                    != PackageManager.PERMISSION_GRANTED) {
                                requestPermissions(new String[]{
                                        Manifest.permission.ACCESS_FINE_LOCATION}, 9);
                            }
                            callback.invoke(origin, true, false);
                        }
                    })
                    .setNegativeButton("Block", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            callback.invoke(origin, false, false);
                        }
                    })
                    .show();
        }

        @Override
        public boolean onJsAlert(WebView view, String url, String message,
                                 final JsResult result) {
            new AlertDialog.Builder(MainActivity.this)
                    .setMessage(message)
                    .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            result.confirm();
                        }
                    })
                    .setOnCancelListener(new DialogInterface.OnCancelListener() {
                        @Override public void onCancel(DialogInterface d) {
                            result.cancel();
                        }
                    })
                    .show();
            return true;
        }

        @Override
        public boolean onJsConfirm(WebView view, String url, String message,
                                   final JsResult result) {
            new AlertDialog.Builder(MainActivity.this)
                    .setMessage(message)
                    .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            result.confirm();
                        }
                    })
                    .setNegativeButton("Cancel",
                            new DialogInterface.OnClickListener() {
                                @Override public void onClick(DialogInterface d, int w) {
                                    result.cancel();
                                }
                            })
                    .show();
            return true;
        }

        @Override
        public boolean onJsPrompt(WebView view, String url, String message,
                                  String defaultValue, final JsPromptResult result) {
            final EditText input = new EditText(MainActivity.this);
            input.setText(defaultValue == null ? "" : defaultValue);
            new AlertDialog.Builder(MainActivity.this)
                    .setMessage(message)
                    .setView(input)
                    .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            result.confirm(input.getText().toString());
                        }
                    })
                    .setNegativeButton("Cancel",
                            new DialogInterface.OnClickListener() {
                                @Override public void onClick(DialogInterface d, int w) {
                                    result.cancel();
                                }
                            })
                    .show();
            return true;
        }
    }

    private void exitFullscreen() {
        if (fullscreenView == null) return;
        fullscreenContainer.removeAllViews();
        fullscreenContainer.setVisibility(View.GONE);
        fullscreenView = null;
        if (fullscreenCallback != null) {
            fullscreenCallback.onCustomViewHidden();
            fullscreenCallback = null;
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 42) {
            VpnController.onConsentResult(this, resultCode == RESULT_OK);
            return;
        }
        if (requestCode == 41 && fileCallback != null) {
            Uri[] result = WebChromeClient.FileChooserParams
                    .parseResult(resultCode, data);
            fileCallback.onReceiveValue(result);
            fileCallback = null;
        }
    }

    private boolean onWebLongPress(final Tab t) {
        WebView.HitTestResult hit = t.web.getHitTestResult();
        if (hit == null) return false;
        final String extra = hit.getExtra();
        int type = hit.getType();
        if (extra == null || (!extra.startsWith("http")
                && type != WebView.HitTestResult.IMAGE_TYPE
                && type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)) {
            return false;
        }
        final boolean image = type == WebView.HitTestResult.IMAGE_TYPE
                || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE;
        String[] items = image
                ? new String[]{"Open image in new tab", "Download image", "Copy link"}
                : new String[]{"Open in new tab", "Open in incognito tab",
                        "Copy link", "Download link"};
        new AlertDialog.Builder(this)
                .setTitle(shorten(extra, 60))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (image) {
                            if (which == 0) openTab(extra, t.incognito);
                            else if (which == 1) {
                                startFileDownload(extra, null, null, "image/*");
                            } else copyText(extra);
                        } else {
                            if (which == 0) openTab(extra, t.incognito);
                            else if (which == 1) openTab(extra, true);
                            else if (which == 2) copyText(extra);
                            else startFileDownload(extra, null, null, null);
                        }
                    }
                })
                .show();
        return true;
    }

    private void copyText(String text) {
        ClipboardManager cm = (ClipboardManager)
                getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("GlideBrowser", text));
            toast("Copied");
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------ menu & panels

    private LinearLayout card(int color) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(roundedStroke(color, 18, COLOR_SURFACE2));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        return c;
    }

    private LinearLayout gridCell(String glyph, String label,
                                  View.OnClickListener listener) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setBackground(roundedStroke(COLOR_SURFACE, 18, COLOR_SURFACE2));
        cell.setPadding(dp(6), dp(14), dp(6), dp(12));
        TextView icon = iconTile(glyph, 0xFF24404F, COLOR_TEAL);
        cell.addView(icon, new LinearLayout.LayoutParams(dp(46), dp(46)));
        TextView name = text(label, 12, COLOR_TEXT, false);
        name.setGravity(Gravity.CENTER);
        name.setSingleLine(true);
        cell.addView(name, matchWrap(8));
        cell.setOnClickListener(listener);
        return cell;
    }

    private LinearLayout gridRow(View... cells) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < cells.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) p.leftMargin = dp(10);
            row.addView(cells[i], p);
        }
        return row;
    }

    /** Bottom-sheet style menu: cards + icon grid, like modern browsers. */
    private void showMenu() {
        final Tab t = tab();
        panelHeader("GlideBrowser");
        LinearLayout content = new LinearLayout(this);
        panelScroll(content);

        // VPN + Adblock cards side by side
        LinearLayout vpnCard = card(COLOR_SURFACE);
        vpnCard.addView(text("🛡  VPN", 16, COLOR_TEXT, true));
        vpnCard.addView(statusChip(VpnController.isConnected()
                ? "On — " + VpnController.protocolLabel(
                        VpnController.activeProtocol())
                : VpnController.isConnecting() ? "Connecting…" : "Off",
                VpnController.isConnected()), matchWrap(8));
        vpnCard.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showVpnPanel(); }
        });
        LinearLayout adCard = card(COLOR_SURFACE);
        adCard.addView(text("🚫  Adblock", 16, COLOR_TEXT, true));
        adCard.addView(statusChip(store.adBlock()
                ? "On • " + (t == null ? 0 : t.blocked) + " blocked" : "Off",
                store.adBlock()), matchWrap(8));
        adCard.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                store.setAdBlock(!store.adBlock());
                showMenu();
            }
        });
        content.addView(gridRow(vpnCard, adCard), matchWrap(6));

        // Manual download path: always present, lists every stream
        // collected on this page with the playing one first.
        LinearLayout downloadRow = new LinearLayout(this);
        downloadRow.setOrientation(LinearLayout.HORIZONTAL);
        downloadRow.setGravity(Gravity.CENTER_VERTICAL);
        downloadRow.setBackground(roundedStroke(COLOR_SURFACE, 18,
                COLOR_SURFACE2));
        downloadRow.setPadding(dp(14), dp(12), dp(14), dp(12));
        downloadRow.addView(iconTile("⬇", COLOR_ACCENT, COLOR_ACCENT_TEXT),
                new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout downloadLabels = new LinearLayout(this);
        downloadLabels.setOrientation(LinearLayout.VERTICAL);
        downloadLabels.addView(text("Download video", 16, COLOR_TEXT, true));
        int found = 0;
        if (t != null) {
            for (Candidate c : candidateSnapshot(t)) {
                if (!c.hardRejected()) found++;
            }
        }
        downloadLabels.addView(text(found > 0
                ? found + " stream" + (found == 1 ? "" : "s")
                        + " found on this page"
                : "Play a video, then tap here",
                13, COLOR_MUTED, false), matchWrap(2));
        LinearLayout.LayoutParams downloadLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        downloadLp.leftMargin = dp(12);
        downloadRow.addView(downloadLabels, downloadLp);
        downloadRow.addView(text("›", 22, COLOR_MUTED, false));
        downloadRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showCandidateList(); }
        });
        content.addView(downloadRow, matchWrap(10));

        LinearLayout blockedCard = card(COLOR_SURFACE);
        blockedCard.addView(text(String.valueOf(t == null ? 0 : t.blocked),
                22, COLOR_TEXT, true));
        blockedCard.addView(text("Ads & trackers blocked in this tab",
                13, COLOR_MUTED, false), matchWrap(2));
        content.addView(blockedCard, matchWrap(10));

        content.addView(gridRow(
                gridCell("🗑", "Clear history", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        store.clearHistory();
                        toast("History cleared");
                        showMenu();
                    }
                }),
                gridCell("◷", "History", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        showListPanel("History", store.history(), 2);
                    }
                }),
                gridCell("★", "Bookmarks", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        showListPanel("Bookmarks", store.bookmarks(), 1);
                    }
                }),
                gridCell("⚙", "Settings", new View.OnClickListener() {
                    @Override public void onClick(View v) { showSettings(); }
                })), matchWrap(12));

        content.addView(gridRow(
                gridCell("＋", "New tab", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        hidePanel(); openTab(HOME, false);
                    }
                }),
                gridCell("🕶", "Private tab", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        hidePanel(); openTab(HOME, true);
                    }
                }),
                gridCell("⬇", "Downloads", new View.OnClickListener() {
                    @Override public void onClick(View v) { showDownloadsPanel(); }
                }),
                gridCell("☆", t != null && store.isBookmarked(t.url)
                        ? "Bookmarked" : "Bookmark",
                        new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (t != null && !HOME.equals(t.url)) {
                            boolean added = store.toggleBookmark(t.title, t.url);
                            toast(added ? "Bookmark added" : "Bookmark removed");
                            refreshHomeBookmarks();
                            showMenu();
                        } else toast("Open a page first");
                    }
                })), matchWrap(10));

        content.addView(gridRow(
                gridCell("🔍", "Find in page", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        hidePanel();
                        findBar.setVisibility(View.VISIBLE);
                        if (findBar.getChildCount() > 0) {
                            findBar.getChildAt(0).requestFocus();
                        }
                    }
                }),
                gridCell("🖥", t != null && t.desktop
                        ? "Desktop ✓" : "Desktop site",
                        new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (t != null) {
                            t.desktop = !t.desktop;
                            applyUserAgent(t, t.web);
                            if (!HOME.equals(t.url)) t.web.reload();
                            toast(t.desktop ? "Desktop site on"
                                    : "Desktop site off");
                            hidePanel();
                        }
                    }
                }),
                gridCell("↗", "Share", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (t != null && !HOME.equals(t.url)) {
                            Intent share = new Intent(Intent.ACTION_SEND);
                            share.setType("text/plain");
                            share.putExtra(Intent.EXTRA_TEXT, t.url);
                            share.putExtra(Intent.EXTRA_SUBJECT, t.title);
                            startActivity(Intent.createChooser(share, "Share"));
                        } else toast("Open a page first");
                    }
                }),
                gridCell("⏻", "Exit", new View.OnClickListener() {
                    @Override public void onClick(View v) { finish(); }
                })), matchWrap(10));
    }

    private void showAbout() {
        Tab t = tab();
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("GlideBrowser 1.1.0")
                .setMessage("A lightweight hand-written browser with built-in "
                        + "ad blocking, IP Chakra VPN (WARP, OpenVPN "
                        + "countries and stealth links) and exact "
                        + "playing-video download from any site.\n\n"
                        + "Ads blocked in this tab: " + (t == null ? 0 : t.blocked)
                        + "\nDownloads save to Downloads/GlideBrowser.")
                .setPositiveButton("OK", null)
                .setNeutralButton("Copy diagnostics",
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                copyText(VpnController.diagnostics(
                                        MainActivity.this)
                                        + "\n--- video ---\n"
                                        + DownloadEngine.diagnostics());
                                toast("Diagnostics copied");
                            }
                        })
                .create();
        dialog.show();
        styleDialog(dialog);
    }

    private LinearLayout panelHeader(String title) {
        if (!"VPN servers".equals(title)) vpnPanelOpen = false;
        overlayPanel.removeAllViews();
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(10), dp(16), dp(10));
        TextView close = iconButton("‹");
        close.setTextSize(28);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { hidePanel(); }
        });
        header.addView(close);
        TextView titleView = text(title, 20, COLOR_TEXT, true);
        titleView.setSingleLine(true);
        header.addView(titleView);
        overlayPanel.addView(header);
        overlayPanel.setVisibility(View.VISIBLE);
        return overlayPanel;
    }

    private void hidePanel() {
        vpnPanelOpen = false;
        overlayPanel.setVisibility(View.GONE);
        overlayPanel.removeAllViews();
    }

    private ScrollView panelScroll(LinearLayout content) {
        ScrollView scroll = new ScrollView(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(6), dp(18), dp(24));
        scroll.addView(content);
        overlayPanel.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return scroll;
    }

    /** kind: 1 bookmarks, 2 history, 3 downloads */
    private void showListPanel(final String title, List<Store.Entry> entries,
                               final int kind) {
        panelHeader(title);
        LinearLayout content = new LinearLayout(this);
        panelScroll(content);
        if (entries.isEmpty()) {
            content.addView(emptyState(
                    kind == 1 ? "★" : kind == 2 ? "◷" : "⬇",
                    kind == 1 ? "No bookmarks yet"
                            : kind == 2 ? "No history yet"
                            : "No downloads yet",
                    kind == 3
                            ? "Play a video and tap ⬇ Video — the exact "
                                    + "playing stream downloads here."
                            : "Pages you save will appear here."),
                    matchWrap(10));
        }
        for (final Store.Entry e : entries) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(rounded(COLOR_SURFACE, 14));
            row.setPadding(dp(14), dp(11), dp(14), dp(11));
            row.addView(text(shorten(e.title, 60), 15, COLOR_TEXT, false));
            row.addView(text(shorten(e.url, 70), 12, COLOR_MUTED, false),
                    matchWrap(2));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (kind == 3) {
                        toast(e.url);
                    } else {
                        hidePanel();
                        loadInTab(tab(), e.url);
                    }
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle(shorten(e.title, 50))
                            .setItems(new String[]{"Delete"},
                                    new DialogInterface.OnClickListener() {
                                        @Override public void onClick(
                                                DialogInterface d, int w) {
                                            if (kind == 1) store.removeBookmark(e.url);
                                            else if (kind == 2) store.removeHistory(e.url);
                                            else store.removeDownload(e.url);
                                            showListPanel(title,
                                                    kind == 1 ? store.bookmarks()
                                                            : kind == 2 ? store.history()
                                                            : store.downloads(), kind);
                                        }
                                    })
                            .show();
                    return true;
                }
            });
            content.addView(row, matchWrap(8));
        }
        if (!entries.isEmpty() && kind != 1) {
            Button clear = button(kind == 2 ? "Clear history" : "Clear list", false);
            clear.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (kind == 2) store.clearHistory();
                    else store.clearDownloads();
                    showListPanel(title, new ArrayList<Store.Entry>(), kind);
                }
            });
            content.addView(clear, matchWrap(16));
        }
    }

    private void showTabSwitcher() {
        panelHeader("Tabs (" + tabs.size() + ")");
        LinearLayout content = new LinearLayout(this);
        panelScroll(content);
        boolean anyPrivate = false;
        for (Tab t : tabs) if (t.incognito) anyPrivate = true;
        addTabCards(content, false, "Normal");
        if (anyPrivate) addTabCards(content, true, "Private");
        content.addView(gridRow(
                gridCell("＋", "New tab", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        hidePanel(); openTab(HOME, false);
                    }
                }),
                gridCell("🕶", "New private tab", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        hidePanel(); openTab(HOME, true);
                    }
                })), matchWrap(16));
    }

    private void addTabCards(LinearLayout content, boolean incognito,
                             String heading) {
        content.addView(sectionTitle(heading.toUpperCase()), matchWrap(14));
        LinearLayout row = null;
        int col = 0;
        for (int i = 0; i < tabs.size(); i++) {
            final int index = i;
            final Tab t = tabs.get(i);
            if (t.incognito != incognito) continue;
            if (col % 2 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                content.addView(row, matchWrap(10));
            }
            LinearLayout cardView = card(index == currentTab
                    ? COLOR_SURFACE2 : COLOR_SURFACE);
            LinearLayout titleRow = new LinearLayout(this);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = text(shorten(t.title, 26), 14, COLOR_TEXT,
                    index == currentTab);
            titleRow.addView(title, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView close = iconButton("✕");
            close.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    closeTab(index);
                    if (overlayPanel.getVisibility() == View.VISIBLE) {
                        showTabSwitcher();
                    }
                }
            });
            titleRow.addView(close);
            cardView.addView(titleRow);
            TextView preview = text(incognito ? "🕶" : "🌐", 30,
                    COLOR_TEAL, false);
            preview.setGravity(Gravity.CENTER);
            preview.setBackground(rounded(0xFF173B4A, 14));
            preview.setPadding(0, dp(22), 0, dp(22));
            cardView.addView(preview, matchWrap(8));
            cardView.addView(text(shorten(HOME.equals(t.url)
                    ? "Start page" : t.url, 34), 11, COLOR_MUTED, false),
                    matchWrap(8));
            cardView.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    hidePanel(); showTab(index);
                }
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (col % 2 == 1) p.leftMargin = dp(10);
            row.addView(cardView, p);
            col++;
        }
    }

    private View categoryRow(String glyph, String title, String subtitle,
                             View.OnClickListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(roundedStroke(COLOR_SURFACE, 16, COLOR_SURFACE2));
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        row.addView(iconTile(glyph, 0xFF24404F, COLOR_TEAL),
                new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(text(title, 16, COLOR_TEXT, false));
        labels.addView(text(subtitle, 13, COLOR_MUTED, false), matchWrap(2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(12);
        row.addView(labels, lp);
        row.addView(text("›", 22, COLOR_MUTED, false));
        row.setOnClickListener(listener);
        return row;
    }

    private void showSettings() {
        panelHeader("Settings");
        final LinearLayout content = new LinearLayout(this);
        panelScroll(content);
        content.addView(gridRow(
                gridCell("🛡", "VPN", new View.OnClickListener() {
                    @Override public void onClick(View v) { showVpnPanel(); }
                }),
                gridCell("🚫", "Adblock", new View.OnClickListener() {
                    @Override public void onClick(View v) { showAdblockSettings(); }
                }),
                gridCell("⬇", "Downloads", new View.OnClickListener() {
                    @Override public void onClick(View v) { showDownloadsPanel(); }
                }),
                gridCell("★", "Bookmarks", new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        showListPanel("Bookmarks", store.bookmarks(), 1);
                    }
                })), matchWrap(6));
        content.addView(categoryRow("🛡", "VPN",
                VpnController.isConnected()
                        ? "Connected — " + VpnController.selectionLabel(this)
                        : "IP Chakra — WARP, OpenVPN countries, stealth",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showVpnPanel(); }
                }), matchWrap(8));
        content.addView(categoryRow("🚫", "Adblock",
                store.adBlock() ? "On — ads and trackers blocked"
                        : "Off",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showAdblockSettings(); }
                }), matchWrap(2));
        content.addView(categoryRow("🔒", "Privacy",
                "Clear cookies, cache and browsing data",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showPrivacySettings(); }
                }), matchWrap(2));
        content.addView(categoryRow("⚙", "General",
                "Search engine, desktop site and text size",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showGeneralSettings(); }
                }), matchWrap(2));
        content.addView(categoryRow("▶", "Player & downloads",
                "Exact playing-video download, quality and diagnostics",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showDownloadsPanel(); }
                }), matchWrap(2));
        content.addView(categoryRow("ⓘ", "About GlideBrowser",
                "Version, ads blocked and diagnostics",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showAbout(); }
                }), matchWrap(2));
    }

    private void showAdblockSettings() {
        panelHeader("Adblock");
        LinearLayout content = new LinearLayout(this);
        panelScroll(content);
        Tab t = tab();
        content.addView(text(String.valueOf(t == null ? 0 : t.blocked),
                30, COLOR_TEXT, true), matchWrap(10));
        content.addView(text("Ads & trackers blocked in this tab",
                13, COLOR_MUTED, false), matchWrap(2));
        content.addView(settingRow("Ad blocking",
                store.adBlock() ? "On" : "Off",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        store.setAdBlock(!store.adBlock());
                        showAdblockSettings();
                    }
                }), matchWrap(16));
    }

    private void showPrivacySettings() {
        panelHeader("Privacy");
        LinearLayout content = new LinearLayout(this);
        panelScroll(content);
        content.addView(settingRow("Clear browsing data",
                "History, cookies, cache",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("Clear browsing data?")
                                .setMessage("History, cookies and cache will be removed.")
                                .setPositiveButton("Clear",
                                        new DialogInterface.OnClickListener() {
                                            @Override public void onClick(
                                                    DialogInterface d, int w) {
                                                store.clearHistory();
                                                CookieManager.getInstance()
                                                        .removeAllCookies(null);
                                                WebStorage.getInstance().deleteAllData();
                                                for (Tab tb : tabs) {
                                                    tb.web.clearCache(true);
                                                    tb.web.clearHistory();
                                                }
                                                toast("Browsing data cleared");
                                            }
                                        })
                                .setNegativeButton("Cancel", null)
                                .show();
                    }
                }), matchWrap(6));
        content.addView(settingRow("Clear history only", "Keep cookies",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        store.clearHistory();
                        toast("History cleared");
                    }
                }), matchWrap(8));
    }

    private void showGeneralSettings() {
        panelHeader("General");
        LinearLayout content = new LinearLayout(this);
        panelScroll(content);
        content.addView(settingRow("Search engine", ENGINES[store.searchEngine()],
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("Search engine")
                                .setItems(ENGINES,
                                        new DialogInterface.OnClickListener() {
                                            @Override public void onClick(
                                                    DialogInterface d, int w) {
                                                store.setSearchEngine(w);
                                                showGeneralSettings();
                                            }
                                        })
                                .show();
                    }
                }), matchWrap(6));
        content.addView(settingRow("Desktop site by default",
                store.desktopDefault() ? "On" : "Off",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        store.setDesktopDefault(!store.desktopDefault());
                        showGeneralSettings();
                    }
                }), matchWrap(8));
        content.addView(settingRow("Text size", store.textZoom() + "%",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        final int[] sizes = {85, 100, 115, 130};
                        String[] labels = {"85%", "100%", "115%", "130%"};
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("Text size")
                                .setItems(labels,
                                        new DialogInterface.OnClickListener() {
                                            @Override public void onClick(
                                                    DialogInterface d, int w) {
                                                store.setTextZoom(sizes[w]);
                                                for (Tab tb : tabs) {
                                                    tb.web.getSettings()
                                                            .setTextZoom(sizes[w]);
                                                }
                                                showGeneralSettings();
                                            }
                                        })
                                .show();
                    }
                }), matchWrap(8));
    }

    private void showDownloadsPanel() {
        panelHeader("Downloads");
        LinearLayout content = new LinearLayout(this);
        panelScroll(content);
        List<Store.Entry> entries = store.downloads();
        LinearLayout folder = card(COLOR_SURFACE);
        folder.addView(text("📁", 30, COLOR_TEAL, false));
        folder.addView(text("Device downloads", 16, COLOR_TEXT, true),
                matchWrap(6));
        folder.addView(text(entries.size() + " items • Downloads/GlideBrowser",
                13, COLOR_MUTED, false), matchWrap(2));
        content.addView(folder, matchWrap(6));
        if (entries.isEmpty()) {
            content.addView(emptyState("⬇", "No downloads yet",
                    "Play a video and tap the orange ⬇ Video button — "
                            + "the exact playing stream is downloaded."),
                    matchWrap(14));
        }
        LinearLayout row = null;
        int col = 0;
        for (final Store.Entry e : entries) {
            if (col % 2 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                content.addView(row, matchWrap(10));
            }
            LinearLayout cell = card(COLOR_SURFACE);
            cell.addView(text("▶", 26, COLOR_TEAL, false));
            cell.addView(text(shorten(e.title, 44), 13, COLOR_TEXT, false),
                    matchWrap(6));
            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { toast(e.url); }
            });
            cell.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    store.removeDownload(e.url);
                    showDownloadsPanel();
                    return true;
                }
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (col % 2 == 1) p.leftMargin = dp(10);
            row.addView(cell, p);
            col++;
        }
        Button diag = button("Copy video diagnostics", false);
        diag.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                copyText(DownloadEngine.diagnostics());
                toast("Diagnostics copied");
            }
        });
        content.addView(diag, matchWrap(16));
    }

    private View settingRow(String title, String value,
                            View.OnClickListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(roundedStroke(COLOR_SURFACE, 16, COLOR_SURFACE2));
        row.setPadding(dp(16), dp(14), dp(14), dp(14));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(text(title, 15, COLOR_TEXT, false));
        if (value.length() > 18) {
            labels.addView(text(value, 12, COLOR_MUTED, false),
                    matchWrap(2));
        }
        row.addView(labels, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (value.length() <= 18) {
            row.addView(statusChip(value,
                    "On".equals(value) || value.endsWith("%")));
        }
        row.addView(text("  ›", 20, COLOR_MUTED, false));
        row.setOnClickListener(listener);
        return row;
    }

    // ------------------------------------------------------------ VPN panel

    private void showVpnPanel() {
        vpnPanelOpen = true;
        panelHeader("VPN servers");
        LinearLayout content = new LinearLayout(this);
        panelScroll(content);

        // Status cards, screenshot style: VPN flag + exit IP, and the
        // selected server/protocol with its state.
        LinearLayout statusCard = card(COLOR_SURFACE);
        LinearLayout statusTop = new LinearLayout(this);
        statusTop.setOrientation(LinearLayout.HORIZONTAL);
        statusTop.setGravity(Gravity.CENTER_VERTICAL);
        statusTop.addView(iconTile("🛡",
                VpnController.isConnected() ? COLOR_TEAL : 0xFF24404F,
                VpnController.isConnected()
                        ? COLOR_ACCENT_TEXT : COLOR_TEAL),
                new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout statusLabels = new LinearLayout(this);
        statusLabels.setOrientation(LinearLayout.VERTICAL);
        String flag = VpnController.isConnected()
                ? PoolClient.flagFor(VpnController.exitCountryCode()) : "";
        statusLabels.addView(text("VPN" + (flag.length() > 0
                ? "  " + flag : ""), 16, COLOR_TEXT, true));
        statusLabels.addView(text(VpnController.isConnected()
                ? VpnController.exitIp()
                        + (VpnController.speedText().length() > 0
                                ? " • " + VpnController.speedText() : "")
                : VpnController.isConnecting()
                        ? VpnController.stageText() : "Off",
                14, VpnController.isConnected()
                        ? COLOR_TEAL : COLOR_MUTED, false), matchWrap(2));
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        statusLp.leftMargin = dp(12);
        statusTop.addView(statusLabels, statusLp);
        statusCard.addView(statusTop);

        LinearLayout serverCard = card(COLOR_SURFACE);
        LinearLayout serverTop = new LinearLayout(this);
        serverTop.setOrientation(LinearLayout.HORIZONTAL);
        serverTop.setGravity(Gravity.CENTER_VERTICAL);
        serverTop.addView(iconTile("🌐", 0xFF24404F, COLOR_TEAL),
                new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout serverLabels = new LinearLayout(this);
        serverLabels.setOrientation(LinearLayout.VERTICAL);
        serverLabels.addView(text(VpnController.isConnected()
                && VpnController.serverLabel().length() > 0
                ? VpnController.serverLabel()
                : VpnController.selectionLabel(this),
                15, COLOR_TEXT, true));
        serverLabels.addView(text(VpnController.isConnected()
                ? VpnController.protocolLabel(
                        VpnController.activeProtocol()) + " • Connected"
                : VpnController.isConnecting()
                        ? VpnController.stageText() : "Off",
                13, COLOR_MUTED, false), matchWrap(2));
        LinearLayout.LayoutParams serverLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        serverLp.leftMargin = dp(12);
        serverTop.addView(serverLabels, serverLp);
        serverCard.addView(serverTop);
        content.addView(gridRow(statusCard, serverCard), matchWrap(6));

        if (VpnController.lastError().length() > 0
                && !VpnController.isConnected()) {
            content.addView(text(VpnController.lastError(), 13,
                    0xFFFF9A4D, false), matchWrap(10));
        }

        final Button toggle = button(VpnController.isConnected()
                ? "Disconnect" : VpnController.isConnecting()
                ? VpnController.stageText() : "Connect", true);
        toggle.setTextSize(17);
        toggle.setPadding(dp(10), dp(15), dp(10), dp(15));
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (VpnController.isConnected()
                        || VpnController.isConnecting()) {
                    VpnController.disconnect(MainActivity.this);
                    toast("VPN disconnected");
                    handler.postDelayed(new Runnable() {
                        @Override public void run() {
                            if (vpnPanelOpen) showVpnPanel();
                        }
                    }, 700);
                } else {
                    toggle.setText("Connecting…");
                    VpnController.connect(MainActivity.this,
                            vpnCallback());
                }
            }
        });
        content.addView(toggle, matchWrap(14));

        // Slow relay measured: one-tap escape to Fastest (WARP).
        if (VpnController.isConnected()
                && VpnController.speedMbps() >= 0
                && VpnController.speedMbps() < 2.0
                && !VpnController.PROTOCOL_WARP.equals(
                        VpnController.activeProtocol())) {
            content.addView(text("This server is slow ("
                    + VpnController.speedText()
                    + "). Fastest uses WARP and is usually far quicker.",
                    13, 0xFFFF9A4D, false), matchWrap(10));
            Button fastest = button("⚡  Switch to Fastest (WARP)", false);
            fastest.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    VpnController.connectFastest(MainActivity.this,
                            vpnCallback());
                    handler.postDelayed(new Runnable() {
                        @Override public void run() {
                            if (vpnPanelOpen) showVpnPanel();
                        }
                    }, 600);
                }
            });
            content.addView(fastest, matchWrap(14));
        }

        // Live stage updates while connecting.
        if (VpnController.isConnecting()) {
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (vpnPanelOpen && VpnController.isConnecting()) {
                        showVpnPanel();
                    }
                }
            }, 1000);
        }

        // Search countries
        final EditText search = new EditText(this);
        search.setHint("🔍  Search country");
        search.setHintTextColor(COLOR_MUTED);
        search.setTextColor(COLOR_TEXT);
        search.setTextSize(15);
        search.setSingleLine(true);
        search.setText(vpnSearchQuery);
        search.setBackground(roundedStroke(COLOR_SURFACE, 24,
                COLOR_SURFACE2));
        search.setPadding(dp(18), dp(12), dp(18), dp(12));
        content.addView(search, matchWrap(16));

        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        content.addView(listBox, matchWrap(4));
        buildVpnList(listBox);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,
                                                    int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s,
                                                int a, int b, int c) {
                vpnSearchQuery = s.toString();
                buildVpnList(listBox);
            }
            @Override public void afterTextChanged(Editable s) { }
        });

        // Load/refresh the pool in the background; cached list (if
        // any) is already on screen.
        VpnController.loadPool(this, false, new Runnable() {
            @Override public void run() {
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (vpnPanelOpen) buildVpnList(listBox);
                    }
                });
            }
        });

        Button refresh = button("↻  Refresh server list", false);
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                toast("Refreshing servers…");
                VpnController.loadPool(MainActivity.this, true,
                        new Runnable() {
                            @Override public void run() {
                                handler.post(new Runnable() {
                                    @Override public void run() {
                                        if (vpnPanelOpen) {
                                            buildVpnList(listBox);
                                        }
                                    }
                                });
                            }
                        });
            }
        });
        content.addView(refresh, matchWrap(18));

        Button diag = button("Copy VPN diagnostics", false);
        diag.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                copyText(VpnController.diagnostics(MainActivity.this));
                toast("Diagnostics copied");
            }
        });
        content.addView(diag, matchWrap(10));
        Button alwaysOn = button("Always-on VPN / kill switch settings",
                false);
        alwaysOn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    startActivity(new Intent("android.net.vpn.SETTINGS"));
                } catch (Exception e) {
                    try {
                        startActivity(new Intent(
                                android.provider.Settings.ACTION_VPN_SETTINGS));
                    } catch (Exception ignored) {
                        toast("Open Settings → Network → VPN");
                    }
                }
            }
        });
        content.addView(alwaysOn, matchWrap(10));
        content.addView(text("WARP (WireGuard), OpenVPN country servers "
                + "and stealth links — all system-wide, every app goes "
                + "through the VPN. Connected is shown only after the "
                + "exit IP verifies. Country servers are free VPNGate "
                + "relays run by volunteers; if one does not answer, "
                + "the next server in that country is tried itself.",
                12, COLOR_MUTED, false), matchWrap(14));
    }

    private VpnController.Callback vpnCallback() {
        return new VpnController.Callback() {
            @Override public void onResult(final boolean ok,
                                           final String message) {
                handler.post(new Runnable() {
                    @Override public void run() {
                        toast(message);
                        if (vpnPanelOpen) showVpnPanel();
                    }
                });
            }
        };
    }

    private View vpnRow(String glyph, String title, String subtitle,
                        boolean selected, View.OnClickListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(roundedStroke(
                selected ? 0xFF173B36 : COLOR_SURFACE, 16,
                selected ? 0xFF1F5C52 : COLOR_SURFACE2));
        row.setPadding(dp(14), dp(11), dp(14), dp(11));
        TextView flag = text(glyph, 22, COLOR_TEXT, false);
        flag.setGravity(Gravity.CENTER);
        row.addView(flag, new LinearLayout.LayoutParams(dp(44),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(text(title, 16, COLOR_TEXT, selected));
        if (subtitle != null && subtitle.length() > 0) {
            labels.addView(text(subtitle, 12, COLOR_MUTED, false),
                    matchWrap(2));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(10);
        row.addView(labels, lp);
        if (selected) {
            row.addView(text("✓", 20, COLOR_TEAL, true));
        }
        row.setOnClickListener(listener);
        return row;
    }

    private void buildVpnList(final LinearLayout listBox) {
        listBox.removeAllViews();
        String query = vpnSearchQuery.trim().toLowerCase();
        String kind = VpnController.selectionKind(this);
        String selectedId = VpnController.selectionId(this);

        if (query.length() == 0) {
            listBox.addView(vpnRow("⚡", "Fastest server",
                    "Lowest ping measured from this phone",
                    false, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            toast("Measuring fastest server…");
                            VpnController.connectFastest(
                                    MainActivity.this, vpnCallback());
                            showVpnPanel();
                        }
                    }), matchWrap(8));

            listBox.addView(sectionTitle("WARP"), matchWrap(16));
            for (final String[] server : VpnController.SERVERS) {
                boolean selected = VpnController.PROTOCOL_WARP.equals(kind)
                        && server[0].equals(selectedId);
                listBox.addView(vpnRow("🌐",
                        server[1].replace("🌐 ", ""),
                        "WireGuard • " + server[2], selected,
                        new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                VpnController.selectWarp(
                                        MainActivity.this,
                                        server[0], server[2]);
                                toast("Connecting " + server[1] + "…");
                                VpnController.connectWarp(
                                        MainActivity.this, vpnCallback());
                                showVpnPanel();
                            }
                        }), matchWrap(8));
            }
        }

        listBox.addView(sectionTitle("OPENVPN COUNTRIES"), matchWrap(18));
        PoolClient pool = VpnController.pool(this);
        List<PoolClient.Country> countries = pool.countries();
        if (countries.isEmpty()) {
            if (VpnController.isPoolLoading()
                    || pool.error.length() == 0) {
                LinearLayout loading = new LinearLayout(this);
                loading.setOrientation(LinearLayout.HORIZONTAL);
                loading.setGravity(Gravity.CENTER_VERTICAL);
                loading.setBackground(rounded(COLOR_SURFACE, 16));
                loading.setPadding(dp(16), dp(16), dp(16), dp(16));
                loading.addView(new ProgressBar(this));
                TextView label = text("Loading country servers…",
                        14, COLOR_MUTED, false);
                LinearLayout.LayoutParams lp =
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.leftMargin = dp(14);
                loading.addView(label, lp);
                listBox.addView(loading, matchWrap(8));
            } else {
                listBox.addView(emptyState("🌐",
                        "Server list unavailable", pool.error),
                        matchWrap(8));
            }
        } else {
            int shown = 0;
            for (final PoolClient.Country country : countries) {
                if (query.length() > 0
                        && !country.name.toLowerCase().contains(query)
                        && !country.code.toLowerCase().contains(query)) {
                    continue;
                }
                shown++;
                PoolClient.Server best = country.best();
                StringBuilder sub = new StringBuilder();
                sub.append(country.servers.size()).append(" servers");
                if (best != null && best.pingMs > 2) {
                    sub.append("  •  ").append(best.pingMs).append(" ms");
                }
                if (best != null && best.mbps > 0) {
                    sub.append("  •  ").append(best.mbps).append(" Mbps");
                }
                boolean selected =
                        VpnController.PROTOCOL_OPENVPN.equals(kind)
                                && country.code.equalsIgnoreCase(selectedId);
                listBox.addView(vpnRow(PoolClient.flagFor(country.code),
                        country.name, sub.toString(), selected,
                        new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                VpnController.selectCountry(
                                        MainActivity.this, country.code,
                                        country.name);
                                toast("Connecting " + country.name + "…");
                                VpnController.connectCountry(
                                        MainActivity.this, country.code,
                                        vpnCallback());
                                showVpnPanel();
                            }
                        }), matchWrap(8));
            }
            if (shown == 0) {
                listBox.addView(emptyState("🔍", "No country matches",
                        "Try another search."), matchWrap(8));
            }
        }

        if (query.length() == 0) {
            listBox.addView(sectionTitle("STEALTH (XRAY)"), matchWrap(18));
            List<String> links = VpnController.stealthLinks(this);
            if (links.isEmpty()) {
                listBox.addView(text("Import your own vless://, trojan://, "
                        + "ss://, vmess:// or hysteria2:// link and it "
                        + "connects through the built-in Xray core.",
                        13, COLOR_MUTED, false), matchWrap(8));
            }
            for (int i = 0; i < links.size(); i++) {
                final int index = i;
                StealthLink.Info info = StealthLink.parse(links.get(i));
                String title = info != null ? info.displayName()
                        : "Stealth server " + (i + 1);
                String subtitle = info != null
                        ? info.tier + " • " + info.scheme + " • "
                                + info.host + ":" + info.port
                        : "Invalid link";
                boolean selected = VpnController.PROTOCOL_XRAY.equals(kind)
                        && String.valueOf(index).equals(selectedId);
                LinearLayout rowWrap = new LinearLayout(this);
                rowWrap.setOrientation(LinearLayout.HORIZONTAL);
                rowWrap.setGravity(Gravity.CENTER_VERTICAL);
                View row = vpnRow("🕶", title, subtitle, selected,
                        new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                StealthLink.Info parsed = StealthLink.parse(
                                        VpnController.stealthLinks(
                                                MainActivity.this)
                                                .get(index));
                                VpnController.selectStealth(
                                        MainActivity.this, index,
                                        parsed != null
                                                ? parsed.displayName()
                                                : "Stealth server");
                                toast("Connecting stealth server…");
                                VpnController.connectStealth(
                                        MainActivity.this, index,
                                        vpnCallback());
                                showVpnPanel();
                            }
                        });
                rowWrap.addView(row, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView delete = iconButton("✕");
                delete.setTextColor(COLOR_MUTED);
                delete.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("Remove stealth server?")
                                .setPositiveButton("Remove",
                                        new DialogInterface.OnClickListener() {
                                            @Override public void onClick(
                                                    DialogInterface d,
                                                    int w) {
                                                VpnController
                                                        .removeStealthLink(
                                                                MainActivity.this,
                                                                index);
                                                showVpnPanel();
                                            }
                                        })
                                .setNegativeButton("Cancel", null)
                                .show();
                    }
                });
                rowWrap.addView(delete);
                listBox.addView(rowWrap, matchWrap(8));
            }
            Button importLink = button("＋  Import stealth link", false);
            importLink.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    showImportStealthDialog();
                }
            });
            listBox.addView(importLink, matchWrap(10));
        }
    }

    private void showImportStealthDialog() {
        final EditText input = new EditText(this);
        input.setHint("vless://…  trojan://…  ss://…  hysteria2://…");
        input.setHintTextColor(COLOR_MUTED);
        input.setTextColor(COLOR_TEXT);
        input.setSingleLine(false);
        input.setMinLines(2);
        input.setPadding(dp(16), dp(12), dp(16), dp(12));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Import stealth link")
                .setMessage("Paste a vless://, trojan://, ss://, "
                        + "vmess:// or hysteria2:// link. It is saved "
                        + "only on this phone.")
                .setView(input)
                .setPositiveButton("Save",
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d,
                                                            int w) {
                                String error = VpnController.addStealthLink(
                                        MainActivity.this,
                                        input.getText().toString());
                                toast(error != null ? error
                                        : "Stealth server saved");
                                if (error == null) showVpnPanel();
                            }
                        })
                .setNegativeButton("Cancel", null)
                .create();
        dialog.show();
        styleDialog(dialog);
    }

    // ------------------------------------------------------------ downloads

    private void startFileDownload(String url, String userAgent,
                                   String contentDisposition, String mimeType) {
        try {
            DownloadManager.Request request =
                    new DownloadManager.Request(Uri.parse(url));
            String name = URLUtil.guessFileName(url, contentDisposition, mimeType);
            request.setTitle(name);
            request.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS, "GlideBrowser/" + name);
            if (userAgent != null) request.addRequestHeader("User-Agent", userAgent);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) request.addRequestHeader("Cookie", cookie);
            DownloadManager dm = (DownloadManager)
                    getSystemService(Context.DOWNLOAD_SERVICE);
            dm.enqueue(request);
            store.addDownload(name, "Downloads/GlideBrowser/" + name);
            toast("Downloading " + name);
        } catch (Exception e) {
            toast("Download could not start");
        }
    }

    private void onVideoChip() {
        try {
            onVideoChipInner();
        } catch (Throwable e) {
            // A download tap must never crash the browser.
            DownloadEngine.logCandidate("DOWNLOAD tap failed: " + e);
            toast("Download could not start — try again");
        }
    }

    private void onVideoChipInner() {
        final Tab t = tab();
        if (t == null) return;
        if (DownloadEngine.isRunning()) {
            toast("A download is already running");
            return;
        }
        final String videoId = YouTubeExtractor.videoId(t.url);
        if (videoId != null) {
            toast("Reading qualities…");
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        final YouTubeExtractor.Result result =
                                YouTubeExtractor.extract(videoId);
                        handler.post(new Runnable() {
                            @Override public void run() {
                                showYouTubeQualities(result);
                            }
                        });
                    } catch (final Exception e) {
                        handler.post(new Runnable() {
                            @Override public void run() {
                                toast("Could not read YouTube qualities. "
                                        + "Try again in a minute.");
                            }
                        });
                    }
                }
            }, "glide-yt").start();
            return;
        }
        List<Candidate> sorted = sortedCandidates(t);
        if (sorted.isEmpty()) {
            // Rescan the page once before giving up.
            rescanSniff(t, "chip-empty");
            toast("Looking for the playing video… play it, then tap again.");
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    List<Candidate> retry = sortedCandidates(t);
                    if (!retry.isEmpty()) pickFastestThenQuality(t, retry);
                    else showCandidateList();
                }
            }, 1500);
            return;
        }
        pickFastestThenQuality(t, sorted);
    }

    /**
     * Download candidates in choice order: the playing video's own
     * stream first, then verified, then inconclusive probes.
     * Hard-rejected (ad/sample/live) candidates never appear, so an
     * ad is never downloaded while a real stream exists.
     */
    private List<Candidate> sortedCandidates(Tab t) {
        rebindPlaying(t);
        List<Candidate> sorted = new ArrayList<Candidate>();
        for (Candidate c : candidateSnapshot(t)) {
            if (!candidateExcluded(c)) sorted.add(c);
        }
        Collections.sort(sorted, new Comparator<Candidate>() {
            @Override public int compare(Candidate a, Candidate b) {
                return Candidate.compareForDownload(a, b);
            }
        });
        return sorted;
    }

    /** Manual "Download video" list: every collected stream. */
    private void showCandidateList() {
        final Tab t = tab();
        panelHeader("Download video");
        LinearLayout content = new LinearLayout(this);
        panelScroll(content);
        if (t == null || HOME.equals(t.url)) {
            content.addView(emptyState("▶", "No video page open",
                    "Open a page with a video, play it, and the streams "
                            + "found will appear here."), matchWrap(10));
            return;
        }
        if (YouTubeExtractor.videoId(t.url) != null) {
            content.addView(text("YouTube video — qualities up to 8K "
                    + "are read from YouTube directly.",
                    14, COLOR_MUTED, false), matchWrap(6));
            Button yt = button("⬇  Choose quality", true);
            yt.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    hidePanel();
                    onVideoChip();
                }
            });
            content.addView(yt, matchWrap(14));
            return;
        }
        if (t.playingTitle.length() > 0 || t.videoPlaying) {
            LinearLayout nowPlaying = card(COLOR_SURFACE);
            nowPlaying.addView(sectionTitle("NOW PLAYING"));
            nowPlaying.addView(text(t.playingTitle.length() > 0
                    ? t.playingTitle : t.title, 16, COLOR_TEXT, true),
                    matchWrap(6));
            String meta = (t.playingHeight > 0
                    ? t.playingHeight + "p" : "")
                    + (t.playingDurationMs > 0
                            ? "  •  " + formatDuration(t.playingDurationMs)
                            : "");
            if (meta.trim().length() > 0) {
                nowPlaying.addView(text(meta.trim(), 13, COLOR_TEAL, false),
                        matchWrap(2));
            }
            content.addView(nowPlaying, matchWrap(6));
        }
        List<Candidate> sorted = sortedCandidates(t);
        if (sorted.isEmpty()) {
            content.addView(emptyState("⬇", "No streams found yet",
                    "Play the video once — the exact playing stream "
                            + "will be listed here."), matchWrap(12));
            Button rescan = button("Scan page again", true);
            rescan.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    rescanSniff(t, "menu-rescan");
                    toast("Scanning…");
                    handler.postDelayed(new Runnable() {
                        @Override public void run() { showCandidateList(); }
                    }, 1500);
                }
            });
            content.addView(rescan, matchWrap(14));
            return;
        }
        content.addView(sectionTitle("STREAMS ON THIS PAGE"), matchWrap(16));
        final boolean hasBound = boundCandidate(t) != null;
        for (final Candidate c : sorted) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(roundedStroke(
                    c.boundToPlaying ? 0xFF173B36 : COLOR_SURFACE, 16,
                    c.boundToPlaying ? 0xFF1F5C52 : COLOR_SURFACE2));
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.addView(iconTile(c.type == Candidate.TYPE_DIRECT
                            ? "▶" : "≋",
                    c.boundToPlaying ? COLOR_TEAL : 0xFF24404F,
                    c.boundToPlaying ? COLOR_ACCENT_TEXT : COLOR_TEAL),
                    new LinearLayout.LayoutParams(dp(44), dp(44)));
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            String quality = c.height > 0 ? c.height + "p  •  " : "";
            labels.addView(text(quality + c.label().replace("\n", "  •  "),
                    14, COLOR_TEXT, c.boundToPlaying));
            labels.addView(text((c.boundToPlaying
                            ? "✓ Playing now  •  "
                            : hasBound || t.videoPlaying
                                    ? "Not the playing stream  •  " : "")
                            + c.probeLabel()
                            + (c.durationMs > 0
                                    ? "  •  " + formatDuration(c.durationMs)
                                    : "")
                            + (c.sizeBytes > 0
                                    ? "  •  " + DownloadEngine
                                            .formatBytes(c.sizeBytes)
                                    : ""),
                    12, c.boundToPlaying ? COLOR_TEAL : COLOR_MUTED, false),
                    matchWrap(2));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = dp(12);
            row.addView(labels, lp);
            row.addView(text("⬇", 18, COLOR_ACCENT, true));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    DownloadEngine.logCandidate("MANUAL pick " + c.url
                            + " bound=" + c.boundToPlaying
                            + " probe=" + c.probeLabel());
                    hidePanel();
                    List<Candidate> single = new ArrayList<Candidate>();
                    single.add(c);
                    // Keep the rest as fallback if this one fails.
                    for (Candidate other : sortedCandidates(t)) {
                        if (other != c) single.add(other);
                    }
                    showQualityPicker(t, single, null, -1, true, 0);
                }
            });
            content.addView(row, matchWrap(8));
        }
        content.addView(text("The playing video's stream is listed first "
                + "and is what the ⬇ Video button downloads. "
                + "Unverified streams stay available when a probe is "
                + "blocked (403/timeout) — they are ranked below "
                + "verified ones, never hidden.",
                12, COLOR_MUTED, false), matchWrap(14));
    }

    private static String formatDuration(long ms) {
        long totalSec = ms / 1000;
        long h = totalSec / 3600;
        long m = (totalSec % 3600) / 60;
        long sec = totalSec % 60;
        return h > 0
                ? String.format("%d:%02d:%02d", h, m, sec)
                : String.format("%d:%02d", m, sec);
    }

    /**
     * A video is playing but its exact stream is not bound yet and
     * resolution is still in flight (probes pending, or the playing
     * src has not been sniffed as a candidate). An unbound candidate
     * must never auto-start in this state.
     */
    private boolean resolvingPlaying(Tab t) {
        if (boundCandidate(t) != null) return false;
        if (!t.videoPlaying && !t.playingSrc.startsWith("http")) {
            return false;
        }
        if (t.playingSrc.startsWith("http")) {
            boolean seen = false;
            for (Candidate c : candidateSnapshot(t)) {
                if (sameStream(c.url, t.playingSrc)) {
                    seen = true;
                    break;
                }
            }
            if (!seen) return true;
        }
        for (Candidate c : candidateSnapshot(t)) {
            if (!candidateExcluded(c)
                    && c.probeState == Candidate.PROBE_UNKNOWN) {
                return true;
            }
        }
        return System.currentTimeMillis() - t.lastSegmentMs < 20000
                && t.lastSegmentUrl.length() > 0;
    }

    private void pickFastestThenQuality(final Tab t, final List<Candidate> sorted) {
        // The exact playing stream is the download target; server
        // speed racing only applies when nothing is bound.
        Candidate bound = boundCandidate(t);
        if (bound != null) {
            DownloadEngine.logCandidate("DOWNLOAD bound playing stream "
                    + bound.url + " (" + bound.bindNote + ") title="
                    + t.playingTitle);
            showQualityPicker(t, sorted, null, -1);
            return;
        }
        if (resolvingPlaying(t)) {
            // Playing stream still resolving: the quality picker
            // waits for binding instead of racing unbound servers.
            showQualityPicker(t, sorted, null, -1);
            return;
        }
        final List<Candidate> hls = new ArrayList<Candidate>();
        Set<String> hosts = new HashSet<String>();
        for (Candidate c : sorted) {
            if (c.type == Candidate.TYPE_HLS
                    && c.probeState != Candidate.PROBE_UNKNOWN
                    && !candidateExcluded(c)) {
                try {
                    String host = new java.net.URL(c.url).getHost();
                    if (hosts.add(host)) hls.add(c);
                } catch (Exception ignored) { }
            }
        }
        if (hls.size() < 2) {
            showQualityPicker(t, sorted, null, -1);
            return;
        }
        toast("Checking which server is fastest…");
        new Thread(new Runnable() {
            @Override public void run() {
                Candidate fastest = null;
                long bestSpeed = -1;
                for (Candidate c : hls) {
                    long speed = DownloadEngine.measureSpeed(c);
                    if (speed > bestSpeed) {
                        bestSpeed = speed;
                        fastest = c;
                    }
                }
                final Candidate chosen = fastest;
                final long speed = bestSpeed;
                handler.post(new Runnable() {
                    @Override public void run() {
                        showQualityPicker(t, sorted, chosen, speed);
                    }
                });
            }
        }, "glide-speed").start();
    }

    private void showQualityPicker(final Tab t, final List<Candidate> sorted,
                                   final Candidate fastest, final long speed) {
        showQualityPicker(t, sorted, fastest, speed, false, 0);
    }

    private void showQualityPicker(final Tab t,
                                   final List<Candidate> sortedIn,
                                   final Candidate fastest, final long speed,
                                   final boolean explicitTop,
                                   final int waitCount) {
        // Final selection gate: excluded candidates (ad-pattern,
        // proven short/tiny, probe-rejected) can never be chosen,
        // the bound playing stream outranks everything, and the
        // default is the highest verified stream.
        if (t == null) return;
        rebindPlaying(t);
        final List<Candidate> sorted = new ArrayList<Candidate>();
        if (sortedIn != null) for (Candidate c : sortedIn) {
            if (!candidateExcluded(c)) sorted.add(c);
        }
        if (!explicitTop) {
            Collections.sort(sorted, new Comparator<Candidate>() {
                @Override public int compare(Candidate a, Candidate b) {
                    return Candidate.compareForDownload(a, b);
                }
            });
        }
        if (sorted.isEmpty()) {
            DownloadEngine.logCandidate(
                    "REJECT no downloadable candidate (all excluded)");
            toast("No downloadable video stream found — "
                    + "the streams on this page look like ads");
            return;
        }
        final Candidate bound = boundCandidate(t);
        final Candidate top = explicitTop ? sorted.get(0)
                : bound != null ? bound
                : fastest != null && sorted.contains(fastest)
                        && !candidateExcluded(fastest) ? fastest
                : sorted.get(0);
        if (!explicitTop && bound == null && resolvingPlaying(t)) {
            if (waitCount < 2) {
                DownloadEngine.logCandidate("DOWNLOAD waiting for "
                        + "playing stream to resolve (not auto-starting "
                        + "unbound " + top.url + ")");
                toast("Finding the playing video stream…");
                t.web.evaluateJavascript(SNIFF_JS, null);
                handler.postDelayed(new Runnable() {
                    @Override public void run() {
                        showQualityPicker(t, sortedCandidates(t), null, -1,
                                false, waitCount + 1);
                    }
                }, 1200);
                return;
            }
            DownloadEngine.logCandidate("DOWNLOAD playing stream "
                    + "unresolved — manual labeled choice, no auto-start");
            toast("Could not confirm the playing stream — "
                    + "pick it from the list");
            showCandidateList();
            return;
        }
        if (top.probeState == Candidate.PROBE_UNKNOWN) {
            // Probe before download selection completes, so the
            // ACCEPT/REJECT reason is logged before any DOWNLOAD
            // start and a proven short/tiny/ad stream is removed
            // from contention instead of starting then rejecting.
            DownloadEngine.logCandidate("DOWNLOAD held for probe "
                    + top.url + " bound=" + top.boundToPlaying);
            toast("Checking video…");
            new Thread(new Runnable() {
                @Override public void run() {
                    DownloadEngine.probeCandidate(top);
                    handler.post(new Runnable() {
                        @Override public void run() {
                            rebindPlaying(t);
                            if (candidateExcluded(top)) {
                                List<Candidate> rest =
                                        new ArrayList<Candidate>(sorted);
                                rest.remove(top);
                                if (!rest.isEmpty()) {
                                    toast("That stream was an ad/short "
                                            + "clip — trying the next one…");
                                    showQualityPicker(t, rest, null, -1,
                                            explicitTop, waitCount);
                                } else {
                                    toast("That stream was an ad/short "
                                            + "clip — no other stream found");
                                    showCandidateList();
                                }
                                return;
                            }
                            showQualityPicker(t,
                                    explicitTop ? sorted
                                            : sortedCandidates(t),
                                    null, -1, explicitTop, waitCount);
                        }
                    });
                }
            }, "glide-probe-first").start();
            return;
        }
        if (top.type == Candidate.TYPE_HLS) {
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        final HlsPlaylist playlist = DownloadEngine.probe(top);
                        handler.post(new Runnable() {
                            @Override public void run() {
                                if (playlist.isMaster
                                        && playlist.variants.size() > 1) {
                                    List<HlsPlaylist.Variant> variants =
                                            new ArrayList<HlsPlaylist.Variant>(
                                                    playlist.variants);
                                    Collections.sort(variants,
                                            new Comparator<HlsPlaylist.Variant>() {
                                                @Override public int compare(
                                                        HlsPlaylist.Variant a,
                                                        HlsPlaylist.Variant b) {
                                                    return Long.compare(
                                                            b.bandwidth, a.bandwidth);
                                                }
                                            });
                                    String[] labels = new String[variants.size()];
                                    for (int i = 0; i < variants.size(); i++) {
                                        labels[i] = variants.get(i).label()
                                                + (i == 0 ? "  (best)" : "");
                                    }
                                    final List<HlsPlaylist.Variant> vs = variants;
                                    new AlertDialog.Builder(MainActivity.this)
                                            .setTitle(qualityTitle(speed))
                                            .setItems(labels,
                                                    new DialogInterface.OnClickListener() {
                                                        @Override public void onClick(
                                                                DialogInterface d, int w) {
                                                            HlsPlaylist.Variant v =
                                                                    vs.get(w);
                                                            startEngineDownload(t, top,
                                                                    v, playlist.audioFor(v));
                                                        }
                                                    })
                                            .show();
                                } else {
                                    startEngineDownload(t, top, null, null);
                                }
                            }
                        });
                    } catch (final Exception e) {
                        handler.post(new Runnable() {
                            @Override public void run() {
                                DownloadEngine.logCandidate(
                                        "QUALITY probe failed " + top.url
                                        + ": " + e.getMessage());
                                List<Candidate> rest =
                                        new ArrayList<Candidate>(sorted);
                                rest.remove(top);
                                if (!rest.isEmpty()) {
                                    toast("That stream did not answer — "
                                            + "trying the next one…");
                                    showQualityPicker(t, rest, null, -1);
                                } else {
                                    toast("Could not read that stream. "
                                            + "Play the video and try again.");
                                }
                            }
                        });
                    }
                }
            }, "glide-probe").start();
            return;
        }
        if (top.type == Candidate.TYPE_DASH) {
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        final DashPlaylist dash = DownloadEngine.probeDash(top);
                        handler.post(new Runnable() {
                            @Override public void run() {
                                final List<DashPlaylist.Representation> videos =
                                        dash.videoRepresentations();
                                if (videos.isEmpty()) {
                                    toast("No downloadable video in this stream");
                                    return;
                                }
                                String[] labels = new String[videos.size()];
                                for (int i = 0; i < videos.size(); i++) {
                                    labels[i] = videos.get(i).label()
                                            + (i == 0 ? "  (best)" : "");
                                }
                                new AlertDialog.Builder(MainActivity.this)
                                        .setTitle(qualityTitle(speed))
                                        .setItems(labels,
                                                new DialogInterface.OnClickListener() {
                                                    @Override public void onClick(
                                                            DialogInterface d, int w) {
                                                        startEngineDownload(t,
                                                                top, null, null,
                                                                videos.get(w).id);
                                                    }
                                                })
                                        .show();
                            }
                        });
                    } catch (final Exception e) {
                        handler.post(new Runnable() {
                            @Override public void run() {
                                DownloadEngine.logCandidate(
                                        "QUALITY dash probe failed " + top.url
                                        + ": " + e.getMessage());
                                List<Candidate> rest =
                                        new ArrayList<Candidate>(sorted);
                                rest.remove(top);
                                if (!rest.isEmpty()) {
                                    showQualityPicker(t, rest, null, -1);
                                } else {
                                    toast("Could not read that stream");
                                }
                            }
                        });
                    }
                }
            }, "glide-dash").start();
            return;
        }
        // Direct files: offer each as a quality choice by measured
        // height. When the playing stream is bound, it is the only
        // choice — an unbound file is never offered as its quality.
        final List<Candidate> directs = new ArrayList<Candidate>();
        for (Candidate c : sorted) {
            if (c.type != Candidate.TYPE_DIRECT) continue;
            if (bound != null && !explicitTop && c != bound) continue;
            directs.add(c);
        }
        if (directs.size() <= 1) {
            startEngineDownload(t, top, null, null);
            return;
        }
        toast("Reading qualities…");
        new Thread(new Runnable() {
            @Override public void run() {
                final List<String> labels = new ArrayList<String>();
                final List<Candidate> usable = new ArrayList<Candidate>();
                Set<Integer> seenHeights = new HashSet<Integer>();
                for (Candidate c : directs) {
                    // Every direct choice passes its duration/size
                    // probe before it can be picked or started.
                    if (c.needsProbeBeforeDownload()) {
                        DownloadEngine.probeCandidate(c);
                    }
                    if (candidateExcluded(c)) continue;
                    int height = c.height > 0 ? c.height : probeHeight(c);
                    if (height > 0 && !seenHeights.add(height)
                            && !c.boundToPlaying) continue;
                    usable.add(c);
                    labels.add((c.boundToPlaying ? "✓ Playing now  " : "")
                            + (height > 0 ? height + "p"
                                    : "Video " + usable.size())
                            + (c.durationMs > 0
                                    ? "  •  " + formatDuration(c.durationMs)
                                    : "")
                            + (c.probeState == Candidate.PROBE_VERIFIED
                                    ? "" : "  (unverified)"));
                }
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (usable.isEmpty()) {
                            DownloadEngine.logCandidate("REJECT all "
                                    + "direct choices excluded after probe");
                            toast("No downloadable video stream found — "
                                    + "the streams on this page look like ads");
                            showCandidateList();
                            return;
                        }
                        if (usable.size() == 1) {
                            startEngineDownload(t, usable.get(0), null, null);
                            return;
                        }
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle(qualityTitle(speed))
                                .setItems(labels.toArray(new String[0]),
                                        new DialogInterface.OnClickListener() {
                                            @Override public void onClick(
                                                    DialogInterface d, int w) {
                                                startEngineDownload(t,
                                                        usable.get(w), null, null);
                                            }
                                        })
                                .show();
                    }
                });
            }
        }, "glide-direct-q").start();
    }

    private String qualityTitle(long speed) {
        if (speed > 0) {
            return "Choose quality — fastest server "
                    + String.format("%.1f MB/s", speed / 1048576.0);
        }
        return "Choose quality";
    }

    private int probeHeight(Candidate c) {
        android.media.MediaMetadataRetriever retriever =
                new android.media.MediaMetadataRetriever();
        try {
            retriever.setDataSource(c.url, DownloadEngine.headersFor(c));
            String w = retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            String h = retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            if (w == null || h == null) return 0;
            return Math.min(Integer.parseInt(w), Integer.parseInt(h));
        } catch (Exception e) {
            return 0;
        } finally {
            try { retriever.release(); } catch (Exception ignored) { }
        }
    }

    private void showYouTubeQualities(final YouTubeExtractor.Result result) {
        final List<YouTubeExtractor.Format> videos = result.videoFormats();
        if (videos.isEmpty()) {
            toast("No downloadable qualities found");
            return;
        }
        // One entry per height, best first.
        final List<YouTubeExtractor.Format> choices =
                new ArrayList<YouTubeExtractor.Format>();
        Set<Integer> seen = new HashSet<Integer>();
        for (YouTubeExtractor.Format f : videos) {
            if (seen.add(f.height)) choices.add(f);
        }
        String[] labels = new String[choices.size() + 1];
        for (int i = 0; i < choices.size(); i++) {
            labels[i] = choices.get(i).label() + (i == 0 ? "  (best)" : "");
        }
        labels[choices.size()] = "Audio only (M4A)";
        final String title = result.title != null ? result.title : tab().title;
        new AlertDialog.Builder(this)
                .setTitle("Choose quality")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        YouTubeExtractor.Format audio = result.bestAudio();
                        if (which == choices.size()) {
                            if (audio == null) {
                                toast("No audio track found");
                                return;
                            }
                            DownloadEngine.startYouTube(MainActivity.this, audio,
                                    audio, title, result.videoId, downloadListener());
                        } else {
                            YouTubeExtractor.Format video = choices.get(which);
                            DownloadEngine.startYouTube(MainActivity.this, video,
                                    video.hasAudio ? video : audio, title,
                                    result.videoId, downloadListener());
                        }
                        showDownloadBar();
                    }
                })
                .show();
    }

    private void startEngineDownload(Tab t, Candidate candidate,
                                     HlsPlaylist.Variant variant,
                                     HlsPlaylist.AudioRendition audio) {
        startEngineDownload(t, candidate, variant, audio, null);
    }

    /**
     * The only place a stream download starts, and only for the
     * final chosen candidate after its ACCEPT/REJECT probe log.
     * Excluded candidates (ad-pattern, proven short/tiny,
     * probe-rejected) are blocked here even if a stale list or
     * dialog still references them; a direct file that has not
     * probed yet is held until its probe finishes.
     */
    private void startEngineDownload(final Tab t,
                                     final Candidate candidate,
                                     final HlsPlaylist.Variant variant,
                                     final HlsPlaylist.AudioRendition audio,
                                     final String dashRepresentationId) {
        if (t == null || candidate == null || candidate.url == null) {
            DownloadEngine.logCandidate(
                    "REJECT download blocked: empty candidate");
            toast("No downloadable video stream found");
            return;
        }
        if (candidateExcluded(candidate)) {
            DownloadEngine.logCandidate("REJECT download blocked "
                    + candidate.url + " bound=" + candidate.boundToPlaying
                    + " probe=" + candidate.probeLabel());
            toast("That stream is an ad/short clip — not downloading it");
            showCandidateList();
            return;
        }
        if (candidate.needsProbeBeforeDownload()) {
            DownloadEngine.logCandidate("DOWNLOAD held for probe "
                    + candidate.url);
            toast("Checking video…");
            new Thread(new Runnable() {
                @Override public void run() {
                    DownloadEngine.probeCandidate(candidate);
                    handler.post(new Runnable() {
                        @Override public void run() {
                            startEngineDownload(t, candidate, variant,
                                    audio, dashRepresentationId);
                        }
                    });
                }
            }, "glide-probe-first").start();
            return;
        }
        String title = t.playingTitle != null
                && t.playingTitle.length() > 0 ? t.playingTitle
                : t.title == null || t.title.length() == 0
                ? "GlideBrowser video" : t.title;
        DownloadEngine.logCandidate("DOWNLOAD start " + candidate.url
                + " bound=" + candidate.boundToPlaying
                + " probe=" + candidate.probeLabel()
                + " title=" + title);
        if (candidate.type == Candidate.TYPE_HLS) {
            DownloadEngine.startHls(this, candidate, variant, audio, title,
                    downloadListener());
        } else if (candidate.type == Candidate.TYPE_DASH) {
            DownloadEngine.startDash(this, candidate,
                    dashRepresentationId, title, downloadListener());
        } else {
            DownloadEngine.startDirect(this, candidate, title, downloadListener());
        }
        showDownloadBar();
    }

    private DownloadEngine.Listener downloadListener() {
        return new DownloadEngine.Listener() {
            @Override public void onProgress(final int percent, final String text) {
                handler.post(new Runnable() {
                    @Override public void run() {
                        downloadBar.setVisibility(View.VISIBLE);
                        downloadText.setText(text);
                        if (percent >= 0) {
                            downloadProgress.setIndeterminate(false);
                            downloadProgress.setProgress(percent);
                        } else {
                            downloadProgress.setIndeterminate(true);
                        }
                        pauseButton.setText(DownloadEngine.isPaused()
                                ? "Resume" : "Pause");
                        notifyDownload(text, percent, false);
                    }
                });
            }

            @Override public void onDone(final boolean success, final String text) {
                handler.post(new Runnable() {
                    @Override public void run() {
                        downloadText.setText(text);
                        downloadProgress.setIndeterminate(false);
                        downloadProgress.setProgress(success ? 100 : 0);
                        pauseButton.setText("Pause");
                        if (success) {
                            store.addDownload(
                                    text.replace("Done ✓ Saved to ", ""), text);
                        }
                        notifyDownload(text, 100, true);
                        handler.postDelayed(new Runnable() {
                            @Override public void run() {
                                if (!DownloadEngine.isRunning()) {
                                    downloadBar.setVisibility(View.GONE);
                                }
                            }
                        }, 6000);
                    }
                });
            }
        };
    }

    private void showDownloadBar() {
        downloadBar.setVisibility(View.VISIBLE);
        downloadText.setText("Starting download…");
        downloadProgress.setIndeterminate(true);
        updateDownloadBar();
    }

    private void updateDownloadBar() {
        pauseButton.setText(DownloadEngine.isPaused() ? "Resume" : "Pause");
        if (DownloadEngine.isPaused()) {
            downloadText.setText("Paused — tap Resume to continue");
        }
    }

    /**
     * Persist any uncaught crash (with stack trace) to a diagnostics
     * file, so the next launch can show/copy exactly what died
     * instead of "keeps stopping" with no evidence.
     */
    private static boolean crashGuardInstalled;
    private void installCrashGuard() {
        if (crashGuardInstalled) return;
        crashGuardInstalled = true;
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        final java.io.File crashFile =
                new java.io.File(getFilesDir(), "crash-diagnostics.txt");
        Thread.setDefaultUncaughtExceptionHandler(
                new Thread.UncaughtExceptionHandler() {
                    @Override public void uncaughtException(
                            Thread thread, Throwable e) {
                        try {
                            java.io.StringWriter sw =
                                    new java.io.StringWriter();
                            e.printStackTrace(
                                    new java.io.PrintWriter(sw));
                            java.io.FileWriter fw =
                                    new java.io.FileWriter(crashFile, true);
                            fw.write("CRASH " + new java.util.Date()
                                    + " thread=" + thread.getName()
                                    + "\n" + sw + "\n--- diagnostics ---\n"
                                    + DownloadEngine.diagnostics()
                                    + "\n====\n");
                            fw.close();
                        } catch (Throwable ignored) { }
                        if (previous != null) {
                            previous.uncaughtException(thread, e);
                        }
                    }
                });
        // Surface a previous crash once, copyable via diagnostics.
        try {
            if (crashFile.exists() && crashFile.length() > 0) {
                byte[] buf = new byte[(int) Math.min(
                        crashFile.length(), 60000)];
                java.io.FileInputStream in =
                        new java.io.FileInputStream(crashFile);
                int n = in.read(buf);
                in.close();
                if (n > 0) {
                    DownloadEngine.logCandidate("PREVIOUS CRASH:\n"
                            + new String(buf, 0, n, "UTF-8"));
                }
                toast("GlideBrowser crashed last time — "
                        + "details in Copy video diagnostics");
            }
        } catch (Throwable ignored) { }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel(
                    "downloads", "Downloads",
                    NotificationManager.IMPORTANCE_LOW));
            nm.createNotificationChannel(new NotificationChannel(
                    "vpn", "VPN", NotificationManager.IMPORTANCE_LOW));
        }
    }

    private PendingIntent actionIntent(String action, int code) {
        Intent intent = new Intent(this, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("glide_action", action);
        return PendingIntent.getActivity(this, code, intent,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    private void notifyDownload(String text, int percent, boolean done) {
        NotificationManager nm = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
        android.app.Notification.Builder builder =
                Build.VERSION.SDK_INT >= 26
                        ? new android.app.Notification.Builder(this, "downloads")
                        : new android.app.Notification.Builder(this);
        builder.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("GlideBrowser download")
                .setContentText(text)
                .setOngoing(!done)
                .setContentIntent(actionIntent("", 1));
        if (!done) {
            if (percent >= 0) builder.setProgress(100, percent, false);
            builder.addAction(android.R.drawable.ic_media_pause,
                    DownloadEngine.isPaused() ? "Resume" : "Pause",
                    actionIntent(DownloadEngine.isPaused() ? "resume" : "pause", 2));
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel,
                    "Cancel", actionIntent("cancel", 3));
        }
        nm.notify(42, builder.build());
    }

    // ------------------------------------------------------------ back

    private void goBack() {
        if (fullscreenView != null) {
            exitFullscreen();
            return;
        }
        if (overlayPanel.getVisibility() == View.VISIBLE) {
            hidePanel();
            return;
        }
        Tab t = tab();
        if (t != null && !HOME.equals(t.url) && t.web.canGoBack()) {
            t.web.goBack();
            return;
        }
        if (t != null && !HOME.equals(t.url)) {
            loadInTab(t, HOME);
            return;
        }
        if (tabs.size() > 1) {
            closeTab(currentTab);
            return;
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        goBack();
    }
}
