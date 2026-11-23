package org.vibeorg.yaps;

import android.animation.ValueAnimator;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.util.function.IntConsumer;

/** The two snap positions and continuously transformed figures from iOS BookScreenLayout. */
final class BookCoverPager extends FrameLayout {
    private final MainActivity host;
    private final IntConsumer selection;
    private final FrameLayout audio;
    private final ImageView printArt;
    private String audioSource;
    private final boolean depth;
    private final int slop, fling;
    private float downX, downY, downPosition, position;
    private int selected;
    private int heightLimit = Integer.MAX_VALUE;
    private VelocityTracker velocity;
    private ValueAnimator animator;

    BookCoverPager(MainActivity host, Catalog.Item book, Catalog.Item audioEdition, IntConsumer selection) {
        super(host);
        this.host = host;
        this.selection = selection;
        setId(R.id.detail_header);
        ViewConfiguration config = ViewConfiguration.get(host);
        slop = config.getScaledTouchSlop();
        fling = config.getScaledMinimumFlingVelocity();
        depth = DeveloperMenuView.settings(host).getBoolean("promoDepthEnabled", true);
        printArt = (ImageView) (book.image.startsWith("asset:") && !BookEditionArt.published(book.url)
                ? host.exactArtwork(book.image.substring(6), 0) : host.art(book, 0));
        View print = new BookFigure(host, printArt);
        print.setId(R.id.detail_cover);
        addFigure(print, 0, "Текстовая версия");
        audio = new FrameLayout(host);
        audio.setBackground(new IosShelfUi(host).capsule(0xff232329, 12));
        audio.setClipToOutline(true);
        setAudioCover(audioEdition);
        addFigure(audio, 1, "Аудиоверсия");
        print.setSelected(true);
    }

    private void addFigure(View figure, int page, String label) {
        figure.setContentDescription(label);
        figure.setOnClickListener(view -> settle(page));
        figure.setFocusable(true);
        figure.setCameraDistance(host.dp(1200));
        addView(figure, new LayoutParams(0, 0, Gravity.CENTER));
    }

    void setAudioCover(Catalog.Item item) {
        String key = item == null ? "" : item.image.startsWith("asset:")
                ? item.image.substring(6) : IosAssets.artworkKey(item);
        String url = item != null && item.image.startsWith("https://") ? item.image : "";
        String source = item == null ? "" : item.key() + "|" + key + "|" + url;
        if (source.equals(audioSource)) return;
        boolean replacing = audioSource != null && isAttachedToWindow();
        audioSource = source;
        audio.removeAllViews();
        if (key.isEmpty() && url.isEmpty()) return;
        ImageView edition = new ImageView(host) {
            @Override public void setImageBitmap(android.graphics.Bitmap bitmap) {
                if (bitmap == null || !isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled()) {
                    super.setImageBitmap(bitmap);
                    return;
                }
                android.graphics.drawable.Drawable old = getDrawable();
                android.graphics.drawable.TransitionDrawable transition = new android.graphics.drawable.TransitionDrawable(
                        new Drawable[]{old == null ? new android.graphics.drawable.ColorDrawable(0xff232329) : old,
                                new android.graphics.drawable.BitmapDrawable(getResources(), bitmap)});
                setImageDrawable(transition);
                transition.startTransition(200);
            }
        };
        edition.setTag(item.key());
        edition.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Drawable local = key.isEmpty() ? null : IosAssets.image(host, key, host.dp(252));
        if (local != null) edition.setImageDrawable(local);
        audio.addView(edition, new LayoutParams(-1, -1));
        if (local == null && !url.isEmpty()) edition.post(() -> host.loadRemoteArtwork(url, edition));
        else if (local != null && replacing && ValueAnimator.areAnimatorsEnabled()) {
            edition.setAlpha(0f);
            edition.animate().alpha(1f).setDuration(200).start();
        }
    }

