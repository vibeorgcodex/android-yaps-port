package org.vibeorg.yaps;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.os.Build;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Native counterparts of MusicHomeScreen, CinemaHomeScreen and BooksHomeScreen. */
final class ServiceView extends FrameLayout {
    private static final int MUSIC = 1;
    private static final int CINEMA = 2;
    private static final int BOOKS = 3;
    private static final int WHITE = 0xffffffff;
    private static final int SUBTLE = 0xccffffff;
    private static final ColorSpace.Connector SRGB_FROM_P3 = ColorSpace.connect(
            ColorSpace.get(ColorSpace.Named.DISPLAY_P3), ColorSpace.get(ColorSpace.Named.SRGB));
    private static final int NAV_HEIGHT = 56;
    private static final int CONTENT_TOP = 60;
    private static final int EDGE = 16;
    private static final int GAP = 8;
    private static final LruCache<String, Bitmap> REFERENCE_COVERS = new LruCache<String, Bitmap>(7 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };

    private static final String[][] FILTERS = {
            {},
            {"Моя волна", "Для вас", "Подкасты", "Тренды", "Детям"},
            {"Кино", "Спорт", "Каналы", "Детям"},
            {"Книги", "Аудиокниги", "Детям"}
    };
    private static final String[] BOOK_ROWS = {
            "История человечества", "Мировая классика", "Мозг и поведение",
            "Русская классика", "Космос и физика", "Психология решений"
    };
    private static final String[][] BOOK_MOCKS = {
            {"graeber-truth", "Главная тайная истина мира…", "Дэвид Гребер", "mockBookGraeberTruth",
                    "Посмертный сборник эссе Гребера: мир — то, что мы создаём, и его вполне можно устроить иначе"},
            {"fedorova-35-july", "35 июля. Но это не точно", "Аня Фёдорова", "mockBookFedorova",
                    "Две повести о детстве на стыке девяностых и нулевых: бабушка, тамагочи, приволжский город"},
            {"zamirovskaya-things", "Некоторые вещи уже произошли", "Татьяна Замировская", "mockBookZamirovskaya",
                    "Рассказы о катастрофах и о том, как они меняют память, язык и нас самих"},
            {"bullshit-jobs", "Бредовая работа", "Дэвид Гребер", "mockChipBookCover",
                    "Трактат о распространении бессмысленного труда — работы, в смысл которой не верят даже те, кто её делает"}
    };
    private static final Map<MainActivity, Session> SESSIONS = new WeakHashMap<>();

    static final class Session {
        final int[] promos = new int[5];
        int stationIndex;
        final List<String> personalPath = new ArrayList<>();
        String nestedSelection = "";
    }

    private final MainActivity host;
    private final int tab;
    private final List<Catalog.Item> items;
    private List<Catalog.Item> recents;
    private final Consumer<Catalog.Item> primaryAction;
    private final Runnable openProfile;
    private final Session session;
    private final boolean referenceMusic;

    private List<Catalog.Item> online = Collections.emptyList();
    private int filter;
    private int layoutWidth;
    private FrameLayout content;
    private FrameLayout topBar;
    private HorizontalScrollView filterStrip;
    private LinearLayout filterButtons;
    private ScrollView feed;
    private ChromeFade headerFade;
    private int statusInset;
    private FrameLayout promoRegion;
    private int promoHeight;
    private MusicHero musicHero;
    private PersonalWaveHero personalHero;
    private LinearLayout recentMusicSection, recentlyHeardRow;
    private final List<Runnable> artistButtons = new ArrayList<>();
    private Catalog.Item currentTrack;
    private boolean playing;

    static ServiceView create(MainActivity host, int tab, List<Catalog.Item> items,
                              List<Catalog.Item> recents, Consumer<Catalog.Item> primaryAction,
                              Runnable openProfile) {
        return new ServiceView(host, tab, items, recents, primaryAction, openProfile);
    }

    private ServiceView(MainActivity host, int tab, List<Catalog.Item> items,
                        List<Catalog.Item> recents, Consumer<Catalog.Item> primaryAction,
                        Runnable openProfile) {
        super(host);
        this.host = host;
        this.tab = tab;
        this.items = items;
        this.recents = recents;
        this.primaryAction = primaryAction;
        this.openProfile = openProfile;
        referenceMusic = host.getIntent().getBooleanExtra("qa_service_reference", false);
        filter = Math.max(0, Math.min(filterCount() - 1,
                host.getIntent().getIntExtra("qa_service_filter", 0)));
        session = SESSIONS.computeIfAbsent(host, ignored -> new Session());
        layoutWidth = Math.round(host.getResources().getDisplayMetrics().widthPixels
                / host.getResources().getDisplayMetrics().density);
        setBackgroundColor(Color.BLACK);
        content = new FrameLayout(host);
        addView(content, new LayoutParams(-1, -1));
        headerFade = ChromeFade.header(this, content, dp(NAV_HEIGHT));
        buildTopBar();
        render();
    }

    boolean drawsPromoUnderStatusBar() {
        return tab == MUSIC || tab == CINEMA || tab == BOOKS;
    }

    void setStatusInset(int inset) {
        if (!drawsPromoUnderStatusBar() || statusInset == inset) return;
        statusInset = inset;
        if (personalHero != null) personalHero.setStatusInset(inset);
        LayoutParams nav = (LayoutParams) topBar.getLayoutParams();
        nav.topMargin = inset;
        topBar.setLayoutParams(nav);
        headerFade.height(inset + dp(NAV_HEIGHT));
        if (promoRegion != null) {
            LinearLayout.LayoutParams region = (LinearLayout.LayoutParams) promoRegion.getLayoutParams();
            region.height = promoHeight + inset;
            promoRegion.setLayoutParams(region);
        }
        if (feed != null && promoRegion == null && (host.usesPersonalCatalog() || tab == MUSIC && filter != 0)) {
            View column = feed.getChildAt(0);
            column.setPadding(0, statusInset + (host.usesPersonalCatalog() ? dp(NAV_HEIGHT) : 0), 0, column.getPaddingBottom());
        }
    }

    void updateOnline(List<Catalog.Item> entries) {
        if (entries.isEmpty() || online.equals(entries)) return;
        online = new ArrayList<>(entries);
        if ((filter == 0 && tab != MUSIC) || (filter == 1 && tab == MUSIC)) refreshFeed();
    }

    void updateRecents(List<Catalog.Item> entries) {
        recents = entries;
        if (tab == CINEMA && filter == 0) refreshFeed();
    }

    private void refreshFeed() {
        int offset = feed == null ? 0 : feed.getScrollY();
        render();
        ScrollView refreshed = feed;
        if (offset > 0 && refreshed != null) refreshed.post(() -> refreshed.scrollTo(0, offset));
    }

    void updatePlayback(Catalog.Item active, boolean isPlaying) {
        currentTrack = active;
        playing = isPlaying;
        if (musicHero != null) musicHero.updateGlyph();
        if (personalHero != null) personalHero.updatePlayback(active, isPlaying);
        for (Runnable update : artistButtons) update.run();
    }

