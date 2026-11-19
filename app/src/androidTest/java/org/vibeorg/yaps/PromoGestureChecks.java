package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;

import java.util.concurrent.atomic.AtomicInteger;

/** Dispatch Android touch sequences through the same pager used for cinema, books and waves. */
final class PromoGestureChecks {
    static String run(Instrumentation runner, MainActivity host) {
        AtomicInteger page = new AtomicInteger();
        AtomicInteger taps = new AtomicInteger();
        ServiceSwipeStrip[] strip = new ServiceSwipeStrip[1];
        FrameLayout[] attached = new FrameLayout[1];
        try {
            runner.runOnMainSync(() -> {
                int width = host.dp(320);
                int height = host.dp(100);
                FrameLayout holder = new FrameLayout(host);
                attached[0] = holder;
                holder.setAlpha(0);
                holder.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                host.addContentView(holder, new ViewGroup.LayoutParams(width, height));
                strip[0] = new ServiceSwipeStrip(host, 5, 0, 1, host.dp(110), height, host.dp(180)) {
                    @Override protected View makePage(int index, boolean centered) {
                        FrameLayout card = new FrameLayout(host);
                        View photo = new View(host);
                        photo.setOnClickListener(v -> taps.incrementAndGet());
                        card.addView(photo, new FrameLayout.LayoutParams(host.dp(80), host.dp(60), Gravity.CENTER));
                        return card;
                    }
                    @Override protected void transform(View child, float relative, float step) {
                        child.setTranslationX(relative * step);
                    }
                    @Override protected void onPage(int index) { page.set(index); }
                };
                holder.addView(strip[0], new FrameLayout.LayoutParams(width, height));
                strip[0].populate();
                holder.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                holder.layout(0, 0, width, height);
                gesture(strip[0], host, 160, 160, 50, 60, MotionEvent.ACTION_UP);
            });
            // Android posts a child click after UP when its parent may scroll.
            runner.runOnMainSync(() -> {});
            if (taps.get() != 1 || page.get() != 0) throw new AssertionError("Center tap was intercepted");
            runner.runOnMainSync(() -> gesture(strip[0], host, 160, 134, 5, 24, MotionEvent.ACTION_UP));
            awaitPage(page, 1, "short fling from transparent top margin");
            runner.runOnMainSync(() -> gesture(strip[0], host, 120, 240, 5, 300, MotionEvent.ACTION_UP));
            awaitPage(page, 0, "reverse slow drag");
            runner.runOnMainSync(() -> gesture(strip[0], host, 300, 5, 5, 110, MotionEvent.ACTION_UP));
            awaitPage(page, 1, "long fling advances exactly one page");
            runner.runOnMainSync(() -> gesture(strip[0], host, 160, 80, 5, 100, MotionEvent.ACTION_CANCEL));
            waitForCenter(runner, strip[0]);
            if (page.get() != 1) throw new AssertionError("Canceled drag advanced the promo");
            runner.runOnMainSync(() -> strip[0].performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null));
            awaitPage(page, 0, "accessible previous-page action");
            if (taps.get() != 1) throw new AssertionError("Swiping activated a card");
            return "Promo pager: center tap, margin flick, reverse, one-page limit, cancel, accessibility, no false taps";
        } finally {
            runner.runOnMainSync(() -> {
                if (attached[0] != null && attached[0].getParent() instanceof ViewGroup) {
                    ((ViewGroup) attached[0].getParent()).removeView(attached[0]);
                }
            });
        }
    }

    private static void gesture(ServiceSwipeStrip strip, MainActivity host, int x1, int x2,
                                int y, int duration, int end) {
        long down = SystemClock.uptimeMillis() - duration;
        for (int i = 0; i < 5; i++) {
            int action = i == 0 ? MotionEvent.ACTION_DOWN : i == 4 ? end : MotionEvent.ACTION_MOVE;
            MotionEvent event = MotionEvent.obtain(down, down + duration * i / 4, action,
                    host.dp(x1 + (x2 - x1) * i / 4f), host.dp(y), 0);
            try { strip.dispatchTouchEvent(event); } finally { event.recycle(); }
        }
    }

    private static void awaitPage(AtomicInteger page, int target, String action) {
        long deadline = SystemClock.uptimeMillis() + 5500;
        while (page.get() != target && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(35);
        if (page.get() != target) throw new AssertionError(action + ": expected " + target + ", got " + page.get());
    }

    private static void waitForCenter(Instrumentation runner, ServiceSwipeStrip strip) {
        boolean[] centered = {false};
        long deadline = SystemClock.uptimeMillis() + 5500;
        while (!centered[0] && SystemClock.uptimeMillis() < deadline) {
            runner.runOnMainSync(() -> centered[0] = Math.abs(strip.getChildAt(1).getTranslationX()) < .001f);
            if (!centered[0]) SystemClock.sleep(35);
        }
        if (!centered[0]) throw new AssertionError("Canceled drag failed to snap back");
    }
}
