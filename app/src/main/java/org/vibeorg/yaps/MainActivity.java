package org.vibeorg.yaps;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

public final class MainActivity extends Activity {
    static final int BG = Color.BLACK;
    static final int PANEL = 0xff1f1f1f;
    static final int SUBTLE = 0x80ffffff;
    static final int INK = Color.WHITE;
    static final int ACCENT = 0xffd88dfc;

    private static final String[] TABS = BottomChromeView.TITLES;
    private static final String[] RATING_LABELS = {"Нет", "Норм", "Супер", "Шедевр"};
    private static final String[] RATING_IMAGES = {"emojiRateDislike", "emojiRateMeh",
            "emojiRateGood", "emojiRateLove"};
    private static final int CONTENT_LIMIT_DP = 1100;

    private final ExecutorService network = Executors.newFixedThreadPool(3);
    private final ExecutorService searchNetwork = Executors.newSingleThreadExecutor();
    // A user-selected document must open even when every catalogue fetch is waiting on a provider.
    private final ExecutorService imports = Executors.newSingleThreadExecutor();
    private final Artwork artwork = new Artwork();
    private static final class TabState {
        final ArrayDeque<View> stack = new ArrayDeque<>();
        View current;
    }
    private final TabState[] destinations = {
            new TabState(), new TabState(), new TabState(), new TabState(), new TabState()
    };
    private ArrayDeque<View> backStack = destinations[0].stack;
    private final Map<Integer, List<Catalog.Item>> feeds = new LinkedHashMap<>();
    private final boolean[] requestedFeeds = new boolean[TABS.length];
    private final long[] discoveryRetryAfter = new long[TABS.length];
    private ConnectivityManager.NetworkCallback discoveryConnectivity;
    private int feedGeneration;

    private Catalog catalog;
    private AppSession session;
    Dialog developerDialog;
    private boolean switchingMode;
    private Library library;
    private KinopoiskImportFlow kinoImport;
    private KinopoiskShare kinoShare;
    private MediaController media;
    private SharedPreferences preferences;
    private SearchRecents searchRecents;
    private BackdropSource screen;
    private ChromeFade toolbarFade;
    private LinearLayout toolbar;
    private LinearLayout movieBar;
    private ChromeFade movieBarFade;
    private BottomChromeView chrome;
    private int safeBottom;
    private int safeTop;
    private boolean referenceCapture;
    private String persistedChromeItem;
    private View currentView;
    private int tab;
    private int collectionShelf;
    private boolean collectionDirty;
    private Catalog.Shelf filmSuggestions;
    private int suggestionsGeneration;
    private boolean homeDirty;
    private Catalog.Item playingContainer;
    private Catalog.Item readerItem;
    private Dialog readerDialog;
    private String lastRecordedPlayback = "";
    private String lastHeard = "";
    private int artistPlayRequest;
    private OnBackInvokedCallback backCallback;

