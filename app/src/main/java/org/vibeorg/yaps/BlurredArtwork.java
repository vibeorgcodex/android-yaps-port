package org.vibeorg.yaps;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** A static artwork backdrop; animated overlays and the original cover stay sharp. */
final class BlurredArtwork extends FrameLayout {
    static View wrap(MainActivity host, View photo, int radiusDp) {
        if (Build.VERSION.SDK_INT >= 31) {
            int radius = host.dp(radiusDp);
            photo.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
            return photo;
        }
        return new BlurredArtwork(host, photo, radiusDp);
    }

    private final View photo;
    private final ImageView image;
    private final int stride, radius;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF bounds = new RectF();
    private Bitmap texture;
    private Canvas sample;
    private Drawable lastDrawable;
    private boolean freshSize;

    private BlurredArtwork(MainActivity host, View photo, int radiusDp) {
        super(host);
        this.photo = photo;
        image = imageIn(photo);
        stride = Math.max(1, host.dp(8));
        radius = Math.max(1, Math.round(host.dp(radiusDp) / (float)stride));
        addView(photo, new LayoutParams(-1, -1));
    }

    private static ImageView imageIn(View view) {
        if (view instanceof ImageView) return (ImageView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                ImageView image = imageIn(group.getChildAt(i));
                if (image != null) return image;
            }
        }
        return null;
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        bounds.set(0, 0, width, height);
        if (width <= 0 || height <= 0) return;
        int columns = Math.max(1, (width + stride - 1) / stride);
        int rows = Math.max(1, (height + stride - 1) / stride);
        texture = Bitmap.createBitmap(columns, rows, Bitmap.Config.ARGB_8888);
        sample = new Canvas(texture);
        sample.scale(columns / (float)width, rows / (float)height);
        freshSize = true;
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        if (texture == null || bounds.isEmpty()) return;
        Drawable drawable = image == null ? null : image.getDrawable();
        if (freshSize || lastDrawable != drawable) {
            texture.eraseColor(Color.BLACK);
            photo.draw(sample);
            SampledBackdrop.blur(texture, radius);
            lastDrawable = drawable;
            freshSize = false;
        }
        canvas.drawBitmap(texture, null, bounds, paint);
    }
}
