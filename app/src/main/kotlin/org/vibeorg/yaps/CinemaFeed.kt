package org.vibeorg.yaps

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.vibeorg.yaps.Catalog.Shelf
import java.util.ArrayList
import java.util.Collections
import java.util.Comparator
import java.util.HashSet
import java.util.LinkedHashMap

/** The cinema screen reserves each film for its first section, as in CinemaCatalog.swift.  */
internal class CinemaFeed private constructor(
    @JvmField val promos: MutableList<Catalog.Item>,
    @JvmField val offlinePromos: MutableList<Catalog.Item>,
    @JvmField val top: MutableList<Catalog.Item>,
    @JvmField val rows: MutableList<Shelf>,
) {
    companion object {
        @JvmField val SECTIONS: Array<Array<String>> =
            arrayOf<Array<String>>(
                arrayOf<String>("cannes-golden-palm", "Авторское кино"),
                arrayOf<String>("top_50_documentary", "Документальное"),
                arrayOf<String>("box-russia-dollar", "Смотреть на выходных"),
                arrayOf<String>("oscar-best-film", "Оскароносцы"),
                arrayOf<String>("top_100_scifi_by_total_scifi_online", "Фантастика"),
                arrayOf<String>("top_100_animation_by_time_out", "Мультфильмы"),
            )

        @JvmStatic fun personal(rows: MutableList<Shelf>): CinemaFeed {
            val first: MutableList<Catalog.Item> =
                if (rows.isEmpty()) mutableListOf<Catalog.Item>() else rows.get(0)!!.items
            return CinemaFeed(first, first, mutableListOf<Catalog.Item>(), rows)
        }

        @Throws(JSONException::class)
        fun offline(
            source: JSONObject,
            catalog: MutableList<Catalog.Item>,
        ): MutableMap<String?, MutableList<Catalog.Item>?> {
            val known: MutableMap<String?, Catalog.Item?> =
                LinkedHashMap<String?, Catalog.Item?>()
            for (item: Catalog.Item in catalog) known.put(item.id, item)
            val result: MutableMap<String?, MutableList<Catalog.Item>?> =
                LinkedHashMap<String?, MutableList<Catalog.Item>?>()
            val sections: MutableIterator<String> = source.keys()
            while (sections.hasNext()) {
                val section: String = sections.next()
                val entries: JSONArray = source.getJSONArray(section)
                val films: MutableList<Catalog.Item> =
                    ArrayList<Catalog.Item>()
                for (i: Int in 0..<entries.length()) {
                    val row: JSONObject = entries.getJSONObject(i)
                    val id: String = row.getString("id")
                    var film: Catalog.Item? = known.get(id)
                    if (film == null) {
                        val number: String = id.substring(3)
                        film =
                            Catalog.Item(
                                id,
                                "movie",
                                row.getString("title"),
                                row.getString("year"),
                                "",
                                "https://st.kp.yandex.net/images/film_iphone/iphone360_" + number + ".jpg",
                                "",
                                "https://www.kinopoisk.ru/film/" + number + "/",
                            )
                    }
                    films.add(film)
                }
                result.put(section, Collections.unmodifiableList<Catalog.Item>(films))
            }
            return result
        }

        private val CACHE_LIFETIME_MS = 7L * 24 * 60 * 60 * 1000

        @JvmStatic fun saved(
            preferences: SharedPreferences,
            now: Long,
        ): MutableMap<String?, MutableList<Catalog.Item>?> {
            val result: MutableMap<String?, MutableList<Catalog.Item>?> =
                LinkedHashMap<String?, MutableList<Catalog.Item>?>()
            CinemaFeed.readSaved(preferences, now, "top", result)
            for (spec: Array<String> in CinemaFeed.SECTIONS) {
                CinemaFeed.readSaved(
                    preferences,
                    now,
                    spec[0],
                    result,
                )
            }
            return result
        }

        private fun readSaved(
            prefs: SharedPreferences,
            now: Long,
            key: String?,
            result: MutableMap<String?, MutableList<Catalog.Item>?>,
        ) {
            val snapshot: String = prefs.getString("cinema." + key, "")!!
            if (snapshot.isEmpty()) return
            try {
                val data: JSONObject = JSONObject(snapshot)
                val age: Long = now - data.getLong("at")
                if (age < 0 || age >= CinemaFeed.CACHE_LIFETIME_MS) return
                val items: JSONArray = data.getJSONArray("films")
                val movies: MutableList<Catalog.Item> =
                    ArrayList<Catalog.Item>()
                for (
                i: Int in 0..<kotlin.math.min(
                    30,
                    items.length(),
                )
                ) {
                    movies.add(Catalog.Item.fromJson(items.getJSONObject(i)))
                }
                if (!movies.isEmpty()) result.put(key, movies)
            } catch (ignored: JSONException) {
                // A single invalid section must not suppress other usable cached collections.
            }
        }

        @JvmStatic fun save(
            prefs: SharedPreferences,
            groups: MutableMap<String?, MutableList<Catalog.Item>?>,
            now: Long,
        ) {
            val editor: SharedPreferences.Editor = prefs.edit()
            for (group in groups.entries) {
                val movies: MutableList<Catalog.Item> = group.value ?: continue
                if (movies.isEmpty()) continue
                val records: JSONArray = JSONArray()
                for (movie: Catalog.Item in movies.subList(
                    0,
                    kotlin.math.min(30, movies.size),
                )) {
                    records.put(movie.toJson())
                }
                try {
                    editor.putString(
                        "cinema." + group.key,
                        JSONObject()
                            .put("at", now)
                            .put("films", records)
                            .toString(),
                    )
                } catch (impossible: JSONException) {
                    throw java.lang.IllegalStateException(impossible)
                }
            }
            editor.apply()
        }

        @JvmStatic fun compose(
            bundled: MutableMap<String?, MutableList<Catalog.Item>?>,
            online: MutableMap<String?, MutableList<Catalog.Item>?>,
            salt: Long,
        ): CinemaFeed {
            val ids: MutableSet<String?> = HashSet<String?>()
            val titles: MutableSet<String?> = HashSet<String?>()
            val promoPool: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>(bundled.get("promo"))
            // The opening film from the reference remains available offline. Rotate the neighbouring slides per session.
            Collections.shuffle(promoPool.subList(1, promoPool.size), java.util.Random(salt))
            val bundledArt: MutableSet<String?> = HashSet<String?>()
            for (film: Catalog.Item in promoPool) bundledArt.add(film.id)
            val livePromos: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            for (spec: Array<String> in CinemaFeed.SECTIONS) {
                for (film: Catalog.Item in online.getOrDefault(
                    spec[0],
                    mutableListOf<Catalog.Item>(),
                )!!) {
                    if (!film.description.isEmpty() && (
                            bundledArt.contains(film.id) ||
                                (!film.cinemaLogo.isEmpty() && !film.cinemaBackdrop.isEmpty())
                        )
                    ) {
                        livePromos.add(film)
                    }
                }
            }
            Collections.shuffle(livePromos, java.util.Random(salt))
            livePromos.sortWith(
                java.util.Comparator.comparing<Catalog.Item?, Boolean?>(
                    java.util.function.Function { film: Catalog.Item? ->
                        film!!.cinemaLogo.isEmpty()
                    },
                ),
            )
            livePromos.addAll(promoPool)
            val promos: MutableList<Catalog.Item> =
                CinemaFeed.select(livePromos, 6, ids, titles)
            val ranked: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>(
                    online.getOrDefault(
                        "top",
                        mutableListOf<Catalog.Item>(),
                    ),
                )
            ranked.addAll(bundled["top"].orEmpty())
            val top: MutableList<Catalog.Item> =
                CinemaFeed.select(ranked, 10, ids, titles)
            val sections: MutableList<Shelf> = ArrayList<Shelf>()
            for (spec: Array<String> in CinemaFeed.SECTIONS) {
                val key: String = spec[0]
                val candidates: MutableList<Catalog.Item> =
                    ArrayList<Catalog.Item>(
                        online.getOrDefault(
                            key,
                            mutableListOf<Catalog.Item>(),
                        ),
                    )
                Collections.shuffle(candidates, java.util.Random(salt xor key.hashCode().toLong()))
                val backup: MutableList<Catalog.Item> =
                    ArrayList<Catalog.Item>(bundled.get(key))
                Collections.shuffle(backup, java.util.Random(salt xor key.hashCode().toLong().inv()))
                candidates.addAll(backup)
                val chosen: MutableList<Catalog.Item> =
                    CinemaFeed.select(candidates, 15, ids, titles)
                if (!chosen.isEmpty()) sections.add(Shelf(spec[1], "", "", false, chosen))
            }
            return CinemaFeed(promos, promoPool, top, sections)
        }

        private fun select(
            candidates: MutableList<Catalog.Item>,
            count: Int,
            ids: MutableSet<String?>,
            titles: MutableSet<String?>,
        ): MutableList<Catalog.Item> {
            val chosen: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            for (film: Catalog.Item in candidates) {
                val name: String =
                    film.title
                        .trim { it <= ' ' }
                        .lowercase()
                        .replace('ё', 'е')
                if (name.isEmpty() || ids.contains(film.id) || titles.contains(name)) continue
                ids.add(film.id)
                titles.add(name)
                chosen.add(film)
                if (chosen.size == count) break
            }
            return Collections.unmodifiableList<Catalog.Item>(chosen)
        }
    }
}
