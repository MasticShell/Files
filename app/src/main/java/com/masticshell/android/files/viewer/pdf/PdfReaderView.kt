/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.RectF
import android.net.Uri
import android.util.AttributeSet
import android.util.TypedValue
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.EdgeEffect
import android.widget.OverScroller
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.masticshell.android.files.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Custom Google Drive style high-performance PDF reader Canvas view supporting:
 * - 3 display modes: VERTICAL_CONTINUOUS, HORIZONTAL_PAGER, DOUBLE_PAGE (always 2 pages even portrait + optional cover page)
 * - 4 rotations: 0°, 90°, 180°, 270°
 * - Continuous pinch-to-zoom 1x..6x + animated double-tap 1x <-> 2x centered on tap point
 * - Progressive two-tier rendering (base page bitmap + viewport-clipped HD tile when zoomed > 1.15x)
 * - Search match highlights, native text selection with draggable handles (API 35+ / PreV)
 * - Clickable external links (with host callback) and internal goto-page links
 * - 6dp rounded corners, soft shadow, 8dp gap, always crisp #FFFFFF page background
 */
class PdfReaderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface Listener {
        fun onPageChanged(pageIndex: Int, pageCount: Int, scrollFraction: Float, fromUserScroll: Boolean)
        fun onSingleTap()
        fun onScrollDirectionChanged(scrollingDown: Boolean)
        fun onExternalLinkClicked(uri: Uri)
        fun onTextSelectionChanged(selection: PdfTextSelectionResult?)
    }

    var listener: Listener? = null
    var hapticEnabled: Boolean = true

    private val density = resources.displayMetrics.density
    private val pageCornerRadius = 6f * density
    private val pageGapVertical = 8f * density
    private val pageMarginH = 10f * density
    private val slotGapHorizontal = 16f * density
    private val doublePageInnerGap = 4f * density
    private val handleRadiusPx = 10f * density
    private val minZoom = 1f
    private val maxZoom = 6f
    private val doubleTapZoom = 2f

    private var topPaddingDoc = 80f * density
    private var bottomPaddingDoc = 28f * density

    private var engine: PdfDocumentEngine? = null
    private var scope: CoroutineScope? = null

    var displayMode: PdfDisplayMode = PdfDisplayMode.VERTICAL_CONTINUOUS
        private set
    private val isVerticalScrollMode: Boolean
        get() = displayMode == PdfDisplayMode.VERTICAL_CONTINUOUS ||
            displayMode == PdfDisplayMode.DOUBLE_PAGE
    var coverPage: Boolean = false
        private set
    var rotationDeg: Int = 0
        private set

    private var pageDocRects: Array<RectF> = emptyArray()
    private var spreads: List<List<Int>> = emptyList()
    private var docWidth = 0f
    private var docHeight = 0f

    private var zoom = 1f
    private var scrollXf = 0f
    private var scrollYf = 0f
    private var currentPageIndex = 0
    private var pendingInitialPage: Int? = null
    private var userInteracting = false
    private var scrollAccumDy = 0f
    private var dragStartSpread = 0
    private var dragStartScrollX = 0f
    private var didHorizontalFling = false
    private var pendingSnapTargetSpread: Int? = null
    private val pagerInterpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)

    private val scroller = OverScroller(context)
    private val edgeTop = EdgeEffect(context)
    private val edgeBottom = EdgeEffect(context)
    private val edgeLeft = EdgeEffect(context)
    private val edgeRight = EdgeEffect(context)
    private var zoomAnimator: ValueAnimator? = null
    private var snapAnimator: ValueAnimator? = null

    private data class PinnedPage(val requestedWidthPx: Int, val bitmap: Bitmap)

    // Rendering scheduler & visible-page pinning (prevents LRU thrashing / white flashes)
    private var renderLoopJob: Job? = null
    private val pinnedPages = mutableMapOf<Int, PinnedPage>()
    private val failedPageRetries = mutableMapOf<Int, Int>()
    private var renderRetryScheduled = false
    private var tileJob: Job? = null
    private val activeTiles = mutableMapOf<Int, RenderedTile>()

    private data class RenderedTile(
        val pageIndex: Int,
        val pdfCropRect: RectF,
        val bitmap: Bitmap
    )

    // Search & selection overlays
    private var searchMatchesByPage: Map<Int, List<PdfSearchMatch>> = emptyMap()
    private var activeMatch: PdfSearchMatch? = null
    private var textSelection: PdfTextSelectionResult? = null
    private var draggingHandle: DragHandle = DragHandle.NONE
    private var selectionJob: Job? = null

    private enum class DragHandle { NONE, START, STOP }

    // Reusable drawing objects
    private val pageBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x1D000000
        style = Paint.Style.FILL
    }
    private val shadowOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x0D000000
        style = Paint.Style.FILL
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val matchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.pdf_search_match_highlight)
    }
    private val activeMatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.pdf_search_match_active)
    }
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        val primary = resolveAttrColor(androidx.appcompat.R.attr.colorPrimary, 0xFF0B57D0.toInt())
        color = (primary and 0x00FFFFFF) or 0x55000000
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = resolveAttrColor(androidx.appcompat.R.attr.colorPrimary, 0xFF0B57D0.toInt())
    }
    private val clipPath = Path()
    private val tmpScreenRect = RectF()
    private val tmpShadowRect = RectF()
    private val tmpMatrix = Matrix()
    private val tmpBmpMatrix = Matrix()
    private val tmpInvMatrix = Matrix()
    private val tmpPts = FloatArray(2)
    private val tmpMappedRect = RectF()

    private var isScaling = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                isScaling = true
                scroller.forceFinished(true)
                zoomAnimator?.cancel()
                snapAnimator?.cancel()
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                if (factor.isNaN() || factor <= 0f) return false
                val newZoom = (zoom * factor).coerceIn(minZoom, maxZoom)
                setZoomAnchored(newZoom, detector.focusX, detector.focusY)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                isScaling = false
                scheduleTileRender()
                if (zoom <= 1.02f && !isVerticalScrollMode) {
                    snapToNearestSpread()
                }
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                scroller.forceFinished(true)
                val runningTarget = if (snapAnimator?.isRunning == true) pendingSnapTargetSpread else null
                snapAnimator?.cancel()
                pendingSnapTargetSpread = null
                dragStartSpread = runningTarget ?: nearestSpreadIndex()
                dragStartScrollX = scrollXf
                didHorizontalFling = false
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                if (isScaling) return false
                userInteracting = true
                val prevX = scrollXf
                val prevY = scrollYf
                scrollXf += distanceX
                scrollYf += distanceY
                clampScroll()
                val consumedX = scrollXf - prevX
                val consumedY = scrollYf - prevY

                // Edge overscroll visual cue
                val maxY = maxScrollY()
                if (distanceY < 0f && prevY <= 0f && maxY > 0f && width > 0) {
                    edgeTop.onPull(-distanceY / height, e2.x / width)
                } else if (distanceY > 0f && prevY >= maxY && maxY > 0f && width > 0) {
                    edgeBottom.onPull(distanceY / height, 1f - e2.x / width)
                }
                val maxX = maxScrollX()
                if (distanceX < 0f && prevX <= 0f && maxX > 0f && height > 0) {
                    edgeLeft.onPull(-distanceX / width, 1f - e2.y / height)
                } else if (distanceX > 0f && prevX >= maxX && maxX > 0f && height > 0) {
                    edgeRight.onPull(distanceX / width, e2.y / height)
                }

                // Hide/show top floating pill bar when scrolling down/up vertically
                if (isVerticalScrollMode && abs(consumedY) > 0.5f) {
                    scrollAccumDy += consumedY
                    val threshold = 18f * density
                    if (scrollAccumDy > threshold && scrollYf > topPaddingDoc * 0.5f) {
                        scrollAccumDy = 0f
                        listener?.onScrollDirectionChanged(scrollingDown = true)
                    } else if (scrollAccumDy < -threshold) {
                        scrollAccumDy = 0f
                        listener?.onScrollDirectionChanged(scrollingDown = false)
                    }
                }

                updateCurrentPage(fromUserScroll = true)
                requestVisiblePages()
                scheduleTileRender()
                postInvalidateOnAnimation()
                return abs(consumedX) > 0f || abs(consumedY) > 0f || true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (isScaling) return false
                if (!isVerticalScrollMode && zoom <= 1.02f) {
                    // Responsive Google Drive / ViewPager-style flick: a small swipe or light flick turns 1 page cleanly.
                    val minFlickVelocity = 90f * density
                    val dragged = scrollXf - dragStartScrollX
                    val dragThreshold = width * 0.14f
                    val target = when {
                        velocityX < -minFlickVelocity -> (dragStartSpread + 1).coerceAtMost(spreads.lastIndex)
                        velocityX > minFlickVelocity -> (dragStartSpread - 1).coerceAtLeast(0)
                        dragged > dragThreshold -> (dragStartSpread + 1).coerceAtMost(spreads.lastIndex)
                        dragged < -dragThreshold -> (dragStartSpread - 1).coerceAtLeast(0)
                        else -> dragStartSpread.coerceIn(0, spreads.lastIndex)
                    }
                    didHorizontalFling = true
                    animateToSpread(target, triggerHaptic = target != dragStartSpread)
                    return true
                }
                scroller.fling(
                    scrollXf.roundToInt(),
                    scrollYf.roundToInt(),
                    (-velocityX).roundToInt(),
                    (-velocityY).roundToInt(),
                    0,
                    maxScrollX().roundToInt(),
                    0,
                    maxScrollY().roundToInt()
                )
                postInvalidateOnAnimation()
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (handleLinkTap(e.x, e.y)) return true
                if (textSelection != null) {
                    clearTextSelection()
                    return true
                }
                listener?.onSingleTap()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val targetZoom = if (zoom > 1.15f) minZoom else doubleTapZoom
                animateZoomTo(targetZoom, e.x, e.y)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (isScaling) return
                val eng = engine ?: return
                if (!eng.supportsSelection) return
                val hit = hitTestPagePdfPoint(e.x, e.y) ?: return
                val (pageIdx, pt) = hit
                if (hapticEnabled) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                startTextSelection(pageIdx, pt, pt)
            }
        }
    )

    fun setDocumentPadding(topPx: Int, bottomPx: Int) {
        val newTop = max(topPx.toFloat(), 12f * density)
        val newBottom = max(bottomPx.toFloat(), 16f * density)
        if (abs(newTop - topPaddingDoc) < 0.5f && abs(newBottom - bottomPaddingDoc) < 0.5f) {
            return
        }
        topPaddingDoc = newTop
        bottomPaddingDoc = newBottom
        if (engine != null && width > 0 && height > 0) {
            val keepPage = currentPageIndex
            rebuildLayout()
            jumpToPage(keepPage, notifyUserScroll = false)
        }
    }

    fun bind(
        engine: PdfDocumentEngine,
        scope: CoroutineScope,
        mode: PdfDisplayMode,
        coverPage: Boolean,
        initialPage: Int
    ) {
        cancelAllJobs()
        clearActiveTile()
        pinnedPages.clear()
        failedPageRetries.clear()
        renderRetryScheduled = false
        this.engine = engine
        this.scope = scope
        this.displayMode = mode
        this.coverPage = coverPage
        this.rotationDeg = 0
        this.zoom = 1f
        this.scrollXf = 0f
        this.scrollYf = 0f
        this.currentPageIndex = initialPage.coerceIn(0, engine.pageCount - 1)
        this.pendingInitialPage = this.currentPageIndex
        this.searchMatchesByPage = emptyMap()
        this.activeMatch = null
        this.textSelection = null

        if (width > 0 && height > 0) {
            rebuildLayout()
            val target = pendingInitialPage ?: 0
            pendingInitialPage = null
            jumpToPage(target, notifyUserScroll = false)
        }
        invalidate()
    }

    fun setDisplayMode(mode: PdfDisplayMode, coverPage: Boolean) {
        if (this.displayMode == mode && this.coverPage == coverPage) return
        val keepPage = currentPageIndex
        this.displayMode = mode
        this.coverPage = coverPage
        this.zoom = 1f
        clearActiveTile()
        clearTextSelection()
        if (engine != null && width > 0 && height > 0) {
            rebuildLayout()
            jumpToPage(keepPage, notifyUserScroll = false)
        }
        invalidate()
    }

    fun rotateClockwise90(): Int {
        val keepPage = currentPageIndex
        rotationDeg = (rotationDeg + 90) % 360
        zoom = 1f
        clearActiveTile()
        clearTextSelection()
        if (engine != null && width > 0 && height > 0) {
            rebuildLayout()
            jumpToPage(keepPage, notifyUserScroll = false)
        }
        invalidate()
        return rotationDeg
    }

    fun getCurrentPageIndex(): Int = currentPageIndex

    fun jumpToPage(pageIndex: Int, notifyUserScroll: Boolean = false) {
        val eng = engine ?: return
        if (pageDocRects.isEmpty() || width == 0 || height == 0) {
            pendingInitialPage = pageIndex.coerceIn(0, eng.pageCount - 1)
            return
        }
        scroller.forceFinished(true)
        snapAnimator?.cancel()
        val idx = pageIndex.coerceIn(0, eng.pageCount - 1)
        when (displayMode) {
            PdfDisplayMode.VERTICAL_CONTINUOUS, PdfDisplayMode.DOUBLE_PAGE -> {
                val sIdx = spreadIndexForPage(idx)
                val pair = spreads.getOrNull(sIdx).orEmpty()
                val rowTop = pair.minOfOrNull { pageDocRects[it].top } ?: pageDocRects[idx].top
                scrollYf = if (sIdx == 0) 0f else (rowTop - pageGapVertical * 2f) * zoom
                scrollXf = if (zoom <= 1.02f) {
                    0f
                } else {
                    (pageDocRects[idx].centerX() * zoom - width / 2f)
                }
            }
            PdfDisplayMode.HORIZONTAL_PAGER -> {
                val sIdx = spreadIndexForPage(idx)
                val slotStep = width + slotGapHorizontal
                scrollXf = sIdx * slotStep * zoom
                scrollYf = 0f
            }
        }
        clampScroll()
        currentPageIndex = idx
        listener?.onPageChanged(idx, eng.pageCount, computeScrollFraction(), notifyUserScroll)
        requestVisiblePages()
        scheduleTileRender()
        invalidate()
    }

    fun scrubToFraction(fraction: Float) {
        val eng = engine ?: return
        if (pageDocRects.isEmpty()) return
        scroller.forceFinished(true)
        snapAnimator?.cancel()
        val f = fraction.coerceIn(0f, 1f)
        if (isVerticalScrollMode) {
            scrollYf = f * maxScrollY()
        } else {
            val sIdx = (f * max(0, spreads.lastIndex)).roundToInt().coerceIn(0, spreads.lastIndex)
            scrollXf = sIdx * (width + slotGapHorizontal) * zoom
        }
        clampScroll()
        updateCurrentPage(fromUserScroll = true)
        requestVisiblePages()
        scheduleTileRender()
        invalidate()
    }

    fun setSearchResults(matches: List<PdfSearchMatch>, active: PdfSearchMatch?) {
        searchMatchesByPage = matches.groupBy { it.pageIndex }
        activeMatch = active
        if (active != null) {
            scrollToMatch(active)
        }
        invalidate()
    }

    fun selectAllOnCurrentPage() {
        val eng = engine ?: return
        val sc = scope ?: return
        if (!eng.supportsSelection) return
        val pageIdx = currentPageIndex
        selectionJob?.cancel()
        selectionJob = sc.launch {
            val sel = eng.selectAllOnPage(pageIdx)
            textSelection = sel
            listener?.onTextSelectionChanged(sel)
            invalidate()
        }
    }

    fun clearTextSelection() {
        selectionJob?.cancel()
        if (textSelection != null) {
            textSelection = null
            listener?.onTextSelectionChanged(null)
            invalidate()
        }
    }

    fun release() {
        cancelAllJobs()
        clearActiveTile()
        pinnedPages.clear()
        failedPageRetries.clear()
        renderRetryScheduled = false
        engine = null
        scope = null
    }

    private fun cancelAllJobs() {
        renderLoopJob?.cancel()
        renderLoopJob = null
        tileJob?.cancel()
        tileJob = null
        selectionJob?.cancel()
        selectionJob = null
        zoomAnimator?.cancel()
        snapAnimator?.cancel()
    }

    private fun clearActiveTile() {
        activeTiles.clear()
    }

    private fun scrollToMatch(match: PdfSearchMatch) {
        if (match.pageIndex !in pageDocRects.indices || width == 0 || height == 0) return
        if (isVerticalScrollMode) {
            val firstBox = match.bounds.firstOrNull()
            if (firstBox != null) {
                buildPdfToDocMatrix(match.pageIndex, tmpMatrix)
                tmpMatrix.mapRect(tmpMappedRect, firstBox)
                scrollXf = tmpMappedRect.centerX() * zoom - width / 2f
                scrollYf = tmpMappedRect.centerY() * zoom - height / 2f
                clampScroll()
                updateCurrentPage(fromUserScroll = false)
                requestVisiblePages()
                scheduleTileRender()
                return
            }
        }
        jumpToPage(match.pageIndex, notifyUserScroll = false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0 || engine == null) return
        val keepPage = pendingInitialPage ?: currentPageIndex
        pendingInitialPage = null
        zoom = 1f
        clearActiveTile()
        rebuildLayout()
        jumpToPage(keepPage, notifyUserScroll = false)
    }

    private fun rebuildLayout() {
        val eng = engine ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return
        val count = eng.pageCount
        val rects = Array(count) { RectF() }
        val swapAxes = rotationDeg == 90 || rotationDeg == 270

        when (displayMode) {
            PdfDisplayMode.VERTICAL_CONTINUOUS -> {
                val availW = max(100f, vw - pageMarginH * 2f)
                var y = topPaddingDoc
                for (i in 0..<count) {
                    val sz = eng.getPageSizeSnapshot(i)
                    val effW = (if (swapAxes) sz.heightPt else sz.widthPt).toFloat()
                    val effH = (if (swapAxes) sz.widthPt else sz.heightPt).toFloat()
                    val h = availW * (effH / max(1f, effW))
                    rects[i].set(pageMarginH, y, pageMarginH + availW, y + h)
                    y += h + pageGapVertical
                }
                docWidth = vw
                docHeight = max(vh, y - pageGapVertical + bottomPaddingDoc)
                spreads = (0..<count).map { listOf(it) }
            }
            PdfDisplayMode.HORIZONTAL_PAGER -> {
                val availW = max(100f, vw - pageMarginH * 2f)
                val availH = max(100f, vh - topPaddingDoc - bottomPaddingDoc)
                val step = vw + slotGapHorizontal
                for (i in 0..<count) {
                    val sz = eng.getPageSizeSnapshot(i)
                    val effW = (if (swapAxes) sz.heightPt else sz.widthPt).toFloat()
                    val effH = (if (swapAxes) sz.widthPt else sz.heightPt).toFloat()
                    val scale = min(availW / max(1f, effW), availH / max(1f, effH))
                    val rw = effW * scale
                    val rh = effH * scale
                    val cx = i * step + vw / 2f
                    val cy = topPaddingDoc + availH / 2f
                    rects[i].set(cx - rw / 2f, cy - rh / 2f, cx + rw / 2f, cy + rh / 2f)
                }
                docWidth = max(vw, count * step - slotGapHorizontal)
                docHeight = vh
                spreads = (0..<count).map { listOf(it) }
            }
            PdfDisplayMode.DOUBLE_PAGE -> {
                val builtSpreads = mutableListOf<List<Int>>()
                var cursor = 0
                if (coverPage && count > 0) {
                    builtSpreads += listOf(0)
                    cursor = 1
                }
                while (cursor < count) {
                    if (cursor + 1 < count) {
                        builtSpreads += listOf(cursor, cursor + 1)
                        cursor += 2
                    } else {
                        builtSpreads += listOf(cursor)
                        cursor += 1
                    }
                }
                spreads = builtSpreads
                val availW = max(100f, vw - pageMarginH * 2f)
                val halfW = (availW - doublePageInnerGap) / 2f
                var y = topPaddingDoc

                for (pair in builtSpreads) {
                    if (pair.size == 1) {
                        val p = pair[0]
                        val sz = eng.getPageSizeSnapshot(p)
                        val effW = (if (swapAxes) sz.heightPt else sz.widthPt).toFloat()
                        val effH = (if (swapAxes) sz.widthPt else sz.heightPt).toFloat()
                        val rh = halfW * (effH / max(1f, effW))
                        val left = (vw - halfW) / 2f
                        rects[p].set(left, y, left + halfW, y + rh)
                        y += rh + pageGapVertical
                    } else {
                        val p0 = pair[0]
                        val p1 = pair[1]
                        val s0 = eng.getPageSizeSnapshot(p0)
                        val s1 = eng.getPageSizeSnapshot(p1)
                        val w0 = (if (swapAxes) s0.heightPt else s0.widthPt).toFloat()
                        val h0 = (if (swapAxes) s0.widthPt else s0.heightPt).toFloat()
                        val w1 = (if (swapAxes) s1.heightPt else s1.widthPt).toFloat()
                        val h1 = (if (swapAxes) s1.widthPt else s1.heightPt).toFloat()
                        val rh0 = halfW * (h0 / max(1f, w0))
                        val rh1 = halfW * (h1 / max(1f, w1))
                        val rowH = max(rh0, rh1)
                        val top0 = y + (rowH - rh0) / 2f
                        val top1 = y + (rowH - rh1) / 2f
                        val startX = pageMarginH
                        rects[p0].set(startX, top0, startX + halfW, top0 + rh0)
                        rects[p1].set(
                            startX + halfW + doublePageInnerGap,
                            top1,
                            startX + halfW * 2f + doublePageInnerGap,
                            top1 + rh1
                        )
                        y += rowH + pageGapVertical
                    }
                }
                docWidth = vw
                docHeight = max(vh, y - pageGapVertical + bottomPaddingDoc)
            }
        }
        pageDocRects = rects
    }

    private fun buildPdfToDocMatrix(pageIndex: Int, out: Matrix) {
        val eng = engine ?: return
        val sz = eng.getPageSizeSnapshot(pageIndex)
        val pw = max(1, sz.widthPt).toFloat()
        val ph = max(1, sz.heightPt).toFloat()
        val r = pageDocRects[pageIndex]
        out.reset()
        when (rotationDeg) {
            90 -> {
                out.postRotate(90f)
                out.postTranslate(ph, 0f)
                out.postScale(r.width() / ph, r.height() / pw)
            }
            180 -> {
                out.postRotate(180f)
                out.postTranslate(pw, ph)
                out.postScale(r.width() / pw, r.height() / ph)
            }
            270 -> {
                out.postRotate(270f)
                out.postTranslate(0f, pw)
                out.postScale(r.width() / ph, r.height() / pw)
            }
            else -> {
                out.postScale(r.width() / pw, r.height() / ph)
            }
        }
        out.postTranslate(r.left, r.top)
    }

    private fun buildPdfToScreenMatrix(pageIndex: Int, out: Matrix) {
        buildPdfToDocMatrix(pageIndex, out)
        out.postScale(zoom, zoom)
        out.postTranslate(-scrollXf, -scrollYf)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollXf = scroller.currX.toFloat()
            scrollYf = scroller.currY.toFloat()
            clampScroll()
            updateCurrentPage(fromUserScroll = true)
            requestVisiblePages()
            if (scroller.isFinished) {
                scheduleTileRender()
            }
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val eng = engine ?: return
        if (pageDocRects.isEmpty()) return

        val vw = width.toFloat()
        val vh = height.toFloat()
        val cornerPx = pageCornerRadius * min(zoom, 1.5f)
        val targetW = computeTargetPageWidth()
        var hasMissingVisiblePage = false

        for (i in pageDocRects.indices) {
            val dr = pageDocRects[i]
            val sl = dr.left * zoom - scrollXf
            val st = dr.top * zoom - scrollYf
            val sr = dr.right * zoom - scrollXf
            val sb = dr.bottom * zoom - scrollYf
            if (sr < -2f || sl > vw + 2f || sb < -2f || st > vh + 2f) continue

            tmpScreenRect.set(sl, st, sr, sb)

            // Soft 2-layer Material 3 drop shadow (hardware-accelerated, crisp)
            tmpShadowRect.set(sl - 1f * density, st + 1f * density, sr + 1f * density, sb + 4f * density)
            canvas.drawRoundRect(tmpShadowRect, cornerPx + density, cornerPx + density, shadowOuterPaint)
            tmpShadowRect.set(sl, st + 0.5f * density, sr, sb + 2f * density)
            canvas.drawRoundRect(tmpShadowRect, cornerPx, cornerPx, shadowPaint)

            // Clip rounded white page
            canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(tmpScreenRect, cornerPx, cornerPx, Path.Direction.CW)
            canvas.clipPath(clipPath)
            canvas.drawRect(tmpScreenRect, pageBgPaint)

            val fullCached = eng.getCachedPageBitmap(i, targetW)
            val baseBmp = when {
                fullCached != null -> {
                    pinnedPages[i] = PinnedPage(targetW, fullCached)
                    fullCached
                }
                else -> {
                    val pinnedEntry = pinnedPages[i]?.takeIf { !it.bitmap.isRecycled }
                    val pinned = pinnedEntry?.bitmap
                    val anyCached = eng.getAnyCachedPageBitmap(i)
                    val pinnedUpToDate = pinnedEntry != null && pinnedEntry.requestedWidthPx >= targetW - 64
                    if (!pinnedUpToDate && (failedPageRetries[i] ?: 0) < MAX_PAGE_RENDER_RETRIES) {
                        hasMissingVisiblePage = true
                    }
                    when {
                        anyCached != null && (pinned == null || anyCached.width >= pinned.width) -> anyCached
                        else -> pinned
                    }
                }
            }
            val sz = eng.getPageSizeSnapshot(i)
            val pw = max(1, sz.widthPt).toFloat()
            val ph = max(1, sz.heightPt).toFloat()
            buildPdfToScreenMatrix(i, tmpMatrix)

            if (baseBmp != null && !baseBmp.isRecycled) {
                tmpBmpMatrix.setScale(pw / baseBmp.width, ph / baseBmp.height)
                tmpBmpMatrix.postConcat(tmpMatrix)
                canvas.drawBitmap(baseBmp, tmpBmpMatrix, bitmapPaint)
            }

            // Sharp viewport-clipped HD tile when zoomed (supports multiple visible pages, e.g. double page)
            val tile = activeTiles[i]
            if (tile != null && !tile.bitmap.isRecycled && zoom > 1.05f) {
                val c = tile.pdfCropRect
                tmpBmpMatrix.setScale(c.width() / tile.bitmap.width, c.height() / tile.bitmap.height)
                tmpBmpMatrix.postTranslate(c.left, c.top)
                tmpBmpMatrix.postConcat(tmpMatrix)
                canvas.drawBitmap(tile.bitmap, tmpBmpMatrix, bitmapPaint)
            }

            // Search match highlights
            searchMatchesByPage[i]?.forEach { m ->
                val isCurrent = activeMatch?.pageIndex == m.pageIndex &&
                    activeMatch?.matchIndexInPage == m.matchIndexInPage
                val paint = if (isCurrent) activeMatchPaint else matchPaint
                for (box in m.bounds) {
                    tmpMatrix.mapRect(tmpMappedRect, box)
                    canvas.drawRoundRect(tmpMappedRect, 2f * density, 2f * density, paint)
                }
            }

            // Text selection highlights
            val sel = textSelection
            if (sel != null && sel.pageIndex == i) {
                for (box in sel.bounds) {
                    tmpMatrix.mapRect(tmpMappedRect, box)
                    canvas.drawRect(tmpMappedRect, selectionPaint)
                }
            }
            canvas.restore()

            // Selection drag handles drawn unclipped outside page edge if needed
            val selUnclipped = textSelection
            if (selUnclipped != null && selUnclipped.pageIndex == i) {
                drawSelectionHandle(canvas, i, selUnclipped.startPoint, isStart = true)
                drawSelectionHandle(canvas, i, selUnclipped.stopPoint, isStart = false)
            }
        }

        // Material 3 EdgeEffects
        var needsAnim = false
        if (!edgeTop.isFinished) {
            edgeTop.setSize(width, height)
            if (edgeTop.draw(canvas)) needsAnim = true
        }
        if (!edgeBottom.isFinished) {
            val save = canvas.save()
            canvas.translate(-width.toFloat(), height.toFloat())
            canvas.rotate(180f, width.toFloat(), 0f)
            edgeBottom.setSize(width, height)
            if (edgeBottom.draw(canvas)) needsAnim = true
            canvas.restoreToCount(save)
        }
        if (!edgeLeft.isFinished) {
            val save = canvas.save()
            canvas.rotate(270f)
            canvas.translate(-height.toFloat(), 0f)
            edgeLeft.setSize(height, width)
            if (edgeLeft.draw(canvas)) needsAnim = true
            canvas.restoreToCount(save)
        }
        if (!edgeRight.isFinished) {
            val save = canvas.save()
            canvas.rotate(90f)
            canvas.translate(0f, -width.toFloat())
            edgeRight.setSize(height, width)
            if (edgeRight.draw(canvas)) needsAnim = true
            canvas.restoreToCount(save)
        }
        if (hasMissingVisiblePage && renderLoopJob?.isActive != true && !renderRetryScheduled) {
            renderRetryScheduled = true
            post {
                renderRetryScheduled = false
                requestVisiblePages()
            }
        }
        if (needsAnim) postInvalidateOnAnimation()
    }

    private fun drawSelectionHandle(canvas: Canvas, pageIndex: Int, pt: Point?, isStart: Boolean) {
        if (pt == null) return
        buildPdfToScreenMatrix(pageIndex, tmpMatrix)
        tmpPts[0] = pt.x.toFloat()
        tmpPts[1] = pt.y.toFloat()
        tmpMatrix.mapPoints(tmpPts)
        val cx = tmpPts[0] + if (isStart) -handleRadiusPx * 0.5f else handleRadiusPx * 0.5f
        val cy = tmpPts[1] + handleRadiusPx * 1.1f
        canvas.drawCircle(cx, cy, handleRadiusPx, handlePaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Handle draggable text selection handles first
        val sel = textSelection
        if (sel != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val h = hitTestSelectionHandle(sel, event.x, event.y)
                    if (h != DragHandle.NONE) {
                        draggingHandle = h
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (draggingHandle != DragHandle.NONE) {
                        val pt = screenToPagePdfPoint(sel.pageIndex, event.x, event.y - handleRadiusPx * 1.1f)
                        val start = if (draggingHandle == DragHandle.START) pt else (sel.startPoint ?: pt)
                        val stop = if (draggingHandle == DragHandle.STOP) pt else (sel.stopPoint ?: pt)
                        startTextSelection(sel.pageIndex, start, stop)
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (draggingHandle != DragHandle.NONE) {
                        draggingHandle = DragHandle.NONE
                        parent?.requestDisallowInterceptTouchEvent(false)
                        return true
                    }
                }
            }
        }

        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            edgeTop.onRelease()
            edgeBottom.onRelease()
            edgeLeft.onRelease()
            edgeRight.onRelease()
            if (userInteracting && !didHorizontalFling && !isScaling && scroller.isFinished &&
                !isVerticalScrollMode && zoom <= 1.02f
            ) {
                val dragged = scrollXf - dragStartScrollX
                val threshold = width * 0.14f
                val target = when {
                    dragged > threshold -> (dragStartSpread + 1).coerceAtMost(spreads.lastIndex)
                    dragged < -threshold -> (dragStartSpread - 1).coerceAtLeast(0)
                    else -> dragStartSpread.coerceIn(0, spreads.lastIndex)
                }
                animateToSpread(target, triggerHaptic = target != dragStartSpread)
            }
            userInteracting = false
            didHorizontalFling = false
        }
        return true
    }

    private fun hitTestSelectionHandle(sel: PdfTextSelectionResult, sx: Float, sy: Float): DragHandle {
        val hitDist = 26f * density
        buildPdfToScreenMatrix(sel.pageIndex, tmpMatrix)
        sel.startPoint?.let {
            tmpPts[0] = it.x.toFloat(); tmpPts[1] = it.y.toFloat()
            tmpMatrix.mapPoints(tmpPts)
            val cx = tmpPts[0] - handleRadiusPx * 0.5f
            val cy = tmpPts[1] + handleRadiusPx * 1.1f
            if (hypot(sx - cx, sy - cy) <= hitDist) return DragHandle.START
        }
        sel.stopPoint?.let {
            tmpPts[0] = it.x.toFloat(); tmpPts[1] = it.y.toFloat()
            tmpMatrix.mapPoints(tmpPts)
            val cx = tmpPts[0] + handleRadiusPx * 0.5f
            val cy = tmpPts[1] + handleRadiusPx * 1.1f
            if (hypot(sx - cx, sy - cy) <= hitDist) return DragHandle.STOP
        }
        return DragHandle.NONE
    }

    private fun handleLinkTap(sx: Float, sy: Float): Boolean {
        val eng = engine ?: return false
        if (!eng.supportsLinks) return false
        val hit = hitTestPagePdfPoint(sx, sy) ?: return false
        val (pageIdx, pt) = hit
        val links = eng.getCachedLinks(pageIdx) ?: return false
        val fx = pt.x.toFloat()
        val fy = pt.y.toFloat()
        val slop = 6f
        for (goto in links.gotoLinks) {
            if (goto.bounds.any { fx >= it.left - slop && fx <= it.right + slop && fy >= it.top - slop && fy <= it.bottom + slop }) {
                if (hapticEnabled) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                jumpToPage(goto.targetPage, notifyUserScroll = true)
                return true
            }
        }
        for (ext in links.externalLinks) {
            if (ext.bounds.any { fx >= it.left - slop && fx <= it.right + slop && fy >= it.top - slop && fy <= it.bottom + slop }) {
                if (hapticEnabled) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                listener?.onExternalLinkClicked(ext.uri)
                return true
            }
        }
        return false
    }

    private fun hitTestPagePdfPoint(sx: Float, sy: Float): Pair<Int, Point>? {
        val dx = (sx + scrollXf) / zoom
        val dy = (sy + scrollYf) / zoom
        for (i in pageDocRects.indices) {
            if (pageDocRects[i].contains(dx, dy)) {
                return i to screenToPagePdfPoint(i, sx, sy)
            }
        }
        return null
    }

    private fun screenToPagePdfPoint(pageIndex: Int, sx: Float, sy: Float): Point {
        val eng = engine ?: return Point(0, 0)
        val sz = eng.getPageSizeSnapshot(pageIndex)
        buildPdfToScreenMatrix(pageIndex, tmpMatrix)
        tmpMatrix.invert(tmpInvMatrix)
        tmpPts[0] = sx
        tmpPts[1] = sy
        tmpInvMatrix.mapPoints(tmpPts)
        return Point(
            tmpPts[0].roundToInt().coerceIn(0, max(1, sz.widthPt)),
            tmpPts[1].roundToInt().coerceIn(0, max(1, sz.heightPt))
        )
    }

    private fun startTextSelection(pageIndex: Int, startPt: Point, stopPt: Point) {
        val eng = engine ?: return
        val sc = scope ?: return
        selectionJob?.cancel()
        selectionJob = sc.launch {
            val result = eng.selectText(pageIndex, startPt, stopPt)
            if (result != null) {
                textSelection = result
                listener?.onTextSelectionChanged(result)
                invalidate()
            }
        }
    }

    private fun setZoomAnchored(newZoom: Float, focusX: Float, focusY: Float) {
        val docFocusX = (scrollXf + focusX) / zoom
        val docFocusY = (scrollYf + focusY) / zoom
        zoom = newZoom
        scrollXf = docFocusX * zoom - focusX
        scrollYf = docFocusY * zoom - focusY
        clampScroll()
        if (zoom <= 1.05f) clearActiveTile()
        updateCurrentPage(fromUserScroll = false)
        requestVisiblePages()
        invalidate()
    }

    private fun animateZoomTo(targetZoom: Float, focusX: Float, focusY: Float) {
        zoomAnimator?.cancel()
        val startZoom = zoom
        val startScrollX = scrollXf
        val startScrollY = scrollYf
        val docFocusX = (startScrollX + focusX) / startZoom
        val docFocusY = (startScrollY + focusY) / startZoom
        val endScrollX = docFocusX * targetZoom - focusX
        val endScrollY = docFocusY * targetZoom - focusY

        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                zoom = startZoom + (targetZoom - startZoom) * t
                scrollXf = startScrollX + (endScrollX - startScrollX) * t
                scrollYf = startScrollY + (endScrollY - startScrollY) * t
                clampScroll()
                invalidate()
                if (t >= 1f) {
                    if (zoom <= 1.05f) {
                        clearActiveTile()
                        if (!isVerticalScrollMode) {
                            snapToNearestSpread()
                        }
                    } else {
                        scheduleTileRender()
                    }
                    requestVisiblePages()
                }
            }
            start()
        }
    }

    private fun spreadIndexForPage(pageIndex: Int): Int {
        for (i in spreads.indices) {
            if (pageIndex in spreads[i]) return i
        }
        return 0
    }

    private fun nearestSpreadIndex(): Int {
        if (spreads.isEmpty() || width == 0) return 0
        val step = (width + slotGapHorizontal) * zoom
        return (scrollXf / max(1f, step)).roundToInt().coerceIn(0, spreads.lastIndex)
    }

    private fun snapToNearestSpread() {
        animateToSpread(nearestSpreadIndex(), triggerHaptic = false)
    }

    private fun animateToSpread(spreadIndex: Int, triggerHaptic: Boolean = false) {
        if (spreads.isEmpty() || width == 0) return
        val clampedIdx = spreadIndex.coerceIn(0, spreads.lastIndex)
        snapAnimator?.cancel()
        pendingSnapTargetSpread = clampedIdx
        if (triggerHaptic && hapticEnabled) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        val targetX = clampedIdx * (width + slotGapHorizontal) * zoom
        val startX = scrollXf
        val distRatio = abs(targetX - startX) / max(1f, width.toFloat())
        val durMs = (distRatio * 230f).roundToInt().coerceIn(130, 240).toLong()
        snapAnimator = ValueAnimator.ofFloat(startX, targetX).apply {
            duration = durMs
            interpolator = pagerInterpolator
            addUpdateListener {
                scrollXf = it.animatedValue as Float
                clampScroll()
                updateCurrentPage(fromUserScroll = true)
                requestVisiblePages()
                invalidate()
                if (it.animatedFraction >= 1f) {
                    pendingSnapTargetSpread = null
                }
            }
            start()
        }
    }

    private fun maxScrollX(): Float = max(0f, docWidth * zoom - width)

    private fun maxScrollY(): Float = max(0f, docHeight * zoom - height)

    private fun clampScroll() {
        scrollXf = scrollXf.coerceIn(0f, maxScrollX())
        scrollYf = scrollYf.coerceIn(0f, maxScrollY())
    }

    private fun computeScrollFraction(): Float {
        if (isVerticalScrollMode) {
            val maxY = maxScrollY()
            return if (maxY <= 0f) 0f else (scrollYf / maxY).coerceIn(0f, 1f)
        }
        val denom = max(1, spreads.lastIndex)
        return (spreadIndexForPage(currentPageIndex).toFloat() / denom).coerceIn(0f, 1f)
    }

    private fun updateCurrentPage(fromUserScroll: Boolean) {
        val eng = engine ?: return
        if (pageDocRects.isEmpty() || width == 0 || height == 0) return
        val centerDocX = (scrollXf + width / 2f) / zoom
        val centerDocY = (scrollYf + height / 2f) / zoom
        var bestIdx = currentPageIndex
        var bestDistY = Float.MAX_VALUE
        var bestDistX = Float.MAX_VALUE
        for (i in pageDocRects.indices) {
            val r = pageDocRects[i]
            if (isVerticalScrollMode) {
                val dy = when {
                    centerDocY in r.top..r.bottom -> 0f
                    centerDocY < r.top -> r.top - centerDocY
                    else -> centerDocY - r.bottom
                }
                val dx = when {
                    zoom <= 1.05f -> i.toFloat() // At 1x zoom, prefer left page of a double-page row
                    centerDocX in r.left..r.right -> 0f
                    centerDocX < r.left -> r.left - centerDocX
                    else -> centerDocX - r.right
                }
                if (dy < bestDistY || (dy == bestDistY && dx < bestDistX)) {
                    bestDistY = dy
                    bestDistX = dx
                    bestIdx = i
                }
            } else {
                val dx = abs(r.centerX() - centerDocX)
                if (dx < bestDistX) {
                    bestDistX = dx
                    bestIdx = i
                }
            }
        }
        currentPageIndex = bestIdx
        listener?.onPageChanged(bestIdx, eng.pageCount, computeScrollFraction(), fromUserScroll)
    }

    private fun computeTargetPageWidth(): Int {
        if (width <= 0) return 720
        val avail = max(320f, width - pageMarginH * 2f)
        return when (displayMode) {
            PdfDisplayMode.DOUBLE_PAGE -> max(448, min(896, (avail * 0.64f).roundToInt()))
            else -> max(480, min(1152, avail.roundToInt()))
        }
    }

    private fun collectVisiblePages(): List<Int> {
        if (pageDocRects.isEmpty() || width == 0 || height == 0) return emptyList()
        val vw = width.toFloat()
        val vh = height.toFloat()
        val result = ArrayList<Int>(4)
        for (i in pageDocRects.indices) {
            val dr = pageDocRects[i]
            val sl = dr.left * zoom - scrollXf
            val st = dr.top * zoom - scrollYf
            val sr = dr.right * zoom - scrollXf
            val sb = dr.bottom * zoom - scrollYf
            if (sr >= -2f && sl <= vw + 2f && sb >= -2f && st <= vh + 2f) {
                result += i
            }
        }
        return result
    }

    private fun prunePinnedPages(visible: List<Int>) {
        if (visible.isEmpty()) return
        val pad = if (displayMode == PdfDisplayMode.DOUBLE_PAGE) 2 else 1
        val minKeep = (visible.first() - pad).coerceAtLeast(0)
        val maxKeep = visible.last() + pad
        val it = pinnedPages.entries.iterator()
        while (it.hasNext()) {
            val (idx, entry) = it.next()
            if (idx !in minKeep..maxKeep || entry.bitmap.isRecycled) {
                it.remove()
            }
        }
    }

    private fun pickNextPageToRender(
        eng: PdfDocumentEngine,
        visible: List<Int>,
        targetW: Int
    ): Int? {
        if (visible.isEmpty()) return null
        val pad = if (displayMode == PdfDisplayMode.DOUBLE_PAGE) 2 else 1
        fun needsRender(idx: Int): Boolean {
            if (idx !in 0..<eng.pageCount) return false
            if ((failedPageRetries[idx] ?: 0) >= MAX_PAGE_RENDER_RETRIES) return false
            val cached = eng.getCachedPageBitmap(idx, targetW)
            if (cached != null) {
                if (idx in (visible.first() - pad)..(visible.last() + pad)) {
                    pinnedPages[idx] = PinnedPage(targetW, cached)
                }
                return false
            }
            val pinned = pinnedPages[idx]
            if (pinned != null && !pinned.bitmap.isRecycled && pinned.requestedWidthPx >= targetW - 64) {
                return false
            }
            return true
        }

        // Priority 1: strictly currently visible pages, closest to center first.
        visible.sortedBy { abs(it - currentPageIndex) }.firstOrNull(::needsRender)?.let { return it }

        // Priority 2: immediate neighbor row (1 page each side in single mode, 2 in double-page mode).
        val firstVis = visible.first()
        val lastVis = visible.last()
        val nearNeighbors = if (displayMode == PdfDisplayMode.DOUBLE_PAGE) {
            listOf(lastVis + 1, lastVis + 2, firstVis - 1, firstVis - 2)
        } else {
            listOf(lastVis + 1, firstVis - 1)
        }
        nearNeighbors.firstOrNull(::needsRender)?.let { return it }

        // Priority 3: second neighbor row only when LRU cache comfortably has headroom (never thrash).
        if (eng.hasPrefetchCacheHeadroom()) {
            val farNeighbors = if (displayMode == PdfDisplayMode.DOUBLE_PAGE) {
                listOf(lastVis + 3, lastVis + 4, firstVis - 3, firstVis - 4)
            } else {
                listOf(lastVis + 2, firstVis - 2)
            }
            farNeighbors.firstOrNull(::needsRender)?.let { return it }
        }
        return null
    }

    private fun requestVisiblePages() {
        val eng = engine ?: return
        val sc = scope ?: return
        if (pageDocRects.isEmpty() || width == 0 || height == 0) return

        prunePinnedPages(collectVisiblePages())
        if (renderLoopJob?.isActive == true) return

        renderLoopJob = sc.launch {
            while (engine === eng && width > 0 && height > 0 && pageDocRects.isNotEmpty()) {
                val visible = collectVisiblePages()
                prunePinnedPages(visible)
                val targetW = computeTargetPageWidth()
                val nextPage = pickNextPageToRender(eng, visible, targetW)

                if (nextPage != null) {
                    val oldSize = eng.getPageSizeSnapshot(nextPage)
                    val bmp = eng.renderBasePage(nextPage, targetW)
                    if (engine !== eng) break

                    if (bmp != null && !bmp.isRecycled) {
                        failedPageRetries.remove(nextPage)
                        val freshVisible = collectVisiblePages()
                        val pad = if (displayMode == PdfDisplayMode.DOUBLE_PAGE) 2 else 1
                        val minKeep = (freshVisible.firstOrNull() ?: currentPageIndex) - pad
                        val maxKeep = (freshVisible.lastOrNull() ?: currentPageIndex) + pad
                        if (nextPage in minKeep..maxKeep) {
                            pinnedPages[nextPage] = PinnedPage(targetW, bmp)
                        }

                        val newSize = eng.getPageSizeSnapshot(nextPage)
                        if (oldSize.widthPt != newSize.widthPt || oldSize.heightPt != newSize.heightPt) {
                            val anchorIdx = currentPageIndex.coerceIn(0, pageDocRects.lastIndex)
                            val anchorTopBefore = pageDocRects[anchorIdx].top
                            rebuildLayout()
                            if (isVerticalScrollMode &&
                                anchorIdx in pageDocRects.indices
                            ) {
                                scrollYf += (pageDocRects[anchorIdx].top - anchorTopBefore) * zoom
                            }
                            clampScroll()
                        }

                        if (nextPage in freshVisible) {
                            postInvalidateOnAnimation()
                        }
                    } else {
                        val attempts = (failedPageRetries[nextPage] ?: 0) + 1
                        failedPageRetries[nextPage] = attempts
                    }
                    continue
                }

                // Priority 4: load clickable links for visible pages ONLY after bitmaps are painted.
                if (eng.supportsLinks) {
                    val nextLinkPage = visible.firstOrNull { eng.getCachedLinks(it) == null }
                    if (nextLinkPage != null) {
                        eng.loadLinks(nextLinkPage)
                        continue
                    }
                }
                break
            }
        }
    }

    companion object {
        private const val MAX_PAGE_RENDER_RETRIES = 2
    }

    private fun scheduleTileRender() {
        tileJob?.cancel()
        if (zoom <= 1.08f) {
            clearActiveTile()
            return
        }
        val eng = engine ?: return
        val sc = scope ?: return
        if (pageDocRects.isEmpty() || width == 0 || height == 0) return

        tileJob = sc.launch {
            delay(75L)
            if (engine !== eng || zoom <= 1.08f || width == 0 || height == 0) return@launch
            val visible = collectVisiblePages()
            if (visible.isEmpty()) return@launch

            // Drop tiles for pages that scrolled completely off screen
            activeTiles.keys.retainAll(visible.toSet())

            // Render largest visible screen area first so the exact page under the user's eyes sharpens first
            val candidates = visible.mapNotNull { pageIdx ->
                val dr = pageDocRects[pageIdx]
                val sl = max(0f, dr.left * zoom - scrollXf)
                val st = max(0f, dr.top * zoom - scrollYf)
                val sr = min(width.toFloat(), dr.right * zoom - scrollXf)
                val sb = min(height.toFloat(), dr.bottom * zoom - scrollYf)
                val vw = sr - sl
                val vh = sb - st
                if (vw < 16f || vh < 16f) null else Pair(pageIdx, RectF(sl, st, sr, sb))
            }.sortedByDescending { it.second.width() * it.second.height() }.take(6)

            val m = Matrix()
            val inv = Matrix()
            val swapAxes = rotationDeg == 90 || rotationDeg == 270
            val snapZoom = zoom
            val snapScrollX = scrollXf
            val snapScrollY = scrollYf

            for ((pageIdx, visScreen) in candidates) {
                if (engine !== eng || zoom != snapZoom || scrollXf != snapScrollX || scrollYf != snapScrollY) {
                    return@launch
                }
                buildPdfToScreenMatrix(pageIdx, m)
                if (!m.invert(inv)) continue
                val pdfCrop = RectF()
                inv.mapRect(pdfCrop, visScreen)
                val sz = eng.getPageSizeSnapshot(pageIdx)
                pdfCrop.intersect(0f, 0f, sz.widthPt.toFloat(), sz.heightPt.toFloat())
                if (pdfCrop.width() <= 1f || pdfCrop.height() <= 1f) continue

                val visW = visScreen.width().roundToInt()
                val visH = visScreen.height().roundToInt()
                val outW = if (swapAxes) visH else visW
                val outH = if (swapAxes) visW else visH
                val tileBmp = eng.renderTile(pageIdx, pdfCrop, outW, outH) ?: continue
                if (engine !== eng) return@launch
                activeTiles[pageIdx] = RenderedTile(pageIdx, pdfCrop, tileBmp)
                postInvalidateOnAnimation()
            }
        }
    }

    private fun resolveAttrColor(attr: Int, fallback: Int): Int {
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(attr, tv, true)) tv.data else fallback
    }
}
