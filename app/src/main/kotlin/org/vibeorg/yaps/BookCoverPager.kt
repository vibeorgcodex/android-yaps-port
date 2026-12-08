package org.vibeorg.yaps

import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.TransitionDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import java.util.function.IntConsumer

/** The two snap positions and continuously transformed figures from iOS BookScreenLayout.  */
internal class BookCoverPager(
    private val host: MainActivity,
    book: Catalog.Item,
    audioEdition: Catalog.Item?,
    private val selection: IntConsumer,
) : FrameLayout(host) {
    private val audio: FrameLayout
    private val printArt: ImageView
    private var audioSource: String? = null
    private val depth: Boolean
    private val slop: Int
    private val fling: Int
    private var downX = 0f
    private var downY = 0f
    private var downPosition = 0f
    private var position = 0f
    private var selected = 0
    private var heightLimit = Int.MAX_VALUE
    private var velocity: android.view.VelocityTracker? = null
    private var animator: ValueAnimator? = null

    init {
        setId(R.id.detail_header)
        val config: android.view.ViewConfiguration = android.view.ViewConfiguration.get(host)
        slop = config.getScaledTouchSlop()
        fling = config.getScaledMinimumFlingVelocity()
        depth = DeveloperMenuView.settings(host).getBoolean("promoDepthEnabled", true)
        printArt =
            (
                if (book.image.startsWith("asset:") && !BookEditionArt.published(book.url)) {
                    host.exactArtwork(book.image.substring(6), 0f)
                } else {
                    host.art(book, 0f)
                }
            ) as ImageView
        val print: View = BookFigure(host, printArt)
        print.setId(R.id.detail_cover)
        addFigure(print, 0, "Текстовая версия")
        audio = FrameLayout(host)
        audio.setBackground(IosShelfUi(host).capsule(-0xdcdcd7, 12f))
        audio.setClipToOutline(true)
        setAudioCover(audioEdition)
        addFigure(audio, 1, "Аудиоверсия")
        print.setSelected(true)
    }

    private fun addFigure(
        figure: View,
        page: Int,
        label: String?,
    ) {
        figure.setContentDescription(label)
        figure.setOnClickListener(View.OnClickListener { view: View? -> settle(page) })
        figure.setFocusable(true)
        figure.setCameraDistance(host.dp(1200f).toFloat())
        addView(figure, FrameLayout.LayoutParams(0, 0, Gravity.CENTER))
    }

    fun setAudioCover(item: Catalog.Item?) {
        val key: String =
            if (item == null) {
                ""
            } else if (item.image.startsWith("asset:")) {
                item.image.substring(6)
            } else {
                IosAssets.artworkKey(item)
            }
        val url: String = if (item != null && item.image.startsWith("https://")) item.image else ""
        val source: String = if (item == null) "" else item.key() + "|" + key + "|" + url
        if (source == audioSource) return
        val replacing: Boolean = audioSource != null && isAttachedToWindow()
        audioSource = source
        audio.removeAllViews()
        if (key.isEmpty() && url.isEmpty()) return
        val edition: ImageView =
            object : ImageView(host) {
                override fun setImageBitmap(bitmap: Bitmap?) {
                    if (bitmap == null || !isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled()) {
                        super.setImageBitmap(bitmap)
                        return
                    }
                    val old: Drawable? = getDrawable()
                    val transition: TransitionDrawable =
                        TransitionDrawable(
                            arrayOf<Drawable>(
                                if (old == null) ColorDrawable(-0xdcdcd7) else old,
                                BitmapDrawable(getResources(), bitmap),
                            ),
                        )
                    setImageDrawable(transition)
                    transition.startTransition(200)
                }
            }
        edition.setTag(item!!.key())
        edition.setScaleType(ImageView.ScaleType.CENTER_CROP)
        val local: Drawable? = if (key.isEmpty()) null else IosAssets.image(host, key, host.dp(252f))
        if (local != null) edition.setImageDrawable(local)
        audio.addView(edition, FrameLayout.LayoutParams(-1, -1))
        if (local == null && !url.isEmpty()) {
            edition.post(Runnable { host.loadRemoteArtwork(url, edition) })
        } else if (local != null && replacing && ValueAnimator.areAnimatorsEnabled()) {
            edition.setAlpha(0f)
            edition
                .animate()
                .alpha(1f)
                .setDuration(200)
                .start()
        }
    }

    fun limitHeight(pixels: Int) {
        if (heightLimit == pixels) return
        heightLimit = pixels
        forceLayout()
        (getParent() as View).forceLayout()
    }

    override fun onMeasure(
        widthSpec: Int,
        heightSpec: Int,
    ) {
        val width: Int = MeasureSpec.getSize(widthSpec)
        val height: Int =
            kotlin.math.min(
                heightLimit,
                kotlin.math.min(host.dp(252f), kotlin.math.max(host.dp(100f), width - host.dp(64f))),
            )
        setMeasuredDimension(width, height + host.dp(16f))
        for (i: Int in 0..<getChildCount()) {
            val cover: Drawable? = printArt.getDrawable()
            val ratio: Float =
                if (cover == null || cover.getIntrinsicHeight() <= 0) {
                    2f / 3
                } else {
                    kotlin.math.max(
                        .6f,
                        kotlin.math.min(.75f, cover.getIntrinsicWidth() / cover.getIntrinsicHeight().toFloat()),
                    )
                }
            val childWidth: Int = if (i == 0) java.lang.Math.round(height * ratio) else height
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(childWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
            )
        }
    }

    override fun onLayout(
        changed: Boolean,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ) {
        for (i: Int in 0..<getChildCount()) {
            val child: View = getChildAt(i)
            val x: Int = (getWidth() - child.getMeasuredWidth()) / 2
            val y: Int = (getHeight() - child.getMeasuredHeight()) / 2
            child.layout(x, y, x + child.getMeasuredWidth(), y + child.getMeasuredHeight())
        }
        applyPosition(position)
    }

    private fun step(): Float = kotlin.math.max(1f, getWidth() / 2f - host.dp(24.4f))

    private fun applyPosition(next: Float) {
        position = kotlin.math.max(0f, kotlin.math.min(1f, next))
        val nearest: Int = java.lang.Math.round(position)
        val motion: Boolean = ValueAnimator.areAnimatorsEnabled()
        for (i: Int in 0..1) {
            val child: View = getChildAt(i)
            val offset: Float = i - position
            val distance: Float = kotlin.math.abs(offset)
            val ease: Float = distance * distance * (3 - 2 * distance)
            val signed: Float = kotlin.math.sign(offset) * ease
            val scale: Float = 1 + ((if (i == 0) 192f else 168f) / 252f - 1) * ease
            child.setScaleX(scale)
            child.setScaleY(scale)
            child.setRotation(if (motion) 7 * signed else 0f)
            child.setRotationX(if (motion && depth) 4 * ease else 0f)
            child.setRotationY(
                if (motion && depth) -20f * kotlin.math.sin(offset * java.lang.Math.PI / 2).toFloat() else 0f,
            )
            child.setTranslationX(offset * step() - (if (offset < 0) host.dp(26.9f) * ease else 0f))
            child.setTranslationY(host.dp(if (i == 0) 6f else 13.6f) * ease)
            child.setTranslationZ(host.dp(3f) * (1 - distance))
            child.setSelected(i == nearest)
        }
        if (nearest != selected) {
            selected = nearest
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            selection.accept(nearest)
        }
    }

    fun restorePage(page: Int) {
        applyPosition(page.toFloat())
    }

    fun settle(page: Int) {
        if (animator != null) animator!!.cancel()
        if (!ValueAnimator.areAnimatorsEnabled() || position == page.toFloat()) {
            applyPosition(page.toFloat())
            return
        }
        animator = ValueAnimator.ofFloat(position, page.toFloat())
        animator!!.setInterpolator(DecelerateInterpolator(1.7f))
        animator!!.setDuration(320)
        animator!!.addUpdateListener(AnimatorUpdateListener { value: ValueAnimator? -> applyPosition(value!!.getAnimatedValue() as Float) })
        animator!!.start()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.getActionMasked()) {
            MotionEvent.ACTION_DOWN -> {
                if (animator != null) animator!!.cancel()
                downX = event.getX()
                downY = event.getY()
                downPosition = position
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                val dx: Float = kotlin.math.abs(event.getX() - downX)
                if (dx > slop && dx > kotlin.math.abs(event.getY() - downY)) {
                    getParent().requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (velocity == null) velocity = android.view.VelocityTracker.obtain()
        velocity!!.addMovement(event)
        when (event.getActionMasked()) {
            MotionEvent.ACTION_MOVE -> {
                applyPosition(downPosition + (downX - event.getX()) / step())
            }

            MotionEvent.ACTION_UP -> {
                velocity!!.computeCurrentVelocity(1000)
                val speed: Float = velocity!!.getXVelocity()
                val dragged: Boolean = kotlin.math.abs(downX - event.getX()) > slop
                val target: Int =
                    if (dragged && kotlin.math.abs(speed) > fling) {
                        (if (speed < 0) 1 else 0)
                    } else {
                        java.lang.Math.round(
                            position,
                        )
                    }
                if (!dragged) performClick()
                settle(target)
                clearVelocity()
            }

            MotionEvent.ACTION_CANCEL -> {
                settle(java.lang.Math.round(position))
                clearVelocity()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun clearVelocity() {
        if (velocity != null) velocity!!.recycle()
        velocity = null
    }

    override fun onDetachedFromWindow() {
        if (animator != null) animator!!.cancel()
        clearVelocity()
        applyPosition(selected.toFloat())
        super.onDetachedFromWindow()
    }
}
