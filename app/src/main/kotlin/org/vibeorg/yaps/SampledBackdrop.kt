package org.vibeorg.yaps

import android.graphics.Bitmap
import android.graphics.Color
import java.nio.IntBuffer
import kotlin.math.max
import kotlin.math.min

/** Three separable box passes on a downsampled backdrop, with a constant-time sliding window. */
internal object SampledBackdrop {
    @JvmStatic
    fun blur(
        bitmap: Bitmap,
        radius: Int,
    ) {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        blur(pixels, IntArray(pixels.size), width, height, radius)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
    }

    /** Android getPixels() unpremultiplies transparent colors. Blur native RGBA bytes before compositing instead. */
    @JvmStatic
    fun blurPremultiplied(
        bitmap: Bitmap,
        radius: Int,
    ) {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(bitmap.byteCount / Integer.BYTES)
        val buffer = IntBuffer.wrap(pixels)
        bitmap.copyPixelsToBuffer(buffer)
        blur(pixels, IntArray(pixels.size), width, height, radius)
        buffer.rewind()
        bitmap.copyPixelsFromBuffer(buffer)
    }

    @JvmStatic
    fun blur(
        pixels: IntArray,
        scratch: IntArray,
        width: Int,
        height: Int,
        radius: Int,
    ) {
        repeat(3) {
            box(pixels, scratch, width, height, radius, true)
            box(scratch, pixels, width, height, radius, false)
        }
    }

    private fun box(
        src: IntArray,
        dst: IntArray,
        w: Int,
        h: Int,
        radius: Int,
        horizontal: Boolean,
    ) {
        val lines = if (horizontal) h else w
        val length = if (horizontal) w else h
        val stride = if (horizontal) 1 else w
        val diameter = 2 * radius + 1
        for (line in 0 until lines) {
            val start = if (horizontal) line * w else line
            var a = 0
            var r = 0
            var g = 0
            var b = 0
            for (k in -radius..radius) {
                val c = src[start + stride * min(length - 1, max(0, k))]
                a += Color.alpha(c)
                r += Color.red(c)
                g += Color.green(c)
                b += Color.blue(c)
            }
            for (i in 0 until length) {
                dst[start + i * stride] = Color.argb(a / diameter, r / diameter, g / diameter, b / diameter)
                val remove = src[start + stride * max(0, i - radius)]
                val add = src[start + stride * min(length - 1, i + radius + 1)]
                a += Color.alpha(add) - Color.alpha(remove)
                r += Color.red(add) - Color.red(remove)
                g += Color.green(add) - Color.green(remove)
                b += Color.blue(add) - Color.blue(remove)
            }
        }
    }
}
