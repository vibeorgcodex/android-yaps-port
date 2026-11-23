package org.vibeorg.yaps;

import android.graphics.Color;
import android.os.Bundle;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The scrollable MovieScreen. The destination owns selection and scroll, including while another title is open. */
final class MovieDetailView extends ScrollView {
    private static final Pattern EPISODE = Pattern.compile("-s(\\d+)e(\\d+)$");
    private final MainActivity host;
    private final IosShelfUi ui;
    private final DetailSections sections;
    private final LinearLayout page;
    private final TreeMap<Integer, List<Catalog.Item>> seasons = new TreeMap<>();
    private FilmFacts facts;
    private int selectedSeason;
    private boolean expanded;
    private Catalog.Item lastEpisode;
    private int preferredSeason;
    private Bundle restoredEpisodeList;

    MovieDetailView(MainActivity host, Catalog catalog, Executor worker, Catalog.Item seed) {
        super(host);
        this.host = host;
        ui = new IosShelfUi(host);
        sections = new DetailSections(host);
        setVerticalScrollBarEnabled(false);
        page = ui.column();
        page.setPadding(0, 0, 0, ui.dp(108));
        addView(page);
        JSONObject seeds = host.usesPersonalCatalog() ? new JSONObject() : FilmFacts.index(host);
        List<Catalog.Item> catalogue = catalog.local();
        facts = new FilmFacts(seed, null, seeds, catalogue);
        setTag(facts.item);
        lastEpisode = host.lastViewedEpisode(seed);
        if (lastEpisode != null) preferredSeason = seasonOf(lastEpisode);
        List<Catalog.Item> bundled = catalog.bundledChildren(seed);
        setEpisodes(bundled);
        render();
        if (host.usesPersonalCatalog()) return;
        worker.execute(() -> {
            JSONObject row = catalog.movieFactsRow(seed);
            List<Catalog.Item> episodes = catalog.children(seed);
            if (row == null && episodes.equals(bundled)) return;
            FilmFacts refreshed = row == null ? null : new FilmFacts(seed, row, seeds, catalogue);
            host.runOnUiThread(() -> {
                if (host.isDestroyed()) return;
                int offset = getScrollY();
                if (refreshed != null) facts = refreshed;
                setTag(facts.item);
                setEpisodes(episodes);
                render();
                host.updateMovieActions(MovieDetailView.this);
                post(() -> scrollTo(0, offset));
                if (restoredEpisodeList != null && isAttachedToWindow()) restoreEpisodeList(restoredEpisodeList);
            });
        });
    }

    private void setEpisodes(List<Catalog.Item> episodes) {
        seasons.clear();
        for (Catalog.Item episode : episodes) {
            int season = seasonOf(episode);
            if (season > 0) seasons.computeIfAbsent(season, ignored -> new ArrayList<>()).add(episode);
        }
        if (seasons.containsKey(preferredSeason)) selectedSeason = preferredSeason;
        else if (!seasons.isEmpty() && !seasons.containsKey(selectedSeason)) selectedSeason = seasons.firstKey();
    }

    private static int seasonOf(Catalog.Item episode) {
        Matcher number = EPISODE.matcher(episode.id);
        if (number.find()) {
            try { return Integer.parseInt(number.group(1)); }
            catch (NumberFormatException ignored) { /* Outside the range of season numbers. */ }
        }
        return 0;
    }

    void savePosition(Bundle state) {
        state.putInt("movieSeason", selectedSeason);
        state.putBoolean("movieSynopsisExpanded", expanded);
        state.putInt("movieScroll", getScrollY());
    }

    void restorePosition(Bundle state) {
        preferredSeason = state.getInt("movieSeason", preferredSeason);
        if (seasons.containsKey(preferredSeason)) selectedSeason = preferredSeason;
        expanded = state.getBoolean("movieSynopsisExpanded");
        render();
        post(() -> scrollTo(0, state.getInt("movieScroll")));
    }

    String titleLogo() {
        return facts.logo;
    }

    Catalog.Item previewItem() {
        List<Catalog.Item> episodes = seasons.get(selectedSeason);
        if (episodes == null || episodes.isEmpty()) return facts.item;
        if (lastEpisode != null) {
            for (Catalog.Item episode : episodes) if (episode.id.equals(lastEpisode.id)) return episode;
        }
        return episodes.get(0);
    }

    void watch() {
        playPreview(previewItem());
    }

    private void playPreview(Catalog.Item target) {
        List<Catalog.Item> episodes = seasons.get(seasonOf(target));
        if (episodes == null || episodes.isEmpty()) host.play(target, Collections.emptyList());
        else {
            lastEpisode = target;
            host.playChild(facts.item, target, episodes);
        }
    }

