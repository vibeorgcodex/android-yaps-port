package org.vibeorg.yaps

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.vibeorg.yaps.Catalog.Shelf
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.ArrayList
import java.util.Collections
import java.util.LinkedHashMap

/** The immutable per-account export, kept apart from the public discovery cache.  */
internal class PersonalCatalog {
    private val shelves: MutableMap<String?, MutableList<Shelf>?> =
        LinkedHashMap<String?, MutableList<Shelf>?>()
    private val children: MutableMap<String?, MutableList<Catalog.Item>?> =
        LinkedHashMap<String?, MutableList<Catalog.Item>?>()
    private val items: MutableMap<String, Catalog.Item> =
        LinkedHashMap<String, Catalog.Item>()
    private val editions: MutableMap<String?, JSONObject?> = LinkedHashMap<String?, JSONObject?>()

    fun edition(item: Catalog.Item): JSONObject? = editions.get(item.key())

    private var contexts: JSONObject? = JSONObject()
    private val nested: MutableMap<String?, MutableList<Catalog.Item>?> =
        LinkedHashMap<String?, MutableList<Catalog.Item>?>()
    private var stations = mutableListOf<Catalog.Item>()

    @JvmField var publicBooks: PublicBookShowcase = PublicBookShowcase()

    @JvmField val storefront: PersonalStorefront

    @JvmField val enabled: Boolean

    @JvmField val name: String

    private constructor() {
        enabled = false
        name = ""
        storefront = PersonalStorefront(null, this)
    }

    @Throws(JSONException::class)
    constructor(pack: JSONObject, packageName: String) {
        val owner: String = pack.getString("ownerUid")
        if (pack.getInt("schemaVersion") != 1 ||
            owner
                .trim { it <= ' ' }
                .isEmpty() || !packageName.endsWith(".personal.u" + PersonalCatalog.accountHash(owner))
        ) {
            throw JSONException(
                "This export does not belong to the installed account",
            )
        }
        publicBooks = PublicBookShowcase.parse(pack.optJSONObject("publicBookShowcase"))
        name = pack.optString("displayName", "").trim { it <= ' ' }
        val all: JSONObject = pack.getJSONObject("shelves")
        for (service: String? in arrayOf<String>("music", "cinema", "books", "audiobooks")) {
            val groups: JSONArray = all.getJSONArray(service)
            val rows: MutableList<Shelf> = ArrayList<Shelf>()
            for (i: Int in 0..<groups.length()) {
                val group: JSONObject = groups.getJSONObject(i)
                rows.add(
                    Shelf(
                        group.optString("id"),
                        group.getString("title"),
                        "",
                        "",
                        group.optBoolean("ranked"),
                        readItems(group.getJSONArray("items")),
                    ),
                )
            }
            shelves.put(service, Collections.unmodifiableList<Shelf>(rows))
        }
        stations = readItems(pack.getJSONArray("stations"))
        val wave: JSONObject? = pack.optJSONObject("musicWave")
        if (wave != null) {
            val allContexts: JSONObject? = wave.optJSONObject("contexts")
            if (allContexts != null) contexts = allContexts
            val keys: MutableIterator<String> = contexts!!.keys()
            while (keys.hasNext()) {
                val id: String = keys.next()
                val context: JSONObject = contexts!!.getJSONObject(id)
                if (!context.has("item")) {
                    continue
                }
                val item: Catalog.Item = Catalog.Item.fromJson(context.getJSONObject("item"))
                if (!("station" == item.type) || !(id == item.id)) throw JSONException("Invalid context identity")
                items.putIfAbsent(item.key(), item)
            }
            val eligible: JSONObject? = wave.optJSONObject("eligibleByContext")
            if (eligible != null) {
                var keys: MutableIterator<String> = eligible.keys()
                while (keys.hasNext()) {
                    val parent: String = keys.next()
                    val ids: JSONArray = eligible.getJSONArray(parent)
                    val choices: MutableList<Catalog.Item> =
                        ArrayList<Catalog.Item>()
                    for (i: Int in 0..<ids.length()) {
                        val entry: Catalog.Item? = items.get("station:" + ids.getString(i))
                        if (entry == null) throw JSONException("Missing nested station")
                        choices.add(entry)
                    }
                    nested.put(parent, Collections.unmodifiableList<Catalog.Item>(choices))
                }
            }
        }
        val members: JSONObject? = pack.optJSONObject("children")
        if (members != null) {
            val keys: MutableIterator<String> = members.keys()
            while (keys.hasNext()) {
                val parent: String = keys.next()
                children.put(parent, readItems(members.getJSONArray(parent)))
            }
        }
        val additional: JSONArray? = pack.optJSONArray("items")
        if (additional != null) readItems(additional)
        storefront = PersonalStorefront(pack.optJSONObject("storefront"), this)
        enabled = true
    }

