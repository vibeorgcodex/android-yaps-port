package org.vibeorg.yaps;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.text.method.LinkMovementMethod;
import android.text.util.Linkify;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Profile settings entry. Insets are provided by MainActivity's screen container. */
final class SettingsMenuView {
    static View create(MainActivity host, Runnable back, Runnable openDev, Runnable openCatalogSettings) {
        IosShelfUi ui = new IosShelfUi(host);
        LinearLayout island = island(ui);
        ui.menuRow(island, null, "Девменю", "", openDev);
        ui.divider(island, 16, 0);
        ui.menuRow(island, null, "Онлайн-каталоги", "", openCatalogSettings);
        ui.divider(island, 16, 0);
        ui.menuRow(island, null, "Импорт из Кинопоиска", "", host::chooseKinopoiskFile);
        ui.divider(island, 16, 0);
        ui.menuRow(island, null, "Оценки из публичного профиля", "", () -> host.chooseKinopoiskProfile(openCatalogSettings));
        ui.divider(island, 16, 0);
        ui.menuRow(island, null, "Оценки Кинопоиска", "", host::showKinopoiskRatings);
        ui.divider(island, 16, 0);
        ui.menuRow(island, null, "О приложении", "", () -> showAbout(host, back));
        return page(host, ui, "Настройки", back, island);
    }

    static void showAbout(MainActivity host, Runnable back) {
        IosShelfUi ui = new IosShelfUi(host);
        LinearLayout island = island(ui);
        try {
            String version = host.getPackageManager().getPackageInfo(host.getPackageName(), 0).versionName;
            ui.menuRow(island, null, "Версия", version, null);
            ui.divider(island, 16, 0);
        } catch (PackageManager.NameNotFoundException ignored) {
            // The title and local media credits are still available without package metadata.
        }
        ui.menuRow(island, null, "Источники медиа", "", () -> showCredits(host, back));
        host.push(page(host, ui, "О приложении", back, island));
    }

    private static void showCredits(MainActivity host, Runnable back) {
        IosShelfUi ui = new IosShelfUi(host);
        LinearLayout content = ui.column();
        StringBuilder credits = new StringBuilder();
        try (BufferedReader input = new BufferedReader(new InputStreamReader(
                host.getAssets().open("media/open/credits.txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = input.readLine()) != null) credits.append(line).append('\n');
        } catch (IOException e) {
            Toast.makeText(host, "Не удалось открыть источники", Toast.LENGTH_SHORT).show();
            return;
        }
        String body = credits.toString().trim();
        LinearLayout actions = island(ui);
        ui.menuRow(actions, null, "Скопировать источники", "", () -> {
            ClipboardManager clipboard = host.getSystemService(ClipboardManager.class);
            if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("Источники медиа", body));
        });
        content.addView(actions);
        TextView text = ui.text("", 15, Color.WHITE, false);
        text.setPadding(0, ui.dp(16), 0, 0);
        text.setAutoLinkMask(Linkify.WEB_URLS);
        text.setText(body);
        text.setLinkTextColor(0xffdab0ff);
        text.setMovementMethod(LinkMovementMethod.getInstance());
        content.addView(text);
        host.push(page(host, ui, "Источники медиа", back, content));
    }

    private static LinearLayout island(IosShelfUi ui) {
        LinearLayout island = ui.column();
        island.setBackground(ui.capsule(0xff1a1a1a, 16));
        return island;
    }

    private static View page(MainActivity host, IosShelfUi ui, String name, Runnable back, View body) {
        FrameLayout page = new FrameLayout(host);
        page.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        page.setTag(name);
        page.setId(R.id.settings_page);
        page.setBackgroundColor(Color.BLACK);
        FrameLayout nav = new FrameLayout(host);
        nav.addView(ui.headline(name, 20, Color.WHITE),
                new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        FrameLayout.LayoutParams frame = new FrameLayout.LayoutParams(ui.dp(40), ui.dp(40),
                Gravity.START | Gravity.CENTER_VERTICAL);
        frame.leftMargin = ui.dp(16);
        nav.addView(ui.backButton(back), frame);
        ScrollView scroll = new ScrollView(host);
        scroll.setClipToPadding(false);
        BackdropSource surface = new BackdropSource(host);
        surface.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        page.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        surface.bindGlassIn(nav);
        ChromeFade.header(page, scroll, ui.dp(56));
        page.addView(nav, new FrameLayout.LayoutParams(-1, ui.dp(56), Gravity.TOP));
        LinearLayout content = ui.column();
        scroll.addView(content);
        content.setPadding(ui.dp(16), ui.dp(56 + 12), ui.dp(16), host.chromeClearance() + ui.dp(16));
        content.addView(body);
        return page;
    }

    private SettingsMenuView() {}
}
