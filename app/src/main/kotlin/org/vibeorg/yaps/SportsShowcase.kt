package org.vibeorg.yaps

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.View.OnAttachStateChangeListener
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.vibeorg.yaps.SportsCalendar.Team
import org.vibeorg.yaps.SportsTvGuide.Slot
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.CompletableFuture
import java.util.function.BiConsumer
import java.util.function.IntConsumer

/** Sports filter in Kinopoisk. The same event opens from the daily list, a tournament or the promo.  */
internal class SportsShowcase(
    private val host: MainActivity,
) {
    private val ui: IosShelfUi
    private var calendar: SportsCalendar? = null
    private var selected: LocalDate? = null
    private val today: LocalDate = LocalDate.now(SportsCalendar.MOSCOW)

    init {
        ui = IosShelfUi(host)
    }

    fun addTo(column: LinearLayout) {
        column.setTag("sports-showcase")
        val progress: ProgressBar = ProgressBar(host)
        val loading: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(36f), ui.dp(36f))
        loading.gravity = Gravity.CENTER_HORIZONTAL
        loading.topMargin = ui.dp(104f)
        column.addView(progress, loading)
        CompletableFuture
            .supplyAsync<SportsCalendar?>(java.util.function.Supplier { SportsCalendar.get(host.getApplicationContext()) })
            .whenComplete(
                BiConsumer { result: SportsCalendar?, error: Throwable? ->
                    host.runOnUiThread(
                        Runnable {
                            if (host.isDestroyed()) return@Runnable
                            column.removeView(progress)
                            if (error != null) {
                                val message: TextView =
                                    ui.text("Не удалось открыть расписание", 16f, android.graphics.Color.WHITE, true)
                                message.setPadding(ui.dp(16f), ui.dp(100f), ui.dp(16f), ui.dp(16f))
                                column.addView(message)
                                return@Runnable
                            }
                            calendar = result
                            selected = today
                            build(column)
                        },
                    )
                },
            )
    }

    private fun build(body: LinearLayout) {
        val feature: SportsCalendar.Event = calendar!!.feature(today)
        val screen: Int = host.getResources().getConfiguration().screenWidthDp
        body.addView(
            hero(feature),
            LinearLayout.LayoutParams(-1, ui.dp(kotlin.math.min(420f, kotlin.math.max(350f, screen * .85f)))),
        )
        tvShelf(body)
        val events: MutableList<SportsCalendar.Event> = calendar!!.events
        val eventsHeading: String =
            if (today.isAfter(events.get(events.size - 1)!!.date)) "События сезона" else "Ближайшие события"
        eventShelf(body, eventsHeading, "upcoming", events, true)
        for (league in SportsCalendar.LEAGUES.filterNotNull()) {
            val fixtures: MutableList<SportsCalendar.Event> =
                calendar!!.league(league)
            eventShelf(body, fixtures.get(0)!!.tournament, league, fixtures, false)
            if (league == "seriea") {
                ui.heading(body, "Расписание", null, 24, 10)
                val daily: LinearLayout = ui.column()
                body.addView(daily)
                drawDay(daily)
            }
        }
    }

    private fun hero(event: SportsCalendar.Event): FrameLayout {
        val hero: FrameLayout = FrameLayout(host)
        hero.setTag("sports-promo")
        hero.setBackgroundColor(android.graphics.Color.BLACK)
        val surface: ImageView = image("poster-" + event.league + ".webp", ImageView.ScaleType.CENTER_CROP)
        surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        hero.addView(surface, FrameLayout.LayoutParams(-1, -1))
        overlay(
            hero,
            GradientDrawable.Orientation.TOP_BOTTOM,
            -0x67000000,
            0x00000000,
            0x19000000,
            -0x4d000000,
            android.graphics.Color.BLACK,
        )
        val caption: LinearLayout = ui.column()
        caption.setTag("sports-promo-caption")
        caption.setGravity(Gravity.START)
        caption.setPadding(ui.dp(16f), 0, ui.dp(16f), ui.dp(12f))
        val tournament: TextView =
            ui.text(event.sport + "  ·  " + event.tournament, 14f, IosShelfUi.DIM_TEXT, true)
        tournament.setTag("sports-promo-tournament")
        ui.lines(tournament, 1)
        caption.addView(tournament)
        val emblems: LinearLayout = marks(event, 29)
        emblems.setTag("sports-promo-marks")
        val emblemsBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, ui.dp(33f))
        emblemsBox.topMargin = ui.dp(8f)
        caption.addView(emblems, emblemsBox)
        val title: TextView =
            ui.headline(
                event.first.name + (if (event.second.name.isEmpty()) "" else "\n" + event.second.name),
                34f,
                android.graphics.Color.WHITE,
            )
        title.setTag("sports-promo-teams")
        ui.lines(title, 2)
        title.setGravity(Gravity.START or Gravity.CENTER_VERTICAL)
        title.setAutoSizeTextTypeUniformWithConfiguration(18, 34, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        caption.addView(title, LinearLayout.LayoutParams(-1, ui.dp(80f)))
        val `when`: TextView = ui.text(`when`(event), 15f, IosShelfUi.DIM_TEXT, true)
        `when`.setTag("sports-promo-time")
        `when`.setPadding(0, ui.dp(4f), 0, ui.dp(10f))
        caption.addView(`when`)
        val more: TextView =
            ui.text(
                if (event.second.name.isEmpty()) "О событии" else "О матче",
                14f,
                android.graphics.Color.BLACK,
                true,
            )
        more.setGravity(Gravity.CENTER)
        more.setBackground(pill(android.graphics.Color.WHITE, 20))
        caption.addView(more, LinearLayout.LayoutParams(ui.dp(102f), ui.dp(36f)))
        // A wrap-content column with match-parent labels otherwise collapses to the fixed button width.
        val captionBox: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.START)
        captionBox.rightMargin =
            ui.dp(kotlin.math.min(150f, host.getResources().getConfiguration().screenWidthDp * .20f))
        hero.addView(caption, captionBox)
        openOnTap(hero, event)
        return hero
    }

    private fun pill(
        color: Int,
        radius: Int,
    ): GradientDrawable {
        val shape: GradientDrawable = GradientDrawable()
        shape.setColor(color)
        shape.setCornerRadius(ui.dp(radius.toFloat()).toFloat())
        return shape
    }

    private fun overlay(
        parent: FrameLayout,
        direction: GradientDrawable.Orientation?,
        vararg stops: Int,
    ) {
        val layer: View = View(host)
        layer.setBackground(GradientDrawable(direction, stops))
        layer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        parent.addView(layer, FrameLayout.LayoutParams(-1, -1))
    }

    private fun tvShelf(parent: LinearLayout) {
        ui.heading(
            parent,
            calendar!!.television.titleAt(java.lang.System.currentTimeMillis() / 1000L),
            Runnable { this.channelsPage() },
            16,
            10,
        )
        val rail: View =
            ui.rail(
                16,
                2,
                BiConsumer { row: LinearLayout?, viewport: Float? ->
                    val width: Float =
                        IosContentLayout.peekWidth(
                            viewport!!,
                            16f,
                            if (viewport < 360) {
                                1
                            } else if (viewport < 640) {
                                2
                            } else {
                                3
                            },
                            8f,
                        )
                    for (channel: SportsTvGuide.Channel in calendar!!.television.channels) {
                        row!!.addView(channelCard(channel, width), railBox(width))
                    }
                },
            )
        rail.setTag("sports-rail-tv")
        parent.addView(rail)
    }

    private fun railBox(width: Float): LinearLayout.LayoutParams {
        val box: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(width), -2)
        box.rightMargin = ui.dp(8f)
        return box
    }

    private fun channelsPage() {
        val page: ScrollView = ScrollView(host)
        page.setTag(calendar!!.television.titleAt(java.lang.System.currentTimeMillis() / 1000L))
        val body: LinearLayout = ui.column()
        body.setPadding(ui.dp(16f), ui.dp(8f), ui.dp(16f), host.chromeClearance())
        page.addView(body)
        for (channel: SportsTvGuide.Channel in calendar!!.television.channels) {
            val row: LinearLayout = ui.row()
            row.setPadding(0, ui.dp(10f), 0, ui.dp(10f))
            row.addView(
                image(channel.image, ImageView.ScaleType.FIT_CENTER),
                LinearLayout.LayoutParams(ui.dp(66f), ui.dp(40f)),
            )
            val caption: LinearLayout = ui.column()
            caption.setPadding(ui.dp(12f), 0, 0, 0)
            row.addView(caption)
            caption.addView(ui.text(channel.name, 17f, android.graphics.Color.WHITE, true))
            val programme: Slot = channel.programmes.get(channel.index(java.lang.System.currentTimeMillis() / 1000L))
            caption.addView(ui.text(programme.title, 14f, IosShelfUi.DIM_TEXT, false))
            row.setOnClickListener(View.OnClickListener { v: View? -> channelPage(channel) })
            IosShelfUi.pressScale(row, .98f)
            body.addView(row)
            ui.divider(body, 0, 0)
        }
        host.push(page)
    }

    private fun channelCard(
        channel: SportsTvGuide.Channel,
        width: Float,
    ): LinearLayout {
        val card: LinearLayout = ui.column()
        card.setTag("sports-channel-" + channel.id)
        val face: FrameLayout = FrameLayout(host)
        val tint: Int =
            if (channel.id == "kxl") {
                -0xe6c39b
            } else if (channel.id == "match-premier") {
                -0xc7c8bb
            } else {
                -0xdad8d1
            }
        face.setBackground(pill(tint, 12))
        face.setClipToOutline(true)
        card.addView(face, LinearLayout.LayoutParams(-1, ui.dp(kotlin.math.min(width * .56f, 136f))))
        val mark: ImageView = image(channel.image, ImageView.ScaleType.FIT_CENTER)
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        face.addView(
            mark,
            FrameLayout.LayoutParams(ui.dp(kotlin.math.min(98f, width * .64f)), ui.dp(40f), Gravity.CENTER),
        )
        val track: View = View(host)
        track.setBackgroundColor(0x4dffffff)
        val trackBox: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, ui.dp(3f), Gravity.BOTTOM)
        trackBox.setMargins(ui.dp(8f), 0, ui.dp(8f), ui.dp(7f))
        face.addView(track, trackBox)
        val progress: View = View(host)
        progress.setBackgroundColor(-0x12b3c6)
        val played: FrameLayout.LayoutParams = FrameLayout.LayoutParams(0, ui.dp(3f), Gravity.BOTTOM or Gravity.START)
        played.setMargins(ui.dp(8f), 0, 0, ui.dp(7f))
        face.addView(progress, played)
        val title: TextView = ui.text("", 15f, android.graphics.Color.WHITE, true)
        title.setPadding(0, ui.dp(7f), 0, 0)
        ui.lines(title, 2)
        title.setMinLines(2)
        card.addView(title)
        val time: TextView = ui.text("", 12f, IosShelfUi.SUBTITLE, false)
        ui.lines(time, 2)
        card.addView(time)
        val bind: Runnable =
            object : Runnable {
                override fun run() {
                    val now: Long = java.lang.System.currentTimeMillis() / 1000L
                    val slot: Slot = channel.programmes.get(channel.index(now))
                    val onAir: Boolean = slot.onAir(now)
                    title.setText(slot.title)
                    time.setText((if (onAir) channel.name else slot.day()) + "  ·  " + slot.interval())
                    track.setVisibility(if (onAir) View.VISIBLE else View.GONE)
                    progress.setVisibility(if (onAir) View.VISIBLE else View.GONE)
                    if (onAir) {
                        played.width =
                            java.lang.Math.round((ui.dp(width) - ui.dp(16f)) * (now - slot.start) / (slot.end - slot.start).toFloat())
                        progress.setLayoutParams(played)
                    }
                    card.setContentDescription(channel.name + ", " + slot.title + ", " + slot.day() + ", " + slot.interval())
                    if (card.isAttachedToWindow()) {
                        card.postDelayed(
                            this,
                            60000 - java.lang.System.currentTimeMillis() % 60000,
                        )
                    }
                }
            }
        bind.run()
        card.addOnAttachStateChangeListener(
            object : OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    card.post(bind)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    card.removeCallbacks(bind)
                }
            },
        )
        card.setOnClickListener(View.OnClickListener { v: View? -> channelPage(channel) })
        IosShelfUi.pressScale(card, .98f)
        return card
    }

    private fun channelPage(channel: SportsTvGuide.Channel) {
        val list: ListView = ListView(host)
        list.setTag(channel.name)
        list.setDivider(null)
        list.setPadding(ui.dp(16f), ui.dp(4f), ui.dp(16f), host.chromeClearance())
        list.setClipToPadding(false)
        list.setAdapter(
            object : BaseAdapter() {
                override fun getCount(): Int = channel.programmes.size

                override fun getItem(i: Int): Any? = channel.programmes.get(i)

                override fun getItemId(i: Int): Long = channel.programmes.get(i).start

                override fun getView(
                    i: Int,
                    reused: View?,
                    parent: ViewGroup?,
                ): View {
                    val slot: Slot = channel.programmes.get(i)
                    val row: LinearLayout = ui.column()
                    row.setPadding(0, ui.dp(10f), 0, ui.dp(10f))
                    row.addView(ui.text(slot.day() + "  ·  " + slot.interval(), 14f, IosShelfUi.SUBTITLE, false))
                    row.addView(ui.text(slot.title, 17f, android.graphics.Color.WHITE, true))
                    return row
                }
            },
        )
        host.push(list)
        list.setSelection(channel.index(java.lang.System.currentTimeMillis() / 1000L))
    }

    private fun drawDay(body: LinearLayout) {
        body.removeAllViews()
        val first: LocalDate = today.minusDays(1)
        val days: Array<String?> = arrayOfNulls<String>(9)
        var index: Int = 0
        for (i: Int in days.indices) {
            val date: LocalDate = first.plusDays(i.toLong())
            days[i] = if (date == today) "Сегодня" else date.format(SportsShowcase.CHIP)
            if (date == selected) index = i
        }
        body.addView(
            ui.tabs(
                days,
                index,
                true,
                IntConsumer { position: Int ->
                    selected = first.plusDays(position.toLong())
                    drawDay(body)
                },
            ),
            LinearLayout.LayoutParams(-1, ui.dp(48f)),
        )
        val matches: MutableList<SportsCalendar.Event> = calendar!!.on(selected)
        val list: LinearLayout = ui.column()
        list.setTag("sports-day-" + selected)
        body.addView(list)
        for (i: Int in 0..<kotlin.math.min(4, matches.size)) list.addView(row(matches.get(i)!!))
        if (matches.isEmpty()) {
            val empty: TextView =
                ui.text("На эту дату событий в календаре нет", 15f, IosShelfUi.SUBTITLE, false)
            empty.setPadding(ui.dp(16f), ui.dp(16f), ui.dp(16f), ui.dp(12f))
            list.addView(empty)
        } else if (matches.size > 4) {
            ui.heading(
                list,
                "Все события дня",
                Runnable { openList(selected!!.format(SportsCalendar.DATE), matches, 0) },
                8,
                4,
            )
        }
    }

    private fun eventShelf(
        parent: LinearLayout,
        title: String?,
        id: String?,
        fixtures: MutableList<SportsCalendar.Event>,
        mixed: Boolean,
    ) {
        val window: MutableList<SportsCalendar.Event> =
            SportsCalendar.window(fixtures, today, 8)
        val first: Int = kotlin.math.min(fixtures.size - 1, SportsCalendar.upcoming(fixtures, today))
        ui.heading(parent, title, Runnable { openList(title, fixtures, first) }, 22, 10)
        val rail: View =
            ui.rail(
                16,
                4,
                BiConsumer { row: LinearLayout?, viewport: Float? ->
                    val width: Float = IosContentLayout.peekWidth(viewport!!, 16f, if (viewport < 520) 1 else 2, 8f)
                    for (event: SportsCalendar.Event in window) {
                        row!!.addView(
                            card(event, width, mixed),
                            railBox(width),
                        )
                    }
                },
            )
        rail.setTag("sports-rail-" + id)
        parent.addView(rail)
    }

    private fun card(
        event: SportsCalendar.Event,
        width: Float,
        mixed: Boolean,
    ): LinearLayout {
        val card: LinearLayout = ui.column()
        val panel: FrameLayout = FrameLayout(host)
        panel.setBackground(pill(SportsShowcase.ink(event.league), 15))
        panel.setClipToOutline(true)
        val height: Int = java.lang.Math.round(kotlin.math.min(172f, width * (if (mixed) .49f else .46f)))
        card.addView(panel, LinearLayout.LayoutParams(-1, ui.dp(height.toFloat())))
        if (mixed) {
            val illustration: ImageView = image("poster-" + event.league + ".webp", ImageView.ScaleType.CENTER_CROP)
            panel.addView(illustration, FrameLayout.LayoutParams(-1, -1))
            overlay(panel, GradientDrawable.Orientation.LEFT_RIGHT, -0x4d000000, 0x66000000, 0x00000000)
        } else {
            overlay(
                panel,
                GradientDrawable.Orientation.TL_BR,
                SportsShowcase.ink(event.league),
                android.graphics.Color.rgb(22, 24, 32),
            )
        }
        val stage: TextView =
            ui.text(if (mixed) event.tournament else event.round, 13f, android.graphics.Color.WHITE, true)
        stage.setPadding(ui.dp(12f), ui.dp(9f), ui.dp(12f), 0)
        panel.addView(stage, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        val markBox: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(
                -2,
                ui.dp(52f),
                if (mixed) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER,
            )
        if (mixed) markBox.leftMargin = ui.dp(12f)
        panel.addView(marks(event, if (mixed) 42 else 48), markBox)
        val date: TextView = ui.text(`when`(event), 13f, IosShelfUi.DIM_TEXT, true)
        date.setPadding(ui.dp(12f), 0, ui.dp(12f), ui.dp(9f))
        panel.addView(date, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))
        val title: TextView = ui.headline(event.title(), 18f, android.graphics.Color.WHITE)
        title.setPadding(0, ui.dp(6f), 0, 0)
        ui.lines(title, 2)
        card.addView(title)
        card.addView(
            ui.text(
                if (mixed) event.round else event.sport + "  ·  " + event.tournament,
                14f,
                IosShelfUi.SUBTITLE,
                false,
            ),
        )
        openOnTap(card, event)
        return card
    }

    private fun row(event: SportsCalendar.Event): LinearLayout {
        val row: LinearLayout = ui.row()
        row.setPadding(ui.dp(16f), ui.dp(10f), ui.dp(16f), ui.dp(10f))
        row.addView(marks(event, 28), LinearLayout.LayoutParams(ui.dp(68f), ui.dp(44f)))
        val label: LinearLayout = ui.column()
        val title: TextView = ui.text(event.title(), 16f, android.graphics.Color.WHITE, true)
        ui.lines(title, 2)
        label.addView(title)
        label.addView(ui.text(event.tournament + "  ·  " + `when`(event), 13f, IosShelfUi.SUBTITLE, false))
        row.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
        openOnTap(row, event)
        return row
    }

    private fun `when`(event: SportsCalendar.Event): String =
        event.date.format(SportsCalendar.DATE) + "  ·  " + (if (event.score.isEmpty()) event.time() else event.score)

    private fun openList(
        title: String?,
        events: MutableList<SportsCalendar.Event>,
        first: Int,
    ) {
        val list: ListView = ListView(host)
        list.setTag(title)
        list.setDivider(null)
        list.setBackgroundColor(android.graphics.Color.BLACK)
        list.setClipToPadding(false)
        list.setPadding(0, ui.dp(4f), 0, host.chromeClearance())
        list.setAdapter(
            object : BaseAdapter() {
                override fun getCount(): Int = events.size

                override fun getItem(position: Int): Any? = events.get(position)

                override fun getItemId(position: Int): Long = position.toLong()

                override fun getView(
                    position: Int,
                    convertView: View?,
                    parent: ViewGroup?,
                ): View = row(events.get(position)!!)
            },
        )
        host.push(list)
        list.setSelection(first)
    }

    private fun detail(event: SportsCalendar.Event) {
        val page: ScrollView = ScrollView(host)
        page.setTag(event.title())
        val body: LinearLayout = ui.column()
        body.setTag("sports-event")
        body.setPadding(ui.dp(16f), ui.dp(18f), ui.dp(16f), host.chromeClearance() + ui.dp(24f))
        page.addView(body)
        val league: TextView =
            ui.text(event.sport + "  ·  " + event.tournament, 16f, IosShelfUi.DIM_TEXT, true)
        body.addView(league)
        val marksBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, ui.dp(120f))
        val participants: LinearLayout = marks(event, 80)
        participants.setTag("sports-detail-marks")
        body.addView(participants, marksBox)
        val title: TextView = ui.headline(event.title(), 32f, android.graphics.Color.WHITE)
        body.addView(title)
        if (!event.score.isEmpty()) body.addView(ui.headline(event.score, 34f, android.graphics.Color.WHITE))
        body.addView(ui.text(event.status(today), 15f, IosShelfUi.DIM_TEXT, false))
        detailRow(
            body,
            "Дата",
            event.date.format(DateTimeFormatter.ofPattern("d MMMM yyyy", SportsCalendar.RU)),
        )
        detailRow(body, "Начало", event.time())
        detailRow(body, "Этап", event.round)
        if (!event.venue.isEmpty()) detailRow(body, "Место", event.venue)
        ui.heading(
            body,
            "Календарь турнира",
            Runnable {
                try {
                    host.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(event.calendarUrl)))
                } catch (missing: ActivityNotFoundException) {
                    android.widget.Toast
                        .makeText(host, "На устройстве нет браузера", android.widget.Toast.LENGTH_SHORT)
                        .show()
                }
            },
            20,
            8,
        )
        host.push(page)
    }

    private fun detailRow(
        body: LinearLayout,
        name: String?,
        value: String?,
    ) {
        val row: LinearLayout = ui.row()
        row.setPadding(0, ui.dp(14f), 0, ui.dp(14f))
        row.addView(ui.text(name, 15f, IosShelfUi.SUBTITLE, false), LinearLayout.LayoutParams(0, -2, 1f))
        val label: TextView = ui.text(value, 15f, android.graphics.Color.WHITE, true)
        label.setGravity(Gravity.END)
        row.addView(label, LinearLayout.LayoutParams(0, -2, 2f))
        body.addView(row)
        ui.divider(body, 0, 0)
    }

    private fun marks(
        event: SportsCalendar.Event,
        size: Int,
    ): LinearLayout {
        val marks: LinearLayout = ui.row()
        marks.setGravity(Gravity.CENTER)
        addMark(marks, event.first, size, event.second.name.isEmpty())
        if (!event.second.name.isEmpty()) addMark(marks, event.second, size, false)
        return marks
    }

    private fun addMark(
        row: LinearLayout,
        team: Team,
        size: Int,
        circuit: Boolean,
    ) {
        if (team.image.isEmpty()) return
        val mark: ImageView = image(team.image, ImageView.ScaleType.FIT_CENTER)
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        if (!circuit) {
            val padding: Int = ui.dp(kotlin.math.max(3f, size * .13f))
            mark.setPadding(padding, padding, padding, padding)
            val plate: GradientDrawable = pill(if (team.darkPlate) -0xc7beb2 else -0xb0b0c, size)
            plate.setStroke(kotlin.math.max(1, ui.dp(.7f)), if (team.darkPlate) -0x8e7f6e else -0x463f38)
            mark.setBackground(plate)
        }
        val box: LinearLayout.LayoutParams =
            LinearLayout.LayoutParams(ui.dp(if (circuit) size * 1.7f else size.toFloat()), ui.dp(size.toFloat()))
        if (row.getChildCount() > 0) box.leftMargin = ui.dp(5f)
        row.addView(mark, box)
    }

    private fun image(
        asset: String?,
        scale: ScaleType?,
    ): ImageView {
        var bitmap: Bitmap? = SportsShowcase.ART.get(asset)
        if (bitmap == null) {
            try {
                StockArtwork.open(host, "sports/" + asset).use { input ->
                    bitmap = BitmapFactory.decodeStream(input)
                    if (bitmap != null) SportsShowcase.ART.put(asset, bitmap)
                }
            } catch (ignored: IOException) {
                // The schedule and the team names remain available.
            }
        }
        val image: ImageView = ImageView(host)
        image.setScaleType(scale)
        image.setImageBitmap(bitmap)
        return image
    }

    private fun openOnTap(
        view: View,
        event: SportsCalendar.Event,
    ) {
        view.setContentDescription(event.title() + ", " + `when`(event))
        IosShelfUi.pressScale(view, .98f)
        view.setOnClickListener(View.OnClickListener { v: View? -> detail(event) })
    }

    companion object {
        private val CHIP: DateTimeFormatter? = DateTimeFormatter.ofPattern("d MMM", SportsCalendar.RU)
        private val ART: android.util.LruCache<String, Bitmap> =
            object : android.util.LruCache<String, Bitmap>(8 * 1024 * 1024) {
                override fun sizeOf(
                    key: String?,
                    bitmap: Bitmap,
                ): Int = bitmap.getByteCount()
            }

        private fun ink(league: String): Int {
            when (league) {
                "seriea" -> return -0xddc298
                "bundesliga" -> return -0x8bd9d7
                "nfl" -> return -0xe7c0ba
                else -> return -0x9fdbd0
            }
        }
    }
}
