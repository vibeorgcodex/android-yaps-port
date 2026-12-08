package org.vibeorg.yaps

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.DialogInterface
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Paint.FontMetrics
import android.graphics.SurfaceTexture
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioManager.OnAudioFocusChangeListener
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaPlayer.OnCompletionListener
import android.media.MediaPlayer.OnPreparedListener
import android.media.MediaPlayer.OnSeekCompleteListener
import android.media.MediaPlayer.OnVideoSizeChangedListener
import android.media.MediaPlayer.TrackInfo
import android.media.MediaRouter
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.TextureView
import android.view.TextureView.SurfaceTextureListener
import android.view.View
import android.view.View.MeasureSpec
import android.view.View.OnLayoutChangeListener
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.SeekBar.OnSeekBarChangeListener
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.ArrayList
import java.util.Collections
import java.util.HashSet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal class MediaController(
    private val activity: Activity,
    private val catalog: Catalog,
    private val listener: Runnable?,
) {
    private val positions: SharedPreferences
    private val handler = android.os.Handler(Looper.getMainLooper())
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val audioManager: AudioManager?
    private val attributes: AudioAttributes? =
        AudioAttributes
            .Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    private val focusRequest: AudioFocusRequest?
    private val queue: MutableList<Catalog.Item> =
        ArrayList<Catalog.Item>()

    private var player: MediaPlayer? = null
    private var item: Catalog.Item? = null
    private var resolve: java.util.concurrent.Future<*>? = null
    private var index = -1
    private var generation = 0
    private var lastPersisted = 0
    private var pending = false
    private var ready = false
    private var wantsPlayback = false
    private var hasFocus = false
    private var resumeAfterFocus = false
    private var repeat = false
    private var shuffled = false
    private var closed = false
    private var reportedPlaying = false
    private var retriedPreview = false
    private var restoredPaused = false
    var isQueueStep: Boolean = false
        private set
    private var stationQueue = false
    private var status = ""
    private var sheet: PlayerDialog? = null
    private var audioBookSheet: Dialog? = null
    private var audiobookEdition: Catalog.Item? = null
    private var audiobookPrint: Catalog.Item? = null
    private var audiobookSelection: Catalog.Item? = null

    private var surface: android.view.Surface? = null
    private var artwork: Artwork? = null
    private var isSaved: java.util.function.Predicate<Catalog.Item?>? = null
    private var toggleSaved: java.util.function.Consumer<Catalog.Item?>? = null

    private val becomingNoisy: BroadcastReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: android.content.Context?,
                intent: Intent,
            ) {
                if (AudioManager.ACTION_AUDIO_BECOMING_NOISY == intent.getAction()) pause()
            }
        }

    private val tick: Runnable =
        object : Runnable {
            override fun run() {
                if (closed) return
                val playing: Boolean = this@MediaController.isPlaying
                if (playing != reportedPlaying) {
                    reportedPlaying = playing
                    if (listener != null) listener.run()
                }
                if (sheet != null) sheet!!.refresh()
                if (playing) {
                    val position: Int = positionMs()
                    if (kotlin.math.abs(position - lastPersisted) >= MediaController.CHECKPOINT_MS) {
                        persistPosition(
                            position,
                        )
                    }
                }
                val starting: Boolean =
                    ready && wantsPlayback && !resumeAfterFocus && (!MediaController.isVideo(item) || surface != null)
                if (playing || starting) handler.postDelayed(this, 300)
            }
        }

    init {
        positions =
            if (activity is MainActivity) {
                activity.sessionPreferences("media_positions")
            } else {
                activity.getSharedPreferences("media_positions", android.content.Context.MODE_PRIVATE)
            }
        audioManager = activity.getSystemService<AudioManager?>(AudioManager::class.java)
        focusRequest =
            AudioFocusRequest
                .Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes!!)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(
                    OnAudioFocusChangeListener { change: Int -> this.onAudioFocus(change) },
                    handler,
                ).build()
        activity.setVolumeControlStream(AudioManager.STREAM_MUSIC)
        val filter: IntentFilter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) {
            activity.registerReceiver(becomingNoisy, filter, android.content.Context.RECEIVER_NOT_EXPORTED)
        } else {
            activity.registerReceiver(becomingNoisy, filter)
        }
    }

    fun setPresentation(
        artwork: Artwork?,
        isSaved: java.util.function.Predicate<Catalog.Item?>?,
        toggleSaved: java.util.function.Consumer<Catalog.Item?>?,
    ) {
        this.artwork = artwork
        this.isSaved = isSaved
        this.toggleSaved = toggleSaved
    }

    fun current(): Catalog.Item? = item

    fun restorePaused(entry: Catalog.Item?) {
        if (entry == null || item != null || closed) return
        item = entry
        val music: Boolean = "track" == entry.type && positions.contains("music_queue")
        val book: Boolean = "audiobook" == entry.type
        if (book) {
            audiobookEdition = storedItem("book_edition", entry)
            audiobookPrint = storedItem("book_print", BookVersions.printEdition(catalog, audiobookEdition ?: entry))
            audiobookSelection = storedItem("book_selection", audiobookEdition)
        }
        try {
            val stored: JSONArray =
                JSONArray(
                    positions.getString(
                        if (music) {
                            "music_queue"
                        } else if (book) {
                            "book_queue"
                        } else {
                            "queue"
                        },
                        "[]",
                    ),
                )
            for (i: Int in 0..<stored.length()) {
                val member: Catalog.Item = Catalog.Item.fromJson(stored.getJSONObject(i))
                if (member.key() == entry.key()) index = i
                queue.add(member)
            }
        } catch (ignored: JSONException) {
            index = -1
        }
        stationQueue =
            !book && index >= 0 && positions.getBoolean(if (music) "music_station" else "station_queue", false)
        if (index < 0) {
            queue.clear()
            queue.add(entry)
            index = 0
        }
        lastPersisted = positions.getInt(positionKey(), 0)
        restoredPaused = true
        notifyChanged()
    }

    private fun storedItem(
        key: String?,
        fallback: Catalog.Item?,
    ): Catalog.Item? {
        try {
            return Catalog.Item.fromJson(JSONObject(positions.getString(key, "")))
        } catch (ignored: JSONException) {
            return fallback
        }
    }

    fun restoreMini(display: Catalog.Item) {
        returnToMusic(if ("audiobook" == display.type) storedItem("book_decoder", display) else display)
    }

    fun returnToMusic(track: Catalog.Item?) {
        if (track == null || closed || MediaController.sameItem(item, track)) return
        generation++
        if (resolve != null) resolve!!.cancel(true)
        persistReadyPosition()
        releasePlayer()
        wantsPlayback = false
        status = ""
        item = null
        index = -1
        queue.clear()
        restorePaused(track)
    }

    val isPlaying: Boolean
        get() = ready && player != null && player!!.isPlaying

    fun positionMs(): Int = if (ready && player != null) player!!.getCurrentPosition() else lastPersisted

    fun durationMs(): Int {
        if (restoredPaused) return positions.getInt("duration:" + positionKey(), 0)
        return if (ready && player != null) kotlin.math.max(0, player!!.getDuration()) else 0
    }

    fun play(entry: Catalog.Item?) {
        if (entry == null || closed) return
        this.isQueueStep = false
        if (MediaController.sameItem(entry, item) && ready) {
            start()
            return
        }
        playQueue(mutableListOf<Catalog.Item>(entry), 0)
    }

    fun playQueue(
        entries: MutableList<Catalog.Item>,
        startIndex: Int,
    ) {
        startQueue(entries, startIndex, false)
    }

    fun matchesQueue(
        entries: MutableList<Catalog.Item>,
        selected: Int,
    ): Boolean {
        if (selected != index || entries.size != queue.size) return false
        for (i: Int in entries.indices) {
            if (!MediaController.sameItem(entries.get(i), queue.get(i))) return false
        }
        return true
    }

    private fun startQueue(
        entries: MutableList<Catalog.Item>,
        startIndex: Int,
        station: Boolean,
    ) {
        if (closed || startIndex < 0 || startIndex >= entries.size) return
        this.isQueueStep = false
        stationQueue = station
        queue.clear()
        queue.addAll(entries)
        storeQueue()
        load(startIndex, true)
    }

    private fun storeQueue() {
        val saved: JSONArray = JSONArray()
        if (queue.size > 1) {
            for (member: Catalog.Item in queue) saved.put(member.toJson())
        }
        val serialized: String = saved.toString()
        val edit: SharedPreferences.Editor =
            positions.edit().putString("queue", serialized).putBoolean("station_queue", stationQueue)
        if (!queue.isEmpty() && "audiobook" == queue.get(0).type) edit.putString("book_queue", serialized)
        if (!queue.isEmpty() && "track" == queue.get(0).type) {
            edit.putString("music_queue", serialized).putBoolean("music_station", stationQueue)
        }
        edit.apply()
    }

    fun audiobookEdition(): Catalog.Item = (if (audiobookEdition == null) item else audiobookEdition)!!

    fun audiobookPrint(): Catalog.Item =
        (if (audiobookPrint == null) BookVersions.printEdition(catalog, checkNotNull(item)) else audiobookPrint)!!

    fun audiobookSelection(): Catalog.Item? = if (audiobookSelection == null) audiobookEdition() else audiobookSelection

    fun playBookQueue(
        chapters: MutableList<Catalog.Item>,
        display: Catalog.Item,
        print: Catalog.Item,
        selected: Catalog.Item,
    ) {
        if (closed || chapters.isEmpty()) return
        audiobookEdition = display
        audiobookPrint = print
        audiobookSelection = selected
        positions
            .edit()
            .putString("book_selection", selected.toJson().toString())
            .putString("book_edition", display.toJson().toString())
            .putString("book_print", print.toJson().toString())
            .apply()
        if (!matchesQueue(chapters, index)) {
            val chapter: Int =
                kotlin.math.min(chapters.size - 1, positions.getInt("book_index:" + display.key(), 0))
            playQueue(chapters, kotlin.math.max(0, chapter))
        } else if (!this@MediaController.isPlaying && !wantsPlayback) {
            toggle()
        }
    }

    fun audiobookChapters(): MutableList<Catalog.Item> {
        if (item == null || !("audiobook" == item!!.type)) return mutableListOf<Catalog.Item>()
        val chapters: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (chapter: Catalog.Item in queue) if ("audiobook" == chapter.type) chapters.add(chapter)
        return chapters
    }

    fun selectAudiobookChapter(chapter: Catalog.Item?) {
        if (closed || item == null || !("audiobook" == item!!.type)) return
        for (i: Int in queue.indices) {
            if (MediaController.sameItem(chapter, queue.get(i))) {
                if (i == index) {
                    seek(0)
                } else {
                    load(i, wantsPlayback)
                }
                return
            }
        }
    }

    fun neighborTrack(direction: Int): Catalog.Item? {
        if (closed || item == null || !("track" == item!!.type) || kotlin.math.abs(direction) != 1) return null
        if (queue.size > 1) return queue.get(java.lang.Math.floorMod(index + direction, queue.size))
        return if (WaveTracks.contains(item)) WaveTracks.neighbor(item!!, direction) else null
    }

    fun stepTrack(direction: Int): Boolean {
        val next: Catalog.Item? = neighborTrack(direction)
        if (next == null) return false
        val target: Int = java.lang.Math.floorMod(index + direction, queue.size)
        if (queue.size == 1) {
            queue.set(0, next)
            storeQueue()
        }
        this.isQueueStep = true
        changeTrack(target, wantsPlayback)
        return true
    }

    fun enqueueNext(entry: Catalog.Item?) {
        if (entry != null) enqueueNext(mutableListOf<Catalog.Item>(entry))
    }

    fun enqueueNext(entries: MutableList<Catalog.Item>) {
        if (closed) return
        val tracks: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        for (entry: Catalog.Item? in entries) {
            if (entry != null && "track" == entry.type) {
                tracks.add(
                    entry,
                )
            }
        }
        if (tracks.isEmpty()) return
        if (item == null || !("track" == item!!.type)) {
            playQueue(tracks, 0)
            return
        }
        queue.addAll(index + 1, tracks)
        storeQueue()
        if (sheet != null) sheet!!.queueChanged()
    }

    fun playStationQueue(tracks: MutableList<Catalog.Item>) {
        startQueue(tracks, 0, true)
    }

    fun addStationPreviews(tracks: MutableList<Catalog.Item>) {
        if (!stationQueue || tracks.isEmpty()) return
        val seen: HashSet<String?> = HashSet<String?>()
        for (entry: Catalog.Item in queue) seen.add(entry.key())
        var insert: Int = index + 1
        for (track: Catalog.Item in tracks) {
            if ("track" == track.type && !track.media.isEmpty() && seen.add(track.key())) {
                queue.add(insert++, track)
            }
        }
        storeQueue()
        if (sheet != null && insert > index + 1 && !sheet!!.scrubbing) sheet!!.queueChanged()
    }

    fun dismissPlayer() {
        if (audioBookSheet != null) audioBookSheet!!.dismiss()
        audioBookSheet = null
        if (sheet != null) sheet!!.dialog.dismiss()
    }

    private fun changeTrack(
        target: Int,
        autoplay: Boolean,
    ) {
        positions.edit().remove(queue.get(target).key()).apply()
        if (autoplay) {
            load(target, true)
        } else {
            persistReadyPosition()
            releasePlayer()
            generation++
            if (resolve != null) resolve!!.cancel(true)
            index = target
            item = queue.get(index)
            lastPersisted = 0
            restoredPaused = true
            status = ""
            if (sheet != null) sheet!!.itemChanged()
            notifyChanged()
        }
    }

    fun refreshVolume() {
        if (player == null || !ready || MediaController.isVideo(item)) return
        var volume: Float =
            if (activity is MainActivity) {
                DeveloperMenuView.settings(activity).getInt("musicVolume", 50) / 100f
            } else {
                .5f
            }
        volume = kotlin.math.max(0f, kotlin.math.min(1f, volume))
        player!!.setVolume(volume, volume)
    }

    private fun load(
        target: Int,
        autoplay: Boolean,
    ) {
        persistReadyPosition()
        releasePlayer()
        if (resolve != null) resolve!!.cancel(true)
        index = target
        item = queue.get(index)
        restoredPaused = false
        lastPersisted = positions.getInt(positionKey(), 0)
        retriedPreview = false
        pending = true
        wantsPlayback = autoplay
        status = "Загрузка…"
        val ticket: Int = ++generation
        val entry: Catalog.Item? = item
        if ("audiobook" == item!!.type && audiobookEdition != null) {
            positions
                .edit()
                .putInt("book_index:" + audiobookEdition!!.key(), index)
                .putString("book_decoder", item!!.toJson().toString())
                .apply()
        }
        if (audioBookSheet != null && !("audiobook" == entry!!.type)) audioBookSheet!!.dismiss()
        if (sheet != null) {
            if ("audiobook" == entry!!.type) {
                sheet!!.dialog.dismiss()
            } else {
                sheet!!.itemChanged()
            }
        }
        notifyChanged()
        scheduleTimeout(ticket)
        if (MediaController.isVideo(entry) || !entry!!.media.isEmpty()) {
            prepare(
                ticket,
                if (MediaController.isVideo(entry)) OpenMedia.videoSource(entry!!) else entry!!.media,
            )
            return
        }
        if (entry.type == "audiobook") {
            unavailable("Для этого материала нет доступного фрагмента")
            return
        }
        resolvePreview(ticket, entry)
    }

    private fun resolvePreview(
        ticket: Int,
        entry: Catalog.Item,
    ) {
        resolve =
            executor.submit(
                Runnable {
                    var result: String?
                    try {
                        result = catalog.preview(entry)
                    } catch (e: java.lang.Exception) {
                        result = null
                    }
                    val source: String? = result
                    handler.post(Runnable { prepare(ticket, source) })
                },
            )
    }

    private fun prepare(
        ticket: Int,
        source: String?,
    ) {
        if (closed || ticket != generation || !pending) return
        if (source == null || source.trim { it <= ' ' }.isEmpty()) {
            if (resumeLocalStation()) return
            unavailable("Не удалось найти звуковое превью")
            return
        }
        if ((stationQueue || WaveTracks.contains(item) || "audiobook" == item!!.type) && source.startsWith("https:")) {
            // MediaPlayer.setDataSource(https) may block the UI before prepareAsync. These endpoints
            // supply previews: fetch one bounded file off-thread, so cancellation and local fallback stay responsive.
            resolve =
                executor.submit(
                    Runnable {
                        val output: ByteArrayOutputStream = ByteArrayOutputStream()
                        try {
                            Library.copyRemotePreview(source, output, 8L * 1024 * 1024, 1800, 1800)
                            val bytes: ByteArray = output.toByteArray()
                            handler.post(Runnable { prepareDecoder(ticket, source, bytes) })
                        } catch (error: IOException) {
                            handler.post(
                                Runnable {
                                    if (ticket == generation && pending && !resumeLocalStation()) unavailable("Не удалось открыть фрагмент")
                                },
                            )
                        }
                    },
                )
        } else {
            prepareDecoder(ticket, source, null)
        }
    }

    private fun prepareDecoder(
        ticket: Int,
        source: String,
        bytes: ByteArray?,
    ) {
        if (closed || ticket != generation || !pending) return
        val candidate: MediaPlayer = MediaPlayer()
        player = candidate
        try {
            candidate.setAudioAttributes(attributes)
            if (surface != null && MediaController.isVideo(item)) {
                candidate.setSurface(
                    surface,
                )
            }
            if (bytes == null) {
                setSource(candidate, source)
            } else {
                candidate.setDataSource(
                    object : MediaDataSource() {
                        override fun getSize(): Long = bytes.size.toLong()

                        override fun readAt(
                            position: Long,
                            target: ByteArray,
                            offset: Int,
                            size: Int,
                        ): Int {
                            if (size == 0) return 0
                            if (position < 0 || position >= bytes.size) return -1
                            val count: Int = kotlin.math.min(size, bytes.size - position.toInt())
                            java.lang.System.arraycopy(bytes, position.toInt(), target, offset, count)
                            return count
                        }

                        override fun close() {}
                    },
                )
            }
            candidate.setOnPreparedListener(
                OnPreparedListener { p: MediaPlayer? ->
                    if (!isCurrent(p, ticket)) return@OnPreparedListener
                    pending = false
                    ready = true
                    refreshVolume()
                    status = ""
                    val encodedMs: Int = durationMs()
                    positions.edit().putInt("duration:" + positionKey(), encodedMs).apply()
                    val startAt: Int =
                        if (MediaController.isVideo(item) && !positions.contains(positionKey())) {
                            OpenMedia.initialVideoPosition(item!!, encodedMs)
                        } else {
                            lastPersisted
                        }
                    if (startAt > 0 && startAt < encodedMs) seek(startAt)
                    if (wantsPlayback) {
                        start()
                    } else {
                        notifyChanged()
                    }
                },
            )
            candidate.setOnVideoSizeChangedListener(
                OnVideoSizeChangedListener { p: MediaPlayer?, width: Int, height: Int ->
                    if (isCurrent(p, ticket) && sheet != null) sheet!!.fitVideo(width, height)
                },
            )
            candidate.setOnCompletionListener(
                OnCompletionListener { p: MediaPlayer? ->
                    if (isCurrent(p, ticket)) completed()
                },
            )
            candidate.setOnSeekCompleteListener(
                OnSeekCompleteListener { p: MediaPlayer? ->
                    if (isCurrent(p, ticket) && sheet != null) sheet!!.refresh()
                },
            )
            candidate.setOnErrorListener(
                MediaPlayer.OnErrorListener { p: MediaPlayer?, what: Int, extra: Int ->
                    if (isCurrent(p, ticket)) onPlaybackError(source)
                    true
                },
            )
            candidate.prepareAsync()
        } catch (e: IOException) {
            if (!resumeLocalStation()) unavailable("Не удалось открыть фрагмент")
        } catch (e: java.lang.RuntimeException) {
            if (!resumeLocalStation()) unavailable("Не удалось открыть фрагмент")
        }
    }

    private fun resumeLocalStation(): Boolean {
        if ((!stationQueue && !WaveTracks.contains(item)) || item!!.media.startsWith("file:") ||
            item!!.media.startsWith("asset:")
        ) {
            return false
        }
        if (!stationQueue) {
            if (!wantsPlayback) return false
            val sources: MutableList<Catalog.Item> =
                ArrayList<Catalog.Item>()
            for (entry: Catalog.Item in catalog.local()) {
                if ("track" == entry.type && entry.media.startsWith("asset:///media/open/")) sources.add(entry)
            }
            if (sources.isEmpty()) return false
            playStationQueue(sources)
            return true
        }
        for (offset: Int in 1..<queue.size) {
            val next: Int = (index + offset) % queue.size
            val source: String = queue.get(next).media
            if (source.startsWith("asset:") || source.startsWith("file:")) {
                changeTrack(next, wantsPlayback)
                return true
            }
        }
        return false
    }

    private fun onPlaybackError(source: String) {
        if (resumeLocalStation()) return
        if (retriedPreview || !source.startsWith("https://") || !(item!!.type == "track")) {
            unavailable("Не удалось воспроизвести фрагмент")
            return
        }
        retriedPreview = true
        releasePlayer()
        pending = true
        status = "Обновление звукового превью…"
        val ticket: Int = ++generation
        notifyChanged()
        resolvePreview(ticket, item!!)
        scheduleTimeout(ticket)
    }

    private fun scheduleTimeout(ticket: Int) {
        handler.postDelayed(
            Runnable {
                if (ticket == generation && pending && !resumeLocalStation()) unavailable("Загрузка заняла слишком много времени")
            },
            (
                if ((stationQueue || WaveTracks.contains(item) || "audiobook" == item!!.type) && !item!!.media.startsWith("asset:") &&
                    !item!!.media.startsWith(
                        "file:",
                    )
                ) {
                    2000
                } else {
                    MediaController.PREPARE_TIMEOUT_MS
                }
            ).toLong(),
        )
    }

    private fun isCurrent(
        candidate: MediaPlayer?,
        ticket: Int,
    ): Boolean = !closed && candidate === player && ticket == generation

    @Throws(IOException::class)
    private fun setSource(
        candidate: MediaPlayer,
        source: String,
    ) {
        val uri: Uri = Uri.parse(source)
        val scheme: String? = uri.getScheme()
        if ("asset" == scheme && (
                source.startsWith("asset:///media/") ||
                    !PersonalCatalog
                        .path(source)
                        .isEmpty()
            )
        ) {
            val path: String = source.substring("asset:///".length)
            activity.getAssets().openFd(path).use { descriptor ->
                candidate.setDataSource(
                    descriptor.getFileDescriptor(),
                    descriptor.getStartOffset(),
                    descriptor.getLength(),
                )
            }
        } else if ("https" == scheme || "file" == scheme || "content" == scheme) {
            candidate.setDataSource(activity, uri)
        } else {
            throw IOException("Unsupported media scheme")
        }
    }

    fun toggle() {
        if (item == null || closed) return
        if (this@MediaController.isPlaying || wantsPlayback) {
            pause()
        } else if (ready) {
            start()
        } else if (pending) {
            wantsPlayback = true
            notifyChanged()
        } else {
            load(index, true)
        }
    }

    private fun start() {
        wantsPlayback = true
        if (!ready || player == null) return
        if (MediaController.isVideo(item) && surface == null) return
        if (!hasFocus) {
            hasFocus = audioManager != null &&
                audioManager.requestAudioFocus(focusRequest!!) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!hasFocus) {
                wantsPlayback = false
                status = "Звук сейчас используется другим приложением"
                notifyChanged()
                return
            }
        }
        status = ""
        if (durationMs() > 0 && positionMs() >= durationMs() - 150) seek(0)
        player!!.start()
        if ("audiobook" == item!!.type) applyAudiobookSpeed()
        notifyChanged()
    }

    fun pause() {
        wantsPlayback = false
        resumeAfterFocus = false
        if (this@MediaController.isPlaying) player!!.pause()
        persistReadyPosition()
        abandonFocus()
        notifyChanged()
    }

    private fun onAudioFocus(change: Int) {
        if (closed) return
        if (change == AudioManager.AUDIOFOCUS_GAIN) {
            if (resumeAfterFocus) {
                resumeAfterFocus = false
                start()
            }
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
        ) {
            resumeAfterFocus = wantsPlayback
            if (this@MediaController.isPlaying) player!!.pause()
            notifyChanged()
        } else if (change == AudioManager.AUDIOFOCUS_LOSS) {
            pause()
        }
    }

    fun audiobookSpeed(): Float = positions.getFloat("book_speed", 1f)

    fun setAudiobookSpeed(speed: Float) {
        if (!java.lang.Float.isFinite(speed) || speed < .5f || speed > 3f || speed == audiobookSpeed()) return
        positions.edit().putFloat("book_speed", speed).apply()
        // setPlaybackParams can start a paused Android MediaPlayer. Apply on the next
        // explicit start in that case, keeping a user's paused state intact.
        if (this@MediaController.isPlaying && "audiobook" == item!!.type) applyAudiobookSpeed()
    }

    private fun applyAudiobookSpeed() {
        if (player != null) {
            player!!.setPlaybackParams(
                player!!.getPlaybackParams().setPitch(1f).setSpeed(audiobookSpeed()),
            )
        }
    }

    fun showDevices() {
        if (!(activity is MainActivity) || MediaController.isVideo(item)) {
            openDeviceSettings(android.provider.Settings.ACTION_CAST_SETTINGS)
            return
        }
        val router: MediaRouter? = activity.getSystemService(Activity.MEDIA_ROUTER_SERVICE) as MediaRouter?
        val audio: Int = android.media.MediaRouter.ROUTE_TYPE_LIVE_AUDIO
        val choices: MutableList<ActionSheet.Entry?> =
            ArrayList<ActionSheet.Entry?>()
        if (router != null) {
            val selected: MediaRouter.RouteInfo? = router.getSelectedRoute(audio)
            for (i: Int in 0..<router.getRouteCount()) {
                val route: MediaRouter.RouteInfo = router.getRouteAt(i)
                if (!route.isEnabled() || (route.getSupportedTypes() and audio) == 0) continue
                choices.add(
                    ActionSheet.Entry(
                        if (route === selected) "iconDone" else "iconCastMusic",
                        route.getName(activity).toString(),
                        Runnable { router.selectRoute(audio, route) },
                    ),
                )
            }
        }
        val routes: ActionSheet = ActionSheet(activity)
        routes.group(*choices.toTypedArray<ActionSheet.Entry?>())
        routes.group(
            ActionSheet.Entry(
                "iconCastMusic",
                "Подключить Bluetooth-устройство",
                Runnable { openDeviceSettings(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS) },
            ),
        )
        val source: Window? =
            if (audioBookSheet != null && audioBookSheet!!.isShowing()) {
                audioBookSheet!!.getWindow()
            } else {
                if (sheet != null && sheet!!.dialog.isShowing()) {
                    sheet!!.dialog.getWindow()
                } else {
                    activity.getWindow()
                }
            }
        routes.show(source)
    }

    private fun openDeviceSettings(setting: String?) {
        try {
            activity.startActivity(Intent(setting))
        } catch (unavailable: ActivityNotFoundException) {
            Toast.makeText(activity, "Выбор устройства недоступен", Toast.LENGTH_SHORT).show()
        }
    }

    fun seek(millis: Int) {
        if (restoredPaused) {
            val target: Int = kotlin.math.max(0, kotlin.math.min(millis, durationMs()))
            persistPosition(target)
            if (sheet != null) sheet!!.showPosition(target)
            return
        }
        if (!ready || player == null) return
        val target: Int = kotlin.math.max(0, kotlin.math.min(millis, durationMs()))
        player!!.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST)
        persistPosition(target)
        if (sheet != null) sheet!!.showPosition(target)
    }

    private fun completed() {
        persistPosition(0)
        if (repeat && !("audiobook" == item!!.type)) {
            seek(0)
            start()
        } else if ("track" == item!!.type) {
            if (!stepTrack(1)) {
                seek(0)
                start()
            }
        } else if (index + 1 < queue.size) {
            loadNext(true)
        } else {
            wantsPlayback = false
            abandonFocus()
            notifyChanged()
        }
    }

    private fun loadNext(fromCompletion: Boolean) {
        if ("track" == item!!.type) {
            stepTrack(1)
            return
        }
        if (index + 1 >= queue.size) return
        val next: Int = index + 1
        if (shuffled && !("audiobook" == item!!.type) && queue.size - next > 1) {
            val other: Int =
                java.util.concurrent.ThreadLocalRandom
                    .current()
                    .nextInt(next, queue.size)
            Collections.swap(queue, next, other)
        }
        if (fromCompletion) {
            // The completed item should reopen from the beginning.
            ready = false
        }
        load(next, true)
    }

    private fun unavailable(message: String) {
        if (item != null && "audiobook" == item!!.type && !item!!.media.startsWith("asset:")) {
            val display: Catalog.Item = audiobookEdition()
            val print: Catalog.Item = audiobookPrint()
            val fallback: BookVersions.Audio =
                BookVersions.availableAudio(catalog, print, BookVersions.exampleRecording(catalog))
            if (!fallback.chapters.isEmpty()) {
                val resume: Boolean = wantsPlayback
                playBookQueue(
                    BookVersions.playbackChapters(fallback, display, print),
                    display,
                    print,
                    audiobookSelection()!!,
                )
                if (!resume) pause()
                return
            }
        }
        generation++
        if (resolve != null) resolve!!.cancel(true)
        releasePlayer()
        wantsPlayback = false
        status = message
        notifyChanged()
    }

    private fun releasePlayer() {
        pending = false
        ready = false
        resumeAfterFocus = false
        abandonFocus()
        if (player != null) {
            player!!.release()
            player = null
        }
    }

    private fun abandonFocus() {
        if (hasFocus) audioManager!!.abandonAudioFocusRequest(focusRequest!!)
        hasFocus = false
    }

    private fun positionKey(): String = item!!.type + ":" + item!!.id

    private fun persistReadyPosition() {
        if (!ready) return
        val currentPosition: Int = positionMs()
        persistPosition(if (currentPosition >= durationMs() - 150) 0 else currentPosition)
    }

    private fun persistPosition(millis: Int) {
        lastPersisted = millis
        if (item != null) positions.edit().putInt(positionKey(), millis).apply()
    }

    fun showPlayer(): Dialog? {
        if (item == null || closed || activity.isFinishing()) return null
        if ("audiobook" == item!!.type) {
            if (audioBookSheet == null || !audioBookSheet!!.isShowing()) {
                audioBookSheet =
                    AudioBookPlayer.show(activity, this)
            }
            return audioBookSheet
        }
        if (audioBookSheet != null) audioBookSheet!!.dismiss()
        if (sheet != null) return sheet!!.dialog
        val shown: PlayerDialog = PlayerDialog()
        sheet = shown
        shown.open()
        notifyChanged()
        return shown.dialog
    }

    private fun notifyChanged() {
        if (closed) return
        handler.removeCallbacks(tick)
        reportedPlaying = this@MediaController.isPlaying
        if (listener != null) listener.run()
        tick.run()
    }

    fun close() {
        if (closed) return
        closed = true
        generation++
        persistReadyPosition()
        dismissPlayer()
        releasePlayer()
        activity.unregisterReceiver(becomingNoisy)
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    private fun dp(value: Float): Int = java.lang.Math.round(value * activity.getResources().getDisplayMetrics().density)

    private inner class PlayerDialog {
        @JvmField val dialog: Dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        var viewport: FrameLayout? = null
        var chrome: View? = null

        @JvmField var state: TextView? = null
        var elapsed: TextView? = null
        var remaining: TextView? = null
        var toggle: ImageButton? = null

        @JvmField var saved: ImageButton? = null
        var slider: SeekBar? = null

        @JvmField var texture: TextureView? = null
        var videoFrame: FrameLayout? = null
        var coverStrip: TrackSwipeView? = null
        var committingPage: Int = 0
        var trackTitle: TextView? = null
        var trackArtist: TextView? = null
        var trackAlbum: TextView? = null
        var trackReply: WaveReplyView? = null
        var trackAvatar: ImageView? = null
        var trackQueue: LinearLayout? = null
        var displayedQueueRows: LinearLayout? = null
        val displayedQueue: MutableList<Catalog.Item> =
            ArrayList<Catalog.Item>()
        var displayedStart: Int = 0
        var musicHeaderShade: ChromeFade? = null
        var musicBackdrop: PlayerBackdrop? = null
        var coverOffset: Float = 0f

        @JvmField var cover: ImageView? = null
        var previousCover: ImageView? = null
        var nextCover: ImageView? = null
        var videoSurface: android.view.Surface? = null

        @JvmField var scrubbing: Boolean = false
        var resumeAfterScrub: Boolean = false
        var crop: Boolean = true
        var rotate: Boolean = true
        var queueExpanded: Boolean = true
        var controlsVisible: Boolean = true
        var coverPaused: Boolean = false
        var dismissing: Boolean = false
        var videoWidth: Int = 0
        var videoHeight: Int = 0
        var playbackGlyph: String = ""
        var lastTouch: Long = SystemClock.uptimeMillis()

        fun open() {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.getWindow()!!.setWindowAnimations(0)
            dialog.setOnDismissListener(
                DialogInterface.OnDismissListener { d: DialogInterface? ->
                    if (sheet != this) return@OnDismissListener
                    sheet = null
                    releaseSurface(videoSurface)
                    if (!closed && MediaController.isVideo(item)) {
                        pause()
                    } else {
                        notifyChanged()
                    }
                },
            )
            rebuild()
            dialog.show()
            dialog.getWindow()!!.setLayout(-1, -1)
            configureWindow()
            if (ValueAnimator.areAnimatorsEnabled()) {
                viewport!!.setTranslationY(
                    activity
                        .getResources()
                        .getDisplayMetrics()
                        .heightPixels
                        .toFloat(),
                )
                viewport!!
                    .animate()
                    .translationY(0f)
                    .setDuration(500)
                    .setInterpolator(PathInterpolator(.23f, 1f, .32f, 1f))
                    .start()
            }
        }

        fun dismissPlayer() {
            if (dismissing) return
            if (!ValueAnimator.areAnimatorsEnabled()) {
                dialog.dismiss()
                return
            }
            dismissing = true
            viewport!!
                .animate()
                .translationY(viewport!!.getHeight().toFloat())
                .setDuration(400)
                .setInterpolator(PathInterpolator(.4f, 0f, 1f, 1f))
                .withEndAction(Runnable { dialog.dismiss() })
                .start()
        }

        fun rebuild() {
            releaseSurface(videoSurface)
            videoSurface = null
            texture = null
            videoFrame = null
            coverStrip = null
            trackQueue = null
            displayedQueueRows = null
            displayedQueue.clear()
            coverOffset = 0f
            musicHeaderShade = null
            saved = null
            videoWidth = 0
            videoHeight = 0
            scrubbing = false
            playbackGlyph = ""
            val landscape: Boolean = MediaController.isVideo(item)
            viewport = if (landscape) LandscapeViewport() else FrameLayout(activity)
            viewport!!.setBackgroundColor(android.graphics.Color.BLACK)
            if (landscape) {
                buildMovie()
            } else {
                buildMusic()
            }
            dialog.setContentView(viewport!!)
            configureWindow()
            refresh()
        }

        fun configureWindow() {
            val landscape: Boolean = MediaController.isVideo(item)
            val window: Window = dialog.getWindow()!!
            window.setBackgroundDrawableResource(android.R.color.black)
            if (landscape) {
                window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            window.setStatusBarColor(android.graphics.Color.TRANSPARENT)
            window.setNavigationBarColor(android.graphics.Color.BLACK)
            if (Build.VERSION.SDK_INT >= 30) {
                window.setDecorFitsSystemWindows(false)
                val bars: WindowInsetsController? = window.getInsetsController()
                if (bars != null) {
                    bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE)
                    if (landscape) {
                        bars.hide(
                            android.view.WindowInsets.Type
                                .systemBars(),
                        )
                    } else {
                        bars.show(
                            android.view.WindowInsets.Type
                                .systemBars(),
                        )
                        bars.setSystemBarsAppearance(
                            0,
                            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                        )
                    }
                }
            } else {
                window.getDecorView().setSystemUiVisibility(
                    (
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or (
                                if (landscape) {
                                    (
                                        View.SYSTEM_UI_FLAG_FULLSCREEN
                                            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                    )
                                } else {
                                    0
                                }
                            )
                    ),
                )
            }
        }

        fun buildMusic() {
            if (musicBackdrop == null) musicBackdrop = PlayerBackdrop(activity, false)
            if (musicBackdrop!!.getParent() != null) (musicBackdrop!!.getParent() as ViewGroup).removeView(musicBackdrop)
            viewport!!.addView(musicBackdrop, frame(-1, -1, Gravity.TOP))
            val scroll: ScrollView = ScrollView(activity)
            scroll.setVerticalScrollBarEnabled(false)
            scroll.setFillViewport(true)
            viewport!!.addView(scroll, frame(-1, -1, Gravity.TOP))
            val body: LinearLayout = column()
            scroll.addView(body, FrameLayout.LayoutParams(-1, -2))
            body.setClipChildren(false)
            val minimumTop: Int =
                if (activity.getResources().getConfiguration().screenHeightDp >= 720) {
                    MediaController.MUSIC_TOP_INSET
                } else {
                    24
                }
            body.setPadding(0, dp((minimumTop + 56).toFloat()), 0, dp(56f))
            buildCovers(body)

            trackTitle = text(item!!.title, 28, android.graphics.Color.WHITE, true)
            val title: TextView = trackTitle!!
            title.setTypeface(IosAssets.display(activity, true))
            title.setSingleLine()
            title.setEllipsize(TextUtils.TruncateAt.MARQUEE)
            title.setMarqueeRepeatLimit(-1)
            title.setSelected(true)
            val titleSlot: LinearLayout.LayoutParams =
                inset(
                    MediaController.MUSIC_COVER_INSET,
                    24,
                    MediaController.MUSIC_COVER_INSET,
                    0,
                )
            titleSlot.height = kotlin.math.max(dp(28f), java.lang.Math.round(title.getTextSize()))
            // Center the natural YS line in the 28 dp display slot as iOS does, keeping descenders visible.
            val titleMetrics: FontMetrics = title.getPaint().getFontMetrics()
            val inkHeight: Int =
                kotlin.math.ceil((titleMetrics.descent - titleMetrics.ascent).toDouble()).toInt()
            val titleLine: FrameLayout = FrameLayout(activity)
            titleLine.setClipChildren(false)
            val inkSlot: FrameLayout.LayoutParams = frame(-1, inkHeight, Gravity.TOP)
            inkSlot.topMargin = (titleSlot.height - inkHeight) / 2
            titleLine.addView(title, inkSlot)
            body.addView(titleLine, titleSlot)
            val artist: LinearLayout = row()
            artist.setClipChildren(false)
            trackAvatar = art(item, "mockPlayerCover", 20)
            val avatar: ImageView = trackAvatar!!
            artist.addView(avatar, LinearLayout.LayoutParams(dp(40f), dp(40f)))
            val name: LinearLayout = column()
            trackArtist = line(item!!.subtitle, 15, android.graphics.Color.WHITE, false)
            name.addView(trackArtist)
            name.addView(line("2005", 15, MediaController.MUTED, false))
            val nameSlot: LinearLayout.LayoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            nameSlot.leftMargin = dp(8f)
            artist.addView(name, nameSlot)
            artist.addView(
                icon(
                    "iconRead",
                    "Текст песни",
                    46,
                    21,
                    true,
                    Runnable {
                        Toast.makeText(activity, "Текст песни недоступен", Toast.LENGTH_SHORT).show()
                    },
                ),
            )
            artist.addView(more(46))
            val artistSlot: LinearLayout.LayoutParams =
                inset(MediaController.MUSIC_COVER_INSET, 4, 21, 0)
            artistSlot.height = dp(40f)
            body.addView(artist, artistSlot)

            state = line("", 13, MediaController.MUTED, false)
            body.addView(state, inset(24, 4, 24, 0))
            val timeline: LinearLayout = row()
            elapsed = line("0:00", 13, MediaController.MUTED, false)
            remaining = line("0:00", 13, MediaController.MUTED, false)
            elapsed!!.setFontFeatureSettings("tnum")
            remaining!!.setFontFeatureSettings("tnum")
            elapsed!!.setMinWidth(dp(27f))
            remaining!!.setMinWidth(dp(27f))
            remaining!!.setGravity(Gravity.END)
            timeline.addView(elapsed, LinearLayout.LayoutParams(-2, -2))
            timeline.addView(timeline(6), LinearLayout.LayoutParams(0, dp(44f), 1f))
            timeline.addView(remaining, LinearLayout.LayoutParams(-2, -2))
            body.addView(timeline, inset(24, 11, 24, 0))

            val transport: LinearLayout = row()
            transport.setGravity(Gravity.CENTER)
            addTransport(
                transport,
                icon("iconDislike", "Не нравится", 64, 26, false, Runnable { loadNext(false) }),
            )
            val restart: ImageButton =
                icon(
                    "iconNext",
                    "Предыдущий трек",
                    64,
                    32,
                    false,
                    Runnable {
                        if (!coverStrip!!.advance(-1)) seek(0)
                    },
                )
            restart.setScaleX(-1f)
            addTransport(transport, restart)
            transport.addView(View(activity), LinearLayout.LayoutParams(dp(12f), 1))
            toggle = icon("iconPlay", "Играть", 64, 32, true, Runnable { this@MediaController.toggle() })
            addTransport(transport, toggle)
            transport.addView(View(activity), LinearLayout.LayoutParams(dp(12f), 1))
            addTransport(
                transport,
                icon("iconNext", "Дальше", 64, 32, false, Runnable { coverStrip!!.advance(1) }),
            )
            saved =
                icon(
                    "iconLove",
                    "Нравится",
                    64,
                    26,
                    false,
                    Runnable {
                        if (toggleSaved != null) toggleSaved!!.accept(item)
                        updateSaved()
                    },
                )
            addTransport(transport, saved)
            updateSaved()
            val transportSlot: LinearLayout.LayoutParams = LinearLayout.LayoutParams(dp(344f), dp(64f))
            transportSlot.gravity = Gravity.CENTER_HORIZONTAL
            transportSlot.topMargin = dp(14f)
            body.addView(transport, transportSlot)
            if (activity is MainActivity && activity.isPersonalMode) {
                trackReply = WaveReplyView(activity)
                trackReply!!.bind(item)
                body.addView(trackReply, inset(16, 16, 16, 0))
            }
            viewport!!.addOnLayoutChangeListener(
                OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int ->
                    val width: Int = kotlin.math.min(dp(344f), r - l - dp(24f))
                    if (width > 0 && transportSlot.width != width) {
                        transportSlot.width = width
                        transport.setLayoutParams(transportSlot)
                    }
                },
            )
            trackQueue = column()
            body.addView(trackQueue)
            updateQueueRows()

            musicHeaderShade = ChromeFade.header(checkNotNull(viewport), scroll, dp((minimumTop + 44).toFloat()))
            musicHeaderShade!!.setBackground(musicBackdrop!!.header())
            val header: FrameLayout = FrameLayout(activity)
            val collapseSlot: FrameLayout.LayoutParams = frame(dp(48f), dp(44f), Gravity.START)
            collapseSlot.leftMargin = dp(4f)
            header.addView(
                headerButton("iconChevronDown", "Свернуть", Runnable { this.dismissPlayer() }),
                collapseSlot,
            )
            val castSlot: FrameLayout.LayoutParams = frame(dp(48f), dp(44f), Gravity.END)
            castSlot.rightMargin = dp(4f)
            header.addView(
                headerButton(
                    "iconCastMusic",
                    "Слушать на другом устройстве",
                    Runnable { this@MediaController.showDevices() },
                ),
                castSlot,
            )
            val captions: LinearLayout = column()
            val now: TextView = line("Сейчас играет", 13, MediaController.MUTED, false)
            now.setGravity(Gravity.CENTER)
            trackAlbum =
                line("Альбом «" + item!!.title + "»", 15, MediaController.MUTED, true)
            val album: TextView = trackAlbum!!
            album.setGravity(Gravity.CENTER)
            val nowSlot: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, dp(16f))
            nowSlot.bottomMargin = dp(2f)
            captions.addView(now, nowSlot)
            captions.addView(album)
            val captionSlot: FrameLayout.LayoutParams = frame(-1, -2, Gravity.CENTER)
            captionSlot.leftMargin = dp(58f)
            captionSlot.rightMargin = dp(58f)
            header.addView(captions, captionSlot)
            val headerSlot: FrameLayout.LayoutParams = frame(-1, dp(44f), Gravity.TOP)
            headerSlot.topMargin = dp(minimumTop.toFloat())
            viewport!!.addView(header, headerSlot)
            viewport!!.setOnApplyWindowInsetsListener(
                View.OnApplyWindowInsetsListener { v: View?, insets: android.view.WindowInsets? ->
                    val top: Int = kotlin.math.max(dp(minimumTop.toFloat()), insets!!.getSystemWindowInsetTop())
                    val bottom: Int = insets.getSystemWindowInsetBottom()
                    headerSlot.topMargin = top
                    header.setLayoutParams(headerSlot)
                    musicHeaderShade!!.height(top + dp(44f))
                    body.setPadding(0, top + dp(56f), 0, bottom + dp(56f))
                    insets
                },
            )
        }

        fun headerButton(
            asset: String?,
            label: String?,
            action: Runnable?,
        ): ImageButton {
            val button: ImageButton = icon(asset, label, 48, 24, false, action)
            button.setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            return button
        }

        fun buildCovers(body: LinearLayout) {
            coverStrip =
                object : TrackSwipeView(activity) {
                    override fun pageWidth(): Float = kotlin.math.min(dp(560f), getWidth() - dp(48f)).toFloat()

                    override fun canStep(direction: Int): Boolean = neighborTrack(direction) != null

                    override fun drawOffset(pages: Float) {
                        coverOffset = pages
                        positionCovers(false)
                    }

                    override fun step(direction: Int) {
                        committingPage = direction
                        try {
                            stepTrack(direction)
                        } finally {
                            committingPage = 0
                        }
                    }
                }
            coverStrip!!.setContentDescription("Обложки треков")
            coverStrip!!.setClipChildren(true)
            previousCover = art(neighborTrack(-1), "mockPrevCover", 18)
            nextCover = art(neighborTrack(1), "mockPlayerCover", 18)
            previousCover!!.setVisibility(if (neighborTrack(-1) != null) View.VISIBLE else View.INVISIBLE)
            nextCover!!.setVisibility(if (neighborTrack(1) != null) View.VISIBLE else View.INVISIBLE)
            cover = art(item, "mockPlayerCover", 18)
            musicBackdrop!!.bind(cover, item!!.key())
            val border: GradientDrawable = rounded(android.graphics.Color.TRANSPARENT, 18)
            border.setStroke(dp(.67f), 0x15ffffff)
            cover!!.setForeground(border)
            coverStrip!!.addView(previousCover, frame(1, 1, Gravity.CENTER))
            coverStrip!!.addView(nextCover, frame(1, 1, Gravity.CENTER))
            coverStrip!!.addView(cover, frame(1, 1, Gravity.CENTER))
            coverPaused = !wantsPlayback
            body.addView(
                coverStrip,
                LinearLayout.LayoutParams(
                    -1,
                    kotlin.math.min(dp(560f), activity.getResources().getDisplayMetrics().widthPixels - dp(48f)),
                ),
            )
            coverStrip!!.addOnLayoutChangeListener(
                OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int ->
                    if (r - l <= 0 || (r - l == or - ol && b - t == ob - ot)) return@OnLayoutChangeListener
                    val side: Int = kotlin.math.min(dp(560f), r - l - dp(48f))
                    if (coverStrip!!.getLayoutParams().height != side) {
                        coverStrip!!.getLayoutParams().height = side
                        coverStrip!!.requestLayout()
                    }
                    for (image: ImageView in arrayOf<ImageView>(cover!!, previousCover!!, nextCover!!)) {
                        image.setLayoutParams(frame(side, side, Gravity.CENTER))
                    }
                    positionCovers(false)
                },
            )
        }

        fun itemChanged() {
            if (coverStrip == null || MediaController.isVideo(item)) {
                rebuild()
                return
            }
            // Reuse the bitmap already travelling under the finger; its loader also stays attached.
            if (committingPage != 0) {
                val oldCenter: ImageView? = cover
                cover = if (committingPage > 0) nextCover else previousCover
                if (committingPage > 0) {
                    nextCover = previousCover
                    previousCover = oldCenter
                } else {
                    previousCover = nextCover
                    nextCover = oldCenter
                }
                val border: Drawable? = oldCenter!!.getForeground()
                oldCenter.setForeground(null)
                cover!!.setForeground(border)
                coverOffset = 0f
            } else {
                coverStrip!!.cancelPaging()
            }
            styleArtwork(cover!!, item, "mockPlayerCover", 18, kotlin.math.max(dp(100f), coverStrip!!.getWidth()))
            musicBackdrop!!.bind(cover, item!!.key())
            trackTitle!!.setText(item!!.title)
            if (trackReply != null) trackReply!!.bind(item)
            trackArtist!!.setText(item!!.subtitle)
            trackAlbum!!.setText("Альбом «" + item!!.title + "»")
            styleArtwork(trackAvatar!!, item, "mockPlayerCover", 20, dp(48f))
            queueChanged()
            positionCovers(false)
            updateSaved()
            refresh()
        }

        fun queueChanged() {
            if (coverStrip == null) return
            refreshNeighbors()
            updateQueueRows()
        }

        fun updateQueueRows() {
            val from: Int = index + 1
            trackQueue!!.setVisibility(if (from < queue.size) View.VISIBLE else View.GONE)
            if (from >= queue.size && displayedQueueRows == null) return
            if (displayedQueueRows == null || !(displayedQueue == queue)) {
                trackQueue!!.removeAllViews()
                addQueue(trackQueue!!)
                displayedQueue.clear()
                displayedQueue.addAll(queue)
                displayedStart = queue.size
            }
            if (displayedQueueRows!!.getChildCount() == 0) {
                for (i: Int in from..<queue.size) displayedQueueRows!!.addView(queueRow(i))
            } else if (from > displayedStart) {
                displayedQueueRows!!.removeViews(0, from - displayedStart)
            } else {
                for (i: Int in displayedStart - 1 downTo from) displayedQueueRows!!.addView(queueRow(i), 0)
            }
            displayedStart = from
        }

        fun refreshNeighbors() {
            if (coverStrip == null) return
            for (direction: Int in intArrayOf(-1, 1)) {
                val neighbor: ImageView = (if (direction < 0) previousCover else nextCover)!!
                val entry: Catalog.Item? = neighborTrack(direction)
                neighbor.setVisibility(if (entry != null) View.VISIBLE else View.INVISIBLE)
                styleArtwork(neighbor, entry, "mockPlayerCover", 18, kotlin.math.max(dp(100f), coverStrip!!.getWidth()))
            }
        }

        fun positionCovers(animate: Boolean) {
            if (cover == null || coverStrip == null || coverStrip!!.getWidth() <= 0) return
            val side: Float = coverStrip!!.pageWidth()
            val centerScale: Float = if (coverPaused) 277f / 327f else 1f
            val neighborScale: Float = 263.15f / 327f
            val tilt: Double = java.lang.Math.toRadians(3.0)
            val rotatedBox: Float = side * neighborScale * (kotlin.math.cos(tilt) + kotlin.math.sin(tilt)).toFloat()
            val spread: Float = if (coverPaused) (side * centerScale + rotatedBox) / 2 + dp(12f) else side
            for (slot: Int in -1..1) {
                val image: ImageView =
                    (
                        if (slot == -1) {
                            previousCover
                        } else if (slot == 0) {
                            cover
                        } else {
                            nextCover
                        }
                    )!!
                val position: Float = coverOffset + slot
                val distance: Float = kotlin.math.min(1f, kotlin.math.abs(position))
                val scale: Float = centerScale + (neighborScale - centerScale) * distance
                (image.getBackground() as GradientDrawable).setCornerRadius(dp(18f / scale).toFloat())
                if (image.getForeground() is GradientDrawable) {
                    (image.getForeground() as GradientDrawable).setCornerRadius(
                        dp(18f / scale).toFloat(),
                    )
                }
                image.setRotation(kotlin.math.max(-1f, kotlin.math.min(1f, position)) * 3)
                image.setTranslationZ(dp(5f) * (1 - distance))
                moveCover(
                    image,
                    scale,
                    position * spread,
                    distance * side * 13.78f / 327f,
                    if (coverPaused) 1f else 1 - distance,
                    animate,
                )
            }
        }

        fun moveCover(
            image: ImageView,
            scale: Float,
            x: Float,
            y: Float,
            opacity: Float,
            animated: Boolean,
        ) {
            if (animated && ValueAnimator.areAnimatorsEnabled()) {
                image
                    .animate()
                    .scaleX(scale)
                    .scaleY(scale)
                    .translationX(x)
                    .translationY(y)
                    .alpha(opacity)
                    .setDuration(500)
                    .setInterpolator(PathInterpolator(.2f, .95f, .35f, 1.08f))
                    .start()
            } else {
                image.animate().cancel()
                image.setScaleX(scale)
                image.setScaleY(scale)
                image.setTranslationX(x)
                image.setTranslationY(y)
                image.setAlpha(opacity)
            }
        }

        fun buildMovie() {
            val scene: FrameLayout = FrameLayout(activity)
            viewport!!.addView(scene, frame(-1, -1, Gravity.CENTER))
            videoFrame = FrameLayout(activity)
            scene.addView(videoFrame, frame(-1, -1, Gravity.CENTER))
            bindVideoSurface()
            val hit: View = View(activity)
            scene.addView(hit, frame(-1, -1, Gravity.CENTER))
            hit.setOnClickListener(
                View.OnClickListener { v: View? ->
                    controlsVisible = !controlsVisible
                    lastTouch = SystemClock.uptimeMillis()
                    updateMovieChrome()
                },
            )

            val overlay: FrameLayout = FrameLayout(activity)
            chrome = overlay
            scene.addView(overlay, frame(-1, -1, Gravity.CENTER))
            val top: FrameLayout = FrameLayout(activity)
            val topSlot: FrameLayout.LayoutParams = frame(-1, dp(54f), Gravity.TOP)
            // Keep Android's 48 dp hit targets centered on the 40 pt M buttons of the iOS top bar.
            val hitOutset: Int = dp(4f)
            topSlot.topMargin = dp(16f) - hitOutset
            overlay.addView(top, topSlot)
            top.addView(
                icon("iconCross", "Закрыть", 48, 20, true, Runnable { this.dismissPlayer() }),
                frame(dp(48f), dp(48f), Gravity.START),
            )
            val captions: LinearLayout = column()
            val title: TextView = line(item!!.title, 18, android.graphics.Color.WHITE, true)
            title.setGravity(Gravity.CENTER)
            captions.addView(title)
            val subtitle: TextView =
                line(OpenMedia.videoCaption(item!!), 15, MediaController.MUTED, false)
            subtitle.setGravity(Gravity.CENTER)
            captions.addView(subtitle)
            val captionSlot: FrameLayout.LayoutParams = frame(dp(375f), -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            captionSlot.topMargin = hitOutset + dp(2f)
            top.addView(captions, captionSlot)
            val topActions: LinearLayout = row()
            topActions.addView(
                icon(
                    "iconPip",
                    "Картинка в картинке",
                    48,
                    20,
                    true,
                    Runnable { this.touch() },
                ),
            )
            topActions.addView(
                icon(
                    "iconCast",
                    "Транслировать на экран",
                    48,
                    20,
                    true,
                    Runnable { this@MediaController.showDevices() },
                ),
            )
            val moreVideo: ImageButton = more(48)
            val glyphInset: Int = dp(14f)
            moreVideo.setPadding(glyphInset, glyphInset, glyphInset, glyphInset)
            topActions.addView(moreVideo)
            top.addView(topActions, frame(-2, -2, Gravity.END))

            val transport: LinearLayout = row()
            transport.addView(
                icon(
                    "iconRewind10",
                    "Назад на 10 секунд",
                    52,
                    24,
                    true,
                    Runnable {
                        seek(positionMs() - 10000)
                        touch()
                    },
                ),
            )
            toggle =
                icon(
                    "iconPlay",
                    "Играть",
                    52,
                    24,
                    true,
                    Runnable {
                        this@MediaController.toggle()
                        touch()
                    },
                )
            val middleSlot: LinearLayout.LayoutParams = LinearLayout.LayoutParams(dp(52f), dp(52f))
            middleSlot.setMargins(dp(16f), 0, dp(16f), 0)
            transport.addView(toggle, middleSlot)
            transport.addView(
                icon(
                    "iconForward10",
                    "Вперёд на 10 секунд",
                    52,
                    24,
                    true,
                    Runnable {
                        seek(positionMs() + 10000)
                        touch()
                    },
                ),
            )
            overlay.addView(transport, frame(-2, -2, Gravity.CENTER))

            state = line("", 13, android.graphics.Color.WHITE, true)
            val stateSlot: FrameLayout.LayoutParams = frame(-2, -2, Gravity.CENTER_HORIZONTAL or Gravity.TOP)
            stateSlot.topMargin = dp(65f)
            overlay.addView(state, stateSlot)

            val bottom: LinearLayout = column()
            val bottomSlot: FrameLayout.LayoutParams = frame(-1, -2, Gravity.BOTTOM)
            bottomSlot.bottomMargin = dp(16f)
            overlay.addView(bottom, bottomSlot)
            val labels: LinearLayout = row()
            elapsed = line("0:00", 15, android.graphics.Color.WHITE, true)
            remaining = line("0:00", 15, android.graphics.Color.WHITE, true)
            remaining!!.setGravity(Gravity.END)
            labels.addView(elapsed, LinearLayout.LayoutParams(0, -2, 1f))
            labels.addView(remaining, LinearLayout.LayoutParams(0, -2, 1f))
            bottom.addView(labels)
            bottom.addView(timeline(16), LinearLayout.LayoutParams(-1, dp(44f)))
            val actions: LinearLayout = row()
            val series: TextView = pill("iconEpisodes", "Серии", Runnable { this.showEpisodes() })
            val subtitles: TextView =
                pill("iconSubtitles", "Аудио и субтитры", Runnable { this.showTracks() })
            actions.addView(series)
            actions.addView(subtitles)
            actions.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
            actions.addView(
                icon(
                    "iconAspect",
                    "Вписать кадр",
                    48,
                    22,
                    true,
                    Runnable {
                        crop = !crop
                        fitVideo(videoWidth, videoHeight)
                        touch()
                    },
                ),
            )
            actions.addView(
                icon(
                    "iconRotate",
                    "Повернуть экран",
                    48,
                    22,
                    true,
                    Runnable {
                        rotate = !rotate
                        viewport!!.requestLayout()
                        touch()
                    },
                ),
            )
            actions.addView(
                icon(
                    "iconNext",
                    "Дальше",
                    48,
                    22,
                    true,
                    Runnable {
                        loadNext(false)
                        touch()
                    },
                ),
            )
            bottom.addView(actions)
            scene.addOnLayoutChangeListener(
                OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int ->
                    val width: Int = r - l
                    val wide: Boolean = width >= dp(620f)
                    val lead: Int = dp((if (wide) 78 else 16).toFloat())
                    val trail: Int = dp((if (wide) 48 else 16).toFloat())
                    for (bar: View in arrayOf<View>(top, bottom)) {
                        val slot: FrameLayout.LayoutParams = bar.getLayoutParams() as FrameLayout.LayoutParams
                        val outset: Int = if (bar === top) hitOutset else 0
                        if (slot.leftMargin != lead - outset || slot.rightMargin != trail - outset) {
                            slot.leftMargin = lead - outset
                            slot.rightMargin = trail - outset
                            bar.setLayoutParams(slot)
                        }
                    }
                    val captionWidth: Int =
                        kotlin.math.max(dp(54f), kotlin.math.min(dp(375f), width - lead - trail - dp(298f)))
                    if (captionSlot.width != captionWidth) {
                        captionSlot.width = captionWidth
                        captions.setLayoutParams(captionSlot)
                    }
                    series.setVisibility(if (wide) View.VISIBLE else View.GONE)
                    subtitles.setVisibility(if (width >= dp(380f)) View.VISIBLE else View.GONE)
                },
            )
        }

        fun bindVideoSurface() {
            val attached: TextureView = TextureView(activity)
            attached.setId(R.id.video_player_surface)
            texture = attached
            videoFrame!!.addView(attached, frame(-1, -1, Gravity.CENTER))
            videoFrame!!.addOnLayoutChangeListener(
                OnLayoutChangeListener { v: View?, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int ->
                    if (r - l != or - ol || b - t != ob - ot) fitVideo(videoWidth, videoHeight)
                },
            )
            attached.setSurfaceTextureListener(
                object : SurfaceTextureListener {
                    private var attachedSurface: android.view.Surface? = null

                    override fun onSurfaceTextureAvailable(
                        texture: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) {
                        if (sheet != this@PlayerDialog || attached !== this@PlayerDialog.texture) return
                        attachedSurface = android.view.Surface(texture)
                        videoSurface = attachedSurface
                        surface = attachedSurface
                        if (player != null) player!!.setSurface(surface)
                        if (ready) {
                            fitVideo(player!!.getVideoWidth(), player!!.getVideoHeight())
                            if (wantsPlayback) start()
                        }
                    }

                    override fun onSurfaceTextureSizeChanged(
                        texture: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) {
                    }

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        releaseSurface(attachedSurface)
                        return true
                    }

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
                },
            )
        }

        fun fitVideo(
            width: Int,
            height: Int,
        ) {
            videoWidth = width
            videoHeight = height
            if (texture == null || width <= 0 || height <= 0) return
            val boxWidth: Int = videoFrame!!.getWidth()
            val boxHeight: Int = videoFrame!!.getHeight()
            if (boxWidth <= 0 || boxHeight <= 0) return
            val x: Float = boxWidth.toFloat() / width
            val y: Float = boxHeight.toFloat() / height
            val scale: Float = if (crop) kotlin.math.max(x, y) else kotlin.math.min(x, y)
            val params: FrameLayout.LayoutParams = texture!!.getLayoutParams() as FrameLayout.LayoutParams
            val nextWidth: Int = java.lang.Math.round(width * scale)
            val nextHeight: Int = java.lang.Math.round(height * scale)
            if (nextWidth != params.width || nextHeight != params.height) {
                params.width = nextWidth
                params.height = nextHeight
                texture!!.setLayoutParams(params)
            }
        }

        fun addQueue(body: LinearLayout) {
            val bar: LinearLayout = row()
            val heading: TextView = line("Что дальше", 18, android.graphics.Color.WHITE, true)
            bar.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
            displayedQueueRows = column()
            val list: LinearLayout = displayedQueueRows!!
            heading.setOnClickListener(
                View.OnClickListener { v: View? ->
                    queueExpanded = !queueExpanded
                    list.setVisibility(if (queueExpanded) View.VISIBLE else View.GONE)
                },
            )
            val looping: ImageButton = icon("iconRepeat", "Повтор", 48, 24, false, null)
            looping.setAlpha(if (repeat) 1f else .55f)
            looping.setOnClickListener(
                View.OnClickListener { v: View? ->
                    repeat = !repeat
                    looping.setAlpha(if (repeat) 1f else .55f)
                },
            )
            bar.addView(looping)
            if (queue.size > 1) {
                val shuffling: ImageButton = icon("iconShuffle", "Перемешать", 48, 24, false, null)
                shuffling.setAlpha(if (shuffled) 1f else .55f)
                shuffling.setOnClickListener(
                    View.OnClickListener { v: View? ->
                        shuffled = !shuffled
                        shuffling.setAlpha(if (shuffled) 1f else .55f)
                    },
                )
                bar.addView(shuffling)
            }
            body.addView(bar, inset(16, 8, 16, 0))
            list.setVisibility(if (queueExpanded) View.VISIBLE else View.GONE)
            body.addView(list, inset(16, 0, 16, 0))
        }

        fun queueRow(target: Int): View {
            val entry: Catalog.Item = queue.get(target)
            val queued: LinearLayout = row()
            queued.setMinimumHeight(dp(64f))
            queued.addView(art(entry, "mockPlayerCover", 6), LinearLayout.LayoutParams(dp(48f), dp(48f)))
            val labels: LinearLayout = column()
            labels.setPadding(dp(12f), 0, 0, 0)
            labels.addView(line(entry.title, 15, android.graphics.Color.WHITE, true))
            labels.addView(line(entry.subtitle, 15, MediaController.MUTED, false))
            queued.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
            queued.setOnClickListener(View.OnClickListener { v: View? -> load(target, true) })
            return queued
        }

        fun timeline(visibleHeight: Int): SeekBar? {
            slider = PlayerTimeline.create(activity, "Позиция воспроизведения", visibleHeight)
            slider!!.setOnSeekBarChangeListener(
                object : OnSeekBarChangeListener {
                    override fun onProgressChanged(
                        bar: SeekBar?,
                        position: Int,
                        user: Boolean,
                    ) {
                        if (!user) return
                        updateTimer(position)
                        if (!scrubbing || MediaController.isVideo(item)) seek(position)
                    }

                    override fun onStartTrackingTouch(bar: SeekBar?) {
                        scrubbing = true
                        resumeAfterScrub = MediaController.isVideo(item) && this@MediaController.isPlaying
                        if (resumeAfterScrub) pause()
                        touch()
                    }

                    override fun onStopTrackingTouch(bar: SeekBar) {
                        scrubbing = false
                        seek(bar.getProgress())
                        if (resumeAfterScrub && bar.getProgress() < durationMs()) start()
                        resumeAfterScrub = false
                        touch()
                    }
                },
            )
            return slider
        }

        fun refresh() {
            if (toggle == null || slider == null || elapsed == null) return
            val playing: Boolean = this@MediaController.isPlaying
            val label: String = if (wantsPlayback) (if (pending) "Отмена" else "Пауза") else "Играть"
            toggle!!.setContentDescription(label)
            val glyph: String = if (wantsPlayback) "iconPause" else "iconPlay"
            if (!(glyph == playbackGlyph)) {
                setIcon(toggle!!, glyph)
                playbackGlyph = glyph
            }
            state!!.setVisibility(if (status.isEmpty()) View.GONE else View.VISIBLE)
            if (!status.contentEquals(state!!.getText())) state!!.setText(status)
            val duration: Int = durationMs()
            slider!!.setEnabled(duration > 0)
            if (slider!!.getMax() != duration) slider!!.setMax(duration)
            if (!scrubbing) showPosition(if (ready || restoredPaused) positionMs() else 0)
            if (MediaController.isVideo(item)) {
                if (!playing) {
                    lastTouch = SystemClock.uptimeMillis()
                } else if (!scrubbing && SystemClock.uptimeMillis() - lastTouch >= 4000) {
                    controlsVisible = false
                    updateMovieChrome()
                }
            } else if (coverPaused == wantsPlayback) {
                coverPaused = !wantsPlayback
                positionCovers(true)
            }
        }

        fun showPosition(position: Int) {
            slider!!.setProgress(position)
            updateTimer(position)
        }

        fun updateTimer(position: Int) {
            setText(elapsed!!, MediaController.time(position))
            val duration: Int = durationMs()
            setText(
                remaining!!,
                MediaController.time(
                    if (MediaController.isVideo(item)) {
                        duration
                    } else {
                        kotlin.math.max(
                            0,
                            duration - position,
                        )
                    },
                ),
            )
        }

        fun setText(
            view: TextView,
            label: String,
        ) {
            if (!label.contentEquals(view.getText())) view.setText(label)
        }

        fun updateSaved() {
            if (saved == null) return
            val favorite: Boolean = isSaved != null && isSaved!!.test(item)
            setIcon(saved!!, if (favorite) "iconLiked" else "iconLove")
            saved!!.setContentDescription(if (favorite) "Убрать из любимых" else "Нравится")
        }

        fun touch() {
            if (!MediaController.isVideo(item)) return
            lastTouch = SystemClock.uptimeMillis()
            controlsVisible = true
            updateMovieChrome()
        }

        fun updateMovieChrome() {
            if (chrome != null) chrome!!.setVisibility(if (controlsVisible) View.VISIBLE else View.INVISIBLE)
        }

        fun showEpisodes() {
            if (queue.size <= 1) {
                Toast.makeText(activity, "Других серий нет", Toast.LENGTH_SHORT).show()
                touch()
                return
            }
            val titles: Array<String?> = arrayOfNulls<String>(queue.size)
            for (i: Int in queue.indices) titles[i] = queue.get(i).title
            AlertDialog
                .Builder(activity)
                .setTitle("Серии")
                .setItems(
                    titles,
                    DialogInterface.OnClickListener { d: DialogInterface?, selected: Int ->
                        load(
                            selected,
                            true,
                        )
                    },
                ).show()
            touch()
        }

        fun showTracks() {
            if (!ready) return
            val tracks: Array<TrackInfo?> = player!!.getTrackInfo()
            val supported: MutableList<Int?> = ArrayList<Int?>()
            val titles: MutableList<String?> = ArrayList<String?>()
            for (i: Int in tracks.indices) {
                val kind: Int = tracks[i]!!.getTrackType()
                if (kind != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO && kind != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT &&
                    kind != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE
                ) {
                    continue
                }
                supported.add(i)
                titles.add(
                    (
                        (if (kind == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) "Аудио" else "Субтитры") +
                            " · " + tracks[i]!!.getLanguage()
                    ),
                )
            }
            if (supported.isEmpty()) {
                Toast.makeText(activity, "Дополнительных дорожек нет", Toast.LENGTH_SHORT).show()
                touch()
                return
            }
            AlertDialog
                .Builder(activity)
                .setTitle("Аудио и субтитры")
                .setItems(
                    titles.toTypedArray<String?>(),
                    DialogInterface.OnClickListener { d: DialogInterface?, selected: Int ->
                        if (ready) player!!.selectTrack(supported.get(selected)!!)
                    },
                ).show()
            touch()
        }

        fun more(size: Int): ImageButton {
            val button: ImageButton = icon("iconMore", "Ещё", size, 22, true, null)
            button.setOnClickListener(
                View.OnClickListener { v: View? ->
                    item?.let { (activity as MainActivity).showItemMenu(it, dialog.getWindow()) }
                    touch()
                },
            )
            return button
        }

        fun art(
            entry: Catalog.Item?,
            fallback: String?,
            radius: Int,
        ): ImageView {
            val image: ImageView = ImageView(activity)
            val maxPixels: Int =
                if (radius >= 18 && radius != 20) {
                    kotlin.math.min(
                        dp(560f),
                        activity.getResources().getDisplayMetrics().widthPixels,
                    )
                } else {
                    dp(48f)
                }
            styleArtwork(image, entry, fallback, radius, maxPixels)
            return image
        }

        fun styleArtwork(
            image: ImageView,
            entry: Catalog.Item?,
            fallback: String?,
            radius: Int,
            maxPixels: Int,
        ) {
            val shown: Catalog.Item? =
                image.getTag(R.id.player_art_entry) as Catalog.Item?
            if (shown != null && entry != null && shown.key() == entry.key() && shown.image == entry.image) return
            image.setTag(R.id.player_art_entry, entry)
            image.setTag(entry)
            image.setScaleType(ImageView.ScaleType.CENTER_CROP)
            image.setBackground(rounded(-0xe7ebe5, radius))
            image.setClipToOutline(radius > 0)
            val key: String = if (entry == null) "" else IosAssets.artworkKey(entry)
            val drawing: Drawable? = IosAssets.image(activity, key, maxPixels)
            image.setImageDrawable(if (drawing == null) IosAssets.image(activity, fallback, maxPixels) else drawing)
            if (drawing == null && entry != null && artwork != null && entry.image.startsWith("https://")) {
                image.post(
                    Runnable {
                        if (image.isAttachedToWindow() && image.getTag() === entry) artwork!!.load(entry.image, image)
                    },
                )
            }
        }

        fun icon(
            name: String?,
            label: String?,
            size: Int,
            glyph: Int,
            glass: Boolean,
            action: Runnable?,
        ): ImageButton {
            val button: ImageButton = ImageButton(activity)
            button.setLayoutParams(LinearLayout.LayoutParams(dp(size.toFloat()), dp(size.toFloat())))
            val circle: GradientDrawable = rounded(0x20ffffff, size)
            circle.setStroke(dp(.67f), 0x14ffffff)
            button.setBackground(
                RippleDrawable(
                    ColorStateList.valueOf(0x55ffffff),
                    if (glass) InsetDrawable(circle, dp((if (size >= 52) 0 else 4).toFloat())) else null,
                    rounded(android.graphics.Color.WHITE, size),
                ),
            )
            button.setScaleType(ImageView.ScaleType.FIT_CENTER)
            val padding: Int = dp((size - glyph) / 2f)
            button.setPadding(padding, padding, padding, padding)
            setIcon(button, name)
            button.setContentDescription(label)
            if (action != null) {
                button.setOnClickListener(
                    View.OnClickListener { v: View? ->
                        button.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        action.run()
                    },
                )
            }
            return button
        }

        fun setIcon(
            button: ImageButton,
            name: String?,
        ) {
            IosAssets.apply(button, name)
            button.setColorFilter(android.graphics.Color.WHITE)
        }

        fun pill(
            glyph: String?,
            label: String?,
            action: Runnable,
        ): TextView {
            val view: TextView = text(label, 14, android.graphics.Color.WHITE, true)
            view.setGravity(Gravity.CENTER)
            view.setPadding(dp(12f), 0, dp(12f), 0)
            view.setMinHeight(dp(48f))
            val icon: Drawable? = IosAssets.image(activity, glyph)
            if (icon != null) {
                icon.mutate().setTint(android.graphics.Color.WHITE)
                icon.setBounds(0, 0, dp(18f), dp(18f))
                view.setCompoundDrawablesRelative(icon, null, null, null)
                view.setCompoundDrawablePadding(dp(6f))
            }
            view.setBackground(
                RippleDrawable(
                    ColorStateList.valueOf(0x55ffffff),
                    InsetDrawable(rounded(0x28ffffff, 48), dp(4f)),
                    rounded(android.graphics.Color.WHITE, 48),
                ),
            )
            view.setOnClickListener(View.OnClickListener { v: View? -> action.run() })
            return view
        }

        fun line(
            value: String?,
            size: Int,
            color: Int,
            bold: Boolean,
        ): TextView {
            val view: TextView = text(value, size, color, bold)
            view.setSingleLine()
            view.setEllipsize(TextUtils.TruncateAt.END)
            return view
        }

        fun text(
            value: String?,
            size: Int,
            color: Int,
            bold: Boolean,
        ): TextView {
            val view: TextView = TextView(activity)
            view.setText(value)
            view.setTextSize(size.toFloat())
            view.setTextColor(color)
            view.setTypeface(IosAssets.text(activity, bold))
            view.setIncludeFontPadding(false)
            return view
        }

        fun rounded(
            color: Int,
            radius: Int,
        ): GradientDrawable {
            val background: GradientDrawable = GradientDrawable()
            background.setCornerRadius(dp(radius.toFloat()).toFloat())
            background.setColor(color)
            return background
        }

        fun row(): LinearLayout {
            val view: LinearLayout = LinearLayout(activity)
            view.setGravity(Gravity.CENTER_VERTICAL)
            return view
        }

        fun column(): LinearLayout {
            val view: LinearLayout = LinearLayout(activity)
            view.setOrientation(LinearLayout.VERTICAL)
            return view
        }

        fun frame(
            width: Int,
            height: Int,
            gravity: Int,
        ): FrameLayout.LayoutParams = FrameLayout.LayoutParams(width, height, gravity)

        fun inset(
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
        ): LinearLayout.LayoutParams {
            val slot: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
            slot.setMargins(dp(left.toFloat()), dp(top.toFloat()), dp(right.toFloat()), dp(bottom.toFloat()))
            return slot
        }

        fun addTransport(
            row: LinearLayout,
            button: ImageButton?,
        ) {
            row.addView(button, LinearLayout.LayoutParams(0, dp(64f), 1f))
        }

        private inner class LandscapeViewport : FrameLayout(activity) {
            override fun onMeasure(
                widthSpec: Int,
                heightSpec: Int,
            ) {
                val width: Int = MeasureSpec.getSize(widthSpec)
                val height: Int = MeasureSpec.getSize(heightSpec)
                val sideways: Boolean = rotate && height > width
                if (getChildCount() > 0) {
                    getChildAt(0).measure(
                        MeasureSpec.makeMeasureSpec(if (sideways) height else width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(if (sideways) width else height, MeasureSpec.EXACTLY),
                    )
                }
                setMeasuredDimension(width, height)
            }

            override fun onLayout(
                changed: Boolean,
                left: Int,
                top: Int,
                right: Int,
                bottom: Int,
            ) {
                if (getChildCount() == 0) return
                val child: View = getChildAt(0)
                val width: Int = right - left
                val height: Int = bottom - top
                val x: Int = (width - child.getMeasuredWidth()) / 2
                val y: Int = (height - child.getMeasuredHeight()) / 2
                child.layout(x, y, x + child.getMeasuredWidth(), y + child.getMeasuredHeight())
                child.setRotation(if (rotate && height > width) 90f else 0f)
            }
        }
    }

    private fun releaseSurface(candidate: android.view.Surface?) {
        if (candidate == null || surface !== candidate) return
        if (player != null) player!!.setSurface(null)
        surface = null
        candidate.release()
    }

    companion object {
        private const val MUTED = -0x7f000001
        private const val CHECKPOINT_MS = 5000
        private const val PREPARE_TIMEOUT_MS = 18000
        private const val MUSIC_TOP_INSET = 62
        private const val MUSIC_COVER_INSET = 24

        private fun sameItem(
            first: Catalog.Item?,
            second: Catalog.Item?,
        ): Boolean =
            first != null && second != null && first.id == second.id &&
                first.type == second.type && first.media == second.media

        @JvmStatic fun isVideo(entry: Catalog.Item?): Boolean {
            if (entry == null || "track" == entry.type || "audiobook" == entry.type) return false
            return entry.isCinema ||
                entry.media.endsWith(".mp4") || entry.media.endsWith(".webm")
        }

        private fun time(millis: Int): String {
            val seconds: Int = millis / 1000
            if (seconds < 3600) return String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
            return String.format(java.util.Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        }
    }
}
