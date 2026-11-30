package com.wenku8.reader.util;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 轻量配置存储：站点、登录 Cookie、保存目录、下载选项。
 */
public class Prefs {

    private static final String FILE = "wenku8_prefs";

    public static final String KEY_SITE = "site";
    public static final String KEY_COOKIE = "cookie";
    public static final String KEY_USER = "user";
    public static final String KEY_DIR_URI = "dir_uri";
    public static final String KEY_DIR_NAME = "dir_name";
    public static final String KEY_MERGE = "merge";
    public static final String KEY_INTERVAL = "interval";
    public static final String KEY_INCLUDE_TITLE = "include_title";
    public static final String KEY_HISTORY = "search_history";
    public static final String KEY_SEARCH_MODE = "search_mode";
    public static final String KEY_FORMAT = "save_format";

    private final SharedPreferences sp;

    public Prefs(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public String getSite() {
        return sp.getString(KEY_SITE, "https://www.wenku8.com");
    }

    public void setSite(String site) {
        sp.edit().putString(KEY_SITE, site).apply();
    }

    public String getCookie() {
        return sp.getString(KEY_COOKIE, "");
    }

    public void setCookie(String cookie) {
        sp.edit().putString(KEY_COOKIE, cookie == null ? "" : cookie).apply();
    }

    public String getUser() {
        return sp.getString(KEY_USER, "");
    }

    public void setUser(String user) {
        sp.edit().putString(KEY_USER, user == null ? "" : user).apply();
    }

    public int getSearchMode() {
        return sp.getInt(KEY_SEARCH_MODE, 0);
    }

    public void setSearchMode(int mode) {
        sp.edit().putInt(KEY_SEARCH_MODE, mode).apply();
    }

    public String getHistory() {
        return sp.getString(KEY_HISTORY, "");
    }

    public void setHistory(String h) {
        sp.edit().putString(KEY_HISTORY, h == null ? "" : h).apply();
    }

    public boolean isLoggedIn() {
        String c = getCookie();
        return c != null && c.length() > 0;
    }

    public String getDirUri() {
        return sp.getString(KEY_DIR_URI, "");
    }

    public String getDirName() {
        return sp.getString(KEY_DIR_NAME, "未选择");
    }

    public void setDir(String uri, String name) {
        sp.edit().putString(KEY_DIR_URI, uri == null ? "" : uri)
                .putString(KEY_DIR_NAME, name == null ? "" : name).apply();
    }

    public boolean isMerge() {
        return sp.getBoolean(KEY_MERGE, true);
    }

    public void setMerge(boolean merge) {
        sp.edit().putBoolean(KEY_MERGE, merge).apply();
    }

    /** 0 = TXT，1 = EPUB */
    public int getFormat() {
        return sp.getInt(KEY_FORMAT, 0);
    }

    public void setFormat(int format) {
        sp.edit().putInt(KEY_FORMAT, format == 1 ? 1 : 0).apply();
    }

    public boolean isEpub() {
        return getFormat() == 1;
    }

    public int getInterval() {
        return sp.getInt(KEY_INTERVAL, 300);
    }

    public void setInterval(int ms) {
        sp.edit().putInt(KEY_INTERVAL, ms).apply();
    }

    public SharedPreferences raw() {
        return sp;
    }

    public void logout() {
        sp.edit().remove(KEY_COOKIE).remove(KEY_USER).apply();
    }
}
