package org.vibeorg.yaps

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.vibeorg.yaps.BookVersions.Print
import java.io.IOException
import java.util.ArrayList
import java.util.LinkedHashMap
import java.util.regex.Matcher

/** Metadata and independently available editions of one work. All provider calls run off the UI thread.  */
internal object BookVersions {
    @JvmStatic fun print(
        catalog: Catalog,
        item: Catalog.Item,
    ): Print {
        if (catalog.personal != null) return Print(item, JSONObject())
        var info: JSONObject? = null
        try {
            info = catalog.bookVolume(item).optJSONObject("volumeInfo")
        } catch (ignored: IOException) {
            // The bundled edition stays readable without Google Books.
        } catch (ignored: JSONException) {
        }
        val detailed: Catalog.Item = if (info == null) item else catalog.details(item)
        return Print(detailed, if (info == null) JSONObject() else info)
    }

    // Tolstoy Digital TEI filenames encode the inclusive page range of the 90-volume edition.
    // Its <biblScope> and page-break marks identify the same start and end pages.
    private val TOLSTOY_PAGES: java.util.regex.Pattern =
        java.util.regex.Pattern.compile(
            "https://github\\.com/tolstoydigital/TEI/blob/[a-f0-9]{40}/texts/(?:works|azbuka)/v[0-9]+_([0-9]{1,4})_([0-9]{1,4})_[^/]+\\.xml",
        )

    @JvmStatic fun sourcePages(source: String): Int {
        val pages: Matcher = BookVersions.TOLSTOY_PAGES.matcher(source)
        if (!pages.matches()) return -1
        val first: Int = pages.group(1).toInt()
        val last: Int = pages.group(2).toInt()
        return if (first > 0 && last >= first) last - first + 1 else -1
    }

    @JvmStatic fun statCount(value: Int): String {
        if (value < 0) return "—"
        if (value < 1000) return value.toString()
        val formatter: java.text.NumberFormat = java.text.NumberFormat.getNumberInstance(java.util.Locale("ru", "RU"))
        formatter.setMaximumFractionDigits(1)
        return formatter.format(value / 1000.0) + "\u00a0тыс."
    }

    @JvmStatic fun statHours(seconds: Int): String {
        if (seconds <= 0) return "—"
        if (seconds < 18) return "<0,01"
        val formatter: java.text.NumberFormat = java.text.NumberFormat.getNumberInstance(java.util.Locale("ru", "RU"))
        formatter.setMaximumFractionDigits(if (seconds < 3600) 2 else 1)
        return formatter.format(seconds / 3600.0)
    }

    @JvmStatic fun author(item: Catalog.Item): String = item.subtitle.replace(" · синтез речи", "")

    @JvmStatic fun plural(
        value: Int,
        one: String?,
        few: String?,
        many: String?,
    ): String? {
        val tail: Int = value % 100
        if (tail >= 11 && tail <= 14) return many
        val last: Int = value % 10
        return if (last == 1) {
            one
        } else if (last >= 2 && last <= 4) {
            few
        } else {
            many
        }
    }

    fun surname(authors: String): String {
        val words: Array<String> =
            Catalog
                .normalize(authors.split(",".toRegex(), limit = 2).toTypedArray()[0])
                .split(" ".toRegex())
                .dropLastWhile { it.isEmpty() }
                .toTypedArray()
        val name: String = words[words.size - 1]
        return if (name.length > 1) name else ""
    }

    fun coreTitle(title: String): String = Catalog.normalize(title.split(":".toRegex(), limit = 2).toTypedArray()[0])

    @JvmStatic fun audioQuery(book: Catalog.Item): String {
        val author: String = BookVersions.surname(book.subtitle)
        val title: String = BookVersions.coreTitle(book.title)
        return if (author.isEmpty() || title.isEmpty()) "" else title + " " + author
    }

    private fun containsWords(
        text: String?,
        words: String,
    ): Boolean = !words.isEmpty() && (" " + Catalog.normalize(text) + " ").contains(" " + words + " ")

