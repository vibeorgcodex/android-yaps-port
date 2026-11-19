package org.vibeorg.yaps;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Content captured in the user-supplied iOS QA record, separate from normal account state. */
final class IosReferenceData {
    private static final String[] FAVORITE_ORDER = {
            "kp-447301", "kp-5283168", "kp-589290", "kp-4540126",
            "gb-E_xrEAAAQBAJ", "zamirovskaya-things", "fedorova-35-july", "gb-wuiaEAAAQBAJ",
            "track-741235352", "track-30910351", "track-672271572",
            "dz-4179081", "dz-11052788", "dz-8287582", "dz-6705100",
            "dz-447073745", "dz-2948621", "dz-160648172", "dz-14880659"
    };
    private static final String[] DOWNLOAD_ORDER = {
            "kp-2000461", "kp-5283168", "gb-wuiaEAAAQBAJ", "gb-mAWwDQAAQBAJ",
            "track-138539981", "track-138546815", "track-1021196862", "track-910120", "track-131744046",
            "track-68515055", "track-70322130", "track-958109", "track-944791", "track-936899",
            "track-104234648", "track-2246288", "track-1265932532", "track-942505", "track-106380372",
            "track-982678", "track-3129748", "track-3614317", "track-3110852", "track-103052662",
            "track-63480987", "track-461043312", "track-13791930", "track-948331", "track-3360821",
            "track-448265892", "track-836932812", "track-2173954687", "track-540172652", "track-5093604",
            "track-30910351", "track-672271572", "track-2302698185", "track-1717942497", "track-7179758",
            "track-29373661", "track-138546809", "track-131744724", "track-5093617",
            "dz-597350882", "dz-14880659"
    };

    private IosReferenceData() {}

    static List<Catalog.Item> favorites(List<Catalog.Item> local, List<Catalog.Item> saved) {
        Map<String, Catalog.Item> known = index(local);
        for (Catalog.Item fallback : Arrays.asList(
                asset("zamirovskaya-things", "book", "Некоторые вещи уже произошли", "Татьяна Замировская", "mockBookZamirovskaya"),
                asset("fedorova-35-july", "book", "35 июля. Но это не точно", "Аня Фёдорова", "mockBookFedorova"),
                aquarium(),
                asset("dz-6705100", "artist", "Musia Totibadze", "", "promoHQMusiaArtist"),
                album("447073745", "Bending Hectic", "The Smile", "9b141e7d5d90de5d992601f92b00cd9c"),
                album("2948621", "Coastal", "The Field Mice", "1897723b4f8e8eb0c4219191e58144ed"),
                album("160648172", "Love Will Tear Us Apart", "Joy Division", "782d05923f29f050b1c799e2d5994526"))) {
            known.putIfAbsent(fallback.id, fallback);
        }
        List<Catalog.Item> ordered = new ArrayList<>();
        for (String id : FAVORITE_ORDER) {
            Catalog.Item item = known.get(id);
            if (item != null) ordered.add(item);
        }
        for (Catalog.Item item : saved) {
            if (!ordered.contains(known.get(item.id)) && !"kp-2000461".equals(item.id)) ordered.add(item);
        }
        return ordered;
    }

    static List<Catalog.Item> downloads(List<Catalog.Item> local, List<Catalog.Item> real, Set<String> dismissed) {
        Map<String, Catalog.Item> known = index(local);
        Map<String, Catalog.Item> result = new LinkedHashMap<>();
        for (Catalog.Item item : real) result.put(item.key(), item);
        for (String id : DOWNLOAD_ORDER) {
            Catalog.Item item = known.get(id);
            if (item != null && !dismissed.contains(item.key())) result.putIfAbsent(item.key(), item);
        }
        return new ArrayList<>(result.values());
    }

    static boolean isDownload(Catalog.Item item) {
        return Arrays.asList(DOWNLOAD_ORDER).contains(item.id);
    }

    static double progress(Catalog.Item item, int shelf) {
        switch (item.id) {
            case "kp-5283168": return shelf == 0 ? .31 : 0;
            case "kp-589290": return .64;
            case "fedorova-35-july": return .29;
            case "gb-wuiaEAAAQBAJ": return .34;
            default: return 0;
        }
    }

