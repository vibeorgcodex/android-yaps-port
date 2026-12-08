package org.vibeorg.yaps

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.DialogInterface
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Insets
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.net.ConnectivityManager
import android.net.ConnectivityManager.NetworkCallback
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import dagger.hilt.android.AndroidEntryPoint
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.vibeorg.yaps.BottomChromeView.Glass
import org.vibeorg.yaps.Catalog.Keys
import org.vibeorg.yaps.Catalog.Shelf
import org.vibeorg.yaps.CollectionView.ShelfState
import org.vibeorg.yaps.DetailLoadSlot.Result.Companion.fetch
import org.vibeorg.yaps.SettingsMenuView.create
import java.io.IOException
import java.util.ArrayDeque
import java.util.Arrays
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.DoubleSupplier
import java.util.function.IntConsumer
import java.util.function.Predicate
import kotlin.math.max
import kotlin.math.min

@AndroidEntryPoint
internal class MainActivity : ComponentActivity() {
    private val network: ExecutorService = Executors.newFixedThreadPool(3)
    private val searchNetwork: ExecutorService = Executors.newSingleThreadExecutor()
    private val trackDownloads: ExecutorService = Executors.newSingleThreadExecutor()
    private var smartDownloads: TrackAutoDownloads? = null

    // A user-selected document must open even when every catalogue fetch is waiting on a provider.
    private val imports: ExecutorService = Executors.newSingleThreadExecutor()

    @javax.inject.Inject
    internal lateinit var artwork: Artwork

    @javax.inject.Inject
    internal lateinit var catalogFactory: CatalogFactory

    private class TabState {
        val stack: ArrayDeque<View> = ArrayDeque<View>()
        var current: View? = null
    }

    private val destinations: Array<TabState> =
        arrayOf<TabState>(
            TabState(),
            TabState(),
            TabState(),
            TabState(),
            TabState(),
        )
    private var backStack: ArrayDeque<View> = destinations[0].stack
    private val feeds: MutableMap<Int?, MutableList<Catalog.Item>?> =
        LinkedHashMap<Int?, MutableList<Catalog.Item>?>()
    private var releaseArtwork: MutableMap<String?, Catalog.Item?>? = null
    private var indexedMusicFeed: MutableList<Catalog.Item>? = null
    private val requestedFeeds = BooleanArray(TABS.size)
    private val discoveryRetryAfter = LongArray(TABS.size)
    private var discoveryConnectivity: NetworkCallback? = null
    private var feedGeneration = 0
    private val stationTracks: MutableMap<String?, MutableList<Catalog.Item>?> =
        LinkedHashMap<String?, MutableList<Catalog.Item>?>()
    private val fetchingStations = HashSet<String?>()

    private var catalog: Catalog? = null
    private lateinit var session: AppSession

    @JvmField
    var developerDialog: Dialog? = null
    private var switchingMode = false
    private var library: Library? = null
    private var kinoImport: KinopoiskImportFlow? = null
    private var kinoShare: KinopoiskShare? = null
    private var media: MediaController? = null
    private lateinit var preferences: SharedPreferences
    private var searchRecents: SearchRecents? = null

    @JvmField
    var sessionSearchQuery: String? = ""
    private var screen: BackdropSource? = null
    private var toolbarFade: ChromeFade? = null
    private var toolbar: LinearLayout? = null
    private var movieBar: LinearLayout? = null
    private var movieBarFade: ChromeFade? = null
    private var chrome: BottomChromeView? = null
    private var safeBottom = 0
    private var safeTop = 0
    private var referenceCapture = false
    private var persistedChromeItem: String? = null
    private var currentView: View? = null
    private var tab = 0
    private var collectionShelf = 0
    private var collectionDirty = false
    private var filmSuggestions: Shelf? = null
    private var suggestionsGeneration = 0
    private var homeDirty = false
    private var playingContainer: Catalog.Item? = null
    private var lastMusicContainer: Catalog.Item? = null
    private var readerItem: Catalog.Item? = null
    private var readerDialog: Dialog? = null
    private var lastRecordedPlayback = ""
    private var lastHeard = ""
    private var artistPlayRequest = 0
    private var backCallback: OnBackInvokedCallback? = null

    override fun onCreate(savedState: Bundle?) {
        var savedState: Bundle? = savedState
        val incoming: Intent? = getIntent()
        val firstCreation: Boolean = savedState == null
        if (KinopoiskShare.incoming(incoming)) {
            setIntent(
                Intent(
                    this,
                    MainActivity::class.java,
                ).setAction(Intent.ACTION_MAIN),
            )
        }
        referenceCapture = getIntent().hasExtra("qa_tab")
        val continuingTask: Boolean = savedState != null && PROCESS_INSTANCE == savedState.getString("processInstance")
        session =
            AppSession(
                this,
                referenceCapture,
                "regression" == getIntent().getStringExtra("qa_session"),
                !continuingTask,
            )
        if (savedState != null && !(session.identity() == savedState.getString("session", ""))) savedState = null
        super.onCreate(savedState)
        if (savedState != null) sessionSearchQuery = savedState.getString("searchQuery", "")
        network.execute(Runnable { session.pruneRetired() })
        preferences = sessionPreferences("interface")
        searchRecents = SearchRecents(preferences)
        catalog = catalogFactory.create(sessionPreferences("catalog_providers"), true)
        val libraryNamespace: String = session.name("library")
        val fresh: Boolean = !getSharedPreferences(libraryNamespace, MODE_PRIVATE).contains("recent")
        library = Library(this, catalog, libraryNamespace, !this.isDemoMode && !usesPersonalCatalog())
        if (this.isPersonalMode) {
            library!!.importStorefront(personalStorefront())
            importPersonalPositions()
        }
        smartDownloads =
            TrackAutoDownloads(
                preferences,
                checkNotNull(library),
                checkNotNull(catalog),
                trackDownloads,
                BooleanSupplier { this.autoDownloadNetworkAvailable() },
                Runnable {
                    runOnUiThread(
                        Runnable {
                            if (switchingMode || isDestroyed()) return@Runnable
                            if (tab == 4 && collectionShelf == 1) {
                                collectionReadingChanged()
                            } else {
                                collectionDirty = true
                                if (currentView is CollectionPage) (currentView as CollectionPage).refreshTrackActions()
                            }
                        },
                    )
                },
            )
        kinoImport = KinopoiskImportFlow(this, catalog, library, imports)
        kinoShare = KinopoiskShare(this, catalog, library, network)
        if (!usesPersonalCatalog() && !this.isDemoMode && (fresh || referenceCapture)) {
            library!!.seedRecents(
                HomeFixture.recent(
                    catalog,
                ),
            )
        }
        media = MediaController(this, catalog, Runnable { this.onPlaybackChanged() })
        media!!.setPresentation(
            artwork,
            Predicate(::isSaved),
            Consumer { item: Catalog.Item? -> this.toggleSaved(item) },
        )
        if (savedState != null) {
            tab = savedState.getInt("tab")
            collectionShelf = savedState.getInt("collectionShelf")
        } else if (getIntent().hasExtra("qa_tab")) {
            tab = min(TABS.size - 1, max(0, getIntent().getIntExtra("qa_tab", 0)))
        }
        backStack = destinations[tab].stack
        safeBottom = dp(34f)
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        getWindow().setStatusBarColor(Color.TRANSPARENT)
        getWindow().setNavigationBarColor(Color.TRANSPARENT)
        getWindow().getDecorView().setSystemUiVisibility(
            (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            ),
        )
        val root: FrameLayout = FrameLayout(this)
        root.setBackgroundColor(BG)
        val content: LinearLayout = column()
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
        root.setOnApplyWindowInsetsListener(
            View.OnApplyWindowInsetsListener { view: View?, insets: WindowInsets? ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val bars: Insets =
                        insets!!.getInsets(
                            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
                        )
                    val ime: Insets = insets.getInsets(WindowInsets.Type.ime())
                    val top: Int = referenceTop(bars.top)
                    updateInsets(bars.left, top, bars.right, referenceBottom(bars.bottom))
                    content.setPadding(
                        0,
                        if (detailAtPhysicalTop(currentView) || currentView is SearchView || currentView is ProfileView ||
                            hasCollectionCover(
                                currentView,
                            )
                        ) {
                            0
                        } else {
                            top
                        },
                        0,
                        ime.bottom,
                    )
                    return@OnApplyWindowInsetsListener WindowInsets.CONSUMED
                }
                val bottom: Int = insets!!.getStableInsetBottom()
                val interpretedIme: Int = max(0, insets.getSystemWindowInsetBottom() - bottom)
                val top: Int = referenceTop(insets.getSystemWindowInsetTop())
                updateInsets(
                    insets.getSystemWindowInsetLeft(),
                    top,
                    insets.getSystemWindowInsetRight(),
                    referenceBottom(bottom),
                )
                content.setPadding(
                    0,
                    if (detailAtPhysicalTop(currentView) || currentView is SearchView || currentView is ProfileView ||
                        hasCollectionCover(
                            currentView,
                        )
                    ) {
                        0
                    } else {
                        top
                    },
                    0,
                    interpretedIme,
                )
                insets.consumeSystemWindowInsets()
            },
        )

