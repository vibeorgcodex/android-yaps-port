package org.vibeorg.yaps;

import android.content.Context;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

final class OpenMedia {
    static final String PREVIEW_FRAGMENT = "open-film-preview";
    private static final String VIDEO_ROOT = "asset:///media/open/videos/";
    private static final Pattern BOOK_ID = Pattern.compile("open-(tolstoy|book)-[a-z0-9-]+");
    private enum Film {
        BUNNY("bunny", "Big Buck Bunny", "openFilmBunny"),
        SINTEL("sintel", "Sintel", "openFilmSintel"),
        ELEPHANTS("elephants", "Elephants Dream", "openFilmElephants"),
        TEARS("tears", "Tears of Steel", "openFilmTears"),
        SPRING("spring", "Spring", "openFilmSpring");

        final String path;
        final String title;
        final String artwork;

        Film(String slug, String title, String artwork) {
            this.path = VIDEO_ROOT + slug + ".mp4";
            this.title = title;
            this.artwork = artwork;
        }
    }
    private static final Film[] FILMS = Film.values();

    private OpenMedia() {}

    static boolean bundledVideoPreview(Catalog.Item item) {
        return ("movie".equals(item.type) || "series".equals(item.type) || "episode".equals(item.type) || "ott-title".equals(item.type))
                && (item.media.isEmpty() || item.media.startsWith("asset:///media/ios/"));
    }

    private static boolean needsPreview(Catalog.Item item) {
        return bundledVideoPreview(item) || (item.media.startsWith("file:")
                && item.media.endsWith("#" + PREVIEW_FRAGMENT));
    }

    private static Film film(Catalog.Item item) {
        if (needsPreview(item)) return FILMS[Math.floorMod(item.id.hashCode(), FILMS.length)];
        for (Film film : FILMS) if (film.path.equals(item.media)) return film;
        return null;
    }

    static String videoSource(Catalog.Item item) {
        if (item.media.startsWith("file:") && needsPreview(item))
            return item.media.substring(0, item.media.indexOf('#'));
        Film film = film(item);
        return film == null ? item.media : film.path;
    }

    static int initialVideoPosition(Catalog.Item item, int encodedMs) {
        if (item.position <= 0 || encodedMs <= 0) return 0;
        if (needsPreview(item)) {
            if (item.duration <= item.position) return 0;
            return (int) ((long) encodedMs * item.position / item.duration);
        }
        long timelineMs = item.position * 1000L;
        return timelineMs < encodedMs ? (int) timelineMs : 0;
    }

    static String videoArtwork(Catalog.Item item) {
        Film film = film(item);
        return film == null ? "" : film.artwork;
    }

    static String videoActionLabel(Catalog.Item item) {
        return needsPreview(item) ? "Смотреть предпросмотр" : "Смотреть фрагмент";
    }

    static String videoCaption(Catalog.Item item) {
        Film film = film(item);
        if (film == null) return "Фрагмент · " + item.title;
        return (needsPreview(item) ? "Демофрагмент · " : "Фрагмент · ") + film.title
                + " · Blender";
    }

    private static String personalText(Catalog.Item book) {
        String text = PersonalCatalog.path(book.text);
        if (text.endsWith(".txt")) return text;
        String media = PersonalCatalog.path(book.media);
        return media.endsWith(".txt") ? media : "";
    }

    static boolean hasBook(Catalog.Item book) {
        return book != null && "book".equals(book.type) && (BOOK_ID.matcher(book.id).matches() || !personalText(book).isEmpty());
    }

    static String bookText(Context context, Catalog.Item book) {
        if (!hasBook(book)) return "";
        String personal = personalText(book);
        return personal.isEmpty() ? readBookAsset(context, book.id) : readText(context, personal);
    }

    static String synopsisExcerpt(Context context, Catalog.Item book) {
        if (!hasBook(book)) return "";
        try (InputStreamReader input = new InputStreamReader(
                context.getAssets().open(personalText(book).isEmpty() ? "media/open/books/" + book.id + ".txt" : personalText(book)), StandardCharsets.UTF_8)) {
            char[] prefix = new char[4096];
            int length = input.read(prefix);
            return length <= 0 ? "" : new String(prefix, 0, length);
        } catch (IOException unavailable) {
            return "";
        }
    }

    static String bookExcerpt(Context context, Catalog.Item book) {
        return "gb-5UhmEQAAQBAJ".equals(book.id) ? readBookAsset(context, "excerpt-anna-karenina") : "";
    }

    private static String readBookAsset(Context context, String file) {
        return readText(context, "media/open/books/" + file + ".txt");
    }

    private static String readText(Context context, String path) {
        try (BufferedReader input = new BufferedReader(new InputStreamReader(
                context.getAssets().open(path), StandardCharsets.UTF_8))) {
            StringBuilder text = new StringBuilder();
            String line;
            while ((line = input.readLine()) != null) {
                if (text.length() > 0) text.append('\n');
                text.append(line);
            }
            return text.toString();
        } catch (IOException ignored) {
            return "";
        }
    }
}
