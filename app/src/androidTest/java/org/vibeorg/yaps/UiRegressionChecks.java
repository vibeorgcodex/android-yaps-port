package org.vibeorg.yaps;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Layout;
import android.text.TextUtils;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Exercises the installed activity, native dialogs, scrolling and hit testing. */
final class UiRegressionChecks implements Application.ActivityLifecycleCallbacks {
    private final Instrumentation runner;
    private final String session;
    private final List<String> passed = new ArrayList<>();
    private MainActivity host;

    UiRegressionChecks(Instrumentation runner, String session) {
        this.runner = runner;
        this.session = session;
    }

    String run(String scope) {
        Context target = runner.getTargetContext();
        Application application = (Application) target.getApplicationContext();
        if (!"demo-return".equals(scope)) {
            // Only the restart scenario inherits a demo session. A failed demo test must not
            // change the account (or empty the collection) used by unrelated checks.
            AppSession old = new AppSession(target, false, true);
            if (old.isDemo()) old.switchMode(false);
            new AppSession(target, false, true).pruneRetired();
        }
        if ("demo-enable".equals(scope)) {
            for (String base : new String[]{"library", "interface", "developer", "yaps.home"}) {
                target.deleteSharedPreferences("regression_" + base);
            }
        }
        if ("mix-art".equals(scope)) {
            // Dismissing a card must not change the deck for the next viewport.
            new AppSession(target, false, true).preferences("yaps.home").edit()
                    .remove("dismissed").remove("cursor").commit();
        }
        boolean intro = "feedback-save".equals(scope) || "feedback-like".equals(scope);
        boolean publicDemo = "public-book-showcase".equals(scope) && target.getResources().getBoolean(R.bool.initial_demo_mode);
        if (intro || publicDemo || "discovery-shelves".equals(scope)) new AppSession(target, false, true).switchMode(true);
        if (intro) {
            new AppSession(target, false, true).preferences("developer").edit()
                    .putBoolean(DeveloperMenuView.DEMO_PLUS_REACTIONS, "feedback-save".equals(scope)).commit();
        }
        application.registerActivityLifecycleCallbacks(this);
        try {
            Intent launch = new Intent(target, MainActivity.class).putExtra("qa_session", session)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            // Only Dune/Дюна have an archived search response. Cross-domain and offline checks use the real catalog.
            if ("search-target".equals(scope) || intro) launch.putExtra("qa_tab", 0);
            runner.startActivitySync(launch);
            // A first Android 12 boot under CPU emulation can resume the activity tens of
            // seconds before WindowManager gives it focus. Workload timing starts afterwards.
            await("Home is attached and accepts input", this::homeReady, 90_000);
            long startCpu = android.os.Process.getElapsedCpuTime();
            long startWall = SystemClock.elapsedRealtime();
            long initialPss = android.os.Debug.getPss();
            switch (scope) {
                case "discovery-shelves": discoveryShelves(); break;
                case "search-target": searchTarget(); break;
                case "search-entities": passed.add(SearchEntityChecks.run(runner, host)); break;
                case "search-providers": passed.add(SearchProviderChecks.run(runner, host)); break;
                case "smart-downloads": passed.add(SmartDownloadChecks.run(runner, host)); break;
                case "collection-pages": passed.add(CollectionNavigationChecks.run(runner, host)); break;
                case "music-pages": passed.add(MusicControlChecks.pages(runner, host)); break;
                case "music-controls": passed.add(MusicControlChecks.run(runner, host)); break;
                case "services": passed.add(ServiceNavigationChecks.run(runner, host)); break;
                case "sports": passed.add(SportsShowcaseChecks.run(runner, host)); break;
                case "feedback-save": case "feedback-like":
                    passed.add(HomeFeedbackChecks.intro(runner, host, "feedback-save".equals(scope))); break;
                case "mix-art": passed.add(HomeMixChecks.run(runner, () -> host)); break;
                case "artwork-codecs": passed.add(ArtworkCodecChecks.run(runner,host)); break;
                case "public-book-navigation": passed.add(PublicBookNavigationChecks.run(runner, host)); break;
                case "public-book-showcase": passed.add(PublicBookChecks.run(runner, host)); break;
                case "personal-storefront": passed.add(PersonalStorefrontChecks.run(runner, host)); break;
                case "personal-catalog": passed.add(PersonalCatalogChecks.run(runner, host)); break;
                case "book-editions": passed.add(BookEditionChecks.run(runner, host)); break;
                case "book-reading": passed.add(BookReadingChecks.run(runner, host)); break;
                case "overflow": passed.add(OverflowSheetChecks.run(runner, host)); break;
                case "design":
                    passed.add(ChromeScrollChecks.run(runner, host));
                    passed.add(HomeFeedbackChecks.run(runner, host));
                    break;
                case "demo-enable": enableDemo(); break;
                case "demo-return": verifyColdDemo(); break;
                case "details": details(); break;
                case "components": components(); break;
                case "profile": openAndMeasureProfile(); break;
                case "personal-wave": passed.add(PersonalWaveChecks.run(runner, host)); break;
                case "music-feed": new MusicFeedChecks(host, runner, passed).run(); break;
                case "material": passed.add(ChromeMaterialChecks.run(runner, host)); break;
                case "public-votes":
                    KinopoiskProfileChecks.contract();
                    KinopoiskProfileChecks.ui(runner, host);
                    passed.add("public profile key, pagination, HTTP errors, cancellation, retry and confirmation");
                    break;
                case "import-ui":
                    KinopoiskProfileChecks.ui(runner, host);
                    passed.add("public profile cancellation, retry and confirmation");
                    KinopoiskImportChecks.ui(runner, host);
                    passed.add("SAF document, cancellation and confirmed import");
                    KinopoiskShareChecks.ui(runner, () -> host);
                    passed.add("Android sharesheet, rotated draft, cancellation, saving and duplicate detection");
                    break;
                default: throw new IllegalArgumentException(scope);
            }
            String dimensions = read(() -> {
                float density = host.getResources().getDisplayMetrics().density;
                return Math.round(activityRoot().getWidth() / density) + "x"
                        + Math.round(activityRoot().getHeight() / density);
            });
            long elapsed = SystemClock.elapsedRealtime() - startWall;
            long cpu = android.os.Process.getElapsedCpuTime() - startCpu;
            String load = "workload_cpu_ms=" + cpu + " elapsed_ms=" + elapsed
                    + " initial_pss_kib=" + initialPss + " final_pss_kib=" + android.os.Debug.getPss();
            return passed.size() + " checks; viewport_dp=" + dimensions + "\n"
                    + load + "\n" + TextUtils.join("\n", passed);
        } catch (Throwable error) {
            throw new AssertionError("Completed " + passed.size() + " checks\n"
                    + android.text.TextUtils.join("\n", passed) + captureFailure(scope), error);
        } finally {
            runner.runOnMainSync(() -> {
                if (host != null && !host.isDestroyed() && !host.isFinishing()) host.finish();
            });
            application.unregisterActivityLifecycleCallbacks(this);
        }
    }

    private String captureFailure(String scope) {
        Bitmap frame = null;
        try {
            frame = runner.getUiAutomation().takeScreenshot();
            File directory = runner.getTargetContext().getExternalFilesDir(null);
            if (frame == null || directory == null) return "";
            File file = new File(directory, "qa-failed-" + scope + "-" + SystemClock.uptimeMillis() + ".png");
            try (FileOutputStream sink = new FileOutputStream(file)) {
                if (frame.compress(Bitmap.CompressFormat.PNG, 100, sink)) return "\nQA_FAILURE_FRAME=" + file + "\n";
            }
        } catch (Exception captureError) {
            return "\nFailure screenshot unavailable: " + captureError;
        } finally {
            if (frame != null) frame.recycle();
        }
        return "";
    }

