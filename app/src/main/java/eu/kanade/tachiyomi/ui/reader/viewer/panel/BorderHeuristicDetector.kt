package eu.kanade.tachiyomi.ui.reader.viewer.panel

import kotlin.math.abs
import kotlin.math.max

/**
 * Fast algorithmic panel detector using adaptive gutter background estimation
 * and Recursive XY-Cut projection segmentation.
 *
 * Works completely offline on downsampled ARGB pixel arrays (~320px), handling white, black,
 * and tinted comic gutters as both a complement and fallback to the TFLite YOLO model.
 */
object BorderHeuristicDetector {
    private const val MAX_RECURSION_DEPTH = 6
    private const val GUTTER_FG_RATIO_THRESHOLD = 0.032f
    private const val TIGHTEN_FG_RATIO_THRESHOLD = 0.015f
    private const val COLOR_DIFF_THRESHOLD = 32

    fun detect(
        pixels: IntArray,
        width: Int,
        height: Int,
    ): List<NormalizedRect> {
        if (width < 32 || height < 32 || pixels.size < width * height) {
            return emptyList()
        }

        val (bgR, bgG, bgB) = estimateBackgroundColor(pixels, width, height)
        val foreground = buildForegroundMask(pixels, width, height, bgR, bgG, bgB)

        val minPanelW = max(8, (width * 0.12f).toInt())
        val minPanelH = max(8, (height * 0.08f).toInt())
        val minGutterW = max(2, width / 160)
        val minGutterH = max(2, height / 180)

        val outerBounds = tightenRegion(foreground, width, 0, 0, width, height) ?: return emptyList()
        if (outerBounds.width < minPanelW || outerBounds.height < minPanelH) {
            return emptyList()
        }

        val pixelRects = mutableListOf<IntRect>()
        segmentRegion(
            fg = foreground,
            imgW = width,
            region = outerBounds,
            minPanelW = minPanelW,
            minPanelH = minPanelH,
            minGutterW = minGutterW,
            minGutterH = minGutterH,
            depth = 0,
            out = pixelRects,
        )

        return pixelRects.mapNotNull { r ->
            val norm =
                NormalizedRect(
                    left = r.x0.toFloat() / width.toFloat(),
                    top = r.y0.toFloat() / height.toFloat(),
                    right = r.x1.toFloat() / width.toFloat(),
                    bottom = r.y1.toFloat() / height.toFloat(),
                ).clamp()
            if (norm.width >= 0.08f && norm.height >= 0.06f && norm.area >= 0.018f) norm else null
        }
    }

    private data class IntRect(
        val x0: Int,
        val y0: Int,
        val x1: Int,
        val y1: Int,
    ) {
        val width: Int get() = x1 - x0
        val height: Int get() = y1 - y0
    }

    private fun estimateBackgroundColor(
        pixels: IntArray,
        width: Int,
        height: Int,
    ): Triple<Int, Int, Int> {
        val rs = ArrayList<Int>(512)
        val gs = ArrayList<Int>(512)
        val bs = ArrayList<Int>(512)

        val marginX = max(1, (width * 0.02f).toInt())
        val marginY = max(1, (height * 0.02f).toInt())
        val stepX = max(1, width / 40)
        val stepY = max(1, height / 40)

        for (x in 0 until width step stepX) {
            for (y in 0 until marginY) {
                addRgb(pixels[y * width + x], rs, gs, bs)
            }
            for (y in (height - marginY) until height) {
                addRgb(pixels[y * width + x], rs, gs, bs)
            }
        }
        for (y in 0 until height step stepY) {
            for (x in 0 until marginX) {
                addRgb(pixels[y * width + x], rs, gs, bs)
            }
            for (x in (width - marginX) until width) {
                addRgb(pixels[y * width + x], rs, gs, bs)
            }
        }

        if (rs.isEmpty()) return Triple(255, 255, 255)
        rs.sort()
        gs.sort()
        bs.sort()
        val mid = rs.size / 2
        return Triple(rs[mid], gs[mid], bs[mid])
    }

    private fun addRgb(
        argb: Int,
        rs: MutableList<Int>,
        gs: MutableList<Int>,
        bs: MutableList<Int>,
    ) {
        rs.add((argb shr 16) and 0xFF)
        gs.add((argb shr 8) and 0xFF)
        bs.add(argb and 0xFF)
    }

