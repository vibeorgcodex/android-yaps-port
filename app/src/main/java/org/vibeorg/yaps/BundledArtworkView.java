package org.vibeorg.yaps;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.widget.ImageView;

import java.util.concurrent.ExecutorService;

/** Loads a measured cover when Android first draws it, outside the UI traversal. */
final class BundledArtworkView extends ImageView {
    interface Listener {
        void ready(Drawable cover, Drawable symbol, int width, int height);
    }

    private final ExecutorService decoder;
    private final Handler main;
    private final String coverKey, symbolKey;
    private Listener listener;
    private volatile int generation;
    private boolean requested;
    private boolean completed;

    BundledArtworkView(Context context, String coverKey, String symbolKey, ExecutorService decoder, Handler main) {
        super(context);
        this.coverKey = coverKey;
        this.symbolKey = symbolKey;
        this.decoder = decoder;
        this.main = main;
    }

    void onArtworkReady(Listener listener) {
        this.listener = listener;
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        generation++;
        requested = false;
        completed = false;
    }

    @Override protected void onDetachedFromWindow() {
        if (!completed) {
            generation++;
            requested = false;
        }
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!requested && listener != null && !decoder.isShutdown() && getWidth() > 0 && getHeight() > 0) {
            requested = true;
            int token = generation, width = getWidth(), height = getHeight();
            // Keep the same sampling and shared bitmap cache as the other iOS asset callers.
            Context displayContext = getContext();
            decoder.execute(() -> {
                if (generation != token) return;
                Drawable cover = IosAssets.image(displayContext, coverKey, width, height);
                Drawable symbol = cover == null ? IosAssets.image(displayContext, symbolKey) : null;
                main.post(() -> {
                    if (generation != token || decoder.isShutdown()) return;
                    completed = true;
                    listener.ready(cover, symbol, width, height);
                });
            });
        }
        super.onDraw(canvas);
    }
}
