package org.vibeorg.yaps;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Builds a local shelf from an explicitly imported list and the films' actual credits. */
final class KinopoiskFilms {
    private static final Pattern LINK = Pattern.compile(
            "(?i)(?<![\\w.:/@-])https://(?:www\\.)?kinopoisk\\.ru/(film|series)/([1-9][0-9]{0,9})(?=[/?#\\s]|$)");
    static final Catalog.Shelf EMPTY = new Catalog.Shelf("", "", "", false, Collections.emptyList());

    static Matcher link(String text) {
        return LINK.matcher(text);
    }

    static String id(Catalog.Item item) {
        if (item.id.matches("kp-[1-9][0-9]{0,9}")) return item.id;
        return id(item.url);
    }

    static String id(String url) {
        Matcher match = link(url);
        return match.find() ? "kp-" + match.group(2) : "";
    }

    static Catalog.Item find(String id, List<Catalog.Item> catalogue, JSONObject facts) {
        for (Catalog.Item item : catalogue) {
            if ((item.type.equals("movie") || item.type.equals("series")) && id.equals(id(item))) return item;
        }
        JSONObject entry = facts.optJSONObject(id);
        if (entry == null || entry.optString("title").isEmpty() || !id.matches("kp-[0-9]+")) return null;
        String number = id.substring(3);
        return new Catalog.Item(id, "movie", entry.optString("title"), entry.optString("year"), "",
                "https://st.kp.yandex.net/images/film_iphone/iphone360_" + number + ".jpg", "",
                "https://www.kinopoisk.ru/film/" + number + "/");
    }

    static Catalog.Shelf shelf(Context context, Library library, Catalog catalogue) {
        List<Catalog.Item> imported = library.importedFilms();
        if (imported.isEmpty()) return EMPTY;
        Map<String, Integer> ratings = new HashMap<>();
        for (Catalog.Item item : imported) ratings.put(id(item), library.importedRating(item));
        return rank(imported, ratings, catalogue.local(), FilmFacts.index(context));
    }

    static Catalog.Shelf rank(List<Catalog.Item> imported, Map<String, Integer> ratings,
                              List<Catalog.Item> catalogue, JSONObject facts) {
        Set<String> seen = new HashSet<>();
        List<Catalog.Item> seeds = new ArrayList<>();
        for (Catalog.Item item : imported) {
            String key = id(item);
            seen.add(key);
            int rating = ratings.getOrDefault(key, 0);
            if ((rating == 0 || rating >= 7) && facts.has(key)) seeds.add(item);
        }
        seeds.sort(Comparator.comparingInt((Catalog.Item i) -> ratings.getOrDefault(id(i), 0)).reversed());
        for (Catalog.Item seed : seeds) {
            JSONObject basis = facts.optJSONObject(id(seed));
            Set<String> directors = names(basis, "directors");
            Set<String> actors = names(basis, "actors");
            Map<String, Integer> score = new HashMap<>();
            for (Iterator<String> it = facts.keys(); it.hasNext();) {
                String key = it.next();
                if (seen.contains(key) || !key.startsWith("kp-")) continue;
                JSONObject candidate = facts.optJSONObject(key);
                int matches = shared(directors, candidate.optJSONArray("directors")) * 4
                        + shared(actors, candidate.optJSONArray("actors"));
                if (matches > 0) score.put(key, matches);
            }
            List<String> ranked = new ArrayList<>(score.keySet());
            ranked.sort(Comparator.<String>comparingInt(score::get).reversed().thenComparing(Comparator.naturalOrder()));
            List<Catalog.Item> movies = new ArrayList<>();
            for (String key : ranked) {
                Catalog.Item movie = find(key, catalogue, facts);
                if (movie != null) movies.add(movie);
                if (movies.size() == 6) break;
            }
            if (!movies.isEmpty()) {
                boolean rated = ratings.getOrDefault(id(seed), 0) > 0;
                String source = rated ? "По вашей оценке в Кинопоиске" : "Из вашего списка Кинопоиска";
                return new Catalog.Shelf("Похоже на «" + seed.title + "»",
                        source + " · общие режиссёры или актёры", "", false, movies);
            }
        }
        return EMPTY;
    }

    private static Set<String> names(JSONObject film, String field) {
        Set<String> result = new HashSet<>();
        JSONArray entries = film.optJSONArray(field);
        for (int i = 0; entries != null && i < entries.length(); i++) result.add(entries.optString(i));
        result.remove("");
        return result;
    }

    private static int shared(Set<String> names, JSONArray cast) {
        int matches = 0;
        for (int i = 0; cast != null && i < cast.length(); i++) if (names.contains(cast.optString(i))) matches++;
        return matches;
    }

    private KinopoiskFilms() {}
}
