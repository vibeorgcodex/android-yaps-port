package org.vibeorg.yaps;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Layout tests exercise real text, cover and scroll views at the window's current density. */
final class ShelfComponentChecks {
    static boolean shelves(MainActivity host, int width) {
        if (!chevron(host)) return false;
        CatalogShelves shelves = new CatalogShelves(host);
        List<Catalog.Item> books = new ArrayList<>(), tracks = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            books.add(new Catalog.Item("book" + i, "book", "Книга " + i, "Автор " + i, "", "", "", ""));
            tracks.add(new Catalog.Item("track" + i, "track", "Трек " + i, "Исполнитель " + i, "", "", "", ""));
        }
        LinearLayout feed = new LinearLayout(host);
        feed.setOrientation(LinearLayout.VERTICAL);
        shelves.media(feed, "Топ книг", books, 3, true, null);
        shelves.tracks(feed, "Популярная музыка", tracks);
        int exact = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
        feed.measure(exact, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        feed.layout(0, 0, width, feed.getMeasuredHeight());
        HorizontalScrollView viewport = (HorizontalScrollView) feed.getChildAt(1);
        LinearLayout strip = (LinearLayout) viewport.getChildAt(0);
        if (strip.getChildCount() != 10 || strip.getClipChildren() || strip.getClipToPadding()) return false;
        int peek = host.dp(24);
        boolean nextVisible = false;
        for (int i = 0; i < strip.getChildCount(); i++) {
            FrameLayout card = (FrameLayout) strip.getChildAt(i);
            if (!(card.getChildAt(0) instanceof BookFigure) || card.getClipChildren()) return false;
            LinearLayout labels = (LinearLayout) card.getChildAt(1);
            if (labels.getBottom() > card.getHeight()
                    || !("Автор " + i).contentEquals(((TextView) labels.getChildAt(1)).getText())) return false;
            View rank = card.getChildAt(2);
            if (rank.getTop() < 0 || rank.getBottom() > labels.getTop()) return false;
            if (card.getLeft() < width && card.getRight() > width) {
                nextVisible = Math.abs(width - card.getLeft() - peek) <= host.dp(3);
            }
        }
        if (!nextVisible) return false;
        ViewGroup playlist = (ViewGroup) feed.getChildAt(2);
        HorizontalScrollView clip = (HorizontalScrollView) playlist.getChildAt(1);
        LinearLayout columns = (LinearLayout) clip.getChildAt(0);
        LinearLayout second = (LinearLayout) columns.getChildAt(1);
        View firstRow = second.getChildAt(0);
        // Measure visible cover pixels, accounting for the inset inside the second column.
        return Math.abs(clip.getWidth() - second.getLeft() - firstRow.getPaddingLeft() - peek) <= host.dp(1);
    }

    private static boolean chevron(MainActivity host) {
        View arrow = new IosShelfUi(host).headingLabel("Музыка", true).getChildAt(1);
        int side = host.dp(20);
        int exact = View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY);
        arrow.measure(exact, exact);
        arrow.layout(0, 0, side, side);
        Bitmap pixels = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
        try {
            arrow.draw(new Canvas(pixels));
            int maxAlpha = 0;
            for (int y = 0; y < side; y++) {
                for (int x = 0; x < side; x++) {
                    maxAlpha = Math.max(maxAlpha, Color.alpha(pixels.getPixel(x, y)));
                }
            }
            return maxAlpha >= 100 && maxAlpha <= Color.alpha(IosShelfUi.SUBTITLE);
        } finally {
            pixels.recycle();
        }
    }

    static boolean discovery(MainActivity host, SearchView search) {
        List<Catalog.Item> books = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            books.add(new Catalog.Item("book" + i, "book", "Книга " + i, "Автор", "", "", "", ""));
        }
        FrameLayout parent = new FrameLayout(host);
        HorizontalScrollView rail = search.discoveryRail(books);
        parent.addView(rail, new FrameLayout.LayoutParams(-1, -2));
        // The tablet window is wider than the app. Resize the same parent again to simulate split screen.
        for (int limit : new int[]{1100, 331}) {
            int window = host.dp(1366);
            int inner = host.dp(limit);
            int left = (window - inner) / 2;
            parent.setPadding(left, 0, window - inner - left, 0);
            parent.measure(View.MeasureSpec.makeMeasureSpec(window, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            parent.layout(0, 0, window, parent.getMeasuredHeight());
            if (rail.getWidth() != inner) return false;
            LinearLayout strip = (LinearLayout) rail.getChildAt(0);
            boolean peek = false;
            for (int i = 0; i < strip.getChildCount(); i++) {
                View tile = strip.getChildAt(i);
                if (tile.getLeft() < inner && tile.getRight() > inner) {
                    peek = Math.abs(inner - tile.getLeft() - host.dp(24)) <= host.dp(3);
                }
            }
            if (!peek) return false;
        }
        return true;
    }

    static boolean bookGlow(ServiceSwipeStrip strip, FrameLayout layers) {
        if (strip == null || layers == null || layers.getChildCount() < 2) return false;
        long down = SystemClock.uptimeMillis();
        float center = strip.getWidth() * .5f, y = strip.getHeight() * .5f;
        float step = 0;
        for (int i = 0; i < strip.getChildCount(); i++) {
            View page = strip.getChildAt(i);
            if (Integer.valueOf(1).equals(page.getTag())) step = page.getTranslationX();
        }
        if (step <= 0) return false;
        send(strip, down, MotionEvent.ACTION_DOWN, center, y);
        try {
            for (float progress : new float[]{-.25f, -.5f, -.75f, .25f, .5f, .75f}) {
                send(strip, down, MotionEvent.ACTION_MOVE, center + step * progress, y);
                int opaque = 0, blending = 0;
                for (int i = 0; i < layers.getChildCount(); i++) {
                    float opacity = layers.getChildAt(i).getAlpha();
                    if (opacity == 1f) opaque++;
                    if (Math.abs(opacity - Math.abs(progress)) < .01f) blending++;
                }
                if (opaque != 1 || blending != 1) return false;
            }
            return true;
        } finally {
            send(strip, down, MotionEvent.ACTION_MOVE, center, y);
            send(strip, down, MotionEvent.ACTION_CANCEL, center, y);
        }
    }

    private static void send(View view, long down, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
        try {
            view.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    private ShelfComponentChecks() {}
}
