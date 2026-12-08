package org.vibeorg.yaps

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayList

internal object PublicBookDetail {
    @JvmStatic fun create(
        host: MainActivity,
        item: Catalog.Item,
        edition: JSONObject,
    ): ScrollView {
        val ui: IosShelfUi = IosShelfUi(host)
        val page: ScrollView = ScrollView(host)
        page.setTag(item)
        val body: LinearLayout = ui.column()
        body.setPadding(ui.dp(20f), ui.dp(84f), ui.dp(20f), host.chromeClearance() + ui.dp(28f))
        page.addView(body)
        val audio: Boolean = "audiobook" == item.type
        val poster: LinearLayout.LayoutParams =
            LinearLayout.LayoutParams(
                ui.dp((if (audio) 200 else 150).toFloat()),
                ui.dp((if (audio) 200 else 224).toFloat()),
            )
        poster.gravity = Gravity.CENTER_HORIZONTAL
        poster.bottomMargin = ui.dp(20f)
        val graphic: View = ui.artwork(item, if (audio) 200 else 150, if (audio) 200 else 224)
        graphic.setContentDescription(item.title)
        body.addView(graphic, poster)
        body.addView(ui.headline(item.title, 28f, android.graphics.Color.WHITE))
        if (!item.subtitle.isEmpty()) body.addView(ui.text(item.subtitle, 17f, IosShelfUi.SUBTITLE, false))
        val narrators: JSONArray? = edition.optJSONArray("readers")
        if (narrators != null && narrators.length() > 0) {
            val names: MutableList<String?> = ArrayList<String?>()
            for (i: Int in 0..<narrators.length()) names.add(narrators.optString(i))
            body.addView(
                ui.text(
                    "Читают · " + java.lang.String.join(", ", names),
                    16f,
                    IosShelfUi.SUBTITLE,
                    false,
                ),
            )
        }
        val age: String = edition.optString("age")
        if (!age.isEmpty()) body.addView(ui.text(age, 14f, IosShelfUi.SUBTITLE, false))
        for (field: Array<String?> in arrayOf<Array<String?>>(
            arrayOf<String?>("publisher", "Издательство"),
            arrayOf<String?>("publicationDate", "Дата публикации"),
            arrayOf<String?>("isbn", "ISBN"),
            arrayOf<String?>("pages", "Страницы"),
            arrayOf<String?>("language", "Язык"),
        )) {
            val value: String = edition.optString(field[0])
            if (!value.isEmpty()) {
                body.addView(
                    ui.text(
                        field[1] + " · " + value,
                        15f,
                        IosShelfUi.SUBTITLE,
                        false,
                    ),
                )
            }
        }
        if (!item.description.isEmpty()) {
            val summary: TextView = ui.text(item.description, 16f, android.graphics.Color.WHITE, false)
            summary.setPadding(0, ui.dp(16f), 0, ui.dp(16f))
            body.addView(summary)
        }
        val own: Catalog.Item? = host.publicBooks().ownedEdition(item)
        if (own != null) {
            val action: String = if (audio) "Слушать" else "Читать"
            body.addView(
                host.detailButton(
                    action,
                    if (audio) "iconHeadphones" else "iconRead",
                    action,
                    48,
                    true,
                    Runnable { host.openRecent(own) },
                ),
            )
        }
        val target: Catalog.Item? = host.publicBooks().resource(edition.optString("target"))
        if (target != null && !(target.key() == item.key())) {
            body.addView(
                host.detailButton(
                    target.title,
                    "iconChevronRight",
                    target.title,
                    48,
                    true,
                    Runnable { host.open(target) },
                ),
            )
        }
        val members: MutableList<Catalog.Item> =
            host.publicBooks().placements(edition.optJSONArray("members"), !host.isPersonalMode)
        if (!members.isEmpty()) CatalogShelves(host).media(body, "В подборке", members, 3, false)
        if (!item.url.isEmpty()) {
            body.addView(
                host.detailButton(
                    "Открыть в Яндекс Книгах",
                    "iconChevronRight",
                    "Открыть в Яндекс Книгах",
                    48,
                    true,
                    Runnable { host.openSource(item.url) },
                ),
            )
        }
        return page
    }
}
