package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.vibeorg.yaps.PersonalCatalogChecks.ui;
import static org.vibeorg.yaps.PersonalCatalogChecks.waitUntil;

/** Compares center-page artwork to separately decoded bytes from the actual account pack. */
final class PersonalPromoChecks {
    static void inspect(Instrumentation runner, MainActivity host, List<Catalog.Shelf> rows, int tab, boolean audio) {
        if (tab != 2 && tab != 3) return;
        boolean cinema = tab == 2;
        assertSourceArtwork(host, rows, cinema ? "cinema" : audio ? "audiobooks" : "books");
        Set<String> seen = new HashSet<>();
        List<Catalog.Item> featured = new ArrayList<>();
        for (Catalog.Shelf row : rows) for (Catalog.Item item : row.items) {
            boolean eligible = cinema ? ("movie".equals(item.type) || "series".equals(item.type) || "video".equals(item.type)
                    || "ott-title".equals(item.type) || "episode".equals(item.type)) : (audio ? "audiobook" : "book").equals(item.type);
            if (eligible && !PersonalCatalog.path(scene(item, cinema)).isEmpty() && seen.add(item.key())) featured.add(item);
        }
        int carousel = cinema ? R.id.service_cinema_promo : R.id.service_books_promo;
        if (featured.isEmpty()) {
            if (!ui(runner, () -> host.findViewById(carousel) != null)) throw new AssertionError("The shared layout must retain a promo with partial data");
            return;
        }
        int cover = cinema ? R.id.service_movie_cover : R.id.service_book_cover;
        Catalog.Item first = featured.get(0);
        checkPage(runner, host, carousel, cover, first, cinema);
        if (cinema && featured.size() > 1) {
            runner.runOnMainSync(() -> ((ServiceSwipeStrip)host.findViewById(carousel)).step(1));
            checkPage(runner, host, carousel, cover, featured.get(1), true);
            runner.runOnMainSync(() -> ((ServiceSwipeStrip)host.findViewById(carousel)).step(-1));
            checkPage(runner, host, carousel, cover, first, true);
        }
    }

    private static void assertSourceArtwork(MainActivity host, List<Catalog.Shelf> rows, String name) {
        try (BufferedReader file = new BufferedReader(new InputStreamReader(
                host.getAssets().open("personal/catalog.json"), StandardCharsets.UTF_8))) {
            StringBuilder bytes = new StringBuilder();
            String line;
            while ((line = file.readLine()) != null) bytes.append(line);
            JSONArray shelves = new JSONObject(bytes.toString()).getJSONObject("shelves").getJSONArray(name);
            if (shelves.length() != rows.size()) throw new AssertionError("Normalized source shelf count");
            for (int i=0; i<rows.size(); i++) {
                List<Catalog.Item> items = rows.get(i).items;
                JSONArray original = shelves.getJSONObject(i).getJSONArray("items");
                if (original.length() != items.size()) throw new AssertionError("Normalized source shelf items");
                for (int j=0; j<items.size(); j++) {
                    JSONObject source = original.getJSONObject(j);
                    Catalog.Item item = items.get(j);
                    if (!source.getString("id").equals(item.id) || !source.optString("image").equals(item.image)
                            || !source.optString("cinemaLogo").equals(item.cinemaLogo)
                            || !source.optString("cinemaBackdrop").equals(item.cinemaBackdrop)) {
                        throw new AssertionError("Catalog dropped verified personal artwork before binding");
                    }
                }
            }
        } catch (Exception e) { throw new AssertionError("Could not compare raw personal promo artwork", e); }
    }

    private static String scene(Catalog.Item item, boolean cinema) {
        return cinema && !item.cinemaBackdrop.isEmpty() ? item.cinemaBackdrop : item.image;
    }

    private static void checkPage(Instrumentation runner, MainActivity host, int carousel, int cover, Catalog.Item item, boolean cinema) {
        Bitmap expected = decode(host, scene(item, cinema));
        Bitmap logo = cinema && !item.cinemaLogo.isEmpty() ? decode(host, item.cinemaLogo) : null;
        try {
            waitUntil(() -> ui(runner, () -> {
                View strip = host.findViewById(carousel);
                View center = strip == null ? null : strip.findViewById(cover);
                if (center == null || !center.getGlobalVisibleRect(new Rect()) || !contains(center, expected)) return false;
                View card = cinema ? (View) center.getParent() : center;
                if (!item.title.contentEquals(card.getContentDescription())) return false;
                if (logo != null && !contains(card, logo)) return false;
                return !cinema || hasAction(card, host.isPlayable(item) ? "Смотреть" : "Подробнее");
            }), "The centered personal promo should show its exact image, title, logo and available action");
        } finally {
            expected.recycle();
            if (logo != null) logo.recycle();
        }
    }

    private static Bitmap decode(MainActivity host, String url) {
        try (InputStream stream = host.getAssets().open(PersonalCatalog.path(url))) {
            Bitmap bitmap = BitmapFactory.decodeStream(stream);
            if (bitmap == null) throw new AssertionError("Undecodable synthetic personal hero image");
            return bitmap;
        } catch (IOException e) { throw new AssertionError(e); }
    }

    private static boolean contains(View view, Bitmap expected) {
        if (view instanceof ImageView && ((ImageView)view).getDrawable() instanceof BitmapDrawable) {
            Bitmap bitmap = ((BitmapDrawable)((ImageView)view).getDrawable()).getBitmap();
            if (bitmap.sameAs(expected)) return true;
            if (Math.abs(bitmap.getWidth() / (double)bitmap.getHeight() - expected.getWidth() / (double)expected.getHeight()) < .025) {
                int error = 0;
                for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
                    int a = expected.getPixel(expected.getWidth() * (2*x+1) / 32, expected.getHeight() * (2*y+1) / 32);
                    int b = bitmap.getPixel(bitmap.getWidth() * (2*x+1) / 32, bitmap.getHeight() * (2*y+1) / 32);
                    error += Math.abs(Color.red(a)-Color.red(b)) + Math.abs(Color.green(a)-Color.green(b))
                            + Math.abs(Color.blue(a)-Color.blue(b)) + Math.abs(Color.alpha(a)-Color.alpha(b));
                }
                if (error < 256 * 4 * 6) return true;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup children = (ViewGroup)view;
            for (int i=0; i<children.getChildCount(); i++) if (contains(children.getChildAt(i), expected)) return true;
        }
        return false;
    }

    private static boolean hasAction(View view, String label) {
        if (view.isClickable() && label.contentEquals(view.getContentDescription())) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i=0; i<group.getChildCount(); i++) if (hasAction(group.getChildAt(i), label)) return true;
        }
        return false;
    }

    private PersonalPromoChecks() {}
}
