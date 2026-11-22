package org.vibeorg.yaps;

import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

/** The informational 56-point glass toast from the iOS mix. Only the capsule intercepts touches. */
final class PromoReceipt {
    private final MainActivity host;
    private TextView current;
    private final Runnable hide = this::dismiss;
    private float downRawY;

    PromoReceipt(MainActivity host) {
        this.host = host;
    }

    void show(String message) {
        if (current == null) {
            current = new TextView(host);
            current.setId(R.id.promo_receipt);
            current.setTypeface(IosAssets.text(host, true));
            current.setTextSize(13);
            current.setIncludeFontPadding(false);
            current.setMaxLines(2);
            current.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            current.setTextColor(android.graphics.Color.WHITE);
            current.setPadding(host.dp(24), 0, host.dp(24), 0);
            current.setMaxWidth(Math.min(host.dp(280), host.overlayRoot().getWidth() - host.dp(40)));
            current.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            current.setOnClickListener(v -> dismiss());
            current.setOnTouchListener((v, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    downRawY = event.getRawY();
                    v.removeCallbacks(hide);
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    if (downRawY - event.getRawY() > host.dp(12)) {
                        dismiss();
                        return true;
                    }
                    v.postDelayed(hide, PromoFeedbackCopy.RECEIPT_MS);
                } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    v.postDelayed(hide, PromoFeedbackCopy.RECEIPT_MS);
                }
                return false;
            });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, host.dp(56), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            int[] rootOrigin = new int[2];
            int[] pageOrigin = new int[2];
            FrameLayout root = host.overlayRoot();
            root.getLocationInWindow(rootOrigin);
            host.findViewById(R.id.main_content).getLocationInWindow(pageOrigin);
            lp.topMargin = Math.max(0, pageOrigin[1] - rootOrigin[1]) + host.dp(12);
            root.addView(current, lp);
            host.frostOverlay(current, 28, 0xb3272727, 0x20ffffff);
            current.setAlpha(0);
            current.setTranslationY(-host.dp(14));
        }
        current.animate().cancel();
        current.setText(message);
        current.animate().alpha(1f).translationY(0f).setDuration(200).start();
        current.removeCallbacks(hide);
        current.postDelayed(hide, PromoFeedbackCopy.RECEIPT_MS);
    }

    private void dismiss() {
        if (current == null) return;
        TextView view = current;
        view.removeCallbacks(hide);
        view.animate().cancel();
        view.animate().alpha(0f).translationY(-host.dp(10)).setDuration(180)
                .withEndAction(() -> {
                    if (view == current) close();
                }).start();
    }

    void close() {
        if (current == null) return;
        TextView view = current;
        current = null;
        view.removeCallbacks(hide);
        view.animate().cancel();
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
    }
}
