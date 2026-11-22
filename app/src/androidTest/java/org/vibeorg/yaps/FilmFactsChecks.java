package org.vibeorg.yaps;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.List;

/** Independent assertions on incomplete, stale and alternate-provider movie data. */
final class FilmFactsChecks {
    static String run(Context context) {
        try {
            Catalog.Item seed = new Catalog.Item("kp-1", "series", "Сериал", "2019", "", "", "", "");
            JSONObject row = new JSONObject("{'id':1,'name':'Сериал','isSeries':true,'ageRating':0,"
                    + "'rating':{'kp':0},'top250':0,'seriesLength':42,'shortDescription':'Лид.',"
                    + "'description':'Лид. Остальной текст.',"
                    + "'persons':[{'id':2,'name':'Имя','enProfession':'actor','description':'Герой'},"
                    + "{'id':3,'name':'Режиссёр','enProfession':'director'}]}");
            FilmFacts primary = new FilmFacts(seed, row, new JSONObject(), Collections.emptyList());
            check(primary.lead.equals("Лид.") && primary.synopsis.equals("Остальной текст."));
            check(primary.accent.isEmpty() && !primary.rows.containsKey("Оценка"));
            check("0+".equals(primary.rows.get("Возраст")) && "42 мин".equals(primary.rows.get("Длительность")));
            check(primary.cast.size() == 1 && primary.cast.get(0).subtitle.equals("Герой"));
            check(primary.crew.size() == 1 && primary.crew.get(0).id.equals("person-3"));

            JSONObject alternate = new JSONObject("{'kinopoiskId':1,'nameRu':'Сериал',"
                    + "'type':'TV_SERIES','ratingAgeLimits':'age12','ratingKinopoisk':8.1,"
                    + "'genres':[{'genre':'комедия'}],'countries':[{'country':'Россия'}]}");
            FilmFacts fallback = new FilmFacts(seed, alternate, new JSONObject(), Collections.emptyList());
            check("12+".equals(fallback.rows.get("Возраст")) && "комедия".equals(fallback.rows.get("Жанр")));
            check("Россия".equals(fallback.rows.get("Страна")) && "8,1".equals(fallback.rows.get("Оценка")));
            check(fallback.cast.isEmpty() && fallback.similar.isEmpty());

            JSONArray seasons = new JSONArray("[{'number':2,'episodes':[{'episodeNumber':2,"
                    + "'nameRu':'Продолжение','releaseDate':'2025-02-02'}]},{'number':1,'episodes':["
                    + "{'number':1,'name':'Начало','airDate':'2025-01-01T20:30:00Z'},"
                    + "{'number':2,'airDate':'2027-01-01'}, {'number':0,'airDate':'2020-01-01'}]}]");
            List<Catalog.Item> episodes = Catalog.releasedEpisodes(seed, seasons, "2026-01-01");
            check(episodes.size() == 2 && episodes.get(0).id.equals("kp-1-s1e1")
                    && episodes.get(1).id.equals("kp-1-s2e2") && episodes.get(1).title.equals("Продолжение"));
            JSONObject index = FilmFacts.index(context);
            check(index.length() >= 20);
            for (String field : new String[]{"actors", "directors", "genres"}) {
                check(index.getJSONObject("kp-42664").getJSONArray(field).length() > 0);
            }
            return "Movie provider normalization, offline credits, episode sorting and release-date filtering passed";
        } catch (JSONException invalid) {
            throw new AssertionError(invalid);
        }
    }

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("Movie metadata assertion failed");
    }
}
