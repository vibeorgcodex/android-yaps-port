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
        Catalog.Item work = get(catalog, "local-shelf-atomic");
        // These are scoped to the test work. A previous failed run may have saved a later real chapter.
        android.content.SharedPreferences.Editor positions = host.sessionPreferences("media_positions").edit()
                .remove("book_index:" + BookVersions.displayedEdition(work,work).key()).remove("book_speed");
        BookVersions.Audio example = BookVersions.availableAudio(catalog,work,work);
        for (Catalog.Item chapter : BookVersions.playbackChapters(example,work,work)) positions.remove(chapter.key());
        check(positions.commit(), "initial chapter and speed prepared");
        Catalog.Item recording = get(catalog, "open-reading-shark");
        BookMetrics sharkStats = new BookMetrics(BookVersions.printEdition(catalog, recording));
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
        String narrationFrames = checkNarration(runner, host, work, catalog);
        runner.runOnMainSync(() -> host.open(recording));
        waitEdition(runner, host, true);
        runner.waitForIdleSync();
        String audioDetail = saveScreenshot(host, "audio-detail", runner.getUiAutomation().takeScreenshot());
        clickEditionAction(runner, root, "Слушать");
        await(() -> node(runner, "Положение в аудиокниге") != null && node(runner, "Пауза") != null,
                "single real recording opens independently after the fallback");
        tap(runner, "Пауза");
        String audioFrame = saveScreenshot(host, "audio", runner.getUiAutomation().takeScreenshot());
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await(() -> onUi(runner, host::hasWindowFocus), "returned to audio edition");
        onUi(runner, () -> {
            check(findText(root, Catalog.bindShortWords(get(catalog, "open-tolstoy-shark").description)) != null,
                    "visible synopsis for the same work");
            check(findText(root, "1 глава") != null, "real chapter count uses singular noun in details");
            ViewGroup audience = (ViewGroup) find(root, BookVersions.statCount(sharkStats.listeners(-1)) + " Прослушивания");
            check(audience != null, "recording uses a stable prototype audience");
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
        check(onUi(runner, () -> find(root, "3 Страницы") != null && find(root, BookVersions.statCount(sharkStats.readers(-1)) + " Читатели") != null),
                "printed page range and stable prototype readership");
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
                + "», real chapter switching, paused +95/−5s, actual 1.5× decoder advance, book identity in mini, 20dp glyphs / 48dp hit areas, opaque paper behind the header and entire footer chapter label in both themes."
                + "\nQA_SCREEN_audio-storefront=" + storefront + "\nQA_SCREEN_audio-detail=" + audioDetail + "\nQA_SCREEN_print-detail=" + printDetail
                + narrationFrames + "\nQA_SCREEN_audio=" + audioFrame + "\nQA_SCREEN_reader=" + readerFrame + "\nQA_SCREEN_reader-light=" + lightFrame;
    }

    private static void tap(Instrumentation runner, String label) {
        await(() -> node(runner, label) != null, "visible control: " + label);
        check(node(runner,label).performAction(AccessibilityNodeInfo.ACTION_CLICK), "click " + label);
    }

    private static String captureModal(Instrumentation runner, MainActivity host, String name) {
        // Accessibility has the final layout before SurfaceFlinger has presented the
        // bottom sheet. Wait past the slide-in and compare two sets of actual panel pixels.
        SystemClock.sleep(650);
        long until = SystemClock.uptimeMillis() + 8000;
        int[] previous = null;
        int stable = 0;
        do {
            Bitmap frame = runner.getUiAutomation().takeScreenshot();
            if (frame.getConfig() == Bitmap.Config.HARDWARE) {
                Bitmap readable = frame.copy(Bitmap.Config.ARGB_8888, false);
                frame.recycle();
                frame = readable;
            }
            int[] current = new int[120];
            for (int j=0; j<10; j++) for (int i=0; i<12; i++) {
                current[j*12+i] = frame.getPixel(frame.getWidth()*(2+i)/16,
                        frame.getHeight()*(10+j)/20);
            }
            int delta = 0;
            if (previous != null) for (int i=0; i<current.length; i++) {
                delta += Math.abs(Color.red(current[i])-Color.red(previous[i]))
                        + Math.abs(Color.green(current[i])-Color.green(previous[i]))
                        + Math.abs(Color.blue(current[i])-Color.blue(previous[i]));
            }
            stable = previous != null && delta < current.length*2 ? stable+1 : 0;
            if (stable >= 2) return saveScreenshot(host, name, frame);
            previous = current;
            frame.recycle();
            SystemClock.sleep(160);
        } while (SystemClock.uptimeMillis() < until);
        throw new AssertionError("Modal frame did not settle: " + name);
    }

    private static long[] decoderClock(Instrumentation runner,android.media.MediaPlayer player) {
        return onUi(runner,() -> {
            long before=SystemClock.elapsedRealtime();
            long position=player.getCurrentPosition();
            long after=SystemClock.elapsedRealtime();
            return new long[]{before+(after-before)/2,position};
        });
    }

    private static int progress(Instrumentation runner) {
        AccessibilityNodeInfo seek = node(runner, "Положение в аудиокниге");
        return seek == null || !seek.isEnabled() || seek.getRangeInfo() == null ? -1 : Math.round(seek.getRangeInfo().getCurrent());
    }

    private static String checkNarration(Instrumentation runner, MainActivity host, Catalog.Item work, Catalog catalog) {
        BookVersions.Audio recording = BookVersions.availableAudio(catalog, work, work);
        check(recording.chapters.size() == 6 && recording.duration >= 1800, "six real recorded chapters");
        int firstSeconds = recording.chapters.get(0).duration;
        await(() -> node(runner, work.title) != null && node(runner, "Глава 1 из 6") != null, "selected work identity");
        check(node(runner, "Слушать на другом устройстве") != null, "devices action");
        tap(runner, "Пауза");
        tap(runner, "Оглавление");
        await(() -> node(runner, "Запись «Кавказский пленник»") != null && node(runner, "6. Глава 6") != null,
                "all recorded chapters and actual source in credits");
        String chaptersFrame = captureModal(runner, host, "audio-chapters");
        tap(runner, "1. Глава 1");
        await(() -> progress(runner) >= 0 && progress(runner) <= 4, "first chapter rewound");
        tap(runner, "Вперёд на 95 секунд");
        await(() -> Math.abs(progress(runner)*firstSeconds/1000f - 95) < 2, "exact 95 second forward seek");
        tap(runner, "Назад на 5 секунд");
        await(() -> Math.abs(progress(runner)*firstSeconds/1000f - 90) < 2, "exact 5 second backward seek");
        tap(runner, "Следующая глава");
        await(() -> node(runner, "Глава 2 из 6") != null && progress(runner) == 0, "next actual file");
        tap(runner, "Предыдущая глава");
        await(() -> node(runner, "Глава 1 из 6") != null && progress(runner)>0, "previous chapter with saved position");
        tap(runner, "Скорость воспроизведения");
        tap(runner, "Скорость 1,5×");
        await(() -> {
            AccessibilityNodeInfo selected = node(runner, "Скорость 1,5×");
            if (selected == null || !selected.isSelected()) return false;
            android.graphics.Rect cell = new android.graphics.Rect(), picker = new android.graphics.Rect();
            selected.getBoundsInScreen(cell);
            node(runner,"Выбор скорости").getBoundsInScreen(picker);
            return Math.abs(cell.centerX()-picker.centerX()) <= 2;
        }, "tapped speed visibly centred after scroll");
        String speedFrame = captureModal(runner, host, "audio-speed");
        android.graphics.Rect strip = new android.graphics.Rect();
        node(runner, "Выбор скорости").getBoundsInScreen(strip);
        float start = strip.centerX() + host.dp(32), y = strip.centerY();
        long down = SystemClock.uptimeMillis();
        for (int i=0; i<=7; i++) {
            int action = i==0 ? android.view.MotionEvent.ACTION_DOWN
                    : i==7 ? android.view.MotionEvent.ACTION_UP : android.view.MotionEvent.ACTION_MOVE;
            float x = start - Math.min(i, 5) * host.dp(68) / 5f;
            android.view.MotionEvent event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(),
                    action, x, y, 0);
            runner.sendPointerSync(event);
            event.recycle();
            SystemClock.sleep(45);
        }
        await(() -> node(runner, "Скорость 1,75×") != null && node(runner, "Скорость 1,75×").isSelected(),
                "horizontal finger gesture advances one speed");
        node(runner, "Выбор скорости").performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        await(() -> node(runner, "Скорость 1,5×") != null && node(runner, "Скорость 1,5×").isSelected(),
                "accessibility scroll returns to 1.5x");
        tap(runner, "Готово");
        await(() -> node(runner, "1,5×") != null && node(runner, "Воспроизвести") != null, "speed change preserved pause");
        tap(runner, "Воспроизвести");
        await(() -> node(runner,"Пауза") != null, "resume at chosen speed");
        // Read the decoder and its monotonic clock together. Accessibility queries and the
        // 1,000-step visual timeline have independent delays, which distort a short rate sample.
        android.media.MediaPlayer decoder = onUi(runner, () -> {
            try {
                java.lang.reflect.Field manager = MainActivity.class.getDeclaredField("media");
                manager.setAccessible(true);
                java.lang.reflect.Field nativePlayer = MediaController.class.getDeclaredField("player");
                nativePlayer.setAccessible(true);
                return (android.media.MediaPlayer)nativePlayer.get(manager.get(host));
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        });
        float configured = onUi(runner, () -> decoder.getPlaybackParams().getSpeed());
        check(Math.abs(configured-1.5f)<.01f,"speed applied to actual Android decoder");
        long[] initial = decoderClock(runner,decoder);
        SystemClock.sleep(4500);
        long[] end = decoderClock(runner,decoder);
        float actualRate = (end[1]-initial[1])/(float)(end[0]-initial[0]);
        check(actualRate > 1.12f && actualRate < 1.98f, "measured decoder rate 1.5x, got " + actualRate
                + " from " + (end[1]-initial[1]) + "ms over " + (end[0]-initial[0]) + "ms");
        tap(runner, "Пауза");
        tap(runner, "Скорость воспроизведения");
        tap(runner, "Скорость 1×");
        await(() -> node(runner,"Скорость 1×") != null && node(runner,"Скорость 1×").isSelected(), "restore speed");
        tap(runner, "Готово");
        tap(runner, "Воспроизвести");
        await(() -> node(runner, "Пауза") != null, "playing before natural chapter transition");
        android.graphics.Rect timeline = new android.graphics.Rect();
        node(runner, "Положение в аудиокниге").getBoundsInScreen(timeline);
        // The shared timeline has 6dp of padding. Landing two pixels inside its end
        // leaves enough real audio for the decoder's onCompletion to advance the queue.
        long tapTime = SystemClock.uptimeMillis();
        float nearEnd = timeline.right - host.dp(6) - 2;
        for (int action : new int[] {android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP}) {
            android.view.MotionEvent event = android.view.MotionEvent.obtain(tapTime, SystemClock.uptimeMillis(),
                    action, nearEnd, timeline.exactCenterY(), 0);
            runner.sendPointerSync(event);
            event.recycle();
        }
        await(() -> node(runner, "Глава 2 из 6") != null && progress(runner)>=0 && node(runner,"Пауза") != null,
                "media completion started the next actual chapter");
        tap(runner, "Пауза");
        tap(runner, "Слушать на другом устройстве");
        android.media.MediaRouter router = host.getSystemService(android.media.MediaRouter.class);
        android.media.MediaRouter.RouteInfo route = onUi(runner, () -> router.getSelectedRoute(android.media.MediaRouter.ROUTE_TYPE_LIVE_AUDIO));
        String routeName = route.getName(host).toString();
        await(() -> node(runner,routeName) != null && node(runner,"Подключить Bluetooth-устройство") != null,
                "available system audio routes shown");
        tap(runner,routeName);
        await(() -> node(runner, "Положение в аудиокниге") != null && node(runner,work.title) != null
                        && onUi(runner, () -> router.getSelectedRoute(android.media.MediaRouter.ROUTE_TYPE_LIVE_AUDIO) == route),
                "selected system audio destination, returned to same audiobook");
        tap(runner, "Добавить в коллекцию");
        await(() -> onUi(runner, () -> host.isSaved(work)), "save selected work");
        tap(runner, "Убрать из коллекции");
        tap(runner, "Свернуть");
        await(() -> onUi(runner, () -> {
            View mini = host.findViewById(R.id.mini_player);
            Catalog.Item shown = host.chromeMusic();
            return mini != null && ("Открыть плеер, " + work.title).contentEquals(mini.getContentDescription())
                    && shown != null && shown.title.equals(work.title) && IosAssets.artworkKey(shown).equals(IosAssets.artworkKey(work));
        }), "mini preserved book and cover");
        String miniFrame = saveScreenshot(host, "audio-mini", runner.getUiAutomation().takeScreenshot());
        onUi(runner, () -> host.findViewById(R.id.mini_player).performClick());
        await(() -> node(runner, "Положение в аудиокниге") != null && node(runner, work.title) != null, "reopen correct audiobook");
        String frame = saveScreenshot(host, "audio-fallback", runner.getUiAutomation().takeScreenshot());
        tap(runner, "Читать");
        await(() -> node(runner, work.title) != null && node(runner,"Положение в аудиокниге") == null,
                "printed version of selected work");
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await(() -> onUi(runner, host::hasWindowFocus), "returned from reader");
        return "\nQA_SCREEN_audio-fallback=" + frame + "\nQA_SCREEN_audio-speed=" + speedFrame
                + "\nQA_SCREEN_audio-chapters=" + chaptersFrame + "\nQA_SCREEN_audio-mini=" + miniFrame;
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
