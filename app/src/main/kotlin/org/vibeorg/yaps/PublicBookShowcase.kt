package org.vibeorg.yaps

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.vibeorg.yaps.Catalog.Shelf
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.ArrayList
import java.util.LinkedHashMap
import java.util.function.IntPredicate
import java.util.regex.Matcher

/** An explicitly anonymous shelf snapshot; its editions cannot supply personal recommendations or playback.  */
internal class PublicBookShowcase {
    private val editions: MutableMap<String?, JSONObject?> = LinkedHashMap<String?, JSONObject?>()
    private val items: MutableMap<String?, Catalog.Item?> =
        LinkedHashMap<String?, Catalog.Item?>()
    private val sections: MutableList<Shelf> = ArrayList<Shelf>()

    private val groups: MutableMap<String?, JSONObject?> = LinkedHashMap<String?, JSONObject?>()
    private val roots: MutableList<String?> = ArrayList<String?>()
    private val owned: MutableMap<String?, Catalog.Item?> =
        LinkedHashMap<String?, Catalog.Item?>()

    fun roots(): MutableList<String?> = ArrayList<String?>(roots)

    fun group(key: String?): JSONObject? = groups.get(key)

    fun groupTitle(key: String?): String? {
        val row: JSONObject? = groups.get(key)
        if (row == null) return ""
        val title: String = row.optString("title")
        return PublicBookShowcase.displayTitle(title, "Подборка книг")
    }

    fun resource(key: String?): Catalog.Item? = items.get(key)

    fun groupRows(
        key: String?,
        general: Boolean,
    ): MutableList<Shelf> {
        val rows: MutableList<Shelf> = ArrayList<Shelf>()
        val group: JSONObject? = groups.get(key)
        val sections: JSONArray? = if (group == null) null else group.optJSONArray("sections")
        if (sections == null) return rows
        for (i: Int in 0..<sections.length()) {
            val section: JSONObject? = sections.optJSONObject(i)
            if (section == null) continue
            val cards: MutableList<Catalog.Item> =
                placements(section.optJSONArray("items"), general)
            val heading: String? =
                PublicBookShowcase.displayTitle(section.optString("title"), "Подборка книг")
            if (!cards.isEmpty()) {
                rows.add(
                    Shelf(
                        heading,
                        PublicBookShowcase.TITLE,
                        PublicBookShowcase.SOURCE,
                        false,
                        cards,
                    ),
                )
            }
        }
        return rows
    }

    fun placements(
        refs: JSONArray?,
        general: Boolean,
    ): MutableList<Catalog.Item> {
        val cards: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        if (refs != null) {
            for (j: Int in 0..<refs.length()) {
                val item: Catalog.Item? = items.get(refs.optString(j))
                if (item != null && (!general || general(item))) cards.add(item)
            }
        }
        return cards
    }

    private fun general(item: Catalog.Item): Boolean = !edition(item)!!.optString("age").matches(".*\\b18\\+?.*".toRegex())

    fun addOwned(
        item: Catalog.Item,
        info: JSONObject?,
    ) {
        if (!("book" == item.type || "audiobook" == item.type) ||
            (item.media.isEmpty() && !item.text.startsWith("asset:///personal/assets/"))
        ) {
            return
        }
        var uuid: String? = if (info == null) "" else info.optString("uuid")
        val urlId: String? = PublicBookShowcase.canonicalEdition(item.url, item.type)
        if (!uuid!!.isEmpty() && !urlId!!.isEmpty() && !(uuid == urlId)) return
        if (uuid.isEmpty()) uuid = urlId
        if (!uuid!!.isEmpty()) owned.putIfAbsent(item.type + ":" + uuid, item)
    }

    fun ownedEdition(item: Catalog.Item?): Catalog.Item? {
        if (!contains(item)) return null
        val copy: Catalog.Item? =
            owned.get(item!!.type + ":" + item.id.substring("bookmate-".length))
        return if (copy != null) {
            copy
        } else {
            owned.get(
                item.type + ":" +
                    PublicBookShowcase.canonicalEdition(
                        item.url,
                        item.type,
                    ),
            )
        }
    }

    fun editionLink(item: Catalog.Item?): String {
        if (!contains(item) || !("book" == item!!.type || "audiobook" == item.type)) return ""
        if (!item.url.isEmpty()) return item.url
        return "https://books.yandex.ru/" + item.type + "s/" + item.id.substring("bookmate-".length)
    }

