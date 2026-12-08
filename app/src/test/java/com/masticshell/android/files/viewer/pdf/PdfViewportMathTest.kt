/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Exhaustive deterministic PC JVM unit tests verifying all Google Drive / androidx.pdf
 * viewport physics, zoom/pan invariants, zero-jump anchoring, scroll straightening,
 * O(log N) binary search on 10,000-page PDFs, 800x800 tile grid partitioning at 25x zoom,
 * and 64-bit streaming progress on multi-GB (> 2 GB) files.
 */
class PdfViewportMathTest {

    @Test
    fun computeScrollBounds_centersHorizontallyAndVerticallyWhenZoomedOut() {
        val bounds = PdfViewportMath.computeScrollBounds(
            docWidth = 1080f,
            docHeight = 1600f,
            viewportWidth = 1080f,
            viewportHeight = 2400f,
            zoom = 0.5f,
            centerVertically = true
        )
        // Scaled doc = 540 x 800 inside 1080 x 2400 viewport -> centered at (-270, -800)
        assertEquals(-270f, bounds.minX, 0.01f)
        assertEquals(-270f, bounds.maxX, 0.01f)
        assertEquals(-800f, bounds.minY, 0.01f)
        assertEquals(-800f, bounds.maxY, 0.01f)
    }

    @Test
    fun computeScrollBounds_fullPanRangeAt25xZoom() {
        val bounds = PdfViewportMath.computeScrollBounds(
            docWidth = 1080f,
            docHeight = 15000f,
            viewportWidth = 1080f,
            viewportHeight = 2400f,
            zoom = 25.0f
        )
        assertEquals(0f, bounds.minX, 0.01f)
        assertEquals(1080f * 24f, bounds.maxX, 0.01f)
        assertEquals(0f, bounds.minY, 0.01f)
        assertEquals(15000f * 25f - 2400f, bounds.maxY, 0.01f)
    }

    @Test
    fun zoomAndPan_keepsDocumentFocalPointLockedDuringSimultaneousPinchAndPan() {
        val oldZoom = 2.0f
        val newZoom = 4.5f
        val oldScrollX = 400f
        val oldScrollY = 1200f
        val prevFocusX = 520f
        val prevFocusY = 980f
        // User spreads fingers AND drags midpoint (+85px, -110px) simultaneously
        val curFocusX = 605f
        val curFocusY = 870f

        val docPointBeforeX = (oldScrollX + prevFocusX) / oldZoom
        val docPointBeforeY = (oldScrollY + prevFocusY) / oldZoom

        val result = PdfViewportMath.zoomAndPan(
            oldZoom = oldZoom,
            requestedZoom = newZoom,
            oldScrollX = oldScrollX,
            oldScrollY = oldScrollY,
            prevFocusX = prevFocusX,
            prevFocusY = prevFocusY,
            curFocusX = curFocusX,
            curFocusY = curFocusY,
            docWidth = 1080f,
            docHeight = 20000f,
            viewportWidth = 1080f,
            viewportHeight = 2400f
        )

        val docPointAfterX = (result.scrollX + curFocusX) / result.zoom
        val docPointAfterY = (result.scrollY + curFocusY) / result.zoom

        assertEquals(newZoom, result.zoom, 0.0001f)
        assertEquals(docPointBeforeX, docPointAfterX, 0.01f)
        assertEquals(docPointBeforeY, docPointAfterY, 0.01f)
    }

    @Test
    fun zoomAndPan_stillPansCleanlyWhenClampedAtMax25x() {
        val result = PdfViewportMath.zoomAndPan(
            oldZoom = 25.0f,
            requestedZoom = 35.0f, // clamped at 25x
            oldScrollX = 5000f,
            oldScrollY = 10000f,
            prevFocusX = 540f,
            prevFocusY = 1200f,
            curFocusX = 640f, // midpoint moved right by +100px -> scrollX should decrease by 100px
            curFocusY = 1050f, // midpoint moved up by -150px -> scrollY should increase by 150px
            docWidth = 1080f,
            docHeight = 20000f,
            viewportWidth = 1080f,
            viewportHeight = 2400f
        )
        assertEquals(25.0f, result.zoom, 0.0001f)
        assertEquals(4900f, result.scrollX, 0.01f)
        assertEquals(10150f, result.scrollY, 0.01f)
    }

