package org.vibeorg.yaps

import android.app.Activity
import android.app.Dialog
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.View.OnAttachStateChangeListener
import android.view.View.OnLayoutChangeListener
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.SeekBar.OnSeekBarChangeListener
import android.widget.TextView

/** Audiobook transport. All controls observe the same decoder and persisted position as the mini player.  */
internal class AudioBookPlayer private constructor(
    private val host: MainActivity,
    private val media: MediaController,
) {
    private val ui: IosShelfUi
    private val dialog: Dialog
    private val page: FrameLayout
    private val body: LinearLayout
    private val backdrop: PlayerBackdrop
    private val cover: FrameLayout
    private val play: FrameLayout
    private val saved: FrameLayout
    private val previous: FrameLayout
    private val next: FrameLayout
    private val title: TextView
    private val author: TextView
    private val chapterTitle: TextView
    private val speed: TextView
    private val elapsed: TextView
    private val remaining: TextView
    private val seek: SeekBar
    private var displayed: Catalog.Item? = null
    private var dragging = false
    private var shownSpeed = -1f
    private var elapsedSecond = -1
    private var remainingSecond = -1

    private fun headerAction(
        asset: String?,
        label: String?,
        run: Runnable?,
    ): View {
        val button: FrameLayout = ui.icon(asset, label, 48f, 22f, android.graphics.Color.WHITE, run)
        val circle: View = View(host)
        circle.setBackground(ui.glass())
        button.addView(circle, 0, FrameLayout.LayoutParams(ui.dp(38f), ui.dp(38f), Gravity.CENTER))
        return button
    }

    private fun action(
        icon: String?,
        label: String?,
        run: Runnable,
    ): View {
        val button: LinearLayout = ui.row()
        button.setLayoutParams(LinearLayout.LayoutParams(-2, ui.dp(44f)))
        button.setContentDescription(label)
        button.setGravity(Gravity.CENTER)
        button.setBackground(ui.glass())
        button.setPadding(ui.dp(14f), 0, ui.dp(14f), 0)
        button.addView(ui.icon(icon, null, 20f, 20f, android.graphics.Color.WHITE, null))
        val text: TextView = ui.text(label, 15f, android.graphics.Color.WHITE, true)
        text.setPadding(ui.dp(6f), 0, 0, 0)
        button.addView(text)
        button.setOnClickListener(View.OnClickListener { v: View? -> run.run() })
        return button
    }

    private fun addSkip(
        transport: LinearLayout,
        seconds: Int,
    ) {
        val skip: View = AudiobookSkip(host, seconds)
        skip.setOnClickListener(View.OnClickListener { v: View? -> media.seek(media.positionMs() + seconds * 1000) })
        transport.addView(skip, LinearLayout.LayoutParams(0, ui.dp(52f), 1f))
    }

    private fun bindSaved() {
        val added: Boolean = host.isSaved(media.audiobookSelection())
        saved.setSelected(added)
        saved.setContentDescription(if (added) "Убрать из коллекции" else "Добавить в коллекцию")
        IosAssets.apply(saved.getChildAt(0) as ImageView, if (added) "iconDone" else "iconAdd")
    }

    private fun stepChapter(direction: Int) {
        val chapters: MutableList<Catalog.Item> = media.audiobookChapters()
        for (i: Int in chapters.indices) {
            if (!(chapters.get(i).key() == media.current()?.key())) continue
            val destination: Int = i + direction
            if (destination >= 0 && destination < chapters.size) media.selectAudiobookChapter(chapters.get(destination))
            break
        }
    }

    private val refresh: Runnable =
        object : Runnable {
            override fun run() {
                if (!dialog.isShowing()) return
                val now: Catalog.Item? = media.current()
                if (now == null || !("audiobook" == now.type)) {
                    dialog.dismiss()
                    return
                }
                if (displayed == null || !(now.key() == displayed!!.key())) {
                    displayed = now
                    val edition: Catalog.Item = media.audiobookEdition()
                    title.setText(edition.title)
                    author.setText(BookVersions.author(edition))
                    val chapters: MutableList<Catalog.Item> = media.audiobookChapters()
                    var index: Int = 0
                    for (i: Int in chapters.indices) if (chapters.get(i).key() == now.key()) index = i
                    chapterTitle.setText(if (chapters.size > 1) now.title + " из " + chapters.size else "Глава 1")
                    chapterTitle.setContentDescription(chapterTitle.getText())
                    previous.setEnabled(index > 0)
                    previous.setAlpha(if (index > 0) 1f else .3f)
                    next.setEnabled(index + 1 < chapters.size)
                    next.setAlpha(if (index + 1 < chapters.size) 1f else .3f)
                    bindSaved()
                    cover.removeAllViews()
                    val art: ImageView? = ui.image(edition, 16f) as ImageView?
                    cover.addView(art, FrameLayout.LayoutParams(-1, -1))
                    backdrop.bind(art, edition.key())
                }
                if (shownSpeed != media.audiobookSpeed()) {
                    shownSpeed = media.audiobookSpeed()
                    speed.setText(AudiobookSpeedPicker.label(shownSpeed))
                }
                val playing: Boolean = media.isPlaying
                val label: String = if (playing) "Пауза" else "Воспроизвести"
                if (!label.contentEquals(play.getContentDescription())) {
                    IosAssets.apply(play.getChildAt(0) as ImageView, if (playing) "iconPause" else "iconPlay")
                    play.setContentDescription(label)
                }
                if (!dragging) {
                    val duration: Int = media.durationMs()
                    val position: Int = media.positionMs()
                    seek.setEnabled(duration > 0)
                    seek.setProgress(if (duration == 0) 0 else java.lang.Math.round(position / duration.toFloat() * 1000))
                    updateTime(position, duration)
                }
                page.postDelayed(this, 250)
            }
        }

    init {
        ui = IosShelfUi(host)
        dialog = Dialog(host, android.R.style.Theme_Material_NoActionBar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        page = FrameLayout(host)
        page.setContentDescription("Плеер аудиокниги")
        backdrop = PlayerBackdrop(host, true)
        page.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
        val window: Window = dialog.getWindow()!!
        window.setStatusBarColor(android.graphics.Color.TRANSPARENT)
        window.setNavigationBarColor(android.graphics.Color.TRANSPARENT)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            window
                .getDecorView()
                .setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
        }
        val scroller: ScrollView = ScrollView(host)
        scroller.setVerticalScrollBarEnabled(false)
        scroller.setFillViewport(true)
        page.addView(scroller, FrameLayout.LayoutParams(-1, -1))
        body = ui.column()
        body.setPadding(ui.dp(24f), ui.dp(80f), ui.dp(24f), ui.dp(32f))
        body.setGravity(Gravity.CENTER_HORIZONTAL)
        scroller.addView(body)
        val headerShade: ChromeFade = ChromeFade.header(page, scroller, ui.dp(72f))
        headerShade.setBackground(backdrop.header())

        val header: LinearLayout = ui.row()
        header.setGravity(Gravity.CENTER_VERTICAL)
        header.setPadding(ui.dp(4f), 0, ui.dp(4f), 0)
        val headerBox: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, ui.dp(48f), Gravity.TOP)
        page.addView(header, headerBox)
        header.addView(headerAction("iconChevronDown", "Свернуть", Runnable { dialog.dismiss() }))
        header.addView(View(host), LinearLayout.LayoutParams(ui.dp(48f), 1))
        val captions: LinearLayout = ui.column()
        captions.setGravity(Gravity.CENTER)
        val playingNow: TextView = ui.text("Сейчас играет", 13f, IosShelfUi.SUBTITLE, false)
        val kind: TextView = ui.text("Аудиокнига", 15f, android.graphics.Color.WHITE, true)
        playingNow.setGravity(Gravity.CENTER)
        kind.setGravity(Gravity.CENTER)
        captions.addView(playingNow)
        captions.addView(kind)
        header.addView(captions, LinearLayout.LayoutParams(0, -1, 1f))
        header.addView(
            headerAction(
                "iconCastMusic",
                "Слушать на другом устройстве",
                Runnable { media.showDevices() },
            ),
        )
        header.addView(
            headerAction(
                "iconMore",
                "Ещё",
                Runnable {
                    if (displayed != null) host.showItemMenu(media.audiobookEdition(), dialog.getWindow())
                },
            ),
        )
        page.setOnApplyWindowInsetsListener(
            View.OnApplyWindowInsetsListener { v: View?, insets: android.view.WindowInsets? ->
                val top: Int = kotlin.math.max(ui.dp(12f), insets!!.getSystemWindowInsetTop())
                val left: Int = insets.getSystemWindowInsetLeft()
                val right: Int = insets.getSystemWindowInsetRight()
                headerBox.setMargins(left, top, right, 0)
                header.setLayoutParams(headerBox)
                headerShade.height(top + ui.dp(48f))
                body.setPadding(
                    left + ui.dp(24f),
                    top + ui.dp(64f),
                    right + ui.dp(24f),
                    insets.getSystemWindowInsetBottom() + ui.dp(32f),
                )
                insets
            },
        )

        cover = FrameLayout(host)
        val coverBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(244f), ui.dp(244f))
        body.addView(cover, coverBox)
        scroller.addOnLayoutChangeListener(
            OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, oldL: Int, oldT: Int, oldR: Int, oldB: Int ->
                val available: Int = kotlin.math.max(1, r - l - body.getPaddingLeft() - body.getPaddingRight())
                val side: Int =
                    kotlin.math.min(
                        available,
                        kotlin.math.max(
                            ui.dp(120f),
                            kotlin.math.min(ui.dp(390f), b - t - body.getPaddingTop() - body.getPaddingBottom() - ui.dp(290f)),
                        ),
                    )
                if (coverBox.width != side) {
                    coverBox.height = side
                    coverBox.width = coverBox.height
                    cover.setLayoutParams(coverBox)
                }
            },
        )

        title = ui.headline("", 28f, android.graphics.Color.WHITE)
        title.setGravity(Gravity.START)
        title.setPadding(0, ui.dp(24f), 0, 0)
        body.addView(title)
        author = ui.text("", 16f, IosShelfUi.SUBTITLE, false)
        author.setGravity(Gravity.START)
        author.setPadding(0, ui.dp(4f), 0, ui.dp(4f))
        body.addView(author)
        val chapterBar: LinearLayout = ui.row()
        chapterBar.setGravity(Gravity.CENTER_VERTICAL)
        previous =
            ui.icon(
                "iconNext",
                "Предыдущая глава",
                44f,
                17f,
                android.graphics.Color.WHITE,
                Runnable { stepChapter(-1) },
            )
        (previous.getChildAt(0) as ImageView).setScaleX(-1f)
        next =
            ui.icon(
                "iconNext",
                "Следующая глава",
                44f,
                17f,
                android.graphics.Color.WHITE,
                Runnable { stepChapter(1) },
            )
        chapterTitle = ui.text("", 15f, android.graphics.Color.WHITE, true)
        chapterTitle.setGravity(Gravity.CENTER)
        chapterTitle.setSingleLine(true)
        chapterTitle.setEllipsize(android.text.TextUtils.TruncateAt.END)
        chapterTitle.setOnClickListener(View.OnClickListener { v: View? -> showChapters() })
        chapterBar.addView(previous)
        chapterBar.addView(chapterTitle, LinearLayout.LayoutParams(0, ui.dp(44f), 1f))
        chapterBar.addView(next)
        body.addView(chapterBar)
        seek = PlayerTimeline.create(host, "Положение в аудиокниге", 6)
        seek.setMax(1000)
        val times: LinearLayout = ui.row()
        times.setGravity(Gravity.CENTER_VERTICAL)
        elapsed = ui.text("", 13f, IosShelfUi.SUBTITLE, false)
        remaining = ui.text("", 13f, IosShelfUi.SUBTITLE, false)
        elapsed.setFontFeatureSettings("tnum")
        remaining.setFontFeatureSettings("tnum")
        times.addView(elapsed)
        times.addView(seek, LinearLayout.LayoutParams(0, ui.dp(44f), 1f))
        times.addView(remaining)
        body.addView(times)
        seek.setOnSeekBarChangeListener(
            object : OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar: SeekBar?) {
                    dragging = true
                }

                override fun onProgressChanged(
                    bar: SeekBar?,
                    progress: Int,
                    fromUser: Boolean,
                ) {
                    if (fromUser) {
                        updateTime(
                            java.lang.Math.round(media.durationMs() * (progress / 1000f)),
                            media.durationMs(),
                        )
                    }
                }

                override fun onStopTrackingTouch(bar: SeekBar) {
                    media.seek(java.lang.Math.round(media.durationMs() * (bar.getProgress() / 1000f)))
                    dragging = false
                }
            },
        )
        val transport: LinearLayout = ui.row()
        transport.setGravity(Gravity.CENTER)
        transport.setPadding(0, ui.dp(8f), 0, 0)
        speed = ui.text("", 16f, android.graphics.Color.WHITE, true)
        speed.setGravity(Gravity.CENTER)
        speed.setContentDescription("Скорость воспроизведения")
        speed.setOnClickListener(View.OnClickListener { v: View? -> AudiobookSpeedPicker.show(host, media) })
        transport.addView(speed, LinearLayout.LayoutParams(0, ui.dp(48f), 1f))
        addSkip(transport, -5)
        play =
            ui.icon(
                "iconPlay",
                "Воспроизвести",
                60f,
                32f,
                android.graphics.Color.WHITE,
                Runnable { media.toggle() },
            )
        play.setBackground(ui.glass())
        transport.addView(play, LinearLayout.LayoutParams(ui.dp(60f), ui.dp(60f)))
        addSkip(transport, 95)
        saved =
            ui.icon(
                "iconAdd",
                "Добавить в коллекцию",
                48f,
                26f,
                android.graphics.Color.WHITE,
                Runnable {
                    host.toggleSaved(media.audiobookSelection())
                    bindSaved()
                },
            )
        transport.addView(saved, LinearLayout.LayoutParams(0, ui.dp(48f), 1f))
        body.addView(transport)
        val actions: LinearLayout = ui.row()
        actions.setGravity(Gravity.CENTER)
        actions.addView(
            action(
                "iconRead",
                "Читать",
                Runnable {
                    val print: Catalog.Item? = media.audiobookPrint()
                    media.pause()
                    dialog.dismiss()
                    print?.let(host::read)
                },
            ),
        )
        val gap: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, ui.dp(44f))
        gap.leftMargin = ui.dp(8f)
        actions.addView(action("iconList", "Оглавление", Runnable { this.showChapters() }), gap)
        val actionBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, ui.dp(44f))
        actionBox.topMargin = ui.dp(16f)
        body.addView(actions, actionBox)
        dialog.setContentView(page)
        page.addOnAttachStateChangeListener(
            object : OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}

                override fun onViewDetachedFromWindow(v: View) {
                    page.removeCallbacks(refresh)
                }
            },
        )
    }

    private fun showChapters() {
        val recorded: MutableList<Catalog.Item> = media.audiobookChapters()
        if (recorded.isEmpty()) return
        val entries: Array<ActionSheet.Entry?> =
            arrayOfNulls<ActionSheet.Entry>(recorded.size)
        for (i: Int in recorded.indices) {
            val chapter: Catalog.Item = recorded.get(i)
            entries[i] =
                ActionSheet.Entry(
                    if (chapter.key() == displayed!!.key()) "iconDone" else "iconHeadphones",
                    (i + 1).toString() + ". " + chapter.title,
                    Runnable { media.selectAudiobookChapter(chapter) },
                )
        }
        val sheet: ActionSheet = ActionSheet(host)
        val chapter: Catalog.Item? = media.current()
        if (chapter != null && !chapter.albumTitle.isEmpty() && !(chapter.albumTitle == media.audiobookEdition().title)) {
            sheet.entity(
                Catalog.Item(
                    chapter.id,
                    "audiobook",
                    "Запись «" + chapter.albumTitle + "»",
                    chapter.subtitle,
                    "",
                    chapter.image,
                    "",
                    chapter.url,
                ),
            )
        }
        sheet.group(*entries).show(dialog.getWindow())
    }

    private fun updateTime(
        position: Int,
        duration: Int,
    ) {
        val left: Int = kotlin.math.max(0, duration - position)
        if (elapsedSecond != position / 1000) {
            elapsedSecond = position / 1000
            elapsed.setText(AudioBookPlayer.clock(position))
        }
        if (remainingSecond != left / 1000) {
            remainingSecond = left / 1000
            remaining.setText("−" + AudioBookPlayer.clock(left))
        }
    }

    companion object {
        @JvmStatic fun show(
            activity: Activity?,
            media: MediaController,
        ): Dialog {
            val view: AudioBookPlayer = AudioBookPlayer((activity as MainActivity?)!!, media)
            view.dialog.show()
            view.dialog.getWindow()!!.setLayout(-1, -1)
            view.refresh.run()
            return view.dialog
        }

        private fun clock(millis: Int): String {
            val seconds: Int = kotlin.math.max(0, millis) / 1000
            return if (seconds >= 3600) {
                String.format(
                    java.util.Locale.ROOT,
                    "%d:%02d:%02d",
                    seconds / 3600,
                    seconds / 60 % 60,
                    seconds % 60,
                )
            } else {
                String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
            }
        }
    }
}
