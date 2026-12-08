package org.vibeorg.yaps

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView

/** Displays the selected destination through the shared backdrop and media surface. */
internal class AppContent(
    context: Context,
    private val navigation: View,
    private val backdrop: FrameLayout,
) : AbstractComposeView(context) {
    private var destination by mutableStateOf<View?>(null)

    init {
        // The native surface applies the insets used by playback, blur and system bars.
        consumeWindowInsets = false
    }

    fun navigate(
        view: View,
        frame: FrameLayout.LayoutParams,
    ) {
        view.layoutParams = frame
        destination = view
    }

    @Composable
    override fun Content() {
        val visible = destination
        AndroidView(
            factory = { navigation },
            modifier = Modifier.fillMaxSize().testTag("app_content"),
            update = {
                if (visible != null && visible.parent !== backdrop) {
                    backdrop.removeAllViews()
                    (visible.parent as? ViewGroup)?.removeView(visible)
                    backdrop.addView(visible)
                }
            },
        )
    }
}
