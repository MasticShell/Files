/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure Kotlin viewport, zoom, scroll-straightening, tile-grid, and binary-search geometry math
 * aligned with Google Drive / AndroidX PdfView (`androidx.pdf`).
 *
 * Intentionally has zero Android runtime dependencies so every invariant can be verified
 * deterministically by JVM unit tests on PC.
 */
object PdfViewportMath {
    const val MIN_ZOOM: Float = 0.5f
    const val MAX_ZOOM: Float = 25.0f
    const val FIT_ZOOM: Float = 1.0f
    const val DOUBLE_TAP_ZOOM: Float = 2.0f
    const val DOUBLE_TAP_EPSILON: Float = 0.25f

    const val TILE_SIZE_PX: Int = 800
    const val SCROLL_CORRECTION_RATIO: Float = 1.5f
    const val MAX_SCROLL_WINDOW_DP: Float = 70f
    const val MIN_SCROLL_TO_SWITCH_DP: Float = 30f

    data class ScrollBounds(
        val minX: Float,
        val maxX: Float,
        val minY: Float,
        val maxY: Float
    ) {
        fun clampX(x: Float): Float = x.coerceIn(minX, maxX)
        fun clampY(y: Float): Float = y.coerceIn(minY, maxY)
    }

    data class ZoomScrollState(
        val zoom: Float,
        val scrollX: Float,
        val scrollY: Float
    )

    data class ReadingAnchor(
        val pageIndex: Int,
        val relX: Float,
        val relY: Float,
        val zoom: Float
    )

