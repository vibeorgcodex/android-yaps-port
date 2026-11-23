package org.vibeorg.yaps;

import android.animation.ValueAnimator;
import android.content.Context;
import android.provider.Settings;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;

/** Horizontal, finger-tracked transport shared by the mini-player and the full-size record sleeve. */
abstract class TrackSwipeView extends FrameLayout {
    private final int slop;
    private final float density;
    private int axis;
    private float startX, startY, fraction;
    private VelocityTracker speed;
    private final Choreographer choreographer = Choreographer.getInstance();
    private final DecelerateInterpolator deceleration = new DecelerateInterpolator();
    private Choreographer.FrameCallback settling;
    private final java.util.ArrayDeque<Integer> requestedPages = new java.util.ArrayDeque<>();

    TrackSwipeView(Context context) {
        super(context);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        density = getResources().getDisplayMetrics().density;
    }

    abstract float pageWidth();
    abstract boolean canStep(int direction);
    abstract void drawOffset(float pages);
    abstract void step(int direction);
    void pullUp() {}

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (settling != null) return true;
        if (action == MotionEvent.ACTION_DOWN) {
            releaseTracker();
            speed = VelocityTracker.obtain();
            axis = 0;
            startX = event.getX();
            startY = event.getY();
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        if (speed == null) return super.dispatchTouchEvent(event);
        speed.addMovement(event);
        float dx = event.getX() - startX, dy = event.getY() - startY;
        if (action == MotionEvent.ACTION_MOVE && axis == 0 && Math.max(Math.abs(dx), Math.abs(dy)) > slop) {
            axis = Math.abs(dx) > Math.abs(dy) ? 1 : 2;
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);
            cancel.recycle();
            if (axis == 2) getParent().requestDisallowInterceptTouchEvent(false);
        }
        if (axis == 0) {
            super.dispatchTouchEvent(event);
        } else if (axis == 1 && action == MotionEvent.ACTION_MOVE) {
            float pages = dx / Math.max(1, pageWidth());
            fraction = canStep(dx < 0 ? 1 : -1) ? Math.max(-1, Math.min(1, pages)) : pages / (4 + Math.abs(pages));
            drawOffset(fraction);
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            speed.computeCurrentVelocity(1000);
            float toward = Math.signum(dx) * speed.getXVelocity();
            boolean commit = action == MotionEvent.ACTION_UP && canStep(dx < 0 ? 1 : -1)
                    && (Math.abs(dx) >= pageWidth() * .3f && toward > -500 * density
                    || Math.abs(dx) >= 16 * density && toward >= 500 * density);
            if (axis == 1) settle(commit ? dx < 0 ? 1 : -1 : 0);
            else if (axis == 2 && action == MotionEvent.ACTION_UP && dy < -44 * density) pullUp();
            releaseTracker();
        }
        return true;
    }

    /** Transport buttons and finger swipes settle the same three visible sleeves. */
    final boolean advance(int direction) {
        if (Math.abs(direction) != 1 || !canStep(direction)) return false;
        if (settling != null) {
            requestedPages.addLast(direction);
        } else {
            releaseTracker();
            settle(direction);
        }
        return true;
    }

    private void settle(int direction) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            finishPage(direction);
            return;
        }
        final float start = fraction;
        final long nominalMillis = Math.max(100, Math.round(240 * Math.abs(-direction - start)));
        final float durationScale = Settings.Global.getFloat(getContext().getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        final long durationNanos = Math.max(1, Math.round(nominalMillis * durationScale * 1_000_000d));
        // A late vsync must not jump across the entire sleeve. On a 60/90/120 Hz
        // display without missed frames, elapsed frame time advances at the original rate.
        final long maxFrameNanos = Math.max(1, Math.min(48_000_000L, durationNanos / 3));
        settling = new Choreographer.FrameCallback() {
            long previousFrame;
            long elapsed;

            @Override public void doFrame(long frameTimeNanos) {
                if (settling != this) return;
                if (previousFrame != 0) {
                    elapsed += Math.max(0, Math.min(maxFrameNanos, frameTimeNanos - previousFrame));
                }
                previousFrame = frameTimeNanos;
                if (elapsed >= durationNanos || !ValueAnimator.areAnimatorsEnabled()) {
                    finishPage(direction);
                } else {
                    float t = deceleration.getInterpolation(elapsed / (float) durationNanos);
                    fraction = start + (-direction - start) * t;
                    drawOffset(fraction);
                    invalidate();
                    choreographer.postFrameCallback(this);
                }
            }
        };
        choreographer.postFrameCallback(settling);
    }

    private void finishPage(int direction) {
        settling = null;
        if (direction != 0 && isAttachedToWindow()) step(direction);
        fraction = 0;
        if (isAttachedToWindow()) {
            drawOffset(0);
            Integer pending = requestedPages.pollFirst();
            if (pending != null && canStep(pending)) settle(pending);
            else requestedPages.clear();
        }
    }

    private void releaseTracker() {
        if (speed != null) speed.recycle();
        speed = null;
    }

    final void cancelPaging() {
        releaseTracker();
        if (settling != null) {
            choreographer.removeFrameCallback(settling);
            settling = null;
        }
        requestedPages.clear();
        axis = 0;
        fraction = 0;
        if (isAttachedToWindow()) drawOffset(0);
    }

    @Override protected void onDetachedFromWindow() {
        cancelPaging();
        super.onDetachedFromWindow();
    }
}
