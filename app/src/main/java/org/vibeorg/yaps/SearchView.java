package org.vibeorg.yaps;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.RenderEffect;
import android.graphics.Rect;
import android.graphics.Shader;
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
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;

final class SearchView extends FrameLayout implements TextWatcher {
    private static final long DEBOUNCE_MS = 400;
    private static final int RESULT_LIMIT = 45;
    private static final String[] DOMAINS = {"Всё", "Музыка", "Кино", "Книги"};
    private static final String[][] SUBFILTERS = {
            {},
            {"Всё", "Треки", "Альбомы", "Исполнители", "Плейлисты"},
            {"Всё", "Можно смотреть"},
            {"Всё", "Книги", "Аудиокниги", "Комиксы", "Авторы", "Серии", "Сериалы", "Полки"}
    };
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
    private final View back;
    private final FrameLayout compactPlayer;
    private final LinearLayout header;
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
    private boolean keyboard;
    private boolean dismissOnDrag;
    private float downX;
    private float downY;
    private String compactItemKey = "";
    private final ViewTreeObserver.OnGlobalLayoutListener keyboardLayout = this::updateBar;

    SearchView(MainActivity host, Catalog catalog, SearchRecents recents, ExecutorService network,
               View backdrop, Runnable close, BiConsumer<Catalog.Item, List<Catalog.Item>> play) {
        super(host);
        this.host = host;
        this.ui = new IosShelfUi(host);
        this.catalog = catalog;
        this.recents = recents;
        this.network = network;
        this.play = play;
        setTag("Поиск");
        setBackgroundColor(Color.BLACK);
        addBackdrop(backdrop);

        header = ui.column();
        scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        content = ui.column();
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, -1));
        addView(header, new LayoutParams(-1, -2, Gravity.TOP));
        scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> {
            if (header.getChildCount() != 0) {
                GradientDrawable shade = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{0xe0000000, 0x93000000, 0x2c000000});
                shade.setAlpha(Math.round(255 * Math.min(1f, (float) y / ui.dp(24))));
                header.setBackground(shade);
            }
        });

        bar = ui.row();
        bar.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(12));
        back = ui.icon("iconDropleft", "Назад", 60, 24, Color.WHITE, close);
        back.setBackground(ui.glass());
        LinearLayout.LayoutParams leading = new LinearLayout.LayoutParams(ui.dp(60), ui.dp(60));
        leading.rightMargin = ui.dp(8);
        bar.addView(back, leading);

        LinearLayout field = ui.row();
        field.setId(R.id.search_focused_field);
        field.setBackground(ui.glass());
        field.setPadding(ui.dp(18), 0, ui.dp(18), 0);
        boolean lumen = DeveloperMenuView.settings(host).getBoolean("lumenInSearch", false);
        BottomChromeView.addSearchGlyph(host, field, lumen, 0x99ffffff);
        query = new EditText(host);
        query.setId(R.id.search_query);
        query.setContentDescription("Поисковый запрос");
        query.setHint("Поиск по всему");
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
        clear = ui.icon("iconCross", "Стереть запрос", 24, 24, Color.WHITE, () -> query.setText(""));
        clear.setVisibility(GONE);
        field.addView(clear);
        bar.addView(field, new LinearLayout.LayoutParams(0, ui.dp(60), 1));
        compactPlayer = new FrameLayout(host);
        compactPlayer.setBackground(ui.glass());
        compactPlayer.setContentDescription("Открыть плеер");
        compactPlayer.setOnClickListener(v -> host.openChromePlayer());
        LinearLayout.LayoutParams trailing = new LinearLayout.LayoutParams(ui.dp(60), ui.dp(60));
        trailing.leftMargin = ui.dp(8);
        bar.addView(compactPlayer, trailing);
        addView(bar, new LayoutParams(-1, -2, Gravity.BOTTOM));
        compactPlayer.setVisibility(GONE);
    }

    private void addBackdrop(View source) {
        if (source != null && source.getWidth() > 0 && source.getHeight() > 0) {
            int stride = Build.VERSION.SDK_INT >= 31 ? 2 : Math.max(1, ui.dp(8));
            int width = Math.max(1, source.getWidth() / stride);
            int height = Math.max(1, source.getHeight() / stride);
            Bitmap snapshot = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas target = new Canvas(snapshot);
            target.scale((float) width / source.getWidth(), (float) height / source.getHeight());
            source.draw(target);
            if (Build.VERSION.SDK_INT < 31) SampledBackdrop.blur(snapshot, 6);
            ImageView background = new ImageView(host);
            background.setImageBitmap(snapshot);
            background.setScaleType(ImageView.ScaleType.FIT_XY);
            background.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            if (Build.VERSION.SDK_INT >= 31) {
                float radius = ui.dp(50);
                background.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
            }
            addView(background, new LayoutParams(-1, -1));
        }
        View dim = new View(host);
        dim.setBackgroundColor(0x99000000);
        addView(dim, new LayoutParams(-1, -1));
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
        } else if (dismissOnDrag && event.getActionMasked() == MotionEvent.ACTION_MOVE
                && Math.max(Math.abs(event.getX() - downX), Math.abs(event.getY() - downY)) > ui.dp(12)) {
            dismissOnDrag = false;
            hideIme();
        }
        return super.dispatchTouchEvent(event);
    }

    private void hideIme() {
        InputMethodManager ime = host.getSystemService(InputMethodManager.class);
        if (ime != null) ime.hideSoftInputFromWindow(query.getWindowToken(), 0);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnGlobalLayoutListener(keyboardLayout);
        query.addTextChangedListener(this);
        if (!term().equals(settledTerm)) update();
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnGlobalLayoutListener(keyboardLayout);
        query.removeTextChangedListener(this);
        cancelLookup();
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
        settledTerm = null;
        String text = term();
        clear.setVisibility(query.length() == 0 ? GONE : VISIBLE);
        String normalized = Catalog.normalize(text);
        updateBar();
        if (normalized.isEmpty()) {
            category = 0;
            filter = 0;
            matches = Collections.emptyList();
            loading = false;
            draw();
            return;
        }
        List<Catalog.Item> local = catalog.searchLocal(text);
        List<Catalog.Item> fixture = host.referenceState()
                ? IosReferenceData.search(normalized, local) : Collections.emptyList();
        matches = fixture.isEmpty() ? local : Collections.emptyList();
        loading = text.length() <= 160;
        if (!loading) settledTerm = text;
        draw();
        if (!loading) return;
        int request = generation;
        scheduled = () -> {
            scheduled = null;
            if (!isAttachedToWindow() || host.isDestroyed() || request != generation) return;
            if (!fixture.isEmpty()) {
                loading = false;
                settledTerm = text;
                matches = fixture;
                draw();
                return;
            }
            inFlight = network.submit(() -> {
                List<Catalog.Item> remote = catalog.searchLive(text);
                if (Thread.currentThread().isInterrupted()) return;
                host.runOnUiThread(() -> {
                    if (!isAttachedToWindow() || host.isDestroyed() || request != generation) return;
                    inFlight = null;
                    loading = false;
                    settledTerm = text;
                    if (remote.isEmpty() && !local.isEmpty() && category == 0) return;
                    int previousOffset = scroll.getScrollY();
                    Map<String, Catalog.Item> ranked = new LinkedHashMap<>();
                    for (Catalog.Item item : remote) ranked.put(item.key(), item);
                    for (Catalog.Item item : local) ranked.putIfAbsent(item.key(), item);
                    matches = new ArrayList<>(ranked.values());
                    draw();
                    if (previousOffset > 0) {
                        scroll.post(() -> {
                            if (request == generation) scroll.scrollTo(0, previousOffset);
                        });
                    }
                });
            });
        };
        postDelayed(scheduled, fixture.isEmpty() ? DEBOUNCE_MS : 1300);
    }

    private void draw() {
        header.removeAllViews();
        header.setBackgroundColor(Color.TRANSPARENT);
        scroll.setPadding(0, 0, 0, 0);
        content.removeAllViews();
        scroll.scrollTo(0, 0);
        if (Catalog.normalize(term()).isEmpty()) {
            drawZeroState();
            return;
        }
        if (matches.isEmpty() && !loading) {
            centeredMessage("Ничего такого не нашлось");
            return;
        }
        boolean carousels = DeveloperMenuView.settings(host).getBoolean("searchCarousels", false);
        if (carousels && category == 0) {
            drawCarousels();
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
            if (category == selected) return;
            category = selected;
            filter = 0;
            draw();
        }), new LinearLayout.LayoutParams(-1, ui.dp(56)));
        List<Catalog.Item> section = new ArrayList<>();
        for (Catalog.Item item : matches) {
            if (category == 0 || domain(item) == category) section.add(item);
        }
        if (category != 0 && (!section.isEmpty() || loading)) {
            header.addView(ui.tabs(SUBFILTERS[category], filter, true, selected -> {
                if (filter == selected) return;
                filter = selected;
                draw();
            }), new LinearLayout.LayoutParams(-1, ui.dp(56)));
        }
        scroll.setPadding(0, ui.dp(56 * header.getChildCount()), 0, 0);
        List<Catalog.Item> visible = new ArrayList<>();
        for (Catalog.Item item : section) {
            if (filter == 0 || (category == 2 ? availableMovie(item)
                    : SUBTYPES[category][filter].equals(item.type))) visible.add(item);
        }
        if (visible.isEmpty()) {
            if (loading) addSkeleton();
            else centeredMessage("Ничего такого не нашлось");
        } else if (category == 0) {
            addGrid(visible, true, false);
        } else {
            for (int i = 0; i < Math.min(visible.size(), RESULT_LIMIT); i++) {
                addResultRow(visible.get(i), visible);
            }
        }
    }

    boolean collapseExpandedSection() {
        if (category == 0 || !DeveloperMenuView.settings(host).getBoolean("searchCarousels", false)) return false;
        category = 0;
        filter = 0;
        draw();
        return true;
    }

    private void drawCarousels() {
        content.setGravity(Gravity.TOP);
        int width = carouselWidth();
        if (matches.isEmpty()) {
            for (int group = 1; group <= 3; group++) {
                View title = new View(host);
                title.setBackground(ui.capsule(0x16ffffff, 4));
                LinearLayout.LayoutParams titleFrame = new LinearLayout.LayoutParams(ui.dp(96), ui.dp(16));
                titleFrame.setMargins(ui.dp(16), ui.dp(14), 0, ui.dp(18));
                content.addView(title, titleFrame);
                LinearLayout row = carouselRow();
                int height = group == 1 ? width : Math.round(width * 1.5f);
                for (int j = 0; j < 5; j++) {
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
                category = id;
                filter = 0;
                draw();
            }, 8, 12);
            addCarousel(group.getValue(), true);
        }
    }

    private int carouselWidth() {
        float window = getWidth() > 0 ? getWidth() / getResources().getDisplayMetrics().density
                : getResources().getConfiguration().screenWidthDp;
        // Four 86-point cards on the reference 402-point screen, with a 10-point leading edge of the fifth.
        return Math.max(1, Math.round((window - 58) / 4));
    }

    private LinearLayout carouselRow() {
        HorizontalScrollView strip = ui.horizontalScroll();
        LinearLayout row = ui.row();
        row.setGravity(Gravity.TOP);
        row.setPadding(ui.dp(16), 0, ui.dp(8), ui.dp(4));
        strip.addView(row, new HorizontalScrollView.LayoutParams(-2, -2));
        content.addView(strip, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private void addCarouselTile(LinearLayout row, View child, int width) {
        LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(ui.dp(width), -2);
        frame.rightMargin = ui.dp(8);
        row.addView(child, frame);
    }

    private void addCarousel(List<Catalog.Item> items, boolean remember) {
        int width = carouselWidth();
        LinearLayout row = carouselRow();
        for (int i = 0; i < Math.min(RESULT_LIMIT, items.size()); i++) {
            Catalog.Item item = items.get(i);
            View tile = card(item, items, remember);
            tile.setMinimumHeight(ui.dp(width * (IosShelfUi.poster(item) ? 1.5f : 1f) + 54));
            addCarouselTile(row, tile, width);
        }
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
        boolean compact = !keyboard && term().isEmpty();
        int safeBottom = host.chromeClearance() - ui.dp(BottomChromeView.BAR_HEIGHT
                + BottomChromeView.TAB_HEIGHT + BottomChromeView.GAP - BottomChromeView.DROP);
        int bottom = keyboard ? ui.dp(12) : Math.max(0, safeBottom - ui.dp(4))
                + (compact ? ui.dp(70) : 0);
        int side = ui.dp(compact ? 24 : 16);
        if (bar.getPaddingBottom() != bottom || bar.getPaddingLeft() != side) {
            bar.setPadding(side, 0, side, bottom);
            content.setPadding(0, 0, 0, bottom + ui.dp(72));
        }
        back.setVisibility(compact ? GONE : VISIBLE);
        Catalog.Item now = compact ? host.chromeMusic() : null;
        compactPlayer.setVisibility(now == null ? GONE : VISIBLE);
        String key = now == null ? "" : now.key();
        if (!key.equals(compactItemKey)) {
            compactItemKey = key;
            compactPlayer.removeAllViews();
            if (now != null) compactPlayer.addView(host.art(now, 28),
                    new LayoutParams(ui.dp(52), ui.dp(52), Gravity.CENTER));
        }
        String hint = compact ? "Посмотреть…" : "Поиск по всему";
        if (!hint.contentEquals(query.getHint())) query.setHint(hint);
        if (query.isCursorVisible() != (compact || keyboard)) query.setCursorVisible(compact || keyboard);
    }

    private void centeredMessage(String message) {
        TextView label = ui.headline(message, 24, Color.WHITE);
        label.setGravity(Gravity.CENTER);
        label.setPadding(ui.dp(32), 0, ui.dp(32), 0);
        content.setGravity(Gravity.CENTER);
        content.addView(label, new LinearLayout.LayoutParams(-1, -2));
    }

    private void drawZeroState() {
        List<Catalog.Item> found = recents.load();
        if (!found.isEmpty()) {
            ui.heading(content, "Искали недавно", null, 8, 20);
            if (DeveloperMenuView.settings(host).getBoolean("searchCarousels", false)) {
                addCarousel(found, false);
                TextView clear = ui.text("Удалить историю", 15, IosShelfUi.DIM_TEXT, false);
                clear.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12));
                clear.setOnClickListener(v -> confirmClear());
                content.addView(clear);
            } else addGrid(found, false, true);
            return;
        }
        addDiscovery("Что смотреть на выходных", "movie");
        addDiscovery("Музыка для вас", "artist");
        addDiscovery("Вам может понравиться", "book");
    }

    private void addDiscovery(String title, String kind) {
        List<Catalog.Item> items = "movie".equals(kind)
                ? IosReferenceData.weekend(host.referenceState()) : new ArrayList<>();
        if (host.referenceState() && "artist".equals(kind)) items.add(IosReferenceData.aquarium());
        for (Catalog.Item item : catalog.local()) {
            if (!"movie".equals(kind) && kind.equals(item.type)
                    && items.size() < SearchRecents.PREVIEW_LIMIT) items.add(item);
        }
        if (items.isEmpty()) return;
        content.setGravity(Gravity.TOP);
        ui.heading(content, title, null, "movie".equals(kind) ? 8 : 24, 12, 24);
        HorizontalScrollView strip = ui.horizontalScroll();
        LinearLayout row = ui.row();
        row.setGravity(Gravity.TOP);
        row.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(8));
        float window = getResources().getConfiguration().screenWidthDp;
        int width = Math.max(68, Math.round("movie".equals(kind)
                ? (window - 106) / 2f : (window - 56f) / 2f));
        for (Catalog.Item item : items) {
            LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(ui.dp(width), -2);
            box.rightMargin = ui.dp(8);
            row.addView(card(item, items, false), box);
        }
        strip.addView(row, new HorizontalScrollView.LayoutParams(-2, -2));
        content.addView(strip, new LinearLayout.LayoutParams(-1, -2));
    }

    private void addGrid(List<Catalog.Item> items, boolean remember, boolean clearTile) {
        content.setGravity(Gravity.TOP);
        Mosaic grid = new Mosaic();
        grid.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(12));
        for (int i = 0; i < Math.min(RESULT_LIMIT, items.size()); i++) {
            grid.addView(card(items.get(i), items, remember), new LayoutParams(-1, -2));
        }
        if (clearTile) {
            AspectFrame circle = new AspectFrame(1f);
            circle.setBackground(ui.capsule(0x14ffffff, 240));
            LinearLayout label = ui.column();
            label.setGravity(Gravity.CENTER);
            label.addView(ui.icon("iconDelete", null, 20, 20, 0x4dffffff, null));
            TextView text = ui.text("Удалить\nисторию", 13, Color.WHITE, false);
            text.setGravity(Gravity.CENTER);
            label.addView(text);
            circle.addView(label, new LayoutParams(-1, -1));
            circle.setOnClickListener(v -> confirmClear());
            grid.addView(circle, new LayoutParams(-1, -2));
        }
        content.addView(grid, new LinearLayout.LayoutParams(-1, -2));
    }

    private void confirmClear() {
        new AlertDialog.Builder(host).setTitle("Удалить историю?")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить", (dialog, which) -> {
                    recents.clear();
                    draw();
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
        LinearLayout card = ui.column();
        boolean round = IosShelfUi.circular(item);
        float aspect = IosShelfUi.poster(item) || ("person".equals(item.type) && !round) ? 1.5f : 1f;
        AspectFrame artwork = new AspectFrame(aspect);
        View cover = ui.artwork(item, 200, (int) (200 * aspect));
        if (!"book".equals(item.type)) {
            GradientDrawable shape = ui.capsule(0x14ffffff, round ? 250 : 8);
            shape.setStroke(Math.max(1, ui.dp(.66f)), 0x0fffffff);
            cover.setBackground(shape);
        }
        artwork.addView(cover, new LayoutParams(-1, -1));
        if ("track".equals(item.type)) {
            View button = ui.icon("iconPlay", "Слушать " + item.title, 40, 20, Color.WHITE,
                    () -> play(item, context, remember));
            button.setBackground(ui.glass());
            LayoutParams pin = new LayoutParams(ui.dp(40), ui.dp(40), Gravity.BOTTOM | Gravity.LEFT);
            pin.setMargins(ui.dp(6), 0, 0, ui.dp(6));
            artwork.addView(button, pin);
        }
        card.addView(artwork, new LinearLayout.LayoutParams(-1, -2));
        TextView title = ui.text(item.title, 13, Color.WHITE, false);
        ui.lines(title, 2);
        if (round) title.setGravity(Gravity.CENTER_HORIZONTAL);
        title.setPadding(0, ui.dp(6), ui.dp(round ? 0 : 8), 0);
        card.addView(title, new LinearLayout.LayoutParams(-1, -2));
        if (!round && !item.subtitle.isEmpty()) {
            TextView subtitle = ui.text(item.subtitle, 13, IosShelfUi.SUBTITLE, false);
            ui.lines(subtitle, 1);
            subtitle.setPadding(0, 0, ui.dp(8), 0);
            card.addView(subtitle, new LinearLayout.LayoutParams(-1, -2));
        }
        card.setOnClickListener(view -> open(item, context, remember));
        return card;
    }

    private void addResultRow(Catalog.Item item, List<Catalog.Item> context) {
        content.setGravity(Gravity.TOP);
        LinearLayout result = ui.row();
        result.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        int width = category == 1 ? 80 : 76;
        boolean tall = category != 1 && (IosShelfUi.poster(item)
                || ("person".equals(item.type) && !IosShelfUi.circular(item)));
        int height = tall ? 114 : width;
        FrameLayout artwork = new FrameLayout(host);
        artwork.addView(ui.artwork(item, width, height), new LayoutParams(-1, -1));
        if ("track".equals(item.type)) {
            View button = ui.icon("iconPlay", "Слушать " + item.title, 32, 16, Color.WHITE,
                    () -> play(item, context, true));
            button.setBackground(ui.glass());
            LayoutParams pin = new LayoutParams(ui.dp(32), ui.dp(32), Gravity.BOTTOM | Gravity.LEFT);
            pin.setMargins(ui.dp(4), 0, 0, ui.dp(4));
            artwork.addView(button, pin);
        }
        result.addView(artwork, new LinearLayout.LayoutParams(ui.dp(width), ui.dp(height)));
        LinearLayout captions = ui.column();
        TextView title = ui.text(item.title, category == 1 ? 15 : 18, Color.WHITE, category != 1);
        ui.lines(title, 2);
        captions.addView(title);
        TextView detail = ui.text(item.subtitle, 13, IosShelfUi.SUBTITLE, false);
        ui.lines(detail, 2);
        captions.addView(detail);
        LinearLayout.LayoutParams captionsBox = new LinearLayout.LayoutParams(0, -2, 1);
        captionsBox.leftMargin = ui.dp(12);
        result.addView(captions, captionsBox);
        if ("movie".equals(item.type) || "series".equals(item.type) || "book".equals(item.type)
                || "audiobook".equals(item.type) || category == 1) {
            FrameLayout action = ui.icon(saveGlyph(item), "Сохранить " + item.title, 40, 20,
                    host.isSaved(item) ? 0xffa332ff : IosShelfUi.SUBTITLE, null);
            action.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            action.setOnClickListener(v -> {
                boolean saved = host.toggleSaved(item);
                ImageView image = (ImageView) action.getChildAt(0);
                IosAssets.apply(image, saveGlyph(item));
                image.setColorFilter(saved ? 0xffa332ff : IosShelfUi.SUBTITLE);
            });
            result.addView(action);
        }
        result.setOnClickListener(v -> open(item, context, true));
        content.addView(result);
        View divider = new View(host);
        divider.setBackgroundColor(IosShelfUi.DIVIDER);
        LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(-1, Math.max(1, ui.dp(.5f)));
        line.setMargins(ui.dp(16), 0, ui.dp(16), 0);
        content.addView(divider, line);
    }

    private String saveGlyph(Catalog.Item item) {
        if (domain(item) == 2) return host.isSaved(item) ? "iconBookmarkFilled" : "iconBookmark";
        return host.isSaved(item) ? "iconLiked" : "iconLike";
    }

    private void open(Catalog.Item item, List<Catalog.Item> context, boolean remember) {
        remember = remember && !item.id.startsWith("qa-search-");
        if ("track".equals(item.type)) {
            Catalog.Item album = albumFor(item);
            if (album == null) {
                play(item, context, remember);
                return;
            }
            if (remember) recents.remember(item);
            host.open(album);
            return;
        }
        if (remember) recents.remember(item);
        host.open(item);
    }

    private Catalog.Item albumFor(Catalog.Item track) {
        if (!track.relatedId.matches("[0-9]+")) return null;
        String albumId = "dz-" + track.relatedId;
        for (Catalog.Item item : catalog.local()) {
            if ("album".equals(item.type) && albumId.equals(item.id)) return item;
        }
        return new Catalog.Item(albumId, "album", track.title, track.subtitle, "", track.image,
                "", "https://www.deezer.com/album/" + track.relatedId);
    }

    private void play(Catalog.Item item, List<Catalog.Item> context, boolean remember) {
        if (remember && !item.id.startsWith("qa-search-")) recents.remember(item);
        play.accept(item, context);
    }

    private static boolean availableMovie(Catalog.Item item) {
        return ("movie".equals(item.type) || "series".equals(item.type))
                && (!item.media.isEmpty() || !item.url.isEmpty());
    }

    private static int domain(Catalog.Item item) {
        switch (item.type) {
            case "track": case "album": case "artist": case "playlist": case "station":
                return 1;
            case "movie": case "series": case "episode":
                return 2;
            case "person":
                String role = item.subtitle.toLowerCase(Locale.ROOT);
                return role.contains("писател") || role.contains("автор") ? 3 : 2;
            default:
                return 3;
        }
    }

    private void cancelLookup() {
        generation++;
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
