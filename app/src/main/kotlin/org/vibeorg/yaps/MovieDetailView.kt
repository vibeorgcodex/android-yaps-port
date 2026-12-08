package org.vibeorg.yaps

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.util.ArrayList
import java.util.LinkedHashMap
import java.util.TreeMap
import java.util.concurrent.Executor
import java.util.function.IntConsumer
import java.util.regex.Matcher

/** The scrollable MovieScreen. The destination owns selection and scroll, including while another title is open.  */
internal class MovieDetailView(
    private val host: MainActivity,
    catalog: Catalog,
    worker: Executor,
    seed: Catalog.Item,
) : ScrollView(host) {
    private val ui: IosShelfUi
    private val sections: DetailSections
    private val page: LinearLayout
    private val seasons = TreeMap<Int?, MutableList<Catalog.Item>?>()
    private var facts: FilmFacts?
    private var selectedSeason = 0
    private var expanded = false
    private var lastEpisode: Catalog.Item?
    private var preferredSeason = 0
    private var restoredEpisodeList: Bundle? = null

    init {
        ui = IosShelfUi(host)
        sections = DetailSections(host)
        setVerticalScrollBarEnabled(false)
        page = ui.column()
        page.setPadding(0, 0, 0, ui.dp(108f))
        addView(page)
        val seeds: JSONObject = if (host.usesPersonalCatalog()) JSONObject() else FilmFacts.index(host)
        val catalogue: MutableList<Catalog.Item> = catalog.local()
        facts = FilmFacts(seed, null, seeds, catalogue)
        setTag(facts!!.item)
        lastEpisode = host.lastViewedEpisode(seed)
        if (lastEpisode != null) preferredSeason = MovieDetailView.seasonOf(lastEpisode!!)
        val bundled: MutableList<Catalog.Item>? = catalog.bundledChildren(seed)
        setEpisodes(bundled!!)
        render()
        if (!host.usesPersonalCatalog()) {
            worker.execute(
                Runnable {
                    val row: JSONObject? = catalog.movieFactsRow(seed)
                    val episodes: MutableList<Catalog.Item>? = catalog.children(seed)
                    if (row == null && episodes == bundled) return@Runnable
                    val refreshed: FilmFacts? = if (row == null) null else FilmFacts(seed, row, seeds, catalogue)
                    host.runOnUiThread(
                        Runnable {
                            if (host.isDestroyed()) return@Runnable
                            val offset: Int = getScrollY()
                            if (refreshed != null) facts = refreshed
                            setTag(facts!!.item)
                            setEpisodes(episodes!!)
                            render()
                            host.updateMovieActions(this@MovieDetailView)
                            post(Runnable { scrollTo(0, offset) })
                            if (restoredEpisodeList != null && isAttachedToWindow()) restoreEpisodeList(restoredEpisodeList!!)
                        },
                    )
                },
            )
        }
    }

    private fun setEpisodes(episodes: MutableList<Catalog.Item>) {
        seasons.clear()
        for (episode: Catalog.Item in episodes) {
            val season: Int = MovieDetailView.seasonOf(episode)
            if (season > 0) {
                seasons
                    .computeIfAbsent(season) { ignored: Int? -> ArrayList<Catalog.Item>() }!!
                    .add(episode)
            }
        }
        if (seasons.containsKey(preferredSeason)) {
            selectedSeason = preferredSeason
        } else if (!seasons.isEmpty() && !seasons.containsKey(selectedSeason)) {
            selectedSeason = seasons.firstKey()!!
        }
    }

    fun savePosition(state: Bundle) {
        state.putInt("movieSeason", selectedSeason)
        state.putBoolean("movieSynopsisExpanded", expanded)
        state.putInt("movieScroll", getScrollY())
    }

    fun restorePosition(state: Bundle) {
        preferredSeason = state.getInt("movieSeason", preferredSeason)
        if (seasons.containsKey(preferredSeason)) selectedSeason = preferredSeason
        expanded = state.getBoolean("movieSynopsisExpanded")
        render()
        post(Runnable { scrollTo(0, state.getInt("movieScroll")) })
    }

    fun titleLogo(): String = facts!!.logo

    fun previewItem(): Catalog.Item {
        val episodes: MutableList<Catalog.Item>? = seasons.get(selectedSeason)
        if (episodes == null || episodes.isEmpty()) return facts!!.item
        if (lastEpisode != null) {
            for (episode: Catalog.Item in episodes) if (episode.id == lastEpisode!!.id) return episode
        }
        return episodes.get(0)
    }

    fun watch() {
        playPreview(previewItem())
    }

    private fun playPreview(target: Catalog.Item) {
        val episodes: MutableList<Catalog.Item>? =
            seasons.get(MovieDetailView.seasonOf(target))
        if (episodes == null || episodes.isEmpty()) {
            host.play(
                target,
                mutableListOf<Catalog.Item>(),
            )
        } else {
            lastEpisode = target
            host.playChild(facts!!.item, target, episodes)
        }
    }

    private fun render() {
        page.removeAllViews()
        page.addView(EntityHeaderView.movie(host, facts!!.item, facts))
        val content: LinearLayout = ui.column()
        content.setPadding(ui.dp(16f), 0, ui.dp(16f), 0)
        content.setClipToPadding(false)
        page.addView(content)
        if (!seasons.isEmpty()) episodes(content)
        preview(content)
        if (!facts!!.synopsis.isEmpty()) synopsis(content)
        val peopleWidth: Int =
            kotlin.math.min(160, kotlin.math.max(84, java.lang.Math.round((viewportDp() - 48) / 3.2f)))
        if (!facts!!.cast.isEmpty()) {
            sections
                .shelf(
                    content,
                    "В главных ролях",
                    facts!!.cast,
                    peopleWidth,
                    true,
                    java.util.function.Consumer { person: Catalog.Item? -> this.openPerson(person) },
                ).setId(R.id.movie_cast)
        }
        if (!facts!!.crew.isEmpty()) {
            sections
                .shelf(
                    content,
                    "Съёмочная группа",
                    facts!!.crew,
                    peopleWidth,
                    true,
                    java.util.function.Consumer { person: Catalog.Item? -> this.openPerson(person) },
                ).setId(R.id.movie_crew)
        }
        details(content)
        if (!("episode" == facts!!.item.type)) host.addRating(content, facts!!.item)
        similar(content)
    }

    private fun openPerson(person: Catalog.Item?) {
        host.showDetail(checkNotNull(person), facts!!.item)
    }

    private fun preview(content: LinearLayout) {
        val target: Catalog.Item = previewItem()
        if (host.usesPersonalCatalog() && target.media.isEmpty()) return
        val source: String = OpenMedia.videoCaption(target)
        val action: String = OpenMedia.videoActionLabel(target)
        val tile: FrameLayout = FrameLayout(host)
        tile.setBackground(ui.capsule(MainActivity.PANEL, 20f))
        tile.setClipToOutline(true)
        val height: Int =
            kotlin.math.min(
                java.lang.Math.round((viewportDp() - 32) * 1.25f),
                kotlin.math.max(156, host.getResources().getConfiguration().screenHeightDp - 120),
            )
        val frame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, ui.dp(height.toFloat()))
        frame.topMargin = ui.dp(16f)
        content.addView(tile, frame)
        val still: String = OpenMedia.videoArtwork(target)
        val artwork: View = if (still.isEmpty()) host.art(facts!!.item, 0f) else host.exactArtwork(still, 0f)
        tile.addView(artwork, FrameLayout.LayoutParams(-1, -1))
        val fade: View = View(host)
        fade.setBackground(
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(android.graphics.Color.TRANSPARENT, 0x18000000, -0x1a000000),
            ),
        )
        tile.addView(fade, FrameLayout.LayoutParams(-1, -1))
        tile.addView(
            ui.icon("iconPlay", null, 52f, 32f, android.graphics.Color.WHITE, null),
            FrameLayout.LayoutParams(ui.dp(52f), ui.dp(52f), Gravity.CENTER),
        )
        val caption: LinearLayout = ui.column()
        caption.setPadding(ui.dp(24f), ui.dp(8f), ui.dp(24f), ui.dp(24f))
        caption.addView(ui.headline(action, 24f, android.graphics.Color.WHITE))
        if (!source.isEmpty()) caption.addView(ui.text(source, 15f, -0x19000001, false))
        tile.addView(caption, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        tile.setContentDescription(if (source.isEmpty()) action else action + ", " + source)
        tile.setOnClickListener(View.OnClickListener { v: View? -> playPreview(target) })
    }

    private fun synopsis(content: LinearLayout) {
        val block: LinearLayout = ui.column()
        block.setPadding(0, ui.dp(20f), 0, ui.dp(8f))
        content.addView(block)
        drawSynopsis(block)
    }

    private fun drawSynopsis(block: LinearLayout) {
        block.removeAllViews()
        var text: String = facts!!.synopsis
        val longText: Boolean = text.length > 500
        if (!expanded && longText) {
            val cut: Int = text.lastIndexOf(' ', 500)
            text = text.substring(0, if (cut > 0) cut else 500).trim { it <= ' ' } + "…"
        }
        val paragraphs: Array<String?> =
            text.split("\\n+".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()
        for (i: Int in paragraphs.indices) {
            if (paragraphs[i]!!.trim { it <= ' ' }.isEmpty()) continue
            val paragraph: TextView =
                ui.text(paragraphs[i]!!.trim { it <= ' ' }, 18f, android.graphics.Color.WHITE, false)
            paragraph.setPadding(
                ui.dp((if (i % 2 == 0) 8 else 32).toFloat()),
                ui.dp(8f),
                ui.dp((if (i % 2 == 0) 32 else 0).toFloat()),
                ui.dp(8f),
            )
            block.addView(paragraph)
        }
        if (longText) {
            val more: TextView =
                ui.text(if (expanded) "Свернуть" else "Читать полностью", 16f, android.graphics.Color.WHITE, true)
            more.setPadding(ui.dp(8f), ui.dp(8f), 0, ui.dp(8f))
            more.setMinimumHeight(ui.dp(44f))
            more.setOnClickListener(
                View.OnClickListener { v: View? ->
                    expanded = !expanded
                    drawSynopsis(block)
                },
            )
            block.addView(more)
        }
    }

    fun restoreEpisodeList(frame: Bundle) {
        if (seasons.isEmpty()) {
            restoredEpisodeList = frame
            return
        }
        restoredEpisodeList = null
        val season: Int = frame.getInt("episodeSeason", selectedSeason)
        val destination: SeriesEpisodesView =
            SeriesEpisodesView(
                host,
                facts!!.item,
                seasons,
                if (seasons.containsKey(season)) season else selectedSeason,
                IntConsumer { number: Int -> this.selectSeason(number) },
            )
        host.push(destination)
        destination.restoreList(frame)
    }

    private fun episodes(content: LinearLayout) {
        sections.heading(
            content,
            "Сезоны и эпизоды",
            Runnable {
                host.push(
                    SeriesEpisodesView(
                        host,
                        facts!!.item,
                        seasons,
                        selectedSeason,
                        IntConsumer { number: Int -> this.selectSeason(number) },
                    ),
                )
            },
        )
        val numbers: MutableList<Int?> = ArrayList<Int?>(seasons.keys)
        val controls: LinearLayout = ui.column()
        controls.setId(R.id.movie_seasons)
        content.addView(controls)
        val scroller: HorizontalScrollView = ui.horizontalScroll()
        scroller.setId(R.id.movie_episodes)
        scroller.setClipToPadding(false)
        scroller.setPadding(ui.dp(16f), 0, ui.dp(16f), 0)
        val strip: LinearLayout = ui.row()
        scroller.addView(strip)
        if (numbers.size > 1) {
            val labels: Array<String?> = arrayOfNulls<String>(numbers.size)
            for (i: Int in labels.indices) labels[i] = "Сезон " + numbers.get(i)
            controls.addView(
                ui.tabs(
                    labels,
                    numbers.indexOf(selectedSeason),
                    true,
                    IntConsumer { i: Int -> selectSeason(numbers.get(i)!!) },
                ),
            )
        } else {
            controls.addView(ui.text("Сезон " + selectedSeason, 15f, MainActivity.SUBTLE, true))
        }
        val frame: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
        frame.topMargin = ui.dp(12f)
        frame.rightMargin = -ui.dp(16f)
        frame.leftMargin = frame.rightMargin
        content.addView(scroller, frame)
        episodeStrip(strip)
    }

    private fun selectSeason(number: Int) {
        if (selectedSeason == number) return
        selectedSeason = number
        preferredSeason = number
        val offset: Int = getScrollY()
        render()
        host.updateMovieActions(this)
        post(Runnable { scrollTo(0, offset) })
    }

    private fun episodeStrip(strip: LinearLayout) {
        strip.removeAllViews()
        val episodes: MutableList<Catalog.Item>? = seasons.get(selectedSeason)
        val width: Int = java.lang.Math.round(IosContentLayout.shelfCard(viewportDp().toFloat(), 1, 8, 244f))
        // The full season is available in the virtualized list. Keep the title carousel bounded.
        for (episode: Catalog.Item? in episodes!!.subList(0, kotlin.math.min(12, episodes.size))) {
            val card: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(width.toFloat()), -2)
            card.rightMargin = ui.dp(8f)
            strip.addView(
                sections.card(
                    checkNotNull(episode),
                    width,
                    java.lang.Math.round(width * 9f / 16f),
                    false,
                    java.util.function.Consumer { target: Catalog.Item? -> this.playPreview(target!!) },
                ),
                card,
            )
        }
    }

    private fun details(content: LinearLayout) {
        val rows: MutableMap<String?, String?> = LinkedHashMap<String?, String?>(facts!!.rows)
        val rating: Int = host.importedRating(facts!!.item)
        if (rating > 0) rows.put("Моя оценка", rating.toString() + " / 10")
        if (rows.isEmpty()) return
        sections.heading(content, "Подробности")
        val table: LinearLayout = ui.column()
        table.setId(R.id.movie_facts)
        content.addView(table)
        val labelWidth: Int = kotlin.math.min(128, (viewportDp() - 32) / 3)
        for (fact: MutableMap.MutableEntry<String?, String?> in rows.entries) {
            val row: LinearLayout = ui.row()
            row.setGravity(Gravity.TOP)
            row.setPadding(0, ui.dp(14f), 0, ui.dp(14f))
            val label: TextView = ui.text(fact.key, 15f, IosShelfUi.SUBTITLE, false)
            label.setPadding(ui.dp(8f), 0, ui.dp(8f), 0)
            row.addView(label, LinearLayout.LayoutParams(ui.dp(labelWidth.toFloat()), -2))
            row.addView(
                ui.text(fact.value, 16f, android.graphics.Color.WHITE, false),
                LinearLayout.LayoutParams(0, -2, 1f),
            )
            table.addView(row)
            ui.divider(table, 0, 0)
        }
        if (!facts!!.item.url.isEmpty()) {
            ui.menuRow(table, null, "Открыть источник", "", Runnable { host.openSource(facts!!.item.url) })
        }
    }

    private fun similar(content: LinearLayout) {
        if (facts!!.similar.isEmpty()) return
        sections.heading(content, "Похожее")
        val grid: LinearLayout = ui.column()
        grid.setId(R.id.movie_related)
        content.addView(grid)
        val width: Int = (viewportDp() - 44) / 3
        var start: Int = 0
        while (start < facts!!.similar.size) {
            val row: LinearLayout = ui.row()
            val line: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
            line.topMargin = ui.dp(8f)
            grid.addView(row, line)
            for (column: Int in 0..2) {
                val cell: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                if (column > 0) cell.leftMargin = ui.dp(6f)
                val index: Int = start + column
                if (index >= facts!!.similar.size) {
                    row.addView(View(host), cell)
                } else {
                    row.addView(
                        sections.card(
                            facts!!.similar.get(index),
                            width,
                            java.lang.Math.round(width * 1.5f),
                            false,
                            java.util.function.Consumer { item: Catalog.Item? -> host.open(item) },
                        ),
                        cell,
                    )
                }
            }
            start += 3
        }
    }

    private fun viewportDp(): Int {
        val actual: Int =
            if (getWidth() > 0) {
                java.lang.Math.round(getWidth() / getResources().getDisplayMetrics().density)
            } else {
                host.getResources().getConfiguration().screenWidthDp
            }
        return kotlin.math.max(150, kotlin.math.min(1100, actual))
    }

    companion object {
        private val EPISODE: java.util.regex.Pattern =
            java.util.regex.Pattern
                .compile("-s(\\d+)e(\\d+)$")

        private fun seasonOf(episode: Catalog.Item): Int {
            val number: Matcher = MovieDetailView.EPISODE.matcher(episode.id)
            if (number.find()) {
                try {
                    return number.group(1).toInt()
                } catch (ignored: java.lang.NumberFormatException) {
                    // Outside the range of season numbers.
                }
            }
            return 0
        }
    }
}
