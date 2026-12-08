package org.vibeorg.yaps

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.View.OnAttachStateChangeListener
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.TextView
import org.vibeorg.yaps.BottomChromeView.ActionRow
import org.vibeorg.yaps.BottomChromeView.Glass
import org.vibeorg.yaps.BottomChromeView.MusicPill
import org.vibeorg.yaps.BottomChromeView.ProgressView
import org.vibeorg.yaps.BottomChromeView.TabButton
import org.vibeorg.yaps.BottomChromeView.TabRow
import org.vibeorg.yaps.BottomChromeView.TabTile
import java.util.function.DoubleSupplier
import java.util.function.IntConsumer

/** Native rendering of AppTab, BottomChrome, and the inactive/playing ActionBar modes.  */
internal class BottomChromeView(
    host: MainActivity,
    backdrop: BackdropSource,
    select: IntConsumer,
    progress: DoubleSupplier,
) : FrameLayout(host) {
    private lateinit var host: MainActivity
    private val action: LinearLayout
    private val chromeColumn: LinearLayout
    private val tabs: TabRow
    private val underlay: View
    private val backdrop: BackdropSource
    private val progress: DoubleSupplier
    private val tabButtons: Array<TabButton?> =
        arrayOfNulls<TabButton>(BottomChromeView.TITLES.size)
    private var playback: Catalog.Item? = null
    private var playing = false
    private var musicExpanded = false
    private var widthAnimation: ValueAnimator? = null
    private var saved = false
    private var placeholder: TextView? = null
    private var phrase = 0
    private var phrases: Array<String?> = BottomChromeView.PHRASES
    private var mini: FrameLayout? = null
    private var peekItem: Catalog.Item? = null
    private val rotatePlaceholder: Runnable =
        object : Runnable {
            override fun run() {
                if (!isAttachedToWindow() || getWindowVisibility() != View.VISIBLE || getVisibility() != View.VISIBLE) {
                    return
                }
                val label: TextView? = placeholder
                if (label != null) {
                    phrase = (phrase + 1) % phrases.size
                    if (ValueAnimator.areAnimatorsEnabled()) {
                        val next: String? = phrases[phrase]
                        label
                            .animate()
                            .alpha(0f)
                            .translationY(host.dp(4f).toFloat())
                            .setStartDelay(0)
                            .setDuration(260)
                            .setInterpolator(PathInterpolator(.4f, 0f, .6f, 1f))
                            .withEndAction(
                                Runnable {
                                    if (label !== placeholder || !label.isAttachedToWindow()) return@Runnable
                                    label.setText(next)
                                    label.setTranslationY(-host.dp(4f).toFloat())
                                    label
                                        .animate()
                                        .alpha(1f)
                                        .translationY(0f)
                                        .setStartDelay(100)
                                        .setDuration(360)
                                        .setInterpolator(PathInterpolator(.23f, 1f, .32f, 1f))
                                        .start()
                                },
                            ).start()
                    } else {
                        label.setText(phrases[phrase])
                    }
                }
                postDelayed(this, 4000)
            }
        }

    init {
        this.host = host
        this.progress = progress
        this.backdrop = backdrop
        setId(R.id.bottom_chrome)
        setClipChildren(false)
        setClipToPadding(false)

        underlay = View(host)
        underlay.setId(R.id.tab_bar_gradient)
        underlay.setBackground(ChromeFade.gradient(android.graphics.Color.BLACK, false))
        underlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        addView(
            underlay,
            FrameLayout.LayoutParams(
                -1,
                host.dp(
                    (BAR_HEIGHT + TAB_HEIGHT + GAP + ChromeFade.BOTTOM_TAIL_DP).toFloat(),
                ),
                Gravity.BOTTOM,
            ),
        )
        chromeColumn = LinearLayout(host)
        chromeColumn.setOrientation(LinearLayout.VERTICAL)
        chromeColumn.setLayoutDirection(View.LAYOUT_DIRECTION_LTR)
        chromeColumn.setClipChildren(false)
        chromeColumn.setClipToPadding(false)
        addView(chromeColumn, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        action = ActionRow()
        action.setId(R.id.action_bar)
        action.setClipChildren(false)
        action.setGravity(Gravity.CENTER_VERTICAL)
        action.setPadding(host.dp(24f), 0, host.dp(24f), 0)
        chromeColumn.addView(
            action,
            LinearLayout.LayoutParams(-1, host.dp(BottomChromeView.BAR_HEIGHT.toFloat())),
        )
        tabs = TabRow(host)
        tabs.setId(R.id.tab_bar)
        val tabParams: LinearLayout.LayoutParams =
            LinearLayout.LayoutParams(-1, host.dp(BottomChromeView.TAB_HEIGHT.toFloat()))
        tabParams.topMargin = host.dp(BottomChromeView.GAP.toFloat())
        chromeColumn.addView(tabs, tabParams)
        for (i: Int in BottomChromeView.TITLES.indices) {
            val index: Int = i
            val button: TabButton = TabButton(i)
            button.setId(BottomChromeView.TAB_IDS[i])
            button.setContentDescription(BottomChromeView.TITLES[i])
            button.setOnClickListener(
                View.OnClickListener { v: View? ->
                    v!!.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    select.accept(index)
                },
            )
            tabs.addView(button)
            tabButtons[i] = button
        }
        setTab(0)
        renderAction()
    }

    fun setSafeBottom(inset: Int) {
        val bottom: Int = kotlin.math.max(0, inset - host!!.dp(BottomChromeView.DROP.toFloat()))
        if (bottom != chromeColumn.getPaddingBottom()) {
            chromeColumn.setPadding(0, 0, 0, bottom)
            val frame: ViewGroup.LayoutParams = underlay.getLayoutParams()
            frame.height =
                bottom +
                host.dp(
                    (BottomChromeView.BAR_HEIGHT + BottomChromeView.TAB_HEIGHT + BottomChromeView.GAP + ChromeFade.BOTTOM_TAIL_DP)
                        .toFloat(),
                )
            underlay.setLayoutParams(frame)
        }
    }

    fun setTab(index: Int) {
        for (i: Int in tabButtons.indices) tabButtons[i]!!.activate(i == index)
    }

    fun showPeek(item: Catalog.Item?) {
        peekItem = item
        tabButtons[4]!!.updatePeek()
        postDelayed(
            Runnable {
                if (peekItem != item) return@Runnable
                peekItem = null
                tabButtons[4]!!.updatePeek()
            },
            2200,
        )
    }

    fun setPlayback(
        item: Catalog.Item?,
        playing: Boolean,
        saved: Boolean,
    ) {
        val changed: Boolean = playback != item || this.playing != playing || this.saved != saved
        playback = item
        this.playing = playing
        this.saved = saved
        if (changed) renderAction()
    }

    fun musicItem(): Catalog.Item? = playback

    fun beginSearch() {
        val outgoing: FrameLayout? = mini
        val root = checkNotNull(host.overlayRoot())
        if (outgoing == null || !outgoing.isShown() || outgoing.getWidth() == 0 || !ValueAnimator.areAnimatorsEnabled()) {
            setMusicExpanded(false)
            return
        }
        if (widthAnimation != null) widthAnimation!!.cancel()
        val point: IntArray = IntArray(2)
        val origin: IntArray = IntArray(2)
        outgoing.getLocationInWindow(point)
        root.getLocationInWindow(origin)
        val x: Int = point[0] - origin[0]
        val y: Int = point[1] - origin[1]
        val width: Int = outgoing.getWidth()
        val height: Int = outgoing.getHeight()
        root.getOverlay().add(outgoing)
        outgoing.layout(x, y, x + width, y + height)
        // The focused field replaces the row. Its outgoing sibling keeps its real artwork and
        // moves beyond the trailing edge while the overlay and keyboard appear.
        outgoing
            .animate()
            .translationX((root.getWidth() - x + host.dp(8f)).toFloat())
            .alpha(0f)
            .setInterpolator(DecelerateInterpolator())
            .setDuration(320)
            .withEndAction(Runnable { root.getOverlay().remove(outgoing) })
            .start()
        musicExpanded = false
        renderAction()
    }

    fun setMusicExpanded(expanded: Boolean) {
        if (musicExpanded == expanded) return
        val from: Int = if (action.getChildCount() == 0) 0 else action.getChildAt(0).getWidth()
        val compact: Int = host!!.dp(BottomChromeView.BAR_HEIGHT.toFloat())
        val available: Int =
            action.getWidth() - action.getPaddingLeft() - action.getPaddingRight() - host.dp(8f)
        musicExpanded = expanded
        renderAction()
        if (action.getChildCount() != 2 || from <= 0 || available <= compact * 2 || !ValueAnimator.areAnimatorsEnabled()) return
        val finder: View = action.getChildAt(0)
        val chip: View = action.getChildAt(1)
        val to: Int = if (expanded) compact else available - compact
        BottomChromeView.resizePill(finder, from)
        BottomChromeView.resizePill(chip, available - from)
        widthAnimation = ValueAnimator.ofInt(from, to)
        widthAnimation!!.setDuration(260)
        widthAnimation!!.setInterpolator(DecelerateInterpolator())
        widthAnimation!!.addUpdateListener(
            AnimatorUpdateListener { anim: ValueAnimator? ->
                val width: Int = anim!!.getAnimatedValue() as Int
                BottomChromeView.resizePill(finder, width)
                BottomChromeView.resizePill(chip, available - width)
            },
        )
        widthAnimation!!.addListener(
            object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (widthAnimation !== animation) return
                    widthAnimation = null
                    BottomChromeView.setPillSize(finder, if (expanded) compact else 0, if (expanded) 0 else 1)
                    BottomChromeView.setPillSize(chip, if (expanded) 0 else compact, if (expanded) 1 else 0)
                }
            },
        )
        widthAnimation!!.start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        schedulePlaceholder()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(rotatePlaceholder)
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (::host.isInitialized) schedulePlaceholder()
    }

    override fun onVisibilityChanged(
        changedView: View,
        visibility: Int,
    ) {
        super.onVisibilityChanged(changedView!!, visibility)
        if (::host.isInitialized) schedulePlaceholder()
    }

    private fun schedulePlaceholder() {
        removeCallbacks(rotatePlaceholder)
        if (getWindowVisibility() == View.VISIBLE && getVisibility() == View.VISIBLE) {
            postDelayed(rotatePlaceholder, 4000)
        }
    }

    fun refreshSearchAppearance() {
        renderAction()
    }

    private fun renderAction() {
        if (widthAnimation != null) {
            widthAnimation!!.cancel()
            widthAnimation = null
        }
        if (placeholder != null) placeholder!!.animate().cancel()
        action.removeAllViews()
        placeholder = null
        mini = null
        val audio: Boolean = playback != null
        val lumen: Boolean = DeveloperMenuView.settings(host).getBoolean("lumenInSearch", false)
        val finder: LinearLayout = BottomChromeView.searchField(host, lumen, false)
        finder.setId(R.id.search_button)
        finder.setContentDescription("Поиск")
        bindFrost(finder, (finder.getBackground() as Glass?)!!)
        phrases = if (lumen) BottomChromeView.LUMEN_PHRASES else BottomChromeView.PHRASES
        phrase %= phrases.size
        if (!audio || !musicExpanded) {
            placeholder = text(phrases[phrase], 18, 0x4dffffff, true)
            placeholder!!.setSingleLine(true)
            placeholder!!.setEllipsize(TextUtils.TruncateAt.END)
            val textParams: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            textParams.leftMargin = host!!.dp((if (lumen) 12 else 8).toFloat())
            finder.addView(placeholder, textParams)
        }
        finder.setOnClickListener(View.OnClickListener { v: View? -> host!!.showChromeSearch() })
        val finderParams: LinearLayout.LayoutParams =
            if (audio && musicExpanded) {
                LinearLayout.LayoutParams(host!!.dp(BottomChromeView.BAR_HEIGHT.toFloat()), -1)
            } else {
                LinearLayout.LayoutParams(0, -1, 1f)
            }
        action.addView(finder, finderParams)
        if (audio) {
            addActionChild(
                makeMini(),
                if (musicExpanded) 0 else host!!.dp(BottomChromeView.BAR_HEIGHT.toFloat()),
                if (musicExpanded) 1 else 0,
            )
        }
    }

    private fun bindFrost(
        target: View,
        glass: Glass,
    ) {
        backdrop.bind(target, glass)
    }

    private fun addActionChild(
        view: View?,
        width: Int,
        weight: Int,
    ) {
        val params: LinearLayout.LayoutParams = LinearLayout.LayoutParams(width, -1, weight.toFloat())
        params.leftMargin = host!!.dp(8f)
        action.addView(view, params)
    }

    private fun makeMini(): View? {
        val pager: MusicPill? = if (musicExpanded && "track" == playback!!.type) MusicPill() else null
        mini = if (pager == null) FrameLayout(host!!) else pager
        mini!!.setId(R.id.mini_player)
        bindFrost(mini!!, Glass(host!!, 32f, .08f, .67f))
        mini!!.setClipToOutline(true)
        mini!!.addView(ProgressView(host), FrameLayout.LayoutParams(-1, -1))
        val row: LinearLayout = LinearLayout(host)
        row.setGravity(Gravity.CENTER_VERTICAL)
        row.setPadding(host.dp(4f), 0, host.dp((if (musicExpanded) 6 else 4).toFloat()), 0)
        mini!!.addView(row, FrameLayout.LayoutParams(-1, -1))
        val pages: FrameLayout = FrameLayout(host)
        val current: View = trackFace(playback!!, musicExpanded)
        pages.addView(current, FrameLayout.LayoutParams(-1, -1))
        row.addView(pages, LinearLayout.LayoutParams(0, -1, 1f))
        if (pager != null) {
            pager.pages = pages
            pager.current = current
        }
        if (musicExpanded) {
            row.addView(
                transport(
                    if (saved) "iconLiked" else "iconLove",
                    if (saved) "Убрать из любимых" else "Нравится",
                    Runnable { playback?.let(host::toggleChromeSaved) },
                ),
                LinearLayout.LayoutParams(host.dp(42f), -1),
            )
            row.addView(
                transport(
                    if (playing) "iconPause" else "iconPlay",
                    if (playing) "Пауза" else "Продолжить воспроизведение",
                    Runnable { host.toggleChromePlayer() },
                ),
                LinearLayout.LayoutParams(host.dp(42f), -1),
            )
        }
        mini!!.setContentDescription((if (musicExpanded) "Открыть плеер, " else "Развернуть мини-плеер, ") + playback!!.title)
        mini!!.setOnClickListener(
            View.OnClickListener { v: View? ->
                if (musicExpanded) {
                    host.openChromePlayer()
                } else {
                    host.prepareChromeMusic()
                    setMusicExpanded(true)
                }
            },
        )
        return mini
    }

    private fun trackFace(
        item: Catalog.Item,
        expanded: Boolean,
    ): View {
        val lane: LinearLayout = LinearLayout(host)
        lane.setGravity(Gravity.CENTER_VERTICAL)
        lane.addView(host!!.art(item, 26f), LinearLayout.LayoutParams(host.dp(52f), host.dp(52f)))
        if (!expanded) return lane
        val metadata: LinearLayout = LinearLayout(host)
        metadata.setOrientation(LinearLayout.VERTICAL)
        for (line: TextView? in arrayOf<TextView>(
            text(item.title, 13, android.graphics.Color.WHITE, false),
            text(item.subtitle, 13, -0x7f000001, false),
        )) {
            line!!.setSingleLine(true)
            line.setEllipsize(TextUtils.TruncateAt.END)
            metadata.addView(line, LinearLayout.LayoutParams(-1, host.dp(16f)))
        }
        val content: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        content.leftMargin = host.dp(8f)
        lane.addView(metadata, content)
        return lane
    }

    /** Own the upwards axis before either the search field or a nested transport button receives a click.  */
    private inner class ActionRow : LinearLayout(host) {
        private var target: View? = null
        private var startX = 0f
        private var startY = 0f
        private var axis = 0
        private var ticked = false
        private var speed: android.view.VelocityTracker? = null

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val action: Int = event.getActionMasked()
            if (action == MotionEvent.ACTION_DOWN) {
                finishDrag(false)
                for (i: Int in 0..<getChildCount()) {
                    val child: View = getChildAt(i)
                    if (event.getX() >= child.getLeft() && event.getX() < child.getRight()) {
                        target = child
                        break
                    }
                }
                if (target != null) {
                    startX = event.getRawX()
                    startY = event.getRawY()
                    speed = android.view.VelocityTracker.obtain()
                }
            }
            if (target == null) return super.dispatchTouchEvent(event)
            speed!!.addMovement(event)
            val travel: Float = startY - event.getRawY()
            val horizontal: Float = kotlin.math.abs(event.getRawX() - startX)
            if (action == MotionEvent.ACTION_MOVE && axis == 0 && kotlin.math.max(
                    kotlin.math.abs(travel),
                    horizontal,
                ) >= host!!.dp(8f)
            ) {
                axis = if (travel > horizontal) 1 else -1
                if (axis == 1) {
                    val cancel: MotionEvent = MotionEvent.obtain(event)
                    cancel.setAction(MotionEvent.ACTION_CANCEL)
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    target!!.animate().cancel()
                    target!!.setPivotX(target!!.getWidth() * .5f)
                    target!!.setPivotY(target!!.getHeight().toFloat())
                }
            }
            if (axis == 1) {
                if (action == MotionEvent.ACTION_MOVE) {
                    val pull: Float = kotlin.math.max(0f, travel)
                    val progress: Float = pull / (pull + host!!.dp(10 / .55f))
                    target!!.setScaleY(1 + progress * host.dp(10f) / kotlin.math.max(1, target!!.getHeight()))
                    target!!.setScaleX(1 - progress * host.dp(16f) / kotlin.math.max(1, target!!.getWidth()))
                    if (!ticked && travel >= host.dp(44f)) {
                        target!!.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        ticked = true
                    } else if (travel < host.dp(36f)) {
                        ticked = false
                    }
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    speed!!.computeCurrentVelocity(1000)
                    val trigger: Boolean =
                        action == MotionEvent.ACTION_UP && (
                            travel >= host!!.dp(44f) ||
                                (travel >= host.dp(16f) && -speed!!.getYVelocity() > host.dp(500f))
                        )
                    val search: Boolean = target!!.getId() == R.id.search_button
                    if (trigger && !ticked) target!!.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    finishDrag(true)
                    if (trigger) {
                        if (search) {
                            host.showChromeSearch()
                        } else {
                            host.openChromePlayer()
                        }
                    }
                }
                return true
            }
            val accepted: Boolean = super.dispatchTouchEvent(event)
            if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) finishDrag(false)
            return accepted
        }

        fun finishDrag(animate: Boolean) {
            if (speed != null) {
                speed!!.recycle()
                speed = null
            }
            if (target != null && axis == 1) {
                if (animate) {
                    target!!
                        .animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(280)
                        .setInterpolator(OvershootInterpolator(1.1f))
                        .start()
                } else {
                    target!!.setScaleX(1f)
                    target!!.setScaleY(1f)
                }
            }
            axis = 0
            ticked = false
            target = null
        }

        override fun onDetachedFromWindow() {
            finishDrag(false)
            super.onDetachedFromWindow()
        }
    }

    private inner class MusicPill : TrackSwipeView(host) {
        @JvmField var pages: FrameLayout? = null

        @JvmField var current: View? = null
        var companion: View? = null
        var companionSide: Int = 0

        override fun pageWidth(): Float = pages!!.getWidth().toFloat()

        override fun canStep(direction: Int): Boolean = host!!.chromeNeighbor(direction) != null

        override fun step(direction: Int) {
            host!!.stepChromeTrack(direction)
        }

        override fun drawOffset(offset: Float) {
            val side: Int =
                if (offset < 0) {
                    1
                } else if (offset > 0) {
                    -1
                } else {
                    0
                }
            if (side != companionSide) {
                if (companion != null) pages!!.removeView(companion)
                val next: Catalog.Item? = if (side == 0) null else host!!.chromeNeighbor(side)
                companion = if (next == null) null else trackFace(next, true)
                if (companion != null) {
                    companion!!.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
                    pages!!.addView(companion, FrameLayout.LayoutParams(-1, -1))
                }
                companionSide = side
            }
            current!!.setTranslationX(offset * pageWidth())
            if (companion != null) companion!!.setTranslationX((offset + side) * pageWidth())
        }
    }

    private fun transport(
        asset: String?,
        label: String?,
        run: Runnable,
    ): View {
        val button: FrameLayout = FrameLayout(host!!)
        button.addView(
            icon(asset, android.graphics.Color.WHITE),
            FrameLayout.LayoutParams(host.dp(24f), host.dp(24f), Gravity.CENTER),
        )
        button.setContentDescription(label)
        button.setOnClickListener(
            View.OnClickListener { v: View? ->
                v!!.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                run.run()
            },
        )
        return button
    }

    private fun icon(
        key: String?,
        tint: Int,
    ): ImageView {
        val icon: ImageView = ImageView(host)
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        IosAssets.apply(icon, key)
        icon.setColorFilter(tint)
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER)
        return icon
    }

    private fun text(
        value: String?,
        size: Int,
        color: Int,
        bold: Boolean,
    ): TextView {
        val text: TextView = TextView(host)
        text.setText(value)
        text.setTextSize(size.toFloat())
        text.setTextColor(color)
        text.setTypeface(IosAssets.text(host, bold))
        text.setIncludeFontPadding(false)
        return text
    }

    private inner class ProgressView(
        context: android.content.Context?,
    ) : View(context) {
        private val paint = android.graphics.Paint()

        init {
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
            paint.setColor(0x0fffffff)
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            if (!musicExpanded) return
            val fraction: Float = kotlin.math.max(0.0, kotlin.math.min(1.0, progress.getAsDouble())).toFloat()
            canvas.drawRect(0f, 0f, getWidth() * fraction, getHeight().toFloat(), paint)
            if (playing && isShown() && getWindowVisibility() == View.VISIBLE) postInvalidateDelayed(500)
        }
    }

    private inner class TabRow(
        context: android.content.Context?,
    ) : ViewGroup(context) {
        private val centers = FloatArray(BottomChromeView.TITLES.size)
        private val edges = IntArray(BottomChromeView.TITLES.size + 1)

        init {
            setClipChildren(false)
            setClipToPadding(false)
        }

        override fun onMeasure(
            widthSpec: Int,
            heightSpec: Int,
        ) {
            val width: Int = MeasureSpec.getSize(widthSpec)
            val height: Int = MeasureSpec.getSize(heightSpec)
            // Space-between for five 60-point frames with 24-point margins. At widths below
            // 348 the margin contracts first, then the shadow frame centers fit the window.
            val frame: Float = kotlin.math.min(host!!.dp(60f).toFloat(), width / 5f)
            val margin: Float =
                kotlin.math.min(
                    host.dp(BottomChromeView.HORIZONTAL_MARGIN.toFloat()).toFloat(),
                    (width - 5 * frame) / 2f,
                )
            val step: Float = (width - 2 * margin - frame) / 4f
            for (i: Int in centers.indices) centers[i] = margin + frame / 2 + i * step
            edges[0] = 0
            edges[5] = width
            for (i: Int in 1..4) edges[i] = java.lang.Math.round((centers[i - 1] + centers[i]) / 2)
            for (i: Int in 0..<getChildCount()) {
                val button: TabButton = getChildAt(i) as TabButton
                button.center = centers[i] - edges[i]
                button.measure(
                    MeasureSpec.makeMeasureSpec(edges[i + 1] - edges[i], MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
                )
            }
            setMeasuredDimension(width, height)
        }

        override fun onLayout(
            changed: Boolean,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
        ) {
            for (i: Int in 0..<getChildCount()) {
                getChildAt(i).layout(edges[i], 0, edges[i + 1], bottom - top)
            }
        }
    }

    private inner class TabButton(
        index: Int,
    ) : FrameLayout(host!!) {
        private val tile: TabTile
        private val label: TextView
        private var peek: FrameLayout? = null

        @JvmField var center = 0f

        init {
            setClipChildren(false)
            setClipToPadding(false)
            setFocusable(true)
            tile = TabTile(index)
            addView(tile, FrameLayout.LayoutParams(host!!.dp(40f), host.dp(40f)))
            label = text(BottomChromeView.TITLES[index], 11, 0x66ffffff, false)
            label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
            label.setGravity(Gravity.CENTER)
            label.setSingleLine(true)
            addView(label, FrameLayout.LayoutParams(host.dp(72f), host.dp(14f)))
            IosShelfUi.pressScale(tile, .92f)
            IosShelfUi.pressScale(this, .92f)
        }

        fun activate(active: Boolean) {
            setSelected(active)
            tile.active = active
            tile.invalidate()
            label.setTextColor(if (active) android.graphics.Color.WHITE else 0x66ffffff)
        }

        fun updatePeek() {
            if (peek != null) removeView(peek)
            peek = null
            if (peekItem != null) {
                peek = FrameLayout(host!!)
                tile.peeking = true
                val tall: Boolean = host.isVideo(checkNotNull(peekItem)) || "book" == peekItem!!.type
                val width: Int = host.dp((if (tall) 20 else 24).toFloat())
                val height: Int = host.dp((if (tall) 28 else 24).toFloat())
                val image: View =
                    if ("book" == peekItem!!.type) {
                        BookFigure(host, host.art(peekItem, 0f), 3f)
                    } else {
                        host.art(peekItem, (if ("artist" == peekItem!!.type) 12 else 3).toFloat())
                    }
                peek!!.addView(
                    image,
                    FrameLayout.LayoutParams(width, height, Gravity.CENTER),
                )
                addView(peek, FrameLayout.LayoutParams(host.dp(40f), host.dp(40f)))
            } else {
                tile.peeking = false
            }
            tile.invalidate()
            requestLayout()
        }

        override fun onLayout(
            changed: Boolean,
            l: Int,
            t: Int,
            r: Int,
            b: Int,
        ) {
            val tileX: Int = java.lang.Math.round(center - host!!.dp(20f))
            val tileY: Int = host.dp(7f)
            tile.layout(tileX, tileY, tileX + host.dp(40f), tileY + host.dp(40f))
            if (peek != null) peek!!.layout(tileX, tileY, tileX + host.dp(40f), tileY + host.dp(40f))
            val labelX: Int = java.lang.Math.round(center - host.dp(36f))
            label.layout(labelX, host.dp(49f), labelX + host.dp(72f), host.dp(63f))
        }
    }

    private inner class TabTile(
        index: Int,
    ) : View(host) {
        private val glyph: Drawable?
        private val spark: Drawable?
        private val bounds: FloatArray
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val mask = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val tileBounds = RectF()
        private val glyphBounds = RectF()
        private val clip = android.graphics.Path()
        private val glass: Glass
        private var activeGradient: android.graphics.LinearGradient? = null
        private var idleGradient: android.graphics.LinearGradient? = null

        @JvmField var active = false

        @JvmField var peeking = false
        private val settings: SharedPreferences

        init {
            settings = DeveloperMenuView.settings(host)
            bounds = BottomChromeView.GLYPH_BOUNDS[index]
            glyph = IosAssets.image(host, BottomChromeView.GLYPHS[index])
            spark = IosAssets.image(host, "tabSpark")
            mask.setXfermode(PorterDuffXfermode(PorterDuff.Mode.DST_IN))
            glass = Glass(host!!, 14f, .04f, .66f)
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            val w: Int = getWidth()
            val h: Int = getHeight()
            val white: Boolean = active && settings.getBoolean("tabActiveWhite", false)
            if (active && !white && spark != null) {
                spark.setBounds(host!!.dp(-26f), host.dp(-17f), host.dp(66f), host.dp(60f))
                spark.draw(canvas)
            }
            glass.glassOpacity = if (active) .06f else .04f
            glass.stroke = if (active) .733f else .66f
            glass.setBounds(0, 0, w, h)
            glass.draw(canvas)
            if (glyph == null || peeking) return
            val save: Int = canvas.save()
            canvas.clipPath(clip)
            val maskLayer: Int = canvas.saveLayer(glyphBounds, null)
            glyph.setBounds(
                glyphBounds.left.toInt(),
                glyphBounds.top.toInt(),
                glyphBounds.right.toInt(),
                glyphBounds.bottom.toInt(),
            )
            paint.setColor(android.graphics.Color.WHITE)
            paint.setShader(
                if (white) {
                    null
                } else if (active) {
                    activeGradient
                } else {
                    idleGradient
                },
            )
            canvas.drawRect(glyphBounds, paint)
            // Keep the tint gradient only where the XCAsset glyph has alpha.
            val shape: Int = canvas.saveLayer(glyphBounds, mask)
            glyph.draw(canvas)
            canvas.restoreToCount(shape)
            canvas.restoreToCount(maskLayer)
            canvas.restoreToCount(save)
        }

        override fun onSizeChanged(
            width: Int,
            height: Int,
            oldWidth: Int,
            oldHeight: Int,
        ) {
            tileBounds.set(0f, 0f, width.toFloat(), height.toFloat())
            glyphBounds.set(
                host!!.dp(bounds[0]).toFloat(),
                host.dp(bounds[1]).toFloat(),
                host.dp(bounds[0] + bounds[2]).toFloat(),
                host.dp(bounds[1] + bounds[3]).toFloat(),
            )
            clip.rewind()
            clip.addRoundRect(
                tileBounds,
                host.dp(14f).toFloat(),
                host.dp(14f).toFloat(),
                android.graphics.Path.Direction.CW,
            )
            activeGradient =
                android.graphics.LinearGradient(
                    glyphBounds.left,
                    glyphBounds.top,
                    glyphBounds.right,
                    glyphBounds.bottom,
                    BottomChromeView.ACTIVE_GRADIENT,
                    floatArrayOf(0f, .4f, 1f),
                    Shader.TileMode.CLAMP,
                )
            idleGradient =
                android.graphics.LinearGradient(
                    glyphBounds.right,
                    glyphBounds.top,
                    glyphBounds.left,
                    glyphBounds.bottom,
                    BottomChromeView.IDLE_GRADIENT,
                    null,
                    Shader.TileMode.CLAMP,
                )
        }
    }

    internal class Glass(
        context: android.content.Context,
        private val radius: Float,
        var glassOpacity: Float,
        @JvmField var stroke: Float,
    ) : Drawable() {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val density: Float
        private val settings: SharedPreferences?

        @JvmField var backdrop: BackdropSource? = null
        var target: View? = null
        var sourceX: Int = 0
        var sourceY: Int = 0
        var attachment: OnAttachStateChangeListener? = null
        var customTint: Int? = null
        var customStroke: Int? = null

        init {
            settings = if (context is MainActivity) DeveloperMenuView.settings(context) else null
            density = context.getResources().getDisplayMetrics().density
        }

        override fun draw(canvas: android.graphics.Canvas) {
            rect.set(getBounds())
            if (backdrop != null) backdrop!!.drawGlass(canvas, this)
            paint.setStyle(android.graphics.Paint.Style.FILL)
            val dim: Int = if (settings == null) 40 else settings.getInt("glassDim", 40)
            paint.setColor(
                (
                    if (customTint != null) {
                        customTint
                    } else {
                        java.lang.Math.round(
                            255 *
                                kotlin.math.min(
                                    80,
                                    kotlin.math.max(0, dim),
                                ) / 100f,
                        ) shl 24
                    }
                )!!,
            )
            canvas.drawRoundRect(rect, radius * density, radius * density, paint)
            paint.setColor(if (customTint != null) android.graphics.Color.TRANSPARENT else 0x1affffff)
            canvas.drawRoundRect(rect, radius * density, radius * density, paint)
            val half: Float = stroke * density / 2
            rect.inset(half, half)
            paint.setColor((if (customStroke != null) customStroke else (java.lang.Math.round(glassOpacity * 255) shl 24) or 0xffffff)!!)
            paint.setStyle(android.graphics.Paint.Style.STROKE)
            paint.setStrokeWidth(stroke * density)
            canvas.drawRoundRect(rect, radius * density - half, radius * density - half, paint)
        }

        override fun getOutline(outline: android.graphics.Outline) {
            outline.setRoundRect(getBounds(), radius * density)
        }

        override fun setAlpha(alpha: Int) {}

        override fun setColorFilter(filter: android.graphics.ColorFilter?) {}

        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    companion object {
        const val BAR_HEIGHT: Int = 60
        const val TAB_HEIGHT: Int = 66
        const val GAP: Int = 4
        const val DROP: Int = 4
        const val HORIZONTAL_MARGIN: Int = 24
        val TITLES: Array<String?> = arrayOf<String?>("Главная", "Музыка", "Кинопоиск", "Книги", "Моё")
        private val TAB_IDS =
            intArrayOf(
                R.id.tab_home,
                R.id.tab_music,
                R.id.tab_cinema,
                R.id.tab_books,
                R.id.tab_collection,
            )
        private val GLYPHS =
            arrayOf<String?>(
                "tabGlyphPlus",
                "tabGlyphMusic",
                "tabGlyphKinopoisk",
                "tabGlyphBooks",
                "tabGlyphCollection",
            )
        private val LUMEN_PHRASES = arrayOf<String?>("Обсудить кино…", "Посоветовать музыку…", "Найти книгу…")
        private val PHRASES = arrayOf<String?>("Найти…", "Посмотреть…", "Почитать…", "Послушать…")
        private val GLYPH_BOUNDS =
            arrayOf<FloatArray>(
                floatArrayOf(7.468f, 0f, 32.532f, 31.249f),
                floatArrayOf(3.75f, 3.75f, 32.5f, 32.5f),
                floatArrayOf(11.25f, 5.625f, 28.75f, 28.75f),
                floatArrayOf(0f, 7.5f, 28.75f, 32.5f),
                floatArrayOf(4f, 4f, 32f, 32f),
            )
        private val ACTIVE_GRADIENT =
            intArrayOf(
                IosAccentDrawable.palette(-0x1d961f),
                IosAccentDrawable.palette(-0x76c446),
                IosAccentDrawable.palette(-0xe5020),
            )
        private val IDLE_GRADIENT = intArrayOf(0x73ffffff, 0x39ffffff)

        private fun resizePill(
            pill: View,
            width: Int,
        ) {
            BottomChromeView.setPillSize(pill, width, 0)
        }

        private fun setPillSize(
            pill: View,
            width: Int,
            weight: Int,
        ) {
            val params: LinearLayout.LayoutParams = pill.getLayoutParams() as LinearLayout.LayoutParams
            params.width = width
            params.weight = weight.toFloat()
            pill.setLayoutParams(params)
        }

        @JvmStatic fun searchField(
            host: MainActivity,
            lumen: Boolean,
            focused: Boolean,
        ): LinearLayout {
            val ui: IosShelfUi = IosShelfUi(host)
            val field: LinearLayout = ui.row()
            field.setPadding(ui.dp(18f), 0, ui.dp(18f), 0)
            field.setBackground(ui.glass())
            field.setClipToOutline(true)
            BottomChromeView.addSearchGlyph(host, field, lumen, if (focused) -0x66000001 else -0x7f000001)
            return field
        }

        private fun addSearchGlyph(
            host: MainActivity,
            field: LinearLayout,
            lumen: Boolean,
            tint: Int,
        ) {
            val ui: IosShelfUi = IosShelfUi(host)
            if (!lumen) {
                field.addView(ui.icon("iconSearch", null, 24f, 24f, tint, null))
                return
            }
            field.setClipToPadding(false)
            field.setClipToOutline(true)
            val box: FrameLayout = FrameLayout(host!!)
            box.setClipChildren(false)
            box.setClipToPadding(false)
            box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            val glow: ImageView = ImageView(host)
            glow.setScaleType(ImageView.ScaleType.FIT_XY)
            IosAssets.apply(glow, "lumenSearchGlow")
            glow.setRotation(-9.69f)
            glow.setTranslationX(ui.dp(34.2f).toFloat())
            glow.setTranslationY(ui.dp(-3.6f).toFloat())
            box.addView(glow, FrameLayout.LayoutParams(ui.dp(364.687f), ui.dp(208.933f), Gravity.CENTER))
            val portrait: ImageView = ImageView(host)
            IosAssets.apply(portrait, "lumenHeadPoster")
            box.addView(portrait, FrameLayout.LayoutParams(ui.dp(60f), ui.dp(60f), Gravity.CENTER))
            field.addView(box, LinearLayout.LayoutParams(ui.dp(24f), ui.dp(24f)))
        }
    }
}
