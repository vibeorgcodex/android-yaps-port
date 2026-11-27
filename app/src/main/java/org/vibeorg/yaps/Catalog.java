package org.vibeorg.yaps;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.Html;
import android.util.LruCache;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Bundled catalog and bounded clients for the same public catalogs as the iOS prototype. */
public final class Catalog {
    private static final String KINO = "https://api.poiskkino.dev";
    private static final String KINO_FALLBACK = "https://kinopoiskapiunofficial.tech";
    private static final String DEEZER = "https://api.deezer.com";
    private static final String BOOKS = "https://www.googleapis.com/books/v1";
    private static final String WIKI = "https://ru.wikipedia.org";
    private static final int LIMIT = 10;
    private static final int RESPONSE_LIMIT = 768 * 1024;
    private static final long CACHE_LIFE_MS = TimeUnit.MINUTES.toMillis(30);
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern ONE_LETTER = Pattern.compile("(?iu)(?<![\\p{L}])([\\p{L}]) (?=\\p{L})");
    private static final ExecutorService SEARCH_PROVIDERS = Executors.newFixedThreadPool(6);
    private static final int[] SEARCH_ORDER = {SearchResults.TRACK, SearchResults.CINEMA, SearchResults.BOOKS,
            SearchResults.ALBUM, SearchResults.ARTIST, SearchResults.AUDIOBOOKS, SearchResults.PLAYLIST, SearchResults.PEOPLE};
    private static final ExecutorService PROVIDERS = Executors.newFixedThreadPool(6);
    private static final RequestWindow KINO_LIMIT = new RequestWindow(5, 1000);
    private static final RequestWindow DEEZER_LIMIT = new RequestWindow(50, 5000);
    private static final RequestWindow BOOKS_LIMIT = new RequestWindow(1, 1000);

    private final SharedPreferences preferences;
    private final CinemaRequests cinemaRequests;
    private final DiscoveryCatalog discovery;
    final PublicBookShowcase publicBooks;
    final PersonalCatalog personal;
    private final List<Item> local;
    private final Map<String,Item> bundledIndex;
    private final List<Item> collection;
    private final List<Item> recents;
    private final Map<String, List<Item>> localChildren = new LinkedHashMap<>();
    private volatile Configuration configuration;
    private final Map<String,List<Item>> offlineCinema;
    private final long cinemaSeed = new java.util.Random().nextLong();
    private volatile CinemaFeed cinema;
    private final Set<String> pendingAvailability = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private final LruCache<String, CachedResponse> cache = new LruCache<String, CachedResponse>(2 * 1024 * 1024) {
        @Override protected int sizeOf(String key, CachedResponse value) {
            return 2 * (key.length() + value.body.length());
        }
    };

    public Catalog(Context context) {
        this(context, context.getSharedPreferences("catalog_providers", Context.MODE_PRIVATE));
    }

    Catalog(Context context, SharedPreferences providers) {
        this(context, providers, true);
    }

    Catalog(Context context, SharedPreferences providers, boolean allowPersonal) {
        preferences = providers;
        cinemaRequests = CinemaRequests.shared(context.getCacheDir().toPath(), context.getFilesDir().toPath());
        configuration = new Configuration(new Keys(preferences.getString("kinopoisk", ""),
                preferences.getString("kinopoiskUnofficial", ""), preferences.getString("googleBooks", "")), 0);
        personal = allowPersonal && context.getResources().getBoolean(R.bool.personal_profile) ? PersonalCatalog.load(context) : null;
        publicBooks = personal == null ? PublicBookShowcase.stock(context) : personal.publicBooks;
        if (personal != null) {
            discovery = null;
            bundledIndex = personal.index();
            local = personal.items();
            collection = personal.storefront.items(PersonalStorefront.Section.FAVORITES);
            recents = personal.storefront.recent;
            offlineCinema = Collections.emptyMap();
            cinema = CinemaFeed.personal(personal.rows(2, false));
            return;
        }
        try (InputStream stream = context.getAssets().open("catalog.json")) {
            JSONObject data = new JSONObject(readAll(stream));
            Map<String, Item> itemIndex = new LinkedHashMap<>();
            JSONArray rows = array(data, "items");
            for (int index = 0; index < rows.length(); index++) {
                Item item = Item.fromJson(rows.getJSONObject(index));
                itemIndex.put(item.key(), item);
            }
            try (InputStream films = context.getAssets().open("discovery.json");
                 InputStream media = context.getAssets().open("media/open/catalog.json")) {
                JSONObject published = new JSONObject(readAll(films));
                JSONArray movies = published.getJSONArray("movies");
                JSONArray open = new JSONArray(readAll(media));
                for (int i = 0; i < open.length(); i++) {
                    JSONObject work = open.getJSONObject(i);
                    JSONArray recordings = work.optJSONArray("chapters");
                    if (recordings == null) continue;
                    List<Item> chapters = new ArrayList<>();
                    for (int c = 0; c < recordings.length(); c++) {
                        JSONObject part = recordings.getJSONObject(c);
                        chapters.add(Item.fromJson(new JSONObject(work.toString()).put("type", "track")
                                .put("id", work.getString("id") + "-chapter-" + (c + 1))
                                .put("title", part.getString("title")).put("media", part.getString("media"))
                                .put("duration", part.getInt("duration"))));
                    }
                    localChildren.put(Item.fromJson(work).key(), Collections.unmodifiableList(chapters));
                }
                JSONArray poetry = published.getJSONArray("books");
                for (int i = 0; i < poetry.length(); i++) open.put(poetry.getJSONObject(i));
                discovery = new DiscoveryCatalog(context.getSharedPreferences("public_discovery_v1", Context.MODE_PRIVATE),
                        movies, open, itemIndex);
                JSONArray editions = published.getJSONArray("editions");
                for (int i = 0; i < editions.length(); i++) {
                    Item edition = Item.fromJson(editions.getJSONObject(i));
                    itemIndex.putIfAbsent(edition.key(), edition);
                }
                discovery.publicBooks = publicBooks;
                discovery.configureShelves(published.getJSONArray("shelves"), published.getJSONObject("bookArticles"), itemIndex);
            }
            bundledIndex = Collections.unmodifiableMap(itemIndex);
            local = Collections.unmodifiableList(new ArrayList<>(itemIndex.values()));
            collection = resolve(array(data, "collection"), itemIndex);
            recents = resolve(array(data, "recents"), itemIndex);
            Map<String, List<Item>> editions = new LinkedHashMap<>();
            for (Item item : local) {
                String book = "book:" + item.relatedId;
                if ("audiobook".equals(item.type) && item.id.startsWith("open-") && itemIndex.containsKey(book)) {
                    editions.computeIfAbsent(book, key -> new ArrayList<>()).add(item);
                }
            }
            editions.forEach((book, audiobooks) -> localChildren.put(book, Collections.unmodifiableList(audiobooks)));
            try (InputStream cinemaRows = context.getAssets().open("cinema-shelves.json")) {
                offlineCinema = CinemaFeed.offline(new JSONObject(readAll(cinemaRows)), local);
                if (personal == null) cinema = CinemaFeed.compose(offlineCinema, CinemaFeed.saved(preferences, System.currentTimeMillis()), cinemaSeed);
            }
            JSONObject children = object(data, "children");
            children.keys().forEachRemaining(key -> localChildren.put(key, resolve(array(children, key), itemIndex)));
        } catch (IOException | JSONException error) {
            throw new IllegalStateException("Invalid bundled catalog", error);
        }
    }

    public static final class Item {
        public final String id, type, title, subtitle, description, image, media, url;
        public final String altTitle, relatedId, source, text, artistId, artistImage, albumTitle;
        public final boolean watchableOnKino;
        public final String cinemaLogo, cinemaBackdrop;
        public final String waveBucket, waveCutout, waveRim, reply, replyExpanded, replyLink;
        private static final String[] DETAIL_FIELDS = {"waveBucket","waveCutout","waveRim","reply","replyExpanded","replyLink","replyMeta","filmDetails","kinopoiskUrl"};
        private final JSONObject wave;
        /** Runtime and starting position in seconds. Zero means unknown or unset. */
        public final int duration, position;
        public final double authority;

        boolean isOtt() {
            return "ott-title".equals(type) || "ott-channel".equals(type) || "ott-showcase".equals(type) || "ott-collection".equals(type);
        }

        boolean isCinema() {
            return isOtt() || "movie".equals(type) || "series".equals(type) || "episode".equals(type) || "video".equals(type);
        }

        public Item(String id, String type, String title, String subtitle, String description,
                String image, String media, String url) {
            this(id, type, title, subtitle, description, image, media, url, "", "", "", "", 0, 0, 0);
        }

        private Item(String id, String type, String title, String subtitle, String description,
                String image, String media, String url, String altTitle, String relatedId, String source,
                String text, int duration, int position, double authority) {
            this(id, type, title, subtitle, description, image, media, url, altTitle, relatedId, source,
                    text, duration, position, authority, "", "");
        }

