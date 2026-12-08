package org.vibeorg.yaps.e2e.framework.wrapped

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag

internal class WComposeViewRef(
    private val tag: String,
) {
    fun expectText(
        rule: ComposeTestRule,
        text: String,
    ) {
        rule.onNodeWithTag(tag).assertIsDisplayed().assertTextEquals(text)
    }
}
