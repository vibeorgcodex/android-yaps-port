package org.vibeorg.yaps

import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.vibeorg.yaps.BookDetailView.Tags
import org.vibeorg.yaps.BookVersions.Print
import java.util.ArrayList
import java.util.concurrent.ExecutorService
import java.util.function.BiConsumer
import java.util.function.IntConsumer

/** One work with text and audio versions, backed by the reader and the shared audio queue.  */
internal class BookDetailView private constructor(
    private val host: MainActivity,
    private val catalog: Catalog,
    private val network: ExecutorService,
    item: Catalog.Item,
) : ScrollView(host) {
    private val ui: IosShelfUi
    private var printTask: java.util.concurrent.Future<*>? = null
    private var audioTask: java.util.concurrent.Future<*>? = null
    private var generation = 0
    private var printComplete = false
    private var audioComplete = false
    private val content: LinearLayout
    private val names: LinearLayout
    private val stats: LinearLayout
    private val actions: LinearLayout
    private val sections: LinearLayout
    private val covers: BookCoverPager
    private val selected: Catalog.Item
    private val publicEdition: Boolean
    private val ownerEdition: Catalog.Item?
    private val bundledText: String
    private val metrics: BookMetrics
    private var print: Print
    private var audio: BookVersions.Audio
    private var editions: MutableList<Catalog.Item>
    private var readTogether: MutableList<Catalog.Item>
    private var listenTogether: MutableList<Catalog.Item> =
        mutableListOf<Catalog.Item>()
    private var audioSelected = false

    init {
        ui = IosShelfUi(host)
        setTag(item)
        setFillViewport(true)
        setVerticalScrollBarEnabled(false)
        selected = item
        publicEdition = catalog.publicBooks!!.contains(item)
        ownerEdition = if (publicEdition) catalog.publicBooks.ownedEdition(item) else null
        val work: Catalog.Item = BookVersions.printEdition(catalog, item)
        bundledText = if (work.description.isEmpty()) OpenMedia.synopsisExcerpt(host, work) else ""
        metrics = BookMetrics(work)
        print = Print(work, JSONObject())
        audio = BookVersions.availableAudio(catalog, work, item)
        editions = BookVersions.localShelf(catalog, work, true)
        readTogether =
            BookVersions.recommendations(catalog.local(), work, "book", BookVersions.localShelf(catalog, work, false))
        listenTogether =
            BookVersions.recommendations(
                catalog.local(),
                work,
                "audiobook",
                mutableListOf<Catalog.Item>(),
            )
        content = ui.column()
        addView(content)
        val initialAudio: Catalog.Item? =
            if ("audiobook" == item.type) {
                item
            } else {
                if (BookVersions.usesExample(audio, work)) {
                    null
                } else {
                    audio.album
                }
            }
        covers =
            BookCoverPager(
                host,
                work,
                initialAudio,
                IntConsumer { page: Int ->
                    audioSelected = page == 1
                    renderVersion()
                    host.bookEditionChanged(this)
                },
            )
        content.addView(covers, LinearLayout.LayoutParams(-1, -2))
        names = ui.column()
        names.setPadding(ui.dp(16f), ui.dp(8f), ui.dp(16f), ui.dp(8f))
        content.addView(names)
        stats = ui.row()
        stats.setGravity(Gravity.CENTER)
        stats.setPadding(ui.dp(16f), 0, ui.dp(16f), 0)
        content.addView(stats)
        actions = ui.row()
        actions.setGravity(Gravity.CENTER)
        actions.setId(R.id.detail_actions)
        actions.setPadding(ui.dp(8f), ui.dp(20f), ui.dp(8f), ui.dp(20f))
        content.addView(actions)
        sections = ui.column()
        content.addView(sections)
        renderNames()
        renderVersion()
        if ("audiobook" == item.type) covers.restorePage(1)
    }

    fun currentEdition(): Catalog.Item {
        val audio = this.audio
        if (audioSelected && "audiobook" == selected.type) return selected
        if (audioSelected && audio.album != null && !BookVersions.usesExample(audio, print.item)) return audio.album
        return print.item
    }

    fun savePosition(state: Bundle) {
        state.putBoolean("bookAudioSelected", audioSelected)
        state.putInt("bookScroll", getScrollY())
    }

    fun restorePosition(state: Bundle) {
        covers.restorePage(if (state.getBoolean("bookAudioSelected")) 1 else 0)
        val offset: Int = state.getInt("bookScroll")
        if (offset > 0) post(Runnable { scrollTo(0, offset) })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (host.usesPersonalCatalog() || publicEdition) return
        val ticket: Int = ++generation
        val item: Catalog.Item = print.item
        if (!item.subtitle.isEmpty() || printComplete) startAudio(ticket, item)
        if (printComplete) return
        printTask =
            network.submit(
                Runnable {
                    val result: Print = BookVersions.print(catalog, item)
                    publish(
                        ticket,
                        Runnable {
                            print = result
                            if ("book" == selected.type) setTag(result.item)
                            renderNames()
                            renderVersion()
                            startAudio(ticket, result.item)
                        },
                    )
                    if (java.lang.Thread
                            .currentThread()
                            .isInterrupted()
                    ) {
                        return@Runnable
                    }
                    val versions: MutableList<Catalog.Item> =
                        BookVersions.printShelf(catalog, result.item, true)
                    publish(
                        ticket,
                        Runnable {
                            editions = versions
                            renderSections()
                        },
                    )
                    if (java.lang.Thread
                            .currentThread()
                            .isInterrupted()
                    ) {
                        return@Runnable
                    }
                    val related: MutableList<Catalog.Item> =
                        BookVersions.printShelf(catalog, result.item, false)
                    publish(
                        ticket,
                        Runnable {
                            readTogether = BookVersions.recommendations(catalog.local(), result.item, "book", related)
                            printComplete = true
                            if (!audioSelected) renderSections()
                        },
                    )
                },
            )
    }

    private fun startAudio(
        ticket: Int,
        work: Catalog.Item,
    ) {
        if (audioTask != null || audioComplete) return
        audioTask =
            network.submit(
                Runnable {
                    val found: BookVersions.Audio = BookVersions.audio(catalog, work, selected)
                    publish(
                        ticket,
                        Runnable {
                            if (found.playable()) {
                                audio = found
                                if (found.album != null && !BookVersions.usesExample(found, work)) {
                                    covers.setAudioCover(
                                        if ("audiobook" == selected.type && (
                                                !selected.image.isEmpty() ||
                                                    !(selected.key() == found.album.key())
                                            )
                                        ) {
                                            selected
                                        } else {
                                            found.album
                                        },
                                    )
                                }
                            }
                            renderVersion()
                        },
                    )
                    if (java.lang.Thread
                            .currentThread()
                            .isInterrupted()
                    ) {
                        return@Runnable
                    }
                    val related: MutableList<Catalog.Item> =
                        BookVersions.audioRelated(catalog, work, found.album)
                    publish(
                        ticket,
                        Runnable {
                            listenTogether = BookVersions.recommendations(catalog.local(), work, "audiobook", related)
                            audioComplete = true
                            if (audioSelected) renderSections()
                        },
                    )
                },
            )
    }

    private fun publish(
        ticket: Int,
        update: Runnable,
    ) {
        host.runOnUiThread(
            Runnable {
                if (ticket == generation && !host.isDestroyed() && !host.isFinishing()) update.run()
            },
        )
    }

    override fun onDetachedFromWindow() {
        generation++
        if (printTask != null) printTask!!.cancel(true)
        if (audioTask != null) audioTask!!.cancel(true)
        printTask = null
        audioTask = null
        super.onDetachedFromWindow()
    }

    override fun onMeasure(
        widthSpec: Int,
        heightSpec: Int,
    ) {
        val top: Int = host.entitySafeTop() + ui.dp(48f)
        val bottom: Int = host.chromeClearance() + ui.dp(48f)
        if (content.getPaddingTop() != top || content.getPaddingBottom() != bottom) {
            content.setPadding(0, top, 0, bottom)
        }
        val width: Int = MeasureSpec.getSize(widthSpec)
        var preferredWidth: Int = ui.dp(88f)
        for (i: Int in 0..<stats.getChildCount()) {
            val cell: LinearLayout = stats.getChildAt(i) as LinearLayout
            val caption: TextView = cell.getChildAt(1) as TextView
            val ink: Int =
                kotlin.math.ceil(caption.getPaint().measureText(caption.getText().toString()).toDouble()).toInt()
            preferredWidth = kotlin.math.max(preferredWidth, ink + ui.dp(2f))
        }
        val statWidth: Int =
            kotlin.math.min(
                preferredWidth,
                kotlin.math.max(
                    1,
                    (width - stats.getPaddingLeft() - stats.getPaddingRight()) /
                        kotlin.math.max(1, stats.getChildCount()),
                ),
            )
        for (i: Int in 0..<stats.getChildCount()) {
            val stat: View = stats.getChildAt(i)
            if (stat.getLayoutParams().width != statWidth) {
                stat.getLayoutParams().width = statWidth
                stat.forceLayout()
                stats.forceLayout()
            }
        }
        var free: Int = MeasureSpec.getSize(heightSpec) - host.chromeClearance() - top - ui.dp(24f)
        val childWidth: Int = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
        val wrap: Int = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        names.measure(childWidth, wrap)
        actions.measure(childWidth, wrap)
        free -= names.getMeasuredHeight() + actions.getMeasuredHeight() - actions.getPaddingBottom()
        if (stats.getVisibility() == View.VISIBLE) {
            stats.measure(childWidth, wrap)
            free -= stats.getMeasuredHeight()
        }
        // The original 252 dp cover may shrink in short windows so the first primary action
        // remains above the floating search and player. Longer pages continue scrolling.
        covers.limitHeight(kotlin.math.max(ui.dp(100f), free))
        super.onMeasure(widthSpec, heightSpec)
    }

    private fun renderNames() {
        names.removeAllViews()
        val title: TextView = ui.headline(print.item.title, 24f, android.graphics.Color.WHITE)
        title.setGravity(Gravity.CENTER)
        title.setId(R.id.detail_entity_title)
        names.addView(title)
        if (!print.item.subtitle.isEmpty()) {
            val author: TextView = ui.text(print.item.subtitle, 16f, IosShelfUi.SUBTITLE, false)
            author.setGravity(Gravity.CENTER)
            author.setPadding(0, ui.dp(8f), 0, 0)
            names.addView(author)
        }
    }

    private fun renderVersion() {
        stats.removeAllViews()
        val actualRecording: Boolean = !BookVersions.usesExample(audio, print.item)
        if (host.usesPersonalCatalog() || publicEdition) {
            val fields: JSONObject? = editionDetails(selected)
            if (!audioSelected && fields != null &&
                !fields
                    .optString("pages")
                    .isEmpty()
            ) {
                addStat(fields.optString("pages"), "Страницы")
            }
        } else if (audioSelected) {
            addStat(
                BookVersions.statHours(metrics.duration(if (actualRecording) audio.duration else 0, print.pages)),
                "Часов",
            )
            addStat(
                BookVersions.statCount(metrics.listeners(if (actualRecording) audio.listens else -1)),
                "Прослушивания",
            )
        } else {
            addStat(metrics.pages(print.pages).toString(), "Страницы")
            addStat(BookVersions.statCount(metrics.readers(print.readers)), "Читатели")
        }
        actions.removeAllViews()
        val readAction: String =
            if (publicEdition && ownerEdition == null && publicAction("book")) "Читать в Яндекс Книгах" else "Читать"
        val read: View =
            host.detailButton(
                "Читать",
                "iconRead",
                readAction,
                48,
                !audioSelected,
                Runnable {
                    if (audioSelected) {
                        covers.settle(0)
                    } else if (publicEdition) {
                        openPublicEdition(false)
                    } else {
                        host.read(print.item)
                    }
                },
            )
        if (if (publicEdition) {
                !publicAction("book")
            } else {
                host.usesPersonalCatalog() &&
                    (!("book" == print.item.type) || (print.item.media.isEmpty() && print.item.text.isEmpty()))
            }
        ) {
            read.setEnabled(false)
            read.setAlpha(.42f)
        }
        read.setId(R.id.book_read_action)
        actions.addView(read, LinearLayout.LayoutParams(-2, ui.dp(48f)))
        val listenAction: String =
            if (publicEdition && ownerEdition == null && publicAction("audiobook")) "Слушать в Яндекс Книгах" else "Слушать"
        val listen: View =
            host.detailButton(
                "Слушать",
                "iconHeadphones",
                listenAction,
                52,
                audioSelected,
                Runnable {
                    if (!audioSelected) {
                        covers.settle(1)
                    } else if (publicEdition) {
                        openPublicEdition(true)
                    } else {
                        host.playBookAudio(print.item, audio, currentEdition())
                    }
                },
            )
        val listenBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-2, ui.dp(52f))
        listenBox.leftMargin = ui.dp(8f)
        if (if (publicEdition) !publicAction("audiobook") else host.usesPersonalCatalog() && !audio.playable()) {
            listen.setEnabled(false)
            listen.setAlpha(.42f)
        }
        actions.addView(listen, listenBox)
        renderSections()
    }

    private fun editionDetails(item: Catalog.Item): JSONObject? =
        if (publicEdition) {
            catalog.publicBooks!!.edition(item)
        } else {
            if (catalog.personal == null) {
                null
            } else {
                catalog.personal.edition(item)
            }
        }

    private fun publicAction(kind: String): Boolean =
        kind == selected.type && (ownerEdition != null || !catalog.publicBooks!!.editionLink(selected).isEmpty())

    private fun openPublicEdition(audio: Boolean) {
        if (!publicAction(if (audio) "audiobook" else "book")) return
        if (ownerEdition != null) {
            host.openRecent(ownerEdition)
        } else {
            host.openSource(catalog.publicBooks!!.editionLink(selected))
        }
    }

    private fun addStat(
        value: String?,
        label: String?,
    ) {
        val stat: LinearLayout = ui.column()
        stat.setGravity(Gravity.CENTER)
        stat.setPadding(0, ui.dp(8f), 0, 0)
        val number: TextView = ui.text(value, 18f, android.graphics.Color.WHITE, true)
        val caption: TextView = ui.text(label, 13f, IosShelfUi.SUBTITLE, false)
        number.setGravity(Gravity.CENTER)
        caption.setGravity(Gravity.CENTER)
        caption.setSingleLine(true)
        stat.setContentDescription(value + " " + label)
        stat.addView(number)
        stat.addView(caption)
        stats.addView(stat, LinearLayout.LayoutParams(ui.dp(88f), -2))
    }

    private fun renderSections() {
        val audio = this.audio
        val album = audio.album
        sections.removeAllViews()
        val body: LinearLayout = ui.column()
        body.setPadding(ui.dp(16f), 0, ui.dp(16f), 0)
        sections.addView(body)
        val realAudio: Boolean = audioSelected && album != null && !BookVersions.usesExample(audio, print.item)
        val synopsis: String =
            if (host.usesPersonalCatalog() || publicEdition) {
                selected.description
            } else {
                BookDescriptions.synopsis(
                    print.item,
                    bundledText,
                )
            }
        if (!synopsis.isEmpty()) {
            if ((publicEdition || host.usesPersonalCatalog()) && synopsis.length > 120) {
                body.addView(
                    ui.headline(
                        "О книге",
                        24f,
                        android.graphics.Color.WHITE,
                    ),
                )
            }
            val description: TextView =
                ui.text(Catalog.bindShortWords(synopsis), 16f, android.graphics.Color.WHITE, false)
            description.setLineSpacing(ui.dp(3f).toFloat(), 1f)
            description.setPadding(0, ui.dp(16f), 0, 0)
            body.addView(description)
        }
        val details: LinearLayout = ui.column()
        if (host.usesPersonalCatalog() || publicEdition) {
            val edition: Catalog.Item = (if (publicEdition) selected else currentEdition())!!
            val info: JSONObject? = editionDetails(edition)
            addDetail(details, "Формат", if (audioSelected) "Аудиокнига" else "Электронная книга")
            addDetail(details, "Автор", edition.subtitle)
            if (info != null) {
                val narrators: JSONArray? = info.optJSONArray("readers")
                if (narrators != null) {
                    val people: MutableList<String?> = ArrayList<String?>()
                    for (i: Int in 0..<narrators.length()) people.add(narrators.optString(i))
                    addDetail(details, "Читают", java.lang.String.join(", ", people))
                }
                for (fact: Array<String?> in arrayOf<Array<String?>>(
                    arrayOf<String?>("publisher", "Издательство"),
                    arrayOf<String?>("isbn", "ISBN"),
                    arrayOf<String?>("pages", "Страницы"),
                    arrayOf<String?>("age", "Возраст"),
                    arrayOf<String?>("publicationDate", "Дата издания"),
                    arrayOf<String?>("language", "Язык"),
                )) {
                    addDetail(details, fact[1], info.optString(fact[0]))
                }
            }
            if (details.getChildCount() > 0) {
                body.addView(ui.headline("Детали", 24f, android.graphics.Color.WHITE))
                body.addView(details)
            }
            if (!publicEdition && !edition.url.isEmpty()) {
                body.addView(
                    host.detailButton(
                        "Открыть в Яндекс Книгах",
                        "iconChevronRight",
                        "Открыть в Яндекс Книгах",
                        48,
                        true,
                        Runnable { host.openSource(edition.url) },
                    ),
                )
            }
            return
        }
        addDetail(details, "Автор", print.item.subtitle)
        addDetail(details, "Формат", if (audioSelected) "Аудиокнига" else "Электронная книга")
        if (realAudio && audio.chapterCount > 0) {
            addDetail(
                details,
                "Оглавление",
                (
                    audio.chapterCount.toString() + " " +
                        BookVersions.plural(audio.chapterCount, "глава", "главы", "глав")
                ),
            )
        }
        if (!print.item.altTitle.isEmpty() && !print.item.title.equals(print.item.altTitle, ignoreCase = true)) {
            addDetail(details, "Оригинальное название", print.item.altTitle)
        }
        addDetail(details, "Первая публикация", BookDescriptions.originalYear(print.item))
        addDetail(details, "Возраст", print.maturity)
        if (realAudio && album != null && album.media.isEmpty() &&
            !album.subtitle.equals(
                print.item.subtitle,
                ignoreCase = true,
            )
        ) {
            addDetail(details, "Исполнитель", album.subtitle)
        }
        addDetail(details, "Издательство", if (audioSelected) audio.label else print.publisher)
        if (!audioSelected) addDetail(details, "Дата издания", print.published)
        val source: String = if (realAudio && album != null) album.source else print.item.source
        if (source.startsWith("https://")) {
            val site: String? =
                android.net.Uri
                    .parse(source)
                    .getHost()
            if (site != null) {
                addDetail(details, "Источник", site)
                val credit: View = details.getChildAt(details.getChildCount() - 1)
                credit.setContentDescription("Открыть источник " + site)
                credit.setOnClickListener(View.OnClickListener { v: View? -> host.openSource(source) })
            }
        } else {
            addDetail(details, "Источник", source)
        }
        if (realAudio && album != null && !album.media.isEmpty()) {
            addDetail(details, "Запись", album.description)
        }
        if (details.getChildCount() > 0) {
            val title: TextView = ui.headline("Детали", 24f, android.graphics.Color.WHITE)
            title.setPadding(0, ui.dp(16f), 0, ui.dp(8f))
            body.addView(title)
            body.addView(details)
        }
        val tags: MutableList<String?> = ArrayList<String?>(print.categories)
        if (tags.isEmpty()) {
            val genre: String = BookDescriptions.genre(print.item)
            if (!genre.isEmpty()) tags.add(genre)
        }
        if (audioSelected) tags.add("Аудиокнига")
        if (!tags.isEmpty()) {
            val chips: Tags = Tags()
            for (category: String? in tags) {
                val tag: TextView = ui.text(category, 14f, android.graphics.Color.WHITE, true)
                tag.setPadding(ui.dp(12f), ui.dp(7f), ui.dp(12f), ui.dp(7f))
                tag.setBackground(ui.glass())
                chips.addView(tag)
            }
            body.addView(chips)
        }
        if (editions.isEmpty()) {
            addVersion()
        } else {
            addShelf("Другие версии книги", editions)
        }
        addShelf(
            if (audioSelected) "С этой книгой слушают" else "С этой книгой читают",
            if (audioSelected) listenTogether else readTogether,
        )
    }

    private fun addVersion() {
        // Only another edition of the same work may appear under «Другие версии книги».
        if (!audioSelected && BookVersions.usesExample(audio, print.item)) return
        ui.heading(sections, "Другие версии книги", null, 24, 12)
        val version: LinearLayout = ui.row()
        version.setGravity(Gravity.CENTER_VERTICAL)
        version.setPadding(ui.dp(16f), 0, ui.dp(16f), ui.dp(8f))
        val edition: Catalog.Item =
            if (audioSelected) print.item else audio.album ?: print.item
        val figure: View = ui.artwork(edition, if (audioSelected) 42 else 56, 56)
        version.addView(figure, LinearLayout.LayoutParams(ui.dp((if (audioSelected) 42 else 56).toFloat()), ui.dp(56f)))
        val copy: LinearLayout = ui.column()
        copy.setPadding(ui.dp(12f), 0, 0, 0)
        copy.addView(ui.text(edition.title, 16f, android.graphics.Color.WHITE, true))
        copy.addView(
            ui.text(
                if (audioSelected) "Электронная книга" else "Аудиокнига",
                14f,
                IosShelfUi.SUBTITLE,
                false,
            ),
        )
        version.addView(copy)
        version.setOnClickListener(
            View.OnClickListener { v: View? ->
                covers.settle(if (audioSelected) 0 else 1)
                smoothScrollTo(0, 0)
            },
        )
        sections.addView(version)
    }

    private fun addDetail(
        rows: LinearLayout,
        label: String?,
        value: String,
    ) {
        if (value.isEmpty()) return
        val row: LinearLayout = ui.row()
        row.setGravity(Gravity.TOP)
        row.setPadding(0, 0, 0, ui.dp(14f))
        row.addView(
            ui.text(label, 16f, IosShelfUi.SUBTITLE, false),
            LinearLayout.LayoutParams(ui.dp(128f), -2),
        )
        row.addView(ui.text(value, 16f, android.graphics.Color.WHITE, false), LinearLayout.LayoutParams(0, -2, 1f))
        rows.addView(row)
    }

    private fun addShelf(
        title: String?,
        items: MutableList<Catalog.Item>,
    ) {
        if (items.isEmpty()) return
        ui.heading(sections, title, Runnable { CatalogShelves(host).open(title, items, 3) }, 24, 12)
        val shelf: HorizontalScrollView =
            ui.rail(
                16,
                8,
                BiConsumer { row: LinearLayout?, viewport: Float? ->
                    val whole: Int = if ("book" == items.get(0).type) 3 else 2
                    val width: Float = IosContentLayout.shelfCard(viewport!!, whole, 8, 190f)
                    for (item: Catalog.Item in items) {
                        val height: Float = if ("book" == item.type) width * 1.5f else width
                        val figure: View = ui.artwork(item, java.lang.Math.round(width), java.lang.Math.round(height))
                        figure.setContentDescription(item.title)
                        figure.setOnClickListener(View.OnClickListener { v: View? -> host.open(item) })
                        val box: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(width), ui.dp(height))
                        box.rightMargin = ui.dp(8f)
                        row!!.addView(figure, box)
                    }
                },
            )
        sections.addView(shelf)
    }

    /** Tags wrap to the current layout width and system font scale, including in split screen.  */
    private inner class Tags : ViewGroup(host) {
        init {
            setPadding(0, ui.dp(8f), 0, ui.dp(8f))
        }

        override fun onMeasure(
            widthSpec: Int,
            heightSpec: Int,
        ) {
            val width: Int = MeasureSpec.getSize(widthSpec)
            var x: Int = 0
            var y: Int = getPaddingTop()
            var line: Int = 0
            for (i: Int in 0..<getChildCount()) {
                val chip: View = getChildAt(i)
                chip.measure(
                    MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                )
                if (x > 0 && x + chip.getMeasuredWidth() > width) {
                    x = 0
                    y += line + ui.dp(6f)
                    line = 0
                }
                x += chip.getMeasuredWidth() + ui.dp(4f)
                line = kotlin.math.max(line, chip.getMeasuredHeight())
            }
            setMeasuredDimension(width, y + line + getPaddingBottom())
        }

        override fun onLayout(
            changed: Boolean,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
        ) {
            var x: Int = 0
            var y: Int = getPaddingTop()
            var line: Int = 0
            for (i: Int in 0..<getChildCount()) {
                val chip: View = getChildAt(i)
                val width: Int = chip.getMeasuredWidth()
                val height: Int = chip.getMeasuredHeight()
                if (x > 0 && x + width > getWidth()) {
                    x = 0
                    y += line + ui.dp(6f)
                    line = 0
                }
                chip.layout(x, y, x + width, y + height)
                x += width + ui.dp(4f)
                line = kotlin.math.max(line, height)
            }
        }

        override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams = ViewGroup.LayoutParams(-2, -2)
    }

    companion object {
        @JvmStatic fun create(
            host: MainActivity,
            catalog: Catalog,
            network: ExecutorService,
            item: Catalog.Item,
        ): BookDetailView = BookDetailView(host, catalog, network, item)
    }
}
