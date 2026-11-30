package com.wenku8.reader.util;

import android.content.Context;
import android.net.http.SslError;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.wenku8.reader.net.Wenku8Client;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 用浏览器内核抓页面。
 *
 * 站点前面挂了 Cloudflare，非浏览器客户端（HttpURLConnection）经常被直接判 403；
 * 浏览器内核能正常通过，而且和手机浏览器走同一套网络栈，用户浏览器打得开，这里就能用。
 *
 * 用法：Activity 里给一个 1x1 的容器调用 {@link #attach(ViewGroup)}，
 * 之后任意后台线程调用 {@link #fetch(String, int)} 阻塞取 HTML。
 */
public final class Browser {

    /** 懒加载：纯 JVM 环境下没有 Looper，不能在静态初始化时创建 */
    private static volatile Handler H;

    private static Handler h() {
        if (H == null) H = new Handler(Looper.getMainLooper());
        return H;
    }

    /** 和手机 Chrome 一致的 UA，WebView 默认 UA 带 “wv” 标记，容易被拦 */
    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    private static WebView web;
    private static boolean ready;
    private static boolean loading;
    private static boolean pageError;
    /** 浏览器当前所在的站点根地址，所有请求都改写到这个域，保证同源（XHR 跨域会被拦） */
    private static String curBase;
    private static int landingTry;
    private static long lastSnap;
    private static final List<Runnable> PENDING = new ArrayList<>();
    private static final Map<Integer, Job> JOBS = new ConcurrentHashMap<>();
    private static final AtomicInteger SEQ = new AtomicInteger(1);

    private Browser() {
    }

    private static class Job {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile String html;
        volatile String err;
    }

    /** 浏览器当前使用的站点根地址（登录态、Cookie 都在这个域上） */
    public static String currentBase() {
        return curBase;
    }

    public static boolean available() {
        return web != null;
    }

    /** 条件允许时可用（JVM 单测里没有 WebView，自动降级） */
    public static boolean usable() {
        return web != null;
    }

    // ------------------------------------------------------------------ 生命周期

    public static void attach(ViewGroup box) {
        if (box == null) return;
        try {
            if (web == null) {
                web = create(box.getContext());
            }
            ViewGroup old = (ViewGroup) web.getParent();
            if (old == box) return;
            if (old != null) old.removeView(web);
            box.removeAllViews();
            box.addView(web, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            web.setVisibility(View.VISIBLE);
            web.onResume();
            web.resumeTimers();
        } catch (Throwable ignored) {
        }
    }

    /** Activity 销毁前调用：把 WebView 摘下来但保活，下载线程还能继续用 */
    public static void detach(ViewGroup box) {
        try {
            if (web == null || box == null) return;
            if (web.getParent() == box) box.removeView(web);
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("SetJavaScriptEnabled")
    private static WebView create(Context ctx) {
        WebView v = new WebView(ctx);
        WebSettings s = v.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUserAgentString(UA);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        // 只要 HTML，不要图片/样式，省流量也快
        s.setLoadsImagesAutomatically(false);
        s.setBlockNetworkImage(true);
        s.setSupportZoom(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                cm.setAcceptThirdPartyCookies(v, true);
            }
        } catch (Throwable ignored) {
        }

        v.addJavascriptInterface(new Bridge(), "wk8");
        v.setWebChromeClient(new WebChromeClient());
        v.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                String u = error == null ? null : error.getUrl();
                if (u != null && u.contains("wenku8")) handler.proceed();
                else handler.cancel();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                // 错误页也会触发 finished，此时换一条线路重新落地
                if (pageError && !ready) {
                    pageError = false;
                    loading = false;
                    nextLanding();
                    return;
                }
                ready = true;
                loading = false;
                String base = schemeHost(url);
                if (base != null) curBase = base;
                // 顺手把登录态存一份（含续期），一分钟最多一次，避免每次导航都写盘
                if (System.currentTimeMillis() - lastSnap > 60000L) {
                    lastSnap = System.currentTimeMillis();
                    try {
                        Session.snapshot();
                    } catch (Throwable ignored) {
                    }
                }
                flushPending();
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description,
                                        String failingUrl) {
                // 只有主文档失败才处理；子资源失败无所谓
                if (failingUrl != null && failingUrl.equals(view.getUrl())) pageError = true;
            }
        });
        return v;
    }

    // ------------------------------------------------------------------ 取页面

    /**
     * 抓一个页面的 HTML。任意后台线程调用；超时会抛 IOException。
     * 返回的是按 GBK 解码后的 HTML（站点全站 GBK）。
     */
    public static String fetch(String url, int timeoutSec) throws IOException {
        if (web == null) throw new IOException("浏览器还没准备好");
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IOException("不能在主线程同步取页面");
        }
        final int id = SEQ.getAndIncrement();
        final Job job = new Job();
        JOBS.put(id, job);

        final String target = rewrite(url);
        final Runnable fire = new Runnable() {
            @Override
            public void run() {
                startXhr(id, target);
            }
        };
        h().post(new Runnable() {
            @Override
            public void run() {
                if (ready) fire.run();
                else {
                    PENDING.add(fire);
                    ensureLanding();
                }
            }
        });

        try {
            if (!job.latch.await(timeoutSec, TimeUnit.SECONDS)) {
                JOBS.remove(id);
                throw new IOException("读取超时（" + timeoutSec + "s）");
            }
        } catch (InterruptedException e) {
            JOBS.remove(id);
            throw new IOException("已取消");
        }
        JOBS.remove(id);

        if (job.err != null) throw new IOException(job.err);
        String html = job.html;
        if (html == null || html.length() == 0) throw new IOException("页面是空的");
        // 少数页面其实是 UTF-8，按 GBK 解会乱码：看到声明就重抓一次
        if (html.contains("charset=utf-8") || html.contains("charset=UTF-8")) {
            try {
                String again = fetchUtf8(url, timeoutSec);
                if (again != null && again.length() > 0) return again;
            } catch (Exception ignored) {
            }
        }
        return html;
    }

    private static String fetchUtf8(String url, int timeoutSec) throws IOException {
        final int id = SEQ.getAndIncrement();
        final Job job = new Job();
        JOBS.put(id, job);
        h().post(new Runnable() {
            @Override
            public void run() {
                startXhrWith(id, url, "utf-8");
            }
        });
        try {
            if (!job.latch.await(timeoutSec, TimeUnit.SECONDS)) {
                JOBS.remove(id);
                return null;
            }
        } catch (InterruptedException e) {
            JOBS.remove(id);
            return null;
        }
        JOBS.remove(id);
        return job.html;
    }

    /** 依次尝试各个镜像落地，哪个能打开就用哪个（登录态、Cookie 都在这个域上） */
    private static void ensureLanding() {
        if (ready || loading || web == null) return;
        String[] lines = Wenku8Client.CANDIDATES;
        if (landingTry >= lines.length) {
            // 全部试过，放行让请求自己报错，界面会显示具体原因
            flushPending();
            return;
        }
        loading = true;
        pageError = false;
        final String home = lines[landingTry] + "/";
        web.loadUrl(home);
        // 兜底：18 秒还没结束就换下一条
        h().postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!ready) {
                    loading = false;
                    nextLanding();
                }
            }
        }, 18000);
    }

    private static void nextLanding() {
        landingTry++;
        loading = false;
        if (landingTry >= Wenku8Client.CANDIDATES.length) {
            flushPending();
            return;
        }
        ensureLanding();
    }

    /** 取 scheme://host，用于同源改写 */
    private static String schemeHost(String url) {
        if (url == null) return null;
        try {
            URI u = URI.create(url);
            String scheme = u.getScheme();
            String host = u.getHost();
            if (scheme == null || host == null) return null;
            if (!host.contains("wenku8")) return null;
            return scheme + "://" + host;
        } catch (Exception e) {
            return null;
        }
    }

    /** 把任意镜像的链接改写到浏览器当前域，否则 XHR 会被跨域策略拦下 */
    private static String rewrite(String url) {
        if (curBase == null) return url;
        try {
            URI u = URI.create(url);
            String host = u.getHost();
            if (host == null || !host.contains("wenku8")) return url;
            String baseHost = URI.create(curBase).getHost();
            if (baseHost != null && baseHost.equalsIgnoreCase(host)) return url;
            String path = u.getRawPath();
            if (path == null || path.length() == 0) path = "/";
            String q = u.getRawQuery();
            return curBase + path + (q == null ? "" : "?" + q);
        } catch (Exception e) {
            return url;
        }
    }

    private static void flushPending() {
        if (PENDING.isEmpty()) return;
        List<Runnable> copy = new ArrayList<>(PENDING);
        PENDING.clear();
        for (Runnable r : copy) {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void startXhr(int id, String url) {
        startXhrWith(id, url, "gbk");
    }

    private static void startXhrWith(int id, String url, String charset) {
        if (web == null) {
            fail(id, "浏览器已释放");
            return;
        }
        String js = "(function(){try{var x=new XMLHttpRequest();"
                + "x.open('GET'," + quote(url) + ",true);"
                + "x.overrideMimeType('text/plain; charset=" + charset + "');"
                + "x.onload=function(){try{wk8.done(" + id + ",x.status,x.responseText||'',"
                + "x.responseURL||'');}catch(e){wk8.err(" + id + ",'回传失败');}};"
                + "x.onerror=function(){wk8.err(" + id + ",'连接失败');};"
                + "x.ontimeout=function(){wk8.err(" + id + ",'请求超时');};"
                + "x.send(null);"
                + "}catch(e){wk8.err(" + id + ",''+e);}})()";
        try {
            web.evaluateJavascript(js, null);
        } catch (Throwable t) {
            fail(id, "发起请求失败：" + t.getMessage());
        }
    }

    private static void fail(int id, String msg) {
        Job j = JOBS.get(id);
        if (j != null && j.err == null) j.err = msg;
        if (j != null) j.latch.countDown();
    }

    /** JS 里的字符串字面量：只转义必须的字符，避免 URL 里的 & 等被破坏 */
    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else sb.append(c);
        }
        return sb.append('"').toString();
    }

    // ------------------------------------------------------------------ JS 桥

    public static class Bridge {
        @JavascriptInterface
        public void done(int id, int status, String text, String finalUrl) {
            Job j = JOBS.get(id);
            if (j == null) return;
            if (status >= 200 && status < 300 && text != null && text.length() > 0) {
                j.html = text;
            } else if (j.err == null) {
                j.err = "HTTP " + status;
            }
            j.latch.countDown();
        }

        @JavascriptInterface
        public void err(int id, String msg) {
            Job j = JOBS.get(id);
            if (j == null) return;
            if (j.err == null) j.err = msg == null ? "读取失败" : msg;
            j.latch.countDown();
        }
    }
}
