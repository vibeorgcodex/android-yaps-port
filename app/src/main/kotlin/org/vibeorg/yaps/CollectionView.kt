package org.vibeorg.yaps

import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.app.AlertDialog
import android.content.DialogInterface
import android.content.SharedPreferences
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.View.OnLayoutChangeListener
import android.view.View.OnLongClickListener
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.RotateAnimation
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.vibeorg.yaps.CollectionView.Actions
import org.vibeorg.yaps.CollectionView.ReorderBlock
import org.vibeorg.yaps.CollectionView.ShelfState
import java.util.ArrayList
import java.util.Collections
import java.util.EnumMap
import java.util.HashSet
import java.util.function.IntConsumer

/** The two collection shelves, grouped by collection kind.  */
internal class CollectionView(
    private val host: MainActivity,
    shelf: Int,
    items: MutableList<Catalog.Item>,
    ownPlaylists: MutableList<Catalog.Item>,
    settings: SharedPreferences,
    state: ShelfState,
    actions: Actions,
) : LinearLayout(host) {
    internal enum class Section(
        @JvmField val id: String,
        title: String,
    ) {
        CINEMA("cinema", "Кино"),
        BOOKS("books", "Книги"),
        TRACKS("track", "Треки"),
        ARTISTS("artist", "Исполнители"),
        ALBUMS("album", "Альбомы"),
        PLAYLISTS("playlist", "Плейлисты"),
        ;

        val title: String?

        init {
            this.title = title
        }

        companion object {
            @JvmStatic
            fun forItem(item: Catalog.Item?): CollectionView.Section? {
                when (item?.type) {
                    "ott-title", "ott-channel", "ott-collection", "ott-showcase",
                    "video", "movie", "series", "episode",
                    -> return CINEMA

                    "book", "audiobook" -> return CollectionView.Section.BOOKS

                    "track" -> return CollectionView.Section.TRACKS

                    "artist" -> return CollectionView.Section.ARTISTS

                    "album" -> return CollectionView.Section.ALBUMS

                    "playlist" -> return CollectionView.Section.PLAYLISTS

                    else -> return null
                }
            }

            fun title(kind: String?): String? {
                for (section: CollectionView.Section in CollectionView.Section.entries) if (section.id == kind) return section.title
                return if ("music" == kind) "Музыка" else "Моё"
            }
        }
    }

    internal class ShelfState {
        @JvmField val offsets: IntArray = IntArray(2)

        @JvmField val favoriteOffsets: MutableMap<CollectionView.Section, Int?> =
            EnumMap<CollectionView.Section, Int?>(CollectionView.Section::class.java)

        @JvmField val downloadOffsets: MutableMap<CollectionView.Section, Int?> =
            EnumMap<CollectionView.Section, Int?>(CollectionView.Section::class.java)
        val hiddenDemoDownloads: MutableSet<String?> = HashSet<String?>()
    }

    internal interface Actions {
        fun selectShelf(selected: Int)

        fun openSection(kind: String?)

        fun openProfile()

        fun play(
            item: Catalog.Item,
            queue: List<Catalog.Item>,
        )

        fun itemMenu(item: Catalog.Item)

        fun downloaded(item: Catalog.Item): Boolean
    }

    private val ui: IosShelfUi
    private val shelves: CatalogShelves
    private val selectedShelf: Int
    private val actions: Actions
    private val settings: SharedPreferences
    private val state: ShelfState
    private val ownPlaylists: MutableList<Catalog.Item>
    private val navigation: LinearLayout
    private val screen: FrameLayout
    private val scroll: ScrollView
    private val content: LinearLayout
    private val sections: MutableMap<CollectionView.Section, MutableList<Catalog.Item>?>
    private val order: MutableList<CollectionView.Section>
    private var editing = false
    private var orderTip: FrameLayout? = null
    private var reordered = false
    private var widthDp: Float

    override fun onSizeChanged(
        width: Int,
        height: Int,
        oldWidth: Int,
        oldHeight: Int,
    ) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (width > 0 && width != oldWidth) {
            val actual: Float = width / getResources().getDisplayMetrics().density
            if (kotlin.math.abs(actual - widthDp) >= .5f) {
                widthDp = actual
                post(Runnable { this.drawShelf() })
            }
        }
    }

    private fun drawNav() {
        navigation.removeAllViews()
        val tabs: HorizontalScrollView =
            ui.tabs(
                arrayOf<String>("Любимое", "Скачанное"),
                selectedShelf,
                false,
                IntConsumer { index: Int ->
                    if (index != selectedShelf) {
                        finishEditing()
                        actions.selectShelf(index)
                    }
                },
            )
        navigation.addView(tabs, LinearLayout.LayoutParams(0, -1, 1f))
        if (order.size > 2) {
            val change: FrameLayout =
                ui.icon(
                    if (editing) "iconDone" else "iconChangeOrder",
                    if (editing) "Готово" else "Изменить порядок",
                    40f,
                    20f,
                    if (editing) -0x5ccd01 else IosShelfUi.SUBTITLE,
                    Runnable { this.toggleEditing() },
                )
            val changeBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(40f), ui.dp(40f))
            changeBox.leftMargin = -ui.dp(14f)
            navigation.addView(change, changeBox)
        }
        val avatar: FrameLayout = ui.profileButton(Runnable { actions.openProfile() })
        val avatarBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(48f), ui.dp(48f))
        avatarBox.setMargins(ui.dp(8f), 0, ui.dp(16f), 0)
        navigation.addView(avatar, avatarBox)
    }

    private fun toggleEditing() {
        hideTip(true)
        if (editing) {
            finishEditing()
        } else {
            editing = true
        }
        drawNav()
        drawShelf()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(Runnable { this.showOrderTip() })
    }

    private fun showOrderTip() {
        if (!isAttachedToWindow() || !isShown() || editing || order.size <= 2 || orderTip != null ||
            settings.getBoolean(
                "collection_order_tip_seen",
                false,
            )
        ) {
            return
        }
        settings.edit().putBoolean("collection_order_tip_seen", true).apply()
        val bubble: FrameLayout = FrameLayout(host)
        orderTip = bubble
        val pointer: View = View(host)
        pointer.setRotation(45f)
        pointer.setBackgroundColor(android.graphics.Color.WHITE)
        val tip: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(ui.dp(12f), ui.dp(12f), Gravity.TOP or Gravity.RIGHT)
        tip.topMargin = ui.dp(4f)
        tip.rightMargin = ui.dp(32f)
        bubble.addView(pointer, tip)
        val label: TextView = ui.text("Здесь можно менять порядок блоков", 15f, android.graphics.Color.BLACK, true)
        label.setGravity(Gravity.CENTER)
        label.setPadding(ui.dp(16f), ui.dp(10f), ui.dp(16f), ui.dp(10f))
        label.setBackground(ui.capsule(android.graphics.Color.WHITE, 16f))
        val textBox: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-2, -2)
        textBox.topMargin = ui.dp(8f)
        bubble.addView(label, textBox)
        bubble.setOnClickListener(View.OnClickListener { v: View? -> toggleEditing() })
        val box: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.RIGHT)
        box.setMargins(ui.dp(16f), ui.dp(49f), ui.dp(52f), 0)
        screen.addView(bubble, box)
        bubble.setAlpha(0f)
        bubble.setTranslationY(ui.dp(4f).toFloat())
        bubble
            .animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(400)
            .start()
    }

    private fun hideTip(animate: Boolean) {
        val bubble: FrameLayout? = orderTip
        if (bubble == null) return
        bubble.animate().cancel()
        bubble.setClickable(false)
        if (!animate) {
            orderTip = null
            screen.removeView(bubble)
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            bubble.animate().setUpdateListener(
                AnimatorUpdateListener { anim: ValueAnimator? ->
                    val blur: Float = ui.dp(4f) * anim!!.getAnimatedFraction()
                    if (blur > 0) {
                        bubble.setRenderEffect(
                            android.graphics.RenderEffect.createBlurEffect(
                                blur,
                                blur,
                                android.graphics.Shader.TileMode.CLAMP,
                            ),
                        )
                    }
                },
            )
        }
        bubble
            .animate()
            .alpha(0f)
            .scaleX(.9f)
            .scaleY(.9f)
            .setDuration(400)
            .withEndAction(
                Runnable {
                    if (orderTip === bubble) orderTip = null
                    screen.removeView(bubble)
                },
            ).start()
    }

    fun leave() {
        hideTip(false)
        if (editing) {
            finishEditing()
            drawNav()
            drawShelf()
        }
    }

    override fun onDetachedFromWindow() {
        hideTip(false)
        super.onDetachedFromWindow()
    }

    private fun drawShelf() {
        for (i: Int in 0..<content.getChildCount()) {
            val child: View? = content.getChildAt(i)
            if (child is ReorderBlock) child.stopReordering()
        }
        content.removeAllViews()
        content.setPadding(0, ui.dp(57f), 0, kotlin.math.max(ui.dp(16f), host.chromeClearance() + ui.dp(16f)))
        if (selectedShelf == 1 && !AutoDownloadCard.dismissed(settings)) {
            AutoDownloadCard.addTo(content, host, Runnable { this.drawShelf() })
        }
        if (order.isEmpty()) {
            val empty: View = EmptyState.collection(host, selectedShelf == 1)
            content.addView(empty, LinearLayout.LayoutParams(-1, 0, 1f))
            return
        }
        for (section: CollectionView.Section in order) {
            val block: LinearLayout = if (editing) ReorderBlock(section) else ui.column()
            block.setTag(section)
            block.setPadding(0, ui.dp(8f), 0, ui.dp(8f))
            val items: MutableList<Catalog.Item>? = sections.get(section)
            if (section == CollectionView.Section.TRACKS) {
                drawTracks(block, items!!)
            } else {
                drawCarousel(block, section, items!!)
            }
            content.addView(block, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun drawCarousel(
        block: LinearLayout,
        section: CollectionView.Section,
        items: MutableList<Catalog.Item>,
    ) {
        addHeader(block, section)
        val strip: HorizontalScrollView = ui.horizontalScroll()
        val row: LinearLayout = ui.row()
        row.setGravity(Gravity.TOP)
        row.setPadding(ui.dp(16f), 0, ui.dp(16f), 0)
        val card: Float =
            if (section == CollectionView.Section.BOOKS) {
                IosShelfUi.collectionBookSlot(
                    widthDp,
                    items,
                )
            } else {
                IosContentLayout.collectionCard(widthDp)
            }
        if (section == CollectionView.Section.PLAYLISTS) {
            val previews: MutableList<Catalog.Item> =
                if (selectedShelf == 0) ownPlaylists else items
            if (!previews.isEmpty()) row.addView(playlistTile(card, previews), spaced(ui.dp(card), ui.dp(card)))
        }
        for (item: Catalog.Item in items) {
            val landscape: Boolean = section == CollectionView.Section.CINEMA && selectedShelf == 1
            val audioBook: Boolean =
                section == CollectionView.Section.BOOKS && "audiobook" == item.type
            val width: Float =
                if (landscape) {
                    IosContentLayout.shelfCard(widthDp, 2, 8, 360f)
                } else if (audioBook) {
                    java.lang.Math
                        .round(
                            card * 1.5f,
                        ).toFloat()
                } else {
                    card
                }
            val height: Int =
                if (landscape) {
                    java.lang.Math.round(width * 9 / 16)
                } else {
                    if (IosShelfUi.poster(item) || audioBook) {
                        java.lang.Math.round(card * 1.5f)
                    } else {
                        java.lang.Math.round(
                            card,
                        )
                    }
                }
            var cardView: LinearLayout = ui.column()
            var cover: View = ui.artwork(item, java.lang.Math.round(width), height)
            if (landscape && "kp-2000461" == item.id) {
                cover = host.exactArtwork("recentStill2000461", 8f)
            } else if (landscape && "kp-5283168" == item.id) {
                val frame: FrameLayout = FrameLayout(host)
                frame.addView(host.art(item, 8f), FrameLayout.LayoutParams(-1, -1))
                if (host.referenceState()) {
                    val runtime: TextView = ui.text("2 ч 4 мин", 13f, IosShelfUi.DIM_TEXT, false)
                    runtime.setGravity(Gravity.RIGHT or Gravity.CENTER_VERTICAL)
                    runtime.setPadding(0, 0, ui.dp(6f), 0)
                    runtime.setBackground(
                        GradientDrawable(
                            GradientDrawable.Orientation.TOP_BOTTOM,
                            intArrayOf(0, -0x7afffaee),
                        ),
                    )
                    frame.addView(runtime, FrameLayout.LayoutParams(-1, ui.dp(24f), Gravity.BOTTOM))
                }
                cover = frame
            }
            val index: Int = row.getChildCount()
            if (index < 2 && section == CollectionView.Section.CINEMA) {
                cover.setId(if (index == 0) R.id.collection_first_movie_cover else R.id.collection_second_movie_cover)
            } else if (index < 2 && section == CollectionView.Section.BOOKS) {
                cover.setId(if (index == 0) R.id.collection_first_book_cover else R.id.collection_second_book_cover)
            }
            val music: Boolean =
                section == CollectionView.Section.ARTISTS || section == CollectionView.Section.ALBUMS
            if (music) {
                cardView =
                    MusicCardView(
                        host,
                        cover,
                        item.title,
                        "",
                        section == CollectionView.Section.ARTISTS,
                        MusicCardView.Size.SMALL,
                    )
            } else {
                cardView.addView(cover, LinearLayout.LayoutParams(-1, ui.dp(height.toFloat())))
            }
            if (landscape) {
                val title: TextView = ui.text(item.title, 13f, android.graphics.Color.WHITE, false)
                ui.lines(title, 2)
                title.setPadding(0, ui.dp(6f), 0, 0)
                cardView.addView(title, LinearLayout.LayoutParams(-1, -2))
                if (landscape && host.referenceState()) {
                    val sampleSize: String =
                        if ("kp-2000461" == item.id) {
                            "2 серии, 1,2 ГБ"
                        } else {
                            if ("kp-5283168" == item.id) {
                                "1,24 ГБ"
                            } else {
                                ""
                            }
                        }
                    if (!sampleSize.isEmpty()) {
                        cardView.addView(ui.text(sampleSize, 13f, IosShelfUi.SUBTITLE, false))
                    }
                }
            } else if (!music) {
                var fraction: Double =
                    if (section == CollectionView.Section.BOOKS) {
                        host.bookFraction(item)
                    } else {
                        if (section == CollectionView.Section.CINEMA) {
                            host.movieFraction(item)
                        } else {
                            0.0
                        }
                    }
                if (fraction == 0.0 && host.referenceState()) fraction = IosReferenceData.progress(item, selectedShelf)
                ui.addProgress(cardView, fraction)
            }
            if (!editing) {
                IosShelfUi.pressScale(cardView, .97f)
                cardView.setContentDescription(item.title)
                cardView.setOnClickListener(View.OnClickListener { v: View? -> host.openCollectionItem(item) })
                cardView.setOnLongClickListener(
                    OnLongClickListener { v: View? ->
                        actions.itemMenu(item)
                        true
                    },
                )
            }
            row.addView(cardView, spaced(ui.dp(width), -2))
        }
        strip.addView(row, FrameLayout.LayoutParams(-2, -2))
        block.addView(strip, LinearLayout.LayoutParams(-1, -2))
        rememberRail(strip, section)
    }

    private fun drawTracks(
        block: LinearLayout,
        tracks: MutableList<Catalog.Item>,
    ) {
        val header: LinearLayout = ui.row()
        header.setPadding(ui.dp(16f), ui.dp(16f), ui.dp(16f), ui.dp(12f))
        val play: FrameLayout =
            ui.icon(
                "iconPlay",
                "Слушать",
                40f,
                20f,
                android.graphics.Color.WHITE,
                if (editing) null else Runnable { actions.play(tracks.get(0), tracks) },
            )
        if (selectedShelf != 0) play.setBackground(ui.capsule(0x14ffffff, 24f))
        header.addView(play)
        val title: LinearLayout = ui.column()
        val titleBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        titleBox.leftMargin = ui.dp(12f)
        header.addView(title, titleBox)
        val label: LinearLayout = ui.headingLabel("Треки", !editing)
        if (editing) {
            play.setAlpha(.4f)
            header.addView(grip())
        }
        title.addView(
            label,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        title.addView(
            ui.text(
                if (selectedShelf == 0) "Моя волна по любимому" else tracks.size.toString() + " треков",
                15f,
                IosShelfUi.SUBTITLE,
                false,
            ),
        )
        title.setOnClickListener(View.OnClickListener { v: View? -> openOrReorder(CollectionView.Section.TRACKS) })
        if (selectedShelf == 0) {
            // The glow has its own full-size slot behind the button, including on old rendering backends.
            val surface: FrameLayout = FrameLayout(host)
            val glow: MusicMicroShader = MusicMicroShader(host)
            if (editing) glow.setAlpha(.4f)
            val slot: FrameLayout.LayoutParams =
                FrameLayout.LayoutParams(
                    ui.dp(64f),
                    ui.dp(64f),
                    Gravity.START or Gravity.CENTER_VERTICAL,
                )
            slot.leftMargin = ui.dp(4f)
            slot.topMargin = ui.dp(2f)
            surface.addView(glow, slot)
            surface.addView(header, FrameLayout.LayoutParams(-1, -2))
            block.addView(surface, LinearLayout.LayoutParams(-1, -2))
        } else {
            block.addView(header, LinearLayout.LayoutParams(-1, -2))
        }

        val strip: HorizontalScrollView = ui.horizontalScroll()
        val row: LinearLayout = ui.row()
        row.setGravity(Gravity.TOP)
        var start: Int = 0
        while (start < tracks.size) {
            val column: LinearLayout = ui.column()
            val end: Int = kotlin.math.min(start + 3, tracks.size)
            for (i: Int in start..<end) {
                val item: Catalog.Item = tracks.get(i)
                addTrackRow(column, item, i, i != start, i != end - 1, tracks)
            }
            row.addView(column, LinearLayout.LayoutParams(ui.dp(IosContentLayout.peekWidth(widthDp, 16f, 1, 0f)), -2))
            start += 3
        }
        strip.addView(row, FrameLayout.LayoutParams(-2, -2))
        block.addView(strip, LinearLayout.LayoutParams(-1, ui.dp(176f)))
        rememberRail(strip, CollectionView.Section.TRACKS)
    }

    private fun rememberRail(
        strip: HorizontalScrollView,
        section: CollectionView.Section,
    ) {
        val offsets: MutableMap<CollectionView.Section, Int?> =
            if (selectedShelf == 0) state.favoriteOffsets else state.downloadOffsets
        val offset: Int = offsets.getOrDefault(section, 0)!!
        if (offset > 0) strip.post(Runnable { strip.scrollTo(offset, 0) })
        strip.setOnScrollChangeListener(
            View.OnScrollChangeListener { v: View?, x: Int, y: Int, oldX: Int, oldY: Int ->
                offsets.put(
                    section,
                    x,
                )
            },
        )
    }

    private fun addTrackRow(
        column: LinearLayout,
        item: Catalog.Item,
        index: Int,
        topGap: Boolean,
        bottomGap: Boolean,
        tracks: MutableList<Catalog.Item>?,
    ) {
        val row: LinearLayout =
            shelves.trackRow(item, if (editing) null else Runnable { actions.play(item, tracks.orEmpty()) })
        if (!editing) {
            row.setOnLongClickListener(
                OnLongClickListener { v: View? ->
                    actions.itemMenu(item)
                    true
                },
            )
        }
        if (index < 2) {
            row
                .getChildAt(0)
                .setId(if (index == 0) R.id.collection_first_track_cover else R.id.collection_second_track_cover)
        }
        row.setPadding(
            ui.dp(16f),
            ui.dp((if (topGap) 8 else 0).toFloat()),
            ui.dp(16f),
            ui.dp((if (bottomGap) 8 else 0).toFloat()),
        )
        if (actions.downloaded(item)) {
            row.addView(ui.icon("iconDownload", "Скачано", 20f, 16f, -0x5ccd01, null))
        }
        val more: View =
            ui.icon(
                "iconMore",
                "Действия " + item.title,
                20f,
                20f,
                -0x66000001,
                if (editing) null else Runnable { actions.itemMenu(item) },
            )
        row.addView(more, LinearLayout.LayoutParams(ui.dp(20f), ui.dp(40f)))

        column.addView(row, LinearLayout.LayoutParams(-1, -2))
        if (bottomGap) {
            val divider: View = View(host)
            divider.setBackgroundColor(IosShelfUi.DIVIDER)
            val line: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, kotlin.math.max(1, ui.dp(.5f)))
            line.setMargins(ui.dp(16f), 0, ui.dp(16f), 0)
            column.addView(divider, line)
        }
    }

    private fun addHeader(
        block: LinearLayout,
        section: CollectionView.Section,
    ) {
        if (!editing) {
            ui.heading(block, section.title, Runnable { openOrReorder(section) }, 16, 12, 24)
            return
        }
        val header: LinearLayout = ui.row()
        header.setPadding(ui.dp(16f), ui.dp(16f), ui.dp(16f), ui.dp(12f))
        header.addView(
            ui.headline(section.title, 24f, android.graphics.Color.WHITE),
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        header.addView(grip())
        block.addView(header, LinearLayout.LayoutParams(-1, -2))
    }

    private fun grip(): View {
        val grip: View = ui.icon("iconDragHandle", null, 20f, 20f, IosShelfUi.SUBTITLE, null)
        grip.setTag("collection_reorder_grip")
        return grip
    }

    private fun openOrReorder(section: CollectionView.Section) {
        if (!editing) {
            actions.openSection(section.id)
            return
        }
        AlertDialog
            .Builder(host)
            .setTitle(section.title)
            .setItems(
                arrayOf<String>("Выше", "Ниже"),
                DialogInterface.OnClickListener { dialog: DialogInterface?, selected: Int ->
                    val index: Int = order.indexOf(section)
                    moveSection(section, index + (if (selected == 0) -1 else 1))
                    persistOrder()
                },
            ).show()
    }

    /** Keeps the touched block attached so its original cards, focus and horizontal scroll survive a swap.  */
    private inner class ReorderBlock(
        private val section: CollectionView.Section,
    ) : LinearLayout(host) {
        private val scrollLocation = IntArray(2)
        private val lift = Runnable { this.beginDrag() }
        private val frame = Runnable { this.advanceDrag() }
        private var downX = 0f
        private var downY = 0f
        private var fingerY = 0f
        private var grabOffset = 0f
        private var lastFrame: Long = 0
        private var moved = false

        @JvmField var dragging = false
        private var gripPressed = false

        init {
            setOrientation(LinearLayout.VERTICAL)
            setContentDescription("Изменить порядок: " + section.title)
            setOnClickListener(View.OnClickListener { v: View? -> openOrReorder(section) })
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            shake()
        }

        fun shake() {
            if (!editing || dragging || !android.animation.ValueAnimator.areAnimatorsEnabled()) return
            val direction: Int = if (section.ordinal % 2 == 0) 1 else -1
            val wiggle: RotateAnimation =
                RotateAnimation(
                    -.45f * direction,
                    .45f * direction,
                    android.view.animation.Animation.RELATIVE_TO_SELF,
                    .5f,
                    android.view.animation.Animation.RELATIVE_TO_SELF,
                    .5f,
                )
            wiggle.setDuration((180 + section.ordinal % 3 * 13).toLong())
            wiggle.setRepeatCount(android.view.animation.Animation.INFINITE)
            wiggle.setRepeatMode(android.view.animation.Animation.REVERSE)
            wiggle.setInterpolator(AccelerateDecelerateInterpolator())
            startAnimation(wiggle)
        }

        override fun onInterceptTouchEvent(event: MotionEvent?): Boolean = true

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.getActionMasked()) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.getRawX()
                    run {
                        fingerY = event.getRawY()
                        downY = fingerY
                    }
                    grabOffset = event.getY()
                    moved = false
                    val handle: View? = findViewWithTag<View?>("collection_reorder_grip")
                    gripPressed = false
                    if (handle != null) {
                        handle.getLocationOnScreen(scrollLocation)
                        val margin: Int = ui.dp(14f)
                        gripPressed =
                            downX >= scrollLocation[0] - margin && downX <= scrollLocation[0] + handle.getWidth() + margin &&
                            downY >= scrollLocation[1] - margin &&
                            downY <= scrollLocation[1] + handle.getHeight() + margin
                    }
                    if (gripPressed) getParent().requestDisallowInterceptTouchEvent(true)
                    postDelayed(lift, 300)
                }

                MotionEvent.ACTION_MOVE -> {
                    fingerY = event.getRawY()
                    if (kotlin.math.max(
                            kotlin.math.abs(downX - event.getRawX()),
                            kotlin.math.abs(downY - fingerY),
                        ) > ui.dp(10f)
                    ) {
                        moved = true
                        if (!dragging) {
                            removeCallbacks(lift)
                            if (gripPressed) beginDrag()
                        }
                    }
                }

                MotionEvent.ACTION_UP -> {
                    if (!dragging && !moved) performClick()
                    endDrag()
                }

                MotionEvent.ACTION_CANCEL -> {
                    endDrag()
                }
            }
            return true
        }

        fun beginDrag() {
            if (!isAttachedToWindow() || !editing) return
            animate().cancel()
            clearAnimation()
            dragging = true
            getParent().requestDisallowInterceptTouchEvent(true)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            setBackground(ui.capsule(-0xfe6e6e7, 16f))
            setTranslationZ(ui.dp(8f).toFloat())
            animate()
                .scaleX(1.02f)
                .scaleY(1.02f)
                .setDuration(150)
                .start()
            lastFrame = SystemClock.uptimeMillis()
            advanceDrag()
        }

        fun advanceDrag() {
            if (!dragging) return
            val now: Long = SystemClock.uptimeMillis()
            val deltaMs: Long = kotlin.math.min(48, now - lastFrame)
            lastFrame = now
            scroll.getLocationOnScreen(scrollLocation)
            val y: Float = fingerY - scrollLocation[1]
            val zone: Int = ui.dp(80f)
            val bottom: Float = (scroll.getHeight() - host.chromeClearance()).toFloat()
            val topEdge: Float = (ui.dp(56f) + zone).toFloat()
            val edge: Float = if (y < topEdge) (y - topEdge) / zone else kotlin.math.max(0f, (y - bottom + zone) / zone)
            val speed: Float = kotlin.math.max(-1f, kotlin.math.min(1f, edge)) * ui.dp(600f)
            if (speed != 0f) scroll.scrollBy(0, java.lang.Math.round(speed * deltaMs / 1000f))
            val top: Float = y + scroll.getScrollY() - grabOffset
            setTranslationY(top - getTop())
            val index: Int = order.indexOf(section)
            val center: Float = top + getHeight() / 2f
            if (!content.isLayoutRequested()) {
                for (step: Int in CollectionView.STEPS) {
                    val adjacent: Int = index + step
                    if (adjacent < 0 || adjacent >= order.size) continue
                    val other: View = content.findViewWithTag<View?>(order.get(adjacent))
                    if ((center - other.getTop() - other.getHeight() / 2f) * step > 0) {
                        moveSection(section, adjacent)
                        break
                    }
                }
            }
            postOnAnimation(frame)
        }

        fun endDrag() {
            removeCallbacks(lift)
            removeCallbacks(frame)
            if ((dragging || gripPressed) && getParent() != null) getParent().requestDisallowInterceptTouchEvent(false)
            gripPressed = false
            if (!dragging) return
            dragging = false
            persistOrder()
            animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(300)
                .withEndAction(
                    Runnable {
                        if (!dragging) {
                            setBackground(null)
                            setTranslationZ(0f)
                            shake()
                        }
                    },
                ).start()
        }

        override fun onLayout(
            changed: Boolean,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
        ) {
            super.onLayout(changed, left, top, right, bottom)
            if (dragging && changed) {
                scroll.getLocationOnScreen(scrollLocation)
                setTranslationY(fingerY - scrollLocation[1] + scroll.getScrollY() - grabOffset - top)
            }
        }

        fun stopReordering() {
            clearAnimation()
            animate().cancel()
            removeCallbacks(lift)
            removeCallbacks(frame)
            if (dragging) persistOrder()
            dragging = false
            gripPressed = false
        }

        override fun onDetachedFromWindow() {
            stopReordering()
            super.onDetachedFromWindow()
        }
    }

    init {
        this.ui = IosShelfUi(host)
        this.shelves = CatalogShelves(host)
        this.selectedShelf = shelf
        this.ownPlaylists = ownPlaylists
        this.settings = settings
        this.state = state
        this.actions = actions
        this.sections = CollectionView.group(items, ownPlaylists, shelf)
        this.order = getOrder()
        widthDp =
            host
                .getResources()
                .getConfiguration()
                .screenWidthDp
                .toFloat()
        setOrientation(LinearLayout.VERTICAL)
        setBackgroundColor(android.graphics.Color.BLACK)
        navigation = ui.row()
        navigation.setLayoutDirection(View.LAYOUT_DIRECTION_LTR)
        screen = FrameLayout(host)
        addView(screen, LinearLayout.LayoutParams(-1, -1))
        scroll = ScrollView(host)
        scroll.setVerticalScrollBarEnabled(false)
        scroll.setFillViewport(true)
        content = ui.column()
        scroll.addView(content, FrameLayout.LayoutParams(-1, -2))
        screen.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        ChromeFade.header(screen, scroll, ui.dp(56f))
        screen.addView(navigation, FrameLayout.LayoutParams(-1, ui.dp(56f), Gravity.TOP))
        drawNav()
        drawShelf()
        scroll.post(Runnable { scroll.scrollTo(0, state.offsets[selectedShelf]) })
        scroll.setOnScrollChangeListener(
            View.OnScrollChangeListener { v: View?, x: Int, y: Int, oldX: Int, oldY: Int ->
                state.offsets[selectedShelf] = y
            },
        )
    }

    private fun moveSection(
        section: CollectionView.Section?,
        target: Int,
    ) {
        val from: Int = order.indexOf(section)
        if (from < 0 || from == target || target < 0 || target >= order.size) return
        val active: View = content.findViewWithTag<View?>(section)
        // Both the finger and the accessibility dialog move one neighbouring section at a time.
        val other: View = content.findViewWithTag<View?>(order.get(target))
        // The layout swaps now, but the neighbour continues from its current visual Y.
        // This also handles reversing a swap while the 300 ms animation is in progress.
        val otherY: Float = other.getY()
        val activeY: Float = active.getY()
        val held: Boolean = active is ReorderBlock && active.dragging
        other.clearAnimation()
        other.animate().cancel()
        content.removeView(other)
        content.addView(other, content.indexOfChild(active) + (if (target < from) 1 else 0))
        slideAfterLayout(other, otherY)
        if (!held) slideAfterLayout(active, activeY)
        java.util.Collections.swap(order, from, target)
        reordered = true
    }

    private fun slideAfterLayout(
        block: View,
        previousY: Float,
    ) {
        block.addOnLayoutChangeListener(
            object : OnLayoutChangeListener {
                override fun onLayoutChange(
                    v: View,
                    left: Int,
                    top: Int,
                    right: Int,
                    bottom: Int,
                    oldLeft: Int,
                    oldTop: Int,
                    oldRight: Int,
                    oldBottom: Int,
                ) {
                    v.removeOnLayoutChangeListener(this)
                    if (!editing || v.getParent() !== content || (v is ReorderBlock && v.dragging)) return
                    v.setTranslationY(previousY - top)
                    v
                        .animate()
                        .translationY(0f)
                        .setDuration(300)
                        .setInterpolator(AccelerateDecelerateInterpolator())
                        .start()
                }
            },
        )
    }

    private fun finishEditing() {
        if (!editing) return
        persistOrder()
        editing = false
    }

    private fun persistOrder() {
        if (!reordered) return
        reordered = false
        val persisted: MutableList<CollectionView.Section> = this.storedOrder
        var next: Int = 0
        for (i: Int in persisted.indices) {
            if (sections.containsKey(persisted.get(i))) persisted.set(i, order.get(next++))
        }
        settings
            .edit()
            .putString(
                orderKey(),
                persisted.joinToString(",") { section -> section.id },
            ).apply()
    }

    private fun getOrder(): MutableList<CollectionView.Section> {
        val result: MutableList<CollectionView.Section> = this.storedOrder
        result.removeIf { section: CollectionView.Section? -> !sections.containsKey(section) }
        return result
    }

    private val storedOrder: MutableList<CollectionView.Section>
        get() {
            val result: MutableList<CollectionView.Section> =
                ArrayList<CollectionView.Section>()
            for (id: String? in settings
                .getString(orderKey(), "")!!
                .split(",".toRegex())
                .dropLastWhile { it.isEmpty() }
                .toTypedArray()) {
                for (section: CollectionView.Section in CollectionView.Section.entries) {
                    if (section.id == id && !result.contains(section)) {
                        result.add(section)
                    }
                }
            }
            for (section: CollectionView.Section? in CollectionView.Section.entries) {
                if (!result.contains(section)) result.add(section!!)
            }
            return result
        }

    private fun orderKey(): String = "collection_sections." + selectedShelf

    private fun playlistTile(
        width: Float,
        previews: MutableList<Catalog.Item>,
    ): FrameLayout {
        val tile: FrameLayout = FrameLayout(host)
        tile.setBackground(ui.capsule(0x14ffffff, 8f))
        tile.setClipToOutline(true)
        val inset: Int = ui.dp(4 * width / 76)
        val thumbnail: Int = ui.dp(32 * width / 76)
        for (i: Int in 0..<kotlin.math.min(4, previews.size)) {
            val box: FrameLayout.LayoutParams = FrameLayout.LayoutParams(thumbnail, thumbnail)
            box.setMargins(
                inset + (i % 2) * (thumbnail + inset),
                inset + (i / 2) * (thumbnail + inset),
                0,
                0,
            )
            tile.addView(host.art(previews.get(i), 4f), box)
        }
        tile.setContentDescription("Мои плейлисты")
        if (!editing) tile.setOnClickListener(View.OnClickListener { v: View? -> actions.openSection("my_playlists") })
        return tile
    }

    private fun spaced(
        width: Int,
        height: Int,
    ): LinearLayout.LayoutParams {
        val params: LinearLayout.LayoutParams = LinearLayout.LayoutParams(width, height)
        params.rightMargin = ui.dp(8f)
        return params
    }

    companion object {
        private val STEPS = intArrayOf(-1, 1)

        private fun group(
            items: MutableList<Catalog.Item>,
            ownPlaylists: MutableList<Catalog.Item>,
            shelf: Int,
        ): MutableMap<CollectionView.Section, MutableList<Catalog.Item>?> {
            val result: MutableMap<CollectionView.Section, MutableList<Catalog.Item>?> =
                EnumMap<CollectionView.Section, MutableList<Catalog.Item>?>(
                    CollectionView.Section::class.java,
                )
            for (item: Catalog.Item in items) {
                val section: CollectionView.Section? =
                    CollectionView.Section.forItem(item)
                if (section != null) {
                    result
                        .computeIfAbsent(section) { ignored: CollectionView.Section? -> ArrayList<Catalog.Item>() }!!
                        .add(item)
                }
            }
            if (shelf == 0 && !ownPlaylists.isEmpty()) {
                result.computeIfAbsent(CollectionView.Section.PLAYLISTS) { ignored: CollectionView.Section? -> ArrayList<Catalog.Item>() }
            }
            return result
        }
    }
}
