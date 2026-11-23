package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.function.Predicate;

/** Exercises the production heading routes, station wheel and audio state, using the installed release. */
final class ServiceNavigationChecks {
    private final Instrumentation runner;
    private final MainActivity host;
    private final StringBuilder evidence = new StringBuilder();

    static String run(Instrumentation runner, MainActivity host) {
        return new ServiceNavigationChecks(runner, host).run();
    }

    private ServiceNavigationChecks(Instrumentation runner, MainActivity host) {
        this.runner = runner;
        this.host = host;
    }

    private void cinemaImagesSurviveCache() {
        try {
            org.json.JSONObject row = new org.json.JSONObject()
                    .put("id", 490).put("name", "Проверка").put("shortDescription", "Короткий сюжет")
                    .put("logo", new org.json.JSONObject().put("url", "https://example.org/title.png"))
                    .put("backdrop", new org.json.JSONObject().put("url", "https://example.org/scene.jpg"));
            Catalog.Item api = Catalog.movie(row);
            Catalog.Item older = new Catalog.Item(api.id, "movie", api.title, "1994", "", "", "", "");
            Catalog.Item restored = Catalog.Item.fromJson(Catalog.merge(older, api).withMedia("").toJson());
            CinemaPromoArtwork promo = CinemaPromoArtwork.forFilm(host, restored);
            check(promo.logo.equals("https://example.org/title.png") && promo.scene.equals("https://example.org/scene.jpg")
                    && promo.lead.equals("Короткий сюжет"), "Lost cinema presentation fields while caching");
            check(CinemaPromoArtwork.forFilm(host, older).lead.isEmpty(), "Year promoted to film synopsis");
        } catch (org.json.JSONException malformed) {
            throw new AssertionError(malformed);
        }
    }

    private String run() {
        cinemaImagesSurviveCache();
        shelf(0, "Кино для вас");
        shelf(2, "Топ кино за месяц");
        shelf(3, "Мировая классика");
        ui(() -> { host.showTab(1); return null; });
        StationDrum drum = (StationDrum) waitFor(v -> v instanceof StationDrum && v.getWidth() > 0);
        int reached = ui(() -> {
            View shader = host.findViewById(R.id.service_wave_shader);
            View nav = host.findViewById(R.id.service_top_nav);
            int[] point = new int[2];
            shader.getLocationOnScreen(point);
            int shaderY = point[1];
            nav.getLocationOnScreen(point);
            check(shaderY <= 1 && point[1] >= host.entitySafeTop(), "Music shader and header use their respective insets: " + shaderY + "/" + point[1]);
            LinearLayout rail = (LinearLayout) drum.getChildAt(0);
            int step = rail.getChildAt(0).getWidth();
            Set<String> stations = new HashSet<>();
            for (int i = 0; i < rail.getChildCount(); i++) stations.add(rail.getChildAt(i).getContentDescription().toString());
            check(stations.size() >= 5 && stations.contains("Джаз") && stations.contains("Инди"), "at least five distinct station petals");
            int from = drum.getScrollX();
            long down = SystemClock.uptimeMillis();
            float start = drum.getWidth() * .94f, end = drum.getWidth() * .06f, y = host.dp(64);
            send(drum, down, down, MotionEvent.ACTION_DOWN, start, y);
            for (int i = 1; i <= 10; i++) {
                send(drum, down, down + i * 22, MotionEvent.ACTION_MOVE, start + (end - start) * i / 10, y);
            }
            int distance = Math.abs(drum.getScrollX() - from);
            send(drum, down, down + 230, MotionEvent.ACTION_UP, end, y);
            check(distance >= Math.min(step * 2, (int) (drum.getWidth() * .7)), "station drag traverses multiple slots; pixels=" + distance + ", step=" + step);
            return distance;
        });
        waitFor(v -> v == drum && Math.abs(drum.getScrollX() % ((ViewGroup) drum.getChildAt(0)).getChildAt(0).getWidth()) <= 1);
        View play = waitFor(v -> v.getId() == R.id.service_my_vibe_play);
        click(play);
        waitFor(v -> v == play && "Пауза".contentEquals(play.getContentDescription()) && host.chromeMusicPlaying());
        String track = ui(() -> host.chromeMusic().title);
        click(play);
        waitFor(v -> v == play && "Слушать Мою волну".contentEquals(play.getContentDescription()) && !host.chromeMusicPlaying());
        evidence.append("Wave: shader extends behind status icons, seven named stations, single drag ")
                .append(reached).append("px, real play and pause: ").append(track);
        checkStationHistory(drum);
        return evidence.toString();
    }

