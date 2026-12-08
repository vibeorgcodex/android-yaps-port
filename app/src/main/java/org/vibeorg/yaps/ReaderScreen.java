package org.vibeorg.yaps;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Html;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import android.widget.Toast;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Predicate;

final class ReaderScreen {
    private static final int PAPER = 0xfff6efde;
    private static final int INK = 0xff292416;
    private static final int ACCENT = 0xffd88dfc;
    private static final int MAX_WIKI_BYTES = 640 * 1024;
    private static final int MAX_TEXT_LENGTH = 60_000;
    private static final int PROGRESS_MAX = 1000;
    private static final int DEFAULT_FONT_SIZE = 18;
    private static final int MIN_FONT_SIZE = 16;
    private static final int MAX_FONT_SIZE = 34;
    private final MainActivity activity;
    private final Catalog catalog;
    private final Catalog.Item book;
    private final Dialog dialog;
    private final SharedPreferences prefs;
    private final String positionKey;
    private final List<ImageButton> icons = new ArrayList<>();
    private final Artwork artwork;
    private final Predicate<Catalog.Item> isSaved;
    private final Consumer<Catalog.Item> toggleSaved;
    private final MediaController media;
    private final boolean hasMusic;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable saveTask = this::savePosition;
    private FrameLayout root;
    private LinearLayout toolbar;
    private LinearLayout bottomBar;
    private LinearLayout mini;
    private View scrim;
    private View lowerScrim;
    private TextView title;
    private TextView author;
    private TextView content;
    private TextView kind;
    private TextView progress;
    private TextView remaining;
    private ScrollView scroll;
    private SeekBar navigator;
    private ImageButton favorite;
    private boolean night;
    private boolean chromeShown;
    private boolean loaded;
    private boolean completeText;
    private boolean restoring;
    private boolean dragging;
    private boolean miniExpanded;
    private boolean miniThrown;
    private Runnable intro;
    private ImageView miniCover;
    private TextView miniTitle;
    private ImageButton miniPlay;
    private String miniKey = "";
    private int words;
    private int fontSize;
    private int restoreTarget;
    private ViewTreeObserver.OnPreDrawListener restoreListener;

    static Dialog show(MainActivity activity, Catalog catalog, Catalog.Item book) {
        return show(activity, catalog, book, null, null, null, null);
    }

    static Dialog show(MainActivity activity, Catalog catalog, Catalog.Item book, Artwork artwork,
                       Predicate<Catalog.Item> isSaved, Consumer<Catalog.Item> toggleSaved, MediaController media) {
        return show(activity, catalog, book, artwork, isSaved, toggleSaved, media, null);
    }

    enum Tool { CONTENTS, SEARCH }

    private Tool openingTool;

    static Dialog show(MainActivity activity, Catalog catalog, Catalog.Item book, Artwork artwork,
                       Predicate<Catalog.Item> isSaved, Consumer<Catalog.Item> toggleSaved, MediaController media, Tool tool) {
        ReaderScreen screen = new ReaderScreen(activity, catalog, book, artwork, isSaved, toggleSaved, media);
        screen.openingTool = tool;
        screen.open();
        return screen.dialog;
    }

    private ReaderScreen(MainActivity activity, Catalog catalog, Catalog.Item book, Artwork artwork,
                         Predicate<Catalog.Item> isSaved, Consumer<Catalog.Item> toggleSaved, MediaController media) {
        this.activity = activity;
        this.catalog = catalog;
        this.book = book;
        this.artwork = artwork;
        this.isSaved = isSaved;
        this.toggleSaved = toggleSaved;
        this.media = media;
        hasMusic = media != null && media.current() != null && ("audiobook".equals(media.current().type)
                || media.isPlaying() && "track".equals(media.current().type));
        dialog = new Dialog(activity, android.R.style.Theme_Material_NoActionBar);
        prefs = activity.sessionPreferences("reader");
        positionKey = "position:" + book.type + ":" + book.id;
        night = prefs.getBoolean("night", true);
        fontSize = prefs.getInt("font_size", DEFAULT_FONT_SIZE);
    }

