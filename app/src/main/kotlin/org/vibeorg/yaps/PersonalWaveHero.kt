package org.vibeorg.yaps

import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.View.OnTouchListener
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.vibeorg.yaps.Artwork.Receiver
import org.vibeorg.yaps.PersonalWaveHero.PortraitMask
import org.vibeorg.yaps.ServiceView.ShaderLoop
import java.util.ArrayList
import java.util.function.IntConsumer
import java.util.function.IntFunction

/** The current track and artist above the personal station wheel.  */
internal class PersonalWaveHero(
    private val host: MainActivity,
    private val service: ServiceView,
    private var inset: Int,
    private val session: ServiceView.Session,
) : FrameLayout(host) {
    private var stations: MutableList<Catalog.Item>
    private val roots: MutableList<Catalog.Item>
    private val ancestors: MutableList<Catalog.Item> =
        ArrayList<Catalog.Item>()
    private val navigation: LinearLayout
    private val back: TextView
    private val nested: TextView
    private val replyScroll: ScrollView
    private val reply: WaveReplyView
    private var index = 0
    private val shader: ShaderLoop
    private val shaderFade: View
    private val mask: PortraitMask
    private val portrait: PersonalWaveHero.Photo
    private val name: WaveArtistTitle
    private val cover: FrameLayout
    private val mini: FrameLayout
    private val trackName: TextView
    private val caption: TextView
    private val empty: TextView
    private val play: ImageView
    private var drum: StationDrum? = null
    private var station: Catalog.Item? = null
    private var track: Catalog.Item? = null
    private var imageVisible = false
    private var cutout = false
    private var requestedPhoto: String? = ""
    private var shownPlaying: Boolean? = null

    init {
        roots = host.personalStations() ?: mutableListOf()
        stations = roots
        val ui: IosShelfUi = IosShelfUi(host)
        shader = ShaderLoop(host)
        shader.setId(R.id.service_wave_shader)
        addView(shader)
        shaderFade = View(host)
        shaderFade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        shaderFade.setBackground(
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0, 0, 0x22000000, -0x78000000, android.graphics.Color.BLACK),
            ),
        )
        addView(shaderFade)
        mask = PortraitMask(host)
        addView(mask)
        portrait = Photo()
        mask.addView(portrait)
        mask.setOnTouchListener(
            object : OnTouchListener {
                var x: Float = 0f
                var y: Float = 0f

                override fun onTouch(
                    v: View,
                    event: MotionEvent,
                ): Boolean {
                    if (track == null) return false
                    when (event.getActionMasked()) {
                        MotionEvent.ACTION_DOWN -> {
                            x = event.getX()
                            y = event.getY()
                            return true
                        }

                        MotionEvent.ACTION_UP -> {
                            val dx: Float = event.getX() - x
                            val dy: Float = event.getY() - y
                            if (kotlin.math.abs(dx) >
                                kotlin.math.max(
                                    host.dp(36f).toFloat(),
                                    kotlin.math.abs(dy),
                                )
                            ) {
                                stepTrack(if (dx < 0) 1 else -1)
                            } else if (kotlin.math.hypot(dx.toDouble(), dy.toDouble()) <
                                android.view.ViewConfiguration
                                    .get(
                                        host,
                                    ).getScaledTouchSlop()
                            ) {
                                v.performClick()
                            }
                            return true
                        }

                        else -> {
                            return true
                        }
                    }
                }
            },
        )
        mask.setOnClickListener(View.OnClickListener { v: View? -> openArtist() })
        name = WaveArtistTitle(host)
        name.setId(R.id.wave_artist_name)
        addView(name)
        name.setOnClickListener(View.OnClickListener { v: View? -> openArtist() })
        caption = ui.text("Артист", 15f, -0x40000001, false)
        caption.setGravity(Gravity.CENTER)
        addView(caption)
        cover = FrameLayout(host)
        cover.setContentDescription("Открыть плеер")
        cover.setOnClickListener(View.OnClickListener { v: View? -> openPlayer() })
        addView(cover)
        mini = FrameLayout(host)
        mini.setBackground(ui.capsule(0x14ffffff, 28f))
        mini.setOnClickListener(View.OnClickListener { v: View? -> openPlayer() })
        trackName = ui.text("", 17f, android.graphics.Color.WHITE, true)
        trackName.setGravity(Gravity.CENTER_VERTICAL)
        trackName.setSingleLine()
        trackName.setEllipsize(TextUtils.TruncateAt.END)
        val textBox: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -1)
        textBox.setMargins(host.dp(20f), 0, host.dp(60f), 0)
        mini.addView(trackName, textBox)
        play = ImageView(host)
        play.setId(R.id.service_my_vibe_play)
        play.setScaleType(ImageView.ScaleType.FIT_CENTER)
        val pad: Int = host.dp(16f)
        play.setPadding(pad, pad, pad, pad)
        play.setOnClickListener(View.OnClickListener { v: View? -> host.playStation(station) })
        mini.addView(play, FrameLayout.LayoutParams(host.dp(56f), -1, Gravity.RIGHT))
        addView(mini)
        empty = ui.headline("", 24f, android.graphics.Color.WHITE)
        empty.setGravity(Gravity.CENTER)
        addView(empty)

        replyScroll = ScrollView(host)
        replyScroll.setVerticalScrollBarEnabled(false)
        reply = WaveReplyView(host)
        replyScroll.addView(reply, FrameLayout.LayoutParams(-1, -2))
        addView(replyScroll)
        navigation = ui.row()
        navigation.setId(R.id.wave_contexts)
        navigation.setGravity(Gravity.CENTER)
        back = navButton(ui, "Назад", Runnable { this.leaveContext() })
        nested = navButton(ui, "Ещё станции", Runnable { this.enterContext() })
        navigation.addView(back)
        navigation.addView(nested)
        addView(navigation)
        for (id: String? in ArrayList<String?>(session.personalPath)) {
            val parent: Catalog.Item? = PersonalWaveHero.item(stations, id)
            if (parent == null || children(parent).isEmpty()) break
            ancestors.add(parent)
            stations = children(parent)
        }
        rememberPath()
        val initial: Int =
            if (ancestors.isEmpty()) {
                session.stationIndex
            } else {
                PersonalWaveHero.indexOf(
                    stations,
                    session.nestedSelection,
                )
            }
        setPhotoVisible(false)
        rebuildDrum(initial)
    }

    private fun navButton(
        ui: IosShelfUi,
        label: String?,
        action: Runnable,
    ): TextView {
        val button: TextView = ui.text(label, 14f, android.graphics.Color.WHITE, true)
        button.setGravity(Gravity.CENTER)
        button.setPadding(host.dp(12f), 0, host.dp(12f), 0)
        button.setOnClickListener(View.OnClickListener { v: View? -> action.run() })
        button.setBackground(ui.capsule(0x21ffffff, 20f))
        val slot: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, -1)
        slot.setMargins(host.dp(2f), 0, host.dp(2f), 0)
        button.setLayoutParams(slot)
        return button
    }

    private fun children(parent: Catalog.Item?): MutableList<Catalog.Item> {
        if (parent == null) return mutableListOf<Catalog.Item>()
        val eligible: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>(host.personalNestedStations(parent))
        eligible.removeIf { value: Catalog.Item? ->
            value!!.key() == parent.key() || PersonalWaveHero.item(
                ancestors,
                value.id,
            ) != null
        }
        return eligible
    }

    private fun rememberPath() {
        session.personalPath.clear()
        for (ancestor: Catalog.Item in ancestors) session.personalPath.add(ancestor.id)
    }

    private fun enterContext() {
        val next: MutableList<Catalog.Item> = children(station)
        if (next.isEmpty()) return
        ancestors.add(station!!)
        rememberPath()
        stations = next
        rebuildDrum(0)
    }

    private fun leaveContext() {
        if (ancestors.isEmpty()) return
        val previous: Catalog.Item = ancestors.removeAt(ancestors.size - 1)
        rememberPath()
        stations = if (ancestors.isEmpty()) roots else children(ancestors.get(ancestors.size - 1))
        rebuildDrum(PersonalWaveHero.indexOf(stations, previous.id))
    }

    private fun rebuildDrum(initial: Int) {
        if (drum != null) removeView(drum)
        index = kotlin.math.max(0, kotlin.math.min(stations.size - 1, initial))
        drum =
            if (stations.isEmpty()) {
                null
            } else {
                StationDrum(
                    host,
                    stations.size,
                    index,
                    IntFunction { i: Int -> service.stationPetal(WaveStation.personal(stations.get(i), i)) },
                    IntConsumer { index: Int -> this.select(index) },
                    IntConsumer { i: Int -> host.playStation(stations.get(i)) },
                )
            }
        if (drum != null) {
            drum!!.setId(R.id.service_vibe_drum)
            addView(drum)
        }
        select(index)
    }

    fun setStatusInset(inset: Int) {
        if (this.inset != inset) {
            this.inset = inset
            requestLayout()
        }
    }

    private fun select(index: Int) {
        this.index = index
        val selected: Catalog.Item? = if (stations.isEmpty()) null else stations.get(index)
        if (selected != station) bindTrack(null)
        station = selected
        if (ancestors.isEmpty()) {
            session.stationIndex = index
        } else {
            session.nestedSelection = if (station == null) "" else station!!.id
        }
        val more: Boolean = !children(station).isEmpty()
        back.setVisibility(if (ancestors.isEmpty()) View.GONE else View.VISIBLE)
        nested.setVisibility(if (more) View.VISIBLE else View.GONE)
        navigation.setVisibility(if (more || !ancestors.isEmpty()) View.VISIBLE else View.GONE)
        updatePlayback(host.chromeMusic(), host.chromeMusicPlaying())
    }

    fun updatePlayback(
        active: Catalog.Item?,
        playing: Boolean,
    ) {
        val tracks: MutableList<Catalog.Item> =
            if (station == null) mutableListOf<Catalog.Item>() else host.personalStationTracks(station) ?: mutableListOf()
        val current: Boolean = station != null && host.isCurrentStation(station)
        val next: Catalog.Item? =
            if (current && active != null && "track" == active.type) {
                active
            } else {
                if (tracks.isEmpty()) {
                    null
                } else {
                    tracks.get(0)
                }
            }
        if (track != next && (track == null || next == null || !(track!!.key() == next.key()))) bindTrack(next)
        val haveTrack: Boolean = next != null
        empty.setText(if (station == null) "Пока нет станций" else "В станции пока нет треков")
        empty.setVisibility(if (haveTrack) View.GONE else View.VISIBLE)
        cover.setVisibility(if (haveTrack) View.VISIBLE else View.GONE)
        mini.setVisibility(if (haveTrack) View.VISIBLE else View.GONE)
        name.setVisibility(if (haveTrack) View.VISIBLE else View.GONE)
        caption.setVisibility(if (haveTrack && !imageVisible && !next.subtitle.isEmpty()) View.VISIBLE else View.GONE)
        val audible: Boolean = playing && current
        if (shownPlaying == null || shownPlaying != audible) {
            shownPlaying = audible
            IosAssets.apply(play, if (audible) "iconPause" else "iconPlay")
            play.setContentDescription(if (audible) "Пауза" else "Слушать Мою волну")
        }
    }

    private fun bindTrack(next: Catalog.Item?) {
        track = next
        reply.bind(next)
        replyScroll.setVisibility(reply.getVisibility())
        cover.removeAllViews()
        requestedPhoto = ""
        portrait.setTag(null)
        portrait.setImageDrawable(null)
        setPhotoVisible(false)
        if (next == null) return
        name.setText(next.subtitle)
        name.setEnabled(!next.artistId.isEmpty())
        trackName.setText(
            next.title.replaceFirst(
                "(?iu)\\s*[\\[(](?:feat\\.?|ft\\.?)\\s+[^\\])]+[\\])]$".toRegex(),
                "",
            ),
        )
        mini.setContentDescription("Открыть плеер · " + trackName.getText())
        val artwork: View = host.art(next, 10f)
        cover.addView(artwork, FrameLayout.LayoutParams(-1, -1))
        val bucket: String = if (next.waveBucket.isEmpty()) station!!.waveBucket else next.waveBucket
        val base: Int = WaveStation.personal(station!!, index).fill
        if (!bucket.isEmpty()) {
            tint(android.graphics.Color.parseColor(bucket))
        } else if (artwork is ImageView) {
            ArtworkColor.bind(
                artwork,
                base,
                IntConsumer { color: Int ->
                    if (track == next) tint(color)
                },
            )
        } else {
            tint(base)
        }
        requestPhoto(if (!next.waveCutout.isEmpty()) next.waveCutout else next.artistImage, !next.waveCutout.isEmpty())
    }

    private fun tint(bucket: Int) {
        name.setTextColor(PersonalWaveHero.artistInk(bucket))
        // Keep the original animation's changing luminance while applying the selected context hue.
        val matrix: FloatArray = FloatArray(20)
        val channels: IntArray =
            intArrayOf(
                android.graphics.Color.red(bucket),
                android.graphics.Color.green(bucket),
                android.graphics.Color.blue(bucket),
            )
        for (i: Int in channels.indices) {
            val strength: Float = (.16f + .84f * channels[i] / 255f) * 1.7f
            matrix[i * 5] = .2126f * strength
            matrix[i * 5 + 1] = .7152f * strength
            matrix[i * 5 + 2] = .0722f * strength
        }
        matrix[18] = 1f
        val shaderPaint: android.graphics.Paint = android.graphics.Paint()
        shaderPaint.setColorFilter(android.graphics.ColorMatrixColorFilter(matrix))
        shader.setLayerPaint(shaderPaint)
        setBackground(
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    android.graphics.Color.rgb(
                        android.graphics.Color.red(bucket) * 42 / 100,
                        android.graphics.Color.green(bucket) * 42 / 100,
                        android.graphics.Color.blue(bucket) * 42 / 100,
                    ),
                    android.graphics.Color.rgb(
                        android.graphics.Color.red(bucket) / 6,
                        android.graphics.Color.green(bucket) / 6,
                        android.graphics.Color.blue(bucket) / 6,
                    ),
                    android.graphics.Color.BLACK,
                ),
            ),
        )
    }

    private fun requestPhoto(
        url: String,
        isolated: Boolean,
    ) {
        requestedPhoto = url
        cutout = isolated
        val outline: GradientDrawable = GradientDrawable()
        outline.setShape(if (isolated) GradientDrawable.RECTANGLE else GradientDrawable.OVAL)
        outline.setColor(android.graphics.Color.TRANSPARENT)
        portrait.setBackground(outline)
        portrait.setClipToOutline(!isolated)
        portrait.setScaleType(if (isolated) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP)
        if (!url.isEmpty()) {
            portrait.post(
                Runnable {
                    if (url == requestedPhoto) host.loadRemoteArtwork(url, portrait)
                },
            )
        }
    }

    private fun setPhotoVisible(visible: Boolean) {
        imageVisible = visible
        mask.setVisibility(if (visible) View.VISIBLE else View.INVISIBLE)
        caption.setVisibility(if (!visible && track != null && !track!!.subtitle.isEmpty()) View.VISIBLE else View.GONE)
        shader.setAlpha(if (visible) .68f else .31f)
        requestLayout()
    }

    private fun openArtist() {
        if (track == null || track!!.artistId.isEmpty()) return
        host.openPersonalArtist(track)
    }

    private fun openPlayer() {
        if (track == null) return
        if (!host.isCurrentStation(station)) host.playStation(station)
        if (host.isCurrentStation(station)) host.openChromePlayer()
    }

    private fun stepTrack(direction: Int) {
        if (!host.isCurrentStation(station)) host.playStation(station)
        if (host.isCurrentStation(station)) host.stepChromeTrack(direction)
    }

    private inner class Photo :
        ImageView(this@PersonalWaveHero.host),
        Receiver {
        init {
            setId(R.id.wave_artist_photo)
        }

        override fun setImageDrawable(image: Drawable?) {
            super.setImageDrawable(image)
            if (image != null) setPhotoVisible(true)
        }

        override fun artworkUnavailable() {
            if (cutout && track != null && !track!!.artistImage.isEmpty() && !(track!!.artistImage == requestedPhoto)) {
                requestPhoto(
                    track!!.artistImage,
                    false,
                )
            } else {
                setPhotoVisible(false)
            }
        }
    }

    private class PortraitMask(
        context: MainActivity,
    ) : FrameLayout(context) {
        private val fade = android.graphics.Paint()
        private val fadeHeight: Int

        init {
            fadeHeight = context.dp(56f)
            fade.setXfermode(PorterDuffXfermode(PorterDuff.Mode.DST_IN))
        }

        override fun onSizeChanged(
            w: Int,
            h: Int,
            oldW: Int,
            oldH: Int,
        ) {
            super.onSizeChanged(w, h, oldW, oldH)
            if (h > 0) {
                fade.setShader(
                    android.graphics.LinearGradient(
                        0f,
                        kotlin.math.max(0, h - fadeHeight).toFloat(),
                        0f,
                        h.toFloat(),
                        android.graphics.Color.WHITE,
                        android.graphics.Color.TRANSPARENT,
                        Shader.TileMode.CLAMP,
                    ),
                )
            }
        }

        override fun dispatchDraw(canvas: android.graphics.Canvas) {
            val layer: Int = canvas.saveLayer(0f, 0f, getWidth().toFloat(), getHeight().toFloat(), null)
            super.dispatchDraw(canvas)
            canvas.drawRect(
                0f,
                kotlin.math.max(0, getHeight() - fadeHeight).toFloat(),
                getWidth().toFloat(),
                getHeight().toFloat(),
                fade,
            )
            canvas.restoreToCount(layer)
        }
    }

    private fun box(
        v: View,
        width: Int,
        height: Int,
        left: Int,
        top: Int,
    ) {
        val lp: FrameLayout.LayoutParams = v.getLayoutParams() as FrameLayout.LayoutParams
        lp.width = kotlin.math.max(1, width)
        lp.height = kotlin.math.max(1, height)
        lp.leftMargin = left
        lp.topMargin = top
    }

    private fun measureCompact(
        w: Int,
        h: Int,
        top: Int,
        drumTop: Int,
        desiredReply: Int,
    ) {
        val edge: Int = host.dp(16f)
        val gap: Int = host.dp(6f)
        val navHeight: Int = if (navigation.getVisibility() == View.VISIBLE) host.dp(32f) else 0
        val navTop: Int = drumTop - navHeight
        val rowHeight: Int = host.dp(44f)
        val space: Int = kotlin.math.max(0, navTop - top)
        // Share one transport row between cover and mini-player when stacking would hide the wheel.
        val replyHeight: Int =
            kotlin.math.min(desiredReply, kotlin.math.max(host.dp(36f), space - host.dp(64f) - rowHeight - 3 * gap))
        val rowTop: Int = navTop - gap - rowHeight - (if (desiredReply > 0) replyHeight + gap else 0)
        val artistHeight: Int = kotlin.math.max(1, rowTop - top - gap)
        val artSize: Int = kotlin.math.min(host.dp(136f), artistHeight)
        val nameHeight: Int = kotlin.math.min(host.dp(64f), artistHeight)
        val shaderSize: Int = kotlin.math.max(w, h)
        box(shader, shaderSize, shaderSize, (w - shaderSize) / 2, (h - shaderSize) / 2)
        box(shaderFade, w, h, 0, 0)
        box(mask, w, artistHeight, 0, top)
        box(portrait, artSize, artSize, (w - artSize) / 2, artistHeight - artSize)
        box(name, w - 2 * edge, nameHeight, edge, top)
        val secondary: Boolean =
            track != null && !imageVisible && !track!!.subtitle.isEmpty() && artistHeight >= nameHeight + host.dp(20f)
        caption.setVisibility(if (secondary) View.VISIBLE else View.GONE)
        box(caption, w, host.dp(20f), 0, top + nameHeight)
        box(cover, rowHeight, rowHeight, edge, rowTop)
        box(mini, w - 2 * edge - rowHeight - gap, rowHeight, edge + rowHeight + gap, rowTop)
        box(replyScroll, w - 2 * edge, replyHeight, edge, rowTop + rowHeight + gap)
        box(navigation, w, navHeight, 0, navTop)
        box(empty, w - 2 * edge, artistHeight, edge, top)
        if (drum != null) box(drum!!, w, host.dp(278f), 0, drumTop)
    }

    override fun onMeasure(
        widthSpec: Int,
        heightSpec: Int,
    ) {
        val w: Int = MeasureSpec.getSize(widthSpec)
        val h: Int = MeasureSpec.getSize(heightSpec)
        val top: Int = inset + host.dp(56f)
        var drumY: Int = kotlin.math.max(top + host.dp(208f), h - host.chromeClearance() - host.dp(170f))
        val navHeight: Int = if (navigation.getVisibility() == View.VISIBLE) host.dp(36f) else 0
        val replyWidth: Int = kotlin.math.max(1, w - host.dp(32f))
        val desiredReply: Int = reply.desiredHeight(replyWidth)
        val chromeTop: Int = h - host.chromeClearance()
        val maxDrumTop: Int = chromeTop - host.dp(140f) // 74dp to the caption + up to three lines and a gap.
        if (h > w && maxDrumTop - top < host.dp(206f) + desiredReply + navHeight) {
            measureCompact(w, h, top, maxDrumTop, desiredReply)
            super.onMeasure(widthSpec, heightSpec)
            return
        }
        caption.setVisibility(if (track != null && !imageVisible && !track!!.subtitle.isEmpty()) View.VISIBLE else View.GONE)
        // A long, expanded reply remains scrollable on compact screens.
        val replyHeight: Int = kotlin.math.min(desiredReply, kotlin.math.max(host.dp(76f), (drumY - top) / 2))
        val replyReserve: Int = if (replyHeight > 0) replyHeight + host.dp(12f) else 0
        drumY = kotlin.math.max(drumY, top + host.dp(206f) + replyReserve + navHeight)
        val available: Int = drumY - top - replyReserve - navHeight
        val coverSize: Int = kotlin.math.max(host.dp(52f), kotlin.math.min(host.dp(96f), available / 4))
        val miniHeight: Int = kotlin.math.min(host.dp(56f), kotlin.math.max(host.dp(44f), available / 4))
        val coverY: Int =
            top +
                kotlin.math.min(
                    host.dp((if (imageVisible) 208 else 214).toFloat()),
                    available - coverSize - miniHeight - host.dp(20f),
                )
        val maskHeight: Int = kotlin.math.max(host.dp(72f), coverY - top + coverSize - host.dp(12f))
        val photoSize: Int = kotlin.math.min(w - host.dp(32f), kotlin.math.min(host.dp(290f), maskHeight))
        val nameHeight: Int =
            if (imageVisible) {
                host.dp(64f)
            } else {
                kotlin.math.min(
                    host.dp(190f),
                    kotlin.math.max(host.dp(64f), coverY - top - host.dp(26f)),
                )
            }
        val miniWidth: Int =
            kotlin.math.min(w - host.dp(32f), host.dp((if (imageVisible) 320 else 338).toFloat()))
        val shaderSize: Int = kotlin.math.max(w, h)
        box(shader, shaderSize, shaderSize, (w - shaderSize) / 2, (h - shaderSize) / 2)
        box(shaderFade, w, h, 0, 0)
        box(mask, w, maskHeight, 0, top)
        box(portrait, photoSize, photoSize, (w - photoSize) / 2, kotlin.math.min(host.dp(40f), maskHeight / 6))
        box(name, w - host.dp(32f), nameHeight, host.dp(16f), top)
        box(caption, w, host.dp(22f), 0, top + nameHeight)
        box(cover, coverSize, coverSize, (w - coverSize) / 2, coverY)
        box(mini, miniWidth, miniHeight, (w - miniWidth) / 2, coverY + coverSize + host.dp(12f))
        val miniBottom: Int = coverY + coverSize + host.dp(12f) + miniHeight
        box(replyScroll, replyWidth, replyHeight, host.dp(16f), miniBottom + host.dp(12f))
        box(navigation, w, navHeight, 0, drumY - navHeight)
        box(empty, w - host.dp(32f), maskHeight, host.dp(16f), top)
        if (drum != null) box(drum!!, w, host.dp(278f), 0, drumY)
        super.onMeasure(widthSpec, heightSpec)
    }

    companion object {
        private fun item(
            items: MutableList<Catalog.Item>,
            id: String?,
        ): Catalog.Item? {
            for (value: Catalog.Item in items) if (value.id == id) return value
            return null
        }

        private fun indexOf(
            items: MutableList<Catalog.Item>,
            id: String?,
        ): Int {
            for (i: Int in items.indices) if (items.get(i).id == id) return i
            return 0
        }

        /** Preserve the bucket's hue and HSL saturation, replacing only lightness with .95.  */
        @JvmStatic fun artistInk(bucket: Int): Int {
            val r: Float = android.graphics.Color.red(bucket) / 255f
            val g: Float = android.graphics.Color.green(bucket) / 255f
            val b: Float = android.graphics.Color.blue(bucket) / 255f
            val max: Float = kotlin.math.max(r, kotlin.math.max(g, b))
            val min: Float = kotlin.math.min(r, kotlin.math.min(g, b))
            val delta: Float = max - min
            if (delta == 0f) return android.graphics.Color.rgb(242, 242, 242)
            val lightness: Float = (max + min) / 2
            val chroma: Float = .1f * delta / (1f - kotlin.math.abs(2 * lightness - 1))
            val offset: Float = .95f - chroma / 2
            return android.graphics.Color.rgb(
                java.lang.Math.round(255 * (offset + chroma * (r - min) / delta)),
                java.lang.Math.round(255 * (offset + chroma * (g - min) / delta)),
                java.lang.Math.round(255 * (offset + chroma * (b - min) / delta)),
            )
        }
    }
}
