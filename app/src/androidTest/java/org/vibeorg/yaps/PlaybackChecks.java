package org.vibeorg.yaps;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

final class PlaybackChecks {
    private final Instrumentation instrumentation;
    private MediaController media;

    PlaybackChecks(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
    }

    String run() throws Exception {
        Context context = instrumentation.getTargetContext();
        Catalog catalog = new Catalog(context);
        String suffix = UUID.randomUUID().toString();
        Catalog.Item audio = fixture(catalog, "open-macleod-outfoxing");
        Catalog.Item other = fixture(catalog, "open-holizna-funky");
        Catalog.Item video = fixture(catalog, "open-film-sintel");
        Catalog.Item book = fixture(catalog, "open-tolstoy-jump");
        Catalog.Item reading = fixture(catalog, "open-reading-jump");
        Catalog.Item film = Catalog.Item.fromJson(fixture(catalog, "kp-42664").toJson()
                .put("duration", 7200).put("position", 2880));
        MainActivity activity = (MainActivity) instrumentation.startActivitySync(new Intent(context, MainActivity.class)
                .putExtra("qa_session", "regression").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        SharedPreferences library = activity.sessionPreferences("library");
        String oldRecents = library.getString("recent", "[]");
        SharedPreferences positions = activity.sessionPreferences("media_positions");
        positions.edit().remove(audio.key()).remove(other.key()).remove(reading.key())
                .remove(video.key()).remove(film.key()).commit();
        try {
            await("Activity has focus for playback", activity::hasWindowFocus);
            String inventory = PreviewSamples.verifyCatalog(activity, catalog);
            instrumentation.runOnMainSync(() -> {
                media = new MediaController(activity, catalog, null);
                media.play(audio);
            });
            await("AAC playback advances", () -> media.isPlaying() && media.positionMs() >= 600);
            int audioDuration = read(media::durationMs);
            check(Math.abs(audioDuration - PreviewSamples.durationMs(activity, audio.media, "audio")) <= 250,
                    "AAC duration " + audioDuration);
            int pausedAt = pauseAndCheck();

            int audioSeek = 7000;
            instrumentation.runOnMainSync(() -> media.seek(audioSeek));
            await("AAC seek reaches 7 s", () -> Math.abs(media.positionMs() - audioSeek) <= 250);
            instrumentation.runOnMainSync(() -> {
                media.close();
                media = new MediaController(activity, catalog, null);
                media.play(audio);
            });
            await("AAC resumes near persisted seek", () -> media.isPlaying()
                    && media.positionMs() >= audioSeek && media.positionMs() < audioSeek + 3000);
            int resumedAt = read(media::positionMs);
            checkQueueMovement(audio, other);
            checkOfflineMusic(suffix);
            check(book.id.equals(reading.relatedId), "narration belongs to the selected print book");
            instrumentation.runOnMainSync(() -> media.play(reading));
            await("audiobook narration plays", () -> media.isPlaying() && media.positionMs() >= 500);
            check(Math.abs(read(media::durationMs) - PreviewSamples.durationMs(activity, reading.media, "audio")) <= 250,
                    "narration displays its decoded duration");

            instrumentation.runOnMainSync(() -> {
                media.play(video);
                media.showPlayer();
            });
            await("H.264 playback advances", () -> media.isPlaying() && media.positionMs() >= 500);
            int videoDuration = read(media::durationMs);
            check(Math.abs(videoDuration - PreviewSamples.durationMs(activity, video.media, "video")) <= 250,
                    "H.264 duration " + videoDuration);
            int videoAt = pauseAndCheck();
            int videoSeek = Math.min(videoDuration - 500, videoAt + 10_000);
            instrumentation.runOnMainSync(() -> media.seek(videoSeek));
            await("H.264 seek reaches target", () -> Math.abs(media.positionMs() - videoSeek) <= 400);
            int videoAfterSeek = read(media::positionMs);
            instrumentation.runOnMainSync(media::close);

            int filmDuration = checkMoviePreview(activity, catalog, film);
            Dialog[] reader = new Dialog[1];
            try {
                instrumentation.runOnMainSync(() -> reader[0] = ReaderScreen.show(activity, catalog, book));
                String fullText = OpenMedia.bookText(activity, book).trim();
                check(fullText.length() > 2000, "complete story packaged");
                await("offline reader renders Tolstoy from beginning to end", () -> containsText(
                        reader[0].getWindow().getDecorView(), fullText));
                checkReaderChrome(reader[0]);
            } finally {
                if (reader[0] != null) instrumentation.runOnMainSync(reader[0]::dismiss);
            }
            verifyMiniPlayer(activity, audio);
            checkMiniPager(activity, audio, other);
            return String.format(Locale.ROOT, "audio %d ms, paused at %d ms, resumed at %d ms, "
                            + "video %d ms, seek %d → %d ms, full text and matching audiobook played, "
                            + "cyclic queue preserves pause, unavailable music is paused, "
                            + "historical 40%% resumes at 40%% of decoded film preview %d ms, accepts ±10 s and plays past 29 s, "
                            + "reader hides and restores its controls, mini-player toggles playback, "
                            + "left/right mini-player swipes preserve pause. %s",
                    audioDuration, pausedAt, resumedAt, videoDuration, videoAt, videoAfterSeek, filmDuration, inventory);
        } finally {
            instrumentation.runOnMainSync(() -> {
                if (media != null) media.close();
                activity.finish();
            });
            positions.edit().remove(audio.key()).remove(other.key()).remove(reading.key()).remove(film.key())
                    .remove("track:qa-no-preview-" + suffix).remove(video.key()).remove("queue").commit();
            activity.sessionPreferences("reader").edit()
                    .remove("position:" + book.key()).commit();
            library.edit().putString("recent", oldRecents).commit();
        }
    }

    private void checkMiniPager(MainActivity activity, Catalog.Item second, Catalog.Item first) {
        instrumentation.runOnMainSync(() -> activity.playSearchResult(first, Arrays.asList(first, second)));
        await("queue opens in main mini-player", () -> hasControl(activity.findViewById(R.id.mini_player), "Пауза")
                && containsText(activity.findViewById(R.id.mini_player), first.title));
        instrumentation.runOnMainSync(() ->
                findControl(activity.findViewById(R.id.mini_player), "Пауза").performClick());
        requirePausedPill(activity, first);
        swipePill(activity, true);
        requirePausedPill(activity, second);
        swipePill(activity, false);
        requirePausedPill(activity, first);
    }

    private void requirePausedPill(MainActivity activity, Catalog.Item expected) {
        await("expanded paused mini-player shows " + expected.title, () -> {
            View pill = activity.findViewById(R.id.mini_player);
            Catalog.Item selected = activity.chromeMusic();
            return activity.hasWindowFocus() && selected != null && selected.key().equals(expected.key())
                    && !activity.chromeMusicPlaying() && pill != null && pill.isLaidOut() && !pill.isLayoutRequested()
                    && pill.getWidth() > activity.dp(BottomChromeView.BAR_HEIGHT)
                    && hasControl(pill, "Продолжить воспроизведение") && containsText(pill, expected.title);
        });
    }

    private void swipePill(MainActivity activity, boolean left) {
        instrumentation.runOnMainSync(() -> {
            View pill = activity.findViewById(R.id.mini_player);
            int[] where = new int[2];
            pill.getLocationInWindow(where);
            float y = where[1] + pill.getHeight() * .5f;
            float from = left ? .56f : .08f;
            float to = left ? .08f : .56f;
            long down = SystemClock.uptimeMillis() - 250;
            for (int step = 0; step <= 5; step++) {
                float x = where[0] + pill.getWidth() * (from + (to - from) * step / 5f);
                int action = step == 0 ? MotionEvent.ACTION_DOWN : step == 5 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
                MotionEvent event = MotionEvent.obtain(down, down + step * 50L, action, x, y, 0);
                activity.dispatchTouchEvent(event);
                event.recycle();
            }
        });
    }

    private void checkQueueMovement(Catalog.Item first, Catalog.Item second) {
        instrumentation.runOnMainSync(() -> media.playQueue(Arrays.asList(first, second), 0));
        await("queue begins", media::isPlaying);
        instrumentation.runOnMainSync(() -> check(media.stepTrack(1), "second item exists"));
        await("queue advances while playing", () -> media.current().key().equals(second.key()) && media.isPlaying());
        instrumentation.runOnMainSync(() -> {
            media.pause();
            check(media.stepTrack(-1), "previous item exists");
            check(media.current().key().equals(first.key()) && !media.isPlaying() && media.positionMs() == 0,
                    "previous preserves pause and starts at zero");
            check(media.stepTrack(-1) && media.current().key().equals(second.key()), "previous wraps at start");
            check(media.stepTrack(1) && media.current().key().equals(first.key()), "next wraps at end");
        });
    }

    private void checkOfflineMusic(String suffix) {
        Catalog.Item unavailable = new Catalog.Item("qa-no-preview-" + suffix, "track", "Без превью",
                "Исполнитель", "", "", "", "");
        Dialog[] sheet = new Dialog[1];
        instrumentation.runOnMainSync(() -> {
            media.play(unavailable);
            sheet[0] = media.showPlayer();
        });
        try {
            await("unavailable music explains the missing preview", () -> containsText(
                    sheet[0].getWindow().getDecorView(), "Не удалось найти звуковое превью"));
            instrumentation.runOnMainSync(() -> {
                media.seek(9300);
                check(!media.isPlaying() && media.positionMs() == 0 && media.durationMs() == 0,
                        "missing preview cannot advance or seek");
                check(!media.stepTrack(1), "standalone track without a queue stays in place");
            });
        } finally {
            instrumentation.runOnMainSync(sheet[0]::dismiss);
        }
    }

    private int checkMoviePreview(MainActivity activity, Catalog catalog, Catalog.Item film) throws Exception {
        int encodedDuration = PreviewSamples.durationMs(activity, OpenMedia.videoSource(film), "video");
        Dialog[] player = new Dialog[1];
        instrumentation.runOnMainSync(() -> {
            media = new MediaController(activity, catalog, null);
            media.play(film);
            player[0] = media.showPlayer();
        });
        try {
            int expected = (int) (encodedDuration * .4);
            await("40% of a historical 2-hour film resumes at 40% of the real encoded preview", () -> media.isPlaying()
                    && media.positionMs() >= expected - 400 && media.positionMs() <= expected + 4000);
            check(Math.abs(read(media::durationMs) - encodedDuration) <= 250, "player shows encoded preview duration");
            pauseAndCheck();
            instrumentation.runOnMainSync(() -> media.seek(1000));
            await("initial film seek", () -> Math.abs(media.positionMs() - 1000) <= 250);
            int from = read(media::positionMs);
            instrumentation.runOnMainSync(() -> {
                View root = player[0].getWindow().getDecorView();
                check(findControl(root, "Вперёд на 10 секунд").performClick(), "forward interaction");
            });
            await("forward seeks ten seconds of encoded film", () -> Math.abs(media.positionMs() - from - 10_000) <= 350);
            instrumentation.runOnMainSync(() -> findControl(player[0].getWindow().getDecorView(),
                    "Назад на 10 секунд").performClick());
            await("rewind returns to paused frame", () -> Math.abs(media.positionMs() - from) <= 350);
            instrumentation.runOnMainSync(() -> media.seek(28_000));
            await("seek to preview's final seconds", () -> Math.abs(media.positionMs() - 28_000) <= 350);
            instrumentation.runOnMainSync(media::toggle);
            await("decoded playback past 29 seconds", () -> media.isPlaying() && media.positionMs() >= 29_000);
            Catalog.Item real = Catalog.Item.fromJson(film.toJson().put("media", "https://example.org/actual-film.mp4")
                    .put("position", 8).put("duration", 7200));
            check(OpenMedia.initialVideoPosition(real, encodedDuration) == 8_000,
                    "actual recording keeps absolute playback seconds");
            check(OpenMedia.initialVideoPosition(Catalog.Item.fromJson(film.toJson().put("position", 0)), encodedDuration) == 0,
                    "unstarted film stays at zero");
            return encodedDuration;
        } finally {
            instrumentation.runOnMainSync(media::close);
        }
    }

    private void checkReaderChrome(Dialog reader) {
        View root = reader.getWindow().getDecorView();
        await("reader controls have completed intro", () -> {
            View close = findControl(root, "Закрыть");
            return close != null && close.isShown() && ((View) close.getParent()).getAlpha() >= .99f;
        });
        ScrollView scroller = findScroll(root);
        check(scroller != null, "reader exposes scrolling text");
        tapText(scroller);
        await("tap hides reader controls", () -> !findControl(root, "Закрыть").isShown());
        tapText(scroller);
        await("second tap restores reader chrome", () -> findControl(root, "Закрыть").isShown());
    }

    private void tapText(ScrollView scroller) {
        instrumentation.runOnMainSync(() -> {
            float x = scroller.getWidth() * .5f;
            float y = scroller.getHeight() * .5f;
            long now = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0);
            MotionEvent up = MotionEvent.obtain(now, now + 75, MotionEvent.ACTION_UP, x, y, 0);
            scroller.dispatchTouchEvent(down);
            scroller.dispatchTouchEvent(up);
            down.recycle();
            up.recycle();
        });
    }

