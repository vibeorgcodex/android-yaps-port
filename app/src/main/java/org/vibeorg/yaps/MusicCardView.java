package org.vibeorg.yaps;

import android.graphics.Color;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shared album, track, playlist and artist tile from DesignSystem/MusicCard.swift. */
final class MusicCardView extends LinearLayout {
    enum Size {
        SMALL(13, 16), MEDIUM(15, 20), LARGE(15, 20);

        final int font, line;

        Size(int font, int line) {
            this.font = font;
            this.line = line;
        }
    }

    MusicCardView(MainActivity host, View artwork, String title, String subtitle, boolean circle, Size size) {
        this(host, artwork, title, subtitle, circle, size, null);
    }

    MusicCardView(MainActivity host, View artwork, String title, String subtitle, boolean circle,
                  Size size, View avatar) {
        this(host, artwork, title, subtitle, circle, size, avatar, false);
    }

    MusicCardView(MainActivity host, View artwork, String title, String subtitle, boolean circle,
                  Size size, View avatar, boolean flowingCaption) {
        super(host);
        IosShelfUi ui = new IosShelfUi(host);
        setOrientation(VERTICAL);
        FrameLayout square = new FrameLayout(host) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int side = MeasureSpec.getSize(widthSpec);
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY));
            }
        };
        square.setBackground(ui.capsule(flowingCaption ? Color.TRANSPARENT : 0x14ffffff, circle ? 1000 : size == Size.LARGE ? 18 : 12));
        square.setClipToOutline(true);
        square.addView(artwork, new FrameLayout.LayoutParams(-1, -1));
        addView(square, new LayoutParams(-1, -2));

        boolean hasSubtitle = !circle && !subtitle.isEmpty();
        LinearLayout caption = ui.column();
        caption.setPadding(0, 0, ui.dp(circle ? 0 : 8), 0);
        LayoutParams captionBox = new LayoutParams(-1, -2);
        captionBox.topMargin = ui.dp(6);
        if (avatar != null && size == Size.LARGE) {
            LinearLayout credit = ui.row();
            LayoutParams portrait = new LayoutParams(ui.dp(40), ui.dp(40));
            portrait.rightMargin = ui.dp(8);
            credit.addView(avatar, portrait);
            credit.addView(caption, new LayoutParams(0, -2, 1));
            addView(credit, captionBox);
        } else {
            addView(caption, captionBox);
        }

        TextView name = ui.text(title, size.font, Color.WHITE, false);
        Paint.FontMetricsInt metrics = name.getPaint().getFontMetricsInt();
        int line = Math.max(ui.dp(size.line), metrics.descent - metrics.ascent);
        int overlap = !circle && size != Size.SMALL ? ui.dp(2) : 0;
        if (!flowingCaption) caption.setMinimumHeight(2 * line - overlap);
        name.setLineSpacing(line - (metrics.descent - metrics.ascent), 1f);
        ui.lines(name, flowingCaption || circle || (!hasSubtitle && size == Size.SMALL) ? 2 : 1);
        if (circle) name.setGravity(Gravity.CENTER_HORIZONTAL);
        caption.addView(name, new LayoutParams(-1, hasSubtitle && !flowingCaption ? line : -2));
        if (hasSubtitle) {
            TextView detail = ui.text(subtitle, size.font, 0x99ffffff, false);
            ui.lines(detail, 1);
            LayoutParams detailBox = new LayoutParams(-1, line);
            detailBox.topMargin = -overlap;
            caption.addView(detail, detailBox);
        }
        setContentDescription(hasSubtitle ? title + ", " + subtitle : title);
    }
}
