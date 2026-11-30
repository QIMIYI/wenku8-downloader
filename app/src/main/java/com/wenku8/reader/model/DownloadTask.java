package com.wenku8.reader.model;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次下载任务。字段全部集中在这里，Service / 书籍页 / 记录页共用同一份定义，
 * 避免各处手写 JSON key 拼错。
 */
public class DownloadTask {

    public String id = "";
    public String title = "";
    public String author = "";
    public String bookUrl = "";
    public String dir = "";
    /** 重试时：把内容追加到这个已存在的 TXT（原文件） */
    public String appendTo = "";
    public String appendName = "";
    public boolean merge = true;
    /** 打包成 EPUB（单文件）而不是 TXT */
    public boolean epub = false;
    public String cover = "";
    /** 是否为「只补下失败章节」的重试任务 */
    public boolean retry = false;
    /** 整本书的总章数（重试时沿用原任务的总数，进度条才不会从 0 开始） */
    public int totalAll = 0;
    /** 重试前已经下好的章数 */
    public int doneBase = 0;
    public List<Chapter> chapters = new ArrayList<>();

    /** 根据失败记录构造重试任务：只补失败章节，合并模式追加到原 TXT */
    public static DownloadTask retryOf(DownloadRecord r, List<Chapter> bad) {
        DownloadTask t = new DownloadTask();
        t.id = r.id;
        t.title = r.title;
        t.author = r.author;
        t.bookUrl = r.bookUrl;
        t.dir = r.dirUri;
        t.merge = r.merge;
        t.epub = r.epub;
        t.cover = r.cover;
        t.retry = true;
        t.totalAll = r.total > 0 ? r.total : bad.size();
        t.doneBase = r.failedCount() > 0
                ? Math.max(0, t.totalAll - r.failedCount())
                : 0;
        // EPUB 是重新打包整个文件，不走 TXT 的追加逻辑
        if (r.merge && !r.epub && r.fileUri != null && r.fileUri.length() > 0) {
            t.appendTo = r.fileUri;
            t.appendName = r.fileName;
        }
        t.chapters = new ArrayList<>(bad);
        return t;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("title", title);
            o.put("author", author);
            o.put("bookUrl", bookUrl);
            o.put("dir", dir);
            o.put("merge", merge);
            o.put("epub", epub);
            if (cover != null && cover.length() > 0) o.put("cover", cover);
            o.put("retry", retry);
            o.put("totalAll", totalAll);
            o.put("doneBase", doneBase);
            if (appendTo != null && appendTo.length() > 0) {
                o.put("appendTo", appendTo);
                o.put("appendName", appendName == null ? "" : appendName);
            }
            JSONArray arr = new JSONArray();
            int seq = 0;
            for (Chapter c : chapters) {
                if (c == null) continue;
                JSONObject x = new JSONObject();
                x.put("title", c.title == null ? "" : c.title);
                x.put("url", c.url == null ? "" : c.url);
                x.put("index", c.index > 0 ? c.index : seq);
                arr.put(x);
                seq++;
            }
            o.put("chapters", arr);
        } catch (Exception ignored) {
        }
        return o;
    }

    public static DownloadTask parse(JSONObject o) {
        DownloadTask t = new DownloadTask();
        if (o == null) return t;
        t.id = o.optString("id", "");
        t.title = o.optString("title", "未命名");
        t.author = o.optString("author", "");
        t.bookUrl = o.optString("bookUrl", "");
        t.dir = o.optString("dir", "");
        t.merge = o.optBoolean("merge", true);
        t.epub = o.optBoolean("epub", false);
        t.cover = o.optString("cover", "");
        t.retry = o.optBoolean("retry", false);
        t.totalAll = o.optInt("totalAll", 0);
        t.doneBase = Math.max(0, o.optInt("doneBase", 0));
        t.appendTo = o.optString("appendTo", "");
        t.appendName = o.optString("appendName", "");

        JSONArray arr = o.optJSONArray("chapters");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject x = arr.optJSONObject(i);
                if (x == null) continue;
                t.chapters.add(new Chapter(
                        x.optString("title", "第" + (i + 1) + "章"),
                        x.optString("url", ""),
                        x.optInt("index", i)));
            }
        }
        if (t.totalAll <= 0) t.totalAll = t.chapters.size();
        t.doneBase = Math.min(t.doneBase, t.totalAll);
        return t;
    }

    public static DownloadTask parse(String json) {
        try {
            return parse(new JSONObject(json));
        } catch (Exception e) {
            return new DownloadTask();
        }
    }
}
