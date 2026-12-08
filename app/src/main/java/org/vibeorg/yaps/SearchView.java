package org.vibeorg.yaps;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;

final class SearchView extends FrameLayout implements TextWatcher {
    private static final long DEBOUNCE_MS = 180;
    private static final int PAGE_TILES = 24;
    private static final String FOCUS_HINT = "Поиск по всему";
    private static final int RESULT_LIMIT = 45;
    private static final String[] DOMAINS = {"Всё", "Музыка", "Кино", "Книги"};
    private static final String[][] SUBFILTERS = {
            {},
            {"Всё", "Треки", "Альбомы", "Исполнители", "Плейлисты"},
            {"Всё", "Можно смотреть"},
            {"Всё", "Книги", "Аудиокниги", "Комиксы", "Авторы", "Серии", "Сериалы", "Полки"}
    };
    private static final String[] CAROUSEL_FILTERS = {"Вся музыка", "Исполнители", "Альбомы", "Плейлисты"};
    private static final String[] CAROUSEL_TYPES = {"", "artist", "album", "playlist"};
    private static final String[][] SUBTYPES = {
            {},
            {"", "track", "album", "artist", "playlist"},
            {"", ""},
            {"", "book", "audiobook", "comic", "person", "bookseries", "bookserial", "bookshelf"}
    };

    private final MainActivity host;
    private final IosShelfUi ui;
    private final Catalog catalog;
    private final SearchRecents recents;
    private final ExecutorService network;
    private final BiConsumer<Catalog.Item, List<Catalog.Item>> play;
    private final EditText query;
    private final View clear;
    private final LinearLayout bar;
    private final LinearLayout field;
    private final LinearLayout header;
    private final ChromeFade headerShade;
    private final LinearLayout content;
    private final ScrollView scroll;
    private String settledTerm;
    private Runnable scheduled;
    private Future<?> inFlight;
    private List<Catalog.Item> matches = Collections.emptyList();
    private int generation;
    private int category;
    private int filter;
    private boolean loading;
    private boolean historyExpanded;
    private boolean keyboard;
    private boolean dismissOnDrag;
    private float downX;
    private float downY;
    private SearchResults results;
    private int tileLimit = PAGE_TILES;
    private boolean paging;
    private Mosaic resultGrid;
    private int renderedCount;
    private View pageFooter;
    private boolean restoringScroll;
    private boolean needsRedraw;
    private String similarArtistKey = "";
    private List<Catalog.Item> relatedArtists = Collections.emptyList();
    private boolean retainingResults;
    private boolean stretching;
    private int statusInset;
    private final int initialCategory;
    private Catalog.Item wizardArtist;
    private List<Catalog.Item> wizardAlbums = Collections.emptyList();
    private final BackdropSource backdrop;
    private final ViewTreeObserver.OnGlobalLayoutListener keyboardLayout = this::updateBar;

    SearchView(MainActivity host, Catalog catalog, SearchRecents recents, ExecutorService network,
               View backdrop, int initialCategory, Runnable close, BiConsumer<Catalog.Item, List<Catalog.Item>> play) {
        super(host);
        this.host = host;
        this.ui = new IosShelfUi(host);
        this.catalog = catalog;
        this.recents = recents;
        this.network = network;
        this.play = play;
        this.initialCategory = initialCategory;
        category = initialCategory;
        setTag("Поиск");
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setBackgroundColor(Color.BLACK);
        BackdropSource results = new BackdropSource(host);
        this.backdrop = results;
        addView(results, new LayoutParams(-1, -1));
        addBackdrop(results, backdrop);

        header = ui.column();
        scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        content = ui.column();
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        results.addView(scroll, new LayoutParams(-1, -1));
        headerShade = ChromeFade.header(this, scroll, ui.dp(56));
        addView(header, new LayoutParams(-1, -2, Gravity.TOP));
        bar = ui.row();
        bar.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(12));
        View back = ui.icon("iconDropleft", "Назад", 60, 24, Color.WHITE, () -> {
            if (!historyExpanded || !collapseExpandedSection()) close.run();
        });
        back.setBackground(ui.glass());
        LinearLayout.LayoutParams leading = new LinearLayout.LayoutParams(ui.dp(60), ui.dp(60));
        leading.rightMargin = ui.dp(8);
        bar.addView(back, leading);

