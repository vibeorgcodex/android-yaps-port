package org.vibeorg.yaps

import android.app.AlertDialog
import android.content.DialogInterface
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.ViewTreeObserver.OnGlobalLayoutListener
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.TextView.OnEditorActionListener
import org.vibeorg.yaps.Catalog.Shelf
import org.vibeorg.yaps.SearchView.AspectFrame
import org.vibeorg.yaps.SearchView.Mosaic
import java.util.ArrayList
import java.util.Arrays
import java.util.LinkedHashMap
import java.util.WeakHashMap
import java.util.concurrent.ExecutorService
import java.util.function.BiConsumer
import java.util.function.IntConsumer
import java.util.function.IntPredicate

internal class SearchView(
    private val host: MainActivity,
    catalog: Catalog,
    recents: SearchRecents,
    network: ExecutorService,
    backdrop: View?,
    initialCategory: Int,
    close: Runnable,
    play: BiConsumer<Catalog.Item?, List<Catalog.Item>?>,
) : FrameLayout(host),
    TextWatcher {
    private val ui: IosShelfUi
    private val catalog: Catalog
    private val recents: SearchRecents
    private val network: ExecutorService
    private val play: BiConsumer<Catalog.Item?, List<Catalog.Item>?>
    private val query: EditText
    private val clear: View
    private val bar: LinearLayout
    private val field: LinearLayout
    private val header: LinearLayout
    private val headerShade: ChromeFade
    private val content: LinearLayout
    private val scroll: ScrollView
    private var settledTerm: String? = null
    private var scheduled: Runnable? = null
    private var inFlight: java.util.concurrent.Future<*>? = null
    private var matches: List<Catalog.Item> =
        mutableListOf<Catalog.Item>()
    private var generation = 0
    private var category: Int
    private var filter = 0
    private var loading = false
    private var historyExpanded = false
    private var keyboard = false
    private var dismissOnDrag = false
    private var downX = 0f
    private var downY = 0f
    private var results: SearchResults? = null
    private var tileLimit: Int = SearchView.PAGE_TILES
    private var paging = false
    private var resultGrid: Mosaic? = null
    private var renderedCount = 0
    private var pageFooter: View? = null
    private var restoringScroll = false
    private var needsRedraw = false
    private var similarArtistKey = ""
    private var relatedArtists = mutableListOf<Catalog.Item>()
    private var retainingResults = false
    private var stretching = false
    private var statusInset = 0
    private val initialCategory: Int
    private var wizardArtist: Catalog.Item? = null
    private var wizardAlbums: MutableList<Catalog.Item> =
        mutableListOf<Catalog.Item>()
    private val backdrop: BackdropSource
    private val keyboardLayout = OnGlobalLayoutListener { this.updateBar() }

    private fun addBackdrop(
        results: BackdropSource,
        source: View?,
    ) {
        if (source != null && source.getWidth() > 0 && source.getHeight() > 0) {
            val stride: Int = kotlin.math.max(1, ui.dp(8f))
            val width: Int = kotlin.math.max(1, source.getWidth() / stride)
            val height: Int = kotlin.math.max(1, source.getHeight() / stride)
            val snapshot: Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val target: android.graphics.Canvas = android.graphics.Canvas(snapshot)
            target.scale(width.toFloat() / source.getWidth(), height.toFloat() / source.getHeight())
            source.draw(target)
            SampledBackdrop.blur(snapshot, 6)
            val background: ImageView = ImageView(host)
            background.setImageBitmap(snapshot)
            background.setScaleType(ImageView.ScaleType.FIT_XY)
            background.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
            results.addView(background, FrameLayout.LayoutParams(-1, -1))
        }
        val dim: View = View(host)
        dim.setBackgroundColor(-0x30000000)
        results.addView(dim, FrameLayout.LayoutParams(-1, -1))
    }

    fun focusQuery() {
        query.requestFocus()
        query.post(
            Runnable {
                if (!query.isShown() || !query.hasFocus()) return@Runnable
                val ime: android.view.inputmethod.InputMethodManager? =
                    host.getSystemService<android.view.inputmethod.InputMethodManager?>(
                        android.view.inputmethod.InputMethodManager::class.java,
                    )
                if (ime != null) ime.showSoftInput(query, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            },
        )
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = event.getX()
            downY = event.getY()
            dismissOnDrag = keyboard && downY < bar.getTop()
            stretching = keyboard && downY >= bar.getTop() && downX >= field.getLeft() + bar.getLeft()
        } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            val dy: Float = event.getY() - downY
            if (dismissOnDrag && kotlin.math.max(
                    kotlin.math.abs(event.getX() - downX),
                    kotlin.math.abs(dy),
                ) > ui.dp(12f)
            ) {
                dismissOnDrag = false
                hideIme()
            } else if (stretching && dy > ui.dp(6f) && dy > kotlin.math.abs(event.getX() - downX)) {
                val share: Float = dy / (dy + ui.dp(10f) / .55f)
                field.setPivotY(0f)
                field.setScaleY(1 + ui.dp(10f) * share / kotlin.math.max(1, field.getHeight()))
                field.setScaleX(1 - ui.dp(16f) * share / kotlin.math.max(1, field.getWidth()))
                if (dy >= ui.dp(24f)) {
                    field.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                    hideIme()
                    releaseStretch()
                }
            }
        } else if (stretching && (
                event.getActionMasked() == MotionEvent.ACTION_UP ||
                    event.getActionMasked() == MotionEvent.ACTION_CANCEL
            )
        ) {
            releaseStretch()
        }
        return super.dispatchTouchEvent(event)
    }

    private fun releaseStretch() {
        stretching = false
        field
            .animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(160)
            .start()
    }

    private fun hideIme() {
        val ime: android.view.inputmethod.InputMethodManager? =
            host.getSystemService<android.view.inputmethod.InputMethodManager?>(android.view.inputmethod.InputMethodManager::class.java)
        if (ime != null) ime.hideSoftInputFromWindow(query.getWindowToken(), 0)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        getViewTreeObserver().addOnGlobalLayoutListener(keyboardLayout)
        query.addTextChangedListener(this)
        refreshTrackPlayback(host.chromeMusic(), host.chromeMusicPlaying())
        if (!(term() == settledTerm)) {
            update()
        } else if (needsRedraw) {
            redrawAt(scroll.getScrollY())
        }
        needsRedraw = false
    }

    override fun onDetachedFromWindow() {
        getViewTreeObserver().removeOnGlobalLayoutListener(keyboardLayout)
        query.removeTextChangedListener(this)
        needsRedraw = needsRedraw or paging
        cancelLookup()
        content.animate().cancel()
        content.setAlpha(1f)
        super.onDetachedFromWindow()
    }

    override fun beforeTextChanged(
        text: CharSequence?,
        start: Int,
        count: Int,
        after: Int,
    ) {}

    override fun onTextChanged(
        text: CharSequence?,
        start: Int,
        before: Int,
        count: Int,
    ) {
        update()
    }

    override fun afterTextChanged(value: Editable?) {}

    private fun term(): String = query.getText().toString().trim { it <= ' ' }

    private fun update() {
        cancelLookup()
        host.sessionSearchQuery = query.getText().toString()
        settledTerm = null
        wizardArtist = null
        wizardAlbums = mutableListOf<Catalog.Item>()
        val text: String = term()
        if (!text.isEmpty()) historyExpanded = false
        clear.setVisibility(if (query.length() == 0) View.GONE else View.VISIBLE)
        val normalized: String = Catalog.normalize(text)
        updateBar()
        tileLimit = SearchView.PAGE_TILES
        scroll.scrollTo(0, 0)
        if (normalized.isEmpty()) {
            category = initialCategory
            filter = 0
            matches = mutableListOf<Catalog.Item>()
            results = null
            loading = false
            retainingResults = false
            settledTerm = text
            query.setHint(SearchView.FOCUS_HINT)
            draw()
            return
        }
        retainingResults = !matches.isEmpty()
        loading = true
        if (!retainingResults) draw()
        val request: Int = generation
        scheduled =
            Runnable {
                scheduled = null
                if (!isAttachedToWindow() || request != generation) return@Runnable
                val model: SearchResults = SearchResults(text)
                val cursors: IntArray = model.cursors(0, false)
                inFlight =
                    network.submit(
                        Runnable {
                            val local: MutableList<Catalog.Item> = catalog.searchLocal(text)
                            val fixture: MutableList<Catalog.Item> =
                                if (host.referenceState()) {
                                    IosReferenceData.search(normalized, local)
                                } else {
                                    mutableListOf<Catalog.Item>()
                                }
                            val useProviders: Boolean = fixture.isEmpty() && text.length <= 160
                            val seeds: MutableList<Catalog.Item> =
                                if (fixture.isEmpty()) local else fixture
                            host.runOnUiThread(
                                Runnable {
                                    if (request != generation || !isAttachedToWindow() || host.isDestroyed()) return@Runnable
                                    matches = seeds
                                    results = null
                                    retainingResults = !seeds.isEmpty()
                                    draw()
                                },
                            )
                            val online: Boolean = useProviders && hasNetwork()
                            val titlePages: Array<SearchResults.Page?> =
                                arrayOfNulls<SearchResults.Page>(SearchResults.SOURCES)
                            val pages: Array<SearchResults.Page?> =
                                if (!useProviders) {
                                    SearchView.finishedPages()
                                } else {
                                    if (online) {
                                        catalog.searchPages(
                                            text,
                                            cursors,
                                            BiConsumer { source: Int?, page: SearchResults.Page? ->
                                                host.runOnUiThread(
                                                    Runnable {
                                                        if (request != generation || !loading || !isAttachedToWindow() ||
                                                            host.isDestroyed()
                                                        ) {
                                                            return@Runnable
                                                        }
                                                        titlePages[source!!] = page
                                                        val interim: SearchResults = SearchResults(text)
                                                        interim.append(cursors, titlePages, seeds)
                                                        matches = interim.items(0)
                                                        retainingResults = !matches.isEmpty()
                                                        redrawAt(scroll.getScrollY())
                                                    },
                                                )
                                            },
                                        )
                                    } else {
                                        arrayOfNulls<SearchResults.Page>(SearchResults.SOURCES)
                                    }
                                }
                            if (java.lang.Thread
                                    .currentThread()
                                    .isInterrupted()
                            ) {
                                return@Runnable
                            }
                            model.append(cursors, pages, seeds)
                            val music: List<Catalog.Item> = model.items(1)
                            val artist: Catalog.Item? =
                                music
                                    .stream()
                                    .filter { item: Catalog.Item? ->
                                        "artist" == item!!.type &&
                                            Catalog.normalize(item.title) == normalized &&
                                            (!item.image.isEmpty() || !IosAssets.artworkKey(item).isEmpty())
                                    }.findFirst()
                                    .orElse(null)
                            val albums: MutableList<Catalog.Item> =
                                if (artist == null) {
                                    mutableListOf<Catalog.Item>()
                                } else {
                                    catalog.searchArtistAlbums(
                                        artist,
                                        music.toMutableList(),
                                        false,
                                    )
                                }
                            host.runOnUiThread(
                                Runnable {
                                    if (request != generation || !isAttachedToWindow() || host.isDestroyed()) return@Runnable
                                    inFlight = null
                                    loading = false
                                    settledTerm = text
                                    results = model
                                    matches = if (fixture.isEmpty()) model.items(0) else fixture
                                    retainingResults = false
                                    wizardArtist = artist
                                    wizardAlbums = albums
                                    redrawAt(scroll.getScrollY())
                                },
                            )
                            if (online && artist != null && albums.isEmpty()) {
                                val discography: MutableList<Catalog.Item> =
                                    catalog.searchArtistAlbums(artist, music.toMutableList(), true)
                                if (!discography.isEmpty()) {
                                    host.runOnUiThread(
                                        Runnable {
                                            if (request != generation || !isAttachedToWindow() || host.isDestroyed()) return@Runnable
                                            wizardAlbums = discography
                                            if (category == 1 && filter == 0) redrawAt(scroll.getScrollY())
                                        },
                                    )
                                }
                            }
                        },
                    )
            }
        postDelayed(scheduled, SearchView.DEBOUNCE_MS)
    }

    private fun hasNetwork(): Boolean {
        val networkInfo: ConnectivityManager? =
            host.getSystemService<ConnectivityManager?>(ConnectivityManager::class.java)
        return networkInfo != null && networkInfo.getActiveNetwork() != null
    }

    fun setStatusInset(inset: Int) {
        statusInset = inset
        header.setPadding(0, inset, 0, 0)
        updateHeaderInset()
    }

    private fun updateHeaderInset() {
        val top: Int = statusInset + ui.dp((56 * header.getChildCount()).toFloat())
        headerShade.height(top)
        scroll.setPadding(0, top, 0, 0)
    }

    private fun selectCategory(selected: Int) {
        if (selected == category) return
        category = selected
        filter = 0
        tileLimit = SearchView.PAGE_TILES
        scroll.scrollTo(0, 0)
        draw()
        if (!loading && results != null && results!!.hasFailure(selected)) fetchMore(selected, true)
    }

    private fun loadMore() {
        if (loading || paging || results == null || !isAttachedToWindow()) return
        if (DeveloperMenuView.settings(host).getBoolean("searchCarousels", false) && category == 0) return
        if (visibleItems().size > tileLimit) {
            tileLimit += SearchView.PAGE_TILES
            extendResults()
        } else if (results!!.hasMore(category)) {
            fetchMore(category, false)
        }
    }

    private fun fetchMore(
        service: Int,
        retry: Boolean,
    ) {
        if (paging || loading || results == null) return
        val model: SearchResults? = results
        val cursors: IntArray = model!!.cursors(service, retry)
        if (java.util.Arrays
                .stream(cursors)
                .allMatch(IntPredicate { index: Int -> index < 0 })
        ) {
            return
        }
        paging = true
        val request: Int = generation
        val text: String = term()
        if (service == category) extendResults()
        inFlight =
            network.submit(
                Runnable {
                    val reply: Array<SearchResults.Page?> =
                        if (hasNetwork()) {
                            catalog.searchPages(text, cursors)
                        } else {
                            arrayOfNulls<SearchResults.Page>(SearchResults.SOURCES)
                        }
                    if (java.lang.Thread
                            .currentThread()
                            .isInterrupted()
                    ) {
                        return@Runnable
                    }
                    host.runOnUiThread(
                        Runnable {
                            if (request != generation || !isAttachedToWindow() || results != model) return@Runnable
                            paging = false
                            inFlight = null
                            model.append(cursors, reply, mutableListOf<Catalog.Item>())
                            matches = model.items(0)
                            if (!retry) tileLimit += SearchView.PAGE_TILES
                            extendResults()
                        },
                    )
                },
            )
    }

    private fun redrawAt(offset: Int) {
        restoringScroll = true
        draw()
        post(
            Runnable {
                scroll.scrollTo(0, offset)
                restoringScroll = false
            },
        )
    }

    fun refreshCinemaRows() {
        if (category == 2 && !loading && isAttachedToWindow()) redrawAt(scroll.getScrollY())
    }

    private fun extendResults() {
        val visible: List<Catalog.Item> = visibleItems()
        if (renderedCount == 0 || visible.isEmpty()) {
            redrawAt(scroll.getScrollY())
            return
        }
        if (pageFooter != null) content.removeView(pageFooter)
        pageFooter = null
        appendVisible(visible)
        pageFooter()
    }

    private fun appendVisible(visible: List<Catalog.Item>) {
        val end: Int = kotlin.math.min(visible.size, tileLimit)
        for (i: Int in renderedCount..<end) {
            val item: Catalog.Item = visible.get(i)
            if (resultGrid == null) {
                addResultRow(item, visible, true)
            } else {
                resultGrid!!.addView(card(item, visible, true), FrameLayout.LayoutParams(-1, -2))
            }
        }
        renderedCount = end
    }

    private fun pageFooter() {
        if (paging) {
            val placeholders: LinearLayout = ui.row()
            for (i: Int in 0..1) {
                val tile: View = View(host)
                tile.setBackground(ui.capsule(0x20ffffff, 8f))
                val bounds: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, ui.dp(92f), 1f)
                bounds.setMargins(ui.dp(4f), ui.dp(12f), ui.dp(4f), 0)
                placeholders.addView(tile, bounds)
            }
            placeholders.setPadding(ui.dp(12f), 0, ui.dp(12f), 0)
            content.addView(placeholders)
            pageFooter = placeholders
        } else if (results != null && results!!.hasFailure(category) && category != 0) {
            pageFooter = showError(false)
        }
    }

    private fun visibleItems(): MutableList<Catalog.Item> {
        val visible: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        val carousels: Boolean = DeveloperMenuView.settings(host).getBoolean("searchCarousels", false)
        for (item: Catalog.Item in if (category == 0 || results == null) {
            matches
        } else {
            results!!.items(
                category,
            )
        }) {
            if (category != 0 && SearchView.domain(item) != category) continue
            if (filter == 0 || (
                    if (carousels) {
                        (SearchView.CAROUSEL_TYPES[filter] == item.type)
                    } else {
                        if (category == 2) {
                            availableMovie(item)
                        } else {
                            (SearchView.SUBTYPES[category]!![filter] == item.type)
                        }
                    }
                )
            ) {
                visible.add(item)
            }
        }
        return visible
    }

    private fun draw() {
        resultGrid = null
        renderedCount = 0
        pageFooter = null
        header.removeAllViews()
        headerShade.setVisibility(View.GONE)
        updateHeaderInset()
        content.removeAllViews()
        content.setGravity(Gravity.TOP)
        scroll.scrollTo(0, 0)
        if (Catalog.normalize(term()).isEmpty()) {
            drawZeroState()
            return
        }
        if (loading && !retainingResults) {
            addSkeleton()
            return
        }
        val unavailable: Boolean = results != null && results!!.hasFailure(category)
        if (matches.isEmpty() && !loading && !hasNetwork() && unavailable) {
            showError(true)
            return
        }
        if (matches.isEmpty() && !loading && !unavailable && (results == null || !results!!.hasFailure(0))) {
            centeredMessage("Ничего такого не нашлось")
            return
        }
        val carousels: Boolean = DeveloperMenuView.settings(host).getBoolean("searchCarousels", false)
        if (carousels && category == 0) {
            if (matches.isEmpty() && !loading && unavailable) {
                showError(true)
            } else {
                drawCarousels()
            }
            return
        }
        if (carousels) {
            val top: LinearLayout = ui.row()
            top.setPadding(ui.dp(8f), 0, ui.dp(16f), 0)
            top.addView(
                ui.icon(
                    "iconDropleft",
                    "Назад к разделам",
                    44f,
                    24f,
                    android.graphics.Color.WHITE,
                    Runnable { this.collapseExpandedSection() },
                ),
            )
            top.addView(
                ui.headline(
                    SearchView.DOMAINS[category],
                    24f,
                    android.graphics.Color.WHITE,
                ),
            )
            header.addView(top, LinearLayout.LayoutParams(-1, ui.dp(56f)))
        } else {
            header.addView(
                ui.tabs(
                    SearchView.DOMAINS,
                    category,
                    false,
                    IntConsumer { selected: Int ->
                        selectCategory(selected)
                    },
                ),
                LinearLayout.LayoutParams(-1, ui.dp(56f)),
            )
        }
        val section: List<Catalog.Item> =
            if (results == null) matches else results!!.items(category)
        val hasFilters: Boolean = if (carousels) category == 1 else category != 0
        if (hasFilters && (!section.isEmpty() || loading)) {
            val labels: Array<String?> =
                (if (carousels) SearchView.CAROUSEL_FILTERS else SearchView.SUBFILTERS[category])!!
            header.addView(
                ui.tabs(
                    labels,
                    filter,
                    true,
                    IntConsumer { selected: Int ->
                        if (filter == selected) return@IntConsumer
                        filter = selected
                        tileLimit = SearchView.PAGE_TILES
                        scroll.scrollTo(0, 0)
                        draw()
                    },
                ),
                LinearLayout.LayoutParams(-1, ui.dp(56f)),
            )
        }
        headerShade.setVisibility(View.VISIBLE)
        updateHeaderInset()
        val visible: List<Catalog.Item> = visibleItems()
        if (category == 1 && filter == 0 && wizardArtist != null && !wizardAlbums.isEmpty()) drawMusicWizard()
        if (visible.isEmpty()) {
            if (paging) {
                addSkeleton()
            } else if (unavailable) {
                showError(true)
            } else {
                centeredMessage("Ничего такого не нашлось")
            }
        } else {
            if (category == 0) {
                resultGrid = Mosaic()
                resultGrid!!.setPadding(ui.dp(16f), ui.dp(8f), ui.dp(16f), ui.dp(12f))
                content.addView(resultGrid, LinearLayout.LayoutParams(-1, -2))
            }
            appendVisible(visible)
            pageFooter()
        }
    }

    private fun drawMusicWizard() {
        val artist: Catalog.Item? = wizardArtist
        val releases: MutableList<Catalog.Item> = wizardAlbums
        val wizard: LinearLayout = ui.column()
        wizard.setTag("music-search-wizard")
        wizard.setBackground(ui.capsule(0x20ffffff, 24f))
        wizard.setClipToOutline(true)
        wizard.setPadding(0, ui.dp(12f), 0, ui.dp(12f))
        val inset: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
        inset.setMargins(ui.dp(16f), ui.dp(8f), ui.dp(16f), ui.dp(16f))
        content.addView(wizard, inset)
        val top: LinearLayout = ui.row()
        top.setGravity(Gravity.CENTER_VERTICAL)
        top.setPadding(ui.dp(12f), 0, ui.dp(12f), ui.dp(12f))
        wizard.addView(top)
        val portrait: View = SearchEntity.artwork(host, artist!!, 40f)
        top.addView(portrait, LinearLayout.LayoutParams(ui.dp(80f), ui.dp(80f)))
        val names: LinearLayout = ui.column()
        names.setPadding(ui.dp(12f), 0, ui.dp(4f), 0)
        val title: TextView = ui.text(artist.title, 16f, android.graphics.Color.WHITE, true)
        ui.lines(title, 1)
        names.addView(title)
        names.addView(ui.text("Исполнитель", 14f, IosShelfUi.SUBTITLE, false))
        top.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        portrait.setOnClickListener(View.OnClickListener { v: View? -> open(artist, releases, true) })
        names.setOnClickListener(View.OnClickListener { v: View? -> open(artist, releases, true) })
        top.addView(host.favoriteControl(artist, "", 36), LinearLayout.LayoutParams(ui.dp(36f), ui.dp(36f)))
        val playArtist: View =
            ui.icon(
                "iconPlay",
                "Слушать " + artist.title,
                40f,
                20f,
                android.graphics.Color.WHITE,
                Runnable { host.playArtistMix(artist) },
            )
        playArtist.setBackground(ui.capsule(0x42ffffff, 24f))
        top.addView(playArtist)
        wizard.addView(
            ui.rail(
                12,
                8,
                BiConsumer { row: LinearLayout?, viewport: Float? ->
                    val width: Float = IosContentLayout.shelfCard(viewport!!, 3, 8, 130f)
                    for (album: Catalog.Item in releases) {
                        addCarouselTile(
                            row!!,
                            card(album, releases, true),
                            width,
                        )
                    }
                },
            ),
        )
    }

    private fun showError(centered: Boolean): View {
        if (centered) centeredMessage(if (hasNetwork()) "Не удалось загрузить результаты" else "Нет подключения к интернету")
        val retry: TextView = ui.text("Попробовать снова", 16f, android.graphics.Color.WHITE, true)
        retry.setGravity(Gravity.CENTER)
        retry.setOnClickListener(View.OnClickListener { v: View? -> fetchMore(category, true) })
        content.addView(retry, LinearLayout.LayoutParams(-1, ui.dp(52f)))
        return retry
    }

    fun collapseExpandedSection(): Boolean {
        if (historyExpanded) {
            historyExpanded = false
            draw()
            updateBar()
            return true
        }
        if (category == 0 ||
            !DeveloperMenuView
                .settings(host)
                .getBoolean("searchCarousels", false)
        ) {
            return false
        }
        category = 0
        filter = 0
        draw()
        return true
    }

    private fun drawCarousels() {
        content.setGravity(Gravity.TOP)
        if (matches.isEmpty()) {
            for (group: Int in 1..3) {
                val title: View = View(host)
                title.setBackground(ui.capsule(0x16ffffff, 4f))
                val titleFrame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(96f), ui.dp(16f))
                titleFrame.setMargins(ui.dp(16f), ui.dp(14f), 0, ui.dp(18f))
                content.addView(title, titleFrame)
                val square: Boolean = group == 1
                addSmallRail(
                    BiConsumer { row: LinearLayout?, viewport: Float? ->
                        val width: Float = IosContentLayout.shelfCard(viewport!!, 4, 8, 120f)
                        val height: Float = if (square) width else width * 1.5f
                        val placeholders: Int =
                            java.lang.Math.round((viewport - 16 - IosContentLayout.PEEK) / (width + 8)) + 1
                        for (j: Int in 0..<placeholders) {
                            val card: LinearLayout = ui.column()
                            val cover: View = View(host)
                            cover.setBackground(ui.capsule(0x16ffffff, 8f))
                            card.addView(cover, LinearLayout.LayoutParams(-1, ui.dp(height)))
                            for (share: Float in floatArrayOf(.8f, .55f)) {
                                val bar: View = View(host)
                                bar.setBackground(ui.capsule(0x16ffffff, 4f))
                                val barFrame: LinearLayout.LayoutParams =
                                    LinearLayout.LayoutParams(
                                        ui.dp(width * share),
                                        ui.dp(12f),
                                    )
                                barFrame.topMargin = ui.dp(4f)
                                card.addView(bar, barFrame)
                            }
                            addCarouselTile(row!!, card, width)
                        }
                    },
                )
            }
            return
        }
        val bySection: MutableMap<Int?, MutableList<Catalog.Item>?> =
            LinkedHashMap<Int?, MutableList<Catalog.Item>?>()
        for (item: Catalog.Item in matches) {
            bySection
                .computeIfAbsent(SearchView.domain(item)) { ignored: Int? -> ArrayList<Catalog.Item>() }!!
                .add(item)
        }
        for (group: MutableMap.MutableEntry<Int?, MutableList<Catalog.Item>?> in bySection.entries) {
            val id: Int = group.key!!
            ui.heading(
                content,
                SearchView.DOMAINS[id],
                Runnable {
                    hideIme()
                    selectCategory(id)
                },
                8,
                12,
            )
            addCarousel(group.value ?: continue, true)
        }
    }

    private fun addSmallRail(fill: BiConsumer<LinearLayout?, Float?>) {
        val rail: HorizontalScrollView = ui.rail(16, 4, fill)
        content.addView(rail, LinearLayout.LayoutParams(-1, -2))
    }

    private fun addCarouselTile(
        row: LinearLayout,
        child: View?,
        width: Float,
    ) {
        val frame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(width), -2)
        frame.rightMargin = ui.dp(8f)
        row.addView(child, frame)
    }

    private fun addCarousel(
        items: List<Catalog.Item>,
        remember: Boolean,
    ) {
        addSmallRail(
            BiConsumer { row: LinearLayout?, viewport: Float? ->
                val width: Float = IosContentLayout.shelfCard(viewport!!, 4, 8, 120f)
                for (i: Int in 0..<kotlin.math.min(SearchView.RESULT_LIMIT, items.size)) {
                    val item: Catalog.Item = items.get(i)
                    val tile: View = card(item, items, remember)
                    tile.setMinimumHeight(ui.dp(width * (if (IosShelfUi.poster(item)) 1.5f else 1f) + 54))
                    addCarouselTile(row!!, tile, width)
                }
            },
        )
    }

    private fun updateBar() {
        if (Build.VERSION.SDK_INT >= 30) {
            val insets: android.view.WindowInsets? = getRootWindowInsets()
            keyboard = insets != null &&
                insets.isVisible(
                    android.view.WindowInsets.Type
                        .ime(),
                )
        } else {
            val available: android.graphics.Rect = android.graphics.Rect()
            getRootView().getWindowVisibleDisplayFrame(available)
            keyboard = getRootView().getHeight() - available.bottom > ui.dp(120f)
        }
        val safeBottom: Int =
            host.chromeClearance() -
                ui.dp(
                    (
                        (
                            BottomChromeView.BAR_HEIGHT +
                                BottomChromeView.TAB_HEIGHT + BottomChromeView.GAP
                        ) - BottomChromeView.DROP
                    ).toFloat(),
                )
        val bottom: Int = if (keyboard) ui.dp(12f) else kotlin.math.max(ui.dp(12f), safeBottom)
        val side: Int = ui.dp(16f)
        if (bar.getPaddingBottom() != bottom || bar.getPaddingLeft() != side) bar.setPadding(side, 0, side, bottom)
        if (content.getPaddingBottom() != bottom + ui.dp(72f)) content.setPadding(0, 0, 0, bottom + ui.dp(72f))
        if (query.isCursorVisible() != keyboard) query.setCursorVisible(keyboard)
    }

    private fun centeredMessage(message: String) {
        val status: View = EmptyState.search(host, message)
        status.setTranslationY(-scroll.getPaddingTop() / 2f)
        content.setGravity(Gravity.CENTER)
        content.addView(status, LinearLayout.LayoutParams(-1, -2))
    }

    private fun drawZeroState() {
        val found: List<Catalog.Item> = recents.load()
        if (!found.isEmpty()) {
            if (historyExpanded) {
                for (item: Catalog.Item in found) addResultRow(item, found, false)
                return
            }
            val carousel: Boolean = DeveloperMenuView.settings(host).getBoolean("searchCarousels", false)
            val historyBar: LinearLayout = ui.row()
            val leading: LinearLayout = ui.column()
            ui.heading(
                leading,
                "Искали недавно",
                if (carousel) {
                    Runnable {
                        hideIme()
                        historyExpanded = true
                        draw()
                        updateBar()
                    }
                } else {
                    null
                },
                8,
                12,
            )
            historyBar.addView(leading, LinearLayout.LayoutParams(0, -2, 1f))
            val erase: View =
                ui.icon(
                    "iconCross",
                    "Удалить историю поиска",
                    44f,
                    20f,
                    IosShelfUi.SUBTITLE,
                    Runnable { this.confirmClear() },
                )
            val eraseFrame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(44f), ui.dp(44f))
            eraseFrame.rightMargin = ui.dp(8f)
            historyBar.addView(erase, eraseFrame)
            content.addView(historyBar)
            if (carousel) {
                addCarousel(found.subList(0, kotlin.math.min(found.size, SearchRecents.PREVIEW_LIMIT)), false)
            } else {
                addHistoryGrid(found)
            }
            return
        }
        historyExpanded = false
        if (host.referenceState()) {
            addDiscovery(2, "Что смотреть на выходных", IosReferenceData.weekend(true))
            for (domain: Int in intArrayOf(1, 3)) {
                val items: MutableList<Catalog.Item> =
                    ArrayList<Catalog.Item>()
                if (domain == 1) items.add(IosReferenceData.aquarium())
                for (item: Catalog.Item in catalog.local()) {
                    if ((if (domain == 1) "artist" else "book") == item.type) items.add(item)
                    if (items.size >= SearchRecents.PREVIEW_LIMIT) break
                }
                addDiscovery(domain, if (domain == 1) "Музыка для вас" else "Вам может понравиться", items)
            }
        } else {
            var weekend: MutableList<Catalog.Item> = host.discoveryShelf(2)?.items ?: mutableListOf()
            for (shelf: Shelf in host.cinemaFeed()?.rows.orEmpty()) {
                if ("Смотреть на выходных" == shelf.title && !shelf.items.isEmpty()) weekend = shelf.items
            }
            addDiscovery(2, "Что смотреть на выходных", weekend)
            val artists: MutableList<Catalog.Item> = host.searchArtists()
            var seed: Catalog.Item? = if (artists.isEmpty()) null else artists.get(0)
            val history: MutableList<Catalog.Item> = host.listeningHistory()
            if (!history.isEmpty()) {
                val latest: Catalog.Item = history.get(0)
                for (artist: Catalog.Item in artists) {
                    if (artist.id == latest.artistId || artist.title.equals(latest.subtitle, ignoreCase = true)) {
                        seed = artist
                        break
                    }
                }
            }
            if (seed != null && !(seed.key() == similarArtistKey)) {
                similarArtistKey = seed.key()
                relatedArtists = mutableListOf<Catalog.Item>()
                val requested: String = similarArtistKey
                host.loadRelatedMusicians(
                    seed,
                    java.util.function.Consumer { live: MutableList<Catalog.Item> ->
                        if (!(requested == similarArtistKey) || live.isEmpty() || live == relatedArtists) return@Consumer
                        relatedArtists = live
                        refreshDiscovery()
                    },
                )
            }
            addDiscovery(1, "Музыка для вас", if (relatedArtists.isEmpty()) artists else relatedArtists)
            addDiscovery(3, "Вам может понравиться", host.discoveryShelf(3)?.items ?: mutableListOf())
        }
    }

    fun refreshDiscovery() {
        if (host.referenceState() || !isAttachedToWindow() || query.length() > 0 || !recents.load().isEmpty()) return
        val verticalOffset: Int = scroll.getScrollY()
        val horizontalOffsets: IntArray = IntArray(4)
        for (i: Int in 0..<content.getChildCount()) {
            val child: View = content.getChildAt(i)
            if (child is HorizontalScrollView && child.getTag() is Int) {
                horizontalOffsets[child.getTag() as Int] = child.getScrollX()
            }
        }
        content.removeAllViews()
        drawZeroState()
        for (i: Int in 0..<content.getChildCount()) {
            val child: View = content.getChildAt(i)
            if (!(child is HorizontalScrollView) || !(child.getTag() is Int)) continue
            val offset: Int = horizontalOffsets[child.getTag() as Int]
            if (offset > 0) child.post(Runnable { child.scrollTo(offset, 0) })
        }
        if (verticalOffset > 0) {
            scroll.post(
                Runnable {
                    if (query.length() == 0 && !historyExpanded) scroll.scrollTo(0, verticalOffset)
                },
            )
        }
    }

    private fun addDiscovery(
        domain: Int,
        title: String?,
        items: List<Catalog.Item>,
    ) {
        if (items.isEmpty()) return
        content.setGravity(Gravity.TOP)
        ui.heading(
            content,
            title,
            Runnable { CatalogShelves(host).open(title, items, domain) },
            if (domain == 2) 8 else 24,
            12,
            24,
        )
        val strip: HorizontalScrollView = discoveryRail(items)
        strip.setTag(domain)
        content.addView(strip, LinearLayout.LayoutParams(-1, -2))
    }

    fun discoveryRail(items: List<Catalog.Item>): HorizontalScrollView =
        ui.rail(
            16,
            8,
            BiConsumer { row: LinearLayout?, viewport: Float? ->
                val width: Float = IosContentLayout.mediumMusicCard(viewport!!)
                for (item: Catalog.Item in items) {
                    addCarouselTile(row!!, card(item, items, true, MusicCardView.Size.MEDIUM), width)
                }
            },
        )

    private fun addHistoryGrid(items: List<Catalog.Item>) {
        val grid: Mosaic = Mosaic()
        grid.setPadding(ui.dp(16f), ui.dp(8f), ui.dp(16f), ui.dp(12f))
        for (item: Catalog.Item in items) {
            grid.addView(
                card(item, items, false),
                FrameLayout.LayoutParams(-1, -2),
            )
        }
        content.addView(grid, LinearLayout.LayoutParams(-1, -2))
    }

    private fun confirmClear() {
        AlertDialog
            .Builder(host)
            .setTitle("Удалить историю поиска?")
            .setNegativeButton("Отмена", null)
            .setPositiveButton(
                "Удалить",
                DialogInterface.OnClickListener { dialog: DialogInterface?, which: Int ->
                    recents.clear()
                    historyExpanded = false
                    draw()
                    updateBar()
                },
            ).show()
    }

    private fun addSkeleton() {
        content.setGravity(Gravity.TOP)
        val grid: Mosaic = Mosaic()
        grid.setPadding(ui.dp(16f), ui.dp(8f), ui.dp(16f), ui.dp(12f))
        val shapes: IntArray = intArrayOf(0, 1, 2, 1, 1, 2, 1, 1, 2, 0, 1, 1)
        for (i: Int in shapes.indices) {
            val shape: Int = shapes[i]
            val tile: LinearLayout = ui.column()
            val cover: AspectFrame = AspectFrame(if (shape == 1) 1.5f else 1f)
            cover.setBackground(ui.capsule(0x16ffffff, (if (shape == 0) 250 else 8).toFloat()))
            tile.addView(cover, LinearLayout.LayoutParams(-1, -2))
            val bars: Int = if (shape == 0) 1 else 2
            for (j: Int in 0..<bars) {
                val line: View = View(host)
                line.setBackground(ui.capsule(0x16ffffff, 4f))
                val gap: LinearLayout = ui.row()
                if (shape == 0) gap.setGravity(Gravity.CENTER)
                gap.addView(line, LinearLayout.LayoutParams(0, ui.dp(12f), if (j == 0) .8f else .55f))
                gap.addView(View(host), LinearLayout.LayoutParams(0, 1, if (j == 0) .2f else .45f))
                val lineBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
                lineBox.topMargin = ui.dp(5f)
                tile.addView(gap, lineBox)
            }
            grid.addView(tile, FrameLayout.LayoutParams(-1, -2))
        }
        content.addView(grid, LinearLayout.LayoutParams(-1, -2))
    }

    private fun card(
        item: Catalog.Item,
        context: List<Catalog.Item>?,
        remember: Boolean,
        size: MusicCardView.Size? = MusicCardView.Size.SMALL,
    ): View {
        val round: Boolean = SearchEntity.round(item)
        val aspect: Float = if (SearchEntity.poster(item)) 1.5f else 1f
        val artwork: AspectFrame = AspectFrame(aspect)
        val music: Boolean = IosShelfUi.music(item) || "station" == item.type
        val cover: View =
            SearchEntity.artwork(
                host,
                item,
                (
                    if (round) {
                        250
                    } else if (music) {
                        12
                    } else {
                        8
                    }
                ).toFloat(),
            )
        if ("track" == item.type) {
            val trackArt: BackdropSource = BackdropSource(host)
            trackArt.addView(cover, FrameLayout.LayoutParams(-1, -1))
            artwork.addView(trackArt, FrameLayout.LayoutParams(-1, -1))
            val pin: FrameLayout.LayoutParams =
                FrameLayout.LayoutParams(ui.dp(40f), ui.dp(40f), Gravity.BOTTOM or Gravity.LEFT)
            pin.setMargins(ui.dp(6f), 0, 0, ui.dp(6f))
            val button: FrameLayout = trackButton(item, 40, 20, Runnable { play(item, context, remember) })
            artwork.addView(button, pin)
            trackArt.glass(button, 16f, 0x45ffffff, 0x28ffffff)
        } else {
            artwork.addView(cover, FrameLayout.LayoutParams(-1, -1))
        }
        val subtitleText: String = SearchEntity.subtitle(item)
        if (music) {
            val tile: MusicCardView = MusicCardView(host, artwork, item.title, subtitleText, round, checkNotNull(size), null, true)
            tile.setTag(item.key())
            IosShelfUi.pressScale(tile, .97f)
            tile.setOnClickListener(View.OnClickListener { view: View? -> open(item, context, remember) })
            return tile
        }
        val card: LinearLayout = ui.column()
        card.addView(artwork, LinearLayout.LayoutParams(-1, -2))
        val title: TextView = ui.text(item.title, 13f, android.graphics.Color.WHITE, false)
        ui.lines(title, 2)
        if (round) title.setGravity(Gravity.CENTER_HORIZONTAL)
        title.setPadding(0, ui.dp(6f), ui.dp((if (round) 0 else 8).toFloat()), 0)
        card.addView(title, LinearLayout.LayoutParams(-1, -2))
        if (!subtitleText.isEmpty()) {
            val subtitle: TextView = ui.text(subtitleText, 13f, IosShelfUi.SUBTITLE, false)
            ui.lines(subtitle, 1)
            subtitle.setPadding(0, 0, ui.dp((if (round) 0 else 8).toFloat()), 0)
            if (round) subtitle.setGravity(Gravity.CENTER_HORIZONTAL)
            card.addView(subtitle, LinearLayout.LayoutParams(-1, -2))
        }
        card.setTag(item.key())
        IosShelfUi.pressScale(card, .97f)
        card.setOnClickListener(View.OnClickListener { view: View? -> open(item, context, remember) })
        return card
    }

    private var availabilityRows: List<Catalog.Item>? = null

    private fun addResultRow(
        item: Catalog.Item,
        context: List<Catalog.Item>,
        remember: Boolean,
    ) {
        content.setGravity(Gravity.TOP)
        val playTrack: View? =
            if ("track" == item.type) {
                trackButton(item, 32, 16, Runnable { play(item, context, remember) })
            } else {
                null
            }
        if (playTrack != null) backdrop.glass(playTrack, 16f, 0x45ffffff, 0x28ffffff)
        if (category == 2 && context !== availabilityRows) {
            availabilityRows = context
            catalog.loadMovieAvailability(
                context,
                Runnable { host.runOnUiThread(Runnable { host.cinemaAvailabilityChanged() }) },
            )
        }
        val watch: Runnable? =
            if (category == 2 && availableMovie(item)) {
                Runnable {
                    if (remember) recents.remember(item)
                    host.play(item, mutableListOf<Catalog.Item>())
                }
            } else {
                null
            }
        CatalogResultRow.appendSearch(
            host,
            ui,
            content,
            item,
            SearchView.domain(item),
            Runnable { open(item, context, remember) },
            playTrack,
            watch,
        )
    }

    private fun open(
        item: Catalog.Item,
        context: List<Catalog.Item>?,
        remember: Boolean,
    ) {
        if (remember && !item.id.startsWith("qa-search-")) recents.remember(item)
        if ("track" == item.type) {
            host.openSearchTrack(item, context ?: mutableListOf())
        } else {
            host.open(item)
        }
    }

    private val trackButtons: MutableMap<FrameLayout?, Catalog.Item?> =
        WeakHashMap<FrameLayout?, Catalog.Item?>()

    init {
        this.ui = IosShelfUi(host)
        this.catalog = catalog
        this.recents = recents
        this.network = network
        this.play = play
        this.initialCategory = initialCategory
        category = initialCategory
        setTag("Поиск")
        setLayoutDirection(View.LAYOUT_DIRECTION_LTR)
        setBackgroundColor(android.graphics.Color.BLACK)
        val results: BackdropSource = BackdropSource(host)
        this.backdrop = results
        addView(results, FrameLayout.LayoutParams(-1, -1))
        addBackdrop(results, backdrop)

        header = ui.column()
        scroll = ScrollView(host)
        scroll.setVerticalScrollBarEnabled(false)
        scroll.setFillViewport(true)
        scroll.setClipToPadding(false)
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER)
        content = ui.column()
        scroll.addView(content, FrameLayout.LayoutParams(-1, -2))
        results.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        headerShade = ChromeFade.header(this, scroll, ui.dp(56f))
        addView(header, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        bar = ui.row()
        bar.setPadding(ui.dp(16f), 0, ui.dp(16f), ui.dp(12f))
        val back: View =
            ui.icon(
                "iconDropleft",
                "Назад",
                60f,
                24f,
                android.graphics.Color.WHITE,
                Runnable {
                    if (!historyExpanded || !collapseExpandedSection()) close.run()
                },
            )
        back.setBackground(ui.glass())
        val leading: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(60f), ui.dp(60f))
        leading.rightMargin = ui.dp(8f)
        bar.addView(back, leading)

        val lumen: Boolean = DeveloperMenuView.settings(host).getBoolean("lumenInSearch", false)
        field = BottomChromeView.searchField(host, lumen, true)
        field.setId(R.id.search_focused_field)
        query = EditText(host)
        query.setId(R.id.search_query)
        query.setContentDescription("Поисковый запрос")
        query.setText(host.sessionSearchQuery)
        query.setSelection(query.length())
        query.setHintTextColor(0x4dffffff)
        query.setTextColor(android.graphics.Color.WHITE)
        query.setTextSize(18f)
        query.setTypeface(IosAssets.text(host, true))
        query.setSingleLine(true)
        query.setInputType(android.text.InputType.TYPE_CLASS_TEXT)
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI)
        query.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        query.setPadding(ui.dp((if (lumen) 12 else 8).toFloat()), 0, ui.dp(4f), 0)
        query.setOnEditorActionListener(
            OnEditorActionListener { view: TextView?, action: Int, event: android.view.KeyEvent? ->
                if (action != EditorInfo.IME_ACTION_SEARCH) return@OnEditorActionListener false
                hideIme()
                if (scheduled != null) {
                    removeCallbacks(scheduled)
                    scheduled!!.run()
                }
                true
            },
        )
        field.addView(query, LinearLayout.LayoutParams(0, -1, 1f))
        clear =
            ui.icon(
                "iconCross",
                "Стереть запрос",
                24f,
                24f,
                android.graphics.Color.WHITE,
                Runnable {
                    query.setText("")
                    focusQuery()
                },
            )
        clear.setVisibility(View.GONE)
        field.addView(clear)
        bar.addView(field, LinearLayout.LayoutParams(0, ui.dp(60f), 1f))
        addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        results.bindGlassIn(bar)
        scroll.setOnScrollChangeListener(
            View.OnScrollChangeListener { v: View?, x: Int, y: Int, oldX: Int, oldY: Int ->
                if (!restoringScroll && y > oldY && y + scroll.getHeight() >= content.getHeight() - ui.dp(180f)) loadMore()
            },
        )
    }

    private fun trackButton(
        track: Catalog.Item,
        size: Int,
        icon: Int,
        play: Runnable?,
    ): FrameLayout {
        val button: FrameLayout =
            ui.icon(
                "iconPlay",
                "Слушать " + track.title,
                size.toFloat(),
                icon.toFloat(),
                android.graphics.Color.WHITE,
                play,
            )
        button.setBackground(ui.glass())
        trackButtons.put(button, track)
        updateTrackButton(button, track, host.chromeMusic(), host.chromeMusicPlaying())
        return button
    }

    fun refreshTrackPlayback(
        active: Catalog.Item?,
        playing: Boolean,
    ) {
        for (entry: MutableMap.MutableEntry<FrameLayout?, Catalog.Item?> in trackButtons.entries) {
            updateTrackButton(entry.key!!, entry.value!!, active, playing)
        }
    }

    private fun updateTrackButton(
        button: FrameLayout,
        track: Catalog.Item,
        active: Catalog.Item?,
        playing: Boolean,
    ) {
        val pause: Boolean = playing && active != null && active.key() == track.key()
        if (button.isSelected() == pause) return
        button.setSelected(pause)
        IosAssets.apply(button.getChildAt(0) as ImageView, if (pause) "iconPause" else "iconPlay")
        button.setContentDescription((if (pause) "Приостановить " else "Слушать ") + track.title)
    }

    private fun play(
        item: Catalog.Item,
        context: List<Catalog.Item>?,
        remember: Boolean,
    ) {
        if (remember && !item.id.startsWith("qa-search-")) recents.remember(item)
        play.accept(item, context)
    }

    private fun availableMovie(item: Catalog.Item): Boolean = SearchEntity.canWatch(item) || catalog.cachedWatchable(item)

    private fun cancelLookup() {
        generation++
        paging = false
        if (scheduled != null) {
            removeCallbacks(scheduled)
            scheduled = null
        }
        if (inFlight != null) {
            inFlight!!.cancel(true)
            inFlight = null
        }
    }

    private inner class AspectFrame(
        private val aspect: Float,
    ) : FrameLayout(host) {
        override fun onMeasure(
            widthSpec: Int,
            heightSpec: Int,
        ) {
            val width: Int = MeasureSpec.getSize(widthSpec)
            super.onMeasure(
                widthSpec,
                MeasureSpec.makeMeasureSpec(java.lang.Math.round(width * aspect), MeasureSpec.EXACTLY),
            )
        }
    }

    /** iOS MosaicGrid uses fixed index-to-column assignment and independent column heights.  */
    private inner class Mosaic : ViewGroup(host) {
        private var left = IntArray(0)
        private var top = IntArray(0)

        override fun onMeasure(
            widthSpec: Int,
            heightSpec: Int,
        ) {
            val width: Int = MeasureSpec.getSize(widthSpec)
            val fullWidth: Int = kotlin.math.max(0, width - getPaddingLeft() - getPaddingRight())
            val gap: Int = ui.dp(8f)
            val rowGap: Int = ui.dp(16f)
            val columns: Int = IosContentLayout.mosaicColumns(fullWidth, gap, ui.dp(150f))
            val columnWidth: Float = kotlin.math.max(0f, (fullWidth - gap * (columns - 1f)) / columns)
            val heights: IntArray = IntArray(columns)
            left = IntArray(getChildCount())
            top = IntArray(getChildCount())
            var maxBottom: Int = 0
            for (i: Int in 0..<getChildCount()) {
                val column: Int = i % columns
                val child: View = getChildAt(i)
                val start: Int = java.lang.Math.round(column * (columnWidth + gap))
                val end: Int = java.lang.Math.round(column * (columnWidth + gap) + columnWidth)
                child.measure(
                    MeasureSpec.makeMeasureSpec(end - start, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                )
                left[i] = getPaddingLeft() + start
                top[i] = getPaddingTop() + heights[column]
                val bottom: Int = heights[column] + child.getMeasuredHeight()
                heights[column] = bottom + rowGap
                maxBottom = kotlin.math.max(bottom, maxBottom)
            }
            setMeasuredDimension(width, View.resolveSize(maxBottom + getPaddingTop() + getPaddingBottom(), heightSpec))
        }

        override fun onLayout(
            changed: Boolean,
            l: Int,
            t: Int,
            r: Int,
            b: Int,
        ) {
            for (i: Int in 0..<getChildCount()) {
                val child: View = getChildAt(i)
                child.layout(left[i], top[i], left[i] + child.getMeasuredWidth(), top[i] + child.getMeasuredHeight())
            }
        }
    }

    companion object {
        private const val DEBOUNCE_MS: Long = 180
        private const val PAGE_TILES = 24
        private const val FOCUS_HINT = "Поиск по всему"
        private const val RESULT_LIMIT = 45
        private val DOMAINS = arrayOf<String?>("Всё", "Музыка", "Кино", "Книги")
        private val SUBFILTERS =
            arrayOf<Array<String?>?>(
                arrayOf<String?>(),
                arrayOf<String?>("Всё", "Треки", "Альбомы", "Исполнители", "Плейлисты"),
                arrayOf<String?>("Всё", "Можно смотреть"),
                arrayOf<String?>("Всё", "Книги", "Аудиокниги", "Комиксы", "Авторы", "Серии", "Сериалы", "Полки"),
            )
        private val CAROUSEL_FILTERS = arrayOf<String?>("Вся музыка", "Исполнители", "Альбомы", "Плейлисты")
        private val CAROUSEL_TYPES = arrayOf<String?>("", "artist", "album", "playlist")
        private val SUBTYPES =
            arrayOf<Array<String?>?>(
                arrayOf<String?>(),
                arrayOf<String?>("", "track", "album", "artist", "playlist"),
                arrayOf<String?>("", ""),
                arrayOf<String?>("", "book", "audiobook", "comic", "person", "bookseries", "bookserial", "bookshelf"),
            )

        private fun finishedPages(): Array<SearchResults.Page?> {
            val all: Array<SearchResults.Page?> =
                arrayOfNulls<SearchResults.Page>(SearchResults.SOURCES)
            java.util.Arrays.fill(
                all,
                SearchResults.Page(
                    mutableListOf<Catalog.Item>(),
                    false,
                ),
            )
            return all
        }

        private fun domain(item: Catalog.Item): Int = SearchResults.domain(item)
    }
}
