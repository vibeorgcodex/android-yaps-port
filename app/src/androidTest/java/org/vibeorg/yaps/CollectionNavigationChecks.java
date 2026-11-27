package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Follows the headings and playlist tabs of the installed activity, including the return paths. */
final class CollectionNavigationChecks {
    static String run(Instrumentation runner, MainActivity host) {
        return new CollectionNavigationChecks(runner, host).run();
    }

    private final Instrumentation runner;
    private final MainActivity host;
    private final List<String> steps = new ArrayList<>();
    private final List<String> measurements = new ArrayList<>();

    private CollectionNavigationChecks(Instrumentation runner, MainActivity host) {
        this.runner = runner;
        this.host = host;
    }

    private String run() {
        runner.runOnMainSync(() -> host.showTab(4));
        orderOnboarding();
        click("Кино");
        service("cinema", "Смотрю", "Буду смотреть", "Покупки");
        click("Буду смотреть");
        table(CollectionPage.LATER);
        back("cinema");
        click("Покупки");
        table(CollectionPage.PURCHASES);
        requireText("Отец");
        back("cinema");
        back(null);
        click("Книги");
        service("books", "Читаю", "Буду читать", "Прочитано");
        runner.runOnMainSync(() -> {
            List<View> cells = new ArrayList<>();
            all(route(), cells);
            int bookCount = 0;
            for (View cell : cells) {
                CharSequence desc = cell.getContentDescription();
                if (desc == null || !desc.toString().contains(", прочитано ")) continue;
                check(desc.toString().matches(".*прочитано [0-9]{1,3} %"), "reading badge " + desc);
                check(cell instanceof ViewGroup && containsPercent(cell), "percentage visible inside the actual book cell");
                bookCount++;
            }
            check(bookCount > 0, "reading shelf has books with visible percentages");
        });
        for (String[] child : new String[][]{{"Читаю", CollectionPage.READING}, {"Буду читать", CollectionPage.TO_READ},
                {"Прочитано", CollectionPage.FINISHED}}) {
            click(child[0]);
            table(child[1]);
            back("books");
        }
        back(null);
        click("Треки");
        awaitRoute("track");
        requireText("Любимые треки");
        runner.runOnMainSync(() -> check(text(route(), "Слушать") != null || text(route(), "Пауза") != null,
                "liked tracks have a playback control"));
        requireDescription("Поделиться");
        runner.runOnMainSync(() -> check(((CollectionPage) route()).hasHero(), "liked tracks cover"));
        back(null);
        click("Плейлисты");
        awaitRoute("playlist");
        requireText("Мои");
        requireText("Любимые");
        requireText("Indie Rock Essentials");
        click("Мои");
        awaitRoute("my_playlists");
        requireText("Старое доброе");
        runner.runOnMainSync(() -> check(text(route(), "Indie Rock Essentials") == null, "liked playlists are absent from My"));
        click("Любимые");
        awaitRoute("playlist");
        runner.runOnMainSync(() -> check(text(route(), "Старое доброе") == null, "own playlists are absent from Liked"));
        back(null);
        runner.runOnMainSync(() -> host.showTab(0));
        return "Collection navigation: " + String.join(", ", steps) + "\n" + String.join("\n", measurements);
    }

    private void orderOnboarding() {
        awaitRoute(null);
        SharedPreferences prefs = host.sessionPreferences("interface");
        String seen = "collection_order_tip_seen";
        String oldOrder = prefs.getString("collection_sections.0", "");
        boolean oldSeen = prefs.getBoolean(seen, false);
        try {
            click("Скачанное");
            prefs.edit().remove(seen).apply();
            click("Любимое");
            awaitRoute(null);
            String tip = "Здесь можно менять порядок блоков";
            awaitVisibleText(tip);
            runner.runOnMainSync(() -> {
                View label = text(route(), tip);
                check(label != null && prefs.getBoolean(seen, false), "eligible account sees reorder hint");
                List<View> tree = new ArrayList<>();
                all(route(), tree);
                ScrollView scroller = null;
                for (View view : tree) if (view instanceof ScrollView) { scroller = (ScrollView) view; break; }
                check(scroller != null, "scrollable collection");
                int[] before = new int[2], after = new int[2];
                label.getLocationOnScreen(before);
                scroller.scrollTo(0, host.dp(120));
                label.getLocationOnScreen(after);
                check(scroller.getScrollY() > 0 && before[1] == after[1], "scroll preserves the anchored hint");
                scroller.scrollTo(0, 0);
            });
            click(tip);
            requireDescription("Готово");
            runner.runOnMainSync(() -> {
                View card = route().findViewWithTag(CollectionView.Section.CINEMA);
                check(card != null && (!android.animation.ValueAnimator.areAnimatorsEnabled()
                        || card.getAnimation() != null), "editable shelves animate while attached");
                host.showTab(3);
                host.showTab(4);
            });
            awaitRoute(null);
            requireDescription("Изменить порядок");
            click("Изменить порядок");
            final View[] oldBlock = new View[1];
            runner.runOnMainSync(() -> oldBlock[0] = route().findViewWithTag(CollectionView.Section.CINEMA));
            click("Готово");
            runner.runOnMainSync(() -> {
                check(oldBlock[0] != null && oldBlock[0].getAnimation() == null && oldBlock[0].getParent() == null,
                        "exiting sort discards the moving block immediately");
                View current = route().findViewWithTag(CollectionView.Section.CINEMA);
                check(current != null && current.getTranslationY() == 0 && current.getAnimation() == null,
                        "only the settled static row remains on screen");
                List<View> views = new ArrayList<>();
                all(current, views);
                check(views.stream().noneMatch(view -> view.getContentDescription() != null
                        && view.getContentDescription().toString().startsWith("Действия ")), "small cover cards have no corner overflow");
            });
            runner.runOnMainSync(() -> check(text(route(), tip) == null
                    && oldOrder.equals(prefs.getString("collection_sections.0", "")),
                    "leaving edit dismisses the hint and preserves the default until a real drag"));
            steps.add("подсказка, прокрутка и выход из редактирования");
        } finally {
            if (oldSeen) prefs.edit().putBoolean(seen, true).apply();
            else prefs.edit().remove(seen).apply();
        }
    }

