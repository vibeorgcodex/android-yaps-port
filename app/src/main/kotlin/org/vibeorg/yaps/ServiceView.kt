package org.vibeorg.yaps

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Paint.FontMetricsInt
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.media.MediaPlayer.OnPreparedListener
import android.net.ConnectivityManager
import android.os.Build
import android.text.TextUtils
import android.util.SparseArray
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.TextureView
import android.view.TextureView.SurfaceTextureListener
import android.view.View
import android.view.View.MeasureSpec
import android.view.View.OnAttachStateChangeListener
import android.view.View.OnLayoutChangeListener
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver.OnPreDrawListener
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import org.vibeorg.yaps.Catalog.Shelf
import org.vibeorg.yaps.ServiceView.FadeView
import org.vibeorg.yaps.ServiceView.MaskFrame
import org.vibeorg.yaps.ServiceView.MusicHero
import org.vibeorg.yaps.ServiceView.PetalBlob
import org.vibeorg.yaps.ServiceView.Promo
import org.vibeorg.yaps.ServiceView.PromoGlow
import org.vibeorg.yaps.ServiceView.ShaderLoop
import java.io.IOException
import java.util.ArrayList
import java.util.Arrays
import java.util.HashSet
import java.util.LinkedHashMap
import java.util.WeakHashMap
import java.util.function.IntConsumer
import java.util.function.IntFunction

