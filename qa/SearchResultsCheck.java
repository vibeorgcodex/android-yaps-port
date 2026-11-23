package org.vibeorg.yaps;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class SearchResultsCheck {
    private static int checks;

    public static void main(String[] args) {
        String needle = SearchResults.normalizeTitle("  Café—noir ");
        String[] titles = {"The Cafe-Noir", "Café noir remix", "Le café noir du soir", "Decafenoir", "Crème", "Cafenoit", "Другой"};
        for (int tier = 0; tier < titles.length; tier++) {
            Catalog.Item hit = new Catalog.Item("" + tier, "album", titles[tier], tier == 4 ? "Cafe Noir" : "",
                    "", "", "", "");
            equal(SearchResults.tier(hit, needle), tier);
        }
        equal(SearchResults.tier(item("track", "cab", "Cab"), "cat"), 6);
        equal(SearchResults.tier(item("book", "tolstoy", "Воскресение"), "воскрисение"), 5);
        SearchResults mixed = new SearchResults("Мир");
        Catalog.Item track = item("track", "song", "Мир");
        Catalog.Item album = item("album", "record", "Мир");
        Catalog.Item weakFilm = item("movie", "weak", "Мир вдвоём");
        Catalog.Item film = item("movie", "film", "Мир");
        Catalog.Item book = item("book", "novel", "Мир");
        int[] cursors = mixed.cursors(0, false);
        SearchResults.Page[] first = finished();
        first[SearchResults.TRACK] = new SearchResults.Page(Arrays.asList(track, track), true);
        first[SearchResults.ALBUM] = new SearchResults.Page(Collections.singletonList(album), false);
        first[SearchResults.CINEMA] = new SearchResults.Page(Arrays.asList(weakFilm, film), true);
        first[SearchResults.BOOKS] = null;
        mixed.append(cursors, first, Collections.singletonList(book));
        equal(mixed.items(0), Arrays.asList(track, film, book, album, weakFilm));
        equal(mixed.items(1), Arrays.asList(track, album));
        equal(mixed.items(2), Arrays.asList(weakFilm, film));
        equal(mixed.items(3), Collections.singletonList(book));
        equal(mixed.hasFailure(3), true);
        equal(mixed.hasFailure(1), false);
        equal(mixed.hasMore(2), true);
        equal(mixed.hasMore(3), false);
        equal(mixed.cursors(0, false)[SearchResults.TRACK], 1);
        equal(mixed.cursors(0, false)[SearchResults.BOOKS], -1);
        int[] retry = mixed.cursors(3, true);
        equal(retry[SearchResults.BOOKS], 0);
        equal(retry[SearchResults.TRACK], -1);
        List<Catalog.Item> prefix = new ArrayList<>(mixed.items(0));
        Catalog.Item lateBook = item("book", "new", "Мир");
        SearchResults.Page[] recovered = finished();
        recovered[SearchResults.BOOKS] = new SearchResults.Page(Arrays.asList(book, lateBook), false);
        mixed.append(retry, recovered, Collections.emptyList());
        equal(mixed.hasFailure(3), false);
        equal(mixed.items(0).subList(0, prefix.size()), prefix);
        equal(mixed.items(0).get(prefix.size()), lateBook);
        Catalog.Item film2 = item("movie", "film2", "Мир");
        SearchResults.Page[] second = finished();
        second[SearchResults.CINEMA] = new SearchResults.Page(Arrays.asList(film, film2), false);
        mixed.append(mixed.cursors(0, false), second, Collections.emptyList());
        equal(mixed.hasMore(0), false);
        equal(mixed.items(2), Arrays.asList(weakFilm, film, film2));
        equal(mixed.items(0).size(), 7);
        mixed.append(cursors, first, Collections.emptyList());
        equal(mixed.items(0).size(), 7);
        equal(mixed.hasFailure(3), false);
        SearchResults noHits = new SearchResults("unknown title");
        noHits.append(noHits.cursors(0, false), finished(), Collections.emptyList());
        equal(noHits.hasFailure(0), false);
        equal(noHits.items(0).isEmpty(), true);
        equal(noHits.hasMore(0), false);
        SearchResults outage = new SearchResults("unknown title");
        outage.append(outage.cursors(0, false), new SearchResults.Page[SearchResults.SOURCES], Collections.emptyList());
        equal(outage.hasFailure(0), true);
        equal(outage.cursors(3, true)[SearchResults.BOOKS], 0);
        equal(outage.hasMore(0), false);
        System.out.println("Search ranking, source order, pagination, failures and retry passed: " + checks);
    }

    private static Catalog.Item item(String kind, String id, String title) {
        return new Catalog.Item(id, kind, title, "", "", "", "", "");
    }

    private static SearchResults.Page[] finished() {
        SearchResults.Page[] replies = new SearchResults.Page[SearchResults.SOURCES];
        Arrays.fill(replies, new SearchResults.Page(Collections.emptyList(), false));
        return replies;
    }

    private static void equal(Object actual, Object expected) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
        checks++;
    }
}
