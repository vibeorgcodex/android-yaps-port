package org.vibeorg.yaps;

/** Prefer edition metadata; missing values in this prototype use the same seed on every device and relaunch. */
final class BookMetrics {
    private final String edition;
    private final int estimatedPages;

    BookMetrics(Catalog.Item work) {
        edition = work.key();
        estimatedPages = BookEditionArt.CRIME.equals(work.url) ? 672 : 96 + number("pages", 513);
    }

    int pages(int published) { return published > 0 ? published : estimatedPages; }
    int readers(int reported) { return reported >= 0 ? reported : 1100 + number("readers", 88_901); }
    int listeners(int reported) { return reported >= 0 ? reported : 401 + number("listeners", 34_600); }

    int duration(int seconds, int publishedPages) {
        return seconds > 0 ? seconds : pages(publishedPages) * (74 + number("pace", 29));
    }

    private int number(String measure, int range) {
        return Math.floorMod((edition + "/" + measure).hashCode(), range);
    }
}
