package org.vibeorg.yaps;

import android.view.View;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Entity cover and caption rules shared by mosaic tiles and service rows. */
final class SearchEntity {
    static final int FILL_NINE = 0x14ffffff;
    private static final Pattern YEAR = Pattern.compile("(?<![0-9])(?:18|19|20)[0-9]{2}(?![0-9])");

    static boolean writer(Catalog.Item item) {
        return "author".equals(item.type) || ("person".equals(item.type) && SearchResults.domain(item) == 3);
    }

    static boolean round(Catalog.Item item) {
        return "artist".equals(item.type) || writer(item);
    }

    static boolean poster(Catalog.Item item) {
        return IosShelfUi.poster(item) || "comic".equals(item.type) || "bookserial".equals(item.type)
                || "bookseries".equals(item.type) || ("person".equals(item.type) && !writer(item));
    }

    static String subtitle(Catalog.Item item) {
        if (writer(item)) return "Автор";
        switch (item.type) {
            case "artist": case "playlist": return "";
            case "station": return "Моя волна";
            case "video": case "movie": case "series": case "episode":
                Matcher year = YEAR.matcher(item.subtitle);
                return year.find() ? year.group() : "";
            default: return item.subtitle;
        }
    }

    static boolean canWatch(Catalog.Item item) {
        if (item.isOtt()) return !item.media.isEmpty() || "ott-title".equals(item.type) && item.url.startsWith("https://hd.kinopoisk.ru/");
        if ("video".equals(item.type)) return !item.media.isEmpty();
        if (!"movie".equals(item.type) && !"series".equals(item.type)) return false;
        // Kinopoisk metadata may contain an MP4 trailer even for an encyclopedia-only title.
        if (item.id.startsWith("kp-")) return item.watchableOnKino || item.media.startsWith("asset:///media/open/videos/");
        return !item.media.isEmpty();
    }

    static View artwork(MainActivity host, Catalog.Item item, float radius) {
        String key = item.image.startsWith("asset:") ? item.image.substring(6) : IosAssets.artworkKey(item);
        boolean book = "book".equals(item.type) || "comic".equals(item.type) || "bookserial".equals(item.type);
        View cover = host.searchArtwork(item, key, book ? 0 : radius);
        return book ? new BookFigure(host, cover) : cover;
    }

    private SearchEntity() {}
}
