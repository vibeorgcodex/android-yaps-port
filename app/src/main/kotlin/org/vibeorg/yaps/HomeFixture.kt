package org.vibeorg.yaps

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.ArrayList
import java.util.Arrays
import java.util.LinkedHashMap

/** Content identities from the supplied iOS Home recordings. Playback/history changes are user-owned.  */
internal object HomeFixture {
    const val CREAM_SODA: String = "artist-wave-5535442"
    const val ZOLOTO: String = "artist-wave-248738922"
    const val PROJECT: String = "local-shelf-project"
    private const val ROOT = "home_reference/"

    private val CREAM: Catalog.Item = HomeFixture.station(5535442, "Cream Soda")
    private val ZOLOTO_WAVE: Catalog.Item = HomeFixture.station(248738922, "ZOLOTO")
    private val STROKES: Catalog.Item =
        HomeFixture.album(101618, "Is This It", "The Strokes", "700f0375d5ac8570f16a2c7eb128303f", 569)
    private val MATADOR: Catalog.Item =
        HomeFixture.album(
            106308,
            "Matador At Fifteen",
            "Разные исполнители",
            "6f32e755ee7d0534451309d4ea837c7f",
            108420982,
        )
    private val ARCTIC: Catalog.Item =
        HomeFixture.album(6899610, "AM", "Arctic Monkeys", "64e54e307bd5e2bdb27ffeb662fd910d", 1182)
    private val BOSNIAN: Catalog.Item =
        HomeFixture.album(95104172, "Bosnian Rainbows", "Bosnian Rainbows", "718fe9a868eea0fb378c1ffe9163a176", 4628187)
    private val SINGLES: Catalog.Item =
        HomeFixture.album(6709163, "The Singles 86-98", "Depeche Mode", "e73716d037ee24f1331a8c0332526590", 545)
    private val BITMAPS: android.util.LruCache<String, Bitmap> =
        object : android.util.LruCache<String, Bitmap>(6 * 1024 * 1024) {
            override fun sizeOf(
                key: String?,
                bitmap: Bitmap,
            ): Int = bitmap.getAllocationByteCount()
        }

    @JvmStatic fun recent(catalog: Catalog): MutableList<Catalog.Item> {
        val items: MutableList<Catalog.Item> = catalog.local()
        var project: Catalog.Item? = HomeFixture.byId(items, HomeFixture.PROJECT)
        if (project != null) {
            try {
                project =
                    Catalog.Item.fromJson(
                        project
                            .toJson()
                            .put("duration", 7080)
                            .put("media", "asset:///media/ios/movie-short.mp4"),
                    )
            } catch (error: JSONException) {
                throw java.lang.IllegalStateException("Unable to seed Recent movie", error)
            }
        }
        val captured: MutableList<Catalog.Item> =
            Arrays.asList<Catalog.Item>(
                HomeFixture.byId(items, "sad-hyperpop"),
                project,
                HomeFixture.BOSNIAN,
                HomeFixture.ZOLOTO_WAVE,
                HomeFixture.SINGLES,
                HomeFixture.byId(items, "siberian-postpunk"),
            )
        val ordered: LinkedHashMap<String?, Catalog.Item?> =
            LinkedHashMap<String?, Catalog.Item?>()
        HomeFixture.append(ordered, captured)
        HomeFixture.append(ordered, catalog.initialRecents())
        return ArrayList<Catalog.Item>(ordered.values)
    }

    @JvmStatic fun mix(
        base: Collection<Catalog.Item>,
        items: MutableList<Catalog.Item>,
    ): ArrayList<Catalog.Item> {
        val ordered: LinkedHashMap<String?, Catalog.Item?> =
            LinkedHashMap<String?, Catalog.Item?>()
        HomeFixture.append(
            ordered,
            Arrays.asList<Catalog.Item>(
                HomeFixture.CREAM,
                HomeFixture.STROKES,
                HomeFixture.MATADOR,
                HomeFixture.byId(items, "local-shelf-maid"),
            ),
        )
        HomeFixture.append(ordered, base)
        ordered.remove(HomeFixture.ARCTIC.key())
        val deck: ArrayList<Catalog.Item> = ArrayList<Catalog.Item>(ordered.values)
        if (deck.size > 29) deck.subList(29, deck.size).clear()
        deck.add(HomeFixture.ARCTIC)
        return deck
    }

    private fun append(
        ordered: MutableMap<String?, Catalog.Item?>,
        items: Collection<Catalog.Item>,
    ) {
        for (item: Catalog.Item? in items) {
            if (item != null) ordered.putIfAbsent(item.key(), item)
        }
    }

    private fun byId(
        items: MutableList<Catalog.Item>,
        id: String,
    ): Catalog.Item? {
        for (item: Catalog.Item in items) {
            if (id == item.id) return item
        }
        return null
    }

    private fun station(
        id: Int,
        name: String?,
    ): Catalog.Item =
        HomeFixture.referenceItem(
            Catalog.Item(
                "artist-wave-" + id,
                "station",
                name,
                "Моя волна в стиле",
                "",
                "",
                "",
                "",
            ),
            id,
        )

    private fun album(
        id: Int,
        title: String?,
        artist: String?,
        cover: String?,
        artistId: Int,
    ): Catalog.Item =
        HomeFixture.referenceItem(
            Catalog.Item(
                "dz-" + id,
                "album",
                title,
                artist,
                "",
                "https://cdn-images.dzcdn.net/images/cover/" + cover + "/500x500-000000-80-0-0.jpg",
                "",
                "https://www.deezer.com/album/" + id,
            ),
            artistId,
        )

    private fun referenceItem(
        item: Catalog.Item,
        relatedId: Int,
    ): Catalog.Item {
        try {
            val row: JSONObject = item.toJson().put("relatedId", relatedId.toString())
            return Catalog.Item.fromJson(row)
        } catch (error: JSONException) {
            throw java.lang.IllegalStateException("Unable to construct " + item.id, error)
        }
    }

    @JvmStatic fun recentArtwork(
        context: android.content.Context,
        item: Catalog.Item,
    ): Drawable? {
        when (item.id) {
            HomeFixture.PROJECT -> return HomeFixture.readImage(context, "project-still.png")

            "dz-95104172" -> return HomeFixture.readImage(context, "bosnian-rainbows.png")

            "dz-6709163" -> return IosAssets.image(
                context,
                IosAssets.artworkKey(item),
                java.lang.Math.round(112 * context.getResources().getDisplayMetrics().density),
            )

            else -> return HomeFixture.waveArtwork(
                context,
                item,
                java.lang.Math.round(168 * context.getResources().getDisplayMetrics().density),
            )
        }
    }

    @JvmStatic fun waveArtwork(
        context: android.content.Context,
        item: Catalog.Item,
        pixels: Int,
    ): Drawable? {
        if (!item.id.startsWith("artist-wave-")) return null
        return IosAssets.image(context, "artistWave" + item.id.substring("artist-wave-".length), pixels)
    }

    private fun readImage(
        context: android.content.Context,
        name: String?,
    ): Drawable? {
        var bitmap: Bitmap? = HomeFixture.BITMAPS.get(name)
        if (bitmap == null) {
            try {
                StockArtwork.open(context, HomeFixture.ROOT + name).use { file ->
                    bitmap = BitmapFactory.decodeStream(file)
                }
            } catch (error: IOException) {
                return null
            }
            if (bitmap == null) return null
            HomeFixture.BITMAPS.put(name, bitmap)
        }
        return BitmapDrawable(context.getResources(), bitmap)
    }
}
