package org.vibeorg.yaps;

import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** A preview of the entity being shared, followed by an explicit channel choice. */
final class ShareCardDialog {
    static void show(MainActivity host, Catalog.Item item, Window source) {
        IosShelfUi ui = new IosShelfUi(host);
        Dialog dialog = new Dialog(host, android.R.style.Theme_Material_NoActionBar);
        FrameLayout root = new FrameLayout(host);
        root.setBackgroundColor(0x99000000);
        ImageView backdrop = new ImageView(host);
        backdrop.setScaleType(ImageView.ScaleType.FIT_XY);
        backdrop.setAlpha(0f);
        backdrop.setForeground(new ColorDrawable(0x99000000));
        backdrop.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
        root.setOnClickListener(v -> dialog.dismiss());
        LinearLayout stack = ui.column();
        stack.setGravity(Gravity.CENTER);
        ScrollView scroll = new ScrollView(host);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(stack);
        FrameLayout.LayoutParams viewport = new FrameLayout.LayoutParams(-1, -1);
        viewport.setMargins(0, ui.dp(48), 0, ui.dp(161));
        root.addView(scroll, viewport);
        stack.setOnClickListener(v -> dialog.dismiss());
        LinearLayout card = ui.column();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setClipToOutline(true);
        card.setBackground(ui.capsule(0xff29282d, 18));
        card.setPadding(ui.dp(12), ui.dp(24), ui.dp(12), ui.dp(12));
        stack.addView(card, new LinearLayout.LayoutParams(ui.dp(254), -2));
        ImageView logo = new ImageView(host);
        IosAssets.apply(logo, "logoYandexPlus");
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        card.addView(logo, new LinearLayout.LayoutParams(-1, ui.dp(20)));
        boolean poster = IosShelfUi.poster(item);
        boolean book = "book".equals(item.type);
        View artwork = ui.artwork(item, 230, 230);
        int w = poster ? (book ? 153 : 180) : 230;
        int h = poster && !book ? 270 : 230;
        LinearLayout.LayoutParams artBox = new LinearLayout.LayoutParams(ui.dp(w), ui.dp(h));
        artBox.topMargin = ui.dp(24);
        card.addView(artwork, artBox);
        TextView name = ui.headline(item.title, 22, Color.WHITE);
        int alignment = poster ? Gravity.CENTER_HORIZONTAL : Gravity.START;
        name.setGravity(alignment | Gravity.CENTER_VERTICAL);
        name.setPadding(0, ui.dp(8), 0, 0);
        ui.lines(name, poster || "album".equals(item.type) ? 3 : 1);
        card.addView(name, new LinearLayout.LayoutParams(-1, -2));
        if (!item.subtitle.isEmpty()) {
            TextView meta = ui.text(item.subtitle, 16, poster ? 0xb3ffffff : Color.WHITE, false);
            meta.setGravity(alignment | Gravity.CENTER_VERTICAL);
            ui.lines(meta, 1);
            LinearLayout.LayoutParams metaBox = new LinearLayout.LayoutParams(-1, ui.dp(40));
            metaBox.topMargin = ui.dp(4);
            card.addView(meta, metaBox);
        }
        card.setOnTouchListener(new View.OnTouchListener() {
            float startX, startY;
            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = event.getRawX(); startY = event.getRawY();
                        view.getParent().requestDisallowInterceptTouchEvent(scroll.getChildAt(0).getHeight() <= scroll.getHeight());
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        view.setTranslationX(event.getRawX() - startX);
                        view.setTranslationY(event.getRawY() - startY);
                        view.setRotation(view.getTranslationX() * .08f);
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (Math.hypot(view.getTranslationX(), view.getTranslationY()) > ui.dp(120)) {
                            dialog.dismiss();
                            return true;
                        }
                        view.performClick();
                        // fall through
                    case MotionEvent.ACTION_CANCEL:
                        view.animate().translationX(0).translationY(0).rotation(0).setDuration(230).start();
                        return true;
                    default: return false;
                }
            }
        });

        FrameLayout close = ui.icon("iconCross", "Закрыть", 32, 18, Color.WHITE, dialog::dismiss);
        close.setBackground(ui.capsule(0x33ffffff, 16));
        FrameLayout.LayoutParams closeBox = new FrameLayout.LayoutParams(ui.dp(32), ui.dp(32), Gravity.TOP | Gravity.RIGHT);
        closeBox.setMargins(0, ui.dp(16), ui.dp(16), 0);
        root.addView(close, closeBox);
        LinearLayout bottomBlock = ui.column();
        bottomBlock.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView shareLabel = ui.text("Поделиться с друзьями", 16, Color.WHITE, false);
        bottomBlock.addView(shareLabel);
        LinearLayout channels = ui.row();
        channels.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams bottom = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        bottom.bottomMargin = ui.dp(32);
        root.addView(bottomBlock, bottom);
        LinearLayout.LayoutParams channelRow = new LinearLayout.LayoutParams(-1, -2);
        channelRow.topMargin = ui.dp(24);
        bottomBlock.addView(channels, channelRow);
        String[] titles = {"Telegram","WhatsApp","Ссылка","Ещё"};
        String[] icons = {"iconTelegram","iconWhatsapp","iconCopyLink","iconMore"};
        String text = item.title + (item.subtitle.isEmpty() ? "" : " · " + item.subtitle)
                + (item.url.isEmpty() ? "" : "\n" + item.url);
        for (int i = 0; i < titles.length; i++) {
            int channel = i;
            LinearLayout choice = ui.column();
            choice.setGravity(Gravity.CENTER);
            choice.setContentDescription(titles[i]);
            FrameLayout glyph = ui.icon(icons[i], null, 48, 24, Color.WHITE, null);
            glyph.setBackground(ui.capsule(0x33ffffff, 24));
            choice.addView(glyph);
            TextView caption = ui.text(titles[i], 13, 0xccffffff, false);
            caption.setPadding(0, ui.dp(6), 0, 0);
            choice.addView(caption);
            LinearLayout.LayoutParams channelBox = new LinearLayout.LayoutParams(ui.dp(64), -2);
            if (i > 0) channelBox.leftMargin = ui.dp(16);
            channels.addView(choice, channelBox);
            choice.setOnClickListener(v -> {
                if (channel == 2) {
                    ClipboardManager clipboard = host.getSystemService(ClipboardManager.class);
                    clipboard.setPrimaryClip(ClipData.newPlainText(item.title, item.url.isEmpty() ? text : item.url));
                    Toast.makeText(host,item.url.isEmpty() ? "Название скопировано" : "Ссылка скопирована",Toast.LENGTH_SHORT).show();
                    dialog.dismiss();
                    return;
                }
                Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
                if (channel < 2) send.setPackage(channel == 0 ? "org.telegram.messenger" : "com.whatsapp");
                try { host.startActivity(channel == 3 ? Intent.createChooser(send,"Поделиться") : send); }
                catch (ActivityNotFoundException e) {
                    send.setPackage(null);
                    host.startActivity(Intent.createChooser(send,"Поделиться"));
                }
            });
        }
        dialog.setContentView(root);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        if (android.os.Build.VERSION.SDK_INT >= 29) window.setNavigationBarContrastEnforced(false);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = insets.getSystemWindowInsetTop(), lower = insets.getSystemWindowInsetBottom();
            closeBox.topMargin = top + ui.dp(16);
            close.setLayoutParams(closeBox);
            bottom.bottomMargin = lower + ui.dp(32);
            bottomBlock.setLayoutParams(bottom);
            viewport.topMargin = top + ui.dp(48);
            viewport.bottomMargin = lower + ui.dp(161);
            scroll.setLayoutParams(viewport);
            return insets;
        });
        window.setLayout(-1, -1);
        dialog.show();
        root.requestApplyInsets();
        root.post(() -> ActionSheet.captureBackdrop(source, root, backdrop, 1f));
    }
    private ShareCardDialog() {}
}
