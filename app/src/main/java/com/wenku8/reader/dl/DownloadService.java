package com.wenku8.reader.dl;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.widget.Toast;

import com.wenku8.reader.App;
import com.wenku8.reader.R;
import com.wenku8.reader.model.Chapter;
import com.wenku8.reader.model.DownloadRecord;
import com.wenku8.reader.model.DownloadTask;
import com.wenku8.reader.net.Wenku8Client;
import com.wenku8.reader.ui.DownloadsActivity;
import com.wenku8.reader.util.EpubWriter;
import com.wenku8.reader.util.Html;
import com.wenku8.reader.util.Http;
import com.wenku8.reader.util.Records;
import com.wenku8.reader.util.Store;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 前台服务：逐章抓取正文，按用户选择的格式写入 SAF 目录。
 *
 * <p>两种保存方式：
 * <ul>
 *   <li>TXT：合并成一个文件，或每章一个文件</li>
 *   <li>EPUB：章节先落到本地缓存，全部下完打包成一个 .epub（带目录和封面）</li>
 * </ul>
 *
 * <p>失败章节会连同失败原因一起写进记录；「记录」页可以只补下这些章节。
 * EPUB 重试时用缓存里的旧章节 + 新补的章节重新打包，不会重下已经完成的章。
 */
public class DownloadService extends Service {

    public static final String ACTION_START = "com.wenku8.reader.dl.START";
    public static final String ACTION_CANCEL = "com.wenku8.reader.dl.CANCEL";
    public static final String EXTRA_TASK = "task";
    public static final String ACTION_UPDATE = "com.wenku8.reader.dl.UPDATE";

    private static final String CHANNEL_ID = "download";
    private static final int NOTIF_ID = 1001;
    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private final Handler main = new Handler(Looper.getMainLooper());
    private NotificationManager nm;
    private volatile boolean canceled = false;
    private volatile boolean running = false;
    private volatile String currentId = "";
    private PowerManager.WakeLock wakeLock;

    @Override
    public void onCreate() {
        super.onCreate();
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_CANCEL.equals(intent.getAction())) {
            canceled = true;
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }

        String json = intent.getStringExtra(EXTRA_TASK);
        if (json == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) {
            // 必须先进入前台态，否则 startForegroundService 会在 5 秒后抛异常
            startForegroundCompat(buildNotification("下载任务", 0, 0, true, "已有任务进行中"));
            toast("已有下载任务正在进行，请等待完成");
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }

        final DownloadTask task = DownloadTask.parse(json);
        if (task.chapters.isEmpty()) {
            toast("下载参数无效");
            stopSelf();
            return START_NOT_STICKY;
        }

        running = true;
        canceled = false;
        currentId = task.id;
        String hint = task.epub ? "正在准备 EPUB…" : (task.retry ? "准备补下…" : "准备中…");
        startForegroundCompat(buildNotification(task.title, 0, 0, true, hint));

