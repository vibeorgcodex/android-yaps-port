package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;

/** Exercise the production edition route at three stages of a cold open, plus the mixed saved shelf. */
final class BookEditionChecks {
    private static final int SIDE = 96;

    static String run(Instrumentation runner, MainActivity host) {
        Catalog catalog = new Catalog(host);
        Catalog.Item crime = get(catalog, "open-book-crime-punishment");
        Catalog.Item war = get(catalog, "open-book-war-and-peace-1");
        Catalog.Item audio = get(catalog, "open-reading-shark");
        Catalog.Item story = BookVersions.printEdition(catalog, audio);
        BookMetrics stats = new BookMetrics(crime);
        check(stats.pages(-1) == 672 && stats.readers(-1) == new BookMetrics(crime).readers(-1)
                && stats.listeners(-1) > 0 && stats.listeners(19) == 19, "reported and stable seeded stats");
        String url = "https://content.img-gorod.ru/covers/123.jpg";
        String source = "<meta property='og:title' content='Преступление и наказание'><meta content='" + url + "' property='og:image'>";
        check(url.equals(BookEditionArt.metadata(crime.url, source)) && BookEditionArt.metadata(war.url, source).isEmpty()
                && BookEditionArt.metadata(crime.url, source.replace("content.img-gorod.ru", "example.org")).isEmpty(),
                "match retailer product title and cover host");

        Bitmap expected = ui(runner, () -> renderAsset(host, audio));
        Bitmap printed = ui(runner, () -> renderAsset(host, story));
        int different = difference(printed, expected);
        check(different > 18, "audio and print pixels distinguish the editions: " + different);
        check(ui(runner, () -> difference(renderAsset(host, crime), renderAsset(host, war))) > 22,
                "two Russian retail covers have distinct pixels");

        // Capture synchronously inside open(), before layout/network callbacks can replace the figure.
        Bitmap cold = ui(runner, () -> {
            host.open(audio);
            return displayed(host, audio);
        });
        SystemClock.sleep(175);
        Bitmap middle = ui(runner, () -> displayed(host, audio));
        SystemClock.sleep(500);
        Bitmap settled = ui(runner, () -> displayed(host, audio));
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            Bitmap sampled = new Bitmap[]{cold, middle, settled}[i];
            String name = new String[]{"cold", "mid", "final"}[i];
            int error = difference(sampled, expected);
            check(error < 2, name + " edition differs from its own square asset: " + error);
            result.append(" ").append(name).append(" MAE=").append(error);
        }
        String paths = save(host, "cold", cold) + save(host, "mid", middle) + save(host, "final", settled);
        runner.runOnMainSync(() -> {
            BookCoverPager pager = new BookCoverPager(host, crime, null, unused -> {});
            FrameLayout slot = (FrameLayout) pager.getChildAt(1);
            check(slot.getChildCount() == 0 && slot.getBackground() != null,
                    "an unknown recording opens with the neutral figure");
            pager.setAudioCover(audio);
            View ownEdition = slot.getChildAt(0);
            pager.setAudioCover(audio);
            check(slot.getChildAt(0) == ownEdition, "repeated binding preserves the same figure");
        });

