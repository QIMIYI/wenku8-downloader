package com.wenku8.reader.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.wenku8.reader.App;
import com.wenku8.reader.R;
import com.wenku8.reader.dl.DownloadService;
import com.wenku8.reader.model.Book;
import com.wenku8.reader.model.DownloadRecord;
import com.wenku8.reader.net.Wenku8Client;
import com.wenku8.reader.util.Browser;
import com.wenku8.reader.util.Html;
import com.wenku8.reader.util.Http;
import com.wenku8.reader.util.Records;
import com.wenku8.reader.util.Session;
import com.wenku8.reader.util.Store;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class MainActivity extends Activity {

    private static final int REQ_DIR = 1001;
    private static final int REQ_LOGIN = 1002;
    private static final int REQ_NOTIF = 1003;

    private View pageSearch, pageRecords, pageSettings;
    private EditText etSearch;
    private TextView btnSearch, tvStatus, tvCount, btnLogin, tvEmpty;
    private ListView listSearch, listRecords;
    private View emptySearch, emptyRecords;
    private TextView tvRecordsStat;
    private LinearLayout settingsContainer;
    private View hsHistory;
    private LinearLayout historyContainer;
    private TextView tabTitle, tabAuthor, tabAid;
    private int searchMode = Wenku8Client.MODE_TITLE;

    private int tab = 0;
    private volatile boolean siteReady = false;
    private boolean searching = false;

    // 站内检索交给内嵌浏览器：search.php 有 Cloudflare 人机校验，
    // 普通 HTTP 请求只会拿到空页；WebView 才是真浏览器，能过校验并带登录态。
    private WebSearch webSearch;
    private ViewGroup browserSlot;
    private View webPanel;
    private TextView btnWeb, tvWebHint;
    private boolean webVisible = false;
    private String pendingKw = "";
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private SearchAdapter searchAdapter;
    private RecordAdapter recordAdapter;

    private final BroadcastReceiver updateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (tab == 1) refreshRecords();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        browserSlot = findViewById(R.id.browser_slot);
        Browser.attach(browserSlot);
        // 浏览器就绪后把上次保存的登录态写回去（WebView 的 session cookie 重启就丢）
        Session.restore();
        bindViews();
        setupNav();
        setupSearch();
        setupRecords();
        buildSettings();
        requestNotificationPermission();
        startSiteDetection();
        emptySearch.setVisibility(View.VISIBLE);
        tvEmpty.setText("搜索你想下载的轻小说\n支持书名、作者关键词");
        searchMode = App.prefs.getSearchMode();
        bindModeTabs();
        buildHistory();
    }

    private void bindViews() {
        pageSearch = findViewById(R.id.page_search);
        pageRecords = findViewById(R.id.page_records);
        pageSettings = findViewById(R.id.page_settings);

        etSearch = findViewById(R.id.et_search);
        btnSearch = findViewById(R.id.btn_search);
        tvStatus = findViewById(R.id.tv_status);
        tvCount = findViewById(R.id.tv_count);
        btnLogin = findViewById(R.id.btn_login);
        tvEmpty = findViewById(R.id.tv_empty);
        listSearch = findViewById(R.id.list_search);
        listRecords = findViewById(R.id.list_records);
        emptySearch = findViewById(R.id.empty_search);
        emptyRecords = findViewById(R.id.empty_records);
        tvRecordsStat = findViewById(R.id.tv_records_stat);
        settingsContainer = findViewById(R.id.settings_container);
        hsHistory = findViewById(R.id.hs_history);
        historyContainer = findViewById(R.id.history_container);
        tabTitle = findViewById(R.id.tab_title);
        webPanel = findViewById(R.id.web_panel);
        btnWeb = findViewById(R.id.btn_web);
        tvWebHint = findViewById(R.id.tv_web_hint);
        tabAuthor = findViewById(R.id.tab_author);
        tabAid = findViewById(R.id.tab_aid);

        searchAdapter = new SearchAdapter(this);
        listSearch.setAdapter(searchAdapter);
        recordAdapter = new RecordAdapter(this);
        recordAdapter.setOnRetry(new RecordAdapter.OnRetry() {
            @Override
            public void onRetry(DownloadRecord r) {
                RecordActions.retryFailed(MainActivity.this, r, new Runnable() {
                    @Override
                    public void run() {
                        refreshRecords();
                    }
                });
            }
        });
        listRecords.setAdapter(recordAdapter);
    }

    // ------------------------------------------------------------------ 导航

    private void setupNav() {
        findViewById(R.id.nav_search).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(0);
            }
        });
        findViewById(R.id.nav_records).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(1);
            }
        });
        findViewById(R.id.nav_settings).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(2);
            }
        });
        switchTab(0);
    }

    private void switchTab(int idx) {
        tab = idx;
        pageSearch.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        pageRecords.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        pageSettings.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);

        int active = 0xFF1C1B18;
        int inactive = 0xFFB5AFA0;
        ImageView si = findViewById(R.id.nav_search_icon);
        ImageView ri = findViewById(R.id.nav_records_icon);
        ImageView ti = findViewById(R.id.nav_settings_icon);
        TextView st = findViewById(R.id.nav_search_text);
        TextView rt = findViewById(R.id.nav_records_text);
        TextView tt = findViewById(R.id.nav_settings_text);
        Ui.tint(si, idx == 0 ? active : inactive);
        Ui.tint(ri, idx == 1 ? active : inactive);
        Ui.tint(ti, idx == 2 ? active : inactive);
        st.setTextColor(idx == 0 ? active : inactive);
        rt.setTextColor(idx == 1 ? active : inactive);
        tt.setTextColor(idx == 2 ? active : inactive);

        if (idx == 1) refreshRecords();
        if (idx == 2) buildSettings();
    }

    // ------------------------------------------------------------------ 搜索

    private void setupSearch() {
        btnSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSearch();
            }
        });
        etSearch.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    doSearch();
                    return true;
                }
                return false;
            }
        });
        listSearch.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Book b = searchAdapter.getItem(position);
                Intent i = new Intent(MainActivity.this, BookActivity.class);
                i.putExtra("url", b.url);
                i.putExtra("title", b.title);
                startActivity(i);
            }
        });
        View.OnClickListener modeClick = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int id = v.getId();
                searchMode = id == R.id.tab_author ? Wenku8Client.MODE_AUTHOR
                        : id == R.id.tab_aid ? Wenku8Client.MODE_AID : Wenku8Client.MODE_TITLE;
                App.prefs.setSearchMode(searchMode);
                refreshModeTabs();
                etSearch.setHint(searchMode == Wenku8Client.MODE_AUTHOR ? "输入作者名，回车搜索"
                        : searchMode == Wenku8Client.MODE_AID ? "输入书籍编号（如 1）或书籍链接"
                        : "输入书名或作者，回车搜索");
            }
        };
        tabTitle.setOnClickListener(modeClick);
        tabAuthor.setOnClickListener(modeClick);
        tabAid.setOnClickListener(modeClick);

        btnWeb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (webSearch == null || webSearch.view() == null) {
                    Ui.toast(MainActivity.this, "先搜索一次，网页会开在这里");
                    return;
                }
                openWebPanel(!webVisible);
            }
        });
        tvWebHint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openWebPanel(!webVisible);
            }
        });
        findViewById(R.id.btn_web_reload).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (webSearch != null) {
                    webSearch.reload();
                    openWebPanel(true);
                }
            }
        });
        findViewById(R.id.btn_web_close).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openWebPanel(false);
            }
        });

        btnLogin.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Wenku8Client.hasCookie()) {
                    showAccountDialog();
                } else {
                    startActivityForResult(new Intent(MainActivity.this, LoginActivity.class), REQ_LOGIN);
                }
            }
        });
    }

    private void doSearch() {
        final String kw = etSearch.getText().toString().trim();
        if (kw.length() == 0) {
            Ui.toast(this, "请输入书名或作者关键词");
            return;
        }
        if (searching) {
            Ui.toast(this, "正在检索，请稍候");
            return;
        }
        pendingKw = kw;
        Ui.hideKeyboard(this);
        emptySearch.setVisibility(View.GONE);
        searchAdapter.setData(null);
        tvCount.setText("0 本");
        btnWeb.setVisibility(View.VISIBLE);

        // 编号 / 链接：本地直达，不需要搜索
        boolean direct = searchMode == Wenku8Client.MODE_AID
                || kw.toLowerCase().startsWith("http://")
                || kw.toLowerCase().startsWith("https://");
        if (direct) {
            openWebPanel(false);
            searching = true;
            tvStatus.setText("正在打开「" + kw + "」…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String error = null;
                    List<Book> result = null;
                    try {
                        if (!siteReady) {
                            try {
                                Wenku8Client.detectSite();
                            } catch (Exception ignored) {
                            }
                            siteReady = true;
                        }
                        result = Wenku8Client.search(kw, searchMode);
                    } catch (Exception e) {
                        error = e.getMessage();
                    }
                    final List<Book> books = result;
                    final String err = error;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            searching = false;
                            if (books != null && !books.isEmpty()) {
                                showSearchResult(books);
                            } else {
                                showSearchEmpty(kw, err);
                            }
                        }
                    });
                }
            }).start();
            return;
        }

        // 书名 / 作者：交给内嵌浏览器（能过 Cloudflare，且带网页登录态）
        searching = true;
        openWebPanel(true);
        tvStatus.setText("正在检索「" + kw + "」…");
        tvWebHint.setText("正在打开搜索页…");
        ensureWebSearch();
        webSearch.search(kw, searchMode == Wenku8Client.MODE_AUTHOR);
    }

    private void ensureWebSearch() {
        if (webSearch != null) return;
        webSearch = new WebSearch(this, findViewById(R.id.web_slot), new WebSearch.Callback() {
            @Override
            public void onStatus(String msg) {
                tvStatus.setText(msg);
                tvWebHint.setText(msg);
            }

            @Override
            public void onResults(List<Book> books) {
                searching = false;
                tvWebHint.setText("已解析 " + books.size() + " 本 · 也可以直接在网页里点书");
                showSearchResult(books);
                openWebPanel(false);
            }

            @Override
            public void onLoginRequired() {
                searching = false;
                // 保持网页面板展开：用户可以直接在页面里登录，登录后会自动继续
                openWebPanel(true);
                tvStatus.setText("需要登录 · 可在上方网页里登录，登录后会自动继续");
                showLoginDialog();
            }

            @Override
            public void onEmpty() {
                searching = false;
                searchAdapter.setData(null);
                tvCount.setText("0 本");
                tvStatus.setText("没有找到「" + pendingKw + "」");
                tvEmpty.setText("页面里没有出现相关作品\n\n"
                        + "· 可以直接在网页里手动搜索\n"
                        + "· 书名没结果就换作者、或改用编号\n"
                        + "· 简繁译名不同也会搜不到");
                emptySearch.setVisibility(View.VISIBLE);
                openWebPanel(true);
            }

            @Override
            public void onFailed(String msg) {
                searching = false;
                tvStatus.setText(msg);
                tvEmpty.setText(msg + "\n\n可以直接在网页里操作，或换个关键词再试。");
                emptySearch.setVisibility(View.VISIBLE);
                openWebPanel(true);
            }

            @Override
            public void onBookLink(String url) {
                searching = false;
                openWebPanel(false);
                Intent i = new Intent(MainActivity.this, BookActivity.class);
                i.putExtra("url", url);
                i.putExtra("title", "");
                startActivity(i);
            }
        });
    }

    /** 网页视图和原生列表互换；网页视图里也能直接点书 */
    private void openWebPanel(boolean show) {
        webVisible = show;
        if (webPanel != null) webPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (btnWeb != null) btnWeb.setText(show ? "列表" : "网页");
    }

    private void showLoginDialog() {
        tvStatus.setText("搜索需要登录（网页版要求登录后才能检索）");
        tvEmpty.setText("搜索需要登录\n\n点下面的按钮登录一次，登录态会一直保留。");
        emptySearch.setVisibility(View.VISIBLE);
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("需要登录")
                .setMessage("wenku8 的搜索和正文都要求登录账号。\n登录页有验证码，直接在内置浏览器里输入即可。")
                .setNegativeButton("稍后", null)
                .setPositiveButton("去登录", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        startActivityForResult(new Intent(MainActivity.this,
                                LoginActivity.class), REQ_LOGIN);
                    }
                })
                .show();
    }

    @Override
    protected void onDestroy() {
        Browser.detach(browserSlot);
        uiHandler.removeCallbacksAndMessages(null);
        if (webSearch != null) {
            webSearch.destroy();
            webSearch = null;
        }
        super.onDestroy();
    }

    private void bindModeTabs() {
        refreshModeTabs();
        if (etSearch != null) {
            etSearch.setHint(searchMode == Wenku8Client.MODE_AUTHOR ? "输入作者名，回车搜索"
                    : searchMode == Wenku8Client.MODE_AID ? "输入书籍编号（如 1）或书籍链接"
                    : "输入书名或作者，回车搜索");
        }
    }

    private void refreshModeTabs() {
        TextView[] tabs = {tabTitle, tabAuthor, tabAid};
        int[] modes = {Wenku8Client.MODE_TITLE, Wenku8Client.MODE_AUTHOR, Wenku8Client.MODE_AID};
        for (int i = 0; i < tabs.length; i++) {
            TextView t = tabs[i];
            if (t == null) continue;
            boolean on = modes[i] == searchMode;
            t.setBackgroundResource(on ? R.drawable.bg_pill_ink : R.drawable.bg_tag);
            t.setTextColor(getResources().getColor(on ? R.color.white : R.color.sub));
        }
    }

    private void buildHistory() {
        if (historyContainer == null) return;
        historyContainer.removeAllViews();
        List<String> items = historyItems();
        if (items.isEmpty()) {
            hsHistory.setVisibility(View.GONE);
            return;
        }
        hsHistory.setVisibility(View.VISIBLE);
        for (final String kw : items) {
            TextView chip = new TextView(this);
            chip.setText(kw);
            chip.setTextSize(11);
            chip.setTextColor(getResources().getColor(R.color.sub));
            chip.setBackgroundResource(R.drawable.bg_tag);
            int ph = Ui.dp(this, 9), pv = Ui.dp(this, 4);
            chip.setPadding(ph, pv, ph, pv);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Ui.dp(this, 6);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    etSearch.setText(kw);
                    etSearch.setSelection(kw.length());
                    doSearch();
                }
            });
            historyContainer.addView(chip);
        }
    }

    private List<String> historyItems() {
        List<String> items = new ArrayList<>();
        String raw = App.prefs.getHistory();
        if (raw == null || raw.length() == 0) return items;
        for (String s : raw.split("\\|\\|\\|")) {
            if (s.trim().length() > 0) items.add(s.trim());
        }
        return items;
    }

    private void addHistory(String kw) {
        if (kw == null) return;
        kw = kw.trim();
        if (kw.length() == 0) return;
        List<String> items = new ArrayList<>();
        for (String s : historyItems()) {
            if (!s.equals(kw)) items.add(s);
        }
        items.add(0, kw.replace("|||", " "));
        while (items.size() > 8) items.remove(items.size() - 1);
        StringBuilder sb = new StringBuilder();
        for (String s : items) {
            if (sb.length() > 0) sb.append("|||");
            sb.append(s);
        }
        App.prefs.setHistory(sb.toString());
        buildHistory();
    }

    private void showSearchResult(List<Book> books) {
        addHistory(pendingKw);
        searchAdapter.setData(books);
        tvCount.setText(books.size() + " 本");
        tvStatus.setText("关键词「" + pendingKw + "」· 点击任意结果查看目录");
        emptySearch.setVisibility(View.GONE);
    }

    private void showSearchEmpty(String kw, String err) {
        searchAdapter.setData(null);
        tvCount.setText("0 本");
        emptySearch.setVisibility(View.VISIBLE);
        if (err != null) {
            tvStatus.setText("搜索失败：" + err);
            tvEmpty.setText("没有拿到结果\n" + err);
            if (err.contains("登录")) {
                new AlertDialog.Builder(this, R.style.DialogTheme)
                        .setTitle("需要登录")
                        .setMessage(err + "\n\nwenku8 的搜索和正文都要求登录账号。")
                        .setNegativeButton("稍后", null)
                        .setPositiveButton("去登录", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which) {
                                startActivityForResult(new Intent(MainActivity.this,
                                        LoginActivity.class), REQ_LOGIN);
                            }
                        })
                        .show();
            }
            return;
        }
        tvStatus.setText("没有找到「" + kw + "」");
        tvEmpty.setText("没有找到相关作品\n\n试试：\n· 只输入书名的一部分\n· 换成简体或繁体\n· 直接输入书籍编号（如 1）或书籍链接");
    }

    private void startSiteDetection() {
        tvStatus.setText("正在检测可用线路…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Wenku8Client.detectSite();
                    siteReady = true;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            updateStatusLine();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            tvStatus.setText("线路不可达：" + e.getMessage());
                        }
                    });
                }
            }
        }).start();
    }

    private void updateStatusLine() {
        String s = "线路 " + Wenku8Client.hostLabel();
        s += Wenku8Client.hasCookie() ? " · 已登录" : " · 未登录（搜索与下载都需要登录）";
        tvStatus.setText(s);
        btnLogin.setText(Wenku8Client.hasCookie() ? "账号" : "登录");
    }

    // ------------------------------------------------------------------ 记录

    private void setupRecords() {
        listRecords.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                showRecordMenu(recordAdapter.getItem(position));
            }
        });
        findViewById(R.id.nav_records).setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                confirmClearRecords();
                return true;
            }
        });
    }

    private void refreshRecords() {
        List<DownloadRecord> list = Records.all(this);
        recordAdapter.setData(list);
        int done = 0;
        for (DownloadRecord r : list) {
            if (DownloadRecord.DONE.equals(r.status)) done++;
        }
        tvRecordsStat.setText(done + " / " + list.size() + " 本");
        emptyRecords.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void showRecordMenu(final DownloadRecord r) {
        RecordActions.showMenu(this, r, new Runnable() {
            @Override
            public void run() {
                refreshRecords();
            }
        });
    }

    private void openRecord(DownloadRecord r) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse(r.fileUri), "text/plain");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Exception e) {
            Ui.toast(this, "没有找到能打开 TXT 的应用");
        }
    }

    private void confirmClearRecords() {
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("清空下载记录")
                .setMessage("只清除记录列表，已经下载的 TXT 文件不会被删除。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        Records.clearFinished(MainActivity.this);
                        refreshRecords();
                    }
                })
                .show();
    }

    // ------------------------------------------------------------------ 设置

    private void buildSettings() {
        settingsContainer.removeAllViews();
        addSetting("站点域名", "wenku8 的访问地址，可填镜像", Wenku8Client.hostLabel(),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showSiteDialog();
                    }
                });
        addSetting("保存目录", "下载的 TXT 会存到这个文件夹", App.prefs.getDirName(),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        pickDir();
                    }
                });
        addSetting("下载格式", App.prefs.isEpub()
                        ? "EPUB 电子书，带目录和封面，单文件"
                        : "TXT 纯文本，可直接用任意阅读器打开",
                App.prefs.isEpub() ? "EPUB" : "TXT", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        App.prefs.setFormat(App.prefs.isEpub() ? 0 : 1);
                        buildSettings();
                    }
                });
        addSetting("合并为单个 TXT", App.prefs.isEpub()
                        ? "当前是 EPUB 模式，固定为单文件"
                        : "关闭后每章保存为一个文件",
                App.prefs.isEpub() ? "—" : (App.prefs.isMerge() ? "开启" : "关闭"),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (App.prefs.isEpub()) {
                            Ui.toast(MainActivity.this, "EPUB 模式固定单文件；要分章保存请先切回 TXT");
                            return;
                        }
                        App.prefs.setMerge(!App.prefs.isMerge());
                        buildSettings();
                    }
                });
        addSetting("章节间隔", "太快可能被站点限制或封禁",
                App.prefs.getInterval() + " 毫秒", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showIntervalDialog();
                    }
                });
        addSetting("账号", "登录后才能抓取正文", Wenku8Client.hasCookie() ? "已登录" : "未登录",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (Wenku8Client.hasCookie()) showAccountDialog();
                        else startActivityForResult(new Intent(MainActivity.this, LoginActivity.class), REQ_LOGIN);
                    }
                });
        addSetting("重新检测线路", "自动在候选域名中寻找可用站点", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startSiteDetection();
            }
        });
        addSetting("清空下载记录", "不删除已下载的文件", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClearRecords();
            }
        });
    }

    private void addSetting(String title, String subtitle, String value, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackgroundResource(R.drawable.bg_setting_row);
        row.setPadding(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setOnClickListener(l);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        left.setLayoutParams(lp);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(14);
        t.setTextColor(0xFF1C1B18);
        left.addView(t);

        if (subtitle != null && subtitle.length() > 0) {
            TextView s = new TextView(this);
            s.setText(subtitle);
            s.setTextSize(10);
            s.setTextColor(0xFF8A8478);
            s.setPadding(0, Ui.dp(this, 3), 0, 0);
            left.addView(s);
        }
        row.addView(left);

        TextView v = new TextView(this);
        v.setText(value == null ? "" : value);
        v.setTextSize(12);
        v.setTextColor(0xFF7A4F2B);
        v.setMaxEms(12);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        row.addView(v);

        ImageView arrow = new ImageView(this);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(Ui.dp(this, 16), Ui.dp(this, 16));
        ap.leftMargin = Ui.dp(this, 4);
        arrow.setLayoutParams(ap);
        arrow.setImageResource(R.drawable.ic_arrow);
        arrow.setColorFilter(0xFFB5AFA0);
        row.addView(arrow);

        View line = new View(this);
        line.setBackgroundColor(0xFFEFEBE0);
        line.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 0.7f))));
        line.setMinimumHeight(1);

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(row);
        wrap.addView(line);
        settingsContainer.addView(wrap);
    }

    private void showSiteDialog() {
        final EditText input = new EditText(this);
        input.setText(App.prefs.getSite());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        input.setTextSize(13);
        int p = Ui.dp(this, 16);
        input.setPadding(p, p, p, p);

        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("站点域名")
                .setMessage("默认 https://www.wenku8.com，如无法访问可填镜像地址")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存并检测", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        String s = input.getText().toString().trim();
                        if (s.length() == 0) return;
                        App.prefs.setSite(Wenku8Client.normalize(s));
                        siteReady = false;
                        buildSettings();
                        startSiteDetection();
                    }
                })
                .show();
    }

    private void showIntervalDialog() {
        final int[] values = {0, 300, 800, 1500};
        final String[] labels = {"不等待（最快，易被限制）", "300 毫秒（推荐）", "800 毫秒（保守）", "1500 毫秒（最安全）"};
        int checked = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == App.prefs.getInterval()) checked = i;
        }
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("章节间隔")
                .setSingleChoiceItems(labels, checked, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        App.prefs.setInterval(values[which]);
                        d.dismiss();
                        buildSettings();
                    }
                })
                .show();
    }

    private void showAccountDialog() {
        String user = App.prefs.getUser();
        String name = user == null || user.length() == 0 ? "wenku8 账号" : user;
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle(name)
                .setMessage("当前状态：已登录\n\n登录有效期已设为一年并保存在本机，重启应用或过几天都不会掉登录。\n\n"
                        + "Cookie 仅保存在本机，用于抓取你已购买/有权限阅读的章节。")
                .setNegativeButton("关闭", null)
                .setNeutralButton("切换账号", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        startActivityForResult(new Intent(MainActivity.this, LoginActivity.class), REQ_LOGIN);
                    }
                })
                .setPositiveButton("退出登录", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        // 本地和浏览器里的 cookie 一起清，否则下次启动又被恢复回来
                        Session.clear();
                        updateStatusLine();
                        buildSettings();
                        Ui.toast(MainActivity.this, "已退出登录");
                    }
                })
                .show();
    }

    private void pickDir() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ_DIR);
        } catch (Exception e) {
            Ui.toast(this, "当前系统不支持目录选择");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_DIR && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            String name = Store.dirDisplayName(this, uri);
            App.prefs.setDir(uri.toString(), name);
            buildSettings();
            Ui.toast(this, "保存目录：" + name);
        } else if (requestCode == REQ_LOGIN) {
            updateStatusLine();
            buildSettings();
            if (etSearch.getText().toString().trim().length() > 0) {
                doSearch();
            }
        }
    }

    // ------------------------------------------------------------------ 生命周期

    @Override
    protected void onResume() {
        super.onResume();
        Browser.attach(browserSlot);
        Session.restore();
        updateStatusLine();
        refreshRecords();
        IntentFilter f = new IntentFilter(DownloadService.ACTION_UPDATE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(updateReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(updateReceiver, f);
        }
    }

    @Override
    protected void onPause() {
        try {
            unregisterReceiver(updateReceiver);
        } catch (Exception ignored) {
        }
        // 离开界面时把登录态落盘，顺便续期
        try {
            Session.snapshot();
        } catch (Throwable ignored) {
        }
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (tab == 0 && webVisible) {
            openWebPanel(false);
            return;
        }
        if (tab != 0) {
            switchTab(0);
            return;
        }
        super.onBackPressed();
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }
}
