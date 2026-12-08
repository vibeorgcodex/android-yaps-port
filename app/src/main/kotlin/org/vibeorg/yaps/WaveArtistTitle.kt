package org.vibeorg.yaps

import android.content.Context
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView

/** Fits the shaped artist credit into the one- or two-line nameplate. */
internal class WaveArtistTitle(
    context: Context,
) : TextView(context) {
    private var measuredText = ""
    private var measuredWidth = -1
    private var measuredHeight = -1

    init {
        typeface = IosAssets.display(context, true)
        gravity = Gravity.CENTER
        includeFontPadding = false
        ellipsize = TextUtils.TruncateAt.END
        breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        val value = text.toString()
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        if (width > 0 && (width != measuredWidth || height != measuredHeight || value != measuredText)) {
            measuredWidth = width
            measuredHeight = height
            measuredText = value
            val probe = TextPaint(paint)
            val scale = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, resources.displayMetrics)
            var size = 56
            var lines = 1
            while (size >= 32) {
                probe.textSize = scale * size
                val metrics = probe.fontMetricsInt
                if (probe.measureText(value) <= width && metrics.descent - metrics.ascent <= height) break
                size--
            }
            if (size < 32) {
                lines = 2
                size = 32
                while (size > 24) {
                    probe.textSize = scale * size
                    val layout =
                        StaticLayout
                            .Builder
                            .obtain(value, 0, value.length, probe, width)
                            .setIncludePad(false)
                            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
                            .build()
                    if (layout.lineCount <= 2 && layout.height <= height) break
                    size--
                }
            }
            maxLines = lines
            setTextSize(TypedValue.COMPLEX_UNIT_PX, scale * size)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
