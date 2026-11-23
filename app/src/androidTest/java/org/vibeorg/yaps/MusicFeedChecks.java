package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.View;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

final class MusicFeedChecks {
    private final MainActivity host;
    private final Instrumentation runner;
    private final List<String> checks;

    MusicFeedChecks(MainActivity host, Instrumentation runner, List<String> checks) {
        this.host = host;
        this.runner = runner;
        this.checks = checks;
    }

    void run() {
        checkLocalArtistArtwork();
        main(() -> { host.showTab(1); return null; });
        View selector = awaitView(v -> v instanceof TextView && "Для вас".contentEquals(((TextView) v).getText()));
        click(selector);
        MusicMicroShader shader = (MusicMicroShader) awaitView(v -> v instanceof MusicMicroShader && v.getWidth() > 0);
        checkArtworkSeam(shader);
        RelatedLayout block = main(() -> new RelatedLayout(shader));
        check(block.count == 4, "four artist recommendations");
        check(block.itemCount >= 5, "artist row contains more than one viewport");
        check(Math.abs(block.peek - host.dp(24)) <= 3, "24 dp of next related item visible: " + block.peek + "px");
        check(block.types.equals(new HashSet<>(Arrays.asList("album", "track", "artist"))),
                "shared related tiles cover playable tracks, albums and artists: " + block.types);
        checkAlbumLayout();
        main(() -> { shader.requestRectangleOnScreen(new Rect(0, 0, shader.getWidth(), shader.getHeight()), true); return null; });
        SystemClock.sleep(400);
        Rect glowBounds = main(() -> { Rect r = new Rect(); shader.getGlobalVisibleRect(r); return r; });
        check(glowBounds.width() >= shader.getWidth()-1 && glowBounds.height() >= shader.getHeight()-1,
                "full animated artist shader fits " + glowBounds.width() + "x" + glowBounds.height() + "px");
        int[] first = null;
        double changed = 0;
        int visiblePixels = 0, peakAlpha = 0;
        for (int n = 0; n < 18; n++) {
            int[] image = main(() -> pixels(shader));
            int bright = 0;
            for (int value : image) {
                peakAlpha = Math.max(peakAlpha, Color.alpha(value));
                if (Color.alpha(value) > 15) bright++;
            }
            if (bright > image.length / 12) {
                visiblePixels = bright;
                checkTransparentCorners(image);
                if (first == null) first = image;
                else {
                    int delta = 0;
                    for (int i = 0; i < first.length; i++) if (Math.abs(Color.alpha(image[i]) - Color.alpha(first[i])) > 4) delta++;
                    changed = (double) delta / image.length;
                    if (changed > .02) break;
                }
            }
            SystemClock.sleep(125);
        }
        check(visiblePixels > 0 && changed > .02, "actual shader view has transparent corners and changing alpha " + changed + " peak=" + peakAlpha
                + " bright=" + visiblePixels + " scale=" + android.animation.ValueAnimator.areAnimatorsEnabled()
                + " visible=" + main(() -> { Rect r = new Rect(); return shader.getGlobalVisibleRect(r) + " " + r; }));
        int[] previous = windowPixels(shader);
        double motion = 0;
        for (int n = 0; n < 6 && motion < .01; n++) {
            SystemClock.sleep(220);
            int[] next = windowPixels(shader);
            int moving = 0;
            for (int i = 0; i < previous.length; i++) {
                if (Math.abs(Color.green(previous[i]) - Color.green(next[i])) > 3) moving++;
            }
            motion = (double) moving / previous.length;
        }
        check(motion >= .01, "composited artist glow changes across window frames: " + motion);
        View play = awaitView(v -> label(v).startsWith("Слушать похожее на "));
        check(main(() -> play.getBackground() == null), "artist mix Play has only its animated shader behind it");
        Object portrait = main(() -> {
            ViewGroup source = (ViewGroup) ((ViewGroup) shader.getParent().getParent().getParent()).findViewWithTag("recommendation-portrait");
            return source.getChildAt(0).getTag(R.id.artist_portrait_source);
        });
        check(portrait != null, "recommendation uses the artist's stable portrait ID " + portrait);
        String name = main(() -> label(play).substring("Слушать похожее на ".length()));
        tap(play);
        await("Play starts the artist mix while its card is still displayed", () -> host.chromeMusicPlaying() && shader.isAttachedToWindow());
        String track = main(() -> host.chromeMusic().title);
        await("recent history updates to " + track, () -> !host.listeningHistory().isEmpty()
                && host.chromeMusic().key().equals(host.listeningHistory().get(0).key()));
        View pause = awaitView(v -> label(v).startsWith("Приостановить подборку "));
        tap(pause);
        await("Pause preserves the mix and its history", () -> !host.chromeMusicPlaying() && shader.isAttachedToWindow());
        String current = main(() -> host.listeningHistory().get(0).key());
        main(() -> {
            Library reopened = new Library(host, new Catalog(host), new AppSession(host, false, true).name("library"));
            if (!current.equals(reopened.heard().get(0).key())) throw new AssertionError("history was not persisted");
            return null;
        });
        check(true, "recent track persists after reopening the library");
        View artistName = awaitView(v -> v instanceof MusicHeadline && name.equals(label(v)));
        tap(artistName);
        await("Card opens the artist detail for " + name, () -> {
            List<View> details = new ArrayList<>();
            collect(host.getWindow().getDecorView(), view -> {
                if (!(view.getTag() instanceof Catalog.Item)) return false;
                Catalog.Item item = (Catalog.Item) view.getTag();
                return "artist".equals(item.type) && name.equals(item.title) && view.isShown();
            }, details);
            return !shader.isAttachedToWindow() && !details.isEmpty();
        });
        await("opened artist displays the same portrait ID and rendered artwork as its recommendation", () -> {
            List<View> matches = new ArrayList<>();
            collect(host.getWindow().getDecorView(), view -> view.isShown() && view instanceof android.widget.ImageView
                    && portrait.equals(view.getTag(R.id.artist_portrait_source))
                    && ((android.widget.ImageView) view).getDrawable() != null, matches);
            return !matches.isEmpty();
        });
        main(() -> { host.onBackPressed(); return null; });
        View album = related("album");
        Catalog.Item record = main(() -> (Catalog.Item) album.getTag());
        click(album);
        await("related album opens its own detail: " + record.title, () -> {
            List<View> matches = new ArrayList<>();
            collect(host.getWindow().getDecorView(), view -> view.isShown() && view.getTag() instanceof Catalog.Item
                    && !(view instanceof MusicCardView) && record.key().equals(((Catalog.Item) view.getTag()).key()), matches);
            return !matches.isEmpty();
        });
        main(() -> { host.onBackPressed(); return null; });
        View trackTile = related("track");
        Catalog.Item selected = main(() -> (Catalog.Item) trackTile.getTag());
        click(trackTile);
        await("related track selects its own recording in the player", () -> host.chromeMusic() != null
                && selected.key().equals(host.chromeMusic().key())
                && trackTile.isAttachedToWindow());
    }

