package org.vibeorg.yaps;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONException;

import java.io.IOException;
import java.util.List;

/** One placeholder for an outstanding list. Resolved data immediately replaces the placeholder. */
final class DetailLoadSlot {
    enum Shape { TRACKS, SHELF }

    interface Fetch { List<Catalog.Item> get() throws IOException, JSONException; }

    static final class Result {
        final List<Catalog.Item> items;
        final boolean failed;

        Result(List<Catalog.Item> items, boolean failed) { this.items = items; this.failed = failed; }

        static Result fetch(Fetch fetch, List<Catalog.Item> fallback) {
            try { return new Result(fetch.get(), false); }
            catch (IOException | JSONException unavailable) { return new Result(fallback, true); }
        }
    }

    private final MainActivity host;
    private final Skeleton skeleton;

    DetailLoadSlot(MainActivity host, Shape shape, String label) {
        this.host = host;
        skeleton = new Skeleton(host, shape);
        skeleton.setContentDescription(label);
    }

    void pending(LinearLayout content) {
        if (skeleton.getParent() == content) return;
        remove();
        content.addView(skeleton, new LinearLayout.LayoutParams(-1, host.dp(skeleton.shape == Shape.TRACKS ? 168 : 158)));
    }

    void finish(LinearLayout content, Result result, String empty, String unavailable) {
        remove();
        if (!result.items.isEmpty()) return;
        String title = result.failed ? unavailable : empty;
        if (title == null) return;
        IosShelfUi ui = new IosShelfUi(host);
        TextView label = ui.text(title, 15, IosShelfUi.SUBTITLE, false);
        label.setPadding(0, ui.dp(12), 0, ui.dp(16));
        content.addView(label);
    }

    private void remove() {
        if (skeleton.getParent() instanceof ViewGroup) ((ViewGroup) skeleton.getParent()).removeView(skeleton);
    }

    static final class Skeleton extends View {
        private final Shape shape;
        private final float density;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix offset = new Matrix();
        private final Rect visible = new Rect();
        private LinearGradient shimmer;
        private float band;
        private final Runnable reveal = () -> setVisibility(VISIBLE);

        Skeleton(Context context, Shape shape) {
            super(context);
            this.shape = shape;
            density = getResources().getDisplayMetrics().density;
            setVisibility(GONE);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (getVisibility() == GONE) postDelayed(reveal, 160);
        }

        @Override protected void onDetachedFromWindow() {
            removeCallbacks(reveal);
            super.onDetachedFromWindow();
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            band = Math.max(1, w * .55f);
            shimmer = new LinearGradient(0, 0, band, 0, new int[]{0xff222226, 0xff343439, 0xff222226},
                    null, Shader.TileMode.CLAMP);
        }

        @Override protected void onDraw(Canvas canvas) {
            if (shimmer == null) return;
            boolean moving = ValueAnimator.areAnimatorsEnabled() && isAttachedToWindow() && isShown()
                    && getWindowVisibility() == VISIBLE && getLocalVisibleRect(visible);
            if (moving) {
                float phase = (SystemClock.uptimeMillis() % 1450) / 1450f;
                offset.setTranslate(-band + phase * (getWidth() + band), 0);
                shimmer.setLocalMatrix(offset);
            }
            paint.setColor(0xff222226);
            paint.setShader(moving ? shimmer : null);
            float w = getWidth() / density;
            canvas.save();
            canvas.scale(density, density);
            if (shape == Shape.TRACKS) {
                for (int i = 0; i < 3; i++) {
                    float y = 56 * i;
                    box(canvas, 4, y + 7, 46, y + 49, 8);
                    box(canvas, 56, y + 12, Math.max(75, w * (.72f - .08f * i)), y + 25, 4);
                    box(canvas, 56, y + 31, Math.max(70, w * .51f), y + 41, 4);
                }
            } else {
                float side = Math.min(112, Math.max(1, (w - 24) / 2.65f));
                for (float x = 0; x < w; x += side + 8) {
                    box(canvas, x, 10, x + side, 10 + side, 8);
                    box(canvas, x, 17 + side, x + side * .8f, 28 + side, 4);
                }
            }
            canvas.restore();
            if (moving) postInvalidateOnAnimation();
        }

        private void box(Canvas canvas, float l, float t, float r, float b, float radius) {
            canvas.drawRoundRect(l, t, r, b, radius, radius, paint);
        }
    }
}
