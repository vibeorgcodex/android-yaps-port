package org.vibeorg.yaps;

import android.animation.ValueAnimator;
import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Taps the actual mix controls in the isolated QA profile and observes their compositor alpha. */
final class HomeFeedbackChecks {
    static String run(Instrumentation runner, MainActivity host) {
        Catalog catalog = new Catalog(host);
        List<Catalog.Item> local = catalog.local();
        int albums = 0;
        for (Catalog.Item item : HomeFixture.mix(local, local)) {
            if ("album".equals(item.type)) {
                checkAlbum(runner, host, item);
                albums++;
            }
        }
        // Check every bundled seed even when the randomized current deck contains fewer albums.
        for (Catalog.Item item : local) {
            if ("album".equals(item.type)) checkAlbum(runner, host, item);
        }

        runner.runOnMainSync(() -> host.showTab(0));
        View button = availableReaction(runner, host);
        ViewGroup pair = (ViewGroup) button.getParent();
        View root = host.getWindow().getDecorView();
        awaitDraws(runner, root);
        ReactionFrames frames = new ReactionFrames(pair);
        String message = onUi(runner, () -> {
            if (!(button.getBackground() instanceof BottomChromeView.Glass)) {
                throw new AssertionError("Positive reaction has no backdrop material");
            }
            boolean expanded = button.getWidth() > host.dp(40);
            if (!button.performClick() || pair.animate().getDuration() != (expanded ? 300 : PromoFeedbackCopy.FADE_MS)
                    || pair.animate().getStartDelay() != (expanded ? 800 : 0)) {
                throw new AssertionError("Positive reaction did not schedule the expected receipt and fade");
            }
            TextView receipt = host.findViewById(R.id.promo_receipt);
            if (receipt == null || receipt.length() == 0 || !(receipt.getBackground() instanceof BottomChromeView.Glass)) {
                throw new AssertionError("Missing informative glass toast");
            }
            Choreographer.getInstance().postFrameCallback(frames);
            return receipt.getText().toString();
        });
        try {
            if (!frames.removed.await(12, TimeUnit.SECONDS)) {
                throw new AssertionError("Completed reaction did not leave the page");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        } finally {
            runner.runOnMainSync(() -> Choreographer.getInstance().removeFrameCallback(frames));
        }
        if (ValueAnimator.areAnimatorsEnabled() && frames.partial == null) {
            throw new AssertionError("No intermediate reaction alpha on an animation-enabled device: "
                    + frames.summary() + " " + frames.alphas);
        }
        View pager = onUi(runner, () -> host.findViewById(R.id.promo_pager));
        onUi(runner, () -> pager.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
        View next = availableReaction(runner, host);
        ViewGroup nextPair = (ViewGroup) next.getParent();
        View dismiss = nextPair.getChildAt(0);
        String old = onUi(runner, () -> String.valueOf(host.findViewById(R.id.promo_center_art).getContentDescription()));
        String disliked = onUi(runner, () -> {
            if (!(dismiss.getBackground() instanceof BottomChromeView.Glass) || !dismiss.performClick()) {
                throw new AssertionError("Negative reaction has no clickable backdrop");
            }
            return ((TextView) host.findViewById(R.id.promo_receipt)).getText().toString();
        });
        if (disliked.equals(message)) throw new AssertionError("Dislike displayed a positive receipt");
        await(() -> onUi(runner, () -> !old.contentEquals(host.findViewById(R.id.promo_center_art).getContentDescription())),
                "Negative reaction did not advance to the next work");
        boolean foundAlbum = false;
        for (int n = 0; n < 12 && !foundAlbum; n++) {
            foundAlbum = onUi(runner, () -> {
                ImageView avatar = host.findViewById(R.id.promo_album_artist);
                View badge = host.findViewById(R.id.promo_album_badge);
                return avatar != null && avatar.isShown() && avatar.getDrawable() != null
                        && badge != null && badge.isShown() && badge.getBackground() instanceof BottomChromeView.Glass;
            });
            if (!foundAlbum) {
                onUi(runner, () -> pager.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
                SystemClock.sleep(420);
            }
        }
        if (!foundAlbum) throw new AssertionError("Live mix album is missing its artist portrait or frosted badge");
        return "Decoded album sleeves and portraits, verified visible artist avatar and frosted album badge, " + albums + " mix albums; actual receipts «" + message
                + "» and «" + disliked + "», receipt and fade, " + frames.summary();
    }

    static String intro(Instrumentation runner, MainActivity host, boolean saves) {
        String caption = saves ? "Сохранить" : "Рекомендовать";
        String action = saves ? "Сохранить в «Моё»" : caption;
        await(() -> onUi(runner, () -> {
            HomeReactionButton view = host.findViewById(R.id.promo_save_reaction);
            return view != null && view.isShown() && view.getWidth() > host.dp(40);
        }), "Initial recommendation never showed its expanded action");
        HomeReactionButton button = onUi(runner, () -> host.findViewById(R.id.promo_save_reaction));
        TextView label = button.findViewById(R.id.promo_reaction_label);
        View glyph = button.getChildAt(0);
        int[] opened = onUi(runner, () -> {
            int[] pos = new int[2];
            button.getLocationOnScreen(pos);
            int right = pos[0] + button.getWidth();
            int expected = Math.min(host.dp(62) + (int) Math.ceil(label.getPaint().measureText(caption)),
                    right - host.dp(8 + 40 + 6));
            if (!caption.contentEquals(label.getText()) || !action.contentEquals(button.getContentDescription())
                    || label.getAlpha() != 1 || label.getLeft() != host.dp(42)
                    || button.getHeight() != host.dp(40) || button.getWidth() != expected
                    || glyph.getWidth() != host.dp(20) || glyph.getHeight() != host.dp(20)
                    || glyph.getX() != host.dp(16) || pos[0] < 0) {
                throw new AssertionError("Expanded geometry: " + button.getWidth() + "x" + button.getHeight()
                        + " expected " + expected + ", glyph x=" + glyph.getX() + ", label=" + label.getText());
            }
            return new int[]{button.getWidth(), pos[0] + button.getWidth()};
        });
        String frame = captureIntro(runner, host);
        int[] samples = {-1, -1, 0, 0, 0}; // Intermediate and final width, right drift, presented frames, gap error.
        CountDownLatch removed = new CountDownLatch(1);
        AtomicReference<String> failure = new AtomicReference<>();
        onUi(runner, () -> {
            ViewGroup pair = (ViewGroup) button.getParent();
            View negative = pair.getChildAt(0);
            View scene = host.getWindow().getDecorView();
            ViewTreeObserver.OnPreDrawListener track = () -> {
                if (!button.isSelected() || !button.isAttachedToWindow()) return true;
                android.graphics.Outline shape = new android.graphics.Outline();
                android.graphics.Rect ink = new android.graphics.Rect();
                button.getOutlineProvider().getOutline(button, shape);
                if (!button.getClipToOutline() || !shape.getRect(ink)) {
                    failure.set("Positive action has no drawn capsule outline");
                    return true;
                }
                int width = ink.width();
                int compact = host.dp(40);
                int[] pos = new int[2], dismissPos = new int[2];
                button.getLocationOnScreen(pos);
                negative.getLocationOnScreen(dismissPos);
                int gap = pos[0] + ink.left - dismissPos[0] - negative.getWidth();
                samples[2] = Math.max(samples[2], Math.abs(opened[1] - pos[0] - ink.right));
                samples[4] = Math.max(samples[4], Math.abs(gap - host.dp(6)));
                samples[3]++;
                if (width < opened[0] && width > compact
                        && (samples[0] < 0 || Math.abs(2 * width - opened[0] - compact)
                        < Math.abs(2 * samples[0] - opened[0] - compact))) samples[0] = width;
                if (width == compact && label.getAlpha() == 0 && glyph.getX() - ink.left == host.dp(10)
                        && glyph.getWidth() == host.dp(20) && pair.getAlpha() > 0) samples[1] = width;
                return true;
            };
            scene.getViewTreeObserver().addOnPreDrawListener(track);
            button.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {}
                @Override public void onViewDetachedFromWindow(View v) {
                    if (scene.getViewTreeObserver().isAlive()) scene.getViewTreeObserver().removeOnPreDrawListener(track);
                    button.removeOnAttachStateChangeListener(this);
                    removed.countDown();
                }
            });
            scene.postOnAnimation(() -> {
                if (!button.performClick() || !button.isSelected() || pair.animate().getStartDelay() != 800
                        || pair.animate().getDuration() != 300 || host.findViewById(R.id.promo_receipt) == null) {
                    failure.set("Tap failed to select the expanded action and display its receipt");
                }
            });
            return true;
        });
        try {
            if (!removed.await(12, TimeUnit.SECONDS)) throw new AssertionError("Selected positive control did not dismiss");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
        if (failure.get() != null) throw new AssertionError(failure.get());
        if (ValueAnimator.areAnimatorsEnabled()
                && (samples[0] < 0 || samples[1] != host.dp(40) || samples[2] > 1 || samples[4] > 1)) {
            throw new AssertionError("Invalid rendered contraction, open width=" + opened[0] + " samples="
                    + java.util.Arrays.toString(samples));
        }
        View pager = onUi(runner, () -> host.findViewById(R.id.promo_pager));
        onUi(runner, () -> pager.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
        await(() -> onUi(runner, () -> {
            HomeReactionButton next = host.findViewById(R.id.promo_save_reaction);
            return next != null && next != button && next.getWidth() == host.dp(40);
        }), "Later card replayed the intro or did not offer its compact reaction");
        return caption + ": width px open/mid/closed=" + opened[0] + "/" + samples[0] + "/" + samples[1]
                + ", right edge drift=" + samples[2] + " px, observed pre-draws=" + samples[3]
                + ", neighbour gap error=" + samples[4] + " px; glyph 20 dp, inset 16→10 dp."
                + "\nQA_SCREEN_feedback-expanded=" + frame;
    }

    private static String captureIntro(Instrumentation runner, MainActivity host) {
        android.graphics.Bitmap screenshot = runner.getUiAutomation().takeScreenshot();
        if (screenshot == null) throw new AssertionError("Missing expanded reaction screenshot");
        java.io.File destination = new java.io.File(host.getExternalFilesDir(null), "qa-feedback-expanded.png");
        try (java.io.FileOutputStream file = new java.io.FileOutputStream(destination)) {
            if (!screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, file)) {
                throw new AssertionError("Could not encode expanded reaction screenshot");
            }
            return destination.getAbsolutePath();
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        } finally {
            screenshot.recycle();
        }
    }

    /** Observe actual view properties at UI vsync, including frames that reuse the cached drawing layer. */
    private static final class ReactionFrames implements Choreographer.FrameCallback {
        final View controls;
        final CountDownLatch removed = new CountDownLatch(1);
        final List<Float> alphas = new ArrayList<>();
        long firstVsync;
        long lastVsync;
        Float partial;

        ReactionFrames(View controls) { this.controls = controls; }

        @Override public void doFrame(long frameTimeNanos) {
            if (alphas.isEmpty()) firstVsync = frameTimeNanos;
            lastVsync = frameTimeNanos;
            float alpha = controls.getAlpha();
            alphas.add(alpha);
            if (controls.getParent() == null) {
                removed.countDown();
                return;
            }
            if (partial == null && alpha > 0f && alpha < 1f) partial = alpha;
            Choreographer.getInstance().postFrameCallback(this);
        }

        String summary() {
            long span = TimeUnit.NANOSECONDS.toMillis(lastVsync - firstVsync);
            return "UI vsync samples=" + alphas.size() + ", first sample to observed removal=" + span
                    + " ms, intermediate attached alpha=" + partial;
        }
    }

    private static void awaitDraws(Instrumentation runner, View root) {
        CountDownLatch frames = new CountDownLatch(3);
        ViewTreeObserver.OnDrawListener count = () -> {
            frames.countDown();
            if (frames.getCount() > 0) root.postInvalidateOnAnimation();
        };
        runner.runOnMainSync(() -> {
            root.getViewTreeObserver().addOnDrawListener(count);
            root.postInvalidateOnAnimation();
        });
        try {
            if (!frames.await(20, TimeUnit.SECONDS)) throw new AssertionError("Mix was not drawn before tap");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        } finally {
            runner.runOnMainSync(() -> root.getViewTreeObserver().removeOnDrawListener(count));
        }
    }

    private static void checkAlbum(Instrumentation runner, MainActivity host, Catalog.Item item) {
        if (HomeMusicCaption.compilation(item)) {
            boolean correct = onUi(runner, () -> {
                HomeMusicCaption caption = new HomeMusicCaption(host, item, java.util.Collections.emptyList(), ignored -> {});
                return IosAssets.image(host, IosAssets.artworkKey(item), 96) != null
                        && caption.findViewById(R.id.promo_album_artist) == null && !caption.isClickable();
            });
            if (!correct) {
                throw new AssertionError("Compilation must have its own sleeve and no individual-artist target: " + item.id);
            }
            return;
        }
        Catalog.Item artist = new Catalog.Item("dz-" + item.relatedId, "artist", item.subtitle, "", "", "", "", "");
        if (item.relatedId.isEmpty() || IosAssets.image(host, IosAssets.artworkKey(artist), 48) == null
                || IosAssets.image(host, IosAssets.artworkKey(item), 96) == null) {
            throw new AssertionError("Missing album sleeve or artist portrait: " + item.id + " " + item.relatedId);
        }
    }

    private static View availableReaction(Instrumentation runner, MainActivity host) {
        for (int i = 0; i < 30; i++) {
            View button = onUi(runner, () -> {
                View candidate = host.findViewById(R.id.promo_save_reaction);
                return candidate != null && candidate.isEnabled() && candidate.isShown() ? candidate : null;
            });
            if (button != null) return button;
            View pager = onUi(runner, () -> host.findViewById(R.id.promo_pager));
            if (pager != null) {
                onUi(runner, () -> pager.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
            }
            SystemClock.sleep(240);
        }
        throw new AssertionError("No mix reaction could be selected");
    }

    private static <T> T onUi(Instrumentation runner, Supplier<T> supplier) {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        runner.runOnMainSync(() -> {
            try { result.set(supplier.get()); }
            catch (Throwable e) { error.set(e); }
        });
        if (error.get() != null) throw new AssertionError("Home interaction failed", error.get());
        return result.get();
    }

    private static void await(Supplier<Boolean> condition, String failure) {
        long end = SystemClock.uptimeMillis() + 12000;
        do {
            if (condition.get()) return;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < end);
        throw new AssertionError(failure);
    }

    private HomeFeedbackChecks() {}
}