    private void checkLocalArtistArtwork() {
        android.widget.ImageView photograph = main(() -> {
            Catalog.Item energy = new Catalog.Item("local-energy52", "artist", "Energy 52", "", "", "", "", "");
            android.widget.ImageView art = (android.widget.ImageView) host.art(energy, 0);
            art.layout(0, 0, 280, 180);
            check(art.getDrawable() instanceof ArtistMonogram && "E52".equals(((ArtistMonogram) art.getDrawable()).initials),
                    "uncached Energy 52 shows its E52 monogram offline");
            int[] colors = pixels(art);
            check(Color.red(colors[0]) != Color.red(colors[colors.length - 1]) ||
                    Color.blue(colors[0]) != Color.blue(colors[colors.length - 1]), "offline monogram covers the hero with a gradient");
            Catalog.Item kanye = new Catalog.Item("dz-230", "artist", "Kanye West", "", "", "", "", "");
            art = (android.widget.ImageView) host.art(kanye, 0);
            art.layout(0, 0, 280, 180);
            check(art.getDrawable() == null, "measuring an off-screen artist card leaves its WebP undecoded");
            host.overlayRoot().addView(art, new android.widget.FrameLayout.LayoutParams(280, 180));
            return art;
        });
        try {
            await("visible offline Kanye West card decodes its photographic portrait", () ->
                    photograph.getDrawable() instanceof android.graphics.drawable.BitmapDrawable
                            && ((android.graphics.drawable.BitmapDrawable) photograph.getDrawable()).getBitmap().getWidth() >= 280);
        } finally {
            main(() -> { host.overlayRoot().removeView(photograph); return null; });
        }
    }

    private View related(String type) {
        return awaitView(view -> view instanceof MusicCardView && view.getTag() instanceof Catalog.Item
                && type.equals(((Catalog.Item) view.getTag()).type) && view.isShown());
    }

