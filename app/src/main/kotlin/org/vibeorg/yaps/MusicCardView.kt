package org.vibeorg.yaps

import android.graphics.Paint.FontMetricsInt
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Shared album, track, playlist and artist tile from DesignSystem/MusicCard.swift.  */
internal class MusicCardView
    @JvmOverloads
    constructor(
        host: MainActivity,
        artwork: View?,
        title: String?,
        subtitle: String,
        circle: Boolean,
        size: MusicCardView.Size,
        avatar: View? = null,
        flowingCaption: Boolean = false,
    ) : LinearLayout(host) {
        internal enum class Size(
            @JvmField val font: Int,
            @JvmField val line: Int,
        ) {
            SMALL(13, 16),
            MEDIUM(15, 20),
            LARGE(15, 20),
        }

        init {
            val ui: IosShelfUi = IosShelfUi(host)
            setOrientation(LinearLayout.VERTICAL)
            val square: FrameLayout =
                object : FrameLayout(host!!) {
                    override fun onMeasure(
                        widthSpec: Int,
                        heightSpec: Int,
                    ) {
                        val side: Int = MeasureSpec.getSize(widthSpec)
                        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY))
                    }
                }
            square.setBackground(
                ui.capsule(
                    if (flowingCaption) android.graphics.Color.TRANSPARENT else 0x14ffffff,
                    (
                        if (circle) {
                            1000
                        } else if (size == MusicCardView.Size.LARGE) {
                            18
                        } else {
                            12
                        }
                    ).toFloat(),
                ),
            )
            square.setClipToOutline(true)
            square.addView(artwork, FrameLayout.LayoutParams(-1, -1))
            addView(square, LinearLayout.LayoutParams(-1, -2))

            val hasSubtitle: Boolean = !circle && !subtitle.isEmpty()
            val caption: LinearLayout = ui.column()
            caption.setPadding(0, 0, ui.dp((if (circle) 0 else 8).toFloat()), 0)
            val captionBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
            captionBox.topMargin = ui.dp(6f)
            if (avatar != null && size == MusicCardView.Size.LARGE) {
                val credit: LinearLayout = ui.row()
                val portrait: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(40f), ui.dp(40f))
                portrait.rightMargin = ui.dp(8f)
                credit.addView(avatar, portrait)
                credit.addView(caption, LinearLayout.LayoutParams(0, -2, 1f))
                addView(credit, captionBox)
            } else {
                addView(caption, captionBox)
            }

            val name: TextView = ui.text(title, size.font.toFloat(), android.graphics.Color.WHITE, false)
            val metrics: FontMetricsInt = name.getPaint().getFontMetricsInt()
            val line: Int = kotlin.math.max(ui.dp(size.line.toFloat()), metrics.descent - metrics.ascent)
            val overlap: Int = if (!circle && size != MusicCardView.Size.SMALL) ui.dp(2f) else 0
            if (!flowingCaption) caption.setMinimumHeight(2 * line - overlap)
            name.setLineSpacing((line - (metrics.descent - metrics.ascent)).toFloat(), 1f)
            ui.lines(
                name,
                if (flowingCaption || circle || (!hasSubtitle && size == MusicCardView.Size.SMALL)) 2 else 1,
            )
            if (circle) name.setGravity(Gravity.CENTER_HORIZONTAL)
            caption.addView(name, LinearLayout.LayoutParams(-1, if (hasSubtitle && !flowingCaption) line else -2))
            if (hasSubtitle) {
                val detail: TextView = ui.text(subtitle, size.font.toFloat(), -0x66000001, false)
                ui.lines(detail, 1)
                val detailBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, line)
                detailBox.topMargin = -overlap
                caption.addView(detail, detailBox)
            }
            setContentDescription(if (hasSubtitle) title + ", " + subtitle else title)
        }
    }
