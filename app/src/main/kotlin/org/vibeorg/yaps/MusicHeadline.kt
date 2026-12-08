package org.vibeorg.yaps

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import kotlin.math.ceil
import kotlin.math.max

/** YS Display headline with the Figma baseline and room for ink outside its line box. */
internal class MusicHeadline(
    context: Context,
    private val title: String,
    sizeSp: Float,
    textColor: Int,
) : View(context) {
    private val paint =
        TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = textColor
            typeface = IosAssets.display(context, true)
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sizeSp, resources.displayMetrics)
        }
    private var displayed = ""
    private val baseline = paint.fontMetrics.let { (paint.textSize - (it.descent - it.ascent)) * .5f - it.ascent }

    init {
        contentDescription = title
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        val naturalWidth = ceil(paint.measureText(title)).toInt()
        val naturalHeight = ceil(max(paint.textSize, baseline + paint.descent()) + 1).toInt()
        setMeasuredDimension(resolveSize(naturalWidth, widthMeasureSpec), resolveSize(naturalHeight, heightMeasureSpec))
    }

    override fun onSizeChanged(
        w: Int,
        h: Int,
        oldw: Int,
        oldh: Int,
    ) {
        displayed = TextUtils.ellipsize(title, paint, w.toFloat(), TextUtils.TruncateAt.END).toString()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawText(displayed, 0f, baseline, paint)
    }
}
