package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;
import java.util.function.Supplier;

final class KinopoiskShareChecks {
    static void ui(Instrumentation runner, Supplier<MainActivity> activity) {
        MainActivity first = activity.get();
        Intent share = new Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(first.getPackageName());
        if (first.getPackageManager().queryIntentActivities(share, PackageManager.MATCH_DEFAULT_ONLY).isEmpty()) {
            throw new AssertionError("Receiver missing from Android sharesheet");
        }
        String film = "https://www.kinopoisk.ru/film/42664/?utm_source=share";
        KinopoiskImport.Row row = KinopoiskShare.parse("Фильм\n" + film, "Иван Васильевич — Кинопоиск");
        check(row != null && row.id.equals("42664") && row.type.equals("movie") && row.title.equals("Иван Васильевич"), "Canonical movie and subject");
        for (String other : java.util.Arrays.asList("https://kinopoisk.ru.invalid/film/1/", "https://kinopoisk.ru@invalid.ru/film/1/",
                "https://invalid.ru/?dest=" + film, "https://kinopoisk.ru/film/123/cast", film + " https://kinopoisk.ru/film/567/")) {
            check(KinopoiskShare.parse(other, "") == null, "Reject foreign, nested and ambiguous links");
        }
        send(runner, activity, "https://example.org/", "");
        label(runner, "Не удалось распознать фильм");
        KinopoiskImportChecks.click(runner, "Закрыть");

        String id = Long.toString(9000000000L + SystemClock.elapsedRealtime() % 900000000L);
        String url = "https://www.kinopoisk.ru/series/" + id + "/";
        String title = "Сериал из системного меню";
        Catalog catalog = new Catalog(first);
        AppSession session = new AppSession(first, false, true);
        Library library = new Library(first, catalog, session.name("library"), !session.isDemo());
        send(runner, activity, url, "");
        label(runner, "Название сериала");
        KinopoiskImportChecks.click(runner, "Отмена");
        runner.waitForIdleSync();
        check(count(library, id) == 0, "Cancellation left the library untouched");
        send(runner, activity, url, "");
        AccessibilityNodeInfo field = label(runner, "Название сериала");
        Bundle draft = new Bundle();
        draft.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, title);
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, draft), "Edit shared title");
        runner.runOnMainSync(first::recreate);
        long limit = SystemClock.uptimeMillis() + 12_000;
        while ((activity.get() == null || activity.get() == first) && SystemClock.uptimeMillis() < limit) SystemClock.sleep(60);
        check(activity.get() != null && activity.get() != first, "Share activity was recreated");
        label(runner, title);
        KinopoiskImportChecks.click(runner, "Добавить");
        limit = SystemClock.uptimeMillis() + 10_000;
        while (count(library, id) == 0 && SystemClock.uptimeMillis() < limit) SystemClock.sleep(50);
        check(count(library, id) == 1, "Confirmed series was saved by canonical ID");
        send(runner, activity, url, title);
        label(runner, "Уже в «Моё»");
        KinopoiskImportChecks.click(runner, "Закрыть");
        check(count(library, id) == 1, "Repeated share is idempotent");
    }

    private static long count(Library library, String id) {
        return library.saved().stream().filter(item -> ("kp-" + id).equals(item.id) && item.type.equals("series")).count();
    }

    private static void send(Instrumentation runner, Supplier<MainActivity> activity, String link, String subject) {
        runner.runOnMainSync(() -> activity.get().onNewIntent(new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, link).putExtra(Intent.EXTRA_SUBJECT, subject)));
    }

    private static AccessibilityNodeInfo label(Instrumentation runner, String label) {
        long limit = SystemClock.uptimeMillis() + 10_000;
        while (SystemClock.uptimeMillis() < limit) {
            AccessibilityNodeInfo root = runner.getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(label);
                if (!nodes.isEmpty()) return nodes.get(0);
                AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (focus != null && label.contentEquals(focus.getHintText() == null ? "" : focus.getHintText())) return focus;
            }
            SystemClock.sleep(60);
        }
        throw new AssertionError("Missing share control: " + label);
    }

    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
