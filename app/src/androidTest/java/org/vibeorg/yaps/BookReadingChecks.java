package org.vibeorg.yaps;

import android.app.Dialog;
import android.app.Instrumentation;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageButton;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** End-to-end transport for an unavailable edition, an actual recording, and the two reader panels. */
final class BookReadingChecks {
    static String run(Instrumentation runner, MainActivity host) {
        Catalog catalog = new Catalog(host);
        Catalog.Item work = get(catalog, "technofeudalism");
        Catalog.Item recording = BookVersions.exampleRecording(catalog);
        int titles = 0;
        for (Catalog.Item row : catalog.local()) {
            if (!row.type.equals("book") && !row.type.equals("audiobook")) continue;
            Catalog.Item print = BookVersions.printEdition(catalog, row);
            check(BookVersions.availableAudio(catalog, print, row).playable(), "available audiobook for " + row.key());
            titles++;
        }
        check(titles >= 20, "local print and audio catalogue verified");
        check(BookVersions.usesExample(BookVersions.availableAudio(catalog, work, work), work), "missing edition resolves to the full example");
        runner.runOnMainSync(() -> host.open(work));
        await(() -> onUi(runner, () -> find(host.getWindow().getDecorView(), "Слушать") != null), "book Listen button");
        onUi(runner, () -> find(host.getWindow().getDecorView(), "Слушать").performClick());
        await(() -> node(runner, "Пауза") != null && node(runner, "Положение в аудиокниге") != null, "audiobook decoder started");
        await(() -> node(runner, recording.title) != null, "actual recording title visible");
        check(node(runner, "Пауза").performAction(AccessibilityNodeInfo.ACTION_CLICK), "pause audiobook");
        await(() -> node(runner, "Воспроизвести") != null, "audiobook is paused");
        check(node(runner, "Вперёд на 10 секунд").performAction(AccessibilityNodeInfo.ACTION_CLICK), "seek +10");
        await(() -> {
            AccessibilityNodeInfo elapsed = node(runner, "Положение в аудиокниге");
            return elapsed != null && elapsed.getRangeInfo() != null && elapsed.getRangeInfo().getCurrent() >= 45;
        }, "decoder seeks while paused");
        String audioFrame = saveScreenshot(host, "audio", runner.getUiAutomation().takeScreenshot());
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await(() -> onUi(runner, host::hasWindowFocus), "returned to book detail");
        runner.runOnMainSync(() -> host.open(recording));
        await(() -> onUi(runner, () -> {
            View version = find(host.getWindow().getDecorView(), "Аудиоверсия");
            return version != null && version.isSelected();
        }), "direct audiobook opens its audio edition");

        SharedPreferences readerPrefs = host.sessionPreferences("reader");
        boolean hadNight = readerPrefs.contains("night"), oldNight = readerPrefs.getBoolean("night", true);
        String readerFrame = "";
        String lightFrame = "";
        try {
            for (boolean night : new boolean[]{true, false}) {
                readerPrefs.edit().putBoolean("night", night).apply();
                Dialog reader = onUi(runner, () -> ReaderScreen.show(host, catalog, get(catalog, "open-tolstoy-shark")));
                try {
                    await(() -> onUi(runner, () -> {
                        View root = reader.getWindow().getDecorView();
                        View more = find(root, "Ещё");
                        return more != null && more.isShown() && ((View) more.getParent()).getAlpha() > .99f
                                && findText(root, "Полный текст") != null;
                    }), "reader header and chapter label at scroll zero");
                    onUi(runner, () -> {
                        View root = reader.getWindow().getDecorView();
                        for (String label : new String[]{"Добавить", "Ещё"}) {
                            ImageButton button = (ImageButton) find(root, label);
                            int glyph = button.getWidth() - button.getPaddingLeft() - button.getPaddingRight();
                            check(button.getWidth() >= host.dp(48) && Math.abs(glyph - host.dp(20)) <= 1,
                                    label + " glyph and hit target");
                        }
                        ViewGroup page = (ViewGroup) ((ViewGroup) root.findViewById(android.R.id.content)).getChildAt(0);
                        checkPaperBehind(page.getChildAt(1), find(root, "Ещё"), night ? Color.BLACK : 0xfff6efde);
                        checkPaperBehind(page.getChildAt(2), findText(root, "Полный текст"), night ? Color.BLACK : 0xfff6efde);
                        return true;
                    });
                    String frame = captureReader(runner, host, reader, night);
                    if (night) readerFrame = frame; else lightFrame = frame;
                } finally {
                    runner.runOnMainSync(reader::dismiss);
                }
            }
        } finally {
            SharedPreferences.Editor restore = readerPrefs.edit();
            if (hadNight) restore.putBoolean("night", oldNight); else restore.remove("night");
            restore.apply();
        }
        return titles + " local print/audio entries have playable audio; print and audio edition routes, complete bundled «" + recording.title
                + "», real playback and paused +10s seek, 20dp glyphs / 48dp hit areas, opaque paper behind the header and entire footer chapter label in both themes."
                + "\nQA_SCREEN_audio=" + audioFrame + "\nQA_SCREEN_reader=" + readerFrame + "\nQA_SCREEN_reader-light=" + lightFrame;
    }

