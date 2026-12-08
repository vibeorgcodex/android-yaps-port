package org.vibeorg.yaps

import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.view.View
import android.view.View.OnAttachStateChangeListener
import android.view.ViewTreeObserver.OnPreDrawListener
import android.view.animation.PathInterpolator
import android.widget.ImageView
import org.vibeorg.yaps.PlayerBackdrop.Frame
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Fades between sampled covers, retaining the visible composite when the direction reverses.  */
internal class PlayerBackdrop(
    context: android.content.Context?,
    private val narration: Boolean,
) : View(context),
    OnPreDrawListener,
    OnAttachStateChangeListener {
    private class Frame(
        @JvmField val pixels: Bitmap,
        @JvmField val header: Bitmap,
    )

    private val bitmapPaint =
        android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.DITHER_FLAG)
    private val shade = android.graphics.Paint(android.graphics.Paint.DITHER_FLAG)
    private val destination = android.graphics.Rect()
    private val lastRow =
        android.graphics.Rect(
            0,
            PlayerBackdrop.SIDE - 1,
            PlayerBackdrop.SIDE,
            PlayerBackdrop.SIDE,
        )
    private val header: PlayerBackdrop.Header = Header()
    private val backdropSide: Int
    private var previous: Frame? = null
    private var active: Frame? = null
    private var source: ImageView? = null
    private var sampled: Bitmap? = null
    private var requestedKey: String? = null
    private var visibleKey: String? = null
    private var generation = 0
    private var work: java.util.concurrent.Future<*>? = null
    private var fade: ValueAnimator? = null
    private var progress = 1f

    init {
        setBackgroundColor(if (narration) -0xe6e8e4 else android.graphics.Color.BLACK)
        backdropSide = java.lang.Math.round(852 * getResources().getDisplayMetrics().density)
        shade.setShader(
            android.graphics.LinearGradient(
                0f,
                0f,
                0f,
                backdropSide.toFloat(),
                intArrayOf(0x56000000, 0x4d000000, 0x4d000000, 0x59000000, 0x6b000000, -0x77000000, -0x5d000000),
                floatArrayOf(0f, .16f, .70f, .86f, .915f, .963f, 1f),
                Shader.TileMode.CLAMP,
            ),
        )
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
    }

    fun header(): Drawable = header

    fun activeArtwork(): String? = visibleKey

    val isSettled: Boolean
        get() = active != null && progress == 1f

    fun bind(
        artwork: ImageView?,
        key: String?,
    ) {
        unbind()
        source = artwork
        requestedKey = key
        source!!.addOnAttachStateChangeListener(this)
        if (source!!.isAttachedToWindow()) onViewAttachedToWindow(source!!)
        onPreDraw()
    }

    private fun unbind() {
        generation++
        if (work != null) work!!.cancel(false)
        if (source != null) {
            onViewDetachedFromWindow(source!!)
            source!!.removeOnAttachStateChangeListener(this)
        }
        source = null
        sampled = null
    }

    override fun onViewAttachedToWindow(view: View) {
        view.getViewTreeObserver().addOnPreDrawListener(this)
    }

    override fun onViewDetachedFromWindow(view: View) {
        if (view.getViewTreeObserver().isAlive()) view.getViewTreeObserver().removeOnPreDrawListener(this)
    }

    override fun onDetachedFromWindow() {
        unbind()
        // An already-visible fade may continue across the synchronous music page rebuild.
        if (fade != null && !isTemporarilyDetached()) {
            fade!!.cancel()
            fade = null
        }
        super.onDetachedFromWindow()
    }

    override fun onPreDraw(): Boolean {
        val drawing: Drawable? = if (source == null) null else source!!.getDrawable()
        if (!(drawing is BitmapDrawable)) return true
        val image: Bitmap? = drawing.getBitmap()
        if (image == null || image == sampled) return true
        sampled = image
        if (work != null) work!!.cancel(false)
        val ticket: Int = ++generation
        val key: String? = requestedKey
        work =
            PlayerBackdrop.WORKER.submit(
                Runnable {
                    val frame: Frame = PlayerBackdrop.sample(image, narration)
                    PlayerBackdrop.MAIN.post(Runnable { if (generation == ticket) show(frame, key) })
                },
            )
        return true
    }

    private fun show(
        next: Frame?,
        key: String?,
    ) {
        if (fade != null) fade!!.cancel()
        previous =
            if (active == null || progress >= 1 || previous == null) {
                active
            } else {
                Frame(
                    freeze(
                        previous!!.pixels,
                        active!!.pixels,
                        false,
                    ),
                    freeze(previous!!.header, active!!.header, true),
                )
            }
        active = next
        visibleKey = key
        if (previous == null || !ValueAnimator.areAnimatorsEnabled()) {
            previous = null
            progress = 1f
            refresh()
            return
        }
        progress = 0f
        fade = ValueAnimator.ofFloat(0f, 1f)
        fade!!.setDuration(480)
        fade!!.setInterpolator(PathInterpolator(.4f, 0f, .2f, 1f))
        fade!!.addUpdateListener(
            AnimatorUpdateListener { a: ValueAnimator? ->
                progress = a!!.getAnimatedValue() as Float
                if (progress >= 1) previous = null
                refresh()
            },
        )
        fade!!.start()
    }

    private fun freeze(
        from: Bitmap?,
        to: Bitmap,
        masked: Boolean,
    ): Bitmap {
        val combined: Bitmap = Bitmap.createBitmap(to.getWidth(), to.getHeight(), Bitmap.Config.ARGB_8888)
        val canvas: android.graphics.Canvas = android.graphics.Canvas(combined)
        val bounds: android.graphics.Rect = android.graphics.Rect(0, 0, to.getWidth(), to.getHeight())
        if (masked) {
            drawMaskedBlend(canvas, bounds, from, to)
        } else {
            drawBlend(canvas, bounds, from, to)
        }
        return combined
    }

    private fun refresh() {
        invalidate()
        header.invalidateSelf()
    }

    private fun drawBlend(
        canvas: android.graphics.Canvas,
        dest: android.graphics.Rect?,
        from: Bitmap?,
        to: Bitmap?,
    ) {
        drawBlend(canvas, null, dest, from, to)
    }

    private fun drawBlend(
        canvas: android.graphics.Canvas,
        sourceArea: android.graphics.Rect?,
        dest: android.graphics.Rect?,
        from: Bitmap?,
        to: Bitmap?,
    ) {
        if (from != null && progress < 1) {
            bitmapPaint.setAlpha(255)
            canvas.drawBitmap(from, sourceArea, dest!!, bitmapPaint)
        }
        bitmapPaint.setAlpha(if (from == null) 255 else java.lang.Math.round(255 * progress))
        canvas.drawBitmap(to!!, sourceArea, dest!!, bitmapPaint)
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        if (active == null) return
        if (narration) {
            destination.set(0, 0, getWidth(), getHeight())
        } else {
            val side: Int = kotlin.math.max(getWidth(), backdropSide)
            val left: Int = (getWidth() - side) / 2
            destination.set(left, 0, left + side, side)
        }
        drawBlend(canvas, destination, if (previous == null) null else previous!!.pixels, active!!.pixels)
        if (!narration) {
            if (destination.bottom < getHeight()) {
                // Clamp the last row like a CLAMP shader, including through the fade.
                destination.set(destination.left, destination.bottom, destination.right, getHeight())
                drawBlend(
                    canvas,
                    lastRow,
                    destination,
                    if (previous == null) null else previous!!.pixels,
                    active!!.pixels,
                )
            }
            canvas.drawRect(0f, 0f, getWidth().toFloat(), getHeight().toFloat(), shade)
        }
    }

    private fun drawMaskedBlend(
        canvas: android.graphics.Canvas,
        bounds: android.graphics.Rect,
        from: Bitmap?,
        to: Bitmap?,
    ) {
        if (from == null || progress >= 1) {
            drawBlend(canvas, bounds, null, to)
            return
        }
        // Add weighted premultiplied samples so the shared translucent header mask keeps its alpha.
        val layer: Int =
            canvas.saveLayer(
                bounds.left.toFloat(),
                bounds.top.toFloat(),
                bounds.right.toFloat(),
                bounds.bottom.toFloat(),
                null,
            )
        val alpha: Int = java.lang.Math.round(255 * progress)
        bitmapPaint.setAlpha(255 - alpha)
        canvas.drawBitmap(from, null, bounds, bitmapPaint)
        bitmapPaint.setAlpha(alpha)
        bitmapPaint.setXfermode(PlayerBackdrop.ADD)
        canvas.drawBitmap(to!!, null, bounds, bitmapPaint)
        bitmapPaint.setXfermode(null)
        canvas.restoreToCount(layer)
    }

    private inner class Header : Drawable() {
        override fun draw(canvas: android.graphics.Canvas) {
            if (active != null) {
                drawMaskedBlend(
                    canvas,
                    getBounds(),
                    if (previous == null) null else previous!!.header,
                    active!!.header,
                )
            }
        }

        override fun setAlpha(alpha: Int) {}

        override fun setColorFilter(filter: android.graphics.ColorFilter?) {}

        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        private const val SIDE = 36
        private val WORKER: ExecutorService = Executors.newSingleThreadExecutor()
        private val MAIN = android.os.Handler(Looper.getMainLooper())
        private val ADD = PorterDuffXfermode(PorterDuff.Mode.ADD)

        private fun sample(
            source: Bitmap?,
            narration: Boolean,
        ): Frame {
            var small: Bitmap =
                Bitmap.createScaledBitmap(source!!, PlayerBackdrop.SIDE, PlayerBackdrop.SIDE, true)
            if (small.getConfig() == Bitmap.Config.HARDWARE) small = small.copy(Bitmap.Config.ARGB_8888, false)
            val colors: IntArray = IntArray(PlayerBackdrop.SIDE * PlayerBackdrop.SIDE)
            small.getPixels(
                colors,
                0,
                PlayerBackdrop.SIDE,
                0,
                0,
                PlayerBackdrop.SIDE,
                PlayerBackdrop.SIDE,
            )
            if (narration) {
                val c: Int = ArtworkColor.swatch(colors, -0xd7dbd5)
                val tint: Int =
                    android.graphics.Color.rgb(
                        android.graphics.Color.red(c) / 2,
                        android.graphics.Color.green(c) / 2,
                        android.graphics.Color.blue(c) / 2,
                    )
                val fill: Bitmap = Bitmap.createBitmap(1, PlayerBackdrop.SIDE, Bitmap.Config.ARGB_8888)
                val gradient: android.graphics.Paint = android.graphics.Paint(android.graphics.Paint.DITHER_FLAG)
                gradient.setShader(
                    android.graphics.LinearGradient(
                        0f,
                        0f,
                        0f,
                        PlayerBackdrop.SIDE.toFloat(),
                        intArrayOf(tint, -0xe6e8e4, -0xf3f4f2),
                        null,
                        Shader.TileMode.CLAMP,
                    ),
                )
                android.graphics.Canvas(fill).drawRect(0f, 0f, 1f, PlayerBackdrop.SIDE.toFloat(), gradient)
                return Frame(fill, PlayerBackdrop.headerMask(intArrayOf(tint, tint)))
            }
            val tints: IntArray = IntArray(3)
            val width: Int = PlayerBackdrop.SIDE / 3
            val height: Int = PlayerBackdrop.SIDE / 4
            val strip: IntArray = IntArray(width * height)
            for (i: Int in tints.indices) {
                small.getPixels(strip, 0, width, width * i, PlayerBackdrop.SIDE - height, width, height)
                tints[i] = ArtworkColor.swatch(strip, -0xcfd2ca)
            }
            SampledBackdrop.blur(
                colors,
                IntArray(colors.size),
                PlayerBackdrop.SIDE,
                PlayerBackdrop.SIDE,
                3,
            )
            val cover: Bitmap =
                Bitmap.createBitmap(
                    colors,
                    PlayerBackdrop.SIDE,
                    PlayerBackdrop.SIDE,
                    Bitmap.Config.ARGB_8888,
                )
            return Frame(cover, PlayerBackdrop.headerMask(tints))
        }

        private fun headerMask(tints: IntArray?): Bitmap {
            val header: Bitmap = Bitmap.createBitmap(64, 256, Bitmap.Config.ARGB_8888)
            val canvas: android.graphics.Canvas = android.graphics.Canvas(header)
            val mask: Drawable = ChromeFade.gradient(android.graphics.Color.BLACK, true)
            mask.setBounds(0, 0, 64, 256)
            mask.draw(canvas)
            val gradient: android.graphics.Paint = android.graphics.Paint(android.graphics.Paint.DITHER_FLAG)
            gradient.setShader(android.graphics.LinearGradient(0f, 0f, 64f, 0f, tints!!, null, Shader.TileMode.CLAMP))
            gradient.setXfermode(PorterDuffXfermode(PorterDuff.Mode.SRC_IN))
            canvas.drawRect(0f, 0f, 64f, 256f, gradient)
            return header
        }
    }
}
