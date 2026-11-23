package org.vibeorg.yaps;

import android.content.Context;
import android.graphics.Paint;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;

/** Fits the real shaped artist credit into the one- or two-line nameplate. */
final class WaveArtistTitle extends TextView {
    private String measuredText = "";
    private int measuredWidth = -1, measuredHeight = -1;

    WaveArtistTitle(Context context) {
        super(context);
        setTypeface(IosAssets.display(context, true));
        setGravity(Gravity.CENTER);
        setIncludeFontPadding(false);
        setEllipsize(TextUtils.TruncateAt.END);
        setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        String value = getText().toString();
        int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
        if (width > 0 && (width != measuredWidth || height != measuredHeight || !value.equals(measuredText))) {
            measuredWidth = width;
            measuredHeight = height;
            measuredText = value;
            TextPaint probe = new TextPaint(getPaint());
            float scale = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1, getResources().getDisplayMetrics());
            int size = 56;
            int lines = 1;
            for (; size >= 32; size--) {
                probe.setTextSize(scale * size);
                Paint.FontMetricsInt fm = probe.getFontMetricsInt();
                if (probe.measureText(value) <= width && fm.descent - fm.ascent <= height) break;
            }
            if (size < 32) {
                lines = 2;
                for (size = 32; size > 24; size--) {
                    probe.setTextSize(scale * size);
                    StaticLayout layout = StaticLayout.Builder.obtain(value, 0, value.length(), probe, width)
                            .setIncludePad(false).setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE).build();
                    if (layout.getLineCount() <= 2 && layout.getHeight() <= height) break;
                }
            }
            setMaxLines(lines);
            setTextSize(TypedValue.COMPLEX_UNIT_PX, scale * size);
        }
        super.onMeasure(widthSpec,heightSpec);
    }
}
