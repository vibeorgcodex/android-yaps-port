package org.vibeorg.yaps;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

final class Library {
    static final int RECENT_LIMIT = 20;
    private static final long FILE_LIMIT = 64L * 1024 * 1024;
    private static final long LIBRARY_LIMIT = 256L * 1024 * 1024;
    private static final String RECENT = "recent";
    private static final String SAVED = "saved";
    private static final String DOWNLOADED = "downloaded";
    private static final String BUNDLED_MEDIA = "asset:///media/";
    static final Object DOWNLOAD_LOCK = new Object();
    private static final Pattern ALBUM_TRACK = Pattern.compile("^dz-(\\d+)-t(\\d+)$");
    private static final Pattern DEEZER_TRACK = Pattern.compile("^(?:dz-\\d+-t|dz-track-|track-|dz-)?(\\d+)$");
    private static final Pattern MEDIA_FILE = Pattern.compile("(?:ios/)?[a-zA-Z0-9_-]+\\.(?:m4a|mp3|mp4|webm|ogg)");

    private final Context context;
    private final Catalog catalog;
    private final SharedPreferences state;
    private final File downloadRoot;

    Library(Context context, Catalog catalog) {
        this(context, catalog, "library");
    }

    // A separate namespace also allows isolated instrumentation without touching the user's library.
    Library(Context context, Catalog catalog, String namespace) {
        this(context, catalog, namespace, true);
    }

    Library(Context context, Catalog catalog, String namespace, boolean initialLibrary) {
        this.context = context.getApplicationContext();
        this.catalog = catalog;
        state = context.getSharedPreferences(namespace, Context.MODE_PRIVATE);
        downloadRoot = new File(context.getFilesDir(), namespace + "-downloads");
        synchronized (state) {
            if (!state.contains(RECENT)) {
                store(RECENT, initialLibrary ? initial(catalog.initialRecents(), true) : new ArrayList<>());
            }
            if (!state.contains(SAVED)) {
                store(SAVED, initialLibrary ? initial(catalog.initialCollection(), false) : new ArrayList<>());
            }
        }
    }

    List<Catalog.Item> recent() {
        synchronized (state) {
            return items(load(RECENT), RECENT_LIMIT);
        }
    }

    void seedRecents(List<Catalog.Item> items) {
        synchronized (state) {
            store(RECENT, initial(items, true));
        }
    }

    List<Catalog.Item> saved() {
        synchronized (state) {
            return items(load(SAVED), Integer.MAX_VALUE);
        }
    }

    List<Catalog.Item> downloaded() {
        synchronized (state) {
            List<Catalog.Item> result = new ArrayList<>();
            for (Entry entry : load(DOWNLOADED)) {
                if (downloadedFile(entry.key).length() > 0) {
                    result.add(entry.item);
                }
            }
            return result;
        }
    }

    void record(Catalog.Item item) {
        record(item, null);
    }

    void record(Catalog.Item item, Catalog.Item container) {
        synchronized (state) {
            List<Entry> entries = load(RECENT);
            String key = recentKey(item, container);
            entries.removeIf(entry -> entry.key.equals(key));
            entries.add(0, new Entry(key, persistentItem(item)));
            if (entries.size() > RECENT_LIMIT) {
                entries.subList(RECENT_LIMIT, entries.size()).clear();
            }
            store(RECENT, entries);
        }
    }

    void clearRecent() {
        synchronized (state) {
            state.edit().putString(RECENT, "[]").apply();
        }
    }

    boolean isSaved(Catalog.Item item) {
        synchronized (state) {
            return indexOf(load(SAVED), itemKey(item)) >= 0;
        }
    }

    boolean toggleSaved(Catalog.Item item) {
        synchronized (state) {
            List<Entry> entries = load(SAVED);
            String key = itemKey(item);
            int index = indexOf(entries, key);
            if (index >= 0) {
                entries.remove(index);
            } else {
                entries.add(0, new Entry(key, persistentItem(item)));
            }
            store(SAVED, entries);
            return index < 0;
        }
    }

    void moveSaved(Catalog.Item item, int direction) {
        synchronized (state) {
            List<Entry> entries = load(SAVED);
            int position = indexOf(entries, itemKey(item));
            int destination = position + Integer.signum(direction);
            if (position >= 0 && destination >= 0 && destination < entries.size() && position != destination) {
                entries.add(destination, entries.remove(position));
                store(SAVED, entries);
            }
        }
    }

    boolean canDownload(Catalog.Item item) {
        return (item.media.startsWith(BUNDLED_MEDIA) && MEDIA_FILE.matcher(item.media.substring(BUNDLED_MEDIA.length())).matches())
            || previewUri(item.media) != null;
    }

    boolean isDownloaded(Catalog.Item item) {
        synchronized (state) {
            String key = itemKey(item);
            return indexOf(load(DOWNLOADED), key) >= 0 && downloadedFile(key).length() > 0;
        }
    }

