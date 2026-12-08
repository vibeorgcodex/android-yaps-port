package org.vibeorg.yaps

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.TransitionDrawable
import android.widget.ImageView
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.HashMap
import java.util.HashSet
import java.util.concurrent.ConcurrentHashMap

/** The original iOS image-set keys and typography. Decoded images share a byte-bounded cache.  */
internal object IosAssets {
    private const val ROOT = "ios_visual/"
    private val ARTIST_PORTRAITS: MutableSet<String?> =
        HashSet<String?>(
            mutableListOf<String?>(
                "1041",
                "1049",
                "1069",
                "108420982",
                "1098",
                "1177",
                "1182",
                "1211",
                "1249",
                "1294",
                "1297",
                "1302",
                "1306",
                "134790",
                "1462230",
                "1559",
                "1676",
                "169",
                "1725",
                "181",
                "1868",
                "2016",
                "2021",
                "2465",
                "2873",
                "381",
                "399",
                "415",
                "4505880",
                "4628187",
                "5143097",
                "545",
                "569",
                "612",
                "642",
                "652",
                "73228892",
                "75055",
                "997",
            ),
        )
    private val FILM_ART: MutableSet<String?> =
        HashSet<String?>(
            mutableListOf<String?>(
                "42664",
                "46225",
                "42782",
                "77331",
                "8124",
                "89514",
                "279102",
                "43970",
                "679486",
                "645118",
                "775276",
                "683999",
                "326",
                "435",
                "448",
                "329",
                "2360",
                "381",
                "195334",
                "530",
                "474",
                "476",
                "522",
                "301",
                "81314",
                "324",
                "355",
                "328",
                "4374",
                "111543",
                "336",
                "2213",
                "346",
                "4871",
                "2950",
                "356",
                "349",
                "377",
                "345",
                "280172",
                "4541",
                "444",
                "586397",
                "12244",
                "12198",
                "399",
                "408410",
                "470553",
                "519",
                "627",
                "395",
                "371",
                "5167",
                "104938",
                "540",
                "5502",
                "3561",
                "469",
                "497",
                "403",
                "7121",
                "361",
                "389",
                "3498",
                "342",
                "412474",
                "358",
                "5012",
                "535341",
            ),
        )
    private val MOVIE_STILLS: MutableSet<String?> =
        HashSet<String?>(
            mutableListOf<String?>(
                "2000461",
                "253245",
                "258687",
                "404900",
                "409424",
                "447301",
                "464963",
                "502838",
                "589290",
                "915196",
            ),
        )
    private val BITMAPS: android.util.LruCache<String, Bitmap> =
        object : android.util.LruCache<String, Bitmap>(20 * 1024 * 1024) {
            override fun sizeOf(
                key: String?,
                bitmap: Bitmap,
            ): Int = bitmap.getAllocationByteCount()
        }
    private val FONTS: MutableMap<String?, android.graphics.Typeface?> =
        HashMap<String?, android.graphics.Typeface?>()

    @kotlin.concurrent.Volatile
    private var index: MutableMap<String?, IosAssets.Entry?>? = null
    private val personalEntries: MutableMap<String?, IosAssets.Entry?> =
        ConcurrentHashMap<String?, IosAssets.Entry?>()

    /** Samples to the closest power-of-two scale that still covers the requested side.  */
    @JvmStatic @kotlin.jvm.JvmOverloads
    fun image(
        context: android.content.Context,
        key: String?,
        maxPixels: Int = 0,
    ): Drawable? = IosAssets.image(context, key, maxPixels, 0)

    /** When both dimensions are supplied, keep enough source pixels for CENTER_CROP on either axis.  */
    @JvmStatic fun image(
        context: android.content.Context,
        key: String?,
        width: Int,
        height: Int,
    ): Drawable? {
        if (key == null || key.isEmpty()) return null
        var local: String =
            if (key.startsWith("///personal/assets/")) PersonalCatalog.path("asset:" + key) else ""
        if (local.isEmpty()) local = PublicBookShowcase.path(key)
        val entry: IosAssets.Entry? =
            if (local.isEmpty()) {
                IosAssets.index(context)!!.get(key)
            } else {
                IosAssets.personalEntries.computeIfAbsent(local) { path: String? -> IosAssets.Entry(path!!, 0) }
            }
        if (entry == null) return null
        val sample: Int = if (width > 0) IosAssets.sampleSize(context, entry, width, height) else 1
        val cacheKey: String = if (sample == 1) key else key + ":" + sample
        var bitmap: Bitmap? = IosAssets.BITMAPS.get(cacheKey)
        if (bitmap == null) {
            val options: BitmapFactory.Options = BitmapFactory.Options()
            options.inDensity = entry.density
            options.inScaled = false
            options.inSampleSize = sample
            try {
                StockArtwork.open(context, entry.assetPath()).use { buffer ->
                    bitmap = BitmapFactory.decodeStream(buffer, null, options)
                }
            } catch (ignored: IOException) {
                return null
            }
            if (bitmap == null) return null
            if (entry.density > 0) bitmap.setDensity(kotlin.math.max(1, entry.density / sample))
            IosAssets.BITMAPS.put(cacheKey, bitmap)
        }
        return BitmapDrawable(context.getResources(), bitmap)
    }

