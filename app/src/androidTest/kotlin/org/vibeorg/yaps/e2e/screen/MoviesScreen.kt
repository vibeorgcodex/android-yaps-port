package org.vibeorg.yaps.e2e.screen

import io.github.kakaocup.kakao.common.views.KView
import org.vibeorg.yaps.R
import org.vibeorg.yaps.e2e.screen.element.PromoBlock

internal object MoviesScreen : TScreen<MoviesScreen>() {
    val promo = PromoBlock(R.id.service_movie_cover)
    private val watch = KView { withId(R.id.movie_preview) }
    private val player = KView { withId(R.id.video_player_surface) }

    fun playPreview() = watch.click()

    fun expectPreviewAction() = watch.isDisplayed()

    fun expectPlayer() = player.isDisplayed()
}
