package org.vibeorg.yaps

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.charset.StandardCharsets
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.Arrays
import java.util.Comparator
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.function.LongSupplier

/** Per-installation budget for actual Kinopoisk API calls. Only public catalog metadata enters the disk cache.  */
internal class CinemaRequests(
    private val directory: java.nio.file.Path,
    private val ledger: java.nio.file.Path,
    private val clock: LongSupplier,
) {
    internal fun interface Request {
        @Throws(IOException::class)
        fun get(): String
    }

    private val pending = ConcurrentHashMap<String?, FutureTask<String?>?>()

    @Throws(IOException::class)
    fun fetch(
        url: String,
        network: CinemaRequests.Request,
    ): String? {
        val key: String = CinemaRequests.hash(url)
        val file: java.nio.file.Path = directory.resolve(key)
        val age: Long =
            if (file.toFile().isFile()) clock.getAsLong() - file.toFile().lastModified() else Long.MAX_VALUE
        val lifetime: Long =
            if (url.contains("/search") || url.contains("?")) CinemaRequests.DAY / 2 else 7 * CinemaRequests.DAY
        if (age >= 0 && age < lifetime) {
            try {
                return CinemaRequests.read(file)
            } catch (evicted: IOException) {
                // Android may evict the cache at any time.
            }
        }
        val owner: FutureTask<String?> =
            FutureTask<String?>(
                java.util.concurrent.Callable {
                    try {
                        if (java.nio.file.Files
                                .isRegularFile(file)
                        ) {
                            val currentAge: Long = clock.getAsLong() - file.toFile().lastModified()
                            if (currentAge >= 0 && currentAge < lifetime) {
                                try {
                                    return@Callable CinemaRequests.read(file)
                                } catch (evicted: IOException) {
                                    // fetch on miss
                                }
                            }
                        }
                        val body: String = network.get()
                        try {
                            store(file, body)
                        } catch (fullCache: IOException) {
                            // return the successful response
                        }
                        return@Callable body
                    } catch (failed: IOException) {
                        if (age >= 0 && age < 30 * CinemaRequests.DAY) {
                            try {
                                return@Callable CinemaRequests.read(file)
                            } catch (evicted: IOException) {
                                failed.addSuppressed(evicted)
                            }
                        }
                        throw failed
                    }
                },
            )
        var current: FutureTask<String?>? = pending.putIfAbsent(key, owner)
        if (current == null) current = owner
        try {
            if (current === owner) owner.run()
            return current.get()
        } catch (stopped: java.lang.InterruptedException) {
            java.lang.Thread
                .currentThread()
                .interrupt()
            throw InterruptedIOException("Cinema request cancelled")
        } catch (error: ExecutionException) {
            val cause: Throwable? = error.cause
            if (cause is IOException) throw cause
            throw IOException(cause)
        } finally {
            if (current === owner) pending.remove(key, owner)
        }
    }

    /** Called immediately before opening a metered connection, once per physical request including retries.  */
    @Synchronized
    @Throws(IOException::class)
    fun reserve() {
        val now: Long = clock.getAsLong()
        val active: java.util.ArrayDeque<Long?> = java.util.ArrayDeque<Long?>(CinemaRequests.QUOTA)
        if (java.nio.file.Files
                .exists(ledger)
        ) {
            DataInputStream(
                java.nio.file.Files
                    .newInputStream(ledger),
            ).use { `in` ->
                val length: Long =
                    java.nio.file.Files
                        .size(ledger)
                if (length % java.lang.Long.BYTES != 0L || length > CinemaRequests.QUOTA * java.lang.Long.BYTES) {
                    throw IOException(
                        "Invalid cinema budget ledger",
                    )
                }
                var i: Long = 0
                while (i < length) {
                    val stamp: Long = `in`.readLong()
                    if (stamp > now - CinemaRequests.DAY) active.add(stamp)
                    i +=
                        java.lang.Long.BYTES
                            .toLong()
                }
            }
        }
        if (active.size >= CinemaRequests.QUOTA) throw IOException("Достигнут суточный лимит каталога кино")
        active.add(now)
        java.nio.file.Files
            .createDirectories(ledger.getParent())
        val temp: java.nio.file.Path? =
            java.nio.file.Files
                .createTempFile(ledger.getParent(), "cinema-budget-", ".tmp")
        try {
            DataOutputStream(
                java.nio.file.Files
                    .newOutputStream(temp),
            ).use { out ->
                for (stamp in active.filterNotNull()) out.writeLong(stamp)
            }
            CinemaRequests.replace(temp, ledger)
        } finally {
            java.nio.file.Files
                .deleteIfExists(temp)
        }
    }

    @Synchronized
    @Throws(IOException::class)
    private fun store(
        file: java.nio.file.Path?,
        body: String,
    ) {
        java.nio.file.Files
            .createDirectories(directory)
        val temp: java.nio.file.Path? =
            java.nio.file.Files
                .createTempFile(directory, ".write-", ".tmp")
        try {
            java.nio.file.Files
                .write(temp, body.toByteArray(StandardCharsets.UTF_8))
            CinemaRequests.replace(temp, file)
            java.nio.file.Files.setLastModifiedTime(
                file,
                java.nio.file.attribute.FileTime
                    .fromMillis(clock.getAsLong()),
            )
            val entries: Array<File>? = directory.toFile().listFiles()
            if (entries == null) return
            Arrays.sort<File?>(entries, Comparator.comparingLong<File> { it.lastModified() })
            var total: Long = 0
            for (entry: File in entries) total += entry.length()
            for (entry: File in entries) {
                if (total <= CinemaRequests.BYTES) break
                val size: Long = entry.length()
                if (entry.delete()) total -= size
            }
        } finally {
            java.nio.file.Files
                .deleteIfExists(temp)
        }
    }

    companion object {
        @JvmField val DAY: Long =
            java.util.concurrent.TimeUnit.DAYS
                .toMillis(1)
        const val QUOTA: Int = 200
        private val BYTES = 6L * 1024 * 1024
        private var shared: CinemaRequests? = null

        @Synchronized
        fun shared(
            cache: java.nio.file.Path,
            files: java.nio.file.Path,
        ): CinemaRequests {
            if (CinemaRequests.shared == null) {
                CinemaRequests.shared =
                    CinemaRequests(
                        cache.resolve("cinema-public-v1"),
                        files.resolve("cinema-budget-v1"),
                        LongSupplier { java.lang.System.currentTimeMillis() },
                    )
            }
            return CinemaRequests.shared!!
        }

        @Throws(IOException::class)
        private fun read(file: java.nio.file.Path?): String =
            String(
                java.nio.file.Files
                    .readAllBytes(file),
                StandardCharsets.UTF_8,
            )

        @Throws(IOException::class)
        private fun replace(
            from: java.nio.file.Path?,
            to: java.nio.file.Path?,
        ) {
            java.nio.file.Files
                .move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }

        private fun hash(url: String): String {
            try {
                val digest: ByteArray =
                    MessageDigest.getInstance("SHA-256").digest(url.toByteArray(StandardCharsets.UTF_8))
                val key: java.lang.StringBuilder = java.lang.StringBuilder(64)
                for (b: Byte in digest) {
                    key
                        .append(java.lang.Character.forDigit((b.toInt() and 0xff) ushr 4, 16))
                        .append(java.lang.Character.forDigit(b.toInt() and 0xf, 16))
                }
                return key.toString()
            } catch (missing: NoSuchAlgorithmException) {
                throw java.lang.AssertionError(missing)
            }
        }
    }
}
