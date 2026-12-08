package org.vibeorg.yaps.e2e.scenario

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.vibeorg.yaps.e2e.BaseScenario
import org.vibeorg.yaps.e2e.framework.wrapped.expect
import org.vibeorg.yaps.e2e.kit.annotation.EndToEnd
import org.vibeorg.yaps.e2e.kit.apiService.CatalogFixture
import org.vibeorg.yaps.e2e.kit.data.Assets
import org.vibeorg.yaps.e2e.screen.SearchScreen
import java.util.UUID

@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
internal class SearchScenarios : BaseScenario() {
    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    @Test
    @EndToEnd(id = 1006, title = "Поиск / Фильм и книга из внешних каталогов")
    fun findFilmAndBook() {
        // The film API caches by URL across processes. Each test must make a physical request.
        val query = "${Assets.QUERY} ${UUID.randomUUID().toString().take(8)}"
        lateinit var fixture: CatalogFixture
        scenario(arrange = { fixture = catalog(query) }) {
            step("Открыть поиск") { SearchScreen.open() }
            expect("Появилось поле запроса") { SearchScreen.expectQuery() }
            step("Ввести запрос из HTTP-сценария") { SearchScreen.type(query) }
            expect("Пришли карточки фильма и книги") {
                SearchScreen.expectResult(Assets.BOOK_ID, Assets.BOOK_TITLE)
                SearchScreen.expectResult(Assets.FILM_ID, Assets.FILM_TITLE)
            }
            expect("Провайдеры получили свои ключи только в заголовках") {
                fixture.expectSearchRequests(query)
            }
        }
    }

    @Test
    @EndToEnd(id = 1007, title = "Поиск / Пустая выдача")
    fun showEmptySearchResult() =
        scenario(arrange = { catalog() }) {
            step("Открыть поиск") { SearchScreen.open() }
            step("Ввести запрос без совпадений") { SearchScreen.type(Assets.NO_MATCH) }
            expect("Показано пустое состояние в Compose") { SearchScreen.expectEmpty(compose) }
        }
}
