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
    interface Receiver {
        void artworkUnavailable();
    }

    private static void unavailable(ImageView image) {
        if (image instanceof Receiver) ((Receiver) image).artworkUnavailable();
    }

    private static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    private static final int MAX_DIMENSION = 1536;
    private static final int PORTRAIT_DIMENSION = 768;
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

    private final java.util.concurrent.ExecutorService local = java.util.concurrent.Executors.newSingleThreadExecutor(task ->
            new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                task.run();
            }, "bundled-artwork"));

    BundledArtworkView bundledView(android.content.Context context, String cover, String symbol) {
        return new BundledArtworkView(context, cover, symbol, local, main);
    }

    void prepareLocal(Runnable work) {
        if (local.isShutdown()) return;
        try { local.execute(work); }
        catch (RejectedExecutionException closed) { /* The activity was destroyed. */ }
    }

    @javax.inject.Inject Artwork() {
        worker.allowCoreThreadTimeOut(true);
    }

    void load(String url, ImageView view) {
        load(url, view, "", "");
    }

    void loadPoster(String preferred, String canonical, ImageView view) {
        if (preferred.isEmpty() && canonical.isEmpty()) return;
        int target = Math.min(MAX_DIMENSION, Math.max(256, view.getHeight() * 2));
        String key = "film-poster:" + target + ":" + preferred + "\n" + canonical;
        view.setTag(key);
        Bitmap known = cache.get(key);
        if (known != null) {
            view.setScaleType(ImageView.ScaleType.CENTER_CROP);
            display(view, known);
            return;
        }
        if (worker.isShutdown()) return;
        try {
            worker.execute(() -> {
                Bitmap candidate = preferred.isEmpty() ? null : loadCover(preferred, target);
                if (!portrait(candidate) && !canonical.isEmpty() && !canonical.equals(preferred))
                    candidate = loadCover(canonical, target);
                if (!portrait(candidate)) return;
                Bitmap result = candidate;
                main.post(() -> {
                    cache.put(key, result);
                    if (!key.equals(view.getTag())) return;
                    view.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    display(view, result);
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Leave the placeholder when the image queue is shutting down or full.
        }
    }

    private static boolean portrait(Bitmap image) {
        return image != null && image.getHeight() > image.getWidth();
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
        boolean packaged = !PersonalCatalog.path(url).isEmpty();
        if (!packaged && !url.startsWith("https://")) { unavailable(view); return; }
        int longestSide = Math.max(view.getWidth(), view.getHeight());
        int target = 96;
        while (target < longestSide && target < MAX_DIMENSION) target *= 2;
        int resolution = artistId.isEmpty() ? target : PORTRAIT_DIMENSION;
        String key = artistId.isEmpty() ? resolution + ":" + url : "portrait:" + artistId;
        view.setTag(key);
        Bitmap known = cache.get(key);
        if (known != null) {
            display(view, known);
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
                android.graphics.drawable.Drawable localArt = packaged ? IosAssets.image(view.getContext(), url.substring(6), resolution) : null;
                Bitmap bitmap = localArt instanceof android.graphics.drawable.BitmapDrawable
                        ? ((android.graphics.drawable.BitmapDrawable)localArt).getBitmap()
                        : packaged ? null : artistId.isEmpty() ? loadCover(url, resolution)
                        : portrait(directory, artistId, url, release, online);
                boolean remember = artistId.isEmpty() || new File(directory, artistId + ".jpg").isFile();
                main.post(() -> {
                    List<ImageView> views = pending.remove(key);
                    if (views == null) return;
                    if (bitmap != null && remember) cache.put(key, bitmap);
                    for (ImageView candidate : views) {
                        if (!key.equals(candidate.getTag())) continue;
                        if (bitmap == null) unavailable(candidate);
                        else display(candidate, bitmap);
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
            pending.remove(key);
            unavailable(view);
        }
    }

    private static void display(ImageView view, Bitmap image) {
        Object minimum = view.getTag(R.id.minimum_cover_pixels);
        if (minimum instanceof Integer && Math.min(image.getWidth(), image.getHeight()) <= (int) minimum) return;
        view.setImageBitmap(image);
    }

    private static Bitmap portrait(File directory, String id, String url, String release, boolean online) {
        // Only stable numeric Deezer artist IDs enter here. A track's album cover never becomes its portrait.
        File file = new File(directory, id + ".jpg");
        Bitmap saved = file.isFile() ? BitmapFactory.decodeFile(file.getPath()) : null;
        if (saved != null && System.currentTimeMillis() - file.lastModified() < TimeUnit.DAYS.toMillis(7)) return saved;
        Bitmap fresh = online ? loadCover(url, PORTRAIT_DIMENSION) : null;
        if (fresh == null) {
            if (saved != null || release.isEmpty()) return saved;
            file = new File(directory, id + "-release.jpg");
            if (file.isFile()) {
                Bitmap cover = BitmapFactory.decodeFile(file.getPath());
                if (cover != null) return cover;
            }
            fresh = online ? loadCover(release, PORTRAIT_DIMENSION) : null;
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
        if (BookEditionArt.published(url)) {
            String fullSize = BookEditionArt.resolve(url);
            return fullSize.isEmpty() ? null : fetch(fullSize, resolution);
        }
        Uri source = Uri.parse(url);
        if (!"image.tmdb.org".equalsIgnoreCase(source.getHost())) {
            String candidate = coverUrl(url, source.getHost(), resolution);
            Bitmap full = fetch(candidate, resolution);
            return full == null && !candidate.equals(url) ? fetch(url, resolution) : full;
        }
        Uri resized = Uri.parse("https://images.weserv.nl/").buildUpon()
                .appendQueryParameter("url", "image.tmdb.org" + source.getEncodedPath())
                .appendQueryParameter("w", Integer.toString(resolution))
                .appendQueryParameter("output", "png")
                .build();
        Bitmap bitmap = fetch(resized.toString(), resolution);
        return bitmap == null ? fetch(url, resolution) : bitmap;
    }

    static String coverUrl(String original, String host, int resolution) {
        if (host == null) return original;
        String pattern;
        if (host.equals("cdn-images.dzcdn.net") || host.equals("e-cdns-images.dzcdn.net")) {
            pattern = "/([0-9]{2,4})x\\1-[0-9]+-[0-9]+-0-0\\.jpg$";
        } else if (host.endsWith(".mzstatic.com")) {
            pattern = "/([0-9]{2,4})x\\1bb\\.jpg$";
        } else {
            return original;
        }
        java.util.regex.Matcher size = java.util.regex.Pattern.compile(pattern).matcher(original);
        if (!size.find() || Integer.parseInt(size.group(1)) >= resolution) return original;
        int side = resolution > 500 ? 1000 : 500;
        String suffix = host.endsWith(".mzstatic.com") ? "bb.jpg" : "-000000-90-0-0.jpg";
        return original.substring(0, size.start()) + "/" + side + "x" + side + suffix;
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
                while (Math.max(bounds.outWidth, bounds.outHeight) / (2 * sample.inSampleSize) >= resolution
                        || (long) (bounds.outWidth / sample.inSampleSize) * (bounds.outHeight / sample.inSampleSize) > 4_194_304) {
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
        local.shutdownNow();
        portraits.shutdownNow();
        worker.shutdownNow();
        pending.clear();
        cache.evictAll();
    }
}
