package org.vibeorg.yaps;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.List;
import java.util.ArrayList;
import java.util.Collections;

/** The current track and artist above the personal station wheel. */
final class PersonalWaveHero extends FrameLayout {
    private final MainActivity host;
    private final ServiceView.Session session;
    private List<Catalog.Item> stations;
    private final List<Catalog.Item> roots;
    private final ServiceView service;
    private final List<Catalog.Item> ancestors = new ArrayList<>();
    private final LinearLayout navigation;
    private final TextView back, nested;
    private final ScrollView replyScroll;
    private final WaveReplyView reply;
    private int index;
    private final ServiceView.ShaderLoop shader;
    private final View shaderFade;
    private final PortraitMask mask;
    private final Photo portrait;
    private final WaveArtistTitle name;
    private final FrameLayout cover, mini;
    private final TextView trackName, caption, empty;
    private final ImageView play;
    private StationDrum drum;
    private int inset;
    private Catalog.Item station, track;
    private boolean imageVisible, cutout;
    private String requestedPhoto = "";
    private Boolean shownPlaying;

    PersonalWaveHero(MainActivity host, ServiceView service, int statusInset, ServiceView.Session session) {
        super(host);
        this.host = host;
        this.inset = statusInset;
        this.session = session;
        this.service = service;
        roots = host.personalStations();
        stations = roots;
        IosShelfUi ui = new IosShelfUi(host);
        shader = new ServiceView.ShaderLoop(host);
        shader.setId(R.id.service_wave_shader);
        addView(shader);
        shaderFade = new View(host);
        shaderFade.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        shaderFade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0,0,0x22000000,0x88000000,Color.BLACK}));
        addView(shaderFade);
        mask = new PortraitMask(host);
        addView(mask);
        portrait = new Photo();
        mask.addView(portrait);
        mask.setOnTouchListener(new OnTouchListener() {
            float x, y;
            public boolean onTouch(View v, MotionEvent event) {
                if (track == null) return false;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        x = event.getX(); y = event.getY(); return true;
                    case MotionEvent.ACTION_UP:
                        float dx = event.getX() - x, dy = event.getY() - y;
                        if (Math.abs(dx) > Math.max(host.dp(36), Math.abs(dy))) stepTrack(dx < 0 ? 1 : -1);
                        else if (Math.hypot(dx, dy) < ViewConfiguration.get(host).getScaledTouchSlop()) v.performClick();
                        return true;
                    default: return true;
                }
            }
        });
        mask.setOnClickListener(v -> openArtist());
        name = new WaveArtistTitle(host);
        name.setId(R.id.wave_artist_name);
        addView(name);
        name.setOnClickListener(v -> openArtist());
        caption = ui.text("Артист", 15, 0xbfffffff, false);
        caption.setGravity(Gravity.CENTER);
        addView(caption);
        cover = new FrameLayout(host);
        cover.setContentDescription("Открыть плеер");
        cover.setOnClickListener(v -> openPlayer());
        addView(cover);
        mini = new FrameLayout(host);
        mini.setBackground(ui.capsule(0x14ffffff, 28));
        mini.setOnClickListener(v -> openPlayer());
        trackName = ui.text("", 17, Color.WHITE, true);
        trackName.setGravity(Gravity.CENTER_VERTICAL);
        trackName.setSingleLine();
        trackName.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams textBox = new LayoutParams(-1,-1);
        textBox.setMargins(host.dp(20), 0, host.dp(60), 0);
        mini.addView(trackName, textBox);
        play = new ImageView(host);
        play.setId(R.id.service_my_vibe_play);
        play.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = host.dp(16);
        play.setPadding(pad,pad,pad,pad);
        play.setOnClickListener(v -> host.playStation(station));
        mini.addView(play,new LayoutParams(host.dp(56),-1,Gravity.RIGHT));
        addView(mini);
        empty = ui.headline("", 24, Color.WHITE);
        empty.setGravity(Gravity.CENTER);
        addView(empty);

        replyScroll = new ScrollView(host);
        replyScroll.setVerticalScrollBarEnabled(false);
        reply = new WaveReplyView(host);
        replyScroll.addView(reply,new ScrollView.LayoutParams(-1,-2));
        addView(replyScroll);
        navigation = ui.row();
        navigation.setId(R.id.wave_contexts);
        navigation.setGravity(Gravity.CENTER);
        back = navButton(ui, "Назад", this::leaveContext);
        nested = navButton(ui, "Ещё станции", this::enterContext);
        navigation.addView(back);
        navigation.addView(nested);
        addView(navigation);
        for (String id : new ArrayList<>(session.personalPath)) {
            Catalog.Item parent = item(stations,id);
            if (parent == null || children(parent).isEmpty()) break;
            ancestors.add(parent);
            stations = children(parent);
        }
        rememberPath();
        int initial = ancestors.isEmpty() ? session.stationIndex : indexOf(stations,session.nestedSelection);
        setPhotoVisible(false);
        rebuildDrum(initial);
    }

    private TextView navButton(IosShelfUi ui, String label, Runnable action) {
        TextView button = ui.text(label,14,Color.WHITE,true);
        button.setGravity(Gravity.CENTER);
        button.setPadding(host.dp(12),0,host.dp(12),0);
        button.setOnClickListener(v -> action.run());
        button.setBackground(ui.capsule(0x21ffffff,20));
        LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(-2,-1);
        slot.setMargins(host.dp(2),0,host.dp(2),0);
        button.setLayoutParams(slot);
        return button;
    }

    private List<Catalog.Item> children(Catalog.Item parent) {
        if (parent == null) return Collections.emptyList();
        List<Catalog.Item> eligible = new ArrayList<>(host.personalNestedStations(parent));
        eligible.removeIf(value -> value.key().equals(parent.key()) || item(ancestors,value.id) != null);
        return eligible;
    }

    private static Catalog.Item item(List<Catalog.Item> items,String id) {
        for (Catalog.Item value : items) if (value.id.equals(id)) return value;
        return null;
    }

    private static int indexOf(List<Catalog.Item> items,String id) {
        for (int i=0;i<items.size();i++) if (items.get(i).id.equals(id)) return i;
        return 0;
    }

    private void rememberPath() {
        session.personalPath.clear();
        for (Catalog.Item ancestor : ancestors) session.personalPath.add(ancestor.id);
    }

    private void enterContext() {
        List<Catalog.Item> next = children(station);
        if (next.isEmpty()) return;
        ancestors.add(station);
        rememberPath();
        stations = next;
        rebuildDrum(0);
    }

    private void leaveContext() {
        if (ancestors.isEmpty()) return;
        Catalog.Item previous = ancestors.remove(ancestors.size()-1);
        rememberPath();
        stations = ancestors.isEmpty() ? roots : children(ancestors.get(ancestors.size()-1));
        rebuildDrum(indexOf(stations,previous.id));
    }

    private void rebuildDrum(int initial) {
        if (drum != null) removeView(drum);
        index = Math.max(0, Math.min(stations.size() - 1, initial));
        drum = stations.isEmpty() ? null : new StationDrum(host, stations.size(), index,
                i -> service.stationPetal(WaveStation.personal(stations.get(i),i)), this::select,
                i -> host.playStation(stations.get(i)));
        if (drum != null) { drum.setId(R.id.service_vibe_drum); addView(drum); }
        select(index);
    }

    void setStatusInset(int inset) {
        if (this.inset != inset) { this.inset = inset; requestLayout(); }
    }

    private void select(int index) {
        this.index = index;
        Catalog.Item selected = stations.isEmpty() ? null : stations.get(index);
        if (selected != station) bindTrack(null);
        station = selected;
        if (ancestors.isEmpty()) session.stationIndex = index;
        else session.nestedSelection = station == null ? "" : station.id;
        boolean more = !children(station).isEmpty();
        back.setVisibility(ancestors.isEmpty() ? GONE : VISIBLE);
        nested.setVisibility(more ? VISIBLE : GONE);
        navigation.setVisibility(more || !ancestors.isEmpty() ? VISIBLE : GONE);
        updatePlayback(host.chromeMusic(), host.chromeMusicPlaying());
    }

    void updatePlayback(Catalog.Item active, boolean playing) {
        List<Catalog.Item> tracks = station == null ? java.util.Collections.emptyList() : host.personalStationTracks(station);
        boolean current = station != null && host.isCurrentStation(station);
        Catalog.Item next = current && active != null && "track".equals(active.type)
                ? active : tracks.isEmpty() ? null : tracks.get(0);
        if (track != next && (track == null || next == null || !track.key().equals(next.key()))) bindTrack(next);
        boolean haveTrack = next != null;
        empty.setText(station == null ? "Пока нет станций" : "В станции пока нет треков");
        empty.setVisibility(haveTrack ? GONE : VISIBLE);
        cover.setVisibility(haveTrack ? VISIBLE : GONE);
        mini.setVisibility(haveTrack ? VISIBLE : GONE);
        name.setVisibility(haveTrack ? VISIBLE : GONE);
        caption.setVisibility(haveTrack && !imageVisible && !next.subtitle.isEmpty() ? VISIBLE : GONE);
        boolean audible = playing && current;
        if (shownPlaying == null || shownPlaying != audible) {
            shownPlaying = audible;
            IosAssets.apply(play, audible ? "iconPause" : "iconPlay");
            play.setContentDescription(audible ? "Пауза" : "Слушать Мою волну");
        }
    }

    private void bindTrack(Catalog.Item next) {
        track = next;
        reply.bind(next);
        replyScroll.setVisibility(reply.getVisibility());
        cover.removeAllViews();
        requestedPhoto = "";
        portrait.setTag(null);
        portrait.setImageDrawable(null);
        setPhotoVisible(false);
        if (next == null) return;
        name.setText(next.subtitle);
        name.setEnabled(!next.artistId.isEmpty());
        trackName.setText(next.title.replaceFirst("(?iu)\\s*[\\[(](?:feat\\.?|ft\\.?)\\s+[^\\])]+[\\])]$", ""));
        mini.setContentDescription("Открыть плеер · " + trackName.getText());
        View artwork = host.art(next, 10);
        cover.addView(artwork,new LayoutParams(-1,-1));
        String bucket = next.waveBucket.isEmpty() ? station.waveBucket : next.waveBucket;
        int base = WaveStation.personal(station, index).fill;
        if (!bucket.isEmpty()) tint(Color.parseColor(bucket));
        else if (artwork instanceof ImageView) ArtworkColor.bind((ImageView)artwork, base, color -> {
            if (track == next) tint(color);
        });
        else tint(base);
        requestPhoto(!next.waveCutout.isEmpty() ? next.waveCutout : next.artistImage, !next.waveCutout.isEmpty());
    }

    private void tint(int bucket) {
        name.setTextColor(artistInk(bucket));
        // Keep the original animation's changing luminance while applying the selected context hue.
        float[] matrix = new float[20];
        int[] channels = {Color.red(bucket),Color.green(bucket),Color.blue(bucket)};
        for (int i=0;i<channels.length;i++) {
            float strength = (.16f + .84f*channels[i]/255f) * 1.7f;
            matrix[i*5] = .2126f*strength;
            matrix[i*5+1] = .7152f*strength;
            matrix[i*5+2] = .0722f*strength;
        }
        matrix[18] = 1;
        Paint shaderPaint = new Paint();
        shaderPaint.setColorFilter(new android.graphics.ColorMatrixColorFilter(matrix));
        shader.setLayerPaint(shaderPaint);
        setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{
                Color.rgb(Color.red(bucket)*42/100,Color.green(bucket)*42/100,Color.blue(bucket)*42/100),
                Color.rgb(Color.red(bucket)/6,Color.green(bucket)/6,Color.blue(bucket)/6), Color.BLACK}));
    }

    /** Preserve the bucket's hue and HSL saturation, replacing only lightness with .95. */
    static int artistInk(int bucket) {
        float r = Color.red(bucket)/255f, g = Color.green(bucket)/255f, b = Color.blue(bucket)/255f;
        float max = Math.max(r, Math.max(g,b)), min = Math.min(r,Math.min(g,b)), delta=max-min;
        if (delta == 0) return Color.rgb(242,242,242);
        float lightness = (max+min)/2;
        float chroma = .1f * delta / (1f-Math.abs(2*lightness-1));
        float offset = .95f - chroma/2;
        return Color.rgb(Math.round(255*(offset + chroma*(r-min)/delta)),
                Math.round(255*(offset + chroma*(g-min)/delta)), Math.round(255*(offset + chroma*(b-min)/delta)));
    }

    private void requestPhoto(String url, boolean isolated) {
        requestedPhoto = url;
        cutout = isolated;
        GradientDrawable outline = new GradientDrawable();
        outline.setShape(isolated ? GradientDrawable.RECTANGLE : GradientDrawable.OVAL);
        outline.setColor(Color.TRANSPARENT);
        portrait.setBackground(outline);
        portrait.setClipToOutline(!isolated);
        portrait.setScaleType(isolated ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
        if (!url.isEmpty()) portrait.post(() -> {
            if (url.equals(requestedPhoto)) host.loadRemoteArtwork(url,portrait);
        });
    }

    private void setPhotoVisible(boolean visible) {
        imageVisible = visible;
        mask.setVisibility(visible ? VISIBLE : INVISIBLE);
        caption.setVisibility(!visible && track != null && !track.subtitle.isEmpty() ? VISIBLE : GONE);
        shader.setAlpha(visible ? .68f : .31f);
        requestLayout();
    }

    private void openArtist() {
        if (track == null || track.artistId.isEmpty()) return;
        host.openPersonalArtist(track);
    }

    private void openPlayer() {
        if (track == null) return;
        if (!host.isCurrentStation(station)) host.playStation(station);
        if (host.isCurrentStation(station)) host.openChromePlayer();
    }

    private void stepTrack(int direction) {
        if (!host.isCurrentStation(station)) host.playStation(station);
        if (host.isCurrentStation(station)) host.stepChromeTrack(direction);
    }

    private final class Photo extends ImageView implements Artwork.Receiver {
        Photo() { super(PersonalWaveHero.this.host); setId(R.id.wave_artist_photo); }
        @Override public void setImageDrawable(Drawable image) {
            super.setImageDrawable(image);
            if (image != null) setPhotoVisible(true);
        }
        @Override public void artworkUnavailable() {
            if (cutout && track != null && !track.artistImage.isEmpty() && !track.artistImage.equals(requestedPhoto))
                requestPhoto(track.artistImage,false);
            else setPhotoVisible(false);
        }
    }

    private static final class PortraitMask extends FrameLayout {
        private final Paint fade = new Paint();
        private final int fadeHeight;
        PortraitMask(MainActivity context) {
            super(context);
            fadeHeight = context.dp(56);
            fade.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        }
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) {
            super.onSizeChanged(w,h,oldW,oldH);
            if (h > 0) fade.setShader(new LinearGradient(0,Math.max(0,h-fadeHeight),0,h,
                    Color.WHITE,Color.TRANSPARENT, Shader.TileMode.CLAMP));
        }
        @Override protected void dispatchDraw(Canvas canvas) {
            int layer = canvas.saveLayer(0,0,getWidth(),getHeight(),null);
            super.dispatchDraw(canvas);
            canvas.drawRect(0,Math.max(0,getHeight()-fadeHeight),getWidth(),getHeight(),fade);
            canvas.restoreToCount(layer);
        }
    }

    private void box(View v, int width,int height, int left,int top) {
        LayoutParams lp = (LayoutParams)v.getLayoutParams();
        lp.width = Math.max(1,width); lp.height = Math.max(1,height);
        lp.leftMargin = left; lp.topMargin = top;
    }

    private void measureCompact(int w, int h, int top, int drumTop, int desiredReply) {
        int edge = host.dp(16), gap = host.dp(6);
        int navHeight = navigation.getVisibility() == VISIBLE ? host.dp(32) : 0;
        int navTop = drumTop-navHeight;
        int rowHeight = host.dp(44);
        int space = Math.max(0, navTop-top);
        // Share one transport row between cover and mini-player when stacking would hide the wheel.
        int replyHeight = Math.min(desiredReply,Math.max(host.dp(36),space-host.dp(64)-rowHeight-3*gap));
        int rowTop = navTop-gap-rowHeight-(desiredReply>0 ? replyHeight+gap : 0);
        int artistHeight = Math.max(1,rowTop-top-gap);
        int artSize = Math.min(host.dp(136),artistHeight);
        int nameHeight = Math.min(host.dp(64),artistHeight);
        int shaderSize = Math.max(w,h);
        box(shader,shaderSize,shaderSize,(w-shaderSize)/2,(h-shaderSize)/2);
        box(shaderFade,w,h,0,0);
        box(mask,w,artistHeight,0,top);
        box(portrait,artSize,artSize,(w-artSize)/2,artistHeight-artSize);
        box(name,w-2*edge,nameHeight,edge,top);
        boolean secondary = track!=null && !imageVisible && !track.subtitle.isEmpty()
                && artistHeight>=nameHeight+host.dp(20);
        caption.setVisibility(secondary ? VISIBLE : GONE);
        box(caption,w,host.dp(20),0,top+nameHeight);
        box(cover,rowHeight,rowHeight,edge,rowTop);
        box(mini,w-2*edge-rowHeight-gap,rowHeight,edge+rowHeight+gap,rowTop);
        box(replyScroll,w-2*edge,replyHeight,edge,rowTop+rowHeight+gap);
        box(navigation,w,navHeight,0,navTop);
        box(empty,w-2*edge,artistHeight,edge,top);
        if (drum!=null) box(drum,w,host.dp(278),0,drumTop);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec), top = inset + host.dp(56);
        int drumY = Math.max(top+host.dp(208), h-host.chromeClearance()-host.dp(170));
        int navHeight = navigation.getVisibility()==VISIBLE ? host.dp(36) : 0;
        int replyWidth = Math.max(1,w-host.dp(32));
        int desiredReply = reply.desiredHeight(replyWidth);
        int chromeTop = h - host.chromeClearance();
        int maxDrumTop = chromeTop - host.dp(140); // 74dp to the caption + up to three lines and a gap.
        if (h > w && maxDrumTop - top < host.dp(206) + desiredReply + navHeight) {
            measureCompact(w,h,top,maxDrumTop,desiredReply);
            super.onMeasure(widthSpec,heightSpec);
            return;
        }
        caption.setVisibility(track != null && !imageVisible && !track.subtitle.isEmpty() ? VISIBLE : GONE);
        // A long, expanded reply remains scrollable on compact screens.
        int replyHeight = Math.min(desiredReply,Math.max(host.dp(76), (drumY-top)/2));
        int replyReserve = replyHeight > 0 ? replyHeight + host.dp(12) : 0;
        drumY = Math.max(drumY,top + host.dp(206) + replyReserve + navHeight);
        int available = drumY - top - replyReserve - navHeight;
        int coverSize = Math.max(host.dp(52),Math.min(host.dp(96), available/4));
        int miniHeight = Math.min(host.dp(56), Math.max(host.dp(44),available/4));
        int coverY = top + Math.min(host.dp(imageVisible ? 208 : 214),available - coverSize - miniHeight - host.dp(20));
        int maskHeight = Math.max(host.dp(72),coverY-top+coverSize-host.dp(12));
        int photoSize = Math.min(w-host.dp(32), Math.min(host.dp(290),maskHeight));
        int nameHeight = imageVisible ? host.dp(64) : Math.min(host.dp(190),Math.max(host.dp(64),coverY-top-host.dp(26)));
        int miniWidth = Math.min(w-host.dp(32),host.dp(imageVisible ? 320 : 338));
        int shaderSize = Math.max(w,h);
        box(shader,shaderSize,shaderSize,(w-shaderSize)/2,(h-shaderSize)/2);
        box(shaderFade,w,h,0,0);
        box(mask,w,maskHeight,0,top);
        box(portrait,photoSize,photoSize,(w-photoSize)/2,Math.min(host.dp(40),maskHeight/6));
        box(name,w-host.dp(32),nameHeight,host.dp(16),top);
        box(caption,w,host.dp(22),0,top+nameHeight);
        box(cover,coverSize,coverSize,(w-coverSize)/2,coverY);
        box(mini,miniWidth,miniHeight,(w-miniWidth)/2,coverY+coverSize+host.dp(12));
        int miniBottom = coverY+coverSize+host.dp(12)+miniHeight;
        box(replyScroll,replyWidth,replyHeight,host.dp(16),miniBottom+host.dp(12));
        box(navigation,w,navHeight,0,drumY-navHeight);
        box(empty,w-host.dp(32),maskHeight,host.dp(16),top);
        if (drum != null) box(drum,w,host.dp(278),0,drumY);
        super.onMeasure(widthSpec,heightSpec);
    }
}
