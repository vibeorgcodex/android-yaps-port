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

        searchHistory();
        contentLayout();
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
            equal("Collection carousel fifth card reveal at " + width,
                    width - 16 - 4 * (IosContentLayout.collectionCard(width) + 8), 24f);
        }
        System.out.println("Search and collection geometry JVM assertions passed: 18");
    }

    private static void equal(String label, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            throw new AssertionError(label + ". Expected " + expected + ", got " + actual);
        }
    }
}
