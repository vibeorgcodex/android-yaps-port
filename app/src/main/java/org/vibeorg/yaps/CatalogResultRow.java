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
                       int domain, Runnable open, Runnable play) {
        LinearLayout result = ui.row();
        result.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        boolean music = domain == 1;
        int width = music ? 80 : 76;
        boolean tall = !music && (IosShelfUi.poster(item)
                || ("person".equals(item.type) && !IosShelfUi.circular(item)));
        int height = tall ? 114 : width;
        FrameLayout artwork = new FrameLayout(host);
        artwork.addView(ui.artwork(item, width, height), new FrameLayout.LayoutParams(-1, -1));
        if ("track".equals(item.type)) {
            View button = ui.icon("iconPlay", "Слушать " + item.title, 32, 16, Color.WHITE,
                    play);
            button.setBackground(ui.glass());
            FrameLayout.LayoutParams pin = new FrameLayout.LayoutParams(ui.dp(32), ui.dp(32), Gravity.BOTTOM | Gravity.LEFT);
            pin.setMargins(ui.dp(4), 0, 0, ui.dp(4));
            artwork.addView(button, pin);
        }
        result.addView(artwork, new LinearLayout.LayoutParams(ui.dp(width), ui.dp(height)));
        LinearLayout captions = ui.column();
        TextView title = ui.text(item.title, music ? 15 : 18, Color.WHITE, !music);
        ui.lines(title, 2);
        captions.addView(title);
        TextView detail = ui.text(item.subtitle, 13, IosShelfUi.SUBTITLE, false);
        ui.lines(detail, 2);
        captions.addView(detail);
        LinearLayout.LayoutParams captionsBox = new LinearLayout.LayoutParams(0, -2, 1);
        captionsBox.leftMargin = ui.dp(12);
        result.addView(captions, captionsBox);
        if ("movie".equals(item.type) || "series".equals(item.type) || "book".equals(item.type)
                || "audiobook".equals(item.type) || music) {
            FrameLayout action = ui.icon(saveGlyph(host, item, domain), "Сохранить " + item.title, 40, 20,
                    host.isSaved(item) ? 0xffa332ff : IosShelfUi.SUBTITLE, null);
            action.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            action.setOnClickListener(v -> {
                boolean saved = host.toggleSaved(item);
                ImageView image = (ImageView) action.getChildAt(0);
                IosAssets.apply(image, saveGlyph(host, item, domain));
                image.setColorFilter(saved ? 0xffa332ff : IosShelfUi.SUBTITLE, android.graphics.PorterDuff.Mode.SRC_IN);
            });
            result.addView(action);
        }
        result.setOnClickListener(v -> open.run());
        content.addView(result);
        ui.divider(content, 16, 16);
    }

    private static String saveGlyph(MainActivity host, Catalog.Item item, int domain) {
        if (domain == 2) return host.isSaved(item) ? "iconBookmarkFilled" : "iconBookmark";
        return host.isSaved(item) ? "iconLiked" : "iconLike";
    }

    private CatalogResultRow() {}
}
