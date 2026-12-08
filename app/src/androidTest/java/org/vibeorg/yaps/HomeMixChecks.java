package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Regression cases for an unmasked artist, full-screen film glow and drifting music bylines. */
final class HomeMixChecks {
    static String run(Instrumentation runner, Supplier<MainActivity> activity) {
        MainActivity host = onUi(runner, activity);
        String geometry = checkGlows(host);
        Catalog catalog = new Catalog(host);
        Catalog.Item track;
        try {
            JSONObject artist = new JSONObject().put("id", 399).put("name", "Radiohead")
                    .put("picture_medium", "https://example.org/radiohead.jpg");
            JSONObject row = new JSONObject().put("id", 100).put("title", "A long song title that must ellipsize in one line")
                    .put("artist", artist).put("album", new JSONObject().put("id", 14880659));
            Catalog.Item parsed = Catalog.music(row, "track", null);
            track = Catalog.Item.fromJson(parsed.withMedia("asset:///example").toJson());
            if (!track.relatedId.equals("14880659") || !track.artistId.equals("399")
                    || !track.artistImage.equals("https://example.org/radiohead.jpg")) {
                throw new AssertionError("Album, artist and portrait not preserved independently");
            }
        } catch (org.json.JSONException e) { throw new AssertionError(e); }
        Catalog.Item unknown = new Catalog.Item("open-unknown", "track", "Запись", "Неизвестный Исполнитель", "", "", "", "");
        onUi(runner, () -> {
            for (int width : new int[]{138, 205, 238, 272}) {
                checkCaption(host, track, catalog.local(), width, true);
                checkCaption(host, unknown, catalog.local(), width, false);
            }
            return null;
        });
        String gestures = HomeScrollChecks.run(runner, host);
        String artwork = checkArtworkContinuity(runner, host);
        checkBookAndFilm(runner, host, catalog.local());
        findStation(runner, host);
        onUi(runner, () -> { checkRadialShadow(host.findViewById(R.id.promo_center_art)); return null; });
        if (onUi(runner, host::chromeMusicPlaying)) {
            onUi(runner, () -> { host.toggleChromePlayer(); return null; });
            await(() -> onUi(runner, () -> !host.chromeMusicPlaying()), "Initial player did not pause");
        }
        onUi(runner, () -> host.findViewById(R.id.promo_center_art).performClick());
        await(() -> onUi(runner, host::chromeMusicPlaying), "Tapping the station artwork did not start playback");
        Catalog.Item started = onUi(runner, host::chromeMusic);
        if (onUi(runner, () -> host.findViewById(R.id.promo_station_play) != null))
            throw new AssertionError("Playback inserted a separate button on the mix card");
        onUi(runner, () -> host.findViewById(R.id.promo_center_art).performClick());
        await(() -> onUi(runner, () -> !host.chromeMusicPlaying()), "Tapping the station artwork did not pause it");
        checkDismissAfterTabSwitch(runner, host);
        String demoAlbum = checkCleanDemo(runner, activity, host, catalog.local());
        return "Clean demo album with portrait and artist navigation: «" + demoAlbum + "»; " + geometry + "; "
                + gestures + "; " + artwork + "; dismissal survived switching tabs; 8 aligned bylines at 138–272 dp;"
                + " station artwork started and paused «" + started.title + "»";
    }

    private static String checkArtworkContinuity(Instrumentation runner, MainActivity host) {
        View pager = onUi(runner, () -> host.findViewById(R.id.promo_pager));
        int frames = 0;
        for (int direction : new int[]{1, 1, -1, -1, -1, 1}) {
            View incoming = onUi(runner, () -> neighbour(host, direction));
            if (incoming == null) throw new AssertionError("Neighbour card missing");
            ImageView cover = onUi(runner, () -> image(incoming));
            if (cover == null) throw new AssertionError("Neighbour art view missing");
            String title = String.valueOf(incoming.getContentDescription());
            View shadow = onUi(runner, () -> precedingShadow(incoming));
            boolean startsLoaded = onUi(runner, () -> cover.getDrawable() != null);
            int[] counts = new int[2];
            ViewTreeObserver.OnPreDrawListener sample = () -> {
                counts[0]++;
                if (!incoming.isAttachedToWindow() || incoming.getAlpha() < .99f
                        || startsLoaded && cover.getDrawable() == null
                        || shadow != null && !shadowTracks(shadow, incoming)) counts[1]++;
                return true;
            };
            onUi(runner, () -> {
                pager.getViewTreeObserver().addOnPreDrawListener(sample);
                return pager.performAccessibilityAction(direction > 0 ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null);
            });
            try {
                await(() -> onUi(runner, () -> title.equals(selectedTitle(host))), "Neighbour did not become centered");
                frames += onUi(runner, () -> {
                    if (host.findViewById(R.id.promo_center_art) != incoming || image(incoming) != cover
                            || !incoming.isAttachedToWindow() || startsLoaded && cover.getDrawable() == null
                            || counts[1] != 0) {
                        throw new AssertionError("Advancing replaced or blanked the incoming artwork: " + title);
                    }
                    return counts[0];
                });
            } finally {
                onUi(runner, () -> { pager.getViewTreeObserver().removeOnPreDrawListener(sample); return null; });
            }
        }
        if (frames < 6) throw new AssertionError("The Mix handoffs did not produce enough drawn frames");
        return "Six forward/reverse handoffs reused their cover in " + frames + " sampled frames with no blank or detach";
    }

