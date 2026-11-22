package org.vibeorg.yaps;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

final class KinopoiskImportChecks {
    static final String RATINGS = "pos,film_id,title_ru,title_en,year,type,duration_min,kp_rating,kp_votes,my_rating,rated_at,url\r\n";
    private static final String WATCH = "pos,film_id,title_ru,title_en,year,type,country,duration_min,kp_rating,kp_votes,imdb_rating,imdb_votes,premiere,director,cast,url\n";

    private static KinopoiskImport.Preview parse(String document, Catalog catalog) throws Exception {
        return KinopoiskImport.read(new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8)), catalog.local());
    }

    static void library(Context context, Catalog catalog, String namespace) throws Exception {
        Library library = new Library(context, catalog, namespace);
        int savedBefore = library.saved().size(), recentBefore = library.recent().size();
        String offered = "\uFEFF" + RATINGS + "1,47984,Фантомас,Fantômas,1964,film,104,7.821,69452,1,2026-05-07,https://www.kinopoisk.ru/film/47984/\r\n"
                + "2,197532,\"Из машины, \"\"Ex Machina\"\"\",,2014,film,,,,8,,\r\n"
                + "3,47984,Фантомас,,1964,film,,,,1,,\r\n4,77,Неверная оценка,,2000,film,,,,11,,";
        KinopoiskImport.Preview preview = parse(offered, catalog);
        check(preview.rows.size() == 2 && preview.rated() == 2 && preview.skipped == 1, "CSV schema, duplicates and range");
        check(preview.rows.get("197532").title.equals("Из машины, \"Ex Machina\""), "RFC 4180 escaping");
        library.importKinopoisk(new ArrayList<>(preview.rows.values()));
        library.importKinopoisk(new ArrayList<>(preview.rows.values()));
        List<Catalog.Item> first = library.importedFilms();
        check(first.size() == 2 && library.saved().size() == savedBefore, "ratings stay separate from existing favorites");
        Catalog.Item fantomas = first.get(0);
        check(library.importedRating(fantomas) == 1 && library.recent().size() == recentBefore, "rating is personal, recents preserved");
        KinopoiskImport.Preview list = parse(WATCH + "1,47984,Фантомас,,1964,film,,,,,,,,,,\n"
                + "2,841914,Игра в кальмара,,2021,series,,,,,,,,,,", catalog);
        library.importKinopoisk(new ArrayList<>(list.rows.values()));
        library.importKinopoisk(new ArrayList<>(list.rows.values()));
        Library reopened = new Library(context, catalog, namespace);
        check(reopened.importedFilms().size() == 3 && reopened.saved().size() == savedBefore + 2, "repeat watchlist merge is idempotent");
        check(reopened.isSaved(fantomas) && reopened.importedRating(fantomas) == 1, "watchlist preserves original score");
        Library another = new Library(context, catalog, namespace + "-empty", false);
        try {
            check(another.importedFilms().isEmpty() && another.importedRating(fantomas) == 0, "profile isolation");
        } finally { context.deleteSharedPreferences(namespace + "-empty"); }
        String table = "<table><tr><th>Название</th><th>Оригинал</th><th>Год</th><th></th><th></th><th></th><th></th><th></th><th></th><th>Оценка</th></tr>"
                + "<tr><td><a href='https://www.kinopoisk.ru/film/47984/'>Фантомас</a></td><td>Fantomas</td><td>1964</td><td></td><td></td><td></td><td></td><td></td><td></td><td>7</td></tr></table>";
        KinopoiskImport.Preview historical = KinopoiskImport.read(new ByteArrayInputStream(
                table.getBytes(java.nio.charset.Charset.forName("windows-1251"))), catalog.local());
        check(historical.rated() == 1 && historical.rows.get("47984").rating == 7, "legacy Windows-1251 HTML with ten fields");
        boolean invalid = false;
        try { parse(RATINGS + "1,17,\"unterminated", catalog); }
        catch (java.io.IOException expected) { invalid = true; }
        check(invalid, "malformed CSV rejected before mutation");
    }

    static void ui(Instrumentation runner, MainActivity host) throws Exception {
        Catalog.Item work = new Catalog.Item("kp-47984", "movie", "Фантомас", "1964", "", "", "", "");
        int before = host.importedRating(work);
        int after = before == 9 ? 8 : 9;
        File file = new File(host.getCacheDir(), "kinopoisk-test-ratings.csv");
        Files.write(file.toPath(), (RATINGS + "1,47984,Фантомас,Fantômas,1964,film,,,," + after + ",,").getBytes(StandardCharsets.UTF_8));
        UiAutomation automation = runner.getUiAutomation();
        AccessibilityServiceInfo service = automation.getServiceInfo();
        int originalFlags = service.flags;
        service.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        automation.setServiceInfo(service);
        try {
            selectFile(runner, host, file);
            String expected = "Фантомас · " + after + "/10";
            int window = documentPreview(automation, expected);
            check(host.importedRating(work) == before, "file preview does not persist a rating");
            click(runner, "Отмена");
            awaitDismissal(runner, host, window);
            check(host.importedRating(work) == before, "cancel keeps old rating");
            selectFile(runner, host, file);
            documentPreview(automation, expected);
            check(host.importedRating(work) == before, "reopened preview keeps the old rating");
            click(runner, "Импортировать");
            long deadline = SystemClock.uptimeMillis() + 10000;
            while (host.importedRating(work) != after && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(80);
            check(host.importedRating(work) == after, "confirmed SAF selection committed");
        } finally {
            service.flags = originalFlags;
            automation.setServiceInfo(service);
            Files.deleteIfExists(file.toPath());
        }
    }

    private static void selectFile(Instrumentation runner, MainActivity host, File file) {
        IntentFilter filter = new IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
        filter.addCategory(Intent.CATEGORY_OPENABLE);
        try { filter.addDataType("*/*"); }
        catch (IntentFilter.MalformedMimeTypeException error) { throw new AssertionError(error); }
        Instrumentation.ActivityMonitor monitor = runner.addMonitor(filter,
                new Instrumentation.ActivityResult(Activity.RESULT_OK, new Intent().setData(Uri.fromFile(file))), true);
        try {
            runner.runOnMainSync(host::chooseKinopoiskFile);
            runner.waitForIdleSync();
            check(monitor.getHits() == 1, "system picker requested");
        } finally { runner.removeMonitor(monitor); }
    }

    private static int documentPreview(UiAutomation automation, String expected) {
        long deadline = SystemClock.uptimeMillis() + 10000;
        boolean sawTitle = false;
        while (SystemClock.uptimeMillis() < deadline) {
            AccessibilityNodeInfo root = automation.getRootInActiveWindow();
            if (root != null) {
                try {
                    boolean title = containsText(root, "Импорт из Кинопоиска");
                    sawTitle |= title;
                    boolean row = containsText(root, expected);
                    if (title && row) return root.getWindowId();
                } finally {
                    root.recycle();
                }
            }
            SystemClock.sleep(80);
        }
        throw new AssertionError("Missing SAF preview " + expected + "; observed import title=" + sawTitle);
    }

    private static void awaitDismissal(Instrumentation runner, MainActivity host, int previewId) {
        long deadline = SystemClock.uptimeMillis() + 10000;
        boolean[] focused = {false};
        boolean present = true;
        while (SystemClock.uptimeMillis() < deadline) {
            runner.runOnMainSync(() -> focused[0] = host.getWindow().getDecorView().hasWindowFocus());
            present = false;
            for (AccessibilityWindowInfo window : runner.getUiAutomation().getWindows()) {
                present |= window.getId() == previewId;
                window.recycle();
            }
            // Closing a modal can temporarily leave API 26 without an active accessibility root.
            if (focused[0] && !present) return;
            SystemClock.sleep(80);
        }
        throw new AssertionError("SAF cancellation: host focus=" + focused[0] + ", preview still present=" + present);
    }

    private static boolean containsText(AccessibilityNodeInfo root, String label) {
        List<AccessibilityNodeInfo> matches = root.findAccessibilityNodeInfosByText(label);
        boolean found = !matches.isEmpty();
        for (AccessibilityNodeInfo match : matches) match.recycle();
        return found;
    }

    static void click(Instrumentation runner, String label) {
        long deadline = SystemClock.uptimeMillis() + 10000;
        while (SystemClock.uptimeMillis() < deadline) {
            AccessibilityNodeInfo root = runner.getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(label)) {
                    if (node.isClickable() && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return;
                }
            }
            SystemClock.sleep(80);
        }
        throw new AssertionError("Missing confirmation action: " + label);
    }

    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    private KinopoiskImportChecks() {}
}
