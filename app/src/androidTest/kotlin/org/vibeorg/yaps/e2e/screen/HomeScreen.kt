package org.vibeorg.yaps.e2e.screen

import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.swipeLeft
import androidx.test.espresso.matcher.ViewMatchers.withId
import io.github.kakaocup.kakao.common.views.KView
import org.vibeorg.yaps.R
import org.vibeorg.yaps.e2e.screen.element.PromoBlock

internal object HomeScreen : TScreen<HomeScreen>() {
    val promo = PromoBlock(R.id.promo_center_art)
    private val recent = KView { withId(R.id.recent_row) }

    fun swipeMixLeft() = onView(withId(R.id.promo_pager)).perform(swipeLeft())

    fun expectEmptyHistory() = recent.doesNotExist()
}
