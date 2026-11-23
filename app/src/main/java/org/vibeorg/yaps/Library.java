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
import java.util.HashMap;
import java.util.Map;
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
    private static final String HEARD = "music.heard";
    private static final String SAVED = "saved";
    private static final String HAS_KINO_IMPORT = "kinopoisk.hasImports";
    private static final String KINO_IMPORTED = "kinopoisk.imported";
    private static final String KINO_RATING = "kinopoisk.rating.";
    private static final String STARTED_BOOKS = "collection.startedBooks";
    private static final String STARTED_FILMS = "collection.startedFilms";
    private static final String FINISHED_BOOKS = "collection.finishedBooks";
    private static final String DOWNLOADED = "downloaded";
    private static final String BUNDLED_MEDIA = "asset:///media/";
    static final Object DOWNLOAD_LOCK = new Object();
    private static final Pattern ALBUM_TRACK = Pattern.compile("^dz-(\\d+)-t(\\d+)$");
    private static final Pattern DEEZER_TRACK = Pattern.compile("^(?:dz-\\d+-t|dz-track-|track-|dz-)?(\\d+)$");
    private static final Pattern MEDIA_FILE = Pattern.compile("(?:ios/|open/(?:audio|videos)/)?[a-zA-Z0-9_-]+\\.(?:m4a|mp3|mp4|webm|ogg)");

    private static final Pattern APPLE_MEDIA_FILE = Pattern.compile(".+\\.(?:m4a|mp3|aac|mp4|m4v|mov)", Pattern.CASE_INSENSITIVE);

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
            for (String history : new String[]{STARTED_BOOKS, STARTED_FILMS}) {
                if (!state.contains(history)) store(history, serviceEntries(history));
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

    private static String serviceHistory(Catalog.Item item) {
        switch (item.type) {
            case "book": case "audiobook": return STARTED_BOOKS;
            case "movie": case "series": case "episode": return STARTED_FILMS;
            default: return null;
        }
    }

    // Inherit the old mixed recent history. A long run of music must not evict a book from «Читаю».
    private List<Entry> serviceEntries(String history) {
        if (state.contains(history)) return load(history);
        List<Entry> entries = load(RECENT);
        entries.removeIf(entry -> !history.equals(serviceHistory(entry.item)));
        return entries;
    }

    List<Catalog.Item> startedItems(boolean books) {
        synchronized (state) {
            return items(serviceEntries(books ? STARTED_BOOKS : STARTED_FILMS), Integer.MAX_VALUE);
        }
    }

    List<Catalog.Item> finishedBooks(boolean includeSeeds) {
        synchronized (state) {
            if (state.contains(FINISHED_BOOKS)) return items(load(FINISHED_BOOKS), Integer.MAX_VALUE);
            List<Catalog.Item> result = new ArrayList<>();
            if (includeSeeds) {
                for (String id : new String[]{"gb-E_xrEAAAQBAJ", "gb-JY5EDwAAQBAJ", "gb-6rbPEQAAQBAJ"}) {
                    for (Catalog.Item item : catalog.local()) if (id.equals(item.id)) result.add(item);
                }
            }
            return result;
        }
    }

    void setBookFinished(Catalog.Item item, boolean finished, boolean includeSeeds) {
        synchronized (state) {
            List<Entry> entries = initial(finishedBooks(includeSeeds), false);
            String key = itemKey(item);
            entries.removeIf(entry -> entry.key.equals(key));
            if (finished) entries.add(0, new Entry(key, persistentItem(item)));
            store(FINISHED_BOOKS, entries);
        }
    }

    List<Catalog.Item> heard() {
        synchronized (state) { return items(heardEntries(), 24); }
    }

    /** Existing profiles inherit the music from their old mixed history on first listen. */
    private List<Entry> heardEntries() {
        if (state.contains(HEARD)) return load(HEARD);
        List<Entry> inherited = load(RECENT);
        inherited.removeIf(entry -> !entry.item.type.equals("track") && !entry.item.type.equals("artist")
                && !entry.item.type.equals("album") && !entry.item.type.equals("playlist"));
        return inherited;
    }

    boolean recordHeard(Catalog.Item track) {
        if (!track.type.equals("track")) return false;
        synchronized (state) {
            List<Entry> history = heardEntries();
            String key = itemKey(track);
            if (!history.isEmpty() && key.equals(itemKey(history.get(0).item))) return false;
            history.removeIf(entry -> itemKey(entry.item).equals(key));
            history.add(0, new Entry(key, persistentItem(track)));
            if (history.size() > 24) history.subList(24, history.size()).clear();
            store(HEARD, history);
            return true;
        }
    }

    void seedRecents(List<Catalog.Item> items) {
        synchronized (state) {
            List<Entry> recent = initial(items, true);
            store(RECENT, recent);
            for (String history : new String[]{STARTED_BOOKS, STARTED_FILMS}) {
                List<Entry> service = new ArrayList<>();
                for (Entry entry : recent) if (history.equals(serviceHistory(entry.item))) service.add(entry);
                store(history, service);
            }
        }
    }

    List<Catalog.Item> saved() {
        synchronized (state) {
            return items(load(SAVED), Integer.MAX_VALUE);
        }
    }

    private static String kinoId(Catalog.Item item) {
        if (!("movie".equals(item.type) || "series".equals(item.type))) return "";
        String id = KinopoiskFilms.id(item);
        return id.isEmpty() ? "" : id.substring(3);
    }

    boolean hasKinopoiskData() {
        return state.getBoolean(HAS_KINO_IMPORT, false);
    }

    int importedRating(Catalog.Item item) {
        if (!state.getBoolean(HAS_KINO_IMPORT, false)) return 0;
        return state.getInt(KINO_RATING + kinoId(item), 0);
    }

    List<Catalog.Item> importedFilms() {
        if (!state.getBoolean(HAS_KINO_IMPORT, false)) return java.util.Collections.emptyList();
        synchronized (state) {
            return items(load(KINO_IMPORTED), Integer.MAX_VALUE);
        }
    }

    void importKinopoisk(List<KinopoiskImport.Row> rows) throws IOException {
        if (rows.isEmpty()) return;
        synchronized (state) {
            List<Entry> saved = load(SAVED);
            List<Entry> imported = load(KINO_IMPORTED);
            Set<String> alreadySaved = new HashSet<>(), alreadyImported = new HashSet<>();
            Map<String, Catalog.Item> known = new HashMap<>();
            for (Catalog.Item item : catalog.local()) {
                String id = kinoId(item);
                if (!id.isEmpty()) known.put(id, item);
            }
            for (Entry entry : imported) {
                String id = kinoId(entry.item);
                alreadyImported.add(id);
                known.put(id, entry.item);
            }
            for (Entry entry : saved) {
                String id = kinoId(entry.item);
                alreadySaved.add(id);
                if (!id.isEmpty()) known.put(id, entry.item);
            }
            SharedPreferences.Editor edit = state.edit();
            List<Entry> added = new ArrayList<>();
            for (KinopoiskImport.Row row : rows) {
                Catalog.Item item = known.get(row.id);
                if (item == null) {
                    String path = "series".equals(row.type) ? "series" : "film";
                    item = new Catalog.Item("kp-" + row.id, row.type, row.title, row.year, "",
                            "https://st.kp.yandex.net/images/film_iphone/iphone360_" + row.id + ".jpg",
                            "", "https://www.kinopoisk.ru/" + path + "/" + row.id + "/");
                }
                Entry entry = new Entry(itemKey(item), item);
                if (alreadyImported.add(row.id)) imported.add(entry);
                if (row.rating == 0 && alreadySaved.add(row.id)) added.add(entry);
                String key = KINO_RATING + row.id;
                if (row.rating > 0 || !state.contains(key)) edit.putInt(key, row.rating);
            }
            if (!added.isEmpty()) {
                added.addAll(saved);
                edit.putString(SAVED, encode(added));
            }
            edit.putString(KINO_IMPORTED, encode(imported));
            if (!edit.putBoolean(HAS_KINO_IMPORT, true).commit()) throw new IOException("Не удалось сохранить импорт");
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
            String service = serviceHistory(item);
            if (service != null) {
                List<Entry> started = serviceEntries(service);
                started.removeIf(entry -> itemKey(entry.item).equals(itemKey(item)));
                started.add(0, new Entry(itemKey(item), persistentItem(item)));
                store(service, started);
            }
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
            state.edit().putString(RECENT, "[]").putString(HEARD, "[]")
                    .putString(STARTED_BOOKS, "[]").putString(STARTED_FILMS, "[]").apply();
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
        if (OpenMedia.bundledVideoPreview(item) || OpenMedia.hasBook(item)) return true;
        if ("book".equals(item.type)) return !item.text.isEmpty() || !item.description.isEmpty();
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
        if ("book".equals(item.type)) return item;
        synchronized (state) {
            String key = itemKey(item);
            File file = downloadedFile(key);
            List<Entry> downloads = load(DOWNLOADED);
            int index = indexOf(downloads, key);
            if (index < 0 || file.length() <= 0) return item;
            Uri local = Uri.fromFile(file);
            if (OpenMedia.bundledVideoPreview(downloads.get(index).item)) {
                // Previous releases cached short iOS animations under the same film IDs.
                // Only a copy of the indicated open film can carry that film's credit.
                if (!state.getBoolean("open-preview:" + key, false)) return downloads.get(index).item;
                local = local.buildUpon().fragment(OpenMedia.PREVIEW_FRAGMENT).build();
            }
            return item.withMedia(local.toString());
        }
    }

    String downloadedBookText(Catalog.Item item) {
        if (!"book".equals(item.type)) return "";
        synchronized (state) {
            if (!isDownloaded(item)) return "";
            try {
                return new String(Files.readAllBytes(downloadedFile(itemKey(item)).toPath()),
                        java.nio.charset.StandardCharsets.UTF_8);
            } catch (IOException missing) { return ""; }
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
                if ("book".equals(item.type)) {
                    String text = OpenMedia.bookText(context, item);
                    if (text.isEmpty()) text = item.text.isEmpty() ? item.description : item.text;
                    byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    if (bytes.length == 0 || bytes.length > available) throw new IOException("Текст недоступен");
                    Files.write(temporary.toPath(), bytes);
                } else {
                    String source = OpenMedia.bundledVideoPreview(item) ? OpenMedia.videoSource(item) : item.media;
                    if (!source.startsWith(BUNDLED_MEDIA)) source = catalog.preview(item);
                    copyMedia(source, temporary, available);
                }
                synchronized (state) {
                    Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
                    List<Entry> entries = load(DOWNLOADED);
                    entries.removeIf(entry -> entry.key.equals(key));
                    entries.add(0, new Entry(key, item));
                    SharedPreferences.Editor edit = state.edit().putString(DOWNLOADED, encode(entries));
                    if (OpenMedia.bundledVideoPreview(item)) edit.putBoolean("open-preview:" + key, true);
                    if (!edit.commit()) {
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
                    && !state.edit().remove("open-preview:" + key).putString(DOWNLOADED, encode(entries)).commit()) {
                    throw new IOException("Не удалось обновить список загрузок");
                }
            }
        }
    }

    private void copyMedia(String source, File temporary, long available) throws IOException {
        try (OutputStream output = new BufferedOutputStream(new FileOutputStream(temporary))) {
            if (source.startsWith(BUNDLED_MEDIA)) {
                try (InputStream input = context.getAssets().open(source.substring("asset:///".length()))) {
                    copy(input, output, available, -1);
                }
            } else {
                copyRemotePreview(source, output, available, 8_000, 12_000);
            }
        }
    }

    static void copyRemotePreview(String source, OutputStream output, long available,
                                  int connectTimeout, int readTimeout) throws IOException {
        URI uri = previewUri(source);
        for (int attempt = 0; attempt < 4; attempt++) {
            if (uri == null) {
                throw new IOException("Недопустимый адрес аудио или видео");
            }
            HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setConnectTimeout(connectTimeout);
                connection.setReadTimeout(readTimeout);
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
                    copy(input, output, available, expected);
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
            boolean applePreview = host.equals("audio-ssl.itunes.apple.com") || host.equals("video-ssl.itunes.apple.com")
                || host.equals("audio.itunes.apple.com") || host.equals("video.itunes.apple.com")
                || host.equals("aod.itunes.apple.com") || host.endsWith(".mzstatic.com");
            if (applePreview && APPLE_MEDIA_FILE.matcher(uri.getPath()).matches()) return uri;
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

    private static void copy(InputStream source, OutputStream output, long available, long expected) throws IOException {
        long written = 0;
        long deadline = android.os.SystemClock.elapsedRealtime() + 90_000;
        try (BufferedInputStream input = new BufferedInputStream(source)) {
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = input.read(buffer)) >= 0) {
                written += count;
                if (written > available) {
                    throw new IOException("Недостаточно места для этого файла");
                }
                if (Thread.currentThread().isInterrupted() || android.os.SystemClock.elapsedRealtime() > deadline) {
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
