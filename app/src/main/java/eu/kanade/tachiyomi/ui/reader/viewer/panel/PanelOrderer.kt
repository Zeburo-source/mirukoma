package eu.kanade.tachiyomi.ui.reader.viewer.panel

import kotlin.math.max
import kotlin.math.min

/**
 * Cleans, deduplicates, expands for protruding speech bubbles, and sorts comic/manga panels
 * into natural reading order (RTL for manga, LTR for western comics) using Recursive XY-Cut.
 */
object PanelOrderer {
    private const val MIN_PANEL_WIDTH = 0.08f
    private const val MIN_PANEL_HEIGHT = 0.06f
    private const val MIN_PANEL_AREA = 0.018f
    private const val DUPLICATE_IOU_THRESHOLD = 0.70f
    private const val NESTED_CONTAINMENT_THRESHOLD = 0.82f
    private const val OUTER_FRAME_AREA_THRESHOLD = 0.84f

    /**
     * Allows minor row/column overlap (e.g. slightly staggered manga frames or diagonal borders)
     * when finding gutter cuts between panel groups.
     */
    private const val CLEAN_GUTTER_OVERLAP_TOLERANCE = -0.028f
    private const val SOFT_GUTTER_OVERLAP_TOLERANCE = -0.085f

    fun processAndOrder(
        rawPanels: List<NormalizedRect>,
        textBubbles: List<NormalizedRect> = emptyList(),
        direction: PanelReadingDirection,
    ): List<NormalizedRect> {
        val valid =
            rawPanels
                .map { it.clamp() }
                .filter {
                    it.width >= MIN_PANEL_WIDTH &&
                        it.height >= MIN_PANEL_HEIGHT &&
                        it.area >= MIN_PANEL_AREA
                }

        if (valid.isEmpty()) return emptyList()

        val withoutOuterFrame = stripEnclosingPageFrame(valid)
        val deduplicated = suppressDuplicatesAndNested(withoutOuterFrame)
        val bubbleExpanded = absorbProtrudingTextBubbles(deduplicated, textBubbles)
        return orderPanels(bubbleExpanded, direction)
    }

    /**
     * Drops a full-page decorative border box if 2+ distinct inner panels sit inside it.
     */
    private fun stripEnclosingPageFrame(panels: List<NormalizedRect>): List<NormalizedRect> {
        if (panels.size < 3) return panels
        return panels.filterNot { candidate ->
            if (candidate.area < OUTER_FRAME_AREA_THRESHOLD) {
                false
            } else {
                val innerPanels =
                    panels.filter { other ->
                        other !== candidate &&
                            other.area < candidate.area * 0.75f &&
                            candidate.containmentRatio(other) >= 0.85f
                    }
                val innerAreaSum = innerPanels.sumOf { it.area.toDouble() }.toFloat()
                innerPanels.size >= 2 && innerAreaSum >= candidate.area * 0.30f
            }
        }
    }

    private fun suppressDuplicatesAndNested(panels: List<NormalizedRect>): List<NormalizedRect> {
        if (panels.size <= 1) return panels
        // Process larger boxes first so outer panel frames absorb redundant sub-detections.
        val sortedByArea = panels.sortedByDescending { it.area }
        val kept = mutableListOf<NormalizedRect>()

        for (candidate in sortedByArea) {
            var mergedOrAbsorbed = false
            for (i in kept.indices) {
                val existing = kept[i]
                if (existing.iou(candidate) >= DUPLICATE_IOU_THRESHOLD) {
                    kept[i] = existing.union(candidate)
                    mergedOrAbsorbed = true
                    break
                }
                if (existing.containmentRatio(candidate) >= NESTED_CONTAINMENT_THRESHOLD) {
                    mergedOrAbsorbed = true
                    break
                }
            }
            if (!mergedOrAbsorbed) {
                kept.add(candidate)
            }
        }
        return kept
    }

    /**
     * Speech bubbles in manga frequently protrude slightly outside a panel's drawn border.
     * Using class-1 text detections from the same YOLO pass, expand each panel just enough
     * to include its protruding bubbles without intruding heavily into neighboring panels.
     */
    private fun absorbProtrudingTextBubbles(
        panels: List<NormalizedRect>,
        textBubbles: List<NormalizedRect>,
    ): List<NormalizedRect> {
        if (panels.isEmpty() || textBubbles.isEmpty()) return panels
        val expanded = panels.toMutableList()

        for (rawBubble in textBubbles) {
            val bubble = rawBubble.clamp()
            if (bubble.area < 0.0015f || bubble.area > 0.25f) continue

            var bestIdx = -1
            var bestRatio = 0f
            for (i in expanded.indices) {
                val ratio = expanded[i].containmentRatio(bubble)
                if (ratio > bestRatio) {
                    bestRatio = ratio
                    bestIdx = i
                }
            }

            if (bestIdx != -1 && bestRatio >= 0.28f && bestRatio < 0.99f) {
                val current = expanded[bestIdx]
                val candidate = current.union(bubble).clamp()
                val intrudesNeighbor =
                    expanded.indices.any { j ->
                        if (j == bestIdx) {
                            false
                        } else {
                            val neighbor = expanded[j]
                            val beforeOverlap = current.intersectionArea(neighbor)
                            val afterOverlap = candidate.intersectionArea(neighbor)
                            (afterOverlap - beforeOverlap) > neighbor.area * 0.12f
                        }
                    }
                if (!intrudesNeighbor) {
                    expanded[bestIdx] = candidate
                }
            }
        }
        return expanded
    }

