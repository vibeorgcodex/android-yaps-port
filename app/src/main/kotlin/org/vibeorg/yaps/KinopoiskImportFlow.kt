package org.vibeorg.yaps

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONException
import org.vibeorg.yaps.KinopoiskImport.Preview
import org.vibeorg.yaps.KinopoiskProfileVotes.Pages
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.ArrayList
import java.util.concurrent.ExecutorService
import java.util.function.IntConsumer

internal class KinopoiskImportFlow(
    private val host: MainActivity,
    private val catalog: Catalog,
    private val library: Library,
    private val worker: ExecutorService,
) {
    private var pending: Uri? = null
    private var pendingProfile = ""
    private var generation = 0
    private var download: java.util.concurrent.Future<*>? = null
    private var dialog: AlertDialog? = null

    fun choose() {
        val picker: Intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        picker.addCategory(Intent.CATEGORY_OPENABLE)
        picker.setType("*/*")
        picker.putExtra(
            Intent.EXTRA_MIME_TYPES,
            arrayOf<String>(
                "text/csv",
                "text/comma-separated-values",
                "application/csv",
                "text/plain",
                "text/html",
                "application/vnd.ms-excel",
                "application/octet-stream",
            ),
        )
        try {
            host.startActivityForResult(picker, KinopoiskImportFlow.PICK)
        } catch (unavailable: ActivityNotFoundException) {
            report("Не найдено приложение для выбора файла")
        }
    }

    fun chooseProfile(configure: Runnable?) {
        if (!catalog.hasPublicVotesKey()) {
            dialog =
                AlertDialog
                    .Builder(host)
                    .setTitle("Оценки из публичного профиля")
                    .setMessage("Для загрузки оценок нужен ваш API-ключ Kinopoisk Unofficial. Добавьте его в разделе «Онлайн-каталоги».")
                    .setNegativeButton("Закрыть", null)
                    .setPositiveButton(
                        "Онлайн-каталоги",
                        DialogInterface.OnClickListener { d: DialogInterface?, w: Int -> configure?.run() },
                    ).show()
            return
        }
        profileForm()
    }

    private fun profileForm() {
        val entry: EditText = EditText(host)
        entry.setSingleLine()
        entry.setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI)
        entry.setHint("Ссылка или номер профиля")
        entry.setText(pendingProfile)
        val box: LinearLayout = LinearLayout(host)
        box.setPadding(host.dp(24f), host.dp(8f), host.dp(24f), 0)
        box.addView(entry, LinearLayout.LayoutParams(-1, -2))
        dialog =
            AlertDialog
                .Builder(host)
                .setTitle("Оценки из публичного профиля")
                .setMessage(
                    "Укажите свой профиль Кинопоиска. Приложение запросит у Kinopoisk Unofficial до 1500 последних открытых оценок. " +
                        "Перед сохранением вы увидите результат.",
                ).setView(box)
                .setNegativeButton(
                    "Отмена",
                    DialogInterface.OnClickListener { d: DialogInterface?, w: Int -> pendingProfile = "" },
                ).setPositiveButton("Загрузить", null)
                .create()
        dialog!!.setOnCancelListener(DialogInterface.OnCancelListener { d: DialogInterface? -> pendingProfile = "" })
        dialog!!.show()
        dialog!!.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(
            View.OnClickListener { v: View? ->
                val id = KinopoiskProfileVotes.id(entry.getText().toString()).orEmpty()
                if (id.isEmpty()) {
                    entry.setError("Введите номер или ссылку kinopoisk.ru/user/…")
                    return@OnClickListener
                }
                dialog!!.dismiss()
                loadProfile(id, Pages { id: String?, page: Int -> catalog.publicVotePage(id!!, page) })
            },
        )
    }

    fun loadProfile(
        id: String,
        source: Pages,
    ) {
        stopDownload()
        pendingProfile = id
        val ticket: Int = generation
        val progress: AlertDialog =
            AlertDialog
                .Builder(host)
                .setTitle("Загрузка оценок")
                .setMessage("Запрашиваем открытые оценки…")
                .setNegativeButton(
                    "Отмена",
                    DialogInterface.OnClickListener { d: DialogInterface?, w: Int -> cancelProfile() },
                ).create()
        progress.setOnCancelListener(DialogInterface.OnCancelListener { d: DialogInterface? -> cancelProfile() })
        progress.setCanceledOnTouchOutside(false)
        progress.show()
        dialog = progress
        download =
            worker.submit(
                Runnable {
                    try {
                        val result: Preview =
                            KinopoiskProfileVotes.load(
                                id,
                                source,
                                IntConsumer { page: Int ->
                                    host.runOnUiThread(
                                        Runnable {
                                            if (generation == ticket &&
                                                visible()
                                            ) {
                                                progress.setMessage("Страница " + page + " из доступных оценок")
                                            }
                                        },
                                    )
                                },
                            )
                        host.runOnUiThread(
                            Runnable {
                                if (!visible() || generation != ticket) return@Runnable
                                progress.dismiss()
                                confirm(result)
                            },
                        )
                    } catch (cancelled: java.lang.InterruptedException) {
                        java.lang.Thread
                            .currentThread()
                            .interrupt()
                    } catch (error: IOException) {
                        host.runOnUiThread(
                            Runnable {
                                if (!visible() || generation != ticket) return@Runnable
                                progress.dismiss()
                                var text: String? = error.message
                                if (error is JSONException) text = "Провайдер вернул неизвестный формат оценок"
                                if (error is UnknownHostException || error is SocketException ||
                                    error is SocketTimeoutException
                                ) {
                                    text = "Не удалось соединиться с Kinopoisk Unofficial. Проверьте подключение к интернету"
                                }
                                dialog =
                                    AlertDialog
                                        .Builder(host)
                                        .setTitle("Не удалось загрузить оценки")
                                        .setMessage(text)
                                        .setNegativeButton(
                                            "Закрыть",
                                            DialogInterface.OnClickListener { d: DialogInterface?, w: Int ->
                                                pendingProfile = ""
                                            },
                                        ).setPositiveButton(
                                            "Повторить",
                                            DialogInterface.OnClickListener { d: DialogInterface?, w: Int ->
                                                loadProfile(
                                                    id,
                                                    source,
                                                )
                                            },
                                        ).create()
                                dialog!!.setOnCancelListener(
                                    DialogInterface.OnCancelListener { d: DialogInterface? ->
                                        pendingProfile = ""
                                    },
                                )
                                dialog!!.show()
                            },
                        )
                    } catch (error: JSONException) {
                        host.runOnUiThread(
                            Runnable {
                                if (!visible() || generation != ticket) return@Runnable
                                progress.dismiss()
                                var text: String? = error.message
                                if (error is JSONException) text = "Провайдер вернул неизвестный формат оценок"
                                if (error is UnknownHostException || error is SocketException ||
                                    error is SocketTimeoutException
                                ) {
                                    text = "Не удалось соединиться с Kinopoisk Unofficial. Проверьте подключение к интернету"
                                }
                                dialog =
                                    AlertDialog
                                        .Builder(host)
                                        .setTitle("Не удалось загрузить оценки")
                                        .setMessage(text)
                                        .setNegativeButton(
                                            "Закрыть",
                                            DialogInterface.OnClickListener { d: DialogInterface?, w: Int ->
                                                pendingProfile = ""
                                            },
                                        ).setPositiveButton(
                                            "Повторить",
                                            DialogInterface.OnClickListener { d: DialogInterface?, w: Int ->
                                                loadProfile(
                                                    id,
                                                    source,
                                                )
                                            },
                                        ).create()
                                dialog!!.setOnCancelListener(
                                    DialogInterface.OnCancelListener { d: DialogInterface? ->
                                        pendingProfile = ""
                                    },
                                )
                                dialog!!.show()
                            },
                        )
                    }
                },
            )
    }

    private fun stopDownload() {
        generation++
        if (download != null) download!!.cancel(true)
        download = null
    }

    private fun cancelProfile() {
        stopDownload()
        pendingProfile = ""
    }

    fun result(
        code: Int,
        data: Intent?,
    ) {
        if (code == Activity.RESULT_OK && data != null && data.getData() != null) load(data.getData()!!)
    }

    fun save(out: Bundle) {
        if (pending != null) out.putString(KinopoiskImportFlow.STATE, pending.toString())
        if (!pendingProfile.isEmpty()) out.putString("kinopoisk.profileDraft", pendingProfile)
    }

    fun restore(state: Bundle?) {
        if (state == null) return
        if (state.containsKey(KinopoiskImportFlow.STATE)) {
            load(Uri.parse(state.getString(KinopoiskImportFlow.STATE)))
        } else if (state.containsKey("kinopoisk.profileDraft")) {
            pendingProfile = state.getString("kinopoisk.profileDraft", "")
            // Re-opening a rotated draft costs no additional provider quota until the user retries.
            profileForm()
        }
    }

    private fun visible(): Boolean = !host.isFinishing() && !host.isDestroyed()

    private fun load(uri: Uri) {
        pending = uri
        worker.execute(
            Runnable {
                try {
                    host.getContentResolver().openInputStream(uri).use { input ->
                        if (input == null) throw IOException("Файл недоступен")
                        val preview: Preview = KinopoiskImport.read(input, catalog.local())
                        host.runOnUiThread(
                            Runnable {
                                if (visible() && uri == pending) confirm(preview)
                            },
                        )
                    }
                } catch (error: IOException) {
                    host.runOnUiThread(
                        Runnable {
                            if (visible() && uri == pending) {
                                pending = null
                                report(if (error is java.lang.SecurityException) "Нет доступа к файлу" else error.message)
                            }
                        },
                    )
                } catch (error: java.lang.SecurityException) {
                    host.runOnUiThread(
                        Runnable {
                            if (visible() && uri == pending) {
                                pending = null
                                report(if (error is java.lang.SecurityException) "Нет доступа к файлу" else error.message)
                            }
                        },
                    )
                }
            },
        )
    }

    private fun confirm(preview: Preview) {
        val scored: Int = preview.rated()
        val summary: java.lang.StringBuilder =
            java.lang
                .StringBuilder("С оценкой: ")
                .append(scored)
                .append("\nИз списка: ")
                .append(preview.rows.size - scored)
        if (!pendingProfile.isEmpty()) {
            summary.append("\nПубличный профиль Кинопоиска: ").append(pendingProfile)
            if (preview.limitedProfile) {
                summary.append("\nОценок больше. В импорт вошло до 1500 последних доступных.")
            } else {
                summary.append("\nДоступно до 1500 последних открытых оценок.")
            }
        }
        if (preview.skipped > 0) summary.append("\nПропущено строк: ").append(preview.skipped)
        summary.append("\n\n")
        var examples: Int = 0
        for (row: KinopoiskImport.Row in preview.rows.values) {
            if (examples++ == 3) break
            summary.append(row.title)
            if (row.rating > 0) summary.append(" · ").append(row.rating).append("/10")
            summary.append('\n')
        }
        if (scored > 0) summary.append("\nОценки появятся в разделе «Оценки Кинопоиска» в настройках.")
        if (scored < preview.rows.size) summary.append("\nФильмы из списка появятся в «Моё».")
        dialog =
            AlertDialog
                .Builder(host)
                .setTitle("Импорт из Кинопоиска")
                .setMessage(summary)
                .setNegativeButton(
                    "Отмена",
                    DialogInterface.OnClickListener { d: DialogInterface?, which: Int ->
                        pending = null
                        pendingProfile = ""
                    },
                ).setPositiveButton(
                    "Импортировать",
                    DialogInterface.OnClickListener { d: DialogInterface?, which: Int ->
                        pending = null
                        pendingProfile = ""
                        worker.execute(
                            Runnable {
                                try {
                                    library.importKinopoisk(ArrayList(preview.rows.values.filterNotNull()))
                                    host.runOnUiThread(
                                        Runnable {
                                            if (!visible()) return@Runnable
                                            host.kinopoiskImportChanged()
                                            Toast.makeText(host, "Импорт завершён", Toast.LENGTH_SHORT).show()
                                        },
                                    )
                                } catch (error: IOException) {
                                    host.runOnUiThread(Runnable { if (visible()) report(error.message) })
                                }
                            },
                        )
                    },
                ).create()
        dialog!!.setOnCancelListener(
            DialogInterface.OnCancelListener { d: DialogInterface? ->
                pending = null
                pendingProfile = ""
            },
        )
        dialog!!.show()
    }

    private fun report(message: String?) {
        dialog =
            AlertDialog
                .Builder(host)
                .setTitle("Импорт из Кинопоиска")
                .setMessage(if (message == null) "Не удалось открыть файл" else message)
                .setPositiveButton("Закрыть", null)
                .show()
    }

    fun close() {
        stopDownload()
        if (dialog != null) dialog!!.dismiss()
    }

    companion object {
        const val PICK: Int = 406
        private const val STATE = "kinopoisk.pendingDocument"
    }
}
