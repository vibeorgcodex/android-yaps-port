package org.vibeorg.yaps;

import android.app.Activity;
import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.animation.PathInterpolator;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.Toast;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Predicate;

final class MediaController {
    private static final int MUTED = 0x80ffffff;
    private static final int CHECKPOINT_MS = 5000;
    private static final int PREPARE_TIMEOUT_MS = 18_000;
    private static final int MUSIC_TOP_INSET = 62;
    private static final int MUSIC_COVER_INSET = 24;

    private final Activity activity;
    private final Catalog catalog;
    private final Runnable listener;
    private final SharedPreferences positions;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AudioManager audioManager;
    private final AudioAttributes attributes = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build();
    private final AudioFocusRequest focusRequest;
    private final List<Catalog.Item> queue = new ArrayList<>();

    private MediaPlayer player;
    private Catalog.Item item;
    private Future<?> resolve;
    private int index = -1;
    private int generation;
    private int lastPersisted;
    private boolean pending;
    private boolean ready;
    private boolean wantsPlayback;
    private boolean hasFocus;
    private boolean resumeAfterFocus;
    private boolean repeat;
    private boolean shuffled;
    private boolean closed;
    private boolean reportedPlaying;
    private boolean retriedPreview;
    private boolean restoredPaused;
    private boolean queueStep;
    private boolean stationQueue;
    private String status = "";
    private PlayerDialog sheet;
    private Dialog audioBookSheet;
    private Catalog.Item audiobookEdition, audiobookPrint, audiobookSelection;

    private Surface surface;
    private Artwork artwork;
    private Predicate<Catalog.Item> isSaved;
    private Consumer<Catalog.Item> toggleSaved;

