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
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.RenderEffect;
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
import android.view.MotionEvent;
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
    private static final int RANK_TINT = palette(0xffe2bce8);
    private static final int NAV_HEIGHT = 56;
    private static final int CONTENT_TOP = 60;
    private static final int EDGE = 16;
    private static final int GAP = 8;
    private static final int MOVIE_PROGRESS = palette(0xffd88dfc);
    private static final LruCache<String, Bitmap> REFERENCE_COVERS = new LruCache<String, Bitmap>(7 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };

    private static final String[][] FILTERS = {
            {},
            {"Моя волна", "Для вас", "Подкасты", "Тренды", "Детям"},
            {"Кино", "Спорт", "Каналы", "Детям"},
            {"Книги", "Аудиокниги", "Детям"}
    };
    private static final String[][] CINEMA_ROWS = {
            {"Авторское кино", "Идеальные дни", "Анатомия падения", "Паразиты", "Анора", "Титан"},
            {"Документальное", "Человек на проволоке", "Выход через сувенирную лавку", "Корпорация «Еда»", "Вальс с Баширом"},
            {"Смотреть на выходных", "Летучий корабль", "Сто лет тому вперёд", "Батя", "Пророк"},
            {"Оскароносцы", "Титаник", "Форрест Гамп", "Гладиатор", "Оппенгеймер"},
            {"Фантастика", "Интерстеллар", "Матрица", "Начало", "Бегущий по лезвию"},
            {"Мультфильмы", "Унесённые призраками", "ВАЛЛ-И", "Головоломка", "Коко"}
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

    private static final class Session {
        final int[] promos = new int[4];
        Catalog.Item lastWave;
        String lastStation;
    }

    private final MainActivity host;
    private final int tab;
    private final List<Catalog.Item> items;
    private final List<Catalog.Item> recents;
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
    private View scrollShade;
    private View statusShade;
    private int statusInset;
    private FrameLayout promoRegion;
    private int promoHeight;
    private MusicHero musicHero;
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
        filter = Math.max(0, Math.min(FILTERS[tab].length - 1,
                host.getIntent().getIntExtra("qa_service_filter", 0)));
        session = SESSIONS.computeIfAbsent(host, ignored -> new Session());
        layoutWidth = Math.round(host.getResources().getDisplayMetrics().widthPixels
                / host.getResources().getDisplayMetrics().density);
        setBackgroundColor(Color.BLACK);
        content = new FrameLayout(host);
        addView(content, new LayoutParams(-1, -1));
        if (drawsPromoUnderStatusBar()) {
            statusShade = new View(host);
            statusShade.setBackgroundColor(0xdd000000);
            statusShade.setAlpha(0);
            statusShade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(statusShade, new LayoutParams(-1, 0, Gravity.TOP));
        }
        buildTopBar();
        render();
    }

    boolean drawsPromoUnderStatusBar() {
        return tab == CINEMA || tab == BOOKS;
    }

    void setStatusInset(int inset) {
        if (!drawsPromoUnderStatusBar() || statusInset == inset) return;
        statusInset = inset;
        LayoutParams nav = (LayoutParams) topBar.getLayoutParams();
        nav.topMargin = inset;
        topBar.setLayoutParams(nav);
        LayoutParams shade = (LayoutParams) statusShade.getLayoutParams();
        shade.height = inset;
        statusShade.setLayoutParams(shade);
        if (promoRegion != null) {
            LinearLayout.LayoutParams region = (LinearLayout.LayoutParams) promoRegion.getLayoutParams();
            region.height = promoHeight + inset;
            promoRegion.setLayoutParams(region);
        }
        content.setPadding(0, filter == 0 ? 0 : statusInset, 0, 0);
    }

    void updateOnline(List<Catalog.Item> entries) {
        if (entries.isEmpty() || online.equals(entries)) return;
        online = new ArrayList<>(entries);
        if ((filter == 0 && tab != MUSIC) || (filter == 1 && tab == MUSIC)) {
            int offset = feed == null ? 0 : feed.getScrollY();
            render();
            ScrollView refreshed = feed;
            if (offset > 0 && refreshed != null) refreshed.post(() -> refreshed.scrollTo(0, offset));
        }
    }

    void updatePlayback(Catalog.Item active, boolean isPlaying) {
        currentTrack = active;
        playing = isPlaying;
        if (musicHero != null) musicHero.updateGlyph();
    }

    void scrollToTop() {
        if (feed != null) feed.smoothScrollTo(0, 0);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        int dpWidth = Math.round(width / getResources().getDisplayMetrics().density);
        if (dpWidth > 0 && dpWidth != layoutWidth) {
            layoutWidth = dpWidth;
            post(() -> {
                if (getWidth() == width) render();
            });
        }
    }

    private void buildTopBar() {
        topBar = new FrameLayout(host);
        topBar.setId(R.id.service_top_nav);
        addView(topBar, new LayoutParams(-1, dp(NAV_HEIGHT), Gravity.TOP));

        scrollShade = new View(host);
        scrollShade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0xdd000000, 0x55000000}));
        scrollShade.setAlpha(0);
        topBar.addView(scrollShade, new LayoutParams(-1, -1));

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

        FrameLayout profile = new FrameLayout(host);
        FrameLayout aura = new FrameLayout(host);
        View ring = new View(host) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
                if (w <= 0) return;
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2));
                paint.setShader(new LinearGradient(0, 0, w, 0,
                        new int[] {palette(0xffff5c4d), palette(0xffeb469f), palette(0xff8341ef), palette(0xff3f68f9)},
                        new float[] {0, .2656f, .75f, 1}, Shader.TileMode.CLAMP));
            }
            @Override protected void onDraw(Canvas canvas) {
                canvas.drawCircle(getWidth() / 2f, getHeight() / 2f,
                        Math.min(getWidth(), getHeight()) / 2f - dp(1), paint);
            }
        };
        View photo = host.profileAvatar(20);
        rounded(photo, dp(24));
        aura.addView(ring, new LayoutParams(-1, -1));
        aura.addView(photo, new LayoutParams(dp(40), dp(40), Gravity.CENTER));
        profile.addView(aura, new LayoutParams(dp(48), dp(48), Gravity.CENTER));
        profile.setContentDescription("Профиль");
        press(profile, .95f, openProfile);
        LinearLayout.LayoutParams avatarParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        avatarParams.rightMargin = dp(EDGE);
        row.addView(profile, avatarParams);
        renderFilters();
    }

    private void renderFilters() {
        filterButtons.removeAllViews();
        for (int i = 0; i < FILTERS[tab].length; i++) {
            final int index = i;
            boolean selected = filter == i;
            TextView pill = headline(FILTERS[tab][i], 24, selected ? RANK_TINT : WHITE);
            pill.setGravity(Gravity.CENTER);
            pill.setSingleLine();
            pill.setPadding(dp(10), 0, dp(10), 0);
            pill.setSelected(selected);
            if (selected) {
                pill.setBackground(new SurfaceFill(false));
                pill.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        pill.getPaint().setShader(new LinearGradient(0, dp(6), 0, dp(34),
                                palette(0xe6e5b3fd), SUBTLE, Shader.TileMode.CLAMP)));
            }
            press(pill, .96f, () -> selectFilter(index));
            filterButtons.addView(pill, new LinearLayout.LayoutParams(-2, -1));
        }
    }

    private void selectFilter(int index) {
        if (filter == index) return;
        filter = index;
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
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
        content.setPadding(0, filter == 0 ? 0 : statusInset, 0, 0);
        if (statusShade != null) statusShade.setAlpha(0);
        scrollShade.setAlpha(0);
        if (tab == MUSIC && filter == 0) {
            musicHero = new MusicHero();
            content.addView(musicHero, new LayoutParams(-1, -1));
            return;
        }
        if (filter != 0 && !(tab == MUSIC && filter == 1)) {
            TextView stub = headline(FILTERS[tab][filter], 32, 0x66ffffff);
            stub.setGravity(Gravity.CENTER);
            content.addView(stub, new LayoutParams(-1, -1));
            return;
        }
        feed = new ScrollView(host);
        feed.setClipToPadding(false);
        feed.setVerticalScrollBarEnabled(false);
        feed.setOverScrollMode(View.OVER_SCROLL_NEVER);
        feed.setOnScrollChangeListener((view, x, y, oldX, oldY) -> {
            float alpha = Math.min(1, Math.max(0, y / (float) dp(24)));
            scrollShade.setAlpha(alpha);
            if (statusShade != null) statusShade.setAlpha(alpha);
        });
        LinearLayout column = column();
        column.setPadding(0, 0, 0, host.chromeClearance() + dp(16));
        feed.addView(column, new ScrollView.LayoutParams(-1, -2));
        content.addView(feed, new LayoutParams(-1, -1));
        switch (tab) {
            case CINEMA: cinema(column); break;
            case BOOKS: books(column); break;
            case MUSIC: musicForYou(column); break;
            default: break;
        }
    }

    private void cinema(LinearLayout column) {
        List<Promo> promos = new ArrayList<>();
        List<Catalog.Item> live = itemsOf(online, "movie", "series");
        if (live.isEmpty()) {
            promos.add(new Promo(requireEntry("yura", "movie", "Здесь был Юра", "", ""),
                    "mockVideoStill", "mockLogoYura", "Двое братьев и один необычный день, который перевернёт их жизнь",
                    "asset:///media/ios/movie-short.mp4", false));
            promos.add(new Promo(requireEntry("kp-5283168", "movie", "Идеальные дни", "", ""),
                    "mockChipMovieStill", "", "Обыкновенный уборщик ищет красоту в каждом мгновении",
                    "asset:///media/ios/movie-short.mp4", false));
        } else {
            for (Catalog.Item item : limit(live, 6)) {
                promos.add(new Promo(item, "", "", item.description, item.media, true));
            }
        }

        int cardWidth = Math.max(1, layoutWidth - 42);
        float frameHeight = cardWidth * 536f / 360f;
        int height = dp(frameHeight - 16);
        int coverHeight = dp(frameHeight * 416f / 500f);
        FrameLayout promo = promoContainer(column, height + dp(CONTENT_TOP));
        FrameLayout backdrop = new FrameLayout(host);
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

            @Override protected void onPage(int index) {
                session.promos[CINEMA] = index;
                cinemaBackdrop(backdrop, promos.get(index));
            }
        };
        LayoutParams slideParams = new LayoutParams(-1, height, Gravity.BOTTOM);
        strip.setId(R.id.service_cinema_promo);
        promo.addView(strip, slideParams);
        strip.populate();
        cinemaBackdrop(backdrop, promos.get(Math.floorMod(session.promos[CINEMA], promos.size())));

        List<Promo> watching = new ArrayList<>();
        SharedPreferences progress = host.sessionPreferences("media_positions");
        for (Catalog.Item item : recents) {
            if (!isMovie(item) || progress.getInt(item.key(), 0) <= 0) continue;
            String still = IosAssets.recentArtworkKey(item);
            String media = item.media.isEmpty() ? "asset:///media/ios/movie-short.mp4" : item.media;
            watching.add(new Promo(item, still, "", "", media, true));
        }
        if (!watching.isEmpty()) {
            LinearLayout row = shelf(column, "Смотреть дальше", true, false, 8);
            int width = Math.max(124, 252 + layoutWidth - 402);
            for (Promo item : watching) {
                View card = continueMovie(item, width, progress.getInt(item.item.key(), 0));
                press(card, .97f, () -> primaryAction.accept(item.playable()));
                addShelfItem(row, card, dp(width), dp(width * 9f / 16 + 22));
            }
        }
        List<List<Catalog.Item>> themes = new ArrayList<>();
        for (int row = 0; row < CINEMA_ROWS.length; row++) {
            String[] names = CINEMA_ROWS[row];
            List<Catalog.Item> titles = new ArrayList<>();
            for (int i = 1; i < names.length; i++) {
                String title = names[i];
                Catalog.Item match = findTitle(title, "movie");
                if (match == null) match = entry("mock-cinema-" + row + "-" + i, "movie", title, "", "");
                titles.add(match);
            }
            themes.add(titles);
        }
        Set<String> seen = new HashSet<>();
        if (!live.isEmpty()) {
            movieShelf(column, "Топ кино за месяц", limit(live, 10), false, true);
        } else {
            List<Catalog.Item> ranked = topMovies(themes);
            movieShelf(column, "Топ кино за месяц", ranked, true, true);
            for (Catalog.Item movie : ranked) seen.add(movie.key());
        }
        for (int row = 0; row < CINEMA_ROWS.length; row++) {
            List<Catalog.Item> titles = themes.get(row);
            titles.removeIf(movie -> seen.contains(movie.key()));
            if (!titles.isEmpty()) {
                movieShelf(column, CINEMA_ROWS[row][0], titles, true, false);
            }
        }
    }

    private static List<Catalog.Item> topMovies(List<List<Catalog.Item>> lists) {
        List<Catalog.Item> picked = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int longest = lists.stream().mapToInt(List::size).max().orElse(0);
        for (int i = 0; i < longest; i++) {
            for (List<Catalog.Item> list : lists) {
                if (picked.size() == 10) return picked;
                if (i >= list.size()) continue;
                Catalog.Item movie = list.get(i);
                if (seen.add(movie.title.toLowerCase(Locale.ROOT))) picked.add(movie);
            }
        }
        return picked;
    }

    private View continueMovie(Promo movie, int width, int positionMs) {
        LinearLayout card = column();
        float coverHeight = width * 9f / 16;
        FrameLayout art = coverBox(movie.item, movie.art, 12);
        card.addView(art, new LinearLayout.LayoutParams(dp(width), dp(coverHeight)));
        art.addView(new FadeView(new int[] {0, 0x30000000}, null),
                new LayoutParams(-1, dp(40), Gravity.BOTTOM));
        if (movie.item.duration > 0) {
            double progress = Math.max(0, Math.min(1, positionMs / (movie.item.duration * 1000.0)));
            int minutes = Math.max(1, (int) Math.ceil((movie.item.duration - positionMs / 1000.0) / 60));
            String until = minutes < 60 ? minutes + " мин"
                    : minutes / 60 + " ч" + (minutes % 60 == 0 ? "" : " " + minutes % 60 + " мин");
            TextView time = text(until, 13, 16, 0x99ffffff, false);
            time.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            LayoutParams timeParams = new LayoutParams(-1, dp(16), Gravity.BOTTOM);
            timeParams.setMargins(dp(8), 0, dp(8), dp(15));
            art.addView(time, timeParams);
            FrameLayout track = new FrameLayout(host);
            track.setBackground(round(dp(2), 0x26ffffff, 0));
            View filled = new View(host);
            filled.setBackground(round(dp(2), MOVIE_PROGRESS, 0));
            track.addView(filled, new LayoutParams(dp((float) ((width - 16) * progress)), -1, Gravity.START));
            LayoutParams trackParams = new LayoutParams(-1, dp(3), Gravity.BOTTOM);
            trackParams.setMargins(dp(8), 0, dp(8), dp(8));
            art.addView(track, trackParams);
        }
        TextView title = text(movie.item.title, 13, 16, WHITE, false);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(16));
        params.topMargin = dp(6);
        card.addView(title, params);
        return card;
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
        View logo;
        if (!promo.logo.isEmpty()) {
            logo = asset(promo.logo, ImageView.ScaleType.FIT_CENTER);
        } else {
            TextView title = headline(promo.item.title, 28, WHITE);
            title.setGravity(Gravity.CENTER);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            logo = title;
        }
        LinearLayout.LayoutParams logoParams = new LinearLayout.LayoutParams(dp(238), dp(61.2f));
        logoParams.bottomMargin = dp(14.8f);
        meta.addView(logo, logoParams);
        TextView description = text(promo.blurb.isEmpty() ? promo.item.subtitle : promo.blurb, 15, 20, SUBTLE, false);
        description.setGravity(Gravity.CENTER);
        description.setMaxLines(3);
        description.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(description, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout buttons = new LinearLayout(host);
        buttons.setGravity(Gravity.CENTER);
        buttons.setPadding(0, dp(12), 0, dp(12));
        meta.addView(buttons, new LinearLayout.LayoutParams(-1, -2));
        View watch = action("Смотреть", "iconPlay", true, () -> primaryAction.accept(promo.playable()));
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

    private void cinemaBackdrop(FrameLayout target, Promo promo) {
        setBackdrop(target, promo, .35f);
    }

    private void movieShelf(LinearLayout parent, String title, List<Catalog.Item> cards, boolean mocks, boolean ranked) {
        LinearLayout row = shelf(parent, title, true, ranked, 8);
        float width = Math.max(1, 148 + (layoutWidth - 402) / 2f);
        for (int i = 0; i < cards.size(); i++) {
            Catalog.Item item = cards.get(i);
            float leading = ranked ? 48 * width / 148 : 0;
            FrameLayout cover = coverBox(item, mocks ? "mockMoviePoster" : "", 12);
            View card = captioned(cover, item.title, "", width, width * 1.5f, ranked ? 1 : 2, leading);
            if (ranked) addRank((FrameLayout) card, i + 1, width * .75f, width / 148f, leading);
            press(card, .97f, () -> host.open(item));
            addShelfItem(row, card, dp(width + leading), -2);
        }
    }

    private void books(LinearLayout column) {
        List<Promo> promos = new ArrayList<>();
        List<Catalog.Item> live = itemsOf(online, "book");
        if (live.isEmpty()) {
            for (String[] mock : BOOK_MOCKS) {
                Catalog.Item item = requireEntry(mock[0], "book", mock[1], mock[2], mock[4]);
                promos.add(new Promo(item, mock[3], "", mock[4], "", true));
            }
        } else {
            for (Catalog.Item item : limit(live, 6)) {
                promos.add(new Promo(item, "", "", item.description, "", true));
            }
        }

        float slot = Math.max(1, layoutWidth - 180);
        float scale = slot / 222f;
        int carouselHeight = dp(334 * scale);
        int coverHeight = dp(290 * scale);
        // The Swift mock catalog supplies a nil aspect even for local covers.
        // Keep the fixed 2:3 slot while the source artwork fills it.
        int coverWidth = dp(Math.round(290 * scale * 2f / 3f));
        int height = carouselHeight + dp(60 + 20 + 48 + 24);
        FrameLayout promo = promoContainer(column, height + dp(CONTENT_TOP));
        FrameLayout backdrop = new FrameLayout(host);
        promo.addView(backdrop, new LayoutParams(-1, -1));
        LinearLayout stack = column();
        stack.setGravity(Gravity.CENTER_HORIZONTAL);
        promo.addView(stack, new LayoutParams(-1, height, Gravity.BOTTOM));

        TextView description = text("", 15, 20, SUBTLE, false);
        description.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        description.setMaxLines(3);
        description.setEllipsize(TextUtils.TruncateAt.END);
        ServiceSwipeStrip strip = new ServiceSwipeStrip(host, promos.size(), session.promos[BOOKS],
                1, dp(slot), carouselHeight, dp(slot + 24f)) {
            @Override protected View makePage(int index, boolean centered) {
                Promo item = promos.get(index);
                FrameLayout slotView = new FrameLayout(host);
                slotView.setClipChildren(false);
                FrameLayout cover = bookCover(item.item, item.art, coverHeight);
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

            @Override protected void onPage(int index) {
                session.promos[BOOKS] = index;
                bookMeta(backdrop, description, promos.get(index));
            }
        };
        strip.setId(R.id.service_books_promo);
        stack.addView(strip, new LinearLayout.LayoutParams(-1, carouselHeight));
        LinearLayout.LayoutParams descParams = new LinearLayout.LayoutParams(-1, dp(60));
        descParams.leftMargin = descParams.rightMargin = dp(32 * scale);
        descParams.bottomMargin = dp(20);
        stack.addView(description, descParams);
        stack.addView(action("Читать книгу", "", true, () -> {
            int index = Math.floorMod(session.promos[BOOKS], promos.size());
            primaryAction.accept(promos.get(index).item);
        }), new LinearLayout.LayoutParams(-2, dp(48)));
        strip.populate();
        bookMeta(backdrop, description, promos.get(Math.floorMod(session.promos[BOOKS], promos.size())));

        List<Promo> books = live.isEmpty() ? promos : new ArrayList<>();
        if (!live.isEmpty()) {
            for (Catalog.Item item : limit(live, 10)) {
                books.add(new Promo(item, "", "", item.description, "", true));
            }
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

    private void bookMeta(FrameLayout target, TextView description, Promo current) {
        description.setText(current.blurb.isEmpty() ? current.item.subtitle : current.blurb);
        setBackdrop(target, current, .6f);
    }

    private void bookShelf(LinearLayout parent, String title, List<Promo> books, boolean ranked) {
        LinearLayout row = shelf(parent, title, true, ranked, 8);
        float scale = Math.max(1, 136 + (layoutWidth - 402) / 2f) / 136f;
        float height = 200 * scale;
        int index = 0;
        float width = Math.round(height * 2f / 3f);
        for (Promo book : books) {
            float leading = ranked ? 48 * scale : 0;
            FrameLayout cover = bookCover(book.item, book.art, dp(height));
            FrameLayout card = captioned(cover, book.item.title, book.item.subtitle, width, height,
                    ranked ? 1 : 2, leading);
            if (ranked) addRank(card, ++index, height / 2, scale, leading);
            press(card, .97f, () -> host.open(book.item));
            addShelfItem(row, card, dp(leading + width), -2);
        }
    }

    private void musicForYou(LinearLayout column) {
        spacer(column, 50);
        LinearLayout listened = shelf(column, "Слушали недавно", false, false, 24);
        float tiny = Math.max(64, (layoutWidth - 64) / 3f);
        View liked = musicCard(null, "musicLikedCover", "Мне нравится", "", tiny, false);
        press(liked, .97f, () -> host.showTab(4));
        addShelfItem(listened, liked, dp(tiny), -2);
        List<Catalog.Item> history = musicHistory();
        for (Catalog.Item item : history) {
            boolean artist = "artist".equals(item.type);
            Catalog.Item album = listeningAlbum(item);
            Catalog.Item destination = album == null ? item : album;
            View tile = musicCard(destination, recordCover(destination), destination.title,
                    destination.subtitle, tiny, artist);
            press(tile, .97f, () -> {
                if ("track".equals(destination.type)) primaryAction.accept(destination);
                else host.open(destination);
            });
            addShelfItem(listened, tile, dp(tiny), -2);
        }

        musicRelated(column, 0);
        List<Catalog.Item> tracks = itemsOf(history, "track");
        if (!tracks.isEmpty()) {
            LinearLayout repeated = shelf(column, "На повторе в этом месяце", false, false, 16);
            int[] counts = {184, 93, 701};
            int index = 0;
            for (Catalog.Item item : limit(tracks, counts.length)) {
                addMusicTile(repeated, item, recordCover(item), counts[index++], "раза", false,
                        () -> primaryAction.accept(item));
            }
        }
        stationShelf(column, "Жанры на ваш вкус",
                new String[] {"Трип-хоп", "Focus"}, new String[] {"mockStationTripHop", "mockStationFocus"});
        List<Catalog.Item> artists = itemsOf(recents, "artist");
        if (!artists.isEmpty()) {
            LinearLayout heroes = shelf(column, "Герои вашего месяца", false, false, 16);
            int[] minutes = {17, 6, 17};
            int index = 0;
            for (Catalog.Item item : limit(artists, minutes.length)) {
                addMusicTile(heroes, item, "", minutes[index++], "минут", true, () -> host.open(item));
            }
        }

        List<Catalog.Item> releases = itemsOf(online, "album");
        if (!releases.isEmpty()) {
            LinearLayout row = shelf(column, "Новые релизы", true, false, 24);
            float large = Math.max(120, 254 + layoutWidth - 402);
            for (Catalog.Item item : limit(releases, 8)) {
                View card = captioned(coverBox(item, "", 14), item.title, item.subtitle, large, large, 2, 0);
                press(card, .97f, () -> host.open(item));
                addShelfItem(row, card, dp(large), -2);
            }
        }

        musicRelated(column, 1);
        stationShelf(column, "Моя волна: любимые",
                new String[] {"Bosnian Rainbows", "Ride", "Portishead"},
                new String[] {"mockStationBosnianRainbows", "mockStationRide", "mockStationPortishead"});
        musicRelated(column, 2);
        stationShelf(column, "Совпадает с моментом",
                new String[] {"Спокойное", "Сентиментальное", "Грустное"},
                new String[] {"mockStationCalm", "mockStationSentimental", "mockStationSad"});
        musicRelated(column, 3);
        stationShelf(column, "Моя волна под любое дело",
                new String[] {"Бег", "В дороге", "Тренируюсь"},
                new String[] {"mockStationRun", "mockStationRoad", "mockStationSad"});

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

    private List<Catalog.Item> musicHistory() {
        List<Catalog.Item> history = itemsOf(recents, "track", "album", "playlist", "artist");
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
        LinearLayout tile = column();
        tile.addView(coverBox(item, art, circle ? width / 2 : 12),
                new LinearLayout.LayoutParams(dp(width), dp(width)));
        LinearLayout caption = column();
        if (!circle) caption.setPadding(0, 0, dp(8), 0);
        LinearLayout.LayoutParams cap = new LinearLayout.LayoutParams(-1, dp(32));
        cap.topMargin = dp(6);
        tile.addView(caption, cap);
        TextView name = text(title, 13, 16, WHITE, false);
        name.setMaxLines(subtitle.isEmpty() ? 2 : 1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        if (circle) name.setGravity(Gravity.CENTER_HORIZONTAL);
        caption.addView(name, new LinearLayout.LayoutParams(-1, -2));
        if (!subtitle.isEmpty()) {
            TextView credits = text(subtitle, 13, 16, 0x99ffffff, false);
            credits.setSingleLine();
            credits.setEllipsize(TextUtils.TruncateAt.END);
            caption.addView(credits, new LinearLayout.LayoutParams(-1, dp(16)));
        }
        tile.setContentDescription(subtitle.isEmpty() ? title : title + ", " + subtitle);
        return tile;
    }

    private void musicRelated(LinearLayout parent, int seed) {
        List<Catalog.Item> artists = itemsOf(online, "artist");
        if (seed == 0 && (referenceMusic || artists.size() < 2)) {
            Catalog.Item aquarium = new Catalog.Item("dz-4179081", "artist", "Аквариум", "", "",
                    "https://cdn-images.dzcdn.net/images/artist/7235346cb03b024ce187eca16aad019f/1000x1000-000000-80-0-0.jpg",
                    "", "https://www.deezer.com/artist/4179081");
            List<Catalog.Item> related = new ArrayList<>();
            related.add(entry("reference-nautilus", "artist", "Наутилус Помпилиус", "", ""));
            related.add(entry("reference-all-saints-house", "album", "Дом Всех Святых", "Aquarium", ""));
            related.add(entry("reference-ddt", "artist", "ДДТ", "", ""));
            artistRecommendation(parent, aquarium, "ref:aquarium", related,
                    new String[] {"ref:nautilus", "ref:all-saints-house", "ref:ddt"});
        } else if (artists.size() > seed + 1) {
            Catalog.Item focus = artists.get(seed);
            List<Catalog.Item> related = new ArrayList<>();
            for (int i = 0; i < Math.min(9, artists.size() - 1); i++) {
                related.add(artists.get((seed + i + 1) % artists.size()));
            }
            artistRecommendation(parent, focus, "", related, new String[0]);
        }
    }

    private void artistRecommendation(LinearLayout parent, Catalog.Item focus, String cover,
                                      List<Catalog.Item> related, String[] relatedArt) {
        float width = Math.max(1, layoutWidth - 32f);
        float scale = width / 343f;
        int height = dp(426 * scale);
        int photoHeight = dp(cover.startsWith("ref:") ? width * 647 / 1110 : 300 * scale);
        FrameLayout hero = new FrameLayout(host);
        hero.setBackgroundColor(0xff1f1f1f);
        rounded(hero, dp(24));
        FrameLayout photo = coverBox(focus, cover, 0);
        hero.addView(photo, new LayoutParams(-1, photoHeight));
        FrameLayout reflection = coverBox(focus, cover, 0);
        reflection.setScaleY(-1);
        reflection.setAlpha(.65f);
        if (Build.VERSION.SDK_INT >= 31) {
            reflection.setRenderEffect(RenderEffect.createBlurEffect(dp(25), dp(25), Shader.TileMode.CLAMP));
        }
        LayoutParams reflectionParams = new LayoutParams(-1, photoHeight);
        reflectionParams.topMargin = photoHeight;
        hero.addView(reflection, reflectionParams);
        hero.addView(new FadeView(new int[] {0, 0x80000000, 0x99000000},
                        new float[] {151f / 426f, .78f, 1}),
                new LayoutParams(-1, -1));

        LinearLayout column = column();
        LayoutParams floatAtBottom = new LayoutParams(-1, -2, Gravity.BOTTOM);
        floatAtBottom.bottomMargin = dp(16);
        hero.addView(column, floatAtBottom);
        LinearLayout header = new LinearLayout(host);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), 0, dp(16), 0);
        LinearLayout.LayoutParams headerParams = new LinearLayout.LayoutParams(-1, dp(62));
        headerParams.bottomMargin = dp(12);
        column.addView(header, headerParams);

        FrameLayout play = new FrameLayout(host);
        play.setClipChildren(false);
        View glow = asset("musicMicroShaderPoster", ImageView.ScaleType.FIT_CENTER);
        LayoutParams glowParams = new LayoutParams(dp(80), dp(80), Gravity.CENTER);
        glow.setAlpha(.72f);
        glow.setTranslationY(-dp(5));
        play.addView(glow, glowParams);
        play.addView(asset("iconPlay", ImageView.ScaleType.FIT_CENTER),
                new LayoutParams(dp(24), dp(24), Gravity.CENTER));
        play.setContentDescription("Слушать похожее на " + focus.title);
        press(play, .95f, () -> host.open(focus));
        LinearLayout.LayoutParams playParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        playParams.rightMargin = dp(8);
        header.addView(play, playParams);
        LinearLayout lines = column();
        TextView similar = headline("Похоже на", 32, 0x66ffffff);
        TextView artist = headline(focus.title, 32, WHITE);
        artist.setSingleLine();
        artist.setEllipsize(TextUtils.TruncateAt.END);
        lines.addView(similar, new LinearLayout.LayoutParams(-1, dp(32)));
        LinearLayout.LayoutParams artistParams = new LinearLayout.LayoutParams(-1, dp(32));
        artistParams.topMargin = -dp(2);
        lines.addView(artist, artistParams);
        header.addView(lines, new LinearLayout.LayoutParams(0, -2, 1));

        HorizontalScrollView rowViewport = horizontal();
        LinearLayout row = new LinearLayout(host);
        row.setPadding(dp(16), 0, dp(16), 0);
        rowViewport.addView(row, new HorizontalScrollView.LayoutParams(-2, -1));
        float tileWidth = Math.max(64, 102 + (layoutWidth - 402) / 3f);
        column.addView(rowViewport, new LinearLayout.LayoutParams(-1, dp(tileWidth + 38)));
        for (int i = 0; i < related.size(); i++) {
            Catalog.Item item = related.get(i);
            View tile = musicCard(item, i < relatedArt.length ? relatedArt[i] : "",
                    item.title, item.subtitle, tileWidth, "artist".equals(item.type));
            press(tile, .97f, () -> host.open(item));
            addShelfItem(row, tile, dp(tileWidth), -1);
        }
        press(hero, .97f, () -> host.open(focus));
        LinearLayout.LayoutParams region = new LinearLayout.LayoutParams(-1, height);
        region.setMargins(dp(16), dp(16), dp(16), dp(16));
        parent.addView(hero, region);
    }

    private void stationShelf(LinearLayout parent, String title, String[] names, String[] assets) {
        LinearLayout row = shelf(parent, title, false, false, 24);
        for (int i = 0; i < names.length; i++) {
            final String name = names[i];
            Catalog.Item station = entry("wave-" + assets[i], "station", name, "", "");
            addMusicTile(row, station, assets[i], 0, "", false, () -> playWave(name));
        }
    }

    private void addMusicTile(LinearLayout row, Catalog.Item item, String coverKey,
                              int counter, String unit, boolean artist, Runnable action) {
        float width = Math.max(82, 169 + (layoutWidth - 402) / 2f);
        FrameLayout tile = coverBox(item, coverKey, 12);
        tile.addView(new FadeView(new int[] {0, 0x26000000}, new float[] {.5f, 1}),
                new LayoutParams(-1, -1));
        LinearLayout caption = column();
        LayoutParams captionParams = new LayoutParams(-1, -2, Gravity.BOTTOM);
        captionParams.setMargins(dp(12), 0, dp(12), dp(8));
        if (counter > 0) {
            caption.addView(headline(Integer.toString(counter), 32, WHITE),
                    new LinearLayout.LayoutParams(-1, dp(32)));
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

    private static final Station[] STATIONS = {
            new Station("testosterone", "Укол тестостерона", "vibeAgentElectronicsPink", "", 0xffe7338f, 0xfff4a4cd),
            new Station("cream-soda", "Cream soda", "",
                    "https://cdn-images.dzcdn.net/images/artist/e41bf19f0bd5fbe74298b1981a21cd77/250x250-000000-80-0-0.jpg",
                    0xff5c8e9b, 0xff99f2ff),
            new Station("garage", "Спальничный гэридж", "vibeStationPopIndigo", "", 0xfff02a4f, 0xfff8a0b0),
            new Station("night-minimal", "Ночной минимал", "vibeAgentElectronicsBlue", "", 0xff426df5, 0xff9eb4fa),
            new Station("testosterone-altrock", "Укол тестостерона", "vibeAgentAltrock", "", 0xff4f6c9b, 0xffbbc8dd)
    };

    private void playWave(String station) {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        if (currentTrack != null && WaveTracks.contains(currentTrack)
                && TextUtils.equals(station, session.lastStation)) {
            session.lastWave = currentTrack;
        } else {
            session.lastWave = WaveTracks.neighbor(currentTrack);
        }
        session.lastStation = station;
        primaryAction.accept(session.lastWave);
    }

    private final class MusicHero extends FrameLayout {
        private final TextureView shader;
        private final TextView title;
        private final FrameLayout button;
        private final ImageView glyph;
        private final ServiceSwipeStrip drum;
        private Boolean shownPlaying;

        MusicHero() {
            super(host);
            setClipChildren(false);
            setClipToPadding(false);
            shader = new ShaderLoop(host);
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
            press(button, .95f, () -> playWave(null));
            addView(button, new LayoutParams(dp(96), dp(96)));
            updateGlyph();

            final float step = 380f * (float) Math.sin(Math.toRadians(18.5));
            drum = new ServiceSwipeStrip(host, STATIONS.length, 2, 2,
                    dp(213), dp(278), dp(step)) {
                @Override protected View makePage(int index, boolean centered) {
                    Station station = STATIONS[index];
                    FrameLayout petal = stationPetal(station);
                    petal.setContentDescription(station.title);
                    press(petal, .97f, () -> {
                        if (centered) playWave(station.id);
                        else step(nearestDirection(index));
                    });
                    FrameLayout slot = new FrameLayout(host);
                    slot.setClipChildren(false);
                    slot.setClipToPadding(false);
                    slot.addView(petal, new LayoutParams(-1, -1));
                    return slot;
                }

                @Override protected void transform(View child, float d, float pixels) {
                    double angle = Math.toRadians(18.5) * d;
                    float arc = Math.abs(angle) < Math.PI / 2
                            ? dp(380) * (float) Math.sin(angle) : d * pixels;
                    float scale = Math.max(.5f, 1 - .1f * Math.abs(d));
                    child.setPivotX(dp(149));
                    child.setPivotY(dp(278));
                    child.setTranslationX(arc + dp(213f / 2 - 149));
                    child.setScaleX(scale);
                    child.setScaleY(scale);
                    child.setTranslationZ(Math.min(2, Math.abs(d)));
                }

                @Override protected void onPage(int index) {
                    setTag(index);
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }

                private int nearestDirection(int index) {
                    int centered = getTag() instanceof Integer ? (int) getTag() : 2;
                    return Math.floorMod(index - centered, STATIONS.length) < 3 ? 1 : -1;
                }
            };
            drum.setId(R.id.service_vibe_drum);
            addView(drum, new LayoutParams(-1, dp(278)));
            drum.populate();
        }

        void updateGlyph() {
            boolean wavePlaying = playing && currentTrack != null && currentTrack.id.startsWith("my-vibe-");
            if (shownPlaying != null && shownPlaying == wavePlaying) return;
            shownPlaying = wavePlaying;
            IosAssets.apply(glyph, wavePlaying ? "iconPause" : "iconPlay");
            button.setContentDescription(wavePlaying ? "Пауза" : "Слушать Мою волну");
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int width = right - left;
            int height = bottom - top;
            int drumTop = Math.max(dp(NAV_HEIGHT + 156), height - host.chromeClearance() - dp(174));
            float centerY = (dp(NAV_HEIGHT) + drumTop - dp(190)) / 2f + dp(24);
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

    private FrameLayout stationPetal(Station station) {
        FrameLayout frame = new FrameLayout(host);
        frame.setClipChildren(false);
        frame.setClipToPadding(false);
        frame.addView(new PetalBlob(host, station), new LayoutParams(-1, -1));
        View image;
        if (station.photo.isEmpty()) {
            image = asset(station.agent, ImageView.ScaleType.FIT_CENTER);
        } else {
            Catalog.Item item = new Catalog.Item(station.id, "artist", station.title, "", "",
                    station.photo, "", "");
            image = coverBox(item, "cream-soda".equals(station.id) ? "ref:cream-soda" : "", 32);
        }
        int icon = station.photo.isEmpty() ? 70 : 64;
        LayoutParams iconParams = new LayoutParams(dp(icon), dp(icon));
        iconParams.leftMargin = dp(149 - icon / 2f);
        iconParams.topMargin = dp(34 - icon / 2f);
        frame.addView(image, iconParams);

        TextView title = text(station.title, 15, 20, WHITE, false);
        title.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        title.setMaxLines(3);
        LayoutParams nameParams = new LayoutParams(dp(112), -2);
        nameParams.setMargins(dp(93), dp(74), 0, 0);
        frame.addView(title, nameParams);
        return frame;
    }

    private static final class ShaderLoop extends TextureView implements TextureView.SurfaceTextureListener {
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

    private LinearLayout shelf(LinearLayout column, String title, boolean chevron, boolean ranked, int bottom) {
        LinearLayout header = new LinearLayout(host);
        header.setPadding(dp(EDGE), dp(16), dp(EDGE), dp(12));
        header.setGravity(Gravity.CENTER_VERTICAL);
        column.addView(header, new LinearLayout.LayoutParams(-1, dp(60)));
        if (ranked) {
            ImageView bolt = asset("iconTopTen", ImageView.ScaleType.FIT_CENTER);
            bolt.setColorFilter(RANK_TINT);
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(16), dp(16));
            iconParams.rightMargin = dp(4);
            header.addView(bolt, iconParams);
        }
        TextView label = headline(title, 24, ranked ? RANK_TINT : WHITE);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        if (Build.VERSION.SDK_INT >= 28) label.setAccessibilityHeading(true);
        header.addView(label, new LinearLayout.LayoutParams(-2, -2));
        if (chevron && !ranked) {
            ImageView arrow = asset("iconDropleft", ImageView.ScaleType.FIT_CENTER);
            arrow.setColorFilter(0x99ffffff);
            arrow.setScaleX(-1);
            arrow.setTranslationY(dp(2));
            LinearLayout.LayoutParams glyphParams = new LinearLayout.LayoutParams(dp(20), dp(20));
            glyphParams.leftMargin = dp(2);
            header.addView(arrow, glyphParams);
        }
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

    private FrameLayout captioned(FrameLayout cover, String name, String byline, float width,
                                   float height, int nameLines, float leading) {
        FrameLayout item = new FrameLayout(host);
        item.setClipChildren(false);
        item.setClipToPadding(false);
        item.setContentDescription(byline.isEmpty() ? name : name + ", " + byline);
        LayoutParams coverParams = new LayoutParams(dp(width), dp(height), Gravity.TOP | Gravity.LEFT);
        coverParams.leftMargin = dp(leading);
        item.addView(cover, coverParams);
        LinearLayout caption = column();
        caption.setPadding(0, 0, dp(8), 0);
        TextView title = text(name, 13, 16, WHITE, false);
        title.setMaxLines(nameLines);
        title.setEllipsize(TextUtils.TruncateAt.END);
        caption.addView(title, new LinearLayout.LayoutParams(-1, -2));
        if (!byline.isEmpty()) {
            TextView credits = text(byline, 13, 16, 0x99ffffff, false);
            credits.setSingleLine();
            credits.setEllipsize(TextUtils.TruncateAt.END);
            caption.addView(credits, new LinearLayout.LayoutParams(-1, -2));
        }
        LayoutParams captionParams = new LayoutParams(dp(width), -2, Gravity.TOP | Gravity.LEFT);
        captionParams.topMargin = dp(height + 8);
        captionParams.leftMargin = dp(leading);
        item.addView(caption, captionParams);
        return item;
    }

    private void addRank(FrameLayout card, int rank, float coverCenter, float scale, float lead) {
        if (rank > 10) return;
        ImageView figure = asset("topRank" + rank, ImageView.ScaleType.FIT_CENTER);
        LayoutParams numberParams = new LayoutParams(dp(152 * scale), dp(152 * scale));
        numberParams.leftMargin = dp(lead - 93 * scale);
        numberParams.topMargin = dp(coverCenter - 77 * scale);
        card.addView(figure, numberParams);
        card.setTranslationZ(dp(10 - rank));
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

    private void setBackdrop(FrameLayout target, Promo promo, float opacity) {
        View previous = target.getChildCount() == 0 ? null : target.getChildAt(target.getChildCount() - 1);
        FrameLayout layer = new FrameLayout(host);
        View art;
        if (Build.VERSION.SDK_INT >= 31) {
            art = coverBox(promo.item, promo.art, 0);
            art.setRenderEffect(RenderEffect.createBlurEffect(dp(60), dp(60), Shader.TileMode.CLAMP));
        } else {
            String key = promo.art.isEmpty() ? IosAssets.artworkKey(promo.item) : promo.art;
            Drawable source = IosAssets.image(host, key, dp(86));
            art = source == null ? coverBox(promo.item, promo.art, 0) : new SoftBackdrop(host, source);
        }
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
        target.addView(layer, new LayoutParams(-1, -1));
        if (previous != null) {
            for (int i = target.getChildCount() - 3; i >= 0; i--) target.removeViewAt(i);
            layer.setAlpha(0);
            layer.animate().alpha(1).setDuration(400).withEndAction(() -> target.removeView(previous)).start();
        }
    }

    private FrameLayout bookCover(Catalog.Item item, String art, int heightPx) {
        MaskFrame cover = (MaskFrame) coverBox(item, art, 0);
        float height = heightPx / getResources().getDisplayMetrics().density;
        float radius = bookRounding(height, false);
        float spine = bookRounding(height, true);
        float radiusPx = dp(radius);
        cover.setCorners(new float[] {0, 0, radiusPx, radiusPx, radiusPx, radiusPx, 0, 0});
        cover.setBorder(getResources().getDisplayMetrics().density * .67f, 0x29ffffff);
        View spineView = new View(host);
        spineView.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {0x42000000, 0x19000000, 0x00ffffff}));
        cover.addView(spineView, new LayoutParams(dp(spine), -1, Gravity.LEFT));
        return cover;
    }

    private static float bookRounding(float height, boolean spine) {
        float first = spine ? 12 : 8;
        float middle = spine ? 16 : 12;
        float last = spine ? 20 : 12;
        if (height <= 114) return first * height / 114;
        if (height <= 159) return first + (middle - first) * (height - 114) / 45;
        if (height <= 192) return middle + (last - middle) * (height - 159) / 33;
        return last * height / 192;
    }

    private FrameLayout coverBox(Catalog.Item item, String key, float radius) {
        MaskFrame result = new MaskFrame(host);
        result.setBackgroundColor(0xff191919);
        View image;
        if (!key.isEmpty()) {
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
        try (InputStream input = host.getAssets().open("ios_service_reference/" + key + ".png")) {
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
            stroke.setColor(color);
            invalidate();
        }

        private void updatePath() {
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
        button.setBackground(accent ? new SurfaceFill(true) : round(dp(24), 0x14ffffff, 0x35ffffff));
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

    private final class SurfaceFill extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean action;
        private Shader base;
        private Shader border;

        SurfaceFill(boolean action) {
            this.action = action;
        }

        @Override protected void onBoundsChange(android.graphics.Rect bounds) {
            super.onBoundsChange(bounds);
            float w = bounds.width(), h = bounds.height();
            if (w <= 0 || h <= 0) return;
            if (action) {
                base = linearAxis(w, h, .9588f, .3202f, -.2382f,
                        new int[] {palette(0xff291a54), palette(0xff5c28b1), palette(0xff9227d5),
                                palette(0xffe668e5), palette(0xfff4bbe5)},
                        new float[] {0, .3977f, .5852f, .8224f, 1});
                border = linearAxis(w, h, -1.0931f, .2017f, .9061f,
                        new int[] {0x1affffff, 0x59ffffff, 0}, new float[] {0, .4759f, 1});
            }
        }

        @Override public void draw(Canvas canvas) {
            float w = getBounds().width(), h = getBounds().height();
            if (w <= 0 || h <= 0) return;
            float radius = h * .5f;
            RectF rect = new RectF(0, 0, w, h);
            canvas.save();
            canvas.translate(getBounds().left, getBounds().top);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(base);
            paint.setColor(action ? WHITE : palette(0x805c28b1));
            canvas.drawRoundRect(rect, radius, radius, paint);

            Path outline = new Path();
            outline.addRoundRect(rect, radius, radius, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(outline);
            if (action) {
                canvas.translate(w * .2676f, 0);
                canvas.scale(w * .2723f, h * .1059f);
                paint.setShader(new RadialGradient(0, 0, 1,
                        new int[] {palette(0x5af4dad9), palette(0x50f678a4), palette(0x2af678a4), 0},
                        new float[] {0, .28f, .52f, 1}, Shader.TileMode.CLAMP));
            } else {
                canvas.translate(w * .5f, h);
                canvas.scale(w * .5f, h * .7375f);
                paint.setShader(new RadialGradient(0, 0, 1, palette(0x4df1afe0),
                        0, Shader.TileMode.CLAMP));
            }
            paint.setColor(WHITE);
            canvas.drawRect(-1, -1, 1, 1, paint);
            canvas.restore();

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth((action ? 1f : .67f) * getResources().getDisplayMetrics().density);
            paint.setShader(border);
            paint.setColor(action ? WHITE : 0x4dffffff);
            float inset = paint.getStrokeWidth() / 2;
            rect.inset(inset, inset);
            canvas.drawRoundRect(rect, radius - inset, radius - inset, paint);
            paint.setShader(null);
            canvas.restore();
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    private static LinearGradient linearAxis(float w, float h, float a, float b, float c,
                                              int[] colors, float[] stops) {
        float dx = a / w, dy = b / h;
        float length = dx * dx + dy * dy;
        float stepX = dx / length, stepY = dy / length;
        return new LinearGradient(-c * stepX, -c * stepY, (1 - c) * stepX, (1 - c) * stepY,
                colors, stops, Shader.TileMode.CLAMP);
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
    private static final class SoftBackdrop extends View {
        private final Drawable artwork;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF destination = new RectF();
        private Bitmap blurred;

        SoftBackdrop(Context context, Drawable artwork) {
            super(context);
            this.artwork = artwork;
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            if (width <= 0 || height <= 0) return;
            destination.set(0, 0, width, height);
            int rows = Math.max(1, Math.min(72, height));
            int columns = Math.max(1, Math.round(rows * (float) width / height));
            Bitmap sample = Bitmap.createBitmap(columns, rows, Bitmap.Config.ARGB_8888);
            int artW = Math.max(1, artwork.getIntrinsicWidth()), artH = Math.max(1, artwork.getIntrinsicHeight());
            float resize = Math.max(columns / (float) artW, rows / (float) artH);
            int contentW = Math.round(artW * resize), contentH = Math.round(artH * resize);
            int left = (columns - contentW) / 2, top = (rows - contentH) / 2;
            artwork.setBounds(left, top, left + contentW, top + contentH);
            artwork.draw(new Canvas(sample));
            int[] pixels = new int[columns * rows];
            int[] scratch = new int[pixels.length];
            sample.getPixels(pixels, 0, columns, 0, 0, columns, rows);
            for (int pass = 0; pass < 3; pass++) {
                soften(pixels, scratch, columns, rows, 5, true);
                soften(scratch, pixels, columns, rows, 5, false);
            }
            sample.setPixels(pixels, 0, columns, 0, 0, columns, rows);
            blurred = sample;
        }

        private static void soften(int[] from, int[] to, int w, int h, int radius, boolean horizontal) {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int r = 0, g = 0, b = 0;
                    for (int offset = -radius; offset <= radius; offset++) {
                        int cx = horizontal ? Math.max(0, Math.min(w - 1, x + offset)) : x;
                        int cy = horizontal ? y : Math.max(0, Math.min(h - 1, y + offset));
                        int pixel = from[cy * w + cx];
                        r += Color.red(pixel);
                        g += Color.green(pixel);
                        b += Color.blue(pixel);
                    }
                    int samples = radius * 2 + 1;
                    to[y * w + x] = Color.rgb(r / samples, g / samples, b / samples);
                }
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            if (blurred != null) canvas.drawBitmap(blurred, null, destination, paint);
        }
    }

    private static final class Station {
        final String id, title, agent, photo;
        final int fill, rim;

        Station(String id, String title, String agent, String photo, int fill, int rim) {
            this.id = id;
            this.title = title;
            this.agent = agent;
            this.photo = photo;
            this.fill = palette(fill);
            this.rim = palette(rim);
        }
    }

    private static final class PetalBlob extends View {
        private static final float[] LOCATIONS = {
                0, .111674f, .208059f, .2912f, .363141f, .425926f, .4816f, .532207f,
                .579793f, .6264f, .674074f, .724859f, .7808f, .843941f, .916326f, 1
        };
        private static final float[] OPACITIES = {
                1, .922548f, .849719f, .7808f, .715081f, .651852f, .5904f, .530015f,
                .469985f, .4096f, .348148f, .284919f, .2192f, .150281f, .0774519f, 0
        };
        private static final Map<String, android.graphics.Bitmap> RASTERS = new java.util.HashMap<>();
        private final android.graphics.Bitmap raster;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        PetalBlob(Context context, Station station) {
            super(context);
            raster = RASTERS.computeIfAbsent(station.id, ignored -> raster(station));
        }

        private static android.graphics.Bitmap raster(Station station) {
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
            int[] fill = new int[LOCATIONS.length];
            for (int i = 0; i < fill.length; i++) {
                float opacity = OPACITIES[i];
                fill[i] = Color.argb(Math.round(255 * opacity),
                        Math.round(Color.red(station.fill) * opacity),
                        Math.round(Color.green(station.fill) * opacity),
                        Math.round(Color.blue(station.fill) * opacity));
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
                    station.rim, station.rim & 0x00ffffff, Shader.TileMode.CLAMP));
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
        view.setOnTouchListener((target, motion) -> {
            switch (motion.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    target.animate().scaleX(down).scaleY(down).setDuration(100).start();
                    break;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_UP:
                    target.animate().scaleX(1).scaleY(1).setDuration(180).start();
                    break;
                default: break;
            }
            return false;
        });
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
