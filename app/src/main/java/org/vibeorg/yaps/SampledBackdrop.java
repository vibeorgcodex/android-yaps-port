package org.vibeorg.yaps;

import android.graphics.Bitmap;
import android.graphics.Color;

/** Three separable box passes on a downsampled opaque backdrop, with a constant-time sliding window. */
final class SampledBackdrop {
    private SampledBackdrop() {}

    static void blur(Bitmap bitmap, int radius) {
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        blur(pixels, new int[pixels.length], width, height, radius);
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
    }

    static void blur(int[] pixels, int[] scratch, int width, int height, int radius) {
        for (int step = 0; step < 3; step++) {
            box(pixels, scratch, width, height, radius, true);
            box(scratch, pixels, width, height, radius, false);
        }
    }

    private static void box(int[] src, int[] dst, int w, int h, int radius, boolean horizontal) {
        int lines = horizontal ? h : w, length = horizontal ? w : h, stride = horizontal ? 1 : w;
        int diameter = 2 * radius + 1;
        for (int line = 0; line < lines; line++) {
            int start = horizontal ? line * w : line;
            int r = 0, g = 0, b = 0;
            for (int k = -radius; k <= radius; k++) {
                int c = src[start + stride * Math.min(length - 1, Math.max(0, k))];
                r += Color.red(c); g += Color.green(c); b += Color.blue(c);
            }
            for (int i = 0; i < length; i++) {
                dst[start + i * stride] = Color.rgb(r / diameter, g / diameter, b / diameter);
                int remove = src[start + stride * Math.max(0, i - radius)];
                int add = src[start + stride * Math.min(length - 1, i + radius + 1)];
                r += Color.red(add) - Color.red(remove);
                g += Color.green(add) - Color.green(remove);
                b += Color.blue(add) - Color.blue(remove);
            }
        }
    }
}
