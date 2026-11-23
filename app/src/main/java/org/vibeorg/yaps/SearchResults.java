package org.vibeorg.yaps;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** One query's committed pages. Late responses cannot move an already displayed card. */
final class SearchResults {
    static final int TRACK = 0, ALBUM = 1, ARTIST = 2, PLAYLIST = 3, CINEMA = 4, BOOKS = 5, PEOPLE = 6, AUDIOBOOKS = 7;
    static final int SOURCES = 8;
    static final int[] SERVICES = {1, 1, 1, 1, 2, 3, 2, 3};

    static final class Page {
        final List<Catalog.Item> items;
        final boolean more;

        Page(List<Catalog.Item> items, boolean more) {
            this.items = items;
            this.more = more;
        }
    }

    private final int[] next = new int[SOURCES];
    private final boolean[] failed = new boolean[SOURCES];
    private final List<List<Catalog.Item>> lists = new ArrayList<>();
    private final Set<String> keys = new HashSet<>();
    private final String needle;

    SearchResults(String term) {
        needle = normalizeTitle(term);
        for (int service = 0; service <= 3; service++) lists.add(new ArrayList<>());
    }

    /** A negative cursor means this source is not part of this request. */
    int[] cursors(int service, boolean retry) {
        int[] cursors = next.clone();
        for (int i = 0; i < SOURCES; i++) {
            if ((service != 0 && SERVICES[i] != service) || failed[i] != retry) cursors[i] = -1;
        }
        return cursors;
    }

    boolean hasMore(int service) {
        for (int cursor : cursors(service, false)) if (cursor >= 0) return true;
        return false;
    }

    boolean hasFailure(int service) {
        for (int i = 0; i < SOURCES; i++) {
            if (i != PEOPLE && failed[i] && (service == 0 || SERVICES[i] == service)) return true;
        }
        return false;
    }

    List<Catalog.Item> items(int service) { return Collections.unmodifiableList(lists.get(service)); }

    void append(int[] cursors, Page[] pages, List<Catalog.Item> local) {
        List<List<Catalog.Item>> batch = new ArrayList<>();
        for (int service = 0; service <= 3; service++) batch.add(new ArrayList<>());
        for (int i = 0; i < SOURCES; i++) {
            if (cursors[i] < 0 || cursors[i] != next[i]) continue;
            Page page = pages[i];
            failed[i] = page == null;
            if (page == null) continue;
            next[i] = page.more ? cursors[i] + 1 : -1;
            for (Catalog.Item item : page.items) add(batch, item);
        }
        for (Catalog.Item item : local) add(batch, item);
        List<List<List<Catalog.Item>>> tiers = new ArrayList<>();
        for (int tier = 0; tier < 7; tier++) {
            List<List<Catalog.Item>> services = new ArrayList<>();
            for (int service = 0; service <= 3; service++) services.add(new ArrayList<>());
            tiers.add(services);
        }
        for (int service = 1; service <= 3; service++) {
            lists.get(service).addAll(batch.get(service));
            for (Catalog.Item item : batch.get(service)) tiers.get(tier(item, needle)).get(service).add(item);
        }
        for (List<List<Catalog.Item>> services : tiers) {
            int longest = Math.max(services.get(1).size(), Math.max(services.get(2).size(), services.get(3).size()));
            for (int row = 0; row < longest; row++) {
                for (int service = 1; service <= 3; service++) {
                    List<Catalog.Item> group = services.get(service);
                    if (row < group.size()) lists.get(0).add(group.get(row));
                }
            }
        }
    }

    private void add(List<List<Catalog.Item>> batch, Catalog.Item item) {
        if (keys.add(item.key())) batch.get(domain(item)).add(item);
    }

    static int domain(Catalog.Item item) {
        switch (item.type) {
            case "track": case "album": case "artist": case "playlist": case "station": return 1;
            case "ott-title": case "ott-channel": case "ott-collection": case "ott-showcase":
            case "video": case "movie": case "series": case "episode": return 2;
            case "person":
                String role = Catalog.normalize(item.subtitle);
                return role.contains("писател") || role.contains("автор") ? 3 : 2;
            default: return 3;
        }
    }

    static String normalizeTitle(String text) {
        return Catalog.normalize(text).replaceFirst("^(?:the|an|a) +", "");
    }

    static int tier(Catalog.Item item, String needle) {
        String title = normalizeTitle(item.title);
        String alias = normalizeTitle(item.altTitle);
        int titleRank = Math.min(titleTier(title, needle), titleTier(alias, needle));
        if (titleRank <= 3 || needle.isEmpty()) return titleRank;
        if (Catalog.normalize(item.subtitle).contains(needle)) return 4;
        return titleRank;
    }

    private static int titleTier(String title, String needle) {
        if (title.isEmpty() || needle.isEmpty()) return 6;
        String joined = title.replace(" ", ""), wanted = needle.replace(" ", "");
        if (joined.equals(wanted)) return 0;
        if (joined.startsWith(wanted)) return 1;
        if ((" " + title + " ").contains(" " + needle + " ")) return 2;
        if (joined.contains(wanted)) return 3;
        if (wanted.length() < 4 || wanted.length() > 160) return 6;
        int limit = wanted.length() < 8 ? 1 : 2;
        if (near(joined, wanted, limit)) return 5;
        for (String token : title.split(" ")) if (near(token, wanted, limit)) return 5;
        return 6;
    }

    private static boolean near(String word, String wanted, int limit) {
        if (Math.abs(word.length() - wanted.length()) > limit) return false;
        int[] previous = new int[wanted.length() + 1], current = new int[previous.length];
        for (int j = 0; j < previous.length; j++) previous[j] = j;
        for (int i = 1; i <= word.length(); i++) {
            current[0] = i;
            int lowest = i;
            for (int j = 1; j < current.length; j++) {
                int substitute = previous[j - 1] + (word.charAt(i - 1) == wanted.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(substitute, Math.min(previous[j] + 1, current[j - 1] + 1));
                lowest = Math.min(lowest, current[j]);
            }
            if (lowest > limit) return false;
            int[] old = previous; previous = current; current = old;
        }
        return previous[wanted.length()] <= limit;
    }
}
