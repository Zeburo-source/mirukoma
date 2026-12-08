package eu.kanade.tachiyomi.ui.reader.viewer.panel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelNavigationTest {
    @Test
    fun `orders manga panels right-to-left top-to-bottom including staggered rows`() {
        val topRight = NormalizedRect(0.52f, 0.04f, 0.96f, 0.34f)
        val topLeft = NormalizedRect(0.04f, 0.05f, 0.48f, 0.35f) // slightly staggered vertically
        val midWide = NormalizedRect(0.04f, 0.38f, 0.96f, 0.64f)
        val botRight = NormalizedRect(0.50f, 0.68f, 0.96f, 0.96f)
        val botLeft = NormalizedRect(0.04f, 0.68f, 0.46f, 0.96f)

        val ordered =
            PanelOrderer.processAndOrder(
                rawPanels = listOf(botLeft, topLeft, midWide, botRight, topRight),
                direction = PanelReadingDirection.RTL,
            )

        assertEquals(listOf(topRight, topLeft, midWide, botRight, botLeft), ordered)
    }

    @Test
    fun `orders western comic panels left-to-right top-to-bottom`() {
        val topLeft = NormalizedRect(0.04f, 0.04f, 0.48f, 0.48f)
        val topRight = NormalizedRect(0.52f, 0.04f, 0.96f, 0.48f)
        val botLeft = NormalizedRect(0.04f, 0.52f, 0.48f, 0.96f)
        val botRight = NormalizedRect(0.52f, 0.52f, 0.96f, 0.96f)

        val ordered =
            PanelOrderer.processAndOrder(
                rawPanels = listOf(botRight, topRight, botLeft, topLeft),
                direction = PanelReadingDirection.LTR,
            )

        assertEquals(listOf(topLeft, topRight, botLeft, botRight), ordered)
    }

    @Test
    fun `orders 4-koma two-column manga right column first then left column`() {
        val r1 = NormalizedRect(0.54f, 0.05f, 0.95f, 0.26f)
        val r2 = NormalizedRect(0.54f, 0.29f, 0.95f, 0.50f)
        val r3 = NormalizedRect(0.54f, 0.53f, 0.95f, 0.74f)
        val l1 = NormalizedRect(0.05f, 0.05f, 0.46f, 0.26f)
        val l2 = NormalizedRect(0.05f, 0.29f, 0.46f, 0.50f)
        val l3 = NormalizedRect(0.05f, 0.53f, 0.46f, 0.74f)

        val ordered =
            PanelOrderer.processAndOrder(
                rawPanels = listOf(l1, r2, l3, r1, l2, r3),
                direction = PanelReadingDirection.RTL,
            )

        assertEquals(listOf(r1, r2, r3, l1, l2, l3), ordered)
    }

    @Test
    fun `strips decorative outer page frame and absorbs protruding speech bubble`() {
        val outerPageBorder = NormalizedRect(0.01f, 0.01f, 0.99f, 0.99f)
        val panel1 = NormalizedRect(0.52f, 0.08f, 0.94f, 0.48f)
        val panel2 = NormalizedRect(0.06f, 0.08f, 0.48f, 0.48f)
        val panel3 = NormalizedRect(0.06f, 0.54f, 0.94f, 0.94f)
        // Speech bubble sticking slightly above panel1's top border
        val protrudingBubble = NormalizedRect(0.60f, 0.03f, 0.78f, 0.16f)

        val ordered =
            PanelOrderer.processAndOrder(
                rawPanels = listOf(outerPageBorder, panel1, panel2, panel3),
                textBubbles = listOf(protrudingBubble),
                direction = PanelReadingDirection.RTL,
            )

        assertEquals(3, ordered.size)
        assertEquals(0.03f, ordered[0].top, 0.001f)
    }

    @Test
    fun `border heuristic detects panels with both white and black comic gutters`() {
        val w = 200
        val h = 300
        for (gutterIsBlack in listOf(false, true)) {
            val bg = if (gutterIsBlack) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            val fg = if (gutterIsBlack) 0xFFE0C060.toInt() else 0xFF202020.toInt()
            val pixels = IntArray(w * h) { bg }

            fun fillRect(
                x0: Int,
                y0: Int,
                x1: Int,
                y1: Int,
            ) {
                for (y in y0 until y1) {
                    for (x in x0 until x1) {
                        pixels[y * w + x] = fg
                    }
                }
            }

            // 2x2 grid of comic panels separated by clear gutters
            fillRect(12, 15, 92, 140)
            fillRect(108, 15, 188, 140)
            fillRect(12, 160, 92, 285)
            fillRect(108, 160, 188, 285)

            val panels = BorderHeuristicDetector.detect(pixels, w, h)
            assertEquals("Failed for gutterIsBlack=$gutterIsBlack", 4, panels.size)
        }
    }

    @Test
    fun `hybrid fusion prefers multi-panel heuristic over single whole-page ML box`() {
        val giantMl = listOf(NormalizedRect(0.02f, 0.02f, 0.98f, 0.98f))
        val heuristic =
            listOf(
                NormalizedRect(0.05f, 0.05f, 0.95f, 0.46f),
                NormalizedRect(0.05f, 0.52f, 0.95f, 0.95f),
            )

        val fused = PanelDetectionManager.fuseDetections(giantMl, heuristic, mlAvailable = true)
        assertEquals(2, fused.size)
    }

    @Test
    fun `smartphone viewport planner sub-scrolls wide panoramic panels in reading direction`() {
        val widePanel = NormalizedRect(0.04f, 0.35f, 0.96f, 0.52f)
        val stepsRtl =
            SmartphoneViewportPlanner.planSteps(
                panels = listOf(widePanel),
                sWidth = 1600,
                sHeight = 2400,
                viewWidth = 1080,
                viewHeight = 2400,
                minScale = 0.675f,
                maxScale = 4.0f,
                readingDirection = PanelReadingDirection.RTL,
                topInset = 90f,
                bottomInset = 0f,
            )

        assertTrue("Expected wide panel to split into >= 2 stops on narrow phone", stepsRtl.size >= 2)
        // RTL must start on the right side of the panoramic panel and pan left
        assertTrue(stepsRtl.first().focusCenterX > stepsRtl.last().focusCenterX)
    }
}
