package org.vibeorg.yaps

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.ExecutorService

internal class KinopoiskRatingsView(
    private val host: MainActivity,
    private val library: Library,
    worker: ExecutorService,
) : FrameLayout(host) {
    private val ui = IosShelfUi(host)
    private val list =
        ListView(host).apply {
            setPadding(0, 0, 0, host.chromeClearance())
            clipToPadding = false
        }

    init {
        tag = "Оценки Кинопоиска"
        addView(list)
        worker.execute {
            val films = library.importedFilms().filter { library.importedRating(it) != 0 }
            host.runOnUiThread {
                if (!host.isDestroyed) showRatings(films)
            }
        }
    }

    private fun showRatings(films: List<Catalog.Item>) {
        if (films.isEmpty()) {
            val empty = ui.text("Здесь появятся ваши оценки из файла Кинопоиска", 16f, IosShelfUi.SUBTITLE, false)
            empty.setPadding(ui.dp(24f), ui.dp(24f), ui.dp(24f), 0)
            empty.gravity = Gravity.CENTER
            addView(empty, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))
            return
        }
        list.adapter =
            object : BaseAdapter() {
                override fun getCount() = films.size

                override fun getItem(position: Int) = films[position]

                override fun getItemId(position: Int) = position.toLong()

                override fun getView(
                    position: Int,
                    convertView: View?,
                    parent: ViewGroup,
                ): View {
                    val row = (convertView as LinearLayout?) ?: makeRow()
                    val item = getItem(position)
                    (row.getChildAt(0) as TextView).text = item.title
                    (row.getChildAt(1) as TextView).text = "${library.importedRating(item)} / 10"
                    return row
                }
            }
        list.setOnItemClickListener { _, _, position, _ -> host.open(films[position]) }
    }

    private fun makeRow(): LinearLayout =
        ui.row().apply {
            minimumHeight = ui.dp(56f)
            setPadding(ui.dp(16f), ui.dp(8f), ui.dp(16f), ui.dp(8f))
            val title = ui.text("", 16f, Color.WHITE, false)
            ui.lines(title, 2)
            addView(title, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(ui.text("", 16f, IosShelfUi.DIM_TEXT, true))
        }
}
