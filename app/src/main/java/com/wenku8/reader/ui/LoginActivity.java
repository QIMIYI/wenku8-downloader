package com.wenku8.reader.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.net.http.SslError;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.SslErrorHandler;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.wenku8.reader.App;
import com.wenku8.reader.R;
import com.wenku8.reader.net.Wenku8Client;
import com.wenku8.reader.util.Http;
import com.wenku8.reader.util.Session;

import java.net.URLDecoder;

/**
 * 用内置浏览器完成官网登录（含验证码），再把 Cookie 同步给下载器。
 */
public class LoginActivity extends Activity {

    private WebView web;
    private ProgressBar pb;
    private TextView tvHint;
    private boolean finishing = false;
    private int lineTry = 0;

    /**
     * 把登录页的「有效期」下拉从默认的「浏览器进程」改成「保存一年」。
     * 站点只有这个值才下发带 Expires 的持久 cookie，否则进程一退就得重新登录。
     */
    private static final String JS_COOKIE_YEAR =
            "(function(){try{"
                    + "var s=document.querySelector('select[name=usecookie]');"
                    + "if(!s)return 'none';"
                    + "if(!s.value||s.value==='0'){s.value='315360000';"
                    + "try{s.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}"
                    + "return 'set';}"
                    + "return 'kept';}catch(e){return 'err';}})()";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_login);

        web = findViewById(R.id.web);
        pb = findViewById(R.id.pb);
        tvHint = findViewById(R.id.tv_hint);

        findViewById(R.id.btn_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.btn_done).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveAndFinish();
            }
        });
        findViewById(R.id.btn_manual).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showManualCookie();
            }
        });

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUserAgentString(Http.UA);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= 21) {
            cm.setAcceptThirdPartyCookies(web, true);
        }

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                // 镜像域名（.cc）证书与域名不匹配，放行本站，其余照常拦截
                String u = error == null ? null : error.getUrl();
                if (u != null && u.contains("wenku8")) handler.proceed();
                else handler.cancel();
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                pb.setVisibility(View.VISIBLE);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pb.setVisibility(View.GONE);
                if (url == null) return;
                if (url.contains("login.php")) {
                    // 站点默认有效期是「浏览器进程」，进程一退登录态就没了。
                    // 这里替用户选中「保存一年」，只在这个下拉还是默认值时才改。
                    try {
                        view.evaluateJavascript(JS_COOKIE_YEAR, null);
                    } catch (Throwable ignored) {
                    }
                    tvHint.setText("登录有效期已自动设为「一年」，不会隔几天就退出。");
                } else if (url.contains("index.php") || url.contains("userdetail")) {
                    // 登录完成：把 WebView 里的 cookie 存下来并补上长期有效期
                    Session.snapshot();
                    tvHint.setText("若页面已显示你的用户名，说明登录成功，点右上角「完成」。");
                }
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description,
                                        String failingUrl) {
                if (failingUrl != null && failingUrl.equals(view.getUrl())) retryLine();
            }
        });
        web.setWebChromeClient(new WebChromeClient());

        openLoginPage(0);
    }

    /** 某条线路打不开就换下一条，避免登录页整片空白（站点镜像可达性差异很大） */
    private void openLoginPage(int idx) {
        String[] lines = Wenku8Client.CANDIDATES;
        if (idx >= lines.length) {
            pb.setVisibility(View.GONE);
            tvHint.setText("所有线路都打不开，请换 Wi-Fi / 移动网络后重新进入。");
            Ui.toast(this, "无法连接到站点，请检查网络");
            return;
        }
        lineTry = idx;
        String url = lines[idx] + "/login.php";
        tvHint.setText("正在打开 " + hostOf(url) + " 的登录页…");
        pb.setVisibility(View.VISIBLE);
        web.loadUrl(url);
    }

    private void retryLine() {
        if (finishing) return;
        pb.setVisibility(View.GONE);
        openLoginPage(lineTry + 1);
    }

    private void saveAndFinish() {
        if (finishing) return;
        CookieManager cm = CookieManager.getInstance();
        cm.flush();

        String webUrl = web.getUrl();
        String cookie = mergeCookies(
                cm.getCookie(Wenku8Client.base()),
                cm.getCookie("https://" + Wenku8Client.hostLabel()),
                webUrl == null ? null : cm.getCookie(webUrl));
        if (cookie == null || cookie.length() == 0) {
            Ui.toast(this, "还没有检测到登录信息，请先在页面中完成登录");
            return;
        }

        // 站点可能把登录页重定向到别的域名（.com → .net / .cc），
        // Cookie 只对那个域生效，必须把请求线路切过去，否则搜索仍会被拦。
        String host = hostOf(webUrl);
        if (host != null && host.contains("wenku8") && !host.equalsIgnoreCase(Wenku8Client.hostLabel())) {
            App.prefs.setSite("https://" + host);
            String hostCookie = cm.getCookie("https://" + host);
            if (hostCookie != null && hostCookie.length() > 0) {
                cookie = mergeCookies(cookie, hostCookie);
            }
        }

        App.prefs.setCookie(cookie);
        App.prefs.setUser(parseUser(cookie));
        // 补 Max-Age 写回 WebView 并落盘：否则这份登录态只活在当前进程里
        try {
            Session.snapshot();
        } catch (Throwable ignored) {
        }
        final String saved = cookie;

        finishing = true;
        pb.setVisibility(View.VISIBLE);
        tvHint.setText("正在验证登录状态…");

        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean ok = Wenku8Client.verifyLogin();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        pb.setVisibility(View.GONE);
                        finishing = false;
                        if (ok) {
                            Ui.toast(LoginActivity.this, "登录成功");
                            setResult(RESULT_OK);
                            finish();
                        } else {
                            new AlertDialog.Builder(LoginActivity.this, R.style.DialogTheme)
                                    .setTitle("未确认登录状态")
                                    .setMessage("已保存 Cookie，但没能确认账号状态。可能是网络波动，或站点结构变化。\n\n"
                                            + "如果下载时提示需要登录，请回到这里重新登录一次。")
                                    .setNegativeButton("继续登录", null)
                                    .setPositiveButton("仍然保存", new android.content.DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(android.content.DialogInterface d, int which) {
                                            setResult(RESULT_OK);
                                            finish();
                                        }
                                    })
                                    .show();
                        }
                        if (!ok && saved.length() == 0) {
                            App.prefs.setCookie("");
                        }
                    }
                });
            }
        }).start();
    }

    private static String hostOf(String url) {
        if (url == null || url.length() == 0) return null;
        try {
            return java.net.URI.create(url).getHost();
        } catch (Exception e) {
            return null;
        }
    }

    private static String mergeCookies(String... parts) {
        java.util.LinkedHashMap<String, String> map = new java.util.LinkedHashMap<>();
        for (String p : parts) {
            if (p == null || p.length() == 0) continue;
            for (String seg : p.split(";")) {
                String s = seg.trim();
                if (s.length() == 0) continue;
                int eq = s.indexOf('=');
                if (eq <= 0) continue;
                map.put(s.substring(0, eq), s.substring(eq + 1));
            }
        }
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private String parseUser(String cookie) {        try {
            String[] parts = cookie.split(";");
            for (String p : parts) {
                String t = p.trim();
                if (t.startsWith("jieqiUserName=")) {
                    String v = t.substring("jieqiUserName=".length());
                    try {
                        return URLDecoder.decode(v, "GBK");
                    } catch (Exception e) {
                        return v;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private void showManualCookie() {
        final EditText input = new EditText(this);
        input.setHint("粘贴完整 Cookie，例如 jieqiUserInfo=...; jieqiUserName=...");
        input.setText(App.prefs.getCookie());
        input.setMinLines(3);
        input.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setTextSize(12);
        int p = Ui.dp(this, 16);
        input.setPadding(p, p, p, p);

        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("手动粘贴 Cookie")
                .setMessage("在电脑浏览器登录 wenku8 后，从开发者工具复制请求头里的 Cookie，粘贴到这里。")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        String c = input.getText().toString().trim();
                        App.prefs.setCookie(c);
                        App.prefs.setUser(parseUser(c));
                        // 手工粘贴的 cookie 同样要写回浏览器，并补上长期有效期
                        try {
                            Session.restore();
                        } catch (Throwable ignored) {
                        }
                        Ui.toast(LoginActivity.this, c.length() == 0 ? "已清除登录信息" : "Cookie 已保存");
                        setResult(RESULT_OK);
                        finish();
                    }
                })
                .show();
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        try {
            if (web != null) {
                web.stopLoading();
                web.destroy();
            }
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }
}