    private void render() {
        page.removeAllViews();
        page.addView(EntityHeaderView.movie(host, facts.item, facts));
        LinearLayout content = ui.column();
        content.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        content.setClipToPadding(false);
        page.addView(content);
        if (!seasons.isEmpty()) episodes(content);
        preview(content);
        if (!facts.synopsis.isEmpty()) synopsis(content);
        int peopleWidth = Math.min(160, Math.max(84, Math.round((viewportDp() - 48) / 3.2f)));
        if (!facts.cast.isEmpty()) {
            sections.shelf(content, "В главных ролях", facts.cast, peopleWidth, true, this::openPerson)
                    .setId(R.id.movie_cast);
        }
        if (!facts.crew.isEmpty()) {
            sections.shelf(content, "Съёмочная группа", facts.crew, peopleWidth, true, this::openPerson)
                    .setId(R.id.movie_crew);
        }
        details(content);
        if (!"episode".equals(facts.item.type)) host.addRating(content, facts.item);
        similar(content);
    }

    private void openPerson(Catalog.Item person) {
        host.showDetail(person, facts.item);
    }

    private void preview(LinearLayout content) {
        Catalog.Item target = previewItem();
        if (host.usesPersonalCatalog() && target.media.isEmpty()) return;
        String source = host.usesPersonalCatalog() ? target.title : OpenMedia.videoCaption(target);
        String action = OpenMedia.videoActionLabel(target);
        FrameLayout tile = new FrameLayout(host);
        tile.setBackground(ui.capsule(MainActivity.PANEL, 20));
        tile.setClipToOutline(true);
        int height = Math.min(Math.round((viewportDp() - 32) * 1.25f),
                Math.max(156, host.getResources().getConfiguration().screenHeightDp - 120));
        LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(-1, ui.dp(height));
        frame.topMargin = ui.dp(16);
        content.addView(tile, frame);
        String still = host.usesPersonalCatalog() ? "" : OpenMedia.videoArtwork(target);
        View artwork = still.isEmpty() ? host.art(facts.item, 0) : host.exactArtwork(still, 0);
        tile.addView(artwork, new FrameLayout.LayoutParams(-1, -1));
        View fade = new View(host);
        fade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.TRANSPARENT, 0x18000000, 0xe6000000}));
        tile.addView(fade, new FrameLayout.LayoutParams(-1, -1));
        tile.addView(ui.icon("iconPlay", null, 52, 32, Color.WHITE, null),
                new FrameLayout.LayoutParams(ui.dp(52), ui.dp(52), Gravity.CENTER));
        LinearLayout caption = ui.column();
        caption.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(24));
        caption.addView(ui.headline(action, 24, Color.WHITE));
        if (!source.isEmpty()) caption.addView(ui.text(source, 15, 0xe6ffffff, false));
        tile.addView(caption, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        tile.setContentDescription(source.isEmpty() ? action : action + ", " + source);
        tile.setOnClickListener(v -> playPreview(target));
    }

    private void synopsis(LinearLayout content) {
        LinearLayout block = ui.column();
        block.setPadding(0, ui.dp(20), 0, ui.dp(8));
        content.addView(block);
        drawSynopsis(block);
    }

    private void drawSynopsis(LinearLayout block) {
        block.removeAllViews();
        String text = facts.synopsis;
        boolean longText = text.length() > 500;
        if (!expanded && longText) {
            int cut = text.lastIndexOf(' ', 500);
            text = text.substring(0, cut > 0 ? cut : 500).trim() + "…";
        }
        String[] paragraphs = text.split("\\n+");
        for (int i = 0; i < paragraphs.length; i++) {
            if (paragraphs[i].trim().isEmpty()) continue;
            TextView paragraph = ui.text(paragraphs[i].trim(), 18, Color.WHITE, false);
            paragraph.setPadding(ui.dp(i % 2 == 0 ? 8 : 32), ui.dp(8),
                    ui.dp(i % 2 == 0 ? 32 : 0), ui.dp(8));
            block.addView(paragraph);
        }
        if (longText) {
            TextView more = ui.text(expanded ? "Свернуть" : "Читать полностью", 16, Color.WHITE, true);
            more.setPadding(ui.dp(8), ui.dp(8), 0, ui.dp(8));
            more.setMinimumHeight(ui.dp(44));
            more.setOnClickListener(v -> {
                expanded = !expanded;
                drawSynopsis(block);
            });
            block.addView(more);
        }
    }

    void restoreEpisodeList(Bundle frame) {
        if (seasons.isEmpty()) {
            restoredEpisodeList = frame;
            return;
        }
        restoredEpisodeList = null;
        int season = frame.getInt("episodeSeason", selectedSeason);
        SeriesEpisodesView destination = new SeriesEpisodesView(host, facts.item, seasons,
                seasons.containsKey(season) ? season : selectedSeason, this::selectSeason);
        host.push(destination);
        destination.restoreList(frame);
    }

    private void episodes(LinearLayout content) {
        sections.heading(content, "Сезоны и эпизоды", () ->
                host.push(new SeriesEpisodesView(host, facts.item, seasons, selectedSeason, this::selectSeason)));
        List<Integer> numbers = new ArrayList<>(seasons.keySet());
        LinearLayout controls = ui.column();
        controls.setId(R.id.movie_seasons);
        content.addView(controls);
        HorizontalScrollView scroller = ui.horizontalScroll();
        scroller.setId(R.id.movie_episodes);
        scroller.setClipToPadding(false);
        scroller.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        LinearLayout strip = ui.row();
        scroller.addView(strip);
        if (numbers.size() > 1) {
            String[] labels = new String[numbers.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = "Сезон " + numbers.get(i);
            controls.addView(ui.tabs(labels, numbers.indexOf(selectedSeason), true, i -> selectSeason(numbers.get(i))));
        } else controls.addView(ui.text("Сезон " + selectedSeason, 15, MainActivity.SUBTLE, true));
        LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(-1, -2);
        frame.topMargin = ui.dp(12);
        frame.leftMargin = frame.rightMargin = -ui.dp(16);
        content.addView(scroller, frame);
        episodeStrip(strip);
    }

    private void selectSeason(int number) {
        if (selectedSeason == number) return;
        selectedSeason = number;
        preferredSeason = number;
        int offset = getScrollY();
        render();
        host.updateMovieActions(this);
        post(() -> scrollTo(0, offset));
    }

    private void episodeStrip(LinearLayout strip) {
        strip.removeAllViews();
        List<Catalog.Item> episodes = seasons.get(selectedSeason);
        int width = Math.round(IosContentLayout.shelfCard(viewportDp(), 1, 8, 244));
        // The full season is available in the virtualized list. Keep the title carousel bounded.
        for (Catalog.Item episode : episodes.subList(0, Math.min(12, episodes.size()))) {
            LinearLayout.LayoutParams card = new LinearLayout.LayoutParams(ui.dp(width), -2);
            card.rightMargin = ui.dp(8);
            strip.addView(sections.card(episode, width, Math.round(width * 9f / 16f), false,
                    this::playPreview), card);
        }
    }

    private void details(LinearLayout content) {
        Map<String,String> rows = new LinkedHashMap<>(facts.rows);
        int rating = host.importedRating(facts.item);
        if (rating > 0) rows.put("Моя оценка", rating + " / 10");
        if (rows.isEmpty()) return;
        sections.heading(content, "Подробности");
        LinearLayout table = ui.column();
        table.setId(R.id.movie_facts);
        content.addView(table);
        int labelWidth = Math.min(128, (viewportDp() - 32) / 3);
        for (Map.Entry<String, String> fact : rows.entrySet()) {
            LinearLayout row = ui.row();
            row.setGravity(Gravity.TOP);
            row.setPadding(0, ui.dp(14), 0, ui.dp(14));
            TextView label = ui.text(fact.getKey(), 15, IosShelfUi.SUBTITLE, false);
            label.setPadding(ui.dp(8), 0, ui.dp(8), 0);
            row.addView(label, new LinearLayout.LayoutParams(ui.dp(labelWidth), -2));
            row.addView(ui.text(fact.getValue(), 16, Color.WHITE, false), new LinearLayout.LayoutParams(0, -2, 1));
            table.addView(row);
            ui.divider(table, 0, 0);
        }
        if (!facts.item.url.isEmpty()) {
            ui.menuRow(table, null, "Открыть источник", "", () -> host.openSource(facts.item.url));
        }
    }

    private void similar(LinearLayout content) {
        if (facts.similar.isEmpty()) return;
        sections.heading(content, "Похожее");
        LinearLayout grid = ui.column();
        grid.setId(R.id.movie_related);
        content.addView(grid);
        int width = (viewportDp() - 44) / 3;
        for (int start = 0; start < facts.similar.size(); start += 3) {
            LinearLayout row = ui.row();
            LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(-1, -2);
            line.topMargin = ui.dp(8);
            grid.addView(row, line);
            for (int column = 0; column < 3; column++) {
                LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, -2, 1);
                if (column > 0) cell.leftMargin = ui.dp(6);
                int index = start + column;
                if (index >= facts.similar.size()) row.addView(new View(host), cell);
                else row.addView(sections.card(facts.similar.get(index), width,
                        Math.round(width * 1.5f), false, host::open), cell);
            }
        }
    }

    private int viewportDp() {
        int actual = getWidth() > 0 ? Math.round(getWidth() / getResources().getDisplayMetrics().density)
                : host.getResources().getConfiguration().screenWidthDp;
        return Math.max(150, Math.min(1100, actual));
    }
}
