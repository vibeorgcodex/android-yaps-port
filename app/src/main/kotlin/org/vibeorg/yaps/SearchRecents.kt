package org.vibeorg.yaps

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException

internal class SearchRecents(
    private val preferences: SharedPreferences,
) {
    fun load(): List<Catalog.Item> {
        val items = LinkedHashMap<String, Catalog.Item>()
        try {
            val saved = JSONArray(preferences.getString(STORE, "[]"))
            for (index in 0 until saved.length()) {
                if (items.size == LIMIT) break
                val row = saved.optJSONObject(index) ?: continue
                try {
                    val item = Catalog.Item.fromJson(row)
                    if (item.id.isNotEmpty() && item.type.isNotEmpty()) items.putIfAbsent(item.key(), item)
                } catch (_: JSONException) {
                    // Read the remaining entries if one row is damaged.
                }
            }
        } catch (_: JSONException) {
            // An unreadable store starts with an empty history.
        } catch (_: ClassCastException) {
            // A preference with the wrong type is also unreadable.
        }
        return items.values.toList()
    }

    fun remember(item: Catalog.Item) {
        val saved = JSONArray()
        for (entry in prepend(load(), item)) saved.put(entry.toJson())
        preferences.edit().putString(STORE, saved.toString()).apply()
    }

    fun clear() {
        preferences
            .edit()
            .remove(STORE)
            .remove(LEGACY_TERMS)
            .apply()
    }

    companion object {
        const val LIMIT = 20
        const val PREVIEW_LIMIT = 12
        private const val STORE = "search_recents"
        private const val LEGACY_TERMS = "search_history"

        @JvmStatic
        fun prepend(
            history: List<Catalog.Item>,
            selected: Catalog.Item,
        ): List<Catalog.Item> =
            buildList(LIMIT) {
                add(selected)
                for (entry in history) {
                    if (size == LIMIT) break
                    if (entry.key() != selected.key()) add(entry)
                }
            }
    }
}
