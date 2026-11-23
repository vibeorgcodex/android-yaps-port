package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.SystemClock;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Release each section's provider response explicitly, including empty and failed responses. */
final class DetailLoadChecks {
    static String run(Instrumentation runner, MainActivity host) {
        Catalog.Item track = new Catalog.Item("qa-skeleton-track", "track", "Север", "Группа", "", "", "", "");
        LinearLayout content = ui(runner, () -> {
            LinearLayout layout = new IosShelfUi(host).column();
            layout.setBackgroundColor(Color.BLACK);
            FrameLayout root = host.findViewById(android.R.id.content);
            root.addView(layout, new FrameLayout.LayoutParams(-1, host.dp(190)));
            return layout;
        });
        try {
            for (DetailLoadSlot.Shape shape : DetailLoadSlot.Shape.values()) {
                DetailLoadSlot slot = ui(runner, () -> new DetailLoadSlot(host, shape, "Ожидание"));
                for (int phase = 0; phase < 3; phase++) {
                    ui(runner, () -> { content.removeAllViews(); slot.pending(content); return null; });
                    await(runner, () -> content.getChildCount() == 1 && content.getChildAt(0).isShown()
                            && content.getChildAt(0).getHeight() > 0);
                    Bitmap pixels = ui(runner, () -> {
                        View skeleton = content.getChildAt(0);
                        Bitmap bitmap = Bitmap.createBitmap(skeleton.getWidth(), skeleton.getHeight(), Bitmap.Config.ARGB_8888);
                        skeleton.draw(new Canvas(bitmap));
                        return bitmap;
                    });
                    int ink = pixels.getPixel(host.dp(20), host.dp(25));
                    int gap = pixels.getPixel(host.dp(20), host.dp(4));
                    pixels.recycle();
                    if (Color.alpha(ink) <= 150 || Color.alpha(gap) >= 10) throw new AssertionError(shape + ": missing skeleton geometry");
                    int response = phase;
                    DetailLoadSlot.Result loaded = DetailLoadSlot.Result.fetch(() -> {
                        if (response == 2) throw new IOException("offline");
                        return response == 0 ? Collections.singletonList(track) : Collections.emptyList();
                    }, Collections.emptyList());
                    ui(runner, () -> {
                        slot.finish(content, loaded, "Пусто", "Не удалось загрузить");
                        if (!loaded.items.isEmpty()) content.addView(new DetailSections(host).trackRow(loaded.items.get(0), 1));
                        return null;
                    });
                    String expected = phase == 0 ? "1. Север" : phase == 1 ? "Пусто" : "Не удалось загрузить";
                    if (!ui(runner, () -> {
                        View row = content.getChildAt(0);
                        return content.getChildCount() == 1 && !(row instanceof DetailLoadSlot.Skeleton)
                                && (expected.contentEquals(row instanceof TextView ? ((TextView) row).getText() : row.getContentDescription()));
                    })) throw new AssertionError(shape + ": bad terminal state " + expected);
                }
            }

            DetailLoadSlot fast = ui(runner, () -> new DetailLoadSlot(host, DetailLoadSlot.Shape.TRACKS, "Кэш"));
            ui(runner, () -> {
                content.removeAllViews();
                fast.pending(content);
                if (content.getChildAt(0).getVisibility() != View.GONE) throw new AssertionError("Fast response flashed a skeleton");
                fast.finish(content, new DetailLoadSlot.Result(Collections.singletonList(track), false), "Пусто", "Ошибка");
                return null;
            });
            SystemClock.sleep(220);
            if (ui(runner, content::getChildCount) != 0) throw new AssertionError("Delayed placeholder returned after cache hit");
            return "Track and shelf skeleton geometry; six controlled loading→content/empty/error transitions; no flash after a fast response";
        } finally {
            ui(runner, () -> {
                ((FrameLayout) content.getParent()).removeView(content);
                return null;
            });
        }
    }

    private static void await(Instrumentation runner, Supplier<Boolean> test) {
        long until = SystemClock.uptimeMillis() + 5000;
        do {
            if (ui(runner, test)) return;
            SystemClock.sleep(24);
        } while (SystemClock.uptimeMillis() < until);
        throw new AssertionError("Loading placeholder did not appear");
    }

    private static <T> T ui(Instrumentation runner, Supplier<T> read) {
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        runner.runOnMainSync(() -> {
            try { value.set(read.get()); } catch (Throwable failure) { error.set(failure); }
        });
        if (error.get() != null) throw new AssertionError(error.get());
        return value.get();
    }

    private DetailLoadChecks() {}
}