    private static ScrollView findScroll(View node) {
        if (node instanceof ScrollView) return (ScrollView) node;
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                ScrollView found = findScroll(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private void verifyMiniPlayer(MainActivity activity, Catalog.Item audio) {
        instrumentation.runOnMainSync(() -> activity.open(audio));
        tapAudioAction(activity);
        await("audio starts in the mini-player without taking focus", () -> activity.hasWindowFocus()
                && hasControl(activity.findViewById(R.id.mini_player), "Пауза"));
        tapAudioAction(activity);
        await("repeated audio action pauses", () -> hasControl(
                activity.findViewById(R.id.mini_player), "Продолжить воспроизведение"));
        tapAudioAction(activity);
        await("repeated audio action resumes", () -> hasControl(
                activity.findViewById(R.id.mini_player), "Пауза"));
    }

    private void tapAudioAction(Activity activity) {
        await("audio action is clickable", () -> {
            View target = findControl(activity.findViewById(R.id.main_content), "Слушать");
            return target != null && target.performClick();
        });
    }

    private static boolean hasControl(View container, String label) {
        return container != null && container.isShown() && findControl(container, label) != null;
    }

    private static View findControl(View view, String label) {
        if (view.isClickable() && (TextUtils.equals(label, view.getContentDescription())
                || (view instanceof TextView && TextUtils.equals(label, ((TextView) view).getText())))) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View match = findControl(group.getChildAt(i), label);
                if (match != null) return match;
            }
        }
        return null;
    }