        boolean lumen = DeveloperMenuView.settings(host).getBoolean("lumenInSearch", false);
        field = BottomChromeView.searchField(host, lumen, true);
        field.setId(R.id.search_focused_field);
        query = new EditText(host);
        query.setId(R.id.search_query);
        query.setContentDescription("Поисковый запрос");
        query.setText(host.sessionSearchQuery);
        query.setSelection(query.length());
        query.setHintTextColor(0x4dffffff);
        query.setTextColor(Color.WHITE);
        query.setTextSize(18);
        query.setTypeface(IosAssets.text(host, true));
        query.setSingleLine(true);
        query.setInputType(InputType.TYPE_CLASS_TEXT);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        query.setBackgroundColor(Color.TRANSPARENT);
        query.setPadding(ui.dp(lumen ? 12 : 8), 0, ui.dp(4), 0);
        query.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            hideIme();
            if (scheduled != null) {
                removeCallbacks(scheduled);
                scheduled.run();
            }
            return true;
        });
        field.addView(query, new LinearLayout.LayoutParams(0, -1, 1));
        clear = ui.icon("iconCross", "Стереть запрос", 24, 24, Color.WHITE, () -> {
            query.setText("");
            focusQuery();
        });
        clear.setVisibility(GONE);
        field.addView(clear);
        bar.addView(field, new LinearLayout.LayoutParams(0, ui.dp(60), 1));
        addView(bar, new LayoutParams(-1, -2, Gravity.BOTTOM));
        results.bindGlassIn(bar);
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
            if (!restoringScroll && y > oldY && y + scroll.getHeight() >= content.getHeight() - ui.dp(180)) loadMore();
        });
    }

    private void addBackdrop(BackdropSource results, View source) {
        if (source != null && source.getWidth() > 0 && source.getHeight() > 0) {
            int stride = Math.max(1, ui.dp(8));
            int width = Math.max(1, source.getWidth() / stride);
            int height = Math.max(1, source.getHeight() / stride);
            Bitmap snapshot = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas target = new Canvas(snapshot);
            target.scale((float) width / source.getWidth(), (float) height / source.getHeight());
            source.draw(target);
            SampledBackdrop.blur(snapshot, 6);
            ImageView background = new ImageView(host);
            background.setImageBitmap(snapshot);
            background.setScaleType(ImageView.ScaleType.FIT_XY);
            background.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            results.addView(background, new LayoutParams(-1, -1));
        }
        View dim = new View(host);
        dim.setBackgroundColor(0xd0000000);
        results.addView(dim, new LayoutParams(-1, -1));
    }

    void focusQuery() {
        query.requestFocus();
        query.post(() -> {
            if (!query.isShown() || !query.hasFocus()) return;
            InputMethodManager ime = host.getSystemService(InputMethodManager.class);
            if (ime != null) ime.showSoftInput(query, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = event.getX();
            downY = event.getY();
            dismissOnDrag = keyboard && downY < bar.getTop();
            stretching = keyboard && downY >= bar.getTop() && downX >= field.getLeft() + bar.getLeft();
        } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            float dy = event.getY() - downY;
            if (dismissOnDrag && Math.max(Math.abs(event.getX() - downX), Math.abs(dy)) > ui.dp(12)) {
                dismissOnDrag = false;
                hideIme();
            } else if (stretching && dy > ui.dp(6) && dy > Math.abs(event.getX() - downX)) {
                float share = dy / (dy + ui.dp(10) / .55f);
                field.setPivotY(0);
                field.setScaleY(1 + ui.dp(10) * share / Math.max(1, field.getHeight()));
                field.setScaleX(1 - ui.dp(16) * share / Math.max(1, field.getWidth()));
                if (dy >= ui.dp(24)) {
                    field.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                    hideIme();
                    releaseStretch();
                }
            }
        } else if (stretching && (event.getActionMasked() == MotionEvent.ACTION_UP
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL)) {
            releaseStretch();
        }
        return super.dispatchTouchEvent(event);
    }

    private void releaseStretch() {
        stretching = false;
        field.animate().scaleX(1).scaleY(1).setDuration(160).start();
    }

    private void hideIme() {
        InputMethodManager ime = host.getSystemService(InputMethodManager.class);
        if (ime != null) ime.hideSoftInputFromWindow(query.getWindowToken(), 0);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnGlobalLayoutListener(keyboardLayout);
        query.addTextChangedListener(this);
        refreshTrackPlayback(host.chromeMusic(), host.chromeMusicPlaying());
        if (!term().equals(settledTerm)) update();
        else if (needsRedraw) redrawAt(scroll.getScrollY());
        needsRedraw = false;
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnGlobalLayoutListener(keyboardLayout);
        query.removeTextChangedListener(this);
        needsRedraw |= paging;
        cancelLookup();
        content.animate().cancel();
        content.setAlpha(1);
        super.onDetachedFromWindow();
    }

    @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
    @Override public void onTextChanged(CharSequence text, int start, int before, int count) { update(); }
    @Override public void afterTextChanged(Editable value) {}

    private String term() {
        return query.getText().toString().trim();
    }

    private void update() {
        cancelLookup();
        host.sessionSearchQuery = query.getText().toString();
        settledTerm = null;
        wizardArtist = null;
        wizardAlbums = Collections.emptyList();
        String text = term();
        if (!text.isEmpty()) historyExpanded = false;
        clear.setVisibility(query.length() == 0 ? GONE : VISIBLE);
        String normalized = Catalog.normalize(text);
        updateBar();
        tileLimit = PAGE_TILES;
        scroll.scrollTo(0, 0);
        if (normalized.isEmpty()) {
            category = initialCategory;
            filter = 0;
            matches = Collections.emptyList();
            results = null;
            loading = false;
            retainingResults = false;
            settledTerm = text;
            query.setHint(FOCUS_HINT);
            draw();
            return;
        }
        retainingResults = !matches.isEmpty();
        loading = true;
        if (!retainingResults) draw();
        int request = generation;
        scheduled = () -> {
            scheduled = null;
            if (!isAttachedToWindow() || request != generation) return;
            SearchResults model = new SearchResults(text);
            int[] cursors = model.cursors(0, false);
            inFlight = network.submit(() -> {
                List<Catalog.Item> local = catalog.searchLocal(text);
                List<Catalog.Item> fixture = host.referenceState()
                        ? IosReferenceData.search(normalized, local) : Collections.emptyList();
                boolean useProviders = fixture.isEmpty() && text.length() <= 160;
                List<Catalog.Item> seeds = fixture.isEmpty() ? local : fixture;
                host.runOnUiThread(() -> {
                    if (request != generation || !isAttachedToWindow() || host.isDestroyed()) return;
                    matches = seeds;
                    results = null;
                    retainingResults = !seeds.isEmpty();
                    draw();
                });
                boolean online = useProviders && hasNetwork();
                SearchResults.Page[] titlePages = new SearchResults.Page[SearchResults.SOURCES];
                SearchResults.Page[] pages = !useProviders ? finishedPages()
                        : online ? catalog.searchPages(text, cursors, (source, page) -> host.runOnUiThread(() -> {
                            if (request != generation || !loading || !isAttachedToWindow() || host.isDestroyed()) return;
                            titlePages[source] = page;
                            SearchResults interim = new SearchResults(text);
                            interim.append(cursors, titlePages, seeds);
                            matches = interim.items(0);
                            retainingResults = !matches.isEmpty();
                            redrawAt(scroll.getScrollY());
                        })) : new SearchResults.Page[SearchResults.SOURCES];
                if (Thread.currentThread().isInterrupted()) return;
                model.append(cursors, pages, seeds);
                List<Catalog.Item> music = model.items(1);
                Catalog.Item artist = music.stream().filter(item -> "artist".equals(item.type)
                        && Catalog.normalize(item.title).equals(normalized)
                        && (!item.image.isEmpty() || !IosAssets.artworkKey(item).isEmpty())).findFirst().orElse(null);
                List<Catalog.Item> albums = artist == null ? Collections.emptyList() : catalog.searchArtistAlbums(artist, music, false);
                host.runOnUiThread(() -> {
                    if (request != generation || !isAttachedToWindow() || host.isDestroyed()) return;
                    inFlight = null;
                    loading = false;
                    settledTerm = text;
                    results = model;
                    matches = fixture.isEmpty() ? model.items(0) : fixture;
                    retainingResults = false;
                    wizardArtist = artist;
                    wizardAlbums = albums;
                    redrawAt(scroll.getScrollY());
                });
                if (online && artist != null && albums.isEmpty()) {
                    List<Catalog.Item> discography = catalog.searchArtistAlbums(artist, music, true);
                    if (!discography.isEmpty()) host.runOnUiThread(() -> {
                        if (request != generation || !isAttachedToWindow() || host.isDestroyed()) return;
                        wizardAlbums = discography;
                        if (category == 1 && filter == 0) redrawAt(scroll.getScrollY());
                    });
                }
            });
        };
        postDelayed(scheduled, DEBOUNCE_MS);
    }

    private boolean hasNetwork() {
        android.net.ConnectivityManager networkInfo = host.getSystemService(android.net.ConnectivityManager.class);
        return networkInfo != null && networkInfo.getActiveNetwork() != null;
    }

    private static SearchResults.Page[] finishedPages() {
        SearchResults.Page[] all = new SearchResults.Page[SearchResults.SOURCES];
        java.util.Arrays.fill(all, new SearchResults.Page(Collections.emptyList(), false));
        return all;
    }

    void setStatusInset(int inset) {
        statusInset = inset;
        header.setPadding(0, inset, 0, 0);
        updateHeaderInset();
    }

    private void updateHeaderInset() {
        int top = statusInset + ui.dp(56 * header.getChildCount());
        headerShade.height(top);
        scroll.setPadding(0, top, 0, 0);
    }

    private void selectCategory(int selected) {
        if (selected == category) return;
        category = selected;
        filter = 0;
        tileLimit = PAGE_TILES;
        scroll.scrollTo(0, 0);
        draw();
        if (!loading && results != null && results.hasFailure(selected)) fetchMore(selected, true);
    }

    private void loadMore() {
        if (loading || paging || results == null || !isAttachedToWindow()) return;
        if (DeveloperMenuView.settings(host).getBoolean("searchCarousels", false) && category == 0) return;
        if (visibleItems().size() > tileLimit) {
            tileLimit += PAGE_TILES;
            extendResults();
        } else if (results.hasMore(category)) {
            fetchMore(category, false);
        }
    }

    private void fetchMore(int service, boolean retry) {
        if (paging || loading || results == null) return;
        SearchResults model = results;
        int[] cursors = model.cursors(service, retry);
        if (java.util.Arrays.stream(cursors).allMatch(index -> index < 0)) return;
        paging = true;
        int request = generation;
        String text = term();
        if (service == category) extendResults();
        inFlight = network.submit(() -> {
            SearchResults.Page[] reply = hasNetwork() ? catalog.searchPages(text, cursors)
                    : new SearchResults.Page[SearchResults.SOURCES];
            if (Thread.currentThread().isInterrupted()) return;
            host.runOnUiThread(() -> {
                if (request != generation || !isAttachedToWindow() || results != model) return;
                paging = false;
                inFlight = null;
                model.append(cursors, reply, Collections.emptyList());
                matches = model.items(0);
                if (!retry) tileLimit += PAGE_TILES;
                extendResults();
            });
        });
    }

    private void redrawAt(int offset) {
        restoringScroll = true;
        draw();
        post(() -> {
            scroll.scrollTo(0, offset);
            restoringScroll = false;
        });
    }

    void refreshCinemaRows() {
        if (category == 2 && !loading && isAttachedToWindow()) redrawAt(scroll.getScrollY());
    }

    private void extendResults() {
        List<Catalog.Item> visible = visibleItems();
        if (renderedCount == 0 || visible.isEmpty()) {
            redrawAt(scroll.getScrollY());
            return;
        }
        if (pageFooter != null) content.removeView(pageFooter);
        pageFooter = null;
        appendVisible(visible);
        pageFooter();
    }

    private void appendVisible(List<Catalog.Item> visible) {
        int end = Math.min(visible.size(), tileLimit);
        for (int i = renderedCount; i < end; i++) {
            Catalog.Item item = visible.get(i);
            if (resultGrid == null) addResultRow(item, visible, true);
            else resultGrid.addView(card(item, visible, true), new LayoutParams(-1, -2));
        }
        renderedCount = end;
    }

    private void pageFooter() {
        if (paging) {
            LinearLayout placeholders = ui.row();
            for (int i = 0; i < 2; i++) {
                View tile = new View(host);
                tile.setBackground(ui.capsule(0x20ffffff, 8));
                LinearLayout.LayoutParams bounds = new LinearLayout.LayoutParams(0, ui.dp(92), 1);
                bounds.setMargins(ui.dp(4), ui.dp(12), ui.dp(4), 0);
                placeholders.addView(tile, bounds);
            }
            placeholders.setPadding(ui.dp(12), 0, ui.dp(12), 0);
            content.addView(placeholders);
            pageFooter = placeholders;
        } else if (results != null && results.hasFailure(category) && category != 0) {
            pageFooter = showError(false);
        }
    }

    private List<Catalog.Item> visibleItems() {
        List<Catalog.Item> visible = new ArrayList<>();
        boolean carousels = DeveloperMenuView.settings(host).getBoolean("searchCarousels", false);
        for (Catalog.Item item : category == 0 || results == null ? matches : results.items(category)) {
            if (category != 0 && domain(item) != category) continue;
            if (filter == 0 || (carousels ? CAROUSEL_TYPES[filter].equals(item.type)
                    : category == 2 ? availableMovie(item) : SUBTYPES[category][filter].equals(item.type))) visible.add(item);
        }
        return visible;
    }

    private void draw() {
        resultGrid = null;
        renderedCount = 0;
        pageFooter = null;
        header.removeAllViews();
        headerShade.setVisibility(GONE);
        updateHeaderInset();
        content.removeAllViews();
        content.setGravity(Gravity.TOP);
        scroll.scrollTo(0, 0);
        if (Catalog.normalize(term()).isEmpty()) {
            drawZeroState();
            return;
        }
        if (loading && !retainingResults) {
            addSkeleton();
            return;
        }
        boolean unavailable = results != null && results.hasFailure(category);
        if (matches.isEmpty() && !loading && !hasNetwork() && unavailable) {
            showError(true);
            return;
        }
        if (matches.isEmpty() && !loading && !unavailable && (results == null || !results.hasFailure(0))) {
            centeredMessage("Ничего такого не нашлось");
            return;
        }
        boolean carousels = DeveloperMenuView.settings(host).getBoolean("searchCarousels", false);
        if (carousels && category == 0) {
            if (matches.isEmpty() && !loading && unavailable) showError(true);
            else drawCarousels();
            return;
        }
        if (carousels) {
            LinearLayout top = ui.row();
            top.setPadding(ui.dp(8), 0, ui.dp(16), 0);
            top.addView(ui.icon("iconDropleft", "Назад к разделам", 44, 24,
                    Color.WHITE, this::collapseExpandedSection));
            top.addView(ui.headline(DOMAINS[category], 24, Color.WHITE));
            header.addView(top, new LinearLayout.LayoutParams(-1, ui.dp(56)));
        } else header.addView(ui.tabs(DOMAINS, category, false, selected -> {
            selectCategory(selected);
        }), new LinearLayout.LayoutParams(-1, ui.dp(56)));
        List<Catalog.Item> section = results == null ? matches : results.items(category);
        boolean hasFilters = carousels ? category == 1 : category != 0;
        if (hasFilters && (!section.isEmpty() || loading)) {
            String[] labels = carousels ? CAROUSEL_FILTERS : SUBFILTERS[category];
            header.addView(ui.tabs(labels, filter, true, selected -> {
                if (filter == selected) return;
                filter = selected;
                tileLimit = PAGE_TILES;
                scroll.scrollTo(0, 0);
                draw();
            }), new LinearLayout.LayoutParams(-1, ui.dp(56)));
        }
        headerShade.setVisibility(VISIBLE);
        updateHeaderInset();
        List<Catalog.Item> visible = visibleItems();
        if (category == 1 && filter == 0 && wizardArtist != null && !wizardAlbums.isEmpty()) drawMusicWizard();
        if (visible.isEmpty()) {
            if (paging) addSkeleton();
            else if (unavailable) showError(true);
            else centeredMessage("Ничего такого не нашлось");
        } else {
            if (category == 0) {
                resultGrid = new Mosaic();
                resultGrid.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(12));
                content.addView(resultGrid, new LinearLayout.LayoutParams(-1, -2));
            }
            appendVisible(visible);
            pageFooter();
        }
    }

    private void drawMusicWizard() {
        Catalog.Item artist = wizardArtist;
        List<Catalog.Item> releases = wizardAlbums;
        LinearLayout wizard = ui.column();
        wizard.setTag("music-search-wizard");
        wizard.setBackground(ui.capsule(0x20ffffff, 24));
        wizard.setClipToOutline(true);
        wizard.setPadding(0, ui.dp(12), 0, ui.dp(12));
        LinearLayout.LayoutParams inset = new LinearLayout.LayoutParams(-1, -2);
        inset.setMargins(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(16));
        content.addView(wizard, inset);
        LinearLayout top = ui.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(12));
        wizard.addView(top);
        View portrait = SearchEntity.artwork(host, artist, 40);
        top.addView(portrait, new LinearLayout.LayoutParams(ui.dp(80), ui.dp(80)));
        LinearLayout names = ui.column();
        names.setPadding(ui.dp(12), 0, ui.dp(4), 0);
        TextView title = ui.text(artist.title, 16, Color.WHITE, true);
        ui.lines(title, 1);
        names.addView(title);
        names.addView(ui.text("Исполнитель", 14, IosShelfUi.SUBTITLE, false));
        top.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
        portrait.setOnClickListener(v -> open(artist, releases, true));
        names.setOnClickListener(v -> open(artist, releases, true));
        top.addView(host.favoriteControl(artist, "", 36), new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)));
        View playArtist = ui.icon("iconPlay", "Слушать " + artist.title, 40, 20, Color.WHITE,
                () -> host.playArtistMix(artist));
        playArtist.setBackground(ui.capsule(0x42ffffff, 24));
        top.addView(playArtist);
        wizard.addView(ui.rail(12, 8, (row, viewport) -> {
            float width = IosContentLayout.shelfCard(viewport, 3, 8, 130);
            for (Catalog.Item album : releases) addCarouselTile(row, card(album, releases, true), width);
        }));
    }

    private View showError(boolean centered) {
        if (centered) centeredMessage(hasNetwork() ? "Не удалось загрузить результаты" : "Нет подключения к интернету");
        TextView retry = ui.text("Попробовать снова", 16, Color.WHITE, true);
        retry.setGravity(Gravity.CENTER);
        retry.setOnClickListener(v -> fetchMore(category, true));
        content.addView(retry, new LinearLayout.LayoutParams(-1, ui.dp(52)));
        return retry;
    }

    boolean collapseExpandedSection() {
        if (historyExpanded) {
            historyExpanded = false;
            draw();
            updateBar();
            return true;
        }
        if (category == 0 || !DeveloperMenuView.settings(host).getBoolean("searchCarousels", false)) return false;
        category = 0;
        filter = 0;
        draw();
        return true;
    }

    private void drawCarousels() {
        content.setGravity(Gravity.TOP);
        if (matches.isEmpty()) {
            for (int group = 1; group <= 3; group++) {
                View title = new View(host);
                title.setBackground(ui.capsule(0x16ffffff, 4));
                LinearLayout.LayoutParams titleFrame = new LinearLayout.LayoutParams(ui.dp(96), ui.dp(16));
                titleFrame.setMargins(ui.dp(16), ui.dp(14), 0, ui.dp(18));
                content.addView(title, titleFrame);
                boolean square = group == 1;
                addSmallRail((row, viewport) -> {
                    float width = IosContentLayout.shelfCard(viewport, 4, 8, 120);
                    float height = square ? width : width * 1.5f;
                    int placeholders = Math.round((viewport - 16 - IosContentLayout.PEEK) / (width + 8)) + 1;
                    for (int j = 0; j < placeholders; j++) {
                        LinearLayout card = ui.column();
                        View cover = new View(host);
                        cover.setBackground(ui.capsule(0x16ffffff, 8));
                        card.addView(cover, new LinearLayout.LayoutParams(-1, ui.dp(height)));
                        for (float share : new float[]{.8f, .55f}) {
                            View bar = new View(host);
                            bar.setBackground(ui.capsule(0x16ffffff, 4));
                            LinearLayout.LayoutParams barFrame = new LinearLayout.LayoutParams(
                                    ui.dp(width * share), ui.dp(12));
                            barFrame.topMargin = ui.dp(4);
                            card.addView(bar, barFrame);
                        }
                        addCarouselTile(row, card, width);
                    }
                });
            }
            return;
        }
        Map<Integer, List<Catalog.Item>> bySection = new LinkedHashMap<>();
        for (Catalog.Item item : matches) {
            bySection.computeIfAbsent(domain(item), ignored -> new ArrayList<>()).add(item);
        }
        for (Map.Entry<Integer, List<Catalog.Item>> group : bySection.entrySet()) {
            int id = group.getKey();
            ui.heading(content, DOMAINS[id], () -> {
                hideIme();
                selectCategory(id);
            }, 8, 12);
            addCarousel(group.getValue(), true);
        }
    }

    private void addSmallRail(BiConsumer<LinearLayout, Float> fill) {
        HorizontalScrollView rail = ui.rail(16, 4, fill);
        content.addView(rail, new LinearLayout.LayoutParams(-1, -2));
    }

    private void addCarouselTile(LinearLayout row, View child, float width) {
        LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(ui.dp(width), -2);
        frame.rightMargin = ui.dp(8);
        row.addView(child, frame);
    }

    private void addCarousel(List<Catalog.Item> items, boolean remember) {
        addSmallRail((row, viewport) -> {
            float width = IosContentLayout.shelfCard(viewport, 4, 8, 120);
            for (int i = 0; i < Math.min(RESULT_LIMIT, items.size()); i++) {
                Catalog.Item item = items.get(i);
                View tile = card(item, items, remember);
                tile.setMinimumHeight(ui.dp(width * (IosShelfUi.poster(item) ? 1.5f : 1f) + 54));
                addCarouselTile(row, tile, width);
            }
        });
    }

    private void updateBar() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsets insets = getRootWindowInsets();
            keyboard = insets != null && insets.isVisible(WindowInsets.Type.ime());
        } else {
            Rect available = new Rect();
            getRootView().getWindowVisibleDisplayFrame(available);
            keyboard = getRootView().getHeight() - available.bottom > ui.dp(120);
        }
        int safeBottom = host.chromeClearance() - ui.dp(BottomChromeView.BAR_HEIGHT
                + BottomChromeView.TAB_HEIGHT + BottomChromeView.GAP - BottomChromeView.DROP);
        int bottom = keyboard ? ui.dp(12) : Math.max(ui.dp(12), safeBottom);
        int side = ui.dp(16);
        if (bar.getPaddingBottom() != bottom || bar.getPaddingLeft() != side) bar.setPadding(side, 0, side, bottom);
        if (content.getPaddingBottom() != bottom + ui.dp(72)) content.setPadding(0, 0, 0, bottom + ui.dp(72));
        if (query.isCursorVisible() != keyboard) query.setCursorVisible(keyboard);
    }

    private void centeredMessage(String message) {
        TextView label = ui.headline(message, 24, Color.WHITE);
        label.setGravity(Gravity.CENTER);
        View status = SearchStatus.create(label);
        status.setTranslationY(-scroll.getPaddingTop() / 2f);
        label.setPadding(ui.dp(32), 0, ui.dp(32), 0);
        content.setGravity(Gravity.CENTER);
        content.addView(status, new LinearLayout.LayoutParams(-1, -2));
    }

    private void drawZeroState() {
        List<Catalog.Item> found = recents.load();
        if (!found.isEmpty()) {
            if (historyExpanded) {
                for (Catalog.Item item : found) addResultRow(item, found, false);
                return;
            }
            boolean carousel = DeveloperMenuView.settings(host).getBoolean("searchCarousels", false);
            LinearLayout historyBar = ui.row();
            LinearLayout leading = ui.column();
            ui.heading(leading, "Искали недавно", carousel ? () -> {
                hideIme();
                historyExpanded = true;
                draw();
                updateBar();
            } : null, 8, 12);
            historyBar.addView(leading, new LinearLayout.LayoutParams(0, -2, 1));
            View erase = ui.icon("iconCross", "Удалить историю поиска", 44, 20,
                    IosShelfUi.SUBTITLE, this::confirmClear);
            LinearLayout.LayoutParams eraseFrame = new LinearLayout.LayoutParams(ui.dp(44), ui.dp(44));
            eraseFrame.rightMargin = ui.dp(8);
            historyBar.addView(erase, eraseFrame);
            content.addView(historyBar);
            if (carousel) addCarousel(found.subList(0, Math.min(found.size(), SearchRecents.PREVIEW_LIMIT)), false);
            else addHistoryGrid(found);
            return;
        }
        historyExpanded = false;
        if (host.referenceState()) {
            addDiscovery(2, "Что смотреть на выходных", IosReferenceData.weekend(true));
            for (int domain : new int[]{1, 3}) {
                List<Catalog.Item> items = new ArrayList<>();
                if (domain == 1) items.add(IosReferenceData.aquarium());
                for (Catalog.Item item : catalog.local()) {
                    if ((domain == 1 ? "artist" : "book").equals(item.type)) items.add(item);
                    if (items.size() >= SearchRecents.PREVIEW_LIMIT) break;
                }
                addDiscovery(domain, domain == 1 ? "Музыка для вас" : "Вам может понравиться", items);
            }
        } else {
            List<Catalog.Item> weekend = host.discoveryShelf(2).items;
            for (Catalog.Shelf shelf : host.cinemaFeed().rows) {
                if ("Смотреть на выходных".equals(shelf.title) && !shelf.items.isEmpty()) weekend = shelf.items;
            }
            addDiscovery(2, "Что смотреть на выходных", weekend);
            List<Catalog.Item> artists = host.searchArtists();
            Catalog.Item seed = artists.isEmpty() ? null : artists.get(0);
            List<Catalog.Item> history = host.listeningHistory();
            if (!history.isEmpty()) {
                Catalog.Item latest = history.get(0);
                for (Catalog.Item artist : artists) {
                    if (artist.id.equals(latest.artistId) || artist.title.equalsIgnoreCase(latest.subtitle)) {
                        seed = artist;
                        break;
                    }
                }
            }
            if (seed != null && !seed.key().equals(similarArtistKey)) {
                similarArtistKey = seed.key();
                relatedArtists = Collections.emptyList();
                String requested = similarArtistKey;
                host.loadRelatedMusicians(seed, live -> {
                    if (!requested.equals(similarArtistKey) || live.isEmpty() || live.equals(relatedArtists)) return;
                    relatedArtists = live;
                    refreshDiscovery();
                });
            }
            addDiscovery(1, "Музыка для вас", relatedArtists.isEmpty() ? artists : relatedArtists);
            addDiscovery(3, "Вам может понравиться", host.discoveryShelf(3).items);
        }
    }

    void refreshDiscovery() {
        if (host.referenceState() || !isAttachedToWindow() || query.length() > 0 || !recents.load().isEmpty()) return;
        int verticalOffset = scroll.getScrollY();
        int[] horizontalOffsets = new int[4];
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            if (child instanceof HorizontalScrollView && child.getTag() instanceof Integer) {
                horizontalOffsets[(int) child.getTag()] = child.getScrollX();
            }
        }
        content.removeAllViews();
        drawZeroState();
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            if (!(child instanceof HorizontalScrollView) || !(child.getTag() instanceof Integer)) continue;
            int offset = horizontalOffsets[(int) child.getTag()];
            if (offset > 0) child.post(() -> child.scrollTo(offset, 0));
        }
        if (verticalOffset > 0) scroll.post(() -> {
            if (query.length() == 0 && !historyExpanded) scroll.scrollTo(0, verticalOffset);
        });
    }

    private void addDiscovery(int domain, String title, List<Catalog.Item> items) {
        if (items.isEmpty()) return;
        content.setGravity(Gravity.TOP);
        ui.heading(content, title, () -> new CatalogShelves(host).open(title, items, domain), domain == 2 ? 8 : 24, 12, 24);
        HorizontalScrollView strip = discoveryRail(items);
        strip.setTag(domain);
        content.addView(strip, new LinearLayout.LayoutParams(-1, -2));
    }

    HorizontalScrollView discoveryRail(List<Catalog.Item> items) {
        return ui.rail(16, 8, (row, viewport) -> {
            float width = IosContentLayout.mediumMusicCard(viewport);
            for (Catalog.Item item : items) {
                addCarouselTile(row, card(item, items, true, MusicCardView.Size.MEDIUM), width);
            }
        });
    }

    private void addHistoryGrid(List<Catalog.Item> items) {
        Mosaic grid = new Mosaic();
        grid.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(12));
        for (Catalog.Item item : items) grid.addView(card(item, items, false), new LayoutParams(-1, -2));
        content.addView(grid, new LinearLayout.LayoutParams(-1, -2));
    }

    private void confirmClear() {
        new AlertDialog.Builder(host).setTitle("Удалить историю поиска?")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить", (dialog, which) -> {
                    recents.clear();
                    historyExpanded = false;
                    draw();
                    updateBar();
                }).show();
    }

    private void addSkeleton() {
        content.setGravity(Gravity.TOP);
        Mosaic grid = new Mosaic();
        grid.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(12));
        int[] shapes = {0, 1, 2, 1, 1, 2, 1, 1, 2, 0, 1, 1};
        for (int i = 0; i < shapes.length; i++) {
            int shape = shapes[i];
            LinearLayout tile = ui.column();
            AspectFrame cover = new AspectFrame(shape == 1 ? 1.5f : 1f);
            cover.setBackground(ui.capsule(0x16ffffff, shape == 0 ? 250 : 8));
            tile.addView(cover, new LinearLayout.LayoutParams(-1, -2));
            int bars = shape == 0 ? 1 : 2;
            for (int j = 0; j < bars; j++) {
                View line = new View(host);
                line.setBackground(ui.capsule(0x16ffffff, 4));
                LinearLayout gap = ui.row();
                if (shape == 0) gap.setGravity(Gravity.CENTER);
                gap.addView(line, new LinearLayout.LayoutParams(0, ui.dp(12), j == 0 ? .8f : .55f));
                gap.addView(new View(host), new LinearLayout.LayoutParams(0, 1, j == 0 ? .2f : .45f));
                LinearLayout.LayoutParams lineBox = new LinearLayout.LayoutParams(-1, -2);
                lineBox.topMargin = ui.dp(5);
                tile.addView(gap, lineBox);
            }
            grid.addView(tile, new LayoutParams(-1, -2));
        }
        content.addView(grid, new LinearLayout.LayoutParams(-1, -2));
    }

    private View card(Catalog.Item item, List<Catalog.Item> context, boolean remember) {
        return card(item, context, remember, MusicCardView.Size.SMALL);
    }

    private View card(Catalog.Item item, List<Catalog.Item> context, boolean remember, MusicCardView.Size size) {
        boolean round = SearchEntity.round(item);
        float aspect = SearchEntity.poster(item) ? 1.5f : 1f;
        AspectFrame artwork = new AspectFrame(aspect);
        boolean music = IosShelfUi.music(item) || "station".equals(item.type);
        View cover = SearchEntity.artwork(host, item, round ? 250 : music ? 12 : 8);
        if ("track".equals(item.type)) {
            BackdropSource trackArt = new BackdropSource(host);
            trackArt.addView(cover, new LayoutParams(-1, -1));
            artwork.addView(trackArt, new LayoutParams(-1, -1));
            FrameLayout.LayoutParams pin = new LayoutParams(ui.dp(40), ui.dp(40), Gravity.BOTTOM | Gravity.LEFT);
            pin.setMargins(ui.dp(6), 0, 0, ui.dp(6));
            FrameLayout button = trackButton(item, 40, 20, () -> play(item, context, remember));
            artwork.addView(button, pin);
            trackArt.glass(button, 16, 0x45ffffff, 0x28ffffff);
        } else artwork.addView(cover, new LayoutParams(-1, -1));
        String subtitleText = SearchEntity.subtitle(item);
        if (music) {
            MusicCardView tile = new MusicCardView(host, artwork, item.title, subtitleText, round, size, null, true);
            tile.setTag(item.key());
            IosShelfUi.pressScale(tile, .97f);
            tile.setOnClickListener(view -> open(item, context, remember));
            return tile;
        }
        LinearLayout card = ui.column();
        card.addView(artwork, new LinearLayout.LayoutParams(-1, -2));
        TextView title = ui.text(item.title, 13, Color.WHITE, false);
        ui.lines(title, 2);
        if (round) title.setGravity(Gravity.CENTER_HORIZONTAL);
        title.setPadding(0, ui.dp(6), ui.dp(round ? 0 : 8), 0);
        card.addView(title, new LinearLayout.LayoutParams(-1, -2));
        if (!subtitleText.isEmpty()) {
            TextView subtitle = ui.text(subtitleText, 13, IosShelfUi.SUBTITLE, false);
            ui.lines(subtitle, 1);
            subtitle.setPadding(0, 0, ui.dp(round ? 0 : 8), 0);
            if (round) subtitle.setGravity(Gravity.CENTER_HORIZONTAL);
            card.addView(subtitle, new LinearLayout.LayoutParams(-1, -2));
        }
        card.setTag(item.key());
        IosShelfUi.pressScale(card, .97f);
        card.setOnClickListener(view -> open(item, context, remember));
        return card;
    }

    private List<Catalog.Item> availabilityRows;

    private void addResultRow(Catalog.Item item, List<Catalog.Item> context, boolean remember) {
        content.setGravity(Gravity.TOP);
        View playTrack = "track".equals(item.type)
                ? trackButton(item, 32, 16, () -> play(item, context, remember)) : null;
        if (playTrack != null) backdrop.glass(playTrack, 16, 0x45ffffff, 0x28ffffff);
        if (category == 2 && context != availabilityRows) {
            availabilityRows = context;
            catalog.loadMovieAvailability(context, () -> host.runOnUiThread(host::cinemaAvailabilityChanged));
        }
        Runnable watch = category == 2 && availableMovie(item) ? () -> {
            if (remember) recents.remember(item);
            host.play(item, Collections.emptyList());
        } : null;
        CatalogResultRow.appendSearch(host, ui, content, item, domain(item),
                () -> open(item, context, remember), playTrack, watch);
    }

    private void open(Catalog.Item item, List<Catalog.Item> context, boolean remember) {
        if (remember && !item.id.startsWith("qa-search-")) recents.remember(item);
        if ("track".equals(item.type)) host.openSearchTrack(item, context);
        else host.open(item);
    }

    private final Map<FrameLayout, Catalog.Item> trackButtons = new java.util.WeakHashMap<>();

    private FrameLayout trackButton(Catalog.Item track, int size, int icon, Runnable play) {
        FrameLayout button = ui.icon("iconPlay", "Слушать " + track.title, size, icon, Color.WHITE, play);
        button.setBackground(ui.glass());
        trackButtons.put(button, track);
        updateTrackButton(button, track, host.chromeMusic(), host.chromeMusicPlaying());
        return button;
    }

    void refreshTrackPlayback(Catalog.Item active, boolean playing) {
        for (Map.Entry<FrameLayout, Catalog.Item> entry : trackButtons.entrySet()) {
            updateTrackButton(entry.getKey(), entry.getValue(), active, playing);
        }
    }

    private void updateTrackButton(FrameLayout button, Catalog.Item track, Catalog.Item active, boolean playing) {
        boolean pause = playing && active != null && active.key().equals(track.key());
        if (button.isSelected() == pause) return;
        button.setSelected(pause);
        IosAssets.apply((ImageView) button.getChildAt(0), pause ? "iconPause" : "iconPlay");
        button.setContentDescription((pause ? "Приостановить " : "Слушать ") + track.title);
    }

    private void play(Catalog.Item item, List<Catalog.Item> context, boolean remember) {
        if (remember && !item.id.startsWith("qa-search-")) recents.remember(item);
        play.accept(item, context);
    }

    private boolean availableMovie(Catalog.Item item) {
        return SearchEntity.canWatch(item) || catalog.cachedWatchable(item);
    }

    private static int domain(Catalog.Item item) { return SearchResults.domain(item); }

    private void cancelLookup() {
        generation++;
        paging = false;
        if (scheduled != null) {
            removeCallbacks(scheduled);
            scheduled = null;
        }
        if (inFlight != null) {
            inFlight.cancel(true);
            inFlight = null;
        }
    }

    private final class AspectFrame extends FrameLayout {
        private final float aspect;

        AspectFrame(float aspect) {
            super(host);
            this.aspect = aspect;
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(Math.round(width * aspect), MeasureSpec.EXACTLY));
        }
    }

    /** iOS MosaicGrid uses fixed index-to-column assignment and independent column heights. */
    private final class Mosaic extends ViewGroup {
        private int[] left = new int[0];
        private int[] top = new int[0];

        Mosaic() {
            super(host);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int fullWidth = Math.max(0, width - getPaddingLeft() - getPaddingRight());
            int gap = ui.dp(8);
            int rowGap = ui.dp(16);
            int columns = IosContentLayout.mosaicColumns(fullWidth, gap, ui.dp(150));
            float columnWidth = Math.max(0, (fullWidth - gap * (columns - 1f)) / columns);
            int[] heights = new int[columns];
            left = new int[getChildCount()];
            top = new int[getChildCount()];
            int maxBottom = 0;
            for (int i = 0; i < getChildCount(); i++) {
                int column = i % columns;
                View child = getChildAt(i);
                int start = Math.round(column * (columnWidth + gap));
                int end = Math.round(column * (columnWidth + gap) + columnWidth);
                child.measure(MeasureSpec.makeMeasureSpec(end - start, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                left[i] = getPaddingLeft() + start;
                top[i] = getPaddingTop() + heights[column];
                int bottom = heights[column] + child.getMeasuredHeight();
                heights[column] = bottom + rowGap;
                maxBottom = Math.max(bottom, maxBottom);
            }
            setMeasuredDimension(width, resolveSize(maxBottom + getPaddingTop() + getPaddingBottom(), heightSpec));
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                child.layout(left[i], top[i], left[i] + child.getMeasuredWidth(), top[i] + child.getMeasuredHeight());
            }
        }
    }
}
