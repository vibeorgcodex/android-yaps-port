package org.vibeorg.yaps;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

/** Metadata and independently available editions of one work. All provider calls run off the UI thread. */
final class BookVersions {
    static final class Print {
        final Catalog.Item item;
        final String publisher, published, maturity;
        final int pages, readers;
        final List<String> categories = new ArrayList<>();

        Print(Catalog.Item item, JSONObject info) {
            this.item = item;
            publisher = info.optString("publisher");
            published = info.optString("publishedDate");
            maturity = "MATURE".equals(info.optString("maturityRating")) ? "Для взрослых" : "";
            int providerPages = info.optInt("pageCount");
            pages = providerPages > 0 ? providerPages : sourcePages(item.source);
            readers = info.optInt("readersCount", -1);
            JSONArray values = info.optJSONArray("categories");
            if (values != null) {
                for (int i = 0; i < values.length(); i++) {
                    String label = values.optString(i).trim();
                    if (!label.isEmpty() && !categories.contains(label)) categories.add(label);
                }
            }
        }
    }

    static final class Audio {
        final Catalog.Item album;
        final List<Catalog.Item> chapters;
        final String label;
        final int duration, listens, chapterCount;

        Audio(Catalog.Item album, List<Catalog.Item> chapters, JSONObject details) {
            this.album = album;
            this.chapters = new ArrayList<>();
            int seconds = 0;
            for (Catalog.Item chapter : chapters) {
                if (!"track".equals(chapter.type) || chapter.media.isEmpty()) continue;
                this.chapters.add(chapter);
                seconds += chapter.duration;
            }
            label = details.optString("label");
            listens = details.optInt("listensCount", -1);
            chapterCount = Math.max(details.optInt("nb_tracks"), !this.chapters.isEmpty()
                    ? this.chapters.size() : album != null && !album.media.isEmpty() ? 1 : 0);
            int albumDuration = album == null ? 0 : album.duration;
            duration = details.optInt("duration") > 0 ? details.optInt("duration") : Math.max(seconds, albumDuration);
        }

        boolean playable() {
            return !chapters.isEmpty() || (album != null && !album.media.isEmpty());
        }
    }

    static Print print(Catalog catalog, Catalog.Item item) {
        if (catalog.personal != null) return new Print(item, new JSONObject());
        JSONObject info = null;
        try {
            info = catalog.bookVolume(item).optJSONObject("volumeInfo");
        } catch (IOException | JSONException ignored) {
            // The bundled edition stays readable without Google Books.
        }
        Catalog.Item detailed = info == null ? item : catalog.details(item);
        return new Print(detailed, info == null ? new JSONObject() : info);
    }

    // Tolstoy Digital TEI filenames encode the inclusive page range of the 90-volume edition.
    // Its <biblScope> and page-break marks identify the same start and end pages.
    private static final Pattern TOLSTOY_PAGES = Pattern.compile(
            "https://github\\.com/tolstoydigital/TEI/blob/[a-f0-9]{40}/texts/(?:works|azbuka)/v[0-9]+_([0-9]{1,4})_([0-9]{1,4})_[^/]+\\.xml");

    static int sourcePages(String source) {
        Matcher pages = TOLSTOY_PAGES.matcher(source);
        if (!pages.matches()) return -1;
        int first = Integer.parseInt(pages.group(1)), last = Integer.parseInt(pages.group(2));
        return first > 0 && last >= first ? last - first + 1 : -1;
    }

    static String statCount(int value) {
        if (value < 0) return "—";
        if (value < 1000) return Integer.toString(value);
        NumberFormat formatter = NumberFormat.getNumberInstance(new Locale("ru", "RU"));
        formatter.setMaximumFractionDigits(1);
        return formatter.format(value / 1000d) + "\u00a0тыс.";
    }

    static String statHours(int seconds) {
        if (seconds <= 0) return "—";
        if (seconds < 18) return "<0,01";
        NumberFormat formatter = NumberFormat.getNumberInstance(new Locale("ru", "RU"));
        formatter.setMaximumFractionDigits(seconds < 3600 ? 2 : 1);
        return formatter.format(seconds / 3600d);
    }

    static String author(Catalog.Item item) {
        return item.subtitle.replace(" · синтез речи", "");
    }

    static String plural(int value, String one, String few, String many) {
        int tail = value % 100;
        if (tail >= 11 && tail <= 14) return many;
        int last = value % 10;
        return last == 1 ? one : last >= 2 && last <= 4 ? few : many;
    }

