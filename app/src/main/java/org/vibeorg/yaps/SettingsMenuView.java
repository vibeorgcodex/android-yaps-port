package org.vibeorg.yaps;

import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Profile settings entry. Insets are provided by MainActivity's screen container. */
final class SettingsMenuView {
    static View create(MainActivity host, Runnable back, Runnable openDev, Runnable openCatalogSettings) {
        IosShelfUi ui = new IosShelfUi(host);
        LinearLayout page = ui.column();
        page.setTag("Настройки");
        page.setBackgroundColor(Color.BLACK);
        FrameLayout nav = new FrameLayout(host);
        page.addView(nav, new LinearLayout.LayoutParams(-1, ui.dp(56)));

        TextView title = ui.headline("Настройки", 20, Color.WHITE);
        nav.addView(title, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        FrameLayout backButton = ui.icon("iconChevronRight", "Назад", 40, 24, Color.WHITE, back);
        backButton.getChildAt(0).setRotation(180);
        backButton.setBackground(ui.glass());
        FrameLayout.LayoutParams frame = new FrameLayout.LayoutParams(ui.dp(40), ui.dp(40),
                Gravity.START | Gravity.CENTER_VERTICAL);
        frame.leftMargin = ui.dp(16);
        nav.addView(backButton, frame);

        ScrollView scroll = new ScrollView(host);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout content = ui.column();
        scroll.addView(content);
        content.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(24));
        LinearLayout island = ui.column();
        island.setBackground(ui.capsule(0xff1a1a1a, 16));
        content.addView(island);
        row(host, ui, island, "Девменю", openDev);
        View line = new View(host);
        line.setBackgroundColor(IosShelfUi.DIVIDER);
        LinearLayout.LayoutParams divider = new LinearLayout.LayoutParams(-1, Math.max(1, ui.dp(.5f)));
        divider.leftMargin = ui.dp(16);
        island.addView(line, divider);
        row(host, ui, island, "Онлайн-каталоги", openCatalogSettings);
        return page;
    }

    private static void row(MainActivity host, IosShelfUi ui, LinearLayout island, String label,
                            Runnable action) {
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(52));
        row.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        row.addView(ui.text(label, 16, Color.WHITE, false), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(ui.icon("iconChevronRight", null, 16, 16, 0x66ffffff, null));
        row.setContentDescription(label);
        row.setFocusable(true);
        row.setOnClickListener(v -> action.run());
        island.addView(row);
    }

    private SettingsMenuView() {}
}