    void scrollToTop() {
        if (feed != null) feed.smoothScrollTo(0, 0);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int viewport = Math.round(MeasureSpec.getSize(widthSpec) / getResources().getDisplayMetrics().density);
        if (viewport > 0 && viewport != layoutWidth) {
            layoutWidth = viewport;
            render();
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    private void buildTopBar() {
        topBar = new FrameLayout(host);
        topBar.setId(R.id.service_top_nav);
        topBar.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        addView(topBar, new LayoutParams(-1, dp(NAV_HEIGHT), Gravity.TOP));

        LinearLayout row = new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        topBar.addView(row, new LayoutParams(-1, -1));

        filterStrip = horizontal();
        filterStrip.setHorizontalFadingEdgeEnabled(true);
        filterStrip.setFadingEdgeLength(dp(32));
        filterButtons = new LinearLayout(host);
        filterButtons.setGravity(Gravity.CENTER_VERTICAL);
        filterButtons.setPadding(dp(EDGE), 0, dp(32), 0);
        filterStrip.addView(filterButtons, new HorizontalScrollView.LayoutParams(-2, -1));
        row.addView(filterStrip, new LinearLayout.LayoutParams(0, dp(40), 1));

        FrameLayout profile = new IosShelfUi(host).profileButton(openProfile);
        LinearLayout.LayoutParams avatarParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        avatarParams.rightMargin = dp(EDGE);
        row.addView(profile, avatarParams);
        renderFilters();
    }

    private int filterCount() { return host.usesPersonalCatalog() ? 2 : host.isDemoMode() ? 2 : FILTERS[tab].length; }

    private void renderFilters() {
        filterButtons.removeAllViews();
        IosShelfUi ui = new IosShelfUi(host);
        for (int i = 0; i < filterCount(); i++) {
            int index = i;
            TextView pill = ui.tabButton(FILTERS[tab][i], filter == i, false, () -> selectFilter(index));
            filterButtons.addView(pill, new LinearLayout.LayoutParams(-2, -1));
        }
    }

    private void selectFilter(int index) {
        if (filter == index) return;
        filter = index;
        renderFilters();
        filterStrip.post(() -> {
            View selected = filterButtons.getChildAt(index);
            if (selected == null) return;
            int offset = filterStrip.getScrollX();
            int left = selected.getLeft() - dp(EDGE);
            int right = selected.getRight() + dp(32) - filterStrip.getWidth();
            if (right > offset || left < offset) {
                filterStrip.smoothScrollTo(right > offset ? right : left, 0);
            }
        });
        render();
    }

    private void render() {
        content.removeAllViews();
        feed = null;
        promoRegion = null;
        musicHero = null;
        personalHero = null;
        recentMusicSection = null;
        recentlyHeardRow = null;
        artistButtons.clear();
        headerFade.bind(content);
        if (tab == MUSIC && filter == 0 && host.usesPersonalCatalog() && host.hasOwnerWave()) {
            personalHero = new PersonalWaveHero(host, this, statusInset, session);
            content.addView(personalHero, new LayoutParams(-1, -1));
            personalHero.updatePlayback(currentTrack, playing);
            return;
        }
        if (tab == MUSIC && filter == 0) {
            musicHero = new MusicHero();
            content.addView(musicHero, new LayoutParams(-1, -1));
            return;
        }
        if (filter != 0 && filter != 1) {
            TextView stub = headline(FILTERS[tab][filter], 32, 0x66ffffff);
            stub.setGravity(Gravity.CENTER);
            content.addView(stub, new LayoutParams(-1, -1));
            return;
        }
        feed = new ScrollView(host);
        feed.setClipToPadding(false);
        feed.setVerticalScrollBarEnabled(false);
        feed.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout column = column();
        column.setPadding(0, filter != 0 && tab == MUSIC ? statusInset : 0, 0, host.chromeClearance() + dp(16));
        feed.addView(column, new ScrollView.LayoutParams(-1, -2));
        content.addView(feed, new LayoutParams(-1, -1));
        if (host.usesPersonalCatalog() && (tab != CINEMA || filter == 0)) {
            List<Catalog.Shelf> rows = tab == BOOKS && filter == 1 ? host.audiobookRows() : host.discoveryRows(tab);
            if (tab == CINEMA) personalCinema(column, rows);
            else if (tab == BOOKS) personalBooks(column, rows, filter == 1);
            else {
                column.setPadding(0, statusInset + dp(NAV_HEIGHT), 0, column.getPaddingBottom());
                new CatalogShelves(host).personal(column, rows, tab);
            }
            return;
        }
        switch (tab) {
            case CINEMA:
                if (filter == 1) new SportsShowcase(host).addTo(column);
                else cinema(column);
                break;
            case BOOKS: books(column); break;
            case MUSIC: musicForYou(column); break;
            default: break;
        }
    }

    private void personalCinema(LinearLayout column, List<Catalog.Shelf> rows) {
        List<Promo> promos = new ArrayList<>();
        Set<String> chosen = new HashSet<>();
        for (boolean dedicated : new boolean[]{true, false}) {
            for (Catalog.Shelf row : rows) {
                if (promos.size() >= 6) break;
                if (dedicated ? !PersonalPresentation.promo(row) : PersonalPresentation.hideCinema(row)
                        || PersonalPresentation.announcement(row) || PersonalPresentation.channels(row)) continue;
                for (Catalog.Item item : row.items) {
                    if (!item.isCinema() || item.isOtt() && !"ott-title".equals(item.type) || !chosen.add(item.key())) continue;
                    CinemaPromoArtwork art = CinemaPromoArtwork.fromPersonal(item);
                    if (art == null) art = CinemaPromoArtwork.forFilm(host, item);
                    promos.add(new Promo(item, art.scene, art.logo, art.lead, item.media, true));
                    if (promos.size() >= 6) break;
                }
            }
        }
        if (promos.isEmpty()) column.setPadding(0, statusInset + dp(NAV_HEIGHT), 0, column.getPaddingBottom());
        else cinemaHero(column, promos);
        List<Catalog.Shelf> visible = new ArrayList<>();
        for (Catalog.Shelf shelf : rows) if (!PersonalPresentation.hideCinema(shelf)) visible.add(shelf);
        new CatalogShelves(host).personal(column, visible, CINEMA);
    }

    private void personalBooks(LinearLayout column, List<Catalog.Shelf> owner, boolean narration) {
        List<Catalog.Shelf> editorial = host.publicBookRows(narration, false);
        List<Catalog.Shelf> rows = new ArrayList<>(owner);
        rows.addAll(editorial);
        if (rows.size() < 8) {
            Set<String> headings = new HashSet<>();
            for (Catalog.Shelf row : rows) headings.add(Catalog.normalize(row.title));
            for (Catalog.Shelf row : host.signedOutBookRows(narration))
                if (headings.add(Catalog.normalize(row.title))) rows.add(row);
        }
        List<Catalog.Item> lead = new ArrayList<>();
        Set<String> used = new HashSet<>();
        String type = narration ? "audiobook" : "book";
        Catalog.Shelf chart = null;
        for (Catalog.Shelf row : rows) {
            if (chart == null && PersonalPresentation.monthly(row)) chart = row;
            for (Catalog.Item book : row.items) {
                if (lead.size() == 6) break;
                if (type.equals(book.type) && (!IosAssets.artworkKey(book).isEmpty() || book.image.startsWith("https://"))
                        && used.add(book.key())) lead.add(book);
            }
        }
        if (lead.isEmpty() && !rows.isEmpty()) {
            for (Catalog.Shelf row : rows) for (Catalog.Item book : row.items)
                if (lead.size() < 6 && type.equals(book.type) && used.add(book.key())) lead.add(book);
        }
        List<Promo> promos = new ArrayList<>();
        for (Catalog.Item item : lead) promos.add(new Promo(item, IosAssets.artworkKey(item), "",
                BookDescriptions.shortSynopsis(item.description), item.media, false));
        if (!promos.isEmpty()) bookHero(column, promos, narration);
        else column.setPadding(0, statusInset + dp(NAV_HEIGHT), 0, column.getPaddingBottom());
        if (chart != null) rows.remove(chart);
        rows.add(0, new Catalog.Shelf(narration ? "Топ аудиокниг за месяц" : "Топ книг за месяц", "", "", true,
                chart == null ? Collections.emptyList() : limit(chart.items, 10)));
        new CatalogShelves(host).personal(column, rows, BOOKS);
    }

    private void cinema(LinearLayout column) {
        List<Promo> promos = new ArrayList<>();
        List<Catalog.Shelf> discovery = host.isDemoMode() ? host.discoveryRows(CINEMA) : Collections.emptyList();
        CinemaFeed catalog = host.cinemaFeed();
        List<Catalog.Item> featured = cinemaPromos(discovery, catalog);
        for (Catalog.Item item : featured) {
            CinemaPromoArtwork art = CinemaPromoArtwork.forFilm(host, item);
            promos.add(new Promo(item, art.scene, art.logo, art.lead, item.media, true));
        }

        if (!promos.isEmpty()) cinemaHero(column, promos);

        List<Promo> watching = new ArrayList<>();
        SharedPreferences progress = host.sessionPreferences("media_positions");
        for (Catalog.Item item : recents) {
            if (!isMovie(item) || progress.getInt(item.key(), 0) <= 0) continue;
            String still = IosAssets.recentArtworkKey(item);
            String media = item.media.isEmpty() && !host.isDemoMode() ? "asset:///media/ios/movie-short.mp4" : item.media;
            watching.add(new Promo(item, still, "", "", media, true));
        }
        if (!watching.isEmpty()) {
            List<Catalog.Item> entries = new ArrayList<>();
            for (Promo movie : watching) entries.add(movie.item);
            LinearLayout row = shelf(column, "Смотреть дальше", 8, entries);
            int width = Math.max(124, 252 + layoutWidth - 402);
            CatalogShelves shelves = new CatalogShelves(host);
            for (Promo item : watching) {
                View card = shelves.resumeMovie(item.item, width);
                press(card, .97f, () -> primaryAction.accept(item.playable()));
                addShelfItem(row, card, dp(width), dp(width * 9f / 16 + 22));
            }
        }
        if (!discovery.isEmpty()) {
            for (Catalog.Shelf section : DiscoveryShelves.cinemaRows(discovery, featured))
                movieShelf(column, section.title, section.items, section.ranked);
            return;
        }
        movieShelf(column, "Топ кино за месяц", catalog.top, true);
        for (Catalog.Shelf section : catalog.rows) movieShelf(column, section.title, section.items, false);
    }

    private void cinemaHero(LinearLayout column, List<Promo> promos) {
        // CinemaPromoLayout centers the cover with 21 pt insets: 8 pt gap and 13 pt of each neighbour.
        int cardWidth = Math.max(1, layoutWidth - 42);
        float frameHeight = cardWidth * 536f / 360f;
        int height = dp(frameHeight - 16);
        int coverHeight = dp(frameHeight * 416f / 500f);
        FrameLayout promo = promoContainer(column, height + dp(CONTENT_TOP));
        PromoGlow backdrop = new PromoGlow(promos, .35f);
        backdrop.setId(R.id.service_cinema_glow);
        promo.addView(backdrop, new LayoutParams(-1, -1));
        ServiceSwipeStrip strip = new ServiceSwipeStrip(host, promos.size(), session.promos[CINEMA],
                1, dp(cardWidth), height, dp(cardWidth + GAP)) {
            @Override protected View makePage(int index, boolean centered) {
                View card = cinemaCard(promos.get(index), coverHeight);
                if (centered) ((FrameLayout) card).getChildAt(0).setId(R.id.service_movie_cover);
                return card;
            }

            @Override protected void transform(View child, float relative, float step) {
                child.setTranslationX(relative * step);
                View meta = ((FrameLayout) child).getChildAt(1);
                meta.setAlpha(Math.max(0, 1 - Math.abs(relative)));
            }

            @Override protected void onProgress(int index, float offset) { backdrop.blend(index, offset); }

            @Override protected void onPage(int index) { session.promos[CINEMA] = index; }
        };
        LayoutParams slideParams = new LayoutParams(-1, height, Gravity.BOTTOM);
        strip.setId(R.id.service_cinema_promo);
        promo.addView(strip, slideParams);
        strip.populate();
    }

    private List<Catalog.Item> cinemaPromos(List<Catalog.Shelf> discovery, CinemaFeed catalog) {
        boolean online = host.getSystemService(android.net.ConnectivityManager.class).getActiveNetwork() != null;
        Set<String> chart = new HashSet<>();
        if (!discovery.isEmpty()) for (Catalog.Item item : discovery.get(0).items) chart.add(item.id);
        List<Catalog.Item> candidates = new ArrayList<>();
        for (int i = 1; i < discovery.size(); i++) {
            for (Catalog.Item item : discovery.get(i).items) if (!chart.contains(item.id)) candidates.add(item);
        }
        candidates.addAll(catalog.promos);
        candidates.addAll(catalog.offlinePromos);
        Set<String> seen = new HashSet<>();
        List<Catalog.Item> selected = new ArrayList<>();
        for (Catalog.Item item : candidates) {
            if (CinemaPromoArtwork.hasArtwork(host, item, online) && seen.add(item.id)) {
                selected.add(item);
                if (selected.size() == 6) break;
            }
        }
        return selected;
    }

    private FrameLayout cinemaCard(Promo promo, int coverHeight) {
        FrameLayout slide = new FrameLayout(host);
        FrameLayout image = coverBox(promo.item, promo.art, 0);
        clipTop(image, dp(24));
        slide.addView(image, new LayoutParams(-1, coverHeight, Gravity.TOP));
        image.addView(new FadeView(new int[] {0x00000000, 0x03000000, 0x0a000000, 0x16000000, 0x25000000,
                0x37000000, 0x4b000000, 0x61000000, 0x78000000, 0x8f000000, 0xa6000000, 0xbc000000,
                0xd1000000, 0xe3000000, 0xf3000000, 0xff000000},
                new float[] {0, .1459f, .2658f, .3632f, .4414f, .5037f, .5536f, .5944f, .6296f,
                        .6624f, .6963f, .7346f, .7808f, .8382f, .9101f, 1}), new LayoutParams(-1, -1));
        slide.setContentDescription(promo.item.title);
        press(slide, .97f, () -> host.open(promo.item));

        LinearLayout meta = column();
        meta.setGravity(Gravity.CENTER_HORIZONTAL);
        LayoutParams metaParams = new LayoutParams(-1, -2, Gravity.BOTTOM);
        metaParams.setMargins(dp(24), 0, dp(24), dp(8));
        slide.addView(meta, metaParams);
        FrameLayout logo = new FrameLayout(host);
        TextView title = headline(promo.item.title, 28, WHITE);
        title.setGravity(Gravity.CENTER);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        logo.addView(title, new LayoutParams(-1, -1));
        if (promo.logo.startsWith("https://")) {
            ImageView lettering = new ImageView(host) {
                @Override public void setImageBitmap(Bitmap bitmap) {
                    super.setImageBitmap(bitmap);
                    if (bitmap != null) title.setVisibility(INVISIBLE);
                }
            };
            lettering.setScaleType(ImageView.ScaleType.FIT_CENTER);
            logo.addView(lettering, new LayoutParams(-1, -1));
            lettering.post(() -> host.loadRemoteArtwork(promo.logo, lettering));
        } else if (!promo.logo.isEmpty()) {
            ImageView lettering = new ImageView(host);
            lettering.setScaleType(ImageView.ScaleType.FIT_CENTER);
            lettering.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            lettering.setImageDrawable(IosAssets.image(host, promo.logo, dp(238)));
            if (lettering.getDrawable() != null) {
                title.setVisibility(INVISIBLE);
                logo.addView(lettering, new LayoutParams(-1, -1));
            }
        }
        LinearLayout.LayoutParams logoParams = new LinearLayout.LayoutParams(dp(238), dp(61.2f));
        logoParams.bottomMargin = dp(14.8f);
        meta.addView(logo, logoParams);
        TextView description = text(promo.blurb, 15, 20, SUBTLE, false);
        description.setVisibility(promo.blurb.isEmpty() ? GONE : VISIBLE);
        description.setGravity(Gravity.CENTER);
        description.setMaxLines(3);
        description.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(description, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout buttons = new LinearLayout(host);
        buttons.setGravity(Gravity.CENTER);
        buttons.setPadding(0, dp(12), 0, dp(12));
        meta.addView(buttons, new LinearLayout.LayoutParams(-1, -2));
        boolean available = host.isPlayable(promo.item);
        View watch = available ? action("Смотреть", "iconPlay", true, () -> primaryAction.accept(promo.playable()))
                : action("Подробнее", "", true, () -> host.open(promo.item));
        buttons.addView(watch, new LinearLayout.LayoutParams(-2, dp(48)));
        FrameLayout later = new FrameLayout(host);
        later.setBackground(round(dp(24), 0x15ffffff, 0x30ffffff));
        ImageView bookmark = asset(promo.canSave && host.isSaved(promo.item) ? "iconBookmarkFilled" : "iconBookmark",
                ImageView.ScaleType.FIT_CENTER);
        later.addView(bookmark, new LayoutParams(dp(24), dp(24), Gravity.CENTER));
        later.setContentDescription("Буду смотреть");
        press(later, .95f, () -> {
            if (!promo.canSave) return;
            host.toggleSaved(promo.item);
            IosAssets.apply(bookmark, host.isSaved(promo.item) ? "iconBookmarkFilled" : "iconBookmark");
            later.setContentDescription(host.isSaved(promo.item) ? "Убрать из «Позже»" : "Буду смотреть");
        });
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        buttonParams.leftMargin = dp(8);
        buttons.addView(later, buttonParams);
        return slide;
    }

    private void movieShelf(LinearLayout parent, String title, List<Catalog.Item> cards, boolean ranked) {
        new CatalogShelves(host).media(parent, title, cards, CINEMA, ranked);
    }

    static List<Catalog.Item> rankedBooks(List<Catalog.Item> local, List<Catalog.Item> live) {
        List<Catalog.Item> ranked = itemsOf(live, "book");
        if (!ranked.isEmpty()) return limit(ranked, 10);
        for (String[] mock : BOOK_MOCKS) {
            Catalog.Item book = null;
            for (Catalog.Item item : local) {
                if (item.id.equals(mock[0]) && "book".equals(item.type)) { book = item; break; }
            }
            if (book == null) book = entry(mock[0], "book", mock[1], mock[2], mock[4]);
            ranked.add(book);
        }
        return ranked;
    }

    private void books(LinearLayout column) {
        boolean narration = filter == 1;
        List<Catalog.Shelf> discovery = host.isDemoMode()
                ? (narration ? host.audiobookRows() : host.discoveryRows(BOOKS)) : Collections.emptyList();
        List<Catalog.Item> readings = new ArrayList<>(), poems = new ArrayList<>();
        if (narration && discovery.isEmpty()) {
            for (Catalog.Item entry : items) {
                if (!"audiobook".equals(entry.type) || entry.media.isEmpty()) continue;
                if (entry.relatedId.startsWith("open-book-")) poems.add(entry);
                else if (entry.relatedId.startsWith("open-tolstoy-")) readings.add(entry);
            }
        }
        List<Catalog.Item> ranked;
        if (!discovery.isEmpty()) {
            java.util.Map<String,Catalog.Item> featured = new java.util.LinkedHashMap<>();
            for (Catalog.Shelf section : discovery) {
                for (Catalog.Item entry : section.items) featured.putIfAbsent(Catalog.normalize(entry.title),entry);
                if (featured.size() >= 6) break;
            }
            ranked = new ArrayList<>(featured.values());
        } else if (narration) {
            ranked = new ArrayList<>();
            for (int i = 0; i < Math.max(readings.size(), poems.size()); i++) {
                if (i < readings.size()) ranked.add(readings.get(i));
                if (i < poems.size()) ranked.add(poems.get(i));
            }
        } else ranked = host.topBooks();
        List<Promo> books = new ArrayList<>();
        for (Catalog.Item item : ranked) {
            books.add(new Promo(item, IosAssets.artworkKey(item), "", item.description, "", !narration));
        }
        if (books.isEmpty()) return;
        bookHero(column, limit(books, 6), narration);

        if (!discovery.isEmpty()) {
            CatalogShelves shelves = new CatalogShelves(host);
            for (Catalog.Shelf section : discovery) shelves.media(column, section.title, section.items, BOOKS, section.ranked);
            return;
        }
        if (narration) {
            CatalogShelves shelves = new CatalogShelves(host);
            shelves.media(column, "Рассказы Льва Толстого", readings, BOOKS, false);
            shelves.media(column, "Русская поэзия", poems, BOOKS, false);
            return;
        }
        bookShelf(column, "Топ книг за месяц", books, true);
        for (int row = 0; row < BOOK_ROWS.length; row++) {
            List<Promo> rotated = new ArrayList<>();
            for (int i = 0; i < books.size(); i++) {
                if (i == 0 && row < books.size()) continue;
                rotated.add(books.get((row + i) % books.size()));
            }
            if (!rotated.isEmpty()) bookShelf(column, BOOK_ROWS[row], rotated, false);
        }
    }

    private void bookHero(LinearLayout column, List<Promo> promos, boolean narration) {
        int promoIndex = narration ? 4 : BOOKS;
        float availableHeight = getResources().getConfiguration().screenHeightDp;
        float heightLimit = Math.max(100, (availableHeight - 244) * 222 / 334f);
        float slot = Math.max(1, Math.min(Math.min(layoutWidth - 180, 300), heightLimit));
        float scale = slot / 222f;
        int carouselHeight = dp(334 * scale);
        int coverHeight = dp((narration ? 246 : 290) * scale);
        // The Swift mock catalog supplies a nil aspect even for local covers.
        // Keep the fixed 2:3 slot while the source artwork fills it.
        int coverWidth = narration ? coverHeight : dp(Math.round(290 * scale * 2f / 3f));
        int height = carouselHeight + dp(60 + 20 + 48 + 24);
        FrameLayout promo = promoContainer(column, height + dp(CONTENT_TOP));
        PromoGlow backdrop = new PromoGlow(promos, .6f);
        backdrop.setId(R.id.service_book_glow);
        promo.addView(backdrop, new LayoutParams(-1, -1));
        LinearLayout stack = column();
        stack.setGravity(Gravity.CENTER_HORIZONTAL);
        promo.addView(stack, new LayoutParams(-1, height, Gravity.BOTTOM));

        TextView description = text("", 15, 20, SUBTLE, false);
        description.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        description.setMaxLines(3);
        description.setEllipsize(TextUtils.TruncateAt.END);
        FrameLayout primary = new FrameLayout(host);
        ServiceSwipeStrip strip = new ServiceSwipeStrip(host, promos.size(), session.promos[promoIndex],
                1, dp(slot), carouselHeight, dp(IosContentLayout.bookPromoStep(layoutWidth,
                        coverWidth / getResources().getDisplayMetrics().density, 290 * scale))) {
            @Override protected View makePage(int index, boolean centered) {
                Promo item = promos.get(index);
                FrameLayout slotView = new FrameLayout(host);
                slotView.setClipChildren(false);
                View cover = narration ? new IosShelfUi(host).image(item.item, 12) : bookCover(item.item, item.art);
                if (centered) cover.setId(R.id.service_book_cover);
                LayoutParams coverParams = new LayoutParams(coverWidth,
                        coverHeight, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                coverParams.topMargin = dp(20 * scale);
                slotView.addView(cover, coverParams);
                cover.setContentDescription(item.item.title);
                cover.setElevation(dp(8));
                press(cover, .97f, () -> host.open(item.item));
                return slotView;
            }

            @Override protected void transform(View child, float relative, float step) {
                float phase = Math.max(-1, Math.min(1, relative));
                float shrink = 1 - .14f * Math.abs(phase);
                child.setTranslationX(relative * step);
                child.setTranslationY(dp(16 * scale) * Math.abs(phase));
                child.setScaleX(shrink);
                child.setScaleY(shrink);
                child.setRotation(3 * phase);
            }

            @Override protected void onProgress(int page, float offset) {
                backdrop.blend(page, offset);
            }

            @Override protected void onPage(int index) {
                session.promos[promoIndex] = index;
                bindBookPromo(description, primary, promos.get(index), narration);
            }
        };
        strip.setId(R.id.service_books_promo);
        stack.addView(strip, new LinearLayout.LayoutParams(-1, carouselHeight));
        LinearLayout.LayoutParams descParams = new LinearLayout.LayoutParams(-1, dp(60));
        descParams.leftMargin = descParams.rightMargin = dp(32 * scale);
        descParams.bottomMargin = dp(20);
        stack.addView(description, descParams);
        stack.addView(primary, new LinearLayout.LayoutParams(-2, dp(48)));
        strip.populate();
        bindBookPromo(description, primary, promos.get(Math.floorMod(session.promos[promoIndex], promos.size())), narration);
    }

    private void bindBookPromo(TextView description, FrameLayout actions, Promo current, boolean narration) {
        boolean available = !host.usesPersonalCatalog() || !current.item.media.isEmpty()
                || !narration && !current.item.text.isEmpty();
        String label = available ? narration ? "Слушать" : "Читать книгу" : "Подробнее";
        actions.removeAllViews();
        actions.addView(action(label, "", true, () -> {
            if (available) primaryAction.accept(current.item);
            else host.open(current.item);
        }), new LayoutParams(-2, -1));
        if (host.usesPersonalCatalog()) {
            String caption = current.blurb.isEmpty() ? current.item.title : BookDescriptions.shortSynopsis(current.blurb);
            if (current.blurb.isEmpty() && !current.item.subtitle.isEmpty()) caption += " · " + current.item.subtitle;
            description.setText(Catalog.bindShortWords(caption));
            return;
        }
        Catalog.Item book = current.item;
        if ("audiobook".equals(book.type)) {
            for (Catalog.Item print : items) {
                if ("book".equals(print.type) && print.id.equals(book.relatedId)) {
                    book = print;
                    break;
                }
            }
        }
        String note = BookDescriptions.synopsis(book, "");
        if (note.isEmpty() && !"audiobook".equals(current.item.type)) note = current.blurb;
        description.setText(Catalog.bindShortWords(note));
    }

    /** Keep the settled poster under its two neighbours. Opacity follows the finger and the settle animation. */
    private final class PromoGlow extends FrameLayout {
        final List<Promo> promos;
        final android.util.SparseArray<View> layers = new android.util.SparseArray<>();
        int selected = -1;

        final float intensity;

        PromoGlow(List<Promo> promos, float intensity) {
            super(host);
            this.promos = promos;
            this.intensity = intensity;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }

        void blend(int index, float offset) {
            if (selected != index) {
                int count = promos.size();
                int left = Math.floorMod(index - 1, count);
                int right = (index + 1) % count;
                for (int i = layers.size() - 1; i >= 0; i--) {
                    int key = layers.keyAt(i);
                    if (key != index && key != left && key != right) {
                        removeView(layers.valueAt(i));
                        layers.removeAt(i);
                    }
                }
                // Make every layer opaque before compositing so the crossfade has no dark midpoint.
                for (int page : new int[]{index, left, right}) {
                    View layer = layers.get(page);
                    if (layer == null) {
                        layer = backdropLayer(promos.get(page), intensity);
                        layer.setBackgroundColor(Color.BLACK);
                        layers.put(page, layer);
                        addView(layer, new LayoutParams(-1, -1));
                    }
                    if (page != index) bringChildToFront(layer);
                }
                selected = index;
            }
            int next = Math.floorMod(index + (offset < 0 ? 1 : -1), promos.size());
            for (int i = 0; i < layers.size(); i++) {
                int page = layers.keyAt(i);
                layers.valueAt(i).setAlpha(page == index ? 1 : page == next ? Math.min(1, Math.abs(offset)) : 0);
            }
        }
    }

    private void bookShelf(LinearLayout parent, String title, List<Promo> books, boolean ranked) {
        List<Catalog.Item> entries = new ArrayList<>();
        for (Promo book : books) entries.add(book.item);
        new CatalogShelves(host).media(parent, title, entries, BOOKS, ranked);
    }

    private void musicForYou(LinearLayout column) {
        spacer(column, 50);
        List<Catalog.Item> history = musicHistory();
        recentMusicSection = column();
        column.addView(recentMusicSection, new LinearLayout.LayoutParams(-1, -2));
        recentlyHeardRow = shelf(recentMusicSection, "Слушали недавно", 24, Collections.emptyList());
        setListeningVisibility(history);
        fillListeningHistory(history);
        if (host.isDemoMode()) {
            Catalog.Shelf discovery = host.discoveryShelf(MUSIC);
            musicDiscoveryRow(column, discovery.title, discovery.items);
        }

        musicRelated(column, 0);
        List<Catalog.Item> tracks = itemsOf(history, "track");
        if (!host.isDemoMode()) {
            for (Catalog.Item track : itemsOf(items, "track")) {
                if (tracks.size() >= 3) break;
                if (tracks.stream().noneMatch(existing -> existing.key().equals(track.key()))) tracks.add(track);
            }
        }
        if (!tracks.isEmpty() && !host.isDemoMode()) {
            LinearLayout repeated = shelf(column, "На повторе в этом месяце", 16, Collections.emptyList());
            int[] counts = {184, 93, 701};
            int index = 0;
            for (Catalog.Item item : limit(tracks, counts.length)) {
                int count = counts[index++];
                addMusicTile(repeated, item, recordCover(item), count, count == 701 ? "раз" : "раза", false,
                        () -> primaryAction.accept(item));
            }
        }
        stationShelf(column, host.isDemoMode() ? "Жанры для знакомства" : "Жанры на ваш вкус",
                new String[] {"Трип-хоп", "Focus", "Инди", "Lo-fi", "Джаз"},
                new String[] {"mockStationTripHop", "mockStationFocus", "vibeAgentElectronicsBlue",
                        "vibeStationPopIndigo", "vibeAgentElectronicsPink"},
                !host.isDemoMode() || playing);
        List<Catalog.Item> artists = itemsOf(history, "artist");
        for (Catalog.Item artist : recommendationArtists()) {
            if (artists.size() >= 3) break;
            if (artists.stream().noneMatch(existing -> artist.key().equals(existing.key()))) artists.add(artist);
        }
        if (!artists.isEmpty() && !host.isDemoMode()) {
            LinearLayout heroes = shelf(column, "Герои вашего месяца", 16, Collections.emptyList());
            int[] minutes = {17, 6, 17};
            int index = 0;
            for (Catalog.Item item : limit(artists, minutes.length)) {
                addMusicTile(heroes, item, "", minutes[index++], "минут", true, () -> host.open(item));
            }
        }

        List<Catalog.Item> releases = itemsOf(online, "album");
        boolean catalogAlbums = releases.isEmpty();
        if (catalogAlbums) releases = itemsOf(items, "album");
        if (!releases.isEmpty()) {
            List<Catalog.Item> shelfAlbums = limit(releases, 8);
            LinearLayout row = shelf(column, catalogAlbums ? "Альбомы" : "Новые релизы", 24, shelfAlbums);
            float large = IosContentLayout.albumShelfWidth(layoutWidth);
            row.setTag("music-release-row");
            for (Catalog.Item item : shelfAlbums) {
                View card = musicCard(item, "", item.title, item.subtitle, large, false, MusicCardView.Size.LARGE);
                press(card, .97f, () -> host.open(item));
                addShelfItem(row, card, dp(large), -2);
            }
        }

        musicRelated(column, 1);
        stationShelf(column, host.isDemoMode() ? "Волны исполнителей" : "Моя волна: любимые",
                new String[] {"Bosnian Rainbows", "Ride", "Portishead", "Антоха МС", "Монеточка"},
                new String[] {"mockStationBosnianRainbows", "mockStationRide", "mockStationPortishead",
                        "artistWave8287582", "artistWave11052788"});
        musicRelated(column, 2);
        stationShelf(column, "Совпадает с моментом",
                new String[] {"Спокойное", "Сентиментальное", "Грустное", "Мечтательное", "Бодрое"},
                new String[] {"mockStationCalm", "mockStationSentimental", "mockStationSad",
                        "vibeStationSentimentalAquamarine", "vibeStationEstradaTangerine"});
        musicRelated(column, 3);
        stationShelf(column, "Моя волна под любое дело",
                new String[] {"Бег", "В дороге", "Тренируюсь", "На прогулке", "За работой"},
                new String[] {"mockStationRun", "mockStationRoad", "vibeStationAltrockSapphire",
                        "vibeStationEstradaClover", "mockStationFocus"});

        TextView legal = text("© 2026 Яндекс Музыка • Проект компании Яндекс\n\n"
                + "В Яндекс Музыке может встречаться контент, не предназначенный для несовершеннолетних. "
                + "Эти материалы отмечены значком (!). Их показ можно ограничить в Настройках\n\n"
                + "Незаконное потребление наркотических средств, психотропных веществ, их аналогов причиняет вред "
                + "здоровью, их незаконный оборот запрещён и влечёт установленную законодательством ответственность",
                13, 16, 0x99ffffff, false);
        legal.setPadding(dp(16), dp(16), dp(16), dp(16));
        legal.setBackground(round(dp(16), 0x14ffffff, 0));
        LinearLayout.LayoutParams legalParams = new LinearLayout.LayoutParams(-1, -2);
        legalParams.setMargins(dp(16), 0, dp(16), 0);
        column.addView(legal, legalParams);
    }

    private void musicDiscoveryRow(LinearLayout column, String title, List<Catalog.Item> entries) {
        if (entries.isEmpty()) return;
        LinearLayout row = shelf(column, title, 16, Collections.emptyList());
        float width = IosContentLayout.mediumMusicCard(layoutWidth);
        for (Catalog.Item item : entries) {
            View card = musicCard(item, recordCover(item), item.title, item.subtitle, width, "artist".equals(item.type),
                    MusicCardView.Size.MEDIUM);
            press(card, .97f, () -> {
                if (item.type.equals("track")) primaryAction.accept(item);
                else host.open(item);
            });
            addShelfItem(row, card, dp(width), -2);
        }
    }

    void refreshListeningHistory() {
        if (tab != MUSIC || filter != 1) return;
        if (recentlyHeardRow == null) return;
        List<Catalog.Item> history = musicHistory();
        setListeningVisibility(history);
        fillListeningHistory(history);
    }

    private void setListeningVisibility(List<Catalog.Item> history) {
        boolean show = !host.isDemoMode() || !history.isEmpty();
        LinearLayout section = recentMusicSection;
        if (section.getVisibility() == GONE && show && feed.getScrollY() > 0) {
            ScrollView scroller = feed;
            section.post(() -> scroller.scrollBy(0, section.getHeight()));
        }
        section.setVisibility(show ? VISIBLE : GONE);
    }

    private void fillListeningHistory(List<Catalog.Item> history) {
        LinearLayout row = recentlyHeardRow;
        row.removeAllViews();
        float width = IosContentLayout.shelfCard(layoutWidth, 3, 8, 154);
        View liked = musicCard(null, "musicLikedCover", "Мне нравится", "", width, false);
        press(liked, .97f, () -> host.openCollectionRoute("track", false));
        addShelfItem(row, liked, dp(width), -2);
        Set<String> shown = new java.util.HashSet<>();
        for (Catalog.Item item : history) {
            Catalog.Item album = listeningAlbum(item);
            Catalog.Item destination = album == null ? item : album;
            if (!shown.add(destination.key())) continue;
            View tile = musicCard(destination, recordCover(destination), destination.title, destination.subtitle,
                    width, destination.type.equals("artist"));
            press(tile, .97f, () -> {
                if (destination.type.equals("track")) primaryAction.accept(destination);
                else host.open(destination);
            });
            addShelfItem(row, tile, dp(width), -2);
        }
    }

    private List<Catalog.Item> musicHistory() {
        List<Catalog.Item> history = host.listeningHistory();
        history.removeIf(item -> item.id.startsWith("demo-"));
        if (!referenceMusic) return history;
        List<Catalog.Item> fixture = new ArrayList<>();
        fixture.add(requireEntry("track-672271572", "track", "Eli", "Bosnian Rainbows", ""));
        fixture.add(new Catalog.Item("reference-stripped", "track", "Stripped", "Depeche Mode", "",
                "", "", "https://www.deezer.com/album/6709163"));
        for (Catalog.Item item : history) {
            if (!item.id.equals("track-672271572")) fixture.add(item);
        }
        return fixture;
    }

    private Catalog.Item listeningAlbum(Catalog.Item item) {
        if (!"track".equals(item.type)) return null;
        if ("reference-stripped".equals(item.id) || "6709163".equals(item.relatedId)
                || item.image.contains("e73716d037ee24f1331a8c0332526590")) {
            return recordAlbum("6709163", "The Singles 86-98", "Depeche Mode", item.image);
        }
        if ("95104172".equals(item.relatedId)) {
            return recordAlbum("95104172", "Bosnian Rainbows", "Bosnian Rainbows", item.image);
        }
        for (Catalog.Item card : items) {
            if ("album".equals(card.type) && card.id.equals("dz-" + item.relatedId)) return card;
        }
        return null;
    }

    private Catalog.Item recordAlbum(String id, String title, String artist, String cover) {
        return new Catalog.Item("dz-" + id, "album", title, artist, "", cover, "",
                "https://www.deezer.com/album/" + id);
    }

    private static String recordCover(Catalog.Item item) {
        switch (item.id) {
            case "dz-95104172":
            case "track-672271572": return "ref:bosnian-rainbows";
            case "dz-6709163":
            case "reference-stripped": return "ref:singles-86-98";
            default:
                if ("6709163".equals(item.relatedId) || item.image.contains("e73716d037ee24f1331a8c0332526590")) {
                    return "ref:singles-86-98";
                }
                return "";
        }
    }

    private View musicCard(Catalog.Item item, String art, String title, String subtitle, float width, boolean circle) {
        return musicCard(item, art, title, subtitle, width, circle, MusicCardView.Size.SMALL);
    }

    private View musicCard(Catalog.Item item, String art, String title, String subtitle, float width,
                           boolean circle, MusicCardView.Size size) {
        float radius = circle ? width / 2 : size == MusicCardView.Size.LARGE ? 18 : 12;
        Catalog.Item artist = size == MusicCardView.Size.LARGE ? HomeMusicCaption.artistFor(item, items) : null;
        View avatar = artist == null ? null : coverBox(artist, recordCover(artist), 20);
        return new MusicCardView(host, coverBox(item, art, radius), title, subtitle, circle, size, avatar);
    }

    private void musicRelated(LinearLayout parent, int seed) {
        List<Catalog.Item> artists = recommendationArtists();
        boolean reference = seed == 0 && (referenceMusic || itemsOf(online, "artist").isEmpty());
        if (!reference && artists.size() <= seed) return;
        Catalog.Item focus = reference ? IosReferenceData.aquarium() : artists.get(seed);
        List<Catalog.Item> neighbors = new ArrayList<>();
        for (int i = 0; i < artists.size(); i++) {
            Catalog.Item candidate = artists.get((seed + i + 1) % artists.size());
            if (!candidate.key().equals(focus.key())) neighbors.add(candidate);
        }
        List<Catalog.Item> albums = recordsBy(focus, neighbors, "album");
        List<Catalog.Item> tracks = recordsBy(focus, neighbors, "track");
        artistRecommendation(parent, focus, Catalog.mixMusicians(neighbors, albums, tracks));
    }

    private List<Catalog.Item> recordsBy(Catalog.Item focus, List<Catalog.Item> related, String type) {
        List<Catalog.Item> matches = new ArrayList<>();
        List<Catalog.Item> other = new ArrayList<>();
        Set<String> names = new HashSet<>();
        names.add(focus.title.toLowerCase(Locale.ROOT));
        for (Catalog.Item artist : related) names.add(artist.title.toLowerCase(Locale.ROOT));
        Set<String> keys = new HashSet<>();
        for (List<Catalog.Item> source : java.util.Arrays.asList(online, items)) {
            for (Catalog.Item item : source) {
                if (!type.equals(item.type) || !keys.add(item.key())) continue;
                if ("track".equals(type) && !host.isPlayable(item)) continue;
                if (names.contains(item.subtitle.toLowerCase(Locale.ROOT))) matches.add(item);
                else other.add(item);
            }
        }
        if (matches.isEmpty()) matches.addAll(other);
        return matches;
    }

    private List<Catalog.Item> recommendationArtists() {
        List<Catalog.Item> artists = itemsOf(online, "artist");
        Set<String> seen = new java.util.HashSet<>();
        for (Catalog.Item artist : artists) seen.add(artist.key());
        for (Catalog.Item artist : itemsOf(items, "artist")) {
            if (seen.add(artist.key())) artists.add(artist);
        }
        return artists;
    }

    private void artistRecommendation(LinearLayout parent, Catalog.Item focus, List<Catalog.Item> related) {
        float width = Math.max(1, layoutWidth - 32f);
        float scale = width / 343f;
        int height = dp(426 * scale);
        int photoHeight = dp(300 * scale);
        FrameLayout hero = new FrameLayout(host);
        hero.setBackgroundColor(0xff282332);
        rounded(hero, dp(24));
        FrameLayout backdrop = new FrameLayout(host);
        hero.addView(backdrop, new LayoutParams(-1, -1));
        FrameLayout photo = coverBox(focus, "", 0);
        photo.setTag("recommendation-portrait");
        backdrop.addView(photo, new LayoutParams(-1, photoHeight));
        View tone = new View(host);
        LayoutParams toneBox = new LayoutParams(-1, -1);
        toneBox.topMargin = Math.round(height * .26f);
        // Finish at the portrait edge; the rest of the card uses the identical solid color.
        photo.addView(tone, toneBox);
        bindArtworkTone(photo, tone, backdrop);
        LinearLayout column = column();
        column.setClipChildren(false);
        column.setClipToPadding(false);
        LayoutParams floatAtBottom = new LayoutParams(-1, -2, Gravity.BOTTOM);
        floatAtBottom.bottomMargin = dp(16);
        hero.addView(column, floatAtBottom);
        FrameLayout header = new FrameLayout(host);
        header.setClipChildren(false);
        header.setClipToPadding(false);
        LinearLayout.LayoutParams headerParams = new LinearLayout.LayoutParams(-1, dp(90));
        // Reserve the full 80 dp shader (centre shifted up by 5) without moving the 48 dp button.
        headerParams.bottomMargin = -dp(3);
        column.addView(header, headerParams);

        FrameLayout play = new FrameLayout(host);
        ImageView playGlyph = asset("iconPlay", ImageView.ScaleType.FIT_CENTER);
        play.addView(playGlyph, new LayoutParams(dp(24), dp(24), Gravity.CENTER));
        press(play, .95f, () -> host.playArtistMix(focus));
        boolean[] wasPlaying = {true};
        Runnable buttonState = () -> {
            boolean active = host.isStationPlaying(focus);
            if (wasPlaying[0] != active || play.getContentDescription() == null) {
                IosAssets.apply(playGlyph, active ? "iconPause" : "iconPlay");
                play.setContentDescription(active ? "Приостановить подборку " + focus.title : "Слушать похожее на " + focus.title);
                wasPlaying[0] = active;
            }
        };
        artistButtons.add(buttonState);
        buttonState.run();
        LayoutParams playBox = new LayoutParams(dp(48), dp(48), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        playBox.leftMargin = dp(16);
        header.addView(play, playBox);

        LayoutParams shimmerBox = new LayoutParams(dp(80), dp(80), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        MusicMicroShader shimmer = new MusicMicroShader(host);
        shimmer.setTranslationY(-dp(5));
        header.addView(shimmer, 0, shimmerBox);

        // Prescribe Swift's two baselines at 32-2 dp; each ink box extends below its line.
        for (int line = 0; line < 2; line++) {
            MusicHeadline heading = new MusicHeadline(host, line == 0 ? "Похоже на" : focus.title,
                    32, line == 0 ? 0x99ffffff : WHITE);
            LayoutParams lineBox = new LayoutParams(-1, -2);
            lineBox.leftMargin = dp(72);
            lineBox.rightMargin = dp(16);
            lineBox.topMargin = dp(11 + 30 * line);
            header.addView(heading, lineBox);
        }

        HorizontalScrollView rowViewport = horizontal();
        LinearLayout row = new LinearLayout(host);
        row.setPadding(dp(16), 0, dp(16), 0);
        rowViewport.addView(row, new HorizontalScrollView.LayoutParams(-2, -1));
        float tileWidth = IosContentLayout.shelfCard(width, 3, 8, 150);
        column.addView(rowViewport, new LinearLayout.LayoutParams(-1, dp(tileWidth + 38)));
        fillRelatedArtists(row, related, tileWidth);
        loadRelatedWhenVisible(row, () -> host.loadRelatedMusicians(focus, live -> {
            if (row.isAttachedToWindow() && rowViewport.getScrollX() == 0) {
                List<Catalog.Item> candidates = new ArrayList<>(live);
                candidates.addAll(related);
                fillRelatedArtists(row, Catalog.mixMusicians(itemsOf(candidates, "artist"),
                        itemsOf(candidates, "album"), itemsOf(candidates, "track")), tileWidth);
            }
        }));
        press(hero, .97f, () -> host.open(focus));
        LinearLayout.LayoutParams region = new LinearLayout.LayoutParams(-1, height);
        region.setMargins(dp(16), dp(16), dp(16), dp(16));
        parent.addView(hero, region);
    }

    private static void loadRelatedWhenVisible(View row, Runnable load) {
        class Visible implements OnAttachStateChangeListener, android.view.ViewTreeObserver.OnPreDrawListener {
            final android.graphics.Rect bounds = new android.graphics.Rect();
            @Override public boolean onPreDraw() {
                if (row.getGlobalVisibleRect(bounds) && bounds.height() > 0) {
                    row.getViewTreeObserver().removeOnPreDrawListener(this);
                    row.removeOnAttachStateChangeListener(this);
                    load.run();
                }
                return true;
            }
            @Override public void onViewAttachedToWindow(View view) {
                row.getViewTreeObserver().addOnPreDrawListener(this);
            }
            @Override public void onViewDetachedFromWindow(View view) {
                if (row.getViewTreeObserver().isAlive()) row.getViewTreeObserver().removeOnPreDrawListener(this);
            }
        }
        row.addOnAttachStateChangeListener(new Visible());
    }

    private void fillRelatedArtists(LinearLayout row, List<Catalog.Item> related, float tileWidth) {
        row.removeAllViews();
        List<Catalog.Item> tracks = itemsOf(related, "track");
        for (Catalog.Item item : related) {
            View tile = musicCard(item, recordCover(item), item.title, item.subtitle,
                    tileWidth, "artist".equals(item.type));
            tile.setTag(item);
            tile.setContentDescription(item.title);
            press(tile, .97f, () -> {
                if ("track".equals(item.type)) host.playSearchResult(item, tracks);
                else host.open(item);
            });
            addShelfItem(row, tile, dp(tileWidth), -1);
        }
    }

    private void stationShelf(LinearLayout parent, String title, String[] names, String[] assets) {
        stationShelf(parent, title, names, assets, false);
    }

    private void stationShelf(LinearLayout parent, String title, String[] names, String[] assets, boolean includePlayer) {
        List<Catalog.Item> stations = new ArrayList<>();
        for (int i = 0; i < names.length; i++) stations.add(WaveStation.named(names[i], assets[i]));
        LinearLayout row = shelf(parent, title, 24, stations);
        if (includePlayer) {
            float width = IosContentLayout.shelfCard(layoutWidth, 2, 8, 224);
            boolean showActive = currentTrack != null && "track".equals(currentTrack.type) && !WaveTracks.contains(currentTrack);
            FrameLayout tile = coverBox(showActive ? currentTrack : null, showActive ? recordCover(currentTrack) : "mockStationNowPlaying", 12);
            View shade = new View(host);
            tile.addView(shade, new LayoutParams(-1, -1));
            bindArtworkTone(tile, shade, null);
            LinearLayout caption = column();
            caption.addView(text("Играет сейчас", 15, 20, 0x99ffffff, false));
            LinearLayout credit = new LinearLayout(host);
            credit.setGravity(Gravity.CENTER_VERTICAL);
            String artist = showActive ? currentTrack.subtitle : "Sonic Youth";
            Catalog.Item artistItem = showActive ? findTitle(artist, "artist") : null;
            credit.addView(coverBox(artistItem == null ? currentTrack : artistItem,
                    showActive ? "" : "mockStationNowPlayingAvatar", 12), new LinearLayout.LayoutParams(dp(24), dp(24)));
            TextView name = text(artist, 15, 20, WHITE, false);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nameBox = new LinearLayout.LayoutParams(-1, -2);
            nameBox.leftMargin = dp(4);
            credit.addView(name, nameBox);
            caption.addView(credit);
            LayoutParams bottom = new LayoutParams(-1, -2, Gravity.BOTTOM);
            bottom.setMargins(dp(12), 0, dp(12), dp(12));
            tile.addView(caption, bottom);
            press(tile, .97f, showActive ? host::openChromePlayer : this::playWave);
            addShelfItem(row, tile, dp(width), dp(width));
        }
        for (int i = 0; i < names.length; i++) {
            Catalog.Item station = stations.get(i);
            addMusicTile(row, station, assets[i], 0, "", false, () -> host.playStation(station));
        }
    }

    private void addMusicTile(LinearLayout row, Catalog.Item item, String coverKey,
                              int counter, String unit, boolean artist, Runnable action) {
        float width = IosContentLayout.shelfCard(layoutWidth, 2, 8, 224);
        FrameLayout tile = coverBox(item, coverKey, 12);
        View shade = new View(host);
        LayoutParams shadeBox = new LayoutParams(-1, -1);
        shadeBox.topMargin = dp(width * .27f);
        tile.addView(shade, shadeBox);
        bindArtworkTone(tile, shade, null);
        LinearLayout caption = column();
        LayoutParams captionParams = new LayoutParams(-1, -2, Gravity.BOTTOM);
        captionParams.setMargins(dp(12), 0, dp(12), dp(8));
        if (counter > 0) {
            caption.addView(new MusicHeadline(host, Integer.toString(counter), 32, WHITE),
                    new LinearLayout.LayoutParams(-1, -2));
            TextView unitLabel = text(unit, 15, 20, 0x99ffffff, false);
            LinearLayout.LayoutParams unitParams = new LinearLayout.LayoutParams(-1, dp(20));
            unitParams.topMargin = -dp(6);
            caption.addView(unitLabel, unitParams);
            tile.addView(caption, captionParams);
            LinearLayout card = column();
            card.addView(tile, new LinearLayout.LayoutParams(-1, dp(width)));
            TextView title = text(item.title, 15, 20, WHITE, false);
            title.setMaxLines(artist ? 2 : 1);
            title.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(-1, -2);
            titleParams.topMargin = dp(6);
            card.addView(title, titleParams);
            press(card, .97f, action);
            addShelfItem(row, card, dp(width), dp(width + 6 + (artist ? 40 : 20)));
            return;
        }
        caption.addView(text("Моя волна", 15, 20, 0x99ffffff, false));
        TextView title = headline(item.title, 24, WHITE);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        caption.addView(title);
        tile.addView(caption, captionParams);
        press(tile, .97f, action);
        addShelfItem(row, tile, dp(width), dp(width));
    }

    private void bindArtworkTone(FrameLayout source, View fade, View backing) {
        ArtworkColor.bind((ImageView) source.getChildAt(0), 0xff383246, color -> setArtworkTone(fade, backing, color));
    }

    static void setArtworkTone(View fade, View backing, int swatch) {
        int opaque = swatch | 0xff000000;
        if (backing != null) backing.setBackgroundColor(opaque);
        fade.setBackground(ChromeFade.gradient(opaque, false));
    }

    private void playWave() {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        host.playStation(WaveStation.WHEEL[session.stationIndex].item);
    }

    private final class MusicHero extends FrameLayout {
        private final TextureView shader;
        private final TextView title;
        private final FrameLayout button;
        private final ImageView glyph;
        private final StationDrum drum;
        private Boolean shownPlaying;
        private final Runnable prepareStation = () -> host.warmStation(WaveStation.WHEEL[session.stationIndex].item);

        MusicHero() {
            super(host);
            setClipChildren(false);
            setClipToPadding(false);
            shader = new ShaderLoop(host);
            shader.setId(R.id.service_wave_shader);
            shader.setAlpha(.9f);
            addView(shader, new LayoutParams(dp(500), dp(500)));

            title = headline("Моя волна", 48, WHITE);
            title.setGravity(Gravity.CENTER);
            title.setSingleLine();
            addView(title, new LayoutParams(-1, dp(52)));

            button = new FrameLayout(host);
            button.setId(R.id.service_my_vibe_play);
            button.setBackground(round(dp(48), WHITE, 0));
            glyph = new ImageView(host) {
                private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
                    super.onSizeChanged(w, h, oldW, oldH);
                    if (w <= 0 || h <= 0) return;
                    paint.setShader(new LinearGradient(0, 0, w, h, palette(0xff5c28b1),
                            palette(0xff9c38ff), Shader.TileMode.CLAMP));
                    paint.setXfermode(new android.graphics.PorterDuffXfermode(
                            android.graphics.PorterDuff.Mode.SRC_IN));
                }
                @Override protected void onDraw(Canvas canvas) {
                    int layer = canvas.saveLayer(0, 0, getWidth(), getHeight(), null);
                    super.onDraw(canvas);
                    canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
                    canvas.restoreToCount(layer);
                }
            };
            glyph.setScaleType(ImageView.ScaleType.FIT_CENTER);
            glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            button.addView(glyph, new LayoutParams(dp(34), dp(34), Gravity.CENTER));
            press(button, .95f, ServiceView.this::playWave);
            addView(button, new LayoutParams(dp(96), dp(96)));
            updateGlyph();

            drum = new StationDrum(host, WaveStation.WHEEL.length, session.stationIndex,
                    index -> stationPetal(WaveStation.WHEEL[index]), index -> {
                        session.stationIndex = index;
                        removeCallbacks(prepareStation);
                        postDelayed(prepareStation, 280);
                        updateGlyph();
                    }, index -> host.playStation(WaveStation.WHEEL[index].item));
            drum.setId(R.id.service_vibe_drum);
            addView(drum, new LayoutParams(-1, dp(278)));
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            post(prepareStation);
        }

        @Override protected void onDetachedFromWindow() {
            removeCallbacks(prepareStation);
            super.onDetachedFromWindow();
        }

        void updateGlyph() {
            boolean wavePlaying = host.isStationPlaying(WaveStation.WHEEL[session.stationIndex].item);
            if (shownPlaying != null && shownPlaying == wavePlaying) return;
            shownPlaying = wavePlaying;
            IosAssets.apply(glyph, wavePlaying ? "iconPause" : "iconPlay");
            button.setContentDescription(wavePlaying ? "Пауза" : "Слушать Мою волну");
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int height = MeasureSpec.getSize(heightSpec);
            int shaderSize = Math.max(dp(500), Math.round(2 * titleCenter(height)));
            LayoutParams size = (LayoutParams) shader.getLayoutParams();
            size.width = size.height = shaderSize;
            super.onMeasure(widthSpec, heightSpec);
        }

        private float titleCenter(int height) {
            int navBottom = statusInset + dp(NAV_HEIGHT);
            return (navBottom + drumTop(height) - dp(190)) / 2f + dp(24);
        }

        private int drumTop(int height) {
            return Math.max(statusInset + dp(NAV_HEIGHT + 156), height - host.chromeClearance() - dp(174));
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int width = right - left;
            int height = bottom - top;
            int drumTop = drumTop(height);
            float centerY = titleCenter(height);
            int shaderLeft = (width - shader.getMeasuredWidth()) / 2;
            int shaderTop = Math.round(centerY - shader.getMeasuredHeight() / 2f);
            shader.layout(shaderLeft, shaderTop, shaderLeft + shader.getMeasuredWidth(), shaderTop + shader.getMeasuredHeight());
            int titleBottom = Math.round(centerY + title.getMeasuredHeight() / 2f);
            title.layout(0, titleBottom - title.getMeasuredHeight(), width, titleBottom);
            int buttonLeft = (width - button.getMeasuredWidth()) / 2;
            int buttonTop = Math.round(centerY + dp(118) - button.getMeasuredHeight() / 2f);
            button.layout(buttonLeft, buttonTop, buttonLeft + button.getMeasuredWidth(), buttonTop + button.getMeasuredHeight());
            drum.layout(0, drumTop, width, drumTop + drum.getMeasuredHeight());
        }
    }

    FrameLayout stationPetal(WaveStation station) {
        FrameLayout frame = new FrameLayout(host);
        frame.setClipChildren(false);
        frame.setClipToPadding(false);
        frame.addView(new PetalBlob(host, station), new LayoutParams(-1, -1));
        frame.setContentDescription(station.item.title);
        ImageView image = asset(station.agent, ImageView.ScaleType.FIT_CENTER);
        org.json.JSONObject context = host.personalWaveContext(station.item);
        // A kit context without its own shape may still carry the current artist's portrait as generic art.
        // Keep the native petal in that case; the unmasked artist image belongs in the hero.
        String artwork = context.optString("artworkAsset");
        if (artwork.isEmpty()) artwork = context.optString("shapeAsset");
        if (!PersonalCatalog.path(artwork).isEmpty() || artwork.startsWith("https://")) {
            String source = artwork;
            image.post(() -> host.loadRemoteArtwork(source,image));
        }
        int icon = 70;
        LayoutParams iconParams = new LayoutParams(dp(icon), dp(icon));
        iconParams.leftMargin = dp(149 - icon / 2f);
        iconParams.topMargin = dp(34 - icon / 2f);
        frame.addView(image, iconParams);

        TextView title = text(station.item.title, 15, 20, WHITE, false);
        title.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        title.setMaxLines(3);
        LayoutParams nameParams = new LayoutParams(dp(112), -2);
        nameParams.setMargins(dp(93), dp(74), 0, 0);
        frame.addView(title, nameParams);
        return frame;
    }

    static final class ShaderLoop extends TextureView implements TextureView.SurfaceTextureListener {
        private static final String SHADER = "media/ios/my-vibe-shader.mp4";
        private MediaPlayer player;
        private Surface surface;
        private boolean prepared;

        ShaderLoop(Context context) {
            super(context);
            setOpaque(false);
            setSurfaceTextureListener(this);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
            release();
            try (AssetFileDescriptor file = getContext().getAssets().openFd(SHADER)) {
                surface = new Surface(texture);
                MediaPlayer next = new MediaPlayer();
                player = next;
                next.setSurface(surface);
                next.setDataSource(file.getFileDescriptor(), file.getStartOffset(), file.getLength());
                next.setVolume(0, 0);
                next.setLooping(true);
                next.setOnPreparedListener(value -> {
                    if (value != player) return;
                    prepared = true;
                    updatePlayback();
                });
                next.setOnErrorListener((value, what, extra) -> {
                    if (value == player) release();
                    return true;
                });
                next.prepareAsync();
            } catch (IOException | RuntimeException error) {
                release();
            }
        }

        @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {}
        @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {}

        @Override
        public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
            release();
            return true;
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            updatePlayback();
        }

        private void updatePlayback() {
            if (!prepared || player == null) return;
            try {
                if (getWindowVisibility() == View.VISIBLE && isShown()) player.start();
                else if (player.isPlaying()) player.pause();
            } catch (IllegalStateException error) {
                release();
            }
        }

        private void release() {
            if (player != null) {
                player.release();
                player = null;
                prepared = false;
            }
            if (surface != null) {
                surface.release();
                surface = null;
            }
        }
    }

    private LinearLayout shelf(LinearLayout column, String title, int bottom, List<Catalog.Item> expanded) {
        CatalogShelves shelves = new CatalogShelves(host);
        shelves.heading(column, title, !expanded.isEmpty(), false,
                expanded.isEmpty() ? null : () -> shelves.open(title, expanded, tab));
        HorizontalScrollView scroll = horizontal();
        LinearLayout row = new LinearLayout(host);
        row.setPadding(dp(EDGE), 0, dp(EDGE), dp(bottom));
        row.setClipChildren(false);
        row.setClipToPadding(false);
        scroll.addView(row, new HorizontalScrollView.LayoutParams(-2, -2));
        column.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private void addShelfItem(LinearLayout row, View card, int width, int height) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, height);
        if (row.getChildCount() != 0) params.leftMargin = dp(GAP);
        row.addView(card, params);
    }

    private FrameLayout promoContainer(LinearLayout parent, int height) {
        FrameLayout region = new FrameLayout(host);
        region.setClipChildren(false);
        region.setClipToPadding(false);
        promoRegion = region;
        promoHeight = height;
        parent.addView(region, new LinearLayout.LayoutParams(-1, height + statusInset));
        return region;
    }

    private FrameLayout backdropLayer(Promo promo, float opacity) {
        FrameLayout layer = new FrameLayout(host);
        String key = promo.art.isEmpty() ? IosAssets.artworkKey(promo.item) : promo.art;
        Drawable preview = key.startsWith("https://") ? null : IosAssets.image(host, key, dp(86));
        View source;
        if (preview != null) {
            ImageView image = new ImageView(host);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setImageDrawable(preview);
            source = image;
        } else {
            source = coverBox(promo.item, promo.art, 0);
        }
        View art = BlurredArtwork.wrap(host, source, 60);
        layer.addView(art, new LayoutParams(-1, -1));
        art.setAlpha(opacity * .65f);
        View fade = new View(host) {
            private final Paint paint = new Paint();
            @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
                if (height == 0) return;
                float clearStop = tab == BOOKS ? .55f : Math.min(.999f, dp(300) / (float) height);
                float blackStop = tab == BOOKS ? 1 : Math.max(clearStop + .001f, Math.min(1, dp(460) / (float) height));
                paint.setShader(new LinearGradient(0, 0, 0, height,
                        new int[] {0, 0, Color.BLACK, Color.BLACK},
                        new float[] {0, clearStop, blackStop, 1}, Shader.TileMode.CLAMP));
            }

            @Override protected void onDraw(Canvas canvas) {
                canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
            }
        };
        layer.addView(fade, new LayoutParams(-1, -1));
        layer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        return layer;
    }

    private FrameLayout bookCover(Catalog.Item item, String art) {
        return new BookFigure(host, !host.usesPersonalCatalog() && BookEditionArt.published(item.url) || art.isEmpty()
                ? host.art(item, 0) : coverBox(item, art, 0));
    }

    private FrameLayout coverBox(Catalog.Item item, String key, float radius) {
        MaskFrame result = new MaskFrame(host);
        result.setBackgroundColor(0xff191919);
        View image;
        if (key.startsWith("https://") && item != null) {
            result.addView(host.art(item, 0), new LayoutParams(-1, -1));
            ImageView scene = new ImageView(host);
            scene.setScaleType(ImageView.ScaleType.CENTER_CROP);
            scene.post(() -> host.loadRemoteArtwork(key, scene));
            image = scene;
        } else if (!key.isEmpty()) {
            ImageView local = new ImageView(host);
            local.setScaleType(ImageView.ScaleType.CENTER_CROP);
            local.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            local.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                int pixels = Math.max(right - left, bottom - top);
                int previous = Math.max(oldRight - oldLeft, oldBottom - oldTop);
                if (pixels <= 0 || (pixels == previous && local.getDrawable() != null)) return;
                if (key.startsWith("ref:")) {
                    Bitmap bitmap = referenceCover(key.substring(4));
                    if (bitmap != null) local.setImageBitmap(bitmap);
                } else {
                    local.setImageDrawable(IosAssets.image(host, key, pixels));
                }
            });
            image = local;
        } else if (item != null) {
            image = host.art(item, 0);
        } else {
            image = new View(host);
        }
        result.addView(image, new LayoutParams(-1, -1));
        if (radius > 0) rounded(result, dp(radius));
        return result;
    }

