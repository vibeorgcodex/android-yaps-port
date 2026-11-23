package org.vibeorg.yaps;

import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** A search hit and a filmography entry share the same cover, caption and collection action. */
final class CatalogResultRow {
    static void append(MainActivity host, IosShelfUi ui, LinearLayout content, Catalog.Item item,
                       int domain, Runnable open) {
        appendRow(host, ui, content, item, domain, open, null, null, false);
    }

    static void appendSearch(MainActivity host, IosShelfUi ui, LinearLayout content, Catalog.Item item,
                             int domain, Runnable open, View play, Runnable watch) {
        appendRow(host, ui, content, item, domain, open, play, watch, true);
    }

    private static void appendRow(MainActivity host, IosShelfUi ui, LinearLayout content, Catalog.Item item,
                                  int domain, Runnable open, View play, Runnable watch, boolean search) {
        LinearLayout result = ui.row();
        result.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        boolean music = domain == 1;
        int width = music ? 80 : 76;
        boolean tall = search ? SearchEntity.poster(item) : IosShelfUi.poster(item);
        int height = tall ? 114 : width;
        FrameLayout artwork = new FrameLayout(host);
        View cover = search ? SearchEntity.artwork(host, item, SearchEntity.round(item) ? width : 8)
                : ui.artwork(item, width, height);
        artwork.addView(cover, new FrameLayout.LayoutParams(-1, -1));
        if (play != null) {
            FrameLayout.LayoutParams pin = new FrameLayout.LayoutParams(ui.dp(32), ui.dp(32), Gravity.BOTTOM | Gravity.LEFT);
            pin.setMargins(ui.dp(4), 0, 0, ui.dp(4));
            artwork.addView(play, pin);
        }
        result.addView(artwork, new LinearLayout.LayoutParams(ui.dp(width), ui.dp(height)));
        LinearLayout captions = ui.column();
        TextView title = ui.text(item.title, music ? 15 : 18, Color.WHITE, !music);
        ui.lines(title, 2);
        captions.addView(title);
        String subtitle = search ? SearchEntity.subtitle(item) : item.subtitle;
        if (!subtitle.isEmpty()) {
            TextView detail = ui.text(subtitle, 13, IosShelfUi.SUBTITLE, false);
            ui.lines(detail, search ? 1 : 2);
            captions.addView(detail);
        }
        if (watch != null) {
            View button = host.detailButton("Смотреть", "iconPlay", "Смотреть " + item.title, 32, false, watch);
            LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(-2, ui.dp(32));
            box.topMargin = ui.dp(6);
            captions.addView(button, box);
        }
        LinearLayout.LayoutParams captionsBox = new LinearLayout.LayoutParams(0, -2, 1);
        captionsBox.leftMargin = ui.dp(12);
        result.addView(captions, captionsBox);
        if (item.isOtt() || "movie".equals(item.type) || "series".equals(item.type) || "book".equals(item.type)
                || "audiobook".equals(item.type) || music) {
            FrameLayout action = ui.icon(saveGlyph(host, item, domain), "Сохранить " + item.title, 40, 20,
                    host.isSaved(item) ? 0xffa332ff : IosShelfUi.SUBTITLE, null);
            action.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            action.setOnClickListener(v -> {
                boolean saved = host.toggleSaved(item);
                ImageView image = (ImageView) action.getChildAt(0);
                IosAssets.transitionIcon(image, saveGlyph(host, item, domain));
                image.setColorFilter(saved ? 0xffa332ff : IosShelfUi.SUBTITLE, android.graphics.PorterDuff.Mode.SRC_IN);
            });
            result.addView(action);
        }
        result.setTag(item.key());
        result.setOnClickListener(v -> open.run());
        content.addView(result);
        ui.divider(content, 16, 16);
    }

    private static String saveGlyph(MainActivity host, Catalog.Item item, int domain) {
        if ("book".equals(item.type) || "audiobook".equals(item.type)) return host.isSaved(item) ? "iconDone" : "iconAdd";
        if (domain == 2) return host.isSaved(item) ? "iconBookmarkFilled" : "iconBookmark";
        return host.isSaved(item) ? "iconLiked" : "iconLike";
    }

    private CatalogResultRow() {}
}
