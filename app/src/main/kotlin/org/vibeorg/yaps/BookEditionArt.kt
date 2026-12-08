package org.vibeorg.yaps

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern
import javax.net.ssl.HttpsURLConnection

/** Resolve the full-size official preview for the two bundled Russian retail editions. */
internal object BookEditionArt {
    private const val SHOP = "https://www.chitai-gorod.ru/product/"
    const val CRIME = SHOP + "prestuplenie-i-nakazanie-2465295"
    const val WAR = SHOP + "voyna-i-mir-kniga-1-tt-1-2-roman-2471823"
    private val META = Pattern.compile("<meta\\b[^>]{1,4000}>", Pattern.CASE_INSENSITIVE)
    private val ATTRIBUTE = Pattern.compile("([a-zA-Z:-]+)\\s*=\\s*([\"'])(.*?)\\2", Pattern.DOTALL)
    private val covers: MutableMap<String, String> = HashMap()
    private val attempted: MutableMap<String, Long> = HashMap()

    @JvmStatic
    fun published(url: String?): Boolean = CRIME == url || WAR == url

    @JvmStatic
    fun resolve(page: String?): String {
        if (page == null || !published(page)) return ""
        synchronized(covers) {
            covers[page]?.let { return it }
            val now = System.currentTimeMillis()
            if (now - attempted.getOrDefault(page, 0L) < 60000) return ""
            attempted[page] = now
        }
        var http: HttpsURLConnection? = null
        try {
            http = URL(page).openConnection() as HttpsURLConnection
            http.connectTimeout = 2700
            http.readTimeout = 2700
            http.instanceFollowRedirects = false
            http.setRequestProperty("Accept", "text/html")
            if (http.responseCode != 200) return ""
            http.inputStream.use { input ->
                ByteArrayOutputStream().use { head ->
                    val part = ByteArray(4096)
                    while (head.size() < 262_144) {
                        val count = input.read(part)
                        if (count <= 0) break
                        head.write(part, 0, count)
                    }
                    val cover = metadata(page, head.toString(StandardCharsets.UTF_8.name()))
                    if (!cover.isEmpty()) synchronized(covers) { covers[page] = cover }
                    return cover
                }
            }
        } catch (unavailable: IOException) {
            return ""
        } catch (unavailable: IllegalArgumentException) {
            return ""
        } finally {
            http?.disconnect()
        }
    }

    @JvmStatic
    fun metadata(
        page: String?,
        html: String,
    ): String {
        var title = ""
        var cover = ""
        val tags = META.matcher(html)
        while (tags.find()) {
            val attrs = ATTRIBUTE.matcher(tags.group())
            var property = ""
            var value = ""
            while (attrs.find()) {
                val name = attrs.group(1).orEmpty().lowercase()
                if ("property" == name || "name" == name) {
                    property = attrs.group(3).orEmpty()
                } else if ("content" == name) {
                    value = attrs.group(3).orEmpty().replace("&amp;", "&")
                }
            }
            if ("og:title".equals(property, ignoreCase = true)) title = value.lowercase()
            if ("og:image".equals(property, ignoreCase = true) && cover.isEmpty()) cover = value
        }
        val expected =
            when (page) {
                CRIME -> "преступление и наказание"
                WAR -> "война и мир"
                else -> ""
            }
        if (expected.isEmpty() || !title.contains(expected) || !cover.startsWith("https://")) return ""
        try {
            val domain: String? = URI.create(cover).getHost()
            return if (domain != null && (
                    domain == "content.img-gorod.ru" || domain == "cdn.img-gorod.ru" ||
                        domain.endsWith(".chitai-gorod.ru")
                )
            ) {
                cover
            } else {
                ""
            }
        } catch (invalid: IllegalArgumentException) {
            return ""
        }
    }
}
