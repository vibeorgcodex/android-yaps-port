package org.vibeorg.yaps

import android.animation.ValueAnimator
import android.view.Choreographer
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout

/** Horizontal, finger-tracked transport shared by the mini-player and the full-size record sleeve.  */
internal abstract class TrackSwipeView(
    context: android.content.Context?,
) : FrameLayout(context!!) {
    private val slop: Int
    private val density: Float
    private var axis = 0
    private var startX = 0f
    private var startY = 0f
    private var fraction = 0f
    private var speed: android.view.VelocityTracker? = null
    private val choreographer: Choreographer = Choreographer.getInstance()
    private val deceleration = DecelerateInterpolator()
    private var settling: Choreographer.FrameCallback? = null
    private val requestedPages = java.util.ArrayDeque<Int?>()

    init {
        slop =
            android.view.ViewConfiguration
                .get(context!!)
                .getScaledTouchSlop()
        density = getResources().getDisplayMetrics().density
    }

    protected abstract fun pageWidth(): Float

    protected abstract fun canStep(direction: Int): Boolean

    protected abstract fun drawOffset(pages: Float)

    protected abstract fun step(direction: Int)

    fun pullUp() {}

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val action: Int = event.getActionMasked()
        if (settling != null) return true
        if (action == MotionEvent.ACTION_DOWN) {
            releaseTracker()
            speed = android.view.VelocityTracker.obtain()
            axis = 0
            startX = event.getX()
            startY = event.getY()
            getParent().requestDisallowInterceptTouchEvent(true)
        }
        if (speed == null) return super.dispatchTouchEvent(event)
        speed!!.addMovement(event)
        val dx: Float = event.getX() - startX
        val dy: Float = event.getY() - startY
        if (action == MotionEvent.ACTION_MOVE && axis == 0 && kotlin.math.max(
                kotlin.math.abs(dx),
                kotlin.math.abs(dy),
            ) > slop
        ) {
            axis = if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) 1 else 2
            val cancel: MotionEvent = MotionEvent.obtain(event)
            cancel.setAction(MotionEvent.ACTION_CANCEL)
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            if (axis == 2) getParent().requestDisallowInterceptTouchEvent(false)
        }
        if (axis == 0) {
            super.dispatchTouchEvent(event)
        } else if (axis == 1 && action == MotionEvent.ACTION_MOVE) {
            val pages: Float = dx / kotlin.math.max(1f, pageWidth())
            fraction =
                if (canStep(if (dx < 0) 1 else -1)) {
                    kotlin.math.max(
                        -1f,
                        kotlin.math.min(1f, pages),
                    )
                } else {
                    pages / (4 + kotlin.math.abs(pages))
                }
            drawOffset(fraction)
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            speed!!.computeCurrentVelocity(1000)
            val toward: Float = kotlin.math.sign(dx) * speed!!.getXVelocity()
            val commit: Boolean =
                action == MotionEvent.ACTION_UP && canStep(if (dx < 0) 1 else -1) &&
                    (
                        (kotlin.math.abs(dx) >= pageWidth() * .3f && toward > -500 * density) ||
                            (kotlin.math.abs(dx) >= 16 * density && toward >= 500 * density)
                    )
            if (axis == 1) {
                settle(
                    if (commit) {
                        if (dx < 0) {
                            1
                        } else {
                            -1
                        }
                    } else {
                        0
                    },
                )
            } else if (axis == 2 && action == MotionEvent.ACTION_UP && dy < -44 * density) {
                pullUp()
            }
            releaseTracker()
        }
        return true
    }

    /** Transport buttons and finger swipes settle the same three visible sleeves.  */
    fun advance(direction: Int): Boolean {
        if (kotlin.math.abs(direction) != 1 || !canStep(direction)) return false
        if (settling != null) {
            requestedPages.addLast(direction)
        } else {
            releaseTracker()
            settle(direction)
        }
        return true
    }

    private fun settle(direction: Int) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            finishPage(direction)
            return
        }
        val start: Float = fraction
        val nominalMillis: Long =
            kotlin.math.max(100, java.lang.Math.round(240 * kotlin.math.abs(-direction - start))).toLong()
        val durationScale: Float =
            android.provider.Settings.Global.getFloat(
                getContext().getContentResolver(),
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        val durationNanos: Long = kotlin.math.max(1, java.lang.Math.round(nominalMillis * durationScale * 1000000.0))
        // A late vsync must not jump across the entire sleeve. On a 60/90/120 Hz
        // display without missed frames, elapsed frame time advances at the original rate.
        val maxFrameNanos: Long = kotlin.math.max(1, kotlin.math.min(48000000L, durationNanos / 3))
        settling =
            object : Choreographer.FrameCallback {
                var previousFrame: Long = 0
                var elapsed: Long = 0

                override fun doFrame(frameTimeNanos: Long) {
                    if (settling !== this) return
                    if (previousFrame != 0L) {
                        elapsed += kotlin.math.max(0, kotlin.math.min(maxFrameNanos, frameTimeNanos - previousFrame))
                    }
                    previousFrame = frameTimeNanos
                    if (elapsed >= durationNanos || !ValueAnimator.areAnimatorsEnabled()) {
                        finishPage(direction)
                    } else {
                        val t: Float = deceleration.getInterpolation(elapsed / durationNanos.toFloat())
                        fraction = start + (-direction - start) * t
                        drawOffset(fraction)
                        invalidate()
                        choreographer.postFrameCallback(this)
                    }
                }
            }
        choreographer.postFrameCallback(settling)
    }

    private fun finishPage(direction: Int) {
        settling = null
        if (direction != 0 && isAttachedToWindow()) step(direction)
        fraction = 0f
        if (isAttachedToWindow()) {
            drawOffset(0f)
            val pending: Int? = requestedPages.pollFirst()
            if (pending != null && canStep(pending)) {
                settle(pending)
            } else {
                requestedPages.clear()
            }
        }
    }

    private fun releaseTracker() {
        if (speed != null) speed!!.recycle()
        speed = null
    }

    fun cancelPaging() {
        releaseTracker()
        if (settling != null) {
            choreographer.removeFrameCallback(settling)
            settling = null
        }
        requestedPages.clear()
        axis = 0
        fraction = 0f
        if (isAttachedToWindow()) drawOffset(0f)
    }

    override fun onDetachedFromWindow() {
        cancelPaging()
        super.onDetachedFromWindow()
    }
}
