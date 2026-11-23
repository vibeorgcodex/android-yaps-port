package org.vibeorg.yaps;

import android.animation.ValueAnimator;
import android.graphics.Color;
import android.graphics.Outline;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/** A single 40dp face stays attached while its leading edge and label collapse. */
final class HomeReactionButton extends FrameLayout {
    static final int COLLAPSE_MS = 600;
    static final int REDUCED_COLLAPSE_MS = 150;
    static final int LABEL_FADE_MS = 180;

    private final MainActivity host;
    private final ImageView glyph;
    private final TextView title;
    private final View dismiss;
    private final int openWidth;
    private boolean wideLayout;
    private ValueAnimator collapse;
    private float expansion;

    static long collapseDuration(MainActivity host) {
        float scale = android.provider.Settings.Global.getFloat(host.getContentResolver(),
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        if (scale <= 0) return 0;
        return scale < 1 ? Math.round(REDUCED_COLLAPSE_MS / scale) : COLLAPSE_MS;
    }

    HomeReactionButton(MainActivity host, String icon, String caption, String action, boolean expanded,
                       int availableWidth, View dismiss) {
        super(host);
        this.host = host;
        this.dismiss = dismiss;
        wideLayout = expanded;
        setId(R.id.promo_save_reaction);
        setFocusable(true);
        setContentDescription(action);
        setClipToOutline(true);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline shape) {
                shape.setRoundRect(visibleLeft(), 0, view.getWidth(), view.getHeight(), view.getHeight() / 2f);
            }
        });
        glyph = new ImageView(host);
        glyph.setScaleType(ImageView.ScaleType.FIT_CENTER);
        IosAssets.apply(glyph, icon);
        glyph.setColorFilter(Color.WHITE);
        glyph.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(glyph, new LayoutParams(host.dp(20), host.dp(20), Gravity.LEFT | Gravity.CENTER_VERTICAL));

        title = new TextView(host);
        title.setId(R.id.promo_reaction_label);
        title.setText(caption);
        title.setTextColor(Color.WHITE);
        title.setTypeface(IosAssets.text(host, true));
        title.setTextSize(15);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setIncludeFontPadding(false);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        int textWidth = Math.min((int) Math.ceil(title.getPaint().measureText(caption)),
                Math.max(0, availableWidth - host.dp(62)));
        FrameLayout.LayoutParams label = new LayoutParams(textWidth, -1, Gravity.LEFT | Gravity.CENTER_VERTICAL);
        label.leftMargin = host.dp(42);
        addView(title, label);
        openWidth = host.dp(62) + textWidth;
        setExpansion(expanded ? 1 : 0);
        title.setAlpha(expanded ? 1 : 0);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = wideLayout ? openWidth : host.dp(40);
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(host.dp(40), MeasureSpec.EXACTLY));
    }

    private int visibleLeft() {
        return Math.max(0, getWidth() - Math.round(host.dp(40) + (openWidth - host.dp(40)) * expansion));
    }

    private void setExpansion(float progress) {
        expansion = progress;
        int left = visibleLeft();
        glyph.setTranslationX(left + host.dp(10) + host.dp(6) * progress);
        title.setTranslationX(left);
        dismiss.setTranslationX(left);
        invalidateOutline();
        invalidate();
    }

    @Override protected void onSizeChanged(int width, int height, int previousWidth, int previousHeight) {
        super.onSizeChanged(width, height, previousWidth, previousHeight);
        setExpansion(expansion);
    }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN && event.getX() < visibleLeft()) return false;
        return super.dispatchTouchEvent(event);
    }

    private void finishCollapse() {
        setExpansion(0);
        wideLayout = false;
        requestLayout();
    }

    void collapse() {
        if (expansion == 0 || collapse != null) return;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            title.setAlpha(0);
            finishCollapse();
            return;
        }
        title.animate().alpha(0).setDuration(LABEL_FADE_MS).setInterpolator(new DecelerateInterpolator()).start();
        collapse = ValueAnimator.ofFloat(expansion, 0);
        collapse.setDuration(collapseDuration(host));
        // SwiftUI smooth(extraBounce: 0) is a monotone, critically damped settling motion.
        collapse.setInterpolator(new PathInterpolator(.30f, 0, .19f, 1));
        collapse.addUpdateListener(frame -> setExpansion((float) frame.getAnimatedValue()));
        collapse.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (collapse != animation) return;
                collapse = null;
                finishCollapse();
            }
        });
        collapse.start();
    }

    void select(String filledIcon, int color) {
        if (filledIcon != null) IosAssets.apply(glyph, filledIcon);
        glyph.setColorFilter(color);
        title.setTextColor(color);
        setSelected(true);
    }

    @Override protected void onDetachedFromWindow() {
        if (collapse != null) {
            collapse.cancel(); // onAnimationEnd releases the wide hit area.
            title.animate().cancel();
            title.setAlpha(0);
        }
        super.onDetachedFromWindow();
    }
}
