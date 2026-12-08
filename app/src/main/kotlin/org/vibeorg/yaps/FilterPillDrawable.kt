package org.vibeorg.yaps

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/** Fill, elliptical lower glow and inward border of a selected service tab. */
internal class FilterPillDrawable(
    density: Float,
) : Drawable() {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frame = RectF()
    private val border = RectF()
    private val stroke = 0.67f * density
    private var glow: Shader? = null

    override fun onBoundsChange(bounds: Rect) {
        frame.set(bounds)
        border.set(frame)
        border.inset(stroke / 2, stroke / 2)
        if (frame.isEmpty) return

        val transform =
            Matrix().apply {
                setScale(frame.width() / 2, frame.height() * 0.7375f)
                postTranslate(frame.centerX(), frame.bottom)
            }
        glow = RadialGradient(0f, 0f, 1f, GLOW, Color.TRANSPARENT, Shader.TileMode.CLAMP).apply { setLocalMatrix(transform) }
    }

    override fun draw(canvas: Canvas) {
        val radius = frame.height() / 2
        ink.style = Paint.Style.FILL
        ink.shader = null
        ink.color = BASE
        canvas.drawRoundRect(frame, radius, radius, ink)

        ink.shader = glow
        ink.color = Color.WHITE
        canvas.drawRoundRect(frame, radius, radius, ink)

        ink.shader = null
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = stroke
        ink.color = 0x4dffffff
        canvas.drawRoundRect(border, border.height() / 2, border.height() / 2, ink)
    }

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Required by the Android Drawable API")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        val BASE = IosAccentDrawable.palette(0x805c28b1.toInt())
        val GLOW = IosAccentDrawable.palette(0x4df1afe0)
    }
}
