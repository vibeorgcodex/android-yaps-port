package org.vibeorg.yaps;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Public discovery data is shared across profiles. It never reads or writes a user's library. */
final class DiscoveryCatalog {
    interface Fetch { JSONObject get(String url) throws IOException, JSONException; }

    private static final String KINO_CHART = "https://www.kinopoisk.ru/lists/movies/top250/";
    private static final String RU_STORE = "https://itunes.apple.com/ru/rss/";
    private static final String WIKI_METRICS = "https://wikimedia.org/api/rest_v1/metrics/pageviews/top/ru.wikisource.org/all-access/";
    private static final DateTimeFormatter DISPLAY_DATE = DateTimeFormatter.ofPattern("dd.MM.uuuu", Locale.ROOT);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("LLLL uuuu", Locale.forLanguageTag("ru"));
    private static final long REFRESH_AFTER = TimeUnit.HOURS.toMillis(12);
    private static final long EXPIRES_AFTER = TimeUnit.DAYS.toMillis(7);
    private static final int LIMIT = 10;
    private static final String GRAEBER_ESSAYS = Catalog.normalize("Главная тайная истина мира");

    private final SharedPreferences cache;
    private final Map<Integer,List<Catalog.Shelf>> bundledRows = new LinkedHashMap<>();
    private final Map<Integer,List<Catalog.Shelf>> savedRows = new LinkedHashMap<>();
    private final Catalog.Shelf[] editorial = new Catalog.Shelf[4];
    private final Catalog.Shelf[] saved = new Catalog.Shelf[4];
    private final long[] fetched = new long[4];
    private final Map<String, Catalog.Item> familyFilms = new LinkedHashMap<>();
    private final Map<String, Catalog.Item> bookArticles = new LinkedHashMap<>();

    DiscoveryCatalog(SharedPreferences cache, JSONArray films, JSONArray open, Map<String, Catalog.Item> index)
            throws JSONException {
        this.cache = cache;
        List<Catalog.Item> movies = new ArrayList<>(), tracks = new ArrayList<>(), books = new ArrayList<>();
        for (int i = 0; i < films.length(); i++) {
            Catalog.Item film = Catalog.Item.fromJson(films.getJSONObject(i));
            movies.add(film);
            familyFilms.put(film.id, film);
            index.putIfAbsent(film.key(), film);
        }
        for (int i = 0; i < open.length(); i++) {
            JSONObject entry = open.getJSONObject(i);
            Catalog.Item item = Catalog.Item.fromJson(entry);
            index.putIfAbsent(item.key(), item);
            if (item.type.equals("track") && item.duration >= 30 && item.media.startsWith("asset:///")) tracks.add(item);
            if (item.type.equals("book")) {
                books.add(item);
                String article = entry.optString("wikiArticle");
                if (article.isEmpty() && item.subtitle.equals("Лев Толстой")) article = item.title + " (Толстой)";
                if (!article.isEmpty()) bookArticles.put(article.replace(' ', '_'), item);
            }
        }
        editorial[1] = new Catalog.Shelf("Музыка для знакомства", "Редакционная подборка · открытые записи",
                tracks.isEmpty() ? "" : tracks.get(0).url, false, tracks);
        editorial[2] = new Catalog.Shelf("Кино для всей семьи", "Редакционная подборка · Кинопоиск", KINO_CHART, false, movies);
        editorial[3] = new Catalog.Shelf("Открытая библиотека", "Редакционная подборка · полные тексты",
                books.isEmpty() ? "" : books.get(0).source, false, books);
        for (int tab = 1; tab <= 3; tab++) restore(tab);
    }

