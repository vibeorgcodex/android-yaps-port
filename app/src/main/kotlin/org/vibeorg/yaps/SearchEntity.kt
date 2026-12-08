package org.vibeorg.yaps

import android.view.View

/** Entity cover and caption rules shared by mosaic tiles and service rows. */
internal object SearchEntity {
    const val FILL_NINE = 0x14ffffff
    private val year = Regex("(?<![0-9])(?:18|19|20)[0-9]{2}(?![0-9])")

    @JvmStatic
    fun writer(item: Catalog.Item): Boolean = item.type == "author" || (item.type == "person" && SearchResults.domain(item) == 3)

    @JvmStatic
    fun round(item: Catalog.Item): Boolean = item.type == "artist" || writer(item)

    @JvmStatic
    fun poster(item: Catalog.Item): Boolean =
        IosShelfUi.poster(item) || item.type == "comic" || item.type == "bookserial" ||
            item.type == "bookseries" || (item.type == "person" && !writer(item))

    @JvmStatic
    fun subtitle(item: Catalog.Item): String {
        if (writer(item)) return "Автор"
        return when (item.type) {
            "artist", "playlist" -> ""
            "station" -> "Моя волна"
            "video", "movie", "series", "episode" -> year.find(item.subtitle)?.value.orEmpty()
            else -> item.subtitle
        }
    }

    @JvmStatic
    fun canWatch(item: Catalog.Item): Boolean {
        if (item.isOtt) {
            return item.media.isNotEmpty() ||
                (item.type == "ott-title" && item.url.startsWith("https://hd.kinopoisk.ru/"))
        }
        if (item.type == "video") return item.media.isNotEmpty()
        if (item.type != "movie" && item.type != "series") return false
        // Kinopoisk metadata can include a trailer for an encyclopedia-only title.
        if (item.id.startsWith("kp-")) return item.watchableOnKino || item.media.startsWith("asset:///media/open/videos/")
        return item.media.isNotEmpty()
    }

    @JvmStatic
    fun artwork(
        host: MainActivity,
        item: Catalog.Item,
        radius: Float,
    ): View {
        val key = if (item.image.startsWith("asset:")) item.image.substring(6) else IosAssets.artworkKey(item)
        val book = item.type == "book" || item.type == "comic" || item.type == "bookserial"
        val cover = host.searchArtwork(item, key, if (book) 0f else radius)
        return if (book) BookFigure(host, cover) else cover
    }
}
