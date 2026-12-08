package org.vibeorg.yaps

import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView

/** A static artwork backdrop; animated overlays and the original cover stay sharp.  */
internal class BlurredArtwork private constructor(
    host: MainActivity,
    private val photo: View,
    radiusDp: Int,
) : FrameLayout(host) {
    private val image: ImageView?
    private val stride: Int
    private val radius: Int
    private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val bounds = RectF()
    private var texture: Bitmap? = null
    private var sample: android.graphics.Canvas? = null
    private var lastDrawable: Drawable? = null
    private var freshSize = false

    init {
        image = BlurredArtwork.imageIn(photo)
        stride = kotlin.math.max(1, host.dp(8f))
        radius = kotlin.math.max(1, java.lang.Math.round(host.dp(radiusDp.toFloat()) / stride.toFloat()))
        addView(photo, FrameLayout.LayoutParams(-1, -1))
    }

    override fun onSizeChanged(
        width: Int,
        height: Int,
        oldWidth: Int,
        oldHeight: Int,
    ) {
        bounds.set(0f, 0f, width.toFloat(), height.toFloat())
        if (width <= 0 || height <= 0) return
        val columns: Int = kotlin.math.max(1, (width + stride - 1) / stride)
        val rows: Int = kotlin.math.max(1, (height + stride - 1) / stride)
        texture = Bitmap.createBitmap(columns, rows, Bitmap.Config.ARGB_8888)
        sample = android.graphics.Canvas(texture!!)
        sample!!.scale(columns / width.toFloat(), rows / height.toFloat())
        freshSize = true
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        if (texture == null || bounds.isEmpty()) return
        val drawable: Drawable? = if (image == null) null else image.getDrawable()
        if (freshSize || lastDrawable !== drawable) {
            texture!!.eraseColor(android.graphics.Color.BLACK)
            photo.draw(sample!!)
            SampledBackdrop.blur(texture!!, radius)
            lastDrawable = drawable
            freshSize = false
        }
        canvas.drawBitmap(texture!!, null, bounds, paint)
    }

    companion object {
        @JvmStatic fun wrap(
            host: MainActivity,
            photo: View,
            radiusDp: Int,
        ): View {
            if (Build.VERSION.SDK_INT >= 31) {
                val radius: Int = host.dp(radiusDp.toFloat())
                photo.setRenderEffect(
                    android.graphics.RenderEffect.createBlurEffect(
                        radius.toFloat(),
                        radius.toFloat(),
                        Shader.TileMode.CLAMP,
                    ),
                )
                return photo
            }
            return BlurredArtwork(host, photo, radiusDp)
        }

        private fun imageIn(view: View?): ImageView? {
            if (view is ImageView) return view
            if (view is ViewGroup) {
                val group: ViewGroup = view
                for (i: Int in 0..<group.getChildCount()) {
                    val image: ImageView? = BlurredArtwork.imageIn(group.getChildAt(i))
                    if (image != null) return image
                }
            }
            return null
        }
    }
}
