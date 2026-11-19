package org.vibeorg.yaps;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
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
    private static final String[] PHRASES = {"Послушать...", "Посмотреть...", "Почитать...", "Найти..."};
    private static final float[] UNDERLAY_STOPS = {
            0, .1123f, .2050f, .2812f, .3439f, .3960f, .4406f, .4807f,
            .5193f, .5594f, .6040f, .6561f, .7188f, .7950f, .8877f, 1
    };
    private static final float[] UNDERLAY_SHARES = {
            1, .9633f, .9200f, .8700f, .8133f, .7533f, .6878f, .6178f,
            .5456f, .4711f, .3933f, .3156f, .2356f, .1567f, .0778f, 0
    };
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
    private final Underlay underlay;
    private View backdrop;
    private final DoubleSupplier progress;
    private final TabButton[] tabButtons = new TabButton[TITLES.length];
    private Catalog.Item playback;
    private Catalog.Item book;
    private boolean playing;
    private boolean musicExpanded = true;
    private boolean saved;
    private TextView placeholder;
    private int phrase;
    private String[] phrases = PHRASES;
    private FrameLayout mini;
    private Catalog.Item peekItem;
    private final ViewTreeObserver.OnScrollChangedListener onBackdropScroll = this::scheduleBackdrop;
    private final ViewTreeObserver.OnGlobalLayoutListener onBackdropLayout = this::scheduleBackdrop;
    private final Runnable rotatePlaceholder = new Runnable() {
        @Override public void run() {
            if (!isAttachedToWindow() || getWindowVisibility() != VISIBLE || getVisibility() != VISIBLE) {
                return;
            }
            phrase = (phrase + 1) % phrases.length;
            if (placeholder != null) {
                placeholder.setText(phrases[phrase]);
                placeholder.setAlpha(0);
                placeholder.setTranslationY(-host.dp(4));
                placeholder.animate().alpha(1).translationY(0).setDuration(180).start();
            }
            postDelayed(this, 4_000);
        }
    };

    BottomChromeView(MainActivity host, IntConsumer select, DoubleSupplier progress) {
        super(host);
        this.host = host;
        this.progress = progress;
        setId(R.id.bottom_chrome);
        setClipChildren(false);
        setClipToPadding(false);

        underlay = new Underlay(host);
        underlay.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(underlay, new LayoutParams(-1, host.dp(140), Gravity.BOTTOM));
        chromeColumn = new LinearLayout(host);
        chromeColumn.setOrientation(LinearLayout.VERTICAL);
        chromeColumn.setClipChildren(false);
        chromeColumn.setClipToPadding(false);
        addView(chromeColumn, new LayoutParams(-1, -2, Gravity.BOTTOM));

        action = new LinearLayout(host);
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
            underlay.invalidate();
        }
    }

    void bindBackdrop(View content) {
        backdrop = content;
        scheduleBackdrop();
    }

    private void scheduleBackdrop() {
        if (isShown() && !hasBackdropRequest) {
            hasBackdropRequest = true;
            postDelayed(captureOnce, 140);
        }
    }

    private boolean hasBackdropRequest;
    private final Runnable captureOnce = this::captureBackdrop;

    private void captureBackdrop() {
        hasBackdropRequest = false;
        if (backdrop != null && isShown() && getWindowVisibility() == VISIBLE) {
            underlay.capture(backdrop, action);
            for (int i = 0; i < action.getChildCount(); i++) action.getChildAt(i).invalidate();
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
        if (item != null && (playback == null || !playback.key().equals(item.key()))) {
            book = null;
            musicExpanded = true;
        }
        playback = item;
        this.playing = playing;
        this.saved = saved;
        if (changed) renderAction();
    }

    void setBook(Catalog.Item item) {
        book = item;
        renderAction();
    }

    void setMusicExpanded(boolean expanded) {
        if (musicExpanded == expanded) return;
        musicExpanded = expanded;
        renderAction();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        ViewTreeObserver observer = getViewTreeObserver();
        observer.addOnScrollChangedListener(onBackdropScroll);
        observer.addOnGlobalLayoutListener(onBackdropLayout);
        scheduleBackdrop();
        schedulePlaceholder();
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(rotatePlaceholder);
        removeCallbacks(captureOnce);
        hasBackdropRequest = false;
        ViewTreeObserver observer = getViewTreeObserver();
        if (observer.isAlive()) {
            observer.removeOnScrollChangedListener(onBackdropScroll);
            observer.removeOnGlobalLayoutListener(onBackdropLayout);
        }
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

    static void addSearchGlyph(MainActivity host, LinearLayout field, boolean lumen, int tint) {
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
        action.removeAllViews();
        placeholder = null;
        mini = null;
        boolean video = book == null && playback != null && host.isVideo(playback);
        boolean audio = book == null && playback != null && !video;
        LinearLayout finder = new LinearLayout(host);
        finder.setId(R.id.search_button);
        finder.setContentDescription("Поиск");
        finder.setGravity(Gravity.CENTER_VERTICAL);
        finder.setPadding(host.dp(18), 0, host.dp(18), 0);
        frostPill(finder);
        boolean lumen = DeveloperMenuView.settings(host).getBoolean("lumenInSearch", false);
        addSearchGlyph(host, finder, lumen, 0x80ffffff);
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
        pressScale(finder, .95f);
        LinearLayout.LayoutParams finderParams = audio && musicExpanded
                ? new LinearLayout.LayoutParams(host.dp(BAR_HEIGHT), -1)
                : new LinearLayout.LayoutParams(0, -1, 1);
        action.addView(finder, finderParams);
        if (book != null || playback != null) {
            if (book != null || video) {
                addActionChild(mediaChip(book != null ? book : playback, video),
                        host.dp(video ? 91.552f : 48.08f), 0);
            } else {
                addActionChild(makeMini(), musicExpanded ? 0 : host.dp(BAR_HEIGHT), musicExpanded ? 1 : 0);
            }
        }
    }

    private void frostPill(View target) {
        Glass glass = new Glass(host, 32, .08f, .67f);
        glass.backdrop = underlay;
        glass.target = target;
        target.setBackground(glass);
        target.setClipToOutline(true);
    }

    private void addActionChild(View view, int width, int weight) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, -1, weight);
        params.leftMargin = host.dp(8);
        action.addView(view, params);
    }

    private View mediaChip(Catalog.Item item, boolean video) {
        FrameLayout space = new FrameLayout(host);
        if (video) {
            space.setId(R.id.mini_player);
            mini = space;
        }
        FrameLayout frame = new FrameLayout(host);
        frame.setBackground(new Glass(host, 8, .08f, .67f));
        frame.setRotation(video ? -4 : 4);
        frame.setPadding(host.dp(4), host.dp(4), host.dp(4), host.dp(4));
        frame.addView(host.art(item, 4), new LayoutParams(-1, -1));
        space.addView(frame, new LayoutParams(host.dp(video ? 88 : 44), host.dp(video ? 54 : 60), Gravity.CENTER));
        space.setContentDescription(video ? "Открыть плеер, " + item.title : "Продолжить чтение, " + item.title);
        space.setOnClickListener(v -> {
            if (video) host.openChromePlayer();
            else host.openRecent(item);
        });
        pressScale(space, .95f);
        return space;
    }

    private View makeMini() {
        mini = musicExpanded ? new MusicPill(host) : new FrameLayout(host);
        mini.setId(R.id.mini_player);
        frostPill(mini);
        mini.addView(new ProgressView(host), new LayoutParams(-1, -1));

        LinearLayout lane = new LinearLayout(host);
        lane.setGravity(Gravity.CENTER_VERTICAL);
        lane.setPadding(host.dp(4), 0, musicExpanded ? host.dp(6) : host.dp(4), 0);
        mini.addView(lane, new LayoutParams(-1, -1));
        View cover = host.art(playback, 26);
        lane.addView(cover, new LinearLayout.LayoutParams(host.dp(52), host.dp(52)));
        if (musicExpanded) {
            LinearLayout metadata = new LinearLayout(host);
            metadata.setOrientation(LinearLayout.VERTICAL);
            for (TextView line : new TextView[]{text(playback.title, 13, Color.WHITE, false),
                    text(playback.subtitle, 13, 0x80ffffff, false)}) {
                line.setSingleLine(true);
                line.setEllipsize(TextUtils.TruncateAt.END);
                metadata.addView(line, new LinearLayout.LayoutParams(-1, host.dp(16)));
            }
            LinearLayout.LayoutParams content = new LinearLayout.LayoutParams(0, -2, 1);
            content.leftMargin = host.dp(8);
            lane.addView(metadata, content);
            lane.addView(transport(saved ? "iconLiked" : "iconLove",
                    saved ? "Убрать из любимых" : "Нравится", () -> host.toggleSaved(playback)),
                    new LinearLayout.LayoutParams(host.dp(42), -1));
            lane.addView(transport(playing ? "iconPause" : "iconPlay",
                    playing ? "Пауза" : "Продолжить воспроизведение", host::toggleChromePlayer),
                    new LinearLayout.LayoutParams(host.dp(42), -1));
        }
        mini.setContentDescription("Открыть плеер, " + playback.title);
        mini.setOnClickListener(v -> {
            if (musicExpanded) host.openChromePlayer();
            else setMusicExpanded(true);
        });
        mini.setOnLongClickListener(v -> {
            setMusicExpanded(!musicExpanded);
            return true;
        });
        return mini;
    }

    /** A horizontal swipe changes the queue, an upward pull opens the full player.
     * Until an axis is locked, normal taps reach the heart, transport and pill face. */
    private final class MusicPill extends FrameLayout {
        private float startX;
        private float startY;
        private int axis;
        private VelocityTracker speed;

        MusicPill(Context context) { super(context); }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                recycleSpeed();
                speed = VelocityTracker.obtain();
                axis = 0;
                startX = event.getX();
                startY = event.getY();
            }
            if (speed == null) return super.dispatchTouchEvent(event);
            speed.addMovement(event);
            float dx = event.getX() - startX;
            float dy = event.getY() - startY;
            if (action == MotionEvent.ACTION_MOVE && axis == 0
                    && Math.max(Math.abs(dx), Math.abs(dy)) >= host.dp(8)) {
                axis = Math.abs(dx) > Math.abs(dy) ? 1 : 2;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            if (axis == 0) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) recycleSpeed();
                return super.dispatchTouchEvent(event);
            }
            View face = getChildAt(1);
            if (action == MotionEvent.ACTION_MOVE) {
                if (axis == 1) face.setTranslationX(Math.max(-getWidth(), Math.min(getWidth(), dx)));
                else face.setTranslationY(Math.max(-host.dp(10), Math.min(0, dy * .3f)));
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                speed.computeCurrentVelocity(1000);
                float vx = speed.getXVelocity();
                float vy = speed.getYVelocity();
                boolean step = axis == 1 && (Math.abs(dx) >= getWidth() * .3f
                        || (Math.abs(dx) >= host.dp(16) && Math.signum(dx) * vx >= host.dp(500)));
                boolean expand = axis == 2 && (-dy >= host.dp(44)
                        || (-dy >= host.dp(16) && -vy >= host.dp(500)));
                recycleSpeed();
                face.animate().translationX(0).translationY(0).setDuration(160).start();
                if (action == MotionEvent.ACTION_UP && step) host.stepChromeTrack(dx < 0 ? 1 : -1);
                else if (action == MotionEvent.ACTION_UP && expand) host.openChromePlayer();
            }
            return true;
        }

        private void recycleSpeed() {
            if (speed != null) speed.recycle();
            speed = null;
        }

        @Override protected void onDetachedFromWindow() {
            recycleSpeed();
            super.onDetachedFromWindow();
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

    private static void pressScale(View view, float scale) {
        view.setOnTouchListener((target, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                target.animate().scaleX(scale).scaleY(scale).setDuration(75).start();
            } else if (event.getActionMasked() == MotionEvent.ACTION_UP
                    || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                target.animate().scaleX(1).scaleY(1).setDuration(260).start();
            }
            return false;
        });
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
            pressScale(tile, .92f);
            pressScale(this, .92f);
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
                peek.addView(host.art(peekItem, "artist".equals(peekItem.type) ? 12 : 3),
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

    private static final class Underlay extends View {
        private final Paint paint = new Paint();
        private final Paint sampler = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF display = new RectF();
        private final int[] sourcePosition = new int[2];
        private final int[] layerPosition = new int[2];
        private final Rect fadeArea = new Rect();
        private final RectF pillArea = new RectF();
        private final int[] pillPosition = new int[2];
        private Bitmap snapshot, frosted;
        private int[] input, horizontal;
        private int sampleTop, sampleHeight;
        private final float pixelsPerSample;

        Underlay(Context context) {
            super(context);
            pixelsPerSample = context.getResources().getDisplayMetrics().density * 5;
        }
        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            if (h <= 0) return;
            int[] colors = new int[UNDERLAY_SHARES.length];
            for (int i = 0; i < colors.length; i++) colors[i] = Math.round(230 * UNDERLAY_SHARES[i]) << 24;
            paint.setShader(new LinearGradient(0, h, 0, 0, colors, UNDERLAY_STOPS, Shader.TileMode.CLAMP));
            display.set(0, 0, w, h);
            snapshot = null;
        }

        void capture(View content, View action) {
            if (getWidth() <= 0 || getHeight() <= 0 || !content.isAttachedToWindow()) return;
            content.getLocationInWindow(sourcePosition);
            getLocationInWindow(layerPosition);
            action.getLocationInWindow(pillPosition);
            // Capture the action bar and the fade below it with one traversal of the content tree.
            sampleTop = Math.min(layerPosition[1], pillPosition[1]);
            sampleHeight = getHeight() + layerPosition[1] - sampleTop;
            int width = Math.max(1, Math.round(getWidth() / pixelsPerSample));
            int height = Math.max(1, Math.round(sampleHeight / pixelsPerSample));
            if (snapshot == null || snapshot.getWidth() != width || snapshot.getHeight() != height) {
                snapshot = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                frosted = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                input = new int[width * height];
                horizontal = new int[input.length];
            }
            fadeArea.set(0, Math.round((layerPosition[1] - sampleTop) * (float) height / sampleHeight),
                    width, height);
            snapshot.eraseColor(Color.BLACK);
            Canvas canvas = new Canvas(snapshot);
            canvas.scale((float) width / getWidth(), (float) height / sampleHeight);
            canvas.translate(sourcePosition[0] - layerPosition[0], sourcePosition[1] - sampleTop);
            try {
                content.draw(canvas);
            } catch (RuntimeException unsupportedLayer) {
                snapshot = null;
                return;
            }
            snapshot.getPixels(input, 0, width, 0, 0, width, height);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int i = y * width + x;
                    horizontal[i] = blurred(input, i, 1, x, width);
                }
            }
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int i = y * width + x;
                    input[i] = Color.BLACK | blurred(horizontal, i, width, y, height);
                }
            }
            frosted.setPixels(input, 0, width, 0, 0, width, height);
            for (int y = fadeArea.top; y < height; y++) {
                int alpha = Math.min(255, Math.round(255f * (y - fadeArea.top)
                        / Math.max(1, fadeArea.height() - 1) * 1.6f));
                for (int x = 0; x < width; x++) {
                    int i = y * width + x;
                    input[i] = (alpha << 24) | (input[i] & 0xffffff);
                }
            }
            snapshot.setPixels(input, 0, width, 0, 0, width, height);
            invalidate();
        }

        void drawPill(Canvas canvas, View target) {
            if (frosted == null || snapshot == null || !target.isAttachedToWindow()) return;
            target.getLocationInWindow(pillPosition);
            float left = layerPosition[0] - pillPosition[0];
            float top = sampleTop - pillPosition[1];
            pillArea.set(left, top, left + getWidth(), top + sampleHeight);
            canvas.drawBitmap(frosted, null, pillArea, sampler);
        }

        private static int blurred(int[] pixels, int index, int stride, int axis, int size) {
            int red = 0;
            int green = 0;
            int blue = 0;
            for (int offset = -2; offset <= 2; offset++) {
                int clamped = Math.max(0, Math.min(size - 1, axis + offset)) - axis;
                int value = pixels[index + stride * clamped];
                red += Color.red(value);
                green += Color.green(value);
                blue += Color.blue(value);
            }
            return (red / 5 << 16) | (green / 5 << 8) | blue / 5;
        }

        @Override protected void onDraw(Canvas canvas) {
            if (snapshot != null) canvas.drawBitmap(snapshot, fadeArea, display, sampler);
            canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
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
        private Underlay backdrop;
        private View target;
        Glass(Context context, float radius, float opacity, float stroke) {
            settings = context instanceof MainActivity ? DeveloperMenuView.settings((MainActivity) context) : null;
            this.radius = radius;
            this.opacity = opacity;
            this.stroke = stroke;
            density = context.getResources().getDisplayMetrics().density;
        }
        @Override public void draw(Canvas canvas) {
            rect.set(getBounds());
            if (backdrop != null) backdrop.drawPill(canvas, target);
            paint.setStyle(Paint.Style.FILL);
            int dim = settings == null ? 40 : settings.getInt("glassDim", 40);
            paint.setColor(Math.round(255 * Math.min(80, Math.max(0, dim)) / 100f) << 24);
            canvas.drawRoundRect(rect, radius * density, radius * density, paint);
            paint.setColor(0x1affffff);
            canvas.drawRoundRect(rect, radius * density, radius * density, paint);
            float half = stroke * density / 2;
            rect.inset(half, half);
            paint.setColor((Math.round(opacity * 255) << 24) | 0xffffff);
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
