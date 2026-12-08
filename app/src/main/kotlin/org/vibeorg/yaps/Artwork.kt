package org.vibeorg.yaps

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.View.OnAttachStateChangeListener
import android.view.ViewTreeObserver.OnPreDrawListener
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import org.vibeorg.yaps.Artwork.Receiver
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilenameFilter
import java.io.IOException
import java.net.URL
import java.nio.file.StandardCopyOption
import java.util.Arrays
import java.util.Comparator
import java.util.HashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.function.ToLongFunction
import java.util.regex.Matcher
import javax.net.ssl.HttpsURLConnection

internal class Artwork
    @javax.inject.Inject
    constructor() {
        internal interface Receiver {
            fun artworkUnavailable()
        }

        private val main = android.os.Handler(Looper.getMainLooper())
        private val cache: android.util.LruCache<String, Bitmap> =
            object : android.util.LruCache<String, Bitmap>(16 * 1024 * 1024) {
                override fun sizeOf(
                    key: String?,
                    value: Bitmap,
                ): Int = value.getAllocationByteCount()
            }
        private val worker =
            ThreadPoolExecutor(
                2,
                2,
                15,
                java.util.concurrent.TimeUnit.SECONDS,
                ArrayBlockingQueue<Runnable?>(24),
            )
        private val pending: MutableMap<String?, MutableList<ImageView>?> =
            HashMap<String?, MutableList<ImageView>?>()
        private val portraits: ExecutorService =
            java.util.concurrent.Executors
                .newSingleThreadExecutor()

        private val local: ExecutorService =
            java.util.concurrent.Executors.newSingleThreadExecutor(
                ThreadFactory { task: Runnable? ->
                    java.lang.Thread(
                        Runnable {
                            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                            task!!.run()
                        },
                        "bundled-artwork",
                    )
                },
            )

        fun bundledView(
            context: android.content.Context?,
            cover: String?,
            symbol: String?,
        ): BundledArtworkView = BundledArtworkView(context, cover, symbol, local, main)

        fun prepareLocal(work: Runnable?) {
            if (local.isShutdown()) return
            try {
                local.execute(work)
            } catch (closed: RejectedExecutionException) {
                // The activity was destroyed.
            }
        }

        init {
            worker.allowCoreThreadTimeOut(true)
        }

        fun load(
            url: String,
            view: ImageView,
        ) {
            load(url, view, "", "")
        }

        fun loadPoster(
            preferred: String,
            canonical: String,
            view: ImageView,
        ) {
            if (preferred.isEmpty() && canonical.isEmpty()) return
            val target: Int =
                kotlin.math.min(Artwork.MAX_DIMENSION, kotlin.math.max(256, view.getHeight() * 2))
            val key: String = "film-poster:" + target + ":" + preferred + "\n" + canonical
            view.setTag(key)
            val known: Bitmap? = cache.get(key)
            if (known != null) {
                view.setScaleType(ImageView.ScaleType.CENTER_CROP)
                Artwork.display(view, known)
                return
            }
            if (worker.isShutdown()) return
            try {
                worker.execute(
                    Runnable {
                        var candidate: Bitmap? =
                            if (preferred.isEmpty()) null else Artwork.loadCover(preferred, target)
                        if (!Artwork.portrait(candidate) && !canonical.isEmpty() && !(canonical == preferred)) {
                            candidate =
                                Artwork.loadCover(canonical, target)
                        }
                        if (!Artwork.portrait(candidate)) return@Runnable
                        val result: Bitmap? = candidate
                        main.post(
                            Runnable {
                                cache.put(key, result)
                                if (!(key == view.getTag())) return@Runnable
                                view.setScaleType(ImageView.ScaleType.CENTER_CROP)
                                Artwork.display(view, result!!)
                            },
                        )
                    },
                )
            } catch (ignored: RejectedExecutionException) {
                // Leave the placeholder when the image queue is shutting down or full.
            }
        }

        fun loadPortrait(
            url: String,
            view: ImageView,
            artistId: String,
            release: String,
        ) {
            if (view.getGlobalVisibleRect(android.graphics.Rect())) {
                load(url, view, artistId, release)
                return
            }
            if (("await:" + artistId) == view.getTag()) return
            view.setTag("await:" + artistId)

            class Visible :
                OnPreDrawListener,
                OnAttachStateChangeListener {
                val bounds: android.graphics.Rect = android.graphics.Rect()

                override fun onPreDraw(): Boolean {
                    if (view.getGlobalVisibleRect(bounds)) {
                        view.getViewTreeObserver().removeOnPreDrawListener(this)
                        view.removeOnAttachStateChangeListener(this)
                        load(url, view, artistId, release)
                    }
                    return true
                }

                override fun onViewAttachedToWindow(v: View) {
                    v.getViewTreeObserver().addOnPreDrawListener(this)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    if (v.getViewTreeObserver().isAlive()) v.getViewTreeObserver().removeOnPreDrawListener(this)
                }
            }

            val visible: Visible = Visible()
            view.addOnAttachStateChangeListener(visible)
            if (view.isAttachedToWindow()) view.getViewTreeObserver().addOnPreDrawListener(visible)
        }

        private fun load(
            url: String,
            view: ImageView,
            artistId: String,
            release: String,
        ) {
            val packaged: Boolean = !PersonalCatalog.path(url).isEmpty()
            if (!packaged && !url.startsWith("https://")) {
                Artwork.unavailable(view)
                return
            }
            val longestSide: Int = kotlin.math.max(view.getWidth(), view.getHeight())
            var target: Int = 96
            while (target < longestSide && target < Artwork.MAX_DIMENSION) target *= 2
            val resolution: Int = if (artistId.isEmpty()) target else Artwork.PORTRAIT_DIMENSION
            val key: String = if (artistId.isEmpty()) resolution.toString() + ":" + url else "portrait:" + artistId
            view.setTag(key)
            val known: Bitmap? = cache.get(key)
            if (known != null) {
                Artwork.display(view, known)
                return
            }
            val waiting: MutableList<ImageView>? = pending.get(key)
            if (waiting != null) {
                // Rapid navigation can create multiple views for the same cover.
                waiting.removeIf { candidate: ImageView? -> !candidate!!.isAttachedToWindow() }
                waiting.add(view)
                return
            }
            pending.put(key, arrayListOf(view))
            try {
                (if (artistId.isEmpty()) worker else portraits).execute(
                    Runnable {
                        val directory: File = File(view.getContext().getCacheDir(), "artist-portraits")
                        val connections: ConnectivityManager? =
                            view.getContext().getSystemService<ConnectivityManager?>(ConnectivityManager::class.java)
                        val online: Boolean =
                            !artistId.isEmpty() && connections != null && connections.getActiveNetwork() != null
                        val localArt: Drawable? =
                            if (packaged) IosAssets.image(view.getContext(), url.substring(6), resolution) else null
                        val bitmap: Bitmap? =
                            if (localArt is BitmapDrawable) {
                                localArt.getBitmap()
                            } else {
                                if (packaged) {
                                    null
                                } else if (artistId.isEmpty()) {
                                    Artwork.loadCover(url, resolution)
                                } else {
                                    Artwork.portrait(directory, artistId, url, release, online)
                                }
                            }
                        val remember: Boolean = artistId.isEmpty() || File(directory, artistId + ".jpg").isFile()
                        main.post(
                            Runnable {
                                val views: MutableList<ImageView>? = pending.remove(key)
                                if (views == null) return@Runnable
                                if (bitmap != null && remember) cache.put(key, bitmap)
                                for (candidate: ImageView in views) {
                                    if (!(key == candidate.getTag())) continue
                                    if (bitmap == null) {
                                        Artwork.unavailable(candidate)
                                    } else {
                                        Artwork.display(candidate, bitmap)
                                    }
                                }
                            },
                        )
                    },
                )
            } catch (ignored: RejectedExecutionException) {
                pending.remove(key)
                Artwork.unavailable(view)
            }
        }

        fun close() {
            local.shutdownNow()
            portraits.shutdownNow()
            worker.shutdownNow()
            pending.clear()
            cache.evictAll()
        }

        companion object {
            private fun unavailable(image: ImageView?) {
                if (image is Receiver) (image as Receiver).artworkUnavailable()
            }

            private val MAX_IMAGE_BYTES = 5 * 1024 * 1024
            private const val MAX_DIMENSION = 1536
            private const val PORTRAIT_DIMENSION = 768

            private fun portrait(image: Bitmap?): Boolean = image != null && image.getHeight() > image.getWidth()

            private fun display(
                view: ImageView,
                image: Bitmap,
            ) {
                val minimum: Any? = view.getTag(R.id.minimum_cover_pixels)
                if (minimum is Int && kotlin.math.min(image.getWidth(), image.getHeight()) <= minimum) return
                view.setImageBitmap(image)
            }

            private fun portrait(
                directory: File,
                id: String?,
                url: String,
                release: String,
                online: Boolean,
            ): Bitmap? {
                // Only stable numeric Deezer artist IDs enter here. A track's album cover never becomes its portrait.
                var file: File = File(directory, id + ".jpg")
                val saved: Bitmap? = if (file.isFile()) BitmapFactory.decodeFile(file.getPath()) else null
                if (saved != null && java.lang.System.currentTimeMillis() - file.lastModified() <
                    java.util.concurrent.TimeUnit.DAYS.toMillis(
                        7,
                    )
                ) {
                    return saved
                }
                var fresh: Bitmap? =
                    if (online) Artwork.loadCover(url, Artwork.PORTRAIT_DIMENSION) else null
                if (fresh == null) {
                    if (saved != null || release.isEmpty()) return saved
                    file = File(directory, id + "-release.jpg")
                    if (file.isFile()) {
                        val cover: Bitmap? = BitmapFactory.decodeFile(file.getPath())
                        if (cover != null) return cover
                    }
                    fresh = if (online) Artwork.loadCover(release, Artwork.PORTRAIT_DIMENSION) else null
                    if (fresh == null) return null
                }
                if (!directory.isDirectory() && !directory.mkdirs()) return fresh
                var part: File? = null
                try {
                    part = File.createTempFile("portrait-", ".part", directory)
                    FileOutputStream(part).use { output ->
                        if (!fresh.compress(Bitmap.CompressFormat.JPEG, 91, output)) return fresh
                    }
                    java.nio.file.Files.move(
                        part.toPath(),
                        file.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    val files: Array<File?>? =
                        directory.listFiles(FilenameFilter { dir: File?, name: String? -> name!!.endsWith(".jpg") })
                    if (files != null && files.size > 48) {
                        java.util.Arrays.sort<File?>(
                            files,
                            java.util.Comparator.comparingLong<File?>(ToLongFunction { obj: File? -> obj!!.lastModified() }),
                        )
                        for (i: Int in 0..<files.size - 48) files[i]!!.delete()
                    }
                } catch (cacheUnavailable: IOException) {
                    // The currently decoded portrait remains available in memory.
                } finally {
                    if (part != null) part.delete()
                }
                return fresh
            }

            private fun loadCover(
                url: String,
                resolution: Int,
            ): Bitmap? {
                if (BookEditionArt.published(url)) {
                    val fullSize: String = BookEditionArt.resolve(url)
                    return if (fullSize.isEmpty()) null else Artwork.fetch(fullSize, resolution)
                }
                val source: Uri = Uri.parse(url)
                if (!"image.tmdb.org".equals(source.getHost(), ignoreCase = true)) {
                    val candidate: String = Artwork.coverUrl(url, source.getHost(), resolution)
                    val full: Bitmap? = Artwork.fetch(candidate, resolution)
                    return if (full == null && !(candidate == url)) Artwork.fetch(url, resolution) else full
                }
                val resized: Uri =
                    Uri
                        .parse("https://images.weserv.nl/")
                        .buildUpon()
                        .appendQueryParameter("url", "image.tmdb.org" + source.getEncodedPath())
                        .appendQueryParameter("w", resolution.toString())
                        .appendQueryParameter("output", "png")
                        .build()
                val bitmap: Bitmap? = Artwork.fetch(resized.toString(), resolution)
                return if (bitmap == null) Artwork.fetch(url, resolution) else bitmap
            }

            fun coverUrl(
                original: String,
                host: String?,
                resolution: Int,
            ): String {
                if (host == null) return original
                val pattern: String?
                if (host == "cdn-images.dzcdn.net" || host == "e-cdns-images.dzcdn.net") {
                    pattern = "/([0-9]{2,4})x\\1-[0-9]+-[0-9]+-0-0\\.jpg$"
                } else if (host.endsWith(".mzstatic.com")) {
                    pattern = "/([0-9]{2,4})x\\1bb\\.jpg$"
                } else {
                    return original
                }
                val size: Matcher =
                    java.util.regex.Pattern
                        .compile(pattern)
                        .matcher(original)
                if (!size.find() || size.group(1).toInt() >= resolution) return original
                val side: Int = if (resolution > 500) 1000 else 500
                val suffix: String = if (host.endsWith(".mzstatic.com")) "bb.jpg" else "-000000-90-0-0.jpg"
                return original.substring(0, size.start()) + "/" + side + "x" + side + suffix
            }

            private fun fetch(
                url: String?,
                resolution: Int,
            ): Bitmap? {
                var connection: HttpsURLConnection? = null
                try {
                    connection = URL(url).openConnection() as HttpsURLConnection?
                    connection!!.setConnectTimeout(4000)
                    connection.setReadTimeout(4000)
                    if (connection.getResponseCode() != 200 || connection.getContentLength() > Artwork.MAX_IMAGE_BYTES) {
                        return null
                    }
                    connection.getInputStream().use { stream ->
                        ByteArrayOutputStream().use { bytes ->
                            val block: ByteArray = ByteArray(8 * 1024)
                            var count: Int
                            while ((stream.read(block).also { count = it }) != -1) {
                                if (bytes.size() + count > Artwork.MAX_IMAGE_BYTES ||
                                    java.lang.Thread
                                        .currentThread()
                                        .isInterrupted()
                                ) {
                                    return null
                                }
                                bytes.write(block, 0, count)
                            }
                            val data: ByteArray = bytes.toByteArray()
                            val bounds: BitmapFactory.Options = BitmapFactory.Options()
                            bounds.inJustDecodeBounds = true
                            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                            val sample: BitmapFactory.Options = BitmapFactory.Options()
                            sample.inSampleSize = 1
                            while (kotlin.math.max(
                                    bounds.outWidth,
                                    bounds.outHeight,
                                ) / (2 * sample.inSampleSize) >= resolution ||
                                (bounds.outWidth / sample.inSampleSize).toLong() * (bounds.outHeight / sample.inSampleSize) > 4194304
                            ) {
                                sample.inSampleSize *= 2
                            }
                            return BitmapFactory.decodeByteArray(data, 0, data.size, sample)
                        }
                    }
                } catch (ignored: IOException) {
                    return null
                } catch (ignored: java.lang.RuntimeException) {
                    return null
                } finally {
                    if (connection != null) connection.disconnect()
                }
            }
        }
    }
