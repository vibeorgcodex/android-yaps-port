package org.vibeorg.yaps

import android.content.Context
import android.content.SharedPreferences
import android.text.Html
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.UnsupportedEncodingException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.ArrayDeque
import java.util.Arrays
import java.util.Collections
import java.util.Deque
import java.util.Random
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.function.BiConsumer
import java.util.function.Consumer
import java.util.function.ToIntFunction
import java.util.regex.Pattern
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/** Bundled catalog and bounded clients for the same public catalogs as the iOS prototype. */
internal class Catalog
    @JvmOverloads
    internal constructor(
        context: Context,
        private val preferences: SharedPreferences,
        allowPersonal: Boolean = true,
        private val transport: Transport = Transport(::fetchWithURLConnection),
    ) {
        private val demoSearchToken: String
        private val bundledBooksKey: String
        private val cinemaRequests: CinemaRequests
        private val discovery: DiscoveryCatalog?

        @JvmField
        val publicBooks: PublicBookShowcase?

        @JvmField
        val personal: PersonalCatalog?
        private val local: MutableList<Item>
        private val bundledIndex: MutableMap<String, Item>
        private val collection: MutableList<Item>?
        private val recents: MutableList<Item>?
        private val localChildren: MutableMap<String?, MutableList<Item>> = LinkedHashMap<String?, MutableList<Item>>()

        @Volatile
        private var configuration: Configuration? = null
        private val offlineCinema: MutableMap<String?, MutableList<Item>?>
        private val cinemaSeed = Random().nextLong()

        @Volatile
        private var cinema: CinemaFeed? = null
        private val pendingAvailability: MutableSet<String?> = ConcurrentHashMap.newKeySet<String?>()

        private val cache: LruCache<String, CachedResponse> =
            object : LruCache<String, CachedResponse>(2 * 1024 * 1024) {
                override fun sizeOf(
                    key: String,
                    value: CachedResponse,
                ): Int = 2 * (key.length + value.body.length)
            }

        constructor(context: Context) : this(
            context,
            context.getSharedPreferences("catalog_providers", Context.MODE_PRIVATE),
        )

        init {
            demoSearchToken = context.getString(R.string.poiskkino_search_token)
            bundledBooksKey = context.getString(R.string.google_books_build_key)
            cinemaRequests = CinemaRequests.shared(context.getCacheDir().toPath(), context.getFilesDir().toPath())
            configuration =
                Configuration(
                    Keys(
                        preferences.getString("kinopoisk", ""),
                        preferences.getString("kinopoiskUnofficial", ""),
                        preferences.getString("googleBooks", ""),
                    ),
                    demoSearchToken,
                    bundledBooksKey,
                    0,
                )
            personal =
                if (allowPersonal && context.getResources().getBoolean(R.bool.personal_profile)) {
                    PersonalCatalog.load(
                        context,
                    )
                } else {
                    null
                }
            publicBooks = if (personal == null) PublicBookShowcase.stock(context) else personal.publicBooks
            if (personal != null) {
                discovery = null
                bundledIndex = personal.index()
                local = personal.items()
                collection = personal.storefront.items(PersonalStorefront.Section.FAVORITES)
                recents = personal.storefront.recent
                offlineCinema = mutableMapOf<String?, MutableList<Item>?>()
                cinema = CinemaFeed.personal(personal.rows(2, false))
            } else {
                try {
                    context.getAssets().open("catalog.json").use { stream ->
                        val data = JSONObject(readAll(stream))
                        val itemIndex: MutableMap<String, Item> = LinkedHashMap<String, Item>()
                        val rows = array(data, "items")
                        for (index in 0 until rows.length()) {
                            val item: Item = Item.fromJson(rows.getJSONObject(index))
                            itemIndex.put(item.key(), item)
                        }
                        context.getAssets().open("discovery.json").use { films ->
                            context.getAssets().open("media/open/catalog.json").use { media ->
                                val published = JSONObject(readAll(films))
                                val movies = published.getJSONArray("movies")
                                val open = JSONArray(readAll(media))
                                for (i in 0 until open.length()) {
                                    val work = open.getJSONObject(i)
                                    val recordings: JSONArray? = work.optJSONArray("chapters")
                                    if (recordings == null) continue
                                    val chapters: MutableList<Item> = ArrayList<Item>()
                                    for (c in 0 until recordings.length()) {
                                        val part = recordings.getJSONObject(c)
                                        chapters.add(
                                            Item.fromJson(
                                                JSONObject(work.toString())
                                                    .put("type", "track")
                                                    .put("id", work.getString("id") + "-chapter-" + (c + 1))
                                                    .put("title", part.getString("title"))
                                                    .put("media", part.getString("media"))
                                                    .put("duration", part.getInt("duration")),
                                            ),
                                        )
                                    }
                                    localChildren.put(
                                        Item.fromJson(work).key(),
                                        Collections.unmodifiableList<Item>(chapters),
                                    )
                                }
                                val poetry = published.getJSONArray("books")
                                for (i in 0 until poetry.length()) open.put(poetry.getJSONObject(i))
                                discovery =
                                    DiscoveryCatalog(
                                        context.getSharedPreferences("public_discovery_v1", Context.MODE_PRIVATE),
                                        movies,
                                        open,
                                        itemIndex,
                                    )
                                val editions = published.getJSONArray("editions")
                                for (i in 0 until editions.length()) {
                                    val edition: Item = Item.fromJson(editions.getJSONObject(i))
                                    itemIndex.putIfAbsent(edition.key(), edition)
                                }
                                discovery.publicBooks = publicBooks
                                discovery.configureShelves(
                                    published.getJSONArray("shelves"),
                                    published.getJSONObject("bookArticles"),
                                    itemIndex,
                                )
                            }
                        }
                        bundledIndex = Collections.unmodifiableMap<String, Item>(itemIndex)
                        local = Collections.unmodifiableList<Item>(ArrayList<Item>(itemIndex.values))
                        collection = resolve(array(data, "collection"), itemIndex)
                        recents = resolve(array(data, "recents"), itemIndex)
                        val editions = LinkedHashMap<String, MutableList<Item>>()
                        for (item in local) {
                            val book = "book:" + item.relatedId
                            if ("audiobook" == item.type && item.id.startsWith("open-") && itemIndex.containsKey(book)) {
                                editions
                                    .getOrPut(book) { ArrayList() }
                                    .add(item)
                            }
                        }
                        editions.forEach { (book, audiobooks) ->
                            localChildren.put(
                                book,
                                Collections.unmodifiableList<Item>(audiobooks),
                            )
                        }
                        context.getAssets().open("cinema-shelves.json").use { cinemaRows ->
                            offlineCinema = CinemaFeed.offline(JSONObject(readAll(cinemaRows)), local)
                            cinema =
                                CinemaFeed.compose(
                                    offlineCinema,
                                    CinemaFeed.saved(preferences, System.currentTimeMillis()),
                                    cinemaSeed,
                                )
                        }
                        val children = `object`(data, "children")
                        children.keys().forEachRemaining(
                            Consumer { key: String? ->
                                localChildren.put(
                                    key,
                                    resolve(array(children, key), itemIndex),
                                )
                            },
                        )
                    }
                } catch (error: IOException) {
                    throw IllegalStateException("Invalid bundled catalog", error)
                } catch (error: JSONException) {
                    throw IllegalStateException("Invalid bundled catalog", error)
                }
            }
        }

        class Item internal constructor(
            id: String?,
            type: String?,
            title: String?,
            subtitle: String?,
            description: String?,
            image: String?,
            media: String?,
            url: String?,
            altTitle: String?,
            relatedId: String?,
            source: String?,
            text: String?,
            duration: Int,
            position: Int,
            authority: Double,
            artistId: String? = "",
            artistImage: String? = "",
            albumTitle: String? = "",
            watchableOnKino: Boolean = false,
            cinemaLogo: String? = "",
            cinemaBackdrop: String? = "",
            details: JSONObject? = null,
        ) {
            @JvmField
            val id: String

            @JvmField
            val type: String

            @JvmField
            val title: String

            @JvmField
            val subtitle: String

            @JvmField
            val description: String

            @JvmField
            val image: String

            @JvmField
            val media: String

            @JvmField
            val url: String

            @JvmField
            val altTitle: String

            @JvmField
            val relatedId: String

            @JvmField
            val source: String

            @JvmField
            val text: String

            @JvmField
            val artistId: String

            @JvmField
            val artistImage: String

            @JvmField
            val albumTitle: String

            @JvmField
            val watchableOnKino: Boolean

            @JvmField
            val cinemaLogo: String

            @JvmField
            val cinemaBackdrop: String

            @JvmField
            val waveBucket: String

            @JvmField
            val waveCutout: String

            @JvmField
            val waveRim: String

            @JvmField
            val reply: String

            @JvmField
            val replyExpanded: String

            @JvmField
            val replyLink: String
            private val wave: JSONObject?

            /** Runtime and starting position in seconds. Zero means unknown or unset. */
            @JvmField
            val duration: Int

            @JvmField
            val position: Int

            @JvmField
            val authority: Double

            val isOtt: Boolean
                get() = "ott-title" == type || "ott-channel" == type || "ott-showcase" == type || "ott-collection" == type

            val isCinema: Boolean
                get() = this.isOtt || "movie" == type || "series" == type || "episode" == type || "video" == type

            constructor(
                id: String?,
                type: String?,
                title: String?,
                subtitle: String?,
                description: String?,
                image: String?,
                media: String?,
                url: String?,
            ) : this(id, type, title, subtitle, description, image, media, url, "", "", "", "", 0, 0, 0.0)

            init {
                var values: JSONObject? = null
                try {
                    if (details != null) {
                        for (key in DETAIL_FIELDS) {
                            if (!details.has(key) || details.isNull(key)) continue
                            if (values == null) values = JSONObject()
                            values.put(key, details.get(key))
                        }
                    }
                } catch (impossible: JSONException) {
                    throw IllegalArgumentException(impossible)
                }
                this.wave = values
                this.waveCutout = waveArtwork(waveValue("waveCutout"))
                this.waveBucket = validTint(waveValue("waveBucket"))
                this.waveRim = validTint(waveValue("waveRim"))
                this.reply = waveValue("reply").trim { it <= ' ' }
                this.replyExpanded = waveValue("replyExpanded").trim { it <= ' ' }
                this.replyLink = waveValue("replyLink").trim { it <= ' ' }
                this.cinemaLogo = waveArtwork(cinemaLogo)
                this.cinemaBackdrop = waveArtwork(cinemaBackdrop)
                this.albumTitle = clean(albumTitle)
                this.watchableOnKino = watchableOnKino
                this.id = clean(id)
                this.type = clean(type)
                this.title = clean(title)
                this.subtitle = clean(subtitle)
                this.description = clean(description)
                this.image = clean(image)
                this.media = clean(media)
                this.url = clean(url)
                this.altTitle = clean(altTitle)
                this.relatedId = clean(relatedId)
                this.artistId = clean(artistId)
                this.artistImage = waveArtwork(artistImage)
                this.source = clean(source)
                this.text = clean(text)
                this.duration = max(0, duration)
                this.position = max(0, position)
                this.authority = if (authority.isFinite()) max(0.0, min(1.0, authority)) else 0.0
            }

            fun linkedFilmUrl(): String = waveValue("kinopoiskUrl")

            fun filmFact(key: String?): String {
                val facts: JSONObject? = if (wave == null) null else wave.optJSONObject("filmDetails")
                return if (facts == null) "" else facts.optString(key)
            }

            private fun waveValue(key: String?): String = if (wave == null) "" else wave.optString(key)

            fun key(): String = type + ":" + id

            fun withProgress(
                seconds: Int,
                totalSeconds: Int,
            ): Item =
                Item(
                    id,
                    type,
                    title,
                    subtitle,
                    description,
                    image,
                    media,
                    url,
                    altTitle,
                    relatedId,
                    source,
                    text,
                    totalSeconds,
                    seconds,
                    authority,
                    artistId,
                    artistImage,
                    albumTitle,
                    watchableOnKino,
                    cinemaLogo,
                    cinemaBackdrop,
                    wave,
                )

            fun withMedia(uri: String?): Item =
                Item(
                    id,
                    type,
                    title,
                    subtitle,
                    description,
                    image,
                    uri,
                    url,
                    altTitle,
                    relatedId,
                    source,
                    text,
                    duration,
                    position,
                    authority,
                    artistId,
                    artistImage,
                    albumTitle,
                    watchableOnKino,
                    cinemaLogo,
                    cinemaBackdrop,
                    wave,
                )

            fun withAlbum(
                releaseId: String?,
                releaseTitle: String?,
            ): Item =
                Item(
                    id,
                    type,
                    title,
                    subtitle,
                    description,
                    image,
                    media,
                    url,
                    altTitle,
                    releaseId,
                    source,
                    text,
                    duration,
                    position,
                    authority,
                    artistId,
                    artistImage,
                    releaseTitle,
                    watchableOnKino,
                    cinemaLogo,
                    cinemaBackdrop,
                    wave,
                )

            fun toJson(): JSONObject {
                try {
                    val row =
                        JSONObject()
                            .put("id", id)
                            .put("type", type)
                            .put("title", title)
                            .put("subtitle", subtitle)
                            .put("description", description)
                            .put("image", image)
                            .put("media", media)
                            .put("url", url)
                            .put("altTitle", altTitle)
                            .put("relatedId", relatedId)
                            .put("source", source)
                            .put("text", text)
                            .put("duration", duration)
                            .put("position", position)
                            .put("authority", authority)
                            .put("artistId", artistId)
                            .put("artistImage", artistImage)
                            .put("albumTitle", albumTitle)
                            .put("watchableOnKino", watchableOnKino)
                            .put("cinemaLogo", cinemaLogo)
                            .put("cinemaBackdrop", cinemaBackdrop)
                    if (wave != null) {
                        for (key in DETAIL_FIELDS) {
                            if (wave.has(key)) row.put(key, wave.get(key))
                        }
                    }
                    return row
                } catch (impossible: JSONException) {
                    throw IllegalStateException(impossible)
                }
            }

            companion object {
                private val DETAIL_FIELDS =
                    arrayOf(
                        "waveBucket",
                        "waveCutout",
                        "waveRim",
                        "reply",
                        "replyExpanded",
                        "replyLink",
                        "replyMeta",
                        "filmDetails",
                        "kinopoiskUrl",
                    )

                private fun validTint(value: String): String =
                    if (value.length == 7 && value.matches("#[0-9a-fA-F]{6}".toRegex())) value else ""

                private fun waveArtwork(value: String?): String {
                    val url = clean(value)
                    if (!PersonalCatalog.path(url).isEmpty()) return url
                    return https(url)
                }

                @JvmStatic
                @Throws(JSONException::class)
                fun fromJson(data: JSONObject): Item {
                    var text = data.optString("text")
                    val textAsset = data.optString("textAsset")
                    if (text.isEmpty() && !PersonalCatalog.path(textAsset).isEmpty()) text = textAsset
                    return Item(
                        data.getString("id"),
                        data.getString("type"),
                        data.getString("title"),
                        data.optString("subtitle"),
                        data.optString("description"),
                        data.optString("image"),
                        data.optString("media"),
                        data.optString("url"),
                        data.optString("altTitle"),
                        data.optString("relatedId"),
                        data.optString("source"),
                        text,
                        data.optInt("duration"),
                        data.optInt("position"),
                        data.optDouble("authority", 0.0),
                        data.optString("artistId"),
                        data.optString("artistImage"),
                        data.optString("albumTitle"),
                        data.optBoolean("watchableOnKino", false),
                        data.optString("cinemaLogo"),
                        data.optString("cinemaBackdrop"),
                        data,
                    )
                }
            }
        }

        class Shelf internal constructor(
            @JvmField val viewerId: String?,
            @JvmField val title: String?,
            @JvmField val source: String?,
            @JvmField val url: String?,
            @JvmField val ranked: Boolean,
            items: MutableList<Item>,
        ) {
            @JvmField
            val items: MutableList<Item>

            internal constructor(
                title: String?,
                source: String?,
                url: String?,
                ranked: Boolean,
                items: MutableList<Item>,
            ) : this("", title, source, url, ranked, items)

            init {
                this.items = Collections.unmodifiableList<Item>(ArrayList<Item>(items))
            }
        }

        fun discoveryShelf(tab: Int): Shelf? {
            if (personal != null) {
                val rows: MutableList<Shelf> = personal.rows(tab, false)
                return if (rows.isEmpty()) Shelf("", "", "", false, mutableListOf<Item>()) else rows.get(0)
            }
            return discovery!!.shelf(tab)
        }

        fun audiobookRows(): MutableList<Shelf?>? = if (personal == null) discovery!!.rows(3, true) else personal.rows(3, true)

        fun discoveryRows(tab: Int): MutableList<Shelf> {
            if (personal != null) return personal.rows(tab, false)
            val rows: MutableList<Shelf> = discovery!!.rows(tab)
            if (tab != 2) return rows
            val enriched: MutableList<Shelf> = ArrayList<Shelf>()
            for (shelf: Shelf in rows) {
                val items: MutableList<Item> = ArrayList<Item>()
                for (item in shelf.items) {
                    val known: Item? = bundledIndex.get(item.key())
                    items.add(
                        if (known != null && item.description.isEmpty() && !known.description.isEmpty()) {
                            merge(
                                known,
                                item,
                            )
                        } else {
                            item
                        },
                    )
                }
                enriched.add(Shelf(shelf.title, shelf.source, shelf.url, shelf.ranked, items))
            }
            return enriched
        }

        /** Returns a changed shelf only. An unavailable provider never erases a previous snapshot. */
        fun refreshDiscovery(tab: Int): MutableList<Item>? {
            if (tab == 0) {
                return runProviders(
                    Arrays.asList<Callable<MutableList<Item>?>?>(
                        Callable { refreshDiscovery(1) },
                        Callable { refreshDiscovery(2) },
                        Callable { refreshDiscovery(3) },
                    ),
                    18,
                )
            }
            if (personal != null || !discovery!!.needsRefresh(tab)) return mutableListOf<Item>()
            try {
                if (tab == 2 || tab == 3) {
                    try {
                        val official: MutableList<Shelf?> = PublicStorefront.fetch(tab)
                        if (!official.isEmpty()) return discovery.saveRows(tab, official)
                    } catch (unavailable: IOException) {
                        // Public homepages can be offline, blocked, or client-rendered. Try the existing providers.
                    }
                }
                var changed: Shelf?
                if (tab == 2) {
                    val config: Configuration = configuration!!
                    changed = null
                    if (!config.kino.values.isEmpty()) {
                        try {
                            val result =
                                kino(
                                    config,
                                    "/v1.4/movie",
                                    "lists",
                                    "top250",
                                    "sortField",
                                    "top250",
                                    "sortType",
                                    "1",
                                    "ageRating",
                                    "0-12",
                                    "page",
                                    "1",
                                    "limit",
                                    "40",
                                )
                            changed = discovery.cinema(array(result, "docs"))
                        } catch (unavailable: IOException) {
                            // Try the independent catalog.
                        } catch (unavailable: JSONException) {
                        }
                    }
                    if (changed == null && !config.fallback.values.isEmpty()) {
                        try {
                            val popular =
                                array(
                                    fallback(
                                        config,
                                        "/api/v2.2/films/collections",
                                        "type",
                                        "TOP_250_MOVIES",
                                        "page",
                                        "1",
                                    ),
                                    "items",
                                )
                            changed = discovery.cinema(popular)
                        } catch (unavailable: IOException) {
                            // The public storefront can still respond.
                        } catch (unavailable: JSONException) {
                        }
                    }
                    if (changed == null) {
                        changed =
                            discovery.storeMovies(DiscoveryCatalog.Fetch { endpoint: String? -> this.publicChart(endpoint!!) })
                    }
                } else if (tab == 1) {
                    changed =
                        discovery.storeTracks(DiscoveryCatalog.Fetch { endpoint: String? -> this.publicChart(endpoint!!) })
                    if (changed == null) {
                        changed =
                            discovery.music(array(deezer("/chart/0/tracks?limit=50", true), "data"))
                    }
                } else if (tab == 3) {
                    changed =
                        discovery.storeBooks(DiscoveryCatalog.Fetch { endpoint: String? -> this.publicChart(endpoint!!) })
                    if (changed == null) {
                        changed =
                            discovery.books(DiscoveryCatalog.Fetch { endpoint: String? -> this.publicChart(endpoint!!) })
                    }
                } else {
                    return mutableListOf<Item>()
                }
                if (changed != null) return discovery.save(tab, changed)
            } catch (unavailable: IOException) {
                // A timeout, expired provider key or malformed public chart leaves the dated cache intact.
            } catch (unavailable: JSONException) {
            } catch (unavailable: RuntimeException) {
            }
            return mutableListOf<Item>()
        }

        @Throws(IOException::class, JSONException::class)
        private fun publicChart(endpoint: String): JSONObject = request(endpoint, "", "public-chart", true)

        class Keys(
            kinopoisk: String?,
            kinopoiskUnofficial: String?,
            googleBooks: String?,
        ) {
            @JvmField
            val kinopoisk: String

            @JvmField
            val kinopoiskUnofficial: String

            @JvmField
            val googleBooks: String

            init {
                this.kinopoisk = clean(kinopoisk)
                this.kinopoiskUnofficial = clean(kinopoiskUnofficial)
                this.googleBooks = clean(googleBooks)
            }
        }

        @set:Synchronized
        var keys: Keys?
            get() = configuration!!.keys
            set(keys) {
                preferences
                    .edit()
                    .putString("kinopoisk", keys!!.kinopoisk)
                    .putString("kinopoiskUnofficial", keys.kinopoiskUnofficial)
                    .putString("googleBooks", keys.googleBooks)
                    .apply()
                configuration =
                    Catalog.Configuration(
                        keys,
                        demoSearchToken,
                        bundledBooksKey,
                        configuration!!.generation + 1,
                    )
                cache.evictAll()
                if (personal == null) {
                    cinema =
                        CinemaFeed.compose(
                            offlineCinema,
                            CinemaFeed.saved(preferences, System.currentTimeMillis()),
                            cinemaSeed,
                        )
                }
            }

        fun hasCinemaSearchDemo(): Boolean = !demoSearchToken.isEmpty()

        fun hasBundledBooksKey(): Boolean = !bundledBooksKey.isEmpty()

        fun cinemaFeed(): CinemaFeed? = cinema

        fun local(): MutableList<Item> = local

        fun initialCollection(): MutableList<Item>? = collection

        fun initialRecents(): MutableList<Item>? = recents

        fun searchLocal(query: String?): MutableList<Item> {
            val needle = SearchResults.normalizeTitle(query)
            val matches: MutableList<Item> = ArrayList<Item>()
            if (needle.isEmpty()) return matches
            for (item in local) {
                if (!item.id.startsWith("demo-") && !(item.type == "episode") && SearchResults.tier(
                        item,
                        needle,
                    ) < 6
                ) {
                    matches.add(item)
                }
            }
            matches.sortWith(Comparator.comparingInt<Item?>(ToIntFunction { item: Item? -> SearchResults.tier(item, needle) }))
            return matches
        }

        /** Each endpoint has its own cursor. Null pages retain the cursor for a deliberate retry. */
        @JvmOverloads
        fun searchPages(
            term: String?,
            cursors: IntArray,
            onTitlePage: BiConsumer<Int?, SearchResults.Page?>? = null,
        ): Array<SearchResults.Page?> {
            val pages: Array<SearchResults.Page?> = arrayOfNulls<SearchResults.Page>(SearchResults.SOURCES)
            val requests: MutableList<Callable<SearchResults.Page?>?> = ArrayList<Callable<SearchResults.Page?>?>()
            val indexes: MutableList<Int?> = ArrayList<Int?>()
            val config: Configuration = configuration!!
            for (id in SEARCH_ORDER) {
                val page = cursors[id]
                if (page < 0) continue
                indexes.add(id)
                requests.add(
                    Callable {
                        val loaded: SearchResults.Page = searchPage(term, id, page, config)
                        if (onTitlePage != null && (id == SearchResults.CINEMA || id == SearchResults.BOOKS) &&
                            !loaded.items.isEmpty() && !Thread.currentThread().isInterrupted()
                        ) {
                            onTitlePage.accept(id, loaded)
                        }
                        loaded
                    },
                )
            }
            try {
                val replies: MutableList<Future<SearchResults.Page?>> =
                    SEARCH_PROVIDERS.invokeAll<SearchResults.Page?>(
                        requests,
                        (if (config.searchKino.values.isEmpty()) 9 else 14).toLong(),
                        TimeUnit.SECONDS,
                    )
                for (i in replies.indices) {
                    val reply: Future<SearchResults.Page?> = replies.get(i)
                    if (!reply.isCancelled()) {
                        try {
                            pages[indexes.get(i)!!] = reply.get()
                        } catch (unavailable: ExecutionException) {
                            // independent sources can still succeed
                        }
                    }
                }
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            return pages
        }

        @Throws(IOException::class, JSONException::class)
        private fun searchPage(
            term: String?,
            source: Int,
            page: Int,
            config: Configuration,
        ): SearchResults.Page {
            if (source == SearchResults.PEOPLE) return SearchResults.Page(searchPeople(term), false)
            if (source == SearchResults.CINEMA) return searchCinema(term, config, page)
            if (source == SearchResults.AUDIOBOOKS) return searchStoreAudiobooks(term, page)
            val hits: MutableList<Item>?
            if (source == SearchResults.BOOKS) {
                return googleBooksPage(
                    books(
                        config,
                        "/volumes",
                        "q",
                        term,
                        "printType",
                        "books",
                        "orderBy",
                        "relevance",
                        "maxResults",
                        "" + LIMIT,
                        "startIndex",
                        "" + (page * LIMIT),
                    ),
                    page,
                )
            }
            val type = mutableListOf<String>("track", "album", "artist", "playlist").get(source)
            val result =
                deezer(
                    "/search/" + type +
                        query(
                            "q",
                            term,
                            "index",
                            "" + (page * LIMIT),
                            "limit",
                            "" + LIMIT,
                        ),
                    false,
                )
            hits = map(array(result, "data"), RowDecoder { row: JSONObject? -> Companion.music(row!!, type, null) })
            return SearchResults.Page(hits, !result.optString("next").isEmpty())
        }

        /** Manual feed refresh. Startup always displays local items immediately. */
        fun liveFeed(tab: Int): MutableList<Item> {
            val config: Configuration = configuration!!
            val sources: MutableList<Callable<MutableList<Item>?>?> = ArrayList<Callable<MutableList<Item>?>?>()
            if (tab == 0 || tab == 1) {
                sources.add(
                    Callable {
                        musicList(
                            if (tab == 1) "/editorial/0/releases" else "/chart/0/albums",
                            "album",
                            null,
                            "limit",
                            "10",
                        )
                    },
                )
                if (tab == 1) {
                    sources.add(Callable { musicList("/chart/0/tracks", "track", null, "limit", "15") })
                    sources.add(Callable { musicList("/chart/0/artists", "artist", null, "limit", "10") })
                    sources.add(Callable { musicList("/chart/0/playlists", "playlist", null, "limit", "8") })
                }
            }
            if (tab == 2 && (!config.kino.values.isEmpty() || !config.fallback.values.isEmpty())) {
                return loadCinema(config)
            }
            if (tab == 0 && !config.kino.values.isEmpty()) {
                sources.add(Callable { movieList(config, "cannes-golden-palm") })
            }
            if (tab == 0 || tab == 3) sources.add(Callable { searchBooks("Юваль Ной Харари", config, LIMIT) })
            if (tab == 3) sources.add(Callable { searchBooks("Дэвид Гребер", config, LIMIT) })
            return runProviders(sources, 12)
        }

        fun movieFactsRow(item: Item): JSONObject? {
            val id = numericSuffix(item.id, "kp-")
            if (id.isEmpty()) return null
            val active: Configuration = configuration!!
            if (!active.kino.values.isEmpty()) {
                try {
                    return kino(active, "/v1.4/movie/" + id)
                } catch (ignored: IOException) {
                    // The second configured catalogue may have the same title.
                } catch (ignored: JSONException) {
                }
            }
            if (!active.fallback.values.isEmpty()) {
                try {
                    return fallback(active, "/api/v2.2/films/" + id)
                } catch (ignored: IOException) {
                    // The local dossier is available offline.
                } catch (ignored: JSONException) {
                }
            }
            return null
        }

        fun details(item: Item): Item {
            if (personal != null) return item
            val config: Configuration = configuration!!
            val kinoId = numericSuffix(item.id, "kp-")
            val deezerId = numericSuffix(item.id, "dz-", "playlist-", "track-")
            try {
                var detailed: Item? = null
                when (item.type) {
                    "movie", "series" -> {
                        if (!kinoId.isEmpty() && !config.kino.values.isEmpty()) {
                            detailed = movie(kino(config, "/v1.4/movie/" + kinoId))
                        } else if (!kinoId.isEmpty() && !config.fallback.values.isEmpty()) {
                            detailed = movie(fallback(config, "/api/v2.2/films/" + kinoId))
                        }
                    }

                    "book" -> {
                        val volume = volumeId(item)
                        if (!volume.isEmpty()) detailed = book(books(config, "/volumes/" + volume), false)
                    }

                    "track", "album", "artist", "playlist", "audiobook" -> {
                        if (!deezerId.isEmpty()) {
                            val resource = if (item.type == "audiobook") "album" else item.type
                            detailed = music(deezer("/" + resource + "/" + deezerId, false), item.type, null)
                        }
                    }

                    "person" -> {
                        val personId = numericSuffix(item.id, "person-")
                        if (!personId.isEmpty() && !config.kino.values.isEmpty()) {
                            detailed = kinoPerson(kino(config, "/v1.4/person/" + personId))
                        }
                    }

                    else -> {}
                }
                if (detailed != null) return merge(item, detailed)
            } catch (ignored: IOException) {
                // A known item remains usable when enrichment is unavailable.
            } catch (ignored: JSONException) {
            }
            return item
        }

        fun albumForTrack(track: Item): Item? {
            var seed: Item = track
            if (seed.relatedId.isEmpty() || seed.albumTitle.isEmpty()) {
                for (row in local) {
                    if (row.key() == track.key() && !row.relatedId.isEmpty()) {
                        seed = row
                        break
                    }
                }
            }
            if (seed.relatedId.isEmpty()) return null
            val deezer = seed.relatedId.matches("[0-9]+".toRegex())
            val id = if (deezer) "dz-" + seed.relatedId else seed.relatedId
            for (row in local) if ("album" == row.type && id == row.id) return row
            var url: String? = seed.url
            if (deezer) {
                url = "https://www.deezer.com/album/" + seed.relatedId
            } else if (id.startsWith("itunes-album-")) {
                url =
                    "https://music.apple.com/ru/album/" + id.substring("itunes-album-".length)
            }
            return Item(id, "album", first(seed.albumTitle, "Альбом"), seed.subtitle, "", seed.image, "", url)
        }

        fun bundledChildren(item: Item): MutableList<Item>? {
            if (personal != null && !item.id.startsWith("own-")) return personal.children(item)
            val seeded: MutableList<Item> = localChildren.getOrDefault(item.key(), mutableListOf<Item>())
            if ("album" == item.type) {
                val tracks: MutableMap<String, Item> = LinkedHashMap<String, Item>()
                for (row in seeded) tracks.put(row.key(), row)
                val id = if (item.id.startsWith("dz-")) item.id.substring(3) else item.id
                for (row in local) {
                    if ("track" == row.type && id == row.relatedId) tracks.putIfAbsent(row.key(), row)
                }
                return ArrayList<Item>(tracks.values)
            }
            if (!item.id.startsWith("own-")) return seeded
            val result: MutableList<Item> = ArrayList<Item>(seeded)
            try {
                val added = JSONArray(preferences.getString("playlist." + item.id, "[]"))
                for (i in 0 until added.length()) result.add(Item.fromJson(added.getJSONObject(i)))
            } catch (ignored: JSONException) {
                // Keep the seeded tracks if a stored entry is unavailable.
            }
            return result
        }

        fun addPlaylistTrack(
            playlist: Item,
            track: Item,
        ): Boolean {
            if (!playlist.id.startsWith("own-") || !("track" == track.type)) return false
            synchronized(preferences) {
                for (existing in bundledChildren(playlist)!!) if (existing.key() == track.key()) return false
                try {
                    val key = "playlist." + playlist.id
                    val added = JSONArray(preferences.getString(key, "[]"))
                    added.put(track.toJson())
                    preferences.edit().putString(key, added.toString()).apply()
                    return true
                } catch (ignored: JSONException) {
                    return false
                }
            }
        }

        fun searchArtistAlbums(
            artist: Item,
            hits: MutableList<Item>,
            online: Boolean,
        ): MutableList<Item> {
            val albums: MutableMap<String, Item> = LinkedHashMap<String, Item>()
            val candidates: MutableList<Item> = ArrayList<Item>(hits)
            candidates.addAll(local)
            if (online) {
                try {
                    val path = musicRelatedPath(artist)
                    if (!path.isEmpty()) candidates.addAll(detailMusicList(deezer(path, false), artist, "album"))
                } catch (unavailable: IOException) {
                    // The exact artist's cached releases remain eligible.
                } catch (unavailable: JSONException) {
                }
            }
            val name = normalize(artist.title)
            for (item in candidates) {
                if ("album" == item.type && normalize(item.subtitle) == name) {
                    albums.putIfAbsent(normalize(item.title), item)
                    if (albums.size == 12) break
                }
            }
            return ArrayList<Item>(albums.values)
        }

        // Read the same bounded, expiring response cache as the network path; null means no response yet.
        fun cachedDetailList(
            item: Item,
            tracks: Boolean,
        ): MutableList<Item>? {
            val path = if (tracks) musicChildrenPath(item) else musicRelatedPath(item)
            if (path.isEmpty()) return null
            val hit: CachedResponse? = cache.get("deezer\n" + DEEZER + path)
            if (hit == null || System.nanoTime() / 1000000L - hit.at >= CACHE_LIFE_MS) return null
            try {
                return detailMusicList(JSONObject(hit.body), item, if (tracks) "track" else "album")
            } catch (malformed: JSONException) {
                return null
            }
        }

        @Throws(IOException::class, JSONException::class)
        fun loadChildren(
            item: Item,
            offline: MutableList<Item>?,
        ): MutableList<Item>? {
            val path = musicChildrenPath(item)
            var online: MutableList<Item> = mutableListOf<Item>()
            if (!path.isEmpty()) {
                online = detailMusicList(deezer(path, false), item, "track")
            } else if ("series" == item.type) {
                val id = numericSuffix(item.id, "kp-")
                if (!id.isEmpty()) online = episodes(item, id, configuration!!)
            }
            return if (online.isEmpty()) offline else online
        }

        fun children(item: Item): MutableList<Item>? {
            val offline: MutableList<Item>? = bundledChildren(item)
            if (personal != null) return offline
            try {
                return loadChildren(item, offline)
            } catch (unavailable: IOException) {
                return offline
            } catch (unavailable: JSONException) {
                return offline
            }
        }

        fun relatedMusicians(seed: Item): MutableList<Item> {
            val id = numericSuffix(seed.id, "dz-")
            if (!(seed.type == "artist") || id.isEmpty()) return mutableListOf<Item>()
            var artists: MutableList<Item> = mutableListOf<Item>()
            try {
                artists = musicList("/artist/" + id + "/related", "artist", null, "limit", "6")
            } catch (unavailable: IOException) {
                // Albums and tracks can still be available when the related-artists endpoint is empty.
            } catch (unavailable: JSONException) {
            }
            return Companion.mixMusicians(artists, related(seed), children(seed)!!)
        }

        @Throws(IOException::class, JSONException::class)
        fun loadRelated(item: Item): MutableList<Item> {
            val config: Configuration = configuration!!
            val musicPath = musicRelatedPath(item)
            if (!musicPath.isEmpty()) return detailMusicList(deezer(musicPath, false), item, "album")
            val kinoId = numericSuffix(item.id, "kp-")
            when (item.type) {
                "movie", "series" -> {
                    if (!kinoId.isEmpty() && !config.kino.values.isEmpty()) {
                        val detailed = kino(config, "/v1.4/movie/" + kinoId)
                        val items: MutableList<Item> =
                            map(array(detailed, "similarMovies"), RowDecoder { row: JSONObject? -> Companion.movie(row!!) })
                        val cast: MutableList<Item> =
                            map(array(detailed, "persons"), RowDecoder { row: JSONObject? -> Companion.kinoPerson(row!!) })
                        items.addAll(cast.subList(0, min(8, cast.size)))
                        return items
                    }
                }

                "book" -> {
                    if (!item.subtitle.isEmpty()) return searchBooks("inauthor:" + item.subtitle, config, LIMIT)
                }

                "person" -> {
                    val personId = numericSuffix(item.id, "person-")
                    if (!personId.isEmpty() && !config.kino.values.isEmpty()) {
                        return map(
                            array(kino(config, "/v1.4/person/" + personId), "movies"),
                            RowDecoder { row: JSONObject? -> Companion.movie(row!!) },
                        )
                    }
                    if ("Писатель" == item.subtitle) {
                        return searchBooks("inauthor:" + item.title, config, LIMIT)
                    }
                }

                else -> {}
            }
            return mutableListOf<Item>()
        }

        fun related(item: Item): MutableList<Item> {
            if (personal != null) return mutableListOf<Item>()
            try {
                return loadRelated(item)
            } catch (unavailable: IOException) {
                return mutableListOf<Item>()
            } catch (unavailable: JSONException) {
                return mutableListOf<Item>()
            }
        }

        fun preview(item: Item): String? {
            if (personal != null) return item.media
            if (item.media.startsWith("asset:") || item.media.startsWith("file:") || item.media.startsWith("content:")) {
                return item.media
            }
            if (item.id.startsWith("recording-")) {
                try {
                    for (track in musicList(
                        "/search/track",
                        "track",
                        null,
                        "q",
                        "artist:\"" + item.subtitle + "\" track:\"" + item.title + "\"",
                        "limit",
                        "10",
                    )) {
                        if (normalize(track.title) == normalize(item.title) && normalize(track.subtitle) == normalize(item.subtitle) &&
                            !track.media.isEmpty()
                        ) {
                            return track.media
                        }
                    }
                } catch (unavailable: IOException) {
                    // the source has no accessible sample
                } catch (unavailable: JSONException) {
                }
                return ""
            }
            val id = numericSuffix(item.id, "track-", "my-vibe-t")
            if (id.isEmpty()) return https(item.media)
            try {
                // Signed Deezer preview URLs expire. Fetch the track without the metadata cache.
                val signedUrl = https(deezer("/track/" + id, true).optString("preview"))
                if (!signedUrl.isEmpty()) return signedUrl
            } catch (ignored: IOException) {
                // Some regions return no preview. Preserve a fresh URL returned by search.
            } catch (ignored: JSONException) {
            }
            return https(item.media)
        }

        fun read(item: Item): String {
            if (!item.text.isEmpty()) return bindShortWords(item.text)
            val detailed: Item = if (item.description.isEmpty()) details(item) else item
            return bindShortWords(detailed.description)
        }

        @Throws(IOException::class, JSONException::class)
        private fun searchCinema(
            term: String?,
            config: Configuration,
            page: Int,
        ): SearchResults.Page {
            if (config.searchKino.values.isEmpty()) return SearchResults.Page(mutableListOf<Item>(), false)
            return poiskkinoPage(keyed(cinemaSearchUrl(term, page), config.searchKino, KINO_LIMIT, config.generation), page)
        }

        @Throws(IOException::class, JSONException::class)
        private fun searchStoreAudiobooks(
            term: String?,
            page: Int,
        ): SearchResults.Page {
            // The public Search API has no page token. Each query shares its bounded cached response across pages.
            val result =
                request(
                    "https://itunes.apple.com/search" +
                        query(
                            "term",
                            term,
                            "country",
                            "ru",
                            "media",
                            "audiobook",
                            "entity",
                            "audiobook",
                            "limit",
                            "100",
                        ),
                    "",
                    "itunes-search",
                    false,
                )
            val rows = array(result, "results")
            val items: MutableList<Item> = ArrayList<Item>()
            val end = min(rows.length(), (page + 1) * LIMIT)
            for (i in page * LIMIT..<end) {
                val row: JSONObject? = rows.optJSONObject(i)
                if (row == null) continue
                val id = row.optLong("collectionId")
                val title = value(row, "collectionName")
                if (id <= 0 || title.isEmpty()) continue
                items.add(
                    Item(
                        "itunes-audio-" + id,
                        "audiobook",
                        title,
                        value(row, "artistName"),
                        value(row, "description"),
                        https(value(row, "artworkUrl100")).replace("100x100bb", "600x600bb"),
                        https(value(row, "previewUrl")),
                        https(value(row, "collectionViewUrl")),
                    ),
                )
            }
            return SearchResults.Page(items, end < rows.length())
        }

        private fun loadCinema(config: Configuration): MutableList<Item> {
            val groups: MutableMap<String?, MutableList<Item>?> = ConcurrentHashMap<String?, MutableList<Item>?>()
            val requests: MutableList<Callable<MutableList<Item>?>?> = ArrayList<Callable<MutableList<Item>?>?>()
            if (!config.kino.values.isEmpty()) {
                for (section: Array<String?> in CinemaFeed.SECTIONS) {
                    val slug: String? = section[0]
                    requests.add(
                        Callable {
                            val items: MutableList<Item> = movieList(config, slug)
                            groups.put(slug, items)
                            items
                        },
                    )
                }
            }
            requests.add(
                Callable {
                    var items: MutableList<Item>?
                    try {
                        if (config.kino.values.isEmpty()) throw IOException("No primary provider")
                        items = movieList(config, "top250")
                    } catch (unavailable: IOException) {
                        if (config.fallback.values.isEmpty()) throw unavailable
                        items =
                            map(
                                array(
                                    fallback(
                                        config,
                                        "/api/v2.2/films/collections",
                                        "type",
                                        "TOP_250_MOVIES",
                                        "page",
                                        "1",
                                    ),
                                    "items",
                                ),
                                RowDecoder { row: JSONObject? -> Companion.movie(row!!) },
                            )
                    } catch (unavailable: JSONException) {
                        if (config.fallback.values.isEmpty()) throw unavailable
                        items =
                            map(
                                array(
                                    fallback(
                                        config,
                                        "/api/v2.2/films/collections",
                                        "type",
                                        "TOP_250_MOVIES",
                                        "page",
                                        "1",
                                    ),
                                    "items",
                                ),
                                RowDecoder { row: JSONObject? -> Companion.movie(row!!) },
                            )
                    }
                    groups.put("top", items)
                    items
                },
            )
            val fetched: MutableList<Item> = runProviders(requests, 14)
            if (!fetched.isEmpty()) {
                synchronized(this) {
                    if (configuration == config) {
                        val now = System.currentTimeMillis()
                        CinemaFeed.save(preferences, LinkedHashMap<String?, MutableList<Item>?>(groups), now)
                        cinema = CinemaFeed.compose(offlineCinema, CinemaFeed.saved(preferences, now), cinemaSeed)
                    }
                }
            }
            return fetched
        }

        @Throws(IOException::class, JSONException::class)
        private fun movieList(
            config: Configuration,
            list: String?,
        ): MutableList<Item> {
            val query: MutableList<String?> =
                ArrayList<String?>(
                    Arrays.asList<String?>(
                        "lists",
                        list,
                        "page",
                        "1",
                        "limit",
                        "30",
                        "sortField",
                        if ("top250" == list) "top250" else "votes.kp",
                        "sortType",
                        if ("top250" == list) "1" else "-1",
                    ),
                )
            for (field: String? in arrayOf<String>(
                "id",
                "name",
                "alternativeName",
                "type",
                "year",
                "poster",
                "logo",
                "backdrop",
                "shortDescription",
                "top250",
            )) {
                query.add("selectFields")
                query.add(field)
            }
            val response = kino(config, "/v1.4/movie", *query.toTypedArray<String?>())
            return map(array(response, "docs"), RowDecoder { row: JSONObject? -> Companion.movie(row!!) })
        }

        @Throws(IOException::class, JSONException::class)
        private fun episodes(
            parent: Item,
            id: String?,
            config: Configuration,
        ): MutableList<Item> {
            if (!config.kino.values.isEmpty()) {
                try {
                    val seasons =
                        array(
                            kino(
                                config,
                                "/v1.4/season",
                                "movieId",
                                id,
                                "page",
                                "1",
                                "limit",
                                "50",
                            ),
                            "docs",
                        )
                    val primary: MutableList<Item> =
                        releasedEpisodes(parent, seasons, LocalDate.now(ZoneOffset.UTC).toString())
                    if (!primary.isEmpty()) return primary
                } catch (unavailable: IOException) {
                    if (config.fallback.values.isEmpty()) throw unavailable
                } catch (unavailable: JSONException) {
                    if (config.fallback.values.isEmpty()) throw unavailable
                }
            }
            if (config.fallback.values.isEmpty()) return mutableListOf<Item>()
            val seasons = array(fallback(config, "/api/v2.2/films/" + id + "/seasons"), "items")
            return releasedEpisodes(parent, seasons, LocalDate.now(ZoneOffset.UTC).toString())
        }

        @Throws(IOException::class, JSONException::class)
        private fun musicList(
            path: String?,
            type: String,
            context: Item?,
            vararg query: String?,
        ): MutableList<Item> {
            val response = deezer(path + query(*query), false)
            return map(array(response, "data"), RowDecoder { row: JSONObject? -> Companion.music(row!!, type, context) })
        }

        @Throws(IOException::class, JSONException::class)
        private fun searchBooks(
            query: String?,
            config: Configuration,
            limit: Int,
        ): MutableList<Item> {
            val response =
                books(
                    config,
                    "/volumes",
                    "q",
                    query,
                    "langRestrict",
                    "ru",
                    "printType",
                    "books",
                    "orderBy",
                    "relevance",
                    "maxResults",
                    "" + limit,
                )
            return map(array(response, "items"), RowDecoder { row: JSONObject? -> Companion.book(row!!, true) })
        }

        @Throws(IOException::class, JSONException::class)
        fun bookVolume(item: Item): JSONObject {
            val id = volumeId(item)
            return if (id.isEmpty()) JSONObject() else books(configuration!!, "/volumes/" + id)
        }

        @Throws(IOException::class, JSONException::class)
        fun findBookEditions(query: String?): MutableList<Item> = searchBooks(query, configuration!!, 20)

        @Throws(IOException::class, JSONException::class)
        fun audioBookSearch(
            words: String,
            limit: Int,
        ): MutableList<Item> {
            if (words.isEmpty()) return mutableListOf<Item>()
            val rows =
                array(
                    deezer(
                        "/search/album" +
                            query(
                                "q",
                                words,
                                "limit",
                                limit.toString(),
                            ),
                        false,
                    ),
                    "data",
                )
            return map(
                rows,
                RowDecoder { row: JSONObject? ->
                    if (row!!.optInt("genre_id", 0) == -1 && row.optInt("nb_tracks") >= 2) {
                        Companion.music(row, "audiobook", null)
                    } else {
                        null
                    }
                },
            )
        }

        @Throws(IOException::class, JSONException::class)
        fun audioBookAlbum(item: Item): JSONObject {
            val id = numericSuffix(item.id, "dz-")
            return if (id.isEmpty()) JSONObject() else deezer("/album/" + id, false)
        }

        @Throws(IOException::class, JSONException::class)
        private fun searchPeople(query: String?): MutableList<Item> {
            val pages =
                array(
                    `object`(
                        request(
                            WIKI + "/w/api.php" +
                                query(
                                    "action",
                                    "query",
                                    "generator",
                                    "search",
                                    "gsrsearch",
                                    query,
                                    "gsrlimit",
                                    "5",
                                    "prop",
                                    "pageimages|description",
                                    "piprop",
                                    "thumbnail",
                                    "pithumbsize",
                                    "400",
                                    "format",
                                    "json",
                                    "formatversion",
                                    "2",
                                ),
                            "",
                            "wiki",
                            false,
                        ),
                        "query",
                    ),
                    "pages",
                )
            val candidates: MutableList<JSONObject> = ArrayList<JSONObject>()
            for (index in 0 until pages.length()) {
                val row: JSONObject? = pages.optJSONObject(index)
                if (row != null) candidates.add(row)
            }
            candidates.sortWith(
                Comparator.comparingInt<JSONObject?>(
                    ToIntFunction { page: JSONObject? ->
                        page!!.optInt(
                            "index",
                            Int.MAX_VALUE,
                        )
                    },
                ),
            )
            val needle = normalize(query)
            for (page in candidates) {
                val raw = value(page, "title")
                val names: Array<String?> =
                    raw
                        .split("\\s+\\(".toRegex(), limit = 2)
                        .toTypedArray()[0]
                        .split(", ".toRegex(), limit = 2)
                        .toTypedArray()
                if (names.size != 2) continue
                val name = names[1]!!.replaceFirst("(?iu) (?:\\p{L}+(?:вич|вна))$".toRegex(), "") + " " + names[0]
                val description = value(page, "description")
                val role = personRole(description)
                if (role.isEmpty() || (
                        page.optInt("index") != 1 && !normalize(name).contains(needle) &&
                            !normalize(raw).contains(
                                needle,
                            )
                    )
                ) {
                    continue
                }
                return mutableListOf<Item>(
                    Catalog.Item(
                        "wiki-" + page.optLong("pageid"),
                        "person",
                        name,
                        role,
                        description,
                        https(value(`object`(page, "thumbnail"), "source")),
                        "",
                        WIKI + "/wiki/" + encode(raw.replace(" ", "_")),
                        raw,
                        "",
                        "",
                        "",
                        0,
                        0,
                        0.8,
                    ),
                )
            }
            return mutableListOf<Item>()
        }

        private fun runProviders(
            requests: MutableList<Callable<MutableList<Item>?>?>,
            timeoutSeconds: Int,
        ): MutableList<Item> {
            val result: MutableMap<String, Item> = LinkedHashMap<String, Item>()
            try {
                val futures: MutableList<Future<MutableList<Item>?>> =
                    PROVIDERS.invokeAll<MutableList<Item>?>(requests, timeoutSeconds.toLong(), TimeUnit.SECONDS)
                for (future: Future<MutableList<Item>?> in futures) {
                    if (future.isCancelled()) continue
                    try {
                        for (item in future.get()!!) result.putIfAbsent(item.key(), item)
                    } catch (ignored: ExecutionException) {
                        // Other services can still return hits when a provider is down or rate limited.
                    }
                }
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            return ArrayList<Item>(result.values)
        }

        @Throws(IOException::class, JSONException::class)
        private fun kino(
            config: Configuration,
            path: String?,
            vararg args: String?,
        ): JSONObject = keyed(KINO + path + query(*args), config.kino, KINO_LIMIT, config.generation)

        fun hasPublicVotesKey(): Boolean = !configuration!!.fallback.values.isEmpty()

        @Throws(IOException::class, JSONException::class)
        fun publicVotePage(
            id: String,
            page: Int,
        ): JSONObject {
            if (!id.matches("[1-9][0-9]{0,9}".toRegex()) || page < 1 || page > KinopoiskProfileVotes.PAGE_LIMIT) {
                throw IOException("Некорректный запрос оценок")
            }
            val keys: MutableList<String?> = configuration!!.fallback.values
            if (keys.isEmpty()) throw IOException("Для оценок нужен свой ключ Kinopoisk Unofficial")
            val endpoint = KINO_FALLBACK + "/api/v1/kp_users/" + id + "/votes?page=" + page
            try {
                // Profile responses stay out of the shared metadata cache. Never follow a redirect with the key.
                return request(endpoint, keys.get(0)!!, "profile-votes", true, KINO_LIMIT)
            } catch (error: StatusFailure) {
                throw IOException(KinopoiskProfileVotes.statusMessage(error.status), error)
            }
        }

        @Throws(IOException::class, JSONException::class)
        private fun fallback(
            config: Configuration,
            path: String?,
            vararg args: String?,
        ): JSONObject = keyed(KINO_FALLBACK + path + query(*args), config.fallback, KINO_LIMIT, config.generation)

        @Throws(IOException::class, JSONException::class)
        private fun keyed(
            url: String,
            ring: KeyRing,
            limit: RequestWindow,
            generation: Long,
        ): JSONObject {
            return JSONObject(
                cinemaRequests.fetch(
                    url,
                    CinemaRequests.Request request@{
                        val start = ring.index()
                        for (index in start..<ring.values.size) {
                            try {
                                return@request request(url, ring.values.get(index)!!, "kino:" + generation, false, limit).toString()
                            } catch (error: StatusFailure) {
                                if (error.status != 401 && error.status != 402 && error.status != 403) throw error
                                ring.reject(index)
                            } catch (malformed: JSONException) {
                                throw IOException("Invalid cinema response", malformed)
                            }
                        }
                        throw IOException("No available Kinopoisk key")
                    },
                ),
            )
        }

        @Throws(IOException::class, JSONException::class)
        private fun deezer(
            path: String?,
            fresh: Boolean,
        ): JSONObject {
            val response = request(DEEZER + path, "", "deezer", fresh, DEEZER_LIMIT)
            if (response.has("error")) throw IOException("Deezer catalog returned an error")
            return response
        }

        @Throws(IOException::class, JSONException::class)
        private fun books(
            config: Configuration,
            path: String,
            vararg args: String?,
        ): JSONObject {
            val endpoint = BOOKS + path + query(*args)
            var attempt = 0
            while (true) {
                try {
                    return request(endpoint, config.booksKey, "books:" + config.generation, false, BOOKS_LIMIT)
                } catch (error: StatusFailure) {
                    if (attempt >= 2 || (error.status != 429 && error.status / 100 != 5)) throw error
                    pause(300L * (attempt + 1))
                }
                attempt++
            }
        }

        @Throws(IOException::class, JSONException::class)
        private fun request(
            endpoint: String,
            headerKey: String,
            cacheScope: String?,
            fresh: Boolean,
            vararg limits: RequestWindow,
        ): JSONObject {
            val cacheKey = cacheScope + "\n" + endpoint
            val now = System.nanoTime() / 1000000L
            if (!fresh) {
                val cached: CachedResponse? = cache.get(cacheKey)
                if (cached != null && now - cached.at < CACHE_LIFE_MS) return JSONObject(cached.body)
            }
            for (limit in limits) limit.beforeRequest()
            if (endpoint.startsWith(KINO + "/") || endpoint.startsWith(KINO_FALLBACK + "/")) cinemaRequests.reserve()
            val headers = LinkedHashMap<String, String>()
            headers.put("Accept", "application/json")
            headers.put("Accept-Language", if (endpoint.startsWith(DEEZER)) "en" else "ru")
            headers.put("User-Agent", "YapsAndroid/1.0 (vibeorgcodex/android-yaps-port)")
            if (!headerKey.isEmpty()) {
                headers.put(
                    if (endpoint.startsWith(BOOKS + "/")) "X-Goog-Api-Key" else "X-API-KEY",
                    headerKey,
                )
            }
            val body = transport.fetch(endpoint, headers)
            val parsed = JSONObject(body)
            if (endpoint.startsWith(KINO_SEARCH + "?")) parsed.getJSONArray("docs")
            if (!fresh && !parsed.has("error")) cache.put(cacheKey, CachedResponse(body, now))
            return parsed
        }

        fun interface Transport {
            @Throws(IOException::class)
            fun fetch(
                endpoint: String,
                headers: Map<String, String>,
            ): String
        }

        fun cachedWatchable(item: Item): Boolean = availabilityStamp(item.id) > 0

        private fun availabilityStamp(id: String?): Long {
            val stamp = preferences.getLong("kp.watchability." + id, 0)
            return if (System.currentTimeMillis() - abs(stamp) < TimeUnit.DAYS.toMillis(1)) stamp else 0
        }

        /** The search response often omits watchability. Fetch just id and platforms in one batch. */
        fun loadMovieAvailability(
            movies: MutableList<Item>,
            changed: Runnable,
        ) {
            val config: Configuration = configuration!!
            if (config.kino.values.isEmpty()) return
            val ids: MutableList<String?> = ArrayList<String?>()
            for (item in movies) {
                if (!("movie" == item.type || "series" == item.type) || item.watchableOnKino) continue
                val id = numericSuffix(item.id, "kp-")
                if (!id.isEmpty() && availabilityStamp(item.id) == 0L && pendingAvailability.add(id)) ids.add(id)
                if (ids.size >= 250) break
            }
            if (ids.isEmpty()) return
            PROVIDERS.execute(
                Runnable {
                    try {
                        val args: MutableList<String?> =
                            ArrayList<String?>(
                                Arrays.asList<String?>(
                                    "limit",
                                    ids.size.toString(),
                                    "selectFields",
                                    "id",
                                    "selectFields",
                                    "watchability",
                                ),
                            )
                        for (id: String? in ids) {
                            args.add("id")
                            args.add(id)
                        }
                        val docs = array(kino(config, "/v1.4/movie", *args.toTypedArray<String?>()), "docs")
                        val save: SharedPreferences.Editor = preferences.edit()
                        val now = System.currentTimeMillis()
                        var any = false
                        for (i in 0 until docs.length()) {
                            val row: JSONObject? = docs.optJSONObject(i)
                            if (row == null || !ids.contains(value(row, "id"))) continue
                            val available = kinopoiskAvailable(row)
                            save.putLong("kp.watchability.kp-" + value(row, "id"), if (available) now else -now)
                            any = any or available
                        }
                        save.apply()
                        if (any) changed.run()
                    } catch (ignored: IOException) {
                        // Plain title rows remain usable without a current platform answer.
                    } catch (ignored: JSONException) {
                    } finally {
                        pendingAvailability.removeAll(ids)
                    }
                },
            )
        }

        private fun interface RowDecoder {
            fun decode(row: JSONObject?): Item?
        }

        private class NumberedEpisode(
            val season: Int,
            val number: Int,
            val item: Item?,
        )

        class StatusFailure(
            @JvmField val status: Int,
        ) : IOException("Catalog HTTP " + status)

        private class CachedResponse(
            val body: String,
            val at: Long,
        )

        private class Configuration(
            keys: Keys,
            demoSearchToken: String,
            bundledBooksKey: String,
            generation: Long,
        ) {
            val keys: Keys?
            val kino: KeyRing
            val searchKino: KeyRing
            val fallback: KeyRing
            val booksKey: String
            val generation: Long

            init {
                this.keys = keys
                this.kino = KeyRing(keys.kinopoisk)
                this.searchKino = if (kino.values.isEmpty()) KeyRing(demoSearchToken) else kino
                this.fallback = KeyRing(keys.kinopoiskUnofficial)
                this.booksKey = if (keys.googleBooks.isEmpty()) bundledBooksKey else keys.googleBooks
                this.generation = generation
            }

            fun hasCinema(): Boolean = !kino.values.isEmpty() || !fallback.values.isEmpty()
        }

        private class KeyRing(
            input: String,
        ) {
            val values: MutableList<String?>
            private var active = 0

            init {
                val unique: MutableSet<String> = LinkedHashSet<String>()
                for (entry: String in input.split("[,;\\s]+".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()) {
                    if (!entry.isEmpty()) unique.add(entry)
                }
                values = ArrayList<String?>(unique)
            }

            @Synchronized
            fun index(): Int = active

            @Synchronized
            fun reject(index: Int) {
                active = max(active, index + 1)
            }
        }

        private class RequestWindow(
            private val quota: Int,
            private val windowMs: Long,
        ) {
            private val calls: Deque<Long?> = ArrayDeque<Long?>()

            @Throws(IOException::class)
            fun beforeRequest() {
                while (true) {
                    val wait: Long
                    synchronized(calls) {
                        val now = System.nanoTime() / 1000000L
                        while (!calls.isEmpty() && now - calls.peekFirst()!! >= windowMs) calls.removeFirst()
                        if (calls.size < quota) {
                            calls.addLast(now)
                            return
                        }
                        wait = windowMs - (now - calls.peekFirst()!!)
                    }
                    pause(wait)
                }
            }
        }

        companion object {
            private const val KINO = "https://api.poiskkino.dev"
            private val KINO_SEARCH = KINO + "/v1.4/movie/search"
            private const val KINO_FALLBACK = "https://kinopoiskapiunofficial.tech"
            private const val DEEZER = "https://api.deezer.com"
            private const val BOOKS = "https://www.googleapis.com/books/v1"
            private const val WIKI = "https://ru.wikipedia.org"
            private const val LIMIT = 10
            private val RESPONSE_LIMIT = 768 * 1024
            private val CACHE_LIFE_MS = TimeUnit.MINUTES.toMillis(30)
            private val MARKS: Pattern = Pattern.compile("\\p{M}+")
            private val NON_WORD: Pattern = Pattern.compile("[^\\p{L}\\p{N}]+")
            private val ONE_LETTER: Pattern = Pattern.compile("(?iu)(?<![\\p{L}])([\\p{L}]) (?=\\p{L})")
            private val SEARCH_PROVIDERS: ExecutorService = Executors.newFixedThreadPool(6)
            private val SEARCH_ORDER =
                intArrayOf(
                    SearchResults.TRACK,
                    SearchResults.CINEMA,
                    SearchResults.BOOKS,
                    SearchResults.ALBUM,
                    SearchResults.ARTIST,
                    SearchResults.AUDIOBOOKS,
                    SearchResults.PLAYLIST,
                    SearchResults.PEOPLE,
                )
            private val PROVIDERS: ExecutorService = Executors.newFixedThreadPool(6)
            private val KINO_LIMIT = RequestWindow(5, 1000)
            private val DEEZER_LIMIT = RequestWindow(50, 5000)
            private val BOOKS_LIMIT = RequestWindow(1, 1000)

            private fun musicChildrenPath(item: Item): String {
                val id = numericSuffix(item.id, "dz-", "playlist-")
                if (id.isEmpty()) return ""
                when (item.type) {
                    "album", "audiobook" -> return "/album/" + id + "/tracks" + query("limit", "100")
                    "playlist" -> return "/playlist/" + id + "/tracks" + query("limit", "100")
                    "artist" -> return "/artist/" + id + "/top" + query("limit", "15")
                    else -> return ""
                }
            }

            @JvmStatic
            fun requestsTracks(item: Item): Boolean = !musicChildrenPath(item).isEmpty()

            private fun musicRelatedPath(item: Item): String {
                val artist =
                    if ("album" == item.type) {
                        item.relatedId
                    } else {
                        if ("artist" == item.type) {
                            numericSuffix(item.id, "dz-")
                        } else {
                            ""
                        }
                    }
                if (!artist.matches("[0-9]+".toRegex())) return ""
                return "/artist/" + artist + "/albums" + query("limit", if ("album" == item.type) "12" else "15")
            }

            @JvmStatic
            fun requestsMusicShelves(item: Item): Boolean = !musicRelatedPath(item).isEmpty()

            private fun detailMusicList(
                data: JSONObject,
                parent: Item?,
                type: String,
            ): MutableList<Item> = map(array(data, "data"), RowDecoder { row: JSONObject? -> Companion.music(row!!, type, parent) })

            @JvmStatic
            fun mixMusicians(
                artists: MutableList<Item>,
                albums: MutableList<Item>,
                tracks: MutableList<Item>,
            ): MutableList<Item> {
                val result: MutableList<Item> = ArrayList<Item>()
                val seen: MutableSet<String?> = HashSet<String?>()
                val feeds: MutableList<MutableList<Item>?> = Arrays.asList<MutableList<Item>?>(artists, albums, tracks)
                val types: Array<String?> = arrayOf<String?>("artist", "album", "track")
                val largest = max(artists.size, max(albums.size, tracks.size))
                var i = 0
                while (i < largest && result.size < 9) {
                    var j = 0
                    while (j < feeds.size && result.size < 9) {
                        if (i >= feeds.get(j)!!.size) {
                            j++
                            continue
                        }
                        val item: Item = feeds.get(j)!!.get(i)
                        if (types[j] == item.type && seen.add(item.key())) result.add(item)
                        j++
                    }
                    i++
                }
                return result
            }

            @JvmStatic
            fun cinemaSearchUrl(
                term: String?,
                page: Int,
            ): String = KINO_SEARCH + query("query", term, "page", "" + (page + 1), "limit", "" + LIMIT)

            @Throws(JSONException::class)
            @JvmStatic
            fun poiskkinoPage(
                response: JSONObject,
                page: Int,
            ): SearchResults.Page {
                val titles = response.getJSONArray("docs")
                return SearchResults.Page(
                    map(titles, RowDecoder { row: JSONObject? -> Companion.movie(row!!) }),
                    page + 1 < response.optInt("pages", 1),
                )
            }

            @Throws(JSONException::class)
            @JvmStatic
            fun googleBooksPage(
                response: JSONObject,
                page: Int,
            ): SearchResults.Page {
                var items: JSONArray? = response.optJSONArray("items")
                val total = response.getInt("totalItems")
                if (items == null && total != 0) throw JSONException("Invalid Google Books volumes")
                if (items == null) items = JSONArray()
                return SearchResults.Page(
                    map(items, RowDecoder { row: JSONObject? -> Companion.book(row!!, false) }),
                    items.length() == LIMIT && (page + 1) * LIMIT < total,
                )
            }

            @JvmStatic
            fun releasedEpisodes(
                parent: Item,
                seasons: JSONArray,
                today: String,
            ): MutableList<Item> {
                val released: MutableList<NumberedEpisode> = ArrayList<NumberedEpisode>()
                for (seasonIndex in 0 until seasons.length()) {
                    val season: JSONObject? = seasons.optJSONObject(seasonIndex)
                    if (season == null || season.optInt("number") <= 0) continue
                    val seasonNumber = season.optInt("number")
                    val rows = array(season, "episodes")
                    for (episodeIndex in 0 until rows.length()) {
                        val episode: JSONObject? = rows.optJSONObject(episodeIndex)
                        if (episode == null) continue
                        val episodeNumber = episode.optInt("number", episode.optInt("episodeNumber"))
                        val airDate = first(value(episode, "airDate"), value(episode, "releaseDate"))
                        if (episodeNumber <= 0 || airDate.length < 10 || airDate.substring(0, 10).compareTo(today) > 0) {
                            continue
                        }
                        var title =
                            first(
                                value(episode, "name"),
                                value(episode, "nameRu"),
                                value(episode, "enName"),
                                value(episode, "nameEn"),
                            )
                        if (title.isEmpty() || title.matches("(?i)^Episode\\s*#?\\s*\\d.*".toRegex())) {
                            title =
                                "Серия " + episodeNumber
                        }
                        val item: Item =
                            Catalog.Item(
                                parent.id + "-s" + seasonNumber + "e" + episodeNumber,
                                "episode",
                                title,
                                "Сезон " + seasonNumber + ", серия " + episodeNumber,
                                first(value(episode, "description"), value(episode, "synopsis")),
                                first(image(`object`(episode, "still")), parent.image),
                                "",
                                parent.url,
                                "",
                                "",
                                "",
                                "",
                                max(0, episode.optInt("duration")) * 60,
                                0,
                                0.0,
                            )
                        released.add(NumberedEpisode(seasonNumber, episodeNumber, item))
                    }
                }
                released.sortWith(
                    Comparator
                        .comparingInt<NumberedEpisode?>(ToIntFunction { entry: NumberedEpisode? -> entry!!.season })
                        .thenComparingInt(ToIntFunction { entry: NumberedEpisode? -> entry!!.number }),
                )
                val items: MutableList<Item> = ArrayList<Item>()
                for (episode: NumberedEpisode in released) items.add(episode.item!!)
                return items
            }

            @Throws(IOException::class)
            private fun fetchWithURLConnection(
                endpoint: String,
                headers: Map<String, String>,
            ): String {
                val connection: HttpURLConnection = URL(endpoint).openConnection() as HttpURLConnection
                try {
                    connection.setInstanceFollowRedirects(false)
                    connection.setUseCaches(false)
                    connection.setConnectTimeout(4000)
                    connection.setReadTimeout(4500)
                    headers.forEach { (key: String?, value: String?) -> connection.setRequestProperty(key, value) }
                    val status = connection.getResponseCode()
                    if (status / 100 != 2) throw StatusFailure(status)
                    connection.getInputStream().use { stream ->
                        return readAll(stream)
                    }
                } finally {
                    connection.disconnect()
                }
            }

            @JvmStatic
            fun movie(row: JSONObject): Item? {
                val id = first(value(row, "id"), value(row, "filmId"), value(row, "kinopoiskId"))
                val title =
                    first(
                        value(row, "name"),
                        value(row, "nameRu"),
                        value(row, "alternativeName"),
                        value(row, "nameOriginal"),
                        value(row, "nameEn"),
                    )
                if (!id.matches("[0-9]+".toRegex()) || title.isEmpty()) return null
                val type = value(row, "type")
                val series =
                    row.optBoolean("isSeries") || type.equals("TV_SERIES", ignoreCase = true) ||
                        type.equals("MINI_SERIES", ignoreCase = true) || type.equals("tv-series", ignoreCase = true) ||
                        type.equals("animated-series", ignoreCase = true)
                val kind = if (series) "series" else "movie"
                val year = value(row, "year")
                val poster =
                    first(
                        image(`object`(row, "poster")),
                        https(value(row, "posterUrl")),
                        https(value(row, "posterUrlPreview")),
                    )
                val url = "https://www.kinopoisk.ru/" + (if (series) "series" else "film") + "/" + id + "/"
                val trailers = array(`object`(row, "videos"), "trailers")
                var media = ""
                for (index in 0 until trailers.length()) {
                    val trailer: JSONObject? = trailers.optJSONObject(index)
                    if (trailer == null) continue
                    val candidate = https(value(trailer, "url"))
                    if (directVideo(candidate)) {
                        media = candidate
                        break
                    }
                }
                var length = row.optInt(if (series) "seriesLength" else "movieLength")
                if (length <= 0) length = row.optInt("filmLength")
                val rating = `object`(row, "rating").optDouble("kp", row.optDouble("ratingKinopoisk", 0.0))
                val rank = if (row.optInt("top250", 0) > 0) 1.0 else (rating - 5) / 4
                return Catalog.Item(
                    "kp-" + id,
                    kind,
                    title,
                    year,
                    first(value(row, "shortDescription"), value(row, "description")),
                    poster,
                    media,
                    url,
                    first(value(row, "alternativeName"), value(row, "nameOriginal"), value(row, "nameEn")),
                    "",
                    "",
                    "",
                    max(0, length) * 60,
                    0,
                    rank,
                    "",
                    "",
                    "",
                    kinopoiskAvailable(row),
                    https(value(`object`(row, "logo"), "url")),
                    first(
                        https(value(`object`(row, "backdrop"), "url")),
                        https(
                            value(row, "coverUrl"),
                        ),
                    ),
                )
            }

            private fun kinopoiskAvailable(row: JSONObject): Boolean {
                val providers = array(`object`(row, "watchability"), "items")
                for (i in 0 until providers.length()) {
                    val provider: JSONObject? = providers.optJSONObject(i)
                    if (provider == null) continue
                    val name = normalize(value(provider, "name"))
                    if ("kinopoisk hd" == name || "кинопоиск hd" == name || "кинопоиск" == name) return true
                }
                return false
            }

            @JvmStatic
            fun music(
                row: JSONObject,
                type: String,
                context: Item?,
            ): Item? {
                val id = value(row, "id")
                val title = first(value(row, "title"), value(row, "name"))
                if (!id.matches("[0-9]+".toRegex()) || title.isEmpty()) return null
                val artist = `object`(row, "artist")
                val album = `object`(row, "album")
                val author = `object`(row, "creator")
                var image =
                    first(
                        https(value(row, "cover_big")),
                        https(value(row, "picture_big")),
                        https(value(album, "cover_big")),
                        https(value(row, "cover_medium")),
                        https(value(row, "picture_medium")),
                        https(value(album, "cover_medium")),
                        https(value(row, "cover")),
                        https(value(row, "picture")),
                        https(value(album, "cover")),
                    )
                var subtitle = ""
                var details = value(row, "description")
                var relation = ""
                var prefix = "dz-"
                var rank = 0.0
                if (type == "track") {
                    subtitle = value(artist, "name")
                    relation = value(album, "id")
                    prefix = "track-"
                    rank = row.optDouble("rank", 0.0) / 800000
                } else if (type == "album" || type == "audiobook") {
                    subtitle = value(artist, "name")
                    relation = value(artist, "id")
                    val date = value(row, "release_date")
                    if (date.length >= 4) details = first(details, date.substring(0, 4))
                } else if (type == "artist") {
                    rank = log10(max(0.0, row.optDouble("nb_fan", 0.0)) + 1) / 7
                } else if (type == "playlist") {
                    prefix = "playlist-"
                    subtitle = value(author, "name")
                    val count = row.optInt("nb_tracks")
                    if (count > 0) details = first(details, "Треков: " + count)
                }
                var artistId = value(artist, "id")
                var portrait =
                    first(
                        https(value(artist, "picture_medium")),
                        https(value(artist, "picture_big")),
                        https(value(artist, "picture")),
                    )
                if (context != null) {
                    if (context.type == "album" || context.type == "audiobook") {
                        if (relation.isEmpty()) relation = numericSuffix(context.id, "dz-")
                        subtitle = first(subtitle, context.subtitle)
                        image = first(image, context.image)
                        if (subtitle.equals(context.subtitle, ignoreCase = true)) {
                            artistId = first(artistId, context.artistId, context.relatedId)
                            portrait = first(portrait, context.artistImage)
                        }
                    } else if (context.type == "artist") {
                        subtitle = first(subtitle, context.title)
                        if (subtitle.equals(context.title, ignoreCase = true)) {
                            artistId = first(artistId, numericSuffix(context.id, "dz-"))
                            portrait = first(portrait, context.image)
                        }
                        if (type == "album" && relation.isEmpty()) relation = artistId
                    }
                }
                val resource = if (type == "audiobook") "album" else type
                return Catalog.Item(
                    prefix + id,
                    type,
                    title,
                    subtitle,
                    details,
                    image,
                    https(value(row, "preview")),
                    first(https(value(row, "link")), "https://www.deezer.com/" + resource + "/" + id),
                    "",
                    relation,
                    "",
                    "",
                    row.optInt("duration"),
                    0,
                    rank,
                    artistId,
                    portrait,
                    first(value(album, "title"), if (context != null && "album" == context.type) context.title else ""),
                    false,
                )
            }

            @JvmStatic
            fun kinoPerson(row: JSONObject): Item? {
                val id = value(row, "id")
                val title = first(value(row, "name"), value(row, "enName"))
                if (!id.matches("[0-9]+".toRegex()) || title.isEmpty()) return null
                return Catalog.Item(
                    "person-" + id,
                    "person",
                    title,
                    first(value(row, "profession"), value(row, "description"), "Кино"),
                    value(row, "birthPlace"),
                    https(value(row, "photo")),
                    "",
                    "https://www.kinopoisk.ru/name/" + id + "/",
                    value(row, "enName"),
                    "",
                    "",
                    "",
                    0,
                    0,
                    0.8,
                )
            }

            private fun book(
                row: JSONObject,
                requireCover: Boolean,
            ): Item? {
                val id = value(row, "id")
                val info = `object`(row, "volumeInfo")
                val title = value(info, "title")
                if (!id.matches("[a-zA-Z0-9_-]+".toRegex()) || title.isEmpty()) return null
                val links = `object`(info, "imageLinks")
                val reading = `object`(info, "readingModes")
                val hasCover = reading.optBoolean("image") || links.length() > 0
                if (requireCover && !hasCover) return null
                val image =
                    if (hasCover) {
                        "https://books.google.com/books/content?id=" + id + "&printsec=frontcover&img=1&zoom=3&source=gbs_api"
                    } else {
                        ""
                    }
                val authors = array(info, "authors")
                val names: MutableList<String?> = ArrayList<String?>()
                for (i in 0 until authors.length()) {
                    val author = authors.optString(i)
                    if (!author.isEmpty()) names.add(author)
                }
                val html = first(value(info, "description"), value(`object`(row, "searchInfo"), "textSnippet"))
                val description: String =
                    if (html.isEmpty()) {
                        ""
                    } else {
                        Html
                            .fromHtml(html, Html.FROM_HTML_MODE_COMPACT)
                            .toString()
                            .trim { it <= ' ' }
                    }
                val rating = info.optDouble("averageRating", 0.0)
                val url = first(https(value(info, "infoLink")), "https://books.google.com/books?id=" + id)
                return Catalog.Item(
                    "gb-" + id,
                    "book",
                    title,
                    names.joinToString(", "),
                    description,
                    image,
                    "",
                    url,
                    value(info, "subtitle"),
                    "",
                    "",
                    "",
                    0,
                    0,
                    rating / 5,
                )
            }

            @JvmStatic
            fun merge(
                original: Item,
                detailed: Item,
            ): Item =
                Catalog.Item(
                    original.id,
                    original.type,
                    first(detailed.title, original.title),
                    first(detailed.subtitle, original.subtitle),
                    first(detailed.description, original.description),
                    first(detailed.image, original.image),
                    first(original.media, detailed.media),
                    first(detailed.url, original.url),
                    first(detailed.altTitle, original.altTitle),
                    first(detailed.relatedId, original.relatedId),
                    original.source,
                    original.text,
                    if (detailed.duration > 0) detailed.duration else original.duration,
                    original.position,
                    max(original.authority, detailed.authority),
                    first(detailed.artistId, original.artistId),
                    first(detailed.artistImage, original.artistImage),
                    first(detailed.albumTitle, original.albumTitle),
                    original.watchableOnKino || detailed.watchableOnKino,
                    first(detailed.cinemaLogo, original.cinemaLogo),
                    first(detailed.cinemaBackdrop, original.cinemaBackdrop),
                )

            private fun personRole(description: String?): String {
                val text = normalize(description)
                var winner = Int.MAX_VALUE
                var role = ""
                val roles: Array<Array<String>> =
                    arrayOf(
                        arrayOf("Режиссёр", "режиссер"),
                        arrayOf("Актёр", "актер"),
                        arrayOf("Актриса", "актриса"),
                        arrayOf(
                            "Писатель",
                            "писател",
                            "поэт",
                            "прозаик",
                            "драматург",
                            "литератор",
                            "публицист",
                            "эссеист",
                            "философ",
                            "антрополог",
                            "историк",
                            "социолог",
                        ),
                    )
                for (candidate: Array<String> in roles) {
                    for (marker in 1..<candidate.size) {
                        val start = text.indexOf(candidate[marker])
                        if (start >= 0 && start < winner) {
                            winner = start
                            role = candidate[0]
                        }
                    }
                }
                return role
            }

            private fun directVideo(url: String): Boolean {
                val path = url.split("[?#]".toRegex(), limit = 2).toTypedArray()[0].lowercase()
                return path.endsWith(".mp4") || path.endsWith(".m3u8") || path.endsWith(".webm")
            }

            private fun image(`object`: JSONObject): String = first(https(value(`object`, "previewUrl")), https(value(`object`, "url")))

            private fun volumeId(item: Item): String {
                if (!item.id.startsWith("gb-")) return ""
                val id = item.id.substring(if (item.id.startsWith("gb-r-")) 5 else 3)
                return if (id.matches("[a-zA-Z0-9_-]+".toRegex())) id else ""
            }

            private fun numericSuffix(
                raw: String,
                vararg prefixes: String,
            ): String {
                for (prefix: String in prefixes) {
                    if (!raw.startsWith(prefix)) continue
                    val rest = raw.substring(prefix.length)
                    if (rest.matches("[0-9]+".toRegex())) return rest
                }
                return ""
            }

            private fun resolve(
                keys: JSONArray,
                index: MutableMap<String, Item>,
            ): MutableList<Item> {
                val items: MutableList<Item> = ArrayList<Item>()
                for (row in 0 until keys.length()) {
                    val item: Item? = index.get(keys.optString(row))
                    if (item != null) items.add(item)
                }
                return Collections.unmodifiableList<Item>(items)
            }

            private fun map(
                rows: JSONArray,
                decoder: RowDecoder,
            ): MutableList<Item> {
                val items: MutableList<Item> = ArrayList<Item>()
                val seen: MutableSet<String?> = LinkedHashSet<String?>()
                for (i in 0 until rows.length()) {
                    val row: JSONObject? = rows.optJSONObject(i)
                    if (row == null) continue
                    val item: Item? = decoder.decode(row)
                    if (item != null && seen.add(item.key())) items.add(item)
                }
                return items
            }

            private fun `object`(
                parent: JSONObject,
                name: String?,
            ): JSONObject {
                val value: JSONObject? = parent.optJSONObject(name)
                return if (value == null) JSONObject() else value
            }

            private fun array(
                parent: JSONObject,
                name: String?,
            ): JSONArray {
                val value: JSONArray? = parent.optJSONArray(name)
                return if (value == null) JSONArray() else value
            }

            private fun value(
                `object`: JSONObject,
                name: String?,
            ): String = if (`object`.isNull(name)) "" else clean(`object`.optString(name))

            private fun https(raw: String): String {
                if (raw.startsWith("http://")) return "https://" + raw.substring(7)
                return if (raw.startsWith("https://")) raw else ""
            }

            private fun query(vararg args: String?): String {
                val url: StringBuilder = StringBuilder()
                var i = 0
                while (i < args.size) {
                    url
                        .append(if (i == 0) '?' else '&')
                        .append(Companion.encode(args[i]!!))
                        .append('=')
                        .append(Companion.encode(args[i + 1]!!))
                    i += 2
                }
                return url.toString()
            }

            private fun encode(raw: String): String {
                try {
                    return URLEncoder.encode(raw, "UTF-8").replace("+", "%20")
                } catch (impossible: UnsupportedEncodingException) {
                    throw IllegalStateException(impossible)
                }
            }

            private fun first(vararg values: String): String {
                for (value: String in values) if (!value.isEmpty()) return value
                return ""
            }

            private fun clean(raw: String?): String = if (raw == null) "" else raw.trim { it <= ' ' }

            @JvmStatic
            fun normalize(raw: String?): String {
                var normalized = Normalizer.normalize(clean(raw).lowercase(), Normalizer.Form.NFD)
                normalized = MARKS.matcher(normalized).replaceAll("")
                return NON_WORD.matcher(normalized).replaceAll(" ").trim { it <= ' ' }
            }

            @JvmStatic
            fun bindShortWords(raw: String): String = ONE_LETTER.matcher(raw).replaceAll("$1\u00a0")

            @Throws(IOException::class)
            @JvmStatic
            fun readAll(stream: InputStream): String {
                val buffer: ByteArrayOutputStream = ByteArrayOutputStream()
                val chunk: ByteArray = ByteArray(8192)
                var count: Int
                while ((stream.read(chunk).also { count = it }) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw IOException("Catalog request interrupted")
                    if (buffer.size() + count > RESPONSE_LIMIT) throw IOException("Catalog response too large")
                    buffer.write(chunk, 0, count)
                }
                return String(buffer.toByteArray(), StandardCharsets.UTF_8)
            }

            @Throws(IOException::class)
            private fun pause(milliseconds: Long) {
                try {
                    Thread.sleep(milliseconds)
                } catch (stopped: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Catalog request interrupted", stopped)
                }
            }
        }
    }
