package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Measures the installed Home feed during reversals, pointer handoff and native scrolling. */
final class HomeScrollChecks {
    static String run(Instrumentation runner, MainActivity host) {
        HomeView home = main(runner, () -> {
            View child = host.findViewById(R.id.home_lumen);
            while (!(child instanceof HomeView)) child = (View) child.getParent();
            return (HomeView) child;
        });
        ScrollView feed = main(runner, () -> (ScrollView) home.getChildAt(0));
        ChromeFade fade = main(runner, () -> {
            for (int i = 0; i < home.getChildCount(); i++) if (home.getChildAt(i) instanceof ChromeFade)
                return (ChromeFade) home.getChildAt(i);
            throw new AssertionError("Missing Home header fade");
        });
        if (main(runner, fade::getHeight) < host.dp(56 + 148)) throw new AssertionError("Home fade ends too early");
        for (int offset : new int[]{0, 16, 40, 80, 120, 160, 120, 40, 0}) {
            runner.runOnMainSync(() -> feed.scrollTo(0, host.dp(offset)));
            double target = HomePolicy.headerOpacity(offset);
            await(runner, () -> Math.abs(fade.getAlpha() - target) < .012, "header at " + offset + " dp");
        }

        View recent = main(runner, () -> home.findViewById(R.id.recent_row));
        if (recent == null) throw new AssertionError("QA profile has no Recently carousel");
        runner.runOnMainSync(() -> recent.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE.getId(), null));
        await(runner, () -> Math.abs(recent.getHeight() - host.dp(68)) <= 1, "collapsed rail");
        float x = home.getWidth() * .38f, y = home.getHeight() * .45f;
        long down = SystemClock.uptimeMillis();
        single(runner, home, down, MotionEvent.ACTION_DOWN, x, y);
        int peak = 0;
        for (int delta : new int[]{36, 86, 14, -15, 43, -12, 40, -14, 38, -15}) {
            single(runner, home, down, MotionEvent.ACTION_MOVE, x, y + host.dp(delta));
            int offset = main(runner, feed::getScrollY);
            if (Math.abs(offset - host.dp(Math.max(0, -delta))) > host.dp(2)) {
                throw new AssertionError("Recently reversal " + delta + " dp moved feed to " + offset + " px");
            }
            peak = Math.max(peak, offset);
        }
        single(runner, home, down, MotionEvent.ACTION_UP, x, y - host.dp(15));
        int released = main(runner, feed::getScrollY);
        SystemClock.sleep(420);
        int drift = Math.abs(main(runner, feed::getScrollY) - released);
        if (drift > host.dp(1)) throw new AssertionError("Release flung a previously captured drag by " + drift + " px");

        runner.runOnMainSync(() -> feed.scrollTo(0, 0));
        down = SystemClock.uptimeMillis();
        single(runner, home, down, MotionEvent.ACTION_DOWN, x, y);
        single(runner, home, down, MotionEvent.ACTION_MOVE, x, y + host.dp(72));
        single(runner, home, down, MotionEvent.ACTION_CANCEL, x, y + host.dp(72));
        down = SystemClock.uptimeMillis();
        single(runner, home, down, MotionEvent.ACTION_DOWN, x, y);
        single(runner, home, down, MotionEvent.ACTION_MOVE, x, y + host.dp(90));
        float secondY = Math.max(host.dp(8), y - host.dp(170));
        two(runner, home, down, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                x, y + host.dp(90), secondY);
        two(runner, home, down, MotionEvent.ACTION_POINTER_UP, x, y + host.dp(90), secondY);
        // Pointer 8 remains after pointer 0 leaves. Its screen position is deliberately far away.
        pointer(runner, home, down, MotionEvent.ACTION_MOVE, x, secondY + host.dp(16), 8);
        pointer(runner, home, down, MotionEvent.ACTION_UP, x, secondY + host.dp(16), 8);
        SystemClock.sleep(360);
        if (main(runner, feed::getScrollY) > host.dp(1)) throw new AssertionError("Pointer handoff jumped up the page");

        runner.runOnMainSync(() -> feed.scrollTo(0, host.dp(240)));
        down = SystemClock.uptimeMillis();
        single(runner, home, down, MotionEvent.ACTION_DOWN, x, y);
        for (int delta : new int[]{-16, -45, -68, -84}) single(runner, home, down, MotionEvent.ACTION_MOVE, x, y + host.dp(delta));
        single(runner, home, down, MotionEvent.ACTION_CANCEL, x, y - host.dp(84));
        if (main(runner, feed::getScrollY) < host.dp(280)) throw new AssertionError("Native vertical scrolling did not resume");
        runner.runOnMainSync(() -> {
            recent.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE.getId(), null);
            feed.scrollTo(0, 0);
        });
        return "Home fade sampled at 9 offsets, 10 rapid reversals peaked at " + peak
                + " px, release drift " + drift + " px; cancel, two-finger handoff and native scrolling passed";
    }

    private static void single(Instrumentation runner, HomeView home, long down, int action, float x, float y) {
        pointer(runner, home, down, action, x, y, 0);
    }

    private static void pointer(Instrumentation runner, HomeView home, long down, int action, float x, float y, int id) {
        dispatch(runner, home, down, action, new int[]{id}, new float[]{x}, new float[]{y});
    }

    private static void two(Instrumentation runner, HomeView home, long down, int action, float x, float y, float secondY) {
        dispatch(runner, home, down, action, new int[]{0, 8}, new float[]{x, x + 12}, new float[]{y, secondY});
    }

    private static void dispatch(Instrumentation runner, HomeView home, long down, int action, int[] ids, float[] x, float[] y) {
        SystemClock.sleep(10);
        runner.runOnMainSync(() -> {
            MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[ids.length];
            MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[ids.length];
            for (int i = 0; i < ids.length; i++) {
                props[i] = new MotionEvent.PointerProperties();
                props[i].id = ids[i];
                props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
                coords[i] = new MotionEvent.PointerCoords();
                coords[i].x = x[i]; coords[i].y = y[i]; coords[i].pressure = 1;
            }
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, ids.length,
                    props, coords, 0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
            try { home.dispatchTouchEvent(event); } finally { event.recycle(); }
        });
    }

    private static <T> T main(Instrumentation runner, Supplier<T> read) {
        AtomicReference<T> result = new AtomicReference<>();
        runner.runOnMainSync(() -> result.set(read.get()));
        return result.get();
    }

    private static void await(Instrumentation runner, Supplier<Boolean> ready, String message) {
        long until = SystemClock.uptimeMillis() + 8000;
        do {
            if (main(runner, ready)) return;
            SystemClock.sleep(25);
        } while (SystemClock.uptimeMillis() < until);
        throw new AssertionError("Timeout checking " + message);
    }

    private HomeScrollChecks() {}
}
