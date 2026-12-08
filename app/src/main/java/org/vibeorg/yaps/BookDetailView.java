package org.vibeorg.yaps;

import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** One work with text and audio versions, backed by the reader and the shared audio queue. */
final class BookDetailView extends ScrollView {
    private final MainActivity host;
    private final IosShelfUi ui;
    private final Catalog catalog;
    private final ExecutorService network;
    private Future<?> printTask, audioTask;
    private int generation;
    private boolean printComplete, audioComplete;
    private final LinearLayout content, names, stats, actions, sections;
    private final BookCoverPager covers;
    private final Catalog.Item selected;
    private final boolean publicEdition;
    private final Catalog.Item ownerEdition;
    private final String bundledText;
    private final BookMetrics metrics;
    private BookVersions.Print print;
    private BookVersions.Audio audio;
    private List<Catalog.Item> editions, readTogether, listenTogether = Collections.emptyList();
    private boolean audioSelected;

    static BookDetailView create(MainActivity host, Catalog catalog, ExecutorService network, Catalog.Item item) {
        return new BookDetailView(host, catalog, network, item);
    }

    private BookDetailView(MainActivity host, Catalog catalog, ExecutorService network, Catalog.Item item) {
        super(host);
        this.host = host;
        this.catalog = catalog;
        this.network = network;
        ui = new IosShelfUi(host);
        setTag(item);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);
        selected = item;
        publicEdition = catalog.publicBooks.contains(item);
        ownerEdition = publicEdition ? catalog.publicBooks.ownedEdition(item) : null;
        Catalog.Item work = BookVersions.printEdition(catalog, item);
        bundledText = work.description.isEmpty() ? OpenMedia.synopsisExcerpt(host, work) : "";
        metrics = new BookMetrics(work);
        print = new BookVersions.Print(work, new JSONObject());
        audio = BookVersions.availableAudio(catalog, work, item);
        editions = BookVersions.localShelf(catalog, work, true);
        readTogether = BookVersions.recommendations(catalog.local(), work, "book", BookVersions.localShelf(catalog, work, false));
        listenTogether = BookVersions.recommendations(catalog.local(), work, "audiobook", Collections.emptyList());
        content = ui.column();
        addView(content);
        Catalog.Item initialAudio = "audiobook".equals(item.type) ? item
                : BookVersions.usesExample(audio, work) ? null : audio.album;
        covers = new BookCoverPager(host, work, initialAudio, page -> {
            audioSelected = page == 1;
            renderVersion();
            host.bookEditionChanged(this);
        });
        content.addView(covers, new LinearLayout.LayoutParams(-1, -2));
        names = ui.column();
        names.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        content.addView(names);
        stats = ui.row();
        stats.setGravity(Gravity.CENTER);
        stats.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        content.addView(stats);
        actions = ui.row();
        actions.setGravity(Gravity.CENTER);
        actions.setId(R.id.detail_actions);
        actions.setPadding(ui.dp(8), ui.dp(20), ui.dp(8), ui.dp(20));
        content.addView(actions);
        sections = ui.column();
        content.addView(sections);
        renderNames();
        renderVersion();
        if ("audiobook".equals(item.type)) covers.restorePage(1);
    }

    Catalog.Item currentEdition() {
        if (audioSelected && "audiobook".equals(selected.type)) return selected;
        if (audioSelected && audio.album != null && !BookVersions.usesExample(audio, print.item)) return audio.album;
        return print.item;
    }

    void savePosition(android.os.Bundle state) {
        state.putBoolean("bookAudioSelected", audioSelected);
        state.putInt("bookScroll", getScrollY());
    }

    void restorePosition(android.os.Bundle state) {
        covers.restorePage(state.getBoolean("bookAudioSelected") ? 1 : 0);
        int offset = state.getInt("bookScroll");
        if (offset > 0) post(() -> scrollTo(0, offset));
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (host.usesPersonalCatalog() || publicEdition) return;
        int ticket = ++generation;
        Catalog.Item item = print.item;
        if (!item.subtitle.isEmpty() || printComplete) startAudio(ticket, item);
        if (printComplete) return;
        printTask = network.submit(() -> {
            BookVersions.Print result = BookVersions.print(catalog, item);
            publish(ticket, () -> {
                print = result;
                if ("book".equals(selected.type)) setTag(result.item);
                renderNames();
                renderVersion();
                startAudio(ticket, result.item);
            });
            if (Thread.currentThread().isInterrupted()) return;
            List<Catalog.Item> versions = BookVersions.printShelf(catalog, result.item, true);
            publish(ticket, () -> {
                editions = versions;
                renderSections();
            });
            if (Thread.currentThread().isInterrupted()) return;
            List<Catalog.Item> related = BookVersions.printShelf(catalog, result.item, false);
            publish(ticket, () -> {
                readTogether = BookVersions.recommendations(catalog.local(), result.item, "book", related);
                printComplete = true;
                if (!audioSelected) renderSections();
            });
        });
    }

    private void startAudio(int ticket, Catalog.Item work) {
        if (audioTask != null || audioComplete) return;
        audioTask = network.submit(() -> {
            BookVersions.Audio found = BookVersions.audio(catalog, work, selected);
            publish(ticket, () -> {
                if (found.playable()) {
                    audio = found;
                    if (found.album != null && !BookVersions.usesExample(found, work))
                        covers.setAudioCover("audiobook".equals(selected.type) && (!selected.image.isEmpty()
                                || !selected.key().equals(found.album.key())) ? selected : found.album);
                }
                renderVersion();
            });
            if (Thread.currentThread().isInterrupted()) return;
            List<Catalog.Item> related = BookVersions.audioRelated(catalog, work, found.album);
            publish(ticket, () -> {
                listenTogether = BookVersions.recommendations(catalog.local(), work, "audiobook", related);
                audioComplete = true;
                if (audioSelected) renderSections();
            });
        });
    }

    private void publish(int ticket, Runnable update) {
        host.runOnUiThread(() -> {
            if (ticket == generation && !host.isDestroyed() && !host.isFinishing()) update.run();
        });
    }

    @Override protected void onDetachedFromWindow() {
        generation++;
        if (printTask != null) printTask.cancel(true);
        if (audioTask != null) audioTask.cancel(true);
        printTask = null;
        audioTask = null;
        super.onDetachedFromWindow();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int top = host.entitySafeTop() + ui.dp(48);
        int bottom = host.chromeClearance() + ui.dp(48);
        if (content.getPaddingTop() != top || content.getPaddingBottom() != bottom) {
            content.setPadding(0, top, 0, bottom);
        }
        int width = MeasureSpec.getSize(widthSpec);
        int preferredWidth = ui.dp(88);
        for (int i = 0; i < stats.getChildCount(); i++) {
            LinearLayout cell = (LinearLayout) stats.getChildAt(i);
            TextView caption = (TextView) cell.getChildAt(1);
            int ink = (int) Math.ceil(caption.getPaint().measureText(caption.getText().toString()));
            preferredWidth = Math.max(preferredWidth, ink + ui.dp(2));
        }
        int statWidth = Math.min(preferredWidth, Math.max(1, (width - stats.getPaddingLeft() - stats.getPaddingRight())
                / Math.max(1, stats.getChildCount())));
        for (int i = 0; i < stats.getChildCount(); i++) {
            View stat = stats.getChildAt(i);
            if (stat.getLayoutParams().width != statWidth) {
                stat.getLayoutParams().width = statWidth;
                stat.forceLayout();
                stats.forceLayout();
            }
        }
        int free = MeasureSpec.getSize(heightSpec) - host.chromeClearance() - top - ui.dp(24);
        int childWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
        int wrap = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        names.measure(childWidth, wrap);
        actions.measure(childWidth, wrap);
        free -= names.getMeasuredHeight() + actions.getMeasuredHeight() - actions.getPaddingBottom();
        if (stats.getVisibility() == VISIBLE) {
            stats.measure(childWidth, wrap);
            free -= stats.getMeasuredHeight();
        }
        // The original 252 dp cover may shrink in short windows so the first primary action
        // remains above the floating search and player. Longer pages continue scrolling.
        covers.limitHeight(Math.max(ui.dp(100), free));
        super.onMeasure(widthSpec, heightSpec);
    }

    private void renderNames() {
        names.removeAllViews();
        TextView title = ui.headline(print.item.title, 24, Color.WHITE);
        title.setGravity(Gravity.CENTER);
        title.setId(R.id.detail_entity_title);
        names.addView(title);
        if (!print.item.subtitle.isEmpty()) {
            TextView author = ui.text(print.item.subtitle, 16, IosShelfUi.SUBTITLE, false);
            author.setGravity(Gravity.CENTER);
            author.setPadding(0, ui.dp(8), 0, 0);
            names.addView(author);
        }
    }

    private void renderVersion() {
        stats.removeAllViews();
        boolean actualRecording = !BookVersions.usesExample(audio, print.item);
        if (host.usesPersonalCatalog() || publicEdition) {
            JSONObject fields = editionDetails(selected);
            if (!audioSelected && fields!=null && !fields.optString("pages").isEmpty()) addStat(fields.optString("pages"),"Страницы");
        } else if (audioSelected) {
            addStat(BookVersions.statHours(metrics.duration(actualRecording ? audio.duration : 0, print.pages)), "Часов");
            addStat(BookVersions.statCount(metrics.listeners(actualRecording ? audio.listens : -1)), "Прослушивания");
        } else {
            addStat(Integer.toString(metrics.pages(print.pages)), "Страницы");
            addStat(BookVersions.statCount(metrics.readers(print.readers)), "Читатели");
        }
        actions.removeAllViews();
        String readAction = publicEdition && ownerEdition == null && publicAction("book") ? "Читать в Яндекс Книгах" : "Читать";
        View read = host.detailButton("Читать", "iconRead", readAction, 48, !audioSelected, () -> {
            if (audioSelected) covers.settle(0);
            else if (publicEdition) openPublicEdition(false);
            else host.read(print.item);
        });
        if (publicEdition ? !publicAction("book") : host.usesPersonalCatalog()
                && (!"book".equals(print.item.type) || print.item.media.isEmpty() && print.item.text.isEmpty())) {
            read.setEnabled(false);
            read.setAlpha(.42f);
        }
        read.setId(R.id.book_read_action);
        actions.addView(read, new LinearLayout.LayoutParams(-2, ui.dp(48)));
        String listenAction = publicEdition && ownerEdition == null && publicAction("audiobook") ? "Слушать в Яндекс Книгах" : "Слушать";
        View listen = host.detailButton("Слушать", "iconHeadphones", listenAction, 52, audioSelected, () -> {
            if (!audioSelected) covers.settle(1);
            else if (publicEdition) openPublicEdition(true);
            else host.playBookAudio(print.item, audio, currentEdition());
        });
        LinearLayout.LayoutParams listenBox = new LinearLayout.LayoutParams(-2, ui.dp(52));
        listenBox.leftMargin = ui.dp(8);
        if (publicEdition ? !publicAction("audiobook") : host.usesPersonalCatalog() && !audio.playable()) {
            listen.setEnabled(false);
            listen.setAlpha(.42f);
        }
        actions.addView(listen, listenBox);
        renderSections();
    }

    private JSONObject editionDetails(Catalog.Item item) {
        return publicEdition ? catalog.publicBooks.edition(item)
                : catalog.personal == null ? null : catalog.personal.edition(item);
    }

    private boolean publicAction(String kind) {
        return kind.equals(selected.type) && (ownerEdition != null || !catalog.publicBooks.editionLink(selected).isEmpty());
    }

    private void openPublicEdition(boolean audio) {
        if (!publicAction(audio ? "audiobook" : "book")) return;
        if (ownerEdition != null) host.openRecent(ownerEdition);
        else host.openSource(catalog.publicBooks.editionLink(selected));
    }

    private void addStat(String value, String label) {
        LinearLayout stat = ui.column();
        stat.setGravity(Gravity.CENTER);
        stat.setPadding(0, ui.dp(8), 0, 0);
        TextView number = ui.text(value, 18, Color.WHITE, true);
        TextView caption = ui.text(label, 13, IosShelfUi.SUBTITLE, false);
        number.setGravity(Gravity.CENTER);
        caption.setGravity(Gravity.CENTER);
        caption.setSingleLine(true);
        stat.setContentDescription(value + " " + label);
        stat.addView(number);
        stat.addView(caption);
        stats.addView(stat, new LinearLayout.LayoutParams(ui.dp(88), -2));
    }

    private void renderSections() {
        sections.removeAllViews();
        LinearLayout body = ui.column();
        body.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        sections.addView(body);
        boolean realAudio = audioSelected && audio.album != null && !BookVersions.usesExample(audio, print.item);
        String synopsis = host.usesPersonalCatalog() || publicEdition ? selected.description : BookDescriptions.synopsis(print.item, bundledText);
        if (!synopsis.isEmpty()) {
            if ((publicEdition || host.usesPersonalCatalog()) && synopsis.length() > 120)
                body.addView(ui.headline("О книге", 24, Color.WHITE));
            TextView description = ui.text(Catalog.bindShortWords(synopsis), 16, Color.WHITE, false);
            description.setLineSpacing(ui.dp(3), 1);
            description.setPadding(0, ui.dp(16), 0, 0);
            body.addView(description);
        }
        LinearLayout details = ui.column();
        if (host.usesPersonalCatalog() || publicEdition) {
            Catalog.Item edition = publicEdition ? selected : currentEdition();
            JSONObject info = editionDetails(edition);
            addDetail(details, "Формат", audioSelected ? "Аудиокнига" : "Электронная книга");
            addDetail(details,"Автор",edition.subtitle);
            if (info != null) {
                org.json.JSONArray narrators=info.optJSONArray("readers");
                if (narrators!=null) {
                    List<String> people=new ArrayList<>();
                    for (int i=0;i<narrators.length();i++) people.add(narrators.optString(i));
                    addDetail(details,"Читают",String.join(", ",people));
                }
                for (String[] fact : new String[][]{{"publisher","Издательство"},{"isbn","ISBN"},{"pages","Страницы"},
                        {"age","Возраст"},{"publicationDate","Дата издания"},{"language","Язык"}}) addDetail(details,fact[1],info.optString(fact[0]));
            }
            if (details.getChildCount()>0) { body.addView(ui.headline("Детали",24,Color.WHITE)); body.addView(details); }
            if (!publicEdition && !edition.url.isEmpty()) body.addView(host.detailButton("Открыть в Яндекс Книгах","iconChevronRight","Открыть в Яндекс Книгах",48,true,
                    () -> host.openSource(edition.url)));
            return;
        }
        addDetail(details, "Автор", print.item.subtitle);
        addDetail(details, "Формат", audioSelected ? "Аудиокнига" : "Электронная книга");
        if (realAudio && audio.chapterCount > 0) {
            addDetail(details, "Оглавление", audio.chapterCount + " "
                    + BookVersions.plural(audio.chapterCount, "глава", "главы", "глав"));
        }
        if (!print.item.altTitle.isEmpty() && !print.item.title.equalsIgnoreCase(print.item.altTitle)) {
            addDetail(details, "Оригинальное название", print.item.altTitle);
        }
        addDetail(details, "Первая публикация", BookDescriptions.originalYear(print.item));
        addDetail(details, "Возраст", print.maturity);
        if (realAudio && audio.album.media.isEmpty() && !audio.album.subtitle.equalsIgnoreCase(print.item.subtitle)) {
            addDetail(details, "Исполнитель", audio.album.subtitle);
        }
        addDetail(details, "Издательство", audioSelected ? audio.label : print.publisher);
        if (!audioSelected) addDetail(details, "Дата издания", print.published);
        String source = realAudio ? audio.album.source : print.item.source;
        if (source.startsWith("https://")) {
            String site = android.net.Uri.parse(source).getHost();
            if (site != null) {
                addDetail(details, "Источник", site);
                View credit = details.getChildAt(details.getChildCount() - 1);
                credit.setContentDescription("Открыть источник " + site);
                credit.setOnClickListener(v -> host.openSource(source));
            }
        } else {
            addDetail(details, "Источник", source);
        }
        if (realAudio && !audio.album.media.isEmpty()) {
            addDetail(details, "Запись", audio.album.description);
        }
        if (details.getChildCount() > 0) {
            TextView title = ui.headline("Детали", 24, Color.WHITE);
            title.setPadding(0, ui.dp(16), 0, ui.dp(8));
            body.addView(title);
            body.addView(details);
        }
        List<String> tags = new ArrayList<>(print.categories);
        if (tags.isEmpty()) {
            String genre = BookDescriptions.genre(print.item);
            if (!genre.isEmpty()) tags.add(genre);
        }
        if (audioSelected) tags.add("Аудиокнига");
        if (!tags.isEmpty()) {
            Tags chips = new Tags();
            for (String category : tags) {
                TextView tag = ui.text(category, 14, Color.WHITE, true);
                tag.setPadding(ui.dp(12), ui.dp(7), ui.dp(12), ui.dp(7));
                tag.setBackground(ui.glass());
                chips.addView(tag);
            }
            body.addView(chips);
        }
        if (editions.isEmpty()) {
            addVersion();
        } else {
            addShelf("Другие версии книги", editions);
        }
        addShelf(audioSelected ? "С этой книгой слушают" : "С этой книгой читают",
                audioSelected ? listenTogether : readTogether);
    }

    private void addVersion() {
        // Only another edition of the same work may appear under «Другие версии книги».
        if (!audioSelected && BookVersions.usesExample(audio, print.item)) return;
        ui.heading(sections, "Другие версии книги", null, 24, 12);
        LinearLayout version = ui.row();
        version.setGravity(Gravity.CENTER_VERTICAL);
        version.setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(8));
        Catalog.Item edition = audioSelected || audio.album == null ? print.item : audio.album;
        View figure = ui.artwork(edition, audioSelected ? 42 : 56, 56);
        version.addView(figure, new LinearLayout.LayoutParams(ui.dp(audioSelected ? 42 : 56), ui.dp(56)));
        LinearLayout copy = ui.column();
        copy.setPadding(ui.dp(12), 0, 0, 0);
        copy.addView(ui.text(edition.title, 16, Color.WHITE, true));
        copy.addView(ui.text(audioSelected ? "Электронная книга" : "Аудиокнига", 14, IosShelfUi.SUBTITLE, false));
        version.addView(copy);
        version.setOnClickListener(v -> { covers.settle(audioSelected ? 0 : 1); smoothScrollTo(0, 0); });
        sections.addView(version);
    }

    private void addDetail(LinearLayout rows, String label, String value) {
        if (value.isEmpty()) return;
        LinearLayout row = ui.row();
        row.setGravity(Gravity.TOP);
        row.setPadding(0, 0, 0, ui.dp(14));
        row.addView(ui.text(label, 16, IosShelfUi.SUBTITLE, false), new LinearLayout.LayoutParams(ui.dp(128), -2));
        row.addView(ui.text(value, 16, Color.WHITE, false), new LinearLayout.LayoutParams(0, -2, 1));
        rows.addView(row);
    }

    private void addShelf(String title, List<Catalog.Item> items) {
        if (items.isEmpty()) return;
        ui.heading(sections, title, () -> new CatalogShelves(host).open(title, items, 3), 24, 12);
        HorizontalScrollView shelf = ui.rail(16, 8, (row, viewport) -> {
            int whole = "book".equals(items.get(0).type) ? 3 : 2;
            float width = IosContentLayout.shelfCard(viewport, whole, 8, 190);
            for (Catalog.Item item : items) {
                float height = "book".equals(item.type) ? width * 1.5f : width;
                View figure = ui.artwork(item, Math.round(width), Math.round(height));
                figure.setContentDescription(item.title);
                figure.setOnClickListener(v -> host.open(item));
                LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(ui.dp(width), ui.dp(height));
                box.rightMargin = ui.dp(8);
                row.addView(figure, box);
            }
        });
        sections.addView(shelf);
    }

    /** Tags wrap to the current layout width and system font scale, including in split screen. */
    private final class Tags extends android.view.ViewGroup {
        Tags() {
            super(host);
            setPadding(0, ui.dp(8), 0, ui.dp(8));
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int x = 0, y = getPaddingTop(), line = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View chip = getChildAt(i);
                chip.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                if (x > 0 && x + chip.getMeasuredWidth() > width) {
                    x = 0;
                    y += line + ui.dp(6);
                    line = 0;
                }
                x += chip.getMeasuredWidth() + ui.dp(4);
                line = Math.max(line, chip.getMeasuredHeight());
            }
            setMeasuredDimension(width, y + line + getPaddingBottom());
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int x = 0, y = getPaddingTop(), line = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View chip = getChildAt(i);
                int width = chip.getMeasuredWidth(), height = chip.getMeasuredHeight();
                if (x > 0 && x + width > getWidth()) {
                    x = 0;
                    y += line + ui.dp(6);
                    line = 0;
                }
                chip.layout(x, y, x + width, y + height);
                x += width + ui.dp(4);
                line = Math.max(line, height);
            }
        }

        @Override protected LayoutParams generateDefaultLayoutParams() { return new LayoutParams(-2, -2); }
    }
}
