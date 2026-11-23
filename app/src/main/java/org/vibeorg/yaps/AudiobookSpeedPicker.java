package org.vibeorg.yaps;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.VelocityTracker;
import android.view.accessibility.AccessibilityNodeInfo;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.NumberFormat;
import java.util.Locale;

/** Speeds snap to the centre. Text scale follows the same moving centre while dragging. */
final class AudiobookSpeedPicker extends FrameLayout {
    private static final float[] SPEEDS = {.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f};
    private final MediaController media;
    private final int tile, slop;
    private float position, downX, downY, downPosition;
    private boolean dragging;
    private int target;
    private ValueAnimator centering;
    private VelocityTracker velocity;

    static String label(float value) {
        return NumberFormat.getNumberInstance(new Locale("ru","RU")).format(value) + "×";
    }

    static void show(MainActivity host, MediaController media) {
        Dialog dialog = new Dialog(host);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        IosShelfUi ui = new IosShelfUi(host);
        LinearLayout sheet = ui.column();
        sheet.setGravity(Gravity.CENTER_HORIZONTAL);
        sheet.setPadding(0, ui.dp(16), 0, ui.dp(20));
        sheet.setBackground(ui.capsule(0xff252525, 28));
        TextView heading = ui.headline("Скорость воспроизведения", 22, Color.WHITE);
        heading.setGravity(Gravity.CENTER);
        sheet.addView(heading);
        AudiobookSpeedPicker picker = new AudiobookSpeedPicker(host, media);
        sheet.addView(picker, new LinearLayout.LayoutParams(-1, ui.dp(88)));
        TextView done = ui.text("Готово", 16, Color.WHITE, true);
        done.setGravity(Gravity.CENTER);
        done.setBackground(ui.glass());
        done.setOnClickListener(v -> { picker.commit(); dialog.dismiss(); });
        sheet.addView(done, new LinearLayout.LayoutParams(ui.dp(112), ui.dp(44)));
        dialog.setContentView(sheet);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM);
        dialog.show();
        window.setLayout(-1, -2);
    }

    private AudiobookSpeedPicker(MainActivity host, MediaController media) {
        super(host);
        this.media = media;
        IosShelfUi ui = new IosShelfUi(host);
        setContentDescription("Выбор скорости");
        tile = ui.dp(68);
        slop = ViewConfiguration.get(host).getScaledTouchSlop();
        setClipChildren(true);
        for (int i = 0; i < SPEEDS.length; i++) {
            if (SPEEDS[i] == media.audiobookSpeed()) target = i;
            final int index = i;
            TextView speed = ui.text(label(SPEEDS[i]), 18, Color.WHITE, true);
            speed.setGravity(Gravity.CENTER);
            speed.setContentDescription("Скорость " + label(SPEEDS[i]));
            speed.setOnClickListener(v -> centre(index));
            addView(speed, new LayoutParams(tile, -1, Gravity.CENTER));
        }
        present(target);
    }

    // Every tile shares the same fixed layout centre. Only this continuous position
    // determines what is drawn there, including during touch, snapping and focus changes.
    private void present(float offset) {
        position = Math.max(0, Math.min(SPEEDS.length-1, offset));
        int nearest = Math.round(position);
        for (int i = 0; i < getChildCount(); i++) {
            View tileView = getChildAt(i);
            float distance = i - position;
            float focus = Math.max(0, 1 - Math.abs(distance));
            tileView.setTranslationX(distance * tile);
            tileView.setScaleX(1 + .42f*focus);
            tileView.setScaleY(1 + .42f*focus);
            tileView.setAlpha(.48f + .52f*focus);
            tileView.setSelected(i == nearest);
        }
    }

    private void centre(int index) {
        if (centering != null) centering.cancel();
        target = Math.max(0, Math.min(SPEEDS.length-1, index));
        media.setAudiobookSpeed(SPEEDS[target]);
        if (position == target || !ValueAnimator.areAnimatorsEnabled()) {
            present(target);
            return;
        }
        ValueAnimator move = ValueAnimator.ofFloat(position,target);
        centering = move;
        move.setDuration(240);
        move.setInterpolator(new android.view.animation.DecelerateInterpolator());
        move.addUpdateListener(a -> present((float)a.getAnimatedValue()));
        move.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) { if (centering == move) centering = null; }
        });
        move.start();
    }

    private void commit() { centre(dragging ? Math.round(position) : target); }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (centering != null) centering.cancel();
            downX = event.getX();
            downY = event.getY();
            downPosition = position;
            dragging = false;
        } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            float dx = Math.abs(event.getX() - downX);
            if (dx > slop && dx > Math.abs(event.getY() - downY)) {
                dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                dragging = true;
                present(downPosition + (downX-event.getX()) / tile);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                velocity.computeCurrentVelocity(1000);
                float projected = event.getActionMasked() == MotionEvent.ACTION_UP
                        ? Math.max(-1.5f, Math.min(1.5f, -.10f * velocity.getXVelocity()/tile)) : 0;
                velocity.recycle();
                velocity = null;
                dragging = false;
                centre(Math.round(position + projected));
                break;
            default:
                break;
        }
        return true;
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.HorizontalScrollView");
        info.setScrollable(true);
        if (target > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        if (target+1 < SPEEDS.length) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD && target+1 < SPEEDS.length) {
            centre(target+1);
            return true;
        }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD && target>0) {
            centre(target-1);
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    @Override protected void onDetachedFromWindow() {
        if (centering != null) centering.cancel();
        if (velocity != null) { velocity.recycle(); velocity = null; }
        super.onDetachedFromWindow();
    }
}
