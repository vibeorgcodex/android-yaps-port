package org.vibeorg.yaps

internal object WaveTracks {
    private val TRACKS =
        arrayOf(
            arrayOf("741235352", "Disorder", "Joy Division", "013c601da70bf83a0fea61bd9c526449"),
            arrayOf("2498167", "A Forest", "The Cure", "e7bc87da0296382c7089aa7631f00058"),
            arrayOf("131744032", "Ceremony", "New Order", "197e425f52b7841c402437f34594a7bb"),
            arrayOf("1148491", "Spellbound", "Siouxsie and The Banshees", "218fd9b857115b772a34b4d056294ddf"),
            arrayOf("942505", "Heaven or Las Vegas", "Cocteau Twins", "be62b1479e0baf17d8f9beca911ee8cd"),
            arrayOf("68515055", "Enjoy the Silence", "Depeche Mode", "e73716d037ee24f1331a8c0332526590"),
            arrayOf("836932812", "Судно (Борис Рыжий)", "Molchat Doma", "9cfa05e131119b60cf1d5cfe124d7d59"),
        )

    @JvmStatic
    fun contains(item: Catalog.Item?): Boolean = item != null && item.id.startsWith("my-vibe-t")

    @JvmStatic
    fun neighbor(
        item: Catalog.Item,
        direction: Int,
    ): Catalog.Item {
        for (i in TRACKS.indices) {
            if (item.id == "my-vibe-t" + TRACKS[i][0]) {
                return trackAt(Math.floorMod(i + direction, TRACKS.size))
            }
        }
        return trackAt(if (direction > 0) 0 else TRACKS.size - 1)
    }

    private fun trackAt(index: Int): Catalog.Item {
        val picked = TRACKS[index]
        val cover = "https://cdn-images.dzcdn.net/images/cover/" + picked[3] + "/1000x1000-000000-80-0-0.jpg"
        return Catalog.Item(
            "my-vibe-t" + picked[0],
            "track",
            picked[1],
            picked[2],
            "",
            cover,
            "",
            "https://www.deezer.com/track/" + picked[0],
        )
    }
}
