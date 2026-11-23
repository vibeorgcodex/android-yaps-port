package org.vibeorg.yaps;

import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Shared entity and reader overflow, sized like the iOS ActionSheetOverlay. */
final class ActionSheet {
    static final class Entry {
        final String icon;
        final String title;
        final Runnable action;
        final int tint;

        Entry(String icon, String title, Runnable action) { this(icon, title, Color.WHITE, action); }

        Entry(String icon, String title, int tint, Runnable action) {
            this.icon = icon;
            this.title = title;
            this.tint = tint;
            this.action = action;
        }
    }

    private final MainActivity host;
    private final IosShelfUi ui;
    private final Dialog dialog;
    private final FrameLayout root;
    private final View shade;
    private final FrameLayout panel;
    private final LinearLayout body;
    private final ImageView material;
    private boolean closing;

    ActionSheet(MainActivity host) {
        this.host = host;
        ui = new IosShelfUi(host);
        dialog = new Dialog(host, android.R.style.Theme_Material_NoActionBar) {
            @Override public void cancel() { close(null); }
        };
        root = new FrameLayout(host);
        shade = new View(host);
        shade.setBackgroundColor(0x99000000);
        shade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        shade.setOnClickListener(v -> close(null));
        root.addView(shade, new FrameLayout.LayoutParams(-1, -1));

        panel = new FrameLayout(host);
        panel.setClickable(true);
        panel.setBackgroundColor(0xff242424);
        panel.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                int radius = ui.dp(30);
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight() + radius, radius);
            }
        });
        panel.setClipToOutline(true);
        root.addView(panel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        material = new ImageView(host);
        material.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        material.setScaleType(ImageView.ScaleType.FIT_XY);
        panel.addView(material, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout layout = ui.column();
        panel.addView(layout, new FrameLayout.LayoutParams(-1, -2));
        FrameLayout handle = new FrameLayout(host);
        layout.addView(handle, new LinearLayout.LayoutParams(-1, ui.dp(56)));
        View grip = new View(host);
        grip.setBackground(ui.capsule(0x40ffffff, 3));
        FrameLayout.LayoutParams gripBox = new FrameLayout.LayoutParams(ui.dp(36), ui.dp(3), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        gripBox.topMargin = ui.dp(6);
        handle.addView(grip, gripBox);
        handle.setOnTouchListener(new View.OnTouchListener() {
            float start;
            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: start = event.getRawY(); return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!closing) {
                            float shift = Math.max(0, event.getRawY() - start);
                            panel.setTranslationY(shift);
                            shade.setAlpha(Math.max(0, 1 - shift / Math.max(1, panel.getHeight())));
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (panel.getTranslationY() > Math.min(ui.dp(80), panel.getHeight() / 4f)) {
                            close(null);
                            return true;
                        }
                        view.performClick();
                        // fall through
                    case MotionEvent.ACTION_CANCEL:
                        panel.animate().translationY(0).setDuration(180).start();
                        shade.animate().alpha(1).setDuration(180).start();
                        return true;
                    default: return false;
                }
            }
        });
        FrameLayout closeButton = ui.icon("iconCross", "Закрыть", 32, 18, Color.WHITE, () -> close(null));
        closeButton.setBackground(ui.capsule(0x25ffffff, 16));
        FrameLayout.LayoutParams closeBox = new FrameLayout.LayoutParams(ui.dp(32), ui.dp(32), Gravity.TOP | Gravity.RIGHT);
        closeBox.setMargins(0, ui.dp(14), ui.dp(14), 0);
        handle.addView(closeButton, closeBox);
        ScrollView scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        layout.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        body = ui.column();
        body.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(24));
        scroll.addView(body);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            root.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), 0);
            body.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(24) + insets.getSystemWindowInsetBottom());
            return insets;
        });
        root.addOnLayoutChangeListener((v,l,t,r,b,oldL,oldT,oldR,oldB) -> {
            int width = Math.min(ui.dp(600), r - l - root.getPaddingLeft() - root.getPaddingRight());
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) panel.getLayoutParams();
            if (width > 0 && params.width != width) { params.width = width; panel.setLayoutParams(params); }
        });
    }

    ActionSheet entity(Catalog.Item item) {
        LinearLayout row = ui.row();
        row.addView(host.art(item, "artist".equals(item.type) ? 26 : 6), new LinearLayout.LayoutParams(ui.dp(52), ui.dp(52)));
        LinearLayout labels = ui.column();
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(0, -2, 1);
        box.leftMargin = ui.dp(12);
        row.addView(labels, box);
        TextView title = ui.text(item.title, 16, Color.WHITE, true);
        ui.lines(title, 1);
        labels.addView(title);
        if (!item.subtitle.isEmpty()) {
            TextView subtitle = ui.text(item.subtitle, 16, IosShelfUi.SUBTITLE, false);
            ui.lines(subtitle, 1);
            labels.addView(subtitle);
        }
        body.addView(row);
        return this;
    }

    ActionSheet wave(Catalog.Item item, Runnable play) {
        FrameLayout button = new FrameLayout(host);
        button.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xff7641c1, 0xffab4887, 0xff7553b1}));
        button.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline out) {
                out.setRoundRect(0, 0, v.getWidth(), v.getHeight(), ui.dp(36));
            }
        });
        button.setClipToOutline(true);
        ImageView texture = new ImageView(host);
        IosAssets.apply(texture, "vibeStationPopIndigo");
        texture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        texture.setAlpha(.70f);
        button.addView(texture, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout row = ui.row();
        row.setPadding(ui.dp(24), 0, ui.dp(16), 0);
        row.addView(ui.icon("iconPlay", null, 36, 36, Color.WHITE, null));
        LinearLayout labels = ui.column();
        labels.setPadding(ui.dp(8), 0, 0, 0);
        labels.addView(ui.text("Моя волна на основе", 13, 0xd9ffffff, false));
        TextView title = ui.headline(item.title, 20, Color.WHITE);
        ui.lines(title,1);
        labels.addView(title);
        row.addView(labels);
        button.addView(row, new FrameLayout.LayoutParams(-1, -1));
        button.setContentDescription("Моя волна на основе " + item.title);
        button.setOnClickListener(v -> close(play));
        addBlock(button, 72, 16);
        return this;
    }

    ActionSheet group(Entry... entries) {
        LinearLayout island = ui.column();
        island.setBackground(ui.capsule(0x14ffffff, 16));
        island.setClipToOutline(true);
        island.setPadding(0, ui.dp(4), 0, ui.dp(4));
        for (Entry entry : entries) {
            if (entry == null) continue;
            if (island.getChildCount() > 0) {
                View preceding = island.getChildAt(island.getChildCount() - 1);
                ColorDrawable separator = new ColorDrawable(IosShelfUi.DIVIDER);
                preceding.getOverlay().add(separator);
                preceding.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) ->
                        separator.setBounds(ui.dp(16), b - t - Math.max(1, ui.dp(.5f)), r - l, b - t));
            }
            LinearLayout row = ui.row();
            row.setPadding(ui.dp(16), 0, ui.dp(16), 0);
            row.addView(ui.icon(entry.icon, null, 24, 24, entry.tint, null));
            TextView title = ui.text(entry.title, 16, Color.WHITE, false);
            ui.lines(title, 1);
            title.setPadding(ui.dp(12), 0, 0, 0);
            row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            row.setContentDescription(entry.title);
            row.setFocusable(true);
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22ffffff), null, new ColorDrawable(Color.WHITE)));
            row.setOnClickListener(v -> close(entry.action));
            island.addView(row, new LinearLayout.LayoutParams(-1, ui.dp(48)));
        }
        if (island.getChildCount() > 0) addBlock(island, -2, 8);
        return this;
    }

    private void addBlock(View view, int height, int gap) {
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(-1, height < 0 ? height : ui.dp(height));
        if (body.getChildCount() > 0) box.topMargin = ui.dp(gap);
        body.addView(view, box);
    }

    void show() { show(host.getWindow()); }

    void show(Window source) {
        if (host.isFinishing() || host.isDestroyed()) return;
        dialog.setContentView(root);
        Window window = dialog.getWindow();
        window.setWindowAnimations(0);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        if (android.os.Build.VERSION.SDK_INT >= 29) window.setNavigationBarContrastEnforced(false);
        window.setLayout(-1, -1);
        boolean animate = ValueAnimator.areAnimatorsEnabled();
        if (animate) { panel.setAlpha(0); shade.setAlpha(0); }
        dialog.show();
        root.requestApplyInsets();
        panel.post(() -> {
            if (!dialog.isShowing() || closing) return;
            captureBackdrop(source, panel, material, .21f);
            if (animate) {
                panel.setTranslationY(panel.getHeight());
                panel.setAlpha(1);
                panel.animate().translationY(0).setDuration(350).start();
                shade.animate().alpha(1).setDuration(350).start();
            }
        });
    }

    static void captureBackdrop(Window window, View region, ImageView image, float opacity) {
        if (window == null || !window.getDecorView().isAttachedToWindow() || !region.isAttachedToWindow()) return;
        int[] screen = new int[2], origin = new int[2];
        region.getLocationOnScreen(screen);
        window.getDecorView().getLocationOnScreen(origin);
        int x = screen[0] - origin[0], y = screen[1] - origin[1];
        Rect area = new Rect(x, y, x + region.getWidth(), y + region.getHeight());
        if (!area.intersect(0, 0, window.getDecorView().getWidth(), window.getDecorView().getHeight())) return;
        int scale = Math.max(4, Math.round(5 * region.getResources().getDisplayMetrics().density));
        Bitmap sample = Bitmap.createBitmap(Math.max(1, area.width()/scale), Math.max(1, area.height()/scale), Bitmap.Config.ARGB_8888);
        try {
            PixelCopy.request(window, area, sample, result -> {
                if (result != PixelCopy.SUCCESS || !image.isAttachedToWindow()) {
                    sample.recycle();
                    return;
                }
                SampledBackdrop.blur(sample, 4);
                image.setImageBitmap(sample);
                image.setAlpha(opacity);
            }, region.getHandler());
        } catch (IllegalArgumentException ignored) {
            sample.recycle();
            // A detached player surface can disappear between a tap and the first sheet frame.
        }
    }

    private void close(Runnable action) {
        if (closing) return;
        closing = true;
        Runnable done = () -> {
            dialog.dismiss();
            if (action != null && !host.isFinishing() && !host.isDestroyed()) action.run();
        };
        if (!ValueAnimator.areAnimatorsEnabled() || !panel.isLaidOut()) { done.run(); return; }
        shade.animate().alpha(0).setDuration(300).start();
        panel.animate().translationY(panel.getHeight()).setDuration(300).withEndAction(done).start();
    }
}
