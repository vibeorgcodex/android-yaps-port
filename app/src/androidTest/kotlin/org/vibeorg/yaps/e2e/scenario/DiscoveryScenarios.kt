package org.vibeorg.yaps.e2e.scenario

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.vibeorg.yaps.e2e.BaseScenario
import org.vibeorg.yaps.e2e.framework.uiautomator.SystemNavigation
import org.vibeorg.yaps.e2e.framework.wrapped.expect
import org.vibeorg.yaps.e2e.kit.annotation.EndToEnd
import org.vibeorg.yaps.e2e.kit.models.TestProfile
import org.vibeorg.yaps.e2e.screen.BooksScreen
import org.vibeorg.yaps.e2e.screen.CollectionScreen
import org.vibeorg.yaps.e2e.screen.HomeScreen
import org.vibeorg.yaps.e2e.screen.MoviesScreen
import org.vibeorg.yaps.e2e.screen.MusicScreen
import org.vibeorg.yaps.e2e.screen.element.NavigationBar

@RunWith(AndroidJUnit4::class)
@dagger.hilt.android.testing.HiltAndroidTest
internal class DiscoveryScenarios : BaseScenario() {
    @Test
    @EndToEnd(id = 1001, title = "Главная / Свайп Mix-карусели")
    fun swipeMix() =
        scenario {
            expect("В центре видна обложка") { HomeScreen.promo.expectDisplayed() }
            val title = HomeScreen.promo.artworkDescription()
            step("Свайпнуть Mix влево") { HomeScreen.swipeMixLeft() }
            expect("Соседняя карточка встала в центр") {
                assertNotEquals(title, HomeScreen.promo.artworkDescription())
            }
        }

    @Test
    @EndToEnd(id = 1002, title = "Кино / Переход из промо в плеер")
    fun playMovieFromPromoBlock() =
        scenario {
            step("Открыть Кинопоиск") { NavigationBar.openCinema() }
            expect("В промо виден постер") { MoviesScreen.promo.expectDisplayed() }
            step("Открыть фильм") { MoviesScreen.promo.open() }
            expect("В карточке есть кнопка просмотра") { MoviesScreen.expectPreviewAction() }
            step("Начать просмотр") { MoviesScreen.playPreview() }
            expect("Открылся видеоплеер") { MoviesScreen.expectPlayer() }
            step("Нажать системную кнопку назад") { SystemNavigation.goBack() }
            expect("Вновь открыта карточка фильма") { MoviesScreen.expectPreviewAction() }
        }

    @Test
    @EndToEnd(id = 1003, title = "Музыка / Включение и пауза Моей волны")
    fun playAndPauseWave() =
        scenario {
            step("Открыть Музыку") { NavigationBar.openMusic() }
            expect("Волна ожидает запуска") { MusicScreen.expectPaused() }
            step("Запустить Мою волну") { MusicScreen.toggleWave() }
            expect("Доступна пауза") { MusicScreen.expectPlaying() }
            step("Остановить воспроизведение") { MusicScreen.toggleWave() }
            expect("Доступен повторный запуск") { MusicScreen.expectPaused() }
        }

    @Test
    @EndToEnd(id = 1004, title = "Книги / Читалка из промо")
    fun readBookFromPromo() =
        scenario {
            step("Открыть Книги") { NavigationBar.openBooks() }
            expect("В промо видна обложка книги") { BooksScreen.promo.expectDisplayed() }
            step("Открыть карточку книги") { BooksScreen.promo.open() }
            expect("В карточке есть кнопка чтения") { BooksScreen.expectBookDetails() }
            step("Открыть читалку") { BooksScreen.read() }
            expect("Читалка открылась") { BooksScreen.expectReader() }
        }

    @Test
    @EndToEnd(id = 1005, title = "Демо / Пустое Моё на первом запуске")
    fun startWithEmptyCollection() =
        scenario(TestProfile.CLEAN_DEMO) {
            expect("В истории ещё нет карточек") { HomeScreen.expectEmptyHistory() }
            step("Перейти в Моё") { NavigationBar.openCollection() }
            expect("Избранное показывает пустое состояние") { CollectionScreen.expectEmpty(baseRule.compose) }
        }
}
