package org.vibeorg.yaps;

import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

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
            TextView heading = ui.headline(label, 24, Color.WHITE);
            heading.setPadding(0, ui.dp(24), 0, ui.dp(12));
            if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
            content.addView(heading);
            HorizontalScrollView scroll = ui.horizontalScroll();
            LinearLayout row = ui.row();
            row.setGravity(Gravity.TOP);
            scroll.addView(row, new HorizontalScrollView.LayoutParams(-2, -2));
            content.addView(scroll);
            float density = host.getResources().getDisplayMetrics().density;
            int viewport = content.getWidth() > 0 ? content.getWidth()
                    : host.getResources().getDisplayMetrics().widthPixels;
            int width = Math.round(Math.max(104, Math.min(220, viewport / density / 3)));
            for (Catalog.Item entry : shelves.get(label)) {
                int height = IosShelfUi.poster(entry) ? Math.round(width * 1.5f) : width;
                LinearLayout card = ui.column();
                card.addView(ui.artwork(entry, width, height), new LinearLayout.LayoutParams(-1, ui.dp(height)));
                TextView title = caption(card, entry.title, Color.WHITE, 2);
                title.setPadding(0, ui.dp(6), 0, 0);
                if (!entry.subtitle.isEmpty()) caption(card, entry.subtitle, IosShelfUi.SUBTITLE, 1);
                card.setOnClickListener(v -> host.open(entry));
                LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(ui.dp(width), -2);
                frame.rightMargin = ui.dp(8);
                row.addView(card, frame);
            }
        }
    }

    private TextView caption(LinearLayout parent, String text, int ink, int lines) {
        TextView label = ui.text(text, 15, ink, false);
        label.setMaxLines(lines);
        label.setEllipsize(TextUtils.TruncateAt.END);
        parent.addView(label);
        return label;
    }
}
