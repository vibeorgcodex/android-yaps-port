package org.vibeorg.yaps

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** A search hit and a filmography entry share the same cover, caption and collection action.  */
internal object CatalogResultRow {
    fun append(
        host: MainActivity,
        ui: IosShelfUi,
        content: LinearLayout,
        item: Catalog.Item,
        domain: Int,
        open: java.lang.Runnable,
    ) {
        CatalogResultRow.appendRow(host, ui, content, item, domain, open, null, null, false)
    }

    @JvmStatic
    fun appendSearch(
        host: MainActivity,
        ui: IosShelfUi,
        content: LinearLayout,
        item: Catalog.Item,
        domain: Int,
        open: java.lang.Runnable,
        play: View?,
        watch: java.lang.Runnable?,
    ) {
        CatalogResultRow.appendRow(host, ui, content, item, domain, open, play, watch, true)
    }

    private fun appendRow(
        host: MainActivity,
        ui: IosShelfUi,
        content: LinearLayout,
        item: Catalog.Item,
        domain: Int,
        open: java.lang.Runnable,
        play: View?,
        watch: java.lang.Runnable?,
        search: Boolean,
    ) {
        val result: LinearLayout = ui.row()
        result.setPadding(ui.dp(16f), ui.dp(8f), ui.dp(16f), ui.dp(8f))
        val music: Boolean = domain == 1
        val width: Int = if (music) 80 else 76
        val tall: Boolean = if (search) SearchEntity.poster(item) else IosShelfUi.poster(item)
        val height: Int = if (tall) 114 else width
        val artwork: FrameLayout = FrameLayout(host)
        val cover: View? =
            if (search) {
                SearchEntity.artwork(host, item, (if (SearchEntity.round(item)) width else 8).toFloat())
            } else {
                ui.artwork(item, width, height)
            }
        artwork.addView(cover, FrameLayout.LayoutParams(-1, -1))
        if (play != null) {
            val pin: FrameLayout.LayoutParams =
                FrameLayout.LayoutParams(ui.dp(32f), ui.dp(32f), Gravity.BOTTOM or Gravity.LEFT)
            pin.setMargins(ui.dp(4f), 0, 0, ui.dp(4f))
            artwork.addView(play, pin)
        }
        result.addView(artwork, LinearLayout.LayoutParams(ui.dp(width.toFloat()), ui.dp(height.toFloat())))
        val captions: LinearLayout = ui.column()
        val title: TextView =
            ui.text(item.title, (if (music) 15 else 18).toFloat(), android.graphics.Color.WHITE, !music)
        ui.lines(title, 2)
        captions.addView(title)
        val subtitle: String = if (search) SearchEntity.subtitle(item) else item.subtitle
        if (!subtitle.isEmpty()) {
            val detail: TextView = ui.text(subtitle, 13f, IosShelfUi.SUBTITLE, false)
            ui.lines(detail, if (search) 1 else 2)
            captions.addView(detail)
        }
        if (watch != null) {
            val button: View = host.detailButton("Смотреть", "iconPlay", "Смотреть " + item.title, 32, false, watch)
            val box: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, ui.dp(32f))
            box.topMargin = ui.dp(6f)
            captions.addView(button, box)
        }
        val captionsBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        captionsBox.leftMargin = ui.dp(12f)
        result.addView(captions, captionsBox)
        if (item.isOtt || "movie" == item.type || "series" == item.type || "book" == item.type ||
            "audiobook" == item.type || music
        ) {
            val action: FrameLayout =
                ui.icon(
                    CatalogResultRow.saveGlyph(host, item, domain),
                    "Сохранить " + item.title,
                    40f,
                    20f,
                    if (host.isSaved(item)) -0x5ccd01 else IosShelfUi.SUBTITLE,
                    null,
                )
            action.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES)
            action.setOnClickListener(
                View.OnClickListener { v: View? ->
                    val saved: Boolean = host.toggleSaved(item)
                    val image: ImageView = action.getChildAt(0) as ImageView
                    IosAssets.transitionIcon(image, CatalogResultRow.saveGlyph(host, item, domain))
                    image.setColorFilter(
                        if (saved) -0x5ccd01 else IosShelfUi.SUBTITLE,
                        android.graphics.PorterDuff.Mode.SRC_IN,
                    )
                },
            )
            result.addView(action)
        }
        result.setTag(item.key())
        result.setOnClickListener(View.OnClickListener { v: View? -> open.run() })
        content.addView(result)
        ui.divider(content, 16, 16)
    }

    private fun saveGlyph(
        host: MainActivity,
        item: Catalog.Item,
        domain: Int,
    ): String {
        if ("book" == item.type || "audiobook" == item.type) return if (host.isSaved(item)) "iconDone" else "iconAdd"
        if (domain == 2) return if (host.isSaved(item)) "iconBookmarkFilled" else "iconBookmark"
        return if (host.isSaved(item)) "iconLiked" else "iconLike"
    }
}
