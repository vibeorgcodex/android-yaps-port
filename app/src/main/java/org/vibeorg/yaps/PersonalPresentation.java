package org.vibeorg.yaps;

final class PersonalPresentation {
    static boolean promo(Catalog.Shelf shelf) {
        return "ml_promo_block".equals(shelf.viewerId) || title(shelf).equals("promo collection hidden title");
    }

    static boolean hideCinema(Catalog.Shelf shelf) {
        return promo(shelf) || shelf.viewerId.startsWith("editorial_showcases")
                || title(shelf).equals("витрины стримингов");
    }

    static boolean announcement(Catalog.Shelf shelf) {
        return title(shelf).startsWith("сегодня вечером");
    }

    static boolean channels(Catalog.Shelf shelf) {
        return "ml_channel".equals(shelf.viewerId) || title(shelf).equals("сейчас в эфире");
    }

    static boolean monthly(Catalog.Shelf shelf) {
        String title = title(shelf);
        return title.contains("месяц") && (title.contains("топ") || shelf.ranked);
    }

    static boolean watchLater(Catalog.Shelf shelf) {
        return "watch_later".equals(shelf.viewerId) || title(shelf).equals("вы хотели посмотреть");
    }

    private static String title(Catalog.Shelf shelf) { return SearchResults.normalizeTitle(shelf.title); }

    private PersonalPresentation() {}
}
