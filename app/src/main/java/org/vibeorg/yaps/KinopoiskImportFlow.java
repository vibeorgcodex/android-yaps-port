package org.vibeorg.yaps;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;
import android.widget.EditText;
import android.widget.LinearLayout;

import org.json.JSONException;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

final class KinopoiskImportFlow {
    static final int PICK = 406;
    private static final String STATE = "kinopoisk.pendingDocument";
    private final MainActivity host;
    private final Catalog catalog;
    private final Library library;
    private final ExecutorService worker;
    private Uri pending;
    private String pendingProfile = "";
    private int generation;
    private Future<?> download;
    private AlertDialog dialog;

    KinopoiskImportFlow(MainActivity host, Catalog catalog, Library library, ExecutorService worker) {
        this.host = host;
        this.catalog = catalog;
        this.library = library;
        this.worker = worker;
    }

    void choose() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("*/*");
        picker.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/csv", "text/comma-separated-values",
                "application/csv", "text/plain", "text/html", "application/vnd.ms-excel", "application/octet-stream"});
        try {
            host.startActivityForResult(picker, PICK);
        } catch (ActivityNotFoundException unavailable) {
            report("Не найдено приложение для выбора файла");
        }
    }

    void chooseProfile(Runnable configure) {
        if (!catalog.hasPublicVotesKey()) {
            dialog = new AlertDialog.Builder(host).setTitle("Оценки из публичного профиля")
                    .setMessage("Для загрузки оценок нужен ваш API-ключ Kinopoisk Unofficial. Добавьте его в разделе «Онлайн-каталоги».")
                    .setNegativeButton("Закрыть", null).setPositiveButton("Онлайн-каталоги", (d, w) -> configure.run()).show();
            return;
        }
        profileForm();
    }

    private void profileForm() {
        EditText entry = new EditText(host);
        entry.setSingleLine();
        entry.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        entry.setHint("Ссылка или номер профиля");
        entry.setText(pendingProfile);
        LinearLayout box = new LinearLayout(host);
        box.setPadding(host.dp(24), host.dp(8), host.dp(24), 0);
        box.addView(entry, new LinearLayout.LayoutParams(-1, -2));
        dialog = new AlertDialog.Builder(host).setTitle("Оценки из публичного профиля")
                .setMessage("Укажите свой профиль Кинопоиска. Приложение запросит у Kinopoisk Unofficial до 1500 последних открытых оценок. Перед сохранением вы увидите результат.")
                .setView(box).setNegativeButton("Отмена", (d, w) -> pendingProfile = "")
                .setPositiveButton("Загрузить", null).create();
        dialog.setOnCancelListener(d -> pendingProfile = "");
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String id = KinopoiskProfileVotes.id(entry.getText().toString());
            if (id.isEmpty()) {
                entry.setError("Введите номер или ссылку kinopoisk.ru/user/…");
                return;
            }
            dialog.dismiss();
            loadProfile(id, catalog::publicVotePage);
        });
    }

    void loadProfile(String id, KinopoiskProfileVotes.Pages source) {
        stopDownload();
        pendingProfile = id;
        int ticket = generation;
        AlertDialog progress = new AlertDialog.Builder(host).setTitle("Загрузка оценок")
                .setMessage("Запрашиваем открытые оценки…").setNegativeButton("Отмена", (d, w) -> cancelProfile()).create();
        progress.setOnCancelListener(d -> cancelProfile());
        progress.setCanceledOnTouchOutside(false);
        progress.show();
        dialog = progress;
        download = worker.submit(() -> {
            try {
                KinopoiskImport.Preview result = KinopoiskProfileVotes.load(id, source,
                        page -> host.runOnUiThread(() -> {
                            if (generation == ticket && visible()) progress.setMessage("Страница " + page + " из доступных оценок");
                        }));
                host.runOnUiThread(() -> {
                    if (!visible() || generation != ticket) return;
                    progress.dismiss();
                    confirm(result);
                });
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            } catch (IOException | JSONException error) {
                host.runOnUiThread(() -> {
                    if (!visible() || generation != ticket) return;
                    progress.dismiss();
                    String text = error.getMessage();
                    if (error instanceof JSONException) text = "Провайдер вернул неизвестный формат оценок";
                    if (error instanceof java.net.UnknownHostException || error instanceof java.net.SocketException
                            || error instanceof java.net.SocketTimeoutException) {
                        text = "Не удалось соединиться с Kinopoisk Unofficial. Проверьте подключение к интернету";
                    }
                    dialog = new AlertDialog.Builder(host).setTitle("Не удалось загрузить оценки")
                            .setMessage(text).setNegativeButton("Закрыть", (d, w) -> pendingProfile = "")
                            .setPositiveButton("Повторить", (d, w) -> loadProfile(id, source)).create();
                    dialog.setOnCancelListener(d -> pendingProfile = "");
                    dialog.show();
                });
            }
        });
    }

    private void stopDownload() {
        generation++;
        if (download != null) download.cancel(true);
        download = null;
    }

    private void cancelProfile() {
        stopDownload();
        pendingProfile = "";
    }

    void result(int code, Intent data) {
        if (code == Activity.RESULT_OK && data != null && data.getData() != null) load(data.getData());
    }

    void save(Bundle out) {
        if (pending != null) out.putString(STATE, pending.toString());
        if (!pendingProfile.isEmpty()) out.putString("kinopoisk.profileDraft", pendingProfile);
    }

    void restore(Bundle state) {
        if (state == null) return;
        if (state.containsKey(STATE)) load(Uri.parse(state.getString(STATE)));
        else if (state.containsKey("kinopoisk.profileDraft")) {
            pendingProfile = state.getString("kinopoisk.profileDraft", "");
            // Re-opening a rotated draft costs no additional provider quota until the user retries.
            profileForm();
        }
    }

    private boolean visible() {
        return !host.isFinishing() && !host.isDestroyed();
    }

    private void load(Uri uri) {
        pending = uri;
        worker.execute(() -> {
            try (InputStream input = host.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("Файл недоступен");
                KinopoiskImport.Preview preview = KinopoiskImport.read(input, catalog.local());
                host.runOnUiThread(() -> {
                    if (visible() && uri.equals(pending)) confirm(preview);
                });
            } catch (IOException | SecurityException error) {
                host.runOnUiThread(() -> {
                    if (visible() && uri.equals(pending)) {
                        pending = null;
                        report(error instanceof SecurityException ? "Нет доступа к файлу" : error.getMessage());
                    }
                });
            }
        });
    }

    private void confirm(KinopoiskImport.Preview preview) {
        int scored = preview.rated();
        StringBuilder summary = new StringBuilder("С оценкой: ").append(scored)
                .append("\nИз списка: ").append(preview.rows.size() - scored);
        if (!pendingProfile.isEmpty()) {
            summary.append("\nПубличный профиль Кинопоиска: ").append(pendingProfile);
            if (preview.limitedProfile) summary.append("\nОценок больше. В импорт вошло до 1500 последних доступных.");
            else summary.append("\nДоступно до 1500 последних открытых оценок.");
        }
        if (preview.skipped > 0) summary.append("\nПропущено строк: ").append(preview.skipped);
        summary.append("\n\n");
        int examples = 0;
        for (KinopoiskImport.Row row : preview.rows.values()) {
            if (examples++ == 3) break;
            summary.append(row.title);
            if (row.rating > 0) summary.append(" · ").append(row.rating).append("/10");
            summary.append('\n');
        }
        if (scored > 0) summary.append("\nОценки появятся в разделе «Оценки Кинопоиска» в настройках.");
        if (scored < preview.rows.size()) summary.append("\nФильмы из списка появятся в «Моё».");
        dialog = new AlertDialog.Builder(host).setTitle("Импорт из Кинопоиска").setMessage(summary)
                .setNegativeButton("Отмена", (d, which) -> { pending = null; pendingProfile = ""; })
                .setPositiveButton("Импортировать", (d, which) -> {
                    pending = null;
                    pendingProfile = "";
                    worker.execute(() -> {
                        try {
                            library.importKinopoisk(new ArrayList<>(preview.rows.values()));
                            host.runOnUiThread(() -> {
                                if (!visible()) return;
                                host.kinopoiskImportChanged();
                                Toast.makeText(host, "Импорт завершён", Toast.LENGTH_SHORT).show();
                            });
                        } catch (IOException error) {
                            host.runOnUiThread(() -> { if (visible()) report(error.getMessage()); });
                        }
                    });
                }).create();
        dialog.setOnCancelListener(d -> { pending = null; pendingProfile = ""; });
        dialog.show();
    }

    private void report(String message) {
        dialog = new AlertDialog.Builder(host).setTitle("Импорт из Кинопоиска")
                .setMessage(message == null ? "Не удалось открыть файл" : message)
                .setPositiveButton("Закрыть", null).show();
    }

    void close() {
        stopDownload();
        if (dialog != null) dialog.dismiss();
    }
}
