package org.vibeorg.yaps;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;

final class KinopoiskImportFlow {
    static final int PICK = 406;
    private static final String STATE = "kinopoisk.pendingDocument";
    private final MainActivity host;
    private final Catalog catalog;
    private final Library library;
    private final ExecutorService worker;
    private Uri pending;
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

    void result(int code, Intent data) {
        if (code == Activity.RESULT_OK && data != null && data.getData() != null) load(data.getData());
    }

    void save(Bundle out) {
        if (pending != null) out.putString(STATE, pending.toString());
    }

    void restore(Bundle state) {
        if (state != null && state.containsKey(STATE)) load(Uri.parse(state.getString(STATE)));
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
                .setNegativeButton("Отмена", (d, which) -> pending = null)
                .setPositiveButton("Импортировать", (d, which) -> {
                    pending = null;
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
        dialog.setOnCancelListener(d -> pending = null);
        dialog.show();
    }

    private void report(String message) {
        dialog = new AlertDialog.Builder(host).setTitle("Импорт из Кинопоиска")
                .setMessage(message == null ? "Не удалось открыть файл" : message)
                .setPositiveButton("Закрыть", null).show();
    }

    void close() {
        if (dialog != null) dialog.dismiss();
    }
}