    static Catalog.Item aquarium() {
        return new Catalog.Item("dz-4179081", "artist", "Аквариум", "", "",
                "https://cdn-images.dzcdn.net/images/artist/7235346cb03b024ce187eca16aad019f/250x250-000000-80-0-0.jpg",
                "", "https://www.deezer.com/artist/4179081");
    }

    static List<Catalog.Item> weekend(boolean capture) {
        List<Catalog.Item> films = new ArrayList<>();
        String[] titles = {"Летучий корабль", "Сто лет тому вперёд", "Батя", "Пророк"};
        for (int i = capture ? 2 : 0; i < titles.length; i++) {
            films.add(asset("mock-weekend-" + i, "movie", titles[i], "", "mockMoviePoster"));
        }
        return films;
    }

    static List<Catalog.Item> search(String normalized, List<Catalog.Item> local) {
        if ("dune".equals(normalized)) {
            return Arrays.asList(
                    searchHit("artist", "Dune", ""),
                    searchHit("playlist", "Dune", "anonymous"),
                    searchHit("track", "Dunes & Icebergs", "Bekar"),
                    searchHit("album", "Dune (Original Motion Picture Soundtrack)", "Hans Zimmer"),
                    searchHit("album", "Dune (Original Motion Picture Soundtrack)", "Toto"),
                    searchHit("artist", "DUNE (Friday)", ""),
                    searchHit("album", "Dune (Remastered 2017)", "Klaus Schulze"),
                    searchHit("album", "Dune (Part One and Two)", "Nohan"),
                    searchHit("playlist", "Dune Ambient 🌙 music for relaxation", "Naboo Garden"),
                    searchHit("playlist", "Dune 2", "anonymous"),
                    searchHit("track", "The Reason", "Dune"),
                    searchHit("track", "Grenade", "Dune"),
                    searchHit("playlist", "London Ukulele club", "Pauline Ducat"),
                    searchHit("playlist", "100% Brooks & Dunn", "Deezer Artist Editor"),
                    searchHit("track", "Ai No Corrida", "Quincy Jones"),
                    searchHit("playlist", "Drops of Jupiter (Tell Me)", "Bikini Bandits"),
                    searchHit("playlist", "Timothée Chalamet Fan Club <3", "Camojada"),
                    searchHit("playlist", "Morgan Wallen_Nashville", "Cynthia.Peletier")
            );
        }
        if ("дюна".equals(normalized)) {
            List<Catalog.Item> results = new ArrayList<>(Arrays.asList(
                    searchHit("track", "Дюна", "The Chemodan"),
                    searchHit("artist", "Дюна", ""),
                    searchHit("track", "ДЮНА", "TOHASS"),
                    searchHit("track", "Дюна", "BitUs"),
                    searchHit("album", "Дюна", "Sam"),
                    searchHit("album", "Дюна", "Konstantyn Kosty")
            ));
            results.addAll(local);
            return results;
        }
        return Collections.emptyList();
    }

    private static Catalog.Item searchHit(String kind, String title, String subtitle) {
        return new Catalog.Item("qa-search-" + Integer.toUnsignedString((kind + title + subtitle).hashCode()),
                kind, title, subtitle, "", "", "", "");
    }

    private static Catalog.Item album(String id, String title, String artist, String cover) {
        return new Catalog.Item("dz-" + id, "album", title, artist, "",
                "https://cdn-images.dzcdn.net/images/cover/" + cover + "/500x500-000000-80-0-0.jpg",
                "", "https://www.deezer.com/album/" + id);
    }

    private static Catalog.Item asset(String id, String type, String name, String author, String key) {
        return new Catalog.Item(id, type, name, author, "", "asset:" + key, "", "");
    }

    private static Map<String, Catalog.Item> index(List<Catalog.Item> local) {
        Map<String, Catalog.Item> known = new LinkedHashMap<>();
        for (Catalog.Item item : local) known.putIfAbsent(item.id, item);
        return known;
    }
}