/** Native counterparts of MusicHomeScreen, CinemaHomeScreen and BooksHomeScreen.  */
internal class ServiceView private constructor(
    private val host: MainActivity,
    private val tab: Int,
    private val items: MutableList<Catalog.Item>,
    private var recents: MutableList<Catalog.Item>,
    private val primaryAction: java.util.function.Consumer<Catalog.Item?>,
    private val openProfile: Runnable?,
) : FrameLayout(host) {
    internal class Session {
        @JvmField val promos: IntArray = IntArray(5)

        @JvmField var stationIndex: Int = 0
        val personalPath: MutableList<String?> = ArrayList<String?>()
        var nestedSelection: String = ""
    }

    private val session: ServiceView.Session
    private val referenceMusic: Boolean

    private var online: MutableList<Catalog.Item> =
        mutableListOf<Catalog.Item>()
    private var filter: Int
    private var layoutWidth: Int
    private val content: FrameLayout
    private var topBar: FrameLayout? = null
    private var filterStrip: HorizontalScrollView? = null
    private var filterButtons: LinearLayout? = null
    private var feed: ScrollView? = null
    private val headerFade: ChromeFade
    private var statusInset = 0
    private var promoRegion: FrameLayout? = null
    private var promoHeight = 0
    private var musicHero: MusicHero? = null
    private var personalHero: PersonalWaveHero? = null
    private var recentMusicSection: LinearLayout? = null
    private var recentlyHeardRow: LinearLayout? = null
    private val artistButtons: MutableList<Runnable> = ArrayList<Runnable>()
    private var currentTrack: Catalog.Item? = null
    private var playing = false

    init {
        referenceMusic = host.getIntent().getBooleanExtra("qa_service_reference", false)
        filter =
            kotlin.math.max(
                0,
                kotlin.math.min(
                    filterCount() - 1,
                    host.getIntent().getIntExtra("qa_service_filter", 0),
                ),
            )
        session =
            ServiceView.SESSIONS.computeIfAbsent(host) { ignored: MainActivity? -> ServiceView.Session() }
        layoutWidth =
            java.lang.Math.round(
                host.getResources().getDisplayMetrics().widthPixels /
                    host.getResources().getDisplayMetrics().density,
            )
        setBackgroundColor(android.graphics.Color.BLACK)
        content = FrameLayout(host)
        addView(content, FrameLayout.LayoutParams(-1, -1))
        headerFade = ChromeFade.header(this, content, dp(ServiceView.NAV_HEIGHT.toFloat()))
        buildTopBar()
        render()
    }

    fun drawsPromoUnderStatusBar(): Boolean = tab == ServiceView.MUSIC || tab == ServiceView.CINEMA || tab == ServiceView.BOOKS

    fun setStatusInset(inset: Int) {
        if (!drawsPromoUnderStatusBar() || statusInset == inset) return
        statusInset = inset
        if (personalHero != null) personalHero!!.setStatusInset(inset)
        val nav: FrameLayout.LayoutParams = topBar!!.getLayoutParams() as FrameLayout.LayoutParams
        nav.topMargin = inset
        topBar!!.setLayoutParams(nav)
        headerFade.height(inset + dp(ServiceView.NAV_HEIGHT.toFloat()))
        if (promoRegion != null) {
            val region: LinearLayout.LayoutParams = promoRegion!!.getLayoutParams() as LinearLayout.LayoutParams
            region.height = promoHeight + inset
            promoRegion!!.setLayoutParams(region)
        }
        if (feed != null && promoRegion == null && (host.usesPersonalCatalog() || (tab == ServiceView.MUSIC && filter != 0))) {
            val column: View = feed!!.getChildAt(0)
            column.setPadding(
                0,
                statusInset + (if (host.usesPersonalCatalog()) dp(ServiceView.NAV_HEIGHT.toFloat()) else 0),
                0,
                column.getPaddingBottom(),
            )
        }
    }

    fun updateOnline(entries: MutableList<Catalog.Item>) {
        if (entries.isEmpty() || online == entries) return
        online = ArrayList<Catalog.Item>(entries)
        if ((filter == 0 && tab != ServiceView.MUSIC) || (filter == 1 && tab == ServiceView.MUSIC)) refreshFeed()
    }

    fun updateRecents(entries: MutableList<Catalog.Item>) {
        recents = entries
        if (tab == ServiceView.CINEMA && filter == 0) refreshFeed()
    }

    private fun refreshFeed() {
        val offset: Int = if (feed == null) 0 else feed!!.getScrollY()
        render()
        val refreshed: ScrollView? = feed
        if (offset > 0 && refreshed != null) refreshed.post(Runnable { refreshed.scrollTo(0, offset) })
    }

    fun updatePlayback(
        active: Catalog.Item?,
        isPlaying: Boolean,
    ) {
        currentTrack = active
        playing = isPlaying
        if (musicHero != null) musicHero!!.updateGlyph()
        if (personalHero != null) personalHero!!.updatePlayback(active, isPlaying)
        for (update: Runnable in artistButtons) update.run()
    }

    fun scrollToTop() {
        if (feed != null) feed!!.smoothScrollTo(0, 0)
    }

    override fun onMeasure(
        widthSpec: Int,
        heightSpec: Int,
    ) {
        val viewport: Int =
            java.lang.Math.round(MeasureSpec.getSize(widthSpec) / getResources().getDisplayMetrics().density)
        if (viewport > 0 && viewport != layoutWidth) {
            layoutWidth = viewport
            render()
        }
        super.onMeasure(widthSpec, heightSpec)
    }

    private fun buildTopBar() {
        topBar = FrameLayout(host)
        topBar!!.setId(R.id.service_top_nav)
        topBar!!.setLayoutDirection(View.LAYOUT_DIRECTION_LTR)
        addView(topBar, FrameLayout.LayoutParams(-1, dp(ServiceView.NAV_HEIGHT.toFloat()), Gravity.TOP))

        val row: LinearLayout = LinearLayout(host)
        row.setGravity(Gravity.CENTER_VERTICAL)
        topBar!!.addView(row, FrameLayout.LayoutParams(-1, -1))

        filterStrip = horizontal()
        filterStrip!!.setHorizontalFadingEdgeEnabled(true)
        filterStrip!!.setFadingEdgeLength(dp(32f))
        filterButtons = LinearLayout(host)
        filterButtons!!.setGravity(Gravity.CENTER_VERTICAL)
        filterButtons!!.setPadding(dp(ServiceView.EDGE.toFloat()), 0, dp(32f), 0)
        filterStrip!!.addView(filterButtons, FrameLayout.LayoutParams(-2, -1))
        row.addView(filterStrip, LinearLayout.LayoutParams(0, dp(40f), 1f))

        val profile: FrameLayout = IosShelfUi(host).profileButton(checkNotNull(openProfile))
        val avatarParams: LinearLayout.LayoutParams = LinearLayout.LayoutParams(dp(48f), dp(48f))
        avatarParams.rightMargin = dp(ServiceView.EDGE.toFloat())
        row.addView(profile, avatarParams)
        renderFilters()
    }

    private fun filterCount(): Int =
        if (host.usesPersonalCatalog()) {
            2
        } else if (host.isDemoMode) {
            2
        } else {
            ServiceView.FILTERS[tab]!!.size
        }

    private fun renderFilters() {
        filterButtons!!.removeAllViews()
        val ui: IosShelfUi = IosShelfUi(host)
        for (i: Int in 0..<filterCount()) {
            val index: Int = i
            val pill: TextView =
                ui.tabButton(
                    ServiceView.FILTERS[tab]!![i],
                    filter == i,
                    false,
                    Runnable { selectFilter(index) },
                )
            filterButtons!!.addView(pill, LinearLayout.LayoutParams(-2, -1))
        }
    }

    private fun selectFilter(index: Int) {
        if (filter == index) return
        filter = index
        renderFilters()
        filterStrip!!.post(
            Runnable {
                val selected: View? = filterButtons!!.getChildAt(index)
                if (selected == null) return@Runnable
                val offset: Int = filterStrip!!.getScrollX()
                val left: Int = selected.getLeft() - dp(ServiceView.EDGE.toFloat())
                val right: Int = selected.getRight() + dp(32f) - filterStrip!!.getWidth()
                if (right > offset || left < offset) {
                    filterStrip!!.smoothScrollTo(if (right > offset) right else left, 0)
                }
            },
        )
        render()
    }

    private fun render() {
        content.removeAllViews()
        feed = null
        promoRegion = null
        musicHero = null
        personalHero = null
        recentMusicSection = null
        recentlyHeardRow = null
        artistButtons.clear()
        headerFade.bind(content)
        if (tab == ServiceView.MUSIC && filter == 0 && host.usesPersonalCatalog() && host.hasOwnerWave()) {
            personalHero = PersonalWaveHero(host, this, statusInset, session)
            content.addView(personalHero, FrameLayout.LayoutParams(-1, -1))
            personalHero!!.updatePlayback(currentTrack, playing)
            return
        }
        if (tab == ServiceView.MUSIC && filter == 0) {
            musicHero = MusicHero()
            content.addView(musicHero, FrameLayout.LayoutParams(-1, -1))
            return
        }
        if (filter != 0 && filter != 1) {
            val stub: TextView = headline(ServiceView.FILTERS[tab]!![filter], 32f, 0x66ffffff)
            stub.setGravity(Gravity.CENTER)
            content.addView(stub, FrameLayout.LayoutParams(-1, -1))
            return
        }
        feed = ScrollView(host)
        feed!!.setClipToPadding(false)
        feed!!.setVerticalScrollBarEnabled(false)
        feed!!.setOverScrollMode(View.OVER_SCROLL_NEVER)
        val column: LinearLayout = column()
        column.setPadding(
            0,
            if (filter != 0 && tab == ServiceView.MUSIC) statusInset else 0,
            0,
            host.chromeClearance() + dp(16f),
        )
        feed!!.addView(column, FrameLayout.LayoutParams(-1, -2))
        content.addView(feed, FrameLayout.LayoutParams(-1, -1))
        if (host.usesPersonalCatalog() && (tab != ServiceView.CINEMA || filter == 0)) {
            val rows: List<Shelf> =
                if (tab == ServiceView.BOOKS && filter == 1) host.audiobookRows() else host.discoveryRows(tab)
            if (tab == ServiceView.CINEMA) {
                personalCinema(column, rows)
            } else if (tab == ServiceView.BOOKS) {
                personalBooks(column, rows, filter == 1)
            } else {
                column.setPadding(
                    0,
                    statusInset + dp(ServiceView.NAV_HEIGHT.toFloat()),
                    0,
                    column.getPaddingBottom(),
                )
                CatalogShelves(host).personal(column, rows, tab)
            }
            return
        }
        when (tab) {
            ServiceView.CINEMA -> {
                if (filter == 1) {
                    SportsShowcase(host).addTo(column)
                } else {
                    cinema(column)
                }
            }

            ServiceView.BOOKS -> {
                books(column)
            }

            ServiceView.MUSIC -> {
                musicForYou(column)
            }

            else -> {}
        }
    }

    private fun personalCinema(
        column: LinearLayout,
        rows: List<Shelf>,
    ) {
        val promos: MutableList<Promo> = ArrayList<Promo>()
        val chosen: MutableSet<String?> = HashSet<String?>()
        for (dedicated: Boolean in booleanArrayOf(true, false)) {
            for (row: Shelf in rows) {
                if (promos.size >= 6) break
                if (if (dedicated) {
                        !PersonalPresentation.promo(row)
                    } else {
                        (
                            PersonalPresentation.hideCinema(row) ||
                                PersonalPresentation.announcement(row) || PersonalPresentation.channels(row)
                        )
                    }
                ) {
                    continue
                }
                for (item: Catalog.Item in row.items) {
                    if (!item.isCinema || (item.isOtt && !("ott-title" == item.type)) || !chosen.add(item.key())) continue
                    var art: CinemaPromoArtwork? = CinemaPromoArtwork.fromPersonal(item)
                    if (art == null) art = CinemaPromoArtwork.forFilm(host, item)
                    promos.add(Promo(item, art.scene, art.logo, art.lead, item.media, true))
                    if (promos.size >= 6) break
                }
            }
        }
        if (promos.isEmpty()) {
            column.setPadding(
                0,
                statusInset + dp(ServiceView.NAV_HEIGHT.toFloat()),
                0,
                column.getPaddingBottom(),
            )
        } else {
            cinemaHero(column, promos)
        }
        val visible: MutableList<Shelf> = ArrayList<Shelf>()
        for (shelf: Shelf in rows) if (!PersonalPresentation.hideCinema(shelf)) visible.add(shelf)
        CatalogShelves(host).personal(column, visible, ServiceView.CINEMA)
    }

    private fun personalBooks(
        column: LinearLayout,
        owner: List<Shelf>,
        narration: Boolean,
    ) {
        val editorial: MutableList<Shelf> = host.publicBookRows(narration, false)
        val rows: MutableList<Shelf> = ArrayList<Shelf>(owner)
        rows.addAll(editorial)
        if (rows.size < 8) {
            val headings: MutableSet<String?> = HashSet<String?>()
            for (row: Shelf in rows) headings.add(Catalog.normalize(row.title))
            for (row: Shelf in host.signedOutBookRows(narration)) {
                if (headings.add(Catalog.normalize(row.title))) {
                    rows.add(
                        row,
                    )
                }
            }
        }
        val lead: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        val used: MutableSet<String?> = HashSet<String?>()
        val type: String = if (narration) "audiobook" else "book"
        var chart: Shelf? = null
        for (row: Shelf in rows) {
            if (chart == null && PersonalPresentation.monthly(row)) chart = row
            for (book: Catalog.Item in row.items) {
                if (lead.size == 6) break
                if (type == book.type && (!IosAssets.artworkKey(book).isEmpty() || book.image.startsWith("https://")) &&
                    used.add(book.key())
                ) {
                    lead.add(book)
                }
            }
        }
        if (lead.isEmpty() && !rows.isEmpty()) {
            for (row: Shelf in rows) {
                for (book: Catalog.Item in row.items) {
                    if (lead.size < 6 && type == book.type &&
                        used.add(
                            book.key(),
                        )
                    ) {
                        lead.add(book)
                    }
                }
            }
        }
        val promos: MutableList<Promo> = ArrayList<Promo>()
        for (item: Catalog.Item in lead) {
            promos.add(
                Promo(
                    item,
                    IosAssets.artworkKey(item),
                    "",
                    BookDescriptions.shortSynopsis(item.description),
                    item.media,
                    false,
                ),
            )
        }
        if (!promos.isEmpty()) {
            bookHero(column, promos, narration)
        } else {
            column.setPadding(
                0,
                statusInset + dp(ServiceView.NAV_HEIGHT.toFloat()),
                0,
                column.getPaddingBottom(),
            )
        }
        if (chart != null) rows.remove(chart)
        rows.add(
            0,
            Shelf(
                if (narration) "Топ аудиокниг за месяц" else "Топ книг за месяц",
                "",
                "",
                true,
                if (chart == null) {
                    mutableListOf<Catalog.Item>()
                } else {
                    ServiceView.limit<Catalog.Item>(
                        chart.items,
                        10,
                    )
                },
            ),
        )
        CatalogShelves(host).personal(column, rows, ServiceView.BOOKS)
    }

    private fun cinema(column: LinearLayout) {
        val promos: MutableList<Promo> = ArrayList<Promo>()
        val discovery: List<Shelf> =
            if (host.isDemoMode) host.discoveryRows(ServiceView.CINEMA) else mutableListOf<Shelf>()
        val catalog: CinemaFeed = host.cinemaFeed()
        val featured: MutableList<Catalog.Item> = cinemaPromos(discovery, catalog)
        for (item: Catalog.Item in featured) {
            val art: CinemaPromoArtwork = CinemaPromoArtwork.forFilm(host, item)
            promos.add(Promo(item, art.scene, art.logo, art.lead, item.media, true))
        }

        if (!promos.isEmpty()) cinemaHero(column, promos)

        val watching: MutableList<Promo> = ArrayList<Promo>()
        val progress: SharedPreferences = host.sessionPreferences("media_positions")
        for (item: Catalog.Item in recents) {
            if (!ServiceView.isMovie(item) || progress.getInt(item.key(), 0) <= 0) continue
            val still: String = IosAssets.recentArtworkKey(item)
            val media: String =
                if (item.media.isEmpty() && !host.isDemoMode) "asset:///media/ios/movie-short.mp4" else item.media
            watching.add(Promo(item, still, "", "", media, true))
        }
        if (!watching.isEmpty()) {
            val entries: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            for (movie: Promo in watching) entries.add(movie.item)
            val row: LinearLayout = shelf(column, "Смотреть дальше", 8, entries)
            val width: Int = kotlin.math.max(124, 252 + layoutWidth - 402)
            val shelves: CatalogShelves = CatalogShelves(host)
            for (item: Promo in watching) {
                val card: View = shelves.resumeMovie(item.item, width.toFloat())
                press(card, .97f, Runnable { primaryAction.accept(item.playable()) })
                addShelfItem(row, card, dp(width.toFloat()), dp(width * 9f / 16 + 22))
            }
        }
        if (!discovery.isEmpty()) {
            for (section: Shelf in DiscoveryShelves.cinemaRows(discovery, featured)) {
                movieShelf(
                    column,
                    section.title,
                    section.items,
                    section.ranked,
                )
            }
            return
        }
        movieShelf(column, "Топ кино за месяц", catalog.top, true)
        for (section: Shelf in catalog.rows) movieShelf(column, section.title, section.items, false)
    }

    private fun cinemaHero(
        column: LinearLayout,
        promos: MutableList<Promo>,
    ) {
        // CinemaPromoLayout centers the cover with 21 pt insets: 8 pt gap and 13 pt of each neighbour.
        val cardWidth: Int = kotlin.math.max(1, layoutWidth - 42)
        val frameHeight: Float = cardWidth * 536f / 360f
        val height: Int = dp(frameHeight - 16)
        val coverHeight: Int = dp(frameHeight * 416f / 500f)
        val promo: FrameLayout = promoContainer(column, height + dp(ServiceView.CONTENT_TOP.toFloat()))
        val backdrop: PromoGlow = PromoGlow(promos, .35f)
        backdrop.setId(R.id.service_cinema_glow)
        promo.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
        val strip: ServiceSwipeStrip =
            object : ServiceSwipeStrip(
                host,
                promos.size,
                session.promos[ServiceView.CINEMA],
                1,
                dp(cardWidth.toFloat()),
                height,
                dp((cardWidth + ServiceView.GAP).toFloat()).toFloat(),
            ) {
                override fun makePage(
                    index: Int,
                    centered: Boolean,
                ): View {
                    val card: View = cinemaCard(promos.get(index), coverHeight)
                    if (centered) (card as FrameLayout).getChildAt(0).setId(R.id.service_movie_cover)
                    return card
                }

                override fun transform(
                    child: View?,
                    relative: Float,
                    step: Float,
                ) {
                    if (child == null) return
                    child.setTranslationX(relative * step)
                    val meta: View = (child as FrameLayout).getChildAt(1)
                    meta.setAlpha(kotlin.math.max(0f, 1 - kotlin.math.abs(relative)))
                }

                override fun onProgress(
                    index: Int,
                    offset: Float,
                ) {
                    backdrop.blend(index, offset)
                }

                override fun onPage(index: Int) {
                    session.promos[ServiceView.CINEMA] = index
                }
            }
        val slideParams: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, height, Gravity.BOTTOM)
        strip.setId(R.id.service_cinema_promo)
        promo.addView(strip, slideParams)
        strip.populate()
    }

    private fun cinemaPromos(
        discovery: List<Shelf>,
        catalog: CinemaFeed,
    ): MutableList<Catalog.Item> {
        val online: Boolean =
            host.getSystemService<ConnectivityManager?>(ConnectivityManager::class.java).getActiveNetwork() != null
        val chart: MutableSet<String?> = HashSet<String?>()
        if (!discovery.isEmpty()) for (item: Catalog.Item in discovery.get(0)!!.items) chart.add(item.id)
        val candidates: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (i: Int in 1..<discovery.size) {
            for (item: Catalog.Item in discovery.get(i)!!.items) {
                if (!chart.contains(item.id)) {
                    candidates.add(
                        item,
                    )
                }
            }
        }
        candidates.addAll(catalog.promos)
        candidates.addAll(catalog.offlinePromos)
        val seen: MutableSet<String?> = HashSet<String?>()
        val selected: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (item: Catalog.Item in candidates) {
            if (CinemaPromoArtwork.hasArtwork(host, item, online) && seen.add(item.id)) {
                selected.add(item)
                if (selected.size == 6) break
            }
        }
        return selected
    }

    private fun cinemaCard(
        promo: Promo,
        coverHeight: Int,
    ): FrameLayout {
        val slide: FrameLayout = FrameLayout(host)
        val image: FrameLayout = coverBox(promo.item, promo.art, 0f)
        clipTop(image, dp(24f).toFloat())
        slide.addView(image, FrameLayout.LayoutParams(-1, coverHeight, Gravity.TOP))
        image.addView(
            FadeView(
                intArrayOf(
                    0x00000000,
                    0x03000000,
                    0x0a000000,
                    0x16000000,
                    0x25000000,
                    0x37000000,
                    0x4b000000,
                    0x61000000,
                    0x78000000,
                    -0x71000000,
                    -0x5a000000,
                    -0x44000000,
                    -0x2f000000,
                    -0x1d000000,
                    -0xd000000,
                    -0x1000000,
                ),
                floatArrayOf(
                    0f,
                    .1459f,
                    .2658f,
                    .3632f,
                    .4414f,
                    .5037f,
                    .5536f,
                    .5944f,
                    .6296f,
                    .6624f,
                    .6963f,
                    .7346f,
                    .7808f,
                    .8382f,
                    .9101f,
                    1f,
                ),
            ),
            FrameLayout.LayoutParams(-1, -1),
        )
        slide.setContentDescription(promo.item.title)
        press(slide, .97f, Runnable { host.open(promo.item) })

        val meta: LinearLayout = column()
        meta.setGravity(Gravity.CENTER_HORIZONTAL)
        val metaParams: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        metaParams.setMargins(dp(24f), 0, dp(24f), dp(8f))
        slide.addView(meta, metaParams)
        val logo: FrameLayout = FrameLayout(host)
        val title: TextView = headline(promo.item.title, 28f, ServiceView.WHITE)
        title.setGravity(Gravity.CENTER)
        title.setMaxLines(2)
        title.setEllipsize(TextUtils.TruncateAt.END)
        logo.addView(title, FrameLayout.LayoutParams(-1, -1))
        if (promo.logo.startsWith("https://")) {
            val lettering: ImageView =
                object : ImageView(host) {
                    override fun setImageBitmap(bitmap: Bitmap?) {
                        super.setImageBitmap(bitmap)
                        if (bitmap != null) title.setVisibility(View.INVISIBLE)
                    }
                }
            lettering.setScaleType(ImageView.ScaleType.FIT_CENTER)
            logo.addView(lettering, FrameLayout.LayoutParams(-1, -1))
            lettering.post(Runnable { host.loadRemoteArtwork(promo.logo, lettering) })
        } else if (!promo.logo.isEmpty()) {
            val lettering: ImageView = ImageView(host)
            lettering.setScaleType(ImageView.ScaleType.FIT_CENTER)
            lettering.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
            lettering.setImageDrawable(IosAssets.image(host, promo.logo, dp(238f)))
            if (lettering.getDrawable() != null) {
                title.setVisibility(View.INVISIBLE)
                logo.addView(lettering, FrameLayout.LayoutParams(-1, -1))
            }
        }
        val logoParams: LinearLayout.LayoutParams = LinearLayout.LayoutParams(dp(238f), dp(61.2f))
        logoParams.bottomMargin = dp(14.8f)
        meta.addView(logo, logoParams)
        val description: TextView = text(promo.blurb, 15f, 20, ServiceView.SUBTLE, false)
        description.setVisibility(if (promo.blurb.isEmpty()) View.GONE else View.VISIBLE)
        description.setGravity(Gravity.CENTER)
        description.setMaxLines(3)
        description.setEllipsize(TextUtils.TruncateAt.END)
        meta.addView(description, LinearLayout.LayoutParams(-1, -2))

        val buttons: LinearLayout = LinearLayout(host)
        buttons.setGravity(Gravity.CENTER)
        buttons.setPadding(0, dp(12f), 0, dp(12f))
        meta.addView(buttons, LinearLayout.LayoutParams(-1, -2))
        val available: Boolean = host.isPlayable(promo.item)
        val watch: View =
            if (available) {
                action("Смотреть", "iconPlay", true, Runnable { primaryAction.accept(promo.playable()) })
            } else {
                action("Подробнее", "", true, Runnable { host.open(promo.item) })
            }
        buttons.addView(watch, LinearLayout.LayoutParams(-2, dp(48f)))
        val later: FrameLayout = FrameLayout(host)
        later.setBackground(ServiceView.round(dp(24f), 0x15ffffff, 0x30ffffff))
        val bookmark: ImageView =
            asset(
                if (promo.canSave && host.isSaved(promo.item)) "iconBookmarkFilled" else "iconBookmark",
                ImageView.ScaleType.FIT_CENTER,
            )
        later.addView(bookmark, FrameLayout.LayoutParams(dp(24f), dp(24f), Gravity.CENTER))
        later.setContentDescription("Буду смотреть")
        press(
            later,
            .95f,
            Runnable {
                if (!promo.canSave) return@Runnable
                host.toggleSaved(promo.item)
                IosAssets.apply(bookmark, if (host.isSaved(promo.item)) "iconBookmarkFilled" else "iconBookmark")
                later.setContentDescription(if (host.isSaved(promo.item)) "Убрать из «Позже»" else "Буду смотреть")
            },
        )
        val buttonParams: LinearLayout.LayoutParams = LinearLayout.LayoutParams(dp(48f), dp(48f))
        buttonParams.leftMargin = dp(8f)
        buttons.addView(later, buttonParams)
        return slide
    }

    private fun movieShelf(
        parent: LinearLayout,
        title: String?,
        cards: MutableList<Catalog.Item>,
        ranked: Boolean,
    ) {
        CatalogShelves(host).media(parent, title, cards, ServiceView.CINEMA, ranked)
    }

    private fun books(column: LinearLayout) {
        val narration: Boolean = filter == 1
        val discovery: List<Shelf> =
            if (host.isDemoMode) {
                (if (narration) host.audiobookRows() else host.discoveryRows(ServiceView.BOOKS))
            } else {
                mutableListOf<Shelf>()
            }
        val readings: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        val poems: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        if (narration && discovery.isEmpty()) {
            for (entry: Catalog.Item in items) {
                if (!("audiobook" == entry.type) || entry.media.isEmpty()) continue
                if (entry.relatedId.startsWith("open-book-")) {
                    poems.add(entry)
                } else if (entry.relatedId.startsWith("open-tolstoy-")) {
                    readings.add(entry)
                }
            }
        }
        val ranked: MutableList<Catalog.Item>?
        if (!discovery.isEmpty()) {
            val featured: MutableMap<String?, Catalog.Item?> =
                LinkedHashMap<String?, Catalog.Item?>()
            for (section: Shelf in discovery) {
                for (entry: Catalog.Item in section.items) {
                    featured.putIfAbsent(
                        Catalog.normalize(entry.title),
                        entry,
                    )
                }
                if (featured.size >= 6) break
            }
            ranked = ArrayList<Catalog.Item>(featured.values)
        } else if (narration) {
            ranked = ArrayList<Catalog.Item>()
            for (i: Int in 0..<kotlin.math.max(readings.size, poems.size)) {
                if (i < readings.size) ranked.add(readings.get(i))
                if (i < poems.size) ranked.add(poems.get(i))
            }
        } else {
            ranked = host.topBooks()
        }
        val books: MutableList<Promo> = ArrayList<Promo>()
        for (item: Catalog.Item in ranked) {
            books.add(Promo(item, IosAssets.artworkKey(item), "", item.description, "", !narration))
        }
        if (books.isEmpty()) return
        bookHero(column, ServiceView.limit<Promo>(books, 6), narration)

        if (!discovery.isEmpty()) {
            val shelves: CatalogShelves = CatalogShelves(host)
            for (section: Shelf in discovery) {
                shelves.media(
                    column,
                    section.title,
                    section.items,
                    ServiceView.BOOKS,
                    section.ranked,
                )
            }
            return
        }
        if (narration) {
            val shelves: CatalogShelves = CatalogShelves(host)
            shelves.media(column, "Рассказы Льва Толстого", readings, ServiceView.BOOKS, false)
            shelves.media(column, "Русская поэзия", poems, ServiceView.BOOKS, false)
            return
        }
        bookShelf(column, "Топ книг за месяц", books, true)
        for (row: Int in ServiceView.BOOK_ROWS.indices) {
            val rotated: MutableList<Promo> = ArrayList<Promo>()
            for (i: Int in books.indices) {
                if (i == 0 && row < books.size) continue
                rotated.add(books.get((row + i) % books.size))
            }
            if (!rotated.isEmpty()) bookShelf(column, ServiceView.BOOK_ROWS[row], rotated, false)
        }
    }

    private fun bookHero(
        column: LinearLayout,
        promos: MutableList<Promo>,
        narration: Boolean,
    ) {
        val promoIndex: Int = if (narration) 4 else ServiceView.BOOKS
        val availableHeight: Float = getResources().getConfiguration().screenHeightDp.toFloat()
        val heightLimit: Float = kotlin.math.max(100f, (availableHeight - 244) * 222 / 334f)
        val slot: Float =
            kotlin.math.max(1f, kotlin.math.min(kotlin.math.min(layoutWidth - 180, 300).toFloat(), heightLimit))
        val scale: Float = slot / 222f
        val carouselHeight: Int = dp(334 * scale)
        val coverHeight: Int = dp((if (narration) 246 else 290) * scale)
        // The Swift mock catalog supplies a nil aspect even for local covers.
        // Keep the fixed 2:3 slot while the source artwork fills it.
        val coverWidth: Int =
            if (narration) {
                coverHeight
            } else {
                dp(
                    java.lang.Math
                        .round(290 * scale * 2f / 3f)
                        .toFloat(),
                )
            }
        val height: Int = carouselHeight + dp((60 + 20 + 48 + 24).toFloat())
        val promo: FrameLayout = promoContainer(column, height + dp(ServiceView.CONTENT_TOP.toFloat()))
        val backdrop: PromoGlow = PromoGlow(promos, .6f)
        backdrop.setId(R.id.service_book_glow)
        promo.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
        val stack: LinearLayout = column()
        stack.setGravity(Gravity.CENTER_HORIZONTAL)
        promo.addView(stack, FrameLayout.LayoutParams(-1, height, Gravity.BOTTOM))

        val description: TextView = text("", 15f, 20, ServiceView.SUBTLE, false)
        description.setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        description.setMaxLines(3)
        description.setEllipsize(TextUtils.TruncateAt.END)
        val primary: FrameLayout = FrameLayout(host)
        val strip: ServiceSwipeStrip =
            object : ServiceSwipeStrip(
                host,
                promos.size,
                session.promos[promoIndex],
                1,
                dp(slot),
                carouselHeight,
                dp(
                    IosContentLayout.bookPromoStep(
                        layoutWidth.toFloat(),
                        coverWidth / getResources().getDisplayMetrics().density,
                        290 * scale,
                    ),
                ).toFloat(),
            ) {
                override fun makePage(
                    index: Int,
                    centered: Boolean,
                ): View {
                    val item: Promo = promos.get(index)
                    val slotView: FrameLayout = FrameLayout(host)
                    slotView.setClipChildren(false)
                    val cover: View =
                        if (narration) IosShelfUi(host).image(item.item, 12f) else bookCover(item.item, item.art)
                    if (centered) cover.setId(R.id.service_book_cover)
                    val coverParams: FrameLayout.LayoutParams =
                        FrameLayout.LayoutParams(
                            coverWidth,
                            coverHeight,
                            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                        )
                    coverParams.topMargin = dp(20 * scale)
                    slotView.addView(cover, coverParams)
                    cover.setContentDescription(item.item.title)
                    cover.setElevation(dp(8f).toFloat())
                    press(cover, .97f, Runnable { host.open(item.item) })
                    return slotView
                }

                override fun transform(
                    child: View?,
                    relative: Float,
                    step: Float,
                ) {
                    if (child == null) return
                    val phase: Float = kotlin.math.max(-1f, kotlin.math.min(1f, relative))
                    val shrink: Float = 1 - .14f * kotlin.math.abs(phase)
                    child.setTranslationX(relative * step)
                    child.setTranslationY(dp(16 * scale) * kotlin.math.abs(phase))
                    child.setScaleX(shrink)
                    child.setScaleY(shrink)
                    child.setRotation(3 * phase)
                }

                override fun onProgress(
                    page: Int,
                    offset: Float,
                ) {
                    backdrop.blend(page, offset)
                }

                override fun onPage(index: Int) {
                    session.promos[promoIndex] = index
                    bindBookPromo(description, primary, promos.get(index), narration)
                }
            }
        strip.setId(R.id.service_books_promo)
        stack.addView(strip, LinearLayout.LayoutParams(-1, carouselHeight))
        val descParams: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, dp(60f))
        descParams.rightMargin = dp(32 * scale)
        descParams.leftMargin = descParams.rightMargin
        descParams.bottomMargin = dp(20f)
        stack.addView(description, descParams)
        stack.addView(primary, LinearLayout.LayoutParams(-2, dp(48f)))
        strip.populate()
        bindBookPromo(
            description,
            primary,
            promos.get(java.lang.Math.floorMod(session.promos[promoIndex], promos.size)),
            narration,
        )
    }

    private fun bindBookPromo(
        description: TextView,
        actions: FrameLayout,
        current: Promo,
        narration: Boolean,
    ) {
        val available: Boolean =
            !host.usesPersonalCatalog() || !current.item.media.isEmpty() || (!narration && !current.item.text.isEmpty())
        val label: String =
            if (available) {
                if (narration) {
                    "Слушать"
                } else {
                    "Читать книгу"
                }
            } else {
                "Подробнее"
            }
        actions.removeAllViews()
        actions.addView(
            action(
                label,
                "",
                true,
                Runnable {
                    if (available) {
                        primaryAction.accept(current.item)
                    } else {
                        host.open(current.item)
                    }
                },
            ),
            FrameLayout.LayoutParams(-2, -1),
        )
        if (host.usesPersonalCatalog()) {
            var caption: String =
                if (current.blurb.isEmpty()) current.item.title else BookDescriptions.shortSynopsis(current.blurb)
            if (current.blurb.isEmpty() && !current.item.subtitle.isEmpty()) caption += " · " + current.item.subtitle
            description.setText(Catalog.bindShortWords(caption))
            return
        }
        var book: Catalog.Item = current.item
        if ("audiobook" == book.type) {
            for (print: Catalog.Item in items) {
                if ("book" == print.type && print.id == book.relatedId) {
                    book = print
                    break
                }
            }
        }
        var note: String = BookDescriptions.synopsis(book, "")
        if (note.isEmpty() && !("audiobook" == current.item.type)) note = current.blurb
        description.setText(Catalog.bindShortWords(note))
    }

    /** Keep the settled poster under its two neighbours. Opacity follows the finger and the settle animation.  */
    private inner class PromoGlow(
        @JvmField val promos: MutableList<Promo>,
        @JvmField val intensity: Float,
    ) : FrameLayout(host) {
        val layers: SparseArray<View?> = SparseArray<View?>()
        var selected: Int = -1

        init {
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        }

        fun blend(
            index: Int,
            offset: Float,
        ) {
            if (selected != index) {
                val count: Int = promos.size
                val left: Int = java.lang.Math.floorMod(index - 1, count)
                val right: Int = (index + 1) % count
                for (i: Int in layers.size() - 1 downTo 0) {
                    val key: Int = layers.keyAt(i)
                    if (key != index && key != left && key != right) {
                        removeView(layers.valueAt(i))
                        layers.removeAt(i)
                    }
                }
                // Make every layer opaque before compositing so the crossfade has no dark midpoint.
                for (page: Int in intArrayOf(index, left, right)) {
                    var layer: View? = layers.get(page)
                    if (layer == null) {
                        layer = backdropLayer(promos.get(page), intensity)
                        layer.setBackgroundColor(android.graphics.Color.BLACK)
                        layers.put(page, layer)
                        addView(layer, FrameLayout.LayoutParams(-1, -1))
                    }
                    if (page != index) bringChildToFront(layer)
                }
                selected = index
            }
            val next: Int = java.lang.Math.floorMod(index + (if (offset < 0) 1 else -1), promos.size)
            for (i: Int in 0..<layers.size()) {
                val page: Int = layers.keyAt(i)
                layers.valueAt(i)!!.setAlpha(
                    if (page == index) {
                        1f
                    } else if (page == next) {
                        kotlin.math.min(
                            1f,
                            kotlin.math.abs(offset),
                        )
                    } else {
                        0f
                    },
                )
            }
        }
    }

    private fun bookShelf(
        parent: LinearLayout,
        title: String?,
        books: MutableList<Promo>,
        ranked: Boolean,
    ) {
        val entries: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (book: Promo in books) entries.add(book.item)
        CatalogShelves(host).media(parent, title, entries, ServiceView.BOOKS, ranked)
    }

    private fun musicForYou(column: LinearLayout) {
        spacer(column, 50f)
        val history: MutableList<Catalog.Item> = musicHistory()
        recentMusicSection = column()
        column.addView(recentMusicSection, LinearLayout.LayoutParams(-1, -2))
        recentlyHeardRow =
            shelf(
                recentMusicSection!!,
                "Слушали недавно",
                24,
                mutableListOf<Catalog.Item>(),
            )
        setListeningVisibility(history)
        fillListeningHistory(history)
        if (host.isDemoMode) {
            val discovery: Shelf = host.discoveryShelf(ServiceView.MUSIC)
            musicDiscoveryRow(column, discovery.title, discovery.items)
        }

        musicRelated(column, 0)
        val tracks: MutableList<Catalog.Item> =
            ServiceView.itemsOf(history, "track")
        if (!host.isDemoMode) {
            for (track: Catalog.Item in ServiceView.itemsOf(items, "track")) {
                if (tracks.size >= 3) break
                if (tracks
                        .stream()
                        .noneMatch { existing: Catalog.Item? -> existing!!.key() == track.key() }
                ) {
                    tracks.add(track)
                }
            }
        }
        if (!tracks.isEmpty() && !host.isDemoMode) {
            val repeated: LinearLayout =
                shelf(
                    column,
                    "На повторе в этом месяце",
                    16,
                    mutableListOf<Catalog.Item>(),
                )
            val counts: IntArray = intArrayOf(184, 93, 701)
            var index: Int = 0
            for (item: Catalog.Item in ServiceView.limit<Catalog.Item>(
                tracks,
                counts.size,
            )) {
                val count: Int = counts[index++]
                addMusicTile(
                    repeated,
                    item,
                    ServiceView.recordCover(item),
                    count,
                    if (count == 701) "раз" else "раза",
                    false,
                    Runnable { primaryAction.accept(item) },
                )
            }
        }
        stationShelf(
            column,
            if (host.isDemoMode) "Жанры для знакомства" else "Жанры на ваш вкус",
            arrayOf<String>("Трип-хоп", "Focus", "Инди", "Lo-fi", "Джаз"),
            arrayOf<String>(
                "mockStationTripHop",
                "mockStationFocus",
                "vibeAgentElectronicsBlue",
                "vibeStationPopIndigo",
                "vibeAgentElectronicsPink",
            ),
            !host.isDemoMode || playing,
        )
        val artists: MutableList<Catalog.Item> =
            ServiceView.itemsOf(history, "artist")
        for (artist: Catalog.Item in recommendationArtists()) {
            if (artists.size >= 3) break
            if (artists
                    .stream()
                    .noneMatch { existing: Catalog.Item? -> artist.key() == existing!!.key() }
            ) {
                artists.add(artist)
            }
        }
        if (!artists.isEmpty() && !host.isDemoMode) {
            val heroes: LinearLayout =
                shelf(
                    column,
                    "Герои вашего месяца",
                    16,
                    mutableListOf<Catalog.Item>(),
                )
            val minutes: IntArray = intArrayOf(17, 6, 17)
            var index: Int = 0
            for (item: Catalog.Item in ServiceView.limit<Catalog.Item>(
                artists,
                minutes.size,
            )) {
                addMusicTile(heroes, item, "", minutes[index++], "минут", true, Runnable { host.open(item) })
            }
        }

        var releases: MutableList<Catalog.Item> =
            ServiceView.itemsOf(online, "album")
        val catalogAlbums: Boolean = releases.isEmpty()
        if (catalogAlbums) releases = ServiceView.itemsOf(items, "album")
        if (!releases.isEmpty()) {
            val shelfAlbums: MutableList<Catalog.Item> =
                ServiceView.limit<Catalog.Item>(releases, 8)
            val row: LinearLayout = shelf(column, if (catalogAlbums) "Альбомы" else "Новые релизы", 24, shelfAlbums)
            val large: Float = IosContentLayout.albumShelfWidth(layoutWidth.toFloat())
            row.setTag("music-release-row")
            for (item: Catalog.Item in shelfAlbums) {
                val card: View =
                    musicCard(
                        item,
                        "",
                        item.title,
                        item.subtitle,
                        large,
                        false,
                        MusicCardView.Size.LARGE,
                    )
                press(card, .97f, Runnable { host.open(item) })
                addShelfItem(row, card, dp(large), -2)
            }
        }

        musicRelated(column, 1)
        stationShelf(
            column,
            if (host.isDemoMode) "Волны исполнителей" else "Моя волна: любимые",
            arrayOf<String>("Bosnian Rainbows", "Ride", "Portishead", "Антоха МС", "Монеточка"),
            arrayOf<String>(
                "mockStationBosnianRainbows",
                "mockStationRide",
                "mockStationPortishead",
                "artistWave8287582",
                "artistWave11052788",
            ),
        )
        musicRelated(column, 2)
        stationShelf(
            column,
            "Совпадает с моментом",
            arrayOf<String>("Спокойное", "Сентиментальное", "Грустное", "Мечтательное", "Бодрое"),
            arrayOf<String>(
                "mockStationCalm",
                "mockStationSentimental",
                "mockStationSad",
                "vibeStationSentimentalAquamarine",
                "vibeStationEstradaTangerine",
            ),
        )
        musicRelated(column, 3)
        stationShelf(
            column,
            "Моя волна под любое дело",
            arrayOf<String>("Бег", "В дороге", "Тренируюсь", "На прогулке", "За работой"),
            arrayOf<String>(
                "mockStationRun",
                "mockStationRoad",
                "vibeStationAltrockSapphire",
                "vibeStationEstradaClover",
                "mockStationFocus",
            ),
        )

        val legal: TextView =
            text(
                (
                    "© 2026 Яндекс Музыка • Проект компании Яндекс\n\n" +
                        "В Яндекс Музыке может встречаться контент, не предназначенный для несовершеннолетних. " +
                        "Эти материалы отмечены значком (!). Их показ можно ограничить в Настройках\n\n" +
                        "Незаконное потребление наркотических средств, психотропных веществ, их аналогов причиняет вред " +
                        "здоровью, их незаконный оборот запрещён и влечёт установленную законодательством ответственность"
                ),
                13f,
                16,
                -0x66000001,
                false,
            )
        legal.setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
        legal.setBackground(ServiceView.round(dp(16f), 0x14ffffff, 0))
        val legalParams: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
        legalParams.setMargins(dp(16f), 0, dp(16f), 0)
        column.addView(legal, legalParams)
    }

    private fun musicDiscoveryRow(
        column: LinearLayout,
        title: String?,
        entries: MutableList<Catalog.Item>,
    ) {
        if (entries.isEmpty()) return
        val row: LinearLayout =
            shelf(column, title, 16, mutableListOf<Catalog.Item>())
        val width: Float = IosContentLayout.mediumMusicCard(layoutWidth.toFloat())
        for (item: Catalog.Item in entries) {
            val card: View =
                musicCard(
                    item,
                    ServiceView.recordCover(item),
                    item.title,
                    item.subtitle,
                    width,
                    "artist" == item.type,
                    MusicCardView.Size.MEDIUM,
                )
            press(
                card,
                .97f,
                Runnable {
                    if (item.type == "track") {
                        primaryAction.accept(item)
                    } else {
                        host.open(item)
                    }
                },
            )
            addShelfItem(row, card, dp(width), -2)
        }
    }

    fun refreshListeningHistory() {
        if (tab != ServiceView.MUSIC || filter != 1) return
        if (recentlyHeardRow == null) return
        val history: MutableList<Catalog.Item> = musicHistory()
        setListeningVisibility(history)
        fillListeningHistory(history)
    }

    private fun setListeningVisibility(history: MutableList<Catalog.Item>) {
        val show: Boolean = !host.isDemoMode || !history.isEmpty()
        val section: LinearLayout? = recentMusicSection
        if (section!!.getVisibility() == View.GONE && show && feed!!.getScrollY() > 0) {
            val scroller: ScrollView? = feed
            section.post(Runnable { scroller!!.scrollBy(0, section.getHeight()) })
        }
        section.setVisibility(if (show) View.VISIBLE else View.GONE)
    }

    private fun fillListeningHistory(history: MutableList<Catalog.Item>) {
        val row: LinearLayout? = recentlyHeardRow
        row!!.removeAllViews()
        val width: Float = IosContentLayout.shelfCard(layoutWidth.toFloat(), 3, 8, 154f)
        val liked: View = musicCard(null, "musicLikedCover", "Мне нравится", "", width, false)
        press(liked, .97f, Runnable { host.openCollectionRoute("track", false) })
        addShelfItem(row, liked, dp(width), -2)
        val shown: MutableSet<String?> = HashSet<String?>()
        for (item: Catalog.Item in history) {
            val album: Catalog.Item? = listeningAlbum(item)
            val destination: Catalog.Item = if (album == null) item else album
            if (!shown.add(destination.key())) continue
            val tile: View =
                musicCard(
                    destination,
                    ServiceView.recordCover(destination),
                    destination.title,
                    destination.subtitle,
                    width,
                    destination.type == "artist",
                )
            press(
                tile,
                .97f,
                Runnable {
                    if (destination.type == "track") {
                        primaryAction.accept(destination)
                    } else {
                        host.open(destination)
                    }
                },
            )
            addShelfItem(row, tile, dp(width), -2)
        }
    }

    private fun musicHistory(): MutableList<Catalog.Item> {
        val history: MutableList<Catalog.Item> = host.listeningHistory()
        history.removeIf { item: Catalog.Item? -> item!!.id.startsWith("demo-") }
        if (!referenceMusic) return history
        val fixture: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        fixture.add(requireEntry("track-672271572", "track", "Eli", "Bosnian Rainbows", ""))
        fixture.add(
            Catalog.Item(
                "reference-stripped",
                "track",
                "Stripped",
                "Depeche Mode",
                "",
                "",
                "",
                "https://www.deezer.com/album/6709163",
            ),
        )
        for (item: Catalog.Item in history) {
            if (!(item.id == "track-672271572")) fixture.add(item)
        }
        return fixture
    }

    private fun listeningAlbum(item: Catalog.Item): Catalog.Item? {
        if (!("track" == item.type)) return null
        if ("reference-stripped" == item.id || "6709163" == item.relatedId ||
            item.image.contains("e73716d037ee24f1331a8c0332526590")
        ) {
            return recordAlbum("6709163", "The Singles 86-98", "Depeche Mode", item.image)
        }
        if ("95104172" == item.relatedId) {
            return recordAlbum("95104172", "Bosnian Rainbows", "Bosnian Rainbows", item.image)
        }
        for (card: Catalog.Item in items) {
            if ("album" == card.type && card.id == "dz-" + item.relatedId) return card
        }
        return null
    }

    private fun recordAlbum(
        id: String?,
        title: String?,
        artist: String?,
        cover: String?,
    ): Catalog.Item =
        Catalog.Item(
            "dz-" + id,
            "album",
            title,
            artist,
            "",
            cover,
            "",
            "https://www.deezer.com/album/" + id,
        )

    private fun musicCard(
        item: Catalog.Item?,
        art: String,
        title: String,
        subtitle: String?,
        width: Float,
        circle: Boolean,
        size: MusicCardView.Size = MusicCardView.Size.SMALL,
    ): View {
        val radius: Float =
            if (circle) width / 2 else (if (size == MusicCardView.Size.LARGE) 18 else 12).toFloat()
        val artist: Catalog.Item? =
            if (item != null && size == MusicCardView.Size.LARGE) {
                HomeMusicCaption.artistFor(
                    item,
                    items,
                )
            } else {
                null
            }
        val avatar: View? =
            if (artist == null) null else coverBox(artist, ServiceView.recordCover(artist), 20f)
        return MusicCardView(host, coverBox(item, art, radius), title, subtitle.orEmpty(), circle, size, avatar)
    }

    private fun musicRelated(
        parent: LinearLayout,
        seed: Int,
    ) {
        val artists: MutableList<Catalog.Item> = recommendationArtists()
        val reference: Boolean =
            seed == 0 && (referenceMusic || ServiceView.itemsOf(online, "artist").isEmpty())
        if (!reference && artists.size <= seed) return
        val focus: Catalog.Item = if (reference) IosReferenceData.aquarium() else artists.get(seed)
        val neighbors: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (i: Int in artists.indices) {
            val candidate: Catalog.Item = artists.get((seed + i + 1) % artists.size)
            if (!(candidate.key() == focus.key())) neighbors.add(candidate)
        }
        val albums: MutableList<Catalog.Item> = recordsBy(focus, neighbors, "album")
        val tracks: MutableList<Catalog.Item> = recordsBy(focus, neighbors, "track")
        artistRecommendation(parent, focus, Catalog.mixMusicians(neighbors, albums, tracks))
    }

    private fun recordsBy(
        focus: Catalog.Item,
        related: MutableList<Catalog.Item>,
        type: String,
    ): MutableList<Catalog.Item> {
        val matches: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        val other: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        val names: MutableSet<String?> = HashSet<String?>()
        names.add(focus.title.lowercase())
        for (artist: Catalog.Item in related) names.add(artist.title.lowercase())
        val keys: MutableSet<String?> = HashSet<String?>()
        for (source: MutableList<Catalog.Item> in java.util.Arrays.asList<MutableList<Catalog.Item>?>(
            online,
            items,
        )) {
            for (item: Catalog.Item in source) {
                if (!(type == item.type) || !keys.add(item.key())) continue
                if ("track" == type && !host.isPlayable(item)) continue
                if (names.contains(item.subtitle.lowercase())) {
                    matches.add(item)
                } else {
                    other.add(item)
                }
            }
        }
        if (matches.isEmpty()) matches.addAll(other)
        return matches
    }

    private fun recommendationArtists(): MutableList<Catalog.Item> {
        val artists: MutableList<Catalog.Item> =
            ServiceView.itemsOf(online, "artist")
        val seen: MutableSet<String?> = HashSet<String?>()
        for (artist: Catalog.Item in artists) seen.add(artist.key())
        for (artist: Catalog.Item in ServiceView.itemsOf(items, "artist")) {
            if (seen.add(artist.key())) artists.add(artist)
        }
        return artists
    }

    private fun artistRecommendation(
        parent: LinearLayout,
        focus: Catalog.Item,
        related: MutableList<Catalog.Item>,
    ) {
        val width: Float = kotlin.math.max(1f, layoutWidth - 32f)
        val scale: Float = width / 343f
        val height: Int = dp(426 * scale)
        val photoHeight: Int = dp(300 * scale)
        val hero: FrameLayout = FrameLayout(host)
        hero.setBackgroundColor(-0xd7dcce)
        ServiceView.rounded(hero, dp(24f).toFloat())
        val backdrop: FrameLayout = FrameLayout(host)
        hero.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
        val photo: FrameLayout = coverBox(focus, "", 0f)
        photo.setTag("recommendation-portrait")
        backdrop.addView(photo, FrameLayout.LayoutParams(-1, photoHeight))
        val tone: View = View(host)
        val toneBox: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -1)
        toneBox.topMargin = java.lang.Math.round(height * .26f)
        // Finish at the portrait edge; the rest of the card uses the identical solid color.
        photo.addView(tone, toneBox)
        bindArtworkTone(photo, tone, backdrop)
        val column: LinearLayout = column()
        column.setClipChildren(false)
        column.setClipToPadding(false)
        val floatAtBottom: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        floatAtBottom.bottomMargin = dp(16f)
        hero.addView(column, floatAtBottom)
        val header: FrameLayout = FrameLayout(host)
        header.setClipChildren(false)
        header.setClipToPadding(false)
        val headerParams: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, dp(90f))
        // Reserve the full 80 dp shader (centre shifted up by 5) without moving the 48 dp button.
        headerParams.bottomMargin = -dp(3f)
        column.addView(header, headerParams)

        val play: FrameLayout = FrameLayout(host)
        val playGlyph: ImageView = asset("iconPlay", ImageView.ScaleType.FIT_CENTER)
        play.addView(playGlyph, FrameLayout.LayoutParams(dp(24f), dp(24f), Gravity.CENTER))
        press(play, .95f, Runnable { host.playArtistMix(focus) })
        val wasPlaying: BooleanArray = booleanArrayOf(true)
        val buttonState: Runnable =
            Runnable {
                val active: Boolean = host.isStationPlaying(focus)
                if (wasPlaying[0] != active || play.getContentDescription() == null) {
                    IosAssets.apply(playGlyph, if (active) "iconPause" else "iconPlay")
                    play.setContentDescription(if (active) "Приостановить подборку " + focus.title else "Слушать похожее на " + focus.title)
                    wasPlaying[0] = active
                }
            }
        artistButtons.add(buttonState)
        buttonState.run()
        val playBox: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(dp(48f), dp(48f), Gravity.LEFT or Gravity.CENTER_VERTICAL)
        playBox.leftMargin = dp(16f)
        header.addView(play, playBox)

        val shimmerBox: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(dp(80f), dp(80f), Gravity.LEFT or Gravity.CENTER_VERTICAL)
        val shimmer: MusicMicroShader = MusicMicroShader(host)
        shimmer.setTranslationY(-dp(5f).toFloat())
        header.addView(shimmer, 0, shimmerBox)

        // Prescribe Swift's two baselines at 32-2 dp; each ink box extends below its line.
        for (line: Int in 0..1) {
            val heading: MusicHeadline =
                MusicHeadline(
                    host,
                    if (line == 0) "Похоже на" else focus.title,
                    32f,
                    if (line == 0) -0x66000001 else ServiceView.WHITE,
                )
            val lineBox: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -2)
            lineBox.leftMargin = dp(72f)
            lineBox.rightMargin = dp(16f)
            lineBox.topMargin = dp((11 + 30 * line).toFloat())
            header.addView(heading, lineBox)
        }

        val rowViewport: HorizontalScrollView = horizontal()
        val row: LinearLayout = LinearLayout(host)
        row.setPadding(dp(16f), 0, dp(16f), 0)
        rowViewport.addView(row, FrameLayout.LayoutParams(-2, -1))
        val tileWidth: Float = IosContentLayout.shelfCard(width, 3, 8, 150f)
        column.addView(rowViewport, LinearLayout.LayoutParams(-1, dp(tileWidth + 38)))
        fillRelatedArtists(row, related, tileWidth)
        ServiceView.loadRelatedWhenVisible(
            row,
            Runnable {
                host.loadRelatedMusicians(
                    focus,
                    java.util.function.Consumer { live: MutableList<Catalog.Item>? ->
                        if (row.isAttachedToWindow() && rowViewport.getScrollX() == 0) {
                            val candidates: MutableList<Catalog.Item> =
                                ArrayList<Catalog.Item>(live)
                            candidates.addAll(related)
                            fillRelatedArtists(
                                row,
                                Catalog.mixMusicians(
                                    ServiceView.itemsOf(candidates, "artist"),
                                    ServiceView.itemsOf(candidates, "album"),
                                    ServiceView.itemsOf(candidates, "track"),
                                ),
                                tileWidth,
                            )
                        }
                    },
                )
            },
        )
        press(hero, .97f, Runnable { host.open(focus) })
        val region: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, height)
        region.setMargins(dp(16f), dp(16f), dp(16f), dp(16f))
        parent.addView(hero, region)
    }

    private fun fillRelatedArtists(
        row: LinearLayout,
        related: MutableList<Catalog.Item>,
        tileWidth: Float,
    ) {
        row.removeAllViews()
        val tracks: MutableList<Catalog.Item> =
            ServiceView.itemsOf(related, "track")
        for (item: Catalog.Item in related) {
            val tile: View =
                musicCard(
                    item,
                    ServiceView.recordCover(item),
                    item.title,
                    item.subtitle,
                    tileWidth,
                    "artist" == item.type,
                )
            tile.setTag(item)
            tile.setContentDescription(item.title)
            press(
                tile,
                .97f,
                Runnable {
                    if ("track" == item.type) {
                        host.playSearchResult(item, tracks)
                    } else {
                        host.open(item)
                    }
                },
            )
            addShelfItem(row, tile, dp(tileWidth), -1)
        }
    }

    private fun stationShelf(
        parent: LinearLayout,
        title: String?,
        names: Array<out String?>,
        assets: Array<out String?>,
        includePlayer: Boolean = false,
    ) {
        val stations: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (i: Int in names.indices) stations.add(WaveStation.named(names[i]!!, assets[i]))
        val row: LinearLayout = shelf(parent, title, 24, stations)
        if (includePlayer) {
            val width: Float = IosContentLayout.shelfCard(layoutWidth.toFloat(), 2, 8, 224f)
            val showActive: Boolean =
                currentTrack != null && "track" == currentTrack!!.type && !WaveTracks.contains(currentTrack)
            val tile: FrameLayout =
                coverBox(
                    if (showActive) currentTrack else null,
                    if (showActive) ServiceView.recordCover(currentTrack!!) else "mockStationNowPlaying",
                    12f,
                )
            val shade: View = View(host)
            tile.addView(shade, FrameLayout.LayoutParams(-1, -1))
            bindArtworkTone(tile, shade, null)
            val caption: LinearLayout = column()
            caption.addView(text("Играет сейчас", 15f, 20, -0x66000001, false))
            val credit: LinearLayout = LinearLayout(host)
            credit.setGravity(Gravity.CENTER_VERTICAL)
            val artist: String = if (showActive) currentTrack!!.subtitle else "Sonic Youth"
            val artistItem: Catalog.Item? = if (showActive) findTitle(artist, "artist") else null
            credit.addView(
                coverBox(
                    if (artistItem == null) currentTrack else artistItem,
                    if (showActive) "" else "mockStationNowPlayingAvatar",
                    12f,
                ),
                LinearLayout.LayoutParams(dp(24f), dp(24f)),
            )
            val name: TextView = text(artist, 15f, 20, ServiceView.WHITE, false)
            name.setSingleLine(true)
            name.setEllipsize(TextUtils.TruncateAt.END)
            val nameBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
            nameBox.leftMargin = dp(4f)
            credit.addView(name, nameBox)
            caption.addView(credit)
            val bottom: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
            bottom.setMargins(dp(12f), 0, dp(12f), dp(12f))
            tile.addView(caption, bottom)
            press(
                tile,
                .97f,
                if (showActive) Runnable { host.openChromePlayer() } else Runnable { this.playWave() },
            )
            addShelfItem(row, tile, dp(width), dp(width))
        }
        for (i: Int in names.indices) {
            val station: Catalog.Item = stations.get(i)
            addMusicTile(row, station, assets[i]!!, 0, "", false, Runnable { host.playStation(station) })
        }
    }

    private fun addMusicTile(
        row: LinearLayout,
        item: Catalog.Item,
        coverKey: String,
        counter: Int,
        unit: String?,
        artist: Boolean,
        action: Runnable,
    ) {
        val width: Float = IosContentLayout.shelfCard(layoutWidth.toFloat(), 2, 8, 224f)
        val tile: FrameLayout = coverBox(item, coverKey, 12f)
        val shade: View = View(host)
        val shadeBox: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -1)
        shadeBox.topMargin = dp(width * .27f)
        tile.addView(shade, shadeBox)
        bindArtworkTone(tile, shade, null)
        val caption: LinearLayout = column()
        val captionParams: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        captionParams.setMargins(dp(12f), 0, dp(12f), dp(8f))
        if (counter > 0) {
            caption.addView(
                MusicHeadline(host, counter.toString(), 32f, ServiceView.WHITE),
                LinearLayout.LayoutParams(-1, -2),
            )
            val unitLabel: TextView = text(unit, 15f, 20, -0x66000001, false)
            val unitParams: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, dp(20f))
            unitParams.topMargin = -dp(6f)
            caption.addView(unitLabel, unitParams)
            tile.addView(caption, captionParams)
            val card: LinearLayout = column()
            card.addView(tile, LinearLayout.LayoutParams(-1, dp(width)))
            val title: TextView = text(item.title, 15f, 20, ServiceView.WHITE, false)
            title.setMaxLines(if (artist) 2 else 1)
            title.setEllipsize(TextUtils.TruncateAt.END)
            val titleParams: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
            titleParams.topMargin = dp(6f)
            card.addView(title, titleParams)
            press(card, .97f, action)
            addShelfItem(row, card, dp(width), dp(width + 6 + (if (artist) 40 else 20)))
            return
        }
        caption.addView(text("Моя волна", 15f, 20, -0x66000001, false))
        val title: TextView = headline(item.title, 24f, ServiceView.WHITE)
        title.setMaxLines(2)
        title.setEllipsize(TextUtils.TruncateAt.END)
        caption.addView(title)
        tile.addView(caption, captionParams)
        press(tile, .97f, action)
        addShelfItem(row, tile, dp(width), dp(width))
    }

    private fun bindArtworkTone(
        source: FrameLayout,
        fade: View,
        backing: View?,
    ) {
        ArtworkColor.bind(
            (source.getChildAt(0) as ImageView?)!!,
            -0xc7cdba,
            IntConsumer { color: Int -> ServiceView.setArtworkTone(fade, backing, color) },
        )
    }

    private fun playWave() {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        host.playStation(WaveStation.WHEEL[session.stationIndex].item)
    }

    private inner class MusicHero : FrameLayout(host) {
        private val shader: TextureView
        private val title: TextView
        private val button: FrameLayout
        private val glyph: ImageView
        private val drum: StationDrum
        private var shownPlaying: Boolean? = null
        private val prepareStation =
            Runnable { host.warmStation(WaveStation.WHEEL[session.stationIndex].item) }

        init {
            setClipChildren(false)
            setClipToPadding(false)
            shader = ShaderLoop(host)
            shader.setId(R.id.service_wave_shader)
            shader.setAlpha(.9f)
            addView(shader, FrameLayout.LayoutParams(dp(500f), dp(500f)))

            title = headline("Моя волна", 48f, ServiceView.WHITE)
            title.setGravity(Gravity.CENTER)
            title.setSingleLine()
            addView(title, FrameLayout.LayoutParams(-1, dp(52f)))

            button = FrameLayout(host)
            button.setId(R.id.service_my_vibe_play)
            button.setBackground(ServiceView.round(dp(48f), ServiceView.WHITE, 0))
            glyph =
                object : ImageView(host) {
                    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

                    override fun onSizeChanged(
                        w: Int,
                        h: Int,
                        oldW: Int,
                        oldH: Int,
                    ) {
                        super.onSizeChanged(w, h, oldW, oldH)
                        if (w <= 0 || h <= 0) return
                        paint.setShader(
                            android.graphics.LinearGradient(
                                0f,
                                0f,
                                w.toFloat(),
                                h.toFloat(),
                                ServiceView.palette(-0xa3d74f),
                                ServiceView.palette(-0x63c701),
                                Shader.TileMode.CLAMP,
                            ),
                        )
                        paint.setXfermode(
                            PorterDuffXfermode(
                                android.graphics.PorterDuff.Mode.SRC_IN,
                            ),
                        )
                    }

                    override fun onDraw(canvas: android.graphics.Canvas) {
                        val layer: Int = canvas.saveLayer(0f, 0f, getWidth().toFloat(), getHeight().toFloat(), null)
                        super.onDraw(canvas)
                        canvas.drawRect(0f, 0f, getWidth().toFloat(), getHeight().toFloat(), paint)
                        canvas.restoreToCount(layer)
                    }
                }
            glyph.setScaleType(ImageView.ScaleType.FIT_CENTER)
            glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
            button.addView(glyph, FrameLayout.LayoutParams(dp(34f), dp(34f), Gravity.CENTER))
            press(button, .95f, Runnable { this@ServiceView.playWave() })
            addView(button, FrameLayout.LayoutParams(dp(96f), dp(96f)))
            updateGlyph()

            drum =
                StationDrum(
                    host,
                    WaveStation.WHEEL.size,
                    session.stationIndex,
                    IntFunction { index: Int -> stationPetal(WaveStation.WHEEL[index]) },
                    IntConsumer { index: Int ->
                        session.stationIndex = index
                        removeCallbacks(prepareStation)
                        postDelayed(prepareStation, 280)
                        updateGlyph()
                    },
                    IntConsumer { index: Int -> host.playStation(WaveStation.WHEEL[index].item) },
                )
            drum.setId(R.id.service_vibe_drum)
            addView(drum, FrameLayout.LayoutParams(-1, dp(278f)))
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            post(prepareStation)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(prepareStation)
            super.onDetachedFromWindow()
        }

        fun updateGlyph() {
            val wavePlaying: Boolean = host.isStationPlaying(WaveStation.WHEEL[session.stationIndex].item)
            if (shownPlaying != null && shownPlaying == wavePlaying) return
            shownPlaying = wavePlaying
            IosAssets.apply(glyph, if (wavePlaying) "iconPause" else "iconPlay")
            button.setContentDescription(if (wavePlaying) "Пауза" else "Слушать Мою волну")
        }

        override fun onMeasure(
            widthSpec: Int,
            heightSpec: Int,
        ) {
            val height: Int = MeasureSpec.getSize(heightSpec)
            val shaderSize: Int = kotlin.math.max(dp(500f), java.lang.Math.round(2 * titleCenter(height)))
            val size: FrameLayout.LayoutParams = shader.getLayoutParams() as FrameLayout.LayoutParams
            size.height = shaderSize
            size.width = size.height
            super.onMeasure(widthSpec, heightSpec)
        }

        fun titleCenter(height: Int): Float {
            val navBottom: Int = statusInset + dp(ServiceView.NAV_HEIGHT.toFloat())
            return (navBottom + drumTop(height) - dp(190f)) / 2f + dp(24f)
        }

        fun drumTop(height: Int): Int =
            kotlin.math.max(
                statusInset + dp((ServiceView.NAV_HEIGHT + 156).toFloat()),
                height - host.chromeClearance() - dp(174f),
            )

        override fun onLayout(
            changed: Boolean,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
        ) {
            val width: Int = right - left
            val height: Int = bottom - top
            val drumTop: Int = drumTop(height)
            val centerY: Float = titleCenter(height)
            val shaderLeft: Int = (width - shader.getMeasuredWidth()) / 2
            val shaderTop: Int = java.lang.Math.round(centerY - shader.getMeasuredHeight() / 2f)
            shader.layout(
                shaderLeft,
                shaderTop,
                shaderLeft + shader.getMeasuredWidth(),
                shaderTop + shader.getMeasuredHeight(),
            )
            val titleBottom: Int = java.lang.Math.round(centerY + title.getMeasuredHeight() / 2f)
            title.layout(0, titleBottom - title.getMeasuredHeight(), width, titleBottom)
            val buttonLeft: Int = (width - button.getMeasuredWidth()) / 2
            val buttonTop: Int = java.lang.Math.round(centerY + dp(118f) - button.getMeasuredHeight() / 2f)
            button.layout(
                buttonLeft,
                buttonTop,
                buttonLeft + button.getMeasuredWidth(),
                buttonTop + button.getMeasuredHeight(),
            )
            drum.layout(0, drumTop, width, drumTop + drum.getMeasuredHeight())
        }
    }

    fun stationPetal(station: WaveStation): FrameLayout {
        val frame: FrameLayout = FrameLayout(host)
        frame.setClipChildren(false)
        frame.setClipToPadding(false)
        frame.addView(PetalBlob(host, station), FrameLayout.LayoutParams(-1, -1))
        frame.setContentDescription(station.item.title)
        val image: ImageView = asset(station.agent, ImageView.ScaleType.FIT_CENTER)
        val context: JSONObject = host.personalWaveContext(station.item)
        // A kit context without its own shape may still carry the current artist's portrait as generic art.
        // Keep the native petal in that case; the unmasked artist image belongs in the hero.
        var artwork: String = context.optString("artworkAsset")
        if (artwork.isEmpty()) artwork = context.optString("shapeAsset")
        if (!PersonalCatalog.path(artwork).isEmpty() || artwork.startsWith("https://")) {
            val source: String = artwork
            image.post(Runnable { host.loadRemoteArtwork(source, image) })
        }
        val icon: Int = 70
        val iconParams: FrameLayout.LayoutParams = FrameLayout.LayoutParams(dp(icon.toFloat()), dp(icon.toFloat()))
        iconParams.leftMargin = dp(149 - icon / 2f)
        iconParams.topMargin = dp(34 - icon / 2f)
        frame.addView(image, iconParams)

        val title: TextView = text(station.item.title, 15f, 20, ServiceView.WHITE, false)
        title.setGravity(Gravity.CENTER_HORIZONTAL or Gravity.TOP)
        title.setMaxLines(3)
        val nameParams: FrameLayout.LayoutParams = FrameLayout.LayoutParams(dp(112f), -2)
        nameParams.setMargins(dp(93f), dp(74f), 0, 0)
        frame.addView(title, nameParams)
        return frame
    }

    internal class ShaderLoop(
        context: android.content.Context?,
    ) : TextureView(context!!),
        SurfaceTextureListener {
        private var player: MediaPlayer? = null
        private var surface: android.view.Surface? = null
        private var prepared = false

        init {
            setOpaque(false)
            setSurfaceTextureListener(this)
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        }

        override fun onSurfaceTextureAvailable(
            texture: SurfaceTexture,
            width: Int,
            height: Int,
        ) {
            release()
            try {
                getContext().getAssets().openFd(ShaderLoop.SHADER).use { file ->
                    surface = android.view.Surface(texture)
                    val next: MediaPlayer = MediaPlayer()
                    player = next
                    next.setSurface(surface)
                    next.setDataSource(file.getFileDescriptor(), file.getStartOffset(), file.getLength())
                    next.setVolume(0f, 0f)
                    next.setLooping(true)
                    next.setOnPreparedListener(
                        OnPreparedListener { value: MediaPlayer? ->
                            if (value !== player) return@OnPreparedListener
                            prepared = true
                            updatePlayback()
                        },
                    )
                    next.setOnErrorListener(
                        MediaPlayer.OnErrorListener { value: MediaPlayer?, what: Int, extra: Int ->
                            if (value === player) release()
                            true
                        },
                    )
                    next.prepareAsync()
                }
            } catch (error: IOException) {
                release()
            } catch (error: java.lang.RuntimeException) {
                release()
            }
        }

        override fun onSurfaceTextureSizeChanged(
            texture: SurfaceTexture,
            width: Int,
            height: Int,
        ) {}

        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}

        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
            release()
            return true
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            updatePlayback()
        }

        private fun updatePlayback() {
            if (!prepared || player == null) return
            try {
                if (getWindowVisibility() == View.VISIBLE && isShown()) {
                    player!!.start()
                } else if (player!!.isPlaying) {
                    player!!.pause()
                }
            } catch (error: java.lang.IllegalStateException) {
                release()
            }
        }

        private fun release() {
            if (player != null) {
                player!!.release()
                player = null
                prepared = false
            }
            if (surface != null) {
                surface!!.release()
                surface = null
            }
        }

        companion object {
            private const val SHADER = "media/ios/my-vibe-shader.mp4"
        }
    }

    private fun shelf(
        column: LinearLayout,
        title: String?,
        bottom: Int,
        expanded: MutableList<Catalog.Item>,
    ): LinearLayout {
        val shelves: CatalogShelves = CatalogShelves(host)
        shelves.heading(
            column,
            title,
            !expanded.isEmpty(),
            false,
            if (expanded.isEmpty()) null else Runnable { shelves.open(title, expanded, tab) },
        )
        val scroll: HorizontalScrollView = horizontal()
        val row: LinearLayout = LinearLayout(host)
        row.setPadding(
            dp(ServiceView.EDGE.toFloat()),
            0,
            dp(ServiceView.EDGE.toFloat()),
            dp(bottom.toFloat()),
        )
        row.setClipChildren(false)
        row.setClipToPadding(false)
        scroll.addView(row, FrameLayout.LayoutParams(-2, -2))
        column.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        return row
    }

    private fun addShelfItem(
        row: LinearLayout,
        card: View?,
        width: Int,
        height: Int,
    ) {
        val params: LinearLayout.LayoutParams = LinearLayout.LayoutParams(width, height)
        if (row.getChildCount() != 0) params.leftMargin = dp(ServiceView.GAP.toFloat())
        row.addView(card, params)
    }

    private fun promoContainer(
        parent: LinearLayout,
        height: Int,
    ): FrameLayout {
        val region: FrameLayout = FrameLayout(host)
        region.setClipChildren(false)
        region.setClipToPadding(false)
        promoRegion = region
        promoHeight = height
        parent.addView(region, LinearLayout.LayoutParams(-1, height + statusInset))
        return region
    }

    private fun backdropLayer(
        promo: Promo,
        opacity: Float,
    ): FrameLayout {
        val layer: FrameLayout = FrameLayout(host)
        val key: String = if (promo.art.isEmpty()) IosAssets.artworkKey(promo.item) else promo.art
        val preview: Drawable? = if (key.startsWith("https://")) null else IosAssets.image(host, key, dp(86f))
        val source: View?
        if (preview != null) {
            val image: ImageView = ImageView(host)
            image.setScaleType(ImageView.ScaleType.CENTER_CROP)
            image.setImageDrawable(preview)
            source = image
        } else {
            source = coverBox(promo.item, promo.art, 0f)
        }
        val art: View = BlurredArtwork.wrap(host, source, 60)
        layer.addView(art, FrameLayout.LayoutParams(-1, -1))
        art.setAlpha(opacity * .65f)
        val fade: View =
            object : View(host) {
                private val paint = android.graphics.Paint()

                override fun onSizeChanged(
                    width: Int,
                    height: Int,
                    oldWidth: Int,
                    oldHeight: Int,
                ) {
                    if (height == 0) return
                    val clearStop: Float =
                        if (tab == ServiceView.BOOKS) {
                            .55f
                        } else {
                            kotlin.math.min(
                                .999f,
                                dp(300f) / height.toFloat(),
                            )
                        }
                    val blackStop: Float =
                        if (tab == ServiceView.BOOKS) {
                            1f
                        } else {
                            kotlin.math.max(
                                clearStop + .001f,
                                kotlin.math.min(1f, dp(460f) / height.toFloat()),
                            )
                        }
                    paint.setShader(
                        android.graphics.LinearGradient(
                            0f,
                            0f,
                            0f,
                            height.toFloat(),
                            intArrayOf(0, 0, android.graphics.Color.BLACK, android.graphics.Color.BLACK),
                            floatArrayOf(0f, clearStop, blackStop, 1f),
                            Shader.TileMode.CLAMP,
                        ),
                    )
                }

                override fun onDraw(canvas: android.graphics.Canvas) {
                    canvas.drawRect(0f, 0f, getWidth().toFloat(), getHeight().toFloat(), paint)
                }
            }
        layer.addView(fade, FrameLayout.LayoutParams(-1, -1))
        layer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        return layer
    }

    private fun bookCover(
        item: Catalog.Item,
        art: String,
    ): FrameLayout =
        BookFigure(
            host,
            if ((!host.usesPersonalCatalog() && BookEditionArt.published(item.url)) || art.isEmpty()) {
                host.art(item, 0f)
            } else {
                coverBox(item, art, 0f)
            },
        )

    private fun coverBox(
        item: Catalog.Item?,
        key: String,
        radius: Float,
    ): FrameLayout {
        val result: MaskFrame = MaskFrame(host)
        result.setBackgroundColor(-0xe6e6e7)
        val image: View?
        if (key.startsWith("https://") && item != null) {
            result.addView(host.art(item, 0f), FrameLayout.LayoutParams(-1, -1))
            val scene: ImageView = ImageView(host)
            scene.setScaleType(ImageView.ScaleType.CENTER_CROP)
            scene.post(Runnable { host.loadRemoteArtwork(key, scene) })
            image = scene
        } else if (!key.isEmpty()) {
            val local: ImageView = ImageView(host)
            local.setScaleType(ImageView.ScaleType.CENTER_CROP)
            local.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
            local.addOnLayoutChangeListener(
                OnLayoutChangeListener {
                    view: View?,
                    left: Int,
                    top: Int,
                    right: Int,
                    bottom: Int,
                    oldLeft: Int,
                    oldTop: Int,
                    oldRight: Int,
                    oldBottom: Int,
                    ->
                    val pixels: Int = kotlin.math.max(right - left, bottom - top)
                    val previous: Int = kotlin.math.max(oldRight - oldLeft, oldBottom - oldTop)
                    if (pixels <= 0 || (pixels == previous && local.getDrawable() != null)) return@OnLayoutChangeListener
                    if (key.startsWith("ref:")) {
                        val bitmap: Bitmap? = referenceCover(key.substring(4))
                        if (bitmap != null) local.setImageBitmap(bitmap)
                    } else {
                        local.setImageDrawable(IosAssets.image(host, key, pixels))
                    }
                },
            )
            image = local
        } else if (item != null) {
            image = host.art(item, 0f)
        } else {
            image = View(host)
        }
        result.addView(image, FrameLayout.LayoutParams(-1, -1))
        if (radius > 0) ServiceView.rounded(result, dp(radius).toFloat())
        return result
    }

    private fun referenceCover(key: String?): Bitmap? {
        var bitmap: Bitmap? = ServiceView.REFERENCE_COVERS.get(key)
        if (bitmap != null) return bitmap
        try {
            StockArtwork.open(host, "ios_service_reference/" + key + ".png").use { input ->
                bitmap = BitmapFactory.decodeStream(input)
                if (bitmap != null) ServiceView.REFERENCE_COVERS.put(key, bitmap)
                return bitmap
            }
        } catch (ignored: IOException) {
            return null
        }
    }

    private fun clipTop(
        view: FrameLayout,
        radius: Float,
    ) {
        (view as MaskFrame).setCorners(floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f))
        view.setBorder(getResources().getDisplayMetrics().density * .67f, 0x29ffffff)
    }

    private class MaskFrame(
        context: android.content.Context?,
    ) : FrameLayout(context!!) {
        private val stroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val clipPath = android.graphics.Path()
        private var corners: FloatArray? = null
        private var strokeWidth = 0f
        private var strokeColor = 0

        init {
            stroke.setStyle(android.graphics.Paint.Style.STROKE)
        }

        fun setCorners(radii: FloatArray?) {
            corners = radii
            updatePath()
        }

        fun setBorder(
            width: Float,
            color: Int,
        ) {
            strokeWidth = width
            stroke.setStrokeWidth(width * 2)
            strokeColor = color
            updateBorder()
            invalidate()
        }

        fun updateBorder() {
            if (strokeWidth == 0f || getHeight() == 0) return
            stroke.setShader(
                android.graphics.LinearGradient(
                    0f,
                    0f,
                    0f,
                    getHeight().toFloat(),
                    strokeColor,
                    strokeColor and 0x00ffffff,
                    Shader.TileMode.CLAMP,
                ),
            )
        }

        fun updatePath() {
            updateBorder()
            clipPath.reset()
            if (corners != null) {
                clipPath.addRoundRect(
                    RectF(0f, 0f, getWidth().toFloat(), getHeight().toFloat()),
                    corners!!,
                    android.graphics.Path.Direction.CW,
                )
            }
            invalidate()
        }

        override fun onSizeChanged(
            width: Int,
            height: Int,
            oldWidth: Int,
            oldHeight: Int,
        ) {
            super.onSizeChanged(width, height, oldWidth, oldHeight)
            updatePath()
        }

        override fun draw(canvas: android.graphics.Canvas) {
            if (corners == null) {
                super.draw(canvas)
                return
            }
            canvas.save()
            canvas.clipPath(clipPath)
            super.draw(canvas)
            if (strokeWidth > 0) canvas.drawPath(clipPath, stroke)
            canvas.restore()
        }
    }

    private fun action(
        title: String?,
        icon: String,
        accent: Boolean,
        action: Runnable,
    ): View {
        val button: LinearLayout = LinearLayout(host)
        button.setGravity(Gravity.CENTER)
        button.setPadding(dp((if (icon.isEmpty()) 24 else 20).toFloat()), 0, dp(24f), 0)
        button.setBackground(
            if (accent) {
                IosAccentDrawable(host)
            } else {
                ServiceView.round(
                    dp(24f),
                    0x14ffffff,
                    0x35ffffff,
                )
            },
        )
        if (!icon.isEmpty()) {
            val glyph: ImageView = asset(icon, ImageView.ScaleType.FIT_CENTER)
            val iconParams: LinearLayout.LayoutParams = LinearLayout.LayoutParams(dp(24f), dp(24f))
            iconParams.rightMargin = dp(8f)
            button.addView(glyph, iconParams)
        }
        val heading: TextView = text(title, 15f, 20, ServiceView.WHITE, true)
        heading.setGravity(Gravity.CENTER)
        button.addView(heading, LinearLayout.LayoutParams(-2, -1))
        button.setContentDescription(title)
        press(button, .95f, action)
        return button
    }

    private inner class FadeView(
        private val colors: IntArray?,
        private val stops: FloatArray?,
    ) : View(host) {
        private val paint = android.graphics.Paint()

        override fun onSizeChanged(
            w: Int,
            h: Int,
            oldW: Int,
            oldH: Int,
        ) {
            if (h > 0) {
                paint.setShader(
                    android.graphics.LinearGradient(
                        0f,
                        0f,
                        0f,
                        h.toFloat(),
                        colors!!,
                        stops,
                        Shader.TileMode.CLAMP,
                    ),
                )
            }
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            canvas.drawRect(0f, 0f, getWidth().toFloat(), getHeight().toFloat(), paint)
        }
    }

    /** Older Android versions use a static, downsampled blur for bundled promo art.  */
    private class PetalBlob(
        context: android.content.Context?,
        station: WaveStation,
    ) : View(context) {
        private val raster: Bitmap?
        private val paint =
            android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)

        init {
            val colors: Long = (station.fill.toLong() shl 32) or (station.rim.toLong() and 0xffffffffL)
            var stored: Bitmap? = PetalBlob.RASTERS.get(colors)
            if (stored == null) {
                stored = PetalBlob.raster(station)
                PetalBlob.RASTERS.put(colors, stored)
            }
            raster = stored
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            val sx: Float = getWidth() / 213f
            val sy: Float = getHeight() / 278f
            canvas.drawBitmap(raster!!, null, RectF(-48 * sx, -48 * sy, 261 * sx, 326 * sy), paint)
        }

        companion object {
            private val LOCATIONS =
                floatArrayOf(
                    0f,
                    .111674f,
                    .208059f,
                    .2912f,
                    .363141f,
                    .425926f,
                    .4816f,
                    .532207f,
                    .579793f,
                    .6264f,
                    .674074f,
                    .724859f,
                    .7808f,
                    .843941f,
                    .916326f,
                    1f,
                )
            private val OPACITIES =
                floatArrayOf(
                    1f,
                    .922548f,
                    .849719f,
                    .7808f,
                    .715081f,
                    .651852f,
                    .5904f,
                    .530015f,
                    .469985f,
                    .4096f,
                    .348148f,
                    .284919f,
                    .2192f,
                    .150281f,
                    .0774519f,
                    0f,
                )
            private val RASTERS = android.util.LruCache<Long, Bitmap>(9)

            private fun raster(station: WaveStation): Bitmap? {
                val scale: Float = 1.5f
                val width: Int = java.lang.Math.round(309 * scale)
                val height: Int = java.lang.Math.round(374 * scale)
                val image: Bitmap? =
                    android.graphics.Bitmap.createBitmap(
                        width,
                        height,
                        android.graphics.Bitmap.Config.ARGB_8888,
                    )
                val canvas: android.graphics.Canvas = android.graphics.Canvas(image!!)
                canvas.scale(scale, scale)
                canvas.translate(48f, 48f)

                val path: android.graphics.Path = android.graphics.Path()
                val x: Float = -31.6468f
                val y: Float = 34 - 31.6468f
                path.moveTo(209.527f + x, 188.805f + y)
                path.cubicTo(165.876f + x, 253.307f + y, 98.5314f + x, 289.855f + y, 59.1092f + x, 270.437f + y)
                path.cubicTo(19.687f + x, 251.02f + y, 23.1153f + x, 182.99f + y, 66.7666f + x, 118.488f + y)
                path.cubicTo(110.418f + x, 53.9866f + y, 177.762f + x, 17.4387f + y, 217.184f + x, 36.8562f + y)
                path.cubicTo(256.607f + x, 56.2737f + y, 253.178f + x, 124.304f + y, 209.527f + x, 188.805f + y)
                path.close()
                val fillColor: Int = ServiceView.palette(station.fill)
                val rimColor: Int = ServiceView.palette(station.rim)
                val fill: IntArray = IntArray(PetalBlob.LOCATIONS.size)
                for (i: Int in fill.indices) {
                    val opacity: Float = PetalBlob.OPACITIES[i]
                    fill[i] =
                        android.graphics.Color.argb(
                            java.lang.Math.round(255 * opacity),
                            java.lang.Math.round(android.graphics.Color.red(fillColor) * opacity),
                            java.lang.Math.round(android.graphics.Color.green(fillColor) * opacity),
                            java.lang.Math.round(android.graphics.Color.blue(fillColor) * opacity),
                        )
                }
                val blob: android.graphics.Paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                val gradient: Shader =
                    android.graphics.LinearGradient(
                        176.187f,
                        35.751f,
                        90.064f,
                        152.698f,
                        fill,
                        PetalBlob.LOCATIONS,
                        Shader.TileMode.CLAMP,
                    )
                blob.setShader(gradient)

                // The source crossfades the sharp and blurred raster along the same diagonal.
                val mask: android.graphics.Paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                mask.setXfermode(PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN))
                val x0: Float = .82f * 309 - 48
                val y0: Float = .12f * 374 - 48
                val x1: Float = .2f * 309 - 48
                val y1: Float = .7f * 374 - 48
                canvas.saveLayer(-48f, -48f, 261f, 326f, null)
                blob.setMaskFilter(BlurMaskFilter(15.82f, android.graphics.BlurMaskFilter.Blur.NORMAL))
                canvas.drawPath(path, blob)
                blob.setMaskFilter(null)
                mask.setShader(
                    android.graphics.LinearGradient(
                        x0,
                        y0,
                        x1,
                        y1,
                        0,
                        ServiceView.WHITE,
                        Shader.TileMode.CLAMP,
                    ),
                )
                canvas.drawRect(-48f, -48f, 261f, 326f, mask)
                canvas.restore()

                canvas.saveLayer(-48f, -48f, 261f, 326f, null)
                canvas.save()
                canvas.clipRect(0, 34, 213, 278)
                canvas.drawPath(path, blob)
                canvas.clipPath(path)
                blob.setStyle(android.graphics.Paint.Style.STROKE)
                blob.setStrokeWidth(2f)
                blob.setShader(
                    android.graphics.LinearGradient(
                        184.771f,
                        36.502f,
                        122.291f,
                        143.540f,
                        rimColor,
                        rimColor and 0x00ffffff,
                        Shader.TileMode.CLAMP,
                    ),
                )
                canvas.drawPath(path, blob)
                canvas.restore()
                mask.setShader(
                    android.graphics.LinearGradient(
                        x0,
                        y0,
                        x1,
                        y1,
                        ServiceView.WHITE,
                        0,
                        Shader.TileMode.CLAMP,
                    ),
                )
                canvas.drawRect(-48f, -48f, 261f, 326f, mask)
                canvas.restore()
                return image
            }
        }
    }

    private class Promo(
        @JvmField val item: Catalog.Item,
        @JvmField val art: String,
        @JvmField val logo: String,
        @JvmField val blurb: String,
        @JvmField val media: String,
        @JvmField val canSave: Boolean,
    ) {
        fun playable(): Catalog.Item? = if (media.isEmpty()) item else item.withMedia(media)
    }

    private fun findTitle(
        title: String?,
        type: String?,
    ): Catalog.Item? {
        for (item: Catalog.Item in items) if (item.title == title && item.type == type) return item
        return null
    }

    private fun requireEntry(
        id: String?,
        type: String?,
        title: String?,
        subtitle: String?,
        description: String?,
    ): Catalog.Item {
        for (item: Catalog.Item in items) if (item.id == id && item.type == type) return item
        return ServiceView.entry(id, type, title, subtitle, description)
    }

    private fun column(): LinearLayout {
        val view: LinearLayout = LinearLayout(host)
        view.setOrientation(LinearLayout.VERTICAL)
        return view
    }

    private fun horizontal(): HorizontalScrollView {
        val view: HorizontalScrollView = HorizontalScrollView(host)
        view.setHorizontalScrollBarEnabled(false)
        view.setOverScrollMode(View.OVER_SCROLL_NEVER)
        return view
    }

    private fun spacer(
        column: LinearLayout,
        height: Float,
    ) {
        column.addView(View(host), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun headline(
        title: String?,
        size: Float,
        color: Int,
    ): TextView {
        val view: TextView = TextView(host)
        view.setTypeface(IosAssets.display(host, true))
        view.setIncludeFontPadding(false)
        view.setTextSize(size)
        view.setTextColor(color)
        view.setText(title)
        if (size == 24f) view.setLetterSpacing(.015f)
        if (Build.VERSION.SDK_INT >= 28) view.setLineHeight(dp(size))
        return view
    }

    private fun text(
        title: String?,
        size: Float,
        line: Int,
        color: Int,
        semibold: Boolean,
    ): TextView {
        val view: TextView = TextView(host)
        view.setTypeface(IosAssets.text(host, semibold))
        view.setIncludeFontPadding(false)
        view.setTextSize(size)
        view.setTextColor(color)
        view.setText(title)
        if (Build.VERSION.SDK_INT >= 28) {
            view.setLineHeight(dp(line.toFloat()))
        } else {
            val metrics: FontMetricsInt = view.getPaint().getFontMetricsInt()
            view.setLineSpacing((dp(line.toFloat()) - (metrics.descent - metrics.ascent)).toFloat(), 1f)
        }
        return view
    }

    private fun asset(
        key: String?,
        scale: ScaleType?,
    ): ImageView {
        val image: ImageView = ImageView(host)
        image.setScaleType(scale)
        IosAssets.apply(image, key)
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        return image
    }

    private fun press(
        view: View,
        down: Float,
        action: Runnable,
    ) {
        view.setOnClickListener(View.OnClickListener { clicked: View? -> action.run() })
        IosShelfUi.pressScale(view, down)
    }

    private fun dp(value: Float): Int = host.dp(value)

    companion object {
        private const val MUSIC = 1
        private const val CINEMA = 2
        private const val BOOKS = 3
        private const val WHITE = -0x1
        private const val SUBTLE = -0x33000001
        private val SRGB_FROM_P3 =
            android.graphics.ColorSpace.connect(
                android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.DISPLAY_P3),
                android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB),
            )
        private const val NAV_HEIGHT = 56
        private const val CONTENT_TOP = 60
        private const val EDGE = 16
        private const val GAP = 8
        private val REFERENCE_COVERS: android.util.LruCache<String, Bitmap> =
            object : android.util.LruCache<String, Bitmap>(7 * 1024 * 1024) {
                override fun sizeOf(
                    key: String?,
                    bitmap: Bitmap,
                ): Int = bitmap.getAllocationByteCount()
            }

        private val FILTERS =
            arrayOf<Array<String?>>(
                arrayOf<String?>(),
                arrayOf<String?>("Моя волна", "Для вас", "Подкасты", "Тренды", "Детям"),
                arrayOf<String?>("Кино", "Спорт", "Каналы", "Детям"),
                arrayOf<String?>("Книги", "Аудиокниги", "Детям"),
            )
        private val BOOK_ROWS =
            arrayOf<String?>(
                "История человечества",
                "Мировая классика",
                "Мозг и поведение",
                "Русская классика",
                "Космос и физика",
                "Психология решений",
            )
        private val BOOK_MOCKS =
            arrayOf<Array<String?>>(
                arrayOf<String?>(
                    "graeber-truth",
                    "Главная тайная истина мира…",
                    "Дэвид Гребер",
                    "mockBookGraeberTruth",
                    "Посмертный сборник эссе Гребера: мир — то, что мы создаём, и его вполне можно устроить иначе",
                ),
                arrayOf<String?>(
                    "fedorova-35-july",
                    "35 июля. Но это не точно",
                    "Аня Фёдорова",
                    "mockBookFedorova",
                    "Две повести о детстве на стыке девяностых и нулевых: бабушка, тамагочи, приволжский город",
                ),
                arrayOf<String?>(
                    "zamirovskaya-things",
                    "Некоторые вещи уже произошли",
                    "Татьяна Замировская",
                    "mockBookZamirovskaya",
                    "Рассказы о катастрофах и о том, как они меняют память, язык и нас самих",
                ),
                arrayOf<String?>(
                    "bullshit-jobs",
                    "Бредовая работа",
                    "Дэвид Гребер",
                    "mockChipBookCover",
                    "Трактат о распространении бессмысленного труда — работы, в смысл которой не верят даже те, кто её делает",
                ),
            )
        private val SESSIONS: MutableMap<MainActivity?, ServiceView.Session> =
            WeakHashMap<MainActivity?, ServiceView.Session>()

        @JvmStatic fun create(
            host: MainActivity,
            tab: Int,
            items: MutableList<Catalog.Item>,
            recents: MutableList<Catalog.Item>,
            primaryAction: java.util.function.Consumer<Catalog.Item?>,
            openProfile: Runnable?,
        ): ServiceView = ServiceView(host, tab, items, recents, primaryAction, openProfile)

        fun rankedBooks(
            local: MutableList<Catalog.Item>,
            live: MutableList<Catalog.Item>,
        ): MutableList<Catalog.Item> {
            val ranked: MutableList<Catalog.Item> =
                ServiceView.itemsOf(live, "book")
            if (!ranked.isEmpty()) return ServiceView.limit<Catalog.Item>(ranked, 10)
            for (mock: Array<String?> in ServiceView.BOOK_MOCKS) {
                var book: Catalog.Item? = null
                for (item: Catalog.Item in local) {
                    if (item.id == mock[0] && "book" == item.type) {
                        book = item
                        break
                    }
                }
                if (book == null) book = ServiceView.entry(mock[0], "book", mock[1], mock[2], mock[4])
                ranked.add(book)
            }
            return ranked
        }

        private fun recordCover(item: Catalog.Item): String {
            when (item.id) {
                "dz-95104172", "track-672271572" -> {
                    return "ref:bosnian-rainbows"
                }

                "dz-6709163", "reference-stripped" -> {
                    return "ref:singles-86-98"
                }

                else -> {
                    if ("6709163" == item.relatedId || item.image.contains("e73716d037ee24f1331a8c0332526590")) {
                        return "ref:singles-86-98"
                    }
                    return ""
                }
            }
        }

        private fun loadRelatedWhenVisible(
            row: View,
            load: Runnable,
        ) {
            class Visible :
                OnAttachStateChangeListener,
                OnPreDrawListener {
                val bounds: android.graphics.Rect = android.graphics.Rect()

                override fun onPreDraw(): Boolean {
                    if (row.getGlobalVisibleRect(bounds) && bounds.height() > 0) {
                        row.getViewTreeObserver().removeOnPreDrawListener(this)
                        row.removeOnAttachStateChangeListener(this)
                        load.run()
                    }
                    return true
                }

                override fun onViewAttachedToWindow(view: View) {
                    row.getViewTreeObserver().addOnPreDrawListener(this)
                }

                override fun onViewDetachedFromWindow(view: View) {
                    if (row.getViewTreeObserver().isAlive()) row.getViewTreeObserver().removeOnPreDrawListener(this)
                }
            }
            row.addOnAttachStateChangeListener(Visible())
        }

        @JvmStatic fun setArtworkTone(
            fade: View,
            backing: View?,
            swatch: Int,
        ) {
            val opaque: Int = swatch or -0x1000000
            if (backing != null) backing.setBackgroundColor(opaque)
            fade.setBackground(ChromeFade.gradient(opaque, false))
        }

        private fun entry(
            id: String?,
            type: String?,
            title: String?,
            subtitle: String?,
            description: String?,
        ): Catalog.Item = Catalog.Item(id, type, title, subtitle, description, "", "", "")

        private fun isMovie(item: Catalog.Item): Boolean = "movie" == item.type || "series" == item.type

        private fun itemsOf(
            source: MutableList<Catalog.Item>,
            vararg types: String?,
        ): MutableList<Catalog.Item> {
            val out: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            for (item: Catalog.Item in source) {
                for (type: String? in types) {
                    if (!(item.type == type)) continue
                    out.add(item)
                    break
                }
            }
            return out
        }

        private fun <T> limit(
            items: MutableList<T>,
            size: Int,
        ): MutableList<T> = items.subList(0, kotlin.math.min(size, items.size))

        private fun rounded(
            view: View,
            radius: Float,
        ) {
            view.setOutlineProvider(
                object : ViewOutlineProvider() {
                    override fun getOutline(
                        target: View,
                        outline: android.graphics.Outline,
                    ) {
                        outline.setRoundRect(0, 0, target.getWidth(), target.getHeight(), radius)
                    }
                },
            )
            view.setClipToOutline(true)
        }

        private fun round(
            radius: Int,
            color: Int,
            border: Int,
        ): GradientDrawable {
            val shape: GradientDrawable = GradientDrawable()
            shape.setColor(color)
            shape.setCornerRadius(radius.toFloat())
            if (border != 0) shape.setStroke(1, border)
            return shape
        }

        private fun palette(color: Int): Int {
            val rgb: FloatArray =
                ServiceView.SRGB_FROM_P3.transform(
                    android.graphics.Color.red(color) / 255f,
                    android.graphics.Color.green(color) / 255f,
                    android.graphics.Color.blue(color) / 255f,
                )
            return android.graphics.Color.argb(
                android.graphics.Color.alpha(color),
                ServiceView.clampByte(rgb[0]),
                ServiceView.clampByte(rgb[1]),
                ServiceView.clampByte(rgb[2]),
            )
        }

        private fun clampByte(value: Float): Int = java.lang.Math.round(kotlin.math.max(0f, kotlin.math.min(1f, value)) * 255)
    }
}