    private Bitmap referenceCover(String key) {
        Bitmap bitmap = REFERENCE_COVERS.get(key);
        if (bitmap != null) return bitmap;
        try (InputStream input = StockArtwork.open(host, "ios_service_reference/" + key + ".png")) {
            bitmap = BitmapFactory.decodeStream(input);
            if (bitmap != null) REFERENCE_COVERS.put(key, bitmap);
            return bitmap;
        } catch (IOException ignored) {
            return null;
        }
    }

    private void clipTop(FrameLayout view, float radius) {
        ((MaskFrame) view).setCorners(new float[] {radius, radius, radius, radius, 0, 0, 0, 0});
        ((MaskFrame) view).setBorder(getResources().getDisplayMetrics().density * .67f, 0x29ffffff);
    }

    private static final class MaskFrame extends FrameLayout {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clipPath = new Path();
        private float[] corners;
        private float strokeWidth;
        private int strokeColor;

        MaskFrame(Context context) {
            super(context);
            stroke.setStyle(Paint.Style.STROKE);
        }

        void setCorners(float[] radii) {
            corners = radii;
            updatePath();
        }

        void setBorder(float width, int color) {
            strokeWidth = width;
            stroke.setStrokeWidth(width * 2);
            strokeColor = color;
            updateBorder();
            invalidate();
        }

