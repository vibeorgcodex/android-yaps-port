package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.SystemClock;
import android.view.View;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.function.Supplier;

final class ScreenCapture {
    static String save(Instrumentation runner, String scope, String name) throws IOException {
        SystemClock.sleep(400);
        return write(runner, scope, name, runner.getUiAutomation().takeScreenshot());
    }

    /** Wait for the compositor to show the white text and button of the requested widget. */
    static String saveWidget(Instrumentation runner, String scope, String name, Supplier<View> widget) throws IOException {
        return saveView(runner, scope, name, widget, false);
    }

    /** Recognise the letter shapes even when a scrolling header dims the shelf title. */
    static String saveHeading(Instrumentation runner, String scope, String name, Supplier<View> heading) throws IOException {
        return saveView(runner, scope, name, heading, true);
    }

    private static String saveView(Instrumentation runner, String scope, String name, Supplier<View> widget, boolean heading) throws IOException {
        long deadline = SystemClock.uptimeMillis() + 20_000;
        double best = -1;
        String last = "unmeasured";
        while (SystemClock.uptimeMillis() < deadline) {
            Bitmap[] expected = new Bitmap[1];
            int[] offset = new int[2], physical = new int[2];
            runner.runOnMainSync(() -> {
                View panel = widget.get();
                if (panel == null || !panel.isShown() || panel.getWidth() < 1 || panel.getHeight() < 1) return;
                panel.getLocationOnScreen(offset);
                android.view.Display.Mode mode = panel.getDisplay().getMode();
                physical[0] = mode.getPhysicalWidth();
                physical[1] = mode.getPhysicalHeight();
                expected[0] = Bitmap.createBitmap(panel.getWidth(), panel.getHeight(), Bitmap.Config.ARGB_8888);
                panel.draw(new Canvas(expected[0]));
            });
            if (expected[0] != null) {
                Bitmap frame = runner.getUiAutomation().takeScreenshot();
                Bitmap readable = frame != null && frame.getConfig() == Bitmap.Config.HARDWARE
                        ? frame.copy(Bitmap.Config.ARGB_8888, false) : frame;
                double match = readable == null ? -1 : labelScore(expected[0], readable, offset, physical, heading);
                if (match > best) {
                    best = match;
                    last = "widget=" + expected[0].getWidth() + "x" + expected[0].getHeight()
                            + " at=" + offset[0] + "," + offset[1]
                            + " window=" + readable.getWidth() + "x" + readable.getHeight();
                }
                if (readable != null && readable != frame) readable.recycle();
                expected[0].recycle();
                if (match >= .78) {
                    String path = write(runner, scope, name, frame);
                    return heading ? path + "\nHeading mask correlation: " + match : path;
                }
                if (frame != null) frame.recycle();
            }
            SystemClock.sleep(200);
        }
        throw new IOException("The compositor did not show " + name + ", match=" + best + ", " + last);
    }

    private static double labelScore(Bitmap widget, Bitmap frame, int[] at, int[] physical, boolean heading) {
        // API 26 can return a virtual-sized screenshot after fitting the logical viewport inside the
        // physical display first. Check that display aspect fit as well as a native 1:1 capture.
        boolean landscape = frame.getWidth() > frame.getHeight();
        float physicalAspect = landscape ? (float) Math.max(physical[0], physical[1]) / Math.min(physical[0], physical[1])
                : (float) Math.min(physical[0], physical[1]) / Math.max(physical[0], physical[1]);
        float ratio = (float) frame.getWidth() / frame.getHeight() / physicalAspect;
        float scaleX = Math.min(1f, ratio), scaleY = Math.min(1f, 1f / ratio);
        int samples = 0, nativeMatches = 0, fittedMatches = 0;
        float cx = frame.getWidth() * .5f, cy = frame.getHeight() * .5f;
        if (heading) return Math.max(glyphCorrelation(widget, frame, at, 1f, 1f), glyphCorrelation(widget, frame, at, scaleX, scaleY));
        for (int y = 1; y < widget.getHeight(); y += 3) {
            for (int x = 1; x < widget.getWidth(); x += 3) {
                int expected = widget.getPixel(x, y);
                if (Color.alpha(expected) < 224 || Math.min(Color.red(expected),
                        Math.min(Color.green(expected), Color.blue(expected))) < 150) continue;
                samples++;
                int screenX = at[0] + x, screenY = at[1] + y;
                if (matches(frame, screenX, screenY, expected)) nativeMatches++;
                if (matches(frame, Math.round(cx + scaleX * (screenX - cx)),
                        Math.round(cy + scaleY * (screenY - cy)), expected)) fittedMatches++;
            }
        }
        return samples < 40 ? -1 : (double) Math.max(nativeMatches, fittedMatches) / samples;
    }

    private static double glyphCorrelation(Bitmap text, Bitmap frame, int[] at, float scaleX, float scaleY) {
        double totalMask = 0, totalLight = 0, squareMask = 0, squareLight = 0, products = 0;
        int count = 0;
        float cx = frame.getWidth() * .5f, cy = frame.getHeight() * .5f;
        for (int y = 0; y < text.getHeight(); y += 2) {
            for (int x = 0; x < text.getWidth(); x += 2) {
                int sx = Math.round(cx + scaleX * (at[0] + x - cx));
                int sy = Math.round(cy + scaleY * (at[1] + y - cy));
                if (sx < 0 || sy < 0 || sx >= frame.getWidth() || sy >= frame.getHeight()) return -1;
                double mask = Color.alpha(text.getPixel(x, y));
                int pixel = frame.getPixel(sx, sy);
                double light = .2126 * Color.red(pixel) + .7152 * Color.green(pixel) + .0722 * Color.blue(pixel);
                totalMask += mask;
                totalLight += light;
                squareMask += mask * mask;
                squareLight += light * light;
                products += mask * light;
                count++;
            }
        }
        double maskVariance = count * squareMask - totalMask * totalMask;
        double lightVariance = count * squareLight - totalLight * totalLight;
        if (maskVariance <= 0 || lightVariance <= 0 || count < 40) return -1;
        return (count * products - totalMask * totalLight) / Math.sqrt(maskVariance * lightVariance);
    }

    private static boolean matches(Bitmap frame, int x, int y, int expected) {
        if (x < 0 || y < 0 || x >= frame.getWidth() || y >= frame.getHeight()) return false;
        int actual = frame.getPixel(x, y);
        return Math.abs(Color.red(actual) - Color.red(expected)) < 36
                && Math.abs(Color.green(actual) - Color.green(expected)) < 36
                && Math.abs(Color.blue(actual) - Color.blue(expected)) < 36;
    }

    private static String write(Instrumentation runner, String scope, String name, Bitmap frame) throws IOException {
        File file = new File(runner.getTargetContext().getExternalFilesDir(null), "qa-" + scope + "-" + name + ".png");
        if (frame == null) throw new IOException("Missing window " + name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            if (!frame.compress(Bitmap.CompressFormat.PNG,100,out)) throw new IOException("Save failed");
        } finally { frame.recycle(); }
        return "QA_SCREEN_" + name + "=" + file.getAbsolutePath();
    }

    private ScreenCapture() {}
}
