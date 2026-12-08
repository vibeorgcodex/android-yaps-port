package org.vibeorg.yaps

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ScrollView

/** Circular paged strip. Only the visible page and its neighbours occupy the view tree.  */
internal abstract class ServiceSwipeStrip(
    context: android.content.Context?,
    private val count: Int,
    selected: Int,
    neighbours: Int,
    private val pageWidth: Int,
    private val pageHeight: Int,
    step: Float,
) : FrameLayout(context!!) {
    private val neighbours: Int
    private val step: Float
    private val touchSlop: Int
    private val flingVelocity: Int
    private var velocity: android.view.VelocityTracker? = null
    private var page: Int
    private var startX = 0f
    private var startY = 0f
    private var progress = 0f
    private var dragging = false
    private var animation: ValueAnimator? = null

    init {
        this.page = java.lang.Math.floorMod(selected, kotlin.math.max(count, 1))
        this.neighbours = if (count > 1) neighbours else 0
        this.step = kotlin.math.max(1f, step)
        touchSlop =
            android.view.ViewConfiguration
                .get(context!!)
                .getScaledTouchSlop()
        flingVelocity =
            android.view.ViewConfiguration
                .get(context)
                .getScaledMinimumFlingVelocity()
        setClipChildren(false)
        setClipToPadding(false)
    }

    fun populate() {
        removeAllViews()
        var slot: Int = -neighbours
        while (count > 0 && slot <= neighbours) {
            val relative: Int = slot
            val index: Int = java.lang.Math.floorMod(page + relative, count)
            val child: View = makePage(index, relative == 0)
            child.setTag(relative)
            addView(child, FrameLayout.LayoutParams(pageWidth, pageHeight, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            slot++
        }
        updateTransforms()
    }

    fun step(delta: Int) {
        if (count < 2 || animation != null) return
        finishGesture(java.lang.Integer.signum(delta))
    }

    protected abstract fun makePage(
        index: Int,
        centered: Boolean,
    ): View

    protected abstract fun transform(
        child: View?,
        relative: Float,
        step: Float,
    )

    protected abstract fun onPage(index: Int)

    protected open fun onProgress(
        page: Int,
        offset: Float,
    ) {}

    private fun updateTransforms() {
        if (count > 0) onProgress(page, progress)
        for (i: Int in 0..<getChildCount()) {
            val child: View = getChildAt(i)
            transform(child, child.getTag() as Int + progress, step)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (count < 2) return super.dispatchTouchEvent(event)
        val action: Int = event.getActionMasked()
        if (action == MotionEvent.ACTION_DOWN) {
            recycleVelocity()
            velocity = android.view.VelocityTracker.obtain()
            startX = event.getX()
            startY = event.getY()
            dragging = false
        }
        if (velocity != null) velocity!!.addMovement(event)
        val handled: Boolean = super.dispatchTouchEvent(event)
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) recycleVelocity()
        return handled
    }

    private fun horizontal(event: MotionEvent): Boolean {
        val dx: Float = kotlin.math.abs(event.getX() - startX)
        return animation == null && dx > touchSlop && dx > kotlin.math.abs(event.getY() - startY)
    }

    private fun updateDrag(event: MotionEvent) {
        dragging = true
        getParent().requestDisallowInterceptTouchEvent(true)
        progress = kotlin.math.max(-1f, kotlin.math.min(1f, (event.getX() - startX) / step))
        updateTransforms()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (count > 1 && event.getActionMasked() == MotionEvent.ACTION_MOVE && horizontal(event)) {
            updateDrag(event)
            return true
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (count < 2) return super.onTouchEvent(event)
        when (event.getActionMasked()) {
            MotionEvent.ACTION_MOVE -> {
                if (dragging || horizontal(event)) updateDrag(event)
            }

            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    val dx: Float = event.getX() - startX
                    var fling: Boolean = false
                    if (velocity != null) {
                        velocity!!.computeCurrentVelocity(1000)
                        val speed: Float = velocity!!.getXVelocity()
                        fling = kotlin.math.abs(speed) >= flingVelocity && kotlin.math.sign(dx) == kotlin.math.sign(speed)
                    }
                    finishGesture(if (kotlin.math.abs(dx) > step * .18f || fling) -kotlin.math.sign(dx).toInt() else 0)
                    dragging = false
                } else {
                    performClick()
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                if (dragging) finishGesture(0)
                dragging = false
            }

            else -> {}
        }
        // The transparent margin belongs to the carousel too. A vertical drag is left
        // available to its containing ScrollView until horizontal movement wins.
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (count < 2) return
        info.setScrollable(true)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(
        action: Int,
        arguments: Bundle?,
    ): Boolean {
        if (count > 1 && (
                action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ||
                    action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            )
        ) {
            step(if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1)
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    private fun recycleVelocity() {
        if (velocity != null) {
            velocity!!.recycle()
            velocity = null
        }
    }

    private fun finishGesture(delta: Int) {
        if (animation != null) return
        val running: ValueAnimator = ValueAnimator.ofFloat(progress, -delta.toFloat())
        animation = running
        running.setDuration(260L)
        running.setInterpolator(DecelerateInterpolator())
        running.addUpdateListener(
            AnimatorUpdateListener { frame: ValueAnimator? ->
                progress = frame!!.getAnimatedValue() as Float
                updateTransforms()
            },
        )
        running.addListener(
            object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animator: Animator) {
                    if (animation !== running) return
                    animation = null
                    progress = 0f
                    if (delta == 0) {
                        updateTransforms()
                    } else {
                        page = java.lang.Math.floorMod(page + delta, count)
                        populate()
                        onPage(page)
                    }
                }
            },
        )
        running.start()
    }

    override fun onDetachedFromWindow() {
        recycleVelocity()
        val running: ValueAnimator? = animation
        animation = null
        if (running != null) running.cancel()
        progress = 0f
        updateTransforms()
        super.onDetachedFromWindow()
    }
}
