package org.vibeorg.yaps;

import android.app.Dialog;
import android.app.Instrumentation;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.view.PixelCopy;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** The same paused queue is dragged with a pointer in the two different player windows. */
final class MusicControlChecks {
    private final Instrumentation runner;
    private final MainActivity host;
    private String swipeFrame;
    private MusicControlChecks(Instrumentation runner, MainActivity host) {
        this.runner = runner;
        this.host = host;
    }

    static String run(Instrumentation runner, MainActivity host) {
        return new MusicControlChecks(runner, host).verify();
    }

    private String verify() {
        Catalog catalog = new Catalog(host);
        List<Catalog.Item> all = catalog.local();
        Catalog.Item first = all.stream().filter(t -> t.id.equals("open-macleod-outfoxing")).findFirst().get();
        Catalog.Item second = all.stream().filter(t -> t.id.equals("open-holizna-funky")).findFirst().get();
        java.util.ArrayList<Catalog.Item> queue = new java.util.ArrayList<>(Arrays.asList(first, second));
        for (Catalog.Item track : all) {
            if ("track".equals(track.type) && track.media.startsWith("asset:") && track != first && track != second) queue.add(track);
        }
        runner.runOnMainSync(() -> host.playSearchResult(first, queue));
        await("actual AAC playback", host::chromeMusicPlaying);
        runner.runOnMainSync(host::toggleChromePlayer);
        await("paused expanded mini-player", () -> !host.chromeMusicPlaying() && mini().getWidth() > host.dp(100));
        runner.runOnMainSync(() -> finder().performClick());
        await("first tap expands search and collapses player", () -> finder().getWidth() > host.dp(140)
                && mini().getWidth() == host.dp(BottomChromeView.BAR_HEIGHT));
        runner.runOnMainSync(() -> mini().performClick());
        await("tapping round player restores expanded width", () -> mini().getWidth() > host.dp(140)
                && finder().getWidth() == host.dp(BottomChromeView.BAR_HEIGHT));
        drag(() -> mini(), true, () -> {
            View next = find(mini(), v -> v instanceof TextView && second.title.contentEquals(((TextView)v).getText()));
            View from = find(mini(), v -> v instanceof TextView && first.title.contentEquals(((TextView)v).getText()));
            if (next == null || from == null) throw new AssertionError("A neighboring track face must enter during drag");
            int[] before = new int[2], after = new int[2], origin = new int[2];
            from.getLocationInWindow(before); next.getLocationInWindow(after); mini().getLocationInWindow(origin);
            if (before[0] >= after[0] || after[0] >= origin[0] + mini().getWidth()
                    || !((View)from.getParent().getParent()).getGlobalVisibleRect(new Rect())
                    || !((View)next.getParent().getParent()).getGlobalVisibleRect(new Rect()))
                throw new AssertionError("Outgoing and incoming track faces must both be visible during the drag");
        });
        await("mini-page commits without playback", () -> host.chromeMusic().key().equals(second.key()) && !host.chromeMusicPlaying());
        Dialog player = main(host::openChromePlayer);
        try {
            View root = player.getWindow().getDecorView();
            Supplier<View> carousel = () -> find(root, v -> v instanceof TrackSwipeView);
            await("full player sleeves are laid out", () -> carousel.get() != null && carousel.get().getWidth() > 0);
            drag(carousel, false, () -> {
                View cover = ((ViewGroup)carousel.get()).getChildAt(2);
                if (cover.getTranslationX() < host.dp(40)) throw new AssertionError("Current sleeve did not follow the finger");
            });
            await("previous sleeve restores first track while paused", () -> host.chromeMusic().key().equals(first.key()) && !host.chromeMusicPlaying());
            drag(carousel, true, null);
            await("next sleeve restores second track while paused", () -> host.chromeMusic().key().equals(second.key()) && !host.chromeMusicPlaying());
            await("queue rows create a scrollable player after the new sleeve is laid out", () -> {
                View content = find(root, v -> v instanceof ScrollView);
                return content != null && content.isLaidOut() && content.canScrollVertically(1);
            });
            runner.runOnMainSync(() -> ((ScrollView)find(root, v -> v instanceof ScrollView)).scrollTo(0, host.dp(220)));
            await("player header shows a tall cover-coloured gradient", () -> {
                View shade = find(root, v -> v instanceof ChromeFade);
                View down = find(root, v -> "Свернуть".equals(v.getContentDescription()));
                View devices = find(root, v -> "Слушать на другом устройстве".equals(v.getContentDescription()));
                return shade != null && shade.getHeight() >= host.dp(120)
                        && shade.getAlpha() >= .99f && shade.getBackground() instanceof android.graphics.drawable.BitmapDrawable
                        && glyphSize(down) >= host.dp(24) && glyphSize(devices) >= host.dp(24);
            });
            runner.runOnMainSync(() -> ((ScrollView)find(root, v -> v instanceof ScrollView)).scrollTo(0, 0));
            await("player header clears at top", () -> find(root, v -> v instanceof ChromeFade).getAlpha() <= .01f);
        } finally {
            runner.runOnMainSync(player::dismiss);
        }
        Catalog.Item station = new Catalog.Item("qa-jazz", "station", "Jazz", "", "", "", "", "");
        runner.runOnMainSync(() -> host.playStation(station));
        await("station starts real packaged audio", () -> host.isStationPlaying(station) && host.chromeMusic().media.startsWith("asset:"));
        runner.runOnMainSync(() -> host.playStation(station));
        await("same station pauses", () -> !host.chromeMusicPlaying());
        long recoveredMs = checkUnavailableStationPreview(catalog, first);
        runner.runOnMainSync(() -> finder().performClick());
        await("expanded search available", () -> mini().getWidth() == host.dp(BottomChromeView.BAR_HEIGHT));
        runner.runOnMainSync(() -> finder().performClick());
        await("second search tap enters query screen", () -> host.findViewById(R.id.search_query) != null);
        return "Swapped search and mini-player, opened search on second tap; outgoing and incoming mini-player faces coexist during drag. "
                + "Paused full player changed tracks both ways, tall three-colour header appeared on scroll with 24 dp glyphs. "
                + "Station started a bundled AAC and paused on second tap. "
                + "Rejected preview switched to a real local track in " + recoveredMs + " ms."
                + "\nQA_MINI_DRAG=" + swipeFrame;
    }

