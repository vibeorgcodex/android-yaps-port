package org.vibeorg.yaps;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class SearchRecents {
    static final int LIMIT = 20;
    static final int PREVIEW_LIMIT = 12;
    private static final String STORE = "search_recents";
    private static final String LEGACY_TERMS = "search_history";

    private final SharedPreferences preferences;

    SearchRecents(SharedPreferences preferences) {
        this.preferences = preferences;
    }

    List<Catalog.Item> load() {
        Map<String, Catalog.Item> items = new LinkedHashMap<>();
        try {
            JSONArray saved = new JSONArray(preferences.getString(STORE, "[]"));
            for (int i = 0; i < saved.length() && items.size() < LIMIT; i++) {
                JSONObject row = saved.optJSONObject(i);
                if (row == null) continue;
                try {
                    Catalog.Item item = Catalog.Item.fromJson(row);
                    if (!item.id.isEmpty() && !item.type.isEmpty()) items.putIfAbsent(item.key(), item);
                } catch (JSONException ignored) {
                    // Read the remaining entries if an individual entry is damaged.
                }
            }
        } catch (JSONException | ClassCastException ignored) {
            // An unreadable store starts with an empty history.
        }
        return new ArrayList<>(items.values());
    }

    void remember(Catalog.Item item) {
        JSONArray saved = new JSONArray();
        for (Catalog.Item entry : prepend(load(), item)) saved.put(entry.toJson());
        preferences.edit().putString(STORE, saved.toString()).apply();
    }

    static List<Catalog.Item> prepend(List<Catalog.Item> history, Catalog.Item selected) {
        List<Catalog.Item> updated = new ArrayList<>(LIMIT);
        updated.add(selected);
        for (Catalog.Item entry : history) {
            if (updated.size() == LIMIT) break;
            if (!entry.key().equals(selected.key())) updated.add(entry);
        }
        return updated;
    }

    void clear() {
        preferences.edit().remove(STORE).remove(LEGACY_TERMS).apply();
    }
}
