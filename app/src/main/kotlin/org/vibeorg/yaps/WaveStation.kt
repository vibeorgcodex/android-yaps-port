package org.vibeorg.yaps

import android.graphics.Color

/** The same cover identity travels with a station from the wheel into the library. */
internal class WaveStation {
    @JvmField
    val item: Catalog.Item

    @JvmField
    val agent: String

    @JvmField
    val fill: Int

    @JvmField
    val rim: Int

    private constructor(id: String, name: String, agent: String, fill: Int, rim: Int) {
        val url =
            if (id.startsWith("wave-playlist-")) {
                "https://www.deezer.com/playlist/" + id.substring("wave-playlist-".length)
            } else {
                ""
            }
        this.item = Catalog.Item(id, "station", name, "", "", "asset:" + agent, "", url)
        this.agent = agent
        this.fill = fill
        this.rim = rim
    }

    private constructor(item: Catalog.Item, agent: String, fill: Int, rim: Int) {
        this.item = item
        this.agent = agent
        this.fill = fill
        this.rim = rim
    }

    companion object {
        @JvmField
        val WHEEL: Array<WaveStation> =
            arrayOf<WaveStation>(
                WaveStation("wave-playlist-1615514485", "Джаз", "vibeAgentElectronicsPink", -0x18cc71, -0xb5b33),
                WaveStation("wave-playlist-1306931615", "Рок", "vibeAgentAltrock", -0xb09365, -0x443723),
                WaveStation("wave-playlist-6598036324", "Lo-fi", "vibeStationPopIndigo", -0xfd5b1, -0x75f50),
                WaveStation("wave-playlist-8716319082", "Инди", "vibeAgentElectronicsBlue", -0xbd920b, -0x614b06),
                WaveStation("tropical-dreampop", "Дрим-поп", "vibeStationSentimentalAquamarine", -0xbd4b56, -0x450624),
                WaveStation("dacha-shoegaze", "Шугейз", "vibeStationSentimentalCoral", -0x2ba59a, -0x25e6d),
                WaveStation("siberian-postpunk", "Постпанк", "vibeStationAltrockSapphire", -0x9ba534, -0x4c5001),
            )

        @JvmStatic
        fun personal(
            item: Catalog.Item,
            index: Int,
        ): WaveStation {
            val template: WaveStation = WHEEL[Math.floorMod(index, WHEEL.size)]
            val tint = if (item.waveBucket.isEmpty()) template.fill else Color.parseColor(item.waveBucket)

            val rim =
                if (item.waveRim.isEmpty()) PersonalWaveHero.artistInk(tint) else Color.parseColor(item.waveRim)
            return WaveStation(item, template.agent, tint, rim)
        }

        @JvmStatic
        fun named(
            title: String,
            artwork: String?,
        ): Catalog.Item {
            for (station in WHEEL) {
                if (title == station.item.title) return station.item
            }
            return Catalog.Item("wave-" + title, "station", title, "", "", "asset:" + artwork, "", "")
        }

        @JvmStatic
        fun isDefault(item: Catalog.Item): Boolean {
            for (station in WHEEL) if (station.item.id == item.id) return true
            return false
        }

        @JvmStatic
        fun artwork(item: Catalog.Item): String {
            if (item.image.startsWith("asset:")) return item.image.substring(6)
            for (station in WHEEL) {
                if (station.item.id == item.id) return station.agent
            }
            // In 1.5.2 the wheel and the named shelves persisted only an id and title.
            when (item.id) {
                "wave-Трип-хоп" -> return "mockStationTripHop"
                "wave-Focus" -> return "mockStationFocus"
                "wave-Bosnian Rainbows" -> return "mockStationBosnianRainbows"
                "wave-Ride" -> return "mockStationRide"
                "wave-Portishead" -> return "mockStationPortishead"
                "wave-Спокойное" -> return "mockStationCalm"
                "wave-Сентиментальное" -> return "mockStationSentimental"
                "wave-Грустное" -> return "mockStationSad"
                "wave-Бег" -> return "mockStationRun"
                "wave-В дороге", "wave-В дороге" -> return "mockStationRoad"
                "wave-Тренируюсь" -> return "vibeStationAltrockSapphire"
                else -> return ""
            }
        }
    }
}
