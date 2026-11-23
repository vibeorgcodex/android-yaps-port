package org.vibeorg.yaps;

import android.content.Context;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Kinopoisk supplies independent hero art and transparent lettering. The APK includes a small offline selection. */
final class CinemaPromoArtwork {
    final String scene, logo, lead;
    private static Map<String, CinemaPromoArtwork> bundled;

    private CinemaPromoArtwork(String scene, String logo, String lead) {
        this.scene = scene;
        this.logo = logo;
        this.lead = lead;
    }

    private static synchronized CinemaPromoArtwork stored(Context context, Catalog.Item film) {
        if (bundled == null) {
            bundled = new HashMap<>();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    context.getAssets().open("cinema-promo.tsv"), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String[] fields = line.split("\t", 4);
                    if (fields.length == 4) bundled.put(fields[0], new CinemaPromoArtwork(fields[1], fields[2], fields[3]));
                }
            } catch (IOException missing) {
                // The service can supply all three fields itself.
            }
        }
        return bundled.get(film.id);
    }

    static boolean hasArtwork(Context context, Catalog.Item film, boolean online) {
        return stored(context, film) != null || online && !film.cinemaLogo.isEmpty() && !film.cinemaBackdrop.isEmpty();
    }

    static CinemaPromoArtwork fromPersonal(Catalog.Item film) {
        String scene = PersonalCatalog.path(film.cinemaBackdrop).isEmpty() ? film.image : film.cinemaBackdrop;
        if (PersonalCatalog.path(scene).isEmpty()) return null;
        String logo = PersonalCatalog.path(film.cinemaLogo).isEmpty() ? "" : film.cinemaLogo.substring("asset:".length());
        return new CinemaPromoArtwork(scene.substring("asset:".length()), logo, film.description.trim());
    }

    static CinemaPromoArtwork forFilm(Context context, Catalog.Item film) {
        CinemaPromoArtwork stored = stored(context, film);
        String scene = stored != null ? stored.scene
                : film.cinemaBackdrop.isEmpty() ? IosAssets.recentArtworkKey(film) : film.cinemaBackdrop;
        String logo = stored != null ? stored.logo : film.cinemaLogo;
        String lead = film.description.trim();
        if (lead.codePoints().noneMatch(Character::isLetter)) lead = "";
        if (stored != null && (lead.isEmpty() || film.cinemaLogo.isEmpty())) lead = stored.lead;
        return new CinemaPromoArtwork(scene, logo, lead);
    }
}