    private long checkUnavailableStationPreview(Catalog catalog, Catalog.Item local) {
        Catalog.Item missing = new Catalog.Item("qa-unavailable-preview", "track", "Нет превью", "",
                "", "", "https://example.invalid/preview", "");
        MediaController decoder = main(() -> new MediaController(host, catalog, null));
        try {
            long start = SystemClock.elapsedRealtime();
            runner.runOnMainSync(() -> decoder.playStationQueue(Arrays.asList(missing, local)));
            await("rejected station preview falls back with real playback and the correct track identity",
                    () -> decoder.current().key().equals(local.key()) && decoder.isPlaying() && decoder.positionMs() > 0);
            return SystemClock.elapsedRealtime() - start;
        } finally {
            runner.runOnMainSync(decoder::close);
        }
    }

    private View mini() { return host.findViewById(R.id.mini_player); }
    private View finder() { return host.findViewById(R.id.search_button); }

    private int glyphSize(View view) {
        if (!(view instanceof ImageView)) return 0;
        return Math.min(view.getWidth() - view.getPaddingLeft() - view.getPaddingRight(),
                view.getHeight() - view.getPaddingTop() - view.getPaddingBottom());
    }

    private void drag(Supplier<View> locate, boolean left, Runnable intermediate) {
        View target = main(locate);
        View root = main(target::getRootView);
        int[] origin = main(() -> { int[] point = new int[2]; target.getLocationInWindow(point); return point; });
        float y = origin[1] + target.getHeight() * .5f;
        float from = left ? .68f : .18f, to = left ? .18f : .68f;
        long start = SystemClock.uptimeMillis();
        for (int i = 0; i <= 6; i++) {
            int action = i == 0 ? MotionEvent.ACTION_DOWN : i == 6 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
            float x = origin[0] + target.getWidth() * (from + (to - from) * i / 6);
            runner.runOnMainSync(() -> {
                MotionEvent event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0);
                root.dispatchTouchEvent(event);
                event.recycle();
            });
            if (i == 3 && intermediate != null) {
                CountDownLatch drawn = new CountDownLatch(1);
                runner.runOnMainSync(() -> root.postOnAnimation(() -> root.postOnAnimation(drawn::countDown)));
                awaitFrame(drawn);
                runner.runOnMainSync(intermediate);
                if (target.getId() == R.id.mini_player) saveMiniFrame();
            }
        }
    }

    private void saveMiniFrame() {
        Rect area = main(() -> {
            View row = host.findViewById(R.id.action_bar);
            int[] location = new int[2]; row.getLocationInWindow(location);
            return new Rect(location[0], location[1], location[0]+row.getWidth(), location[1]+row.getHeight());
        });
        Bitmap image = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888);
        CountDownLatch copied = new CountDownLatch(1);
        int[] status = {-1};
        runner.runOnMainSync(() -> PixelCopy.request(host.getWindow(), area, image, result -> {
            status[0] = result; copied.countDown();
        }, new Handler(Looper.getMainLooper())));
        awaitFrame(copied);
        if (status[0] != PixelCopy.SUCCESS) throw new AssertionError("Mini-player PixelCopy " + status[0]);
        File frame = new File(host.getExternalFilesDir(null), "qa-mini-drag.png");
        try (FileOutputStream out = new FileOutputStream(frame)) {
            if (!image.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new AssertionError("Cannot save swipe frame");
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        } finally {
            image.recycle();
        }
        swipeFrame = frame.getAbsolutePath();
    }

    private static void awaitFrame(CountDownLatch latch) {
        try {
            if (!latch.await(12, TimeUnit.SECONDS)) throw new AssertionError("Player window did not present a frame");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static View find(View root, Predicate<View> filter) {
        if (root == null || root.getVisibility() != View.VISIBLE) return null;
        if (filter.test(root)) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)root;
            for (int n=0; n<group.getChildCount(); n++) {
                View result = find(group.getChildAt(n), filter);
                if (result != null) return result;
            }
        }
        return null;
    }

    private <T> T main(Supplier<T> action) {
        FutureTask<T> task = new FutureTask<>(action::get);
        runner.runOnMainSync(task);
        try { return task.get(); }
        catch (Exception error) { throw new AssertionError(error); }
    }

    private void await(String label, Supplier<Boolean> condition) {
        long deadline = SystemClock.uptimeMillis() + 16000;
        do {
            if (main(condition)) return;
            SystemClock.sleep(60);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError(label);
    }
}
