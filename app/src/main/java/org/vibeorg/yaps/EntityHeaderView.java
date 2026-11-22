package org.vibeorg.yaps;

import android.annotation.TargetApi;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ScrollView;

import java.util.Locale;

/** The MovieLayout, EntityCoverLayout and PersonLayout headers from the Swift screens. */
final class EntityHeaderView extends FrameLayout {
    private static final float[] SCRIM = {
            0, .009f, .036f, .082f, .147f, .232f, .332f, .443f,
            .557f, .668f, .768f, .853f, .918f, .964f, .991f, 1,
    };
    private static final float[] MOVIE_TOP_ALPHA = {
            .6f, .551f, .503f, .456f, .411f, .366f, .323f, .281f,
            .24f, .201f, .164f, .128f, .093f, .06f, .029f, 0,
    };
    private static final float[] MOVIE_TOP_STOPS = {
            0, .11742f, .21456f, .29442f, .36f, .41433f, .4604f, .50122f,
            .53981f, .57916f, .6223f, .67223f, .73196f, .80449f, .89283f, 1,
    };

    private final MainActivity host;
    private final boolean movie;
    private final boolean person;
    private final boolean filmPerson;
    private final boolean book;
    private final View art;
    private final View fade;
    private final View backdrop;
    private final View movieTop;
    private final LinearLayout info;
    private float bookAspect;

    static View create(MainActivity host, Catalog.Item item) {
        return new EntityHeaderView(host, item, null);
    }

    static View movie(MainActivity host, Catalog.Item item, FilmFacts facts) {
        return new EntityHeaderView(host, item, facts);
    }

    static void bindToolbar(MainActivity host, LinearLayout toolbar, ScrollView scroll,
                            Catalog.Item item, View back, View share, View close) {
        boolean movie = host.isVideo(item);
        toolbar.setGravity(Gravity.TOP);
        int button = host.dp(40);
        LinearLayout.LayoutParams buttonFrame = new LinearLayout.LayoutParams(button, button);
        TextView caption = new TextView(host);
        caption.setId(R.id.detail_toolbar_title);
        caption.setText(item.title);
        caption.setTypeface(IosAssets.display(host, true));
        caption.setTextSize(movie ? movieTitleSize(item.title) : 24);
        caption.setIncludeFontPadding(false);
        caption.setTextColor(Color.WHITE);
        caption.setMaxLines(movie ? 2 : 1);
        caption.setEllipsize(TextUtils.TruncateAt.END);
        if (Build.VERSION.SDK_INT >= 28) caption.setAccessibilityHeading(true);
        final View marker;
        if (movie) {
            FrameLayout.LayoutParams barFrame = (FrameLayout.LayoutParams) toolbar.getLayoutParams();
            String logo = scroll instanceof MovieDetailView ? ((MovieDetailView) scroll).titleLogo() : "";
            boolean hasLogo = logo.startsWith("https://");
            barFrame.height = Math.max(hasLogo ? host.dp(88) : button, caption.getLineHeight() * 2);
            toolbar.setLayoutParams(barFrame);
            int availableWidth = Math.min(host.dp(1100), host.getResources().getDisplayMetrics().widthPixels);
            int titleWidth = Math.max(1, Math.min(host.dp(229), availableWidth - host.dp(126)));
            if (hasLogo) {
                FrameLayout slot = new FrameLayout(host);
                slot.addView(caption, new FrameLayout.LayoutParams(-1, -2));
                ImageView picture = new ImageView(host) {
                    @Override public void setImageBitmap(Bitmap bitmap) {
                        super.setImageBitmap(bitmap);
                        if (bitmap != null) caption.setVisibility(View.INVISIBLE);
                    }
                };
                picture.setScaleType(ImageView.ScaleType.FIT_START);
                picture.setContentDescription(item.title);
                slot.addView(picture, new FrameLayout.LayoutParams(Math.min(host.dp(188), titleWidth), -1));
                toolbar.addView(slot, new LinearLayout.LayoutParams(titleWidth, -1));
                picture.post(() -> host.loadRemoteArtwork(logo, picture));
                marker = slot;
            } else {
                toolbar.addView(caption, new LinearLayout.LayoutParams(titleWidth, -2));
                marker = caption;
            }
            toolbar.addView(new View(host), new LinearLayout.LayoutParams(0, 1, 1));
            toolbar.addView(share, buttonFrame);
            LinearLayout.LayoutParams last = new LinearLayout.LayoutParams(button, button);
            last.leftMargin = host.dp(6);
            toolbar.addView(close, last);
            marker.setPivotX(0);
            marker.setPivotY(0);
        } else {
            toolbar.addView(back, buttonFrame);
            LinearLayout summary = new LinearLayout(host);
            summary.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams frame = new LinearLayout.LayoutParams(0, button, 1);
            frame.leftMargin = host.dp(8);
            toolbar.addView(summary, frame);
            boolean person = item.type.equals("artist") || item.type.equals("person");
            if (!IosAssets.artworkKey(item).isEmpty() || !item.image.isEmpty()) {
                LinearLayout.LayoutParams artwork = new LinearLayout.LayoutParams(button, button);
                artwork.rightMargin = host.dp(8);
                summary.addView(host.art(item, person ? 20 : 6), artwork);
            }
            summary.addView(caption, new LinearLayout.LayoutParams(-1, -2));
            marker = summary;
        }
        Runnable update = () -> {
            if (marker.getParent() != toolbar) return;
            float offset = scroll.getScrollY();
            if (movie) {
                float scale = 1 - .3f * clamp(offset / host.dp(240));
                marker.setScaleX(scale);
                marker.setScaleY(scale);
                toolbar.setBackgroundColor(Color.argb(Math.round(160 * clamp(offset / host.dp(120))), 0, 0, 0));
            } else {
                View title = scroll.findViewById(R.id.detail_entity_title);
                float titleTop = title == null ? 0 : ((View) title.getParent()).getTop();
                float reveal = clamp((offset - titleTop + host.dp(22)) / host.dp(90));
                marker.setAlpha(reveal);
                marker.setTranslationY(host.dp(8) * (1 - reveal));
                marker.setImportantForAccessibility(reveal == 0
                        ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                toolbar.setBackgroundColor(Color.argb(Math.round(200 * clamp(
                        (offset - titleTop + host.dp(122)) / host.dp(80))), 0, 0, 0));
            }
        };
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> update.run());
        // A restored tab may already be scrolled when this toolbar is attached.
        marker.setAlpha(movie ? 1 : 0);
        scroll.post(update);
    }

