package org.vibeorg.yaps;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Import the documented public-user votes page. Only complete results reach the confirmation dialog. */
final class KinopoiskProfileVotes {
    private static final Pattern NUMBER = Pattern.compile("[1-9][0-9]{0,9}");
    private static final Pattern PROFILE = Pattern.compile(
            "(?i)^https?://(?:www\\.)?kinopoisk\\.ru/user/([1-9][0-9]{0,9})(?:/(?:votes|movies(?:/voted-watched)?))?/?(?:[?#].*)?$");
    // The upstream contract exposes about 1,500 recent ratings in pages of at most 20.
    static final int PAGE_LIMIT = 75;

    interface Pages {
        JSONObject get(String profileId, int page) throws IOException, JSONException;
    }

    static String id(String input) {
        String value = input == null ? "" : input.trim();
        if (NUMBER.matcher(value).matches()) return value;
        Matcher link = PROFILE.matcher(value);
        return link.matches() ? link.group(1) : "";
    }

    static KinopoiskImport.Preview load(String profileId, Pages source, IntConsumer progress)
            throws IOException, JSONException, InterruptedException {
        if (!NUMBER.matcher(profileId).matches()) throw new IOException("Проверьте номер профиля Кинопоиска");
        KinopoiskImport.Preview preview = new KinopoiskImport.Preview();
        int lastPage = PAGE_LIMIT;
        for (int page = 1; page <= lastPage; page++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            progress.accept(page);
            JSONObject response = source.get(profileId, page);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            int total = response.getInt("total"), pages = response.getInt("totalPages");
            JSONArray votes = response.getJSONArray("items");
            if (total < 0 || pages < 0 || (total > 0 && pages == 0) || votes.length() > 20
                    || (total == 0 && votes.length() > 0) || (total > 0 && votes.length() == 0)) {
                throw new IOException("Ответ об оценках изменился. Повторите загрузку");
            }
            if (pages > PAGE_LIMIT || total > PAGE_LIMIT * 20) preview.limitedProfile = true;
            lastPage = Math.min(lastPage, pages);
            int initialCount = preview.rows.size(), skippedBefore = preview.skipped;
            for (int i = 0; i < votes.length(); i++) {
                JSONObject vote = votes.optJSONObject(i);
                String filmId = vote == null ? "" : value(vote, "kinopoiskId");
                String score = vote == null ? "" : value(vote, "userRating");
                int rating = score.matches("10|[1-9]") ? Integer.parseInt(score) : 0;
                String name = vote == null ? "" : value(vote, "nameRu", "nameEn", "nameOriginal");
                if (!NUMBER.matcher(filmId).matches() || rating < 1 || rating > 10 || name.isEmpty() || name.length() > 512) {
                    preview.skipped++;
                    continue;
                }
                String kind = vote.optString("type");
                boolean series = "TV_SERIES".equals(kind) || "MINI_SERIES".equals(kind) || "TV_SHOW".equals(kind);
                preview.rows.putIfAbsent(filmId, new KinopoiskImport.Row(filmId, series ? "series" : "movie",
                        name, value(vote, "year"), rating));
            }
            if (page > 1 && votes.length() > 0 && initialCount == preview.rows.size() && preview.skipped == skippedBefore) {
                throw new IOException("Сервис повторил страницу. Повторите загрузку позже");
            }
        }
        if (preview.rows.isEmpty()) throw new IOException("В этом профиле нет доступных публичных оценок");
        return preview;
    }

    private static String value(JSONObject row, String... names) {
        for (String name : names) {
            if (!row.isNull(name)) {
                String value = row.optString(name).trim();
                if (!value.isEmpty()) return value;
            }
        }
        return "";
    }

    static String statusMessage(int status) {
        switch (status) {
            case 401: return "Провайдер отклонил API-ключ. Проверьте его в онлайн-каталогах";
            case 402: return "Лимит запросов этого API-ключа исчерпан";
            case 403: return "Провайдер не разрешил доступ к оценкам этого профиля";
            case 404: return "Провайдер не нашёл профиль или его публичные оценки";
            case 429: return "Слишком много запросов. Повторите загрузку позже";
            default: return "Провайдер оценок вернул ошибку HTTP " + status;
        }
    }

    private KinopoiskProfileVotes() {}
}
