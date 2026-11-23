package org.vibeorg.yaps;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/** MovieDetails-style normalization for both Kinopoisk providers and the bundled catalogue. */
final class FilmFacts {
    private static final String[][] CREW = {{"director", "Режиссёр"}, {"writer", "Сценарист"},
            {"operator", "Оператор"}, {"composer", "Композитор"}, {"designer", "Художник"},
            {"producer", "Продюсер"}, {"editor", "Монтажёр"}};
    private static JSONObject seedIndex;

    final Catalog.Item item;
    final String lead, synopsis, accent, backdrop, logo;
    final List<Catalog.Item> cast = new ArrayList<>(), crew = new ArrayList<>(), similar = new ArrayList<>();
    final LinkedHashMap<String, String> rows = new LinkedHashMap<>();

    static synchronized JSONObject index(Context context) {
        if (seedIndex == null) {
            try {
                seedIndex = readIndex(context, "film-details.json");
                JSONObject credits = readIndex(context, "film-credits.json");
                for (java.util.Iterator<String> it = credits.keys(); it.hasNext();) {
                    String key = it.next();
                    JSONObject old = seedIndex.optJSONObject(key);
                    JSONObject extra = credits.getJSONObject(key);
                    if (old == null) seedIndex.put(key, extra);
                    else if (!old.has("title")) old.put("title", extra.getString("title"));
                }
            } catch (IOException | JSONException ignored) {
                seedIndex = new JSONObject();
            }
        }
        return seedIndex;
    }

    private static JSONObject readIndex(Context context, String path) throws IOException, JSONException {
        try (InputStream file = context.getAssets().open(path);
             InputStreamReader reader = new InputStreamReader(file, StandardCharsets.UTF_8)) {
            StringBuilder text = new StringBuilder();
            char[] buffer = new char[4096];
            int length;
            while ((length = reader.read(buffer)) != -1) text.append(buffer, 0, length);
            return new JSONObject(text.toString());
        }
    }

    FilmFacts(Catalog.Item seed, JSONObject online, JSONObject all, List<Catalog.Item> catalogue) {
        JSONObject record = all.optJSONObject(seed.id);
        if (record == null) record = new JSONObject();
        if (online == null) online = new JSONObject();
        Catalog.Item resolved = Catalog.movie(online);
        item = resolved == null ? seed : Catalog.merge(seed, resolved);
        String full = first(value(online, "description"), value(record, "synopsis"), item.description);
        lead = first(value(online, "shortDescription"), EntityHeaderView.lead(item.description),
                EntityHeaderView.lead(full));
        synopsis = full.startsWith(lead) ? full.substring(lead.length()).trim() : full;
        String still = value(online, "coverUrl");
        JSONObject image = online.optJSONObject("backdrop");
        backdrop = first(image == null ? "" : value(image, "url"), still, item.cinemaBackdrop);
        JSONObject titleImage = online.optJSONObject("logo");
        logo = first(titleImage == null ? "" : value(titleImage, "url"), value(online, "logoUrl"), item.cinemaLogo);
        String original = first(item.altTitle, value(record, "original"));
        if (!original.equals(item.title)) put("Оригинал", original);
        String year = first(value(online, "year"), value(record, "year"),
                item.subtitle.matches("[12][0-9]{3}") ? item.subtitle : "");
        put("Год", year);
        List<String> genres = names(online, "genres", "genre", record);
        put("Жанр", first(item.filmFact("genre"),join(genres, 3)));
        put("Страна", first(item.filmFact("country"),join(names(online, "countries", "country", record), 2)));
        List<String> directors = credits(online, record);
        put("Режиссёр", join(directors, 2));
        int minutes = item.duration > 0 ? item.duration / 60 : record.optInt("minutes");
        if (minutes > 0) put("Длительность", duration(minutes));
        JSONObject rating = online.optJSONObject("rating");
        double score = rating == null ? 0 : rating.optDouble("kp", 0);
        if (score <= 0) score = online.optDouble("ratingKinopoisk", 0);
        String rated = score > 0 && score <= 10 ? String.format(Locale.forLanguageTag("ru"), "%.1f", score) : "";
        put("Оценка", first(item.filmFact("rating"),rated));
        String age = first(value(online, "ageRating"), value(online, "ratingAgeLimits").replace("age", ""));
        put("Возраст",first(item.filmFact("age"), age.matches("[0-9]{1,2}") ? age + "+" : ""));
        int rank = online.optInt("top250");
        accent = rank > 0 && rank <= 250 ? "№ " + rank + " в Топ-250 Кинопоиска"
                : rated.isEmpty() ? "" : "Кинопоиск • " + rated;

        JSONArray recommendations = online.optJSONArray("similarMovies");
        for (int i = 0; recommendations != null && i < recommendations.length() && similar.size() < 9; i++) {
            JSONObject entry = recommendations.optJSONObject(i);
            Catalog.Item candidate = entry == null ? null : Catalog.movie(entry);
            if (candidate != null && !candidate.id.equals(item.id)) similar.add(candidate);
        }
        if (similar.isEmpty() && !genres.isEmpty()) {
            for (Catalog.Item candidate : catalogue) {
                JSONObject other = all.optJSONObject(candidate.id);
                if (other == null || candidate.id.equals(item.id)) continue;
                if (!Collections.disjoint(genres, names(other, "genres", "name", other))) similar.add(candidate);
                if (similar.size() == 9) break;
            }
        }
    }

