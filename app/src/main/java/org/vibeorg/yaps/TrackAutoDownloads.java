package org.vibeorg.yaps;

import android.content.SharedPreferences;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/** Saves authentic track previews using the same file store and limits as manual downloads. */
final class TrackAutoDownloads {
    private static final String ENABLED = "collection_smart_downloads";
    private final SharedPreferences settings;
    private final Catalog catalog;
    private final Library library;
    private final Executor executor;
    private final BooleanSupplier networkAllowed;
    private final Runnable onDownloaded;
    private final Set<String> pending = new HashSet<>();
    private volatile boolean active;
    private volatile int generation;

    TrackAutoDownloads(SharedPreferences settings, Library library, Catalog catalog,
                       Executor executor, BooleanSupplier networkAllowed, Runnable onDownloaded) {
        this.settings = settings;
        this.library = library;
        this.catalog = catalog;
        this.executor = executor;
        this.networkAllowed = networkAllowed;
        this.onDownloaded = onDownloaded;
    }

    boolean enabled() { return settings.getBoolean(ENABLED, true); }

    void setEnabled(boolean enabled) {
        settings.edit().putBoolean(ENABLED, enabled).apply();
        generation++;
        if (enabled) retrySaved();
    }

    void setActive(boolean active) {
        this.active = active;
        generation++;
        if (active) retrySaved();
    }

    void retrySaved() {
        if (!active || !enabled()) return;
        for (Catalog.Item item : library.saved()) enqueue(item, true);
    }

    void enqueue(Catalog.Item item, boolean favorite) {
        if (item == null || !"track".equals(item.type) || !active || !enabled()) return;
        int revision = generation;
        String key = revision + (favorite ? ":saved:" : ":station:") + item.key();
        synchronized (pending) {
            if (!pending.add(key)) return;
        }
        executor.execute(() -> {
            try {
                BooleanSupplier wanted = () -> active && revision == generation && enabled()
                        && (!favorite || library.isSaved(item));
                if (!wanted.getAsBoolean() || library.isDownloaded(item)) return;
                boolean bundled = item.media.startsWith("asset:///media/");
                if (!bundled && !networkAllowed.getAsBoolean()) return;
                Catalog.Item source = library.canDownload(item) ? item : item.withMedia(catalog.preview(item));
                if (!library.canDownload(source)) return;
                if (library.download(source, () -> wanted.getAsBoolean() && (bundled || networkAllowed.getAsBoolean()))) {
                    onDownloaded.run();
                }
            } catch (IOException unavailable) {
                // Missing previews remain eligible when the provider or connection returns.
            } finally {
                synchronized (pending) { pending.remove(key); }
            }
        });
    }
}