    @JvmStatic fun matchAudio(
        book: Catalog.Item,
        candidates: MutableList<Catalog.Item>,
    ): Catalog.Item? {
        val title: String = BookVersions.coreTitle(book.title)
        val author: String = BookVersions.surname(book.subtitle)
        var best: Int = 0
        var match: Catalog.Item? = null
        for (candidate: Catalog.Item in candidates) {
            if (!BookVersions.containsWords(candidate.title, title)) continue
            val authorIsArtist: Boolean = BookVersions.containsWords(candidate.subtitle, author)
            if (!authorIsArtist && !BookVersions.containsWords(candidate.title, author)) continue
            val score: Int =
                (if (authorIsArtist) 2 else 0) + (if (Catalog.normalize(candidate.title) == title) 2 else 1)
            if (score > best) {
                best = score
                match = candidate
            }
        }
        return match
    }

    private const val EXAMPLE_RECORDING = "open-reading-prisoner"

    @JvmStatic fun printEdition(
        catalog: Catalog,
        selected: Catalog.Item,
    ): Catalog.Item {
        if (!("audiobook" == selected.type)) return selected
        for (work: Catalog.Item in catalog.local()) {
            if ("book" == work.type && (
                    work.id == selected.relatedId ||
                        (
                            work.title.equals(selected.title, ignoreCase = true) &&
                                !work.subtitle.isEmpty() && selected.subtitle.startsWith(work.subtitle)
                        )
                )
            ) {
                return work
            }
        }
        return Catalog.Item(
            selected.id,
            "book",
            selected.title,
            selected.subtitle,
            selected.description,
            "",
            "",
            selected.url,
        )
    }

    @JvmStatic fun availableAudio(
        catalog: Catalog,
        book: Catalog.Item,
        selected: Catalog.Item,
    ): BookVersions.Audio {
        if ("audiobook" == selected.type && (
                !selected.media.isEmpty() ||
                    !catalog
                        .bundledChildren(selected)!!
                        .isEmpty()
            )
        ) {
            return BookVersions.Audio(selected, catalog.bundledChildren(selected)!!, JSONObject())
        }
        val linked: BookVersions.Audio = BookVersions.localAudio(catalog, book)
        if (linked.playable() || catalog.personal != null) return linked
        val example: Catalog.Item = BookVersions.exampleRecording(catalog)
        return BookVersions.Audio(example, catalog.bundledChildren(example)!!, JSONObject())
    }

    @JvmStatic fun exampleRecording(catalog: Catalog): Catalog.Item {
        for (work: Catalog.Item in catalog.local()) {
            if (BookVersions.EXAMPLE_RECORDING == work.id) return work
        }
        throw java.lang.IllegalStateException("Bundled complete audiobook is missing")
    }

    @JvmStatic fun usesExample(
        audio: BookVersions.Audio,
        book: Catalog.Item,
    ): Boolean {
        if (audio.album == null || !(BookVersions.EXAMPLE_RECORDING == audio.album.id) || audio.album.relatedId == book.id) return false
        return !(BookVersions.coreTitle(audio.album.title) == BookVersions.coreTitle(book.title)) ||
            !BookVersions.containsWords(audio.album.subtitle, BookVersions.surname(book.subtitle))
    }

    fun localAudio(
        catalog: Catalog,
        book: Catalog.Item,
    ): BookVersions.Audio {
        var album: Catalog.Item? = null
        for (candidate: Catalog.Item in catalog.local()) {
            if ("audiobook" == candidate.type && candidate.relatedId == book.id && !candidate.media.isEmpty()) {
                album = candidate
                break
            }
        }
        return BookVersions.Audio(album, catalog.bundledChildren(if (album == null) book else album)!!, JSONObject())
    }

    @JvmStatic fun audio(
        catalog: Catalog,
        book: Catalog.Item,
        selected: Catalog.Item,
    ): BookVersions.Audio {
        if ("audiobook" == selected.type && (
                !selected.media.isEmpty() ||
                    !catalog
                        .bundledChildren(selected)!!
                        .isEmpty()
            )
        ) {
            return BookVersions.Audio(selected, catalog.bundledChildren(selected)!!, JSONObject())
        }
        val bundled: BookVersions.Audio = BookVersions.localAudio(catalog, book)
        if (bundled.playable() || catalog.personal != null) return bundled
        try {
            val match: Catalog.Item? =
                if ("audiobook" == selected.type) {
                    selected
                } else {
                    BookVersions.matchAudio(
                        book,
                        catalog.audioBookSearch(BookVersions.audioQuery(book), 10),
                    )
                }
            if (match == null) return bundled
            var details: JSONObject?
            try {
                details = catalog.audioBookAlbum(match)
            } catch (unavailable: IOException) {
                details = JSONObject()
            } catch (unavailable: JSONException) {
                details = JSONObject()
            }
            return BookVersions.Audio(match, catalog.children(match)!!, details)
        } catch (unavailable: IOException) {
            return bundled
        } catch (unavailable: JSONException) {
            return bundled
        }
    }

