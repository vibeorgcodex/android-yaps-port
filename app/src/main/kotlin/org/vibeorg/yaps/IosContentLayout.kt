package org.vibeorg.yaps

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

internal object IosContentLayout {
    const val PEEK = 24f

    @JvmStatic
    fun mosaicColumns(
        available: Int,
        gutter: Int,
        minimum: Int,
    ): Int = max(3, (available + gutter) / (minimum + gutter))

    /** Distance from the left edge of the visible viewport to the next card is viewport minus 24 dp. */
    @JvmStatic
    fun peekWidth(
        viewportDp: Float,
        leadingDp: Float,
        whole: Int,
        gapDp: Float,
    ): Float = max(1f, (viewportDp - leadingDp - PEEK) / max(1, whole) - gapDp)

    @JvmStatic
    fun shelfCard(
        viewportDp: Float,
        phoneWhole: Int,
        gapDp: Int,
        maxCardDp: Float,
    ): Float {
        val whole = max(phoneWhole, ceil(((viewportDp - 16 - PEEK) / (maxCardDp + gapDp)).toDouble()).toInt())
        return peekWidth(viewportDp, 16f, whole, gapDp.toFloat())
    }

    /** Centred covers, with a 24 dp portion of the rotated adjacent cover visible at each edge. */
    @JvmStatic
    fun bookPromoStep(
        viewport: Float,
        width: Float,
        height: Float,
    ): Float {
        val tilt = Math.toRadians(3.0)
        val rotatedHalf = .43f * (width * cos(tilt) + height * sin(tilt)).toFloat()
        return max(1f, viewport / 2 + rotatedHalf - PEEK)
    }

    @JvmStatic
    fun albumShelfWidth(viewport: Float): Float {
        val whole = max(2, ceil(((viewport - 16) / 232f - .5f).toDouble()).toInt())
        return max(1f, (viewport - 16 - 8 * whole) / (whole + .5f))
    }

    @JvmStatic
    fun mediumMusicCard(viewportDp: Float): Float = shelfCard(viewportDp, 2, 8, 224f)

    @JvmStatic
    fun collectionCard(viewportDp: Float): Float = shelfCard(viewportDp, 4, 8, 192f)
}
