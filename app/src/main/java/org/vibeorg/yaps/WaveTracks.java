package org.vibeorg.yaps;

import java.util.concurrent.ThreadLocalRandom;

final class WaveTracks {
    private static final String[][] TRACKS = {
            {"741235352", "Disorder", "Joy Division", "013c601da70bf83a0fea61bd9c526449"},
            {"2498167", "A Forest", "The Cure", "e7bc87da0296382c7089aa7631f00058"},
            {"131744032", "Ceremony", "New Order", "197e425f52b7841c402437f34594a7bb"},
            {"1148491", "Spellbound", "Siouxsie and The Banshees", "218fd9b857115b772a34b4d056294ddf"},
            {"942505", "Heaven or Las Vegas", "Cocteau Twins", "be62b1479e0baf17d8f9beca911ee8cd"},
            {"68515055", "Enjoy the Silence", "Depeche Mode", "e73716d037ee24f1331a8c0332526590"},
            {"836932812", "Судно (Борис Рыжий)", "Molchat Doma", "9cfa05e131119b60cf1d5cfe124d7d59"},
    };

    private WaveTracks() {}

    static boolean contains(Catalog.Item item) {
        return item != null && item.id.startsWith("my-vibe-t");
    }

    static Catalog.Item neighbor(Catalog.Item item) {
        int skip = -1;
        if (contains(item)) {
            for (int i = 0; i < TRACKS.length; i++) {
                if (item.id.equals("my-vibe-t" + TRACKS[i][0])) {
                    skip = i;
                    break;
                }
            }
        }
        int index = ThreadLocalRandom.current().nextInt(TRACKS.length - (skip < 0 ? 0 : 1));
        String[] picked = TRACKS[skip >= 0 && index >= skip ? index + 1 : index];
        String cover = "https://cdn-images.dzcdn.net/images/cover/" + picked[3] + "/1000x1000-000000-80-0-0.jpg";
        return new Catalog.Item("my-vibe-t" + picked[0], "track", picked[1], picked[2], "",
                cover, "", "https://www.deezer.com/track/" + picked[0]);
    }
}
