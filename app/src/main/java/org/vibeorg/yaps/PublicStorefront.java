package org.vibeorg.yaps;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads only cards and shelf names rendered by the public, signed-out storefront. */
final class PublicStorefront {
    static final String FILMS = "https://www.kinopoisk.ru/";
    static final String HD = "https://hd.kinopoisk.ru/";
    static final String BOOKS = "https://books.yandex.ru/";
    private static final Pattern FILM = Pattern.compile("/(film|series)/(\\d+)/?");
    private static final Pattern BOOK = Pattern.compile("/(books|audiobooks)/([A-Za-z0-9_-]{3,60})/?");
    private static final String HEADINGS = "h1,h2,h3,[role=heading]";
    static final int SHELVES = 40, CARDS = 60;

    static List<Catalog.Shelf> fetch(int tab) throws IOException {
        if (tab == 2) {
            try {
                List<Catalog.Shelf> streaming = parse(tab, homepage(HD));
                if (!streaming.isEmpty()) return streaming;
            } catch (IOException unavailable) {
                // The public streaming and editorial homepages are independently accessible.
            }
        }
        return parse(tab, homepage(tab == 2 ? FILMS : BOOKS));
    }

    private static Document homepage(String address) throws IOException {
        return Jsoup.connect(address).userAgent("ProtoPlusAndroid/1.5.1")
                .header("Accept-Language", "ru-RU,ru;q=0.9").timeout(4000).maxBodySize(4 * 1024 * 1024)
                .followRedirects(false).get();
    }

    static List<Catalog.Shelf> parse(int tab, Document page) {
        String origin = page.baseUri();
        boolean official = tab == 2 ? FILMS.equals(origin) || HD.equals(origin) : BOOKS.equals(origin);
        if (!official || page.selectFirst("form[action*=captcha],iframe[src*=captcha]") != null)
            return Collections.emptyList();
        List<Catalog.Shelf> shelves = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<Element> headings = new ArrayList<>(page.select(HEADINGS));
        headings.removeIf(heading -> {
            Element enclosingLink = heading.closest("a[href]");
            if (enclosingLink != null && workPath(tab, origin, enclosingLink) != null) return true;
            for (Element childLink : heading.select("a[href]")) {
                if (workPath(tab, origin, childLink) != null) return true;
            }
            return false;
        });
        LinkedHashMap<Element,Integer> shelfHeadingsUnder = new LinkedHashMap<>();
        for (Element heading : headings) {
            for (Element parent : heading.parents()) shelfHeadingsUnder.merge(parent, 1, Integer::sum);
        }
        for (Element heading : headings) {
            String title = heading.text().trim();
            if (title.isEmpty() || title.length() > 100 || seen.contains(title)) continue;
            Element group = heading.parent();
            // Cards may share a wrapper one level above their heading's own navigation block.
            while (group != null && !group.tagName().equals("body") && !group.tagName().equals("html")) {
                if (shelfHeadingsUnder.get(group) > 1) break;
                LinkedHashMap<String,Catalog.Item> cards = new LinkedHashMap<>();
                for (Element link : group.select("a[href]:has(img)")) {
                    Catalog.Item item = card(tab, origin, link);
                    if (item != null) cards.putIfAbsent(item.key(), item);
                    if (cards.size() == CARDS) break;
                }
                if (cards.size() >= 2) {
                    shelves.add(new Catalog.Shelf(title, tab == 2 ? "Кинопоиск" : "Яндекс Книги",
                            origin, false, new ArrayList<>(cards.values())));
                    seen.add(title);
                    break;
                }
                group = group.parent();
            }
            if (shelves.size() == SHELVES) break;
        }
        return shelves;
    }

    private static Matcher workPath(int tab, String origin, Element link) {
        URI uri;
        try { uri = URI.create(link.absUrl("href")); }
        catch (IllegalArgumentException badUrl) { return null; }
        String host = "https://" + uri.getHost() + "/";
        if (!"https".equals(uri.getScheme()) || !(host.equals(origin) || tab == 2 && FILMS.equals(host))) return null;
        Matcher path = (tab == 2 ? FILM : BOOK).matcher(uri.getPath());
        if (path.matches()) return path;
        // Streaming tile URLs can identify a video by UUID. Only an explicit catalog ID maps to a film.
        if (!HD.equals(host) || !uri.getPath().matches("/(film|series)/[A-Za-z0-9-]+/?")) return null;
        Element identified = link.closest("[data-kinopoisk-id],[data-kp-id]");
        if (identified == null) return null;
        String id = identified.hasAttr("data-kinopoisk-id") ? identified.attr("data-kinopoisk-id") : identified.attr("data-kp-id");
        if (!id.matches("[1-9][0-9]{0,9}")) return null;
        path = FILM.matcher((uri.getPath().startsWith("/series/") ? "/series/" : "/film/") + id + "/");
        return path.matches() ? path : null;
    }

