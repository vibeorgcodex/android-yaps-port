package org.vibeorg.yaps

import android.app.Dialog
import android.content.DialogInterface
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.View.OnAttachStateChangeListener
import android.view.View.OnLayoutChangeListener
import android.view.View.OnTouchListener
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.SeekBar.OnSeekBarChangeListener
import android.widget.Switch
import android.widget.TextView
import org.vibeorg.yaps.DeveloperMenuView.Survey
import java.util.Arrays
import java.util.function.IntConsumer

/** Draggable half/large sheet shared by the profile and Lumen, from HomeDevSheet.swift.  */
internal class DeveloperMenuView private constructor(
    private val host: MainActivity,
    private val clearRecent: Runnable,
    private val fillRecent: Runnable,
    private val homeChanged: Runnable,
) {
    private val ui: IosShelfUi
    private val prefs: SharedPreferences
    private val dialog: Dialog
    private val sheet: LinearLayout
    private val content: LinearLayout
    private val scroll: ScrollView
    private val tabs: Array<TextView?>
    private val handle: FrameLayout
    private var expanded = false
    private var tab = 0
    private var dirty = false
    private val applyHomeChanges = Runnable { this.refreshHomeIfNeeded() }

    private var startY = 0f
    private var dragged = false

    private fun dragHandle(
        v: View,
        event: MotionEvent,
    ): Boolean {
        when (event.getActionMasked()) {
            MotionEvent.ACTION_DOWN -> {
                startY = event.getRawY()
                dragged = false
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.abs(event.getRawY() - startY) >
                    android.view.ViewConfiguration
                        .get(host)
                        .getScaledTouchSlop()
                ) {
                    dragged = true
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val dy: Float = event.getRawY() - startY
                if (!dragged) {
                    v.performClick()
                } else if (dy < -ui.dp(24f)) {
                    setExpanded(true)
                } else if (dy > ui.dp(24f)) {
                    if (expanded) {
                        setExpanded(false)
                    } else {
                        dialog.dismiss()
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                return true
            }

            else -> {
                return false
            }
        }
    }

    private fun scheduleHomeRefresh() {
        dirty = true
        sheet.removeCallbacks(applyHomeChanges)
        sheet.postDelayed(applyHomeChanges, 100)
    }

    private fun refreshHomeIfNeeded() {
        if (!dirty) return
        dirty = false
        if (!host.isFinishing() && !host.isDestroyed()) homeChanged.run()
    }

    private fun setExpanded(value: Boolean) {
        expanded = value
        handle.setContentDescription(if (expanded) "Свернуть девменю" else "Развернуть девменю")
        resize()
    }

    private fun resize() {
        val window: Window? = dialog.getWindow()
        if (window == null || !dialog.isShowing()) return
        val area: android.graphics.Rect = android.graphics.Rect()
        host.getWindow().getDecorView().getWindowVisibleDisplayFrame(area)
        val height: Int =
            if (area.height() > 0) area.height() else host.getResources().getDisplayMetrics().heightPixels
        val width: Int =
            if (area.width() > 0) area.width() else host.getResources().getDisplayMetrics().widthPixels
        val max: Int = kotlin.math.max(1, height - ui.dp(8f))
        val target: Int = if (expanded) max else kotlin.math.min(max, kotlin.math.max(ui.dp(246f), height / 2))
        window.setLayout(kotlin.math.min(width, ui.dp(640f)), target)
    }

    private fun closeButton(action: Runnable): TextView {
        val button: TextView = ui.text("×", 25f, DeveloperMenuView.INK, false)
        button.setBackground(ui.capsule(DeveloperMenuView.PANEL, 22f))
        button.setGravity(Gravity.CENTER)
        button.setContentDescription("Закрыть")
        button.setOnClickListener(View.OnClickListener { v: View? -> action.run() })
        button.setFocusable(true)
        return button
    }

    private fun segments(): LinearLayout {
        val row: LinearLayout = ui.row()
        row.setPadding(ui.dp(3f), ui.dp(3f), ui.dp(3f), ui.dp(3f))
        row.setBackground(ui.capsule(-0xe2e4e2, 18f))
        return row
    }

    private fun choices(
        row: LinearLayout,
        labels: Array<out String?>,
        action: IntConsumer,
    ): Array<TextView?> {
        val views: Array<TextView?> = arrayOfNulls<TextView>(labels.size)
        for (i: Int in labels.indices) {
            val index: Int = i
            val option: TextView = ui.text(labels[i], 13f, DeveloperMenuView.INK, true)
            option.setContentDescription(labels[i])
            option.setGravity(Gravity.CENTER)
            option.setMinHeight(ui.dp(32f))
            option.setPadding(ui.dp(4f), ui.dp(4f), ui.dp(4f), ui.dp(4f))
            option.setOnClickListener(View.OnClickListener { v: View? -> action.accept(index) })
            option.setFocusable(true)
            views[i] = option
            row.addView(option, LinearLayout.LayoutParams(0, -1, 1f))
        }
        return views
    }

    private fun select(
        choices: Array<TextView?>,
        index: Int,
    ) {
        for (i: Int in choices.indices) {
            val selected: Boolean = i == index
            choices[i]!!.setSelected(selected)
            choices[i]!!.setBackground(if (selected) ui.capsule(-0xa4a8a3, 16f) else null)
        }
    }

    private fun render() {
        content.removeAllViews()
        if (host.isDemoMode) {
            action("Очистить ПП", Runnable { host.replaceDemoRecent(false) })
            action("Наполнить ПП", Runnable { host.replaceDemoRecent(true) })
            action("Очистить Моё", Runnable { host.replaceDemoCollection(false) })
            action("Наполнить Моё", Runnable { host.replaceDemoCollection(true) })
            val reactions: LinearLayout = segments()
            reactions.setContentDescription("Реакции карусели")
            val frame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
            frame.topMargin = ui.dp(8f)
            content.addView(reactions, frame)
            val options: Array<TextView?> =
                choices(
                    reactions,
                    DeveloperMenuView.DEMO_REACTION_LABELS,
                    IntConsumer { index: Int ->
                        prefs.edit().putBoolean(DeveloperMenuView.DEMO_PLUS_REACTIONS, index == 0).apply()
                        homeChanged.run()
                        render()
                    },
                )
            select(options, if (DeveloperMenuView.plusReactions(host)) 0 else 1)
            action("Выйти из деморежима", Runnable { host.isDemoMode = false })
            return
        }
        select(tabs, tab)
        if (tab == 0) {
            layoutControls()
        } else if (tab == 1) {
            contentControls()
        } else {
            generalControls()
        }
    }

    private fun layoutControls() {
        title("Recently")
        val modes: LinearLayout = segments()
        content.addView(modes)
        val options: Array<TextView?> =
            choices(
                modes,
                DeveloperMenuView.MODE_LABELS,
                IntConsumer { index: Int ->
                    HomeView.setRecentMode(host, DeveloperMenuView.MODES[index])
                    scheduleHomeRefresh()
                    render()
                },
            )
        select(
            options,
            Arrays.asList<String?>(*DeveloperMenuView.MODES).indexOf(HomeView.recentMode(host)),
        )
        action(
            "Очистить Recently",
            Runnable {
                clearRecent.run()
                scheduleHomeRefresh()
            },
        )
        action(
            "Быстро заполнить Recently",
            Runnable {
                fillRecent.run()
                if ("hidden" == HomeView.recentMode(host)) HomeView.setRecentMode(host, "standard")
                scheduleHomeRefresh()
                render()
            },
        )

        title("Реакции карусели")
        toggle("Фиолетовое состояние кнопок", "promoPurpleFeedbackEnabled", false)
        toggle("V2: сохранение вместо лайка", "promoSaveV2Enabled", true)
        title("Геометрия карусели")
        toggle("Объём и параллакс при свайпе", "promoDepthEnabled", true)
        toggle("Центр без наклона", "upright", true)
        toggle("Настраивать offset соседей", "legacySideOffsetEnabled", true)
        if (prefs.getBoolean("legacySideOffsetEnabled", true)) {
            slider("Offset соседей", "legacySideOffset", 32, -96, 96, 4, " pt", false)
        }
        title("Ширина по типу контента")
        val kinds: Array<out String?> = arrayOf<String?>("movie", "album", "book", "artist")
        val labels: Array<out String?> = arrayOf<String?>("Фильм", "Альбом", "Книга", "Артист")
        for (i: Int in kinds.indices) {
            val poster: Boolean = i == 0 || i == 2
            val label: TextView = ui.text(labels[i], 15f, DeveloperMenuView.INK, true)
            label.setPadding(0, ui.dp((if (i == 0) 0 else 10).toFloat()), 0, 0)
            content.addView(label)
            slider("Экран до 375 pt", "widthMin." + kinds[i], if (poster) 205 else 232, 160, 400, 1, " pt", false)
                .setContentDescription("Минимальная ширина: " + labels[i])
            slider("Экран от 528 pt", "widthMax." + kinds[i], if (poster) 240 else 272, 160, 400, 1, " pt", false)
                .setContentDescription("Максимальная ширина: " + labels[i])
        }
        title("Наклон боковых карточек")
        slider("Один угол для обеих сторон", "angle", 5, 0, 20, 1, "°", false)
            .setEnabled(prefs.getBoolean("upright", true))
        title("Порядок и отступы")
        toggle("Настраивать отступ от хедера", "headerGapEnabled", true)
        slider("Хедер ↔ верхняя секция", "headerGap", 8, -24, 160, 4, " pt", false)
            .setEnabled(prefs.getBoolean("headerGapEnabled", true))
        toggle("Настраивать зазор между секциями", "heroGapEnabled", true)
        slider("Recently ↔ промоблок", "heroGap", 24, -24, 96, 4, " pt", false)
            .setEnabled(prefs.getBoolean("heroGapEnabled", true))
        slider("Поднять полки под промоблоком", "shelfLift", 32, -128, 320, 4, " pt", false)
    }

    private fun contentControls() {
        title("Кнопки фидбека")
        action(
            "Повторить подсказку",
            Runnable {
                prefs.edit().putBoolean("replayIntro", true).apply()
                scheduleHomeRefresh()
            },
        )
        hint("«Рекомендовать» остаётся на первой карточке до свайпа или реакции.")
    }

    private fun generalControls() {
        title("Приложение")
        val demo: Switch = switchView("Демо-режим", host.isDemoMode)
        demo.setOnCheckedChangeListener(
            CompoundButton.OnCheckedChangeListener { v: CompoundButton?, enabled: Boolean ->
                dirty = false
                dialog.dismiss()
                host.isDemoMode = enabled
            },
        )
        hint("Новая сессия с пустой ПП-каруселью и профилем «Пользователь». Девменю открывается из настроек и по нажатию на Люмена.")
        title("Опросы")
        action("Демо-режим опросов", Runnable { survey(-1) })
        for (i: Int in DeveloperMenuView.SURVEY_NAMES.indices) {
            val source: Int = i
            action(DeveloperMenuView.SURVEY_NAMES[i], Runnable { survey(source) })
        }
        title("Вид поисковой выдачи")
        val style: LinearLayout = segments()
        content.addView(style)
        val options: Array<TextView?> =
            choices(
                style,
                arrayOf<String>("Карусели по разделам", "Единая лента выдачи"),
                IntConsumer { index: Int ->
                    prefs.edit().putBoolean("searchCarousels", index == 0).apply()
                    render()
                },
            )
        select(options, if (prefs.getBoolean("searchCarousels", false)) 0 else 1)
        title("Громкость музыки")
        slider("Громкость", "musicVolume", 50, 0, 100, 5, " %", true)
        title("Прозрачность навигации")
        slider("Затемнение фона", "glassDim", 40, 0, 80, 5, " %", false)
        title("Таббар")
        toggle("Активный таб без свечения", "tabActiveWhite", false)
        title("Люмен")
        toggle("Люмен в поиске", "lumenInSearch", false)
    }

    private fun refreshNavigation() {
        // Android hardware display lists are per child; a parent invalidate alone can replay its old drawing.
        invalidateSubtree(host.getWindow().getDecorView())
    }

    private fun invalidateSubtree(node: View) {
        node.invalidate()
        if (node is ViewGroup) {
            val parent: ViewGroup = node
            for (i: Int in 0..<parent.getChildCount()) invalidateSubtree(parent.getChildAt(i))
        }
    }

    private fun title(value: String?) {
        val title: TextView = ui.text(value, 16f, DeveloperMenuView.INK, true)
        title.setPadding(0, if (content.getChildCount() == 0) 0 else ui.dp(20f), 0, ui.dp(10f))
        content.addView(title)
    }

    private fun hint(value: String?) {
        val text: TextView = ui.text(value, 13f, DeveloperMenuView.MUTED, false)
        text.setPadding(0, ui.dp(8f), 0, 0)
        content.addView(text)
    }

    private fun action(
        label: String?,
        action: Runnable,
    ) {
        val button: TextView = ui.text(label, 15f, DeveloperMenuView.ACCENT, true)
        button.setGravity(Gravity.CENTER)
        button.setPadding(ui.dp(14f), ui.dp(6f), ui.dp(14f), ui.dp(6f))
        button.setMinimumHeight(ui.dp(36f))
        button.setBackground(ui.capsule(DeveloperMenuView.PANEL, 22f))
        button.setContentDescription(label)
        button.setOnClickListener(View.OnClickListener { v: View? -> action.run() })
        button.setFocusable(true)
        val frame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, -2)
        frame.topMargin = ui.dp(6f)
        content.addView(button, frame)
    }

    private fun switchView(
        label: String?,
        enabled: Boolean,
    ): Switch {
        val control: Switch = Switch(host)
        control.setText(label)
        control.setContentDescription(label)
        control.setTypeface(IosAssets.text(host, false))
        control.setTextColor(DeveloperMenuView.INK)
        control.setTextSize(15f)
        control.setMinHeight(ui.dp(44f))
        control.setSwitchPadding(ui.dp(12f))
        control.setChecked(enabled)
        content.addView(control, LinearLayout.LayoutParams(-1, -2))
        return control
    }

    private fun toggle(
        label: String?,
        key: String,
        defaultValue: Boolean,
    ) {
        val control: Switch = switchView(label, prefs.getBoolean(key, defaultValue))
        control.setOnCheckedChangeListener(
            CompoundButton.OnCheckedChangeListener { v: CompoundButton?, enabled: Boolean ->
                prefs.edit().putBoolean(key, enabled).apply()
                scheduleHomeRefresh()
                if ("tabActiveWhite" == key) refreshNavigation()
                if ("lumenInSearch" == key) {
                    val chrome: BottomChromeView? =
                        host.findViewById<BottomChromeView?>(R.id.bottom_chrome)
                    if (chrome != null) chrome.refreshSearchAppearance()
                }
                if ("upright" == key || key.endsWith("GapEnabled") || "legacySideOffsetEnabled" == key) render()
            },
        )
    }

    private fun slider(
        name: String?,
        key: String,
        fallback: Int,
        min: Int,
        max: Int,
        step: Int,
        unit: String?,
        volume: Boolean,
    ): SeekBar {
        val tile: LinearLayout = ui.column()
        tile.setBackground(ui.capsule(DeveloperMenuView.PANEL, 14f))
        tile.setPadding(ui.dp(12f), ui.dp(12f), ui.dp(12f), ui.dp(8f))
        val frame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
        frame.topMargin = ui.dp(6f)
        content.addView(tile, frame)
        val row: LinearLayout = ui.row()
        row.addView(ui.text(name, 14f, DeveloperMenuView.INK, false), LinearLayout.LayoutParams(0, -2, 1f))
        val current: Int = kotlin.math.max(min, kotlin.math.min(max, prefs.getInt(key, fallback)))
        val value: TextView = ui.text(current.toString() + unit, 14f, DeveloperMenuView.MUTED, false)
        row.addView(value)
        tile.addView(row)
        val seek: SeekBar = SeekBar(host)
        seek.setMax((max - min) / step)
        seek.setProgress((current - min) / step)
        seek.setContentDescription(name)
        seek.setProgressTintList(ColorStateList.valueOf(DeveloperMenuView.ACCENT))
        seek.setThumbTintList(ColorStateList.valueOf(DeveloperMenuView.ACCENT))
        seek.setOnSeekBarChangeListener(
            object : OnSeekBarChangeListener {
                override fun onProgressChanged(
                    bar: SeekBar,
                    progress: Int,
                    user: Boolean,
                ) {
                    if (!user) return
                    var setting: Int = min + step * progress
                    if (key.startsWith("widthMin.") || key.startsWith("widthMax.")) {
                        val kind: String = key.substring(key.indexOf('.') + 1)
                        val poster: Boolean = "book" == kind || "movie" == kind
                        val bounded: Int =
                            if (key.startsWith("widthMin.")) {
                                kotlin.math.min(
                                    setting,
                                    prefs.getInt("widthMax." + kind, if (poster) 240 else 272),
                                )
                            } else {
                                kotlin.math.max(setting, prefs.getInt("widthMin." + kind, if (poster) 205 else 232))
                            }
                        if (setting != bounded) {
                            setting = bounded
                            bar.setProgress((setting - min) / step)
                        }
                    }
                    value.setText(setting.toString() + unit)
                    prefs.edit().putInt(key, setting).apply()
                    if ("glassDim" == key) refreshNavigation()
                    if (volume) {
                        host.musicVolumeChanged()
                    } else {
                        scheduleHomeRefresh()
                    }
                }

                override fun onStartTrackingTouch(bar: SeekBar?) {}

                override fun onStopTrackingTouch(bar: SeekBar?) {}
            },
        )
        tile.addView(seek, LinearLayout.LayoutParams(-1, ui.dp(40f)))
        return seek
    }

    init {
        ui = IosShelfUi(host)
        prefs = DeveloperMenuView.settings(host)
        dialog = Dialog(host)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(true)
        sheet = ui.column()
        sheet.setTag("Девменю")
        sheet.setContentDescription("Девменю")
        sheet.setPadding(ui.dp(16f), 0, ui.dp(16f), 0)
        sheet.setClipToOutline(true)
        sheet.setBackground(DeveloperMenuView.surface(ui, 24f))
        dialog.setContentView(sheet)
        val window: Window? = dialog.getWindow()
        if (window != null) {
            window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            window.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }

        handle = FrameLayout(host)
        val dash: View = View(host)
        dash.setBackground(ui.capsule(0x66ffffff, 3f))
        handle.addView(dash, FrameLayout.LayoutParams(ui.dp(36f), ui.dp(4f), Gravity.CENTER))
        sheet.addView(handle, LinearLayout.LayoutParams(-1, ui.dp(18f)))
        handle.setOnClickListener(View.OnClickListener { v: View? -> setExpanded(!expanded) })
        handle.setOnTouchListener(OnTouchListener { v: View?, event: MotionEvent? -> this.dragHandle(v!!, event!!) })
        handle.setFocusable(true)
        handle.setContentDescription("Развернуть девменю")

        val header: LinearLayout = ui.row()
        val title: TextView = ui.text("Девменю", 20f, DeveloperMenuView.INK, true)
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(
            closeButton(Runnable { dialog.dismiss() }),
            LinearLayout.LayoutParams(ui.dp(40f), ui.dp(40f)),
        )
        val pinned: LinearLayout = ui.column()
        pinned.addView(header)
        scroll = ScrollView(host)
        if (host.isDemoMode) {
            tabs = arrayOfNulls<TextView>(0)
        } else {
            val segmented: LinearLayout = segments()
            val tabsFrame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
            tabsFrame.topMargin = ui.dp(12f)
            tabsFrame.bottomMargin = ui.dp(12f)
            pinned.addView(segmented, tabsFrame)
            tabs =
                choices(
                    segmented,
                    DeveloperMenuView.TABS,
                    IntConsumer { selected: Int ->
                        tab = selected
                        render()
                        scroll.post(Runnable { scroll.scrollTo(0, 0) })
                    },
                )
        }
        scroll.setVerticalScrollBarEnabled(false)
        val body: FrameLayout = FrameLayout(host)
        sheet.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        scroll.setClipToPadding(false)
        body.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        val navigationShade: ChromeFade = ChromeFade.header(body, scroll, 0)
        body.addView(pinned, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        pinned.addOnLayoutChangeListener(
            OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int ->
                if (b - t == ob - ot) return@OnLayoutChangeListener
                navigationShade.height(b - t)
                scroll.setPadding(0, b - t, 0, 0)
            },
        )
        content = ui.column()
        content.setPadding(0, 0, 0, ui.dp(24f))
        scroll.addView(content)
        render()

        val activityDecor: View = host.getWindow().getDecorView()
        val layout: OnLayoutChangeListener =
            OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int ->
                if (r - l != or - ol || b - t != ob - ot) resize()
            }
        activityDecor.addOnLayoutChangeListener(layout)
        dialog.setOnDismissListener(
            DialogInterface.OnDismissListener { d: DialogInterface? ->
                activityDecor.removeOnLayoutChangeListener(layout)
                sheet.removeCallbacks(applyHomeChanges)
                refreshHomeIfNeeded()
            },
        )
    }

    private fun survey(selected: Int) {
        dialog.dismiss()
        Survey(selected).show()
    }

    /** The survey service owns its form and submission. No data crosses a native JS bridge.  */
    private inner class Survey(
        private val selection: Int,
    ) {
        private var index = 0
        private val preview = Dialog(host)
        private val container: LinearLayout = ui.column()
        private val body = FrameLayout(host)
        private var web: WebView? = null
        private var failed = false

        fun show() {
            preview.requestWindowFeature(Window.FEATURE_NO_TITLE)
            container.setBackground(DeveloperMenuView.surface(ui, 24f))
            container.setClipToOutline(true)
            container.setPadding(ui.dp(10f), ui.dp(8f), ui.dp(10f), ui.dp(12f))
            preview.setContentView(container)
            val owner: View = host.getWindow().getDecorView()
            val attachment: OnAttachStateChangeListener =
                object : OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(view: View) {}

                    override fun onViewDetachedFromWindow(view: View) {
                        preview.dismiss()
                    }
                }
            owner.addOnAttachStateChangeListener(attachment)
            preview.setOnDismissListener(
                DialogInterface.OnDismissListener { d: DialogInterface? ->
                    owner.removeOnAttachStateChangeListener(attachment)
                    disposeWebView()
                },
            )
            val window: Window? = preview.getWindow()
            if (window == null) return
            window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            window.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            preview.show()
            val area: android.graphics.Rect = android.graphics.Rect()
            host.getWindow().getDecorView().getWindowVisibleDisplayFrame(area)
            window.setLayout(kotlin.math.min(area.width(), ui.dp(640f)), java.lang.Math.round(area.height() * .85f))
            load()
        }

        fun source(): Int = if (selection < 0) DeveloperMenuView.SURVEY_DEMO[index] else selection

        fun disposeWebView() {
            if (web == null) return
            if (web!!.getParent() is ViewGroup) (web!!.getParent() as ViewGroup).removeView(web)
            web!!.stopLoading()
            web!!.setWebViewClient(WebViewClient())
            web!!.destroy()
            web = null
        }

        fun load() {
            disposeWebView()
            container.removeAllViews()
            body.removeAllViews()
            val top: LinearLayout = ui.row()
            if (selection < 0) {
                val prev: TextView =
                    nav(
                        "‹",
                        "Предыдущий опрос",
                        Runnable {
                            index--
                            load()
                        },
                    )
                prev.setEnabled(index > 0)
                prev.setAlpha(if (index == 0) .35f else 1f)
                top.addView(prev)
                val count: TextView =
                    ui.text(
                        (
                            (index + 1).toString() + "/" + DeveloperMenuView.SURVEY_DEMO.size + " · " +
                                DeveloperMenuView.SURVEY_NAMES[source()]
                        ),
                        14f,
                        DeveloperMenuView.INK,
                        true,
                    )
                top.addView(count, LinearLayout.LayoutParams(0, -2, 1f))
                top.addView(nav("↻", "Обновить текущий опрос", Runnable { this.load() }))
                val last: Boolean = index + 1 == DeveloperMenuView.SURVEY_DEMO.size
                top.addView(
                    nav(
                        if (last) "Готово" else "Далее",
                        if (last) "Завершить демонстрацию" else "Следующий опрос",
                        Runnable {
                            if (last) {
                                preview.dismiss()
                            } else {
                                index++
                                load()
                            }
                        },
                    ),
                )
            } else {
                top.addView(
                    ui.text(
                        DeveloperMenuView.SURVEY_NAMES[source()],
                        16f,
                        DeveloperMenuView.INK,
                        true,
                    ),
                    LinearLayout.LayoutParams(0, -2, 1f),
                )
            }
            top.addView(
                closeButton(Runnable { preview.dismiss() }),
                LinearLayout.LayoutParams(ui.dp(40f), ui.dp(40f)),
            )
            container.addView(top)
            container.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
            try {
                web = WebView(host)
            } catch (missingWebView: java.lang.RuntimeException) {
                error()
                return
            }
            web!!.setContentDescription("Опрос Отклика")
            web!!.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            web!!.getSettings().setAllowFileAccess(false)
            web!!.getSettings().setAllowContentAccess(false)
            web!!.getSettings().setJavaScriptEnabled(true)
            web!!.getSettings().setDomStorageEnabled(true)
            web!!.setVisibility(View.INVISIBLE)
            body.addView(web, FrameLayout.LayoutParams(-1, -1))
            val loading: TextView = ui.text("Загружаем опрос", 16f, DeveloperMenuView.MUTED, false)
            body.addView(loading, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            failed = false
            web!!.setWebViewClient(
                object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest,
                    ): Boolean {
                        val uri: Uri = request.getUrl()
                        return !("https" == uri.getScheme()) || !(DeveloperMenuView.SURVEY_HOST == uri.getHost())
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest,
                        cause: WebResourceError?,
                    ) {
                        if (view === web && request.isForMainFrame()) error()
                    }

                    override fun onReceivedHttpError(
                        view: WebView?,
                        request: WebResourceRequest,
                        response: WebResourceResponse,
                    ) {
                        if (view === web && request.isForMainFrame() && response.getStatusCode() >= 400) error()
                    }

                    override fun onPageFinished(
                        view: WebView?,
                        url: String?,
                    ) {
                        if (view !== web || failed ||
                            !(
                                DeveloperMenuView.SURVEY_HOST ==
                                    Uri
                                        .parse(url)
                                        .getHost()
                            )
                        ) {
                            return
                        }
                        web!!.evaluateJavascript(
                            (
                                "(function(){var s=document.createElement('style');" +
                                    "s.textContent=':root{color-scheme:dark}html,body,.app,.app__body,.pages,.page" +
                                    "{background-color:transparent!important}.app>.footer,.feedback-demo-close" +
                                    "{display:none!important}.tile-options_layout_auto{justify-content:center}" +
                                    ".app.app_theme_default .page{width:100%!important}';document.head.appendChild(s)})()"
                            ),
                            null,
                        )
                        body.removeView(loading)
                        web!!.setVisibility(View.VISIBLE)
                    }
                },
            )
            web!!.loadUrl("https://" + DeveloperMenuView.SURVEY_HOST + "/poll/feedback/" + DeveloperMenuView.SURVEY_IDS[source()])
        }

        fun error() {
            failed = true
            body.removeAllViews()
            val error: LinearLayout = ui.column()
            error.setGravity(Gravity.CENTER)
            error.addView(ui.text("Не удалось загрузить опрос", 18f, DeveloperMenuView.INK, true))
            error.addView(nav("Повторить", "Повторить загрузку опроса", Runnable { this.load() }))
            body.addView(error, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        }

        fun nav(
            text: String?,
            description: String?,
            action: Runnable,
        ): TextView {
            val button: TextView = ui.text(text, 16f, DeveloperMenuView.ACCENT, true)
            button.setContentDescription(description)
            button.setGravity(Gravity.CENTER)
            button.setPadding(ui.dp(8f), 0, ui.dp(8f), 0)
            button.setMinWidth(ui.dp(40f))
            button.setMinHeight(ui.dp(44f))
            button.setOnClickListener(View.OnClickListener { v: View? -> action.run() })
            return button
        }
    }

    companion object {
        private val TABS = arrayOf<String?>("Макет", "Контент", "Общее")
        private val MODES = arrayOf<String?>("hidden", "standard", "experiment")
        private val MODE_LABELS = arrayOf<String?>("Без ПП", "Стандарт ПП", "Эксперимент ПП")
        private val INK = android.graphics.Color.WHITE
        private const val MUTED = -0x66000001
        private const val ACCENT = -0x234f01
        private const val PANEL = -0xc7cac7
        const val DEMO_PLUS_REACTIONS: String = "demoPlusReactions"
        private val DEMO_REACTION_LABELS = arrayOf<String?>("❌➕", "👎🏻👍")

        @JvmStatic fun plusReactions(host: MainActivity): Boolean =
            DeveloperMenuView.settings(host).getBoolean(
                DeveloperMenuView.DEMO_PLUS_REACTIONS,
                host.getResources().getBoolean(R.bool.initial_plus_reactions),
            )

        @JvmStatic fun settings(host: MainActivity): SharedPreferences = host.sessionPreferences("developer")

        @JvmStatic fun mediaWidth(
            host: MainActivity,
            type: String,
            viewportDp: Float,
        ): Float {
            val kind: String?
            when (type) {
                "movie", "series", "episode" -> kind = "movie"
                "book", "audiobook" -> kind = "book"
                "artist", "station" -> kind = "artist"
                else -> kind = "album"
            }
            val prefs: SharedPreferences = DeveloperMenuView.settings(host)
            val poster: Boolean = "movie" == kind || "book" == kind
            val narrow: Int = prefs.getInt("widthMin." + kind, if (poster) 205 else 232)
            val wide: Int = prefs.getInt("widthMax." + kind, if (poster) 240 else 272)
            return HomePolicy.customMediaWidth(viewportDp, narrow, wide)
        }

        @JvmStatic fun show(
            host: MainActivity,
            clearRecent: Runnable,
            fillRecent: Runnable,
            homeChanged: Runnable,
        ): Dialog {
            val menu: DeveloperMenuView = DeveloperMenuView(host, clearRecent, fillRecent, homeChanged)
            menu.dialog.show()
            menu.resize()
            return menu.dialog
        }

        private fun surface(
            ui: IosShelfUi,
            radius: Float,
        ): GradientDrawable {
            val surface: GradientDrawable = ui.capsule(-0x5d6d8d5, radius)
            surface.setStroke(kotlin.math.max(1, ui.dp(.5f)), 0x33ffffff)
            return surface
        }

        private const val SURVEY_HOST = "preview.surveys.yandex.ru"
        private val SURVEY_NAMES =
            arrayOf<String?>(
                "WebView",
                "Плитки",
                "Опрос 3",
                "Опрос 4",
                "Опрос 5",
                "На арабском",
                "С эмодзи",
            )
        private val SURVEY_IDS =
            arrayOf<String?>(
                "SSvm9D9Qan7NJMiH3vYJ1L",
                "2LJqQNXusqradxN9iHK6Pe",
                "Qd9hwCrVuX5m4s8fyGV7SN",
                "GDXGNPj8gRrPDSYcUgutg5",
                "WVMiNiFtQcCV2wy3z6gWPT",
                "E73K85rts1fEtmA4QUKQcv",
                "RpJeitnznc719kJMJxSZ12",
            )
        private val SURVEY_DEMO = intArrayOf(2, 4, 3, 1, 6, 5)
    }
}