    private void open() {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setOnDismissListener(d -> {
            handler.removeCallbacksAndMessages(null);
            savePosition();
            activity.collectionReadingChanged();
            worker.shutdownNow();
        });
        root = new FrameLayout(activity);
        root.setId(R.id.book_reader);
        root.setBackgroundColor(night ? Color.BLACK : PAPER);

        scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout page = new FrameLayout(activity);
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));
        content = text("", fontSize);
        styleContent();
        FrameLayout.LayoutParams contentSlot = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        page.addView(content, contentSlot);
        page.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            int width = Math.min(dp(760), r - l);
            if (width > 0 && contentSlot.width != width) {
                contentSlot.width = width;
                content.setLayoutParams(contentSlot);
            }
        });

        Uri wikiSource = Uri.parse(book.source);
        Uri source = isWikisourceArticle(wikiSource) ? wikiSource : Uri.parse(book.url);
        scrim = new View(activity);
        scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(scrim, new FrameLayout.LayoutParams(-1, dp(153), Gravity.TOP));
        lowerScrim = new View(activity);
        root.addView(lowerScrim, new FrameLayout.LayoutParams(-1, dp(hasMusic ? 232 : 172), Gravity.BOTTOM));
        buildToolbar(source);
        buildBottom();
        bottomBar.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> updateFooterShade());
        root.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> updateFooterShade());
        if (hasMusic) buildMini();

        GestureDetector tap = new GestureDetector(activity, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) {
                return true;
            }

            @Override public boolean onSingleTapUp(MotionEvent event) {
                setChrome(!chromeShown);
                return true;
            }

            @Override public boolean onScroll(MotionEvent down, MotionEvent event, float x, float y) {
                if (Math.abs(y) > dp(3)) setChrome(false);
                return false;
            }
        });
        scroll.setOnTouchListener((v, event) -> {
            tap.onTouchEvent(event);
            return false;
        });
        content.setOnTouchListener((v, event) -> false);
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> updateProgress());

        dialog.setContentView(root);
        Window window = dialog.getWindow();
        window.setBackgroundDrawableResource(android.R.color.black);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.BLACK);
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController bars = window.getInsetsController();
            if (bars != null) bars.setSystemBarsAppearance(0,
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS);
        } else {
            window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom = insets.getSystemWindowInsetBottom();
            FrameLayout.LayoutParams slot = (FrameLayout.LayoutParams) toolbar.getLayoutParams();
            slot.topMargin = Math.max(dp(49), insets.getSystemWindowInsetTop());
            toolbar.setLayoutParams(slot);
            scrim.getLayoutParams().height = slot.topMargin + slot.height + dp(56);
            scrim.requestLayout();
            FrameLayout.LayoutParams footer = (FrameLayout.LayoutParams) bottomBar.getLayoutParams();
            footer.bottomMargin = Math.max(dp(32), bottom + dp(8));
            bottomBar.setLayoutParams(footer);
            return insets;
        });
        dialog.show();
        applyTheme();
        window.setLayout(-1, -1);
        setChrome(false);
        intro = () -> setChrome(true);
        handler.postDelayed(intro, 350);
        worker.execute(() -> {
            ReadingText result = loadText(source);
            handler.post(() -> render(result));
        });
    }

    private void buildToolbar(Uri source) {
        toolbar = horizontal();
        FrameLayout.LayoutParams layout = new FrameLayout.LayoutParams(-1, dp(48), Gravity.TOP);
        layout.setMargins(dp(12), dp(49), dp(12), 0);
        root.addView(toolbar, layout);
        toolbar.addView(icon("iconCross", "Закрыть", true, dialog::dismiss));
        View cover = activity.art(book, 0);
        LinearLayout.LayoutParams coverSlot = new LinearLayout.LayoutParams(dp(28), dp(40));
        coverSlot.setMargins(dp(4), 0, dp(8), 0);
        toolbar.addView(new BookFigure(activity, cover, 2), coverSlot);

        LinearLayout labels = new LinearLayout(activity);
        labels.setOrientation(LinearLayout.VERTICAL);
        title = text(book.title, 18);
        title.setTypeface(IosAssets.text(activity, true));
        singleLine(title);
        labels.addView(title);
        author = text(book.subtitle, 15);
        singleLine(author);
        labels.addView(author);
        toolbar.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        favorite = icon("iconAdd", "Добавить", true, null);
        favorite.setOnClickListener(v -> {
            if (toggleSaved != null) toggleSaved.accept(book);
            updateFavorite();
        });
        updateFavorite();
        toolbar.addView(favorite);
        ImageButton more = icon("iconMore", "Ещё", true, null);
        more.setOnClickListener(v -> showOptions(source));
        toolbar.addView(more);
    }

    private void buildBottom() {
        bottomBar = new LinearLayout(activity);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams slot = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        slot.setMargins(dp(24), 0, dp(24), dp(32));
        root.addView(bottomBar, slot);
        LinearLayout chapter = horizontal();
        kind = text("Аннотация", 18);
        chapter.addView(kind);
        ImageView chevron = new ImageView(activity);
        IosAssets.apply(chevron, "iconChevronRight");
        chevron.setColorFilter(IosShelfUi.SUBTITLE, android.graphics.PorterDuff.Mode.SRC_IN);
        chapter.addView(chevron, new LinearLayout.LayoutParams(dp(16), dp(16)));
        chapter.setMinimumHeight(dp(24));
        chapter.setOnClickListener(v -> contents());
        bottomBar.addView(chapter);

        LinearLayout captions = horizontal();
        progress = text("0 %", 13);
        captions.addView(progress);
        remaining = text("", 13);
        LinearLayout.LayoutParams timeSlot = new LinearLayout.LayoutParams(-2, -2);
        timeSlot.leftMargin = dp(3);
        captions.addView(remaining, timeSlot);
        LinearLayout.LayoutParams captionsSlot = new LinearLayout.LayoutParams(-1, dp(16));
        captionsSlot.topMargin = dp(12);
        bottomBar.addView(captions, captionsSlot);

        navigator = new SeekBar(activity);
        navigator.setContentDescription("Положение в тексте");
        navigator.setMax(PROGRESS_MAX);
        navigator.setEnabled(false);
        navigator.setThumb(new ColorDrawable(Color.TRANSPARENT));
        navigator.setThumbOffset(0);
        navigator.setPadding(0, 0, 0, 0);
        navigator.setSplitTrack(false);
        LayerDrawable track = new LayerDrawable(new Drawable[]{round(0x30ffffff, 4),
                new ClipDrawable(round(ACCENT, 4), Gravity.START, ClipDrawable.HORIZONTAL)});
        track.setId(0, android.R.id.background);
        track.setId(1, android.R.id.progress);
        for (int i = 0; i < 2; i++) {
            track.setLayerHeight(i, dp(8));
            track.setLayerGravity(i, Gravity.CENTER_VERTICAL | Gravity.FILL_HORIZONTAL);
        }
        navigator.setProgressDrawable(track);
        bottomBar.addView(navigator, new LinearLayout.LayoutParams(-1, dp(28)));
        navigator.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (fromUser) move(value);
            }

            @Override public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
            }

            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                updateProgress();
            }
        });

        LinearLayout controls = horizontal();
        controls.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int width = right - left;
            int buttonWidth = Math.min(dp(48), width / 4);
            int side = Math.min(dp(32), (width - 4 * buttonWidth) / 2);
            if (controls.getPaddingLeft() != side) controls.setPadding(side, 0, side, 0);
            for (int i = 0; i < controls.getChildCount(); i += 2) {
                View button = controls.getChildAt(i);
                if (button.getLayoutParams().width != buttonWidth) {
                    button.getLayoutParams().width = buttonWidth;
                    button.requestLayout();
                }
            }
        });
        controls.setPadding(dp(32), 0, dp(32), 0);
        addReaderButton(controls, icon("iconPencil", "Заметки", false, this::editNote));
        addReaderButton(controls, icon("iconBookmarkPlain", "Закладки", false, this::bookmarks));
        addReaderButton(controls, icon("iconFontSize", "Шрифт", false, this::fontSettings));
        addReaderButton(controls, icon("iconSearch", "Поиск по тексту", false, this::findInText));
        bottomBar.addView(controls, new LinearLayout.LayoutParams(-1, dp(48)));
    }

    private void buildMini() {
        mini = horizontal();
        mini.setBackground(round(0xe1211c25, 32));
        mini.setElevation(dp(3));
        mini.setClipToOutline(true);
        FrameLayout.LayoutParams miniSlot = new FrameLayout.LayoutParams(dp(60), dp(60),
                Gravity.BOTTOM | Gravity.END);
        miniSlot.setMargins(dp(24), 0, dp(24), dp(40));
        root.addView(mini, miniSlot);
        miniCover = new ImageView(activity);
        miniCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        miniCover.setBackground(round(0xff211d23, 26));
        miniCover.setClipToOutline(true);
        mini.setPadding(dp(4), 0, dp(4), 0);
        mini.addView(miniCover, new LinearLayout.LayoutParams(dp(52), dp(52)));
        miniTitle = text("", 15);
        miniTitle.setTextColor(Color.WHITE);
        singleLine(miniTitle);
        miniTitle.setPadding(dp(8), 0, dp(8), 0);
        mini.addView(miniTitle, new LinearLayout.LayoutParams(0, -2, 1));
        miniPlay = icon("iconPause", "Пауза", false, () -> {
            media.toggle();
            updateMini();
        });
        mini.addView(miniPlay);
        updateMini();
        root.getViewTreeObserver().addOnWindowFocusChangeListener(focused -> {
            if (focused && !miniThrown) updateMini();
        });
        mini.setOnClickListener(v -> {
            if (miniExpanded) media.showPlayer();
            else sizeMini(true);
        });
        mini.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;

            @Override public boolean onTouch(View view, MotionEvent event) {
                float dx = event.getRawX() - downX;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!miniExpanded && dx > dp(10)) mini.setTranslationX(dx);
                        return true;
                    case MotionEvent.ACTION_UP:
                        float dy = event.getRawY() - downY;
                        if (!miniExpanded && dx > dp(40) && dx > Math.abs(dy)) {
                            miniThrown = true;
                            mini.setVisibility(View.GONE);
                            updateFooterShade();
                            styleContent();
                        } else if (miniExpanded && Math.abs(dx) >= Math.max(dp(24), .3f * (view.getWidth() - dp(52)))
                                && Math.abs(dx) > Math.abs(dy)) {
                            media.stepTrack(dx > 0 ? -1 : 1);
                            updateMini();
                        } else if (Math.abs(dx) < dp(10) && Math.abs(dy) < dp(10)) {
                            view.performClick();
                        }
                        mini.setTranslationX(0);
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        mini.setTranslationX(0);
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private void sizeMini(boolean expanded) {
        miniExpanded = expanded;
        FrameLayout.LayoutParams position = (FrameLayout.LayoutParams) mini.getLayoutParams();
        position.width = expanded ? -1 : dp(60);
        position.bottomMargin = dp(chromeShown ? 172 : 40);
        mini.setLayoutParams(position);
        miniTitle.setVisibility(expanded ? View.VISIBLE : View.GONE);
        miniPlay.setVisibility(expanded ? View.VISIBLE : View.GONE);
        updateMini();
    }

    private void updateMini() {
        Catalog.Item current = media.current();
        if (current == null) return;
        if ("audiobook".equals(current.type)) current = media.audiobookEdition();
        if (!current.key().equals(miniKey)) {
            String key = IosAssets.artworkKey(current);
            if (key.isEmpty() || !IosAssets.apply(miniCover, key)) IosAssets.apply(miniCover, "mockPlayerCover");
            if (artwork != null && current.image.startsWith("https://")) artwork.load(current.image, miniCover);
            miniKey = current.key();
            miniTitle.setText(current.title);
        }
        boolean playing = media.isPlaying();
        IosAssets.apply(miniPlay, playing ? "iconPause" : "iconPlay");
        miniPlay.setContentDescription(playing ? "Пауза" : "Играть");
        mini.setContentDescription((miniExpanded ? "Открыть плеер, " : "Развернуть плеер, ") + current.title);
    }

    private void updateFooterShade() {
        if (root.getHeight() == 0 || bottomBar.getHeight() == 0) return;
        // Text size, navigation insets and the mini player all change the footer height.
        // Start fading into the page above the first label rather than underneath it.
        int solid = root.getHeight() - bottomBar.getTop() + dp(6);
        if (hasMusic && !miniThrown) solid = Math.max(solid, dp(208));
        int full = solid + dp(44);
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) lowerScrim.getLayoutParams();
        if (params.height != full) {
            params.height = full;
            lowerScrim.setLayoutParams(params);
        }
    }

    private void setChrome(boolean show) {
        if (intro != null) {
            handler.removeCallbacks(intro);
            intro = null;
        }
        if (chromeShown == show && toolbar.getVisibility() == (show ? View.VISIBLE : View.INVISIBLE)) return;
        chromeShown = show;
        boolean animate = root.isLaidOut() && android.animation.ValueAnimator.areAnimatorsEnabled();
        for (View part : new View[]{toolbar, scrim, lowerScrim, bottomBar}) {
            part.animate().cancel();
            int travel = part == toolbar ? -dp(93) : part == bottomBar ? dp(172) : 0;
            if (!animate) {
                part.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
                part.setAlpha(show ? 1 : 0);
                part.setTranslationY(show ? 0 : travel);
                continue;
            }
            part.setVisibility(View.VISIBLE);
            part.animate().alpha(show ? 1 : 0).translationY(show ? 0 : travel)
                    .setDuration(400).withEndAction(() -> {
                        if (!chromeShown) part.setVisibility(View.INVISIBLE);
                    }).start();
        }
        if (hasMusic && !miniThrown) sizeMini(show);
    }

    private void styleContent() {
        content.setTypeface(IosAssets.text(activity, false));
        content.setPadding(dp(24), dp(139), dp(24), dp(hasMusic && !miniThrown ? 124 : 58));
        content.setIncludeFontPadding(false);
        int target = Math.round(content.getTextSize() * (24f / 18f));
        if (Build.VERSION.SDK_INT >= 28) content.setLineHeight(target);
        else content.setLineSpacing(target - content.getPaint().getFontMetricsInt(null), 1);
    }

    private void showOptions(Uri source) {
        ActionSheet options = new ActionSheet(activity);
        options.group(new ActionSheet.Entry("iconList", "Оглавление", this::contents),
                new ActionSheet.Entry("iconSearch", "Поиск по книге", this::findInText),
                new ActionSheet.Entry("iconFontSize", night ? "Светлая тема" : "Тёмная тема", this::toggleNight));
        if ("https".equals(source.getScheme())) {
            options.group(new ActionSheet.Entry("iconCircleInfo", "Открыть источник", () -> openSource(source)));
        }
        options.show(dialog.getWindow());
    }

    private void contents() {
        ActionSheet sheet = new ActionSheet(activity);
        List<ActionSheet.Entry> chapters = new ArrayList<>();
        String body = content.getText().toString();
        Matcher marks = Pattern.compile("(?m)^(?:[IVXLCDM]{1,8}\\.?|[0-9]{1,3}\\.?|(?:Глава|Часть|Раздел) [^\\n]{1,60})$").matcher(body);
        while (marks.find()) {
            int index = marks.start();
            String title = marks.group();
            if (title.matches("[0-9IVXLCDM]+\\.?")) title = "Глава " + title;
            chapters.add(new ActionSheet.Entry("iconBook", title, () -> {
                if (content.getLayout() != null) {
                    int line = content.getLayout().getLineForOffset(index);
                    scroll.scrollTo(0, content.getLayout().getLineTop(line));
                }
            }));
        }
        if (chapters.isEmpty()) chapters.add(new ActionSheet.Entry("iconBook", book.title, () -> move(0)));
        sheet.group(chapters.toArray(new ActionSheet.Entry[0]));
        sheet.show(dialog.getWindow());
    }

    private void updateFavorite() {
        boolean added = isSaved != null && isSaved.test(book);
        IosAssets.transitionIcon(favorite, added ? "iconDone" : "iconAdd");
        favorite.setSelected(added);
        favorite.setContentDescription(added ? "Убрать из Моего" : "Добавить");
    }

    private void editNote() {
        EditText entry = new EditText(activity);
        String key = "note:" + book.key();
        entry.setText(prefs.getString(key, ""));
        new AlertDialog.Builder(activity).setTitle("Заметки").setView(entry)
                .setPositiveButton("Сохранить", (d, button) ->
                        prefs.edit().putString(key, entry.getText().toString()).apply())
                .setNegativeButton("Отмена", null).show();
    }

    private void bookmarks() {
        String key = "bookmark:" + book.key();
        int value = prefs.getInt(key, -1);
        AlertDialog.Builder options = new AlertDialog.Builder(activity).setTitle("Закладки")
                .setPositiveButton("Запомнить место", (d, button) ->
                        prefs.edit().putInt(key, scrollFraction()).apply());
        if (value >= 0) {
            options.setMessage("Сохранено на " + Math.round(value / 10f) + " %")
                    .setNeutralButton("Перейти", (d, button) -> move(value))
                    .setNegativeButton("Удалить", (d, button) -> prefs.edit().remove(key).apply());
        }
        options.show();
    }

    private void findInText() {
        EditText query = new EditText(activity);
        query.setSingleLine();
        new AlertDialog.Builder(activity).setTitle("Поиск по тексту").setView(query)
                .setPositiveButton("Найти", (d, button) -> {
                    String term = query.getText().toString().trim().toLowerCase(Locale.ROOT);
                    if (term.isEmpty() || content.getLayout() == null) return;
                    int index = content.getText().toString().replace('\u00a0', ' ')
                            .toLowerCase(Locale.ROOT).indexOf(term);
                    if (index < 0) {
                        Toast.makeText(activity, "Совпадений нет", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    int line = content.getLayout().getLineForOffset(index);
                    scroll.smoothScrollTo(0, content.getLayout().getLineTop(line));
                }).setNegativeButton("Отмена", null).show();
    }

    private void fontSettings() {
        new AlertDialog.Builder(activity).setTitle("Шрифт")
                .setMessage("Размер " + fontSize)
                .setPositiveButton("Увеличить", (d, button) -> resize(2))
                .setNegativeButton("Уменьшить", (d, button) -> resize(-2))
                .setNeutralButton("Готово", null).show();
    }

    private void singleLine(TextView view) {
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
    }

    private LinearLayout horizontal() {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private void addReaderButton(LinearLayout parent, ImageButton child) {
        if (parent.getChildCount() > 0) {
            parent.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1));
        }
        parent.addView(child, new LinearLayout.LayoutParams(dp(48), dp(48)));
    }

    private ImageButton icon(String key, String label, boolean glass, Runnable action) {
        ImageButton button = new ImageButton(activity);
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x50ffffff),
                glass ? new InsetDrawable(round(0x26ffffff, 24), dp(4)) : null, round(Color.WHITE, 24)));
        // Set this after the inset drawable, which otherwise replaces ImageButton's padding.
        // The chrome M glyph occupies 20 dp in a 48 dp touch target.
        int inset = dp(glass ? 14 : 12);
        button.setPadding(inset, inset, inset, inset);
        IosAssets.apply(button, key);
        button.setColorFilter(Color.WHITE);
        button.setContentDescription(label);
        if (action != null) button.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            action.run();
        });
        icons.add(button);
        return button;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setCornerRadius(dp(radius));
        drawable.setColor(color);
        return drawable;
    }

    private ReadingText loadText(Uri source) {
        String downloaded = activity.downloadedBookText(book);
        if (!downloaded.isEmpty()) return new ReadingText(OpenMedia.hasBook(book) ? "Полный текст" : "Скачанный фрагмент", plainText(downloaded));
        String local = OpenMedia.bookText(activity, book);
        if (!local.isEmpty()) return new ReadingText("Полный текст", local);
        String excerpt = OpenMedia.bookExcerpt(activity, book);
        if (!excerpt.isEmpty()) return new ReadingText("Фрагмент", excerpt);
        if (isWikisourceArticle(source)) {
            try {
                String wiki = fetchWikisource(source);
                if (!wiki.isEmpty()) return new ReadingText("Викитека", wiki);
            } catch (Exception ignored) {
                // Offline descriptions remain available if the source cannot be reached.
            }
        }
        String annotation;
        try {
            annotation = catalog.read(book);
        } catch (Exception e) {
            annotation = book.description;
        }
        if (!book.text.isEmpty()) {
            String label = book.id.startsWith("demo-reader") ? "Демонстрационный текст" : "Аннотация";
            return new ReadingText(label, plainText(annotation == null ? book.text : annotation));
        }
        String body = annotation == null ? "" : plainText(annotation);
        if (body.isEmpty()) body = BookDescriptions.synopsis(book, "");
        return body.isEmpty() ? new ReadingText("Текст недоступен", "Для этой книги пока нет доступного текста.")
                : new ReadingText("Аннотация", body);
    }

    private void render(ReadingText result) {
        if (!dialog.isShowing() || activity.isDestroyed()) return;
        kind.setText(result.label);
        String text = result.text;
        completeText = "Полный текст".equals(result.label) || "Викитека".equals(result.label) && text.length() <= MAX_TEXT_LENGTH;
        prefs.edit().putBoolean("partial:" + book.key(), !completeText).apply();
        if (!OpenMedia.hasBook(book) && text.length() > MAX_TEXT_LENGTH) {
            int lastBreak = text.lastIndexOf('\n', MAX_TEXT_LENGTH);
            int end = lastBreak >= MAX_TEXT_LENGTH - 2000 ? lastBreak : MAX_TEXT_LENGTH;
            text = text.substring(0, end) + "\n\nПродолжение доступно в источнике.";
        }
        restoreAfterLayout(prefs.getInt(positionKey, 0));
        content.setText(text);
        words = text.isEmpty() ? 0 : text.trim().replace('\u00a0', ' ').split("\\s+").length;
        loaded = true;
        Tool tool = openingTool;
        openingTool = null;
        if (tool != null) content.post(() -> {
            if (!dialog.isShowing()) return;
            setChrome(true);
            if (tool == Tool.SEARCH) findInText();
            else contents();
        });
    }

    private static String plainText(String text) {
        if (text.indexOf('<') >= 0) {
            return Html.fromHtml(text, Html.FROM_HTML_MODE_LEGACY).toString().trim();
        }
        return text.trim();
    }

    private static boolean isWikisourceArticle(Uri uri) {
        String host = uri.getHost();
        String path = uri.getPath();
        return "https".equals(uri.getScheme()) && host != null
                && (host.equals("wikisource.org") || host.endsWith(".wikisource.org"))
                && path != null && path.startsWith("/wiki/") && path.length() > 6;
    }

    private static String fetchWikisource(Uri source) throws Exception {
        Uri api = new Uri.Builder().scheme("https").authority(source.getHost())
                .path("/w/api.php")
                .appendQueryParameter("action", "parse")
                .appendQueryParameter("prop", "text")
                .appendQueryParameter("format", "json")
                .appendQueryParameter("formatversion", "2")
                .appendQueryParameter("disableeditsection", "1")
                .appendQueryParameter("disabletoc", "1")
                .appendQueryParameter("page", source.getPath().substring(6))
                .build();
        HttpURLConnection request = (HttpURLConnection) new URL(api.toString()).openConnection();
        request.setInstanceFollowRedirects(false);
        request.setConnectTimeout(4000);
        request.setReadTimeout(4000);
        request.setRequestProperty("User-Agent",
                "YapsAndroid/1.0 (https://github.com/vibeorgcodex/android-yaps-port)");
        try {
            if (request.getResponseCode() != HttpURLConnection.HTTP_OK) return "";
            try (InputStream input = request.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) >= 0) {
                    if (Thread.currentThread().isInterrupted() || output.size() + count > MAX_WIKI_BYTES) return "";
                    output.write(buffer, 0, count);
                }
                JSONObject parsed = new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8))
                        .optJSONObject("parse");
                if (parsed == null) return "";
                String html = parsed.optString("text").replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", "");
                return plainText(html);
            }
        } finally {
            request.disconnect();
        }
    }

    private void openSource(Uri source) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, source));
        } catch (ActivityNotFoundException e) {
            kind.setText("Нет приложения для открытия источника");
        }
    }

    private void resize(int delta) {
        int savedProgress = restoring ? restoreTarget : scrollFraction();
        fontSize = Math.max(MIN_FONT_SIZE, Math.min(MAX_FONT_SIZE, fontSize + delta));
        prefs.edit().putInt("font_size", fontSize).apply();
        restoreAfterLayout(savedProgress);
        content.setTextSize(fontSize);
        styleContent();
    }

    private void restoreAfterLayout(int target) {
        restoring = true;
        restoreTarget = target;
        if (restoreListener != null) return;
        restoreListener = () -> {
            scroll.getViewTreeObserver().removeOnPreDrawListener(restoreListener);
            restoreListener = null;
            move(restoreTarget);
            restoring = false;
            updateProgress();
            return true;
        };
        scroll.getViewTreeObserver().addOnPreDrawListener(restoreListener);
    }

    private void toggleNight() {
        night = !night;
        prefs.edit().putBoolean("night", night).apply();
        applyTheme();
    }

    private void applyTheme() {
        int page = night ? Color.BLACK : PAPER;
        int main = night ? Color.WHITE : INK;
        root.setBackgroundColor(page);
        title.setTextColor(main);
        kind.setTextColor(main);
        progress.setTextColor(main);
        author.setTextColor(night ? 0x80ffffff : 0x80292416);
        remaining.setTextColor(night ? 0x80ffffff : 0x80292416);
        content.setTextColor(night ? 0xccffffff : INK);
        for (ImageButton button : icons) button.setColorFilter(button == miniPlay ? Color.WHITE : main);
        scrim.setBackground(new ReaderPanelBackground(page, true, dp(56)));
        lowerScrim.setBackground(new ReaderPanelBackground(page, false, dp(44)));
        dialog.getWindow().setNavigationBarColor(page);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController bars = dialog.getWindow().getInsetsController();
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            if (bars != null) bars.setSystemBarsAppearance(night ? 0 : light, light);
        } else {
            View decor = dialog.getWindow().getDecorView();
            int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            decor.setSystemUiVisibility((decor.getSystemUiVisibility() & ~light) | (night ? 0 : light));
        }
    }

    /** A solid surface behind the controls and a fading edge towards the text. */
    private static final class ReaderPanelBackground extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.DITHER_FLAG);
        private final int paper;
        private final boolean top;

        private final int tail;

        ReaderPanelBackground(int paper, boolean top, int tail) {
            this.paper = paper;
            this.top = top;
            this.tail = tail;
        }

        @Override protected void onBoundsChange(android.graphics.Rect r) {
            int clear = paper & 0x00ffffff;
            if (r.height() > 0) paint.setShader(new android.graphics.LinearGradient(0, top ? r.top : r.bottom,
                    0, top ? r.bottom : r.top, new int[]{paper, paper, clear},
                    new float[]{0, Math.max(0, 1 - tail / (float) r.height()), 1}, android.graphics.Shader.TileMode.CLAMP));
        }
        @Override public void draw(android.graphics.Canvas canvas) { canvas.drawRect(getBounds(), paint); }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    private int scrollRange() {
        View child = scroll.getChildAt(0);
        return Math.max(0, child.getHeight() - scroll.getHeight());
    }

    private int scrollFraction() {
        int range = scrollRange();
        if (range == 0) return loaded && content.length() > 0 && scroll.getHeight() > 0
                && completeText ? PROGRESS_MAX : 0;
        return Math.round((float) scroll.getScrollY() / range * PROGRESS_MAX);
    }

    private void move(int value) {
        scroll.scrollTo(0, Math.round(value * (float) scrollRange() / PROGRESS_MAX));
        updateProgress();
    }

    private void updateProgress() {
        if (!loaded || restoring) return;
        boolean canScroll = scrollRange() > 0;
        int fraction = Math.round(scrollFraction() / 5f) * 5;
        navigator.setEnabled(canScroll);
        if (!dragging) navigator.setProgress(fraction);
        progress.setText(Math.round(fraction / 10f) + " %");
        float minutes = words * (1 - fraction / (float) PROGRESS_MAX) / 200f;
        remaining.setText(minutes < 1 ? "меньше минуты" : "осталось ~" + Math.round(minutes) + " мин");
        handler.removeCallbacks(saveTask);
        handler.postDelayed(saveTask, 350);
    }

    private void savePosition() {
        if (loaded) prefs.edit().putInt(positionKey, restoring ? restoreTarget : scrollFraction()).apply();
    }

    private TextView text(String value, int size) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(size);
        view.setTypeface(IosAssets.text(activity, false));
        view.setIncludeFontPadding(false);
        return view;
    }

    private int dp(float value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private static final class ReadingText {
        final String label;
        final String text;

        ReadingText(String label, String text) {
            this.label = label;
            this.text = text;
        }
    }
}
