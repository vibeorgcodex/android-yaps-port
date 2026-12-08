package org.vibeorg.yaps

import android.graphics.PorterDuff
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.View.OnTouchListener
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.TextView
import org.vibeorg.yaps.BottomChromeView.Glass
import org.vibeorg.yaps.IosShelfUi.Rail
import java.util.function.BiConsumer
import java.util.function.IntConsumer

/** Common type, ink, and navigation dimensions for the catalog shelves and search.  */
internal class IosShelfUi(
    private val host: MainActivity,
) {
    fun dp(n: Float): Int = host.dp(n)

    fun column(): LinearLayout {
        val view: LinearLayout = LinearLayout(host)
        view.setOrientation(LinearLayout.VERTICAL)
        return view
    }

    fun row(): LinearLayout {
        val view: LinearLayout = LinearLayout(host)
        view.setGravity(Gravity.CENTER_VERTICAL)
        return view
    }

    fun text(
        value: String?,
        sp: Float,
        ink: Int,
        bold: Boolean,
    ): TextView {
        val label: TextView = TextView(host)
        label.setText(value)
        label.setTextSize(sp)
        label.setTextColor(ink)
        label.setIncludeFontPadding(false)
        label.setTypeface(IosAssets.text(host, bold))
        return label
    }

    fun headline(
        value: String?,
        sp: Float,
        ink: Int,
    ): TextView {
        val label: TextView = text(value, sp, ink, true)
        label.setTypeface(IosAssets.display(host, true))
        return label
    }

    fun lines(
        label: TextView,
        max: Int,
    ) {
        label.setMaxLines(max)
        label.setEllipsize(TextUtils.TruncateAt.END)
    }

    fun icon(
        name: String?,
        description: String?,
        box: Float,
        glyph: Float,
        ink: Int,
        action: Runnable?,
    ): FrameLayout {
        val target: FrameLayout = FrameLayout(host)
        target.setLayoutParams(LinearLayout.LayoutParams(dp(box), dp(box)))
        val image: ImageView = ImageView(host)
        image.setScaleType(ImageView.ScaleType.FIT_CENTER)
        IosAssets.apply(image, name)
        image.setColorFilter(ink, PorterDuff.Mode.SRC_IN)
        target.addView(image, FrameLayout.LayoutParams(dp(glyph), dp(glyph), Gravity.CENTER))
        if (description != null) target.setContentDescription(description)
        if (action != null) {
            target.setOnClickListener(View.OnClickListener { v: View? -> action.run() })
        } else {
            target.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        }
        return target
    }

    fun profileButton(open: Runnable): FrameLayout {
        val button: FrameLayout = FrameLayout(host)
        val ring: View =
            object : View(host) {
                private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

                override fun onSizeChanged(
                    w: Int,
                    h: Int,
                    oldW: Int,
                    oldH: Int,
                ) {
                    if (w == 0) return
                    paint.setStyle(android.graphics.Paint.Style.STROKE)
                    paint.setStrokeWidth(dp(2f).toFloat())
                    paint.setShader(
                        android.graphics.LinearGradient(
                            0f,
                            0f,
                            w.toFloat(),
                            0f,
                            intArrayOf(
                                IosAccentDrawable.palette(-0xa3b3),
                                IosAccentDrawable.palette(-0x14b961),
                                IosAccentDrawable.palette(-0x7cbe11),
                                IosAccentDrawable.palette(-0xc09707),
                            ),
                            floatArrayOf(0f, .2656f, .75f, 1f),
                            Shader.TileMode.CLAMP,
                        ),
                    )
                }

                override fun onDraw(canvas: android.graphics.Canvas) {
                    canvas.drawCircle(
                        getWidth() / 2f,
                        getHeight() / 2f,
                        (kotlin.math.min(getWidth(), getHeight()) - paint.getStrokeWidth()) / 2f,
                        paint,
                    )
                }
            }
        button.addView(ring, FrameLayout.LayoutParams(dp(48f), dp(48f), Gravity.CENTER))
        button.addView(host.profileAvatar(20f), FrameLayout.LayoutParams(dp(40f), dp(40f), Gravity.CENTER))
        IosShelfUi.pressScale(button, .92f)
        button.setContentDescription("Профиль")
        button.setOnClickListener(View.OnClickListener { v: View? -> open.run() })
        return button
    }

    fun backButton(action: Runnable?): FrameLayout {
        val button: FrameLayout = icon("iconChevronRight", "Назад", 40f, 24f, android.graphics.Color.WHITE, action)
        button.getChildAt(0).setRotation(180f)
        button.setBackground(glass())
        return button
    }

    fun menuRow(
        island: LinearLayout,
        iconName: String?,
        title: String,
        subtitle: String,
        action: Runnable?,
    ) {
        island.addView(
            MenuEntry.create(host, iconName, title, subtitle, action),
            LinearLayout.LayoutParams(-1, -2),
        )
    }

    fun divider(
        island: LinearLayout,
        left: Int,
        right: Int,
    ) {
        val line: View = View(host)
        line.setBackgroundColor(IosShelfUi.DIVIDER)
        val frame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, kotlin.math.max(1, dp(.5f)))
        frame.setMargins(dp(left.toFloat()), 0, dp(right.toFloat()), 0)
        island.addView(line, frame)
    }

    fun capsule(
        color: Int,
        radius: Float,
    ): GradientDrawable {
        val shape: GradientDrawable = GradientDrawable()
        shape.setColor(color)
        shape.setCornerRadius(dp(radius).toFloat())
        return shape
    }

    fun glass(): Drawable = Glass(host, 32f, .08f, .67f)

    fun tabButton(
        title: String?,
        selected: Boolean,
        secondary: Boolean,
        action: Runnable,
    ): TextView {
        val tab: TextView =
            if (secondary) {
                text(title, 15f, IosShelfUi.DIM_TEXT, true)
            } else {
                headline(
                    title,
                    24f,
                    android.graphics.Color.WHITE,
                )
            }
        if (!secondary) tab.setLetterSpacing(.015f)
        tab.setSingleLine(true)
        tab.setSelected(selected)
        tab.setGravity(Gravity.CENTER)
        tab.setPadding(dp((if (secondary) 16 else 10).toFloat()), 0, dp((if (secondary) 16 else 10).toFloat()), 0)
        if (selected) {
            tab.setBackground(FilterPillDrawable(host.getResources().getDisplayMetrics().density))
            tab.setTextColor(android.graphics.Color.WHITE)
            tab.getPaint().setShader(
                android.graphics.LinearGradient(
                    0f,
                    dp(6f).toFloat(),
                    0f,
                    dp(34f).toFloat(),
                    IosAccentDrawable.palette(-0x191a4c03),
                    IosShelfUi.DIM_TEXT,
                    Shader.TileMode.CLAMP,
                ),
            )
        } else if (secondary) {
            val background: GradientDrawable = capsule(0x14ffffff, 24f)
            background.setStroke(kotlin.math.max(1, dp(.66f)), IosShelfUi.DIVIDER)
            tab.setBackground(background)
        }
        IosShelfUi.pressScale(tab, .92f)
        tab.setOnClickListener(
            View.OnClickListener { v: View? ->
                if (selected) return@OnClickListener
                v!!.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                action.run()
            },
        )
        return tab
    }

    fun tabs(
        titles: Array<out String?>,
        active: Int,
        secondary: Boolean,
        onSelect: IntConsumer,
    ): HorizontalScrollView {
        val scroll: HorizontalScrollView = horizontalScroll()
        scroll.setLayoutDirection(View.LAYOUT_DIRECTION_LTR)
        val row: LinearLayout = row()
        row.setPadding(dp(IosShelfUi.SIDE.toFloat()), 0, dp(IosShelfUi.SIDE.toFloat()), 0)
        for (i: Int in titles.indices) {
            val index: Int = i
            val selected: Boolean = i == active
            val tab: TextView = tabButton(titles[i], selected, secondary, Runnable { onSelect.accept(index) })
            val params: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, dp(40f))
            if (secondary && i + 1 < titles.size) params.rightMargin = dp(6f)
            row.addView(tab, params)
            if (selected && secondary) {
                scroll.post(
                    Runnable {
                        scroll.scrollTo(
                            tab.getLeft() - dp(IosShelfUi.SIDE.toFloat()),
                            0,
                        )
                    },
                )
            }
        }
        scroll.addView(row, FrameLayout.LayoutParams(-2, -1))
        return scroll
    }

    fun rail(
        side: Int,
        bottom: Int,
        fill: BiConsumer<LinearLayout?, Float?>,
    ): HorizontalScrollView = Rail(side, bottom, fill)

    /** Refit the row to the measured scroll window, including when the containing card is inset.  */
    private inner class Rail(
        side: Int,
        bottom: Int,
        val fill: BiConsumer<LinearLayout?, Float?>,
    ) : HorizontalScrollView(host) {
        val row: LinearLayout
        var builtWidth: Int = 0

        init {
            setHorizontalScrollBarEnabled(false)
            setOverScrollMode(View.OVER_SCROLL_NEVER)
            row = this@IosShelfUi.row()
            row.setGravity(Gravity.TOP)
            row.setPadding(dp(side.toFloat()), 0, dp(side.toFloat()), dp(bottom.toFloat()))
            row.setClipToPadding(false)
            row.setClipChildren(false)
            addView(row, FrameLayout.LayoutParams(-2, -2))
        }

        override fun onMeasure(
            widthSpec: Int,
            heightSpec: Int,
        ) {
            val width: Int = MeasureSpec.getSize(widthSpec)
            if (width > 0 && builtWidth != width) {
                builtWidth = width
                row.removeAllViews()
                fill.accept(row, width / getResources().getDisplayMetrics().density)
            }
            super.onMeasure(widthSpec, heightSpec)
        }
    }

    fun horizontalScroll(): HorizontalScrollView {
        val scroll: HorizontalScrollView = HorizontalScrollView(host)
        scroll.setHorizontalScrollBarEnabled(false)
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER)
        scroll.setClipToPadding(false)
        return scroll
    }

    @JvmOverloads
    fun heading(
        container: LinearLayout,
        title: String?,
        action: Runnable?,
        top: Int,
        bottom: Int,
        lineHeight: Int = 28,
    ) {
        container.addView(
            sectionHeading(title, action, top, bottom, lineHeight),
            LinearLayout.LayoutParams(-1, -2),
        )
    }

    fun headingLabel(
        title: String?,
        chevron: Boolean,
    ): LinearLayout {
        val label: LinearLayout = row()
        val text: TextView = headline(title, 24f, android.graphics.Color.WHITE)
        text.setLetterSpacing(.015f)
        text.setSingleLine()
        text.setEllipsize(TextUtils.TruncateAt.END)
        // A weighted wrap_content child preserves the glyph gap and gives up width on narrow screens.
        label.addView(text, LinearLayout.LayoutParams(-2, -2, 1f))
        if (android.os.Build.VERSION.SDK_INT >= 28) text.setAccessibilityHeading(true)
        if (chevron) {
            val arrow: View = icon("iconDropleft", null, 20f, 20f, IosShelfUi.SUBTITLE, null)
            arrow.setScaleX(-1f)
            arrow.setTranslationY(dp(2f).toFloat())
            val size: LinearLayout.LayoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f))
            size.leftMargin = dp(2f)
            label.addView(arrow, size)
        }
        return label
    }

    fun sectionHeading(
        title: String?,
        action: Runnable?,
        top: Int,
        bottom: Int,
        lineHeight: Int,
    ): LinearLayout = sectionHeading(title, action != null, action, top, bottom, lineHeight)

    fun sectionHeading(
        title: String?,
        chevron: Boolean,
        action: Runnable?,
        top: Int,
        bottom: Int,
        lineHeight: Int,
    ): LinearLayout {
        val box: LinearLayout = row()
        box.setClipToPadding(false)
        box.setPadding(
            dp(IosShelfUi.SIDE.toFloat()),
            dp(top.toFloat()),
            dp(IosShelfUi.SIDE.toFloat()),
            dp(bottom.toFloat()),
        )
        val label: LinearLayout = headingLabel(title, chevron)
        label.setMinimumHeight(dp(lineHeight.toFloat()))
        box.addView(label, LinearLayout.LayoutParams(-2, -2))
        if (action != null) box.setOnClickListener(View.OnClickListener { v: View? -> action.run() })
        return box
    }

    fun addProgress(
        cardView: LinearLayout,
        fraction: Double,
    ) {
        if (fraction <= 0 || fraction >= 1) return
        val progress: FrameLayout = progressBar(fraction, 40f)
        val progressBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(dp(40f), dp(3f))
        progressBox.gravity = Gravity.CENTER_HORIZONTAL
        progressBox.topMargin = dp(4f)
        progress.setContentDescription("Прогресс " + java.lang.Math.round(100 * fraction) + "%")
        cardView.addView(progress, progressBox)
    }

    fun progressBar(
        fraction: Double,
        widthDp: Float,
    ): FrameLayout {
        val progress: FrameLayout = FrameLayout(host)
        progress.setBackground(capsule(0x26ffffff, 4f))
        val played: View = View(host)
        played.setBackground(capsule(-0x277204, 4f))
        progress.addView(played, FrameLayout.LayoutParams(dp((widthDp * fraction).toFloat()), -1))
        return progress
    }

    fun artwork(
        item: Catalog.Item,
        width: Int,
        height: Int,
    ): View {
        if (!("book" == item.type)) {
            return image(
                item,
                (
                    if (IosShelfUi.circular(item)) {
                        width
                    } else if (IosShelfUi.music(item)) {
                        12
                    } else {
                        8
                    }
                ).toFloat(),
            )
        }
        return BookFigure(host, image(item, 0f))
    }

    fun image(
        item: Catalog.Item,
        radius: Float,
    ): View =
        if (item.image.startsWith("asset:") && !BookEditionArt.published(item.url)) {
            host.exactArtwork(item.image.substring("asset:".length), radius)
        } else {
            host.art(item, radius)
        }

    companion object {
        const val SIDE: Int = 16
        const val GUTTER: Int = 8
        const val SUBTITLE: Int = -0x7f000001
        const val DIM_TEXT: Int = -0x33000001
        const val DIVIDER: Int = 0x26ffffff

        private val PRESS_IN = PathInterpolator(.23f, 1f, .32f, 1f)
        private val RELEASE = DecelerateInterpolator()

        @JvmStatic
        fun pressScale(
            target: View,
            down: Float,
        ) {
            target.setOnTouchListener(
                OnTouchListener { view: View?, event: MotionEvent? ->
                    when (event!!.getActionMasked()) {
                        MotionEvent.ACTION_DOWN -> {
                            view!!
                                .animate()
                                .scaleX(down)
                                .scaleY(down)
                                .setDuration(150)
                                .setInterpolator(IosShelfUi.PRESS_IN)
                                .start()
                        }

                        MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                            view!!
                                .animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(240)
                                .setInterpolator(IosShelfUi.RELEASE)
                                .start()
                        }
                    }
                    false
                },
            )
        }

        @JvmStatic
        fun poster(item: Catalog.Item): Boolean =
            item.isCinema ||
                "book" == item.type

        @JvmStatic
        fun music(item: Catalog.Item): Boolean =
            "artist" == item.type || "album" == item.type ||
                "playlist" == item.type || "track" == item.type

        @JvmStatic
        fun circular(item: Catalog.Item): Boolean =
            "artist" == item.type || (
                "person" == item.type &&
                    !item.subtitle.lowercase().contains("режисс")
            )

        @JvmStatic
        fun collectionBookSlot(
            viewport: Float,
            items: MutableList<Catalog.Item>,
        ): Float {
            val normal: Float = IosContentLayout.collectionCard(viewport)
            val whole: Int =
                kotlin.math.max(
                    1,
                    java.lang.Math.round((viewport - IosShelfUi.SIDE - IosContentLayout.PEEK) / (normal + IosShelfUi.GUTTER)),
                )
            var weights = whole.toFloat()
            val visibleCount = minOf(items.size, whole)
            for (index in 0 until visibleCount) {
                if (items[index]?.type == "audiobook") weights += .5f
            }
            return normal * whole / weights
        }
    }
}
