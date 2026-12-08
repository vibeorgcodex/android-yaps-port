package org.vibeorg.yaps

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.max

/** The same LTR book cover used in shelves, search, the mix, the reader and the action bar.  */
internal class BookFigure
    @JvmOverloads
    constructor(
        context: Context,
        cover: View,
        private val fixedRadiusDp: Float = -1f,
    ) : FrameLayout(context) {
        private val outline = Path()
        private val spine = Paint(Paint.ANTI_ALIAS_FLAG)
        private val border =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = 0x14ffffff
                // The outer half of the stroke is clipped to the cover contour.
                strokeWidth = 2 * .67f * resources.displayMetrics.density
            }
        private val artwork = findImage(cover)
        private var spineWidth = 0f

        init {
            addView(cover, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }

        override fun onSizeChanged(
            width: Int,
            height: Int,
            oldWidth: Int,
            oldHeight: Int,
        ) {
            super.onSizeChanged(width, height, oldWidth, oldHeight)
            val density = resources.displayMetrics.density
            val heightDp = height / density
            val radius = density * (if (fixedRadiusDp >= 0) fixedRadiusDp else dimension(heightDp, 8f, 12f, 12f))
            outline.reset()
            outline.addRoundRect(
                0f,
                0f,
                width.toFloat(),
                height.toFloat(),
                floatArrayOf(0f, 0f, radius, radius, radius, radius, 0f, 0f),
                Path.Direction.CW,
            )
            spineWidth = density * dimension(heightDp, 12f, 16f, 20f)
            spine.shader =
                LinearGradient(
                    0f,
                    0f,
                    max(1f, spineWidth),
                    0f,
                    intArrayOf(0, 0x29000000, 0x14000000, 0),
                    floatArrayOf(0f, .3462f, .7f, 1f),
                    Shader.TileMode.CLAMP,
                )
        }

        override fun dispatchDraw(canvas: Canvas) {
            val saved = canvas.save()
            canvas.clipPath(outline)
            canvas.drawColor(0xff1f1f1f.toInt())
            super.dispatchDraw(canvas)
            if (artwork == null || artwork.drawable != null) {
                // A neutral gray at 16% produces the 8%-white difference blend on opaque covers.
                canvas.drawColor(0x29808080)
                canvas.drawRect(0f, 0f, spineWidth, height.toFloat(), spine)
                canvas.drawPath(outline, border)
            }
            canvas.restoreToCount(saved)
        }

        companion object {
            private fun findImage(view: View): ImageView? {
                if (view is ImageView) return view
                if (view is ViewGroup) {
                    for (index in 0 until view.childCount) {
                        val child = findImage(view.getChildAt(index))
                        if (child != null) return child
                    }
                }
                return null
            }

            // BookFigureGeometry in SwiftUI interpolates between the small, medium and large book sizes.
            @JvmStatic
            fun dimension(
                height: Float,
                small: Float,
                medium: Float,
                large: Float,
            ): Float {
                if (height <= 114) return small * height / 114
                if (height <= 159) return small + (medium - small) * (height - 114) / 45
                if (height <= 192) return medium + (large - medium) * (height - 159) / 33
                return large * height / 192
            }
        }
    }