    String metadata() {
        List<String> pieces = new ArrayList<>();
        for (String key : new String[]{"Год", "Жанр", "Длительность", "Страна", "Возраст"}) {
            String value = rows.get(key);
            if (value != null) pieces.add(value.split(", ")[0]);
        }
        return pieces.isEmpty() ? item.subtitle : String.join(" • ", pieces);
    }

    static List<Catalog.Item> filmography(Context context, Catalog.Item person,
                                           Catalog.Item origin, List<Catalog.Item> catalogue) {
        List<Catalog.Item> films = new ArrayList<>();
        if (origin != null) films.add(origin);
        JSONObject index = index(context);
        for (java.util.Iterator<String> it = index.keys(); it.hasNext();) {
            String id = it.next();
            JSONObject data = index.optJSONObject(id);
            if (data == null || (origin != null && id.equals(origin.id))) continue;
            for (String field : new String[]{"actors", "directors", "writers"}) {
                if (names(data, field, "name", data).contains(person.title)) {
                    Catalog.Item movie = null;
                    for (Catalog.Item local : catalogue) {
                        if (local.id.equals(id)) { movie = local; break; }
                    }
                    if (movie == null) movie = KinopoiskFilms.find(id, Collections.emptyList(), index);
                    if (movie != null) films.add(movie);
                    break;
                }
            }
        }
        return films;
    }

    private List<String> credits(JSONObject online, JSONObject local) {
        List<String> directors = new ArrayList<>();
        JSONArray people = online.optJSONArray("persons");
        for (int i = 0; people != null && i < people.length() && cast.size() < 12; i++) {
            JSONObject row = people.optJSONObject(i);
            if (row == null || !"actor".equals(value(row, "enProfession"))) continue;
            addOnline(cast, row, value(row, "description"));
        }
        for (String[] job : CREW) {
            int accepted = 0;
            for (int i = 0; people != null && i < people.length() && accepted < 3 && crew.size() < 12; i++) {
                JSONObject row = people.optJSONObject(i);
                if (row == null || !job[0].equals(value(row, "enProfession"))) continue;
                Catalog.Item credit = addOnline(crew, row, job[1]);
                if (credit == null) continue;
                if ("director".equals(job[0])) directors.add(credit.title);
                accepted++;
            }
        }
        if (cast.isEmpty()) addOffline(cast, local, "actors", "");
        if (directors.isEmpty()) {
            directors = names(local, "directors", "name", local);
            addOffline(crew, local, "directors", "Режиссёр");
        }
        if (people == null || people.length() == 0) addOffline(crew, local, "writers", "Сценарист");
        return directors;
    }

    private static Catalog.Item addOnline(List<Catalog.Item> result, JSONObject row, String role) {
        Catalog.Item person = Catalog.kinoPerson(row);
        if (person == null) return null;
        Catalog.Item credit = new Catalog.Item(person.id, "person", person.title, role, "",
                person.image, "", person.url);
        for (Catalog.Item seen : result) if (seen.id.equals(credit.id)) return null;
        result.add(credit);
        return credit;
    }

    private static void addOffline(List<Catalog.Item> result, JSONObject local, String field, String role) {
        for (String name : names(local, field, "name", local)) {
            boolean exists = false;
            for (Catalog.Item credit : result) if (credit.title.equals(name)) exists = true;
            if (!exists) result.add(new Catalog.Item("credit-" + name, "person", name, role, "", "", "", ""));
        }
    }

    private void put(String label, String value) {
        if (!value.isEmpty()) rows.put(label, value);
    }

    private static List<String> names(JSONObject row, String field, String alias, JSONObject fallback) {
        JSONArray values = row.optJSONArray(field);
        if (values == null || values.length() == 0) values = fallback.optJSONArray(field);
        List<String> entries = new ArrayList<>();
        for (int i = 0; values != null && i < values.length(); i++) {
            JSONObject obj = values.optJSONObject(i);
            String name = obj == null ? values.optString(i, "").trim() : first(value(obj, "name"), value(obj, alias));
            if (!name.isEmpty() && !"null".equals(name) && !entries.contains(name)) entries.add(name);
        }
        return entries;
    }

    private static String join(List<String> values, int limit) {
        return String.join(", ", values.subList(0, Math.min(limit, values.size())));
    }

    private static String duration(int minutes) {
        return minutes < 60 ? minutes + " мин" : minutes / 60 + " ч"
                + (minutes % 60 == 0 ? "" : " " + minutes % 60 + " мин");
    }

    private static String value(JSONObject row, String field) {
        return row.isNull(field) ? "" : row.optString(field, "").trim();
    }

    private static String first(String... choices) {
        for (String value : choices) if (!value.isEmpty()) return value;
        return "";
    }
}
