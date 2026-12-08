package org.vibeorg.yaps

import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.ArrayList
import java.util.Comparator
import java.util.HashMap
import java.util.HashSet
import java.util.LinkedHashMap
import java.util.function.BooleanSupplier
import java.util.regex.Matcher
import javax.net.ssl.HttpsURLConnection

internal class Library
    @JvmOverloads
    constructor(
        context: android.content.Context,
        private val catalog: Catalog,
        namespace: String? = "library",
        initialLibrary: Boolean = true,
    ) {
        private val context: android.content.Context
        private val state: SharedPreferences
        private val downloadRoot: File
        private val demo: Boolean

        // A separate namespace also allows isolated instrumentation without touching the user's library.
        init {
            this.context = context.getApplicationContext()
            this.demo = !initialLibrary
            state = context.getSharedPreferences(namespace, android.content.Context.MODE_PRIVATE)
            downloadRoot = File(context.getFilesDir(), namespace + "-downloads")
            synchronized(state) {
                if (!state.contains(Library.RECENT)) {
                    store(
                        Library.RECENT,
                        if (initialLibrary) {
                            Library.initial(
                                catalog.initialRecents()!!,
                                true,
                            )
                        } else {
                            ArrayList<Library.Entry>()
                        },
                    )
                }
                for (history: String? in arrayOf<String>(
                    Library.STARTED_BOOKS,
                    Library.STARTED_FILMS,
                )) {
                    if (!state.contains(history)) store(history, serviceEntries(history!!))
                }
                if (!state.contains(Library.SAVED)) {
                    store(
                        Library.SAVED,
                        if (initialLibrary) {
                            Library.initial(
                                catalog.initialCollection()!!,
                                false,
                            )
                        } else {
                            ArrayList<Library.Entry>()
                        },
                    )
                }
            }
        }

        fun importStorefront(storefront: PersonalStorefront) {
            if (!storefront.supplied) return
            synchronized(state) {
                if (state.getBoolean(Library.IMPORTED_STOREFRONT, false)) return
                val update: SharedPreferences.Editor = state.edit()
                appendImported(update, Library.RECENT, storefront.recent, true)
                appendImported(
                    update,
                    Library.SAVED,
                    storefront.items(PersonalStorefront.Section.FAVORITES),
                    false,
                )
                appendImported(update, Library.HEARD, storefront.history("music"), false)
                appendImported(update, Library.STARTED_BOOKS, storefront.history("books"), false)
                appendImported(update, Library.STARTED_FILMS, storefront.history("cinema"), false)
                update.putBoolean(Library.IMPORTED_STOREFRONT, true).apply()
            }
        }

        private fun appendImported(
            update: SharedPreferences.Editor,
            field: String?,
            imported: MutableList<Catalog.Item>,
            recents: Boolean,
        ) {
            val entries: MutableList<Library.Entry> = load(field)
            val known: MutableSet<String?> = HashSet<String?>()
            for (entry: Library.Entry in entries) known.add(entry.key)
            for (entry: Library.Entry in Library.initial(imported, recents)) {
                if (recents && entries.size >= Library.RECENT_LIMIT) break
                if (known.add(entry.key)) entries.add(entry)
            }
            update.putString(field, Library.encode(entries))
        }

        fun recent(): MutableList<Catalog.Item> {
            synchronized(state) {
                return Library.items(load(Library.RECENT), Library.RECENT_LIMIT)
            }
        }

        // Inherit the old mixed recent history. A long run of music must not evict a book from «Читаю».
        private fun serviceEntries(history: String): MutableList<Library.Entry> {
            if (state.contains(history)) return load(history)
            val entries: MutableList<Library.Entry> = load(Library.RECENT)
            entries.removeIf { entry: Library.Entry? -> !(history == Library.serviceHistory(entry!!.item)) }
            return entries
        }

        fun startedItems(books: Boolean): MutableList<Catalog.Item> {
            synchronized(state) {
                return Library.items(
                    serviceEntries(if (books) Library.STARTED_BOOKS else Library.STARTED_FILMS),
                    Int.MAX_VALUE,
                )
            }
        }

        fun finishedBooks(includeSeeds: Boolean): MutableList<Catalog.Item> {
            synchronized(state) {
                if (state.contains(Library.FINISHED_BOOKS)) {
                    return Library.items(
                        load(Library.FINISHED_BOOKS),
                        Int.MAX_VALUE,
                    )
                }
                val result: MutableList<Catalog.Item> =
                    ArrayList<Catalog.Item>()
                if (includeSeeds) {
                    for (id: String? in arrayOf<String>("gb-E_xrEAAAQBAJ", "gb-JY5EDwAAQBAJ", "gb-6rbPEQAAQBAJ")) {
                        for (item: Catalog.Item in catalog.local()) if (id == item.id) result.add(item)
                    }
                }
                return result
            }
        }

        fun setBookFinished(
            item: Catalog.Item,
            finished: Boolean,
            includeSeeds: Boolean,
        ) {
            synchronized(state) {
                val entries: MutableList<Library.Entry> =
                    Library.initial(finishedBooks(includeSeeds), false)
                val key: String = Library.itemKey(item)
                entries.removeIf { entry: Library.Entry? -> entry!!.key == key }
                if (finished) entries.add(0, Library.Entry(key, persistentItem(item)))
                store(Library.FINISHED_BOOKS, entries)
            }
        }

        fun heard(): MutableList<Catalog.Item> {
            synchronized(state) { return Library.items(heardEntries(), 24) }
        }

        /** Existing profiles inherit the music from their old mixed history on first listen.  */
        private fun heardEntries(): MutableList<Library.Entry> {
            if (state.contains(Library.HEARD)) return load(Library.HEARD)
            val inherited: MutableList<Library.Entry> = load(Library.RECENT)
            inherited.removeIf { entry: Library.Entry? ->
                !(entry!!.item.type == "track") && !(entry.item.type == "artist") &&
                    !(entry.item.type == "album") &&
                    !(entry.item.type == "playlist")
            }
            return inherited
        }

        fun recordHeard(track: Catalog.Item): Boolean {
            if (!(track.type == "track")) return false
            synchronized(state) {
                val history: MutableList<Library.Entry> = heardEntries()
                val key: String = Library.itemKey(track)
                if (!history.isEmpty() && key == Library.itemKey(history.get(0).item)) return false
                history.removeIf { entry: Library.Entry? -> Library.itemKey(entry!!.item) == key }
                history.add(0, Library.Entry(key, persistentItem(track)))
                if (history.size > 24) history.subList(24, history.size).clear()
                store(Library.HEARD, history)
                return true
            }
        }

        fun seedRecents(items: MutableList<Catalog.Item>) {
            synchronized(state) {
                val recent: MutableList<Library.Entry> =
                    Library.initial(items, true)
                store(Library.RECENT, recent)
                for (history: String? in arrayOf<String>(
                    Library.STARTED_BOOKS,
                    Library.STARTED_FILMS,
                )) {
                    val service: MutableList<Library.Entry> =
                        ArrayList<Library.Entry>()
                    for (entry: Library.Entry in recent) {
                        if (history ==
                            Library.serviceHistory(
                                entry.item,
                            )
                        ) {
                            service.add(entry)
                        }
                    }
                    store(history, service)
                }
            }
        }

        fun replaceDemoRecent(items: MutableList<Catalog.Item>) {
            if (!demo) return
            synchronized(state) {
                val edit: SharedPreferences.Editor = state.edit()
                if (!state.contains(Library.HEARD)) {
                    edit.putString(
                        Library.HEARD,
                        Library.encode(heardEntries()),
                    )
                }
                for (history: String? in arrayOf<String>(
                    Library.STARTED_BOOKS,
                    Library.STARTED_FILMS,
                )) {
                    if (!state.contains(history)) {
                        edit.putString(
                            history,
                            Library.encode(serviceEntries(history!!)),
                        )
                    }
                }
                edit
                    .putString(Library.RECENT, Library.encode(Library.initial(items, true)))
                    .apply()
            }
        }

        // The two demo controls are independent. A collection reset must not erase the continue rail.
        fun replaceDemoCollection(populate: Boolean) {
            if (!demo) return
            synchronized(Library.DOWNLOAD_LOCK) {
                synchronized(state) {
                    val edit: SharedPreferences.Editor =
                        state
                            .edit()
                            .remove(Library.HAS_KINO_IMPORT)
                            .remove(Library.KINO_IMPORTED)
                            .remove(Library.GROUPS)
                            .remove(Library.ACTION_COUNT)
                            .putString(Library.DOWNLOADED, "[]")
                            .putString(Library.FINISHED_BOOKS, "[]")
                    for (key: String in state.getAll().keys) {
                        if (key.startsWith(Library.KINO_RATING) || key.startsWith("open-preview:") ||
                            key.startsWith(
                                Library.ACTION,
                            ) ||
                            key.startsWith(Library.MEMBERS) || key.startsWith(Library.GROUP_FILE)
                        ) {
                            edit.remove(key)
                        }
                    }
                    val favorites: MutableList<Library.Entry> =
                        if (populate) {
                            Library.initial(
                                catalog.initialCollection()!!,
                                false,
                            )
                        } else {
                            ArrayList<Library.Entry>()
                        }
                    edit.putString(Library.SAVED, Library.encode(favorites))
                    for (history: String? in arrayOf<String>(
                        Library.STARTED_BOOKS,
                        Library.STARTED_FILMS,
                    )) {
                        val started: MutableList<Library.Entry> =
                            ArrayList<Library.Entry>()
                        if (populate) {
                            for (item: Catalog.Item in catalog.initialRecents()!!) {
                                if (history == Library.serviceHistory(item)) {
                                    started.add(
                                        Library.Entry(
                                            Library.itemKey(item),
                                            item,
                                        ),
                                    )
                                }
                            }
                        }
                        edit.putString(history, Library.encode(started))
                    }
                    edit.apply()
                    // Removing the index first keeps the visible library consistent after interruption.
                    val leftovers: Array<File>? = downloadRoot.listFiles()
                    if (leftovers != null) {
                        for (file: File in leftovers) {
                            if (file.getName().endsWith(".media") || file.getName().endsWith(".part")) file.delete()
                        }
                    }
                }
            }
        }

        fun saved(): MutableList<Catalog.Item> {
            synchronized(state) {
                return Library.items(load(Library.SAVED), Int.MAX_VALUE)
            }
        }

        // Older stores have ordered lists but no cross-source clock. A stable merge retains their
        // order until the next real playback or save establishes which item was touched last.
        fun collectionFavorites(
            started: MutableList<Catalog.Item>,
            saved: MutableList<Catalog.Item>,
        ): MutableList<Catalog.Item> {
            synchronized(state) {
                val unique: MutableMap<String?, Catalog.Item?> =
                    LinkedHashMap<String?, Catalog.Item?>()
                for (item: Catalog.Item in started) {
                    unique.putIfAbsent(
                        Library.itemKey(item),
                        item,
                    )
                }
                for (item: Catalog.Item in saved) unique.putIfAbsent(Library.itemKey(item), item)
                val merged: MutableList<Catalog.Item> =
                    ArrayList<Catalog.Item>(unique.values)
                merged.sortWith(
                    Comparator { a: Catalog.Item?, b: Catalog.Item? ->
                        java.lang.Long.compare(
                            state.getLong(Library.ACTION + Library.itemKey(b!!), 0),
                            state.getLong(Library.ACTION + Library.itemKey(a!!), 0),
                        )
                    },
                )
                return merged
            }
        }

        private fun noteActivity(
            edit: SharedPreferences.Editor,
            item: Catalog.Item,
        ) {
            val revision: Long = state.getLong(Library.ACTION_COUNT, 0) + 1
            edit
                .putLong(Library.ACTION_COUNT, revision)
                .putLong(Library.ACTION + Library.itemKey(item), revision)
        }

        fun hasKinopoiskData(): Boolean = state.getBoolean(Library.HAS_KINO_IMPORT, false)

        fun importedRating(item: Catalog.Item): Int {
            if (!state.getBoolean(Library.HAS_KINO_IMPORT, false)) return 0
            return state.getInt(Library.KINO_RATING + Library.kinoId(item), 0)
        }

        fun importedFilms(): MutableList<Catalog.Item> {
            if (!state.getBoolean(
                    Library.HAS_KINO_IMPORT,
                    false,
                )
            ) {
                return mutableListOf<Catalog.Item>()
            }
            synchronized(state) {
                return Library.items(load(Library.KINO_IMPORTED), Int.MAX_VALUE)
            }
        }

        @Throws(IOException::class)
        fun importKinopoisk(rows: MutableList<KinopoiskImport.Row>) {
            if (rows.isEmpty()) return
            synchronized(state) {
                val saved: MutableList<Library.Entry> = load(Library.SAVED)
                val imported: MutableList<Library.Entry> =
                    load(Library.KINO_IMPORTED)
                val alreadySaved: MutableSet<String?> = HashSet<String?>()
                val alreadyImported: MutableSet<String?> = HashSet<String?>()
                val known: MutableMap<String?, Catalog.Item?> =
                    HashMap<String?, Catalog.Item?>()
                for (item: Catalog.Item in catalog.local()) {
                    val id: String = Library.kinoId(item)
                    if (!id.isEmpty()) known.put(id, item)
                }
                for (entry: Library.Entry in imported) {
                    val id: String = Library.kinoId(entry.item)
                    alreadyImported.add(id)
                    known.put(id, entry.item)
                }
                for (entry: Library.Entry in saved) {
                    val id: String = Library.kinoId(entry.item)
                    alreadySaved.add(id)
                    if (!id.isEmpty()) known.put(id, entry.item)
                }
                val edit: SharedPreferences.Editor = state.edit()
                val added: MutableList<Library.Entry> =
                    ArrayList<Library.Entry>()
                for (row: KinopoiskImport.Row in rows) {
                    var item: Catalog.Item? = known.get(row.id)
                    if (item == null) {
                        val path: String = if ("series" == row.type) "series" else "film"
                        item =
                            Catalog.Item(
                                "kp-" + row.id,
                                row.type,
                                row.title,
                                row.year,
                                "",
                                "https://st.kp.yandex.net/images/film_iphone/iphone360_" + row.id + ".jpg",
                                "",
                                "https://www.kinopoisk.ru/" + path + "/" + row.id + "/",
                            )
                    }
                    val entry: Library.Entry =
                        Library.Entry(Library.itemKey(item), item)
                    if (alreadyImported.add(row.id)) imported.add(entry)
                    if (row.rating == 0 && alreadySaved.add(row.id)) added.add(entry)
                    val key: String = Library.KINO_RATING + row.id
                    if (row.rating > 0 || !state.contains(key)) edit.putInt(key, row.rating)
                }
                if (!added.isEmpty()) {
                    var revision: Long = state.getLong(Library.ACTION_COUNT, 0)
                    for (i: Int in added.indices.reversed()) {
                        edit.putLong(
                            Library.ACTION + added.get(i).key,
                            ++revision,
                        )
                    }
                    edit.putLong(Library.ACTION_COUNT, revision)
                    added.addAll(saved)
                    edit.putString(Library.SAVED, Library.encode(added))
                }
                edit.putString(Library.KINO_IMPORTED, Library.encode(imported))
                if (!edit
                        .putBoolean(Library.HAS_KINO_IMPORT, true)
                        .commit()
                ) {
                    throw IOException("Не удалось сохранить импорт")
                }
            }
        }

        fun downloaded(): MutableList<Catalog.Item> {
            synchronized(state) {
                val result: MutableList<Catalog.Item> =
                    ArrayList<Catalog.Item>()
                val available: MutableSet<String?> = HashSet<String?>()
                for (entry: Library.Entry in load(Library.DOWNLOADED)) {
                    if (downloadedFile(entry.key).length() > 0) {
                        result.add(entry.item)
                        available.add(entry.key)
                    }
                }
                for (group: Library.Entry in load(Library.GROUPS)) {
                    val members: MutableList<Library.Entry> =
                        load(Library.MEMBERS + group.key)
                    if (!members.isEmpty() &&
                        members
                            .stream()
                            .allMatch { entry: Library.Entry? -> available.contains(entry!!.key) }
                    ) {
                        result.add(group.item)
                    }
                }
                return result
            }
        }

        @JvmOverloads
        fun record(
            item: Catalog.Item,
            container: Catalog.Item? = null,
        ) {
            synchronized(state) {
                val entries: MutableList<Library.Entry> = load(Library.RECENT)
                val key: String = Library.recentKey(item, container)
                val service: String? = Library.serviceHistory(item)
                val edit: SharedPreferences.Editor = state.edit()
                if (service != null) {
                    val started: MutableList<Library.Entry> = serviceEntries(service)
                    started.removeIf { entry: Library.Entry? ->
                        Library.itemKey(entry!!.item) ==
                            Library.itemKey(
                                item,
                            )
                    }
                    started.add(0, Library.Entry(Library.itemKey(item), persistentItem(item)))
                    edit.putString(service, Library.encode(started))
                    noteActivity(edit, item)
                }
                entries.removeIf { entry: Library.Entry? -> entry!!.key == key }
                entries.add(0, Library.Entry(key, persistentItem(item)))
                if (entries.size > Library.RECENT_LIMIT) {
                    entries.subList(Library.RECENT_LIMIT, entries.size).clear()
                }
                edit.putString(Library.RECENT, Library.encode(entries)).apply()
            }
        }

        fun clearRecent() {
            synchronized(state) {
                state
                    .edit()
                    .putString(Library.RECENT, "[]")
                    .putString(Library.HEARD, "[]")
                    .putString(Library.STARTED_BOOKS, "[]")
                    .putString(Library.STARTED_FILMS, "[]")
                    .apply()
            }
        }

        fun isSaved(item: Catalog.Item): Boolean {
            synchronized(state) {
                return Library.indexOf(load(Library.SAVED), Library.itemKey(item)) >= 0
            }
        }

        fun toggleSaved(item: Catalog.Item): Boolean {
            synchronized(state) {
                val entries: MutableList<Library.Entry> = load(Library.SAVED)
                val key: String = Library.itemKey(item)
                val index: Int = Library.indexOf(entries, key)
                if (index >= 0) {
                    entries.removeAt(index)
                } else {
                    entries.add(0, Library.Entry(key, persistentItem(item)))
                }
                val edit: SharedPreferences.Editor =
                    state.edit().putString(Library.SAVED, Library.encode(entries))
                if (index < 0 && Library.serviceHistory(item) != null) noteActivity(edit, item)
                edit.apply()
                return index < 0
            }
        }

        fun moveSaved(
            item: Catalog.Item,
            direction: Int,
        ) {
            synchronized(state) {
                val entries: MutableList<Library.Entry> = load(Library.SAVED)
                val position: Int = Library.indexOf(entries, Library.itemKey(item))
                val destination: Int = position + java.lang.Integer.signum(direction)
                if (position >= 0 && destination >= 0 && destination < entries.size && position != destination) {
                    entries.add(destination, entries.removeAt(position))
                    store(Library.SAVED, entries)
                }
            }
        }

        fun canDownload(item: Catalog.Item): Boolean {
            if (Library.isTrackGroup(item)) return true
            if ((catalog.personal == null && OpenMedia.bundledVideoPreview(item)) || OpenMedia.hasBook(item)) return true
            if ("book" == item.type) return !item.text.isEmpty() || !item.description.isEmpty()
            return !PersonalCatalog
                .path(item.media)
                .isEmpty() || (
                item.media.startsWith(Library.BUNDLED_MEDIA) &&
                    Library.MEDIA_FILE
                        .matcher(
                            item.media.substring(Library.BUNDLED_MEDIA.length),
                        ).matches()
            ) ||
                Library.previewUri(item.media) != null
        }

        fun isDownloaded(item: Catalog.Item): Boolean {
            synchronized(state) {
                val key: String = Library.itemKey(item)
                if (Library.isTrackGroup(item)) {
                    val members: MutableList<Library.Entry> =
                        load(Library.MEMBERS + key)
                    return !members.isEmpty() &&
                        members
                            .stream()
                            .allMatch { entry: Library.Entry? -> downloadedFile(entry!!.key).length() > 0 }
                }
                return Library.indexOf(
                    load(Library.DOWNLOADED),
                    key,
                ) >= 0 && downloadedFile(key).length() > 0
            }
        }

        fun playable(item: Catalog.Item): Catalog.Item {
            if ("book" == item.type || Library.isTrackGroup(item)) return item
            synchronized(state) {
                val key: String = Library.itemKey(item)
                val file: File = downloadedFile(key)
                val downloads: MutableList<Library.Entry> =
                    load(Library.DOWNLOADED)
                val index: Int = Library.indexOf(downloads, key)
                if (index < 0 || file.length() <= 0) return item
                var local: Uri = Uri.fromFile(file)
                if (catalog.personal == null && OpenMedia.bundledVideoPreview(downloads.get(index).item)) {
                    // Previous releases cached short iOS animations under the same film IDs.
                    // Only a copy of the indicated open film can carry that film's credit.
                    if (!state.getBoolean("open-preview:" + key, false)) return downloads.get(index).item
                    local = local.buildUpon().fragment(OpenMedia.PREVIEW_FRAGMENT).build()
                }
                return item.withMedia(local.toString())
            }
        }

        fun downloadedBookText(item: Catalog.Item): String {
            if (!("book" == item.type)) return ""
            synchronized(state) {
                if (!isDownloaded(item)) return ""
                try {
                    return String(
                        java.nio.file.Files
                            .readAllBytes(downloadedFile(Library.itemKey(item)).toPath()),
                        java.nio.charset.StandardCharsets.UTF_8,
                    )
                } catch (missing: IOException) {
                    return ""
                }
            }
        }

        // A history or favorite entry must survive deletion of the private download.
        private fun persistentItem(item: Catalog.Item): Catalog.Item {
            if (!item.media.startsWith("file:")) {
                return item
            }
            val entries: MutableList<Library.Entry> = load(Library.DOWNLOADED)
            val index: Int = Library.indexOf(entries, Library.itemKey(item))
            return item.withMedia(if (index >= 0) entries.get(index).item.media else "")
        }

        // Called from an I/O executor. The state lock is held only while publishing the index.
        @Throws(IOException::class)
        fun download(item: Catalog.Item) {
            if (Library.isTrackGroup(item)) {
                val tracks: MutableList<Catalog.Item>? = catalog.children(item)
                downloadGroup(item, tracks!!)
            } else {
                download(item, BooleanSupplier { true })
            }
        }

        fun downloadedMembers(item: Catalog.Item): MutableList<Catalog.Item> {
            if (!Library.isTrackGroup(item)) return mutableListOf<Catalog.Item>()
            synchronized(state) {
                return Library.items(
                    load(Library.MEMBERS + Library.itemKey(item)),
                    Int.MAX_VALUE,
                )
            }
        }

        // Track files are shared across playlists and albums. Publish the group only when its
        // entire known track list is offline. A retry reuses any tracks that already succeeded.
        @Throws(IOException::class)
        fun downloadGroup(
            group: Catalog.Item,
            children: MutableList<Catalog.Item>,
        ) {
            val tracks: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            for (child: Catalog.Item in children) if ("track" == child.type) tracks.add(child)
            val wanted: MutableList<Library.Entry> =
                Library.initial(tracks, false)
            if (wanted.isEmpty()) throw IOException("У подборки нет доступных записей")
            synchronized(Library.DOWNLOAD_LOCK) {
                var ready: Int = 0
                for (entry: Library.Entry in wanted) {
                    if (isDownloaded(entry.item)) {
                        ready++
                        continue
                    }
                    try {
                        val track: Catalog.Item =
                            if (canDownload(entry.item)) entry.item else entry.item.withMedia(catalog.preview(entry.item))
                        if (download(track, BooleanSupplier { true })) {
                            state.edit().putBoolean(Library.GROUP_FILE + entry.key, true).apply()
                            ready++
                        }
                    } catch (ignored: IOException) {
                        // Other titles can still be downloaded. Report the exact partial count below.
                    }
                }
                if (ready != wanted.size) throw IOException("Скачано треков: " + ready + " из " + wanted.size)
                synchronized(state) {
                    val key: String = Library.itemKey(group)
                    val groups: MutableList<Library.Entry> =
                        load(Library.GROUPS)
                    groups.removeIf { e: Library.Entry? -> e!!.key == key }
                    groups.add(0, Library.Entry(key, group))
                    if (!state
                            .edit()
                            .putString(Library.GROUPS, Library.encode(groups))
                            .putString(Library.MEMBERS + key, Library.encode(wanted))
                            .commit()
                    ) {
                        throw IOException("Не удалось сохранить подборку")
                    }
                }
            }
        }

        @Throws(IOException::class)
        fun download(
            item: Catalog.Item,
            stillWanted: BooleanSupplier,
        ): Boolean {
            if (!canDownload(item)) {
                throw IOException("У этого материала нет доступного файла")
            }
            synchronized(Library.DOWNLOAD_LOCK) {
                if (!stillWanted.getAsBoolean() || isDownloaded(item)) return false
                if (!downloadRoot.isDirectory() && !downloadRoot.mkdirs()) {
                    throw IOException("Не удалось создать папку загрузок")
                }
                val available: Long =
                    kotlin.math.min(Library.FILE_LIMIT, Library.LIBRARY_LIMIT - retainedDownloadSize())
                if (available <= 0) {
                    throw IOException("Хранилище загрузок заполнено")
                }
                val temporary: File = File.createTempFile("download-", ".part", downloadRoot)
                val key: String = Library.itemKey(item)
                val destination: File = downloadedFile(key)
                try {
                    if ("book" == item.type) {
                        var text: String = OpenMedia.bookText(context, item)
                        if (text.isEmpty()) text = if (item.text.isEmpty()) item.description else item.text
                        val bytes: ByteArray = text.toByteArray(java.nio.charset.StandardCharsets.UTF_8)
                        if (bytes.size == 0 || bytes.size > available) throw IOException("Текст недоступен")
                        java.nio.file.Files
                            .write(temporary.toPath(), bytes)
                    } else {
                        var source: String? =
                            if (catalog.personal == null && OpenMedia.bundledVideoPreview(item)) OpenMedia.videoSource(item) else item.media
                        if (!source!!.startsWith(Library.BUNDLED_MEDIA) &&
                            PersonalCatalog
                                .path(source)
                                .isEmpty()
                        ) {
                            source = catalog.preview(item)
                        }
                        copyMedia(source!!, temporary, available)
                    }
                    synchronized(state) {
                        if (!stillWanted.getAsBoolean()) return false
                        java.nio.file.Files.move(
                            temporary.toPath(),
                            destination.toPath(),
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                        val entries: MutableList<Library.Entry> =
                            load(Library.DOWNLOADED)
                        entries.removeIf { entry: Library.Entry? -> entry!!.key == key }
                        entries.add(0, Library.Entry(key, item))
                        val edit: SharedPreferences.Editor =
                            state.edit().putString(Library.DOWNLOADED, Library.encode(entries))
                        if (catalog.personal == null && OpenMedia.bundledVideoPreview(item)) {
                            edit.putBoolean(
                                "open-preview:" + key,
                                true,
                            )
                        }
                        if (!edit.commit()) {
                            java.nio.file.Files
                                .deleteIfExists(destination.toPath())
                            throw IOException("Не удалось сохранить список загрузок")
                        }
                    }
                    return true
                } finally {
                    java.nio.file.Files
                        .deleteIfExists(temporary.toPath())
                }
            }
        }

        // Called from an I/O executor. A downloaded item and its favorite marker are independent.
        @Throws(IOException::class)
        fun removeDownload(item: Catalog.Item) {
            synchronized(Library.DOWNLOAD_LOCK) {
                synchronized(state) {
                    val key: String = Library.itemKey(item)
                    if (Library.isTrackGroup(item)) {
                        val members: MutableList<Library.Entry> =
                            load(Library.MEMBERS + key)
                        val groups: MutableList<Library.Entry> =
                            load(Library.GROUPS)
                        groups.removeIf { entry: Library.Entry? -> entry!!.key == key }
                        if (!state
                                .edit()
                                .remove(Library.MEMBERS + key)
                                .putString(Library.GROUPS, Library.encode(groups))
                                .commit()
                        ) {
                            throw IOException("Не удалось удалить подборку")
                        }
                        val shared: MutableSet<String?> = HashSet<String?>()
                        for (group: Library.Entry in groups) {
                            for (entry: Library.Entry in load(
                                Library.MEMBERS + group.key,
                            )) {
                                shared.add(entry.key)
                            }
                        }
                        for (entry: Library.Entry in members) {
                            if (!shared.contains(entry.key) &&
                                state.getBoolean(
                                    Library.GROUP_FILE + entry.key,
                                    false,
                                )
                            ) {
                                removeDownload(entry.item)
                            }
                        }
                        return
                    }
                    java.nio.file.Files
                        .deleteIfExists(downloadedFile(key).toPath())
                    val entries: MutableList<Library.Entry> =
                        load(Library.DOWNLOADED)
                    if (entries.removeIf { entry: Library.Entry? -> entry!!.key == key } &&
                        !state
                            .edit()
                            .remove("open-preview:" + key)
                            .remove(Library.GROUP_FILE + key)
                            .putString(Library.DOWNLOADED, Library.encode(entries))
                            .commit()
                    ) {
                        throw IOException("Не удалось обновить список загрузок")
                    }
                }
            }
        }

        @Throws(IOException::class)
        private fun copyMedia(
            source: String,
            temporary: File?,
            available: Long,
        ) {
            BufferedOutputStream(FileOutputStream(temporary)).use { output ->
                if (source.startsWith(Library.BUNDLED_MEDIA) ||
                    !PersonalCatalog
                        .path(source)
                        .isEmpty()
                ) {
                    context.getAssets().open(source.substring("asset:///".length)).use { input ->
                        Library.copy(input, output, available, -1)
                    }
                } else {
                    Library.copyRemotePreview(source, output, available, 8000, 12000)
                }
            }
        }

        private fun downloadedFile(key: String): File {
            try {
                val bytes: ByteArray =
                    MessageDigest.getInstance("SHA-256").digest(key.toByteArray(StandardCharsets.UTF_8))
                val hex: CharArray = "0123456789abcdef".toCharArray()
                val name: java.lang.StringBuilder = java.lang.StringBuilder(70)
                for (value: Byte in bytes) {
                    name.append(hex[(value.toInt() ushr 4) and 15]).append(hex[value.toInt() and 15])
                }
                return File(downloadRoot, name.toString() + ".media")
            } catch (ex: NoSuchAlgorithmException) {
                throw java.lang.AssertionError(ex)
            }
        }

        // An interrupted process can leave a partial file or a complete file before the index commit.
        @Throws(IOException::class)
        private fun retainedDownloadSize(): Long {
            val indexed: MutableSet<String?> = HashSet<String?>()
            synchronized(state) {
                for (entry: Library.Entry in load(Library.DOWNLOADED)) {
                    indexed.add(downloadedFile(entry.key).getName())
                }
            }
            val files: Array<File>? = downloadRoot.listFiles()
            if (files == null) {
                throw IOException("Не удалось прочитать папку загрузок")
            }
            var total: Long = 0
            for (file: File in files) {
                val name: String = file.getName()
                if ((name.endsWith(".part") || name.endsWith(".media")) && !indexed.contains(name)) {
                    java.nio.file.Files
                        .deleteIfExists(file.toPath())
                } else if (file.isFile()) {
                    total += file.length()
                }
            }
            return total
        }

        private fun load(name: String?): MutableList<Library.Entry> {
            val result: MutableList<Library.Entry> =
                ArrayList<Library.Entry>()
            try {
                val array: JSONArray = JSONArray(state.getString(name, "[]"))
                val seen: MutableSet<String?> = HashSet<String?>()
                for (i: Int in 0..<array.length()) {
                    val row: JSONObject? = array.optJSONObject(i)
                    if (row == null) {
                        continue
                    }
                    try {
                        val item: Catalog.Item = Catalog.Item.fromJson(row.getJSONObject("item"))
                        val key: String =
                            if (Library.RECENT == name) {
                                row.optString(
                                    "key",
                                    Library.recentKey(item, null),
                                )
                            } else {
                                Library.itemKey(item)
                            }
                        if (seen.add(key)) {
                            result.add(Library.Entry(key, item))
                        }
                    } catch (ignored: JSONException) {
                        // An unreadable entry shouldn't hide other entries on the shelf.
                    }
                }
            } catch (ignored: JSONException) {
                // A malformed preference is read as empty; it must not re-seed an existing library.
            }
            return result
        }

        private fun store(
            name: String?,
            entries: MutableList<Library.Entry>,
        ) {
            state.edit().putString(name, Library.encode(entries)).apply()
        }

        private class Entry(
            @JvmField val key: String,
            @JvmField val item: Catalog.Item,
        )

        companion object {
            const val RECENT_LIMIT: Int = 20
            private val FILE_LIMIT = 64L * 1024 * 1024
            private val LIBRARY_LIMIT = 256L * 1024 * 1024
            private const val RECENT = "recent"
            private const val IMPORTED_STOREFRONT = "storefront.initial.v1"
            private const val HEARD = "music.heard"
            private const val SAVED = "saved"
            private const val HAS_KINO_IMPORT = "kinopoisk.hasImports"
            private const val KINO_IMPORTED = "kinopoisk.imported"
            private const val KINO_RATING = "kinopoisk.rating."
            private const val STARTED_BOOKS = "collection.startedBooks"
            private const val STARTED_FILMS = "collection.startedFilms"
            private const val FINISHED_BOOKS = "collection.finishedBooks"
            private const val DOWNLOADED = "downloaded"
            private const val GROUPS = "download.groups"
            private const val MEMBERS = "download.members."
            private const val GROUP_FILE = "download.groupFile."
            private const val ACTION_COUNT = "collection.actionCount"
            private const val ACTION = "collection.action."
            private const val BUNDLED_MEDIA = "asset:///media/"
            val DOWNLOAD_LOCK: Any = Any()
            private val ALBUM_TRACK: java.util.regex.Pattern =
                java.util.regex.Pattern
                    .compile("^dz-(\\d+)-t(\\d+)$")
            private val DEEZER_TRACK: java.util.regex.Pattern =
                java.util.regex.Pattern
                    .compile("^(?:dz-\\d+-t|dz-track-|track-|dz-)?(\\d+)$")
            private val MEDIA_FILE: java.util.regex.Pattern =
                java.util.regex.Pattern
                    .compile("(?:ios/|open/(?:audio|videos)/)?[a-zA-Z0-9_-]+\\.(?:m4a|mp3|mp4|webm|ogg)")

            private val APPLE_MEDIA_FILE: java.util.regex.Pattern =
                java.util.regex.Pattern.compile(
                    ".+\\.(?:m4a|mp3|aac|mp4|m4v|mov)",
                    java.util.regex.Pattern.CASE_INSENSITIVE,
                )

            private fun serviceHistory(item: Catalog.Item): String? =
                when (item.type) {
                    "book", "audiobook" -> STARTED_BOOKS

                    "ott-title", "ott-channel", "ott-collection", "ott-showcase",
                    "video", "movie", "series", "episode",
                    -> STARTED_FILMS

                    else -> null
                }

            private fun kinoId(item: Catalog.Item): String {
                if (!("movie" == item.type || "series" == item.type)) return ""
                val id: String = KinopoiskFilms.id(item)
                return if (id.isEmpty()) "" else id.substring(3)
            }

            fun isTrackGroup(item: Catalog.Item): Boolean = item.media.isEmpty() && ("album" == item.type || "playlist" == item.type)

            @JvmStatic
            @Throws(IOException::class)
            fun copyRemotePreview(
                source: String?,
                output: OutputStream,
                available: Long,
                connectTimeout: Int,
                readTimeout: Int,
            ) {
                var uri: URI? = Library.previewUri(source)
                for (attempt: Int in 0..3) {
                    if (uri == null) {
                        throw IOException("Недопустимый адрес аудио или видео")
                    }
                    val connection: HttpsURLConnection = uri.toURL().openConnection() as HttpsURLConnection
                    try {
                        connection.setInstanceFollowRedirects(false)
                        connection.setUseCaches(false)
                        connection.setConnectTimeout(connectTimeout)
                        connection.setReadTimeout(readTimeout)
                        val status: Int = connection.getResponseCode()
                        val location: String? = connection.getHeaderField("Location")
                        if (status >= 300 && status < 400 && location != null) {
                            try {
                                uri = Library.previewUri(uri.resolve(location).toString())
                            } catch (error: java.lang.IllegalArgumentException) {
                                throw IOException("Сервер вернул некорректный адрес файла", error)
                            }
                            continue
                        }
                        if (status != 200) {
                            throw IOException("Сервер не предоставил файл (HTTP " + status + ")")
                        }
                        val contentType: String = connection.getContentType()
                        if (contentType == null || !Library.mediaType(contentType.lowercase())) {
                            throw IOException("Ответ сервера не содержит аудио или видео")
                        }
                        val expected: Long = connection.getContentLengthLong()
                        if (expected > available) {
                            throw IOException("Недостаточно места для этого файла")
                        }
                        connection.getInputStream().use { input ->
                            Library.copy(input, output, available, expected)
                        }
                        return
                    } finally {
                        connection.disconnect()
                    }
                }
                throw IOException("Слишком много перенаправлений")
            }

            private fun previewUri(source: String?): URI? {
                try {
                    val uri: URI = URI.create(source)
                    var host: String? = uri.getHost()
                    if (!"https".equals(
                            uri.getScheme(),
                            ignoreCase = true,
                        ) || host == null || uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)
                    ) {
                        return null
                    }
                    host = host.lowercase()
                    val applePreview: Boolean =
                        host == "audio-ssl.itunes.apple.com" || host == "video-ssl.itunes.apple.com" ||
                            host == "audio.itunes.apple.com" || host == "video.itunes.apple.com" ||
                            host == "aod.itunes.apple.com" || host.endsWith(".mzstatic.com")
                    if (applePreview && Library.APPLE_MEDIA_FILE.matcher(uri.getPath()).matches()) return uri
                    if (host == "dzcdn.net" || host.endsWith(".dzcdn.net") ||
                        host == "cdn-preview.deezer.com" || host.endsWith(".cdn-preview.deezer.com")
                    ) {
                        return uri
                    }
                    return null
                } catch (invalid: java.lang.IllegalArgumentException) {
                    return null
                }
            }

            private fun mediaType(contentType: String): Boolean =
                contentType.startsWith("audio/") || contentType.startsWith("video/") ||
                    contentType == "application/octet-stream"

            @Throws(IOException::class)
            private fun copy(
                source: InputStream?,
                output: OutputStream,
                available: Long,
                expected: Long,
            ) {
                var written: Long = 0
                val deadline: Long = android.os.SystemClock.elapsedRealtime() + 90000
                BufferedInputStream(source).use { input ->
                    val buffer: ByteArray = ByteArray(16 * 1024)
                    var count: Int
                    while ((input.read(buffer).also { count = it }) >= 0) {
                        written += count.toLong()
                        if (written > available) {
                            throw IOException("Недостаточно места для этого файла")
                        }
                        if (java.lang.Thread
                                .currentThread()
                                .isInterrupted() || android.os.SystemClock.elapsedRealtime() > deadline
                        ) {
                            throw IOException("Истекло время загрузки")
                        }
                        output.write(buffer, 0, count)
                    }
                }
                if (written == 0L || (expected >= 0 && expected != written)) {
                    throw IOException("Сервер передал неполный файл")
                }
            }

            private fun encode(entries: MutableList<Library.Entry>): String {
                val array: JSONArray = JSONArray()
                try {
                    for (entry: Library.Entry in entries) {
                        array.put(JSONObject().put("key", entry.key).put("item", entry.item.toJson()))
                    }
                } catch (ex: JSONException) {
                    throw java.lang.IllegalArgumentException("Cannot encode library item", ex)
                }
                return array.toString()
            }

            private fun initial(
                items: MutableList<Catalog.Item>,
                recents: Boolean,
            ): MutableList<Library.Entry> {
                val entries: MutableList<Library.Entry> =
                    ArrayList<Library.Entry>()
                val seen: MutableSet<String?> = HashSet<String?>()
                for (item: Catalog.Item in items) {
                    if (recents && entries.size >= Library.RECENT_LIMIT) {
                        break
                    }
                    val key: String =
                        if (recents) Library.recentKey(item, null) else Library.itemKey(item)
                    if (seen.add(key)) {
                        entries.add(Library.Entry(key, item))
                    }
                }
                return entries
            }

            private fun items(
                entries: MutableList<Library.Entry>,
                limit: Int,
            ): MutableList<Catalog.Item> {
                val items: MutableList<Catalog.Item> =
                    ArrayList<Catalog.Item>()
                for (entry: Library.Entry in entries) {
                    if (items.size == limit) {
                        break
                    }
                    items.add(entry.item)
                }
                return items
            }

            private fun indexOf(
                entries: MutableList<Library.Entry>,
                key: String?,
            ): Int {
                for (i: Int in entries.indices) {
                    if (entries.get(i).key == key) {
                        return i
                    }
                }
                return -1
            }

            private fun itemKey(item: Catalog.Item): String {
                if ("track" == item.type) {
                    val deezer: Matcher = Library.DEEZER_TRACK.matcher(item.id)
                    if (deezer.matches()) {
                        return "track:dz-" + deezer.group(1)
                    }
                }
                val type: String = if ("series" == item.type) "movie" else item.type
                return type + ":" + item.id
            }

            private fun recentKey(
                item: Catalog.Item,
                container: Catalog.Item?,
            ): String {
                if ("track" == item.type) {
                    if (container != null && (
                            "album" == container.type || "playlist" == container.type ||
                                "audiobook" == container.type || "station" == container.type
                        )
                    ) {
                        return Library.itemKey(container)
                    }
                    val track: Matcher = Library.ALBUM_TRACK.matcher(item.id)
                    if (track.matches()) {
                        return "album:dz-" + track.group(1)
                    }
                }
                return Library.itemKey(item)
            }
        }
    }
