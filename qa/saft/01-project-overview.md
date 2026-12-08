# 01. Обзор проекта

Автоматизация регрессии «Прото Плюс» проверяет реальные сценарии Android-прототипа перед выпуском обычного APK и двух демосборок. Проверки жестов, геометрии, медиа, импорта витрин и нагрузки сохраняются в общей матрице GitHub Actions.

## Стек и слои

| Слой | Контракт |
| --- | --- |
| Сценарии | Kotlin и JUnit4. Классы в `app/src/androidTest/kotlin/org/vibeorg/yaps/e2e/scenario/` наследуются от `BaseScenario`. `BaseRule` объединяет правила Hilt, JUnit TestName и Compose. |
| Экран и компоненты | Kaspresso, Kakao, Espresso, UI Automator и Compose Test. Screen Objects находятся в `screen/`. Общие компоненты находятся в `screen/element/`. |
| Подготовка | `kit/data` хранит профили и фикстуры, `kit/models` — типы данных, `kit/apiService` — подготовку профиля и локальные HTTPS-ответы. Hilt подменяет транспорт каталогов в тестовом графе. |
| Запуск и отчёт | Gradle, Marathon, Allure и ktlint. Локальный реестр связывает `@EndToEnd` с проверяемыми сценариями. |
| Численные проверки | Существующие host-проверки и `LibraryChecks` измеряют геометрию, кадры, загрузку, импорт, медиаданные и поведение релизных APK. |

Kotlin 2.2.21, AGP 8.13.2 и Gradle 8.13 собираются на JDK 21. UI-стек включает Kaspresso 1.6.1, Kakao 3.7.0, UI Automator 2.3.0 и Compose 1.9.4. Для фикстур используются OkHttp 4.12.0 и Hilt 2.57.2. Отчёт строят Allure Kotlin 2.4.0 и Allure CLI 2.35.1. Запуск планирует Marathon 0.7.6. Форматирование проверяет ktlint 1.8.0.

## Границы прототипа

Код приложения находится в `app/src/main/kotlin/org/vibeorg/yaps`. Модуль сборки — `:app`. Корневая композиция `AppContent` отображает активный маршрут. Заставка, пункты меню и пустые состояния поиска и коллекции используют общие компоненты Compose. Поверхности с собственными жестами, размытием и видео подключаются через Android View interop. В тестах View проверяются через ресурсные ID, Compose-узлы — через `testTag`. Русский текст проверяется через `LanguageText`.

В приложении Hilt предоставляет OkHttp для каталогов. Профили прототипа и локальные HTTPS-фикстуры заменяют сервисное создание подписки и вызовы закрытого бэкенда в E2E. TestPalm заменён локальным реестром ID. Реальные Passport WebView, подписки, SAFT GraphQL, Remote Config, игры и арабский RTL отсутствуют в прототипе. UI Automator проверяет системные действия, доступные в текущем приложении.

[Гайд по тестам](05-test-creation-guide.md) · [Метрики и прогресс](GOALS.md) · [Существующие проверки](../README.md)

## Команды

Запуск требует JDK 21, Android SDK 36 и подключённый тестовый эмулятор с Android API 26 или новее. Marathon может переустановить приложение на подключённых устройствах. Три пользовательских APK собираются текущими задачами Gradle. Для Marathon и Allure Gradle скачивает CLI с фиксированными версиями и проверяет SHA‑256.

```sh
./gradlew :app:assembleStandardRelease :app:assembleDemoPlusRelease :app:assembleDemoLikesRelease
./gradlew :app:ktlintCheck
./gradlew :app:ktlintFormat
./gradlew :app:verifyHomeParity :app:verifyCatalogContracts
python3 qa/saft/check_registry.py --require-kotlin-app
./gradlew -PyapsE2e :app:marathonDebugAndroidTest
./gradlew -PyapsE2e :app:marathonDebugAndroidTest -Pmarathon.filtering.allowlist.fully-qualified-class-name=org.vibeorg.yaps.e2e.scenario.DiscoveryScenarios
./gradlew -PyapsE2e :app:marathonDebugAndroidTest '-Pmarathon.filtering.allowlist.fully-qualified-test-name=org.vibeorg.yaps.e2e.scenario.DiscoveryScenarios#swipeMix'
./gradlew :app:allureReport
./gradlew :app:allureServe
```

JVM-проверки используют скомпилированные классы приложения и тестовую реализацию JSON. Скрипты `qa/check-home.sh` и `qa/check-catalog.sh` также проверяют ресурсы, которые входят в сборку.

Для трёх последовательных запусков без переустановки сначала собери `./gradlew -PyapsE2e :app:assembleStandardDebug :app:assembleStandardDebugAndroidTest` и установи оба APK. Флаг выбирает раннер и пакет тестов `org.vibeorg.yaps.e2e`. Обычная задача `assembleStandardDebugAndroidTest` выпускает пакет `org.vibeorg.yaps.test` для `LibraryChecks`. Затем выполни `python3 qa/saft/repeat.py --output build/e2e-repeated`. Сводка сохраняется в `summary.json`, сырой Allure — в каждом `run-N/allure.tar`.
