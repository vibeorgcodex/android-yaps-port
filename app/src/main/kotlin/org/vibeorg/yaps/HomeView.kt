package org.vibeorg.yaps

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.View.OnLayoutChangeListener
import android.view.View.OnLongClickListener
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.ViewTreeObserver.OnGlobalLayoutListener
import android.view.ViewTreeObserver.OnPreDrawListener
import android.view.ViewTreeObserver.OnScrollChangedListener
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import org.vibeorg.yaps.Catalog.Shelf
import org.vibeorg.yaps.HomeView.ArtworkSlot
import org.vibeorg.yaps.HomeView.MixSection
import org.vibeorg.yaps.HomeView.RecentCard
import org.vibeorg.yaps.HomeView.RecentStrip
import java.util.ArrayList
import java.util.Arrays
import java.util.Comparator
import java.util.HashMap
import java.util.HashSet
import java.util.function.DoubleConsumer

internal class HomeView private constructor(
    private val host: MainActivity,
    items: MutableList<Catalog.Item>,
    recent: MutableList<Catalog.Item>,
) : FrameLayout(host) {
    private val shelves: CatalogShelves
    private val catalogItems: MutableList<Catalog.Item>?
    private val receipt: PromoReceipt
    private val feedScroll: ScrollView
    private val feed: LinearLayout
    private val prefs: SharedPreferences
    private val presentation: SharedPreferences
    private val recentlyMode: String
    private val touchSlop: Int
    private val pendingArt: ArrayList<ArtworkSlot> = ArrayList<ArtworkSlot>()
    private val artworkBounds = android.graphics.Rect()
    private val artworkLayout = OnGlobalLayoutListener { this.showVisibleArtwork() }
    private val artworkScroll = OnScrollChangedListener { this.showVisibleArtwork() }
    private var recentStrip: RecentStrip? = null
    private var mixSection: MixSection? = null
    private var downX = 0f
    private var downY = 0f
    private var gestureOrigin = 0.0
    private var startRatio = 0.0
    private var lastRatio = 0.0
    private var pullEligible = false
    private var pullActive = false
    private var pullFrozen = false
    private var consumeUntilUp = false
    private var watchRecentVelocity = false
    private var suppressRecentFling = false
    private var pullPointer = MotionEvent.INVALID_POINTER_ID
    private var verticalDirection = 0
    private var verticalExtreme = 0f

    init {
        catalogItems = items
        shelves = CatalogShelves(host)
        receipt = PromoReceipt(host)
        prefs = HomeView.preferences(host)
        presentation = DeveloperMenuView.settings(host)
        recentlyMode = HomeView.recentMode(host)
        touchSlop =
            android.view.ViewConfiguration
                .get(host)
                .getScaledTouchSlop()
        setBackgroundColor(android.graphics.Color.BLACK)
        feedScroll =
            object : ScrollView(host) {
                override fun fling(velocityY: Int) {
                    if (!suppressRecentFling) super.fling(velocityY)
                }
            }
        feedScroll.setFillViewport(true)
        feedScroll.setVerticalScrollBarEnabled(false)
        addView(feedScroll, FrameLayout.LayoutParams(HomeView.MATCH, HomeView.MATCH))
        feedScroll.setClipChildren(false)
        feed = column()
        feed.setClipChildren(false)
        feed.setClipToPadding(false)
        feed.setPadding(
            0,
            host.dp(HomeView.HEADER_HEIGHT.toFloat()),
            0,
            host.chromeClearance() + host.dp(56f),
        )
        feedScroll.addView(feed, FrameLayout.LayoutParams(HomeView.MATCH, HomeView.WRAP))

        if (!recent.isEmpty() && !("hidden" == recentlyMode)) {
            recentStrip = RecentStrip(recent, false)
            recentStrip!!.setTranslationZ(1f)
            val recentLayout: LinearLayout.LayoutParams =
                LinearLayout.LayoutParams(HomeView.MATCH, HomeView.WRAP)
            recentLayout.topMargin =
                host.dp(
                    (
                        if (presentation.getBoolean("headerGapEnabled", true)) {
                            presentation.getInt("headerGap", 8)
                        } else {
                            16
                        }
                    ).toFloat(),
                )
            recentLayout.bottomMargin =
                host.dp(
                    (
                        if (presentation.getBoolean("heroGapEnabled", true)) {
                            presentation.getInt("heroGap", 24)
                        } else {
                            16
                        }
                    ).toFloat(),
                )
            feed.addView(recentStrip, recentLayout)
            if ("experiment" == recentlyMode) recentStrip!!.setVisibility(View.GONE)
        }
        if (host.usesPersonalCatalog()) {
            val storefront: PersonalStorefront = host.personalStorefront()
            if (storefront.supplied) {
                if (!storefront.mix.isEmpty()) {
                    mixSection = MixSection(storefront.mix)
                    feed.addView(
                        mixSection,
                        LinearLayout.LayoutParams(HomeView.MATCH, HomeView.WRAP),
                    )
                }
            } else {
                addPersonalMix(
                    host.discoveryRows(2),
                    host.discoveryRows(3),
                    host.audiobookRows(),
                    host.discoveryRows(1),
                )
            }
            for (section: PersonalStorefront.Section in PersonalStorefront.Section.entries) {
                val shelf: LinearLayout = column()
                shelf.setTag("home-shelf:" + section.id)
                feed.addView(shelf, LinearLayout.LayoutParams(HomeView.MATCH, HomeView.WRAP))
                drawPersonalShelf(shelf, section)
                if (section == PersonalStorefront.Section.CINEMA_TOP) {
                    for (row: Shelf in host.discoveryRows(2)) {
                        if (!PersonalPresentation.watchLater(row)) continue
                        shelves.personal(
                            feed,
                            mutableListOf<Shelf>(
                                Shelf(
                                    "Вы хотели посмотреть",
                                    "",
                                    "",
                                    false,
                                    row.items,
                                ),
                            ),
                            2,
                        )
                        break
                    }
                }
            }
        } else if (host.isDemoMode) {
            val films: Shelf = host.discoveryShelf(2)
            val music: Shelf = host.discoveryShelf(1)
            val books: Shelf = host.discoveryShelf(3)
            val mixed: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            val included: MutableSet<String?> = HashSet<String?>()
            val albums: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            for (item: Catalog.Item in items) {
                if ("album" == item.type &&
                    !IosAssets
                        .artworkKey(item)
                        .isEmpty() && HomeMusicCaption.artistFor(item, items) != null
                ) {
                    albums.add(item)
                }
            }
            // Albums belong to the public mix; the provider's ranked shelves retain their own membership and order.
            val groups: MutableList<MutableList<Catalog.Item>> =
                Arrays.asList<MutableList<Catalog.Item>?>(
                    films.items,
                    albums,
                    books.items,
                    music.items,
                )
            var length: Int = 0
            for (group: MutableList<Catalog.Item> in groups) {
                length =
                    kotlin.math.max(length, group.size)
            }
            for (rank: Int in 0..<length) {
                for (group: MutableList<Catalog.Item> in groups) {
                    if (rank < group.size) {
                        val item: Catalog.Item = group.get(rank)
                        if (included.add(item.key())) mixed.add(item)
                    }
                }
            }
            if (!mixed.isEmpty()) {
                mixSection = MixSection(mixed)
                feed.addView(mixSection, LinearLayout.LayoutParams(HomeView.MATCH, HomeView.WRAP))
            }
            addDiscovery(host.personalFilms(), 2)
            addDiscovery(films, 2)
            addDiscovery(music, 1)
            addDiscovery(books, 3)
        } else {
            addRegularFeed(items)
        }
        if (mixSection != null) {
            val shelfIndex: Int = feed.indexOfChild(mixSection) + 1
            if (shelfIndex < feed.getChildCount()) {
                val heading: View = feed.getChildAt(shelfIndex)
                val lp: LinearLayout.LayoutParams = heading.getLayoutParams() as LinearLayout.LayoutParams
                lp.topMargin += host.dp((32 - presentation.getInt("shelfLift", 32)).toFloat())
                heading.setLayoutParams(lp)
            }
        }
        addHeader("experiment" == recentlyMode && recentStrip != null, recent)
    }

    private fun drawPersonalShelf(
        shelf: LinearLayout,
        section: PersonalStorefront.Section,
    ) {
        val cards: MutableList<Catalog.Item> =
            if (section == PersonalStorefront.Section.FAVORITES) {
                host.personalSaved()
            } else {
                host.personalStorefront().items(section)
            }
        shelf.removeAllViews()
        val row: Shelf = Shelf(section.title, "", "", section.ranked(), cards)
        shelves.personal(shelf, mutableListOf<Shelf>(row), section.service)
    }

    fun updatePersonalFavorites() {
        val shelf: LinearLayout? = feed.findViewWithTag<LinearLayout?>("home-shelf:favorites")
        if (shelf != null) drawPersonalShelf(shelf, PersonalStorefront.Section.FAVORITES)
    }

    private fun addPersonalMix(
        movies: List<Shelf>,
        books: List<Shelf>,
        audio: List<Shelf>,
        music: List<Shelf>,
    ) {
        val editions: MutableList<Shelf> = ArrayList<Shelf>(books)
        editions.addAll(audio)
        val groups: MutableList<MutableList<Catalog.Item>> =
            Arrays.asList<MutableList<Catalog.Item>?>(
                HomeView.personalMixGroup(movies),
                HomeView.personalMixGroup(editions),
                HomeView.personalMixGroup(music),
            )
        val recommendations: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        val ranks: Int =
            kotlin.math.max(groups.get(0).size, kotlin.math.max(groups.get(1).size, groups.get(2).size))
        for (rank: Int in 0..<ranks) {
            for (group: MutableList<Catalog.Item> in groups) {
                if (rank < group.size && recommendations.size < 30) recommendations.add(group.get(rank)!!)
            }
        }
        if (!recommendations.isEmpty()) {
            mixSection = MixSection(recommendations)
            feed.addView(mixSection, LinearLayout.LayoutParams(HomeView.MATCH, HomeView.WRAP))
        }
    }

    private fun addDiscovery(
        shelf: Shelf?,
        tab: Int,
    ) {
        if (shelf == null) return
        if (shelf.items.isEmpty()) return
        shelves.media(feed, shelf.title, shelf.items, tab, shelf.ranked)
    }

    private fun addRegularFeed(items: MutableList<Catalog.Item>) {
        if (!items.isEmpty()) {
            mixSection = MixSection(items)
            feed.addView(mixSection, LinearLayout.LayoutParams(HomeView.MATCH, HomeView.WRAP))
        }
        val movies: MutableList<Catalog.Item> =
            sample(
                items,
                filter(items, "movie", "series"),
                "local-shelf-maid",
                "local-shelf-project",
                "local-shelf-drama",
            )
        val books: MutableList<Catalog.Item> =
            sample(
                items,
                filter(items, "book"),
                "local-shelf-dragons",
                "local-shelf-ninth",
                "local-shelf-atomic",
            )
        val artists: MutableList<Catalog.Item> =
            sample(
                items,
                filter(items, "artist"),
                "local-shelf-fortuna",
                "local-shelf-prince",
                "local-shelf-lutik",
            )
        val tracks: MutableList<Catalog.Item> = filter(items, "track")
        addDiscovery(host.personalFilms(), 2)
        shelves.media(feed, "Кино для вас", movies, 2, false)
        shelves.media(feed, "Музыка для вас", artists, 1, false)
        shelves.media(feed, "Книги для вас", books, 3, false)
        shelves.media(feed, "Топ кино за месяц", host.cinemaFeed().top, 2, true)
        shelves.tracks(feed, "Популярная музыка", tracks)
        shelves.media(feed, "Топ книг за месяц", host.topBooks(), 3, true)
    }

    private fun sample(
        all: MutableList<Catalog.Item>,
        fallback: MutableList<Catalog.Item>,
        vararg ids: String,
    ): MutableList<Catalog.Item> {
        val selected: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (id: String in ids) {
            for (item: Catalog.Item in all) {
                if (id == item.id) {
                    selected.add(item)
                    break
                }
            }
        }
        return if (selected.isEmpty()) fallback else selected
    }

    override fun onMeasure(
        width: Int,
        height: Int,
    ) {
        val paddingBottom: Int = host.chromeClearance() + host.dp(56f)
        if (feed.getPaddingBottom() != paddingBottom) {
            feed.setPadding(0, host.dp(HomeView.HEADER_HEIGHT.toFloat()), 0, paddingBottom)
        }
        super.onMeasure(width, height)
    }

    private fun addHeader(
        experimental: Boolean,
        recent: MutableList<Catalog.Item>,
    ) {
        ChromeFade.homeHeader(this, feedScroll, host.dp(HomeView.HEADER_HEIGHT.toFloat()))

        val toolbar: FrameLayout = FrameLayout(host)
        toolbar.setClipChildren(false)
        val logo: ImageView = asset("logoYandexPlus", ImageView.ScaleType.FIT_CENTER)
        logo.setContentDescription("Яндекс Плюс")
        val logoWidth: Int = host.dp(161.52f)
        val logoSlotWidth: Int = if (experimental) host.dp(84f) else logoWidth
        val logoSlot: FrameLayout = FrameLayout(host)
        logoSlot.addView(
            logo,
            FrameLayout.LayoutParams(logoWidth, host.dp(24f), Gravity.RIGHT or Gravity.CENTER_VERTICAL),
        )
        val logoLayout: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(
                logoSlotWidth,
                host.dp(24f),
                Gravity.LEFT or Gravity.CENTER_VERTICAL,
            )
        logoLayout.leftMargin = host.dp(16f)
        toolbar.addView(logoSlot, logoLayout)

        if (experimental && recentStrip != null) {
            val teaser: FrameLayout = FrameLayout(host)
            teaser.setContentDescription("Развернуть Recently")
            teaser.setFocusable(true)
            var nextX: Int = 0
            for (index: Int in 0..<kotlin.math.min(recent.size, 3)) {
                val item: Catalog.Item = recent.get(index)
                val picture: View = recentStrip!!.recentArt(item)
                val pictureHeight: Int = host.dp(if (movie(item)) 27.692f else 33.23f)
                val pictureWidth: Int = host.dp(recentWidth(item).toFloat()) * pictureHeight / host.dp(80f)
                val pictureLayout: FrameLayout.LayoutParams =
                    FrameLayout.LayoutParams(
                        pictureWidth,
                        pictureHeight,
                        Gravity.LEFT or Gravity.CENTER_VERTICAL,
                    )
                pictureLayout.leftMargin = nextX
                picture.setRotation((if (index % 2 == 0) -5 else 5).toFloat())
                teaser.addView(picture, pictureLayout)
                suppressChildAccessibility(picture)
                nextX += pictureWidth - host.dp(4f)
            }
            val teaserLayout: FrameLayout.LayoutParams =
                FrameLayout.LayoutParams(
                    host.dp(100f),
                    host.dp(44f),
                    Gravity.LEFT or Gravity.CENTER_VERTICAL,
                )
            teaserLayout.leftMargin = logoSlotWidth + host.dp(24f)
            toolbar.addView(teaser, teaserLayout)
            teaser.setOnClickListener(
                View.OnClickListener { view: View? ->
                    val expand: Boolean = recentStrip!!.getVisibility() != View.VISIBLE
                    recentStrip!!.setVisibility(if (expand) View.VISIBLE else View.GONE)
                    recentStrip!!.setExpanded(expand)
                    teaser.setContentDescription(if (expand) "Свернуть Recently" else "Развернуть Recently")
                    for (index: Int in 0..<teaser.getChildCount()) {
                        teaser.getChildAt(index).setAlpha((if (expand) 0 else 1).toFloat())
                    }
                },
            )
        }

        val lumen: View = HomeLumenView(host)
        if (!host.isDemoMode && presentation.getBoolean("lumenInSearch", false)) lumen.setVisibility(View.GONE)
        lumen.setId(R.id.home_lumen)
        lumen.setContentDescription("Люмен, меню разработчика")
        lumen.setFocusable(true)
        lumen.setOnClickListener(View.OnClickListener { view: View? -> host.showDeveloperMenu() })
        val lumenLayout: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(
                host.dp(72f),
                host.dp(72f),
                Gravity.END or Gravity.CENTER_VERTICAL,
            )
        lumenLayout.rightMargin = host.dp(64f)
        toolbar.addView(lumen, lumenLayout)

        val profile: FrameLayout = IosShelfUi(host).profileButton(Runnable { host.showHomeProfile() })
        val profileLayout: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(
                host.dp(48f),
                host.dp(48f),
                Gravity.END or Gravity.CENTER_VERTICAL,
            )
        profileLayout.rightMargin = host.dp(16f)
        toolbar.addView(profile, profileLayout)
        addView(
            toolbar,
            FrameLayout.LayoutParams(
                HomeView.MATCH,
                host.dp(HomeView.HEADER_HEIGHT.toFloat()),
                Gravity.TOP,
            ),
        )
    }

    private fun asset(
        key: String?,
        scale: ScaleType?,
    ): ImageView {
        val image: ImageView = ImageView(host)
        image.setScaleType(scale)
        IosAssets.apply(image, key)
        return image
    }

    private fun savesPromo(): Boolean =
        if (host.isDemoMode) {
            DeveloperMenuView.plusReactions(host)
        } else {
            presentation.getBoolean("promoSaveV2Enabled", true)
        }

    fun restorePositionFrom(previous: HomeView) {
        if (!(recentlyMode == previous.recentlyMode)) return
        if (mixSection != null && previous.mixSection != null) {
            val oldMix = checkNotNull(previous.mixSection)
            val mix = checkNotNull(mixSection)
            val prior = oldMix.current()
            if (prior != null) {
                for (i: Int in mix.deck.indices) {
                    if (prior.key() == mix.deck.get(i).key()) {
                        mix.index = i
                        mix.intro = oldMix.intro
                        break
                    }
                }
            }
        }
        val offsetY: Int = previous.feedScroll.getScrollY()
        var offsetX: Int = 0
        if (previous.recentStrip != null && recentStrip != null) {
            recentStrip!!.setVisibility(previous.recentStrip!!.getVisibility())
            recentStrip!!.expanded = previous.recentStrip!!.expanded
            recentStrip!!.applyScale()
            offsetX = previous.recentStrip!!.scroll.getScrollX()
        }
        val recentOffset: Int = offsetX
        getViewTreeObserver().addOnPreDrawListener(
            object : OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    getViewTreeObserver().removeOnPreDrawListener(this)
                    feedScroll.scrollTo(0, offsetY)
                    recentStrip?.scroll?.scrollTo(recentOffset, 0)
                    return true
                }
            },
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val observer: ViewTreeObserver = getViewTreeObserver()
        observer.addOnGlobalLayoutListener(artworkLayout)
        observer.addOnScrollChangedListener(artworkScroll)
    }

    override fun onDetachedFromWindow() {
        val observer: ViewTreeObserver = getViewTreeObserver()
        observer.removeOnGlobalLayoutListener(artworkLayout)
        observer.removeOnScrollChangedListener(artworkScroll)
        receipt.close()
        super.onDetachedFromWindow()
    }

    private fun showVisibleArtwork() {
        updateStationMotion()
        val tiles: MutableIterator<ArtworkSlot> = pendingArt.iterator()
        while (tiles.hasNext()) {
            val tile: ArtworkSlot = tiles.next()
            if (tile.getGlobalVisibleRect(artworkBounds)) {
                tiles.remove()
                tile.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                tile.addView(
                    host.art(tile.item, tile.radius),
                    FrameLayout.LayoutParams(HomeView.MATCH, HomeView.MATCH),
                )
            }
        }
    }

    fun updateStationMotion() {
        mixSection?.pager?.updateStationMotion()
    }

    private fun artTile(
        item: Catalog.Item,
        radius: Float,
    ): View {
        if (item.image.isEmpty() && IosAssets.artworkKey(item).isEmpty()) return host.art(item, radius)
        val tile: ArtworkSlot = ArtworkSlot(item, radius)
        pendingArt.add(tile)
        return tile
    }

    private inner class ArtworkSlot(
        @JvmField val item: Catalog.Item?,
        @JvmField val radius: Float,
    ) : FrameLayout(host) {
        init {
            setBackground(rounded(HomeView.PANEL, radius))
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (recentStrip == null) return super.dispatchTouchEvent(event)
        val density: Float = getResources().getDisplayMetrics().density
        val action: Int = event.getActionMasked()
        if (action == MotionEvent.ACTION_DOWN) {
            endRecentPull()
            consumeUntilUp = false
            suppressRecentFling = false
            pullPointer = event.getPointerId(0)
            downX = event.getX()
            downY = event.getY()
            verticalExtreme = downY
            verticalDirection = 0
            gestureOrigin = (feedScroll.getScrollY() / density).toDouble()
            pullEligible = recentStrip!!.getVisibility() == View.VISIBLE && (
                gestureOrigin < HomePolicy.PULL_START_LIMIT ||
                    (recentStrip!!.pullRatio > 0 && gestureOrigin < recentStrip!!.getHeight() / density)
            )
            watchRecentVelocity = pullEligible
            if (pullEligible && recentStrip!!.pullAnimator != null && recentStrip!!.pullAnimator!!.isRunning()) {
                recentStrip!!.beginPull()
                pullFrozen = true
            }
            startRatio = kotlin.math.max(0.0, kotlin.math.min(1.0, recentStrip!!.pullRatio))
            lastRatio = startRatio
        } else if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            // A second finger ends the pull. Android retains its own pointer tracking if it owns the stream.
            consumeUntilUp = consumeUntilUp or pullActive
            suppressRecentFling = suppressRecentFling or watchRecentVelocity
            endRecentPull()
        } else if (action == MotionEvent.ACTION_MOVE && !consumeUntilUp && pullPointer != MotionEvent.INVALID_POINTER_ID) {
            val finger: Int = event.findPointerIndex(pullPointer)
            if (finger >= 0) {
                val y: Float = event.getY(finger)
                val dx: Float = kotlin.math.abs(event.getX(finger) - downX)
                val dy: Float = y - downY
                if (watchRecentVelocity) trackRecentReversal(y)
                if (!pullActive && dx > touchSlop && dx > kotlin.math.abs(dy) * 1.3f) pullEligible = false
                if (pullEligible && (pullActive || (kotlin.math.abs(dy) > touchSlop && kotlin.math.abs(dy) > dx * 1.3f))) {
                    val travel: Double = (dy / density).toDouble()
                    val ratio: Double = HomePolicy.pullRatio(gestureOrigin, travel, startRatio)
                    if (!pullActive && (ratio > 0 || startRatio > 0)) {
                        val cancel: MotionEvent = MotionEvent.obtain(event)
                        cancel.setAction(MotionEvent.ACTION_CANCEL)
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        getParent().requestDisallowInterceptTouchEvent(true)
                        recentStrip!!.beginPull()
                        pullActive = true
                    }
                    if (pullActive) {
                        recentStrip!!.updatePull(
                            ratio,
                            HomePolicy.recentlyExpand(recentStrip!!.expanded, lastRatio, ratio),
                        )
                        val target: Int =
                            java.lang.Math.round(
                                HomePolicy.recentScrollOffset(gestureOrigin, travel, startRatio).toFloat() * density,
                            )
                        feedScroll.scrollTo(0, target)
                        lastRatio = ratio
                    }
                }
            }
        }
        // The native ScrollView must not see a release from an already cancelled drag.
        val handled: Boolean = consumeUntilUp || pullActive || super.dispatchTouchEvent(event)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            endRecentPull()
            consumeUntilUp = false
        }
        return handled
    }

    private fun trackRecentReversal(y: Float) {
        val distance: Float = y - verticalExtreme
        if (verticalDirection != 0 && distance * verticalDirection > 0) {
            verticalExtreme = y
        } else if (kotlin.math.abs(distance) > touchSlop) {
            val direction: Int = if (distance > 0) 1 else -1
            if (verticalDirection != 0 && verticalDirection != direction) suppressRecentFling = true
            verticalDirection = direction
            verticalExtreme = y
        }
    }

    private fun endRecentPull() {
        if (pullActive || pullFrozen) recentStrip!!.finishPull()
        if (pullActive && getParent() != null) getParent().requestDisallowInterceptTouchEvent(false)
        watchRecentVelocity = false
        pullFrozen = watchRecentVelocity
        pullActive = pullFrozen
        pullEligible = pullActive
        pullPointer = MotionEvent.INVALID_POINTER_ID
    }

    private inner class RecentStrip(
        items: MutableList<Catalog.Item>,
        expand: Boolean,
    ) : LinearLayout(host) {
        @JvmField val scroll: HorizontalScrollView
        private val widths: DoubleArray
        private val art: MutableList<View> = ArrayList<View>()
        private val captions: MutableList<TextView> = ArrayList<TextView>()
        private val cards: MutableList<LinearLayout> = ArrayList<LinearLayout>()

        @JvmField var expanded: Boolean

        @JvmField var pullRatio = 0.0
        private var expansion = 0.0
        private var anchorOffset = 0.0
        private var anchorScale = HomePolicy.COLLAPSED_SCALE
        private var displayedScale = HomePolicy.COLLAPSED_SCALE
        private var targetOffset = 0.0

        @JvmField var pullAnimator: ValueAnimator? = null
        private var expansionAnimator: ValueAnimator? = null
        private var pendingAnchor: OnPreDrawListener? = null

        init {
            setOrientation(LinearLayout.VERTICAL)
            scroll = horizontal()
            scroll.setId(R.id.recent_row)
            scroll.setContentDescription("Быстрый доступ")
            scroll.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES)
            scroll.setAccessibilityDelegate(
                object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        view: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(view!!, info)
                        info.addAction(
                            if (expanded) {
                                AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE
                            } else {
                                AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND
                            },
                        )
                    }

                    override fun performAccessibilityAction(
                        view: View,
                        actionId: Int,
                        args: Bundle?,
                    ): Boolean {
                        if (actionId == AccessibilityNodeInfo.ACTION_EXPAND) {
                            setExpanded(true)
                            return true
                        }
                        if (actionId == AccessibilityNodeInfo.ACTION_COLLAPSE) {
                            setExpanded(false)
                            return true
                        }
                        return super.performAccessibilityAction(view!!, actionId, args)
                    }
                },
            )
            val strip: LinearLayout = row()
            strip.setPadding(
                host.dp(HomePolicy.RECENT_LEADING.toFloat()),
                0,
                host.dp(HomePolicy.RECENT_TRAILING.toFloat()),
                0,
            )
            val count: Int = kotlin.math.min(items.size, 16)
            widths = DoubleArray(count)
            for (index: Int in 0..<count) {
                val item: Catalog.Item = items.get(index)
                widths[index] = (recentWidth(item) * getResources().getDisplayMetrics().density).toDouble()
                val card: LinearLayout = column()
                val cover: View = recentArt(item)
                if (index == 0) cover.setId(R.id.recent_first_art)
                card.addView(cover)
                val name: TextView = label(item.title, 13f, HomeView.TEXT, false)
                name.setMaxLines(2)
                name.setEllipsize(TextUtils.TruncateAt.END)
                name.setLineSpacing(0f, 1f)
                name.setPadding(0, host.dp(4f), 0, 0)
                card.addView(name, LinearLayout.LayoutParams(HomeView.MATCH, host.dp(36f)))
                card.setContentDescription(item.title)
                card.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES)
                suppressChildAccessibility(cover, name)
                card.setFocusable(true)
                card.setOnClickListener(View.OnClickListener { view: View? -> host.openRecent(item) })
                card.setForeground(ripple())
                val lp: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, HomeView.WRAP)
                if (index + 1 < count) lp.setMarginEnd(host.dp(HomePolicy.RECENT_GAP.toFloat()))
                strip.addView(card, lp)
                art.add(cover)
                captions.add(name)
                cards.add(card)
            }
            scroll.addView(strip, FrameLayout.LayoutParams(HomeView.WRAP, HomeView.WRAP))
            addView(scroll, LinearLayout.LayoutParams(HomeView.MATCH, HomeView.WRAP))
            expanded = expand
            applyScale()
        }

        fun beginPull() {
            if (pullAnimator != null) pullAnimator!!.cancel()
            anchorOffset = scroll.getScrollX().toDouble()
            anchorScale = displayedScale
        }

        fun updatePull(
            ratio: Double,
            targetExpanded: Boolean,
        ) {
            pullRatio = ratio
            if (targetExpanded != expanded) {
                expanded = targetExpanded
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                if (expansionAnimator != null) expansionAnimator!!.cancel()
                expansionAnimator =
                    animate(
                        expansion,
                        (if (expanded) 1 else 0).toDouble(),
                        if (expanded) 350 else 250,
                        DoubleConsumer { value: Double -> expansion = value },
                    )
            }
            renderProgress(true)
        }

        fun finishPull() {
            if (pullAnimator != null) pullAnimator!!.cancel()
            pullAnimator =
                animate(
                    pullRatio,
                    (if (expanded) 1 else 0).toDouble(),
                    if (expanded) 280 else 220,
                    DoubleConsumer { value: Double -> pullRatio = value },
                )
        }

        fun setExpanded(value: Boolean) {
            if (expanded == value) return
            beginPull()
            updatePull(pullRatio, value)
            finishPull()
        }

        fun animate(
            start: Double,
            end: Double,
            duration: Int,
            frame: DoubleConsumer,
        ): ValueAnimator? {
            if (!ValueAnimator.areAnimatorsEnabled() || kotlin.math.abs(start - end) < .00001) {
                frame.accept(end)
                renderProgress(true)
                return null
            }
            val animator: ValueAnimator = ValueAnimator.ofFloat(start.toFloat(), end.toFloat())
            animator.setDuration(duration.toLong())
            animator.setInterpolator(TimeInterpolator { t: Float -> HomePolicy.recentSpring(t.toDouble()).toFloat() })
            animator.addUpdateListener(
                AnimatorUpdateListener { time: ValueAnimator? ->
                    frame.accept((time!!.getAnimatedValue() as Float).toDouble())
                    renderProgress(true)
                },
            )
            animator.start()
            return animator
        }

        fun recentArt(item: Catalog.Item): View = RecentCard(item)

        fun applyScale() {
            pullRatio = (if (expanded) 1 else 0).toDouble()
            expansion = pullRatio
            renderProgress(false)
        }

        fun renderProgress(rememberCenter: Boolean) {
            val visual: Double = HomePolicy.recentVisualProgress(pullRatio, expansion)
            val scale: Double =
                HomePolicy.COLLAPSED_SCALE +
                    (HomePolicy.EXPANDED_SCALE - HomePolicy.COLLAPSED_SCALE) * visual
            val height: Int = host.dp((80 * scale).toFloat())
            val captionOpacity: Float = HomePolicy.recentCaptionOpacity(visual).toFloat()
            val rowHeight: Int = host.dp((68 + 80 * HomePolicy.recentReservationProgress(pullRatio)).toFloat())
            val row: ViewGroup.LayoutParams = scroll.getLayoutParams()
            if (row.height != rowHeight) {
                row.height = rowHeight
                scroll.setLayoutParams(row)
            }

            for (index: Int in cards.indices) {
                val card: LinearLayout = cards.get(index)
                val lp: ViewGroup.LayoutParams = card.getLayoutParams()
                val width: Int =
                    java.lang.Math
                        .round(widths[index] * scale)
                        .toInt()
                if (lp.width != width) {
                    lp.width = width
                    card.setLayoutParams(lp)
                }
                val cover: View = art.get(index)
                val media: ViewGroup.LayoutParams = cover.getLayoutParams()
                if (media.height != height) {
                    media.width = HomeView.MATCH
                    media.height = height
                    cover.setLayoutParams(media)
                }
                if (cover is RecentCard) cover.setVisualProgress(visual, captionOpacity)
                val caption: TextView = captions.get(index)
                caption.setVisibility(if (captionOpacity > 0) View.VISIBLE else View.GONE)
                caption.setAlpha(captionOpacity)
            }
            if (rememberCenter && kotlin.math.abs(scale - displayedScale) > .00001) {
                keepCenter(scale)
            }
            displayedScale = scale
        }

        fun keepCenter(scale: Double) {
            if (!scroll.isAttachedToWindow()) return
            targetOffset =
                HomePolicy.centerOffset(
                    anchorOffset,
                    scroll.getWidth().toDouble(),
                    widths,
                    anchorScale,
                    scale,
                    host.dp(HomePolicy.RECENT_GAP.toFloat()).toDouble(),
                    host.dp(HomePolicy.RECENT_LEADING.toFloat()).toDouble(),
                    host.dp(HomePolicy.RECENT_TRAILING.toFloat()).toDouble(),
                )
            if (pendingAnchor != null) return
            pendingAnchor =
                OnPreDrawListener {
                    scroll.getViewTreeObserver().removeOnPreDrawListener(pendingAnchor)
                    pendingAnchor = null
                    scroll.scrollTo(
                        java.lang.Math
                            .round(targetOffset)
                            .toInt(),
                        0,
                    )
                    true
                }
            scroll.getViewTreeObserver().addOnPreDrawListener(pendingAnchor)
        }

        override fun onDetachedFromWindow() {
            if (pullAnimator != null) pullAnimator!!.cancel()
            if (expansionAnimator != null) expansionAnimator!!.cancel()
            if (pendingAnchor != null) {
                scroll.getViewTreeObserver().removeOnPreDrawListener(pendingAnchor)
                pendingAnchor = null
            }
            super.onDetachedFromWindow()
        }
    }

    private inner class RecentCard(
        private val item: Catalog.Item,
    ) : FrameLayout(host) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private var captionOpacity = 0f
        private var lastRadius = -1

        init {
            var source: Drawable? = null
            if (!host.usesPersonalCatalog()) {
                val still: String =
                    if ("yura" == item.id) {
                        "mockVideoStill"
                    } else {
                        if ("fallen-angels" == item.id) {
                            "mockFallenAngelsStill"
                        } else {
                            "recentStill" +
                                item.id.replace(
                                    "kp-",
                                    "",
                                )
                        }
                    }
                source = HomeFixture.recentArtwork(host, item)
                if (source == null && movie(item)) source = IosAssets.image(host, still, host.dp(168f))
                if (source == null && "station" == item.type) {
                    source =
                        IosAssets.image(host, IosAssets.artworkKey(item), host.dp(112f))
                }
            }
            val image: View?
            if (source == null) {
                image = artTile(item, 0f)
            } else {
                val local: ImageView = ImageView(host)
                local.setImageDrawable(source)
                local.setScaleType(if ("station" == item.type) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP)
                image = local
            }
            val book: Boolean = "book" == item.type
            addView(
                if (book) BookFigure(host, image) else image,
                FrameLayout.LayoutParams(HomeView.MATCH, HomeView.MATCH),
            )
            setWillNotDraw(false)
            setClipToOutline(true)
            setVisualProgress(0.0, 0f)
        }

        fun setVisualProgress(
            progress: Double,
            opacity: Float,
        ) {
            captionOpacity = opacity
            val station: Boolean = "station" == item.type
            val round: Boolean = "artist" == item.type
            val radius: Int = host.dp(if (round) 64f else 6 + 6 * progress.toFloat())
            if (lastRadius != radius) {
                val shape: GradientDrawable = GradientDrawable()
                val book: Boolean = "book" == item.type
                shape.setColor(if (station || book) android.graphics.Color.TRANSPARENT else HomeView.PANEL)
                shape.setCornerRadius(radius.toFloat())
                setBackground(shape)
                setClipToOutline(!station && !book)
                lastRadius = radius
            }
            if (movie(item)) invalidate()
        }

        override fun dispatchDraw(canvas: android.graphics.Canvas) {
            super.dispatchDraw(canvas)
            if (movie(item)) {
                val start: Float = host.dp(4f).toFloat()
                val width: Float = kotlin.math.max(0f, getWidth() - 2 * start)
                val bottom: Float = getHeight() - start
                val top: Float = bottom - host.dp(3f)
                val radius: Float = host.dp(2f).toFloat()
                paint.setColor(0x1affffff)
                canvas.drawRoundRect(start, top, start + width, bottom, radius, radius, paint)
                if (item.duration > 0 && item.position > 0) {
                    paint.setColor(-0x277204)
                    val played: Float = width * kotlin.math.min(1f, item.position / item.duration.toFloat())
                    canvas.drawRoundRect(start, top, start + played, bottom, radius, radius, paint)
                }
                if (captionOpacity > 0 && item.duration > 0) {
                    val minutes: Int = (kotlin.math.max(0, item.duration - item.position) + 59) / 60
                    val remaining: String =
                        if (minutes >= 60) {
                            (minutes / 60).toString() + " ч " + minutes % 60 + " мин"
                        } else {
                            minutes.toString() + " мин"
                        }
                    paint.setTextAlign(android.graphics.Paint.Align.RIGHT)
                    paint.setColor((java.lang.Math.round(204 * captionOpacity) shl 24) or 0xffffff)
                    paint.setTextSize(host.dp(11f).toFloat())
                    paint.setTypeface(IosAssets.text(host, true))
                    paint.setShadowLayer(host.dp(3f).toFloat(), 0f, 0f, -0x4d000000)
                    canvas.drawText(remaining, (getWidth() - host.dp(8f)).toFloat(), top - host.dp(4f), paint)
                    paint.clearShadowLayer()
                }
            }
        }
    }

    private fun movie(item: Catalog.Item): Boolean = item.isCinema

    private fun saveTarget(item: Catalog.Item): Catalog.Item? {
        if (!artistWave(item)) return item
        val id: String = item.id.substring("artist-wave-".length)
        return Catalog.Item(
            "dz-" + id,
            "artist",
            item.title,
            "",
            "",
            "",
            "",
            "https://www.deezer.com/artist/" + id,
        )
    }

    private fun recentWidth(item: Catalog.Item): Int {
        when (item.type) {
            "ott-title", "ott-channel", "ott-collection", "ott-showcase", "series", "movie" -> return 120
            "book" -> return 54
            else -> return 80
        }
    }

    private inner class MixSection(
        items: MutableList<Catalog.Item>,
    ) : FrameLayout(host) {
        private val candidates: ArrayList<Catalog.Item>

        @JvmField val deck = ArrayList<Catalog.Item>()

        @JvmField val pager: MixPager

        @JvmField var removing = false

        @JvmField var index = 0

        @JvmField var intro = false

        init {
            if (host.getIntent().getBooleanExtra("qa_promo_intro", false) ||
                presentation.getBoolean(
                    "replayIntro",
                    false,
                )
            ) {
                HomeView.promoIntroConsumed = false
                presentation.edit().remove("replayIntro").apply()
                host.getIntent().removeExtra("qa_promo_intro")
            }
            setClipChildren(false)
            candidates =
                if (host.usesPersonalCatalog() || host.isDemoMode) {
                    ArrayList<Catalog.Item>(items)
                } else {
                    mixItems(
                        items,
                    )
                }
            restoreDeck()

            pager = MixPager(this)
            addView(pager, FrameLayout.LayoutParams(HomeView.MATCH, HomeView.WRAP))
        }

        fun restoreDeck() {
            if (host.referenceState()) {
                deck.addAll(candidates)
                index = HomePolicy.firstPromo(kindsInDeck(), 0)
                if (index == -1 && !deck.isEmpty()) index = 0
                return
            }
            val dismissed: MutableSet<String?> =
                prefs.getStringSet("dismissed", mutableSetOf<String?>())!!
            for (item: Catalog.Item in candidates) {
                if (!dismissed.contains(item.key())) deck.add(item)
            }
            val cursor: String = prefs.getString("cursor", "")!!
            for (candidate: Int in deck.indices) {
                if (deck.get(candidate).key() == cursor) {
                    index = candidate
                    return
                }
            }
            index =
                if (host.isPersonalMode && host.personalStorefront().supplied) {
                    0
                } else {
                    HomePolicy.firstPromo(kindsInDeck(), 0)
                }
            if (index == -1 && !deck.isEmpty()) index = 0
        }

        fun kindsInDeck(): MutableList<String?> {
            val kinds: MutableList<String?> = ArrayList<String?>()
            for (item: Catalog.Item in deck) kinds.add(item.type)
            return kinds
        }

        fun interact() {
            HomeView.promoIntroConsumed = true
            if (!intro) return
            intro = false
            val button: HomeReactionButton? =
                pager.detail.findViewById<HomeReactionButton?>(R.id.promo_save_reaction)
            if (button != null) button.collapse()
            val badge: View? = pager.detail.findViewById<View?>(R.id.promo_album_badge)
            if (badge != null) {
                badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO)
                badge
                    .animate()
                    .alpha(1f)
                    .setStartDelay(HomeReactionButton.collapseDuration(host))
                    .setDuration(200)
                    .start()
            }
        }

        fun dismissCurrent() {
            val item: Catalog.Item? = current()
            if (removing || item == null || !pager.isIdle) return
            interact()
            removing = true
            val dismissed: MutableSet<String?> =
                HashSet<String?>(prefs.getStringSet("dismissed", mutableSetOf<String?>()))
            dismissed.add(item.key())
            prefs.edit().putStringSet("dismissed", dismissed).apply()
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            receipt.show(PromoFeedbackCopy.disliked())
            pager.fadeDismissed(
                Runnable {
                    deck.removeAt(index)
                    index = if (deck.isEmpty()) 0 else java.lang.Math.floorMod(index, deck.size)
                    removing = false
                    changed(1)
                    if (deck.isEmpty()) pager.requestLayout()
                },
            )
        }

        fun resetDismissals() {
            prefs
                .edit()
                .remove("dismissed")
                .remove("cursor")
                .apply()
            deck.clear()
            restoreDeck()
            changed(0)
            pager.requestLayout()
        }

        fun like(view: View?) {
            val item: Catalog.Item? = current()
            val control: HomeReactionButton = view as HomeReactionButton
            if (removing || item == null || control.isSelected() || !pager.isIdle) return
            val expanded: Boolean = intro
            interact()
            control.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            val saves: Boolean = savesPromo()
            val purple: Boolean = presentation.getBoolean("promoPurpleFeedbackEnabled", false)
            control.setBackground(rounded(if (purple) -0x87c20d else android.graphics.Color.WHITE, 20f))
            val filled: String? =
                if (purple && !(host.isDemoMode && saves)) HomePolicy.selectedReactionIcon(item.type, saves) else null
            control.select(filled, if (purple) HomeView.TEXT else android.graphics.Color.BLACK)
            if (saves && !host.isSaved(saveTarget(item))) host.toggleSaved(saveTarget(item))
            prefs.edit().putBoolean("like:" + item.key(), true).apply()
            val controls: ViewGroup = control.getParent() as ViewGroup
            for (i: Int in 0..<controls.getChildCount()) controls.getChildAt(i).setEnabled(false)
            receipt.show(if (saves) PromoFeedbackCopy.saved() else PromoFeedbackCopy.liked())
            controls.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            controls
                .animate()
                .withLayer()
                .alpha(0f)
                .setStartDelay((if (expanded) 800 else 0).toLong())
                .setDuration((if (expanded) 300 else PromoFeedbackCopy.FADE_MS).toLong())
                .setInterpolator(DecelerateInterpolator())
                .withEndAction(
                    Runnable {
                        if (controls.getParent() === pager.detail) pager.detail.removeView(controls)
                    },
                ).start()
        }

        fun current(): Catalog.Item? = at(0)

        fun at(relative: Int): Catalog.Item? {
            if (deck.isEmpty()) return null
            return deck.get(java.lang.Math.floorMod(index + relative, deck.size))
        }

        fun move(direction: Int) {
            if (removing || deck.size < 2) return
            interact()
            index = java.lang.Math.floorMod(index + direction, deck.size)
            changed(direction)
            pager.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED)
        }

        fun changed(shift: Int) {
            val item: Catalog.Item? = current()
            if (item != null) prefs.edit().putString("cursor", item.key()).apply()
            pager.rebuild(shift, false)
        }

        fun size(): Int = deck.size
    }

    private inner class MixPager(
        private val area: MixSection,
    ) : FrameLayout(host) {
        private val visibleCards: ArrayList<PromoSlot> = ArrayList<PromoSlot>()
        private val projectedWidths: MutableMap<Catalog.Item?, DoubleArray?> =
            HashMap<Catalog.Item?, DoubleArray?>()

        @JvmField val detail: FrameLayout
        private val artLayers: BackdropSource
        private var reset: View? = null
        private var pendingDismissal: Runnable? = null
        private val upright = presentation.getBoolean("upright", true)
        private val depth = presentation.getBoolean("promoDepthEnabled", true)
        private val sideAngle = presentation.getInt("angle", 5).toFloat()
        private val sideOffset =
            (
                if (presentation.getBoolean("legacySideOffsetEnabled", true)) {
                    presentation.getInt("legacySideOffset", 32)
                } else {
                    0
                }
            ).toFloat()
        private var startX = 0f
        private var startY = 0f
        private var drag = 0f
        private var dragging = false
        private var haptic = false
        private var settle: ValueAnimator? = null
        private var measuredViewport = 0
        private var viewportDp = 0f
        private var scale = 0f
        private var centerY = 0
        private var stageHeight = 0
        private var step = 0f
        private var movingArt: View? = null
        private var motionStart: Long = 0
        private val motionBounds = android.graphics.Rect()
        private val advanceStation = Runnable { this.advanceStation() }

        init {
            setId(R.id.promo_pager)
            setClipChildren(false)
            setClipToPadding(false)
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES)
            artLayers = BackdropSource(host)
            artLayers.setClipChildren(false)
            addView(artLayers, FrameLayout.LayoutParams(HomeView.MATCH, HomeView.MATCH))
            detail = FrameLayout(host)
            detail.setClipChildren(false)
            detail.setClipToPadding(false)
            detail.setTranslationZ(host.dp(24f).toFloat())
            addView(detail, FrameLayout.LayoutParams(HomeView.MATCH, HomeView.MATCH))
            setAccessibilityDelegate(
                object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        view: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(view!!, info)
                        if (area.size() > 1) {
                            info.setScrollable(true)
                            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
                        }
                    }

                    override fun performAccessibilityAction(
                        view: View,
                        action: Int,
                        args: Bundle?,
                    ): Boolean {
                        if (area.size() > 1 && action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                            advance(1)
                            return true
                        }
                        if (area.size() > 1 && action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                            advance(-1)
                            return true
                        }
                        return super.performAccessibilityAction(view!!, action, args)
                    }
                },
            )
        }

        override fun onMeasure(
            widthMeasureSpec: Int,
            heightMeasureSpec: Int,
        ) {
            val width: Int = MeasureSpec.getSize(widthMeasureSpec)
            if (width != measuredViewport) {
                measuredViewport = width
                viewportDp = width / getResources().getDisplayMetrics().density
                scale = HomePolicy.viewportScale(viewportDp.toDouble()).toFloat()
                step =
                    host
                        .dp(
                            java.lang.Math
                                .round(180 * scale)
                                .toFloat(),
                        ).toFloat()
                val album: Float = DeveloperMenuView.mediaWidth(host, "album", viewportDp)
                val artist: Float = DeveloperMenuView.mediaWidth(host, "artist", viewportDp)
                val tallest: Double =
                    HomePolicy.tallestMedia(
                        DeveloperMenuView.mediaWidth(host, "movie", viewportDp).toDouble(),
                        DeveloperMenuView.mediaWidth(host, "book", viewportDp).toDouble(),
                        album.toDouble(),
                        artist.toDouble(),
                    )
                val center: Double = HomePolicy.carouselCenterY(viewportDp.toDouble(), tallest)
                centerY = host.dp(center.toFloat())
                stageHeight =
                    host.dp(HomePolicy.carouselHeight(center, tallest, album.toDouble(), artist.toDouble()).toFloat())
                projectedWidths.clear()
                rebuild(0, true)
            }
            super.onMeasure(
                widthMeasureSpec,
                MeasureSpec.makeMeasureSpec(
                    if (area.size() == 0) host.dp(56f) else stageHeight,
                    MeasureSpec.EXACTLY,
                ),
            )
        }

        val isIdle: Boolean
            get() = !dragging && settle == null

        fun rebuild(
            shift: Int,
            resized: Boolean,
        ) {
            if (measuredViewport == 0) return
            cancelSettle()
            val previous: ArrayList<PromoSlot> = ArrayList<PromoSlot>(visibleCards)
            visibleCards.clear()
            drag = 0f
            if (reset != null) {
                removeView(reset)
                reset = null
            }
            if (area.current() == null) {
                stopStationMotion()
                artLayers.removeAllViews()
                detail.removeAllViews()
                reset = action("Показать рекомендации снова", true)
                reset!!.setTranslationZ(host.dp(25f).toFloat())
                addView(
                    reset,
                    FrameLayout.LayoutParams(HomeView.WRAP, HomeView.WRAP, Gravity.CENTER),
                )
                reset!!.setOnClickListener(View.OnClickListener { view: View? -> area.resetDismissals() })
                return
            }

            val neighbours: Int =
                if (area.size() < 2) {
                    0
                } else if (viewportDp >= 920) {
                    3
                } else if (viewportDp >= 540) {
                    2
                } else {
                    1
                }
            // An additional offscreen slot covers each edge during the swipe.
            val radius: Int = if (neighbours == 0) 0 else neighbours + 1
            // Reserve the exact positions first. Short decks can repeat the same item at both edges.
            for (offset: Int in -radius..radius) {
                val slot: PromoSlot? = if (resized) null else takeSlot(previous, area.at(offset), offset + shift, true)
                visibleCards.add(slot!!)
            }
            for (offset: Int in -radius..radius) {
                val index: Int = offset + radius
                var slot: PromoSlot? = visibleCards.get(index)
                if (slot == null && !resized) slot = takeSlot(previous, area.at(offset), offset + shift, false)
                if (slot == null) {
                    slot = PromoSlot(area.at(offset)!!, offset)
                    addPage(slot)
                }
                slot.offset = offset
                slot.preparePositions()
                updatePageFocus(slot)
                if (kotlin.math.abs(offset) <= 1 && slot.glow == null) {
                    addGlow(slot)
                } else if (kotlin.math.abs(offset) > 1 && slot.glow != null) {
                    artLayers.removeView(slot.glow)
                    slot.glow = null
                }
                visibleCards.set(index, slot)
            }
            for (slot: PromoSlot in previous) {
                artLayers.removeView(slot.card)
                if (slot.shadow != null) artLayers.removeView(slot.shadow)
                if (slot.glow != null) artLayers.removeView(slot.glow)
            }
            rebuildFeedback()
            positionCards(0f)
            updateStationMotion()
            if (area.size() > 2 * radius + 1) {
                prefetchArtwork(area.at(-radius - 1)!!)
                prefetchArtwork(area.at(radius + 1)!!)
            }
        }

        fun prefetchArtwork(item: Catalog.Item) {
            val key: String = promoAsset(item)
            val width: Float = promoWidth(item)
            val pixelsWide: Int = host.dp(width)
            val pixelsHigh: Int = host.dp(if (isPoster(item)) width * 1.5f else width)
            val styledWave: Boolean = artistWave(item)
            if (key.isEmpty() && !styledWave) return
            host.prepareLocalArtwork(
                Runnable {
                    if (!styledWave || HomeFixture.waveArtwork(
                            host,
                            item,
                            kotlin.math.max(pixelsWide, pixelsHigh),
                        ) == null
                    ) {
                        IosAssets.image(host, key, pixelsWide, pixelsHigh)
                    }
                },
            )
        }

        fun takeSlot(
            candidates: MutableList<PromoSlot>,
            item: Catalog.Item?,
            position: Int,
            exact: Boolean,
        ): PromoSlot? {
            var match: PromoSlot? = null
            var distance: Int = Int.MAX_VALUE
            for (slot: PromoSlot in candidates) {
                val offset: Int = kotlin.math.abs(slot.offset - position)
                if (slot.item == item && (!exact || offset == 0) && offset < distance) {
                    match = slot
                    distance = offset
                }
            }
            if (match != null) candidates.remove(match)
            return match
        }

        fun addGlow(slot: PromoSlot) {
            val portrait: Boolean = artistWave(slot.item) || "artist" == slot.item.type
            val corner: Float = if (portrait) slot.width / 2 else (if ("station" == slot.item.type) 0 else 18).toFloat()
            val glow: HomePromoGlow =
                HomePromoGlow(
                    host,
                    slot.item,
                    promoAsset(slot.item),
                    slot.width,
                    slot.height,
                    corner,
                    scale,
                )
            val margin: Int = host.dp(2 * HomePromoGlow.PADDING * scale)
            val layout: FrameLayout.LayoutParams =
                FrameLayout.LayoutParams(
                    host.dp(slot.width) + margin,
                    host.dp(slot.height) + margin,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                )
            layout.topMargin = centerY - layout.height / 2
            artLayers.addView(glow, 0, layout)
            slot.glow = glow
        }

        fun addShadow(slot: PromoSlot) {
            when (slot.item.type) {
                "track", "album", "artist", "playlist", "station", "book", "audiobook" -> {}

                else -> {
                    return
                }
            }
            val width: Int = host.dp(slot.width)
            val height: Int = host.dp(slot.height)
            val radius: Int =
                kotlin.math.max(1, java.lang.Math.round(kotlin.math.max(width * .72f, height * .56f)))
            val drop: Int = java.lang.Math.round(height * .14f)
            val shadow: View = View(host)
            val ink: GradientDrawable = GradientDrawable()
            ink.setGradientType(GradientDrawable.RADIAL_GRADIENT)
            ink.setGradientRadius(radius.toFloat())
            ink.setColors(intArrayOf(-0x53000000, 0x66000000, android.graphics.Color.TRANSPARENT))
            shadow.setBackground(ink)
            shadow.setOutlineProvider(null)
            shadow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
            val layout: FrameLayout.LayoutParams =
                FrameLayout.LayoutParams(2 * radius, 2 * radius, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            layout.topMargin = centerY + drop - radius
            // Tilt and scale around the cover's centre, even though the ink sits below it.
            shadow.setPivotX(radius.toFloat())
            shadow.setPivotY((radius - drop).toFloat())
            shadow.setCameraDistance(slot.card!!.getCameraDistance())
            artLayers.addView(shadow, layout)
            slot.shadow = shadow
        }

        fun addPage(slot: PromoSlot) {
            val item: Catalog.Item = slot.item
            val circle: Boolean = "artist" == item.type || artistWave(item)
            val petal: Boolean = "station" == item.type
            val card: FrameLayout = FrameLayout(host)
            slot.card = card
            val book: Boolean = "book" == item.type
            val corner: Float = if (circle) slot.width / 2 else 18f
            if (!petal && !book) {
                card.setBackground(rounded(HomeView.PANEL, corner))
                card.setClipToOutline(true)
            }
            val cover: View = promoArtwork(slot, petal)
            slot.cover = cover
            if (petal) {
                card.setClipChildren(false)
                slot.waveArt = cover
            }
            if (book) {
                val frame: BookFigure = BookFigure(host, cover, corner)
                card.addView(frame, FrameLayout.LayoutParams(HomeView.MATCH, HomeView.MATCH))
            } else {
                card.addView(cover, FrameLayout.LayoutParams(HomeView.MATCH, HomeView.MATCH))
                if (!petal) {
                    val line: GradientDrawable = rounded(android.graphics.Color.TRANSPARENT, corner)
                    line.setStroke(kotlin.math.max(1, host.dp(.66f)), 0x14ffffff)
                    card.setForeground(line)
                }
            }
            suppressChildAccessibility(cover)
            card.setContentDescription("Открыть рекомендацию: " + item.title)
            card.setOnClickListener(
                View.OnClickListener { view: View? ->
                    if (!this.isIdle || area.removing) return@OnClickListener
                    if (slot.offset == 0) {
                        area.interact()
                        if ("track" == item.type) {
                            host.playSearchResult(item, area.deck)
                        } else if ("station" == item.type) {
                            host.playStation(item)
                        } else {
                            host.open(item)
                        }
                    } else {
                        advance(java.lang.Integer.signum(slot.offset))
                    }
                },
            )
            card.setCameraDistance(host.dp(slot.width * (1f / .6f + 2f)).toFloat())
            val layout: FrameLayout.LayoutParams =
                FrameLayout.LayoutParams(
                    host.dp(slot.width),
                    host.dp(slot.height),
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                )
            layout.topMargin = centerY - layout.height / 2
            addShadow(slot)
            artLayers.addView(card, layout)
        }

        fun updatePageFocus(slot: PromoSlot) {
            val center: Boolean = slot.offset == 0
            val card: View = slot.card!!
            card.setId(if (center) R.id.promo_center_art else View.NO_ID)
            if (HomeFixture.CREAM_SODA == slot.item.id) slot.cover!!.setId(if (center) R.id.promo_reference_cream_soda else View.NO_ID)
            card.setImportantForAccessibility(
                if (center) {
                    View.IMPORTANT_FOR_ACCESSIBILITY_YES
                } else {
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                },
            )
            card.setOnLongClickListener(
                if (center) {
                    OnLongClickListener { view: View? ->
                        if (!this.isIdle || area.removing) return@OnLongClickListener false
                        val saved: Boolean = host.toggleSaved(saveTarget(slot.item))
                        view!!.announceForAccessibility(if (saved) "Сохранено в «Моё»" else "Удалено из «Моё»")
                        true
                    }
                } else {
                    null
                },
            )
            card.setLongClickable(center)
            card.setFocusable(center)
        }

        fun promoArtwork(
            slot: PromoSlot,
            petal: Boolean,
        ): View {
            val item: Catalog.Item = slot.item
            val key: String = promoAsset(item)
            val image: ImageView = ImageView(host)
            image.setScaleType(if (petal) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP)
            if (host.usesPersonalCatalog()) {
                val source: Drawable? = IosAssets.image(host, key, host.dp(slot.width), host.dp(slot.height))
                if (movie(item) && (source == null || source.getIntrinsicWidth() >= source.getIntrinsicHeight())) {
                    return host.moviePoster(
                        item,
                        0f,
                    )
                }
                image.setImageDrawable(source)
                return image
            }
            var original: Drawable? =
                HomeFixture.waveArtwork(host, item, host.dp(kotlin.math.max(slot.width, slot.height)))
            if (original == null) original = IosAssets.image(host, key, host.dp(slot.width), host.dp(slot.height))
            image.setImageDrawable(original)
            if (original != null) {
                if (("album" == item.type || "track" == item.type) && item.image.startsWith("https://") &&
                    original is BitmapDrawable
                ) {
                    val local: Bitmap = original.getBitmap()
                    image.setTag(
                        R.id.minimum_cover_pixels,
                        kotlin.math.min(local.getWidth(), local.getHeight()),
                    )
                    image.addOnLayoutChangeListener(
                        OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int ->
                            if ((r - l != or - ol || b - t != ob - ot) &&
                                (local.getWidth() < r - l || local.getHeight() < b - t)
                            ) {
                                host.loadRemoteArtwork(item.image, image)
                            }
                        },
                    )
                }
                return image
            }
            return host.art(item, 0f)
        }

        fun styleReference(artist: Catalog.Item): TextView {
            val label: TextView = promoCaption("В стиле " + artist.title, HomeView.MUTED, true)
            label.setMaxLines(1)
            label.setEllipsize(TextUtils.TruncateAt.END)
            label.setOnClickListener(
                View.OnClickListener { v: View? ->
                    if (this.isIdle && !area.removing) {
                        area.interact()
                        host.open(artist)
                    }
                },
            )
            return label
        }

        fun fadeDismissed(advance: Runnable?) {
            pendingDismissal = advance
            for (slot: PromoSlot in visibleCards) {
                if (slot.offset != 0) continue
                slot.card!!
                    .animate()
                    .withLayer()
                    .alpha(0f)
                    .setDuration(PromoFeedbackCopy.FADE_MS.toLong())
                    .start()
                if (slot.shadow != null) {
                    slot.shadow!!
                        .animate()
                        .alpha(0f)
                        .setDuration(PromoFeedbackCopy.FADE_MS.toLong())
                        .start()
                }
                if (slot.glow != null) {
                    slot.glow!!
                        .animate()
                        .alpha(0f)
                        .setDuration(PromoFeedbackCopy.FADE_MS.toLong())
                        .start()
                }
            }
            detail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            detail
                .animate()
                .alpha(0f)
                .setDuration(PromoFeedbackCopy.FADE_MS.toLong())
                .withEndAction(Runnable { this.finishDismissal() })
                .start()
        }

        fun finishDismissal() {
            val advance: Runnable? = pendingDismissal
            if (advance == null) return
            pendingDismissal = null
            detail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO)
            advance.run()
        }

        fun rebuildFeedback() {
            detail.removeAllViews()
            val item: Catalog.Item? = area.current()
            if (item == null) return
            val width: Float = promoWidth(item)
            val height: Float = promoHeight(item, width)
            val top: Int = centerY - host.dp(height) / 2
            val bottom: Int = centerY + host.dp(height) / 2
            val inset: Int = (measuredViewport - host.dp(width)) / 2
            val artist: Boolean = "artist" == item.type
            val album: Boolean = "album" == item.type || "playlist" == item.type
            val track: Boolean = "track" == item.type
            val station: Boolean = "station" == item.type
            if (movie(item) || "book" == item.type || (host.usesPersonalCatalog() && "audiobook" == item.type)) {
                val synopsis: TextView = label(promoSynopsis(item), 13f, HomeView.TEXT, false)
                synopsis.setMaxLines(3)
                synopsis.setEllipsize(TextUtils.TruncateAt.END)
                synopsis.setGravity(Gravity.CENTER_HORIZONTAL)
                synopsis.setLineSpacing(
                    kotlin.math
                        .max(
                            0,
                            host.dp(16f) + synopsis.getPaint().getFontMetricsInt().ascent -
                                synopsis.getPaint().getFontMetricsInt().descent,
                        ).toFloat(),
                    1f,
                )
                val lp: FrameLayout.LayoutParams =
                    FrameLayout.LayoutParams(
                        kotlin.math.min(host.dp(300f), kotlin.math.max(1, measuredViewport - host.dp(32f))),
                        HomeView.WRAP,
                        Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                    )
                lp.topMargin = bottom + host.dp(12f)
                detail.addView(synopsis, lp)
            } else if (album || track || artist || station) {
                val lp: FrameLayout.LayoutParams =
                    FrameLayout.LayoutParams(
                        host.dp(width),
                        HomeView.WRAP,
                        Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                    )
                lp.topMargin = bottom + host.dp(8f)
                val reference: Catalog.Item? = host.personalMixArtist(item)
                if (album || track) {
                    val metadata: HomeMusicCaption =
                        HomeMusicCaption(
                            host,
                            item,
                            catalogItems ?: mutableListOf(),
                            java.util.function.Consumer { target: Catalog.Item? ->
                                if (this.isIdle && !area.removing) {
                                    area.interact()
                                    host.open(target)
                                }
                            },
                        )
                    if (reference == null) {
                        detail.addView(metadata, lp)
                    } else {
                        val caption: LinearLayout = column()
                        caption.addView(metadata)
                        caption.addView(styleReference(reference))
                        detail.addView(caption, lp)
                    }
                } else {
                    val caption: LinearLayout = column()
                    if (station && artistWave(item)) {
                        caption.addView(
                            promoCaption(
                                "Моя волна в стиле",
                                HomeView.MUTED,
                                true,
                            ),
                        )
                    }
                    caption.addView(promoCaption(item.title, HomeView.TEXT, true))
                    if (artist && reference != null) caption.addView(styleReference(reference))
                    if (station && !artistWave(item)) {
                        caption.addView(
                            promoCaption(
                                "Моя волна",
                                HomeView.MUTED,
                                true,
                            ),
                        )
                    }
                    detail.addView(caption, lp)
                }
            }

            val reacted: Boolean = prefs.getBoolean("like:" + item.key(), false) || host.isSaved(saveTarget(item))
            if (!reacted && !HomeView.promoIntroConsumed && isAttachedToWindow() && isShown()) {
                HomeView.promoIntroConsumed = true
                area.intro = true
            }
            if (album && !host.isDemoMode && !host.usesPersonalCatalog()) {
                val badge: TextView = label("Новое", 13f, HomeView.TEXT, true)
                badge.setId(R.id.promo_album_badge)
                badge.setGravity(Gravity.CENTER)
                badge.setAlpha((if (area.intro) 0 else 1).toFloat())
                if (area.intro) badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
                artLayers.glass(badge, 6f, 0x49333333, 0)
                val lp: FrameLayout.LayoutParams =
                    FrameLayout.LayoutParams(host.dp(53.34f), host.dp(20f), Gravity.TOP or Gravity.LEFT)
                lp.leftMargin = inset + host.dp(8f)
                lp.topMargin = top + host.dp(8f)
                detail.addView(badge, lp)
            }

            if (reacted) return
            val controls: LinearLayout = row()
            controls.setGravity(Gravity.CENTER_VERTICAL)
            val saves: Boolean = savesPromo()
            val plus: Boolean = host.isDemoMode && saves
            val dismiss: ImageView = reaction(if (plus) "iconCross" else "promoDislike", "Не рекомендовать")
            dismiss.setOnClickListener(View.OnClickListener { view: View? -> area.dismissCurrent() })
            controls.addView(dismiss, LinearLayout.LayoutParams(host.dp(40f), host.dp(40f)))
            val likeLayout: LinearLayout.LayoutParams = LinearLayout.LayoutParams(HomeView.WRAP, host.dp(40f))
            likeLayout.leftMargin = host.dp(6f)
            val iconKey: String = if (plus) "iconAdd" else HomePolicy.reactionIcon(item.type, saves)
            val title: String = if (saves) "Сохранить" else "Рекомендовать"
            val accessibleTitle: String = if (saves) "Сохранить в «Моё»" else title
            val rightMargin: Int = kotlin.math.max(host.dp(8f), inset + (if (station) 0 else host.dp(8f)))
            val available: Int = measuredViewport - rightMargin - host.dp((8 + 40 + 6).toFloat())
            val like: HomeReactionButton =
                HomeReactionButton(host, iconKey, title, accessibleTitle, area.intro, available, dismiss)
            artLayers.glass(like, 20f, 0x2bffffff, if (station) 0x24ffffff else 0)
            like.setForeground(ripple())
            like.setOnClickListener(View.OnClickListener { view: View? -> area.like(view) })
            controls.addView(like, likeLayout)
            val controlsLayout: FrameLayout.LayoutParams =
                FrameLayout.LayoutParams(HomeView.WRAP, HomeView.WRAP, Gravity.TOP or Gravity.RIGHT)
            controlsLayout.rightMargin = rightMargin
            controlsLayout.topMargin =
                kotlin.math.max(
                    0,
                    top -
                        host.dp(
                            (
                                if (station) {
                                    48
                                } else if (artist) {
                                    0
                                } else {
                                    20
                                }
                            ).toFloat(),
                        ),
                )
            detail.addView(controls, controlsLayout)
        }

        fun reaction(
            assetKey: String?,
            text: String?,
        ): ImageView {
            val button: ImageView = asset(assetKey, ImageView.ScaleType.FIT_CENTER)
            button.setColorFilter(HomeView.TEXT)
            artLayers.glass(button, 20f, 0x25ffffff, if ("station" == area.current()!!.type) 0x24ffffff else 0)
            button.setForeground(ripple())
            button.setPadding(host.dp(10f), host.dp(10f), host.dp(10f), host.dp(10f))
            button.setContentDescription(text)
            button.setFocusable(true)
            return button
        }

        fun promoCaption(
            value: String?,
            color: Int,
            centered: Boolean,
        ): TextView {
            val caption: TextView = label(value, 15f, color, false)
            caption.setMaxLines(2)
            caption.setEllipsize(TextUtils.TruncateAt.END)
            if (centered) caption.setGravity(Gravity.CENTER_HORIZONTAL)
            return caption
        }

        fun promoWidth(item: Catalog.Item): Float {
            if (host.usesPersonalCatalog() && item.isCinema) {
                return DeveloperMenuView.mediaWidth(
                    host,
                    "movie",
                    viewportDp,
                )
            }
            if (host.usesPersonalCatalog() && "audiobook" == item.type) {
                return DeveloperMenuView.mediaWidth(
                    host,
                    "album",
                    viewportDp,
                )
            }
            return DeveloperMenuView.mediaWidth(host, item.type, viewportDp)
        }

        fun promoHeight(
            item: Catalog.Item,
            width: Float,
        ): Float {
            if ("book" == item.type) {
                val cover: Drawable? = IosAssets.image(host, promoAsset(item), 32)
                val aspect: Double =
                    if (cover == null || cover.getIntrinsicHeight() <= 0) {
                        2.0 / 3
                    } else {
                        cover.getIntrinsicWidth() / cover.getIntrinsicHeight().toDouble()
                    }
                return java.lang.Math
                    .round(width / kotlin.math.max(0.6, kotlin.math.min(0.75, aspect)).toFloat())
                    .toFloat()
            }
            return if (isPoster(item)) {
                java.lang.Math
                    .round(width * 1.5f)
                    .toFloat()
            } else {
                width
            }
        }

        private inner class PromoSlot(
            @JvmField val item: Catalog.Item,
            @JvmField var offset: Int,
        ) {
            @JvmField val width: Float

            @JvmField val height: Float

            @JvmField val sideRatio: Float

            @JvmField val centerTilt: Float

            @JvmField val sideTilt: Float

            @JvmField var card: View? = null

            @JvmField var cover: View? = null

            @JvmField var glow: View? = null

            @JvmField var shadow: View? = null

            @JvmField var waveArt: View? = null

            @JvmField var previousX: Float = 0f

            @JvmField var centerX: Float = 0f

            @JvmField var nextX: Float = 0f

            init {
                val appearance: java.util.Random = java.util.Random(item.key().hashCode().toLong())
                centerTilt = 2 + 2 * appearance.nextFloat()
                sideTilt = 4.5f + 2 * appearance.nextFloat()
                width = promoWidth(item)
                height = promoHeight(item, width)
                sideRatio =
                    kotlin.math.min(1f, java.lang.Math.round((if (isPoster(item)) 162 else 169) * scale) / width)
            }

            fun preparePositions() {
                if (viewportDp <= 402) return
                val density: Float = getResources().getDisplayMetrics().density
                previousX = density * snappedX(offset, -1)
                centerX = density * snappedX(offset, 0)
                nextX = density * snappedX(offset, 1)
            }
        }

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            if (area.removing) return true
            if (settle != null || area.size() < 2) return false
            when (event.getActionMasked()) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.getX()
                    startY = event.getY()
                    dragging = false
                    haptic = false
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx: Float = event.getX() - startX
                    val dy: Float = event.getY() - startY
                    if (kotlin.math.abs(dx) > touchSlop && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.25f) {
                        dragging = true
                        area.interact()
                        getParent().requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }

                else -> {}
            }
            return false
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!dragging) return super.onTouchEvent(event)
            when (event.getActionMasked()) {
                MotionEvent.ACTION_MOVE -> {
                    val dx: Float = event.getX() - startX
                    positionCards(kotlin.math.max(-step, kotlin.math.min(step, dx)))
                    if (kotlin.math.abs(drag) >= step * .5f && !haptic) {
                        haptic = true
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }

                MotionEvent.ACTION_UP -> {
                    val direction: Int =
                        if (kotlin.math.abs(drag) < step * .24f) 0 else (if (drag < 0) 1 else -1)
                    settle(direction)
                }

                MotionEvent.ACTION_CANCEL -> {
                    settle(0)
                }

                else -> {}
            }
            return true
        }

        fun advance(direction: Int) {
            if (area.removing || area.size() < 2 || settle != null) return
            area.interact()
            haptic = false
            settle(direction)
        }

        fun positionCards(nextDrag: Float) {
            drag = nextDrag
            val relativePage: Float = -drag / kotlin.math.max(1f, step)
            val motion: Boolean = depth && ValueAnimator.areAnimatorsEnabled()
            val visibleCount: Int = if (viewportDp >= 920) 7 else 5
            for (slot: PromoSlot in visibleCards) {
                val p: Float = slot.offset - relativePage
                val progress: Float = smooth(kotlin.math.min(1f, kotlin.math.abs(p)))
                val z: Float = host.dp(8f) * (2 - kotlin.math.min(2f, kotlin.math.abs(p)))
                val x: Float = slotX(slot, relativePage)
                val y: Float = host.dp((11 + sideOffset) * scale) * progress
                val drawScale: Float = 1 + (slot.sideRatio - 1) * progress
                val rotation: Float =
                    if (upright) {
                        sideAngle * progress * kotlin.math.sign(p)
                    } else {
                        (
                            -(slot.centerTilt + (slot.sideTilt - slot.centerTilt) * progress) *
                                kotlin.math.cos(java.lang.Math.PI * p).toFloat()
                        )
                    }
                val tilt: Float = if (motion) 4 * progress else 0f
                val turn: Float =
                    if (motion) {
                        -20 *
                            kotlin.math
                                .sin(
                                    kotlin.math.max(
                                        -1f,
                                        kotlin.math.min(1f, p),
                                    ) * java.lang.Math.PI / 2,
                                ).toFloat()
                    } else {
                        0f
                    }
                val alpha: Float = 1 - smooth((kotlin.math.abs(p) - visibleCount / 2 - .25f) * 4)
                positionLayer(slot.card!!, x, y, z, drawScale, rotation, tilt, turn, alpha)
                if (slot.shadow != null) {
                    positionLayer(
                        slot.shadow!!,
                        x,
                        y,
                        z - .01f,
                        drawScale,
                        rotation,
                        tilt,
                        turn,
                        alpha,
                    )
                }
                if (slot.glow != null) slot.glow!!.setAlpha(.5f * kotlin.math.max(0f, 1f - kotlin.math.abs(p)))
            }
            val detailsAlpha: Float = kotlin.math.max(0f, 1f - kotlin.math.abs(relativePage) * 5)
            detail.setAlpha(detailsAlpha)
            artLayers.setGlassSamplingEnabled(detailsAlpha > 0)
        }

        fun positionLayer(
            layer: View,
            x: Float,
            y: Float,
            z: Float,
            size: Float,
            rotation: Float,
            tilt: Float,
            turn: Float,
            alpha: Float,
        ) {
            layer.setTranslationX(x)
            layer.setTranslationY(y)
            layer.setTranslationZ(z)
            layer.setScaleX(size)
            layer.setScaleY(size)
            layer.setRotation(rotation)
            layer.setRotationX(tilt)
            layer.setRotationY(turn)
            layer.setAlpha(alpha)
        }

        fun slotX(
            slot: PromoSlot,
            page: Float,
        ): Float {
            if (viewportDp <= 402) return (slot.offset - page) * step
            val from: Float = if (page < 0) slot.previousX else slot.centerX
            val to: Float = if (page < 0) slot.centerX else slot.nextX
            return from + (to - from) * smooth(if (page < 0) 1 + page else page)
        }

        fun snappedX(
            slot: Int,
            anchor: Int,
        ): Float {
            if (slot == anchor) return 0f
            val direction: Int = java.lang.Integer.signum(slot - anchor)
            var distance: Float = 0f
            var current: Int = anchor
            while (current != slot) {
                val a: Catalog.Item? = area.at(current)
                val b: Catalog.Item? = area.at(current + direction)
                val type: Int = if (current == anchor) 0 else 1
                val widthsA: DoubleArray = projection(a!!)
                val widthsB: DoubleArray = projection(b!!)
                distance +=
                    HomePolicy
                        .carouselDistance(
                            widthsA[type],
                            widthsB[1],
                            widthsA[type + 2],
                            widthsB[3],
                            viewportDp.toDouble(),
                        ).toFloat()
                current += direction
            }
            return direction * distance
        }

        fun projection(item: Catalog.Item): DoubleArray {
            val cached: DoubleArray? = projectedWidths.get(item)
            if (cached != null) return cached
            val appearance: java.util.Random = java.util.Random(item.key().hashCode().toLong())
            val mainTilt: Double = (2 + 2 * appearance.nextFloat()).toDouble()
            val edgeTilt: Double = 4.5 + 2 * appearance.nextFloat()
            val station: Boolean = "station" == item.type
            val result: DoubleArray = DoubleArray(4)
            for (pair: Int in 0..1) {
                val width: Float = if (pair == 0) viewportDp else 402f
                val media: Float = DeveloperMenuView.mediaWidth(host, item.type, width)
                result[2 * pair] =
                    HomePolicy.projectedWidth(
                        media.toDouble(),
                        isPoster(item),
                        station,
                        true,
                        width.toDouble(),
                        if (upright) 0.0 else mainTilt,
                    )
                result[2 * pair + 1] =
                    HomePolicy.projectedWidth(
                        media.toDouble(),
                        isPoster(item),
                        station,
                        false,
                        width.toDouble(),
                        if (upright) sideAngle.toDouble() else edgeTilt,
                    )
            }
            projectedWidths.put(item, result)
            return result
        }

        fun smooth(value: Float): Float {
            val x: Float = kotlin.math.max(0f, kotlin.math.min(1f, value))
            return x * x * (3 - 2 * x)
        }

        fun settle(direction: Int) {
            dragging = false
            if (direction != 0 && !haptic) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (!ValueAnimator.areAnimatorsEnabled()) {
                positionCards(0f)
                if (direction != 0) area.move(direction)
                return
            }
            val animation: ValueAnimator = ValueAnimator.ofFloat(drag, -direction * step)
            settle = animation
            animation.setDuration((if (direction == 0) 180 else 400).toLong())
            animation.setInterpolator(DecelerateInterpolator())
            animation.addUpdateListener(
                AnimatorUpdateListener { frame: ValueAnimator? ->
                    positionCards(frame!!.getAnimatedValue() as Float)
                },
            )
            animation.addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(ended: Animator) {
                        if (settle !== animation) return
                        settle = null
                        if (direction != 0) area.move(direction)
                    }
                },
            )
            animation.start()
        }

        fun cancelSettle() {
            if (settle == null) return
            val animation: ValueAnimator? = settle
            settle = null
            animation!!.cancel()
            positionCards(0f)
        }

        fun updateStationMotion() {
            var next: View? = null
            if (isAttachedToWindow() && getWindowVisibility() == View.VISIBLE && hasWindowFocus() &&
                ValueAnimator.areAnimatorsEnabled()
            ) {
                for (slot: PromoSlot in visibleCards) {
                    if (slot.waveArt != null && host.isStationPlaying(slot.item) &&
                        slot.waveArt!!.getGlobalVisibleRect(motionBounds)
                    ) {
                        next = slot.waveArt
                        break
                    }
                }
            }
            if (next === movingArt) return
            stopStationMotion()
            if (next != null) {
                movingArt = next
                motionStart = android.os.SystemClock.uptimeMillis()
                postOnAnimation(advanceStation)
            }
        }

        fun advanceStation() {
            if (movingArt == null) return
            val seconds: Double = (android.os.SystemClock.uptimeMillis() - motionStart) / 1000.0
            val entrance: Double = (1 - kotlin.math.cos(kotlin.math.min(seconds / 1.6, 1.0) * java.lang.Math.PI)) / 2
            val phase: Double = kotlin.math.max(0.0, seconds - 1.6) * 2 * java.lang.Math.PI
            val breath: Double = (1 + kotlin.math.cos(phase / 4.8)) / 2
            val sway: Double = kotlin.math.sin(phase / 8)
            val stretch: Double = kotlin.math.sin(phase / 6.4)
            movingArt!!.setScaleX((1 + entrance * (.025 + .065 * breath + .015 * stretch)).toFloat())
            movingArt!!.setScaleY((1 + entrance * (.035 + .095 * breath - .015 * stretch)).toFloat())
            movingArt!!.setRotation((entrance * (-3 + 6 * sway)).toFloat())
            val density: Float = getResources().getDisplayMetrics().density
            movingArt!!.setTranslationX((density * entrance * 3 * sway).toFloat())
            movingArt!!.setTranslationY((-density * entrance * (2 + 8 * breath)).toFloat())
            postOnAnimation(advanceStation)
        }

        fun stopStationMotion() {
            removeCallbacks(advanceStation)
            if (movingArt == null) return
            movingArt!!.setScaleX(1f)
            movingArt!!.setScaleY(1f)
            movingArt!!.setRotation(0f)
            movingArt!!.setTranslationX(0f)
            movingArt!!.setTranslationY(0f)
            movingArt = null
        }

        override fun onWindowFocusChanged(focused: Boolean) {
            super.onWindowFocusChanged(focused)
            updateStationMotion()
        }

        override fun onDetachedFromWindow() {
            cancelSettle()
            if (pendingDismissal != null) {
                detail.animate().cancel()
                post(Runnable { this.finishDismissal() })
            }
            stopStationMotion()
            super.onDetachedFromWindow()
        }
    }

    private fun promoSynopsis(item: Catalog.Item): String {
        if (host.usesPersonalCatalog()) return if (item.description.isEmpty()) item.title else item.description
        when (item.id) {
            "kp-4540126" -> return "Пол Атрейдес объединяется с фрименами и выбирает между любовью и судьбой целой вселенной."
            "kp-589290" -> return "Офицер Кей раскрывает тайну, способную изменить будущее людей и репликантов."
            "kp-258687" -> return "Команда исследователей отправляется за пределы Солнечной системы в поисках нового дома для человечества."
            else -> return item.description
        }
    }

    private fun artistWave(item: Catalog.Item): Boolean = !host.usesPersonalCatalog() && item.id.startsWith("artist-wave-")

    private fun promoAsset(item: Catalog.Item): String {
        if (host.usesPersonalCatalog() && "station" == item.type) {
            val context: JSONObject = host.personalWaveContext(item)
            var artwork: String = if (context.length() == 0) item.image else context.optString("artworkAsset")
            if (artwork.isEmpty()) artwork = context.optString("shapeAsset")
            if (!PersonalCatalog.path(artwork).isEmpty()) return artwork.substring(6)
            val stations: MutableList<Catalog.Item> = host.personalStations()
            for (i: Int in stations.indices) {
                if (stations.get(i)!!.id == item.id) return WaveStation.personal(item, i).agent
            }
            return ""
        }
        if (host.usesPersonalCatalog()) {
            if (movie(item)) return host.bundledMoviePoster(item)
            return if (PersonalCatalog.path(item.image).isEmpty()) "" else item.image.substring(6)
        }
        if (item.image.startsWith("asset:")) return item.image.substring(6)
        when (item.id) {
            "zamirovskaya-things" -> return "mockBookZamirovskaya"
            "fedorova-35-july" -> return "mockBookFedorova"
            "technofeudalism" -> return "mockBookCover"
            HomeFixture.CREAM_SODA -> return "promoHQCreamArtist"
            HomeFixture.ZOLOTO -> return "promoHQZolotoArtist"
            "artist-wave-8287582" -> return "promoHQAntohaArtist"
            "artist-wave-11052788" -> return "promoHQMonetochkaArtist"
            "artist-wave-57812002" -> return "promoHQDoraArtist"
            else -> return IosAssets.artworkKey(item)
        }
    }

    private fun mixItems(items: MutableList<Catalog.Item>): ArrayList<Catalog.Item> {
        val result: ArrayList<Catalog.Item> = ArrayList<Catalog.Item>()
        val used: MutableSet<String?> = HashSet<String?>()
        val artists: MutableSet<String?> = HashSet<String?>()
        val movies: MutableList<Catalog.Item> = filter(items, "movie")
        movies.removeIf { item: Catalog.Item? -> item!!.position > 0 }
        val albums: MutableList<Catalog.Item> = filter(items, "album")
        val books: MutableList<Catalog.Item> = filter(items, "book")
        books.removeIf { item: Catalog.Item? -> item!!.id.startsWith("demo-") }
        books.add(
            0,
            Catalog.Item(
                "fedorova-35-july",
                "book",
                "35 июля. Но это не точно",
                "Аня Фёдорова",
                "Две повести Ани Фёдоровой о детстве на стыке девяностых и нулевых: бабушка, тамагочи, приволжский город",
                "",
                "",
                "",
            ),
        )
        books.add(
            0,
            Catalog.Item(
                "zamirovskaya-things",
                "book",
                "Некоторые вещи уже произошли",
                "Татьяна Замировская",
                "Рассказы Татьяны Замировской о катастрофах и о том, как они меняют память, язык и нас самих",
                "",
                "",
                "",
            ),
        )
        val portraits: MutableList<Catalog.Item> = filter(items, "artist")
        portraits.removeIf { item: Catalog.Item? -> item!!.id.startsWith("local-shelf-") }
        val stations: MutableList<Catalog.Item> = filter(items, "station")
        stations.sortWith(
            Comparator.comparing<Catalog.Item?, Boolean?>(
                java.util.function.Function { item: Catalog.Item? ->
                    !artistWave(
                        item!!,
                    )
                },
            ),
        )
        if (!stations.isEmpty() && artistWave(stations.get(0)!!)) {
            artists.add(promoArtistKey(stations.get(0)!!))
        }

        val groups: MutableList<MutableList<Catalog.Item>> =
            Arrays.asList<MutableList<Catalog.Item>?>(
                movies,
                albums,
                books,
                portraits,
                stations,
            )
        var rounds: Int = 0
        for (group: MutableList<Catalog.Item> in groups) {
            rounds =
                kotlin.math.max(rounds, group.size)
        }
        var round: Int = 0
        while (round < rounds && result.size < 30) {
            for (group: MutableList<Catalog.Item> in groups) {
                if (round >= group.size || result.size == 30) continue
                val item: Catalog.Item = group.get(round)
                if (!used.add(item.key())) continue
                val artistKey: String = promoArtistKey(item)
                val firstArtistWave: Boolean = round == 0 && group === stations && artistWave(item)
                if (!artistKey.isEmpty() && !firstArtistWave && !artists.add(artistKey)) continue
                result.add(item)
            }
            round++
        }
        if (result.isEmpty()) result.addAll(items.subList(0, kotlin.math.min(items.size, 16)))
        return HomeFixture.mix(result, items)
    }

    private fun promoArtistKey(item: Catalog.Item): String {
        when (item.type) {
            "album" -> {
                if (!item.relatedId.isEmpty()) return item.relatedId.replace("dz-", "")
                return item.subtitle.lowercase()
            }

            "artist" -> {
                return item.id.replace("dz-", "")
            }

            "station" -> {
                return if (artistWave(item)) item.id.substring("artist-wave-".length) else ""
            }

            else -> {
                return ""
            }
        }
    }

    private fun filter(
        items: MutableList<Catalog.Item>,
        vararg types: String?,
    ): MutableList<Catalog.Item> {
        val allowed: MutableList<String?> = Arrays.asList<String?>(*types)
        val result: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (item: Catalog.Item in items) {
            if (allowed.contains(item.type)) result.add(item)
        }
        return result
    }

    private fun isPoster(item: Catalog.Item): Boolean = item.isCinema || "book" == item.type

    private fun suppressChildAccessibility(vararg children: View) {
        for (child: View in children) {
            child.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        }
    }

    private fun horizontal(): HorizontalScrollView {
        val scroller: HorizontalScrollView = HorizontalScrollView(host)
        scroller.setHorizontalScrollBarEnabled(false)
        scroller.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS)
        return scroller
    }

    private fun column(): LinearLayout {
        val layout: LinearLayout = LinearLayout(host)
        layout.setOrientation(LinearLayout.VERTICAL)
        return layout
    }

    private fun row(): LinearLayout {
        val layout: LinearLayout = LinearLayout(host)
        layout.setOrientation(LinearLayout.HORIZONTAL)
        return layout
    }

    private fun label(
        text: String?,
        sp: Float,
        color: Int,
        bold: Boolean,
    ): TextView {
        val view: TextView = TextView(host)
        view.setText(text)
        view.setTextColor(color)
        view.setTextSize(sp)
        view.setTypeface(IosAssets.text(host, bold))
        view.setIncludeFontPadding(false)
        return view
    }

    private fun action(
        text: String?,
        filled: Boolean,
    ): TextView {
        val view: TextView = label(text, 13f, HomeView.ACCENT, true)
        view.setGravity(Gravity.CENTER)
        view.setMinHeight(host.dp(48f))
        view.setPadding(host.dp(8f), host.dp(4f), host.dp(8f), host.dp(4f))
        view.setFocusable(true)
        view.setAccessibilityDelegate(
            object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfo,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host!!, info)
                    info.setClassName("android.widget.Button")
                }
            },
        )
        if (filled) view.setBackground(rounded(HomeView.PANEL_ACTIVE, 14f))
        view.setForeground(ripple())
        return view
    }

    private fun rounded(
        color: Int,
        radius: Float,
    ): GradientDrawable {
        val shape: GradientDrawable = GradientDrawable()
        shape.setColor(color)
        shape.setCornerRadius(host.dp(radius).toFloat())
        return shape
    }

    private fun ripple(): RippleDrawable =
        RippleDrawable(
            ColorStateList.valueOf(0x28ffffff),
            null,
            rounded(android.graphics.Color.WHITE, 12f),
        )

    companion object {
        private var promoIntroConsumed = false
        private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private val TEXT = android.graphics.Color.WHITE
        private const val MUTED = -0x66000001
        private const val PANEL = -0xdfdfe0
        private const val PANEL_ACTIVE = -0xe7e7e8
        private val ACCENT = android.graphics.Color.WHITE
        private const val PREFS = "yaps.home"
        private const val RECENT_MODE = "recent_mode"

        private const val HEADER_HEIGHT = 56

        @JvmStatic fun create(
            host: MainActivity,
            items: MutableList<Catalog.Item>,
            recent: MutableList<Catalog.Item>,
        ): View = HomeView(host, items, recent)

        @JvmStatic fun recentMode(host: MainActivity): String = HomeView.preferences(host).getString(HomeView.RECENT_MODE, "standard")!!

        @JvmStatic fun setRecentMode(
            host: MainActivity,
            mode: String?,
        ) {
            if (!mutableListOf<String?>("standard", "experiment", "hidden").contains(mode)) {
                throw java.lang.IllegalArgumentException("Unknown recent mode")
            }
            HomeView
                .preferences(host)
                .edit()
                .putString(HomeView.RECENT_MODE, mode)
                .apply()
        }

        private fun preferences(host: MainActivity): SharedPreferences = host.sessionPreferences(HomeView.PREFS)

        private fun personalMixGroup(shelves: List<Shelf>): MutableList<Catalog.Item> {
            val titles: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            val seen: MutableSet<String?> = HashSet<String?>()
            for (shelf: Shelf in shelves) {
                for (item: Catalog.Item in shelf.items) {
                    if (PersonalCatalog.path(item.image).isEmpty() || "station" == item.type ||
                        (item.isOtt && !("ott-title" == item.type)) ||
                        ("track" == item.type && PersonalCatalog.path(item.media).isEmpty())
                    ) {
                        continue
                    }
                    if (seen.add(item.key())) titles.add(item)
                    if (titles.size == 30) return titles
                }
            }
            return titles
        }
    }
}
