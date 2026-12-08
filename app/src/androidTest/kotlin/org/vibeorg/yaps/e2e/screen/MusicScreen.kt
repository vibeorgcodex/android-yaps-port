package org.vibeorg.yaps.e2e.screen

import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import io.github.kakaocup.kakao.common.views.KView
import org.vibeorg.yaps.R
import org.vibeorg.yaps.e2e.kit.data.LanguageText

internal object MusicScreen : TScreen<MusicScreen>() {
    private val play = KView { withId(R.id.service_my_vibe_play) }

    fun toggleWave() = play.click()

    fun expectPlaying() = onView(withId(R.id.service_my_vibe_play)).check(matches(withContentDescription(LanguageText.PLAYING)))

    fun expectPaused() = onView(withId(R.id.service_my_vibe_play)).check(matches(withContentDescription(LanguageText.WAVE_IDLE)))
}
