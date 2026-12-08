package org.vibeorg.yaps

import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Collections
import java.util.WeakHashMap

internal class AutoDownloadCard private constructor(
    private val host: MainActivity,
    dismiss: java.lang.Runnable?,
) : FrameLayout(host) {
    private val ui: IosShelfUi
    private val onDismiss: java.lang.Runnable?
    private var displayed: Boolean? = null

    init {
        this.ui = IosShelfUi(host)
        this.onDismiss = dismiss
        setTag("smart-downloads")
        setClipToOutline(true)
        render()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        render()
    }

    private fun render() {
        val smart: Boolean = host.smartDownloadsEnabled()
        if (displayed != null && displayed == smart) return
        displayed = smart
        removeAllViews()
        val surface: GradientDrawable = ui.capsule(0x14ffffff, 18f)
        surface.setStroke(kotlin.math.max(1, ui.dp(.67f)), 0x14ffffff)
        setBackground(surface)
        if (smart) {
            val glow: View = View(host)
            val glowShader: GradientDrawable = GradientDrawable()
            glowShader.setShape(GradientDrawable.OVAL)
            glowShader.setGradientType(GradientDrawable.RADIAL_GRADIENT)
            glowShader.setGradientRadius(ui.dp(44f).toFloat())
            glowShader.setColors(intArrayOf(0x55a332ff, 0x00a332ff))
            glow.setBackground(glowShader)
            addView(glow, FrameLayout.LayoutParams(ui.dp(88f), ui.dp(88f), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }
        val labels: LinearLayout = ui.column()
        labels.setGravity(Gravity.CENTER)
        labels.setPadding(ui.dp(24f), ui.dp(24f), ui.dp(24f), ui.dp(24f))
        labels.addView(
            ui.icon(
                "iconDownload",
                null,
                24f,
                24f,
                if (smart) -0x5ccd01 else 0x4dffffff,
                null,
            ),
        )
        val title: TextView =
            ui.headline(
                if (smart) "Автоскачивание включено" else "Автоскачивание выключено",
                28f,
                android.graphics.Color.WHITE,
            )
        title.setGravity(Gravity.CENTER)
        title.setPadding(0, ui.dp(12f), 0, ui.dp(8f))
        labels.addView(title)
        val hint: TextView =
            ui.text(
                "Можно слушать Мою волну и любимые треки без сети",
                15f,
                IosShelfUi.SUBTITLE,
                false,
            )
        hint.setGravity(Gravity.CENTER)
        labels.addView(hint)
        val action: TextView = ui.text(if (smart) "Настроить" else "Включить", 15f, android.graphics.Color.BLACK, true)
        action.setTag("smart-downloads-toggle")
        action.setPadding(ui.dp(16f), 0, ui.dp(16f), 0)
        action.setGravity(Gravity.CENTER)
        action.setBackground(ui.capsule(android.graphics.Color.WHITE, 24f))
        action.setOnClickListener(
            View.OnClickListener { v: View? ->
                host.setSmartDownloads(!smart)
                render()
                setAlpha(.72f)
                animate().alpha(1f).setDuration(300).start()
            },
        )
        val actionBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, ui.dp(40f))
        actionBox.topMargin = ui.dp(12f)
        labels.addView(action, actionBox)
        addView(labels, FrameLayout.LayoutParams(-1, -2))
        if (onDismiss != null) {
            val close: FrameLayout.LayoutParams =
                FrameLayout.LayoutParams(ui.dp(40f), ui.dp(40f), Gravity.TOP or Gravity.RIGHT)
            val button: View =
                ui.icon(
                    "iconCross",
                    "Закрыть",
                    40f,
                    16f,
                    IosShelfUi.SUBTITLE,
                    Runnable {
                        AutoDownloadCard.dismissed.add(host.sessionPreferences("interface"))
                        animate()
                            .alpha(0f)
                            .setDuration(300)
                            .withEndAction(onDismiss)
                            .start()
                    },
                )
            button.setTag("smart-downloads-dismiss")
            addView(button, close)
        }
    }

    companion object {
        // The dismissal lasts for this process and only applies to the current profile.
        private val dismissed: MutableSet<SharedPreferences?> =
            Collections.newSetFromMap<SharedPreferences?>(WeakHashMap<SharedPreferences?, Boolean?>())

        @JvmStatic fun dismissed(settings: SharedPreferences?): Boolean = AutoDownloadCard.dismissed.contains(settings)

        @JvmStatic fun addTo(
            section: LinearLayout,
            host: MainActivity,
            dismiss: java.lang.Runnable?,
        ) {
            val card: AutoDownloadCard = AutoDownloadCard(host, dismiss)
            val box: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
            box.setMargins(host.dp(16f), host.dp(8f), host.dp(16f), if (dismiss == null) host.dp(16f) else 0)
            section.addView(card, box)
        }
    }
}
