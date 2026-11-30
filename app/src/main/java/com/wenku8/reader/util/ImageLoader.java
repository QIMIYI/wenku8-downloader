package com.wenku8.reader.util;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.widget.ImageView;

import com.wenku8.reader.net.Wenku8Client;
import com.wenku8.reader.ui.Ui;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 极简封面图加载：内存 LruCache + 固定线程池，失败静默。
 *
 * <p>搜索列表一屏十几本，必须限制并发（3 个线程），否则同时开十几个连接
 * 反而谁都下不完；同一个地址正在下载时不重复发起。
 */
public final class ImageLoader {

    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>(16 * 1024 * 1024) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount();
                }
            };

    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);

    private ImageLoader() {
    }

    public static void load(final ImageView iv, final String url, final int fallbackColor) {
        if (iv == null) return;
        if (url == null || url.length() == 0) return;
        // 列表会复用视图，记住这张图属于哪个地址，回调时对不上就丢弃
        iv.setTag(url);

        Bitmap cached = CACHE.get(url);
        if (cached != null && !cached.isRecycled()) {
            iv.setImageBitmap(cached);
            iv.setVisibility(android.view.View.VISIBLE);
            return;
        }
        try {
            POOL.execute(new Runnable() {
                @Override
                public void run() {
                    // 排队期间列表可能已经滚走，这张图没必要再下
                    if (!url.equals(iv.getTag())) return;
                    Bitmap again = CACHE.get(url);
                    if (again != null && !again.isRecycled()) {
                        show(iv, again, url);
                        return;
                    }
                    Bitmap bm = fetch(url);
                    if (bm != null) CACHE.put(url, bm);
                    if (bm != null) show(iv, bm, url);
                }
            });
        } catch (Exception ignored) {
        }
    }

    private static void show(final ImageView iv, final Bitmap bm, final String url) {
        iv.post(new Runnable() {
            @Override
            public void run() {
                if (bm != null && !bm.isRecycled() && url.equals(iv.getTag())) {
                    iv.setImageBitmap(bm);
                    iv.setVisibility(android.view.View.VISIBLE);
                }
            }
        });
    }

    private static Bitmap fetch(String url) {
        String referer = Wenku8Client.base() + "/";
        // 封面在 img.wenku8.com：https 证书、http 劫持、Referer 校验都可能出问题，
        // 逐个组合试，任一成功即返回
        for (String u : variants(url)) {
            for (int i = 0; i < 2; i++) {
                try {
                    Http.Resp r = Http.get(u, i == 0 ? referer : null, 6000, 9000);
                    if (r.code == 200 && r.data != null && r.data.length > 0) {
                        Bitmap bm = BitmapFactory.decodeByteArray(r.data, 0, r.data.length);
                        if (bm != null) return bm;
                    }
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    /** http / https 两个版本都试，明文 http 在国内常被劫持 */
    private static List<String> variants(String url) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (url.startsWith("http://")) {
            set.add("https://" + url.substring(7));
            set.add(url);
        } else if (url.startsWith("https://")) {
            set.add(url);
            set.add("http://" + url.substring(8));
        } else {
            set.add(url);
        }
        return new ArrayList<>(set);
    }

    public static int fallback(String title) {
        return Ui.colorFor(title);
    }
}