    private static Catalog.Item card(int tab, String origin, Element link) {
        Matcher path = workPath(tab, origin, link);
        if (path == null) return null;
        Element img = link.selectFirst("img");
        String image = img.absUrl("data-src");
        if (!publicImage(image)) image = img.absUrl("src");
        if (!publicImage(image)) {
            String srcset = img.attr("srcset").trim();
            if (!srcset.isEmpty()) {
                String[] sizes = srcset.split(",");
                try { image = URI.create(origin).resolve(sizes[sizes.length - 1].trim().split("\\s+")[0]).toString(); }
                catch (IllegalArgumentException badUrl) { return null; }
            }
        }
        if (!publicImage(image)) return null;

        // A cover and its caption are often sibling links to the very same work.
        List<Element> captionLinks = new ArrayList<>();
        captionLinks.add(link);
        Element parent = link.parent();
        for (int n = 0; parent != null && n < 2; n++, parent = parent.parent()) {
            for (Element sibling : parent.select("a[href]")) {
                if (sibling != link && sibling.absUrl("href").equals(link.absUrl("href"))) captionLinks.add(sibling);
            }
        }
        String title = "";
        for (Element candidate : captionLinks) {
            title = candidate.attr("title").trim();
            if (title.isEmpty()) title = candidate.attr("aria-label").trim();
            if (title.isEmpty()) {
                Element labelled = candidate.selectFirst("[itemprop=name],h2,h3,h4,[role=heading],[class*=itle],[class*=ame]");
                if (labelled != null) title = labelled.text().trim();
            }
            if (title.isEmpty()) title = candidate.ownText().trim();
            if (!title.isEmpty()) break;
        }
        if (title.isEmpty()) title = img.attr("alt").trim();
        title = title.replaceFirst("(?iu)^(?:постер|обложка)(?: фильма| книги| сериала)?\\s*[:—–-]\\s*", "");
        if (title.isEmpty() || title.length() > 180 || title.matches("(?iu)(?:постер|обложка|афиша|книга|аудиокнига|сериал|фильм)(?: книги| фильма)?")) return null;
        String subtitle = "", description = "";
        Element tile = link.parent();
        if (tile != null && tile.select("a[href]:has(img)").size() <= 1) {
            Element author = tile.selectFirst("[itemprop=author],[class*=uthor],a[href*=/authors/]");
            if (author != null) subtitle = author.text();
            Element synopsis = tile.selectFirst("[itemprop=description],[class*=ynopsis],[class*=hortDescription],[data-testid=description]");
            if (synopsis != null) {
                String copy = synopsis.hasAttr("content") ? synopsis.attr("content").trim() : synopsis.text().trim();
                if (copy.length() >= 20 && copy.length() <= 1200 && copy.split("\\s+").length >= 4) description = copy;
            }
            if (tile.text().matches("(?s).*(?<![0-9])(?:16|18)\\s*\\+.*")) return null;
        }
        String type = tab == 2 ? (path.group(1).equals("series") ? "series" : "movie")
                : (path.group(1).equals("books") ? "book" : "audiobook");
        String id = (tab == 2 ? "kp-" : "yb-") + path.group(2);
        Catalog.Item item = new Catalog.Item(id, type, title, subtitle, description, image, "",
                (tab == 2 ? FILMS : BOOKS) + path.group(1) + "/" + path.group(2) + "/");
        return tab != 3 || DiscoveryCatalog.generalBook(item) ? item : null;
    }

    private static boolean publicImage(String address) {
        try {
            URI uri = URI.create(address);
            String host = uri.getHost();
            if (!"https".equals(uri.getScheme()) || host == null) return false;
            String path = uri.getPath().toLowerCase(Locale.ROOT);
            if (path.contains("placeholder") || path.endsWith(".svg")) return false;
            return host.endsWith(".yandex.net") || host.endsWith(".yandex.ru") || host.endsWith(".kinopoisk.ru")
                    || host.endsWith(".bookmate.com") || host.endsWith(".bookmate.ru") || host.endsWith(".yastatic.net");
        } catch (IllegalArgumentException badUrl) { return false; }
    }

    private PublicStorefront() {}
}
