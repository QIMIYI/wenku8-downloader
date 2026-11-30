package com.wenku8.reader.util;

import android.content.Context;
import android.content.SharedPreferences;

import com.wenku8.reader.model.DownloadRecord;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 下载记录持久化（JSON in SharedPreferences），按时间倒序，最多保留 200 条。
 */
public final class Records {

    private static final String FILE = "wenku8_records";
    private static final String KEY = "list";
    private static final Object LOCK = new Object();

    private Records() {
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static List<DownloadRecord> all(Context ctx) {
        synchronized (LOCK) {
            List<DownloadRecord> list = new ArrayList<>();
            String raw = sp(ctx).getString(KEY, "");
            if (raw == null || raw.length() == 0) return list;
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    list.add(DownloadRecord.fromJson(arr.optJSONObject(i)));
                }
            } catch (Exception ignored) {
            }
            Collections.sort(list, new Comparator<DownloadRecord>() {
                @Override
                public int compare(DownloadRecord a, DownloadRecord b) {
                    return Long.compare(b.time, a.time);
                }
            });
            return list;
        }
    }

    public static DownloadRecord get(Context ctx, String id) {
        for (DownloadRecord r : all(ctx)) {
            if (r.id != null && r.id.equals(id)) return r;
        }
        return null;
    }

    public static void upsert(Context ctx, DownloadRecord rec) {
        synchronized (LOCK) {
            List<DownloadRecord> list = all(ctx);
            boolean found = false;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).id.equals(rec.id)) {
                    list.set(i, rec);
                    found = true;
                    break;
                }
            }
            if (!found) list.add(0, rec);
            if (list.size() > 200) {
                list = new ArrayList<>(list.subList(0, 200));
            }
            save(ctx, list);
        }
    }

    public static void remove(Context ctx, String id) {
        synchronized (LOCK) {
            List<DownloadRecord> list = all(ctx);
            for (int i = list.size() - 1; i >= 0; i--) {
                if (list.get(i).id.equals(id)) list.remove(i);
            }
            save(ctx, list);
        }
    }

    public static void clearFinished(Context ctx) {
        synchronized (LOCK) {
            List<DownloadRecord> list = all(ctx);
            for (int i = list.size() - 1; i >= 0; i--) {
                if (!DownloadRecord.RUNNING.equals(list.get(i).status)) list.remove(i);
            }
            save(ctx, list);
        }
    }

    private static void save(Context ctx, List<DownloadRecord> list) {
        JSONArray arr = new JSONArray();
        for (DownloadRecord r : list) arr.put(r.toJson());
        sp(ctx).edit().putString(KEY, arr.toString()).apply();
    }
}
