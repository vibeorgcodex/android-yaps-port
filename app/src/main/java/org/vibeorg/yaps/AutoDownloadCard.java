package org.vibeorg.yaps;

import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

final class AutoDownloadCard extends FrameLayout {
    // The dismissal lasts for this process and only applies to the current profile.
    private static final Set<SharedPreferences> dismissed =
            Collections.newSetFromMap(new WeakHashMap<>());
    private final MainActivity host;
    private final IosShelfUi ui;
    private final Runnable onDismiss;
    private Boolean displayed;

    static boolean dismissed(SharedPreferences settings) { return dismissed.contains(settings); }

    static void addTo(LinearLayout section, MainActivity host, Runnable dismiss) {
        AutoDownloadCard card = new AutoDownloadCard(host, dismiss);
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(-1, -2);
        box.setMargins(host.dp(16), host.dp(8), host.dp(16), dismiss == null ? host.dp(16) : 0);
        section.addView(card, box);
    }

    private AutoDownloadCard(MainActivity host, Runnable dismiss) {
        super(host);
        this.host = host;
        this.ui = new IosShelfUi(host);
        this.onDismiss = dismiss;
        setTag("smart-downloads");
        setClipToOutline(true);
        render();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        render();
    }

    private void render() {
        boolean smart = host.smartDownloadsEnabled();
        if (displayed != null && displayed == smart) return;
        displayed = smart;
        removeAllViews();
        GradientDrawable surface = ui.capsule(0x14ffffff, 18);
        surface.setStroke(Math.max(1, ui.dp(.67f)), 0x14ffffff);
        setBackground(surface);
        if (smart) {
            View glow = new View(host);
            GradientDrawable glowShader = new GradientDrawable();
            glowShader.setShape(GradientDrawable.OVAL);
            glowShader.setGradientType(GradientDrawable.RADIAL_GRADIENT);
            glowShader.setGradientRadius(ui.dp(44));
            glowShader.setColors(new int[]{0x55a332ff, 0x00a332ff});
            glow.setBackground(glowShader);
            addView(glow, new FrameLayout.LayoutParams(ui.dp(88), ui.dp(88), Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        }
        LinearLayout labels = ui.column();
        labels.setGravity(Gravity.CENTER);
        labels.setPadding(ui.dp(24), ui.dp(24), ui.dp(24), ui.dp(24));
        labels.addView(ui.icon("iconDownload", null, 24, 24,
                smart ? 0xffa332ff : 0x4dffffff, null));
        TextView title = ui.headline(smart ? "Автоскачивание включено" : "Автоскачивание выключено",
                28, Color.WHITE);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, ui.dp(12), 0, ui.dp(8));
        labels.addView(title);
        TextView hint = ui.text("Можно слушать Мою волну и любимые треки без сети",
                15, IosShelfUi.SUBTITLE, false);
        hint.setGravity(Gravity.CENTER);
        labels.addView(hint);
        TextView action = ui.text(smart ? "Настроить" : "Включить", 15, Color.BLACK, true);
        action.setTag("smart-downloads-toggle");
        action.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        action.setGravity(Gravity.CENTER);
        action.setBackground(ui.capsule(Color.WHITE, 24));
        action.setOnClickListener(v -> {
            host.setSmartDownloads(!smart);
            render();
            setAlpha(.72f);
            animate().alpha(1f).setDuration(300).start();
        });
        LinearLayout.LayoutParams actionBox = new LinearLayout.LayoutParams(-2, ui.dp(40));
        actionBox.topMargin = ui.dp(12);
        labels.addView(action, actionBox);
        addView(labels, new FrameLayout.LayoutParams(-1, -2));
        if (onDismiss != null) {
            FrameLayout.LayoutParams close = new FrameLayout.LayoutParams(ui.dp(40), ui.dp(40), Gravity.TOP | Gravity.RIGHT);
            View button = ui.icon("iconCross", "Закрыть", 40, 16, IosShelfUi.SUBTITLE, () -> {
                dismissed.add(host.sessionPreferences("interface"));
                animate().alpha(0).setDuration(300).withEndAction(onDismiss).start();
            });
            button.setTag("smart-downloads-dismiss");
            addView(button, close);
        }
    }
}
