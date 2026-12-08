package org.vibeorg.yaps

import org.json.JSONArray
import org.json.JSONObject
import org.vibeorg.yaps.Catalog.Shelf
import java.util.ArrayList
import java.util.Comparator
import java.util.HashMap
import java.util.HashSet
import java.util.function.ToIntFunction
import java.util.regex.Matcher

/** Builds a local shelf from an explicitly imported list and the films' actual credits.  */
internal object KinopoiskFilms {
    private val LINK: java.util.regex.Pattern =
        java.util.regex.Pattern.compile(
            "(?i)(?<![\\w.:/@-])https://(?:www\\.)?kinopoisk\\.ru/(film|series)/([1-9][0-9]{0,9})(?=[/?#\\s]|$)",
        )
    val EMPTY: Shelf = Shelf("", "", "", false, mutableListOf<Catalog.Item>())

    @JvmStatic fun link(text: String): Matcher = KinopoiskFilms.LINK.matcher(text)

    @JvmStatic fun id(item: Catalog.Item): String {
        if (item.id.matches("kp-[1-9][0-9]{0,9}".toRegex())) return item.id
        return KinopoiskFilms.id(item.url)
    }

    @JvmStatic fun id(url: String): String {
        val match: Matcher = KinopoiskFilms.link(url)
        return if (match.find()) "kp-" + match.group(2) else ""
    }

    @JvmStatic fun find(
        id: String,
        catalogue: MutableList<Catalog.Item>,
        facts: JSONObject,
    ): Catalog.Item? {
        for (item: Catalog.Item in catalogue) {
            if ((item.type == "movie" || item.type == "series") && id == KinopoiskFilms.id(item)) return item
        }
        val entry: JSONObject? = facts.optJSONObject(id)
        if (entry == null || entry.optString("title").isEmpty() || !id.matches("kp-[0-9]+".toRegex())) return null
        val number: String = id.substring(3)
        return Catalog.Item(
            id,
            "movie",
            entry.optString("title"),
            entry.optString("year"),
            "",
            "https://st.kp.yandex.net/images/film_iphone/iphone360_" + number + ".jpg",
            "",
            "https://www.kinopoisk.ru/film/" + number + "/",
        )
    }

    @JvmStatic fun shelf(
        context: android.content.Context,
        library: Library,
        catalogue: Catalog,
    ): Shelf {
        val imported: MutableList<Catalog.Item> = library.importedFilms()
        if (imported.isEmpty()) return KinopoiskFilms.EMPTY
        val ratings: MutableMap<String?, Int?> = HashMap<String?, Int?>()
        for (item: Catalog.Item in imported) {
            ratings.put(
                KinopoiskFilms.id(item),
                library.importedRating(item),
            )
        }
        return KinopoiskFilms.rank(imported, ratings, catalogue.local(), FilmFacts.index(context))
    }

    @JvmStatic fun rank(
        imported: MutableList<Catalog.Item>,
        ratings: MutableMap<String?, Int?>,
        catalogue: MutableList<Catalog.Item>,
        facts: JSONObject,
    ): Shelf {
        val seen: MutableSet<String?> = HashSet<String?>()
        val seeds: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (item: Catalog.Item in imported) {
            val key: String = KinopoiskFilms.id(item)
            seen.add(key)
            val rating: Int = ratings.getOrDefault(key, 0)!!
            if ((rating == 0 || rating >= 7) && facts.has(key)) seeds.add(item)
        }
        seeds.sortWith(
            Comparator
                .comparingInt<Catalog.Item?>(
                    ToIntFunction { i: Catalog.Item? ->
                        ratings.getOrDefault(
                            KinopoiskFilms.id(i!!),
                            0,
                        )!!
                    },
                ).reversed(),
        )
        for (seed: Catalog.Item in seeds) {
            val basis: JSONObject? = facts.optJSONObject(KinopoiskFilms.id(seed))
            val directors: MutableSet<String?> = KinopoiskFilms.names(basis!!, "directors")
            val actors: MutableSet<String?> = KinopoiskFilms.names(basis, "actors")
            val score: MutableMap<String?, Int?> = HashMap<String?, Int?>()
            val it: MutableIterator<String> = facts.keys()
            while (it.hasNext()) {
                val key: String = it.next()
                if (seen.contains(key) || !key.startsWith("kp-")) {
                    continue
                }
                val candidate: JSONObject? = facts.optJSONObject(key)
                val matches: Int = (
                    KinopoiskFilms.shared(directors, candidate!!.optJSONArray("directors")) * 4 +
                        KinopoiskFilms.shared(actors, candidate.optJSONArray("actors"))
                )
                if (matches > 0) score.put(key, matches)
            }
            val ranked: MutableList<String> = ArrayList<String>(score.keys)
            ranked.sortWith(
                Comparator
                    .comparingInt<String?>(ToIntFunction { o: String? -> score.get(o)!! })
                    .reversed()
                    .thenComparing(Comparator.naturalOrder<String?>()),
            )
            val movies: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            for (key: String in ranked) {
                val movie: Catalog.Item? = KinopoiskFilms.find(key, catalogue, facts)
                if (movie != null) movies.add(movie)
                if (movies.size == 6) break
            }
            if (!movies.isEmpty()) {
                val rated: Boolean = ratings.getOrDefault(KinopoiskFilms.id(seed), 0)!! > 0
                val source: String = if (rated) "По вашей оценке в Кинопоиске" else "Из вашего списка Кинопоиска"
                return Shelf(
                    "Похоже на «" + seed.title + "»",
                    source + " · общие режиссёры или актёры",
                    "",
                    false,
                    movies,
                )
            }
        }
        return KinopoiskFilms.EMPTY
    }

    private fun names(
        film: JSONObject,
        field: String?,
    ): MutableSet<String?> {
        val result: MutableSet<String?> = HashSet<String?>()
        val entries: JSONArray? = film.optJSONArray(field)
        var i: Int = 0
        while (entries != null && i < entries.length()) {
            result.add(entries.optString(i))
            i++
        }
        result.remove("")
        return result
    }

    private fun shared(
        names: MutableSet<String?>,
        cast: JSONArray?,
    ): Int {
        var matches: Int = 0
        var i: Int = 0
        while (cast != null && i < cast.length()) {
            if (names.contains(cast.optString(i))) matches++
            i++
        }
        return matches
    }
}
