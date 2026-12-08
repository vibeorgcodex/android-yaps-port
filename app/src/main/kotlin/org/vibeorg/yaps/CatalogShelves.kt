package org.vibeorg.yaps

import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewTreeObserver.OnScrollChangedListener
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.vibeorg.yaps.Catalog.Shelf
import org.vibeorg.yaps.CatalogShelves.PersonalRows
import java.util.function.BiConsumer

/** The catalog sections used by the showcase and by their respective service feeds.  */
internal class CatalogShelves(
    private val host: MainActivity,
) {
    private val ui: IosShelfUi

    init {
        ui = IosShelfUi(host)
    }

    fun personal(
        feed: LinearLayout,
        rows: MutableList<Shelf>,
        service: Int,
    ) {
        if (rows.isEmpty()) {
            val empty: TextView =
                ui.text(
                    if (host.isPersonalMode) "Пока нет рекомендаций" else "Личный каталог недоступен",
                    16f,
                    IosShelfUi.SUBTITLE,
                    false,
                )
            empty.setGravity(Gravity.CENTER)
            feed.addView(empty, LinearLayout.LayoutParams(-1, ui.dp(160f)))
            return
        }
        if (rows.size > 12) {
            feed.addView(PersonalRows(rows, service), LinearLayout.LayoutParams(-1, -2))
            return
        }
        for (row: Shelf in rows) personalRow(feed, row, service)
    }

    private fun personalRow(
        feed: LinearLayout,
        row: Shelf,
        service: Int,
    ) {
        if (service == 2 && (PersonalPresentation.announcement(row) || PersonalPresentation.channels(row))) {
            cinemaArtworkRail(feed, row)
        } else if (row.items.isEmpty()) {
            heading(feed, row.title, false, false, null)
            val empty: TextView = ui.text("Пока пусто", 15f, IosShelfUi.SUBTITLE, false)
            empty.setPadding(ui.dp(16f), 0, ui.dp(16f), ui.dp(16f))
            feed.addView(empty)
        } else if (service == CatalogShelves.MUSIC && !row.ranked &&
            row.items
                .stream()
                .allMatch { item: Catalog.Item? -> "track" == item!!.type }
        ) {
            tracks(feed, row.title, row.items)
        } else {
            media(feed, row.title, row.items, service, row.ranked)
        }
    }

    private fun cinemaArtworkRail(
        feed: LinearLayout,
        shelf: Shelf,
    ) {
        if (shelf.items.isEmpty()) return
        val channels: Boolean = PersonalPresentation.channels(shelf)
        if (channels) heading(feed, shelf.title, false, false, null)
        feed.addView(
            ui.rail(
                16,
                8,
                BiConsumer { row: LinearLayout?, viewport: Float? ->
                    val size: Int =
                        java.lang.Math.round(IosContentLayout.shelfCard(viewport!!, if (channels) 4 else 3, 8, 200f))
                    for (item: Catalog.Item in shelf.items) {
                        val card: View = if (channels) ui.artwork(item, size, size) else host.moviePoster(item, 12f)
                        card.setContentDescription(item.title)
                        IosShelfUi.pressScale(card, .97f)
                        card.setOnClickListener(View.OnClickListener { v: View? -> host.open(item) })
                        val frame: LinearLayout.LayoutParams =
                            LinearLayout.LayoutParams(
                                ui.dp(size.toFloat()),
                                ui.dp((if (channels) size else java.lang.Math.round(size * 1.5f)).toFloat()),
                            )
                        if (row!!.getChildCount() > 0) frame.leftMargin = ui.dp(8f)
                        row.addView(card, frame)
                    }
                },
            ),
            LinearLayout.LayoutParams(-1, -2),
        )
    }

    /** Keep scroll space for every exported row but create expensive card trees only as they approach the viewport.  */
    private inner class PersonalRows(
        private val shelves: MutableList<Shelf>,
        private val service: Int,
    ) : LinearLayout(host),
        OnScrollChangedListener {
        private val location = IntArray(2)
        private var measuredWidth = 0
        private var queued = false
        private val bind = Runnable { this.bindVisible() }

        init {
            setOrientation(LinearLayout.VERTICAL)
            for (i: Int in shelves.indices) addView(ui.column(), LinearLayout.LayoutParams(-1, -2))
        }

        override fun onMeasure(
            widthSpec: Int,
            heightSpec: Int,
        ) {
            val width: Int = MeasureSpec.getSize(widthSpec)
            if (width > 0 && width != measuredWidth) {
                measuredWidth = width
                val viewport: Float = width / getResources().getDisplayMetrics().density
                val card: Float = IosContentLayout.shelfCard(viewport, 2, 8, 224f)
                for (i: Int in shelves.indices) {
                    val slot: LinearLayout = getChildAt(i) as LinearLayout
                    if (slot.getChildCount() != 0) continue
                    val shelf: Shelf = shelves.get(i)
                    var height: Float = 88f
                    if (!shelf.items.isEmpty()) {
                        val square: Boolean =
                            service == CatalogShelves.MUSIC ||
                                shelf.items
                                    .stream()
                                    .allMatch { item: Catalog.Item? -> "audiobook" == item!!.type }
                        height += card * (if (square) 1f else 1.5f)
                    }
                    slot.setMinimumHeight(ui.dp(height))
                }
            }
            super.onMeasure(widthSpec, heightSpec)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            getViewTreeObserver().addOnScrollChangedListener(this)
        }

        override fun onLayout(
            changed: Boolean,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
        ) {
            super.onLayout(changed, left, top, right, bottom)
            scheduleBind()
        }

        override fun onScrollChanged() {
            scheduleBind()
        }

        fun scheduleBind() {
            if (queued || !isAttachedToWindow()) return
            queued = true
            postOnAnimation(bind)
        }

        fun bindVisible() {
            queued = false
            val viewport: Int = getRootView().getHeight()
            if (viewport <= 0) return
            getLocationInWindow(location)
            val start: Int = -location[1] - viewport / 2
            val end: Int = start + 2 * viewport
            for (i: Int in shelves.indices) {
                val slot: LinearLayout = getChildAt(i) as LinearLayout
                if (slot.getTop() > end) break
                if (slot.getBottom() < start || slot.getChildCount() != 0) continue
                slot.setMinimumHeight(0)
                personalRow(slot, shelves.get(i), service)
            }
        }

        override fun onDetachedFromWindow() {
            getViewTreeObserver().removeOnScrollChangedListener(this)
            removeCallbacks(bind)
            queued = false
            super.onDetachedFromWindow()
        }
    }

    fun media(
        feed: LinearLayout,
        title: String?,
        items: MutableList<Catalog.Item>,
        service: Int,
        ranked: Boolean,
    ) {
        if (items.isEmpty()) return
        val shown: MutableList<Catalog.Item> =
            if (ranked && !host.usesPersonalCatalog()) items.subList(0, kotlin.math.min(10, items.size)) else items
        heading(
            feed,
            title,
            !ranked,
            ranked,
            if (service == 0) {
                Runnable { host.showTab(4) }
            } else {
                Runnable {
                    open(
                        title,
                        shown,
                        service,
                    )
                }
            },
        )
        feed.addView(
            ui.rail(
                16,
                8,
                BiConsumer { row: LinearLayout?, viewport: Float? ->
                    val albums: Boolean =
                        host.usesPersonalCatalog() && service == CatalogShelves.MUSIC &&
                            shown
                                .stream()
                                .allMatch { item: Catalog.Item? -> "album" == item!!.type }
                    val width: Float =
                        if (albums) {
                            IosContentLayout.albumShelfWidth(viewport!!)
                        } else {
                            IosContentLayout.shelfCard(
                                viewport!!,
                                2,
                                8,
                                224f,
                            )
                        }
                    for (i: Int in shown.indices) {
                        val tile: View = card(shown.get(i), shown, width, service, if (ranked) i + 1 else 0)
                        val slot: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(width), -2)
                        if (i > 0) slot.leftMargin = ui.dp(8f)
                        row!!.addView(tile, slot)
                    }
                },
            ),
            LinearLayout.LayoutParams(-1, -2),
        )
    }

    private fun card(
        item: Catalog.Item,
        items: MutableList<Catalog.Item>?,
        width: Float,
        service: Int,
        rank: Int,
    ): View {
        var service: Int = service
        if (service == 0) service = SearchResults.domain(item)
        val tile: View
        if (service == CatalogShelves.MUSIC) {
            val art: View = ui.artwork(item, java.lang.Math.round(width), java.lang.Math.round(width))
            tile =
                MusicCardView(
                    host,
                    art,
                    item.title,
                    item.subtitle,
                    IosShelfUi.circular(item),
                    MusicCardView.Size.MEDIUM,
                )
        } else {
            tile = poster(item, width, service == CatalogShelves.BOOKS, rank)
        }
        tile.setContentDescription((if (rank == 0) "" else rank.toString() + ". ") + item.title)
        tile.setFocusable(true)
        IosShelfUi.pressScale(tile, .97f)
        tile.setOnClickListener(
            View.OnClickListener { v: View? ->
                if ("track" == item.type) {
                    host.playSearchResult(item, items.orEmpty())
                } else {
                    host.open(item)
                }
            },
        )
        return tile
    }

    /** The same items and card actions as the rail, in a vertical, viewport-sized collection.  */
    fun open(
        title: String?,
        items: MutableList<Catalog.Item>,
        service: Int,
    ) {
        val page: ScrollView = ScrollView(host)
        page.setTag(title)
        page.setId(R.id.expanded_shelf)
        page.setVerticalScrollBarEnabled(false)
        page.setBackgroundColor(android.graphics.Color.BLACK)
        if (!items.isEmpty() &&
            items
                .stream()
                .allMatch { item: Catalog.Item? -> "track" == item!!.type }
        ) {
            val list: LinearLayout = ui.column()
            list.setPadding(0, ui.dp(8f), 0, host.chromeClearance() + ui.dp(16f))
            for (item: Catalog.Item in items) {
                val row: LinearLayout = trackRow(item, Runnable { host.playSearchResult(item, items.orEmpty()) })
                row.setPadding(ui.dp(16f), ui.dp(8f), ui.dp(16f), ui.dp(8f))
                list.addView(row)
                ui.divider(list, 16, 16)
            }
            page.addView(list)
            host.push(page)
            return
        }
        val grid: LinearLayout =
            object : LinearLayout(host) {
                var builtWidth: Int = 0

                override fun onMeasure(
                    widthSpec: Int,
                    heightSpec: Int,
                ) {
                    val width: Int = MeasureSpec.getSize(widthSpec)
                    if (width > 0 && width != builtWidth) {
                        builtWidth = width
                        removeAllViews()
                        val gap: Int = ui.dp(8f)
                        val available: Int = kotlin.math.max(1, width - getPaddingLeft() - getPaddingRight())
                        val columns: Int = kotlin.math.max(2, (available + gap) / (ui.dp(146f) + gap))
                        val tileWidth: Int = kotlin.math.max(1, (available - gap * (columns - 1)) / columns)
                        val logicalWidth: Float = tileWidth / getResources().getDisplayMetrics().density
                        var first: Int = 0
                        while (first < items.size) {
                            val row: LinearLayout = ui.row()
                            row.setGravity(Gravity.TOP)
                            val rowParams: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
                            rowParams.bottomMargin = ui.dp(16f)
                            addView(row, rowParams)
                            var col: Int = 0
                            while (col < columns && first + col < items.size) {
                                val slot: LinearLayout.LayoutParams = LinearLayout.LayoutParams(tileWidth, -2)
                                slot.leftMargin = if (col == 0) 0 else gap
                                row.addView(card(items.get(first + col), items, logicalWidth, service, 0), slot)
                                col++
                            }
                            first += columns
                        }
                    }
                    super.onMeasure(widthSpec, heightSpec)
                }
            }
        grid.setOrientation(LinearLayout.VERTICAL)
        grid.setPadding(ui.dp(16f), ui.dp(8f), ui.dp(16f), host.chromeClearance() + ui.dp(16f))
        page.addView(grid, FrameLayout.LayoutParams(-1, -2))
        host.push(page)
    }

    fun heading(
        container: LinearLayout,
        title: String?,
        arrow: Boolean,
        ranked: Boolean,
        action: Runnable?,
    ) {
        if (!ranked) {
            container.addView(ui.sectionHeading(title, arrow, action, 16, 12, 24))
            return
        }
        val tint: Int = IosAccentDrawable.palette(-0x1d4318)
        val header: LinearLayout = ui.row()
        header.setPadding(ui.dp(16f), ui.dp(16f), ui.dp(16f), ui.dp(12f))
        header.addView(ui.icon("iconTopTen", null, 16f, 16f, tint, null))
        val text: TextView = ui.headline(title, 24f, tint)
        text.setLetterSpacing(.015f)
        ui.lines(text, 2)
        if (android.os.Build.VERSION.SDK_INT >= 28) text.setAccessibilityHeading(true)
        val caption: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, -2)
        caption.leftMargin = ui.dp(4f)
        header.addView(text, caption)
        if (action != null) header.setOnClickListener(View.OnClickListener { v: View? -> action.run() })
        container.addView(header, LinearLayout.LayoutParams(-1, -2))
    }

    private fun poster(
        item: Catalog.Item,
        slot: Float,
        book: Boolean,
        place: Int,
    ): View {
        val design: Float = (if (book) 136 else 148).toFloat()
        val scale: Float = slot / (design + (if (place == 0) 0 else 48))
        val lead: Float = if (place == 0) 0f else 48 * scale
        val width: Float = slot - lead
        val height: Float = if ("audiobook" == item.type) width else 1.5f * width
        val card: FrameLayout = FrameLayout(host)
        card.setClipChildren(false)
        card.setClipToPadding(false)
        val cover: FrameLayout.LayoutParams = FrameLayout.LayoutParams(ui.dp(slot) - ui.dp(lead), ui.dp(height))
        cover.leftMargin = ui.dp(lead)
        card.addView(
            if (host.usesPersonalCatalog() && item.isCinema) {
                host.moviePoster(item, 8f)
            } else {
                ui.artwork(
                    item,
                    java.lang.Math.round(width),
                    java.lang.Math.round(height),
                )
            },
            cover,
        )

        val labels: LinearLayout = ui.column()
        val name: TextView = ui.text(item.title, 13f, android.graphics.Color.WHITE, false)
        ui.lines(name, if (place == 0) 2 else 1)
        labels.addView(name)
        if (book && !item.subtitle.isEmpty()) {
            val author: TextView = ui.text(BookVersions.author(item), 13f, IosShelfUi.SUBTITLE, false)
            ui.lines(author, 2)
            labels.addView(author)
        }
        val caption: FrameLayout.LayoutParams = FrameLayout.LayoutParams(cover.width, -2)
        caption.leftMargin = cover.leftMargin
        caption.topMargin = cover.height + ui.dp(8f)
        card.addView(labels, caption)

        if (place > 0) {
            val rank: ImageView = ImageView(host)
            IosAssets.apply(rank, "topRank" + place)
            rank.setScaleType(ImageView.ScaleType.FIT_CENTER)
            rank.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
            val ink: FrameLayout.LayoutParams = FrameLayout.LayoutParams(ui.dp(152 * scale), ui.dp(152 * scale))
            ink.leftMargin = ui.dp(lead - 93 * scale)
            ink.topMargin = ui.dp(height / 2 - 77 * scale)
            card.addView(rank, ink)
            card.setTranslationZ(ui.dp((10 - place).toFloat()).toFloat())
        }
        return card
    }

    fun resumeMovie(
        movie: Catalog.Item,
        width: Float,
    ): LinearLayout {
        val card: LinearLayout = ui.column()
        val cover: FrameLayout = FrameLayout(host)
        cover.setBackground(ui.capsule(-0xe6e6e7, 12f))
        cover.setClipToOutline(true)
        val still: String = IosAssets.recentArtworkKey(movie)
        val picture: View? = if (still.isEmpty()) ui.image(movie, 0f) else host.exactArtwork(still, 0f)
        cover.addView(picture, FrameLayout.LayoutParams(-1, -1))
        val shade: View = View(host)
        shade.setBackground(GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0, 0x30000000)))
        cover.addView(shade, FrameLayout.LayoutParams(-1, ui.dp(40f), Gravity.BOTTOM))
        val progress: Double = host.movieFraction(movie)
        val duration: Int =
            if (movie.duration > 0) {
                movie.duration
            } else {
                host.sessionPreferences("media_positions").getInt("duration:" + movie.key(), 0) / 1000
            }
        if (duration > 0) {
            val minutes: Int = kotlin.math.max(1, kotlin.math.ceil((1 - progress) * duration / 60).toInt())
            val remaining: String =
                if (minutes < 60) {
                    minutes.toString() + " мин"
                } else {
                    (minutes / 60).toString() + " ч" + (if (minutes % 60 == 0) "" else " " + minutes % 60 + " мин")
                }
            val time: TextView = ui.text(remaining, 13f, -0x66000001, false)
            time.setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
            val timeBox: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, ui.dp(16f), Gravity.BOTTOM)
            timeBox.setMargins(ui.dp(8f), 0, ui.dp(8f), ui.dp(15f))
            cover.addView(time, timeBox)
            val bar: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, ui.dp(3f), Gravity.BOTTOM)
            bar.setMargins(ui.dp(8f), 0, ui.dp(8f), ui.dp(8f))
            cover.addView(ui.progressBar(progress, width - 16), bar)
        }
        card.addView(cover, LinearLayout.LayoutParams(-1, ui.dp(width * 9f / 16)))
        val title: TextView = ui.text(movie.title, 13f, android.graphics.Color.WHITE, false)
        ui.lines(title, 1)
        val caption: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, ui.dp(16f))
        caption.topMargin = ui.dp(6f)
        card.addView(title, caption)
        return card
    }

    fun tracks(
        feed: LinearLayout,
        title: String?,
        tracks: MutableList<Catalog.Item>,
    ) {
        if (tracks.isEmpty()) return
        val card: LinearLayout = ui.column()
        card.setPadding(0, ui.dp(16f), 0, ui.dp(16f))
        val surface: GradientDrawable = ui.capsule(0x14ffffff, 24f)
        surface.setStroke(kotlin.math.max(1, ui.dp(.67f)), 0x14ffffff)
        card.setBackground(surface)
        card.setClipToOutline(true)
        val header: LinearLayout = ui.row()
        header.setPadding(ui.dp(16f), 0, ui.dp(16f), ui.dp(12f))
        val play: FrameLayout =
            ui.icon(
                "iconPlay",
                "Слушать «" + title + "»",
                40f,
                20f,
                android.graphics.Color.WHITE,
                Runnable {
                    val current: Catalog.Item? = host.chromeMusic()
                    if (current != null) {
                        for (track: Catalog.Item in tracks) {
                            if (track.key() == current.key()) {
                                host.toggleChromePlayer()
                                return@Runnable
                            }
                        }
                    }
                    host.playSearchResult(tracks.get(0), tracks)
                },
            )
        play.setBackground(ui.capsule(0x14ffffff, 20f))
        header.addView(play)
        val heading: TextView = ui.headline(title, 32f, android.graphics.Color.WHITE)
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true)
        val label: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        label.leftMargin = ui.dp(8f)
        header.addView(heading, label)
        card.addView(header)
        card.addView(
            ui.rail(
                0,
                0,
                BiConsumer { row: LinearLayout?, viewport: Float? ->
                    val width: Float = IosContentLayout.peekWidth(viewport!!, 16f, 1, 0f)
                    var start: Int = 0
                    while (start < tracks.size) {
                        val group: LinearLayout = ui.column()
                        val end: Int = kotlin.math.min(tracks.size, start + 3)
                        for (i: Int in start..<end) {
                            val item: Catalog.Item = tracks.get(i)
                            val track: LinearLayout =
                                trackRow(item, Runnable { host.playSearchResult(item, tracks) })
                            track.setPadding(
                                ui.dp(16f),
                                if (i == start) 0 else ui.dp(8f),
                                ui.dp(16f),
                                if (i == end - 1) 0 else ui.dp(8f),
                            )
                            group.addView(track)
                            if (i < end - 1) ui.divider(group, 16, 16)
                        }
                        row!!.addView(group, LinearLayout.LayoutParams(ui.dp(width), -2))
                        start += 3
                    }
                },
            ),
            LinearLayout.LayoutParams(-1, -2),
        )
        val box: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
        box.setMargins(ui.dp(16f), ui.dp(16f), ui.dp(16f), ui.dp(16f))
        feed.addView(card, box)
    }

    fun trackRow(
        item: Catalog.Item,
        play: Runnable?,
    ): LinearLayout {
        val row: LinearLayout = ui.row()
        row.addView(ui.image(item, 6f), LinearLayout.LayoutParams(ui.dp(48f), ui.dp(48f)))
        val labels: LinearLayout = ui.column()
        val title: TextView = ui.text(item.title, 15f, android.graphics.Color.WHITE, false)
        ui.lines(title, 1)
        labels.addView(title)
        if (!item.subtitle.isEmpty()) {
            val artist: TextView = ui.text(item.subtitle, 15f, IosShelfUi.SUBTITLE, false)
            ui.lines(artist, 1)
            labels.addView(artist)
        }
        val box: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        box.leftMargin = ui.dp(12f)
        row.addView(labels, box)
        if (play != null) {
            row.setContentDescription("Слушать " + item.title)
            row.setOnClickListener(View.OnClickListener { v: View? -> play.run() })
        }
        return row
    }

    companion object {
        private const val MUSIC = 1
        private const val BOOKS = 3
    }
}
