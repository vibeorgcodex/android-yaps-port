package org.vibeorg.yaps;

import android.app.Dialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Arrays;
import java.util.function.IntConsumer;

/** Draggable half/large sheet shared by the profile and Lumen, from HomeDevSheet.swift. */
final class DeveloperMenuView {
    private static final String[] TABS = {"Макет", "Контент", "Общее"};
    private static final String[] MODES = {"hidden", "standard", "experiment"};
    private static final String[] MODE_LABELS = {"Без ПП", "Стандарт ПП", "Эксперимент ПП"};
    private static final int INK = Color.WHITE;
    private static final int MUTED = 0x99ffffff;
    private static final int ACCENT = 0xffdcb0ff;
    private static final int PANEL = 0xff383539;
    private final MainActivity host;
    private final IosShelfUi ui;
    private final SharedPreferences prefs;
    private final Runnable clearRecent, fillRecent, homeChanged;
    private final Dialog dialog;
    private final LinearLayout sheet, content;
    private final ScrollView scroll;
    private final TextView[] tabs;
    private final FrameLayout handle;
    private boolean expanded;
    private int tab;
    private boolean dirty;
    private final Runnable applyHomeChanges = this::refreshHomeIfNeeded;

    static final String DEMO_PLUS_REACTIONS = "demoPlusReactions";
    private static final String[] DEMO_REACTION_LABELS = {"❌➕", "👎🏻👍"};

    static boolean plusReactions(MainActivity host) {
        return settings(host).getBoolean(DEMO_PLUS_REACTIONS, host.getResources().getBoolean(R.bool.initial_plus_reactions));
    }

    static SharedPreferences settings(MainActivity host) {
        return host.sessionPreferences("developer");
    }

    static float mediaWidth(MainActivity host, String type, float viewportDp) {
        String kind;
        switch (type) {
            case "movie": case "series": case "episode": kind = "movie"; break;
            case "book": case "audiobook": kind = "book"; break;
            case "artist": case "station": kind = "artist"; break;
            default: kind = "album";
        }
        SharedPreferences prefs = settings(host);
        boolean poster = "movie".equals(kind) || "book".equals(kind);
        int narrow = prefs.getInt("widthMin." + kind, poster ? 205 : 232);
        int wide = prefs.getInt("widthMax." + kind, poster ? 240 : 272);
        return HomePolicy.customMediaWidth(viewportDp, narrow, wide);
    }

    static Dialog show(MainActivity host, Runnable clearRecent, Runnable fillRecent, Runnable homeChanged) {
        DeveloperMenuView menu = new DeveloperMenuView(host, clearRecent, fillRecent, homeChanged);
        menu.dialog.show();
        menu.resize();
        return menu.dialog;
    }

