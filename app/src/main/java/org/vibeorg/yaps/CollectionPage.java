package org.vibeorg.yaps;

import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Collection destinations share the same shelves, covers and rows as their parent. */
final class CollectionPage extends ScrollView {
    static final String LATER = "watch_later", PURCHASES = "purchases", READING = "reading",
            TO_READ = "to_read", FINISHED = "finished_books";
    private final MainActivity host;
    private final IosShelfUi ui;
    private final CatalogShelves shelves;
    private final Catalog catalog;
    private final Library library;
    private final int shelf;
    private final String route;
    private final LinearLayout body;
    private final List<Catalog.Item> shelfItems, ownPlaylists;
    private List<Catalog.Item> tracks = Collections.emptyList();
    private LinearLayout trackActions;

    CollectionPage(MainActivity host, Catalog catalog, Library library, String route, int shelf,
                   List<Catalog.Item> shelfItems, List<Catalog.Item> ownPlaylists) {
        super(host);
        this.host = host;
        this.ui = new IosShelfUi(host);
        this.shelves = new CatalogShelves(host);
        this.catalog = catalog;
        this.library = library;
        this.route = route;
        this.shelf = shelf;
        this.shelfItems = shelfItems;
        this.ownPlaylists = ownPlaylists;
        setVerticalScrollBarEnabled(false);
        setBackgroundColor(Color.BLACK);
        body = ui.column();
        body.setPadding(0, hasHero() ? 0 : ui.dp(8), 0, host.chromeClearance() + ui.dp(16));
        addView(body, new ScrollView.LayoutParams(-1, -2));
        setTag(title(route, shelf));
        setTag(R.id.collection_route, route);
        if (shelf == 0 && ("cinema".equals(route) || "books".equals(route))) drawService();
        else if (isTracks()) drawTracks();
        else if (shelf == 0 && ("my_playlists".equals(route) || "playlist".equals(route))) drawPlaylists();
        else drawTable(items(route));
    }

    private boolean isTracks() { return "track".equals(route); }
    boolean hasHero() { return shelf == 0 && isTracks(); }

    private static String title(String route, int shelf) {
        switch (route) {
            case LATER: return "Буду смотреть";
            case PURCHASES: return "Покупки";
            case READING: return "Читаю";
            case TO_READ: return "Буду читать";
            case FINISHED: return "Прочитано";
            case "track": return shelf == 0 ? "Любимые треки" : "Скачанные треки";
            case "playlist": case "my_playlists": return shelf == 0 ? "Плейлисты" : "Скачанные плейлисты";
            default: return CollectionView.Section.title(route);
        }
    }

    private List<Catalog.Item> section(List<Catalog.Item> source, CollectionView.Section kind) {
        List<Catalog.Item> items = new ArrayList<>();
        for (Catalog.Item item : source) if (kind == CollectionView.Section.forItem(item)) items.add(item);
        return items;
    }

    private List<Catalog.Item> items(String group) {
        switch (group) {
            case LATER: case "cinema": return section(shelfItems, CollectionView.Section.CINEMA);
            case PURCHASES:
                List<Catalog.Item> purchases = new ArrayList<>();
                if (!host.isDemoMode()) {
                    for (String id : new String[]{"kp-1262160", "kp-1143242", "kp-447301", "kp-342"}) {
                        for (Catalog.Item item : catalog.local()) if (id.equals(item.id)) purchases.add(item);
                    }
                }
                return purchases;
            case READING:
                List<Catalog.Item> reading = library.startedItems(true);
                reading.removeIf(host::isBookFinished);
                return reading;
            case FINISHED:
                Map<String, Catalog.Item> finished = new LinkedHashMap<>();
                for (Catalog.Item item : library.startedItems(true)) {
                    if (host.finishedWholeText(item)) finished.put(item.key(), item);
                }
                for (Catalog.Item item : library.finishedBooks(!host.isDemoMode())) finished.putIfAbsent(item.key(), item);
                return new ArrayList<>(finished.values());
            case TO_READ: case "books": return section(shelfItems, CollectionView.Section.BOOKS);
            case "track": case "music": return section(shelfItems, CollectionView.Section.TRACKS);
            case "my_playlists": if (shelf == 0) return ownPlaylists;
                // Downloads contain one playlist list, without personal tabs.
            case "playlist":
                List<Catalog.Item> playlists = section(shelfItems, CollectionView.Section.PLAYLISTS);
                if (shelf == 0) playlists.removeIf(item -> item.id.startsWith("own-"));
                return playlists;
            case "artist": return section(shelfItems, CollectionView.Section.ARTISTS);
            case "album": return section(shelfItems, CollectionView.Section.ALBUMS);
            default: return Collections.emptyList();
        }
    }

