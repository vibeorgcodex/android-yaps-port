package org.vibeorg.yaps;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class CinemaRequestsCheck {
    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("cinema-cache-test");
        try {
            Path cache = directory.resolve("cache"), ledger = directory.resolve("quota");
            AtomicLong now = new AtomicLong(1_800_000_000_000L);
            CinemaRequests store = new CinemaRequests(cache, ledger, now::get);
            AtomicInteger calls = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService workers = Executors.newFixedThreadPool(8);
            List<Future<String>> responses = new ArrayList<>();
            try {
                for (int i = 0; i < 16; i++) responses.add(workers.submit(() -> {
                    start.await();
                    return store.fetch("film/2360", () -> {
                        store.reserve();
                        calls.incrementAndGet();
                        return "Симба";
                    });
                }));
                start.countDown();
                for (Future<String> response : responses) if (!"Симба".equals(response.get())) throw new AssertionError();
            } finally { workers.shutdownNow(); }
            if (calls.get() != 1) throw new AssertionError("Parallel duplicate requests: " + calls);
            CinemaRequests restarted = new CinemaRequests(cache, ledger, now::get);
            if (!"Симба".equals(restarted.fetch("film/2360", () -> { throw new AssertionError("Lost on restart"); }))) throw new AssertionError();
            for (int i = 1; i < CinemaRequests.QUOTA; i++) restarted.reserve();
            try { restarted.reserve(); throw new AssertionError("Quota exceeded"); }
            catch (IOException limited) { if (!limited.getMessage().contains("лимит")) throw limited; }
            now.addAndGet(CinemaRequests.DAY);
            restarted.reserve();
            now.addAndGet(8 * CinemaRequests.DAY);
            String stale = restarted.fetch("film/2360", () -> { throw new IOException("Offline"); });
            if (!"Симба".equals(stale)) throw new AssertionError("No stale fallback");
            now.addAndGet(31 * CinemaRequests.DAY);
            try { restarted.fetch("film/2360", () -> { throw new IOException("Offline"); }); throw new AssertionError("Stale cache forever"); }
            catch (IOException expected) { if (!"Offline".equals(expected.getMessage())) throw expected; }
            System.out.println("Cinema cache retained 1 fetch across 16 concurrent callers and restart; rolling 200/day cap and stale expiry passed");
        } finally {
            try (java.util.stream.Stream<Path> files = Files.walk(directory)) {
                for (Path file : (Iterable<Path>) files.sorted(java.util.Comparator.reverseOrder())::iterator) Files.delete(file);
            }
        }
    }
}
