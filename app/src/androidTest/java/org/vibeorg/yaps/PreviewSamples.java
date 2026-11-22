package org.vibeorg.yaps;

import android.app.Activity;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Measures the installed media bytes independently of the application's player clock. */
final class PreviewSamples {
    static String verifyCatalog(Activity activity, Catalog catalog) throws Exception {
        Set<String> videos = new HashSet<>();
        Set<String> audio = new HashSet<>();
        Set<String> readings = new HashSet<>();
        Set<String> fingerprints = new HashSet<>();
        int books = 0;
        for (Catalog.Item item : catalog.local()) {
            if (("movie".equals(item.type) || "series".equals(item.type)) && item.media.isEmpty()) {
                String uri = OpenMedia.videoSource(item);
                if (videos.add(uri)) {
                    durationMs(activity, uri, "video");
                    if (!fingerprints.add(digest(activity, uri))) throw new AssertionError("Duplicate preview " + uri);
                }
            }
            boolean music = "track".equals(item.type);
            boolean reading = "audiobook".equals(item.type);
            if ((music || reading) && item.media.startsWith("asset:///media/open/")
                    && (music ? audio : readings).add(item.media)) {
                durationMs(activity, item.media, "audio");
                if (!fingerprints.add(digest(activity, item.media))) throw new AssertionError("Duplicate audio " + item.media);
            }
            if (OpenMedia.hasBook(item)) {
                String text = OpenMedia.bookText(activity, item);
                if (text.trim().length() <= Math.max(500, item.description.length())) {
                    throw new AssertionError("Book without full bundled text: " + item.title);
                }
                books++;
            }
        }
        String inventory = videos.size() + " distinct local film clips, " + audio.size() + " music previews, "
                + readings.size() + " audiobook previews, " + books + " books with full text";
        if (videos.size() < 5 || audio.size() < 10 || readings.size() < 5 || books < 10) {
            throw new AssertionError("Incomplete installed catalog: " + inventory);
        }
        return inventory;
    }

    private static String digest(Context context, String uri) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream file = context.getAssets().open(uri.substring("asset:///".length()))) {
            byte[] buffer = new byte[16_384];
            int n;
            while ((n = file.read(buffer)) >= 0) digest.update(buffer, 0, n);
        }
        return Arrays.toString(digest.digest());
    }

    static int durationMs(Context context, String uri, String trackType) throws IOException {
        if (uri == null || !uri.startsWith("asset:///media/open/")) {
            throw new AssertionError("Expected a packaged open preview, got " + uri);
        }
        MediaExtractor extractor = new MediaExtractor();
        try (AssetFileDescriptor file = context.getAssets().openFd(uri.substring("asset:///".length()))) {
            extractor.setDataSource(file.getFileDescriptor(), file.getStartOffset(), file.getLength());
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                if (!format.getString(MediaFormat.KEY_MIME).startsWith(trackType + "/")) continue;
                int duration = (int) (format.getLong(MediaFormat.KEY_DURATION) / 1000L);
                if (duration < 30_000) throw new AssertionError(uri + " ends at " + duration + " ms");
                extractor.selectTrack(i);
                extractor.seekTo(29_000_000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                while (extractor.getSampleTime() >= 0 && extractor.getSampleTime() < 29_000_000) {
                    if (!extractor.advance()) break;
                }
                if (extractor.getSampleTime() < 29_000_000
                        || extractor.readSampleData(ByteBuffer.allocate(2 * 1024 * 1024), 0) <= 0) {
                    throw new AssertionError("Missing encoded " + trackType + " sample at 29 s in " + uri);
                }
                return duration;
            }
            throw new AssertionError("No " + trackType + " track in " + uri);
        } finally {
            extractor.release();
        }
    }
}
