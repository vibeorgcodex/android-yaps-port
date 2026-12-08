package org.vibeorg.yaps

import org.vibeorg.yaps.KinopoiskImport.Preview
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.HashMap
import java.util.LinkedHashMap
import java.util.regex.Matcher

/** Reads a locally supplied ratings/watchlist CSV or a legacy Kinopoisk HTML table saved as .xls.  */
internal object KinopoiskImport {
    val MAX_BYTES: Int = 4 * 1024 * 1024
    private val ID: java.util.regex.Pattern =
        java.util.regex.Pattern
            .compile("[1-9][0-9]{0,9}")
    private val YEAR: java.util.regex.Pattern =
        java.util.regex.Pattern
            .compile("(?<![0-9])((?:18|19|20)[0-9]{2})(?![0-9])")
    private val LINK: java.util.regex.Pattern =
        java.util.regex.Pattern.compile(
            "(?i)(?:https?://(?:www\\.)?kinopoisk\\.ru|(?<=['\"]))/((?:film|series))/(\\d{1,10})(?![0-9])",
        )
    private val TR: java.util.regex.Pattern =
        java.util.regex.Pattern
            .compile("(?is)<tr\\b[^>]*>(.*?)</tr\\s*>")
    private val CELL: java.util.regex.Pattern =
        java.util.regex.Pattern
            .compile("(?is)<t[dh]\\b[^>]*>(.*?)</t[dh]\\s*>")
    private val MARKUP: java.util.regex.Pattern =
        java.util.regex.Pattern
            .compile("<[^>]{0,512}>")

    @JvmStatic
    @Throws(IOException::class)
    fun read(
        stream: InputStream,
        catalog: MutableList<Catalog.Item>,
    ): Preview {
        val bytes: ByteArrayOutputStream = ByteArrayOutputStream(8192)
        val buffer: ByteArray = ByteArray(8192)
        var count: Int
        while ((stream.read(buffer).also { count = it }) != -1) {
            if (bytes.size() + count > KinopoiskImport.MAX_BYTES) throw IOException("Размер файла превышает 4 МБ")
            bytes.write(buffer, 0, count)
        }
        val raw: ByteArray = bytes.toByteArray()
        var value: String?
        if (raw.size >= 2 && ((raw[0].toInt() == -1 && raw[1].toInt() == -2) || (raw[0].toInt() == -2 && raw[1].toInt() == -1))) {
            value = String(raw, StandardCharsets.UTF_16)
        } else {
            try {
                value =
                    StandardCharsets.UTF_8
                        .newDecoder()
                        .decode(ByteBuffer.wrap(raw))
                        .toString()
            } catch (legacy: CharacterCodingException) {
                value = String(raw, Charset.forName("windows-1251"))
            }
        }
        value = value.replaceFirst("^\\uFEFF".toRegex(), "").trim { it <= ' ' }
        val preview: Preview =
            if (value.startsWith("<")) KinopoiskImport.html(value, catalog) else KinopoiskImport.csv(value)
        if (preview.rows.isEmpty()) throw IOException("Подходящих фильмов или сериалов в файле нет")
        return preview
    }

    @Throws(IOException::class)
    private fun csv(source: String): Preview {
        val lineEnd: Int = source.indexOf('\n')
        val first: String = source.substring(0, if (lineEnd < 0) source.length else lineEnd)
        val delimiter: Char = if (first.contains(";")) ';' else ','
        val preview: Preview = Preview()
        val fields: MutableList<String?> = ArrayList<String?>()
        val header: MutableMap<String?, Int?> = HashMap<String?, Int?>()
        val field: java.lang.StringBuilder = java.lang.StringBuilder()
        var quoted: Boolean = false
        var closed: Boolean = false
        var i: Int = 0
        while (i <= source.length) {
            val end: Boolean = i == source.length
            val ch: Char = if (end) '\n' else source.get(i)
            if (quoted) {
                if (end) throw IOException("В CSV не закрыты кавычки")
                if (ch != '"') {
                    field.append(ch)
                } else if (i + 1 < source.length && source.get(i + 1) == '"') {
                    field.append('"')
                    i++
                } else {
                    quoted = false
                    closed = true
                }
            } else if (ch == delimiter || ch == '\n' || ch == '\r') {
                fields.add(field.toString().trim { it <= ' ' })
                if (fields.size > 128) throw IOException("Слишком много колонок в CSV")
                field.setLength(0)
                closed = false
                if (ch == delimiter) {
                    i++
                    continue
                }
                if (ch == '\r' && i + 1 < source.length && source.get(i + 1) == '\n') i++
                if (header.isEmpty()) {
                    for (col: Int in fields.indices) header.put(fields.get(col)!!.lowercase(), col)
                    if (!header.containsKey("film_id") || !header.containsKey("title_ru")) {
                        throw IOException("Нужен CSV с колонками film_id и title_ru или таблица Кинопоиска")
                    }
                } else if (fields.size != 1 || !fields.get(0)!!.isEmpty()) {
                    val score: String = KinopoiskImport.get(fields, header, "my_rating")
                    val rating: Int = KinopoiskImport.parseRating(score)
                    if (header.containsKey("my_rating") && rating == 0) {
                        preview.skipped++
                    } else {
                        val type: String = KinopoiskImport.get(fields, header, "type").lowercase()
                        val series: Boolean = type.contains("series") || type.contains("сериал") || type == "show"
                        val url: String = KinopoiskImport.get(fields, header, "url")
                        preview.add(
                            KinopoiskImport.Row(
                                KinopoiskImport.get(fields, header, "film_id"),
                                if (series || url.contains("/series/")) "series" else "movie",
                                KinopoiskImport.get(fields, header, "title_ru"),
                                KinopoiskImport.year(KinopoiskImport.get(fields, header, "year"))!!,
                                rating,
                            ),
                        )
                    }
                }
                fields.clear()
            } else if (ch == '"' && field.length == 0 && !closed) {
                quoted = true
            } else {
                if (closed && !java.lang.Character.isWhitespace(ch)) throw IOException("Некорректные кавычки в CSV")
                field.append(ch)
            }
            i++
        }
        return preview
    }