        toolbar = row()
        toolbar!!.setGravity(Gravity.CENTER_VERTICAL)
        toolbar!!.setPadding(dp(16f), 0, dp(16f), 0)
        screen = BackdropSource(this)
        screen!!.setId(R.id.main_content)
        content.addView(screen, LinearLayout.LayoutParams(-1, 0, 1f))
        chrome =
            BottomChromeView(
                this,
                screen,
                IntConsumer { index: Int -> this.showTab(index) },
                DoubleSupplier {
                    if (media!!.durationMs() > 0) media!!.positionMs().toDouble() / media!!.durationMs() else 0.0
                },
            )
        root.addView(chrome, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        movieBar = row()
        movieBar!!.setGravity(Gravity.CENTER_VERTICAL)
        movieBar!!.setVisibility(View.GONE)
        movieBarFade = ChromeFade(this, false)
        movieBarFade!!.setVisibility(View.GONE)
        root.addView(movieBarFade, FrameLayout.LayoutParams(-1, dp(180f), Gravity.BOTTOM))
        root.addView(movieBar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        toolbarFade = ChromeFade.header(root, screen, dp(56f))
        root.addView(toolbar, FrameLayout.LayoutParams(-1, dp(56f), Gravity.TOP))
        setContentView(AppContent(this, root))
        kinoImport!!.restore(savedState)
        restoreChromeItem()
        show(tabView())
        loadTabFeed(tab)
        if (this.isDemoMode && preferences.contains(DEMO_COLLECTION_REQUEST)) {
            applyDemoCollection(preferences.getString(DEMO_COLLECTION_REQUEST, "")!!)
        }
        if (savedState == null && !referenceCapture) {
            val splash: View = LaunchArtwork(this)
            root.addView(splash, FrameLayout.LayoutParams(-1, -1))
            splash.postDelayed(
                Runnable {
                    splash
                        .animate()
                        .alpha(0f)
                        .setDuration(450)
                        .withEndAction(Runnable { root.removeView(splash) })
                        .start()
                },
                600,
            )
        }
        if (savedState != null) {
            try {
                val collectionPath: ArrayList<String?>? = savedState.getStringArrayList("collectionPath")
                if (collectionPath != null) {
                    for (route: String? in collectionPath) push(collectionSectionView(route, tab != 4))
                } else if (savedState.containsKey("collectionKind")) {
                    push(collectionSectionView(savedState.getString("collectionKind"), tab != 4))
                }
                if (savedState.containsKey("filmNavigation")) {
                    restoreFilmNavigation(savedState.getParcelableArrayList<Bundle?>("filmNavigation"))
                } else if (savedState.containsKey("detail")) {
                    showDetail(
                        Catalog.Item.fromJson(
                            JSONObject(savedState.getString("detail")),
                        ),
                    )
                    if (currentView is MovieDetailView) (currentView as MovieDetailView).restorePosition(savedState)
                    if (currentView is BookDetailView) (currentView as BookDetailView).restorePosition(savedState)
                }
                if (savedState.containsKey("reader")) {
                    read(Catalog.Item.fromJson(JSONObject(savedState.getString("reader"))))
                }
            } catch (ignored: JSONException) {
                // An invalid restored route leaves the selected tab visible.
            }
        }
        if (firstCreation) {
            kinoShare!!.receive(incoming)
        } else if (savedState != null) {
            kinoShare!!.restore(savedState)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        kinoShare!!.receive(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("processInstance", PROCESS_INSTANCE)
        if (kinoImport != null) kinoImport!!.save(outState)
        if (kinoShare != null) kinoShare!!.save(outState)
        outState.putString("session", session.identity())
        outState.putString("searchQuery", sessionSearchQuery)
        outState.putInt("tab", tab)
        outState.putInt("collectionShelf", collectionShelf)
        val collectionPath: ArrayList<String?> = ArrayList<String?>()
        run {
            val it: MutableIterator<View?> = backStack.descendingIterator()
            while (it.hasNext()) {
                val route: Any? = it.next()!!.getTag(R.id.collection_route)
                if (route is String) collectionPath.add(route)
            }
        }
        if (currentView != null && currentView!!.getTag(R.id.collection_route) is String) {
            collectionPath.add(currentView!!.getTag(R.id.collection_route) as String?)
        }
        if (!collectionPath.isEmpty()) outState.putStringArrayList("collectionPath", collectionPath)
        if (readerDialog != null && readerDialog!!.isShowing() && readerItem != null) {
            outState.putString("reader", readerItem!!.toJson().toString())
        }
        val filmPath: ArrayList<Bundle?> = ArrayList<Bundle?>()
        val it: MutableIterator<View?> = backStack.descendingIterator()
        while (it.hasNext()) {
            appendFilmRoute(filmPath, it.next())
        }
        appendFilmRoute(filmPath, currentView)
        if (!filmPath.isEmpty()) outState.putParcelableArrayList("filmNavigation", filmPath)
        if (currentView != null && currentView!!.getTag() is Catalog.Item) {
            val item: Catalog.Item = currentView!!.getTag() as Catalog.Item
            outState.putString("detail", item.toJson().toString())
            if (currentView is MovieDetailView) (currentView as MovieDetailView).savePosition(outState)
            if (currentView is BookDetailView) (currentView as BookDetailView).savePosition(outState)
        }
    }

    private fun appendFilmRoute(
        path: ArrayList<Bundle?>,
        view: View?,
    ) {
        if (view == null) return
        val frame: Bundle = Bundle()
        if (view is SeriesEpisodesView && !path.isEmpty()) {
            view.saveRoute(frame)
        } else if (view.getTag() is Catalog.Item) {
            val item: Catalog.Item = view.getTag() as Catalog.Item
            if (!(view is MovieDetailView) && (path.isEmpty() || !EntityHeaderView.isFilmPerson(item))) {
                path.clear()
                return
            }
            frame.putString("item", item.toJson().toString())
            if (view is MovieDetailView) {
                view.savePosition(frame)
            } else {
                frame.putInt("personScroll", view.getScrollY())
            }
        } else {
            path.clear()
            return
        }
        path.add(frame)
    }

    @Throws(JSONException::class)
    private fun restoreFilmNavigation(path: ArrayList<Bundle>?) {
        if (path == null) return
        var parent: Catalog.Item? = null
        for (frame: Bundle in path) {
            if (frame.containsKey("episodeSeason") && currentView is MovieDetailView) {
                (currentView as MovieDetailView).restoreEpisodeList(frame)
            } else if (frame.containsKey("item")) {
                val item: Catalog.Item = Catalog.Item.fromJson(JSONObject(frame.getString("item")))
                showDetail(item, if (parent != null && isVideo(parent)) parent else null)
                if (currentView is MovieDetailView) {
                    (currentView as MovieDetailView).restorePosition(frame)
                } else {
                    val saved: View? = currentView
                    saved!!.post(Runnable { saved.scrollTo(0, frame.getInt("personScroll")) })
                }
                parent = item
            }
        }
    }

    override fun onStart() {
        super.onStart()
        smartDownloads!!.setActive(true)
        val connectivity: ConnectivityManager = getSystemService<ConnectivityManager>(ConnectivityManager::class.java)
        discoveryConnectivity =
            object : NetworkCallback() {
                override fun onAvailable(available: Network) {
                    runOnUiThread(
                        Runnable {
                            if (discoveryConnectivity !== this || switchingMode) return@Runnable
                            smartDownloads!!.retrySaved()
                            if (this@MainActivity.isDemoMode) {
                                Arrays.fill(discoveryRetryAfter, 0)
                                loadTabFeed(tab)
                            }
                        },
                    )
                }
            }
        connectivity.registerDefaultNetworkCallback(discoveryConnectivity!!)
    }

    override fun onStop() {
        super.onStop()
        if (currentView is CollectionView) (currentView as CollectionView).leave()
        smartDownloads!!.setActive(false)
        if (discoveryConnectivity != null) {
            getSystemService<ConnectivityManager?>(ConnectivityManager::class.java).unregisterNetworkCallback(
                discoveryConnectivity!!,
            )
            discoveryConnectivity = null
        }
        if (media != null) media!!.pause()
    }

    override fun onDestroy() {
        if (kinoImport != null) kinoImport!!.close()
        if (kinoShare != null) kinoShare!!.close()
        if (Build.VERSION.SDK_INT >= 33) updateBackCallback(false)
        if (developerDialog != null) developerDialog!!.dismiss()
        if (readerDialog != null) readerDialog!!.dismiss()
        if (media != null) media!!.close()
        network.shutdownNow()
        searchNetwork.shutdownNow()
        trackDownloads.shutdownNow()
        imports.shutdownNow()
        artwork.close()
        super.onDestroy()
    }

    fun dp(value: Float): Int = Math.round(value * getResources().getDisplayMetrics().density)

    fun chromeClearance(): Int =
        dp(
            (
                (
                    BottomChromeView.BAR_HEIGHT + BottomChromeView.TAB_HEIGHT +
                        BottomChromeView.GAP
                ) - BottomChromeView.DROP
            ).toFloat(),
        ) + safeBottom

    fun bottomSafeInset(): Int = safeBottom

    override fun onRestoreInstanceState(savedState: Bundle) {
        if (session.identity() == savedState.getString("session", "")) super.onRestoreInstanceState(savedState)
    }

    fun usesPersonalCatalog(): Boolean = catalog != null && catalog!!.personal != null

    val isPersonalMode: Boolean
        get() = catalog?.personal?.enabled == true

    fun personalStorefront(): PersonalStorefront = catalog!!.personal!!.storefront

    fun personalSaved(): MutableList<Catalog.Item> = library!!.saved()

    fun personalMixEntry(item: Catalog.Item?): JSONObject? = if (this.isPersonalMode) personalStorefront().mixEntry(item) else null

    fun personalMixArtist(item: Catalog.Item?): Catalog.Item? {
        val ref: JSONObject? = personalMixEntry(item)
        return if (ref == null) null else catalog!!.personal!!.index().get("artist:" + ref.optString("referenceArtistId"))
    }

    private fun importPersonalPositions() {
        val storefront: PersonalStorefront = personalStorefront()
        if (!storefront.supplied || preferences.getBoolean("storefront.positions.v1", false)) return
        val reader: SharedPreferences = sessionPreferences("reader")
        val media: SharedPreferences = sessionPreferences("media_positions")
        val readerChanges: SharedPreferences.Editor = reader.edit()
        val mediaChanges: SharedPreferences.Editor = media.edit()
        for (item: Catalog.Item in catalog!!.local()) {
            val progress: PersonalStorefront.Progress? = storefront.progress(item)
            if (progress == null) continue
            val key: String = item.key()
            if ("book" == item.type) {
                val position: String = "position:" + key
                if (progress.fraction >= 0 && !reader.contains(position)) {
                    readerChanges.putInt(
                        position,
                        Math.round(1000 * progress.fraction).toInt(),
                    )
                }
            } else {
                if (progress.positionMs >= 0 && !media.contains(key)) mediaChanges.putInt(key, progress.positionMs)
                if (progress.durationMs > 0 && !media.contains("duration:" + key)) {
                    mediaChanges.putInt(
                        "duration:" + key,
                        progress.durationMs,
                    )
                }
            }
        }
        readerChanges.apply()
        mediaChanges.apply()
        preferences.edit().putBoolean("storefront.positions.v1", true).apply()
    }

    fun personalName(): String =
        if (this.isPersonalMode && !catalog!!.personal!!.name.isEmpty()) catalog!!.personal!!.name else "Пользователь"

    fun personalStations(): MutableList<Catalog.Item>? =
        if (this.isPersonalMode) catalog!!.personal!!.stations() else mutableListOf<Catalog.Item>()

    fun personalWaveContext(station: Catalog.Item?): JSONObject =
        if (this.isPersonalMode) catalog!!.personal!!.waveContext(station) else JSONObject()

    fun personalNestedStations(station: Catalog.Item?): MutableList<Catalog.Item>? =
        if (this.isPersonalMode) catalog!!.personal!!.nestedStations(station) else mutableListOf<Catalog.Item>()

    fun personalStationTracks(station: Catalog.Item?): MutableList<Catalog.Item>? =
        if (this.isPersonalMode && station != null) catalog!!.personal!!.children(station) else mutableListOf<Catalog.Item>()

    fun referenceState(): Boolean = referenceCapture && !usesPersonalCatalog() && !this.isDemoMode

    var isDemoMode: Boolean
        get() = session.isDemo()
        set(enabled) {
            if (usesPersonalCatalog() || enabled == isDemoMode || switchingMode) return
            if (!session.switchMode(enabled)) {
                message("Не удалось сохранить режим")
                return
            }
            switchingMode = true
            smartDownloads!!.setActive(false)
            sessionSearchQuery = ""
            if (developerDialog != null) developerDialog!!.dismiss()
            recreate()
        }

    fun cinemaFeed(): CinemaFeed? = catalog!!.cinemaFeed()

    private var publicFallback: Catalog? = null

    private fun publicFallback(): Catalog {
        if (publicFallback == null) {
            publicFallback =
                catalogFactory.create(
                    getSharedPreferences("catalog_providers", MODE_PRIVATE),
                    false,
                )
        }
        return publicFallback!!
    }

    fun signedOutBookRows(narration: Boolean): List<Shelf> =
        if (narration) publicFallback().audiobookRows().orEmpty().filterNotNull() else publicFallback().discoveryRows(3)

    fun hasOwnerWave(): Boolean {
        for (item: Catalog.Item? in personalStations()!!) if (personalWaveContext(item).length() > 0) return true
        return false
    }

    fun topBooks(): MutableList<Catalog.Item> =
        ServiceView.rankedBooks(catalog!!.local(), feeds.getOrDefault(3, mutableListOf<Catalog.Item>()))

    fun discoveryShelf(service: Int): Shelf? = catalog!!.discoveryShelf(service)

    fun publicBookRows(
        audio: Boolean,
        general: Boolean,
    ): MutableList<Shelf> = publicBooks().rows(audio, general)

    fun hasPublicBookNavigation(): Boolean = !publicBooks().roots().isEmpty()

    fun openPublicBooks(audio: Boolean) {
        openPublicBookGroup(null, audio)
    }

    private fun openPublicBookGroup(
        key: String?,
        audio: Boolean,
    ) {
        val books = publicBooks()
        val body: LinearLayout = column()
        body.setPadding(0, dp(72f), 0, chromeClearance() + dp(16f))
        val page: ScrollView = scroll(body)
        page.setTag(if (key == null) PublicBookShowcase.TITLE else books.groupTitle(key))
        val views: CatalogShelves = CatalogShelves(this)
        val group: JSONObject? = if (key == null) null else books.group(key)
        val links: MutableList<String?> = ArrayList<String?>()
        if (key == null) {
            links.addAll(books.roots())
        } else if (group != null) {
            val children: JSONArray? = group.optJSONArray("children")
            if (children != null) {
                for (i: Int in 0 until children.length()) {
                    val child: JSONArray? = children.optJSONArray(i)
                    if (child != null && !(key == child.toString())) links.add(child.toString())
                }
            }
        }
        for (child: String? in links) {
            views.heading(
                body,
                books.groupTitle(child),
                true,
                false,
                Runnable { openPublicBookGroup(child, audio) },
            )
        }
        val general: Boolean = !this.isPersonalMode
        val rows: MutableList<Shelf> =
            if (key == null) {
                (
                    if (links.isEmpty()) {
                        books.rows(
                            audio,
                            general,
                        )
                    } else {
                        mutableListOf<Shelf>()
                    }
                )
            } else {
                books.groupRows(key, general)
            }
        if (!rows.isEmpty()) views.personal(body, rows, 3)
        push(page)
    }

    fun publicBooks(): PublicBookShowcase = checkNotNull(catalog?.publicBooks)

    fun discoveryRows(service: Int): List<Shelf> = catalog!!.discoveryRows(service)

    fun audiobookRows(): List<Shelf> = catalog!!.audiobookRows().orEmpty().filterNotNull()

    fun sessionPreferences(name: String): SharedPreferences = session.preferences(name)

    fun smartDownloadsEnabled(): Boolean = smartDownloads!!.enabled()

    fun setSmartDownloads(enabled: Boolean) {
        smartDownloads!!.setEnabled(enabled)
        if (enabled && playingContainer != null && "station" == playingContainer!!.type && media!!.isPlaying()) {
            smartDownloads!!.enqueue(media!!.current(), false)
        }
    }

    private fun autoDownloadNetworkAvailable(): Boolean {
        val manager: ConnectivityManager? = getSystemService<ConnectivityManager?>(ConnectivityManager::class.java)
        if (manager == null) return false
        val network: Network? = manager.getActiveNetwork()
        if (network == null) return false
        val capabilities: NetworkCapabilities? = manager.getNetworkCapabilities(network)
        return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (
                !manager.isActiveNetworkMetered() ||
                    manager.getRestrictBackgroundStatus() != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
            )
    }

    private fun restoreChromeItem() {
        val stored: String = preferences.getString("last_player", "")!!
        var selected: Catalog.Item? = null
        if (!referenceState() && !stored.isEmpty()) {
            try {
                selected = Catalog.Item.fromJson(JSONObject(stored))
                val savedStation: String = preferences.getString("last_player_station", "")!!
                if (!savedStation.isEmpty()) playingContainer = Catalog.Item.fromJson(JSONObject(savedStation))
            } catch (ignored: JSONException) {
                // Ignore an invalid route left by an older prototype.
            }
        }
        if (referenceState()) {
            selected =
                Catalog.Item(
                    "my-vibe-t942505",
                    "track",
                    "Heaven or Las Vegas",
                    "Cocteau Twins",
                    "",
                    "",
                    "",
                    "https://www.deezer.com/track/942505",
                )
        }
        if (selected != null && ("track" == selected.type || "audiobook" == selected.type)) {
            media!!.restorePaused(
                selected,
            )
        }
    }

    fun chromeMusic(): Catalog.Item? {
        val item: Catalog.Item? = media!!.current()
        if (item != null && "audiobook" == item.type) return media!!.audiobookEdition()
        return if (item != null && "track" == item.type) item else null
    }

    fun chromeMusicPlaying(): Boolean = chromeMusic() != null && media!!.isPlaying()

    private fun portraitPhone(): Boolean {
        val configuration: Configuration = getResources().getConfiguration()
        return configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
            configuration.smallestScreenWidthDp < 600
    }

    private fun referenceTop(systemTop: Int): Int = if (portraitPhone()) max(systemTop, dp(62f)) else systemTop

    private fun referenceBottom(systemBottom: Int): Int = if (portraitPhone()) max(systemBottom, dp(34f)) else systemBottom

    private fun updateInsets(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ) {
        val root: View = chrome!!.getParent() as View
        root.setPadding(left, 0, right, 0)
        safeBottom = bottom
        safeTop = top
        if (currentView is ServiceView) extendServiceBackdrop(currentView)
        if (currentView is SearchView) (currentView as SearchView).setStatusInset(top)
        if (currentView is ProfileView) (currentView as ProfileView).setTopInset(top)
        toolbarFade!!.height(top + dp(56f))
        chrome!!.setSafeBottom(bottom)
        val toolbarFrame: FrameLayout.LayoutParams = toolbar!!.getLayoutParams() as FrameLayout.LayoutParams
        if (toolbarFrame.topMargin != top) {
            toolbarFrame.topMargin = top
            toolbar!!.setLayoutParams(toolbarFrame)
        }
        movieBar!!.setPadding(dp(24f), dp(12f), dp(24f), max(dp(24f), bottom))
        val fade: ViewGroup.LayoutParams = movieBarFade!!.getLayoutParams()
        val height: Int = dp((52 + 12 + ChromeFade.BOTTOM_TAIL_DP).toFloat()) + max(dp(24f), bottom)
        if (fade.height != height) {
            fade.height = height
            movieBarFade!!.setLayoutParams(fade)
        }
    }

    fun showTab(index: Int) {
        if (index < 0 || index >= TABS.size) return
        hideKeyboard()
        if (tab == index && currentView != null) {
            if (!backStack.isEmpty()) {
                val root: View? = backStack.peekLast()
                backStack.clear()
                show((if (tab == 0 || (tab == 4 && collectionDirty)) tabView() else root)!!)
            }
            scrollToTop(currentView)
            return
        }
        tab = index
        val state: TabState = destinations[tab]
        backStack = state.stack
        var next: View? = state.current
        if (next == null || (tab == 4 && backStack.isEmpty() && collectionDirty)) {
            next = tabView()
        } else if (collectionDirty && next is CollectionPage) {
            val oldY: Int = next.getScrollY()
            val refreshed: View = collectionSectionView(next.getTag(R.id.collection_route) as String?, tab != 4)
            refreshed.post(Runnable { refreshed.scrollTo(0, oldY) })
            next = refreshed
        }
        if (tab == 0 && homeDirty && next is HomeView && backStack.isEmpty() && state.current != null) {
            val refreshed: View = tabView()
            (refreshed as HomeView).restorePositionFrom(next)
            next = refreshed
        }
        show(next)
        loadTabFeed(tab)
    }

    private fun scrollToTop(view: View?): Boolean {
        if (view is ScrollView) {
            view.smoothScrollTo(0, 0)
            return true
        }
        if (view is ViewGroup) {
            val group: ViewGroup = view
            for (i: Int in 0 until group.getChildCount()) {
                if (scrollToTop(group.getChildAt(i))) return true
            }
        }
        return false
    }

    fun open(item: Catalog.Item?) {
        if (item == null) return
        hideKeyboard()
        showDetail(item)
    }

    fun openRecent(item: Catalog.Item) {
        if (publicBooks().contains(item)) {
            showDetail(item)
            return
        }
        if ("book" == item.type) {
            read(item)
        } else if ("station" == item.type) {
            playStation(item)
        } else if ("audiobook" == item.type) {
            val work: Catalog.Item = BookVersions.printEdition(catalog, item)
            playBookAudio(work, BookVersions.availableAudio(catalog, work, item), item)
        } else if (isPlayable(item)) {
            play(item, mutableListOf<Catalog.Item>())
        } else {
            open(item)
        }
    }

    fun read(item: Catalog.Item) {
        openReader(item, null)
    }

    fun playBookAudio(
        book: Catalog.Item,
        edition: BookVersions.Audio,
    ) {
        val print: Catalog.Item = BookVersions.printEdition(catalog, book)
        val selected: Catalog.Item =
            if (edition.album != null && !BookVersions.usesExample(edition, print)) edition.album else book
        playBookAudio(print, edition, selected)
    }

    fun playBookAudio(
        book: Catalog.Item,
        edition: BookVersions.Audio,
        selected: Catalog.Item,
    ) {
        if (publicBooks().contains(selected)) {
            showDetail(selected)
            return
        }
        val print: Catalog.Item = BookVersions.printEdition(catalog, book)
        val display: Catalog.Item = BookVersions.displayedEdition(selected, print)
        var queue: MutableList<Catalog.Item> = BookVersions.playbackChapters(edition, display, print)
        if (queue.isEmpty() && !usesPersonalCatalog()) {
            queue =
                BookVersions.playbackChapters(BookVersions.availableAudio(catalog, print, print), display, print)
        }
        if (queue.isEmpty()) {
            message("Аудиозапись недоступна")
            return
        }
        for (i: Int in queue.indices) queue.set(i, library!!.playable(queue.get(i)))
        artistPlayRequest++
        lastRecordedPlayback = ""
        playingContainer = display
        media!!.playBookQueue(queue, display, print, selected)
        chrome!!.setMusicExpanded(true)
        media!!.showPlayer()
    }

    fun readBookTool(
        item: Catalog.Item,
        search: Boolean,
    ) {
        openReader(
            BookVersions.printEdition(catalog, item),
            if (search) ReaderScreen.Tool.SEARCH else ReaderScreen.Tool.CONTENTS,
        )
    }

    private fun openReader(
        item: Catalog.Item,
        tool: ReaderScreen.Tool?,
    ) {
        if (publicBooks().contains(item)) {
            showDetail(item)
            return
        }
        val reader: SharedPreferences = sessionPreferences("reader")
        val position: String = "position:" + item.key()
        if (!reader.contains(position) && bookFraction(item) > 0) {
            reader.edit().putInt(position, Math.round(bookFraction(item) * 1000).toInt()).apply()
        }
        library!!.record(item)
        refreshHome()
        readerItem = item
        readerDialog =
            ReaderScreen.show(
                this,
                catalog,
                item,
                artwork,
                Predicate(::isSaved),
                Consumer { item: Catalog.Item? -> this.toggleSaved(item) },
                media,
                tool,
            )
    }

    fun downloadedBookText(book: Catalog.Item): String = library!!.downloadedBookText(book)

    fun showKinopoiskRatings() {
        push(KinopoiskRatingsView(this, library!!, network))
    }

    fun chooseKinopoiskProfile(configure: Runnable?) {
        kinoImport!!.chooseProfile(configure)
    }

    fun chooseKinopoiskFile() {
        kinoImport!!.choose()
    }

    fun importedRating(item: Catalog.Item?): Int = library!!.importedRating(item)

    override fun onActivityResult(
        request: Int,
        result: Int,
        data: Intent?,
    ) {
        super.onActivityResult(request, result, data)
        if (request == KinopoiskImportFlow.PICK) kinoImport!!.result(result, data)
    }

    fun isSaved(item: Catalog.Item?): Boolean = library!!.isSaved(item)

    fun toggleSaved(item: Catalog.Item?): Boolean {
        val saved: Boolean = library!!.toggleSaved(item)
        if (this.isPersonalMode && currentView is HomeView) (currentView as HomeView).updatePersonalFavorites()
        if (saved) smartDownloads!!.enqueue(item, true)
        collectionDirty = true
        homeDirty = true
        if (saved) chrome!!.showPeek(item)
        onPlaybackChanged()
        return saved
    }

    fun art(
        item: Catalog.Item?,
        radiusDp: Float,
    ): View {
        var icon: String = ""
        if (item != null) {
            when (item.type) {
                "ott-title", "ott-channel", "ott-showcase", "ott-collection", "video", "movie", "series", "episode" -> {
                    icon =
                        "iconTrailerOutline"
                }

                "book" -> {
                    icon = "iconBook"
                }

                "person", "artist" -> {
                    icon = "iconArtist"
                }

                "playlist" -> {
                    icon = "iconList"
                }

                "album", "track" -> {
                    icon = "iconAlbum"
                }
            }
        }
        return itemArtwork(item, IosAssets.artworkKey(item), radiusDp, icon)
    }

    private fun itemArtwork(
        item: Catalog.Item?,
        key: String,
        radius: Float,
        placeholder: String,
    ): View {
        var key: String = key
        if (usesPersonalCatalog()) {
            val packaged: String =
                if (item == null || !item.image.startsWith("asset:")) key else item.image.substring(6)
            val monogram: String =
                if (item != null && "artist" == item.type && !placeholder.isEmpty()) item.title else ""
            return makeArtwork(packaged, if (item == null) "" else item.image, radius, placeholder, "", "", monogram)
        }
        val artist: String =
            if (item != null && "artist" == item.type && item.id.matches("dz-[0-9]+".toRegex())) item.id else ""
        var url: String =
            if (item == null) {
                ""
            } else if (BookEditionArt.published(item.url)) {
                item.url
            } else {
                item.image
            }
        if (!artist.isEmpty() && url.isEmpty()) {
            url =
                "https://api.deezer.com/artist/" + artist.substring(3) + "/image?size=big"
        }
        var release: String = ""
        if (!artist.isEmpty() && key.isEmpty()) {
            val album: Catalog.Item? = releaseArtwork(item!!.title)
            if (album != null) {
                key = IosAssets.artworkKey(album)
                if (album.image.startsWith("https://")) release = album.image
            }
            if (release.isEmpty() && "Energy 52".equals(item.title, ignoreCase = true)) {
                release =
                    "https://lastfm-img.freetls.fastly.net/i/u/300x300/200000bfe7cca05511fa107d8b679db7.png"
            }
        }
        val monogram: String = if (item != null && "artist" == item.type && !placeholder.isEmpty()) item.title else ""
        return makeArtwork(key, url, radius, placeholder, artist, release, monogram)
    }

    private fun releaseArtwork(artist: String): Catalog.Item? {
        val live: MutableList<Catalog.Item>? = feeds.get(1)
        if (releaseArtwork == null || indexedMusicFeed !== live) {
            indexedMusicFeed = live
            releaseArtwork = HashMap<String?, Catalog.Item?>()
            for (source: MutableList<Catalog.Item>? in Arrays.asList<MutableList<Catalog.Item>?>(
                catalog!!.local(),
                live,
            )) {
                if (source == null) continue
                for (album: Catalog.Item in source) {
                    if (!("album" == album.type) || album.subtitle.isEmpty()) continue
                    val band: String = album.subtitle.lowercase()
                    if (!IosAssets.artworkKey(album).isEmpty()) {
                        releaseArtwork!!.put(band, album)
                    } else if (album.image.startsWith("https://")) {
                        releaseArtwork!!.putIfAbsent(band, album)
                    }
                }
            }
        }
        return releaseArtwork!!.get(artist.lowercase())
    }

    fun profileAvatar(radius: Float): View {
        if (!this.isDemoMode && !usesPersonalCatalog()) return exactArtwork("avatarProfile", radius)
        val initial: TextView = label("П", max(12f, radius * .78f), Color.WHITE, true)
        initial.setGravity(Gravity.CENTER)
        initial.setIncludeFontPadding(false)
        initial.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        val background: GradientDrawable =
            GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(-0x71a03c, -0xbaca99),
            )
        background.setShape(GradientDrawable.OVAL)
        initial.setBackground(background)
        return initial
    }

    fun loadRemoteArtwork(
        url: String?,
        image: ImageView?,
    ) {
        artwork.load(url, image)
    }

    fun prepareLocalArtwork(work: Runnable?) {
        artwork.prepareLocal(work)
    }

    fun searchArtwork(
        item: Catalog.Item,
        asset: String,
        radius: Float,
    ): View {
        val cover: View = if (item.isCinema) moviePoster(item, radius) else itemArtwork(item, asset, radius, "")
        cover.setBackground(shape(SearchEntity.FILL_NINE, radius))
        return cover
    }

    fun moviePoster(
        item: Catalog.Item,
        radius: Float,
    ): View {
        val canonical: String = canonicalMovieId(item)
        val resolved: String =
            if (canonical.isEmpty()) {
                ""
            } else {
                "https://st.kp.yandex.net/images/film_iphone/iphone360_" +
                    canonical.substring(
                        3,
                    ) + ".jpg"
            }
        val cover: ImageView =
            makeArtwork(bundledMoviePoster(item, canonical), "", radius, "iconTrailerOutline") as ImageView
        if (cover is BundledArtworkView) {
            cover.onArtworkReady(
                BundledArtworkView.Listener { art: Drawable?, symbol: Drawable?, width: Int, height: Int ->
                    if (art != null && art.getIntrinsicHeight() > art.getIntrinsicWidth()) {
                        cover.setImageDrawable(art)
                        return@Listener
                    }
                    cover.setImageDrawable(
                        if (symbol != null) {
                            symbol
                        } else {
                            IosAssets.image(
                                this,
                                "iconTrailerOutline",
                                dp(28f),
                            )
                        },
                    )
                    cover.setScaleType(ImageView.ScaleType.CENTER_INSIDE)
                    var remote: String = item.image
                    if (!remote.startsWith("https://") || remote == item.cinemaBackdrop) remote = ""
                    artwork.loadPoster(remote, resolved, cover)
                },
            )
        }
        return cover
    }

    private fun canonicalMovieId(item: Catalog.Item): String {
        var id: String = KinopoiskFilms.id(item)
        if (id.isEmpty()) id = KinopoiskFilms.id(item.linkedFilmUrl())
        return if (id.isEmpty() && item.isOtt) knownOttFilm(item) else id
    }

    @JvmOverloads
    fun bundledMoviePoster(
        item: Catalog.Item?,
        canonicalId: String = canonicalMovieId(item!!),
    ): String {
        var key: String = IosAssets.filmPosterKey(this, canonicalId)
        if (!key.isEmpty()) return key
        key = IosAssets.artworkKey(item)
        return if (key.startsWith("recentStill")) "" else key
    }

    private var knownOttFilms: MutableMap<String?, String>? = null

    private fun knownOttFilm(item: Catalog.Item): String {
        if (knownOttFilms == null) {
            knownOttFilms = HashMap<String?, String>()
            val facts: JSONObject = FilmFacts.index(this)
            val keys: MutableIterator<String> = facts.keys()
            while (keys.hasNext()) {
                val id: String = keys.next()
                val film: JSONObject? = facts.optJSONObject(id)
                if (film == null || !id.matches("kp-[0-9]+".toRegex())) continue
                val title: String = Catalog.normalize(film.optString("title"))
                val year: String = film.optString("year")
                if (title.isEmpty() || year.isEmpty()) continue
                knownOttFilms!!.merge(title + "|" + year, id) { first: String?, second: String? -> "" }
            }
        }
        var year: String = item.filmFact("year")
        if (year.isEmpty() && item.subtitle.matches("(?:18|19|20)[0-9]{2}".toRegex())) year = item.subtitle
        return knownOttFilms!!.getOrDefault(Catalog.normalize(item.title) + "|" + year, "")
    }

    fun exactArtwork(
        key: String,
        radiusDp: Float,
    ): View = makeArtwork(key, "", radiusDp, "")

    private fun makeArtwork(
        key: String,
        url: String,
        radiusDp: Float,
        placeholderIcon: String,
        artist: String = "",
        release: String? = "",
        monogram: String = "",
    ): View {
        val view: BundledArtworkView = artwork.bundledView(this, key, if (monogram.isEmpty()) placeholderIcon else "")
        view.setScaleType(ImageView.ScaleType.CENTER_CROP)
        view.setBackground(shape(PANEL, radiusDp))
        view.setClipToOutline(true)
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        if (!artist.isEmpty()) view.setTag(R.id.artist_portrait_source, artist)
        if (!monogram.isEmpty() && key.isEmpty()) view.setImageDrawable(ArtistMonogram(this, monogram))
        if (key.isEmpty() && url.isEmpty() && placeholderIcon.isEmpty()) return view
        view.onArtworkReady(
            BundledArtworkView.Listener { bundled: Drawable?, symbol: Drawable?, width: Int, height: Int ->
                if (bundled != null) {
                    view.setImageDrawable(bundled)
                    if (BookEditionArt.published(url) && bundled is BitmapDrawable) {
                        val edition: Bitmap = bundled.getBitmap()
                        view.setTag(R.id.minimum_cover_pixels, min(edition.getWidth(), edition.getHeight()))
                    }
                    // Small archived covers and same-title film stills give immediate offline artwork.
                    // The catalog can replace them with a full-resolution poster when connected.
                    if (key.startsWith("collection") || BookEditionArt.published(url) ||
                        (!artist.isEmpty() && !("artistAquariumPortrait" == key)) ||
                        "mockChipMovieStill" == key || "recentStill2000461" == key
                    ) {
                        if (artist.isEmpty()) {
                            artwork.load(url, view)
                        } else {
                            artwork.loadPortrait(url, view, artist, release)
                        }
                    }
                } else {
                    if (!monogram.isEmpty()) {
                        if (!(view.getDrawable() is ArtistMonogram)) view.setImageDrawable(ArtistMonogram(this, monogram))
                    } else if (symbol != null) {
                        symbol.mutate().setTint(-0x74766e)
                        val side: Int = min(dp(32f), min(width, height) / 2)
                        val placeholder: LayerDrawable =
                            LayerDrawable(
                                arrayOf<Drawable>(ColorDrawable(Color.TRANSPARENT), symbol),
                            )
                        placeholder.setLayerSize(0, width, height)
                        placeholder.setLayerSize(1, side, side)
                        placeholder.setLayerGravity(1, Gravity.CENTER)
                        view.setImageDrawable(placeholder)
                    }
                    if (artist.isEmpty()) {
                        artwork.load(url, view)
                    } else {
                        artwork.loadPortrait(url, view, artist, release)
                    }
                }
            },
        )
        return view
    }

    private fun hasCollectionCover(view: View?): Boolean = view is CollectionPage && view.hasHero()

    private fun detailAtPhysicalTop(view: View?): Boolean = view != null && view.getTag() is Catalog.Item

    fun overlayRoot(): FrameLayout? = chrome!!.getParent() as FrameLayout?

    fun frostOverlay(
        target: View?,
        radiusDp: Float,
        tint: Int,
        stroke: Int,
    ) {
        screen!!.glass(target, radiusDp, tint, stroke)
    }

    fun entitySafeTop(): Int = safeTop

    private fun extendServiceBackdrop(view: View?) {
        val extend: Boolean = view is ServiceView && view.drawsPromoUnderStatusBar()
        screen!!.setClipChildren(!extend)
        val content: ViewGroup = screen!!.getParent() as ViewGroup
        content.setClipToPadding(!extend)
        content.setClipChildren(!extend)
        if (!extend) return
        // Keep the screen's layout origin at the safe area for hit targets and chrome.
        // Only the service drawing surface grows upward behind Android's transparent status bar.
        val frame: FrameLayout.LayoutParams = view.getLayoutParams() as FrameLayout.LayoutParams
        if (frame.topMargin != -safeTop) {
            frame.topMargin = -safeTop
            view.setLayoutParams(frame)
        }
        view.setStatusInset(safeTop)
    }

    private fun show(view: View) {
        if (currentView !== view) artistPlayRequest++
        if (currentView !== view && currentView is CollectionView) (currentView as CollectionView).leave()
        screen!!.removeAllViews()
        if (view.getParent() is ViewGroup) (view.getParent() as ViewGroup).removeView(view)
        val centered: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(
                min(dp(CONTENT_LIMIT_DP.toFloat()), getResources().getDisplayMetrics().widthPixels),
                -1,
                Gravity.CENTER_HORIZONTAL,
            )
        // MATCH_PARENT lets system bar and display cutout insets win in landscape.
        if (getResources().getConfiguration().screenWidthDp <= CONTENT_LIMIT_DP) centered.width = -1
        val top: Boolean = backStack.isEmpty()
        val route: Any? = view.getTag()
        val search: Boolean = "Поиск" == route || "История поиска" == route
        val settingsPage: Boolean = view.getId() == R.id.settings_page
        val profile: Boolean = view is ProfileView
        val detail: Catalog.Item? = if (route is Catalog.Item) route else null
        val film: Boolean = view is MovieDetailView
        if (!top && route is String && !search && !settingsPage && !hasCollectionCover(view) && !("Профиль" == route)) {
            centered.topMargin = dp(56f)
        }
        screen!!.addView(view, centered)
        extendServiceBackdrop(view)
        val content: View = screen!!.getParent() as View
        content.setPadding(
            0,
            if (detail == null && !(view is ProfileView) && !(view is SearchView) && !hasCollectionCover(view)) safeTop else 0,
            0,
            content.getPaddingBottom(),
        )
        if (view is SearchView) view.setStatusInset(safeTop)
        if (view is ProfileView) view.setTopInset(safeTop)
        toolbarFade!!.bind(view)
        currentView = view
        destinations[tab].current = view
        chrome!!.setVisibility(if (search || profile || film) View.GONE else View.VISIBLE)
        movieBar!!.setVisibility(if (film) View.VISIBLE else View.GONE)
        movieBarFade!!.setVisibility(movieBar!!.getVisibility())
        movieBarFade!!.bind(if (film) view else null)
        if (!film) movieBar!!.removeAllViews()
        if (film) {
            renderMovieBar(detail!!)
            screen!!.bindGlassIn(movieBar)
        }
        chrome!!.setTab(tab)
        renderToolbar(top || search || settingsPage || "Профиль" == route)
        if (Build.VERSION.SDK_INT >= 33) updateBackCallback(!top || tab != 0 || session.isTemporaryStandardProfile())
    }

    fun push(view: View) {
        if (currentView != null) {
            if (backStack.size == 6) {
                // Keep the tab root and discard the least recent detail when nesting is deep.
                val tabRoot: View = backStack.removeLast()
                backStack.removeLast()
                backStack.addLast(tabRoot)
            }
            backStack.push(currentView)
        }
        show(view)
    }

    @TargetApi(33)
    private fun updateBackCallback(intercept: Boolean) {
        if (intercept && backCallback == null) {
            backCallback = OnBackInvokedCallback { goBack() }
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                backCallback!!,
            )
        } else if (!intercept && backCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback!!)
            backCallback = null
        }
    }

