package org.vibeorg.yaps

import android.content.Context
import java.io.IOException
import java.util.regex.Pattern

internal object OpenMedia {
    const val PREVIEW_FRAGMENT = "open-film-preview"
    private const val VIDEO_ROOT = "asset:///media/open/videos/"
    private val BOOK_ID = Pattern.compile("open-(tolstoy|book)-[a-z0-9-]+")
    private val FILMS = Film.entries

    @JvmStatic
    fun bundledVideoPreview(item: Catalog.Item): Boolean =
        ("movie" == item.type || "series" == item.type || "episode" == item.type || "ott-title" == item.type) &&
            (item.media.isEmpty() || item.media.startsWith("asset:///media/ios/"))

    private fun needsPreview(item: Catalog.Item): Boolean =
        bundledVideoPreview(item) || (
            item.media.startsWith("file:") &&
                item.media.endsWith("#" + PREVIEW_FRAGMENT)
        )

    private fun film(item: Catalog.Item): Film? {
        if (needsPreview(item)) return FILMS[Math.floorMod(item.id.hashCode(), FILMS.size)]
        return FILMS.firstOrNull { it.path == item.media }
    }

    @JvmStatic
    fun videoSource(item: Catalog.Item): String {
        if (item.media.startsWith("file:") && needsPreview(item)) return item.media.substringBefore('#')
        return film(item)?.path ?: item.media
    }

    @JvmStatic
    fun initialVideoPosition(
        item: Catalog.Item,
        encodedMs: Int,
    ): Int {
        if (item.position <= 0 || encodedMs <= 0) return 0
        if (needsPreview(item)) {
            if (item.duration <= item.position) return 0
            return (encodedMs.toLong() * item.position / item.duration).toInt()
        }
        val timelineMs = item.position * 1000L
        return if (timelineMs < encodedMs) timelineMs.toInt() else 0
    }

    @JvmStatic
    fun videoArtwork(item: Catalog.Item): String = film(item)?.artwork.orEmpty()

    @JvmStatic
    fun videoActionLabel(item: Catalog.Item): String = if (needsPreview(item)) "Смотреть предпросмотр" else "Смотреть фрагмент"

    @JvmStatic
    fun videoCaption(item: Catalog.Item): String {
        val film = film(item)
        if (film == null) return "Фрагмент · " + item.title
        return (
            (if (needsPreview(item)) "Демофрагмент · " else "Фрагмент · ") + film.title +
                " · Blender"
        )
    }

    private fun personalText(book: Catalog.Item): String {
        val text = PersonalCatalog.path(book.text)
        if (text.endsWith(".txt")) return text
        val media = PersonalCatalog.path(book.media)
        return if (media.endsWith(".txt")) media else ""
    }

    @JvmStatic
    fun hasBook(book: Catalog.Item?): Boolean =
        book != null && "book" == book.type && (
            BOOK_ID
                .matcher(book.id)
                .matches() || !personalText(book).isEmpty()
        )

    @JvmStatic
    fun bookText(
        context: Context,
        book: Catalog.Item?,
    ): String {
        if (book == null || !hasBook(book)) return ""
        val personal = personalText(book)
        return if (personal.isEmpty()) readBookAsset(context, book.id) else readText(context, personal)
    }

    @JvmStatic
    fun synopsisExcerpt(
        context: Context,
        book: Catalog.Item?,
    ): String {
        if (book == null || !hasBook(book)) return ""
        val path = personalText(book).ifEmpty { "media/open/books/${book.id}.txt" }
        return try {
            context.assets.open(path).reader().use { input ->
                val prefix = CharArray(4096)
                val length = input.read(prefix)
                if (length <= 0) "" else String(prefix, 0, length)
            }
        } catch (_: IOException) {
            ""
        }
    }

    @JvmStatic
    fun bookExcerpt(
        context: Context,
        book: Catalog.Item,
    ): String = if ("gb-5UhmEQAAQBAJ" == book.id) readBookAsset(context, "excerpt-anna-karenina") else ""

    private fun readBookAsset(
        context: Context,
        file: String,
    ): String = readText(context, "media/open/books/" + file + ".txt")

    private fun readText(
        context: Context,
        path: String,
    ): String =
        try {
            context.assets.open(path).bufferedReader().useLines { lines ->
                lines.dropWhile { it.isEmpty() }.joinToString("\n")
            }
        } catch (_: IOException) {
            ""
        }

    private enum class Film(
        slug: String,
        val title: String,
        val artwork: String,
    ) {
        BUNNY("bunny", "Big Buck Bunny", "openFilmBunny"),
        SINTEL("sintel", "Sintel", "openFilmSintel"),
        ELEPHANTS("elephants", "Elephants Dream", "openFilmElephants"),
        TEARS("tears", "Tears of Steel", "openFilmTears"),
        SPRING("spring", "Spring", "openFilmSpring"),
        ;

        val path = "$VIDEO_ROOT$slug.mp4"
    }
}
