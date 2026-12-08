package org.vibeorg.yaps

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.DialogInterface
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Shader
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.text.Html
import android.text.TextUtils
import android.view.GestureDetector
import android.view.GestureDetector.SimpleOnGestureListener
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.View.OnLayoutChangeListener
import android.view.View.OnTouchListener
import android.view.ViewTreeObserver.OnPreDrawListener
import android.view.ViewTreeObserver.OnWindowFocusChangeListener
import android.view.Window
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.SeekBar.OnSeekBarChangeListener
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.vibeorg.yaps.ReaderScreen.ReaderPanelBackground
import org.vibeorg.yaps.ReaderScreen.ReadingText
import org.vibeorg.yaps.ReaderScreen.Tool
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.regex.Matcher

internal class ReaderScreen private constructor(
    private val activity: MainActivity,
    private val catalog: Catalog,
    private val book: Catalog.Item,
    private val artwork: Artwork?,
    private val isSaved: java.util.function.Predicate<Catalog.Item?>?,
    private val toggleSaved: java.util.function.Consumer<Catalog.Item?>?,
    private val media: MediaController?,
) {
    private val dialog: Dialog
    private val prefs: SharedPreferences
    private val positionKey: String
    private val icons: MutableList<ImageButton> = ArrayList<ImageButton>()
    private val hasMusic: Boolean
    private val handler = android.os.Handler(Looper.getMainLooper())
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val saveTask = Runnable { this.savePosition() }
    private var root: FrameLayout? = null
    private var toolbar: LinearLayout? = null
    private var bottomBar: LinearLayout? = null
    private var mini: LinearLayout? = null
    private var scrim: View? = null
    private var lowerScrim: View? = null
    private var title: TextView? = null
    private var author: TextView? = null
    private var content: TextView? = null
    private var kind: TextView? = null
    private var progress: TextView? = null
    private var remaining: TextView? = null
    private var scroll: ScrollView? = null
    private var navigator: SeekBar? = null
    private var favorite: ImageButton? = null
    private var night: Boolean
    private var chromeShown = false
    private var loaded = false
    private var completeText = false
    private var restoring = false
    private var dragging = false
    private var miniExpanded = false
    private var miniThrown = false
    private var intro: Runnable? = null
    private var miniCover: ImageView? = null
    private var miniTitle: TextView? = null
    private var miniPlay: ImageButton? = null
    private var miniKey = ""
    private var words = 0
    private var fontSize: Int
    private var restoreTarget = 0
    private var restoreListener: OnPreDrawListener? = null

    internal enum class Tool {
        CONTENTS,
        SEARCH,
    }

    private var openingTool: Tool? = null

    init {
        hasMusic = media != null && media.current() != null && (
            "audiobook" == media.current()?.type ||
                (media.isPlaying && "track" == media.current()?.type)
        )
        dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        prefs = activity.sessionPreferences("reader")
        positionKey = "position:" + book.type + ":" + book.id
        night = prefs.getBoolean("night", true)
        fontSize = prefs.getInt("font_size", ReaderScreen.DEFAULT_FONT_SIZE)
    }

    private fun open() {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setOnDismissListener(
            DialogInterface.OnDismissListener { d: DialogInterface? ->
                handler.removeCallbacksAndMessages(null)
                savePosition()
                activity.collectionReadingChanged()
                worker.shutdownNow()
            },
        )
        root = FrameLayout(activity)
        root!!.setId(R.id.book_reader)
        root!!.setBackgroundColor(if (night) android.graphics.Color.BLACK else ReaderScreen.PAPER)

        scroll = ScrollView(activity)
        scroll!!.setVerticalScrollBarEnabled(false)
        scroll!!.setFillViewport(true)
        root!!.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        val page: FrameLayout = FrameLayout(activity)
        scroll!!.addView(page, FrameLayout.LayoutParams(-1, -2))
        content = text("", fontSize)
        styleContent()
        val contentSlot: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        page.addView(content, contentSlot)
        page.addOnLayoutChangeListener(
            OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, oldL: Int, oldT: Int, oldR: Int, oldB: Int ->
                val width: Int = kotlin.math.min(dp(760f), r - l)
                if (width > 0 && contentSlot.width != width) {
                    contentSlot.width = width
                    content!!.setLayoutParams(contentSlot)
                }
            },
        )

        val wikiSource: Uri = Uri.parse(book.source)
        val source: Uri =
            if (ReaderScreen.isWikisourceArticle(wikiSource)) wikiSource else Uri.parse(book.url)
        scrim = View(activity)
        scrim!!.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        root!!.addView(scrim, FrameLayout.LayoutParams(-1, dp(153f), Gravity.TOP))
        lowerScrim = View(activity)
        root!!.addView(
            lowerScrim,
            FrameLayout.LayoutParams(-1, dp((if (hasMusic) 232 else 172).toFloat()), Gravity.BOTTOM),
        )
        buildToolbar(source)
        buildBottom()
        bottomBar!!.addOnLayoutChangeListener(
            OnLayoutChangeListener {
                v: View?,
                l: Int,
                t: Int,
                r: Int,
                b: Int,
                oldL: Int,
                oldT: Int,
                oldR: Int,
                oldB: Int,
                ->
                updateFooterShade()
            },
        )
        root!!.addOnLayoutChangeListener(
            OnLayoutChangeListener {
                v: View?,
                l: Int,
                t: Int,
                r: Int,
                b: Int,
                oldL: Int,
                oldT: Int,
                oldR: Int,
                oldB: Int,
                ->
                updateFooterShade()
            },
        )
        if (hasMusic) buildMini()

        val tap: GestureDetector =
            GestureDetector(
                activity,
                object : SimpleOnGestureListener() {
                    override fun onDown(event: MotionEvent): Boolean = true

                    override fun onSingleTapUp(event: MotionEvent): Boolean {
                        setChrome(!chromeShown)
                        return true
                    }

                    override fun onScroll(
                        down: MotionEvent?,
                        event: MotionEvent,
                        x: Float,
                        y: Float,
                    ): Boolean {
                        if (kotlin.math.abs(y) > dp(3f)) setChrome(false)
                        return false
                    }
                },
            )
        scroll!!.setOnTouchListener(
            OnTouchListener { v: View?, event: MotionEvent? ->
                tap.onTouchEvent(event!!)
                false
            },
        )
        content!!.setOnTouchListener(OnTouchListener { v: View?, event: MotionEvent? -> false })
        scroll!!.setOnScrollChangeListener(
            View.OnScrollChangeListener {
                v: View?,
                x: Int,
                y: Int,
                oldX: Int,
                oldY: Int,
                ->
                updateProgress()
            },
        )

        dialog.setContentView(root!!)
        val window: Window = dialog.getWindow()!!
        window.setBackgroundDrawableResource(android.R.color.black)
        window.setStatusBarColor(android.graphics.Color.TRANSPARENT)
        window.setNavigationBarColor(android.graphics.Color.BLACK)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            val bars: WindowInsetsController? = window.getInsetsController()
            if (bars != null) {
                bars.setSystemBarsAppearance(
                    0,
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                        or WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                )
            }
        } else {
            window.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE,
            )
        }
        root!!.setOnApplyWindowInsetsListener(
            View.OnApplyWindowInsetsListener { v: View?, insets: android.view.WindowInsets? ->
                val bottom: Int = insets!!.getSystemWindowInsetBottom()
                val slot: FrameLayout.LayoutParams = toolbar!!.getLayoutParams() as FrameLayout.LayoutParams
                slot.topMargin = kotlin.math.max(dp(49f), insets.getSystemWindowInsetTop())
                toolbar!!.setLayoutParams(slot)
                scrim!!.getLayoutParams().height = slot.topMargin + slot.height + dp(56f)
                scrim!!.requestLayout()
                val footer: FrameLayout.LayoutParams = bottomBar!!.getLayoutParams() as FrameLayout.LayoutParams
                footer.bottomMargin = kotlin.math.max(dp(32f), bottom + dp(8f))
                bottomBar!!.setLayoutParams(footer)
                insets
            },
        )
        dialog.show()
        applyTheme()
        window.setLayout(-1, -1)
        setChrome(false)
        intro = Runnable { setChrome(true) }
        handler.postDelayed(intro!!, 350)
        worker.execute(
            Runnable {
                val result: ReadingText = loadText(source)
                handler.post(Runnable { render(result) })
            },
        )
    }

    private fun buildToolbar(source: Uri) {
        toolbar = horizontal()
        val layout: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, dp(48f), Gravity.TOP)
        layout.setMargins(dp(12f), dp(49f), dp(12f), 0)
        root!!.addView(toolbar, layout)
        toolbar!!.addView(icon("iconCross", "Закрыть", true, Runnable { dialog.dismiss() }))
        val cover: View = activity.art(book, 0f)
        val coverSlot: LinearLayout.LayoutParams = LinearLayout.LayoutParams(dp(28f), dp(40f))
        coverSlot.setMargins(dp(4f), 0, dp(8f), 0)
        toolbar!!.addView(BookFigure(activity, cover, 2f), coverSlot)

        val labels: LinearLayout = LinearLayout(activity)
        labels.setOrientation(LinearLayout.VERTICAL)
        title = text(book.title, 18)
        title!!.setTypeface(IosAssets.text(activity, true))
        singleLine(title!!)
        labels.addView(title)
        author = text(book.subtitle, 15)
        singleLine(author!!)
        labels.addView(author)
        toolbar!!.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        favorite = icon("iconAdd", "Добавить", true, null)
        favorite!!.setOnClickListener(
            View.OnClickListener { v: View? ->
                if (toggleSaved != null) toggleSaved.accept(book)
                updateFavorite()
            },
        )
        updateFavorite()
        toolbar!!.addView(favorite)
        val more: ImageButton = icon("iconMore", "Ещё", true, null)
        more.setOnClickListener(View.OnClickListener { v: View? -> showOptions(source) })
        toolbar!!.addView(more)
    }

    private fun buildBottom() {
        bottomBar = LinearLayout(activity)
        bottomBar!!.setOrientation(LinearLayout.VERTICAL)
        val slot: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        slot.setMargins(dp(24f), 0, dp(24f), dp(32f))
        root!!.addView(bottomBar, slot)
        val chapter: LinearLayout = horizontal()
        kind = text("Аннотация", 18)
        chapter.addView(kind)
        val chevron: ImageView = ImageView(activity)
        IosAssets.apply(chevron, "iconChevronRight")
        chevron.setColorFilter(IosShelfUi.SUBTITLE, android.graphics.PorterDuff.Mode.SRC_IN)
        chapter.addView(chevron, LinearLayout.LayoutParams(dp(16f), dp(16f)))
        chapter.setMinimumHeight(dp(24f))
        chapter.setOnClickListener(View.OnClickListener { v: View? -> contents() })
        bottomBar!!.addView(chapter)

        val captions: LinearLayout = horizontal()
        progress = text("0 %", 13)
        captions.addView(progress)
        remaining = text("", 13)
        val timeSlot: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, -2)
        timeSlot.leftMargin = dp(3f)
        captions.addView(remaining, timeSlot)
        val captionsSlot: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, dp(16f))
        captionsSlot.topMargin = dp(12f)
        bottomBar!!.addView(captions, captionsSlot)

        navigator = SeekBar(activity)
        navigator!!.setContentDescription("Положение в тексте")
        navigator!!.setMax(ReaderScreen.PROGRESS_MAX)
        navigator!!.setEnabled(false)
        navigator!!.setThumb(ColorDrawable(android.graphics.Color.TRANSPARENT))
        navigator!!.setThumbOffset(0)
        navigator!!.setPadding(0, 0, 0, 0)
        navigator!!.setSplitTrack(false)
        val track: LayerDrawable =
            LayerDrawable(
                arrayOf<Drawable>(
                    round(0x30ffffff, 4),
                    ClipDrawable(round(ReaderScreen.ACCENT, 4), Gravity.START, ClipDrawable.HORIZONTAL),
                ),
            )
        track.setId(0, android.R.id.background)
        track.setId(1, android.R.id.progress)
        for (i: Int in 0..1) {
            track.setLayerHeight(i, dp(8f))
            track.setLayerGravity(i, Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL)
        }
        navigator!!.setProgressDrawable(track)
        bottomBar!!.addView(navigator, LinearLayout.LayoutParams(-1, dp(28f)))
        navigator!!.setOnSeekBarChangeListener(
            object : OnSeekBarChangeListener {
                override fun onProgressChanged(
                    bar: SeekBar?,
                    value: Int,
                    fromUser: Boolean,
                ) {
                    if (fromUser) move(value)
                }

                override fun onStartTrackingTouch(bar: SeekBar?) {
                    dragging = true
                }

                override fun onStopTrackingTouch(bar: SeekBar?) {
                    dragging = false
                    updateProgress()
                }
            },
        )

        val controls: LinearLayout = horizontal()
        controls.addOnLayoutChangeListener(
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
                val width: Int = right - left
                val buttonWidth: Int = kotlin.math.min(dp(48f), width / 4)
                val side: Int = kotlin.math.min(dp(32f), (width - 4 * buttonWidth) / 2)
                if (controls.getPaddingLeft() != side) controls.setPadding(side, 0, side, 0)
                var i: Int = 0
                while (i < controls.getChildCount()) {
                    val button: View = controls.getChildAt(i)
                    if (button.getLayoutParams().width != buttonWidth) {
                        button.getLayoutParams().width = buttonWidth
                        button.requestLayout()
                    }
                    i += 2
                }
            },
        )
        controls.setPadding(dp(32f), 0, dp(32f), 0)
        addReaderButton(controls, icon("iconPencil", "Заметки", false, Runnable { this.editNote() }))
        addReaderButton(
            controls,
            icon("iconBookmarkPlain", "Закладки", false, Runnable { this.bookmarks() }),
        )
        addReaderButton(controls, icon("iconFontSize", "Шрифт", false, Runnable { this.fontSettings() }))
        addReaderButton(
            controls,
            icon("iconSearch", "Поиск по тексту", false, Runnable { this.findInText() }),
        )
        bottomBar!!.addView(controls, LinearLayout.LayoutParams(-1, dp(48f)))
    }

    private fun buildMini() {
        mini = horizontal()
        mini!!.setBackground(round(-0x1edee3db, 32))
        mini!!.setElevation(dp(3f).toFloat())
        mini!!.setClipToOutline(true)
        val miniSlot: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(
                dp(60f),
                dp(60f),
                Gravity.BOTTOM or Gravity.END,
            )
        miniSlot.setMargins(dp(24f), 0, dp(24f), dp(40f))
        root!!.addView(mini, miniSlot)
        miniCover = ImageView(activity)
        miniCover!!.setScaleType(ImageView.ScaleType.CENTER_CROP)
        miniCover!!.setBackground(round(-0xdee2dd, 26))
        miniCover!!.setClipToOutline(true)
        mini!!.setPadding(dp(4f), 0, dp(4f), 0)
        mini!!.addView(miniCover, LinearLayout.LayoutParams(dp(52f), dp(52f)))
        miniTitle = text("", 15)
        miniTitle!!.setTextColor(android.graphics.Color.WHITE)
        singleLine(miniTitle!!)
        miniTitle!!.setPadding(dp(8f), 0, dp(8f), 0)
        mini!!.addView(miniTitle, LinearLayout.LayoutParams(0, -2, 1f))
        miniPlay =
            icon(
                "iconPause",
                "Пауза",
                false,
                Runnable {
                    media!!.toggle()
                    updateMini()
                },
            )
        mini!!.addView(miniPlay)
        updateMini()
        root!!.getViewTreeObserver().addOnWindowFocusChangeListener(
            OnWindowFocusChangeListener { focused: Boolean ->
                if (focused && !miniThrown) updateMini()
            },
        )
        mini!!.setOnClickListener(
            View.OnClickListener { v: View? ->
                if (miniExpanded) {
                    media!!.showPlayer()
                } else {
                    sizeMini(true)
                }
            },
        )
        mini!!.setOnTouchListener(
            object : OnTouchListener {
                private var downX = 0f
                private var downY = 0f

                override fun onTouch(
                    view: View,
                    event: MotionEvent,
                ): Boolean {
                    val dx: Float = event.getRawX() - downX
                    when (event.getActionMasked()) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = event.getRawX()
                            downY = event.getRawY()
                            return true
                        }

                        MotionEvent.ACTION_MOVE -> {
                            if (!miniExpanded && dx > dp(10f)) mini!!.setTranslationX(dx)
                            return true
                        }

                        MotionEvent.ACTION_UP -> {
                            val dy: Float = event.getRawY() - downY
                            if (!miniExpanded && dx > dp(40f) && dx > kotlin.math.abs(dy)) {
                                miniThrown = true
                                mini!!.setVisibility(View.GONE)
                                updateFooterShade()
                                styleContent()
                            } else if (miniExpanded && kotlin.math.abs(dx) >=
                                kotlin.math.max(
                                    dp(24f).toFloat(),
                                    .3f * (view.getWidth() - dp(52f)),
                                ) && kotlin.math.abs(dx) > kotlin.math.abs(dy)
                            ) {
                                media!!.stepTrack(if (dx > 0) -1 else 1)
                                updateMini()
                            } else if (kotlin.math.abs(dx) < dp(10f) && kotlin.math.abs(dy) < dp(10f)) {
                                view.performClick()
                            }
                            mini!!.setTranslationX(0f)
                            return true
                        }

                        MotionEvent.ACTION_CANCEL -> {
                            mini!!.setTranslationX(0f)
                            return true
                        }

                        else -> {
                            return false
                        }
                    }
                }
            },
        )
    }

    private fun sizeMini(expanded: Boolean) {
        miniExpanded = expanded
        val position: FrameLayout.LayoutParams = mini!!.getLayoutParams() as FrameLayout.LayoutParams
        position.width = if (expanded) -1 else dp(60f)
        position.bottomMargin = dp((if (chromeShown) 172 else 40).toFloat())
        mini!!.setLayoutParams(position)
        miniTitle!!.setVisibility(if (expanded) View.VISIBLE else View.GONE)
        miniPlay!!.setVisibility(if (expanded) View.VISIBLE else View.GONE)
        updateMini()
    }

    private fun updateMini() {
        var current: Catalog.Item? = media!!.current()
        if (current == null) return
        if ("audiobook" == current.type) current = media.audiobookEdition()
        if (!(current.key() == miniKey)) {
            val key: String = IosAssets.artworkKey(current)
            if (key.isEmpty() || !IosAssets.apply(checkNotNull(miniCover), key)) IosAssets.apply(checkNotNull(miniCover), "mockPlayerCover")
            if (artwork != null && current.image.startsWith("https://")) artwork.load(current.image, checkNotNull(miniCover))
            miniKey = current.key()
            miniTitle!!.setText(current.title)
        }
        val playing: Boolean = media.isPlaying
        IosAssets.apply(checkNotNull(miniPlay), if (playing) "iconPause" else "iconPlay")
        miniPlay!!.setContentDescription(if (playing) "Пауза" else "Играть")
        mini!!.setContentDescription((if (miniExpanded) "Открыть плеер, " else "Развернуть плеер, ") + current.title)
    }

    private fun updateFooterShade() {
        if (root!!.getHeight() == 0 || bottomBar!!.getHeight() == 0) return
        // Text size, navigation insets and the mini player all change the footer height.
        // Start fading into the page above the first label rather than underneath it.
        var solid: Int = root!!.getHeight() - bottomBar!!.getTop() + dp(6f)
        if (hasMusic && !miniThrown) solid = kotlin.math.max(solid, dp(208f))
        val full: Int = solid + dp(44f)
        val params: FrameLayout.LayoutParams = lowerScrim!!.getLayoutParams() as FrameLayout.LayoutParams
        if (params.height != full) {
            params.height = full
            lowerScrim!!.setLayoutParams(params)
        }
    }

    private fun setChrome(show: Boolean) {
        if (intro != null) {
            handler.removeCallbacks(intro!!)
            intro = null
        }
        if (chromeShown == show && toolbar!!.getVisibility() == (if (show) View.VISIBLE else View.INVISIBLE)) return
        chromeShown = show
        val animate: Boolean = root!!.isLaidOut() && android.animation.ValueAnimator.areAnimatorsEnabled()
        for (part: View in arrayOf<View>(toolbar!!, scrim!!, lowerScrim!!, bottomBar!!)) {
            part.animate().cancel()
            val travel: Int =
                if (part === toolbar) {
                    -dp(93f)
                } else if (part === bottomBar) {
                    dp(172f)
                } else {
                    0
                }
            if (!animate) {
                part.setVisibility(if (show) View.VISIBLE else View.INVISIBLE)
                part.setAlpha((if (show) 1 else 0).toFloat())
                part.setTranslationY((if (show) 0 else travel).toFloat())
                continue
            }
            part.setVisibility(View.VISIBLE)
            part
                .animate()
                .alpha((if (show) 1 else 0).toFloat())
                .translationY((if (show) 0 else travel).toFloat())
                .setDuration(400)
                .withEndAction(
                    Runnable {
                        if (!chromeShown) part.setVisibility(View.INVISIBLE)
                    },
                ).start()
        }
        if (hasMusic && !miniThrown) sizeMini(show)
    }

    private fun styleContent() {
        content!!.setTypeface(IosAssets.text(activity, false))
        content!!.setPadding(dp(24f), dp(139f), dp(24f), dp((if (hasMusic && !miniThrown) 124 else 58).toFloat()))
        content!!.setIncludeFontPadding(false)
        val target: Int = java.lang.Math.round(content!!.getTextSize() * (24f / 18f))
        if (Build.VERSION.SDK_INT >= 28) {
            content!!.setLineHeight(target)
        } else {
            content!!.setLineSpacing((target - content!!.getPaint().getFontMetricsInt(null)).toFloat(), 1f)
        }
    }

    private fun showOptions(source: Uri) {
        val options: ActionSheet = ActionSheet(activity)
        options.group(
            ActionSheet.Entry("iconList", "Оглавление", Runnable { this.contents() }),
            ActionSheet.Entry(
                "iconSearch",
                "Поиск по книге",
                Runnable { this.findInText() },
            ),
            ActionSheet.Entry(
                "iconFontSize",
                if (night) "Светлая тема" else "Тёмная тема",
                Runnable { this.toggleNight() },
            ),
        )
        if ("https" == source.getScheme()) {
            options.group(
                ActionSheet.Entry(
                    "iconCircleInfo",
                    "Открыть источник",
                    Runnable { openSource(source) },
                ),
            )
        }
        options.show(dialog.getWindow())
    }

    private fun contents() {
        val sheet: ActionSheet = ActionSheet(activity)
        val chapters: MutableList<ActionSheet.Entry?> =
            ArrayList<ActionSheet.Entry?>()
        val body: String = content!!.getText().toString()
        val marks: Matcher =
            java.util.regex.Pattern
                .compile("(?m)^(?:[IVXLCDM]{1,8}\\.?|[0-9]{1,3}\\.?|(?:Глава|Часть|Раздел) [^\\n]{1,60})$")
                .matcher(body)
        while (marks.find()) {
            val index: Int = marks.start()
            var title: String = marks.group()
            if (title.matches("[0-9IVXLCDM]+\\.?".toRegex())) title = "Глава " + title
            chapters.add(
                ActionSheet.Entry(
                    "iconBook",
                    title,
                    Runnable {
                        if (content!!.getLayout() != null) {
                            val line: Int = content!!.getLayout().getLineForOffset(index)
                            scroll!!.scrollTo(0, content!!.getLayout().getLineTop(line))
                        }
                    },
                ),
            )
        }
        if (chapters.isEmpty()) {
            chapters.add(
                ActionSheet.Entry(
                    "iconBook",
                    book.title,
                    Runnable { move(0) },
                ),
            )
        }
        sheet.group(*chapters.toTypedArray<ActionSheet.Entry?>())
        sheet.show(dialog.getWindow())
    }

    private fun updateFavorite() {
        val added: Boolean = isSaved != null && isSaved.test(book)
        IosAssets.transitionIcon(checkNotNull(favorite), if (added) "iconDone" else "iconAdd")
        favorite!!.setSelected(added)
        favorite!!.setContentDescription(if (added) "Убрать из Моего" else "Добавить")
    }

    private fun editNote() {
        val entry: EditText = EditText(activity)
        val key: String = "note:" + book.key()
        entry.setText(prefs.getString(key, ""))
        AlertDialog
            .Builder(activity)
            .setTitle("Заметки")
            .setView(entry)
            .setPositiveButton(
                "Сохранить",
                DialogInterface.OnClickListener { d: DialogInterface?, button: Int ->
                    prefs.edit().putString(key, entry.getText().toString()).apply()
                },
            ).setNegativeButton("Отмена", null)
            .show()
    }

    private fun bookmarks() {
        val key: String = "bookmark:" + book.key()
        val value: Int = prefs.getInt(key, -1)
        val options: AlertDialog.Builder =
            AlertDialog
                .Builder(activity)
                .setTitle("Закладки")
                .setPositiveButton(
                    "Запомнить место",
                    DialogInterface.OnClickListener { d: DialogInterface?, button: Int ->
                        prefs.edit().putInt(key, scrollFraction()).apply()
                    },
                )
        if (value >= 0) {
            options
                .setMessage("Сохранено на " + java.lang.Math.round(value / 10f) + " %")
                .setNeutralButton(
                    "Перейти",
                    DialogInterface.OnClickListener { d: DialogInterface?, button: Int -> move(value) },
                ).setNegativeButton(
                    "Удалить",
                    DialogInterface.OnClickListener { d: DialogInterface?, button: Int ->
                        prefs.edit().remove(key).apply()
                    },
                )
        }
        options.show()
    }

    private fun findInText() {
        val query: EditText = EditText(activity)
        query.setSingleLine()
        AlertDialog
            .Builder(activity)
            .setTitle("Поиск по тексту")
            .setView(query)
            .setPositiveButton(
                "Найти",
                DialogInterface.OnClickListener { d: DialogInterface?, button: Int ->
                    val term: String =
                        query
                            .getText()
                            .toString()
                            .trim { it <= ' ' }
                            .lowercase()
                    if (term.isEmpty() || content!!.getLayout() == null) return@OnClickListener
                    val index: Int =
                        content!!
                            .getText()
                            .toString()
                            .replace('\u00a0', ' ')
                            .lowercase()
                            .indexOf(term)
                    if (index < 0) {
                        Toast.makeText(activity, "Совпадений нет", Toast.LENGTH_SHORT).show()
                        return@OnClickListener
                    }
                    val line: Int = content!!.getLayout().getLineForOffset(index)
                    scroll!!.smoothScrollTo(0, content!!.getLayout().getLineTop(line))
                },
            ).setNegativeButton("Отмена", null)
            .show()
    }

    private fun fontSettings() {
        AlertDialog
            .Builder(activity)
            .setTitle("Шрифт")
            .setMessage("Размер " + fontSize)
            .setPositiveButton(
                "Увеличить",
                DialogInterface.OnClickListener { d: DialogInterface?, button: Int -> resize(2) },
            ).setNegativeButton(
                "Уменьшить",
                DialogInterface.OnClickListener { d: DialogInterface?, button: Int -> resize(-2) },
            ).setNeutralButton("Готово", null)
            .show()
    }

    private fun singleLine(view: TextView) {
        view.setSingleLine()
        view.setEllipsize(TextUtils.TruncateAt.END)
    }

    private fun horizontal(): LinearLayout {
        val row: LinearLayout = LinearLayout(activity)
        row.setGravity(Gravity.CENTER_VERTICAL)
        return row
    }

    private fun addReaderButton(
        parent: LinearLayout,
        child: ImageButton?,
    ) {
        if (parent.getChildCount() > 0) {
            parent.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
        }
        parent.addView(child, LinearLayout.LayoutParams(dp(48f), dp(48f)))
    }

    private fun icon(
        key: String?,
        label: String?,
        glass: Boolean,
        action: Runnable?,
    ): ImageButton {
        val button: ImageButton = ImageButton(activity)
        button.setLayoutParams(LinearLayout.LayoutParams(dp(48f), dp(48f)))
        button.setScaleType(ImageView.ScaleType.FIT_CENTER)
        button.setBackground(
            RippleDrawable(
                ColorStateList.valueOf(0x50ffffff),
                if (glass) InsetDrawable(round(0x26ffffff, 24), dp(4f)) else null,
                round(android.graphics.Color.WHITE, 24),
            ),
        )
        // Set this after the inset drawable, which otherwise replaces ImageButton's padding.
        // The chrome M glyph occupies 20 dp in a 48 dp touch target.
        val inset: Int = dp((if (glass) 14 else 12).toFloat())
        button.setPadding(inset, inset, inset, inset)
        IosAssets.apply(button, key)
        button.setColorFilter(android.graphics.Color.WHITE)
        button.setContentDescription(label)
        if (action != null) {
            button.setOnClickListener(
                View.OnClickListener { v: View? ->
                    v!!.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    action.run()
                },
            )
        }
        icons.add(button)
        return button
    }

    private fun round(
        color: Int,
        radius: Int,
    ): GradientDrawable {
        val drawable: GradientDrawable = GradientDrawable()
        drawable.setCornerRadius(dp(radius.toFloat()).toFloat())
        drawable.setColor(color)
        return drawable
    }

    private fun loadText(source: Uri): ReadingText {
        val downloaded: String = activity.downloadedBookText(book)
        if (!downloaded.isEmpty()) {
            return ReadingText(
                if (OpenMedia.hasBook(book)) "Полный текст" else "Скачанный фрагмент",
                ReaderScreen.plainText(downloaded),
            )
        }
        val local: String = OpenMedia.bookText(activity, book)
        if (!local.isEmpty()) return ReadingText("Полный текст", local)
        val excerpt: String = OpenMedia.bookExcerpt(activity, book)
        if (!excerpt.isEmpty()) return ReadingText("Фрагмент", excerpt)
        if (ReaderScreen.isWikisourceArticle(source)) {
            try {
                val wiki: String = ReaderScreen.fetchWikisource(source)
                if (!wiki.isEmpty()) return ReadingText("Викитека", wiki)
            } catch (ignored: java.lang.Exception) {
                // Offline descriptions remain available if the source cannot be reached.
            }
        }
        var annotation: String?
        try {
            annotation = catalog.read(book)
        } catch (e: java.lang.Exception) {
            annotation = book.description
        }
        if (!book.text.isEmpty()) {
            val label: String = if (book.id.startsWith("demo-reader")) "Демонстрационный текст" else "Аннотация"
            return ReadingText(
                label,
                ReaderScreen.plainText(if (annotation == null) book.text else annotation),
            )
        }
        var body: String = if (annotation == null) "" else ReaderScreen.plainText(annotation)
        if (body.isEmpty()) body = BookDescriptions.synopsis(book, "")
        return if (body.isEmpty()) {
            ReadingText("Текст недоступен", "Для этой книги пока нет доступного текста.")
        } else {
            ReadingText("Аннотация", body)
        }
    }

    private fun render(result: ReadingText) {
        if (!dialog.isShowing() || activity.isDestroyed()) return
        kind!!.setText(result.label)
        var text: String = result.text
        completeText =
            "Полный текст" == result.label || ("Викитека" == result.label && text.length <= ReaderScreen.MAX_TEXT_LENGTH)
        prefs.edit().putBoolean("partial:" + book.key(), !completeText).apply()
        if (!OpenMedia.hasBook(book) && text.length > ReaderScreen.MAX_TEXT_LENGTH) {
            val lastBreak: Int = text.lastIndexOf('\n', ReaderScreen.MAX_TEXT_LENGTH)
            val end: Int =
                if (lastBreak >= ReaderScreen.MAX_TEXT_LENGTH - 2000) lastBreak else ReaderScreen.MAX_TEXT_LENGTH
            text = text.substring(0, end) + "\n\nПродолжение доступно в источнике."
        }
        restoreAfterLayout(prefs.getInt(positionKey, 0))
        content!!.setText(text)
        words =
            if (text.isEmpty()) {
                0
            } else {
                text
                    .trim { it <= ' ' }
                    .replace('\u00a0', ' ')
                    .split("\\s+".toRegex())
                    .dropLastWhile { it.isEmpty() }
                    .toTypedArray()
                    .size
            }
        loaded = true
        val tool: Tool? = openingTool
        openingTool = null
        if (tool != null) {
            content!!.post(
                Runnable {
                    if (!dialog.isShowing()) return@Runnable
                    setChrome(true)
                    if (tool == Tool.SEARCH) {
                        findInText()
                    } else {
                        contents()
                    }
                },
            )
        }
    }

    private fun openSource(source: Uri?) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, source))
        } catch (e: ActivityNotFoundException) {
            kind!!.setText("Нет приложения для открытия источника")
        }
    }

    private fun resize(delta: Int) {
        val savedProgress: Int = if (restoring) restoreTarget else scrollFraction()
        fontSize =
            kotlin.math.max(
                ReaderScreen.MIN_FONT_SIZE,
                kotlin.math.min(ReaderScreen.MAX_FONT_SIZE, fontSize + delta),
            )
        prefs.edit().putInt("font_size", fontSize).apply()
        restoreAfterLayout(savedProgress)
        content!!.setTextSize(fontSize.toFloat())
        styleContent()
    }

    private fun restoreAfterLayout(target: Int) {
        restoring = true
        restoreTarget = target
        if (restoreListener != null) return
        restoreListener =
            OnPreDrawListener {
                scroll!!.getViewTreeObserver().removeOnPreDrawListener(restoreListener)
                restoreListener = null
                move(restoreTarget)
                restoring = false
                updateProgress()
                true
            }
        scroll!!.getViewTreeObserver().addOnPreDrawListener(restoreListener)
    }

    private fun toggleNight() {
        night = !night
        prefs.edit().putBoolean("night", night).apply()
        applyTheme()
    }

    private fun applyTheme() {
        val page: Int = if (night) android.graphics.Color.BLACK else ReaderScreen.PAPER
        val main: Int = if (night) android.graphics.Color.WHITE else ReaderScreen.INK
        root!!.setBackgroundColor(page)
        title!!.setTextColor(main)
        kind!!.setTextColor(main)
        progress!!.setTextColor(main)
        author!!.setTextColor(if (night) -0x7f000001 else -0x7fd6dbea)
        remaining!!.setTextColor(if (night) -0x7f000001 else -0x7fd6dbea)
        content!!.setTextColor(if (night) -0x33000001 else ReaderScreen.INK)
        for (button: ImageButton in icons) button.setColorFilter(if (button === miniPlay) android.graphics.Color.WHITE else main)
        scrim!!.setBackground(ReaderPanelBackground(page, true, dp(56f)))
        lowerScrim!!.setBackground(ReaderPanelBackground(page, false, dp(44f)))
        dialog.getWindow()!!.setNavigationBarColor(page)
        if (Build.VERSION.SDK_INT >= 30) {
            val bars: WindowInsetsController? = dialog.getWindow()!!.getInsetsController()
            val light: Int =
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            if (bars != null) bars.setSystemBarsAppearance(if (night) 0 else light, light)
        } else {
            val decor: View = dialog.getWindow()!!.getDecorView()
            val light: Int = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            decor.setSystemUiVisibility((decor.getSystemUiVisibility() and light.inv()) or (if (night) 0 else light))
        }
    }

    /** A solid surface behind the controls and a fading edge towards the text.  */
    private class ReaderPanelBackground(
        private val paper: Int,
        private val top: Boolean,
        private val tail: Int,
    ) : Drawable() {
        private val paint = android.graphics.Paint(android.graphics.Paint.DITHER_FLAG)

        override fun onBoundsChange(r: android.graphics.Rect) {
            val clear: Int = paper and 0x00ffffff
            if (r.height() > 0) {
                paint.setShader(
                    android.graphics.LinearGradient(
                        0f,
                        (if (top) r.top else r.bottom).toFloat(),
                        0f,
                        (if (top) r.bottom else r.top).toFloat(),
                        intArrayOf(paper, paper, clear),
                        floatArrayOf(0f, kotlin.math.max(0f, 1 - tail / r.height().toFloat()), 1f),
                        android.graphics.Shader.TileMode.CLAMP,
                    ),
                )
            }
        }

        override fun draw(canvas: android.graphics.Canvas) {
            canvas.drawRect(getBounds(), paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.setAlpha(alpha)
            invalidateSelf()
        }

        override fun setColorFilter(filter: android.graphics.ColorFilter?) {
            paint.setColorFilter(filter)
            invalidateSelf()
        }

        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun scrollRange(): Int {
        val child: View = scroll!!.getChildAt(0)
        return kotlin.math.max(0, child.getHeight() - scroll!!.getHeight())
    }

    private fun scrollFraction(): Int {
        val range: Int = scrollRange()
        if (range ==
            0
        ) {
            return if (loaded && content!!.length() > 0 && scroll!!.getHeight() > 0 && completeText) ReaderScreen.PROGRESS_MAX else 0
        }
        return java.lang.Math.round(scroll!!.getScrollY().toFloat() / range * ReaderScreen.PROGRESS_MAX)
    }

    private fun move(value: Int) {
        scroll!!.scrollTo(
            0,
            java.lang.Math.round(value * scrollRange().toFloat() / ReaderScreen.PROGRESS_MAX),
        )
        updateProgress()
    }

    private fun updateProgress() {
        if (!loaded || restoring) return
        val canScroll: Boolean = scrollRange() > 0
        val fraction: Int = java.lang.Math.round(scrollFraction() / 5f) * 5
        navigator!!.setEnabled(canScroll)
        if (!dragging) navigator!!.setProgress(fraction)
        progress!!.setText(
            java.lang.Math
                .round(fraction / 10f)
                .toString() + " %",
        )
        val minutes: Float = words * (1 - fraction / ReaderScreen.PROGRESS_MAX.toFloat()) / 200f
        remaining!!.setText(if (minutes < 1) "меньше минуты" else "осталось ~" + java.lang.Math.round(minutes) + " мин")
        handler.removeCallbacks(saveTask)
        handler.postDelayed(saveTask, 350)
    }

    private fun savePosition() {
        if (loaded) prefs.edit().putInt(positionKey, if (restoring) restoreTarget else scrollFraction()).apply()
    }

    private fun text(
        value: String?,
        size: Int,
    ): TextView {
        val view: TextView = TextView(activity)
        view.setText(value)
        view.setTextSize(size.toFloat())
        view.setTypeface(IosAssets.text(activity, false))
        view.setIncludeFontPadding(false)
        return view
    }

    private fun dp(value: Float): Int = java.lang.Math.round(value * activity.getResources().getDisplayMetrics().density)

    private class ReadingText(
        @JvmField val label: String?,
        @JvmField val text: String,
    )

    companion object {
        private const val PAPER = -0x91022
        private const val INK = -0xd6dbea
        private const val ACCENT = -0x277204
        private val MAX_WIKI_BYTES = 640 * 1024
        private const val MAX_TEXT_LENGTH = 60000
        private const val PROGRESS_MAX = 1000
        private const val DEFAULT_FONT_SIZE = 18
        private const val MIN_FONT_SIZE = 16
        private const val MAX_FONT_SIZE = 34

        @JvmStatic @JvmOverloads
        fun show(
            activity: MainActivity,
            catalog: Catalog,
            book: Catalog.Item,
            artwork: Artwork? = null,
            isSaved: java.util.function.Predicate<Catalog.Item?>? = null,
            toggleSaved: java.util.function.Consumer<Catalog.Item?>? = null,
            media: MediaController? = null,
            tool: Tool? = null,
        ): Dialog {
            val screen: ReaderScreen = ReaderScreen(activity, catalog, book, artwork, isSaved, toggleSaved, media)
            screen.openingTool = tool
            screen.open()
            return screen.dialog
        }

        private fun plainText(text: String): String {
            if (text.indexOf('<') >= 0) {
                return Html.fromHtml(text, Html.FROM_HTML_MODE_LEGACY).toString().trim { it <= ' ' }
            }
            return text.trim { it <= ' ' }
        }

        private fun isWikisourceArticle(uri: Uri): Boolean {
            val host: String? = uri.getHost()
            val path: String? = uri.getPath()
            return "https" == uri.getScheme() && host != null && (host == "wikisource.org" || host.endsWith(".wikisource.org")) &&
                path != null && path.startsWith("/wiki/") && path.length > 6
        }

        @Throws(java.lang.Exception::class)
        private fun fetchWikisource(source: Uri): String {
            val api: Uri =
                Uri
                    .Builder()
                    .scheme("https")
                    .authority(source.getHost())
                    .path("/w/api.php")
                    .appendQueryParameter("action", "parse")
                    .appendQueryParameter("prop", "text")
                    .appendQueryParameter("format", "json")
                    .appendQueryParameter("formatversion", "2")
                    .appendQueryParameter("disableeditsection", "1")
                    .appendQueryParameter("disabletoc", "1")
                    .appendQueryParameter("page", source.getPath()!!.substring(6))
                    .build()
            val request: HttpURLConnection = URL(api.toString()).openConnection() as HttpURLConnection
            request.setInstanceFollowRedirects(false)
            request.setConnectTimeout(4000)
            request.setReadTimeout(4000)
            request.setRequestProperty(
                "User-Agent",
                "YapsAndroid/1.0 (https://github.com/vibeorgcodex/android-yaps-port)",
            )
            try {
                if (request.getResponseCode() != HttpURLConnection.HTTP_OK) return ""
                request.getInputStream().use { input ->
                    ByteArrayOutputStream().use { output ->
                        val buffer: ByteArray = ByteArray(8192)
                        var count: Int
                        while ((input.read(buffer).also { count = it }) >= 0) {
                            if (java.lang.Thread
                                    .currentThread()
                                    .isInterrupted() || output.size() + count > ReaderScreen.MAX_WIKI_BYTES
                            ) {
                                return ""
                            }
                            output.write(buffer, 0, count)
                        }
                        val parsed: JSONObject? =
                            JSONObject(String(output.toByteArray(), StandardCharsets.UTF_8))
                                .optJSONObject("parse")
                        if (parsed == null) return ""
                        val html: String =
                            parsed.optString("text").replace("(?is)<(script|style)[^>]*>.*?</\\1>".toRegex(), "")
                        return ReaderScreen.plainText(html)
                    }
                }
            } finally {
                request.disconnect()
            }
        }
    }
}
