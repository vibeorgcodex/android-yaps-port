package org.vibeorg.yaps;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** The original iOS image-set keys and typography. Decoded images share a byte-bounded cache. */
public final class IosAssets {
    private static final String ROOT = "ios_visual/";
    private static final Set<String> ARTIST_PORTRAITS = new HashSet<>(Arrays.asList(
            "1041", "1049", "1069", "108420982", "1098", "1177", "1182", "1211", "1249",
            "1294", "1297", "1302", "1306", "134790", "1462230", "1559", "1676", "169",
            "1725", "181", "1868", "2016", "2021", "2465", "2873", "381", "399", "415",
            "4505880", "4628187", "5143097", "545", "569", "612", "642", "652",
            "73228892", "75055", "997"));
    private static final Set<String> FILM_ART = new HashSet<>(Arrays.asList(
            "42664", "46225", "42782", "77331", "8124", "89514", "279102", "43970", "679486", "645118",
            "775276", "683999", "326", "435", "448", "329", "2360", "381", "195334", "530",
            "474", "476", "522", "301", "81314", "324", "355", "328", "4374", "111543",
            "336", "2213", "346", "4871", "2950", "356", "349", "377", "345", "280172",
            "4541", "444", "586397", "12244", "12198", "399", "408410", "470553", "519", "627",
            "395", "371", "5167", "104938", "540", "5502", "3561", "469", "497", "403",
            "7121", "361", "389", "3498", "342", "412474", "358", "5012", "535341"));
    private static final Set<String> MOVIE_STILLS = new HashSet<>(Arrays.asList(
            "2000461", "253245", "258687", "404900", "409424", "447301", "464963", "502838",
            "589290", "915196"));
    private static final LruCache<String, Bitmap> BITMAPS = new LruCache<String, Bitmap>(20 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) {
            return bitmap.getAllocationByteCount();
        }
    };
    private static final Map<String, Typeface> FONTS = new HashMap<>();
    private static volatile Map<String, Entry> index;
    private static final Map<String, Entry> personalEntries = new java.util.concurrent.ConcurrentHashMap<>();

    private IosAssets() {}

    public static Drawable image(Context context, String key) {
        return image(context, key, 0);
    }

    /** Samples to the closest power-of-two scale that still covers the requested side. */
    public static Drawable image(Context context, String key, int maxPixels) {
        return image(context, key, maxPixels, 0);
    }

    /** When both dimensions are supplied, keep enough source pixels for CENTER_CROP on either axis. */
    static Drawable image(Context context, String key, int width, int height) {
        if (key == null || key.isEmpty()) return null;
        String local = key.startsWith("///personal/assets/") ? PersonalCatalog.path("asset:" + key) : "";
        if (local.isEmpty()) local = PublicBookShowcase.path(key);
        Entry entry = local.isEmpty() ? index(context).get(key)
                : personalEntries.computeIfAbsent(local, path -> new Entry(path, 0));
        if (entry == null) return null;
        int sample = width > 0 ? sampleSize(context, entry, width, height) : 1;
        String cacheKey = sample == 1 ? key : key + ":" + sample;
        Bitmap bitmap = BITMAPS.get(cacheKey);
        if (bitmap == null) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inDensity = entry.density;
            options.inScaled = false;
            options.inSampleSize = sample;
            try (InputStream buffer = StockArtwork.open(context, entry.assetPath())) {
                bitmap = BitmapFactory.decodeStream(buffer, null, options);
            } catch (IOException ignored) {
                return null;
            }
            if (bitmap == null) return null;
            if (entry.density > 0) bitmap.setDensity(Math.max(1, entry.density / sample));
            BITMAPS.put(cacheKey, bitmap);
        }
        return new BitmapDrawable(context.getResources(), bitmap);
    }

    public static boolean apply(ImageView view, String key) {
        Drawable image = image(view.getContext(), key);
        if (image == null) return false;
        view.setImageDrawable(image);
        return true;
    }

    static void transitionIcon(ImageView target, String key) {
        Drawable next = image(target.getContext(), key);
        if (next == null) return;
        Drawable previous = target.getDrawable();
        if (previous == null || !target.isShown() || !target.isLaidOut() || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
            target.setImageDrawable(next);
            return;
        }
        if (previous instanceof android.graphics.drawable.TransitionDrawable) {
            previous = ((android.graphics.drawable.TransitionDrawable) previous).getDrawable(1);
        }
        android.graphics.drawable.TransitionDrawable fade = new android.graphics.drawable.TransitionDrawable(new Drawable[]{previous, next});
        fade.setCrossFadeEnabled(true);
        target.setImageDrawable(fade);
        fade.startTransition(180);
    }

    /** Swift's YS Text Semibold resolves to the original 700-weight Bold file. */
    public static Typeface text(Context context, boolean bold) {
        return typeface(context, "ys_text_" + (bold ? "bold" : "medium"));
    }

    public static Typeface display(Context context, boolean bold) {
        return typeface(context, "ys_display_" + (bold ? "bold" : "medium"));
    }

    private static synchronized Typeface typeface(Context context, String name) {
        Typeface cached = FONTS.get(name);
        if (cached == null) {
            cached = Typeface.createFromAsset(context.getAssets(), ROOT + "fonts/" + name + ".ttf");
            FONTS.put(name, cached);
        }
        return cached;
    }

    private static int sampleSize(Context context, Entry entry, int width, int height) {
        if (entry.width == 0) {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream buffer = StockArtwork.open(context, entry.assetPath())) {
                BitmapFactory.decodeStream(buffer, null, bounds);
            } catch (IOException ignored) {
                return 1;
            }
            entry.height = bounds.outHeight;
            entry.width = bounds.outWidth;
        }
        int size = 1;
        if (height <= 0) {
            while (Math.max(entry.width, entry.height) / (2 * size) >= width) size *= 2;
        } else {
            while (entry.width / (2 * size) >= width && entry.height / (2 * size) >= height) size *= 2;
        }
        return size;
    }

    private static Map<String, Entry> index(Context context) {
        if (index != null) return index;
        synchronized (IosAssets.class) {
            if (index != null) return index;
            Map<String, Entry> loaded = new HashMap<>();
            readIndex(context, "index.tsv", loaded);
            readIndex(context, "reference.tsv", loaded);
            readIndex(context, "collection.tsv", loaded);
            readIndex(context, "home-albums.tsv", loaded);
            readIndex(context, "artist-waves.tsv", loaded);
            loaded.put("artistAquariumPortrait", new Entry("portraits/aquarium.png", 0));
            loaded.put("artistKanyeWestPortrait", new Entry("portraits/kanye-west.webp", 0));
            readIndex(context, "films.tsv", loaded);
            readIndex(context, "promo.tsv", loaded);
            readIndex(context, "open.tsv", loaded);
            readIndex(context, "poetry.tsv", loaded);
            index = Collections.unmodifiableMap(loaded);
            return index;
        }
    }

    private static void readIndex(Context context, String filename, Map<String, Entry> loaded) {
        try (InputStream stream = context.getAssets().open(ROOT + filename);
             BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parts = line.split("\t", 3);
                if (parts.length == 3) loaded.putIfAbsent(parts[0],
                        new Entry(parts[1], Integer.parseInt(parts[2])));
            }
        } catch (IOException ignored) {
            // Local artwork is optional for catalog entities with a remote URL.
        }
    }

    /** Original bundled cover or portrait corresponding to a stable catalog identity. */
    public static String artworkKey(Catalog.Item item) {
        if (item == null) return "";
        if (item.image.startsWith("asset:")) return item.image.substring(6);
        if ("station".equals(item.type)) {
            String station = WaveStation.artwork(item);
            if (!station.isEmpty()) return station;
        }
        if ("artist".equals(item.type) && ("dz-230".equals(item.id) || "Kanye West".equalsIgnoreCase(item.title)))
            return "artistKanyeWestPortrait";
        switch (item.id) {
            case "dz-4179081": return "artistAquariumPortrait";
            case "kp-447301": return "collectionInception";
            case "kp-5283168": return "collectionPerfectDays";
            case "kp-2000461": return "recentStill2000461";
            case "gb-JY5EDwAAQBAJ": return "collectionCrimePunishment1867";
            case "gb-6rbPEQAAQBAJ": return "collectionLittlePrinceEdition";
            case "gb-AMoTDgAAQBAJ": return "collectionLaPeste";
            case "gb-5UhmEQAAQBAJ": return "collectionAnnaKarenina";
            case "gb-E_xrEAAAQBAJ": return "collectionOrwell1984";
            case "gb-wuiaEAAAQBAJ": return "collectionMasterMargarita";
            case "gb-mAWwDQAAQBAJ": return "collectionSapiens";
            case "track-741235352": return "collectionDisorder";
            case "track-30910351":
            case "dz-2948621": return "collectionCoastal";
            case "track-672271572":
            case "dz-95104172": return "collectionEli";
            case "dz-6709163": return "collectionSingles8698";
            case "track-2302698185":
            case "dz-447073745": return "collectionBendingHectic";
            case "track-1021196862":
            case "dz-160648172": return "collectionLoveWillTearUsApart";
            case "track-138539981": return "collectionKarmaPolice";
            case "track-138546809":
            case "track-138546815":
            case "dz-14880659": return "collectionInRainbows";
            case "kp-4540126": return "promoHQMovie4540126";
            case "kp-589290": return "promoHQMovie589290";
            case "kp-258687": return "promoHQMovie258687";
            case "local-shelf-maid": return "shelfMovieMaid";
            case "local-shelf-project": return "shelfMovieProject";
            case "local-shelf-drama": return "shelfMovieDrama";
            case "local-shelf-dragons": return "shelfBookDragons";
            case "local-shelf-ninth": return "shelfBookNinth";
            case "local-shelf-atomic": return "shelfBookAtomic";
            case "local-shelf-fortuna":
            case "name-fortuna": return "shelfArtistFortuna";
            case "local-shelf-prince":
            case "name-prince": return "shelfArtistPrince";
            case "local-shelf-lutik":
            case "name-lutik": return "shelfArtistLutik";
            case "home-track-friends": return "shelfTrackFriends";
            case "home-track-snow": return "shelfTrackSnow";
            case "home-track-durka": return "shelfTrackDurka";
            case "space-fusion": return "vibeStationPopIndigo";
            case "dacha-shoegaze": return "vibeStationSentimentalCoral";
            case "tropical-dreampop": return "vibeStationSentimentalAquamarine";
            case "sad-hyperpop": return "vibeStationAltrockOrchid";
            case "siberian-postpunk": return "vibeStationAltrockSapphire";
            case "balkan-breakcore": return "vibeStationEstradaClover";
            case "baroque-house": return "vibeStationEstradaTangerine";
            case "dz-1261474": return "homeAlbum1261474";
            case "dz-230048": return "homeAlbum230048";
            case "dz-2795271": return "homeAlbum2795271";
            case "dz-420206277": return "homeAlbum420206277";
            case "dz-597350882": return "homeAlbum597350882";
            case "dz-6899610": return "homeAlbum6899610";
            case "dz-387192917": return "promoHQMichelCover";
            case "dz-645570461": return "promoHQZolotoCover";
            case "dz-164994822": return "promoHQCreamCover";
            case "track-942505":
            case "my-vibe-t942505": return "referenceHeavenOrLasVegas";
            case "dz-106054":
                if (item.type.equals("album")) return "referenceHeavenOrLasVegas";
                break;
            case "dz-101618":
            case "track-958109": return "HomeCaptureIsThisIt";
            case "dz-106308":
            case "track-944791": return "HomeCaptureMatador";
            case "dz-5294157": return "promoHQMichelArtist";
            case "dz-248738922": return "promoHQZolotoArtist";
            case "dz-5535442": return "promoHQCreamArtist";
            case "dz-57812002":
            case "artist-wave-57812002": return "promoHQDoraArtist";
            case "dz-8287582":
            case "artist-wave-8287582": return "promoHQAntohaArtist";
            case "dz-11052788":
            case "artist-wave-11052788": return "promoHQMonetochkaArtist";
            case "own-oldies": return "mockMyPlaylistOldies";
            case "own-fresh": return "mockMyPlaylistFresh";
            case "own-no-words": return "mockMyPlaylistNoWords";
            case "own-louder": return "mockMyPlaylistLouder";
            case "yura": return "collectionYura";
            case "fallen-angels": return "mockFallenAngelsStill";
            case "bullshit-jobs": return "mockChipBookCover";
            case "graeber-truth": return "mockBookGraeberTruth";
            case "zamirovskaya-things": return "mockBookZamirovskaya";
            case "fedorova-35-july": return "mockBookFedorova";
            default: break;
        }

        if (item.id.startsWith("kp-") && FILM_ART.contains(item.id.substring(3))) {
            return "filmArt" + item.id.substring(3);
        }
        if ("artist".equals(item.type) && item.id.startsWith("dz-")) {
            String id = item.id.substring(3);
            if (ARTIST_PORTRAITS.contains(id)) return "promoAlbumArtist" + id;
        }
        return "";
    }

    static String filmPosterKey(Context context, String id) {
        String key = id.startsWith("kp-") ? "filmArt" + id.substring(3) : "";
        return index(context).containsKey(key) ? key : "";
    }

    /** Horizontal stills are distinct from normal movie posters. */
    public static String recentArtworkKey(Catalog.Item item) {
        if (item == null) return "";
        if ("yura".equals(item.id)) return "mockVideoStill";
        if (item.id.startsWith("kp-")) {
            String id = item.id.substring(3);
            if (MOVIE_STILLS.contains(id)) return "recentStill" + id;
        }
        return artworkKey(item);
    }

    private static final class Entry {
        final String path;
        final int density;
        volatile int width;
        int height;

        String assetPath() { return path.startsWith("personal/assets/") || path.startsWith("public_books/covers/") ? path : ROOT + path; }

        Entry(String path, int density) {
            this.path = path;
            this.density = density;
        }
    }
}
