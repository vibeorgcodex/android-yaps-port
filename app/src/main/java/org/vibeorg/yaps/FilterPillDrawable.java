package org.vibeorg.yaps;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** Fill, elliptical lower glow and inward border of ServiceTopNav's selected tab. */
final class FilterPillDrawable extends Drawable {
    private static final int BASE = IosAccentDrawable.palette(0x805c28b1);
    private static final int GLOW = IosAccentDrawable.palette(0x4df1afe0);

    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF frame = new RectF();
    private final RectF border = new RectF();
    private final float stroke;
    private Shader glow;

    FilterPillDrawable(float density) {
        stroke = .67f * density;
    }

    @Override protected void onBoundsChange(Rect bounds) {
        frame.set(bounds);
        border.set(frame);
        border.inset(stroke / 2, stroke / 2);
        if (frame.isEmpty()) return;
        RadialGradient light = new RadialGradient(0, 0, 1,
                GLOW, 0, Shader.TileMode.CLAMP);
        Matrix transform = new Matrix();
        transform.setScale(frame.width() / 2, frame.height() * .7375f);
        transform.postTranslate(frame.centerX(), frame.bottom);
        light.setLocalMatrix(transform);
        glow = light;
    }

    @Override public void draw(Canvas canvas) {
        float radius = frame.height() / 2;
        ink.setStyle(Paint.Style.FILL);
        ink.setShader(null);
        ink.setColor(BASE);
        canvas.drawRoundRect(frame, radius, radius, ink);
        ink.setShader(glow);
        ink.setColor(0xffffffff);
        canvas.drawRoundRect(frame, radius, radius, ink);
        ink.setShader(null);
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(stroke);
        ink.setColor(0x4dffffff);
        canvas.drawRoundRect(border, border.height() / 2, border.height() / 2, ink);
    }

    @Override public void setAlpha(int alpha) {}
    @Override public void setColorFilter(ColorFilter filter) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
