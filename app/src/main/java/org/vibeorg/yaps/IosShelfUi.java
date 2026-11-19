package org.vibeorg.yaps;

import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.IntConsumer;

/** Common type, ink, and navigation dimensions for the catalog shelves and search. */
final class IosShelfUi {
    static final int SIDE = 16;
    static final int GUTTER = 8;
    static final int SUBTITLE = 0x80ffffff;
    static final int DIM_TEXT = 0xccffffff;
    static final int DIVIDER = 0x26ffffff;

    private final MainActivity host;

    IosShelfUi(MainActivity host) {
        this.host = host;
    }

    int dp(float n) {
        return host.dp(n);
    }

    LinearLayout column() {
        LinearLayout view = new LinearLayout(host);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout row() {
        LinearLayout view = new LinearLayout(host);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    TextView text(String value, float sp, int ink, boolean bold) {
        TextView label = new TextView(host);
        label.setText(value);
        label.setTextSize(sp);
        label.setTextColor(ink);
        label.setIncludeFontPadding(false);
        label.setTypeface(IosAssets.text(host, bold));
        return label;
    }

    TextView headline(String value, float sp, int ink) {
        TextView label = text(value, sp, ink, true);
        label.setTypeface(IosAssets.display(host, true));
        return label;
    }

    void lines(TextView label, int max) {
        label.setMaxLines(max);
        label.setEllipsize(TextUtils.TruncateAt.END);
    }

    FrameLayout icon(String name, String description, float box, float glyph, int ink, Runnable action) {
        FrameLayout target = new FrameLayout(host);
        target.setLayoutParams(new LinearLayout.LayoutParams(dp(box), dp(box)));
        ImageView image = new ImageView(host);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        IosAssets.apply(image, name);
        image.setColorFilter(ink);
        target.addView(image, new FrameLayout.LayoutParams(dp(glyph), dp(glyph), Gravity.CENTER));
        if (description != null) target.setContentDescription(description);
        if (action != null) target.setOnClickListener(v -> action.run());
        else target.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return target;
    }

    GradientDrawable capsule(int color, float radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    Drawable glass() {
        return new BottomChromeView.Glass(host, 32, .08f, .67f);
    }

    HorizontalScrollView tabs(String[] titles, int active, boolean secondary, IntConsumer onSelect) {
        HorizontalScrollView scroll = horizontalScroll();
        LinearLayout row = row();
        row.setPadding(dp(SIDE), 0, dp(SIDE), 0);
        for (int i = 0; i < titles.length; i++) {
            int index = i;
            boolean selected = i == active;
            int color = selected ? 0xffdcc0ef : secondary ? DIM_TEXT : Color.WHITE;
            TextView tab = secondary ? text(titles[i], 15, color, true)
                    : headline(titles[i], 24, color);
            if (!secondary) tab.setLetterSpacing(.015f);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(dp(secondary ? 16 : 10), 0, dp(secondary ? 16 : 10), 0);
            tab.setSingleLine(true);
            tab.setSelected(selected);
            if (selected || secondary) {
                GradientDrawable background = selected
                        ? new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                            new int[]{0xad4b207a, 0xc4592d80})
                        : capsule(0x14ffffff, 24);
                background.setCornerRadius(dp(24));
                background.setStroke(Math.max(1, dp(.66f)), selected ? 0x4dffffff : DIVIDER);
                tab.setBackground(background);
            }
            tab.setOnClickListener(v -> {
                v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                onSelect.accept(index);
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(40));
            if (secondary && i + 1 < titles.length) params.rightMargin = dp(6);
            row.addView(tab, params);
            if (selected && secondary) scroll.post(() -> scroll.scrollTo(tab.getLeft() - dp(SIDE), 0));
        }
        scroll.addView(row, new HorizontalScrollView.LayoutParams(-2, -1));
        return scroll;
    }

    HorizontalScrollView horizontalScroll() {
        HorizontalScrollView scroll = new HorizontalScrollView(host);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        return scroll;
    }

    void heading(LinearLayout container, String title, Runnable action, int top, int bottom) {
        heading(container, title, action, top, bottom, 28);
    }

    void heading(LinearLayout container, String title, Runnable action, int top, int bottom, int lineHeight) {
        LinearLayout row = row();
        row.setPadding(dp(SIDE), dp(top), dp(SIDE), dp(bottom));
        TextView heading = headline(title, 24, Color.WHITE);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(heading, new LinearLayout.LayoutParams(-2, dp(lineHeight)));
        if (action != null) {
            row.addView(icon("iconChevronRight", null, 20, 16, SUBTITLE, null));
            row.setOnClickListener(v -> action.run());
        }
        container.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    static boolean poster(Catalog.Item item) {
        return "movie".equals(item.type) || "series".equals(item.type) || "episode".equals(item.type)
                || "book".equals(item.type);
    }

    static boolean circular(Catalog.Item item) {
        return "artist".equals(item.type) || ("person".equals(item.type)
                && !item.subtitle.toLowerCase(java.util.Locale.ROOT).contains("режисс"));
    }

    View artwork(Catalog.Item item, int width, int height) {
        if (!"book".equals(item.type)) return image(item, circular(item) ? width : 8);
        FrameLayout book = new FrameLayout(host);
        View pages = new View(host);
        pages.setBackground(capsule(0xffd1cbbf, 3));
        FrameLayout.LayoutParams pagesBox = new FrameLayout.LayoutParams(-1, -1);
        pagesBox.setMargins(dp(3), dp(3), 0, dp(1));
        book.addView(pages, pagesBox);
        FrameLayout.LayoutParams coverBox = new FrameLayout.LayoutParams(-1, -1);
        coverBox.rightMargin = dp(4);
        book.addView(image(item, 4), coverBox);
        View spine = new View(host);
        spine.setBackgroundColor(0x39000000);
        FrameLayout.LayoutParams spineBox = new FrameLayout.LayoutParams(dp(4), -1);
        spineBox.setMargins(dp(3), dp(2), 0, dp(2));
        book.addView(spine, spineBox);
        book.setClipToOutline(true);
        book.setBackground(capsule(0xff151515, 4));
        return book;
    }

    private View image(Catalog.Item item, float radius) {
        return item.image.startsWith("asset:")
                ? host.exactArtwork(item.image.substring("asset:".length()), radius)
                : host.art(item, radius);
    }
}
