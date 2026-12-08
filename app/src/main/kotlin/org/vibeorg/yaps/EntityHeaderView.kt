package org.vibeorg.yaps

import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.View.OnLayoutChangeListener
import android.view.View.OnTouchListener
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.vibeorg.yaps.EntityHeaderView.CoverFace
import java.util.function.IntConsumer

/** The MovieLayout, EntityCoverLayout and PersonLayout headers from the Swift screens.  */
internal class EntityHeaderView private constructor(
    private val host: MainActivity,
    item: Catalog.Item,
    facts: FilmFacts?,
) : FrameLayout(host) {
    private val movie: Boolean
    private val person: Boolean
    private val filmPerson: Boolean
    private val book: Boolean
    private val art: View
    private val fade: View
    private val backdrop: View?
    private val info: LinearLayout
    private var bookAspect: Float

    init {
        movie = item.type == "movie" || item.type == "series" || item.type == "episode"
        person = item.type == "artist" || item.type == "person"
        filmPerson = EntityHeaderView.isFilmPerson(item)
        book = item.type == "book"
        setClipChildren(false)

        var imageKey: String = artworkKey(item)
        if (movie) {
            var hero: Catalog.Item = item
            if (facts != null && (
                    facts.backdrop.startsWith("https://") ||
                        !PersonalCatalog
                            .path(facts.backdrop)
                            .isEmpty()
                )
            ) {
                hero =
                    Catalog.Item(
                        "still-" + item.id,
                        item.type,
                        item.title,
                        "",
                        "",
                        facts.backdrop,
                        "",
                        "",
                    )
                imageKey = ""
            }
            art = photo(hero, imageKey)
            addView(art)
            // Blend the photograph into its own colour, then into the page under the synopsis.
            // The source may arrive after layout when a real provider still is available.
            backdrop = View(host)
            backdrop.setForeground(ChromeFade.gradient(MainActivity.BG, false))
            fade = View(host)
            addView(backdrop)
            addView(fade)
            val palette: IntConsumer =
                IntConsumer { tint: Int ->
                    backdrop.setBackgroundColor(tint)
                    fade.setBackground(ChromeFade.gradient(tint, false))
                }
            palette.accept(MainActivity.BG)
            if (art is ImageView) ArtworkColor.bind(art, MainActivity.BG, palette)
        } else if (person) {
            art = personPhoto(item, imageKey)
            addView(art)
            fade = scrim(0f)
            addView(fade)
            backdrop = null
        } else {
            backdrop = BlurredArtwork.wrap(host, photo(item, imageKey), 50)
            addView(backdrop)
            fade = scrim(.3f)
            addView(fade)
            val face: View = photo(item, imageKey)
            art = if (book) BookFigure(host, face) else CoverFace(face)
            addView(art)
        }

        setId(R.id.detail_header)
        art.setId(R.id.detail_cover)
        bookAspect = if (book) aspect(imageKey) else 1f
        if (book && imageKey.isEmpty() && !item.image.isEmpty()) {
            val face: View? = (art as BookFigure).getChildAt(0)
            if (face is ImageView) watchCoverAspect(face)
        }
        info = LinearLayout(host)
        info.setOrientation(LinearLayout.VERTICAL)
        info.setPadding(
            host.dp((if (movie) 48 else 16).toFloat()),
            0,
            host.dp(16f),
            host.dp((if (movie || item.type == "person") 24 else 0).toFloat()),
        )
        if (movie) {
            val leadText: String = if (facts == null) EntityHeaderView.lead(item.description) else facts.lead
            val metaText: String = if (facts == null) item.subtitle else facts.metadata()
            if (facts != null && !facts.accent.isEmpty()) {
                val accent: TextView = text(facts.accent, 15, 20, MainActivity.INK)
                accent.setPadding(0, 0, 0, host.dp(8f))
                info.addView(accent)
            }
            if (!leadText.isEmpty()) info.addView(headline(leadText, 24))
            if (!metaText.isEmpty()) {
                val meta: TextView = text(metaText, 15, 20, MainActivity.SUBTLE)
                val metaParams: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
                metaParams.topMargin = if (leadText.isEmpty()) 0 else host.dp(16f)
                info.addView(meta, metaParams)
            }
        } else {
            val entityTitle: TextView = headline(item.title, EntityHeaderView.entityTitleSize(item.title))
            entityTitle.setId(R.id.detail_entity_title)
            if (Build.VERSION.SDK_INT >= 28) entityTitle.setAccessibilityHeading(true)
            info.addView(entityTitle)
            if (!person && !(item.type == "playlist") && !item.subtitle.isEmpty()) {
                val meta: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
                meta.topMargin = host.dp(12f)
                info.addView(creator(item), meta)
            }
        }
        addView(info)
    }

    override fun onMeasure(
        widthSpec: Int,
        heightSpec: Int,
    ) {
        var width: Int = MeasureSpec.getSize(widthSpec)
        if (width == 0) width = getResources().getDisplayMetrics().widthPixels
        val widthScale: Float = width / (402f * getResources().getDisplayMetrics().density)

        val infoTop: Int
        if (movie) {
            val cover: Int =
                kotlin.math.min(
                    java.lang.Math.round(width * 4f / 3f),
                    getResources().getDisplayMetrics().heightPixels,
                )
            val overlap: Int = kotlin.math.min(cover, host.dp(200f))
            frame(art, width, cover, 0, 0)
            frame(fade, width, overlap, 0, cover - overlap)
            infoTop = cover - host.dp(80f)
        } else if (person) {
            val cover: Int = java.lang.Math.round(width * (if (filmPerson) 1.25f else 1f))
            val scrimHeight: Int = java.lang.Math.round(cover * .3573f)
            frame(art, width, cover, 0, 0)
            frame(fade, width, scrimHeight, 0, cover - scrimHeight)
            infoTop = cover - host.dp(79f)
        } else {
            val coverTop: Int = host.dp(106.5f * widthScale)
            val coverHeight: Int = host.dp((if (book) 324f else 247f) * widthScale)
            val coverWidth: Int = java.lang.Math.round(coverHeight * bookAspect)
            if (!book) (art as CoverFace).radius = host.dp(18f * widthScale).toFloat()
            frame(art, coverWidth, coverHeight, (width - coverWidth) / 2, coverTop)
            infoTop = coverTop + coverHeight + host.dp(16f)
        }
        info.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        var height: Int = infoTop + info.getMeasuredHeight()
        frame(info, width, info.getMeasuredHeight(), 0, infoTop)
        if (movie) {
            val cover: Int = art.getLayoutParams().height
            // Even titles with no lead need space to blend the sampled colour back into the feed.
            height = kotlin.math.max(height, cover + host.dp(40f))
            frame(backdrop!!, width, height - cover, 0, cover)
        }
        if (!movie && !person) {
            val backgroundHeight: Int = height + host.dp(52f)
            frame(backdrop!!, width, backgroundHeight, 0, 0)
            frame(fade, width, backgroundHeight, 0, 0)
        }
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(View.resolveSize(height, heightSpec), MeasureSpec.EXACTLY),
        )
    }

    private fun frame(
        view: View,
        width: Int,
        height: Int,
        x: Int,
        y: Int,
    ) {
        val layout: FrameLayout.LayoutParams = view.getLayoutParams() as FrameLayout.LayoutParams
        layout.width = width
        layout.height = height
        layout.gravity = Gravity.TOP or Gravity.LEFT
        layout.leftMargin = x
        layout.topMargin = y
    }

    private fun artworkKey(item: Catalog.Item): String {
        if (movie) return IosAssets.recentArtworkKey(item)
        when (item.id) {
            "graeber-truth" -> return "mockBookGraeberTruth"
            "bullshit-jobs" -> return "mockChipBookCover"
            "zamirovskaya-things" -> return "mockBookZamirovskaya"
            "fedorova-35-july" -> return "mockBookFedorova"
            else -> return IosAssets.artworkKey(item)
        }
    }

    private fun photo(
        item: Catalog.Item,
        key: String,
    ): View {
        if ("artist" == item.type) return host.art(item, 0f)
        return if (key.isEmpty()) host.art(item, 0f) else host.exactArtwork(key, 0f)
    }

    private fun personPhoto(
        item: Catalog.Item,
        key: String,
    ): View {
        if (key.isEmpty() && item.image.isEmpty()) {
            val initial: String =
                if (item.title.isEmpty()) {
                    ""
                } else {
                    String(
                        java.lang.Character.toChars(
                            item.title.codePointAt(0),
                        ),
                    )
                }
            val letter: TextView = headline(initial.uppercase(), 40)
            letter.setTextColor(MainActivity.SUBTLE)
            letter.setBackgroundColor(MainActivity.PANEL)
            letter.setGravity(Gravity.CENTER)
            return letter
        }
        val photo: View = photo(item, key)
        if (filmPerson && photo is ImageView) {
            val gray: android.graphics.ColorMatrix = android.graphics.ColorMatrix()
            gray.setSaturation(0f)
            photo.setColorFilter(android.graphics.ColorMatrixColorFilter(gray))
        }
        return photo
    }

    private fun aspect(key: String?): Float {
        val draw: Drawable? = IosAssets.image(host, key, 192)
        val ratio: Float =
            if (draw == null || draw.getIntrinsicHeight() <= 0) {
                2f / 3f
            } else {
                draw.getIntrinsicWidth() / draw.getIntrinsicHeight().toFloat()
            }
        return kotlin.math.max(.6f, kotlin.math.min(.75f, ratio))
    }

    private fun watchCoverAspect(photo: ImageView) {
        // ImageView requests a layout when a downloaded drawable supplies its intrinsic dimensions.
        photo.addOnLayoutChangeListener(
            object : OnLayoutChangeListener {
                override fun onLayoutChange(
                    view: View?,
                    left: Int,
                    top: Int,
                    right: Int,
                    bottom: Int,
                    oldLeft: Int,
                    oldTop: Int,
                    oldRight: Int,
                    oldBottom: Int,
                ) {
                    val draw: Drawable? = photo.getDrawable()
                    if (draw == null || draw.getIntrinsicHeight() <= 0) return
                    photo.removeOnLayoutChangeListener(this)
                    val ratio: Float =
                        kotlin.math.max(
                            .6f,
                            kotlin.math.min(.75f, draw.getIntrinsicWidth() / draw.getIntrinsicHeight().toFloat()),
                        )
                    if (kotlin.math.abs(ratio - bookAspect) > .001f) {
                        bookAspect = ratio
                        post(Runnable { this@EntityHeaderView.requestLayout() })
                    }
                }
            },
        )
    }

    private fun creator(item: Catalog.Item): View {
        val writer: Boolean = item.type == "book" && !item.subtitle.isEmpty()
        val musician: Boolean = item.type == "album" && item.relatedId.matches("[0-9]+".toRegex())
        if (!writer && !musician) return text(item.subtitle, 15, 20, android.graphics.Color.WHITE)
        val nameText: String =
            if (writer) {
                item.subtitle
                    .split(",".toRegex(), limit = 2)
                    .toTypedArray()[0]
                    .trim { it <= ' ' }
            } else {
                item.subtitle
            }
        val artist: Catalog.Item =
            if (writer) {
                Catalog.Item("name-" + nameText, "person", nameText, "Писатель", "", "", "", "")
            } else {
                Catalog.Item("dz-" + item.relatedId, "artist", nameText, "", "", "", "", "")
            }
        val metadata: LinearLayout = LinearLayout(host)
        metadata.setGravity(Gravity.CENTER_VERTICAL)
        val avatar: String = IosAssets.artworkKey(artist)
        if (!avatar.isEmpty()) {
            val avatarParams: LinearLayout.LayoutParams = LinearLayout.LayoutParams(host.dp(40f), host.dp(40f))
            avatarParams.rightMargin = host.dp(8f)
            metadata.addView(host.exactArtwork(avatar, 20f), avatarParams)
        }
        val name: TextView = text(item.subtitle, 15, 20, android.graphics.Color.WHITE)
        metadata.setContentDescription(artist.title)
        name.setMaxLines(1)
        name.setEllipsize(TextUtils.TruncateAt.END)
        metadata.addView(name)
        metadata.setOnClickListener(View.OnClickListener { view: View? -> host.open(artist) })
        metadata.setOnTouchListener(
            OnTouchListener { view: View?, event: MotionEvent? ->
                if (event!!.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    view!!
                        .animate()
                        .scaleX(.97f)
                        .scaleY(.97f)
                        .setDuration(80)
                        .start()
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP ||
                    event.getActionMasked() == MotionEvent.ACTION_CANCEL
                ) {
                    view!!
                        .animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(130)
                        .start()
                }
                false
            },
        )
        return metadata
    }

    private fun headline(
        value: String?,
        size: Int,
    ): TextView {
        val label: TextView = text(value, size, size, android.graphics.Color.WHITE)
        label.setTypeface(IosAssets.display(host, true))
        label.setLetterSpacing(if (size == 24) .015f else 0f)
        setLineHeight(label, size)
        return label
    }

    private fun text(
        value: String?,
        size: Int,
        lineHeight: Int,
        color: Int,
    ): TextView {
        val view: TextView = TextView(host)
        view.setText(value)
        view.setTextColor(color)
        view.setTypeface(IosAssets.text(host, false))
        view.setTextSize(size.toFloat())
        view.setIncludeFontPadding(false)
        setLineHeight(view, lineHeight)
        return view
    }

    private fun setLineHeight(
        view: TextView,
        height: Int,
    ) {
        if (Build.VERSION.SDK_INT >= 28) {
            view.setLineHeight(host.dp(height.toFloat()))
        } else {
            view.setLineSpacing(host.dp(height.toFloat()) - view.getPaint().getFontSpacing(), 1f)
        }
    }

    private fun scrim(dim: Float): View {
        val colors: IntArray = IntArray(EntityHeaderView.SCRIM.size)
        for (i: Int in colors.indices) {
            colors[i] =
                android.graphics.Color.argb(
                    java.lang.Math.round((dim + (1 - dim) * EntityHeaderView.SCRIM[i]) * 255),
                    0,
                    0,
                    0,
                )
        }
        return object : View(host) {
            private val paint = android.graphics.Paint()

            override fun onSizeChanged(
                w: Int,
                h: Int,
                oldW: Int,
                oldH: Int,
            ) {
                paint.setShader(
                    android.graphics.LinearGradient(
                        0f,
                        0f,
                        0f,
                        kotlin.math.max(h, 1).toFloat(),
                        colors,
                        null,
                        Shader.TileMode.CLAMP,
                    ),
                )
            }

            override fun onDraw(canvas: android.graphics.Canvas) {
                canvas.drawRect(0f, 0f, getWidth().toFloat(), getHeight().toFloat(), paint)
            }
        }
    }

    private inner class CoverFace(
        cover: View?,
    ) : FrameLayout(host) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val shape = android.graphics.Path()

        @JvmField var radius = 0f

        init {
            addView(cover, FrameLayout.LayoutParams(-1, -1))
        }

        override fun onSizeChanged(
            width: Int,
            height: Int,
            oldWidth: Int,
            oldHeight: Int,
        ) {
            shape.reset()
            val bounds: RectF = RectF(0f, 0f, width.toFloat(), height.toFloat())
            shape.addRoundRect(bounds, radius, radius, android.graphics.Path.Direction.CW)
        }

        override fun dispatchDraw(canvas: android.graphics.Canvas) {
            val saved: Int = canvas.save()
            canvas.clipPath(shape)
            super.dispatchDraw(canvas)
            paint.setStyle(android.graphics.Paint.Style.STROKE)
            paint.setColor(0x14ffffff)
            paint.setStrokeWidth(1.34f * getResources().getDisplayMetrics().density)
            canvas.drawPath(shape, paint)
            canvas.restoreToCount(saved)
        }
    }

    companion object {
        private val SCRIM =
            floatArrayOf(
                0f,
                .009f,
                .036f,
                .082f,
                .147f,
                .232f,
                .332f,
                .443f,
                .557f,
                .668f,
                .768f,
                .853f,
                .918f,
                .964f,
                .991f,
                1f,
            )

        @JvmStatic fun create(
            host: MainActivity,
            item: Catalog.Item,
        ): View = EntityHeaderView(host, item, null)

        @JvmStatic fun movie(
            host: MainActivity,
            item: Catalog.Item,
            facts: FilmFacts?,
        ): View = EntityHeaderView(host, item, facts)

        fun bindToolbar(
            host: MainActivity,
            toolbar: LinearLayout,
            scroll: ScrollView,
            item: Catalog.Item,
            back: View?,
            share: View?,
            close: View?,
        ) {
            val movie: Boolean = host.isVideo(item)
            toolbar.setGravity(Gravity.TOP)
            val button: Int = host.dp(40f)
            val buttonFrame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(button, button)
            val caption: TextView = TextView(host)
            caption.setId(R.id.detail_toolbar_title)
            caption.setText(item.title)
            caption.setTypeface(IosAssets.display(host, true))
            caption.setTextSize((if (movie) EntityHeaderView.movieTitleSize(item.title) else 24).toFloat())
            caption.setIncludeFontPadding(false)
            caption.setTextColor(android.graphics.Color.WHITE)
            caption.setMaxLines(if (movie) 2 else 1)
            caption.setEllipsize(TextUtils.TruncateAt.END)
            if (Build.VERSION.SDK_INT >= 28) caption.setAccessibilityHeading(true)
            val marker: View
            if (movie) {
                val barFrame: FrameLayout.LayoutParams = toolbar.getLayoutParams() as FrameLayout.LayoutParams
                val logo: String = if (scroll is MovieDetailView) scroll.titleLogo() else ""
                val hasLogo: Boolean = logo.startsWith("https://") || !PersonalCatalog.path(logo).isEmpty()
                barFrame.height = kotlin.math.max(if (hasLogo) host.dp(88f) else button, caption.getLineHeight() * 2)
                toolbar.setLayoutParams(barFrame)
                val availableWidth: Int =
                    kotlin.math.min(host.dp(1100f), host.getResources().getDisplayMetrics().widthPixels)
                val titleWidth: Int =
                    kotlin.math.max(1, kotlin.math.min(host.dp(229f), availableWidth - host.dp(126f)))
                if (hasLogo) {
                    val slot: FrameLayout = FrameLayout(host)
                    slot.addView(caption, FrameLayout.LayoutParams(-1, -2))
                    val picture: ImageView =
                        object : ImageView(host) {
                            override fun setImageBitmap(bitmap: Bitmap?) {
                                super.setImageBitmap(bitmap)
                                if (bitmap != null) caption.setVisibility(View.INVISIBLE)
                            }
                        }
                    picture.setScaleType(ImageView.ScaleType.FIT_START)
                    picture.setContentDescription(item.title)
                    slot.addView(picture, FrameLayout.LayoutParams(kotlin.math.min(host.dp(188f), titleWidth), -1))
                    toolbar.addView(slot, LinearLayout.LayoutParams(titleWidth, -1))
                    picture.post(Runnable { host.loadRemoteArtwork(logo, picture) })
                    marker = slot
                } else {
                    toolbar.addView(caption, LinearLayout.LayoutParams(titleWidth, -2))
                    marker = caption
                }
                toolbar.addView(View(host), LinearLayout.LayoutParams(0, 1, 1f))
                toolbar.addView(share, buttonFrame)
                val last: LinearLayout.LayoutParams = LinearLayout.LayoutParams(button, button)
                last.leftMargin = host.dp(6f)
                toolbar.addView(close, last)
                marker.setPivotX(0f)
                marker.setPivotY(0f)
            } else {
                toolbar.addView(back, buttonFrame)
                val summary: LinearLayout = LinearLayout(host)
                summary.setGravity(Gravity.CENTER_VERTICAL)
                val frame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, button, 1f)
                frame.leftMargin = host.dp(8f)
                toolbar.addView(summary, frame)
                val person: Boolean = item.type == "artist" || item.type == "person"
                if (!IosAssets.artworkKey(item).isEmpty() || !item.image.isEmpty()) {
                    val artwork: LinearLayout.LayoutParams = LinearLayout.LayoutParams(button, button)
                    artwork.rightMargin = host.dp(8f)
                    if ("book" == item.type) {
                        artwork.width = java.lang.Math.round(button * 2 / 3f)
                        summary.addView(BookFigure(host, host.art(item, 0f), 4f), artwork)
                    } else {
                        summary.addView(host.art(item, (if (person) 20 else 6).toFloat()), artwork)
                    }
                }
                summary.addView(caption, LinearLayout.LayoutParams(-1, -2))
                marker = summary
            }
            val update: Runnable =
                Runnable {
                    if (marker.getParent() !== toolbar) return@Runnable
                    val offset: Float = scroll.getScrollY().toFloat()
                    if (movie) {
                        val scale: Float = 1 - .3f * EntityHeaderView.clamp(offset / host.dp(240f))
                        marker.setScaleX(scale)
                        marker.setScaleY(scale)
                    } else {
                        val title: View? = scroll.findViewById<View?>(R.id.detail_entity_title)
                        val titleTop: Float = (if (title == null) 0 else (title.getParent() as View).getTop()).toFloat()
                        val reveal: Float =
                            EntityHeaderView.clamp((offset - titleTop + host.dp(22f)) / host.dp(90f))
                        marker.setAlpha(reveal)
                        marker.setTranslationY(host.dp(8f) * (1 - reveal))
                        marker.setImportantForAccessibility(
                            if (reveal == 0f) {
                                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                            } else {
                                View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                            },
                        )
                    }
                }
            scroll.setOnScrollChangeListener(View.OnScrollChangeListener { v: View?, x: Int, y: Int, oldX: Int, oldY: Int -> update.run() })
            // A restored tab may already be scrolled when this toolbar is attached.
            marker.setAlpha((if (movie) 1 else 0).toFloat())
            scroll.post(update)
        }

        private fun clamp(value: Float): Float = kotlin.math.max(0f, kotlin.math.min(1f, value))

        fun isFilmPerson(item: Catalog.Item): Boolean {
            val role: String = item.subtitle.lowercase()
            return item.type == "person" && (
                item.id.startsWith("person-") || item.id.startsWith("credit-") ||
                    role.contains(
                        "актёр",
                    ) ||
                    role.contains("актер") || role.contains("актрис") || role.contains("режисс")
            )
        }

        private fun entityTitleSize(value: String): Int {
            val size: Int = value.codePointCount(0, value.length)
            return if (size <= 14) {
                40
            } else if (size <= 24) {
                32
            } else if (size <= 40) {
                28
            } else {
                24
            }
        }

        private fun movieTitleSize(value: String): Int {
            val size: Int = value.codePointCount(0, value.length)
            return if (size <= 8) {
                40
            } else if (size <= 14) {
                32
            } else if (size <= 22) {
                28
            } else {
                24
            }
        }

        fun descriptionAfterLead(text: String): String = text.substring(EntityHeaderView.lead(text).length).trim { it <= ' ' }

        @JvmStatic fun lead(description: String): String {
            val end: Int = description.length
            for (i: Int in 0..<end) {
                val c: Char = description.get(i)
                if (c == '\n' || (
                        (c == '.' || c == '!' || c == '?' || c == '…') &&
                            (i + 1 == end || java.lang.Character.isWhitespace(description.get(i + 1)))
                    )
                ) {
                    return description.substring(0, if (c == '\n') i else i + 1)
                }
            }
            return description
        }
    }
}
