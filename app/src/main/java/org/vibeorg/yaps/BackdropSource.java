package org.vibeorg.yaps;

import android.annotation.TargetApi;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.Arrays;

/** The content below a group of frosted controls; the controls live in a sibling drawing layer. */
final class BackdropSource extends FrameLayout {
    private static final int RADIUS_DP = 16;
    private final ArrayList<BottomChromeView.Glass> glasses = new ArrayList<>();
    private final ViewTreeObserver.OnPreDrawListener prepareFrame = this::prepareFrame;
    private final Rect sampleArea = new Rect(), previousArea = new Rect(), visible = new Rect();
    private final int[] origin = new int[2], targetPosition = new int[2], dirtyPosition = new int[2];
    private final RectF destination = new RectF();
    private final Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final float density;
    private Bitmap sample, blurred;
    private int[] pixels, previousPixels, scratch;
    private Canvas captureCanvas;
    private Hardware hardware;
    private boolean sourceDirty = true;
    private boolean sampling;
    private final ViewTreeObserver.OnScrollChangedListener contentScrolled = () -> sourceDirty = true;

    BackdropSource(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
    }

    void glass(View target, float cornerDp, int tintArgb, int strokeArgb) {
        BottomChromeView.Glass glass = new BottomChromeView.Glass(getContext(), cornerDp,
                Color.alpha(strokeArgb) / 255f, .67f);
        glass.customTint = tintArgb;
        glass.customStroke = strokeArgb;
        bind(target, glass);
    }

