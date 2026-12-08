package org.vibeorg.yaps

import java.util.Collections
import kotlin.math.abs
import kotlin.math.min

/** Committed pages for one query. Each new page leaves previously displayed cards in place. */
internal class SearchResults(
    term: String?,
) {
    class Page(
        @JvmField val items: List<Catalog.Item>,
        @JvmField val more: Boolean,
    )

    private val next = IntArray(SOURCES)
    private val failed = BooleanArray(SOURCES)
    private val lists = List(4) { ArrayList<Catalog.Item>() }
    private val keys = HashSet<String>()
    private val needle = normalizeTitle(term)

    /** A negative cursor skips this source for the request. */
    fun cursors(
        service: Int,
        retry: Boolean,
    ): IntArray =
        next.copyOf().apply {
            for (index in indices) {
                if ((service != 0 && SERVICES[index] != service) || failed[index] != retry) this[index] = -1
            }
        }

    fun hasMore(service: Int): Boolean = cursors(service, false).any { it >= 0 }

    fun hasFailure(service: Int): Boolean = failed.indices.any { it != PEOPLE && failed[it] && (service == 0 || SERVICES[it] == service) }

    fun items(service: Int): List<Catalog.Item> = Collections.unmodifiableList(lists[service])

    fun append(
        cursors: IntArray,
        pages: Array<Page?>,
        local: List<Catalog.Item>,
    ) {
        val batch = List(4) { ArrayList<Catalog.Item>() }
        for (source in next.indices) {
            if (cursors[source] < 0 || cursors[source] != next[source]) continue
            val page = pages[source]
            failed[source] = page == null
            if (page == null) continue
            next[source] = if (page.more) cursors[source] + 1 else -1
            for (item in page.items) add(batch, item)
        }
        for (item in local) add(batch, item)

        val tiers = List(7) { List(4) { ArrayList<Catalog.Item>() } }
        for (service in 1..3) {
            lists[service].addAll(batch[service])
            for (item in batch[service]) tiers[tier(item, needle)][service].add(item)
        }
        for (services in tiers) {
            val longest = maxOf(services[1].size, services[2].size, services[3].size)
            repeat(longest) { row ->
                for (service in 1..3) {
                    services[service].getOrNull(row)?.let(lists[0]::add)
                }
            }
        }
    }

    private fun add(
        batch: List<MutableList<Catalog.Item>>,
        item: Catalog.Item,
    ) {
        if (keys.add(item.key())) batch[domain(item)].add(item)
    }

    companion object {
        const val TRACK = 0
        const val ALBUM = 1
        const val ARTIST = 2
        const val PLAYLIST = 3
        const val CINEMA = 4
        const val BOOKS = 5
        const val PEOPLE = 6
        const val AUDIOBOOKS = 7
        const val SOURCES = 8

        @JvmField
        val SERVICES = intArrayOf(1, 1, 1, 1, 2, 3, 2, 3)

        private val article = Regex("^(?:the|an|a) +")

        @JvmStatic
        fun domain(item: Catalog.Item): Int =
            when (item.type) {
                "track", "album", "artist", "playlist", "station" -> {
                    1
                }

                "ott-title", "ott-channel", "ott-collection", "ott-showcase", "video", "movie", "series", "episode" -> {
                    2
                }

                "person" -> {
                    val role = Catalog.normalize(item.subtitle)
                    if (role.contains("писател") || role.contains("автор")) 3 else 2
                }

                else -> {
                    3
                }
            }

        @JvmStatic
        fun normalizeTitle(text: String?): String = Catalog.normalize(text).replaceFirst(article, "")

        @JvmStatic
        fun tier(
            item: Catalog.Item,
            needle: String,
        ): Int {
            val title = normalizeTitle(item.title)
            val alias = normalizeTitle(item.altTitle)
            val titleRank = min(titleTier(title, needle), titleTier(alias, needle))
            if (titleRank <= 3 || needle.isEmpty()) return titleRank
            if (Catalog.normalize(item.subtitle).contains(needle)) return 4
            return titleRank
        }

        private fun titleTier(
            title: String,
            needle: String,
        ): Int {
            if (title.isEmpty() || needle.isEmpty()) return 6
            val joined = title.replace(" ", "")
            val wanted = needle.replace(" ", "")
            if (joined == wanted) return 0
            if (joined.startsWith(wanted)) return 1
            if (" $title ".contains(" $needle ")) return 2
            if (joined.contains(wanted)) return 3
            if (wanted.length !in 4..160) return 6
            val limit = if (wanted.length < 8) 1 else 2
            if (near(joined, wanted, limit)) return 5
            if (title.split(' ').any { near(it, wanted, limit) }) return 5
            return 6
        }

        private fun near(
            word: String,
            wanted: String,
            limit: Int,
        ): Boolean {
            if (abs(word.length - wanted.length) > limit) return false
            var previous = IntArray(wanted.length + 1) { it }
            var current = IntArray(previous.size)
            for (row in 1..word.length) {
                current[0] = row
                var lowest = row
                for (column in 1 until current.size) {
                    val substitution = previous[column - 1] + if (word[row - 1] == wanted[column - 1]) 0 else 1
                    current[column] = minOf(substitution, previous[column] + 1, current[column - 1] + 1)
                    lowest = min(lowest, current[column])
                }
                if (lowest > limit) return false
                val old = previous
                previous = current
                current = old
            }
            return previous[wanted.length] <= limit
        }
    }
}