        private Item(String id, String type, String title, String subtitle, String description,
                String image, String media, String url, String altTitle, String relatedId, String source,
                String text, int duration, int position, double authority, String artistId, String artistImage) {
            this(id, type, title, subtitle, description, image, media, url, altTitle, relatedId, source,
                    text, duration, position, authority, artistId, artistImage, "", false);
        }

        private Item(String id, String type, String title, String subtitle, String description,
                String image, String media, String url, String altTitle, String relatedId, String source,
                String text, int duration, int position, double authority, String artistId, String artistImage,
                String albumTitle, boolean watchableOnKino) {
            this(id, type, title, subtitle, description, image, media, url, altTitle, relatedId, source, text,
                    duration, position, authority, artistId, artistImage, albumTitle, watchableOnKino, "", "");
        }

        private Item(String id, String type, String title, String subtitle, String description,
                String image, String media, String url, String altTitle, String relatedId, String source,
                String text, int duration, int position, double authority, String artistId, String artistImage,
                String albumTitle, boolean watchableOnKino, String cinemaLogo, String cinemaBackdrop) {
            this(id, type, title, subtitle, description, image, media, url, altTitle, relatedId, source, text,
                    duration, position, authority, artistId, artistImage, albumTitle, watchableOnKino, cinemaLogo, cinemaBackdrop, null);
        }

        private Item(String id, String type, String title, String subtitle, String description,
                String image, String media, String url, String altTitle, String relatedId, String source,
                String text, int duration, int position, double authority, String artistId, String artistImage,
                String albumTitle, boolean watchableOnKino, String cinemaLogo, String cinemaBackdrop,
                JSONObject details) {
            JSONObject values = null;
            try {
                if (details != null) for (String key : DETAIL_FIELDS) {
                    if (!details.has(key) || details.isNull(key)) continue;
                    if (values == null) values = new JSONObject();
                    values.put(key,details.get(key));
                }
            } catch (JSONException impossible) { throw new IllegalArgumentException(impossible); }
            this.wave = values;
            this.waveCutout = waveArtwork(waveValue("waveCutout"));
            this.waveBucket = validTint(waveValue("waveBucket"));
            this.waveRim = validTint(waveValue("waveRim"));
            this.reply = waveValue("reply").trim();
            this.replyExpanded = waveValue("replyExpanded").trim();
            this.replyLink = waveValue("replyLink").trim();
            this.cinemaLogo = waveArtwork(cinemaLogo);
            this.cinemaBackdrop = waveArtwork(cinemaBackdrop);
            this.albumTitle = clean(albumTitle);
            this.watchableOnKino = watchableOnKino;
            this.id = clean(id);
            this.type = clean(type);
            this.title = clean(title);
            this.subtitle = clean(subtitle);
            this.description = clean(description);
            this.image = clean(image);
            this.media = clean(media);
            this.url = clean(url);
            this.altTitle = clean(altTitle);
            this.relatedId = clean(relatedId);
            this.artistId = clean(artistId);
            this.artistImage = waveArtwork(artistImage);
            this.source = clean(source);
            this.text = clean(text);
            this.duration = Math.max(0, duration);
            this.position = Math.max(0, position);
            this.authority = Double.isFinite(authority) ? Math.max(0, Math.min(1, authority)) : 0;
        }

        String linkedFilmUrl() {
            return waveValue("kinopoiskUrl");
        }

        String filmFact(String key) {
            JSONObject facts = wave == null ? null : wave.optJSONObject("filmDetails");
            return facts == null ? "" : facts.optString(key);
        }

        private String waveValue(String key) {
            return wave == null ? "" : wave.optString(key);
        }

        private static String validTint(String value) {
            return value.length() == 7 && value.matches("#[0-9a-fA-F]{6}") ? value : "";
        }

        private static String waveArtwork(String value) {
            String url = clean(value);
            if (!PersonalCatalog.path(url).isEmpty()) return url;
            return https(url);
        }

        public String key() {
            return type + ":" + id;
        }

        Item withProgress(int seconds, int totalSeconds) {
            return new Item(id, type, title, subtitle, description, image, media, url, altTitle,
                    relatedId, source, text, totalSeconds, seconds, authority, artistId, artistImage, albumTitle,
                    watchableOnKino, cinemaLogo, cinemaBackdrop, wave);
        }

        public Item withMedia(String uri) {
            return new Item(id, type, title, subtitle, description, image, uri, url, altTitle,
                    relatedId, source, text, duration, position, authority, artistId, artistImage, albumTitle, watchableOnKino, cinemaLogo, cinemaBackdrop, wave);
        }

        Item withAlbum(String releaseId, String releaseTitle) {
            return new Item(id, type, title, subtitle, description, image, media, url, altTitle,
                    releaseId, source, text, duration, position, authority, artistId, artistImage, releaseTitle, watchableOnKino, cinemaLogo, cinemaBackdrop, wave);
        }

        public JSONObject toJson() {
            try {
                JSONObject row = new JSONObject().put("id", id).put("type", type).put("title", title)
                        .put("subtitle", subtitle).put("description", description).put("image", image)
                        .put("media", media).put("url", url).put("altTitle", altTitle).put("relatedId", relatedId)
                        .put("source", source).put("text", text).put("duration", duration)
                        .put("position", position).put("authority", authority)
                        .put("artistId", artistId).put("artistImage", artistImage)
                        .put("albumTitle", albumTitle).put("watchableOnKino", watchableOnKino)
                        .put("cinemaLogo", cinemaLogo).put("cinemaBackdrop", cinemaBackdrop);
                if (wave != null) for (String key : DETAIL_FIELDS) {
                    if (wave.has(key)) row.put(key,wave.get(key));
                }
                return row;
            } catch (JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
        }

        public static Item fromJson(JSONObject data) throws JSONException {
            String text = data.optString("text");
            String textAsset = data.optString("textAsset");
            if (text.isEmpty() && !PersonalCatalog.path(textAsset).isEmpty()) text = textAsset;
            return new Item(data.getString("id"), data.getString("type"), data.getString("title"),
                    data.optString("subtitle"), data.optString("description"), data.optString("image"),
                    data.optString("media"), data.optString("url"), data.optString("altTitle"),
                    data.optString("relatedId"), data.optString("source"), text,
                    data.optInt("duration"), data.optInt("position"), data.optDouble("authority", 0),
                    data.optString("artistId"), data.optString("artistImage"), data.optString("albumTitle"),
                    data.optBoolean("watchableOnKino", false), data.optString("cinemaLogo"), data.optString("cinemaBackdrop"),
                    data);
        }
    }

    public static final class Shelf {
        public final String title, source, url;
        final String viewerId;
        public final boolean ranked;
        public final List<Item> items;

        Shelf(String title, String source, String url, boolean ranked, List<Item> items) {
            this("", title, source, url, ranked, items);
        }

        Shelf(String viewerId, String title, String source, String url, boolean ranked, List<Item> items) {
            this.viewerId = viewerId;
            this.title = title;
            this.source = source;
            this.url = url;
            this.ranked = ranked;
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
        }
    }

    public Shelf discoveryShelf(int tab) {
        if (personal != null) {
            List<Shelf> rows = personal.rows(tab, false);
            return rows.isEmpty() ? new Shelf("", "", "", false, Collections.emptyList()) : rows.get(0);
        }
        return discovery.shelf(tab);
    }

    List<Shelf> audiobookRows() { return personal == null ? discovery.rows(3, true) : personal.rows(3, true); }

    public List<Shelf> discoveryRows(int tab) {
        if (personal != null) return personal.rows(tab, false);
        List<Shelf> rows = discovery.rows(tab);
        if (tab != 2) return rows;
        List<Shelf> enriched = new ArrayList<>();
        for (Shelf shelf : rows) {
            List<Item> items = new ArrayList<>();
            for (Item item : shelf.items) {
                Item known = bundledIndex.get(item.key());
                items.add(known != null && item.description.isEmpty() && !known.description.isEmpty() ? merge(known, item) : item);
            }
            enriched.add(new Shelf(shelf.title, shelf.source, shelf.url, shelf.ranked, items));
        }
        return enriched;
    }