    @JvmStatic fun audioRelated(
        catalog: Catalog,
        book: Catalog.Item,
        album: Catalog.Item?,
    ): MutableList<Catalog.Item> {
        val author: String = BookVersions.surname(book.subtitle)
        if (author.isEmpty()) return mutableListOf<Catalog.Item>()
        val matches: LinkedHashMap<String?, Catalog.Item?> =
            LinkedHashMap<String?, Catalog.Item?>()
        for (candidate: Catalog.Item in catalog.local()) {
            if (!("audiobook" == candidate.type) || candidate.relatedId == book.id ||
                !BookVersions.containsWords(candidate.subtitle, author)
            ) {
                continue
            }
            matches.put(candidate.key(), candidate)
        }
        try {
            for (candidate: Catalog.Item in catalog.audioBookSearch(
                book.subtitle
                    .split(
                        ",".toRegex(),
                        limit = 2,
                    ).toTypedArray()[0],
                25,
            )) {
                if (album != null && candidate.key() == album.key()) continue
                if (!BookVersions.containsWords(
                        candidate.title,
                        author,
                    ) && !BookVersions.containsWords(candidate.subtitle, author)
                ) {
                    continue
                }
                if (!BookVersions.containsWords(
                        candidate.title,
                        BookVersions.coreTitle(book.title),
                    )
                ) {
                    matches.putIfAbsent(candidate.key(), candidate)
                }
                if (matches.size >= 10) break
            }
        } catch (unavailable: IOException) {
            // Other downloaded readings remain available.
        } catch (unavailable: JSONException) {
        }
        return ArrayList<Catalog.Item>(matches.values)
    }

    @JvmStatic fun localShelf(
        catalog: Catalog,
        book: Catalog.Item,
        editions: Boolean,
    ): MutableList<Catalog.Item> = BookVersions.selectBooks(catalog.local(), book, editions)

    @JvmStatic fun printShelf(
        catalog: Catalog,
        book: Catalog.Item,
        editions: Boolean,
    ): MutableList<Catalog.Item> {
        val rows: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>(catalog.local())
        if (!BookVersions.audioQuery(book).isEmpty()) {
            if (editions) {
                try {
                    rows.addAll(catalog.findBookEditions(BookVersions.audioQuery(book)))
                } catch (ignored: IOException) {
                    // Use editions present in the installed catalog.
                } catch (ignored: JSONException) {
                }
            } else {
                rows.addAll(catalog.related(book))
            }
        }
        return BookVersions.selectBooks(rows, book, editions)
    }

    @JvmStatic fun selectBooks(
        rows: MutableList<Catalog.Item>,
        book: Catalog.Item,
        editions: Boolean,
    ): MutableList<Catalog.Item> {
        val author: String = BookVersions.surname(book.subtitle)
        val title: String = BookVersions.coreTitle(book.title)
        val matches: LinkedHashMap<String?, Catalog.Item?> =
            LinkedHashMap<String?, Catalog.Item?>()
        for (candidate: Catalog.Item in rows) {
            if (!("book" == candidate.type) || candidate.id == book.id ||
                !BookVersions.containsWords(candidate.subtitle, author)
            ) {
                continue
            }
            if (BookVersions.containsWords(candidate.title, title) != editions) continue
            val key: String = if (editions) candidate.id else BookVersions.coreTitle(candidate.title)
            matches.putIfAbsent(key, candidate)
            if (matches.size == 10) break
        }
        return ArrayList<Catalog.Item>(matches.values)
    }

