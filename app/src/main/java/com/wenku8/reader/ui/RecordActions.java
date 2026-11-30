package com.wenku8.reader.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;

import com.wenku8.reader.R;
import com.wenku8.reader.dl.DownloadService;
import com.wenku8.reader.model.Chapter;
import com.wenku8.reader.model.DownloadRecord;
import com.wenku8.reader.model.DownloadTask;
import com.wenku8.reader.net.Wenku8Client;
import com.wenku8.reader.util.Records;

import java.util.ArrayList;
import java.util.List;

/**
 * 「下载记录」的通用操作：查看失败章节、重试失败章节、打开文件。
 *
 * <p>主界面的记录页和独立的记录页共用同一套逻辑，避免两处行为不一致。
 */
public final class RecordActions {

    private RecordActions() {
    }

    public static void showMenu(final Activity a, final DownloadRecord r, final Runnable onChanged) {
        final boolean hasFile = r.fileUri != null && r.fileUri.length() > 0;
        final int failed = r.failedCount();

        List<String> list = new ArrayList<>();
        if (r.canRetry()) list.add("重试 " + r.retryChapters().size() + " 章");
        if (failed > 0) list.add("查看失败的 " + failed + " 章");
        if (hasFile) list.add(r.epub ? "打开 EPUB 文件" : "打开 TXT 文件");
        list.add("查看保存位置");
        list.add("删除记录");
        final String[] items = list.toArray(new String[0]);

        new AlertDialog.Builder(a, R.style.DialogTheme)
                .setTitle(r.title)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String label = items[which];
                        if (label.startsWith("重试")) {
                            retryFailed(a, r, onChanged);
                        } else if (label.startsWith("查看失败")) {
                            showFailedList(a, r, onChanged);
                        } else if (label.startsWith("打开")) {
                            openFile(a, r);
                        } else if (label.startsWith("查看保存")) {
                            showLocation(a, r);
                        } else {
                            Records.remove(a, r.id);
                            if (onChanged != null) onChanged.run();
                        }
                    }
                })
                .show();
    }

    /** 失败章节清单：哪一章、什么原因，底部可以直接重试 */
    public static void showFailedList(final Activity a, final DownloadRecord r, final Runnable onChanged) {
        final List<Chapter> bad = r.retryChapters();
        if (bad.isEmpty()) {
            Ui.toast(a, "没有失败的章节");
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("共 ").append(bad.size()).append(" 章没下成，点「重试」只补这些章节，已下好的不会重下。\n\n");
        int max = Math.min(bad.size(), 80);
        for (int i = 0; i < max; i++) {
            Chapter c = bad.get(i);
            sb.append(i + 1).append(". ").append(c.title);
            if (c.note != null && c.note.length() > 0) {
                String note = c.note;
                if (note.length() > 40) note = note.substring(0, 40) + "…";
                sb.append("\n    ").append(note);
            }
            sb.append("\n");
        }
        if (bad.size() > max) sb.append("… 还有 ").append(bad.size() - max).append(" 章");

        new AlertDialog.Builder(a, R.style.DialogTheme)
                .setTitle("失败的章节")
                .setMessage(sb.toString())
                .setNegativeButton("关闭", null)
                .setPositiveButton("重试", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        retryFailed(a, r, onChanged);
                    }
                })
                .show();
    }

    /** 只重下失败的章节；合并模式会追加到原 TXT，追加不了就另存「书名_补章.txt」 */
    public static void retryFailed(final Activity a, final DownloadRecord r, final Runnable onChanged) {
        if (r == null) return;
        if (DownloadRecord.RUNNING.equals(r.status)) {
            Ui.toast(a, "这本还在下载中，等它结束再重试");
            return;
        }
        final List<Chapter> bad = r.retryChapters();
        if (bad.isEmpty()) {
            Ui.toast(a, "没有需要重试的章节");
            return;
        }
        if (r.dirUri == null || r.dirUri.length() == 0) {
            Ui.toast(a, "这条记录没有保存目录，请回书籍页重新下载");
            return;
        }
        if (!Wenku8Client.hasCookie()) {
            new AlertDialog.Builder(a, R.style.DialogTheme)
                    .setTitle("需要登录")
                    .setMessage("登录状态已失效，正文需要登录才能下载。请重新登录后再重试。")
                    .setNegativeButton("稍后", null)
                    .setPositiveButton("去登录", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            a.startActivity(new Intent(a, LoginActivity.class));
                        }
                    })
                    .show();
            return;
        }

        try {
            DownloadTask task = DownloadTask.retryOf(r, bad);
            Intent i = new Intent(a, DownloadService.class);
            i.setAction(DownloadService.ACTION_START);
            i.putExtra(DownloadService.EXTRA_TASK, task.toJson().toString());
            if (Build.VERSION.SDK_INT >= 26) {
                a.startForegroundService(i);
            } else {
                a.startService(i);
            }
            Ui.toast(a, (task.epub ? "开始补下并重新打包 " : "开始补下 ") + bad.size() + " 章");
            if (onChanged != null) onChanged.run();
        } catch (Exception e) {
            Ui.toast(a, "启动重试失败：" + e.getMessage());
        }
    }

    public static void openFile(Activity a, DownloadRecord r) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse(r.fileUri), r.epub ? "application/epub+zip" : "text/plain");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            a.startActivity(i);
        } catch (Exception e) {
            Ui.toast(a, r.epub ? "没有找到能打开 EPUB 的应用，可以装个阅读器" : "没有找到能打开 TXT 的应用");
        }
    }

    public static void showLocation(Activity a, DownloadRecord r) {
        new AlertDialog.Builder(a, R.style.DialogTheme)
                .setTitle("保存位置")
                .setMessage("目录：" + r.dirName + "\n\n文件：" +
                        (r.fileName == null || r.fileName.length() == 0
                                ? "（分章保存，每章一个 TXT）" : r.fileName)
                        + (r.failedCount() > 0 ? "\n\n还有 " + r.failedCount() + " 章没下成功" : ""))
                .setPositiveButton("知道了", null)
                .show();
    }
}