    private int pauseAndCheck() {
        instrumentation.runOnMainSync(media::pause);
        await("playback stops on pause", () -> !media.isPlaying());
        int pausedAt = read(media::positionMs);
        SystemClock.sleep(350);
        check(Math.abs(read(media::positionMs) - pausedAt) <= 100, "paused media position remains stable");
        return pausedAt;
    }

    private void await(String assertion, BooleanSupplier condition) {
        long deadline = SystemClock.elapsedRealtime() + 20_000;
        AtomicBoolean passed = new AtomicBoolean();
        do {
            instrumentation.runOnMainSync(() -> passed.set(condition.getAsBoolean()));
            if (passed.get()) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError(assertion);
    }

    private int read(IntSupplier supplier) {
        int[] value = new int[1];
        instrumentation.runOnMainSync(() -> value[0] = supplier.getAsInt());
        return value[0];
    }

    private static Catalog.Item fixture(Catalog catalog, String id) {
        for (Catalog.Item item : catalog.local()) {
            if (id.equals(item.id)) {
                return item;
            }
        }
        throw new AssertionError("missing fixture " + id);
    }

    private static boolean containsText(View view, String target) {
        if (view instanceof TextView) {
            String visible = ((TextView) view).getText().toString().replace('\u00a0', ' ');
            if (visible.contains(target)) return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (containsText(group.getChildAt(i), target)) return true;
            }
        }
        return false;
    }

    private static void check(boolean condition, String text) {
        if (!condition) throw new AssertionError(text);
    }
}
