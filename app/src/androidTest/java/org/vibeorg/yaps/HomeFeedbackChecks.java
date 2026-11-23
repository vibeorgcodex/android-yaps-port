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
            if (!button.performClick() || pair.animate().getDuration() != PromoFeedbackCopy.FADE_MS) {
                throw new AssertionError("Actual reaction did not schedule its 800 ms fade");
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
                + "» and «" + disliked + "», 800 ms fade, " + frames.summary();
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
