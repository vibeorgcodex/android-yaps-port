package org.vibeorg.yaps;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.animation.OvershootInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.DoubleSupplier;
import java.util.function.IntConsumer;

/** Native rendering of AppTab, BottomChrome, and the inactive/playing ActionBar modes. */
final class BottomChromeView extends FrameLayout {
    static final int BAR_HEIGHT = 60;
    static final int TAB_HEIGHT = 66;
    static final int GAP = 4;
    static final int DROP = 4;
    static final int HORIZONTAL_MARGIN = 24;
    static final String[] TITLES = {"Главная", "Музыка", "Кинопоиск", "Книги", "Моё"};
    private static final int[] TAB_IDS = {
            R.id.tab_home, R.id.tab_music, R.id.tab_cinema, R.id.tab_books, R.id.tab_collection
    };
    private static final String[] GLYPHS = {
            "tabGlyphPlus", "tabGlyphMusic", "tabGlyphKinopoisk", "tabGlyphBooks", "tabGlyphCollection"
    };
    private static final String[] LUMEN_PHRASES = {"Обсудить кино…", "Посоветовать музыку…", "Найти книгу…"};
    private static final String[] PHRASES = {"Найти…", "Посмотреть…", "Почитать…", "Послушать…"};
    private static final float[][] GLYPH_BOUNDS = {
            {7.468f, 0, 32.532f, 31.249f}, {3.75f, 3.75f, 32.5f, 32.5f},
            {11.25f, 5.625f, 28.75f, 28.75f}, {0, 7.5f, 28.75f, 32.5f}, {4, 4, 32, 32}
    };
    private static final int[] ACTIVE_GRADIENT = {
            IosAccentDrawable.palette(0xffe269e1), IosAccentDrawable.palette(0xff893bba),
            IosAccentDrawable.palette(0xfff1afe0)
    };
    private static final int[] IDLE_GRADIENT = {0x73ffffff, 0x39ffffff};

    private final MainActivity host;
    private final LinearLayout action;
    private final LinearLayout chromeColumn;
    private final TabRow tabs;
    private final View underlay;
    private final BackdropSource backdrop;
    private final DoubleSupplier progress;
    private final TabButton[] tabButtons = new TabButton[TITLES.length];
    private Catalog.Item playback;
    private boolean playing;
    private boolean musicExpanded;
    private ValueAnimator widthAnimation;
    private boolean saved;
    private TextView placeholder;
    private int phrase;
    private String[] phrases = PHRASES;
    private FrameLayout mini;
    private Catalog.Item peekItem;
    private final Runnable rotatePlaceholder = new Runnable() {
        @Override public void run() {
            if (!isAttachedToWindow() || getWindowVisibility() != VISIBLE || getVisibility() != VISIBLE) {
                return;
            }
            TextView label = placeholder;
            if (label != null) {
                phrase = (phrase + 1) % phrases.length;
                if (ValueAnimator.areAnimatorsEnabled()) {
                    String next = phrases[phrase];
                    label.animate().alpha(0).translationY(host.dp(4)).setStartDelay(0).setDuration(260)
                            .setInterpolator(new android.view.animation.PathInterpolator(.4f, 0, .6f, 1))
                            .withEndAction(() -> {
                                if (label != placeholder || !label.isAttachedToWindow()) return;
                                label.setText(next);
                                label.setTranslationY(-host.dp(4));
                                label.animate().alpha(1).translationY(0).setStartDelay(100).setDuration(360)
                                        .setInterpolator(new android.view.animation.PathInterpolator(.23f, 1, .32f, 1)).start();
                            }).start();
                } else {
                    label.setText(phrases[phrase]);
                }
            }
            postDelayed(this, 4_000);
        }
    };

