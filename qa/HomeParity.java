package org.vibeorg.yaps;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Expectations derived from the Swift source revision pinned in qa/README.md. */
public final class HomeParity {
    private static final double EPSILON = 1e-7;
    private static int assertions;
    private static double maxGeometryError;
    private static double maxAnchorError;
    private static double cycleDrift;

    public static void main(String[] args) {
        verifyStart();
        verifyViewport();
        verifyCentering();
        verifyHysteresis();
        verifyRecentlyMotion();
        verifyCapturedFold();
        verifyPresentationControls();
        System.out.printf(java.util.Locale.ROOT,
                "PASS: %d assertions; max geometry error %.3g dp; max anchor error %.3g dp; 100-cycle drift %.3g dp%n",
                assertions, maxGeometryError, maxAnchorError, cycleDrift);
    }

    private static void verifyStart() {
        // All type signatures of size 0–8, and start points on both sides of the list.
        for (int count = 0; count <= 8; count++) {
            for (int pattern = 0; pattern < (1 << count); pattern++) {
                List<String> kinds = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    kinds.add((pattern & (1 << i)) != 0 ? "artist" : "book");
                }
                for (int start = -2 * count - 1; start <= 2 * count + 1; start++) {
                    int nearest = -1;
                    int distance = count;
                    for (int i = 0; i < count; i++) {
                        int clockwise = Math.floorMod(i - start, count);
                        if (kinds.get(i).equals("book") && clockwise < distance) {
                            nearest = i;
                            distance = clockwise;
                        }
                    }
                    require(HomePolicy.firstPromo(kinds, start) == nearest, "initial mix slot");
                }
            }
        }
    }

    private static void verifyViewport() {
        for (int width = 240; width <= 2048; width++) {
            double normalized = Math.max(0.0, Math.min(1.0, (width - 322.0) / 120.0));
            double scale = 0.6 * (1.0 - normalized) + 1.2 * normalized;
            near(HomePolicy.viewportScale(width), scale, "viewport scale");
            double blend = Math.max(0.0, Math.min(1.0, (width - 375.0) / 153.0));
            double poster = 205.0 * (1.0 - blend) + 240.0 * blend;
            double square = 232.0 * (1.0 - blend) + 272.0 * blend;
            double actualPoster = HomePolicy.mediaWidth(true, width);
            double actualSquare = HomePolicy.mediaWidth(false, width);
            maxGeometryError = Math.max(maxGeometryError,
                    Math.max(Math.abs(actualPoster - poster), Math.abs(actualSquare - square)));
            near(actualPoster, poster, "poster width");
            near(actualSquare, square, "square width");
            require(actualSquare >= actualPoster && actualPoster > 0 && actualSquare <= 272.0 + EPSILON,
                    "media geometry bound");
        }
    }

    private static void verifyCentering() {
        double[] widths = {70, 138, 78, 54, 80, 78, 80, 54, 80, 138, 78, 80};
        Random random = new Random(0x17e51612L);
        final double gap = 8, leading = 8, trailing = 16;
        for (double viewport : new double[]{320, 375, 402, 440, 600, 834}) {
            near(HomePolicy.centerOffset(0, viewport, widths, 0.8, 1.2, gap, leading, trailing),
                    0, "left edge");
            for (int sample = 0; sample < 2_000; sample++) {
                double from = 0.8 + 0.4 * random.nextDouble();
                double to = 0.8 + 0.4 * random.nextDouble();
                int index = random.nextInt(widths.length);
                double xFraction = random.nextDouble();
                boolean inGap = index < widths.length - 1 && sample % 3 == 0;
                double prefix = 0;
                double total = 0;
                for (int i = 0; i < widths.length; i++) {
                    if (i < index) prefix += widths[i];
                    total += widths[i];
                }
                double fixed = leading + gap * index;
                double relativeMedia = prefix + widths[index] * (inGap ? 1 : xFraction);
                if (inGap) fixed += xFraction * gap;
                double start = fixed + relativeMedia * from - viewport / 2;
                double target = fixed + relativeMedia * to - viewport / 2;
                if (start <= 0.01 || start > leading + trailing + gap * (widths.length - 1)
                        + total * from - viewport) continue;
                double visibleEnd = leading + trailing + gap * (widths.length - 1) + total * to - viewport;
                target = Math.max(0, Math.min(visibleEnd, target));
                double actual = HomePolicy.centerOffset(start, viewport, widths, from, to, gap, leading, trailing);
                maxAnchorError = Math.max(maxAnchorError, Math.abs(actual - target));
                near(actual, target, "anchored media point / gap");
            }
        }
        double position = 430;
        for (int turn = 0; turn < 100; turn++) {
            for (int i = 0; i < 64; i++) {
                position = HomePolicy.centerOffset(position, 402, widths,
                        0.8 + i / 160.0, 0.8 + (i + 1) / 160.0, gap, leading, trailing);
            }
            for (int i = 64; i > 0; i--) {
                position = HomePolicy.centerOffset(position, 402, widths,
                        0.8 + i / 160.0, 0.8 + (i - 1) / 160.0, gap, leading, trailing);
            }
        }
        cycleDrift = Math.abs(position - 430);
        near(position, 430, "100-cycle anchor drift");
    }

    private static void verifyHysteresis() {
        double[] samples = {0.01, 0.5, 0.71, 0.72, 0.72, 0.70, 0.68, 0.68, 0.67, 0.74, 1, 0};
        boolean[] wanted = {false, false, false, true, true, true, false, false, false, true, true, false};
        double last = 0;
        boolean expanded = false;
        for (int i = 0; i < samples.length; i++) {
            expanded = HomePolicy.recentlyExpand(expanded, last, samples[i]);
            require(expanded == wanted[i], "hysteresis at sample " + i);
            last = samples[i];
        }
        for (int movement = -200; movement <= 250; movement++) {
            double onFreshPull = Math.max(0, Math.min(1, (movement - 12) * 0.55 / 64));
            double onReverse = Math.max(0, Math.min(1, 1.0 + movement * 0.55 / 64));
            near(HomePolicy.pullRatio(12, movement, 0), onFreshPull, "pull resistance from offset");
            near(HomePolicy.pullRatio(12, movement, 1), onReverse, "reverse pull resistance");
        }
    }

    private static void verifyRecentlyMotion() {
        double[] fractions = {0, 0.1, 0.25, 0.5, 0.75, 0.9, 1};
        double[] reference = {0, 0.20543917147207, 0.66530509742969, 0.98203785443776,
                1.00778909930207, 1.00256181844094, 1};
        for (int index = 0; index < fractions.length; index++) {
            near(HomePolicy.recentSpring(fractions[index]), reference[index], "Recently spring curve");
        }
        near(HomePolicy.recentSpring(-0.2), 0, "spring before press");
        near(HomePolicy.recentSpring(1.2), 1, "settled spring");
        near(HomePolicy.recentScrollOffset(0, -90, 1), 0, "expanded row consumes first drag");
        near(HomePolicy.recentScrollOffset(8, -126, 1), 17.6363636364, "remaining scroll after collapse");
        near(HomePolicy.recentScrollOffset(0, 90, 0), 0, "downward pull stays at top");
        near(HomePolicy.recentScrollOffset(0, 20, 1), 0, "reversal returns to the origin");
        for (int start = 0; start <= 100; start++) {
            double ratio = start / 100.0;
            double previous = 0;
            for (int travel = 180; travel >= -180; travel--) {
                double remaining = HomePolicy.recentScrollOffset(16, travel, ratio);
                require(remaining >= previous && remaining - previous <= 1.00001, "one dp of drag moves feed at most one dp");
                previous = remaining;
            }
        }
        near(HomePolicy.headerOpacity(-10), 0, "no header at negative pull");
        near(HomePolicy.headerOpacity(80), .5, "half opacity at mid reveal");
        near(HomePolicy.headerOpacity(180), 1, "bounded home header alpha");
        for (int dp = 1; dp <= 160; dp++) {
            double delta = HomePolicy.headerOpacity(dp) - HomePolicy.headerOpacity(dp - 1);
            require(delta > 0 && delta < .01, "continuous header opacity per dp");
        }
        near(HomePolicy.recentReservationProgress(0.36), 0.5, "half reservation");
        near(HomePolicy.recentReservationProgress(0.72), 1, "full reservation at expansion threshold");
        near(HomePolicy.recentVisualProgress(0.72, 0), 0.108, "resisted thumbnail");
        near(HomePolicy.recentVisualProgress(0.72, 0.5), 0.414, "transition thumbnail");
        near(HomePolicy.recentCaptionOpacity(0.108), 0, "caption hidden under threshold");
        near(HomePolicy.recentCaptionOpacity(0.394), 0.5, "caption smoothstep midpoint");
        near(HomePolicy.recentCaptionOpacity(0.68), 1, "caption visible");
    }

    private static void verifyCapturedFold() {
        // Read from 01-home and 02-recently-expanded at 1206 x 2622.
        double top = 62 + 56 + 8;
        double poster = HomePolicy.mediaWidth(true, 402);
        double square = HomePolicy.mediaWidth(false, 402);
        double tallest = HomePolicy.tallestMedia(poster, poster, square, square);
        double mediaCenter = HomePolicy.carouselCenterY(402, tallest);
        near(top + 68 + 24 + mediaCenter, 411, "collapsed artwork center");
        near(top + 112 + 36 + 24 + mediaCenter, 491, "expanded artwork center");
        near(top + 68 + 24 + HomePolicy.carouselHeight(mediaCenter, tallest, square, square) + 52,
                719, "collapsed shelf top");
        near(62 + 56 + mediaCenter, 311, "clean demo: center without continued consumption slot");
        near(HomePolicy.mediaWidth(false, 402), 239.0588235294, "artist wave frame width");
    }

    private static void verifyPresentationControls() {
        for (String kind : new String[]{"album", "artist", "station", "playlist", "book", "movie", "series", "episode"}) {
            boolean book = "book".equals(kind);
            boolean cinema = List.of("movie", "series", "episode").contains(kind);
            String expected = book ? "promoSaveBook" : cinema ? "promoSaveMovie" : "promoSaveMusic";
            require(expected.equals(HomePolicy.reactionIcon(kind, true)), "save glyph for " + kind);
            require((book ? expected : expected + "Filled").equals(HomePolicy.selectedReactionIcon(kind, true)),
                    "selected save glyph for " + kind);
            require("promoLike".equals(HomePolicy.reactionIcon(kind, false)), "recommend glyph for " + kind);
        }
        for (int viewport : new int[]{280, 320, 375, 402, 440, 600, 834, 1024}) {
            for (int width : new int[]{160, 205, 232, 320, 400}) {
                for (int maximum : new int[]{160, 272, 400}) {
                    double p = Math.max(0, Math.min(1, (viewport - 375) / 153.0));
                    double expected = Math.min(viewport - 16, (1 - p) * width + p * Math.max(width, maximum));
                    require(Math.abs(HomePolicy.customMediaWidth(viewport, width, maximum) - expected) < .00003,
                            "custom width is interpolated and fits window");
                }
                for (int angle : new int[]{0, 5, 12, 20}) {
                    double side = Math.min(width, Math.round(169 * HomePolicy.viewportScale(viewport)));
                    double tilt = Math.toRadians(angle);
                    near(HomePolicy.projectedWidth(width, false, false, false, viewport, angle),
                            side * (Math.cos(tilt) + Math.sin(tilt)), "tablet album projection");
                    near(HomePolicy.projectedWidth(width, false, true, false, viewport, angle),
                            (Math.max(220, width) * Math.cos(tilt) + (118 + width) * Math.sin(tilt))
                                    * side / width, "station includes asymmetric control frame");
                }
                double tallest = HomePolicy.tallestMedia(160, width, 320, 400);
                double center = HomePolicy.carouselCenterY(viewport, tallest);
                double stage = HomePolicy.carouselHeight(center, tallest, 320, 400);
                require(center - tallest / 2 >= 0 && stage - center >= Math.max(tallest, 416) / 2 + 79,
                        "custom widths with captions inside carousel");
            }
        }
    }

    private static void near(double actual, double expected, String label) {
        require(Math.abs(actual - expected) <= EPSILON, label + ": " + actual + " != " + expected);
    }

    private static void require(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        assertions++;
    }
}
