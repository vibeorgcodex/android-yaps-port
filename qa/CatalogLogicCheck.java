package org.vibeorg.yaps;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class CatalogLogicCheck {
    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        equal("Search normalization", Catalog.normalize("  Ёлки – AC/DC  "), "елки ac dc");
        equal("Reader short words", Catalog.bindShortWords("В метро и на улице."),
              "В\u00a0метро и\u00a0на улице.");

        Method match = Catalog.class.getDeclaredMethod("match", String.class, String.class);
        match.setAccessible(true);
        equal("Joined title", match.invoke(null, "shortparis", "short paris"), 1.0);
        equal("Leading article", match.invoke(null, "the mars volta", "mars volta"), 1.0);
        equal("Prefix score", match.invoke(null, "the field mice", "field"), 0.7);
        equal("Whole word score", match.invoke(null, "судно борис рыжии", "борис"), 0.45);
        equal("Substring score", match.invoke(null, "abcd", "bc"), 0.25);
        equal("Unrelated title", match.invoke(null, "radiohead", "nirvana"), 0.0);

        Catalog.Item item = new Catalog.Item("dz-42", "artist", "A", null, null, null, null, null);
        equal("Cross-domain identity", item.key(), "artist:dz-42");
        equal("Replacement media", item.withMedia("asset:///test.mp4").media, "asset:///test.mp4");
        equal("Original media after replacement", item.media, "");
        System.out.println("Catalog JVM assertions passed: 11");

        publicStorefront();
        cinemaShelves();
        bookVersions();
        kinopoiskDocuments();
        searchHistory();
        contentLayout();
    }

    private static void publicStorefront() {
        String books = PublicStorefront.BOOKS;
        String template = "<section><header><h2>%s</h2></header><div>%s</div></section>";
        String card = "<article><a href='/books/hello'><img alt='Книга' src='https://avatars.mds.yandex.net/one.jpg'></a>"
                + "<a href='/books/hello'><span class='title'>Книга с обложкой</span></a><p class='author'>Автор</p></article>";
        String audio = "<a href='/audiobooks/world'><img alt='Письма другу' src='https://avatars.mds.yandex.net/two.jpg'></a>";
        String page = String.format(template, "Выбор редакции", card + card + audio)
                + String.format(template, "Классика", card + audio)
                + String.format(template, "Войти", "<a href='/login'>Войти</a>");
        List<Catalog.Shelf> shelves = PublicStorefront.parse(3, org.jsoup.Jsoup.parse(page, books));
        equal("Only named public shelves", shelves.size(), 2);
        equal("Preserve public order", shelves.get(1).title, "Классика");
        equal("Collapse duplicate links to the same edition", shelves.get(0).items.size(), 2);
        equal("Caption next to cover", shelves.get(0).items.get(0).title, "Книга с обложкой");
        equal("Real author", shelves.get(0).items.get(0).subtitle, "Автор");
        equal("Separate audiobook identity", shelves.get(0).items.get(1).key(), "audiobook:yb-world");
        equal("Captcha has no recommendations", PublicStorefront.parse(3,
                org.jsoup.Jsoup.parse("<form action='/showcaptcha'></form>" + page, books)).size(), 0);
        equal("Off-site pictures rejected", PublicStorefront.parse(3,
                org.jsoup.Jsoup.parse(page.replace("avatars.mds.yandex.net","example.org"), books)).size(), 0);
        String films = String.format(template, "На выходные",
                "<a href='/film/42/'><img alt='Фильм А' src='https://st.kp.yandex.net/a.jpg'></a>"
                + "<a href='/series/456/'><img alt='Сериал Б' src='https://st.kp.yandex.net/b.jpg'></a>");
        List<Catalog.Item> items = PublicStorefront.parse(2, org.jsoup.Jsoup.parse(films, PublicStorefront.FILMS)).get(0).items;
        equal("Film id stays compatible with provider", items.get(0).key(), "movie:kp-42");
        equal("Series route", items.get(1).key(), "series:kp-456");
        String adult = String.format(template, "Топ", card + "<a href='/books/anotherid'>"
                + "<img alt='35 июля. Но это не точно' src='https://avatars.mds.yandex.net/test.jpg'></a>");
        equal("18+ title with an unknown provider ID cannot enter the primary shelf",
                PublicStorefront.parse(3, org.jsoup.Jsoup.parse(adult, books)).size(), 0);
        equal("Provider punctuation cannot reintroduce the 18+ essay", DiscoveryCatalog.generalBook(
                new Catalog.Item("other-edition", "book", "Главная тайная истина мира…", "", "", "", "", "")), false);
        String image = "<img alt='Постер' src='https://st.kp.yandex.net/a.jpg'>";
        String tile = "<article><a href='/film/%1$d/'>" + image + "<h2>%2$s</h2></a></article>";
        String split = "<article><a href='/film/%1$d/'>" + image + "</a><div role='heading'>"
                + "<a href='/film/%1$d/'>%2$s</a></div></article>";
        String first = "<section><a href='/lists/movies/premieres/'><h2>Премьеры</h2></a>"
                + String.format(tile, 64, "Новый фильм") + String.format(split, 65, "Новая история") + "</section>";
        String second = "<section><h2><a href='/lists/movies/family/'>Семейное кино</a></h2>"
                + String.format(split, 71, "Большая семья") + String.format(tile, 72, "Друзья") + "</section>";
        String shortRow = "<section><h2>Один тайтл</h2>" + String.format(tile, 42, "Только здесь") + "</section>";
        List<Catalog.Shelf> linked = PublicStorefront.parse(2,
                org.jsoup.Jsoup.parse("<main>" + shortRow + first + second + "</main>", PublicStorefront.FILMS));
        equal("No synthetic shelf from card headings or neighbouring sections", linked.size(), 2);
        equal("Shelf-level link outside a heading", linked.get(0).title, "Премьеры");
        equal("Shelf-level link inside a heading", linked.get(1).title, "Семейное кино");
        equal("First section retains its two films", Arrays.asList(linked.get(0).items.get(0).id, linked.get(0).items.get(1).id), Arrays.asList("kp-64", "kp-65"));
        equal("Second section starts with its own film", linked.get(1).items.get(0).id, "kp-71");
        equal("Read H2 inside film link", linked.get(0).items.get(0).title, "Новый фильм");
        equal("Read film link inside role heading", linked.get(0).items.get(1).title, "Новая история");
        System.out.println("Public homepage parser assertions passed: 19");
    }

    private static void cinemaShelves() {
        java.util.Map<String,List<Catalog.Item>> bundled = new java.util.HashMap<>();
        List<Catalog.Item> films = new ArrayList<>();
        for (int i = 0; i < 45; i++) {
            films.add(new Catalog.Item("kp-" + i, "movie", "Фильм " + i, "", "Описание", "https://example.org/" + i, "", ""));
        }
        bundled.put("promo", films.subList(0, 6));
        bundled.put("top", films.subList(6, 16));
        for (int i = 0; i < CinemaFeed.SECTIONS.length; i++) {
            bundled.put(CinemaFeed.SECTIONS[i][0], films.subList(16 + 4 * i, 20 + 4 * i));
        }
        java.util.Map<String,List<Catalog.Item>> online = new java.util.HashMap<>();
        online.put("top", Arrays.asList(films.get(2), films.get(40), films.get(40)));
        online.put(CinemaFeed.SECTIONS[0][0], Arrays.asList(films.get(44), films.get(44)));
        for (int salt = 0; salt < 16; salt++) {
            CinemaFeed feed = CinemaFeed.compose(bundled, online, salt);
            equal("Six distinct featured slides", feed.promos.size(), 6);
            equal("Fresh source before local promos", feed.promos.get(0).id, "kp-44");
            equal("Ranked shelf refills after deduplication", feed.top.size(), 10);
            equal("All six themes have a source", feed.rows.size(), 6);
            List<Catalog.Item> screen = new ArrayList<>(feed.promos);
            screen.addAll(feed.top);
            for (Catalog.Shelf row : feed.rows) screen.addAll(row.items);
            equal("Every visible film has its own identity",
                    screen.stream().map(item -> item.id).distinct().count(), (long) screen.size());
            equal("Every visible film has its own title",
                    screen.stream().map(item -> item.title).distinct().count(), (long) screen.size());
            equal("Tab revisit preserves the promo order", CinemaFeed.compose(bundled, online, salt).promos, feed.promos);
        }
        System.out.println("Cinema provider fallback, identity and repeatability assertions passed: 112");
    }

    private static void kinopoiskDocuments() throws Exception {
        String csv = "\uFEFFfilm_id;title_ru;year;my_rating;type\r\n"
                + "47984;\"Фантомас\n1964\";1964;9;film\r\n"
                + "47984;Фантомас;1964;3;film\r\n1;Неверно;;0;film";
        KinopoiskImport.Preview preview = KinopoiskImport.read(new java.io.ByteArrayInputStream(
                csv.getBytes(java.nio.charset.StandardCharsets.UTF_8)), List.of());
        equal("Personal ratings merge duplicate identities", preview.rated(), 1);
        equal("Last explicit rating in the document", preview.rows.get("47984").rating, 3);
        equal("Malformed rating is not silently converted to a favorite", preview.skipped, 1);
        String watch = "film_id,title_ru,type,year\n123,\"В кино, или \"\"сериал\"\"\",series,2020";
        KinopoiskImport.Row row = KinopoiskImport.read(new java.io.ByteArrayInputStream(
                watch.getBytes(java.nio.charset.StandardCharsets.UTF_8)), List.of()).rows.get("123");
        equal("Quoted punctuation", row.title, "В кино, или \"сериал\"");
        equal("Explicit watchlist does not assign a score", row.rating, 0);
        equal("Series keeps its own route type", row.type, "series");
        boolean refused = false;
        try {
            KinopoiskImport.read(new java.io.ByteArrayInputStream("title,user\na,b".getBytes()), List.of());
        } catch (java.io.IOException invalid) { refused = true; }
        equal("Unsupported source schema", refused, true);
        System.out.println("Kinopoisk document parser JVM assertions passed: 7");
    }

    private static void bookVersions() {
        Catalog.Item work = new Catalog.Item("one", "book", "Ёлки: рассказы", "Анна Ильина", "", "", "", "");
        Catalog.Item wrongAuthor = new Catalog.Item("two", "audiobook", "Ёлки", "А. Ильинава", "", "", "", "");
        Catalog.Item wrongTitle = new Catalog.Item("three", "audiobook", "Иголки", "Анна Ильина", "", "", "", "");
        Catalog.Item readBy = new Catalog.Item("four", "audiobook", "Ёлки. Анна Ильина", "Чтец", "", "", "", "");
        Catalog.Item exact = new Catalog.Item("five", "audiobook", "Елки", "Анна Ильина", "", "", "", "");
        equal("Book audio search uses title before colon and first author surname", BookVersions.audioQuery(work), "елки ильина");
        equal("Unrelated audio matches", BookVersions.matchAudio(work, List.of(wrongAuthor, wrongTitle)) == null, true);
        equal("Audio search checks narrator and title attribution", BookVersions.matchAudio(work, List.of(readBy)), readBy);
        equal("Exact title and author take priority", BookVersions.matchAudio(work, List.of(readBy, exact)), exact);
        Catalog.Item edition = new Catalog.Item("six", "book", "Елки. Рассказы", "А. Ильина", "", "", "", "");
        Catalog.Item otherWork = new Catalog.Item("seven", "book", "Лес", "Анна Ильина", "", "", "", "");
        Catalog.Item otherEdition = new Catalog.Item("eight", "book", "Лес", "Анна Ильина", "", "", "", "");
        List<Catalog.Item> rows = List.of(work, edition, exact, otherWork, otherEdition, edition);
        equal("Other print editions omit current work and deduplicate volumes", BookVersions.selectBooks(rows, work, true), List.of(edition));
        equal("Related works omit editions and group the same title", BookVersions.selectBooks(rows, work, false), List.of(otherWork));
        System.out.println("Print and audiobook matching JVM assertions passed: 6");
    }

    private static void searchHistory() {
        Catalog.Item original = new Catalog.Item("item", "book", "Initial", "", "", "", "", "");
        Catalog.Item selected = new Catalog.Item("item", "book", "Updated", "", "", "", "", "");
        Catalog.Item otherType = new Catalog.Item("item", "track", "Track", "", "", "", "", "");
        List<Catalog.Item> history = Arrays.asList(otherType, original);
        List<Catalog.Item> updated = SearchRecents.prepend(history, selected);
        equal("Selection moves to the beginning without duplication", updated, Arrays.asList(selected, otherType));
        equal("History is not mutated", history, Arrays.asList(otherType, original));

        List<Catalog.Item> full = new ArrayList<>();
        for (int i = 0; i < SearchRecents.LIMIT; i++) {
            full.add(new Catalog.Item("book-" + i, "book", "Book " + i, "", "", "", "", ""));
        }
        updated = SearchRecents.prepend(full, selected);
        equal("Full history cap", updated.size(), 20);
        equal("Oldest retained entry", updated.get(19), full.get(18));
        equal("Recent search preview cap", SearchRecents.PREVIEW_LIMIT, 12);
        System.out.println("Search history JVM assertions passed: 5");
    }

    private static void contentLayout() {
        int[] screens = {320, 375, 402, 440, 600, 800, 834, 1024, 1366};
        int[] sourceColumns = {3, 3, 3, 3, 3, 4, 5, 6, 8};
        for (int i = 0; i < screens.length; i++) {
            int width = screens[i];
            equal("Mosaic column count at " + width, IosContentLayout.mosaicColumns(width - 32, 8, 150),
                    sourceColumns[i]);
            float[][] cases = {{2, 224}, {3, 190}, {4, 192}, {1, 520}};
            for (float[] pair : cases) {
                int baseline = (int)pair[0];
                float ceiling = pair[1];
                float card = IosContentLayout.shelfCard(width, baseline, 8, ceiling);
                int whole = Math.round((width - 16 - 24) / (card + 8));
                if (card <= 0 || card > ceiling || whole < baseline
                        || Math.abs(width - 16 - whole * (card + 8) - 24) > .001f) {
                    throw new AssertionError("Shelf peek at " + width + ": " + card);
                }
            }
            float column = IosContentLayout.peekWidth(width - 32, 16, 1, 0);
            equal("24 dp of the next album show inside the playlist card at " + width,
                    width - 32 - column - 16, 24f);
        }
        System.out.println("Search mosaic, carousel widths and open playlist geometry passed at 9 viewports (54 assertions)");
    }

    private static void equal(String label, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            throw new AssertionError(label + ". Expected " + expected + ", got " + actual);
        }
    }
}