    private void drawService() {
        if ("cinema".equals(route)) {
            List<Catalog.Item> watching = library.startedItems(false);
            watching.removeIf(item -> host.movieFraction(item) >= 1);
            drawRail("Смотрю", null, watching);
            drawRail(title(LATER, shelf), LATER, items(LATER));
            drawRail(title(PURCHASES, shelf), PURCHASES, items(PURCHASES));
        } else {
            for (String section : new String[]{READING, TO_READ, FINISHED}) {
                drawRail(title(section, shelf), section, items(section));
            }
        }
    }

    private void drawRail(String heading, String child, List<Catalog.Item> items) {
        boolean watching = child == null;
        ui.heading(body, heading, watching ? null : () -> host.openCollectionRoute(child, false), 16, 12);
        if (items.isEmpty()) { empty(); return; }
        body.addView(ui.rail(16, 8, (row, viewport) -> {
            boolean books = READING.equals(child) || TO_READ.equals(child) || FINISHED.equals(child);
            float slot = watching ? IosContentLayout.shelfCard(viewport, 2, 8, 360)
                    : books ? IosShelfUi.collectionBookSlot(viewport, items) : IosContentLayout.collectionCard(viewport);
            float start = 0;
            for (int i = 0; i < items.size(); i++) {
                Catalog.Item item = items.get(i);
                boolean audio = books && "audiobook".equals(item.type);
                float itemWidth = audio ? Math.round(slot * 1.5f) : slot;
                int w = Math.round(itemWidth);
                LinearLayout card;
                if (watching) {
                    card = shelves.resumeMovie(item, slot);
                } else {
                    card = ui.column();
                    int h = IosShelfUi.poster(item) ? Math.round(slot * 1.5f) : w;
                    card.addView(ui.artwork(item, w, h), new LinearLayout.LayoutParams(-1, ui.dp(h)));
                    if (LATER.equals(child) || PURCHASES.equals(child)) ui.addProgress(card, host.movieFraction(item));
                    if (READING.equals(child) || TO_READ.equals(child)) ui.addProgress(card, host.bookFraction(item));
                }
                String accessibility = item.title;
                if (READING.equals(child)) {
                    int percent = (int) Math.round(100 * host.bookFraction(item));
                    String label = percent + " %";
                    TextView progress = ui.text(label, 13, IosShelfUi.DIM_TEXT, true);
                    progress.setGravity(Gravity.CENTER);
                    progress.setPadding(0, ui.dp(4), 0, 0);
                    card.addView(progress, new LinearLayout.LayoutParams(-1, -2));
                    accessibility += ", прочитано " + label;
                }
                card.setContentDescription(accessibility);
                IosShelfUi.pressScale(card, .97f);
                card.setOnClickListener(v -> host.openCollectionItem(item));
                card.setOnLongClickListener(v -> { showMenu(item); return true; });
                // Round successive edges, so fractional card widths do not accumulate into a smaller peek.
                int end = ui.dp(start + itemWidth);
                LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(end - ui.dp(start), -2);
                if (i != items.size() - 1) box.rightMargin = ui.dp(start + itemWidth + 8) - end;
                start += itemWidth + 8;
                row.addView(CollectionView.withMenu(host, ui, card, item, () -> showMenu(item)), box);
            }
        }), new LinearLayout.LayoutParams(-1, -2));
    }

    private void drawPlaylists() {
        boolean mine = "my_playlists".equals(route);
        body.addView(ui.tabs(new String[]{"Мои", "Любимые"}, mine ? 0 : 1, true, index -> {
            if ((index == 0) != mine) host.openCollectionRoute(index == 0 ? "my_playlists" : "playlist", true);
        }), new LinearLayout.LayoutParams(-1, ui.dp(48)));
        drawTable(items(route));
    }

