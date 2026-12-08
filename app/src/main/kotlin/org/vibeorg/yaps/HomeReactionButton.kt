package org.vibeorg.yaps

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

/** A single 40dp face stays attached while its leading edge and label collapse.  */
internal class HomeReactionButton(
    private val host: MainActivity,
    icon: String?,
    caption: String?,
    action: String?,
    private var wideLayout: Boolean,
    availableWidth: Int,
    private val dismiss: View,
) : FrameLayout(host) {
    private val glyph: ImageView
    private val title: TextView
    private val openWidth: Int
    private var collapse: ValueAnimator? = null
    private var expansion = 0f

    init {
        setId(R.id.promo_save_reaction)
        setFocusable(true)
        setContentDescription(action)
        setClipToOutline(true)
        setOutlineProvider(
            object : ViewOutlineProvider() {
                override fun getOutline(
                    view: View,
                    shape: android.graphics.Outline,
                ) {
                    shape.setRoundRect(visibleLeft(), 0, view.getWidth(), view.getHeight(), view.getHeight() / 2f)
                }
            },
        )
        glyph = ImageView(host)
        glyph.setScaleType(ImageView.ScaleType.FIT_CENTER)
        IosAssets.apply(glyph, icon)
        glyph.setColorFilter(android.graphics.Color.WHITE)
        glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        addView(glyph, FrameLayout.LayoutParams(host.dp(20f), host.dp(20f), Gravity.LEFT or Gravity.CENTER_VERTICAL))

        title = TextView(host)
        title.setId(R.id.promo_reaction_label)
        title.setText(caption)
        title.setTextColor(android.graphics.Color.WHITE)
        title.setTypeface(IosAssets.text(host, true))
        title.setTextSize(15f)
        title.setSingleLine(true)
        title.setEllipsize(android.text.TextUtils.TruncateAt.END)
        title.setIncludeFontPadding(false)
        title.setGravity(Gravity.CENTER_VERTICAL)
        title.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        val textWidth: Int =
            kotlin.math.min(
                kotlin.math.ceil(title.getPaint().measureText(caption).toDouble()).toInt(),
                kotlin.math.max(0, availableWidth - host.dp(62f)),
            )
        val label: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(textWidth, -1, Gravity.LEFT or Gravity.CENTER_VERTICAL)
        label.leftMargin = host.dp(42f)
        addView(title, label)
        openWidth = host.dp(62f) + textWidth
        setExpansion((if (wideLayout) 1 else 0).toFloat())
        title.setAlpha((if (wideLayout) 1 else 0).toFloat())
    }

    override fun onMeasure(
        widthSpec: Int,
        heightSpec: Int,
    ) {
        val width: Int = if (wideLayout) openWidth else host.dp(40f)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(host.dp(40f), MeasureSpec.EXACTLY),
        )
    }

    private fun visibleLeft(): Int =
        kotlin.math.max(
            0,
            getWidth() - java.lang.Math.round(host.dp(40f) + (openWidth - host.dp(40f)) * expansion),
        )

    private fun setExpansion(progress: Float) {
        expansion = progress
        val left: Int = visibleLeft()
        glyph.setTranslationX(left + host.dp(10f) + host.dp(6f) * progress)
        title.setTranslationX(left.toFloat())
        dismiss.setTranslationX(left.toFloat())
        invalidateOutline()
        invalidate()
    }

    override fun onSizeChanged(
        width: Int,
        height: Int,
        previousWidth: Int,
        previousHeight: Int,
    ) {
        super.onSizeChanged(width, height, previousWidth, previousHeight)
        setExpansion(expansion)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN && event.getX() < visibleLeft()) return false
        return super.dispatchTouchEvent(event)
    }

    private fun finishCollapse() {
        setExpansion(0f)
        wideLayout = false
        requestLayout()
    }

    fun collapse() {
        if (expansion == 0f || collapse != null) return
        if (!ValueAnimator.areAnimatorsEnabled()) {
            title.setAlpha(0f)
            finishCollapse()
            return
        }
        title
            .animate()
            .alpha(0f)
            .setDuration(HomeReactionButton.LABEL_FADE_MS.toLong())
            .setInterpolator(DecelerateInterpolator())
            .start()
        collapse = ValueAnimator.ofFloat(expansion, 0f)
        collapse!!.setDuration(HomeReactionButton.collapseDuration(host))
        // SwiftUI smooth(extraBounce: 0) is a monotone, critically damped settling motion.
        collapse!!.setInterpolator(PathInterpolator(.30f, 0f, .19f, 1f))
        collapse!!.addUpdateListener(AnimatorUpdateListener { frame: ValueAnimator? -> setExpansion(frame!!.getAnimatedValue() as Float) })
        collapse!!.addListener(
            object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (collapse !== animation) return
                    collapse = null
                    finishCollapse()
                }
            },
        )
        collapse!!.start()
    }

    fun select(
        filledIcon: String?,
        color: Int,
    ) {
        if (filledIcon != null) IosAssets.apply(glyph, filledIcon)
        glyph.setColorFilter(color)
        title.setTextColor(color)
        setSelected(true)
    }

    override fun onDetachedFromWindow() {
        if (collapse != null) {
            collapse!!.cancel() // onAnimationEnd releases the wide hit area.
            title.animate().cancel()
            title.setAlpha(0f)
        }
        super.onDetachedFromWindow()
    }

    companion object {
        const val COLLAPSE_MS: Int = 600
        const val REDUCED_COLLAPSE_MS: Int = 150
        const val LABEL_FADE_MS: Int = 180

        @JvmStatic fun collapseDuration(host: MainActivity): Long {
            val scale: Float =
                android.provider.Settings.Global.getFloat(
                    host.getContentResolver(),
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f,
                )
            if (scale <= 0) return 0
            return (
                if (scale <
                    1
                ) {
                    java.lang.Math.round(HomeReactionButton.REDUCED_COLLAPSE_MS / scale)
                } else {
                    HomeReactionButton.COLLAPSE_MS
                }
            ).toLong()
        }
    }
}
