package org.vibeorg.yaps;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.ScrollView;

/** A scrim drawn behind fixed navigation. Only a vertical content scroll reveals it. */
final class ChromeFade extends View {
    static final int HEADER_TAIL_DP = 80;
    static final int BOTTOM_TAIL_DP = 88;
    private int tailDp = HEADER_TAIL_DP;
    private boolean followsHomeScroll;
    private int headerHitHeight;
    private View source;
    private View scroller;
    private boolean engaged;
    private final ValueAnimator transition = new ValueAnimator();
    private final ViewTreeObserver.OnScrollChangedListener scrollChanged = this::sync;
    private final ViewTreeObserver.OnGlobalLayoutListener layoutChanged = this::sync;

    ChromeFade(Context context, boolean opaqueAtTop) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setBackground(gradient(Color.BLACK, opaqueAtTop));
        setAlpha(0);
        transition.setDuration(260);
        transition.setInterpolator(new DecelerateInterpolator());
        transition.addUpdateListener(animation -> setAlpha((float) animation.getAnimatedValue()));
    }

    static ChromeFade header(FrameLayout parent, View source, int headerHeightPx) {
        return header(parent, source, headerHeightPx, false);
    }

    static ChromeFade homeHeader(FrameLayout parent, ScrollView source, int headerHeightPx) {
        return header(parent, source, headerHeightPx, true);
    }

    private static ChromeFade header(FrameLayout parent, View source, int headerHeightPx, boolean home) {
        ChromeFade fade = new ChromeFade(parent.getContext(), true);
        if (home) {
            fade.followsHomeScroll = true;
            fade.tailDp = HomePolicy.HEADER_TAIL_DP;
        }
        parent.addView(fade, new FrameLayout.LayoutParams(-1, 1, Gravity.TOP));
        fade.height(headerHeightPx);
        fade.bind(source);
        return fade;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        // The controls above us receive touches first. Empty space in the fixed header
        // belongs to navigation even while its gradient is invisible. The fading tail
        // stays transparent to input so the first content row remains usable.
        return headerHitHeight > 0 && (event.getActionMasked() != MotionEvent.ACTION_DOWN
                || (event.getY() >= 0 && event.getY() < headerHitHeight));
    }

    void height(int headerHeightPx) {
        headerHitHeight = headerHeightPx;
        int full = headerHeightPx + Math.round(getResources().getDisplayMetrics().density * tailDp);
        ViewGroup.LayoutParams params = getLayoutParams();
        if (params.height != full) {
            params.height = full;
            setLayoutParams(params);
        }
    }

    void bind(View content) {
        source = content;
        scroller = null;
        transition.cancel();
        engaged = false;
        setAlpha(0);
        sync();
    }

    private void sync() {
        if (source == null || getVisibility() != VISIBLE) return;
        if (scroller == null || !scroller.isAttachedToWindow()) scroller = verticalScroller(source);
        if (followsHomeScroll) {
            float offset = scroller == null ? 0 : scroller.getScrollY() / getResources().getDisplayMetrics().density;
            setAlpha((float) HomePolicy.headerOpacity(offset));
            return;
        }
        boolean moved = scroller != null && (scroller.getScrollY() > 0 || scroller.canScrollVertically(-1));
        if (moved == engaged) return;
        engaged = moved;
        transition.cancel();
        if (!moved || !isAttachedToWindow() || !isShown()) {
            setAlpha(moved ? 1 : 0);
        } else {
            transition.setFloatValues(getAlpha(), 1f);
            transition.start();
        }
    }

    private static View verticalScroller(View view) {
        if (view instanceof ScrollView || view instanceof ListView) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child.getVisibility() != VISIBLE) continue;
                View scroll = verticalScroller(child);
                if (scroll != null) return scroll;
            }
        }
        return null;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnScrollChangedListener(scrollChanged);
        getViewTreeObserver().addOnGlobalLayoutListener(layoutChanged);
        sync();
    }

    @Override protected void onDetachedFromWindow() {
        if (getViewTreeObserver().isAlive()) {
            getViewTreeObserver().removeOnScrollChangedListener(scrollChanged);
            getViewTreeObserver().removeOnGlobalLayoutListener(layoutChanged);
        }
        transition.cancel();
        engaged = false;
        setAlpha(0);
        super.onDetachedFromWindow();
    }

    static Drawable gradient(int color, boolean opaqueAtTop) {
        return new FadeDrawable(color, opaqueAtTop);
    }

    private static final class FadeDrawable extends Drawable {
        // Ease opacity in perceptual lightness. Convert neutral L* to sRGB before alpha blending
        // over the black navigation layer. The cosine envelope also eliminates a hard endpoint.
        private static final int STOPS = 25;
        private final Paint paint = new Paint(Paint.DITHER_FLAG);
        private final int[] colors = new int[STOPS];

        FadeDrawable(int color, boolean atTop) {
            int alpha = Color.alpha(color);
            for (int i = 0; i < STOPS; i++) {
                double t = (double) (atTop ? i : STOPS - 1 - i) / (STOPS - 1);
                double lightness = 50 * (1 - Math.cos(Math.PI * t));
                double y = lightness <= 8 ? lightness / 903.3 : Math.pow((lightness + 16) / 116, 3);
                double srgb = y <= .0031308 ? 12.92 * y : 1.055 * Math.pow(y, 1 / 2.4) - .055;
                colors[i] = Math.round(alpha * (1f - (float) srgb)) << 24 | (color & 0xffffff);
            }
        }

        @Override protected void onBoundsChange(Rect bounds) {
            if (bounds.height() > 0) paint.setShader(new LinearGradient(0, bounds.top, 0, bounds.bottom,
                    colors, null, Shader.TileMode.CLAMP));
        }
        @Override public void draw(Canvas canvas) { canvas.drawRect(getBounds(), paint); }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