    static String surname(String authors) {
        String[] words = Catalog.normalize(authors.split(",", 2)[0]).split(" ");
        String name = words[words.length - 1];
        return name.length() > 1 ? name : "";
    }

    static String coreTitle(String title) {
        return Catalog.normalize(title.split(":", 2)[0]);
    }

    static String audioQuery(Catalog.Item book) {
        String author = surname(book.subtitle);
        String title = coreTitle(book.title);
        return author.isEmpty() || title.isEmpty() ? "" : title + " " + author;
    }

    private static boolean containsWords(String text, String words) {
        return !words.isEmpty() && (" " + Catalog.normalize(text) + " ").contains(" " + words + " ");
    }

    static Catalog.Item matchAudio(Catalog.Item book, List<Catalog.Item> candidates) {
        String title = coreTitle(book.title);
        String author = surname(book.subtitle);
        int best = 0;
        Catalog.Item match = null;
        for (Catalog.Item candidate : candidates) {
            if (!containsWords(candidate.title, title)) continue;
            boolean authorIsArtist = containsWords(candidate.subtitle, author);
            if (!authorIsArtist && !containsWords(candidate.title, author)) continue;
            int score = (authorIsArtist ? 2 : 0) + (Catalog.normalize(candidate.title).equals(title) ? 2 : 1);
            if (score > best) {
                best = score;
                match = candidate;
            }
        }
        return match;
    }

    private static final String EXAMPLE_RECORDING = "open-reading-prisoner";

    static Catalog.Item printEdition(Catalog catalog, Catalog.Item selected) {
        if (!"audiobook".equals(selected.type)) return selected;
        for (Catalog.Item work : catalog.local()) {
            if ("book".equals(work.type) && (work.id.equals(selected.relatedId)
                    || work.title.equalsIgnoreCase(selected.title)
                    && !work.subtitle.isEmpty() && selected.subtitle.startsWith(work.subtitle))) return work;
        }
        return new Catalog.Item(selected.id, "book", selected.title, selected.subtitle,
                selected.description, "", "", selected.url);
    }

    static Audio availableAudio(Catalog catalog, Catalog.Item book, Catalog.Item selected) {
        if ("audiobook".equals(selected.type) && (!selected.media.isEmpty() || !catalog.bundledChildren(selected).isEmpty())) {
            return new Audio(selected, catalog.bundledChildren(selected), new JSONObject());
        }
        Audio linked = localAudio(catalog, book);
        if (linked.playable() || catalog.personal != null) return linked;
        Catalog.Item example = exampleRecording(catalog);
        return new Audio(example, catalog.bundledChildren(example), new JSONObject());
    }

    static Catalog.Item exampleRecording(Catalog catalog) {
        for (Catalog.Item work : catalog.local()) {
            if (EXAMPLE_RECORDING.equals(work.id)) return work;
        }
        throw new IllegalStateException("Bundled complete audiobook is missing");
    }

    static boolean usesExample(Audio audio, Catalog.Item book) {
        if (audio.album == null || !EXAMPLE_RECORDING.equals(audio.album.id) || audio.album.relatedId.equals(book.id)) return false;
        return !coreTitle(audio.album.title).equals(coreTitle(book.title))
                || !containsWords(audio.album.subtitle, surname(book.subtitle));
    }

    static Audio localAudio(Catalog catalog, Catalog.Item book) {
        Catalog.Item album = null;
        for (Catalog.Item candidate : catalog.local()) {
            if ("audiobook".equals(candidate.type) && candidate.relatedId.equals(book.id) && !candidate.media.isEmpty()) {
                album = candidate;
                break;
            }
        }
        return new Audio(album, catalog.bundledChildren(album == null ? book : album), new JSONObject());
    }

    static Audio audio(Catalog catalog, Catalog.Item book, Catalog.Item selected) {
        if ("audiobook".equals(selected.type) && (!selected.media.isEmpty() || !catalog.bundledChildren(selected).isEmpty())) {
            return new Audio(selected, catalog.bundledChildren(selected), new JSONObject());
        }
        Audio bundled = localAudio(catalog, book);
        if (bundled.playable() || catalog.personal != null) return bundled;
        try {
            Catalog.Item match = "audiobook".equals(selected.type) ? selected : matchAudio(book, catalog.audioBookSearch(audioQuery(book), 10));
            if (match == null) return bundled;
            JSONObject details;
            try {
                details = catalog.audioBookAlbum(match);
            } catch (IOException | JSONException unavailable) {
                details = new JSONObject();
            }
            return new Audio(match, catalog.children(match), details);
        } catch (IOException | JSONException unavailable) {
            return bundled;
        }
    }

