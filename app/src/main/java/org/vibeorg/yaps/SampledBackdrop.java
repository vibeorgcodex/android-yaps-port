package org.vibeorg.yaps;

import android.graphics.Bitmap;
import android.graphics.Color;

/** Separable box passes approximate the iOS backdrop on Android 8–11, on a small bitmap. */
final class SampledBackdrop {
    private SampledBackdrop() {}

    static void blur(Bitmap bitmap, int radius) {
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        int[] pixels = new int[w * h];
        int[] scratch = new int[pixels.length];
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
        for (int i = 0; i < 3; i++) {
            box(pixels, scratch, w, h, radius, true);
            box(scratch, pixels, w, h, radius, false);
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h);
    }

    private static void box(int[] input, int[] output, int w, int h, int radius, boolean horizontal) {
        int count = 2 * radius + 1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int red = 0;
                int green = 0;
                int blue = 0;
                for (int k = -radius; k <= radius; k++) {
                    int xx = horizontal ? Math.min(w - 1, Math.max(0, x + k)) : x;
                    int yy = horizontal ? y : Math.min(h - 1, Math.max(0, y + k));
                    int pixel = input[yy * w + xx];
                    red += Color.red(pixel);
                    green += Color.green(pixel);
                    blue += Color.blue(pixel);
                }
                output[y * w + x] = Color.rgb(red / count, green / count, blue / count);
            }
        }
    }
}
