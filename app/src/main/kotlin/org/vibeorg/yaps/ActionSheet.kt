package org.vibeorg.yaps

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.PixelCopy.OnPixelCopyFinishedListener
import android.view.View
import android.view.View.OnLayoutChangeListener
import android.view.View.OnTouchListener
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Shared entity and reader overflow, sized like the iOS ActionSheetOverlay.  */
internal class ActionSheet(
    private val host: MainActivity,
) {
    internal class Entry(
        @JvmField val icon: String?,
        @JvmField val title: String?,
        @JvmField val tint: Int,
        @JvmField val action: Runnable?,
    ) {
        constructor(icon: String?, title: String?, action: Runnable?) : this(
            icon,
            title,
            android.graphics.Color.WHITE,
            action,
        )
    }

    private val ui: IosShelfUi
    private val dialog: Dialog
    private val root: FrameLayout
    private val shade: View
    private val panel: FrameLayout
    private val body: LinearLayout
    private val material: ImageView
    private var closing = false

    init {
        ui = IosShelfUi(host)
        dialog =
            object : Dialog(host, android.R.style.Theme_Material_NoActionBar) {
                override fun cancel() {
                    close(null)
                }
            }
        root = FrameLayout(host)
        shade = View(host)
        shade.setBackgroundColor(-0x67000000)
        shade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        shade.setOnClickListener(View.OnClickListener { v: View? -> close(null) })
        root.addView(shade, FrameLayout.LayoutParams(-1, -1))

        panel = FrameLayout(host)
        panel.setClickable(true)
        panel.setBackgroundColor(-0xdbdbdc)
        panel.setOutlineProvider(
            object : ViewOutlineProvider() {
                override fun getOutline(
                    view: View,
                    outline: android.graphics.Outline,
                ) {
                    val radius: Int = ui.dp(30f)
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight() + radius, radius.toFloat())
                }
            },
        )
        panel.setClipToOutline(true)
        root.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        material = ImageView(host)
        material.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        material.setScaleType(ImageView.ScaleType.FIT_XY)
        panel.addView(material, FrameLayout.LayoutParams(-1, -1))

        val layout: LinearLayout = ui.column()
        panel.addView(layout, FrameLayout.LayoutParams(-1, -2))
        val handle: FrameLayout = FrameLayout(host)
        layout.addView(handle, LinearLayout.LayoutParams(-1, ui.dp(56f)))
        val grip: View = View(host)
        grip.setBackground(ui.capsule(0x40ffffff, 3f))
        val gripBox: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(ui.dp(36f), ui.dp(3f), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        gripBox.topMargin = ui.dp(6f)
        handle.addView(grip, gripBox)
        handle.setOnTouchListener(
            object : OnTouchListener {
                var start: Float = 0f

                override fun onTouch(
                    view: View,
                    event: MotionEvent,
                ): Boolean {
                    when (event.getActionMasked()) {
                        MotionEvent.ACTION_DOWN -> {
                            start = event.getRawY()
                            return true
                        }

                        MotionEvent.ACTION_MOVE -> {
                            if (!closing) {
                                val shift: Float = kotlin.math.max(0f, event.getRawY() - start)
                                panel.setTranslationY(shift)
                                shade.setAlpha(kotlin.math.max(0f, 1 - shift / kotlin.math.max(1, panel.getHeight())))
                            }
                            return true
                        }

                        MotionEvent.ACTION_UP -> {
                            if (panel.getTranslationY() > kotlin.math.min(ui.dp(80f).toFloat(), panel.getHeight() / 4f)) {
                                close(null)
                                return true
                            }
                            view.performClick()
                            panel
                                .animate()
                                .translationY(0f)
                                .setDuration(180)
                                .start()
                            shade
                                .animate()
                                .alpha(1f)
                                .setDuration(180)
                                .start()
                            return true
                        }

                        MotionEvent.ACTION_CANCEL -> {
                            panel
                                .animate()
                                .translationY(0f)
                                .setDuration(180)
                                .start()
                            shade
                                .animate()
                                .alpha(1f)
                                .setDuration(180)
                                .start()
                            return true
                        }

                        else -> {
                            return false
                        }
                    }
                }
            },
        )
        val closeButton: FrameLayout =
            ui.icon("iconCross", "Закрыть", 32f, 18f, android.graphics.Color.WHITE, Runnable { close(null) })
        closeButton.setBackground(ui.capsule(0x25ffffff, 16f))
        val closeBox: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(ui.dp(32f), ui.dp(32f), Gravity.TOP or Gravity.RIGHT)
        closeBox.setMargins(0, ui.dp(14f), ui.dp(14f), 0)
        handle.addView(closeButton, closeBox)
        val scroll: ScrollView = ScrollView(host)
        scroll.setVerticalScrollBarEnabled(false)
        layout.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        body = ui.column()
        body.setPadding(ui.dp(16f), 0, ui.dp(16f), ui.dp(24f))
        scroll.addView(body)

        root.setOnApplyWindowInsetsListener(
            View.OnApplyWindowInsetsListener { v: View?, insets: android.view.WindowInsets? ->
                root.setPadding(
                    insets!!.getSystemWindowInsetLeft(),
                    insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(),
                    0,
                )
                body.setPadding(ui.dp(16f), 0, ui.dp(16f), ui.dp(24f) + insets.getSystemWindowInsetBottom())
                insets
            },
        )
        root.addOnLayoutChangeListener(
            OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, oldL: Int, oldT: Int, oldR: Int, oldB: Int ->
                val width: Int = kotlin.math.min(ui.dp(600f), r - l - root.getPaddingLeft() - root.getPaddingRight())
                val params: FrameLayout.LayoutParams = panel.getLayoutParams() as FrameLayout.LayoutParams
                if (width > 0 && params.width != width) {
                    params.width = width
                    panel.setLayoutParams(params)
                }
            },
        )
    }

    fun entity(item: Catalog.Item): ActionSheet {
        val row: LinearLayout = ui.row()
        row.addView(
            host.art(item, (if ("artist" == item.type) 26 else 6).toFloat()),
            LinearLayout.LayoutParams(ui.dp(52f), ui.dp(52f)),
        )
        val labels: LinearLayout = ui.column()
        val box: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        box.leftMargin = ui.dp(12f)
        row.addView(labels, box)
        val title: TextView = ui.text(item.title, 16f, android.graphics.Color.WHITE, true)
        ui.lines(title, 1)
        labels.addView(title)
        if (!item.subtitle.isEmpty()) {
            val subtitle: TextView = ui.text(item.subtitle, 16f, IosShelfUi.SUBTITLE, false)
            ui.lines(subtitle, 1)
            labels.addView(subtitle)
        }
        body.addView(row)
        return this
    }

    fun wave(
        item: Catalog.Item,
        play: Runnable?,
    ): ActionSheet {
        val button: FrameLayout = FrameLayout(host)
        button.setBackground(
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(-0x89be3f, -0x54b779, -0x8aac4f),
            ),
        )
        button.setOutlineProvider(
            object : ViewOutlineProvider() {
                override fun getOutline(
                    v: View,
                    out: android.graphics.Outline,
                ) {
                    out.setRoundRect(0, 0, v.getWidth(), v.getHeight(), ui.dp(36f).toFloat())
                }
            },
        )
        button.setClipToOutline(true)
        val texture: ImageView = ImageView(host)
        IosAssets.apply(texture, "vibeStationPopIndigo")
        texture.setScaleType(ImageView.ScaleType.CENTER_CROP)
        texture.setAlpha(.70f)
        button.addView(texture, FrameLayout.LayoutParams(-1, -1))
        val row: LinearLayout = ui.row()
        row.setPadding(ui.dp(24f), 0, ui.dp(16f), 0)
        row.addView(ui.icon("iconPlay", null, 36f, 36f, android.graphics.Color.WHITE, null))
        val labels: LinearLayout = ui.column()
        labels.setPadding(ui.dp(8f), 0, 0, 0)
        labels.addView(ui.text("Моя волна на основе", 13f, -0x26000001, false))
        val title: TextView = ui.headline(item.title, 20f, android.graphics.Color.WHITE)
        ui.lines(title, 1)
        labels.addView(title)
        row.addView(labels)
        button.addView(row, FrameLayout.LayoutParams(-1, -1))
        button.setContentDescription("Моя волна на основе " + item.title)
        button.setOnClickListener(View.OnClickListener { v: View? -> close(play) })
        addBlock(button, 72, 16)
        return this
    }

    fun group(vararg entries: ActionSheet.Entry?): ActionSheet {
        val island: LinearLayout = ui.column()
        island.setBackground(ui.capsule(0x14ffffff, 16f))
        island.setClipToOutline(true)
        island.setPadding(0, ui.dp(4f), 0, ui.dp(4f))
        for (entry: ActionSheet.Entry? in entries) {
            if (entry == null) continue
            if (island.getChildCount() > 0) {
                val preceding: View = island.getChildAt(island.getChildCount() - 1)
                val separator: ColorDrawable = ColorDrawable(IosShelfUi.DIVIDER)
                preceding.getOverlay().add(separator)
                preceding.addOnLayoutChangeListener(
                    OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, oldL: Int, oldT: Int, oldR: Int, oldB: Int ->
                        separator.setBounds(
                            ui.dp(16f),
                            b - t - kotlin.math.max(1, ui.dp(.5f)),
                            r - l,
                            b - t,
                        )
                    },
                )
            }
            val row: LinearLayout = ui.row()
            row.setPadding(ui.dp(16f), 0, ui.dp(16f), 0)
            row.addView(ui.icon(entry.icon, null, 24f, 24f, entry.tint, null))
            val title: TextView = ui.text(entry.title, 16f, android.graphics.Color.WHITE, false)
            ui.lines(title, 1)
            title.setPadding(ui.dp(12f), 0, 0, 0)
            row.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            row.setContentDescription(entry.title)
            row.setFocusable(true)
            row.setBackground(
                RippleDrawable(
                    ColorStateList.valueOf(0x22ffffff),
                    null,
                    ColorDrawable(android.graphics.Color.WHITE),
                ),
            )
            row.setOnClickListener(View.OnClickListener { v: View? -> close(entry.action) })
            island.addView(row, LinearLayout.LayoutParams(-1, ui.dp(48f)))
        }
        if (island.getChildCount() > 0) addBlock(island, -2, 8)
        return this
    }

    private fun addBlock(
        view: View?,
        height: Int,
        gap: Int,
    ) {
        val box: LinearLayout.LayoutParams =
            LinearLayout.LayoutParams(-1, if (height < 0) height else ui.dp(height.toFloat()))
        if (body.getChildCount() > 0) box.topMargin = ui.dp(gap.toFloat())
        body.addView(view, box)
    }

    @JvmOverloads
    fun show(source: Window? = host.getWindow()) {
        if (host.isFinishing() || host.isDestroyed()) return
        dialog.setContentView(root)
        val window: Window = dialog.getWindow()!!
        window.setWindowAnimations(0)
        window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setStatusBarColor(android.graphics.Color.TRANSPARENT)
        window.setNavigationBarColor(android.graphics.Color.TRANSPARENT)
        window.getDecorView().setSystemUiVisibility(
            (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            ),
        )
        if (android.os.Build.VERSION.SDK_INT >= 29) window.setNavigationBarContrastEnforced(false)
        window.setLayout(-1, -1)
        val animate: Boolean = ValueAnimator.areAnimatorsEnabled()
        if (animate) {
            panel.setAlpha(0f)
            shade.setAlpha(0f)
        }
        dialog.show()
        root.requestApplyInsets()
        panel.post(
            Runnable {
                if (!dialog.isShowing() || closing) return@Runnable
                ActionSheet.captureBackdrop(source, panel, material, .21f)
                if (animate) {
                    panel.setTranslationY(panel.getHeight().toFloat())
                    panel.setAlpha(1f)
                    panel
                        .animate()
                        .translationY(0f)
                        .setDuration(350)
                        .start()
                    shade
                        .animate()
                        .alpha(1f)
                        .setDuration(350)
                        .start()
                }
            },
        )
    }

    private fun close(action: Runnable?) {
        if (closing) return
        closing = true
        val done: Runnable =
            Runnable {
                dialog.dismiss()
                if (action != null && !host.isFinishing() && !host.isDestroyed()) action.run()
            }
        if (!ValueAnimator.areAnimatorsEnabled() || !panel.isLaidOut()) {
            done.run()
            return
        }
        shade
            .animate()
            .alpha(0f)
            .setDuration(300)
            .start()
        panel
            .animate()
            .translationY(panel.getHeight().toFloat())
            .setDuration(300)
            .withEndAction(done)
            .start()
    }

    companion object {
        @JvmStatic fun captureBackdrop(
            window: Window?,
            region: View,
            image: ImageView,
            opacity: Float,
        ) {
            if (window == null || !window.getDecorView().isAttachedToWindow() || !region.isAttachedToWindow()) return
            val screen: IntArray = IntArray(2)
            val origin: IntArray = IntArray(2)
            region.getLocationOnScreen(screen)
            window.getDecorView().getLocationOnScreen(origin)
            val x: Int = screen[0] - origin[0]
            val y: Int = screen[1] - origin[1]
            val area: android.graphics.Rect = android.graphics.Rect(x, y, x + region.getWidth(), y + region.getHeight())
            if (!area.intersect(0, 0, window.getDecorView().getWidth(), window.getDecorView().getHeight())) return
            val scale: Int =
                kotlin.math.max(4, java.lang.Math.round(5 * region.getResources().getDisplayMetrics().density))
            val sample: Bitmap =
                Bitmap.createBitmap(
                    kotlin.math.max(1, area.width() / scale),
                    kotlin.math.max(1, area.height() / scale),
                    Bitmap.Config.ARGB_8888,
                )
            try {
                PixelCopy.request(
                    window,
                    area,
                    sample,
                    OnPixelCopyFinishedListener { result: Int ->
                        if (result != PixelCopy.SUCCESS || !image.isAttachedToWindow()) {
                            sample.recycle()
                            return@OnPixelCopyFinishedListener
                        }
                        SampledBackdrop.blur(sample, 4)
                        image.setImageBitmap(sample)
                        image.setAlpha(opacity)
                    },
                    region.getHandler(),
                )
            } catch (ignored: java.lang.IllegalArgumentException) {
                sample.recycle()
                // A detached player surface can disappear between a tap and the first sheet frame.
            }
        }
    }
}