    private static View findText(View root, String text) {
        if (root instanceof TextView && text.contentEquals(((TextView) root).getText())) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findText(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void checkPaperBehind(View panel, View label, int color) {
        check(panel.isShown() && panel.getAlpha() > .99f && label != null && label.getHeight() > 0,
                "reader pane and overlaid control are visible");
        int[] control = new int[2], underlay = new int[2];
        label.getLocationInWindow(control);
        panel.getLocationInWindow(underlay);
        int top = control[1] - underlay[1], bottom = top + label.getHeight() - 1;
        check(top >= 0 && bottom < panel.getHeight(), "gradient spans the real label bounds");
        Bitmap image = Bitmap.createBitmap(3, panel.getHeight(), Bitmap.Config.ARGB_8888);
        panel.draw(new Canvas(image));
        for (int y = top; y <= bottom; y++) {
            check(image.getPixel(1, y) == color, "paper fully opaque behind " + label.getClass().getSimpleName() + " at y=" + y);
        }
        image.recycle();
    }

    // RenderThread can still be presenting the entrance transition after the Java views
    // report their final alpha. Check the composed display beside the chapter caption.
    private static String captureReader(Instrumentation runner, MainActivity host, Dialog reader, boolean night) {
        int color = night ? Color.BLACK : 0xfff6efde;
        int[] band = onUi(runner, () -> {
            View label = findText(reader.getWindow().getDecorView(), "Полный текст");
            int[] location = new int[2];
            label.getLocationOnScreen(location);
            return new int[]{location[1], label.getHeight()};
        });
        long deadline = SystemClock.uptimeMillis() + 8_000;
        long stableSince = 0;
        Bitmap previous = null;
        try {
            do {
                Bitmap frame = runner.getUiAutomation().takeScreenshot();
                check(frame != null && band[0] >= 0 && band[0] + band[1] <= frame.getHeight(),
                        "chapter caption in displayed reader");
                if (frame.getConfig() == Bitmap.Config.HARDWARE) {
                    Bitmap readable = frame.copy(Bitmap.Config.ARGB_8888, false);
                    frame.recycle();
                    frame = readable;
                }
                Bitmap strip = Bitmap.createBitmap(frame, 0, band[0], frame.getWidth(), band[1]);
                boolean opaque = hasPaperBesideCaption(strip, color);
                boolean same = previous != null && previous.sameAs(strip);
                if (previous != null) previous.recycle();
                previous = strip;
                long now = SystemClock.uptimeMillis();
                if (!opaque || !same || stableSince == 0) stableSince = now;
                if (opaque && same && now - stableSince >= 240) {
                    return saveScreenshot(host, night ? "reader" : "reader-light", frame);
                }
                frame.recycle();
                SystemClock.sleep(90);
            } while (SystemClock.uptimeMillis() < deadline);
        } finally {
            if (previous != null) previous.recycle();
        }
        throw new AssertionError("Displayed chapter caption never settled on opaque paper, night=" + night);
    }

    private static boolean hasPaperBesideCaption(Bitmap strip, int color) {
        for (int y = 0; y < strip.getHeight(); y++) {
            for (int x = strip.getWidth() * 6 / 10; x < strip.getWidth() * 8 / 10; x++) {
                int pixel = strip.getPixel(x, y);
                if (Math.abs(Color.red(pixel) - Color.red(color)) > 2
                        || Math.abs(Color.green(pixel) - Color.green(color)) > 2
                        || Math.abs(Color.blue(pixel) - Color.blue(color)) > 2) return false;
            }
        }
        return true;
    }

    private static String saveScreenshot(MainActivity host, String name, Bitmap scene) {
        check(scene != null, "displayed " + name + " frame");
        File output = new File(host.getExternalFilesDir(null), "qa-book-" + name + ".png");
        try (FileOutputStream target = new FileOutputStream(output)) {
            check(scene.compress(Bitmap.CompressFormat.PNG, 100, target), "encoded " + name);
        } catch (IOException e) { throw new AssertionError("Unable to save " + name, e); }
        finally { scene.recycle(); }
        return output.toString();
    }

    private static Catalog.Item get(Catalog catalog, String id) {
        for (Catalog.Item item : catalog.local()) if (item.id.equals(id)) return item;
        throw new AssertionError("Missing " + id);
    }

    private static View find(View root, String description) {
        if (description.contentEquals(root.getContentDescription() == null ? "" : root.getContentDescription())) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = find(group.getChildAt(i), description);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static AccessibilityNodeInfo node(Instrumentation runner, String value) {
        return node(runner.getUiAutomation().getRootInActiveWindow(), value);
    }

    private static AccessibilityNodeInfo node(AccessibilityNodeInfo current, String value) {
        if (current == null) return null;
        if (value.equals(String.valueOf(current.getText())) || value.equals(String.valueOf(current.getContentDescription()))) return current;
        for (int i = 0; i < current.getChildCount(); i++) {
            AccessibilityNodeInfo found = node(current.getChild(i), value);
            if (found != null) return found;
        }
        return null;
    }

    private static <T> T onUi(Instrumentation runner, Supplier<T> get) {
        AtomicReference<T> value = new AtomicReference<>();
        runner.runOnMainSync(() -> value.set(get.get()));
        return value.get();
    }

    private static void await(BooleanSupplier predicate, String description) {
        long end = SystemClock.uptimeMillis() + 25_000;
        do {
            if (predicate.getAsBoolean()) return;
            SystemClock.sleep(120);
        } while (SystemClock.uptimeMillis() < end);
        throw new AssertionError(description);
    }

    private static void check(boolean condition, String failure) {
        if (!condition) throw new AssertionError(failure);
    }

    private BookReadingChecks() {}
}