    private void checkStationHistory(StationDrum drum) {
        String[][] legacy = {
                {"wave-playlist-1615514485", "vibeAgentElectronicsPink"},
                {"wave-playlist-1306931615", "vibeAgentAltrock"},
                {"wave-playlist-6598036324", "vibeStationPopIndigo"},
                {"wave-playlist-8716319082", "vibeAgentElectronicsBlue"},
                {"tropical-dreampop", "vibeStationSentimentalAquamarine"},
                {"dacha-shoegaze", "vibeStationSentimentalCoral"},
                {"siberian-postpunk", "vibeStationAltrockSapphire"}
        };
        WaveStation jazz = WaveStation.WHEEL[0];
        check("Джаз".equals(jazz.item.title) && legacy[0][0].equals(jazz.item.id), "Jazz wheel identity changed");
        ui(() -> {
            Set<String> artworks = new HashSet<>();
            for (String[] historical : legacy) {
                // Older libraries contain only the station ID. A translated title or a new wheel order must not change its image.
                Catalog.Item previous = new Catalog.Item(historical[0], "station", "", "", "", "", "", "");
                Catalog.Item restored = Catalog.Item.fromJson(previous.toJson());
                String key = IosAssets.artworkKey(restored);
                check(historical[1].equals(key) && artworks.add(key), "Legacy station lost its unique cover " + previous.id);
                check(IosAssets.image(host, key, host.dp(112)) instanceof BitmapDrawable, "Missing offline cover " + key);
            }
            ViewGroup rail = (ViewGroup) drum.getChildAt(0);
            int jazzSlot = 2 * WaveStation.WHEEL.length;
            View slot = rail.getChildAt(jazzSlot);
            drum.scrollTo(jazzSlot * slot.getWidth(), 0);
            check(slot.isSelected() && jazz.item.title.equals(description(slot)) && slot.performClick(), "Jazz station action");
            return null;
        });
        waitFor(v -> v == drum && host.isStationPlaying(jazz.item));
        ui(() -> {
            org.json.JSONArray stored = new org.json.JSONArray(host.sessionPreferences("library").getString("recent", "[]"));
            Catalog.Item first = Catalog.Item.fromJson(stored.getJSONObject(0).getJSONObject("item"));
            check(first.key().equals(jazz.item.key()) && ("asset:" + legacy[0][1]).equals(first.image),
                    "Listening did not persist the Jazz station and its own artwork as the first Recently entry");
            host.showTab(0);
            return null;
        });
        View art = waitFor(v -> v.getId() == R.id.recent_first_art
                && jazz.item.title.equals(description((View) v.getParent())));
        ui(() -> {
            ImageView image = (ImageView) find(art, v -> v instanceof ImageView);
            check(image != null && image.getDrawable() instanceof BitmapDrawable, "Jazz is blank in Recently");
            Bitmap displayed = ((BitmapDrawable) image.getDrawable()).getBitmap();
            Bitmap original = ((BitmapDrawable) IosAssets.image(host, legacy[0][1], host.dp(112))).getBitmap();
            check(displayed.sameAs(original), "Recently shows a different station image");
            evidence.append("\nJazz playback → first Recently card: offline bitmap ")
                    .append(displayed.getWidth()).append("×").append(displayed.getHeight())
                    .append("; all seven legacy station IDs retain distinct artwork.");
            return null;
        });
    }

    private void shelf(int tab, String title) {
        if (tab != 0) ui(() -> { host.showTab(tab); return null; });
        View label = waitFor(v -> v instanceof TextView && title.contentEquals(((TextView) v).getText()));
        List<String> expected = ui(() -> {
            View heading = label;
            while (!heading.isClickable()) heading = (View) heading.getParent();
            ViewGroup parent = (ViewGroup) heading.getParent();
            HorizontalScrollView viewport = (HorizontalScrollView) parent.getChildAt(parent.indexOfChild(heading) + 1);
            LinearLayout row = (LinearLayout) viewport.getChildAt(0);
            check(row.getChildCount() > 0, "empty source rail: " + title);
            List<String> names = new ArrayList<>();
            for (int i = 0; i < row.getChildCount(); i++) {
                String spoken = row.getChildAt(i).getContentDescription().toString();
                names.add(spoken.replaceFirst("^\\d+\\. ", ""));
            }
            check(heading.performClick(), "heading not actionable: " + title);
            return names;
        });
        View page = waitFor(v -> v.getId() == R.id.expanded_shelf && title.equals(v.getTag())
                && find(v, x -> expected.get(0).contentEquals(description(x))) != null);
        ui(() -> {
            ArrayList<String> rendered = new ArrayList<>();
            collectCards(page, rendered);
            check(expected.equals(rendered), "collection order changed: " + expected + " vs " + rendered);
            View first = find(page, v -> expected.get(0).contentEquals(description(v)) && v.isClickable());
            check(first != null && first.performClick(), "first item did not open");
            return null;
        });
        waitFor(v -> v.getTag() instanceof Catalog.Item && expected.get(0).equals(((Catalog.Item) v.getTag()).title));
        ui(() -> { host.onBackPressed(); return null; });
        waitFor(v -> v == page && v.isShown());
        ui(() -> { host.onBackPressed(); return null; });
        waitFor(v -> !page.isAttachedToWindow() && v instanceof TextView && title.contentEquals(((TextView) v).getText()));
        evidence.append(title).append(": ").append(expected.size()).append(" ordered items; detail and back restored\n");
    }

    private void collectCards(View view, List<String> list) {
        if (view.isClickable() && view.getContentDescription() != null) {
            list.add(description(view));
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collectCards(group.getChildAt(i), list);
        }
    }

    private void click(View v) { ui(() -> { check(v.performClick(), "Missing click: " + description(v)); return null; }); }

    private View waitFor(Predicate<View> predicate) {
        long deadline = SystemClock.uptimeMillis() + 16000;
        do {
            View result = ui(() -> find(host.getWindow().getDecorView(), predicate));
            if (result != null) return result;
            SystemClock.sleep(60);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Service UI did not reach expected state after " + evidence);
    }

    private static String description(View v) {
        return v.getContentDescription() == null ? "" : v.getContentDescription().toString();
    }

    private static View find(View v, Predicate<View> predicate) {
        if (!v.isShown()) return null;
        if (predicate.test(v)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                View candidate = find(group.getChildAt(i), predicate);
                if (candidate != null) return candidate;
            }
        }
        return null;
    }

    private static void send(View view, long down, long time, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(down, time, action, x, y, 0);
        try { view.dispatchTouchEvent(event); } finally { event.recycle(); }
    }

    private static void check(boolean ok, String failure) {
        if (!ok) throw new AssertionError(failure);
    }

    private <T> T ui(Callable<T> task) {
        FutureTask<T> run = new FutureTask<>(task);
        runner.runOnMainSync(run);
        try { return run.get(); } catch (Exception error) { throw new AssertionError(error); }
    }
}
