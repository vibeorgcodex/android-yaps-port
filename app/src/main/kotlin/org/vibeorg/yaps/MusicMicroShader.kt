package org.vibeorg.yaps

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream

/** Shared, alpha-only playback of the 150 frames in the original five-second micro-shader.  */
internal class MusicMicroShader(
    context: android.content.Context?,
) : View(context) {
    private val ink = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val frame = android.graphics.Rect()
    private val destination = android.graphics.Rect()
    private val visible = android.graphics.Rect()

    init {
        ink.setColor(android.graphics.Color.WHITE)
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        setClickable(false)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        MusicMicroShader.requestAtlas(getContext().getApplicationContext())
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        if (!getLocalVisibleRect(visible)) return
        val frames: Bitmap?
        val pending: Boolean
        synchronized(MusicMicroShader::class.java) {
            frames = MusicMicroShader.atlas
            pending = MusicMicroShader.loading
        }
        if (frames == null) {
            if (pending) postInvalidateDelayed(34)
            return
        }
        val animated: Boolean = ValueAnimator.areAnimatorsEnabled()
        val index: Int = if (animated) (SystemClock.uptimeMillis() % 5000 * 30 / 1000).toInt() else 0
        val x: Int = index % MusicMicroShader.COLUMNS * MusicMicroShader.SIDE
        val y: Int = index / MusicMicroShader.COLUMNS * MusicMicroShader.SIDE
        frame.set(x, y, x + MusicMicroShader.SIDE, y + MusicMicroShader.SIDE)
        destination.set(0, 0, getWidth(), getHeight())
        canvas.drawBitmap(frames, frame, destination, ink)
        if (animated && getWindowVisibility() == View.VISIBLE) postInvalidateDelayed(34)
    }

    companion object {
        private const val SIDE = 120
        private const val COLUMNS = 15
        private const val ROWS = 10
        private var atlas: Bitmap? = null
        private var loading = false

        @kotlin.jvm.Synchronized
        private fun requestAtlas(context: android.content.Context) {
            if (MusicMicroShader.atlas != null || MusicMicroShader.loading) return
            MusicMicroShader.loading = true
            java.lang
                .Thread(
                    Runnable {
                        var decoded: Bitmap? = null
                        try {
                            DataInputStream(
                                GZIPInputStream(
                                    context.getAssets().open("media/ios/musicMicroShader.frames"),
                                ),
                            ).use { `in` ->
                                val atlasWidth = SIDE * COLUMNS
                                val atlasHeight = SIDE * ROWS
                                val pixels = ByteArray(atlasWidth * atlasHeight)
                                `in`.readFully(pixels)
                                decoded = Bitmap.createBitmap(atlasWidth, atlasHeight, Bitmap.Config.ALPHA_8)
                                decoded.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
                            }
                        } catch (ignored: IOException) {
                            // A missing optional visual must not interrupt the audio queue.
                        }
                        synchronized(MusicMicroShader::class.java) {
                            MusicMicroShader.atlas = decoded
                            MusicMicroShader.loading = false
                        }
                    },
                    "music-shader-frames",
                ).start()
        }
    }
}
