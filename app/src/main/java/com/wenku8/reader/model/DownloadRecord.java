package com.wenku8.reader.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class DownloadRecord {

    public static final String RUNNING = "running";
    public static final String DONE = "done";
    public static final String FAILED = "failed";
    public static final String CANCELED = "canceled";

    public String id = "";
    public String title = "";
    public String author = "";
    public String bookUrl = "";
    public String dirUri = "";
    public String dirName = "";
    public String fileUri = "";
    public String fileName = "";
    public String message = "";
    public String status = RUNNING;
    public int total = 0;
    public int done = 0;
    public long time = 0L;
    public boolean merge = true;
    /** 这本书保存成 EPUB（单文件）还是 TXT */
    public boolean epub = false;
    /** 封面地址，EPUB 重试重新打包时还要用 */
    public String cover = "";

    /** 本次任务涉及的章节（含原始序号），用于失败后重试 */
    public List<Chapter> chapters = new ArrayList<>();
    /** 失败的章节，带失败原因；重试时优先用它 */
    public List<Chapter> failed = new ArrayList<>();

    public int progress() {
        if (total <= 0) return 0;
        return Math.min(100, done * 100 / total);
    }

    public int failedCount() {
        return failed == null ? 0 : failed.size();
    }

    public boolean hasFailed() {
        return failedCount() > 0;
    }

    /** 可以重试：有失败章节，或整本失败但还留着章节清单 */
    public boolean canRetry() {
        if (RUNNING.equals(status)) return false;
        return hasFailed() || (!chapters.isEmpty() && (FAILED.equals(status) || CANCELED.equals(status)));
    }

    /** 需要重试的章节：优先失败清单，其次整份任务清单 */
    public List<Chapter> retryChapters() {
        if (hasFailed()) return new ArrayList<>(failed);
        return new ArrayList<>(chapters);
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("title", title);
            o.put("author", author);
            o.put("bookUrl", bookUrl);
            o.put("dirUri", dirUri);
            o.put("dirName", dirName);
            o.put("fileUri", fileUri);
            o.put("fileName", fileName);
            o.put("message", message);
            o.put("status", status);
            o.put("total", total);
            o.put("done", done);
            o.put("time", time);
            o.put("merge", merge);
            o.put("epub", epub);
            if (cover != null && cover.length() > 0) o.put("cover", cover);
            // 有失败章节，或整本失败（例如 EPUB 打包失败）时才需要保存清单，
            // 成功的记录不存章节，避免记录文件无限膨胀
            if (!failed.isEmpty() || (FAILED.equals(status) && !chapters.isEmpty())) {
                o.put("failed", toArray(failed));
                if (!chapters.isEmpty()) o.put("chapters", toArray(chapters));
            }
        } catch (JSONException ignored) {
        }
        return o;
    }

    public static DownloadRecord fromJson(JSONObject o) {
        DownloadRecord r = new DownloadRecord();
        if (o == null) return r;
        r.id = o.optString("id", "");
        r.title = o.optString("title", "");
        r.author = o.optString("author", "");
        r.bookUrl = o.optString("bookUrl", "");
        r.dirUri = o.optString("dirUri", "");
        r.dirName = o.optString("dirName", "");
        r.fileUri = o.optString("fileUri", "");
        r.fileName = o.optString("fileName", "");
        r.message = o.optString("message", "");
        r.status = o.optString("status", RUNNING);
        r.total = o.optInt("total", 0);
        r.done = o.optInt("done", 0);
        r.time = o.optLong("time", 0L);
        r.merge = o.optBoolean("merge", true);
        r.epub = o.optBoolean("epub", false);
        r.cover = o.optString("cover", "");
        r.failed = fromArray(o.optJSONArray("failed"));
        r.chapters = fromArray(o.optJSONArray("chapters"));
        return r;
    }

    private static JSONArray toArray(List<Chapter> list) {
        JSONArray arr = new JSONArray();
        for (Chapter c : list) {
            if (c == null) continue;
            JSONObject o = new JSONObject();
            try {
                o.put("t", c.title == null ? "" : c.title);
                o.put("u", c.url == null ? "" : c.url);
                o.put("i", c.index);
                if (c.note != null && c.note.length() > 0) o.put("n", c.note);
            } catch (JSONException ignored) {
            }
            arr.put(o);
        }
        return arr;
    }

    private static List<Chapter> fromArray(JSONArray arr) {
        List<Chapter> list = new ArrayList<>();
        if (arr == null) return list;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Chapter c = new Chapter(o.optString("t", ""), o.optString("u", ""), o.optInt("i", i));
            c.note = o.optString("n", "");
            list.add(c);
        }
        return list;
    }
}
