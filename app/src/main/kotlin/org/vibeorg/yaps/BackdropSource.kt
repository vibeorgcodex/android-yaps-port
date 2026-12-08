package org.vibeorg.yaps

import android.graphics.Bitmap
import android.graphics.RectF
import android.view.View
import android.view.View.OnAttachStateChangeListener
import android.view.ViewGroup
import android.view.ViewTreeObserver.OnPreDrawListener
import android.view.ViewTreeObserver.OnScrollChangedListener
import android.widget.FrameLayout
import org.vibeorg.yaps.BottomChromeView.Glass
import java.util.ArrayList

/** The content below a group of frosted controls; the controls live in a sibling drawing layer.  */
internal class BackdropSource(
    context: android.content.Context?,
) : FrameLayout(context!!) {
    private val glasses = ArrayList<Glass>()
    private val prepareFrame = OnPreDrawListener { this.prepareFrame() }
    private val sampleArea = android.graphics.Rect()
    private val previousArea = android.graphics.Rect()
    private val visible = android.graphics.Rect()
    private val origin = IntArray(2)
    private val targetPosition = IntArray(2)
    private val dirtyPosition = IntArray(2)
    private val destination = RectF()
    private val filter = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val density: Float
    private var sample: Bitmap? = null
    private var blurred: Bitmap? = null
    private var pixels: IntArray? = null
    private var previousPixels: IntArray? = null
    private var scratch: IntArray? = null
    private var captureCanvas: android.graphics.Canvas? = null
    private var sourceDirty = true
    private var sampling = false
    private var glassSamplingEnabled = true
    private val contentScrolled = OnScrollChangedListener { sourceDirty = true }

    init {
        density = getResources().getDisplayMetrics().density
    }

    fun glass(
        target: View,
        cornerDp: Float,
        tintArgb: Int,
        strokeArgb: Int,
    ) {
        val glass: Glass =
            Glass(
                getContext(),
                cornerDp,
                android.graphics.Color.alpha(strokeArgb) / 255f,
                .67f,
            )
        glass.customTint = tintArgb
        glass.customStroke = strokeArgb
        bind(target, glass)
    }

    fun bindGlassIn(view: View) {
        if (view.getBackground() is Glass) {
            val glass: Glass = view.getBackground() as Glass
            if (glass.backdrop != this) bind(view, glass)
        }
        if (view is ViewGroup) {
            val group: ViewGroup = view
            for (i: Int in 0..<group.getChildCount()) bindGlassIn(group.getChildAt(i))
        }
    }

    fun setGlassSamplingEnabled(enabled: Boolean) {
        if (glassSamplingEnabled == enabled) return
        glassSamplingEnabled = enabled
        if (enabled) sourceDirty = true
    }

    fun bind(
        target: View,
        glass: Glass,
    ) {
        glass.backdrop = this
        glass.target = target
        target.setBackground(glass)
        target.setClipToOutline(true)
        glass.attachment =
            object : OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    if (v.getBackground() !== glass) {
                        v.removeOnAttachStateChangeListener(this)
                        return
                    }
                    if (!glasses.contains(glass)) glasses.add(glass)
                    invalidate()
                }

                override fun onViewDetachedFromWindow(v: View) {
                    glasses.remove(glass)
                }
            }
        target.addOnAttachStateChangeListener(glass.attachment)
        if (target.isAttachedToWindow() && !glasses.contains(glass)) glasses.add(glass)
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        getViewTreeObserver().addOnPreDrawListener(prepareFrame)
        getViewTreeObserver().addOnScrollChangedListener(contentScrolled)
    }

    override fun onDetachedFromWindow() {
        if (getViewTreeObserver().isAlive()) {
            getViewTreeObserver().removeOnPreDrawListener(prepareFrame)
            getViewTreeObserver().removeOnScrollChangedListener(contentScrolled)
        }
        blurred = null
        sample = blurred
        scratch = null
        previousPixels = scratch
        pixels = previousPixels
        captureCanvas = null
        previousArea.setEmpty()
        sourceDirty = true
        super.onDetachedFromWindow()
    }

    override fun onLayout(
        changed: Boolean,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ) {
        super.onLayout(changed, left, top, right, bottom)
        sourceDirty = true
    }

    override fun onDescendantInvalidated(
        child: View,
        target: View,
    ) {
        super.onDescendantInvalidated(child!!, target)
        if (!glassSamplingEnabled || sampling || sourceDirty || glasses.isEmpty()) return
        // Invalidation of a glass sibling (e.g. fading feedback) never enters this source.
        // A change between two distant glasses also cannot affect either blurred aperture.
        if (target.getWidth() == 0 || target.getHeight() == 0 || target.getTranslationX() != 0f || target.getTranslationY() != 0f) {
            sourceDirty = true
            return
        }
        target.getLocationInWindow(dirtyPosition)
        val padding: Int = java.lang.Math.round(BackdropSource.RADIUS_DP * 3 * density)
        val left: Int = dirtyPosition[0] - origin[0] - padding
        val top: Int = dirtyPosition[1] - origin[1] - padding
        val right: Int = left + target.getWidth() + 2 * padding
        val bottom: Int = top + target.getHeight() + 2 * padding
        for (glass: Glass in glasses) {
            val targetView = glass.target ?: continue
            if (targetView.isShown() && glass.sourceX < right && glass.sourceY < bottom && glass.sourceX + targetView.getWidth() > left &&
                glass.sourceY + targetView.getHeight() > top
            ) {
                sourceDirty = true
                break
            }
        }
    }

    private fun prepareFrame(): Boolean {
        if (!glassSamplingEnabled || glasses.isEmpty() || !isShown()) return true
        getLocationInWindow(origin)
        sampleArea.setEmpty()
        for (i: Int in glasses.indices.reversed()) {
            val glass: Glass = glasses.get(i)
            val target = glass.target ?: continue
            if (target.getBackground() !== glass) {
                glasses.removeAt(i)
                target.removeOnAttachStateChangeListener(glass.attachment)
                continue
            }
            if (!target.isShown() || !target.getGlobalVisibleRect(visible)) continue
            target.getLocationInWindow(targetPosition)
            val dx: Int = targetPosition[0] - origin[0]
            val dy: Int = targetPosition[1] - origin[1]
            if (glass.sourceX != dx || glass.sourceY != dy) {
                glass.sourceX = dx
                glass.sourceY = dy
                target.invalidate()
            }
            sampleArea.union(dx, dy, dx + target.getWidth(), dy + target.getHeight())
        }
        if (sampleArea.isEmpty()) return true
        // Three source radii also cover the complete support of the three box passes.
        val pad: Int = java.lang.Math.round(BackdropSource.RADIUS_DP * 3 * density)
        sampleArea.inset(-pad, -pad)
        if (!sampleArea.intersect(0, 0, getWidth(), getHeight())) return true
        captureSmallRegion()
        return true
    }

    private fun captureSmallRegion() {
        val w: Int = kotlin.math.max(1, java.lang.Math.round(sampleArea.width() / (density * 5)))
        val h: Int = kotlin.math.max(1, java.lang.Math.round(sampleArea.height() / (density * 5)))
        var changed: Boolean = !(sampleArea == previousArea)
        if (!sourceDirty && !changed && isHardwareAccelerated()) return
        if (sample == null || w != sample!!.getWidth() || h != sample!!.getHeight()) {
            sample = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            blurred = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            captureCanvas = android.graphics.Canvas(sample!!)
            pixels = IntArray(w * h)
            previousPixels = IntArray(w * h)
            scratch = IntArray(w * h)
            changed = true
        }
        sample!!.eraseColor(android.graphics.Color.BLACK)
        val save: Int = captureCanvas!!.save()
        captureCanvas!!.scale(w.toFloat() / sampleArea.width(), h.toFloat() / sampleArea.height())
        captureCanvas!!.translate(-sampleArea.left.toFloat(), -sampleArea.top.toFloat())
        // Source excludes the controls, so the blur never feeds its previous frame back into itself.
        sourceDirty = false
        sampling = true
        try {
            super.dispatchDraw(captureCanvas!!)
        } finally {
            sampling = false
            captureCanvas!!.restoreToCount(save)
        }
        sample!!.getPixels(pixels!!, 0, w, 0, 0, w, h)
        if (!changed && pixels.contentEquals(previousPixels)) return
        java.lang.System.arraycopy(pixels, 0, previousPixels, 0, pixels!!.size)
        SampledBackdrop.blur(
            pixels!!,
            scratch!!,
            w,
            h,
            kotlin.math.max(1, java.lang.Math.round(BackdropSource.RADIUS_DP / 5f)),
        )
        blurred!!.setPixels(pixels!!, 0, w, 0, 0, w, h)
        previousArea.set(sampleArea)
        for (glass: Glass in glasses) glass.target?.invalidate()
    }

    fun drawGlass(
        canvas: android.graphics.Canvas,
        glass: Glass,
    ) {
        if (blurred == null) return
        destination.set(previousArea)
        destination.offset(-glass.sourceX.toFloat(), -glass.sourceY.toFloat())
        canvas.drawBitmap(blurred!!, null, destination, filter)
    }

    companion object {
        private const val RADIUS_DP = 16
    }
}
