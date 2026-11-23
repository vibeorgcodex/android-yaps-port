package org.vibeorg.yaps;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;
import android.view.View;
import android.view.ViewTreeObserver;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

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
    private final java.util.concurrent.ExecutorService portraits = java.util.concurrent.Executors.newSingleThreadExecutor();

    Artwork() {
        worker.allowCoreThreadTimeOut(true);
    }

    void load(String url, ImageView view) {
        load(url, view, "", "");
    }

    void loadPortrait(String url, ImageView view, String artistId, String release) {
        if (view.getGlobalVisibleRect(new android.graphics.Rect())) {
            load(url, view, artistId, release);
            return;
        }
        if (("await:" + artistId).equals(view.getTag())) return;
        view.setTag("await:" + artistId);
        class Visible implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
            final android.graphics.Rect bounds = new android.graphics.Rect();
            public boolean onPreDraw() {
                if (view.getGlobalVisibleRect(bounds)) {
                    view.getViewTreeObserver().removeOnPreDrawListener(this);
                    view.removeOnAttachStateChangeListener(this);
                    load(url, view, artistId, release);
                }
                return true;
            }
            public void onViewAttachedToWindow(View v) { v.getViewTreeObserver().addOnPreDrawListener(this); }
            public void onViewDetachedFromWindow(View v) {
                if (v.getViewTreeObserver().isAlive()) v.getViewTreeObserver().removeOnPreDrawListener(this);
            }
        }
        Visible visible = new Visible();
        view.addOnAttachStateChangeListener(visible);
        if (view.isAttachedToWindow()) view.getViewTreeObserver().addOnPreDrawListener(visible);
    }

    private void load(String url, ImageView view, String artistId, String release) {
        if (!url.startsWith("https://")) return;
        int longestSide = Math.max(view.getWidth(), view.getHeight());
        int target = 96;
        while (target < longestSide && target < MAX_DIMENSION) target *= 2;
        int resolution = artistId.isEmpty() ? target : MAX_DIMENSION;
        String key = artistId.isEmpty() ? resolution + ":" + url : "portrait:" + artistId;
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
            (artistId.isEmpty() ? worker : portraits).execute(() -> {
                File directory = new File(view.getContext().getCacheDir(), "artist-portraits");
                android.net.ConnectivityManager connections = view.getContext().getSystemService(android.net.ConnectivityManager.class);
                boolean online = !artistId.isEmpty() && connections != null && connections.getActiveNetwork() != null;
                Bitmap bitmap = artistId.isEmpty() ? loadCover(url, resolution)
                        : portrait(directory, artistId, url, release, online);
                boolean remember = artistId.isEmpty() || new File(directory, artistId + ".jpg").isFile();
                main.post(() -> {
                    List<ImageView> views = pending.remove(key);
                    if (bitmap == null || views == null) return;
                    if (remember) cache.put(key, bitmap);
                    for (ImageView candidate : views) {
                        if (key.equals(candidate.getTag())) candidate.setImageBitmap(bitmap);
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
            pending.remove(key);
        }
    }

    private static Bitmap portrait(File directory, String id, String url, String release, boolean online) {
        // Only stable numeric Deezer artist IDs enter here. A track's album cover never becomes its portrait.
        File file = new File(directory, id + ".jpg");
        Bitmap saved = file.isFile() ? BitmapFactory.decodeFile(file.getPath()) : null;
        if (saved != null && System.currentTimeMillis() - file.lastModified() < TimeUnit.DAYS.toMillis(7)) return saved;
        Bitmap fresh = online ? loadCover(url, MAX_DIMENSION) : null;
        if (fresh == null) {
            if (saved != null || release.isEmpty()) return saved;
            file = new File(directory, id + "-release.jpg");
            if (file.isFile()) {
                Bitmap cover = BitmapFactory.decodeFile(file.getPath());
                if (cover != null) return cover;
            }
            fresh = online ? loadCover(release, MAX_DIMENSION) : null;
            if (fresh == null) return null;
        }
        if (!directory.isDirectory() && !directory.mkdirs()) return fresh;
        File part = null;
        try {
            part = File.createTempFile("portrait-", ".part", directory);
            try (FileOutputStream output = new FileOutputStream(part)) {
                if (!fresh.compress(Bitmap.CompressFormat.JPEG, 91, output)) return fresh;
            }
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            File[] files = directory.listFiles((dir, name) -> name.endsWith(".jpg"));
            if (files != null && files.length > 48) {
                java.util.Arrays.sort(files, java.util.Comparator.comparingLong(File::lastModified));
                for (int i = 0; i < files.length - 48; i++) files[i].delete();
            }
        } catch (IOException cacheUnavailable) {
            // The currently decoded portrait remains available in memory.
        } finally {
            if (part != null) part.delete();
        }
        return fresh;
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
        portraits.shutdownNow();
        worker.shutdownNow();
        pending.clear();
        cache.evictAll();
    }
}
