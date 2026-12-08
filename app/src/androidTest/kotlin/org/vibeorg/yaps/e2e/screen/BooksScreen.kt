package org.vibeorg.yaps.e2e.screen

import io.github.kakaocup.kakao.common.views.KView
import org.vibeorg.yaps.R
import org.vibeorg.yaps.e2e.screen.element.PromoBlock

internal object BooksScreen : TScreen<BooksScreen>() {
    val promo = PromoBlock(R.id.service_book_cover)
    private val openReader = KView { withId(R.id.book_read_action) }
    private val reader = KView { withId(R.id.book_reader) }

    fun read() = openReader.click()

    fun expectBookDetails() = openReader.isDisplayed()

    fun expectReader() = reader.isDisplayed()
}
