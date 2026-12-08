package org.vibeorg.yaps

import org.jsoup.Jsoup
import org.vibeorg.yaps.Catalog.Shelf
import java.io.IOException
import java.net.URI
import java.util.ArrayList
import java.util.HashSet
import java.util.LinkedHashMap
import java.util.regex.Matcher

/** Reads only cards and shelf names rendered by the public, signed-out storefront.  */
internal object PublicStorefront {
    const val FILMS: String = "https://www.kinopoisk.ru/"
    const val HD: String = "https://hd.kinopoisk.ru/"
    const val BOOKS: String = "https://books.yandex.ru/"
    private val FILM: java.util.regex.Pattern =
        java.util.regex.Pattern
            .compile("/(film|series)/(\\d+)/?")
    private val BOOK: java.util.regex.Pattern =
        java.util.regex.Pattern
            .compile("/(books|audiobooks)/([A-Za-z0-9_-]{3,60})/?")
    private const val HEADINGS = "h1,h2,h3,[role=heading]"
    const val SHELVES: Int = 40
    const val CARDS: Int = 60

    @JvmStatic
    @Throws(IOException::class)
    fun fetch(tab: Int): MutableList<Shelf> {
        if (tab == 2) {
            try {
                val streaming: MutableList<Shelf> =
                    PublicStorefront.parse(tab, PublicStorefront.homepage(PublicStorefront.HD))
                if (!streaming.isEmpty()) return streaming
            } catch (unavailable: IOException) {
                // The public streaming and editorial homepages are independently accessible.
            }
        }
        return PublicStorefront.parse(
            tab,
            PublicStorefront.homepage(if (tab == 2) PublicStorefront.FILMS else PublicStorefront.BOOKS),
        )
    }

    @Throws(IOException::class)
    private fun homepage(address: String): org.jsoup.nodes.Document =
        Jsoup
            .connect(address)
            .userAgent("ProtoPlusAndroid/1.5.1")
            .header("Accept-Language", "ru-RU,ru;q=0.9")
            .timeout(4000)
            .maxBodySize(4 * 1024 * 1024)
            .followRedirects(false)
            .get()

    @JvmStatic fun parse(
        tab: Int,
        page: org.jsoup.nodes.Document,
    ): MutableList<Shelf> {
        val origin: String = page.baseUri()
        val official: Boolean =
            if (tab == 2) PublicStorefront.FILMS == origin || PublicStorefront.HD == origin else (PublicStorefront.BOOKS == origin)
        if (!official || page.selectFirst("form[action*=captcha],iframe[src*=captcha]") != null) return mutableListOf()
        val shelves: MutableList<Shelf> = ArrayList<Shelf>()
        val seen: MutableSet<String?> = HashSet<String?>()
        val headings: MutableList<org.jsoup.nodes.Element> =
            ArrayList<org.jsoup.nodes.Element>(page.select(PublicStorefront.HEADINGS))
        headings.removeIf { heading: org.jsoup.nodes.Element? ->
            val enclosingLink: org.jsoup.nodes.Element? = heading!!.closest("a[href]")
            if (enclosingLink != null && PublicStorefront.workPath(
                    tab,
                    origin,
                    enclosingLink,
                ) != null
            ) {
                return@removeIf true
            }
            for (childLink: org.jsoup.nodes.Element in heading.select("a[href]")) {
                if (PublicStorefront.workPath(tab, origin, childLink) != null) return@removeIf true
            }
            false
        }
        val shelfHeadingsUnder: LinkedHashMap<org.jsoup.nodes.Element?, Int?> =
            LinkedHashMap<org.jsoup.nodes.Element?, Int?>()
        for (heading: org.jsoup.nodes.Element in headings) {
            for (parent: org.jsoup.nodes.Element in heading.parents()) {
                shelfHeadingsUnder.merge(
                    parent,
                    1,
                ) { a, b -> a + b }
            }
        }
        for (heading: org.jsoup.nodes.Element in headings) {
            val title: String = heading.text().trim { it <= ' ' }
            if (title.isEmpty() || title.length > 100 || seen.contains(title)) continue
            var group: org.jsoup.nodes.Element? = heading.parent()
            // Cards may share a wrapper one level above their heading's own navigation block.
            while (group != null && !(group.tagName() == "body") && !(group.tagName() == "html")) {
                if (shelfHeadingsUnder.get(group)!! > 1) break
                val cards: LinkedHashMap<String?, Catalog.Item?> =
                    LinkedHashMap<String?, Catalog.Item?>()
                for (link: org.jsoup.nodes.Element in group.select("a[href]:has(img)")) {
                    val item: Catalog.Item? = PublicStorefront.card(tab, origin, link)
                    if (item != null) cards.putIfAbsent(item.key(), item)
                    if (cards.size == PublicStorefront.CARDS) break
                }
                if (cards.size >= 2) {
                    shelves.add(
                        Shelf(
                            title,
                            if (tab == 2) "Кинопоиск" else "Яндекс Книги",
                            origin,
                            false,
                            ArrayList<Catalog.Item>(cards.values),
                        ),
                    )
                    seen.add(title)
                    break
                }
                group = group.parent()
            }
            if (shelves.size == PublicStorefront.SHELVES) break
        }
        return shelves
    }

