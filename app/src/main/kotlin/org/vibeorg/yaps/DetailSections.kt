package org.vibeorg.yaps

import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.ArrayList
import java.util.LinkedHashMap

/** The numbered album track list and horizontal editorial shelves on entity screens.  */
internal class DetailSections(
    private val host: MainActivity,
) {
    private val ui: IosShelfUi

    init {
        this.ui = IosShelfUi(host)
    }

    fun trackRow(
        track: Catalog.Item,
        number: Int,
    ): View {
        val row: FrameLayout = FrameLayout(host)
        row.setMinimumHeight(ui.dp(56f))
        row.setContentDescription(number.toString() + ". " + track.title)
        val content: LinearLayout = ui.row()
        content.setPadding(ui.dp(8f), ui.dp(4f), 0, ui.dp(4f))
        row.addView(content, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
        val index: TextView = ui.text(number.toString(), 15f, IosShelfUi.SUBTITLE, false)
        index.setGravity(Gravity.CENTER)
        content.addView(index, LinearLayout.LayoutParams(ui.dp((if (number >= 100) 28 else 18).toFloat()), -2))
        val titles: LinearLayout = ui.column()
        val textBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        textBox.leftMargin = ui.dp(6f)
        content.addView(titles, textBox)
        caption(titles, track.title, android.graphics.Color.WHITE, 1)
        if (!track.subtitle.isEmpty()) caption(titles, track.subtitle, IosShelfUi.SUBTITLE, 1)
        content.addView(
            ui.icon(
                "iconMore",
                "Действия " + track.title,
                40f,
                20f,
                IosShelfUi.SUBTITLE,
                Runnable { host.showItemMenu(track) },
            ),
        )
        val line: View = View(host)
        line.setBackgroundColor(IosShelfUi.DIVIDER)
        row.addView(line, FrameLayout.LayoutParams(-1, kotlin.math.max(1, ui.dp(.67f)), Gravity.BOTTOM))
        return row
    }

    fun related(
        content: LinearLayout,
        parent: Catalog.Item,
        entries: MutableList<Catalog.Item>,
    ) {
        val shelves: LinkedHashMap<String?, MutableList<Catalog.Item>?> =
            LinkedHashMap<String?, MutableList<Catalog.Item>?>()
        for (entry: Catalog.Item in entries) {
            if (entry.key() == parent.key()) continue
            val label: String?
            when (parent.type) {
                "book" -> label = "Книги писателя"
                "album" -> label = "Другие альбомы"
                "artist" -> label = "Альбомы"
                "person" -> label = if (entry.type == "book") "Книги" else "Фильмы и сериалы"
                else -> label = if (entry.type == "person") "В ролях" else "Похожие фильмы"
            }
            shelves
                .computeIfAbsent(label) { ignored: String? -> ArrayList<Catalog.Item>() }!!
                .add(entry)
        }
        for (label: String? in shelves.keys) {
            val viewport: Int =
                if (content.getWidth() > 0) {
                    content.getWidth()
                } else {
                    host.getResources().getDisplayMetrics().widthPixels
                }
            val width: Int = java.lang.Math.round(viewport / host.getResources().getDisplayMetrics().density / 3)
            shelf(
                content,
                label,
                shelves.getValue(label) ?: mutableListOf(),
                width,
                false,
                java.util.function.Consumer { item: Catalog.Item? -> host.open(item) },
            )
        }
    }

    fun shelf(
        content: LinearLayout,
        label: String?,
        entries: MutableList<Catalog.Item>,
        width: Int,
        portraits: Boolean,
        open: java.util.function.Consumer<Catalog.Item?>,
    ): HorizontalScrollView {
        var width: Int = width
        heading(content, label)
        val scroll: HorizontalScrollView = ui.horizontalScroll()
        val strip: LinearLayout = ui.row()
        strip.setGravity(Gravity.TOP)
        scroll.addView(strip, FrameLayout.LayoutParams(-2, -2))
        val leading: Int = content.getPaddingLeft()
        val trailing: Int = content.getPaddingRight()
        content.setClipToPadding(false)
        scroll.setClipToPadding(false)
        scroll.setPadding(leading, 0, trailing, 0)
        val stripFrame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
        stripFrame.leftMargin = -leading
        stripFrame.rightMargin = -trailing
        content.addView(scroll, stripFrame)
        val density: Float = host.getResources().getDisplayMetrics().density
        val viewport: Float =
            if (content.getWidth() > 0) {
                content.getWidth() / density
            } else {
                kotlin.math.min(1100, host.getResources().getConfiguration().screenWidthDp).toFloat()
            }
        val leadingDp: Float = leading / density
        val whole: Int =
            kotlin.math.max(1, java.lang.Math.round((viewport - leadingDp - IosContentLayout.PEEK) / (width + 8)))
        val cardWidth: Float = IosContentLayout.peekWidth(viewport, leadingDp, whole, 8f)
        width = java.lang.Math.round(cardWidth)
        for (entry: Catalog.Item in entries) {
            val height: Int =
                java.lang.Math.round(if (portraits || IosShelfUi.poster(entry)) cardWidth * 1.5f else cardWidth)
            val frame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(cardWidth), -2)
            frame.rightMargin = ui.dp(8f)
            strip.addView(card(entry, width, height, portraits, open), frame)
        }
        return scroll
    }

    @JvmOverloads
    fun heading(
        content: LinearLayout,
        name: String?,
        action: Runnable? = null,
    ) {
        val before: Int = content.getChildCount()
        ui.heading(content, name, action, 24, 12)
        val row: ViewGroup = content.getChildAt(before) as ViewGroup
        // DetailSections already has its 16 dp outer inset.
        row.setPadding(0, row.getPaddingTop(), 0, row.getPaddingBottom())
        if (android.os.Build.VERSION.SDK_INT >= 28) row.getChildAt(0).setAccessibilityHeading(true)
    }

    fun card(
        entry: Catalog.Item,
        width: Int,
        height: Int,
        portrait: Boolean,
        open: java.util.function.Consumer<Catalog.Item?>,
    ): LinearLayout {
        val card: LinearLayout = ui.column()
        var art: View? = if (portrait) host.art(entry, 8f) else ui.artwork(entry, width, height)
        if (portrait && entry.image.isEmpty()) {
            val initials: TextView = ui.headline(initials(entry.title), 26f, IosShelfUi.SUBTITLE)
            initials.setGravity(Gravity.CENTER)
            initials.setBackground(ui.capsule(MainActivity.PANEL, 8f))
            art = initials
        }
        card.addView(art, LinearLayout.LayoutParams(-1, ui.dp(height.toFloat())))
        val title: TextView = caption(card, entry.title, android.graphics.Color.WHITE, 2)
        title.setPadding(0, ui.dp(6f), 0, 0)
        if (!entry.subtitle.isEmpty()) caption(card, entry.subtitle, IosShelfUi.SUBTITLE, 2)
        card.setOnClickListener(View.OnClickListener { v: View? -> open.accept(entry) })
        card.setContentDescription(if (entry.subtitle.isEmpty()) entry.title else entry.title + ", " + entry.subtitle)
        return card
    }

    private fun initials(name: String): String {
        val words: Array<String?> =
            name
                .trim { it <= ' ' }
                .split("\\s+".toRegex())
                .dropLastWhile { it.isEmpty() }
                .toTypedArray()
        if (words.size == 0 || words[0]!!.isEmpty()) return ""
        return words[0]!!.substring(0, 1) + (if (words.size > 1) words[words.size - 1]!!.substring(0, 1) else "")
    }

    private fun caption(
        parent: LinearLayout,
        text: String?,
        ink: Int,
        lines: Int,
    ): TextView {
        val label: TextView = ui.text(text, 15f, ink, false)
        label.setMaxLines(lines)
        label.setEllipsize(TextUtils.TruncateAt.END)
        parent.addView(label)
        return label
    }
}
