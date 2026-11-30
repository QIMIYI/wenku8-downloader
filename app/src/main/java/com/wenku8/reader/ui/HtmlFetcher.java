package com.wenku8.reader.ui;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.wenku8.reader.util.Http;

import org.json.JSONTokener;

/**
 * 用浏览器内核抓一个页面的最终 HTML。
 *
 * <p>站点的 Cloudflare 会按客户端特征拦掉普通 HTTP 请求（403 / 空页），
 * 但浏览器内核能正常通过。直连失败时用它兜底，把渲染后的 DOM 交给原来的解析器。</p>
 */
public final class HtmlFetcher {

    public interface Callback {
        void onHtml(String html, String url);

        void onFail(String msg);
    }

    private HtmlFetcher() {
    }

    @SuppressLint("SetJavaScriptEnabled")
    public static void fetch(final Activity act, final String url, final Callback cb) {
        act.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                final Handler ui = new Handler(Looper.getMainLooper());
                final WebView wv = new WebView(act);
                final boolean[] done = {false};

                WebSettings s = wv.getSettings();
                s.setJavaScriptEnabled(true);
                s.setDomStorageEnabled(true);
                s.setUserAgentString(Http.UA);

                final Runnable timeout = new Runnable() {
                    @Override
                    public void run() {
                        if (done[0]) return;
                        done[0] = true;
                        release(wv);
                        cb.onFail("浏览器加载超时");
                    }
                };

                wv.setWebViewClient(new WebViewClient() {
                    @Override
                    public void onReceivedSslError(WebView view, android.webkit.SslErrorHandler handler,
                                                   android.net.http.SslError error) {
                        String u = error == null ? null : error.getUrl();
                        if (u != null && u.contains("wenku8")) handler.proceed();
                        else handler.cancel();
                    }

                    @Override
                    public void onPageFinished(final WebView view, String pageUrl) {
                        if (done[0]) return;
                        // 等 Cloudflare 的跳转脚本跑完再取 DOM
                        view.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (done[0]) return;
                                view.evaluateJavascript(
                                        "(function(){try{return document.documentElement.outerHTML;}catch(e){return '';}})()",
                                        new android.webkit.ValueCallback<String>() {
                                            @Override
                                            public void onReceiveValue(String value) {
                                                if (done[0]) return;
                                                done[0] = true;
                                                ui.removeCallbacks(timeout);
                                                String html = unwrap(value);
                                                String u = view.getUrl();
                                                release(view);
                                                if (html == null || html.length() < 200) {
                                                    cb.onFail("页面内容为空");
                                                } else {
                                                    cb.onHtml(html, u);
                                                }
                                            }
                                        });
                            }
                        }, 700);
                    }
                });

                try {
                    act.addContentView(wv, new ViewGroup.LayoutParams(1, 1));
                } catch (Exception ignored) {
                }
                wv.loadUrl(url);
                ui.postDelayed(timeout, 30000);
            }
        });
    }

    /** evaluateJavascript 返回的是 JSON 编码后的字符串 */
    private static String unwrap(String value) {
        if (value == null) return null;
        try {
            Object v = new JSONTokener(value).nextValue();
            return v instanceof String ? (String) v : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static void release(final WebView wv) {
        try {
            ViewGroup p = (ViewGroup) wv.getParent();
            if (p != null) p.removeView(wv);
            wv.loadUrl("about:blank");
            wv.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        wv.destroy();
                    } catch (Exception ignored) {
                    }
                }
            }, 300);
        } catch (Exception ignored) {
        }
    }
}
