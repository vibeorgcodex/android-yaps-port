package org.vibeorg.yaps;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Selects complete public shelves for a specific medium, independently of personal lists. */
final class DiscoveryShelves {
    static final int MIN_TITLES = 5;

    static List<Catalog.Shelf> compose(int tab, boolean narration, List<Catalog.Shelf> published,
                                      List<Catalog.Shelf> editorial) {
        Map<String,Catalog.Shelf> fallback = new LinkedHashMap<>();
        for (Catalog.Shelf shelf : editorial) {
            List<Catalog.Item> entries = distinct(tab, narration, shelf.items);
            if (entries.size() >= MIN_TITLES) {
                fallback.put(Catalog.normalize(shelf.title), withItems(shelf, entries));
            }
        }
        Map<String,Catalog.Shelf> visible = new LinkedHashMap<>();
        for (Catalog.Shelf shelf : published) {
            String theme = Catalog.normalize(shelf.title);
            List<Catalog.Item> entries = distinct(tab, narration, shelf.items);
            if (entries.isEmpty() || visible.containsKey(theme)) continue;
            Catalog.Shelf local = fallback.get(theme);
            if (entries.size() < MIN_TITLES && local != null && !shelf.ranked) {
                entries.addAll(local.items);
                entries = distinct(tab, narration, entries);
                shelf = new Catalog.Shelf(shelf.title, shelf.source + " · дополнено из редакционной подборки",
                        shelf.url, false, entries);
            }
            // Unrelated editorial cards cannot complete a specialist shelf or a provider chart.
            if (entries.size() >= MIN_TITLES) visible.put(theme, withItems(shelf, entries));
        }
        for (Map.Entry<String,Catalog.Shelf> row : fallback.entrySet()) visible.putIfAbsent(row.getKey(), row.getValue());
        return Collections.unmodifiableList(new ArrayList<>(visible.values()));
    }

    private static List<Catalog.Item> distinct(int tab, boolean narration, List<Catalog.Item> items) {
        Set<String> ids = new HashSet<>(), titles = new HashSet<>();
        List<Catalog.Item> entries = new ArrayList<>();
        for (Catalog.Item item : items) {
            boolean matches = tab == 3 ? (narration ? "audiobook" : "book").equals(item.type) && DiscoveryCatalog.generalBook(item)
                    : tab == 2 ? "movie".equals(item.type) || "series".equals(item.type) : "track".equals(item.type);
            String title = Catalog.normalize(item.title);
            if (matches && !title.isEmpty() && ids.add(item.key()) && titles.add(title)) entries.add(item);
        }
        return entries;
    }

    private static Catalog.Shelf withItems(Catalog.Shelf shelf, List<Catalog.Item> items) {
        return new Catalog.Shelf(shelf.title, shelf.source, shelf.url, shelf.ranked, items);
    }

    static List<Catalog.Shelf> cinemaRows(List<Catalog.Shelf> shelves, List<Catalog.Item> featured) {
        Set<String> shown = new HashSet<>();
        for (Catalog.Item item : featured) shown.add(Catalog.normalize(item.title));
        List<Catalog.Shelf> rows = new ArrayList<>();
        for (Catalog.Shelf shelf : shelves) {
            List<Catalog.Item> unseen = new ArrayList<>();
            for (Catalog.Item item : shelf.items) {
                if (!shown.contains(Catalog.normalize(item.title))) unseen.add(item);
            }
            // A film can legitimately be both a featured release and a family recommendation.
            List<Catalog.Item> items = !shelf.ranked && unseen.size() >= MIN_TITLES ? unseen : shelf.items;
            for (Catalog.Item item : items) shown.add(Catalog.normalize(item.title));
            rows.add(withItems(shelf, items));
        }
        return rows;
    }

    private DiscoveryShelves() {}
}
