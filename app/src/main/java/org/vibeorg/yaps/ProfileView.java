package org.vibeorg.yaps;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Profile hero, widgets, and islands from ProfileScreen.swift. */
final class ProfileView extends FrameLayout {
    private final MainActivity host;
    private final IosShelfUi ui;
    private final LinearLayout page;
    private final FrameLayout close;
    private final FrameLayout search;
    private final ChromeFade header;
    private final BackdropSource background;
    private final ImageView glow;
    private final ScrollView scroll;

    static View create(MainActivity host, Runnable back, Runnable settings) {
        return new ProfileView(host, back, settings);
    }

    private ProfileView(MainActivity host, Runnable back, Runnable settings) {
        super(host);
        this.host = host;
        ui = new IosShelfUi(host);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setTag("Профиль");
        setBackgroundColor(Color.BLACK);

        scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        addView(scroll, new LayoutParams(-1, -1));
        FrameLayout content = new FrameLayout(host);
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));

        background = new BackdropSource(host);
        glow = new ImageView(host);
        glow.setImageResource(R.drawable.profile_glow);
        glow.setScaleType(ImageView.ScaleType.FIT_XY);
        glow.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        background.addView(glow, new LayoutParams(host.dp(580), host.dp(685), Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        content.addView(background, new LayoutParams(-1, host.dp(600)));
        page = ui.column();
        content.addView(page, new LayoutParams(-1, -2));
        page.addView(hero(), new LinearLayout.LayoutParams(-1, host.dp(183)));
        widgets(page);
        if (!host.isDemoMode()) addIsland(page, new String[]{"iconSettings"}, new String[]{"Дебаг меню"}, new String[]{""},
                new Runnable[]{host::showDeveloperMenu});
        addIsland(page, new String[]{"iconSubscriptions", "iconTvKinopoisk"},
                new String[]{"Подписка", "Смотрите и слушайте на ТВ"},
                new String[]{(host.isDemoMode() || host.usesPersonalCatalog()) ? "" : "Активна до 29 декабря 2026", ""}, new Runnable[]{null, null});
        addIsland(page, new String[]{"iconSettings", "iconComment", "iconInfo", "iconExit"},
                new String[]{"Настройки", "Чат с поддержкой", "О приложении", "Выйти"},
                new String[]{"", "", "", ""}, new Runnable[]{settings, null, () -> SettingsMenuView.showAbout(host, back), null});

        header = ChromeFade.header(this, scroll, host.dp(40));
        close = ui.backButton(back);
        LayoutParams backParams = new LayoutParams(host.dp(40), host.dp(40), Gravity.START | Gravity.TOP);
        backParams.leftMargin = host.dp(16);
        addView(close, backParams);
        search = ui.icon("iconSearch", "Поиск", 40, 24, Color.WHITE, host::showChromeSearch);
        search.setId(R.id.profile_search_button);
        search.setBackground(ui.glass());
        LayoutParams searchParams = new LayoutParams(host.dp(40), host.dp(40), Gravity.END | Gravity.TOP);
        searchParams.rightMargin = host.dp(16);
        addView(search, searchParams);
        setTopInset(host.entitySafeTop());
    }

    void setTopInset(int inset) {
        page.setPadding(host.dp(16), inset, host.dp(16), host.dp(24) + host.bottomSafeInset());
        glow.setTranslationY(inset - host.dp(54 + 176));
        LayoutParams params = (LayoutParams) close.getLayoutParams();
        if (params.topMargin != inset) {
            params.topMargin = inset;
            close.setLayoutParams(params);
            LayoutParams searchParams = (LayoutParams) search.getLayoutParams();
            searchParams.topMargin = inset;
            search.setLayoutParams(searchParams);
        }
        header.height(inset + host.dp(40));
    }

    private View hero() {
        FrameLayout hero = new FrameLayout(host);
        place(hero, icon("profileAvatarRing"), 115.741f, 115.741f, 0, 10.63f);
        place(hero, host.profileAvatar(46), 90.67f, 90.67f, 0, 23.165f);
        FrameLayout edit = new FrameLayout(host);
        edit.addView(icon("profilePencilCircle"), new LayoutParams(-1, -1));
        ImageView pencil = icon("iconPencil");
        pencil.setColorFilter(0x66ffffff, android.graphics.PorterDuff.Mode.SRC_IN);
        edit.addView(pencil, new LayoutParams(host.dp(16), host.dp(16), Gravity.CENTER));
        edit.setContentDescription("Изменить профиль");
        edit.setOnClickListener(view -> view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK));
        place(hero, edit, 30.35f, 30.35f, 39.09f, 87.41f);

        FrameLayout points = new FrameLayout(host);
        points.setClipChildren(false);
        hero.setClipChildren(false);
        ImageView bubble = new ImageView(host);
        bubble.setImageResource(R.drawable.profile_points);
        bubble.setScaleType(ImageView.ScaleType.FIT_XY);
        bubble.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        points.addView(bubble, new LayoutParams(host.dp(81), host.dp(80), Gravity.CENTER));
        LinearLayout balance = new LinearLayout(host);
        balance.setGravity(Gravity.CENTER);
        balance.addView(text((host.isDemoMode() || host.usesPersonalCatalog()) ? "0" : "617", 17.43f, Color.WHITE, true));
        ImageView pointsIcon = icon("iconPlusPoints");
        pointsIcon.setColorFilter(Color.WHITE);
        LinearLayout.LayoutParams pointsIconFrame = new LinearLayout.LayoutParams(host.dp(13), host.dp(13));
        pointsIconFrame.leftMargin = host.dp(3);
        balance.addView(pointsIcon, pointsIconFrame);
        points.addView(balance, new LayoutParams(-1, -1));
        place(hero, points, 61, 59.948f, -95, 36.46f);
        TextView pointsLabel = text("Баллы", 11, 0x66ffffff, false);
        pointsLabel.setGravity(Gravity.CENTER);
        place(hero, pointsLabel, 62, 14, -96, 100);
        TextView name = text(host.usesPersonalCatalog() ? host.personalName() : host.isDemoMode() ? "Пользователь" : "Джет Ли Виноградов", 24, Color.WHITE, true);
        name.setGravity(Gravity.CENTER);
        place(hero, name, 290, 29, 0, 142);
        return hero;
    }

    private void widgets(LinearLayout page) {
        FrameLayout family = widgetFrame();
        page.addView(family, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout familyLabel = ui.column();
        familyLabel.addView(text("Семейная группа", 13, Color.WHITE, false));
        familyLabel.addView(widgetSubtitle("Пригласите близких, это бесплатно"));
        LayoutParams label = new LayoutParams(-2, -2);
        label.leftMargin = label.topMargin = host.dp(12);
        family.addView(familyLabel, label);
        View add = widgetButton("Добавить");
        family.addView(add, new LayoutParams(-2, host.dp(32)));
        FrameLayout avatars = new FrameLayout(host);
        avatars.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        family.addView(avatars, new LayoutParams(1, 1));
        for (int i = 0; i < 3; i++) addAvatarPlaceholder(avatars);
        family.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int width = right - left;
            if (width == oldRight - oldLeft) return;
            int pad = host.dp(12), gap = host.dp(8);
            int height = Math.round(width * 167f / 343f);
            int columns = width - 2 * pad - gap;
            int textWidth = Math.round(columns * .6f);
            setHeight(family, height);
            LayoutParams copy = (LayoutParams) familyLabel.getLayoutParams();
            copy.width = textWidth;
            familyLabel.setLayoutParams(copy);
            layoutAt(add, -2, host.dp(32), pad, height / 2);
            float scale = (columns - textWidth) / 124.4f;
            layoutAt(avatars, columns - textWidth, Math.round(143 * scale), pad + textWidth + gap, pad);
            float[] xs = {31.2f, -1, 63.2f};
            float[] ys = {10.3f, 70.5f, 70.5f};
            int size = Math.round(60.2f * scale);
            for (int i = 0; i < 3; i++) {
                layoutAt(avatars.getChildAt(i), size, size, Math.round(xs[i] * scale), Math.round(ys[i] * scale));
            }
        });
        LinearLayout pair = new LinearLayout(host);
        LinearLayout.LayoutParams pairSlot = new LinearLayout.LayoutParams(-1, host.dp(170));
        pairSlot.topMargin = host.dp(8);
        page.addView(pair, pairSlot);
        pair.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int half = Math.max(host.dp(154), (right - left - host.dp(8)) / 2);
            setHeight(pair, half);
        });
        FrameLayout quality = widgetFrame(), download = widgetFrame();
        pair.addView(quality, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout.LayoutParams next = new LinearLayout.LayoutParams(0, -1, 1);
        next.leftMargin = host.dp(8);
        pair.addView(download, next);

        LinearLayout qualityLabel = widgetLabels(quality, "Качество видео");
        TextView ultraHd = text("4K UHD", 24, Color.WHITE, true);
        ultraHd.setPadding(0, host.dp(4), 0, 0);
        qualityLabel.addView(ultraHd);
        TextView onTv = widgetSubtitle("Кино на большом экране");
        onTv.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        // Preserve the single-line design when fractional glyph advances round up at mdpi.
        onTv.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            int available = r - l;
            float natural = onTv.getPaint().measureText(onTv.getText().toString()) / onTv.getTextScaleX();
            float widthRatio = available / natural;
            float scale = widthRatio >= .95f && widthRatio < 1f ? widthRatio - .002f : 1f;
            if (Math.abs(onTv.getTextScaleX() - scale) > .001f) onTv.setTextScaleX(scale);
        });
        qualityLabel.addView(onTv, new LinearLayout.LayoutParams(-1, -2));
        footer(quality, widgetButton("Подключить ТВ"));
        widgetLabels(download, "Скачайте фильм").addView(widgetSubtitle("Настройте опыт\nв 3 шага и получите баллы"));
        LinearLayout progress = new LinearLayout(host);
        for (int i = 0; i < 3; i++) {
            View segment = new View(host);
            boolean done = !host.isDemoMode() && i == 0;
            GradientDrawable fill = done
                    ? new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xff9c3be9, 0xffe668e5, 0xfff4bbe5})
                    : ui.capsule(0x1affffff, 4);
            fill.setCornerRadius(host.dp(4));
            segment.setBackground(fill);
            LinearLayout.LayoutParams segmentSlot = new LinearLayout.LayoutParams(0, -1, 1);
            if (i > 0) segmentSlot.leftMargin = host.dp(4);
            progress.addView(segment, segmentSlot);
        }
        LayoutParams progressSlot = new LayoutParams(-1, host.dp(8), Gravity.BOTTOM);
        progressSlot.setMargins(host.dp(12.5f), 0, host.dp(21), host.dp(65.5f));
        download.addView(progress, progressSlot);
        footer(download, widgetButton("Получить"));
    }

    private FrameLayout widgetFrame() {
        FrameLayout box = new FrameLayout(host);
        background.glass(box, 24, 0x14ffffff, 0x26ffffff);
        return box;
    }

    private void layoutAt(View view, int width, int height, int left, int top) {
        LayoutParams box = new LayoutParams(width, height);
        box.leftMargin = left;
        box.topMargin = top;
        view.setLayoutParams(box);
    }

    private void setHeight(View view, int height) {
        android.view.ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params.height == height) return;
        params.height = height;
        view.setLayoutParams(params);
    }

    private TextView widgetSubtitle(String value) {
        TextView result = text(value, 13, IosShelfUi.SUBTITLE, false);
        result.setPadding(0, host.dp(4), 0, 0);
        return result;
    }

    private LinearLayout widgetLabels(FrameLayout card, String title) {
        LinearLayout labels = ui.column();
        labels.addView(text(title, 13, Color.WHITE, false));
        LayoutParams box = new LayoutParams(-1, -2, Gravity.TOP);
        box.setMargins(host.dp(12), host.dp(12), host.dp(12), 0);
        card.addView(labels, box);
        return labels;
    }

    private void footer(FrameLayout card, View button) {
        LayoutParams box = new LayoutParams(-2, host.dp(32), Gravity.START | Gravity.BOTTOM);
        box.setMargins(host.dp(12), 0, 0, host.dp(12));
        card.addView(button, box);
    }

    private View widgetButton(String title) {
        LinearLayout button = new LinearLayout(host);
        button.setGravity(Gravity.CENTER);
        button.setPadding(host.dp(16), 0, host.dp(16), 0);
        button.setBackground(ui.capsule(0x14ffffff, 16));
        button.addView(ui.text(title, 13, Color.WHITE, true));
        if ("Получить".equals(title)) {
            ImageView plus = icon("iconPlusSign");
            plus.setColorFilter(Color.WHITE);
            GradientDrawable badge = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{0xffff5c4d, 0xffeb469f, 0xff8341ef, 0xff3f68f9});
            badge.setShape(GradientDrawable.OVAL);
            plus.setBackground(badge);
            LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(host.dp(16), host.dp(16));
            box.leftMargin = box.rightMargin = host.dp(4);
            button.addView(plus, box);
            button.addView(ui.text("100", 13, Color.WHITE, true));
            button.setContentDescription("Получить 100 баллов");
        } else button.setContentDescription(title);
        button.setOnClickListener(v -> v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK));
        return button;
    }

    private void addAvatarPlaceholder(FrameLayout group) {
        FrameLayout tile = new FrameLayout(host);
        GradientDrawable surface = ui.capsule(0x14ffffff, 1000);
        surface.setStroke(Math.max(1, host.dp(.67f)), 0x14ffffff);
        tile.setBackground(surface);
        ImageView plus = icon("iconAdd");
        plus.setColorFilter(0x66ffffff, android.graphics.PorterDuff.Mode.SRC_IN);
        tile.addView(plus, new LayoutParams(host.dp(24), host.dp(24), Gravity.CENTER));
        tile.setContentDescription("Добавить в семью");
        tile.setOnClickListener(v -> v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK));
        group.addView(tile, new LayoutParams(1, 1));
    }

    private void addIsland(LinearLayout page, String[] icons, String[] labels, String[] descriptions,
                           Runnable[] actions) {
        LinearLayout island = ui.column();
        island.setBackground(ui.capsule(0x14ffffff, 16));
        island.setPadding(0, host.dp(4), 0, host.dp(4));
        LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(-1, -2);
        frame.topMargin = host.dp("Дебаг меню".equals(labels[0]) || (host.isDemoMode() && "Подписка".equals(labels[0])) ? 24 : 8);
        page.addView(island, frame);
        for (int i = 0; i < labels.length; i++) {
            ui.menuRow(island, icons[i], labels[i], descriptions[i], actions[i]);
            if (i < labels.length - 1) ui.divider(island, 16, 0);
        }
    }

    private void place(FrameLayout container, View view, float width, float height, float dx, float top) {
        LayoutParams frame = new LayoutParams(host.dp(width), host.dp(height), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        frame.topMargin = host.dp(top);
        view.setTranslationX(host.dp(dx));
        container.addView(view, frame);
    }

    private ImageView icon(String key) {
        ImageView icon = new ImageView(host);
        IosAssets.apply(icon, key);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return icon;
    }

    private TextView text(String value, float sp, int color, boolean display) {
        return display ? ui.headline(value, sp, color) : ui.text(value, sp, color, false);
    }
}