    /** Returns a changed shelf only. An unavailable provider never erases a previous snapshot. */
    public List<Item> refreshDiscovery(int tab) {
        if (tab == 0) return runProviders(Arrays.asList(() -> refreshDiscovery(1), () -> refreshDiscovery(2),
                () -> refreshDiscovery(3)), 18);
        if (personal != null || !discovery.needsRefresh(tab)) return Collections.emptyList();
        try {
            if (tab == 2 || tab == 3) {
                try {
                    List<Shelf> official = PublicStorefront.fetch(tab);
                    if (!official.isEmpty()) return discovery.saveRows(tab, official);
                } catch (IOException unavailable) {
                    // Public homepages can be offline, blocked, or client-rendered. Try the existing providers.
                }
            }
            Shelf changed;
            if (tab == 2) {
                Configuration config = configuration;
                changed = null;
                if (!config.kino.values.isEmpty()) {
                    try {
                        JSONObject result = kino(config, "/v1.4/movie", "lists", "top250", "sortField", "top250",
                                "sortType", "1", "ageRating", "0-12", "page", "1", "limit", "40");
                        changed = discovery.cinema(array(result, "docs"));
                    } catch (IOException | JSONException unavailable) { /* Try the independent catalog. */ }
                }
                if (changed == null && !config.fallback.values.isEmpty()) {
                    try {
                        JSONArray popular = array(fallback(config, "/api/v2.2/films/collections", "type", "TOP_250_MOVIES",
                                "page", "1"), "items");
                        changed = discovery.cinema(popular);
                    } catch (IOException | JSONException unavailable) { /* The public storefront can still respond. */ }
                }
                if (changed == null) changed = discovery.storeMovies(this::publicChart);
            } else if (tab == 1) {
                changed = discovery.storeTracks(this::publicChart);
                if (changed == null) changed = discovery.music(array(deezer("/chart/0/tracks?limit=50", true), "data"));
            } else if (tab == 3) {
                changed = discovery.storeBooks(this::publicChart);
                if (changed == null) changed = discovery.books(this::publicChart);
            } else return Collections.emptyList();
            if (changed != null) return discovery.save(tab, changed);
        } catch (IOException | JSONException | RuntimeException unavailable) {
            // A timeout, expired provider key or malformed public chart leaves the dated cache intact.
        }
        return Collections.emptyList();
    }

    private JSONObject publicChart(String endpoint) throws IOException, JSONException {
        return request(endpoint, "", "", "public-chart", true);
    }

    public static final class Keys {
        public final String kinopoisk, kinopoiskUnofficial, googleBooks;

        public Keys(String kinopoisk, String kinopoiskUnofficial, String googleBooks) {
            this.kinopoisk = clean(kinopoisk);
            this.kinopoiskUnofficial = clean(kinopoiskUnofficial);
            this.googleBooks = clean(googleBooks);
        }
    }

    public Keys getKeys() {
        return configuration.keys;
    }

    public synchronized void setKeys(Keys keys) {
        preferences.edit().putString("kinopoisk", keys.kinopoisk)
                .putString("kinopoiskUnofficial", keys.kinopoiskUnofficial)
                .putString("googleBooks", keys.googleBooks).apply();
        configuration = new Configuration(keys, configuration.generation + 1);
        cache.evictAll();
        if (personal == null) cinema = CinemaFeed.compose(offlineCinema, CinemaFeed.saved(preferences, System.currentTimeMillis()), cinemaSeed);
    }

    CinemaFeed cinemaFeed() { return cinema; }

    public List<Item> local() {
        return local;
    }

    public List<Item> initialCollection() {
        return collection;
    }

    public List<Item> initialRecents() {
        return recents;
    }

    public List<Item> searchLocal(String query) {
        String needle = SearchResults.normalizeTitle(query);
        List<Item> matches = new ArrayList<>();
        if (needle.isEmpty()) return matches;
        for (Item item : local) {
            if (!item.id.startsWith("demo-") && !item.type.equals("episode")
                    && SearchResults.tier(item, needle) < 6) matches.add(item);
        }
        matches.sort(Comparator.comparingInt(item -> SearchResults.tier(item, needle)));
        return matches;
    }