    private static void checkBookAndFilm(Instrumentation runner, MainActivity host, List<Catalog.Item> catalog) {
        boolean book = false, film = false;
        for (int i = 0; i < 30; i++) {
            int type = onUi(runner, () -> {
                ViewGroup card = host.findViewById(R.id.promo_center_art);
                if (card.getChildAt(0) instanceof BookFigure) {
                    checkRadialShadow(card);
                    return 1;
                }
                for (Catalog.Item item : catalog) {
                    if (item.isCinema() && selectedTitle(host).equals("Открыть рекомендацию: " + item.title)) {
                        if (precedingShadow(card) != null) throw new AssertionError("Film received a music/book shadow");
                        return 2;
                    }
                }
                return 0;
            });
            book |= type == 1;
            film |= type == 2;
            if (book && film) return;
            advance(runner, host);
        }
        throw new AssertionError("Mix fixture is missing a book or film for the shadow comparison");
    }

    private static View precedingShadow(View card) {
        ViewGroup group = (ViewGroup) card.getParent();
        View previous = group.getChildAt(group.indexOfChild(card) - 1);
        if (previous == null || !(previous.getBackground() instanceof GradientDrawable)) return null;
        GradientDrawable fill = (GradientDrawable) previous.getBackground();
        return fill.getGradientType() == GradientDrawable.RADIAL_GRADIENT ? previous : null;
    }

    private static boolean shadowTracks(View shadow, View card) {
        return shadow.isAttachedToWindow() && shadow.getZ() < card.getZ()
                && shadow.getAlpha() == card.getAlpha() && shadow.getTranslationX() == card.getTranslationX()
                && shadow.getTranslationY() == card.getTranslationY() && shadow.getRotation() == card.getRotation()
                && shadow.getScaleX() == card.getScaleX() && shadow.getRotationY() == card.getRotationY();
    }

    private static void checkRadialShadow(View card) {
        View shadow = precedingShadow(card);
        if (shadow == null || !shadowTracks(shadow, card)) throw new AssertionError("Missing Mix cover shadow");
        int size = shadow.getWidth(), r = size / 2;
        if (size != shadow.getHeight() || shadow.getTop() + size <= card.getBottom())
            throw new AssertionError("Shadow must be circular and extend beyond the artwork");
        Bitmap raster = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        shadow.draw(new Canvas(raster));
        int middle = alpha(raster, r, r), half = alpha(raster, r / 2, r), edge = alpha(raster, 0, r);
        if (middle <= half || half <= edge || edge > 2 || Math.abs(half - alpha(raster, r, r / 2)) > 2)
            throw new AssertionError("Shadow must fade equally to transparency on both axes");
    }

    private static View neighbour(MainActivity host, int direction) {
        View center = host.findViewById(R.id.promo_center_art);
        ViewGroup layer = (ViewGroup) center.getParent();
        View nearest = null;
        float distance = Float.POSITIVE_INFINITY;
        for (int i = 0; i < layer.getChildCount(); i++) {
            View v = layer.getChildAt(i);
            float offset = direction * v.getTranslationX();
            if (v.getContentDescription() != null && offset > 0 && offset < distance) {
                distance = offset;
                nearest = v;
            }
        }
        return nearest;
    }

