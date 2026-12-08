package org.vibeorg.yaps

import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import java.io.IOException

/** Profile settings entry. The app screen container supplies the window insets. */
internal object SettingsMenuView {
    @JvmStatic
    fun create(
        host: MainActivity,
        back: Runnable,
        openDev: Runnable,
        openCatalogSettings: Runnable,
    ): View {
        val ui = IosShelfUi(host)
        val island = island(ui)
        ui.menuRow(island, null, "Девменю", "", openDev)
        ui.divider(island, 16, 0)
        ui.menuRow(island, null, "Онлайн-каталоги", "", openCatalogSettings)
        ui.divider(island, 16, 0)
        ui.menuRow(island, null, "Импорт из Кинопоиска", "", host::chooseKinopoiskFile)
        ui.divider(island, 16, 0)
        ui.menuRow(island, null, "Оценки из публичного профиля", "") { host.chooseKinopoiskProfile(openCatalogSettings) }
        ui.divider(island, 16, 0)
        ui.menuRow(island, null, "Оценки Кинопоиска", "", host::showKinopoiskRatings)
        ui.divider(island, 16, 0)
        ui.menuRow(island, null, "О приложении", "") { showAbout(host, back) }
        return page(host, ui, "Настройки", back, island)
    }

    @JvmStatic
    fun showAbout(
        host: MainActivity,
        back: Runnable,
    ) {
        val ui = IosShelfUi(host)
        val island = island(ui)
        try {
            val version =
                host.packageManager
                    .getPackageInfo(host.packageName, 0)
                    .versionName
                    .orEmpty()
            ui.menuRow(island, null, "Версия", version, null)
            ui.divider(island, 16, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            // Local media credits remain available without package metadata.
        }
        ui.menuRow(island, null, "Источники медиа", "") { showCredits(host, back) }
        host.push(page(host, ui, "О приложении", back, island))
    }

    private fun showCredits(
        host: MainActivity,
        back: Runnable,
    ) {
        val body =
            try {
                host.assets
                    .open("media/open/credits.txt")
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText().trim() }
            } catch (_: IOException) {
                Toast.makeText(host, "Не удалось открыть источники", Toast.LENGTH_SHORT).show()
                return
            }
        val ui = IosShelfUi(host)
        val content = ui.column()
        val actions = island(ui)
        ui.menuRow(actions, null, "Скопировать источники", "") {
            host
                .getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("Источники медиа", body))
        }
        content.addView(actions)
        content.addView(
            ui.text("", 15f, Color.WHITE, false).apply {
                setPadding(0, ui.dp(16f), 0, 0)
                autoLinkMask = Linkify.WEB_URLS
                text = body
                setLinkTextColor(0xffdab0ff.toInt())
                movementMethod = LinkMovementMethod.getInstance()
            },
        )
        host.push(page(host, ui, "Источники медиа", back, content))
    }

    private fun island(ui: IosShelfUi): LinearLayout =
        ui.column().apply {
            background = ui.capsule(0xff1a1a1a.toInt(), 16f)
        }

    private fun page(
        host: MainActivity,
        ui: IosShelfUi,
        name: String,
        back: Runnable,
        body: View,
    ): View {
        val page =
            FrameLayout(host).apply {
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                tag = name
                id = R.id.settings_page
                setBackgroundColor(Color.BLACK)
            }
        val nav = FrameLayout(host)
        nav.addView(ui.headline(name, 20f, Color.WHITE), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        val frame = FrameLayout.LayoutParams(ui.dp(40f), ui.dp(40f), Gravity.START or Gravity.CENTER_VERTICAL)
        frame.leftMargin = ui.dp(16f)
        nav.addView(ui.backButton(back), frame)
        val scroll = ScrollView(host).apply { clipToPadding = false }
        val surface = BackdropSource(host)
        surface.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        page.addView(surface, FrameLayout.LayoutParams(-1, -1))
        surface.bindGlassIn(nav)
        ChromeFade.header(page, scroll, ui.dp(56f))
        page.addView(nav, FrameLayout.LayoutParams(-1, ui.dp(56f), Gravity.TOP))
        val content = ui.column()
        scroll.addView(content)
        content.setPadding(ui.dp(16f), ui.dp(68f), ui.dp(16f), host.chromeClearance() + ui.dp(16f))
        content.addView(body)
        return page
    }
}