    private void checkAlbumLayout() {
        ViewGroup row = (ViewGroup) awaitView(view -> "music-release-row".equals(view.getTag()) && view.getWidth() > 0);
        main(() -> {
            int viewport = ((View) row.getParent()).getWidth();
            int whole = 0;
            float fraction = 0;
            for (int index = 0; index < row.getChildCount(); index++) {
                View cell = row.getChildAt(index);
                if (!(cell instanceof MusicCardView) || !cell.isClickable()) throw new AssertionError("album component");
                if (cell.getRight() <= viewport) whole++;
                else {
                    fraction = (float)(viewport - cell.getLeft()) / cell.getWidth();
                    break;
                }
            }
            check(whole >= 2 && Math.abs(fraction - .5f) < .025f,
                    "album shelf fits " + whole + " complete albums and " + fraction + " of its next cover");
            return null;
        });
    }

    void demoFilters() {
        String[][] expected = {{"Моя волна", "Для вас"}, {"Кино", "Спорт"}, {"Книги", "Аудиокниги"}};
        for (int i = 0; i < expected.length; i++) {
            final int tab = i + 1;
            final Set<String> labels = new HashSet<>(Arrays.asList(expected[i]));
            main(() -> { host.showTab(tab); return null; });
            await("demo service " + tab + " exposes exactly " + labels, () -> {
                View bar = host.findViewById(R.id.service_top_nav);
                if (bar == null) return false;
                List<View> buttons = new ArrayList<>();
                collect(bar, v -> v instanceof TextView && v.isClickable(), buttons);
                Set<String> actual = new HashSet<>();
                for (View button : buttons) actual.add(((TextView) button).getText().toString());
                return actual.equals(labels);
            });
        }
        main(() -> { host.showTab(0); return null; });
    }

    private void checkArtworkSeam(MusicMicroShader shader) {
        int peakError = main(() -> {
            View hero = (View) shader.getParent().getParent().getParent();
            android.widget.FrameLayout photo = hero.findViewWithTag("recommendation-portrait");
            android.widget.FrameLayout backing = (android.widget.FrameLayout) photo.getParent();
            View fade = photo.getChildAt(photo.getChildCount() - 1);
            if (fade.getTop() <= 0 || fade.getBottom() != photo.getHeight() || backing.getHeight() <= photo.getHeight()) {
                throw new AssertionError("Tint must fill the portrait's last row immediately above the solid background");
            }
            android.widget.ImageView image = (android.widget.ImageView) photo.getChildAt(0);
            android.graphics.drawable.Drawable original = image.getDrawable(), shade = fade.getBackground(), solid = backing.getBackground();
            Bitmap section = Bitmap.createBitmap(7, 5, Bitmap.Config.ARGB_8888);
            int max = 0;
            try {
                // Light green is intentionally far from each candidate background.
                image.setImageDrawable(new android.graphics.drawable.ColorDrawable(0xff70ff36));
                for (int tone : new int[]{0xffa14f60, 0xff203757, 0xfffaee9a, 0x77358179}) {
                    ServiceView.setArtworkTone(fade, backing, tone);
                    section.eraseColor(0);
                    Canvas sample = new Canvas(section);
                    sample.translate(-photo.getWidth() / 2f, -photo.getBottom() + 2);
                    backing.draw(sample);
                    for (int y = 0; y < section.getHeight(); y++) for (int x = 0; x < section.getWidth(); x++) {
                        int color = section.getPixel(x, y);
                        if (Color.alpha(color) != 255) throw new AssertionError("Transparent seam at " + x + "," + y);
                        max = Math.max(max, Math.abs(Color.red(tone) - Color.red(color)));
                        max = Math.max(max, Math.abs(Color.green(tone) - Color.green(color)));
                        max = Math.max(max, Math.abs(Color.blue(tone) - Color.blue(color)));
                    }
                }
            } finally {
                image.setImageDrawable(original);
                fade.setBackground(shade);
                backing.setBackground(solid);
                section.recycle();
            }
            return max;
        });
        check(peakError <= 1, "four saturated/light/dark swatches: maximum channel error across two picture rows and three solid rows "
                + peakError + "/255");
    }