    Catalog.Item playable(Catalog.Item item) {
        synchronized (state) {
            String key = itemKey(item);
            File file = downloadedFile(key);
            if (indexOf(load(DOWNLOADED), key) < 0 || file.length() <= 0) {
                return item;
            }
            return item.withMedia(Uri.fromFile(file).toString());
        }
    }

    // A history or favorite entry must survive deletion of the private download.
    private Catalog.Item persistentItem(Catalog.Item item) {
        if (!item.media.startsWith("file:")) {
            return item;
        }
        List<Entry> entries = load(DOWNLOADED);
        int index = indexOf(entries, itemKey(item));
        return item.withMedia(index >= 0 ? entries.get(index).item.media : "");
    }

    // Called from an I/O executor. The state lock is held only while publishing the index.
    void download(Catalog.Item item) throws IOException {
        if (!canDownload(item)) {
            throw new IOException("У этого материала нет доступного файла");
        }
        synchronized (DOWNLOAD_LOCK) {
            if (isDownloaded(item)) {
                return;
            }
            if (!downloadRoot.isDirectory() && !downloadRoot.mkdirs()) {
                throw new IOException("Не удалось создать папку загрузок");
            }
            long available = Math.min(FILE_LIMIT, LIBRARY_LIMIT - retainedDownloadSize());
            if (available <= 0) {
                throw new IOException("Хранилище загрузок заполнено");
            }
            File temporary = File.createTempFile("download-", ".part", downloadRoot);
            String key = itemKey(item);
            File destination = downloadedFile(key);
            try {
                String source = item.media.startsWith(BUNDLED_MEDIA) ? item.media : catalog.preview(item);
                copyMedia(source, temporary, available);
                synchronized (state) {
                    Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
                    List<Entry> entries = load(DOWNLOADED);
                    entries.removeIf(entry -> entry.key.equals(key));
                    entries.add(0, new Entry(key, item));
                    if (!state.edit().putString(DOWNLOADED, encode(entries)).commit()) {
                        Files.deleteIfExists(destination.toPath());
                        throw new IOException("Не удалось сохранить список загрузок");
                    }
                }
            } finally {
                Files.deleteIfExists(temporary.toPath());
            }
        }
    }

    // Called from an I/O executor. A downloaded item and its favorite marker are independent.
    void removeDownload(Catalog.Item item) throws IOException {
        synchronized (DOWNLOAD_LOCK) {
            synchronized (state) {
                String key = itemKey(item);
                Files.deleteIfExists(downloadedFile(key).toPath());
                List<Entry> entries = load(DOWNLOADED);
                if (entries.removeIf(entry -> entry.key.equals(key))
                    && !state.edit().putString(DOWNLOADED, encode(entries)).commit()) {
                    throw new IOException("Не удалось обновить список загрузок");
                }
            }
        }
    }

