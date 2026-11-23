package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Measure the actual header and tab-bar opacity on each attached tab root, including scroll restoration. */
final class ChromeScrollChecks {
    static String run(Instrumentation runner, MainActivity activity) {
        String[] labels = {"Home", "Music", "Cinema", "Books", "Collection"};
        StringBuilder result = new StringBuilder();
        runner.runOnMainSync(() -> verifyHeaderInput(activity));
        result.append("Header receives blank-space taps, its controls remain active, and its gradient tail passes input to content.\n");
        for (int index = 0; index < labels.length; index++) {
            int tab = index;
            // The harness already opened Home. Selecting its active tab starts a scroll-to-top
            // animation, which can undo the next test gesture on a slow frame.
            if (tab != 0) runner.runOnMainSync(() -> activity.showTab(tab));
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
            waitFor(runner, root, scroll, fades, 0, labels[tab]);
            runner.runOnMainSync(() -> scroll.get().scrollTo(0, activity.dp(180)));
            int[] y = new int[1];
            runner.runOnMainSync(() -> y[0] = scroll.get().getScrollY());
            if (y[0] <= 0) throw new AssertionError(labels[tab] + ": fixture did not scroll");
            waitFor(runner, root, scroll, fades, 1, labels[tab]);
            runner.runOnMainSync(() -> scroll.get().scrollTo(0, 0));
            waitFor(runner, root, scroll, fades, 0, labels[tab]);
            result.append(labels[tab]).append(": scroll 0 / ")
                    .append(y[0]).append(" / 0 px; header alpha 0 / 1 / 0, tab bar alpha 1 / 1 / 1\n");
        }
        runner.runOnMainSync(() -> activity.showTab(0));
        return result.toString().trim();
    }

    private static void verifyHeaderInput(MainActivity activity) {
        android.widget.FrameLayout layout = new android.widget.FrameLayout(activity);
        int[] contentTouches = {0}, controlTouches = {0};
        View content = new View(activity);
        content.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) contentTouches[0]++;
            return true;
        });
        layout.addView(content, -1, -1);
        ChromeFade fade = ChromeFade.header(layout, content, 56);
        View button = new View(activity);
        button.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) controlTouches[0]++;
            return true;
        });
        layout.addView(button, 40, 40);
        int spec = View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY);
        layout.measure(spec, spec);
        layout.layout(0, 0, 240, 240);
        for (float opacity : new float[]{0, .5f, 1}) {
            fade.setAlpha(opacity);
            dispatchTap(layout, 20, 20);
            dispatchTap(layout, 100, 30);
            dispatchTap(layout, 100, 80);
        }
        if (contentTouches[0] != 3 || controlTouches[0] != 3)
            throw new AssertionError("Header input routing: content=" + contentTouches[0] + ", buttons=" + controlTouches[0]);
    }

    private static void dispatchTap(View root, int x, int y) {
        long now = SystemClock.uptimeMillis();
        for (int action : new int[]{android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP}) {
            android.view.MotionEvent event = android.view.MotionEvent.obtain(now, now, action, x, y, 0);
            root.dispatchTouchEvent(event);
            event.recycle();
        }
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
                View tabGradient = root.findViewById(R.id.tab_bar_gradient);
                ready[0] = !fades.isEmpty() && tabGradient != null && tabGradient.isLaidOut()
                        && page != null && page.isLaidOut()
                        && (page.canScrollVertically(1) || page.canScrollVertically(-1));
            });
            if (ready[0]) return;
            SystemClock.sleep(45);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError(label + ": scrollable content and both shades did not reach layout");
    }

    private static void find(View view, AtomicReference<ScrollView> scroll, List<ChromeFade> fades) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view instanceof ChromeFade && view.getId() != R.id.tab_bar_gradient) fades.add((ChromeFade) view);
        if (view instanceof ScrollView) scroll.compareAndSet(null, (ScrollView) view);
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) find(group.getChildAt(i), scroll, fades);
    }

    private static void waitFor(Instrumentation runner, View root, AtomicReference<ScrollView> scroll,
                                List<ChromeFade> fades, float target, String label) {
        long deadline = SystemClock.uptimeMillis() + 22000;
        List<Float> actual = new ArrayList<>();
        float[] tabAlpha = {-1};
        int[] scrollY = {-1};
        AtomicInteger commits = new AtomicInteger();
        AtomicBoolean pendingCommit = new AtomicBoolean();
        Runnable committed = () -> { commits.incrementAndGet(); pendingCommit.set(false); };
        boolean hardwareCommits = Build.VERSION.SDK_INT >= 29 && root.isHardwareAccelerated();
        boolean reached;
        do {
            runner.runOnMainSync(() -> {
                if (scroll.get() == null || !scroll.get().isAttachedToWindow()
                        || fades.stream().anyMatch(fade -> !fade.isAttachedToWindow())) {
                    scroll.set(null);
                    fades.clear();
                    find(root, scroll, fades);
                }
                scrollY[0] = scroll.get() == null ? -1 : scroll.get().getScrollY();
                View tabGradient = root.findViewById(R.id.tab_bar_gradient);
                tabAlpha[0] = tabGradient != null && tabGradient.isShown() && tabGradient.getWidth() > 0
                        && tabGradient.getHeight() > 0 && tabGradient.getBackground() != null ? tabGradient.getAlpha() : -1;
                actual.clear();
                for (View shade : fades) actual.add(shade.getAlpha());
                if (hardwareCommits && pendingCommit.compareAndSet(false, true)) {
                    root.getViewTreeObserver().registerFrameCommitCallback(committed);
                }
            });
            reached = tabAlpha[0] >= .99f && !actual.isEmpty() && (target == 0 ? scrollY[0] == 0 : scrollY[0] > 0);
            for (float value : actual) reached &= Math.abs(value - target) <= .01f;
            if (reached || tabAlpha[0] < .99f) break;
            SystemClock.sleep(45);
        } while (SystemClock.uptimeMillis() < deadline);
        if (hardwareCommits) runner.runOnMainSync(() -> root.getViewTreeObserver().unregisterFrameCommitCallback(committed));
        if (!reached) throw new AssertionError(label + ": actual header opacity " + actual + ", expected "
                + target + ", tab bar alpha=" + tabAlpha[0] + " (expected 1), scrollY=" + scrollY[0] + ", observed hardware frame commits="
                + (hardwareCommits ? commits.get() : "unsupported"));
    }

    private ChromeScrollChecks() {}
}
