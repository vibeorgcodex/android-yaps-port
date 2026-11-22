package org.vibeorg.yaps;

import android.content.Context;
import org.json.JSONObject;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class PersonalFilmChecks {
    static void run(Context context, Catalog catalogue) throws Exception {
        JSONObject facts = FilmFacts.index(context);
        Catalog.Item seed = KinopoiskFilms.find("kp-326", catalogue.local(), facts);
        Catalog.Item sameDirector = KinopoiskFilms.find("kp-435", catalogue.local(), facts);
        if (seed == null || sameDirector == null) throw new AssertionError("Missing Darabont credits");
        Map<String, Integer> ratings = new HashMap<>();
        ratings.put("kp-326", 10);
        Catalog.Shelf actual = KinopoiskFilms.rank(Collections.singletonList(seed), ratings, catalogue.local(), facts);
        if (!actual.title.contains(seed.title) || actual.ranked || actual.items.isEmpty()
                || actual.items.stream().noneMatch(film -> KinopoiskFilms.id(film).equals("kp-435")))
            throw new AssertionError("A real highly rated title must surface another Darabont film");
        List<Catalog.Item> imported = Arrays.asList(seed, sameDirector);
        ratings.put("kp-435", 1);
        for (Catalog.Item film : KinopoiskFilms.rank(imported, ratings, catalogue.local(), facts).items)
            if (imported.stream().anyMatch(in -> in.key().equals(film.key())))
                throw new AssertionError("Already imported films must not be recommended back");
        ratings.put("kp-326", 2);
        if (!KinopoiskFilms.rank(imported, ratings, catalogue.local(), facts).items.isEmpty())
            throw new AssertionError("Poor ratings must not seed a positive recommendation");
        if (!KinopoiskFilms.rank(Collections.emptyList(), ratings, catalogue.local(), facts).items.isEmpty())
            throw new AssertionError("Empty profiles must have no personal shelf");
    }
    private PersonalFilmChecks() {}
}
