package org.vibeorg.yaps

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.OverScroller
import java.util.function.IntConsumer
import java.util.function.IntFunction

/** The iOS station wheel. Native drag and fling distance select a slot on a circular rail.  */
internal class StationDrum(
    host: MainActivity,
    private val count: Int,
    private var selected: Int,
    artwork: IntFunction<View>,
    private val select: IntConsumer,
    play: IntConsumer,
) : HorizontalScrollView(host) {
    private val step: Int
    private val petalWidth: Int
    private val petalHeight: Int
    private val petalPivot: Int
    private val radius: Int
    private val rail: LinearLayout?
    private val projection: OverScroller
    private var measuredWidth = 0
    private var flung = false
    private var snap: ValueAnimator? = null

    init {
        setTag(selected)
        step = host.dp(380f * kotlin.math.sin(java.lang.Math.toRadians(18.5)).toFloat())
        radius = host.dp(380f)
        petalWidth = host.dp(213f)
        petalHeight = host.dp(278f)
        petalPivot = host.dp(149f)
        projection = OverScroller(host)
        setHorizontalScrollBarEnabled(false)
        setOverScrollMode(View.OVER_SCROLL_NEVER)
        setLayoutDirection(View.LAYOUT_DIRECTION_LTR)
        rail = LinearLayout(host)
        rail.setClipToPadding(false)
        rail.setClipChildren(false)
        for (index: Int in 0..<5 * count) {
            val physical: Int = index
            val station: Int = index % count
            val slot: FrameLayout = FrameLayout(host)
            slot.setClipChildren(false)
            slot.setClipToPadding(false)
            val petal: View = artwork.apply(station)
            slot.setContentDescription(petal.getContentDescription())
            petal.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
            val frame: FrameLayout.LayoutParams =
                FrameLayout.LayoutParams(petalWidth, petalHeight, Gravity.TOP or Gravity.LEFT)
            frame.leftMargin = step / 2 - petalPivot
            slot.addView(petal, frame)
            slot.setOnClickListener(
                View.OnClickListener { v: View? ->
                    if (kotlin.math.abs(getScrollX() - physical * step) <= 1) {
                        play.accept(station)
                    } else {
                        settle(physical)
                    }
                },
            )
            rail.addView(slot, LinearLayout.LayoutParams(step, petalHeight))
        }
        addView(rail, FrameLayout.LayoutParams(-2, petalHeight))
    }

    override fun onMeasure(
        widthSpec: Int,
        heightSpec: Int,
    ) {
        val width: Int = MeasureSpec.getSize(widthSpec)
        val inset: Int = kotlin.math.max(0, (width - step) / 2)
        if (rail!!.getPaddingLeft() != inset) rail.setPadding(inset, 0, width - step - inset, 0)
        super.onMeasure(widthSpec, heightSpec)
    }

    override fun onLayout(
        changed: Boolean,
        l: Int,
        t: Int,
        r: Int,
        b: Int,
    ) {
        super.onLayout(changed, l, t, r, b)
        if (measuredWidth != getWidth()) {
            measuredWidth = getWidth()
            cancelSnap()
            scrollTo((2 * count + selected) * step, 0)
        }
        transform()
    }

    override fun onScrollChanged(
        l: Int,
        t: Int,
        oldL: Int,
        oldT: Int,
    ) {
        super.onScrollChanged(l, t, oldL, oldT)
        transform()
    }

    private fun transform() {
        if (rail == null || measuredWidth == 0) return
        val position: Float = getScrollX().toFloat() / step
        for (i: Int in 0..<rail.getChildCount()) {
            val slot: FrameLayout = rail.getChildAt(i) as FrameLayout
            val relative: Float = i - position
            val distance: Float = kotlin.math.abs(relative)
            val art: View = slot.getChildAt(0)
            // Keep the touch target at the slot centre. Only its oversized artwork follows the arc.
            val angle: Double = java.lang.Math.toRadians(18.5) * relative
            val arcShift: Float =
                if (kotlin.math.abs(angle) < java.lang.Math.PI / 2) {
                    radius *
                        kotlin.math
                            .sin(angle)
                            .toFloat() - relative * step
                } else {
                    0f
                }
            art.setTranslationX(arcShift)
            art.setPivotX(petalPivot.toFloat())
            art.setPivotY(petalHeight.toFloat())
            val scale: Float = kotlin.math.max(.5f, 1 - .1f * distance)
            art.setScaleX(scale)
            art.setScaleY(scale)
            val center: Boolean = java.lang.Math.round(position) == i
            if (slot.isSelected() != center) {
                slot.setSelected(center)
                slot.setId(if (center) R.id.service_vibe_selected else View.NO_ID)
            }
            slot.setTranslationZ(kotlin.math.min(2f, distance))
            slot.setImportantForAccessibility(
                if (distance * step <= getWidth() / 2f) {
                    View.IMPORTANT_FOR_ACCESSIBILITY_YES
                } else {
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                },
            )
        }
        val next: Int = java.lang.Math.floorMod(java.lang.Math.round(position), count)
        if (next == selected) return
        selected = next
        setTag(next)
        select.accept(next)
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            cancelSnap()
            flung = false
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val handled: Boolean = super.onTouchEvent(event)
        if ((event.getActionMasked() == MotionEvent.ACTION_UP && !flung) ||
            event.getActionMasked() == MotionEvent.ACTION_CANCEL
        ) {
            settle(java.lang.Math.round(getScrollX().toFloat() / step))
        }
        return handled
    }

    override fun fling(velocityX: Int) {
        flung = true
        projection.fling(getScrollX(), 0, velocityX, 0, 0, (rail!!.getChildCount() - 1) * step, 0, 0)
        val nearest: Int = java.lang.Math.round(projection.getFinalX().toFloat() / step)
        settle(nearest)
    }

    private fun settle(physical: Int) {
        cancelSnap()
        val targetPage: Int = kotlin.math.max(0, kotlin.math.min(rail!!.getChildCount() - 1, physical))
        val from: Int = getScrollX()
        val to: Int = targetPage * step
        if (from == to) {
            recenter(targetPage)
            return
        }
        val animation: ValueAnimator = ValueAnimator.ofInt(from, to)
        snap = animation
        animation.setInterpolator(DecelerateInterpolator())
        animation.setDuration(kotlin.math.min(750, 200L + 70L * kotlin.math.abs(to - from) / step))
        animation.addUpdateListener(
            AnimatorUpdateListener { a: ValueAnimator? ->
                scrollTo(
                    a!!.getAnimatedValue() as Int,
                    0,
                )
            },
        )
        animation.addListener(
            object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(value: Animator) {
                    if (value === snap) {
                        snap = null
                        recenter(targetPage)
                    }
                }
            },
        )
        animation.start()
    }

    private fun recenter(physical: Int) {
        scrollTo((2 * count + physical % count) * step, 0)
    }

    private fun cancelSnap() {
        val previous: ValueAnimator? = snap
        snap = null
        if (previous != null) previous.cancel()
    }

    override fun onDetachedFromWindow() {
        cancelSnap()
        super.onDetachedFromWindow()
    }

    override fun performAccessibilityAction(
        action: Int,
        args: Bundle?,
    ): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            val direction: Int = if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1
            settle(java.lang.Math.round(getScrollX().toFloat() / step) + direction)
            return true
        }
        return super.performAccessibilityAction(action, args)
    }
}
