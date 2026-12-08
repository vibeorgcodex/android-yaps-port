package org.vibeorg.yaps.e2e.screen

import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withTagValue
import androidx.test.espresso.matcher.ViewMatchers.withText
import io.github.kakaocup.kakao.common.views.KView
import io.github.kakaocup.kakao.edit.KEditText
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.equalTo
import org.vibeorg.yaps.R
import org.vibeorg.yaps.e2e.kit.data.LanguageText

internal object SearchScreen : TScreen<SearchScreen>() {
    private val openSearch = KView { withId(R.id.search_button) }
    private val field = KEditText { withId(R.id.search_query) }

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
        rule.onNodeWithTag("search_status").assertExists()
        onView(withId(R.id.main_content)).check(
            matches(hasDescendant(allOf(withText(LanguageText.SEARCH_EMPTY), isDisplayed()))),
        )
    }
}
