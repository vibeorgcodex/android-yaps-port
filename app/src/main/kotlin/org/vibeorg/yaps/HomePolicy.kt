package org.vibeorg.yaps

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Platform-independent geometry and selection policies for the home feed. */
object HomePolicy {
    const val COLLAPSED_SCALE = 68.0 / 80
    const val EXPANDED_SCALE = 112.0 / 80
    const val RECENT_GAP = 8.0
    const val RECENT_LEADING = 8.0
    const val RECENT_TRAILING = 16.0
    const val PULL_START_LIMIT = 32.0
    const val HEADER_TAIL_DP = 152
    const val HEADER_REVEAL_DP = 160

    @JvmStatic
    fun headerOpacity(offsetDp: Double): Double {
        val t = clamp(offsetDp / HEADER_REVEAL_DP, 0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    private const val EXPAND_THRESHOLD = 0.72
    private const val COLLAPSE_THRESHOLD = 0.68
    private const val PULL_TRAVEL = 64.0
    private const val PULL_GAIN = 0.55

    @JvmStatic
    fun reactionIcon(
        kind: String?,
        saves: Boolean,
    ): String {
        if (!saves) return "promoLike"
        if ("book" == kind) return "promoSaveBook"
        if ("movie" == kind || "series" == kind || "episode" == kind) return "promoSaveMovie"
        return "promoSaveMusic"
    }

    @JvmStatic
    fun selectedReactionIcon(
        kind: String?,
        saves: Boolean,
    ): String {
        val icon = reactionIcon(kind, saves)
        return if ("promoSaveBook" == icon) icon else icon + "Filled"
    }

    @JvmStatic
    fun firstPromo(
        kinds: List<String?>,
        preferred: Int,
    ): Int {
        if (kinds.isEmpty()) return -1
        var index = Math.floorMod(preferred, kinds.size)
        repeat(kinds.size) {
            if (kinds[index] != "artist") return index
            index = (index + 1) % kinds.size
        }
        return -1
    }

    @JvmStatic
    fun viewportScale(viewportWidth: Double): Double = clamp(1 + (viewportWidth - 402) / 200, 0.6, 1.2)

    @JvmStatic
    fun mediaWidth(
        poster: Boolean,
        viewportWidth: Double,
    ): Double {
        val progress = clamp((viewportWidth - 375) / (528 - 375), 0.0, 1.0)
        return if (poster) 205 + 35 * progress else 232 + 40 * progress
    }

    @JvmStatic
    fun customMediaWidth(
        viewport: Float,
        narrow: Int,
        wide: Int,
    ): Float {
        val p = clamp((viewport - 375) / 153.0, 0.0, 1.0)
        return min(max(1f, viewport - 16).toDouble(), narrow + (max(narrow, wide) - narrow) * p).toFloat()
    }

    @JvmStatic
    fun tallestMedia(
        movie: Double,
        book: Double,
        album: Double,
        artist: Double,
    ): Double =
        max(
            max(Math.round(movie * 1.5), Math.round(book / .6)),
            max(Math.round(album), Math.round(artist)),
        ).toDouble()

    @JvmStatic
    fun carouselCenterY(
        viewportWidth: Double,
        tallest: Double,
    ): Double {
        val scale = viewportScale(viewportWidth)
        return Math.round(max(175 * scale, tallest / 2 + 17 * scale)).toDouble()
    }

    @JvmStatic
    fun carouselHeight(
        centerY: Double,
        tallest: Double,
        album: Double,
        artist: Double,
    ): Double {
        val withCaptions = max(tallest, max(Math.round(album) + 80, Math.round(artist) + 16).toDouble())
        return Math.round(centerY + withCaptions / 2 + 80).toDouble()
    }

    @JvmStatic
    fun carouselDistance(
        centerOrSide: Double,
        side: Double,
        baselineCenterOrSide: Double,
        baselineSide: Double,
        viewportWidth: Double,
    ): Double {
        val growth = Math.round(max(0.0, (viewportWidth - 402) / 2)).toDouble()
        val gap = min(-16.0, Math.round(180 - (baselineCenterOrSide + baselineSide) / 2) + growth)
        return (centerOrSide + side) / 2 + gap
    }

    @JvmStatic
    fun projectedWidth(
        media: Double,
        poster: Boolean,
        station: Boolean,
        center: Boolean,
        viewport: Double,
        degrees: Double,
    ): Double {
        val sideScale: Double =
            if (center) 1.0 else min(1.0, Math.round((if (poster) 162 else 169) * viewportScale(viewport)) / media)
        val width = (if (station) max(220.0, media) else media) * sideScale
        val height: Double =
            if (station) {
                (118 + media) * sideScale
            } else {
                Math
                    .round(media * sideScale * (if (poster) 1.5 else 1.0))
                    .toDouble()
            }
        val angle = Math.toRadians(degrees)
        return abs(cos(angle)) * width + abs(sin(angle)) * height
    }

    @JvmStatic
    fun centerOffset(
        offset: Double,
        viewport: Double,
        widths: DoubleArray,
        from: Double,
        to: Double,
        gap: Double,
        leading: Double,
        trailing: Double,
    ): Double {
        if (from <= 0 || to <= 0 || widths.isEmpty()) return offset
        if (offset <= 0.01) return 0.0
        val point = offset + viewport / 2
        var oldStart = leading
        var newStart = leading
        var mapped = point
        var found = false
        for (index in widths.indices) {
            val oldEnd = oldStart + widths[index] * from
            val newEnd = newStart + widths[index] * to
            if (!found && point <= oldEnd) {
                mapped = newStart + (point - oldStart) * to / from
                found = true
            }
            if (!found && index < widths.size - 1 && point <= oldEnd + gap) {
                mapped = newEnd + point - oldEnd
                found = true
            }
            oldStart = oldEnd + gap
            newStart = newEnd + gap
        }
        if (!found) mapped = point + newStart - oldStart
        val contentWidth = newStart - gap + trailing
        return clamp(mapped - viewport / 2, 0.0, max(0.0, contentWidth - viewport))
    }

    @JvmStatic
    fun pullRatio(
        origin: Double,
        translation: Double,
        startRatio: Double,
    ): Double {
        val starting = clamp(startRatio, 0.0, 1.0)
        val approach = if (starting == 0.0) max(0.0, origin) else 0.0
        return clamp(starting + (translation - approach) * PULL_GAIN / PULL_TRAVEL, 0.0, 1.0)
    }

    /** Scroll distance left after the expanded rail has consumed the finger's upward travel. */
    @JvmStatic
    fun recentScrollOffset(
        origin: Double,
        translation: Double,
        startRatio: Double,
    ): Double {
        if (translation >= 0) return max(0.0, origin - translation)
        return origin + max(0.0, -translation - clamp(startRatio, 0.0, 1.0) * PULL_TRAVEL / PULL_GAIN)
    }

    @JvmStatic
    fun recentReservationProgress(pullRatio: Double): Double = clamp(pullRatio / EXPAND_THRESHOLD, 0.0, 1.0)

    @JvmStatic
    fun recentVisualProgress(
        pullRatio: Double,
        expansion: Double,
    ): Double = clamp(pullRatio, 0.0, 1.0) * (0.15 + 0.85 * clamp(expansion, 0.0, 1.0))

    @JvmStatic
    fun recentCaptionOpacity(progress: Double): Double {
        val low = EXPAND_THRESHOLD * 0.15
        val t = clamp((progress - low) / (COLLAPSE_THRESHOLD - low), 0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    @JvmStatic
    fun recentSpring(elapsedFraction: Double): Double {
        if (elapsedFraction >= 1) return 1.0
        return springResponse(max(0.0, elapsedFraction)) / springResponse(1.0)
    }

    private fun springResponse(fraction: Double): Double {
        val damping = 0.82
        val frequency = 8.0
        val root = sqrt(1 - damping * damping)
        val phase = frequency * root * fraction
        return 1 - exp(-damping * frequency * fraction) * (cos(phase) + damping / root * sin(phase))
    }

    @JvmStatic
    fun recentlyExpand(
        expanded: Boolean,
        last: Double,
        ratio: Double,
    ): Boolean {
        if (!expanded && ratio > last && ratio >= EXPAND_THRESHOLD) return true
        if (expanded && ratio < last && ratio <= COLLAPSE_THRESHOLD) return false
        return expanded
    }

    private fun clamp(
        value: Double,
        minimum: Double,
        maximum: Double,
    ): Double = max(minimum, min(maximum, value))
}