    @Override protected void onCreate(Bundle savedState) {
        Intent incoming = getIntent();
        boolean firstCreation = savedState == null;
        if (KinopoiskShare.incoming(incoming)) setIntent(new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN));
        referenceCapture = getIntent().hasExtra("qa_tab");
        session = new AppSession(this, referenceCapture, "regression".equals(getIntent().getStringExtra("qa_session")));
        if (savedState != null && !session.identity().equals(savedState.getString("session", ""))) savedState = null;
        super.onCreate(savedState);
        network.execute(session::pruneRetired);
        preferences = sessionPreferences("interface");
        searchRecents = new SearchRecents(preferences);
        catalog = new Catalog(this, sessionPreferences("catalog_providers"));
        String libraryNamespace = session.name("library");
        boolean fresh = !getSharedPreferences(libraryNamespace, MODE_PRIVATE).contains("recent");
        library = new Library(this, catalog, libraryNamespace, !isDemoMode());
        kinoImport = new KinopoiskImportFlow(this, catalog, library, imports);
        kinoShare = new KinopoiskShare(this, catalog, library, network);
        if (!isDemoMode() && (fresh || referenceCapture)) library.seedRecents(HomeFixture.recent(catalog));
        media = new MediaController(this, catalog, this::onPlaybackChanged);
        media.setPresentation(artwork, this::isSaved, this::toggleSaved);
        if (savedState != null) {
            tab = savedState.getInt("tab");
            collectionShelf = savedState.getInt("collectionShelf");
        } else if (getIntent().hasExtra("qa_tab")) {
            tab = Math.min(TABS.length - 1, Math.max(0, getIntent().getIntExtra("qa_tab", 0)));
        }
        backStack = destinations[tab].stack;
        safeBottom = dp(34);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        LinearLayout content = column();
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                int top = referenceTop(bars.top);
                updateInsets(bars.left, top, bars.right, referenceBottom(bars.bottom));
                content.setPadding(0, (detailAtPhysicalTop(currentView) || currentView instanceof ProfileView) ? 0 : top, 0, ime.bottom);
                return WindowInsets.CONSUMED;
            }
            int bottom = insets.getStableInsetBottom();
            int interpretedIme = Math.max(0, insets.getSystemWindowInsetBottom() - bottom);
            int top = referenceTop(insets.getSystemWindowInsetTop());
            updateInsets(insets.getSystemWindowInsetLeft(), top,
                    insets.getSystemWindowInsetRight(), referenceBottom(bottom));
            content.setPadding(0, (detailAtPhysicalTop(currentView) || currentView instanceof ProfileView) ? 0 : top, 0, interpretedIme);
            return insets.consumeSystemWindowInsets();
        });

        toolbar = row();
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(16), 0, dp(16), 0);
        screen = new BackdropSource(this);
        screen.setId(R.id.main_content);
        content.addView(screen, new LinearLayout.LayoutParams(-1, 0, 1));
        chrome = new BottomChromeView(this, screen, this::showTab, () ->
                media.durationMs() > 0 ? (double) media.positionMs() / media.durationMs() : 0);
        root.addView(chrome, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        movieBar = row();
        movieBar.setGravity(Gravity.CENTER_VERTICAL);
        movieBar.setVisibility(View.GONE);
        movieBarFade = new ChromeFade(this, false);
        movieBarFade.setVisibility(View.GONE);
        root.addView(movieBarFade, new FrameLayout.LayoutParams(-1, dp(180), Gravity.BOTTOM));
        root.addView(movieBar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        toolbarFade = ChromeFade.header(root, screen, dp(56));
        root.addView(toolbar, new FrameLayout.LayoutParams(-1, dp(56), Gravity.TOP));
        setContentView(root);
        kinoImport.restore(savedState);
        restoreChromeItem(fresh);
        show(tabView());
        loadTabFeed(tab);
        if (savedState == null && !referenceCapture) {
            View splash = new LaunchArtwork(this);
            root.addView(splash, new FrameLayout.LayoutParams(-1, -1));
            splash.postDelayed(() -> splash.animate().alpha(0).setDuration(450)
                    .withEndAction(() -> root.removeView(splash)).start(), 600);
        }
        if (savedState != null) {
            try {
                String collectionRoute = savedState.getString("collectionKind");
                if (collectionRoute != null) {
                    push(collectionSectionView(collectionRoute, tab == 0));
                }
                if (savedState.containsKey("filmNavigation")) {
                    restoreFilmNavigation(savedState.getParcelableArrayList("filmNavigation"));
                } else if (savedState.containsKey("detail")) {
                    showDetail(Catalog.Item.fromJson(
                            new org.json.JSONObject(savedState.getString("detail"))));
                    if (currentView instanceof MovieDetailView) ((MovieDetailView) currentView).restorePosition(savedState);
                    if (currentView instanceof BookDetailView) ((BookDetailView) currentView).restorePosition(savedState);
                }
                if (savedState.containsKey("reader")) {
                    read(Catalog.Item.fromJson(new org.json.JSONObject(savedState.getString("reader"))));
                }
            } catch (JSONException ignored) {
                // An invalid restored route leaves the selected tab visible.
            }
        }
        if (firstCreation) kinoShare.receive(incoming);
        else if (savedState != null) kinoShare.restore(savedState);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        kinoShare.receive(intent);
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (kinoImport != null) kinoImport.save(outState);
        if (kinoShare != null) kinoShare.save(outState);
        outState.putString("session", session.identity());
        outState.putInt("tab", tab);
        outState.putInt("collectionShelf", collectionShelf);
        View listRoute = currentView;
        if (listRoute == null || listRoute.getTag(R.id.collection_route) == null) {
            for (View ancestor : backStack) {
                if (ancestor.getTag(R.id.collection_route) != null) {
                    listRoute = ancestor;
                    break;
                }
            }
        }
        if (listRoute != null && listRoute.getTag(R.id.collection_route) instanceof String) {
            outState.putString("collectionKind", (String) listRoute.getTag(R.id.collection_route));
        }
        if (readerDialog != null && readerDialog.isShowing() && readerItem != null) {
            outState.putString("reader", readerItem.toJson().toString());
        }
        ArrayList<Bundle> filmPath = new ArrayList<>();
        for (java.util.Iterator<View> it = backStack.descendingIterator(); it.hasNext();) {
            appendFilmRoute(filmPath, it.next());
        }
        appendFilmRoute(filmPath, currentView);
        if (!filmPath.isEmpty()) outState.putParcelableArrayList("filmNavigation", filmPath);
        if (currentView != null && currentView.getTag() instanceof Catalog.Item) {
            Catalog.Item item = (Catalog.Item) currentView.getTag();
            outState.putString("detail", item.toJson().toString());
            if (currentView instanceof MovieDetailView) ((MovieDetailView) currentView).savePosition(outState);
            if (currentView instanceof BookDetailView) ((BookDetailView) currentView).savePosition(outState);
        }
    }

    private void appendFilmRoute(ArrayList<Bundle> path, View view) {
        if (view == null) return;
        Bundle frame = new Bundle();
        if (view instanceof SeriesEpisodesView && !path.isEmpty()) {
            ((SeriesEpisodesView) view).saveRoute(frame);
        } else if (view.getTag() instanceof Catalog.Item) {
            Catalog.Item item = (Catalog.Item) view.getTag();
            if (!(view instanceof MovieDetailView) && (path.isEmpty() || !EntityHeaderView.isFilmPerson(item))) {
                path.clear();
                return;
            }
            frame.putString("item", item.toJson().toString());
            if (view instanceof MovieDetailView) ((MovieDetailView) view).savePosition(frame);
            else frame.putInt("personScroll", view.getScrollY());
        } else {
            path.clear();
            return;
        }
        path.add(frame);
    }

    private void restoreFilmNavigation(ArrayList<Bundle> path) throws JSONException {
        if (path == null) return;
        Catalog.Item parent = null;
        for (Bundle frame : path) {
            if (frame.containsKey("episodeSeason") && currentView instanceof MovieDetailView) {
                ((MovieDetailView) currentView).restoreEpisodeList(frame);
            } else if (frame.containsKey("item")) {
                Catalog.Item item = Catalog.Item.fromJson(new org.json.JSONObject(frame.getString("item")));
                showDetail(item, parent != null && isVideo(parent) ? parent : null);
                if (currentView instanceof MovieDetailView) ((MovieDetailView) currentView).restorePosition(frame);
                else {
                    View saved = currentView;
                    saved.post(() -> saved.scrollTo(0, frame.getInt("personScroll")));
                }
                parent = item;
            }
        }
    }

    @Override protected void onStart() {
        super.onStart();
        if (isDemoMode()) {
            ConnectivityManager connectivity = getSystemService(ConnectivityManager.class);
            discoveryConnectivity = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network available) {
                    runOnUiThread(() -> {
                        if (discoveryConnectivity != this || switchingMode) return;
                        Arrays.fill(discoveryRetryAfter, 0);
                        loadTabFeed(tab);
                    });
                }
            };
            connectivity.registerDefaultNetworkCallback(discoveryConnectivity);
        }
    }

    @Override protected void onStop() {
        super.onStop();
        if (discoveryConnectivity != null) {
            getSystemService(ConnectivityManager.class).unregisterNetworkCallback(discoveryConnectivity);
            discoveryConnectivity = null;
        }
        if (media != null) media.pause();
    }

    @Override protected void onDestroy() {
        if (kinoImport != null) kinoImport.close();
        if (kinoShare != null) kinoShare.close();
        if (android.os.Build.VERSION.SDK_INT >= 33) updateBackCallback(false);
        if (developerDialog != null) developerDialog.dismiss();
        if (readerDialog != null) readerDialog.dismiss();
        if (media != null) media.close();
        network.shutdownNow();
        searchNetwork.shutdownNow();
        imports.shutdownNow();
        artwork.close();
        super.onDestroy();
    }

    public int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    public int chromeClearance() {
        return dp(BottomChromeView.BAR_HEIGHT + BottomChromeView.TAB_HEIGHT
                + BottomChromeView.GAP - BottomChromeView.DROP) + safeBottom;
    }

    int bottomSafeInset() { return safeBottom; }

    @Override protected void onRestoreInstanceState(Bundle savedState) {
        if (session.identity().equals(savedState.getString("session", ""))) super.onRestoreInstanceState(savedState);
    }

    boolean referenceState() { return referenceCapture && !isDemoMode(); }
    boolean isDemoMode() { return session.isDemo(); }
    CinemaFeed cinemaFeed() { return catalog.cinemaFeed(); }

    List<Catalog.Item> topBooks() {
        return ServiceView.rankedBooks(catalog.local(), feeds.getOrDefault(3, Collections.emptyList()));
    }

    Catalog.Shelf discoveryShelf(int service) { return catalog.discoveryShelf(service); }
    SharedPreferences sessionPreferences(String name) { return session.preferences(name); }

    void setDemoMode(boolean enabled) {
        if (enabled == isDemoMode() || switchingMode) return;
        if (!session.switchMode(enabled)) {
            message("Не удалось сохранить режим");
            return;
        }
        switchingMode = true;
        if (developerDialog != null) developerDialog.dismiss();
        recreate();
    }

    private void restoreChromeItem(boolean fresh) {
        String stored = preferences.getString("last_player", "");
        Catalog.Item selected = null;
        if (!referenceState() && !stored.isEmpty()) {
            try {
                selected = Catalog.Item.fromJson(new org.json.JSONObject(stored));
            } catch (JSONException ignored) {
                // Ignore an invalid route left by an older prototype.
            }
        }
        if (!isDemoMode() && (referenceCapture || (fresh && selected == null))) {
            selected = new Catalog.Item("my-vibe-t942505", "track", "Heaven or Las Vegas",
                    "Cocteau Twins", "", "", "", "https://www.deezer.com/track/942505");
        }
        if (selected != null) media.restorePaused(selected);
    }

    Catalog.Item chromeMusic() {
        Catalog.Item item = media.current();
        return item != null && !isVideo(item) ? item : null;
    }

    boolean chromeMusicPlaying() { return chromeMusic() != null && media.isPlaying(); }

    private boolean portraitPhone() {
        android.content.res.Configuration configuration = getResources().getConfiguration();
        return configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
                && configuration.smallestScreenWidthDp < 600;
    }

    private int referenceTop(int systemTop) {
        return portraitPhone() ? Math.max(systemTop, dp(62)) : systemTop;
    }

    private int referenceBottom(int systemBottom) {
        return portraitPhone() ? Math.max(systemBottom, dp(34)) : systemBottom;
    }

    private void updateInsets(int left, int top, int right, int bottom) {
        View root = (View) chrome.getParent();
        root.setPadding(left, 0, right, 0);
        safeBottom = bottom;
        safeTop = top;
        if (currentView instanceof ServiceView) extendServiceBackdrop(currentView);
        if (currentView instanceof ProfileView) ((ProfileView) currentView).setTopInset(top);
        toolbarFade.height(top + dp(56));
        chrome.setSafeBottom(bottom);
        FrameLayout.LayoutParams toolbarFrame = (FrameLayout.LayoutParams) toolbar.getLayoutParams();
        if (toolbarFrame.topMargin != top) {
            toolbarFrame.topMargin = top;
            toolbar.setLayoutParams(toolbarFrame);
        }
        movieBar.setPadding(dp(24), dp(12), dp(24), Math.max(dp(24), bottom));
        ViewGroup.LayoutParams fade = movieBarFade.getLayoutParams();
        int height = dp(52 + 12 + ChromeFade.BOTTOM_TAIL_DP) + Math.max(dp(24), bottom);
        if (fade.height != height) { fade.height = height; movieBarFade.setLayoutParams(fade); }
    }

    public void showTab(int index) {
        if (index < 0 || index >= TABS.length) return;
        hideKeyboard();
        if (tab == index && currentView != null) {
            if (!backStack.isEmpty()) {
                View root = backStack.peekLast();
                backStack.clear();
                show(tab == 0 || (tab == 4 && collectionDirty) ? tabView() : root);
            }
            scrollToTop(currentView);
            return;
        }
        tab = index;
        TabState state = destinations[tab];
        backStack = state.stack;
        View next = state.current;
        if (next == null || (tab == 4 && backStack.isEmpty() && collectionDirty)) next = tabView();
        if (tab == 0 && homeDirty && next instanceof HomeView && backStack.isEmpty() && state.current != null) {
            View refreshed = tabView();
            ((HomeView) refreshed).restorePositionFrom((HomeView) next);
            next = refreshed;
        }
        show(next);
        loadTabFeed(tab);
    }

    private boolean scrollToTop(View view) {
        if (view instanceof ScrollView) {
            ((ScrollView) view).smoothScrollTo(0, 0);
            return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (scrollToTop(group.getChildAt(i))) return true;
            }
        }
        return false;
    }

    public void showCollection(String kind) {
        String section = "movie".equals(kind) ? "cinema" : "book".equals(kind) ? "books" : kind;
        push(collectionSectionView(section, true));
    }

    public void open(Catalog.Item item) {
        if (item == null) return;
        hideKeyboard();
        showDetail(item);
    }

    public void openRecent(Catalog.Item item) {
        if ("book".equals(item.type)) {
            read(item);
        } else if ("station".equals(item.type)) {
            List<Catalog.Item> tracks = catalog.children(item);
            if (tracks.isEmpty() && item.id.startsWith("artist-wave-")) {
                for (Catalog.Item station : catalog.local()) {
                    if (!"station".equals(station.type)) continue;
                    List<Catalog.Item> candidates = catalog.children(station);
                    if (!candidates.isEmpty()) {
                        tracks = candidates;
                        break;
                    }
                }
            }
            if (playableItems(tracks).isEmpty()) open(item);
            else play(item, tracks);
        } else if (isPlayable(item)) {
            play(item, Collections.emptyList());
        } else {
            open(item);
        }
    }

    void read(Catalog.Item item) {
        library.record(item);
        refreshHome();
        readerItem = item;
        readerDialog = ReaderScreen.show(this, catalog, item, artwork, this::isSaved, this::toggleSaved, media);
        chrome.setBook(item);
    }

    void showKinopoiskRatings() { push(new KinopoiskRatingsView(this, library, network)); }

    void chooseKinopoiskProfile(Runnable configure) { kinoImport.chooseProfile(configure); }

    void chooseKinopoiskFile() { kinoImport.choose(); }

    int importedRating(Catalog.Item item) { return library.importedRating(item); }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == KinopoiskImportFlow.PICK) kinoImport.result(result, data);
    }

    public boolean isSaved(Catalog.Item item) {
        return library.isSaved(item);
    }

    public boolean toggleSaved(Catalog.Item item) {
        boolean saved = library.toggleSaved(item);
        collectionDirty = true;
        homeDirty = true;
        if (saved) chrome.showPeek(item);
        onPlaybackChanged();
        return saved;
    }

    public View art(Catalog.Item item, float radiusDp) {
        String icon = "";
        if (item != null) {
            switch (item.type) {
                case "movie": case "series": case "episode": icon = "iconTrailerOutline"; break;
                case "book": icon = "iconBook"; break;
                case "person": case "artist": icon = "iconArtist"; break;
                case "playlist": icon = "iconList"; break;
                case "album": case "track": icon = "iconAlbum"; break;
            }
        }
        return makeArtwork(item == null ? "" : IosAssets.artworkKey(item),
                item == null ? "" : item.image, radiusDp, icon);
    }

    View profileAvatar(float radius) {
        if (!isDemoMode()) return exactArtwork("avatarProfile", radius);
        TextView initial = label("П", Math.max(12, radius * .78f), Color.WHITE, true);
        initial.setGravity(Gravity.CENTER);
        initial.setIncludeFontPadding(false);
        initial.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff8e5fc4, 0xff453567});
        background.setShape(GradientDrawable.OVAL);
        initial.setBackground(background);
        return initial;
    }

    void loadRemoteArtwork(String url, ImageView image) {
        artwork.load(url, image);
    }

    View exactArtwork(String key, float radiusDp) {
        return makeArtwork(key, "", radiusDp, "");
    }

    private View makeArtwork(String key, String url, float radiusDp, String placeholderIcon) {
        ImageView view = new ImageView(this);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        view.setBackground(shape(PANEL, radiusDp));
        view.setClipToOutline(true);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (key.isEmpty() && url.isEmpty() && placeholderIcon.isEmpty()) return view;
        view.addOnLayoutChangeListener((child, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            int width = r - l;
            int height = b - t;
            if (width <= 0 || height <= 0 || (view.getDrawable() != null
                    && width == oldR - oldL && height == oldB - oldT)) return;
            android.graphics.drawable.Drawable bundled =
                    IosAssets.image(this, key, Math.max(width, height));
            if (bundled != null) {
                view.setImageDrawable(bundled);
                // Small archived covers and same-title film stills give immediate offline artwork.
                // The catalog can replace them with a full-resolution poster when connected.
                if (key.startsWith("collection") || "mockChipMovieStill".equals(key) || "recentStill2000461".equals(key)) {
                    artwork.load(url, view);
                }
            }
            else {
                android.graphics.drawable.Drawable symbol = IosAssets.image(this, placeholderIcon);
                if (symbol != null) {
                    symbol.mutate().setTint(0xff8b8992);
                    int side = Math.min(dp(32), Math.min(width, height) / 2);
                    android.graphics.drawable.LayerDrawable placeholder = new android.graphics.drawable.LayerDrawable(
                            new android.graphics.drawable.Drawable[]{new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT), symbol});
                    placeholder.setLayerSize(0, width, height);
                    placeholder.setLayerSize(1, side, side);
                    placeholder.setLayerGravity(1, Gravity.CENTER);
                    view.setImageDrawable(placeholder);
                }
                artwork.load(url, view);
            }
        });
        return view;
    }

    private boolean detailAtPhysicalTop(View view) {
        return view != null && view.getTag() instanceof Catalog.Item;
    }

    FrameLayout overlayRoot() { return (FrameLayout) chrome.getParent(); }

    void frostOverlay(View target, float radiusDp, int tint, int stroke) {
        screen.glass(target, radiusDp, tint, stroke);
    }

    int entitySafeTop() {
        return safeTop;
    }

    private void extendServiceBackdrop(View view) {
        boolean extend = view instanceof ServiceView && ((ServiceView) view).drawsPromoUnderStatusBar();
        screen.setClipChildren(!extend);
        ViewGroup content = (ViewGroup) screen.getParent();
        content.setClipToPadding(!extend);
        content.setClipChildren(!extend);
        if (!extend) return;
        // Keep the screen's layout origin at the safe area for hit targets and chrome.
        // Only the service drawing surface grows upward behind Android's transparent status bar.
        FrameLayout.LayoutParams frame = (FrameLayout.LayoutParams) view.getLayoutParams();
        if (frame.topMargin != -safeTop) {
            frame.topMargin = -safeTop;
            view.setLayoutParams(frame);
        }
        ((ServiceView) view).setStatusInset(safeTop);
    }

    private void show(View view) {
        if (currentView != view) artistPlayRequest++;
        screen.removeAllViews();
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
        FrameLayout.LayoutParams centered = new FrameLayout.LayoutParams(
                Math.min(dp(CONTENT_LIMIT_DP), getResources().getDisplayMetrics().widthPixels),
                -1, Gravity.CENTER_HORIZONTAL);
        // MATCH_PARENT lets system bar and display cutout insets win in landscape.
        if (getResources().getConfiguration().screenWidthDp <= CONTENT_LIMIT_DP) centered.width = -1;
        boolean top = backStack.isEmpty();
        Object route = view.getTag();
        boolean search = "Поиск".equals(route) || "История поиска".equals(route);
        boolean settingsPage = view.getId() == R.id.settings_page;
        boolean overlay = "Профиль".equals(route) || settingsPage || "Онлайн-каталоги".equals(route);
        Catalog.Item detail = route instanceof Catalog.Item ? (Catalog.Item) route : null;
        boolean film = detail != null && isVideo(detail);
        if (!top && route instanceof String && !search && !settingsPage && !"Профиль".equals(route)) {
            centered.topMargin = dp(56);
        }
        screen.addView(view, centered);
        extendServiceBackdrop(view);
        View content = (View) screen.getParent();
        content.setPadding(0, detail == null && !(view instanceof ProfileView) ? safeTop : 0, 0, content.getPaddingBottom());
        if (view instanceof ProfileView) ((ProfileView) view).setTopInset(safeTop);
        chrome.followScroll(view);
        toolbarFade.bind(view);
        currentView = view;
        destinations[tab].current = view;
        chrome.setVisibility(search || overlay || film ? View.GONE : View.VISIBLE);
        movieBar.setVisibility(film ? View.VISIBLE : View.GONE);
        movieBarFade.setVisibility(movieBar.getVisibility());
        movieBarFade.bind(film ? view : null);
        if (!film) movieBar.removeAllViews();
        if (film) {
            renderMovieBar(detail);
            screen.bindGlassIn(movieBar);
        }
        chrome.setTab(tab);
        renderToolbar(top || search || settingsPage || "Профиль".equals(route));
        if (android.os.Build.VERSION.SDK_INT >= 33) updateBackCallback(!top || tab != 0);
    }

    void push(View view) {
        if (currentView != null) {
            if (backStack.size() == 6) {
                // Keep the tab root and discard the least recent detail when nesting is deep.
                View tabRoot = backStack.removeLast();
                backStack.removeLast();
                backStack.addLast(tabRoot);
            }
            backStack.push(currentView);
        }
        show(view);
    }

    @TargetApi(33)
    private void updateBackCallback(boolean intercept) {
        if (intercept && backCallback == null) {
            backCallback = this::goBack;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        } else if (!intercept && backCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
            backCallback = null;
        }
    }

    @SuppressLint("GestureBackNavigation") // Legacy devices. API 33+ uses the platform dispatcher.
    @Override public void onBackPressed() {
        if (backStack.isEmpty() && tab == 0) super.onBackPressed();
        else goBack();
    }

    private void goBack() {
        if (currentView instanceof SearchView && ((SearchView) currentView).collapseExpandedSection()) return;
        if (backStack.isEmpty()) {
            showTab(0);
            return;
        }
        hideKeyboard();
        View previous = backStack.pop();
        if (backStack.isEmpty() && ((tab == 4 && collectionDirty) || (tab == 0 && homeDirty))) {
            View refreshed = tabView();
            if (refreshed instanceof HomeView && previous instanceof HomeView) {
                ((HomeView) refreshed).restorePositionFrom((HomeView) previous);
            }
            previous = refreshed;
        } else if (collectionDirty && previous.getTag(R.id.collection_route) instanceof String) {
            int offset = previous.getScrollY();
            View list = collectionSectionView((String) previous.getTag(R.id.collection_route), tab == 0);
            list.post(() -> list.scrollTo(0, offset));
            previous = list;
        }
        show(previous);
    }

    private void renderToolbar(boolean hidden) {
        toolbar.removeAllViews();
        toolbar.setVisibility(hidden ? View.GONE : View.VISIBLE);
        toolbarFade.setVisibility(hidden ? View.GONE : View.VISIBLE);
        if (hidden) return;
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        boolean entity = detailAtPhysicalTop(currentView);
        toolbar.setBackgroundColor(Color.TRANSPARENT);
        FrameLayout.LayoutParams frame = (FrameLayout.LayoutParams) toolbar.getLayoutParams();
        frame.height = dp(56);
        frame.width = Math.min(getResources().getDisplayMetrics().widthPixels, dp(CONTENT_LIMIT_DP));
        frame.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        toolbar.setLayoutParams(frame);
        if (entity) {
            Catalog.Item item = (Catalog.Item) currentView.getTag();
            EntityHeaderView.bindToolbar(this, toolbar, (ScrollView) currentView, item,
                    detailButton("", "iconDropleft", "Назад", 40, false, this::goBack),
                    detailButton("", "iconShare", "Поделиться", 40, false, () -> share(item)),
                    detailButton("", "iconCross", "Закрыть", 40, false, this::goBack));
            if ("book".equals(item.type)) {
                addDetailControl(toolbar, favoriteControl(item, "", 40), 40, 4);
                addDetailControl(toolbar, detailButton("", "iconShare", "Поделиться", 40, false,
                        () -> share(item)), 40, 4);
                addDetailControl(toolbar, detailButton("", "iconMore", "Ещё", 40, false, () ->
                        new AlertDialog.Builder(this).setTitle(item.title)
                                .setItems(new String[]{isSaved(item) ? "Убрать из Моего" : "Сохранить", "Поделиться"},
                                        (dialog, choice) -> {
                                            if (choice == 0) {
                                                toggleSaved(item);
                                                renderToolbar(false);
                                            } else share(item);
                                        }).show()), 40, 4);
            }
            screen.bindGlassIn(toolbar);
            return;
        }
        FrameLayout back = new IosShelfUi(this).backButton(this::goBack);
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));
        screen.bindGlassIn(toolbar);
        if (currentView.getTag() instanceof String && !"Профиль".equals(currentView.getTag())) {
            TextView heading = label((String) currentView.getTag(), 18, INK, true);
            heading.setSingleLine(true);
            heading.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams fill = new LinearLayout.LayoutParams(0, -2, 1);
            fill.leftMargin = dp(12);
            toolbar.addView(heading, fill);
        }
    }

    private View tabView() {
        List<Catalog.Item> mixed = mergedItems(catalog.local(), feeds.get(tab));
        switch (tab) {
            case 0:
                homeDirty = false;
                return HomeView.create(this, mixed, library.recent());
            case 4: return collectionView();
            default:
                ServiceView service = ServiceView.create(this, tab, mixed, library.recent(),
                        this::openRecent, this::showHomeProfile);
                service.updateOnline(feeds.getOrDefault(tab, Collections.emptyList()));
                service.updatePlayback(media.current(), media.isPlaying());
                return service;
        }
    }

    private void loadTabFeed(int index) {
        if (isDemoMode()) {
            if (index == 4 || getSystemService(ConnectivityManager.class).getActiveNetwork() == null) return;
            if (index == 0) {
                for (int service = 1; service <= 3; service++) refreshDiscovery(service);
            } else {
                refreshDiscovery(index);
            }
            return;
        }
        if (referenceCapture || index == 4 || requestedFeeds[index]) return;
        Catalog.Keys keys = catalog.getKeys();
        if (index != 1 && keys.kinopoisk.isEmpty() && keys.kinopoiskUnofficial.isEmpty() && keys.googleBooks.isEmpty()) return;
        if (getSystemService(ConnectivityManager.class).getActiveNetwork() == null) return;
        requestedFeeds[index] = true;
        network.submit(() -> {
            List<Catalog.Item> online = catalog.liveFeed(index);
            runOnUiThread(() -> {
                if (isDestroyed() || online.isEmpty()) return;
                feeds.put(index, online);
                TabState state = destinations[index];
                View root = state.stack.isEmpty() ? state.current : state.stack.peekLast();
                if (root instanceof ServiceView) {
                    ((ServiceView) root).updateOnline(online);
                } else if (index == tab && state.stack.isEmpty() && root instanceof HomeView) {
                    View refreshed = tabView();
                    ((HomeView) refreshed).restorePositionFrom((HomeView) root);
                    show(refreshed);
                }
                if (index == 3) refreshHome();
            });
        });
    }

    private void refreshDiscovery(int service) {
        long now = SystemClock.elapsedRealtime();
        if (requestedFeeds[service] || now < discoveryRetryAfter[service]) return;
        requestedFeeds[service] = true;
        discoveryRetryAfter[service] = now + 120_000;
        int generation = feedGeneration;
        network.execute(() -> {
            List<Catalog.Item> updated = catalog.refreshDiscovery(service);
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing() || switchingMode || generation != feedGeneration) return;
                requestedFeeds[service] = false;
                if (updated.isEmpty()) return;
                feeds.put(service, updated);
                TabState state = destinations[service];
                View root = state.stack.isEmpty() ? state.current : state.stack.peekLast();
                if (root instanceof ServiceView) ((ServiceView) root).updateOnline(updated);
                if (currentView instanceof SearchView) ((SearchView) currentView).refreshDiscovery();
                refreshHome();
            });
        });
    }

    private final CollectionView.ShelfState collectionUi = new CollectionView.ShelfState();

    private View collectionView() {
        collectionDirty = false;
        if (collectionShelf > 1) collectionShelf = 0;
        List<Catalog.Item> items = collectionShelfItems(collectionShelf);
        return new CollectionView(this, collectionShelf, items, library.recent(), ownPlaylists(), preferences,
                collectionUi, new CollectionView.Actions() {
                    @Override public void selectShelf(int selected) {
                        collectionShelf = selected;
                        show(collectionView());
                    }

                    @Override public void openSection(String kind) {
                        push(collectionSectionView(kind, false));
                    }

                    @Override public void openProfile() {
                        showHomeProfile();
                    }

                    @Override public void play(Catalog.Item item, List<Catalog.Item> queue) {
                        playSearchResult(item, queue);
                    }

                    @Override public void itemMenu(Catalog.Item item) {
                        collectionMenu(item, collectionShelf, () -> show(collectionView()));
                    }

                    @Override public boolean downloaded(Catalog.Item item) {
                        return library.isDownloaded(item) || (referenceState() && IosReferenceData.isDownload(item)
                                && !collectionUi.hiddenDemoDownloads.contains(item.key()));
                    }
                });
    }

    private List<Catalog.Item> collectionShelfItems(int shelf) {
        if (shelf == 1) {
            List<Catalog.Item> downloads = library.downloaded();
            return referenceState() ? IosReferenceData.downloads(catalog.local(), downloads,
                    collectionUi.hiddenDemoDownloads) : downloads;
        }
        List<Catalog.Item> favorites = library.saved();
        return referenceState() ? IosReferenceData.favorites(catalog.local(), favorites) : favorites;
    }

    private List<Catalog.Item> ownPlaylists() {
        List<Catalog.Item> own = new ArrayList<>();
        for (Catalog.Item item : library.saved()) {
            if ("playlist".equals(item.type) && item.id.startsWith("own-")) own.add(item);
        }
        return own;
    }

    private View collectionSectionView(String kind, boolean openedFromHome) {
        IosShelfUi ui = new IosShelfUi(this);
        LinearLayout content = ui.column();
        ScrollView view = new ScrollView(this);
        view.setVerticalScrollBarEnabled(false);
        view.setBackgroundColor(Color.BLACK);
        view.addView(content, new ScrollView.LayoutParams(-1, -2));
        content.setPadding(0, dp(8), 0, chromeClearance() + dp(16));
        String heading = "my_playlists".equals(kind) ? "Мои плейлисты" : CollectionView.Section.title(kind);
        view.setTag(heading);
        view.setTag(R.id.collection_route, kind);
        int shelf = openedFromHome ? 0 : collectionShelf;
        List<Catalog.Item> items = collectionShelfItems(shelf);
        Map<CollectionView.Section, List<Catalog.Item>> grouped = CollectionView.group(
                items, library.recent(), ownPlaylists(), shelf);
        List<Catalog.Item> shown = new ArrayList<>();
        if ("my_playlists".equals(kind)) {
            if (shelf == 0) shown.addAll(ownPlaylists());
            else shown.addAll(grouped.getOrDefault(CollectionView.Section.PLAYLISTS, Collections.emptyList()));
        } else if ("music".equals(kind)) {
            shown.addAll(grouped.getOrDefault(CollectionView.Section.TRACKS, Collections.emptyList()));
        } else {
            for (CollectionView.Section type : CollectionView.Section.values()) {
                if (type.id.equals(kind)) shown.addAll(grouped.getOrDefault(type, Collections.emptyList()));
            }
        }
        if ("cinema".equals(kind) && shelf == 0) {
            List<Catalog.Item> rated = ratedItems();
            if (!rated.isEmpty()) {
                ui.heading(content, "Мои оценки", null, 16, 12);
                for (Catalog.Item item : rated) addCollectionListRow(content, ui, item, rated, kind, openedFromHome);
            }
            if (!rated.isEmpty() && !shown.isEmpty()) ui.heading(content, "Буду смотреть", null, 16, 12);
        }
        if (content.getChildCount() == 0 && shown.isEmpty()) {
            TextView empty = ui.text("Здесь пока пусто", 15, IosShelfUi.SUBTITLE, false);
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            content.addView(empty, new LinearLayout.LayoutParams(-1, -2));
        }
        for (Catalog.Item item : shown) addCollectionListRow(content, ui, item, shown, kind, openedFromHome);
        return view;
    }

    private void addCollectionListRow(LinearLayout content, IosShelfUi ui, Catalog.Item item,
                                      List<Catalog.Item> queue, String kind, boolean openedFromHome) {
        LinearLayout row = ui.row();
        row.setPadding(dp(16), dp(8), dp(16), dp(8));
        int height = IosShelfUi.poster(item) ? 120 : 80;
        row.addView(ui.artwork(item, 80, height), new LinearLayout.LayoutParams(dp(80), dp(height)));
        LinearLayout names = ui.column();
        TextView name = ui.text(item.title, 18, Color.WHITE, true);
        ui.lines(name, 2);
        names.addView(name);
        if (!item.subtitle.isEmpty()) {
            TextView subtitle = ui.text(item.subtitle, 15, IosShelfUi.SUBTITLE, false);
            ui.lines(subtitle, 1);
            names.addView(subtitle);
        }
        LinearLayout.LayoutParams namesBox = new LinearLayout.LayoutParams(0, -2, 1);
        namesBox.leftMargin = dp(12);
        row.addView(names, namesBox);
        Runnable menu = () -> collectionMenu(item, openedFromHome ? 0 : collectionShelf,
                () -> show(collectionSectionView(kind, openedFromHome)));
        row.addView(ui.icon("iconMore", "Действия " + item.title, 40, 20, 0x99ffffff, menu));
        row.setOnClickListener(v -> {
            if ("track".equals(item.type)) playSearchResult(item, queue);
            else open(item);
        });
        row.setOnLongClickListener(v -> {
            menu.run();
            return true;
        });
        content.addView(row);
        ui.divider(content, 16, 16);
    }

    private void collectionMenu(Catalog.Item item, int shelf, Runnable refresh) {
        if (shelf == 1) {
            new AlertDialog.Builder(this).setTitle(item.title)
                    .setItems(new String[]{"Удалить загрузку"}, (dialog, option) -> {
                        if (referenceState() && !library.isDownloaded(item)) {
                            collectionUi.hiddenDemoDownloads.add(item.key());
                            refresh.run();
                        } else {
                            download(item, null);
                        }
                    })
                    .show();
            return;
        }
        boolean saved = isSaved(item);
        new AlertDialog.Builder(this).setTitle(item.title)
                .setItems(new String[]{saved ? "Убрать из Моего" : "Сохранить", "Поделиться"},
                        (dialog, choice) -> {
                            if (choice == 0) {
                                toggleSaved(item);
                                refresh.run();
                            } else {
                                share(item);
                            }
                        }).show();
    }

    private void showSearch() {
        SearchView page = new SearchView(this, catalog, searchRecents, searchNetwork,
                currentView, this::goBack, this::playSearchResult);
        push(page);
        page.focusQuery();
    }

    void playSearchResult(Catalog.Item item, List<Catalog.Item> results) {
        hideKeyboard();
        if (!isPlayable(item)) {
            open(item);
            return;
        }
        List<Catalog.Item> tracks = new ArrayList<>();
        for (Catalog.Item candidate : results) {
            if ("track".equals(candidate.type) && isPlayable(candidate)) tracks.add(candidate);
        }
        if (tracks.size() > 1) playChild(null, item, tracks);
        else play(item, Collections.emptyList());
    }

    private void showDetail(Catalog.Item item) {
        showDetail(item, null);
    }

    void showDetail(Catalog.Item item, Catalog.Item creditedFilm) {
        if ("book".equals(item.type)) {
            push(BookDetailView.create(this, catalog, network, item));
            return;
        }
        if (isVideo(item)) {
            push(new MovieDetailView(this, catalog, network, item));
            return;
        }
        LinearLayout page = column();
        ScrollView view = scroll(page);
        page.setPadding(0, 0, 0, chromeClearance() + dp(48));
        view.setVerticalScrollBarEnabled(false);
        view.setTag(item);
        List<Catalog.Item> bundled = catalog.bundledChildren(item);
        renderDetail(page, item, bundled);
        push(view);

        network.submit(() -> {
            Catalog.Item full = catalog.details(item);
            List<Catalog.Item> children = catalog.children(full);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                view.setTag(full);
                if (!sameContent(item, full) || !children.equals(bundled)) {
                    renderDetail(page, full, children);
                    if (currentView == view) {
                        renderToolbar(false);
                    }
                }
            });
            List<Catalog.Item> related = new ArrayList<>(catalog.related(full));
            boolean filmPerson = creditedFilm != null || EntityHeaderView.isFilmPerson(full);
            if (filmPerson) {
                for (Catalog.Item movie : FilmFacts.filmography(this, full, creditedFilm, catalog.local())) {
                    if (related.stream().noneMatch(entry -> entry.key().equals(movie.key()))) related.add(movie);
                }
            }
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                LinearLayout content = (LinearLayout) page.getChildAt(1);
                if (filmPerson) {
                    IosShelfUi ui = new IosShelfUi(this);
                    LinearLayout works = ui.column();
                    page.addView(works);
                    int count = 0;
                    for (Catalog.Item movie : related) {
                        if (!isVideo(movie)) continue;
                        CatalogResultRow.append(this, ui, works, movie, 2, () -> open(movie), null);
                        count++;
                    }
                    if (count == 0) body(content, "Фильмов не нашлось");
                } else if (!related.isEmpty()) new DetailSections(this).related(content, full, related);
            });
        });
    }

    private void renderDetail(LinearLayout page, Catalog.Item item,
                              List<Catalog.Item> children) {
        page.removeAllViews();
        page.addView(EntityHeaderView.create(this, item), new LinearLayout.LayoutParams(-1, -2));
        LinearLayout content = column();
        content.setPadding(dp(16), 0, dp(16), 0);
        page.addView(content, new LinearLayout.LayoutParams(-1, -2));
        if (!"person".equals(item.type)) {
            LinearLayout controls = row();
            controls.setId(R.id.detail_actions);
            controls.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams controlFrame = new LinearLayout.LayoutParams(-1, dp(40));
            controlFrame.topMargin = dp(12);
            controlFrame.bottomMargin = dp(24);
            content.addView(controls, controlFrame);
            if (isPlayable(item) || !playableItems(children).isEmpty()) {
                controls.addView(detailButton("Слушать", "iconPlay", "Слушать", 40, true,
                        () -> play(item, children)), new LinearLayout.LayoutParams(-2, dp(40)));
            }
            controls.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
            addDetailControl(controls, favoriteControl(item, "", 40), 40, 0);
            if (library.canDownload(item) || library.isDownloaded(item)) {
                addDetailControl(controls, downloadControl(item, 40), 40, 6);
            }
            addDetailControl(controls, detailButton("", "iconShare", "Поделиться", 40, false,
                    () -> share(item)), 40, 6);
        }
        if (!item.description.isEmpty()) body(content, item.description);
        if (!children.isEmpty()) {
            boolean numbered = item.type.equals("album") || item.type.equals("audiobook");
            if (!numbered) section(content, item.type.equals("artist") ? "Популярные треки" : "Треки");
            DetailSections sections = new DetailSections(this);
            for (int i = 0; i < children.size(); i++) {
                Catalog.Item child = children.get(i);
                View target = numbered ? sections.trackRow(child, i + 1, () -> share(child)) : itemRow(child);
                target.setOnClickListener(v -> {
                    if (isPlayable(child)) playChild(item, child, children);
                    else open(child);
                });
                content.addView(target);
            }
        }
    }

    View detailButton(String title, String icon, String action, int height, boolean accent, Runnable callback) {
        LinearLayout button = row();
        button.setGravity(Gravity.CENTER);
        int iconSize = height == 40 ? 20 : 24;
        if (!title.isEmpty()) {
            int iconInset = height == 52 ? 22 : height == 48 ? 20 : 16;
            int textInset = height == 52 ? 26 : height == 48 ? 24 : 20;
            button.setPaddingRelative(dp(iconInset), 0, dp(textInset), 0);
        }
        button.setBackground(accent ? new IosAccentDrawable(this)
                : new BottomChromeView.Glass(this, height / 2f, .08f, .67f));
        ImageView glyph = new ImageView(this);
        glyph.setScaleType(ImageView.ScaleType.FIT_CENTER);
        IosAssets.apply(glyph, icon);
        glyph.setColorFilter(INK);
        glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        button.addView(glyph, new LinearLayout.LayoutParams(dp(iconSize), dp(iconSize)));
        if (!title.isEmpty()) {
            TextView text = label(title, 15, INK, true);
            text.setSingleLine(true);
            text.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(-2, -2);
            frame.leftMargin = dp(height == 40 ? 6 : 8);
            button.addView(text, frame);
        }
        button.setContentDescription(action);
        button.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            callback.run();
        });
        return button;
    }

    View favoriteControl(Catalog.Item item, String visible, int height) {
        boolean selected = isSaved(item);
        String label = selected ? "Убрать из Моего" : (visible.isEmpty() ? "Сохранить" : visible);
        LinearLayout button = (LinearLayout) detailButton(visible, favoriteIcon(item, selected),
                label, height, false, () -> {});
        button.setId(R.id.save_button);
        button.setOnClickListener(v -> {
            boolean saved = toggleSaved(item);
            IosAssets.apply((ImageView) button.getChildAt(0), favoriteIcon(item, saved));
            button.setContentDescription(saved ? "Убрать из Моего" :
                    (visible.isEmpty() ? "Сохранить" : visible));
        });
        return button;
    }

    private String favoriteIcon(Catalog.Item item, boolean saved) {
        if (isVideo(item)) return saved ? "iconBookmarkFilled" : "iconBookmark";
        return saved ? "iconLiked" : "iconLove";
    }

    View downloadControl(Catalog.Item item, int height) {
        LinearLayout button = (LinearLayout) detailButton("", "iconDownload", downloadLabel(item),
                height, false, () -> {});
        ((ImageView) button.getChildAt(0)).setColorFilter(library.isDownloaded(item) ? ACCENT : INK);
        button.setOnClickListener(v -> download(item, button));
        return button;
    }

    void addDetailControl(LinearLayout row, View control, int size, int left) {
        LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(dp(size), dp(size));
        frame.leftMargin = dp(left);
        row.addView(control, frame);
    }

    Catalog.Item lastViewedEpisode(Catalog.Item series) {
        if (!"series".equals(series.type)) return null;
        String episodePrefix = series.id + "-s";
        for (Catalog.Item recent : library.recent()) {
            if ("episode".equals(recent.type) && recent.id.startsWith(episodePrefix)) return recent;
        }
        return null;
    }

    void updateMovieActions(MovieDetailView view) {
        if (currentView != view) return;
        renderMovieBar((Catalog.Item) view.getTag());
        renderToolbar(false);
    }

    private void renderMovieBar(Catalog.Item item) {
        movieBar.removeAllViews();
        Catalog.Item preview = currentView instanceof MovieDetailView ? ((MovieDetailView) currentView).previewItem() : item;
        String action = OpenMedia.videoActionLabel(preview);
        LinearLayout watch = (LinearLayout) detailButton("Смотреть", "iconPlay", action, 52, true, () -> {
            if (currentView instanceof MovieDetailView) ((MovieDetailView) currentView).watch();
        });
        watch.setId(R.id.movie_preview);
        View later = favoriteControl(item, "Позже", 52);
        boolean downloadable = library.canDownload(preview) || library.isDownloaded(preview);
        int unbounded = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        watch.measure(unbounded, unbounded);
        later.measure(unbounded, unbounded);
        int available = (movieBar.getWidth() == 0 ? getResources().getDisplayMetrics().widthPixels
                : movieBar.getWidth()) - movieBar.getPaddingLeft() - movieBar.getPaddingRight();
        int needed = watch.getMeasuredWidth() + later.getMeasuredWidth() + dp(8)
                + (downloadable ? dp(60) : 0);
        boolean compact = needed > available;
        if (compact) later = favoriteControl(item, "", 52);
        movieBar.addView(watch, new LinearLayout.LayoutParams(0, dp(52), 1));
        LinearLayout.LayoutParams laterFrame = new LinearLayout.LayoutParams(compact ? dp(52) : -2, dp(52));
        laterFrame.leftMargin = dp(8);
        movieBar.addView(later, laterFrame);
        if (downloadable) addDetailControl(movieBar, downloadControl(preview, 52), 52, 8);
    }

    void addRating(LinearLayout page, Catalog.Item item) {
        section(page, "Уже смотрели? Как вам?");
        LinearLayout row = row();
        LinearLayout.LayoutParams ratingFrame = new LinearLayout.LayoutParams(-1, dp(92));
        ratingFrame.topMargin = dp(16);
        ratingFrame.bottomMargin = dp(24);
        page.addView(row, ratingFrame);
        Runnable draw = new Runnable() {
            @Override public void run() {
                row.removeAllViews();
                int rating = preferences.getInt("rating:" + item.key(), -1);
                for (int i = 0; i < RATING_LABELS.length; i++) {
                    int option = i;
                    LinearLayout button = column();
                    button.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                    FrameLayout icon = new FrameLayout(MainActivity.this);
                    icon.setBackground(i == rating ? shape(INK, 26) :
                            new BottomChromeView.Glass(MainActivity.this, 26, .08f, .67f));
                    ImageView emoji = new ImageView(MainActivity.this);
                    IosAssets.apply(emoji, RATING_IMAGES[i]);
                    icon.addView(emoji, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
                    button.addView(icon, new LinearLayout.LayoutParams(dp(52), dp(52)));
                    TextView label = label(RATING_LABELS[i], 13, INK, true);
                    LinearLayout.LayoutParams labelFrame = new LinearLayout.LayoutParams(-2, -2);
                    labelFrame.topMargin = dp(8);
                    button.addView(label, labelFrame);
                    button.setSelected(i == rating);
                    button.setContentDescription(RATING_LABELS[i]);
                    button.setOnClickListener(v -> {
                        rate(item, rating == option ? -1 : option);
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                        run();
                    });
                    row.addView(button, new LinearLayout.LayoutParams(0, -1, 1));
                }
            }
        };
        draw.run();
    }

    private void rate(Catalog.Item item, int rating) {
        List<Catalog.Item> entries = ratedItems();
        entries.removeIf(entry -> entry.key().equals(item.key()));
        if (rating >= 0) entries.add(0, item);
        JSONArray array = new JSONArray();
        for (Catalog.Item entry : entries.subList(0, Math.min(entries.size(), 150))) {
            array.put(entry.toJson());
        }
        preferences.edit().putInt("rating:" + item.key(), rating)
                .putString("rated", array.toString()).apply();
        collectionDirty = true;
    }

    private List<Catalog.Item> ratedItems() {
        List<Catalog.Item> items = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(preferences.getString("rated", "[]"));
            for (int i = 0; i < array.length(); i++) {
                Catalog.Item entry = Catalog.Item.fromJson(array.getJSONObject(i));
                if (entry != null) items.add(entry);
            }
        } catch (JSONException ignored) {}
        return items;
    }

    private boolean sameContent(Catalog.Item before, Catalog.Item after) {
        return before.toJson().toString().equals(after.toJson().toString());
    }

    private String downloadLabel(Catalog.Item item) {
        if (library.isDownloaded(item)) return "Удалить загрузку";
        return isVideo(item) ? "Скачать фрагмент" : "Скачать";
    }

    private void download(Catalog.Item item, View target) {
        boolean removing = library.isDownloaded(item);
        if (target != null) {
            target.setEnabled(false);
            target.setContentDescription(removing ? "Удаляем…" : "Скачиваем…");
        }
        network.submit(() -> {
            String result;
            try {
                if (removing) library.removeDownload(item);
                else library.download(item);
                result = removing ? "Загрузка удалена" : "Готово. Доступно офлайн.";
            } catch (IOException failure) {
                result = "Операция не завершилась. Проверьте подключение и свободное место.";
            }
            String response = result;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                collectionDirty = true;
                if (target != null) {
                    target.setContentDescription(downloadLabel(item));
                    if (target instanceof LinearLayout) {
                        ImageView glyph = (ImageView) ((LinearLayout) target).getChildAt(0);
                        glyph.setColorFilter(library.isDownloaded(item) ? ACCENT : INK);
                    }
                    target.setEnabled(true);
                } else if (backStack.isEmpty() && tab == 4) show(tabView());
                message(response);
            });
        });
    }

    private List<Catalog.Item> playableItems(List<Catalog.Item> children) {
        List<Catalog.Item> queue = new ArrayList<>();
        for (Catalog.Item item : children) {
            if (isPlayable(item)) queue.add(library.playable(item));
        }
        return queue;
    }

    boolean isVideo(Catalog.Item item) {
        return "movie".equals(item.type) || "series".equals(item.type) || "episode".equals(item.type);
    }

    private boolean isPlayable(Catalog.Item item) {
        return isVideo(item) || !item.media.isEmpty() || library.isDownloaded(item)
                || ("track".equals(item.type) && item.id.matches("(track-|my-vibe-t)[0-9]+"));
    }

    void play(Catalog.Item item, List<Catalog.Item> children) {
        artistPlayRequest++;
        chrome.setBook(null);
        if (isPlayable(item)) {
            Catalog.Item playable = library.playable(item);
            if (toggleActiveAudio(playable)) return;
            lastRecordedPlayback = "";
            playingContainer = null;
            media.play(playable);
            if (isVideo(playable)) media.showPlayer();
        } else {
            List<Catalog.Item> queue = playableItems(children);
            if (queue.isEmpty()) return;
            playQueue(item, queue, 0);
        }
    }

    List<Catalog.Item> listeningHistory() { return library.heard(); }

    void loadRelatedMusicians(Catalog.Item artist, java.util.function.Consumer<List<Catalog.Item>> ready) {
        if (referenceCapture || getSystemService(ConnectivityManager.class).getActiveNetwork() == null) return;
        network.execute(() -> {
            List<Catalog.Item> entries = catalog.relatedMusicians(artist);
            if (entries.size() >= 4) runOnUiThread(() -> {
                if (!isDestroyed() && !switchingMode) ready.accept(entries);
            });
        });
    }

    void playArtistMix(Catalog.Item artist) {
        if (playingContainer != null && playingContainer.key().equals(artist.key()) && media.current() != null) {
            media.toggle();
            return;
        }
        final int request = ++artistPlayRequest;
        View origin = currentView;
        List<Catalog.Item> offline = new ArrayList<>();
        List<Catalog.Item> artistTracks = new ArrayList<>(catalog.bundledChildren(artist));
        for (Catalog.Item item : catalog.local()) {
            if (item.type.equals("track") && artist.title.equalsIgnoreCase(item.subtitle)) artistTracks.add(item);
        }
        for (Catalog.Item track : artistTracks) {
            Catalog.Item source = library.playable(track);
            if (source.media.startsWith("asset:///") || source.media.startsWith("file:")) offline.add(source);
        }
        if (!offline.isEmpty()) { playQueue(artist, offline, 0); return; }
        for (Catalog.Item track : catalog.local()) {
            if (track.type.equals("track") && track.media.startsWith("asset:///media/open/")) offline.add(track);
        }
        if (!offline.isEmpty()) Collections.rotate(offline, Math.floorMod(artist.id.hashCode(), offline.size()));
        Runnable fallback = () -> {
            if (isDestroyed() || switchingMode || request != artistPlayRequest || currentView != origin) return;
            if (offline.isEmpty()) { message("Нет доступных записей"); return; }
            message("Превью исполнителя недоступны. Играет офлайн-подборка");
            playQueue(artist, offline, 0);
        };
        ConnectivityManager connectivity = getSystemService(ConnectivityManager.class);
        NetworkCapabilities connection = connectivity == null ? null
                : connectivity.getNetworkCapabilities(connectivity.getActiveNetwork());
        if (connection == null) { fallback.run(); return; }
        // Captive portals and queued provider calls must not leave an explicit Play action waiting.
        origin.postDelayed(fallback, connection.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? 8000 : 2000);
        network.execute(() -> {
            List<Catalog.Item> queue = new ArrayList<>();
            for (Catalog.Item track : catalog.children(artist)) {
                Catalog.Item source = library.playable(track);
                if (!source.media.isEmpty()) queue.add(source);
            }
            runOnUiThread(() -> {
                if (isDestroyed() || switchingMode || request != artistPlayRequest || currentView != origin) return;
                origin.removeCallbacks(fallback);
                if (queue.isEmpty()) fallback.run();
                else playQueue(artist, queue, 0);
            });
        });
    }

    void playChild(Catalog.Item parent, Catalog.Item child, List<Catalog.Item> children) {
        List<Catalog.Item> queue = playableItems(children);
        for (int i = 0; i < queue.size(); i++) {
            if (child.key().equals(queue.get(i).key())) {
                playQueue(parent, queue, i);
                return;
            }
        }
    }

    private void playQueue(Catalog.Item parent, List<Catalog.Item> queue, int index) {
        artistPlayRequest++;
        chrome.setBook(null);
        Catalog.Item item = queue.get(index);
        if ((parent == null ? playingContainer == null : playingContainer != null
                && parent.key().equals(playingContainer.key())) && toggleActiveAudio(item)) return;
        lastRecordedPlayback = "";
        playingContainer = parent;
        media.playQueue(queue, index);
        if (isVideo(item)) media.showPlayer();
    }

    private boolean toggleActiveAudio(Catalog.Item item) {
        Catalog.Item current = media.current();
        if (current == null || isVideo(item) || !current.key().equals(item.key())
                || findViewById(R.id.mini_player) == null) return false;
        media.toggle();
        return true;
    }

    boolean isStationPlaying(Catalog.Item item) {
        return playingContainer != null && playingContainer.key().equals(item.key()) && media.isPlaying();
    }

    void openChromePlayer() {
        Catalog.Item current = media.current();
        if (current == null) return;
        media.showPlayer();
        if (isVideo(current) && !media.isPlaying()) media.play(current);
    }

    void showChromeSearch() { showSearch(); }

    void toggleChromePlayer() { media.toggle(); }

    void showHomeSettings() {
        if (!isDemoMode()) showDeveloperMenu();
    }

    void showDeveloperMenu() {
        if (developerDialog != null && developerDialog.isShowing()) return;
        developerDialog = DeveloperMenuView.show(this, library::clearRecent,
                () -> library.seedRecents(HomeFixture.recent(catalog)), this::refreshHome);
    }

    Catalog.Shelf personalFilms() {
        if (filmSuggestions != null) return filmSuggestions;
        filmSuggestions = KinopoiskFilms.EMPTY;
        if (library.hasKinopoiskData()) {
            int generation = suggestionsGeneration;
            network.execute(() -> {
                Catalog.Shelf matches = KinopoiskFilms.shelf(this, library, catalog);
                runOnUiThread(() -> {
                    if (generation != suggestionsGeneration || isDestroyed() || isFinishing() || switchingMode) return;
                    filmSuggestions = matches;
                    if (!matches.items.isEmpty()) refreshHome();
                });
            });
        }
        return filmSuggestions;
    }

    void kinopoiskImportChanged() {
        suggestionsGeneration++;
        filmSuggestions = null;
        collectionDirty = true;
        if (currentView instanceof CollectionView) show(collectionView());
        refreshHome();
    }

    private void refreshHome() {
        homeDirty = true;
        if (currentView instanceof HomeView) {
            HomeView previous = (HomeView) currentView;
            HomeView refreshed = (HomeView) tabView();
            refreshed.restorePositionFrom(previous);
            show(refreshed);
        }
    }

    void musicVolumeChanged() { media.refreshVolume(); }
    boolean stepChromeTrack(int direction) { return media.stepTrack(direction); }

    void showHomeProfile() { push(ProfileView.create(this, this::goBack, this::showSettings)); }

    private void onPlaybackChanged() {
        if (chrome == null || media == null || isDestroyed()) return;
        Catalog.Item item = media.current();
        boolean playing = media.isPlaying();
        if (item != null && !referenceState() && !item.key().equals(persistedChromeItem)) {
            persistedChromeItem = item.key();
            preferences.edit().putString("last_player", item.toJson().toString()).apply();
        }
        chrome.setPlayback(item, playing, item != null && isSaved(item));
        TabState home = destinations[0];
        View homeRoot = home.stack.isEmpty() ? home.current : home.stack.peekLast();
        if (homeRoot instanceof HomeView) ((HomeView) homeRoot).updateStationMotion();
        TabState music = destinations[1];
        View musicRoot = music.stack.isEmpty() ? music.current : music.stack.peekLast();
        boolean heardChanged = false;
        if (playing && item != null && "track".equals(item.type) && !item.key().equals(lastHeard)) {
            lastHeard = item.key();
            heardChanged = library.recordHeard(item);
        }
        if (musicRoot instanceof ServiceView) {
            ServiceView musicScreen = (ServiceView) musicRoot;
            musicScreen.updatePlayback(item, playing);
            if (heardChanged) musicScreen.refreshListeningHistory();
        }
        if (item != null && playing && !media.isQueueStep() && !item.key().equals(lastRecordedPlayback)) {
            lastRecordedPlayback = item.key();
            if (playingContainer != null && "station".equals(playingContainer.type)) library.record(playingContainer);
            else library.record(item, playingContainer);
            refreshHome();
        }
    }

    void share(Catalog.Item item) {
        String message = item.title + (item.subtitle.isEmpty() ? "" : " · " + item.subtitle)
                + (item.url.isEmpty() ? "" : "\n" + item.url);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain").putExtra(Intent.EXTRA_TEXT, message);
        startActivity(Intent.createChooser(send, "Поделиться"));
    }

    void openSource(String address) {
        Uri uri = Uri.parse(address);
        if (!"https".equalsIgnoreCase(uri.getScheme())) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException ignored) {
            message("Не найдено приложение для открытия ссылки.");
        }
    }

    private void showSettings() {
        push(SettingsMenuView.create(this, this::goBack, this::showDeveloperMenu, this::showCatalogSettings));
    }

    private void showCatalogSettings() {
        LinearLayout content = column();
        ScrollView view = scroll(content);
        view.setTag("Онлайн-каталоги");
        body(content, "Deezer работает без ключа. Для кино можно указать несколько ключей через запятую. "
                + "Google Books используется для поиска и описаний. Приложение хранит ключи на устройстве.");
        Catalog.Keys keys = catalog.getKeys();
        EditText kino = keyInput(content, "Ключи poiskkino.dev", keys.kinopoisk);
        EditText alt = keyInput(content, "Ключи Kinopoisk Unofficial", keys.kinopoiskUnofficial);
        EditText books = keyInput(content, "Ключ Google Books", keys.googleBooks);
        content.addView(button("Сохранить ключи", ACCENT, BG, () -> {
            catalog.setKeys(new Catalog.Keys(kino.getText().toString().trim(),
                    alt.getText().toString().trim(), books.getText().toString().trim()));
            feeds.clear();
            feedGeneration++;
            Arrays.fill(requestedFeeds, false);
            Arrays.fill(discoveryRetryAfter, 0);
            loadTabFeed(tab);
            hideKeyboard();
            message("Ключи сохранены");
        }), wrap());
        section(content, "История на устройстве");
        content.addView(button("Очистить историю", PANEL, INK,
                () -> new AlertDialog.Builder(this).setTitle("Очистить историю?")
                        .setMessage("Будут удалены недавние открытия и история поиска.")
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("Очистить", (dialog, which) -> {
                            library.clearRecent();
                            lastHeard = "";
                            homeDirty = true;
                            searchRecents.clear();
                            message("История очищена");
                        }).show()), wrap());
        push(view);
    }

    private EditText keyInput(LinearLayout content, String title, String value) {
        TextView label = label(title, 14, INK, true);
        label.setPadding(0, dp(10), 0, 0);
        content.addView(label);
        EditText field = input(title, true);
        field.setText(value);
        field.setContentDescription(title);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        content.addView(field, new LinearLayout.LayoutParams(-1, -2));
        return field;
    }

    private EditText input(String hint, boolean password) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setTextColor(INK);
        field.setHintTextColor(SUBTLE);
        field.setTextSize(16);
        field.setTypeface(IosAssets.text(this, false));
        field.setHint(hint);
        field.setMinHeight(dp(52));
        field.setPadding(dp(14), dp(8), dp(14), dp(8));
        field.setBackground(shape(PANEL, 13));
        field.setInputType(InputType.TYPE_CLASS_TEXT | (password
                ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_FLAG_CAP_SENTENCES));
        return field;
    }

    private void hideKeyboard() {
        View focused = getCurrentFocus();
        if (focused == null) return;
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(focused.getWindowToken(), 0);
        focused.clearFocus();
    }

    private void addItems(LinearLayout content, List<Catalog.Item> source, int limit) {
        for (int i = 0; i < Math.min(limit, source.size()); i++) {
            content.addView(itemRow(source.get(i)));
        }
    }

    private View itemRow(Catalog.Item item) {
        LinearLayout card = row();
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(8), dp(7), dp(10), dp(7));
        card.setMinimumHeight(dp(65));
        card.setBackground(ripple(PANEL, 14));
        LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(-1, -2);
        frame.bottomMargin = dp(6);
        card.setLayoutParams(frame);
        View thumbnail = "book".equals(item.type) ? new BookFigure(this, art(item, 0)) : art(item, 10);
        card.addView(thumbnail, new LinearLayout.LayoutParams(dp("book".equals(item.type) ? 32 : 48), dp(48)));
        LinearLayout text = column();
        LinearLayout.LayoutParams details = new LinearLayout.LayoutParams(0, -2, 1);
        details.leftMargin = dp(10);
        card.addView(text, details);
        TextView title = label(item.title, 16, INK, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(title);
        TextView subtitle = label(item.subtitle.isEmpty() ? typeName(item.type) : item.subtitle,
                13, SUBTLE, false);
        subtitle.setMaxLines(2);
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(subtitle);
        TextView chevron = label("›", 21, SUBTLE, false);
        chevron.setPadding(dp(6), 0, 0, 0);
        chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        card.addView(chevron);
        card.setOnClickListener(v -> open(item));
        return card;
    }

    private List<Catalog.Item> mergedItems(List<Catalog.Item> local, List<Catalog.Item> live) {
        if (live == null || live.isEmpty()) return local;
        Map<String, Catalog.Item> all = new LinkedHashMap<>();
        for (Catalog.Item item : live) all.put(item.key(), item);
        for (Catalog.Item item : local) all.putIfAbsent(item.key(), item);
        return new ArrayList<>(all.values());
    }

    private List<Catalog.Item> ofType(List<Catalog.Item> entries, String kind) {
        List<Catalog.Item> group = new ArrayList<>();
        for (Catalog.Item item : entries) {
            if (matchesKind(item, kind)) group.add(item);
        }
        return group;
    }

    private boolean matchesKind(Catalog.Item item, String kind) {
        if ("music".equals(kind)) {
            return Arrays.asList("track", "album", "playlist", "artist", "station").contains(item.type);
        }
        if ("cinema".equals(kind)) return isVideo(item);
        if ("books".equals(kind)) return "book".equals(item.type) || "audiobook".equals(item.type);
        return kind.equals(item.type);
    }

    private String typeName(String type) {
        switch (type) {
            case "movie": return "Фильм";
            case "series": return "Сериал";
            case "episode": return "Эпизод";
            case "book": return "Книга";
            case "audiobook": return "Аудиокнига";
            case "playlist": return "Плейлист";
            case "station": return "Станция";
            case "album": return "Альбом";
            case "artist": return "Исполнитель";
            case "person": return "Автор или актёр";
            default: return "Трек";
        }
    }

    private LinearLayout row() {
        return new LinearLayout(this);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private ScrollView scroll(LinearLayout content) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        int side = getResources().getConfiguration().screenWidthDp >= 600 ? 24 : 14;
        content.setPadding(dp(side), dp(10), dp(side), dp(22));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        return scroll;
    }

    private TextView label(String text, float sizeSp, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(color);
        label.setTextSize(sizeSp);
        label.setTypeface(bold && sizeSp >= 24
                ? IosAssets.display(this, true) : IosAssets.text(this, bold));
        label.setIncludeFontPadding(false);
        return label;
    }

    private TextView button(String text, int background, int foreground, Runnable action) {
        TextView button = label(text, 14, foreground, true);
        button.setMinHeight(dp(48));
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(10), dp(8), dp(10), dp(8));
        button.setBackground(ripple(background, 13));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private LinearLayout.LayoutParams wrap() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.bottomMargin = dp(6);
        return params;
    }

    private void addControl(LinearLayout row, TextView button) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.leftMargin = row.getChildCount() == 0 ? 0 : dp(5);
        params.bottomMargin = dp(6);
        row.addView(button, params);
    }

    private void title(LinearLayout parent, String text) {
        TextView title = label(text, 29, INK, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        title.setPadding(0, dp(8), 0, dp(8));
        parent.addView(title);
    }

    private void section(LinearLayout parent, String text) {
        TextView heading = label(text, 19, INK, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        heading.setPadding(0, dp(17), 0, dp(7));
        parent.addView(heading);
    }

    private void body(LinearLayout parent, String text) {
        TextView body = label(text, 16, SUBTLE, false);
        body.setLineSpacing(dp(3), 1);
        body.setPadding(0, 0, 0, dp(9));
        parent.addView(body);
    }

    private GradientDrawable shape(int color, float radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private RippleDrawable ripple(int color, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x33ffffff), shape(color, radius), null);
    }

    private void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }
}