    @SuppressLint("GestureBackNavigation") // Legacy devices. API 33+ uses the platform dispatcher.
    override fun onBackPressed() {
        if (backStack.isEmpty() && tab == 0 && !session.isTemporaryStandardProfile()) {
            super.onBackPressed()
        } else {
            goBack()
        }
    }

    private fun goBack() {
        if (backStack.isEmpty()) {
            if (tab == 0 && session.isTemporaryStandardProfile()) {
                finishAndRemoveTask()
            } else {
                showTab(0)
            }
            return
        }
        hideKeyboard()
        var previous: View = backStack.pop()
        if (backStack.isEmpty() && ((tab == 4 && collectionDirty) || (tab == 0 && homeDirty))) {
            val refreshed: View = tabView()
            if (refreshed is HomeView && previous is HomeView) {
                refreshed.restorePositionFrom(previous)
            }
            previous = refreshed
        } else if (collectionDirty && previous.getTag(R.id.collection_route) is String) {
            val offset: Int = previous.getScrollY()
            val list: View = collectionSectionView(previous.getTag(R.id.collection_route) as String?, tab != 4)
            list.post(Runnable { list.scrollTo(0, offset) })
            previous = list
        }
        show(previous)
    }

    private fun renderToolbar(hidden: Boolean) {
        toolbar!!.removeAllViews()
        toolbar!!.setVisibility(if (hidden) View.GONE else View.VISIBLE)
        toolbarFade!!.setVisibility(if (hidden) View.GONE else View.VISIBLE)
        if (hidden) return
        toolbar!!.setGravity(Gravity.CENTER_VERTICAL)
        val entity: Boolean = detailAtPhysicalTop(currentView)
        toolbar!!.setBackgroundColor(Color.TRANSPARENT)
        val frame: FrameLayout.LayoutParams = toolbar!!.getLayoutParams() as FrameLayout.LayoutParams
        frame.height = dp(56f)
        frame.width = min(getResources().getDisplayMetrics().widthPixels, dp(CONTENT_LIMIT_DP.toFloat()))
        frame.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        toolbar!!.setLayoutParams(frame)
        if (entity) {
            val item: Catalog.Item =
                (
                    if (currentView is BookDetailView) {
                        (currentView as BookDetailView).currentEdition()
                    } else {
                        currentView?.tag as Catalog.Item?
                    }
                )!!
            EntityHeaderView.bindToolbar(
                this,
                toolbar,
                currentView as ScrollView?,
                item,
                detailButton("", "iconDropleft", "Назад", 40, false, Runnable { this.goBack() }),
                detailButton("", "iconShare", "Поделиться", 40, false, Runnable { share(item) }),
                detailButton("", "iconCross", "Закрыть", 40, false, Runnable { this.goBack() }),
            )
            if (currentView is BookDetailView) {
                addDetailControl(toolbar!!, favoriteControl(item, "", 40), 40, 4)
                addDetailControl(
                    toolbar!!,
                    detailButton(
                        "",
                        "iconShare",
                        "Поделиться",
                        40,
                        false,
                        Runnable { share(item) },
                    ),
                    40,
                    4,
                )
                addDetailControl(
                    toolbar!!,
                    detailButton(
                        "",
                        "iconMore",
                        "Ещё",
                        40,
                        false,
                        Runnable { showItemMenu(item) },
                    ),
                    40,
                    4,
                )
            }
            screen!!.bindGlassIn(toolbar)
            return
        }
        val back: FrameLayout = IosShelfUi(this).backButton(Runnable { this.goBack() })
        toolbar!!.addView(back, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        screen!!.bindGlassIn(toolbar)
        if (currentView!!.getTag() is String && !("Профиль" == currentView!!.getTag())) {
            val heading: TextView = label(currentView!!.getTag() as String?, 18f, INK, true)
            heading.setSingleLine(true)
            heading.setEllipsize(TextUtils.TruncateAt.END)
            val fill: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            fill.leftMargin = dp(12f)
            toolbar!!.addView(heading, fill)
            if (hasCollectionCover(currentView)) {
                val sheet: ScrollView = currentView as ScrollView
                val updateTitle: Runnable =
                    Runnable {
                        heading.setAlpha(
                            max(
                                0f,
                                min(
                                    1f,
                                    (sheet.getScrollY() - sheet.getWidth() + dp(101f)) / dp(90f).toFloat(),
                                ),
                            ),
                        )
                    }
                sheet.setOnScrollChangeListener(
                    View.OnScrollChangeListener {
                        v: View?,
                        x: Int,
                        y: Int,
                        oldX: Int,
                        oldY: Int,
                        ->
                        updateTitle.run()
                    },
                )
                sheet.post(updateTitle)
            }
        }
    }

    private fun tabView(): View {
        val mixed: MutableList<Catalog.Item>? = mergedItems(catalog!!.local(), feeds.get(tab))
        when (tab) {
            0 -> {
                homeDirty = false
                return HomeView.create(this, mixed, library!!.recent())
            }

            4 -> {
                return collectionView()
            }

            else -> {
                val service: ServiceView =
                    ServiceView.create(
                        this,
                        tab,
                        mixed,
                        library!!.recent(),
                        Consumer { item: Catalog.Item? -> this.openRecent(item!!) },
                        Runnable { this.showHomeProfile() },
                    )
                service.updateOnline(feeds.getOrDefault(tab, mutableListOf<Catalog.Item>()))
                service.updatePlayback(media!!.current(), media!!.isPlaying())
                return service
            }
        }
    }

    private fun loadTabFeed(index: Int) {
        if (usesPersonalCatalog()) return
        if (this.isDemoMode) {
            if (index == 4 || getSystemService<ConnectivityManager?>(ConnectivityManager::class.java).getActiveNetwork() == null) return
            if (index == 0) {
                for (service: Int in 1..3) refreshDiscovery(service)
            } else {
                refreshDiscovery(index)
            }
            return
        }
        if (referenceCapture || index == 4 || requestedFeeds[index]) return
        val keys: Keys = checkNotNull(catalog?.keys)
        if (index != 1 && keys.kinopoisk.isEmpty() && keys.kinopoiskUnofficial.isEmpty() && keys.googleBooks.isEmpty()) return
        if (getSystemService<ConnectivityManager?>(ConnectivityManager::class.java).getActiveNetwork() == null) return
        requestedFeeds[index] = true
        network.submit(
            Runnable {
                val online: MutableList<Catalog.Item> = catalog!!.liveFeed(index)
                runOnUiThread(
                    Runnable {
                        if (isDestroyed() || online.isEmpty()) return@Runnable
                        feeds.put(index, online)
                        val state: TabState = destinations[index]
                        val root: View? = if (state.stack.isEmpty()) state.current else state.stack.peekLast()
                        if (root is ServiceView) {
                            root.updateOnline(online)
                        } else if (index == tab && state.stack.isEmpty() && root is HomeView) {
                            val refreshed: View = tabView()
                            (refreshed as HomeView).restorePositionFrom(root)
                            show(refreshed)
                        }
                        if (index == 3) refreshHome()
                    },
                )
            },
        )
    }

    private fun refreshDiscovery(service: Int) {
        val now: Long = SystemClock.elapsedRealtime()
        if (requestedFeeds[service] || now < discoveryRetryAfter[service]) return
        requestedFeeds[service] = true
        discoveryRetryAfter[service] = now + 120000
        val generation: Int = feedGeneration
        network.execute(
            Runnable {
                val updated = catalog!!.refreshDiscovery(service) ?: mutableListOf()
                runOnUiThread(
                    Runnable {
                        if (isDestroyed() || isFinishing() || switchingMode || generation != feedGeneration) return@Runnable
                        requestedFeeds[service] = false
                        if (updated.isEmpty()) return@Runnable
                        feeds.put(service, updated)
                        val state: TabState = destinations[service]
                        val root: View? = if (state.stack.isEmpty()) state.current else state.stack.peekLast()
                        if (root is ServiceView) root.updateOnline(updated)
                        if (currentView is SearchView) (currentView as SearchView).refreshDiscovery()
                        refreshHome()
                    },
                )
            },
        )
    }

    private val collectionUi = ShelfState()

    private fun collectionView(): View {
        collectionDirty = false
        if (collectionShelf > 1) collectionShelf = 0
        var items: MutableList<Catalog.Item> = collectionShelfItems(collectionShelf)
        val started: MutableList<Catalog.Item> = ArrayList<Catalog.Item>()
        if (collectionShelf == 0) {
            val reader: SharedPreferences = sessionPreferences("reader")
            for (book: Catalog.Item in library!!.startedItems(true)) {
                if (isBookFinished(book)) continue
                if (reader.contains("position:" + book.key())) {
                    started.add(book)
                } else if (items.stream().noneMatch { item: Catalog.Item? -> item!!.key() == book.key() }) {
                    items.add(book)
                }
            }
            for (film: Catalog.Item in library!!.startedItems(false)) {
                if (movieFraction(film) < 1) started.add(film)
            }
            // A finished book can be the only entry in a user's book collection.
            if (items.stream().noneMatch { item: Catalog.Item? ->
                    CollectionView.Section.BOOKS == CollectionView.Section.forItem(item)
                } &&
                started.stream().noneMatch { item: Catalog.Item? ->
                    CollectionView.Section.BOOKS == CollectionView.Section.forItem(item)
                }
            ) {
                started.addAll(library!!.finishedBooks(!this.isDemoMode))
                for (book: Catalog.Item in library!!.startedItems(true)) if (finishedWholeText(book)) started.add(book)
            }
        }
        if (collectionShelf == 0) items = library!!.collectionFavorites(started, items)
        return CollectionView(
            this,
            collectionShelf,
            items,
            ownPlaylists(),
            preferences,
            collectionUi,
            object : CollectionView.Actions {
                override fun selectShelf(selected: Int) {
                    collectionShelf = selected
                    show(collectionView())
                }

                override fun openSection(kind: String?) {
                    push(collectionSectionView(kind, false))
                }

                override fun openProfile() {
                    showHomeProfile()
                }

                override fun play(
                    item: Catalog.Item,
                    queue: MutableList<Catalog.Item>,
                ) {
                    playSearchResult(item, queue)
                }

                override fun itemMenu(item: Catalog.Item) {
                    collectionMenu(item, collectionShelf, Runnable { show(collectionView()) })
                }

                override fun downloaded(item: Catalog.Item): Boolean =
                    library!!.isDownloaded(item) || (
                        referenceState() && IosReferenceData.isDownload(item) &&
                            !collectionUi.hiddenDemoDownloads.contains(item.key())
                    )
            },
        )
    }

    private fun collectionShelfItems(shelf: Int): MutableList<Catalog.Item> {
        if (shelf == 1) {
            val downloads: MutableList<Catalog.Item> = library!!.downloaded()
            return if (referenceState()) {
                IosReferenceData.downloads(
                    catalog!!.local(),
                    downloads,
                    collectionUi.hiddenDemoDownloads,
                )
            } else {
                downloads
            }
        }
        val favorites: MutableList<Catalog.Item> = library!!.saved()
        return if (referenceState()) IosReferenceData.favorites(catalog!!.local(), favorites) else favorites
    }

    private fun ownPlaylists(): MutableList<Catalog.Item> {
        val own: MutableList<Catalog.Item> = ArrayList<Catalog.Item>()
        for (item: Catalog.Item in if (this.isDemoMode) mutableListOf<Catalog.Item>() else catalog!!.local()) {
            if ("playlist" == item.type && item.id.startsWith("own-")) own.add(item)
        }
        return own
    }

    private fun collectionSectionView(
        kind: String?,
        openedFromHome: Boolean,
    ): View {
        val shelf: Int = if (openedFromHome) 0 else collectionShelf
        return CollectionPage(this, catalog, library, kind, shelf, collectionShelfItems(shelf), ownPlaylists())
    }

    fun openCollectionRoute(
        kind: String?,
        replace: Boolean,
    ) {
        val page: View = collectionSectionView(kind, tab != 4)
        if (replace) {
            show(page)
        } else {
            push(page)
        }
    }

    fun openCollectionItem(item: Catalog.Item) {
        val book: Boolean = CollectionView.Section.forItem(item) == CollectionView.Section.BOOKS
        val resume: Boolean = if (book) !isBookFinished(item) else isVideo(item) && movieFraction(item) < 1
        if (resume) {
            for (started: Catalog.Item in library!!.startedItems(book)) {
                if (started.key() == item.key()) {
                    if ("audiobook" == item.type) {
                        playBookAudio(item, BookVersions.availableAudio(catalog, item, item))
                    } else {
                        openRecent(item)
                    }
                    return
                }
            }
        }
        open(item)
    }

    fun bookFraction(book: Catalog.Item): Double {
        var sample: Double = 0.0
        if (!this.isDemoMode && !usesPersonalCatalog()) {
            if ("gb-wuiaEAAAQBAJ" == book.id) sample = .35
            if ("gb-8pCRDwAAQBAJ" == book.id) sample = .12
        }
        val permille: Int = sessionPreferences("reader").getInt("position:" + book.key(), (sample * 1000).toInt())
        return max(0, min(1000, permille)) / 1000.0
    }

    fun movieFraction(item: Catalog.Item): Double {
        val positions: SharedPreferences = sessionPreferences("media_positions")
        val duration: Int = positions.getInt("duration:" + item.key(), 0)
        if (duration > 0) return max(0.0, min(1.0, positions.getInt(item.key(), 0) / duration.toDouble()))
        return if (item.duration > 0) min(1.0, item.position / item.duration.toDouble()) else 0.0
    }

    fun finishedWholeText(book: Catalog.Item): Boolean =
        bookFraction(book) >= 1 && !sessionPreferences("reader").getBoolean("partial:" + book.key(), false)

    fun isBookFinished(book: Catalog.Item): Boolean {
        if (finishedWholeText(book)) return true
        for (entry: Catalog.Item in library!!.finishedBooks(!this.isDemoMode)) {
            if (entry.key() == book.key()) return true
        }
        return false
    }

    fun setBookFinished(
        book: Catalog.Item,
        done: Boolean,
    ) {
        library!!.setBookFinished(book, done, !this.isDemoMode)
        if (!done && bookFraction(book) >= 1) {
            sessionPreferences("reader").edit().putInt("position:" + book.key(), 0).apply()
        }
        collectionReadingChanged()
    }

    fun collectionReadingChanged() {
        collectionDirty = true
        if (currentView is CollectionPage) {
            val scrollY: Int = currentView!!.getScrollY()
            val page: View = collectionSectionView(currentView!!.getTag(R.id.collection_route) as String?, tab != 4)
            show(page)
            page.post(Runnable { page.scrollTo(0, scrollY) })
        } else if (currentView is CollectionView) {
            show(collectionView())
        }
    }

    fun downloadCollectionTracks(tracks: MutableList<Catalog.Item>) {
        if (tracks.isEmpty()) return
        val remove: Boolean = tracks.all { library!!.isDownloaded(it) }
        network.execute(
            Runnable {
                var count: Int = 0
                for (track: Catalog.Item in tracks) {
                    if (isDestroyed() || switchingMode) return@Runnable
                    try {
                        if (remove) {
                            library!!.removeDownload(track)
                        } else if (!library!!.isDownloaded(track)) {
                            val source: Catalog.Item? =
                                if (library!!.canDownload(track)) track else track.withMedia(catalog!!.preview(track))
                            if (!library!!.canDownload(source)) continue
                            library!!.download(source)
                        }
                        count++
                    } catch (ignored: IOException) {
                        // Other available songs can still be saved.
                    }
                }
                val completed: Int = count
                runOnUiThread(
                    Runnable {
                        if (isDestroyed() || switchingMode) return@Runnable
                        collectionDirty = true
                        if (currentView is CollectionPage) (currentView as CollectionPage).refreshTrackActions()
                        message(
                            if (remove) {
                                "Удалено из скачанного: " + completed
                            } else {
                                "Доступно офлайн: " + completed + " из " +
                                    tracks.size
                            },
                        )
                    },
                )
            },
        )
    }

    fun collectionMenu(
        item: Catalog.Item,
        shelf: Int,
        refresh: Runnable,
    ) {
        itemSheet(item, shelf, getWindow(), refresh).show()
    }

    @JvmOverloads
    fun showItemMenu(
        item: Catalog.Item,
        source: Window? = getWindow(),
    ) {
        itemSheet(
            item,
            -1,
            source,
            Runnable {
                if (detailAtPhysicalTop(currentView)) renderToolbar(false)
            },
        ).show(source)
    }

    private fun itemSheet(
        item: Catalog.Item,
        shelf: Int,
        source: Window?,
        refresh: Runnable,
    ): ActionSheet {
        val sheet: ActionSheet = ActionSheet(this)
        val downloaded: Boolean = library!!.isDownloaded(item)
        val seeded: Boolean =
            shelf == 1 && referenceState() && IosReferenceData.isDownload(item) &&
                !collectionUi.hiddenDemoDownloads.contains(item.key())
        val saved: Boolean = isSaved(item)
        val favorite: Runnable =
            Runnable {
                toggleSaved(item)
                refresh.run()
            }
        val share: ActionSheet.Entry =
            ActionSheet.Entry("iconShare", "Поделиться", Runnable { ShareCardDialog.show(this, item, source) })
        val about: ActionSheet.Entry =
            ActionSheet.Entry(
                if (isVideo(item)) "iconTrailerOutline" else "iconBook",
                if (isVideo(item)) (if ("series" == item.type) "О сериале" else "О фильме") else "О книге",
                Runnable { openFromSheet(item) },
            )
        val downloadText: String =
            if (seeded || downloaded) {
                "Удалить из загрузок"
            } else {
                if ("book" == item.type && !OpenMedia.hasBook(item)) {
                    "Скачать фрагмент"
                } else {
                    "Скачать"
                }
            }
        val file: ActionSheet.Entry =
            ActionSheet.Entry(
                if (seeded || downloaded) "iconDelete" else "iconDownload",
                downloadText,
                Runnable {
                    if (seeded && !downloaded) {
                        collectionUi.hiddenDemoDownloads.add(item.key())
                        refresh.run()
                    } else if (downloaded || library!!.canDownload(item)) {
                        download(item, null, refresh)
                    } else {
                        message("Файл для загрузки недоступен")
                    }
                },
            )
        val remove: ActionSheet.Entry? = if (saved) ActionSheet.Entry("iconDelete", "Удалить", favorite) else null
        if ("book" == item.type || "audiobook" == item.type) {
            val finished: Boolean = isBookFinished(item)
            sheet
                .group(
                    about,
                    share,
                    file,
                    ActionSheet.Entry("iconList", "Оглавление", Runnable { readBookTool(item, false) }),
                    ActionSheet.Entry("iconSearch", "Поиск по книге", Runnable { readBookTool(item, true) }),
                    ActionSheet.Entry(
                        if (finished) "iconDone" else "iconComplain",
                        if (finished) "Вернуть в чтение" else "Уже прочитано",
                        Runnable {
                            setBookFinished(item, !finished)
                            refresh.run()
                        },
                    ),
                ).group(remove)
        } else if (isVideo(item)) {
            sheet.group(about, file).group(if (shelf == 1) null else remove)
        } else {
            val like: ActionSheet.Entry =
                ActionSheet.Entry(
                    if (saved) "iconDone" else "iconAdd",
                    "Нравится",
                    if (saved) ACCENT else INK,
                    favorite,
                )
            val next: ActionSheet.Entry =
                ActionSheet.Entry(
                    "iconNextInQueue",
                    "Играть следующим",
                    Runnable {
                        if ("track" == item.type) {
                            media!!.enqueueNext(item)
                        } else {
                            network.execute(
                                Runnable {
                                    val tracks: MutableList<Catalog.Item> = playableItems(catalog!!.children(item).orEmpty())
                                    runOnUiThread(
                                        Runnable {
                                            if (isDestroyed() || switchingMode) return@Runnable
                                            if (tracks.isEmpty()) {
                                                message("У подборки нет доступных записей")
                                            } else {
                                                media!!.enqueueNext(tracks)
                                            }
                                        },
                                    )
                                },
                            )
                        }
                    },
                )
            sheet.entity(item).wave(
                item,
                Runnable {
                    if ("artist" == item.type) {
                        playArtistMix(item)
                    } else {
                        playStation(item)
                    }
                },
            )
            if ("track" == item.type) {
                var artist: Catalog.Item? = null
                var album: Catalog.Item? = null
                for (entry: Catalog.Item in catalog!!.local()) {
                    if ("artist" == entry.type && entry.title.equals(item.subtitle, ignoreCase = true)) artist = entry
                    if ("album" == entry.type && !item.relatedId.isEmpty() &&
                        (entry.id == item.relatedId || entry.id == "dz-" + item.relatedId)
                    ) {
                        album =
                            entry
                    }
                }
                if (artist == null && !item.artistId.isEmpty() && !item.subtitle.isEmpty()) {
                    val id: String = item.artistId.replaceFirst("^dz-".toRegex(), "")
                    artist =
                        Catalog.Item(
                            "dz-" + id,
                            "artist",
                            item.subtitle,
                            "",
                            "",
                            item.artistImage,
                            "",
                            "https://www.deezer.com/artist/" + id,
                        )
                }
                val credit: Catalog.Item? = artist
                val release: Catalog.Item? = album
                sheet
                    .group(
                        like,
                        ActionSheet.Entry("iconAdd", "Добавить в плейлист", Runnable { pickPlaylist(item) }),
                        file,
                        next,
                        share,
                        if (credit == null) {
                            null
                        } else {
                            ActionSheet.Entry(
                                "iconArtist",
                                "Посмотреть исполнителя",
                                Runnable { openFromSheet(credit) },
                            )
                        },
                        if (release == null) {
                            null
                        } else {
                            ActionSheet.Entry(
                                "iconAlbum",
                                "Посмотреть альбом",
                                Runnable { openFromSheet(release) },
                            )
                        },
                        ActionSheet.Entry("iconCircleInfo", "О треке", Runnable { openFromSheet(item) }),
                    ).group(
                        ActionSheet.Entry(
                            "iconLoveNo",
                            "Не рекомендовать",
                            Runnable {
                                val prefs: SharedPreferences = sessionPreferences("yaps.home")
                                val dismissed: MutableSet<String?> =
                                    HashSet<String?>(prefs.getStringSet("dismissed", mutableSetOf<String?>()))
                                dismissed.add(item.key())
                                prefs.edit().putStringSet("dismissed", dismissed).apply()
                                refreshHome()
                            },
                        ),
                    )
            } else if ("artist" == item.type) {
                sheet.group(like, if (shelf == 1) file else null, share)
            } else if (item.id.startsWith("own-")) {
                sheet.group(next, if (shelf == 1) file else null, share, remove)
            } else {
                sheet.group(like, next, if (shelf == 1) file else null, share)
            }
        }
        return sheet
    }

    private fun openFromSheet(item: Catalog.Item) {
        media!!.dismissPlayer()
        if (readerDialog != null && readerDialog!!.isShowing()) readerDialog!!.dismiss()
        if (currentView!!.getTag() is Catalog.Item && (currentView!!.getTag() as Catalog.Item).key() == item.key()) return
        open(item)
    }

    private fun pickPlaylist(track: Catalog.Item) {
        val choices: MutableList<ActionSheet.Entry?> = ArrayList<ActionSheet.Entry?>()
        for (playlist: Catalog.Item in ownPlaylists()) {
            choices.add(
                ActionSheet.Entry(
                    "iconAlbum",
                    playlist.title,
                    Runnable {
                        message(
                            if (catalog!!.addPlaylistTrack(
                                    playlist,
                                    track,
                                )
                            ) {
                                "Добавлено в плейлист"
                            } else {
                                "Трек уже в плейлисте"
                            },
                        )
                    },
                ),
            )
        }
        choices.add(
            ActionSheet.Entry(
                "iconAdd",
                "Создать плейлист",
                Runnable {
                    val name: EditText = input("Название плейлиста", false)
                    AlertDialog
                        .Builder(this)
                        .setTitle("Новый плейлист")
                        .setView(name)
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton(
                            "Создать",
                            DialogInterface.OnClickListener { d: DialogInterface?, w: Int ->
                                val title: String = name.getText().toString().trim { it <= ' ' }
                                if (title.isEmpty()) return@OnClickListener
                                val made: Catalog.Item =
                                    Catalog.Item(
                                        "own-" + UUID.randomUUID(),
                                        "playlist",
                                        title,
                                        "",
                                        "",
                                        track.image,
                                        "",
                                        "",
                                    )
                                catalog!!.addPlaylistTrack(made, track)
                                toggleSaved(made)
                            },
                        ).show()
                },
            ),
        )
        ActionSheet(this).group(*choices.toTypedArray<ActionSheet.Entry?>()).show()
    }

    fun searchArtists(): MutableList<Catalog.Item> {
        val musicians: MutableList<Catalog.Item> = ArrayList<Catalog.Item>()
        for (item: Catalog.Item in mergedItems(catalog!!.local(), feeds.get(1))!!) {
            if ("artist" == item.type) musicians.add(item)
            if (musicians.size >= SearchRecents.PREVIEW_LIMIT) break
        }
        return musicians
    }

    private fun showSearch() {
        chrome!!.beginSearch()
        val page: SearchView =
            SearchView(
                this,
                catalog,
                searchRecents,
                searchNetwork,
                currentView,
                if (tab == 1) 1 else 0,
                Runnable { this.goBack() },
                BiConsumer { item, results -> playSearchResult(item, results) },
            )
        push(page)
        page.focusQuery()
    }

    fun playSearchResult(
        item: Catalog.Item,
        results: List<Catalog.Item>,
    ) {
        hideKeyboard()
        val current: Catalog.Item? = media!!.current()
        if ("track" == item.type && current != null && current.key() == item.key()) {
            media!!.toggle()
            return
        }
        if (!isPlayable(item)) {
            open(item)
            return
        }
        val tracks: MutableList<Catalog.Item> = ArrayList<Catalog.Item>()
        for (candidate: Catalog.Item in results) {
            if ("track" == candidate.type && isPlayable(candidate)) tracks.add(candidate)
        }
        if (tracks.size > 1) {
            playChild(null, item, tracks)
        } else {
            play(item, mutableListOf<Catalog.Item>())
        }
    }

    fun cinemaAvailabilityChanged() {
        if (!isDestroyed() && currentView is SearchView) (currentView as SearchView).refreshCinemaRows()
    }

    fun openSearchTrack(
        track: Catalog.Item,
        results: MutableList<Catalog.Item>,
    ) {
        hideKeyboard()
        val album: Catalog.Item? = catalog!!.albumForTrack(track)
        if (album != null) {
            showDetail(album, null, AlbumTrackFocus(track))
            return
        }
        // Some older saved Deezer hits lack their album. Resolve that exact recording.
        if (track.id.matches("track-[0-9]+".toRegex())) {
            val origin: View? = currentView
            val request: Int = ++artistPlayRequest
            network.submit(
                Runnable {
                    val full: Catalog.Item = catalog!!.details(track)
                    val release: Catalog.Item? = catalog!!.albumForTrack(full)
                    runOnUiThread(
                        Runnable {
                            if (isDestroyed() || request != artistPlayRequest || currentView !== origin) return@Runnable
                            if (release != null) {
                                showDetail(release, null, AlbumTrackFocus(full))
                            } else {
                                playSearchResult(track, results)
                            }
                        },
                    )
                },
            )
        } else {
            playSearchResult(track, results)
        }
    }

    private fun showDetail(item: Catalog.Item) {
        showDetail(item, null)
    }

    fun showDetail(
        item: Catalog.Item,
        creditedFilm: Catalog.Item?,
    ) {
        showDetail(item, creditedFilm, null)
    }

    private fun showDetail(
        item: Catalog.Item,
        creditedFilm: Catalog.Item?,
        focus: AlbumTrackFocus?,
    ) {
        if (publicBooks().contains(item) && !("book" == item.type) && !("audiobook" == item.type)) {
            push(PublicBookDetail.create(this, item, publicBooks().edition(item)))
            return
        }
        if ("book" == item.type || "audiobook" == item.type) {
            push(BookDetailView.create(this, catalog, network, library!!.playable(item)))
            return
        }
        if (isVideo(item) && (!item.isOtt || "ott-title" == item.type)) {
            push(MovieDetailView(this, catalog, network, item))
            return
        }
        val page: LinearLayout = column()
        val view: ScrollView = scroll(page)
        page.setPadding(0, 0, 0, chromeClearance() + dp(48f))
        view.setVerticalScrollBarEnabled(false)
        view.setTag(item)
        if (usesPersonalCatalog()) {
            val members: MutableList<Catalog.Item> = (catalog!!.bundledChildren(item) ?: mutableListOf())
            renderDetail(page, item, if (focus == null) members else focus.includeTrack(members), focus)
            push(view)
            return
        }
        val downloaded: MutableList<Catalog.Item> = library!!.downloadedMembers(item)
        val cachedTracks: MutableList<Catalog.Item>? =
            if (downloaded.isEmpty()) catalog!!.cachedDetailList(item, true) else downloaded
        val bundled: MutableList<Catalog.Item> =
            if (cachedTracks != null && !cachedTracks.isEmpty()) cachedTracks else (catalog!!.bundledChildren(item) ?: mutableListOf())
        val trackList: Boolean = "album" == item.type || "artist" == item.type || "playlist" == item.type
        val online: Boolean =
            getSystemService<ConnectivityManager?>(ConnectivityManager::class.java).getActiveNetwork() != null
        val fetchTracks: Boolean = online && cachedTracks == null && Catalog.requestsTracks(item)
        val emptyTracks: String = "Треков пока нет"
        val unavailableTracks: String = "Не удалось загрузить треки"
        val tracks: DetailLoadSlot = DetailLoadSlot(this, DetailLoadSlot.Shape.TRACKS, "Загрузка треков")
        val initial: List<Catalog.Item> = if (focus == null) bundled else focus.includeTrack(bundled)
        renderDetail(page, item, initial, focus)
        val content: LinearLayout = page.getChildAt(1) as LinearLayout
        if (initial.isEmpty() && trackList) {
            if (fetchTracks) {
                tracks.pending(content)
            } else {
                tracks.finish(
                    content,
                    DetailLoadSlot.Result(initial, !online && cachedTracks == null && Catalog.requestsTracks(item)),
                    emptyTracks,
                    unavailableTracks,
                )
            }
        }

        val relatedArea: LinearLayout = column()
        page.addView(relatedArea)
        val person: Boolean = "person" == item.type
        val filmPerson: Boolean = creditedFilm != null || EntityHeaderView.isFilmPerson(item)
        if (!filmPerson) relatedArea.setPadding(dp(16f), 0, dp(16f), 0)
        val relatedSlot: DetailLoadSlot = DetailLoadSlot(this, DetailLoadSlot.Shape.SHELF, "Загрузка подборки")
        val cachedRelated: MutableList<Catalog.Item>? = catalog!!.cachedDetailList(item, false)
        val fetchRelated: Boolean = cachedRelated == null && (person || "album" == item.type || "artist" == item.type)
        if (cachedRelated != null) {
            DetailSections(this).related(relatedArea, item, cachedRelated)
        } else if (filmPerson || (online && (person || Catalog.requestsMusicShelves(item)))) {
            relatedSlot.pending(relatedArea)
        }
        push(view)

        network.submit(
            Runnable {
                val full: Catalog.Item = if (online) catalog!!.details(item) else item
                val result: DetailLoadSlot.Result =
                    if (fetchTracks) {
                        fetch(DetailLoadSlot.Fetch { catalog!!.loadChildren(full, bundled) ?: bundled }, bundled)
                    } else {
                        DetailLoadSlot.Result(bundled, !online && cachedTracks == null && Catalog.requestsTracks(item))
                    }
                runOnUiThread(
                    Runnable {
                        if (isDestroyed()) return@Runnable
                        view.setTag(full)
                        val changed: Boolean = !sameContent(item, full) || !(result.items == bundled)
                        if (changed) {
                            renderDetail(
                                page,
                                full,
                                if (focus == null) result.items else focus.includeTrack(result.items),
                                focus,
                            )
                            page.addView(relatedArea)
                            if (currentView === view) renderToolbar(false)
                        }
                        if ((fetchTracks || changed) && trackList) {
                            val target: LinearLayout = page.getChildAt(1) as LinearLayout
                            tracks.finish(
                                target,
                                if (focus == null) {
                                    result
                                } else {
                                    DetailLoadSlot.Result(focus.includeTrack(result.items), result.failed)
                                },
                                emptyTracks,
                                unavailableTracks,
                            )
                        }
                    },
                )
                if (!fetchRelated) return@Runnable
                val related: DetailLoadSlot.Result =
                    if (online) {
                        fetch(DetailLoadSlot.Fetch { catalog!!.loadRelated(full) }, mutableListOf<Catalog.Item>())
                    } else {
                        DetailLoadSlot.Result(mutableListOf<Catalog.Item>(), true)
                    }
                val entries: MutableList<Catalog.Item> = ArrayList<Catalog.Item>(related.items)
                if (filmPerson) {
                    for (movie: Catalog.Item in FilmFacts.filmography(this, full, creditedFilm, catalog!!.local())) {
                        if (entries
                                .stream()
                                .noneMatch { entry: Catalog.Item? -> entry!!.key() == movie.key() }
                        ) {
                            entries.add(movie)
                        }
                    }
                    entries.removeIf { entry: Catalog.Item? -> !isVideo(entry!!) }
                }
                runOnUiThread(
                    Runnable {
                        if (isDestroyed()) return@Runnable
                        relatedSlot.finish(
                            relatedArea,
                            DetailLoadSlot.Result(entries, related.failed),
                            if (filmPerson) "Фильмов не нашлось" else null,
                            if (person) "Не удалось загрузить работы" else null,
                        )
                        if (filmPerson) {
                            val ui: IosShelfUi = IosShelfUi(this)
                            for (movie in entries) {
                                CatalogResultRow.append(
                                    this,
                                    ui,
                                    relatedArea,
                                    movie,
                                    2,
                                    Runnable { open(movie) },
                                )
                            }
                        } else if (!entries.isEmpty()) {
                            DetailSections(this).related(relatedArea, full, entries)
                        }
                    },
                )
            },
        )
    }

    private fun renderDetail(
        page: LinearLayout,
        item: Catalog.Item,
        children: List<Catalog.Item>,
        focus: AlbumTrackFocus?,
    ) {
        page.removeAllViews()
        page.addView(EntityHeaderView.create(this, item), LinearLayout.LayoutParams(-1, -2))
        val content: LinearLayout = column()
        content.setPadding(dp(16f), 0, dp(16f), 0)
        page.addView(content, LinearLayout.LayoutParams(-1, -2))
        val personalTv: Boolean = usesPersonalCatalog() && item.isOtt
        if (personalTv) {
            val actions: LinearLayout = row()
            actions.setId(R.id.detail_actions)
            actions.setGravity(Gravity.CENTER_VERTICAL)
            content.addView(actions, LinearLayout.LayoutParams(-1, dp(56f)))
            if (isPlayable(item)) {
                val watch: View =
                    detailButton(
                        "Смотреть",
                        "iconPlay",
                        "Смотреть",
                        48,
                        true,
                        Runnable { play(item, mutableListOf<Catalog.Item>()) },
                    )
                watch.setId(R.id.movie_preview)
                actions.addView(watch, LinearLayout.LayoutParams(-2, dp(48f)))
            } else if (isKinopoiskSource(item.url)) {
                val link: View =
                    detailButton(
                        "Открыть на Кинопоиске",
                        "iconPlay",
                        "Открыть на Кинопоиске",
                        48,
                        true,
                        Runnable { openSource(item.url) },
                    )
                actions.addView(link, LinearLayout.LayoutParams(-2, dp(48f)))
            }
            actions.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            addDetailControl(actions, favoriteControl(item, "", 40), 40, 0)
            if (library!!.canDownload(item) || library!!.isDownloaded(item)) {
                addDetailControl(
                    actions,
                    downloadControl(item, 40),
                    40,
                    6,
                )
            }
        } else if (!("person" == item.type)) {
            val controls: LinearLayout = row()
            controls.setId(R.id.detail_actions)
            controls.setGravity(Gravity.CENTER_VERTICAL)
            val controlFrame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, dp(40f))
            controlFrame.topMargin = dp(12f)
            controlFrame.bottomMargin = dp(24f)
            content.addView(controls, controlFrame)
            if (isPlayable(item) || !playableItems(children).isEmpty()) {
                controls.addView(
                    detailButton(
                        "Слушать",
                        "iconPlay",
                        "Слушать",
                        40,
                        true,
                        Runnable { play(item, children) },
                    ),
                    LinearLayout.LayoutParams(-2, dp(40f)),
                )
            }
            controls.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            addDetailControl(controls, favoriteControl(item, "", 40), 40, 0)
            if (library!!.canDownload(item) || library!!.isDownloaded(item)) {
                addDetailControl(controls, downloadControl(item, 40), 40, 6)
            }
            addDetailControl(
                controls,
                detailButton(
                    "",
                    "iconShare",
                    "Поделиться",
                    40,
                    false,
                    Runnable { share(item) },
                ),
                40,
                6,
            )
        }
        if (personalTv && !item.linkedFilmUrl().isEmpty()) {
            val facts: FilmFacts = FilmFacts(item, null, JSONObject(), mutableListOf<Catalog.Item>())
            val details: MutableList<String?> = ArrayList<String?>()
            details.add(if (item.linkedFilmUrl().contains("/series/")) "Сериал" else "Фильм")
            for (fact: MutableMap.MutableEntry<String?, String?> in facts.rows.entries) {
                details.add(fact.key + " · " + fact.value)
            }
            body(content, details.joinToString("\n"))
        }
        if (!item.description.isEmpty()) body(content, item.description)
        if (!children.isEmpty()) {
            val numbered: Boolean = item.type == "album" || item.type == "audiobook"
            if (!numbered) {
                section(
                    content,
                    if (personalTv) {
                        "В подборке"
                    } else if (item.type == "artist") {
                        "Популярные треки"
                    } else {
                        "Треки"
                    },
                )
            }
            val sections: DetailSections = DetailSections(this)
            for (i: Int in children.indices) {
                val child: Catalog.Item = children.get(i)
                val target: View = if (numbered) sections.trackRow(child, i + 1) else itemRow(child)
                target.setOnClickListener(
                    View.OnClickListener { v: View? ->
                        if (isPlayable(child)) {
                            playChild(item, child, children)
                        } else {
                            open(child)
                        }
                    },
                )
                content.addView(target)
                if (focus != null && focus.track.key() == child.key()) {
                    focus.bind((page.getParent() as ScrollView?)!!, target, i)
                }
            }
        }
    }