    void limitHeight(int pixels) {
        if (heightLimit == pixels) return;
        heightLimit = pixels;
        forceLayout();
        ((View) getParent()).forceLayout();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = Math.min(heightLimit, Math.min(host.dp(252), Math.max(host.dp(100), width - host.dp(64))));
        setMeasuredDimension(width, height + host.dp(16));
        for (int i = 0; i < getChildCount(); i++) {
            Drawable cover = printArt.getDrawable();
            float ratio = cover == null || cover.getIntrinsicHeight() <= 0 ? 2f / 3 :
                    Math.max(.6f, Math.min(.75f, cover.getIntrinsicWidth() / (float) cover.getIntrinsicHeight()));
            int childWidth = i == 0 ? Math.round(height * ratio) : height;
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(childWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        }
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            int x = (getWidth() - child.getMeasuredWidth()) / 2;
            int y = (getHeight() - child.getMeasuredHeight()) / 2;
            child.layout(x, y, x + child.getMeasuredWidth(), y + child.getMeasuredHeight());
        }
        applyPosition(position);
    }

    private float step() { return Math.max(1f, getWidth() / 2f - host.dp(24.4f)); }

    private void applyPosition(float next) {
        position = Math.max(0, Math.min(1, next));
        int nearest = Math.round(position);
        boolean motion = ValueAnimator.areAnimatorsEnabled();
        for (int i = 0; i < 2; i++) {
            View child = getChildAt(i);
            float offset = i - position;
            float distance = Math.abs(offset);
            float ease = distance * distance * (3 - 2 * distance);
            float signed = Math.signum(offset) * ease;
            float scale = 1 + ((i == 0 ? 192f : 168f) / 252f - 1) * ease;
            child.setScaleX(scale);
            child.setScaleY(scale);
            child.setRotation(motion ? 7 * signed : 0);
            child.setRotationX(motion && depth ? 4 * ease : 0);
            child.setRotationY(motion && depth ? -20f * (float) Math.sin(offset * Math.PI / 2) : 0);
            child.setTranslationX(offset * step() - (offset < 0 ? host.dp(26.9f) * ease : 0));
            child.setTranslationY(host.dp(i == 0 ? 6 : 13.6f) * ease);
            child.setTranslationZ(host.dp(3) * (1 - distance));
            child.setSelected(i == nearest);
        }
        if (nearest != selected) {
            selected = nearest;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            selection.accept(nearest);
        }
    }

    void restorePage(int page) { applyPosition(page); }

    void settle(int page) {
        if (animator != null) animator.cancel();
        if (!ValueAnimator.areAnimatorsEnabled() || position == page) {
            applyPosition(page);
            return;
        }
        animator = ValueAnimator.ofFloat(position, page);
        animator.setInterpolator(new DecelerateInterpolator(1.7f));
        animator.setDuration(320);
        animator.addUpdateListener(value -> applyPosition((float) value.getAnimatedValue()));
        animator.start();
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (animator != null) animator.cancel();
                downX = event.getX();
                downY = event.getY();
                downPosition = position;
                return false;
            case MotionEvent.ACTION_MOVE:
                float dx = Math.abs(event.getX() - downX);
                if (dx > slop && dx > Math.abs(event.getY() - downY)) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                break;
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                applyPosition(downPosition + (downX - event.getX()) / step());
                break;
            case MotionEvent.ACTION_UP:
                velocity.computeCurrentVelocity(1000);
                float speed = velocity.getXVelocity();
                boolean dragged = Math.abs(downX - event.getX()) > slop;
                int target = dragged && Math.abs(speed) > fling ? (speed < 0 ? 1 : 0) : Math.round(position);
                if (!dragged) performClick();
                settle(target);
                clearVelocity();
                break;
            case MotionEvent.ACTION_CANCEL:
                settle(Math.round(position));
                clearVelocity();
                break;
        }
        return true;
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    private void clearVelocity() {
        if (velocity != null) velocity.recycle();
        velocity = null;
    }

    @Override protected void onDetachedFromWindow() {
        if (animator != null) animator.cancel();
        clearVelocity();
        applyPosition(selected);
        super.onDetachedFromWindow();
    }
}
