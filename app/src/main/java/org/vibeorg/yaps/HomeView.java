package org.vibeorg.yaps;

import android.animation.ValueAnimator;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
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
    private final ScrollView feedScroll;
    private final LinearLayout feed;
    private View headerShade;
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
    private double correctedOffset = -1;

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
        prefs = preferences(host);
        presentation = DeveloperMenuView.settings(host);
        recentlyMode = recentMode(host);
        touchSlop = ViewConfiguration.get(host).getScaledTouchSlop();
        setBackgroundColor(Color.BLACK);
        feedScroll = new ScrollView(host) {
            @Override public void fling(int velocityY) {
                if (!pullActive || correctedOffset < 0) super.fling(velocityY);
            }
        };
        feedScroll.setFillViewport(true);
        feedScroll.setVerticalScrollBarEnabled(false);
        addView(feedScroll, new LayoutParams(MATCH, MATCH));
        feed = column();
        feed.setPadding(0, host.dp(HEADER_HEIGHT), 0, host.chromeClearance() + host.dp(56));
        feedScroll.addView(feed, new ScrollView.LayoutParams(MATCH, WRAP));

        if (!recent.isEmpty() && !"hidden".equals(recentlyMode)) {
            recentStrip = new RecentStrip(recent, false);
            LinearLayout.LayoutParams recentLayout = new LinearLayout.LayoutParams(MATCH, WRAP);
            recentLayout.topMargin = host.dp(presentation.getBoolean("headerGapEnabled", true)
                    ? presentation.getInt("headerGap", 8) : 16);
            recentLayout.bottomMargin = host.dp(presentation.getBoolean("heroGapEnabled", true)
                    ? presentation.getInt("heroGap", 24) : 16);
            feed.addView(recentStrip, recentLayout);
            if ("experiment".equals(recentlyMode)) recentStrip.setVisibility(GONE);
        }
        if (host.isDemoMode()) {
            Catalog.Shelf films = host.discoveryShelf(2);
            Catalog.Shelf music = host.discoveryShelf(1);
            Catalog.Shelf books = host.discoveryShelf(3);
            List<Catalog.Item> mixed = new ArrayList<>();
            Set<String> included = new HashSet<>();
            List<Catalog.Shelf> shelves = Arrays.asList(films, music, books);
            int length = 0;
            for (Catalog.Shelf shelf : shelves) length = Math.max(length, shelf.items.size());
            for (int rank = 0; rank < length; rank++) {
                for (Catalog.Shelf shelf : shelves) {
                    if (rank < shelf.items.size()) {
                        Catalog.Item item = shelf.items.get(rank);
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
        addHeader("experiment".equals(recentlyMode) && recentStrip != null, recent);
    }

    private void addDiscovery(Catalog.Shelf shelf, int tab) {
        if (shelf.items.isEmpty()) return;
        addShelf(feed, shelf.title, shelf.items, tab, shelf.ranked);
        if (!shelf.source.isEmpty()) {
            TextView credit = label(shelf.source, 13, MUTED, false);
            credit.setPadding(host.dp(16), 0, host.dp(16), host.dp(8));
            if (!shelf.url.isEmpty()) credit.setOnClickListener(view -> host.openSource(shelf.url));
            feed.addView(credit, new LinearLayout.LayoutParams(MATCH, WRAP));
        }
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
        addShelf(feed, "Кино для вас", movies, 2, false);
        addFavorites(feed);
        addShelf(feed, "Музыка для вас", artists, 1, false);
        addShelf(feed, "Книги для вас", books, 3, false);
        addShelf(feed, "Топ кино за месяц", movies, 2, true);
        addTracks(feed, tracks);
        addShelf(feed, "Топ книг за месяц", books, 3, true);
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
        headerShade = new View(host);
        headerShade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0xff000000, 0xe6000000, 0x00000000}));
        headerShade.setAlpha(0);
        addView(headerShade, new LayoutParams(MATCH, host.dp(84), Gravity.TOP));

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
        if (presentation.getBoolean("lumenInSearch", false)) lumen.setVisibility(GONE);
        lumen.setId(R.id.home_lumen);
        lumen.setContentDescription(host.isDemoMode() ? "Люмен" : "Люмен, меню разработчика");
        if (!host.isDemoMode()) {
            lumen.setFocusable(true);
            lumen.setOnClickListener(view -> host.showHomeSettings());
        }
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
        feedScroll.setOnScrollChangeListener((view, x, y, oldX, oldY) ->
                headerShade.setAlpha(Math.min(.96f, Math.max(0f, y / (float) host.dp(24)))));
    }

    private ImageView asset(String key, ImageView.ScaleType scale) {
        ImageView image = new ImageView(host);
        image.setScaleType(scale);
        IosAssets.apply(image, key);
        return image;
    }

    public void restorePositionFrom(HomeView previous) {
        if (!recentlyMode.equals(previous.recentlyMode)) return;
        if (mixSection != null && previous.mixSection != null) {
            Catalog.Item prior = previous.mixSection.current();
            if (prior != null) {
                for (int i = 0; i < mixSection.deck.size(); i++) {
                    if (prior.key().equals(mixSection.deck.get(i).key())) {
                        mixSection.index = i;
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
            downX = event.getX();
            downY = event.getY();
            gestureOrigin = feedScroll.getScrollY() / density;
            startRatio = recentStrip.pullRatio;
            lastRatio = startRatio;
            pullEligible = recentStrip.getVisibility() == VISIBLE
                    && (gestureOrigin < HomePolicy.PULL_START_LIMIT || startRatio > 0);
            pullActive = false;
            correctedOffset = -1;
        } else if (action == MotionEvent.ACTION_MOVE && pullEligible) {
            float delta = event.getY() - downY;
            boolean vertical = Math.abs(delta) > touchSlop
                    && Math.abs(delta) > 1.3f * Math.abs(event.getX() - downX);
            if (pullActive || vertical) {
                if (!pullActive && startRatio == 0 && feedScroll.getScrollY() / density >= HomePolicy.PULL_START_LIMIT) {
                    pullEligible = false;
                } else {
                    double travel = delta / density;
                    double ratio = HomePolicy.pullRatio(gestureOrigin, travel, startRatio);
                    if (!pullActive && (ratio > 0 || startRatio > 0)) {
                        pullActive = true;
                        recentStrip.beginPull();
                    }
                    if (pullActive) {
                        recentStrip.updatePull(ratio, HomePolicy.recentlyExpand(recentStrip.expanded, lastRatio, ratio));
                        correctedOffset = HomePolicy.correctedOffset(gestureOrigin, travel, startRatio);
                        lastRatio = ratio;
                    }
                }
            }
        }
        boolean handled = super.dispatchTouchEvent(event);
        if (pullActive) {
            float compensation = correctedOffset < 0 ? 0 : feedScroll.getScrollY() - (float) correctedOffset * density;
            feed.setTranslationY(Math.max(0, compensation));
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (pullActive) {
                if (correctedOffset >= 0) feedScroll.scrollTo(0, Math.round((float) correctedOffset * density));
                feed.setTranslationY(0);
                recentStrip.finishPull();
            }
            pullEligible = false;
            pullActive = false;
            correctedOffset = -1;
        }
        return handled;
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
            String still = "yura".equals(item.id) ? "mockVideoStill"
                    : "fallen-angels".equals(item.id) ? "mockFallenAngelsStill"
                    : "recentStill" + item.id.replace("kp-", "");
            Drawable source = HomeFixture.recentArtwork(host, item);
            if (source == null && movie(item)) source = IosAssets.image(host, still, host.dp(168));
            if (source == null && "station".equals(item.type)) {
                source = IosAssets.image(host, IosAssets.artworkKey(item), host.dp(112));
            }
            View image;
            if (source == null) {
                image = artTile(item, 0);
            } else {
                ImageView local = new ImageView(host);
                local.setImageDrawable(source);
                local.setScaleType("station".equals(item.type)
                        ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
                image = local;
            }
            addView(image, new LayoutParams(MATCH, MATCH));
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
                shape.setColor(station ? Color.TRANSPARENT : PANEL);
                shape.setCornerRadius(radius);
                setBackground(shape);
                setClipToOutline(!station);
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
        return "movie".equals(item.type) || "series".equals(item.type) || "episode".equals(item.type);
    }

    private Catalog.Item saveTarget(Catalog.Item item) {
        if (!artistWave(item)) return item;
        String id = item.id.substring("artist-wave-".length());
        return new Catalog.Item("dz-" + id, "artist", item.title, "", "", "", "",
                "https://www.deezer.com/artist/" + id);
    }

    private int recentWidth(Catalog.Item item) {
        switch (item.type) {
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
        private final TextView undo;
        private final MixPager pager;
        private final Runnable hideUndo = this::clearUndo;
        private Catalog.Item lastRemoved;
        private int removalIndex;
        private int index;
        private boolean intro;

        MixSection(List<Catalog.Item> items) {
            super(host);
            intro = host.getIntent().getBooleanExtra("qa_promo_intro", false)
                    || presentation.getBoolean("replayIntro", false);
            if (presentation.contains("replayIntro")) presentation.edit().remove("replayIntro").apply();
            candidates = host.isDemoMode() ? new ArrayList<>(items) : mixItems(items);
            restoreDeck();

            pager = new MixPager(this);
            addView(pager, new LayoutParams(MATCH, WRAP));
            undo = action("Вернуть рекомендацию", true);
            undo.setVisibility(GONE);
            undo.setOnClickListener(view -> undoDismiss());
            LayoutParams undoLayout = new LayoutParams(WRAP, WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            addView(undo, undoLayout);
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
            index = HomePolicy.firstPromo(kindsInDeck(), 0);
            if (index == -1 && !deck.isEmpty()) index = 0;
        }

        private List<String> kindsInDeck() {
            List<String> kinds = new ArrayList<>();
            for (Catalog.Item item : deck) kinds.add(item.type);
            return kinds;
        }

        private void dismissCurrent() {
            Catalog.Item item = current();
            if (item == null || size() < 2) return;
            intro = false;
            Set<String> dismissed = new HashSet<>(prefs.getStringSet("dismissed", Collections.emptySet()));
            dismissed.add(item.key());
            prefs.edit().putStringSet("dismissed", dismissed).apply();
            clearUndo();
            lastRemoved = item;
            removalIndex = index;
            undo.setVisibility(VISIBLE);
            postDelayed(hideUndo, 6000);
            deck.remove(index);
            index = Math.floorMod(index, deck.size());
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            changed();
        }

        private void undoDismiss() {
            if (lastRemoved == null) return;
            Set<String> dismissed = new HashSet<>(prefs.getStringSet("dismissed", Collections.emptySet()));
            dismissed.remove(lastRemoved.key());
            prefs.edit().putStringSet("dismissed", dismissed).apply();
            index = Math.min(removalIndex, deck.size());
            deck.add(index, lastRemoved);
            clearUndo();
            changed();
        }

        private void clearUndo() {
            removeCallbacks(hideUndo);
            lastRemoved = null;
            undo.setVisibility(GONE);
        }

        @Override
        protected void onDetachedFromWindow() {
            clearUndo();
            super.onDetachedFromWindow();
        }

        private void resetDismissals() {
            clearUndo();
            prefs.edit().remove("dismissed").remove("cursor").apply();
            deck.clear();
            restoreDeck();
            changed();
        }

        private void like(View control) {
            Catalog.Item item = current();
            if (item == null || control.isSelected()) return;
            intro = false;
            boolean saves = presentation.getBoolean("promoSaveV2Enabled", true);
            if (saves && !host.isSaved(saveTarget(item))) host.toggleSaved(saveTarget(item));
            prefs.edit().putBoolean("like:" + item.key(), true).apply();
            control.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            boolean purple = presentation.getBoolean("promoPurpleFeedbackEnabled", false);
            control.setBackground(rounded(purple ? 0xff783df3 : Color.WHITE, 20));
            int ink = purple ? TEXT : Color.BLACK;
            ImageView icon = control instanceof ImageView ? (ImageView) control
                    : (ImageView) ((LinearLayout) control).getChildAt(0);
            if (purple) IosAssets.apply(icon, HomePolicy.selectedReactionIcon(item.type, saves));
            icon.setColorFilter(ink);
            if (control instanceof LinearLayout) {
                ((TextView) ((LinearLayout) control).getChildAt(1)).setTextColor(ink);
            }
            ViewGroup controls = (ViewGroup) control.getParent();
            for (int i = 0; i < controls.getChildCount(); i++) controls.getChildAt(i).setEnabled(false);
            control.setSelected(true);
            String key = item.key();
            control.postDelayed(() -> {
                if (current() != null && key.equals(current().key())) pager.rebuildFeedback();
            }, 800);
        }

        Catalog.Item current() {
            return at(0);
        }

        Catalog.Item at(int relative) {
            if (deck.isEmpty()) return null;
            return deck.get(Math.floorMod(index + relative, deck.size()));
        }

        void move(int direction) {
            if (deck.size() < 2) return;
            intro = false;
            index = Math.floorMod(index + direction, deck.size());
            changed();
            pager.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED);
        }

        private void changed() {
            Catalog.Item item = current();
            if (item != null) prefs.edit().putString("cursor", item.key()).apply();
            pager.rebuild();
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
            detail = new FrameLayout(host);
            detail.setClipChildren(false);
            detail.setClipToPadding(false);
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
                rebuild();
            }
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(
                    area.size() == 0 ? host.dp(56) : stageHeight, MeasureSpec.EXACTLY));
        }

        void rebuild() {
            if (measuredViewport == 0) return;
            cancelSettle();
            removeAllViews();
            visibleCards.clear();
            drag = 0;
            Catalog.Item primary = area.current();
            if (primary == null) {
                TextView reset = action("Показать рекомендации снова", true);
                addView(reset, new LayoutParams(WRAP, WRAP, Gravity.CENTER));
                reset.setOnClickListener(view -> area.resetDismissals());
                return;
            }

            int neighbours = area.size() < 2 ? 0 : viewportDp >= 920 ? 3 : viewportDp >= 540 ? 2 : 1;
            // An additional offscreen slot covers each edge during the swipe.
            int workingRadius = Math.min(neighbours + 1, 4);
            for (int offset = -workingRadius; offset <= workingRadius; offset++) {
                if (offset != 0 && neighbours == 0) continue;
                PromoSlot slot = new PromoSlot(area.at(offset), offset);
                visibleCards.add(slot);
                if (Math.abs(offset) <= 1) addGlow(slot);
            }
            for (PromoSlot slot : visibleCards) {
                if (slot.offset != 0) addPage(slot);
            }
            for (PromoSlot slot : visibleCards) {
                if (slot.offset == 0) addPage(slot);
            }
            addView(detail, new LayoutParams(MATCH, MATCH));
            rebuildFeedback();
            positionCards(0);
            updateStationMotion();
        }

        private void addGlow(PromoSlot slot) {
            String image = promoAsset(slot.item);
            Drawable preview = HomeFixture.waveArtwork(host, slot.item);
            if (preview == null) preview = IosAssets.image(host, image, 128);
            if (preview == null) return;
            ImageView glow = new ImageView(host);
            glow.setScaleType(ImageView.ScaleType.CENTER_CROP);
            glow.setImageDrawable(preview);
            if (glow.getDrawable() == null) return;
            if (Build.VERSION.SDK_INT >= 31) {
                // Fixed, composited blur of three local artwork layers. Only alpha changes during swipe.
                float radius = host.dp(40 * scale);
                glow.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(radius, radius,
                        Shader.TileMode.DECAL));
            } else {
                // Swift blurs the source portrait, not the finished wave artwork.
                // Convolve a small premultiplied raster on older Android versions.
                Drawable source = IosAssets.image(host, image, 96);
                glow.setScaleType(ImageView.ScaleType.FIT_XY);
                glow.setImageBitmap(legacyGlow(slot, source != null ? source : preview));
            }
            int extra = host.dp(240 * scale);
            if (Build.VERSION.SDK_INT >= 31) {
                int pad = extra / 2;
                glow.setPadding(pad, pad, pad, pad);
            }
            LayoutParams layout = new LayoutParams(host.dp(slot.width) + extra,
                    host.dp(slot.height) + extra, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            layout.topMargin = centerY - layout.height / 2;
            addView(glow, layout);
            glow.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            slot.glow = glow;
        }

        private android.graphics.Bitmap legacyGlow(PromoSlot slot, Drawable source) {
            float sample = .125f;
            float pad = 120 * scale * sample;
            float w = slot.width * sample, h = slot.height * sample;
            int width = Math.max(1, Math.round(w + 2 * pad));
            int height = Math.max(1, Math.round(h + 2 * pad));
            android.graphics.Bitmap.Config config = android.graphics.Bitmap.Config.ARGB_8888;
            android.graphics.Bitmap base = android.graphics.Bitmap.createBitmap(width, height, config);
            Canvas art = new Canvas(base);
            RectF frame = new RectF(pad, pad, pad + w, pad + h);
            boolean portrait = artistWave(slot.item) || "artist".equals(slot.item.type);
            float corner = portrait ? Math.min(w, h) / 2 : "station".equals(slot.item.type) ? 0 : 18 * sample;
            Path clip = new Path();
            clip.addRoundRect(frame, corner, corner, Path.Direction.CW);
            art.clipPath(clip);
            float factor = Math.max(w / Math.max(1, source.getIntrinsicWidth()),
                    h / Math.max(1, source.getIntrinsicHeight()));
            float halfW = source.getIntrinsicWidth() * factor / 2, halfH = source.getIntrinsicHeight() * factor / 2;
            source.setBounds(Math.round(frame.centerX() - halfW), Math.round(frame.centerY() - halfH),
                    Math.round(frame.centerX() + halfW), Math.round(frame.centerY() + halfH));
            source.draw(art);

            android.graphics.Bitmap horizontal = android.graphics.Bitmap.createBitmap(width, height, config);
            android.graphics.Bitmap output = android.graphics.Bitmap.createBitmap(width, height, config);
            Canvas across = new Canvas(horizontal), down = new Canvas(output);
            float sigma = 40 * scale * sample;
            int radius = (int) Math.ceil(3 * sigma);
            double[] weights = new double[2 * radius + 1];
            double total = 0;
            for (int dx = -radius; dx <= radius; dx++) {
                double weight = Math.exp(-dx * dx / (2 * sigma * sigma));
                total += weight;
                weights[dx + radius] = weight;
            }
            Paint sum = new Paint();
            sum.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD));
            for (int axis = 0; axis < 2; axis++) {
                double cumulative = 0;
                for (int dx = -radius; dx <= radius; dx++) {
                    int previous = (int) Math.round(255 * cumulative / total);
                    cumulative += weights[dx + radius];
                    int alpha = (int) Math.round(255 * cumulative / total) - previous;
                    if (alpha == 0) continue;
                    sum.setAlpha(alpha);
                    if (axis == 0) across.drawBitmap(base, dx, 0, sum);
                    else down.drawBitmap(horizontal, 0, dx, sum);
                }
            }
            base.recycle();
            horizontal.recycle();
            return output;
        }

        private void addPage(PromoSlot slot) {
            Catalog.Item item = slot.item;
            boolean center = slot.offset == 0;
            boolean circle = "artist".equals(item.type) || artistWave(item);
            boolean petal = "station".equals(item.type) && !artistWave(item)
                    || HomeFixture.waveArtwork(host, item) != null;
            FrameLayout card = new FrameLayout(host);
            slot.card = card;
            if (center) card.setId(R.id.promo_center_art);
            boolean book = "book".equals(item.type);
            float corner = circle ? slot.width / 2 : 18;
            if (!petal && !book) {
                card.setBackground(rounded(PANEL, corner));
                card.setClipToOutline(true);
            }
            View cover = promoArtwork(slot, petal);
            if (petal) {
                card.setClipChildren(false);
                slot.waveArt = cover;
            }
            if (center && HomeFixture.CREAM_SODA.equals(item.id)) {
                cover.setId(R.id.promo_reference_cream_soda);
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
            card.setFocusable(center);
            card.setImportantForAccessibility(center ? IMPORTANT_FOR_ACCESSIBILITY_YES
                    : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            card.setOnClickListener(view -> {
                if (settle != null) return;
                if (center) {
                    area.intro = false;
                    if ("track".equals(item.type)) host.playSearchResult(item, area.deck);
                    else if ("station".equals(item.type)) host.openRecent(item);
                    else host.open(item);
                } else {
                    advance(Integer.signum(slot.offset));
                }
            });
            card.setOnLongClickListener(center ? view -> {
                boolean saved = host.toggleSaved(saveTarget(item));
                view.announceForAccessibility(saved ? "Сохранено в «Моё»" : "Удалено из «Моё»");
                return true;
            } : null);
            card.setCameraDistance(host.dp(slot.width * (1f / .6f + 2f)));
            LayoutParams layout = new LayoutParams(host.dp(slot.width), host.dp(slot.height),
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            layout.topMargin = centerY - layout.height / 2;
            addView(card, layout);
        }

        private View promoArtwork(PromoSlot slot, boolean petal) {
            Catalog.Item item = slot.item;
            if (HomeFixture.AM.equals(item.id) && slot.offset < 0) {
                Drawable fallback = HomeFixture.amFallback(host);
                if (fallback != null) {
                    FrameLayout cover = new FrameLayout(host);
                    cover.setBackgroundColor(0xff0d1618);
                    ImageView fragment = new ImageView(host);
                    fragment.setScaleType(ImageView.ScaleType.FIT_XY);
                    fragment.setImageDrawable(fallback);
                    LayoutParams fragmentLayout = new LayoutParams(host.dp(slot.width * .63f),
                            host.dp(slot.height * .62f), Gravity.RIGHT | Gravity.CENTER_VERTICAL);
                    cover.addView(fragment, fragmentLayout);
                    return cover;
                }
            }
            String key = promoAsset(item);
            ImageView image = new ImageView(host);
            image.setScaleType(petal ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
            Drawable original = HomeFixture.waveArtwork(host, item);
            if (original == null) original = IosAssets.image(host, key, host.dp(slot.height));
            image.setImageDrawable(original);
            if (original != null) return image;
            return host.art(item, 0);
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
            if (movie(item) || "book".equals(item.type)) {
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
            } else if (album || artist || station || track) {
                LinearLayout caption = column();
                if (station && artistWave(item)) caption.addView(promoCaption("Моя волна в стиле", MUTED, true));
                caption.addView(promoCaption(item.title, TEXT, !album));
                if (album || track) caption.addView(promoCaption(item.subtitle, MUTED, false));
                if (station && !artistWave(item)) caption.addView(promoCaption("Моя волна", MUTED, true));
                LayoutParams lp = new LayoutParams(host.dp(width), WRAP, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                lp.topMargin = bottom + host.dp(8);
                detail.addView(album ? withAlbumArtist(item, caption) : caption, lp);
            }

            if (album && !area.intro && !host.isDemoMode()) {
                TextView badge = label("Новое", 13, TEXT, true);
                badge.setGravity(Gravity.CENTER);
                badge.setBackground(rounded(0x80333333, 6));
                LayoutParams lp = new LayoutParams(host.dp(53.34f), host.dp(20), Gravity.TOP | Gravity.LEFT);
                lp.leftMargin = inset + host.dp(8);
                lp.topMargin = top + host.dp(8);
                detail.addView(badge, lp);
            }

            if (prefs.getBoolean("like:" + item.key(), false) || host.isSaved(saveTarget(item))) return;
            LinearLayout controls = row();
            controls.setGravity(Gravity.CENTER_VERTICAL);
            ImageView dismiss = reaction("promoDislike", "Не рекомендовать");
            dismiss.setOnClickListener(view -> area.dismissCurrent());
            controls.addView(dismiss, new LinearLayout.LayoutParams(host.dp(40), host.dp(40)));
            LinearLayout.LayoutParams likeLayout = new LinearLayout.LayoutParams(WRAP, host.dp(40));
            likeLayout.leftMargin = host.dp(6);
            boolean saves = presentation.getBoolean("promoSaveV2Enabled", true);
            String iconKey = HomePolicy.reactionIcon(item.type, saves);
            String title = saves ? "Сохранить" : "Рекомендовать";
            String accessibleTitle = saves ? "Сохранить в «Моё»" : title;
            if (area.intro && viewportDp >= 324) {
                LinearLayout capsule = row();
                capsule.setId(R.id.promo_save_reaction);
                capsule.setGravity(Gravity.CENTER_VERTICAL);
                capsule.setPadding(host.dp(16), 0, host.dp(20), 0);
                capsule.setBackground(rounded(0x25ffffff, 20));
                capsule.setForeground(ripple());
                ImageView icon = asset(iconKey, ImageView.ScaleType.FIT_CENTER);
                icon.setColorFilter(TEXT);
                capsule.addView(icon, new LinearLayout.LayoutParams(host.dp(20), host.dp(20)));
                TextView text = label(title, 15, TEXT, true);
                text.setSingleLine(true);
                LinearLayout.LayoutParams textLayout = new LinearLayout.LayoutParams(WRAP, WRAP);
                textLayout.leftMargin = host.dp(6);
                capsule.addView(text, textLayout);
                capsule.setContentDescription(accessibleTitle);
                suppressChildAccessibility(icon, text);
                capsule.setFocusable(true);
                capsule.setOnClickListener(area::like);
                controls.addView(capsule, likeLayout);
            } else {
                ImageView like = reaction(iconKey, accessibleTitle);
                like.setId(R.id.promo_save_reaction);
                likeLayout.width = host.dp(40);
                like.setOnClickListener(area::like);
                controls.addView(like, likeLayout);
            }
            LayoutParams controlsLayout = new LayoutParams(WRAP, WRAP, Gravity.TOP | Gravity.RIGHT);
            controlsLayout.rightMargin = Math.max(host.dp(8), inset + (station ? 0 : host.dp(8)));
            controlsLayout.topMargin = Math.max(0, top - host.dp(station ? 48 : artist ? 0 : 20));
            detail.addView(controls, controlsLayout);
        }

        private View withAlbumArtist(Catalog.Item album, View caption) {
            String id = album.relatedId.replace("dz-", "");
            if (!id.matches("[0-9]+")) return caption;
            Catalog.Item artist = new Catalog.Item("dz-" + id, "artist", album.subtitle, "", "",
                    "", "", "https://www.deezer.com/artist/" + id);
            LinearLayout body = row();
            body.setGravity(Gravity.CENTER_VERTICAL);
            ImageView avatar = asset(IosAssets.artworkKey(artist), ImageView.ScaleType.CENTER_CROP);
            if (avatar.getDrawable() != null) {
                avatar.setBackground(rounded(PANEL, 20));
                avatar.setClipToOutline(true);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(host.dp(40), host.dp(40));
                lp.rightMargin = host.dp(8);
                body.addView(avatar, lp);
            }
            body.addView(caption, new LinearLayout.LayoutParams(0, WRAP, 1));
            body.setContentDescription(album.subtitle);
            body.setFocusable(true);
            body.setOnClickListener(view -> {
                if (settle == null && !dragging) host.open(artist);
            });
            return body;
        }

        private ImageView reaction(String assetKey, String text) {
            ImageView button = asset(assetKey, ImageView.ScaleType.FIT_CENTER);
            button.setColorFilter(TEXT);
            GradientDrawable buttonSurface = rounded(0x1affffff, 20);
            buttonSurface.setStroke(Math.max(1, host.dp(.66f)), 0x10ffffff);
            button.setBackground(buttonSurface);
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
            final int offset;
            final float width;
            final float height;
            final float sideRatio;
            final float centerTilt;
            final float sideTilt;
            View card;
            View glow;
            View waveArt;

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
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent event) {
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
            if (area.size() < 2 || settle != null) return;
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
                slot.card.setTranslationX(slotX(slot.offset, relativePage));
                slot.card.setTranslationY(host.dp((11 + sideOffset) * scale) * progress);
                float drawScale = 1 + (slot.sideRatio - 1) * progress;
                slot.card.setScaleX(drawScale);
                slot.card.setScaleY(drawScale);
                slot.card.setRotation(upright ? sideAngle * progress * Math.signum(p)
                        : -(slot.centerTilt + (slot.sideTilt - slot.centerTilt) * progress)
                        * (float) Math.cos(Math.PI * p));
                if (motion) {
                    slot.card.setRotationX(4 * progress);
                    slot.card.setRotationY(-20 * (float) Math.sin(Math.max(-1, Math.min(1, p)) * Math.PI / 2));
                } else {
                    slot.card.setRotationX(0);
                    slot.card.setRotationY(0);
                }
                slot.card.setAlpha(1 - smooth((Math.abs(p) - visibleCount / 2 - .25f) * 4));
                if (slot.glow != null) slot.glow.setAlpha(.5f * Math.max(0, 1f - Math.abs(p)));
            }
            detail.setAlpha(Math.max(0, 1f - Math.abs(relativePage) * 5));
        }

        private float slotX(int slot, float page) {
            if (viewportDp <= 402) return (slot - page) * step;
            int lower = (int) Math.floor(page);
            float t = smooth(page - lower);
            return getResources().getDisplayMetrics().density *
                    (snappedX(slot, lower) * (1 - t) + snappedX(slot, lower + 1) * t);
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
            stopStationMotion();
            cancelSettle();
            super.onDetachedFromWindow();
        }
    }

    private String promoSynopsis(Catalog.Item item) {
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
        return item.id.startsWith("artist-wave-");
    }

    private String promoAsset(Catalog.Item item) {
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

    private void addFavorites(LinearLayout feed) {
        feed.addView(sectionHeader("Моё избранное", false, null));
        LinearLayout shortcuts = row();
        shortcuts.setPadding(host.dp(16), 0, host.dp(16), host.dp(8));
        String[] titles = {"Кино", "Музыка", "Книги"};
        String[] kinds = {"movie", "music", "book"};
        String[] suffixes = {"Movie", "Music", "Book"};
        float[] glowWidths = {243.422f, 240.033f, 220.755f};
        float[] glowHeights = {143f, 121.817f, 143.446f};
        float[] glowCenterY = {100.658f, 100.033f, 95.028f};
        float[] glowShift = {3.155f, -6.014f, 1.229f};
        float[] glowTilt = {-172.59f, 177.25f, -176.92f};
        for (int index = 0; index < titles.length; index++) {
            FrameLayout button = new FrameLayout(host);
            GradientDrawable shape = rounded(0x14ffffff, 32);
            shape.setStroke(Math.max(1, host.dp(.66f)), 0x1affffff);
            button.setBackground(shape);
            button.setClipToOutline(true);
            button.setContentDescription(titles[index]);
            button.setFocusable(true);
            button.setForeground(ripple());
            ImageView glow = asset("shelfGlow" + suffixes[index], ImageView.ScaleType.FIT_XY);
            LayoutParams glowBounds = new LayoutParams(host.dp(glowWidths[index]), host.dp(glowHeights[index]),
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            glowBounds.topMargin = host.dp(glowCenterY[index] - glowHeights[index] / 2);
            glow.setTranslationX(host.dp(glowShift[index]));
            glow.setRotation(glowTilt[index]);
            glow.setScaleY(-1);
            button.addView(glow, glowBounds);
            ImageView icon = asset("shelfFavorite" + suffixes[index], ImageView.ScaleType.FIT_CENTER);
            LayoutParams iconBounds = new LayoutParams(host.dp(24), host.dp(24),
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            iconBounds.topMargin = host.dp(19);
            button.addView(icon, iconBounds);
            TextView title = label(titles[index], 13, TEXT, false);
            title.setGravity(Gravity.CENTER_HORIZONTAL);
            LayoutParams titleBounds = new LayoutParams(MATCH, WRAP, Gravity.TOP);
            titleBounds.topMargin = host.dp(55);
            button.addView(title, titleBounds);
            suppressChildAccessibility(glow, icon, title);
            String kind = kinds[index];
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, host.dp(94), 1f);
            lp.setMarginEnd(index < titles.length - 1 ? host.dp(8) : 0);
            shortcuts.addView(button, lp);
            button.setOnClickListener(view -> host.showCollection(kind));
        }
        feed.addView(shortcuts, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    private void addShelf(LinearLayout feed, String title, List<Catalog.Item> items,
                          int tab, boolean ranked) {
        if (items.isEmpty()) return;
        LinearLayout.LayoutParams headerLayout = new LinearLayout.LayoutParams(MATCH, WRAP);
        if (!ranked && tab == 2) headerLayout.topMargin = host.dp(24 - presentation.getInt("shelfLift", 32));
        feed.addView(sectionHeader(title, ranked, () -> host.showTab(tab)), headerLayout);
        HorizontalScrollView scroller = horizontal();
        scroller.setPadding(0, 0, 0, host.dp(8));
        LinearLayout strip = row();
        strip.setClipChildren(false);
        strip.setPadding(host.dp(16), 0, host.dp(16), 0);
        int viewport = Math.min(1100, getResources().getConfiguration().screenWidthDp);
        int baseline = tab == 3 ? 136 : tab == 1 ? 173 : 148;
        float width = tab == 1 ? IosContentLayout.mediumMusicCard(viewport)
                : Math.min(224, Math.max(80, baseline + (viewport - 402) / 2f));
        float scale = width / baseline;
        List<Catalog.Item> display = new ArrayList<>(items);
        if (ranked && !host.isDemoMode()) display.sort(Comparator.comparingDouble((Catalog.Item item) -> item.authority).reversed());
        int count = Math.min(display.size(), ranked ? 10 : 6);
        for (int index = 0; index < count; index++) {
            Catalog.Item item = display.get(index);
            boolean poster = isPoster(item);
            LinearLayout tile = column();
            tile.setClipChildren(false);
            int height = host.dp(poster ? width * 1.5f : width);
            int lead = ranked ? host.dp(48 * scale) : 0;
            tile.setPadding(lead, 0, 0, 0);
            boolean circle = "artist".equals(item.type);
            View cover = artTile(item, circle ? width / 2 : 12);
            FrameLayout artwork = new FrameLayout(host);
            artwork.setClipChildren(false);
            if (tab == 1 && IosShelfUi.music(item)) {
                artwork.addView(new MusicCardView(host, cover, item.title, item.subtitle, circle,
                        MusicCardView.Size.MEDIUM), new LayoutParams(MATCH, WRAP));
                tile.addView(artwork, new LinearLayout.LayoutParams(MATCH, WRAP));
            } else {
                artwork.addView(cover, new LayoutParams(MATCH, MATCH));
                tile.addView(artwork, new LinearLayout.LayoutParams(MATCH, height));
                TextView name = label(item.title, 13, TEXT, false);
                name.setMaxLines(ranked && tab == 2 ? 1 : 2);
                name.setEllipsize(TextUtils.TruncateAt.END);
                name.setPadding(0, host.dp(8), host.dp(8), 0);
                tile.addView(name, new LinearLayout.LayoutParams(MATCH, WRAP));
                name.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                if (tab == 3 && !item.subtitle.isEmpty()) {
                    TextView author = label(item.subtitle, 13, MUTED, false);
                    author.setMaxLines(1);
                    author.setEllipsize(TextUtils.TruncateAt.END);
                    author.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
                    tile.addView(author, new LinearLayout.LayoutParams(MATCH, WRAP));
                }
            }
            if (ranked) {
                ImageView place = asset("topRank" + (index + 1), ImageView.ScaleType.FIT_CENTER);
                LayoutParams rankBox = new LayoutParams(host.dp(152 * scale), host.dp(152 * scale),
                        Gravity.TOP | Gravity.LEFT);
                rankBox.leftMargin = host.dp(-93 * scale);
                rankBox.topMargin = height / 2 - host.dp(77 * scale);
                artwork.addView(place, rankBox);
            }
            artwork.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            tile.setContentDescription(ranked ? (index + 1) + ". " + item.title : item.title);
            tile.setFocusable(true);
            tile.setForeground(ripple());
            tile.setOnClickListener(view -> {
                if ("track".equals(item.type)) host.playSearchResult(item, display);
                else host.open(item);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(host.dp(width) + lead, WRAP);
            lp.setMarginEnd(index == count - 1 ? 0 : host.dp(8));
            strip.addView(tile, lp);
        }
        scroller.addView(strip, new LayoutParams(WRAP, WRAP));
        feed.addView(scroller, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    private void addTracks(LinearLayout feed, List<Catalog.Item> items) {
        if (items.isEmpty()) return;
        List<Catalog.Item> tracks = items.subList(0, Math.min(12, items.size()));

        LinearLayout card = column();
        card.setPadding(0, host.dp(16), 0, host.dp(8));
        card.setBackground(rounded(0x14ffffff, 24));
        card.setClipToOutline(true);
        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(host.dp(16), 0, host.dp(16), host.dp(8));
        ImageView play = asset("iconPlay", ImageView.ScaleType.FIT_CENTER);
        play.setColorFilter(TEXT);
        play.setPadding(host.dp(10), host.dp(10), host.dp(10), host.dp(10));
        play.setBackground(rounded(0x14ffffff, 20));
        play.setContentDescription("Слушать «Популярная музыка»");
        play.setFocusable(true);
        play.setOnClickListener(view -> host.playSearchResult(tracks.get(0), tracks));
        header.addView(play, new LinearLayout.LayoutParams(host.dp(40), host.dp(40)));
        TextView heading = label("Популярная музыка", 24, TEXT, true);
        heading.setTypeface(IosAssets.display(host, true));
        LinearLayout.LayoutParams headingLayout = new LinearLayout.LayoutParams(WRAP, WRAP);
        headingLayout.leftMargin = host.dp(8);
        header.addView(heading, headingLayout);
        card.addView(header);

        HorizontalScrollView scroller = horizontal();
        LinearLayout columns = row();
        int columnWidth = Math.max(224, Math.min(492, getResources().getConfiguration().screenWidthDp - 32));
        for (int start = 0; start < tracks.size(); start += 3) {
            LinearLayout column = column();
            for (int index = start; index < Math.min(start + 3, tracks.size()); index++) {
                Catalog.Item item = tracks.get(index);
                LinearLayout entry = row();
                entry.setGravity(Gravity.CENTER_VERTICAL);
                entry.setMinimumHeight(host.dp(64));
                entry.setPadding(host.dp(16), host.dp(4), host.dp(16), host.dp(4));
                entry.addView(artTile(item, 8), new LinearLayout.LayoutParams(host.dp(48), host.dp(48)));
                LinearLayout info = column();
                info.setPadding(host.dp(8), 0, 0, 0);
                info.addView(label(item.title, 15, TEXT, false));
                if (!item.subtitle.isEmpty()) info.addView(label(item.subtitle, 13, MUTED, false));
                entry.addView(info, new LinearLayout.LayoutParams(0, WRAP, 1));
                suppressChildAccessibility(entry.getChildAt(0), info);
                entry.setContentDescription("Слушать " + item.title);
                entry.setOnClickListener(view -> host.playSearchResult(item, tracks));
                entry.setFocusable(true);
                entry.setForeground(ripple());
                column.addView(entry, new LinearLayout.LayoutParams(MATCH, WRAP));
            }
            columns.addView(column, new LinearLayout.LayoutParams(host.dp(columnWidth), WRAP));
        }
        scroller.addView(columns, new LayoutParams(WRAP, WRAP));
        card.addView(scroller);
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(MATCH, WRAP);
        layout.setMargins(host.dp(16), host.dp(8), host.dp(16), host.dp(8));
        feed.addView(card, layout);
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
        return "book".equals(item.type) || "movie".equals(item.type) || "series".equals(item.type);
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

    private LinearLayout sectionHeader(String text, boolean ranked, Runnable onOpen) {
        int tint = ranked ? 0xffe2bce8 : TEXT;
        LinearLayout header = row();
        header.setPadding(host.dp(16), host.dp(24), host.dp(16), host.dp(12));
        header.setGravity(Gravity.CENTER_VERTICAL);
        if (ranked) {
            ImageView top = asset("iconTopTen", ImageView.ScaleType.FIT_CENTER);
            top.setColorFilter(tint);
            LinearLayout.LayoutParams iconLayout = new LinearLayout.LayoutParams(host.dp(16), host.dp(16));
            iconLayout.rightMargin = host.dp(4);
            header.addView(top, iconLayout);
            suppressChildAccessibility(top);
        }
        TextView name = label(text, 20, tint, true);
        name.setTypeface(IosAssets.display(host, true));
        if (Build.VERSION.SDK_INT >= 28) name.setAccessibilityHeading(true);
        name.setMinHeight(host.dp(24));
        name.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(name, new LinearLayout.LayoutParams(WRAP, WRAP));
        if (onOpen != null) {
            if (!ranked) {
                ImageView chevron = asset("iconDropleft", ImageView.ScaleType.FIT_CENTER);
                chevron.setScaleX(-1);
                chevron.setTranslationY(host.dp(2));
                chevron.setColorFilter(0x80ffffff);
                LinearLayout.LayoutParams iconLayout = new LinearLayout.LayoutParams(host.dp(20), host.dp(20));
                iconLayout.leftMargin = host.dp(4);
                header.addView(chevron, iconLayout);
                suppressChildAccessibility(chevron);
            }
            header.setContentDescription(text);
            name.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            header.setFocusable(true);
            header.setOnClickListener(view -> onOpen.run());
            header.setForeground(ripple());
        }
        return header;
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
