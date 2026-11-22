package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.content.Context;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** All responses and user identifiers in this suite are local fixtures. */
final class KinopoiskProfileChecks {
    static void contract() throws Exception {
        check(KinopoiskProfileVotes.id(" 42 ").equals("42"), "numeric id");
        check(KinopoiskProfileVotes.id("https://www.kinopoisk.ru/user/42/votes/?from=profile").equals("42"), "own profile link");
        for (String rejected : new String[]{"", "0", "-3", "42/../5", "https://kinopoisk.ru/film/42/",
                "https://kinopoisk.ru.example/user/42/", "https://kinopoisk.ru@other.example/user/42/"}) {
            check(KinopoiskProfileVotes.id(rejected).isEmpty(), "invalid identity " + rejected);
        }
        AtomicInteger requests = new AtomicInteger();
        KinopoiskImport.Preview votes = KinopoiskProfileVotes.load("42", (id, page) -> {
            check(id.equals("42") && page == requests.incrementAndGet(), "requested page advances by one");
            JSONObject result = page(page, 21);
            if (page == 1) {
                result.getJSONArray("items").getJSONObject(1).remove("userRating");
                result.getJSONArray("items").getJSONObject(2).put("userRating", 8.5);
            }
            return result;
        }, ignored -> {});
        check(requests.get() == 2 && votes.rated() == 19 && votes.skipped == 2, "real user scores only");
        check(votes.rows.get("1001").rating == 1 && votes.rows.get("1001").type.equals("series"), "no aggregate rating substitution");
        requests.set(0);
        votes = KinopoiskProfileVotes.load("42", (id, index) -> {
            requests.incrementAndGet();
            return page(index, 3000);
        }, ignored -> {});
        check(requests.get() == 75 && votes.rated() == 1500 && votes.limitedProfile, "documented import window");
        for (int status : new int[]{401, 402, 403, 404, 429}) {
            String message = KinopoiskProfileVotes.statusMessage(status);
            try {
                KinopoiskProfileVotes.load("42", (id, p) -> {
                    if (p == 2) throw new IOException(message);
                    return page(1, 21);
                }, ignored -> {});
                throw new AssertionError("Partial data returned after HTTP " + status);
            } catch (IOException error) { check(error.getMessage().equals(message), "provider status propagates"); }
        }
        boolean empty = false;
        try { KinopoiskProfileVotes.load("42", (id, p) -> page(1, 0), ignored -> {}); }
        catch (IOException expected) { empty = true; }
        check(empty, "empty and closed profiles never report a successful import");
        boolean repeated = false;
        try { KinopoiskProfileVotes.load("42", (id, p) -> page(1, 21), ignored -> {}); }
        catch (IOException expected) { repeated = true; }
        check(repeated, "pagination loop must not return a partial list");
    }

    static void ui(Instrumentation runner, MainActivity host) throws Exception {
        String name = "qa-public-profile-" + UUID.randomUUID();
        Context context = runner.getTargetContext();
        Catalog catalog = new Catalog(context, context.getSharedPreferences(name + "-key", Context.MODE_PRIVATE));
        Library library = new Library(context, catalog, name, false);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        KinopoiskImportFlow flow = new KinopoiskImportFlow(host, catalog, library, worker);
        try {
            runner.runOnMainSync(() -> flow.chooseProfile(() -> {}));
            KinopoiskImportChecks.click(runner, "Закрыть");
            check(!catalog.hasPublicVotesKey(), "missing-key dialog runs without entering a user profile");
            CountDownLatch entered = new CountDownLatch(1), stopped = new CountDownLatch(1);
            runner.runOnMainSync(() -> flow.loadProfile("42", (id, page) -> {
                entered.countDown();
                try { stopped.await(10, TimeUnit.SECONDS); }
                catch (InterruptedException cancelled) { stopped.countDown(); Thread.currentThread().interrupt(); }
                return page(1, 1);
            }));
            check(entered.await(10, TimeUnit.SECONDS), "explicit public profile fetch began");
            KinopoiskImportChecks.click(runner, "Отмена");
            check(stopped.await(10, TimeUnit.SECONDS) && library.importedFilms().isEmpty(), "cancel interrupts pagination without committing");
            AtomicInteger attempts = new AtomicInteger();
            runner.runOnMainSync(() -> flow.loadProfile("42", (id, number) -> {
                if (number == 1) attempts.incrementAndGet();
                if (number == 2 && attempts.get() == 1) throw new IOException(KinopoiskProfileVotes.statusMessage(429));
                return page(number, 21);
            }));
            KinopoiskImportChecks.click(runner, "Повторить");
            check(library.importedFilms().isEmpty(), "retry and preview do not persist partial pages");
            KinopoiskImportChecks.click(runner, "Импортировать");
            long deadline = SystemClock.uptimeMillis() + 10000;
            while (library.importedFilms().isEmpty() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(75);
            check(attempts.get() == 2 && library.importedFilms().size() == 21, "confirmed complete retry persisted exactly once");
            check(library.saved().isEmpty() && library.importedRating(library.importedFilms().get(0)) == 1,
                    "rating did not become a favorite");
        } finally {
            runner.runOnMainSync(flow::close);
            worker.shutdownNow();
            context.deleteSharedPreferences(name);
            context.deleteSharedPreferences(name + "-key");
        }
    }

    private static JSONObject page(int index, int total) throws JSONException {
        JSONArray records = new JSONArray();
        for (int number = (index - 1) * 20 + 1; number <= Math.min(total, index * 20); number++) {
            records.put(new JSONObject().put("kinopoiskId", 1000 + number).put("nameOriginal", "QA " + number)
                    .put("year", "2021").put("type", "MINI_SERIES").put("ratingKinopoisk", 9.5)
                    .put("userRating", (number - 1) % 10 + 1));
        }
        return new JSONObject().put("total", total).put("totalPages", (total + 19) / 20).put("items", records);
    }

    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private KinopoiskProfileChecks() {}
}
