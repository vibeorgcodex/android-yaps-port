package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.text.Layout;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Predicate;

final class SportsShowcaseChecks {
    private final MainActivity host;
    private final Instrumentation runner;

    static String run(Instrumentation runner, MainActivity host) {
        return new SportsShowcaseChecks(runner, host).run();
    }

    private SportsShowcaseChecks(Instrumentation runner, MainActivity host) {
        this.runner = runner;
        this.host = host;
    }

    private String run() {
        SportsCalendar data = SportsCalendar.get(host);
        LocalDate release = LocalDate.of(2026, 11, 23);
        List<SportsCalendar.Event> fixtures = data.on(release);
        check(fixtures.stream().anyMatch(e -> e.first.name.equals("Монца") && e.second.name.equals("Фиорентина")
                && e.time().equals("20:30 мск")), "Italian evening kickoff in Moscow");
        check(data.on(release.plusDays(1)).stream().anyMatch(e -> e.first.name.equals("Цинциннати Бенгалс")
                && e.second.name.equals("Вашингтон Коммандерс") && e.time().equals("04:15 мск")),
                "American game correctly falls on next calendar day");
        check(data.on(LocalDate.of(2026, 11, 29)).stream().anyMatch(e -> e.first.name.equals("Гран-при Катара")
                && e.time().equals("19:00 мск")), "real Qatar race time");
        for (SportsCalendar.Event event : data.events) {
            check(!event.first.name.isEmpty() && !event.first.image.isEmpty(), "team or circuit mark for " + event.title());
            if (!event.second.name.isEmpty()) check(!event.second.image.isEmpty(), "second crest " + event.title());
            if ("Завершён".equals(event.status(release))) check(!event.score.isEmpty(), "finished status requires result");
        }
        runner.runOnMainSync(() -> host.showTab(2));
        click(waitFor(text("Спорт")));
        View promo = waitFor(v -> "sports-promo".equals(v.getTag()) && v.getWidth() > 0);
        ViewGroup body = (ViewGroup) promo.getParent();
        View tv = waitFor(v -> "sports-rail-tv".equals(v.getTag()) && v.getWidth() > 0);
        View upcoming = waitFor(v -> "sports-rail-upcoming".equals(v.getTag()) && v.getWidth() > 0);
        View serieA = waitFor(v -> "sports-rail-seriea".equals(v.getTag()) && v.getWidth() > 0);
        View caption = waitFor(v -> "sports-promo-caption".equals(v.getTag()));
        runner.runOnMainSync(() -> {
            check(body.indexOfChild(promo) < body.indexOfChild(tv) && body.indexOfChild(tv) < body.indexOfChild(upcoming)
                    && body.indexOfChild(upcoming) < body.indexOfChild(serieA), "hero / television / events / league hierarchy");
            check((((LinearLayout) caption).getGravity() & Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK) == Gravity.START,
                    "promo is aligned with the leading screen inset");
            SportsCalendar.Event feature = data.feature(LocalDate.now(SportsCalendar.MOSCOW));
            TextView teams = caption.findViewWithTag("sports-promo-teams");
            TextView time = caption.findViewWithTag("sports-promo-time");
            TextView tournament = caption.findViewWithTag("sports-promo-tournament");
            ViewGroup crests = caption.findViewWithTag("sports-promo-marks");
            Layout layout = teams.getLayout();
            check(layout != null && layout.getLineCount() == 2, "both opponents get one rendered line each");
            String expectedTitle = feature.first.name + "\n" + feature.second.name;
            check(expectedTitle.contentEquals(teams.getText()) && layout.getLineStart(1) == feature.first.name.length() + 1
                    && layout.getLineEnd(1) == expectedTitle.length()
                    && layout.getEllipsisCount(0) + layout.getEllipsisCount(1) == 0, "neither opponent is clipped or wrapped mid-word");
            check(time.getLayout().getLineCount() == 1 && time.getLayout().getEllipsisCount(0) == 0
                    && time.getLayout().getLineEnd(0) == time.length()
                    && time.getLayout().getLineWidth(0) <= time.getWidth(), "complete date and published time fit");
            View header = host.findViewById(R.id.service_top_nav);
            int[] navAt = new int[2], tournamentAt = new int[2];
            header.getLocationOnScreen(navAt);
            tournament.getLocationOnScreen(tournamentAt);
            check(tournamentAt[1] >= navAt[1] + header.getHeight() + host.dp(4),
                    "the service filter bar clears the tournament caption at compact width");
            check(tournament.getWidth() >= host.dp(160) && tournament.getEllipsize() != null,
                    "the tournament retains enough space with end ellipsis for a longer name");
            check(crests.getChildCount() == 2 && crests.getChildAt(0).getBackground() != null
                    && crests.getChildAt(1).getRight() <= crests.getWidth(), "both actual crests fit on contrasting badges");
            check(promo.getContentDescription().toString().startsWith(data.feature(LocalDate.now(SportsCalendar.MOSCOW)).title()),
                    "promo names the actual scheduled participants");
            check(((ViewGroup)((HorizontalScrollView)tv).getChildAt(0)).getChildCount() == data.television.channels.size(),
                    "every channel has an actual schedule entry");
            check(((ViewGroup)((HorizontalScrollView)upcoming).getChildAt(0)).getChildCount() >= 5, "at least five upcoming events");
        });
        String landingFrame = capture("showcase");
        SportsTvGuide.Channel channel = data.television.channels.get(0);
        SportsTvGuide.Slot slot = channel.programmes.get(1);
        check(channel.index(slot.start) == 1 && slot.onAir(slot.start) && !slot.onAir(slot.end),
                "half-open broadcast intervals switch at the exact boundary");
        check(channel.index(Long.MAX_VALUE) == channel.programmes.size() - 1 && !slot.onAir(Long.MAX_VALUE),
                "an expired schedule never produces an on-air marker");
        check("В эфире телеканалов".equals(data.television.titleAt(slot.start))
                && "Программа телеканалов".equals(data.television.titleAt(Long.MAX_VALUE)), "dated and current guide headings");
        click(waitFor(v -> ("sports-channel-" + channel.id).equals(v.getTag())));
        View tvList = waitFor(v -> v instanceof ListView && channel.name.equals(v.getTag()));
        runner.runOnMainSync(() -> check(((ListView)tvList).getAdapter().getCount() == channel.programmes.size(),
                "all verified slots open in the selected channel's programme"));
        String guideFrame = capture("guide");
        runner.runOnMainSync(host::onBackPressed);
        waitFor(v -> v == promo);
        String eventsHeading = LocalDate.now(SportsCalendar.MOSCOW).isAfter(data.events.get(data.events.size() - 1).date)
                ? "События сезона" : "Ближайшие события";
        click(waitFor(text(eventsHeading)));
        View featuredList = waitFor(v -> v instanceof ListView && eventsHeading.equals(v.getTag()));
        runner.runOnMainSync(() -> check(((ListView)featuredList).getAdapter().getCount() == data.events.size(),
                "upcoming expands to the entire multi-league listing"));
        runner.runOnMainSync(host::onBackPressed);
        waitFor(v -> v == promo);
        for (String league : SportsCalendar.LEAGUES) {
            View strip = waitFor(v -> ("sports-rail-" + league).equals(v.getTag()) && v.getWidth() > 0);
            runner.runOnMainSync(() -> {
                ViewGroup row = (ViewGroup) ((HorizontalScrollView) strip).getChildAt(0);
                check(row.getChildCount() >= 5, "at least five fixture cards in " + league);
                if (row.getChildCount() > 1) {
                    int peek = strip.getWidth() - row.getChildAt(1).getLeft();
                    if (host.getResources().getConfiguration().screenWidthDp < 520)
                        check(Math.abs(peek - host.dp(24)) <= 2, "24 dp next card peek for " + league);
                }
            });
        }
        click(promo);
        waitFor(v -> "sports-event".equals(v.getTag()));
        waitFor(text("Календарь турнира"));
        ViewGroup detailMarks = (ViewGroup) waitFor(v -> "sports-detail-marks".equals(v.getTag()));
        runner.runOnMainSync(() -> {
            check(detailMarks.getChildCount() == 2, "event page has both participants");
            for (int i = 0; i < detailMarks.getChildCount(); i++) {
                View mark = detailMarks.getChildAt(i);
                check(mark.getWidth() >= host.dp(64) && mark.getBackground() instanceof android.graphics.drawable.GradientDrawable
                        && mark.getPaddingLeft() > 0, "each detail crest is separated from the page with a contrasting plate");
            }
        });
        String eventFrame = capture("event");
        runner.runOnMainSync(host::onBackPressed);
        waitFor(v -> v == promo);
        LocalDate tomorrow = LocalDate.now(SportsCalendar.MOSCOW).plusDays(1);
        click(waitFor(text(tomorrow.format(DateTimeFormatter.ofPattern("d MMM", SportsCalendar.RU)))));
        waitFor(v -> ("sports-day-" + tomorrow).equals(v.getTag()));
        View heading = waitFor(v -> {
            if (!(v instanceof TextView) || !"Бундеслига".contentEquals(((TextView)v).getText())) return false;
            View ancestor = v;
            while (ancestor != null && !ancestor.isClickable())
                ancestor = ancestor.getParent() instanceof View ? (View) ancestor.getParent() : null;
            return ancestor != null && !(ancestor instanceof FrameLayout);
        });
        click(heading);
        View list = waitFor(v -> v instanceof ListView && "Бундеслига".equals(v.getTag()));
        runner.runOnMainSync(() -> check(((ListView)list).getAdapter().getCount() == data.league("bundesliga").size(),
                "whole tournament schedule"));
        runner.runOnMainSync(host::onBackPressed);
        waitFor(v -> v == promo);
        return data.events.size() + " published fixtures; 7 scheduled channels; promo / television / events / league order, 5+ cards on six rails, broadcast boundaries, guide, calendar, details and back"
                + "\n" + landingFrame + "\n" + guideFrame + "\n" + eventFrame;
    }

    private String capture(String name) {
        try { return ScreenCapture.save(runner, "sports", name); }
        catch (java.io.IOException failure) { throw new AssertionError("Failed to capture sports " + name, failure); }
    }

    private Predicate<View> text(String value) {
        return v -> v instanceof TextView && value.contentEquals(((TextView) v).getText());
    }

    private void click(View target) {
        runner.runOnMainSync(() -> {
            View v = target;
            while (v != null && !v.isClickable()) v = v.getParent() instanceof View ? (View) v.getParent() : null;
            check(v != null && v.performClick(), "control has a click action");
        });
    }

    private View waitFor(Predicate<View> condition) {
        long deadline = SystemClock.uptimeMillis() + 15000;
        View[] result = {null};
        do {
            runner.runOnMainSync(() -> result[0] = find(host.getWindow().getDecorView(), condition));
            if (result[0] != null) return result[0];
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Sports view did not appear");
    }

    private View find(View view, Predicate<View> match) {
        if (match.test(view)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = find(group.getChildAt(i), match);
                if (child != null) return child;
            }
        }
        return null;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
