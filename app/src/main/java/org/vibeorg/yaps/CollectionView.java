package org.vibeorg.yaps;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The two collection shelves, grouped by collection kind. */
final class CollectionView extends LinearLayout {
    enum Section {
        CINEMA("cinema", "Кино"), BOOKS("books", "Книги"), TRACKS("track", "Треки"),
        ARTISTS("artist", "Исполнители"), ALBUMS("album", "Альбомы"), PLAYLISTS("playlist", "Плейлисты");

        final String id;
        final String title;

        Section(String id, String title) {
            this.id = id;
            this.title = title;
        }

        static Section forItem(Catalog.Item item) {
            switch (item.type) {
                case "ott-title": case "ott-channel": case "ott-collection": case "ott-showcase":
                case "video": case "movie": case "series": case "episode": return CINEMA;
                case "book": case "audiobook": return BOOKS;
                case "track": return TRACKS;
                case "artist": return ARTISTS;
                case "album": return ALBUMS;
                case "playlist": return PLAYLISTS;
                default: return null;
            }
        }

        static String title(String kind) {
            for (Section section : values()) if (section.id.equals(kind)) return section.title;
            return "music".equals(kind) ? "Музыка" : "Моё";
        }
    }

    static final class ShelfState {
        final int[] offsets = new int[2];
        final Map<Section, Integer> favoriteOffsets = new EnumMap<>(Section.class);
        final Map<Section, Integer> downloadOffsets = new EnumMap<>(Section.class);
        final Set<String> hiddenDemoDownloads = new HashSet<>();
    }

    interface Actions {
        void selectShelf(int selected);
        void openSection(String kind);
        void openProfile();
        void play(Catalog.Item item, List<Catalog.Item> queue);
        void itemMenu(Catalog.Item item);
        boolean downloaded(Catalog.Item item);
    }

    private final MainActivity host;
    private final IosShelfUi ui;
    private final CatalogShelves shelves;
    private final int selectedShelf;
    private final Actions actions;
    private final SharedPreferences settings;
    private final ShelfState state;
    private final List<Catalog.Item> ownPlaylists;
    private final LinearLayout navigation;
    private final FrameLayout screen;
    private final ScrollView scroll;
    private final LinearLayout content;
    private final Map<Section, List<Catalog.Item>> sections;
    private final List<Section> order;
    private boolean editing;
    private FrameLayout orderTip;
    private boolean reordered;
    private float widthDp;