        String warTimeline = warTimeline(runner, host, war);
        boolean savedPrint = ui(runner, () -> host.isSaved(crime));
        boolean savedAudio = ui(runner, () -> host.isSaved(audio));
        int[] measured = null;
        try {
            runner.runOnMainSync(() -> {
                if (!savedPrint) host.toggleSaved(crime);
                if (!savedAudio) host.toggleSaved(audio);
                host.showTab(4);
            });
            long until = SystemClock.uptimeMillis() + 8000;
            while (measured == null && SystemClock.uptimeMillis() < until) {
                measured = ui(runner, () -> {
                    ViewGroup printCell = card(host.getWindow().getDecorView(), crime.title, true);
                    ViewGroup audioCell = card(host.getWindow().getDecorView(), audio.title, false);
                    if (printCell == null || audioCell == null) return null;
                    View a = printCell.getChildAt(0), b = audioCell.getChildAt(0);
                    return a.getHeight() == 0 || b.getHeight() == 0 ? null :
                            new int[]{a.getWidth(), a.getHeight(), b.getWidth(), b.getHeight()};
                });
                if (measured == null) SystemClock.sleep(80);
            }
            check(measured != null, "both saved editions laid out on the collection route");
            check(measured[0] < measured[1] && Math.abs(measured[2] - measured[3]) <= 1
                    && Math.abs(measured[1] - measured[3]) <= 1,
                    "height/square geometry " + java.util.Arrays.toString(measured));
        } finally {
            runner.runOnMainSync(() -> {
                if (host.isSaved(audio) != savedAudio) host.toggleSaved(audio);
                if (host.isSaved(crime) != savedPrint) host.toggleSaved(crime);
            });
        }
        return "Same-edition RGB samples over 675 ms (96×96 component rasters):" + result
                + "; print/audio distance " + different + "; measured saved print and audiobook width/height px "
                + java.util.Arrays.toString(measured) + "." + warTimeline + paths;
    }

    private static String warTimeline(Instrumentation runner, MainActivity host, Catalog.Item war) {
        Bitmap print = ui(runner, () -> renderAsset(host, war));
        Bitmap cold = ui(runner, () -> {
            host.open(war);
            BookCoverPager pager = host.findViewById(R.id.detail_header);
            FrameLayout slot = (FrameLayout) pager.getChildAt(1);
            check(slot.getChildCount() == 0, "War and Peace print opened with an unknown audio edition");
            return drawSlot(slot);
        });
        int neutral = Color.rgb(35, 35, 41);
        check(cold.getPixel(SIDE / 2, SIDE / 2) == neutral && difference(cold, print) > 18,
                "War and Peace has no squashed print cover on the first draw");
        SystemClock.sleep(550);
        Bitmap loaded = ui(runner, () -> {
            BookCoverPager pager = host.findViewById(R.id.detail_header);
            return drawSlot((FrameLayout) pager.getChildAt(1));
        });
        check(difference(loaded, print) > 18, "the resolved recording never uses the print figure");
        // Drive the normal ImageView decoder callback with a test-only square for this edition.
        // Only test code provides these pixels; the APK catalogue has no fabricated audio cover.
        Bitmap supplied = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888);
        for (int y = 0; y < SIDE; y++) for (int x = 0; x < SIDE; x++)
            supplied.setPixel(x, y, (x < SIDE / 2) == (y < SIDE / 2) ? 0xff458de2 : 0xffe6a644);
        Bitmap[] samples = ui(runner, () -> {
            BookCoverPager pager = host.findViewById(R.id.detail_header);
            FrameLayout slot = (FrameLayout) pager.getChildAt(1);
            Catalog.Item recording = new Catalog.Item("qa-war-audio", "audiobook", war.title, war.subtitle,
                    "", "asset:qaPendingWarSquare", "", "");
            pager.setAudioCover(recording);
            ImageView image = (ImageView) slot.getChildAt(0);
            // Layout must precede the synchronously delivered bitmap (as in a cached HTTP response).
            drawSlot(slot);
            image.setImageBitmap(supplied);
            Bitmap first = drawSlot(slot);  // Starts TransitionDrawable's clock on this draw.
            SystemClock.sleep(90);
            Bitmap midway = drawSlot(slot);
            SystemClock.sleep(135);
            return new Bitmap[]{first, midway, drawSlot(slot)};
        });
        int start = centreError(samples[0], supplied), mid = centreError(samples[1], supplied);
        int end = centreError(samples[2], supplied);
        check(end <= 1, "the eventual square is the supplied audio edition: " + end);
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            check(mid > end + 3 && mid < start - 3, "the late cover fades between distinct pixel states "
                    + start + "/" + mid + "/" + end);
        }
        return " War and Peace print-open: cold/resolved distance from print: " + difference(cold, print)
                + "/" + difference(loaded, print) + ". Controlled late decoder callback RGB errors from final: "
                + start + "/" + mid + "/" + end + "."
                + save(host, "war-cold", cold) + save(host, "war-resolved", loaded)
                + save(host, "war-fade-start", samples[0]) + save(host, "war-fade-mid", samples[1])
                + save(host, "war-fade-final", samples[2]);
    }

    private static int centreError(Bitmap actual, Bitmap expected) {
        int x = SIDE / 4, y = SIDE / 4;
        int a = actual.getPixel(x,y), b = expected.getPixel(x,y);
        return (Math.abs(Color.red(a) - Color.red(b)) + Math.abs(Color.green(a) - Color.green(b))
                + Math.abs(Color.blue(a) - Color.blue(b))) / 3;
    }

    private static Bitmap drawSlot(FrameLayout slot) {
        int size = slot.getWidth() > 0 ? slot.getWidth() : SIDE;
        int exact = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY);
        slot.measure(exact, exact);
        slot.layout(slot.getLeft(), slot.getTop(), slot.getLeft() + size, slot.getTop() + size);
        Bitmap picture = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(picture);
        canvas.scale(SIDE / (float)size, SIDE / (float)size);
        slot.draw(canvas);
        return picture;
    }

    private static Bitmap displayed(MainActivity host, Catalog.Item item) {
        BookCoverPager pager = host.findViewById(R.id.detail_header);
        FrameLayout slot = (FrameLayout) pager.getChildAt(1);
        check(slot.getChildCount() == 1, "correct square cover available in the first draw");
        ImageView art = (ImageView)slot.getChildAt(0);
        check(item.key().equals(art.getTag()), "correct audio identity on the card");
        return raster(art.getDrawable());
    }

    private static Bitmap renderAsset(MainActivity host, Catalog.Item item) {
        String key = item.image.startsWith("asset:") ? item.image.substring(6) : IosAssets.artworkKey(item);
        return raster(IosAssets.image(host, key, host.dp(252)));
    }

    private static Bitmap raster(Drawable source) {
        check(source != null, "decoded source edition art");
        Bitmap bitmap = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888);
        android.graphics.Rect original = source.copyBounds();
        source.setBounds(0, 0, SIDE, SIDE);
        source.draw(new Canvas(bitmap));
        source.setBounds(original);
        return bitmap;
    }

    private static int difference(Bitmap a, Bitmap b) {
        long sum = 0;
        for (int y = 0; y < SIDE; y++)
            for (int x = 0; x < SIDE; x++) {
                int p = a.getPixel(x,y), q = b.getPixel(x,y);
                sum += Math.abs(Color.red(p)-Color.red(q)) + Math.abs(Color.green(p)-Color.green(q))
                        + Math.abs(Color.blue(p)-Color.blue(q));
            }
        return (int)(sum / (SIDE * SIDE * 3));
    }

    private static ViewGroup card(View root, String title, boolean print) {
        if (!(root instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) root;
        if (title.contentEquals(group.getContentDescription() == null ? "" : group.getContentDescription())
                && group.getChildCount() > 0 && (group.getChildAt(0) instanceof BookFigure) == print
                && (print || group.getChildAt(0) instanceof ImageView)) return group;
        for (int i = 0; i < group.getChildCount(); i++) {
            ViewGroup found = card(group.getChildAt(i), title, print);
            if (found != null) return found;
        }
        return null;
    }

    private static String save(MainActivity host, String stage, Bitmap frame) {
        File file = new File(host.getExternalFilesDir(null), "qa-edition-" + stage + ".png");
        try (FileOutputStream out = new FileOutputStream(file)) {
            check(frame.compress(Bitmap.CompressFormat.PNG, 100, out), "write sample");
        } catch (IOException e) { throw new AssertionError(e); }
        return "\nQA_SCREEN_" + stage + "=" + file;
    }

    private static Catalog.Item get(Catalog catalog, String id) {
        for (Catalog.Item item : catalog.local()) if (item.id.equals(id)) return item;
        throw new AssertionError(id);
    }

    private static <T> T ui(Instrumentation runner, Supplier<T> action) {
        FutureTask<T> task = new FutureTask<>(action::get);
        runner.runOnMainSync(task);
        try { return task.get(); } catch (Exception e) { throw new AssertionError(e); }
    }

    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private BookEditionChecks() {}
}
