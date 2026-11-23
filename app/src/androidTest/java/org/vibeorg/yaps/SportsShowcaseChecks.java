package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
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
        for (String league : SportsCalendar.LEAGUES) {
            View strip = waitFor(v -> ("sports-rail-" + league).equals(v.getTag()) && v.getWidth() > 0);
            runner.runOnMainSync(() -> {
                ViewGroup row = (ViewGroup) ((HorizontalScrollView) strip).getChildAt(0);
                check(row.getChildCount() > 0, "nonempty " + league);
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
        runner.runOnMainSync(host::onBackPressed);
        waitFor(v -> v == promo);
        LocalDate tomorrow = LocalDate.now(SportsCalendar.MOSCOW).plusDays(1);
        click(waitFor(text(tomorrow.format(DateTimeFormatter.ofPattern("d MMM", SportsCalendar.RU)))));
        waitFor(v -> ("sports-day-" + tomorrow).equals(v.getTag()));
        View heading = waitFor(v -> v instanceof TextView && "Бундеслига".contentEquals(((TextView)v).getText()));
        click(heading);
        View list = waitFor(v -> v instanceof ListView && "Бундеслига".equals(v.getTag()));
        runner.runOnMainSync(() -> check(((ListView)list).getAdapter().getCount() == data.league("bundesliga").size(),
                "whole tournament schedule"));
        runner.runOnMainSync(host::onBackPressed);
        waitFor(v -> v == promo);
        return data.events.size() + " published fixtures; 4 populated rails; dates, team marks, detail, tournament and back";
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
