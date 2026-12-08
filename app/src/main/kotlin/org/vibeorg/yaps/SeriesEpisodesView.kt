package org.vibeorg.yaps

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.AdapterView.OnItemClickListener
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import org.vibeorg.yaps.SeriesEpisodesView.EpisodeRow
import org.vibeorg.yaps.SeriesEpisodesView.EpisodeRows
import java.util.ArrayList
import java.util.SortedMap
import java.util.TreeMap
import java.util.function.IntConsumer

/** Pinned season chips and recycled episode rows from SeriesEpisodesScreen.  */
internal class SeriesEpisodesView(
    private val host: MainActivity,
    parent: Catalog.Item,
    source: SortedMap<Int?, MutableList<Catalog.Item>?>,
    selectedSeason: Int,
    selection: IntConsumer,
) : LinearLayout(host) {
    private val ui: IosShelfUi
    private val parent: Catalog.Item?
    private val seasons: SortedMap<Int?, MutableList<Catalog.Item>?>
    private val numbers: MutableList<Int?>
    private val labels: Array<String?>
    private val filters: LinearLayout
    private val list: ListView
    private val selection: IntConsumer
    private var episodes: MutableList<Catalog.Item>? = null
    private var selectedSeason = 0

    init {
        this.parent = parent
        this.selection = selection
        ui = IosShelfUi(host)
        seasons = TreeMap<Int?, MutableList<Catalog.Item>?>(source)
        numbers = ArrayList<Int?>(seasons.keys)
        labels = arrayOfNulls<String>(numbers.size)
        for (i: Int in labels.indices) {
            val season: Int = numbers.get(i)!!
            labels[i] =
                season.toString() + " сезон, " + SeriesEpisodesView.countText(seasons.get(season)!!.size)
        }
        setOrientation(LinearLayout.VERTICAL)
        setTag(parent.title)
        filters = ui.column()
        filters.setPadding(0, ui.dp(8f), 0, ui.dp(8f))
        addView(filters)
        list = ListView(host)
        list.setDivider(null)
        list.setVerticalScrollBarEnabled(false)
        list.setPadding(ui.dp(16f), 0, ui.dp(16f), host.chromeClearance() + ui.dp(16f))
        list.setClipToPadding(false)
        list.setOnItemClickListener(
            OnItemClickListener { view: AdapterView<*>?, cell: View?, index: Int, id: Long ->
                host.playChild(
                    parent,
                    episodes!!.get(index),
                    episodes.orEmpty(),
                )
            },
        )
        addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        select(selectedSeason)
    }

    fun saveRoute(frame: Bundle) {
        frame.putInt("episodeSeason", selectedSeason)
        frame.putInt("episodeFirst", list.getFirstVisiblePosition())
        val first: View? = list.getChildAt(0)
        frame.putInt("episodeTop", if (first == null) 0 else first.getTop())
    }

    fun restoreList(frame: Bundle) {
        list.setSelectionFromTop(frame.getInt("episodeFirst"), frame.getInt("episodeTop"))
    }

    private fun select(number: Int) {
        selectedSeason = number
        episodes = seasons.get(number)
        selection.accept(number)
        filters.removeAllViews()
        filters.addView(
            ui.tabs(
                labels,
                numbers.indexOf(number),
                true,
                IntConsumer { i: Int -> select(numbers.get(i)!!) },
            ),
        )
        list.setAdapter(EpisodeRows())
    }

    private inner class EpisodeRows : BaseAdapter() {
        override fun getCount(): Int = episodes!!.size

        override fun getItem(index: Int): Catalog.Item? = episodes!!.get(index)

        override fun getItemId(index: Int): Long = index.toLong()

        override fun getView(
            index: Int,
            convertView: View?,
            container: ViewGroup?,
        ): View {
            val row: EpisodeRow = if (convertView == null) EpisodeRow() else convertView as EpisodeRow
            row.bind(getItem(index)!!)
            return row
        }
    }

    private inner class EpisodeRow : LinearLayout(host) {
        @JvmField val artwork: FrameLayout

        @JvmField val title: TextView

        @JvmField val detail: TextView

        init {
            setGravity(Gravity.CENTER_VERTICAL)
            setPadding(0, ui.dp(8f), 0, ui.dp(8f))
            artwork = FrameLayout(host)
            addView(artwork, LinearLayout.LayoutParams(ui.dp(96f), ui.dp(54f)))
            val copy: LinearLayout = ui.column()
            copy.setPadding(ui.dp(12f), 0, 0, 0)
            title = ui.text("", 16f, MainActivity.INK, true)
            ui.lines(title, 2)
            detail = ui.text("", 15f, IosShelfUi.SUBTITLE, false)
            copy.addView(title)
            copy.addView(detail)
            addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        }

        fun bind(episode: Catalog.Item) {
            title.setText(episode.title)
            detail.setText(episode.subtitle + (if (episode.duration >= 60) " • " + episode.duration / 60 + " мин" else ""))
            artwork.removeAllViews()
            artwork.addView(host.art(episode, 8f))
        }
    }

    companion object {
        private fun countText(count: Int): String {
            val units: Int = count % 10
            val teens: Int = count % 100
            val form: String =
                if (units == 1 && teens != 11) {
                    "серия"
                } else {
                    if (units >= 2 && units <= 4 && (teens < 12 || teens > 14)) {
                        "серии"
                    } else {
                        "серий"
                    }
                }
            return count.toString() + " " + form
        }
    }
}
