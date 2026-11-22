package org.vibeorg.yaps;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

/** YS Display headline with the Figma baseline and room for ink outside its 100% line box. */
final class MusicHeadline extends View {
    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final String original;
    private String displayed = "";
    private final float baseline;

    MusicHeadline(Context context, String title, float sizeSp, int color) {
        super(context);
        original = title;
        paint.setColor(color);
        paint.setTypeface(IosAssets.display(context, true));
        paint.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, sizeSp,
                getResources().getDisplayMetrics()));
        // The iOS recording uses the default figures of the original YS Display Bold cut.
        Paint.FontMetrics m = paint.getFontMetrics();
        baseline = (paint.getTextSize() - (m.descent - m.ascent)) * .5f - m.ascent;
        setContentDescription(title);
    }

    @Override protected void onMeasure(int width, int height) {
        int naturalWidth = (int) Math.ceil(paint.measureText(original));
        int naturalHeight = (int) Math.ceil(Math.max(paint.getTextSize(), baseline + paint.descent()) + 1);
        setMeasuredDimension(resolveSize(naturalWidth, width), resolveSize(naturalHeight, height));
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        displayed = TextUtils.ellipsize(original, paint, w, TextUtils.TruncateAt.END).toString();
    }

    @Override protected void onDraw(Canvas canvas) { canvas.drawText(displayed, 0, baseline, paint); }
}
