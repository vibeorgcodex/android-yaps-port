package org.vibeorg.yaps

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.View.OnAttachStateChangeListener
import android.view.ViewTreeObserver.OnPreDrawListener
import android.widget.ImageView
import java.util.WeakHashMap
import java.util.function.IntConsumer
import kotlin.math.max
import kotlin.math.min

/** A population-weighted swatch from a cover. Opposite hues never average to a muddy grey.  */
internal object ArtworkColor {
    private val cache = WeakHashMap<Bitmap, Int>()

    @JvmStatic
    fun of(
        art: Drawable?,
        fallback: Int,
    ): Int {
        if (art !is BitmapDrawable) return fallback
        val bitmap = art.bitmap
        if (bitmap == null || bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) return fallback
        val known = cache[bitmap]
        if (known != null) return if (known == 0) fallback else known
        val thumbnail = Bitmap.createScaledBitmap(bitmap, 20, 20, false)
        val samples = IntArray(400)
        thumbnail.getPixels(samples, 0, 20, 0, 0, 20, 20)
        if (thumbnail != bitmap) thumbnail.recycle()
        val result = swatch(samples, 0)
        cache[bitmap] = result
        return if (result == 0) fallback else result
    }

    @JvmStatic
    fun swatch(
        samples: IntArray,
        fallback: Int,
    ): Int {
        val bins = 24
        val weight = FloatArray(bins)
        val red = FloatArray(bins)
        val green = FloatArray(bins)
        val blue = FloatArray(bins)
        val hsv = FloatArray(3)
        var neutral = 0
        var neutralCount = 0
        for (pixel in samples) {
            if (Color.alpha(pixel) < 160) continue
            Color.colorToHSV(pixel, hsv)
            if (hsv[2] < .12f || (hsv[2] > .94f && hsv[1] < .12f)) continue
            if (hsv[1] < .18f) {
                neutral += Color.green(pixel)
                neutralCount++
                continue
            }
            val bin = ((hsv[0] + 7.5f) / 15).toInt() % bins
            // Muted brown/grey paper, highlights and near-black shadows receive less weight.
            val score = hsv[1] * hsv[1] * min(1f, hsv[2] / .55f)
            weight[bin] += score
            red[bin] += score * Color.red(pixel)
            green[bin] += score * Color.green(pixel)
            blue[bin] += score * Color.blue(pixel)
        }
        var best = 0
        for (i in 1 until bins) if (weight[i] > weight[best]) best = i
        var swatch = 0
        if (weight[best] >= 1) {
            Color.RGBToHSV(
                Math.round(red[best] / weight[best]),
                Math.round(green[best] / weight[best]),
                Math.round(blue[best] / weight[best]),
                hsv,
            )
            hsv[1] = min(.88f, max(.48f, hsv[1]))
            hsv[2] = min(.68f, max(.32f, hsv[2]))
            swatch = Color.HSVToColor(hsv)
        } else if (neutralCount > 0) {
            val level = max(48, min(105, neutral / neutralCount))
            swatch = Color.rgb(level, level, level)
        }
        return if (swatch == 0) fallback else swatch
    }

    @JvmStatic
    fun bind(
        art: ImageView,
        fallback: Int,
        apply: IntConsumer,
    ) {
        class Binding :
            OnAttachStateChangeListener,
            OnPreDrawListener {
            private var previous: Drawable? = null
            private var initialized = false

            override fun onPreDraw(): Boolean {
                val next = art.drawable
                if (!initialized || next !== previous) {
                    initialized = true
                    previous = next
                    apply.accept(of(next, fallback))
                }
                return true
            }

            override fun onViewAttachedToWindow(view: View) {
                art.viewTreeObserver.addOnPreDrawListener(this)
            }

            override fun onViewDetachedFromWindow(view: View) {
                if (art.viewTreeObserver.isAlive) art.viewTreeObserver.removeOnPreDrawListener(this)
            }
        }

        val binding = Binding()
        art.addOnAttachStateChangeListener(binding)
        binding.onPreDraw()
        if (art.isAttachedToWindow) binding.onViewAttachedToWindow(art)
    }
}
