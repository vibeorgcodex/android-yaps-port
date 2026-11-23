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
    private static final LruCache<String, Bitmap> ART = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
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
        SportsCalendar.Event feature = calendar.feature(today);
        int screen = host.getResources().getConfiguration().screenWidthDp;
        body.addView(hero(feature), new LinearLayout.LayoutParams(-1, ui.dp(Math.min(420, Math.max(350, screen * .85f)))));
        tvShelf(body);
        List<SportsCalendar.Event> events = calendar.events;
        String eventsHeading = today.isAfter(events.get(events.size() - 1).date) ? "События сезона" : "Ближайшие события";
        eventShelf(body, eventsHeading, "upcoming", events, true);
        for (String league : SportsCalendar.LEAGUES) {
            List<SportsCalendar.Event> fixtures = calendar.league(league);
            eventShelf(body, fixtures.get(0).tournament, league, fixtures, false);
            if (league.equals("seriea")) {
                ui.heading(body, "Расписание", null, 24, 10);
                LinearLayout daily = ui.column();
                body.addView(daily);
                drawDay(daily);
            }
        }
    }

    private FrameLayout hero(SportsCalendar.Event event) {
        FrameLayout hero = new FrameLayout(host);
        hero.setTag("sports-promo");
        hero.setBackgroundColor(Color.BLACK);
        ImageView surface = image("poster-" + event.league + ".webp", ImageView.ScaleType.CENTER_CROP);
        surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        hero.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        overlay(hero, GradientDrawable.Orientation.TOP_BOTTOM, 0x99000000, 0x00000000, 0x19000000, 0xb3000000, Color.BLACK);
        LinearLayout caption = ui.column();
        caption.setTag("sports-promo-caption");
        caption.setGravity(Gravity.START);
        caption.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(12));
        TextView tournament = ui.text(event.sport + "  ·  " + event.tournament, 14, IosShelfUi.DIM_TEXT, true);
        tournament.setTag("sports-promo-tournament");
        ui.lines(tournament, 1);
        caption.addView(tournament);
        LinearLayout emblems = marks(event, 29);
        emblems.setTag("sports-promo-marks");
        LinearLayout.LayoutParams emblemsBox = new LinearLayout.LayoutParams(-2, ui.dp(33));
        emblemsBox.topMargin = ui.dp(8);
        caption.addView(emblems, emblemsBox);
        TextView title = ui.headline(event.first.name + (event.second.name.isEmpty() ? "" : "\n" + event.second.name), 34, Color.WHITE);
        title.setTag("sports-promo-teams");
        ui.lines(title, 2);
        title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        title.setAutoSizeTextTypeUniformWithConfiguration(18, 34, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        caption.addView(title, new LinearLayout.LayoutParams(-1, ui.dp(80)));
        TextView when = ui.text(when(event), 15, IosShelfUi.DIM_TEXT, true);
        when.setTag("sports-promo-time");
        when.setPadding(0, ui.dp(4), 0, ui.dp(10));
        caption.addView(when);
        TextView more = ui.text(event.second.name.isEmpty() ? "О событии" : "О матче", 14, Color.BLACK, true);
        more.setGravity(Gravity.CENTER);
        more.setBackground(pill(Color.WHITE, 20));
        caption.addView(more, new LinearLayout.LayoutParams(ui.dp(102), ui.dp(36)));
        // A wrap-content column with match-parent labels otherwise collapses to the fixed button width.
        FrameLayout.LayoutParams captionBox = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.START);
        captionBox.rightMargin = ui.dp(Math.min(150, host.getResources().getConfiguration().screenWidthDp * .20f));
        hero.addView(caption, captionBox);
        openOnTap(hero, event);
        return hero;
    }

    private GradientDrawable pill(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(ui.dp(radius));
        return shape;
    }

    private void overlay(FrameLayout parent, GradientDrawable.Orientation direction, int... stops) {
        View layer = new View(host);
        layer.setBackground(new GradientDrawable(direction, stops));
        layer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        parent.addView(layer, new FrameLayout.LayoutParams(-1, -1));
    }

    private void tvShelf(LinearLayout parent) {
        ui.heading(parent, calendar.television.titleAt(System.currentTimeMillis() / 1000L), this::channelsPage, 16, 10);
        View rail = ui.rail(16, 2, (row, viewport) -> {
            float width = IosContentLayout.peekWidth(viewport, 16, viewport < 360 ? 1 : viewport < 640 ? 2 : 3, 8);
            for (SportsTvGuide.Channel channel : calendar.television.channels) {
                row.addView(channelCard(channel, width), railBox(width));
            }
        });
        rail.setTag("sports-rail-tv");
        parent.addView(rail);
    }

    private LinearLayout.LayoutParams railBox(float width) {
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(ui.dp(width), -2);
        box.rightMargin = ui.dp(8);
        return box;
    }

    private void channelsPage() {
        ScrollView page = new ScrollView(host);
        page.setTag(calendar.television.titleAt(System.currentTimeMillis() / 1000L));
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), host.chromeClearance());
        page.addView(body);
        for (SportsTvGuide.Channel channel : calendar.television.channels) {
            LinearLayout row = ui.row();
            row.setPadding(0, ui.dp(10), 0, ui.dp(10));
            row.addView(image(channel.image, ImageView.ScaleType.FIT_CENTER), new LinearLayout.LayoutParams(ui.dp(66), ui.dp(40)));
            LinearLayout caption = ui.column();
            caption.setPadding(ui.dp(12), 0, 0, 0);
            row.addView(caption);
            caption.addView(ui.text(channel.name, 17, Color.WHITE, true));
            SportsTvGuide.Slot programme = channel.programmes.get(channel.index(System.currentTimeMillis() / 1000L));
            caption.addView(ui.text(programme.title, 14, IosShelfUi.DIM_TEXT, false));
            row.setOnClickListener(v -> channelPage(channel));
            IosShelfUi.pressScale(row, .98f);
            body.addView(row);
            ui.divider(body, 0, 0);
        }
        host.push(page);
    }

    private LinearLayout channelCard(SportsTvGuide.Channel channel, float width) {
        LinearLayout card = ui.column();
        card.setTag("sports-channel-" + channel.id);
        FrameLayout face = new FrameLayout(host);
        int tint = channel.id.equals("kxl") ? 0xff193c65 : channel.id.equals("match-premier") ? 0xff383745 : 0xff25272f;
        face.setBackground(pill(tint, 12));
        face.setClipToOutline(true);
        card.addView(face, new LinearLayout.LayoutParams(-1, ui.dp(Math.min(width * .56f, 136))));
        ImageView mark = image(channel.image, ImageView.ScaleType.FIT_CENTER);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        face.addView(mark, new FrameLayout.LayoutParams(ui.dp(Math.min(98, width * .64f)), ui.dp(40), Gravity.CENTER));
        View track = new View(host);
        track.setBackgroundColor(0x4dffffff);
        FrameLayout.LayoutParams trackBox = new FrameLayout.LayoutParams(-1, ui.dp(3), Gravity.BOTTOM);
        trackBox.setMargins(ui.dp(8), 0, ui.dp(8), ui.dp(7));
        face.addView(track, trackBox);
        View progress = new View(host);
        progress.setBackgroundColor(0xffed4c3a);
        FrameLayout.LayoutParams played = new FrameLayout.LayoutParams(0, ui.dp(3), Gravity.BOTTOM | Gravity.START);
        played.setMargins(ui.dp(8), 0, 0, ui.dp(7));
        face.addView(progress, played);
        TextView title = ui.text("", 15, Color.WHITE, true);
        title.setPadding(0, ui.dp(7), 0, 0);
        ui.lines(title, 2);
        title.setMinLines(2);
        card.addView(title);
        TextView time = ui.text("", 12, IosShelfUi.SUBTITLE, false);
        ui.lines(time, 2);
        card.addView(time);
        Runnable bind = new Runnable() {
            @Override public void run() {
                long now = System.currentTimeMillis() / 1000L;
                SportsTvGuide.Slot slot = channel.programmes.get(channel.index(now));
                boolean onAir = slot.onAir(now);
                title.setText(slot.title);
                time.setText((onAir ? channel.name : slot.day()) + "  ·  " + slot.interval());
                track.setVisibility(onAir ? View.VISIBLE : View.GONE);
                progress.setVisibility(onAir ? View.VISIBLE : View.GONE);
                if (onAir) {
                    played.width = Math.round((ui.dp(width) - ui.dp(16)) * (now - slot.start) / (float)(slot.end - slot.start));
                    progress.setLayoutParams(played);
                }
                card.setContentDescription(channel.name + ", " + slot.title + ", " + slot.day() + ", " + slot.interval());
                if (card.isAttachedToWindow()) card.postDelayed(this, 60000 - System.currentTimeMillis() % 60000);
            }
        };
        bind.run();
        card.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { card.post(bind); }
            @Override public void onViewDetachedFromWindow(View v) { card.removeCallbacks(bind); }
        });
        card.setOnClickListener(v -> channelPage(channel));
        IosShelfUi.pressScale(card, .98f);
        return card;
    }

    private void channelPage(SportsTvGuide.Channel channel) {
        ListView list = new ListView(host);
        list.setTag(channel.name);
        list.setDivider(null);
        list.setPadding(ui.dp(16), ui.dp(4), ui.dp(16), host.chromeClearance());
        list.setClipToPadding(false);
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return channel.programmes.size(); }
            @Override public Object getItem(int i) { return channel.programmes.get(i); }
            @Override public long getItemId(int i) { return channel.programmes.get(i).start; }
            @Override public View getView(int i, View reused, ViewGroup parent) {
                SportsTvGuide.Slot slot = channel.programmes.get(i);
                LinearLayout row = ui.column();
                row.setPadding(0, ui.dp(10), 0, ui.dp(10));
                row.addView(ui.text(slot.day() + "  ·  " + slot.interval(), 14, IosShelfUi.SUBTITLE, false));
                row.addView(ui.text(slot.title, 17, Color.WHITE, true));
                return row;
            }
        });
        host.push(list);
        list.setSelection(channel.index(System.currentTimeMillis() / 1000L));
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

    private void eventShelf(LinearLayout parent, String title, String id, List<SportsCalendar.Event> fixtures, boolean mixed) {
        List<SportsCalendar.Event> window = SportsCalendar.window(fixtures, today, 8);
        int first = Math.min(fixtures.size() - 1, SportsCalendar.upcoming(fixtures, today));
        ui.heading(parent, title, () -> openList(title, fixtures, first), 22, 10);
        View rail = ui.rail(16, 4, (row, viewport) -> {
            float width = IosContentLayout.peekWidth(viewport, 16, viewport < 520 ? 1 : 2, 8);
            for (SportsCalendar.Event event : window) row.addView(card(event, width, mixed), railBox(width));
        });
        rail.setTag("sports-rail-" + id);
        parent.addView(rail);
    }

    private LinearLayout card(SportsCalendar.Event event, float width, boolean mixed) {
        LinearLayout card = ui.column();
        FrameLayout panel = new FrameLayout(host);
        panel.setBackground(pill(ink(event.league), 15));
        panel.setClipToOutline(true);
        int height = Math.round(Math.min(172, width * (mixed ? .49f : .46f)));
        card.addView(panel, new LinearLayout.LayoutParams(-1, ui.dp(height)));
        if (mixed) {
            ImageView illustration = image("poster-" + event.league + ".webp", ImageView.ScaleType.CENTER_CROP);
            panel.addView(illustration, new FrameLayout.LayoutParams(-1, -1));
            overlay(panel, GradientDrawable.Orientation.LEFT_RIGHT, 0xb3000000, 0x66000000, 0x00000000);
        } else {
            overlay(panel, GradientDrawable.Orientation.TL_BR, ink(event.league), Color.rgb(22, 24, 32));
        }
        TextView stage = ui.text(mixed ? event.tournament : event.round, 13, Color.WHITE, true);
        stage.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), 0);
        panel.addView(stage, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));
        FrameLayout.LayoutParams markBox = new FrameLayout.LayoutParams(-2, ui.dp(52),
                mixed ? Gravity.CENTER_VERTICAL | Gravity.START : Gravity.CENTER);
        if (mixed) markBox.leftMargin = ui.dp(12);
        panel.addView(marks(event, mixed ? 42 : 48), markBox);
        TextView date = ui.text(when(event), 13, IosShelfUi.DIM_TEXT, true);
        date.setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(9));
        panel.addView(date, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START));
        TextView title = ui.headline(event.title(), 18, Color.WHITE);
        title.setPadding(0, ui.dp(6), 0, 0);
        ui.lines(title, 2);
        card.addView(title);
        card.addView(ui.text(mixed ? event.round : event.sport + "  ·  " + event.tournament, 14, IosShelfUi.SUBTITLE, false));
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
        LinearLayout participants = marks(event, 80);
        participants.setTag("sports-detail-marks");
        body.addView(participants, marksBox);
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
        if (!circuit) {
            int padding = ui.dp(Math.max(3, size * .13f));
            mark.setPadding(padding, padding, padding, padding);
            GradientDrawable plate = pill(team.darkPlate ? 0xff38414e : 0xfff4f4f4, size);
            plate.setStroke(Math.max(1, ui.dp(.7f)), team.darkPlate ? 0xff718092 : 0xffb9c0c8);
            mark.setBackground(plate);
        }
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(ui.dp(circuit ? size * 1.7f : size), ui.dp(size));
        if (row.getChildCount() > 0) box.leftMargin = ui.dp(5);
        row.addView(mark, box);
    }

    private ImageView image(String asset, ImageView.ScaleType scale) {
        Bitmap bitmap = ART.get(asset);
        if (bitmap == null) {
            try (InputStream input = StockArtwork.open(host, "sports/" + asset)) {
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
