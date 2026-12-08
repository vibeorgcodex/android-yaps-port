package org.vibeorg.yaps;

import android.animation.ValueAnimator;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.os.Bundle;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

public final class HomeView extends FrameLayout {
    private static boolean promoIntroConsumed;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int TEXT = Color.WHITE;
    private static final int MUTED = 0x99ffffff;
    private static final int PANEL = 0xff202020;
    private static final int PANEL_ACTIVE = 0xff181818;
    private static final int ACCENT = Color.WHITE;
    private static final String PREFS = "yaps.home";
    private static final String RECENT_MODE = "recent_mode";

    private static final int HEADER_HEIGHT = 56;
    private final MainActivity host;
    private final CatalogShelves shelves;
    private final List<Catalog.Item> catalogItems;
    private final PromoReceipt receipt;
    private final ScrollView feedScroll;
    private final LinearLayout feed;
    private final SharedPreferences prefs;
    private final SharedPreferences presentation;
    private final String recentlyMode;
    private final int touchSlop;
    private final ArrayList<ArtworkSlot> pendingArt = new ArrayList<>();
    private final Rect artworkBounds = new Rect();
    private final ViewTreeObserver.OnGlobalLayoutListener artworkLayout = this::showVisibleArtwork;
    private final ViewTreeObserver.OnScrollChangedListener artworkScroll = this::showVisibleArtwork;
    private RecentStrip recentStrip;
    private MixSection mixSection;
    private float downX;
    private float downY;
    private double gestureOrigin;
    private double startRatio;
    private double lastRatio;
    private boolean pullEligible;
    private boolean pullActive;
    private boolean pullFrozen;
    private boolean consumeUntilUp;
    private boolean watchRecentVelocity;
    private boolean suppressRecentFling;
    private int pullPointer = MotionEvent.INVALID_POINTER_ID;
    private int verticalDirection;
    private float verticalExtreme;

    public static View create(MainActivity host, List<Catalog.Item> items,
                              List<Catalog.Item> recent) {
        return new HomeView(host, items, recent);
    }

    public static String recentMode(MainActivity host) {
        return preferences(host).getString(RECENT_MODE, "standard");
    }

    public static void setRecentMode(MainActivity host, String mode) {
        if (!Arrays.asList("standard", "experiment", "hidden").contains(mode)) {
            throw new IllegalArgumentException("Unknown recent mode");
        }
        preferences(host).edit().putString(RECENT_MODE, mode).apply();
    }

    private static SharedPreferences preferences(MainActivity host) {
        return host.sessionPreferences(PREFS);
    }