    private void components() {
        require("shared ranked book artwork, full author rows and 24dp music column peek",
                () -> ShelfComponentChecks.shelves(host, activityRoot().getWidth()));
        int[] tabs = {R.id.tab_home, R.id.tab_music, R.id.tab_cinema, R.id.tab_books, R.id.tab_collection};
        require("five tab frames stay in LTR order", () -> {
            int previous = -1;
            for (int tab : tabs) {
                Rect frame = screenBounds(byId(tab));
                if (frame.left < previous || frame.width() == 0) return false;
                previous = frame.right;
            }
            return true;
        });
        for (int tab : tabs) {
            tapId(tab);
            await("48dp profile button and 40dp portrait on " + host.getResources().getResourceEntryName(tab), () -> {
                View avatar = text(activityRoot(), "Профиль");
                if (!(avatar instanceof ViewGroup) || !byId(tab).isSelected()) return false;
                ViewGroup button = (ViewGroup) avatar;
                return button.getWidth() == host.dp(48) && button.getHeight() == host.dp(48)
                        && button.getChildCount() == 2 && button.getChildAt(1).getWidth() == host.dp(40);
            });
            if (tab == R.id.tab_books) {
                require("book promo backlight continuously blends both directions at quarter, half and three quarters",
                        () -> ShelfComponentChecks.promoGlow((ServiceSwipeStrip) byId(R.id.service_books_promo),
                                (android.widget.FrameLayout) byId(R.id.service_book_glow)));
            }
            if (tab == R.id.tab_cinema) {
                await("cinema poster fills viewport minus 42dp with 13dp of each neighbour", () -> {
                    ViewGroup strip = (ViewGroup) byId(R.id.service_cinema_promo);
                    if (strip == null || strip.getChildCount() < 3) return false;
                    View next = strip.getChildAt(2);
                    Rect rect = screenBounds(next);
                    View center = strip.getChildAt(1);
                    return Math.abs(center.getWidth() - strip.getWidth() + host.dp(42)) <= 2
                            && Math.abs(screenBounds(strip).right - rect.left - host.dp(13)) <= 2;
                });
                require("film promo backlight follows fractional swipe in both directions",
                        () -> ShelfComponentChecks.promoGlow((ServiceSwipeStrip) byId(R.id.service_cinema_promo),
                                (android.widget.FrameLayout) byId(R.id.service_cinema_glow)));
                require("actual poster stroke fades to transparent at bottom", this::cinemaEdgeFades);
            }
        }
        collectionReorder();
        openAndMeasureProfile();
        tapText("Настройки");
        await("shared settings navigation opens", () -> routeTag("Настройки"));
        tapText("Назад");
        await("settings back returns to profile", () -> routeTag("Профиль"));
        tapId(R.id.profile_search_button);
        await("profile search opens the global overlay", () -> routeTag("Поиск"));
        tapText("Назад");
        await("closing search returns to the profile", () -> routeTag("Профиль"));
        tapText("Назад");
        tapHomeAfterSearch();
        await("Home has no duplicate collection entry", () -> homeReady()
                && text(byId(R.id.main_content), "Моё избранное") == null);
        tapId(R.id.tab_collection);
        await("the fifth tab opens the shared collection", () -> byId(R.id.tab_collection).isSelected());
        tapId(R.id.tab_home);
        await("Home restores its feed after visiting the collection", this::homeReady);

        android.content.SharedPreferences dev = read(() -> DeveloperMenuView.settings(host));
        boolean oldLayout = dev.getBoolean("searchCarousels", false);
        SearchRecents recent = read(() -> new SearchRecents(host.sessionPreferences("interface")));
        List<Catalog.Item> previous = recent.load();
        try {
            recent.clear();
            dev.edit().putBoolean("searchCarousels", true).apply();
            tapId(R.id.search_button);
            await("empty search has three catalogue shelves", () -> {
                if (!routeTag("Поиск")) return false;
                for (String title : new String[]{"Что смотреть на выходных", "Музыка для вас", "Вам может понравиться"}) {
                    if (text(activityRoot(), title) == null) return false;
                }
                return true;
            });
            require("search discovery keeps a 24dp peek in resized constrained containers", () -> {
                SearchView search = (SearchView) ((ViewGroup) byId(R.id.main_content)).getChildAt(0);
                return ShelfComponentChecks.discovery(host, search);
            });
            require("music discovery uses a square cover with 6dp before the measured caption lines", () -> {
                MusicCardView card = musicCard(activityRoot());
                if (card == null) return false;
                View image = card.getChildAt(0);
                ViewGroup caption = (ViewGroup) card.getChildAt(1);
                if (image.getWidth() <= 0 || image.getWidth() != image.getHeight()
                        || caption.getTop() - image.getBottom() != host.dp(6) || caption.getChildCount() == 0) return false;
                int bottom = 0;
                for (int i = 0; i < caption.getChildCount(); i++) {
                    TextView text = (TextView) caption.getChildAt(i);
                    android.text.Layout lines = text.getLayout();
                    if (lines == null || lines.getLineCount() < 1 || lines.getLineCount() > text.getMaxLines()
                            || text.getHeight() < lines.getLineBottom(lines.getLineCount() - 1) - lines.getLineTop(0)) return false;
                    bottom = Math.max(bottom, text.getBottom());
                }
                return bottom > 0 && caption.getHeight() == bottom + caption.getPaddingBottom();
            });
            android.widget.EditText field = read(() -> (android.widget.EditText) byId(R.id.search_query));
            onMain(() -> {
                field.setText("Кино");
                field.setSelection(2);
                ((SearchView) ((ViewGroup) byId(R.id.main_content)).getChildAt(0)).refreshDiscovery();
            });
            require("chart refresh preserves query, selection and focus", () ->
                    "Кино".contentEquals(field.getText()) && field.getSelectionStart() == 2 && field.hasFocus());
            onMain(() -> field.setText(""));
            Catalog.Item selected = read(() -> host.discoveryShelf(3).items.get(0));
            onMain(() -> {
                android.view.inputmethod.InputMethodManager ime =
                        host.getSystemService(android.view.inputmethod.InputMethodManager.class);
                ime.hideSoftInputFromWindow(field.getWindowToken(), 0);
            });
            tapText(selected.title);
            await("public chart book opens from search", () -> routeItem(selected));
            require("opening a recommendation records the actual title", () ->
                    !recent.load().isEmpty() && recent.load().get(0).key().equals(selected.key()));
            onMain(host::onBackPressed);
            await("return reveals populated history", () -> routeTag("Поиск")
                    && measured(text(activityRoot(), "Искали недавно")));
            tapText("Искали недавно");
            await("full history displays the selected book", () ->
                    measured(text(activityRoot(), selected.title)) && text(activityRoot(), "Искали недавно") == null);
            tapText("Назад");
            await("back from full history keeps the search sheet", () -> routeTag("Поиск")
                    && measured(text(activityRoot(), "Удалить историю поиска")));
            require("history listing did not reorder records", () ->
                    recent.load().size() == 1 && selected.key().equals(recent.load().get(0).key()));
        } finally {
            dev.edit().putBoolean("searchCarousels", oldLayout).apply();
            recent.clear();
            for (int i = previous.size() - 1; i >= 0; i--) recent.remember(previous.get(i));
        }
    }

