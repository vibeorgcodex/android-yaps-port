package org.vibeorg.yaps

import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.View.OnLayoutChangeListener
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Profile hero, widgets, and islands from ProfileScreen.swift.  */
internal class ProfileView private constructor(
    private val host: MainActivity,
    back: Runnable,
    settings: Runnable?,
) : FrameLayout(host) {
    private val ui: IosShelfUi
    private val page: LinearLayout
    private val close: FrameLayout
    private val search: FrameLayout
    private val header: ChromeFade
    private val background: BackdropSource
    private val glow: ImageView
    private val scroll: ScrollView

    init {
        ui = IosShelfUi(host)
        setLayoutDirection(View.LAYOUT_DIRECTION_LTR)
        setTag("Профиль")
        setBackgroundColor(android.graphics.Color.BLACK)

        scroll = ScrollView(host)
        scroll.setVerticalScrollBarEnabled(false)
        addView(scroll, FrameLayout.LayoutParams(-1, -1))
        val content: FrameLayout = FrameLayout(host)
        scroll.addView(content, FrameLayout.LayoutParams(-1, -2))

        background = BackdropSource(host)
        glow = ImageView(host)
        glow.setImageResource(R.drawable.profile_glow)
        glow.setScaleType(ImageView.ScaleType.FIT_XY)
        glow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        background.addView(
            glow,
            FrameLayout.LayoutParams(host.dp(580f), host.dp(685f), Gravity.TOP or Gravity.CENTER_HORIZONTAL),
        )
        content.addView(background, FrameLayout.LayoutParams(-1, host.dp(600f)))
        page = ui.column()
        content.addView(page, FrameLayout.LayoutParams(-1, -2))
        page.addView(hero(), LinearLayout.LayoutParams(-1, host.dp(183f)))
        widgets(page)
        if (!host.isDemoMode) {
            addIsland(
                page,
                arrayOf<String>("iconSettings"),
                arrayOf<String>("Дебаг меню"),
                arrayOf<String>(""),
                arrayOf(Runnable { host.showDeveloperMenu() }),
            )
        }
        addIsland(
            page,
            arrayOf<String>("iconSubscriptions", "iconTvKinopoisk"),
            arrayOf<String>("Подписка", "Смотрите и слушайте на ТВ"),
            arrayOf<String>(
                if (host.isDemoMode || host.usesPersonalCatalog()) "" else "Активна до 29 декабря 2026",
                "",
            ),
            arrayOf<Runnable?>(null, null),
        )
        addIsland(
            page,
            arrayOf<String>("iconSettings", "iconComment", "iconInfo", "iconExit"),
            arrayOf<String>("Настройки", "Чат с поддержкой", "О приложении", "Выйти"),
            arrayOf<String>("", "", "", ""),
            arrayOf<Runnable?>(
                settings,
                null,
                Runnable { SettingsMenuView.showAbout(host, back) },
                null,
            ),
        )

        header = ChromeFade.header(this, scroll, host.dp(40f))
        close = ui.backButton(back)
        val backParams: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(host.dp(40f), host.dp(40f), Gravity.START or Gravity.TOP)
        backParams.leftMargin = host.dp(16f)
        addView(close, backParams)
        search =
            ui.icon(
                "iconSearch",
                "Поиск",
                40f,
                24f,
                android.graphics.Color.WHITE,
                Runnable { host.showChromeSearch() },
            )
        search.setId(R.id.profile_search_button)
        search.setBackground(ui.glass())
        val searchParams: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(host.dp(40f), host.dp(40f), Gravity.END or Gravity.TOP)
        searchParams.rightMargin = host.dp(16f)
        addView(search, searchParams)
        setTopInset(host.entitySafeTop())
    }

    fun setTopInset(inset: Int) {
        page.setPadding(host.dp(16f), inset, host.dp(16f), host.dp(24f) + host.bottomSafeInset())
        glow.setTranslationY((inset - host.dp((54 + 176).toFloat())).toFloat())
        val params: FrameLayout.LayoutParams = close.getLayoutParams() as FrameLayout.LayoutParams
        if (params.topMargin != inset) {
            params.topMargin = inset
            close.setLayoutParams(params)
            val searchParams: FrameLayout.LayoutParams = search.getLayoutParams() as FrameLayout.LayoutParams
            searchParams.topMargin = inset
            search.setLayoutParams(searchParams)
        }
        header.height(inset + host.dp(40f))
    }

    private fun hero(): View {
        val hero: FrameLayout = FrameLayout(host)
        place(hero, icon("profileAvatarRing"), 115.741f, 115.741f, 0f, 10.63f)
        place(hero, host.profileAvatar(46f), 90.67f, 90.67f, 0f, 23.165f)
        val edit: FrameLayout = FrameLayout(host)
        edit.addView(icon("profilePencilCircle"), FrameLayout.LayoutParams(-1, -1))
        val pencil: ImageView = icon("iconPencil")
        pencil.setColorFilter(0x66ffffff, android.graphics.PorterDuff.Mode.SRC_IN)
        edit.addView(pencil, FrameLayout.LayoutParams(host.dp(16f), host.dp(16f), Gravity.CENTER))
        edit.setContentDescription("Изменить профиль")
        edit.setOnClickListener(
            View.OnClickListener { view: View? ->
                view!!.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            },
        )
        place(hero, edit, 30.35f, 30.35f, 39.09f, 87.41f)

        val points: FrameLayout = FrameLayout(host)
        points.setClipChildren(false)
        hero.setClipChildren(false)
        val bubble: ImageView = ImageView(host)
        bubble.setImageResource(R.drawable.profile_points)
        bubble.setScaleType(ImageView.ScaleType.FIT_XY)
        bubble.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        points.addView(bubble, FrameLayout.LayoutParams(host.dp(81f), host.dp(80f), Gravity.CENTER))
        val balance: LinearLayout = LinearLayout(host)
        balance.setGravity(Gravity.CENTER)
        balance.addView(
            text(
                if (host.isDemoMode || host.usesPersonalCatalog()) "0" else "617",
                17.43f,
                android.graphics.Color.WHITE,
                true,
            ),
        )
        val pointsIcon: ImageView = icon("iconPlusPoints")
        pointsIcon.setColorFilter(android.graphics.Color.WHITE)
        val pointsIconFrame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(host.dp(13f), host.dp(13f))
        pointsIconFrame.leftMargin = host.dp(3f)
        balance.addView(pointsIcon, pointsIconFrame)
        points.addView(balance, FrameLayout.LayoutParams(-1, -1))
        place(hero, points, 61f, 59.948f, -95f, 36.46f)
        val pointsLabel: TextView = text("Баллы", 11f, 0x66ffffff, false)
        pointsLabel.setGravity(Gravity.CENTER)
        place(hero, pointsLabel, 62f, 14f, -96f, 100f)
        val name: TextView =
            text(
                if (host.usesPersonalCatalog()) {
                    host.personalName()
                } else if (host.isDemoMode) {
                    "Пользователь"
                } else {
                    "Джет Ли Виноградов"
                },
                24f,
                android.graphics.Color.WHITE,
                true,
            )
        name.setGravity(Gravity.CENTER)
        place(hero, name, 290f, 29f, 0f, 142f)
        return hero
    }

    private fun widgets(page: LinearLayout) {
        val family: FrameLayout = widgetFrame()
        page.addView(family, LinearLayout.LayoutParams(-1, -2))
        val familyLabel: LinearLayout = ui.column()
        familyLabel.addView(text("Семейная группа", 13f, android.graphics.Color.WHITE, false))
        familyLabel.addView(widgetSubtitle("Пригласите близких, это бесплатно"))
        val label: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-2, -2)
        label.topMargin = host.dp(12f)
        label.leftMargin = label.topMargin
        family.addView(familyLabel, label)
        val add: View = widgetButton("Добавить")
        family.addView(add, FrameLayout.LayoutParams(-2, host.dp(32f)))
        val avatars: FrameLayout = FrameLayout(host)
        avatars.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        family.addView(avatars, FrameLayout.LayoutParams(1, 1))
        for (i: Int in 0..2) addAvatarPlaceholder(avatars)
        family.addOnLayoutChangeListener(
            OnLayoutChangeListener {
                v: View?,
                left: Int,
                top: Int,
                right: Int,
                bottom: Int,
                oldLeft: Int,
                oldTop: Int,
                oldRight: Int,
                oldBottom: Int,
                ->
                val width: Int = right - left
                if (width == oldRight - oldLeft) return@OnLayoutChangeListener
                val pad: Int = host.dp(12f)
                val gap: Int = host.dp(8f)
                val height: Int = java.lang.Math.round(width * 167f / 343f)
                val columns: Int = width - 2 * pad - gap
                val textWidth: Int = java.lang.Math.round(columns * .6f)
                setHeight(family, height)
                val copy: FrameLayout.LayoutParams = familyLabel.getLayoutParams() as FrameLayout.LayoutParams
                copy.width = textWidth
                familyLabel.setLayoutParams(copy)
                layoutAt(add, -2, host.dp(32f), pad, height / 2)
                val scale: Float = (columns - textWidth) / 124.4f
                layoutAt(avatars, columns - textWidth, java.lang.Math.round(143 * scale), pad + textWidth + gap, pad)
                val xs: FloatArray = floatArrayOf(31.2f, -1f, 63.2f)
                val ys: FloatArray = floatArrayOf(10.3f, 70.5f, 70.5f)
                val size: Int = java.lang.Math.round(60.2f * scale)
                for (i: Int in 0..2) {
                    layoutAt(
                        avatars.getChildAt(i),
                        size,
                        size,
                        java.lang.Math.round(xs[i] * scale),
                        java.lang.Math.round(ys[i] * scale),
                    )
                }
            },
        )
        val pair: LinearLayout = LinearLayout(host)
        val pairSlot: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, host.dp(170f))
        pairSlot.topMargin = host.dp(8f)
        page.addView(pair, pairSlot)
        pair.addOnLayoutChangeListener(
            OnLayoutChangeListener {
                v: View?,
                left: Int,
                top: Int,
                right: Int,
                bottom: Int,
                oldLeft: Int,
                oldTop: Int,
                oldRight: Int,
                oldBottom: Int,
                ->
                val half: Int = kotlin.math.max(host.dp(154f), (right - left - host.dp(8f)) / 2)
                setHeight(pair, half)
            },
        )
        val quality: FrameLayout = widgetFrame()
        val download: FrameLayout = widgetFrame()
        pair.addView(quality, LinearLayout.LayoutParams(0, -1, 1f))
        val next: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -1, 1f)
        next.leftMargin = host.dp(8f)
        pair.addView(download, next)

        val qualityLabel: LinearLayout = widgetLabels(quality, "Качество видео")
        val ultraHd: TextView = text("4K UHD", 24f, android.graphics.Color.WHITE, true)
        ultraHd.setPadding(0, host.dp(4f), 0, 0)
        qualityLabel.addView(ultraHd)
        val onTv: TextView = widgetSubtitle("Кино на большом экране")
        onTv.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE)
        // Preserve the single-line design when fractional glyph advances round up at mdpi.
        onTv.addOnLayoutChangeListener(
            OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, oldL: Int, oldT: Int, oldR: Int, oldB: Int ->
                val available: Int = r - l
                val natural: Float = onTv.getPaint().measureText(onTv.getText().toString()) / onTv.getTextScaleX()
                val widthRatio: Float = available / natural
                val scale: Float = if (widthRatio >= .95f && widthRatio < 1f) widthRatio - .002f else 1f
                if (kotlin.math.abs(onTv.getTextScaleX() - scale) > .001f) onTv.setTextScaleX(scale)
            },
        )
        qualityLabel.addView(onTv, LinearLayout.LayoutParams(-1, -2))
        footer(quality, widgetButton("Подключить ТВ"))
        widgetLabels(download, "Скачайте фильм").addView(widgetSubtitle("Настройте опыт\nв 3 шага и получите баллы"))
        val progress: LinearLayout = LinearLayout(host)
        for (i: Int in 0..2) {
            val segment: View = View(host)
            val done: Boolean = !host.isDemoMode && i == 0
            val fill: GradientDrawable =
                if (done) {
                    GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(-0x63c417, -0x19971b, -0xb441b))
                } else {
                    ui.capsule(0x1affffff, 4f)
                }
            fill.setCornerRadius(host.dp(4f).toFloat())
            segment.setBackground(fill)
            val segmentSlot: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -1, 1f)
            if (i > 0) segmentSlot.leftMargin = host.dp(4f)
            progress.addView(segment, segmentSlot)
        }
        val progressSlot: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, host.dp(8f), Gravity.BOTTOM)
        progressSlot.setMargins(host.dp(12.5f), 0, host.dp(21f), host.dp(65.5f))
        download.addView(progress, progressSlot)
        footer(download, widgetButton("Получить"))
    }

    private fun widgetFrame(): FrameLayout {
        val box: FrameLayout = FrameLayout(host)
        background.glass(box, 24f, 0x14ffffff, 0x26ffffff)
        return box
    }

    private fun layoutAt(
        view: View,
        width: Int,
        height: Int,
        left: Int,
        top: Int,
    ) {
        val box: FrameLayout.LayoutParams = FrameLayout.LayoutParams(width, height)
        box.leftMargin = left
        box.topMargin = top
        view.setLayoutParams(box)
    }

    private fun setHeight(
        view: View,
        height: Int,
    ) {
        val params: ViewGroup.LayoutParams = view.getLayoutParams()
        if (params.height == height) return
        params.height = height
        view.setLayoutParams(params)
    }

    private fun widgetSubtitle(value: String?): TextView {
        val result: TextView = text(value, 13f, IosShelfUi.SUBTITLE, false)
        result.setPadding(0, host.dp(4f), 0, 0)
        return result
    }

    private fun widgetLabels(
        card: FrameLayout,
        title: String?,
    ): LinearLayout {
        val labels: LinearLayout = ui.column()
        labels.addView(text(title, 13f, android.graphics.Color.WHITE, false))
        val box: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.TOP)
        box.setMargins(host.dp(12f), host.dp(12f), host.dp(12f), 0)
        card.addView(labels, box)
        return labels
    }

    private fun footer(
        card: FrameLayout,
        button: View?,
    ) {
        val box: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-2, host.dp(32f), Gravity.START or Gravity.BOTTOM)
        box.setMargins(host.dp(12f), 0, 0, host.dp(12f))
        card.addView(button, box)
    }

    private fun widgetButton(title: String?): View {
        val button: LinearLayout = LinearLayout(host)
        button.setGravity(Gravity.CENTER)
        button.setPadding(host.dp(16f), 0, host.dp(16f), 0)
        button.setBackground(ui.capsule(0x14ffffff, 16f))
        button.addView(ui.text(title, 13f, android.graphics.Color.WHITE, true))
        if ("Получить" == title) {
            val plus: ImageView = icon("iconPlusSign")
            plus.setColorFilter(android.graphics.Color.WHITE)
            val badge: GradientDrawable =
                GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(-0xa3b3, -0x14b961, -0x7cbe11, -0xc09707),
                )
            badge.setShape(GradientDrawable.OVAL)
            plus.setBackground(badge)
            val box: LinearLayout.LayoutParams = LinearLayout.LayoutParams(host.dp(16f), host.dp(16f))
            box.rightMargin = host.dp(4f)
            box.leftMargin = box.rightMargin
            button.addView(plus, box)
            button.addView(ui.text("100", 13f, android.graphics.Color.WHITE, true))
            button.setContentDescription("Получить 100 баллов")
        } else {
            button.setContentDescription(title)
        }
        button.setOnClickListener(
            View.OnClickListener { v: View? ->
                v!!.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            },
        )
        return button
    }

    private fun addAvatarPlaceholder(group: FrameLayout) {
        val tile: FrameLayout = FrameLayout(host)
        val surface: GradientDrawable = ui.capsule(0x14ffffff, 1000f)
        surface.setStroke(kotlin.math.max(1, host.dp(.67f)), 0x14ffffff)
        tile.setBackground(surface)
        val plus: ImageView = icon("iconAdd")
        plus.setColorFilter(0x66ffffff, android.graphics.PorterDuff.Mode.SRC_IN)
        tile.addView(plus, FrameLayout.LayoutParams(host.dp(24f), host.dp(24f), Gravity.CENTER))
        tile.setContentDescription("Добавить в семью")
        tile.setOnClickListener(
            View.OnClickListener { v: View? ->
                v!!.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            },
        )
        group.addView(tile, FrameLayout.LayoutParams(1, 1))
    }

    private fun addIsland(
        page: LinearLayout,
        icons: Array<out String?>,
        labels: Array<out String>,
        descriptions: Array<out String>,
        actions: Array<out Runnable?>,
    ) {
        val island: LinearLayout = ui.column()
        island.setBackground(ui.capsule(0x14ffffff, 16f))
        island.setPadding(0, host.dp(4f), 0, host.dp(4f))
        val frame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
        frame.topMargin =
            host.dp((if ("Дебаг меню" == labels[0] || (host.isDemoMode && "Подписка" == labels[0])) 24 else 8).toFloat())
        page.addView(island, frame)
        for (i: Int in labels.indices) {
            ui.menuRow(island, icons[i], labels[i], descriptions[i], actions[i])
            if (i < labels.size - 1) ui.divider(island, 16, 0)
        }
    }

    private fun place(
        container: FrameLayout,
        view: View,
        width: Float,
        height: Float,
        dx: Float,
        top: Float,
    ) {
        val frame: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(host.dp(width), host.dp(height), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        frame.topMargin = host.dp(top)
        view.setTranslationX(host.dp(dx).toFloat())
        container.addView(view, frame)
    }

    private fun icon(key: String?): ImageView {
        val icon: ImageView = ImageView(host)
        IosAssets.apply(icon, key)
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER)
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        return icon
    }

    private fun text(
        value: String?,
        sp: Float,
        color: Int,
        display: Boolean,
    ): TextView = if (display) ui.headline(value, sp, color) else ui.text(value, sp, color, false)

    companion object {
        @JvmStatic fun create(
            host: MainActivity,
            back: Runnable,
            settings: Runnable?,
        ): View = ProfileView(host, back, settings)
    }
}
