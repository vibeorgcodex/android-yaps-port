package org.vibeorg.yaps.e2e.screen.element

import io.github.kakaocup.kakao.common.views.KView
import org.vibeorg.yaps.R

internal object NavigationBar {
    private val cinema = KView { withId(R.id.tab_cinema) }
    private val music = KView { withId(R.id.tab_music) }
    private val books = KView { withId(R.id.tab_books) }
    private val collection = KView { withId(R.id.tab_collection) }

    fun openCinema() = cinema.click()

    fun openMusic() = music.click()

    fun openBooks() = books.click()

    fun openCollection() = collection.click()
}
