package org.vibeorg.yaps

import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver.OnGlobalLayoutListener
import android.view.ViewTreeObserver.OnScrollChangedListener
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.ScrollView
import kotlin.math.pow

/** A scrim drawn behind fixed navigation. Only a vertical content scroll reveals it.  */
internal class ChromeFade(
    context: android.content.Context?,
    opaqueAtTop: Boolean,
) : View(context) {
    private var tailDp: Int = ChromeFade.HEADER_TAIL_DP
    private var followsHomeScroll = false
    private var headerHitHeight = 0
    private var source: View? = null
    private var scroller: View? = null
    private var engaged = false
    private val transition = ValueAnimator()
    private val scrollChanged = OnScrollChangedListener { this.sync() }
    private val layoutChanged = OnGlobalLayoutListener { this.sync() }

    init {
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        setBackground(ChromeFade.gradient(android.graphics.Color.BLACK, opaqueAtTop))
        setAlpha(0f)
        transition.setDuration(260)
        transition.setInterpolator(DecelerateInterpolator())
        transition.addUpdateListener(
            AnimatorUpdateListener { animation: ValueAnimator? ->
                setAlpha(animation!!.getAnimatedValue() as Float)
            },
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // The controls above us receive touches first. Empty space in the fixed header
        // belongs to navigation even while its gradient is invisible. The fading tail
        // stays transparent to input so the first content row remains usable.
        return headerHitHeight > 0 && (
            event.getActionMasked() != MotionEvent.ACTION_DOWN ||
                (event.getY() >= 0 && event.getY() < headerHitHeight)
        )
    }

    fun height(headerHeightPx: Int) {
        headerHitHeight = headerHeightPx
        val full: Int =
            headerHeightPx + java.lang.Math.round(getResources().getDisplayMetrics().density * tailDp)
        val params: ViewGroup.LayoutParams = getLayoutParams()
        if (params.height != full) {
            params.height = full
            setLayoutParams(params)
        }
    }

    fun bind(content: View?) {
        source = content
        scroller = null
        transition.cancel()
        engaged = false
        setAlpha(0f)
        sync()
    }

    private fun sync() {
        if (source == null || getVisibility() != View.VISIBLE) return
        if (scroller == null || !scroller!!.isAttachedToWindow()) {
            scroller =
                ChromeFade.verticalScroller(source)
        }
        if (followsHomeScroll) {
            val offset: Float =
                if (scroller == null) 0f else scroller!!.getScrollY() / getResources().getDisplayMetrics().density
            setAlpha(HomePolicy.headerOpacity(offset.toDouble()).toFloat())
            return
        }
        val moved: Boolean = scroller != null && (scroller!!.getScrollY() > 0 || scroller!!.canScrollVertically(-1))
        if (moved == engaged) return
        engaged = moved
        transition.cancel()
        if (!moved || !isAttachedToWindow() || !isShown()) {
            setAlpha((if (moved) 1 else 0).toFloat())
        } else {
            transition.setFloatValues(getAlpha(), 1f)
            transition.start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        getViewTreeObserver().addOnScrollChangedListener(scrollChanged)
        getViewTreeObserver().addOnGlobalLayoutListener(layoutChanged)
        sync()
    }

    override fun onDetachedFromWindow() {
        if (getViewTreeObserver().isAlive()) {
            getViewTreeObserver().removeOnScrollChangedListener(scrollChanged)
            getViewTreeObserver().removeOnGlobalLayoutListener(layoutChanged)
        }
        transition.cancel()
        engaged = false
        setAlpha(0f)
        super.onDetachedFromWindow()
    }

    private class FadeDrawable(
        color: Int,
        atTop: Boolean,
    ) : Drawable() {
        private val paint = android.graphics.Paint(android.graphics.Paint.DITHER_FLAG)
        private val colors = IntArray(FadeDrawable.STOPS)

        init {
            val alpha: Int = android.graphics.Color.alpha(color)
            for (i: Int in 0..<FadeDrawable.STOPS) {
                val t: Double =
                    (if (atTop) i else FadeDrawable.STOPS - 1 - i).toDouble() / (FadeDrawable.STOPS - 1)
                val lightness: Double = 50 * (1 - kotlin.math.cos(java.lang.Math.PI * t))
                val y: Double = if (lightness <= 8) lightness / 903.3 else ((lightness + 16) / 116).pow(3.0)
                val srgb: Double = if (y <= .0031308) 12.92 * y else 1.055 * y.pow(1 / 2.4) - .055
                colors[i] = java.lang.Math.round(alpha * (1f - srgb.toFloat())) shl 24 or (color and 0xffffff)
            }
        }

        override fun onBoundsChange(bounds: android.graphics.Rect) {
            if (bounds.height() > 0) {
                paint.setShader(
                    android.graphics.LinearGradient(
                        0f,
                        bounds.top.toFloat(),
                        0f,
                        bounds.bottom.toFloat(),
                        colors,
                        null,
                        Shader.TileMode.CLAMP,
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

        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        companion object {
            // Ease opacity in perceptual lightness. Convert neutral L* to sRGB before alpha blending
            // over the black navigation layer. The cosine envelope also eliminates a hard endpoint.
            private const val STOPS = 25
        }
    }

    companion object {
        const val HEADER_TAIL_DP: Int = 80
        const val BOTTOM_TAIL_DP: Int = 88

        @JvmStatic fun header(
            parent: FrameLayout,
            source: View?,
            headerHeightPx: Int,
        ): ChromeFade = ChromeFade.header(parent, source, headerHeightPx, false)

        @JvmStatic fun homeHeader(
            parent: FrameLayout,
            source: ScrollView?,
            headerHeightPx: Int,
        ): ChromeFade = ChromeFade.header(parent, source, headerHeightPx, true)

        private fun header(
            parent: FrameLayout,
            source: View?,
            headerHeightPx: Int,
            home: Boolean,
        ): ChromeFade {
            val fade: ChromeFade = ChromeFade(parent.getContext(), true)
            if (home) {
                fade.followsHomeScroll = true
                fade.tailDp = HomePolicy.HEADER_TAIL_DP
            }
            parent.addView(fade, FrameLayout.LayoutParams(-1, 1, Gravity.TOP))
            fade.height(headerHeightPx)
            fade.bind(source)
            return fade
        }

        private fun verticalScroller(view: View?): View? {
            if (view is ScrollView || view is ListView) return view
            if (view is ViewGroup) {
                val group: ViewGroup = view
                for (i: Int in 0..<group.getChildCount()) {
                    val child: View = group.getChildAt(i)
                    if (child.getVisibility() != View.VISIBLE) continue
                    val scroll: View? = ChromeFade.verticalScroller(child)
                    if (scroll != null) return scroll
                }
            }
            return null
        }

        @JvmStatic fun gradient(
            color: Int,
            opaqueAtTop: Boolean,
        ): Drawable = FadeDrawable(color, opaqueAtTop)
    }
}