    fun rows(
        audio: Boolean,
        general: Boolean,
    ): MutableList<Shelf> {
        val result: MutableList<Shelf> = ArrayList<Shelf>()
        val type: String = if (audio) "audiobook" else "book"
        for (shelf: Shelf in sections) {
            val selected: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            for (item: Catalog.Item in shelf.items) {
                if (type == item.type && (!general || general(item))) selected.add(item)
            }
            if (!selected.isEmpty()) {
                result.add(
                    Shelf(
                        PublicBookShowcase.displayTitle(
                            shelf.title!!,
                            if (audio) "Аудиокниги" else "Подборка книг",
                        ),
                        PublicBookShowcase.TITLE,
                        PublicBookShowcase.SOURCE,
                        false,
                        selected,
                    ),
                )
            }
        }
        for (groupKey: String? in groups.keys) {
            for (group: Shelf in groupRows(groupKey, general)) {
                val cards: MutableList<Catalog.Item> =
                    ArrayList<Catalog.Item>()
                for (item: Catalog.Item in group.items) {
                    val effective: Catalog.Item? =
                        if (type == item.type) item else resource(edition(item)!!.optString("target"))
                    if (effective != null && type == effective.type && (!general || general(effective))) {
                        cards.add(
                            effective,
                        )
                    }
                }
                if (cards.isEmpty()) continue
                val duplicate: Boolean = result.stream().anyMatch { row: Shelf? -> row!!.title == group.title }
                if (!duplicate) {
                    result.add(
                        Shelf(
                            group.title,
                            PublicBookShowcase.TITLE,
                            PublicBookShowcase.SOURCE,
                            false,
                            cards,
                        ),
                    )
                }
            }
        }
        return result
    }

    fun contains(item: Catalog.Item?): Boolean =
        item != null && PublicBookShowcase.SOURCE == item.source && editions.containsKey(item.key())

    fun edition(item: Catalog.Item): JSONObject? = editions.get(item.key())

