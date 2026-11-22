package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Exercises the actual window compositor twice while the artwork behind the glass changes. */
final class ChromeMaterialChecks {
    static String run(Instrumentation runner, MainActivity host) throws InterruptedException {
        final FrameLayout scene = new FrameLayout(host);
        final BackdropSource plane = new BackdropSource(host);
        final Pattern art = new Pattern(host);
        final View pill = new View(host);
        checkPalette(host);
        String fadeResult = checkGradient();
        runner.runOnMainSync(() -> {
            scene.setBackgroundColor(Color.BLACK);
            scene.addView(plane, new FrameLayout.LayoutParams(-1, -1));
            plane.addView(art, new FrameLayout.LayoutParams(-1, -1));
            scene.addView(pill, new FrameLayout.LayoutParams(-1, -1));
            plane.glass(pill, 8, Color.TRANSPARENT, Color.TRANSPARENT);
            host.overlayRoot().addView(scene, new FrameLayout.LayoutParams(host.dp(216), host.dp(96), Gravity.CENTER));
        });
        try {
            double[] initial = sample(runner, host, scene, false);
            // Read the software material within the first pre-draw after the source changes.
            // PixelCopy below independently checks that the result reaches the real window.
            CountDownLatch frame = new CountDownLatch(1);
            int[] firstPixel = new int[1];
            boolean sampled = Build.VERSION.SDK_INT < 31 || !plane.isHardwareAccelerated();
            runner.runOnMainSync(() -> {
                if (sampled) {
                    plane.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                        @Override public boolean onPreDraw() {
                            plane.getViewTreeObserver().removeOnPreDrawListener(this);
                            Bitmap image = Bitmap.createBitmap(pill.getWidth(), pill.getHeight(), Bitmap.Config.ARGB_8888);
                            pill.getBackground().draw(new Canvas(image));
                            firstPixel[0] = image.getPixel(image.getWidth()/4, image.getHeight()/2);
                            frame.countDown();
                            return true;
                        }
                    });
                }
                art.flipped = true;
                art.invalidate();
            });
            if (sampled && (!frame.await(10, TimeUnit.SECONDS)
                    || Color.blue(firstPixel[0]) - Color.red(firstPixel[0]) < 60)) {
                throw new AssertionError("First pre-draw retained the old backdrop " + Integer.toHexString(firstPixel[0]));
            }
            double[] changed = sample(runner, host, scene, true);
            return String.format(Locale.US,
                    "source before/after red-minus-blue %.1f/%.1f, maximum neighbouring stripe contrast %.1f/%.1f RGB; palette and %s",
                    initial[0], changed[0], initial[1], changed[1], fadeResult)
                    + (sampled ? "; source update visible in the first pre-draw" : "; RenderEffect composed in the window");
        } finally { runner.runOnMainSync(() -> host.overlayRoot().removeView(scene)); }
    }

    private static final class Pattern extends View {
        private final int step;
        private final Paint ink = new Paint();
        boolean flipped;
        Pattern(MainActivity host) { super(host); step = Math.max(2, host.dp(3)); }
        @Override protected void onDraw(Canvas canvas) {
            for (int x = 0; x < getWidth(); x += step) {
                boolean red = (x < getWidth()/2) != flipped;
                int channel = (x / step) % 2 == 0 ? 85 : 245;
                ink.setColor(red ? Color.rgb(channel, 15, 15) : Color.rgb(15, 15, channel));
                canvas.drawRect(x, 0, x + step, getHeight(), ink);
            }
        }
    }

    private static double[] sample(Instrumentation runner, MainActivity host, View view, boolean flipped)
            throws InterruptedException {
        long limit = SystemClock.elapsedRealtime() + 15000;
        double delta = 0, contrast = 0;
        while (SystemClock.elapsedRealtime() < limit) {
            Rect frame = new Rect();
            runner.runOnMainSync(() -> {
                int[] origin = new int[2];
                view.getLocationInWindow(origin);
                frame.set(origin[0], origin[1], origin[0] + view.getWidth(), origin[1] + view.getHeight());
            });
            if (frame.width() <= 0) { SystemClock.sleep(30); continue; }
            Bitmap image = Bitmap.createBitmap(frame.width(), frame.height(), Bitmap.Config.ARGB_8888);
            CountDownLatch ready = new CountDownLatch(1);
            int[] status = {-1};
            PixelCopy.request(host.getWindow(), frame, image, code -> { status[0] = code; ready.countDown(); },
                    new Handler(Looper.getMainLooper()));
            if (!ready.await(8, TimeUnit.SECONDS) || status[0] != PixelCopy.SUCCESS) continue;
            delta = 0; contrast = 0;
            int first = image.getWidth()/6, end = image.getWidth()/3, y = image.getHeight()/2;
            int min = 255, max = 0;
            for (int x = first; x < end; x++) {
                int pixel = image.getPixel(x, y);
                int level = flipped ? Color.blue(pixel) : Color.red(pixel);
                min = Math.min(min, level); max = Math.max(max, level);
                delta += Color.red(pixel) - Color.blue(pixel);
            }
            delta /= end - first;
            contrast = max - min;
            if ((flipped ? delta < -60 : delta > 60) && contrast < 45) return new double[]{delta,contrast};
            SystemClock.sleep(30);
        }
        throw new AssertionError("Frost did not follow artwork. RGB delta=" + delta + ", stripe contrast=" + contrast);
    }

    private static String checkGradient() {
        Bitmap bitmap = Bitmap.createBitmap(8, 256, Bitmap.Config.ARGB_8888);
        double maxStep = 0, maxReversal = 0;
        int minLevels = 256;
        for (boolean top : new boolean[]{true, false}) {
            bitmap.eraseColor(Color.TRANSPARENT);
            Drawable fade = ChromeFade.gradient(0xff526ea0, top);
            fade.setBounds(0, 0, 8, 256);
            fade.draw(new Canvas(bitmap));
            double previous = 255;
            boolean[] levels = new boolean[256];
            for (int y = 0; y < 256; y++) {
                double alpha = 0;
                for (int x = 0; x < 8; x++)
                    alpha += Color.alpha(bitmap.getPixel(x, top ? y : 255-y)) / 8.0;
                maxReversal = Math.max(maxReversal, alpha - previous);
                maxStep = Math.max(maxStep, previous - alpha);
                levels[(int)Math.round(alpha)] = true;
                previous = alpha;
            }
            int count = 0;
            for (boolean present : levels) if (present) count++;
            minLevels = Math.min(minLevels, count);
            if (previous > 2) throw new AssertionError("Scrim endpoint " + previous);
        }
        String sample = String.format(Locale.US, "25-stop scrim, %d alpha levels, max step %.2f and reversal %.2f",
                minLevels, maxStep, maxReversal);
        // Android 8 dithers the premultiplied gradient. A one-code reversal is within 8-bit rounding.
        if (maxReversal > 1 || maxStep > 4 || minLevels < 140) throw new AssertionError(sample);
        return sample;
    }

    private static void checkPalette(MainActivity host) {
        Bitmap image = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(image); canvas.drawColor(0xff80786d);
        Paint p = new Paint(); p.setColor(0xffed2448); canvas.drawRect(0,0,7,20,p);
        int color = ArtworkColor.of(new BitmapDrawable(host.getResources(), image), Color.BLACK);
        if (Color.red(color) - Color.green(color) < 75 || Color.red(color) < 100)
            throw new AssertionError("Chroma lost to neutral matte: " + Integer.toHexString(color));
    }
    private ChromeMaterialChecks() {}
}