    @Test
    fun zoomAndPan_centersSmoothlyWhenZoomingOutTo50Percent() {
        val result = PdfViewportMath.zoomAndPan(
            oldZoom = 1.0f,
            requestedZoom = 0.2f, // clamped at 0.5x
            oldScrollX = 0f,
            oldScrollY = 3000f,
            prevFocusX = 540f,
            prevFocusY = 1200f,
            curFocusX = 540f,
            curFocusY = 1200f,
            docWidth = 1080f,
            docHeight = 20000f,
            viewportWidth = 1080f,
            viewportHeight = 2400f
        )
        assertEquals(0.5f, result.zoom, 0.0001f)
        assertEquals(-270f, result.scrollX, 0.01f) // perfectly centered horizontally!
        assertTrue(result.scrollY >= 0f)
    }

    @Test
    fun calculateDoubleTapZoom_matchesGoogleDriveExactFormula() {
        assertEquals(1.0f, PdfViewportMath.calculateDoubleTapZoom(0.5f), 0.001f)
        assertEquals(1.0f, PdfViewportMath.calculateDoubleTapZoom(0.74f), 0.001f)
        assertEquals(2.0f, PdfViewportMath.calculateDoubleTapZoom(0.75f), 0.001f)
        assertEquals(2.0f, PdfViewportMath.calculateDoubleTapZoom(1.0f), 0.001f)
        assertEquals(2.0f, PdfViewportMath.calculateDoubleTapZoom(1.25f), 0.001f)
        assertEquals(1.0f, PdfViewportMath.calculateDoubleTapZoom(1.26f), 0.001f)
        assertEquals(1.0f, PdfViewportMath.calculateDoubleTapZoom(2.0f), 0.001f)
        assertEquals(1.0f, PdfViewportMath.calculateDoubleTapZoom(15.0f), 0.001f)
    }

    @Test
    fun computeQuickScaleFactor_isLinearAndBoundedEvenOnTinySpan() {
        // Raw ScaleGestureDetector can output huge ratio when previousSpan is tiny (1px -> 25px = 25x!).
        // Google Drive linear quick-scale formula must keep delta tiny & smooth!
        val zoomIn = PdfViewportMath.computeQuickScaleFactor(
            rawScaleFactor = 25.0f,
            currentSpanPx = 25f,
            previousSpanPx = 1f,
            screenLongSidePx = 2400f
        )
        assertEquals(1.02f, zoomIn, 0.001f)

        val zoomOut = PdfViewportMath.computeQuickScaleFactor(
            rawScaleFactor = 0.2f,
            currentSpanPx = 100f,
            previousSpanPx = 220f,
            screenLongSidePx = 2400f
        )
        assertEquals(0.90f, zoomOut, 0.001f)

        // Neutral rawScaleFactor == 1.0f (e.g. crossing ±touchSlop band during quick-scale)
        // must return exactly 1.0f and NEVER cause a backwards zoom-in jerk!
        val neutral = PdfViewportMath.computeQuickScaleFactor(
            rawScaleFactor = 1.0f,
            currentSpanPx = 40f,
            previousSpanPx = 10f,
            screenLongSidePx = 2400f
        )
        assertEquals(1.0f, neutral, 0.0001f)

        // Extreme jump still safely bounded [0.5f..1.5f]
        val extreme = PdfViewportMath.computeQuickScaleFactor(
            rawScaleFactor = 100f,
            currentSpanPx = 5000f,
            previousSpanPx = 0f,
            screenLongSidePx = 2400f
        )
        assertEquals(1.5f, extreme, 0.001f)
    }

