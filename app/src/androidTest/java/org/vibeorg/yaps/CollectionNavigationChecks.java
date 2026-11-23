package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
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
