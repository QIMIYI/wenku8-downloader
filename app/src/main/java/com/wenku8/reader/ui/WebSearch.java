package com.wenku8.reader.ui;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import com.wenku8.reader.App;
import com.wenku8.reader.model.Book;
import com.wenku8.reader.net.Wenku8Client;
import com.wenku8.reader.util.Html;
import com.wenku8.reader.util.Session;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.net.URI;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 站内检索：用应用内的 WebView 打开 wenku8 的搜索页。
 *
 * <p>为什么不用 HTTP 直连：search.php 有 Cloudflare 人机校验，非浏览器客户端
 * 只会拿到 42 字节的 “Welcome” 空页（这是“搜不到书”的真正原因）；
 * 而且搜索强制登录，Cookie 只存在浏览器 CookieJar 里。
 * WebView 就是一台真浏览器，验证脚本会自己跑完，登录态和简繁转换都由站点处理，
 * 页面渲染完再从 DOM 取结果。页面本身对用户可见，提取失败也能直接点书。</p>
 */
public class WebSearch {

    public interface Callback {
        void onStatus(String msg);

        void onResults(List<Book> books);

        void onLoginRequired();

        void onEmpty();

        void onFailed(String msg);

        void onBookLink(String url);
    }

    /** 桌面 UA：Cloudflare 对 WebView 默认 UA 更敏感，桌面版页面结构也更好解析 */
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    /**
     * 现行结构是 table.grid 里的卡片流：
     * 封面、标题、“我要阅读”三个 a 指向同一个 /book/{id}.htm，只有标题那个带 tiptitle。
     * 必须按书籍 ID 聚合、取最长的标题，否则会被无标题的封面链接占位。
     */
    private static final String JS_EXTRACT =
            "(function(){try{"
                    + "var clean=function(s){return (s||'').replace(/[\\s\\u00a0]+/g,' ').trim();};"
                    + "var grid=document.querySelector('table.grid');"
                    + "var scope=grid||document.querySelector('#content');"
                    + "var map={},order=[];"
                    + "var cardOf=function(el){for(var k=0;k<6&&el;k++){"
                    + "  var tx=clean(el.textContent||'');"
                    + "  if(tx.indexOf('作者')>=0)return el;el=el.parentElement;}return null;};"
                    + "var cardText=function(el){var c=cardOf(el);return c?clean(c.textContent||''):'';};"
                    + "var cardImg=function(el){var c=cardOf(el);if(!c||!c.querySelector)return '';"
                    + "  var im=c.querySelector('img');if(!im)return '';"
                    + "  var ss=[im.getAttribute('src'),im.getAttribute('data-src'),im.getAttribute('data-original')];"
                    + "  for(var q=0;q<ss.length;q++){var s=ss[q]||'';"
                    + "    if(s&&s.indexOf('image/')>=0)return s;}"
                    + "  return '';};"
                    + "var as=scope?scope.querySelectorAll('a[href]'):[];"
                    + "for(var i=0;i<as.length;i++){"
                    + "  var a=as[i],h=a.getAttribute('href')||'';"
                    + "  var m=h.match(/\\/book\\/(\\d+)\\.htm/)||h.match(/\\/novel\\/(\\d+)\\/(\\d+)/);"
                    + "  if(!m)continue;"
                    + "  var id=m[1]||(m[2]+'/'+m[3]);"
                    + "  var t=clean(a.getAttribute('tiptitle'))||clean(a.textContent);"
                    + "  if(!t||t.length>60)continue;"
                    + "  var cv=cardImg(a);"
                    + "  if(!map[id]||t.length>map[id].t.length){"
                    + "    map[id]={h:h,t:t,c:cardText(a),v:cv,i:id};"
                    + "    if(order.indexOf(id)<0)order.push(id);}"
                    + "  else if(!map[id].v&&cv){map[id].v=cv;}}"
                    + "var out=[];"
                    + "for(var j=0;j<order.length;j++){var o=map[order[j]];out.push({h:o.h,t:o.t,c:o.c,v:o.v,i:o.i});}"
                    + "var lg=(location.href.indexOf('login.php')>=0)||!!document.querySelector('input[type=password]');"
                    + "var bd=clean(document.body?document.body.textContent:'');"
                    + "var fast=bd.indexOf('间隔时间不得少于')>=0;"
                    + "var berr=bd.indexOf('出现错误')>=0;"
                    + "return JSON.stringify({r:out,l:lg,u:location.href,g:!!grid,"
                    + "e:fast?'TOO_FAST':(berr?'ERROR':'')});"
                    + "}catch(e){return JSON.stringify({r:[],l:false,u:'',g:false,e:''+e});}})()";

