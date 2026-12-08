package org.vibeorg.yaps

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.vibeorg.yaps.Catalog.Shelf
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.ArrayList
import java.util.Collections
import java.util.LinkedHashMap
import java.util.regex.Matcher

/** Public discovery data is shared across profiles. It never reads or writes a user's library.  */
internal class DiscoveryCatalog(
    private val cache: SharedPreferences,
    films: JSONArray,
    open: JSONArray,
    index: MutableMap<String, Catalog.Item>,
) {
    internal fun interface Fetch {
        @Throws(IOException::class, JSONException::class)
        fun get(url: String?): JSONObject?
    }

    @JvmField var publicBooks: PublicBookShowcase? = null
    private val bundledRows: MutableMap<Int?, MutableList<Shelf>?> =
        LinkedHashMap<Int?, MutableList<Shelf>?>()
    private val savedRows: MutableMap<Int?, MutableList<Shelf>?> =
        LinkedHashMap<Int?, MutableList<Shelf>?>()
    private val bundledViews: MutableMap<Int?, MutableList<Shelf>?> =
        LinkedHashMap<Int?, MutableList<Shelf>?>()
    private val publishedViews: MutableMap<Int?, MutableList<Shelf>?> =
        LinkedHashMap<Int?, MutableList<Shelf>?>()
    private val editorial = arrayOfNulls<Shelf>(4)
    private val saved = arrayOfNulls<Shelf>(4)
    private val fetched = LongArray(4)
    private val familyFilms: MutableMap<String, Catalog.Item> =
        LinkedHashMap<String, Catalog.Item>()
    private val bookArticles: MutableMap<String, Catalog.Item> =
        LinkedHashMap<String, Catalog.Item>()

    init {
        val movies: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        val tracks: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        val books: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (i: Int in 0..<films.length()) {
            val film: Catalog.Item = Catalog.Item.fromJson(films.getJSONObject(i))
            movies.add(film)
            familyFilms.put(film.id, film)
            index.putIfAbsent(film.key(), film)
        }
        for (i: Int in 0..<open.length()) {
            val entry: JSONObject = open.getJSONObject(i)
            val item: Catalog.Item = Catalog.Item.fromJson(entry)
            index.putIfAbsent(item.key(), item)
            if (item.type == "track" && item.duration >= 30 && item.media.startsWith("asset:///")) tracks.add(item)
            if (item.type == "book") {
                books.add(item)
                var article: String = entry.optString("wikiArticle")
                if (article.isEmpty() && item.subtitle == "Лев Толстой") article = item.title + " (Толстой)"
                if (!article.isEmpty()) bookArticles.put(article.replace(' ', '_'), item)
            }
        }
        editorial[1] =
            Shelf(
                "Музыка для знакомства",
                "Редакционная подборка · открытые записи",
                if (tracks.isEmpty()) "" else tracks.get(0).url,
                false,
                tracks,
            )
        editorial[2] =
            Shelf(
                "Кино для всей семьи",
                "Редакционная подборка · Кинопоиск",
                DiscoveryCatalog.KINO_CHART,
                false,
                movies,
            )
        editorial[3] =
            Shelf(
                "Открытая библиотека",
                "Редакционная подборка · полные тексты",
                if (books.isEmpty()) "" else books.get(0).source,
                false,
                books,
            )
        for (tab: Int in 1..3) restore(tab)
    }

    @Throws(JSONException::class)
    fun configureShelves(
        rows: JSONArray,
        articles: JSONObject,
        titles: MutableMap<String, Catalog.Item>,
    ) {
        for (i: Int in 0..<rows.length()) {
            val row: JSONObject = rows.getJSONObject(i)
            val tab: Int = row.getInt("tab")
            val keys: JSONArray = row.getJSONArray("items")
            val items: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            for (n: Int in 0..<keys.length()) {
                val item: Catalog.Item? = titles.get(keys.getString(n))
                if (item == null) throw JSONException("Missing shelf item " + keys.getString(n))
                items.add(item)
            }
            val shelf: Shelf =
                Shelf(
                    row.getString("title"),
                    "Редакционная подборка",
                    row.getString("source"),
                    false,
                    items,
                )
            if (row.optBoolean("featured")) {
                editorial[tab] = shelf
            } else {
                bundledRows.computeIfAbsent(tab) { ignored: Int? -> ArrayList<Shelf>() }!!.add(shelf)
            }
        }
        bundledViews.clear()
        publishedViews.clear()
        bookArticles.clear()
        val keys: MutableIterator<String> = articles.keys()
        while (keys.hasNext()) {
            val article: String = keys.next()
            val book: Catalog.Item? = titles.get(articles.getString(article))
            if (book == null) throw JSONException("Missing edition for article " + article)
            bookArticles.put(article, book)
        }
    }

    private fun restore(tab: Int) {
        try {
            val snapshot: JSONObject = JSONObject(cache.getString("shelf_" + tab, "{}"))
            val time: Long = snapshot.getLong("fetched")
            val age: Long = java.lang.System.currentTimeMillis() - time
            if (age < 0 || age >= DiscoveryCatalog.EXPIRES_AFTER) return
            val restored: MutableList<Shelf> = ArrayList<Shelf>()
            val source: String = snapshot.getString("source")
            val url: String = snapshot.getString("url")
            DiscoveryCatalog.restoreRow(tab, snapshot, source, url, restored)
            val rows: JSONArray? = snapshot.optJSONArray("more")
            var i: Int = 0
            while (rows != null && i < kotlin.math.min(rows.length(), PublicStorefront.SHELVES - 1)) {
                val row: JSONObject? = rows.optJSONObject(i)
                if (row != null) DiscoveryCatalog.restoreRow(tab, row, source, url, restored)
                i++
            }
            if (restored.isEmpty()) return
            saved[tab] = restored.removeAt(0)
            if (!restored.isEmpty()) savedRows.put(tab, restored)
            fetched[tab] = time
        } catch (invalid: JSONException) {
            // Start with the bundled editorial selection.
        } catch (invalid: java.lang.ClassCastException) {
        }
    }

    @Synchronized
    fun shelf(tab: Int): Shelf? {
        val shelves: MutableList<Shelf> = rows(tab, false)
        return if (shelves.isEmpty()) {
            Shelf(
                "",
                "",
                "",
                false,
                mutableListOf<Catalog.Item>(),
            )
        } else {
            shelves.get(0)
        }
    }

    @Synchronized
    fun rows(tab: Int): MutableList<Shelf> = rows(tab, false)

    @Synchronized
    fun rows(
        tab: Int,
        narration: Boolean,
    ): MutableList<Shelf> {
        if (tab < 1 || tab > 3 || (narration && tab != 3)) return mutableListOf<Shelf>()
        val age: Long = java.lang.System.currentTimeMillis() - fetched[tab]
        val current: Boolean = age >= 0 && age < DiscoveryCatalog.EXPIRES_AFTER && saved[tab] != null
        val key: Int = if (narration) 4 else tab
        val cache: MutableMap<Int?, MutableList<Shelf>?> =
            if (current) publishedViews else bundledViews
        var ready: MutableList<Shelf>? = cache.get(key)
        if (ready != null) return ready
        val bundled: MutableList<Shelf> = ArrayList<Shelf>()
        editorial[tab]?.let(bundled::add)
        bundled.addAll(bundledRows.getOrDefault(tab, mutableListOf<Shelf>())!!)
        val published: MutableList<Shelf> = ArrayList<Shelf>()
        if (current) {
            saved[tab]?.let(published::add)
            published.addAll(savedRows.getOrDefault(tab, mutableListOf<Shelf>())!!)
        }
        ready = DiscoveryShelves.compose(tab, narration, published, bundled)
        if (tab == 3 && publicBooks != null) {
            val exact: MutableList<Shelf> = publicBooks!!.rows(narration, true)
            if (!exact.isEmpty()) {
                val all: MutableList<Shelf> = ArrayList<Shelf>(exact)
                all.addAll(ready)
                ready = Collections.unmodifiableList<Shelf>(all)
            }
        }
        cache.put(key, ready)
        return ready
    }

    @Synchronized
    fun needsRefresh(tab: Int): Boolean {
        if (tab < 1 || tab > 3) return false
        val age: Long = java.lang.System.currentTimeMillis() - fetched[tab]
        return saved[tab] == null || age < 0 || age >= DiscoveryCatalog.REFRESH_AFTER
    }

    @Synchronized
    @Throws(JSONException::class)
    fun save(
        tab: Int,
        updated: Shelf,
    ): MutableList<Catalog.Item> = saveRows(tab, mutableListOf(updated))

    @Synchronized
    @Throws(JSONException::class)
    fun saveRows(
        tab: Int,
        shelves: MutableList<Shelf>,
    ): MutableList<Catalog.Item> {
        if (!needsRefresh(tab)) return mutableListOf<Catalog.Item>()
        val now: Long = java.lang.System.currentTimeMillis()
        val date: String? =
            java.time.Instant
                .ofEpochMilli(now)
                .atZone(ZoneOffset.UTC)
                .toLocalDate()
                .format(DiscoveryCatalog.DISPLAY_DATE)
        val extra: MutableList<Shelf> = ArrayList<Shelf>()
        val sections: JSONArray = JSONArray()
        for (shelf: Shelf in shelves) {
            val items: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>(shelf.items)
            if (tab == 3) {
                items.removeIf { book: Catalog.Item? ->
                    !DiscoveryCatalog.generalBook(
                        book!!,
                    )
                }
            }
            if (items.isEmpty()) continue
            val dated: Shelf =
                Shelf(
                    shelf.title,
                    shelf.source + " · получено " + date,
                    shelf.url,
                    shelf.ranked,
                    items,
                )
            val encoded: JSONArray = JSONArray()
            for (item: Catalog.Item in items) encoded.put(item.toJson())
            sections.put(
                JSONObject()
                    .put("title", dated.title)
                    .put("source", dated.source)
                    .put("url", dated.url)
                    .put("ranked", dated.ranked)
                    .put("items", encoded),
            )
            extra.add(dated)
            if (extra.size == PublicStorefront.SHELVES) break
        }
        if (extra.isEmpty()) return mutableListOf<Catalog.Item>()
        val dated: Shelf? = extra.removeAt(0)
        val snapshot: JSONObject = sections.remove(0) as JSONObject
        snapshot.put("more", sections).put("fetched", now)
        cache.edit().putString("shelf_" + tab, snapshot.toString()).apply()
        if (extra.isEmpty()) {
            savedRows.remove(tab)
        } else {
            savedRows.put(tab, extra)
        }
        saved[tab] = dated
        fetched[tab] = now
        publishedViews.remove(tab)
        if (tab == 3) publishedViews.remove(4)
        return shelf(tab)!!.items
    }

    fun cinema(chart: JSONArray): Shelf? {
        val accepted: MutableMap<String, Catalog.Item> =
            LinkedHashMap<String, Catalog.Item>()
        var i: Int = 0
        while (i < chart.length() && accepted.size < DiscoveryCatalog.LIMIT) {
            val row: JSONObject? = chart.optJSONObject(i)
            if (row == null) {
                i++
                continue
            }
            val title: String = if (row.isNull("name")) row.optString("nameRu") else row.optString("name")
            if (!DiscoveryCatalog.localizedFilmTitle(title)) {
                i++
                continue
            }
            val item: Catalog.Item? = Catalog.movie(row)
            if (item == null) {
                i++
                continue
            }
            val age: String =
                if (row.isNull("ageRating")) row.optString("ratingAgeLimits") else row.optString("ageRating")
            if (!DiscoveryCatalog.safeAge(age) && !(age.isEmpty() && familyFilms.containsKey(item.id))) {
                i++
                continue
            }
            accepted.putIfAbsent(item.key(), item)
            i++
        }
        return DiscoveryCatalog.shelf(
            "Семейное кино из Топ-250",
            "Кинопоиск · Топ-250",
            DiscoveryCatalog.KINO_CHART,
            accepted,
        )
    }

    @Throws(IOException::class, JSONException::class)
    fun storeMovies(fetch: DiscoveryCatalog.Fetch): Shelf? {
        val url: String = DiscoveryCatalog.RU_STORE + "topmovies/limit=50/json"
        val accepted: MutableMap<String, Catalog.Item> =
            LinkedHashMap<String, Catalog.Item>()
        for (row: JSONObject in DiscoveryCatalog.storeEntries(fetch.get(url)!!)) {
            val id: String = row.optJSONObject("id").optJSONObject("attributes").optString("im:id")
            val name: String = DiscoveryCatalog.label(row, "im:name")
            val age: String = DiscoveryCatalog.label(row, "im:contentAdvisoryRating")
            if (!id.matches("[0-9]+".toRegex()) || !DiscoveryCatalog.localizedFilmTitle(name) ||
                !DiscoveryCatalog.safeAge(
                    age,
                )
            ) {
                continue
            }
            val movie: Catalog.Item =
                Catalog.Item(
                    "itunes-film-" + id,
                    "movie",
                    name,
                    age,
                    DiscoveryCatalog.label(row, "summary"),
                    DiscoveryCatalog.storeCover(row),
                    DiscoveryCatalog.sample(row),
                    "https://itunes.apple.com/ru/movie/id" + id,
                )
            accepted.putIfAbsent(movie.key(), movie)
            if (accepted.size == DiscoveryCatalog.LIMIT) break
        }
        return DiscoveryCatalog.shelf(
            "Семейное кино в России",
            "iTunes Store · российский чарт фильмов",
            url,
            accepted,
        )
    }

    fun storeTracks(fetch: DiscoveryCatalog.Fetch): Shelf? {
        try {
            val url: String = DiscoveryCatalog.RU_STORE + "topsongs/limit=50/json"
            val accepted: MutableMap<String, Catalog.Item> =
                LinkedHashMap<String, Catalog.Item>()
            for (row: JSONObject in DiscoveryCatalog.storeEntries(fetch.get(url)!!)) {
                val id: String = row.getJSONObject("id").getJSONObject("attributes").optString("im:id")
                val media: String = DiscoveryCatalog.sample(row)
                val title: String = DiscoveryCatalog.label(row, "im:name")
                val artist: String = DiscoveryCatalog.label(row, "im:artist")
                if (!id.matches("[0-9]+".toRegex()) || media.isEmpty() || title.isEmpty() || artist.isEmpty()) continue
                if (DiscoveryCatalog
                        .label(row, "im:contentAdvisoryRating")
                        .lowercase()
                        .contains("explicit")
                ) {
                    continue
                }
                var track: Catalog.Item =
                    Catalog.Item(
                        "itunes-track-" + id,
                        "track",
                        title,
                        artist,
                        "",
                        DiscoveryCatalog.storeCover(row),
                        media,
                        "https://music.apple.com/ru/song/" + id,
                    )
                val album: JSONObject? = row.optJSONObject("im:collection")
                if (album != null) {
                    val link: JSONObject? = album.optJSONObject("link")
                    val attributes: JSONObject? = if (link == null) null else link.optJSONObject("attributes")
                    val release: String = DiscoveryCatalog.label(album, "im:name")
                    val releaseId: Matcher =
                        java.util.regex.Pattern
                            .compile("/(?:id)?([0-9]+)(?:[/?#]|$)")
                            .matcher(if (attributes == null) "" else attributes.optString("href"))
                    if (!release.isEmpty() && releaseId.find()) {
                        track =
                            track.withAlbum("itunes-album-" + releaseId.group(1), release)
                    }
                }
                accepted.putIfAbsent(track.key(), track)
                if (accepted.size == DiscoveryCatalog.LIMIT) break
            }
            return DiscoveryCatalog.shelf(
                "Популярные треки в России",
                "iTunes Store · российский чарт песен",
                url,
                accepted,
            )
        } catch (unavailable: IOException) {
            return null
        } catch (unavailable: JSONException) {
            return null
        }
    }

    fun music(chart: JSONArray): Shelf? {
        val accepted: MutableMap<String, Catalog.Item> =
            LinkedHashMap<String, Catalog.Item>()
        var i: Int = 0
        while (i < chart.length() && accepted.size < DiscoveryCatalog.LIMIT) {
            val row: JSONObject? = chart.optJSONObject(i)
            if (row == null || row.isNull("explicit_lyrics") || row.optBoolean("explicit_lyrics", true) ||
                !row.optBoolean("readable", true) || row.optInt("duration") < 30
            ) {
                i++
                continue
            }
            val item: Catalog.Item? = Catalog.music(row, "track", null)
            if (item != null && item.media.startsWith("https://")) accepted.putIfAbsent(item.key(), item)
            i++
        }
        return DiscoveryCatalog.shelf(
            "Популярные треки",
            "Deezer · международный чарт",
            "https://www.deezer.com/channels/charts",
            accepted,
        )
    }

    fun storeBooks(fetch: DiscoveryCatalog.Fetch): Shelf? {
        val url: String = DiscoveryCatalog.RU_STORE + "topfreeebooks/limit=100/json"
        try {
            val accepted: MutableMap<String, Catalog.Item> =
                LinkedHashMap<String, Catalog.Item>()
            for (row: JSONObject in DiscoveryCatalog.storeEntries(fetch.get(url)!!)) {
                val title: String = Catalog.normalize(DiscoveryCatalog.label(row, "im:name"))
                val author: String = Catalog.normalize(DiscoveryCatalog.label(row, "im:artist"))
                if (title.isEmpty() || author.isEmpty()) continue
                for (book: Catalog.Item in editorial[3]!!.items) {
                    val fullName: Array<String?> =
                        Catalog
                            .normalize(book.subtitle)
                            .split(" ".toRegex())
                            .dropLastWhile { it.isEmpty() }
                            .toTypedArray()
                    if (title == Catalog.normalize(book.title) && (" " + author + " ").contains(" " + fullName[fullName.size - 1] + " ")) {
                        accepted.putIfAbsent(book.key(), book)
                        break
                    }
                }
                if (accepted.size == DiscoveryCatalog.LIMIT) break
            }
            return DiscoveryCatalog.shelf(
                "Популярные бесплатные книги",
                "Apple Books · российский чарт, доступные полные тексты",
                url,
                accepted,
            )
        } catch (unavailable: IOException) {
            return null
        } catch (unavailable: JSONException) {
            return null
        }
    }

    @Throws(IOException::class, JSONException::class)
    fun books(fetch: DiscoveryCatalog.Fetch): Shelf? {
        val previous: YearMonth = YearMonth.from(LocalDate.now(ZoneOffset.UTC)).minusMonths(1)
        val url: String =
            DiscoveryCatalog.WIKI_METRICS +
                previous.format(
                    DateTimeFormatter.ofPattern(
                        "uuuu/MM",
                        java.util.Locale.ROOT,
                    ),
                ) + "/all-days"
        val months: JSONArray? = fetch.get(url)!!.optJSONArray("items")
        if (months == null || months.length() == 0 || months.optJSONObject(0) == null) return null
        val chart: JSONArray? = months.getJSONObject(0).optJSONArray("articles")
        if (chart == null) return null
        val accepted: MutableMap<String, Catalog.Item> =
            LinkedHashMap<String, Catalog.Item>()
        var i: Int = 0
        while (i < chart.length() && accepted.size < DiscoveryCatalog.LIMIT) {
            val row: JSONObject? = chart.optJSONObject(i)
            if (row == null || row.optLong("views") <= 0 || row.optInt("rank") <= 0) {
                i++
                continue
            }
            val article: String = row.optString("article")
            val edition: Int = article.indexOf('/')
            val book: Catalog.Item? =
                bookArticles.get(if (edition < 0) article else article.substring(0, edition))
            if (book != null) accepted.putIfAbsent(book.key(), book)
            i++
        }
        return DiscoveryCatalog.shelf(
            "Читают сейчас",
            "Русская Викитека · просмотры за " + previous.format(DiscoveryCatalog.MONTH),
            url,
            accepted,
        )
    }

    companion object {
        private const val KINO_CHART = "https://www.kinopoisk.ru/lists/movies/top250/"
        private const val RU_STORE = "https://itunes.apple.com/ru/rss/"
        private const val WIKI_METRICS =
            "https://wikimedia.org/api/rest_v1/metrics/pageviews/top/ru.wikisource.org/all-access/"
        private val DISPLAY_DATE: DateTimeFormatter? = DateTimeFormatter.ofPattern("dd.MM.uuuu", java.util.Locale.ROOT)
        private val MONTH: DateTimeFormatter? =
            DateTimeFormatter.ofPattern("LLLL uuuu", java.util.Locale.forLanguageTag("ru"))
        private val REFRESH_AFTER =
            java.util.concurrent.TimeUnit.HOURS
                .toMillis(12)
        private val EXPIRES_AFTER =
            java.util.concurrent.TimeUnit.DAYS
                .toMillis(7)
        private const val LIMIT = 10
        private val GRAEBER_ESSAYS = Catalog.normalize("Главная тайная истина мира")

        // These editions carry a printed 18+ mark. Providers may omit the rating or use a different ID.
        @JvmStatic fun generalBook(book: Catalog.Item): Boolean {
            val title: String = Catalog.normalize(book.title)
            return !(book.id == "fedorova-35-july") && !(book.id == "graeber-truth") && !(title == "35 июля") &&
                !title.startsWith(
                    "35 июля но это не точно",
                ) && !title.startsWith(DiscoveryCatalog.GRAEBER_ESSAYS)
        }

        @Throws(JSONException::class)
        private fun readItems(rows: JSONArray): MutableList<Catalog.Item> {
            val items: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            for (
            i: Int in 0..<kotlin.math.min(
                PublicStorefront.CARDS,
                rows.length(),
            )
            ) {
                items.add(Catalog.Item.fromJson(rows.getJSONObject(i)))
            }
            return items
        }

        private fun restoreRow(
            tab: Int,
            row: JSONObject,
            source: String,
            url: String,
            shelves: MutableList<Shelf>,
        ) {
            try {
                val items: MutableList<Catalog.Item> =
                    DiscoveryCatalog.readItems(row.getJSONArray("items"))
                if (tab == 3) {
                    items.removeIf { book: Catalog.Item? ->
                        !DiscoveryCatalog.generalBook(
                            book!!,
                        )
                    }
                }
                if (!items.isEmpty()) {
                    shelves.add(
                        Shelf(
                            row.getString("title").replace("Читают в Викитеке", "Читают сейчас"),
                            row.optString("source", source),
                            row.optString("url", url),
                            row.optBoolean("ranked"),
                            items,
                        ),
                    )
                }
            } catch (malformed: JSONException) {
                // Other sections in this snapshot can still be used.
            }
        }

        private fun localizedFilmTitle(title: String): Boolean =
            title.matches(".*[А-Яа-яЁё].*".toRegex()) || title.matches("[0-9]+(?:[ .:–-][0-9]+)*".toRegex())

        fun safeAge(rating: String?): Boolean =
            rating != null && rating.trim { it <= ' ' }.matches("(?i)(?:age)?(?:0|6|12)\\+?|G|PG".toRegex())

        private fun storeEntries(response: JSONObject): MutableList<JSONObject> {
            val rows: MutableList<JSONObject> = ArrayList<JSONObject>()
            val feed: JSONObject? = response.optJSONObject("feed")
            val entries: JSONArray? = if (feed == null) null else feed.optJSONArray("entry")
            if (entries == null) return rows
            for (i: Int in 0..<entries.length()) {
                val row: JSONObject? = entries.optJSONObject(i)
                if (row != null && row.optJSONObject("id") != null && row
                        .optJSONObject("id")
                        .optJSONObject("attributes") != null
                ) {
                    rows.add(row)
                }
            }
            return rows
        }

        private fun storeCover(row: JSONObject): String {
            val images: JSONArray? = row.optJSONArray("im:image")
            if (images == null || images.length() == 0) return ""
            val largest: JSONObject? = images.optJSONObject(images.length() - 1)
            return if (largest == null) "" else largest.optString("label")
        }

        private fun sample(row: JSONObject): String {
            val links: JSONArray? = row.optJSONArray("link")
            if (links == null) return ""
            for (i: Int in 0..<links.length()) {
                val link: JSONObject? = links.optJSONObject(i)
                val attr: JSONObject? = if (link == null) null else link.optJSONObject("attributes")
                if (attr == null || !("enclosure" == attr.optString("rel"))) continue
                val duration: JSONObject? = link!!.optJSONObject("im:duration")
                val media: String = attr.optString("href")
                if (duration != null && duration.optLong(
                        "label",
                        0,
                    ) >= 30000 && media.startsWith("https://")
                ) {
                    return media
                }
            }
            return ""
        }

        private fun label(
            row: JSONObject,
            key: String?,
        ): String {
            val value: JSONObject? = row.optJSONObject(key)
            return if (value == null) "" else value.optString("label").trim { it <= ' ' }
        }

        private fun shelf(
            title: String?,
            source: String?,
            url: String?,
            entries: MutableMap<String, Catalog.Item>,
        ): Shelf? =
            if (entries.isEmpty()) {
                null
            } else {
                Shelf(
                    title,
                    source,
                    url,
                    false,
                    ArrayList<Catalog.Item>(entries.values),
                )
            }
    }
}
