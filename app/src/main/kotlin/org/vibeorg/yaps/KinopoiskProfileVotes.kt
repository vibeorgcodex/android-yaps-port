package org.vibeorg.yaps

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.vibeorg.yaps.KinopoiskImport.Preview
import org.vibeorg.yaps.KinopoiskProfileVotes.Pages
import java.io.IOException
import java.util.function.IntConsumer
import java.util.regex.Matcher

/** Import the documented public-user votes page. Only complete results reach the confirmation dialog.  */
internal object KinopoiskProfileVotes {
    private val NUMBER: java.util.regex.Pattern =
        java.util.regex.Pattern
            .compile("[1-9][0-9]{0,9}")
    private val PROFILE: java.util.regex.Pattern =
        java.util.regex.Pattern.compile(
            "(?i)^https?://(?:www\\.)?kinopoisk\\.ru/user/([1-9][0-9]{0,9})(?:/(?:votes|movies(?:/voted-watched)?))?/?(?:[?#].*)?$",
        )

    // The upstream contract exposes about 1,500 recent ratings in pages of at most 20.
    const val PAGE_LIMIT: Int = 75

    @JvmStatic fun id(input: String?): String? {
        val value: String = if (input == null) "" else input.trim { it <= ' ' }
        if (KinopoiskProfileVotes.NUMBER.matcher(value).matches()) return value
        val link: Matcher = KinopoiskProfileVotes.PROFILE.matcher(value)
        return if (link.matches()) link.group(1) else ""
    }

    @JvmStatic
    @Throws(IOException::class, JSONException::class, java.lang.InterruptedException::class)
    fun load(
        profileId: String,
        source: Pages,
        progress: IntConsumer,
    ): Preview {
        if (!KinopoiskProfileVotes.NUMBER
                .matcher(profileId)
                .matches()
        ) {
            throw IOException("Проверьте номер профиля Кинопоиска")
        }
        val preview: Preview = Preview()
        var lastPage: Int = KinopoiskProfileVotes.PAGE_LIMIT
        var page: Int = 1
        while (page <= lastPage) {
            if (java.lang.Thread
                    .currentThread()
                    .isInterrupted()
            ) {
                throw java.lang.InterruptedException()
            }
            progress.accept(page)
            val response: JSONObject = source.get(profileId, page)
            if (java.lang.Thread
                    .currentThread()
                    .isInterrupted()
            ) {
                throw java.lang.InterruptedException()
            }
            val total: Int = response.getInt("total")
            val pages: Int = response.getInt("totalPages")
            val votes: JSONArray = response.getJSONArray("items")
            if (total < 0 || pages < 0 || (total > 0 && pages == 0) || votes.length() > 20 || (total == 0 && votes.length() > 0) ||
                (total > 0 && votes.length() == 0)
            ) {
                throw IOException("Ответ об оценках изменился. Повторите загрузку")
            }
            if (pages > KinopoiskProfileVotes.PAGE_LIMIT || total > KinopoiskProfileVotes.PAGE_LIMIT * 20) {
                preview.limitedProfile =
                    true
            }
            lastPage = kotlin.math.min(lastPage, pages)
            val initialCount: Int = preview.rows.size
            val skippedBefore: Int = preview.skipped
            for (i: Int in 0..<votes.length()) {
                val vote: JSONObject? = votes.optJSONObject(i)
                val filmId: String = if (vote == null) "" else KinopoiskProfileVotes.value(vote, "kinopoiskId")
                val score: String = if (vote == null) "" else KinopoiskProfileVotes.value(vote, "userRating")
                val rating: Int = if (score.matches("10|[1-9]".toRegex())) score.toInt() else 0
                val name: String =
                    if (vote == null) "" else KinopoiskProfileVotes.value(vote, "nameRu", "nameEn", "nameOriginal")
                if (!KinopoiskProfileVotes.NUMBER
                        .matcher(filmId)
                        .matches() || rating < 1 || rating > 10 || name.isEmpty() || name.length > 512
                ) {
                    preview.skipped++
                    continue
                }
                val kind: String = vote!!.optString("type")
                val series: Boolean = "TV_SERIES" == kind || "MINI_SERIES" == kind || "TV_SHOW" == kind
                preview.rows.putIfAbsent(
                    filmId,
                    KinopoiskImport.Row(
                        filmId,
                        if (series) "series" else "movie",
                        name,
                        KinopoiskProfileVotes.value(vote, "year"),
                        rating,
                    ),
                )
            }
            if (page > 1 && votes.length() > 0 && initialCount == preview.rows.size && preview.skipped == skippedBefore) {
                throw IOException("Сервис повторил страницу. Повторите загрузку позже")
            }
            page++
        }
        if (preview.rows.isEmpty()) throw IOException("В этом профиле нет доступных публичных оценок")
        return preview
    }

    private fun value(
        row: JSONObject,
        vararg names: String?,
    ): String {
        for (name: String? in names) {
            if (!row.isNull(name)) {
                val value: String = row.optString(name).trim { it <= ' ' }
                if (!value.isEmpty()) return value
            }
        }
        return ""
    }

    @JvmStatic fun statusMessage(status: Int): String {
        when (status) {
            401 -> return "Провайдер отклонил API-ключ. Проверьте его в онлайн-каталогах"
            402 -> return "Лимит запросов этого API-ключа исчерпан"
            403 -> return "Провайдер не разрешил доступ к оценкам этого профиля"
            404 -> return "Провайдер не нашёл профиль или его публичные оценки"
            429 -> return "Слишком много запросов. Повторите загрузку позже"
            else -> return "Провайдер оценок вернул ошибку HTTP " + status
        }
    }

    internal fun interface Pages {
        @Throws(IOException::class, JSONException::class)
        fun get(
            profileId: String?,
            page: Int,
        ): JSONObject
    }
}
