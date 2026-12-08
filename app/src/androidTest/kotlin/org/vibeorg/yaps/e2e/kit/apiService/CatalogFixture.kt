package org.vibeorg.yaps.e2e.kit.apiService

import dagger.Binds
import dagger.Module
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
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
import org.vibeorg.yaps.Catalog
import org.vibeorg.yaps.CatalogTransportModule
import org.vibeorg.yaps.e2e.kit.data.Assets
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock
import javax.inject.Inject
import javax.inject.Singleton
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
        url: HttpUrl,
        headers: Map<String, String>,
    ): String =
        lifecycle.read {
            if (closed) throw Catalog.StatusFailure(503)
            val endpoint = server.url(url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: ""))
            val request =
                okhttp3.Request
                    .Builder()
                    .url(endpoint)
                    .header("X-Fixture-Host", url.host)
            headers.forEach { (name, value) -> request.header(name, value) }
            client.newCall(request.build()).execute().use { reply ->
                if (!reply.isSuccessful) throw Catalog.StatusFailure(reply.code)
                Catalog.readAll(checkNotNull(reply.body).byteStream())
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

@Singleton
internal class FixtureCatalogTransport
    @Inject
    constructor() : Catalog.Transport {
        @Volatile
        var fixture: CatalogFixture? = null

        override fun fetch(
            endpoint: String,
            headers: Map<String, String>,
        ): String {
            val active = fixture ?: throw Catalog.StatusFailure(503)
            return active.request(endpoint.toHttpUrl(), headers)
        }
    }

@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [CatalogTransportModule::class])
internal interface FixtureCatalogModule {
    @Binds
    fun transport(implementation: FixtureCatalogTransport): Catalog.Transport
}