    private void awaitVisibleText(String label) {
        long deadline = SystemClock.uptimeMillis() + 10000;
        boolean[] shown = {false};
        do {
            runner.runOnMainSync(() -> {
                View view = text(route(), label);
                shown[0] = view != null && view.isShown() && view.getWidth() > 0;
            });
            if (shown[0]) return;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Missing visible collection label: " + label);
    }

    private void service(String name, String... titles) {
        awaitRoute(name);
        for (String title : titles) requireText(title);
        runner.runOnMainSync(() -> {
            List<View> tree = new ArrayList<>();
            all(route(), tree);
            int rails = 0;
            for (View view : tree) if (view instanceof HorizontalScrollView) {
                int index = rails++;
                HorizontalScrollView strip = (HorizontalScrollView) view;
                ViewGroup row = (ViewGroup) strip.getChildAt(0);
                for (int i = 0; i < row.getChildCount(); i++) {
                    View card = row.getChildAt(i);
                    int left = row.getLeft() + card.getLeft() - strip.getScrollX();
                    int peek = strip.getWidth() - left;
                    if (peek <= 0 || peek >= card.getWidth()) continue;
                    check(Math.abs(peek - host.dp(24)) <= Math.max(3, host.dp(2)),
                            name + " / " + titles[index] + " unexpected peek " + peek);
                    measurements.add(titles[index] + ": viewport=" + strip.getWidth() + " px, next cover=" + peek + " px");
                    break;
                }
            }
            check(rails == titles.length, name + " shows " + titles.length + " independent carousels, found " + rails);
        });
    }

    private void table(String target) {
        awaitRoute(target);
        runner.runOnMainSync(() -> {
            List<View> tree = new ArrayList<>();
            all(route(), tree);
            int rows = 0;
            for (View view : tree) {
                CharSequence desc = view.getContentDescription();
                if (desc != null && desc.toString().startsWith("Действия ")) rows++;
            }
            check(rows > 0, target + " contains actionable rows");
        });
    }

    private void back(String target) {
        runner.runOnMainSync(host::onBackPressed);
        awaitRoute(target);
    }

    private void requireText(String title) {
        runner.runOnMainSync(() -> check(text(route(), title) != null, "missing " + title));
    }

    private void requireDescription(String title) {
        runner.runOnMainSync(() -> {
            List<View> views = new ArrayList<>();
            all(route(), views);
            check(views.stream().anyMatch(view -> title.contentEquals(view.getContentDescription() == null ? "" :
                    view.getContentDescription())), "missing control " + title);
        });
    }

    private void click(String title) {
        runner.runOnMainSync(() -> {
            View view = text(route(), title);
            if (view == null) {
                List<View> tree = new ArrayList<>();
                all(route(), tree);
                view = tree.stream().filter(candidate -> title.equals(candidate.getContentDescription()))
                        .findFirst().orElse(null);
            }
            while (view != null && !view.isClickable()) {
                view = view.getParent() instanceof View ? (View) view.getParent() : null;
            }
            check(view != null && view.performClick(), "cannot open " + title);
        });
        steps.add(title);
    }

    private View route() {
        ViewGroup screen = host.findViewById(R.id.main_content);
        return screen.getChildAt(screen.getChildCount() - 1);
    }

    private void awaitRoute(String expected) {
        long until = SystemClock.uptimeMillis() + 10000;
        boolean[] ready = {false};
        do {
            runner.runOnMainSync(() -> {
                View root = route();
                ready[0] = root != null && root.isLaidOut() && (expected == null ? root instanceof CollectionView
                        : expected.equals(root.getTag(R.id.collection_route)));
            });
            if (ready[0]) return;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < until);
        throw new AssertionError("Missing laid-out collection route " + expected);
    }

    private static boolean containsPercent(View root) {
        List<View> tree = new ArrayList<>();
        all(root, tree);
        for (View view : tree) if (view instanceof TextView && ((TextView) view).getText().toString().endsWith("%")) return true;
        return false;
    }

    private static View text(View root, String title) {
        List<View> tree = new ArrayList<>();
        all(root, tree);
        for (View view : tree) if (view instanceof TextView && title.contentEquals(((TextView) view).getText())) return view;
        return null;
    }

    private static void all(View root, List<View> target) {
        target.add(root);
        if (!(root instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) root;
        for (int i = 0; i < group.getChildCount(); i++) all(group.getChildAt(i), target);
    }

    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }
}
