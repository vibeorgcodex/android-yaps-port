package org.vibeorg.yaps;

import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Optional compositor evidence for the second iOS capture set. Runs only in the QA account. */
final class MediaFrameChecks {
    private final Instrumentation runner;
    private final String run = UUID.randomUUID().toString();
    private final StringBuilder evidence = new StringBuilder();
    private MainActivity host;
    private MediaController media;
    private File directory;

    MediaFrameChecks(Instrumentation runner) {
        this.runner = runner;
    }

    String run() throws Exception {
        Context context = runner.getTargetContext();
        host = (MainActivity) runner.startActivitySync(new Intent(context, MainActivity.class)
                .putExtra("qa_session", "regression")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        // Only the test inspects these members. Screens and content use the ordinary action routes.
        media = (MediaController) member("media");
        File external = context.getExternalFilesDir(null);
        require(external != null, "external screenshot storage");
        directory = new File(external, "qa/media-frames-" + run);
        require(directory.mkdirs(), "new evidence directory");
        try {
            await("focused activity", host::hasWindowFocus);
            reader();
            video();
            audio(context);
            return "\nMEDIA_FRAME_DIR=" + directory.getAbsolutePath() + "\n" + evidence.toString();
        } catch (Throwable failed) {
            throw new AssertionError("Partial media capture\nMEDIA_FRAME_DIR=" + directory.getAbsolutePath()
                    + "\n" + evidence, failed);
        } finally {
            runner.runOnMainSync(host::finish);
        }
    }

    private void reader() throws Exception {
        Catalog.Item book = new Catalog(host).local().stream().filter(v -> "open-tolstoy-prisoner".equals(v.id))
                .findFirst().orElseThrow(() -> new AssertionError("bundled full Russian book"));
        host.sessionPreferences("reader").edit().remove("position:" + book.key()).commit();
        String fullText = OpenMedia.bookText(host, book).trim();
        require(fullText.length() > 10_000, "full story, including its ending");
        runner.runOnMainSync(() -> host.openRecent(book));
        Dialog dialog = (Dialog) member("readerDialog");
        View root = dialog.getWindow().getDecorView();
        ScrollView scroll = (ScrollView) find(root, v -> v instanceof ScrollView);
        require(scroll != null, "native reader scroll view");
        await("offline reader text, fresh position and visible controls", () ->
                scroll.getScrollY() == 0 && scroll.canScrollVertically(1) && settled(root, "Закрыть")
                        && settled(root, "Закладки") && find(root, v -> v instanceof TextView
                        && ((TextView) v).getText().toString().trim().equals(fullText)) != null);
        frame("reader-before");
        runner.runOnMainSync(() -> gesture(dialog, .50f, .64f, .50f, .32f));
        await("reader scrolls and hides controls", () -> scroll.getScrollY() > host.dp(60)
                && !control(root, "Закрыть").isShown());
        runner.runOnMainSync(() -> gesture(dialog, .5f, .5f, .5f, .5f));
        await("reader restores controls above scrolled text", () -> scroll.getScrollY() > host.dp(60)
                && settled(root, "Закрыть") && settled(root, "Закладки"));
        runner.runOnMainSync(() -> {
            evidence.append("reader_full_chars=").append(fullText.length())
                    .append("\nreader_scroll_px=").append(scroll.getScrollY())
                    .append(" reader_window_px=").append(root.getWidth()).append('x').append(root.getHeight())
                    .append("\n");
            noteBounds("reader_close", control(root, "Закрыть"));
            noteBounds("reader_bookmark", control(root, "Закладки"));
        });
        frame("reader-after");
        runner.runOnMainSync(() -> control(root, "Закрыть").performClick());
        await("reader closed", host::hasWindowFocus);
    }

    private void video() throws Exception {
        Catalog.Item film = new Catalog(host).local().stream().filter(v -> "yura".equals(v.id))
                .findFirst().orElseThrow(() -> new AssertionError("catalog film from the iOS recording"));
        host.sessionPreferences("media_positions").edit().remove(film.key()).commit();
        int encodedDuration = PreviewSamples.durationMs(host, OpenMedia.videoSource(film), "video");
        runner.runOnMainSync(() -> host.openRecent(film));
        await("native film dialog and decoded playback", () -> !host.hasWindowFocus() && media.isPlaying()
                && media.positionMs() >= 400 && Math.abs(media.durationMs() - encodedDuration) <= 250);
        Dialog dialog = existingPlayer();
        View root = dialog.getWindow().getDecorView();
        // Start the same fresh chrome interval as the iOS recording. An already visible
        // transport may be one frame from auto-hide by the time the compositor responds.
        runner.runOnMainSync(() -> {
            if (control(root, "Вперёд на 10 секунд").isShown()) gesture(dialog, .32f, .40f, .32f, .40f);
        });
        await("movie controls are concealed before user reveals them", () -> !control(root, "Вперёд на 10 секунд").isShown());
        runner.runOnMainSync(() -> gesture(dialog, .32f, .40f, .32f, .40f));
        await("visible film transport", () -> fullyVisible(control(root, "Пауза"))
                && fullyVisible(control(root, "Вперёд на 10 секунд")));
        frame("video-playing");
        // Capturing a software compositor can take most of a short clip. Start the independent
        // transport check near the beginning, with enough playback left to tap Pause.
        runner.runOnMainSync(() -> {
            media.seek(1000);
            if (!media.isPlaying()) media.play(film);
        });
        await("decoded film active before pressing Pause", () -> media.isPlaying() && media.positionMs() < 8000);
        runner.runOnMainSync(() -> {
            if (!control(root, "Пауза").isShown()) gesture(dialog, .32f, .40f, .32f, .40f);
            require(control(root, "Пауза").performClick(), "Pause button accepted click");
        });
        await("decoded film stops on Pause", () -> !media.isPlaying());
        runner.runOnMainSync(() -> {
            if (!control(root, "Играть").isShown()) gesture(dialog, .32f, .40f, .32f, .40f);
        });
        await("paused film exposes Play", () -> control(root, "Играть").isShown());
        runner.runOnMainSync(() -> media.seek(1000));
        await("preview paused at first second", () -> Math.abs(media.positionMs() - 1000) <= 250);
        int[] from = new int[1];
        runner.runOnMainSync(() -> {
            from[0] = media.positionMs();
            require(control(root, "Вперёд на 10 секунд").performClick(), "forward button");
        });
        await("player seeks ten seconds of real film", () -> Math.abs(media.positionMs() - from[0] - 10_000) <= 350);
        runner.runOnMainSync(() -> evidence.append("film_seek_ms=").append(from[0]).append(" -> ")
                .append(media.positionMs()).append("\nfilm_preview_duration_ms=").append(encodedDuration).append("\n"));
        frame("video-seek");
        runner.runOnMainSync(dialog::dismiss);
        await("film closed", host::hasWindowFocus);
    }

    private void audio(Context context) throws Exception {
        Catalog.Item fixture = new Catalog(context).local().stream().filter(v -> "track".equals(v.type)
                        && v.media.startsWith("asset:///media/open/"))
                .findFirst().orElseThrow(() -> new AssertionError("bundled music preview"));
        Catalog.Item audio = Catalog.Item.fromJson(fixture.toJson().put("id", "qa-frame-audio-" + run));
        runner.runOnMainSync(() -> host.openRecent(audio));
        await("audio plays in mini-player", () -> host.hasWindowFocus() && media.isPlaying()
                && host.findViewById(R.id.mini_player).isShown());
        runner.runOnMainSync(() -> host.findViewById(R.id.mini_player).performClick());
        await("music sheet owns focus", () -> !host.hasWindowFocus());
        Dialog dialog = existingPlayer();
        View root = dialog.getWindow().getDecorView();
        await("sheet expanded while playing", () -> media.isPlaying() && settled(root, "Пауза"));
        frame("player-playing");
        runner.runOnMainSync(() -> control(root, "Пауза").performClick());
        await("music paused", () -> !media.isPlaying() && settled(root, "Играть"));
        SystemClock.sleep(600); // The source cover changes scale over 500 ms on pause.
        frame("player-paused");
        runner.runOnMainSync(dialog::dismiss);
    }

    private Dialog existingPlayer() {
        Dialog[] current = new Dialog[1];
        runner.runOnMainSync(() -> current[0] = media.showPlayer());
        require(current[0] != null && current[0].isShowing(), "existing full player");
        return current[0];
    }

    private Object member(String name) throws Exception {
        Field field = MainActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(host);
    }

    private void noteBounds(String name, View view) {
        int[] location = new int[2];
        view.getLocationInWindow(location);
        evidence.append(name).append("_px=").append(location[0]).append(',').append(location[1])
                .append(' ').append(view.getWidth()).append('x').append(view.getHeight()).append("\n");
    }

    private void frame(String name) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 12_000;
        int attempts = 0;
        do {
            attempts++;
            Bitmap image = runner.getUiAutomation().takeScreenshot();
            try {
                if (image != null && image.getConfig() == Bitmap.Config.HARDWARE) {
                    Bitmap readable = image.copy(Bitmap.Config.ARGB_8888, false);
                    image.recycle();
                    image = readable;
                }
                if (image != null && hasInteriorContent(image)) {
                    try (FileOutputStream file = new FileOutputStream(new File(directory, name + ".png"))) {
                        require(image.compress(Bitmap.CompressFormat.PNG, 100, file), "encode " + name);
                    }
                    evidence.append(name).append("_px=").append(image.getWidth()).append('x').append(image.getHeight())
                            .append(" capture_attempts=").append(attempts).append("\n");
                    return;
                }
                if (image != null && SystemClock.elapsedRealtime() >= deadline - 550) {
                    try (FileOutputStream file = new FileOutputStream(new File(directory, name + "-rejected.png"))) {
                        image.compress(Bitmap.CompressFormat.PNG, 100, file);
                    }
                }
            } finally {
                if (image != null) image.recycle();
            }
            SystemClock.sleep(250);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("no shaded and illuminated app content in " + name + " after " + attempts + " captures");
    }

    private static boolean hasInteriorContent(Bitmap image) {
        int width = image.getWidth(), height = image.getHeight();
        if (width <= 100 || height <= 100) return false;
        int dark = 0, lit = 0;
        // The inset keeps system bars and letterboxing out of the visibility measurement.
        for (int y = height / 8; y < height - height / 8; y += 8) {
            for (int x = width / 8; x < width - width / 8; x += 8) {
                int pixel = image.getPixel(x, y);
                int high = Math.max(Color.red(pixel), Math.max(Color.green(pixel), Color.blue(pixel)));
                if (high < 60) dark++;
                if (high > 110) lit++;
                if (dark > 10 && lit > 10) return true;
            }
        }
        return false;
    }

    private static void gesture(Dialog dialog, float x0, float y0, float x1, float y1) {
        View root = dialog.getWindow().getDecorView();
        boolean tap = x0 == x1 && y0 == y1;
        int steps = tap ? 1 : 9;
        long now = SystemClock.uptimeMillis() - steps * 55L;
        for (int i = 0; i <= steps; i++) {
            float f = tap ? 0 : Math.min(1, i / (float) (steps - 2));
            float x = (x0 + (x1 - x0) * f) * root.getWidth(), y = (y0 + (y1 - y0) * f) * root.getHeight();
            int action = i == 0 ? MotionEvent.ACTION_DOWN : i == steps ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
            MotionEvent event = MotionEvent.obtain(now, now + i * 55L, action, x, y, 0);
            dialog.dispatchTouchEvent(event);
            event.recycle();
        }
    }

    private static boolean settled(View root, String label) {
        View child = control(root, label);
        if (!fullyVisible(child)) return false;
        for (View v = child; v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
            if (Math.abs(v.getTranslationY()) > 1) return false;
        }
        return true;
    }

    private static boolean fullyVisible(View target) {
        if (target == null || !target.isShown() || target.getWidth() <= 0 || target.getHeight() <= 0) return false;
        for (View v = target; v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
            if (v.getAlpha() < .99f) return false;
        }
        return true;
    }

    private static View control(View root, String label) {
        return find(root, v -> label.contentEquals(v.getContentDescription() == null ? "" : v.getContentDescription()));
    }

    private static View find(View view, java.util.function.Predicate<View> predicate) {
        if (predicate.test(view)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View match = find(group.getChildAt(i), predicate);
                if (match != null) return match;
            }
        }
        return null;
    }

    private void await(String condition, BooleanSupplier predicate) {
        long until = SystemClock.elapsedRealtime() + 30_000;
        boolean[] ok = new boolean[1];
        do {
            runner.runOnMainSync(() -> ok[0] = predicate.getAsBoolean());
            if (ok[0]) return;
            SystemClock.sleep(80);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError(condition);
    }

    private static void require(boolean assertion, String label) {
        if (!assertion) throw new AssertionError(label);
    }
}