    private fun get(
        row: MutableList<String?>,
        header: MutableMap<String?, Int?>,
        key: String?,
    ): String {
        val col: Int? = header.get(key)
        return (if (col == null || col >= row.size) "" else row.get(col))!!
    }

    private fun parseRating(value: String): Int = if (value.matches("(?:10|[1-9])".toRegex())) value.toInt() else 0

    private fun year(value: String): String? {
        val number: Matcher = KinopoiskImport.YEAR.matcher(value)
        return if (number.find()) number.group(1) else ""
    }

    private fun plain(html: String): String =
        KinopoiskImport.MARKUP
            .matcher(html)
            .replaceAll("")
            .replace("&nbsp;", " ")
            .replace("&#160;", " ")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .trim { it <= ' ' }

    @Throws(IOException::class)
    private fun html(
        source: String,
        catalog: MutableList<Catalog.Item>,
    ): Preview {
        val preview: Preview = Preview()
        val rows: Matcher = KinopoiskImport.TR.matcher(source)
        var header: Boolean = false
        val byTitle: MutableMap<String?, Catalog.Item?> =
            HashMap<String?, Catalog.Item?>()
        for (item: Catalog.Item in catalog) {
            if (!item.id.matches("kp-[1-9][0-9]{0,9}".toRegex()) || !("movie" == item.type || "series" == item.type)) continue
            val key: String = Catalog.normalize(item.title) + "/" + KinopoiskImport.year(item.subtitle)
            if (byTitle.containsKey(key)) {
                byTitle.put(key, null)
            } else {
                byTitle.put(key, item)
            }
        }
        while (rows.find()) {
            val cells: MutableList<String?> = ArrayList<String?>()
            val cell: Matcher = KinopoiskImport.CELL.matcher(rows.group(1))
            while (cell.find() && cells.size < 32) cells.add(cell.group(1))
            if (cells.size < 10) continue
            if (!header) {
                val labels: String = Catalog.normalize(KinopoiskImport.plain(java.lang.String.join(" ", cells)))
                header = labels.contains("год") && (labels.contains("название") || labels.contains("фильм")) &&
                    (labels.contains("оценка") || labels.contains("рейтинг"))
                continue
            }
            val title: String = KinopoiskImport.plain(cells.get(0)!!)
            val released: String? = KinopoiskImport.year(KinopoiskImport.plain(cells.get(2)!!))
            val rating: Int = KinopoiskImport.parseRating(KinopoiskImport.plain(cells.get(9)!!))
            val link: Matcher = KinopoiskImport.LINK.matcher(cells.get(0))
            if (link.find()) {
                preview.add(
                    KinopoiskImport.Row(
                        link.group(2),
                        if ("series".equals(link.group(1), ignoreCase = true)) "series" else "movie",
                        title,
                        released!!,
                        rating,
                    ),
                )
            } else {
                val known: Catalog.Item? = byTitle.get(Catalog.normalize(title) + "/" + released)
                if (known == null || released!!.isEmpty()) {
                    preview.skipped++
                } else {
                    preview.add(KinopoiskImport.Row(known.id.substring(3), known.type, title, released, rating))
                }
            }
        }
        if (!header) throw IOException("Таблица с названием, годом и оценкой не найдена")
        return preview
    }

    internal class Row(
        @JvmField val id: String,
        @JvmField val type: String,
        @JvmField val title: String,
        @JvmField val year: String,
        @JvmField val rating: Int,
    )

    internal class Preview {
        @JvmField val rows: LinkedHashMap<String?, KinopoiskImport.Row> = LinkedHashMap<String?, KinopoiskImport.Row>()

        @JvmField var skipped: Int = 0

        @JvmField var limitedProfile: Boolean = false

        fun rated(): Int {
            var result: Int = 0
            for (row: KinopoiskImport.Row in rows.values) if (row.rating > 0) result++
            return result
        }

        fun add(row: KinopoiskImport.Row?) {
            if (row == null || row.title.isEmpty() || row.title.length > 512 ||
                !KinopoiskImport.ID
                    .matcher(row.id)
                    .matches()
            ) {
                skipped++
                return
            }
            val previous: KinopoiskImport.Row? = rows.get(row.id)
            if (previous == null || row.rating > 0) rows.put(row.id, row)
        }
    }
}