    private final Activity activity;
    private final FrameLayout slot;
    private final Callback cb;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private WebView wv;
    private String keyword = "";
    private boolean byAuthor;
    private List<String> domains = new ArrayList<>();
    private int domainPos;
    private int ticks;
    private int retries;
    private int loginTicks;
    private boolean loginNotified;
    private boolean running;
    private boolean settled;
    private int tooFast;
    /** 站点要求两次搜索至少间隔 5 秒，这里按 6.3 秒节流，避免拿到错误页 */
    private long lastLoadAt;

    public WebSearch(Activity activity, FrameLayout slot, Callback cb) {
        this.activity = activity;
        this.slot = slot;
        this.cb = cb;
    }

    // ------------------------------------------------------------------ 对外

    public void search(String kw, boolean authorMode) {
        keyword = kw == null ? "" : kw.trim();
        byAuthor = authorMode;
        ticks = 0;
        retries = 0;
        loginTicks = 0;
        loginNotified = false;
        domainPos = 0;
        settled = false;
        tooFast = 0;
        running = true;
        domains = candidates();
        load();
    }

    public void reload() {
        if (wv == null) return;
        ticks = 0;
        settled = false;
        running = true;
        loadCurrent();
    }

    public void stop() {
        running = false;
        ui.removeCallbacksAndMessages(null);
    }

    public void destroy() {
        stop();
        if (wv != null) {
            try {
                if (wv.getParent() != null) ((android.view.ViewGroup) wv.getParent()).removeView(wv);
                wv.destroy();
            } catch (Exception ignored) {
            }
            wv = null;
        }
    }

    public WebView view() {
        return wv;
    }

    // ------------------------------------------------------------------ 线路

    /**
     * 域名顺序：有登录 Cookie 的排最前（Cookie 按域隔离），
     * 其次是当前线路，最后是其它镜像。
     */
    private List<String> candidates() {
        LinkedHashSet<String> all = new LinkedHashSet<>();
        all.add(Wenku8Client.base());
        for (String c : Wenku8Client.CANDIDATES) all.add(Wenku8Client.normalize(c));

        List<String> withCookie = new ArrayList<>();
        List<String> rest = new ArrayList<>();
        CookieManager cm = CookieManager.getInstance();
        for (String d : all) {
            String ck = null;
            try {
                ck = cm.getCookie(d + "/");
            } catch (Exception ignored) {
            }
            if (ck != null && ck.length() > 0) withCookie.add(d);
            else rest.add(d);
        }
        List<String> out = new ArrayList<>(withCookie);
        out.addAll(rest);
        return out;
    }

    private String currentDomain() {
        if (domains.isEmpty()) return Wenku8Client.base();
        if (domainPos < 0) domainPos = 0;
        if (domainPos >= domains.size()) domainPos = domains.size() - 1;
        return domains.get(domainPos);
    }

    private String buildUrl(String domain) {
        String type = byAuthor ? "author" : "articlename";
        String q;
        try {
            q = URLEncoder.encode(keyword, "GBK").replace("+", "%20");
        } catch (Exception e) {
            q = URLEncoder.encode(keyword);
        }
        return domain + "/modules/article/search.php?searchtype=" + type + "&searchkey=" + q;
    }

    private void load() {
        if (!running || settled) return;
        if (!ensureWebView()) return;
        cb.onStatus("正在打开 " + hostOf(currentDomain()) + " 的搜索页…");
        throttled();
    }

    private void loadCurrent() {
        if (!running || settled) return;
        if (!ensureWebView()) return;
        throttled();
    }

    /** 站点限制同一个账号两次搜索间隔不得少于 5 秒，太快只会拿到错误页 */
    private void throttled() {
        long gap = System.currentTimeMillis() - lastLoadAt;
        long wait = gap >= 6300 ? 0 : (6300 - gap);
        if (wait > 0) {
            cb.onStatus("站点要求两次搜索间隔 5 秒，等待 " + Math.max(1, Math.round(wait / 1000.0)) + " 秒…");
        }
        ui.removeCallbacks(doLoad);
        ui.postDelayed(doLoad, Math.max(0, wait));
    }

    private final Runnable doLoad = new Runnable() {
        @Override
        public void run() {
            if (!running || settled || wv == null) return;
            lastLoadAt = System.currentTimeMillis();
            wv.loadUrl(buildUrl(currentDomain()));
            ui.removeCallbacks(timeout);
            ui.postDelayed(timeout, 35000);
        }
    };

