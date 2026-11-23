package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

final class SmartDownloadChecks {
    private static final String FILE = "media/open/audio/shimmer.m4a";
    private static final String UI_RECORD = "qa-smart-downloads-shimmer";

    static String run(Instrumentation runner, MainActivity host) {
        String namespace = "test-auto-" + UUID.randomUUID();
        Catalog catalog = new Catalog(host);
        Library app = new Library(host, catalog, new AppSession(host, false, true).name("library"));
        Catalog.Item saved = item(UI_RECORD, "asset:///" + FILE);
        boolean original = host.smartDownloadsEnabled();
        try {
            verifyPolicy(host, catalog, namespace);
            runner.runOnMainSync(() -> {
                host.setSmartDownloads(false);
                for (Catalog.Item old : app.saved()) if (isUiRecord(old)) host.toggleSaved(old);
            });
            for (Catalog.Item old : app.downloaded()) if (isUiRecord(old)) app.removeDownload(old);
            runner.runOnMainSync(() -> {
                host.toggleSaved(saved);
                host.showTab(4);
                click(text(host.getWindow().getDecorView(), "Скачанное"));
            });
            waitCheck(() -> !app.isDownloaded(saved), "disabled saving");
            runner.runOnMainSync(() -> {
                View card = card(host);
                check(text(card, "Автоскачивание выключено") != null, "disabled widget");
            });
            String overview = ScreenCapture.saveWidget(runner, "downloads", "overview", () -> card(host));
            runner.runOnMainSync(() -> click(card(host).findViewWithTag("smart-downloads-toggle")));
            waitCheck(() -> app.isDownloaded(saved), "available favorite copied");
            File expected = new File(Uri.parse(app.playable(saved).media).getPath());
            check(matchesAsset(host, expected), "saved bytes equal the actual recording");
            runner.runOnMainSync(() -> click(card(host).findViewWithTag("smart-downloads-dismiss")));
            waitCheck(() -> {
                boolean[] hidden = {false};
                runner.runOnMainSync(() -> hidden[0] = card(host) == null);
                return hidden[0];
            }, "dismissible overview");
            runner.runOnMainSync(() -> {
                click(text(host.getWindow().getDecorView(), "Треки"));
                View card = card(host);
                check(card != null && text(card, "Автоскачивание включено") != null, "shared persisted state");
                check(card.findViewWithTag("smart-downloads-dismiss") == null, "permanent track header");
            });
            String header = ScreenCapture.saveWidget(runner, "downloads", "tracks", () -> card(host));
            runner.runOnMainSync(() -> {
                View card = card(host);
                click(card.findViewWithTag("smart-downloads-toggle"));
                check(!host.smartDownloadsEnabled() && text(card, "Автоскачивание выключено") != null, "track header toggles the same policy");
            });
            return "Overview dismisses only its own banner; permanent downloaded-tracks header toggles the same setting. "
                    + "Existing and new favorites and station tracks produce real offline files; exact recording size="
                    + expected.length() + "; blocked network, canceled queue, unsupported files, profile isolation and relaunch verified."
                    + "\n" + overview + "\n" + header;
        } catch (Exception error) {
            throw new AssertionError(error);
        } finally {
            runner.runOnMainSync(() -> {
                if (host.isSaved(saved)) host.toggleSaved(saved);
                host.setSmartDownloads(original);
            });
            try { app.removeDownload(saved); } catch (java.io.IOException error) { throw new AssertionError(error); }
        }
    }

