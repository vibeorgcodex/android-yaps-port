package org.vibeorg.yaps;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** The cinema screen reserves each film for its first section, as in CinemaCatalog.swift. */
final class CinemaFeed {
    static final String[][] SECTIONS = {
            {"cannes-golden-palm", "Авторское кино"}, {"top_50_documentary", "Документальное"},
            {"box-russia-dollar", "Смотреть на выходных"}, {"oscar-best-film", "Оскароносцы"},
            {"top_100_scifi_by_total_scifi_online", "Фантастика"}, {"top_100_animation_by_time_out", "Мультфильмы"}
    };
    final List<Catalog.Item> promos, offlinePromos, top;
    final List<Catalog.Shelf> rows;

    private CinemaFeed(List<Catalog.Item> promos, List<Catalog.Item> offlinePromos, List<Catalog.Item> top, List<Catalog.Shelf> rows) {
        this.promos = promos;
        this.offlinePromos = offlinePromos;
        this.top = top;
        this.rows = rows;
    }

    static CinemaFeed personal(List<Catalog.Shelf> rows) {
        List<Catalog.Item> first = rows.isEmpty() ? Collections.emptyList() : rows.get(0).items;
        return new CinemaFeed(first, first, Collections.emptyList(), rows);
    }

    static Map<String,List<Catalog.Item>> offline(JSONObject source, List<Catalog.Item> catalog) throws JSONException {
        Map<String,Catalog.Item> known = new LinkedHashMap<>();
        for (Catalog.Item item : catalog) known.put(item.id, item);
        Map<String,List<Catalog.Item>> result = new LinkedHashMap<>();
        for (java.util.Iterator<String> sections = source.keys(); sections.hasNext();) {
            String section = sections.next();
            JSONArray entries = source.getJSONArray(section);
            List<Catalog.Item> films = new ArrayList<>();
            for (int i = 0; i < entries.length(); i++) {
                JSONObject row = entries.getJSONObject(i);
                String id = row.getString("id");
                Catalog.Item film = known.get(id);
                if (film == null) {
                    String number = id.substring(3);
                    film = new Catalog.Item(id, "movie", row.getString("title"), row.getString("year"), "",
                            "https://st.kp.yandex.net/images/film_iphone/iphone360_" + number + ".jpg", "",
                            "https://www.kinopoisk.ru/film/" + number + "/");
                }
                films.add(film);
            }
            result.put(section, Collections.unmodifiableList(films));
        }
        return result;
    }

    private static final long CACHE_LIFETIME_MS = 7L * 24 * 60 * 60 * 1000;

    static Map<String,List<Catalog.Item>> saved(SharedPreferences preferences, long now) {
        Map<String,List<Catalog.Item>> result = new LinkedHashMap<>();
        readSaved(preferences, now, "top", result);
        for (String[] spec : SECTIONS) readSaved(preferences, now, spec[0], result);
        return result;
    }

    private static void readSaved(SharedPreferences prefs, long now, String key, Map<String,List<Catalog.Item>> result) {
        String snapshot = prefs.getString("cinema." + key, "");
        if (snapshot.isEmpty()) return;
        try {
            JSONObject data = new JSONObject(snapshot);
            long age = now - data.getLong("at");
            if (age < 0 || age >= CACHE_LIFETIME_MS) return;
            JSONArray items = data.getJSONArray("films");
            List<Catalog.Item> movies = new ArrayList<>();
            for (int i = 0; i < Math.min(30, items.length()); i++) movies.add(Catalog.Item.fromJson(items.getJSONObject(i)));
            if (!movies.isEmpty()) result.put(key, movies);
        } catch (JSONException ignored) {
            // A single invalid section must not suppress other usable cached collections.
        }
    }

    static void save(SharedPreferences prefs, Map<String,List<Catalog.Item>> groups, long now) {
        SharedPreferences.Editor editor = prefs.edit();
        for (Map.Entry<String,List<Catalog.Item>> group : groups.entrySet()) {
            List<Catalog.Item> movies = group.getValue();
            if (movies.isEmpty()) continue;
            JSONArray records = new JSONArray();
            for (Catalog.Item movie : movies.subList(0, Math.min(30, movies.size()))) records.put(movie.toJson());
            try {
                editor.putString("cinema." + group.getKey(), new JSONObject()
                        .put("at", now).put("films", records).toString());
            } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        }
        editor.apply();
    }

    static CinemaFeed compose(Map<String,List<Catalog.Item>> bundled, Map<String,List<Catalog.Item>> online, long salt) {
        Set<String> ids = new HashSet<>(), titles = new HashSet<>();
        List<Catalog.Item> promoPool = new ArrayList<>(bundled.get("promo"));
        // The opening film from the reference remains available offline. Rotate the neighbouring slides per session.
        Collections.shuffle(promoPool.subList(1, promoPool.size()), new Random(salt));
        Set<String> bundledArt = new HashSet<>();
        for (Catalog.Item film : promoPool) bundledArt.add(film.id);
        List<Catalog.Item> livePromos = new ArrayList<>();
        for (String[] spec : SECTIONS) {
            for (Catalog.Item film : online.getOrDefault(spec[0], Collections.emptyList())) {
                if (!film.description.isEmpty() && (bundledArt.contains(film.id)
                        || !film.cinemaLogo.isEmpty() && !film.cinemaBackdrop.isEmpty())) livePromos.add(film);
            }
        }
        Collections.shuffle(livePromos, new Random(salt));
        livePromos.sort(java.util.Comparator.comparing(film -> film.cinemaLogo.isEmpty()));
        livePromos.addAll(promoPool);
        List<Catalog.Item> promos = select(livePromos, 6, ids, titles);
        List<Catalog.Item> ranked = new ArrayList<>(online.getOrDefault("top", Collections.emptyList()));
        ranked.addAll(bundled.get("top"));
        List<Catalog.Item> top = select(ranked, 10, ids, titles);
        List<Catalog.Shelf> sections = new ArrayList<>();
        for (String[] spec : SECTIONS) {
            String key = spec[0];
            List<Catalog.Item> candidates = new ArrayList<>(online.getOrDefault(key, Collections.emptyList()));
            Collections.shuffle(candidates, new Random(salt ^ key.hashCode()));
            List<Catalog.Item> backup = new ArrayList<>(bundled.get(key));
            Collections.shuffle(backup, new Random(salt ^ ~key.hashCode()));
            candidates.addAll(backup);
            List<Catalog.Item> chosen = select(candidates, 15, ids, titles);
            if (!chosen.isEmpty()) sections.add(new Catalog.Shelf(spec[1], "", "", false, chosen));
        }
        return new CinemaFeed(promos, promoPool, top, sections);
    }

    private static List<Catalog.Item> select(List<Catalog.Item> candidates, int count, Set<String> ids, Set<String> titles) {
        List<Catalog.Item> chosen = new ArrayList<>();
        for (Catalog.Item film : candidates) {
            String name = film.title.trim().toLowerCase(Locale.ROOT).replace('ё', 'е');
            if (name.isEmpty() || ids.contains(film.id) || titles.contains(name)) continue;
            ids.add(film.id);
            titles.add(name);
            chosen.add(film);
            if (chosen.size() == count) break;
        }
        return Collections.unmodifiableList(chosen);
    }
}
