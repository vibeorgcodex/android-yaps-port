package org.vibeorg.yaps;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.View;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.GZIPInputStream;

/** Shared, alpha-only playback of the 150 frames in the original five-second micro-shader. */
final class MusicMicroShader extends View {
    private static final int SIDE = 120, COLUMNS = 15, ROWS = 10;
    private static Bitmap atlas;
    private static boolean loading;
    private final Paint ink = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect frame = new Rect(), destination = new Rect(), visible = new Rect();

    MusicMicroShader(Context context) {
        super(context);
        ink.setColor(Color.WHITE);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setClickable(false);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        requestAtlas(getContext().getApplicationContext());
    }

    private static synchronized void requestAtlas(Context context) {
        if (atlas != null || loading) return;
        loading = true;
        new Thread(() -> {
            Bitmap decoded = null;
            try (DataInputStream in = new DataInputStream(new GZIPInputStream(
                    context.getAssets().open("media/ios/musicMicroShader.frames")))) {
                byte[] pixels = new byte[SIDE * SIDE * COLUMNS * ROWS];
                in.readFully(pixels);
                decoded = Bitmap.createBitmap(SIDE * COLUMNS, SIDE * ROWS, Bitmap.Config.ALPHA_8);
                decoded.copyPixelsFromBuffer(ByteBuffer.wrap(pixels));
            } catch (IOException ignored) {
                // A missing optional visual must not interrupt the audio queue.
            }
            synchronized (MusicMicroShader.class) { atlas = decoded; loading = false; }
        }, "music-shader-frames").start();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!getLocalVisibleRect(visible)) return;
        Bitmap frames;
        boolean pending;
        synchronized (MusicMicroShader.class) { frames = atlas; pending = loading; }
        if (frames == null) {
            if (pending) postInvalidateDelayed(34);
            return;
        }
        boolean animated = ValueAnimator.areAnimatorsEnabled();
        int index = animated ? (int) (SystemClock.uptimeMillis() % 5000 * 30 / 1000) : 0;
        int x = index % COLUMNS * SIDE, y = index / COLUMNS * SIDE;
        frame.set(x, y, x + SIDE, y + SIDE);
        destination.set(0, 0, getWidth(), getHeight());
        canvas.drawBitmap(frames, frame, destination, ink);
        if (animated && getWindowVisibility() == VISIBLE) postInvalidateDelayed(34);
    }
}
