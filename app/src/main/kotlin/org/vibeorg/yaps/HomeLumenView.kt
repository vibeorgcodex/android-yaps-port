package org.vibeorg.yaps

import android.animation.ValueAnimator
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.ImageView
import java.io.IOException

/** Plays the original Lumen clip with a three-second rest between passes. */
internal class HomeLumenView(
    host: MainActivity,
) : FrameLayout(host),
    TextureView.SurfaceTextureListener {
    private val poster = ImageView(host)
    private lateinit var video: TextureView
    private val replay = Runnable(::play)
    private var surface: Surface? = null
    private var player: MediaPlayer? = null
    private var failed = false

    init {
        poster.scaleType = ImageView.ScaleType.FIT_CENTER
        IosAssets.apply(poster, "lumenHeadPoster")
        poster.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(poster, LayoutParams(-1, -1))
        video =
            TextureView(host).apply {
                isOpaque = false
                // Screen compositing lets scrolling artwork show through the H.264 matte.
                setLayerPaint(Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN) })
                surfaceTextureListener = this@HomeLumenView
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                alpha = 0f
            }
        addView(video, LayoutParams(-1, -1))
    }

    private fun playbackVisible(): Boolean =
        surface != null && isAttachedToWindow && hasWindowFocus() &&
            windowVisibility == VISIBLE && ValueAnimator.areAnimatorsEnabled()

    private fun syncPlayback() {
        if (!::video.isInitialized) return
        if (!playbackVisible()) {
            releasePlayer()
            return
        }
        if (player != null || failed) return

        try {
            resources.assets.openFd("media/ios/lumenHead.mp4").use { asset ->
                val next = MediaPlayer()
                player = next
                next.setSurface(surface)
                next.setDataSource(asset.fileDescriptor, asset.startOffset, asset.length)
                next.setVolume(0f, 0f)
                next.setOnPreparedListener { if (it === player) play() }
                next.setOnInfoListener { playing, what, _ ->
                    if (playing === player && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                        video.alpha = 1f
                        poster.visibility = INVISIBLE
                    }
                    false
                }
                next.setOnCompletionListener {
                    if (it === player && playbackVisible()) postDelayed(replay, 3000)
                }
                next.setOnErrorListener { broken, _, _ ->
                    if (broken === player) fail()
                    true
                }
                next.prepareAsync()
            }
        } catch (_: IOException) {
            fail()
        } catch (_: RuntimeException) {
            fail()
        }
    }

    private fun play() {
        val current = player ?: return
        if (!playbackVisible()) return
        try {
            current.start()
        } catch (_: IllegalStateException) {
            fail()
        }
    }

    private fun fail() {
        failed = true
        releasePlayer()
    }

    private fun releasePlayer() {
        removeCallbacks(replay)
        val old = player
        player = null
        old?.release()
        video.alpha = 0f
        poster.visibility = VISIBLE
    }

    override fun onSurfaceTextureAvailable(
        texture: SurfaceTexture,
        width: Int,
        height: Int,
    ) {
        surface = Surface(texture)
        failed = false
        syncPlayback()
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        releasePlayer()
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onSurfaceTextureSizeChanged(
        texture: SurfaceTexture,
        width: Int,
        height: Int,
    ) = Unit

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        syncPlayback()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncPlayback()
    }

    override fun onDetachedFromWindow() {
        releasePlayer()
        super.onDetachedFromWindow()
    }
}
