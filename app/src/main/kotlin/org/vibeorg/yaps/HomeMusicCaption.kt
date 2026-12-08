package org.vibeorg.yaps

import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.TextView

/** The album/track byline is a single leading-aligned unit below the square cover.  */
internal class HomeMusicCaption(
    host: MainActivity,
    item: Catalog.Item,
    catalog: MutableList<Catalog.Item>,
    openArtist: java.util.function.Consumer<Catalog.Item?>,
) : LinearLayout(host) {
    init {
        setGravity(Gravity.START or Gravity.CENTER_VERTICAL)
        setPadding(0, 0, host.dp(8f), 0)
        setMinimumHeight(host.dp(40f))
        if (!item.subtitle.isEmpty() && !("playlist" == item.type) && !HomeMusicCaption.compilation(item)) {
            val artist: Catalog.Item? =
                if (host.usesPersonalCatalog()) {
                    HomeMusicCaption.personalArtist(
                        item,
                        catalog,
                    )
                } else {
                    HomeMusicCaption.artistFor(item, catalog)
                }
            val avatar: FrameLayout = HomeMusicCaption.avatar(host, item.subtitle, artist, item.artistImage)
            val lp: LinearLayout.LayoutParams = LinearLayout.LayoutParams(host.dp(40f), host.dp(40f))
            lp.rightMargin = host.dp(8f)
            addView(avatar, lp)
            if (artist != null) {
                setFocusable(true)
                setOnClickListener(View.OnClickListener { view: View? -> openArtist.accept(artist) })
            }
        }
        val lines: LinearLayout = LinearLayout(host)
        lines.setOrientation(LinearLayout.VERTICAL)
        lines.addView(HomeMusicCaption.line(host, item.title, android.graphics.Color.WHITE))
        if (!item.subtitle.isEmpty()) {
            val subtitle: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
            subtitle.topMargin = -host.dp(2f)
            lines.addView(HomeMusicCaption.line(host, item.subtitle, -0x66000001), subtitle)
        }
        addView(lines, LinearLayout.LayoutParams(0, -2, 1f))
        setContentDescription(item.title + (if (item.subtitle.isEmpty()) "" else ", " + item.subtitle))
    }

    companion object {
        @JvmStatic fun artistFor(
            item: Catalog.Item,
            catalog: MutableList<Catalog.Item>,
        ): Catalog.Item? {
            var id: String = item.artistId
            if (id.isEmpty() && "album" == item.type) id = item.relatedId
            id = id.replaceFirst("^dz-".toRegex(), "")
            for (candidate: Catalog.Item in catalog) {
                if (!("artist" == candidate.type)) continue
                if (if (!id.isEmpty()) {
                        (candidate.id == "dz-" + id)
                    } else {
                        candidate.title.equals(
                            item.subtitle,
                            ignoreCase = true,
                        )
                    }
                ) {
                    if (!candidate.image.isEmpty() ||
                        !IosAssets
                            .artworkKey(candidate)
                            .isEmpty() || item.artistImage.isEmpty()
                    ) {
                        return candidate
                    }
                    return Catalog.Item(
                        candidate.id,
                        candidate.type,
                        candidate.title,
                        candidate.subtitle,
                        candidate.description,
                        item.artistImage,
                        candidate.media,
                        candidate.url,
                    )
                }
            }
            if (id.isEmpty()) {
                for (album: Catalog.Item in catalog) {
                    if (!("album" == album.type) || !item.subtitle.equals(album.subtitle, ignoreCase = true)) continue
                    if (album.relatedId.matches("[0-9]+".toRegex())) {
                        id = album.relatedId
                        break
                    }
                }
            }
            if (!id.matches("[0-9]+".toRegex())) return null
            val picture: String =
                if (item.artistImage.isEmpty()) "https://api.deezer.com/artist/" + id + "/image?size=medium" else item.artistImage
            return Catalog.Item(
                "dz-" + id,
                "artist",
                item.subtitle,
                "",
                "",
                picture,
                "",
                "https://www.deezer.com/artist/" + id,
            )
        }

        private fun personalArtist(
            item: Catalog.Item,
            catalog: MutableList<Catalog.Item>,
        ): Catalog.Item? {
            for (candidate: Catalog.Item in catalog) {
                if (!("artist" == candidate.type)) continue
                if (if (item.artistId.isEmpty()) {
                        candidate.title.equals(
                            item.subtitle,
                            ignoreCase = true,
                        )
                    } else {
                        (item.artistId == candidate.id)
                    }
                ) {
                    return candidate
                }
            }
            return null
        }

        @JvmStatic fun compilation(item: Catalog.Item): Boolean {
            if (!("album" == item.type) || !item.artistId.isEmpty() || !item.relatedId.isEmpty()) return false
            val artist: String = Catalog.normalize(item.subtitle)
            return "разные исполнители" == artist || "various artists" == artist
        }

        private fun avatar(
            host: MainActivity,
            name: String,
            artist: Catalog.Item?,
            portrait: String,
        ): FrameLayout {
            val frame: FrameLayout = FrameLayout(host)
            val circle: GradientDrawable = GradientDrawable()
            circle.setShape(GradientDrawable.OVAL)
            circle.setColor(-0xc6cac0)
            frame.setBackground(circle)
            frame.setClipToOutline(true)
            val monogram: TextView =
                HomeMusicCaption.line(
                    host,
                    HomeMusicCaption.initials(name),
                    android.graphics.Color.WHITE,
                )
            monogram.setGravity(Gravity.CENTER)
            frame.addView(monogram, FrameLayout.LayoutParams(-1, -1))
            val image: ImageView = ImageView(host)
            image.setId(R.id.promo_album_artist)
            image.setContentDescription(name)
            image.setScaleType(ImageView.ScaleType.CENTER_CROP)
            frame.addView(image, FrameLayout.LayoutParams(-1, -1))
            if (host.usesPersonalCatalog()) {
                val cover: String =
                    if (!PersonalCatalog
                            .path(portrait)
                            .isEmpty()
                    ) {
                        portrait
                    } else if (artist == null) {
                        ""
                    } else {
                        artist.image
                    }
                if (!PersonalCatalog.path(cover).isEmpty()) {
                    image.setImageDrawable(
                        IosAssets.image(
                            host,
                            cover.substring(6),
                            host.dp(40f),
                        ),
                    )
                }
                return frame
            }
            val local: Drawable? =
                if (artist == null) null else IosAssets.image(host, IosAssets.artworkKey(artist), host.dp(40f))
            if (local != null) {
                image.setImageDrawable(local)
            } else {
                val remote: String =
                    if (!portrait.isEmpty()) {
                        portrait
                    } else if (artist == null) {
                        ""
                    } else {
                        artist.image
                    }
                if (!remote.isEmpty()) image.post(Runnable { host.loadRemoteArtwork(remote, image) })
            }
            return frame
        }

        fun initials(name: String): String {
            val words: Array<String> =
                name
                    .trim { it <= ' ' }
                    .split("\\s+".toRegex())
                    .dropLastWhile { it.isEmpty() }
                    .toTypedArray()
            val glyphs: java.lang.StringBuilder = java.lang.StringBuilder()
            if (!words[0].isEmpty()) glyphs.appendCodePoint(words[0].codePointAt(0))
            if (words.size > 1) {
                val last: String = words[words.size - 1]
                if (last.matches("[0-9]{1,3}".toRegex())) {
                    glyphs.append(last)
                } else {
                    glyphs.appendCodePoint(last.codePointAt(0))
                }
            }
            return glyphs.toString().uppercase()
        }

        private fun line(
            host: MainActivity,
            text: String?,
            color: Int,
        ): TextView {
            val view: TextView = TextView(host)
            view.setText(text)
            view.setTypeface(IosAssets.text(host, false))
            view.setTextSize(15f)
            view.setTextColor(color)
            view.setGravity(Gravity.START or Gravity.CENTER_VERTICAL)
            view.setIncludeFontPadding(false)
            view.setSingleLine(true)
            view.setEllipsize(TextUtils.TruncateAt.END)
            return view
        }
    }
}
