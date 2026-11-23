package org.vibeorg.yaps;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.os.Bundle;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.OverScroller;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** The iOS station wheel. Native drag and fling distance select a slot on a circular rail. */
final class StationDrum extends HorizontalScrollView {
    private final int count, step, petalWidth, petalHeight, petalPivot, radius;
    private final LinearLayout rail;
    private final IntConsumer select;
    private final OverScroller projection;
    private int selected, measuredWidth;
    private boolean flung;
    private ValueAnimator snap;

    StationDrum(MainActivity host, int count, int initial, IntFunction<View> artwork,
                IntConsumer select, IntConsumer play) {
        super(host);
        this.count = count;
        this.select = select;
        selected = initial;
        setTag(initial);
        step = host.dp(380f * (float) Math.sin(Math.toRadians(18.5)));
        radius = host.dp(380);
        petalWidth = host.dp(213);
        petalHeight = host.dp(278);
        petalPivot = host.dp(149);
        projection = new OverScroller(host);
        setHorizontalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        rail = new LinearLayout(host);
        rail.setClipToPadding(false);
        rail.setClipChildren(false);
        for (int index = 0; index < 5 * count; index++) {
            int physical = index, station = index % count;
            FrameLayout slot = new FrameLayout(host);
            slot.setClipChildren(false);
            slot.setClipToPadding(false);
            View petal = artwork.apply(station);
            slot.setContentDescription(petal.getContentDescription());
            petal.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            FrameLayout.LayoutParams frame = new FrameLayout.LayoutParams(petalWidth, petalHeight, Gravity.TOP | Gravity.LEFT);
            frame.leftMargin = step / 2 - petalPivot;
            slot.addView(petal, frame);
            slot.setOnClickListener(v -> {
                if (Math.abs(getScrollX() - physical * step) <= 1) play.accept(station);
                else settle(physical);
            });
            rail.addView(slot, new LinearLayout.LayoutParams(step, petalHeight));
        }
        addView(rail, new LayoutParams(-2, petalHeight));
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int inset = Math.max(0, (width - step) / 2);
        if (rail.getPaddingLeft() != inset) rail.setPadding(inset, 0, width - step - inset, 0);
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (measuredWidth != getWidth()) {
            measuredWidth = getWidth();
            cancelSnap();
            scrollTo((2 * count + selected) * step, 0);
        }
        transform();
    }

    @Override protected void onScrollChanged(int l, int t, int oldL, int oldT) {
        super.onScrollChanged(l, t, oldL, oldT);
        transform();
    }

    private void transform() {
        if (rail == null || measuredWidth == 0) return;
        float position = (float) getScrollX() / step;
        for (int i = 0; i < rail.getChildCount(); i++) {
            FrameLayout slot = (FrameLayout) rail.getChildAt(i);
            float relative = i - position;
            float distance = Math.abs(relative);
            View art = slot.getChildAt(0);
            // Keep the touch target at the slot centre. Only its oversized artwork follows the arc.
            double angle = Math.toRadians(18.5) * relative;
            float arcShift = Math.abs(angle) < Math.PI / 2 ? radius * (float) Math.sin(angle) - relative * step : 0;
            art.setTranslationX(arcShift);
            art.setPivotX(petalPivot);
            art.setPivotY(petalHeight);
            float scale = Math.max(.5f, 1 - .1f * distance);
            art.setScaleX(scale);
            art.setScaleY(scale);
            boolean center = Math.round(position) == i;
            if (slot.isSelected() != center) {
                slot.setSelected(center);
                slot.setId(center ? R.id.service_vibe_selected : View.NO_ID);
            }
            slot.setTranslationZ(Math.min(2, distance));
            slot.setImportantForAccessibility(distance * step <= getWidth() / 2f
                    ? IMPORTANT_FOR_ACCESSIBILITY_YES : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        int next = Math.floorMod(Math.round(position), count);
        if (next == selected) return;
        selected = next;
        setTag(next);
        select.accept(next);
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            cancelSnap();
            flung = false;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        boolean handled = super.onTouchEvent(event);
        if ((event.getActionMasked() == MotionEvent.ACTION_UP && !flung)
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            settle(Math.round((float) getScrollX() / step));
        }
        return handled;
    }

    @Override public void fling(int velocityX) {
        flung = true;
        projection.fling(getScrollX(), 0, velocityX, 0, 0, (rail.getChildCount() - 1) * step, 0, 0);
        int nearest = Math.round((float) projection.getFinalX() / step);
        settle(nearest);
    }

    private void settle(int physical) {
        cancelSnap();
        int targetPage = Math.max(0, Math.min(rail.getChildCount() - 1, physical));
        int from = getScrollX(), to = targetPage * step;
        if (from == to) { recenter(targetPage); return; }
        ValueAnimator animation = ValueAnimator.ofInt(from, to);
        snap = animation;
        animation.setInterpolator(new DecelerateInterpolator());
        animation.setDuration(Math.min(750, 200L + 70L * Math.abs(to - from) / step));
        animation.addUpdateListener(a -> scrollTo((int) a.getAnimatedValue(), 0));
        animation.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator value) {
                if (value == snap) { snap = null; recenter(targetPage); }
            }
        });
        animation.start();
    }

    private void recenter(int physical) {
        scrollTo((2 * count + physical % count) * step, 0);
    }

    private void cancelSnap() {
        ValueAnimator previous = snap;
        snap = null;
        if (previous != null) previous.cancel();
    }

    @Override protected void onDetachedFromWindow() {
        cancelSnap();
        super.onDetachedFromWindow();
    }

    @Override public boolean performAccessibilityAction(int action, Bundle args) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            int direction = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 1 : -1;
            settle(Math.round((float) getScrollX() / step) + direction);
            return true;
        }
        return super.performAccessibilityAction(action, args);
    }
}
