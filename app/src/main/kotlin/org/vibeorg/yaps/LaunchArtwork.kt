package org.vibeorg.yaps

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.AbstractComposeView

/** Edge-to-edge background and twelve-point mark from the launch artwork. */
internal class LaunchArtwork(
    context: Context,
) : AbstractComposeView(context) {
    init {
        id = R.id.launch_artwork
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    @Composable
    override fun Content() {
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val background =
                    Brush.linearGradient(
                        0f to Color(0xffff5c4d),
                        0.4f to Color(0xffeb469f),
                        1f to Color(0xff8341ef),
                        start = Offset(0f, size.height),
                        end = Offset(size.width, 0f),
                    )
                val scale = size.width / 375f
                val mark =
                    Path().apply {
                        moveTo(MARK[0] * scale, MARK[1] * scale)
                        for (index in 2 until MARK.size step 2) {
                            lineTo(MARK[index] * scale, MARK[index + 1] * scale)
                        }
                        close()
                    }
                onDrawBehind {
                    drawRect(background)
                    drawPath(mark, Color.White)
                }
            },
        )
    }

    private companion object {
        val MARK =
            floatArrayOf(
                316.916f,
                0f,
                281.268f,
                109.688f,
                375.411f,
                109.688f,
                375.411f,
                146.25f,
                269.385f,
                146.25f,
                200.647f,
                234f,
                166.469f,
                234f,
                200.647f,
                146.25f,
                131.807f,
                146.25f,
                143.702f,
                109.688f,
                241.049f,
                109.688f,
                276.697f,
                0f,
            )
    }
}
