package io.github.shivytyahoo.glidebrowser;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** Bookmarks, history, downloads and settings in SharedPreferences. */
public final class Store {
    public static final class Entry {
        public final String title;
        public final String url;
        public final long time;
        public Entry(String title, String url, long time) {
            this.title = title; this.url = url; this.time = time;
        }
    }

    private final SharedPreferences prefs;

    public Store(Context context) {
        prefs = context.getSharedPreferences("glidebrowser", Context.MODE_PRIVATE);
    }

    private List<Entry> read(String key) {
        List<Entry> out = new ArrayList<Entry>();
        String raw = prefs.getString(key, "");
        if (raw == null || raw.length() == 0) return out;
        for (String line : raw.split("\n")) {
            String[] p = line.split("\t", 3);
            if (p.length == 3) {
                long t = 0;
                try { t = Long.parseLong(p[0]); } catch (Exception ignored) { }
                out.add(new Entry(p[1], p[2], t));
            }
        }
        return out;
    }

    private void write(String key, List<Entry> list) {
        StringBuilder sb = new StringBuilder();
        for (Entry e : list) {
            sb.append(e.time).append('\t')
              .append(clean(e.title)).append('\t')
              .append(clean(e.url)).append('\n');
        }
        prefs.edit().putString(key, sb.toString()).apply();
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ');
    }

    public List<Entry> bookmarks() { return read("bookmarks"); }
    public List<Entry> history() { return read("history"); }
    public List<Entry> downloads() { return read("downloads"); }

    public boolean isBookmarked(String url) {
        for (Entry e : bookmarks()) if (e.url.equals(url)) return true;
        return false;
    }

    public boolean toggleBookmark(String title, String url) {
        List<Entry> list = bookmarks();
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).url.equals(url)) {
                list.remove(i); write("bookmarks", list); return false;
            }
        }
        list.add(0, new Entry(title, url, System.currentTimeMillis()));
        write("bookmarks", list);
        return true;
    }

    public void removeBookmark(String url) {
        List<Entry> list = bookmarks();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(url)) list.remove(i);
        }
        write("bookmarks", list);
    }

    public void addHistory(String title, String url) {
        if (url == null || url.startsWith("about:") || url.startsWith("data:")) return;
        List<Entry> list = history();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(url)) list.remove(i);
        }
        list.add(0, new Entry(title == null || title.length() == 0 ? url : title,
                url, System.currentTimeMillis()));
        while (list.size() > 500) list.remove(list.size() - 1);
        write("history", list);
    }

    public void removeHistory(String url) {
        List<Entry> list = history();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(url)) list.remove(i);
        }
        write("history", list);
    }

    public void clearHistory() { prefs.edit().remove("history").apply(); }

    public void addDownload(String name, String detail) {
        List<Entry> list = downloads();
        list.add(0, new Entry(name, detail, System.currentTimeMillis()));
        while (list.size() > 200) list.remove(list.size() - 1);
        write("downloads", list);
    }

    public void removeDownload(String detail) {
        List<Entry> list = downloads();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).url.equals(detail)) list.remove(i);
        }
        write("downloads", list);
    }

    public void clearDownloads() { prefs.edit().remove("downloads").apply(); }

    public boolean adBlock() { return prefs.getBoolean("adblock", true); }
    public void setAdBlock(boolean v) { prefs.edit().putBoolean("adblock", v).apply(); }
    public boolean desktopDefault() { return prefs.getBoolean("desktop", false); }
    public void setDesktopDefault(boolean v) { prefs.edit().putBoolean("desktop", v).apply(); }
    public int searchEngine() { return prefs.getInt("engine", 0); }
    public void setSearchEngine(int v) { prefs.edit().putInt("engine", v).apply(); }
    public int textZoom() { return prefs.getInt("zoom", 100); }
    public void setTextZoom(int v) { prefs.edit().putInt("zoom", v).apply(); }

    public void saveTabs(List<String> urls, int current) {
        StringBuilder sb = new StringBuilder();
        for (String u : urls) sb.append(clean(u)).append('\n');
        prefs.edit().putString("tabs", sb.toString()).putInt("tab_index", current).apply();
    }

    public List<String> savedTabs() {
        List<String> out = new ArrayList<String>();
        String raw = prefs.getString("tabs", "");
        if (raw != null) {
            for (String line : raw.split("\n")) {
                if (line.trim().length() > 0) out.add(line.trim());
            }
        }
        return out;
    }

    public int savedTabIndex() { return prefs.getInt("tab_index", 0); }
}