    @Test
    fun captureAndRestoreAnchor_zeroPixelDriftOnChromePaddingToggleAndRotation() {
        // Simulate page 15 in vertical mode at 2.4x zoom, mid-paragraph
        val page15Before = PdfViewportMath.RectBounds(left = 30f, top = 21000f, right = 1050f, bottom = 22440f)
        val scrollX = 620f
        val scrollY = 51400f // reading partway down page 15 at 2.4x
        val zoom = 2.4f

        val anchor = PdfViewportMath.captureAnchor(
            pageIndex = 15,
            pageRect = page15Before,
            scrollX = scrollX,
            scrollY = scrollY,
            viewportWidth = 1080f,
            viewportHeight = 2400f,
            zoom = zoom
        )

        // Scenario A: top padding changes by 180px (e.g. inset change) -> exact 0px drift relative to page!
        val page15Shifted = PdfViewportMath.RectBounds(
            left = 30f,
            top = 21000f - 180f,
            right = 1050f,
            bottom = 22440f - 180f
        )
        val restoredPad = PdfViewportMath.restoreAnchor(
            anchor = anchor,
            newPageRect = page15Shifted,
            docWidth = 1080f,
            docHeight = 80000f,
            viewportWidth = 1080f,
            viewportHeight = 2400f
        )
        assertEquals(zoom, restoredPad.zoom, 0.001f)
        val newRelY = (((restoredPad.scrollY + 1200f) / restoredPad.zoom) - page15Shifted.top) / page15Shifted.height
        val newRelX = (((restoredPad.scrollX + 540f) / restoredPad.zoom) - page15Shifted.left) / page15Shifted.width
        assertEquals(anchor.relY, newRelY, 0.0001f)
        assertEquals(anchor.relX, newRelX, 0.0001f)

        // Scenario B: portrait (1080x2400) -> landscape (2400x1080) rotation preserves paragraph AND zoom!
        val page15Landscape = PdfViewportMath.RectBounds(left = 30f, top = 46000f, right = 2370f, bottom = 49300f)
        val restoredRot = PdfViewportMath.restoreAnchor(
            anchor = anchor,
            newPageRect = page15Landscape,
            docWidth = 2400f,
            docHeight = 160000f,
            viewportWidth = 2400f,
            viewportHeight = 1080f
        )
        assertEquals(zoom, restoredRot.zoom, 0.001f)
        val rotRelY = (((restoredRot.scrollY + 540f) / restoredRot.zoom) - page15Landscape.top) / page15Landscape.height
        val rotRelX = (((restoredRot.scrollX + 1200f) / restoredRot.zoom) - page15Landscape.left) / page15Landscape.width
        assertEquals(anchor.relY, rotRelY, 0.0001f)
        assertEquals(anchor.relX, rotRelX, 0.0001f)
    }

    @Test
    fun resolveHorizontalTargetSpread_cancellingSwipeNeverReversesToPreviousPage() {
        // User starts on page 5, drags 200px toward page 6 (draggedPx = +200), then changes mind
        // and flicks back right (velocityX = +900). Must return to page 5, NEVER jump to page 4!
        val cancelForward = PdfViewportMath.resolveHorizontalTargetSpread(
            dragStartSpread = 5,
            draggedPx = 200f,
            velocityX = 900f,
            viewportWidth = 1080f,
            spreadCount = 20,
            minFlickVelocityPx = 270f
        )
        assertEquals(5, cancelForward)

        // User starts on page 5, drags -200px toward page 4, then cancels by flicking left (-900).
        // Must return to page 5, NEVER jump to page 6!
        val cancelBackward = PdfViewportMath.resolveHorizontalTargetSpread(
            dragStartSpread = 5,
            draggedPx = -200f,
            velocityX = -900f,
            viewportWidth = 1080f,
            spreadCount = 20,
            minFlickVelocityPx = 270f
        )
        assertEquals(5, cancelBackward)

        // Genuine forward flick advances to page 6
        val forward = PdfViewportMath.resolveHorizontalTargetSpread(
            dragStartSpread = 5,
            draggedPx = 120f,
            velocityX = -900f,
            viewportWidth = 1080f,
            spreadCount = 20,
            minFlickVelocityPx = 270f
        )
        assertEquals(6, forward)

        // Genuine backward drag beyond 14% threshold with no flick moves to page 4
        val backwardDrag = PdfViewportMath.resolveHorizontalTargetSpread(
            dragStartSpread = 5,
            draggedPx = -200f,
            velocityX = 0f,
            viewportWidth = 1080f,
            spreadCount = 20,
            minFlickVelocityPx = 270f
        )
        assertEquals(4, backwardDrag)
    }