    private final BroadcastReceiver becomingNoisy = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) pause();
        }
    };

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (closed) return;
            boolean playing = isPlaying();
            if (playing != reportedPlaying) {
                reportedPlaying = playing;
                if (listener != null) listener.run();
            }
            if (sheet != null) sheet.refresh();
            if (playing) {
                int position = positionMs();
                if (Math.abs(position - lastPersisted) >= CHECKPOINT_MS) persistPosition(position);
            }
            boolean starting = ready && wantsPlayback && !resumeAfterFocus
                    && (!isVideo(item) || surface != null);
            if (playing || starting) handler.postDelayed(this, 300);
        }
    };

    MediaController(Activity activity, Catalog catalog, Runnable listener) {
        this.activity = activity;
        this.catalog = catalog;
        this.listener = listener;
        positions = activity instanceof MainActivity ? ((MainActivity) activity).sessionPreferences("media_positions")
                : activity.getSharedPreferences("media_positions", Context.MODE_PRIVATE);
        audioManager = activity.getSystemService(AudioManager.class);
        focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(this::onAudioFocus, handler)
                .build();
        activity.setVolumeControlStream(AudioManager.STREAM_MUSIC);
        IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= 33) {
            activity.registerReceiver(becomingNoisy, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            activity.registerReceiver(becomingNoisy, filter);
        }
    }

    void setPresentation(Artwork artwork, Predicate<Catalog.Item> isSaved, Consumer<Catalog.Item> toggleSaved) {
        this.artwork = artwork;
        this.isSaved = isSaved;
        this.toggleSaved = toggleSaved;
    }

    Catalog.Item current() {
        return item;
    }

    void restorePaused(Catalog.Item entry) {
        if (entry == null || item != null || closed) return;
        item = entry;
        boolean music = "track".equals(entry.type) && positions.contains("music_queue");
        boolean book = "audiobook".equals(entry.type);
        if (book) {
            audiobookEdition = storedItem("book_edition", entry);
            audiobookPrint = storedItem("book_print", BookVersions.printEdition(catalog, audiobookEdition));
            audiobookSelection = storedItem("book_selection", audiobookEdition);
        }
        try {
            JSONArray stored = new JSONArray(positions.getString(music ? "music_queue" : book ? "book_queue" : "queue", "[]"));
            for (int i = 0; i < stored.length(); i++) {
                Catalog.Item member = Catalog.Item.fromJson(stored.getJSONObject(i));
                if (member.key().equals(entry.key())) index = i;
                queue.add(member);
            }
        } catch (JSONException ignored) {
            index = -1;
        }
        stationQueue = !book && index >= 0 && positions.getBoolean(music ? "music_station" : "station_queue", false);
        if (index < 0) {
            queue.clear();
            queue.add(entry);
            index = 0;
        }
        lastPersisted = positions.getInt(positionKey(), 0);
        restoredPaused = true;
        notifyChanged();
    }

    private Catalog.Item storedItem(String key, Catalog.Item fallback) {
        try { return Catalog.Item.fromJson(new JSONObject(positions.getString(key, ""))); }
        catch (JSONException ignored) { return fallback; }
    }

    void restoreMini(Catalog.Item display) {
        returnToMusic("audiobook".equals(display.type) ? storedItem("book_decoder", display) : display);
    }

    void returnToMusic(Catalog.Item track) {
        if (track == null || closed || sameItem(item, track)) return;
        generation++;
        if (resolve != null) resolve.cancel(true);
        persistReadyPosition();
        releasePlayer();
        wantsPlayback = false;
        status = "";
        item = null;
        index = -1;
        queue.clear();
        restorePaused(track);
    }

    boolean isPlaying() {
        return ready && player != null && player.isPlaying();
    }

    int positionMs() {
        return ready && player != null ? player.getCurrentPosition() : lastPersisted;
    }

    int durationMs() {
        if (restoredPaused) return positions.getInt("duration:" + positionKey(), 0);
        return ready && player != null ? Math.max(0, player.getDuration()) : 0;
    }

    void play(Catalog.Item entry) {
        if (entry == null || closed) return;
        queueStep = false;
        if (sameItem(entry, item) && ready) {
            start();
            return;
        }
        playQueue(Collections.singletonList(entry), 0);
    }

    void playQueue(List<Catalog.Item> entries, int startIndex) {
        startQueue(entries, startIndex, false);
    }

    boolean matchesQueue(List<Catalog.Item> entries, int selected) {
        if (selected != index || entries.size() != queue.size()) return false;
        for (int i = 0; i < entries.size(); i++) {
            if (!sameItem(entries.get(i), queue.get(i))) return false;
        }
        return true;
    }

    private void startQueue(List<Catalog.Item> entries, int startIndex, boolean station) {
        if (closed || startIndex < 0 || startIndex >= entries.size()) return;
        queueStep = false;
        stationQueue = station;
        queue.clear();
        queue.addAll(entries);
        storeQueue();
        load(startIndex, true);
    }

    boolean isQueueStep() {
        return queueStep;
    }

    private void storeQueue() {
        JSONArray saved = new JSONArray();
        if (queue.size() > 1) {
            for (Catalog.Item member : queue) saved.put(member.toJson());
        }
        String serialized = saved.toString();
        SharedPreferences.Editor edit = positions.edit().putString("queue", serialized).putBoolean("station_queue", stationQueue);
        if (!queue.isEmpty() && "audiobook".equals(queue.get(0).type)) edit.putString("book_queue", serialized);
        if (!queue.isEmpty() && "track".equals(queue.get(0).type)) {
            edit.putString("music_queue", serialized).putBoolean("music_station", stationQueue);
        }
        edit.apply();
    }

    Catalog.Item audiobookEdition() { return audiobookEdition == null ? item : audiobookEdition; }
    Catalog.Item audiobookPrint() { return audiobookPrint == null ? BookVersions.printEdition(catalog, item) : audiobookPrint; }

    Catalog.Item audiobookSelection() { return audiobookSelection == null ? audiobookEdition() : audiobookSelection; }

    void playBookQueue(List<Catalog.Item> chapters, Catalog.Item display, Catalog.Item print, Catalog.Item selected) {
        if (closed || chapters.isEmpty()) return;
        audiobookEdition = display;
        audiobookPrint = print;
        audiobookSelection = selected;
        positions.edit().putString("book_selection", selected.toJson().toString()).putString("book_edition", display.toJson().toString())
                .putString("book_print", print.toJson().toString()).apply();
        if (!matchesQueue(chapters, index)) {
            int chapter = Math.min(chapters.size()-1, positions.getInt("book_index:" + display.key(), 0));
            playQueue(chapters, Math.max(0, chapter));
        } else if (!isPlaying() && !wantsPlayback) {
            toggle();
        }
    }

    List<Catalog.Item> audiobookChapters() {
        if (item == null || !"audiobook".equals(item.type)) return Collections.emptyList();
        List<Catalog.Item> chapters = new ArrayList<>();
        for (Catalog.Item chapter : queue) if ("audiobook".equals(chapter.type)) chapters.add(chapter);
        return chapters;
    }

    void selectAudiobookChapter(Catalog.Item chapter) {
        if (closed || item == null || !"audiobook".equals(item.type)) return;
        for (int i = 0; i < queue.size(); i++) {
            if (sameItem(chapter, queue.get(i))) {
                if (i == index) seek(0);
                else load(i, wantsPlayback);
                return;
            }
        }
    }

    Catalog.Item neighborTrack(int direction) {
        if (closed || item == null || !"track".equals(item.type) || Math.abs(direction) != 1) return null;
        if (queue.size() > 1) return queue.get(Math.floorMod(index + direction, queue.size()));
        return WaveTracks.contains(item) ? WaveTracks.neighbor(item, direction) : null;
    }

    boolean stepTrack(int direction) {
        Catalog.Item next = neighborTrack(direction);
        if (next == null) return false;
        int target = Math.floorMod(index + direction, queue.size());
        if (queue.size() == 1) {
            queue.set(0, next);
            storeQueue();
        }
        queueStep = true;
        changeTrack(target, wantsPlayback);
        return true;
    }

    void enqueueNext(Catalog.Item entry) {
        if (entry != null) enqueueNext(Collections.singletonList(entry));
    }

    void enqueueNext(List<Catalog.Item> entries) {
        if (closed) return;
        List<Catalog.Item> tracks = new ArrayList<>();
        for (Catalog.Item entry : entries) if (entry != null && "track".equals(entry.type)) tracks.add(entry);
        if (tracks.isEmpty()) return;
        if (item == null || !"track".equals(item.type)) {
            playQueue(tracks, 0);
            return;
        }
        queue.addAll(index + 1, tracks);
        storeQueue();
        if (sheet != null) sheet.queueChanged();
    }

    void playStationQueue(List<Catalog.Item> tracks) {
        startQueue(tracks, 0, true);
    }

    void addStationPreviews(List<Catalog.Item> tracks) {
        if (!stationQueue || tracks.isEmpty()) return;
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (Catalog.Item entry : queue) seen.add(entry.key());
        int insert = index + 1;
        for (Catalog.Item track : tracks) {
            if ("track".equals(track.type) && !track.media.isEmpty() && seen.add(track.key())) {
                queue.add(insert++, track);
            }
        }
        storeQueue();
        if (sheet != null && insert > index + 1 && !sheet.scrubbing) sheet.queueChanged();
    }

    void dismissPlayer() {
        if (audioBookSheet != null) audioBookSheet.dismiss();
        audioBookSheet = null;
        if (sheet != null) sheet.dialog.dismiss();
    }

    private void changeTrack(int target, boolean autoplay) {
        positions.edit().remove(queue.get(target).key()).apply();
        if (autoplay) {
            load(target, true);
        } else {
            persistReadyPosition();
            releasePlayer();
            generation++;
            if (resolve != null) resolve.cancel(true);
            index = target;
            item = queue.get(index);
            lastPersisted = 0;
            restoredPaused = true;
            status = "";
            if (sheet != null) sheet.itemChanged();
            notifyChanged();
        }
    }

    void refreshVolume() {
        if (player == null || !ready || isVideo(item)) return;
        float volume = activity instanceof MainActivity
                ? DeveloperMenuView.settings((MainActivity) activity).getInt("musicVolume", 50) / 100f : .5f;
        volume = Math.max(0f, Math.min(1f, volume));
        player.setVolume(volume, volume);
    }

    private static boolean sameItem(Catalog.Item first, Catalog.Item second) {
        return first != null && second != null && first.id.equals(second.id)
                && first.type.equals(second.type) && first.media.equals(second.media);
    }

    static boolean isVideo(Catalog.Item entry) {
        if (entry == null || "track".equals(entry.type) || "audiobook".equals(entry.type)) return false;
        return entry.isCinema()
                || entry.media.endsWith(".mp4") || entry.media.endsWith(".webm");
    }

    private void load(int target, boolean autoplay) {
        persistReadyPosition();
        releasePlayer();
        if (resolve != null) resolve.cancel(true);
        index = target;
        item = queue.get(index);
        restoredPaused = false;
        lastPersisted = positions.getInt(positionKey(), 0);
        retriedPreview = false;
        pending = true;
        wantsPlayback = autoplay;
        status = "Загрузка…";
        int ticket = ++generation;
        Catalog.Item entry = item;
        if ("audiobook".equals(item.type) && audiobookEdition != null) {
            positions.edit().putInt("book_index:" + audiobookEdition.key(), index)
                    .putString("book_decoder", item.toJson().toString()).apply();
        }
        if (audioBookSheet != null && !"audiobook".equals(entry.type)) audioBookSheet.dismiss();
        if (sheet != null) {
            if ("audiobook".equals(entry.type)) sheet.dialog.dismiss();
            else sheet.itemChanged();
        }
        notifyChanged();
        scheduleTimeout(ticket);
        if (isVideo(entry) || !entry.media.isEmpty()) {
            prepare(ticket, isVideo(entry) ? OpenMedia.videoSource(entry) : entry.media);
            return;
        }
        if (entry.type.equals("audiobook")) {
            unavailable("Для этого материала нет доступного фрагмента");
            return;
        }
        resolvePreview(ticket, entry);
    }

    private void resolvePreview(int ticket, Catalog.Item entry) {
        resolve = executor.submit(() -> {
            String result;
            try {
                result = catalog.preview(entry);
            } catch (Exception e) {
                result = null;
            }
            String source = result;
            handler.post(() -> prepare(ticket, source));
        });
    }

    private void prepare(int ticket, String source) {
        if (closed || ticket != generation || !pending) return;
        if (source == null || source.trim().isEmpty()) {
            if (resumeLocalStation()) return;
            unavailable("Не удалось найти звуковое превью");
            return;
        }
        if ((stationQueue || WaveTracks.contains(item) || "audiobook".equals(item.type)) && source.startsWith("https:")) {
            // MediaPlayer.setDataSource(https) may block the UI before prepareAsync. These endpoints
            // supply previews: fetch one bounded file off-thread, so cancellation and local fallback stay responsive.
            resolve = executor.submit(() -> {
                java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
                try {
                    Library.copyRemotePreview(source, output, 8L * 1024 * 1024, 1800, 1800);
                    byte[] bytes = output.toByteArray();
                    handler.post(() -> prepareDecoder(ticket, source, bytes));
                } catch (IOException error) {
                    handler.post(() -> {
                        if (ticket == generation && pending && !resumeLocalStation()) unavailable("Не удалось открыть фрагмент");
                    });
                }
            });
        } else prepareDecoder(ticket, source, null);
    }

    private void prepareDecoder(int ticket, String source, byte[] bytes) {
        if (closed || ticket != generation || !pending) return;
        MediaPlayer candidate = new MediaPlayer();
        player = candidate;
        try {
            candidate.setAudioAttributes(attributes);
            if (surface != null && isVideo(item)) candidate.setSurface(surface);
            if (bytes == null) setSource(candidate, source);
            else candidate.setDataSource(new android.media.MediaDataSource() {
                public long getSize() { return bytes.length; }
                public int readAt(long position, byte[] target, int offset, int size) {
                    if (size == 0) return 0;
                    if (position < 0 || position >= bytes.length) return -1;
                    int count = Math.min(size, bytes.length - (int) position);
                    System.arraycopy(bytes, (int) position, target, offset, count);
                    return count;
                }
                public void close() {}
            });
            candidate.setOnPreparedListener(p -> {
                if (!isCurrent(p, ticket)) return;
                pending = false;
                ready = true;
                refreshVolume();
                status = "";
                int encodedMs = durationMs();
                positions.edit().putInt("duration:" + positionKey(), encodedMs).apply();
                int startAt = isVideo(item) && !positions.contains(positionKey())
                        ? OpenMedia.initialVideoPosition(item, encodedMs) : lastPersisted;
                if (startAt > 0 && startAt < encodedMs) seek(startAt);
                if (wantsPlayback) start();
                else notifyChanged();
            });
            candidate.setOnVideoSizeChangedListener((p, width, height) -> {
                if (isCurrent(p, ticket) && sheet != null) sheet.fitVideo(width, height);
            });
            candidate.setOnCompletionListener(p -> {
                if (isCurrent(p, ticket)) completed();
            });
            candidate.setOnSeekCompleteListener(p -> {
                if (isCurrent(p, ticket) && sheet != null) sheet.refresh();
            });
            candidate.setOnErrorListener((p, what, extra) -> {
                if (isCurrent(p, ticket)) onPlaybackError(source);
                return true;
            });
            candidate.prepareAsync();
        } catch (IOException | RuntimeException e) {
            if (!resumeLocalStation()) unavailable("Не удалось открыть фрагмент");
        }
    }

    private boolean resumeLocalStation() {
        if ((!stationQueue && !WaveTracks.contains(item)) || item.media.startsWith("file:")
                || item.media.startsWith("asset:")) return false;
        if (!stationQueue) {
            if (!wantsPlayback) return false;
            List<Catalog.Item> sources = new ArrayList<>();
            for (Catalog.Item entry : catalog.local()) {
                if ("track".equals(entry.type) && entry.media.startsWith("asset:///media/open/")) sources.add(entry);
            }
            if (sources.isEmpty()) return false;
            playStationQueue(sources);
            return true;
        }
        for (int offset = 1; offset < queue.size(); offset++) {
            int next = (index + offset) % queue.size();
            String source = queue.get(next).media;
            if (source.startsWith("asset:") || source.startsWith("file:")) {
                changeTrack(next, wantsPlayback);
                return true;
            }
        }
        return false;
    }

    private void onPlaybackError(String source) {
        if (resumeLocalStation()) return;
        if (retriedPreview || !source.startsWith("https://") || !item.type.equals("track")) {
            unavailable("Не удалось воспроизвести фрагмент");
            return;
        }
        retriedPreview = true;
        releasePlayer();
        pending = true;
        status = "Обновление звукового превью…";
        int ticket = ++generation;
        notifyChanged();
        resolvePreview(ticket, item);
        scheduleTimeout(ticket);
    }

    private void scheduleTimeout(int ticket) {
        handler.postDelayed(() -> {
            if (ticket == generation && pending && !resumeLocalStation()) unavailable("Загрузка заняла слишком много времени");
        }, (stationQueue || WaveTracks.contains(item) || "audiobook".equals(item.type)) && !item.media.startsWith("asset:") && !item.media.startsWith("file:")
                ? 2000 : PREPARE_TIMEOUT_MS);
    }

    private boolean isCurrent(MediaPlayer candidate, int ticket) {
        return !closed && candidate == player && ticket == generation;
    }

    private void setSource(MediaPlayer candidate, String source) throws IOException {
        Uri uri = Uri.parse(source);
        String scheme = uri.getScheme();
        if ("asset".equals(scheme) && (source.startsWith("asset:///media/") || !PersonalCatalog.path(source).isEmpty())) {
            String path = source.substring("asset:///".length());
            try (AssetFileDescriptor descriptor = activity.getAssets().openFd(path)) {
                candidate.setDataSource(descriptor.getFileDescriptor(),
                        descriptor.getStartOffset(), descriptor.getLength());
            }
        } else if ("https".equals(scheme) || "file".equals(scheme) || "content".equals(scheme)) {
            candidate.setDataSource(activity, uri);
        } else {
            throw new IOException("Unsupported media scheme");
        }
    }

    void toggle() {
        if (item == null || closed) return;
        if (isPlaying() || wantsPlayback) pause();
        else if (ready) start();
        else if (pending) {
            wantsPlayback = true;
            notifyChanged();
        } else load(index, true);
    }

    private void start() {
        wantsPlayback = true;
        if (!ready || player == null) return;
        if (isVideo(item) && surface == null) return;
        if (!hasFocus) {
            hasFocus = audioManager != null
                    && audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if (!hasFocus) {
                wantsPlayback = false;
                status = "Звук сейчас используется другим приложением";
                notifyChanged();
                return;
            }
        }
        status = "";
        if (durationMs() > 0 && positionMs() >= durationMs() - 150) seek(0);
        player.start();
        if ("audiobook".equals(item.type)) applyAudiobookSpeed();
        notifyChanged();
    }

    void pause() {
        wantsPlayback = false;
        resumeAfterFocus = false;
        if (isPlaying()) player.pause();
        persistReadyPosition();
        abandonFocus();
        notifyChanged();
    }

    private void onAudioFocus(int change) {
        if (closed) return;
        if (change == AudioManager.AUDIOFOCUS_GAIN) {
            if (resumeAfterFocus) {
                resumeAfterFocus = false;
                start();
            }
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            resumeAfterFocus = wantsPlayback;
            if (isPlaying()) player.pause();
            notifyChanged();
        } else if (change == AudioManager.AUDIOFOCUS_LOSS) {
            pause();
        }
    }

    float audiobookSpeed() { return positions.getFloat("book_speed", 1f); }

    void setAudiobookSpeed(float speed) {
        if (!Float.isFinite(speed) || speed < .5f || speed > 3f || speed == audiobookSpeed()) return;
        positions.edit().putFloat("book_speed", speed).apply();
        // setPlaybackParams can start a paused Android MediaPlayer. Apply on the next
        // explicit start in that case, keeping a user's paused state intact.
        if (isPlaying() && "audiobook".equals(item.type)) applyAudiobookSpeed();
    }

    private void applyAudiobookSpeed() {
        if (player != null) player.setPlaybackParams(player.getPlaybackParams().setPitch(1f).setSpeed(audiobookSpeed()));
    }

    void showDevices() {
        if (!(activity instanceof MainActivity) || isVideo(item)) {
            openDeviceSettings(Settings.ACTION_CAST_SETTINGS);
            return;
        }
        android.media.MediaRouter router = (android.media.MediaRouter) activity.getSystemService(Activity.MEDIA_ROUTER_SERVICE);
        int audio = android.media.MediaRouter.ROUTE_TYPE_LIVE_AUDIO;
        List<ActionSheet.Entry> choices = new ArrayList<>();
        if (router != null) {
            android.media.MediaRouter.RouteInfo selected = router.getSelectedRoute(audio);
            for (int i = 0; i < router.getRouteCount(); i++) {
                android.media.MediaRouter.RouteInfo route = router.getRouteAt(i);
                if (!route.isEnabled() || (route.getSupportedTypes() & audio) == 0) continue;
                choices.add(new ActionSheet.Entry(route == selected ? "iconDone" : "iconCastMusic",
                        route.getName(activity).toString(), () -> router.selectRoute(audio, route)));
            }
        }
        ActionSheet routes = new ActionSheet((MainActivity) activity);
        routes.group(choices.toArray(new ActionSheet.Entry[0]));
        routes.group(new ActionSheet.Entry("iconCastMusic", "Подключить Bluetooth-устройство",
                () -> openDeviceSettings(Settings.ACTION_BLUETOOTH_SETTINGS)));
        android.view.Window source = audioBookSheet != null && audioBookSheet.isShowing() ? audioBookSheet.getWindow()
                : sheet != null && sheet.dialog.isShowing() ? sheet.dialog.getWindow() : activity.getWindow();
        routes.show(source);
    }

    private void openDeviceSettings(String setting) {
        try { activity.startActivity(new Intent(setting)); }
        catch (ActivityNotFoundException unavailable) {
            Toast.makeText(activity, "Выбор устройства недоступен", Toast.LENGTH_SHORT).show();
        }
    }

    void seek(int millis) {
        if (restoredPaused) {
            int target = Math.max(0, Math.min(millis, durationMs()));
            persistPosition(target);
            if (sheet != null) sheet.showPosition(target);
            return;
        }
        if (!ready || player == null) return;
        int target = Math.max(0, Math.min(millis, durationMs()));
        player.seekTo(target, MediaPlayer.SEEK_CLOSEST);
        persistPosition(target);
        if (sheet != null) sheet.showPosition(target);
    }

    private void completed() {
        persistPosition(0);
        if (repeat && !"audiobook".equals(item.type)) {
            seek(0);
            start();
        } else if ("track".equals(item.type)) {
            if (!stepTrack(1)) {
                seek(0);
                start();
            }
        } else if (index + 1 < queue.size()) {
            loadNext(true);
        } else {
            wantsPlayback = false;
            abandonFocus();
            notifyChanged();
        }
    }

    private void loadNext(boolean fromCompletion) {
        if ("track".equals(item.type)) {
            stepTrack(1);
            return;
        }
        if (index + 1 >= queue.size()) return;
        int next = index + 1;
        if (shuffled && !"audiobook".equals(item.type) && queue.size() - next > 1) {
            int other = java.util.concurrent.ThreadLocalRandom.current().nextInt(next, queue.size());
            Collections.swap(queue, next, other);
        }
        if (fromCompletion) {
            // The completed item should reopen from the beginning.
            ready = false;
        }
        load(next, true);
    }

    private void unavailable(String message) {
        if (item != null && "audiobook".equals(item.type) && !item.media.startsWith("asset:")) {
            Catalog.Item display = audiobookEdition(), print = audiobookPrint();
            BookVersions.Audio fallback = BookVersions.availableAudio(catalog, print, BookVersions.exampleRecording(catalog));
            if (!fallback.chapters.isEmpty()) {
                boolean resume = wantsPlayback;
                playBookQueue(BookVersions.playbackChapters(fallback, display, print), display, print, audiobookSelection());
                if (!resume) pause();
                return;
            }
        }
        generation++;
        if (resolve != null) resolve.cancel(true);
        releasePlayer();
        wantsPlayback = false;
        status = message;
        notifyChanged();
    }

    private void releasePlayer() {
        pending = false;
        ready = false;
        resumeAfterFocus = false;
        abandonFocus();
        if (player != null) {
            player.release();
            player = null;
        }
    }

    private void abandonFocus() {
        if (hasFocus) audioManager.abandonAudioFocusRequest(focusRequest);
        hasFocus = false;
    }

    private String positionKey() {
        return item.type + ":" + item.id;
    }

    private void persistReadyPosition() {
        if (!ready) return;
        int currentPosition = positionMs();
        persistPosition(currentPosition >= durationMs() - 150 ? 0 : currentPosition);
    }

    private void persistPosition(int millis) {
        lastPersisted = millis;
        if (item != null) positions.edit().putInt(positionKey(), millis).apply();
    }

    Dialog showPlayer() {
        if (item == null || closed || activity.isFinishing()) return null;
        if ("audiobook".equals(item.type)) {
            if (audioBookSheet == null || !audioBookSheet.isShowing()) audioBookSheet = AudioBookPlayer.show(activity, this);
            return audioBookSheet;
        }
        if (audioBookSheet != null) audioBookSheet.dismiss();
        if (sheet != null) return sheet.dialog;
        PlayerDialog shown = new PlayerDialog();
        sheet = shown;
        shown.open();
        notifyChanged();
        return shown.dialog;
    }

    private void notifyChanged() {
        if (closed) return;
        handler.removeCallbacks(tick);
        reportedPlaying = isPlaying();
        if (listener != null) listener.run();
        tick.run();
    }

    void close() {
        if (closed) return;
        closed = true;
        generation++;
        persistReadyPosition();
        dismissPlayer();
        releasePlayer();
        activity.unregisterReceiver(becomingNoisy);
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }

    private int dp(float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private static String time(int millis) {
        int seconds = millis / 1000;
        if (seconds < 3600) return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
        return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    private final class PlayerDialog {
        final Dialog dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        FrameLayout viewport;
        View chrome;
        TextView state;
        TextView elapsed;
        TextView remaining;
        ImageButton toggle;
        ImageButton saved;
        SeekBar slider;
        TextureView texture;
        FrameLayout videoFrame;
        TrackSwipeView coverStrip;
        int committingPage;
        TextView trackTitle, trackArtist, trackAlbum;
        WaveReplyView trackReply;
        ImageView trackAvatar;
        LinearLayout trackQueue, displayedQueueRows;
        final List<Catalog.Item> displayedQueue = new ArrayList<>();
        int displayedStart;
        ChromeFade musicHeaderShade;
        PlayerBackdrop musicBackdrop;
        float coverOffset;
        ImageView cover;
        ImageView previousCover;
        ImageView nextCover;
        Surface videoSurface;
        boolean scrubbing;
        boolean resumeAfterScrub;
        boolean crop = true;
        boolean rotate = true;
        boolean queueExpanded = true;
        boolean controlsVisible = true;
        boolean coverPaused;
        boolean dismissing;
        int videoWidth;
        int videoHeight;
        String playbackGlyph = "";
        long lastTouch = SystemClock.uptimeMillis();

        void open() {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.getWindow().setWindowAnimations(0);
            dialog.setOnDismissListener(d -> {
                if (sheet != this) return;
                sheet = null;
                releaseSurface(videoSurface);
                if (!closed && isVideo(item)) pause();
                else notifyChanged();
            });
            rebuild();
            dialog.show();
            dialog.getWindow().setLayout(-1, -1);
            configureWindow();
            if (ValueAnimator.areAnimatorsEnabled()) {
                viewport.setTranslationY(activity.getResources().getDisplayMetrics().heightPixels);
                viewport.animate().translationY(0).setDuration(500)
                        .setInterpolator(new PathInterpolator(.23f, 1f, .32f, 1f)).start();
            }
        }

        private void dismissPlayer() {
            if (dismissing) return;
            if (!ValueAnimator.areAnimatorsEnabled()) {
                dialog.dismiss();
                return;
            }
            dismissing = true;
            viewport.animate().translationY(viewport.getHeight()).setDuration(400)
                    .setInterpolator(new PathInterpolator(.4f, 0f, 1f, 1f))
                    .withEndAction(dialog::dismiss).start();
        }

        void rebuild() {
            releaseSurface(videoSurface);
            videoSurface = null;
            texture = null;
            videoFrame = null;
            coverStrip = null;
            trackQueue = null;
            displayedQueueRows = null;
            displayedQueue.clear();
            coverOffset = 0;
            musicHeaderShade = null;
            saved = null;
            videoWidth = 0;
            videoHeight = 0;
            scrubbing = false;
            playbackGlyph = "";
            boolean landscape = isVideo(item);
            viewport = landscape ? new LandscapeViewport() : new FrameLayout(activity);
            viewport.setBackgroundColor(Color.BLACK);
            if (landscape) buildMovie();
            else buildMusic();
            dialog.setContentView(viewport);
            configureWindow();
            refresh();
        }

        private void configureWindow() {
            boolean landscape = isVideo(item);
            Window window = dialog.getWindow();
            window.setBackgroundDrawableResource(android.R.color.black);
            if (landscape) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.BLACK);
            if (Build.VERSION.SDK_INT >= 30) {
                window.setDecorFitsSystemWindows(false);
                WindowInsetsController bars = window.getInsetsController();
                if (bars != null) {
                    bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    if (landscape) bars.hide(WindowInsets.Type.systemBars());
                    else {
                        bars.show(WindowInsets.Type.systemBars());
                        bars.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
                    }
                }
            } else {
                window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | (landscape ? View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY : 0));
            }
        }

        private void buildMusic() {
            if (musicBackdrop == null) musicBackdrop = new PlayerBackdrop(activity, false);
            if (musicBackdrop.getParent() != null) ((ViewGroup) musicBackdrop.getParent()).removeView(musicBackdrop);
            viewport.addView(musicBackdrop, frame(-1, -1, Gravity.TOP));
            ScrollView scroll = new ScrollView(activity);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.setFillViewport(true);
            viewport.addView(scroll, frame(-1, -1, Gravity.TOP));
            LinearLayout body = column();
            scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
            body.setClipChildren(false);
            int minimumTop = activity.getResources().getConfiguration().screenHeightDp >= 720
                    ? MUSIC_TOP_INSET : 24;
            body.setPadding(0, dp(minimumTop + 56), 0, dp(56));
            buildCovers(body);

            TextView title = trackTitle = text(item.title, 28, Color.WHITE, true);
            title.setTypeface(IosAssets.display(activity, true));
            title.setSingleLine();
            title.setEllipsize(TextUtils.TruncateAt.MARQUEE);
            title.setMarqueeRepeatLimit(-1);
            title.setSelected(true);
            LinearLayout.LayoutParams titleSlot = inset(MUSIC_COVER_INSET, 24, MUSIC_COVER_INSET, 0);
            titleSlot.height = Math.max(dp(28), Math.round(title.getTextSize()));
            // Center the natural YS line in the 28 dp display slot as iOS does, keeping descenders visible.
            Paint.FontMetrics titleMetrics = title.getPaint().getFontMetrics();
            int inkHeight = (int) Math.ceil(titleMetrics.descent - titleMetrics.ascent);
            FrameLayout titleLine = new FrameLayout(activity);
            titleLine.setClipChildren(false);
            FrameLayout.LayoutParams inkSlot = frame(-1, inkHeight, Gravity.TOP);
            inkSlot.topMargin = (titleSlot.height - inkHeight) / 2;
            titleLine.addView(title, inkSlot);
            body.addView(titleLine, titleSlot);
            LinearLayout artist = row();
            artist.setClipChildren(false);
            ImageView avatar = trackAvatar = art(item, "mockPlayerCover", 20);
            artist.addView(avatar, new LinearLayout.LayoutParams(dp(40), dp(40)));
            LinearLayout name = column();
            trackArtist = line(item.subtitle, 15, Color.WHITE, false);
            name.addView(trackArtist);
            name.addView(line("2005", 15, MUTED, false));
            LinearLayout.LayoutParams nameSlot = new LinearLayout.LayoutParams(0, -2, 1);
            nameSlot.leftMargin = dp(8);
            artist.addView(name, nameSlot);
            artist.addView(icon("iconRead", "Текст песни", 46, 21, true,
                    () -> Toast.makeText(activity, "Текст песни недоступен", Toast.LENGTH_SHORT).show()));
            artist.addView(more(46));
            LinearLayout.LayoutParams artistSlot = inset(MUSIC_COVER_INSET, 4, 21, 0);
            artistSlot.height = dp(40);
            body.addView(artist, artistSlot);

            state = line("", 13, MUTED, false);
            body.addView(state, inset(24, 4, 24, 0));
            LinearLayout timeline = row();
            elapsed = line("0:00", 13, MUTED, false);
            remaining = line("0:00", 13, MUTED, false);
            elapsed.setFontFeatureSettings("tnum");
            remaining.setFontFeatureSettings("tnum");
            elapsed.setMinWidth(dp(27));
            remaining.setMinWidth(dp(27));
            remaining.setGravity(Gravity.END);
            timeline.addView(elapsed, new LinearLayout.LayoutParams(-2, -2));
            timeline.addView(timeline(6), new LinearLayout.LayoutParams(0, dp(44), 1));
            timeline.addView(remaining, new LinearLayout.LayoutParams(-2, -2));
            body.addView(timeline, inset(24, 11, 24, 0));

            LinearLayout transport = row();
            transport.setGravity(Gravity.CENTER);
            addTransport(transport, icon("iconDislike", "Не нравится", 64, 26, false, () -> loadNext(false)));
            ImageButton restart = icon("iconNext", "Предыдущий трек", 64, 32, false, () -> {
                if (!coverStrip.advance(-1)) seek(0);
            });
            restart.setScaleX(-1);
            addTransport(transport, restart);
            transport.addView(new View(activity), new LinearLayout.LayoutParams(dp(12), 1));
            toggle = icon("iconPlay", "Играть", 64, 32, true, MediaController.this::toggle);
            addTransport(transport, toggle);
            transport.addView(new View(activity), new LinearLayout.LayoutParams(dp(12), 1));
            addTransport(transport, icon("iconNext", "Дальше", 64, 32, false, () -> coverStrip.advance(1)));
            saved = icon("iconLove", "Нравится", 64, 26, false, () -> {
                if (toggleSaved != null) toggleSaved.accept(item);
                updateSaved();
            });
            addTransport(transport, saved);
            updateSaved();
            LinearLayout.LayoutParams transportSlot = new LinearLayout.LayoutParams(dp(344), dp(64));
            transportSlot.gravity = Gravity.CENTER_HORIZONTAL;
            transportSlot.topMargin = dp(14);
            body.addView(transport, transportSlot);
            if (activity instanceof MainActivity && ((MainActivity)activity).isPersonalMode()) {
                trackReply = new WaveReplyView((MainActivity)activity);
                trackReply.bind(item);
                body.addView(trackReply, inset(16,16,16,0));
            }
            viewport.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                int width = Math.min(dp(344), r - l - dp(24));
                if (width > 0 && transportSlot.width != width) {
                    transportSlot.width = width;
                    transport.setLayoutParams(transportSlot);
                }
            });
            trackQueue = column();
            body.addView(trackQueue);
            updateQueueRows();

            musicHeaderShade = ChromeFade.header(viewport, scroll, dp(minimumTop + 44));
            musicHeaderShade.setBackground(musicBackdrop.header());
            FrameLayout header = new FrameLayout(activity);
            FrameLayout.LayoutParams collapseSlot = frame(dp(48), dp(44), Gravity.START);
            collapseSlot.leftMargin = dp(4);
            header.addView(headerButton("iconChevronDown", "Свернуть", this::dismissPlayer), collapseSlot);
            FrameLayout.LayoutParams castSlot = frame(dp(48), dp(44), Gravity.END);
            castSlot.rightMargin = dp(4);
            header.addView(headerButton("iconCastMusic", "Слушать на другом устройстве", MediaController.this::showDevices), castSlot);
            LinearLayout captions = column();
            TextView now = line("Сейчас играет", 13, MUTED, false);
            now.setGravity(Gravity.CENTER);
            TextView album = trackAlbum = line("Альбом «" + item.title + "»", 15, MUTED, true);
            album.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams nowSlot = new LinearLayout.LayoutParams(-1, dp(16));
            nowSlot.bottomMargin = dp(2);
            captions.addView(now, nowSlot);
            captions.addView(album);
            FrameLayout.LayoutParams captionSlot = frame(-1, -2, Gravity.CENTER);
            captionSlot.leftMargin = dp(58);
            captionSlot.rightMargin = dp(58);
            header.addView(captions, captionSlot);
            FrameLayout.LayoutParams headerSlot = frame(-1, dp(44), Gravity.TOP);
            headerSlot.topMargin = dp(minimumTop);
            viewport.addView(header, headerSlot);
            viewport.setOnApplyWindowInsetsListener((v, insets) -> {
                int top = Math.max(dp(minimumTop), insets.getSystemWindowInsetTop());
                int bottom = insets.getSystemWindowInsetBottom();
                headerSlot.topMargin = top;
                header.setLayoutParams(headerSlot);
                musicHeaderShade.height(top + dp(44));
                body.setPadding(0, top + dp(56), 0, bottom + dp(56));
                return insets;
            });
        }

        private ImageButton headerButton(String asset, String label, Runnable action) {
            ImageButton button = icon(asset, label, 48, 24, false, action);
            button.setPadding(dp(12), dp(10), dp(12), dp(10));
            return button;
        }

        private void buildCovers(LinearLayout body) {
            coverStrip = new TrackSwipeView(activity) {
                @Override protected float pageWidth() { return Math.min(dp(560), getWidth() - dp(48)); }
                @Override protected boolean canStep(int direction) { return neighborTrack(direction) != null; }
                @Override protected void drawOffset(float pages) {
                    coverOffset = pages;
                    positionCovers(false);
                }
                @Override protected void step(int direction) {
                    committingPage = direction;
                    try {
                        stepTrack(direction);
                    } finally {
                        committingPage = 0;
                    }
                }
            };
            coverStrip.setContentDescription("Обложки треков");
            coverStrip.setClipChildren(true);
            previousCover = art(neighborTrack(-1), "mockPrevCover", 18);
            nextCover = art(neighborTrack(1), "mockPlayerCover", 18);
            previousCover.setVisibility(neighborTrack(-1) != null ? View.VISIBLE : View.INVISIBLE);
            nextCover.setVisibility(neighborTrack(1) != null ? View.VISIBLE : View.INVISIBLE);
            cover = art(item, "mockPlayerCover", 18);
            musicBackdrop.bind(cover, item.key());
            GradientDrawable border = rounded(Color.TRANSPARENT, 18);
            border.setStroke(dp(.67f), 0x15ffffff);
            cover.setForeground(border);
            coverStrip.addView(previousCover, frame(1, 1, Gravity.CENTER));
            coverStrip.addView(nextCover, frame(1, 1, Gravity.CENTER));
            coverStrip.addView(cover, frame(1, 1, Gravity.CENTER));
            coverPaused = !wantsPlayback;
            body.addView(coverStrip, new LinearLayout.LayoutParams(-1,
                    Math.min(dp(560), activity.getResources().getDisplayMetrics().widthPixels - dp(48))));
            coverStrip.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (r - l <= 0 || r - l == or - ol && b - t == ob - ot) return;
                int side = Math.min(dp(560), r - l - dp(48));
                if (coverStrip.getLayoutParams().height != side) {
                    coverStrip.getLayoutParams().height = side;
                    coverStrip.requestLayout();
                }
                for (ImageView image : new ImageView[]{cover, previousCover, nextCover}) {
                    image.setLayoutParams(frame(side, side, Gravity.CENTER));
                }
                positionCovers(false);
            });
        }

        void itemChanged() {
            if (coverStrip == null || isVideo(item)) {
                rebuild();
                return;
            }
            // Reuse the bitmap already travelling under the finger; its loader also stays attached.
            if (committingPage != 0) {
                ImageView oldCenter = cover;
                cover = committingPage > 0 ? nextCover : previousCover;
                if (committingPage > 0) {
                    nextCover = previousCover;
                    previousCover = oldCenter;
                } else {
                    previousCover = nextCover;
                    nextCover = oldCenter;
                }
                Drawable border = oldCenter.getForeground();
                oldCenter.setForeground(null);
                cover.setForeground(border);
                coverOffset = 0;
            } else {
                coverStrip.cancelPaging();
            }
            styleArtwork(cover, item, "mockPlayerCover", 18, Math.max(dp(100), coverStrip.getWidth()));
            musicBackdrop.bind(cover, item.key());
            trackTitle.setText(item.title);
            if (trackReply != null) trackReply.bind(item);
            trackArtist.setText(item.subtitle);
            trackAlbum.setText("Альбом «" + item.title + "»");
            styleArtwork(trackAvatar, item, "mockPlayerCover", 20, dp(48));
            queueChanged();
            positionCovers(false);
            updateSaved();
            refresh();
        }

        void queueChanged() {
            if (coverStrip == null) return;
            refreshNeighbors();
            updateQueueRows();
        }

        private void updateQueueRows() {
            int from = index + 1;
            trackQueue.setVisibility(from < queue.size() ? View.VISIBLE : View.GONE);
            if (from >= queue.size() && displayedQueueRows == null) return;
            if (displayedQueueRows == null || !displayedQueue.equals(queue)) {
                trackQueue.removeAllViews();
                addQueue(trackQueue);
                displayedQueue.clear();
                displayedQueue.addAll(queue);
                displayedStart = queue.size();
            }
            if (displayedQueueRows.getChildCount() == 0) {
                for (int i = from; i < queue.size(); i++) displayedQueueRows.addView(queueRow(i));
            } else if (from > displayedStart) {
                displayedQueueRows.removeViews(0, from - displayedStart);
            } else {
                for (int i = displayedStart - 1; i >= from; i--) displayedQueueRows.addView(queueRow(i), 0);
            }
            displayedStart = from;
        }

        private void refreshNeighbors() {
            if (coverStrip == null) return;
            for (int direction : new int[]{-1, 1}) {
                ImageView neighbor = direction < 0 ? previousCover : nextCover;
                Catalog.Item entry = neighborTrack(direction);
                neighbor.setVisibility(entry != null ? View.VISIBLE : View.INVISIBLE);
                styleArtwork(neighbor, entry, "mockPlayerCover", 18, Math.max(dp(100), coverStrip.getWidth()));
            }
        }

        private void positionCovers(boolean animate) {
            if (cover == null || coverStrip == null || coverStrip.getWidth() <= 0) return;
            float side = coverStrip.pageWidth();
            float centerScale = coverPaused ? 277f / 327f : 1f;
            float neighborScale = 263.15f / 327f;
            double tilt = Math.toRadians(3);
            float rotatedBox = side * neighborScale * (float) (Math.cos(tilt) + Math.sin(tilt));
            float spread = coverPaused ? (side * centerScale + rotatedBox) / 2 + dp(12) : side;
            for (int slot = -1; slot <= 1; slot++) {
                ImageView image = slot == -1 ? previousCover : slot == 0 ? cover : nextCover;
                float position = coverOffset + slot;
                float distance = Math.min(1f, Math.abs(position));
                float scale = centerScale + (neighborScale - centerScale) * distance;
                ((GradientDrawable) image.getBackground()).setCornerRadius(dp(18f / scale));
                if (image.getForeground() instanceof GradientDrawable)
                    ((GradientDrawable) image.getForeground()).setCornerRadius(dp(18f / scale));
                image.setRotation(Math.max(-1f, Math.min(1f, position)) * 3);
                image.setTranslationZ(dp(5) * (1 - distance));
                moveCover(image, scale, position * spread, distance * side * 13.78f / 327f,
                        coverPaused ? 1 : 1 - distance, animate);
            }
        }

        private void moveCover(ImageView image, float scale, float x, float y, float opacity, boolean animated) {
            if (animated && ValueAnimator.areAnimatorsEnabled()) {
                image.animate().scaleX(scale).scaleY(scale).translationX(x).translationY(y).alpha(opacity)
                        .setDuration(500).setInterpolator(new PathInterpolator(.2f, .95f, .35f, 1.08f)).start();
            } else {
                image.animate().cancel();
                image.setScaleX(scale);
                image.setScaleY(scale);
                image.setTranslationX(x);
                image.setTranslationY(y);
                image.setAlpha(opacity);
            }
        }

        private void buildMovie() {
            FrameLayout scene = new FrameLayout(activity);
            viewport.addView(scene, frame(-1, -1, Gravity.CENTER));
            videoFrame = new FrameLayout(activity);
            scene.addView(videoFrame, frame(-1, -1, Gravity.CENTER));
            bindVideoSurface();
            View hit = new View(activity);
            scene.addView(hit, frame(-1, -1, Gravity.CENTER));
            hit.setOnClickListener(v -> {
                controlsVisible = !controlsVisible;
                lastTouch = SystemClock.uptimeMillis();
                updateMovieChrome();
            });

            FrameLayout overlay = new FrameLayout(activity);
            chrome = overlay;
            scene.addView(overlay, frame(-1, -1, Gravity.CENTER));
            FrameLayout top = new FrameLayout(activity);
            FrameLayout.LayoutParams topSlot = frame(-1, dp(54), Gravity.TOP);
            // Keep Android's 48 dp hit targets centered on the 40 pt M buttons of the iOS top bar.
            int hitOutset = dp(4);
            topSlot.topMargin = dp(16) - hitOutset;
            overlay.addView(top, topSlot);
            top.addView(icon("iconCross", "Закрыть", 48, 20, true, this::dismissPlayer),
                    frame(dp(48), dp(48), Gravity.START));
            LinearLayout captions = column();
            TextView title = line(item.title, 18, Color.WHITE, true);
            title.setGravity(Gravity.CENTER);
            captions.addView(title);
            TextView subtitle = line(OpenMedia.videoCaption(item), 15, MUTED, false);
            subtitle.setGravity(Gravity.CENTER);
            captions.addView(subtitle);
            FrameLayout.LayoutParams captionSlot = frame(dp(375), -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            captionSlot.topMargin = hitOutset + dp(2);
            top.addView(captions, captionSlot);
            LinearLayout topActions = row();
            topActions.addView(icon("iconPip", "Картинка в картинке", 48, 20, true, this::touch));
            topActions.addView(icon("iconCast", "Транслировать на экран", 48, 20, true, MediaController.this::showDevices));
            ImageButton moreVideo = more(48);
            int glyphInset = dp(14);
            moreVideo.setPadding(glyphInset, glyphInset, glyphInset, glyphInset);
            topActions.addView(moreVideo);
            top.addView(topActions, frame(-2, -2, Gravity.END));

            LinearLayout transport = row();
            transport.addView(icon("iconRewind10", "Назад на 10 секунд", 52, 24, true,
                    () -> { seek(positionMs() - 10_000); touch(); }));
            toggle = icon("iconPlay", "Играть", 52, 24, true, () -> { MediaController.this.toggle(); touch(); });
            LinearLayout.LayoutParams middleSlot = new LinearLayout.LayoutParams(dp(52), dp(52));
            middleSlot.setMargins(dp(16), 0, dp(16), 0);
            transport.addView(toggle, middleSlot);
            transport.addView(icon("iconForward10", "Вперёд на 10 секунд", 52, 24, true,
                    () -> { seek(positionMs() + 10_000); touch(); }));
            overlay.addView(transport, frame(-2, -2, Gravity.CENTER));

            state = line("", 13, Color.WHITE, true);
            FrameLayout.LayoutParams stateSlot = frame(-2, -2, Gravity.CENTER_HORIZONTAL | Gravity.TOP);
            stateSlot.topMargin = dp(65);
            overlay.addView(state, stateSlot);

            LinearLayout bottom = column();
            FrameLayout.LayoutParams bottomSlot = frame(-1, -2, Gravity.BOTTOM);
            bottomSlot.bottomMargin = dp(16);
            overlay.addView(bottom, bottomSlot);
            LinearLayout labels = row();
            elapsed = line("0:00", 15, Color.WHITE, true);
            remaining = line("0:00", 15, Color.WHITE, true);
            remaining.setGravity(Gravity.END);
            labels.addView(elapsed, new LinearLayout.LayoutParams(0, -2, 1));
            labels.addView(remaining, new LinearLayout.LayoutParams(0, -2, 1));
            bottom.addView(labels);
            bottom.addView(timeline(16), new LinearLayout.LayoutParams(-1, dp(44)));
            LinearLayout actions = row();
            TextView series = pill("iconEpisodes", "Серии", this::showEpisodes);
            TextView subtitles = pill("iconSubtitles", "Аудио и субтитры", this::showTracks);
            actions.addView(series);
            actions.addView(subtitles);
            actions.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1));
            actions.addView(icon("iconAspect", "Вписать кадр", 48, 22, true, () -> {
                crop = !crop;
                fitVideo(videoWidth, videoHeight);
                touch();
            }));
            actions.addView(icon("iconRotate", "Повернуть экран", 48, 22, true, () -> {
                rotate = !rotate;
                viewport.requestLayout();
                touch();
            }));
            actions.addView(icon("iconNext", "Дальше", 48, 22, true, () -> { loadNext(false); touch(); }));
            bottom.addView(actions);
            scene.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                int width = r - l;
                boolean wide = width >= dp(620);
                int lead = dp(wide ? 78 : 16);
                int trail = dp(wide ? 48 : 16);
                for (View bar : new View[]{top, bottom}) {
                    FrameLayout.LayoutParams slot = (FrameLayout.LayoutParams) bar.getLayoutParams();
                    int outset = bar == top ? hitOutset : 0;
                    if (slot.leftMargin != lead - outset || slot.rightMargin != trail - outset) {
                        slot.leftMargin = lead - outset;
                        slot.rightMargin = trail - outset;
                        bar.setLayoutParams(slot);
                    }
                }
                int captionWidth = Math.max(dp(54), Math.min(dp(375), width - lead - trail - dp(298)));
                if (captionSlot.width != captionWidth) {
                    captionSlot.width = captionWidth;
                    captions.setLayoutParams(captionSlot);
                }
                series.setVisibility(wide ? View.VISIBLE : View.GONE);
                subtitles.setVisibility(width >= dp(380) ? View.VISIBLE : View.GONE);
            });
        }

        private void bindVideoSurface() {
            TextureView attached = new TextureView(activity);
            attached.setId(R.id.video_player_surface);
            texture = attached;
            videoFrame.addView(attached, frame(-1, -1, Gravity.CENTER));
            videoFrame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (r - l != or - ol || b - t != ob - ot) fitVideo(videoWidth, videoHeight);
            });
            attached.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                private Surface attachedSurface;

                @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
                    if (sheet != PlayerDialog.this || attached != PlayerDialog.this.texture) return;
                    attachedSurface = new Surface(texture);
                    videoSurface = attachedSurface;
                    surface = attachedSurface;
                    if (player != null) player.setSurface(surface);
                    if (ready) {
                        fitVideo(player.getVideoWidth(), player.getVideoHeight());
                        if (wantsPlayback) start();
                    }
                }

                @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {}
                @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
                    releaseSurface(attachedSurface);
                    return true;
                }
                @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {}
            });
        }

        void fitVideo(int width, int height) {
            videoWidth = width;
            videoHeight = height;
            if (texture == null || width <= 0 || height <= 0) return;
            int boxWidth = videoFrame.getWidth();
            int boxHeight = videoFrame.getHeight();
            if (boxWidth <= 0 || boxHeight <= 0) return;
            float x = (float) boxWidth / width;
            float y = (float) boxHeight / height;
            float scale = crop ? Math.max(x, y) : Math.min(x, y);
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) texture.getLayoutParams();
            int nextWidth = Math.round(width * scale);
            int nextHeight = Math.round(height * scale);
            if (nextWidth != params.width || nextHeight != params.height) {
                params.width = nextWidth;
                params.height = nextHeight;
                texture.setLayoutParams(params);
            }
        }

        private void addQueue(LinearLayout body) {
            LinearLayout bar = row();
            TextView heading = line("Что дальше", 18, Color.WHITE, true);
            bar.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout list = displayedQueueRows = column();
            heading.setOnClickListener(v -> {
                queueExpanded = !queueExpanded;
                list.setVisibility(queueExpanded ? View.VISIBLE : View.GONE);
            });
            ImageButton looping = icon("iconRepeat", "Повтор", 48, 24, false, null);
            looping.setAlpha(repeat ? 1f : .55f);
            looping.setOnClickListener(v -> {
                repeat = !repeat;
                looping.setAlpha(repeat ? 1f : .55f);
            });
            bar.addView(looping);
            if (queue.size() > 1) {
                ImageButton shuffling = icon("iconShuffle", "Перемешать", 48, 24, false, null);
                shuffling.setAlpha(shuffled ? 1f : .55f);
                shuffling.setOnClickListener(v -> {
                    shuffled = !shuffled;
                    shuffling.setAlpha(shuffled ? 1f : .55f);
                });
                bar.addView(shuffling);
            }
            body.addView(bar, inset(16, 8, 16, 0));
            list.setVisibility(queueExpanded ? View.VISIBLE : View.GONE);
            body.addView(list, inset(16, 0, 16, 0));
        }

        private View queueRow(int target) {
            Catalog.Item entry = queue.get(target);
            LinearLayout queued = row();
            queued.setMinimumHeight(dp(64));
            queued.addView(art(entry, "mockPlayerCover", 6), new LinearLayout.LayoutParams(dp(48), dp(48)));
            LinearLayout labels = column();
            labels.setPadding(dp(12), 0, 0, 0);
            labels.addView(line(entry.title, 15, Color.WHITE, true));
            labels.addView(line(entry.subtitle, 15, MUTED, false));
            queued.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            queued.setOnClickListener(v -> load(target, true));
            return queued;
        }

        private SeekBar timeline(int visibleHeight) {
            slider = PlayerTimeline.create(activity, "Позиция воспроизведения", visibleHeight);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int position, boolean user) {
                    if (!user) return;
                    updateTimer(position);
                    if (!scrubbing || isVideo(item)) seek(position);
                }
                @Override public void onStartTrackingTouch(SeekBar bar) {
                    scrubbing = true;
                    resumeAfterScrub = isVideo(item) && isPlaying();
                    if (resumeAfterScrub) pause();
                    touch();
                }

                @Override public void onStopTrackingTouch(SeekBar bar) {
                    scrubbing = false;
                    seek(bar.getProgress());
                    if (resumeAfterScrub && bar.getProgress() < durationMs()) start();
                    resumeAfterScrub = false;
                    touch();
                }
            });
            return slider;
        }

        void refresh() {
            if (toggle == null || slider == null || elapsed == null) return;
            boolean playing = isPlaying();
            String label = wantsPlayback ? (pending ? "Отмена" : "Пауза") : "Играть";
            toggle.setContentDescription(label);
            String glyph = wantsPlayback ? "iconPause" : "iconPlay";
            if (!glyph.equals(playbackGlyph)) {
                setIcon(toggle, glyph);
                playbackGlyph = glyph;
            }
            state.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
            if (!status.contentEquals(state.getText())) state.setText(status);
            int duration = durationMs();
            slider.setEnabled(duration > 0);
            if (slider.getMax() != duration) slider.setMax(duration);
            if (!scrubbing) showPosition(ready || restoredPaused ? positionMs() : 0);
            if (isVideo(item)) {
                if (!playing) lastTouch = SystemClock.uptimeMillis();
                else if (!scrubbing && SystemClock.uptimeMillis() - lastTouch >= 4000) {
                    controlsVisible = false;
                    updateMovieChrome();
                }
            } else if (coverPaused == wantsPlayback) {
                coverPaused = !wantsPlayback;
                positionCovers(true);
            }
        }

        private void showPosition(int position) {
            slider.setProgress(position);
            updateTimer(position);
        }

        private void updateTimer(int position) {
            setText(elapsed, time(position));
            int duration = durationMs();
            setText(remaining, time(isVideo(item) ? duration : Math.max(0, duration - position)));
        }

        private void setText(TextView view, String label) {
            if (!label.contentEquals(view.getText())) view.setText(label);
        }

        private void updateSaved() {
            if (saved == null) return;
            boolean favorite = isSaved != null && isSaved.test(item);
            setIcon(saved, favorite ? "iconLiked" : "iconLove");
            saved.setContentDescription(favorite ? "Убрать из любимых" : "Нравится");
        }

        private void touch() {
            if (!isVideo(item)) return;
            lastTouch = SystemClock.uptimeMillis();
            controlsVisible = true;
            updateMovieChrome();
        }

        private void updateMovieChrome() {
            if (chrome != null) chrome.setVisibility(controlsVisible ? View.VISIBLE : View.INVISIBLE);
        }

        private void showEpisodes() {
            if (queue.size() <= 1) {
                Toast.makeText(activity, "Других серий нет", Toast.LENGTH_SHORT).show();
                touch();
                return;
            }
            String[] titles = new String[queue.size()];
            for (int i = 0; i < queue.size(); i++) titles[i] = queue.get(i).title;
            new AlertDialog.Builder(activity).setTitle("Серии")
                    .setItems(titles, (d, selected) -> load(selected, true)).show();
            touch();
        }

        private void showTracks() {
            if (!ready) return;
            MediaPlayer.TrackInfo[] tracks = player.getTrackInfo();
            List<Integer> supported = new ArrayList<>();
            List<String> titles = new ArrayList<>();
            for (int i = 0; i < tracks.length; i++) {
                int kind = tracks[i].getTrackType();
                if (kind != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO
                        && kind != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT
                        && kind != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE) continue;
                supported.add(i);
                titles.add((kind == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO ? "Аудио" : "Субтитры")
                        + " · " + tracks[i].getLanguage());
            }
            if (supported.isEmpty()) {
                Toast.makeText(activity, "Дополнительных дорожек нет", Toast.LENGTH_SHORT).show();
                touch();
                return;
            }
            new AlertDialog.Builder(activity).setTitle("Аудио и субтитры")
                    .setItems(titles.toArray(new String[0]), (d, selected) -> {
                        if (ready) player.selectTrack(supported.get(selected));
                    }).show();
            touch();
        }

        private ImageButton more(int size) {
            ImageButton button = icon("iconMore", "Ещё", size, 22, true, null);
            button.setOnClickListener(v -> {
                ((MainActivity) activity).showItemMenu(item, dialog.getWindow());
                touch();
            });
            return button;
        }

        private ImageView art(Catalog.Item entry, String fallback, int radius) {
            ImageView image = new ImageView(activity);
            int maxPixels = radius >= 18 && radius != 20
                    ? Math.min(dp(560), activity.getResources().getDisplayMetrics().widthPixels)
                    : dp(48);
            styleArtwork(image, entry, fallback, radius, maxPixels);
            return image;
        }

        private void styleArtwork(ImageView image, Catalog.Item entry, String fallback,
                                  int radius, int maxPixels) {
            Catalog.Item shown = (Catalog.Item) image.getTag(R.id.player_art_entry);
            if (shown != null && entry != null && shown.key().equals(entry.key()) && shown.image.equals(entry.image)) return;
            image.setTag(R.id.player_art_entry, entry);
            image.setTag(entry);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackground(rounded(0xff18141b, radius));
            image.setClipToOutline(radius > 0);
            String key = entry == null ? "" : IosAssets.artworkKey(entry);
            Drawable drawing = IosAssets.image(activity, key, maxPixels);
            image.setImageDrawable(drawing == null ? IosAssets.image(activity, fallback, maxPixels) : drawing);
            if (drawing == null && entry != null && artwork != null && entry.image.startsWith("https://")) {
                image.post(() -> {
                    if (image.isAttachedToWindow() && image.getTag() == entry) artwork.load(entry.image, image);
                });
            }
        }

        private ImageButton icon(String name, String label, int size, int glyph, boolean glass, Runnable action) {
            ImageButton button = new ImageButton(activity);
            button.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
            GradientDrawable circle = rounded(0x20ffffff, size);
            circle.setStroke(dp(.67f), 0x14ffffff);
            button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x55ffffff),
                    glass ? new InsetDrawable(circle, dp(size >= 52 ? 0 : 4)) : null, rounded(Color.WHITE, size)));
            button.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int padding = dp((size - glyph) / 2f);
            button.setPadding(padding, padding, padding, padding);
            setIcon(button, name);
            button.setContentDescription(label);
            if (action != null) button.setOnClickListener(v -> {
                button.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                action.run();
            });
            return button;
        }

        private void setIcon(ImageButton button, String name) {
            IosAssets.apply(button, name);
            button.setColorFilter(Color.WHITE);
        }

        private TextView pill(String glyph, String label, Runnable action) {
            TextView view = text(label, 14, Color.WHITE, true);
            view.setGravity(Gravity.CENTER);
            view.setPadding(dp(12), 0, dp(12), 0);
            view.setMinHeight(dp(48));
            Drawable icon = IosAssets.image(activity, glyph);
            if (icon != null) {
                icon.mutate().setTint(Color.WHITE);
                icon.setBounds(0, 0, dp(18), dp(18));
                view.setCompoundDrawablesRelative(icon, null, null, null);
                view.setCompoundDrawablePadding(dp(6));
            }
            view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x55ffffff),
                    new InsetDrawable(rounded(0x28ffffff, 48), dp(4)), rounded(Color.WHITE, 48)));
            view.setOnClickListener(v -> action.run());
            return view;
        }

        private TextView line(String value, int size, int color, boolean bold) {
            TextView view = text(value, size, color, bold);
            view.setSingleLine();
            view.setEllipsize(TextUtils.TruncateAt.END);
            return view;
        }

        private TextView text(String value, int size, int color, boolean bold) {
            TextView view = new TextView(activity);
            view.setText(value);
            view.setTextSize(size);
            view.setTextColor(color);
            view.setTypeface(IosAssets.text(activity, bold));
            view.setIncludeFontPadding(false);
            return view;
        }

        private GradientDrawable rounded(int color, int radius) {
            GradientDrawable background = new GradientDrawable();
            background.setCornerRadius(dp(radius));
            background.setColor(color);
            return background;
        }

        private LinearLayout row() {
            LinearLayout view = new LinearLayout(activity);
            view.setGravity(Gravity.CENTER_VERTICAL);
            return view;
        }

        private LinearLayout column() {
            LinearLayout view = new LinearLayout(activity);
            view.setOrientation(LinearLayout.VERTICAL);
            return view;
        }

        private FrameLayout.LayoutParams frame(int width, int height, int gravity) {
            return new FrameLayout.LayoutParams(width, height, gravity);
        }

        private LinearLayout.LayoutParams inset(int left, int top, int right, int bottom) {
            LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(-1, -2);
            slot.setMargins(dp(left), dp(top), dp(right), dp(bottom));
            return slot;
        }

        private void addTransport(LinearLayout row, ImageButton button) {
            row.addView(button, new LinearLayout.LayoutParams(0, dp(64), 1));
        }

        private final class LandscapeViewport extends FrameLayout {
            LandscapeViewport() {
                super(activity);
            }

            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = MeasureSpec.getSize(widthSpec);
                int height = MeasureSpec.getSize(heightSpec);
                boolean sideways = rotate && height > width;
                if (getChildCount() > 0) getChildAt(0).measure(
                        MeasureSpec.makeMeasureSpec(sideways ? height : width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(sideways ? width : height, MeasureSpec.EXACTLY));
                setMeasuredDimension(width, height);
            }

            @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                if (getChildCount() == 0) return;
                View child = getChildAt(0);
                int width = right - left;
                int height = bottom - top;
                int x = (width - child.getMeasuredWidth()) / 2;
                int y = (height - child.getMeasuredHeight()) / 2;
                child.layout(x, y, x + child.getMeasuredWidth(), y + child.getMeasuredHeight());
                child.setRotation(rotate && height > width ? 90f : 0f);
            }
        }
    }

    private void releaseSurface(Surface candidate) {
        if (candidate == null || surface != candidate) return;
        if (player != null) player.setSurface(null);
        surface = null;
        candidate.release();
    }
}
