package org.vibeorg.yaps

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Collections
import java.util.LinkedHashMap

/** MovieDetails-style normalization for both Kinopoisk providers and the bundled catalogue.  */
internal class FilmFacts(
    seed: Catalog.Item,
    online: JSONObject?,
    all: JSONObject,
    catalogue: MutableList<Catalog.Item>,
) {
    @JvmField val item: Catalog.Item

    @JvmField val lead: String

    @JvmField val synopsis: String

    @JvmField val accent: String

    @JvmField val backdrop: String

    @JvmField val logo: String

    @JvmField val cast: MutableList<Catalog.Item> = ArrayList<Catalog.Item>()

    @JvmField val crew: MutableList<Catalog.Item> = ArrayList<Catalog.Item>()

    @JvmField val similar: MutableList<Catalog.Item> =
        ArrayList<Catalog.Item>()

    @JvmField val rows: LinkedHashMap<String?, String?> = LinkedHashMap<String?, String?>()

    init {
        var online: JSONObject? = online
        var record: JSONObject? = all.optJSONObject(seed.id)
        if (record == null) record = JSONObject()
        if (online == null) online = JSONObject()
        val resolved: Catalog.Item? = Catalog.movie(online)
        item = if (resolved == null) seed else Catalog.merge(seed, resolved)
        val full: String =
            FilmFacts.first(
                FilmFacts.value(online, "description"),
                FilmFacts.value(record, "synopsis"),
                item.description,
            )
        lead =
            FilmFacts.first(
                FilmFacts.value(online, "shortDescription"),
                EntityHeaderView.lead(item.description),
                EntityHeaderView.lead(full),
            )
        synopsis = if (full.startsWith(lead)) full.substring(lead.length).trim { it <= ' ' } else full
        val still: String = FilmFacts.value(online, "coverUrl")
        val image: JSONObject? = online.optJSONObject("backdrop")
        backdrop =
            FilmFacts.first(
                if (image == null) "" else FilmFacts.value(image, "url"),
                still,
                item.cinemaBackdrop,
            )
        val titleImage: JSONObject? = online.optJSONObject("logo")
        logo =
            FilmFacts.first(
                if (titleImage == null) "" else FilmFacts.value(titleImage, "url"),
                FilmFacts.value(online, "logoUrl"),
                item.cinemaLogo,
            )
        val original: String = FilmFacts.first(item.altTitle, FilmFacts.value(record, "original"))
        if (!(original == item.title)) put("Оригинал", original)
        val year: String =
            FilmFacts.first(
                FilmFacts.value(online, "year"),
                FilmFacts.value(record, "year"),
                if (item.subtitle.matches("[12][0-9]{3}".toRegex())) item.subtitle else "",
            )
        put("Год", year)
        val genres: MutableList<String?> =
            FilmFacts.names(online, "genres", "genre", record)
        put("Жанр", FilmFacts.first(item.filmFact("genre"), FilmFacts.join(genres, 3)))
        put(
            "Страна",
            FilmFacts.first(
                item.filmFact("country"),
                FilmFacts.join(FilmFacts.names(online, "countries", "country", record), 2),
            ),
        )
        val directors: MutableList<String?> = credits(online, record)
        put("Режиссёр", FilmFacts.join(directors, 2))
        val minutes: Int = if (item.duration > 0) item.duration / 60 else record.optInt("minutes")
        if (minutes > 0) put("Длительность", FilmFacts.duration(minutes))
        val rating: JSONObject? = online.optJSONObject("rating")
        var score: Double = if (rating == null) 0.0 else rating.optDouble("kp", 0.0)
        if (score <= 0) score = online.optDouble("ratingKinopoisk", 0.0)
        val rated: String =
            if (score > 0 && score <= 10) String.format(java.util.Locale.forLanguageTag("ru"), "%.1f", score) else ""
        put("Оценка", FilmFacts.first(item.filmFact("rating"), rated))
        val age: String =
            FilmFacts.first(
                FilmFacts.value(online, "ageRating"),
                FilmFacts.value(online, "ratingAgeLimits").replace("age", ""),
            )
        put(
            "Возраст",
            FilmFacts.first(item.filmFact("age"), if (age.matches("[0-9]{1,2}".toRegex())) age + "+" else ""),
        )
        val rank: Int = online.optInt("top250")
        accent =
            if (rank > 0 && rank <= 250) {
                "№ " + rank + " в Топ-250 Кинопоиска"
            } else {
                if (rated.isEmpty()) {
                    ""
                } else {
                    "Кинопоиск • " + rated
                }
            }

        val recommendations: JSONArray? = online.optJSONArray("similarMovies")
        var i: Int = 0
        while (recommendations != null && i < recommendations.length() && similar.size < 9) {
            val entry: JSONObject? = recommendations.optJSONObject(i)
            val candidate: Catalog.Item? = if (entry == null) null else Catalog.movie(entry)
            if (candidate != null && !(candidate.id == item.id)) similar.add(candidate)
            i++
        }
        if (similar.isEmpty() && !genres.isEmpty()) {
            for (candidate: Catalog.Item in catalogue) {
                val other: JSONObject? = all.optJSONObject(candidate.id)
                if (other == null || candidate.id == item.id) continue
                if (!Collections.disjoint(
                        genres,
                        FilmFacts.names(other, "genres", "name", other),
                    )
                ) {
                    similar.add(candidate)
                }
                if (similar.size == 9) break
            }
        }
    }

    fun metadata(): String {
        val pieces: MutableList<String?> = ArrayList<String?>()
        for (key: String? in arrayOf<String>("Год", "Жанр", "Длительность", "Страна", "Возраст")) {
            val value: String? = rows.get(key)
            if (value != null) pieces.add(value.split(", ".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()[0])
        }
        return if (pieces.isEmpty()) item.subtitle else java.lang.String.join(" • ", pieces)
    }

    private fun credits(
        online: JSONObject,
        local: JSONObject,
    ): MutableList<String?> {
        var directors: MutableList<String?> = ArrayList<String?>()
        val people: JSONArray? = online.optJSONArray("persons")
        var i: Int = 0
        while (people != null && i < people.length() && cast.size < 12) {
            val row: JSONObject? = people.optJSONObject(i)
            if (row == null || !("actor" == FilmFacts.value(row, "enProfession"))) {
                i++
                continue
            }
            FilmFacts.addOnline(cast, row, FilmFacts.value(row, "description"))
            i++
        }
        for (job: Array<String?> in FilmFacts.CREW) {
            var accepted: Int = 0
            var i: Int = 0
            while (people != null && i < people.length() && accepted < 3 && crew.size < 12) {
                val row: JSONObject? = people.optJSONObject(i)
                if (row == null || !(job[0] == FilmFacts.value(row, "enProfession"))) {
                    i++
                    continue
                }
                val credit: Catalog.Item? = FilmFacts.addOnline(crew, row, job[1])
                if (credit == null) {
                    i++
                    continue
                }
                if ("director" == job[0]) directors.add(credit.title)
                accepted++
                i++
            }
        }
        if (cast.isEmpty()) FilmFacts.addOffline(cast, local, "actors", "")
        if (directors.isEmpty()) {
            directors = FilmFacts.names(local, "directors", "name", local)
            FilmFacts.addOffline(crew, local, "directors", "Режиссёр")
        }
        if (people == null || people.length() == 0) FilmFacts.addOffline(crew, local, "writers", "Сценарист")
        return directors
    }

    private fun put(
        label: String?,
        value: String,
    ) {
        if (!value.isEmpty()) rows.put(label, value)
    }

    companion object {
        private val CREW =
            arrayOf<Array<String?>>(
                arrayOf<String?>("director", "Режиссёр"),
                arrayOf<String?>("writer", "Сценарист"),
                arrayOf<String?>("operator", "Оператор"),
                arrayOf<String?>("composer", "Композитор"),
                arrayOf<String?>("designer", "Художник"),
                arrayOf<String?>("producer", "Продюсер"),
                arrayOf<String?>("editor", "Монтажёр"),
            )
        private var seedIndex: JSONObject? = null

        @JvmStatic @Synchronized
        fun index(context: android.content.Context): JSONObject {
            if (FilmFacts.seedIndex == null) {
                try {
                    FilmFacts.seedIndex = FilmFacts.readIndex(context, "film-details.json")
                    val credits: JSONObject = FilmFacts.readIndex(context, "film-credits.json")
                    val it: MutableIterator<String> = credits.keys()
                    while (it.hasNext()) {
                        val key: String = it.next()
                        val old: JSONObject? = FilmFacts.seedIndex!!.optJSONObject(key)
                        val extra: JSONObject = credits.getJSONObject(key)
                        if (old == null) {
                            FilmFacts.seedIndex!!.put(key, extra)
                        } else if (!old.has("title")) {
                            old.put("title", extra.getString("title"))
                        }
                    }
                } catch (ignored: IOException) {
                    FilmFacts.seedIndex = JSONObject()
                } catch (ignored: JSONException) {
                    FilmFacts.seedIndex = JSONObject()
                }
            }
            return FilmFacts.seedIndex!!
        }

        @Throws(IOException::class, JSONException::class)
        private fun readIndex(
            context: android.content.Context,
            path: String?,
        ): JSONObject {
            context.getAssets().open(path!!).use { file ->
                InputStreamReader(file, StandardCharsets.UTF_8).use { reader ->
                    val text: java.lang.StringBuilder = java.lang.StringBuilder()
                    val buffer: CharArray = CharArray(4096)
                    var length: Int
                    while ((reader.read(buffer).also { length = it }) != -1) text.append(buffer, 0, length)
                    return JSONObject(text.toString())
                }
            }
        }

        fun filmography(
            context: android.content.Context,
            person: Catalog.Item,
            origin: Catalog.Item?,
            catalogue: MutableList<Catalog.Item>,
        ): MutableList<Catalog.Item> {
            val films: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            if (origin != null) films.add(origin)
            val index: JSONObject = FilmFacts.index(context)
            val it: MutableIterator<String> = index.keys()
            while (it.hasNext()) {
                val id: String = it.next()
                val data: JSONObject? = index.optJSONObject(id)
                if (data == null || (origin != null && id == origin.id)) {
                    continue
                }
                for (field: String? in arrayOf<String>("actors", "directors", "writers")) {
                    if (FilmFacts.names(data, field, "name", data).contains(person.title)) {
                        var movie: Catalog.Item? = null
                        for (local: Catalog.Item in catalogue) {
                            if (local.id == id) {
                                movie = local
                                break
                            }
                        }
                        if (movie == null) {
                            movie =
                                KinopoiskFilms.find(
                                    id,
                                    mutableListOf<Catalog.Item>(),
                                    index,
                                )
                        }
                        if (movie != null) films.add(movie)
                        break
                    }
                }
            }
            return films
        }

        private fun addOnline(
            result: MutableList<Catalog.Item>,
            row: JSONObject,
            role: String?,
        ): Catalog.Item? {
            val person: Catalog.Item? = Catalog.kinoPerson(row)
            if (person == null) return null
            val credit: Catalog.Item =
                Catalog.Item(
                    person.id,
                    "person",
                    person.title,
                    role,
                    "",
                    person.image,
                    "",
                    person.url,
                )
            for (seen: Catalog.Item in result) if (seen.id == credit.id) return null
            result.add(credit)
            return credit
        }

        private fun addOffline(
            result: MutableList<Catalog.Item>,
            local: JSONObject,
            field: String?,
            role: String?,
        ) {
            for (name: String? in FilmFacts.names(local, field, "name", local)) {
                var exists: Boolean = false
                for (credit: Catalog.Item in result) if (credit.title == name) exists = true
                if (!exists) {
                    result.add(
                        Catalog.Item(
                            "credit-" + name,
                            "person",
                            name,
                            role,
                            "",
                            "",
                            "",
                            "",
                        ),
                    )
                }
            }
        }

        private fun names(
            row: JSONObject,
            field: String?,
            alias: String?,
            fallback: JSONObject,
        ): MutableList<String?> {
            var values: JSONArray? = row.optJSONArray(field)
            if (values == null || values.length() == 0) values = fallback.optJSONArray(field)
            val entries: MutableList<String?> = ArrayList<String?>()
            var i: Int = 0
            while (values != null && i < values.length()) {
                val obj: JSONObject? = values.optJSONObject(i)
                val name: String =
                    if (obj == null) {
                        values
                            .optString(i, "")
                            .trim { it <= ' ' }
                    } else {
                        FilmFacts.first(
                            FilmFacts.value(obj, "name"),
                            FilmFacts.value(obj, alias),
                        )
                    }
                if (!name.isEmpty() && !("null" == name) && !entries.contains(name)) entries.add(name)
                i++
            }
            return entries
        }

        private fun join(
            values: MutableList<String?>,
            limit: Int,
        ): String = java.lang.String.join(", ", values.subList(0, kotlin.math.min(limit, values.size)))

        private fun duration(minutes: Int): String =
            if (minutes < 60) {
                minutes.toString() + " мин"
            } else {
                (
                    (minutes / 60).toString() + " ч" +
                        (if (minutes % 60 == 0) "" else " " + minutes % 60 + " мин")
                )
            }

        private fun value(
            row: JSONObject,
            field: String?,
        ): String = if (row.isNull(field)) "" else row.optString(field, "").trim { it <= ' ' }

        private fun first(vararg choices: String): String {
            for (value: String in choices) if (!value.isEmpty()) return value
            return ""
        }
    }
}
