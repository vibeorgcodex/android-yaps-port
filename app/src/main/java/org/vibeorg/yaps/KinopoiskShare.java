package org.vibeorg.yaps;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputFilter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Receives a film explicitly shared from the Android sharesheet. Writes only after confirmation. */
final class KinopoiskShare {
    private static final String STATE = "kinopoisk.share";
    private static final Pattern URL = Pattern.compile("(?i)https?://[^\\s\u00a0<>\"«»]+");
    private static final Pattern YEAR = Pattern.compile("(?:18|19|20)\\d{2}");
    // A confirmed save may finish while the screen rotates or another share arrives.
    private static final ExecutorService SAVES = Executors.newSingleThreadExecutor();
    private final MainActivity host;
    private final Catalog catalog;
    private final Library library;
    private final ExecutorService worker;
    private KinopoiskImport.Row pending;
    private boolean confirmed;
    private EditText field;
    private AlertDialog dialog;

    KinopoiskShare(MainActivity host, Catalog catalog, Library library, ExecutorService worker) {
        this.host = host;
        this.catalog = catalog;
        this.library = library;
        this.worker = worker;
    }

    static boolean incoming(Intent intent) {
        return intent != null && Intent.ACTION_SEND.equals(intent.getAction());
    }

    void receive(Intent intent) {
        if (!incoming(intent)) return;
        String mime = intent.getType();
        if (mime == null || !mime.equalsIgnoreCase("text/plain")) return;
        clear();
        CharSequence shared = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        CharSequence subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT);
        if (shared == null && intent.getClipData() != null && intent.getClipData().getItemCount() == 1) {
            shared = intent.getClipData().getItemAt(0).getText();
        }
        KinopoiskImport.Row row = parse(bounded(shared), bounded(subject));
        if (row == null) {
            message("Не удалось распознать фильм", "Отправьте ссылку на один фильм или сериал с сайта kinopoisk.ru.");
            return;
        }
        inspect(row);
    }

    private static String bounded(CharSequence text) {
        return text == null || text.length() > 16_384 ? "" : text.toString();
    }

    static KinopoiskImport.Row parse(String text, String subject) {
        String input = text + "\n" + subject;
        Matcher urls = URL.matcher(input);
        String id = null, type = null;
        while (urls.find()) {
            String token = urls.group().replaceFirst("[.,;!?)\\]}]+$", "");
            Matcher film = KinopoiskFilms.link(token);
            if (!film.lookingAt()) continue;
            try {
                URI uri = new URI(token);
                String canonical = "/" + film.group(1) + "/" + film.group(2);
                if (!canonical.equals(uri.getRawPath()) && !(canonical + "/").equals(uri.getRawPath())) continue;
            } catch (URISyntaxException invalid) { continue; }
            String kind = "series".equalsIgnoreCase(film.group(1)) ? "series" : "movie";
            if (id != null && (!id.equals(film.group(2)) || !kind.equals(type))) return null;
            id = film.group(2);
            type = kind;
        }
        if (id == null) return null;
        String hint = titleHint(subject);
        if (hint.isEmpty()) hint = titleHint(text);
        return new KinopoiskImport.Row(id, type, hint, "", 0);
    }

    private static String titleHint(String raw) {
        String name = URL.matcher(raw).replaceAll("").trim().replaceAll("\\s+", " ")
                .replaceFirst("(?iu)\\s*[|·—–-]\\s*кинопоиск\\s*$", "")
                .replaceFirst("(?iu)^смотрите\\s+(?:фильм|сериал)\\s+", "")
                .replaceFirst("(?iu)\\s+на\\s+кинопоиске[.!]?\\s*$", "")
                .replaceAll("^[\\s«»\".:—–-]+|[\\s«»\":—–-]+$", "").trim();
        if (name.equalsIgnoreCase("Кинопоиск") || name.length() > 256) return "";
        return name;
    }

    private void inspect(KinopoiskImport.Row candidate) {
        pending = candidate;
        worker.execute(() -> {
            Catalog.Item known = KinopoiskFilms.find("kp-" + candidate.id, catalog.local(), FilmFacts.index(host));
            boolean saved = library.saved().stream().anyMatch(film -> ("kp-" + candidate.id).equals(KinopoiskFilms.id(film)));
            host.runOnUiThread(() -> {
                if (!active() || pending != candidate) return;
                if (saved) {
                    pending = null;
                    message("Уже в «Моё»", known != null ? known.title : url(candidate));
                    return;
                }
                String title = known == null ? candidate.title : known.title;
                String year = known == null ? candidate.year : known.subtitle;
                Matcher match = YEAR.matcher(year);
                pending = new KinopoiskImport.Row(candidate.id, candidate.type, title, match.find() ? match.group() : "", 0);
                confirm(known == null);
            });
        });
    }

    private void confirm(boolean editable) {
        String kind = pending.type.equals("series") ? "Сериал" : "Фильм";
        AlertDialog.Builder builder = new AlertDialog.Builder(host).setTitle("Добавить в «Моё»?")
                .setNegativeButton("Отмена", (dlg, which) -> clear()).setPositiveButton("Добавить", null);
        if (editable) {
            builder.setMessage(kind + " на Кинопоиске\n" + url(pending));
            field = new EditText(host);
            field.setSingleLine(true);
            field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(256)});
            field.setHint("Название " + (pending.type.equals("series") ? "сериала" : "фильма"));
            field.setText(pending.title);
            field.setSelection(field.length());
            FrameLayout box = new FrameLayout(host);
            box.setPadding(host.dp(24), 0, host.dp(24), 0);
            box.addView(field, new FrameLayout.LayoutParams(-1, -2));
            builder.setView(box);
        } else {
            builder.setMessage(pending.title + (pending.year.isEmpty() ? "" : " · " + pending.year) + "\n" + url(pending));
        }
        dialog = builder.create();
        dialog.setOnCancelListener(dlg -> clear());
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String title = field == null ? pending.title : field.getText().toString().trim();
            if (title.isEmpty()) { field.setError("Введите название"); return; }
            pending = new KinopoiskImport.Row(pending.id, pending.type, title, pending.year, 0);
            confirmed = true;
            close();
            store(pending);
        });
    }

    private void store(KinopoiskImport.Row row) {
        SAVES.execute(() -> {
            try {
                library.importKinopoisk(Collections.singletonList(row));
                host.runOnUiThread(() -> {
                    if (!active()) return;
                    host.kinopoiskImportChanged();
                    if (pending == row) clear();
                    Toast.makeText(host, "В «Моё» добавлено: " + row.title, Toast.LENGTH_SHORT).show();
                });
            } catch (IOException failure) {
                host.runOnUiThread(() -> {
                    if (!active() || pending != row) return;
                    confirmed = false;
                    confirm(true);
                    field.setError("Не удалось сохранить. Попробуйте ещё раз");
                });
            }
        });
    }

    private static String url(KinopoiskImport.Row row) {
        return "https://www.kinopoisk.ru/" + (row.type.equals("series") ? "series/" : "film/") + row.id + "/";
    }

    private boolean active() { return !host.isFinishing() && !host.isDestroyed(); }

    private void message(String title, String body) {
        dialog = new AlertDialog.Builder(host).setTitle(title).setMessage(body).setPositiveButton("Закрыть", null).show();
    }

    void save(Bundle out) {
        if (pending == null) return;
        Bundle value = new Bundle();
        value.putString("url", url(pending));
        value.putString("title", field == null ? pending.title : field.getText().toString());
        value.putString("year", pending.year);
        value.putBoolean("confirmed", confirmed);
        out.putBundle(STATE, value);
    }

    void restore(Bundle state) {
        Bundle value = state.getBundle(STATE);
        if (value == null) return;
        KinopoiskImport.Row link = parse(value.getString("url", ""), "");
        if (link == null) return;
        pending = new KinopoiskImport.Row(link.id, link.type, value.getString("title", ""), value.getString("year", ""), 0);
        confirmed = value.getBoolean("confirmed");
        if (confirmed) store(pending);
        else inspect(pending);
    }

    private void clear() {
        pending = null;
        confirmed = false;
        close();
    }

    void close() {
        if (dialog != null) dialog.dismiss();
        dialog = null;
        field = null;
    }
}