    companion object {
        const val TITLE: String = "Витрина Яндекс Книг"
        private const val SOURCE = "https://api.bookmate.ru/api/v6/showcases/ru/root_navigation"
        private const val COVER_PATH = "public_books/covers/"
        private val FILE: java.util.regex.Pattern =
            java.util.regex.Pattern
                .compile("[0-9a-f]{64}\\.(?:webp|png|jpg)")

        fun stock(context: android.content.Context): PublicBookShowcase {
            try {
                context.getAssets().open("public_books/catalog.json").use { input ->
                    ByteArrayOutputStream().use { bytes ->
                        val chunk: ByteArray = ByteArray(8192)
                        var n: Int
                        while ((input.read(chunk).also { n = it }) != -1) {
                            bytes.write(chunk, 0, n)
                        }
                        return PublicBookShowcase.parse(JSONObject(bytes.toString("UTF-8")))
                    }
                }
            } catch (invalid: IOException) {
                return PublicBookShowcase()
            } catch (invalid: JSONException) {
                return PublicBookShowcase()
            }
        }

        @JvmStatic
        @Throws(JSONException::class)
        fun parse(data: JSONObject?): PublicBookShowcase {
            val result: PublicBookShowcase = PublicBookShowcase()
            if (data == null) return result
            if (data.getInt("schemaVersion") != 1 || !("anonymous" == data.getString("mode")) ||
                !(
                    "ru" ==
                        data.getString(
                            "language",
                        )
                ) || data.has("ownerUid")
            ) {
                throw JSONException("Invalid public showcase")
            }
            val editorial: JSONObject? = data.optJSONObject("editorial")
            val resources: JSONArray = data.getJSONArray("items")
            val names: MutableMap<String?, String?> = LinkedHashMap<String?, String?>()
            for (i: Int in 0..<resources.length()) {
                val record: JSONObject = resources.getJSONObject(i)
                names.put(record.getString("type") + ":" + record.getString("id"), record.optString("title"))
            }
            for (i: Int in 0..<resources.length()) {
                val resource: JSONObject = resources.getJSONObject(i)
                val type: String = resource.getString("type")
                if (!(
                        (
                            editorial != null &&
                                type.matches(
                                    "[A-Za-z][A-Za-z0-9_-]{0,63}".toRegex(),
                                )
                        ) || "book" == type || "audiobook" == type
                    ) ||
                    !resource.getString("id").matches("bookmate-[A-Za-z0-9_.-]{1,160}".toRegex())
                ) {
                    throw JSONException("Invalid public edition")
                }
                val values: JSONObject =
                    JSONObject(resource.toString()).put("source", PublicBookShowcase.SOURCE)
                if (values.optString("title").isEmpty() || (
                        !("book" == type || "audiobook" == type) &&
                            values.optString("title").equals("Featured Post", ignoreCase = true)
                    )
                ) {
                    val nested: String? = names.get(resource.optString("target"))
                    values.put(
                        "title",
                        if (nested != null && !nested.isEmpty()) nested else PublicBookShowcase.kindName(type),
                    )
                }
                if (values
                        .optString("subtitle")
                        .isEmpty() && !("book" == type || "audiobook" == type)
                ) {
                    values.put("subtitle", PublicBookShowcase.kindName(type))
                }
                values.remove("media")
                values.remove("text")
                values.remove("textAsset")
                val item: Catalog.Item = Catalog.Item.fromJson(values)
                result.editions.put(item.key(), resource)
                result.items.put(item.key(), item)
            }
            val shelves: JSONArray = data.getJSONArray("shelves")
            for (i: Int in 0..<shelves.length()) {
                val shelf: JSONObject = shelves.getJSONObject(i)
                val placements: MutableList<Catalog.Item> =
                    ArrayList<Catalog.Item>()
                val keys: JSONArray = shelf.getJSONArray("items")
                for (j: Int in 0..<keys.length()) {
                    val item: Catalog.Item? = result.items.get(keys.getString(j))
                    if (item == null) throw JSONException("Unknown public edition")
                    placements.add(item)
                }
                result.sections.add(
                    Shelf(
                        shelf.getString("title"),
                        PublicBookShowcase.TITLE,
                        PublicBookShowcase.SOURCE,
                        false,
                        placements,
                    ),
                )
            }
            if (editorial != null) {
                val shows: JSONArray = editorial.getJSONArray("showcases")
                val rootKeys: JSONArray = editorial.getJSONArray("roots")
                for (i: Int in 0..<shows.length()) {
                    val g: JSONObject = shows.getJSONObject(i)
                    result.groups.put(g.getJSONArray("key").toString(), g)
                }
                for (i: Int in 0..<rootKeys.length()) result.roots.add(rootKeys.getJSONArray(i).toString())
            }
            return result
        }

        @JvmStatic
        fun displayTitle(
            value: String,
            fallback: String?,
        ): String? {
            val title: String = value.trim { it <= ' ' }
            val hasCyrillic: Boolean =
                title.codePoints().anyMatch(
                    IntPredicate { codePoint: Int ->
                        java.lang.Character.UnicodeScript
                            .of(codePoint) ==
                            java.lang.Character.UnicodeScript.CYRILLIC
                    },
                )
            if (!hasCyrillic) {
                when (title.lowercase()) {
                    "featured post" -> return "Рекомендуем"
                    "new releases" -> return "Новинки"
                    "popular" -> return "Популярное"
                    "bestsellers" -> return "Бестселлеры"
                    else -> return fallback
                }
            }
            return title
        }

        fun kindName(type: String): String {
            when (type) {
                "book" -> return "Книга"
                "audiobook" -> return "Аудиокнига"
                "post_v6" -> return "Публикация"
                "series", "serial", "book_series" -> return "Серия"
                "bookshelf", "shelf" -> return "Полка"
                "collection" -> return "Подборка"
                "comic", "comicbook" -> return "Комикс"
                "author" -> return "Автор"
                "publisher" -> return "Издательство"
                "podcast" -> return "Подкаст"
                "podcast_episode" -> return "Эпизод подкаста"
                else -> return "Подборка"
            }
        }

        fun canonicalEdition(
            url: String?,
            type: String?,
        ): String? {
            try {
                val value: URI = URI(url)
                val host: String? = value.getHost()
                if (!"https".equals(
                        value.getScheme(),
                        ignoreCase = true,
                    ) || host == null || value.getUserInfo() != null ||
                    !host.matches("(?i)(?:www\\.)?bookmate\\.(?:com|ru)|books\\.yandex\\.ru".toRegex())
                ) {
                    return ""
                }
                val match: Matcher =
                    java.util.regex.Pattern
                        .compile("/(books|audiobooks)/([A-Za-z0-9_.-]{1,160})/?")
                        .matcher(value.getPath())
                return if (match.matches() && match.group(1) == type + "s") match.group(2) else ""
            } catch (invalid: URISyntaxException) {
                return ""
            }
        }

        fun path(key: String): String {
            val prefix: String = "///" + PublicBookShowcase.COVER_PATH
            if (!key.startsWith(prefix)) return ""
            val name: String = key.substring(prefix.length)
            return if (PublicBookShowcase.FILE
                    .matcher(name)
                    .matches()
            ) {
                PublicBookShowcase.COVER_PATH + name
            } else {
                ""
            }
        }
    }
}
