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
    PublicBookShowcase publicBooks;
    private final Map<Integer,List<Catalog.Shelf>> bundledRows = new LinkedHashMap<>();
    private final Map<Integer,List<Catalog.Shelf>> savedRows = new LinkedHashMap<>();
    private final Map<Integer,List<Catalog.Shelf>> bundledViews = new LinkedHashMap<>();
    private final Map<Integer,List<Catalog.Shelf>> publishedViews = new LinkedHashMap<>();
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
        bundledViews.clear();
        publishedViews.clear();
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
            List<Catalog.Shelf> restored = new ArrayList<>();
            String source = snapshot.getString("source"), url = snapshot.getString("url");
            restoreRow(tab, snapshot, source, url, restored);
            JSONArray rows = snapshot.optJSONArray("more");
            for (int i = 0; rows != null && i < Math.min(rows.length(), PublicStorefront.SHELVES - 1); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null) restoreRow(tab, row, source, url, restored);
            }
            if (restored.isEmpty()) return;
            saved[tab] = restored.remove(0);
            if (!restored.isEmpty()) savedRows.put(tab, restored);
            fetched[tab] = time;
        } catch (JSONException | ClassCastException invalid) { /* Start with the bundled editorial selection. */ }
    }

    private static void restoreRow(int tab, JSONObject row, String source, String url, List<Catalog.Shelf> shelves) {
        try {
            List<Catalog.Item> items = readItems(row.getJSONArray("items"));
            if (tab == 3) items.removeIf(book -> !generalBook(book));
            if (!items.isEmpty()) shelves.add(new Catalog.Shelf(
                    row.getString("title").replace("Читают в Викитеке", "Читают сейчас"),
                    row.optString("source", source), row.optString("url", url), row.optBoolean("ranked"), items));
        } catch (JSONException malformed) { /* Other sections in this snapshot can still be used. */ }
    }

    synchronized Catalog.Shelf shelf(int tab) {
        List<Catalog.Shelf> shelves = rows(tab, false);
        return shelves.isEmpty() ? new Catalog.Shelf("", "", "", false, Collections.emptyList()) : shelves.get(0);
    }

    synchronized List<Catalog.Shelf> rows(int tab) {
        return rows(tab, false);
    }

    synchronized List<Catalog.Shelf> rows(int tab, boolean narration) {
        if (tab < 1 || tab > 3 || (narration && tab != 3)) return Collections.emptyList();
        long age = System.currentTimeMillis() - fetched[tab];
        boolean current = age >= 0 && age < EXPIRES_AFTER && saved[tab] != null;
        int key = narration ? 4 : tab;
        Map<Integer,List<Catalog.Shelf>> cache = current ? publishedViews : bundledViews;
        List<Catalog.Shelf> ready = cache.get(key);
        if (ready != null) return ready;
        List<Catalog.Shelf> bundled = new ArrayList<>();
        bundled.add(editorial[tab]);
        bundled.addAll(bundledRows.getOrDefault(tab, Collections.emptyList()));
        List<Catalog.Shelf> published = new ArrayList<>();
        if (current) {
            published.add(saved[tab]);
            published.addAll(savedRows.getOrDefault(tab, Collections.emptyList()));
        }
        ready = DiscoveryShelves.compose(tab, narration, published, bundled);
        if (tab == 3 && publicBooks != null) {
            List<Catalog.Shelf> exact = publicBooks.rows(narration, true);
            if (!exact.isEmpty()) {
                List<Catalog.Shelf> all = new ArrayList<>(exact);
                all.addAll(ready);
                ready = Collections.unmodifiableList(all);
            }
        }
        cache.put(key, ready);
        return ready;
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
        if (!needsRefresh(tab)) return Collections.emptyList();
        long now = System.currentTimeMillis();
        String date = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate().format(DISPLAY_DATE);
        List<Catalog.Shelf> extra = new ArrayList<>();
        JSONArray sections = new JSONArray();
        for (Catalog.Shelf shelf : shelves) {
            List<Catalog.Item> items = new ArrayList<>(shelf.items);
            if (tab == 3) items.removeIf(book -> !generalBook(book));
            if (items.isEmpty()) continue;
            Catalog.Shelf dated = new Catalog.Shelf(shelf.title, shelf.source + " · получено " + date,
                    shelf.url, shelf.ranked, items);
            JSONArray encoded = new JSONArray();
            for (Catalog.Item item : items) encoded.put(item.toJson());
            sections.put(new JSONObject().put("title", dated.title).put("source", dated.source)
                    .put("url", dated.url).put("ranked", dated.ranked).put("items", encoded));
            extra.add(dated);
            if (extra.size() == PublicStorefront.SHELVES) break;
        }
        if (extra.isEmpty()) return Collections.emptyList();
        Catalog.Shelf dated = extra.remove(0);
        JSONObject snapshot = (JSONObject) sections.remove(0);
        snapshot.put("more", sections).put("fetched", now);
        cache.edit().putString("shelf_" + tab, snapshot.toString()).apply();
        if (extra.isEmpty()) savedRows.remove(tab);
        else savedRows.put(tab, extra);
        saved[tab] = dated;
        fetched[tab] = now;
        publishedViews.remove(tab);
        if (tab == 3) publishedViews.remove(4);
        return shelf(tab).items;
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
