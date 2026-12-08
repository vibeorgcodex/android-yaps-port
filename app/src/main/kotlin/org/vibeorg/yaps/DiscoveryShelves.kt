package org.vibeorg.yaps

import org.vibeorg.yaps.Catalog.Shelf
import java.util.ArrayList
import java.util.Collections
import java.util.HashSet
import java.util.LinkedHashMap

/** Selects complete public shelves for a specific medium, independently of personal lists.  */
internal object DiscoveryShelves {
    const val MIN_TITLES: Int = 5

    @JvmStatic fun compose(
        tab: Int,
        narration: Boolean,
        published: MutableList<Shelf>,
        editorial: MutableList<Shelf>,
    ): MutableList<Shelf> {
        val fallback: MutableMap<String?, Shelf?> = LinkedHashMap<String?, Shelf?>()
        for (shelf: Shelf in editorial) {
            val entries: MutableList<Catalog.Item> =
                DiscoveryShelves.distinct(tab, narration, shelf.items)
            if (entries.size >= DiscoveryShelves.MIN_TITLES) {
                fallback.put(Catalog.normalize(shelf.title), DiscoveryShelves.withItems(shelf, entries))
            }
        }
        val visible: MutableMap<String?, Shelf?> = LinkedHashMap<String?, Shelf?>()
        for (shelf: Shelf in published) {
            var shelf: Shelf = shelf
            val theme: String = Catalog.normalize(shelf.title)
            var entries: MutableList<Catalog.Item> =
                DiscoveryShelves.distinct(tab, narration, shelf.items)
            if (entries.isEmpty() || visible.containsKey(theme)) continue
            val local: Shelf? = fallback.get(theme)
            if (entries.size < DiscoveryShelves.MIN_TITLES && local != null && !shelf.ranked) {
                entries.addAll(local.items)
                entries = DiscoveryShelves.distinct(tab, narration, entries)
                shelf =
                    Shelf(
                        shelf.title,
                        shelf.source + " · дополнено из редакционной подборки",
                        shelf.url,
                        false,
                        entries,
                    )
            }
            // Unrelated editorial cards cannot complete a specialist shelf or a provider chart.
            if (entries.size >= DiscoveryShelves.MIN_TITLES) {
                visible.put(
                    theme,
                    DiscoveryShelves.withItems(shelf, entries),
                )
            }
        }
        for (row: MutableMap.MutableEntry<String?, Shelf?> in fallback.entries) {
            visible.putIfAbsent(
                row.key,
                row.value,
            )
        }
        return Collections.unmodifiableList<Shelf>(ArrayList<Shelf>(visible.values))
    }

    private fun distinct(
        tab: Int,
        narration: Boolean,
        items: MutableList<Catalog.Item>,
    ): MutableList<Catalog.Item> {
        val ids: MutableSet<String?> = HashSet<String?>()
        val titles: MutableSet<String?> = HashSet<String?>()
        val entries: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (item: Catalog.Item in items) {
            val matches: Boolean =
                if (tab == 3) {
                    (if (narration) "audiobook" else "book") == item.type && DiscoveryCatalog.generalBook(item)
                } else {
                    if (tab == 2) {
                        "movie" == item.type || "series" == item.type
                    } else {
                        ("track" == item.type)
                    }
                }
            val title: String = Catalog.normalize(item.title)
            if (matches && !title.isEmpty() && ids.add(item.key()) && titles.add(title)) entries.add(item)
        }
        return entries
    }

    private fun withItems(
        shelf: Shelf,
        items: MutableList<Catalog.Item>,
    ): Shelf = Shelf(shelf.title, shelf.source, shelf.url, shelf.ranked, items)

    @JvmStatic fun cinemaRows(
        shelves: MutableList<Shelf>,
        featured: MutableList<Catalog.Item>,
    ): MutableList<Shelf> {
        val shown: MutableSet<String?> = HashSet<String?>()
        for (item: Catalog.Item in featured) shown.add(Catalog.normalize(item.title))
        val rows: MutableList<Shelf> = ArrayList<Shelf>()
        for (shelf: Shelf in shelves) {
            val unseen: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            for (item: Catalog.Item in shelf.items) {
                if (!shown.contains(Catalog.normalize(item.title))) unseen.add(item)
            }
            // A film can legitimately be both a featured release and a family recommendation.
            val items: MutableList<Catalog.Item> =
                if (!shelf.ranked && unseen.size >= DiscoveryShelves.MIN_TITLES) unseen else shelf.items
            for (item: Catalog.Item in items) shown.add(Catalog.normalize(item.title))
            rows.add(DiscoveryShelves.withItems(shelf, items))
        }
        return rows
    }
}
