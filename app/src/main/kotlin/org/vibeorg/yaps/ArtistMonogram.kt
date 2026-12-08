package org.vibeorg.yaps

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import java.util.Locale
import kotlin.math.min

/** Provisional artwork for an artist without a portrait or a cached release. */
internal class ArtistMonogram(
    context: Context,
    name: String,
) : GradientDrawable() {
    @JvmField
    val initials: String = HomeMusicCaption.initials(name)

    private val letters =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = IosAssets.text(context, true)
            color = 0xe8ffffff.toInt()
            textAlign = Paint.Align.CENTER
        }

    init {
        val hue = Math.floorMod(name.lowercase(Locale.ROOT).hashCode(), 360).toFloat()
        orientation = Orientation.TL_BR
        colors =
            intArrayOf(
                Color.HSVToColor(floatArrayOf(hue, .52f, .52f)),
                Color.HSVToColor(floatArrayOf((hue + 25) % 360, .48f, .23f)),
            )
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        val box = bounds
        letters.textSize = min(box.width(), box.height()) * .33f
        val baseline = box.exactCenterY() - (letters.ascent() + letters.descent()) / 2f
        canvas.drawText(initials, box.exactCenterX(), baseline, letters)
    }
}
