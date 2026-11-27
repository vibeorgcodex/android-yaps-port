package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.ViewGroup;
import android.widget.EditText;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URL;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.HttpsURLConnection;

/** Exercises the Android search screen against deterministic responses at its normal HTTPS call boundary. */
final class SearchProviderChecks {
    private static final String TEST_KINO_KEY = "qa-search-placeholder";
    private static final String TEST_BOOKS_KEY = "qa-books-placeholder";
    private static final String FILM_ID = "movie:kp-901876401";
    private static final String BOOK_ID = "book:gb-qaVolumeA";
    private static final String FILM = "{\"docs\":[{\"id\":901876401,\"name\":\"Каталожный фильм QA\"}],\"pages\":1}";
    private static final String BOOK = "{\"items\":[{\"id\":\"qaVolumeA\",\"volumeInfo\":{\"title\":\"Каталожная книга QA\"}}],\"totalItems\":1}";
    private static final String STATE = "qa_search_providers";

    static String run(Instrumentation runner, MainActivity host) {
        CountDownLatch delayedMusic = new CountDownLatch(1);
        AtomicInteger films = new AtomicInteger(), books = new AtomicInteger(), misrouted = new AtomicInteger();
        String bundledKino = host.getString(R.string.poiskkino_search_token);
        String bundledBooks = host.getString(R.string.google_books_build_key);
        String cinemaKey = bundledKino.isEmpty() ? TEST_KINO_KEY : bundledKino;
        String booksKey = bundledBooks.isEmpty() ? TEST_BOOKS_KEY : bundledBooks;
        URL.setURLStreamHandlerFactory(protocol -> !"https".equals(protocol) ? null : new URLStreamHandler() {
            @Override protected HttpsURLConnection openConnection(URL url) {
                return new HttpsURLConnection(url) {
                    @Override public void disconnect() {}
                    @Override public boolean usingProxy() { return false; }
                    @Override public void connect() {}
                    @Override public String getCipherSuite() { return "fixture"; }
                    @Override public Certificate[] getLocalCertificates() { return null; }
                    @Override public Certificate[] getServerCertificates() { return new Certificate[0]; }

                    @Override public int getResponseCode() {
                        if (url.getHost().equals("api.poiskkino.dev") && url.getPath().equals("/v1.4/movie/search")) {
                            if (!cinemaKey.equals(getRequestProperty("X-API-KEY"))
                                    || getRequestProperty("X-Goog-Api-Key") != null || !url.getQuery().contains("page=1"))
                                return 401;
                            films.incrementAndGet();
                            return 200;
                        }
                        if (url.getHost().equals("www.googleapis.com") && url.getPath().equals("/books/v1/volumes")) {
                            if (!booksKey.equals(getRequestProperty("X-Goog-Api-Key"))
                                    || getRequestProperty("X-API-KEY") != null || url.getQuery().contains("key=")
                                    || !url.getQuery().contains("startIndex=0") || url.getQuery().contains("langRestrict="))
                                return 400;
                            books.incrementAndGet();
                            return 200;
                        }
                        if (getRequestProperty("X-Goog-Api-Key") != null || getRequestProperty("X-API-KEY") != null)
                            misrouted.incrementAndGet();
                        if (url.getHost().equals("api.deezer.com") && url.getPath().equals("/search/track")) {
                            try { delayedMusic.await(12, TimeUnit.SECONDS); }
                            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                        }
                        return 503;
                    }

                    @Override public InputStream getInputStream() {
                        String payload = url.getHost().equals("api.poiskkino.dev") ? FILM : BOOK;
                        return new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
        SharedPreferences preferences = host.getSharedPreferences(STATE, Context.MODE_PRIVATE);
        SharedPreferences.Editor keys = preferences.edit().clear();
        if (bundledKino.isEmpty()) keys.putString("kinopoisk", TEST_KINO_KEY);
        if (bundledBooks.isEmpty()) keys.putString("googleBooks", TEST_BOOKS_KEY);
        keys.commit();
        Catalog catalog = new Catalog(host, preferences);
        String term = "Каталожный " + Long.toHexString(SystemClock.uptimeMillis());
        if (!catalog.searchLocal(term).isEmpty()) throw new AssertionError("Provider probe accidentally matched a bundled item");
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            runner.runOnMainSync(() -> {
                ViewGroup content = host.findViewById(R.id.main_content);
                SearchView search = new SearchView(host, catalog, new SearchRecents(preferences), worker,
                        content.getChildAt(0), 0, host::onBackPressed, host::playSearchResult);
                host.push(search);
                EditText query = search.findViewById(R.id.search_query);
                query.setText(term);
            });
            long deadline = SystemClock.uptimeMillis() + 10_000;
            while (SystemClock.uptimeMillis() < deadline) {
                if (PersonalCatalogChecks.ui(runner, () -> host.findViewById(R.id.main_content).findViewWithTag(FILM_ID) != null
                        && host.findViewById(R.id.main_content).findViewWithTag(BOOK_ID) != null)) {
                    if (delayedMusic.getCount() == 0 || films.get() != 1 || books.get() != 1 || misrouted.get() != 0)
                        throw new AssertionError("The cards did not come from one request to each selected provider");
                    return "Both non-bundled titles reached the UI before the unrelated music request finished."
                            + " Verified separate HTTPS key headers, paging and the Google volume without a cover.";
                }
                SystemClock.sleep(50);
            }
            throw new AssertionError("Provider results absent before the delayed music response. Film/Book HTTP requests "
                    + films.get() + "/" + books.get());
        } finally {
            delayedMusic.countDown();
            worker.shutdownNow();
            preferences.edit().clear().commit();
        }
    }

    private SearchProviderChecks() {}
}
