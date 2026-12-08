package org.vibeorg.yaps

import android.content.SharedPreferences
import java.io.IOException
import java.util.HashSet
import java.util.concurrent.Executor
import java.util.function.BooleanSupplier

/** Saves authentic track previews using the same file store and limits as manual downloads.  */
internal class TrackAutoDownloads(
    private val settings: SharedPreferences,
    private val library: Library,
    private val catalog: Catalog,
    private val executor: Executor,
    private val networkAllowed: BooleanSupplier,
    private val onDownloaded: java.lang.Runnable,
) {
    private val pending: MutableSet<String?> = HashSet<String?>()

    @kotlin.concurrent.Volatile
    private var active = false

    @kotlin.concurrent.Volatile
    private var generation = 0

    fun enabled(): Boolean = settings.getBoolean(TrackAutoDownloads.ENABLED, true)

    fun setEnabled(enabled: Boolean) {
        settings.edit().putBoolean(TrackAutoDownloads.ENABLED, enabled).apply()
        generation++
        if (enabled) retrySaved()
    }

    fun setActive(active: Boolean) {
        this.active = active
        generation++
        if (active) retrySaved()
    }

    fun retrySaved() {
        if (!active || !enabled()) return
        for (item: Catalog.Item? in library.saved()) enqueue(item, true)
    }

    fun enqueue(
        item: Catalog.Item?,
        favorite: Boolean,
    ) {
        if (item == null || !("track" == item.type) || !active || !enabled()) return
        val revision: Int = generation
        val key: String = revision.toString() + (if (favorite) ":saved:" else ":station:") + item.key()
        synchronized(pending) {
            if (!pending.add(key)) return
        }
        executor.execute(
            Runnable {
                try {
                    val wanted: BooleanSupplier =
                        BooleanSupplier {
                            active && revision == generation && enabled() &&
                                (!favorite || library.isSaved(item))
                        }
                    if (!wanted.getAsBoolean() || library.isDownloaded(item)) return@Runnable
                    val bundled: Boolean = item.media.startsWith("asset:///media/")
                    if (!bundled && !networkAllowed.getAsBoolean()) return@Runnable
                    val source: Catalog.Item =
                        if (library.canDownload(item)) item else item.withMedia(catalog.preview(item))
                    if (!library.canDownload(source)) return@Runnable
                    if (library.download(
                            source,
                            BooleanSupplier { wanted.getAsBoolean() && (bundled || networkAllowed.getAsBoolean()) },
                        )
                    ) {
                        onDownloaded.run()
                    }
                } catch (unavailable: IOException) {
                    // Missing previews remain eligible when the provider or connection returns.
                } finally {
                    synchronized(pending) { pending.remove(key) }
                }
            },
        )
    }

    companion object {
        private const val ENABLED = "collection_smart_downloads"
    }
}