    private void drawTracks() {
        if (shelf == 1) AutoDownloadCard.addTo(body, host, null);
        tracks = items(route);
        if (hasHero()) {
            FrameLayout cover = new FrameLayout(host) {
                @Override protected void onMeasure(int widthSpec, int heightSpec) {
                    int size = MeasureSpec.getSize(widthSpec);
                    super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY));
                }
                @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
                    super.onSizeChanged(w, h, oldW, oldH);
                    View gradient = getChildAt(1);
                    gradient.setTranslationY(h * .6427f);
                    gradient.setPivotY(0);
                    gradient.setScaleY(.3573f);
                }
            };
            cover.addView(host.exactArtwork("mockLikedTracksCover", 0), new FrameLayout.LayoutParams(-1, -1));
            View gradient = new View(host);
            gradient.setBackground(ChromeFade.gradient(Color.BLACK, false));
            cover.addView(gradient, new FrameLayout.LayoutParams(-1, -1));
            body.addView(cover, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout header = ui.column();
        header.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(24));
        header.addView(ui.headline(title(route, shelf), hasHero() ? 40 : 32, Color.WHITE));
        header.addView(ui.text(trackCount(), 15, IosShelfUi.SUBTITLE, false));
        trackActions = ui.row();
        trackActions.setPadding(0, ui.dp(12), 0, 0);
        header.addView(trackActions);
        refreshTrackActions();
        LinearLayout.LayoutParams headerBox = new LinearLayout.LayoutParams(-1, -2);
        if (hasHero()) headerBox.topMargin = -ui.dp(79);
        body.addView(header, headerBox);
        if (tracks.isEmpty()) { empty(); return; }
        for (Catalog.Item item : tracks) {
            LinearLayout row = shelves.trackRow(item, () -> host.playSearchResult(item, tracks));
            row.setOnLongClickListener(v -> { showMenu(item); return true; });
            row.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
            row.addView(ui.icon("iconMore", "Действия " + item.title, 40, 20, IosShelfUi.SUBTITLE, () -> showMenu(item)));
            body.addView(row);
            ui.divider(body, 16, 16);
        }
    }

    private String trackCount() {
        int count = tracks.size(), units = count % 10, tens = count % 100;
        String form;
        if (tens >= 11 && tens <= 14) form = "треков";
        else if (units == 1) form = "трек";
        else if (units >= 2 && units <= 4) form = "трека";
        else form = "треков";
        return count + " " + form;
    }

    void refreshTrackActions() {
        if (trackActions == null) return;
        trackActions.removeAllViews();
        Catalog.Item current = host.chromeMusic();
        boolean inQueue = current != null && tracks.stream().anyMatch(item -> item.key().equals(current.key()));
        boolean playing = inQueue && host.chromeMusicPlaying();
        String label = playing ? "Пауза" : "Слушать";
        View play = host.detailButton(label, playing ? "iconPause" : "iconPlay", label, 40, true, () -> {
            if (inQueue) host.toggleChromePlayer();
            else if (!tracks.isEmpty()) host.playSearchResult(tracks.get(0), tracks);
        });
        play.setEnabled(!tracks.isEmpty());
        trackActions.addView(play, new LinearLayout.LayoutParams(-2, ui.dp(40)));
        if (!hasHero()) return;
        trackActions.addView(new View(host), new LinearLayout.LayoutParams(0, 1, 1));
        boolean downloaded = !tracks.isEmpty() && tracks.stream().allMatch(library::isDownloaded);
        View download = host.detailButton("", "iconDownload", downloaded ? "Удалить из скачанного" : "Скачать все", 40, false,
                () -> host.downloadCollectionTracks(tracks));
        download.setEnabled(!tracks.isEmpty());
        trackActions.addView(download, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));
        View share = host.detailButton("", "iconShare", "Поделиться", 40, false,
                () -> host.share(new Catalog.Item("saved-tracks", "playlist", title(route, shelf),
                        trackCount(), "", "asset:mockLikedTracksCover", "", "")));
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40));
        box.leftMargin = ui.dp(6);
        trackActions.addView(share, box);
    }

    private void drawTable(List<Catalog.Item> items) {
        if (items.isEmpty()) { empty(); return; }
        for (Catalog.Item item : items) {
            LinearLayout row = ui.row();
            row.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
            int height = IosShelfUi.poster(item) ? 120 : 80;
            row.addView(ui.artwork(item, 80, height), new LinearLayout.LayoutParams(ui.dp(80), ui.dp(height)));
            LinearLayout names = ui.column();
            TextView name = ui.text(item.title, 18, Color.WHITE, true);
            ui.lines(name, 2);
            names.addView(name);
            if (!item.subtitle.isEmpty()) {
                TextView subtitle = ui.text(item.subtitle, 15, IosShelfUi.SUBTITLE, false);
                ui.lines(subtitle, 2);
                names.addView(subtitle);
            }
            LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(0, -2, 1);
            box.leftMargin = ui.dp(12);
            row.addView(names, box);
            row.addView(ui.icon("iconMore", "Действия " + item.title, 40, 20, IosShelfUi.SUBTITLE, () -> showMenu(item)));
            row.setOnClickListener(v -> {
                if ("track".equals(item.type)) host.playSearchResult(item, items);
                else host.openCollectionItem(item);
            });
            row.setOnLongClickListener(v -> { showMenu(item); return true; });
            body.addView(row);
            ui.divider(body, 16, 16);
        }
    }

    private void empty() {
        TextView empty = ui.text("Здесь пока пусто", 15, IosShelfUi.SUBTITLE, false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(16));
        body.addView(empty);
    }

    private void showMenu(Catalog.Item item) {
        host.collectionMenu(item, shelf, () -> host.openCollectionRoute(route, true));
    }
}
