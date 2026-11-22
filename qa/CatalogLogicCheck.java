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

        bookVersions();
        kinopoiskDocuments();
        searchHistory();
        contentLayout();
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
            if (width <= 440) {
                equal("Medium music carousel third cover reveal at " + width,
                        width - 16 - 2 * (IosContentLayout.mediumMusicCard(width) + 8), 24f);
            } else {
                equal("Medium music cover stays readable on expanded windows at " + width,
                        IosContentLayout.mediumMusicCard(width), 224f);
            }
            equal("Collection carousel fifth card reveal at " + width,
                    width - 16 - 4 * (IosContentLayout.collectionCard(width) + 8), 24f);
        }
        System.out.println("Search, collection and music geometry JVM assertions passed: 27");
    }

    private static void equal(String label, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            throw new AssertionError(label + ". Expected " + expected + ", got " + actual);
        }
    }
}
