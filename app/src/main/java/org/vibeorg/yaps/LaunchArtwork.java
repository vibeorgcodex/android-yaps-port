package org.vibeorg.yaps;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

/** SplashScreen.swift's edge-to-edge gradient and twelve-point Plus mark. */
final class LaunchArtwork extends View {
    private static final float[] MARK = {
            316.916f, 0, 281.268f, 109.688f, 375.411f, 109.688f, 375.411f, 146.25f,
            269.385f, 146.25f, 240.866f, 234, 200.647f, 234, 229.166f, 146.25f,
            131.807f, 146.25f, 143.702f, 109.688f, 241.049f, 109.688f, 276.697f, 0
    };
    private final Paint background = new Paint();
    private final Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path outline = new Path();

    LaunchArtwork(Context context) {
        super(context);
        setId(R.id.launch_artwork);
        mark.setColor(Color.WHITE);
        setClickable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        if (w == 0 || h == 0) return;
        background.setShader(new LinearGradient(0, h, w, 0,
                new int[]{0xffff5c4d, 0xffeb469f, 0xff8341ef},
                new float[]{0, .4f, 1}, Shader.TileMode.CLAMP));
        outline.rewind();
        float scale = w / 375f;
        outline.moveTo(MARK[0] * scale, MARK[1] * scale);
        for (int i = 2; i < MARK.length; i += 2) {
            outline.lineTo(MARK[i] * scale, MARK[i + 1] * scale);
        }
        outline.close();
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawRect(0, 0, getWidth(), getHeight(), background);
        canvas.drawPath(outline, mark);
    }
}
