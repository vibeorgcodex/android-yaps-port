package org.vibeorg.yaps;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.ImageView;

import java.util.WeakHashMap;
import java.util.function.IntConsumer;

/** A population-weighted swatch from a cover. Opposite hues never average to a muddy grey. */
final class ArtworkColor {
    private static final WeakHashMap<Bitmap, Integer> CACHE = new WeakHashMap<>();
    private ArtworkColor() {}

    static int of(Drawable art, int fallback) {
        if (!(art instanceof BitmapDrawable)) return fallback;
        Bitmap bitmap = ((BitmapDrawable) art).getBitmap();
        if (bitmap == null || bitmap.isRecycled() || bitmap.getConfig() == Bitmap.Config.HARDWARE) return fallback;
        Integer known = CACHE.get(bitmap);
        if (known != null) return known == 0 ? fallback : known;
        Bitmap thumbnail = Bitmap.createScaledBitmap(bitmap, 20, 20, false);
        int[] samples = new int[400];
        thumbnail.getPixels(samples, 0, 20, 0, 0, 20, 20);
        if (thumbnail != bitmap) thumbnail.recycle();
        int result = swatch(samples, 0);
        CACHE.put(bitmap, result);
        return result == 0 ? fallback : result;
    }

    static int swatch(int[] samples, int fallback) {
        final int bins = 24;
        float[] weight = new float[bins], red = new float[bins], green = new float[bins], blue = new float[bins];
        float[] hsv = new float[3];
        int neutral = 0, neutralCount = 0;
        for (int pixel : samples) {
            if (Color.alpha(pixel) < 160) continue;
            Color.colorToHSV(pixel, hsv);
            if (hsv[2] < .12f || hsv[2] > .94f && hsv[1] < .12f) continue;
            if (hsv[1] < .18f) {
                neutral += Color.green(pixel);
                neutralCount++;
                continue;
            }
            int bin = (int)((hsv[0] + 7.5f) / 15) % bins;
            // Muted brown/grey paper, highlights and near-black shadows receive less weight.
            float score = hsv[1] * hsv[1] * Math.min(1, hsv[2] / .55f);
            weight[bin] += score;
            red[bin] += score * Color.red(pixel);
            green[bin] += score * Color.green(pixel);
            blue[bin] += score * Color.blue(pixel);
        }
        int best = 0;
        for (int i = 1; i < bins; i++) if (weight[i] > weight[best]) best = i;
        int swatch = 0;
        if (weight[best] >= 1) {
            Color.RGBToHSV(Math.round(red[best] / weight[best]), Math.round(green[best] / weight[best]),
                    Math.round(blue[best] / weight[best]), hsv);
            hsv[1] = Math.min(.88f, Math.max(.48f, hsv[1]));
            hsv[2] = Math.min(.68f, Math.max(.32f, hsv[2]));
            swatch = Color.HSVToColor(hsv);
        } else if (neutralCount > 0) {
            int level = Math.max(48, Math.min(105, neutral / neutralCount));
            swatch = Color.rgb(level, level, level);
        }
        return swatch == 0 ? fallback : swatch;
    }

    static void bind(ImageView art, int fallback, IntConsumer apply) {
        class Binding implements View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
            Drawable previous;
            boolean initialized;
            @Override public boolean onPreDraw() {
                Drawable next = art.getDrawable();
                if (!initialized || next != previous) {
                    initialized = true;
                    previous = next;
                    apply.accept(of(next, fallback));
                }
                return true;
            }
            @Override public void onViewAttachedToWindow(View view) { art.getViewTreeObserver().addOnPreDrawListener(this); }
            @Override public void onViewDetachedFromWindow(View view) {
                if (art.getViewTreeObserver().isAlive()) art.getViewTreeObserver().removeOnPreDrawListener(this);
            }
        }
        Binding binding = new Binding();
        art.addOnAttachStateChangeListener(binding);
        binding.onPreDraw();
        if (art.isAttachedToWindow()) binding.onViewAttachedToWindow(art);
    }
}
