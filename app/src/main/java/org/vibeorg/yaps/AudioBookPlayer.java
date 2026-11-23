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
    private final FrameLayout cover, play, saved, previous, next;
    private final TextView title, author, chapterTitle, speed, elapsed, remaining;
    private final SeekBar seek;
    private Catalog.Item displayed;
    private boolean dragging;
    private float shownSpeed = -1;
    private int elapsedSecond = -1, remainingSecond = -1;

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
        header.addView(headerAction("iconChevronDown", "Свернуть", dialog::dismiss));
        header.addView(new View(host), new LinearLayout.LayoutParams(ui.dp(48),1));
        LinearLayout captions = ui.column();
        captions.setGravity(Gravity.CENTER);
        TextView playingNow = ui.text("Сейчас играет", 13, IosShelfUi.SUBTITLE, false);
        TextView kind = ui.text("Аудиокнига", 15, Color.WHITE, true);
        playingNow.setGravity(Gravity.CENTER);
        kind.setGravity(Gravity.CENTER);
        captions.addView(playingNow);
        captions.addView(kind);
        header.addView(captions, new LinearLayout.LayoutParams(0, -1, 1));
        header.addView(headerAction("iconCastMusic", "Слушать на другом устройстве", media::showDevices));
        header.addView(headerAction("iconMore", "Ещё", () -> {
            if (displayed != null) host.showItemMenu(media.audiobookEdition(), dialog.getWindow());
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
            int side = Math.min(available, Math.max(ui.dp(120), Math.min(ui.dp(390), b - t - body.getPaddingTop() - body.getPaddingBottom() - ui.dp(290))));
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
        author.setPadding(0, ui.dp(4), 0, ui.dp(4));
        body.addView(author);
        LinearLayout chapterBar = ui.row();
        chapterBar.setGravity(Gravity.CENTER_VERTICAL);
        previous = ui.icon("iconNext", "Предыдущая глава", 44, 17, Color.WHITE, () -> stepChapter(-1));
        ((ImageView) previous.getChildAt(0)).setScaleX(-1);
        next = ui.icon("iconNext", "Следующая глава", 44, 17, Color.WHITE, () -> stepChapter(1));
        chapterTitle = ui.text("", 15, Color.WHITE, true);
        chapterTitle.setGravity(Gravity.CENTER);
        chapterTitle.setSingleLine(true);
        chapterTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        chapterTitle.setOnClickListener(v -> showChapters());
        chapterBar.addView(previous);
        chapterBar.addView(chapterTitle,new LinearLayout.LayoutParams(0,ui.dp(44),1));
        chapterBar.addView(next);
        body.addView(chapterBar);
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
        transport.setPadding(0, ui.dp(8), 0, 0);
        speed = ui.text("", 16, Color.WHITE, true);
        speed.setGravity(Gravity.CENTER);
        speed.setContentDescription("Скорость воспроизведения");
        speed.setOnClickListener(v -> AudiobookSpeedPicker.show(host, media));
        transport.addView(speed, new LinearLayout.LayoutParams(0,ui.dp(48),1));
        addSkip(transport,-5);
        play = ui.icon("iconPlay", "Воспроизвести", 60, 32, Color.WHITE, media::toggle);
        play.setBackground(ui.glass());
        transport.addView(play, new LinearLayout.LayoutParams(ui.dp(60), ui.dp(60)));
        addSkip(transport,95);
        saved = ui.icon("iconAdd", "Добавить в коллекцию", 48, 26, Color.WHITE, () -> {
            host.toggleSaved(media.audiobookSelection());
            bindSaved();
        });
        transport.addView(saved, new LinearLayout.LayoutParams(0,ui.dp(48),1));
        body.addView(transport);
        LinearLayout actions = ui.row();
        actions.setGravity(Gravity.CENTER);
        actions.addView(action("iconRead", "Читать", () -> {
            Catalog.Item print = media.audiobookPrint();
            media.pause();
            dialog.dismiss();
            host.read(print);
        }));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, ui.dp(44));
        gap.leftMargin = ui.dp(8);
        actions.addView(action("iconList", "Оглавление", this::showChapters), gap);
        LinearLayout.LayoutParams actionBox = new LinearLayout.LayoutParams(-1,ui.dp(44));
        actionBox.topMargin = ui.dp(16);
        body.addView(actions,actionBox);
        dialog.setContentView(page);
        page.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {}
            public void onViewDetachedFromWindow(View v) { page.removeCallbacks(refresh); }
        });
    }

    private View headerAction(String asset, String label, Runnable run) {
        FrameLayout button = ui.icon(asset,label,48,22,Color.WHITE,run);
        View circle = new View(host);
        circle.setBackground(ui.glass());
        button.addView(circle,0,new FrameLayout.LayoutParams(ui.dp(38),ui.dp(38),Gravity.CENTER));
        return button;
    }

    private View action(String icon, String label, Runnable run) {
        LinearLayout button = ui.row();
        button.setLayoutParams(new LinearLayout.LayoutParams(-2, ui.dp(44)));
        button.setContentDescription(label);
        button.setGravity(Gravity.CENTER);
        button.setBackground(ui.glass());
        button.setPadding(ui.dp(14),0,ui.dp(14),0);
        button.addView(ui.icon(icon,null,20,20,Color.WHITE,null));
        TextView text = ui.text(label,15,Color.WHITE,true);
        text.setPadding(ui.dp(6),0,0,0);
        button.addView(text);
        button.setOnClickListener(v -> run.run());
        return button;
    }

    private void addSkip(LinearLayout transport, int seconds) {
        View skip = new AudiobookSkip(host, seconds);
        skip.setOnClickListener(v -> media.seek(media.positionMs() + seconds*1000));
        transport.addView(skip,new LinearLayout.LayoutParams(0,ui.dp(52),1));
    }

    private void bindSaved() {
        boolean added = host.isSaved(media.audiobookSelection());
        saved.setSelected(added);
        saved.setContentDescription(added ? "Убрать из коллекции" : "Добавить в коллекцию");
        IosAssets.apply((ImageView)saved.getChildAt(0), added ? "iconDone" : "iconAdd");
    }

    private void stepChapter(int direction) {
        List<Catalog.Item> chapters = media.audiobookChapters();
        for (int i=0; i<chapters.size(); i++) {
            if (!chapters.get(i).key().equals(media.current().key())) continue;
            int destination = i + direction;
            if (destination >= 0 && destination < chapters.size()) media.selectAudiobookChapter(chapters.get(destination));
            break;
        }
    }

    private final Runnable refresh = new Runnable() {
        public void run() {
            if (!dialog.isShowing()) return;
            Catalog.Item now = media.current();
            if (now == null || !"audiobook".equals(now.type)) { dialog.dismiss(); return; }
            if (displayed == null || !now.key().equals(displayed.key())) {
                displayed = now;
                Catalog.Item edition = media.audiobookEdition();
                title.setText(edition.title);
                author.setText(BookVersions.author(edition));
                List<Catalog.Item> chapters = media.audiobookChapters();
                int index = 0;
                for (int i=0; i<chapters.size(); i++) if (chapters.get(i).key().equals(now.key())) index=i;
                chapterTitle.setText(chapters.size()>1 ? now.title + " из " + chapters.size() : "Глава 1");
                chapterTitle.setContentDescription(chapterTitle.getText());
                previous.setEnabled(index>0); previous.setAlpha(index>0 ? 1f : .3f);
                next.setEnabled(index+1<chapters.size()); next.setAlpha(index+1<chapters.size() ? 1f : .3f);
                bindSaved();
                cover.removeAllViews();
                ImageView art = (ImageView) ui.image(edition, 16);
                cover.addView(art, new FrameLayout.LayoutParams(-1, -1));
                backdrop.bind(art, edition.key());
            }
            if (shownSpeed != media.audiobookSpeed()) {
                shownSpeed = media.audiobookSpeed();
                speed.setText(AudiobookSpeedPicker.label(shownSpeed));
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
        ActionSheet sheet = new ActionSheet(host);
        Catalog.Item chapter = media.current();
        if (chapter != null && !chapter.albumTitle.isEmpty() && !chapter.albumTitle.equals(media.audiobookEdition().title)) {
            sheet.entity(new Catalog.Item(chapter.id, "audiobook", "Запись «" + chapter.albumTitle + "»",
                    chapter.subtitle, "", chapter.image, "", chapter.url));
        }
        sheet.group(entries).show(dialog.getWindow());
    }

    private void updateTime(int position, int duration) {
        int left = Math.max(0,duration-position);
        if (elapsedSecond != position/1000) {
            elapsedSecond = position/1000;
            elapsed.setText(clock(position));
        }
        if (remainingSecond != left/1000) {
            remainingSecond = left/1000;
            remaining.setText("−" + clock(left));
        }
    }

    private static String clock(int millis) {
        int seconds = Math.max(0, millis) / 1000;
        return seconds >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
}
