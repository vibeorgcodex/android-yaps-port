package org.vibeorg.yaps;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Exercises real provider decoders and the persistent snapshot without public network or API keys. */
final class DiscoveryChecks {
    static void run(Context context, Catalog catalog) throws Exception {
        String name = "discovery-check-" + UUID.randomUUID();
        SharedPreferences prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE);
        JSONArray films = new JSONArray();
        for (Catalog.Item item : catalog.cinemaFeed().top) films.put(item.toJson());
        JSONArray open = new JSONArray().put(new JSONObject().put("id", "open-tolstoy-after-ball")
                .put("type", "book").put("title", "После бала").put("subtitle", "Лев Толстой"));
        try {
            cinemaSections(catalog, prefs);
            DiscoveryCatalog source = new DiscoveryCatalog(prefs, films, open, new LinkedHashMap<>());
            JSONArray chart = new JSONArray().put(movie(1, "Кино для взрослых", "age18"))
                    .put(movie(2, "Без подтверждённого возраста", "")).put(movie(3, "Первый фильм", "age12"))
                    .put(movie(4, "Original title only", "age6")).put(movie(3, "Дубль", "age12"))
                    .put(movie(5, "Второй фильм", "age6"));
            Catalog.Shelf kino = source.cinema(chart);
            check(kino.items.size() == 2 && kino.items.get(0).id.equals("kp-3") && kino.items.get(1).id.equals("kp-5")
                    && !kino.ranked, "Safe localized films in original chart order without duplicates or fake ranks");
            check(source.cinema(new JSONArray()) == null, "An empty chart is an unavailable result");
            JSONObject song = new JSONObject().put("id", 9).put("title", "Track").put("explicit_lyrics", false)
                    .put("artist", new JSONObject().put("name", "Artist")).put("preview", "https://example.com/song.mp3")
                    .put("duration", 165);
            check(source.music(new JSONArray().put(new JSONObject(song.toString()).put("explicit_lyrics", true))
                    .put(new JSONObject(song.toString()).put("duration", 12)).put(new JSONObject(song.toString()).put("preview", ""))
                    .put(song)).items.size() == 1, "Only clean playable tracks pass");
            JSONArray store = new JSONArray().put(storeEntry("После бала", "Лев Толстойдругой"));
            check(source.storeBooks(url -> feed(store)) == null, "A namesake cannot displace the author's book");
            store.put(storeEntry("После бала", "Лев Николаевич Толстой"));
            check(source.storeBooks(url -> feed(store)).items.get(0).id.equals("open-tolstoy-after-ball"),
                    "Russian store rank preserves local book identity and full text");
            check(source.storeBooks(url -> { throw new IOException("offline"); }) == null, "Offline store leaves form intact");
            JSONObject views = new JSONObject().put("items", new JSONArray().put(new JSONObject().put("articles", new JSONArray()
                    .put(new JSONObject().put("article", "Служебная:Поиск").put("rank", 1).put("views", 2000))
                    .put(new JSONObject().put("article", "После_бала_(Толстой)/Издание").put("rank", 12).put("views", 200)))));
            check(source.books(url -> views).items.get(0).title.equals("После бала"), "Monthly chart includes only a known literary work");
            Catalog.Shelf empty = new Catalog.Shelf("Недоступная полка", "", "", false, java.util.Collections.emptyList());
            Catalog.Shelf full = new Catalog.Shelf("Для всей семьи", "Кинопоиск", kino.url, false, source.shelf(2).items);
            check(source.saveRows(2, java.util.Arrays.asList(empty, kino, full)).size() == films.length()
                    && !source.needsRefresh(2), "A later full public section survives empty and undersized responses");
            DiscoveryCatalog restored = new DiscoveryCatalog(prefs, films, open, new LinkedHashMap<>());
            check(restored.shelf(2).source.contains("получено") && restored.shelf(2).title.equals(full.title)
                    && restored.shelf(2).items.size() == films.length(), "Complete section survives process restart with its own attribution");
            check(restored.rows(2).stream().noneMatch(row -> row.title.equals(kino.title)), "A two-title chart cannot replace a showcase");
            JSONObject stale = new JSONObject(prefs.getString("shelf_2", "")).put("fetched", System.currentTimeMillis() - TimeUnit.DAYS.toMillis(8));
            prefs.edit().putString("shelf_2", stale.toString()).commit();
            DiscoveryCatalog expired = new DiscoveryCatalog(prefs, films, open, new LinkedHashMap<>());
            check(expired.shelf(2).source.startsWith("Редакционная") && expired.needsRefresh(2), "Expired snapshot cannot impersonate a current chart");
            check(catalog.local().stream().filter(OpenMedia::hasBook).count() >= 17,
                    "Packaged catalog provides seventeen complete offline books");
            for (Catalog.Item item : catalog.local()) {
                if (!OpenMedia.hasBook(item)) continue;
                check(OpenMedia.bookText(context, item).trim().split("\\s+").length >= 125, "Full text for " + item.id);
            }
        } finally {
            context.deleteSharedPreferences(name);
        }
    }

    private static JSONObject movie(int id, String title, String age) throws Exception {
        return new JSONObject().put("kinopoiskId", id).put("nameRu", title).put("ratingAgeLimits", age);
    }

    private static JSONObject storeEntry(String title, String author) throws Exception {
        return new JSONObject().put("id", new JSONObject().put("attributes", new JSONObject().put("im:id", "123")))
                .put("im:name", new JSONObject().put("label", title)).put("im:artist", new JSONObject().put("label", author));
    }

    private static JSONObject feed(JSONArray entries) throws org.json.JSONException {
        return new JSONObject().put("feed", new JSONObject().put("entry", entries));
    }

    private static void cinemaSections(Catalog catalog, SharedPreferences prefs) {
        Catalog.Item film = catalog.cinemaFeed().top.get(0);
        long now = 10 * TimeUnit.DAYS.toMillis(1);
        java.util.Map<String,java.util.List<Catalog.Item>> newRows = new LinkedHashMap<>();
        newRows.put("top", java.util.Collections.singletonList(film));
        newRows.put(CinemaFeed.SECTIONS[0][0], java.util.Collections.singletonList(film));
        CinemaFeed.save(prefs, newRows, now);
        newRows.put("top", java.util.Collections.emptyList());
        CinemaFeed.save(prefs, newRows, now + 10);
        check(CinemaFeed.saved(prefs, now + 10).get("top").get(0).id.equals(film.id),
                "an unavailable collection retains its actual cached titles");
        prefs.edit().putString("cinema." + CinemaFeed.SECTIONS[0][0], "broken").apply();
        check(CinemaFeed.saved(prefs, now + 11).size() == 1, "invalid section isolated");
        check(CinemaFeed.saved(prefs, now + TimeUnit.DAYS.toMillis(7)).isEmpty(), "seven-day source expiry");
    }

    private static void check(boolean valid, String description) {
        if (!valid) throw new AssertionError(description);
    }
}