    @JvmStatic fun apply(
        view: ImageView,
        key: String?,
    ): Boolean {
        val image: Drawable? = image(view.getContext(), key)
        if (image == null) return false
        view.setImageDrawable(image)
        return true
    }

    @JvmStatic fun transitionIcon(
        target: ImageView,
        key: String?,
    ) {
        val next: Drawable? = image(target.getContext(), key)
        if (next == null) return
        var previous: Drawable? = target.getDrawable()
        if (previous == null || !target.isShown() || !target.isLaidOut() || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
            target.setImageDrawable(next)
            return
        }
        if (previous is TransitionDrawable) {
            previous = previous.getDrawable(1)
        }
        val fade: TransitionDrawable = TransitionDrawable(arrayOf<Drawable?>(previous, next))
        fade.setCrossFadeEnabled(true)
        target.setImageDrawable(fade)
        fade.startTransition(180)
    }

    /** Swift's YS Text Semibold resolves to the original 700-weight Bold file.  */
    @JvmStatic fun text(
        context: android.content.Context,
        bold: Boolean,
    ): android.graphics.Typeface = IosAssets.typeface(context, "ys_text_" + (if (bold) "bold" else "medium"))

    @JvmStatic fun display(
        context: android.content.Context,
        bold: Boolean,
    ): android.graphics.Typeface = IosAssets.typeface(context, "ys_display_" + (if (bold) "bold" else "medium"))

    @kotlin.jvm.Synchronized
    private fun typeface(
        context: android.content.Context,
        name: String,
    ): android.graphics.Typeface =
        FONTS[name] ?: android.graphics.Typeface.createFromAsset(context.assets, ROOT + "fonts/" + name + ".ttf").also {
            FONTS[name] = it
        }

    private fun sampleSize(
        context: android.content.Context,
        entry: IosAssets.Entry,
        width: Int,
        height: Int,
    ): Int {
        if (entry.width == 0) {
            val bounds: BitmapFactory.Options = BitmapFactory.Options()
            bounds.inJustDecodeBounds = true
            try {
                StockArtwork.open(context, entry.assetPath()).use { buffer ->
                    BitmapFactory.decodeStream(buffer, null, bounds)
                }
            } catch (ignored: IOException) {
                return 1
            }
            entry.height = bounds.outHeight
            entry.width = bounds.outWidth
        }
        var size: Int = 1
        if (height <= 0) {
            while (kotlin.math.max(entry.width, entry.height) / (2 * size) >= width) size *= 2
        } else {
            while (entry.width / (2 * size) >= width && entry.height / (2 * size) >= height) size *= 2
        }
        return size
    }

    private fun index(context: android.content.Context): MutableMap<String?, IosAssets.Entry?>? {
        if (IosAssets.index != null) return IosAssets.index
        synchronized(IosAssets::class.java) {
            if (IosAssets.index != null) return IosAssets.index
            val loaded: MutableMap<String?, IosAssets.Entry?> = HashMap<String?, IosAssets.Entry?>()
            IosAssets.readIndex(context, "index.tsv", loaded)
            IosAssets.readIndex(context, "reference.tsv", loaded)
            IosAssets.readIndex(context, "collection.tsv", loaded)
            IosAssets.readIndex(context, "home-albums.tsv", loaded)
            IosAssets.readIndex(context, "artist-waves.tsv", loaded)
            loaded.put("artistAquariumPortrait", IosAssets.Entry("portraits/aquarium.png", 0))
            loaded.put("artistKanyeWestPortrait", IosAssets.Entry("portraits/kanye-west.webp", 0))
            IosAssets.readIndex(context, "films.tsv", loaded)
            IosAssets.readIndex(context, "promo.tsv", loaded)
            IosAssets.readIndex(context, "open.tsv", loaded)
            IosAssets.readIndex(context, "poetry.tsv", loaded)
            IosAssets.index = Collections.unmodifiableMap<String?, IosAssets.Entry?>(loaded)
            return IosAssets.index
        }
    }