        acquireWakeLock();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    doDownload(task);
                } catch (Throwable t) {
                    fail(task.id, "下载失败：" + safeMsg(t));
                } finally {
                    running = false;
                    releaseWakeLock();
                    stopForegroundCompat();
                    stopSelf();
                }
            }
        }, "wenku8-download").start();

        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        canceled = true;
        super.onDestroy();
    }

    // ------------------------------------------------------------------

    private void doDownload(DownloadTask task) {
        String id = task.id;
        String title = task.title;
        String dirStr = task.dir;
        boolean merge = task.merge;
        boolean epub = task.epub;
        int totalAll = task.totalAll > 0 ? task.totalAll : task.chapters.size();
        int doneBase = Math.max(0, Math.min(task.doneBase, totalAll));
        List<Chapter> chapters = task.chapters;

        DownloadRecord rec = Records.get(this, id);
        if (rec == null) rec = new DownloadRecord();
        rec.id = id;
        rec.title = title;
        rec.author = task.author;
        rec.bookUrl = task.bookUrl;
        rec.dirUri = dirStr;
        rec.dirName = App.prefs.getDirName();
        rec.total = totalAll;
        rec.done = doneBase;
        rec.merge = merge;
        rec.epub = epub;
        if (task.cover.length() > 0) rec.cover = task.cover;
        rec.time = System.currentTimeMillis();
        rec.status = DownloadRecord.RUNNING;
        rec.message = task.retry
                ? (epub ? "正在补下 " + chapters.size() + " 章并重新打包…"
                : "正在补下 " + chapters.size() + " 章")
                : (epub ? "正在下载并打包 EPUB…" : "正在下载");

        rec.chapters = new ArrayList<>(chapters);
        rec.failed = new ArrayList<>();
        if (rec.fileUri.length() == 0 && task.appendTo.length() > 0) rec.fileUri = task.appendTo;
        if (rec.fileName.length() == 0 && task.appendName.length() > 0) rec.fileName = task.appendName;
        Records.upsert(this, rec);
        broadcast();

        if (dirStr.length() == 0) {
            fail(id, "未选择保存目录，请在书籍页选择保存位置");
            return;
        }
        Uri tree;
        try {
            tree = Uri.parse(dirStr);
            Store.rootDocUri(tree); // 校验
        } catch (Exception e) {
            fail(id, "保存目录不可用，请重新选择目录");
            return;
        }

        File cacheDir = new File(getCacheDir(), "dl");
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            fail(id, "无法创建临时目录");
            return;
        }
        File cacheFile = new File(cacheDir, (id.length() == 0 ? "book" : id) + ".txt");
        File epubDir = epub ? new File(getCacheDir(), "epub/" + safeId(id)) : null;
        if (epub) {
            if (!task.retry) deleteDir(epubDir);       // 首次下载清掉旧缓存
            if (!epubDir.exists() && !epubDir.mkdirs()) {
                fail(id, "无法创建临时目录");
                return;
            }
        }

        // 追加模式：内容要接到原 TXT 末尾，不能再写 BOM 和书头
        boolean appendMode = merge && !epub && task.retry && task.appendTo.length() > 0;
        if (merge && !epub) {
            try {
                FileOutputStream fos = new FileOutputStream(cacheFile, false);
                if (!appendMode) {
                    fos.write(BOM);
                    fos.write(buildHeader(title, task.author, totalAll).getBytes("UTF-8"));
                }
                fos.close();
            } catch (Exception e) {
                fail(id, "无法写入临时文件：" + safeMsg(e));
                return;
            }
        }

        Uri bookDir = null;
        if (!merge && !epub) {
            try {
                bookDir = Store.ensureDir(this, tree, Html.safeName(title));
            } catch (Exception e) {
                fail(id, "无法创建书籍文件夹：" + safeMsg(e));
                return;
            }
        }

        int interval = App.prefs.getInterval();
        int loginFails = 0;
        int ok = 0;
        int failed = 0;
        String lastError = "";
        String lastWriteError = "";
        List<Chapter> failedList = new ArrayList<>();
        boolean[] handled = new boolean[chapters.size()];
        String stopReason = "";

        for (int i = 0; i < chapters.size(); i++) {
            if (canceled) {
                stopReason = "已取消";
                break;
            }
            if (loginFails >= 3) {
                lastError = "登录状态已失效，任务已停止，请重新登录后再试";
                stopReason = lastError;
                break;
            }
            Chapter c = chapters.get(i);
            handled[i] = true;
            String cTitle = c.title == null || c.title.length() == 0
                    ? "第" + (c.index + 1) + "章" : c.title;
            String cUrl = c.url == null ? "" : c.url;

            Wenku8Client.ChapterPage page = null;
            String why = "";
            for (int attempt = 0; attempt < 3; attempt++) {
                if (canceled) break;
                try {
                    page = Wenku8Client.loadChapterPage(cUrl);
                    break;
                } catch (Wenku8Client.LoginRequiredException le) {
                    lastError = le.getMessage();
                    why = "需要重新登录";
                    loginFails++;
                    break;
                } catch (Exception e) {
                    lastError = safeMsg(e);
                    why = safeMsg(e);
                    sleep(1200);
                }
            }

            if (page == null) {
                failed++;
                failedList.add(failedChapter(c, cTitle, why));
            } else {
                String text = page.text;
                boolean written;
                if (epub) {
                    written = writeEpubChapter(epubDir, c.index, cTitle, text);
                    if (!written) lastWriteError = "无法写入本地缓存，存储空间可能不足";
                    // 插图只进 EPUB；下载失败不影响章节本身，打包时用占位补上
                    if (written && page.images.size() > 0) {
                        saveChapterImages(epubDir, c.index, page.images, cUrl);
                    }
                } else if (merge) {
                    written = appendToFile(cacheFile, "\n\n" + cTitle + "\n\n" + text + "\n");
                    if (!written) lastWriteError = "无法写入临时文件";
                } else {
                    written = writeChapter(tree, bookDir, c.index + 1, cTitle, text);
                    if (!written) lastWriteError = "无法写入目标目录，请检查存储权限";
                }
                if (written) {
                    ok++;
                } else {
                    failed++;
                    failedList.add(failedChapter(c, cTitle,
                            lastWriteError.length() > 0 ? lastWriteError : "写入文件失败"));
                }
            }

            rec.done = Math.min(totalAll, doneBase + ok);
            rec.status = DownloadRecord.RUNNING;
            rec.failed = new ArrayList<>(failedList);
            rec.message = "已处理 " + (i + 1) + "/" + chapters.size() + " 章"
                    + (failed > 0 ? "，失败 " + failed + " 章" : "");
            Records.upsert(this, rec);
            broadcast();
            notifyProgress(title, rec.done, totalAll, rec.message);

            if (interval > 0) sleep(interval);
        }

        // 没来得及处理的章节也算「失败」，这样重试能一次补齐
        for (int i = 0; i < chapters.size(); i++) {
            if (handled[i]) continue;
            Chapter c = chapters.get(i);
            String cTitle = c.title == null || c.title.length() == 0
                    ? "第" + (c.index + 1) + "章" : c.title;
            failedList.add(failedChapter(c, cTitle,
                    stopReason.length() > 0 ? stopReason : "未下载"));
        }

        // 落盘 / 收尾
        boolean packed = false;
        String packNote = "";
        if (epub && ok > 0) {
            try {
                int count = packEpub(task, rec);
                packed = true;
                if (count < doneBase + ok) {
                    // 缓存被系统清理过，包里会缺章，提醒用户重下整本
                    packNote = "（本地缓存已清理，只打包了 " + count + " 章）";
                }
            } catch (Exception e) {
                lastError = "打包 EPUB 失败：" + safeMsg(e);
            }
        }
        if (!epub && merge && ok > 0) {
            boolean placed = false;
            if (appendMode) {
                try {
                    appendToUri(Uri.parse(task.appendTo), cacheFile);
                    rec.fileUri = task.appendTo;
                    rec.fileName = task.appendName.length() > 0
                            ? task.appendName : Html.safeName(title) + ".txt";
                    placed = true;
                } catch (Exception e) {
                    // 部分网盘不支持追加，退回另存补章文件
                    lastError = "追加到原文件失败：" + safeMsg(e);
                }
            }
            if (!placed) {
                String fileName = task.retry ? Html.safeName(title) + "_补章.txt"
                        : Html.safeName(title) + ".txt";
                try {
                    Uri file = Store.createFile(this, tree, Store.rootDocUri(tree), "text/plain", fileName);
                    copyFile(cacheFile, file);
                    rec.fileUri = file.toString();
                    rec.fileName = fileName;
                } catch (Exception e) {
                    lastError = "写入目标目录失败：" + safeMsg(e);
                    for (Chapter c : chapters) {
                        if (!containsUrl(failedList, c.url)) {
                            failedList.add(failedChapter(c, c.title,
                                    "已下载但写入文件失败：" + safeMsg(e)));
                        }
                    }
                    ok = 0;
                }
            }
            cacheFile.delete();
        } else if (!epub && merge) {
            cacheFile.delete();
        }

        failed = failedList.size();
        rec.failed = failedList;
        rec.done = Math.min(totalAll, doneBase + ok);
        if (canceled) {
            rec.status = DownloadRecord.CANCELED;
            rec.message = "已取消（本次完成 " + ok + " 章"
                    + (failedList.size() > 0 ? "，还有 " + failedList.size() + " 章没下" : "") + "）";
        } else if (ok == 0 && failedList.size() > 0) {
            rec.status = DownloadRecord.FAILED;
            String first = failedList.get(0).title;
            rec.message = (lastError.length() > 0 ? lastError : "没有成功下载任何章节")
                    + "（首个失败：" + first + "）";
        } else if (epub && !packed) {
            // 章节下到了但文件没生成，对用户来说仍然是失败
            rec.status = DownloadRecord.FAILED;
            rec.message = lastError.length() > 0 ? lastError : "EPUB 打包失败";
        } else if (failedList.size() > 0) {
            rec.status = DownloadRecord.DONE;
            rec.message = "完成 " + ok + " 章，失败 " + failedList.size() + " 章"
                    + (epub ? "（EPUB 已生成，缺的章可重试）"
                    : (appendMode ? "（已追加到原文件）" : "")) + packNote;
        } else {
            rec.status = DownloadRecord.DONE;
            rec.message = epub
                    ? "EPUB 已生成，共 " + ok + " 章" + packNote
                    : (task.retry ? "补下完成，本次 " + ok + " 章"
                    : "全部 " + ok + " 章下载完成");
        }
        Records.upsert(this, rec);
        broadcast();
        final String toastText = rec.title + " " + rec.message;
        main.post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(getApplicationContext(), toastText, Toast.LENGTH_LONG).show();
            }
        });
    }

    // ------------------------------------------------------------------ EPUB

    /**
     * 把缓存目录里的章节打包成 epub，返回实际打进去的章节数。
     * 重试时缓存里还留着之前下好的章节，所以只补下失败的部分即可。
     */
    private int packEpub(DownloadTask task, DownloadRecord rec) throws Exception {
        File dir = new File(getCacheDir(), "epub/" + safeId(task.id));
        File[] all = dir.listFiles();
        List<File> list = new ArrayList<>();
        if (all != null) {
            for (File f : all) {
                if (f.isFile() && f.getName().endsWith(".txt")) list.add(f);
            }
        }
        Collections.sort(list, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        if (list.isEmpty()) throw new IOException("没有可打包的章节");

        List<List<File>> images = new ArrayList<>();
        for (File f : list) {
            images.add(chapterImages(dir, f.getName()));
        }

        File cover = fetchCover(task.cover, new File(dir, "cover.tmp"));
        Uri tree = Uri.parse(task.dir);
        String name = Html.safeName(task.title) + ".epub";
        Uri file = Store.createFile(this, tree, Store.rootDocUri(tree),
                "application/epub+zip", name);
        OutputStream os = Store.openWrite(this, file);
        try {
            EpubWriter.write(os, task.id, task.title, task.author, list, cover, images);
            os.flush();
        } finally {
            try {
                os.close();
            } catch (Exception ignored) {
            }
            if (cover != null) cover.delete();
        }
        rec.fileUri = file.toString();
        rec.fileName = name;
        return list.size();
    }

    /** 封面只是锦上添花，失败就不放封面 */
    private File fetchCover(String url, File dst) {
        if (url == null || url.length() == 0) return null;
        String[] tries = url.startsWith("http://")
                ? new String[]{"https://" + url.substring(7), url}
                : new String[]{url};
        for (String u : tries) {
            try {
                Http.Resp r = Http.get(u, Wenku8Client.base() + "/", 6000, 12000);
                if (r.code == 200 && r.data != null && r.data.length > 1024) {
                    FileOutputStream fos = new FileOutputStream(dst, false);
                    fos.write(r.data);
                    fos.close();
                    return dst;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /** 章节缓存文件：第一行标题，空行，然后是正文 */
    private boolean writeEpubChapter(File dir, int index, String title, String body) {
        try {
            File f = new File(dir, String.format(Locale.US, "%05d.txt", Math.max(0, index)));
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write((title + "\n\n" + body).getBytes("UTF-8"));
            fos.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 下载一章的插图，按 {章节号}_{序号}.{ext} 存到缓存。
     * 插图属于锦上添花，单张失败就跳过，不影响章节本身。
     */
    private void saveChapterImages(File dir, int index, List<String> urls, String referer) {
        File imgDir = new File(dir, "img");
        if (!imgDir.exists() && !imgDir.mkdirs()) return;
        int n = 0;
        for (String u : urls) {
            if (n >= 60) break;          // 异常页面兜底，别把整本书卡在这里
            byte[] data = fetchImage(u, referer);
            if (data == null) continue;
            String ext = imageExt(data);
            if (ext.length() == 0) continue;
            File f = new File(imgDir, String.format(Locale.US, "%05d_%02d.%s",
                    Math.max(0, index), n, ext));
            FileOutputStream fos = null;
            try {
                fos = new FileOutputStream(f);
                fos.write(data);
                n++;
            } catch (Exception ignored) {
            } finally {
                if (fos != null) try {
                    fos.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private byte[] fetchImage(String url, String referer) {
        String[] tries = url.startsWith("http://")
                ? new String[]{url, "https://" + url.substring(7)}
                : new String[]{url};
        for (String u : tries) {
            if (canceled) return null;
            try {
                Http.Resp r = Http.get(u, referer, 10000, 25000);
                if (r.code == 200 && r.data != null && r.data.length > 512
                        && r.data.length < 8 * 1024 * 1024 && imageExt(r.data).length() > 0) {
                    return r.data;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static String imageExt(byte[] d) {
        if (d == null || d.length < 4) return "";
        if ((d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8) return "jpg";
        if ((d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G') return "png";
        if (d[0] == 'G' && d[1] == 'I' && d[2] == 'F') return "gif";
        if (d.length >= 12 && d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F'
                && d[8] == 'W' && d[9] == 'E' && d[10] == 'B' && d[11] == 'P') return "webp";
        return "";
    }

    /** 某章缓存文件对应的插图（文件名前缀就是章节号） */
    private List<File> chapterImages(File dir, String chapterFile) {
        List<File> out = new ArrayList<>();
        if (chapterFile == null || chapterFile.length() < 5) return out;
        String prefix = chapterFile.substring(0, 5) + "_";
        File[] all = new File(dir, "img").listFiles();
        if (all == null) return out;
        for (File f : all) {
            if (f.isFile() && f.getName().startsWith(prefix)) out.add(f);
        }
        Collections.sort(out, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        return out;
    }

    // ------------------------------------------------------------------

    private Chapter failedChapter(Chapter src, String title, String why) {
        Chapter c = new Chapter(title, src == null ? "" : src.url, src == null ? 0 : src.index);
        c.note = why == null || why.length() == 0 ? "下载失败" : why;
        return c;
    }

    private boolean containsUrl(List<Chapter> list, String url) {
        if (url == null) return false;
        for (Chapter c : list) {
            if (url.equals(c.url)) return true;
        }
        return false;
    }

    private String buildHeader(String title, String author, int total) {
        StringBuilder sb = new StringBuilder();
        sb.append("《").append(title).append("》\n");
        if (author != null && author.length() > 0) sb.append("作者：").append(author).append("\n");
        sb.append("来源：wenku8（").append(Wenku8Client.hostLabel()).append("）\n");
        sb.append("章节数：").append(total).append("\n");
        sb.append("下载时间：").append(new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                .format(new Date())).append("\n");
        sb.append("──────────────────────────────\n");
        return sb.toString();
    }

    private boolean appendToFile(File file, String content) {
        try {
            FileOutputStream fos = new FileOutputStream(file, true);
            fos.write(content.getBytes("UTF-8"));
            fos.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 真正追加写入已存在的 TXT（"wa" 模式），不截断原有内容 */
    private void appendToUri(Uri uri, File src) throws Exception {
        OutputStream os = getContentResolver().openOutputStream(uri, "wa");
        if (os == null) throw new IOException("无法打开原文件");
        InputStream is = new FileInputStream(src);
        byte[] buf = new byte[16384];
        int n;
        try {
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
            os.flush();
        } finally {
            try {
                os.close();
            } catch (Exception ignored) {
            }
            try {
                is.close();
            } catch (Exception ignored) {
            }
        }
    }

    private boolean writeChapter(Uri tree, Uri bookDir, int index, String title, String body) {
        try {
            String name = String.format(Locale.CHINA, "%04d_%s.txt", index, Html.safeName(title));
            Uri file = Store.createFile(this, tree, bookDir, "text/plain", name);
            OutputStream os = Store.openWrite(this, file);
            os.write(BOM);
            os.write((title + "\n\n" + body + "\n").getBytes("UTF-8"));
            os.flush();
            os.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void copyFile(File src, Uri dst) throws Exception {
        InputStream is = new FileInputStream(src);
        OutputStream os = Store.openWrite(this, dst);
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) {
            os.write(buf, 0, n);
        }
        os.flush();
        os.close();
        is.close();
    }

    private void fail(String id, String msg) {
        DownloadRecord rec = Records.get(this, id);
        if (rec == null) {
            rec = new DownloadRecord();
            rec.id = id;
            rec.time = System.currentTimeMillis();
        }
        rec.status = DownloadRecord.FAILED;
        rec.message = msg;
        Records.upsert(this, rec);
        broadcast();
    }

    private static void deleteDir(File dir) {
        if (dir == null) return;
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f.isDirectory()) deleteDir(f);
                else f.delete();
            }
        }
        dir.delete();
    }

    private static String safeId(String s) {
        if (s == null) return "book";
        String r = s.replaceAll("[^A-Za-z0-9_-]", "");
        return r.length() == 0 ? "book" : r;
    }

    // ------------------------------------------------------------------ 通知

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "下载任务",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("轻小说章节下载进度");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(String title, int done, int total, boolean indeterminate,
                                           String text) {
        Intent i = new Intent(this, DownloadsActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, i, flags);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("正在下载《" + title + "》")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true);
        if (indeterminate) {
            b.setProgress(0, 0, true);
        } else {
            b.setProgress(Math.max(total, 1), done, false);
        }
        return b.build();
    }

    private void notifyProgress(String title, int done, int total, String text) {
        try {
            nm.notify(NOTIF_ID, buildNotification(title, done, total, false, text));
        } catch (Exception ignored) {
        }
    }

    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------

    private void broadcast() {
        try {
            Intent i = new Intent(ACTION_UPDATE);
            i.setPackage(getPackageName());
            sendBroadcast(i);
        } catch (Exception ignored) {
        }
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wenku8:download");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(2 * 60 * 60 * 1000L);
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {
        }
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private void toast(String msg) {
        final String m = msg;
        main.post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(getApplicationContext(), m, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private static String safeMsg(Throwable t) {
        String m = t.getMessage();
        if (m == null) m = t.getClass().getSimpleName();
        return m;
    }
}
