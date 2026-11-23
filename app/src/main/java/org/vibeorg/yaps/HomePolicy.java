package org.vibeorg.yaps;

import java.util.List;

/** Platform-independent geometry and selection policies for the home feed. */
public final class HomePolicy {
    public static final double COLLAPSED_SCALE = 68.0 / 80;
    public static final double EXPANDED_SCALE = 112.0 / 80;
    public static final double RECENT_GAP = 8;
    public static final double RECENT_LEADING = 8;
    public static final double RECENT_TRAILING = 16;
    public static final double PULL_START_LIMIT = 32;
    public static final int HEADER_TAIL_DP = 152;
    public static final int HEADER_REVEAL_DP = 160;

    public static double headerOpacity(double offsetDp) {
        double t = clamp(offsetDp / HEADER_REVEAL_DP, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static final double EXPAND_THRESHOLD = 0.72;
    private static final double COLLAPSE_THRESHOLD = 0.68;
    private static final double PULL_TRAVEL = 64;
    private static final double PULL_GAIN = 0.55;

    private HomePolicy() {}

    public static String reactionIcon(String kind, boolean saves) {
        if (!saves) return "promoLike";
        if ("book".equals(kind)) return "promoSaveBook";
        if ("movie".equals(kind) || "series".equals(kind) || "episode".equals(kind)) return "promoSaveMovie";
        return "promoSaveMusic";
    }

    public static String selectedReactionIcon(String kind, boolean saves) {
        String icon = reactionIcon(kind, saves);
        return "promoSaveBook".equals(icon) ? icon : icon + "Filled";
    }

    public static int firstPromo(List<String> kinds, int preferred) {
        if (kinds.isEmpty()) return -1;
        int index = Math.floorMod(preferred, kinds.size());
        for (int checked = 0; checked < kinds.size(); checked++) {
            if (!"artist".equals(kinds.get(index))) return index;
            index = (index + 1) % kinds.size();
        }
        return -1;
    }

    public static double viewportScale(double viewportWidth) {
        return clamp(1 + (viewportWidth - 402) / 200, 0.6, 1.2);
    }

    public static double mediaWidth(boolean poster, double viewportWidth) {
        double progress = clamp((viewportWidth - 375) / (528 - 375), 0, 1);
        return poster ? 205 + 35 * progress : 232 + 40 * progress;
    }

    public static float customMediaWidth(float viewport, int narrow, int wide) {
        double p = clamp((viewport - 375) / 153.0, 0, 1);
        return (float) Math.min(Math.max(1, viewport - 16), narrow + (Math.max(narrow, wide) - narrow) * p);
    }

    public static double tallestMedia(double movie, double book, double album, double artist) {
        return Math.max(Math.max(Math.round(movie * 1.5), Math.round(book / .6)),
                Math.max(Math.round(album), Math.round(artist)));
    }

    public static double carouselCenterY(double viewportWidth, double tallest) {
        double scale = viewportScale(viewportWidth);
        return Math.round(Math.max(175 * scale, tallest / 2 + 17 * scale));
    }

    public static double carouselHeight(double centerY, double tallest, double album, double artist) {
        double withCaptions = Math.max(tallest, Math.max(Math.round(album) + 80, Math.round(artist) + 16));
        return Math.round(centerY + withCaptions / 2 + 80);
    }

    public static double carouselDistance(double centerOrSide, double side,
                                          double baselineCenterOrSide, double baselineSide, double viewportWidth) {
        double growth = Math.round(Math.max(0, (viewportWidth - 402) / 2));
        double gap = Math.min(-16, Math.round(180 - (baselineCenterOrSide + baselineSide) / 2) + growth);
        return (centerOrSide + side) / 2 + gap;
    }

    public static double projectedWidth(double media, boolean poster, boolean station,
                                        boolean center, double viewport, double degrees) {
        double sideScale = center ? 1 : Math.min(1, Math.round((poster ? 162 : 169) * viewportScale(viewport)) / media);
        double width = (station ? Math.max(220, media) : media) * sideScale;
        double height = station ? (118 + media) * sideScale : Math.round(media * sideScale * (poster ? 1.5 : 1));
        double angle = Math.toRadians(degrees);
        return Math.abs(Math.cos(angle)) * width + Math.abs(Math.sin(angle)) * height;
    }

    public static double centerOffset(double offset, double viewport, double[] widths,
                                      double from, double to, double gap,
                                      double leading, double trailing) {
        if (from <= 0 || to <= 0 || widths.length == 0) return offset;
        if (offset <= 0.01) return 0;
        double point = offset + viewport / 2;
        double oldStart = leading;
        double newStart = leading;
        double mapped = point;
        boolean found = false;
        for (int index = 0; index < widths.length; index++) {
            double oldEnd = oldStart + widths[index] * from;
            double newEnd = newStart + widths[index] * to;
            if (!found && point <= oldEnd) {
                mapped = newStart + (point - oldStart) * to / from;
                found = true;
            }
            if (!found && index < widths.length - 1 && point <= oldEnd + gap) {
                mapped = newEnd + point - oldEnd;
                found = true;
            }
            oldStart = oldEnd + gap;
            newStart = newEnd + gap;
        }
        if (!found) mapped = point + newStart - oldStart;
        double contentWidth = newStart - gap + trailing;
        return clamp(mapped - viewport / 2, 0, Math.max(0, contentWidth - viewport));
    }

    public static double pullRatio(double origin, double translation, double startRatio) {
        double starting = clamp(startRatio, 0, 1);
        double approach = starting == 0 ? Math.max(0, origin) : 0;
        return clamp(starting + (translation - approach) * PULL_GAIN / PULL_TRAVEL, 0, 1);
    }

    /** Scroll distance left after the expanded rail has consumed the finger's upward travel. */
    public static double recentScrollOffset(double origin, double translation, double startRatio) {
        if (translation >= 0) return Math.max(0, origin - translation);
        return origin + Math.max(0, -translation - clamp(startRatio, 0, 1) * PULL_TRAVEL / PULL_GAIN);
    }

    public static double recentReservationProgress(double pullRatio) {
        return clamp(pullRatio / EXPAND_THRESHOLD, 0, 1);
    }

    public static double recentVisualProgress(double pullRatio, double expansion) {
        return clamp(pullRatio, 0, 1) * (0.15 + 0.85 * clamp(expansion, 0, 1));
    }

    public static double recentCaptionOpacity(double progress) {
        double low = EXPAND_THRESHOLD * 0.15;
        double t = clamp((progress - low) / (COLLAPSE_THRESHOLD - low), 0, 1);
        return t * t * (3 - 2 * t);
    }

    public static double recentSpring(double elapsedFraction) {
        if (elapsedFraction >= 1) return 1;
        return springResponse(Math.max(0, elapsedFraction)) / springResponse(1);
    }

    private static double springResponse(double fraction) {
        double damping = 0.82;
        double frequency = 8;
        double root = Math.sqrt(1 - damping * damping);
        double phase = frequency * root * fraction;
        return 1 - Math.exp(-damping * frequency * fraction)
                * (Math.cos(phase) + damping / root * Math.sin(phase));
    }

    public static boolean recentlyExpand(boolean expanded, double last, double ratio) {
        if (!expanded && ratio > last && ratio >= EXPAND_THRESHOLD) return true;
        if (expanded && ratio < last && ratio <= COLLAPSE_THRESHOLD) return false;
        return expanded;
    }

    private static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
