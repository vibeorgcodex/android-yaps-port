package org.vibeorg.yaps

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/** Speeds snap to the centre. Text scale follows the same moving centre while dragging.  */
internal class AudiobookSpeedPicker private constructor(
    host: MainActivity,
    private val media: MediaController,
) : FrameLayout(host!!) {
    private val tile: Int
    private val slop: Int
    private var position = 0f
    private var downX = 0f
    private var downY = 0f
    private var downPosition = 0f
    private var dragging = false
    private var target = 0
    private var centering: ValueAnimator? = null
    private var velocity: android.view.VelocityTracker? = null

    init {
        val ui: IosShelfUi = IosShelfUi(host)
        setContentDescription("Выбор скорости")
        tile = ui.dp(68f)
        slop =
            android.view.ViewConfiguration
                .get(host!!)
                .getScaledTouchSlop()
        setClipChildren(true)
        for (i: Int in AudiobookSpeedPicker.SPEEDS.indices) {
            if (AudiobookSpeedPicker.SPEEDS[i] == media.audiobookSpeed()) target = i
            val index: Int = i
            val speed: TextView =
                ui.text(
                    AudiobookSpeedPicker.label(AudiobookSpeedPicker.SPEEDS[i]),
                    18f,
                    android.graphics.Color.WHITE,
                    true,
                )
            speed.setGravity(Gravity.CENTER)
            speed.setContentDescription("Скорость " + AudiobookSpeedPicker.label(AudiobookSpeedPicker.SPEEDS[i]))
            speed.setOnClickListener(View.OnClickListener { v: View? -> centre(index) })
            addView(speed, FrameLayout.LayoutParams(tile, -1, Gravity.CENTER))
        }
        present(target.toFloat())
    }

    // Every tile shares the same fixed layout centre. Only this continuous position
    // determines what is drawn there, including during touch, snapping and focus changes.
    private fun present(offset: Float) {
        position =
            kotlin.math.max(0f, kotlin.math.min((AudiobookSpeedPicker.SPEEDS.size - 1).toFloat(), offset))
        val nearest: Int = java.lang.Math.round(position)
        for (i: Int in 0..<getChildCount()) {
            val tileView: View = getChildAt(i)
            val distance: Float = i - position
            val focus: Float = kotlin.math.max(0f, 1 - kotlin.math.abs(distance))
            tileView.setTranslationX(distance * tile)
            tileView.setScaleX(1 + .42f * focus)
            tileView.setScaleY(1 + .42f * focus)
            tileView.setAlpha(.48f + .52f * focus)
            tileView.setSelected(i == nearest)
        }
    }

    private fun centre(index: Int) {
        if (centering != null) centering!!.cancel()
        target = kotlin.math.max(0, kotlin.math.min(AudiobookSpeedPicker.SPEEDS.size - 1, index))
        media.setAudiobookSpeed(AudiobookSpeedPicker.SPEEDS[target])
        if (position == target.toFloat() || !ValueAnimator.areAnimatorsEnabled()) {
            present(target.toFloat())
            return
        }
        val move: ValueAnimator = ValueAnimator.ofFloat(position, target.toFloat())
        centering = move
        move.setDuration(240)
        move.setInterpolator(DecelerateInterpolator())
        move.addUpdateListener(AnimatorUpdateListener { a: ValueAnimator? -> present(a!!.getAnimatedValue() as Float) })
        move.addListener(
            object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    if (centering === move) centering = null
                }
            },
        )
        move.start()
    }

    private fun commit() {
        centre(if (dragging) java.lang.Math.round(position) else target)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (centering != null) centering!!.cancel()
            downX = event.getX()
            downY = event.getY()
            downPosition = position
            dragging = false
        } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            val dx: Float = kotlin.math.abs(event.getX() - downX)
            if (dx > slop && dx > kotlin.math.abs(event.getY() - downY)) {
                dragging = true
                getParent().requestDisallowInterceptTouchEvent(true)
                return true
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (velocity == null) velocity = android.view.VelocityTracker.obtain()
        velocity!!.addMovement(event)
        when (event.getActionMasked()) {
            MotionEvent.ACTION_MOVE -> {
                dragging = true
                present(downPosition + (downX - event.getX()) / tile)
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocity!!.computeCurrentVelocity(1000)
                val projected: Float =
                    if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                        kotlin.math.max(
                            -1.5f,
                            kotlin.math.min(1.5f, -.10f * velocity!!.getXVelocity() / tile),
                        )
                    } else {
                        0f
                    }
                velocity!!.recycle()
                velocity = null
                dragging = false
                centre(java.lang.Math.round(position + projected))
            }

            else -> {}
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.setClassName("android.widget.HorizontalScrollView")
        info.setScrollable(true)
        if (target > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        if (target + 1 < AudiobookSpeedPicker.SPEEDS.size) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
    }

    override fun performAccessibilityAction(
        action: Int,
        arguments: Bundle?,
    ): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD && target + 1 < AudiobookSpeedPicker.SPEEDS.size) {
            centre(target + 1)
            return true
        }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD && target > 0) {
            centre(target - 1)
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    override fun onDetachedFromWindow() {
        if (centering != null) centering!!.cancel()
        if (velocity != null) {
            velocity!!.recycle()
            velocity = null
        }
        super.onDetachedFromWindow()
    }

    companion object {
        private val SPEEDS = floatArrayOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)

        @JvmStatic fun label(value: Float): String =
            java.text.NumberFormat
                .getNumberInstance(java.util.Locale("ru", "RU"))
                .format(value.toDouble()) + "×"

        @JvmStatic fun show(
            host: MainActivity,
            media: MediaController,
        ) {
            val dialog: Dialog = Dialog(host!!)
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            val ui: IosShelfUi = IosShelfUi(host)
            val sheet: LinearLayout = ui.column()
            sheet.setGravity(Gravity.CENTER_HORIZONTAL)
            sheet.setPadding(0, ui.dp(16f), 0, ui.dp(20f))
            sheet.setBackground(ui.capsule(-0xdadadb, 28f))
            val heading: TextView = ui.headline("Скорость воспроизведения", 22f, android.graphics.Color.WHITE)
            heading.setGravity(Gravity.CENTER)
            sheet.addView(heading)
            val picker: AudiobookSpeedPicker = AudiobookSpeedPicker(host, media)
            sheet.addView(picker, LinearLayout.LayoutParams(-1, ui.dp(88f)))
            val done: TextView = ui.text("Готово", 16f, android.graphics.Color.WHITE, true)
            done.setGravity(Gravity.CENTER)
            done.setBackground(ui.glass())
            done.setOnClickListener(
                View.OnClickListener { v: View? ->
                    picker.commit()
                    dialog.dismiss()
                },
            )
            sheet.addView(done, LinearLayout.LayoutParams(ui.dp(112f), ui.dp(44f)))
            dialog.setContentView(sheet)
            val window: Window = dialog.getWindow()!!
            window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            window.setGravity(Gravity.BOTTOM)
            dialog.show()
            window.setLayout(-1, -2)
        }
    }
}
