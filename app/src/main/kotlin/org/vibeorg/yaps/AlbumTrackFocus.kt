package org.vibeorg.yaps

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ScrollView

/** Scroll and briefly highlight the recording from which this album was opened. */
internal class AlbumTrackFocus(
    @JvmField val track: Catalog.Item,
) {
    private var focusedIndex = -1

    fun includeTrack(rows: List<Catalog.Item>): List<Catalog.Item> {
        if (rows.any { it.key() == track.key() }) return rows
        // Keep the known recording visible while the rest of the track list is loading or offline.
        return rows + track
    }

    fun bind(
        scroll: ScrollView,
        row: View,
        index: Int,
    ) {
        if (row.height == 0) {
            row.addOnLayoutChangeListener(
                object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(
                        view: View,
                        left: Int,
                        top: Int,
                        right: Int,
                        bottom: Int,
                        oldLeft: Int,
                        oldTop: Int,
                        oldRight: Int,
                        oldBottom: Int,
                    ) {
                        if (bottom <= top) return
                        view.removeOnLayoutChangeListener(this)
                        bind(scroll, row, index)
                    }
                },
            )
            return
        }
        row.postDelayed({ focus(scroll, row, index) }, 50)
    }

    private fun focus(
        scroll: ScrollView,
        row: View,
        index: Int,
    ) {
        if (!row.isShown || !row.isAttachedToWindow || row.height == 0 || focusedIndex == index) return
        val bounds = Rect(0, 0, row.width, row.height)
        scroll.offsetDescendantRectToMyCoords(row, bounds)
        val maxScroll = (scroll.getChildAt(0).height - scroll.height).coerceAtLeast(0)
        val target = (bounds.centerY() - scroll.height / 2).coerceIn(0, maxScroll)
        val duration = if (ValueAnimator.areAnimatorsEnabled() && target != scroll.scrollY) 600L else 0L
        val travel =
            ObjectAnimator.ofInt(scroll, "scrollY", scroll.scrollY, target).apply {
                interpolator = AccelerateDecelerateInterpolator()
                setDuration(duration)
                start()
            }
        val shade = ColorDrawable(Color.WHITE).apply { alpha = 0 }
        row.background = shade
        row.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit

                override fun onViewDetachedFromWindow(view: View) {
                    travel.cancel()
                    row.isActivated = false
                    shade.alpha = 0
                    row.removeOnAttachStateChangeListener(this)
                }
            },
        )
        row.postDelayed({ highlight(row, shade, index) }, duration)
    }

    private fun highlight(
        row: View,
        shade: ColorDrawable,
        index: Int,
    ) {
        if (!row.isShown || !row.isAttachedToWindow) return
        focusedIndex = index
        row.isActivated = true
        ObjectAnimator.ofInt(shade, "alpha", 0, 20).setDuration(250).start()
        row.postDelayed({
            row.isActivated = false
            ObjectAnimator.ofInt(shade, "alpha", shade.alpha, 0).setDuration(600).start()
        }, 1250)
    }
}
