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

@dagger.hilt.android.AndroidEntryPoint
public final class MainActivity extends androidx.activity.ComponentActivity {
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
    private final ExecutorService trackDownloads = Executors.newSingleThreadExecutor();
    private TrackAutoDownloads smartDownloads;
    // A user-selected document must open even when every catalogue fetch is waiting on a provider.
    private final ExecutorService imports = Executors.newSingleThreadExecutor();
    @javax.inject.Inject Artwork artwork;
    @javax.inject.Inject CatalogFactory catalogFactory;
    private static final class TabState {
        final ArrayDeque<View> stack = new ArrayDeque<>();
        View current;
    }
    private final TabState[] destinations = {
            new TabState(), new TabState(), new TabState(), new TabState(), new TabState()
    };
    private ArrayDeque<View> backStack = destinations[0].stack;
    private final Map<Integer, List<Catalog.Item>> feeds = new LinkedHashMap<>();
    private Map<String, Catalog.Item> releaseArtwork;
    private List<Catalog.Item> indexedMusicFeed;
    private final boolean[] requestedFeeds = new boolean[TABS.length];
    private final long[] discoveryRetryAfter = new long[TABS.length];
    private ConnectivityManager.NetworkCallback discoveryConnectivity;
    private int feedGeneration;
    private final Map<String, List<Catalog.Item>> stationTracks = new LinkedHashMap<>();
    private final java.util.HashSet<String> fetchingStations = new java.util.HashSet<>();

