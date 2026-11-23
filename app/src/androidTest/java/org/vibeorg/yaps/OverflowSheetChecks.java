package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Drive the book overflow and the track share dialog in the installed application. */
final class OverflowSheetChecks {
    static String run(Instrumentation runner, MainActivity host) throws Exception {
        Catalog.Item book = null, track = null;
        for (Catalog.Item item : new Catalog(host).local()) {
            if ("book".equals(item.type) && OpenMedia.hasBook(item)) book = item;
            if (track == null && "track".equals(item.type)) track = item;
        }
        if (book == null || track == null) throw new AssertionError("Missing catalog fixtures");
        Catalog.Item edition = book, song = track;
        runner.runOnMainSync(() -> host.open(edition));
        tap(runner, "Ещё");
        Rect[] positions = settledRows(runner);
        Rect about = positions[0], sharing = positions[1];
        int row = host.dp(48);
        if (about.height() != row || sharing.top - about.top != row)
            throw new AssertionError("Unexpected book action cell size " + about + ", " + sharing);
        bounds(runner, "Оглавление");
        bounds(runner, "Поиск по книге");
        bounds(runner, "Уже прочитано");
        String bookFrame = capture(runner, "book");
        tap(runner, "Закрыть");
        awaitHost(runner, host);
        runner.runOnMainSync(() -> host.showItemMenu(song));
        bounds(runner, "Нравится");
        bounds(runner, "Добавить в плейлист");
        bounds(runner, "Играть следующим");
        String trackFrame = capture(runner, "track");
        tap(runner, "Поделиться");
        bounds(runner, "Telegram");
        bounds(runner, "WhatsApp");
        bounds(runner, "Ссылка");
        bounds(runner, "Ещё");
        String shareFrame = capture(runner, "share");
        tap(runner, "Ссылка");
        awaitHost(runner, host);
        android.content.ClipboardManager clipboard = host.getSystemService(android.content.ClipboardManager.class);
        String[] copied = {""};
        runner.runOnMainSync(() -> {
            if (clipboard.hasPrimaryClip()) copied[0] = clipboard.getPrimaryClip().getItemAt(0).coerceToText(host).toString();
        });
        if (song.url.isEmpty() ? !copied[0].contains(song.title) : !copied[0].equals(song.url))
            throw new AssertionError("Shared clipboard did not match the selected track");
        return "Book menu row=" + about.height() + "px, step=" + (sharing.top-about.top)
                + "px; track menu and four share channels; clipboard matches selected track"
                + "\n" + bookFrame + "\n" + trackFrame + "\n" + shareFrame;
    }

    private static Rect[] settledRows(Instrumentation runner) {
        long deadline = SystemClock.uptimeMillis() + 20000;
        Rect[] previous = null;
        long stableSince = 0;
        do {
            Rect[] current = {bounds(runner, "О книге"), bounds(runner, "Поделиться")};
            if (previous != null && previous[0].equals(current[0]) && previous[1].equals(current[1])
                    && current[0].bottom <= current[1].top) {
                if (SystemClock.uptimeMillis() - stableSince >= 450) return current;
            } else stableSince = SystemClock.uptimeMillis();
            previous = current;
            SystemClock.sleep(75);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Book sheet did not finish presenting");
    }

    private static void awaitHost(Instrumentation runner, MainActivity host) {
        long end = SystemClock.uptimeMillis() + 12000;
        boolean[] focused = {false};
        do {
            runner.runOnMainSync(() -> focused[0] = host.hasWindowFocus());
            if (focused[0]) return;
            SystemClock.sleep(60);
        } while (SystemClock.uptimeMillis() < end);
        throw new AssertionError("The sheet did not return focus to the activity");
    }

    private static AccessibilityNodeInfo find(Instrumentation runner, String label) {
        long end = SystemClock.uptimeMillis() + 18000;
        do {
            AccessibilityNodeInfo root = runner.getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(label)) {
                    if (node.isVisibleToUser() && node.isClickable() && (label.contentEquals(node.getContentDescription() == null
                            ? "" : node.getContentDescription()) || label.contentEquals(node.getText() == null ? "" : node.getText()))) return node;
                }
            }
            SystemClock.sleep(80);
        } while (SystemClock.uptimeMillis() < end);
        throw new AssertionError("Missing visible action " + label);
    }

    private static Rect bounds(Instrumentation runner, String label) {
        Rect rect = new Rect();
        find(runner, label).getBoundsInScreen(rect);
        return rect;
    }

    private static void tap(Instrumentation runner, String label) {
        if (!find(runner, label).performAction(AccessibilityNodeInfo.ACTION_CLICK)) throw new AssertionError("Tap failed: " + label);
    }

    private static String capture(Instrumentation runner, String name) throws IOException {
        SystemClock.sleep(400);
        Bitmap frame = runner.getUiAutomation().takeScreenshot();
        File file = new File(runner.getTargetContext().getExternalFilesDir(null), "qa-overflow-" + name + ".png");
        if (frame == null) throw new IOException("Missing window " + name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            if (!frame.compress(Bitmap.CompressFormat.PNG,100,out)) throw new IOException("Save failed");
        } finally { frame.recycle(); }
        return "QA_SCREEN_" + name + "=" + file.getAbsolutePath();
    }

    private OverflowSheetChecks() {}
}
