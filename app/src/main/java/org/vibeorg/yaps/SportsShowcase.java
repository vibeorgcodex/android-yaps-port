package org.vibeorg.yaps;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Sports filter in Kinopoisk. The same event opens from the daily list, a tournament or the promo. */
final class SportsShowcase {
    private static final DateTimeFormatter CHIP = DateTimeFormatter.ofPattern("d MMM", SportsCalendar.RU);
    private static final LruCache<String, Bitmap> ART = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getByteCount(); }
    };
    private final MainActivity host;
    private final IosShelfUi ui;
    private SportsCalendar calendar;
    private LocalDate selected;
    private final LocalDate today = LocalDate.now(SportsCalendar.MOSCOW);

    SportsShowcase(MainActivity host) {
        this.host = host;
        ui = new IosShelfUi(host);
    }

    void addTo(LinearLayout column) {
        column.setTag("sports-showcase");
        ProgressBar progress = new ProgressBar(host);
        LinearLayout.LayoutParams loading = new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36));
        loading.gravity = Gravity.CENTER_HORIZONTAL;
        loading.topMargin = ui.dp(104);
        column.addView(progress, loading);
        CompletableFuture.supplyAsync(() -> SportsCalendar.get(host.getApplicationContext()))
                .whenComplete((result, error) -> host.runOnUiThread(() -> {
                    if (host.isDestroyed()) return;
                    column.removeView(progress);
                    if (error != null) {
                        TextView message = ui.text("Не удалось открыть расписание", 16, Color.WHITE, true);
                        message.setPadding(ui.dp(16), ui.dp(100), ui.dp(16), ui.dp(16));
                        column.addView(message);
                        return;
                    }
                    calendar = result;
                    selected = today;
                    build(column);
                }));
    }

    private void build(LinearLayout body) {
        List<SportsCalendar.Event> football = calendar.league("seriea");
        int index = Math.min(SportsCalendar.upcoming(football, today), football.size() - 1);
        SportsCalendar.Event feature = football.get(index);
        body.addView(hero(feature), new LinearLayout.LayoutParams(-1, ui.dp(320)));
        ui.heading(body, "Расписание", null, 20, 12);
        LinearLayout daily = ui.column();
        body.addView(daily);
        drawDay(daily);
        for (String league : SportsCalendar.LEAGUES) shelf(body, calendar.league(league));
    }

    private FrameLayout hero(SportsCalendar.Event event) {
        FrameLayout hero = new FrameLayout(host);
        hero.setTag("sports-promo");
        ImageView surface = image("stadium.webp", ImageView.ScaleType.CENTER_CROP);
        hero.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        View fade = new View(host);
        fade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xb3000000,0x33000000,0x70000000,0xc7000000,Color.BLACK}));
        hero.addView(fade, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout caption = ui.column();
        caption.setGravity(Gravity.CENTER_HORIZONTAL);
        caption.setPadding(ui.dp(20), ui.dp(60), ui.dp(20), ui.dp(12));
        caption.addView(marks(event, 54), new LinearLayout.LayoutParams(-2, ui.dp(60)));
        TextView title = ui.headline(event.title(), 32, Color.WHITE);
        title.setGravity(Gravity.CENTER);
        ui.lines(title, 2);
        caption.addView(title);
        TextView when = ui.text(event.tournament + "  ·  " + when(event), 15, IosShelfUi.DIM_TEXT, true);
        when.setGravity(Gravity.CENTER);
        when.setPadding(0, ui.dp(6), 0, 0);
        caption.addView(when);
        hero.addView(caption, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        openOnTap(hero, event);
        return hero;
    }

    private void drawDay(LinearLayout body) {
        body.removeAllViews();
        LocalDate first = today.minusDays(1);
        String[] days = new String[9];
        int index = 0;
        for (int i = 0; i < days.length; i++) {
            LocalDate date = first.plusDays(i);
            days[i] = date.equals(today) ? "Сегодня" : date.format(CHIP);
            if (date.equals(selected)) index = i;
        }
        body.addView(ui.tabs(days, index, true, position -> {
            selected = first.plusDays(position);
            drawDay(body);
        }), new LinearLayout.LayoutParams(-1, ui.dp(48)));
        List<SportsCalendar.Event> matches = calendar.on(selected);
        LinearLayout list = ui.column();
        list.setTag("sports-day-" + selected);
        body.addView(list);
        for (int i = 0; i < Math.min(4, matches.size()); i++) list.addView(row(matches.get(i)));
        if (matches.isEmpty()) {
            TextView empty = ui.text("На эту дату событий в календаре нет", 15, IosShelfUi.SUBTITLE, false);
            empty.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(12));
            list.addView(empty);
        } else if (matches.size() > 4) {
            ui.heading(list, "Все события дня", () -> openList(selected.format(SportsCalendar.DATE), matches, 0), 8, 4);
        }
    }

    private void shelf(LinearLayout parent, List<SportsCalendar.Event> all) {
        if (all.isEmpty()) return;
        int upcoming = SportsCalendar.upcoming(all, today);
        int first = upcoming == all.size() ? Math.max(0, all.size() - 6) : upcoming;
        ui.heading(parent, all.get(0).tournament, () -> openList(all.get(0).tournament, all, first), 20, 12);
        View rail = ui.rail(16, 4, (row, viewport) -> {
            float width = IosContentLayout.peekWidth(viewport, 16, viewport < 520 ? 1 : 2, 8);
            for (int i = first; i < Math.min(first + 8, all.size()); i++) {
                LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(ui.dp(width), -2);
                box.rightMargin = ui.dp(8);
                row.addView(card(all.get(i)), box);
            }
        });
        rail.setTag("sports-rail-" + all.get(0).league);
        parent.addView(rail);
    }

    private LinearLayout card(SportsCalendar.Event event) {
        LinearLayout card = ui.column();
        card.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(14));
        GradientDrawable panel = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{ink(event.league),0xff15151a});
        panel.setCornerRadius(ui.dp(16));
        card.setBackground(panel);
        card.addView(ui.text(event.round, 13, IosShelfUi.DIM_TEXT, true));
        LinearLayout.LayoutParams markBox = new LinearLayout.LayoutParams(-2, ui.dp(44));
        markBox.topMargin = ui.dp(10);
        card.addView(marks(event, 38), markBox);
        TextView title = ui.headline(event.title(), 20, Color.WHITE);
        ui.lines(title, 2);
        title.setMinLines(2);
        card.addView(title);
        card.addView(ui.text(when(event), 14, IosShelfUi.DIM_TEXT, false));
        openOnTap(card, event);
        return card;
    }

    private LinearLayout row(SportsCalendar.Event event) {
        LinearLayout row = ui.row();
        row.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10));
        row.addView(marks(event, 28), new LinearLayout.LayoutParams(ui.dp(68), ui.dp(44)));
        LinearLayout label = ui.column();
        TextView title = ui.text(event.title(), 16, Color.WHITE, true);
        ui.lines(title, 2);
        label.addView(title);
        label.addView(ui.text(event.tournament + "  ·  " + when(event), 13, IosShelfUi.SUBTITLE, false));
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        openOnTap(row, event);
        return row;
    }

    private String when(SportsCalendar.Event event) {
        return event.date.format(SportsCalendar.DATE) + "  ·  " + (event.score.isEmpty() ? event.time() : event.score);
    }

    private void openList(String title, List<SportsCalendar.Event> events, int first) {
        ListView list = new ListView(host);
        list.setTag(title);
        list.setDivider(null);
        list.setBackgroundColor(Color.BLACK);
        list.setClipToPadding(false);
        list.setPadding(0, ui.dp(4), 0, host.chromeClearance());
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return events.size(); }
            @Override public Object getItem(int position) { return events.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View convertView, ViewGroup parent) { return row(events.get(position)); }
        });
        host.push(list);
        list.setSelection(first);
    }

    private void detail(SportsCalendar.Event event) {
        ScrollView page = new ScrollView(host);
        page.setTag(event.title());
        LinearLayout body = ui.column();
        body.setTag("sports-event");
        body.setPadding(ui.dp(16), ui.dp(18), ui.dp(16), host.chromeClearance() + ui.dp(24));
        page.addView(body);
        TextView league = ui.text(event.sport + "  ·  " + event.tournament, 16, IosShelfUi.DIM_TEXT, true);
        body.addView(league);
        LinearLayout.LayoutParams marksBox = new LinearLayout.LayoutParams(-1, ui.dp(120));
        body.addView(marks(event, 80), marksBox);
        TextView title = ui.headline(event.title(), 32, Color.WHITE);
        body.addView(title);
        if (!event.score.isEmpty()) body.addView(ui.headline(event.score, 34, Color.WHITE));
        body.addView(ui.text(event.status(today), 15, IosShelfUi.DIM_TEXT, false));
        detailRow(body, "Дата", event.date.format(DateTimeFormatter.ofPattern("d MMMM yyyy", SportsCalendar.RU)));
        detailRow(body, "Начало", event.time());
        detailRow(body, "Этап", event.round);
        if (!event.venue.isEmpty()) detailRow(body, "Место", event.venue);
        ui.heading(body, "Календарь турнира", () -> {
            try { host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(event.calendarUrl))); }
            catch (ActivityNotFoundException missing) {
                android.widget.Toast.makeText(host, "На устройстве нет браузера", android.widget.Toast.LENGTH_SHORT).show();
            }
        }, 20, 8);
        host.push(page);
    }

    private void detailRow(LinearLayout body, String name, String value) {
        LinearLayout row = ui.row();
        row.setPadding(0, ui.dp(14), 0, ui.dp(14));
        row.addView(ui.text(name, 15, IosShelfUi.SUBTITLE, false), new LinearLayout.LayoutParams(0, -2, 1));
        TextView label = ui.text(value, 15, Color.WHITE, true);
        label.setGravity(Gravity.END);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 2));
        body.addView(row);
        ui.divider(body, 0, 0);
    }

    private LinearLayout marks(SportsCalendar.Event event, int size) {
        LinearLayout marks = ui.row();
        marks.setGravity(Gravity.CENTER);
        addMark(marks, event.first, size, event.second.name.isEmpty());
        if (!event.second.name.isEmpty()) addMark(marks, event.second, size, false);
        return marks;
    }

    private void addMark(LinearLayout row, SportsCalendar.Team team, int size, boolean circuit) {
        if (team.image.isEmpty()) return;
        ImageView mark = image(team.image, ImageView.ScaleType.FIT_CENTER);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(ui.dp(circuit ? size * 1.7f : size), ui.dp(size));
        if (row.getChildCount() > 0) box.leftMargin = ui.dp(5);
        row.addView(mark, box);
    }

    private ImageView image(String asset, ImageView.ScaleType scale) {
        Bitmap bitmap = ART.get(asset);
        if (bitmap == null) {
            try (InputStream input = host.getAssets().open("sports/" + asset)) {
                bitmap = BitmapFactory.decodeStream(input);
                if (bitmap != null) ART.put(asset, bitmap);
            } catch (IOException ignored) { /* The schedule and the team names remain available. */ }
        }
        ImageView image = new ImageView(host);
        image.setScaleType(scale);
        image.setImageBitmap(bitmap);
        return image;
    }

    private void openOnTap(View view, SportsCalendar.Event event) {
        view.setContentDescription(event.title() + ", " + when(event));
        IosShelfUi.pressScale(view, .98f);
        view.setOnClickListener(v -> detail(event));
    }

    private static int ink(String league) {
        switch (league) {
            case "seriea": return 0xff223d68;
            case "bundesliga": return 0xff742629;
            case "nfl": return 0xff183f46;
            default: return 0xff602430;
        }
    }
}