    CollectionView(MainActivity host, int shelf, List<Catalog.Item> items,
                   List<Catalog.Item> ownPlaylists, SharedPreferences settings, ShelfState state,
                   Actions actions) {
        super(host);
        this.host = host;
        this.ui = new IosShelfUi(host);
        this.shelves = new CatalogShelves(host);
        this.selectedShelf = shelf;
        this.ownPlaylists = ownPlaylists;
        this.settings = settings;
        this.state = state;
        this.actions = actions;
        this.sections = group(items, ownPlaylists, shelf);
        this.order = getOrder();
        widthDp = host.getResources().getConfiguration().screenWidthDp;
        setOrientation(VERTICAL);
        setBackgroundColor(Color.BLACK);
        navigation = ui.row();
        navigation.setLayoutDirection(LAYOUT_DIRECTION_LTR);
        screen = new FrameLayout(host);
        addView(screen, new LayoutParams(-1, -1));
        scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        content = ui.column();
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        screen.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        ChromeFade.header(screen, scroll, ui.dp(56));
        screen.addView(navigation, new FrameLayout.LayoutParams(-1, ui.dp(56), Gravity.TOP));
        drawNav();
        drawShelf();
        scroll.post(() -> scroll.scrollTo(0, state.offsets[selectedShelf]));
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> state.offsets[selectedShelf] = y);
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (width > 0 && width != oldWidth) {
            float actual = width / getResources().getDisplayMetrics().density;
            if (Math.abs(actual - widthDp) >= .5f) {
                widthDp = actual;
                post(this::drawShelf);
            }
        }
    }

    private void drawNav() {
        navigation.removeAllViews();
        HorizontalScrollView tabs = ui.tabs(new String[]{"Любимое", "Скачанное"}, selectedShelf, false, index -> {
            if (index != selectedShelf) {
                finishEditing();
                actions.selectShelf(index);
            }
        });
        navigation.addView(tabs, new LayoutParams(0, -1, 1));
        if (order.size() > 2) {
            FrameLayout change = ui.icon(editing ? "iconDone" : "iconChangeOrder",
                    editing ? "Готово" : "Изменить порядок", 40, 20,
                    editing ? 0xffa332ff : IosShelfUi.SUBTITLE, this::toggleEditing);
            LayoutParams changeBox = new LayoutParams(ui.dp(40), ui.dp(40));
            changeBox.leftMargin = -ui.dp(14);
            navigation.addView(change, changeBox);
        }
        FrameLayout avatar = ui.profileButton(actions::openProfile);
        LayoutParams avatarBox = new LayoutParams(ui.dp(48), ui.dp(48));
        avatarBox.setMargins(ui.dp(8), 0, ui.dp(16), 0);
        navigation.addView(avatar, avatarBox);
    }

    private void toggleEditing() {
        hideTip(true);
        if (editing) finishEditing();
        else editing = true;
        drawNav();
        drawShelf();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        post(this::showOrderTip);
    }

    private void showOrderTip() {
        if (!isAttachedToWindow() || !isShown() || editing || order.size() <= 2 || orderTip != null
                || settings.getBoolean("collection_order_tip_seen", false)) return;
        settings.edit().putBoolean("collection_order_tip_seen", true).apply();
        FrameLayout bubble = new FrameLayout(host);
        orderTip = bubble;
        View pointer = new View(host);
        pointer.setRotation(45);
        pointer.setBackgroundColor(Color.WHITE);
        FrameLayout.LayoutParams tip = new FrameLayout.LayoutParams(ui.dp(12), ui.dp(12), Gravity.TOP | Gravity.RIGHT);
        tip.topMargin = ui.dp(4);
        tip.rightMargin = ui.dp(32);
        bubble.addView(pointer, tip);
        TextView label = ui.text("Здесь можно менять порядок блоков", 15, Color.BLACK, true);
        label.setGravity(Gravity.CENTER);
        label.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10));
        label.setBackground(ui.capsule(Color.WHITE, 16));
        FrameLayout.LayoutParams textBox = new FrameLayout.LayoutParams(-2, -2);
        textBox.topMargin = ui.dp(8);
        bubble.addView(label, textBox);
        bubble.setOnClickListener(v -> toggleEditing());
        FrameLayout.LayoutParams box = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
        box.setMargins(ui.dp(16), ui.dp(49), ui.dp(52), 0);
        screen.addView(bubble, box);
        bubble.setAlpha(0);
        bubble.setTranslationY(ui.dp(4));
        bubble.animate().alpha(1).translationY(0).setDuration(400).start();
    }

    private void hideTip(boolean animate) {
        FrameLayout bubble = orderTip;
        if (bubble == null) return;
        bubble.animate().cancel();
        bubble.setClickable(false);
        if (!animate) {
            orderTip = null;
            screen.removeView(bubble);
            return;
        }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            bubble.animate().setUpdateListener(anim -> {
                float blur = ui.dp(4) * anim.getAnimatedFraction();
                if (blur > 0) bubble.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                        blur, blur, android.graphics.Shader.TileMode.CLAMP));
            });
        }
        bubble.animate().alpha(0).scaleX(.9f).scaleY(.9f).setDuration(400).withEndAction(() -> {
            if (orderTip == bubble) orderTip = null;
            screen.removeView(bubble);
        }).start();
    }

    void leave() {
        hideTip(false);
        if (editing) {
            finishEditing();
            drawNav();
            drawShelf();
        }
    }

    @Override protected void onDetachedFromWindow() {
        hideTip(false);
        super.onDetachedFromWindow();
    }

    private void drawShelf() {
        content.removeAllViews();
        content.setPadding(0, ui.dp(57), 0, Math.max(ui.dp(16), host.chromeClearance() + ui.dp(16)));
        if (selectedShelf == 1 && !AutoDownloadCard.dismissed(settings)) {
            AutoDownloadCard.addTo(content, host, this::drawShelf);
        }
        if (order.isEmpty()) {
            LinearLayout empty = ui.column();
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(ui.dp(32), 0, ui.dp(32), 0);
            String message = selectedShelf == 0 ? "Здесь будет любимое" : "Скачанного пока нет";
            TextView title = ui.headline(message, 24, Color.WHITE);
            title.setGravity(Gravity.CENTER);
            empty.addView(title);
            String hint = selectedShelf == 0
                    ? "Отмечайте «Нравится» у музыки и книг и «Позже» у фильмов — всё соберётся здесь"
                    : "Скачайте фильм, книгу, альбом или трек — они появятся здесь";
            TextView caption = ui.text(hint, 15, IosShelfUi.SUBTITLE, false);
            caption.setGravity(Gravity.CENTER);
            caption.setPadding(0, ui.dp(8), 0, 0);
            empty.addView(caption);
            content.addView(empty, new LayoutParams(-1, LayoutParams.WRAP_CONTENT, 1));
            return;
        }
        for (Section section : order) {
            LinearLayout block = editing ? new ReorderBlock(section) : ui.column();
            block.setTag(section);
            block.setPadding(0, ui.dp(8), 0, ui.dp(8));
            List<Catalog.Item> items = sections.get(section);
            if (section == Section.TRACKS) {
                drawTracks(block, items);
            } else {
                drawCarousel(block, section, items);
            }
            content.addView(block, new LayoutParams(-1, -2));
        }
    }

    private void drawCarousel(LinearLayout block, Section section, List<Catalog.Item> items) {
        addHeader(block, section);
        HorizontalScrollView strip = ui.horizontalScroll();
        LinearLayout row = ui.row();
        row.setGravity(Gravity.TOP);
        row.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        float card = section == Section.BOOKS ? IosShelfUi.collectionBookSlot(widthDp, items) : IosContentLayout.collectionCard(widthDp);
        if (section == Section.PLAYLISTS) {
            List<Catalog.Item> previews = selectedShelf == 0 ? ownPlaylists : items;
            if (!previews.isEmpty()) row.addView(playlistTile(card, previews), spaced(ui.dp(card), ui.dp(card)));
        }
        for (Catalog.Item item : items) {
            boolean landscape = section == Section.CINEMA && selectedShelf == 1;
            boolean audioBook = section == Section.BOOKS && "audiobook".equals(item.type);
            float width = landscape ? IosContentLayout.shelfCard(widthDp, 2, 8, 360) : audioBook ? Math.round(card * 1.5f) : card;
            int height = landscape ? Math.round(width * 9 / 16)
                    : IosShelfUi.poster(item) || audioBook ? Math.round(card * 1.5f) : Math.round(card);
            LinearLayout cardView = ui.column();
            View cover = ui.artwork(item, Math.round(width), height);
            if (landscape && "kp-2000461".equals(item.id)) {
                cover = host.exactArtwork("recentStill2000461", 8);
            } else if (landscape && "kp-5283168".equals(item.id)) {
                FrameLayout frame = new FrameLayout(host);
                frame.addView(host.art(item, 8), new FrameLayout.LayoutParams(-1, -1));
                if (host.referenceState()) {
                    TextView runtime = ui.text("2 ч 4 мин", 13, IosShelfUi.DIM_TEXT, false);
                    runtime.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
                    runtime.setPadding(0, 0, ui.dp(6), 0);
                    runtime.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                            new int[]{0, 0x85000512}));
                    frame.addView(runtime, new FrameLayout.LayoutParams(-1, ui.dp(24), Gravity.BOTTOM));
                }
                cover = frame;
            }
            int index = row.getChildCount();
            if (index < 2 && section == Section.CINEMA) {
                cover.setId(index == 0 ? R.id.collection_first_movie_cover : R.id.collection_second_movie_cover);
            } else if (index < 2 && section == Section.BOOKS) {
                cover.setId(index == 0 ? R.id.collection_first_book_cover : R.id.collection_second_book_cover);
            }
            boolean music = section == Section.ARTISTS || section == Section.ALBUMS;
            if (music) {
                cardView = new MusicCardView(host, cover, item.title, "", section == Section.ARTISTS,
                        MusicCardView.Size.SMALL);
            } else {
                cardView.addView(cover, new LayoutParams(-1, ui.dp(height)));
            }
            if (landscape) {
                TextView title = ui.text(item.title, 13, Color.WHITE, false);
                ui.lines(title, 2);
                title.setPadding(0, ui.dp(6), 0, 0);
                cardView.addView(title, new LayoutParams(-1, -2));
                if (landscape && host.referenceState()) {
                    String sampleSize = "kp-2000461".equals(item.id) ? "2 серии, 1,2 ГБ"
                            : "kp-5283168".equals(item.id) ? "1,24 ГБ" : "";
                    if (!sampleSize.isEmpty()) {
                        cardView.addView(ui.text(sampleSize, 13, IosShelfUi.SUBTITLE, false));
                    }
                }
            } else if (!music) {
                double fraction = section == Section.BOOKS ? host.bookFraction(item)
                        : section == Section.CINEMA ? host.movieFraction(item) : 0;
                if (fraction == 0 && host.referenceState()) fraction = IosReferenceData.progress(item, selectedShelf);
                ui.addProgress(cardView, fraction);
            }
            if (!editing) {
                IosShelfUi.pressScale(cardView, .97f);
                cardView.setContentDescription(item.title);
                cardView.setOnClickListener(v -> host.openCollectionItem(item));
                cardView.setOnLongClickListener(v -> {
                    actions.itemMenu(item);
                    return true;
                });
            }
            View cell = editing ? cardView : withMenu(host, ui, cardView, item, () -> actions.itemMenu(item));
            row.addView(cell, spaced(ui.dp(width), -2));
        }
        strip.addView(row, new HorizontalScrollView.LayoutParams(-2, -2));
        block.addView(strip, new LayoutParams(-1, -2));
        rememberRail(strip, section);
    }

    private void drawTracks(LinearLayout block, List<Catalog.Item> tracks) {
        LinearLayout header = ui.row();
        header.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(12));
        FrameLayout play = ui.icon("iconPlay", "Слушать", 40, 20, Color.WHITE,
                editing ? null : () -> actions.play(tracks.get(0), tracks));
        if (selectedShelf != 0) play.setBackground(ui.capsule(0x14ffffff, 24));
        header.addView(play);
        LinearLayout title = ui.column();
        LayoutParams titleBox = new LayoutParams(0, -2, 1);
        titleBox.leftMargin = ui.dp(12);
        header.addView(title, titleBox);
        LinearLayout label = ui.headingLabel("Треки", !editing);
        if (editing) {
            play.setAlpha(.4f);
            header.addView(grip());
        }
        title.addView(label, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        title.addView(ui.text(selectedShelf == 0 ? "Моя волна по любимому" : tracks.size() + " треков",
                15, IosShelfUi.SUBTITLE, false));
        title.setOnClickListener(v -> openOrReorder(Section.TRACKS));
        if (selectedShelf == 0) {
            // The glow has its own full-size slot behind the button, including on old rendering backends.
            FrameLayout surface = new FrameLayout(host);
            MusicMicroShader glow = new MusicMicroShader(host);
            if (editing) glow.setAlpha(.4f);
            FrameLayout.LayoutParams slot = new FrameLayout.LayoutParams(ui.dp(64), ui.dp(64),
                    Gravity.START | Gravity.CENTER_VERTICAL);
            slot.leftMargin = ui.dp(4);
            slot.topMargin = ui.dp(2);
            surface.addView(glow, slot);
            surface.addView(header, new FrameLayout.LayoutParams(-1, -2));
            block.addView(surface, new LayoutParams(-1, -2));
        } else {
            block.addView(header, new LayoutParams(-1, -2));
        }

        HorizontalScrollView strip = ui.horizontalScroll();
        LinearLayout row = ui.row();
        row.setGravity(Gravity.TOP);
        for (int start = 0; start < tracks.size(); start += 3) {
            LinearLayout column = ui.column();
            int end = Math.min(start + 3, tracks.size());
            for (int i = start; i < end; i++) {
                Catalog.Item item = tracks.get(i);
                addTrackRow(column, item, i, i != start, i != end - 1, tracks);
            }
            row.addView(column, new LayoutParams(ui.dp(IosContentLayout.peekWidth(widthDp, 16, 1, 0)), -2));
        }
        strip.addView(row, new HorizontalScrollView.LayoutParams(-2, -2));
        block.addView(strip, new LayoutParams(-1, ui.dp(176)));
        rememberRail(strip, Section.TRACKS);
    }

    private void rememberRail(HorizontalScrollView strip, Section section) {
        Map<Section, Integer> offsets = selectedShelf == 0 ? state.favoriteOffsets : state.downloadOffsets;
        int offset = offsets.getOrDefault(section, 0);
        if (offset > 0) strip.post(() -> strip.scrollTo(offset, 0));
        strip.setOnScrollChangeListener((v, x, y, oldX, oldY) -> offsets.put(section, x));
    }

    private void addTrackRow(LinearLayout column, Catalog.Item item, int index, boolean topGap, boolean bottomGap,
                             List<Catalog.Item> tracks) {
        LinearLayout row = shelves.trackRow(item, editing ? null : () -> actions.play(item, tracks));
        if (!editing) row.setOnLongClickListener(v -> { actions.itemMenu(item); return true; });
        if (index < 2) {
            row.getChildAt(0).setId(index == 0 ? R.id.collection_first_track_cover : R.id.collection_second_track_cover);
        }
        row.setPadding(ui.dp(16), ui.dp(topGap ? 8 : 0), ui.dp(16), ui.dp(bottomGap ? 8 : 0));
        if (actions.downloaded(item)) {
            row.addView(ui.icon("iconDownload", "Скачано", 20, 16, 0xffa332ff, null));
        }
        View more = ui.icon("iconMore", "Действия " + item.title, 20, 20, 0x99ffffff,
                editing ? null : () -> actions.itemMenu(item));
        row.addView(more, new LayoutParams(ui.dp(20), ui.dp(40)));

        column.addView(row, new LayoutParams(-1, -2));
        if (bottomGap) {
            View divider = new View(host);
            divider.setBackgroundColor(IosShelfUi.DIVIDER);
            LayoutParams line = new LayoutParams(-1, Math.max(1, ui.dp(.5f)));
            line.setMargins(ui.dp(16), 0, ui.dp(16), 0);
            column.addView(divider, line);
        }
    }

    private void addHeader(LinearLayout block, Section section) {
        if (!editing) {
            ui.heading(block, section.title, () -> openOrReorder(section), 16, 12, 24);
            return;
        }
        LinearLayout header = ui.row();
        header.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(12));
        header.addView(ui.headline(section.title, 24, Color.WHITE), new LayoutParams(0, -2, 1));
        header.addView(grip());
        block.addView(header, new LayoutParams(-1, -2));
    }

    static FrameLayout withMenu(MainActivity host, IosShelfUi ui, View card, Catalog.Item item, Runnable action) {
        FrameLayout frame = new FrameLayout(host);
        frame.addView(card, new FrameLayout.LayoutParams(-1, -2));
        FrameLayout more = ui.icon("iconMore", "Действия " + item.title, 32, 15, Color.WHITE, action);
        View glyph = more.getChildAt(0);
        glyph.setBackground(ui.capsule(0xaa151515, 12));
        glyph.setPadding(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(2));
        glyph.setLayoutParams(new FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER));
        frame.addView(more, new FrameLayout.LayoutParams(ui.dp(32), ui.dp(32), Gravity.TOP | Gravity.RIGHT));
        return frame;
    }

    private View grip() {
        View grip = ui.icon("iconDragHandle", null, 20, 20, IosShelfUi.SUBTITLE, null);
        grip.setTag("collection_reorder_grip");
        return grip;
    }

    private void openOrReorder(Section section) {
        if (!editing) {
            actions.openSection(section.id);
            return;
        }
        new AlertDialog.Builder(host).setTitle(section.title)
                .setItems(new String[]{"Выше", "Ниже"}, (dialog, selected) -> {
                    int index = order.indexOf(section);
                    moveSection(section, index + (selected == 0 ? -1 : 1));
                    persistOrder();
                }).show();
    }

    /** Keeps the touched block attached so its original cards, focus and horizontal scroll survive a swap. */
    private final class ReorderBlock extends LinearLayout {
        private final Section section;
        private final int[] scrollLocation = new int[2];
        private final Runnable lift = this::beginDrag;
        private final Runnable frame = this::advanceDrag;
        private float downX, downY, fingerY, grabOffset;
        private long lastFrame;
        private boolean moved, dragging, gripPressed;

        ReorderBlock(Section section) {
            super(host);
            this.section = section;
            setOrientation(VERTICAL);
            setContentDescription("Изменить порядок: " + section.title);
            setOnClickListener(v -> openOrReorder(section));
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            shake();
        }

        private void shake() {
            if (!editing || dragging || !android.animation.ValueAnimator.areAnimatorsEnabled()) return;
            int direction = section.ordinal() % 2 == 0 ? 1 : -1;
            android.view.animation.RotateAnimation wiggle = new android.view.animation.RotateAnimation(
                    -.45f * direction, .45f * direction, android.view.animation.Animation.RELATIVE_TO_SELF, .5f,
                    android.view.animation.Animation.RELATIVE_TO_SELF, .5f);
            wiggle.setDuration(180 + section.ordinal() % 3 * 13);
            wiggle.setRepeatCount(android.view.animation.Animation.INFINITE);
            wiggle.setRepeatMode(android.view.animation.Animation.REVERSE);
            wiggle.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            startAnimation(wiggle);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) { return true; }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = fingerY = event.getRawY();
                    grabOffset = event.getY();
                    moved = false;
                    View handle = findViewWithTag("collection_reorder_grip");
                    gripPressed = false;
                    if (handle != null) {
                        handle.getLocationOnScreen(scrollLocation);
                        int margin = ui.dp(14);
                        gripPressed = downX >= scrollLocation[0] - margin
                                && downX <= scrollLocation[0] + handle.getWidth() + margin
                                && downY >= scrollLocation[1] - margin
                                && downY <= scrollLocation[1] + handle.getHeight() + margin;
                    }
                    if (gripPressed) getParent().requestDisallowInterceptTouchEvent(true);
                    postDelayed(lift, 300);
                    break;
                case MotionEvent.ACTION_MOVE:
                    fingerY = event.getRawY();
                    if (Math.max(Math.abs(downX - event.getRawX()), Math.abs(downY - fingerY)) > ui.dp(10)) {
                        moved = true;
                        if (!dragging) {
                            removeCallbacks(lift);
                            if (gripPressed) beginDrag();
                        }
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    if (!dragging && !moved) performClick();
                    endDrag();
                    break;
                case MotionEvent.ACTION_CANCEL:
                    endDrag();
                    break;
            }
            return true;
        }

        private void beginDrag() {
            if (!isAttachedToWindow() || !editing) return;
            animate().cancel();
            clearAnimation();
            dragging = true;
            getParent().requestDisallowInterceptTouchEvent(true);
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            setBackground(ui.capsule(0xf0191919, 16));
            setTranslationZ(ui.dp(8));
            animate().scaleX(1.02f).scaleY(1.02f).setDuration(150).start();
            lastFrame = SystemClock.uptimeMillis();
            advanceDrag();
        }

        private void advanceDrag() {
            if (!dragging) return;
            long now = SystemClock.uptimeMillis();
            long deltaMs = Math.min(48, now - lastFrame);
            lastFrame = now;
            scroll.getLocationOnScreen(scrollLocation);
            float y = fingerY - scrollLocation[1];
            int zone = ui.dp(80);
            float bottom = scroll.getHeight() - host.chromeClearance();
            float topEdge = ui.dp(56) + zone;
            float edge = y < topEdge ? (y - topEdge) / zone : Math.max(0, (y - bottom + zone) / zone);
            float speed = Math.max(-1f, Math.min(1f, edge)) * ui.dp(600);
            if (speed != 0) scroll.scrollBy(0, Math.round(speed * deltaMs / 1000f));
            float top = y + scroll.getScrollY() - grabOffset;
            setTranslationY(top - getTop());
            int index = order.indexOf(section);
            float center = top + getHeight() / 2f;
            if (!content.isLayoutRequested()) {
                for (int step : STEPS) {
                    int adjacent = index + step;
                    if (adjacent < 0 || adjacent >= order.size()) continue;
                    View other = content.findViewWithTag(order.get(adjacent));
                    if ((center - other.getTop() - other.getHeight() / 2f) * step > 0) {
                        moveSection(section, adjacent);
                        break;
                    }
                }
            }
            postOnAnimation(frame);
        }

        private void endDrag() {
            removeCallbacks(lift);
            removeCallbacks(frame);
            if ((dragging || gripPressed) && getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            gripPressed = false;
            if (!dragging) return;
            dragging = false;
            persistOrder();
            animate().translationY(0).scaleX(1).scaleY(1).setDuration(300).withEndAction(() -> {
                if (!dragging) {
                    setBackground(null);
                    setTranslationZ(0);
                    shake();
                }
            }).start();
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (dragging && changed) {
                scroll.getLocationOnScreen(scrollLocation);
                setTranslationY(fingerY - scrollLocation[1] + scroll.getScrollY() - grabOffset - top);
            }
        }

        @Override protected void onDetachedFromWindow() {
            removeCallbacks(lift);
            removeCallbacks(frame);
            if (dragging) persistOrder();
            dragging = false;
            super.onDetachedFromWindow();
        }
    }

    private static final int[] STEPS = {-1, 1};

    private void moveSection(Section section, int target) {
        int from = order.indexOf(section);
        if (from < 0 || from == target || target < 0 || target >= order.size()) return;
        View active = content.findViewWithTag(section);
        // Both the finger and the accessibility dialog move one neighbouring section at a time.
        View other = content.findViewWithTag(order.get(target));
        // The layout swaps now, but the neighbour continues from its current visual Y.
        // This also handles reversing a swap while the 300 ms animation is in progress.
        float otherY = other.getY();
        float activeY = active.getY();
        boolean held = active instanceof ReorderBlock && ((ReorderBlock) active).dragging;
        other.animate().cancel();
        content.removeView(other);
        content.addView(other, content.indexOfChild(active) + (target < from ? 1 : 0));
        slideAfterLayout(other, otherY);
        if (!held) slideAfterLayout(active, activeY);
        java.util.Collections.swap(order, from, target);
        reordered = true;
    }

    private void slideAfterLayout(View block, float previousY) {
        block.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                                int oldLeft, int oldTop, int oldRight, int oldBottom) {
                v.removeOnLayoutChangeListener(this);
                if (v instanceof ReorderBlock && ((ReorderBlock) v).dragging) return;
                v.setTranslationY(previousY - top);
                v.animate().translationY(0).setDuration(300)
                        .setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator()).start();
            }
        });
    }

    private void finishEditing() {
        if (!editing) return;
        persistOrder();
        editing = false;
    }

    private void persistOrder() {
        if (!reordered) return;
        reordered = false;
        List<Section> persisted = getStoredOrder();
        int next = 0;
        for (int i = 0; i < persisted.size(); i++) {
            if (sections.containsKey(persisted.get(i))) persisted.set(i, order.get(next++));
        }
        settings.edit().putString(orderKey(), String.join(",", persisted.stream().map(s -> s.id)
                .toArray(String[]::new))).apply();
    }

    private List<Section> getOrder() {
        List<Section> result = getStoredOrder();
        result.removeIf(section -> !sections.containsKey(section));
        return result;
    }

    private List<Section> getStoredOrder() {
        List<Section> result = new ArrayList<>();
        for (String id : settings.getString(orderKey(), "").split(",")) {
            for (Section section : Section.values()) {
                if (section.id.equals(id) && !result.contains(section)) {
                    result.add(section);
                }
            }
        }
        for (Section section : Section.values()) {
            if (!result.contains(section)) result.add(section);
        }
        return result;
    }

    private String orderKey() {
        return "collection_sections." + selectedShelf;
    }

    private FrameLayout playlistTile(float width, List<Catalog.Item> previews) {
        FrameLayout tile = new FrameLayout(host);
        tile.setBackground(ui.capsule(0x14ffffff, 8));
        tile.setClipToOutline(true);
        int inset = ui.dp(4 * width / 76);
        int thumbnail = ui.dp(32 * width / 76);
        for (int i = 0; i < Math.min(4, previews.size()); i++) {
            FrameLayout.LayoutParams box = new FrameLayout.LayoutParams(thumbnail, thumbnail);
            box.setMargins(inset + (i % 2) * (thumbnail + inset),
                    inset + (i / 2) * (thumbnail + inset), 0, 0);
            tile.addView(host.art(previews.get(i), 4), box);
        }
        tile.setContentDescription("Мои плейлисты");
        if (!editing) tile.setOnClickListener(v -> actions.openSection("my_playlists"));
        return tile;
    }

    private LayoutParams spaced(int width, int height) {
        LayoutParams params = new LayoutParams(width, height);
        params.rightMargin = ui.dp(8);
        return params;
    }

    private static Map<Section, List<Catalog.Item>> group(List<Catalog.Item> items,
                                                           List<Catalog.Item> ownPlaylists, int shelf) {
        Map<Section, List<Catalog.Item>> result = new EnumMap<>(Section.class);
        for (Catalog.Item item : items) {
            Section section = Section.forItem(item);
            if (section != null) result.computeIfAbsent(section, ignored -> new ArrayList<>()).add(item);
        }
        if (shelf == 0 && !ownPlaylists.isEmpty()) {
            result.computeIfAbsent(Section.PLAYLISTS, ignored -> new ArrayList<>());
        }
        return result;
    }
}