    fun detailButton(
        title: String,
        icon: String?,
        action: String?,
        height: Int,
        accent: Boolean,
        callback: Runnable,
    ): View {
        val button: LinearLayout = row()
        button.setGravity(Gravity.CENTER)
        val iconSize: Int =
            if (height <= 32) {
                16
            } else if (height == 40) {
                20
            } else {
                24
            }
        if (!title.isEmpty()) {
            val iconInset: Int =
                if (height <= 32) {
                    10
                } else if (height == 52) {
                    22
                } else if (height == 48) {
                    20
                } else {
                    16
                }
            val textInset: Int =
                if (height <= 32) {
                    14
                } else if (height == 52) {
                    26
                } else if (height == 48) {
                    24
                } else {
                    20
                }
            button.setPaddingRelative(dp(iconInset.toFloat()), 0, dp(textInset.toFloat()), 0)
        }
        button.setBackground(
            if (accent) {
                IosAccentDrawable(this)
            } else {
                Glass(this, height / 2f, .08f, .67f)
            },
        )
        val glyph: ImageView = ImageView(this)
        glyph.setScaleType(ImageView.ScaleType.FIT_CENTER)
        IosAssets.apply(glyph, icon)
        glyph.setColorFilter(INK)
        glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        button.addView(glyph, LinearLayout.LayoutParams(dp(iconSize.toFloat()), dp(iconSize.toFloat())))
        if (!title.isEmpty()) {
            val text: TextView = label(title, 15f, INK, true)
            text.setSingleLine(true)
            text.setEllipsize(TextUtils.TruncateAt.END)
            val frame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, -2)
            frame.leftMargin = dp((if (height == 40) 6 else 8).toFloat())
            button.addView(text, frame)
        }
        button.setContentDescription(action)
        button.setOnClickListener(
            View.OnClickListener { v: View? ->
                v!!.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                callback.run()
            },
        )
        return button
    }

    fun bookEditionChanged(page: BookDetailView?) {
        if (currentView === page) renderToolbar(false)
    }

    fun favoriteControl(
        item: Catalog.Item,
        visible: String,
        height: Int,
    ): View {
        val selected: Boolean = isSaved(item)
        val label: String =
            if (selected) "Убрать из Моего" else (if (visible.isEmpty()) "Сохранить" else visible)
        val button: LinearLayout =
            detailButton(
                visible,
                favoriteIcon(item, selected),
                label,
                height,
                false,
                Runnable {},
            ) as LinearLayout
        button.setId(R.id.save_button)
        button.setSelected(selected)
        button.setOnClickListener(
            View.OnClickListener { v: View? ->
                val saved: Boolean = toggleSaved(item)
                button.setSelected(saved)
                IosAssets.transitionIcon(button.getChildAt(0) as ImageView, favoriteIcon(item, saved))
                button.setContentDescription(if (saved) "Убрать из Моего" else (if (visible.isEmpty()) "Сохранить" else visible))
            },
        )
        return button
    }

    private fun favoriteIcon(
        item: Catalog.Item,
        saved: Boolean,
    ): String {
        if ("book" == item.type || "audiobook" == item.type) return if (saved) "iconDone" else "iconAdd"
        if (isVideo(item)) return if (saved) "iconBookmarkFilled" else "iconBookmark"
        return if (saved) "iconLiked" else "iconLove"
    }

    fun downloadControl(
        item: Catalog.Item,
        height: Int,
    ): View {
        val button: LinearLayout =
            detailButton(
                "",
                "iconDownload",
                downloadLabel(item),
                height,
                false,
                Runnable {},
            ) as LinearLayout
        (button.getChildAt(0) as ImageView).setColorFilter(if (library!!.isDownloaded(item)) ACCENT else INK)
        button.setOnClickListener(View.OnClickListener { v: View? -> download(item, button) })
        return button
    }

    fun addDetailControl(
        row: LinearLayout,
        control: View?,
        size: Int,
        left: Int,
    ) {
        val frame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(dp(size.toFloat()), dp(size.toFloat()))
        frame.leftMargin = dp(left.toFloat())
        row.addView(control, frame)
    }

    fun lastViewedEpisode(series: Catalog.Item): Catalog.Item? {
        if (!("series" == series.type)) return null
        val episodePrefix: String = series.id + "-s"
        for (recent: Catalog.Item in library!!.recent()) {
            if ("episode" == recent.type && recent.id.startsWith(episodePrefix)) return recent
        }
        return null
    }

    fun updateMovieActions(view: MovieDetailView) {
        if (currentView !== view) return
        renderMovieBar((view.getTag() as org.vibeorg.yaps.Catalog.Item?)!!)
        renderToolbar(false)
    }

    private fun renderMovieBar(item: Catalog.Item) {
        movieBar!!.removeAllViews()
        val preview: Catalog.Item =
            if (currentView is MovieDetailView) (currentView as MovieDetailView).previewItem() else item
        val action: String = OpenMedia.videoActionLabel(preview)
        val watch: LinearLayout =
            detailButton(
                "Смотреть",
                "iconPlay",
                action,
                52,
                true,
                Runnable {
                    if (currentView is MovieDetailView) (currentView as MovieDetailView).watch()
                },
            ) as LinearLayout
        watch.setId(R.id.movie_preview)
        var later: View = favoriteControl(item, "Позже", 52)
        val downloadable: Boolean = library!!.canDownload(preview) || library!!.isDownloaded(preview)
        val unbounded: Int = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        watch.measure(unbounded, unbounded)
        later.measure(unbounded, unbounded)
        val available: Int =
            (
                if (movieBar!!.getWidth() == 0) {
                    getResources().getDisplayMetrics().widthPixels
                } else {
                    movieBar!!.getWidth()
                }
            ) - movieBar!!.getPaddingLeft() - movieBar!!.getPaddingRight()
        val needed: Int = (
            watch.getMeasuredWidth() + later.getMeasuredWidth() + dp(8f) +
                (if (downloadable) dp(60f) else 0)
        )
        val compact: Boolean = needed > available
        if (compact) later = favoriteControl(item, "", 52)
        movieBar!!.addView(watch, LinearLayout.LayoutParams(0, dp(52f), 1f))
        val laterFrame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(if (compact) dp(52f) else -2, dp(52f))
        laterFrame.leftMargin = dp(8f)
        movieBar!!.addView(later, laterFrame)
        if (downloadable) addDetailControl(movieBar!!, downloadControl(preview, 52), 52, 8)
    }

    fun addRating(
        page: LinearLayout,
        item: Catalog.Item,
    ) {
        section(page, "Уже смотрели? Как вам?")
        val row: LinearLayout = row()
        val ratingFrame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, dp(92f))
        ratingFrame.topMargin = dp(16f)
        ratingFrame.bottomMargin = dp(24f)
        page.addView(row, ratingFrame)
        val draw: Runnable =
            object : Runnable {
                override fun run() {
                    row.removeAllViews()
                    val rating: Int = preferences.getInt("rating:" + item.key(), -1)
                    for (i: Int in RATING_LABELS.indices) {
                        val option: Int = i
                        val button: LinearLayout = column()
                        button.setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                        val icon: FrameLayout = FrameLayout(this@MainActivity)
                        icon.setBackground(if (i == rating) shape(INK, 26f) else Glass(this@MainActivity, 26f, .08f, .67f))
                        val emoji: ImageView = ImageView(this@MainActivity)
                        IosAssets.apply(emoji, RATING_IMAGES[i])
                        icon.addView(emoji, FrameLayout.LayoutParams(dp(24f), dp(24f), Gravity.CENTER))
                        button.addView(icon, LinearLayout.LayoutParams(dp(52f), dp(52f)))
                        val label: TextView = label(RATING_LABELS[i], 13f, INK, true)
                        val labelFrame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, -2)
                        labelFrame.topMargin = dp(8f)
                        button.addView(label, labelFrame)
                        button.setSelected(i == rating)
                        button.setContentDescription(RATING_LABELS[i])
                        button.setOnClickListener(
                            View.OnClickListener { v: View? ->
                                rate(item, if (rating == option) -1 else option)
                                v!!.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                run()
                            },
                        )
                        row.addView(button, LinearLayout.LayoutParams(0, -1, 1f))
                    }
                }
            }
        draw.run()
    }

    private fun rate(
        item: Catalog.Item,
        rating: Int,
    ) {
        val entries: MutableList<Catalog.Item> = ratedItems()
        entries.removeIf { entry: Catalog.Item? -> entry!!.key() == item.key() }
        if (rating >= 0) entries.add(0, item)
        val array: JSONArray = JSONArray()
        for (entry: Catalog.Item in entries.subList(0, min(entries.size, 150))) {
            array.put(entry.toJson())
        }
        preferences
            .edit()
            .putInt("rating:" + item.key(), rating)
            .putString("rated", array.toString())
            .apply()
        collectionDirty = true
    }

    private fun ratedItems(): MutableList<Catalog.Item> {
        val items: MutableList<Catalog.Item> = ArrayList<Catalog.Item>()
        try {
            val array: JSONArray = JSONArray(preferences.getString("rated", "[]"))
            for (i: Int in 0 until array.length()) {
                val entry: Catalog.Item = Catalog.Item.fromJson(array.getJSONObject(i))
                if (entry != null) items.add(entry)
            }
        } catch (ignored: JSONException) {
        }
        return items
    }

    private fun sameContent(
        before: Catalog.Item,
        after: Catalog.Item,
    ): Boolean = before.toJson().toString() == after.toJson().toString()

    private fun downloadLabel(item: Catalog.Item): String {
        if (library!!.isDownloaded(item)) return "Удалить загрузку"
        return if (isVideo(item)) "Скачать фрагмент" else "Скачать"
    }

    private fun download(
        item: Catalog.Item,
        target: View?,
        refresh: Runnable? = null,
    ) {
        val removing: Boolean = library!!.isDownloaded(item)
        if (target != null) {
            target.setEnabled(false)
            target.setContentDescription(if (removing) "Удаляем…" else "Скачиваем…")
        }
        network.submit(
            Runnable {
                var result: String?
                try {
                    if (removing) {
                        library!!.removeDownload(item)
                    } else {
                        library!!.download(item)
                    }
                    result = if (removing) "Загрузка удалена" else "Готово. Доступно офлайн."
                } catch (failure: IOException) {
                    result =
                        if (Library.isTrackGroup(item) && failure.message != null) {
                            failure.message
                        } else {
                            "Операция не завершилась. Проверьте подключение и свободное место."
                        }
                }
                val response: String? = result
                runOnUiThread(
                    Runnable {
                        if (isDestroyed()) return@Runnable
                        collectionDirty = true
                        if (target != null) {
                            target.setContentDescription(downloadLabel(item))
                            if (target is LinearLayout) {
                                val glyph: ImageView = target.getChildAt(0) as ImageView
                                glyph.setColorFilter(if (library!!.isDownloaded(item)) ACCENT else INK)
                            }
                            target.setEnabled(true)
                        } else if (refresh != null) {
                            refresh.run()
                        } else if (backStack.isEmpty() && tab == 4) {
                            show(tabView())
                        }
                        message(response)
                    },
                )
            },
        )
    }

    private fun playableItems(children: List<Catalog.Item>): MutableList<Catalog.Item> {
        val queue: MutableList<Catalog.Item> = ArrayList<Catalog.Item>()
        for (item: Catalog.Item in children) {
            if (isPlayable(item)) queue.add(library!!.playable(item))
        }
        return queue
    }

    fun isVideo(item: Catalog.Item): Boolean = item.isCinema

    fun isPlayable(item: Catalog.Item?): Boolean {
        if (item == null || catalog!!.publicBooks?.contains(item) == true) return false
        if (usesPersonalCatalog() && !OpenMedia.bundledVideoPreview(item)) return item.media.isNotEmpty() || library!!.isDownloaded(item)
        if (Library.isTrackGroup(item)) return false
        return isVideo(item) || !item.media.isEmpty() || library!!.isDownloaded(item) ||
            ("track" == item.type && (item.id.startsWith("recording-") || item.id.matches("(track-|my-vibe-t)[0-9]+".toRegex())))
    }

    fun play(
        item: Catalog.Item,
        children: List<Catalog.Item>,
    ) {
        if ("audiobook" == item.type) {
            openRecent(item)
            return
        }
        artistPlayRequest++
        if (isPlayable(item)) {
            if ("track" == item.type) chrome!!.setMusicExpanded(true)
            val playable: Catalog.Item = library!!.playable(item)
            if (toggleActiveAudio(playable)) return
            lastRecordedPlayback = ""
            playingContainer = null
            media!!.play(playable)
            if (isVideo(playable)) media!!.showPlayer()
        } else {
            val queue: MutableList<Catalog.Item> = playableItems(children)
            if (queue.isEmpty()) return
            playQueue(item, queue, 0)
        }
    }

    fun listeningHistory(): MutableList<Catalog.Item> = library!!.heard()

    fun loadRelatedMusicians(
        artist: Catalog.Item,
        ready: Consumer<MutableList<Catalog.Item>?>,
    ) {
        if (referenceCapture || getSystemService<ConnectivityManager?>(ConnectivityManager::class.java).getActiveNetwork() == null) return
        network.execute(
            Runnable {
                val entries: MutableList<Catalog.Item> = catalog!!.relatedMusicians(artist)
                if (entries.size >= 4) {
                    runOnUiThread(
                        Runnable {
                            if (!isDestroyed() && !switchingMode) ready.accept(entries)
                        },
                    )
                }
            },
        )
    }

    fun playArtistMix(artist: Catalog.Item) {
        if (playingContainer != null && playingContainer!!.key() == artist.key() && media!!.current() != null) {
            chrome!!.setMusicExpanded(true)
            media!!.toggle()
            return
        }
        val request: Int = ++artistPlayRequest
        val origin: View? = currentView
        val offline: MutableList<Catalog.Item> = ArrayList<Catalog.Item>()
        val artistTracks: MutableList<Catalog.Item> = ArrayList<Catalog.Item>(catalog!!.bundledChildren(artist))
        for (item: Catalog.Item in catalog!!.local()) {
            if (item.type == "track" && artist.title.equals(item.subtitle, ignoreCase = true)) artistTracks.add(item)
        }
        for (track: Catalog.Item in artistTracks) {
            val source: Catalog.Item = library!!.playable(track)
            if (source.media.startsWith("asset:///") || source.media.startsWith("file:")) offline.add(source)
        }
        if (!offline.isEmpty()) {
            playQueue(artist, offline, 0)
            return
        }
        for (track: Catalog.Item in catalog!!.local()) {
            if (track.type == "track" && track.media.startsWith("asset:///media/open/")) offline.add(track)
        }
        if (!offline.isEmpty()) Collections.rotate(offline, Math.floorMod(artist.id.hashCode(), offline.size))
        val fallback: Runnable =
            Runnable {
                if (isDestroyed() || switchingMode || request != artistPlayRequest || currentView !== origin) return@Runnable
                if (offline.isEmpty()) {
                    message("Нет доступных записей")
                    return@Runnable
                }
                message("Превью исполнителя недоступны. Играет офлайн-подборка")
                playQueue(artist, offline, 0)
            }
        val connectivity: ConnectivityManager? = getSystemService<ConnectivityManager?>(ConnectivityManager::class.java)
        val connection: NetworkCapabilities? =
            if (connectivity == null) {
                null
            } else {
                connectivity.getNetworkCapabilities(connectivity.getActiveNetwork())
            }
        if (connection == null) {
            fallback.run()
            return
        }
        // Captive portals and queued provider calls must not leave an explicit Play action waiting.
        origin!!.postDelayed(
            fallback,
            (if (connection.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 8000 else 2000).toLong(),
        )
        network.execute(
            Runnable {
                val queue: MutableList<Catalog.Item> = ArrayList<Catalog.Item>()
                for (track: Catalog.Item in catalog!!.children(artist).orEmpty()) {
                    val source: Catalog.Item = library!!.playable(track)
                    if (!source.media.isEmpty()) queue.add(source)
                }
                runOnUiThread(
                    Runnable {
                        if (isDestroyed() || switchingMode || request != artistPlayRequest || currentView !== origin) return@Runnable
                        origin.removeCallbacks(fallback)
                        if (queue.isEmpty()) {
                            fallback.run()
                        } else {
                            playQueue(artist, queue, 0)
                        }
                    },
                )
            },
        )
    }

    fun playChild(
        parent: Catalog.Item?,
        child: Catalog.Item,
        children: List<Catalog.Item>,
    ) {
        val queue: MutableList<Catalog.Item> = playableItems(children)
        for (i: Int in queue.indices) {
            if (child.key() == queue.get(i).key()) {
                playQueue(parent, queue, i)
                return
            }
        }
    }

    private fun playQueue(
        parent: Catalog.Item?,
        queue: MutableList<Catalog.Item>,
        index: Int,
    ) {
        artistPlayRequest++
        val item: Catalog.Item = queue.get(index)
        if ("track" == item.type) chrome!!.setMusicExpanded(true)
        if (media!!.matchesQueue(
                queue,
                index,
            ) && (
                if (parent == null) {
                    playingContainer == null
                } else {
                    playingContainer != null &&
                        parent.key() == playingContainer!!.key()
                }
            ) && toggleActiveAudio(item)
        ) {
            return
        }
        lastRecordedPlayback = ""
        playingContainer = parent
        media!!.playQueue(queue, index)
        if (isVideo(item)) media!!.showPlayer()
    }

    private fun toggleActiveAudio(item: Catalog.Item): Boolean {
        val current: Catalog.Item? = media!!.current()
        if (current == null || isVideo(item) || !(current.key() == item.key()) ||
            findViewById<View?>(R.id.mini_player) == null
        ) {
            return false
        }
        media!!.toggle()
        return true
    }

    /** Start with a playable file, then put freshly resolved tracks from this station next in line.  */
    fun playStation(station: Catalog.Item?) {
        if (station == null) return
        chrome!!.setMusicExpanded(true)
        if (playingContainer != null && playingContainer!!.key() == station.key() && media!!.current() != null) {
            media!!.toggle()
            return
        }
        val tracks: MutableList<Catalog.Item> = ArrayList<Catalog.Item>()
        var members: MutableList<Catalog.Item> = (catalog!!.bundledChildren(station) ?: mutableListOf())
        val genreStation: Boolean = WaveStation.isDefault(station)
        if (members.isEmpty() && genreStation && usesPersonalCatalog()) {
            members =
                (publicFallback().bundledChildren(station) ?: mutableListOf())
        }
        for (member: Catalog.Item in members) {
            val source: Catalog.Item = library!!.playable(member)
            if ("track" == source.type && (
                    source.media.startsWith("asset:") || source.media.startsWith("file:") ||
                        (this.isPersonalMode && source.media.startsWith("https://"))
                )
            ) {
                tracks.add(source)
            }
        }
        if (tracks.isEmpty() && (!usesPersonalCatalog() || genreStation)) {
            val fallback: MutableList<Catalog.Item> =
                if (usesPersonalCatalog()) publicFallback().local() else catalog!!.local()
            for (member: Catalog.Item in fallback) {
                if ("track" == member.type && member.media.startsWith("asset:///media/open/")) tracks.add(member)
            }
            if (!tracks.isEmpty()) Collections.rotate(tracks, Math.floorMod(station.id.hashCode(), tracks.size))
        }
        if (tracks.isEmpty()) {
            message("Нет доступных записей")
            return
        }
        ++artistPlayRequest
        val live: MutableList<Catalog.Item>? = stationTracks.get(station.key())
        if (live != null) tracks.addAll(0, live)
        playingContainer = station
        lastRecordedPlayback = ""
        media!!.playStationQueue(tracks)
        warmStation(station)
    }

    fun warmStation(station: Catalog.Item) {
        if (usesPersonalCatalog() && !station.id.startsWith("wave-playlist-")) return
        val key: String = station.key()
        if (stationTracks.containsKey(key) || fetchingStations.contains(key) || referenceCapture) return
        val url: Uri = Uri.parse(station.url)
        val segments: MutableList<String> = url.getPathSegments()
        if (segments.size < 2 || !("playlist" == segments.get(segments.size - 2))) return
        val id: String = segments.get(segments.size - 1)
        if (!id.matches("[0-9]+".toRegex()) || !("www.deezer.com" == url.getHost() || "deezer.com" == url.getHost())) return
        val connectivity: ConnectivityManager? = getSystemService<ConnectivityManager?>(ConnectivityManager::class.java)
        if (connectivity == null || connectivity.getActiveNetwork() == null) return
        fetchingStations.add(key)
        val playlist: Catalog.Item =
            Catalog.Item("playlist-" + id, "playlist", station.title, "", "", station.image, "", station.url)
        network.execute(
            Runnable {
                val previews: MutableList<Catalog.Item> = ArrayList<Catalog.Item>()
                for (entry: Catalog.Item in catalog!!.children(playlist).orEmpty()) {
                    if ("track" == entry.type && entry.media.startsWith("https:")) previews.add(entry)
                }
                runOnUiThread(
                    Runnable {
                        fetchingStations.remove(key)
                        if (isDestroyed() || switchingMode || previews.isEmpty()) return@Runnable
                        stationTracks.put(key, previews)
                        if (playingContainer != null && key == playingContainer!!.key()) media!!.addStationPreviews(previews)
                    },
                )
            },
        )
    }

    fun openPersonalArtist(track: Catalog.Item?) {
        if (!this.isPersonalMode || track == null) return
        val artist: Catalog.Item? = catalog!!.personal!!.index().get("artist:" + track.artistId)
        if (artist != null) open(artist)
    }

    fun isCurrentStation(item: Catalog.Item?): Boolean =
        item != null && playingContainer != null && playingContainer!!.key() == item.key() && media!!.current() != null

    fun isStationPlaying(item: Catalog.Item): Boolean =
        playingContainer != null && playingContainer!!.key() == item.key() && media!!.isPlaying()

    fun toggleChromeSaved(displayed: Catalog.Item) {
        if (media!!.current() != null && "audiobook" == media!!.current().type &&
            media!!.audiobookEdition().key() == displayed.key()
        ) {
            toggleSaved(media!!.audiobookSelection())
        } else {
            toggleSaved(displayed)
        }
    }

    fun prepareChromeMusic() {
        if (chromeMusic() == null && chrome!!.musicItem() != null) {
            playingContainer = lastMusicContainer
            media!!.restoreMini(chrome!!.musicItem())
        }
    }

    fun openChromePlayer(): Dialog? {
        prepareChromeMusic()
        if (chromeMusic() == null) return null
        chrome!!.setMusicExpanded(true)
        return media!!.showPlayer()
    }

    fun showChromeSearch() {
        showSearch()
    }

    fun toggleChromePlayer() {
        prepareChromeMusic()
        if (chromeMusic() != null) {
            chrome!!.setMusicExpanded(true)
            media!!.toggle()
        }
    }

    fun replaceDemoRecent(populate: Boolean) {
        if (!this.isDemoMode || switchingMode) return
        library!!.replaceDemoRecent(if (populate) HomeFixture.recent(catalog) else mutableListOf<Catalog.Item>())
        val cinema: TabState = destinations[2]
        val cinemaRoot: View? = if (cinema.stack.isEmpty()) cinema.current else cinema.stack.peekLast()
        if (cinemaRoot is ServiceView) cinemaRoot.updateRecents(library!!.recent())
        if (populate) HomeView.setRecentMode(this, "standard")
        refreshHome()
    }

    fun replaceDemoCollection(populate: Boolean) {
        if (!this.isDemoMode || switchingMode) return
        val request: String = (if (populate) "fill:" else "clear:") + UUID.randomUUID()
        preferences.edit().putString(DEMO_COLLECTION_REQUEST, request).apply()
        applyDemoCollection(request)
    }

    private fun applyDemoCollection(request: String) {
        imports.execute(
            Runnable {
                // A download or a rotated Activity may still be finishing a previous request.
                synchronized(Library.DOWNLOAD_LOCK) {
                    if (!(request == preferences.getString(DEMO_COLLECTION_REQUEST, ""))) return@Runnable
                    library!!.replaceDemoCollection(request.startsWith("fill:"))
                }
                runOnUiThread(
                    Runnable {
                        if (isDestroyed() || isFinishing() || switchingMode ||
                            !(request == preferences.getString(DEMO_COLLECTION_REQUEST, ""))
                        ) {
                            return@Runnable
                        }
                        preferences.edit().remove(DEMO_COLLECTION_REQUEST).apply()
                        kinopoiskImportChanged()
                    },
                )
            },
        )
    }

    fun showDeveloperMenu() {
        if (developerDialog != null && developerDialog!!.isShowing()) return
        developerDialog =
            DeveloperMenuView.show(
                this,
                Runnable { library!!.clearRecent() },
                Runnable { library!!.seedRecents(HomeFixture.recent(catalog)) },
                Runnable { this.refreshHome() },
            )
    }

    fun personalFilms(): Shelf? {
        if (filmSuggestions != null) return filmSuggestions
        filmSuggestions = KinopoiskFilms.EMPTY
        if (library!!.hasKinopoiskData()) {
            val generation: Int = suggestionsGeneration
            network.execute(
                Runnable {
                    val matches: Shelf = KinopoiskFilms.shelf(this, library, catalog)
                    runOnUiThread(
                        Runnable {
                            if (generation != suggestionsGeneration || isDestroyed() || isFinishing() || switchingMode) return@Runnable
                            filmSuggestions = matches
                            if (!matches.items.isEmpty()) refreshHome()
                        },
                    )
                },
            )
        }
        return filmSuggestions
    }

    fun kinopoiskImportChanged() {
        suggestionsGeneration++
        filmSuggestions = null
        collectionDirty = true
        if (currentView is CollectionView) show(collectionView())
        refreshHome()
    }

    private fun refreshHome() {
        homeDirty = true
        if (currentView is HomeView) {
            val previous: HomeView = currentView as HomeView
            val refreshed: HomeView = tabView() as HomeView
            refreshed.restorePositionFrom(previous)
            show(refreshed)
        }
    }

    fun musicVolumeChanged() {
        media!!.refreshVolume()
    }

    fun chromeNeighbor(direction: Int): Catalog.Item? = media!!.neighborTrack(direction)

    fun stepChromeTrack(direction: Int): Boolean = media!!.stepTrack(direction)

    fun showHomeProfile() {
        push(ProfileView.create(this, Runnable { this.goBack() }, Runnable { this.showSettings() }))
    }

    private fun onPlaybackChanged() {
        if (currentView is CollectionPage) (currentView as CollectionPage).refreshTrackActions()
        if (chrome == null || media == null || isDestroyed()) return
        val item: Catalog.Item? = media!!.current()
        val playing: Boolean = media!!.isPlaying()
        if (currentView is SearchView) (currentView as SearchView).refreshTrackPlayback(item, playing)
        val music: Boolean = item != null && "track" == item.type
        if (music) lastMusicContainer = playingContainer
        val book: Boolean = item != null && "audiobook" == item.type
        if ((music || book) && !referenceState()) {
            val station: String =
                if (playingContainer != null && "station" == playingContainer!!.type) {
                    playingContainer!!.toJson().toString()
                } else {
                    ""
                }
            if (!(item.key() == persistedChromeItem) ||
                !(
                    station ==
                        preferences.getString(
                            "last_player_station",
                            "",
                        )
                )
            ) {
                persistedChromeItem = item.key()
                preferences
                    .edit()
                    .putString("last_player", item.toJson().toString())
                    .putString("last_player_station", station)
                    .apply()
            }
        }
        val track: Catalog.Item? =
            if (book) {
                media!!.audiobookEdition()
            } else if (music) {
                item
            } else {
                chrome!!.musicItem()
            }
        if (!music && !book) chrome!!.setMusicExpanded(false)
        chrome!!.setPlayback(
            track,
            (music || book) && playing,
            track != null && isSaved(if (book) media!!.audiobookSelection() else track),
        )
        val home: TabState = destinations[0]
        val homeRoot: View? = if (home.stack.isEmpty()) home.current else home.stack.peekLast()
        if (homeRoot is HomeView) homeRoot.updateStationMotion()
        val musicTab: TabState = destinations[1]
        val musicRoot: View? = if (musicTab.stack.isEmpty()) musicTab.current else musicTab.stack.peekLast()
        var heardChanged: Boolean = false
        if (playing && item != null && "track" == item.type && !(item.key() == lastHeard)) {
            lastHeard = item.key()
            heardChanged = library!!.recordHeard(item)
            if (playingContainer != null && "station" == playingContainer!!.type) smartDownloads!!.enqueue(item, false)
        }
        if (musicRoot is ServiceView) {
            val musicScreen: ServiceView = musicRoot
            musicScreen.updatePlayback(item, playing)
            if (heardChanged) musicScreen.refreshListeningHistory()
        }
        if (item != null && playing && !media!!.isQueueStep() && !(item.key() == lastRecordedPlayback)) {
            lastRecordedPlayback = item.key()
            if (isVideo(item)) collectionDirty = true
            if (playingContainer != null && "station" == playingContainer!!.type) {
                library!!.record(playingContainer)
            } else if (book) {
                library!!.record(media!!.audiobookEdition())
            } else {
                library!!.record(item, playingContainer)
            }
            refreshHome()
        }
    }

    fun share(item: Catalog.Item?) {
        ShareCardDialog.show(this, item, getWindow())
    }

    fun openSource(address: String?) {
        val uri: Uri = Uri.parse(address)
        if (!"https".equals(uri.getScheme(), ignoreCase = true)) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (ignored: ActivityNotFoundException) {
            message("Не найдено приложение для открытия ссылки.")
        }
    }

    private fun showSettings() {
        push(
            create(
                this,
                Runnable { this.goBack() },
                Runnable { this.showDeveloperMenu() },
                Runnable { this.showCatalogSettings() },
            ),
        )
    }

    private fun showCatalogSettings() {
        val content: LinearLayout = column()
        val view: ScrollView = scroll(content)
        view.setTag("Онлайн-каталоги")
        content.setPadding(
            content.getPaddingLeft(),
            content.getPaddingTop(),
            content.getPaddingRight(),
            chromeClearance() + dp(16f),
        )
        body(
            content,
            (
                "Кино ищется через poiskkino.dev. " +
                    (
                        if (catalog!!.hasCinemaSearchDemo()) {
                            "Для поиска доступен демотокен. Личные ключи имеют приоритет. "
                        } else {
                            "Для онлайн-поиска кино добавьте ключ poiskkino.dev. "
                        }
                    ) +
                    "Поиск книг использует Google Books. " +
                    (
                        if (catalog!!.hasBundledBooksKey()) {
                            "Ключ Google Books настроен в сборке. Личный ключ имеет приоритет."
                        } else {
                            "Ключ Google Books можно добавить для собственной квоты."
                        }
                    )
            ),
        )
        val keys: Keys = checkNotNull(catalog?.keys)
        val kino: EditText = keyInput(content, "Ключи poiskkino.dev", keys.kinopoisk)
        val alt: EditText = keyInput(content, "Ключи Kinopoisk Unofficial", keys.kinopoiskUnofficial)
        val books: EditText = keyInput(content, "Ключ Google Books", keys.googleBooks)
        content.addView(
            button(
                "Сохранить ключи",
                ACCENT,
                BG,
                Runnable {
                    catalog!!.keys =
                        Keys(
                            kino.text.toString().trim { it <= ' ' },
                            alt.text.toString().trim { it <= ' ' },
                            books.text.toString().trim { it <= ' ' },
                        )
                    feeds.clear()
                    feedGeneration++
                    Arrays.fill(requestedFeeds, false)
                    Arrays.fill(discoveryRetryAfter, 0)
                    loadTabFeed(tab)
                    hideKeyboard()
                    message("Ключи сохранены")
                },
            ),
            wrap(),
        )
        section(content, "История на устройстве")
        content.addView(
            button(
                "Очистить историю",
                PANEL,
                INK,
                Runnable {
                    AlertDialog
                        .Builder(this)
                        .setTitle("Очистить историю?")
                        .setMessage("Будут удалены недавние открытия и история поиска.")
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton(
                            "Очистить",
                            DialogInterface.OnClickListener { dialog: DialogInterface?, which: Int ->
                                library!!.clearRecent()
                                lastHeard = ""
                                homeDirty = true
                                searchRecents!!.clear()
                                message("История очищена")
                            },
                        ).show()
                },
            ),
            wrap(),
        )
        push(view)
    }

    private fun keyInput(
        content: LinearLayout,
        title: String?,
        value: String?,
    ): EditText {
        val label: TextView = label(title, 14f, INK, true)
        label.setPadding(0, dp(10f), 0, 0)
        content.addView(label)
        val field: EditText = input(title, true)
        field.setText(value)
        field.setContentDescription(title)
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO)
        content.addView(field, LinearLayout.LayoutParams(-1, -2))
        return field
    }

    private fun input(
        hint: String?,
        password: Boolean,
    ): EditText {
        val field: EditText = EditText(this)
        field.setSingleLine(true)
        field.setTextColor(INK)
        field.setHintTextColor(SUBTLE)
        field.setTextSize(16f)
        field.setTypeface(IosAssets.text(this, false))
        field.setHint(hint)
        field.setMinHeight(dp(52f))
        field.setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
        field.setBackground(shape(PANEL, 13f))
        field.setInputType(
            InputType.TYPE_CLASS_TEXT or (
                if (password) {
                    InputType.TYPE_TEXT_VARIATION_PASSWORD
                } else {
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                }
            ),
        )
        return field
    }

    private fun hideKeyboard() {
        val focused: View? = getCurrentFocus()
        if (focused == null) return
        val keyboard: InputMethodManager? = getSystemService<InputMethodManager?>(InputMethodManager::class.java)
        if (keyboard != null) keyboard.hideSoftInputFromWindow(focused.getWindowToken(), 0)
        focused.clearFocus()
    }

    private fun addItems(
        content: LinearLayout,
        source: MutableList<Catalog.Item>,
        limit: Int,
    ) {
        for (i: Int in 0 until min(limit, source.size)) {
            content.addView(itemRow(source.get(i)!!))
        }
    }

    private fun itemRow(item: Catalog.Item): View {
        val card: LinearLayout = row()
        card.setGravity(Gravity.CENTER_VERTICAL)
        card.setPadding(dp(8f), dp(7f), dp(10f), dp(7f))
        card.setMinimumHeight(dp(65f))
        card.setBackground(ripple(PANEL, 14f))
        val frame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
        frame.bottomMargin = dp(6f)
        card.setLayoutParams(frame)
        val thumbnail: View = if ("book" == item.type) BookFigure(this, art(item, 0f)) else art(item, 10f)
        card.addView(thumbnail, LinearLayout.LayoutParams(dp((if ("book" == item.type) 32 else 48).toFloat()), dp(48f)))
        val text: LinearLayout = column()
        val details: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        details.leftMargin = dp(10f)
        card.addView(text, details)
        val title: TextView = label(item.title, 16f, INK, true)
        title.setMaxLines(2)
        title.setEllipsize(TextUtils.TruncateAt.END)
        text.addView(title)
        val subtitle: TextView =
            label(
                if (item.subtitle.isEmpty()) typeName(item.type) else item.subtitle,
                13f,
                SUBTLE,
                false,
            )
        subtitle.setMaxLines(2)
        subtitle.setEllipsize(TextUtils.TruncateAt.END)
        text.addView(subtitle)
        val chevron: TextView = label("›", 21f, SUBTLE, false)
        chevron.setPadding(dp(6f), 0, 0, 0)
        chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        card.addView(chevron)
        card.setOnClickListener(View.OnClickListener { v: View? -> open(item) })
        return card
    }

    private fun mergedItems(
        local: MutableList<Catalog.Item>,
        live: MutableList<Catalog.Item>?,
    ): MutableList<Catalog.Item>? {
        if (live == null || live.isEmpty()) return local
        val all = LinkedHashMap<String, Catalog.Item>()
        for (item: Catalog.Item in live) all.put(item.key(), item)
        for (item: Catalog.Item in local) all.putIfAbsent(item.key(), item)
        return ArrayList<Catalog.Item>(all.values)
    }

    private fun ofType(
        entries: MutableList<Catalog.Item>,
        kind: String,
    ): MutableList<Catalog.Item> {
        val group: MutableList<Catalog.Item> = ArrayList<Catalog.Item>()
        for (item: Catalog.Item in entries) {
            if (matchesKind(item, kind)) group.add(item)
        }
        return group
    }

    private fun matchesKind(
        item: Catalog.Item,
        kind: String,
    ): Boolean {
        if ("music" == kind) {
            return mutableListOf<String?>("track", "album", "playlist", "artist", "station").contains(item.type)
        }
        if ("cinema" == kind) return isVideo(item)
        if ("books" == kind) return "book" == item.type || "audiobook" == item.type
        return kind == item.type
    }

    private fun typeName(type: String): String {
        when (type) {
            "ott-title" -> return "Кино"
            "ott-channel" -> return "Канал"
            "ott-showcase", "ott-collection" -> return "Подборка"
            "video" -> return "Видео"
            "movie" -> return "Фильм"
            "series" -> return "Сериал"
            "episode" -> return "Эпизод"
            "book" -> return "Книга"
            "audiobook" -> return "Аудиокнига"
            "playlist" -> return "Плейлист"
            "station" -> return "Станция"
            "album" -> return "Альбом"
            "artist" -> return "Исполнитель"
            "person" -> return "Автор или актёр"
            else -> return "Трек"
        }
    }

    private fun row(): LinearLayout = LinearLayout(this)

    private fun column(): LinearLayout {
        val layout: LinearLayout = LinearLayout(this)
        layout.setOrientation(LinearLayout.VERTICAL)
        return layout
    }

    private fun scroll(content: LinearLayout): ScrollView {
        val scroll: ScrollView = ScrollView(this)
        scroll.setFillViewport(true)
        scroll.setClipToPadding(false)
        val side: Int = if (getResources().getConfiguration().screenWidthDp >= 600) 24 else 14
        content.setPadding(dp(side.toFloat()), dp(10f), dp(side.toFloat()), dp(22f))
        scroll.addView(content, FrameLayout.LayoutParams(-1, -2))
        return scroll
    }

    private fun label(
        text: String?,
        sizeSp: Float,
        color: Int,
        bold: Boolean,
    ): TextView {
        val label: TextView = TextView(this)
        label.setText(text)
        label.setTextColor(color)
        label.setTextSize(sizeSp)
        label.setTypeface(
            if (bold && sizeSp >= 24) {
                IosAssets.display(this, true)
            } else {
                IosAssets.text(this, bold)
            },
        )
        label.setIncludeFontPadding(false)
        return label
    }

    private fun button(
        text: String?,
        background: Int,
        foreground: Int,
        action: Runnable,
    ): TextView {
        val button: TextView = label(text, 14f, foreground, true)
        button.setMinHeight(dp(48f))
        button.setGravity(Gravity.CENTER)
        button.setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
        button.setBackground(ripple(background, 13f))
        button.setOnClickListener(View.OnClickListener { v: View? -> action.run() })
        return button
    }

    private fun wrap(): LinearLayout.LayoutParams {
        val params: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, -2)
        params.bottomMargin = dp(6f)
        return params
    }

    private fun addControl(
        row: LinearLayout,
        button: TextView?,
    ) {
        val params: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        params.leftMargin = if (row.getChildCount() == 0) 0 else dp(5f)
        params.bottomMargin = dp(6f)
        row.addView(button, params)
    }

    private fun title(
        parent: LinearLayout,
        text: String?,
    ) {
        val title: TextView = label(text, 29f, INK, true)
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true)
        title.setPadding(0, dp(8f), 0, dp(8f))
        parent.addView(title)
    }

    private fun section(
        parent: LinearLayout,
        text: String?,
    ) {
        val heading: TextView = label(text, 19f, INK, true)
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true)
        heading.setPadding(0, dp(17f), 0, dp(7f))
        parent.addView(heading)
    }

    private fun body(
        parent: LinearLayout,
        text: String?,
    ) {
        val body: TextView = label(text, 16f, SUBTLE, false)
        body.setLineSpacing(dp(3f).toFloat(), 1f)
        body.setPadding(0, 0, 0, dp(9f))
        parent.addView(body)
    }

    private fun shape(
        color: Int,
        radius: Float,
    ): GradientDrawable {
        val shape: GradientDrawable = GradientDrawable()
        shape.setColor(color)
        shape.setCornerRadius(dp(radius).toFloat())
        return shape
    }

    private fun ripple(
        color: Int,
        radius: Float,
    ): RippleDrawable = RippleDrawable(ColorStateList.valueOf(0x33ffffff), shape(color, radius), null)

    private fun message(text: String?) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val BG = Color.BLACK
        const val PANEL: Int = -0xe0e0e1
        const val SUBTLE: Int = -0x7f000001
        const val INK = Color.WHITE
        const val ACCENT: Int = -0x277204

        private val TABS: Array<String?> = BottomChromeView.TITLES
        private val RATING_LABELS = arrayOf<String?>("Нет", "Норм", "Супер", "Шедевр")
        private val RATING_IMAGES =
            arrayOf<String?>(
                "emojiRateDislike",
                "emojiRateMeh",
                "emojiRateGood",
                "emojiRateLove",
            )
        private const val CONTENT_LIMIT_DP = 1100

        private const val DEMO_COLLECTION_REQUEST = "pendingDemoCollection"
        private val PROCESS_INSTANCE = UUID.randomUUID().toString()

        private fun isKinopoiskSource(address: String?): Boolean {
            val uri: Uri = Uri.parse(address)
            val host: String? = uri.getHost()
            return "https" == uri.getScheme() && ("kinopoisk.ru" == host || (host != null && host.endsWith(".kinopoisk.ru")))
        }
    }
}
