package org.vibeorg.yaps.e2e.screen

import androidx.compose.ui.test.junit4.ComposeTestRule
import org.vibeorg.yaps.e2e.framework.wrapped.WComposeViewRef
import org.vibeorg.yaps.e2e.kit.data.LanguageText

internal object CollectionScreen : TScreen<CollectionScreen>() {
    private val emptyTitle = WComposeViewRef("collection_empty_title")

    fun expectEmpty(rule: ComposeTestRule) {
        emptyTitle.expectText(rule, LanguageText.COLLECTION_EMPTY)
    }
}
