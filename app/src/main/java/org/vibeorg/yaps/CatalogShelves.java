package org.vibeorg.yaps;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** The catalog sections used by the showcase and by their respective service feeds. */
final class CatalogShelves {
    private static final int MUSIC = 1, BOOKS = 3;
    private final MainActivity host;
    private final IosShelfUi ui;

    CatalogShelves(MainActivity host) {
        this.host = host;
        ui = new IosShelfUi(host);
    }

    void personal(LinearLayout feed, List<Catalog.Shelf> rows, int service) {
        if (rows.isEmpty()) {
            TextView empty = ui.text(host.isPersonalMode() ? "Пока нет рекомендаций" : "Личный каталог недоступен", 16, IosShelfUi.SUBTITLE, false);
            empty.setGravity(Gravity.CENTER);
            feed.addView(empty, new LinearLayout.LayoutParams(-1, ui.dp(160)));
            return;
        }
        if (rows.size() > 12) {
            feed.addView(new PersonalRows(rows, service), new LinearLayout.LayoutParams(-1, -2));
            return;
        }
        for (Catalog.Shelf row : rows) personalRow(feed, row, service);
    }

    private void personalRow(LinearLayout feed, Catalog.Shelf row, int service) {
        if (service == 2 && (PersonalPresentation.announcement(row) || PersonalPresentation.channels(row))) {
            cinemaArtworkRail(feed, row);
        } else if (row.items.isEmpty()) {
            heading(feed, row.title, false, false, null);
            TextView empty = ui.text("Пока пусто", 15, IosShelfUi.SUBTITLE, false);
            empty.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(16));
            feed.addView(empty);
        } else if (service == MUSIC && !row.ranked && row.items.stream().allMatch(item -> "track".equals(item.type))) {
            tracks(feed, row.title, row.items);
        } else {
            media(feed, row.title, row.items, service, row.ranked);
        }
    }

    private void cinemaArtworkRail(LinearLayout feed, Catalog.Shelf shelf) {
        if (shelf.items.isEmpty()) return;
        boolean channels = PersonalPresentation.channels(shelf);
        if (channels) heading(feed, shelf.title, false, false, null);
        feed.addView(ui.rail(16, 8, (row, viewport) -> {
            int size = Math.round(IosContentLayout.shelfCard(viewport, channels ? 4 : 3, 8, 200));
            for (Catalog.Item item : shelf.items) {
                View card = channels ? ui.artwork(item, size, size) : host.moviePoster(item, 12);
                card.setContentDescription(item.title);
                IosShelfUi.pressScale(card, .97f);
                card.setOnClickListener(v -> host.open(item));
                LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(ui.dp(size),
                        ui.dp(channels ? size : Math.round(size * 1.5f)));
                if (row.getChildCount() > 0) frame.leftMargin = ui.dp(8);
                row.addView(card, frame);
            }
        }), new LinearLayout.LayoutParams(-1, -2));
    }

    /** Keep scroll space for every exported row but create expensive card trees only as they approach the viewport. */
    private final class PersonalRows extends LinearLayout implements ViewTreeObserver.OnScrollChangedListener {
        private final List<Catalog.Shelf> shelves;
        private final int service;
        private final int[] location = new int[2];
        private int measuredWidth;
        private boolean queued;
        private final Runnable bind = this::bindVisible;

        PersonalRows(List<Catalog.Shelf> shelves, int service) {
            super(host);
            this.shelves = shelves;
            this.service = service;
            setOrientation(VERTICAL);
            for (int i = 0; i < shelves.size(); i++) addView(ui.column(), new LayoutParams(-1, -2));
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            if (width > 0 && width != measuredWidth) {
                measuredWidth = width;
                float viewport = width / getResources().getDisplayMetrics().density;
                float card = IosContentLayout.shelfCard(viewport, 2, 8, 224);
                for (int i = 0; i < shelves.size(); i++) {
                    LinearLayout slot = (LinearLayout)getChildAt(i);
                    if (slot.getChildCount() != 0) continue;
                    Catalog.Shelf shelf = shelves.get(i);
                    float height = 88;
                    if (!shelf.items.isEmpty()) {
                        boolean square = service == MUSIC || shelf.items.stream().allMatch(item -> "audiobook".equals(item.type));
                        height += card * (square ? 1 : 1.5f);
                    }
                    slot.setMinimumHeight(ui.dp(height));
                }
            }
            super.onMeasure(widthSpec, heightSpec);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            getViewTreeObserver().addOnScrollChangedListener(this);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            scheduleBind();
        }

        @Override public void onScrollChanged() { scheduleBind(); }

        private void scheduleBind() {
            if (queued || !isAttachedToWindow()) return;
            queued = true;
            postOnAnimation(bind);
        }

        private void bindVisible() {
            queued = false;
            int viewport = getRootView().getHeight();
            if (viewport <= 0) return;
            getLocationInWindow(location);
            int start = -location[1] - viewport / 2;
            int end = start + 2 * viewport;
            for (int i = 0; i < shelves.size(); i++) {
                LinearLayout slot = (LinearLayout)getChildAt(i);
                if (slot.getTop() > end) break;
                if (slot.getBottom() < start || slot.getChildCount() != 0) continue;
                slot.setMinimumHeight(0);
                personalRow(slot, shelves.get(i), service);
            }
        }

        @Override protected void onDetachedFromWindow() {
            getViewTreeObserver().removeOnScrollChangedListener(this);
            removeCallbacks(bind);
            queued = false;
            super.onDetachedFromWindow();
        }
    }

    void media(LinearLayout feed, String title, List<Catalog.Item> items, int service, boolean ranked) {
        if (items.isEmpty()) return;
        List<Catalog.Item> shown = ranked && !host.usesPersonalCatalog() ? items.subList(0, Math.min(10, items.size())) : items;
        heading(feed, title, !ranked, ranked, service == 0 ? () -> host.showTab(4) : () -> open(title, shown, service));
        feed.addView(ui.rail(16, 8, (row, viewport) -> {
            boolean albums = host.usesPersonalCatalog() && service == MUSIC && shown.stream().allMatch(item -> "album".equals(item.type));
            float width = albums ? IosContentLayout.albumShelfWidth(viewport) : IosContentLayout.shelfCard(viewport, 2, 8, 224);
            for (int i = 0; i < shown.size(); i++) {
                View tile = card(shown.get(i), shown, width, service, ranked ? i + 1 : 0);
                LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(ui.dp(width), -2);
                if (i > 0) slot.leftMargin = ui.dp(8);
                row.addView(tile, slot);
            }
        }), new LinearLayout.LayoutParams(-1, -2));
    }

    private View card(Catalog.Item item, List<Catalog.Item> items, float width, int service, int rank) {
        if (service == 0) service = SearchResults.domain(item);
        View tile;
        if (service == MUSIC) {
            View art = ui.artwork(item, Math.round(width), Math.round(width));
            tile = new MusicCardView(host, art, item.title, item.subtitle,
                    IosShelfUi.circular(item), MusicCardView.Size.MEDIUM);
        } else {
            tile = poster(item, width, service == BOOKS, rank);
        }
        tile.setContentDescription((rank == 0 ? "" : rank + ". ") + item.title);
        tile.setFocusable(true);
        IosShelfUi.pressScale(tile, .97f);
        tile.setOnClickListener(v -> {
            if ("track".equals(item.type)) host.playSearchResult(item, items);
            else host.open(item);
        });
        return tile;
    }

    /** The same items and card actions as the rail, in a vertical, viewport-sized collection. */
    void open(String title, List<Catalog.Item> items, int service) {
        ScrollView page = new ScrollView(host);
        page.setTag(title);
        page.setId(R.id.expanded_shelf);
        page.setVerticalScrollBarEnabled(false);
        page.setBackgroundColor(Color.BLACK);
        if (!items.isEmpty() && items.stream().allMatch(item -> "track".equals(item.type))) {
            LinearLayout list = ui.column();
            list.setPadding(0, ui.dp(8), 0, host.chromeClearance() + ui.dp(16));
            for (Catalog.Item item : items) {
                LinearLayout row = trackRow(item, () -> host.playSearchResult(item, items));
                row.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
                list.addView(row);
                ui.divider(list, 16, 16);
            }
            page.addView(list);
            host.push(page);
            return;
        }
        LinearLayout grid = new LinearLayout(host) {
            int builtWidth;

            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = MeasureSpec.getSize(widthSpec);
                if (width > 0 && width != builtWidth) {
                    builtWidth = width;
                    removeAllViews();
                    int gap = ui.dp(8);
                    int available = Math.max(1, width - getPaddingLeft() - getPaddingRight());
                    int columns = Math.max(2, (available + gap) / (ui.dp(146) + gap));
                    int tileWidth = Math.max(1, (available - gap * (columns - 1)) / columns);
                    float logicalWidth = tileWidth / getResources().getDisplayMetrics().density;
                    for (int first = 0; first < items.size(); first += columns) {
                        LinearLayout row = ui.row();
                        row.setGravity(Gravity.TOP);
                        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2);
                        rowParams.bottomMargin = ui.dp(16);
                        addView(row, rowParams);
                        for (int col = 0; col < columns && first + col < items.size(); col++) {
                            LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(tileWidth, -2);
                            slot.leftMargin = col == 0 ? 0 : gap;
                            row.addView(card(items.get(first + col), items, logicalWidth, service, 0), slot);
                        }
                    }
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), host.chromeClearance() + ui.dp(16));
        page.addView(grid, new ScrollView.LayoutParams(-1, -2));
        host.push(page);
    }

    void heading(LinearLayout container, String title, boolean arrow, boolean ranked, Runnable action) {
        if (!ranked) {
            container.addView(ui.sectionHeading(title, arrow, action, 16, 12, 24));
            return;
        }
        int tint = IosAccentDrawable.palette(0xffe2bce8);
        LinearLayout header = ui.row();
        header.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(12));
        header.addView(ui.icon("iconTopTen", null, 16, 16, tint, null));
        TextView text = ui.headline(title, 24, tint);
        text.setLetterSpacing(.015f);
        ui.lines(text, 2);
        if (android.os.Build.VERSION.SDK_INT >= 28) text.setAccessibilityHeading(true);
        LinearLayout.LayoutParams caption = new LinearLayout.LayoutParams(-2, -2);
        caption.leftMargin = ui.dp(4);
        header.addView(text, caption);
        if (action != null) header.setOnClickListener(v -> action.run());
        container.addView(header, new LinearLayout.LayoutParams(-1, -2));
    }

    private View poster(Catalog.Item item, float slot, boolean book, int place) {
        float design = book ? 136 : 148;
        float scale = slot / (design + (place == 0 ? 0 : 48));
        float lead = place == 0 ? 0 : 48 * scale;
        float width = slot - lead;
        float height = "audiobook".equals(item.type) ? width : 1.5f * width;
        FrameLayout card = new FrameLayout(host);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        FrameLayout.LayoutParams cover = new FrameLayout.LayoutParams(ui.dp(slot) - ui.dp(lead), ui.dp(height));
        cover.leftMargin = ui.dp(lead);
        card.addView(host.usesPersonalCatalog() && item.isCinema() ? host.moviePoster(item, 8) : ui.artwork(item, Math.round(width), Math.round(height)), cover);

        LinearLayout labels = ui.column();
        TextView name = ui.text(item.title, 13, Color.WHITE, false);
        ui.lines(name, place == 0 ? 2 : 1);
        labels.addView(name);
        if (book && !item.subtitle.isEmpty()) {
            TextView author = ui.text(BookVersions.author(item), 13, IosShelfUi.SUBTITLE, false);
            ui.lines(author, 2);
            labels.addView(author);
        }
        FrameLayout.LayoutParams caption = new FrameLayout.LayoutParams(cover.width, -2);
        caption.leftMargin = cover.leftMargin;
        caption.topMargin = cover.height + ui.dp(8);
        card.addView(labels, caption);

        if (place > 0) {
            ImageView rank = new ImageView(host);
            IosAssets.apply(rank, "topRank" + place);
            rank.setScaleType(ImageView.ScaleType.FIT_CENTER);
            rank.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            FrameLayout.LayoutParams ink = new FrameLayout.LayoutParams(ui.dp(152 * scale), ui.dp(152 * scale));
            ink.leftMargin = ui.dp(lead - 93 * scale);
            ink.topMargin = ui.dp(height / 2 - 77 * scale);
            card.addView(rank, ink);
            card.setTranslationZ(ui.dp(10 - place));
        }
        return card;
    }

    LinearLayout resumeMovie(Catalog.Item movie, float width) {
        LinearLayout card = ui.column();
        FrameLayout cover = new FrameLayout(host);
        cover.setBackground(ui.capsule(0xff191919, 12));
        cover.setClipToOutline(true);
        String still = IosAssets.recentArtworkKey(movie);
        View picture = still.isEmpty() ? ui.image(movie, 0) : host.exactArtwork(still, 0);
        cover.addView(picture, new FrameLayout.LayoutParams(-1, -1));
        View shade = new View(host);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0, 0x30000000}));
        cover.addView(shade, new FrameLayout.LayoutParams(-1, ui.dp(40), Gravity.BOTTOM));
        double progress = host.movieFraction(movie);
        int duration = movie.duration > 0 ? movie.duration
                : host.sessionPreferences("media_positions").getInt("duration:" + movie.key(), 0) / 1000;
        if (duration > 0) {
            int minutes = Math.max(1, (int) Math.ceil((1 - progress) * duration / 60));
            String remaining = minutes < 60 ? minutes + " мин"
                    : minutes / 60 + " ч" + (minutes % 60 == 0 ? "" : " " + minutes % 60 + " мин");
            TextView time = ui.text(remaining, 13, 0x99ffffff, false);
            time.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            FrameLayout.LayoutParams timeBox = new FrameLayout.LayoutParams(-1, ui.dp(16), Gravity.BOTTOM);
            timeBox.setMargins(ui.dp(8), 0, ui.dp(8), ui.dp(15));
            cover.addView(time, timeBox);
            FrameLayout.LayoutParams bar = new FrameLayout.LayoutParams(-1, ui.dp(3), Gravity.BOTTOM);
            bar.setMargins(ui.dp(8), 0, ui.dp(8), ui.dp(8));
            cover.addView(ui.progressBar(progress, width - 16), bar);
        }
        card.addView(cover, new LinearLayout.LayoutParams(-1, ui.dp(width * 9f / 16)));
        TextView title = ui.text(movie.title, 13, Color.WHITE, false);
        ui.lines(title, 1);
        LinearLayout.LayoutParams caption = new LinearLayout.LayoutParams(-1, ui.dp(16));
        caption.topMargin = ui.dp(6);
        card.addView(title, caption);
        return card;
    }

    void tracks(LinearLayout feed, String title, List<Catalog.Item> tracks) {
        if (tracks.isEmpty()) return;
        LinearLayout card = ui.column();
        card.setPadding(0, ui.dp(16), 0, ui.dp(16));
        GradientDrawable surface = ui.capsule(0x14ffffff, 24);
        surface.setStroke(Math.max(1, ui.dp(.67f)), 0x14ffffff);
        card.setBackground(surface);
        card.setClipToOutline(true);
        LinearLayout header = ui.row();
        header.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(12));
        FrameLayout play = ui.icon("iconPlay", "Слушать «" + title + "»", 40, 20, Color.WHITE, () -> {
            Catalog.Item current = host.chromeMusic();
            if (current != null) {
                for (Catalog.Item track : tracks) {
                    if (track.key().equals(current.key())) {
                        host.toggleChromePlayer();
                        return;
                    }
                }
            }
            host.playSearchResult(tracks.get(0), tracks);
        });
        play.setBackground(ui.capsule(0x14ffffff, 20));
        header.addView(play);
        TextView heading = ui.headline(title, 32, Color.WHITE);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        LinearLayout.LayoutParams label = new LinearLayout.LayoutParams(0, -2, 1);
        label.leftMargin = ui.dp(8);
        header.addView(heading, label);
        card.addView(header);
        card.addView(ui.rail(0, 0, (row, viewport) -> {
            float width = IosContentLayout.peekWidth(viewport, 16, 1, 0);
            for (int start = 0; start < tracks.size(); start += 3) {
                LinearLayout group = ui.column();
                int end = Math.min(tracks.size(), start + 3);
                for (int i = start; i < end; i++) {
                    Catalog.Item item = tracks.get(i);
                    LinearLayout track = trackRow(item, () -> host.playSearchResult(item, tracks));
                    track.setPadding(ui.dp(16), i == start ? 0 : ui.dp(8), ui.dp(16), i == end - 1 ? 0 : ui.dp(8));
                    group.addView(track);
                    if (i < end - 1) ui.divider(group, 16, 16);
                }
                row.addView(group, new LinearLayout.LayoutParams(ui.dp(width), -2));
            }
        }), new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(-1, -2);
        box.setMargins(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
        feed.addView(card, box);
    }

    LinearLayout trackRow(Catalog.Item item, Runnable play) {
        LinearLayout row = ui.row();
        row.addView(ui.image(item, 6), new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        LinearLayout labels = ui.column();
        TextView title = ui.text(item.title, 15, Color.WHITE, false);
        ui.lines(title, 1);
        labels.addView(title);
        if (!item.subtitle.isEmpty()) {
            TextView artist = ui.text(item.subtitle, 15, IosShelfUi.SUBTITLE, false);
            ui.lines(artist, 1);
            labels.addView(artist);
        }
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(0, -2, 1);
        box.leftMargin = ui.dp(12);
        row.addView(labels, box);
        if (play != null) {
            row.setContentDescription("Слушать " + item.title);
            row.setOnClickListener(v -> play.run());
        }
        return row;
    }
}
