package org.vibeorg.yaps;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** One transport glyph for both intervals, with the actual number inside its arrow. */
final class AudiobookSkip extends View {
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path head = new Path();
    private final int seconds;
    AudiobookSkip(Context context, int seconds) {
        super(context);
        this.seconds=seconds;
        pen.setColor(Color.WHITE);
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.setStrokeJoin(Paint.Join.ROUND);
        pen.setTextAlign(Paint.Align.CENTER);
        pen.setTypeface(IosAssets.text(context,true));
        setContentDescription(seconds < 0 ? "Назад на 5 секунд" : "Вперёд на 95 секунд");
    }
    @Override protected void onDraw(Canvas canvas) {
        float density=getResources().getDisplayMetrics().density;
        canvas.save();
        canvas.translate(getWidth()/2f, getHeight()/2f);
        canvas.scale(density,density);
        if (seconds<0) canvas.scale(-1,1);
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeWidth(2);
        canvas.drawArc(-14,-13,14,15,-48,309,false,pen);
        head.reset();
        head.moveTo(-2,-18); head.lineTo(2,-13); head.lineTo(-3,-9);
        canvas.drawPath(head,pen);
        if (seconds<0) canvas.scale(-1,1);
        pen.setStyle(Paint.Style.FILL);
        pen.setTextSize(12);
        canvas.drawText(Integer.toString(Math.abs(seconds)),0,5.5f,pen);
        canvas.restore();
    }
}
