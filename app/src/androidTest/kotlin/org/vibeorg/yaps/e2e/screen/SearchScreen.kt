package org.vibeorg.yaps.e2e.screen

import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.withTagValue
import androidx.test.espresso.matcher.ViewMatchers.withText
import io.github.kakaocup.kakao.common.views.KView
import io.github.kakaocup.kakao.edit.KEditText
import org.hamcrest.Matchers.equalTo
import org.vibeorg.yaps.R
import org.vibeorg.yaps.e2e.framework.wrapped.WComposeViewRef
import org.vibeorg.yaps.e2e.kit.data.LanguageText

internal object SearchScreen : TScreen<SearchScreen>() {
    private val openSearch = KView { withId(R.id.search_button) }
    private val field = KEditText { withId(R.id.search_query) }
    private val status = WComposeViewRef("search_status")

    fun open() = openSearch.click()

    fun type(query: String) {
        field.replaceText(query)
        closeSoftKeyboard()
    }

    fun expectQuery() = field.isDisplayed()

    fun expectResult(
        id: String,
        title: String,
    ) {
        onView(withTagValue(equalTo<Any>(id))).check(matches(hasDescendant(withText(title))))
    }

    fun expectEmpty(rule: ComposeTestRule) {
        status.expectText(rule, LanguageText.SEARCH_EMPTY)
    }
}
