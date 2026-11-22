package org.vibeorg.yaps;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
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

    void media(LinearLayout feed, String title, List<Catalog.Item> items, int service,
               boolean ranked, Runnable headerAction) {
        if (items.isEmpty()) return;
        heading(feed, title, !ranked, ranked, headerAction);
        feed.addView(ui.rail(16, 8, (row, viewport) -> {
            float width = IosContentLayout.shelfCard(viewport, 2, 8, 224);
            int limit = ranked ? Math.min(10, items.size()) : items.size();
            for (int i = 0; i < limit; i++) {
                Catalog.Item entry = items.get(i);
                View tile;
                if (service == MUSIC) {
                    View art = ui.artwork(entry, Math.round(width), Math.round(width));
                    tile = new MusicCardView(host, art, entry.title, entry.subtitle,
                            IosShelfUi.circular(entry), MusicCardView.Size.MEDIUM);
                } else {
                    tile = poster(entry, width, service == BOOKS, ranked ? i + 1 : 0);
                }
                tile.setContentDescription((ranked ? (i + 1) + ". " : "") + entry.title);
                tile.setFocusable(true);
                IosShelfUi.pressScale(tile, .97f);
                tile.setOnClickListener(v -> {
                    if ("track".equals(entry.type)) host.playSearchResult(entry, items);
                    else host.open(entry);
                });
                LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(ui.dp(width), -2);
                if (i > 0) slot.leftMargin = ui.dp(8);
                row.addView(tile, slot);
            }
        }), new LinearLayout.LayoutParams(-1, -2));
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
        float height = 1.5f * width;
        FrameLayout card = new FrameLayout(host);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        FrameLayout.LayoutParams cover = new FrameLayout.LayoutParams(ui.dp(slot) - ui.dp(lead), ui.dp(height));
        cover.leftMargin = ui.dp(lead);
        card.addView(ui.artwork(item, Math.round(width), Math.round(height)), cover);

        LinearLayout labels = ui.column();
        TextView name = ui.text(item.title, 13, Color.WHITE, false);
        ui.lines(name, place == 0 ? 2 : 1);
        labels.addView(name);
        if (book && !item.subtitle.isEmpty()) {
            TextView author = ui.text(item.subtitle, 13, IosShelfUi.SUBTITLE, false);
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
