package org.vibeorg.yaps;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.media.MediaExtractor;
import android.net.Uri;
import android.os.Bundle;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public final class LibraryChecks extends Instrumentation {
    private String scope;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        scope = arguments == null ? "library" : arguments.getString("scope", "library");
        start();
    }

    @Override
    public void onStart() {
        if (!"library".equals(scope)) {
            runScreenChecks();
            return;
        }
        Bundle report = new Bundle();
        Context context = getTargetContext();
        String namespace = "test-library-" + UUID.randomUUID();
        int resultCode = Activity.RESULT_OK;
        try {
            Catalog catalog = new Catalog(context);
            DiscoveryChecks.run(context, catalog);
            KinopoiskProfileChecks.contract();
            try { KinopoiskImportChecks.library(context, catalog, namespace + "-import"); }
            finally { context.deleteSharedPreferences(namespace + "-import"); }
            PersonalFilmChecks.run(context, catalog);
            Library library = new Library(context, catalog, namespace);
            check(library.recent().size() <= Library.RECENT_LIMIT, "initial recent cap");
            check(library.saved().size() == catalog.initialCollection().size(), "initial collection");
            checkListeningHistory(library, context, catalog, namespace);
            checkHistory(library, context, catalog, namespace);
            checkCollection(library, context, catalog, namespace);
            checkCollectionHistory(context, catalog, namespace + "-shelves");
            checkCollectionActions(context, catalog, namespace + "-actions");
            checkDownloads(library, context, catalog, namespace);
            checkDownloadGroups(library, context, catalog, namespace);
            checkConcurrentUpdates(library, context, catalog, namespace);
            report.putString("stream", "\nPASS LibraryChecks: charts, freshness, full offline books, history, collection, and downloads\n");
        } catch (Throwable error) {
            resultCode = Activity.RESULT_CANCELED;
            report.putString("stream", "\nFAIL LibraryChecks\n" + android.util.Log.getStackTraceString(error));
        } finally {
            context.deleteSharedPreferences(namespace);
            File root = new File(context.getFilesDir(), namespace + "-downloads");
            File[] files = root.listFiles();
            if (files != null) {
                for (File file : files) {
                    file.delete();
                }
            }
            root.delete();
        }
        finish(resultCode, report);
    }

    private void runScreenChecks() {
        Bundle report = new Bundle();
        int resultCode = Activity.RESULT_OK;
        try {
            if ("media-frames".equals(scope)) {
                report.putString("stream", "\nPASS media-frames " + new MediaFrameChecks(this).run() + "\n");
            } else if ("playback".equals(scope)) {
                report.putString("stream", "\nPASS PlaybackChecks: " + new PlaybackChecks(this).run() + "\n");
            } else {
                String result = new UiRegressionChecks(this, "regression").run(scope);
                report.putString("stream", "\nPASS " + scope + " " + result + "\n");
            }
        } catch (Throwable error) {
            resultCode = Activity.RESULT_CANCELED;
            report.putString("stream", "\nFAIL " + scope + "\n" + android.util.Log.getStackTraceString(error));
        }
        finish(resultCode, report);
    }

    private static void checkListeningHistory(Library library, Context context, Catalog catalog, String namespace) {
        Catalog.Item old = item("track-17", "track"), now = item("track-18", "track");
        library.seedRecents(Arrays.asList(old, item("gb-2", "book")));
        check(library.heard().size() == 1 && library.heard().get(0).id.equals(old.id), "inherits only music from old history");
        check(library.recordHeard(now) && !library.recordHeard(now), "same track cannot duplicate a listening event");
        check(!library.recordHeard(item("film-t1", "movie")), "films never become listened tracks");
        for (int n = 0; n < Library.RECENT_LIMIT + 2; n++) library.record(item("other-book-" + n, "book"));
        check(new Library(context, catalog, namespace).heard().size() == 2 && library.heard().get(0).id.equals(now.id),
                "music history survives process restart and mixed history eviction");
        check(library.recordHeard(old) && library.heard().get(0).id.equals(old.id), "replayed track rises to first position");
        library.clearRecent();
        check(library.heard().isEmpty(), "clearing history removes listened items");
    }

    private static void checkHistory(Library library, Context context, Catalog catalog, String namespace) {
        library.clearRecent();
        check(new Library(context, catalog, namespace).recent().isEmpty(), "cleared history must not re-seed");
        Catalog.Item album = item("dz-123", "album");
        Catalog.Item first = item("dz-123-t1", "track");
        Catalog.Item second = item("dz-123-t2", "track");
        Catalog.Item other = item("dz-456-t3", "track");
        library.record(first);
        library.record(other);
        library.record(second, album);
        check(ids(library.recent()).equals(Arrays.asList("dz-123-t2", "dz-456-t3")), "album deduplication and move to front");
        library.record(album);
        check(ids(library.recent()).equals(Arrays.asList("dz-123", "dz-456-t3")), "album entity deduplicates against playback");
        library.record(item("track-12", "track"));
        library.record(item("track-34", "track"));
        check(library.recent().size() == 4, "independent search tracks must have distinct history");
        for (int i = 0; i < 24; i++) {
            library.record(item("history-" + i, "movie"));
        }
        List<String> full = ids(library.recent());
        check(full.size() == 20, "recent limit matches iOS");
        check(full.get(0).equals("history-23") && full.get(19).equals("history-4"), "cap evicts least recent");
        check(ids(new Library(context, catalog, namespace).recent()).equals(full), "history survives a reopened store");
    }

    private static void checkCollectionHistory(Context context, Catalog catalog, String namespace) {
        try {
            Library clean = new Library(context, catalog, namespace, false);
            check(clean.finishedBooks(false).isEmpty() && clean.startedItems(true).isEmpty()
                    && clean.startedItems(false).isEmpty(), "clean profile has no read, reading or watching fixtures");
            Catalog.Item book = item("shelf-book", "book");
            Catalog.Item film = item("shelf-film", "movie");
            clean.record(book);
            clean.record(film);
            for (int i = 0; i < Library.RECENT_LIMIT + 1; i++) clean.record(item("mix-track-" + i, "track"));
            Library again = new Library(context, catalog, namespace, false);
            check(again.startedItems(true).size() == 1 && again.startedItems(true).get(0).id.equals(book.id),
                    "mixed history rotation preserves started books");
            check(again.startedItems(false).size() == 1 && again.startedItems(false).get(0).id.equals(film.id),
                    "mixed history rotation preserves started films");
            clean.setBookFinished(book, true, false);
            check(again.finishedBooks(false).size() == 1 && again.finishedBooks(false).get(0).key().equals(book.key()),
                    "mark read survives opening the same profile again");
            again.setBookFinished(book, false, false);
            check(clean.finishedBooks(false).isEmpty(), "unmarking read updates the same shelf");
            clean.clearRecent();
            check(again.startedItems(true).isEmpty() && again.startedItems(false).isEmpty(),
                    "clearing history clears both service histories");
        } finally {
            context.deleteSharedPreferences(namespace);
        }
    }

    private static void checkCollectionActions(Context context, Catalog catalog, String namespace) throws IOException {
        try {
            Library demo = new Library(context, catalog, namespace, false);
            Catalog.Item first = item("started", "movie"), second = item("saved", "movie");
            demo.record(first);
            demo.toggleSaved(second);
            check(ids(demo.collectionFavorites(demo.startedItems(false), demo.saved()))
                    .equals(Arrays.asList("saved", "started")), "a later save precedes earlier playback");
            demo.toggleSaved(first);
            demo.record(second);
            demo.record(first);
            Library again = new Library(context, catalog, namespace, false);
            check(ids(again.collectionFavorites(again.startedItems(false), again.saved()))
                    .equals(Arrays.asList("started", "saved")), "replay precedes last save after restart; no duplicate movies");

            Catalog.Item open = null;
            for (Catalog.Item candidate : catalog.local()) if (OpenMedia.hasBook(candidate)) { open = candidate; break; }
            check(open != null, "bundled book for the offline collection");
            again.download(open);
            again.setBookFinished(open, true, false);
            again.replaceDemoRecent(Arrays.asList(open));
            check(again.startedItems(false).size() == 2 && again.saved().size() == 2,
                    "demo continue list replacement leaves the collection intact");
            again.replaceDemoCollection(false);
            check(again.saved().isEmpty() && again.startedItems(false).isEmpty() && again.finishedBooks(false).isEmpty()
                            && again.downloaded().isEmpty() && ids(again.recent()).equals(Arrays.asList(open.id)),
                    "collection reset clears every shelf while preserving the independent continue list");
            File[] files = new File(context.getFilesDir(), namespace + "-downloads").listFiles();
            check(files == null || files.length == 0, "removed demo downloads release their private files");
            again.replaceDemoCollection(true);
            check(again.saved().size() == catalog.initialCollection().size() && !again.startedItems(false).isEmpty(),
                    "populate restores multiple media sections");
            Library ordinary = new Library(context, catalog, namespace);
            ordinary.replaceDemoCollection(false);
            ordinary.replaceDemoRecent(new ArrayList<>());
            check(ordinary.saved().size() == catalog.initialCollection().size() && ordinary.recent().size() == 1,
                    "demo controls cannot mutate a regular library");
        } finally {
            context.deleteSharedPreferences(namespace);
            File root = new File(context.getFilesDir(), namespace + "-downloads");
            File[] files = root.listFiles();
            if (files != null) for (File file : files) file.delete();
            root.delete();
        }
    }

    private static void checkCollection(Library library, Context context, Catalog catalog, String namespace) {
        Catalog.Item searchTrack = item("track-99872231", "track");
        Catalog.Item albumTrack = item("dz-123-t99872231", "track");
        Catalog.Item movie = item("track-99872231", "movie");
        check(library.toggleSaved(searchTrack), "track favorite enabled");
        check(library.isSaved(albumTrack), "collection identity matches search and album track IDs");
        check(!library.isSaved(movie), "independent namespaces across content types");
        check(library.toggleSaved(movie), "movie can share track ID");
        List<Catalog.Item> favorites = library.saved();
        check(favorites.get(0).type.equals("movie") && favorites.get(1).type.equals("track"), "newest favorite first");
        library.moveSaved(albumTrack, -1);
        check(library.saved().get(0).type.equals("track"), "reordered by canonical identity");
        Library reopened = new Library(context, catalog, namespace);
        check(reopened.saved().get(0).type.equals("track"), "new order persists");
        check(!reopened.toggleSaved(albumTrack) && !library.isSaved(searchTrack) && library.isSaved(movie),
            "unfavoriting from album updates only the shared track record");
    }

    private static void checkDownloadGroups(Library library, Context context, Catalog catalog, String namespace) throws IOException {
        Catalog.Item song = item("album-song", "track").withMedia("asset:///media/demo-audio.m4a");
        Catalog.Item single = item("owned-song", "track").withMedia("asset:///media/demo-audio.m4a");
        Catalog.Item album = item("offline-album", "album"), playlist = item("offline-list", "playlist");
        library.download(single);
        try {
            library.downloadGroup(album, Arrays.asList(song, item("unavailable-song", "track")));
            throw new AssertionError("incomplete album incorrectly saved");
        } catch (IOException expected) {
            check(expected.getMessage().contains("1 из 2") && !library.isDownloaded(album)
                    && !ids(library.downloaded()).contains(album.id), "partial counts do not create a complete album");
        }
        library.downloadGroup(album, Arrays.asList(song, single));
        library.downloadGroup(playlist, Arrays.asList(song));
        Library reopened = new Library(context, catalog, namespace);
        check(reopened.isDownloaded(album) && reopened.isDownloaded(playlist)
                        && ids(reopened.downloadedMembers(album)).equals(Arrays.asList(song.id, single.id))
                        && reopened.playable(song).media.startsWith("file:"), "shared track lists and playable files survive restart");
        reopened.removeDownload(album);
        check(!library.isDownloaded(album) && library.isDownloaded(playlist) && library.isDownloaded(single),
                "removing an album preserves independently downloaded and shared songs");
        library.removeDownload(playlist);
        check(!library.isDownloaded(song) && library.isDownloaded(single), "last playlist releases only its group-owned file");
        library.removeDownload(single);
    }

    private static void checkDownloads(Library library, Context context, Catalog catalog, String namespace) throws IOException {
        Catalog.Item demo = item("test-offline", "track").withMedia("asset:///media/demo-audio.m4a");
        check(library.canDownload(demo), "bundled demo is downloadable");
        library.download(demo);
        library.download(demo);
        check(library.downloaded().size() == 1 && library.isDownloaded(demo), "repeated download stays unique");
        File file = new File(Uri.parse(library.playable(demo).media).getPath());
        check(file.exists() && file.length() > 0, "playback resolves to a nonempty local file");
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file.getAbsolutePath());
            check(extractor.getTrackCount() == 1 && extractor.getTrackFormat(0).getString("mime").startsWith("audio/"),
                "Android can decode the downloaded audio container");
        } finally {
            extractor.release();
        }
        Catalog.Item resolved = library.playable(demo);
        check(library.toggleSaved(resolved), "download can independently be favorited");
        library.record(resolved);
        check(library.recent().get(0).media.equals(demo.media), "recents persist the original source");
        Library reopened = new Library(context, catalog, namespace);
        check(reopened.isDownloaded(demo) && reopened.isSaved(demo), "download and favorite survive reopening");
        reopened.removeDownload(demo);
        check(!file.exists() && library.downloaded().isEmpty() && library.isSaved(demo), "removal deletes media and preserves favorite");
        check(library.saved().get(0).media.equals(demo.media), "favorite keeps its original source after removal");
        check(library.playable(demo).media.equals(demo.media), "removed download restores original playback source");
        for (String id : Arrays.asList("open-film-spring", "open-macleod-outfoxing", "open-reading-after-ball")) {
            Catalog.Item bundled = catalog.local().stream().filter(row -> row.id.equals(id)).findFirst().get();
            check(library.canDownload(bundled), "nested bundled media is downloadable: " + id);
            library.download(bundled);
            File copy = new File(Uri.parse(library.playable(bundled).media).getPath());
            try (android.content.res.AssetFileDescriptor original = context.getAssets().openFd(
                    bundled.media.substring("asset:///".length()))) {
                check(copy.length() == original.getLength() && copy.length() > 0, "complete uncompressed asset: " + id);
            }
            library.removeDownload(bundled);
        }
        Catalog.Item cold = item("cold-film-test", "movie");
        check(library.canDownload(cold), "cold film offers its labeled preview for download");
        String caption = OpenMedia.videoCaption(cold);
        library.download(cold);
        Catalog.Item cached = library.playable(cold);
        check(OpenMedia.videoSource(cached).startsWith("file:") && OpenMedia.videoCaption(cached).equals(caption),
                "downloaded demo preview retains its title and resolves to the private file");
        check(new File(Uri.parse(OpenMedia.videoSource(cached)).getPath()).length() > 0, "downloaded video is readable");
        context.getSharedPreferences(namespace, Context.MODE_PRIVATE).edit()
                .remove("open-preview:" + cold.key()).commit();
        check(OpenMedia.videoSource(library.playable(cold)).startsWith("asset:///media/open/videos/"),
                "upgrade from an older download chooses the actual credited preview");
        library.removeDownload(cold);
        for (String invalid : Arrays.asList("asset:///media/open/audio/../videos/spring.mp4",
                "asset:///media/open/audio/%2e%2e/spring.mp4", "asset:///media/open/books/book.txt",
                "https://audio-ssl.itunes.apple.com.example.org/p.m4a", "https://is1-ssl.mzstatic.com/image.jpg",
                "https://audio-ssl.itunes.apple.com:8443/p.m4a")) {
            check(!library.canDownload(demo.withMedia(invalid)), "unsupported download URL: " + invalid);
        }
        for (String valid : Arrays.asList("https://audio-ssl.itunes.apple.com/itunes-assets/AudioPreview/p.m4a",
                "https://video-ssl.itunes.apple.com/itunes-assets/Video/p.m4v?token=test",
                "https://a1.mzstatic.com/video/p.mp4", "https://cdnt-preview.dzcdn.net/stream/10")) {
            check(library.canDownload(demo.withMedia(valid)), "provider preview URL: " + valid);
        }
        Catalog.Item missing = demo.withMedia("asset:///media/test-file-does-not-exist.m4a");
        expectRejected(library, missing);
        check(!library.isDownloaded(missing), "failed copy must not produce downloaded state");
        Catalog.Item untrusted = demo.withMedia("https://evil.example/file.m4a");
        check(!library.canDownload(untrusted), "untrusted host is rejected");
        expectRejected(library, untrusted);
    }

    private static void expectRejected(Library library, Catalog.Item item) {
        try {
            library.download(item);
            throw new AssertionError("unavailable media downloaded unexpectedly");
        } catch (IOException expected) {
            // Storage must remain unchanged on failure.
        }
    }

    private static void checkConcurrentUpdates(Library library, Context context, Catalog catalog, String namespace)
            throws Exception {
        int before = library.saved().size();
        ExecutorService workers = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 12; i++) {
                Catalog.Item item = item("concurrent-" + i, "book");
                results.add(workers.submit(() -> {
                    start.await();
                    return new Library(context, catalog, namespace).toggleSaved(item);
                }));
            }
            start.countDown();
            for (Future<Boolean> result : results) {
                check(result.get(8, TimeUnit.SECONDS), "concurrent favorite saved");
            }
            check(library.saved().size() == before + results.size(), "parallel store instances do not lose updates");
        } finally {
            workers.shutdownNow();
        }
    }

    private static Catalog.Item item(String id, String type) {
        return new Catalog.Item(id, type, "Test item", "", "", "", "", "");
    }

    private static List<String> ids(List<Catalog.Item> items) {
        List<String> ids = new ArrayList<>();
        for (Catalog.Item item : items) {
            ids.add(item.id);
        }
        return ids;
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
