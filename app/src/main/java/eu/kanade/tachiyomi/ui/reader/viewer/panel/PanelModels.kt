package eu.kanade.tachiyomi.ui.reader.viewer.panel

import kotlin.math.max
import kotlin.math.min

/**
 * Normalized bounding box in page coordinates [0f, 1f].
 * Kept Android-free so panel ordering, heuristics, and viewport planning can be unit-tested on JVM.
 */
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float
        get() = (right - left).coerceAtLeast(0f)

    val height: Float
        get() = (bottom - top).coerceAtLeast(0f)

    val area: Float
        get() = width * height

    val centerX: Float
        get() = (left + right) * 0.5f

    val centerY: Float
        get() = (top + bottom) * 0.5f

    fun clamp(
        minX: Float = 0f,
        minY: Float = 0f,
        maxX: Float = 1f,
        maxY: Float = 1f,
    ): NormalizedRect {
        val l = left.coerceIn(minX, maxX)
        val t = top.coerceIn(minY, maxY)
        val r = right.coerceIn(l, maxX)
        val b = bottom.coerceIn(t, maxY)
        return NormalizedRect(l, t, r, b)
    }

    fun expand(
        dx: Float,
        dy: Float,
    ): NormalizedRect =
        NormalizedRect(
            left = left - dx,
            top = top - dy,
            right = right + dx,
            bottom = bottom + dy,
        ).clamp()

    fun intersectionArea(other: NormalizedRect): Float {
        val ix = min(right, other.right) - max(left, other.left)
        val iy = min(bottom, other.bottom) - max(top, other.top)
        return if (ix > 0f && iy > 0f) ix * iy else 0f
    }

    fun iou(other: NormalizedRect): Float {
        val inter = intersectionArea(other)
        if (inter <= 0f) return 0f
        val unionArea = area + other.area - inter
        return if (unionArea > 0f) inter / unionArea else 0f
    }

    /**
     * Fraction of [inner]'s area covered by this rectangle.
     */
    fun containmentRatio(inner: NormalizedRect): Float {
        val innerArea = inner.area
        if (innerArea <= 0f) return 0f
        return intersectionArea(inner) / innerArea
    }

    fun union(other: NormalizedRect): NormalizedRect =
        NormalizedRect(
            left = min(left, other.left),
            top = min(top, other.top),
            right = max(right, other.right),
            bottom = max(bottom, other.bottom),
        )
}

enum class PanelReadingDirection {
    LTR,
    RTL,
    VERTICAL,
}

data class PagePanelResult(
    val panels: List<NormalizedRect>,
    val usedMl: Boolean,
)

/**
 * One camera stop while stepping through a page with volume keys on a smartphone.
 * Most panels produce a single step; very wide panoramic panels or tall vertical columns
 * can produce 2+ overlapping pan steps so dialogue stays comfortably readable on a phone screen.
 */
data class PanelViewportStep(
    val stepIndex: Int,
    val totalSteps: Int,
    val panelIndex: Int,
    val totalPanels: Int,
    val panelRect: NormalizedRect,
    val focusCenterX: Float,
    val focusCenterY: Float,
    val targetScale: Float,
)
