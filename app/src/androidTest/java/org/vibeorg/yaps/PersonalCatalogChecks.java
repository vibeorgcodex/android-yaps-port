package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.drawable.BitmapDrawable;
import android.media.MediaMetadataRetriever;
import android.content.res.AssetFileDescriptor;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;
import org.json.JSONException;
import org.json.JSONObject;

/** Offline checks for the UID-specific build using only the intentionally generated QA export. */
final class PersonalCatalogChecks {
    static String run(Instrumentation runner, MainActivity host) {
        Catalog catalog = new Catalog(host);
        check(host.usesPersonalCatalog() && host.isPersonalMode(), "UID-specific pack loaded");
        check(catalog.initialRecents().size() == catalog.personal.storefront.recent.size()
                && catalog.initialCollection().size() == catalog.personal.storefront.items(PersonalStorefront.Section.FAVORITES).size(),
                "personal defaults come only from this account's storefront");
        try {
            JSONObject empty = new JSONObject("{\"schemaVersion\":1,\"ownerUid\":\"70000000000001\","
                    + "\"shelves\":{\"music\":[],\"books\":[],\"audiobooks\":[],\"cinema\":[]},\"stations\":[]}");
            PersonalCatalog blank = new PersonalCatalog(empty, host.getPackageName());
            check(blank.enabled && blank.items().isEmpty() && blank.rows(3, false).isEmpty(), "genuine empty export");
            JSONObject metadata = new JSONObject().put("id", "fixture").put("title", "Проверка").put("type", "book");
            String textAsset = "asset:///personal/assets/" + String.format("%064d", 1) + ".txt";
            check(textAsset.equals(Catalog.Item.fromJson(metadata.put("textAsset", textAsset)).text),
                    "textAsset-only Bookmate export retains canonical text");
            check(Catalog.Item.fromJson(metadata.put("textAsset", "../other.txt")).text.isEmpty(),
                    "non-canonical textAsset is rejected");
            for (String type : new String[]{"track", "audiobook"}) {
                Catalog.Item entry = Catalog.Item.fromJson(metadata.put("type", type).put("media", "audio.webm"));
                check(!MediaController.isVideo(entry), "audio WebM does not require a video surface");
            }
            Catalog.Item video = Catalog.Item.fromJson(metadata.put("type", "video").put("media", "clip"));
            check(MediaController.isVideo(video) && host.isVideo(video) && SearchResults.domain(video) == 2
                    && CollectionView.Section.forItem(video) == CollectionView.Section.CINEMA,
                    "generic video opens the cinema detail and video surface");
            boolean mismatch = false;
            try { new PersonalCatalog(empty, host.getPackageName() + "2"); } catch (JSONException different) { mismatch = true; }
            check(mismatch, "cross-account pack rejected");
        } catch (JSONException invalid) { throw new AssertionError(invalid); }

        checkLongFeed(runner, host, catalog);
        checkHomeMix(runner, host, catalog);
        int shelves = 0, shortRows = 0, emptyRows = 0;
        for (int tab : new int[]{2,3,1}) {
            final int page = tab;
            runner.runOnMainSync(() -> host.showTab(page));
            if (tab == 1) tap(runner, host, "Для вас");
            List<Catalog.Shelf> rows = catalog.discoveryRows(tab);
            PersonalPromoChecks.inspect(runner, host, rows, tab, false);
            if (tab == 2) {
                tap(runner, host, "Спорт");
                waitUntil(() -> ui(runner, () -> host.getWindow().getDecorView().findViewWithTag("sports-promo") != null),
                        "the shared sports promotion is in the personal cinema tab");
                tap(runner, host, "Кино");
                for (Catalog.Shelf row : rows) if (PersonalPresentation.hideCinema(row))
                    check(ui(runner, () -> find(host.getWindow().getDecorView(), row.title) == null), "hidden service title absent");
                rows = rows.stream().filter(row -> !PersonalPresentation.hideCinema(row)
                        && !PersonalPresentation.announcement(row) && !PersonalPresentation.channels(row))
                        .collect(java.util.stream.Collectors.toList());
            } else if (tab == 3) rows = rows.stream().filter(row -> !PersonalPresentation.monthly(row))
                    .collect(java.util.stream.Collectors.toList());
            int[] observed = assertRows(runner, host, rows);
            shelves += rows.size(); shortRows += observed[0]; emptyRows += observed[1];
            if (tab == 3) {
                tap(runner, host, "Аудиокниги");
                rows = catalog.audiobookRows();
                PersonalPromoChecks.inspect(runner, host, rows, tab, true);
                observed = assertRows(runner, host, rows.stream().filter(row -> !PersonalPresentation.monthly(row))
                        .collect(java.util.stream.Collectors.toList()));
                shelves += rows.size(); shortRows += observed[0]; emptyRows += observed[1];
            }
        }
        check(shortRows > 0 && emptyRows > 0, "fixture includes both short and explicitly empty shelves");
        Catalog.Item print = null, audio = null;
        for (Catalog.Item item : catalog.local()) {
            if ("book".equals(item.type) && !PersonalCatalog.path(item.media).isEmpty()) print = item;
            if ("audiobook".equals(item.type) && !PersonalCatalog.path(item.media).isEmpty()) audio = item;
        }
        check(print != null && audio != null, "personal print and narration are available");
        String text = OpenMedia.bookText(host, print);
        String expectedText;
        try (java.io.BufferedReader input = new java.io.BufferedReader(new java.io.InputStreamReader(
                host.getAssets().open(PersonalCatalog.path(print.media)), java.nio.charset.StandardCharsets.UTF_8))) {
            expectedText = input.lines().collect(java.util.stream.Collectors.joining("\n"));
        } catch (java.io.IOException error) { throw new AssertionError(error); }
        check(!text.isEmpty() && text.equals(expectedText) && !text.equals(print.description), "exact UTF-8 work from the exported file");
        Catalog.Item audioEdition = audio;
        check(BookVersions.availableAudio(catalog, BookVersions.printEdition(catalog, audio), audio).album.key().equals(audio.key()),
                "selected recording owns its audio");
        int duration;
        MediaMetadataRetriever decoder = new MediaMetadataRetriever();
        try (AssetFileDescriptor fd = host.getAssets().openFd(PersonalCatalog.path(audio.media))) {
            decoder.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            duration = Integer.parseInt(decoder.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
        } catch (Exception e) { throw new AssertionError("personal recording decoder", e); }
        finally { try { decoder.release(); } catch (Exception e) { throw new AssertionError(e); } }
        check(duration >= 30_000, "fixture has a real 30s+ stream");
        runner.runOnMainSync(() -> host.openRecent(audioEdition));
        waitUntil(() -> ui(runner, () -> host.chromeMusicPlaying() && host.chromeMusic() != null
                && audioEdition.title.equals(host.chromeMusic().title)), "selected owner's audiobook playing");
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        boolean checkedMovie = checkPersonalMovie(runner, host, catalog);
        int images = 0;
        for (Catalog.Item item : catalog.local()) {
            if (PersonalCatalog.path(item.image).isEmpty()) continue;
            check(IosAssets.image(host, IosAssets.artworkKey(item), 128) instanceof BitmapDrawable, "exported artwork decodes");
            images++;
        }
        check(images > 0 && PersonalCatalog.path("asset:///personal/assets/../escape.jpg").isEmpty(),
                "images are addressable only inside the personal pack");
        return "Checked " + shelves + " source shelves, " + shortRows + " short and " + emptyRows
                + " empty; preserved row order, no extra titles, " + images + " decoded covers, real TXT and "
                + duration + "ms of personal narration. Mapped OTT decoded: " + checkedMovie + ". Fresh and mismatched-owner packs checked.";
    }

    private static void checkLongFeed(Instrumentation runner, MainActivity host, Catalog catalog) {
        List<Catalog.Shelf> shelves = new java.util.ArrayList<>();
        List<Catalog.Item> cards = catalog.discoveryRows(2).get(0).items;
        for (int i = 0; i < 66; i++) shelves.add(new Catalog.Shelf("Полка " + i, "", "", false, cards));
        android.widget.ScrollView page = ui(runner, () -> {
            android.widget.ScrollView scroll = new android.widget.ScrollView(host);
            android.widget.LinearLayout feed = new IosShelfUi(host).column();
            new CatalogShelves(host).personal(feed, shelves, 2);
            scroll.addView(feed);
            host.push(scroll);
            return scroll;
        });
        waitUntil(() -> ui(runner, () -> find(page, "Полка 0") != null), "first personal shelf bound");
        runner.runOnMainSync(() -> {
            ViewGroup feed = (ViewGroup)page.getChildAt(0);
            ViewGroup slots = (ViewGroup)feed.getChildAt(0);
            int bound = 0;
            for (int i = 0; i < slots.getChildCount(); i++)
                if (((ViewGroup)slots.getChildAt(i)).getChildCount() != 0) bound++;
            check(slots.getChildCount() == 66 && bound > 0 && bound < 12, "all 66 shelves retain scroll space; first viewport stays small");
            page.scrollTo(0, feed.getHeight());
        });
        waitUntil(() -> ui(runner, () -> find(page, "Полка 65") != null), "last exported shelf reachable on demand");
        runner.runOnMainSync(() -> page.scrollTo(0, 0));
        waitUntil(() -> ui(runner, () -> {
            View first = find(page, "Полка 0");
            return first != null && first.getGlobalVisibleRect(new android.graphics.Rect());
        }), "first shelf visible after jumping back");
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
    }

    private static void checkHomeMix(Instrumentation runner, MainActivity host, Catalog catalog) {
        runner.runOnMainSync(() -> host.showTab(0));
        waitUntil(() -> ui(runner, () -> host.findViewById(R.id.promo_center_art) != null),
                "owner's native mix appeared");
        java.util.Set<Integer> domains = new java.util.HashSet<>();
        List<Catalog.Item> deck = catalog.personal.storefront.mix;
        for (int i = 0; i < deck.size() && domains.size() < 3; i++) {
            String cardName = ui(runner, () -> {
                View card = host.findViewById(R.id.promo_center_art);
                String label = card.getContentDescription().toString();
                Catalog.Item actual = deck.stream()
                        .filter(candidate -> label.equals("Открыть рекомендацию: " + candidate.title))
                        .findFirst().orElseThrow(() -> new AssertionError("recommendation outside the personal catalog"));
                if ("station".equals(actual.type)) return label;
                check(!actual.isOtt() || "ott-title".equals(actual.type), "owned movie or playable catalogue entry");
                android.widget.ImageView image = coverImage(card);
                String key = actual.isCinema() ? host.bundledMoviePoster(actual) : IosAssets.artworkKey(actual);
                BitmapDrawable source = (BitmapDrawable) IosAssets.image(host, key,
                        card.getWidth(), card.getHeight());
                if (source != null && (!actual.isCinema() || source.getIntrinsicHeight() > source.getIntrinsicWidth())) {
                    check(image != null && image.getDrawable() instanceof BitmapDrawable
                            && source.getBitmap().sameAs(((BitmapDrawable)image.getDrawable()).getBitmap()),
                            "displayed pixels come from the exact catalogue asset");
                } else if (actual.isCinema()) {
                    check(image instanceof BundledArtworkView,
                            "a movie without a vertical poster uses the shared poster loader");
                } else return label;
                domains.add(SearchResults.domain(actual));
                return label;
            });
            if (domains.size() < 3) {
                runner.runOnMainSync(() -> check(host.findViewById(R.id.promo_pager).performAccessibilityAction(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null), "advance native mix"));
                waitUntil(() -> ui(runner, () -> !cardName.contentEquals(
                        host.findViewById(R.id.promo_center_art).getContentDescription())), "next owned title visible");
            }
        }
        check(domains.size() == 3, "cinema, books and music all reachable in mix");
        runner.runOnMainSync(() -> {
            View pager = host.findViewById(R.id.promo_pager);
            View ancestor = pager;
            while (!(ancestor instanceof android.widget.ScrollView) && ancestor.getParent() instanceof View)
                ancestor = (View)ancestor.getParent();
            check(ancestor instanceof android.widget.ScrollView, "mix and shelves share the vertical home scroll");
            android.widget.ScrollView page = (android.widget.ScrollView)ancestor;
            View firstShelf = page.findViewWithTag("home-shelf:favorites");
            check(firstShelf != null, "first semantic shelf is on Home");
            android.graphics.Rect bounds = new android.graphics.Rect(0, 0, firstShelf.getWidth(), firstShelf.getHeight());
            page.offsetDescendantRectToMyCoords(firstShelf, bounds);
            page.scrollTo(0, bounds.top - host.dp(96));
            check(page.getScrollY() > 0 && firstShelf.getGlobalVisibleRect(bounds), "favorites reachable below mix");
        });
    }

    private static android.widget.ImageView coverImage(View view) {
        if (view instanceof android.widget.ImageView) return (android.widget.ImageView)view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int index = 0; index < group.getChildCount(); index++) {
                android.widget.ImageView image = coverImage(group.getChildAt(index));
                if (image != null) return image;
            }
        }
        return null;
    }

    private static boolean checkPersonalMovie(Instrumentation runner, MainActivity host, Catalog catalog) {
        Catalog.Item source = null, unavailable = null;
        for (Catalog.Item item : catalog.local()) {
            if (!"ott-title".equals(item.type)) continue;
            if (PersonalCatalog.path(item.media).isEmpty()) unavailable = item; else source = item;
        }
        if (source == null) return false;
        check(unavailable != null, "fixture also contains the same kind of title without mapped media");
        Catalog.Item video = source, onlineOnly = unavailable;
        runner.runOnMainSync(() -> host.open(onlineOnly));
        check(ui(runner, () -> host.findViewById(R.id.movie_preview) != null
                && OpenMedia.bundledVideoPreview(onlineOnly) && host.isPlayable(onlineOnly)),
                "Metadata-only title uses the existing internal preview with the same identity");
        check(SearchResults.domain(video) == 2 && CollectionView.Section.forItem(video)==CollectionView.Section.CINEMA,
                "OTT uses the cinema category in search and the library");
        runner.runOnMainSync(() -> {
            host.open(video);
            View play = host.findViewById(R.id.movie_preview);
            check(play != null && play.performClick(), "play the exact mapped video on the title screen");
        });
        MediaController player;
        try {
            java.lang.reflect.Field field = MainActivity.class.getDeclaredField("media");
            field.setAccessible(true);
            player = (MediaController)field.get(host);
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
        waitUntil(() -> ui(runner, () -> player.isPlaying() && player.positionMs() >= 650
                && player.current() != null && video.key().equals(player.current().key())
                && video.media.equals(player.current().media)), "original offline OTT video advances");
        MediaMetadataRetriever decoder = new MediaMetadataRetriever();
        try (AssetFileDescriptor fd = host.getAssets().openFd(PersonalCatalog.path(video.media))) {
            decoder.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            int seconds = Integer.parseInt(decoder.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            check(Math.abs(ui(runner, player::durationMs) - seconds) < 250 && seconds >= 30_000, "player duration matches source");
            check(decoder.getFrameAtTime(1_000_000) != null, "file decodes to a genuine video frame");
        } catch (Exception e) { throw new AssertionError("decode exported movie", e); }
        finally { try { decoder.release(); } catch (Exception e) { throw new AssertionError(e); } }
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        return true;
    }

    private static int[] assertRows(Instrumentation runner, MainActivity host, List<Catalog.Shelf> rows) {
        int small = 0, empty = 0;
        for (Catalog.Shelf shelf : rows) {
            waitUntil(() -> ui(runner, () -> find(host.getWindow().getDecorView(), shelf.title) != null), "shelf heading present");
            if (shelf.items.isEmpty()) {
                check(ui(runner, () -> find(host.getWindow().getDecorView(), "Пока пусто") != null), "empty shelf retained");
                empty++;
            } else {
                if (shelf.items.size() <= 4) small++;
                waitUntil(() -> ui(runner, () -> {
                    View heading = find(host.getWindow().getDecorView(), shelf.title);
                    for (View v=heading; v!=null && v.getParent() instanceof ViewGroup; v=(View)v.getParent()) {
                        ViewGroup parent = (ViewGroup)v.getParent();
                        int next = parent.indexOfChild(v)+1;
                        if (next >= parent.getChildCount()) continue;
                        View rail = parent.getChildAt(next);
                        if (!(rail instanceof android.widget.HorizontalScrollView)) continue;
                        ViewGroup sequence = (ViewGroup)((ViewGroup)rail).getChildAt(0);
                        if (!shelf.ranked && shelf.items.stream().allMatch(item -> "track".equals(item.type))) {
                            int index = 0;
                            for (int column = 0; column < sequence.getChildCount(); column++) {
                                ViewGroup group = (ViewGroup) sequence.getChildAt(column);
                                for (int line = 0; line < group.getChildCount(); line++) {
                                    View row = group.getChildAt(line);
                                    if (!row.isClickable()) continue;
                                    if (index >= shelf.items.size() || !("Слушать " + shelf.items.get(index).title)
                                            .contentEquals(row.getContentDescription())) return false;
                                    index++;
                                }
                            }
                            return index == shelf.items.size();
                        }
                        if (sequence.getChildCount()!=shelf.items.size()) return false;
                        for (int i=0; i<sequence.getChildCount(); i++) {
                            String expected = (shelf.ranked ? (i+1)+". " : "") + shelf.items.get(i).title;
                            if (!expected.contentEquals(sequence.getChildAt(i).getContentDescription())) return false;
                        }
                        return true;
                    }
                    return false;
                }), "rendered membership and order match exported shelf");
            }
        }
        return new int[]{small, empty};
    }

    static void tap(Instrumentation runner, MainActivity host, String title) {
        runner.runOnMainSync(() -> {
            View view = find(host.findViewById(R.id.service_top_nav), title);
            while (view != null && !view.isClickable()) view = view.getParent() instanceof View ? (View)view.getParent() : null;
            check(view != null && view.performClick(), "selected real service filter");
        });
    }

    static View find(View view, String text) {
        if (view instanceof TextView && text.contentEquals(((TextView)view).getText())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i=0; i<group.getChildCount(); i++) {
                View child = find(group.getChildAt(i), text); if (child != null) return child;
            }
        }
        return null;
    }

    static void waitUntil(Supplier<Boolean> ready, String message) {
        long stop=SystemClock.uptimeMillis()+15_000;
        do { if (ready.get()) return; SystemClock.sleep(90); } while(SystemClock.uptimeMillis()<stop);
        throw new AssertionError(message);
    }

    static <T> T ui(Instrumentation runner, Supplier<T> action) {
        FutureTask<T> task = new FutureTask<>(action::get); runner.runOnMainSync(task);
        try { return task.get(); } catch (Exception e) { throw new AssertionError(e); }
    }
    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private PersonalCatalogChecks() {}
}
