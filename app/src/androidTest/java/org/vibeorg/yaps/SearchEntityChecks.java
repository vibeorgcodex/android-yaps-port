package org.vibeorg.yaps;

import android.app.Dialog;
import android.app.Instrumentation;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Real search routes and decoder selection, plus an album long enough to require scrolling. */
final class SearchEntityChecks {
    static String run(Instrumentation runner, MainActivity host) {
        Catalog catalog = new Catalog(host);
        Catalog.Item song = named(catalog, "open-ethos-skies");
        Catalog.Item encyclopedia = named(catalog, "kp-4540126");
        Catalog.Item film = named(catalog, "open-film-bunny");
        check(SearchEntity.subtitle(film).equals("2008") && !SearchEntity.canWatch(encyclopedia)
                && SearchEntity.canWatch(film), "film year and actual stream availability");
        check("Deserted".equals(catalog.albumForTrack(song).title), "real release from the distribution credits");
        try {
            JSONObject dto = new JSONObject("{id:17,name:'Фильм',watchability:{items:[{name:'Kinopoisk HD'}]}}");
            Catalog.Item available = Catalog.Item.fromJson(Catalog.movie(dto).toJson());
            check(SearchEntity.canWatch(available), "Kinopoisk watchability survives history serialization");
            dto.remove("watchability");
            dto.put("videos", new JSONObject("{trailers:[{url:'https://example.org/trailer.mp4'}]}"));
            check(!SearchEntity.canWatch(Catalog.movie(dto)), "trailer alone does not make a Kinopoisk title watchable");
        } catch (JSONException e) { throw new AssertionError(e); }
        String oldQuery = host.sessionSearchQuery;
        android.content.SharedPreferences settings = DeveloperMenuView.settings(host);
        boolean oldCarousel = settings.getBoolean("searchCarousels", false);
        try {
            settings.edit().putBoolean("searchCarousels", false).apply();
            runner.runOnMainSync(host::showChromeSearch);
            await(runner, () -> page(host) instanceof SearchView, "opened search");
            query(runner, host, "Ethos");
            await(runner, () -> page(host).findViewWithTag(song.key()) instanceof MusicCardView, "track in the masonry");
            onUi(runner, () -> {
                View card = page(host).findViewWithTag(song.key());
                check(label(card, song.title).getMaxLines() == 2 && label(card, song.subtitle).getMaxLines() == 1,
                        "two title lines and one artist line");
                View play = described(card, "Слушать " + song.title);
                check(play != null && play.performClick(), "cover play is a separate action");
                return true;
            });
            await(runner, () -> host.chromeMusicPlaying() && host.chromeMusic().key().equals(song.key())
                    && page(host) instanceof SearchView
                    && described(page(host), "Приостановить " + song.title) != null, "selected track actually playing in search");
            onUi(runner, () -> described(page(host), "Приостановить " + song.title).performClick());
            await(runner, () -> !host.chromeMusicPlaying(), "paused same recording");
            onUi(runner, () -> page(host).findViewWithTag(song.key()).performClick());
            await(runner, () -> albumIsFocused(host, song), "album contains highlighted selected song");
            onUi(runner, () -> {
                View row = label(page(host), song.title);
                while (row != null && !row.isClickable()) row = row.getParent() instanceof View ? (View) row.getParent() : null;
                return row != null && row.performClick();
            });
            await(runner, () -> host.chromeMusicPlaying() && host.chromeMusic().key().equals(song.key()), "playing from album");
            runner.runOnMainSync(host::onBackPressed);
            await(runner, () -> page(host) instanceof SearchView && field(host).getText().toString().equals("Ethos")
                    && described(page(host), "Приостановить " + song.title) != null, "back retained query and changed playback state");
            onUi(runner, () -> described(page(host), "Приостановить " + song.title).performClick());
            await(runner, () -> !host.chromeMusicPlaying(), "paused after returning from album");
            onUi(runner, () -> label(page(host), "Музыка").performClick());
            await(runner, () -> {
                View row = page(host).findViewWithTag(song.key());
                return row != null && !(row instanceof MusicCardView) && described(row, "Слушать " + song.title) != null;
            }, "same actions in the Music tab row");
            onUi(runner, () -> page(host).findViewWithTag(song.key()).performClick());
            await(runner, () -> albumIsFocused(host, song), "row opens release and highlights the song without playback");
            runner.runOnMainSync(host::onBackPressed);

            query(runner, host, "Big Buck Bunny");
            await(runner, () -> label(page(host), "Кино") != null, "Cinema tab");
            onUi(runner, () -> label(page(host), "Кино").performClick());
            await(runner, () -> described(page(host), "Смотреть " + film.title) != null, "watch button on a licensed excerpt");
            onUi(runner, () -> described(page(host), "Смотреть " + film.title).performClick());
            await(runner, () -> !host.hasWindowFocus(), "watch directly presented a player");
            runner.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            await(runner, () -> host.hasWindowFocus() && page(host) instanceof SearchView, "video returned to search");
            query(runner, host, "Дюна");
            await(runner, () -> page(host).findViewWithTag(encyclopedia.key()) != null, "encyclopedia cinema row");
            onUi(runner, () -> {
                View row = page(host).findViewWithTag(encyclopedia.key());
                check(described(row, "Смотреть " + encyclopedia.title) == null, "encyclopedia has no play affordance");
                return row.performClick();
            });
            await(runner, () -> page(host) instanceof MovieDetailView, "encyclopedia row opens title dossier");
            runner.runOnMainSync(host::onBackPressed);
            await(runner, () -> page(host) instanceof SearchView, "movie returned to search");
            onUi(runner, () -> label(page(host), "Всё").performClick());
            checkSoundtrackRoutes(runner, host, catalog);
            checkLongAlbum(runner, host, song);
            return "Mosaic cover and row actions, 2+1 captions, neutral fill/9, actual audio decoder and pause, album/track identity, scroll and highlight, restored query, watchable and encyclopedia cinema; The Lion King (2019), SPIRIT and Never Too Late open the same two-recording album.";
        } finally {
            settings.edit().putBoolean("searchCarousels", oldCarousel).apply();
            host.sessionSearchQuery = oldQuery;
        }
    }