    private DeveloperMenuView(MainActivity host, Runnable clearRecent, Runnable fillRecent, Runnable homeChanged) {
        this.host = host;
        this.clearRecent = clearRecent;
        this.fillRecent = fillRecent;
        this.homeChanged = homeChanged;
        ui = new IosShelfUi(host);
        prefs = settings(host);
        dialog = new Dialog(host);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);
        sheet = ui.column();
        sheet.setTag("Девменю");
        sheet.setContentDescription("Девменю");
        sheet.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        sheet.setClipToOutline(true);
        sheet.setBackground(surface(ui, 24));
        dialog.setContentView(sheet);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }

        handle = new FrameLayout(host);
        View dash = new View(host);
        dash.setBackground(ui.capsule(0x66ffffff, 3));
        handle.addView(dash, new FrameLayout.LayoutParams(ui.dp(36), ui.dp(4), Gravity.CENTER));
        sheet.addView(handle, new LinearLayout.LayoutParams(-1, ui.dp(18)));
        handle.setOnClickListener(v -> setExpanded(!expanded));
        handle.setOnTouchListener(this::dragHandle);
        handle.setFocusable(true);
        handle.setContentDescription("Развернуть девменю");

        LinearLayout header = ui.row();
        TextView title = ui.text("Девменю", 20, INK, true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(closeButton(dialog::dismiss), new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));
        LinearLayout pinned = ui.column();
        pinned.addView(header);
        scroll = new ScrollView(host);
        if (host.isDemoMode()) {
            tabs = new TextView[0];
        } else {
            LinearLayout segmented = segments();
            LinearLayout.LayoutParams tabsFrame = new LinearLayout.LayoutParams(-1, -2);
            tabsFrame.topMargin = ui.dp(12);
            tabsFrame.bottomMargin = ui.dp(12);
            pinned.addView(segmented, tabsFrame);
            tabs = choices(segmented, TABS, selected -> {
                tab = selected;
                render();
                scroll.post(() -> scroll.scrollTo(0, 0));
            });
        }
        scroll.setVerticalScrollBarEnabled(false);
        FrameLayout body = new FrameLayout(host);
        sheet.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        scroll.setClipToPadding(false);
        body.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        ChromeFade navigationShade = ChromeFade.header(body, scroll, 0);
        body.addView(pinned, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        pinned.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if (b - t == ob - ot) return;
            navigationShade.height(b - t);
            scroll.setPadding(0, b - t, 0, 0);
        });
        content = ui.column();
        content.setPadding(0, 0, 0, ui.dp(24));
        scroll.addView(content);
        render();

        View activityDecor = host.getWindow().getDecorView();
        View.OnLayoutChangeListener layout = (v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) resize();
        };
        activityDecor.addOnLayoutChangeListener(layout);
        dialog.setOnDismissListener(d -> {
            activityDecor.removeOnLayoutChangeListener(layout);
            sheet.removeCallbacks(applyHomeChanges);
            refreshHomeIfNeeded();
        });
    }

    private float startY;
    private boolean dragged;

    private boolean dragHandle(View v, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                startY = event.getRawY();
                dragged = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(event.getRawY() - startY) > ViewConfiguration.get(host).getScaledTouchSlop()) {
                    dragged = true;
                }
                return true;
            case MotionEvent.ACTION_UP:
                float dy = event.getRawY() - startY;
                if (!dragged) v.performClick();
                else if (dy < -ui.dp(24)) setExpanded(true);
                else if (dy > ui.dp(24)) {
                    if (expanded) setExpanded(false);
                    else dialog.dismiss();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                return true;
            default:
                return false;
        }
    }

    private void scheduleHomeRefresh() {
        dirty = true;
        sheet.removeCallbacks(applyHomeChanges);
        sheet.postDelayed(applyHomeChanges, 100);
    }

    private void refreshHomeIfNeeded() {
        if (!dirty) return;
        dirty = false;
        if (!host.isFinishing() && !host.isDestroyed()) homeChanged.run();
    }

    private void setExpanded(boolean value) {
        expanded = value;
        handle.setContentDescription(expanded ? "Свернуть девменю" : "Развернуть девменю");
        resize();
    }

    private void resize() {
        Window window = dialog.getWindow();
        if (window == null || !dialog.isShowing()) return;
        Rect area = new Rect();
        host.getWindow().getDecorView().getWindowVisibleDisplayFrame(area);
        int height = area.height() > 0 ? area.height() : host.getResources().getDisplayMetrics().heightPixels;
        int width = area.width() > 0 ? area.width() : host.getResources().getDisplayMetrics().widthPixels;
        int max = Math.max(1, height - ui.dp(8));
        int target = expanded ? max : Math.min(max, Math.max(ui.dp(246), height / 2));
        window.setLayout(Math.min(width, ui.dp(640)), target);
    }

    private static GradientDrawable surface(IosShelfUi ui, float radius) {
        GradientDrawable surface = ui.capsule(0xfa29272b, radius);
        surface.setStroke(Math.max(1, ui.dp(.5f)), 0x33ffffff);
        return surface;
    }

    private TextView closeButton(Runnable action) {
        TextView button = ui.text("×", 25, INK, false);
        button.setBackground(ui.capsule(PANEL, 22));
        button.setGravity(Gravity.CENTER);
        button.setContentDescription("Закрыть");
        button.setOnClickListener(v -> action.run());
        button.setFocusable(true);
        return button;
    }

    private LinearLayout segments() {
        LinearLayout row = ui.row();
        row.setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3));
        row.setBackground(ui.capsule(0xff1d1b1e, 18));
        return row;
    }

    private TextView[] choices(LinearLayout row, String[] labels, IntConsumer action) {
        TextView[] views = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView option = ui.text(labels[i], 13, INK, true);
            option.setContentDescription(labels[i]);
            option.setGravity(Gravity.CENTER);
            option.setMinHeight(ui.dp(32));
            option.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
            option.setOnClickListener(v -> action.accept(index));
            option.setFocusable(true);
            views[i] = option;
            row.addView(option, new LinearLayout.LayoutParams(0, -1, 1));
        }
        return views;
    }

    private void select(TextView[] choices, int index) {
        for (int i = 0; i < choices.length; i++) {
            boolean selected = i == index;
            choices[i].setSelected(selected);
            choices[i].setBackground(selected ? ui.capsule(0xff5b575d, 16) : null);
        }
    }

    private void render() {
        content.removeAllViews();
        if (host.isDemoMode()) {
            action("Очистить ПП", () -> host.replaceDemoRecent(false));
            action("Наполнить ПП", () -> host.replaceDemoRecent(true));
            action("Очистить Моё", () -> host.replaceDemoCollection(false));
            action("Наполнить Моё", () -> host.replaceDemoCollection(true));
            LinearLayout reactions = segments();
            reactions.setContentDescription("Реакции карусели");
            LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(-1, -2);
            frame.topMargin = ui.dp(8);
            content.addView(reactions, frame);
            TextView[] options = choices(reactions, DEMO_REACTION_LABELS, index -> {
                prefs.edit().putBoolean(DEMO_PLUS_REACTIONS, index == 0).apply();
                homeChanged.run();
                render();
            });
            select(options, plusReactions(host) ? 0 : 1);
            action("Выйти из деморежима", () -> host.setDemoMode(false));
            return;
        }
        select(tabs, tab);
        if (tab == 0) layoutControls();
        else if (tab == 1) contentControls();
        else generalControls();
    }

    private void layoutControls() {
        title("Recently");
        LinearLayout modes = segments();
        content.addView(modes);
        TextView[] options = choices(modes, MODE_LABELS, index -> {
            HomeView.setRecentMode(host, MODES[index]);
            scheduleHomeRefresh();
            render();
        });
        select(options, Arrays.asList(MODES).indexOf(HomeView.recentMode(host)));
        action("Очистить Recently", () -> {
            clearRecent.run();
            scheduleHomeRefresh();
        });
        action("Быстро заполнить Recently", () -> {
            fillRecent.run();
            if ("hidden".equals(HomeView.recentMode(host))) HomeView.setRecentMode(host, "standard");
            scheduleHomeRefresh();
            render();
        });

        title("Реакции карусели");
        toggle("Фиолетовое состояние кнопок", "promoPurpleFeedbackEnabled", false);
        toggle("V2: сохранение вместо лайка", "promoSaveV2Enabled", true);
        title("Геометрия карусели");
        toggle("Объём и параллакс при свайпе", "promoDepthEnabled", true);
        toggle("Центр без наклона", "upright", true);
        toggle("Настраивать offset соседей", "legacySideOffsetEnabled", true);
        if (prefs.getBoolean("legacySideOffsetEnabled", true)) {
            slider("Offset соседей", "legacySideOffset", 32, -96, 96, 4, " pt", false);
        }
        title("Ширина по типу контента");
        String[] kinds = {"movie", "album", "book", "artist"};
        String[] labels = {"Фильм", "Альбом", "Книга", "Артист"};
        for (int i = 0; i < kinds.length; i++) {
            boolean poster = i == 0 || i == 2;
            TextView label = ui.text(labels[i], 15, INK, true);
            label.setPadding(0, ui.dp(i == 0 ? 0 : 10), 0, 0);
            content.addView(label);
            slider("Экран до 375 pt", "widthMin." + kinds[i], poster ? 205 : 232, 160, 400, 1, " pt", false)
                    .setContentDescription("Минимальная ширина: " + labels[i]);
            slider("Экран от 528 pt", "widthMax." + kinds[i], poster ? 240 : 272, 160, 400, 1, " pt", false)
                    .setContentDescription("Максимальная ширина: " + labels[i]);
        }
        title("Наклон боковых карточек");
        slider("Один угол для обеих сторон", "angle", 5, 0, 20, 1, "°", false)
                .setEnabled(prefs.getBoolean("upright", true));
        title("Порядок и отступы");
        toggle("Настраивать отступ от хедера", "headerGapEnabled", true);
        slider("Хедер ↔ верхняя секция", "headerGap", 8, -24, 160, 4, " pt", false)
                .setEnabled(prefs.getBoolean("headerGapEnabled", true));
        toggle("Настраивать зазор между секциями", "heroGapEnabled", true);
        slider("Recently ↔ промоблок", "heroGap", 24, -24, 96, 4, " pt", false)
                .setEnabled(prefs.getBoolean("heroGapEnabled", true));
        slider("Поднять полки под промоблоком", "shelfLift", 32, -128, 320, 4, " pt", false);
    }

    private void contentControls() {
        title("Кнопки фидбека");
        action("Повторить подсказку", () -> {
            prefs.edit().putBoolean("replayIntro", true).apply();
            scheduleHomeRefresh();
        });
        hint("«Рекомендовать» остаётся на первой карточке до свайпа или реакции.");
    }

    private void generalControls() {
        title("Приложение");
        Switch demo = switchView("Демо-режим", host.isDemoMode());
        demo.setOnCheckedChangeListener((v, enabled) -> {
            dirty = false;
            dialog.dismiss();
            host.setDemoMode(enabled);
        });
        hint("Новая сессия с пустой ПП-каруселью и профилем «Пользователь». Девменю открывается из настроек и по нажатию на Люмена.");
        title("Опросы");
        action("Демо-режим опросов", () -> survey(-1));
        for (int i = 0; i < SURVEY_NAMES.length; i++) {
            final int source = i;
            action(SURVEY_NAMES[i], () -> survey(source));
        }
        title("Вид поисковой выдачи");
        LinearLayout style = segments();
        content.addView(style);
        TextView[] options = choices(style, new String[]{"Карусели по разделам", "Единая лента выдачи"},
                index -> {
                    prefs.edit().putBoolean("searchCarousels", index == 0).apply();
                    render();
                });
        select(options, prefs.getBoolean("searchCarousels", false) ? 0 : 1);
        title("Громкость музыки");
        slider("Громкость", "musicVolume", 50, 0, 100, 5, " %", true);
        title("Прозрачность навигации");
        slider("Затемнение фона", "glassDim", 40, 0, 80, 5, " %", false);
        title("Таббар");
        toggle("Активный таб без свечения", "tabActiveWhite", false);
        title("Люмен");
        toggle("Люмен в поиске", "lumenInSearch", false);
    }

    private void refreshNavigation() {
        // Android hardware display lists are per child; a parent invalidate alone can replay its old drawing.
        invalidateSubtree(host.getWindow().getDecorView());
    }

    private void invalidateSubtree(View node) {
        node.invalidate();
        if (node instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) node;
            for (int i = 0; i < parent.getChildCount(); i++) invalidateSubtree(parent.getChildAt(i));
        }
    }

    private void title(String value) {
        TextView title = ui.text(value, 16, INK, true);
        title.setPadding(0, content.getChildCount() == 0 ? 0 : ui.dp(20), 0, ui.dp(10));
        content.addView(title);
    }

    private void hint(String value) {
        TextView text = ui.text(value, 13, MUTED, false);
        text.setPadding(0, ui.dp(8), 0, 0);
        content.addView(text);
    }

    private void action(String label, Runnable action) {
        TextView button = ui.text(label, 15, ACCENT, true);
        button.setGravity(Gravity.CENTER);
        button.setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(6));
        button.setMinimumHeight(ui.dp(36));
        button.setBackground(ui.capsule(PANEL, 22));
        button.setContentDescription(label);
        button.setOnClickListener(v -> action.run());
        button.setFocusable(true);
        LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(-2, -2);
        frame.topMargin = ui.dp(6);
        content.addView(button, frame);
    }

    private Switch switchView(String label, boolean enabled) {
        Switch control = new Switch(host);
        control.setText(label);
        control.setContentDescription(label);
        control.setTypeface(IosAssets.text(host, false));
        control.setTextColor(INK);
        control.setTextSize(15);
        control.setMinHeight(ui.dp(44));
        control.setSwitchPadding(ui.dp(12));
        control.setChecked(enabled);
        content.addView(control, new LinearLayout.LayoutParams(-1, -2));
        return control;
    }

    private void toggle(String label, String key, boolean defaultValue) {
        Switch control = switchView(label, prefs.getBoolean(key, defaultValue));
        control.setOnCheckedChangeListener((v, enabled) -> {
            prefs.edit().putBoolean(key, enabled).apply();
            scheduleHomeRefresh();
            if ("tabActiveWhite".equals(key)) refreshNavigation();
            if ("lumenInSearch".equals(key)) {
                BottomChromeView chrome = host.findViewById(R.id.bottom_chrome);
                if (chrome != null) chrome.refreshSearchAppearance();
            }
            if ("upright".equals(key) || key.endsWith("GapEnabled") || "legacySideOffsetEnabled".equals(key)) render();
        });
    }

    private SeekBar slider(String name, String key, int fallback, int min, int max, int step,
                           String unit, boolean volume) {
        LinearLayout tile = ui.column();
        tile.setBackground(ui.capsule(PANEL, 14));
        tile.setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(8));
        LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(-1, -2);
        frame.topMargin = ui.dp(6);
        content.addView(tile, frame);
        LinearLayout row = ui.row();
        row.addView(ui.text(name, 14, INK, false), new LinearLayout.LayoutParams(0, -2, 1));
        int current = Math.max(min, Math.min(max, prefs.getInt(key, fallback)));
        TextView value = ui.text(current + unit, 14, MUTED, false);
        row.addView(value);
        tile.addView(row);
        SeekBar seek = new SeekBar(host);
        seek.setMax((max - min) / step);
        seek.setProgress((current - min) / step);
        seek.setContentDescription(name);
        seek.setProgressTintList(ColorStateList.valueOf(ACCENT));
        seek.setThumbTintList(ColorStateList.valueOf(ACCENT));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                if (!user) return;
                int setting = min + step * progress;
                if (key.startsWith("widthMin.") || key.startsWith("widthMax.")) {
                    String kind = key.substring(key.indexOf('.') + 1);
                    boolean poster = "book".equals(kind) || "movie".equals(kind);
                    int bounded = key.startsWith("widthMin.")
                            ? Math.min(setting, prefs.getInt("widthMax." + kind, poster ? 240 : 272))
                            : Math.max(setting, prefs.getInt("widthMin." + kind, poster ? 205 : 232));
                    if (setting != bounded) {
                        setting = bounded;
                        bar.setProgress((setting - min) / step);
                    }
                }
                value.setText(setting + unit);
                prefs.edit().putInt(key, setting).apply();
                if ("glassDim".equals(key)) refreshNavigation();
                if (volume) host.musicVolumeChanged();
                else scheduleHomeRefresh();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        tile.addView(seek, new LinearLayout.LayoutParams(-1, ui.dp(40)));
        return seek;
    }

    private static final String SURVEY_HOST = "preview.surveys.yandex.ru";
    private static final String[] SURVEY_NAMES = {"WebView", "Плитки", "Опрос 3", "Опрос 4",
            "Опрос 5", "На арабском", "С эмодзи"};
    private static final String[] SURVEY_IDS = {"SSvm9D9Qan7NJMiH3vYJ1L", "2LJqQNXusqradxN9iHK6Pe",
            "Qd9hwCrVuX5m4s8fyGV7SN", "GDXGNPj8gRrPDSYcUgutg5", "WVMiNiFtQcCV2wy3z6gWPT",
            "E73K85rts1fEtmA4QUKQcv", "RpJeitnznc719kJMJxSZ12"};
    private static final int[] SURVEY_DEMO = {2, 4, 3, 1, 6, 5};

    private void survey(int selected) {
        dialog.dismiss();
        new Survey(selected).show();
    }

    /** The survey service owns its form and submission. No data crosses a native JS bridge. */
    private final class Survey {
        private final int selection;
        private int index;
        private final Dialog preview = new Dialog(host);
        private final LinearLayout container = ui.column();
        private final FrameLayout body = new FrameLayout(host);
        private WebView web;
        private boolean failed;

        Survey(int selection) { this.selection = selection; }

        void show() {
            preview.requestWindowFeature(Window.FEATURE_NO_TITLE);
            container.setBackground(surface(ui, 24));
            container.setClipToOutline(true);
            container.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(12));
            preview.setContentView(container);
            View owner = host.getWindow().getDecorView();
            View.OnAttachStateChangeListener attachment = new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {}
                @Override public void onViewDetachedFromWindow(View view) { preview.dismiss(); }
            };
            owner.addOnAttachStateChangeListener(attachment);
            preview.setOnDismissListener(d -> {
                owner.removeOnAttachStateChangeListener(attachment);
                disposeWebView();
            });
            Window window = preview.getWindow();
            if (window == null) return;
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            preview.show();
            Rect area = new Rect();
            host.getWindow().getDecorView().getWindowVisibleDisplayFrame(area);
            window.setLayout(Math.min(area.width(), ui.dp(640)), Math.round(area.height() * .85f));
            load();
        }

        private int source() { return selection < 0 ? SURVEY_DEMO[index] : selection; }

        private void disposeWebView() {
            if (web == null) return;
            if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
            web.stopLoading();
            web.setWebViewClient(new WebViewClient());
            web.destroy();
            web = null;
        }

        private void load() {
            disposeWebView();
            container.removeAllViews();
            body.removeAllViews();
            LinearLayout top = ui.row();
            if (selection < 0) {
                TextView prev = nav("‹", "Предыдущий опрос", () -> { index--; load(); });
                prev.setEnabled(index > 0);
                prev.setAlpha(index == 0 ? .35f : 1f);
                top.addView(prev);
                TextView count = ui.text((index + 1) + "/" + SURVEY_DEMO.length + " · "
                        + SURVEY_NAMES[source()], 14, INK, true);
                top.addView(count, new LinearLayout.LayoutParams(0, -2, 1));
                top.addView(nav("↻", "Обновить текущий опрос", this::load));
                boolean last = index + 1 == SURVEY_DEMO.length;
                top.addView(nav(last ? "Готово" : "Далее",
                        last ? "Завершить демонстрацию" : "Следующий опрос", () -> {
                    if (last) preview.dismiss();
                    else { index++; load(); }
                }));
            } else {
                top.addView(ui.text(SURVEY_NAMES[source()], 16, INK, true),
                        new LinearLayout.LayoutParams(0, -2, 1));
            }
            top.addView(closeButton(preview::dismiss), new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));
            container.addView(top);
            container.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
            try {
                web = new WebView(host);
            } catch (RuntimeException missingWebView) {
                error();
                return;
            }
            web.setContentDescription("Опрос Отклика");
            web.setBackgroundColor(Color.TRANSPARENT);
            web.getSettings().setAllowFileAccess(false);
            web.getSettings().setAllowContentAccess(false);
            web.getSettings().setJavaScriptEnabled(true);
            web.getSettings().setDomStorageEnabled(true);
            web.setVisibility(View.INVISIBLE);
            body.addView(web, new FrameLayout.LayoutParams(-1, -1));
            TextView loading = ui.text("Загружаем опрос", 16, MUTED, false);
            body.addView(loading, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            failed = false;
            web.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    Uri uri = request.getUrl();
                    return !"https".equals(uri.getScheme()) || !SURVEY_HOST.equals(uri.getHost());
                }
                @Override public void onReceivedError(WebView view, WebResourceRequest request,
                                                       WebResourceError cause) {
                    if (view == web && request.isForMainFrame()) error();
                }
                @Override public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                                          WebResourceResponse response) {
                    if (view == web && request.isForMainFrame() && response.getStatusCode() >= 400) error();
                }
                @Override public void onPageFinished(WebView view, String url) {
                    if (view != web || failed || !SURVEY_HOST.equals(Uri.parse(url).getHost())) return;
                    web.evaluateJavascript("(function(){var s=document.createElement('style');"
                            + "s.textContent=':root{color-scheme:dark}html,body,.app,.app__body,.pages,.page"
                            + "{background-color:transparent!important}.app>.footer,.feedback-demo-close"
                            + "{display:none!important}.tile-options_layout_auto{justify-content:center}"
                            + ".app.app_theme_default .page{width:100%!important}';document.head.appendChild(s)})()",null);
                    body.removeView(loading);
                    web.setVisibility(View.VISIBLE);
                }
            });
            web.loadUrl("https://" + SURVEY_HOST + "/poll/feedback/" + SURVEY_IDS[source()]);
        }

        private void error() {
            failed = true;
            body.removeAllViews();
            LinearLayout error = ui.column();
            error.setGravity(Gravity.CENTER);
            error.addView(ui.text("Не удалось загрузить опрос", 18, INK, true));
            error.addView(nav("Повторить", "Повторить загрузку опроса", this::load));
            body.addView(error, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        }

        private TextView nav(String text, String description, Runnable action) {
            TextView button = ui.text(text, 16, ACCENT, true);
            button.setContentDescription(description);
            button.setGravity(Gravity.CENTER);
            button.setPadding(ui.dp(8), 0, ui.dp(8), 0);
            button.setMinWidth(ui.dp(40));
            button.setMinHeight(ui.dp(44));
            button.setOnClickListener(v -> action.run());
            return button;
        }
    }
}