    /**
     * Orders panels using Recursive XY-Cut:
     * 1. Prefer horizontal row splits (top -> bottom).
     * 2. Then vertical column splits (right -> left for RTL manga; left -> right for LTR comics).
     * 3. Fallback to soft cuts or row-band grouping when diagonal/L-shaped panels overlap.
     */
    fun orderPanels(
        panels: List<NormalizedRect>,
        direction: PanelReadingDirection,
    ): List<NormalizedRect> {
        if (panels.size <= 1) return panels

        val bestH = findBestHorizontalCut(panels)
        val bestV = findBestVerticalCut(panels)

        // Two-column 4-koma (yonkoma) manga strips have 3+ stacked panels per column separated
        // by a wide central vertical gutter noticeably wider than the row gutters.
        val isTwoColumnStrip =
            bestV != null &&
                bestV.gap >= 0.05f &&
                bestV.first.size >= 3 &&
                bestV.second.size >= 3 &&
                (bestH == null || bestV.gap >= bestH.gap * 1.8f)

        if (isTwoColumnStrip && bestV != null) {
            return if (direction == PanelReadingDirection.RTL) {
                orderPanels(bestV.second, direction) + orderPanels(bestV.first, direction)
            } else {
                orderPanels(bestV.first, direction) + orderPanels(bestV.second, direction)
            }
        }

        if (bestH != null && bestH.gap >= CLEAN_GUTTER_OVERLAP_TOLERANCE) {
            return orderPanels(bestH.first, direction) + orderPanels(bestH.second, direction)
        }

        if (bestV != null && bestV.gap >= CLEAN_GUTTER_OVERLAP_TOLERANCE) {
            return if (direction == PanelReadingDirection.RTL) {
                orderPanels(bestV.second, direction) + orderPanels(bestV.first, direction)
            } else {
                orderPanels(bestV.first, direction) + orderPanels(bestV.second, direction)
            }
        }

        // Soft cut when panels overlap slightly on both axes (e.g. diagonal manga frames)
        if (bestH != null || bestV != null) {
            val hGap = bestH?.gap ?: Float.NEGATIVE_INFINITY
            val vGap = bestV?.gap ?: Float.NEGATIVE_INFINITY
            if (max(hGap, vGap) >= SOFT_GUTTER_OVERLAP_TOLERANCE) {
                return if (hGap >= vGap && bestH != null) {
                    orderPanels(bestH.first, direction) + orderPanels(bestH.second, direction)
                } else {
                    val v = bestV!!
                    if (direction == PanelReadingDirection.RTL) {
                        orderPanels(v.second, direction) + orderPanels(v.first, direction)
                    } else {
                        orderPanels(v.first, direction) + orderPanels(v.second, direction)
                    }
                }
            }
        }

        return orderByRowBands(panels, direction)
    }

    private data class SplitCandidate(
        val first: List<NormalizedRect>,
        val second: List<NormalizedRect>,
        val gap: Float,
    )

    private fun findBestHorizontalCut(panels: List<NormalizedRect>): SplitCandidate? {
        val sorted = panels.sortedBy { it.centerY }
        var best: SplitCandidate? = null

        for (splitIdx in 1 until sorted.size) {
            val topGroup = sorted.subList(0, splitIdx)
            val bottomGroup = sorted.subList(splitIdx, sorted.size)
            val maxTopBottom = topGroup.maxOf { it.bottom }
            val minBottomTop = bottomGroup.minOf { it.top }
            val gap = minBottomTop - maxTopBottom
            if (best == null || gap > best.gap) {
                best = SplitCandidate(topGroup.toList(), bottomGroup.toList(), gap)
            }
        }
        return best
    }

    private fun findBestVerticalCut(panels: List<NormalizedRect>): SplitCandidate? {
        val sorted = panels.sortedBy { it.centerX }
        var best: SplitCandidate? = null

        for (splitIdx in 1 until sorted.size) {
            val leftGroup = sorted.subList(0, splitIdx)
            val rightGroup = sorted.subList(splitIdx, sorted.size)
            val maxLeftRight = leftGroup.maxOf { it.right }
            val minRightLeft = rightGroup.minOf { it.left }
            val gap = minRightLeft - maxLeftRight
            if (best == null || gap > best.gap) {
                best = SplitCandidate(leftGroup.toList(), rightGroup.toList(), gap)
            }
        }
        return best
    }

    private fun orderByRowBands(
        panels: List<NormalizedRect>,
        direction: PanelReadingDirection,
    ): List<NormalizedRect> {
        val sortedByTop = panels.sortedBy { it.top }
        val rows = mutableListOf<MutableList<NormalizedRect>>()

        for (panel in sortedByTop) {
            val matchingRow =
                rows.lastOrNull { row ->
                    val rowTop = row.minOf { it.top }
                    val rowBottom = row.maxOf { it.bottom }
                    val overlapY = min(rowBottom, panel.bottom) - max(rowTop, panel.top)
                    val minH = min(rowBottom - rowTop, panel.height).coerceAtLeast(0.001f)
                    overlapY / minH >= 0.45f
                }
            if (matchingRow != null) {
                matchingRow.add(panel)
            } else {
                rows.add(mutableListOf(panel))
            }
        }

        return rows.flatMap { row ->
            when (direction) {
                PanelReadingDirection.RTL -> row.sortedByDescending { it.right }
                PanelReadingDirection.LTR -> row.sortedBy { it.left }
                PanelReadingDirection.VERTICAL -> row.sortedBy { it.top }
            }
        }
    }
}
