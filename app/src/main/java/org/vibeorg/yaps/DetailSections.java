package org.vibeorg.yaps;

import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;

/** The numbered album track list and horizontal editorial shelves on entity screens. */
final class DetailSections {
    private final MainActivity host;
    private final IosShelfUi ui;

    DetailSections(MainActivity host) {
        this.host = host;
        this.ui = new IosShelfUi(host);
    }

    View trackRow(Catalog.Item track, int number, Runnable share) {
        FrameLayout row = new FrameLayout(host);
        row.setMinimumHeight(ui.dp(56));
        row.setContentDescription(number + ". " + track.title);
        LinearLayout content = ui.row();
        content.setPadding(ui.dp(8), ui.dp(4), 0, ui.dp(4));
        row.addView(content, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
        TextView index = ui.text(Integer.toString(number), 15, IosShelfUi.SUBTITLE, false);
        index.setGravity(Gravity.CENTER);
        content.addView(index, new LinearLayout.LayoutParams(ui.dp(number >= 100 ? 28 : 18), -2));
        LinearLayout titles = ui.column();
        LinearLayout.LayoutParams textBox = new LinearLayout.LayoutParams(0, -2, 1);
        textBox.leftMargin = ui.dp(6);
        content.addView(titles, textBox);
        caption(titles, track.title, Color.WHITE, 1);
        if (!track.subtitle.isEmpty()) caption(titles, track.subtitle, IosShelfUi.SUBTITLE, 1);
        content.addView(ui.icon("iconMore", "Поделиться треком " + track.title,
                40, 20, IosShelfUi.SUBTITLE, share));
        View line = new View(host);
        line.setBackgroundColor(IosShelfUi.DIVIDER);
        row.addView(line, new FrameLayout.LayoutParams(-1, Math.max(1, ui.dp(.67f)), Gravity.BOTTOM));
        return row;
    }

    void related(LinearLayout content, Catalog.Item parent, List<Catalog.Item> entries) {
        LinkedHashMap<String, List<Catalog.Item>> shelves = new LinkedHashMap<>();
        for (Catalog.Item entry : entries) {
            if (entry.key().equals(parent.key())) continue;
            String label;
            switch (parent.type) {
                case "book": label = "Книги писателя"; break;
                case "album": label = "Другие альбомы"; break;
                case "artist": label = "Альбомы"; break;
                case "person": label = entry.type.equals("book") ? "Книги" : "Фильмы и сериалы"; break;
                default: label = entry.type.equals("person") ? "В ролях" : "Похожие фильмы";
            }
            shelves.computeIfAbsent(label, ignored -> new ArrayList<>()).add(entry);
        }
        for (String label : shelves.keySet()) {
            int viewport = content.getWidth() > 0 ? content.getWidth()
                    : host.getResources().getDisplayMetrics().widthPixels;
            int width = Math.round(viewport / host.getResources().getDisplayMetrics().density / 3);
            shelf(content, label, shelves.get(label), width, false, host::open);
        }
    }

    HorizontalScrollView shelf(LinearLayout content, String label, List<Catalog.Item> entries,
                               int width, boolean portraits, Consumer<Catalog.Item> open) {
        heading(content, label);
        HorizontalScrollView scroll = ui.horizontalScroll();
        LinearLayout strip = ui.row();
        strip.setGravity(Gravity.TOP);
        scroll.addView(strip, new HorizontalScrollView.LayoutParams(-2, -2));
        int leading = content.getPaddingLeft();
        int trailing = content.getPaddingRight();
        content.setClipToPadding(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(leading, 0, trailing, 0);
        LinearLayout.LayoutParams stripFrame = new LinearLayout.LayoutParams(-1, -2);
        stripFrame.leftMargin = -leading;
        stripFrame.rightMargin = -trailing;
        content.addView(scroll, stripFrame);
        float density = host.getResources().getDisplayMetrics().density;
        float viewport = content.getWidth() > 0 ? content.getWidth() / density
                : Math.min(1100, host.getResources().getConfiguration().screenWidthDp);
        float leadingDp = leading / density;
        int whole = Math.max(1, Math.round((viewport - leadingDp - IosContentLayout.PEEK) / (width + 8)));
        float cardWidth = IosContentLayout.peekWidth(viewport, leadingDp, whole, 8);
        width = Math.round(cardWidth);
        for (Catalog.Item entry : entries) {
            int height = Math.round((portraits || IosShelfUi.poster(entry)) ? cardWidth * 1.5f : cardWidth);
            LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(ui.dp(cardWidth), -2);
            frame.rightMargin = ui.dp(8);
            strip.addView(card(entry, width, height, portraits, open), frame);
        }
        return scroll;
    }

    void heading(LinearLayout content, String name) {
        heading(content, name, null);
    }

    void heading(LinearLayout content, String name, Runnable action) {
        int before = content.getChildCount();
        ui.heading(content, name, action, 24, 12);
        ViewGroup row = (ViewGroup) content.getChildAt(before);
        // DetailSections already has its 16 dp outer inset.
        row.setPadding(0, row.getPaddingTop(), 0, row.getPaddingBottom());
        if (android.os.Build.VERSION.SDK_INT >= 28) row.getChildAt(0).setAccessibilityHeading(true);
    }

    LinearLayout card(Catalog.Item entry, int width, int height, boolean portrait, Consumer<Catalog.Item> open) {
        LinearLayout card = ui.column();
        View art = portrait ? host.art(entry, 8) : ui.artwork(entry, width, height);
        if (portrait && entry.image.isEmpty()) {
            TextView initials = ui.headline(initials(entry.title), 26, IosShelfUi.SUBTITLE);
            initials.setGravity(Gravity.CENTER);
            initials.setBackground(ui.capsule(MainActivity.PANEL, 8));
            art = initials;
        }
        card.addView(art, new LinearLayout.LayoutParams(-1, ui.dp(height)));
        TextView title = caption(card, entry.title, Color.WHITE, 2);
        title.setPadding(0, ui.dp(6), 0, 0);
        if (!entry.subtitle.isEmpty()) caption(card, entry.subtitle, IosShelfUi.SUBTITLE, 2);
        card.setOnClickListener(v -> open.accept(entry));
        card.setContentDescription(entry.subtitle.isEmpty() ? entry.title : entry.title + ", " + entry.subtitle);
        return card;
    }

    private String initials(String name) {
        String[] words = name.trim().split("\\s+");
        if (words.length == 0 || words[0].isEmpty()) return "";
        return words[0].substring(0, 1) + (words.length > 1 ? words[words.length - 1].substring(0, 1) : "");
    }

    private TextView caption(LinearLayout parent, String text, int ink, int lines) {
        TextView label = ui.text(text, 15, ink, false);
        label.setMaxLines(lines);
        label.setEllipsize(TextUtils.TruncateAt.END);
        parent.addView(label);
        return label;
    }
}
