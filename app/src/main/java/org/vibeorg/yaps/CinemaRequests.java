package org.vibeorg.yaps;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Per-installation budget for actual Kinopoisk API calls. Only public catalog metadata enters the disk cache. */
final class CinemaRequests {
    interface Request { String get() throws IOException; }

    static final long DAY = TimeUnit.DAYS.toMillis(1);
    static final int QUOTA = 200;
    private static final long BYTES = 6L * 1024 * 1024;
    private static CinemaRequests shared;
    private final Path directory;
    private final Path ledger;
    private final LongSupplier clock;
    private final ConcurrentHashMap<String, FutureTask<String>> pending = new ConcurrentHashMap<>();

    static synchronized CinemaRequests shared(Path cache, Path files) {
        if (shared == null) shared = new CinemaRequests(cache.resolve("cinema-public-v1"), files.resolve("cinema-budget-v1"), System::currentTimeMillis);
        return shared;
    }

    CinemaRequests(Path directory, Path ledger, LongSupplier clock) {
        this.directory = directory;
        this.ledger = ledger;
        this.clock = clock;
    }

    String fetch(String url, Request network) throws IOException {
        String key = hash(url);
        Path file = directory.resolve(key);
        long age = file.toFile().isFile() ? clock.getAsLong() - file.toFile().lastModified() : Long.MAX_VALUE;
        long lifetime = url.contains("/search") || url.contains("?") ? DAY / 2 : 7 * DAY;
        if (age >= 0 && age < lifetime) {
            try { return read(file); }
            catch (IOException evicted) { /* Android may evict the cache at any time. */ }
        }
        FutureTask<String> owner = new FutureTask<>(() -> {
            try {
                if (Files.isRegularFile(file)) {
                    long currentAge = clock.getAsLong() - file.toFile().lastModified();
                    if (currentAge >= 0 && currentAge < lifetime) {
                        try { return read(file); } catch (IOException evicted) { /* fetch on miss */ }
                    }
                }
                String body = network.get();
                try { store(file, body); } catch (IOException fullCache) { /* return the successful response */ }
                return body;
            } catch (IOException failed) {
                if (age >= 0 && age < 30 * DAY) {
                    try { return read(file); } catch (IOException evicted) { failed.addSuppressed(evicted); }
                }
                throw failed;
            }
        });
        FutureTask<String> current = pending.putIfAbsent(key, owner);
        if (current == null) current = owner;
        try {
            if (current == owner) owner.run();
            return current.get();
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Cinema request cancelled");
        } catch (ExecutionException error) {
            Throwable cause = error.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            throw new IOException(cause);
        } finally {
            if (current == owner) pending.remove(key, owner);
        }
    }

    /** Called immediately before opening a metered connection, once per physical request including retries. */
    synchronized void reserve() throws IOException {
        long now = clock.getAsLong();
        ArrayDeque<Long> active = new ArrayDeque<>(QUOTA);
        if (Files.exists(ledger)) {
            try (DataInputStream in = new DataInputStream(Files.newInputStream(ledger))) {
                long length = Files.size(ledger);
                if (length % Long.BYTES != 0 || length > QUOTA * Long.BYTES) throw new IOException("Invalid cinema budget ledger");
                for (long i = 0; i < length; i += Long.BYTES) {
                    long stamp = in.readLong();
                    if (stamp > now - DAY) active.add(stamp);
                }
            }
        }
        if (active.size() >= QUOTA) throw new IOException("Достигнут суточный лимит каталога кино");
        active.add(now);
        Files.createDirectories(ledger.getParent());
        Path temp = Files.createTempFile(ledger.getParent(), "cinema-budget-", ".tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(temp))) {
                for (long stamp : active) out.writeLong(stamp);
            }
            replace(temp, ledger);
        } finally { Files.deleteIfExists(temp); }
    }

    private static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    private synchronized void store(Path file, String body) throws IOException {
        Files.createDirectories(directory);
        Path temp = Files.createTempFile(directory, ".write-", ".tmp");
        try {
            Files.write(temp, body.getBytes(StandardCharsets.UTF_8));
            replace(temp, file);
            Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(clock.getAsLong()));
            java.io.File[] entries = directory.toFile().listFiles();
            if (entries == null) return;
            Arrays.sort(entries, Comparator.comparingLong(java.io.File::lastModified));
            long total = 0;
            for (java.io.File entry : entries) total += entry.length();
            for (java.io.File entry : entries) {
                if (total <= BYTES) break;
                long size = entry.length();
                if (entry.delete()) total -= size;
            }
        } finally { Files.deleteIfExists(temp); }
    }

    private static void replace(Path from, Path to) throws IOException {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String hash(String url) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(url.getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder(64);
            for (byte b : digest) key.append(Character.forDigit((b & 0xff) >>> 4, 16)).append(Character.forDigit(b & 0xf, 16));
            return key.toString();
        } catch (NoSuchAlgorithmException missing) { throw new AssertionError(missing); }
    }
}
