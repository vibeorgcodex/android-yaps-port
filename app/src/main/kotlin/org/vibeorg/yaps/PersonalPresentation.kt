package org.vibeorg.yaps

import org.vibeorg.yaps.Catalog.Shelf

internal object PersonalPresentation {
    @JvmStatic
    fun promo(shelf: Shelf): Boolean = "ml_promo_block" == shelf.viewerId || title(shelf) == "promo collection hidden title"

    @JvmStatic
    fun hideCinema(shelf: Shelf): Boolean =
        promo(shelf) || shelf.viewerId.orEmpty().startsWith("editorial_showcases") ||
            title(shelf) == "витрины стримингов"

    @JvmStatic
    fun announcement(shelf: Shelf): Boolean = title(shelf).startsWith("сегодня вечером")

    @JvmStatic
    fun channels(shelf: Shelf): Boolean = "ml_channel" == shelf.viewerId || title(shelf) == "сейчас в эфире"

    @JvmStatic
    fun monthly(shelf: Shelf): Boolean {
        val title = title(shelf)
        return title.contains("месяц") && (title.contains("топ") || shelf.ranked)
    }

    @JvmStatic
    fun watchLater(shelf: Shelf): Boolean = "watch_later" == shelf.viewerId || title(shelf) == "вы хотели посмотреть"

    private fun title(shelf: Shelf): String = SearchResults.normalizeTitle(shelf.title)
}
