package org.vibeorg.yaps.e2e.kit.apiService

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.vibeorg.yaps.e2e.kit.data.Assets
import org.vibeorg.yaps.e2e.kit.models.TestProfile
import javax.inject.Inject

internal class TestApiService
    @Inject
    constructor(
        private val transport: FixtureCatalogTransport,
    ) {
        private val context = InstrumentationRegistry.getInstrumentation().targetContext

        fun createUserByType(profile: TestProfile) {
            clear()
            if (profile == TestProfile.CLEAN_DEMO) {
                val mode = context.getSharedPreferences("regression_app_mode", Context.MODE_PRIVATE)
                mode
                    .edit()
                    .putBoolean("demo", true)
                    .putLong("generation", 1)
                    .commit()
            }
        }

        fun catalog(searchHitTerm: String? = null): CatalogFixture =
            CatalogFixture(searchHitTerm).also {
                context
                    .getSharedPreferences("regression_catalog_providers", Context.MODE_PRIVATE)
                    .edit()
                    .putString("kinopoisk", Assets.KINO_KEY)
                    .putString("googleBooks", Assets.BOOKS_KEY)
                    .commit()
                transport.fixture = it
            }

        fun clear() {
            val fixture = transport.fixture
            transport.fixture = null
            fixture?.close()
            for (base in listOf(
                "app_mode",
                "library",
                "interface",
                "reader",
                "developer",
                "media_positions",
                "catalog_providers",
                "yaps.home",
            )) {
                context.deleteSharedPreferences("regression_$base")
                context.deleteSharedPreferences("regression_demo_1_$base")
            }
        }
    }