    private fun readIndex(
        context: android.content.Context,
        filename: String?,
        loaded: MutableMap<String?, IosAssets.Entry?>,
    ) {
        try {
            context.getAssets().open(IosAssets.ROOT + filename).use { stream ->
                BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                    var line: String?
                    while ((reader.readLine().also { line = it }) != null) {
                        val parts: Array<String?> = line!!.split("\t".toRegex(), limit = 3).toTypedArray()
                        if (parts.size == 3) {
                            loaded.putIfAbsent(
                                parts[0],
                                IosAssets.Entry(parts[1]!!, parts[2]!!.toInt()),
                            )
                        }
                    }
                }
            }
        } catch (ignored: IOException) {
            // Local artwork is optional for catalog entities with a remote URL.
        }
    }

    /** Original bundled cover or portrait corresponding to a stable catalog identity.  */
    @JvmStatic fun artworkKey(item: Catalog.Item?): String {
        if (item == null) return ""
        if (item.image.startsWith("asset:")) return item.image.substring(6)
        if ("station" == item.type) {
            val station: String = WaveStation.artwork(item)
            if (!station.isEmpty()) return station
        }
        if ("artist" == item.type && (
                "dz-230" == item.id ||
                    "Kanye West".equals(
                        item.title,
                        ignoreCase = true,
                    )
            )
        ) {
            return "artistKanyeWestPortrait"
        }
        when (item.id) {
            "dz-4179081" -> {
                return "artistAquariumPortrait"
            }

            "kp-447301" -> {
                return "collectionInception"
            }

            "kp-5283168" -> {
                return "collectionPerfectDays"
            }

            "kp-2000461" -> {
                return "recentStill2000461"
            }

            "gb-JY5EDwAAQBAJ" -> {
                return "collectionCrimePunishment1867"
            }

            "gb-6rbPEQAAQBAJ" -> {
                return "collectionLittlePrinceEdition"
            }

            "gb-AMoTDgAAQBAJ" -> {
                return "collectionLaPeste"
            }

            "gb-5UhmEQAAQBAJ" -> {
                return "collectionAnnaKarenina"
            }

            "gb-E_xrEAAAQBAJ" -> {
                return "collectionOrwell1984"
            }

            "gb-wuiaEAAAQBAJ" -> {
                return "collectionMasterMargarita"
            }

            "gb-mAWwDQAAQBAJ" -> {
                return "collectionSapiens"
            }

            "track-741235352" -> {
                return "collectionDisorder"
            }

            "track-30910351", "dz-2948621" -> {
                return "collectionCoastal"
            }

            "track-672271572", "dz-95104172" -> {
                return "collectionEli"
            }

            "dz-6709163" -> {
                return "collectionSingles8698"
            }

            "track-2302698185", "dz-447073745" -> {
                return "collectionBendingHectic"
            }

            "track-1021196862", "dz-160648172" -> {
                return "collectionLoveWillTearUsApart"
            }

            "track-138539981" -> {
                return "collectionKarmaPolice"
            }

            "track-138546809", "track-138546815", "dz-14880659" -> {
                return "collectionInRainbows"
            }

            "kp-4540126" -> {
                return "promoHQMovie4540126"
            }

            "kp-589290" -> {
                return "promoHQMovie589290"
            }

            "kp-258687" -> {
                return "promoHQMovie258687"
            }

            "local-shelf-maid" -> {
                return "shelfMovieMaid"
            }

            "local-shelf-project" -> {
                return "shelfMovieProject"
            }

            "local-shelf-drama" -> {
                return "shelfMovieDrama"
            }

            "local-shelf-dragons" -> {
                return "shelfBookDragons"
            }

            "local-shelf-ninth" -> {
                return "shelfBookNinth"
            }

            "local-shelf-atomic" -> {
                return "shelfBookAtomic"
            }

            "local-shelf-fortuna", "name-fortuna" -> {
                return "shelfArtistFortuna"
            }

            "local-shelf-prince", "name-prince" -> {
                return "shelfArtistPrince"
            }

            "local-shelf-lutik", "name-lutik" -> {
                return "shelfArtistLutik"
            }

            "home-track-friends" -> {
                return "shelfTrackFriends"
            }

            "home-track-snow" -> {
                return "shelfTrackSnow"
            }

            "home-track-durka" -> {
                return "shelfTrackDurka"
            }

            "space-fusion" -> {
                return "vibeStationPopIndigo"
            }

            "dacha-shoegaze" -> {
                return "vibeStationSentimentalCoral"
            }

            "tropical-dreampop" -> {
                return "vibeStationSentimentalAquamarine"
            }

            "sad-hyperpop" -> {
                return "vibeStationAltrockOrchid"
            }

            "siberian-postpunk" -> {
                return "vibeStationAltrockSapphire"
            }

            "balkan-breakcore" -> {
                return "vibeStationEstradaClover"
            }

            "baroque-house" -> {
                return "vibeStationEstradaTangerine"
            }

            "dz-1261474" -> {
                return "homeAlbum1261474"
            }

            "dz-230048" -> {
                return "homeAlbum230048"
            }

            "dz-2795271" -> {
                return "homeAlbum2795271"
            }

            "dz-420206277" -> {
                return "homeAlbum420206277"
            }

            "dz-597350882" -> {
                return "homeAlbum597350882"
            }

            "dz-6899610" -> {
                return "homeAlbum6899610"
            }

            "dz-387192917" -> {
                return "promoHQMichelCover"
            }

            "dz-645570461" -> {
                return "promoHQZolotoCover"
            }

            "dz-164994822" -> {
                return "promoHQCreamCover"
            }

            "track-942505", "my-vibe-t942505" -> {
                return "referenceHeavenOrLasVegas"
            }

            "dz-106054" -> {
                if (item.type == "album") return "referenceHeavenOrLasVegas"
            }

            "dz-101618", "track-958109" -> {
                return "HomeCaptureIsThisIt"
            }

            "dz-106308", "track-944791" -> {
                return "HomeCaptureMatador"
            }

            "dz-5294157" -> {
                return "promoHQMichelArtist"
            }

            "dz-248738922" -> {
                return "promoHQZolotoArtist"
            }

            "dz-5535442" -> {
                return "promoHQCreamArtist"
            }

            "dz-57812002", "artist-wave-57812002" -> {
                return "promoHQDoraArtist"
            }

            "dz-8287582", "artist-wave-8287582" -> {
                return "promoHQAntohaArtist"
            }

            "dz-11052788", "artist-wave-11052788" -> {
                return "promoHQMonetochkaArtist"
            }

            "own-oldies" -> {
                return "mockMyPlaylistOldies"
            }

            "own-fresh" -> {
                return "mockMyPlaylistFresh"
            }

            "own-no-words" -> {
                return "mockMyPlaylistNoWords"
            }

            "own-louder" -> {
                return "mockMyPlaylistLouder"
            }

            "yura" -> {
                return "collectionYura"
            }

            "fallen-angels" -> {
                return "mockFallenAngelsStill"
            }

            "bullshit-jobs" -> {
                return "mockChipBookCover"
            }

            "graeber-truth" -> {
                return "mockBookGraeberTruth"
            }

            "zamirovskaya-things" -> {
                return "mockBookZamirovskaya"
            }

            "fedorova-35-july" -> {
                return "mockBookFedorova"
            }

            else -> {}
        }

        if (item.id.startsWith("kp-") && IosAssets.FILM_ART.contains(item.id.substring(3))) {
            return "filmArt" + item.id.substring(3)
        }
        if ("artist" == item.type && item.id.startsWith("dz-")) {
            val id: String = item.id.substring(3)
            if (IosAssets.ARTIST_PORTRAITS.contains(id)) return "promoAlbumArtist" + id
        }
        return ""
    }

    fun filmPosterKey(
        context: android.content.Context,
        id: String,
    ): String {
        val key: String = if (id.startsWith("kp-")) "filmArt" + id.substring(3) else ""
        return if (IosAssets.index(context)!!.containsKey(key)) key else ""
    }

    /** Horizontal stills are distinct from normal movie posters.  */
    @JvmStatic fun recentArtworkKey(item: Catalog.Item?): String {
        if (item == null) return ""
        if ("yura" == item.id) return "mockVideoStill"
        if (item.id.startsWith("kp-")) {
            val id: String = item.id.substring(3)
            if (IosAssets.MOVIE_STILLS.contains(id)) return "recentStill" + id
        }
        return IosAssets.artworkKey(item)
    }

    private class Entry(
        @JvmField val path: String,
        @JvmField val density: Int,
    ) {
        @JvmField @kotlin.concurrent.Volatile
        var width: Int = 0

        @JvmField var height: Int = 0

        fun assetPath(): String =
            if (path.startsWith("personal/assets/") || path.startsWith("public_books/covers/")) path else IosAssets.ROOT + path
    }
}
