package org.vibeorg.yaps

import android.content.Context
import java.io.IOException
import java.io.InputStream

/** Maps stable logical names to the concrete image formats packaged in the APK. */
internal object StockArtwork {
    private var names: Map<String, String>? = null

    @JvmStatic
    @Throws(IOException::class)
    fun path(
        context: Context,
        logical: String,
    ): String {
        if (logical.startsWith("personal/") || logical.startsWith("public_books/")) return logical
        return synchronized(this) {
            val mapping = names ?: readNames(context).also { names = it }
            mapping[logical] ?: logical
        }
    }

    private fun readNames(context: Context): Map<String, String> =
        context.assets.open("stock_artwork.tsv").bufferedReader().useLines { lines ->
            buildMap {
                lines.forEach { line ->
                    val split = line.indexOf('\t')
                    if (split > 0) put(line.substring(0, split), line.substring(split + 1))
                }
            }
        }

    @JvmStatic
    @Throws(IOException::class)
    fun open(
        context: Context,
        logical: String,
    ): InputStream = context.assets.open(path(context, logical))
}