    private static float clamp(float value) {
        return Math.max(0, Math.min(1, value));
    }

    private EntityHeaderView(MainActivity host, Catalog.Item item, FilmFacts facts) {
        super(host);
        this.host = host;
        movie = item.type.equals("movie") || item.type.equals("series") || item.type.equals("episode");
        person = item.type.equals("artist") || item.type.equals("person");
        String role = item.subtitle.toLowerCase(Locale.ROOT);
        filmPerson = item.type.equals("person") && (item.id.startsWith("person-")
                || role.contains("актёр") || role.contains("режисс"));
        book = item.type.equals("book");
        setClipChildren(false);

        String imageKey = artworkKey(item);
        if (movie) {
            Catalog.Item hero = item;
            if (facts != null && facts.backdrop.startsWith("https://")) {
                hero = new Catalog.Item("still-" + item.id, item.type, item.title, "", "", facts.backdrop, "", "");
                imageKey = "";
            }
            art = photo(hero, imageKey);
            addView(art);
            View mirrored = photo(hero, imageKey);
            mirrored.setScaleY(-1);
            backdrop = blurred(mirrored, 50);
            addView(backdrop);
            fade = scrim(new float[]{0, 1, 1}, new float[]{0, .7f, 1}, 0);
            addView(fade);
            movieTop = scrim(MOVIE_TOP_ALPHA, MOVIE_TOP_STOPS, 0);
            addView(movieTop);
        } else if (person) {
            art = personPhoto(item, imageKey);
            addView(art);
            fade = scrim(SCRIM, null, 0);
            addView(fade);
            backdrop = null;
            movieTop = null;
        } else {
            backdrop = blurred(photo(item, imageKey), 50);
            addView(backdrop);
            fade = scrim(SCRIM, null, .3f);
            addView(fade);
            art = new CoverFace(photo(item, imageKey), book);
            addView(art);
            movieTop = null;
        }

        setId(R.id.detail_header);
        art.setId(R.id.detail_cover);
        bookAspect = book ? aspect(imageKey) : 1;
        if (book && imageKey.isEmpty() && !item.image.isEmpty()) {
            View face = ((CoverFace) art).getChildAt(0);
            if (face instanceof ImageView) watchCoverAspect((ImageView) face);
        }
        info = new LinearLayout(host);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(host.dp(movie ? 48 : 16), 0, host.dp(16), host.dp(movie || item.type.equals("person") ? 24 : 0));
        if (movie) {
            String leadText = facts == null ? lead(item.description) : facts.lead;
            String metaText = facts == null ? item.subtitle : facts.metadata();
            if (facts != null && !facts.accent.isEmpty()) {
                TextView accent = text(facts.accent, 15, 20, MainActivity.INK);
                accent.setPadding(0, 0, 0, host.dp(8));
                info.addView(accent);
            }
            if (!leadText.isEmpty()) info.addView(headline(leadText, 24));
            if (!metaText.isEmpty()) {
                TextView meta = text(metaText, 15, 20, MainActivity.SUBTLE);
                LinearLayout.LayoutParams metaParams = new LinearLayout.LayoutParams(-1, -2);
                metaParams.topMargin = leadText.isEmpty() ? 0 : host.dp(16);
                info.addView(meta, metaParams);
            }
        } else {
            TextView entityTitle = headline(item.title, entityTitleSize(item.title));
            entityTitle.setId(R.id.detail_entity_title);
            if (Build.VERSION.SDK_INT >= 28) entityTitle.setAccessibilityHeading(true);
            info.addView(entityTitle);
            if (!person && !item.type.equals("playlist") && !item.subtitle.isEmpty()) {
                LinearLayout.LayoutParams meta = new LinearLayout.LayoutParams(-1, -2);
                meta.topMargin = host.dp(12);
                info.addView(creator(item), meta);
            }
        }
        addView(info);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        if (width == 0) width = getResources().getDisplayMetrics().widthPixels;
        float widthScale = width / (402f * getResources().getDisplayMetrics().density);

        int infoTop;
        if (movie) {
            int cover = Math.min(Math.round(width * 4f / 3f),
                    getResources().getDisplayMetrics().heightPixels);
            int overlap = host.dp(101);
            frame(art, width, cover, 0, 0);
            frame(backdrop, width, cover, 0, cover);
            frame(fade, width, cover + overlap, 0, cover - overlap);
            frame(movieTop, width, host.dp(130), 0, 0);
            infoTop = cover - host.dp(80);
        } else if (person) {
            int cover = Math.round(width * (filmPerson ? 1.25f : 1f));
            int scrimHeight = Math.round(cover * .3573f);
            frame(art, width, cover, 0, 0);
            frame(fade, width, scrimHeight, 0, cover - scrimHeight);
            infoTop = cover - host.dp(79);
        } else {
            int coverTop = host.dp(106.5f * widthScale);
            int coverHeight = host.dp((book ? 324f : 247f) * widthScale);
            int coverWidth = Math.round(coverHeight * bookAspect);
            ((CoverFace) art).radius = book ? coverHeight * 12f / 192f : host.dp(18f * widthScale);
            frame(art, coverWidth, coverHeight, (width - coverWidth) / 2, coverTop);
            infoTop = coverTop + coverHeight + host.dp(16);
        }
        info.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int height = infoTop + info.getMeasuredHeight();
        frame(info, width, info.getMeasuredHeight(), 0, infoTop);
        if (!movie && !person) {
            int backgroundHeight = height + host.dp(52);
            frame(backdrop, width, backgroundHeight, 0, 0);
            frame(fade, width, backgroundHeight, 0, 0);
        }
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(resolveSize(height, heightSpec), MeasureSpec.EXACTLY));
    }

    private void frame(View view, int width, int height, int x, int y) {
        LayoutParams layout = (LayoutParams) view.getLayoutParams();
        layout.width = width;
        layout.height = height;
        layout.gravity = Gravity.TOP | Gravity.LEFT;
        layout.leftMargin = x;
        layout.topMargin = y;
    }

    private String artworkKey(Catalog.Item item) {
        if (movie) return IosAssets.recentArtworkKey(item);
        switch (item.id) {
            case "graeber-truth": return "mockBookGraeberTruth";
            case "bullshit-jobs": return "mockChipBookCover";
            case "zamirovskaya-things": return "mockBookZamirovskaya";
            case "fedorova-35-july": return "mockBookFedorova";
            default: return IosAssets.artworkKey(item);
        }
    }

    private View photo(Catalog.Item item, String key) {
        return key.isEmpty() ? host.art(item, 0) : host.exactArtwork(key, 0);
    }

    private View personPhoto(Catalog.Item item, String key) {
        if (key.isEmpty() && item.image.isEmpty()) {
            String initial = item.title.isEmpty() ? "" : new String(Character.toChars(item.title.codePointAt(0)));
            TextView letter = headline(initial.toUpperCase(Locale.ROOT), 40);
            letter.setTextColor(MainActivity.SUBTLE);
            letter.setBackgroundColor(MainActivity.PANEL);
            letter.setGravity(Gravity.CENTER);
            return letter;
        }
        View photo = photo(item, key);
        if (filmPerson && photo instanceof ImageView) {
            ColorMatrix gray = new ColorMatrix();
            gray.setSaturation(0);
            ((ImageView) photo).setColorFilter(new ColorMatrixColorFilter(gray));
        }
        return photo;
    }

    private float aspect(String key) {
        Drawable draw = IosAssets.image(host, key, 192);
        float ratio = draw == null || draw.getIntrinsicHeight() <= 0
                ? 2f / 3f : draw.getIntrinsicWidth() / (float) draw.getIntrinsicHeight();
        return Math.max(.6f, Math.min(.75f, ratio));
    }

    private void watchCoverAspect(ImageView photo) {
        // ImageView requests a layout when a downloaded drawable supplies its intrinsic dimensions.
        photo.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View view, int left, int top, int right, int bottom,
                                                 int oldLeft, int oldTop, int oldRight, int oldBottom) {
                Drawable draw = photo.getDrawable();
                if (draw == null || draw.getIntrinsicHeight() <= 0) return;
                photo.removeOnLayoutChangeListener(this);
                float ratio = Math.max(.6f, Math.min(.75f, draw.getIntrinsicWidth() / (float) draw.getIntrinsicHeight()));
                if (Math.abs(ratio - bookAspect) > .001f) {
                    bookAspect = ratio;
                    post(EntityHeaderView.this::requestLayout);
                }
            }
        });
    }

    private View creator(Catalog.Item item) {
        boolean writer = item.type.equals("book") && !item.subtitle.isEmpty();
        boolean musician = item.type.equals("album") && item.relatedId.matches("[0-9]+");
        if (!writer && !musician) return text(item.subtitle, 15, 20, Color.WHITE);
        String nameText = writer ? item.subtitle.split(",", 2)[0].trim() : item.subtitle;
        Catalog.Item artist = writer
                ? new Catalog.Item("name-" + nameText, "person", nameText, "Писатель", "", "", "", "")
                : new Catalog.Item("dz-" + item.relatedId, "artist", nameText, "", "", "", "", "");
        LinearLayout metadata = new LinearLayout(host);
        metadata.setGravity(Gravity.CENTER_VERTICAL);
        String avatar = IosAssets.artworkKey(artist);
        if (!avatar.isEmpty()) {
            LinearLayout.LayoutParams avatarParams = new LinearLayout.LayoutParams(host.dp(40), host.dp(40));
            avatarParams.rightMargin = host.dp(8);
            metadata.addView(host.exactArtwork(avatar, 20), avatarParams);
        }
        TextView name = text(item.subtitle, 15, 20, Color.WHITE);
        metadata.setContentDescription(artist.title);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        metadata.addView(name);
        metadata.setOnClickListener(view -> host.open(artist));
        metadata.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(.97f).scaleY(.97f).setDuration(80).start();
            } else if (event.getActionMasked() == MotionEvent.ACTION_UP
                    || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1).scaleY(1).setDuration(130).start();
            }
            return false;
        });
        return metadata;
    }

    private TextView headline(String value, int size) {
        TextView label = text(value, size, size, Color.WHITE);
        label.setTypeface(IosAssets.display(host, true));
        label.setLetterSpacing(size == 24 ? .015f : 0);
        setLineHeight(label, size);
        return label;
    }

    private TextView text(String value, int size, int lineHeight, int color) {
        TextView view = new TextView(host);
        view.setText(value);
        view.setTextColor(color);
        view.setTypeface(IosAssets.text(host, false));
        view.setTextSize(size);
        view.setIncludeFontPadding(false);
        setLineHeight(view, lineHeight);
        return view;
    }

    private void setLineHeight(TextView view, int height) {
        if (Build.VERSION.SDK_INT >= 28) view.setLineHeight(host.dp(height));
        else view.setLineSpacing(host.dp(height) - view.getPaint().getFontSpacing(), 1);
    }

    private static int entityTitleSize(String value) {
        int size = value.codePointCount(0, value.length());
        return size <= 14 ? 40 : size <= 24 ? 32 : size <= 40 ? 28 : 24;
    }

    private static int movieTitleSize(String value) {
        int size = value.codePointCount(0, value.length());
        return size <= 8 ? 40 : size <= 14 ? 32 : size <= 22 ? 28 : 24;
    }

    static String descriptionAfterLead(String text) {
        return text.substring(lead(text).length()).trim();
    }

    static String lead(String description) {
        int end = description.length();
        for (int i = 0; i < end; i++) {
            char c = description.charAt(i);
            if (c == '\n' || ((c == '.' || c == '!' || c == '?' || c == '…')
                    && (i + 1 == end || Character.isWhitespace(description.charAt(i + 1))))) {
                return description.substring(0, c == '\n' ? i : i + 1);
            }
        }
        return description;
    }

    private View blurred(View photo, int radiusDp) {
        FrameLayout layer;
        if (Build.VERSION.SDK_INT >= 31) {
            layer = new FrameLayout(host);
            applyBlur(layer, host.dp(radiusDp));
        } else {
            layer = new SampledBlur(photo, radiusDp);
        }
        layer.addView(photo, new LayoutParams(-1, -1));
        return layer;
    }

    @TargetApi(31)
    private static void applyBlur(View view, int pixels) {
        view.setRenderEffect(RenderEffect.createBlurEffect(pixels, pixels, Shader.TileMode.CLAMP));
    }

    private View scrim(float[] opacity, float[] stops, float dim) {
        int[] colors = new int[opacity.length];
        for (int i = 0; i < colors.length; i++) {
            colors[i] = Color.argb(Math.round((dim + (1 - dim) * opacity[i]) * 255), 0, 0, 0);
        }
        return new View(host) {
            private final Paint paint = new Paint();
            @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
                paint.setShader(new LinearGradient(0, 0, 0, Math.max(h, 1),
                        colors, stops, Shader.TileMode.CLAMP));
            }

            @Override protected void onDraw(Canvas canvas) {
                canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
            }
        };
    }

    private final class CoverFace extends FrameLayout {
        private final boolean book;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private float radius;

        CoverFace(View cover, boolean book) {
            super(host);
            this.book = book;
            addView(cover, new LayoutParams(-1, -1));
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            shape.reset();
            RectF bounds = new RectF(0, 0, width, height);
            float left = book ? 0 : radius;
            shape.addRoundRect(bounds, new float[]{left, left, radius, radius, radius, radius, left, left},
                    Path.Direction.CW);
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            int saved = canvas.save();
            canvas.clipPath(shape);
            super.dispatchDraw(canvas);
            if (book) {
                float spine = 20f * getHeight() / 192f;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.WHITE);
                paint.setShader(new LinearGradient(0, 0, Math.max(1, spine), 0,
                        new int[]{0x66000000, 0x24000000, Color.TRANSPARENT}, null, Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, spine, getHeight(), paint);
                paint.setShader(null);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0x14ffffff);
            paint.setStrokeWidth(1.34f * getResources().getDisplayMetrics().density);
            canvas.drawPath(shape, paint);
            canvas.restoreToCount(saved);
        }
    }

    /** Android 8–11 lack RenderEffect. Rebuild a small filtered texture when the cover changes. */
    private final class SampledBlur extends FrameLayout {
        private final View photo;
        private final int radiusDp;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private Bitmap filtered;
        private Drawable previous;
        private int lastWidth;
        private int lastHeight;
        private final RectF output = new RectF();

        SampledBlur(View photo, int radiusDp) {
            super(host);
            this.photo = photo;
            this.radiusDp = radiusDp;
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            Drawable current = photo instanceof ImageView ? ((ImageView) photo).getDrawable() : null;
            int width = getWidth();
            int height = getHeight();
            if (width == 0 || height == 0) return;
            if (filtered == null || current != previous || width != lastWidth || height != lastHeight) {
                int stride = Math.max(1, host.dp(8));
                int w = Math.max(1, (width + stride - 1) / stride);
                int h = Math.max(1, (height + stride - 1) / stride);
                filtered = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                Canvas sampled = new Canvas(filtered);
                sampled.scale(w / (float) width, h / (float) height);
                super.dispatchDraw(sampled);
                SampledBackdrop.blur(filtered, Math.max(1, radiusDp / 8));
                previous = current;
                lastWidth = width;
                lastHeight = height;
            }
            output.set(0, 0, width, height);
            canvas.drawBitmap(filtered, null, output, paint);
        }
    }

}