    @Throws(JSONException::class)
    private fun readItems(source: JSONArray): MutableList<Catalog.Item> {
        val list: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>(source.length())
        for (i: Int in 0..<source.length()) {
            val item: Catalog.Item = Catalog.Item.fromJson(source.getJSONObject(i))
            if (item.id.isEmpty() || item.title.isEmpty()) throw JSONException("Missing catalog identity")
            items.putIfAbsent(item.key(), item)
            val book: JSONObject? = source.getJSONObject(i).optJSONObject("bookDetails")
            if (book != null) editions.putIfAbsent(item.key(), book)
            publicBooks.addOwned(item, book)
            list.add(item)
        }
        return Collections.unmodifiableList<Catalog.Item>(list)
    }

    fun rows(
        tab: Int,
        audio: Boolean,
    ): MutableList<Shelf> {
        val service: String =
            if (tab == 1) {
                "music"
            } else if (tab == 2) {
                "cinema"
            } else if (audio) {
                "audiobooks"
            } else {
                "books"
            }
        return shelves[service] ?: mutableListOf()
    }

    fun items(): MutableList<Catalog.Item> =
        Collections.unmodifiableList<Catalog.Item>(
            ArrayList<Catalog.Item>(
                items.values,
            ),
        )

    fun index(): MutableMap<String, Catalog.Item> = Collections.unmodifiableMap<String, Catalog.Item>(items)

    fun stations(): MutableList<Catalog.Item> = stations

    fun waveContext(station: Catalog.Item?): JSONObject {
        val row: JSONObject? = if (station == null) null else contexts!!.optJSONObject(station.id)
        return if (row == null) JSONObject() else row
    }

    fun nestedStations(station: Catalog.Item?): MutableList<Catalog.Item> = station?.let { nested[it.id] } ?: mutableListOf()

    fun children(parent: Catalog.Item): MutableList<Catalog.Item> = children[parent.key()] ?: mutableListOf()

    companion object {
        private const val ASSET = "asset:///personal/assets/"
        private val FILE: java.util.regex.Pattern =
            java.util.regex.Pattern
                .compile("[a-fA-F0-9]{64}\\.[a-zA-Z0-9]{1,6}")

        @JvmStatic fun load(context: android.content.Context): PersonalCatalog {
            try {
                context.getAssets().open("personal/catalog.json").use { stream ->
                    ByteArrayOutputStream().use { bytes ->
                        val buffer: ByteArray = ByteArray(8192)
                        var count: Int
                        while ((stream.read(buffer).also { count = it }) != -1) {
                            bytes.write(buffer, 0, count)
                        }
                        return PersonalCatalog(JSONObject(bytes.toString("UTF-8")), context.getPackageName())
                    }
                }
            } catch (invalid: IOException) {
                return PersonalCatalog()
            } catch (invalid: JSONException) {
                return PersonalCatalog()
            } catch (invalid: java.lang.IllegalArgumentException) {
                return PersonalCatalog()
            }
        }

        @JvmStatic fun path(url: String?): String {
            if (url == null || !url.startsWith(PersonalCatalog.ASSET)) return ""
            val file: String = url.substring(PersonalCatalog.ASSET.length)
            return if (PersonalCatalog.FILE.matcher(file).matches()) "personal/assets/" + file else ""
        }

        private fun accountHash(uid: String): String {
            try {
                val hash: ByteArray =
                    MessageDigest.getInstance("SHA-256").digest(uid.toByteArray(StandardCharsets.UTF_8))
                val prefix: java.lang.StringBuilder = java.lang.StringBuilder(16)
                for (i: Int in 0..7) {
                    prefix
                        .append(
                            java.lang.Character.forDigit(
                                (hash[i].toInt() ushr 4) and 15,
                                16,
                            ),
                        ).append(java.lang.Character.forDigit(hash[i].toInt() and 15, 16))
                }
                return prefix.toString()
            } catch (unavailable: NoSuchAlgorithmException) {
                throw java.lang.AssertionError(unavailable)
            }
        }
    }
}
