package org.vibeorg.yaps

import android.view.View
import android.widget.TextView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView

internal object SearchStatus {
    const val TAG = "search_status"

    @JvmStatic
    fun create(label: TextView): View =
        ComposeView(label.context).apply {
            setContent {
                Box(Modifier.fillMaxWidth().testTag(TAG)) {
                    AndroidView(factory = { label }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
}
