package org.vibeorg.yaps

import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.View.OnTouchListener
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView

/** The informational 56-point glass toast from the iOS mix. Only the capsule intercepts touches.  */
internal class PromoReceipt(
    private val host: MainActivity,
) {
    private var current: TextView? = null
    private val hide = Runnable { this.dismiss() }
    private var downRawY = 0f

    fun show(message: String?) {
        if (current == null) {
            current = TextView(host)
            current!!.setId(R.id.promo_receipt)
            current!!.setTypeface(IosAssets.text(host, true))
            current!!.setTextSize(13f)
            current!!.setIncludeFontPadding(false)
            current!!.setMaxLines(2)
            current!!.setGravity(Gravity.CENTER_VERTICAL or Gravity.START)
            current!!.setTextColor(android.graphics.Color.WHITE)
            current!!.setPadding(host.dp(24f), 0, host.dp(24f), 0)
            current!!.setMaxWidth(kotlin.math.min(host.dp(280f), checkNotNull(host.overlayRoot()).getWidth() - host.dp(40f)))
            current!!.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE)
            current!!.setOnClickListener(View.OnClickListener { v: View? -> dismiss() })
            current!!.setOnTouchListener(
                OnTouchListener { v: View?, event: MotionEvent? ->
                    if (event!!.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        downRawY = event.getRawY()
                        v!!.removeCallbacks(hide)
                    } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                        if (downRawY - event.getRawY() > host.dp(12f)) {
                            dismiss()
                            return@OnTouchListener true
                        }
                        v!!.postDelayed(hide, PromoFeedbackCopy.RECEIPT_MS.toLong())
                    } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                        v!!.postDelayed(hide, PromoFeedbackCopy.RECEIPT_MS.toLong())
                    }
                    false
                },
            )
            val lp: FrameLayout.LayoutParams =
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    host.dp(56f),
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                )
            val rootOrigin: IntArray = IntArray(2)
            val pageOrigin: IntArray = IntArray(2)
            val root = checkNotNull(host.overlayRoot())
            root.getLocationInWindow(rootOrigin)
            host.findViewById<View?>(R.id.main_content).getLocationInWindow(pageOrigin)
            lp.topMargin = kotlin.math.max(0, pageOrigin[1] - rootOrigin[1]) + host.dp(12f)
            root.addView(current, lp)
            host.frostOverlay(current, 28f, -0x4cd8d8d9, 0x20ffffff)
            current!!.setAlpha(0f)
            current!!.setTranslationY(-host.dp(14f).toFloat())
        }
        current!!.animate().cancel()
        current!!.setText(message)
        current!!
            .animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(200)
            .start()
        current!!.removeCallbacks(hide)
        current!!.postDelayed(hide, PromoFeedbackCopy.RECEIPT_MS.toLong())
    }

    private fun dismiss() {
        if (current == null) return
        val view: TextView? = current
        view!!.removeCallbacks(hide)
        view.animate().cancel()
        view
            .animate()
            .alpha(0f)
            .translationY(-host.dp(10f).toFloat())
            .setDuration(180)
            .withEndAction(
                Runnable {
                    if (view === current) close()
                },
            ).start()
    }

    fun close() {
        if (current == null) return
        val view: TextView? = current
        current = null
        view!!.removeCallbacks(hide)
        view.animate().cancel()
        if (view.getParent() is ViewGroup) (view.getParent() as ViewGroup).removeView(view)
    }
}
