package org.vibeorg.yaps

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.vibeorg.yaps.SportsCalendar.Team
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.ArrayList
import java.util.Collections
import java.util.Comparator

/** Public schedules are usable offline. Only a published result can mark a match as finished.  */
internal class SportsCalendar private constructor(
    context: android.content.Context,
) {
    internal class Team(
        key: String,
        teams: JSONObject,
    ) {
        @JvmField val name: String

        @JvmField val image: String

        @JvmField val darkPlate: Boolean

        init {
            val row: JSONObject? = teams.optJSONObject(key)
            name = if (row == null) key else row.optString("name", key)
            image = if (row == null) "" else row.optString("image")
            darkPlate = row != null && row.optBoolean("darkPlate")
        }
    }

    internal class Event(
        row: JSONObject,
        leagues: JSONObject,
        teams: JSONObject,
    ) {
        @JvmField val league: String

        @JvmField val tournament: String

        @JvmField val sport: String

        @JvmField val calendarUrl: String

        @JvmField val round: String

        @JvmField val venue: String

        @JvmField val score: String

        @JvmField val first: Team

        @JvmField val second: Team

        @JvmField val start: ZonedDateTime?

        @JvmField val date: LocalDate

        init {
            league = row.getString("league")
            val info: JSONObject = leagues.getJSONObject(league)
            tournament = info.getString("title")
            sport = info.getString("sport")
            calendarUrl = info.getString("schedule")
            first = Team(row.getString("first"), teams)
            second = Team(row.getString("second"), teams)
            round = row.getString("round")
            venue = row.optString("venue")
            score = row.optString("score")
            val timestamp: String = row.getString("start")
            start =
                if (timestamp.length == 10) {
                    null
                } else {
                    OffsetDateTime
                        .parse(timestamp)
                        .atZoneSameInstant(SportsCalendar.MOSCOW)
                }
            date = if (start == null) LocalDate.parse(timestamp) else start.toLocalDate()
        }

        fun title(): String? = if (second.name.isEmpty()) first.name else first.name + " — " + second.name

        fun time(): String = if (start == null) "Время уточняется" else start.format(SportsCalendar.TIME) + " мск"

        fun status(today: LocalDate?): String {
            if (!score.isEmpty()) return "Завершён"
            return if (date.isBefore(today)) "В архиве расписания" else "В расписании"
        }
    }

    @JvmField val events: MutableList<SportsCalendar.Event>

    @JvmField val television: SportsTvGuide

    init {
        val data: JSONObject = SportsCalendar.read(context, "calendar.json")
        television = SportsTvGuide(SportsCalendar.read(context, "television.json"))
        val leagues: JSONObject = data.getJSONObject("tournaments")
        val teams: JSONObject = SportsCalendar.read(context, "teams.json")
        val rows: JSONArray = data.getJSONArray("events")
        val entries: MutableList<SportsCalendar.Event> =
            ArrayList<SportsCalendar.Event>(rows.length())
        for (i: Int in 0..<rows.length()) {
            entries.add(
                SportsCalendar.Event(
                    rows.getJSONObject(i),
                    leagues,
                    teams,
                ),
            )
        }
        entries.sortWith(
            Comparator
                .comparing<SportsCalendar.Event?, LocalDate?>(java.util.function.Function { e: SportsCalendar.Event? -> e!!.date })
                .thenComparing<ZonedDateTime?>(
                    java.util.function.Function { e: SportsCalendar.Event? -> e!!.start },
                    Comparator.nullsLast<ZonedDateTime?>(Comparator.naturalOrder<ZonedDateTime?>()),
                ),
        )
        events = Collections.unmodifiableList<SportsCalendar.Event?>(entries)
    }

    fun on(day: LocalDate?): MutableList<SportsCalendar.Event> {
        val rows: MutableList<SportsCalendar.Event> =
            ArrayList<SportsCalendar.Event>()
        for (event: SportsCalendar.Event in events) if (event.date == day) rows.add(event)
        return rows
    }

    fun league(id: String?): MutableList<SportsCalendar.Event> {
        val rows: MutableList<SportsCalendar.Event> =
            ArrayList<SportsCalendar.Event>()
        for (event: SportsCalendar.Event in events) if (event.league == id) rows.add(event)
        return rows
    }

    fun feature(date: LocalDate?): SportsCalendar.Event {
        val italian: MutableList<SportsCalendar.Event> = league("seriea")
        val first: Int = kotlin.math.min(SportsCalendar.upcoming(italian, date), italian.size - 1)
        val feature: SportsCalendar.Event = italian.get(first)
        var i: Int = first
        while (i < italian.size && italian.get(i).date == feature.date) {
            val event: SportsCalendar.Event = italian.get(i)
            if ("Ювентус" == event.first.name || "Интер" == event.first.name ||
                "Милан" == event.first.name
            ) {
                return event
            }
            i++
        }
        return feature
    }

    companion object {
        @JvmField val MOSCOW: ZoneId? = ZoneId.of("Europe/Moscow")

        @JvmField val RU: java.util.Locale = java.util.Locale.forLanguageTag("ru")

        @JvmField val DATE: DateTimeFormatter? = DateTimeFormatter.ofPattern("d MMMM", SportsCalendar.RU)
        private val TIME: DateTimeFormatter? = DateTimeFormatter.ofPattern("HH:mm", SportsCalendar.RU)

        @JvmField val LEAGUES: Array<String?> = arrayOf<String?>("seriea", "bundesliga", "nfl", "f1")

        @Volatile
        private var cached: SportsCalendar? = null

        @JvmStatic fun get(context: android.content.Context): SportsCalendar? {
            val result: SportsCalendar? = SportsCalendar.cached
            if (result != null) return result
            synchronized(SportsCalendar::class.java) {
                if (SportsCalendar.cached == null) {
                    try {
                        SportsCalendar.cached = SportsCalendar(context)
                    } catch (failure: IOException) {
                        throw java.lang.IllegalStateException("Не удалось прочитать расписание", failure)
                    } catch (failure: JSONException) {
                        throw java.lang.IllegalStateException("Не удалось прочитать расписание", failure)
                    }
                }
                return SportsCalendar.cached
            }
        }

        @JvmStatic fun upcoming(
            rows: MutableList<SportsCalendar.Event>,
            date: LocalDate?,
        ): Int {
            for (i: Int in rows.indices) if (!rows.get(i).date.isBefore(date)) return i
            return rows.size
        }

        @JvmStatic fun window(
            entries: MutableList<SportsCalendar.Event>,
            date: LocalDate?,
            count: Int,
        ): MutableList<SportsCalendar.Event> {
            val first: Int =
                kotlin.math.min(
                    SportsCalendar.upcoming(entries, date),
                    kotlin.math.max(0, entries.size - count),
                )
            return entries.subList(first, kotlin.math.min(first + count, entries.size))
        }

        @Throws(IOException::class, JSONException::class)
        private fun read(
            context: android.content.Context,
            name: String?,
        ): JSONObject {
            val data: java.lang.StringBuilder = java.lang.StringBuilder()
            BufferedReader(
                InputStreamReader(
                    context.getAssets().open("sports/" + name),
                    StandardCharsets.UTF_8,
                ),
            ).use { reader ->
                var line: String?
                while ((reader.readLine().also { line = it }) != null) data.append(line)
            }
            return JSONObject(data.toString())
        }
    }
}
