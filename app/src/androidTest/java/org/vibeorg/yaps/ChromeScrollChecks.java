package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Measure the actual header and tab-bar opacity on each attached tab root, including scroll restoration. */
final class ChromeScrollChecks {
    static String run(Instrumentation runner, MainActivity activity) {
        String[] labels = {"Home", "Music", "Cinema", "Books", "Collection"};
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < labels.length; index++) {
            int tab = index;
            runner.runOnMainSync(() -> activity.showTab(tab));
            View root = activity.getWindow().getDecorView();
            if (index == 1) {
                runner.runOnMainSync(() -> {
                    ArrayList<View> matches = new ArrayList<>();
                    root.findViewsWithText(matches, "Для вас", View.FIND_VIEWS_WITH_TEXT);
                    for (View pill : matches) {
                        if (pill.isShown() && pill instanceof TextView
                                && "Для вас".contentEquals(((TextView) pill).getText()) && pill.performClick()) return;
                    }
                    throw new AssertionError("Music filter was not selectable");
                });
            }
            AtomicReference<ScrollView> scroll = new AtomicReference<>();
            List<ChromeFade> fades = new ArrayList<>();
            waitForLayout(runner, root, scroll, fades, labels[tab]);
            runner.runOnMainSync(() -> scroll.get().scrollTo(0, 0));
            waitFor(runner, fades, 0, labels[tab]);
            runner.runOnMainSync(() -> scroll.get().scrollTo(0, activity.dp(180)));
            int[] y = new int[1];
            runner.runOnMainSync(() -> y[0] = scroll.get().getScrollY());
            if (y[0] <= 0) throw new AssertionError(labels[tab] + ": fixture did not scroll");
            waitFor(runner, fades, 1, labels[tab]);
            runner.runOnMainSync(() -> scroll.get().scrollTo(0, 0));
            waitFor(runner, fades, 0, labels[tab]);
            result.append(labels[tab]).append(": ").append(fades.size()).append(" shades at 0 / ")
                    .append(y[0]).append(" / 0 px; opacity 0 / 1 / 0\n");
        }
        runner.runOnMainSync(() -> activity.showTab(0));
        return result.toString().trim();
    }

    private static void waitForLayout(Instrumentation runner, View root, AtomicReference<ScrollView> scroll,
                                      List<ChromeFade> fades, String label) {
        long deadline = SystemClock.uptimeMillis() + 10000;
        boolean[] ready = {false};
        do {
            runner.runOnMainSync(() -> {
                scroll.set(null);
                fades.clear();
                find(root, scroll, fades);
                ScrollView page = scroll.get();
                ready[0] = fades.size() >= 2 && page != null && page.isLaidOut()
                        && (page.canScrollVertically(1) || page.canScrollVertically(-1));
            });
            if (ready[0]) return;
            SystemClock.sleep(45);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError(label + ": scrollable content and both shades did not reach layout");
    }

    private static void find(View view, AtomicReference<ScrollView> scroll, List<ChromeFade> fades) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view instanceof ChromeFade) fades.add((ChromeFade) view);
        if (view instanceof ScrollView) scroll.compareAndSet(null, (ScrollView) view);
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) find(group.getChildAt(i), scroll, fades);
    }

    private static void waitFor(Instrumentation runner, List<ChromeFade> fades, float target, String label) {
        long deadline = SystemClock.uptimeMillis() + 6000;
        List<Float> actual = new ArrayList<>();
        do {
            runner.runOnMainSync(() -> {
                actual.clear();
                for (View shade : fades) actual.add(shade.getAlpha());
            });
            boolean reached = true;
            for (float value : actual) reached &= Math.abs(value - target) <= .01f;
            if (reached) return;
            SystemClock.sleep(45);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError(label + ": actual shade opacity " + actual + ", expected " + target);
    }

    private ChromeScrollChecks() {}
}
