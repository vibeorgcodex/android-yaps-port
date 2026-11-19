package org.vibeorg.yaps;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HttpsURLConnection;

final class Artwork {
    private static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    private static final int MAX_DIMENSION = 768;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> cache = new LruCache<>(16 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return value.getAllocationByteCount();
        }
    };
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            2, 2, 15, TimeUnit.SECONDS, new ArrayBlockingQueue<>(24));
    private final Map<String, List<ImageView>> pending = new HashMap<>();

    Artwork() {
        worker.allowCoreThreadTimeOut(true);
    }

    void load(String url, ImageView view) {
        if (!url.startsWith("https://")) return;
        int longestSide = Math.max(view.getWidth(), view.getHeight());
        int target = 96;
        while (target < longestSide && target < MAX_DIMENSION) target *= 2;
        int resolution = target;
        String key = resolution + ":" + url;
        view.setTag(key);
        Bitmap known = cache.get(key);
        if (known != null) {
            view.setImageBitmap(known);
            return;
        }
        List<ImageView> waiting = pending.get(key);
        if (waiting != null) {
            // Rapid navigation can create multiple views for the same cover.
            waiting.removeIf(candidate -> !candidate.isAttachedToWindow());
            waiting.add(view);
            return;
        }
        pending.put(key, new ArrayList<>(java.util.Collections.singletonList(view)));
        try {
            worker.execute(() -> {
                Bitmap bitmap = loadCover(url, resolution);
                main.post(() -> {
                    List<ImageView> views = pending.remove(key);
                    if (bitmap == null || views == null) return;
                    cache.put(key, bitmap);
                    for (ImageView candidate : views) {
                        if (key.equals(candidate.getTag())) candidate.setImageBitmap(bitmap);
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
            pending.remove(key);
        }
    }

    private static Bitmap loadCover(String url, int resolution) {
        Uri source = Uri.parse(url);
        if (!"image.tmdb.org".equalsIgnoreCase(source.getHost())) return fetch(url, resolution);
        Uri resized = Uri.parse("https://images.weserv.nl/").buildUpon()
                .appendQueryParameter("url", "image.tmdb.org" + source.getEncodedPath())
                .appendQueryParameter("w", Integer.toString(resolution))
                .appendQueryParameter("output", "png")
                .build();
        Bitmap bitmap = fetch(resized.toString(), resolution);
        return bitmap == null ? fetch(url, resolution) : bitmap;
    }

    private static Bitmap fetch(String url, int resolution) {
        HttpsURLConnection connection = null;
        try {
            connection = (HttpsURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(4_000);
            connection.setReadTimeout(4_000);
            if (connection.getResponseCode() != 200 || connection.getContentLength() > MAX_IMAGE_BYTES) {
                return null;
            }
            try (InputStream stream = connection.getInputStream();
                 ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] block = new byte[8 * 1024];
                int count;
                while ((count = stream.read(block)) != -1) {
                    if (bytes.size() + count > MAX_IMAGE_BYTES || Thread.currentThread().isInterrupted()) {
                        return null;
                    }
                    bytes.write(block, 0, count);
                }
                byte[] data = bytes.toByteArray();
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
                BitmapFactory.Options sample = new BitmapFactory.Options();
                sample.inSampleSize = 1;
                while (Math.max(bounds.outWidth, bounds.outHeight) / sample.inSampleSize > resolution) {
                    sample.inSampleSize *= 2;
                }
                return BitmapFactory.decodeByteArray(data, 0, data.length, sample);
            }
        } catch (IOException | RuntimeException ignored) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    void close() {
        worker.shutdownNow();
        pending.clear();
        cache.evictAll();
    }
}
