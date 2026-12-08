package org.vibeorg.yaps

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import org.json.JSONException
import java.io.IOException

/** A delayed placeholder for an outstanding list. */
internal class DetailLoadSlot(
    private val host: MainActivity,
    shape: Shape,
    label: String,
) {
    enum class Shape { TRACKS, SHELF }

    fun interface Fetch {
        @Throws(IOException::class, JSONException::class)
        fun get(): List<Catalog.Item>
    }

    class Result(
        @JvmField val items: List<Catalog.Item>,
        @JvmField val failed: Boolean,
    ) {
        companion object {
            @JvmStatic
            fun fetch(
                fetch: Fetch,
                fallback: List<Catalog.Item>,
            ): Result =
                try {
                    Result(fetch.get(), false)
                } catch (_: IOException) {
                    Result(fallback, true)
                } catch (_: JSONException) {
                    Result(fallback, true)
                }
        }
    }

    private val skeleton = Skeleton(host, shape).apply { contentDescription = label }

    fun pending(content: LinearLayout) {
        if (skeleton.parent === content) return
        remove()
        val height = if (skeleton.shape == Shape.TRACKS) 168f else 158f
        content.addView(skeleton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, host.dp(height)))
    }

    fun finish(
        content: LinearLayout,
        result: Result,
        empty: String?,
        unavailable: String?,
    ) {
        remove()
        if (result.items.isNotEmpty()) return
        val title = (if (result.failed) unavailable else empty) ?: return
        val ui = IosShelfUi(host)
        val label = ui.text(title, 15f, IosShelfUi.SUBTITLE, false)
        label.setPadding(0, ui.dp(12f), 0, ui.dp(16f))
        content.addView(label)
    }

    private fun remove() {
        (skeleton.parent as? ViewGroup)?.removeView(skeleton)
    }

    class Skeleton(
        context: Context,
        val shape: Shape,
    ) : View(context) {
        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val offset = Matrix()
        private val visible = Rect()
        private var shimmer: LinearGradient? = null
        private var band = 0f
        private val reveal = Runnable { visibility = VISIBLE }

        init {
            visibility = GONE
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (visibility == GONE) postDelayed(reveal, 160)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(reveal)
            super.onDetachedFromWindow()
        }

        override fun onSizeChanged(
            w: Int,
            h: Int,
            oldw: Int,
            oldh: Int,
        ) {
            band = (w * .55f).coerceAtLeast(1f)
            shimmer =
                LinearGradient(
                    0f,
                    0f,
                    band,
                    0f,
                    intArrayOf(0xff222226.toInt(), 0xff343439.toInt(), 0xff222226.toInt()),
                    null,
                    Shader.TileMode.CLAMP,
                )
        }

        override fun onDraw(canvas: Canvas) {
            val gradient = shimmer ?: return
            val moving =
                ValueAnimator.areAnimatorsEnabled() && isAttachedToWindow && isShown &&
                    windowVisibility == VISIBLE && getLocalVisibleRect(visible)
            if (moving) {
                val phase = (SystemClock.uptimeMillis() % 1450) / 1450f
                offset.setTranslate(-band + phase * (width + band), 0f)
                gradient.setLocalMatrix(offset)
            }
            paint.color = 0xff222226.toInt()
            paint.shader = gradient.takeIf { moving }
            val viewport = width / density
            val saved = canvas.save()
            canvas.scale(density, density)
            if (shape == Shape.TRACKS) drawTrackRows(canvas, viewport) else drawShelf(canvas, viewport)
            canvas.restoreToCount(saved)
            if (moving) postInvalidateOnAnimation()
        }

        private fun drawTrackRows(
            canvas: Canvas,
            width: Float,
        ) {
            repeat(3) { index ->
                val y = 56f * index
                box(canvas, 4f, y + 7, 46f, y + 49, 8f)
                box(canvas, 56f, y + 12, (width * (.72f - .08f * index)).coerceAtLeast(75f), y + 25, 4f)
                box(canvas, 56f, y + 31, (width * .51f).coerceAtLeast(70f), y + 41, 4f)
            }
        }

        private fun drawShelf(
            canvas: Canvas,
            width: Float,
        ) {
            val side = ((width - 24) / 2.65f).coerceIn(1f, 112f)
            var x = 0f
            while (x < width) {
                box(canvas, x, 10f, x + side, 10 + side, 8f)
                box(canvas, x, 17 + side, x + side * .8f, 28 + side, 4f)
                x += side + 8
            }
        }

        private fun box(
            canvas: Canvas,
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            radius: Float,
        ) {
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
        }
    }
}
