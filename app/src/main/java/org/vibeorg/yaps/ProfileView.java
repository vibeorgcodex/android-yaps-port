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

    static View create(MainActivity host, Runnable back, Runnable settings) {
        return new ProfileView(host, back, settings);
    }

    private ProfileView(MainActivity host, Runnable back, Runnable settings) {
        super(host);
        this.host = host;
        setTag("Профиль");
        setBackgroundColor(Color.BLACK);

        ScrollView scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        addView(scroll, new LayoutParams(-1, -1));
        FrameLayout content = new FrameLayout(host);
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        View glow = new View(host);
        GradientDrawable light = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xffc530ca, 0xff702bb2, 0xff32154f, Color.BLACK});
        light.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        light.setGradientCenter(.474f, .22f);
        light.setGradientRadius(host.dp(228));
        glow.setBackground(light);
        content.addView(glow, new LayoutParams(-1, host.dp(388)));

        LinearLayout page = column();
        page.setPadding(host.dp(16), 0, host.dp(16), host.dp(24) + host.bottomSafeInset());
        content.addView(page, new LayoutParams(-1, -2));
        page.addView(hero(), new LinearLayout.LayoutParams(-1, host.dp(183)));
        widgets(page);
        if (!host.isDemoMode()) addIsland(page, new String[]{"iconSettings"}, new String[]{"Дебаг меню"}, new String[]{""},
                new Runnable[]{host::showDeveloperMenu});
        addIsland(page, new String[]{"iconSubscriptions", "iconTvKinopoisk"},
                new String[]{"Подписка", "Смотрите и слушайте на ТВ"},
                new String[]{host.isDemoMode() ? "" : "Активна до 29 декабря 2026", ""}, new Runnable[]{null, null});
        addIsland(page, new String[]{"iconSettings", "iconComment", "iconInfo", "iconExit"},
                new String[]{"Настройки", "Чат с поддержкой", "О приложении", "Выйти"},
                new String[]{"", "", "", ""}, new Runnable[]{settings, null, null, null});

        FrameLayout close = new FrameLayout(host);
        close.setBackground(new BottomChromeView.Glass(host, 20, .08f, .67f));
        ImageView chevron = icon("iconChevronRight");
        chevron.setColorFilter(Color.WHITE);
        chevron.setRotation(180);
        close.addView(chevron, new LayoutParams(host.dp(24), host.dp(24), Gravity.CENTER));
        close.setContentDescription("Назад");
        close.setOnClickListener(v -> back.run());
        LayoutParams backParams = new LayoutParams(host.dp(40), host.dp(40), Gravity.START | Gravity.TOP);
        backParams.leftMargin = host.dp(16);
        addView(close, backParams);
    }

    private View hero() {
        FrameLayout hero = new FrameLayout(host);
        place(hero, icon("profileAvatarRing"), 115.741f, 115.741f, 0, 10.63f);
        place(hero, host.profileAvatar(46), 90.67f, 90.67f, 0, 23.165f);
        FrameLayout edit = new FrameLayout(host);
        edit.addView(icon("profilePencilCircle"), new LayoutParams(-1, -1));
        ImageView pencil = icon("iconPencil");
        pencil.setColorFilter(0x66ffffff);
        edit.addView(pencil, new LayoutParams(host.dp(16), host.dp(16), Gravity.CENTER));
        edit.setContentDescription("Изменить профиль");
        edit.setOnClickListener(view -> view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK));
        place(hero, edit, 30.35f, 30.35f, 39.09f, 87.41f);

        FrameLayout points = new FrameLayout(host);
        GradientDrawable pointsGlow = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0x109c70c4, 0x509e70bf});
        pointsGlow.setShape(GradientDrawable.OVAL);
        points.setBackground(pointsGlow);
        LinearLayout balance = new LinearLayout(host);
        balance.setGravity(Gravity.CENTER);
        balance.addView(text(host.isDemoMode() ? "0" : "617", 17.43f, Color.WHITE, true));
        ImageView pointsIcon = icon("iconPlusPoints");
        pointsIcon.setColorFilter(Color.WHITE);
        LinearLayout.LayoutParams pointsIconFrame = new LinearLayout.LayoutParams(host.dp(13), host.dp(13));
        pointsIconFrame.leftMargin = host.dp(3);
        balance.addView(pointsIcon, pointsIconFrame);
        points.addView(balance, new LayoutParams(-1, -1));
        place(hero, points, 61, 59.948f, -95, 36.46f);
        TextView pointsLabel = text("Баллы", 11, 0xccffffff, false);
        pointsLabel.setGravity(Gravity.CENTER);
        place(hero, pointsLabel, 62, 14, -96, 100);
        TextView name = text(host.isDemoMode() ? "Пользователь" : "Джет Ли Виноградов", 24, Color.WHITE, true);
        name.setGravity(Gravity.CENTER);
        place(hero, name, 290, 29, 0, 142);
        return hero;
    }

    private void widgets(LinearLayout page) {
        int availableDp = Math.max(240, Math.min(1100,
                host.getResources().getConfiguration().screenWidthDp) - 32);
        LinearLayout family = new LinearLayout(host);
        family.setPadding(host.dp(12), host.dp(12), host.dp(12), host.dp(12));
        family.setBackground(new BottomChromeView.Glass(host, 24, .15f, .67f));
        float familyHeight = availableDp * 167f / 343f;
        page.addView(family, new LinearLayout.LayoutParams(-1, host.dp(familyHeight)));

        FrameLayout copy = new FrameLayout(host);
        family.addView(copy, new LinearLayout.LayoutParams(0, -1, .6f));
        LinearLayout familyLabel = column();
        familyLabel.addView(text("Семейная группа", 13, Color.WHITE, false));
        TextView invitation = text("Пригласите близких,\nэто бесплатно", 13, 0x80ffffff, false);
        invitation.setPadding(0, host.dp(4), 0, 0);
        familyLabel.addView(invitation);
        copy.addView(familyLabel, new LayoutParams(-1, -2));
        LayoutParams addFrame = new LayoutParams(-2, host.dp(32), Gravity.TOP | Gravity.START);
        addFrame.topMargin = host.dp(familyHeight / 2 - 12);
        copy.addView(widgetButton("Добавить"), addFrame);

        FrameLayout group = new FrameLayout(host);
        family.addView(group, new LinearLayout.LayoutParams(0, -1, .4f));
        float scale = Math.min(1.10f, availableDp * .4f / 143);
        addAvatarPlaceholder(group, 31.2f * scale, 1 * scale, scale);
        addAvatarPlaceholder(group, 0, 61.2f * scale, scale);
        addAvatarPlaceholder(group, 62.2f * scale, 61.2f * scale, scale);

        LinearLayout pair = new LinearLayout(host);
        LinearLayout.LayoutParams pairPosition = new LinearLayout.LayoutParams(-1, host.dp((availableDp - 8) / 2f));
        pairPosition.topMargin = host.dp(8);
        page.addView(pair, pairPosition);
        LinearLayout quality = widget(pair, false);
        quality.addView(text("Качество видео", 13, Color.WHITE, false));
        TextView ultraHd = text("4K UHD", 24, Color.WHITE, true);
        ultraHd.setPadding(0, host.dp(4), 0, host.dp(4));
        quality.addView(ultraHd);
        quality.addView(text("Кино на большом экране", 13, 0x80ffffff, false));
        quality.addView(new View(host), new LinearLayout.LayoutParams(1, 0, 1));
        quality.addView(widgetButton("Подключить ТВ"), new LinearLayout.LayoutParams(-2, host.dp(32)));
        LinearLayout download = widget(pair, true);
        download.addView(text("Скачайте фильм", 13, Color.WHITE, false));
        TextView goal = text("Настройте опыт\nв 3 шага и\nполучите баллы", 13, 0x80ffffff, false);
        goal.setPadding(0, host.dp(4), 0, 0);
        download.addView(goal);
        download.addView(new View(host), new LinearLayout.LayoutParams(1, 0, 1));
        LinearLayout progress = new LinearLayout(host);
        for (int i = 0; i < 3; i++) {
            View segment = new View(host);
            boolean completed = !host.isDemoMode() && i == 0;
            GradientDrawable tint = completed
                    ? new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[]{0xffac2ad9, 0xfff54fdf, 0xfffbb8e4}) : new GradientDrawable();
            if (!completed) tint.setColor(0x1affffff);
            tint.setCornerRadius(host.dp(4));
            segment.setBackground(tint);
            LinearLayout.LayoutParams position = new LinearLayout.LayoutParams(0, host.dp(8), 1);
            if (i > 0) position.leftMargin = host.dp(4);
            progress.addView(segment, position);
        }
        download.addView(progress, new LinearLayout.LayoutParams(-1, host.dp(8)));
        LinearLayout.LayoutParams receive = new LinearLayout.LayoutParams(-2, host.dp(32));
        receive.topMargin = host.dp(21);
        download.addView(widgetButton("Получить  ⊕ 100"), receive);
    }

    private View widgetButton(String title) {
        TextView button = text(title, 13, Color.WHITE, true);
        button.setGravity(Gravity.CENTER);
        button.setPadding(host.dp(16), 0, host.dp(16), 0);
        button.setBackground(new BottomChromeView.Glass(host, 16, .08f, .67f));
        return button;
    }

    private LinearLayout widget(LinearLayout pair, boolean trailing) {
        LinearLayout item = column();
        item.setPadding(host.dp(12), host.dp(12), host.dp(12), host.dp(12));
        item.setBackground(new BottomChromeView.Glass(host, 24, .15f, .67f));
        LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(0, -1, 1);
        if (trailing) frame.leftMargin = host.dp(8);
        pair.addView(item, frame);
        return item;
    }

    private void addAvatarPlaceholder(FrameLayout group, float x, float y, float scale) {
        FrameLayout tile = new FrameLayout(host);
        tile.setBackground(new BottomChromeView.Glass(host, 36, .08f, .67f));
        ImageView plus = icon("iconAdd");
        plus.setColorFilter(0x66ffffff);
        tile.addView(plus, new LayoutParams(host.dp(24), host.dp(24), Gravity.CENTER));
        LayoutParams frame = new LayoutParams(host.dp(60.2f * scale), host.dp(60.2f * scale));
        frame.leftMargin = host.dp(x);
        frame.topMargin = host.dp(y);
        group.addView(tile, frame);
    }

    private void addIsland(LinearLayout page, String[] icons, String[] labels, String[] descriptions,
                           Runnable[] actions) {
        LinearLayout island = column();
        island.setBackground(new BottomChromeView.Glass(host, 16, .08f, .67f));
        island.setPadding(0, host.dp(4), 0, host.dp(4));
        LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(-1, -2);
        frame.topMargin = host.dp("Дебаг меню".equals(labels[0]) ? 16 : 8);
        page.addView(island, frame);
        for (int i = 0; i < labels.length; i++) {
            LinearLayout line = new LinearLayout(host);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(host.dp(16), 0, host.dp(16), 0);
            ImageView icon = icon(icons[i]);
            icon.setColorFilter(Color.WHITE);
            line.addView(icon, new LinearLayout.LayoutParams(host.dp(24), host.dp(24)));
            LinearLayout copy = column();
            LinearLayout.LayoutParams textFrame = new LinearLayout.LayoutParams(0, -2, 1);
            textFrame.leftMargin = host.dp(12);
            line.addView(copy, textFrame);
            copy.addView(text(labels[i], 16, Color.WHITE, false));
            if (!descriptions[i].isEmpty()) copy.addView(text(descriptions[i], 13, 0x80ffffff, false));
            ImageView chevron = icon("iconChevronRight");
            chevron.setColorFilter(0x66ffffff);
            line.addView(chevron, new LinearLayout.LayoutParams(host.dp(16), host.dp(16)));
            Runnable action = actions[i];
            if (action != null) {
                line.setContentDescription(labels[i]);
                line.setOnClickListener(v -> action.run());
            }
            island.addView(line, new LinearLayout.LayoutParams(-1, host.dp(52)));
            if (i < labels.length - 1) {
                View divider = new View(host);
                divider.setBackgroundColor(0x26ffffff);
                LinearLayout.LayoutParams dividerFrame = new LinearLayout.LayoutParams(-1, Math.max(1, host.dp(.5f)));
                dividerFrame.leftMargin = host.dp(16);
                island.addView(divider, dividerFrame);
            }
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
        TextView text = new TextView(host);
        text.setText(value);
        text.setTextSize(sp);
        text.setTypeface(display ? IosAssets.display(host, true) : IosAssets.text(host, false));
        text.setTextColor(color);
        text.setIncludeFontPadding(false);
        return text;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(host);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }
}
