package com.wenku8.reader.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;

import com.wenku8.reader.App;
import com.wenku8.reader.R;
import com.wenku8.reader.dl.DownloadService;
import com.wenku8.reader.model.Book;
import com.wenku8.reader.model.Chapter;
import com.wenku8.reader.model.DownloadTask;
import com.wenku8.reader.model.Volume;
import com.wenku8.reader.net.Wenku8Client;
import com.wenku8.reader.util.Browser;
import com.wenku8.reader.util.Html;
import com.wenku8.reader.util.ImageLoader;
import com.wenku8.reader.util.Store;

import java.util.ArrayList;
import java.util.List;

public class BookActivity extends Activity {

    private static final int REQ_DIR = 2001;
    private static final int REQ_LOGIN = 2002;

    private String bookUrl;
    private ViewGroup browserSlot;
    private boolean webTried = false;
    private String pendingTitle;
    private Book book;
    private boolean pendingDownload = false;

    private final List<Object> rows = new ArrayList<>();

    private TextView tvBarTitle, tvBookTitle, tvBookAuthor, tvBookMeta, tvIntro,
            tvChapterTotal, tvSelected, tvDir, tvCoverInitial, btnSelectAll, btnDownload;
    private ImageView imgCover;
    private ListView list;
    private ChapterAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_book);
        browserSlot = findViewById(R.id.browser_slot);
        Browser.attach(browserSlot);

        bookUrl = getIntent().getStringExtra("url");
        pendingTitle = getIntent().getStringExtra("title");

        bind();
        adapter = new ChapterAdapter();
        list.setAdapter(adapter);

        tvBarTitle.setText(pendingTitle == null ? "" : pendingTitle);
        tvBookTitle.setText(pendingTitle == null ? "" : pendingTitle);
        tvChapterTotal.setText("加载中…");
        tvDir.setText(App.prefs.getDirName());
        updateSelection();

        load();
    }

    private void bind() {
        tvBarTitle = findViewById(R.id.tv_bar_title);
        tvBookTitle = findViewById(R.id.tv_book_title);
        tvBookAuthor = findViewById(R.id.tv_book_author);
        tvBookMeta = findViewById(R.id.tv_book_meta);
        tvIntro = findViewById(R.id.tv_intro);
        tvChapterTotal = findViewById(R.id.tv_chapter_total);
        tvSelected = findViewById(R.id.tv_selected);
        tvDir = findViewById(R.id.tv_dir);
        tvCoverInitial = findViewById(R.id.tv_cover_initial);
        imgCover = findViewById(R.id.img_cover);
        btnSelectAll = findViewById(R.id.btn_select_all);
        btnDownload = findViewById(R.id.btn_download);
        list = findViewById(R.id.list_chapters);

        findViewById(R.id.btn_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.btn_dir).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickDir();
            }
        });
        btnSelectAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (book == null) return;
                boolean all = book.selectedCount() == book.chapterCount();
                book.selectAll(!all);
                adapter.notifyDataSetChanged();
                updateSelection();
            }
        });
        btnDownload.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startDownloadFlow();
            }
        });
        tvIntro.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (tvIntro.getMaxLines() == 3) {
                    tvIntro.setMaxLines(20);
                } else {
                    tvIntro.setMaxLines(3);
                }
            }
        });
    }

    private void load() {
        tvChapterTotal.setText("正在加载目录…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final Book b = Wenku8Client.loadBook(bookUrl);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            bindBook(b);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            onLoadFailed(String.valueOf(e.getMessage()));
                        }
                    });
                }
            }
        }).start();
    }

    /**
     * 直连失败（常见是站点对客户端返回 403 / 502）时，改用浏览器内核加载同一页。
     * 浏览器能通过站点的人机校验，拿到渲染后的 DOM 再交给原解析器。
     */
    private void onLoadFailed(String msg) {
        if (!webTried) {
            webTried = true;
            tvChapterTotal.setText("直连失败，正在用浏览器打开…");
            fetchViaWeb(bookUrl, msg);
            return;
        }
        showLoadError(msg);
    }

    private void fetchViaWeb(final String url, final String lastMsg) {
        HtmlFetcher.fetch(this, url, new HtmlFetcher.Callback() {
            @Override
            public void onHtml(final String html, final String pageUrl) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        Book b = Wenku8Client.parseLoadedPage(html, pageUrl);
                        if (b.chapterCount() == 0) {
                            final String idx = Wenku8Client.indexUrlIn(html, pageUrl);
                            if (idx != null) {
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        fetchIndexViaWeb(idx, lastMsg);
                                    }
                                });
                                return;
                            }
                        }
                        final Book fb = b;
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (fb.chapterCount() > 0) bindBook(fb);
                                else showLoadError(lastMsg + "\n\n浏览器也解析不到章节，站点可能改版了。");
                            }
                        });
                    }
                }).start();
            }

            @Override
            public void onFail(String m) {
                showLoadError(lastMsg + "\n\n浏览器打开也失败：" + m);
            }
        });
    }

    private void fetchIndexViaWeb(String indexUrl, final String lastMsg) {
        tvChapterTotal.setText("正在用浏览器读取目录…");
        HtmlFetcher.fetch(this, indexUrl, new HtmlFetcher.Callback() {
            @Override
            public void onHtml(final String html, final String pageUrl) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final Book b = Wenku8Client.parseLoadedPage(html, pageUrl);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (b.chapterCount() > 0) bindBook(b);
                                else showLoadError(lastMsg + "\n\n浏览器也解析不到章节，站点可能改版了。");
                            }
                        });
                    }
                }).start();
            }

            @Override
            public void onFail(String m) {
                showLoadError(lastMsg + "\n\n" + m);
            }
        });
    }

    private void showLoadError(String msg) {
        tvChapterTotal.setText("加载失败");
        AlertDialog.Builder b = new AlertDialog.Builder(BookActivity.this, R.style.DialogTheme)
                .setTitle("目录加载失败")
                .setMessage(msg)
                .setNegativeButton("返回", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        finish();
                    }
                })
                .setPositiveButton("重试", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        webTried = false;
                        load();
                    }
                });
        if (msg.contains("登录")) {
            b.setNeutralButton("去登录", new android.content.DialogInterface.OnClickListener() {
                @Override
                public void onClick(android.content.DialogInterface d, int which) {
                    startActivityForResult(new Intent(BookActivity.this,
                            LoginActivity.class), REQ_LOGIN);
                }
            });
        }
        b.show();
    }

    private void bindBook(Book b) {
        book = b;
        String title = b.title != null && b.title.length() > 0 ? b.title : pendingTitle;
        tvBarTitle.setText(title);
        tvBookTitle.setText(title);
        tvBookAuthor.setText(b.author == null || b.author.length() == 0 ? "作者未知" : "作者：" + b.author);

        StringBuilder meta = new StringBuilder();
        if (b.status != null && b.status.length() > 0) meta.append(b.status);
        if (meta.length() > 0) meta.append(" · ");
        meta.append(b.chapterCount()).append(" 章");
        if (b.volumes.size() > 0) meta.append(" · ").append(b.volumes.size()).append(" 卷");
        tvBookMeta.setText(meta.toString());

        tvIntro.setText(b.intro == null || b.intro.length() == 0 ? "暂无简介" : b.intro);
        tvChapterTotal.setText("共 " + b.chapterCount() + " 章");

        int color = ImageLoader.fallback(title);
        tvCoverInitial.setText(b.initial());
        tvCoverInitial.setBackground(Ui.roundRect(color, 5, this));
        if (b.cover != null && b.cover.length() > 0) {
            ImageLoader.load(imgCover, b.cover, color);
        }

        rows.clear();
        int seq = 0;
        for (Volume v : b.volumes) {
            rows.add(v);
            for (Chapter c : v.chapters) {
                c.index = seq++;
                rows.add(c);
            }
        }
        adapter.notifyDataSetChanged();
        updateSelection();

        if (b.chapterCount() == 0) {
            Ui.toast(this, "没有解析到章节，可能需要登录或页面结构有变化");
        }
    }

    private void updateSelection() {
        if (book == null) {
            tvSelected.setText("已选 0 章");
            btnDownload.setEnabled(false);
            return;
        }
        int n = book.selectedCount();
        tvSelected.setText("已选 " + n + " / " + book.chapterCount() + " 章");
        btnDownload.setEnabled(n > 0);
        btnDownload.setText(App.prefs.isEpub() ? "打包 EPUB · " + n + " 章" : "开始下载 · " + n + " 章");
        boolean all = n == book.chapterCount() && n > 0;
        btnSelectAll.setText(all ? "取消全选" : "全选");
    }

    // ------------------------------------------------------------------ 下载

    private void startDownloadFlow() {
        if (book == null) return;
        if (book.selectedCount() == 0) {
            Ui.toast(this, "请先选择要下载的章节");
            return;
        }
        if (!Wenku8Client.hasCookie()) {
            new AlertDialog.Builder(this, R.style.DialogTheme)
                    .setTitle("需要登录")
                    .setMessage("wenku8 的正文需要登录后才能阅读。请先登录你的账号，登录信息只保存在本机。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("去登录", new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int which) {
                            startActivityForResult(new Intent(BookActivity.this, LoginActivity.class), REQ_LOGIN);
                        }
                    })
                    .show();
            return;
        }
        if (App.prefs.getDirUri() == null || App.prefs.getDirUri().length() == 0) {
            pendingDownload = true;
            Ui.toast(this, "先选择一个保存目录");
            pickDir();
            return;
        }
        doDownload();
    }

    private void doDownload() {
        try {
            List<Chapter> selected = book.selectedChapters();
            if (selected.isEmpty()) {
                Ui.toast(this, "请先选择章节");
                return;
            }
            DownloadTask task = new DownloadTask();
            task.id = "dl_" + System.currentTimeMillis();
            task.title = book.title;
            task.author = book.author;
            task.bookUrl = book.url;
            task.cover = book.cover;
            task.dir = App.prefs.getDirUri();
            task.merge = App.prefs.isMerge();
            task.epub = App.prefs.isEpub();
            task.totalAll = selected.size();
            int seq = 0;
            for (Chapter c : selected) {
                // 章节在整本书里的序号，分章模式下用来保持 0001_xxx 的编号稳定
                Chapter copy = new Chapter(c.title, c.url, c.index > 0 ? c.index : seq);
                task.chapters.add(copy);
                seq++;
            }

            Intent i = new Intent(this, DownloadService.class);
            i.setAction(DownloadService.ACTION_START);
            i.putExtra(DownloadService.EXTRA_TASK, task.toJson().toString());
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(i);
            } else {
                startService(i);
            }
            Ui.toast(this, "已开始" + (task.epub ? "打包 EPUB" : "下载") + "，共 "
                    + selected.size() + " 章，进度见「记录」页");
        } catch (Exception e) {
            Ui.toast(this, "启动下载失败：" + e.getMessage());
        }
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
            tvDir.setText(name);
            if (pendingDownload) {
                pendingDownload = false;
                doDownload();
            }
        } else if (requestCode == REQ_LOGIN && resultCode == RESULT_OK) {
            if (pendingDownload) {
                pendingDownload = false;
                startDownloadFlow();
            }
        }
    }

    // ------------------------------------------------------------------ 适配器

    private class ChapterAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position) instanceof Volume ? 0 : 1;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Object item = rows.get(position);
            LayoutInflater inf = LayoutInflater.from(BookActivity.this);
            if (item instanceof Volume) {
                final Volume v = (Volume) item;
                View view = convertView;
                if (view == null || !(view.getTag() instanceof VolumeHolder)) {
                    view = inf.inflate(R.layout.item_volume, parent, false);
                    view.setTag(new VolumeHolder());
                }
                TextView name = view.findViewById(R.id.tv_volume);
                TextView count = view.findViewById(R.id.tv_volume_count);
                TextView all = view.findViewById(R.id.btn_volume_all);
                name.setText(v.title);
                count.setText(v.chapters.size() + " 章");
                all.setText(v.allSelected() ? "取消" : "全选");
                View.OnClickListener toggle = new View.OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        boolean target = !v.allSelected();
                        for (Chapter c : v.chapters) c.selected = target;
                        notifyDataSetChanged();
                        updateSelection();
                    }
                };
                view.setOnClickListener(toggle);
                all.setOnClickListener(toggle);
                return view;
            }

            final Chapter c = (Chapter) item;
            ChapterHolder h;
            View view = convertView;
            if (view == null || !(view.getTag() instanceof ChapterHolder)) {
                view = inf.inflate(R.layout.item_chapter, parent, false);
                h = new ChapterHolder();
                h.cb = view.findViewById(R.id.cb_chapter);
                h.title = view.findViewById(R.id.tv_chapter);
                h.badge = view.findViewById(R.id.tv_badge);
                view.setTag(h);
            } else {
                h = (ChapterHolder) view.getTag();
            }
            h.title.setText(c.title);
            h.cb.setChecked(c.selected);
            h.badge.setVisibility(View.GONE);

            View.OnClickListener toggle = new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    c.selected = !c.selected;
                    notifyDataSetChanged();
                    updateSelection();
                }
            };
            view.setOnClickListener(toggle);
            h.cb.setOnClickListener(toggle);
            return view;
        }
    }

    private static class VolumeHolder {
    }

    private static class ChapterHolder {
        CheckBox cb;
        TextView title;
        TextView badge;
    }

    @Override
    protected void onResume() {
        super.onResume();
        Browser.attach(browserSlot);
    }

    @Override
    protected void onDestroy() {
        Browser.detach(browserSlot);
        super.onDestroy();
    }
}