    /** The IME runs in another window. Use the accessibility screen rectangle and system touch dispatch. */
    private void tapSearchControl(String title) {
        await("search control has screen bounds: " + title, () -> shown(clickable(text(activeRoot(), title))));
        Rect bounds = read(() -> {
            View target = clickable(text(activeRoot(), title));
            android.view.accessibility.AccessibilityNodeInfo node = target.createAccessibilityNodeInfo();
            Rect screen = new Rect();
            try { node.getBoundsInScreen(screen); } finally { node.recycle(); }
            return screen;
        });
        if (bounds.isEmpty()) throw new AssertionError("Missing search control bounds: " + title);
        String command = "input touchscreen tap " + bounds.centerX() + " " + bounds.centerY();
        try (java.io.InputStream result = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                runner.getUiAutomation().executeShellCommand(command))) {
            byte[] data = new byte[256];
            while (result.read(data) != -1) { /* wait until both touch events have been dispatched */ }
        } catch (java.io.IOException error) { throw new AssertionError(error); }
    }

    private void discoveryShelves() {
        require("new demo profile starts with empty personal history", () -> host.isDemoMode() && byId(R.id.recent_row) == null);
        for (int tab = 1; tab <= 3; tab++) {
            final int service = tab;
            checkPublicShelf(read(() -> host.discoveryShelf(service)), false);
        }
        checkPromoTitles(R.id.promo_pager, R.id.promo_center_art, false);
        tapId(R.id.tab_cinema);
        checkPromoTitles(R.id.service_cinema_promo, R.id.service_movie_cover, true);
        checkPublicRows(read(() -> host.discoveryRows(2)));
        tapId(R.id.tab_books);
        checkPromoTitles(R.id.service_books_promo, R.id.service_book_cover, false);
        checkPublicRows(read(() -> host.discoveryRows(3)));
        onMain(() -> {
            View audio = text(byId(R.id.service_top_nav), "Аудиокниги");
            if (!shown(audio) || !audio.isClickable() || !audio.performClick())
                throw new AssertionError("Visible Books navigation has no working audiobook action");
        });
        await("audio filter is selected and its own playback action is visible", () -> {
            View filter = text(byId(R.id.service_top_nav), "Аудиокниги");
            return filter != null && filter.isSelected() && measured(text(activityRoot(), "Слушать"));
        });
        checkPromoTitles(R.id.service_books_promo, R.id.service_book_cover, false);
        checkPublicRows(read(host::audiobookRows));
    }

    private void checkPromoTitles(int pagerId, int centerId, boolean captionOnParent) {
        HashSet<String> titles = new HashSet<>();
        for (int page = 0; page < DiscoveryShelves.MIN_TITLES; page++) {
            if (page > 0) onMain(() -> byId(pagerId).performAccessibilityAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
            await("promo shows distinct title " + (page + 1), () -> {
                View cover = byId(centerId);
                if (!measured(cover)) return false;
                View labelled = captionOnParent ? (View) cover.getParent() : cover;
                CharSequence label = labelled.getContentDescription();
                return !TextUtils.isEmpty(label) && titles.add(label.toString());
            });
        }
    }

    private void checkPublicRows(List<Catalog.Shelf> shelves) {
        if (shelves.isEmpty()) throw new AssertionError("Missing public shelves");
        for (int i = 0; i < shelves.size(); i++) checkPublicShelf(shelves.get(i), i == 0);
    }

    private void checkPublicShelf(Catalog.Shelf shelf, boolean expand) {
        HashSet<String> available = new HashSet<>();
        for (Catalog.Item item : shelf.items) available.add(item.title);
        await(shelf.title + ": five or more distinct titles from the shelf", () -> {
            List<String> visible = railTitles(shelf.title);
            return visible.size() >= DiscoveryShelves.MIN_TITLES && new HashSet<>(visible).size() == visible.size()
                    && available.containsAll(visible);
        });
        if (!expand) return;
        List<String> rail = read(() -> railTitles(shelf.title));
        onMain(() -> clickable(text(activityRoot(), shelf.title)).performClick());
        await(shelf.title + ": expanded page preserves titles and order", () -> {
            View view = byId(R.id.expanded_shelf);
            if (!(view instanceof ScrollView) || !shelf.title.equals(view.getTag())) return false;
            ViewGroup grid = (ViewGroup) ((ScrollView) view).getChildAt(0);
            List<String> shown = new ArrayList<>();
            for (int i = 0; i < grid.getChildCount(); i++) {
                addTileTitles((ViewGroup) grid.getChildAt(i), shown);
            }
            return rail.equals(shown);
        });
        onMain(host::onBackPressed);
    }

    private List<String> railTitles(String name) {
        List<String> titles = new ArrayList<>();
        View head = clickable(text(activityRoot(), name));
        if (head == null || !(head.getParent() instanceof ViewGroup)) return titles;
        ViewGroup feed = (ViewGroup) head.getParent();
        View next = feed.getChildAt(feed.indexOfChild(head) + 1);
        if (next instanceof android.widget.HorizontalScrollView) {
            addTileTitles((ViewGroup) ((android.widget.HorizontalScrollView) next).getChildAt(0), titles);
        }
        return titles;
    }

    private static void addTileTitles(ViewGroup tiles, List<String> titles) {
        for (int i = 0; i < tiles.getChildCount(); i++) {
            CharSequence label = tiles.getChildAt(i).getContentDescription();
            if (label != null) titles.add(label.toString().replaceFirst("^\\d+\\. ", ""));
        }
    }

    private void searchTarget() {
        android.content.SharedPreferences settings = read(() -> DeveloperMenuView.settings(host));
        boolean previousLayout = settings.getBoolean("searchCarousels", false);
        String previousQuery = read(() -> host.sessionSearchQuery);
        try {
            settings.edit().putBoolean("searchCarousels", false).apply();
            tapId(R.id.search_button);
            await("one tap opens global search", () -> routeTag("Поиск"));
            android.widget.EditText query = read(() -> (android.widget.EditText) byId(R.id.search_query));
            onMain(() -> query.setText("Король Лев"));
            await("one page contains film, soundtrack and the Disney edition", () ->
                    shown(text(activeRoot(), "1994")) && shown(text(activeRoot(), "Disney Book Group"))
                            && shown(text(activeRoot(), "Разные исполнители"))
                            && shown(text(activeRoot(), "Книги")) && shown(text(activeRoot(), "Музыка")));
            tapSearchControl("Книги");
            await("Books shows a real Disney Press edition", () ->
                    text(activeRoot(), "Книги").isSelected() && shown(text(activeRoot(), "Disney Book Group")));
            onMain(() -> query.setText("The Lion King"));
            await("refining a query keeps the selected service", () -> shown(text(activeRoot(), "Книги"))
                    && text(activeRoot(), "Книги").isSelected());
            tapSearchControl("Назад");
            await("back from a service filter returns straight to Home", this::homeReady);
            tapId(R.id.tab_books);
            tapId(R.id.search_button);
            await("global search preserves the query across tabs", () -> routeTag("Поиск")
                    && "The Lion King".contentEquals(((android.widget.EditText) byId(R.id.search_query)).getText()));
            // The reopened bar moves from the navigation edge to the keyboard edge.
            // A tap at its first-frame coordinates can land on an IME key instead.
            await("clear button is above the open keyboard", () -> {
                Rect available = new Rect();
                activityRoot().getWindowVisibleDisplayFrame(available);
                android.graphics.Point display = new android.graphics.Point();
                host.getWindowManager().getDefaultDisplay().getRealSize(display);
                View target = clickable(text(activeRoot(), "Стереть запрос"));
                return shown(target) && display.y - available.bottom > host.dp(120)
                        && screenBounds(target).bottom <= available.bottom;
            });
            tapSearchControl("Стереть запрос");
            await("clear empties and focuses the field", () -> {
                android.widget.EditText field = (android.widget.EditText) byId(R.id.search_query);
                return field.length() == 0 && field.hasFocus() && (shown(text(activeRoot(), "Искали недавно"))
                        || shown(text(activeRoot(), "Что смотреть на выходных")));
            });
            onMain(() -> ((android.widget.EditText) byId(R.id.search_query)).setText("Dune"));
            await("the next search starts on All", () -> shown(text(activeRoot(), "Всё"))
                    && text(activeRoot(), "Всё").isSelected());
            tapSearchControl("Книги");
            await("a successful provider with zero matches shows the empty service", () ->
                    text(activeRoot(), "Книги").isSelected() && searchStatusIs("Ничего такого не нашлось"));
            android.net.ConnectivityManager network = host.getSystemService(android.net.ConnectivityManager.class);
            if (network.getActiveNetwork() == null) {
                onMain(() -> ((android.widget.EditText) byId(R.id.search_query)).setText("x8qy70wz1-absent"));
                await("without connectivity an unavailable search offers retry", () -> searchStatusIs("Нет подключения к интернету")
                        && shown(text(activeRoot(), "Попробовать снова")));
                tapSearchControl("Попробовать снова");
                await("offline retry keeps the query", () -> "x8qy70wz1-absent".contentEquals(
                        ((android.widget.EditText) byId(R.id.search_query)).getText()));
            }
        } finally {
            onMain(() -> host.sessionSearchQuery = previousQuery);
            settings.edit().putBoolean("searchCarousels", previousLayout).apply();
        }
    }

    private void openAndMeasureProfile() {
        tapProfile();
        checkProfileLayout();
        captureProfileFrame();
    }

    private void checkProfileLayout() {
        await("profile backdrop starts above the safe area and the back button stays below it", () -> {
            View profile = activityRoot().findViewWithTag("Профиль");
            if (!(profile instanceof ProfileView)) return false;
            Rect frame = screenBounds(profile), back = screenBounds(text(profile, "Назад"));
            return Math.abs(frame.top - screenBounds(byId(R.id.main_content)).top) <= 1
                    && back.top - frame.top == host.entitySafeTop() && host.entitySafeTop() >= 0;
        });
        await("family widget keeps its 343:167 aspect and its three precisely placed invitation targets", () -> {
            View title = text(activityRoot(), "Семейная группа");
            if (title == null) return false;
            ViewGroup panel = (ViewGroup) title.getParent().getParent();
            ViewGroup tiles = (ViewGroup) panel.getChildAt(2);
            if (tiles.getChildCount() != 3 || panel.getWidth() == 0) return false;
            int w = panel.getWidth(), pad = host.dp(12), gap = host.dp(8);
            float col = w - 2 * pad - gap;
            int labels = Math.round(col * .6f);
            float scale = (col - labels) / 124.4f;
            return Math.abs(panel.getHeight() - w * 167f / 343f) <= 1
                    && Math.abs(tiles.getLeft() - pad - gap - labels) <= 1
                    && Math.abs(tiles.getChildAt(0).getTop() - 10.3f * scale) <= 1
                    && Math.abs(tiles.getChildAt(2).getLeft() - 63.2f * scale) <= 1
                    && "Добавить в семью".contentEquals(tiles.getChildAt(0).getContentDescription());
        });
    }

    private void captureProfileFrame() {
        View decor = host.getWindow().getDecorView();
        int[] size = read(() -> new int[]{decor.getWidth(), decor.getHeight()});
        if (size[0] != host.dp(402) || size[1] != host.dp(874)) return;
        Bitmap image = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888);
        java.util.concurrent.CountDownLatch copied = new java.util.concurrent.CountDownLatch(1);
        int[] status = {-1};
        onMain(() -> decor.postOnAnimation(() -> decor.postOnAnimation(() ->
                android.view.PixelCopy.request(host.getWindow(), image, value -> {
                    status[0] = value;
                    copied.countDown();
                }, new android.os.Handler(android.os.Looper.getMainLooper())))));
        try {
            if (!copied.await(15, java.util.concurrent.TimeUnit.SECONDS) || status[0] != android.view.PixelCopy.SUCCESS) {
                throw new AssertionError("Could not capture presented profile frame: " + status[0]);
            }
            File directory = new File(host.getExternalFilesDir(null), "qa");
            if (!directory.isDirectory() && !directory.mkdirs()) throw new AssertionError("Could not create " + directory);
            File file = File.createTempFile("profile-", ".png", directory);
            try (FileOutputStream output = new FileOutputStream(file)) {
                if (!image.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new AssertionError("PNG encoding failed");
            }
            record("QA_PROFILE_FRAME=" + file.getAbsolutePath());
        } catch (java.io.IOException | InterruptedException error) {
            throw new AssertionError(error);
        } finally {
            image.recycle();
        }
    }

    private void collectionReorder() {
        android.content.SharedPreferences prefs = read(() -> host.sessionPreferences("interface"));
        String key = "collection_sections.0";
        String original = prefs.getString(key, null);
        try {
            tapText("Изменить порядок");
            await("reorder mode shows Done", () -> measured(text(activityRoot(), "Готово")));
            View source = read(() -> {
                View section = activityRoot().findViewWithTag(CollectionView.Section.CINEMA);
                ViewGroup sections = (ViewGroup) section.getParent();
                return sections.getChildAt(0);
            });
            ViewGroup sections = (ViewGroup) source.getParent();
            int[] start = read(() -> {
                Rect grip = screenBounds(source.findViewWithTag("collection_reorder_grip"));
                return new int[]{grip.centerX(), grip.centerY()};
            });
            int stop = read(() -> screenBounds(byId(R.id.action_bar)).top - host.dp(8));
            int[] point = {start[0], start[1]};
            final boolean[] sawNeighbourSlide = {false};
            android.view.ViewTreeObserver.OnPreDrawListener traceMotion = () -> {
                for (int i = 0; i < sections.getChildCount(); i++) {
                    View neighbour = sections.getChildAt(i);
                    if (neighbour != source && Math.abs(neighbour.getTranslationY()) > 1) sawNeighbourSlide[0] = true;
                }
                return true;
            };
            onMain(() -> sections.getViewTreeObserver().addOnPreDrawListener(traceMotion));
            long down = SystemClock.uptimeMillis();
            sendPointer(down, down, MotionEvent.ACTION_DOWN, point);
            try {
                point[1] += host.dp(12);
                sendPointer(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, point);
                await("the drag handle lifts the existing shelf", () -> source.getTranslationZ() > 0);
                for (int i = 1; i <= 14; i++) {
                    point[1] = Math.round(start[1] + (stop - start[1]) * i / 14f);
                    sendPointer(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, point);
                    SystemClock.sleep(24);
                }
                await("edge drag swaps shelves in place", () ->
                        source.getParent() == sections && sections.indexOfChild(source) > 0);
            } finally {
                sendPointer(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, point);
            }
            await("neighbour slides into its slot during a drag", () -> sawNeighbourSlide[0]);
            onMain(() -> sections.getViewTreeObserver().removeOnPreDrawListener(traceMotion));
            await("released shelf settles with its original view and carousel", () ->
                    source.getParent() == sections && source.getTranslationZ() == 0);
            tapText("Готово");
            require("reordered sections are saved", () -> prefs.contains(key)
                    && !prefs.getString(key, "").startsWith(((CollectionView.Section) source.getTag()).id + ","));
        } finally {
            if (original == null) prefs.edit().remove(key).apply();
            else prefs.edit().putString(key, original).apply();
        }
    }

    private static MusicCardView musicCard(View node) {
        if (node instanceof MusicCardView) return (MusicCardView) node;
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int i = 0; i < group.getChildCount(); i++) {
                MusicCardView card = musicCard(group.getChildAt(i));
                if (card != null) return card;
            }
        }
        return null;
    }

    private void enableDemo() {
        require("normal account on first start", () -> !host.isDemoMode());
        require("normal recent content is visible", () -> shown(byId(R.id.recent_first_art)));
        Catalog.Item normal = marker("normal");
        require("normal sentinel initially absent", () -> !host.isSaved(normal));
        onMain(() -> host.toggleSaved(normal));
        tapId(R.id.home_lumen);
        await("Lumen opens developer menu", this::developerVisible);
        tapText("Макет");
        tapText("Без ПП");
        tapText("Закрыть");
        await("hidden layout removes normal recent row", () -> homeReady() && byId(R.id.recent_row) == null);
        tapId(R.id.home_lumen);
        tapText("Стандарт ПП");
        tapText("Закрыть");
        await("standard layout brings back regular recent row", () -> homeReady() && shown(byId(R.id.recent_first_art)));
        tapId(R.id.home_lumen);
        toggleDemo(true);
        checkEmptyHome();
        exerciseDemoControls();
        require("normal favorite is isolated", () -> !host.isSaved(normal));
        checkEmptyCollection();
        new MusicFeedChecks(host, runner, passed).demoFilters();

        tapProfile();
        require("demo profile uses generic name", () -> text(activityRoot(), "Пользователь") != null);
        require("profile contains no direct developer shortcut", () -> text(activityRoot(), "Дебаг меню") == null
                && text(activityRoot(), "Девменю") == null);
        tapText("Настройки");
        await("profile settings route opens", () -> routeTag("Настройки"));
        tapText("Девменю");
        await("settings opens developer menu", this::developerVisible);
        checkDemoControls();
        onMain(() -> host.developerDialog.dismiss());
        await("settings regains focus", () -> !developerVisible() && host.hasWindowFocus());
        onMain(() -> host.showTab(0));
        await("returned to Home", this::homeReady);
        Catalog.Shelf books = read(() -> host.discoveryShelf(3));
        Catalog.Item book = books.items.get(0);
        String bookCard = (books.ranked ? "1. " : "") + book.title;
        tap(() -> description(activityRoot(), bookCard), "recommended book " + book.title);
        await("recommended tile opens the matching book", () -> routeItem(book));
        await("reading action is laid out", () -> measured(text(activityRoot(), "Читать")));
        tapText("Читать");
        await("reader opens above detail", () -> !host.hasWindowFocus());
        runner.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        await("reader dismisses to detail", () -> host.hasWindowFocus() && routeItem(book));
        tapText("Назад");
        await("reading adds a card to the Home hierarchy", () -> measured(byId(R.id.recent_first_art)));
        onMain(() -> reveal(byId(R.id.recent_first_art)));
        await("first read creates a demo recent card", () -> shown(byId(R.id.recent_first_art))
                && text(byId(R.id.recent_row), book.title) != null);
        onMain(() -> host.toggleSaved(marker("demo")));
        host.sessionPreferences("reader").edit().putString("qa_expected_first_book", book.title).commit();
        require("demo favorite exists before restart", () -> host.isSaved(marker("demo")));
    }

    private void checkDemoControls() {
        await("compact developer menu is shown", this::developerVisible);
        await("demo menu exposes the four library actions, one reaction selector and one exit", () -> {
            for (String label : new String[]{"Очистить ПП", "Наполнить ПП", "Очистить Моё", "Наполнить Моё",
                    "❌➕", "👎🏻👍", "Выйти из деморежима"}) {
                View action = text(activeRoot(), label);
                if (!measured(action) || !action.isClickable()) return false;
            }
            ViewGroup controls = (ViewGroup) text(activeRoot(), "Очистить ПП").getParent();
            return controls.getChildCount() == 6 && text(activeRoot(), "Макет") == null && text(activeRoot(), "Контент") == null
                    && text(activeRoot(), "Общее") == null && text(activeRoot(), "Демо-режим") == null;
        });
    }

    private String libraryRows(String shelf) {
        return host.sessionPreferences("library").getString(shelf, "[]");
    }

    private void exerciseDemoControls() {
        tapId(R.id.home_lumen);
        checkDemoControls();
        require("demo defaults to cross and plus", () -> text(activeRoot(), "❌➕").isSelected());
        tapText("Наполнить ПП");
        await("demo recent cards appear behind the sheet", () -> measured(byId(R.id.recent_first_art)));
        String recent = read(() -> libraryRows("recent"));
        tapText("Наполнить ПП");
        require("repeated recent fill preserves exact contents and empty favorites", () ->
                !recent.equals("[]") && recent.equals(libraryRows("recent")) && libraryRows("saved").equals("[]"));
        tapText("Наполнить Моё");
        await("first collection fill publishes favorites", () -> !libraryRows("saved").equals("[]"));
        String favorites = read(() -> libraryRows("saved"));
        tapText("Наполнить Моё");
        require("repeated collection fill preserves exact contents and recent items", () ->
                !favorites.equals("[]") && favorites.equals(libraryRows("saved")) && recent.equals(libraryRows("recent")));
        tapText("Очистить ПП");
        tapText("Очистить ПП");
        await("clearing recent twice hides the strip and preserves favorites", () ->
                byId(R.id.recent_row) == null && favorites.equals(libraryRows("saved")));
        tapText("Закрыть");
        tapId(R.id.tab_collection);
        await("filled demo collection renders real film and book sections", () ->
                measured(activityRoot().findViewWithTag(CollectionView.Section.CINEMA))
                        && measured(activityRoot().findViewWithTag(CollectionView.Section.BOOKS)));
        tapId(R.id.tab_home);
        tapId(R.id.home_lumen);
        tapText("Наполнить ПП");
        tapText("Очистить Моё");
        tapText("Очистить Моё");
        await("clearing favorites twice preserves recent and removes all favorites", () ->
                libraryRows("saved").equals("[]") && recent.equals(libraryRows("recent")));
        tapText("Очистить ПП");
        tapText("👎🏻👍");
        await("thumb selector changes the displayed negative and positive artwork", () ->
                text(activeRoot(), "👎🏻👍").isSelected() && reactionPair("promoDislike", "promoLike", "Рекомендовать"));
        tapText("❌➕");
        await("plus selector changes the displayed negative and positive artwork", () ->
                text(activeRoot(), "❌➕").isSelected() && reactionPair("iconCross", "iconAdd", "Сохранить в «Моё»"));
        tapText("👎🏻👍");
        tapText("Закрыть");
        await("demo actions return to Home", this::homeReady);
        tapId(R.id.promo_save_reaction);
        await("positive thumb records a recommendation without adding it to favorites", () ->
                byId(R.id.promo_save_reaction) == null && libraryRows("saved").equals("[]"));
    }

    private boolean reactionPair(String negative, String positive, String accessibleName) {
        View dismiss = description(activityRoot(), "Не рекомендовать");
        View save = byId(R.id.promo_save_reaction);
        if (!(dismiss instanceof android.widget.ImageView) || save == null
                || !TextUtils.equals(accessibleName, save.getContentDescription())) return false;
        View saveIcon = save instanceof ViewGroup ? ((ViewGroup) save).getChildAt(0) : save;
        return sameIcon(dismiss, negative) && sameIcon(saveIcon, positive);
    }

    private boolean sameIcon(View view, String name) {
        if (!(view instanceof android.widget.ImageView)) return false;
        android.graphics.drawable.Drawable actual = ((android.widget.ImageView) view).getDrawable();
        android.graphics.drawable.Drawable expected = IosAssets.image(host, name);
        return actual instanceof android.graphics.drawable.BitmapDrawable && expected instanceof android.graphics.drawable.BitmapDrawable
                && ((android.graphics.drawable.BitmapDrawable) actual).getBitmap()
                .sameAs(((android.graphics.drawable.BitmapDrawable) expected).getBitmap());
    }

    private void verifyColdDemo() {
        require("demo mode survives process death", host::isDemoMode);
        require("demo favorite survives process death", () -> host.isSaved(marker("demo")));
        require("normal favorite stays isolated after restart", () -> !host.isSaved(marker("normal")));
        String bookTitle = host.sessionPreferences("reader").getString("qa_expected_first_book", "");
        require("previous run recorded the book selected on Home", () -> !bookTitle.isEmpty());
        require("demo reading history survives process death", () -> text(byId(R.id.recent_row), bookTitle) != null);
        tapId(R.id.home_lumen);
        checkDemoControls();
        require("demo reaction selection survives restart", () -> text(activeRoot(), "👎🏻👍").isSelected());
        toggleDemo(false);
        require("normal recent row restored", () -> shown(byId(R.id.recent_first_art)));
        require("normal favorite restored", () -> host.isSaved(marker("normal")));
        require("demo favorite never copied to normal account", () -> !host.isSaved(marker("demo")));
        tapProfile();
        require("normal profile name restored", () -> text(activityRoot(), "Джет Ли Виноградов") != null);
        tapText("Назад");
        await("returned to normal Home", this::homeReady);
        tapId(R.id.home_lumen);
        await("normal Lumen shortcut restored", this::developerVisible);
        toggleDemo(true);
        checkEmptyHome();
        require("reenabling demo clears previous demo favorite", () -> !host.isSaved(marker("demo")));
        await("fresh demo resets the reaction mode to plus", () ->
                reactionPair("iconCross", "iconAdd", "Сохранить в «Моё»"));
        String first = read(() -> byId(R.id.promo_center_art).getContentDescription().toString());
        tapText("Не рекомендовать");
        await("negative reaction advances the promo card and leaves favorites empty", () -> {
            View art = byId(R.id.promo_center_art);
            return art != null && !TextUtils.equals(first, art.getContentDescription()) && libraryRows("saved").equals("[]");
        });
        tapId(R.id.promo_save_reaction);
        await("positive plus adds the next card to the demo collection", () -> !libraryRows("saved").equals("[]"));
        openSettingsDev();
        toggleDemo(false);
        require("repeated demo sessions preserve normal favorites", () -> host.isSaved(marker("normal")));
        onMain(() -> host.toggleSaved(marker("normal")));
    }

    private void toggleDemo(boolean enabled) {
        if (enabled) {
            tapText("Общее");
            await("demo switch available", () -> measured(text(activeRoot(), "Демо-режим")));
            tapText("Демо-режим");
        } else {
            checkDemoControls();
            tapText("Выйти из деморежима");
        }
        await(enabled ? "entered demo at Home" : "exited demo at Home",
                () -> homeReady() && host.isDemoMode() == enabled);
    }

    private void checkEmptyCollection() {
        tapId(R.id.tab_collection);
        await("fresh favorites show the centered empty state with no phantom playlist", () -> {
            View hint = text(activityRoot(), "Здесь будет любимое");
            return shown(hint) && text(activityRoot(), "Мои плейлисты") == null
                    && text(activityRoot(), "Изменить порядок") == null;
        });
        tapCollectionShelf("Скачанное");
        await("fresh downloads show the banner and empty hint underneath", () -> {
            View banner = text(activityRoot(), "Автоскачивание включено");
            View empty = text(activityRoot(), "Скачанного пока нет");
            return measured(banner) && measured(empty) && screenBounds(empty).top > screenBounds(banner).bottom;
        });
        tapCollectionShelf("Любимое");
        tapId(R.id.tab_home);
        Catalog.Item book = read(() -> host.discoveryShelf(3).items.get(0));
        onMain(() -> host.toggleSaved(book));
        tapId(R.id.tab_collection);
        await("first saved book replaces the empty state with a book shelf", () ->
                activityRoot().findViewWithTag(CollectionView.Section.BOOKS) != null
                        && text(activityRoot(), "Здесь будет любимое") == null);
        tap(() -> text(activityRoot().findViewWithTag(CollectionView.Section.BOOKS), "Книги"), "saved books shelf");
        tapText("Буду читать");
        tapText(book.title);
        await("saved book opens from its collection list", () -> routeItem(book));
        tapId(R.id.save_button);
        require("book detail unsaves the last favorite", () -> !host.isSaved(book));
        tapText("Назад");
        await("back to the collection list reflects removal", () -> shown(text(activityRoot(), "Здесь пока пусто")));
        tapText("Назад");
        await("back to the book service restores its three sections", () -> measured(text(activityRoot(), "Буду читать")));
        tapText("Назад");
        await("removing the last saved item restores empty favorites", () ->
                shown(text(activityRoot(), "Здесь будет любимое"))
                        && activityRoot().findViewWithTag(CollectionView.Section.BOOKS) == null);
        tapId(R.id.tab_home);
        await("empty collection test returns to Home", this::homeReady);
    }

    private void tapCollectionShelf(String label) {
        await("visible collection tab " + label, () -> host.hasWindowFocus() && shown(text(activityRoot(), label)));
        Rect bounds = read(() -> screenBounds(text(activityRoot(), label)));
        int[] center = {bounds.centerX(), bounds.centerY()};
        long down = SystemClock.uptimeMillis();
        sendPointer(down, down, MotionEvent.ACTION_DOWN, center);
        SystemClock.sleep(75);
        sendPointer(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, center);
        await("collection tab selected after touch on " + label + " " + bounds.toShortString()
                + " at " + center[0] + "," + center[1], () -> {
            View tab = text(activityRoot(), label);
            return tab != null && tab.isSelected();
        });
    }

    private void checkEmptyHome() {
        require("fresh demo has no recent cards", () -> byId(R.id.recent_first_art) == null
                && byId(R.id.recent_row) == null);
        require("promo carousel remains available", () -> shown(byId(R.id.promo_pager)));
        require("fresh demo has no stale mini-player", () -> !shown(byId(R.id.mini_player)));
        for (int tab : new int[] {2, 1, 3}) {
            require("cold-start shelf " + tab + " is visible, attributed and opens real titles", () -> {
                Catalog.Shelf shelf = host.discoveryShelf(tab);
                if (shelf.items.isEmpty() || shelf.source.isEmpty() || !measured(text(activityRoot(), shelf.title))) return false;
                HashSet<String> unique = new HashSet<>();
                for (Catalog.Item item : shelf.items) {
                    if (!unique.add(item.key()) || item.title.trim().isEmpty() || item.id.startsWith("demo-")) return false;
                }
                String firstTitle = shelf.items.get(0).title;
                View first = description(activityRoot(), (shelf.ranked ? "1. " : "") + firstTitle);
                return measured(first) && first.isClickable() && !host.isSaved(shelf.items.get(0));
            });
        }
        require("opening Home adds no recommendations to recent history", () ->
                host.sessionPreferences("library").getString("recent", "[]").equals("[]"));
    }

    private void tapProfile() {
        tapText("Профиль");
        await("profile has opened", () -> routeTag("Профиль"));
    }

    private void openSettingsDev() {
        tapProfile();
        tapText("Настройки");
        await("settings has opened", () -> routeTag("Настройки"));
        tapText("Девменю");
        await("developer menu has opened from settings", this::developerVisible);
    }

    private void details() {
        passed.add(DetailLoadChecks.run(runner, host));
        passed.add(FilmFactsChecks.run(host));
        String[][] examples = {{"open-film-sintel", "Смотреть"}, {"open-tolstoy-prisoner", "Читать"},
                {"open-macleod-outfoxing", "Слушать"}};
        for (String[] example : examples) {
            Catalog.Item item = fixture(example[0]);
            String primary = example[1];
            onMain(() -> host.open(item));
            int titleId = "movie".equals(item.type) ? R.id.detail_toolbar_title : R.id.detail_entity_title;
            await(item.type + " detail route identifies " + item.key(), () -> routeItem(item));
            await(item.type + " detail heading displays " + item.title, () -> measured(byId(titleId))
                    && byId(titleId) instanceof TextView && item.title.contentEquals(((TextView) byId(titleId)).getText()));
            await(item.type + " save action is available", () -> measured(byId(R.id.save_button)));
            await(item.type + " primary action measured", () -> measured(text(activityRoot(), primary)));
            require(item.type + " heading inside content width",
                    () -> withinX(byId(titleId), byId(R.id.main_content)));
            require(item.type + " cover is center aligned and has the correct aspect class", () -> {
                Rect cover = screenBounds(byId(R.id.detail_cover));
                Rect header = screenBounds(byId(R.id.detail_header));
                int tolerance = Math.max(1, host.dp(1));
                if (Math.abs(header.centerX() - cover.centerX()) > tolerance
                        || cover.width() <= 0 || !withinX(byId(R.id.detail_cover), byId(R.id.detail_header))) {
                    return false;
                }
                if ("movie".equals(item.type)) return Math.abs(cover.width() - header.width()) <= tolerance;
                // The bundled print edition of «Кавказский пленник» has 384 × 540 px artwork.
                if ("book".equals(item.type)) return byId(R.id.detail_cover) instanceof BookFigure
                        && Math.abs(cover.width() - Math.round(cover.height() * 384f / 540)) <= tolerance;
                return Math.abs(cover.width() - cover.height()) <= tolerance;
            });
            require(item.type + " action labels fit horizontally", () -> {
                View node = text(activityRoot(), primary);
                TextView label = findLabel(node, primary);
                if (label == null || label.getLayout() == null) return false;
                Layout layout = label.getLayout();
                return layout.getLineCount() == 1 && layout.getEllipsisCount(0) == 0;
            });
            require(item.type + " primary and favorite actions have separate hit regions", () -> {
                View action = clickable(text(activityRoot(), primary));
                View favorite = byId(R.id.save_button);
                return action != null && action.isEnabled() && favorite.isEnabled()
                        && withinX(action, activityRoot()) && withinX(favorite, activityRoot())
                        && !Rect.intersects(screenBounds(action), screenBounds(favorite));
            });
            boolean saved = read(() -> host.isSaved(item));
            tapId(R.id.save_button);
            await(item.type + " favorite tap changes persisted state", () -> host.isSaved(item) != saved);
            tapId(R.id.save_button);
            await(item.type + " favorite tap restores prior state", () -> host.isSaved(item) == saved);
            if ("movie".equals(item.type)) {
                ScrollView scroll = read(() -> (ScrollView) ((ViewGroup) byId(R.id.main_content)).getChildAt(0));
                int titleTop = read(() -> screenBounds(byId(R.id.detail_toolbar_title)).top);
                int actionTop = read(() -> screenBounds(byId(R.id.save_button)).top);
                boolean canScroll = read(() -> scroll.canScrollVertically(1));
                onMain(() -> scroll.scrollBy(0, host.dp(200)));
                if (canScroll) await("movie synopsis scrolls below pinned controls", () -> scroll.getScrollY() > 0);
                require("movie toolbar title and bottom action remain pinned", () -> {
                    View title = byId(R.id.detail_toolbar_title);
                    return Math.abs(screenBounds(title).top - titleTop) <= 1
                            && title.getScaleX() >= .699f && title.getScaleX() <= 1f
                            && screenBounds(byId(R.id.save_button)).top == actionTop;
                });
            }
            if ("track".equals(item.type)) {
                tapId(R.id.tab_books);
                await("Books tab selected", () -> byId(R.id.tab_books).isSelected());
                tapId(R.id.tab_home);
                await("returning to Home tab restores its detail", () -> routeItem(item));
            }
            if ("book".equals(item.type)) {
                checkBookCoverGeometry();
                swipeBook(true);
                await("swiping left centers the square audio edition", () -> {
                    View audio = description(activityRoot(), "Аудиоверсия");
                    return audio != null && audio.isSelected() && audio.getScaleX() == 1f
                            && audio.getWidth() == audio.getHeight()
                            && Math.abs(screenBounds(audio).centerX() - screenBounds(byId(R.id.detail_header)).centerX()) <= 1;
                });
                swipeBook(false);
                await("swiping right restores the text edition and its action", () ->
                        byId(R.id.detail_cover).isSelected() && byId(R.id.detail_cover).getScaleX() == 1f
                                && measured(text(activityRoot(), "Читать")));
            }
            tapText("movie".equals(item.type) ? "Закрыть" : "Назад");
            await(item.type + " returns to same Home", this::homeReady);
        }
        checkFilmAndSeries();
        passed.add(PromoGestureChecks.run(runner, host));
    }

    private void swipeBook(boolean left) {
        onMain(() -> reveal(byId(R.id.detail_header)));
        Rect area = read(() -> {
            Rect visible = new Rect();
            if (!byId(R.id.detail_header).getGlobalVisibleRect(visible)) throw new AssertionError("book pager clipped");
            return visible;
        });
        int startX = area.left + Math.round(area.width() * (left ? .78f : .22f));
        int endX = area.left + Math.round(area.width() * (left ? .22f : .78f));
        long down = SystemClock.uptimeMillis();
        for (int step = 0; step <= 8; step++) {
            int[] point = {startX + (endX - startX) * step / 8, area.centerY()};
            sendPointer(down, SystemClock.uptimeMillis(), step == 0 ? MotionEvent.ACTION_DOWN
                    : step == 8 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE, point);
            SystemClock.sleep(20);
        }
    }

    private boolean cinemaEdgeFades() {
        ViewGroup cover = (ViewGroup) byId(R.id.service_movie_cover);
        int w = cover.getWidth(), h = cover.getHeight();
        if (w < 1 || h < 2) return false;
        int[] visibility = new int[cover.getChildCount()];
        for (int i = 0; i < visibility.length; i++) {
            visibility[i] = cover.getChildAt(i).getVisibility();
            cover.getChildAt(i).setVisibility(View.INVISIBLE);
        }
        // The cover itself has an opaque #191919 base. Compare rendered white-stroke
        // intensity with the interior on the same surface; alpha stays 255 on both.
        Bitmap line = Bitmap.createBitmap(1, h, Bitmap.Config.ARGB_8888);
        try {
            Canvas sample = new Canvas(line);
            sample.save();
            sample.translate(-w / 2f, 0);
            cover.draw(sample);
            sample.restore();
            int base = Color.red(line.getPixel(0, h / 2));
            int top = Color.red(line.getPixel(0, 0)) - base;
            int bottom = Color.red(line.getPixel(0, h - 1)) - base;
            line.eraseColor(Color.TRANSPARENT);
            cover.draw(sample);
            int upperSide = Color.red(line.getPixel(0, h / 4)) - base;
            int lowerSide = Color.red(line.getPixel(0, h * 3 / 4)) - base;
            passed.add("Poster stroke RGB delta over base " + base + ": top=" + top
                    + ", quarter=" + upperSide + ", three_quarters=" + lowerSide + ", bottom=" + bottom);
            return top >= 8 && upperSide > lowerSide && lowerSide >= 0 && Math.abs(bottom) <= 2;
        } finally {
            for (int i = 0; i < visibility.length; i++) cover.getChildAt(i).setVisibility(visibility[i]);
            line.recycle();
        }
    }

    private void checkFilmAndSeries() {
        Catalog.Item film = fixture("kp-42664");
        onMain(() -> host.open(film));
        await("family film has year, cast, crew, and preview action", () -> routeItem(film)
                && measured(text(byId(R.id.movie_facts), "1973"))
                && measured(text(byId(R.id.movie_cast), "Александр Демьяненко"))
                && measured(text(byId(R.id.movie_crew), "Леонид Гайдай"))
                && shown(byId(R.id.movie_preview)));
        require("cast shelf reaches the title edge with 24 dp of the next actor visible", () -> {
            ViewGroup scroller = (ViewGroup) byId(R.id.movie_cast);
            Rect frame = screenBounds(scroller);
            if (frame.right != screenBounds(byId(R.id.detail_header)).right) return false;
            ViewGroup cards = (ViewGroup) scroller.getChildAt(0);
            for (int i = 0; i < cards.getChildCount(); i++) {
                Rect card = screenBounds(cards.getChildAt(i));
                if (card.left < frame.right && card.right > frame.right) {
                    return Math.abs(frame.right - card.left - host.dp(24)) <= 3;
                }
            }
            return screenBounds(cards.getChildAt(cards.getChildCount() - 1)).right <= frame.right;
        });
        tap(() -> clickable(text(byId(R.id.movie_cast), "Александр Демьяненко")), "cast credit");
        await("actor opens from the correct movie", () -> route() instanceof Catalog.Item
                && "Александр Демьяненко".equals(((Catalog.Item) route()).title));
        await("nested actor exposes the tab bar and a filmography row", () ->
                shown(byId(R.id.tab_bar)) && measured(text(activityRoot(), film.title)));
        tapId(R.id.tab_music);
        tapId(R.id.tab_home);
        await("returning to the tab restores its movie person stack", () -> route() instanceof Catalog.Item
                && "Александр Демьяненко".equals(((Catalog.Item) route()).title));
        tapText(film.title);
        await("filmography row opens a full-screen film above the actor", () -> routeItem(film)
                && !shown(byId(R.id.tab_bar)));
        tapText("Закрыть");
        await("closing nested film dismisses one layer", () -> route() instanceof Catalog.Item
                && "Александр Демьяненко".equals(((Catalog.Item) route()).title));
        runner.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        await("actor returns to movie", () -> routeItem(film));
        tapText("Закрыть");
        await("movie closes", this::homeReady);

        Catalog.Item show = fixture("kp-2000461");
        onMain(() -> host.open(show));
        await("series lists season one and two separate episode targets", () -> {
            if (!routeItem(show) || !measured(text(byId(R.id.movie_seasons), "Сезон 1"))) return false;
            ViewGroup scroller = (ViewGroup) byId(R.id.movie_episodes);
            if (scroller == null || scroller.getChildCount() == 0) return false;
            ViewGroup episodes = (ViewGroup) scroller.getChildAt(0);
            return episodes.getChildCount() >= 2 && episodes.getChildAt(0).isClickable()
                    && episodes.getChildAt(1).isClickable()
                    && !TextUtils.equals(episodes.getChildAt(0).getContentDescription(), episodes.getChildAt(1).getContentDescription());
        });
        tapText("Сезоны и эпизоды");
        await("episode list keeps the bottom tabs", () -> routeTag(show.title) && shown(byId(R.id.tab_bar)));
        tapId(R.id.tab_collection);
        tapId(R.id.tab_home);
        await("switching tabs restores the episode list", () -> routeTag(show.title) && shown(byId(R.id.tab_bar)));
        runner.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        await("back from the episode list restores its series", () -> routeItem(show));
        Catalog.Item episode = fixture("kp-2000461-s1e2");
        onMain(() -> {
            HorizontalScrollView strip = (HorizontalScrollView) byId(R.id.movie_episodes);
            View tile = clickable(text(strip, episode.title));
            reveal(tile);
            strip.scrollTo(tile.getLeft(), 0);
        });
        tap(() -> clickable(text(byId(R.id.movie_episodes), episode.title)), "second episode");
        MediaController player;
        try {
            java.lang.reflect.Field field = MainActivity.class.getDeclaredField("media");
            field.setAccessible(true);
            player = (MediaController) field.get(host);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError("Episode player is unavailable", error);
        }
        await("second episode opens as the current player item", () -> {
            Catalog.Item playing = player.current();
            return !host.hasWindowFocus() && playing != null && episode.key().equals(playing.key())
                    && episode.title.equals(playing.title) && player.isPlaying();
        });
        runner.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        await("closing episode player restores the same series", () -> host.hasWindowFocus() && routeItem(show));
        tapText("Закрыть");
        await("series returns to Home", this::homeReady);
    }

    private void checkBookCoverGeometry() {
        // SwiftUI's three reference figures have 12, 16 and 20 pt left spines respectively.
        int[][] sizes = {{114, 12}, {159, 16}, {192, 20}};
        for (int[] size : sizes) {
            require("LTR book at " + size[0] + " dp has a dark left spine and rounded right corners", () -> {
                int height = host.dp(size[0]);
                int width = Math.round(height * 2f / 3);
                View paper = new View(host);
                paper.setBackgroundColor(Color.WHITE);
                BookFigure cover = new BookFigure(host, paper);
                cover.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                cover.layout(0, 0, width, height);
                Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                try {
                    cover.draw(new Canvas(bitmap));
                    int middle = Color.red(bitmap.getPixel(width / 2, height / 2));
                    int spine = Color.red(bitmap.getPixel(Math.round(host.dp(size[1]) * .3462f), height / 2));
                    return Color.alpha(bitmap.getPixel(1, 1)) > 200
                            && Color.alpha(bitmap.getPixel(width - 2, 1)) < 32
                            && middle - spine >= 16
                            && Math.abs(middle - Color.red(bitmap.getPixel(host.dp(size[1]) + 1, height / 2))) <= 2;
                } finally {
                    bitmap.recycle();
                }
            });
        }
    }

    private Catalog.Item fixture(String id) {
        for (Catalog.Item item : new Catalog(runner.getTargetContext()).local()) {
            if (item.id.equals(id)) return item;
        }
        throw new AssertionError("missing offline fixture " + id);
    }

    private static Catalog.Item marker(String mode) {
        return new Catalog.Item("qa-isolation-" + mode, "track", "QA " + mode, "", "", "", "", "");
    }

    private boolean homeReady() {
        return host != null && !host.isFinishing() && !host.isDestroyed() && host.hasWindowFocus()
                && shown(byId(R.id.home_lumen)) && !developerVisible() && !splashVisible(activityRoot());
    }

    private static boolean splashVisible(View root) {
        if (root instanceof LaunchArtwork && root.isShown()) return true;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                if (splashVisible(group.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private boolean developerVisible() {
        Dialog dialog = host == null ? null : host.developerDialog;
        return dialog != null && dialog.isShowing() && dialog.getWindow() != null;
    }

    private View activeRoot() {
        return developerVisible() ? host.developerDialog.getWindow().getDecorView() : activityRoot();
    }

    private View activityRoot() { return host.getWindow().getDecorView(); }
    private View byId(int id) { return activityRoot().findViewById(id); }

    private boolean searchStatusIs(String expected) {
        View status = byId(R.id.search_status);
        return shown(status) && expected.equals(status.getTag());
    }

    private Object route() {
        ViewGroup screen = host.findViewById(R.id.main_content);
        return screen.getChildCount() == 0 ? null : screen.getChildAt(0).getTag();
    }

    private boolean routeTag(String expected) { return expected.equals(route()); }

    private boolean routeItem(Catalog.Item item) {
        Object route = route();
        return route instanceof Catalog.Item && item.key().equals(((Catalog.Item) route).key());
    }

    private void tapText(String label) {
        tap(() -> clickable(text(activeRoot(), label)), label);
    }

    private void tapId(int id) {
        tap(() -> byId(id), runner.getTargetContext().getResources().getResourceEntryName(id));
    }

    private void tapHomeAfterSearch() {
        await("collection is focused and Home is above the system keyboard", () -> {
            View decor = activityRoot(), home = byId(R.id.tab_home);
            if (!decor.hasWindowFocus() || !shown(home)
                    || byId(R.id.main_content).findViewWithTag(CollectionView.Section.CINEMA) == null) return false;
            android.view.WindowInsets insets = decor.getRootWindowInsets();
            if (android.os.Build.VERSION.SDK_INT >= 30 && (insets == null
                    || insets.isVisible(android.view.WindowInsets.Type.ime()))) return false;
            Rect visible = new Rect();
            decor.getWindowVisibleDisplayFrame(visible);
            Rect bounds = screenBounds(home);
            return visible.contains(bounds.centerX(), bounds.centerY());
        });
        android.app.UiAutomation automation = runner.getUiAutomation();
        android.accessibilityservice.AccessibilityServiceInfo service = automation.getServiceInfo();
        service.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                | android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        automation.setServiceInfo(service);
        String packageName = host.getPackageName();
        String id = host.getResources().getResourceName(R.id.tab_home);
        long deadline = SystemClock.uptimeMillis() + 12000;
        String diagnostic = "";
        do {
            android.view.accessibility.AccessibilityNodeInfo root = automation.getRootInActiveWindow();
            Rect home = new Rect();
            if (root != null && packageName.contentEquals(root.getPackageName())) {
                for (android.view.accessibility.AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByViewId(id)) {
                    if (node.isVisibleToUser() && node.isClickable()) node.getBoundsInScreen(home);
                    node.recycle();
                }
            }
            if (root != null) root.recycle();
            boolean keyboardCoversHome = false;
            StringBuilder windows = new StringBuilder();
            for (android.view.accessibility.AccessibilityWindowInfo window : automation.getWindows()) {
                Rect area = new Rect();
                window.getBoundsInScreen(area);
                windows.append(window.getType()).append('=').append(area.toShortString()).append(' ');
                if (window.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
                        && area.contains(home.centerX(), home.centerY())) keyboardCoversHome = true;
                window.recycle();
            }
            Rect nativeHome = read(() -> screenBounds(byId(R.id.tab_home)));
            android.graphics.Point real = new android.graphics.Point();
            host.getWindowManager().getDefaultDisplay().getRealSize(real);
            diagnostic = "Home=" + home.toShortString() + " native=" + nativeHome.toShortString()
                    + " display=" + real + " windows=" + windows.toString().trim();
            if (!home.isEmpty() && !keyboardCoversHome && nativeHome.contains(home.centerX(), home.centerY())) {
                String geometry = diagnostic;
                String command = "input tap " + home.centerX() + " " + home.centerY();
                try (android.os.ParcelFileDescriptor fd = automation.executeShellCommand(command);
                     java.io.InputStream output = new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)) {
                    while (output.read() != -1) { /* Shell input returns when the injected tap completes. */ }
                } catch (java.io.IOException failure) { throw new AssertionError(geometry, failure); }
                await("Home opens after a system tap; " + geometry, this::homeReady);
                return;
            }
            SystemClock.sleep(75);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("No unobstructed Home tab in the active accessibility window; " + diagnostic);
    }

    private void tap(Supplier<View> query, String name) {
        await("measured tap target " + name, () -> measured(query.get()));
        onMain(() -> reveal(query.get()));
        int[] point = read(() -> {
            View view = query.get();
            Rect local = new Rect();
            if (!view.getLocalVisibleRect(local)) throw new AssertionError("target is clipped: " + name);
            int[] xy = new int[2];
            view.getLocationOnScreen(xy);
            local.offset(xy[0], xy[1]);
            ScrollView scroller = scrollParent(view);
            if (scroller != null && !local.intersect(touchViewport(scroller))) {
                throw new AssertionError("tap target is behind screen controls: " + name + " " + local);
            }
            return new int[]{local.centerX(), local.centerY()};
        });
        long start = SystemClock.uptimeMillis();
        sendPointer(start, start, MotionEvent.ACTION_DOWN, point);
        sendPointer(start, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, point);
        // The action may start an indefinite animator. Flush pending input through the UI
        // queue; callers wait for the destination view or the specific asserted state.
        runner.runOnMainSync(() -> { });
    }

    private void sendPointer(long start, long when, int action, int[] point) {
        MotionEvent event = MotionEvent.obtain(start, when, action, point[0], point[1], 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            runner.sendPointerSync(event);
        } finally {
            event.recycle();
        }
    }

    private static void reveal(View target) {
        ScrollView scroll = scrollParent(target);
        if (scroll == null) return;
        Rect viewport = touchViewport(scroll);
        int center = screenBounds(target).centerY();
        int pad = Math.min(viewport.height() / 3,
                Math.round(160 * scroll.getResources().getDisplayMetrics().density));
        if (center < viewport.top + pad || center > viewport.bottom - pad) {
            scroll.scrollBy(0, center - viewport.centerY());
        }
    }

    private static ScrollView scrollParent(View target) {
        for (View parent = target; parent != null; parent =
                parent.getParent() instanceof View ? (View) parent.getParent() : null) {
            if (parent instanceof ScrollView) return (ScrollView) parent;
        }
        return null;
    }

    private static Rect touchViewport(ScrollView scroll) {
        Rect viewport = screenBounds(scroll);
        View action = scroll.getRootView().findViewById(R.id.action_bar);
        if (action != null && action.isShown() && action.getHeight() > 0) {
            int overlayTop = screenBounds(action).top;
            if (overlayTop > viewport.top) viewport.bottom = Math.min(viewport.bottom, overlayTop);
        }
        return viewport;
    }

    private static boolean withinX(View child, View parent) {
        Rect a = screenBounds(child);
        Rect b = screenBounds(parent);
        return a.left >= b.left - 1 && a.right <= b.right + 1 && a.width() > 0;
    }

    private static Rect screenBounds(View view) {
        int[] xy = new int[2];
        view.getLocationOnScreen(xy);
        return new Rect(xy[0], xy[1], xy[0] + view.getWidth(), xy[1] + view.getHeight());
    }

    private static boolean measured(View view) {
        return view != null && view.isShown() && view.getWidth() > 0 && view.getHeight() > 0;
    }

    private static boolean shown(View view) { return measured(view) && view.getGlobalVisibleRect(new Rect()); }

    private static View clickable(View node) {
        while (node != null && !node.isClickable()) {
            node = node.getParent() instanceof View ? (View) node.getParent() : null;
        }
        return node;
    }

    private static View text(View view, String label) {
        if (view == null || !view.isShown()) return null;
        if (TextUtils.equals(view.getContentDescription(), label)
                || view instanceof TextView && TextUtils.equals(((TextView) view).getText(), label)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = text(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View description(View view, String label) {
        if (view == null || !view.isShown()) return null;
        if (TextUtils.equals(label, view.getContentDescription())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = description(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static TextView findLabel(View view, String label) {
        if (view instanceof TextView && TextUtils.equals(((TextView) view).getText(), label)) return (TextView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findLabel(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private <T> T read(Supplier<T> query) {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        runner.runOnMainSync(() -> {
            try {
                result.set(query.get());
            } catch (Throwable thrown) {
                error.set(thrown);
            }
        });
        if (error.get() != null) throw new AssertionError("UI query failed", error.get());
        return result.get();
    }

    private void onMain(Runnable action) { read(() -> { action.run(); return true; }); }

    private void require(String name, BooleanSupplier test) {
        if (!read(test::getAsBoolean)) throw new AssertionError(name);
        record(name);
    }

    private void record(String name) {
        android.util.Log.i("YapsQA", name);
        passed.add(name);
    }

    private void await(String name, BooleanSupplier test) {
        await(name, test, 22_000);
    }

    private void await(String name, BooleanSupplier test, long timeoutMs) {
        long until = SystemClock.elapsedRealtime() + timeoutMs;
        while (SystemClock.elapsedRealtime() < until) {
            if (read(test::getAsBoolean)) { record(name); return; }
            SystemClock.sleep(80);
        }
        throw new AssertionError("timed out: " + name);
    }

    @Override public void onActivityResumed(Activity activity) {
        if (activity instanceof MainActivity) host = (MainActivity) activity;
    }
    @Override public void onActivityCreated(Activity activity, Bundle state) {}
    @Override public void onActivityStarted(Activity activity) {}
    @Override public void onActivityPaused(Activity activity) {}
    @Override public void onActivityStopped(Activity activity) {}
    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
    @Override public void onActivityDestroyed(Activity activity) {}
}