    private HomeView(MainActivity host, List<Catalog.Item> items, List<Catalog.Item> recent) {
        super(host);
        this.host = host;
        catalogItems = items;
        shelves = new CatalogShelves(host);
        receipt = new PromoReceipt(host);
        prefs = preferences(host);
        presentation = DeveloperMenuView.settings(host);
        recentlyMode = recentMode(host);
        touchSlop = ViewConfiguration.get(host).getScaledTouchSlop();
        setBackgroundColor(Color.BLACK);
        feedScroll = new ScrollView(host) {
            @Override public void fling(int velocityY) {
                if (!suppressRecentFling) super.fling(velocityY);
            }
        };
        feedScroll.setFillViewport(true);
        feedScroll.setVerticalScrollBarEnabled(false);
        addView(feedScroll, new LayoutParams(MATCH, MATCH));
        feedScroll.setClipChildren(false);
        feed = column();
        feed.setClipChildren(false);
        feed.setClipToPadding(false);
        feed.setPadding(0, host.dp(HEADER_HEIGHT), 0, host.chromeClearance() + host.dp(56));
        feedScroll.addView(feed, new ScrollView.LayoutParams(MATCH, WRAP));

        if (!recent.isEmpty() && !"hidden".equals(recentlyMode)) {
            recentStrip = new RecentStrip(recent, false);
            recentStrip.setTranslationZ(1f);
            LinearLayout.LayoutParams recentLayout = new LinearLayout.LayoutParams(MATCH, WRAP);
            recentLayout.topMargin = host.dp(presentation.getBoolean("headerGapEnabled", true)
                    ? presentation.getInt("headerGap", 8) : 16);
            recentLayout.bottomMargin = host.dp(presentation.getBoolean("heroGapEnabled", true)
                    ? presentation.getInt("heroGap", 24) : 16);
            feed.addView(recentStrip, recentLayout);
            if ("experiment".equals(recentlyMode)) recentStrip.setVisibility(GONE);
        }
        if (host.usesPersonalCatalog()) {
            PersonalStorefront storefront = host.personalStorefront();
            if (storefront.supplied) {
                if (!storefront.mix.isEmpty()) {
                    mixSection = new MixSection(storefront.mix);
                    feed.addView(mixSection, new LinearLayout.LayoutParams(MATCH, WRAP));
                }
            } else {
                addPersonalMix(host.discoveryRows(2), host.discoveryRows(3), host.audiobookRows(), host.discoveryRows(1));
            }
            for (PersonalStorefront.Section section : PersonalStorefront.Section.values()) {
                LinearLayout shelf = column();
                shelf.setTag("home-shelf:" + section.id);
                feed.addView(shelf, new LinearLayout.LayoutParams(MATCH, WRAP));
                drawPersonalShelf(shelf, section);
                if (section == PersonalStorefront.Section.CINEMA_TOP) {
                    for (Catalog.Shelf row : host.discoveryRows(2)) {
                        if (!PersonalPresentation.watchLater(row)) continue;
                        shelves.personal(feed, java.util.Collections.singletonList(new Catalog.Shelf(
                                "Вы хотели посмотреть", "", "", false, row.items)), 2);
                        break;
                    }
                }
            }
        } else if (host.isDemoMode()) {
            Catalog.Shelf films = host.discoveryShelf(2);
            Catalog.Shelf music = host.discoveryShelf(1);
            Catalog.Shelf books = host.discoveryShelf(3);
            List<Catalog.Item> mixed = new ArrayList<>();
            Set<String> included = new HashSet<>();
            List<Catalog.Item> albums = new ArrayList<>();
            for (Catalog.Item item : items) {
                if ("album".equals(item.type) && !IosAssets.artworkKey(item).isEmpty()
                        && HomeMusicCaption.artistFor(item, items) != null) albums.add(item);
            }
            // Albums belong to the public mix; the provider's ranked shelves retain their own membership and order.
            List<List<Catalog.Item>> groups = Arrays.asList(films.items, albums, books.items, music.items);
            int length = 0;
            for (List<Catalog.Item> group : groups) length = Math.max(length, group.size());
            for (int rank = 0; rank < length; rank++) {
                for (List<Catalog.Item> group : groups) {
                    if (rank < group.size()) {
                        Catalog.Item item = group.get(rank);
                        if (included.add(item.key())) mixed.add(item);
                    }
                }
            }
            if (!mixed.isEmpty()) {
                mixSection = new MixSection(mixed);
                feed.addView(mixSection, new LinearLayout.LayoutParams(MATCH, WRAP));
            }
            addDiscovery(host.personalFilms(), 2);
            addDiscovery(films, 2);
            addDiscovery(music, 1);
            addDiscovery(books, 3);
        } else {
            addRegularFeed(items);
        }
        if (mixSection != null) {
            int shelfIndex = feed.indexOfChild(mixSection) + 1;
            if (shelfIndex < feed.getChildCount()) {
                View heading = feed.getChildAt(shelfIndex);
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) heading.getLayoutParams();
                lp.topMargin += host.dp(32 - presentation.getInt("shelfLift", 32));
                heading.setLayoutParams(lp);
            }
        }
        addHeader("experiment".equals(recentlyMode) && recentStrip != null, recent);
    }

    private void drawPersonalShelf(LinearLayout shelf, PersonalStorefront.Section section) {
        List<Catalog.Item> cards = section == PersonalStorefront.Section.FAVORITES
                ? host.personalSaved() : host.personalStorefront().items(section);
        shelf.removeAllViews();
        Catalog.Shelf row = new Catalog.Shelf(section.title, "", "", section.ranked(), cards);
        shelves.personal(shelf, Collections.singletonList(row), section.service);
    }

    void updatePersonalFavorites() {
        LinearLayout shelf = feed.findViewWithTag("home-shelf:favorites");
        if (shelf != null) drawPersonalShelf(shelf, PersonalStorefront.Section.FAVORITES);
    }

    private void addPersonalMix(List<Catalog.Shelf> movies, List<Catalog.Shelf> books,
                                List<Catalog.Shelf> audio, List<Catalog.Shelf> music) {
        List<Catalog.Shelf> editions = new ArrayList<>(books);
        editions.addAll(audio);
        List<List<Catalog.Item>> groups = Arrays.asList(
                personalMixGroup(movies), personalMixGroup(editions), personalMixGroup(music));
        List<Catalog.Item> recommendations = new ArrayList<>();
        int ranks = Math.max(groups.get(0).size(), Math.max(groups.get(1).size(), groups.get(2).size()));
        for (int rank = 0; rank < ranks; rank++) {
            for (List<Catalog.Item> group : groups) {
                if (rank < group.size() && recommendations.size() < 30) recommendations.add(group.get(rank));
            }
        }
        if (!recommendations.isEmpty()) {
            mixSection = new MixSection(recommendations);
            feed.addView(mixSection, new LinearLayout.LayoutParams(MATCH, WRAP));
        }
    }

    private static List<Catalog.Item> personalMixGroup(List<Catalog.Shelf> shelves) {
        List<Catalog.Item> titles = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Catalog.Shelf shelf : shelves) {
            for (Catalog.Item item : shelf.items) {
                if (PersonalCatalog.path(item.image).isEmpty() || "station".equals(item.type)
                        || (item.isOtt() && !"ott-title".equals(item.type))
                        || ("track".equals(item.type) && PersonalCatalog.path(item.media).isEmpty())) continue;
                if (seen.add(item.key())) titles.add(item);
                if (titles.size() == 30) return titles;
            }
        }
        return titles;
    }

    private void addDiscovery(Catalog.Shelf shelf, int tab) {
        if (shelf.items.isEmpty()) return;
        shelves.media(feed, shelf.title, shelf.items, tab, shelf.ranked);
    }

    private void addRegularFeed(List<Catalog.Item> items) {
        if (!items.isEmpty()) {
            mixSection = new MixSection(items);
            feed.addView(mixSection, new LinearLayout.LayoutParams(MATCH, WRAP));
        }
        List<Catalog.Item> movies = sample(items, filter(items, "movie", "series"),
                "local-shelf-maid", "local-shelf-project", "local-shelf-drama");
        List<Catalog.Item> books = sample(items, filter(items, "book"),
                "local-shelf-dragons", "local-shelf-ninth", "local-shelf-atomic");
        List<Catalog.Item> artists = sample(items, filter(items, "artist"),
                "local-shelf-fortuna", "local-shelf-prince", "local-shelf-lutik");
        List<Catalog.Item> tracks = filter(items, "track");
        addDiscovery(host.personalFilms(), 2);
        shelves.media(feed, "Кино для вас", movies, 2, false);
        shelves.media(feed, "Музыка для вас", artists, 1, false);
        shelves.media(feed, "Книги для вас", books, 3, false);
        shelves.media(feed, "Топ кино за месяц", host.cinemaFeed().top, 2, true);
        shelves.tracks(feed, "Популярная музыка", tracks);
        shelves.media(feed, "Топ книг за месяц", host.topBooks(), 3, true);
    }

    private List<Catalog.Item> sample(List<Catalog.Item> all, List<Catalog.Item> fallback, String... ids) {
        List<Catalog.Item> selected = new ArrayList<>();
        for (String id : ids) {
            for (Catalog.Item item : all) {
                if (id.equals(item.id)) {
                    selected.add(item);
                    break;
                }
            }
        }
        return selected.isEmpty() ? fallback : selected;
    }

    @Override
    protected void onMeasure(int width, int height) {
        int paddingBottom = host.chromeClearance() + host.dp(56);
        if (feed.getPaddingBottom() != paddingBottom) {
            feed.setPadding(0, host.dp(HEADER_HEIGHT), 0, paddingBottom);
        }
        super.onMeasure(width, height);
    }

    private void addHeader(boolean experimental, List<Catalog.Item> recent) {
        ChromeFade.homeHeader(this, feedScroll, host.dp(HEADER_HEIGHT));

        FrameLayout toolbar = new FrameLayout(host);
        toolbar.setClipChildren(false);
        ImageView logo = asset("logoYandexPlus", ImageView.ScaleType.FIT_CENTER);
        logo.setContentDescription("Яндекс Плюс");
        int logoWidth = host.dp(161.52f);
        int logoSlotWidth = experimental ? host.dp(84) : logoWidth;
        FrameLayout logoSlot = new FrameLayout(host);
        logoSlot.addView(logo, new LayoutParams(logoWidth, host.dp(24), Gravity.RIGHT | Gravity.CENTER_VERTICAL));
        LayoutParams logoLayout = new LayoutParams(logoSlotWidth, host.dp(24),
                Gravity.LEFT | Gravity.CENTER_VERTICAL);
        logoLayout.leftMargin = host.dp(16);
        toolbar.addView(logoSlot, logoLayout);

        if (experimental && recentStrip != null) {
            FrameLayout teaser = new FrameLayout(host);
            teaser.setContentDescription("Развернуть Recently");
            teaser.setFocusable(true);
            int nextX = 0;
            for (int index = 0; index < Math.min(recent.size(), 3); index++) {
                Catalog.Item item = recent.get(index);
                View picture = recentStrip.recentArt(item);
                int pictureHeight = host.dp(movie(item) ? 27.692f : 33.23f);
                int pictureWidth = host.dp(recentWidth(item)) * pictureHeight / host.dp(80);
                LayoutParams pictureLayout = new LayoutParams(pictureWidth, pictureHeight,
                        Gravity.LEFT | Gravity.CENTER_VERTICAL);
                pictureLayout.leftMargin = nextX;
                picture.setRotation(index % 2 == 0 ? -5 : 5);
                teaser.addView(picture, pictureLayout);
                suppressChildAccessibility(picture);
                nextX += pictureWidth - host.dp(4);
            }
            LayoutParams teaserLayout = new LayoutParams(host.dp(100), host.dp(44),
                    Gravity.LEFT | Gravity.CENTER_VERTICAL);
            teaserLayout.leftMargin = logoSlotWidth + host.dp(24);
            toolbar.addView(teaser, teaserLayout);
            teaser.setOnClickListener(view -> {
                boolean expand = recentStrip.getVisibility() != VISIBLE;
                recentStrip.setVisibility(expand ? VISIBLE : GONE);
                recentStrip.setExpanded(expand);
                teaser.setContentDescription(expand ? "Свернуть Recently" : "Развернуть Recently");
                for (int index = 0; index < teaser.getChildCount(); index++) {
                    teaser.getChildAt(index).setAlpha(expand ? 0 : 1);
                }
            });
        }

        View lumen = new HomeLumenView(host);
        if (!host.isDemoMode() && presentation.getBoolean("lumenInSearch", false)) lumen.setVisibility(GONE);
        lumen.setId(R.id.home_lumen);
        lumen.setContentDescription("Люмен, меню разработчика");
        lumen.setFocusable(true);
        lumen.setOnClickListener(view -> host.showDeveloperMenu());
        LayoutParams lumenLayout = new LayoutParams(host.dp(72), host.dp(72),
                Gravity.END | Gravity.CENTER_VERTICAL);
        lumenLayout.rightMargin = host.dp(64);
        toolbar.addView(lumen, lumenLayout);

        FrameLayout profile = new IosShelfUi(host).profileButton(host::showHomeProfile);
        LayoutParams profileLayout = new LayoutParams(host.dp(48), host.dp(48),
                Gravity.END | Gravity.CENTER_VERTICAL);
        profileLayout.rightMargin = host.dp(16);
        toolbar.addView(profile, profileLayout);
        addView(toolbar, new LayoutParams(MATCH, host.dp(HEADER_HEIGHT), Gravity.TOP));

    }

    private ImageView asset(String key, ImageView.ScaleType scale) {
        ImageView image = new ImageView(host);
        image.setScaleType(scale);
        IosAssets.apply(image, key);
        return image;
    }

    private boolean savesPromo() {
        return host.isDemoMode() ? DeveloperMenuView.plusReactions(host)
                : presentation.getBoolean("promoSaveV2Enabled", true);
    }

    public void restorePositionFrom(HomeView previous) {
        if (!recentlyMode.equals(previous.recentlyMode)) return;
        if (mixSection != null && previous.mixSection != null) {
            Catalog.Item prior = previous.mixSection.current();
            if (prior != null) {
                for (int i = 0; i < mixSection.deck.size(); i++) {
                    if (prior.key().equals(mixSection.deck.get(i).key())) {
                        mixSection.index = i;
                        mixSection.intro = previous.mixSection.intro;
                        break;
                    }
                }
            }
        }
        int offsetY = previous.feedScroll.getScrollY();
        int offsetX = 0;
        if (previous.recentStrip != null && recentStrip != null) {
            recentStrip.setVisibility(previous.recentStrip.getVisibility());
            recentStrip.expanded = previous.recentStrip.expanded;
            recentStrip.applyScale();
            offsetX = previous.recentStrip.scroll.getScrollX();
        }
        int recentOffset = offsetX;
        getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                getViewTreeObserver().removeOnPreDrawListener(this);
                feedScroll.scrollTo(0, offsetY);
                if (recentStrip != null) recentStrip.scroll.scrollTo(recentOffset, 0);
                return true;
            }
        });
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        ViewTreeObserver observer = getViewTreeObserver();
        observer.addOnGlobalLayoutListener(artworkLayout);
        observer.addOnScrollChangedListener(artworkScroll);
    }

    @Override
    protected void onDetachedFromWindow() {
        ViewTreeObserver observer = getViewTreeObserver();
        observer.removeOnGlobalLayoutListener(artworkLayout);
        observer.removeOnScrollChangedListener(artworkScroll);
        receipt.close();
        super.onDetachedFromWindow();
    }

    private void showVisibleArtwork() {
        updateStationMotion();
        Iterator<ArtworkSlot> tiles = pendingArt.iterator();
        while (tiles.hasNext()) {
            ArtworkSlot tile = tiles.next();
            if (tile.getGlobalVisibleRect(artworkBounds)) {
                tiles.remove();
                tile.setBackgroundColor(Color.TRANSPARENT);
                tile.addView(host.art(tile.item, tile.radius), new FrameLayout.LayoutParams(MATCH, MATCH));
            }
        }
    }

    void updateStationMotion() {
        if (mixSection != null) mixSection.pager.updateStationMotion();
    }

    private View artTile(Catalog.Item item, float radius) {
        if (item.image.isEmpty() && IosAssets.artworkKey(item).isEmpty()) return host.art(item, radius);
        ArtworkSlot tile = new ArtworkSlot(item, radius);
        pendingArt.add(tile);
        return tile;
    }

    private final class ArtworkSlot extends FrameLayout {
        final Catalog.Item item;
        final float radius;

        ArtworkSlot(Catalog.Item item, float radius) {
            super(host);
            this.item = item;
            this.radius = radius;
            setBackground(rounded(PANEL, radius));
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (recentStrip == null) return super.dispatchTouchEvent(event);
        float density = getResources().getDisplayMetrics().density;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            endRecentPull();
            consumeUntilUp = false;
            suppressRecentFling = false;
            pullPointer = event.getPointerId(0);
            downX = event.getX();
            downY = event.getY();
            verticalExtreme = downY;
            verticalDirection = 0;
            gestureOrigin = feedScroll.getScrollY() / density;
            pullEligible = recentStrip.getVisibility() == VISIBLE && (gestureOrigin < HomePolicy.PULL_START_LIMIT
                    || recentStrip.pullRatio > 0 && gestureOrigin < recentStrip.getHeight() / density);
            watchRecentVelocity = pullEligible;
            if (pullEligible && recentStrip.pullAnimator != null && recentStrip.pullAnimator.isRunning()) {
                recentStrip.beginPull();
                pullFrozen = true;
            }
            startRatio = Math.max(0, Math.min(1, recentStrip.pullRatio));
            lastRatio = startRatio;
        } else if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            // A second finger ends the pull. Android retains its own pointer tracking if it owns the stream.
            consumeUntilUp |= pullActive;
            suppressRecentFling |= watchRecentVelocity;
            endRecentPull();
        } else if (action == MotionEvent.ACTION_MOVE && !consumeUntilUp && pullPointer != MotionEvent.INVALID_POINTER_ID) {
            int finger = event.findPointerIndex(pullPointer);
            if (finger >= 0) {
                float y = event.getY(finger);
                float dx = Math.abs(event.getX(finger) - downX), dy = y - downY;
                if (watchRecentVelocity) trackRecentReversal(y);
                if (!pullActive && dx > touchSlop && dx > Math.abs(dy) * 1.3f) pullEligible = false;
                if (pullEligible && (pullActive || Math.abs(dy) > touchSlop && Math.abs(dy) > dx * 1.3f)) {
                    double travel = dy / density;
                    double ratio = HomePolicy.pullRatio(gestureOrigin, travel, startRatio);
                    if (!pullActive && (ratio > 0 || startRatio > 0)) {
                        MotionEvent cancel = MotionEvent.obtain(event);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(cancel);
                        cancel.recycle();
                        getParent().requestDisallowInterceptTouchEvent(true);
                        recentStrip.beginPull();
                        pullActive = true;
                    }
                    if (pullActive) {
                        recentStrip.updatePull(ratio, HomePolicy.recentlyExpand(recentStrip.expanded, lastRatio, ratio));
                        int target = Math.round((float) HomePolicy.recentScrollOffset(gestureOrigin, travel, startRatio) * density);
                        feedScroll.scrollTo(0, target);
                        lastRatio = ratio;
                    }
                }
            }
        }
        // The native ScrollView must not see a release from an already cancelled drag.
        boolean handled = consumeUntilUp || pullActive || super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            endRecentPull();
            consumeUntilUp = false;
        }
        return handled;
    }

    private void trackRecentReversal(float y) {
        float distance = y - verticalExtreme;
        if (verticalDirection != 0 && distance * verticalDirection > 0) {
            verticalExtreme = y;
        } else if (Math.abs(distance) > touchSlop) {
            int direction = distance > 0 ? 1 : -1;
            if (verticalDirection != 0 && verticalDirection != direction) suppressRecentFling = true;
            verticalDirection = direction;
            verticalExtreme = y;
        }
    }

    private void endRecentPull() {
        if (pullActive || pullFrozen) recentStrip.finishPull();
        if (pullActive && getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        pullEligible = pullActive = pullFrozen = watchRecentVelocity = false;
        pullPointer = MotionEvent.INVALID_POINTER_ID;
    }

    private final class RecentStrip extends LinearLayout {
        private final HorizontalScrollView scroll;
        private final double[] widths;
        private final List<View> art = new ArrayList<>();
        private final List<TextView> captions = new ArrayList<>();
        private final List<LinearLayout> cards = new ArrayList<>();
        private boolean expanded;
        private double pullRatio;
        private double expansion;
        private double anchorOffset;
        private double anchorScale = HomePolicy.COLLAPSED_SCALE;
        private double displayedScale = HomePolicy.COLLAPSED_SCALE;
        private double targetOffset;
        private ValueAnimator pullAnimator;
        private ValueAnimator expansionAnimator;
        private ViewTreeObserver.OnPreDrawListener pendingAnchor;

        RecentStrip(List<Catalog.Item> items, boolean expand) {
            super(host);
            setOrientation(VERTICAL);
            scroll = horizontal();
            scroll.setId(R.id.recent_row);
            scroll.setContentDescription("Быстрый доступ");
            scroll.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            scroll.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View view, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(view, info);
                    info.addAction(expanded ? AccessibilityNodeInfo.AccessibilityAction.ACTION_COLLAPSE
                            : AccessibilityNodeInfo.AccessibilityAction.ACTION_EXPAND);
                }

                @Override public boolean performAccessibilityAction(View view, int actionId, Bundle args) {
                    if (actionId == AccessibilityNodeInfo.ACTION_EXPAND) {
                        setExpanded(true);
                        return true;
                    }
                    if (actionId == AccessibilityNodeInfo.ACTION_COLLAPSE) {
                        setExpanded(false);
                        return true;
                    }
                    return super.performAccessibilityAction(view, actionId, args);
                }
            });
            LinearLayout strip = row();
            strip.setPadding(host.dp((float) HomePolicy.RECENT_LEADING), 0,
                    host.dp((float) HomePolicy.RECENT_TRAILING), 0);
            int count = Math.min(items.size(), 16);
            widths = new double[count];
            for (int index = 0; index < count; index++) {
                Catalog.Item item = items.get(index);
                widths[index] = recentWidth(item) * getResources().getDisplayMetrics().density;
                LinearLayout card = column();
                View cover = recentArt(item);
                if (index == 0) cover.setId(R.id.recent_first_art);
                card.addView(cover);
                TextView name = label(item.title, 13, TEXT, false);
                name.setMaxLines(2);
                name.setEllipsize(TextUtils.TruncateAt.END);
                name.setLineSpacing(0, 1);
                name.setPadding(0, host.dp(4), 0, 0);
                card.addView(name, new LinearLayout.LayoutParams(MATCH, host.dp(36)));
                card.setContentDescription(item.title);
                card.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
                suppressChildAccessibility(cover, name);
                card.setFocusable(true);
                card.setOnClickListener(view -> host.openRecent(item));
                card.setForeground(ripple());
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WRAP);
                if (index + 1 < count) lp.setMarginEnd(host.dp((float) HomePolicy.RECENT_GAP));
                strip.addView(card, lp);
                art.add(cover);
                captions.add(name);
                cards.add(card);
            }
            scroll.addView(strip, new FrameLayout.LayoutParams(WRAP, WRAP));
            addView(scroll, new LinearLayout.LayoutParams(MATCH, WRAP));
            expanded = expand;
            applyScale();
        }

        void beginPull() {
            if (pullAnimator != null) pullAnimator.cancel();
            anchorOffset = scroll.getScrollX();
            anchorScale = displayedScale;
        }

        void updatePull(double ratio, boolean targetExpanded) {
            pullRatio = ratio;
            if (targetExpanded != expanded) {
                expanded = targetExpanded;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (expansionAnimator != null) expansionAnimator.cancel();
                expansionAnimator = animate(expansion, expanded ? 1 : 0, expanded ? 350 : 250,
                        value -> expansion = value);
            }
            renderProgress(true);
        }

        void finishPull() {
            if (pullAnimator != null) pullAnimator.cancel();
            pullAnimator = animate(pullRatio, expanded ? 1 : 0, expanded ? 280 : 220,
                    value -> pullRatio = value);
        }

        void setExpanded(boolean value) {
            if (expanded == value) return;
            beginPull();
            updatePull(pullRatio, value);
            finishPull();
        }

        private ValueAnimator animate(double start, double end, int duration, java.util.function.DoubleConsumer frame) {
            if (!ValueAnimator.areAnimatorsEnabled() || Math.abs(start - end) < .00001) {
                frame.accept(end);
                renderProgress(true);
                return null;
            }
            ValueAnimator animator = ValueAnimator.ofFloat((float) start, (float) end);
            animator.setDuration(duration);
            animator.setInterpolator(t -> (float) HomePolicy.recentSpring(t));
            animator.addUpdateListener(time -> {
                frame.accept(((Float) time.getAnimatedValue()).doubleValue());
                renderProgress(true);
            });
            animator.start();
            return animator;
        }

        private View recentArt(Catalog.Item item) {
            return new RecentCard(item);
        }

        private void applyScale() {
            pullRatio = expanded ? 1 : 0;
            expansion = pullRatio;
            renderProgress(false);
        }

        private void renderProgress(boolean rememberCenter) {
            double visual = HomePolicy.recentVisualProgress(pullRatio, expansion);
            double scale = HomePolicy.COLLAPSED_SCALE +
                    (HomePolicy.EXPANDED_SCALE - HomePolicy.COLLAPSED_SCALE) * visual;
            int height = host.dp((float) (80 * scale));
            float captionOpacity = (float) HomePolicy.recentCaptionOpacity(visual);
            int rowHeight = host.dp((float) (68 + 80 * HomePolicy.recentReservationProgress(pullRatio)));
            ViewGroup.LayoutParams row = scroll.getLayoutParams();
            if (row.height != rowHeight) {
                row.height = rowHeight;
                scroll.setLayoutParams(row);
            }

            for (int index = 0; index < cards.size(); index++) {
                LinearLayout card = cards.get(index);
                ViewGroup.LayoutParams lp = card.getLayoutParams();
                int width = (int) Math.round(widths[index] * scale);
                if (lp.width != width) {
                    lp.width = width;
                    card.setLayoutParams(lp);
                }
                View cover = art.get(index);
                ViewGroup.LayoutParams media = cover.getLayoutParams();
                if (media.height != height) {
                    media.width = MATCH;
                    media.height = height;
                    cover.setLayoutParams(media);
                }
                if (cover instanceof RecentCard) ((RecentCard) cover).setVisualProgress(visual, captionOpacity);
                TextView caption = captions.get(index);
                caption.setVisibility(captionOpacity > 0 ? VISIBLE : GONE);
                caption.setAlpha(captionOpacity);
            }
            if (rememberCenter && Math.abs(scale - displayedScale) > .00001) {
                keepCenter(scale);
            }
            displayedScale = scale;
        }

        private void keepCenter(double scale) {
            if (!scroll.isAttachedToWindow()) return;
            targetOffset = HomePolicy.centerOffset(anchorOffset, scroll.getWidth(),
                    widths, anchorScale, scale, host.dp((float) HomePolicy.RECENT_GAP),
                    host.dp((float) HomePolicy.RECENT_LEADING), host.dp((float) HomePolicy.RECENT_TRAILING));
            if (pendingAnchor != null) return;
            pendingAnchor = () -> {
                scroll.getViewTreeObserver().removeOnPreDrawListener(pendingAnchor);
                pendingAnchor = null;
                scroll.scrollTo((int) Math.round(targetOffset), 0);
                return true;
            };
            scroll.getViewTreeObserver().addOnPreDrawListener(pendingAnchor);
        }

        @Override
        protected void onDetachedFromWindow() {
            if (pullAnimator != null) pullAnimator.cancel();
            if (expansionAnimator != null) expansionAnimator.cancel();
            if (pendingAnchor != null) {
                scroll.getViewTreeObserver().removeOnPreDrawListener(pendingAnchor);
                pendingAnchor = null;
            }
            super.onDetachedFromWindow();
        }
    }

    private final class RecentCard extends FrameLayout {
        private final Catalog.Item item;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float captionOpacity;
        private int lastRadius = -1;

        RecentCard(Catalog.Item item) {
            super(host);
            this.item = item;
            Drawable source = null;
            if (!host.usesPersonalCatalog()) {
                String still = "yura".equals(item.id) ? "mockVideoStill"
                        : "fallen-angels".equals(item.id) ? "mockFallenAngelsStill" : "recentStill" + item.id.replace("kp-", "");
                source = HomeFixture.recentArtwork(host, item);
                if (source == null && movie(item)) source = IosAssets.image(host, still, host.dp(168));
                if (source == null && "station".equals(item.type))
                    source = IosAssets.image(host, IosAssets.artworkKey(item), host.dp(112));
            }
            View image;
            if (source == null) image = artTile(item, 0);
            else {
                ImageView local = new ImageView(host);
                local.setImageDrawable(source);
                local.setScaleType("station".equals(item.type) ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
                image = local;
            }
            boolean book = "book".equals(item.type);
            addView(book ? new BookFigure(host, image) : image, new LayoutParams(MATCH, MATCH));
            setWillNotDraw(false);
            setClipToOutline(true);
            setVisualProgress(0, 0);
        }

        void setVisualProgress(double progress, float opacity) {
            captionOpacity = opacity;
            boolean station = "station".equals(item.type);
            boolean round = "artist".equals(item.type);
            int radius = host.dp(round ? 64 : 6 + 6 * (float) progress);
            if (lastRadius != radius) {
                GradientDrawable shape = new GradientDrawable();
                boolean book = "book".equals(item.type);
                shape.setColor(station || book ? Color.TRANSPARENT : PANEL);
                shape.setCornerRadius(radius);
                setBackground(shape);
                setClipToOutline(!station && !book);
                lastRadius = radius;
            }
            if (movie(item)) invalidate();
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            if (movie(item)) {
                float start = host.dp(4);
                float width = Math.max(0, getWidth() - 2 * start);
                float bottom = getHeight() - start;
                float top = bottom - host.dp(3);
                float radius = host.dp(2);
                paint.setColor(0x1affffff);
                canvas.drawRoundRect(start, top, start + width, bottom, radius, radius, paint);
                if (item.duration > 0 && item.position > 0) {
                    paint.setColor(0xffd88dfc);
                    float played = width * Math.min(1f, item.position / (float) item.duration);
                    canvas.drawRoundRect(start, top, start + played, bottom, radius, radius, paint);
                }
                if (captionOpacity > 0 && item.duration > 0) {
                    int minutes = (Math.max(0, item.duration - item.position) + 59) / 60;
                    String remaining = minutes >= 60 ? minutes / 60 + " ч " + minutes % 60 + " мин"
                            : minutes + " мин";
                    paint.setTextAlign(Paint.Align.RIGHT);
                    paint.setColor((Math.round(204 * captionOpacity) << 24) | 0xffffff);
                    paint.setTextSize(host.dp(11));
                    paint.setTypeface(IosAssets.text(host, true));
                    paint.setShadowLayer(host.dp(3), 0, 0, 0xb3000000);
                    canvas.drawText(remaining, getWidth() - host.dp(8), top - host.dp(4), paint);
                    paint.clearShadowLayer();
                }
            }
        }
    }

    private boolean movie(Catalog.Item item) {
        return item.isCinema();
    }

    private Catalog.Item saveTarget(Catalog.Item item) {
        if (!artistWave(item)) return item;
        String id = item.id.substring("artist-wave-".length());
        return new Catalog.Item("dz-" + id, "artist", item.title, "", "", "", "",
                "https://www.deezer.com/artist/" + id);
    }

    private int recentWidth(Catalog.Item item) {
        switch (item.type) {
            case "ott-title": case "ott-channel": case "ott-collection": case "ott-showcase":
            case "series":
            case "movie":
                return 120;
            case "book":
                return 54;
            default:
                return 80;
        }
    }

    private final class MixSection extends FrameLayout {
        private final ArrayList<Catalog.Item> candidates;
        private final ArrayList<Catalog.Item> deck = new ArrayList<>();
        private final MixPager pager;
        private boolean removing;
        private int index;
        private boolean intro;

        MixSection(List<Catalog.Item> items) {
            super(host);
            if (host.getIntent().getBooleanExtra("qa_promo_intro", false) || presentation.getBoolean("replayIntro", false)) {
                promoIntroConsumed = false;
                presentation.edit().remove("replayIntro").apply();
                host.getIntent().removeExtra("qa_promo_intro");
            }
            setClipChildren(false);
            candidates = host.usesPersonalCatalog() || host.isDemoMode() ? new ArrayList<>(items) : mixItems(items);
            restoreDeck();

            pager = new MixPager(this);
            addView(pager, new LayoutParams(MATCH, WRAP));
        }

        private void restoreDeck() {
            if (host.referenceState()) {
                deck.addAll(candidates);
                index = HomePolicy.firstPromo(kindsInDeck(), 0);
                if (index == -1 && !deck.isEmpty()) index = 0;
                return;
            }
            Set<String> dismissed = prefs.getStringSet("dismissed", Collections.emptySet());
            for (Catalog.Item item : candidates) {
                if (!dismissed.contains(item.key())) deck.add(item);
            }
            String cursor = prefs.getString("cursor", "");
            for (int candidate = 0; candidate < deck.size(); candidate++) {
                if (deck.get(candidate).key().equals(cursor)) {
                    index = candidate;
                    return;
                }
            }
            index = host.isPersonalMode() && host.personalStorefront().supplied
                    ? 0 : HomePolicy.firstPromo(kindsInDeck(), 0);
            if (index == -1 && !deck.isEmpty()) index = 0;
        }

        private List<String> kindsInDeck() {
            List<String> kinds = new ArrayList<>();
            for (Catalog.Item item : deck) kinds.add(item.type);
            return kinds;
        }

        private void interact() {
            promoIntroConsumed = true;
            if (!intro) return;
            intro = false;
            HomeReactionButton button = pager.detail.findViewById(R.id.promo_save_reaction);
            if (button != null) button.collapse();
            View badge = pager.detail.findViewById(R.id.promo_album_badge);
            if (badge != null) {
                badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                badge.animate().alpha(1f).setStartDelay(HomeReactionButton.collapseDuration(host)).setDuration(200).start();
            }
        }

        private void dismissCurrent() {
            Catalog.Item item = current();
            if (removing || item == null || !pager.isIdle()) return;
            interact();
            removing = true;
            Set<String> dismissed = new HashSet<>(prefs.getStringSet("dismissed", Collections.emptySet()));
            dismissed.add(item.key());
            prefs.edit().putStringSet("dismissed", dismissed).apply();
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            receipt.show(PromoFeedbackCopy.disliked());
            pager.fadeDismissed(() -> {
                deck.remove(index);
                index = deck.isEmpty() ? 0 : Math.floorMod(index, deck.size());
                removing = false;
                changed(1);
                if (deck.isEmpty()) pager.requestLayout();
            });
        }

        private void resetDismissals() {
            prefs.edit().remove("dismissed").remove("cursor").apply();
            deck.clear();
            restoreDeck();
            changed(0);
            pager.requestLayout();
        }

        private void like(View view) {
            Catalog.Item item = current();
            HomeReactionButton control = (HomeReactionButton) view;
            if (removing || item == null || control.isSelected() || !pager.isIdle()) return;
            boolean expanded = intro;
            interact();
            control.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            boolean saves = savesPromo();
            boolean purple = presentation.getBoolean("promoPurpleFeedbackEnabled", false);
            control.setBackground(rounded(purple ? 0xff783df3 : Color.WHITE, 20));
            String filled = purple && !(host.isDemoMode() && saves) ? HomePolicy.selectedReactionIcon(item.type, saves) : null;
            control.select(filled, purple ? TEXT : Color.BLACK);
            if (saves && !host.isSaved(saveTarget(item))) host.toggleSaved(saveTarget(item));
            prefs.edit().putBoolean("like:" + item.key(), true).apply();
            ViewGroup controls = (ViewGroup) control.getParent();
            for (int i = 0; i < controls.getChildCount(); i++) controls.getChildAt(i).setEnabled(false);
            receipt.show(saves ? PromoFeedbackCopy.saved() : PromoFeedbackCopy.liked());
            controls.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            controls.animate().withLayer().alpha(0f).setStartDelay(expanded ? 800 : 0)
                    .setDuration(expanded ? 300 : PromoFeedbackCopy.FADE_MS)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> {
                        if (controls.getParent() == pager.detail) pager.detail.removeView(controls);
                    }).start();
        }

        Catalog.Item current() {
            return at(0);
        }

        Catalog.Item at(int relative) {
            if (deck.isEmpty()) return null;
            return deck.get(Math.floorMod(index + relative, deck.size()));
        }

        void move(int direction) {
            if (removing || deck.size() < 2) return;
            interact();
            index = Math.floorMod(index + direction, deck.size());
            changed(direction);
            pager.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED);
        }

        private void changed(int shift) {
            Catalog.Item item = current();
            if (item != null) prefs.edit().putString("cursor", item.key()).apply();
            pager.rebuild(shift, false);
        }

        int size() {
            return deck.size();
        }
    }

    private final class MixPager extends FrameLayout {
        private final MixSection area;
        private final ArrayList<PromoSlot> visibleCards = new ArrayList<>();
        private final java.util.Map<Catalog.Item, double[]> projectedWidths = new java.util.HashMap<>();
        private final FrameLayout detail;
        private final BackdropSource artLayers;
        private View reset;
        private Runnable pendingDismissal;
        private final boolean upright = presentation.getBoolean("upright", true);
        private final boolean depth = presentation.getBoolean("promoDepthEnabled", true);
        private final float sideAngle = presentation.getInt("angle", 5);
        private final float sideOffset = presentation.getBoolean("legacySideOffsetEnabled", true)
                ? presentation.getInt("legacySideOffset", 32) : 0;
        private float startX;
        private float startY;
        private float drag;
        private boolean dragging;
        private boolean haptic;
        private ValueAnimator settle;
        private int measuredViewport;
        private float viewportDp;
        private float scale;
        private int centerY;
        private int stageHeight;
        private float step;
        private View movingArt;
        private long motionStart;
        private final Rect motionBounds = new Rect();
        private final Runnable advanceStation = this::advanceStation;

        MixPager(MixSection area) {
            super(host);
            this.area = area;
            setId(R.id.promo_pager);
            setClipChildren(false);
            setClipToPadding(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            artLayers = new BackdropSource(host);
            artLayers.setClipChildren(false);
            addView(artLayers, new LayoutParams(MATCH, MATCH));
            detail = new FrameLayout(host);
            detail.setClipChildren(false);
            detail.setClipToPadding(false);
            detail.setTranslationZ(host.dp(24));
            addView(detail, new LayoutParams(MATCH, MATCH));
            setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View view, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(view, info);
                    if (area.size() > 1) {
                        info.setScrollable(true);
                        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
                        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
                    }
                }

                @Override public boolean performAccessibilityAction(View view, int action, Bundle args) {
                    if (area.size() > 1 && action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
                        advance(1);
                        return true;
                    }
                    if (area.size() > 1 && action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                        advance(-1);
                        return true;
                    }
                    return super.performAccessibilityAction(view, action, args);
                }
            });
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int width = MeasureSpec.getSize(widthMeasureSpec);
            if (width != measuredViewport) {
                measuredViewport = width;
                viewportDp = width / getResources().getDisplayMetrics().density;
                scale = (float) HomePolicy.viewportScale(viewportDp);
                step = host.dp(Math.round(180 * scale));
                float album = DeveloperMenuView.mediaWidth(host, "album", viewportDp);
                float artist = DeveloperMenuView.mediaWidth(host, "artist", viewportDp);
                double tallest = HomePolicy.tallestMedia(DeveloperMenuView.mediaWidth(host, "movie", viewportDp),
                        DeveloperMenuView.mediaWidth(host, "book", viewportDp), album, artist);
                double center = HomePolicy.carouselCenterY(viewportDp, tallest);
                centerY = host.dp((float) center);
                stageHeight = host.dp((float) HomePolicy.carouselHeight(center, tallest, album, artist));
                projectedWidths.clear();
                rebuild(0, true);
            }
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(
                    area.size() == 0 ? host.dp(56) : stageHeight, MeasureSpec.EXACTLY));
        }

        boolean isIdle() { return !dragging && settle == null; }

        void rebuild(int shift, boolean resized) {
            if (measuredViewport == 0) return;
            cancelSettle();
            ArrayList<PromoSlot> previous = new ArrayList<>(visibleCards);
            visibleCards.clear();
            drag = 0;
            if (reset != null) {
                removeView(reset);
                reset = null;
            }
            if (area.current() == null) {
                stopStationMotion();
                artLayers.removeAllViews();
                detail.removeAllViews();
                reset = action("Показать рекомендации снова", true);
                reset.setTranslationZ(host.dp(25));
                addView(reset, new LayoutParams(WRAP, WRAP, Gravity.CENTER));
                reset.setOnClickListener(view -> area.resetDismissals());
                return;
            }

            int neighbours = area.size() < 2 ? 0 : viewportDp >= 920 ? 3 : viewportDp >= 540 ? 2 : 1;
            // An additional offscreen slot covers each edge during the swipe.
            int radius = neighbours == 0 ? 0 : neighbours + 1;
            // Reserve the exact positions first. Short decks can repeat the same item at both edges.
            for (int offset = -radius; offset <= radius; offset++) {
                PromoSlot slot = resized ? null : takeSlot(previous, area.at(offset), offset + shift, true);
                visibleCards.add(slot);
            }
            for (int offset = -radius; offset <= radius; offset++) {
                int index = offset + radius;
                PromoSlot slot = visibleCards.get(index);
                if (slot == null && !resized) slot = takeSlot(previous, area.at(offset), offset + shift, false);
                if (slot == null) {
                    slot = new PromoSlot(area.at(offset), offset);
                    addPage(slot);
                }
                slot.offset = offset;
                slot.preparePositions();
                updatePageFocus(slot);
                if (Math.abs(offset) <= 1 && slot.glow == null) addGlow(slot);
                else if (Math.abs(offset) > 1 && slot.glow != null) {
                    artLayers.removeView(slot.glow);
                    slot.glow = null;
                }
                visibleCards.set(index, slot);
            }
            for (PromoSlot slot : previous) {
                artLayers.removeView(slot.card);
                if (slot.shadow != null) artLayers.removeView(slot.shadow);
                if (slot.glow != null) artLayers.removeView(slot.glow);
            }
            rebuildFeedback();
            positionCards(0);
            updateStationMotion();
            if (area.size() > 2 * radius + 1) {
                prefetchArtwork(area.at(-radius - 1));
                prefetchArtwork(area.at(radius + 1));
            }
        }

        private void prefetchArtwork(Catalog.Item item) {
            String key = promoAsset(item);
            float width = promoWidth(item);
            int pixelsWide = host.dp(width), pixelsHigh = host.dp(isPoster(item) ? width * 1.5f : width);
            boolean styledWave = artistWave(item);
            if (key.isEmpty() && !styledWave) return;
            host.prepareLocalArtwork(() -> {
                if (!styledWave || HomeFixture.waveArtwork(host, item, Math.max(pixelsWide, pixelsHigh)) == null)
                    IosAssets.image(host, key, pixelsWide, pixelsHigh);
            });
        }

        private PromoSlot takeSlot(List<PromoSlot> candidates, Catalog.Item item, int position, boolean exact) {
            PromoSlot match = null;
            int distance = Integer.MAX_VALUE;
            for (PromoSlot slot : candidates) {
                int offset = Math.abs(slot.offset - position);
                if (slot.item == item && (!exact || offset == 0) && offset < distance) {
                    match = slot;
                    distance = offset;
                }
            }
            if (match != null) candidates.remove(match);
            return match;
        }

        private void addGlow(PromoSlot slot) {
            boolean portrait = artistWave(slot.item) || "artist".equals(slot.item.type);
            float corner = portrait ? slot.width / 2 : "station".equals(slot.item.type) ? 0 : 18;
            HomePromoGlow glow = new HomePromoGlow(host, slot.item, promoAsset(slot.item),
                    slot.width, slot.height, corner, scale);
            int margin = host.dp(2 * HomePromoGlow.PADDING * scale);
            LayoutParams layout = new LayoutParams(host.dp(slot.width) + margin,
                    host.dp(slot.height) + margin, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            layout.topMargin = centerY - layout.height / 2;
            artLayers.addView(glow, 0, layout);
            slot.glow = glow;
        }

        private void addShadow(PromoSlot slot) {
            switch (slot.item.type) {
                case "track": case "album": case "artist": case "playlist": case "station":
                case "book": case "audiobook":
                    break;
                default:
                    return;
            }
            int width = host.dp(slot.width), height = host.dp(slot.height);
            int radius = Math.max(1, Math.round(Math.max(width * .72f, height * .56f)));
            int drop = Math.round(height * .14f);
            View shadow = new View(host);
            GradientDrawable ink = new GradientDrawable();
            ink.setGradientType(GradientDrawable.RADIAL_GRADIENT);
            ink.setGradientRadius(radius);
            ink.setColors(new int[]{0xad000000, 0x66000000, Color.TRANSPARENT});
            shadow.setBackground(ink);
            shadow.setOutlineProvider(null);
            shadow.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams layout = new LayoutParams(2 * radius, 2 * radius, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            layout.topMargin = centerY + drop - radius;
            // Tilt and scale around the cover's centre, even though the ink sits below it.
            shadow.setPivotX(radius);
            shadow.setPivotY(radius - drop);
            shadow.setCameraDistance(slot.card.getCameraDistance());
            artLayers.addView(shadow, layout);
            slot.shadow = shadow;
        }

        private void addPage(PromoSlot slot) {
            Catalog.Item item = slot.item;
            boolean circle = "artist".equals(item.type) || artistWave(item);
            boolean petal = "station".equals(item.type);
            FrameLayout card = new FrameLayout(host);
            slot.card = card;
            boolean book = "book".equals(item.type);
            float corner = circle ? slot.width / 2 : 18;
            if (!petal && !book) {
                card.setBackground(rounded(PANEL, corner));
                card.setClipToOutline(true);
            }
            View cover = promoArtwork(slot, petal);
            slot.cover = cover;
            if (petal) {
                card.setClipChildren(false);
                slot.waveArt = cover;
            }
            if (book) {
                BookFigure frame = new BookFigure(host, cover, corner);
                card.addView(frame, new LayoutParams(MATCH, MATCH));
            } else {
                card.addView(cover, new LayoutParams(MATCH, MATCH));
                if (!petal) {
                    GradientDrawable line = rounded(Color.TRANSPARENT, corner);
                    line.setStroke(Math.max(1, host.dp(.66f)), 0x14ffffff);
                    card.setForeground(line);
                }
            }
            suppressChildAccessibility(cover);
            card.setContentDescription("Открыть рекомендацию: " + item.title);
            card.setOnClickListener(view -> {
                if (!isIdle() || area.removing) return;
                if (slot.offset == 0) {
                    area.interact();
                    if ("track".equals(item.type)) host.playSearchResult(item, area.deck);
                    else if ("station".equals(item.type)) host.playStation(item);
                    else host.open(item);
                } else {
                    advance(Integer.signum(slot.offset));
                }
            });
            card.setCameraDistance(host.dp(slot.width * (1f / .6f + 2f)));
            LayoutParams layout = new LayoutParams(host.dp(slot.width), host.dp(slot.height),
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            layout.topMargin = centerY - layout.height / 2;
            addShadow(slot);
            artLayers.addView(card, layout);
        }

        private void updatePageFocus(PromoSlot slot) {
            boolean center = slot.offset == 0;
            View card = slot.card;
            card.setId(center ? R.id.promo_center_art : NO_ID);
            if (HomeFixture.CREAM_SODA.equals(slot.item.id))
                slot.cover.setId(center ? R.id.promo_reference_cream_soda : NO_ID);
            card.setImportantForAccessibility(center ? IMPORTANT_FOR_ACCESSIBILITY_YES
                    : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            card.setOnLongClickListener(center ? view -> {
                if (!isIdle() || area.removing) return false;
                boolean saved = host.toggleSaved(saveTarget(slot.item));
                view.announceForAccessibility(saved ? "Сохранено в «Моё»" : "Удалено из «Моё»");
                return true;
            } : null);
            card.setLongClickable(center);
            card.setFocusable(center);
        }

        private View promoArtwork(PromoSlot slot, boolean petal) {
            Catalog.Item item = slot.item;
            String key = promoAsset(item);
            ImageView image = new ImageView(host);
            image.setScaleType(petal ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
            if (host.usesPersonalCatalog()) {
                Drawable source = IosAssets.image(host, key, host.dp(slot.width), host.dp(slot.height));
                if (movie(item) && (source == null || source.getIntrinsicWidth() >= source.getIntrinsicHeight()))
                    return host.moviePoster(item, 0);
                image.setImageDrawable(source);
                return image;
            }
            Drawable original = HomeFixture.waveArtwork(host, item, host.dp(Math.max(slot.width, slot.height)));
            if (original == null) original = IosAssets.image(host, key, host.dp(slot.width), host.dp(slot.height));
            image.setImageDrawable(original);
            if (original != null) {
                if (("album".equals(item.type) || "track".equals(item.type)) && item.image.startsWith("https://")
                        && original instanceof android.graphics.drawable.BitmapDrawable) {
                    android.graphics.Bitmap local = ((android.graphics.drawable.BitmapDrawable) original).getBitmap();
                    image.setTag(R.id.minimum_cover_pixels, Math.min(local.getWidth(), local.getHeight()));
                    image.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                        if ((r - l != or - ol || b - t != ob - ot)
                                && (local.getWidth() < r - l || local.getHeight() < b - t)) {
                            host.loadRemoteArtwork(item.image, image);
                        }
                    });
                }
                return image;
            }
            return host.art(item, 0);
        }

        private TextView styleReference(Catalog.Item artist) {
            TextView label = promoCaption("В стиле " + artist.title, MUTED, true);
            label.setMaxLines(1);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setOnClickListener(v -> {
                if (isIdle() && !area.removing) {
                    area.interact();
                    host.open(artist);
                }
            });
            return label;
        }

        private void fadeDismissed(Runnable advance) {
            pendingDismissal = advance;
            for (PromoSlot slot : visibleCards) {
                if (slot.offset != 0) continue;
                slot.card.animate().withLayer().alpha(0f).setDuration(PromoFeedbackCopy.FADE_MS).start();
                if (slot.shadow != null) slot.shadow.animate().alpha(0f).setDuration(PromoFeedbackCopy.FADE_MS).start();
                if (slot.glow != null) slot.glow.animate().alpha(0f).setDuration(PromoFeedbackCopy.FADE_MS).start();
            }
            detail.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            detail.animate().alpha(0f).setDuration(PromoFeedbackCopy.FADE_MS)
                    .withEndAction(this::finishDismissal).start();
        }

        private void finishDismissal() {
            Runnable advance = pendingDismissal;
            if (advance == null) return;
            pendingDismissal = null;
            detail.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            advance.run();
        }

        void rebuildFeedback() {
            detail.removeAllViews();
            Catalog.Item item = area.current();
            if (item == null) return;
            float width = promoWidth(item);
            float height = promoHeight(item, width);
            int top = centerY - host.dp(height) / 2;
            int bottom = centerY + host.dp(height) / 2;
            int inset = (measuredViewport - host.dp(width)) / 2;
            boolean artist = "artist".equals(item.type);
            boolean album = "album".equals(item.type) || "playlist".equals(item.type);
            boolean track = "track".equals(item.type);
            boolean station = "station".equals(item.type);
            if (movie(item) || "book".equals(item.type) || host.usesPersonalCatalog() && "audiobook".equals(item.type)) {
                TextView synopsis = label(promoSynopsis(item), 13, TEXT, false);
                synopsis.setMaxLines(3);
                synopsis.setEllipsize(TextUtils.TruncateAt.END);
                synopsis.setGravity(Gravity.CENTER_HORIZONTAL);
                synopsis.setLineSpacing(Math.max(0, host.dp(16) + synopsis.getPaint().getFontMetricsInt().ascent
                        - synopsis.getPaint().getFontMetricsInt().descent), 1);
                LayoutParams lp = new LayoutParams(Math.min(host.dp(300), Math.max(1, measuredViewport - host.dp(32))),
                        WRAP, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                lp.topMargin = bottom + host.dp(12);
                detail.addView(synopsis, lp);
            } else if (album || track || artist || station) {
                LayoutParams lp = new LayoutParams(host.dp(width), WRAP, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                lp.topMargin = bottom + host.dp(8);
                Catalog.Item reference = host.personalMixArtist(item);
                if (album || track) {
                    HomeMusicCaption metadata = new HomeMusicCaption(host, item, catalogItems, target -> {
                        if (isIdle() && !area.removing) {
                            area.interact();
                            host.open(target);
                        }
                    });
                    if (reference == null) {
                        detail.addView(metadata, lp);
                    } else {
                        LinearLayout caption = column();
                        caption.addView(metadata);
                        caption.addView(styleReference(reference));
                        detail.addView(caption, lp);
                    }
                } else {
                    LinearLayout caption = column();
                    if (station && artistWave(item)) caption.addView(promoCaption("Моя волна в стиле", MUTED, true));
                    caption.addView(promoCaption(item.title, TEXT, true));
                    if (artist && reference != null) caption.addView(styleReference(reference));
                    if (station && !artistWave(item)) caption.addView(promoCaption("Моя волна", MUTED, true));
                    detail.addView(caption, lp);
                }
            }

            boolean reacted = prefs.getBoolean("like:" + item.key(), false) || host.isSaved(saveTarget(item));
            if (!reacted && !promoIntroConsumed && isAttachedToWindow() && isShown()) {
                promoIntroConsumed = true;
                area.intro = true;
            }
            if (album && !host.isDemoMode() && !host.usesPersonalCatalog()) {
                TextView badge = label("Новое", 13, TEXT, true);
                badge.setId(R.id.promo_album_badge);
                badge.setGravity(Gravity.CENTER);
                badge.setAlpha(area.intro ? 0 : 1);
                if (area.intro) badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                artLayers.glass(badge, 6, 0x49333333, 0);
                LayoutParams lp = new LayoutParams(host.dp(53.34f), host.dp(20), Gravity.TOP | Gravity.LEFT);
                lp.leftMargin = inset + host.dp(8);
                lp.topMargin = top + host.dp(8);
                detail.addView(badge, lp);
            }

            if (reacted) return;
            LinearLayout controls = row();
            controls.setGravity(Gravity.CENTER_VERTICAL);
            boolean saves = savesPromo();
            boolean plus = host.isDemoMode() && saves;
            ImageView dismiss = reaction(plus ? "iconCross" : "promoDislike", "Не рекомендовать");
            dismiss.setOnClickListener(view -> area.dismissCurrent());
            controls.addView(dismiss, new LinearLayout.LayoutParams(host.dp(40), host.dp(40)));
            LinearLayout.LayoutParams likeLayout = new LinearLayout.LayoutParams(WRAP, host.dp(40));
            likeLayout.leftMargin = host.dp(6);
            String iconKey = plus ? "iconAdd" : HomePolicy.reactionIcon(item.type, saves);
            String title = saves ? "Сохранить" : "Рекомендовать";
            String accessibleTitle = saves ? "Сохранить в «Моё»" : title;
            int rightMargin = Math.max(host.dp(8), inset + (station ? 0 : host.dp(8)));
            int available = measuredViewport - rightMargin - host.dp(8 + 40 + 6);
            HomeReactionButton like = new HomeReactionButton(host, iconKey, title, accessibleTitle, area.intro, available, dismiss);
            artLayers.glass(like, 20, 0x2bffffff, station ? 0x24ffffff : 0);
            like.setForeground(ripple());
            like.setOnClickListener(area::like);
            controls.addView(like, likeLayout);
            LayoutParams controlsLayout = new LayoutParams(WRAP, WRAP, Gravity.TOP | Gravity.RIGHT);
            controlsLayout.rightMargin = rightMargin;
            controlsLayout.topMargin = Math.max(0, top - host.dp(station ? 48 : artist ? 0 : 20));
            detail.addView(controls, controlsLayout);
        }

        private ImageView reaction(String assetKey, String text) {
            ImageView button = asset(assetKey, ImageView.ScaleType.FIT_CENTER);
            button.setColorFilter(TEXT);
            artLayers.glass(button, 20, 0x25ffffff, "station".equals(area.current().type) ? 0x24ffffff : 0);
            button.setForeground(ripple());
            button.setPadding(host.dp(10), host.dp(10), host.dp(10), host.dp(10));
            button.setContentDescription(text);
            button.setFocusable(true);
            return button;
        }

        private TextView promoCaption(String value, int color, boolean centered) {
            TextView caption = label(value, 15, color, false);
            caption.setMaxLines(2);
            caption.setEllipsize(TextUtils.TruncateAt.END);
            if (centered) caption.setGravity(Gravity.CENTER_HORIZONTAL);
            return caption;
        }

        private float promoWidth(Catalog.Item item) {
            if (host.usesPersonalCatalog() && item.isCinema()) return DeveloperMenuView.mediaWidth(host, "movie", viewportDp);
            if (host.usesPersonalCatalog() && "audiobook".equals(item.type)) return DeveloperMenuView.mediaWidth(host, "album", viewportDp);
            return DeveloperMenuView.mediaWidth(host, item.type, viewportDp);
        }

        private float promoHeight(Catalog.Item item, float width) {
            if ("book".equals(item.type)) {
                Drawable cover = IosAssets.image(host, promoAsset(item), 32);
                double aspect = cover == null || cover.getIntrinsicHeight() <= 0
                        ? 2.0 / 3 : cover.getIntrinsicWidth() / (double) cover.getIntrinsicHeight();
                return Math.round(width / (float) Math.max(0.6, Math.min(0.75, aspect)));
            }
            return isPoster(item) ? Math.round(width * 1.5f) : width;
        }

        private final class PromoSlot {
            final Catalog.Item item;
            int offset;
            final float width;
            final float height;
            final float sideRatio;
            final float centerTilt;
            final float sideTilt;
            View card;
            View cover;
            View glow;
            View shadow;
            View waveArt;
            float previousX, centerX, nextX;

            PromoSlot(Catalog.Item item, int offset) {
                this.item = item;
                this.offset = offset;
                java.util.Random appearance = new java.util.Random(item.key().hashCode());
                centerTilt = 2 + 2 * appearance.nextFloat();
                sideTilt = 4.5f + 2 * appearance.nextFloat();
                width = promoWidth(item);
                height = promoHeight(item, width);
                sideRatio = Math.min(1f, Math.round((isPoster(item) ? 162 : 169) * scale) / width);
            }

            void preparePositions() {
                if (viewportDp <= 402) return;
                float density = getResources().getDisplayMetrics().density;
                previousX = density * snappedX(offset, -1);
                centerX = density * snappedX(offset, 0);
                nextX = density * snappedX(offset, 1);
            }
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent event) {
            if (area.removing) return true;
            if (settle != null || area.size() < 2) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = event.getX();
                    startY = event.getY();
                    dragging = false;
                    haptic = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getX() - startX;
                    float dy = event.getY() - startY;
                    if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                        dragging = true;
                        area.interact();
                        getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                    break;
                default:
                    break;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (!dragging) return super.onTouchEvent(event);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getX() - startX;
                    positionCards(Math.max(-step, Math.min(step, dx)));
                    if (Math.abs(drag) >= step * .5f && !haptic) {
                        haptic = true;
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    int direction = Math.abs(drag) < step * .24f ? 0 : (drag < 0 ? 1 : -1);
                    settle(direction);
                    break;
                case MotionEvent.ACTION_CANCEL:
                    settle(0);
                    break;
                default:
                    break;
            }
            return true;
        }

        void advance(int direction) {
            if (area.removing || area.size() < 2 || settle != null) return;
            area.interact();
            haptic = false;
            settle(direction);
        }

        private void positionCards(float nextDrag) {
            drag = nextDrag;
            float relativePage = -drag / Math.max(1, step);
            boolean motion = depth && ValueAnimator.areAnimatorsEnabled();
            int visibleCount = viewportDp >= 920 ? 7 : 5;
            for (PromoSlot slot : visibleCards) {
                float p = slot.offset - relativePage;
                float progress = smooth(Math.min(1, Math.abs(p)));
                float z = host.dp(8) * (2 - Math.min(2, Math.abs(p)));
                float x = slotX(slot, relativePage);
                float y = host.dp((11 + sideOffset) * scale) * progress;
                float drawScale = 1 + (slot.sideRatio - 1) * progress;
                float rotation = upright ? sideAngle * progress * Math.signum(p)
                        : -(slot.centerTilt + (slot.sideTilt - slot.centerTilt) * progress)
                        * (float) Math.cos(Math.PI * p);
                float tilt = motion ? 4 * progress : 0;
                float turn = motion ? -20 * (float) Math.sin(Math.max(-1, Math.min(1, p)) * Math.PI / 2) : 0;
                float alpha = 1 - smooth((Math.abs(p) - visibleCount / 2 - .25f) * 4);
                positionLayer(slot.card, x, y, z, drawScale, rotation, tilt, turn, alpha);
                if (slot.shadow != null)
                    positionLayer(slot.shadow, x, y, z - .01f, drawScale, rotation, tilt, turn, alpha);
                if (slot.glow != null) slot.glow.setAlpha(.5f * Math.max(0, 1f - Math.abs(p)));
            }
            float detailsAlpha = Math.max(0, 1f - Math.abs(relativePage) * 5);
            detail.setAlpha(detailsAlpha);
            artLayers.setGlassSamplingEnabled(detailsAlpha > 0);
        }

        private void positionLayer(View layer, float x, float y, float z, float size,
                float rotation, float tilt, float turn, float alpha) {
            layer.setTranslationX(x);
            layer.setTranslationY(y);
            layer.setTranslationZ(z);
            layer.setScaleX(size);
            layer.setScaleY(size);
            layer.setRotation(rotation);
            layer.setRotationX(tilt);
            layer.setRotationY(turn);
            layer.setAlpha(alpha);
        }

        private float slotX(PromoSlot slot, float page) {
            if (viewportDp <= 402) return (slot.offset - page) * step;
            float from = page < 0 ? slot.previousX : slot.centerX;
            float to = page < 0 ? slot.centerX : slot.nextX;
            return from + (to - from) * smooth(page < 0 ? 1 + page : page);
        }

        private float snappedX(int slot, int anchor) {
            if (slot == anchor) return 0;
            int direction = Integer.signum(slot - anchor);
            float distance = 0;
            for (int current = anchor; current != slot; current += direction) {
                Catalog.Item a = area.at(current);
                Catalog.Item b = area.at(current + direction);
                int type = current == anchor ? 0 : 1;
                double[] widthsA = projection(a);
                double[] widthsB = projection(b);
                distance += (float) HomePolicy.carouselDistance(widthsA[type], widthsB[1],
                        widthsA[type + 2], widthsB[3], viewportDp);
            }
            return direction * distance;
        }

        private double[] projection(Catalog.Item item) {
            double[] cached = projectedWidths.get(item);
            if (cached != null) return cached;
            java.util.Random appearance = new java.util.Random(item.key().hashCode());
            double mainTilt = 2 + 2 * appearance.nextFloat();
            double edgeTilt = 4.5 + 2 * appearance.nextFloat();
            boolean station = "station".equals(item.type);
            double[] result = new double[4];
            for (int pair = 0; pair < 2; pair++) {
                float width = pair == 0 ? viewportDp : 402;
                float media = DeveloperMenuView.mediaWidth(host, item.type, width);
                result[2 * pair] = HomePolicy.projectedWidth(media, isPoster(item), station,
                        true, width, upright ? 0 : mainTilt);
                result[2 * pair + 1] = HomePolicy.projectedWidth(media, isPoster(item), station,
                        false, width, upright ? sideAngle : edgeTilt);
            }
            projectedWidths.put(item, result);
            return result;
        }

        private float smooth(float value) {
            float x = Math.max(0, Math.min(1, value));
            return x * x * (3 - 2 * x);
        }

        private void settle(int direction) {
            dragging = false;
            if (direction != 0 && !haptic) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            if (!ValueAnimator.areAnimatorsEnabled()) {
                positionCards(0);
                if (direction != 0) area.move(direction);
                return;
            }
            ValueAnimator animation = ValueAnimator.ofFloat(drag, -direction * step);
            settle = animation;
            animation.setDuration(direction == 0 ? 180 : 400);
            animation.setInterpolator(new DecelerateInterpolator());
            animation.addUpdateListener(frame -> positionCards((float) frame.getAnimatedValue()));
            animation.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator ended) {
                    if (settle != animation) return;
                    settle = null;
                    if (direction != 0) area.move(direction);
                }
            });
            animation.start();
        }

        private void cancelSettle() {
            if (settle == null) return;
            ValueAnimator animation = settle;
            settle = null;
            animation.cancel();
            positionCards(0);
        }

        private void updateStationMotion() {
            View next = null;
            if (isAttachedToWindow() && getWindowVisibility() == VISIBLE && hasWindowFocus()
                    && ValueAnimator.areAnimatorsEnabled()) {
                for (PromoSlot slot : visibleCards) {
                    if (slot.waveArt != null && host.isStationPlaying(slot.item)
                            && slot.waveArt.getGlobalVisibleRect(motionBounds)) {
                        next = slot.waveArt;
                        break;
                    }
                }
            }
            if (next == movingArt) return;
            stopStationMotion();
            if (next != null) {
                movingArt = next;
                motionStart = android.os.SystemClock.uptimeMillis();
                postOnAnimation(advanceStation);
            }
        }

        private void advanceStation() {
            if (movingArt == null) return;
            double seconds = (android.os.SystemClock.uptimeMillis() - motionStart) / 1000.0;
            double entrance = (1 - Math.cos(Math.min(seconds / 1.6, 1) * Math.PI)) / 2;
            double phase = Math.max(0, seconds - 1.6) * 2 * Math.PI;
            double breath = (1 + Math.cos(phase / 4.8)) / 2;
            double sway = Math.sin(phase / 8);
            double stretch = Math.sin(phase / 6.4);
            movingArt.setScaleX((float) (1 + entrance * (.025 + .065 * breath + .015 * stretch)));
            movingArt.setScaleY((float) (1 + entrance * (.035 + .095 * breath - .015 * stretch)));
            movingArt.setRotation((float) (entrance * (-3 + 6 * sway)));
            float density = getResources().getDisplayMetrics().density;
            movingArt.setTranslationX((float) (density * entrance * 3 * sway));
            movingArt.setTranslationY((float) (-density * entrance * (2 + 8 * breath)));
            postOnAnimation(advanceStation);
        }

        private void stopStationMotion() {
            removeCallbacks(advanceStation);
            if (movingArt == null) return;
            movingArt.setScaleX(1);
            movingArt.setScaleY(1);
            movingArt.setRotation(0);
            movingArt.setTranslationX(0);
            movingArt.setTranslationY(0);
            movingArt = null;
        }

        @Override public void onWindowFocusChanged(boolean focused) {
            super.onWindowFocusChanged(focused);
            updateStationMotion();
        }

        @Override
        protected void onDetachedFromWindow() {
            cancelSettle();
            if (pendingDismissal != null) {
                detail.animate().cancel();
                post(this::finishDismissal);
            }
            stopStationMotion();
            super.onDetachedFromWindow();
        }
    }

    private String promoSynopsis(Catalog.Item item) {
        if (host.usesPersonalCatalog()) return item.description.isEmpty() ? item.title : item.description;
        switch (item.id) {
            case "kp-4540126":
                return "Пол Атрейдес объединяется с фрименами и выбирает между любовью и судьбой целой вселенной.";
            case "kp-589290":
                return "Офицер Кей раскрывает тайну, способную изменить будущее людей и репликантов.";
            case "kp-258687":
                return "Команда исследователей отправляется за пределы Солнечной системы в поисках нового дома для человечества.";
            default:
                return item.description;
        }
    }

    private boolean artistWave(Catalog.Item item) {
        return !host.usesPersonalCatalog() && item.id.startsWith("artist-wave-");
    }

    private String promoAsset(Catalog.Item item) {
        if (host.usesPersonalCatalog() && "station".equals(item.type)) {
            org.json.JSONObject context = host.personalWaveContext(item);
            String artwork = context.length() == 0 ? item.image : context.optString("artworkAsset");
            if (artwork.isEmpty()) artwork = context.optString("shapeAsset");
            if (!PersonalCatalog.path(artwork).isEmpty()) return artwork.substring(6);
            List<Catalog.Item> stations = host.personalStations();
            for (int i = 0; i < stations.size(); i++) {
                if (stations.get(i).id.equals(item.id)) return WaveStation.personal(item, i).agent;
            }
            return "";
        }
        if (host.usesPersonalCatalog()) {
            if (movie(item)) return host.bundledMoviePoster(item);
            return PersonalCatalog.path(item.image).isEmpty() ? "" : item.image.substring(6);
        }
        if (item.image.startsWith("asset:")) return item.image.substring(6);
        switch (item.id) {
            case "zamirovskaya-things": return "mockBookZamirovskaya";
            case "fedorova-35-july": return "mockBookFedorova";
            case "technofeudalism": return "mockBookCover";
            case HomeFixture.CREAM_SODA: return "promoHQCreamArtist";
            case HomeFixture.ZOLOTO: return "promoHQZolotoArtist";
            case "artist-wave-8287582": return "promoHQAntohaArtist";
            case "artist-wave-11052788": return "promoHQMonetochkaArtist";
            case "artist-wave-57812002": return "promoHQDoraArtist";
            default: return IosAssets.artworkKey(item);
        }
    }

    private ArrayList<Catalog.Item> mixItems(List<Catalog.Item> items) {
        ArrayList<Catalog.Item> result = new ArrayList<>();
        Set<String> used = new HashSet<>();
        Set<String> artists = new HashSet<>();
        List<Catalog.Item> movies = filter(items, "movie");
        movies.removeIf(item -> item.position > 0);
        List<Catalog.Item> albums = filter(items, "album");
        List<Catalog.Item> books = filter(items, "book");
        books.removeIf(item -> item.id.startsWith("demo-"));
        books.add(0, new Catalog.Item("fedorova-35-july", "book", "35 июля. Но это не точно",
                "Аня Фёдорова", "Две повести Ани Фёдоровой о детстве на стыке девяностых и нулевых: бабушка, тамагочи, приволжский город",
                "", "", ""));
        books.add(0, new Catalog.Item("zamirovskaya-things", "book", "Некоторые вещи уже произошли",
                "Татьяна Замировская", "Рассказы Татьяны Замировской о катастрофах и о том, как они меняют память, язык и нас самих",
                "", "", ""));
        List<Catalog.Item> portraits = filter(items, "artist");
        portraits.removeIf(item -> item.id.startsWith("local-shelf-"));
        List<Catalog.Item> stations = filter(items, "station");
        stations.sort(Comparator.comparing(item -> !artistWave(item)));
        if (!stations.isEmpty() && artistWave(stations.get(0))) {
            artists.add(promoArtistKey(stations.get(0)));
        }

        List<List<Catalog.Item>> groups = Arrays.asList(movies, albums, books, portraits, stations);
        int rounds = 0;
        for (List<Catalog.Item> group : groups) rounds = Math.max(rounds, group.size());
        for (int round = 0; round < rounds && result.size() < 30; round++) {
            for (List<Catalog.Item> group : groups) {
                if (round >= group.size() || result.size() == 30) continue;
                Catalog.Item item = group.get(round);
                if (!used.add(item.key())) continue;
                String artistKey = promoArtistKey(item);
                boolean firstArtistWave = round == 0 && group == stations && artistWave(item);
                if (!artistKey.isEmpty() && !firstArtistWave && !artists.add(artistKey)) continue;
                result.add(item);
            }
        }
        if (result.isEmpty()) result.addAll(items.subList(0, Math.min(items.size(), 16)));
        return HomeFixture.mix(result, items);
    }

    private String promoArtistKey(Catalog.Item item) {
        switch (item.type) {
            case "album":
                if (!item.relatedId.isEmpty()) return item.relatedId.replace("dz-", "");
                return item.subtitle.toLowerCase(java.util.Locale.ROOT);
            case "artist":
                return item.id.replace("dz-", "");
            case "station":
                return artistWave(item) ? item.id.substring("artist-wave-".length()) : "";
            default:
                return "";
        }
    }

    private List<Catalog.Item> filter(List<Catalog.Item> items, String... types) {
        List<String> allowed = Arrays.asList(types);
        List<Catalog.Item> result = new ArrayList<>();
        for (Catalog.Item item : items) {
            if (allowed.contains(item.type)) result.add(item);
        }
        return result;
    }

    private boolean isPoster(Catalog.Item item) {
        return item.isCinema() || "book".equals(item.type);
    }

    private void suppressChildAccessibility(View... children) {
        for (View child : children) {
            child.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
    }

    private HorizontalScrollView horizontal() {
        HorizontalScrollView scroller = new HorizontalScrollView(host);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        return scroller;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(host);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(host);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        return layout;
    }

    private TextView label(String text, float sp, int color, boolean bold) {
        TextView view = new TextView(host);
        view.setText(text);
        view.setTextColor(color);
        view.setTextSize(sp);
        view.setTypeface(IosAssets.text(host, bold));
        view.setIncludeFontPadding(false);
        return view;
    }

    private TextView action(String text, boolean filled) {
        TextView view = label(text, 13, ACCENT, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(host.dp(48));
        view.setPadding(host.dp(8), host.dp(4), host.dp(8), host.dp(4));
        view.setFocusable(true);
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        if (filled) view.setBackground(rounded(PANEL_ACTIVE, 14));
        view.setForeground(ripple());
        return view;
    }

    private GradientDrawable rounded(int color, float radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(host.dp(radius));
        return shape;
    }

    private RippleDrawable ripple() {
        return new RippleDrawable(ColorStateList.valueOf(0x28ffffff), null,
                rounded(Color.WHITE, 12));
    }
}
