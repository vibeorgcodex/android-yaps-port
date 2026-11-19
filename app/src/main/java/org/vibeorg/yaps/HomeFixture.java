package org.vibeorg.yaps;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.LruCache;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Content identities from the supplied iOS Home recordings. Playback/history changes are user-owned. */
final class HomeFixture {
    static final String CREAM_SODA = "artist-wave-5535442";
    static final String ZOLOTO = "artist-wave-248738922";
    static final String AM = "dz-6899610";
    static final String PROJECT = "local-shelf-project";
    private static final String ROOT = "home_reference/";

    private static final Catalog.Item CREAM = station(5535442, "Cream Soda");
    private static final Catalog.Item ZOLOTO_WAVE = station(248738922, "ZOLOTO");
    private static final Catalog.Item STROKES = album(101618, "Is This It", "The Strokes", "700f0375d5ac8570f16a2c7eb128303f", 283);
    private static final Catalog.Item MATADOR = album(106308, "Matador At Fifteen", "Interpol", "6f32e755ee7d0534451309d4ea837c7f", 1652);
    private static final Catalog.Item ARCTIC = album(6899610, "AM", "Arctic Monkeys", "64e54e307bd5e2bdb27ffeb662fd910d", 1182);
    private static final Catalog.Item BOSNIAN = album(95104172, "Bosnian Rainbows", "Bosnian Rainbows", "718fe9a868eea0fb378c1ffe9163a176", 4628187);
    private static final Catalog.Item SINGLES = album(6709163, "The Singles 86-98", "Depeche Mode", "e73716d037ee24f1331a8c0332526590", 545);
    private static final LruCache<String, Bitmap> BITMAPS = new LruCache<String, Bitmap>(6 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) {
            return bitmap.getAllocationByteCount();
        }
    };

    private HomeFixture() {}

    static List<Catalog.Item> recent(Catalog catalog) {
        List<Catalog.Item> items = catalog.local();
        Catalog.Item project = byId(items, PROJECT);
        if (project != null) {
            try {
                project = Catalog.Item.fromJson(project.toJson()
                        .put("duration", 7080)
                        .put("media", "asset:///media/ios/movie-short.mp4"));
            } catch (JSONException error) {
                throw new IllegalStateException("Unable to seed Recent movie", error);
            }
        }
        List<Catalog.Item> captured = Arrays.asList(byId(items, "sad-hyperpop"), project,
                BOSNIAN, ZOLOTO_WAVE, SINGLES, byId(items, "siberian-postpunk"));
        LinkedHashMap<String, Catalog.Item> ordered = new LinkedHashMap<>();
        append(ordered, captured);
        append(ordered, catalog.initialRecents());
        return new ArrayList<>(ordered.values());
    }

    static ArrayList<Catalog.Item> mix(Collection<Catalog.Item> base, List<Catalog.Item> items) {
        LinkedHashMap<String, Catalog.Item> ordered = new LinkedHashMap<>();
        append(ordered, Arrays.asList(CREAM, STROKES, MATADOR, byId(items, "local-shelf-maid")));
        append(ordered, base);
        ordered.remove(ARCTIC.key());
        ArrayList<Catalog.Item> deck = new ArrayList<>(ordered.values());
        if (deck.size() > 29) deck.subList(29, deck.size()).clear();
        deck.add(ARCTIC);
        return deck;
    }

    private static void append(Map<String, Catalog.Item> ordered, Collection<Catalog.Item> items) {
        for (Catalog.Item item : items) {
            if (item != null) ordered.putIfAbsent(item.key(), item);
        }
    }

    private static Catalog.Item byId(List<Catalog.Item> items, String id) {
        for (Catalog.Item item : items) {
            if (id.equals(item.id)) return item;
        }
        return null;
    }

    private static Catalog.Item station(int id, String name) {
        return referenceItem(new Catalog.Item("artist-wave-" + id, "station", name,
                "Моя волна в стиле", "", "", "", ""), id);
    }

    private static Catalog.Item album(int id, String title, String artist, String cover, int artistId) {
        return referenceItem(new Catalog.Item("dz-" + id, "album", title, artist, "",
                "https://cdn-images.dzcdn.net/images/cover/" + cover + "/500x500-000000-80-0-0.jpg",
                "", "https://www.deezer.com/album/" + id), artistId);
    }

    private static Catalog.Item referenceItem(Catalog.Item item, int relatedId) {
        try {
            JSONObject row = item.toJson().put("relatedId", Integer.toString(relatedId));
            return Catalog.Item.fromJson(row);
        } catch (JSONException error) {
            throw new IllegalStateException("Unable to construct " + item.id, error);
        }
    }

    static Drawable recentArtwork(Context context, Catalog.Item item) {
        switch (item.id) {
            case PROJECT: return readImage(context, "project-still.png");
            case "dz-95104172": return readImage(context, "bosnian-rainbows.png");
            case "dz-6709163": return readImage(context, "the-singles.png");
            default: return waveArtwork(context, item);
        }
    }

    static Drawable waveArtwork(Context context, Catalog.Item item) {
        String prefix = "artist-wave-";
        if (!item.id.startsWith(prefix)) return null;
        String digits = item.id.substring(prefix.length());
        if (!digits.matches("[0-9]+")) return null;
        return readImage(context, "wave-" + digits + ".png");
    }

    static Drawable amFallback(Context context) {
        return readImage(context, "am-side.png");
    }

    private static Drawable readImage(Context context, String name) {
        Bitmap bitmap = BITMAPS.get(name);
        if (bitmap == null) {
            try (InputStream file = context.getAssets().open(ROOT + name)) {
                bitmap = BitmapFactory.decodeStream(file);
            } catch (IOException error) {
                return null;
            }
            if (bitmap == null) return null;
            BITMAPS.put(name, bitmap);
        }
        return new BitmapDrawable(context.getResources(), bitmap);
    }
}