    void configureShelves(JSONArray rows, JSONObject articles, Map<String,Catalog.Item> titles) throws JSONException {
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            int tab = row.getInt("tab");
            JSONArray keys = row.getJSONArray("items");
            List<Catalog.Item> items = new ArrayList<>();
            for (int n = 0; n < keys.length(); n++) {
                Catalog.Item item = titles.get(keys.getString(n));
                if (item == null) throw new JSONException("Missing shelf item " + keys.getString(n));
                items.add(item);
            }
            Catalog.Shelf shelf = new Catalog.Shelf(row.getString("title"), "Редакционная подборка",
                    row.getString("source"), false, items);
            if (row.optBoolean("featured")) editorial[tab] = shelf;
            else bundledRows.computeIfAbsent(tab, ignored -> new ArrayList<>()).add(shelf);
        }
        bookArticles.clear();
        for (java.util.Iterator<String> keys = articles.keys(); keys.hasNext();) {
            String article = keys.next();
            Catalog.Item book = titles.get(articles.getString(article));
            if (book == null) throw new JSONException("Missing edition for article " + article);
            bookArticles.put(article, book);
        }
    }

    // These editions carry a printed 18+ mark. Providers may omit the rating or use a different ID.
    static boolean generalBook(Catalog.Item book) {
        String title = Catalog.normalize(book.title);
        return !book.id.equals("fedorova-35-july") && !book.id.equals("graeber-truth")
                && !title.equals("35 июля") && !title.startsWith("35 июля но это не точно")
                && !title.startsWith(GRAEBER_ESSAYS);
    }

    private static List<Catalog.Item> readItems(JSONArray rows) throws JSONException {
        List<Catalog.Item> items = new ArrayList<>();
        for (int i = 0; i < Math.min(PublicStorefront.CARDS, rows.length()); i++) items.add(Catalog.Item.fromJson(rows.getJSONObject(i)));
        return items;
    }

    private void restore(int tab) {
        try {
            JSONObject snapshot = new JSONObject(cache.getString("shelf_" + tab, "{}"));
            long time = snapshot.getLong("fetched");
            long age = System.currentTimeMillis() - time;
            if (age < 0 || age >= EXPIRES_AFTER) return;
            List<Catalog.Item> entries = readItems(snapshot.getJSONArray("items"));
            if (tab == 3) entries.removeIf(book -> !generalBook(book));
            if (entries.isEmpty()) return;
            String source = snapshot.getString("source"), url = snapshot.getString("url");
            List<Catalog.Shelf> extra = new ArrayList<>();
            JSONArray rows = snapshot.optJSONArray("more");
            for (int i = 0; rows != null && i < Math.min(rows.length(), PublicStorefront.SHELVES - 1); i++) {
                JSONObject row = rows.getJSONObject(i);
                List<Catalog.Item> items = readItems(row.getJSONArray("items"));
                if (!items.isEmpty()) extra.add(new Catalog.Shelf(row.getString("title"), source, url, false, items));
            }
            if (!extra.isEmpty()) savedRows.put(tab, extra);
            saved[tab] = new Catalog.Shelf(snapshot.getString("title").replace("Читают в Викитеке", "Читают сейчас"), source, url, false, entries);
            fetched[tab] = time;
        } catch (JSONException | ClassCastException invalid) { /* Start with the bundled editorial selection. */ }
    }

    synchronized Catalog.Shelf shelf(int tab) {
        if (tab < 1 || tab > 3) return new Catalog.Shelf("", "", "", false, Collections.emptyList());
        long age = System.currentTimeMillis() - fetched[tab];
        return saved[tab] != null && age >= 0 && age < EXPIRES_AFTER ? saved[tab] : editorial[tab];
    }

    synchronized List<Catalog.Shelf> rows(int tab) {
        Catalog.Shelf first = shelf(tab);
        if (first.items.isEmpty()) return Collections.emptyList();
        List<Catalog.Shelf> result = new ArrayList<>();
        result.add(first);
        List<Catalog.Shelf> additional = first == saved[tab] ? savedRows.get(tab) : null;
        result.addAll(additional == null ? bundledRows.getOrDefault(tab, Collections.emptyList()) : additional);
        return Collections.unmodifiableList(result);
    }

    synchronized boolean needsRefresh(int tab) {
        if (tab < 1 || tab > 3) return false;
        long age = System.currentTimeMillis() - fetched[tab];
        return saved[tab] == null || age < 0 || age >= REFRESH_AFTER;
    }

    synchronized List<Catalog.Item> save(int tab, Catalog.Shelf updated) throws JSONException {
        return saveRows(tab, Collections.singletonList(updated));
    }

    synchronized List<Catalog.Item> saveRows(int tab, List<Catalog.Shelf> shelves) throws JSONException {
        if (shelves.isEmpty() || shelves.get(0).items.isEmpty() || !needsRefresh(tab)) return Collections.emptyList();
        Catalog.Shelf updated = shelves.get(0);
        List<Catalog.Item> firstItems = new ArrayList<>(updated.items);
        if (tab == 3) firstItems.removeIf(book -> !generalBook(book));
        if (firstItems.isEmpty()) return Collections.emptyList();
        long now = System.currentTimeMillis();
        String date = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate().format(DISPLAY_DATE);
        Catalog.Shelf dated = new Catalog.Shelf(updated.title, updated.source + " · получено " + date,
                updated.url, false, firstItems);
        JSONArray rows = new JSONArray();
        for (Catalog.Item item : dated.items) rows.put(item.toJson());
        JSONObject snapshot = new JSONObject().put("title", dated.title).put("source", dated.source)
                .put("url", dated.url).put("fetched", now).put("items", rows);
        List<Catalog.Shelf> extra = new ArrayList<>(shelves.subList(1, shelves.size()));
        JSONArray more = new JSONArray();
        for (Catalog.Shelf shelf : extra) {
            JSONArray items = new JSONArray();
            for (Catalog.Item item : shelf.items) items.put(item.toJson());
            more.put(new JSONObject().put("title", shelf.title).put("items", items));
        }
        snapshot.put("more", more);
        cache.edit().putString("shelf_" + tab, snapshot.toString()).apply();
        if (extra.isEmpty()) savedRows.remove(tab);
        else savedRows.put(tab, extra);
        saved[tab] = dated;
        fetched[tab] = now;
        return dated.items;
    }

    Catalog.Shelf cinema(JSONArray chart) {
        Map<String, Catalog.Item> accepted = new LinkedHashMap<>();
        for (int i = 0; i < chart.length() && accepted.size() < LIMIT; i++) {
            JSONObject row = chart.optJSONObject(i);
            if (row == null) continue;
            String title = row.isNull("name") ? row.optString("nameRu") : row.optString("name");
            if (!localizedFilmTitle(title)) continue;
            Catalog.Item item = Catalog.movie(row);
            if (item == null) continue;
            String age = row.isNull("ageRating") ? row.optString("ratingAgeLimits") : row.optString("ageRating");
            if (!safeAge(age) && !(age.isEmpty() && familyFilms.containsKey(item.id))) continue;
            accepted.putIfAbsent(item.key(), item);
        }
        return shelf("Семейное кино из Топ-250", "Кинопоиск · Топ-250", KINO_CHART, accepted);
    }

    private static boolean localizedFilmTitle(String title) {
        return title.matches(".*[А-Яа-яЁё].*") || title.matches("[0-9]+(?:[ .:–-][0-9]+)*");
    }

    static boolean safeAge(String rating) {
        return rating != null && rating.trim().matches("(?i)(?:age)?(?:0|6|12)\\+?|G|PG");
    }

    Catalog.Shelf storeMovies(Fetch fetch) throws IOException, JSONException {
        String url = RU_STORE + "topmovies/limit=50/json";
        Map<String, Catalog.Item> accepted = new LinkedHashMap<>();
        for (JSONObject row : storeEntries(fetch.get(url))) {
            String id = row.optJSONObject("id").optJSONObject("attributes").optString("im:id");
            String name = label(row, "im:name"), age = label(row, "im:contentAdvisoryRating");
            if (!id.matches("[0-9]+") || !localizedFilmTitle(name) || !safeAge(age)) continue;
            Catalog.Item movie = new Catalog.Item("itunes-film-" + id, "movie", name, age, label(row, "summary"),
                    storeCover(row), sample(row), "https://itunes.apple.com/ru/movie/id" + id);
            accepted.putIfAbsent(movie.key(), movie);
            if (accepted.size() == LIMIT) break;
        }
        return shelf("Семейное кино в России", "iTunes Store · российский чарт фильмов", url, accepted);
    }

    Catalog.Shelf storeTracks(Fetch fetch) {
        try {
            String url = RU_STORE + "topsongs/limit=50/json";
            Map<String, Catalog.Item> accepted = new LinkedHashMap<>();
            for (JSONObject row : storeEntries(fetch.get(url))) {
                String id = row.getJSONObject("id").getJSONObject("attributes").optString("im:id");
                String media = sample(row), title = label(row, "im:name"), artist = label(row, "im:artist");
                if (!id.matches("[0-9]+") || media.isEmpty() || title.isEmpty() || artist.isEmpty()) continue;
                if (label(row, "im:contentAdvisoryRating").toLowerCase(Locale.ROOT).contains("explicit")) continue;
                Catalog.Item track = new Catalog.Item("itunes-track-" + id, "track", title, artist, "", storeCover(row),
                        media, "https://music.apple.com/ru/song/" + id);
                JSONObject album = row.optJSONObject("im:collection");
                if (album != null) {
                    JSONObject link = album.optJSONObject("link");
                    JSONObject attributes = link == null ? null : link.optJSONObject("attributes");
                    String release = label(album, "im:name");
                    java.util.regex.Matcher releaseId = java.util.regex.Pattern.compile("/(?:id)?([0-9]+)(?:[/?#]|$)")
                            .matcher(attributes == null ? "" : attributes.optString("href"));
                    if (!release.isEmpty() && releaseId.find()) track = track.withAlbum("itunes-album-" + releaseId.group(1), release);
                }
                accepted.putIfAbsent(track.key(), track);
                if (accepted.size() == LIMIT) break;
            }
            return shelf("Популярные треки в России", "iTunes Store · российский чарт песен", url, accepted);
        } catch (IOException | JSONException unavailable) { return null; }
    }

    private static List<JSONObject> storeEntries(JSONObject response) {
        List<JSONObject> rows = new ArrayList<>();
        JSONObject feed = response.optJSONObject("feed");
        JSONArray entries = feed == null ? null : feed.optJSONArray("entry");
        if (entries == null) return rows;
        for (int i = 0; i < entries.length(); i++) {
            JSONObject row = entries.optJSONObject(i);
            if (row != null && row.optJSONObject("id") != null && row.optJSONObject("id").optJSONObject("attributes") != null) rows.add(row);
        }
        return rows;
    }

    private static String storeCover(JSONObject row) {
        JSONArray images = row.optJSONArray("im:image");
        if (images == null || images.length() == 0) return "";
        JSONObject largest = images.optJSONObject(images.length() - 1);
        return largest == null ? "" : largest.optString("label");
    }

    private static String sample(JSONObject row) {
        JSONArray links = row.optJSONArray("link");
        if (links == null) return "";
        for (int i = 0; i < links.length(); i++) {
            JSONObject link = links.optJSONObject(i);
            JSONObject attr = link == null ? null : link.optJSONObject("attributes");
            if (attr == null || !"enclosure".equals(attr.optString("rel"))) continue;
            JSONObject duration = link.optJSONObject("im:duration");
            String media = attr.optString("href");
            if (duration != null && duration.optLong("label", 0) >= 30_000 && media.startsWith("https://")) return media;
        }
        return "";
    }

    private static String label(JSONObject row, String key) {
        JSONObject value = row.optJSONObject(key);
        return value == null ? "" : value.optString("label").trim();
    }

    Catalog.Shelf music(JSONArray chart) {
        Map<String, Catalog.Item> accepted = new LinkedHashMap<>();
        for (int i = 0; i < chart.length() && accepted.size() < LIMIT; i++) {
            JSONObject row = chart.optJSONObject(i);
            if (row == null || row.isNull("explicit_lyrics") || row.optBoolean("explicit_lyrics", true)
                    || !row.optBoolean("readable", true) || row.optInt("duration") < 30) continue;
            Catalog.Item item = Catalog.music(row, "track", null);
            if (item != null && item.media.startsWith("https://")) accepted.putIfAbsent(item.key(), item);
        }
        return shelf("Популярные треки", "Deezer · международный чарт", "https://www.deezer.com/channels/charts", accepted);
    }

    Catalog.Shelf storeBooks(Fetch fetch) {
        String url = RU_STORE + "topfreeebooks/limit=100/json";
        try {
            Map<String, Catalog.Item> accepted = new LinkedHashMap<>();
            for (JSONObject row : storeEntries(fetch.get(url))) {
                String title = Catalog.normalize(label(row, "im:name"));
                String author = Catalog.normalize(label(row, "im:artist"));
                if (title.isEmpty() || author.isEmpty()) continue;
                for (Catalog.Item book : editorial[3].items) {
                    String[] fullName = Catalog.normalize(book.subtitle).split(" ");
                    if (title.equals(Catalog.normalize(book.title)) && (" " + author + " ").contains(" " + fullName[fullName.length - 1] + " ")) {
                        accepted.putIfAbsent(book.key(), book);
                        break;
                    }
                }
                if (accepted.size() == LIMIT) break;
            }
            return shelf("Популярные бесплатные книги", "Apple Books · российский чарт, доступные полные тексты", url, accepted);
        } catch (IOException | JSONException unavailable) { return null; }
    }

    Catalog.Shelf books(Fetch fetch) throws IOException, JSONException {
        YearMonth previous = YearMonth.from(LocalDate.now(ZoneOffset.UTC)).minusMonths(1);
        String url = WIKI_METRICS + previous.format(DateTimeFormatter.ofPattern("uuuu/MM", Locale.ROOT)) + "/all-days";
        JSONArray months = fetch.get(url).optJSONArray("items");
        if (months == null || months.length() == 0 || months.optJSONObject(0) == null) return null;
        JSONArray chart = months.getJSONObject(0).optJSONArray("articles");
        if (chart == null) return null;
        Map<String, Catalog.Item> accepted = new LinkedHashMap<>();
        for (int i = 0; i < chart.length() && accepted.size() < LIMIT; i++) {
            JSONObject row = chart.optJSONObject(i);
            if (row == null || row.optLong("views") <= 0 || row.optInt("rank") <= 0) continue;
            String article = row.optString("article");
            int edition = article.indexOf('/');
            Catalog.Item book = bookArticles.get(edition < 0 ? article : article.substring(0, edition));
            if (book != null) accepted.putIfAbsent(book.key(), book);
        }
        return shelf("Читают сейчас", "Русская Викитека · просмотры за " + previous.format(MONTH), url, accepted);
    }

    private static Catalog.Shelf shelf(String title, String source, String url, Map<String, Catalog.Item> entries) {
        return entries.isEmpty() ? null : new Catalog.Shelf(title, source, url, false, new ArrayList<>(entries.values()));
    }
}
