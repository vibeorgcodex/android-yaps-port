package org.vibeorg.yaps

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.widget.SeekBar
import kotlin.math.roundToInt

/** Shared capsule scrubber for music, video and spoken-word playback. */
internal object PlayerTimeline {
    @JvmStatic
    fun create(
        context: Context,
        description: String,
        height: Int,
    ): SeekBar {
        val density = context.resources.displayMetrics.density
        val pixels = (height * density).roundToInt()
        val thin = height == 6
        val base =
            GradientDrawable().apply {
                setColor(if (thin) 0x15ffffff else 0x38ffffff)
                cornerRadius = pixels.toFloat()
            }
        val track =
            LayerDrawable(arrayOf(base, TrackCapsule(Color.WHITE, thin))).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
                for (index in 0 until numberOfLayers) {
                    setLayerHeight(index, pixels)
                    setLayerGravity(index, Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL)
                }
            }
        return SeekBar(context).apply {
            contentDescription = description
            thumb = ColorDrawable(Color.TRANSPARENT)
            thumbOffset = 0
            val pad = (6 * density).roundToInt()
            setPadding(pad, 0, pad, 0)
            splitTrack = false
            progressDrawable = track
        }
    }

    private class TrackCapsule(
        color: Int,
        private val showZero: Boolean,
    ) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

        override fun draw(canvas: Canvas) {
            if (level == 0 && !showZero) return
            val box = bounds
            val width = maxOf(box.height().toFloat(), box.width() * (level / 10000f))
            val radius = box.height() / 2f
            canvas.drawRoundRect(box.left.toFloat(), box.top.toFloat(), box.left + width, box.bottom.toFloat(), radius, radius, paint)
        }

        override fun onLevelChange(level: Int): Boolean {
            invalidateSelf()
            return true
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Required by the Android Drawable API")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
