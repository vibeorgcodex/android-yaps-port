package org.vibeorg.yaps;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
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
    private ValueAnimator settling;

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

    private void settle(int direction) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            fraction = 0;
            drawOffset(0);
            if (direction != 0) step(direction);
            return;
        }
        settling = ValueAnimator.ofFloat(fraction, -direction);
        settling.setDuration(Math.max(100, Math.round(240 * Math.abs(-direction - fraction))));
        settling.setInterpolator(new DecelerateInterpolator());
        settling.addUpdateListener(a -> {
            fraction = (float) a.getAnimatedValue();
            drawOffset(fraction);
        });
        settling.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                settling = null;
                if (direction != 0 && isAttachedToWindow()) step(direction);
                fraction = 0;
                if (isAttachedToWindow()) drawOffset(0);
            }
        });
        settling.start();
    }

    private void releaseTracker() {
        if (speed != null) speed.recycle();
        speed = null;
    }

    @Override protected void onDetachedFromWindow() {
        releaseTracker();
        if (settling != null) {
            settling.removeAllListeners();
            settling.cancel();
            settling = null;
        }
        fraction = 0;
        super.onDetachedFromWindow();
    }
}