    private void copyMedia(String source, File temporary, long available) throws IOException {
        if (source.startsWith(BUNDLED_MEDIA)) {
            try (InputStream input = context.getAssets().open(source.substring("asset:///".length()))) {
                copy(input, temporary, available, -1);
            }
            return;
        }

        URI uri = previewUri(source);
        for (int attempt = 0; attempt < 4; attempt++) {
            if (uri == null) {
                throw new IOException("Недопустимый адрес аудио или видео");
            }
            HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setConnectTimeout(8_000);
                connection.setReadTimeout(12_000);
                int status = connection.getResponseCode();
                String location = connection.getHeaderField("Location");
                if (status >= 300 && status < 400 && location != null) {
                    try {
                        uri = previewUri(uri.resolve(location).toString());
                    } catch (IllegalArgumentException error) {
                        throw new IOException("Сервер вернул некорректный адрес файла", error);
                    }
                    continue;
                }
                if (status != 200) {
                    throw new IOException("Сервер не предоставил файл (HTTP " + status + ")");
                }
                String contentType = connection.getContentType();
                if (contentType == null || !mediaType(contentType.toLowerCase(Locale.ROOT))) {
                    throw new IOException("Ответ сервера не содержит аудио или видео");
                }
                long expected = connection.getContentLengthLong();
                if (expected > available) {
                    throw new IOException("Недостаточно места для этого файла");
                }
                try (InputStream input = connection.getInputStream()) {
                    copy(input, temporary, available, expected);
                }
                return;
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("Слишком много перенаправлений");
    }

    private static URI previewUri(String source) {
        try {
            URI uri = URI.create(source);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)) {
                return null;
            }
            host = host.toLowerCase(Locale.ROOT);
            if (host.equals("dzcdn.net") || host.endsWith(".dzcdn.net")
                || host.equals("cdn-preview.deezer.com") || host.endsWith(".cdn-preview.deezer.com")) {
                return uri;
            }
            return null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static boolean mediaType(String contentType) {
        return contentType.startsWith("audio/") || contentType.startsWith("video/")
            || contentType.equals("application/octet-stream");
    }

    private static void copy(InputStream source, File temporary, long available, long expected) throws IOException {
        long written = 0;
        long deadline = android.os.SystemClock.elapsedRealtime() + 90_000;
        try (BufferedInputStream input = new BufferedInputStream(source);
             OutputStream output = new BufferedOutputStream(new FileOutputStream(temporary))) {
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = input.read(buffer)) >= 0) {
                written += count;
                if (written > available) {
                    throw new IOException("Недостаточно места для этого файла");
                }
                if (android.os.SystemClock.elapsedRealtime() > deadline) {
                    throw new IOException("Истекло время загрузки");
                }
                output.write(buffer, 0, count);
            }
        }
        if (written == 0 || (expected >= 0 && expected != written)) {
            throw new IOException("Сервер передал неполный файл");
        }
    }

    private File downloadedFile(String key) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            char[] hex = "0123456789abcdef".toCharArray();
            StringBuilder name = new StringBuilder(70);
            for (byte value : bytes) {
                name.append(hex[(value >>> 4) & 15]).append(hex[value & 15]);
            }
            return new File(downloadRoot, name + ".media");
        } catch (NoSuchAlgorithmException ex) {
            throw new AssertionError(ex);
        }
    }

    // An interrupted process can leave a partial file or a complete file before the index commit.
    private long retainedDownloadSize() throws IOException {
        Set<String> indexed = new HashSet<>();
        synchronized (state) {
            for (Entry entry : load(DOWNLOADED)) {
                indexed.add(downloadedFile(entry.key).getName());
            }
        }
        File[] files = downloadRoot.listFiles();
        if (files == null) {
            throw new IOException("Не удалось прочитать папку загрузок");
        }
        long total = 0;
        for (File file : files) {
            String name = file.getName();
            if ((name.endsWith(".part") || name.endsWith(".media")) && !indexed.contains(name)) {
                Files.deleteIfExists(file.toPath());
            } else if (file.isFile()) {
                total += file.length();
            }
        }
        return total;
    }

    private List<Entry> load(String name) {
        List<Entry> result = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(state.getString(name, "[]"));
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject row = array.optJSONObject(i);
                if (row == null) {
                    continue;
                }
                try {
                    Catalog.Item item = Catalog.Item.fromJson(row.getJSONObject("item"));
                    String key = RECENT.equals(name) ? row.optString("key", recentKey(item, null)) : itemKey(item);
                    if (seen.add(key)) {
                        result.add(new Entry(key, item));
                    }
                } catch (JSONException ignored) {
                    // An unreadable entry shouldn't hide other entries on the shelf.
                }
            }
        } catch (JSONException ignored) {
            // A malformed preference is read as empty; it must not re-seed an existing library.
        }
        return result;
    }

    private void store(String name, List<Entry> entries) {
        state.edit().putString(name, encode(entries)).apply();
    }

    private static String encode(List<Entry> entries) {
        JSONArray array = new JSONArray();
        try {
            for (Entry entry : entries) {
                array.put(new JSONObject().put("key", entry.key).put("item", entry.item.toJson()));
            }
        } catch (JSONException ex) {
            throw new IllegalArgumentException("Cannot encode library item", ex);
        }
        return array.toString();
    }

    private static List<Entry> initial(List<Catalog.Item> items, boolean recents) {
        List<Entry> entries = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Catalog.Item item : items) {
            if (recents && entries.size() >= RECENT_LIMIT) {
                break;
            }
            String key = recents ? recentKey(item, null) : itemKey(item);
            if (seen.add(key)) {
                entries.add(new Entry(key, item));
            }
        }
        return entries;
    }

    private static List<Catalog.Item> items(List<Entry> entries, int limit) {
        List<Catalog.Item> items = new ArrayList<>();
        for (Entry entry : entries) {
            if (items.size() == limit) {
                break;
            }
            items.add(entry.item);
        }
        return items;
    }

    private static int indexOf(List<Entry> entries, String key) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).key.equals(key)) {
                return i;
            }
        }
        return -1;
    }

    private static String itemKey(Catalog.Item item) {
        if ("track".equals(item.type)) {
            Matcher deezer = DEEZER_TRACK.matcher(item.id);
            if (deezer.matches()) {
                return "track:dz-" + deezer.group(1);
            }
        }
        String type = "series".equals(item.type) ? "movie" : item.type;
        return type + ":" + item.id;
    }

    private static String recentKey(Catalog.Item item, Catalog.Item container) {
        if ("track".equals(item.type)) {
            if (container != null && ("album".equals(container.type) || "playlist".equals(container.type)
                || "audiobook".equals(container.type) || "station".equals(container.type))) {
                return itemKey(container);
            }
            Matcher track = ALBUM_TRACK.matcher(item.id);
            if (track.matches()) {
                return "album:dz-" + track.group(1);
            }
        }
        return itemKey(item);
    }

    private static final class Entry {
        final String key;
        final Catalog.Item item;

        Entry(String key, Catalog.Item item) {
            this.key = key;
            this.item = item;
        }
    }
}
