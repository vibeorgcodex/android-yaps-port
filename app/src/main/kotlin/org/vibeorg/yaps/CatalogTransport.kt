package org.vibeorg.yaps

import android.content.Context
import android.content.SharedPreferences
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

internal class CatalogFactory
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val transport: Catalog.Transport,
    ) {
        fun create(
            providers: SharedPreferences,
            allowPersonal: Boolean,
        ): Catalog = Catalog(context, providers, allowPersonal, transport)
    }

@Singleton
internal class OkHttpCatalogTransport
    @Inject
    constructor() : Catalog.Transport {
        private val client =
            OkHttpClient
                .Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(4000, TimeUnit.MILLISECONDS)
                .readTimeout(4500, TimeUnit.MILLISECONDS)
                .build()

        override fun fetch(
            endpoint: String,
            headers: Map<String, String>,
        ): String {
            val request = Request.Builder().url(endpoint)
            headers.forEach { (name, value) -> request.header(name, value) }
            return client.newCall(request.build()).execute().use { response ->
                if (!response.isSuccessful) throw Catalog.StatusFailure(response.code)
                val body = response.body ?: throw IOException("Empty catalog response")
                Catalog.readAll(body.byteStream())
            }
        }
    }

@Module
@InstallIn(SingletonComponent::class)
internal interface CatalogTransportModule {
    @Binds
    fun transport(implementation: OkHttpCatalogTransport): Catalog.Transport
}
