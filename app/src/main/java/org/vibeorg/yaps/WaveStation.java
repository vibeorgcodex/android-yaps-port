package org.vibeorg.yaps;

/** The same cover identity travels with a station from the wheel into the library. */
final class WaveStation {
    static final WaveStation[] WHEEL = {
            new WaveStation("wave-playlist-1615514485", "Джаз", "vibeAgentElectronicsPink", 0xffe7338f, 0xfff4a4cd),
            new WaveStation("wave-playlist-1306931615", "Рок", "vibeAgentAltrock", 0xff4f6c9b, 0xffbbc8dd),
            new WaveStation("wave-playlist-6598036324", "Lo-fi", "vibeStationPopIndigo", 0xfff02a4f, 0xfff8a0b0),
            new WaveStation("wave-playlist-8716319082", "Инди", "vibeAgentElectronicsBlue", 0xff426df5, 0xff9eb4fa),
            new WaveStation("tropical-dreampop", "Дрим-поп", "vibeStationSentimentalAquamarine", 0xff42b4aa, 0xffbaf9dc),
            new WaveStation("dacha-shoegaze", "Шугейз", "vibeStationSentimentalCoral", 0xffd45a66, 0xfffda193),
            new WaveStation("siberian-postpunk", "Постпанк", "vibeStationAltrockSapphire", 0xff645acc, 0xffb3afff)
    };

    final Catalog.Item item;
    final String agent;
    final int fill, rim;

    private WaveStation(String id, String name, String agent, int fill, int rim) {
        String url = id.startsWith("wave-playlist-")
                ? "https://www.deezer.com/playlist/" + id.substring("wave-playlist-".length()) : "";
        this.item = new Catalog.Item(id, "station", name, "", "", "asset:" + agent, "", url);
        this.agent = agent;
        this.fill = fill;
        this.rim = rim;
    }

    static WaveStation personal(Catalog.Item item, int index) {
        WaveStation template = WHEEL[Math.floorMod(index, WHEEL.length)];
        int tint = item.waveBucket.isEmpty() ? template.fill : android.graphics.Color.parseColor(item.waveBucket);
        int rim = item.waveRim.isEmpty() ? PersonalWaveHero.artistInk(tint) : android.graphics.Color.parseColor(item.waveRim);
        return new WaveStation(item, template.agent, tint, rim);
    }

    private WaveStation(Catalog.Item item, String agent, int fill, int rim) {
        this.item = item;
        this.agent = agent;
        this.fill = fill;
        this.rim = rim;
    }

    static Catalog.Item named(String title, String artwork) {
        for (WaveStation station : WHEEL) {
            if (title.equals(station.item.title)) return station.item;
        }
        return new Catalog.Item("wave-" + title, "station", title, "", "", "asset:" + artwork, "", "");
    }

    static boolean isDefault(Catalog.Item item) {
        for (WaveStation station : WHEEL) if (station.item.id.equals(item.id)) return true;
        return false;
    }

    static String artwork(Catalog.Item item) {
        if (item.image.startsWith("asset:")) return item.image.substring(6);
        for (WaveStation station : WHEEL) {
            if (station.item.id.equals(item.id)) return station.agent;
        }
        // In 1.5.2 the wheel and the named shelves persisted only an id and title.
        switch (item.id) {
            case "wave-Трип-хоп": return "mockStationTripHop";
            case "wave-Focus": return "mockStationFocus";
            case "wave-Bosnian Rainbows": return "mockStationBosnianRainbows";
            case "wave-Ride": return "mockStationRide";
            case "wave-Portishead": return "mockStationPortishead";
            case "wave-Спокойное": return "mockStationCalm";
            case "wave-Сентиментальное": return "mockStationSentimental";
            case "wave-Грустное": return "mockStationSad";
            case "wave-Бег": return "mockStationRun";
            case "wave-В дороге": case "wave-В дороге": return "mockStationRoad";
            case "wave-Тренируюсь": return "vibeStationAltrockSapphire";
            default: return "";
        }
    }
}