    private static boolean isUiRecord(Catalog.Item entry) {
        // Older interrupted instrumentation runs used a UUID as the track ID in this regression profile.
        return UI_RECORD.equals(entry.id) || entry.id.matches("test-auto-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    }

    private static void verifyPolicy(MainActivity host, Catalog catalog, String prefix) throws Exception {
        Library library = new Library(host, catalog, prefix, false);
        SharedPreferences prefs = host.getSharedPreferences(prefix + "-settings", 0);
        List<Runnable> queued = new ArrayList<>();
        int[] published = {0};
        TrackAutoDownloads policy = new TrackAutoDownloads(prefs, library, catalog, queued::add, () -> false, () -> published[0]++);
        Catalog.Item track = item("new", "asset:///" + FILE);
        Catalog.Item wave = item("station-track", "asset:///media/open/audio/road.m4a");
        Catalog.Item newFavorite = item("new-favorite", "asset:///media/open/audio/funky.m4a");
        Catalog.Item remote = item("remote", "https://audio-ssl.itunes.apple.com/preview.m4a");
        Catalog.Item missing = item("missing", "asset:///media/open/audio/nonexistent.m4a");
        try {
            policy.setActive(true);
            library.toggleSaved(track);
            policy.enqueue(track, true);
            policy.enqueue(track, true);
            check(queued.size() == 1, "duplicate queued");
            policy.setActive(false);
            queued.remove(0).run();
            check(!library.isDownloaded(track), "retired session published a file");
            policy.setActive(true);
            policy.enqueue(remote, false);
            policy.enqueue(missing, false);
            policy.enqueue(wave, false);
            while (!queued.isEmpty()) queued.remove(0).run();
            check(library.isDownloaded(track) && library.isDownloaded(wave) && published[0] == 2, "favorite and station tracks");
            library.toggleSaved(newFavorite);
            policy.enqueue(newFavorite, true);
            queued.remove(0).run();
            check(library.isDownloaded(newFavorite) && published[0] == 3, "new favorite while enabled");
            Catalog.Item interrupted = item("retired-during-file-copy", "asset:///" + FILE);
            int[] checks = {0};
            check(!library.download(interrupted, () -> ++checks[0] == 1) && !library.isDownloaded(interrupted),
                    "session change before publishing leaves the download index empty for that track");
            check(!library.isDownloaded(remote) && !library.isDownloaded(missing), "no phantom download");
            policy.setEnabled(false);
            TrackAutoDownloads reopened = new TrackAutoDownloads(prefs, library, catalog, Runnable::run, () -> false, () -> {});
            check(!reopened.enabled(), "preference persisted");
            SharedPreferences other = host.getSharedPreferences(prefix + "-other", 0);
            check(new TrackAutoDownloads(other, library, catalog, Runnable::run, () -> false, () -> {}).enabled(), "other profile is independent");
            host.deleteSharedPreferences(prefix + "-other");
        } finally {
            library.removeDownload(track);
            library.removeDownload(wave);
            library.removeDownload(newFavorite);
            host.deleteSharedPreferences(prefix);
            host.deleteSharedPreferences(prefix + "-settings");
        }
    }

    private static Catalog.Item item(String id, String media) {
        return new Catalog.Item(id, "track", "Shimmer in Thought", "Ethos", "", "", media, "");
    }

    private static boolean matchesAsset(MainActivity host, File copy) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream source = host.getAssets().open(FILE); InputStream downloaded = Files.newInputStream(copy.toPath())) {
            return Arrays.equals(hash(digest, source), hash(digest, downloaded));
        }
    }

    private static byte[] hash(MessageDigest digest, InputStream stream) throws Exception {
        byte[] block = new byte[8192];
        for (int size; (size = stream.read(block)) != -1;) digest.update(block, 0, size);
        return digest.digest();
    }

    private static View card(MainActivity host) {
        return host.getWindow().getDecorView().findViewWithTag("smart-downloads");
    }

    private static View text(View view, String label) {
        if (view instanceof TextView && label.contentEquals(((TextView) view).getText())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = text(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void click(View target) {
        while (target != null && !target.isClickable()) target = target.getParent() instanceof View ? (View) target.getParent() : null;
        check(target != null && target.performClick(), "missing native click target");
    }

    private static void waitCheck(BooleanSupplier condition, String label) {
        long until = SystemClock.elapsedRealtime() + 35_000;
        while (SystemClock.elapsedRealtime() < until) {
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(100);
        }
        throw new AssertionError(label);
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