    private final Runnable timeout = new Runnable() {
        @Override
        public void run() {
            if (!running || settled) return;
            settled = true;
            running = false;
            cb.onFailed("搜索页加载超时。请点右上角「网页」直接在页面里操作。");
        }
    };

    // ------------------------------------------------------------------ WebView

    @SuppressLint("SetJavaScriptEnabled")
    private boolean ensureWebView() {
        if (wv != null) return true;
        if (slot == null) {
            cb.onFailed("无法创建浏览器控件");
            return false;
        }
        wv = new WebView(activity);
        wv.setBackgroundColor(0xFFF7F6F1);
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadsImagesAutomatically(false);
        s.setUserAgentString(UA);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        CookieManager.getInstance().setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= 21) {
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
        }
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedSslError(WebView view, android.webkit.SslErrorHandler handler,
                                           android.net.http.SslError error) {
                // 镜像域名（.cc）证书与域名不匹配，放行本站
                String u = error == null ? null : error.getUrl();
                if (u != null && u.contains("wenku8")) handler.proceed();
                else handler.cancel();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (!running) return;
                if (url != null && url.contains("login.php")) {
                    finishLogin();
                    return;
                }
                ticks = 0;
                ui.postDelayed(probe, 400);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return intercept(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return intercept(req == null ? null : req.getUrl().toString());
            }

            @Override
            public void onReceivedError(WebView view, int code, String desc, String url) {
                retryOrFail("网页加载失败：" + desc);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req == null || !req.isForMainFrame()) return;
                retryOrFail("网页加载失败：" + (err == null ? "" : err.getDescription()));
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest req,
                                            android.webkit.WebResourceResponse res) {
                if (req == null || !req.isForMainFrame()) return;
                int code = res == null ? 0 : res.getStatusCode();
                if (code == 403) retryOrFail("站点拦截（403）");
                else if (code >= 500) retryOrFail("站点错误（HTTP " + code + "）");
            }
        });
        slot.addView(wv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        return true;
    }

    /** 用户点书：直接进原生书籍页 */
    private boolean intercept(String url) {
        if (url == null) return false;
        String u = url.split("#")[0];
        if (u.contains("search.php") || u.contains("login.php")) return false;
        boolean book = u.matches("(?i).*/book/\\d+\\.htm.*")
                || u.matches("(?i).*/novel/\\d+/\\d+/?(index\\.htm)?.*");
        // 章节正文交给网页自己处理，只在书籍页/目录页接管
        if (u.matches("(?i).*/novel/\\d+/\\d+/\\d+\\.htm.*")) return false;
        if (!book) return false;
        running = false;
        ui.removeCallbacksAndMessages(null);
        cb.onBookLink(u);
        return true;
    }

    private final Runnable probe = new Runnable() {
        @Override
        public void run() {
            if (!running || settled || wv == null) return;
            wv.evaluateJavascript(JS_EXTRACT, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    handleProbe(value);
                }
            });
        }
    };

    private void handleProbe(String raw) {
        if (!running || settled) return;
        List<Book> books = new ArrayList<>();
        boolean login = false;
        boolean grid = false;
        String pageUrl = null;
        String pageErr = "";
        try {
            Object v = new JSONTokener(raw).nextValue();
            String json = v instanceof String ? (String) v : "";
            if (json.length() > 0) {
                JSONObject root = new JSONObject(json);
                login = root.optBoolean("l", false);
                grid = root.optBoolean("g", false);
                pageUrl = root.optString("u", null);
                pageErr = root.optString("e", "");
                JSONArray arr = root.optJSONArray("r");
                if (arr != null) {
                    Set<String> seen = new LinkedHashSet<>();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        String h = o.optString("h", "");
                        String t = o.optString("t", "").trim();
                        String c = o.optString("c", "");
                        if (h.length() == 0 || t.length() == 0) continue;
                        String abs = Html.abs(pageUrl != null ? pageUrl : currentDomain() + "/", h);
                        if (!seen.add(abs)) continue;
                        Book b = new Book();
                        b.url = abs;
                        b.title = t;
                        b.status = c.contains("完结") ? "完结"
                                : (c.contains("连载") ? "连载" : "轻小说");
                        java.util.regex.Matcher m = AUTHOR_RE.matcher(c);
                        if (m.find()) b.author = m.group(1);

                        // 封面：优先页面里的真实图片地址（懒加载取 data-src），
                        // 没有就按书籍 ID 推导，列表首屏就能显示
                        String cv = o.optString("v", "");
                        if (cv.length() > 0) {
                            String cu = Html.abs(pageUrl != null ? pageUrl : currentDomain() + "/", cv);
                            if (cu.contains("/image/")) b.cover = cu;
                        }
                        if (b.cover.length() == 0) b.cover = Wenku8Client.coverFromId(o.optString("i", ""));
                        books.add(b);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        if (!books.isEmpty()) {
            // 服务端结果区已按关键词筛过；只有兜底扫全页时才需要再过滤推荐位
            if (!grid) {
                List<Book> keep = Wenku8Client.keepRelevant(books, keyword, byAuthor);
                if (!keep.isEmpty()) books = keep;
            }
            settled = true;
            running = false;
            ui.removeCallbacksAndMessages(null);
            if (pageUrl != null) adoptSite(pageUrl);
            cb.onResults(books);
            return;
        }

        if (login) {
            finishLogin();
            return;
        }

        // 站点提示「两次搜索间隔不得少于 5 秒」：不是没有结果，等一会儿再请求
        if ("TOO_FAST".equals(pageErr)) {
            tooFastRetry();
            return;
        }

        ticks++;
        if (ticks < 10) {
            ui.postDelayed(probe, 900);
        } else {
            settled = true;
            running = false;
            ui.removeCallbacksAndMessages(null);
            if (pageUrl != null) adoptSite(pageUrl);
            if ("ERROR".equals(pageErr)) cb.onFailed("站点返回了错误页，稍后再试一次。");
            else cb.onEmpty();
        }
    }

    /**
     * 落到登录页时不停下来：用户可以直接在网页面板里输账号 + 验证码，
     * 登录成功后页面会跳回搜索结果，下一轮探测就能拿到书。
     */
    private void finishLogin() {
        if (settled) return;
        if (!loginNotified) {
            loginNotified = true;
            cb.onLoginRequired();
        }
        loginTicks++;
        if (loginTicks > 60) {      // 约 90 秒还没登录，就交还用户
            settled = true;
            running = false;
            ui.removeCallbacksAndMessages(null);
            cb.onFailed("还没有完成登录。可以点「登录」在内置浏览器里登录后重试。");
            return;
        }
        ui.removeCallbacksAndMessages(null);
        ui.postDelayed(probe, 1500);
    }

    /** 搜索太频繁：等满 5 秒再自动重试，最多 3 次，绝不把错误页当成「没有结果」 */
    private void tooFastRetry() {
        if (!running || settled) return;
        tooFast++;
        if (tooFast > 3) {
            settled = true;
            running = false;
            ui.removeCallbacksAndMessages(null);
            cb.onFailed("站点一直提示搜索太频繁，请等十几秒再试。");
            return;
        }
        cb.onStatus("站点提示搜索太频繁，6 秒后自动重试…");
        ui.removeCallbacks(probe);
        ui.removeCallbacks(timeout);
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (running && !settled) loadCurrent();
            }
        }, 6600);
    }

    private void retryOrFail(String msg) {
        if (!running || settled) return;
        // 站点源站偶尔 502，先在原线路重试一次再换域名
        if (retries == 0) {
            retries = 1;
            cb.onStatus("线路繁忙，正在重试…");
            ui.removeCallbacksAndMessages(null);
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (running) loadCurrent();
                }
            }, 1200);
            return;
        }
        if (domainPos + 1 < domains.size()) {
            domainPos++;
            retries = 0;
            cb.onStatus("线路不可用，正在切换 " + hostOf(currentDomain()) + " …");
            ui.removeCallbacksAndMessages(null);
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (running) loadCurrent();
                }
            }, 300);
            return;
        }
        settled = true;
        running = false;
        ui.removeCallbacksAndMessages(null);
        cb.onFailed(msg + "。请点右上角「网页」直接打开页面。");
    }

    /** 搜索成功后把线路固定到能用的域，下载正文时复用同一份登录态 */
    private void adoptSite(String url) {
        try {
            URI u = URI.create(url);
            if (u.getHost() != null && u.getHost().contains("wenku8")) {
                App.prefs.setSite(u.getScheme() + "://" + u.getHost());
            }
        } catch (Exception ignored) {
        }
        // 用户可能刚在网页面板里登录过，顺手把 Cookie 存下来并续期
        try {
            Session.snapshot();
        } catch (Throwable ignored) {
        }
    }

    private static String hostOf(String d) {
        try {
            String h = URI.create(d).getHost();
            return h == null ? d : h;
        } catch (Exception e) {
            return d;
        }
    }

    private static final java.util.regex.Pattern AUTHOR_RE = java.util.regex.Pattern.compile(
            "作[ \\t\\u00a0]*者[ \\t\\u00a0]*[：:][ \\t\\u00a0]*([^\\s|，,/\\\\]{1,24})");
}
