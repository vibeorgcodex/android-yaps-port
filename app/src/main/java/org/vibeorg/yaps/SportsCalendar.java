package org.vibeorg.yaps;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Public schedules are usable offline. Only a published result can mark a match as finished. */
final class SportsCalendar {
    static final ZoneId MOSCOW = ZoneId.of("Europe/Moscow");
    static final Locale RU = Locale.forLanguageTag("ru");
    static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMMM", RU);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", RU);
    static final String[] LEAGUES = {"seriea", "bundesliga", "nfl", "f1"};
    private static volatile SportsCalendar cached;

    static final class Team {
        final String name, image;
        Team(String key, JSONObject teams) {
            JSONObject row = teams.optJSONObject(key);
            name = row == null ? key : row.optString("name", key);
            image = row == null ? "" : row.optString("image");
        }
    }

    static final class Event {
        final String league, tournament, sport, calendarUrl, round, venue, score;
        final Team first, second;
        final ZonedDateTime start;
        final LocalDate date;

        Event(JSONObject row, JSONObject leagues, JSONObject teams) throws JSONException {
            league = row.getString("league");
            JSONObject info = leagues.getJSONObject(league);
            tournament = info.getString("title");
            sport = info.getString("sport");
            calendarUrl = info.getString("schedule");
            first = new Team(row.getString("first"), teams);
            second = new Team(row.getString("second"), teams);
            round = row.getString("round");
            venue = row.optString("venue");
            score = row.optString("score");
            String timestamp = row.getString("start");
            start = timestamp.length() == 10 ? null : OffsetDateTime.parse(timestamp).atZoneSameInstant(MOSCOW);
            date = start == null ? LocalDate.parse(timestamp) : start.toLocalDate();
        }

        String title() { return second.name.isEmpty() ? first.name : first.name + " — " + second.name; }
        String time() { return start == null ? "Время уточняется" : start.format(TIME) + " мск"; }
        String status(LocalDate today) {
            if (!score.isEmpty()) return "Завершён";
            return date.isBefore(today) ? "В архиве расписания" : "В расписании";
        }
    }

    final List<Event> events;

    private SportsCalendar(Context context) throws IOException, JSONException {
        JSONObject data = read(context, "calendar.json");
        JSONObject leagues = data.getJSONObject("tournaments");
        JSONObject teams = read(context, "teams.json");
        JSONArray rows = data.getJSONArray("events");
        List<Event> entries = new ArrayList<>(rows.length());
        for (int i = 0; i < rows.length(); i++) entries.add(new Event(rows.getJSONObject(i), leagues, teams));
        entries.sort(Comparator.comparing((Event e) -> e.date)
                .thenComparing(e -> e.start, Comparator.nullsLast(Comparator.naturalOrder())));
        events = Collections.unmodifiableList(entries);
    }

    static SportsCalendar get(Context context) {
        SportsCalendar result = cached;
        if (result != null) return result;
        synchronized (SportsCalendar.class) {
            if (cached == null) {
                try { cached = new SportsCalendar(context); }
                catch (IOException | JSONException failure) { throw new IllegalStateException("Не удалось прочитать расписание", failure); }
            }
            return cached;
        }
    }

    List<Event> on(LocalDate day) {
        List<Event> rows = new ArrayList<>();
        for (Event event : events) if (event.date.equals(day)) rows.add(event);
        return rows;
    }

    List<Event> league(String id) {
        List<Event> rows = new ArrayList<>();
        for (Event event : events) if (event.league.equals(id)) rows.add(event);
        return rows;
    }

    static int upcoming(List<Event> rows, LocalDate date) {
        for (int i = 0; i < rows.size(); i++) if (!rows.get(i).date.isBefore(date)) return i;
        return rows.size();
    }

    private static JSONObject read(Context context, String name) throws IOException, JSONException {
        StringBuilder data = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                context.getAssets().open("sports/" + name), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) data.append(line);
        }
        return new JSONObject(data.toString());
    }
}