    private static ImageView image(View view) {
        if (view instanceof ImageView) return (ImageView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                ImageView image = image(group.getChildAt(i));
                if (image != null) return image;
            }
        }
        return null;
    }

    private static void checkDismissAfterTabSwitch(Instrumentation runner, MainActivity host) {
        String dismissed = onUi(runner, () -> {
            View pager = host.findViewById(R.id.promo_pager);
            String title = selectedTitle(host);
            java.util.ArrayList<View> controls = new java.util.ArrayList<>();
            pager.findViewsWithText(controls, "Не рекомендовать", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            if (controls.isEmpty() || !controls.get(0).performClick()) throw new AssertionError("Dismissal control missing");
            host.showTab(1);
            host.showTab(0);
            return title;
        });
        await(() -> onUi(runner, () -> !dismissed.equals(selectedTitle(host))), "Dismissed card returned after switching tabs");
    }

    private static String checkCleanDemo(Instrumentation runner, Supplier<MainActivity> activity,
                                         MainActivity normal, List<Catalog.Item> catalog) {
        onUi(runner, () -> { normal.setDemoMode(true); return null; });
        await(() -> onUi(runner, () -> activity.get() != null && activity.get() != normal
                && activity.get().isDemoMode() && activity.get().findViewById(R.id.promo_center_art) != null),
                "Clean Home did not appear");
        MainActivity demo = onUi(runner, activity);
        try {
            if (onUi(runner, () -> demo.findViewById(R.id.recent_row) != null)) throw new AssertionError("Demo had a preexisting history");
            String name = null;
            for (int i = 0; i < 8 && name == null; i++) {
                name = onUi(runner, () -> {
                    String title = selectedTitle(demo);
                    for (Catalog.Item album : catalog) {
                        if (album.type.equals("album") && title.equals("Открыть рекомендацию: " + album.title)) return album.title;
                    }
                    return null;
                });
                if (name == null) advance(runner, demo);
            }
            if (name == null) throw new AssertionError("Clean Home offered no catalog album");
            String albumTitle = name;
            HomeMusicCaption caption = onUi(runner, () -> {
                checkRadialShadow(demo.findViewById(R.id.promo_center_art));
                ImageView portrait = demo.findViewById(R.id.promo_album_artist);
                if (portrait == null || !portrait.isShown() || portrait.getDrawable() == null)
                    throw new AssertionError("Actual demo album has no portrait: " + albumTitle);
                return (HomeMusicCaption) portrait.getParent().getParent();
            });
            onUi(runner, () -> {
                ViewGroup labels = (ViewGroup) caption.getChildAt(1);
                TextView title = (TextView) labels.getChildAt(0), byline = (TextView) labels.getChildAt(1);
                if (!title.getText().toString().equals(albumTitle) || title.getLeft() != byline.getLeft()
                        || title.getLineCount() != 1 || byline.getLineCount() != 1 || !caption.performClick())
                    throw new AssertionError("Album caption did not open its artist");
                return null;
            });
            await(() -> onUi(runner, () -> {
                ViewGroup container = demo.findViewById(R.id.main_content);
                if (container == null || container.getChildCount() == 0) return false;
                Object route = container.getChildAt(0).getTag();
                return route instanceof Catalog.Item && "artist".equals(((Catalog.Item) route).type);
            }), "Real portrait tap did not open an artist route");
            return albumTitle;
        } finally {
            onUi(runner, () -> { demo.setDemoMode(false); return null; });
            await(() -> onUi(runner, () -> activity.get() != null && activity.get() != demo && !activity.get().isDemoMode()
                    && activity.get().findViewById(R.id.promo_center_art) != null), "Normal profile did not return");
        }
    }

    private static String checkGlows(MainActivity host) {
        Drawable solid = new ColorDrawable(Color.WHITE);
        Bitmap circle = HomePromoGlow.render(solid, 240, 240, 120, 1);
        Bitmap square = HomePromoGlow.render(solid, 240, 240, 0, 1);
        int c = circle.getWidth() / 2;
        int roundCorner = alpha(circle,c + 25,c + 25), squareCorner = alpha(square,c + 25,c + 25);
        // (24,18) and (30,0) lie at the same 30-pixel radius.
        int axis = alpha(circle,c + 30,c), diagonal = alpha(circle,c + 24,c + 18);
        if (squareCorner - roundCorner < 35 || Math.abs(axis - diagonal) > 12) {
            throw new AssertionError("Glow doesn't follow a circle: corners=" + roundCorner + "/" + squareCorner + ", radial=" + axis + "/" + diagonal);
        }
        int maxEdge = 0;
        for (int y = 0; y < circle.getHeight(); y++) maxEdge = Math.max(maxEdge, alpha(circle,0,y));
        if (maxEdge > 2) throw new AssertionError("Glow has a visible cut edge: " + maxEdge);
        circle.recycle(); square.recycle();
        Catalog.Item shurik = new Catalog.Item("kp-42782", "movie", "Операция «Ы»", "", "", "", "", "");
        Drawable source = IosAssets.image(host, IosAssets.artworkKey(shurik), 128);
        if (source == null) throw new AssertionError("Missing offline film poster");
        int maxViewportEdge = 0;
        for (int viewport : new int[]{320,375,402,540,800}) {
            float width = (float) HomePolicy.mediaWidth(true, viewport), scale = (float) HomePolicy.viewportScale(viewport);
            Bitmap glow = HomePromoGlow.render(source,width,width * 1.5f,18,scale);
            float canvasWidth = width + 2 * HomePromoGlow.PADDING * scale;
            if (viewport < canvasWidth) {
                int x = Math.round((canvasWidth - viewport) / 2 / canvasWidth * glow.getWidth());
                for (int y = 0; y < glow.getHeight(); y++) {
                    maxViewportEdge = Math.max(maxViewportEdge, Math.max(alpha(glow,x,y),alpha(glow,glow.getWidth()-1-x,y)));
                }
            }
            glow.recycle();
        }
        if (maxViewportEdge > 25) throw new AssertionError("Shurik glow fills screen edge: " + maxViewportEdge);
        return "Artist/rectangle corner alpha " + roundCorner + "/" + squareCorner + ", radial samples " + axis + "/" + diagonal
                + ", maximum film glow alpha at viewport edge on 5 sizes=" + maxViewportEdge + "/255 before 50% layer opacity";
    }

    private static int alpha(Bitmap bmp, int x, int y) { return Color.alpha(bmp.getPixel(x,y)); }

    private static void checkCaption(MainActivity host, Catalog.Item item, List<Catalog.Item> catalog, int dp, boolean portrait) {
        HomeMusicCaption caption = new HomeMusicCaption(host,item,catalog,unused -> {});
        caption.measure(View.MeasureSpec.makeMeasureSpec(host.dp(dp), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        caption.layout(0,0,caption.getMeasuredWidth(),caption.getMeasuredHeight());
        ViewGroup avatar = (ViewGroup) caption.getChildAt(0), lines = (ViewGroup) caption.getChildAt(1);
        TextView title = (TextView) lines.getChildAt(0), byline = (TextView) lines.getChildAt(1);
        int lead = lines.getLeft();
        if (avatar.getLeft() != 0 || avatar.getWidth() != host.dp(40) || lead != host.dp(40) + host.dp(8)
                || title.getLeft() != byline.getLeft() || lead + title.getRight() > caption.getWidth() - host.dp(8)
                || title.getLineCount() != 1 || byline.getLineCount() != 1 || byline.getTop() <= title.getTop()) {
            throw new AssertionError("Music caption does not fit at " + dp + " dp");
        }
        ImageView image = avatar.findViewById(R.id.promo_album_artist);
        if ((image.getDrawable() != null) != portrait) throw new AssertionError("Artist identity mismatch: " + item.subtitle);
        if (!portrait && !"НИ".contentEquals(((TextView) avatar.getChildAt(0)).getText())) throw new AssertionError("Missing initials");
    }

    private static void findStation(Instrumentation runner, MainActivity host) {
        for (int n = 0; n < 30; n++) {
            if (onUi(runner, () -> {
                if (host.findViewById(R.id.promo_station_play) != null) throw new AssertionError("Extra station play button in Home");
                java.util.ArrayList<View> captions = new java.util.ArrayList<>();
                host.findViewById(R.id.promo_pager).findViewsWithText(captions, "Моя волна", View.FIND_VIEWS_WITH_TEXT);
                for (View view : captions) if (view instanceof TextView
                        && ((TextView) view).getText().toString().startsWith("Моя волна")) return true;
                return false;
            })) return;
            advance(runner, host);
        }
        throw new AssertionError("No station in the home mix");
    }

    private static void advance(Instrumentation runner, MainActivity host) {
        View pager = onUi(runner, () -> host.findViewById(R.id.promo_pager));
        String previous = onUi(runner, () -> selectedTitle(host));
        onUi(runner, () -> pager.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
        await(() -> onUi(runner, () -> !previous.equals(selectedTitle(host))), "Mix did not advance");
    }

    private static String selectedTitle(MainActivity host) { return String.valueOf(host.findViewById(R.id.promo_center_art).getContentDescription()); }

    private static <T> T onUi(Instrumentation runner, Supplier<T> supplier) {
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        runner.runOnMainSync(() -> {try { value.set(supplier.get()); } catch (Throwable failure) { error.set(failure); }});
        if (error.get()!=null) throw new AssertionError(error.get());
        return value.get();
    }

    private static void await(Supplier<Boolean> state, String error) {
        long deadline = SystemClock.uptimeMillis() + 18000;
        while (SystemClock.uptimeMillis()<deadline) {
            if (state.get()) return;
            SystemClock.sleep(50);
        }
        throw new AssertionError(error);
    }
    private HomeMixChecks() {}
}