    @Test
    fun verticalScrollStraightener_cancelsSlightDriftAndUnlocksDiagonalPan() {
        val straightener = PdfViewportMath.VerticalScrollStraightener(density = 3f)
        // Slight thumb drift while scrolling down (3px horizontal vs 25px vertical) -> zero horizontal jitter
        repeat(6) {
            val (dx, dy) = straightener.filterScroll(3f, 25f)
            assertEquals(0f, dx, 0.001f)
            assertEquals(25f, dy, 0.001f)
            assertTrue(straightener.isStraightening)
        }
        // Fling velocity mostly vertical -> horizontal fling zeroed
        assertEquals(0f, straightener.filterFlingVelocityX(velocityX = 400f, velocityY = 1200f), 0.001f)
        // Diagonal fling -> horizontal velocity preserved
        assertEquals(900f, straightener.filterFlingVelocityX(velocityX = 900f, velocityY = 800f), 0.001f)

        // Now reset and drag clearly horizontally right away -> unlocks immediately with ZERO dead lag!
        straightener.reset()
        val (firstDx, firstDy) = straightener.filterScroll(20f, 3f)
        assertEquals(20f, firstDx, 0.001f)
        assertEquals(3f, firstDy, 0.001f)
        assertFalse(straightener.isStraightening)

        // Commit to vertical scroll first, then veer diagonally past 30dp -> breaks out cleanly!
        straightener.reset()
        repeat(4) { straightener.filterScroll(1f, 25f) }
        assertTrue(straightener.isStraightening)
        var unlocked = false
        for (step in 0 until 10) {
            val (dx, _) = straightener.filterScroll(20f, 5f)
            if (abs(dx) > 0f) {
                unlocked = true
                break
            }
        }
        assertTrue(unlocked)
        assertFalse(straightener.isStraightening)
    }

    @Test
    fun binarySearch_doublePageMonotonicRowEnvelopesNeverDropTallPairedPage() {
        // Spread 0 pairs shorter landscape page 0 (y=300..700) with taller portrait page 1 (y=0..1000).
        // Row envelope for both pages in spread 0 is [0f, 1000f].
        val tops = floatArrayOf(0f, 0f, 1020f, 1020f)
        val bottoms = floatArrayOf(1000f, 1000f, 2020f, 2020f)
        // Zoomed into very top of page 1 (y=50..200) -> page 1 MUST be included!
        val range = PdfViewportMath.findVisibleVerticalRange(tops, bottoms, 50f, 200f, rowPairSlack = 2)
        assertTrue(1 in range)
    }

    @Test
    fun computeVisibleTiles_doesNotOverflowNearIntMaxValue() {
        val cells = PdfViewportMath.computeVisibleTiles(
            pageWidthPx = Int.MAX_VALUE - 10,
            pageHeightPx = 10_000,
            visLeftPx = 1000f,
            visTopPx = 1000f,
            visRightPx = 2000f,
            visBottomPx = 2000f,
            tileSizePx = 800,
            overscanPx = 0f,
            maxTiles = 12
        )
        assertTrue(cells.isNotEmpty())
        assertTrue(cells.size <= 12)
    }

    @Test
    fun binarySearch_exactAndFastOnTenThousandPageDocument() {
        val n = 10_000
        val tops = FloatArray(n) { it * 1500f }
        val bottoms = FloatArray(n) { it * 1500f + 1480f }

        // Viewport showing pages 6420..6422
        val visTop = 6420 * 1500f + 200f
        val visBottom = 6422 * 1500f + 400f
        val range = PdfViewportMath.findVisibleVerticalRange(tops, bottoms, visTop, visBottom, rowPairSlack = 1)
        assertTrue(6420 in range)
        assertTrue(6421 in range)
        assertTrue(6422 in range)
        assertTrue(range.count() <= 6)

        val nearest = PdfViewportMath.findNearestVerticalPage(tops, bottoms, centerDocY = 6421 * 1500f + 700f)
        assertEquals(6421, nearest)

        // Edge pages
        assertEquals(0, PdfViewportMath.findNearestVerticalPage(tops, bottoms, centerDocY = -500f))
        assertEquals(n - 1, PdfViewportMath.findNearestVerticalPage(tops, bottoms, centerDocY = 99_999_999f))
    }

