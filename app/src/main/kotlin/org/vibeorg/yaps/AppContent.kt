package org.vibeorg.yaps

import android.content.Context
import android.view.View
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView

/** Hosts the application composition and its native media and navigation surfaces. */
internal class AppContent(
    context: Context,
    private val navigation: View,
) : AbstractComposeView(context) {
    init {
        // The navigation surface positions edge-to-edge content and the keyboard.
        consumeWindowInsets = false
    }

    @Composable
    override fun Content() {
        AndroidView(factory = { navigation }, modifier = Modifier.fillMaxSize().testTag("app_content"))
    }
}