        private void updateBorder() {
            if (strokeWidth == 0 || getHeight() == 0) return;
            stroke.setShader(new LinearGradient(0, 0, 0, getHeight(), strokeColor,
                    strokeColor & 0x00ffffff, Shader.TileMode.CLAMP));
        }

        private void updatePath() {
            updateBorder();
            clipPath.reset();
            if (corners != null) {
                clipPath.addRoundRect(new RectF(0, 0, getWidth(), getHeight()), corners, Path.Direction.CW);
            }
            invalidate();
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            updatePath();
        }

        @Override public void draw(Canvas canvas) {
            if (corners == null) {
                super.draw(canvas);
                return;
            }
            canvas.save();
            canvas.clipPath(clipPath);
            super.draw(canvas);
            if (strokeWidth > 0) canvas.drawPath(clipPath, stroke);
            canvas.restore();
        }
    }

    private View action(String title, String icon, boolean accent, Runnable action) {
        LinearLayout button = new LinearLayout(host);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(icon.isEmpty() ? 24 : 20), 0, dp(24), 0);
        button.setBackground(accent ? new IosAccentDrawable(host) : round(dp(24), 0x14ffffff, 0x35ffffff));
        if (!icon.isEmpty()) {
            ImageView glyph = asset(icon, ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(24), dp(24));
            iconParams.rightMargin = dp(8);
            button.addView(glyph, iconParams);
        }
        TextView heading = text(title, 15, 20, WHITE, true);
        heading.setGravity(Gravity.CENTER);
        button.addView(heading, new LinearLayout.LayoutParams(-2, -1));
        button.setContentDescription(title);
        press(button, .95f, action);
        return button;
    }

    private final class FadeView extends View {
        private final Paint paint = new Paint();
        private final int[] colors;
        private final float[] stops;

        FadeView(int[] colors, float[] stops) {
            super(host);
            this.colors = colors;
            this.stops = stops;
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            if (h > 0) paint.setShader(new LinearGradient(0, 0, 0, h, colors, stops, Shader.TileMode.CLAMP));
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
        }
    }

    /** Older Android versions use a static, downsampled blur for bundled promo art. */


    private static final class PetalBlob extends View {
        private static final float[] LOCATIONS = {
                0, .111674f, .208059f, .2912f, .363141f, .425926f, .4816f, .532207f,
                .579793f, .6264f, .674074f, .724859f, .7808f, .843941f, .916326f, 1
        };
        private static final float[] OPACITIES = {
                1, .922548f, .849719f, .7808f, .715081f, .651852f, .5904f, .530015f,
                .469985f, .4096f, .348148f, .284919f, .2192f, .150281f, .0774519f, 0
        };
        private static final LruCache<Long, Bitmap> RASTERS = new LruCache<>(9);
        private final android.graphics.Bitmap raster;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        PetalBlob(Context context, WaveStation station) {
            super(context);
            long colors = ((long) station.fill << 32) | (station.rim & 0xffffffffL);
            Bitmap stored = RASTERS.get(colors);
            if (stored == null) { stored = raster(station); RASTERS.put(colors, stored); }
            raster = stored;
        }

        private static android.graphics.Bitmap raster(WaveStation station) {
            float scale = 1.5f;
            int width = Math.round(309 * scale), height = Math.round(374 * scale);
            android.graphics.Bitmap image = android.graphics.Bitmap.createBitmap(width, height,
                    android.graphics.Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(image);
            canvas.scale(scale, scale);
            canvas.translate(48, 48);

            Path path = new Path();
            float x = -31.6468f, y = 34 - 31.6468f;
            path.moveTo(209.527f + x, 188.805f + y);
            path.cubicTo(165.876f + x, 253.307f + y, 98.5314f + x, 289.855f + y, 59.1092f + x, 270.437f + y);
            path.cubicTo(19.687f + x, 251.02f + y, 23.1153f + x, 182.99f + y, 66.7666f + x, 118.488f + y);
            path.cubicTo(110.418f + x, 53.9866f + y, 177.762f + x, 17.4387f + y, 217.184f + x, 36.8562f + y);
            path.cubicTo(256.607f + x, 56.2737f + y, 253.178f + x, 124.304f + y, 209.527f + x, 188.805f + y);
            path.close();
            int fillColor = palette(station.fill), rimColor = palette(station.rim);
            int[] fill = new int[LOCATIONS.length];
            for (int i = 0; i < fill.length; i++) {
                float opacity = OPACITIES[i];
                fill[i] = Color.argb(Math.round(255 * opacity),
                        Math.round(Color.red(fillColor) * opacity),
                        Math.round(Color.green(fillColor) * opacity),
                        Math.round(Color.blue(fillColor) * opacity));
            }
            Paint blob = new Paint(Paint.ANTI_ALIAS_FLAG);
            Shader gradient = new LinearGradient(176.187f, 35.751f, 90.064f, 152.698f,
                    fill, LOCATIONS, Shader.TileMode.CLAMP);
            blob.setShader(gradient);

            // The source crossfades the sharp and blurred raster along the same diagonal.
            Paint mask = new Paint(Paint.ANTI_ALIAS_FLAG);
            mask.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN));
            float x0 = .82f * 309 - 48, y0 = .12f * 374 - 48;
            float x1 = .2f * 309 - 48, y1 = .7f * 374 - 48;
            canvas.saveLayer(-48, -48, 261, 326, null);
            blob.setMaskFilter(new android.graphics.BlurMaskFilter(15.82f, android.graphics.BlurMaskFilter.Blur.NORMAL));
            canvas.drawPath(path, blob);
            blob.setMaskFilter(null);
            mask.setShader(new LinearGradient(x0, y0, x1, y1, 0, WHITE, Shader.TileMode.CLAMP));
            canvas.drawRect(-48, -48, 261, 326, mask);
            canvas.restore();

            canvas.saveLayer(-48, -48, 261, 326, null);
            canvas.save();
            canvas.clipRect(0, 34, 213, 278);
            canvas.drawPath(path, blob);
            canvas.clipPath(path);
            blob.setStyle(Paint.Style.STROKE);
            blob.setStrokeWidth(2);
            blob.setShader(new LinearGradient(184.771f, 36.502f, 122.291f, 143.540f,
                    rimColor, rimColor & 0x00ffffff, Shader.TileMode.CLAMP));
            canvas.drawPath(path, blob);
            canvas.restore();
            mask.setShader(new LinearGradient(x0, y0, x1, y1, WHITE, 0, Shader.TileMode.CLAMP));
            canvas.drawRect(-48, -48, 261, 326, mask);
            canvas.restore();
            return image;
        }

        @Override protected void onDraw(Canvas canvas) {
            float sx = getWidth() / 213f;
            float sy = getHeight() / 278f;
            canvas.drawBitmap(raster, null, new RectF(-48 * sx, -48 * sy, 261 * sx, 326 * sy), paint);
        }
    }

    private static final class Promo {
        final Catalog.Item item;
        final String art, logo, blurb, media;
        final boolean canSave;

        Promo(Catalog.Item item, String art, String logo, String blurb, String media, boolean canSave) {
            this.item = item;
            this.art = art;
            this.logo = logo;
            this.blurb = blurb;
            this.media = media;
            this.canSave = canSave;
        }

        Catalog.Item playable() {
            return media.isEmpty() ? item : item.withMedia(media);
        }
    }

    private Catalog.Item findTitle(String title, String type) {
        for (Catalog.Item item : items) if (item.title.equals(title) && item.type.equals(type)) return item;
        return null;
    }

    private Catalog.Item requireEntry(String id, String type, String title, String subtitle, String description) {
        for (Catalog.Item item : items) if (item.id.equals(id) && item.type.equals(type)) return item;
        return entry(id, type, title, subtitle, description);
    }

    private static Catalog.Item entry(String id, String type, String title, String subtitle, String description) {
        return new Catalog.Item(id, type, title, subtitle, description, "", "", "");
    }

    private static boolean isMovie(Catalog.Item item) {
        return "movie".equals(item.type) || "series".equals(item.type);
    }

    private static List<Catalog.Item> itemsOf(List<Catalog.Item> source, String... types) {
        List<Catalog.Item> out = new ArrayList<>();
        for (Catalog.Item item : source) {
            for (String type : types) {
                if (!item.type.equals(type)) continue;
                out.add(item);
                break;
            }
        }
        return out;
    }

    private static <T> List<T> limit(List<T> items, int size) {
        return items.subList(0, Math.min(size, items.size()));
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(host);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private HorizontalScrollView horizontal() {
        HorizontalScrollView view = new HorizontalScrollView(host);
        view.setHorizontalScrollBarEnabled(false);
        view.setOverScrollMode(View.OVER_SCROLL_NEVER);
        return view;
    }

    private void spacer(LinearLayout column, float height) {
        column.addView(new View(host), new LinearLayout.LayoutParams(1, dp(height)));
    }

    private TextView headline(String title, float size, int color) {
        TextView view = new TextView(host);
        view.setTypeface(IosAssets.display(host, true));
        view.setIncludeFontPadding(false);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setText(title);
        if (size == 24) view.setLetterSpacing(.015f);
        if (Build.VERSION.SDK_INT >= 28) view.setLineHeight(dp(size));
        return view;
    }

    private TextView text(String title, float size, int line, int color, boolean semibold) {
        TextView view = new TextView(host);
        view.setTypeface(IosAssets.text(host, semibold));
        view.setIncludeFontPadding(false);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setText(title);
        if (Build.VERSION.SDK_INT >= 28) {
            view.setLineHeight(dp(line));
        } else {
            Paint.FontMetricsInt metrics = view.getPaint().getFontMetricsInt();
            view.setLineSpacing(dp(line) - (metrics.descent - metrics.ascent), 1);
        }
        return view;
    }

    private ImageView asset(String key, ImageView.ScaleType scale) {
        ImageView image = new ImageView(host);
        image.setScaleType(scale);
        IosAssets.apply(image, key);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    private void press(View view, float down, Runnable action) {
        view.setOnClickListener(clicked -> action.run());
        IosShelfUi.pressScale(view, down);
    }

    private static void rounded(View view, float radius) {
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View target, Outline outline) {
                outline.setRoundRect(0, 0, target.getWidth(), target.getHeight(), radius);
            }
        });
        view.setClipToOutline(true);
    }

    private static GradientDrawable round(int radius, int color, int border) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius);
        if (border != 0) shape.setStroke(1, border);
        return shape;
    }

    private int dp(float value) {
        return host.dp(value);
    }

    private static int palette(int color) {
        float[] rgb = SRGB_FROM_P3.transform(Color.red(color) / 255f, Color.green(color) / 255f,
                Color.blue(color) / 255f);
        return Color.argb(Color.alpha(color), clampByte(rgb[0]), clampByte(rgb[1]), clampByte(rgb[2]));
    }

    private static int clampByte(float value) {
        return Math.round(Math.max(0, Math.min(1, value)) * 255);
    }
}
