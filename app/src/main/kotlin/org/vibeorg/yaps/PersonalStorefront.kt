package org.vibeorg.yaps

import org.json.JSONArray
import org.json.JSONObject
import org.vibeorg.yaps.Catalog.Shelf
import java.util.ArrayList
import java.util.Collections
import java.util.EnumMap
import java.util.HashMap
import java.util.LinkedHashMap

/** The six Home sections and first-run history are separate from the full service catalogs.  */
internal class PersonalStorefront(
    manifest: JSONObject?,
    catalog: PersonalCatalog,
) {
    internal enum class Section(
        @JvmField val id: String,
        @JvmField val title: String,
        @JvmField val service: Int,
    ) {
        FAVORITES("favorites", "Моё избранное", 0),
        MUSIC("musicForYou", "Музыка для вас", 1),
        BOOKS("booksForYou", "Книги для вас", 3),
        CINEMA_TOP("cinemaTop", "Топ-10 за месяц Кинопоиска", 2),
        POPULAR_MUSIC("popularMusic", "Популярная музыка", 1),
        BOOKS_TOP("booksTop", "Топ-10 за месяц книг", 3),
        ;

        fun ranked(): Boolean = this == PersonalStorefront.Section.CINEMA_TOP || this == PersonalStorefront.Section.BOOKS_TOP
    }

    internal class Progress(
        ref: JSONObject,
    ) {
        @JvmField val positionMs: Int

        @JvmField val durationMs: Int

        @JvmField val fraction: Double

        init {
            durationMs = PersonalStorefront.Progress.milliseconds(ref, "durationMs")
            val position: Int =
                PersonalStorefront.Progress.milliseconds(ref, "positionMs")
            val ratio: Double = ref.optDouble("progress", -1.0)
            fraction =
                if (java.lang.Double.isFinite(ratio) && ratio >= 0 && ratio <= 1) {
                    ratio
                } else {
                    if (durationMs > 0 && position >= 0) {
                        kotlin.math.min(1.0, position / durationMs.toDouble())
                    } else {
                        -1.0
                    }
                }
            positionMs =
                if (position >= 0) {
                    (if (durationMs > 0) kotlin.math.min(position, durationMs) else position)
                } else {
                    if (durationMs > 0 && fraction >= 0) {
                        java.lang.Math
                            .round(durationMs * fraction)
                            .toInt()
                    } else {
                        -1
                    }
                }
        }

        companion object {
            private fun milliseconds(
                row: JSONObject,
                key: String?,
            ): Int {
                val value: Long = row.optLong(key, -1)
                return if (value < 0) -1 else kotlin.math.min(Int.MAX_VALUE.toLong(), value).toInt()
            }
        }
    }

    private val home: MutableMap<PersonalStorefront.Section, MutableList<Catalog.Item>?> =
        EnumMap<PersonalStorefront.Section, MutableList<Catalog.Item>?>(
            PersonalStorefront.Section::class.java,
        )
    private val mixMetadata: MutableMap<String?, JSONObject?> = HashMap<String?, JSONObject?>()
    private val progress: MutableMap<String?, PersonalStorefront.Progress?> =
        HashMap<String?, PersonalStorefront.Progress?>()
    private val histories: MutableMap<String?, MutableList<Catalog.Item>?> =
        HashMap<String?, MutableList<Catalog.Item>?>()

    @JvmField val supplied: Boolean

    @JvmField val recent: MutableList<Catalog.Item>

    @JvmField val mix: MutableList<Catalog.Item>

    init {
        supplied = manifest != null && manifest.optInt("version") == 1
        if (!supplied || manifest == null) {
            recent = mutableListOf<Catalog.Item>()
            mix = mutableListOf<Catalog.Item>()
            readLegacySections(catalog)
        } else {
            val index: Map<String, Catalog.Item> = catalog.index()
            recent = resolve(manifest.optJSONArray("recently"), index, true, false)
            val byService: JSONObject? = manifest.optJSONObject("serviceHistory")
            if (byService != null) {
                for (key: String? in arrayOf<String>("cinema", "books", "music")) {
                    histories.put(
                        key,
                        resolve(byService.optJSONArray(key), index, true, false),
                    )
                }
            }
            mix = resolve(manifest.optJSONArray("mix"), index, false, true)
            val sections: JSONArray? = manifest.optJSONArray("home")
            var i: Int = 0
            while (sections != null && i < sections.length()) {
                val row: JSONObject? = sections.optJSONObject(i)
                if (row == null) {
                    i++
                    continue
                }
                for (section: PersonalStorefront.Section in PersonalStorefront.Section.entries) {
                    if (!(section.id == row.optString("id"))) continue
                    var available: Map<String, Catalog.Item> = index
                    if (section == PersonalStorefront.Section.BOOKS_TOP) {
                        val combined = LinkedHashMap(index)
                        for (shelf in catalog.publicBooks.rows(false, true)) {
                            for (item in shelf.items) combined.putIfAbsent(item.key(), item)
                        }
                        available = combined
                    }
                    val items: MutableList<Catalog.Item> =
                        resolve(row.optJSONArray("items"), available, false, false)
                    home.putIfAbsent(section, if (section.ranked() && items.size > 10) items.subList(0, 10) else items)
                    break
                }
                i++
            }
        }
    }

    private fun readLegacySections(catalog: PersonalCatalog) {
        for (section: PersonalStorefront.Section in PersonalStorefront.Section.entries) {
            if (section == PersonalStorefront.Section.FAVORITES) continue
            for (shelf: Shelf in catalog.rows(section.service, false)) {
                val title: String = Catalog.normalize(shelf.title)
                val match: Boolean
                if (section.ranked()) {
                    match = title.contains("месяц") && (shelf.ranked || title.contains("топ"))
                } else if (section == PersonalStorefront.Section.POPULAR_MUSIC) {
                    match =
                        title.contains("популярн") || title.contains("чарт")
                } else {
                    match = title.contains("для вас") || title.contains("вам понравится")
                }
                if (!match) continue
                home.put(
                    section,
                    if (section.ranked() && shelf.items.size > 10) shelf.items.subList(0, 10) else shelf.items,
                )
                break
            }
        }
    }

    private fun resolve(
        refs: JSONArray?,
        index: Map<String, Catalog.Item>,
        recordHistory: Boolean,
        recordMix: Boolean,
    ): MutableList<Catalog.Item> {
        if (refs == null || refs.length() == 0) return mutableListOf<Catalog.Item>()
        val found: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>(refs.length())
        for (i: Int in 0..<refs.length()) {
            val ref: JSONObject? = refs.optJSONObject(i)
            if (ref == null) continue
            var item: Catalog.Item? = index.get(ref.optString("type") + ":" + ref.optString("id"))
            if (item == null) continue
            if (recordHistory) {
                val p: PersonalStorefront.Progress = PersonalStorefront.Progress(ref)
                if (p.fraction >= 0 || p.positionMs >= 0 || p.durationMs > 0) {
                    progress.putIfAbsent(item.key(), p)
                    val duration: Int = if (p.durationMs > 0) p.durationMs / 1000 else item.duration
                    val position: Int =
                        if (p.positionMs >= 0) {
                            p.positionMs / 1000
                        } else if (p.fraction >= 0 && duration > 0) {
                            java.lang.Math
                                .round(
                                    duration * p.fraction,
                                ).toInt()
                        } else {
                            item.position
                        }
                    item = item.withProgress(position, duration)
                }
            }
            if (recordMix && mixMetadata.putIfAbsent(item.key(), ref) != null) continue
            found.add(item)
        }
        return Collections.unmodifiableList<Catalog.Item>(found)
    }

    fun items(section: PersonalStorefront.Section?): MutableList<Catalog.Item> = home[section] ?: mutableListOf()

    fun history(service: String?): MutableList<Catalog.Item> = histories[service] ?: mutableListOf()

    fun progress(item: Catalog.Item): PersonalStorefront.Progress? = progress.get(item.key())

    fun mixEntry(item: Catalog.Item?): JSONObject? = if (item == null) null else mixMetadata.get(item.key())
}