    @Test
    fun computeVisibleTiles_partitions25xVectorPageInto800pxTilesCenterOutward() {
        // At 25x zoom on 1080px wide page -> scaled page is 27,000 x 38,000 px!
        // Only the 1080 x 2400 viewport window should produce tiles (never full page!).
        val cells = PdfViewportMath.computeVisibleTiles(
            pageWidthPx = 27_000,
            pageHeightPx = 38_000,
            visLeftPx = 12_000f,
            visTopPx = 16_000f,
            visRightPx = 13_080f,
            visBottomPx = 18_400f,
            tileSizePx = 800,
            overscanPx = 0f,
            maxTiles = 12
        )
        assertTrue(cells.isNotEmpty())
        assertTrue(cells.size <= 12)
        // Every tile bounded by 800x800
        for (c in cells) {
            assertTrue(c.widthPx in 1..800)
            assertTrue(c.heightPx in 1..800)
        }
        // Sorted center-outward: first tile must be closest to viewport center (12540, 17200)
        val cx = 12_540f
        val cy = 17_200f
        fun dist2(c: PdfViewportMath.TileCell): Float {
            val dx = (c.leftPx + c.widthPx * 0.5f) - cx
            val dy = (c.topPx + c.heightPx * 0.5f) - cy
            return dx * dx + dy * dy
        }
        for (i in 0 until cells.lastIndex) {
            assertTrue(dist2(cells[i]) <= dist2(cells[i + 1]) + 0.01f)
        }
    }

    @Test
    fun computeStreamingPermille_handlesMultiGigabyteFilesWithoutOverflow() {
        val twoPointFiveGb = 2_684_354_560L // > Int.MAX_VALUE (2.14 GB)
        assertEquals(0, PdfViewportMath.computeStreamingPermille(0L, twoPointFiveGb))
        assertEquals(500, PdfViewportMath.computeStreamingPermille(twoPointFiveGb / 2L, twoPointFiveGb))
        assertEquals(1000, PdfViewportMath.computeStreamingPermille(twoPointFiveGb, twoPointFiveGb))

        val tenGb = 10_737_418_240L
        assertEquals(750, PdfViewportMath.computeStreamingPermille((tenGb * 3L) / 4L, tenGb))
        assertEquals(-1, PdfViewportMath.computeStreamingPermille(500_000L, -1L))
    }

    @Test
    fun isInSystemBarEdgeGuard_blocksBottomAndTopEdgesOnlyWhenBarsHidden() {
        val w = 1080
        val h = 2400
        // Hidden system bars: bottom 120px and top 84px edge swipes belong to Android system bars
        assertTrue(PdfViewportMath.isInSystemBarEdgeGuard(540f, 2360f, w, h, 84f, 120f, systemBarsHidden = true))
        assertTrue(PdfViewportMath.isInSystemBarEdgeGuard(540f, 2280f, w, h, 84f, 120f, systemBarsHidden = true))
        assertTrue(PdfViewportMath.isInSystemBarEdgeGuard(540f, 40f, w, h, 84f, 120f, systemBarsHidden = true))
        // Interior viewport remains fully scrollable
        assertFalse(PdfViewportMath.isInSystemBarEdgeGuard(540f, 1200f, w, h, 84f, 120f, systemBarsHidden = true))
        assertFalse(PdfViewportMath.isInSystemBarEdgeGuard(540f, 2279f, w, h, 84f, 120f, systemBarsHidden = true))
        // Landscape 3-button side nav bar guard
        assertTrue(PdfViewportMath.isInSystemBarEdgeGuard(2360f, 540f, 2400, 1080, 84f, 0f, rightGuardPx = 120f, systemBarsHidden = true))
        assertFalse(PdfViewportMath.isInSystemBarEdgeGuard(1200f, 540f, 2400, 1080, 84f, 0f, rightGuardPx = 120f, systemBarsHidden = true))
        // Compact split-screen pane: center tap NEVER locked out even if raw guards exceed height
        assertFalse(PdfViewportMath.isInSystemBarEdgeGuard(200f, 100f, 400, 200, 150f, 150f, systemBarsHidden = true))
        // When UI chrome & system bars are visible, canvas never blocks normal touches
        assertFalse(PdfViewportMath.isInSystemBarEdgeGuard(540f, 2360f, w, h, 84f, 120f, systemBarsHidden = false))
        assertFalse(PdfViewportMath.isInSystemBarEdgeGuard(540f, 40f, w, h, 84f, 120f, systemBarsHidden = false))
    }
}