    void bindGlassIn(View view) {
        if (view.getBackground() instanceof BottomChromeView.Glass) {
            BottomChromeView.Glass glass = (BottomChromeView.Glass) view.getBackground();
            if (glass.backdrop != this) bind(view, glass);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) bindGlassIn(group.getChildAt(i));
        }
    }

    void bind(View target, BottomChromeView.Glass glass) {
        glass.backdrop = this;
        glass.target = target;
        target.setBackground(glass);
        target.setClipToOutline(true);
        glass.attachment = new OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {
                if (v.getBackground() != glass) { v.removeOnAttachStateChangeListener(this); return; }
                if (!glasses.contains(glass)) glasses.add(glass);
                invalidate();
            }
            @Override public void onViewDetachedFromWindow(View v) { glasses.remove(glass); }
        };
        target.addOnAttachStateChangeListener(glass.attachment);
        if (target.isAttachedToWindow() && !glasses.contains(glass)) glasses.add(glass);
        invalidate();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnPreDrawListener(prepareFrame);
        getViewTreeObserver().addOnScrollChangedListener(contentScrolled);
    }

    @Override protected void onDetachedFromWindow() {
        if (getViewTreeObserver().isAlive()) {
            getViewTreeObserver().removeOnPreDrawListener(prepareFrame);
            getViewTreeObserver().removeOnScrollChangedListener(contentScrolled);
        }
        if (Build.VERSION.SDK_INT >= 31 && hardware != null) { hardware.release(); hardware = null; }
        sample = blurred = null;
        pixels = previousPixels = scratch = null;
        captureCanvas = null;
        previousArea.setEmpty();
        sourceDirty = true;
        super.onDetachedFromWindow();
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        sourceDirty = true;
    }

    @Override public void onDescendantInvalidated(View child, View target) {
        super.onDescendantInvalidated(child, target);
        if (sampling || sourceDirty || glasses.isEmpty() || Build.VERSION.SDK_INT >= 31) return;
        // Invalidation of a glass sibling (e.g. fading feedback) never enters this source.
        // A change between two distant glasses also cannot affect either blurred aperture.
        if (target.getWidth() == 0 || target.getHeight() == 0
                || target.getTranslationX() != 0 || target.getTranslationY() != 0) {
            sourceDirty = true;
            return;
        }
        target.getLocationInWindow(dirtyPosition);
        int padding = Math.round(RADIUS_DP * 3 * density);
        int left = dirtyPosition[0] - origin[0] - padding, top = dirtyPosition[1] - origin[1] - padding;
        int right = left + target.getWidth() + 2 * padding, bottom = top + target.getHeight() + 2 * padding;
        for (BottomChromeView.Glass glass : glasses) {
            if (glass.target.isShown() && glass.sourceX < right && glass.sourceY < bottom
                    && glass.sourceX + glass.target.getWidth() > left && glass.sourceY + glass.target.getHeight() > top) {
                sourceDirty = true;
                break;
            }
        }
    }

    private boolean prepareFrame() {
        if (glasses.isEmpty() || !isShown()) return true;
        getLocationInWindow(origin);
        sampleArea.setEmpty();
        boolean gpu = Build.VERSION.SDK_INT >= 31 && isHardwareAccelerated();
        for (int i = glasses.size() - 1; i >= 0; i--) {
            BottomChromeView.Glass glass = glasses.get(i);
            View target = glass.target;
            if (target.getBackground() != glass) {
                glasses.remove(i);
                target.removeOnAttachStateChangeListener(glass.attachment);
                continue;
            }
            if (!target.isShown() || !target.getGlobalVisibleRect(visible)) continue;
            target.getLocationInWindow(targetPosition);
            int dx = targetPosition[0] - origin[0], dy = targetPosition[1] - origin[1];
            if (glass.sourceX != dx || glass.sourceY != dy) {
                glass.sourceX = dx; glass.sourceY = dy;
                target.invalidate();
            }
            sampleArea.union(dx, dy, dx + target.getWidth(), dy + target.getHeight());
        }
        if (sampleArea.isEmpty()) return true;
        // Three source radii also cover the complete support of the three box passes.
        int pad = Math.round(RADIUS_DP * 3 * density);
        sampleArea.inset(-pad, -pad);
        if (!sampleArea.intersect(0, 0, getWidth(), getHeight())) return true;
        if (Build.VERSION.SDK_INT >= 31 && gpu) {
            if (hardware == null) { hardware = new Hardware(density * RADIUS_DP); invalidate(); }
            hardware.resize(getWidth(), getHeight(), sampleArea);
        } else captureSmallRegion();
        return true;
    }

    private void captureSmallRegion() {
        int w = Math.max(1, Math.round(sampleArea.width() / (density * 5)));
        int h = Math.max(1, Math.round(sampleArea.height() / (density * 5)));
        boolean changed = !sampleArea.equals(previousArea);
        if (!sourceDirty && !changed && isHardwareAccelerated()) return;
        if (sample == null || w != sample.getWidth() || h != sample.getHeight()) {
            sample = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            blurred = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            captureCanvas = new Canvas(sample);
            pixels = new int[w*h];
            previousPixels = new int[w*h];
            scratch = new int[w*h];
            changed = true;
        }
        sample.eraseColor(Color.BLACK);
        int save = captureCanvas.save();
        captureCanvas.scale((float) w / sampleArea.width(), (float) h / sampleArea.height());
        captureCanvas.translate(-sampleArea.left, -sampleArea.top);
        // Source excludes the controls, so the blur never feeds its previous frame back into itself.
        sourceDirty = false;
        sampling = true;
        try {
            super.dispatchDraw(captureCanvas);
        } finally {
            sampling = false;
            captureCanvas.restoreToCount(save);
        }
        sample.getPixels(pixels, 0, w, 0, 0, w, h);
        if (!changed && Arrays.equals(pixels, previousPixels)) return;
        System.arraycopy(pixels, 0, previousPixels, 0, pixels.length);
        SampledBackdrop.blur(pixels, scratch, w, h, Math.max(1, Math.round(RADIUS_DP / 5f)));
        blurred.setPixels(pixels, 0, w, 0, 0, w, h);
        previousArea.set(sampleArea);
        for (BottomChromeView.Glass glass : glasses) glass.target.invalidate();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        if (Build.VERSION.SDK_INT < 31 || hardware == null || !canvas.isHardwareAccelerated() || glasses.isEmpty()) {
            super.dispatchDraw(canvas);
            return;
        }
        Canvas recording = hardware.content.beginRecording(getWidth(), getHeight());
        try { super.dispatchDraw(recording); } finally { hardware.content.endRecording(); }
        canvas.drawRenderNode(hardware.content);
    }

    void drawGlass(Canvas canvas, BottomChromeView.Glass glass) {
        if (Build.VERSION.SDK_INT >= 31 && hardware != null && canvas.isHardwareAccelerated()) {
            int save = canvas.save();
            canvas.translate(-glass.sourceX, -glass.sourceY);
            canvas.drawRenderNode(hardware.frost);
            canvas.restoreToCount(save);
        } else if (blurred != null) {
            destination.set(previousArea);
            destination.offset(-glass.sourceX, -glass.sourceY);
            canvas.drawBitmap(blurred, null, destination, filter);
        }
    }

    @TargetApi(31)
    private static final class Hardware {
        final RenderNode content = new RenderNode("Backdrop content");
        final RenderNode frost = new RenderNode("Frosted region");
        final Rect region = new Rect();
        Hardware(float radius) {
            content.setClipToBounds(false);
            frost.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
        }
        void resize(int width, int height, Rect area) {
            content.setPosition(0, 0, width, height);
            if (region.equals(area) && frost.hasDisplayList()) return;
            region.set(area);
            frost.setPosition(area.left, area.top, area.right, area.bottom);
            Canvas canvas = frost.beginRecording(area.width(), area.height());
            canvas.translate(-area.left, -area.top);
            canvas.drawRenderNode(content);
            frost.endRecording();
        }
        void release() { content.discardDisplayList(); frost.discardDisplayList(); }
    }
}
