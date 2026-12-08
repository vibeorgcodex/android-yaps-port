package org.vibeorg.yaps

import org.json.JSONArray
import org.json.JSONObject
import org.vibeorg.yaps.SportsTvGuide.Slot
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.ArrayList
import java.util.Collections

/** Offline broadcast times. A scheduled replay can be on air without the match itself being live.  */
internal class SportsTvGuide(
    data: JSONObject,
) {
    internal class Slot(
        values: JSONArray,
    ) {
        @JvmField val start: Long

        @JvmField val end: Long

        @JvmField val title: String?

        init {
            start = values.getLong(0)
            end = values.getLong(1)
            title = values.getString(2)
        }

        fun onAir(now: Long): Boolean = start <= now && now < end

        fun interval(): String =
            Slot
                .clock(start)!!
                .format(SportsTvGuide.CLOCK) + "–" +
                Slot
                    .clock(end)!!
                    .format(SportsTvGuide.CLOCK) + " мск"

        fun day(): String? = Slot.clock(start)!!.format(SportsTvGuide.DAY)

        companion object {
            private fun clock(stamp: Long): ZonedDateTime? =
                java.time.Instant
                    .ofEpochSecond(stamp)
                    .atZone(SportsCalendar.MOSCOW)
        }
    }

    internal class Channel(
        row: JSONObject,
    ) {
        @JvmField val id: String

        @JvmField val name: String

        @JvmField val image: String

        @JvmField val programmes: MutableList<Slot?>

        init {
            id = row.getString("id")
            name = row.getString("name")
            image = row.getString("image")
            val entries: JSONArray = row.getJSONArray("programmes")
            val slots: MutableList<Slot?> = ArrayList<Slot?>(entries.length())
            for (i: Int in 0..<entries.length()) slots.add(Slot(entries.getJSONArray(i)))
            programmes = Collections.unmodifiableList<Slot?>(slots)
        }

        fun index(now: Long): Int {
            for (i: Int in programmes.indices) if (programmes.get(i)!!.end > now) return i
            return programmes.size - 1
        }
    }

    @JvmField val channels: MutableList<SportsTvGuide.Channel>

    fun titleAt(now: Long): String {
        for (channel: SportsTvGuide.Channel in channels) {
            if (channel.programmes.get(channel.index(now))!!.onAir(now)) return "В эфире телеканалов"
        }
        return "Программа телеканалов"
    }

    init {
        val entries: JSONArray = data.getJSONArray("channels")
        val values: MutableList<SportsTvGuide.Channel?> =
            ArrayList<SportsTvGuide.Channel?>(entries.length())
        for (i: Int in 0..<entries.length()) {
            values.add(
                SportsTvGuide.Channel(
                    entries.getJSONObject(
                        i,
                    ),
                ),
            )
        }
        channels = Collections.unmodifiableList<SportsTvGuide.Channel?>(values)
    }

    companion object {
        private val CLOCK: DateTimeFormatter? = DateTimeFormatter.ofPattern("HH:mm", SportsCalendar.RU)
        private val DAY: DateTimeFormatter? = DateTimeFormatter.ofPattern("d MMMM", SportsCalendar.RU)
    }
}
