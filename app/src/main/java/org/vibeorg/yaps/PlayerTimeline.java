package org.vibeorg.yaps;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.widget.SeekBar;

/** Shared capsule scrubber for music, video and spoken-word playback. */
final class PlayerTimeline {
    static SeekBar create(Context context, String description, int height) {
        float density = context.getResources().getDisplayMetrics().density;
        int pixels = Math.round(height * density);
        SeekBar bar = new SeekBar(context);
        bar.setContentDescription(description);
        bar.setThumb(new ColorDrawable(Color.TRANSPARENT));
        bar.setThumbOffset(0);
        int pad = Math.round(6 * density);
        bar.setPadding(pad, 0, pad, 0);
        bar.setSplitTrack(false);
        GradientDrawable base = new GradientDrawable();
        base.setColor(height == 6 ? 0x15ffffff : 0x38ffffff);
        base.setCornerRadius(pixels);
        LayerDrawable track = new LayerDrawable(new Drawable[]{base, new TrackCapsule(Color.WHITE, height == 6)});
        track.setId(0, android.R.id.background);
        track.setId(1, android.R.id.progress);
        for (int i = 0; i < 2; i++) {
            track.setLayerHeight(i, pixels);
            track.setLayerGravity(i, Gravity.CENTER_VERTICAL | Gravity.FILL_HORIZONTAL);
        }
        bar.setProgressDrawable(track);
        return bar;
    }

    private static final class TrackCapsule extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean showZero;

        TrackCapsule(int color, boolean showZero) {
            paint.setColor(color);
            this.showZero = showZero;
        }

        @Override public void draw(Canvas canvas) {
            Rect box = getBounds();
            if (getLevel() == 0 && !showZero) return;
            float width = Math.max(box.height(), box.width() * (getLevel() / 10000f));
            float radius = box.height() / 2f;
            canvas.drawRoundRect(box.left, box.top, box.left + width, box.bottom, radius, radius, paint);
        }

        @Override protected boolean onLevelChange(int level) {
            invalidateSelf();
            return true;
        }

        @Override public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
        }

        @Override public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private PlayerTimeline() {}
}
