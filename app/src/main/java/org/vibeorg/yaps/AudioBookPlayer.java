package org.vibeorg.yaps;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/** Audiobook transport. All controls observe the same decoder and persisted position as the mini player. */
final class AudioBookPlayer {
    private final MainActivity host;
    private final MediaController media;
    private final IosShelfUi ui;
    private final Dialog dialog;
    private final FrameLayout page;
    private final LinearLayout body;
    private final PlayerBackdrop backdrop;
    private final FrameLayout cover, play;
    private final TextView title, author, elapsed, remaining;
    private final SeekBar seek;
    private Catalog.Item displayed;
    private boolean dragging;

    static Dialog show(Activity activity, MediaController media) {
        AudioBookPlayer view = new AudioBookPlayer((MainActivity) activity, media);
        view.dialog.show();
        view.dialog.getWindow().setLayout(-1, -1);
        view.refresh.run();
        return view.dialog;
    }

    private AudioBookPlayer(MainActivity host, MediaController media) {
        this.host = host;
        this.media = media;
        ui = new IosShelfUi(host);
        dialog = new Dialog(host, android.R.style.Theme_Material_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        page = new FrameLayout(host);
        page.setContentDescription("Плеер аудиокниги");
        backdrop = new PlayerBackdrop(host, true);
        page.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
        Window window = dialog.getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false);
        else window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        ScrollView scroller = new ScrollView(host);
        scroller.setVerticalScrollBarEnabled(false);
        scroller.setFillViewport(true);
        page.addView(scroller, new FrameLayout.LayoutParams(-1, -1));
        body = ui.column();
        body.setPadding(ui.dp(24), ui.dp(80), ui.dp(24), ui.dp(32));
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        scroller.addView(body);
        ChromeFade headerShade = ChromeFade.header(page, scroller, ui.dp(72));
        headerShade.setBackground(backdrop.header());

        LinearLayout header = ui.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(ui.dp(4), 0, ui.dp(4), 0);
        FrameLayout.LayoutParams headerBox = new FrameLayout.LayoutParams(-1, ui.dp(48), Gravity.TOP);
        page.addView(header, headerBox);
        header.addView(ui.icon("iconChevronDown", "Свернуть", 48, 24, Color.WHITE, dialog::dismiss));
        LinearLayout captions = ui.column();
        captions.setGravity(Gravity.CENTER);
        captions.addView(ui.text("Сейчас играет", 13, IosShelfUi.SUBTITLE, false));
        captions.addView(ui.text("Аудиокнига", 15, Color.WHITE, true));
        header.addView(captions, new LinearLayout.LayoutParams(0, -1, 1));
        header.addView(ui.icon("iconMore", "Ещё", 48, 24, Color.WHITE, () -> {
            if (displayed != null) host.showItemMenu(displayed, dialog.getWindow());
        }));
        page.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = Math.max(ui.dp(12), insets.getSystemWindowInsetTop());
            int left = insets.getSystemWindowInsetLeft(), right = insets.getSystemWindowInsetRight();
            headerBox.setMargins(left, top, right, 0);
            header.setLayoutParams(headerBox);
            headerShade.height(top + ui.dp(48));
            body.setPadding(left + ui.dp(24), top + ui.dp(64), right + ui.dp(24),
                    insets.getSystemWindowInsetBottom() + ui.dp(32));
            return insets;
        });

        cover = new FrameLayout(host);
        LinearLayout.LayoutParams coverBox = new LinearLayout.LayoutParams(ui.dp(244), ui.dp(244));
        body.addView(cover, coverBox);
        scroller.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            int available = Math.max(1, r - l - body.getPaddingLeft() - body.getPaddingRight());
            int side = Math.min(available, Math.max(ui.dp(120), Math.min(ui.dp(390), b - t - body.getPaddingTop() - body.getPaddingBottom() - ui.dp(267))));
            if (coverBox.width != side) {
                coverBox.width = coverBox.height = side;
                cover.setLayoutParams(coverBox);
            }
        });

        title = ui.headline("", 28, Color.WHITE);
        title.setGravity(Gravity.START);
        title.setPadding(0, ui.dp(24), 0, 0);
        body.addView(title);
        author = ui.text("", 16, IosShelfUi.SUBTITLE, false);
        author.setGravity(Gravity.START);
        author.setPadding(0, ui.dp(4), 0, ui.dp(20));
        body.addView(author);
        seek = PlayerTimeline.create(host, "Положение в аудиокниге", 6);
        seek.setMax(1000);
        LinearLayout times = ui.row();
        times.setGravity(Gravity.CENTER_VERTICAL);
        elapsed = ui.text("", 13, IosShelfUi.SUBTITLE, false);
        remaining = ui.text("", 13, IosShelfUi.SUBTITLE, false);
        elapsed.setFontFeatureSettings("tnum");
        remaining.setFontFeatureSettings("tnum");
        times.addView(elapsed);
        times.addView(seek, new LinearLayout.LayoutParams(0, ui.dp(44), 1));
        times.addView(remaining);
        body.addView(times);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) updateTime(Math.round(media.durationMs() * (progress / 1000f)), media.durationMs());
            }
            public void onStopTrackingTouch(SeekBar bar) {
                media.seek(Math.round(media.durationMs() * (bar.getProgress() / 1000f)));
                dragging = false;
            }
        });
        LinearLayout transport = ui.row();
        transport.setGravity(Gravity.CENTER);
        transport.setPadding(0, ui.dp(18), 0, 0);
        transport.addView(ui.icon("iconRewind10", "Назад на 10 секунд", 56, 32, Color.WHITE,
                () -> media.seek(media.positionMs() - 10_000)));
        play = ui.icon("iconPlay", "Воспроизвести", 64, 32, Color.WHITE, media::toggle);
        play.setBackground(ui.glass());
        LinearLayout.LayoutParams playBox = new LinearLayout.LayoutParams(ui.dp(64), ui.dp(64));
        playBox.setMargins(ui.dp(16), 0, ui.dp(16), 0);
        transport.addView(play, playBox);
        transport.addView(ui.icon("iconForward10", "Вперёд на 10 секунд", 56, 32, Color.WHITE,
                () -> media.seek(media.positionMs() + 10_000)));
        body.addView(transport);
        LinearLayout chapters = ui.row();
        chapters.setGravity(Gravity.CENTER);
        chapters.setContentDescription("Оглавление");
        chapters.setBackground(ui.glass());
        chapters.setOnClickListener(v -> showChapters());
        chapters.setPadding(ui.dp(18), 0, ui.dp(18), 0);
        chapters.addView(ui.icon("iconList", null, 20, 20, Color.WHITE, null));
        TextView list = ui.text("Оглавление", 15, Color.WHITE, true);
        list.setPadding(ui.dp(8), 0, 0, 0);
        chapters.addView(list);
        LinearLayout.LayoutParams chapterBox = new LinearLayout.LayoutParams(-2, ui.dp(44));
        chapterBox.topMargin = ui.dp(20);
        body.addView(chapters, chapterBox);
        dialog.setContentView(page);
        page.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {}
            public void onViewDetachedFromWindow(View v) { page.removeCallbacks(refresh); }
        });
    }

    private final Runnable refresh = new Runnable() {
        public void run() {
            if (!dialog.isShowing()) return;
            Catalog.Item now = media.current();
            if (now == null || !"audiobook".equals(now.type)) { dialog.dismiss(); return; }
            if (displayed == null || !now.key().equals(displayed.key())) {
                displayed = now;
                title.setText(now.title);
                author.setText(now.subtitle);
                cover.removeAllViews();
                ImageView art = (ImageView) ui.image(now, 16);
                cover.addView(art, new FrameLayout.LayoutParams(-1, -1));
                backdrop.bind(art, now.key());
            }
            boolean playing = media.isPlaying();
            String label = playing ? "Пауза" : "Воспроизвести";
            if (!label.contentEquals(play.getContentDescription())) {
                IosAssets.apply((ImageView) play.getChildAt(0), playing ? "iconPause" : "iconPlay");
                play.setContentDescription(label);
            }
            if (!dragging) {
                int duration = media.durationMs(), position = media.positionMs();
                seek.setEnabled(duration > 0);
                seek.setProgress(duration == 0 ? 0 : Math.round(position / (float) duration * 1000));
                updateTime(position, duration);
            }
            page.postDelayed(this, 250);
        }
    };

    private void showChapters() {
        List<Catalog.Item> recorded = media.audiobookChapters();
        if (recorded.isEmpty()) return;
        ActionSheet.Entry[] entries = new ActionSheet.Entry[recorded.size()];
        for (int i = 0; i < recorded.size(); i++) {
            Catalog.Item chapter = recorded.get(i);
            entries[i] = new ActionSheet.Entry(chapter.key().equals(displayed.key()) ? "iconDone" : "iconHeadphones",
                    (i + 1) + ". " + chapter.title, () -> media.selectAudiobookChapter(chapter));
        }
        new ActionSheet(host).group(entries).show(dialog.getWindow());
    }

    private void updateTime(int position, int duration) {
        elapsed.setText(clock(position));
        remaining.setText("−" + clock(Math.max(0, duration - position)));
    }

    private static String clock(int millis) {
        int seconds = Math.max(0, millis) / 1000;
        return seconds >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
}
