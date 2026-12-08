package org.vibeorg.yaps

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.widget.ImageView

/** Rasterizes and caches the artwork glow used by the Mix carousel. */
internal class HomePromoGlow(
    private val host: MainActivity,
    item: Catalog.Item,
    asset: String,
    private val widthDp: Float,
    private val heightDp: Float,
    private val cornerDp: Float,
    private val scale: Float,
) : ImageView(host) {
    private val key = "${item.key()}|$asset|${item.image}|$widthDp|$heightDp|$cornerDp|$scale"

    init {
        scaleType = ScaleType.FIT_XY
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val known = cache.get(key)
        if (known != null) {
            super.setImageBitmap(known)
        } else {
            host.prepareLocalArtwork {
                val source = IosAssets.image(host, asset, 128) ?: HomeFixture.waveArtwork(host, item, 128)
                if (source != null) {
                    renderAndPost(source)
                } else if (item.image.startsWith("https://")) {
                    post { host.loadRemoteArtwork(item.image, this) }
                }
            }
        }
    }

    override fun setImageBitmap(bitmap: Bitmap?) {
        if (bitmap != null) host.prepareLocalArtwork { renderAndPost(BitmapDrawable(resources, bitmap)) }
    }

    private fun renderAndPost(source: Drawable) {
        val result = render(source, widthDp, heightDp, cornerDp, scale)
        cache.put(key, result)
        post { super.setImageBitmap(result) }
    }

    companion object {
        const val BLUR = 40f
        const val PADDING = 3 * BLUR
        private const val RASTER_SCALE = .25f
        private val cache =
            object : LruCache<String, Bitmap>(3 * 1024 * 1024) {
                override fun sizeOf(
                    key: String,
                    bitmap: Bitmap,
                ): Int = bitmap.allocationByteCount
            }

        @JvmStatic
        fun render(
            source: Drawable,
            widthDp: Float,
            heightDp: Float,
            cornerDp: Float,
            scale: Float,
        ): Bitmap {
            val width = widthDp * RASTER_SCALE
            val height = heightDp * RASTER_SCALE
            val margin = PADDING * scale * RASTER_SCALE
            val w = maxOf(1, Math.round(width + 2 * margin))
            val h = maxOf(1, Math.round(height + 2 * margin))
            val silhouette = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            silhouette.density = Bitmap.DENSITY_NONE
            val canvas = Canvas(silhouette)
            val frame = RectF((w - width) / 2, (h - height) / 2, (w + width) / 2, (h + height) / 2)
            val corner = cornerDp * RASTER_SCALE
            val shape = Path().apply { addRoundRect(frame, corner, corner, Path.Direction.CW) }
            canvas.clipPath(shape)
            val intrinsicWidth = maxOf(1, source.intrinsicWidth)
            val intrinsicHeight = maxOf(1, source.intrinsicHeight)
            val zoom = maxOf(width / intrinsicWidth, height / intrinsicHeight)
            val cx = frame.centerX()
            val cy = frame.centerY()
            val previous = source.copyBounds()
            source.setBounds(
                Math.round(cx - intrinsicWidth * zoom / 2),
                Math.round(cy - intrinsicHeight * zoom / 2),
                Math.round(cx + intrinsicWidth * zoom / 2),
                Math.round(cy + intrinsicHeight * zoom / 2),
            )
            source.draw(canvas)
            source.bounds = previous

            // Three box passes approximate the original Gaussian before the rasters are blended.
            SampledBackdrop.blurPremultiplied(silhouette, maxOf(1, Math.round(BLUR * scale * RASTER_SCALE)))
            return silhouette
        }
    }
}