    static List<Catalog.Item> audioRelated(Catalog catalog, Catalog.Item book, Catalog.Item album) {
        String author = surname(book.subtitle);
        if (author.isEmpty()) return Collections.emptyList();
        LinkedHashMap<String, Catalog.Item> matches = new LinkedHashMap<>();
        for (Catalog.Item candidate : catalog.local()) {
            if (!"audiobook".equals(candidate.type) || candidate.relatedId.equals(book.id)
                    || !containsWords(candidate.subtitle, author)) continue;
            matches.put(candidate.key(), candidate);
        }
        try {
            for (Catalog.Item candidate : catalog.audioBookSearch(book.subtitle.split(",", 2)[0], 25)) {
                if (album != null && candidate.key().equals(album.key())) continue;
                if (!containsWords(candidate.title, author) && !containsWords(candidate.subtitle, author)) continue;
                if (!containsWords(candidate.title, coreTitle(book.title))) matches.putIfAbsent(candidate.key(), candidate);
                if (matches.size() >= 10) break;
            }
        } catch (IOException | JSONException unavailable) {
            // Other downloaded readings remain available.
        }
        return new ArrayList<>(matches.values());
    }

    static List<Catalog.Item> localShelf(Catalog catalog, Catalog.Item book, boolean editions) {
        return selectBooks(catalog.local(), book, editions);
    }

    static List<Catalog.Item> printShelf(Catalog catalog, Catalog.Item book, boolean editions) {
        List<Catalog.Item> rows = new ArrayList<>(catalog.local());
        if (!audioQuery(book).isEmpty()) {
            if (editions) {
                try {
                    rows.addAll(catalog.findBookEditions(audioQuery(book)));
                } catch (IOException | JSONException ignored) {
                    // Use editions present in the installed catalog.
                }
            } else {
                rows.addAll(catalog.related(book));
            }
        }
        return selectBooks(rows, book, editions);
    }

    static List<Catalog.Item> selectBooks(List<Catalog.Item> rows, Catalog.Item book, boolean editions) {
        String author = surname(book.subtitle);
        String title = coreTitle(book.title);
        LinkedHashMap<String, Catalog.Item> matches = new LinkedHashMap<>();
        for (Catalog.Item candidate : rows) {
            if (!"book".equals(candidate.type) || candidate.id.equals(book.id)
                    || !containsWords(candidate.subtitle, author)) continue;
            if (containsWords(candidate.title, title) != editions) continue;
            String key = editions ? candidate.id : coreTitle(candidate.title);
            matches.putIfAbsent(key, candidate);
            if (matches.size() == 10) break;
        }
        return new ArrayList<>(matches.values());
    }

    static List<Catalog.Item> recommendations(List<Catalog.Item> local, Catalog.Item work,
                                              String type, List<Catalog.Item> related) {
        LinkedHashMap<String, Catalog.Item> picks = new LinkedHashMap<>();
        for (Catalog.Item item : related) if (!item.title.equalsIgnoreCase(work.title)) picks.put(item.key(), item);
        for (Catalog.Item item : local) {
            if (picks.size() >= 10) break;
            if (type.equals(item.type) && !item.title.equalsIgnoreCase(work.title)) picks.putIfAbsent(item.key(), item);
        }
        return new ArrayList<>(picks.values());
    }

    static Catalog.Item displayedEdition(Catalog.Item selected, Catalog.Item print) {
        try {
            return Catalog.Item.fromJson(selected.toJson().put("type", "audiobook")
                    .put("relatedId", print.id).put("subtitle", author(selected)));
        } catch (JSONException e) { throw new IllegalArgumentException(e); }
    }

    static List<Catalog.Item> playbackChapters(Audio audio, Catalog.Item selected, Catalog.Item print) {
        List<Catalog.Item> parts = audio.chapters.isEmpty() ? Collections.singletonList(audio.album) : audio.chapters;
        List<Catalog.Item> queue = new ArrayList<>();
        for (Catalog.Item part : parts) {
            if (part == null || part.media.isEmpty()) continue;
            try {
                JSONObject row = part.toJson().put("type", "audiobook").put("relatedId", print.id)
                        .put("albumTitle", audio.album == null ? selected.title : audio.album.title);
                if (usesExample(audio, print)) row.put("id", selected.id + "~" + part.id);
                queue.add(Catalog.Item.fromJson(row));
            } catch (JSONException e) { throw new IllegalArgumentException(e); }
        }
        return queue;
    }

    private BookVersions() {}
}