    @JvmStatic fun recommendations(
        local: MutableList<Catalog.Item>,
        work: Catalog.Item,
        type: String,
        related: MutableList<Catalog.Item>,
    ): MutableList<Catalog.Item> {
        val picks: LinkedHashMap<String?, Catalog.Item?> =
            LinkedHashMap<String?, Catalog.Item?>()
        for (item: Catalog.Item in related) {
            if (!item.title.equals(
                    work.title,
                    ignoreCase = true,
                )
            ) {
                picks.put(item.key(), item)
            }
        }
        for (item: Catalog.Item in local) {
            if (picks.size >= 10) break
            if (type == item.type && !item.title.equals(work.title, ignoreCase = true)) {
                picks.putIfAbsent(
                    item.key(),
                    item,
                )
            }
        }
        return ArrayList<Catalog.Item>(picks.values)
    }

    @JvmStatic fun displayedEdition(
        selected: Catalog.Item,
        print: Catalog.Item,
    ): Catalog.Item {
        try {
            return Catalog.Item.fromJson(
                selected
                    .toJson()
                    .put("type", "audiobook")
                    .put("relatedId", print.id)
                    .put("subtitle", BookVersions.author(selected)),
            )
        } catch (e: JSONException) {
            throw java.lang.IllegalArgumentException(e)
        }
    }

    @JvmStatic fun playbackChapters(
        audio: BookVersions.Audio,
        selected: Catalog.Item,
        print: Catalog.Item,
    ): MutableList<Catalog.Item> {
        val parts: List<Catalog.Item?> =
            if (audio.chapters.isEmpty()) listOf(audio.album) else audio.chapters
        val queue: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (part: Catalog.Item? in parts) {
            if (part == null || part.media.isEmpty()) continue
            try {
                val row: JSONObject =
                    part
                        .toJson()
                        .put("type", "audiobook")
                        .put("relatedId", print.id)
                        .put("albumTitle", if (audio.album == null) selected.title else audio.album.title)
                if (BookVersions.usesExample(audio, print)) row.put("id", selected.id + "~" + part.id)
                queue.add(Catalog.Item.fromJson(row))
            } catch (e: JSONException) {
                throw java.lang.IllegalArgumentException(e)
            }
        }
        return queue
    }

    internal class Print(
        item: Catalog.Item,
        info: JSONObject,
    ) {
        @JvmField val item: Catalog.Item?

        @JvmField val publisher: String

        @JvmField val published: String

        @JvmField val maturity: String

        @JvmField val pages: Int

        @JvmField val readers: Int

        @JvmField val categories: MutableList<String?> = ArrayList<String?>()

        init {
            this.item = item
            publisher = info.optString("publisher")
            published = info.optString("publishedDate")
            maturity = if ("MATURE" == info.optString("maturityRating")) "Для взрослых" else ""
            val providerPages: Int = info.optInt("pageCount")
            pages = if (providerPages > 0) providerPages else BookVersions.sourcePages(item.source)
            readers = info.optInt("readersCount", -1)
            val values: JSONArray? = info.optJSONArray("categories")
            if (values != null) {
                for (i: Int in 0..<values.length()) {
                    val label: String = values.optString(i).trim { it <= ' ' }
                    if (!label.isEmpty() && !categories.contains(label)) categories.add(label)
                }
            }
        }
    }

    internal class Audio(
        @JvmField val album: Catalog.Item?,
        chapters: MutableList<Catalog.Item>,
        details: JSONObject,
    ) {
        @JvmField val chapters: MutableList<Catalog.Item>

        @JvmField val label: String

        @JvmField val duration: Int

        @JvmField val listens: Int

        @JvmField val chapterCount: Int

        init {
            this.chapters = ArrayList<Catalog.Item>()
            var seconds: Int = 0
            for (chapter: Catalog.Item in chapters) {
                if (!("track" == chapter.type) || chapter.media.isEmpty()) continue
                this.chapters.add(chapter)
                seconds += chapter.duration
            }
            label = details.optString("label")
            listens = details.optInt("listensCount", -1)
            chapterCount =
                kotlin.math.max(
                    details.optInt("nb_tracks"),
                    if (!this.chapters.isEmpty()) {
                        this.chapters.size
                    } else {
                        if (album != null && !album.media.isEmpty()) {
                            1
                        } else {
                            0
                        }
                    },
                )
            val albumDuration: Int = if (album == null) 0 else album.duration
            duration =
                if (details.optInt("duration") > 0) {
                    details.optInt("duration")
                } else {
                    kotlin.math.max(
                        seconds,
                        albumDuration,
                    )
                }
        }

        fun playable(): Boolean = !chapters.isEmpty() || (album != null && !album.media.isEmpty())
    }
}
