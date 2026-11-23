package org.vibeorg.yaps;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import java.util.Locale;

/** Visible provisional artwork for an artist with neither a portrait nor a cached release. */
final class ArtistMonogram extends GradientDrawable {
    final String initials;
    private final Paint letters = new Paint(Paint.ANTI_ALIAS_FLAG);

    ArtistMonogram(Context context, String name) {
        float hue = Math.floorMod(name.toLowerCase(Locale.ROOT).hashCode(), 360);
        setOrientation(Orientation.TL_BR);
        setColors(new int[]{Color.HSVToColor(new float[]{hue, .52f, .52f}),
                Color.HSVToColor(new float[]{(hue + 25) % 360, .48f, .23f})});
        initials = HomeMusicCaption.initials(name);
        letters.setTypeface(IosAssets.text(context, true));
        letters.setColor(0xe8ffffff);
        letters.setTextAlign(Paint.Align.CENTER);
    }

    @Override public void draw(Canvas canvas) {
        super.draw(canvas);
        Rect box = getBounds();
        letters.setTextSize(Math.min(box.width(), box.height()) * .33f);
        float baseline = box.exactCenterY() - (letters.ascent() + letters.descent()) / 2f;
        canvas.drawText(initials, box.exactCenterX(), baseline, letters);
    }
}
