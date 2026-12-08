package org.vibeorg.yaps.e2e.kit.apiService

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.vibeorg.yaps.e2e.kit.data.Assets
import java.net.URL
import java.net.URLStreamHandler
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.read
import kotlin.concurrent.write

internal class CatalogFixture(
    private val searchHitTerm: String?,
) : AutoCloseable {
    private val lifecycle = ReentrantReadWriteLock()
    private var closed = false
    private val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    private val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
    private val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
    private val client =
        OkHttpClient
            .Builder()
            .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
            // The catalogs use request/response semantics. HTTP/1.1 avoids the Android 8
            // Conscrypt race between an HTTP/2 reader and SSL shutdown during fixture teardown.
            .protocols(listOf(Protocol.HTTP_1_1))
            .callTimeout(5, TimeUnit.SECONDS)
            .build()

    private val calls = ConcurrentLinkedQueue<RecordedRequest>()

    val server =
        MockWebServer().apply {
            protocolNegotiationEnabled = false
            useHttps(serverCertificates.sslSocketFactory(), false)
            dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        calls.add(request)
                        val url = checkNotNull(request.requestUrl)
                        val host = request.getHeader("X-Fixture-Host")
                        val term = searchTerm(url)
                        val data =
                            when {
                                host == "api.poiskkino.dev" && url.encodedPath == "/v1.4/movie/search" -> {
                                    if (term != null && term == searchHitTerm) {
                                        """{"docs":[{"id":901876402,"name":"${Assets.FILM_TITLE}"}],"pages":1}"""
                                    } else {
                                        """{"docs":[],"pages":0}"""
                                    }
                                }

                                host == "www.googleapis.com" && url.encodedPath == "/books/v1/volumes" -> {
                                    if (term != null && term == searchHitTerm) {
                                        """{"items":[{"id":"qaAmberArchive","volumeInfo":{"title":"${Assets.BOOK_TITLE}"}}],"totalItems":1}"""
                                    } else {
                                        """{"items":[],"totalItems":0}"""
                                    }
                                }

                                else -> {
                                    """{"data":[],"total":0}"""
                                }
                            }
                        return MockResponse().addHeader("Content-Type", "application/json").setBody(data)
                    }
                }
            start()
        }

    fun request(
        url: URL,
        headers: Map<String, String>,
    ): Pair<Int, ByteArray> =
        lifecycle.read {
            if (closed) return@read 503 to ByteArray(0)
            val endpoint: HttpUrl = server.url(url.file)
            val request =
                okhttp3.Request
                    .Builder()
                    .url(endpoint)
                    .header("X-Fixture-Host", url.host)
            headers.forEach { (name, value) -> request.header(name, value) }
            client.newCall(request.build()).execute().use { reply ->
                reply.code to checkNotNull(reply.body).bytes()
            }
        }

    fun expectSearchRequests(term: String) {
        val books = searchRequest("www.googleapis.com", "/books/v1/volumes", term)
        val films = searchRequest("api.poiskkino.dev", "/v1.4/movie/search", term)
        assertEquals(Assets.BOOKS_KEY, books.getHeader("X-Goog-Api-Key"))
        assertEquals(Assets.KINO_KEY, films.getHeader("X-API-KEY"))
        assertNull(books.getHeader("X-API-KEY"))
        assertNull(films.getHeader("X-Goog-Api-Key"))
        assertNull(books.requestUrl?.queryParameter("key"))
        assertEquals("0", books.requestUrl?.queryParameter("startIndex"))
        assertEquals("1", films.requestUrl?.queryParameter("page"))
    }

    private fun searchTerm(url: HttpUrl?): String? = url?.queryParameter("q") ?: url?.queryParameter("query")

    private fun searchRequest(
        host: String,
        path: String,
        term: String,
    ): RecordedRequest {
        val providerCalls = calls.filter { it.getHeader("X-Fixture-Host") == host && it.requestUrl?.encodedPath == path }
        val matches = providerCalls.filter { searchTerm(it.requestUrl) == term }
        assertEquals("Requests for $host$path, observed query terms: ${providerCalls.map { searchTerm(it.requestUrl) }}", 1, matches.size)
        return matches.single()
    }

    override fun close() =
        lifecycle.write {
            if (closed) return@write
            closed = true
            client.connectionPool.evictAll()
            server.close()
            client.dispatcher.executorService.shutdown()
        }
}

/** Installed only in the E2E process. No production verifier, URL or TLS policy is changed. */
internal object CatalogTransport {
    @Volatile
    var fixture: CatalogFixture? = null

    fun install() {
        URL.setURLStreamHandlerFactory { protocol ->
            if (protocol != "https") return@setURLStreamHandlerFactory null
            object : URLStreamHandler() {
                override fun openConnection(url: URL): HttpsURLConnection {
                    val active = fixture
                    return object : HttpsURLConnection(url) {
                        private val headers = mutableMapOf<String, String>()
                        private val response by lazy {
                            if (active == null) 503 to ByteArray(0) else active.request(url, headers)
                        }

                        override fun setRequestProperty(
                            key: String,
                            value: String,
                        ) {
                            headers[key] = value
                        }

                        override fun getResponseCode() = response.first

                        override fun getInputStream() = response.second.inputStream()

                        override fun getErrorStream() = response.second.inputStream()

                        override fun connect() = Unit

                        override fun disconnect() = Unit

                        override fun getCipherSuite() = "fixture"

                        override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null

                        override fun getServerCertificates(): Array<java.security.cert.Certificate> = emptyArray()

                        override fun usingProxy() = false
                    }
                }
            }
        }
    }
}