    private Catalog catalog;
    private AppSession session;
    Dialog developerDialog;
    private boolean switchingMode;
    private static final String DEMO_COLLECTION_REQUEST = "pendingDemoCollection";
    private static final String PROCESS_INSTANCE = java.util.UUID.randomUUID().toString();
    private Library library;
    private KinopoiskImportFlow kinoImport;
    private KinopoiskShare kinoShare;
    private MediaController media;
    private SharedPreferences preferences;
    private SearchRecents searchRecents;
    String sessionSearchQuery = "";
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
    private Catalog.Item lastMusicContainer;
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
        boolean continuingTask = savedState != null && PROCESS_INSTANCE.equals(savedState.getString("processInstance"));
        session = new AppSession(this, referenceCapture,
                "regression".equals(getIntent().getStringExtra("qa_session")), !continuingTask);
        if (savedState != null && !session.identity().equals(savedState.getString("session", ""))) savedState = null;
        super.onCreate(savedState);
        if (savedState != null) sessionSearchQuery = savedState.getString("searchQuery", "");
        network.execute(session::pruneRetired);
        preferences = sessionPreferences("interface");
        searchRecents = new SearchRecents(preferences);
        catalog = catalogFactory.create(sessionPreferences("catalog_providers"), true);
        String libraryNamespace = session.name("library");
        boolean fresh = !getSharedPreferences(libraryNamespace, MODE_PRIVATE).contains("recent");
        library = new Library(this, catalog, libraryNamespace, !isDemoMode() && !usesPersonalCatalog());
        if (isPersonalMode()) {
            library.importStorefront(personalStorefront());
            importPersonalPositions();
        }
        smartDownloads = new TrackAutoDownloads(preferences, library, catalog, trackDownloads,
                this::autoDownloadNetworkAvailable, () -> runOnUiThread(() -> {
                    if (switchingMode || isDestroyed()) return;
                    if (tab == 4 && collectionShelf == 1) collectionReadingChanged();
                    else {
                        collectionDirty = true;
                        if (currentView instanceof CollectionPage) ((CollectionPage) currentView).refreshTrackActions();
                    }
                }));
        kinoImport = new KinopoiskImportFlow(this, catalog, library, imports);
        kinoShare = new KinopoiskShare(this, catalog, library, network);
        if (!usesPersonalCatalog() && !isDemoMode() && (fresh || referenceCapture)) library.seedRecents(HomeFixture.recent(catalog));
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
                content.setPadding(0, (detailAtPhysicalTop(currentView) || currentView instanceof SearchView || currentView instanceof ProfileView || hasCollectionCover(currentView)) ? 0 : top, 0, ime.bottom);
                return WindowInsets.CONSUMED;
            }
            int bottom = insets.getStableInsetBottom();
            int interpretedIme = Math.max(0, insets.getSystemWindowInsetBottom() - bottom);
            int top = referenceTop(insets.getSystemWindowInsetTop());
            updateInsets(insets.getSystemWindowInsetLeft(), top,
                    insets.getSystemWindowInsetRight(), referenceBottom(bottom));
            content.setPadding(0, (detailAtPhysicalTop(currentView) || currentView instanceof SearchView || currentView instanceof ProfileView || hasCollectionCover(currentView)) ? 0 : top, 0, interpretedIme);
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
        setContentView(new AppContent(this, root));
        kinoImport.restore(savedState);
        restoreChromeItem();
        show(tabView());
        loadTabFeed(tab);
        if (isDemoMode() && preferences.contains(DEMO_COLLECTION_REQUEST)) {
            applyDemoCollection(preferences.getString(DEMO_COLLECTION_REQUEST, ""));
        }
        if (savedState == null && !referenceCapture) {
            View splash = new LaunchArtwork(this);
            root.addView(splash, new FrameLayout.LayoutParams(-1, -1));
            splash.postDelayed(() -> splash.animate().alpha(0).setDuration(450)
                    .withEndAction(() -> root.removeView(splash)).start(), 600);
        }
        if (savedState != null) {
            try {
                ArrayList<String> collectionPath = savedState.getStringArrayList("collectionPath");
                if (collectionPath != null) {
                    for (String route : collectionPath) push(collectionSectionView(route, tab != 4));
                } else if (savedState.containsKey("collectionKind")) {
                    push(collectionSectionView(savedState.getString("collectionKind"), tab != 4));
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
        outState.putString("processInstance", PROCESS_INSTANCE);
        if (kinoImport != null) kinoImport.save(outState);
        if (kinoShare != null) kinoShare.save(outState);
        outState.putString("session", session.identity());
        outState.putString("searchQuery", sessionSearchQuery);
        outState.putInt("tab", tab);
        outState.putInt("collectionShelf", collectionShelf);
        ArrayList<String> collectionPath = new ArrayList<>();
        for (java.util.Iterator<View> it = backStack.descendingIterator(); it.hasNext();) {
            Object route = it.next().getTag(R.id.collection_route);
            if (route instanceof String) collectionPath.add((String) route);
        }
        if (currentView != null && currentView.getTag(R.id.collection_route) instanceof String) {
            collectionPath.add((String) currentView.getTag(R.id.collection_route));
        }
        if (!collectionPath.isEmpty()) outState.putStringArrayList("collectionPath", collectionPath);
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
        smartDownloads.setActive(true);
        ConnectivityManager connectivity = getSystemService(ConnectivityManager.class);
        discoveryConnectivity = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network available) {
                runOnUiThread(() -> {
                    if (discoveryConnectivity != this || switchingMode) return;
                    smartDownloads.retrySaved();
                    if (isDemoMode()) {
                        Arrays.fill(discoveryRetryAfter, 0);
                        loadTabFeed(tab);
                    }
                });
            }
        };
        connectivity.registerDefaultNetworkCallback(discoveryConnectivity);
    }

    @Override protected void onStop() {
        super.onStop();
        if (currentView instanceof CollectionView) ((CollectionView) currentView).leave();
        smartDownloads.setActive(false);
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
        trackDownloads.shutdownNow();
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

    boolean usesPersonalCatalog() { return catalog != null && catalog.personal != null; }
    boolean isPersonalMode() { return usesPersonalCatalog() && catalog.personal.enabled; }
    PersonalStorefront personalStorefront() { return catalog.personal.storefront; }
    List<Catalog.Item> personalSaved() { return library.saved(); }
    org.json.JSONObject personalMixEntry(Catalog.Item item) {
        return isPersonalMode() ? personalStorefront().mixEntry(item) : null;
    }
    Catalog.Item personalMixArtist(Catalog.Item item) {
        org.json.JSONObject ref = personalMixEntry(item);
        return ref == null ? null : catalog.personal.index().get("artist:" + ref.optString("referenceArtistId"));
    }

    private void importPersonalPositions() {
        PersonalStorefront storefront = personalStorefront();
        if (!storefront.supplied || preferences.getBoolean("storefront.positions.v1", false)) return;
        SharedPreferences reader = sessionPreferences("reader");
        SharedPreferences media = sessionPreferences("media_positions");
        SharedPreferences.Editor readerChanges = reader.edit(), mediaChanges = media.edit();
        for (Catalog.Item item : catalog.local()) {
            PersonalStorefront.Progress progress = storefront.progress(item);
            if (progress == null) continue;
            String key = item.key();
            if ("book".equals(item.type)) {
                String position = "position:" + key;
                if (progress.fraction >= 0 && !reader.contains(position))
                    readerChanges.putInt(position, (int)Math.round(1000 * progress.fraction));
            } else {
                if (progress.positionMs >= 0 && !media.contains(key)) mediaChanges.putInt(key, progress.positionMs);
                if (progress.durationMs > 0 && !media.contains("duration:" + key))
                    mediaChanges.putInt("duration:" + key, progress.durationMs);
            }
        }
        readerChanges.apply();
        mediaChanges.apply();
        preferences.edit().putBoolean("storefront.positions.v1", true).apply();
    }

    String personalName() { return isPersonalMode() && !catalog.personal.name.isEmpty() ? catalog.personal.name : "Пользователь"; }
    List<Catalog.Item> personalStations() { return isPersonalMode() ? catalog.personal.stations() : Collections.emptyList(); }
    org.json.JSONObject personalWaveContext(Catalog.Item station) {
        return isPersonalMode() ? catalog.personal.waveContext(station) : new org.json.JSONObject();
    }
    List<Catalog.Item> personalNestedStations(Catalog.Item station) {
        return isPersonalMode() ? catalog.personal.nestedStations(station) : Collections.emptyList();
    }
    List<Catalog.Item> personalStationTracks(Catalog.Item station) {
        return isPersonalMode() && station != null ? catalog.personal.children(station) : Collections.emptyList();
    }
    boolean referenceState() { return referenceCapture && !usesPersonalCatalog() && !isDemoMode(); }
    boolean isDemoMode() { return session.isDemo(); }
    CinemaFeed cinemaFeed() { return catalog.cinemaFeed(); }

    private Catalog publicFallback;
    private Catalog publicFallback() {
        if (publicFallback == null) publicFallback = catalogFactory.create(
                getSharedPreferences("catalog_providers", MODE_PRIVATE), false);
        return publicFallback;
    }

    List<Catalog.Shelf> signedOutBookRows(boolean narration) {
        return narration ? publicFallback().audiobookRows() : publicFallback().discoveryRows(3);
    }

    boolean hasOwnerWave() {
        for (Catalog.Item item : personalStations()) if (personalWaveContext(item).length() > 0) return true;
        return false;
    }

    List<Catalog.Item> topBooks() {
        return ServiceView.rankedBooks(catalog.local(), feeds.getOrDefault(3, Collections.emptyList()));
    }

    Catalog.Shelf discoveryShelf(int service) { return catalog.discoveryShelf(service); }
    List<Catalog.Shelf> publicBookRows(boolean audio, boolean general) { return catalog.publicBooks.rows(audio, general); }

    boolean hasPublicBookNavigation() { return !catalog.publicBooks.roots().isEmpty(); }

    void openPublicBooks(boolean audio) { openPublicBookGroup(null,audio); }

    private void openPublicBookGroup(String key, boolean audio) {
        PublicBookShowcase books=catalog.publicBooks;
        LinearLayout body = column();
        body.setPadding(0, dp(72), 0, chromeClearance()+dp(16));
        ScrollView page = scroll(body);
        page.setTag(key==null ? PublicBookShowcase.TITLE : books.groupTitle(key));
        CatalogShelves views=new CatalogShelves(this);
        org.json.JSONObject group=key==null ? null : books.group(key);
        List<String> links=new ArrayList<>();
        if (key==null) links.addAll(books.roots());
        else if (group != null) {
            org.json.JSONArray children=group.optJSONArray("children");
            if (children!=null) for (int i=0;i<children.length();i++) {
                org.json.JSONArray child=children.optJSONArray(i);
                if (child!=null && !key.equals(child.toString())) links.add(child.toString());
            }
        }
        for (String child : links) views.heading(body,books.groupTitle(child),true,false,() -> openPublicBookGroup(child,audio));
        boolean general=!isPersonalMode();
        List<Catalog.Shelf> rows=key==null ? (links.isEmpty()? books.rows(audio,general) : Collections.emptyList()) : books.groupRows(key,general);
        if (!rows.isEmpty()) views.personal(body,rows,3);
        push(page);
    }

    PublicBookShowcase publicBooks() { return catalog.publicBooks; }

    List<Catalog.Shelf> discoveryRows(int service) { return catalog.discoveryRows(service); }
    List<Catalog.Shelf> audiobookRows() { return catalog.audiobookRows(); }
    SharedPreferences sessionPreferences(String name) { return session.preferences(name); }

    boolean smartDownloadsEnabled() { return smartDownloads.enabled(); }

    void setSmartDownloads(boolean enabled) {
        smartDownloads.setEnabled(enabled);
        if (enabled && playingContainer != null && "station".equals(playingContainer.type) && media.isPlaying()) {
            smartDownloads.enqueue(media.current(), false);
        }
    }

    private boolean autoDownloadNetworkAvailable() {
        ConnectivityManager manager = getSystemService(ConnectivityManager.class);
        if (manager == null) return false;
        Network network = manager.getActiveNetwork();
        if (network == null) return false;
        android.net.NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
        return capabilities != null && capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && (!manager.isActiveNetworkMetered() ||
                    manager.getRestrictBackgroundStatus() != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED);
    }

    void setDemoMode(boolean enabled) {
        if (usesPersonalCatalog() || enabled == isDemoMode() || switchingMode) return;
        if (!session.switchMode(enabled)) {
            message("Не удалось сохранить режим");
            return;
        }
        switchingMode = true;
        smartDownloads.setActive(false);
        sessionSearchQuery = "";
        if (developerDialog != null) developerDialog.dismiss();
        recreate();
    }

    private void restoreChromeItem() {
        String stored = preferences.getString("last_player", "");
        Catalog.Item selected = null;
        if (!referenceState() && !stored.isEmpty()) {
            try {
                selected = Catalog.Item.fromJson(new org.json.JSONObject(stored));
                String savedStation = preferences.getString("last_player_station", "");
                if (!savedStation.isEmpty()) playingContainer = Catalog.Item.fromJson(new org.json.JSONObject(savedStation));
            } catch (JSONException ignored) {
                // Ignore an invalid route left by an older prototype.
            }
        }
        if (referenceState()) {
            selected = new Catalog.Item("my-vibe-t942505", "track", "Heaven or Las Vegas",
                    "Cocteau Twins", "", "", "", "https://www.deezer.com/track/942505");
        }
        if (selected != null && ("track".equals(selected.type) || "audiobook".equals(selected.type))) media.restorePaused(selected);
    }

    Catalog.Item chromeMusic() {
        Catalog.Item item = media.current();
        if (item != null && "audiobook".equals(item.type)) return media.audiobookEdition();
        return item != null && "track".equals(item.type) ? item : null;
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
        if (currentView instanceof SearchView) ((SearchView) currentView).setStatusInset(top);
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
        else if (collectionDirty && next instanceof CollectionPage) {
            int oldY = next.getScrollY();
            View refreshed = collectionSectionView((String) next.getTag(R.id.collection_route), tab != 4);
            refreshed.post(() -> refreshed.scrollTo(0, oldY));
            next = refreshed;
        }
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

    public void open(Catalog.Item item) {
        if (item == null) return;
        hideKeyboard();
        showDetail(item);
    }

    public void openRecent(Catalog.Item item) {
        if (catalog.publicBooks.contains(item)) { showDetail(item); return; }
        if ("book".equals(item.type)) {
            read(item);
        } else if ("station".equals(item.type)) {
            playStation(item);
        } else if ("audiobook".equals(item.type)) {
            Catalog.Item work = BookVersions.printEdition(catalog, item);
            playBookAudio(work, BookVersions.availableAudio(catalog, work, item), item);
        } else if (isPlayable(item)) {
            play(item, Collections.emptyList());
        } else {
            open(item);
        }
    }

    void read(Catalog.Item item) { openReader(item, null); }

    void playBookAudio(Catalog.Item book, BookVersions.Audio edition) {
        Catalog.Item print = BookVersions.printEdition(catalog, book);
        Catalog.Item selected = edition.album != null && !BookVersions.usesExample(edition, print) ? edition.album : book;
        playBookAudio(print, edition, selected);
    }

    void playBookAudio(Catalog.Item book, BookVersions.Audio edition, Catalog.Item selected) {
        if (catalog.publicBooks.contains(selected)) { showDetail(selected); return; }
        Catalog.Item print = BookVersions.printEdition(catalog, book);
        Catalog.Item display = BookVersions.displayedEdition(selected, print);
        List<Catalog.Item> queue = BookVersions.playbackChapters(edition, display, print);
        if (queue.isEmpty() && !usesPersonalCatalog()) queue = BookVersions.playbackChapters(BookVersions.availableAudio(catalog, print, print), display, print);
        if (queue.isEmpty()) { message("Аудиозапись недоступна"); return; }
        for (int i = 0; i < queue.size(); i++) queue.set(i, library.playable(queue.get(i)));
        artistPlayRequest++;
        lastRecordedPlayback = "";
        playingContainer = display;
        media.playBookQueue(queue, display, print, selected);
        chrome.setMusicExpanded(true);
        media.showPlayer();
    }

    void readBookTool(Catalog.Item item, boolean search) {
        openReader(BookVersions.printEdition(catalog, item), search ? ReaderScreen.Tool.SEARCH : ReaderScreen.Tool.CONTENTS);
    }

    private void openReader(Catalog.Item item, ReaderScreen.Tool tool) {
        if (catalog.publicBooks.contains(item)) { showDetail(item); return; }
        SharedPreferences reader = sessionPreferences("reader");
        String position = "position:" + item.key();
        if (!reader.contains(position) && bookFraction(item) > 0) {
            reader.edit().putInt(position, (int) Math.round(bookFraction(item) * 1000)).apply();
        }
        library.record(item);
        refreshHome();
        readerItem = item;
        readerDialog = ReaderScreen.show(this, catalog, item, artwork, this::isSaved, this::toggleSaved, media, tool);
    }

    String downloadedBookText(Catalog.Item book) { return library.downloadedBookText(book); }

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
        if (isPersonalMode() && currentView instanceof HomeView) ((HomeView) currentView).updatePersonalFavorites();
        if (saved) smartDownloads.enqueue(item, true);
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
                case "ott-title": case "ott-channel": case "ott-showcase": case "ott-collection":
                case "video": case "movie": case "series": case "episode": icon = "iconTrailerOutline"; break;
                case "book": icon = "iconBook"; break;
                case "person": case "artist": icon = "iconArtist"; break;
                case "playlist": icon = "iconList"; break;
                case "album": case "track": icon = "iconAlbum"; break;
            }
        }
        return itemArtwork(item, IosAssets.artworkKey(item), radiusDp, icon);
    }

    private View itemArtwork(Catalog.Item item, String key, float radius, String placeholder) {
        if (usesPersonalCatalog()) {
            String packaged = item == null || !item.image.startsWith("asset:") ? key : item.image.substring(6);
            String monogram = item != null && "artist".equals(item.type) && !placeholder.isEmpty() ? item.title : "";
            return makeArtwork(packaged, item == null ? "" : item.image, radius, placeholder, "", "", monogram);
        }
        String artist = item != null && "artist".equals(item.type) && item.id.matches("dz-[0-9]+") ? item.id : "";
        String url = item == null ? "" : BookEditionArt.published(item.url) ? item.url : item.image;
        if (!artist.isEmpty() && url.isEmpty()) url = "https://api.deezer.com/artist/" + artist.substring(3) + "/image?size=big";
        String release = "";
        if (!artist.isEmpty() && key.isEmpty()) {
            Catalog.Item album = releaseArtwork(item.title);
            if (album != null) {
                key = IosAssets.artworkKey(album);
                if (album.image.startsWith("https://")) release = album.image;
            }
            if (release.isEmpty() && "Energy 52".equalsIgnoreCase(item.title))
                release = "https://lastfm-img.freetls.fastly.net/i/u/300x300/200000bfe7cca05511fa107d8b679db7.png";
        }
        String monogram = item != null && "artist".equals(item.type) && !placeholder.isEmpty() ? item.title : "";
        return makeArtwork(key, url, radius, placeholder, artist, release, monogram);
    }

    private Catalog.Item releaseArtwork(String artist) {
        List<Catalog.Item> live = feeds.get(1);
        if (releaseArtwork == null || indexedMusicFeed != live) {
            indexedMusicFeed = live;
            releaseArtwork = new java.util.HashMap<>();
            for (List<Catalog.Item> source : java.util.Arrays.asList(catalog.local(), live)) {
                if (source == null) continue;
                for (Catalog.Item album : source) {
                    if (!"album".equals(album.type) || album.subtitle.isEmpty()) continue;
                    String band = album.subtitle.toLowerCase(java.util.Locale.ROOT);
                    if (!IosAssets.artworkKey(album).isEmpty()) releaseArtwork.put(band, album);
                    else if (album.image.startsWith("https://")) releaseArtwork.putIfAbsent(band, album);
                }
            }
        }
        return releaseArtwork.get(artist.toLowerCase(java.util.Locale.ROOT));
    }

    View profileAvatar(float radius) {
        if (!isDemoMode() && !usesPersonalCatalog()) return exactArtwork("avatarProfile", radius);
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

    void prepareLocalArtwork(Runnable work) {
        artwork.prepareLocal(work);
    }

    View searchArtwork(Catalog.Item item, String asset, float radius) {
        View cover = item.isCinema() ? moviePoster(item, radius) : itemArtwork(item, asset, radius, "");
        cover.setBackground(shape(SearchEntity.FILL_NINE, radius));
        return cover;
    }

    View moviePoster(Catalog.Item item, float radius) {
        String canonical = canonicalMovieId(item);
        String resolved = canonical.isEmpty() ? "" : "https://st.kp.yandex.net/images/film_iphone/iphone360_" + canonical.substring(3) + ".jpg";
        ImageView cover = (ImageView) makeArtwork(bundledMoviePoster(item, canonical), "", radius, "iconTrailerOutline");
        if (cover instanceof BundledArtworkView) {
            ((BundledArtworkView)cover).onArtworkReady((art, symbol, width, height) -> {
                if (art != null && art.getIntrinsicHeight() > art.getIntrinsicWidth()) {
                    cover.setImageDrawable(art);
                    return;
                }
                cover.setImageDrawable(symbol != null ? symbol : IosAssets.image(this, "iconTrailerOutline", dp(28)));
                cover.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                String remote = item.image;
                if (!remote.startsWith("https://") || remote.equals(item.cinemaBackdrop)) remote = "";
                artwork.loadPoster(remote, resolved, cover);
            });
        }
        return cover;
    }

    private String canonicalMovieId(Catalog.Item item) {
        String id = KinopoiskFilms.id(item);
        if (id.isEmpty()) id = KinopoiskFilms.id(item.linkedFilmUrl());
        return id.isEmpty() && item.isOtt() ? knownOttFilm(item) : id;
    }

    String bundledMoviePoster(Catalog.Item item, String canonicalId) {
        String key = IosAssets.filmPosterKey(this, canonicalId);
        if (!key.isEmpty()) return key;
        key = IosAssets.artworkKey(item);
        return key.startsWith("recentStill") ? "" : key;
    }

    String bundledMoviePoster(Catalog.Item item) {
        return bundledMoviePoster(item, canonicalMovieId(item));
    }

    private Map<String,String> knownOttFilms;
    private String knownOttFilm(Catalog.Item item) {
        if (knownOttFilms == null) {
            knownOttFilms = new java.util.HashMap<>();
            org.json.JSONObject facts = FilmFacts.index(this);
            java.util.Iterator<String> keys = facts.keys();
            while (keys.hasNext()) {
                String id = keys.next();
                org.json.JSONObject film = facts.optJSONObject(id);
                if (film == null || !id.matches("kp-[0-9]+")) continue;
                String title = Catalog.normalize(film.optString("title"));
                String year = film.optString("year");
                if (title.isEmpty() || year.isEmpty()) continue;
                knownOttFilms.merge(title + "|" + year, id, (first, second) -> "");
            }
        }
        String year = item.filmFact("year");
        if (year.isEmpty() && item.subtitle.matches("(?:18|19|20)[0-9]{2}")) year = item.subtitle;
        return knownOttFilms.getOrDefault(Catalog.normalize(item.title) + "|" + year, "");
    }

    View exactArtwork(String key, float radiusDp) {
        return makeArtwork(key, "", radiusDp, "");
    }

    private View makeArtwork(String key, String url, float radiusDp, String placeholderIcon) {
        return makeArtwork(key, url, radiusDp, placeholderIcon, "", "", "");
    }

    private View makeArtwork(String key, String url, float radiusDp, String placeholderIcon, String artist, String release, String monogram) {
        BundledArtworkView view = artwork.bundledView(this, key, monogram.isEmpty() ? placeholderIcon : "");
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        view.setBackground(shape(PANEL, radiusDp));
        view.setClipToOutline(true);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (!artist.isEmpty()) view.setTag(R.id.artist_portrait_source, artist);
        if (!monogram.isEmpty() && key.isEmpty()) view.setImageDrawable(new ArtistMonogram(this, monogram));
        if (key.isEmpty() && url.isEmpty() && placeholderIcon.isEmpty()) return view;
        view.onArtworkReady((bundled, symbol, width, height) -> {
            if (bundled != null) {
                view.setImageDrawable(bundled);
                if (BookEditionArt.published(url) && bundled instanceof android.graphics.drawable.BitmapDrawable) {
                    android.graphics.Bitmap edition = ((android.graphics.drawable.BitmapDrawable) bundled).getBitmap();
                    view.setTag(R.id.minimum_cover_pixels, Math.min(edition.getWidth(), edition.getHeight()));
                }
                // Small archived covers and same-title film stills give immediate offline artwork.
                // The catalog can replace them with a full-resolution poster when connected.
                if (key.startsWith("collection") || BookEditionArt.published(url) || (!artist.isEmpty() && !"artistAquariumPortrait".equals(key))
                        || "mockChipMovieStill".equals(key) || "recentStill2000461".equals(key)) {
                    if (artist.isEmpty()) artwork.load(url, view);
                    else artwork.loadPortrait(url, view, artist, release);
                }
            }
            else {
                if (!monogram.isEmpty()) {
                    if (!(view.getDrawable() instanceof ArtistMonogram)) view.setImageDrawable(new ArtistMonogram(this, monogram));
                }
                else if (symbol != null) {
                    symbol.mutate().setTint(0xff8b8992);
                    int side = Math.min(dp(32), Math.min(width, height) / 2);
                    android.graphics.drawable.LayerDrawable placeholder = new android.graphics.drawable.LayerDrawable(
                            new android.graphics.drawable.Drawable[]{new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT), symbol});
                    placeholder.setLayerSize(0, width, height);
                    placeholder.setLayerSize(1, side, side);
                    placeholder.setLayerGravity(1, Gravity.CENTER);
                    view.setImageDrawable(placeholder);
                }
                if (artist.isEmpty()) artwork.load(url, view);
                else artwork.loadPortrait(url, view, artist, release);
            }
        });
        return view;
    }

    private boolean hasCollectionCover(View view) {
        return view instanceof CollectionPage && ((CollectionPage) view).hasHero();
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
        if (currentView != view && currentView instanceof CollectionView) ((CollectionView) currentView).leave();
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
        boolean profile = view instanceof ProfileView;
        Catalog.Item detail = route instanceof Catalog.Item ? (Catalog.Item) route : null;
        boolean film = view instanceof MovieDetailView;
        if (!top && route instanceof String && !search && !settingsPage && !hasCollectionCover(view) && !"Профиль".equals(route)) {
            centered.topMargin = dp(56);
        }
        screen.addView(view, centered);
        extendServiceBackdrop(view);
        View content = (View) screen.getParent();
        content.setPadding(0, detail == null && !(view instanceof ProfileView) && !(view instanceof SearchView)
                && !hasCollectionCover(view) ? safeTop : 0, 0, content.getPaddingBottom());
        if (view instanceof SearchView) ((SearchView) view).setStatusInset(safeTop);
        if (view instanceof ProfileView) ((ProfileView) view).setTopInset(safeTop);
        toolbarFade.bind(view);
        currentView = view;
        destinations[tab].current = view;
        chrome.setVisibility(search || profile || film ? View.GONE : View.VISIBLE);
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
        if (android.os.Build.VERSION.SDK_INT >= 33) updateBackCallback(!top || tab != 0 || session.isTemporaryStandardProfile());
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
        if (backStack.isEmpty() && tab == 0 && !session.isTemporaryStandardProfile()) super.onBackPressed();
        else goBack();
    }

    private void goBack() {
        if (backStack.isEmpty()) {
            if (tab == 0 && session.isTemporaryStandardProfile()) finishAndRemoveTask();
            else showTab(0);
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
            View list = collectionSectionView((String) previous.getTag(R.id.collection_route), tab != 4);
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
            Catalog.Item item = currentView instanceof BookDetailView ? ((BookDetailView) currentView).currentEdition()
                    : (Catalog.Item) currentView.getTag();
            EntityHeaderView.bindToolbar(this, toolbar, (ScrollView) currentView, item,
                    detailButton("", "iconDropleft", "Назад", 40, false, this::goBack),
                    detailButton("", "iconShare", "Поделиться", 40, false, () -> share(item)),
                    detailButton("", "iconCross", "Закрыть", 40, false, this::goBack));
            if (currentView instanceof BookDetailView) {
                addDetailControl(toolbar, favoriteControl(item, "", 40), 40, 4);
                addDetailControl(toolbar, detailButton("", "iconShare", "Поделиться", 40, false,
                        () -> share(item)), 40, 4);
                addDetailControl(toolbar, detailButton("", "iconMore", "Ещё", 40, false,
                        () -> showItemMenu(item)), 40, 4);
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
            if (hasCollectionCover(currentView)) {
                ScrollView sheet = (ScrollView) currentView;
                Runnable updateTitle = () -> heading.setAlpha(Math.max(0f, Math.min(1f,
                        (sheet.getScrollY() - sheet.getWidth() + dp(101)) / (float) dp(90))));
                sheet.setOnScrollChangeListener((v, x, y, oldX, oldY) -> updateTitle.run());
                sheet.post(updateTitle);
            }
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
        if (usesPersonalCatalog()) return;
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
        List<Catalog.Item> started = new ArrayList<>();
        if (collectionShelf == 0) {
            SharedPreferences reader = sessionPreferences("reader");
            for (Catalog.Item book : library.startedItems(true)) {
                if (isBookFinished(book)) continue;
                if (reader.contains("position:" + book.key())) started.add(book);
                else if (items.stream().noneMatch(item -> item.key().equals(book.key()))) items.add(book);
            }
            for (Catalog.Item film : library.startedItems(false)) {
                if (movieFraction(film) < 1) started.add(film);
            }
            // A finished book can be the only entry in a user's book collection.
            if (items.stream().noneMatch(item -> CollectionView.Section.BOOKS == CollectionView.Section.forItem(item))
                    && started.stream().noneMatch(item -> CollectionView.Section.BOOKS == CollectionView.Section.forItem(item))) {
                started.addAll(library.finishedBooks(!isDemoMode()));
                for (Catalog.Item book : library.startedItems(true)) if (finishedWholeText(book)) started.add(book);
            }
        }
        if (collectionShelf == 0) items = library.collectionFavorites(started, items);
        return new CollectionView(this, collectionShelf, items, ownPlaylists(), preferences,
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
        for (Catalog.Item item : isDemoMode() ? Collections.<Catalog.Item>emptyList() : catalog.local()) {
            if ("playlist".equals(item.type) && item.id.startsWith("own-")) own.add(item);
        }
        return own;
    }

    private View collectionSectionView(String kind, boolean openedFromHome) {
        int shelf = openedFromHome ? 0 : collectionShelf;
        return new CollectionPage(this, catalog, library, kind, shelf, collectionShelfItems(shelf), ownPlaylists());
    }

    void openCollectionRoute(String kind, boolean replace) {
        View page = collectionSectionView(kind, tab != 4);
        if (replace) show(page);
        else push(page);
    }

    void openCollectionItem(Catalog.Item item) {
        boolean book = CollectionView.Section.forItem(item) == CollectionView.Section.BOOKS;
        boolean resume = book ? !isBookFinished(item) : isVideo(item) && movieFraction(item) < 1;
        if (resume) {
            for (Catalog.Item started : library.startedItems(book)) {
                if (started.key().equals(item.key())) {
                    if ("audiobook".equals(item.type)) {
                        playBookAudio(item, BookVersions.availableAudio(catalog, item, item));
                    } else openRecent(item);
                    return;
                }
            }
        }
        open(item);
    }

    double bookFraction(Catalog.Item book) {
        double sample = 0;
        if (!isDemoMode() && !usesPersonalCatalog()) {
            if ("gb-wuiaEAAAQBAJ".equals(book.id)) sample = .35;
            if ("gb-8pCRDwAAQBAJ".equals(book.id)) sample = .12;
        }
        int permille = sessionPreferences("reader").getInt("position:" + book.key(), (int) (sample * 1000));
        return Math.max(0, Math.min(1000, permille)) / 1000.0;
    }

    double movieFraction(Catalog.Item item) {
        SharedPreferences positions = sessionPreferences("media_positions");
        int duration = positions.getInt("duration:" + item.key(), 0);
        if (duration > 0) return Math.max(0, Math.min(1, positions.getInt(item.key(), 0) / (double) duration));
        return item.duration > 0 ? Math.min(1, item.position / (double) item.duration) : 0;
    }

    boolean finishedWholeText(Catalog.Item book) {
        return bookFraction(book) >= 1 && !sessionPreferences("reader").getBoolean("partial:" + book.key(), false);
    }

    boolean isBookFinished(Catalog.Item book) {
        if (finishedWholeText(book)) return true;
        for (Catalog.Item entry : library.finishedBooks(!isDemoMode())) {
            if (entry.key().equals(book.key())) return true;
        }
        return false;
    }

    void setBookFinished(Catalog.Item book, boolean done) {
        library.setBookFinished(book, done, !isDemoMode());
        if (!done && bookFraction(book) >= 1) {
            sessionPreferences("reader").edit().putInt("position:" + book.key(), 0).apply();
        }
        collectionReadingChanged();
    }

    void collectionReadingChanged() {
        collectionDirty = true;
        if (currentView instanceof CollectionPage) {
            int scrollY = currentView.getScrollY();
            View page = collectionSectionView((String) currentView.getTag(R.id.collection_route), tab != 4);
            show(page);
            page.post(() -> page.scrollTo(0, scrollY));
        } else if (currentView instanceof CollectionView) show(collectionView());
    }

    void downloadCollectionTracks(List<Catalog.Item> tracks) {
        if (tracks.isEmpty()) return;
        boolean remove = tracks.stream().allMatch(library::isDownloaded);
        network.execute(() -> {
            int count = 0;
            for (Catalog.Item track : tracks) {
                if (isDestroyed() || switchingMode) return;
                try {
                    if (remove) library.removeDownload(track);
                    else if (!library.isDownloaded(track)) {
                        Catalog.Item source = library.canDownload(track) ? track : track.withMedia(catalog.preview(track));
                        if (!library.canDownload(source)) continue;
                        library.download(source);
                    }
                    count++;
                } catch (IOException ignored) { /* Other available songs can still be saved. */ }
            }
            final int completed = count;
            runOnUiThread(() -> {
                if (isDestroyed() || switchingMode) return;
                collectionDirty = true;
                if (currentView instanceof CollectionPage) ((CollectionPage) currentView).refreshTrackActions();
                message(remove ? "Удалено из скачанного: " + completed : "Доступно офлайн: " + completed + " из " + tracks.size());
            });
        });
    }

    void collectionMenu(Catalog.Item item, int shelf, Runnable refresh) {
        itemSheet(item, shelf, getWindow(), refresh).show();
    }

    void showItemMenu(Catalog.Item item) { showItemMenu(item, getWindow()); }

    void showItemMenu(Catalog.Item item, android.view.Window source) {
        itemSheet(item, -1, source, () -> {
            if (detailAtPhysicalTop(currentView)) renderToolbar(false);
        }).show(source);
    }

    private ActionSheet itemSheet(Catalog.Item item, int shelf, android.view.Window source, Runnable refresh) {
        ActionSheet sheet = new ActionSheet(this);
        boolean downloaded = library.isDownloaded(item);
        boolean seeded = shelf == 1 && referenceState() && IosReferenceData.isDownload(item)
                && !collectionUi.hiddenDemoDownloads.contains(item.key());
        boolean saved = isSaved(item);
        Runnable favorite = () -> { toggleSaved(item); refresh.run(); };
        ActionSheet.Entry share = new ActionSheet.Entry("iconShare", "Поделиться", () -> ShareCardDialog.show(this, item, source));
        ActionSheet.Entry about = new ActionSheet.Entry(isVideo(item) ? "iconTrailerOutline" : "iconBook",
                isVideo(item) ? ("series".equals(item.type) ? "О сериале" : "О фильме") : "О книге",
                () -> openFromSheet(item));
        String downloadText = seeded || downloaded ? "Удалить из загрузок"
                : "book".equals(item.type) && !OpenMedia.hasBook(item) ? "Скачать фрагмент" : "Скачать";
        ActionSheet.Entry file = new ActionSheet.Entry(seeded || downloaded ? "iconDelete" : "iconDownload",
                downloadText, () -> {
                    if (seeded && !downloaded) {
                        collectionUi.hiddenDemoDownloads.add(item.key());
                        refresh.run();
                    } else if (downloaded || library.canDownload(item)) {
                        download(item, null, refresh);
                    } else message("Файл для загрузки недоступен");
                });
        ActionSheet.Entry remove = saved ? new ActionSheet.Entry("iconDelete", "Удалить", favorite) : null;
        if ("book".equals(item.type) || "audiobook".equals(item.type)) {
            boolean finished = isBookFinished(item);
            sheet.group(about, share, file,
                    new ActionSheet.Entry("iconList", "Оглавление", () -> readBookTool(item, false)),
                    new ActionSheet.Entry("iconSearch", "Поиск по книге", () -> readBookTool(item, true)),
                    new ActionSheet.Entry(finished ? "iconDone" : "iconComplain",
                            finished ? "Вернуть в чтение" : "Уже прочитано", () -> {
                                setBookFinished(item, !finished);
                                refresh.run();
                            })).group(remove);
        } else if (isVideo(item)) {
            sheet.group(about, file).group(shelf == 1 ? null : remove);
        } else {
            ActionSheet.Entry like = new ActionSheet.Entry(saved ? "iconDone" : "iconAdd", "Нравится",
                    saved ? ACCENT : INK, favorite);
            ActionSheet.Entry next = new ActionSheet.Entry("iconNextInQueue", "Играть следующим",
                    () -> {
                        if ("track".equals(item.type)) media.enqueueNext(item);
                        else network.execute(() -> {
                            List<Catalog.Item> tracks = playableItems(catalog.children(item));
                            runOnUiThread(() -> {
                                if (isDestroyed() || switchingMode) return;
                                if (tracks.isEmpty()) message("У подборки нет доступных записей");
                                else media.enqueueNext(tracks);
                            });
                        });
                    });
            sheet.entity(item).wave(item, () -> {
                if ("artist".equals(item.type)) playArtistMix(item);
                else playStation(item);
            });
            if ("track".equals(item.type)) {
                Catalog.Item artist = null, album = null;
                for (Catalog.Item entry : catalog.local()) {
                    if ("artist".equals(entry.type) && entry.title.equalsIgnoreCase(item.subtitle)) artist = entry;
                    if ("album".equals(entry.type) && !item.relatedId.isEmpty()
                            && (entry.id.equals(item.relatedId) || entry.id.equals("dz-" + item.relatedId))) album = entry;
                }
                if (artist == null && !item.artistId.isEmpty() && !item.subtitle.isEmpty()) {
                    String id = item.artistId.replaceFirst("^dz-", "");
                    artist = new Catalog.Item("dz-" + id, "artist", item.subtitle, "", "", item.artistImage,
                            "", "https://www.deezer.com/artist/" + id);
                }
                Catalog.Item credit = artist, release = album;
                sheet.group(like, new ActionSheet.Entry("iconAdd", "Добавить в плейлист", () -> pickPlaylist(item)),
                        file, next, share,
                        credit == null ? null : new ActionSheet.Entry("iconArtist", "Посмотреть исполнителя", () -> openFromSheet(credit)),
                        release == null ? null : new ActionSheet.Entry("iconAlbum", "Посмотреть альбом", () -> openFromSheet(release)),
                        new ActionSheet.Entry("iconCircleInfo", "О треке", () -> openFromSheet(item)))
                    .group(new ActionSheet.Entry("iconLoveNo", "Не рекомендовать", () -> {
                        SharedPreferences prefs = sessionPreferences("yaps.home");
                        java.util.Set<String> dismissed = new java.util.HashSet<>(prefs.getStringSet("dismissed", Collections.emptySet()));
                        dismissed.add(item.key());
                        prefs.edit().putStringSet("dismissed", dismissed).apply();
                        refreshHome();
                    }));
            } else if ("artist".equals(item.type)) sheet.group(like, shelf == 1 ? file : null, share);
            else if (item.id.startsWith("own-")) sheet.group(next, shelf == 1 ? file : null, share, remove);
            else sheet.group(like, next, shelf == 1 ? file : null, share);
        }
        return sheet;
    }

    private void openFromSheet(Catalog.Item item) {
        media.dismissPlayer();
        if (readerDialog != null && readerDialog.isShowing()) readerDialog.dismiss();
        if (currentView.getTag() instanceof Catalog.Item && ((Catalog.Item) currentView.getTag()).key().equals(item.key())) return;
        open(item);
    }

    private void pickPlaylist(Catalog.Item track) {
        List<ActionSheet.Entry> choices = new ArrayList<>();
        for (Catalog.Item playlist : ownPlaylists()) {
            choices.add(new ActionSheet.Entry("iconAlbum", playlist.title, () ->
                    message(catalog.addPlaylistTrack(playlist, track) ? "Добавлено в плейлист" : "Трек уже в плейлисте")));
        }
        choices.add(new ActionSheet.Entry("iconAdd", "Создать плейлист", () -> {
            EditText name = input("Название плейлиста", false);
            new AlertDialog.Builder(this).setTitle("Новый плейлист").setView(name)
                    .setNegativeButton("Отмена", null).setPositiveButton("Создать", (d,w) -> {
                        String title = name.getText().toString().trim();
                        if (title.isEmpty()) return;
                        Catalog.Item made = new Catalog.Item("own-" + java.util.UUID.randomUUID(), "playlist",
                                title, "", "", track.image, "", "");
                        catalog.addPlaylistTrack(made, track);
                        toggleSaved(made);
                    }).show();
        }));
        new ActionSheet(this).group(choices.toArray(new ActionSheet.Entry[0])).show();
    }

    List<Catalog.Item> searchArtists() {
        List<Catalog.Item> musicians = new ArrayList<>();
        for (Catalog.Item item : mergedItems(catalog.local(), feeds.get(1))) {
            if ("artist".equals(item.type)) musicians.add(item);
            if (musicians.size() >= SearchRecents.PREVIEW_LIMIT) break;
        }
        return musicians;
    }

    private void showSearch() {
        chrome.beginSearch();
        SearchView page = new SearchView(this, catalog, searchRecents, searchNetwork,
                currentView, tab == 1 ? 1 : 0, this::goBack, this::playSearchResult);
        push(page);
        page.focusQuery();
    }

    void playSearchResult(Catalog.Item item, List<Catalog.Item> results) {
        hideKeyboard();
        Catalog.Item current = media.current();
        if ("track".equals(item.type) && current != null && current.key().equals(item.key())) {
            media.toggle();
            return;
        }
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

    void cinemaAvailabilityChanged() {
        if (!isDestroyed() && currentView instanceof SearchView) ((SearchView) currentView).refreshCinemaRows();
    }

    void openSearchTrack(Catalog.Item track, List<Catalog.Item> results) {
        hideKeyboard();
        Catalog.Item album = catalog.albumForTrack(track);
        if (album != null) {
            showDetail(album, null, new AlbumTrackFocus(track));
            return;
        }
        // Some older saved Deezer hits lack their album. Resolve that exact recording.
        if (track.id.matches("track-[0-9]+")) {
            View origin = currentView;
            int request = ++artistPlayRequest;
            network.submit(() -> {
                Catalog.Item full = catalog.details(track);
                Catalog.Item release = catalog.albumForTrack(full);
                runOnUiThread(() -> {
                    if (isDestroyed() || request != artistPlayRequest || currentView != origin) return;
                    if (release != null) showDetail(release, null, new AlbumTrackFocus(full));
                    else playSearchResult(track, results);
                });
            });
        } else playSearchResult(track, results);
    }

    private void showDetail(Catalog.Item item) {
        showDetail(item, null);
    }

    void showDetail(Catalog.Item item, Catalog.Item creditedFilm) {
        showDetail(item, creditedFilm, null);
    }

    private void showDetail(Catalog.Item item, Catalog.Item creditedFilm, AlbumTrackFocus focus) {
        if (catalog.publicBooks.contains(item) && !"book".equals(item.type) && !"audiobook".equals(item.type)) {
            push(PublicBookDetail.create(this, item, catalog.publicBooks.edition(item)));
            return;
        }
        if ("book".equals(item.type) || "audiobook".equals(item.type)) {
            push(BookDetailView.create(this, catalog, network, library.playable(item)));
            return;
        }
        if (isVideo(item) && (!item.isOtt() || "ott-title".equals(item.type))) {
            push(new MovieDetailView(this, catalog, network, item));
            return;
        }
        LinearLayout page = column();
        ScrollView view = scroll(page);
        page.setPadding(0, 0, 0, chromeClearance() + dp(48));
        view.setVerticalScrollBarEnabled(false);
        view.setTag(item);
        if (usesPersonalCatalog()) {
            List<Catalog.Item> members = catalog.bundledChildren(item);
            renderDetail(page, item, focus == null ? members : focus.includeTrack(members), focus);
            push(view);
            return;
        }
        List<Catalog.Item> downloaded = library.downloadedMembers(item);
        List<Catalog.Item> cachedTracks = downloaded.isEmpty() ? catalog.cachedDetailList(item, true) : downloaded;
        List<Catalog.Item> bundled = cachedTracks != null && !cachedTracks.isEmpty() ? cachedTracks : catalog.bundledChildren(item);
        boolean trackList = "album".equals(item.type) || "artist".equals(item.type) || "playlist".equals(item.type);
        boolean online = getSystemService(ConnectivityManager.class).getActiveNetwork() != null;
        boolean fetchTracks = online && cachedTracks == null && Catalog.requestsTracks(item);
        String emptyTracks = "Треков пока нет", unavailableTracks = "Не удалось загрузить треки";
        DetailLoadSlot tracks = new DetailLoadSlot(this, DetailLoadSlot.Shape.TRACKS, "Загрузка треков");
        List<Catalog.Item> initial = focus == null ? bundled : focus.includeTrack(bundled);
        renderDetail(page, item, initial, focus);
        LinearLayout content = (LinearLayout) page.getChildAt(1);
        if (initial.isEmpty() && trackList) {
            if (fetchTracks) tracks.pending(content);
            else tracks.finish(content, new DetailLoadSlot.Result(initial, !online && cachedTracks == null && Catalog.requestsTracks(item)),
                    emptyTracks, unavailableTracks);
        }

        LinearLayout relatedArea = column();
        page.addView(relatedArea);
        boolean person = "person".equals(item.type);
        boolean filmPerson = creditedFilm != null || EntityHeaderView.isFilmPerson(item);
        if (!filmPerson) relatedArea.setPadding(dp(16), 0, dp(16), 0);
        DetailLoadSlot relatedSlot = new DetailLoadSlot(this, DetailLoadSlot.Shape.SHELF, "Загрузка подборки");
        List<Catalog.Item> cachedRelated = catalog.cachedDetailList(item, false);
        boolean fetchRelated = cachedRelated == null && (person || "album".equals(item.type) || "artist".equals(item.type));
        if (cachedRelated != null) new DetailSections(this).related(relatedArea, item, cachedRelated);
        else if (filmPerson || online && (person || Catalog.requestsMusicShelves(item))) relatedSlot.pending(relatedArea);
        push(view);

        network.submit(() -> {
            Catalog.Item full = online ? catalog.details(item) : item;
            DetailLoadSlot.Result result = fetchTracks
                    ? DetailLoadSlot.Result.fetch(() -> catalog.loadChildren(full, bundled), bundled)
                    : new DetailLoadSlot.Result(bundled, !online && cachedTracks == null && Catalog.requestsTracks(item));
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                view.setTag(full);
                boolean changed = !sameContent(item, full) || !result.items.equals(bundled);
                if (changed) {
                    renderDetail(page, full, focus == null ? result.items : focus.includeTrack(result.items), focus);
                    page.addView(relatedArea);
                    if (currentView == view) renderToolbar(false);
                }
                if ((fetchTracks || changed) && trackList) {
                    LinearLayout target = (LinearLayout) page.getChildAt(1);
                    tracks.finish(target, focus == null ? result
                            : new DetailLoadSlot.Result(focus.includeTrack(result.items), result.failed), emptyTracks, unavailableTracks);
                }
            });
            if (!fetchRelated) return;
            DetailLoadSlot.Result related = online ? DetailLoadSlot.Result.fetch(() -> catalog.loadRelated(full), Collections.emptyList())
                    : new DetailLoadSlot.Result(Collections.emptyList(), true);
            List<Catalog.Item> entries = new ArrayList<>(related.items);
            if (filmPerson) {
                for (Catalog.Item movie : FilmFacts.filmography(this, full, creditedFilm, catalog.local())) {
                    if (entries.stream().noneMatch(entry -> entry.key().equals(movie.key()))) entries.add(movie);
                }
                entries.removeIf(entry -> !isVideo(entry));
            }
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                relatedSlot.finish(relatedArea, new DetailLoadSlot.Result(entries, related.failed),
                        filmPerson ? "Фильмов не нашлось" : null, person ? "Не удалось загрузить работы" : null);
                if (filmPerson) {
                    IosShelfUi ui = new IosShelfUi(this);
                    for (Catalog.Item movie : entries) CatalogResultRow.append(this, ui, relatedArea, movie, 2, () -> open(movie));
                } else if (!entries.isEmpty()) new DetailSections(this).related(relatedArea, full, entries);
            });
        });
    }

    private void renderDetail(LinearLayout page, Catalog.Item item,
                              List<Catalog.Item> children, AlbumTrackFocus focus) {
        page.removeAllViews();
        page.addView(EntityHeaderView.create(this, item), new LinearLayout.LayoutParams(-1, -2));
        LinearLayout content = column();
        content.setPadding(dp(16), 0, dp(16), 0);
        page.addView(content, new LinearLayout.LayoutParams(-1, -2));
        boolean personalTv = usesPersonalCatalog() && item.isOtt();
        if (personalTv) {
            LinearLayout actions = row();
            actions.setId(R.id.detail_actions);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            content.addView(actions, new LinearLayout.LayoutParams(-1, dp(56)));
            if (isPlayable(item)) {
                View watch = detailButton("Смотреть", "iconPlay", "Смотреть", 48, true,
                        () -> play(item, Collections.emptyList()));
                watch.setId(R.id.movie_preview);
                actions.addView(watch, new LinearLayout.LayoutParams(-2, dp(48)));
            } else if (isKinopoiskSource(item.url)) {
                View link = detailButton("Открыть на Кинопоиске", "iconPlay", "Открыть на Кинопоиске", 48, true,
                        () -> openSource(item.url));
                actions.addView(link, new LinearLayout.LayoutParams(-2, dp(48)));
            }
            actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
            addDetailControl(actions, favoriteControl(item, "", 40), 40, 0);
            if (library.canDownload(item) || library.isDownloaded(item))
                addDetailControl(actions, downloadControl(item, 40), 40, 6);
        } else if (!"person".equals(item.type)) {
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
        if (personalTv && !item.linkedFilmUrl().isEmpty()) {
            FilmFacts facts = new FilmFacts(item, null, new org.json.JSONObject(), Collections.emptyList());
            java.util.List<String> details = new java.util.ArrayList<>();
            details.add(item.linkedFilmUrl().contains("/series/") ? "Сериал" : "Фильм");
            for (java.util.Map.Entry<String,String> fact : facts.rows.entrySet()) {
                details.add(fact.getKey() + " · " + fact.getValue());
            }
            body(content, String.join("\n", details));
        }
        if (!item.description.isEmpty()) body(content, item.description);
        if (!children.isEmpty()) {
            boolean numbered = item.type.equals("album") || item.type.equals("audiobook");
            if (!numbered) section(content, personalTv ? "В подборке" : item.type.equals("artist") ? "Популярные треки" : "Треки");
            DetailSections sections = new DetailSections(this);
            for (int i = 0; i < children.size(); i++) {
                Catalog.Item child = children.get(i);
                View target = numbered ? sections.trackRow(child, i + 1) : itemRow(child);
                target.setOnClickListener(v -> {
                    if (isPlayable(child)) playChild(item, child, children);
                    else open(child);
                });
                content.addView(target);
                if (focus != null && focus.track.key().equals(child.key())) {
                    focus.bind((ScrollView) page.getParent(), target, i);
                }
            }
        }
    }

    View detailButton(String title, String icon, String action, int height, boolean accent, Runnable callback) {
        LinearLayout button = row();
        button.setGravity(Gravity.CENTER);
        int iconSize = height <= 32 ? 16 : height == 40 ? 20 : 24;
        if (!title.isEmpty()) {
            int iconInset = height <= 32 ? 10 : height == 52 ? 22 : height == 48 ? 20 : 16;
            int textInset = height <= 32 ? 14 : height == 52 ? 26 : height == 48 ? 24 : 20;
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

    void bookEditionChanged(BookDetailView page) {
        if (currentView == page) renderToolbar(false);
    }

    View favoriteControl(Catalog.Item item, String visible, int height) {
        boolean selected = isSaved(item);
        String label = selected ? "Убрать из Моего" : (visible.isEmpty() ? "Сохранить" : visible);
        LinearLayout button = (LinearLayout) detailButton(visible, favoriteIcon(item, selected),
                label, height, false, () -> {});
        button.setId(R.id.save_button);
        button.setSelected(selected);
        button.setOnClickListener(v -> {
            boolean saved = toggleSaved(item);
            button.setSelected(saved);
            IosAssets.transitionIcon((ImageView) button.getChildAt(0), favoriteIcon(item, saved));
            button.setContentDescription(saved ? "Убрать из Моего" :
                    (visible.isEmpty() ? "Сохранить" : visible));
        });
        return button;
    }

    private String favoriteIcon(Catalog.Item item, boolean saved) {
        if ("book".equals(item.type) || "audiobook".equals(item.type)) return saved ? "iconDone" : "iconAdd";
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

    private void download(Catalog.Item item, View target) { download(item, target, null); }

    private void download(Catalog.Item item, View target, Runnable refresh) {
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
                result = Library.isTrackGroup(item) && failure.getMessage() != null ? failure.getMessage()
                        : "Операция не завершилась. Проверьте подключение и свободное место.";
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
                } else if (refresh != null) refresh.run();
                else if (backStack.isEmpty() && tab == 4) show(tabView());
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
        return item.isCinema();
    }

    boolean isPlayable(Catalog.Item item) {
        if (item != null && catalog.publicBooks.contains(item)) return false;
        if (usesPersonalCatalog() && !OpenMedia.bundledVideoPreview(item)) return !item.media.isEmpty() || library.isDownloaded(item);
        if (Library.isTrackGroup(item)) return false;
        return isVideo(item) || !item.media.isEmpty() || library.isDownloaded(item)
                || ("track".equals(item.type) && (item.id.startsWith("recording-") || item.id.matches("(track-|my-vibe-t)[0-9]+")));
    }

    void play(Catalog.Item item, List<Catalog.Item> children) {
        if ("audiobook".equals(item.type)) {
            openRecent(item);
            return;
        }
        artistPlayRequest++;
        if (isPlayable(item)) {
            if ("track".equals(item.type)) chrome.setMusicExpanded(true);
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
            chrome.setMusicExpanded(true);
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
        Catalog.Item item = queue.get(index);
        if ("track".equals(item.type)) chrome.setMusicExpanded(true);
        if (media.matchesQueue(queue, index) && (parent == null ? playingContainer == null : playingContainer != null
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

    /** Start with a playable file, then put freshly resolved tracks from this station next in line. */
    void playStation(Catalog.Item station) {
        if (station == null) return;
        chrome.setMusicExpanded(true);
        if (playingContainer != null && playingContainer.key().equals(station.key()) && media.current() != null) {
            media.toggle();
            return;
        }
        List<Catalog.Item> tracks = new ArrayList<>();
        List<Catalog.Item> members = catalog.bundledChildren(station);
        boolean genreStation = WaveStation.isDefault(station);
        if (members.isEmpty() && genreStation && usesPersonalCatalog()) members = publicFallback().bundledChildren(station);
        for (Catalog.Item member : members) {
            Catalog.Item source = library.playable(member);
            if ("track".equals(source.type) && (source.media.startsWith("asset:") || source.media.startsWith("file:")
                    || isPersonalMode() && source.media.startsWith("https://"))) {
                tracks.add(source);
            }
        }
        if (tracks.isEmpty() && (!usesPersonalCatalog() || genreStation)) {
            List<Catalog.Item> fallback = usesPersonalCatalog() ? publicFallback().local() : catalog.local();
            for (Catalog.Item member : fallback) {
                if ("track".equals(member.type) && member.media.startsWith("asset:///media/open/")) tracks.add(member);
            }
            if (!tracks.isEmpty()) Collections.rotate(tracks, Math.floorMod(station.id.hashCode(), tracks.size()));
        }
        if (tracks.isEmpty()) { message("Нет доступных записей"); return; }
        ++artistPlayRequest;
        List<Catalog.Item> live = stationTracks.get(station.key());
        if (live != null) tracks.addAll(0, live);
        playingContainer = station;
        lastRecordedPlayback = "";
        media.playStationQueue(tracks);
        warmStation(station);
    }

    void warmStation(Catalog.Item station) {
        if (usesPersonalCatalog() && !station.id.startsWith("wave-playlist-")) return;
        String key = station.key();
        if (stationTracks.containsKey(key) || fetchingStations.contains(key) || referenceCapture) return;
        android.net.Uri url = android.net.Uri.parse(station.url);
        List<String> segments = url.getPathSegments();
        if (segments.size() < 2 || !"playlist".equals(segments.get(segments.size() - 2))) return;
        String id = segments.get(segments.size() - 1);
        if (!id.matches("[0-9]+") || !("www.deezer.com".equals(url.getHost()) || "deezer.com".equals(url.getHost()))) return;
        ConnectivityManager connectivity = getSystemService(ConnectivityManager.class);
        if (connectivity == null || connectivity.getActiveNetwork() == null) return;
        fetchingStations.add(key);
        Catalog.Item playlist = new Catalog.Item("playlist-" + id, "playlist", station.title, "", "", station.image, "", station.url);
        network.execute(() -> {
            List<Catalog.Item> previews = new ArrayList<>();
            for (Catalog.Item entry : catalog.children(playlist)) {
                if ("track".equals(entry.type) && entry.media.startsWith("https:")) previews.add(entry);
            }
            runOnUiThread(() -> {
                fetchingStations.remove(key);
                if (isDestroyed() || switchingMode || previews.isEmpty()) return;
                stationTracks.put(key, previews);
                if (playingContainer != null && key.equals(playingContainer.key())) media.addStationPreviews(previews);
            });
        });
    }

    void openPersonalArtist(Catalog.Item track) {
        if (!isPersonalMode() || track == null) return;
        Catalog.Item artist = catalog.personal.index().get("artist:" + track.artistId);
        if (artist != null) open(artist);
    }

    boolean isCurrentStation(Catalog.Item item) {
        return item != null && playingContainer != null && playingContainer.key().equals(item.key()) && media.current() != null;
    }

    boolean isStationPlaying(Catalog.Item item) {
        return playingContainer != null && playingContainer.key().equals(item.key()) && media.isPlaying();
    }

    void toggleChromeSaved(Catalog.Item displayed) {
        if (media.current() != null && "audiobook".equals(media.current().type)
                && media.audiobookEdition().key().equals(displayed.key())) toggleSaved(media.audiobookSelection());
        else toggleSaved(displayed);
    }

    void prepareChromeMusic() {
        if (chromeMusic() == null && chrome.musicItem() != null) {
            playingContainer = lastMusicContainer;
            media.restoreMini(chrome.musicItem());
        }
    }

    Dialog openChromePlayer() {
        prepareChromeMusic();
        if (chromeMusic() == null) return null;
        chrome.setMusicExpanded(true);
        return media.showPlayer();
    }

    void showChromeSearch() { showSearch(); }

    void toggleChromePlayer() {
        prepareChromeMusic();
        if (chromeMusic() != null) {
            chrome.setMusicExpanded(true);
            media.toggle();
        }
    }

    void replaceDemoRecent(boolean populate) {
        if (!isDemoMode() || switchingMode) return;
        library.replaceDemoRecent(populate ? HomeFixture.recent(catalog) : Collections.emptyList());
        TabState cinema = destinations[2];
        View cinemaRoot = cinema.stack.isEmpty() ? cinema.current : cinema.stack.peekLast();
        if (cinemaRoot instanceof ServiceView) ((ServiceView) cinemaRoot).updateRecents(library.recent());
        if (populate) HomeView.setRecentMode(this, "standard");
        refreshHome();
    }

    void replaceDemoCollection(boolean populate) {
        if (!isDemoMode() || switchingMode) return;
        String request = (populate ? "fill:" : "clear:") + java.util.UUID.randomUUID();
        preferences.edit().putString(DEMO_COLLECTION_REQUEST, request).apply();
        applyDemoCollection(request);
    }

    private void applyDemoCollection(String request) {
        imports.execute(() -> {
            // A download or a rotated Activity may still be finishing a previous request.
            synchronized (Library.DOWNLOAD_LOCK) {
                if (!request.equals(preferences.getString(DEMO_COLLECTION_REQUEST, ""))) return;
                library.replaceDemoCollection(request.startsWith("fill:"));
            }
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing() || switchingMode
                        || !request.equals(preferences.getString(DEMO_COLLECTION_REQUEST, ""))) return;
                preferences.edit().remove(DEMO_COLLECTION_REQUEST).apply();
                kinopoiskImportChanged();
            });
        });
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
    Catalog.Item chromeNeighbor(int direction) { return media.neighborTrack(direction); }
    boolean stepChromeTrack(int direction) { return media.stepTrack(direction); }

    void showHomeProfile() { push(ProfileView.create(this, this::goBack, this::showSettings)); }

    private void onPlaybackChanged() {
        if (currentView instanceof CollectionPage) ((CollectionPage) currentView).refreshTrackActions();
        if (chrome == null || media == null || isDestroyed()) return;
        Catalog.Item item = media.current();
        boolean playing = media.isPlaying();
        if (currentView instanceof SearchView) ((SearchView) currentView).refreshTrackPlayback(item, playing);
        boolean music = item != null && "track".equals(item.type);
        if (music) lastMusicContainer = playingContainer;
        boolean book = item != null && "audiobook".equals(item.type);
        if ((music || book) && !referenceState()) {
            String station = playingContainer != null && "station".equals(playingContainer.type)
                    ? playingContainer.toJson().toString() : "";
            if (!item.key().equals(persistedChromeItem) || !station.equals(preferences.getString("last_player_station", ""))) {
                persistedChromeItem = item.key();
                preferences.edit().putString("last_player", item.toJson().toString()).putString("last_player_station", station).apply();
            }
        }
        Catalog.Item track = book ? media.audiobookEdition() : music ? item : chrome.musicItem();
        if (!music && !book) chrome.setMusicExpanded(false);
        chrome.setPlayback(track, (music || book) && playing, track != null && isSaved(book ? media.audiobookSelection() : track));
        TabState home = destinations[0];
        View homeRoot = home.stack.isEmpty() ? home.current : home.stack.peekLast();
        if (homeRoot instanceof HomeView) ((HomeView) homeRoot).updateStationMotion();
        TabState musicTab = destinations[1];
        View musicRoot = musicTab.stack.isEmpty() ? musicTab.current : musicTab.stack.peekLast();
        boolean heardChanged = false;
        if (playing && item != null && "track".equals(item.type) && !item.key().equals(lastHeard)) {
            lastHeard = item.key();
            heardChanged = library.recordHeard(item);
            if (playingContainer != null && "station".equals(playingContainer.type)) smartDownloads.enqueue(item, false);
        }
        if (musicRoot instanceof ServiceView) {
            ServiceView musicScreen = (ServiceView) musicRoot;
            musicScreen.updatePlayback(item, playing);
            if (heardChanged) musicScreen.refreshListeningHistory();
        }
        if (item != null && playing && !media.isQueueStep() && !item.key().equals(lastRecordedPlayback)) {
            lastRecordedPlayback = item.key();
            if (isVideo(item)) collectionDirty = true;
            if (playingContainer != null && "station".equals(playingContainer.type)) library.record(playingContainer);
            else if (book) library.record(media.audiobookEdition());
            else library.record(item, playingContainer);
            refreshHome();
        }
    }

    void share(Catalog.Item item) { ShareCardDialog.show(this, item, getWindow()); }

    private static boolean isKinopoiskSource(String address) {
        Uri uri = Uri.parse(address);
        String host = uri.getHost();
        return "https".equals(uri.getScheme()) && ("kinopoisk.ru".equals(host) || (host != null && host.endsWith(".kinopoisk.ru")));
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
        content.setPadding(content.getPaddingLeft(), content.getPaddingTop(), content.getPaddingRight(),
                chromeClearance() + dp(16));
        body(content, "Кино ищется через poiskkino.dev. "
                + (catalog.hasCinemaSearchDemo() ? "Для поиска доступен демотокен. Личные ключи имеют приоритет. "
                        : "Для онлайн-поиска кино добавьте ключ poiskkino.dev. ")
                + "Поиск книг использует Google Books. "
                + (catalog.hasBundledBooksKey() ? "Ключ Google Books настроен в сборке. Личный ключ имеет приоритет."
                        : "Ключ Google Books можно добавить для собственной квоты."));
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
            case "ott-title": return "Кино";
            case "ott-channel": return "Канал";
            case "ott-showcase": case "ott-collection": return "Подборка";
            case "video": return "Видео";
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
