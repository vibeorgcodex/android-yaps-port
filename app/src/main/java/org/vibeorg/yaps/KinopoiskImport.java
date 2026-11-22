package org.vibeorg.yaps;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads a locally supplied ratings/watchlist CSV or a legacy Kinopoisk HTML table saved as .xls. */
final class KinopoiskImport {
    static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,9}");
    private static final Pattern YEAR = Pattern.compile("(?<![0-9])((?:18|19|20)[0-9]{2})(?![0-9])");
    private static final Pattern LINK = Pattern.compile(
            "(?i)(?:https?://(?:www\\.)?kinopoisk\\.ru|(?<=['\"]))/((?:film|series))/(\\d{1,10})(?![0-9])");
    private static final Pattern TR = Pattern.compile("(?is)<tr\\b[^>]*>(.*?)</tr\\s*>");
    private static final Pattern CELL = Pattern.compile("(?is)<t[dh]\\b[^>]*>(.*?)</t[dh]\\s*>");
    private static final Pattern MARKUP = Pattern.compile("<[^>]{0,512}>");

    static final class Row {
        final String id, type, title, year;
        final int rating;
        Row(String id, String type, String title, String year, int rating) {
            this.id = id;
            this.type = type;
            this.title = title;
            this.year = year;
            this.rating = rating;
        }
    }

    static final class Preview {
        final LinkedHashMap<String, Row> rows = new LinkedHashMap<>();
        int skipped;
        boolean limitedProfile;
        int rated() {
            int result = 0;
            for (Row row : rows.values()) if (row.rating > 0) result++;
            return result;
        }
        private void add(Row row) {
            if (row == null || row.title.isEmpty() || row.title.length() > 512 || !ID.matcher(row.id).matches()) {
                skipped++;
                return;
            }
            Row previous = rows.get(row.id);
            if (previous == null || row.rating > 0) rows.put(row.id, row);
        }
    }

    static Preview read(InputStream stream, List<Catalog.Item> catalog) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(8192);
        byte[] buffer = new byte[8192];
        int count;
        while ((count = stream.read(buffer)) != -1) {
            if (bytes.size() + count > MAX_BYTES) throw new IOException("Размер файла превышает 4 МБ");
            bytes.write(buffer, 0, count);
        }
        byte[] raw = bytes.toByteArray();
        String value;
        if (raw.length >= 2 && ((raw[0] == -1 && raw[1] == -2) || (raw[0] == -2 && raw[1] == -1))) {
            value = new String(raw, StandardCharsets.UTF_16);
        } else {
            try {
                value = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
            } catch (CharacterCodingException legacy) {
                value = new String(raw, Charset.forName("windows-1251"));
            }
        }
        value = value.replaceFirst("^\\uFEFF", "").trim();
        Preview preview = value.startsWith("<") ? html(value, catalog) : csv(value);
        if (preview.rows.isEmpty()) throw new IOException("Подходящих фильмов или сериалов в файле нет");
        return preview;
    }

    private static Preview csv(String source) throws IOException {
        int lineEnd = source.indexOf('\n');
        String first = source.substring(0, lineEnd < 0 ? source.length() : lineEnd);
        char delimiter = first.contains(";") ? ';' : ',';
        Preview preview = new Preview();
        List<String> fields = new ArrayList<>();
        Map<String, Integer> header = new HashMap<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false, closed = false;
        for (int i = 0; i <= source.length(); i++) {
            boolean end = i == source.length();
            char ch = end ? '\n' : source.charAt(i);
            if (quoted) {
                if (end) throw new IOException("В CSV не закрыты кавычки");
                if (ch != '"') field.append(ch);
                else if (i + 1 < source.length() && source.charAt(i + 1) == '"') {
                    field.append('"');
                    i++;
                } else {
                    quoted = false;
                    closed = true;
                }
            } else if (ch == delimiter || ch == '\n' || ch == '\r') {
                fields.add(field.toString().trim());
                if (fields.size() > 128) throw new IOException("Слишком много колонок в CSV");
                field.setLength(0);
                closed = false;
                if (ch == delimiter) continue;
                if (ch == '\r' && i + 1 < source.length() && source.charAt(i + 1) == '\n') i++;
                if (header.isEmpty()) {
                    for (int col = 0; col < fields.size(); col++) header.put(fields.get(col).toLowerCase(Locale.ROOT), col);
                    if (!header.containsKey("film_id") || !header.containsKey("title_ru")) {
                        throw new IOException("Нужен CSV с колонками film_id и title_ru или таблица Кинопоиска");
                    }
                } else if (fields.size() != 1 || !fields.get(0).isEmpty()) {
                    String score = get(fields, header, "my_rating");
                    int rating = parseRating(score);
                    if (header.containsKey("my_rating") && rating == 0) preview.skipped++;
                    else {
                        String type = get(fields, header, "type").toLowerCase(Locale.ROOT);
                        boolean series = type.contains("series") || type.contains("сериал") || type.equals("show");
                        String url = get(fields, header, "url");
                        preview.add(new Row(get(fields, header, "film_id"), series || url.contains("/series/") ? "series" : "movie",
                                get(fields, header, "title_ru"), year(get(fields, header, "year")), rating));
                    }
                }
                fields.clear();
            } else if (ch == '"' && field.length() == 0 && !closed) {
                quoted = true;
            } else {
                if (closed && !Character.isWhitespace(ch)) throw new IOException("Некорректные кавычки в CSV");
                field.append(ch);
            }
        }
        return preview;
    }

    private static String get(List<String> row, Map<String, Integer> header, String key) {
        Integer col = header.get(key);
        return col == null || col >= row.size() ? "" : row.get(col);
    }

    private static int parseRating(String value) {
        return value.matches("(?:10|[1-9])") ? Integer.parseInt(value) : 0;
    }

    private static String year(String value) {
        Matcher number = YEAR.matcher(value);
        return number.find() ? number.group(1) : "";
    }

    private static String plain(String html) {
        return MARKUP.matcher(html).replaceAll("").replace("&nbsp;", " ").replace("&#160;", " ")
                .replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").trim();
    }

    private static Preview html(String source, List<Catalog.Item> catalog) throws IOException {
        Preview preview = new Preview();
        Matcher rows = TR.matcher(source);
        boolean header = false;
        Map<String, Catalog.Item> byTitle = new HashMap<>();
        for (Catalog.Item item : catalog) {
            if (!item.id.matches("kp-[1-9][0-9]{0,9}") || !("movie".equals(item.type) || "series".equals(item.type))) continue;
            String key = Catalog.normalize(item.title) + "/" + year(item.subtitle);
            if (byTitle.containsKey(key)) byTitle.put(key, null);
            else byTitle.put(key, item);
        }
        while (rows.find()) {
            List<String> cells = new ArrayList<>();
            Matcher cell = CELL.matcher(rows.group(1));
            while (cell.find() && cells.size() < 32) cells.add(cell.group(1));
            if (cells.size() < 10) continue;
            if (!header) {
                String labels = Catalog.normalize(plain(String.join(" ", cells)));
                header = labels.contains("год") && (labels.contains("название") || labels.contains("фильм"))
                        && (labels.contains("оценка") || labels.contains("рейтинг"));
                continue;
            }
            String title = plain(cells.get(0));
            String released = year(plain(cells.get(2)));
            int rating = parseRating(plain(cells.get(9)));
            Matcher link = LINK.matcher(cells.get(0));
            if (link.find()) {
                preview.add(new Row(link.group(2), "series".equalsIgnoreCase(link.group(1)) ? "series" : "movie",
                        title, released, rating));
            } else {
                Catalog.Item known = byTitle.get(Catalog.normalize(title) + "/" + released);
                if (known == null || released.isEmpty()) preview.skipped++;
                else preview.add(new Row(known.id.substring(3), known.type, title, released, rating));
            }
        }
        if (!header) throw new IOException("Таблица с названием, годом и оценкой не найдена");
        return preview;
    }

    private KinopoiskImport() {}
}
