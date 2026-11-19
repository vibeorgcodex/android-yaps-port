package org.vibeorg.yaps;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorSpace;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** AccentButtonSurface.swift's base, spark, and inward border. */
final class IosAccentDrawable extends Drawable {
    private static final int[] BASE = colors(0xff291a54, 0xff5c28b1, 0xff9227d5, 0xffe668e5, 0xfff4bbe5);
    private static final int[] SPARK = colors(0x5af4dad9, 0x50f678a4, 0x2af678a4, 0x008216c5);
    private static final int[] BORDER = {0x1affffff, 0x59ffffff, 0x00ffffff};

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shape = new Path();
    private final RectF frame = new RectF();
    private final RectF inset = new RectF();
    private final float density;
    private Shader base;
    private Shader spark;
    private Shader border;

    IosAccentDrawable(Context context) {
        density = context.getResources().getDisplayMetrics().density;
    }

    @Override protected void onBoundsChange(Rect bounds) {
        float width = bounds.width();
        float height = bounds.height();
        if (width <= 0 || height <= 0) return;
        frame.set(bounds);
        shape.rewind();
        shape.addRoundRect(frame, height / 2, height / 2, Path.Direction.CW);
        inset.set(frame);
        inset.inset(density / 2, density / 2);
        base = linear(.9588f, .3202f, -.2382f, BASE,
                new float[]{0, .3977f, .5852f, .8224f, 1});
        border = linear(-1.0931f, .2017f, .9061f, BORDER, new float[]{0, .4759f, 1});
        RadialGradient flare = new RadialGradient(0, 0, 1, SPARK,
                new float[]{0, .28f, .52f, 1}, Shader.TileMode.CLAMP);
        Matrix transform = new Matrix();
        transform.setScale(.2723f * width, .1059f * height);
        transform.postTranslate(frame.left + .2676f * width, frame.top);
        flare.setLocalMatrix(transform);
        spark = flare;
    }

    private LinearGradient linear(float a, float b, float c, int[] colors, float[] stops) {
        float gx = a / frame.width();
        float gy = b / frame.height();
        float length = gx * gx + gy * gy;
        float dx = gx / length;
        float dy = gy / length;
        float x = frame.left - c * dx;
        float y = frame.top - c * dy;
        return new LinearGradient(x, y, x + dx, y + dy, colors, stops, Shader.TileMode.CLAMP);
    }

    @Override public void draw(Canvas canvas) {
        if (base == null) return;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(base);
        canvas.drawPath(shape, paint);
        paint.setShader(spark);
        canvas.drawPath(shape, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(density);
        paint.setShader(border);
        canvas.drawRoundRect(inset, inset.height() / 2, inset.height() / 2, paint);
    }

    @Override public void getOutline(Outline outline) {
        outline.setRoundRect(getBounds(), getBounds().height() / 2f);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    static int palette(int color) {
        return Color.valueOf(Color.red(color) / 255f, Color.green(color) / 255f,
                Color.blue(color) / 255f, Color.alpha(color) / 255f,
                ColorSpace.get(ColorSpace.Named.DISPLAY_P3)).toArgb();
    }

    private static int[] colors(int... colors) {
        for (int i = 0; i < colors.length; i++) colors[i] = palette(colors[i]);
        return colors;
    }
}