    private static void checkSoundtrackRoutes(Instrumentation runner, MainActivity host, Catalog catalog) {
        Catalog.Item album = named(catalog, "ost-lion-king-2019");
        Catalog.Item spirit = named(catalog, "recording-lion-king-spirit");
        Catalog.Item late = named(catalog, "recording-lion-king-never-too-late");
        for (Catalog.Item result : new Catalog.Item[]{album, spirit, late}) {
            String term = result == album ? "Король Лев" : result.title;
            query(runner, host, term);
            await(runner, () -> page(host).findViewWithTag(result.key()) != null, "real soundtrack result: " + result.title);
            onUi(runner, () -> page(host).findViewWithTag(result.key()).performClick());
            await(runner, () -> {
                Object route = page(host).getTag();
                return route instanceof Catalog.Item && album.key().equals(((Catalog.Item) route).key())
                        && label(page(host), spirit.title) != null && label(page(host), late.title) != null;
            }, "original album contains both real recordings after opening " + result.title);
            runner.runOnMainSync(host::onBackPressed);
            await(runner, () -> page(host) instanceof SearchView && term.contentEquals(field(host).getText()),
                    "back from original soundtrack retained " + term);
        }
    }

    private static void checkLongAlbum(Instrumentation runner, MainActivity host, Catalog.Item song) {
        ScrollView list = onUi(runner, () -> new ScrollView(host));
        View marker = onUi(runner, () -> new View(host));
        Dialog dialog = onUi(runner, () -> {
            Catalog.Item missing = new Catalog.Item("missing-art", "track", "Трек", "", "", "", "", "");
            ImageView cover = (ImageView) SearchEntity.artwork(host, missing, 12);
            cover.layout(0, 0, 120, 120);
            check(cover.getDrawable() == null && ((GradientDrawable) cover.getBackground()).getColor().getDefaultColor()
                    == SearchEntity.FILL_NINE, "missing artwork stays neutral fill/9");
            LinearLayout column = new LinearLayout(host);
            column.setOrientation(LinearLayout.VERTICAL);
            column.addView(new View(host), new LinearLayout.LayoutParams(-1, host.dp(1600)));
            column.addView(marker, new LinearLayout.LayoutParams(-1, host.dp(56)));
            column.addView(new View(host), new LinearLayout.LayoutParams(-1, host.dp(1600)));
            list.addView(column);
            Dialog window = new Dialog(host);
            window.setContentView(list);
            window.show();
            window.getWindow().setLayout(host.dp(250), host.dp(320));
            new AlbumTrackFocus(song).bind(list, marker, 23);
            return window;
        });
        try {
            await(runner, () -> marker.isActivated() && Math.abs(marker.getTop() + marker.getHeight() / 2
                    - list.getScrollY() - list.getHeight() / 2) <= 2, "scroll centred row 24, within two display pixels");
            await(runner, () -> !marker.isActivated() && marker.getBackground().getAlpha() == 0, "highlight faded out");
        } finally { runner.runOnMainSync(dialog::dismiss); }
    }

    private static boolean albumIsFocused(MainActivity host, Catalog.Item song) {
        Object route = page(host).getTag();
        if (!(route instanceof Catalog.Item) || !((Catalog.Item) route).title.equals("Deserted")) return false;
        TextView title = label(page(host), song.title);
        View row = title;
        while (row != null && !row.isActivated()) row = row.getParent() instanceof View ? (View) row.getParent() : null;
        return row != null && !host.chromeMusicPlaying();
    }

    private static Catalog.Item named(Catalog catalog, String id) {
        for (Catalog.Item item : catalog.local()) if (id.equals(item.id)) return item;
        throw new AssertionError(id);
    }

    private static EditText field(MainActivity host) { return host.findViewById(R.id.search_query); }
    private static void query(Instrumentation runner, MainActivity host, String text) {
        runner.runOnMainSync(() -> field(host).setText(text));
    }
    private static View page(MainActivity host) { return ((ViewGroup) host.findViewById(R.id.main_content)).getChildAt(0); }

    private static TextView label(View view, String text) {
        if (view instanceof TextView && text.contentEquals(((TextView) view).getText())) return (TextView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = label(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View described(View view, String description) {
        if (description.equals(String.valueOf(view.getContentDescription()))) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = described(group.getChildAt(i), description);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static <T> T onUi(Instrumentation runner, Supplier<T> get) {
        FutureTask<T> task = new FutureTask<>(get::get);
        runner.runOnMainSync(task);
        try { return task.get(); }
        catch (ExecutionException error) { throw new AssertionError(error.getCause()); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError(error); }
    }

    private static void await(Instrumentation runner, BooleanSupplier condition, String message) {
        long end = SystemClock.uptimeMillis() + 25_000;
        do {
            if (onUi(runner, condition::getAsBoolean)) return;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < end);
        throw new AssertionError(message);
    }

    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private SearchEntityChecks() {}
}