    private final class RelatedLayout {
        final int count, itemCount, peek;
        final Set<String> types = new HashSet<>();
        RelatedLayout(View shader) {
            List<View> shaders = new ArrayList<>();
            collect(host.getWindow().getDecorView(), v -> v instanceof MusicMicroShader, shaders);
            count = shaders.size();
            ViewGroup column = (ViewGroup) shader.getParent().getParent();
            HorizontalScrollView strip = (HorizontalScrollView) column.getChildAt(1);
            ViewGroup row = (ViewGroup) strip.getChildAt(0);
            itemCount = row.getChildCount();
            int found = -1;
            for (int i = 0; i < row.getChildCount(); i++) {
                View item = row.getChildAt(i);
                if (!(item instanceof MusicCardView) || !(item.getTag() instanceof Catalog.Item) || !item.isClickable())
                    throw new AssertionError("related tile does not use the catalog music card");
                Catalog.Item record = (Catalog.Item) item.getTag();
                if (record.id.startsWith("reference-")) throw new AssertionError("fictional related record " + record.id);
                types.add(record.type);
                if (item.getLeft() < strip.getWidth() && item.getRight() > strip.getWidth()) {
                    found = strip.getWidth() - item.getLeft();
                }
            }
            peek = found;
        }
    }

    private int[] windowPixels(View node) {
        Rect bounds = main(() -> {
            int[] pos = new int[2];
            node.getLocationInWindow(pos);
            return new Rect(pos[0], pos[1], pos[0] + node.getWidth(), pos[1] + node.getHeight());
        });
        Bitmap bitmap = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888);
        CountDownLatch ready = new CountDownLatch(1);
        int[] status = {-1};
        PixelCopy.request(host.getWindow(), bounds, bitmap, code -> { status[0] = code; ready.countDown(); },
                new Handler(Looper.getMainLooper()));
        try {
            if (!ready.await(10, TimeUnit.SECONDS) || status[0] != PixelCopy.SUCCESS) throw new AssertionError("window copy " + status[0]);
        } catch (InterruptedException failure) { throw new AssertionError(failure); }
        int[] colors = new int[bounds.width() * bounds.height()];
        bitmap.getPixels(colors, 0, bounds.width(), 0, 0, bounds.width(), bounds.height());
        bitmap.recycle();
        return colors;
    }

    private static int[] pixels(View view) {
        int w = view.getWidth(), h = view.getHeight();
        Bitmap image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(image));
        int[] values = new int[w*h];
        image.getPixels(values, 0, w, 0, 0, w, h);
        image.recycle();
        return values;
    }

    private void checkTransparentCorners(int[] data) {
        if (Color.alpha(data[0]) > 3 || Color.alpha(data[data.length-1]) > 3) throw new AssertionError("opaque shader corners");
    }

    private String label(View v) { return v.getContentDescription() == null ? "" : v.getContentDescription().toString(); }

    private void tap(View target) {
        int[] center = main(() -> {
            int[] point = new int[2];
            target.getLocationOnScreen(point);
            point[0] += target.getWidth() / 2;
            point[1] += target.getHeight() / 2;
            return point;
        });
        long start = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, center[0], center[1], 0);
        MotionEvent up = MotionEvent.obtain(start, start + 35, MotionEvent.ACTION_UP, center[0], center[1], 0);
        try { runner.sendPointerSync(down); runner.sendPointerSync(up); }
        finally { down.recycle(); up.recycle(); }
    }

    private void click(View view) { main(() -> { if (view == null || !view.performClick()) throw new AssertionError("missing action"); return null; }); }

    private View awaitView(Predicate<View> filter) {
        final View[] match = new View[1];
        await(null, () -> {
            List<View> found = new ArrayList<>();
            collect(host.getWindow().getDecorView(), filter, found);
            if (!found.isEmpty()) match[0] = found.get(0);
            return match[0] != null;
        });
        return match[0];
    }

    private static void collect(View view, Predicate<View> filter, List<View> result) {
        if (filter.test(view)) result.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), filter, result);
        }
    }

    private void await(String name, Callable<Boolean> condition) {
        long end = SystemClock.uptimeMillis() + 25000;
        do {
            if (main(condition)) { if (name != null) checks.add(name); return; }
            SystemClock.sleep(100);
        } while (SystemClock.uptimeMillis() < end);
        String state = main(() -> {
            Catalog.Item item = host.chromeMusic();
            return " track=" + (item == null ? "none" : item.title) + " playing=" + host.chromeMusicPlaying();
        });
        throw new AssertionError((name == null ? "music feed view missing" : name) + state);
    }

    private <T> T main(Callable<T> fn) {
        FutureTask<T> task = new FutureTask<>(fn);
        runner.runOnMainSync(task);
        try { return task.get(); } catch (Exception error) { throw new AssertionError(error.getCause()); }
    }

    private void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        checks.add(description);
    }
}