    /** Each endpoint has its own cursor. Null pages retain the cursor for a deliberate retry. */
    SearchResults.Page[] searchPages(String term, int[] cursors) {
        SearchResults.Page[] pages = new SearchResults.Page[SearchResults.SOURCES];
        List<Callable<SearchResults.Page>> requests = new ArrayList<>();
        List<Integer> indexes = new ArrayList<>();
        Configuration config = configuration;
        for (int id : SEARCH_ORDER) {
            int page = cursors[id];
            if (page < 0) continue;
            indexes.add(id);
            requests.add(() -> searchPage(term, id, page, config));
        }
        try {
            List<Future<SearchResults.Page>> replies = SEARCH_PROVIDERS.invokeAll(requests, config.kino.values.isEmpty() && config.fallback.values.isEmpty() ? 9 : 14, TimeUnit.SECONDS);
            for (int i = 0; i < replies.size(); i++) {
                Future<SearchResults.Page> reply = replies.get(i);
                if (!reply.isCancelled()) {
                    try { pages[indexes.get(i)] = reply.get(); }
                    catch (ExecutionException unavailable) { /* independent sources can still succeed */ }
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return pages;
    }

    private SearchResults.Page searchPage(String term, int source, int page, Configuration config)
            throws IOException, JSONException {
        if (source == SearchResults.PEOPLE) return new SearchResults.Page(searchPeople(term), false);
        if (source == SearchResults.CINEMA) return searchCinema(term, config, page);
        if (source == SearchResults.AUDIOBOOKS) return searchStore(term, page, true);
        List<Item> hits;
        if (source == SearchResults.BOOKS) {
            JSONObject result = books(config, "/volumes", "q", term, "langRestrict", "ru", "printType",
                    "books", "orderBy", "relevance", "maxResults", "" + LIMIT, "startIndex", "" + (page * LIMIT));
            JSONArray items = array(result, "items");
            hits = map(items, row -> book(row, true));
            return new SearchResults.Page(hits, items.length() == LIMIT && (page + 1) * LIMIT < result.optInt("totalItems", Integer.MAX_VALUE));
        }
        String type = Arrays.asList("track", "album", "artist", "playlist").get(source);
        JSONObject result = deezer("/search/" + type + query("q", term, "index", "" + (page * LIMIT),
                "limit", "" + LIMIT), false);
        hits = map(array(result, "data"), row -> music(row, type, null));
        return new SearchResults.Page(hits, !result.optString("next").isEmpty());
    }

    /** Manual feed refresh. Startup always displays local items immediately. */
    public List<Item> liveFeed(int tab) {
        Configuration config = configuration;
        List<Callable<List<Item>>> sources = new ArrayList<>();
        if (tab == 0 || tab == 1) {
            sources.add(() -> musicList(tab == 1 ? "/editorial/0/releases" : "/chart/0/albums", "album", null, "limit", "10"));
            if (tab == 1) {
                sources.add(() -> musicList("/chart/0/tracks", "track", null, "limit", "15"));
                sources.add(() -> musicList("/chart/0/artists", "artist", null, "limit", "10"));
                sources.add(() -> musicList("/chart/0/playlists", "playlist", null, "limit", "8"));
            }
        }
        if (tab == 2 && (!config.kino.values.isEmpty() || !config.fallback.values.isEmpty())) {
            return loadCinema(config);
        }
        if (tab == 0 && !config.kino.values.isEmpty()) {
            sources.add(() -> movieList(config, "cannes-golden-palm"));
        }
        if (tab == 0 || tab == 3) sources.add(() -> searchBooks("Юваль Ной Харари", config, LIMIT));
        if (tab == 3) sources.add(() -> searchBooks("Дэвид Гребер", config, LIMIT));
        return runProviders(sources, 12);
    }

    JSONObject movieFactsRow(Item item) {
        String id = numericSuffix(item.id, "kp-");
        if (id.isEmpty()) return null;
        Configuration active = configuration;
        if (!active.kino.values.isEmpty()) {
            try {
                return kino(active, "/v1.4/movie/" + id);
            } catch (IOException | JSONException ignored) {
                // The second configured catalogue may have the same title.
            }
        }
        if (!active.fallback.values.isEmpty()) {
            try {
                return fallback(active, "/api/v2.2/films/" + id);
            } catch (IOException | JSONException ignored) {
                // The local dossier is available offline.
            }
        }
        return null;
    }

    public Item details(Item item) {
        if (personal != null) return item;
        Configuration config = configuration;
        String kinoId = numericSuffix(item.id, "kp-");
        String deezerId = numericSuffix(item.id, "dz-", "playlist-", "track-");
        try {
            Item detailed = null;
            switch (item.type) {
                case "movie":
                case "series":
                    if (!kinoId.isEmpty() && !config.kino.values.isEmpty()) {
                        detailed = movie(kino(config, "/v1.4/movie/" + kinoId));
                    } else if (!kinoId.isEmpty() && !config.fallback.values.isEmpty()) {
                        detailed = movie(fallback(config, "/api/v2.2/films/" + kinoId));
                    }
                    break;
                case "book":
                    String volume = volumeId(item);
                    if (!volume.isEmpty()) detailed = book(books(config, "/volumes/" + volume), false);
                    break;
                case "track":
                case "album":
                case "artist":
                case "playlist":
                case "audiobook":
                    if (!deezerId.isEmpty()) {
                        String resource = item.type.equals("audiobook") ? "album" : item.type;
                        detailed = music(deezer("/" + resource + "/" + deezerId, false), item.type, null);
                    }
                    break;
                case "person":
                    String personId = numericSuffix(item.id, "person-");
                    if (!personId.isEmpty() && !config.kino.values.isEmpty()) {
                        detailed = kinoPerson(kino(config, "/v1.4/person/" + personId));
                    }
                    break;
                default:
                    break;
            }
            if (detailed != null) return merge(item, detailed);
        } catch (IOException | JSONException ignored) {
            // A known item remains usable when enrichment is unavailable.
        }
        return item;
    }

    Item albumForTrack(Item track) {
        Item seed = track;
        if (seed.relatedId.isEmpty() || seed.albumTitle.isEmpty()) {
            for (Item row : local) {
                if (row.key().equals(track.key()) && !row.relatedId.isEmpty()) { seed = row; break; }
            }
        }
        if (seed.relatedId.isEmpty()) return null;
        boolean deezer = seed.relatedId.matches("[0-9]+");
        String id = deezer ? "dz-" + seed.relatedId : seed.relatedId;
        for (Item row : local) if ("album".equals(row.type) && id.equals(row.id)) return row;
        String url = seed.url;
        if (deezer) url = "https://www.deezer.com/album/" + seed.relatedId;
        else if (id.startsWith("itunes-album-")) url = "https://music.apple.com/ru/album/" + id.substring("itunes-album-".length());
        return new Item(id, "album", first(seed.albumTitle, "Альбом"), seed.subtitle, "", seed.image, "", url);
    }

    List<Item> bundledChildren(Item item) {
        if (personal != null && !item.id.startsWith("own-")) return personal.children(item);
        List<Item> seeded = localChildren.getOrDefault(item.key(), Collections.emptyList());
        if ("album".equals(item.type)) {
            Map<String, Item> tracks = new LinkedHashMap<>();
            for (Item row : seeded) tracks.put(row.key(), row);
            String id = item.id.startsWith("dz-") ? item.id.substring(3) : item.id;
            for (Item row : local) {
                if ("track".equals(row.type) && id.equals(row.relatedId)) tracks.putIfAbsent(row.key(), row);
            }
            return new ArrayList<>(tracks.values());
        }
        if (!item.id.startsWith("own-")) return seeded;
        List<Item> result = new ArrayList<>(seeded);
        try {
            JSONArray added = new JSONArray(preferences.getString("playlist." + item.id, "[]"));
            for (int i = 0; i < added.length(); i++) result.add(Item.fromJson(added.getJSONObject(i)));
        } catch (JSONException ignored) { /* Keep the seeded tracks if a stored entry is unavailable. */ }
        return result;
    }

    boolean addPlaylistTrack(Item playlist, Item track) {
        if (!playlist.id.startsWith("own-") || !"track".equals(track.type)) return false;
        synchronized (preferences) {
            for (Item existing : bundledChildren(playlist)) if (existing.key().equals(track.key())) return false;
            try {
                String key = "playlist." + playlist.id;
                JSONArray added = new JSONArray(preferences.getString(key, "[]"));
                added.put(track.toJson());
                preferences.edit().putString(key, added.toString()).apply();
                return true;
            } catch (JSONException ignored) { return false; }
        }
    }

    private static String musicChildrenPath(Item item) {
        String id = numericSuffix(item.id, "dz-", "playlist-");
        if (id.isEmpty()) return "";
        switch (item.type) {
            case "album": case "audiobook": return "/album/" + id + "/tracks" + query("limit", "100");
            case "playlist": return "/playlist/" + id + "/tracks" + query("limit", "100");
            case "artist": return "/artist/" + id + "/top" + query("limit", "15");
            default: return "";
        }
    }

    static boolean requestsTracks(Item item) { return !musicChildrenPath(item).isEmpty(); }

    private static String musicRelatedPath(Item item) {
        String artist = "album".equals(item.type) ? item.relatedId
                : "artist".equals(item.type) ? numericSuffix(item.id, "dz-") : "";
        if (!artist.matches("[0-9]+")) return "";
        return "/artist/" + artist + "/albums" + query("limit", "album".equals(item.type) ? "12" : "15");
    }

    List<Item> searchArtistAlbums(Item artist, List<Item> hits, boolean online) {
        Map<String, Item> albums = new LinkedHashMap<>();
        List<Item> candidates = new ArrayList<>(hits);
        candidates.addAll(local);
        if (online) {
            try {
                String path = musicRelatedPath(artist);
                if (!path.isEmpty()) candidates.addAll(detailMusicList(deezer(path, false), artist, "album"));
            } catch (IOException | JSONException unavailable) {
                // The exact artist's cached releases remain eligible.
            }
        }
        String name = normalize(artist.title);
        for (Item item : candidates) {
            if ("album".equals(item.type) && normalize(item.subtitle).equals(name)) {
                albums.putIfAbsent(normalize(item.title), item);
                if (albums.size() == 12) break;
            }
        }
        return new ArrayList<>(albums.values());
    }

    static boolean requestsMusicShelves(Item item) { return !musicRelatedPath(item).isEmpty(); }

    // Read the same bounded, expiring response cache as the network path; null means no response yet.
    List<Item> cachedDetailList(Item item, boolean tracks) {
        String path = tracks ? musicChildrenPath(item) : musicRelatedPath(item);
        if (path.isEmpty()) return null;
        CachedResponse hit = cache.get("deezer\n" + DEEZER + path);
        if (hit == null || System.nanoTime() / 1_000_000L - hit.at >= CACHE_LIFE_MS) return null;
        try {
            return detailMusicList(new JSONObject(hit.body), item, tracks ? "track" : "album");
        } catch (JSONException malformed) { return null; }
    }

    private static List<Item> detailMusicList(JSONObject data, Item parent, String type) {
        return map(array(data, "data"), row -> music(row, type, parent));
    }

    List<Item> loadChildren(Item item, List<Item> offline) throws IOException, JSONException {
        String path = musicChildrenPath(item);
        List<Item> online = Collections.emptyList();
        if (!path.isEmpty()) online = detailMusicList(deezer(path, false), item, "track");
        else if ("series".equals(item.type)) {
            String id = numericSuffix(item.id, "kp-");
            if (!id.isEmpty()) online = episodes(item, id, configuration);
        }
        return online.isEmpty() ? offline : online;
    }

    public List<Item> children(Item item) {
        List<Item> offline = bundledChildren(item);
        if (personal != null) return offline;
        try { return loadChildren(item, offline); }
        catch (IOException | JSONException unavailable) { return offline; }
    }

    List<Item> relatedMusicians(Item seed) {
        String id = numericSuffix(seed.id, "dz-");
        if (!seed.type.equals("artist") || id.isEmpty()) return Collections.emptyList();
        List<Item> artists = Collections.emptyList();
        try {
            artists = musicList("/artist/" + id + "/related", "artist", null, "limit", "6");
        } catch (IOException | JSONException unavailable) {
            // Albums and tracks can still be available when the related-artists endpoint is empty.
        }
        return mixMusicians(artists, related(seed), children(seed));
    }

    static List<Item> mixMusicians(List<Item> artists, List<Item> albums, List<Item> tracks) {
        List<Item> result = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<List<Item>> feeds = java.util.Arrays.asList(artists, albums, tracks);
        String[] types = {"artist", "album", "track"};
        int largest = Math.max(artists.size(), Math.max(albums.size(), tracks.size()));
        for (int i = 0; i < largest && result.size() < 9; i++) {
            for (int j = 0; j < feeds.size() && result.size() < 9; j++) {
                if (i >= feeds.get(j).size()) continue;
                Item item = feeds.get(j).get(i);
                if (types[j].equals(item.type) && seen.add(item.key())) result.add(item);
            }
        }
        return result;
    }

    List<Item> loadRelated(Item item) throws IOException, JSONException {
        Configuration config = configuration;
        String musicPath = musicRelatedPath(item);
        if (!musicPath.isEmpty()) return detailMusicList(deezer(musicPath, false), item, "album");
        String kinoId = numericSuffix(item.id, "kp-");
        switch (item.type) {
            case "movie":
            case "series":
                if (!kinoId.isEmpty() && !config.kino.values.isEmpty()) {
                    JSONObject detailed = kino(config, "/v1.4/movie/" + kinoId);
                    List<Item> items = map(array(detailed, "similarMovies"), Catalog::movie);
                    List<Item> cast = map(array(detailed, "persons"), Catalog::kinoPerson);
                    items.addAll(cast.subList(0, Math.min(8, cast.size())));
                    return items;
                }
                break;
            case "book":
                if (!item.subtitle.isEmpty()) return searchBooks("inauthor:" + item.subtitle, config, LIMIT);
                break;
            case "person":
                String personId = numericSuffix(item.id, "person-");
                if (!personId.isEmpty() && !config.kino.values.isEmpty()) {
                    return map(array(kino(config, "/v1.4/person/" + personId), "movies"), Catalog::movie);
                }
                if ("Писатель".equals(item.subtitle)) {
                    return searchBooks("inauthor:" + item.title, config, LIMIT);
                }
                break;
            default:
                break;
        }
        return Collections.emptyList();
    }

    public List<Item> related(Item item) {
        if (personal != null) return Collections.emptyList();
        try { return loadRelated(item); }
        catch (IOException | JSONException unavailable) { return Collections.emptyList(); }
    }

    public String preview(Item item) {
        if (personal != null) return item.media;
        if (item.media.startsWith("asset:") || item.media.startsWith("file:") || item.media.startsWith("content:")) {
            return item.media;
        }
        if (item.id.startsWith("recording-")) {
            try {
                for (Item track : musicList("/search/track", "track", null, "q",
                        "artist:\"" + item.subtitle + "\" track:\"" + item.title + "\"", "limit", "10")) {
                    if (normalize(track.title).equals(normalize(item.title)) && normalize(track.subtitle).equals(normalize(item.subtitle))
                            && !track.media.isEmpty()) return track.media;
                }
            } catch (IOException | JSONException unavailable) { /* the source has no accessible sample */ }
            return "";
        }
        String id = numericSuffix(item.id, "track-", "my-vibe-t");
        if (id.isEmpty()) return https(item.media);
        try {
            // Signed Deezer preview URLs expire. Fetch the track without the metadata cache.
            String signedUrl = https(deezer("/track/" + id, true).optString("preview"));
            if (!signedUrl.isEmpty()) return signedUrl;
        } catch (IOException | JSONException ignored) {
            // Some regions return no preview. Preserve a fresh URL returned by search.
        }
        return https(item.media);
    }

    public String read(Item item) {
        if (!item.text.isEmpty()) return bindShortWords(item.text);
        Item detailed = item.description.isEmpty() ? details(item) : item;
        return bindShortWords(detailed.description);
    }

    private SearchResults.Page searchCinema(String term, Configuration config, int page) throws IOException, JSONException {
        if (!config.kino.values.isEmpty()) {
            try {
                JSONObject result = kino(config, "/v1.4/movie/search", "query", term, "page", "" + (page + 1), "limit", "" + LIMIT);
                List<Item> titles = map(array(result, "docs"), Catalog::movie);
                if (!titles.isEmpty() || page > 0)
                    return new SearchResults.Page(titles, page + 1 < result.optInt("pages", 1));
            } catch (IOException | JSONException unavailable) {
                // Try the second iOS provider on transport, key or quota failure.
            }
        }
        if (!config.fallback.values.isEmpty()) {
            try {
                JSONObject result = fallback(config, "/api/v2.1/films/search-by-keyword", "keyword", term, "page", "" + (page + 1));
                List<Item> titles = map(array(result, "films"), Catalog::movie);
                if (!titles.isEmpty() || page > 0)
                    return new SearchResults.Page(titles, page + 1 < result.optInt("pagesCount", 1));
            } catch (IOException | JSONException unavailable) {
                // Store and public film records do not require an app-owned secret.
            }
        }
        try {
            SearchResults.Page store = searchStore(term, page, false);
            if (!store.items.isEmpty() || page > 0) return store;
        } catch (IOException | JSONException unavailable) {
            if (page > 0) throw unavailable;
        }
        JSONObject result = request(WIKI + "/w/rest.php/v1/search/page" + query("q", term, "limit", "24"),
                "", "", "wiki-films", false);
        return new SearchResults.Page(publicFilmSearch(result, term), false);
    }

    static List<Item> publicFilmSearch(JSONObject response, String term) {
        List<Item> titles = new ArrayList<>();
        JSONArray rows = array(response, "pages");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String title = value(row, "title"), description = value(row, "description"), key = value(row, "key");
            String evidence = normalize(title + " " + description);
            boolean series = evidence.matches(".*(?:сериал|телесериал).*");
            if (!series && !evidence.matches(".*(?:^| )фильм(?: |ы |$).*")) continue;
            if (row.optLong("id") < 1 || key.isEmpty() || title.isEmpty()) continue;
            String named = title.replaceFirst("\\s+\\([^)]*\\)$", "");
            java.util.regex.Matcher year = Pattern.compile("\\b(?:18|19|20)[0-9]{2}\\b").matcher(title + " " + description);
            JSONObject thumbnail = object(row, "thumbnail");
            String poster = thumbnail.optInt("height") > thumbnail.optInt("width") ? value(thumbnail, "url") : "";
            if (poster.startsWith("//")) poster = "https:" + poster;
            Item item = new Item("wiki-film-" + row.optLong("id"), series ? "series" : "movie", named,
                    year.find() ? year.group() : "", description, https(poster), "",
                    WIKI + "/wiki/" + encode(key));
            if (SearchResults.tier(item, SearchResults.normalizeTitle(term)) < 6) titles.add(item);
        }
        return titles;
    }

    private SearchResults.Page searchStore(String term, int page, boolean audiobooks) throws IOException, JSONException {
        // The public Search API has no page token. Each query shares its bounded cached response across pages.
        String type = audiobooks ? "audiobook" : "movie";
        JSONObject result = request("https://itunes.apple.com/search" + query("term", term, "country", "ru",
                "media", type, "entity", type, "limit", "100"), "", "", "itunes-search", false);
        JSONArray rows = array(result, "results");
        List<Item> items = new ArrayList<>();
        int end = Math.min(rows.length(), (page + 1) * LIMIT);
        for (int i = page * LIMIT; i < end; i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            long id = row.optLong(audiobooks ? "collectionId" : "trackId");
            String title = value(row, audiobooks ? "collectionName" : "trackName");
            if (id <= 0 || title.isEmpty()) continue;
            String date = value(row, "releaseDate");
            String subtitle = audiobooks ? value(row, "artistName") : date.length() >= 4 ? date.substring(0, 4) : "";
            items.add(new Item((audiobooks ? "itunes-audio-" : "itunes-film-") + id, type, title, subtitle,
                    value(row, audiobooks ? "description" : "longDescription"),
                    https(value(row, "artworkUrl100")).replace("100x100bb", "600x600bb"),
                    https(value(row, "previewUrl")), https(value(row, audiobooks ? "collectionViewUrl" : "trackViewUrl"))));
        }
        return new SearchResults.Page(items, end < rows.length());
    }

    private List<Item> loadCinema(Configuration config) {
        Map<String,List<Item>> groups = new java.util.concurrent.ConcurrentHashMap<>();
        List<Callable<List<Item>>> requests = new ArrayList<>();
        if (!config.kino.values.isEmpty()) {
            for (String[] section : CinemaFeed.SECTIONS) {
                String slug = section[0];
                requests.add(() -> {
                    List<Item> items = movieList(config, slug);
                    groups.put(slug, items);
                    return items;
                });
            }
        }
        requests.add(() -> {
            List<Item> items;
            try {
                if (config.kino.values.isEmpty()) throw new IOException("No primary provider");
                items = movieList(config, "top250");
            } catch (IOException | JSONException unavailable) {
                if (config.fallback.values.isEmpty()) throw unavailable;
                items = map(array(fallback(config, "/api/v2.2/films/collections",
                        "type", "TOP_250_MOVIES", "page", "1"), "items"), Catalog::movie);
            }
            groups.put("top", items);
            return items;
        });
        List<Item> fetched = runProviders(requests, 14);
        if (!fetched.isEmpty()) {
            synchronized (this) {
                if (configuration == config) {
                    long now = System.currentTimeMillis();
                    CinemaFeed.save(preferences, new LinkedHashMap<>(groups), now);
                    cinema = CinemaFeed.compose(offlineCinema, CinemaFeed.saved(preferences, now), cinemaSeed);
                }
            }
        }
        return fetched;
    }

    private List<Item> movieList(Configuration config, String list) throws IOException, JSONException {
        List<String> query = new ArrayList<>(Arrays.asList("lists", list, "page", "1", "limit", "30",
                "sortField", "top250".equals(list) ? "top250" : "votes.kp", "sortType", "top250".equals(list) ? "1" : "-1"));
        for (String field : new String[]{"id", "name", "alternativeName", "type", "year", "poster", "logo", "backdrop", "shortDescription", "top250"}) {
            query.add("selectFields");
            query.add(field);
        }
        JSONObject response = kino(config, "/v1.4/movie", query.toArray(new String[0]));
        return map(array(response, "docs"), Catalog::movie);
    }

    private List<Item> episodes(Item parent, String id, Configuration config) throws IOException, JSONException {
        if (!config.kino.values.isEmpty()) {
            try {
                JSONArray seasons = array(kino(config, "/v1.4/season", "movieId", id,
                        "page", "1", "limit", "50"), "docs");
                List<Item> primary = releasedEpisodes(parent, seasons, LocalDate.now(ZoneOffset.UTC).toString());
                if (!primary.isEmpty()) return primary;
            } catch (IOException | JSONException unavailable) {
                if (config.fallback.values.isEmpty()) throw unavailable;
            }
        }
        if (config.fallback.values.isEmpty()) return Collections.emptyList();
        JSONArray seasons = array(fallback(config, "/api/v2.2/films/" + id + "/seasons"), "items");
        return releasedEpisodes(parent, seasons, LocalDate.now(ZoneOffset.UTC).toString());
    }

    static List<Item> releasedEpisodes(Item parent, JSONArray seasons, String today) {
        List<NumberedEpisode> released = new ArrayList<>();
        for (int seasonIndex = 0; seasonIndex < seasons.length(); seasonIndex++) {
            JSONObject season = seasons.optJSONObject(seasonIndex);
            if (season == null || season.optInt("number") <= 0) continue;
            int seasonNumber = season.optInt("number");
            JSONArray rows = array(season, "episodes");
            for (int episodeIndex = 0; episodeIndex < rows.length(); episodeIndex++) {
                JSONObject episode = rows.optJSONObject(episodeIndex);
                if (episode == null) continue;
                int episodeNumber = episode.optInt("number", episode.optInt("episodeNumber"));
                String airDate = first(value(episode, "airDate"), value(episode, "releaseDate"));
                if (episodeNumber <= 0 || airDate.length() < 10 || airDate.substring(0, 10).compareTo(today) > 0) {
                    continue;
                }
                String title = first(value(episode, "name"), value(episode, "nameRu"),
                        value(episode, "enName"), value(episode, "nameEn"));
                if (title.isEmpty() || title.matches("(?i)^Episode\\s*#?\\s*\\d.*")) title = "Серия " + episodeNumber;
                Item item = new Item(parent.id + "-s" + seasonNumber + "e" + episodeNumber, "episode", title,
                        "Сезон " + seasonNumber + ", серия " + episodeNumber,
                        first(value(episode, "description"), value(episode, "synopsis")),
                        first(image(object(episode, "still")), parent.image), "", parent.url,
                        "", "", "", "", Math.max(0, episode.optInt("duration")) * 60, 0, 0);
                released.add(new NumberedEpisode(seasonNumber, episodeNumber, item));
            }
        }
        released.sort(Comparator.comparingInt((NumberedEpisode entry) -> entry.season)
                .thenComparingInt(entry -> entry.number));
        List<Item> items = new ArrayList<>();
        for (NumberedEpisode episode : released) items.add(episode.item);
        return items;
    }

    private List<Item> musicList(String path, String type, Item context, String... query) throws IOException, JSONException {
        JSONObject response = deezer(path + query(query), false);
        return map(array(response, "data"), row -> music(row, type, context));
    }

    private List<Item> searchBooks(String query, Configuration config, int limit) throws IOException, JSONException {
        JSONObject response = books(config, "/volumes", "q", query, "langRestrict", "ru", "printType",
                "books", "orderBy", "relevance", "maxResults", "" + limit);
        return map(array(response, "items"), row -> book(row, true));
    }

    JSONObject bookVolume(Item item) throws IOException, JSONException {
        String id = volumeId(item);
        return id.isEmpty() ? new JSONObject() : books(configuration, "/volumes/" + id);
    }

    List<Item> findBookEditions(String query) throws IOException, JSONException {
        return searchBooks(query, configuration, 20);
    }

    List<Item> audioBookSearch(String words, int limit) throws IOException, JSONException {
        if (words.isEmpty()) return Collections.emptyList();
        JSONArray rows = array(deezer("/search/album" + query("q", words, "limit",
                Integer.toString(limit)), false), "data");
        return map(rows, row -> row.optInt("genre_id", 0) == -1 && row.optInt("nb_tracks") >= 2
                ? music(row, "audiobook", null) : null);
    }

    JSONObject audioBookAlbum(Item item) throws IOException, JSONException {
        String id = numericSuffix(item.id, "dz-");
        return id.isEmpty() ? new JSONObject() : deezer("/album/" + id, false);
    }

    private List<Item> searchPeople(String query) throws IOException, JSONException {
        JSONArray pages = array(object(request(WIKI + "/w/api.php" + query("action", "query", "generator", "search",
                "gsrsearch", query, "gsrlimit", "5", "prop", "pageimages|description", "piprop", "thumbnail",
                "pithumbsize", "400", "format", "json", "formatversion", "2"), "", "", "wiki", false), "query"), "pages");
        List<JSONObject> candidates = new ArrayList<>();
        for (int index = 0; index < pages.length(); index++) {
            JSONObject row = pages.optJSONObject(index);
            if (row != null) candidates.add(row);
        }
        candidates.sort(Comparator.comparingInt(page -> page.optInt("index", Integer.MAX_VALUE)));
        String needle = normalize(query);
        for (JSONObject page : candidates) {
            String raw = value(page, "title");
            String[] names = raw.split("\\s+\\(", 2)[0].split(", ", 2);
            if (names.length != 2) continue;
            String name = names[1].replaceFirst("(?iu) (?:\\p{L}+(?:вич|вна))$", "") + " " + names[0];
            String description = value(page, "description");
            String role = personRole(description);
            if (role.isEmpty() || (page.optInt("index") != 1 && !normalize(name).contains(needle)
                    && !normalize(raw).contains(needle))) continue;
            return Collections.singletonList(new Item("wiki-" + page.optLong("pageid"), "person", name, role, description,
                    https(value(object(page, "thumbnail"), "source")), "",
                    WIKI + "/wiki/" + encode(raw.replace(" ", "_")), raw, "", "", "", 0, 0, 0.8));
        }
        return Collections.emptyList();
    }

    private List<Item> runProviders(List<Callable<List<Item>>> requests, int timeoutSeconds) {
        Map<String, Item> result = new LinkedHashMap<>();
        try {
            List<Future<List<Item>>> futures = PROVIDERS.invokeAll(requests, timeoutSeconds, TimeUnit.SECONDS);
            for (Future<List<Item>> future : futures) {
                if (future.isCancelled()) continue;
                try {
                    for (Item item : future.get()) result.putIfAbsent(item.key(), item);
                } catch (ExecutionException ignored) {
                    // Other services can still return hits when a provider is down or rate limited.
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return new ArrayList<>(result.values());
    }

    private JSONObject kino(Configuration config, String path, String... args) throws IOException, JSONException {
        return keyed(KINO + path + query(args), config.kino, KINO_LIMIT, config.generation);
    }

    boolean hasPublicVotesKey() {
        return !configuration.fallback.values.isEmpty();
    }

    JSONObject publicVotePage(String id, int page) throws IOException, JSONException {
        if (!id.matches("[1-9][0-9]{0,9}") || page < 1 || page > KinopoiskProfileVotes.PAGE_LIMIT) {
            throw new IOException("Некорректный запрос оценок");
        }
        List<String> keys = configuration.fallback.values;
        if (keys.isEmpty()) throw new IOException("Для оценок нужен свой ключ Kinopoisk Unofficial");
        String endpoint = KINO_FALLBACK + "/api/v1/kp_users/" + id + "/votes?page=" + page;
        try {
            // Profile responses stay out of the shared metadata cache. Never follow a redirect with the key.
            return request(endpoint, "", keys.get(0), "profile-votes", true, KINO_LIMIT);
        } catch (StatusFailure error) {
            throw new IOException(KinopoiskProfileVotes.statusMessage(error.status), error);
        }
    }

    private JSONObject fallback(Configuration config, String path, String... args) throws IOException, JSONException {
        return keyed(KINO_FALLBACK + path + query(args), config.fallback, KINO_LIMIT, config.generation);
    }

    private JSONObject keyed(String url, KeyRing ring, RequestWindow limit, long generation)
            throws IOException, JSONException {
        return new JSONObject(cinemaRequests.fetch(url, () -> {
            int start = ring.index();
            for (int index = start; index < ring.values.size(); index++) {
                try {
                    return request(url, "", ring.values.get(index), "kino:" + generation, false, limit).toString();
                } catch (StatusFailure error) {
                    if (error.status != 401 && error.status != 402 && error.status != 403) throw error;
                    ring.reject(index);
                } catch (JSONException malformed) { throw new IOException("Invalid cinema response", malformed); }
            }
            throw new IOException("No available Kinopoisk key");
        }));
    }

    private JSONObject deezer(String path, boolean fresh) throws IOException, JSONException {
        JSONObject response = request(DEEZER + path, "", "", "deezer", fresh, DEEZER_LIMIT);
        if (response.has("error")) throw new IOException("Deezer catalog returned an error");
        return response;
    }

    private JSONObject books(Configuration config, String path, String... args) throws IOException, JSONException {
        String endpoint = BOOKS + path + query(args);
        String key = config.keys.googleBooks.isEmpty() ? "" : (args.length == 0 ? "?" : "&")
                + "key=" + encode(config.keys.googleBooks);
        for (int attempt = 0; ; attempt++) {
            try {
                return request(endpoint, key, "", "books:" + config.generation, false, BOOKS_LIMIT);
            } catch (StatusFailure error) {
                if (attempt >= 2 || (error.status != 429 && error.status / 100 != 5)) throw error;
                pause(300L * (attempt + 1));
            }
        }
    }

    private JSONObject request(String endpoint, String suffix, String headerKey, String cacheScope, boolean fresh,
            RequestWindow... limits) throws IOException, JSONException {
        String cacheKey = cacheScope + "\n" + endpoint;
        long now = System.nanoTime() / 1_000_000L;
        if (!fresh) {
            CachedResponse cached = cache.get(cacheKey);
            if (cached != null && now - cached.at < CACHE_LIFE_MS) return new JSONObject(cached.body);
        }
        for (RequestWindow limit : limits) limit.beforeRequest();
        if (endpoint.startsWith(KINO + "/") || endpoint.startsWith(KINO_FALLBACK + "/")) cinemaRequests.reserve();
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint + suffix).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(4500);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Accept-Language", endpoint.startsWith(DEEZER) ? "en" : "ru");
            connection.setRequestProperty("User-Agent", "YapsAndroid/1.0 (vibeorgcodex/android-yaps-port)");
            if (!headerKey.isEmpty()) connection.setRequestProperty("X-API-KEY", headerKey);
            int status = connection.getResponseCode();
            if (status / 100 != 2) throw new StatusFailure(status);
            try (InputStream stream = connection.getInputStream()) {
                String body = readAll(stream);
                JSONObject parsed = new JSONObject(body);
                if (!fresh && !parsed.has("error")) cache.put(cacheKey, new CachedResponse(body, now));
                return parsed;
            }
        } finally {
            connection.disconnect();
        }
    }

    static Item movie(JSONObject row) {
        String id = first(value(row, "id"), value(row, "filmId"), value(row, "kinopoiskId"));
        String title = first(value(row, "name"), value(row, "nameRu"), value(row, "alternativeName"),
                value(row, "nameOriginal"), value(row, "nameEn"));
        if (!id.matches("[0-9]+") || title.isEmpty()) return null;
        String type = value(row, "type");
        boolean series = row.optBoolean("isSeries") || type.equalsIgnoreCase("TV_SERIES")
                || type.equalsIgnoreCase("MINI_SERIES") || type.equalsIgnoreCase("tv-series")
                || type.equalsIgnoreCase("animated-series");
        String kind = series ? "series" : "movie";
        String year = value(row, "year");
        String poster = first(image(object(row, "poster")), https(value(row, "posterUrl")),
                https(value(row, "posterUrlPreview")));
        String url = "https://www.kinopoisk.ru/" + (series ? "series" : "film") + "/" + id + "/";
        JSONArray trailers = array(object(row, "videos"), "trailers");
        String media = "";
        for (int index = 0; index < trailers.length(); index++) {
            JSONObject trailer = trailers.optJSONObject(index);
            if (trailer == null) continue;
            String candidate = https(value(trailer, "url"));
            if (directVideo(candidate)) {
                media = candidate;
                break;
            }
        }
        int length = row.optInt(series ? "seriesLength" : "movieLength");
        if (length <= 0) length = row.optInt("filmLength");
        double rating = object(row, "rating").optDouble("kp", row.optDouble("ratingKinopoisk", 0));
        double rank = row.optInt("top250", 0) > 0 ? 1 : (rating - 5) / 4;
        return new Item("kp-" + id, kind, title, year,
                first(value(row, "shortDescription"), value(row, "description")), poster, media, url,
                first(value(row, "alternativeName"), value(row, "nameOriginal"), value(row, "nameEn")),
                "", "", "", Math.max(0, length) * 60, 0, rank, "", "", "", kinopoiskAvailable(row),
                https(value(object(row, "logo"), "url")), first(https(value(object(row, "backdrop"), "url")), https(value(row, "coverUrl"))));
    }

    boolean cachedWatchable(Item item) {
        return availabilityStamp(item.id) > 0;
    }

    private long availabilityStamp(String id) {
        long stamp = preferences.getLong("kp.watchability." + id, 0);
        return System.currentTimeMillis() - Math.abs(stamp) < TimeUnit.DAYS.toMillis(1) ? stamp : 0;
    }

    /** The search response often omits watchability. Fetch just id and platforms in one batch. */
    void loadMovieAvailability(List<Item> movies, Runnable changed) {
        Configuration config = configuration;
        if (config.kino.values.isEmpty()) return;
        List<String> ids = new ArrayList<>();
        for (Item item : movies) {
            if (!("movie".equals(item.type) || "series".equals(item.type)) || item.watchableOnKino) continue;
            String id = numericSuffix(item.id, "kp-");
            if (!id.isEmpty() && availabilityStamp(item.id) == 0 && pendingAvailability.add(id)) ids.add(id);
            if (ids.size() >= 250) break;
        }
        if (ids.isEmpty()) return;
        PROVIDERS.execute(() -> {
            try {
                List<String> args = new ArrayList<>(Arrays.asList("limit", Integer.toString(ids.size()),
                        "selectFields", "id", "selectFields", "watchability"));
                for (String id : ids) { args.add("id"); args.add(id); }
                JSONArray docs = array(kino(config, "/v1.4/movie", args.toArray(new String[0])), "docs");
                SharedPreferences.Editor save = preferences.edit();
                long now = System.currentTimeMillis();
                boolean any = false;
                for (int i = 0; i < docs.length(); i++) {
                    JSONObject row = docs.optJSONObject(i);
                    if (row == null || !ids.contains(value(row, "id"))) continue;
                    boolean available = kinopoiskAvailable(row);
                    save.putLong("kp.watchability.kp-" + value(row, "id"), available ? now : -now);
                    any |= available;
                }
                save.apply();
                if (any) changed.run();
            } catch (IOException | JSONException ignored) {
                // Plain title rows remain usable without a current platform answer.
            } finally { pendingAvailability.removeAll(ids); }
        });
    }

    private static boolean kinopoiskAvailable(JSONObject row) {
        JSONArray providers = array(object(row, "watchability"), "items");
        for (int i = 0; i < providers.length(); i++) {
            JSONObject provider = providers.optJSONObject(i);
            if (provider == null) continue;
            String name = normalize(value(provider, "name"));
            if ("kinopoisk hd".equals(name) || "кинопоиск hd".equals(name) || "кинопоиск".equals(name)) return true;
        }
        return false;
    }

    static Item music(JSONObject row, String type, Item context) {
        String id = value(row, "id");
        String title = first(value(row, "title"), value(row, "name"));
        if (!id.matches("[0-9]+") || title.isEmpty()) return null;
        JSONObject artist = object(row, "artist");
        JSONObject album = object(row, "album");
        JSONObject author = object(row, "creator");
        String image = first(https(value(row, "cover_big")), https(value(row, "picture_big")),
                https(value(album, "cover_big")), https(value(row, "cover_medium")),
                https(value(row, "picture_medium")), https(value(album, "cover_medium")),
                https(value(row, "cover")), https(value(row, "picture")), https(value(album, "cover")));
        String subtitle = "";
        String details = value(row, "description");
        String relation = "";
        String prefix = "dz-";
        double rank = 0;
        if (type.equals("track")) {
            subtitle = value(artist, "name");
            relation = value(album, "id");
            prefix = "track-";
            rank = row.optDouble("rank", 0) / 800_000;
        } else if (type.equals("album") || type.equals("audiobook")) {
            subtitle = value(artist, "name");
            relation = value(artist, "id");
            String date = value(row, "release_date");
            if (date.length() >= 4) details = first(details, date.substring(0, 4));
        } else if (type.equals("artist")) {
            rank = Math.log10(Math.max(0, row.optDouble("nb_fan", 0)) + 1) / 7;
        } else if (type.equals("playlist")) {
            prefix = "playlist-";
            subtitle = value(author, "name");
            int count = row.optInt("nb_tracks");
            if (count > 0) details = first(details, "Треков: " + count);
        }
        String artistId = value(artist, "id");
        String portrait = first(https(value(artist, "picture_medium")), https(value(artist, "picture_big")),
                https(value(artist, "picture")));
        if (context != null) {
            if (context.type.equals("album") || context.type.equals("audiobook")) {
                if (relation.isEmpty()) relation = numericSuffix(context.id, "dz-");
                subtitle = first(subtitle, context.subtitle);
                image = first(image, context.image);
                if (subtitle.equalsIgnoreCase(context.subtitle)) {
                    artistId = first(artistId, context.artistId, context.relatedId);
                    portrait = first(portrait, context.artistImage);
                }
            } else if (context.type.equals("artist")) {
                subtitle = first(subtitle, context.title);
                if (subtitle.equalsIgnoreCase(context.title)) {
                    artistId = first(artistId, numericSuffix(context.id, "dz-"));
                    portrait = first(portrait, context.image);
                }
                if (type.equals("album") && relation.isEmpty()) relation = artistId;
            }
        }
        String resource = type.equals("audiobook") ? "album" : type;
        return new Item(prefix + id, type, title, subtitle, details, image, https(value(row, "preview")),
                first(https(value(row, "link")), "https://www.deezer.com/" + resource + "/" + id),
                "", relation, "", "", row.optInt("duration"), 0, rank, artistId, portrait,
                first(value(album, "title"), context != null && "album".equals(context.type) ? context.title : ""), false);
    }

    static Item kinoPerson(JSONObject row) {
        String id = value(row, "id");
        String title = first(value(row, "name"), value(row, "enName"));
        if (!id.matches("[0-9]+") || title.isEmpty()) return null;
        return new Item("person-" + id, "person", title,
                first(value(row, "profession"), value(row, "description"), "Кино"),
                value(row, "birthPlace"), https(value(row, "photo")), "",
                "https://www.kinopoisk.ru/name/" + id + "/", value(row, "enName"), "", "", "", 0, 0, 0.8);
    }

    private static Item book(JSONObject row, boolean requireCover) {
        String id = value(row, "id");
        JSONObject info = object(row, "volumeInfo");
        String title = value(info, "title");
        if (!id.matches("[a-zA-Z0-9_-]+") || title.isEmpty()) return null;
        JSONObject links = object(info, "imageLinks");
        JSONObject reading = object(info, "readingModes");
        if (requireCover && !reading.optBoolean("image") && links.length() == 0) return null;
        String image = "https://books.google.com/books/content?id=" + id + "&printsec=frontcover&img=1&zoom=3&source=gbs_api";
        JSONArray authors = array(info, "authors");
        List<String> names = new ArrayList<>();
        for (int i = 0; i < authors.length(); i++) {
            String author = authors.optString(i);
            if (!author.isEmpty()) names.add(author);
        }
        String html = first(value(info, "description"), value(object(row, "searchInfo"), "textSnippet"));
        String description = html.isEmpty() ? "" : Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString().trim();
        double rating = info.optDouble("averageRating", 0);
        String url = first(https(value(info, "infoLink")), "https://books.google.com/books?id=" + id);
        return new Item("gb-" + id, "book", title, String.join(", ", names), description, image, "", url,
                value(info, "subtitle"), "", "", "", 0, 0, rating / 5);
    }

    static Item merge(Item original, Item detailed) {
        return new Item(original.id, original.type, first(detailed.title, original.title),
                first(detailed.subtitle, original.subtitle), first(detailed.description, original.description),
                first(detailed.image, original.image), first(original.media, detailed.media),
                first(detailed.url, original.url), first(detailed.altTitle, original.altTitle),
                first(detailed.relatedId, original.relatedId), original.source, original.text,
                detailed.duration > 0 ? detailed.duration : original.duration, original.position,
                Math.max(original.authority, detailed.authority), first(detailed.artistId, original.artistId),
                first(detailed.artistImage, original.artistImage), first(detailed.albumTitle, original.albumTitle),
                original.watchableOnKino || detailed.watchableOnKino, first(detailed.cinemaLogo, original.cinemaLogo),
                first(detailed.cinemaBackdrop, original.cinemaBackdrop));
    }

    private static String personRole(String description) {
        String text = normalize(description);
        int winner = Integer.MAX_VALUE;
        String role = "";
        String[][] roles = {
                {"Режиссёр", "режиссер"},
                {"Актёр", "актер"},
                {"Актриса", "актриса"},
                {"Писатель", "писател", "поэт", "прозаик", "драматург", "литератор", "публицист",
                        "эссеист", "философ", "антрополог", "историк", "социолог"}
        };
        for (String[] candidate : roles) {
            for (int marker = 1; marker < candidate.length; marker++) {
                int start = text.indexOf(candidate[marker]);
                if (start >= 0 && start < winner) {
                    winner = start;
                    role = candidate[0];
                }
            }
        }
        return role;
    }

    private static boolean directVideo(String url) {
        String path = url.split("[?#]", 2)[0].toLowerCase(Locale.ROOT);
        return path.endsWith(".mp4") || path.endsWith(".m3u8") || path.endsWith(".webm");
    }

    private static String image(JSONObject object) {
        return first(https(value(object, "previewUrl")), https(value(object, "url")));
    }

    private static String volumeId(Item item) {
        if (!item.id.startsWith("gb-")) return "";
        String id = item.id.substring(item.id.startsWith("gb-r-") ? 5 : 3);
        return id.matches("[a-zA-Z0-9_-]+") ? id : "";
    }

    private static String numericSuffix(String raw, String... prefixes) {
        for (String prefix : prefixes) {
            if (!raw.startsWith(prefix)) continue;
            String rest = raw.substring(prefix.length());
            if (rest.matches("[0-9]+")) return rest;
        }
        return "";
    }

    private static List<Item> resolve(JSONArray keys, Map<String, Item> index) {
        List<Item> items = new ArrayList<>();
        for (int row = 0; row < keys.length(); row++) {
            Item item = index.get(keys.optString(row));
            if (item != null) items.add(item);
        }
        return Collections.unmodifiableList(items);
    }

    private static List<Item> map(JSONArray rows, RowDecoder decoder) {
        List<Item> items = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            Item item = decoder.decode(row);
            if (item != null && seen.add(item.key())) items.add(item);
        }
        return items;
    }

    private static JSONObject object(JSONObject parent, String name) {
        JSONObject value = parent.optJSONObject(name);
        return value == null ? new JSONObject() : value;
    }

    private static JSONArray array(JSONObject parent, String name) {
        JSONArray value = parent.optJSONArray(name);
        return value == null ? new JSONArray() : value;
    }

    private static String value(JSONObject object, String name) {
        return object.isNull(name) ? "" : clean(object.optString(name));
    }

    private static String https(String raw) {
        if (raw.startsWith("http://")) return "https://" + raw.substring(7);
        return raw.startsWith("https://") ? raw : "";
    }

    private static String query(String... args) {
        StringBuilder url = new StringBuilder();
        for (int i = 0; i < args.length; i += 2) {
            url.append(i == 0 ? '?' : '&').append(encode(args[i])).append('=').append(encode(args[i + 1]));
        }
        return url.toString();
    }

    private static String encode(String raw) {
        try {
            return URLEncoder.encode(raw, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String first(String... values) {
        for (String value : values) if (!value.isEmpty()) return value;
        return "";
    }

    private static String clean(String raw) {
        return raw == null ? "" : raw.trim();
    }

    static String normalize(String raw) {
        String normalized = Normalizer.normalize(clean(raw).toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        normalized = MARKS.matcher(normalized).replaceAll("");
        return NON_WORD.matcher(normalized).replaceAll(" ").trim();
    }

    static String bindShortWords(String raw) {
        return ONE_LETTER.matcher(raw).replaceAll("$1\u00a0");
    }

    private static String readAll(InputStream stream) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int count;
        while ((count = stream.read(chunk)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Catalog request interrupted");
            if (buffer.size() + count > RESPONSE_LIMIT) throw new IOException("Catalog response too large");
            buffer.write(chunk, 0, count);
        }
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void pause(long milliseconds) throws IOException {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException("Catalog request interrupted", stopped);
        }
    }

    private interface RowDecoder {
        Item decode(JSONObject row);
    }

    private static final class NumberedEpisode {
        final int season, number;
        final Item item;

        NumberedEpisode(int season, int number, Item item) {
            this.season = season;
            this.number = number;
            this.item = item;
        }
    }

    private static final class StatusFailure extends IOException {
        final int status;

        StatusFailure(int status) {
            super("Catalog HTTP " + status);
            this.status = status;
        }
    }

    private static final class CachedResponse {
        final String body;
        final long at;

        CachedResponse(String body, long at) {
            this.body = body;
            this.at = at;
        }
    }

    private static final class Configuration {
        final Keys keys;
        final KeyRing kino, fallback;
        final long generation;

        Configuration(Keys keys, long generation) {
            this.keys = keys;
            this.kino = new KeyRing(keys.kinopoisk);
            this.fallback = new KeyRing(keys.kinopoiskUnofficial);
            this.generation = generation;
        }

        boolean hasCinema() {
            return !kino.values.isEmpty() || !fallback.values.isEmpty();
        }
    }

    private static final class KeyRing {
        final List<String> values;
        private int active;

        KeyRing(String input) {
            Set<String> unique = new LinkedHashSet<>();
            for (String entry : input.split("[,;\\s]+")) {
                if (!entry.isEmpty()) unique.add(entry);
            }
            values = new ArrayList<>(unique);
        }

        synchronized int index() {
            return active;
        }

        synchronized void reject(int index) {
            active = Math.max(active, index + 1);
        }
    }

    private static final class RequestWindow {
        private final int quota;
        private final long windowMs;
        private final Deque<Long> calls = new ArrayDeque<>();

        RequestWindow(int quota, long windowMs) {
            this.quota = quota;
            this.windowMs = windowMs;
        }

        void beforeRequest() throws IOException {
            while (true) {
                long wait;
                synchronized (calls) {
                    long now = System.nanoTime() / 1_000_000L;
                    while (!calls.isEmpty() && now - calls.peekFirst() >= windowMs) calls.removeFirst();
                    if (calls.size() < quota) {
                        calls.addLast(now);
                        return;
                    }
                    wait = windowMs - (now - calls.peekFirst());
                }
                pause(wait);
            }
        }
    }
}