    private fun buildForegroundMask(
        pixels: IntArray,
        width: Int,
        height: Int,
        bgR: Int,
        bgG: Int,
        bgB: Int,
    ): BooleanArray {
        val mask = BooleanArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                val c = pixels[rowOffset + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val diff = max(abs(r - bgR), max(abs(g - bgG), abs(b - bgB)))
                mask[rowOffset + x] = diff > COLOR_DIFF_THRESHOLD
            }
        }
        return mask
    }

    private fun tightenRegion(
        fg: BooleanArray,
        imgW: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
    ): IntRect? {
        val regionW = x1 - x0
        val regionH = y1 - y0
        if (regionW <= 0 || regionH <= 0) return null

        val minRowHits = max(1, (regionW * TIGHTEN_FG_RATIO_THRESHOLD).toInt())
        var top = y0
        while (top < y1 && countRowFg(fg, imgW, top, x0, x1) < minRowHits) {
            top++
        }
        var bottom = y1 - 1
        while (bottom >= top && countRowFg(fg, imgW, bottom, x0, x1) < minRowHits) {
            bottom--
        }
        if (bottom < top) return null

        val tightenedH = bottom - top + 1
        val minColHits = max(1, (tightenedH * TIGHTEN_FG_RATIO_THRESHOLD).toInt())
        var left = x0
        while (left < x1 && countColFg(fg, imgW, left, top, bottom + 1) < minColHits) {
            left++
        }
        var right = x1 - 1
        while (right >= left && countColFg(fg, imgW, right, top, bottom + 1) < minColHits) {
            right--
        }
        if (right < left) return null

        return IntRect(left, top, right + 1, bottom + 1)
    }

    private fun segmentRegion(
        fg: BooleanArray,
        imgW: Int,
        region: IntRect,
        minPanelW: Int,
        minPanelH: Int,
        minGutterW: Int,
        minGutterH: Int,
        depth: Int,
        out: MutableList<IntRect>,
    ) {
        if (depth >= MAX_RECURSION_DEPTH) {
            out.add(region)
            return
        }

        // 1. Try horizontal gutter splits
        if (region.height >= minPanelH * 2 + minGutterH) {
            val maxFgInGutterRow = (region.width * GUTTER_FG_RATIO_THRESHOLD).toInt()
            val isRowGutter = BooleanArray(region.height)
            for (y in region.y0 until region.y1) {
                isRowGutter[y - region.y0] = countRowFg(fg, imgW, y, region.x0, region.x1) <= maxFgInGutterRow
            }
            val rowBands = findContentSegments(isRowGutter, region.y0, minGutterH, minPanelH)
            if (rowBands.size >= 2) {
                for ((by0, by1) in rowBands) {
                    val tightened = tightenRegion(fg, imgW, region.x0, by0, region.x1, by1) ?: continue
                    if (tightened.width >= minPanelW && tightened.height >= minPanelH) {
                        segmentRegion(fg, imgW, tightened, minPanelW, minPanelH, minGutterW, minGutterH, depth + 1, out)
                    }
                }
                return
            }
        }

        // 2. Try vertical gutter splits
        if (region.width >= minPanelW * 2 + minGutterW) {
            val maxFgInGutterCol = (region.height * GUTTER_FG_RATIO_THRESHOLD).toInt()
            val isColGutter = BooleanArray(region.width)
            for (x in region.x0 until region.x1) {
                isColGutter[x - region.x0] = countColFg(fg, imgW, x, region.y0, region.y1) <= maxFgInGutterCol
            }
            val colBands = findContentSegments(isColGutter, region.x0, minGutterW, minPanelW)
            if (colBands.size >= 2) {
                for ((bx0, bx1) in colBands) {
                    val tightened = tightenRegion(fg, imgW, bx0, region.y0, bx1, region.y1) ?: continue
                    if (tightened.width >= minPanelW && tightened.height >= minPanelH) {
                        segmentRegion(fg, imgW, tightened, minPanelW, minPanelH, minGutterW, minGutterH, depth + 1, out)
                    }
                }
                return
            }
        }

        out.add(region)
    }

    /**
     * Splits a 1D span into content intervals separated by contiguous gutter runs of >= [minGutterSize],
     * merging back any sliver smaller than [minSegmentSize] so minor internal whitespace doesn't create tiny fragments.
     */
    private fun findContentSegments(
        isGutter: BooleanArray,
        offset: Int,
        minGutterSize: Int,
        minSegmentSize: Int,
    ): List<Pair<Int, Int>> {
        val cuts = mutableListOf<Pair<Int, Int>>() // gutter intervals [gStart, gEnd)
        var i = 0
        while (i < isGutter.size) {
            if (isGutter[i]) {
                val start = i
                while (i < isGutter.size && isGutter[i]) {
                    i++
                }
                if (i - start >= minGutterSize && start > 0 && i < isGutter.size) {
                    cuts.add(start to i)
                }
            } else {
                i++
            }
        }
        if (cuts.isEmpty()) return emptyList()

        val rawSegments = mutableListOf<Pair<Int, Int>>()
        var segStart = 0
        for ((gStart, gEnd) in cuts) {
            rawSegments.add((offset + segStart) to (offset + gStart))
            segStart = gEnd
        }
        rawSegments.add((offset + segStart) to (offset + isGutter.size))

        // Merge overly thin fragments into their neighbor rather than creating Tiny noise boxes.
        val validSegments = mutableListOf<Pair<Int, Int>>()
        var idx = 0
        while (idx < rawSegments.size) {
            var current = rawSegments[idx]
            while (current.second - current.first < minSegmentSize && idx + 1 < rawSegments.size) {
                idx++
                current = current.first to rawSegments[idx].second
            }
            if (current.second - current.first < minSegmentSize && validSegments.isNotEmpty()) {
                val prev = validSegments.removeAt(validSegments.lastIndex)
                validSegments.add(prev.first to current.second)
            } else {
                validSegments.add(current)
            }
            idx++
        }

        return if (validSegments.size >= 2) validSegments else emptyList()
    }

    private fun countRowFg(
        fg: BooleanArray,
        imgW: Int,
        y: Int,
        x0: Int,
        x1: Int,
    ): Int {
        var count = 0
        val base = y * imgW
        for (x in x0 until x1) {
            if (fg[base + x]) count++
        }
        return count
    }

    private fun countColFg(
        fg: BooleanArray,
        imgW: Int,
        x: Int,
        y0: Int,
        y1: Int,
    ): Int {
        var count = 0
        for (y in y0 until y1) {
            if (fg[y * imgW + x]) count++
        }
        return count
    }
}
