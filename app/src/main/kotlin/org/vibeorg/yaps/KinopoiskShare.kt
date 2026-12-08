package org.vibeorg.yaps

import android.app.AlertDialog
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.text.InputFilter
import android.text.InputFilter.LengthFilter
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.regex.Matcher

/** Receives a film explicitly shared from the Android sharesheet. Writes only after confirmation.  */
internal class KinopoiskShare(
    private val host: MainActivity,
    private val catalog: Catalog,
    private val library: Library,
    private val worker: ExecutorService,
) {
    private var pending: KinopoiskImport.Row? = null
    private var confirmed = false
    private var field: EditText? = null
    private var dialog: AlertDialog? = null

    fun receive(intent: Intent?) {
        if (!KinopoiskShare.incoming(intent)) return
        val mime: String? = intent!!.getType()
        if (mime == null || !mime.equals("text/plain", ignoreCase = true)) return
        clear()
        var shared: CharSequence? = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
        val subject: CharSequence? = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)
        if (shared == null && intent.getClipData() != null && intent.getClipData()!!.getItemCount() == 1) {
            shared = intent.getClipData()!!.getItemAt(0).getText()
        }
        val row: KinopoiskImport.Row? =
            KinopoiskShare.parse(
                KinopoiskShare.bounded(shared),
                KinopoiskShare.bounded(subject),
            )
        if (row == null) {
            message("Не удалось распознать фильм", "Отправьте ссылку на один фильм или сериал с сайта kinopoisk.ru.")
            return
        }
        inspect(row)
    }

    private fun inspect(candidate: KinopoiskImport.Row) {
        pending = candidate
        worker.execute(
            Runnable {
                val known: Catalog.Item? =
                    KinopoiskFilms.find("kp-" + candidate.id, catalog.local(), FilmFacts.index(host))
                val saved: Boolean =
                    library
                        .saved()
                        .stream()
                        .anyMatch { film -> ("kp-" + candidate.id) == KinopoiskFilms.id(film) }
                host.runOnUiThread(
                    Runnable {
                        if (!active() || pending != candidate) return@Runnable
                        if (saved) {
                            pending = null
                            message("Уже в «Моё»", if (known != null) known.title else KinopoiskShare.url(candidate))
                            return@Runnable
                        }
                        val title: String? = if (known == null) candidate.title else known.title
                        val year: String = if (known == null) candidate.year else known.subtitle
                        val match: Matcher = KinopoiskShare.YEAR.matcher(year)
                        pending =
                            KinopoiskImport.Row(
                                candidate.id,
                                candidate.type,
                                title.orEmpty(),
                                if (match.find()) match.group().orEmpty() else "",
                                0,
                            )
                        confirm(known == null)
                    },
                )
            },
        )
    }

    private fun confirm(editable: Boolean) {
        val kind: String = if (pending!!.type == "series") "Сериал" else "Фильм"
        val builder: AlertDialog.Builder =
            AlertDialog
                .Builder(host)
                .setTitle("Добавить в «Моё»?")
                .setNegativeButton(
                    "Отмена",
                    DialogInterface.OnClickListener { dlg: DialogInterface?, which: Int -> clear() },
                ).setPositiveButton("Добавить", null)
        if (editable) {
            builder.setMessage(kind + " на Кинопоиске\n" + KinopoiskShare.url(pending!!))
            field = EditText(host)
            field!!.setSingleLine(true)
            field!!.setFilters(arrayOf<InputFilter>(LengthFilter(256)))
            field!!.setHint("Название " + (if (pending!!.type == "series") "сериала" else "фильма"))
            field!!.setText(pending!!.title)
            field!!.setSelection(field!!.length())
            val box: FrameLayout = FrameLayout(host)
            box.setPadding(host.dp(24f), 0, host.dp(24f), 0)
            box.addView(field, FrameLayout.LayoutParams(-1, -2))
            builder.setView(box)
        } else {
            builder.setMessage(
                pending!!.title + (if (pending!!.year.isEmpty()) "" else " · " + pending!!.year) + "\n" +
                    KinopoiskShare.url(
                        pending!!,
                    ),
            )
        }
        dialog = builder.create()
        dialog!!.setOnCancelListener(DialogInterface.OnCancelListener { dlg: DialogInterface? -> clear() })
        dialog!!.show()
        dialog!!.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(
            View.OnClickListener { button: View? ->
                val title: String = if (field == null) pending!!.title else field!!.getText().toString().trim { it <= ' ' }
                if (title.isEmpty()) {
                    field!!.setError("Введите название")
                    return@OnClickListener
                }
                pending = KinopoiskImport.Row(pending!!.id, pending!!.type, title, pending!!.year, 0)
                confirmed = true
                close()
                store(pending!!)
            },
        )
    }

    private fun store(row: KinopoiskImport.Row) {
        KinopoiskShare.SAVES.execute(
            Runnable {
                try {
                    library.importKinopoisk(mutableListOf(row))
                    host.runOnUiThread(
                        Runnable {
                            if (!active()) return@Runnable
                            host.kinopoiskImportChanged()
                            if (pending == row) clear()
                            Toast.makeText(host, "В «Моё» добавлено: " + row.title, Toast.LENGTH_SHORT).show()
                        },
                    )
                } catch (failure: IOException) {
                    host.runOnUiThread(
                        Runnable {
                            if (!active() || pending != row) return@Runnable
                            confirmed = false
                            confirm(true)
                            field!!.setError("Не удалось сохранить. Попробуйте ещё раз")
                        },
                    )
                }
            },
        )
    }

    private fun active(): Boolean = !host.isFinishing() && !host.isDestroyed()

    private fun message(
        title: String?,
        body: String?,
    ) {
        dialog =
            AlertDialog
                .Builder(host)
                .setTitle(title)
                .setMessage(body)
                .setPositiveButton("Закрыть", null)
                .show()
    }

    fun save(out: Bundle) {
        if (pending == null) return
        val value: Bundle = Bundle()
        value.putString("url", KinopoiskShare.url(pending!!))
        value.putString("title", if (field == null) pending!!.title else field!!.getText().toString())
        value.putString("year", pending!!.year)
        value.putBoolean("confirmed", confirmed)
        out.putBundle(KinopoiskShare.STATE, value)
    }

    fun restore(state: Bundle) {
        val value: Bundle? = state.getBundle(KinopoiskShare.STATE)
        if (value == null) return
        val link: KinopoiskImport.Row? = KinopoiskShare.parse(value.getString("url", ""), "")
        if (link == null) return
        pending = KinopoiskImport.Row(link.id, link.type, value.getString("title", ""), value.getString("year", ""), 0)
        confirmed = value.getBoolean("confirmed")
        if (confirmed) {
            store(pending!!)
        } else {
            inspect(pending!!)
        }
    }

    private fun clear() {
        pending = null
        confirmed = false
        close()
    }

    fun close() {
        if (dialog != null) dialog!!.dismiss()
        dialog = null
        field = null
    }

    companion object {
        private const val STATE = "kinopoisk.share"
        private val URL: java.util.regex.Pattern =
            java.util.regex.Pattern
                .compile("(?i)https?://[^\\s\u00a0<>\"«»]+")
        private val YEAR: java.util.regex.Pattern =
            java.util.regex.Pattern
                .compile("(?:18|19|20)\\d{2}")

        // A confirmed save may finish while the screen rotates or another share arrives.
        private val SAVES: ExecutorService = Executors.newSingleThreadExecutor()

        fun incoming(intent: Intent?): Boolean = intent != null && Intent.ACTION_SEND == intent.getAction()

        private fun bounded(text: CharSequence?): String = if (text == null || text.length > 16384) "" else text.toString()

        @JvmStatic fun parse(
            text: String,
            subject: String,
        ): KinopoiskImport.Row? {
            val input: String = text + "\n" + subject
            val urls: Matcher = KinopoiskShare.URL.matcher(input)
            var id: String? = null
            var type: String? = null
            while (urls.find()) {
                val token: String = urls.group().replaceFirst("[.,;!?)\\]}]+$".toRegex(), "")
                val film: Matcher = KinopoiskFilms.link(token)
                if (!film.lookingAt()) continue
                try {
                    val uri: URI = URI(token)
                    val canonical: String = "/" + film.group(1) + "/" + film.group(2)
                    if (!(canonical == uri.getRawPath()) && !((canonical + "/") == uri.getRawPath())) continue
                } catch (invalid: URISyntaxException) {
                    continue
                }
                val kind: String = if ("series".equals(film.group(1), ignoreCase = true)) "series" else "movie"
                if (id != null && (!(id == film.group(2)) || !(kind == type))) return null
                id = film.group(2)
                type = kind
            }
            if (id == null) return null
            var hint: String = KinopoiskShare.titleHint(subject)
            if (hint.isEmpty()) hint = KinopoiskShare.titleHint(text)
            return KinopoiskImport.Row(id, type.orEmpty(), hint.orEmpty(), "", 0)
        }

        private fun titleHint(raw: String): String {
            val name: String =
                KinopoiskShare.URL
                    .matcher(raw)
                    .replaceAll("")
                    .trim { it <= ' ' }
                    .replace("\\s+".toRegex(), " ")
                    .replaceFirst("(?iu)\\s*[|·—–-]\\s*кинопоиск\\s*$".toRegex(), "")
                    .replaceFirst("(?iu)^смотрите\\s+(?:фильм|сериал)\\s+".toRegex(), "")
                    .replaceFirst("(?iu)\\s+на\\s+кинопоиске[.!]?\\s*$".toRegex(), "")
                    .replace("^[\\s«»\".:—–-]+|[\\s«»\":—–-]+$".toRegex(), "")
                    .trim { it <= ' ' }
            if (name.equals("Кинопоиск", ignoreCase = true) || name.length > 256) return ""
            return name
        }

        private fun url(row: KinopoiskImport.Row): String =
            "https://www.kinopoisk.ru/" + (if (row.type == "series") "series/" else "film/") + row.id + "/"
    }
}
