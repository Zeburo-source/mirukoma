package eu.kanade.tachiyomi.ui.reader.viewer.panel

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Computes smartphone-friendly Guided View camera steps ([PanelViewportStep]) for a page's panels.
 *
 * Adapts to narrow portrait phone displays by:
 * - Adding comfortable breathing margins around panel borders
 * - Offsetting camera centers away from top/bottom punch-hole cutouts on Android 15
 * - Automatically splitting very wide panoramic panels (or very tall vertical panels) into
 *   overlapping volume-key sub-steps so dialogue text never shrinks to unreadable size.
 */
object SmartphoneViewportPlanner {
    private const val PANEL_BREATHING_PADDING = 0.025f
    private const val VIEWPORT_SAFE_MARGIN = 0.95f
    private const val SUBSCROLL_OVERLAP = 0.22f

    fun planSteps(
        panels: List<NormalizedRect>,
        sWidth: Int,
        sHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
        minScale: Float,
        maxScale: Float,
        readingDirection: PanelReadingDirection,
        topInset: Float = 0f,
        bottomInset: Float = 0f,
    ): List<PanelViewportStep> {
        if (sWidth <= 0 || sHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) {
            return emptyList()
        }

        val effectivePanels =
            panels.ifEmpty {
                listOf(NormalizedRect(0f, 0f, 1f, 1f))
            }

        val safeViewW = (viewWidth * VIEWPORT_SAFE_MARGIN).coerceAtLeast(1f)
        val safeHeightPx = (viewHeight - topInset - bottomInset).coerceAtLeast(viewHeight * 0.65f)
        val safeViewH = (safeHeightPx * VIEWPORT_SAFE_MARGIN).coerceAtLeast(1f)
        val safeScreenAspect = safeViewW / safeViewH
        val insetShiftFactor = (topInset - bottomInset) * 0.5f

        data class RawStep(
            val panelIndex: Int,
            val panelRect: NormalizedRect,
            val centerX: Float,
            val centerY: Float,
            val scale: Float,
        )

        val rawSteps = mutableListOf<RawStep>()

        effectivePanels.forEachIndexed { panelIdx, panel ->
            val isFullPagePanel = panel.area >= 0.88f
            val framed =
                if (isFullPagePanel) {
                    panel
                } else {
                    panel.expand(
                        dx = panel.width * PANEL_BREATHING_PADDING,
                        dy = panel.height * PANEL_BREATHING_PADDING,
                    )
                }

            val pxLeft = framed.left * sWidth
            val pxRight = framed.right * sWidth
            val pxTop = framed.top * sHeight
            val pxBottom = framed.bottom * sHeight
            val panelPxW = (pxRight - pxLeft).coerceAtLeast(1f)
            val panelPxH = (pxBottom - pxTop).coerceAtLeast(1f)
            val panelAspect = panelPxW / panelPxH

            val fitScale = min(safeViewW / panelPxW, safeViewH / panelPxH).coerceIn(minScale, maxScale)

            // Case 1: Very wide horizontal panel on a portrait smartphone (e.g. panoramic strip or double-page spread)
            val isWidePanoramic =
                viewHeight > viewWidth &&
                    panelAspect > safeScreenAspect * 1.80f &&
                    framed.width >= 0.58f

            // Case 2: Very tall narrow column panel where fitting height makes width tiny
            val fitWidthScale = (safeViewW / panelPxW).coerceIn(minScale, maxScale)
            val isTallColumn =
                !isWidePanoramic &&
                    (panelPxH * fitWidthScale) > safeViewH * 1.30f &&
                    framed.height >= 0.55f &&
                    framed.width <= 0.65f

            if (isWidePanoramic) {
                // Boost scale so the wide panel fills at least ~45% of safe screen height (up to 1.85x fitScale)
                val desiredHeightScale = (safeViewH * 0.46f) / panelPxH
                val targetScale =
                    max(fitScale, min(desiredHeightScale, fitScale * 1.85f))
                        .coerceIn(minScale, maxScale)
                val visibleSourceW = safeViewW / targetScale

                if (panelPxW > visibleSourceW * 1.12f) {
                    val centersX =
                        computeAxisStops(pxLeft, pxRight, visibleSourceW, reverse = readingDirection == PanelReadingDirection.RTL)
                    val adjustedCenterY = ((pxTop + pxBottom) * 0.5f) - (insetShiftFactor / targetScale)
                    for (cx in centersX) {
                        rawSteps.add(RawStep(panelIdx, panel, cx, adjustedCenterY, targetScale))
                    }
                } else {
                    val adjustedCenterY = ((pxTop + pxBottom) * 0.5f) - (insetShiftFactor / fitScale)
                    rawSteps.add(RawStep(panelIdx, panel, (pxLeft + pxRight) * 0.5f, adjustedCenterY, fitScale))
                }
            } else if (isTallColumn) {
                val targetScale = min(fitWidthScale, fitScale * 1.80f).coerceIn(minScale, maxScale)
                val visibleSourceH = safeViewH / targetScale
                if (panelPxH > visibleSourceH * 1.12f) {
                    val centersY = computeAxisStops(pxTop, pxBottom, visibleSourceH, reverse = false)
                    val cx = (pxLeft + pxRight) * 0.5f
                    for (cy in centersY) {
                        rawSteps.add(RawStep(panelIdx, panel, cx, cy - (insetShiftFactor / targetScale), targetScale))
                    }
                } else {
                    val adjustedCenterY = ((pxTop + pxBottom) * 0.5f) - (insetShiftFactor / fitScale)
                    rawSteps.add(RawStep(panelIdx, panel, (pxLeft + pxRight) * 0.5f, adjustedCenterY, fitScale))
                }
            } else {
                val adjustedCenterY = ((pxTop + pxBottom) * 0.5f) - (insetShiftFactor / fitScale)
                rawSteps.add(
                    RawStep(
                        panelIndex = panelIdx,
                        panelRect = panel,
                        centerX = (pxLeft + pxRight) * 0.5f,
                        centerY = adjustedCenterY,
                        scale = fitScale,
                    ),
                )
            }
        }

        val totalSteps = rawSteps.size
        val totalPanels = effectivePanels.size
        return rawSteps.mapIndexed { idx, step ->
            PanelViewportStep(
                stepIndex = idx,
                totalSteps = totalSteps,
                panelIndex = step.panelIndex,
                totalPanels = totalPanels,
                panelRect = step.panelRect,
                focusCenterX = step.centerX.coerceIn(0f, sWidth.toFloat()),
                focusCenterY = step.centerY.coerceIn(0f, sHeight.toFloat()),
                targetScale = step.scale,
            )
        }
    }

    /**
     * Generates evenly spaced viewport centers covering [start, end] with window size [window]
     * and [SUBSCROLL_OVERLAP] visual continuity between consecutive presses.
     */
    private fun computeAxisStops(
        start: Float,
        end: Float,
        window: Float,
        reverse: Boolean,
    ): List<Float> {
        val span = end - start
        if (span <= window) {
            return listOf((start + end) * 0.5f)
        }
        val effectiveStride = (window * (1f - SUBSCROLL_OVERLAP)).coerceAtLeast(window * 0.4f)
        val numStops = (1 + ceil((span - window) / effectiveStride).toInt()).coerceIn(2, 4)
        val firstCenter = start + window * 0.5f
        val lastCenter = end - window * 0.5f
        if (lastCenter <= firstCenter) {
            return listOf((start + end) * 0.5f)
        }

        val stops =
            (0 until numStops).map { i ->
                val t = i.toFloat() / (numStops - 1).toFloat()
                firstCenter + (lastCenter - firstCenter) * t
            }
        return if (reverse) stops.asReversed() else stops
    }
}
