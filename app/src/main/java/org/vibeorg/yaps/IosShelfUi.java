package org.vibeorg.yaps;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.BiConsumer;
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
        image.setColorFilter(ink, PorterDuff.Mode.SRC_IN);
        target.addView(image, new FrameLayout.LayoutParams(dp(glyph), dp(glyph), Gravity.CENTER));
        if (description != null) target.setContentDescription(description);
        if (action != null) target.setOnClickListener(v -> action.run());
        else target.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return target;
    }

    private static final PathInterpolator PRESS_IN = new PathInterpolator(.23f, 1f, .32f, 1f);
    private static final DecelerateInterpolator RELEASE = new DecelerateInterpolator();

    static void pressScale(View target, float down) {
        target.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().scaleX(down).scaleY(down).setDuration(150).setInterpolator(PRESS_IN).start();
                    break;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_UP:
                    view.animate().scaleX(1).scaleY(1).setDuration(240).setInterpolator(RELEASE).start();
                    break;
            }
            return false;
        });
    }

    FrameLayout profileButton(Runnable open) {
        FrameLayout button = new FrameLayout(host);
        View ring = new View(host) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
                if (w == 0) return;
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2));
                paint.setShader(new LinearGradient(0, 0, w, 0, new int[]{
                        IosAccentDrawable.palette(0xffff5c4d), IosAccentDrawable.palette(0xffeb469f),
                        IosAccentDrawable.palette(0xff8341ef), IosAccentDrawable.palette(0xff3f68f9)},
                        new float[]{0, .2656f, .75f, 1}, Shader.TileMode.CLAMP));
            }

            @Override protected void onDraw(Canvas canvas) {
                canvas.drawCircle(getWidth() / 2f, getHeight() / 2f,
                        (Math.min(getWidth(), getHeight()) - paint.getStrokeWidth()) / 2f, paint);
            }
        };
        button.addView(ring, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER));
        button.addView(host.profileAvatar(20), new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER));
        pressScale(button, .92f);
        button.setContentDescription("Профиль");
        button.setOnClickListener(v -> open.run());
        return button;
    }

    FrameLayout backButton(Runnable action) {
        FrameLayout button = icon("iconChevronRight", "Назад", 40, 24, Color.WHITE, action);
        button.getChildAt(0).setRotation(180);
        button.setBackground(glass());
        return button;
    }

    void menuRow(LinearLayout island, String iconName, String title, String subtitle, Runnable action) {
        LinearLayout row = row();
        row.setMinimumHeight(dp(52));
        row.setPadding(dp(16), dp(6), dp(16), dp(6));
        if (iconName != null) row.addView(icon(iconName, null, 24, 24, Color.WHITE, null));
        LinearLayout copy = column();
        LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(0, -2, 1);
        if (iconName != null) copyParams.leftMargin = dp(12);
        row.addView(copy, copyParams);
        copy.addView(text(title, 16, Color.WHITE, false));
        if (!subtitle.isEmpty()) copy.addView(text(subtitle, 13, SUBTITLE, false));
        row.addView(icon("iconChevronRight", null, 16, 16, 0x66ffffff, null));
        if (action != null) {
            row.setContentDescription(title);
            row.setOnClickListener(v -> action.run());
        }
        island.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    void divider(LinearLayout island, int left, int right) {
        View line = new View(host);
        line.setBackgroundColor(DIVIDER);
        LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(-1, Math.max(1, dp(.5f)));
        frame.setMargins(dp(left), 0, dp(right), 0);
        island.addView(line, frame);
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

    TextView tabButton(String title, boolean selected, boolean secondary, Runnable action) {
        TextView tab = secondary ? text(title, 15, DIM_TEXT, true) : headline(title, 24, Color.WHITE);
        if (!secondary) tab.setLetterSpacing(.015f);
        tab.setSingleLine(true);
        tab.setSelected(selected);
        tab.setGravity(Gravity.CENTER);
        tab.setPadding(dp(secondary ? 16 : 10), 0, dp(secondary ? 16 : 10), 0);
        if (selected) {
            tab.setBackground(new FilterPillDrawable(host.getResources().getDisplayMetrics().density));
            tab.setTextColor(Color.WHITE);
            tab.getPaint().setShader(new LinearGradient(0, dp(6), 0, dp(34),
                    IosAccentDrawable.palette(0xe6e5b3fd), DIM_TEXT, Shader.TileMode.CLAMP));
        } else if (secondary) {
            GradientDrawable background = capsule(0x14ffffff, 24);
            background.setStroke(Math.max(1, dp(.66f)), DIVIDER);
            tab.setBackground(background);
        }
        pressScale(tab, .92f);
        tab.setOnClickListener(v -> {
            if (selected) return;
            v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            action.run();
        });
        return tab;
    }

    HorizontalScrollView tabs(String[] titles, int active, boolean secondary, IntConsumer onSelect) {
        HorizontalScrollView scroll = horizontalScroll();
        scroll.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        LinearLayout row = row();
        row.setPadding(dp(SIDE), 0, dp(SIDE), 0);
        for (int i = 0; i < titles.length; i++) {
            int index = i;
            boolean selected = i == active;
            TextView tab = tabButton(titles[i], selected, secondary, () -> onSelect.accept(index));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(40));
            if (secondary && i + 1 < titles.length) params.rightMargin = dp(6);
            row.addView(tab, params);
            if (selected && secondary) scroll.post(() -> scroll.scrollTo(tab.getLeft() - dp(SIDE), 0));
        }
        scroll.addView(row, new HorizontalScrollView.LayoutParams(-2, -1));
        return scroll;
    }

    HorizontalScrollView rail(int side, int bottom, BiConsumer<LinearLayout, Float> fill) {
        return new Rail(side, bottom, fill);
    }

    /** Refit the row to the measured scroll window, including when the containing card is inset. */
    private final class Rail extends HorizontalScrollView {
        final LinearLayout row;
        final BiConsumer<LinearLayout, Float> fill;
        int builtWidth;

        Rail(int side, int bottom, BiConsumer<LinearLayout, Float> fill) {
            super(host);
            this.fill = fill;
            setHorizontalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
            row = IosShelfUi.this.row();
            row.setGravity(Gravity.TOP);
            row.setPadding(dp(side), 0, dp(side), dp(bottom));
            row.setClipToPadding(false);
            row.setClipChildren(false);
            addView(row, new HorizontalScrollView.LayoutParams(-2, -2));
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            if (width > 0 && builtWidth != width) {
                builtWidth = width;
                row.removeAllViews();
                fill.accept(row, width / getResources().getDisplayMetrics().density);
            }
            super.onMeasure(widthSpec, heightSpec);
        }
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
        container.addView(sectionHeading(title, action, top, bottom, lineHeight),
                new LinearLayout.LayoutParams(-1, -2));
    }

    LinearLayout headingLabel(String title, boolean chevron) {
        LinearLayout label = row();
        TextView text = headline(title, 24, Color.WHITE);
        text.setLetterSpacing(.015f);
        text.setSingleLine();
        text.setEllipsize(TextUtils.TruncateAt.END);
        // A weighted wrap_content child preserves the glyph gap and gives up width on narrow screens.
        label.addView(text, new LinearLayout.LayoutParams(-2, -2, 1));
        if (android.os.Build.VERSION.SDK_INT >= 28) text.setAccessibilityHeading(true);
        if (chevron) {
            View arrow = icon("iconDropleft", null, 20, 20, SUBTITLE, null);
            arrow.setScaleX(-1);
            arrow.setTranslationY(dp(2));
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(20), dp(20));
            size.leftMargin = dp(2);
            label.addView(arrow, size);
        }
        return label;
    }

    LinearLayout sectionHeading(String title, Runnable action, int top, int bottom, int lineHeight) {
        return sectionHeading(title, action != null, action, top, bottom, lineHeight);
    }

    LinearLayout sectionHeading(String title, boolean chevron, Runnable action, int top, int bottom, int lineHeight) {
        LinearLayout box = row();
        box.setClipToPadding(false);
        box.setPadding(dp(SIDE), dp(top), dp(SIDE), dp(bottom));
        LinearLayout label = headingLabel(title, chevron);
        label.setMinimumHeight(dp(lineHeight));
        box.addView(label, new LinearLayout.LayoutParams(-2, -2));
        if (action != null) box.setOnClickListener(v -> action.run());
        return box;
    }

    static boolean poster(Catalog.Item item) {
        return "movie".equals(item.type) || "series".equals(item.type) || "episode".equals(item.type)
                || "book".equals(item.type);
    }

    static boolean music(Catalog.Item item) {
        return "artist".equals(item.type) || "album".equals(item.type)
                || "playlist".equals(item.type) || "track".equals(item.type);
    }

    static boolean circular(Catalog.Item item) {
        return "artist".equals(item.type) || ("person".equals(item.type)
                && !item.subtitle.toLowerCase(java.util.Locale.ROOT).contains("режисс"));
    }

    void addProgress(LinearLayout cardView, double fraction) {
        if (fraction <= 0 || fraction >= 1) return;
        FrameLayout progress = progressBar(fraction, 40);
        LinearLayout.LayoutParams progressBox = new LinearLayout.LayoutParams(dp(40), dp(3));
        progressBox.gravity = Gravity.CENTER_HORIZONTAL;
        progressBox.topMargin = dp(4);
        progress.setContentDescription("Прогресс " + Math.round(100 * fraction) + "%");
        cardView.addView(progress, progressBox);
    }

    FrameLayout progressBar(double fraction, float widthDp) {
        FrameLayout progress = new FrameLayout(host);
        progress.setBackground(capsule(0x26ffffff, 4));
        View played = new View(host);
        played.setBackground(capsule(0xffd88dfc, 4));
        progress.addView(played, new FrameLayout.LayoutParams(dp((float) (widthDp * fraction)), -1));
        return progress;
    }

    static float collectionBookSlot(float viewport, java.util.List<Catalog.Item> items) {
        float normal = IosContentLayout.collectionCard(viewport);
        int whole = Math.max(1, Math.round((viewport - SIDE - IosContentLayout.PEEK) / (normal + GUTTER)));
        float weights = whole;
        for (int i = 0; i < Math.min(items.size(), whole); i++)
            if ("audiobook".equals(items.get(i).type)) weights += .5f;
        return normal * whole / weights;
    }

    View artwork(Catalog.Item item, int width, int height) {
        if (!"book".equals(item.type)) return image(item, circular(item) ? width : music(item) ? 12 : 8);
        return new BookFigure(host, image(item, 0));
    }

    View image(Catalog.Item item, float radius) {
        return item.image.startsWith("asset:") && !BookEditionArt.published(item.url)
                ? host.exactArtwork(item.image.substring("asset:".length()), radius)
                : host.art(item, radius);
    }
}
