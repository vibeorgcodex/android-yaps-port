package org.vibeorg.yaps;

import android.animation.ValueAnimator;
import android.content.res.AssetFileDescriptor;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.view.Surface;
import android.view.TextureView;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.io.IOException;

/** The original three-second Lumen clip, with the three-second rest between passes. */
final class HomeLumenView extends FrameLayout implements TextureView.SurfaceTextureListener {
    private final ImageView poster;
    private final TextureView video;
    private final Runnable replay = this::play;
    private Surface surface;
    private MediaPlayer player;
    private boolean failed;

    HomeLumenView(MainActivity host) {
        super(host);
        poster = new ImageView(host);
        poster.setScaleType(ImageView.ScaleType.FIT_CENTER);
        IosAssets.apply(poster, "lumenHeadPoster");
        poster.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(poster, new LayoutParams(-1, -1));
        video = new TextureView(host);
        video.setOpaque(false);
        // The H.264 compatibility copy has a black matte. Screen compositing preserves
        // the feed under the corners while the sticky header overlays scrolling artwork.
        Paint paint = new Paint();
        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SCREEN));
        video.setLayerPaint(paint);
        video.setSurfaceTextureListener(this);
        video.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        video.setAlpha(0);
        addView(video, new LayoutParams(-1, -1));
    }

    private boolean playbackVisible() {
        return surface != null && isAttachedToWindow() && hasWindowFocus()
                && getWindowVisibility() == VISIBLE && ValueAnimator.areAnimatorsEnabled();
    }

    private void syncPlayback() {
        if (!playbackVisible()) {
            releasePlayer();
            return;
        }
        if (player != null || failed) return;
        try (AssetFileDescriptor asset = getResources().getAssets().openFd("media/ios/lumenHead.mp4")) {
            MediaPlayer next = new MediaPlayer();
            player = next;
            next.setSurface(surface);
            next.setDataSource(asset.getFileDescriptor(), asset.getStartOffset(), asset.getLength());
            next.setVolume(0, 0);
            next.setOnPreparedListener(prepared -> {
                if (prepared == player) play();
            });
            next.setOnInfoListener((playing, what, extra) -> {
                if (playing == player && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    video.setAlpha(1);
                    poster.setVisibility(INVISIBLE);
                }
                return false;
            });
            next.setOnCompletionListener(completed -> {
                if (completed == player && playbackVisible()) postDelayed(replay, 3000);
            });
            next.setOnErrorListener((broken, what, extra) -> {
                if (broken == player) {
                    failed = true;
                    releasePlayer();
                }
                return true;
            });
            next.prepareAsync();
        } catch (IOException | RuntimeException error) {
            failed = true;
            releasePlayer();
        }
    }

    private void play() {
        if (player == null || !playbackVisible()) return;
        try {
            player.start();
        } catch (IllegalStateException error) {
            failed = true;
            releasePlayer();
        }
    }

    private void releasePlayer() {
        removeCallbacks(replay);
        if (player != null) {
            MediaPlayer old = player;
            player = null;
            old.release();
        }
        if (video != null) video.setAlpha(0);
        if (poster != null) poster.setVisibility(VISIBLE);
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        surface = new Surface(texture);
        failed = false;
        syncPlayback();
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        releasePlayer();
        if (surface != null) surface.release();
        surface = null;
        return true;
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {}
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {}

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        syncPlayback();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        syncPlayback();
    }

    @Override protected void onDetachedFromWindow() {
        releasePlayer();
        super.onDetachedFromWindow();
    }
}
