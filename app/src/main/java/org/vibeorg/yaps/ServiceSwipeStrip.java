package org.vibeorg.yaps;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.VelocityTracker;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;

/** Circular paged strip. Only the visible page and its neighbours occupy the view tree. */
abstract class ServiceSwipeStrip extends FrameLayout {
    private final int count;
    private final int neighbours;
    private final int pageWidth;
    private final int pageHeight;
    private final float step;
    private final int touchSlop;
    private final int flingVelocity;
    private VelocityTracker velocity;
    private int page;
    private float startX;
    private float startY;
    private float progress;
    private boolean dragging;
    private ValueAnimator animation;

    ServiceSwipeStrip(Context context, int count, int selected, int neighbours,
                      int pageWidth, int pageHeight, float step) {
        super(context);
        this.count = count;
        this.page = Math.floorMod(selected, Math.max(count, 1));
        this.neighbours = count > 1 ? neighbours : 0;
        this.pageWidth = pageWidth;
        this.pageHeight = pageHeight;
        this.step = Math.max(1, step);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        flingVelocity = ViewConfiguration.get(context).getScaledMinimumFlingVelocity();
        setClipChildren(false);
        setClipToPadding(false);
    }

    final void populate() {
        removeAllViews();
        for (int slot = -neighbours; count > 0 && slot <= neighbours; slot++) {
            int relative = slot;
            int index = Math.floorMod(page + relative, count);
            View child = makePage(index, relative == 0);
            child.setTag(relative);
            addView(child, new LayoutParams(pageWidth, pageHeight, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        }
        updateTransforms();
    }

    final void step(int delta) {
        if (count < 2 || animation != null) return;
        finishGesture(Integer.signum(delta));
    }

    protected abstract View makePage(int index, boolean centered);
    protected abstract void transform(View child, float relative, float step);
    protected abstract void onPage(int index);

    protected void onProgress(int page, float offset) {}

    private void updateTransforms() {
        if (count > 0) onProgress(page, progress);
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            transform(child, (int) child.getTag() + progress, step);
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (count < 2) return super.dispatchTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            recycleVelocity();
            velocity = VelocityTracker.obtain();
            startX = event.getX();
            startY = event.getY();
            dragging = false;
        }
        if (velocity != null) velocity.addMovement(event);
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) recycleVelocity();
        return handled;
    }

    private boolean horizontal(MotionEvent event) {
        float dx = Math.abs(event.getX() - startX);
        return animation == null && dx > touchSlop && dx > Math.abs(event.getY() - startY);
    }

    private void updateDrag(MotionEvent event) {
        dragging = true;
        getParent().requestDisallowInterceptTouchEvent(true);
        progress = Math.max(-1, Math.min(1, (event.getX() - startX) / step));
        updateTransforms();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (count > 1 && event.getActionMasked() == MotionEvent.ACTION_MOVE && horizontal(event)) {
            updateDrag(event);
            return true;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (count < 2) return super.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                if (dragging || horizontal(event)) updateDrag(event);
                break;
            case MotionEvent.ACTION_UP:
                if (dragging) {
                    float dx = event.getX() - startX;
                    boolean fling = false;
                    if (velocity != null) {
                        velocity.computeCurrentVelocity(1000);
                        float speed = velocity.getXVelocity();
                        fling = Math.abs(speed) >= flingVelocity && Math.signum(dx) == Math.signum(speed);
                    }
                    finishGesture(Math.abs(dx) > step * .18f || fling ? -(int) Math.signum(dx) : 0);
                    dragging = false;
                } else {
                    performClick();
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                if (dragging) finishGesture(0);
                dragging = false;
                break;
            default:
                break;
        }
        // The transparent margin belongs to the carousel too. A vertical drag is left
        // available to its containing ScrollView until horizontal movement wins.
        return true;
    }

    @Override public boolean performClick() {
        return super.performClick();
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (count < 2) return;
        info.setScrollable(true);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (count > 1 && (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
            step(action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 1 : -1);
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    private void recycleVelocity() {
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }

    private void finishGesture(int delta) {
        if (animation != null) return;
        ValueAnimator running = ValueAnimator.ofFloat(progress, -delta);
        animation = running;
        running.setDuration(260L);
        running.setInterpolator(new DecelerateInterpolator());
        running.addUpdateListener(frame -> {
            progress = (float) frame.getAnimatedValue();
            updateTransforms();
        });
        running.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animator) {
                if (animation != running) return;
                animation = null;
                progress = 0;
                if (delta == 0) {
                    updateTransforms();
                } else {
                    page = Math.floorMod(page + delta, count);
                    populate();
                    onPage(page);
                }
            }
        });
        running.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        recycleVelocity();
        ValueAnimator running = animation;
        animation = null;
        if (running != null) running.cancel();
        progress = 0;
        updateTransforms();
        super.onDetachedFromWindow();
    }
}
