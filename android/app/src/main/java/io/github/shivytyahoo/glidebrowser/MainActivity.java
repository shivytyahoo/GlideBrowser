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
import io.github.shivytyahoo.glidebrowser.core.YouTubeExtractor;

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
        int blocked;
        final Map<String, Candidate> candidates =
                new LinkedHashMap<String, Candidate>();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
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
        b.setPadding(dp(10), dp(10), dp(10), dp(10));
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
        omniBox.setBackground(rounded(COLOR_SURFACE, 24));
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
        downloadBar.setPadding(dp(14), dp(8), dp(14), dp(10));
        downloadText = text("", 14, COLOR_TEXT, false);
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
        tabsButton = iconButton("▦ 1");
        tabsButton.setTextSize(16);
        tabsButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showTabSwitcher(); }
        });
        TextView menuBtn = iconButton("⋮");
        menuBtn.setTextSize(24);
        menuBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMenu(); }
        });
        View[] bottomItems = {backButton, forwardButton, homeBtn, tabsButton, menuBtn};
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
        home.setBackgroundColor(COLOR_BG);
        TextView logo = text("Glide", 44, COLOR_TEXT, true);
        logo.setGravity(Gravity.CENTER);
        home.addView(logo);
        TextView sub = text("Fast, light, ad-blocked. Video download built in.",
                14, COLOR_MUTED, false);
        sub.setGravity(Gravity.CENTER);
        home.addView(sub, matchWrap(2));

        final EditText search = new EditText(this);
        search.setHint("Search the web");
        search.setHintTextColor(COLOR_MUTED);
        search.setTextColor(COLOR_TEXT);
        search.setTextSize(16);
        search.setSingleLine(true);
        search.setBackground(rounded(COLOR_SURFACE, 26));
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
        home.addView(text("Speed dial", 15, COLOR_MUTED, true), matchWrap(28));
        for (int row = 0; row < dials.length; row += 4) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = row; col < Math.min(row + 4, dials.length); col++) {
                final String[] dial = dials[col];
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER);
                TextView circle = text(dial[0].substring(0, 1), 22,
                        COLOR_ACCENT_TEXT, true);
                circle.setGravity(Gravity.CENTER);
                circle.setBackground(rounded(COLOR_ACCENT, 28));
                cell.addView(circle, new LinearLayout.LayoutParams(dp(56), dp(56)));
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

        home.addView(text("Bookmarks", 15, COLOR_MUTED, true), matchWrap(24));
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
            row.addView(text("No bookmarks yet. Use ⋮ → Add bookmark.",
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
        tabsButton.setText("▦ " + tabs.size());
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
        int count = t.candidates.size();
        if (youtube || count > 0) {
            videoChip.setText(youtube ? "⬇ Video"
                    : "⬇ Video (" + count + ")");
            videoChip.setVisibility(View.VISIBLE);
        } else {
            videoChip.setVisibility(View.GONE);
        }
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
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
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

    private void applyUserAgent(Tab t, WebView web) {
        if (t.desktop) {
            web.getSettings().setUserAgentString(DESKTOP_UA);
        } else {
            web.getSettings().setUserAgentString(null);
        }
    }

    public final class Bridge {
        private final Tab tab;
        Bridge(Tab tab) { this.tab = tab; }

        @JavascriptInterface
        public void addStream(final String url) {
            handler.post(new Runnable() {
                @Override public void run() { addCandidate(tab, url); }
            });
        }
    }

    private static final String SNIFF_JS =
            "(function(){try{"
            + "if(window.__glideSniff)return;window.__glideSniff=1;"
            + "function send(u){try{if(u&&typeof u==='string'"
            + "&&(u.indexOf('http')===0))GlideBridge.addStream(u);}catch(e){}}"
            + "function scan(){try{"
            + "document.querySelectorAll('video,source').forEach(function(el){"
            + "send(el.src||el.currentSrc);});"
            + "performance.getEntriesByType('resource').forEach(function(r){"
            + "send(r.name);});"
            + "if(window.jwplayer){try{var p=jwplayer().getPlaylist();"
            + "if(p&&p[0]&&p[0].sources)p[0].sources.forEach(function(s){send(s.file);});"
            + "}catch(e){}}"
            + "}catch(e){}}"
            + "var of=window.fetch;if(of){window.fetch=function(){"
            + "var a=arguments;try{send(typeof a[0]==='string'?a[0]:(a[0]&&a[0].url));}catch(e){}"
            + "return of.apply(this,a).then(function(r){try{var c=r.clone();"
            + "c.text().then(function(tx){scanText(tx);}).catch(function(){});}catch(e){}"
            + "return r;});};}"
            + "var xo=XMLHttpRequest.prototype.open;"
            + "XMLHttpRequest.prototype.open=function(m,u){send(u);"
            + "this.addEventListener('load',function(){try{scanText(this.responseText);}catch(e){}});"
            + "return xo.apply(this,arguments);};"
            + "function scanText(tx){if(!tx||tx.length>3000000)return;"
            + "var re=/https?:\\\\/\\\\/[^\\s\"'<>\\\\]+/g;var m;"
            + "while((m=re.exec(tx))!==null){var u=m[0];"
            + "if(/m3u8|\\.mpd|\\.mp4|\\.webm|playlist\\.txt|index\\.txt/.test(u))send(u);}}"
            + "scan();setInterval(scan,3000);"
            + "document.addEventListener('play',scan,true);"
            + "}catch(e){}})();";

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
        String url = cleanCandidateUrl(rawUrl);
        if (url == null || !url.startsWith("http")) return;
        int type = Candidate.typeFor(url);
        if (type == 0) return;
        if (DownloadEngine.isSampleOrAd(url) || AdBlock.isAd(url)) return;
        if (url.contains("/0/0/")) return;
        if (t.candidates.containsKey(url)) return;
        String cookie = null;
        try { cookie = CookieManager.getInstance().getCookie(url); }
        catch (Exception ignored) { }
        t.candidates.put(url, new Candidate(url, type, t.url,
                t.web.getSettings().getUserAgentString(), cookie));
        if (t == tab()) updateVideoChip();
    }

    private final class GlideClient extends WebViewClient {
        private final Tab tab;
        GlideClient(Tab tab) { this.tab = tab; }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view,
                                                WebResourceRequest request) {
            String url = request.getUrl().toString();
            if (url.startsWith("http://") || url.startsWith("https://")
                    || url.startsWith("about:") || url.startsWith("data:")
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
            if (store.adBlock() && AdBlock.isAd(url)
                    && !url.equals(tab.url)) {
                tab.blocked++;
                return new WebResourceResponse("text/plain", "utf-8",
                        new ByteArrayInputStream(new byte[0]));
            }
            final String sniffUrl = url;
            handler.post(new Runnable() {
                @Override public void run() { addCandidate(tab, sniffUrl); }
            });
            return null;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            if (!HOME.equals(url)) {
                if (!url.equals(tab.url)) {
                    tab.candidates.clear();
                    tab.blocked = 0;
                }
                tab.url = url;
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
            view.evaluateJavascript(SNIFF_JS, null);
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
            WebView.WebViewTransport t =
                    (WebView.WebViewTransport) resultMsg.obj;
            t.setWebView(newTab.web);
            resultMsg.sendToTarget();
            return true;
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

    private void showMenu() {
        final Tab t = tab();
        boolean bookmarked = t != null && store.isBookmarked(t.url);
        final String[] items = {
                "New tab",
                "New incognito tab",
                bookmarked ? "★ Remove bookmark" : "☆ Add bookmark",
                "Bookmarks",
                "History",
                "Downloads",
                "Find in page",
                (t != null && t.desktop ? "✓ " : "") + "Desktop site",
                "Share",
                "IP Chakra VPN",
                "Settings",
                "About"};
        new AlertDialog.Builder(this)
                .setTitle("GlideBrowser")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        switch (which) {
                            case 0: openTab(HOME, false); break;
                            case 1: openTab(HOME, true); break;
                            case 2:
                                if (t != null && !HOME.equals(t.url)) {
                                    boolean added = store.toggleBookmark(t.title, t.url);
                                    toast(added ? "Bookmark added" : "Bookmark removed");
                                    refreshHomeBookmarks();
                                } else {
                                    toast("Open a page first");
                                }
                                break;
                            case 3: showListPanel("Bookmarks", store.bookmarks(), 1); break;
                            case 4: showListPanel("History", store.history(), 2); break;
                            case 5: showListPanel("Downloads", store.downloads(), 3); break;
                            case 6:
                                findBar.setVisibility(View.VISIBLE);
                                if (findBar.getChildCount() > 0) {
                                    findBar.getChildAt(0).requestFocus();
                                }
                                break;
                            case 7:
                                if (t != null) {
                                    t.desktop = !t.desktop;
                                    applyUserAgent(t, t.web);
                                    if (!HOME.equals(t.url)) t.web.reload();
                                    toast(t.desktop ? "Desktop site on"
                                            : "Desktop site off");
                                }
                                break;
                            case 8:
                                if (t != null && !HOME.equals(t.url)) {
                                    Intent share = new Intent(Intent.ACTION_SEND);
                                    share.setType("text/plain");
                                    share.putExtra(Intent.EXTRA_TEXT, t.url);
                                    share.putExtra(Intent.EXTRA_SUBJECT, t.title);
                                    startActivity(Intent.createChooser(share, "Share"));
                                } else {
                                    toast("Open a page first");
                                }
                                break;
                            case 9: showVpnPanel(); break;
                            case 10: showSettings(); break;
                            default: showAbout(); break;
                        }
                    }
                })
                .show();
    }

    private void showAbout() {
        Tab t = tab();
        new AlertDialog.Builder(this)
                .setTitle("GlideBrowser 1.0.0")
                .setMessage("A lightweight hand-written browser with built-in "
                        + "ad blocking, IP Chakra VPN and one-tap video download "
                        + "from any site.\n\n"
                        + "Ads blocked in this tab: " + (t == null ? 0 : t.blocked)
                        + "\nDownloads save to Downloads/GlideBrowser.")
                .setPositiveButton("OK", null)
                .show();
    }

    private LinearLayout panelHeader(String title) {
        overlayPanel.removeAllViews();
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(10), dp(16), dp(10));
        TextView close = iconButton("✕");
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { hidePanel(); }
        });
        header.addView(close);
        header.addView(text(title, 20, COLOR_TEXT, true));
        overlayPanel.addView(header);
        overlayPanel.setVisibility(View.VISIBLE);
        return overlayPanel;
    }

    private void hidePanel() {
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
            content.addView(text(kind == 1 ? "No bookmarks yet."
                    : kind == 2 ? "No history yet."
                    : "No downloads yet. Tap ⬇ Video on a page with video.",
                    14, COLOR_MUTED, false), matchWrap(10));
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
        for (int i = 0; i < tabs.size(); i++) {
            final int index = i;
            final Tab t = tabs.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(rounded(index == currentTab
                    ? COLOR_SURFACE2 : COLOR_SURFACE, 14));
            row.setPadding(dp(14), dp(10), dp(8), dp(10));
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.addView(text((t.incognito ? "🕶 " : "")
                    + shorten(t.title, 44), 15, COLOR_TEXT, index == currentTab));
            labels.addView(text(shorten(HOME.equals(t.url) ? "Home" : t.url, 54),
                    12, COLOR_MUTED, false), matchWrap(2));
            row.addView(labels, new LinearLayout.LayoutParams(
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
            row.addView(close);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    hidePanel();
                    showTab(index);
                }
            });
            content.addView(row, matchWrap(8));
        }
        Button newTab = button("＋ New tab", true);
        newTab.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                hidePanel();
                openTab(HOME, false);
            }
        });
        content.addView(newTab, matchWrap(16));
        Button newIncognito = button("🕶 New incognito tab", false);
        newIncognito.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                hidePanel();
                openTab(HOME, true);
            }
        });
        content.addView(newIncognito, matchWrap(8));
    }

    private void showSettings() {
        panelHeader("Settings");
        final LinearLayout content = new LinearLayout(this);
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
                                                showSettings();
                                            }
                                        })
                                .show();
                    }
                }), matchWrap(6));
        content.addView(settingRow("Ad blocking",
                store.adBlock() ? "On" : "Off",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        store.setAdBlock(!store.adBlock());
                        showSettings();
                    }
                }), matchWrap(8));
        content.addView(settingRow("Desktop site by default",
                store.desktopDefault() ? "On" : "Off",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        store.setDesktopDefault(!store.desktopDefault());
                        showSettings();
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
                                                for (Tab t : tabs) {
                                                    t.web.getSettings()
                                                            .setTextZoom(sizes[w]);
                                                }
                                                showSettings();
                                            }
                                        })
                                .show();
                    }
                }), matchWrap(8));
        content.addView(settingRow("IP Chakra VPN", VpnController.statusText(this),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showVpnPanel(); }
                }), matchWrap(8));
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
                                                for (Tab t : tabs) {
                                                    t.web.clearCache(true);
                                                    t.web.clearHistory();
                                                }
                                                toast("Browsing data cleared");
                                            }
                                        })
                                .setNegativeButton("Cancel", null)
                                .show();
                    }
                }), matchWrap(8));
        TextView note = text("Video downloads save to Downloads/GlideBrowser. "
                + "Tap the orange ⬇ Video button on any page with a video.",
                13, COLOR_MUTED, false);
        content.addView(note, matchWrap(18));
    }

    private View settingRow(String title, String value,
                            View.OnClickListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackground(rounded(COLOR_SURFACE, 14));
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        row.addView(text(title, 15, COLOR_TEXT, false));
        row.addView(text(value, 13, COLOR_TEAL, false), matchWrap(2));
        row.setOnClickListener(listener);
        return row;
    }

    // ------------------------------------------------------------ VPN panel

    private void showVpnPanel() {
        panelHeader("IP Chakra VPN");
        LinearLayout content = new LinearLayout(this);
        panelScroll(content);
        final TextView status = text(VpnController.statusText(this), 16,
                COLOR_TEXT, true);
        status.setGravity(Gravity.CENTER);
        content.addView(status, matchWrap(14));
        final TextView detail = text(VpnController.detailText(this), 13,
                COLOR_MUTED, false);
        detail.setGravity(Gravity.CENTER);
        content.addView(detail, matchWrap(6));
        final Button toggle = button(VpnController.isConnected()
                ? "Disconnect" : "Connect", true);
        toggle.setTextSize(18);
        toggle.setPadding(dp(10), dp(16), dp(10), dp(16));
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (VpnController.isConnected() || VpnController.isConnecting()) {
                    VpnController.disconnect(MainActivity.this);
                    handler.postDelayed(new Runnable() {
                        @Override public void run() { showVpnPanel(); }
                    }, 600);
                } else {
                    toggle.setText("Connecting…");
                    VpnController.connect(MainActivity.this,
                            new VpnController.Callback() {
                                @Override public void onResult(final boolean ok,
                                                               final String message) {
                                    handler.post(new Runnable() {
                                        @Override public void run() {
                                            toast(message);
                                            showVpnPanel();
                                        }
                                    });
                                }
                            });
                }
            }
        });
        content.addView(toggle, matchWrap(22));
        content.addView(text("Mode: WARP (WireGuard) — system-wide, "
                + "all apps go through the VPN. DNS uses an ad-blocking "
                + "resolver while connected.", 13, COLOR_MUTED, false),
                matchWrap(18));
        Button alwaysOn = button("Always-on VPN / kill switch settings", false);
        alwaysOn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    startActivity(new Intent(
                            "android.net.vpn.SETTINGS"));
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
        content.addView(alwaysOn, matchWrap(14));
        content.addView(text("For a kill switch, enable Always-on VPN and "
                + "\"Block connections without VPN\" for GlideBrowser in "
                + "Android VPN settings.", 13, COLOR_MUTED, false), matchWrap(10));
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
            toast("No video found yet. Play the video once, then tap again.");
            return;
        }
        pickFastestThenQuality(t, sorted);
    }

    private List<Candidate> sortedCandidates(Tab t) {
        List<Candidate> sorted = new ArrayList<Candidate>(t.candidates.values());
        Collections.sort(sorted, new Comparator<Candidate>() {
            @Override public int compare(Candidate a, Candidate b) {
                return b.score() - a.score();
            }
        });
        return sorted;
    }

    private void pickFastestThenQuality(final Tab t, final List<Candidate> sorted) {
        final List<Candidate> hls = new ArrayList<Candidate>();
        Set<String> hosts = new HashSet<String>();
        for (Candidate c : sorted) {
            if (c.type == Candidate.TYPE_HLS) {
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
        final Candidate top = fastest != null ? fastest : sorted.get(0);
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
                    } catch (Exception e) {
                        handler.post(new Runnable() {
                            @Override public void run() {
                                toast("Could not read that stream. "
                                        + "Play the video and try again.");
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
                                                        DownloadEngine.startDash(
                                                                MainActivity.this, top,
                                                                videos.get(w).id,
                                                                t.title,
                                                                downloadListener());
                                                        showDownloadBar();
                                                    }
                                                })
                                        .show();
                            }
                        });
                    } catch (Exception e) {
                        handler.post(new Runnable() {
                            @Override public void run() {
                                toast("Could not read that stream");
                            }
                        });
                    }
                }
            }, "glide-dash").start();
            return;
        }
        // Direct files: offer each as a quality choice by measured height.
        final List<Candidate> directs = new ArrayList<Candidate>();
        for (Candidate c : sorted) {
            if (c.type == Candidate.TYPE_DIRECT) directs.add(c);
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
                    int height = probeHeight(c);
                    if (height > 0 && !seenHeights.add(height)) continue;
                    usable.add(c);
                    labels.add(height > 0 ? height + "p"
                            : "Video " + (usable.size()));
                }
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (usable.isEmpty()) {
                            startEngineDownload(t, top, null, null);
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
        String title = t.title == null || t.title.length() == 0
                ? "GlideBrowser video" : t.title;
        if (candidate.type == Candidate.TYPE_HLS) {
            DownloadEngine.startHls(this, candidate, variant, audio, title,
                    downloadListener());
        } else if (candidate.type == Candidate.TYPE_DASH) {
            DownloadEngine.startDash(this, candidate, null, title,
                    downloadListener());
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