    private fun workPath(
        tab: Int,
        origin: String?,
        link: org.jsoup.nodes.Element,
    ): Matcher? {
        val uri: URI
        try {
            uri = URI.create(link.absUrl("href"))
        } catch (badUrl: java.lang.IllegalArgumentException) {
            return null
        }
        val host: String = "https://" + uri.getHost() + "/"
        if (!("https" == uri.getScheme()) || !(host == origin || (tab == 2 && PublicStorefront.FILMS == host))) return null
        var path: Matcher = (if (tab == 2) PublicStorefront.FILM else PublicStorefront.BOOK).matcher(uri.getPath())
        if (path.matches()) return path
        // Streaming tile URLs can identify a video by UUID. Only an explicit catalog ID maps to a film.
        if (!(PublicStorefront.HD == host) ||
            !uri
                .getPath()
                .matches("/(film|series)/[A-Za-z0-9-]+/?".toRegex())
        ) {
            return null
        }
        val identified: org.jsoup.nodes.Element? = link.closest("[data-kinopoisk-id],[data-kp-id]")
        if (identified == null) return null
        val id: String =
            if (identified.hasAttr("data-kinopoisk-id")) identified.attr("data-kinopoisk-id") else identified.attr("data-kp-id")
        if (!id.matches("[1-9][0-9]{0,9}".toRegex())) return null
        path =
            PublicStorefront.FILM.matcher(
                (if (uri.getPath().startsWith("/series/")) "/series/" else "/film/") + id + "/",
            )
        return if (path.matches()) path else null
    }

