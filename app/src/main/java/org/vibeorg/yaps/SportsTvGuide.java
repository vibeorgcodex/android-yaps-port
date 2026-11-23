package org.vibeorg.yaps;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Offline broadcast times. A scheduled replay can be on air without the match itself being live. */
final class SportsTvGuide {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm", SportsCalendar.RU);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM", SportsCalendar.RU);

    static final class Slot {
        final long start, end;
        final String title;
        Slot(JSONArray values) throws JSONException {
            start = values.getLong(0);
            end = values.getLong(1);
            title = values.getString(2);
        }
        boolean onAir(long now) { return start <= now && now < end; }
        String interval() { return clock(start).format(CLOCK) + "–" + clock(end).format(CLOCK) + " мск"; }
        String day() { return clock(start).format(DAY); }
        private static ZonedDateTime clock(long stamp) { return Instant.ofEpochSecond(stamp).atZone(SportsCalendar.MOSCOW); }
    }

    static final class Channel {
        final String id, name, image;
        final List<Slot> programmes;
        Channel(JSONObject row) throws JSONException {
            id = row.getString("id");
            name = row.getString("name");
            image = row.getString("image");
            JSONArray entries = row.getJSONArray("programmes");
            List<Slot> slots = new ArrayList<>(entries.length());
            for (int i = 0; i < entries.length(); i++) slots.add(new Slot(entries.getJSONArray(i)));
            programmes = Collections.unmodifiableList(slots);
        }
        int index(long now) {
            for (int i = 0; i < programmes.size(); i++) if (programmes.get(i).end > now) return i;
            return programmes.size() - 1;
        }
    }

    final List<Channel> channels;
    String titleAt(long now) {
        for (Channel channel : channels) {
            if (channel.programmes.get(channel.index(now)).onAir(now)) return "В эфире телеканалов";
        }
        return "Программа телеканалов";
    }

    SportsTvGuide(JSONObject data) throws JSONException {
        JSONArray entries = data.getJSONArray("channels");
        List<Channel> values = new ArrayList<>(entries.length());
        for (int i = 0; i < entries.length(); i++) values.add(new Channel(entries.getJSONObject(i)));
        channels = Collections.unmodifiableList(values);
    }
}
