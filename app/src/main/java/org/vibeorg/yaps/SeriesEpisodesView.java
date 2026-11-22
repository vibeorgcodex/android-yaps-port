package org.vibeorg.yaps;

import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.IntConsumer;

/** Pinned season chips and recycled episode rows from SeriesEpisodesScreen. */
final class SeriesEpisodesView extends LinearLayout {
    private final MainActivity host;
    private final IosShelfUi ui;
    private final Catalog.Item parent;
    private final SortedMap<Integer,List<Catalog.Item>> seasons;
    private final List<Integer> numbers;
    private final String[] labels;
    private final LinearLayout filters;
    private final ListView list;
    private final IntConsumer selection;
    private List<Catalog.Item> episodes;
    private int selectedSeason;

    SeriesEpisodesView(MainActivity host, Catalog.Item parent, SortedMap<Integer,List<Catalog.Item>> source,
                       int selectedSeason, IntConsumer selection) {
        super(host);
        this.host = host;
        this.parent = parent;
        this.selection = selection;
        ui = new IosShelfUi(host);
        seasons = new TreeMap<>(source);
        numbers = new ArrayList<>(seasons.keySet());
        labels = new String[numbers.size()];
        for (int i = 0; i < labels.length; i++) {
            int season = numbers.get(i);
            labels[i] = season + " сезон, " + countText(seasons.get(season).size());
        }
        setOrientation(VERTICAL);
        setTag(parent.title);
        filters = ui.column();
        filters.setPadding(0, ui.dp(8), 0, ui.dp(8));
        addView(filters);
        list = new ListView(host);
        list.setDivider(null);
        list.setVerticalScrollBarEnabled(false);
        list.setPadding(ui.dp(16), 0, ui.dp(16), host.chromeClearance() + ui.dp(16));
        list.setClipToPadding(false);
        list.setOnItemClickListener((view, cell, index, id) -> host.playChild(parent, episodes.get(index), episodes));
        addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        select(selectedSeason);
    }

    private static String countText(int count) {
        int units = count % 10, teens = count % 100;
        String form = units == 1 && teens != 11 ? "серия"
                : units >= 2 && units <= 4 && (teens < 12 || teens > 14) ? "серии" : "серий";
        return count + " " + form;
    }

    void saveRoute(Bundle frame) {
        frame.putInt("episodeSeason", selectedSeason);
        frame.putInt("episodeFirst", list.getFirstVisiblePosition());
        View first = list.getChildAt(0);
        frame.putInt("episodeTop", first == null ? 0 : first.getTop());
    }

    void restoreList(Bundle frame) {
        list.setSelectionFromTop(frame.getInt("episodeFirst"), frame.getInt("episodeTop"));
    }

    private void select(int number) {
        selectedSeason = number;
        episodes = seasons.get(number);
        selection.accept(number);
        filters.removeAllViews();
        filters.addView(ui.tabs(labels, numbers.indexOf(number), true, i -> select(numbers.get(i))));
        list.setAdapter(new EpisodeRows());
    }

    private final class EpisodeRows extends BaseAdapter {
        @Override public int getCount() { return episodes.size(); }
        @Override public Catalog.Item getItem(int index) { return episodes.get(index); }
        @Override public long getItemId(int index) { return index; }

        @Override public View getView(int index, View convertView, ViewGroup container) {
            EpisodeRow row = convertView == null ? new EpisodeRow() : (EpisodeRow) convertView;
            row.bind(getItem(index));
            return row;
        }
    }

    private final class EpisodeRow extends LinearLayout {
        final FrameLayout artwork;
        final TextView title, detail;

        EpisodeRow() {
            super(host);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(0, ui.dp(8), 0, ui.dp(8));
            artwork = new FrameLayout(host);
            addView(artwork, new LinearLayout.LayoutParams(ui.dp(96), ui.dp(54)));
            LinearLayout copy = ui.column();
            copy.setPadding(ui.dp(12), 0, 0, 0);
            title = ui.text("", 16, MainActivity.INK, true);
            ui.lines(title, 2);
            detail = ui.text("", 15, IosShelfUi.SUBTITLE, false);
            copy.addView(title);
            copy.addView(detail);
            addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        }

        void bind(Catalog.Item episode) {
            title.setText(episode.title);
            detail.setText(episode.subtitle + (episode.duration >= 60 ? " • " + episode.duration / 60 + " мин" : ""));
            artwork.removeAllViews();
            artwork.addView(host.art(episode, 8));
        }
    }
}
