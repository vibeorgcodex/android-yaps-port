package org.vibeorg.yaps

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.AbstractComposeView
import kotlin.math.abs

/** Reuses the transport glyph for both seek directions. */
internal class AudiobookSkip(
    context: Context,
    private val seconds: Int,
) : AbstractComposeView(context) {
    init {
        contentDescription = if (seconds < 0) "Назад на 5 секунд" else "Вперёд на 95 секунд"
    }

    @Composable
    override fun Content() {
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val pen =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                        strokeWidth = 2f
                        textAlign = Paint.Align.CENTER
                        textSize = 12f
                        typeface = IosAssets.text(context, true)
                    }
                val head =
                    Path().apply {
                        moveTo(-2f, -18f)
                        lineTo(2f, -13f)
                        lineTo(-3f, -9f)
                    }
                val label = abs(seconds).toString()
                val direction = if (seconds < 0) -1f else 1f
                onDrawBehind {
                    val canvas = drawContext.canvas.nativeCanvas
                    canvas.save()
                    canvas.translate(size.width / 2f, size.height / 2f)
                    canvas.scale(density * direction, density)
                    pen.style = Paint.Style.STROKE
                    canvas.drawArc(-14f, -13f, 14f, 15f, -48f, 309f, false, pen)
                    canvas.drawPath(head, pen)
                    canvas.scale(direction, 1f)
                    pen.style = Paint.Style.FILL
                    canvas.drawText(label, 0f, 5.5f, pen)
                    canvas.restore()
                }
            },
        )
    }
}
