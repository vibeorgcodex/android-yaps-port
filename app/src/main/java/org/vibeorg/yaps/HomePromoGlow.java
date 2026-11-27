package org.vibeorg.yaps;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.LruCache;
import android.widget.ImageView;

/** PromoCardGlow.swift: blur the artwork's silhouette into a transparent margin, then crossfade rasters. */
final class HomePromoGlow extends ImageView {
    static final float BLUR = 40f;
    static final float PADDING = 3 * BLUR;
    private static final float RASTER_SCALE = .25f;
    private static final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(3 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };
    private final String key;
    private final MainActivity host;
    private final float widthDp, heightDp, cornerDp, scale;

    HomePromoGlow(MainActivity host, Catalog.Item item, String asset, float width, float height, float corner, float scale) {
        super(host);
        this.host = host;
        widthDp = width;
        heightDp = height;
        cornerDp = corner;
        this.scale = scale;
        key = item.key() + '|' + asset + '|' + item.image + '|' + width + '|' + height + '|' + corner + '|' + scale;
        setScaleType(ScaleType.FIT_XY);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        Bitmap cached = cache.get(key);
        if (cached != null) {
            super.setImageBitmap(cached);
            return;
        }
        host.prepareLocalArtwork(() -> {
            Drawable source = IosAssets.image(host, asset, 128);
            if (source == null) source = HomeFixture.waveArtwork(host, item, 128);
            if (source != null) renderAndPost(source);
            else if (item.image.startsWith("https://")) post(() -> host.loadRemoteArtwork(item.image, this));
        });
    }

    // Artwork supplies the real network bitmap through ImageView.setImageBitmap when it becomes available.
    @Override public void setImageBitmap(Bitmap bitmap) {
        if (bitmap != null) host.prepareLocalArtwork(() -> renderAndPost(new BitmapDrawable(getResources(), bitmap)));
    }

    private void renderAndPost(Drawable source) {
        Bitmap result = render(source, widthDp, heightDp, cornerDp, scale);
        cache.put(key, result);
        post(() -> super.setImageBitmap(result));
    }

    static Bitmap render(Drawable source, float widthDp, float heightDp, float cornerDp, float scale) {
        float width = widthDp * RASTER_SCALE, height = heightDp * RASTER_SCALE;
        float margin = PADDING * scale * RASTER_SCALE;
        int w = Math.max(1, Math.round(width + 2 * margin)), h = Math.max(1, Math.round(height + 2 * margin));
        Bitmap silhouette = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        silhouette.setDensity(Bitmap.DENSITY_NONE);
        Canvas canvas = new Canvas(silhouette);
        RectF frame = new RectF((w - width) / 2, (h - height) / 2, (w + width) / 2, (h + height) / 2);
        float corner = cornerDp * RASTER_SCALE;
        Path shape = new Path();
        shape.addRoundRect(frame, corner, corner, Path.Direction.CW);
        canvas.clipPath(shape);
        int intrinsicW = Math.max(1, source.getIntrinsicWidth()), intrinsicH = Math.max(1, source.getIntrinsicHeight());
        float zoom = Math.max(width / intrinsicW, height / intrinsicH);
        float cx = frame.centerX(), cy = frame.centerY();
        Rect previous = source.copyBounds();
        source.setBounds(Math.round(cx - intrinsicW * zoom / 2), Math.round(cy - intrinsicH * zoom / 2),
                Math.round(cx + intrinsicW * zoom / 2), Math.round(cy + intrinsicH * zoom / 2));
        source.draw(canvas);
        source.setBounds(previous);

        // Three separable box passes of this radius approximate the iOS Gaussian without losing
        // small contributions to repeated 8-bit additive blending, especially around a circular portrait.
        SampledBackdrop.blurPremultiplied(silhouette, Math.max(1, Math.round(BLUR * scale * RASTER_SCALE)));
        return silhouette;
    }
}
