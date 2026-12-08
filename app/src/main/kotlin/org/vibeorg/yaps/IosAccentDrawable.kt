package org.vibeorg.yaps

import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/** AccentButtonSurface.swift's base, spark, and inward border.  */
internal class IosAccentDrawable(
    context: android.content.Context,
) : Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val shape = android.graphics.Path()
    private val frame = RectF()
    private val inset = RectF()
    private val density: Float
    private var base: Shader? = null
    private var spark: Shader? = null
    private var border: Shader? = null

    init {
        density = context.getResources().getDisplayMetrics().density
    }

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        val width: Float = bounds.width().toFloat()
        val height: Float = bounds.height().toFloat()
        if (width <= 0 || height <= 0) return
        frame.set(bounds)
        shape.rewind()
        shape.addRoundRect(frame, height / 2, height / 2, android.graphics.Path.Direction.CW)
        inset.set(frame)
        inset.inset(density / 2, density / 2)
        base =
            linear(
                .9588f,
                .3202f,
                -.2382f,
                IosAccentDrawable.BASE,
                floatArrayOf(0f, .3977f, .5852f, .8224f, 1f),
            )
        border =
            linear(-1.0931f, .2017f, .9061f, IosAccentDrawable.BORDER, floatArrayOf(0f, .4759f, 1f))
        val flare: android.graphics.RadialGradient =
            android.graphics.RadialGradient(
                0f,
                0f,
                1f,
                IosAccentDrawable.SPARK,
                floatArrayOf(0f, .28f, .52f, 1f),
                Shader.TileMode.CLAMP,
            )
        val transform: android.graphics.Matrix = android.graphics.Matrix()
        transform.setScale(.2723f * width, .1059f * height)
        transform.postTranslate(frame.left + .2676f * width, frame.top)
        flare.setLocalMatrix(transform)
        spark = flare
    }

    private fun linear(
        a: Float,
        b: Float,
        c: Float,
        colors: IntArray?,
        stops: FloatArray?,
    ): android.graphics.LinearGradient {
        val gx: Float = a / frame.width()
        val gy: Float = b / frame.height()
        val length: Float = gx * gx + gy * gy
        val dx: Float = gx / length
        val dy: Float = gy / length
        val x: Float = frame.left - c * dx
        val y: Float = frame.top - c * dy
        return android.graphics.LinearGradient(x, y, x + dx, y + dy, colors!!, stops, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: android.graphics.Canvas) {
        if (base == null) return
        paint.setStyle(android.graphics.Paint.Style.FILL)
        paint.setShader(base)
        canvas.drawPath(shape, paint)
        paint.setShader(spark)
        canvas.drawPath(shape, paint)
        paint.setStyle(android.graphics.Paint.Style.STROKE)
        paint.setStrokeWidth(density)
        paint.setShader(border)
        canvas.drawRoundRect(inset, inset.height() / 2, inset.height() / 2, paint)
    }

    override fun getOutline(outline: android.graphics.Outline) {
        outline.setRoundRect(getBounds(), getBounds().height() / 2f)
    }

    override fun setAlpha(alpha: Int) {
        paint.setAlpha(alpha)
    }

    override fun setColorFilter(filter: android.graphics.ColorFilter?) {
        paint.setColorFilter(filter)
    }

    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private val BASE: IntArray =
            IosAccentDrawable.colors(-0xd6e5ac, -0xa3d74f, -0x6dd82b, -0x19971b, -0xb441b)
        private val SPARK: IntArray =
            IosAccentDrawable.colors(0x5af4dad9, 0x50f678a4, 0x2af678a4, 0x008216c5)
        private val BORDER = intArrayOf(0x1affffff, 0x59ffffff, 0x00ffffff)

        @JvmStatic fun palette(color: Int): Int =
            android.graphics.Color
                .valueOf(
                    android.graphics.Color.red(color) / 255f,
                    android.graphics.Color.green(color) / 255f,
                    android.graphics.Color.blue(color) / 255f,
                    android.graphics.Color.alpha(color) / 255f,
                    android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.DISPLAY_P3),
                ).toArgb()

        private fun colors(vararg colors: Int): IntArray {
            for (i: Int in colors.indices) colors[i] = IosAccentDrawable.palette(colors[i])
            return colors
        }
    }
}