    data class RectBounds(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) * 0.5f
        val centerY: Float get() = (top + bottom) * 0.5f
    }

    data class TileCell(
        val row: Int,
        val col: Int,
        val key: Long,
        val leftPx: Int,
        val topPx: Int,
        val widthPx: Int,
        val heightPx: Int
    )

    /**
     * Computes valid scroll bounds. When zoomed content is narrower/shorter than the viewport
     * (e.g. zooming out to 50% or a short single-page PDF), returns a centered negative scroll
     * coordinate so the document stays cleanly centered like Google Drive.
     */
    fun computeScrollBounds(
        docWidth: Float,
        docHeight: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        zoom: Float,
        centerVertically: Boolean = true
    ): ScrollBounds {
        val scaledW = docWidth * zoom
        val scaledH = docHeight * zoom
        val minX: Float
        val maxX: Float
        if (scaledW <= viewportWidth) {
            val centeredX = (scaledW - viewportWidth) * 0.5f
            minX = centeredX
            maxX = centeredX
        } else {
            minX = 0f
            maxX = scaledW - viewportWidth
        }

        val minY: Float
        val maxY: Float
        if (scaledH <= viewportHeight) {
            val centeredY = if (centerVertically) (scaledH - viewportHeight) * 0.5f else 0f
            minY = centeredY
            maxY = centeredY
        } else {
            minY = 0f
            maxY = scaledH - viewportHeight
        }
        return ScrollBounds(minX, maxX, minY, maxY)
    }

    /**
     * Applies anchored zoom AND simultaneous two-finger focal-point translation in a single step,
     * keeping the document point under (prevFocusX, prevFocusY) locked to (curFocusX, curFocusY).
     */
    fun zoomAndPan(
        oldZoom: Float,
        requestedZoom: Float,
        oldScrollX: Float,
        oldScrollY: Float,
        prevFocusX: Float,
        prevFocusY: Float,
        curFocusX: Float,
        curFocusY: Float,
        docWidth: Float,
        docHeight: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        minZoom: Float = MIN_ZOOM,
        maxZoom: Float = MAX_ZOOM,
        centerVertically: Boolean = true
    ): ZoomScrollState {
        val safeOldZoom = max(0.01f, oldZoom)
        val clampedZoom = requestedZoom.coerceIn(minZoom, maxZoom)
        val docFocusX = (oldScrollX + prevFocusX) / safeOldZoom
        val docFocusY = (oldScrollY + prevFocusY) / safeOldZoom
        val rawScrollX = docFocusX * clampedZoom - curFocusX
        val rawScrollY = docFocusY * clampedZoom - curFocusY
        val bounds = computeScrollBounds(
            docWidth, docHeight, viewportWidth, viewportHeight, clampedZoom, centerVertically
        )
        return ZoomScrollState(
            zoom = clampedZoom,
            scrollX = bounds.clampX(rawScrollX),
            scrollY = bounds.clampY(rawScrollY)
        )
    }

    /**
     * Exact Google Drive / androidx.pdf double-tap target formula:
     * - Near fit-to-width (0.75x..1.25x): zoom in to 2.0x.
     * - Zoomed in (> 1.25x) OR zoomed out (< 0.75x): return cleanly to 1.0x fit-to-width.
     */
    fun calculateDoubleTapZoom(
        currentZoom: Float,
        minZoom: Float = MIN_ZOOM,
        maxZoom: Float = MAX_ZOOM
    ): Float {
        var target = FIT_ZOOM.coerceIn(minZoom, maxZoom)
        if (abs(currentZoom - target) <= DOUBLE_TAP_EPSILON) {
            target = DOUBLE_TAP_ZOOM.coerceIn(minZoom, maxZoom)
        }
        if (abs(currentZoom - target) <= DOUBLE_TAP_EPSILON) {
            target = FIT_ZOOM.coerceIn(minZoom, maxZoom)
        }
        return target
    }

    /**
     * Google Drive linear quick-scale factor (prevents tiny span ratios from exploding zoom during
     * 1-finger double-tap-and-drag gestures). A drag equal to screenLongSidePx changes zoom by 2x.
     */
    fun computeQuickScaleFactor(
        rawScaleFactor: Float,
        currentSpanPx: Float,
        previousSpanPx: Float,
        screenLongSidePx: Float
    ): Float {
        if (!rawScaleFactor.isFinite() || abs(rawScaleFactor - 1f) < 1e-6f) return 1f
        val safeLong = max(1f, screenLongSidePx)
        val deltaSpan = abs(currentSpanPx - previousSpanPx)
        val scaleDelta = (deltaSpan * (2f / safeLong)).coerceAtMost(0.5f)
        return if (rawScaleFactor > 1f) {
            1f + scaleDelta
        } else {
            (1f - scaleDelta).coerceAtLeast(0.5f)
        }
    }

    /**
     * Captures the exact normalized document reading position at viewport center.
     */
    fun captureAnchor(
        pageIndex: Int,
        pageRect: RectBounds,
        scrollX: Float,
        scrollY: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        zoom: Float
    ): ReadingAnchor {
        val safeZoom = max(0.01f, zoom)
        val centerDocX = (scrollX + viewportWidth * 0.5f) / safeZoom
        val centerDocY = (scrollY + viewportHeight * 0.5f) / safeZoom
        val relX = if (pageRect.width > 0.5f) {
            ((centerDocX - pageRect.left) / pageRect.width).coerceIn(-0.5f, 1.5f)
        } else 0.5f
        val relY = if (pageRect.height > 0.5f) {
            ((centerDocY - pageRect.top) / pageRect.height).coerceIn(-0.5f, 1.5f)
        } else 0f
        return ReadingAnchor(pageIndex, relX, relY, safeZoom)
    }

    /**
     * Restores exact reading scroll coordinates after layout rebuild (rotation, split-screen,
     * padding update) without jumping back to top of page.
     */
    fun restoreAnchor(
        anchor: ReadingAnchor,
        newPageRect: RectBounds,
        docWidth: Float,
        docHeight: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        minZoom: Float = MIN_ZOOM,
        maxZoom: Float = MAX_ZOOM,
        centerVertically: Boolean = true
    ): ZoomScrollState {
        val targetZoom = anchor.zoom.coerceIn(minZoom, maxZoom)
        val targetDocX = newPageRect.left + anchor.relX * newPageRect.width
        val targetDocY = newPageRect.top + anchor.relY * newPageRect.height
        val rawX = targetDocX * targetZoom - viewportWidth * 0.5f
        val rawY = targetDocY * targetZoom - viewportHeight * 0.5f
        val bounds = computeScrollBounds(
            docWidth, docHeight, viewportWidth, viewportHeight, targetZoom, centerVertically
        )
        return ZoomScrollState(
            zoom = targetZoom,
            scrollX = bounds.clampX(rawX),
            scrollY = bounds.clampY(rawY)
        )
    }

    /**
     * Resolves target spread in HORIZONTAL_PAGER without the cancel-swipe reversal bug:
     * flicking back against a partial drag cleanly returns to [dragStartSpread] instead of
     * overshooting to the previous page.
     */
    fun resolveHorizontalTargetSpread(
        dragStartSpread: Int,
        draggedPx: Float,
        velocityX: Float,
        viewportWidth: Float,
        spreadCount: Int,
        minFlickVelocityPx: Float,
        dragThresholdFraction: Float = 0.14f,
        cancelSlopPx: Float = 24f
    ): Int {
        if (spreadCount <= 1) return 0
        val lastIdx = spreadCount - 1
        val start = dragStartSpread.coerceIn(0, lastIdx)
        val dragThreshold = max(1f, viewportWidth) * dragThresholdFraction

        // Flick right (velocityX > 0) while already dragged toward NEXT page (draggedPx > slop):
        // user is cancelling the forward swipe -> return to start page!
        if (velocityX > minFlickVelocityPx && draggedPx > cancelSlopPx) {
            return start
        }
        // Flick left (velocityX < 0) while already dragged toward PREV page (draggedPx < -slop):
        // user is cancelling the backward swipe -> return to start page!
        if (velocityX < -minFlickVelocityPx && draggedPx < -cancelSlopPx) {
            return start
        }

        return when {
            velocityX < -minFlickVelocityPx -> (start + 1).coerceAtMost(lastIdx)
            velocityX > minFlickVelocityPx -> (start - 1).coerceAtLeast(0)
            draggedPx > dragThreshold -> (start + 1).coerceAtMost(lastIdx)
            draggedPx < -dragThreshold -> (start - 1).coerceAtLeast(0)
            else -> start
        }
    }

    /**
     * O(log N) binary search for visible page indices in vertically sorted layouts.
     * Note: in DOUBLE_PAGE mode, adjacent pairs share similar top/bottom bounds, so a ±1
     * neighbor check guarantees both pages of boundary rows are included.
     */
    fun findVisibleVerticalRange(
        pageTops: FloatArray,
        pageBottoms: FloatArray,
        docVisTop: Float,
        docVisBottom: Float,
        rowPairSlack: Int = 1
    ): IntRange {
        val n = pageTops.size
        if (n == 0) return IntRange.EMPTY

        // Find first index where pageBottoms[i] >= docVisTop
        var lo = 0
        var hi = n - 1
        var first = n
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (pageBottoms[mid] >= docVisTop) {
                first = mid
                hi = mid - 1
            } else {
                lo = mid + 1
            }
        }
        if (first >= n) return IntRange.EMPTY
        first = (first - rowPairSlack).coerceAtLeast(0)

        // Find last index where pageTops[i] <= docVisBottom
        lo = first
        hi = n - 1
        var last = first - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (pageTops[mid] <= docVisBottom) {
                last = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (last < first) return IntRange.EMPTY
        last = (last + rowPairSlack).coerceAtMost(n - 1)
        return first..last
    }

    /**
     * O(log N) lookup of the page closest to [centerDocY] in vertical mode.
     */
    fun findNearestVerticalPage(
        pageTops: FloatArray,
        pageBottoms: FloatArray,
        centerDocY: Float
    ): Int {
        val n = pageTops.size
        if (n <= 1) return 0
        var lo = 0
        var hi = n - 1
        var candidate = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (pageTops[mid] <= centerDocY) {
                candidate = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        // Check candidate and immediate neighbors for exact vertical distance.
        val start = (candidate - 2).coerceAtLeast(0)
        val end = (candidate + 2).coerceAtMost(n - 1)
        var bestIdx = candidate
        var bestDist = Float.MAX_VALUE
        for (i in start..end) {
            val dist = when {
                centerDocY in pageTops[i]..pageBottoms[i] -> 0f
                centerDocY < pageTops[i] -> pageTops[i] - centerDocY
                else -> centerDocY - pageBottoms[i]
            }
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = i
            }
        }
        return bestIdx
    }

    /**
     * Computes only the intersecting 800x800 px tile cells for a scaled page, sorted from
     * viewport center outward so the exact area under the user's eyes sharpens first.
     */
    fun computeVisibleTiles(
        pageWidthPx: Int,
        pageHeightPx: Int,
        visLeftPx: Float,
        visTopPx: Float,
        visRightPx: Float,
        visBottomPx: Float,
        tileSizePx: Int = TILE_SIZE_PX,
        overscanPx: Float = 0f,
        maxTiles: Int = 16
    ): List<TileCell> {
        if (pageWidthPx <= 0 || pageHeightPx <= 0 || tileSizePx <= 0) return emptyList()
        val l = (visLeftPx - overscanPx).coerceIn(0f, pageWidthPx.toFloat())
        val t = (visTopPx - overscanPx).coerceIn(0f, pageHeightPx.toFloat())
        val r = (visRightPx + overscanPx).coerceIn(0f, pageWidthPx.toFloat())
        val b = (visBottomPx + overscanPx).coerceIn(0f, pageHeightPx.toFloat())
        if (r <= l || b <= t) return emptyList()

        val numCols = ((pageWidthPx.toLong() + tileSizePx - 1L) / tileSizePx).toInt().coerceAtLeast(1)
        val numRows = ((pageHeightPx.toLong() + tileSizePx - 1L) / tileSizePx).toInt().coerceAtLeast(1)
        val colStart = floor(l / tileSizePx).toInt().coerceIn(0, numCols - 1)
        val colEnd = (ceil(r / tileSizePx).toInt() - 1).coerceIn(colStart, numCols - 1)
        val rowStart = floor(t / tileSizePx).toInt().coerceIn(0, numRows - 1)
        val rowEnd = (ceil(b / tileSizePx).toInt() - 1).coerceIn(rowStart, numRows - 1)

        val centerX = (visLeftPx + visRightPx) * 0.5f
        val centerY = (visTopPx + visBottomPx) * 0.5f

        val cells = ArrayList<TileCell>((rowEnd - rowStart + 1) * (colEnd - colStart + 1))
        for (row in rowStart..rowEnd) {
            val topPx = row * tileSizePx
            val hPx = min(tileSizePx, pageHeightPx - topPx)
            if (hPx <= 0) continue
            for (col in colStart..colEnd) {
                val leftPx = col * tileSizePx
                val wPx = min(tileSizePx, pageWidthPx - leftPx)
                if (wPx <= 0) continue
                val key = (row.toLong() shl 32) or (col.toLong() and 0xFFFFFFFFL)
                cells += TileCell(row, col, key, leftPx, topPx, wPx, hPx)
            }
        }

        cells.sortBy { c ->
            val dx = (c.leftPx + c.widthPx * 0.5f) - centerX
            val dy = (c.topPx + c.heightPx * 0.5f) - centerY
            dx * dx + dy * dy
        }
        return if (cells.size > maxTiles) cells.subList(0, maxTiles) else cells
    }

    /**
     * Overflow-safe 64-bit progress computation for multi-GB (> 2 GB) files.
     */
    fun computeStreamingPermille(bytesRead: Long, totalBytes: Long): Int {
        if (totalBytes <= 0L) return -1
        val clamped = bytesRead.coerceIn(0L, totalBytes)
        return ((clamped.toDouble() / totalBytes.toDouble()) * 1000.0).roundToInt().coerceIn(0, 1000)
    }

    /**
     * Google Drive vertical scroll straightener (`androidx.pdf.view.PdfView` exact parameters):
     * suppresses accidental slight horizontal thumb drift when scrolling vertically while zoomed,
     * and smoothly unlocks full 2D panning once the user drags diagonally beyond 30 dp.
     */
    class VerticalScrollStraightener(density: Float) {
        private val maxScrollWindow = max(1f, density * MAX_SCROLL_WINDOW_DP)
        private val minScrollToSwitch = max(1f, density * MIN_SCROLL_TO_SWITCH_DP)
        private val queue = ArrayDeque<Pair<Float, Float>>()
        private var totalX = 0f
        private var totalY = 0f
        private var hasCommittedVertical = false
        var isStraightening: Boolean = true
            private set

        fun reset() {
            queue.clear()
            totalX = 0f
            totalY = 0f
            hasCommittedVertical = false
            isStraightening = true
        }

        fun filterScroll(distanceX: Float, distanceY: Float): Pair<Float, Float> {
            if (!isStraightening) return distanceX to distanceY
            queue.addLast(distanceX to distanceY)
            totalX += distanceX
            totalY += distanceY

            while ((abs(totalX) + abs(totalY)) > maxScrollWindow && queue.size > 1) {
                val oldest = queue.removeFirst()
                totalX -= oldest.first
                totalY -= oldest.second
            }

            val totalLen = abs(totalX) + abs(totalY)
            val absX = abs(totalX)
            val absY = abs(totalY)
            val isMostlyVertical = absX <= 0.001f || (absY / absX) >= SCROLL_CORRECTION_RATIO

            // If user starts dragging horizontally right away (before committing to a vertical scroll),
            // unlock full 2D panning immediately with zero dead lag.
            if (!hasCommittedVertical) {
                if (!isMostlyVertical) {
                    isStraightening = false
                    return distanceX to distanceY
                }
                if (absY >= minScrollToSwitch * 0.25f) {
                    hasCommittedVertical = true
                }
            } else if (totalLen > minScrollToSwitch && !isMostlyVertical) {
                isStraightening = false
                return distanceX to distanceY
            }
            return 0f to distanceY
        }

        fun filterFlingVelocityX(velocityX: Float, velocityY: Float): Float {
            val absVx = abs(velocityX)
            if (absVx < 0.001f) return 0f
            return if (abs(velocityY) / absVx > SCROLL_CORRECTION_RATIO) 0f else velocityX
        }
    }

    /**
     * Returns true when an initial touch-down lies inside the system navigation/status edge zone
     * while immersive fullscreen has hidden system bars, so the canvas declines the gesture and
     * Android cleanly reveals the system navigation / Home bar without scrolling the PDF.
     * Guards are capped at 25% of the view dimension so compact split-screen/freeform panes
     * always keep at least the central 50% interactive.
     */
    fun isInSystemBarEdgeGuard(
        x: Float,
        y: Float,
        viewWidth: Int,
        viewHeight: Int,
        topGuardPx: Float,
        bottomGuardPx: Float,
        leftGuardPx: Float = 0f,
        rightGuardPx: Float = 0f,
        systemBarsHidden: Boolean
    ): Boolean {
        if (!systemBarsHidden || viewWidth <= 0 || viewHeight <= 0) return false
        val w = viewWidth.toFloat()
        val h = viewHeight.toFloat()
        val effBottom = min(bottomGuardPx, h * 0.25f)
        val effTop = min(topGuardPx, h * 0.25f)
        val effLeft = min(leftGuardPx, w * 0.25f)
        val effRight = min(rightGuardPx, w * 0.25f)
        if (effBottom > 0f && y >= h - effBottom) return true
        if (effTop > 0f && y <= effTop) return true
        if (effLeft > 0f && x <= effLeft) return true
        if (effRight > 0f && x >= w - effRight) return true
        return false
    }
}
