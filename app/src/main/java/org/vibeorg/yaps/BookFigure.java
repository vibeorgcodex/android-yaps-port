package org.vibeorg.yaps;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** The same LTR book cover used in shelves, search, the mix, the reader and the action bar. */
final class BookFigure extends FrameLayout {
    private final Path outline = new Path();
    private final Paint spine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float fixedRadiusDp;
    private final ImageView artwork;
    private float spineWidth;

    BookFigure(Context context, View cover) {
        this(context, cover, -1);
    }

    BookFigure(Context context, View cover, float fixedRadiusDp) {
        super(context);
        this.fixedRadiusDp = fixedRadiusDp;
        artwork = findImage(cover);
        border.setStyle(Paint.Style.STROKE);
        border.setColor(0x14ffffff);
        // The outer half of the stroke is clipped to the cover's contour.
        border.setStrokeWidth(2 * .67f * getResources().getDisplayMetrics().density);
        addView(cover, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private static ImageView findImage(View view) {
        if (view instanceof ImageView) return (ImageView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                ImageView child = findImage(group.getChildAt(i));
                if (child != null) return child;
            }
        }
        return null;
    }

    // BookFigureGeometry in SwiftUI interpolates between the small, medium and large book sizes.
    static float dimension(float height, float small, float medium, float large) {
        if (height <= 114) return small * height / 114;
        if (height <= 159) return small + (medium - small) * (height - 114) / 45;
        if (height <= 192) return medium + (large - medium) * (height - 159) / 33;
        return large * height / 192;
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        float density = getResources().getDisplayMetrics().density;
        float heightDp = height / density;
        float radius = density * (fixedRadiusDp >= 0 ? fixedRadiusDp : dimension(heightDp, 8, 12, 12));
        outline.reset();
        outline.addRoundRect(0, 0, width, height, new float[]{0, 0, radius, radius, radius, radius, 0, 0}, Path.Direction.CW);
        spineWidth = density * dimension(heightDp, 12, 16, 20);
        spine.setShader(new LinearGradient(0, 0, Math.max(1f, spineWidth), 0,
                new int[]{0, 0x29000000, 0x14000000, 0}, new float[]{0, .3462f, .7f, 1}, Shader.TileMode.CLAMP));
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        int saved = canvas.save();
        canvas.clipPath(outline);
        canvas.drawColor(0xff1f1f1f);
        super.dispatchDraw(canvas);
        if (artwork == null || artwork.getDrawable() != null) {
            // A neutral gray at 16% produces the 8%-white difference blend on opaque covers.
            canvas.drawColor(0x29808080);
            canvas.drawRect(0, 0, spineWidth, getHeight(), spine);
            canvas.drawPath(outline, border);
        }
        canvas.restoreToCount(saved);
    }
}