    private fun card(
        tab: Int,
        origin: String?,
        link: org.jsoup.nodes.Element,
    ): Catalog.Item? {
        val path: Matcher? = PublicStorefront.workPath(tab, origin, link)
        if (path == null) return null
        val img: org.jsoup.nodes.Element? = link.selectFirst("img")
        var image: String = img!!.absUrl("data-src")
        if (!PublicStorefront.publicImage(image)) image = img.absUrl("src")
        if (!PublicStorefront.publicImage(image)) {
            val srcset: String = img.attr("srcset").trim { it <= ' ' }
            if (!srcset.isEmpty()) {
                val sizes: Array<String?> =
                    srcset.split(",".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()
                try {
                    image =
                        URI
                            .create(origin)
                            .resolve(
                                sizes[sizes.size - 1]!!
                                    .trim { it <= ' ' }
                                    .split("\\s+".toRegex())
                                    .dropLastWhile { it.isEmpty() }
                                    .toTypedArray()[0],
                            ).toString()
                } catch (badUrl: java.lang.IllegalArgumentException) {
                    return null
                }
            }
        }
        if (!PublicStorefront.publicImage(image)) return null

        // A cover and its caption are often sibling links to the very same work.
        val captionLinks: MutableList<org.jsoup.nodes.Element> = ArrayList<org.jsoup.nodes.Element>()
        captionLinks.add(link)
        var parent: org.jsoup.nodes.Element? = link.parent()
        var n: Int = 0
        while (parent != null && n < 2) {
            for (sibling: org.jsoup.nodes.Element in parent.select("a[href]")) {
                if (sibling !== link && sibling.absUrl("href") == link.absUrl("href")) captionLinks.add(sibling)
            }
            n++
            parent = parent.parent()
        }
        var title: String = ""
        for (candidate: org.jsoup.nodes.Element in captionLinks) {
            title = candidate.attr("title").trim { it <= ' ' }
            if (title.isEmpty()) title = candidate.attr("aria-label").trim { it <= ' ' }
            if (title.isEmpty()) {
                val labelled: org.jsoup.nodes.Element? =
                    candidate.selectFirst("[itemprop=name],h2,h3,h4,[role=heading],[class*=itle],[class*=ame]")
                if (labelled != null) title = labelled.text().trim { it <= ' ' }
            }
            if (title.isEmpty()) title = candidate.ownText().trim { it <= ' ' }
            if (!title.isEmpty()) break
        }
        if (title.isEmpty()) title = img.attr("alt").trim { it <= ' ' }
        title = title.replaceFirst("(?iu)^(?:постер|обложка)(?: фильма| книги| сериала)?\\s*[:—–-]\\s*".toRegex(), "")
        if (title.isEmpty() || title.length > 180 ||
            title.matches("(?iu)(?:постер|обложка|афиша|книга|аудиокнига|сериал|фильм)(?: книги| фильма)?".toRegex())
        ) {
            return null
        }
        var subtitle: String = ""
        var description: String = ""
        val tile: org.jsoup.nodes.Element? = link.parent()
        if (tile != null && tile.select("a[href]:has(img)").size <= 1) {
            val author: org.jsoup.nodes.Element? =
                tile.selectFirst("[itemprop=author],[class*=uthor],a[href*=/authors/]")
            if (author != null) subtitle = author.text()
            val synopsis: org.jsoup.nodes.Element? =
                tile.selectFirst("[itemprop=description],[class*=ynopsis],[class*=hortDescription],[data-testid=description]")
            if (synopsis != null) {
                val copy: String =
                    if (synopsis.hasAttr("content")) {
                        synopsis.attr("content").trim { it <= ' ' }
                    } else {
                        synopsis
                            .text()
                            .trim { it <= ' ' }
                    }
                if (copy.length >= 20 && copy.length <= 1200 && copy
                        .split("\\s+".toRegex())
                        .dropLastWhile { it.isEmpty() }
                        .toTypedArray()
                        .size >= 4
                ) {
                    description = copy
                }
            }
            if (tile.text().matches("(?s).*(?<![0-9])(?:16|18)\\s*\\+.*".toRegex())) return null
        }
        val type: String =
            if (tab == 2) {
                (if (path.group(1) == "series") "series" else "movie")
            } else {
                (if (path.group(1) == "books") "book" else "audiobook")
            }
        val id: String = (if (tab == 2) "kp-" else "yb-") + path.group(2)
        val item: Catalog.Item =
            Catalog.Item(
                id,
                type,
                title,
                subtitle,
                description,
                image,
                "",
                (if (tab == 2) PublicStorefront.FILMS else PublicStorefront.BOOKS) + path.group(1) + "/" + path.group(2) + "/",
            )
        return if (tab != 3 || DiscoveryCatalog.generalBook(item)) item else null
    }

    private fun publicImage(address: String?): Boolean {
        try {
            val uri: URI = URI.create(address)
            val host: String? = uri.getHost()
            if (!("https" == uri.getScheme()) || host == null) return false
            val path: String = uri.getPath().lowercase()
            if (path.contains("placeholder") || path.endsWith(".svg")) return false
            return host.endsWith(".yandex.net") || host.endsWith(".yandex.ru") || host.endsWith(".kinopoisk.ru") ||
                host.endsWith(".bookmate.com") || host.endsWith(".bookmate.ru") || host.endsWith(".yastatic.net")
        } catch (badUrl: java.lang.IllegalArgumentException) {
            return false
        }
    }
}
