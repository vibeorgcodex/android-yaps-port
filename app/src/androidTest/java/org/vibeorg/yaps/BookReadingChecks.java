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
import android.widget.ImageView;
import android.view.Gravity;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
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
        String storefront = checkStorefront(runner, host, catalog);
        View root = onUi(runner, () -> host.getWindow().getDecorView());
        runner.runOnMainSync(() -> host.open(work));
        await(() -> onUi(runner, () -> find(host.getWindow().getDecorView(), "Слушать") != null), "book Listen button");
        clickEditionAction(runner, root, "Слушать");
        waitEdition(runner, host, true);
        check(node(runner, "Положение в аудиокниге") == null, "first Listen selects audio without opening player");
        clickEditionAction(runner, root, "Читать");
        waitEdition(runner, host, false);
        clickEditionAction(runner, root, "Слушать");
        waitEdition(runner, host, true);
        clickEditionAction(runner, root, "Слушать");
        await(() -> node(runner, "Пауза") != null && node(runner, "Положение в аудиокниге") != null, "audiobook decoder started");
        await(() -> node(runner, recording.title) != null, "actual recording title visible");
        check(node(runner, "Пауза").performAction(AccessibilityNodeInfo.ACTION_CLICK), "pause audiobook");
        await(() -> node(runner, "Воспроизвести") != null, "audiobook is paused");
        check(node(runner, "Вперёд на 10 секунд").performAction(AccessibilityNodeInfo.ACTION_CLICK), "seek +10");
        await(() -> {
            AccessibilityNodeInfo elapsed = node(runner, "Положение в аудиокниге");
            return elapsed != null && elapsed.getRangeInfo() != null && elapsed.getRangeInfo().getCurrent() >= 45;
        }, "decoder seeks while paused");
        check(node(runner, "Оглавление").performAction(AccessibilityNodeInfo.ACTION_CLICK), "open actual recording chapters");
        await(() -> node(runner, "1. " + recording.title) != null, "contents names the audible chapter");
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await(() -> node(runner, "Положение в аудиокниге") != null, "close chapters to audiobook player");
        String audioFrame = saveScreenshot(host, "audio", runner.getUiAutomation().takeScreenshot());
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await(() -> onUi(runner, host::hasWindowFocus), "returned to book detail");
        runner.runOnMainSync(() -> host.open(recording));
        waitEdition(runner, host, true);
        runner.waitForIdleSync();
        String audioDetail = saveScreenshot(host, "audio-detail", runner.getUiAutomation().takeScreenshot());
        onUi(runner, () -> {
            check(findText(root, Catalog.bindShortWords(get(catalog, "open-tolstoy-shark").description)) != null,
                    "visible synopsis for the same work");
            check(findText(root, "1 глава") != null, "real chapter count uses singular noun in details");
            ViewGroup audience = (ViewGroup) find(root, "— Прослушивания");
            check(audience != null, "unknown audience is shown without fabricated counts");
            TextView unit = (TextView) audience.getChildAt(1);
            check(unit.getLineCount() == 1 && unit.getPaint().measureText(unit.getText().toString()) <= unit.getWidth(),
                    "audience caption fits without wrapping or clipping");
            int[] hoursLocation = new int[2], audienceLocation = new int[2];
            find(root, "0,05 Часов").getLocationOnScreen(hoursLocation);
            audience.getLocationOnScreen(audienceLocation);
            int centre = (hoursLocation[0] + audienceLocation[0] + audience.getWidth()) / 2;
            check(Math.abs(centre - root.getWidth() / 2) <= 1, "equal-width statistics centre on screen");
            ViewGroup count = (ViewGroup) find(root, "0,05 Часов");
            check(count != null && count.getChildCount() == 2, "three-minute recording displayed in hours");
            for (int i = 0; i < count.getChildCount(); i++) {
                check(((TextView) count.getChildAt(i)).getGravity() == Gravity.CENTER, "centered hours value and label");
            }
            View listen = find(root.findViewById(R.id.detail_actions), "Слушать");
            int[] actionLocation = new int[2], chromeLocation = new int[2];
            listen.getLocationOnScreen(actionLocation);
            host.findViewById(R.id.action_bar).getLocationOnScreen(chromeLocation);
            check(actionLocation[1] + listen.getHeight() <= chromeLocation[1],
                    "primary Listen button fits above floating chrome on the initial viewport");
            ViewGroup favorite = host.findViewById(R.id.save_button);
            check(favorite != null && favorite.isLaidOut(), "audiobook favorite in entity toolbar");
            boolean original = favorite.isSelected();
            favorite.performClick();
            check(favorite.isSelected() != original && host.isSaved(recording) != original, "favorite state belongs to recording");
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                check(((ImageView) favorite.getChildAt(0)).getDrawable() instanceof android.graphics.drawable.TransitionDrawable,
                        "animated +/check icon");
            }
            favorite.performClick();
            check(favorite.isSelected() == original && host.isSaved(recording) == original, "restore audiobook favorite");
            return true;
        });
        clickEditionAction(runner, root, "Читать");
        waitEdition(runner, host, false);
        check(onUi(runner, () -> find(root, "3 Страницы") != null && find(root, "— Читатели") != null),
                "printed page range and unreported readership");
        String printDetail = capturePrintCover(runner, host, root);
        clickEditionAction(runner, root, "Читать");
        await(() -> node(runner, "Полный текст") != null, "second Read opens matching printed work");
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await(() -> onUi(runner, host::hasWindowFocus), "return to printed work after reader");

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
                        View readerRoot = reader.getWindow().getDecorView();
                        View more = find(readerRoot, "Ещё");
                        return more != null && more.isShown() && ((View) more.getParent()).getAlpha() > .99f
                                && findText(readerRoot, "Полный текст") != null;
                    }), "reader header and chapter label at scroll zero");
                    onUi(runner, () -> {
                        View readerRoot = reader.getWindow().getDecorView();
                        for (String label : new String[]{"Добавить", "Ещё"}) {
                            ImageButton button = (ImageButton) find(readerRoot, label);
                            int glyph = button.getWidth() - button.getPaddingLeft() - button.getPaddingRight();
                            check(button.getWidth() >= host.dp(48) && Math.abs(glyph - host.dp(20)) <= 1,
                                    label + " glyph and hit target");
                        }
                        ViewGroup page = (ViewGroup) ((ViewGroup) readerRoot.findViewById(android.R.id.content)).getChildAt(0);
                        checkPaperBehind(page.getChildAt(1), find(readerRoot, "Ещё"), night ? Color.BLACK : 0xfff6efde);
                        checkPaperBehind(page.getChildAt(2), findText(readerRoot, "Полный текст"), night ? Color.BLACK : 0xfff6efde);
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
                + "\nQA_SCREEN_audio-storefront=" + storefront + "\nQA_SCREEN_audio-detail=" + audioDetail + "\nQA_SCREEN_print-detail=" + printDetail
                + "\nQA_SCREEN_audio=" + audioFrame + "\nQA_SCREEN_reader=" + readerFrame + "\nQA_SCREEN_reader-light=" + lightFrame;
    }

    private static String checkStorefront(Instrumentation runner, MainActivity host, Catalog catalog) {
        View root = onUi(runner, () -> host.getWindow().getDecorView());
        onUi(runner, () -> host.findViewById(R.id.tab_books).performClick());
        await(() -> onUi(runner, () -> findText(root, "Аудиокниги") != null), "books service subnavigation");
        onUi(runner, () -> findText(root, "Аудиокниги").performClick());
        await(() -> onUi(runner, () -> {
            View square = host.findViewById(R.id.service_book_cover);
            return square != null && square.getWidth() > 0 && square.getWidth() == square.getHeight()
                    && findText(root, "Русская поэзия") != null && findText(root, "Рассказы Льва Толстого") != null;
        }), "square hero and populated audiobook storefront shelves");
        runner.waitForIdleSync();
        String frame = saveScreenshot(host, "audio-storefront", runner.getUiAutomation().takeScreenshot());
        String featured = onUi(runner, () -> host.findViewById(R.id.service_book_cover).getContentDescription().toString());
        onUi(runner, () -> find(root, "Слушать").performClick());
        await(() -> node(runner, featured) != null && node(runner, "Положение в аудиокниге") != null
                && node(runner, "Пауза") != null, "storefront Listen launches featured recording");
        check(node(runner, "Пауза").performAction(AccessibilityNodeInfo.ACTION_CLICK), "pause featured recording");
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await(() -> onUi(runner, host::hasWindowFocus), "return to audiobook storefront");
        onUi(runner, () -> {
            View heading = findText(root, "Русская поэзия");
            while (heading != null && !heading.isClickable()) {
                heading = heading.getParent() instanceof View ? (View) heading.getParent() : null;
            }
            check(heading != null, "expandable audio shelf");
            return heading.performClick();
        });
        Catalog.Item poem = get(catalog, "open-reading-crow");
        await(() -> onUi(runner, () -> {
            View grid = host.findViewById(R.id.expanded_shelf);
            return grid != null && find(grid, poem.title) != null;
        }), "real poem in expanded shelf");
        onUi(runner, () -> find(host.findViewById(R.id.expanded_shelf), poem.title).performClick());
        waitEdition(runner, host, true);
        check(onUi(runner, () -> findText(root, poem.title) != null), "matching audiobook edition from storefront");
        return frame;
    }

    private static void clickEditionAction(Instrumentation runner, View root, String action) {
        check(onUi(runner, () -> find(root.findViewById(R.id.detail_actions), action).performClick()), action);
    }

    private static void waitEdition(Instrumentation runner, MainActivity host, boolean audio) {
        await(() -> onUi(runner, () -> {
            View version = find(host.getWindow().getDecorView(), audio ? "Аудиоверсия" : "Текстовая версия");
            return host.hasWindowFocus() && version != null && version.getWidth() > 0 && version.isSelected()
                    && version.getScaleX() == 1f;
        }), audio ? "audio edition selected and centered" : "print edition selected and centered");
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

    private static String capturePrintCover(Instrumentation runner, MainActivity host, View root) {
        // The two edition views change size in the same animation. Wait for the displayed
        // pixels to show the real print artwork at its final bounds, not an earlier layer.
        final int side = 7;
        int[] expected = onUi(runner, () -> {
            ViewGroup paper = (ViewGroup) find(root, "Текстовая версия");
            int[] origin = new int[2];
            paper.getLocationOnScreen(origin);
            ImageView image = (ImageView) paper.getChildAt(0);
            android.graphics.drawable.Drawable drawable = image.getDrawable();
            check(drawable instanceof android.graphics.drawable.BitmapDrawable, "decoded original printed cover");
            Bitmap cover = ((android.graphics.drawable.BitmapDrawable) drawable).getBitmap();
            int w = paper.getWidth(), h = paper.getHeight();
            float scale = Math.max(w / (float) cover.getWidth(), h / (float) cover.getHeight());
            int[] points = new int[side * side * 3];
            for (int y = 0, j = 0; y < side; y++) for (int x = 0; x < side; x++) {
                int lx = Math.round(w * (.25f + x * .08f)), ly = Math.round(h * (.20f + y * .10f));
                points[j++] = origin[0] + lx;
                points[j++] = origin[1] + ly;
                int sourceX = Math.round((lx - w / 2f) / scale + cover.getWidth() / 2f);
                int sourceY = Math.round((ly - h / 2f) / scale + cover.getHeight() / 2f);
                int px = cover.getPixel(sourceX, sourceY);
                points[j++] = Color.rgb((Color.red(px) * 214 + 128 * 41) / 255,
                        (Color.green(px) * 214 + 128 * 41) / 255, (Color.blue(px) * 214 + 128 * 41) / 255);
            }
            return points;
        });
        long until = SystemClock.uptimeMillis() + 8_000;
        int lastError = -1, consecutive = 0;
        do {
            Bitmap shot = runner.getUiAutomation().takeScreenshot();
            if (shot.getConfig() == Bitmap.Config.HARDWARE) {
                Bitmap readable = shot.copy(Bitmap.Config.ARGB_8888, false);
                shot.recycle();
                shot = readable;
            }
            int delta = 0;
            for (int j = 0; j < expected.length; j += 3) {
                int sample = shot.getPixel(expected[j], expected[j+1]), source = expected[j+2];
                delta += Math.abs(Color.red(sample) - Color.red(source)) + Math.abs(Color.green(sample) - Color.green(source))
                        + Math.abs(Color.blue(sample) - Color.blue(source));
            }
            lastError = delta / (3 * side * side);
            consecutive = lastError <= 12 ? consecutive + 1 : 0;
            if (consecutive >= 2) return saveScreenshot(host, "print-detail", shot);
            shot.recycle();
            SystemClock.sleep(120);
        } while (SystemClock.uptimeMillis() < until);
        throw new AssertionError("printed cover pixels did not settle; mean RGB error " + lastError);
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
        FutureTask<T> task = new FutureTask<>(get::get);
        runner.runOnMainSync(task);
        try { return task.get(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
        catch (ExecutionException e) { throw new AssertionError(e.getCause()); }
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
