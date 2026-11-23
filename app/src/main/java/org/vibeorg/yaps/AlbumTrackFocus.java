package org.vibeorg.yaps;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.List;

/** Scroll and one temporary row highlight when an album was opened from a search hit. */
final class AlbumTrackFocus {
    final Catalog.Item track;
    private int focusedIndex = -1;

    AlbumTrackFocus(Catalog.Item track) { this.track = track; }

    List<Catalog.Item> includeTrack(List<Catalog.Item> rows) {
        for (Catalog.Item row : rows) if (row.key().equals(track.key())) return rows;
        // Preserve the known recording while a partial or offline track list is on screen.
        List<Catalog.Item> result = new ArrayList<>(rows);
        result.add(track);
        return result;
    }

    void bind(ScrollView scroll, View row, int index) {
        if (row.getHeight() == 0) {
            row.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                      int oldL, int oldT, int oldR, int oldB) {
                    if (b <= t) return;
                    v.removeOnLayoutChangeListener(this);
                    bind(scroll, row, index);
                }
            });
            return;
        }
        row.postDelayed(() -> {
            if (!row.isShown() || !row.isAttachedToWindow() || row.getHeight() == 0 || focusedIndex == index) return;
            Rect bounds = new Rect(0, 0, row.getWidth(), row.getHeight());
            scroll.offsetDescendantRectToMyCoords(row, bounds);
            int maxScroll = Math.max(0, scroll.getChildAt(0).getHeight() - scroll.getHeight());
            int y = Math.min(maxScroll, Math.max(0, bounds.centerY() - scroll.getHeight() / 2));
            boolean motion = ValueAnimator.areAnimatorsEnabled() && y != scroll.getScrollY();
            ObjectAnimator travel = ObjectAnimator.ofInt(scroll, "scrollY", scroll.getScrollY(), y);
            travel.setInterpolator(new AccelerateDecelerateInterpolator());
            travel.setDuration(motion ? 600 : 0);
            travel.start();
            ColorDrawable shade = new ColorDrawable(android.graphics.Color.WHITE);
            shade.setAlpha(0);
            row.setBackground(shade);
            row.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {}
                @Override public void onViewDetachedFromWindow(View v) {
                    travel.cancel();
                    row.setActivated(false);
                    shade.setAlpha(0);
                    row.removeOnAttachStateChangeListener(this);
                }
            });
            row.postDelayed(() -> {
                if (!row.isShown() || !row.isAttachedToWindow()) return;
                focusedIndex = index;
                row.setActivated(true);
                ObjectAnimator.ofInt(shade, "alpha", 0, 20).setDuration(250).start();
                row.postDelayed(() -> {
                    row.setActivated(false);
                    ObjectAnimator.ofInt(shade, "alpha", shade.getAlpha(), 0).setDuration(600).start();
                }, 1250);
            }, motion ? 600 : 0);
        }, 50);
    }
}
