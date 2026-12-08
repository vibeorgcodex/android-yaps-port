package org.vibeorg.yaps

/** Missing edition statistics use the same seed on every device and relaunch. */
internal class BookMetrics(
    work: Catalog.Item,
) {
    private val edition: String = work.key()
    private val estimatedPages = if (work.url == BookEditionArt.CRIME) 672 else 96 + number("pages", 513)

    fun pages(published: Int): Int = if (published > 0) published else estimatedPages

    fun readers(reported: Int): Int = if (reported >= 0) reported else 1100 + number("readers", 88_901)

    fun listeners(reported: Int): Int = if (reported >= 0) reported else 401 + number("listeners", 34_600)

    fun duration(
        seconds: Int,
        publishedPages: Int,
    ): Int = if (seconds > 0) seconds else pages(publishedPages) * (74 + number("pace", 29))

    private fun number(
        measure: String,
        range: Int,
    ): Int = Math.floorMod("$edition/$measure".hashCode(), range)
}
