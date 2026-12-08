package org.vibeorg.yaps

import android.graphics.drawable.Drawable
import android.widget.ImageView
import java.util.concurrent.ExecutorService

/** Loads a measured cover when Android first draws it, outside the UI traversal.  */
internal class BundledArtworkView(
    context: android.content.Context?,
    private val coverKey: String?,
    private val symbolKey: String?,
    private val decoder: ExecutorService,
    private val main: android.os.Handler,
) : ImageView(context) {
    internal fun interface Listener {
        fun ready(
            cover: Drawable?,
            symbol: Drawable?,
            width: Int,
            height: Int,
        )
    }

    private var listener: BundledArtworkView.Listener? = null

    @Volatile
    private var generation = 0
    private var requested = false
    private var completed = false

    fun onArtworkReady(listener: BundledArtworkView.Listener?) {
        this.listener = listener
    }

    override fun onSizeChanged(
        width: Int,
        height: Int,
        oldWidth: Int,
        oldHeight: Int,
    ) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        generation++
        requested = false
        completed = false
    }

    override fun onDetachedFromWindow() {
        if (!completed) {
            generation++
            requested = false
        }
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        if (!requested && listener != null && !decoder.isShutdown() && getWidth() > 0 && getHeight() > 0) {
            requested = true
            val token: Int = generation
            val width: Int = getWidth()
            val height: Int = getHeight()
            // Keep the same sampling and shared bitmap cache as the other iOS asset callers.
            val displayContext: android.content.Context = context
            decoder.execute(
                Runnable {
                    if (generation != token) return@Runnable
                    val cover: Drawable? = IosAssets.image(displayContext, coverKey, width, height)
                    val symbol: Drawable? = if (cover == null) IosAssets.image(displayContext, symbolKey) else null
                    main.post(
                        Runnable deliver@{
                            if (generation != token || decoder.isShutdown()) return@deliver
                            completed = true
                            listener!!.ready(cover, symbol, width, height)
                        },
                    )
                },
            )
        }
        super.onDraw(canvas)
    }
}
