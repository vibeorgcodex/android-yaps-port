package org.vibeorg.yaps

import android.content.Context
import java.io.IOException

/** Kinopoisk supplies separate hero art and lettering. The APK includes an offline selection. */
internal class CinemaPromoArtwork private constructor(
    @JvmField val scene: String,
    @JvmField val logo: String,
    @JvmField val lead: String,
) {
    companion object {
        private var bundled: Map<String, CinemaPromoArtwork>? = null

        @Synchronized
        private fun stored(
            context: Context,
            film: Catalog.Item,
        ): CinemaPromoArtwork? {
            val artwork = bundled ?: readBundled(context).also { bundled = it }
            return artwork[film.id]
        }

        private fun readBundled(context: Context): Map<String, CinemaPromoArtwork> =
            buildMap {
                try {
                    context.assets.open("cinema-promo.tsv").bufferedReader().useLines { lines ->
                        for (line in lines) {
                            val fields = line.split('\t', limit = 4)
                            if (fields.size == 4) put(fields[0], CinemaPromoArtwork(fields[1], fields[2], fields[3]))
                        }
                    }
                } catch (_: IOException) {
                    // The service can supply all three fields itself.
                }
            }

        @JvmStatic
        fun hasArtwork(
            context: Context,
            film: Catalog.Item,
            online: Boolean,
        ): Boolean = stored(context, film) != null || (online && film.cinemaLogo.isNotEmpty() && film.cinemaBackdrop.isNotEmpty())

        @JvmStatic
        fun fromPersonal(film: Catalog.Item): CinemaPromoArtwork? {
            val scene = if (PersonalCatalog.path(film.cinemaBackdrop).isEmpty()) film.image else film.cinemaBackdrop
            if (PersonalCatalog.path(scene).isEmpty()) return null
            val logo = if (PersonalCatalog.path(film.cinemaLogo).isEmpty()) "" else film.cinemaLogo.substring(6)
            return CinemaPromoArtwork(scene.substring(6), logo, film.description.trim { it <= ' ' })
        }

        @JvmStatic
        fun forFilm(
            context: Context,
            film: Catalog.Item,
        ): CinemaPromoArtwork {
            val stored = stored(context, film)
            val scene = stored?.scene ?: film.cinemaBackdrop.ifEmpty { IosAssets.recentArtworkKey(film) }
            val logo = stored?.logo ?: film.cinemaLogo
            val description = film.description.trim { it <= ' ' }
            val lead = description.takeIf { it.codePoints().anyMatch(Character::isLetter) }.orEmpty()
            return CinemaPromoArtwork(
                scene,
                logo,
                if (stored != null &&
                    (lead.isEmpty() || film.cinemaLogo.isEmpty())
                ) {
                    stored.lead
                } else {
                    lead
                },
            )
        }
    }
}
