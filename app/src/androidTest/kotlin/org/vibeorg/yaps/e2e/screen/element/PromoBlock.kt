package org.vibeorg.yaps.e2e.screen.element

import androidx.annotation.IdRes
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.ViewAssertion
import androidx.test.espresso.matcher.ViewMatchers.withId
import io.github.kakaocup.kakao.common.views.KView

internal class PromoBlock(
    @param:IdRes private val artworkId: Int,
) {
    private val artwork = KView { withId(artworkId) }

    fun open() = artwork.click()

    fun expectDisplayed() = artwork.isDisplayed()

    fun artworkDescription(): String {
        var title = ""
        onView(withId(artworkId)).check(
            ViewAssertion { view, missing ->
                missing?.let { throw it }
                title = view.contentDescription.toString()
            },
        )
        return title
    }
}
