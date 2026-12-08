package org.vibeorg.yaps

import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.View.OnLongClickListener
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.ArrayList
import java.util.LinkedHashMap
import java.util.function.BiConsumer
import java.util.function.IntConsumer

/** Collection destinations share the same shelves, covers and rows as their parent.  */
internal class CollectionPage(
    private val host: MainActivity,
    catalog: Catalog,
    library: Library,
    route: String?,
    shelf: Int,
    shelfItems: MutableList<Catalog.Item>,
    ownPlaylists: MutableList<Catalog.Item>,
) : ScrollView(host) {
    private val ui: IosShelfUi
    private val shelves: CatalogShelves
    private val catalog: Catalog
    private val library: Library
    private val shelf: Int
    private val route: String?
    private val body: LinearLayout
    private val shelfItems: MutableList<Catalog.Item>
    private val ownPlaylists: MutableList<Catalog.Item>
    private var tracks: MutableList<Catalog.Item> =
        mutableListOf<Catalog.Item>()
    private var trackActions: LinearLayout? = null

    init {
        this.ui = IosShelfUi(host)
        this.shelves = CatalogShelves(host)
        this.catalog = catalog
        this.library = library
        this.route = route
        this.shelf = shelf
        this.shelfItems = shelfItems
        this.ownPlaylists = ownPlaylists
        setVerticalScrollBarEnabled(false)
        setBackgroundColor(android.graphics.Color.BLACK)
        body = ui.column()
        body.setPadding(0, if (hasHero()) 0 else ui.dp(8f), 0, host.chromeClearance() + ui.dp(16f))
        addView(body, FrameLayout.LayoutParams(-1, -2))
        setTag(CollectionPage.title(route, shelf))
        setTag(R.id.collection_route, route)
        if (shelf == 0 && ("cinema" == route || "books" == route)) {
            drawService()
        } else if (isTracks()) {
            drawTracks()
        } else if (shelf == 0 && ("my_playlists" == route || "playlist" == route)) {
            drawPlaylists()
        } else {
            drawTable(items(route))
        }
    }

    private fun isTracks(): Boolean = "track" == route

    fun hasHero(): Boolean = shelf == 0 && isTracks()

    private fun section(
        source: MutableList<Catalog.Item>,
        kind: CollectionView.Section?,
    ): MutableList<Catalog.Item> {
        val items: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (item: Catalog.Item in source) {
            if (kind ==
                CollectionView.Section.forItem(
                    item,
                )
            ) {
                items.add(item)
            }
        }
        return items
    }

    private fun items(group: String?): MutableList<Catalog.Item> {
        when (group) {
            CollectionPage.LATER, "cinema" -> {
                return section(
                    shelfItems,
                    CollectionView.Section.CINEMA,
                )
            }

            CollectionPage.PURCHASES -> {
                val purchases: MutableList<Catalog.Item> =
                    ArrayList<Catalog.Item>()
                if (!host.isDemoMode) {
                    for (id: String? in arrayOf<String>("kp-1262160", "kp-1143242", "kp-447301", "kp-342")) {
                        for (item: Catalog.Item in catalog.local()) {
                            if (id == item.id) {
                                purchases.add(
                                    item,
                                )
                            }
                        }
                    }
                }
                return purchases
            }

            CollectionPage.READING -> {
                val reading: MutableList<Catalog.Item> = library.startedItems(true)
                reading.removeIf { book -> host.isBookFinished(book) }
                return reading
            }

            CollectionPage.FINISHED -> {
                val finished: MutableMap<String?, Catalog.Item?> =
                    LinkedHashMap<String?, Catalog.Item?>()
                for (item: Catalog.Item in library.startedItems(true)) {
                    if (host.finishedWholeText(item)) finished.put(item.key(), item)
                }
                for (item: Catalog.Item in library.finishedBooks(!host.isDemoMode)) {
                    finished.putIfAbsent(
                        item.key(),
                        item,
                    )
                }
                return ArrayList<Catalog.Item>(finished.values)
            }

            CollectionPage.TO_READ, "books" -> {
                return section(
                    shelfItems,
                    CollectionView.Section.BOOKS,
                )
            }

            "track", "music" -> {
                return section(shelfItems, CollectionView.Section.TRACKS)
            }

            "my_playlists" -> {
                if (shelf == 0) return ownPlaylists
                val playlists: MutableList<Catalog.Item> =
                    section(shelfItems, CollectionView.Section.PLAYLISTS)
                if (shelf == 0) playlists.removeIf { item: Catalog.Item? -> item!!.id.startsWith("own-") }
                return playlists
            }

            "playlist" -> {
                val playlists: MutableList<Catalog.Item> =
                    section(shelfItems, CollectionView.Section.PLAYLISTS)
                if (shelf == 0) playlists.removeIf { item: Catalog.Item? -> item!!.id.startsWith("own-") }
                return playlists
            }

            "artist" -> {
                return section(shelfItems, CollectionView.Section.ARTISTS)
            }

            "album" -> {
                return section(shelfItems, CollectionView.Section.ALBUMS)
            }

            else -> {
                return mutableListOf<Catalog.Item>()
            }
        }
    }

    private fun drawService() {
        if ("cinema" == route) {
            val watching: MutableList<Catalog.Item> = library.startedItems(false)
            watching.removeIf { item -> host.movieFraction(item) >= 1 }
            drawRail("Смотрю", null, watching)
            drawRail(
                CollectionPage.title(CollectionPage.LATER, shelf),
                CollectionPage.LATER,
                items(CollectionPage.LATER),
            )
            drawRail(
                CollectionPage.title(CollectionPage.PURCHASES, shelf),
                CollectionPage.PURCHASES,
                items(CollectionPage.PURCHASES),
            )
        } else {
            for (section: String? in arrayOf<String>(
                CollectionPage.READING,
                CollectionPage.TO_READ,
                CollectionPage.FINISHED,
            )) {
                drawRail(CollectionPage.title(section!!, shelf), section, items(section))
            }
        }
    }

    private fun drawRail(
        heading: String?,
        child: String?,
        items: MutableList<Catalog.Item>,
    ) {
        val watching: Boolean = child == null
        ui.heading(
            body,
            heading,
            if (watching) null else Runnable { host.openCollectionRoute(child, false) },
            16,
            12,
        )
        if (items.isEmpty()) {
            empty()
            return
        }
        body.addView(
            ui.rail(
                16,
                8,
                BiConsumer { row: LinearLayout?, viewport: Float? ->
                    val books: Boolean =
                        CollectionPage.READING == child || CollectionPage.TO_READ == child || CollectionPage.FINISHED == child
                    val slot: Float =
                        if (watching) {
                            IosContentLayout.shelfCard(viewport!!, 2, 8, 360f)
                        } else {
                            if (books) {
                                IosShelfUi.collectionBookSlot(
                                    checkNotNull(viewport),
                                    items,
                                )
                            } else {
                                IosContentLayout.collectionCard(viewport!!)
                            }
                        }
                    var start: Float = 0f
                    for (i: Int in items.indices) {
                        val item: Catalog.Item = items.get(i)
                        val audio: Boolean = books && "audiobook" == item.type
                        val itemWidth: Float =
                            if (audio) {
                                java.lang.Math
                                    .round(slot * 1.5f)
                                    .toFloat()
                            } else {
                                slot
                            }
                        val w: Int = java.lang.Math.round(itemWidth)
                        val card: LinearLayout?
                        if (watching) {
                            card = shelves.resumeMovie(item, slot)
                        } else {
                            card = ui.column()
                            val h: Int = if (IosShelfUi.poster(item)) java.lang.Math.round(slot * 1.5f) else w
                            card.addView(ui.artwork(item, w, h), LinearLayout.LayoutParams(-1, ui.dp(h.toFloat())))
                            if (CollectionPage.LATER == child || CollectionPage.PURCHASES == child) {
                                ui.addProgress(
                                    card,
                                    host.movieFraction(item),
                                )
                            }
                            if (CollectionPage.READING == child || CollectionPage.TO_READ == child) {
                                ui.addProgress(
                                    card,
                                    host.bookFraction(item),
                                )
                            }
                        }
                        var accessibility: String = item.title
                        if (CollectionPage.READING == child) {
                            val percent: Int =
                                java.lang.Math
                                    .round(100 * host.bookFraction(item))
                                    .toInt()
                            val label: String = percent.toString() + " %"
                            val progress: TextView = ui.text(label, 13f, IosShelfUi.DIM_TEXT, true)
                            progress.setGravity(Gravity.CENTER)
                            progress.setPadding(0, ui.dp(4f), 0, 0)
                            card.addView(progress, LinearLayout.LayoutParams(-1, -2))
                            accessibility += ", прочитано " + label
                        }
                        card.setContentDescription(accessibility)
                        IosShelfUi.pressScale(card, .97f)
                        card.setOnClickListener(View.OnClickListener { v: View? -> host.openCollectionItem(item) })
                        card.setOnLongClickListener(
                            OnLongClickListener { v: View? ->
                                showMenu(item)
                                true
                            },
                        )
                        // Round successive edges, so fractional card widths do not accumulate into a smaller peek.
                        val end: Int = ui.dp(start + itemWidth)
                        val box: LinearLayout.LayoutParams = LinearLayout.LayoutParams(end - ui.dp(start), -2)
                        if (i != items.size - 1) box.rightMargin = ui.dp(start + itemWidth + 8) - end
                        start += itemWidth + 8
                        row!!.addView(card, box)
                    }
                },
            ),
            LinearLayout.LayoutParams(-1, -2),
        )
    }

    private fun drawPlaylists() {
        val mine: Boolean = "my_playlists" == route
        body.addView(
            ui.tabs(
                arrayOf<String>("Мои", "Любимые"),
                if (mine) 0 else 1,
                true,
                IntConsumer { index: Int ->
                    if ((index == 0) != mine) {
                        host.openCollectionRoute(
                            if (index == 0) "my_playlists" else "playlist",
                            true,
                        )
                    }
                },
            ),
            LinearLayout.LayoutParams(-1, ui.dp(48f)),
        )
        drawTable(items(route))
    }

    private fun drawTracks() {
        if (shelf == 1) AutoDownloadCard.addTo(body, host, null)
        tracks = items(route)
        if (hasHero()) {
            val cover: FrameLayout =
                object : FrameLayout(host) {
                    override fun onMeasure(
                        widthSpec: Int,
                        heightSpec: Int,
                    ) {
                        val size: Int = MeasureSpec.getSize(widthSpec)
                        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY))
                    }

                    override fun onSizeChanged(
                        w: Int,
                        h: Int,
                        oldW: Int,
                        oldH: Int,
                    ) {
                        super.onSizeChanged(w, h, oldW, oldH)
                        val gradient: View = getChildAt(1)
                        gradient.setTranslationY(h * .6427f)
                        gradient.setPivotY(0f)
                        gradient.setScaleY(.3573f)
                    }
                }
            cover.addView(host.exactArtwork("mockLikedTracksCover", 0f), FrameLayout.LayoutParams(-1, -1))
            val gradient: View = View(host)
            gradient.setBackground(ChromeFade.gradient(android.graphics.Color.BLACK, false))
            cover.addView(gradient, FrameLayout.LayoutParams(-1, -1))
            body.addView(cover, LinearLayout.LayoutParams(-1, -2))
        }
        val header: LinearLayout = ui.column()
        header.setPadding(ui.dp(16f), 0, ui.dp(16f), ui.dp(24f))
        header.addView(
            ui.headline(
                CollectionPage.title(route, shelf),
                (if (hasHero()) 40 else 32).toFloat(),
                android.graphics.Color.WHITE,
            ),
        )
        header.addView(ui.text(trackCount(), 15f, IosShelfUi.SUBTITLE, false))
        trackActions = ui.row()
        trackActions!!.setPadding(0, ui.dp(12f), 0, 0)
        header.addView(trackActions)
        refreshTrackActions()
        val headerBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
        if (hasHero()) headerBox.topMargin = -ui.dp(79f)
        body.addView(header, headerBox)
        if (tracks.isEmpty()) {
            empty()
            return
        }
        for (item: Catalog.Item in tracks) {
            val row: LinearLayout = shelves.trackRow(item, Runnable { host.playSearchResult(item, tracks) })
            row.setOnLongClickListener(
                OnLongClickListener { v: View? ->
                    showMenu(item)
                    true
                },
            )
            row.setPadding(ui.dp(16f), ui.dp(8f), ui.dp(16f), ui.dp(8f))
            row.addView(
                ui.icon(
                    "iconMore",
                    "Действия " + item.title,
                    40f,
                    20f,
                    IosShelfUi.SUBTITLE,
                    Runnable { showMenu(item) },
                ),
            )
            body.addView(row)
            ui.divider(body, 16, 16)
        }
    }

    private fun trackCount(): String {
        val count: Int = tracks.size
        val units: Int = count % 10
        val tens: Int = count % 100
        val form: String?
        if (tens >= 11 && tens <= 14) {
            form = "треков"
        } else if (units == 1) {
            form = "трек"
        } else if (units >= 2 && units <= 4) {
            form = "трека"
        } else {
            form = "треков"
        }
        return count.toString() + " " + form
    }

    fun refreshTrackActions() {
        if (trackActions == null) return
        trackActions!!.removeAllViews()
        val current: Catalog.Item? = host.chromeMusic()
        val inQueue: Boolean =
            current != null &&
                tracks
                    .stream()
                    .anyMatch { item: Catalog.Item? -> item!!.key() == current.key() }
        val playing: Boolean = inQueue && host.chromeMusicPlaying()
        val label: String = if (playing) "Пауза" else "Слушать"
        val play: View =
            host.detailButton(
                label,
                if (playing) "iconPause" else "iconPlay",
                label,
                40,
                true,
                Runnable {
                    if (inQueue) {
                        host.toggleChromePlayer()
                    } else if (!tracks.isEmpty()) {
                        host.playSearchResult(tracks.get(0), tracks)
                    }
                },
            )
        play.setEnabled(!tracks.isEmpty())
        trackActions!!.addView(play, LinearLayout.LayoutParams(-2, ui.dp(40f)))
        if (!hasHero()) return
        trackActions!!.addView(View(host), LinearLayout.LayoutParams(0, 1, 1f))
        val downloaded: Boolean =
            !tracks.isEmpty() &&
                tracks
                    .stream()
                    .allMatch { item -> library.isDownloaded(item) }
        val download: View =
            host.detailButton(
                "",
                "iconDownload",
                if (downloaded) "Удалить из скачанного" else "Скачать все",
                40,
                false,
                Runnable { host.downloadCollectionTracks(tracks) },
            )
        download.setEnabled(!tracks.isEmpty())
        trackActions!!.addView(download, LinearLayout.LayoutParams(ui.dp(40f), ui.dp(40f)))
        val share: View =
            host.detailButton(
                "",
                "iconShare",
                "Поделиться",
                40,
                false,
                Runnable {
                    host.share(
                        Catalog.Item(
                            "saved-tracks",
                            "playlist",
                            CollectionPage.title(route, shelf),
                            trackCount(),
                            "",
                            "asset:mockLikedTracksCover",
                            "",
                            "",
                        ),
                    )
                },
            )
        val box: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(40f), ui.dp(40f))
        box.leftMargin = ui.dp(6f)
        trackActions!!.addView(share, box)
    }

    private fun drawTable(items: MutableList<Catalog.Item>) {
        if (items.isEmpty()) {
            empty()
            return
        }
        for (item: Catalog.Item in items) {
            val row: LinearLayout = ui.row()
            row.setPadding(ui.dp(16f), ui.dp(8f), ui.dp(16f), ui.dp(8f))
            val height: Int = if (IosShelfUi.poster(item)) 120 else 80
            row.addView(ui.artwork(item, 80, height), LinearLayout.LayoutParams(ui.dp(80f), ui.dp(height.toFloat())))
            val names: LinearLayout = ui.column()
            val name: TextView = ui.text(item.title, 18f, android.graphics.Color.WHITE, true)
            ui.lines(name, 2)
            names.addView(name)
            if (!item.subtitle.isEmpty()) {
                val subtitle: TextView = ui.text(item.subtitle, 15f, IosShelfUi.SUBTITLE, false)
                ui.lines(subtitle, 2)
                names.addView(subtitle)
            }
            val box: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            box.leftMargin = ui.dp(12f)
            row.addView(names, box)
            row.addView(
                ui.icon(
                    "iconMore",
                    "Действия " + item.title,
                    40f,
                    20f,
                    IosShelfUi.SUBTITLE,
                    Runnable { showMenu(item) },
                ),
            )
            row.setOnClickListener(
                View.OnClickListener { v: View? ->
                    if ("track" == item.type) {
                        host.playSearchResult(item, items)
                    } else {
                        host.openCollectionItem(item)
                    }
                },
            )
            row.setOnLongClickListener(
                OnLongClickListener { v: View? ->
                    showMenu(item)
                    true
                },
            )
            body.addView(row)
            ui.divider(body, 16, 16)
        }
    }

    private fun empty() {
        val empty: TextView = ui.text("Здесь пока пусто", 15f, IosShelfUi.SUBTITLE, false)
        empty.setGravity(Gravity.CENTER)
        empty.setPadding(ui.dp(16f), ui.dp(8f), ui.dp(16f), ui.dp(16f))
        body.addView(empty)
    }

    private fun showMenu(item: Catalog.Item?) {
        host.collectionMenu(checkNotNull(item), shelf, Runnable { host.openCollectionRoute(route, true) })
    }

    companion object {
        const val LATER: String = "watch_later"
        const val PURCHASES: String = "purchases"
        const val READING: String = "reading"
        const val TO_READ: String = "to_read"
        const val FINISHED: String = "finished_books"

        private fun title(
            route: String?,
            shelf: Int,
        ): String? {
            when (route) {
                CollectionPage.LATER -> return "Буду смотреть"
                CollectionPage.PURCHASES -> return "Покупки"
                CollectionPage.READING -> return "Читаю"
                CollectionPage.TO_READ -> return "Буду читать"
                CollectionPage.FINISHED -> return "Прочитано"
                "track" -> return if (shelf == 0) "Любимые треки" else "Скачанные треки"
                "playlist", "my_playlists" -> return if (shelf == 0) "Плейлисты" else "Скачанные плейлисты"
                else -> return CollectionView.Section.title(route)
            }
        }
    }
}
