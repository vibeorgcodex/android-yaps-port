package org.vibeorg.yaps;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Fades between sampled covers, retaining the visible composite when the direction reverses. */
final class PlayerBackdrop extends View implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private static final int SIDE = 36;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final PorterDuffXfermode ADD = new PorterDuffXfermode(PorterDuff.Mode.ADD);
    private static final class Frame {
        final Bitmap pixels, header;
        Frame(Bitmap pixels, Bitmap header) { this.pixels = pixels; this.header = header; }
    }

    private final boolean narration;
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint shade = new Paint(Paint.DITHER_FLAG);
    private final Rect destination = new Rect();
    private final Rect lastRow = new Rect(0, SIDE - 1, SIDE, SIDE);
    private final Header header = new Header();
    private final int backdropSide;
    private Frame previous, active;
    private ImageView source;
    private Bitmap sampled;
    private String requestedKey, visibleKey;
    private int generation;
    private Future<?> work;
    private ValueAnimator fade;
    private float progress = 1;

    PlayerBackdrop(Context context, boolean narration) {
        super(context);
        this.narration = narration;
        setBackgroundColor(narration ? 0xff19171c : Color.BLACK);
        backdropSide = Math.round(852 * getResources().getDisplayMetrics().density);
        shade.setShader(new LinearGradient(0, 0, 0, backdropSide,
                new int[]{0x56000000, 0x4d000000, 0x4d000000, 0x59000000, 0x6b000000, 0x89000000, 0xa3000000},
                new float[]{0, .16f, .70f, .86f, .915f, .963f, 1}, Shader.TileMode.CLAMP));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    Drawable header() { return header; }
    String activeArtwork() { return visibleKey; }
    boolean isSettled() { return active != null && progress == 1; }

    void bind(ImageView artwork, String key) {
        unbind();
        source = artwork;
        requestedKey = key;
        source.addOnAttachStateChangeListener(this);
        if (source.isAttachedToWindow()) onViewAttachedToWindow(source);
        onPreDraw();
    }

    private void unbind() {
        generation++;
        if (work != null) work.cancel(false);
        if (source != null) {
            onViewDetachedFromWindow(source);
            source.removeOnAttachStateChangeListener(this);
        }
        source = null;
        sampled = null;
    }

    @Override public void onViewAttachedToWindow(View view) {
        view.getViewTreeObserver().addOnPreDrawListener(this);
    }

    @Override public void onViewDetachedFromWindow(View view) {
        if (view.getViewTreeObserver().isAlive()) view.getViewTreeObserver().removeOnPreDrawListener(this);
    }

    @Override protected void onDetachedFromWindow() {
        unbind();
        // An already-visible fade may continue across the synchronous music page rebuild.
        if (fade != null && !isTemporarilyDetached()) {
            fade.cancel();
            fade = null;
        }
        super.onDetachedFromWindow();
    }

    @Override public boolean onPreDraw() {
        Drawable drawing = source == null ? null : source.getDrawable();
        if (!(drawing instanceof BitmapDrawable)) return true;
        Bitmap image = ((BitmapDrawable) drawing).getBitmap();
        if (image == null || image == sampled) return true;
        sampled = image;
        if (work != null) work.cancel(false);
        int ticket = ++generation;
        String key = requestedKey;
        work = WORKER.submit(() -> {
            Frame frame = sample(image, narration);
            MAIN.post(() -> { if (generation == ticket) show(frame, key); });
        });
        return true;
    }

    private static Frame sample(Bitmap source, boolean narration) {
        Bitmap small = Bitmap.createScaledBitmap(source, SIDE, SIDE, true);
        if (small.getConfig() == Bitmap.Config.HARDWARE) small = small.copy(Bitmap.Config.ARGB_8888, false);
        int[] colors = new int[SIDE * SIDE];
        small.getPixels(colors, 0, SIDE, 0, 0, SIDE, SIDE);
        if (narration) {
            int c = ArtworkColor.swatch(colors, 0xff28242b);
            int tint = Color.rgb(Color.red(c) / 2, Color.green(c) / 2, Color.blue(c) / 2);
            Bitmap fill = Bitmap.createBitmap(1, SIDE, Bitmap.Config.ARGB_8888);
            Paint gradient = new Paint(Paint.DITHER_FLAG);
            gradient.setShader(new LinearGradient(0, 0, 0, SIDE, new int[]{tint, 0xff19171c, 0xff0c0b0e}, null, Shader.TileMode.CLAMP));
            new Canvas(fill).drawRect(0, 0, 1, SIDE, gradient);
            return new Frame(fill, headerMask(new int[]{tint, tint}));
        }
        int[] tints = new int[3];
        int width = SIDE / 3, height = SIDE / 4;
        int[] strip = new int[width * height];
        for (int i = 0; i < tints.length; i++) {
            small.getPixels(strip, 0, width, width * i, SIDE - height, width, height);
            tints[i] = ArtworkColor.swatch(strip, 0xff302d36);
        }
        SampledBackdrop.blur(colors, new int[colors.length], SIDE, SIDE, 3);
        Bitmap cover = Bitmap.createBitmap(colors, SIDE, SIDE, Bitmap.Config.ARGB_8888);
        return new Frame(cover, headerMask(tints));
    }

    private static Bitmap headerMask(int[] tints) {
        Bitmap header = Bitmap.createBitmap(64, 256, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(header);
        Drawable mask = ChromeFade.gradient(Color.BLACK, true);
        mask.setBounds(0, 0, 64, 256);
        mask.draw(canvas);
        Paint gradient = new Paint(Paint.DITHER_FLAG);
        gradient.setShader(new LinearGradient(0, 0, 64, 0, tints, null, Shader.TileMode.CLAMP));
        gradient.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
        canvas.drawRect(0, 0, 64, 256, gradient);
        return header;
    }

    private void show(Frame next, String key) {
        if (fade != null) fade.cancel();
        previous = active == null || progress >= 1 || previous == null ? active :
                new Frame(freeze(previous.pixels, active.pixels, false), freeze(previous.header, active.header, true));
        active = next;
        visibleKey = key;
        if (previous == null || !ValueAnimator.areAnimatorsEnabled()) {
            previous = null;
            progress = 1;
            refresh();
            return;
        }
        progress = 0;
        fade = ValueAnimator.ofFloat(0, 1);
        fade.setDuration(480);
        fade.setInterpolator(new PathInterpolator(.4f, 0, .2f, 1));
        fade.addUpdateListener(a -> {
            progress = (float) a.getAnimatedValue();
            if (progress >= 1) previous = null;
            refresh();
        });
        fade.start();
    }

    private Bitmap freeze(Bitmap from, Bitmap to, boolean masked) {
        Bitmap combined = Bitmap.createBitmap(to.getWidth(), to.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(combined);
        Rect bounds = new Rect(0, 0, to.getWidth(), to.getHeight());
        if (masked) drawMaskedBlend(canvas, bounds, from, to);
        else drawBlend(canvas, bounds, from, to);
        return combined;
    }

    private void refresh() { invalidate(); header.invalidateSelf(); }

    private void drawBlend(Canvas canvas, Rect dest, Bitmap from, Bitmap to) {
        drawBlend(canvas, null, dest, from, to);
    }

    private void drawBlend(Canvas canvas, Rect sourceArea, Rect dest, Bitmap from, Bitmap to) {
        if (from != null && progress < 1) {
            bitmapPaint.setAlpha(255);
            canvas.drawBitmap(from, sourceArea, dest, bitmapPaint);
        }
        bitmapPaint.setAlpha(from == null ? 255 : Math.round(255 * progress));
        canvas.drawBitmap(to, sourceArea, dest, bitmapPaint);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (active == null) return;
        if (narration) destination.set(0, 0, getWidth(), getHeight());
        else {
            int side = Math.max(getWidth(), backdropSide), left = (getWidth() - side) / 2;
            destination.set(left, 0, left + side, side);
        }
        drawBlend(canvas, destination, previous == null ? null : previous.pixels, active.pixels);
        if (!narration) {
            if (destination.bottom < getHeight()) {
                // Clamp the last row like a CLAMP shader, including through the fade.
                destination.set(destination.left, destination.bottom, destination.right, getHeight());
                drawBlend(canvas, lastRow, destination, previous == null ? null : previous.pixels, active.pixels);
            }
            canvas.drawRect(0, 0, getWidth(), getHeight(), shade);
        }
    }

    private void drawMaskedBlend(Canvas canvas, Rect bounds, Bitmap from, Bitmap to) {
        if (from == null || progress >= 1) {
            drawBlend(canvas, bounds, null, to);
            return;
        }
        // Add weighted premultiplied samples so the shared translucent header mask keeps its alpha.
        int layer = canvas.saveLayer(bounds.left, bounds.top, bounds.right, bounds.bottom, null);
        int alpha = Math.round(255 * progress);
        bitmapPaint.setAlpha(255 - alpha);
        canvas.drawBitmap(from, null, bounds, bitmapPaint);
        bitmapPaint.setAlpha(alpha);
        bitmapPaint.setXfermode(ADD);
        canvas.drawBitmap(to, null, bounds, bitmapPaint);
        bitmapPaint.setXfermode(null);
        canvas.restoreToCount(layer);
    }

    private final class Header extends Drawable {
        @Override public void draw(Canvas canvas) {
            if (active != null) drawMaskedBlend(canvas, getBounds(),
                    previous == null ? null : previous.header, active.header);
        }
        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
