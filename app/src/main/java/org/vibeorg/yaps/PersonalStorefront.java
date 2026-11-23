package org.vibeorg.yaps;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The six Home sections and first-run history are separate from the full service catalogs. */
final class PersonalStorefront {
    enum Section {
        FAVORITES("favorites", "Моё избранное", 0), MUSIC("musicForYou", "Музыка для вас", 1),
        BOOKS("booksForYou", "Книги для вас", 3), CINEMA_TOP("cinemaTop", "Топ-10 за месяц Кинопоиска", 2),
        POPULAR_MUSIC("popularMusic", "Популярная музыка", 1), BOOKS_TOP("booksTop", "Топ-10 за месяц книг", 3);
        final String id, title;
        final int service;
        Section(String id, String title, int service) { this.id = id; this.title = title; this.service = service; }
        boolean ranked() { return this == CINEMA_TOP || this == BOOKS_TOP; }
    }

    static final class Progress {
        final int positionMs, durationMs;
        final double fraction;
        Progress(JSONObject ref) {
            durationMs = milliseconds(ref, "durationMs");
            int position = milliseconds(ref, "positionMs");
            double ratio = ref.optDouble("progress", -1);
            fraction = Double.isFinite(ratio) && ratio >= 0 && ratio <= 1 ? ratio
                    : durationMs > 0 && position >= 0 ? Math.min(1d, position / (double) durationMs) : -1;
            positionMs = position >= 0 ? (durationMs > 0 ? Math.min(position, durationMs) : position)
                    : durationMs > 0 && fraction >= 0 ? (int)Math.round(durationMs * fraction) : -1;
        }
        private static int milliseconds(JSONObject row, String key) {
            long value = row.optLong(key, -1);
            return value < 0 ? -1 : (int)Math.min(Integer.MAX_VALUE, value);
        }
    }

    private final Map<Section, List<Catalog.Item>> home = new java.util.EnumMap<>(Section.class);
    private final Map<String, JSONObject> mixMetadata = new HashMap<>();
    private final Map<String, Progress> progress = new HashMap<>();
    private final Map<String,List<Catalog.Item>> histories = new HashMap<>();
    final boolean supplied;
    final List<Catalog.Item> recent, mix;

    PersonalStorefront(JSONObject manifest, PersonalCatalog catalog) {
        supplied = manifest != null && manifest.optInt("version") == 1;
        if (!supplied) {
            recent = Collections.emptyList();
            mix = Collections.emptyList();
            readLegacySections(catalog);
            return;
        }
        Map<String,Catalog.Item> index = catalog.index();
        recent = resolve(manifest.optJSONArray("recently"), index, true, false);
        JSONObject byService = manifest.optJSONObject("serviceHistory");
        if (byService != null) for (String key : new String[]{"cinema","books","music"})
            histories.put(key, resolve(byService.optJSONArray(key), index, true, false));
        mix = resolve(manifest.optJSONArray("mix"), index, false, true);
        JSONArray sections = manifest.optJSONArray("home");
        for (int i = 0; sections != null && i < sections.length(); i++) {
            JSONObject row = sections.optJSONObject(i);
            if (row == null) continue;
            for (Section section : Section.values()) {
                if (!section.id.equals(row.optString("id"))) continue;
                Map<String,Catalog.Item> available = index;
                if (section == Section.BOOKS_TOP) {
                    available = new LinkedHashMap<>(index);
                    for (Catalog.Shelf shelf : catalog.publicBooks.rows(false, true))
                        for (Catalog.Item item : shelf.items) available.putIfAbsent(item.key(), item);
                }
                List<Catalog.Item> items = resolve(row.optJSONArray("items"), available, false, false);
                home.putIfAbsent(section, section.ranked() && items.size() > 10 ? items.subList(0, 10) : items);
                break;
            }
        }
    }

    private void readLegacySections(PersonalCatalog catalog) {
        for (Section section : Section.values()) {
            if (section == Section.FAVORITES) continue;
            for (Catalog.Shelf shelf : catalog.rows(section.service, false)) {
                String title = Catalog.normalize(shelf.title);
                boolean match;
                if (section.ranked()) match = title.contains("месяц") && (shelf.ranked || title.contains("топ"));
                else if (section == Section.POPULAR_MUSIC) match = title.contains("популярн") || title.contains("чарт");
                else match = title.contains("для вас") || title.contains("вам понравится");
                if (!match) continue;
                home.put(section, section.ranked() && shelf.items.size() > 10 ? shelf.items.subList(0, 10) : shelf.items);
                break;
            }
        }
    }

    private List<Catalog.Item> resolve(JSONArray refs, Map<String,Catalog.Item> index, boolean recordHistory, boolean recordMix) {
        if (refs == null || refs.length() == 0) return Collections.emptyList();
        List<Catalog.Item> found = new ArrayList<>(refs.length());
        for (int i = 0; i < refs.length(); i++) {
            JSONObject ref = refs.optJSONObject(i);
            if (ref == null) continue;
            Catalog.Item item = index.get(ref.optString("type") + ":" + ref.optString("id"));
            if (item == null) continue;
            if (recordHistory) {
                Progress p = new Progress(ref);
                if (p.fraction >= 0 || p.positionMs >= 0 || p.durationMs > 0) {
                    progress.putIfAbsent(item.key(), p);
                    int duration = p.durationMs > 0 ? p.durationMs / 1000 : item.duration;
                    int position = p.positionMs >= 0 ? p.positionMs / 1000 :
                            p.fraction >= 0 && duration > 0 ? (int)Math.round(duration * p.fraction) : item.position;
                    item = item.withProgress(position, duration);
                }
            }
            if (recordMix && mixMetadata.putIfAbsent(item.key(), ref) != null) continue;
            found.add(item);
        }
        return Collections.unmodifiableList(found);
    }

    List<Catalog.Item> items(Section section) { return home.getOrDefault(section, Collections.emptyList()); }
    List<Catalog.Item> history(String service) { return histories.getOrDefault(service, Collections.emptyList()); }
    Progress progress(Catalog.Item item) { return progress.get(item.key()); }
    JSONObject mixEntry(Catalog.Item item) { return item == null ? null : mixMetadata.get(item.key()); }
}