    BottomChromeView(MainActivity host, BackdropSource backdrop, IntConsumer select, DoubleSupplier progress) {
        super(host);
        this.host = host;
        this.progress = progress;
        this.backdrop = backdrop;
        setId(R.id.bottom_chrome);
        setClipChildren(false);
        setClipToPadding(false);

        underlay = new View(host);
        underlay.setId(R.id.tab_bar_gradient);
        underlay.setBackground(ChromeFade.gradient(Color.BLACK, false));
        underlay.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(underlay, new LayoutParams(-1, host.dp(BAR_HEIGHT + TAB_HEIGHT + GAP + ChromeFade.BOTTOM_TAIL_DP), Gravity.BOTTOM));
        chromeColumn = new LinearLayout(host);
        chromeColumn.setOrientation(LinearLayout.VERTICAL);
        chromeColumn.setLayoutDirection(LAYOUT_DIRECTION_LTR);
        chromeColumn.setClipChildren(false);
        chromeColumn.setClipToPadding(false);
        addView(chromeColumn, new LayoutParams(-1, -2, Gravity.BOTTOM));

        action = new ActionRow();
        action.setId(R.id.action_bar);
        action.setClipChildren(false);
        action.setGravity(Gravity.CENTER_VERTICAL);
        action.setPadding(host.dp(24), 0, host.dp(24), 0);
        chromeColumn.addView(action, new LinearLayout.LayoutParams(-1, host.dp(BAR_HEIGHT)));
        tabs = new TabRow(host);
        tabs.setId(R.id.tab_bar);
        LinearLayout.LayoutParams tabParams = new LinearLayout.LayoutParams(-1, host.dp(TAB_HEIGHT));
        tabParams.topMargin = host.dp(GAP);
        chromeColumn.addView(tabs, tabParams);
        for (int i = 0; i < TITLES.length; i++) {
            int index = i;
            TabButton button = new TabButton(i);
            button.setId(TAB_IDS[i]);
            button.setContentDescription(TITLES[i]);
            button.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                select.accept(index);
            });
            tabs.addView(button);
            tabButtons[i] = button;
        }
        setTab(0);
        renderAction();
    }

    void setSafeBottom(int inset) {
        int bottom = Math.max(0, inset - host.dp(DROP));
        if (bottom != chromeColumn.getPaddingBottom()) {
            chromeColumn.setPadding(0, 0, 0, bottom);
            ViewGroup.LayoutParams frame = underlay.getLayoutParams();
            frame.height = bottom + host.dp(BAR_HEIGHT + TAB_HEIGHT + GAP + ChromeFade.BOTTOM_TAIL_DP);
            underlay.setLayoutParams(frame);
        }
    }

    void setTab(int index) {
        for (int i = 0; i < tabButtons.length; i++) tabButtons[i].activate(i == index);
    }

    void showPeek(Catalog.Item item) {
        peekItem = item;
        tabButtons[4].updatePeek();
        postDelayed(() -> {
            if (peekItem != item) return;
            peekItem = null;
            tabButtons[4].updatePeek();
        }, 2_200);
    }

    void setPlayback(Catalog.Item item, boolean playing, boolean saved) {
        boolean changed = playback != item || this.playing != playing || this.saved != saved;
        playback = item;
        this.playing = playing;
        this.saved = saved;
        if (changed) renderAction();
    }

    Catalog.Item musicItem() { return playback; }

    void beginSearch() {
        FrameLayout outgoing = mini;
        FrameLayout root = host.overlayRoot();
        if (outgoing == null || !outgoing.isShown() || outgoing.getWidth() == 0 || !ValueAnimator.areAnimatorsEnabled()) {
            setMusicExpanded(false);
            return;
        }
        if (widthAnimation != null) widthAnimation.cancel();
        int[] point = new int[2], origin = new int[2];
        outgoing.getLocationInWindow(point);
        root.getLocationInWindow(origin);
        int x = point[0] - origin[0], y = point[1] - origin[1];
        int width = outgoing.getWidth(), height = outgoing.getHeight();
        root.getOverlay().add(outgoing);
        outgoing.layout(x, y, x + width, y + height);
        // The focused field replaces the row. Its outgoing sibling keeps its real artwork and
        // moves beyond the trailing edge while the overlay and keyboard appear.
        outgoing.animate().translationX(root.getWidth() - x + host.dp(8)).alpha(0)
                .setInterpolator(new DecelerateInterpolator()).setDuration(320)
                .withEndAction(() -> root.getOverlay().remove(outgoing)).start();
        musicExpanded = false;
        renderAction();
    }

    void setMusicExpanded(boolean expanded) {
        if (musicExpanded == expanded) return;
        int from = action.getChildCount() == 0 ? 0 : action.getChildAt(0).getWidth();
        int compact = host.dp(BAR_HEIGHT);
        int available = action.getWidth() - action.getPaddingLeft() - action.getPaddingRight() - host.dp(8);
        musicExpanded = expanded;
        renderAction();
        if (action.getChildCount() != 2 || from <= 0 || available <= compact * 2
                || !ValueAnimator.areAnimatorsEnabled()) return;
        View finder = action.getChildAt(0);
        View chip = action.getChildAt(1);
        int to = expanded ? compact : available - compact;
        resizePill(finder, from);
        resizePill(chip, available - from);
        widthAnimation = ValueAnimator.ofInt(from, to);
        widthAnimation.setDuration(260);
        widthAnimation.setInterpolator(new DecelerateInterpolator());
        widthAnimation.addUpdateListener(anim -> {
            int width = (int) anim.getAnimatedValue();
            resizePill(finder, width);
            resizePill(chip, available - width);
        });
        widthAnimation.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (widthAnimation != animation) return;
                widthAnimation = null;
                setPillSize(finder, expanded ? compact : 0, expanded ? 0 : 1);
                setPillSize(chip, expanded ? 0 : compact, expanded ? 1 : 0);
            }
        });
        widthAnimation.start();
    }

    private static void resizePill(View pill, int width) { setPillSize(pill, width, 0); }

    private static void setPillSize(View pill, int width, int weight) {
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) pill.getLayoutParams();
        params.width = width;
        params.weight = weight;
        pill.setLayoutParams(params);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        schedulePlaceholder();
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(rotatePlaceholder);
        super.onDetachedFromWindow();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (host != null) schedulePlaceholder();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (host != null) schedulePlaceholder();
    }

    private void schedulePlaceholder() {
        removeCallbacks(rotatePlaceholder);
        if (getWindowVisibility() == VISIBLE && getVisibility() == VISIBLE) {
            postDelayed(rotatePlaceholder, 4_000);
        }
    }

    void refreshSearchAppearance() { renderAction(); }

    static LinearLayout searchField(MainActivity host, boolean lumen, boolean focused) {
        IosShelfUi ui = new IosShelfUi(host);
        LinearLayout field = ui.row();
        field.setPadding(ui.dp(18), 0, ui.dp(18), 0);
        field.setBackground(ui.glass());
        field.setClipToOutline(true);
        addSearchGlyph(host, field, lumen, focused ? 0x99ffffff : 0x80ffffff);
        return field;
    }

    private static void addSearchGlyph(MainActivity host, LinearLayout field, boolean lumen, int tint) {
        IosShelfUi ui = new IosShelfUi(host);
        if (!lumen) {
            field.addView(ui.icon("iconSearch", null, 24, 24, tint, null));
            return;
        }
        field.setClipToPadding(false);
        field.setClipToOutline(true);
        FrameLayout box = new FrameLayout(host);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        ImageView glow = new ImageView(host);
        glow.setScaleType(ImageView.ScaleType.FIT_XY);
        IosAssets.apply(glow, "lumenSearchGlow");
        glow.setRotation(-9.69f);
        glow.setTranslationX(ui.dp(34.2f));
        glow.setTranslationY(ui.dp(-3.6f));
        box.addView(glow, new LayoutParams(ui.dp(364.687f), ui.dp(208.933f), Gravity.CENTER));
        ImageView portrait = new ImageView(host);
        IosAssets.apply(portrait, "lumenHeadPoster");
        box.addView(portrait, new LayoutParams(ui.dp(60), ui.dp(60), Gravity.CENTER));
        field.addView(box, new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)));
    }

    private void renderAction() {
        if (widthAnimation != null) {
            widthAnimation.cancel();
            widthAnimation = null;
        }
        if (placeholder != null) placeholder.animate().cancel();
        action.removeAllViews();
        placeholder = null;
        mini = null;
        boolean audio = playback != null;
        boolean lumen = DeveloperMenuView.settings(host).getBoolean("lumenInSearch", false);
        LinearLayout finder = searchField(host, lumen, false);
        finder.setId(R.id.search_button);
        finder.setContentDescription("Поиск");
        bindFrost(finder, (Glass) finder.getBackground());
        phrases = lumen ? LUMEN_PHRASES : PHRASES;
        phrase %= phrases.length;
        if (!audio || !musicExpanded) {
            placeholder = text(phrases[phrase], 18, 0x4dffffff, true);
            placeholder.setSingleLine(true);
            placeholder.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0, -2, 1);
            textParams.leftMargin = host.dp(lumen ? 12 : 8);
            finder.addView(placeholder, textParams);
        }
        finder.setOnClickListener(v -> host.showChromeSearch());
        LinearLayout.LayoutParams finderParams = audio && musicExpanded
                ? new LinearLayout.LayoutParams(host.dp(BAR_HEIGHT), -1)
                : new LinearLayout.LayoutParams(0, -1, 1);
        action.addView(finder, finderParams);
        if (audio) addActionChild(makeMini(), musicExpanded ? 0 : host.dp(BAR_HEIGHT), musicExpanded ? 1 : 0);
    }

    private void bindFrost(View target, Glass glass) {
        backdrop.bind(target, glass);
    }

    private void addActionChild(View view, int width, int weight) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, -1, weight);
        params.leftMargin = host.dp(8);
        action.addView(view, params);
    }

    private View makeMini() {
        MusicPill pager = musicExpanded && "track".equals(playback.type) ? new MusicPill() : null;
        mini = pager == null ? new FrameLayout(host) : pager;
        mini.setId(R.id.mini_player);
        bindFrost(mini, new Glass(host, 32, .08f, .67f));
        mini.setClipToOutline(true);
        mini.addView(new ProgressView(host), new LayoutParams(-1, -1));
        LinearLayout row = new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(host.dp(4), 0, host.dp(musicExpanded ? 6 : 4), 0);
        mini.addView(row, new LayoutParams(-1, -1));
        FrameLayout pages = new FrameLayout(host);
        View current = trackFace(playback, musicExpanded);
        pages.addView(current, new LayoutParams(-1, -1));
        row.addView(pages, new LinearLayout.LayoutParams(0, -1, 1));
        if (pager != null) {
            pager.pages = pages;
            pager.current = current;
        }
        if (musicExpanded) {
            row.addView(transport(saved ? "iconLiked" : "iconLove",
                    saved ? "Убрать из любимых" : "Нравится", () -> host.toggleChromeSaved(playback)),
                    new LinearLayout.LayoutParams(host.dp(42), -1));
            row.addView(transport(playing ? "iconPause" : "iconPlay",
                    playing ? "Пауза" : "Продолжить воспроизведение", host::toggleChromePlayer),
                    new LinearLayout.LayoutParams(host.dp(42), -1));
        }
        mini.setContentDescription((musicExpanded ? "Открыть плеер, " : "Развернуть мини-плеер, ") + playback.title);
        mini.setOnClickListener(v -> {
            if (musicExpanded) host.openChromePlayer();
            else { host.prepareChromeMusic(); setMusicExpanded(true); }
        });
        return mini;
    }

    private View trackFace(Catalog.Item item, boolean expanded) {
        LinearLayout lane = new LinearLayout(host);
        lane.setGravity(Gravity.CENTER_VERTICAL);
        lane.addView(host.art(item, 26), new LinearLayout.LayoutParams(host.dp(52), host.dp(52)));
        if (!expanded) return lane;
        LinearLayout metadata = new LinearLayout(host);
        metadata.setOrientation(LinearLayout.VERTICAL);
        for (TextView line : new TextView[]{text(item.title, 13, Color.WHITE, false),
                text(item.subtitle, 13, 0x80ffffff, false)}) {
            line.setSingleLine(true);
            line.setEllipsize(TextUtils.TruncateAt.END);
            metadata.addView(line, new LinearLayout.LayoutParams(-1, host.dp(16)));
        }
        LinearLayout.LayoutParams content = new LinearLayout.LayoutParams(0, -2, 1);
        content.leftMargin = host.dp(8);
        lane.addView(metadata, content);
        return lane;
    }

    /** Own the upwards axis before either the search field or a nested transport button receives a click. */
    private final class ActionRow extends LinearLayout {
        private View target;
        private float startX, startY;
        private int axis;
        private boolean ticked;
        private VelocityTracker speed;

        ActionRow() { super(host); }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                finishDrag(false);
                for (int i = 0; i < getChildCount(); i++) {
                    View child = getChildAt(i);
                    if (event.getX() >= child.getLeft() && event.getX() < child.getRight()) {
                        target = child;
                        break;
                    }
                }
                if (target != null) {
                    startX = event.getRawX();
                    startY = event.getRawY();
                    speed = VelocityTracker.obtain();
                }
            }
            if (target == null) return super.dispatchTouchEvent(event);
            speed.addMovement(event);
            float travel = startY - event.getRawY();
            float horizontal = Math.abs(event.getRawX() - startX);
            if (action == MotionEvent.ACTION_MOVE && axis == 0 && Math.max(Math.abs(travel), horizontal) >= host.dp(8)) {
                axis = travel > horizontal ? 1 : -1;
                if (axis == 1) {
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                    target.animate().cancel();
                    target.setPivotX(target.getWidth() * .5f);
                    target.setPivotY(target.getHeight());
                }
            }
            if (axis == 1) {
                if (action == MotionEvent.ACTION_MOVE) {
                    float pull = Math.max(0, travel);
                    float progress = pull / (pull + host.dp(10 / .55f));
                    target.setScaleY(1 + progress * host.dp(10) / Math.max(1, target.getHeight()));
                    target.setScaleX(1 - progress * host.dp(16) / Math.max(1, target.getWidth()));
                    if (!ticked && travel >= host.dp(44)) {
                        target.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        ticked = true;
                    } else if (travel < host.dp(36)) ticked = false;
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    speed.computeCurrentVelocity(1000);
                    boolean trigger = action == MotionEvent.ACTION_UP && (travel >= host.dp(44)
                            || travel >= host.dp(16) && -speed.getYVelocity() > host.dp(500));
                    boolean search = target.getId() == R.id.search_button;
                    if (trigger && !ticked) target.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    finishDrag(true);
                    if (trigger) {
                        if (search) host.showChromeSearch();
                        else host.openChromePlayer();
                    }
                }
                return true;
            }
            boolean accepted = super.dispatchTouchEvent(event);
            if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) finishDrag(false);
            return accepted;
        }

        private void finishDrag(boolean animate) {
            if (speed != null) { speed.recycle(); speed = null; }
            if (target != null && axis == 1) {
                if (animate) target.animate().scaleX(1).scaleY(1).setDuration(280)
                        .setInterpolator(new OvershootInterpolator(1.1f)).start();
                else { target.setScaleX(1); target.setScaleY(1); }
            }
            axis = 0;
            ticked = false;
            target = null;
        }

        @Override protected void onDetachedFromWindow() {
            finishDrag(false);
            super.onDetachedFromWindow();
        }
    }

    private final class MusicPill extends TrackSwipeView {
        FrameLayout pages;
        View current, companion;
        int companionSide;

        MusicPill() { super(host); }
        @Override protected float pageWidth() { return pages.getWidth(); }
        @Override protected boolean canStep(int direction) { return host.chromeNeighbor(direction) != null; }
        @Override protected void step(int direction) { host.stepChromeTrack(direction); }

        @Override protected void drawOffset(float offset) {
            int side = offset < 0 ? 1 : offset > 0 ? -1 : 0;
            if (side != companionSide) {
                if (companion != null) pages.removeView(companion);
                Catalog.Item next = side == 0 ? null : host.chromeNeighbor(side);
                companion = next == null ? null : trackFace(next, true);
                if (companion != null) {
                    companion.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                    pages.addView(companion, new LayoutParams(-1, -1));
                }
                companionSide = side;
            }
            current.setTranslationX(offset * pageWidth());
            if (companion != null) companion.setTranslationX((offset + side) * pageWidth());
        }
    }

    private View transport(String asset, String label, Runnable run) {
        FrameLayout button = new FrameLayout(host);
        button.addView(icon(asset, Color.WHITE), new LayoutParams(host.dp(24), host.dp(24), Gravity.CENTER));
        button.setContentDescription(label);
        button.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            run.run();
        });
        return button;
    }

    private ImageView icon(String key, int tint) {
        ImageView icon = new ImageView(host);
        icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        IosAssets.apply(icon, key);
        icon.setColorFilter(tint);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return icon;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView text = new TextView(host);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setTypeface(IosAssets.text(host, bold));
        text.setIncludeFontPadding(false);
        return text;
    }

    private final class ProgressView extends View {
        private final Paint paint = new Paint();
        ProgressView(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            paint.setColor(0x0fffffff);
        }
        @Override protected void onDraw(Canvas canvas) {
            if (!musicExpanded) return;
            float fraction = (float) Math.max(0, Math.min(1, progress.getAsDouble()));
            canvas.drawRect(0, 0, getWidth() * fraction, getHeight(), paint);
            if (playing && isShown() && getWindowVisibility() == VISIBLE) postInvalidateDelayed(500);
        }
    }

    private final class TabRow extends ViewGroup {
        private final float[] centers = new float[TITLES.length];
        private final int[] edges = new int[TITLES.length + 1];
        TabRow(Context context) {
            super(context);
            setClipChildren(false);
            setClipToPadding(false);
        }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int height = MeasureSpec.getSize(heightSpec);
            // Space-between for five 60-point frames with 24-point margins. At widths below
            // 348 the margin contracts first, then the shadow frame centers fit the window.
            float frame = Math.min(host.dp(60), width / 5f);
            float margin = Math.min(host.dp(HORIZONTAL_MARGIN), (width - 5 * frame) / 2f);
            float step = (width - 2 * margin - frame) / 4f;
            for (int i = 0; i < centers.length; i++) centers[i] = margin + frame / 2 + i * step;
            edges[0] = 0;
            edges[5] = width;
            for (int i = 1; i < 5; i++) edges[i] = Math.round((centers[i - 1] + centers[i]) / 2);
            for (int i = 0; i < getChildCount(); i++) {
                TabButton button = (TabButton) getChildAt(i);
                button.center = centers[i] - edges[i];
                button.measure(MeasureSpec.makeMeasureSpec(edges[i + 1] - edges[i], MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
            }
            setMeasuredDimension(width, height);
        }
        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            for (int i = 0; i < getChildCount(); i++) {
                getChildAt(i).layout(edges[i], 0, edges[i + 1], bottom - top);
            }
        }
    }

    private final class TabButton extends FrameLayout {
        private final TabTile tile;
        private final TextView label;
        private FrameLayout peek;
        private float center;

        TabButton(int index) {
            super(host);
            setClipChildren(false);
            setClipToPadding(false);
            setFocusable(true);
            tile = new TabTile(index);
            addView(tile, new LayoutParams(host.dp(40), host.dp(40)));
            label = text(TITLES[index], 11, 0x66ffffff, false);
            label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            label.setGravity(Gravity.CENTER);
            label.setSingleLine(true);
            addView(label, new LayoutParams(host.dp(72), host.dp(14)));
            IosShelfUi.pressScale(tile, .92f);
            IosShelfUi.pressScale(this, .92f);
        }

        void activate(boolean active) {
            setSelected(active);
            tile.active = active;
            tile.invalidate();
            label.setTextColor(active ? Color.WHITE : 0x66ffffff);
        }

        void updatePeek() {
            if (peek != null) removeView(peek);
            peek = null;
            if (peekItem != null) {
                peek = new FrameLayout(host);
                tile.peeking = true;
                boolean tall = host.isVideo(peekItem) || "book".equals(peekItem.type);
                int width = host.dp(tall ? 20 : 24);
                int height = host.dp(tall ? 28 : 24);
                View image = "book".equals(peekItem.type) ? new BookFigure(host, host.art(peekItem, 0), 3)
                        : host.art(peekItem, "artist".equals(peekItem.type) ? 12 : 3);
                peek.addView(image,
                        new LayoutParams(width, height, Gravity.CENTER));
                addView(peek, new LayoutParams(host.dp(40), host.dp(40)));
            } else tile.peeking = false;
            tile.invalidate();
            requestLayout();
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int tileX = Math.round(center - host.dp(20));
            int tileY = host.dp(7);
            tile.layout(tileX, tileY, tileX + host.dp(40), tileY + host.dp(40));
            if (peek != null) peek.layout(tileX, tileY, tileX + host.dp(40), tileY + host.dp(40));
            int labelX = Math.round(center - host.dp(36));
            label.layout(labelX, host.dp(49), labelX + host.dp(72), host.dp(63));
        }
    }

    private final class TabTile extends View {
        private final Drawable glyph;
        private final Drawable spark;
        private final float[] bounds;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mask = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF tileBounds = new RectF();
        private final RectF glyphBounds = new RectF();
        private final Path clip = new Path();
        private final Glass glass;
        private LinearGradient activeGradient;
        private LinearGradient idleGradient;
        private boolean active;
        private boolean peeking;
        private final SharedPreferences settings;

        TabTile(int index) {
            super(host);
            settings = DeveloperMenuView.settings(host);
            bounds = GLYPH_BOUNDS[index];
            glyph = IosAssets.image(host, GLYPHS[index]);
            spark = IosAssets.image(host, "tabSpark");
            mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            glass = new Glass(host, 14, .04f, .66f);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            boolean white = active && settings.getBoolean("tabActiveWhite", false);
            if (active && !white && spark != null) {
                spark.setBounds(host.dp(-26), host.dp(-17), host.dp(66), host.dp(60));
                spark.draw(canvas);
            }
            glass.opacity = active ? .06f : .04f;
            glass.stroke = active ? .733f : .66f;
            glass.setBounds(0, 0, w, h);
            glass.draw(canvas);
            if (glyph == null || peeking) return;
            int save = canvas.save();
            canvas.clipPath(clip);
            int maskLayer = canvas.saveLayer(glyphBounds, null);
            glyph.setBounds((int) glyphBounds.left, (int) glyphBounds.top,
                    (int) glyphBounds.right, (int) glyphBounds.bottom);
            paint.setColor(Color.WHITE);
            paint.setShader(white ? null : active ? activeGradient : idleGradient);
            canvas.drawRect(glyphBounds, paint);
            // Keep the tint gradient only where the XCAsset glyph has alpha.
            int shape = canvas.saveLayer(glyphBounds, mask);
            glyph.draw(canvas);
            canvas.restoreToCount(shape);
            canvas.restoreToCount(maskLayer);
            canvas.restoreToCount(save);
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            tileBounds.set(0, 0, width, height);
            glyphBounds.set(host.dp(bounds[0]), host.dp(bounds[1]),
                    host.dp(bounds[0] + bounds[2]), host.dp(bounds[1] + bounds[3]));
            clip.rewind();
            clip.addRoundRect(tileBounds, host.dp(14), host.dp(14), Path.Direction.CW);
            activeGradient = new LinearGradient(glyphBounds.left, glyphBounds.top, glyphBounds.right,
                    glyphBounds.bottom, ACTIVE_GRADIENT, new float[]{0, .4f, 1}, Shader.TileMode.CLAMP);
            idleGradient = new LinearGradient(glyphBounds.right, glyphBounds.top, glyphBounds.left,
                    glyphBounds.bottom, IDLE_GRADIENT, null, Shader.TileMode.CLAMP);
        }
    }

    static final class Glass extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final float density;
        private final float radius;
        private float opacity;
        private float stroke;
        private final SharedPreferences settings;
        BackdropSource backdrop;
        View target;
        int sourceX, sourceY;
        View.OnAttachStateChangeListener attachment;
        Integer customTint, customStroke;
        Glass(Context context, float radius, float opacity, float stroke) {
            settings = context instanceof MainActivity ? DeveloperMenuView.settings((MainActivity) context) : null;
            this.radius = radius;
            this.opacity = opacity;
            this.stroke = stroke;
            density = context.getResources().getDisplayMetrics().density;
        }
        @Override public void draw(Canvas canvas) {
            rect.set(getBounds());
            if (backdrop != null) backdrop.drawGlass(canvas, this);
            paint.setStyle(Paint.Style.FILL);
            int dim = settings == null ? 40 : settings.getInt("glassDim", 40);
            paint.setColor(customTint != null ? customTint : Math.round(255 * Math.min(80, Math.max(0, dim)) / 100f) << 24);
            canvas.drawRoundRect(rect, radius * density, radius * density, paint);
            paint.setColor(customTint != null ? Color.TRANSPARENT : 0x1affffff);
            canvas.drawRoundRect(rect, radius * density, radius * density, paint);
            float half = stroke * density / 2;
            rect.inset(half, half);
            paint.setColor(customStroke != null ? customStroke : (Math.round(opacity * 255) << 24) | 0xffffff);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke * density);
            canvas.drawRoundRect(rect, radius * density - half, radius * density - half, paint);
        }
        @Override public void getOutline(android.graphics.Outline outline) {
            outline.setRoundRect(getBounds(), radius * density);
        }
        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }
}
