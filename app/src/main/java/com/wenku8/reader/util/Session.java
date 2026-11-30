package com.wenku8.reader.util;

import android.webkit.CookieManager;

import com.wenku8.reader.App;
import com.wenku8.reader.net.Wenku8Client;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 登录态的持久化。
 *
 * 站点登录页默认把 cookie 有效期设成「浏览器进程」（表单里的 usecookie=0），
 * 也就是 session cookie：进程一结束、系统一回收就没了。表现就是「过一阵又要登录」。
 *
 * 这里从三个层面兜住：
 * 1. 登录页自动把有效期改成一年（见 LoginActivity）；
 * 2. 拿到 cookie 后补上 Max-Age 再写回 CookieManager，强制它落盘；
 * 3. App 启动时把本地保存的 cookie 写回所有镜像域，WebView 清空了也能恢复。
 */
public final class Session {

    /** 一年，和登录页「保存一年」对应 */
    public static final long MAX_AGE = 31536000L;
    /** 部分机型不认 Max-Age，再补一个远期 Expires 兜底 */
    private static final String EXPIRES = "Expires=Wed, 01 Jan 2031 00:00:00 GMT";

    private Session() {
    }

    /** 候选镜像，统一成 scheme://host */
    private static List<String> sites() {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        set.add(Wenku8Client.normalize(Wenku8Client.base()));
        for (String c : Wenku8Client.CANDIDATES) {
            String n = Wenku8Client.normalize(c);
            if (n != null && n.length() > 0) set.add(n);
        }
        return new ArrayList<>(set);
    }

    private static CookieManager cm() {
        try {
            return CookieManager.getInstance();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String get(CookieManager cm, String url) {
        try {
            return cm.getCookie(url);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 把 CookieManager 里的登录态存到本地，同时给每个 cookie 补上 Max-Age 写回去。
     * WebView 默认不落盘 session cookie，补了过期时间它才会写进磁盘。
     *
     * @return 合并后的 cookie 字符串（可能为空）
     */
    public static synchronized String snapshot() {
        if (App.prefs == null) return "";
        CookieManager cm = cm();
        if (cm == null) return App.prefs.getCookie();

        List<String> sites = sites();
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        // 先放本地旧值垫底，再用 WebView 里的覆盖（后者才是最新的）
        collect(map, App.prefs.getCookie());
        for (String site : sites) {
            collect(map, get(cm, site + "/"));
        }
        if (map.isEmpty()) return "";

        String merged = join(map);
        if (!merged.equals(App.prefs.getCookie())) {
            App.prefs.setCookie(merged);
        }

        // 关键：不带过期时间的会被当成 session cookie，必须补 Max-Age 才落盘
        for (String site : sites) {
            for (Map.Entry<String, String> e : map.entrySet()) {
                try {
                    cm.setCookie(site + "/", line(e.getKey(), e.getValue()));
                } catch (Throwable ignored) {
                }
            }
        }
        try {
            cm.flush();
        } catch (Throwable ignored) {
        }
        return merged;
    }

    /**
     * 启动时把本地 cookie 写回 CookieManager。
     * 只补「该域当前没有 cookie」的情况，避免旧值覆盖 WebView 里更新的登录态。
     */
    public static synchronized void restore() {
        if (App.prefs == null) return;
        String raw = App.prefs.getCookie();
        if (raw == null || raw.trim().length() == 0) return;
        CookieManager cm = cm();
        if (cm == null) return;
        try {
            cm.setAcceptCookie(true);
        } catch (Throwable ignored) {
        }

        boolean wrote = false;
        for (String site : sites()) {
            String existing = get(cm, site + "/");
            if (existing != null && existing.length() > 0) continue;
            wrote = true;
            for (Map.Entry<String, String> e : parse(raw).entrySet()) {
                try {
                    cm.setCookie(site + "/", line(e.getKey(), e.getValue()));
                } catch (Throwable ignored) {
                }
            }
        }
        if (wrote) {
            try {
                cm.flush();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 吸收 Http 响应里的 Set-Cookie。
     * 服务端每次请求都可能刷新 cookie（比如访问统计），不同步回来本地就是旧值。
     */
    public static synchronized void absorb(Map<String, List<String>> headers) {
        if (App.prefs == null || headers == null) return;
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        collect(map, App.prefs.getCookie());

        boolean changed = false;
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            String name = e.getKey();
            if (name == null || !name.equalsIgnoreCase("Set-Cookie")) continue;
            List<String> values = e.getValue();
            if (values == null) continue;
            for (String sc : values) {
                if (sc == null || sc.length() == 0) continue;
                String first = sc.split(";", 2)[0];
                int eq = first.indexOf('=');
                if (eq <= 0) continue;
                String k = first.substring(0, eq).trim();
                String v = first.substring(eq + 1).trim();
                if (k.length() == 0 || k.equalsIgnoreCase("expires")
                        || k.equalsIgnoreCase("path") || k.equalsIgnoreCase("domain")) {
                    continue;
                }
                String low = sc.toLowerCase();
                // 服务端要求删除这个 cookie
                if (low.contains("max-age=0") || low.contains("max-age=-1")) {
                    if (map.remove(k) != null) changed = true;
                    continue;
                }
                if (!v.equals(map.get(k))) changed = true;
                map.put(k, v);
            }
        }
        if (changed) App.prefs.setCookie(join(map));
    }

    /** 退出登录：本地与 WebView 一起清掉 */
    public static void clear() {
        if (App.prefs != null) App.prefs.logout();
        CookieManager cm = cm();
        if (cm == null) return;
        for (String site : sites()) {
            try {
                cm.setCookie(site + "/", "PHPSESSID=; Max-Age=0; Path=/");
                cm.setCookie(site + "/", "jieqiUserInfo=; Max-Age=0; Path=/");
                cm.setCookie(site + "/", "jieqiUserName=; Max-Age=0; Path=/");
                cm.setCookie(site + "/", "jieqiVisitInfo=; Max-Age=0; Path=/");
            } catch (Throwable ignored) {
            }
        }
        try {
            cm.flush();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 工具

    /**
     * 一条长期有效的 Set-Cookie：Max-Age 为主，Expires 兜底。
     * 单独暴露出来是为了能在单测里断言格式（Robolectric 的 CookieManager 不保留属性）。
     */
    public static String line(String k, String v) {
        return k + "=" + v + "; Max-Age=" + MAX_AGE + "; " + EXPIRES + "; Path=/";
    }

    static LinkedHashMap<String, String> parse(String raw) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        collect(map, raw);
        return map;
    }

    private static void collect(Map<String, String> map, String raw) {
        if (raw == null) return;
        for (String part : raw.split(";")) {
            String p = part.trim();
            if (p.length() == 0) continue;
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            String k = p.substring(0, eq).trim();
            String v = p.substring(eq + 1).trim();
            if (k.length() == 0) continue;
            // 属性名不是 cookie
            String low = k.toLowerCase();
            if (low.equals("path") || low.equals("domain") || low.equals("expires")
                    || low.equals("max-age") || low.equals("samesite")) {
                continue;
            }
            map.put(k, v);
        }
    }

    private static String join(Map<String, String> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }
}
