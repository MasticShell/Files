/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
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
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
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
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Custom Google Drive / AndroidX PdfView (`androidx.pdf`) grade PDF reader Canvas view:
 * - 3 display modes: VERTICAL_CONTINUOUS, HORIZONTAL_PAGER, DOUBLE_PAGE (+ optional cover page)
 * - 4 rotations: 0°, 90°, 180°, 270°
 * - Continuous zoom 0.5x..25x with automatic centering when zoomed out (< 1x)
 * - Simultaneous 2-finger pinch + 2-finger pan, 1-finger quick-scale (double-tap + drag),
 *   exact Google Drive double-tap (0.75x..1.25x -> 2x, otherwise -> 1x) in 200ms
 * - Vertical scroll straightening while zoomed (70dp window, 30dp switch, 1.5 ratio)
 * - Zero-jump chrome hide/show, rotation reading-anchor preservation, O(log N) visibility culling
 * - Two-tier rendering: retained base page bitmap + spatial 800x800 px tile grid (`PdfPageTileBoard`)
 * - Gesture-state gated background pre-measurement & tiling for huge 2 GB / vector-heavy PDFs
 * - Search highlights, native text selection with anchored draggable handles, clickable links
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
        fun onZoomChanged(zoom: Float, fromUserGesture: Boolean) {}
    }

    private enum class GestureState { IDLE, INTERACTING, SETTLING }
    private enum class DragHandle { NONE, START, STOP }

    var listener: Listener? = null
    var hapticEnabled: Boolean = true
    var isSystemBarsHidden: Boolean = false
        set(value) {
            field = value
            if (!value) {
                ignoringSystemEdgeGesture = false
            }
        }

    private val density = resources.displayMetrics.density
    private var topSystemEdgeGuardPx: Float = 28f * density
    private var bottomSystemEdgeGuardPx: Float = 40f * density
    private var leftSystemEdgeGuardPx: Float = 0f
    private var rightSystemEdgeGuardPx: Float = 0f
    private var ignoringSystemEdgeGesture: Boolean = false

    fun setSystemBarEdgeGuards(topPx: Int, bottomPx: Int, leftNavPx: Int = 0, rightNavPx: Int = 0) {
        topSystemEdgeGuardPx = max(topPx.toFloat(), 28f * density)
        bottomSystemEdgeGuardPx = max(bottomPx.toFloat(), 40f * density)
        leftSystemEdgeGuardPx = if (leftNavPx > 0) max(leftNavPx.toFloat(), 36f * density) else 0f
        rightSystemEdgeGuardPx = if (rightNavPx > 0) max(rightNavPx.toFloat(), 36f * density) else 0f
    }
    private val pageCornerRadius = 6f * density
    private val pageGapVertical = 8f * density
    private val pageMarginH = 10f * density
    private val slotGapHorizontal = 16f * density
    private val doublePageInnerGap = 4f * density
    private val handleRadiusPx = 10f * density
    private val minZoom = PdfViewportMath.MIN_ZOOM
    private val maxZoom = PdfViewportMath.MAX_ZOOM

    private var topPaddingDoc = 80f * density
    private var bottomPaddingDoc = 28f * density
    private var leftPaddingDoc = 0f
    private var rightPaddingDoc = 0f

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
    private var pageTops: FloatArray = FloatArray(0)
    private var pageBottoms: FloatArray = FloatArray(0)
    private var spreads: List<List<Int>> = emptyList()
    private var docWidth = 0f
    private var docHeight = 0f

    private var zoom = PdfViewportMath.FIT_ZOOM
    private var scrollXf = 0f
    private var scrollYf = 0f
    private var currentPageIndex = 0
    private var pendingInitialPage: Int? = null
    private var pendingViewportSnapshot: PdfViewportSnapshot? = null

    private var gestureState: GestureState = GestureState.IDLE
    private var userInteracting = false
    private var wasFlingingOnDown = false
    private var wasSnapCancelledOnDown = false
    private var scrollAccumDy = 0f
    private var dragStartSpread = 0
    private var dragStartScrollX = 0f
    private var didHorizontalFling = false
    private var pendingSnapTargetSpread: Int? = null
    private var scrollerOffsetX = 0f
    private var scrollerOffsetY = 0f
    private var zoomAnimOffsetY = 0f
    private var lastScaleFocusX = 0f
    private var lastScaleFocusY = 0f
    private var quickScaleAnchorX = 0f
    private var quickScaleAnchorY = 0f

    private val pagerInterpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    private val straightener = PdfViewportMath.VerticalScrollStraightener(density)
    private val scroller = OverScroller(context)
    private val edgeTop = EdgeEffect(context)
    private val edgeBottom = EdgeEffect(context)
    private val edgeLeft = EdgeEffect(context)
    private val edgeRight = EdgeEffect(context)
    private var zoomAnimator: ValueAnimator? = null
    private var snapAnimator: ValueAnimator? = null

    private data class PinnedPage(val requestedWidthPx: Int, val bitmap: Bitmap)

    // Rendering scheduler, visible-page pinning & Google Drive 800x800 spatial tile boards
    private var renderLoopJob: Job? = null
    private var bgMeasureJob: Job? = null
    private val pinnedPages = mutableMapOf<Int, PinnedPage>()
    private val failedPageRetries = mutableMapOf<Int, Int>()
    private var lastVisiblePages: Set<Int> = emptySet()
    private var renderRetryScheduled = false
    private var tileScheduleJob: Job? = null
    private val tileBoards = LinkedHashMap<Int, PdfPageTileBoard>()

    // Search & selection overlays
    private var searchMatchesByPage: Map<Int, List<PdfSearchMatch>> = emptyMap()
    private var activeMatch: PdfSearchMatch? = null
    private var textSelection: PdfTextSelectionResult? = null
    private var draggingHandle: DragHandle = DragHandle.NONE
    private var selectionAnchorPoint: Point? = null
    private var activeSelectionPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var selectionJob: Job? = null
    private var selectionInFlight = false
    private var pendingSelectionRequest: Triple<Int, Point, Point>? = null

    // Reusable drawing objects (zero allocations in onDraw)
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

    private val gestureTracker = PdfGestureTracker(context).apply {
        delegate = GestureDelegate()
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    private inner class GestureDelegate : PdfGestureTracker.Delegate {

        override fun onGestureStart(event: MotionEvent) {
            gestureState = GestureState.INTERACTING
            tileScheduleJob?.cancel()
            cancelPendingTileJobs()
        }

        override fun onDown(event: MotionEvent): Boolean {
            val runningSnap = snapAnimator?.isRunning == true
            val runningZoom = zoomAnimator?.isRunning == true
            wasFlingingOnDown = !scroller.isFinished || runningSnap || runningZoom
            wasSnapCancelledOnDown = runningSnap

            scroller.forceFinished(true)
            scrollerOffsetX = 0f
            scrollerOffsetY = 0f
            zoomAnimator?.cancel()
            zoomAnimOffsetY = 0f
            val runningTarget = if (runningSnap) pendingSnapTargetSpread else null
            snapAnimator?.cancel()
            pendingSnapTargetSpread = null

            dragStartSpread = runningTarget ?: nearestSpreadIndex()
            dragStartScrollX = scrollXf
            didHorizontalFling = false
            scrollAccumDy = 0f
            straightener.reset()
            return true
        }

        override fun onScaleBegin(detector: ScaleGestureDetector, isQuickScale: Boolean): Boolean {
            gestureState = GestureState.INTERACTING
            scroller.forceFinished(true)
            scrollerOffsetX = 0f
            scrollerOffsetY = 0f
            zoomAnimator?.cancel()
            zoomAnimOffsetY = 0f
            snapAnimator?.cancel()
            pendingSnapTargetSpread = null
            wasSnapCancelledOnDown = false
            tileScheduleJob?.cancel()
            cancelPendingTileJobs()

            lastScaleFocusX = detector.focusX
            lastScaleFocusY = detector.focusY
            quickScaleAnchorX = detector.focusX
            quickScaleAnchorY = detector.focusY
            return true
        }

        override fun onScale(detector: ScaleGestureDetector, isQuickScale: Boolean): Boolean {
            if (width <= 0 || height <= 0 || pageDocRects.isEmpty()) return false
            val rawFactor = detector.scaleFactor
            if (rawFactor.isNaN() || rawFactor <= 0f) return false

            val factor: Float
            val prevFx: Float
            val prevFy: Float
            val curFx: Float
            val curFy: Float
            if (isQuickScale) {
                factor = PdfViewportMath.computeQuickScaleFactor(
                    rawScaleFactor = rawFactor,
                    currentSpanPx = detector.currentSpan,
                    previousSpanPx = detector.previousSpan,
                    screenLongSidePx = max(width, height).toFloat()
                )
                prevFx = quickScaleAnchorX
                prevFy = quickScaleAnchorY
                curFx = quickScaleAnchorX
                curFy = quickScaleAnchorY
            } else {
                factor = rawFactor
                prevFx = lastScaleFocusX
                prevFy = lastScaleFocusY
                curFx = detector.focusX
                curFy = detector.focusY
            }

            val result = PdfViewportMath.zoomAndPan(
                oldZoom = zoom,
                requestedZoom = zoom * factor,
                oldScrollX = scrollXf,
                oldScrollY = scrollYf,
                prevFocusX = prevFx,
                prevFocusY = prevFy,
                curFocusX = curFx,
                curFocusY = curFy,
                docWidth = docWidth,
                docHeight = docHeight,
                viewportWidth = width.toFloat(),
                viewportHeight = height.toFloat(),
                minZoom = minZoom,
                maxZoom = maxZoom,
                centerVertically = true
            )
            zoom = result.zoom
            scrollXf = result.scrollX
            scrollYf = result.scrollY
            lastScaleFocusX = detector.focusX
            lastScaleFocusY = detector.focusY

            if (zoom <= 1.02f && !anyVisiblePageNeedsTallTiling()) {
                releaseAllTileBoards()
            }
            listener?.onZoomChanged(zoom, fromUserGesture = true)
            updateCurrentPage(fromUserScroll = false)
            requestVisiblePages()
            postInvalidateOnAnimation()
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector, isQuickScale: Boolean) {
            listener?.onZoomChanged(zoom, fromUserGesture = true)
        }

        override fun onScroll(
            e1: MotionEvent?,
            e2: MotionEvent,
            distanceX: Float,
            distanceY: Float
        ): Boolean {
            if (pageDocRects.isEmpty() || width <= 0 || height <= 0) return false
            userInteracting = true
            gestureState = GestureState.INTERACTING
            zoomAnimator?.cancel()
            snapAnimator?.cancel()

            val (dx, dy) = if (isVerticalScrollMode && zoom > 1.02f) {
                straightener.filterScroll(distanceX, distanceY)
            } else {
                distanceX to distanceY
            }

            val bounds = currentScrollBounds()
            val prevX = scrollXf
            val prevY = scrollYf
            scrollXf = bounds.clampX(scrollXf + dx)
            scrollYf = bounds.clampY(scrollYf + dy)
            val consumedX = scrollXf - prevX
            val consumedY = scrollYf - prevY

            // Edge overscroll visual cues respecting centered bounds
            if (bounds.maxY > bounds.minY && height > 0 && width > 0) {
                if (dy < 0f && prevY <= bounds.minY + 0.5f) {
                    edgeTop.onPull(-dy / height, e2.x / width)
                } else if (dy > 0f && prevY >= bounds.maxY - 0.5f) {
                    edgeBottom.onPull(dy / height, 1f - e2.x / width)
                }
            }
            if (bounds.maxX > bounds.minX && width > 0 && height > 0) {
                if (dx < 0f && prevX <= bounds.minX + 0.5f) {
                    edgeLeft.onPull(-dx / width, 1f - e2.y / height)
                } else if (dx > 0f && prevX >= bounds.maxX - 0.5f) {
                    edgeRight.onPull(dx / width, e2.y / height)
                }
            }

            // Auto-hide/show top floating pill bar when scrolling vertically (even when zoomed — zero jumps)
            if (isVerticalScrollMode && abs(consumedY) > 0.5f) {
                if ((scrollAccumDy > 0f && consumedY < 0f) || (scrollAccumDy < 0f && consumedY > 0f)) {
                    scrollAccumDy = 0f
                }
                scrollAccumDy += consumedY
                val threshold = 26f * density
                if (scrollAccumDy > threshold && scrollYf > bounds.minY + topPaddingDoc * 0.5f) {
                    scrollAccumDy = 0f
                    listener?.onScrollDirectionChanged(scrollingDown = true)
                } else if (scrollAccumDy < -threshold) {
                    scrollAccumDy = 0f
                    listener?.onScrollDirectionChanged(scrollingDown = false)
                }
            }

            updateCurrentPage(fromUserScroll = true)
            requestVisiblePages()
            if (zoom > 1.08f) {
                scheduleTileRender(debounceMs = 95L)
            }
            postInvalidateOnAnimation()
            return abs(consumedX) > 0f || abs(consumedY) > 0f || true
        }

        override fun onFling(
            e1: MotionEvent?,
            e2: MotionEvent,
            velocityX: Float,
            velocityY: Float
        ): Boolean {
            if (pageDocRects.isEmpty() || width <= 0 || height <= 0) return false
            if (!isVerticalScrollMode && zoom <= 1.02f) {
                val target = PdfViewportMath.resolveHorizontalTargetSpread(
                    dragStartSpread = dragStartSpread,
                    draggedPx = scrollXf - dragStartScrollX,
                    velocityX = velocityX,
                    viewportWidth = width.toFloat(),
                    spreadCount = spreads.size,
                    minFlickVelocityPx = 90f * density,
                    cancelSlopPx = 24f * density
                )
                didHorizontalFling = true
                animateToSpread(target, triggerHaptic = target != dragStartSpread)
                return true
            }

            val filteredVx = if (isVerticalScrollMode && zoom > 1.02f) {
                straightener.filterFlingVelocityX(velocityX, velocityY)
            } else {
                velocityX
            }
            val bounds = currentScrollBounds()
            // Fling relative to (0, 0) using scrollerOffsetX/Y so even 25x zoom on 50,000+ page
            // documents never hits signed 32-bit Int overflow or clamps start position!
            scrollerOffsetX = scrollXf
            scrollerOffsetY = scrollYf
            val minRelX = floor((bounds.minX - scrollerOffsetX).toDouble())
                .coerceIn(INT_SCROLL_MIN.toDouble(), 0.0).toInt()
            val maxRelX = ceil((bounds.maxX - scrollerOffsetX).toDouble())
                .coerceIn(0.0, INT_SCROLL_MAX.toDouble()).toInt()
            val minRelY = floor((bounds.minY - scrollerOffsetY).toDouble())
                .coerceIn(INT_SCROLL_MIN.toDouble(), 0.0).toInt()
            val maxRelY = ceil((bounds.maxY - scrollerOffsetY).toDouble())
                .coerceIn(0.0, INT_SCROLL_MAX.toDouble()).toInt()

            gestureState = GestureState.SETTLING
            tileScheduleJob?.cancel()
            cancelPendingTileJobs()
            scroller.fling(
                0,
                0,
                (-filteredVx).roundToInt(),
                (-velocityY).roundToInt(),
                minRelX,
                maxRelX,
                minRelY,
                maxRelY
            )
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
            if (wasFlingingOnDown) return true
            if (textSelection != null) {
                clearTextSelection()
                return true
            }
            if (handleLinkTap(event.x, event.y)) return true
            listener?.onSingleTap()
            return true
        }

        override fun onDoubleTapConfirmed(event: MotionEvent): Boolean {
            if (wasFlingingOnDown) return true
            val targetZoom = PdfViewportMath.calculateDoubleTapZoom(zoom, minZoom, maxZoom)
            animateZoomTo(targetZoom, event.x, event.y)
            return true
        }

        override fun onLongPress(event: MotionEvent) {
            if (wasFlingingOnDown) return
            val eng = engine ?: return
            if (!eng.supportsSelection) return
            val hit = hitTestPagePdfPoint(event.x, event.y) ?: return
            val (pageIdx, pt) = hit
            startTextSelection(pageIdx, pt, pt, hapticOnSuccess = true)
        }

        override fun onGestureEnd(gesture: PdfGestureTracker.Gesture?) {
            edgeTop.onRelease()
            edgeBottom.onRelease()
            edgeLeft.onRelease()
            edgeRight.onRelease()

            val shouldSnapHorizontal = !didHorizontalFling &&
                scroller.isFinished &&
                snapAnimator?.isRunning != true &&
                zoomAnimator?.isRunning != true &&
                !isVerticalScrollMode &&
                zoom <= 1.02f &&
                (userInteracting || gestureTracker.hadScalingInGesture || wasSnapCancelledOnDown)

            if (shouldSnapHorizontal && width > 0 && spreads.isNotEmpty()) {
                val target = when {
                    gestureTracker.hadScalingInGesture -> nearestSpreadIndex()
                    !userInteracting && wasSnapCancelledOnDown -> dragStartSpread.coerceIn(0, spreads.lastIndex)
                    else -> PdfViewportMath.resolveHorizontalTargetSpread(
                        dragStartSpread = dragStartSpread,
                        draggedPx = scrollXf - dragStartScrollX,
                        velocityX = 0f,
                        viewportWidth = width.toFloat(),
                        spreadCount = spreads.size,
                        minFlickVelocityPx = Float.MAX_VALUE
                    )
                }
                val triggerHaptic = target != dragStartSpread && !gestureTracker.hadScalingInGesture
                animateToSpread(target, triggerHaptic = triggerHaptic)
            }

            userInteracting = false
            didHorizontalFling = false
            wasSnapCancelledOnDown = false

            if (scroller.isFinished && snapAnimator?.isRunning != true && zoomAnimator?.isRunning != true) {
                gestureState = GestureState.IDLE
                requestVisiblePages()
                scheduleTileRender(debounceMs = 40L)
            }
        }
    }

    fun setDocumentPadding(topPx: Int, bottomPx: Int, leftPx: Int = 0, rightPx: Int = 0) {
        val newTop = max(topPx.toFloat(), 12f * density)
        val newBottom = max(bottomPx.toFloat(), 16f * density)
        val newLeft = max(leftPx.toFloat(), 0f)
        val newRight = max(rightPx.toFloat(), 0f)
        if (abs(newTop - topPaddingDoc) < 0.5f &&
            abs(newBottom - bottomPaddingDoc) < 0.5f &&
            abs(newLeft - leftPaddingDoc) < 0.5f &&
            abs(newRight - rightPaddingDoc) < 0.5f
        ) {
            return
        }
        val anchor = if (engine != null && width > 0 && height > 0 && pageDocRects.isNotEmpty() && pendingInitialPage == null) {
            captureCurrentAnchor()
        } else {
            null
        }
        topPaddingDoc = newTop
        bottomPaddingDoc = newBottom
        leftPaddingDoc = newLeft
        rightPaddingDoc = newRight

        if (engine != null && width > 0 && height > 0) {
            scroller.forceFinished(true)
            scrollerOffsetX = 0f
            scrollerOffsetY = 0f
            zoomAnimator?.cancel()
            zoomAnimOffsetY = 0f
            snapAnimator?.cancel()
            gestureState = GestureState.IDLE
            rebuildLayout()
            if (anchor != null) {
                restoreAnchor(anchor)
                if (!isVerticalScrollMode && zoom <= 1.02f) {
                    scrollXf = spreadScrollX(spreadIndexForPage(anchor.pageIndex))
                    clampScroll()
                }
                requestVisiblePages()
                scheduleTileRender(debounceMs = 50L)
                invalidate()
            } else {
                val target = pendingInitialPage ?: currentPageIndex
                pendingInitialPage = null
                jumpToPage(target, notifyUserScroll = false)
            }
        }
    }

    fun captureViewportSnapshot(): PdfViewportSnapshot? {
        val eng = engine ?: return null
        val page = currentPageIndex.coerceIn(0, (eng.pageCount - 1).coerceAtLeast(0))
        val anchor = captureCurrentAnchor()
        return PdfViewportSnapshot(
            anchor = anchor,
            pageIndex = page,
            displayMode = displayMode,
            coverPage = coverPage,
            rotationDeg = rotationDeg,
            zoom = zoom,
            scrollX = scrollXf,
            scrollY = scrollYf,
            viewportWidth = width,
            viewportHeight = height
        )
    }

    fun bind(
        engine: PdfDocumentEngine,
        scope: CoroutineScope,
        mode: PdfDisplayMode,
        coverPage: Boolean,
        initialPage: Int,
        initialViewport: PdfViewportSnapshot? = null
    ) {
        cancelAllJobs()
        releaseAllTileBoards()
        pinnedPages.clear()
        failedPageRetries.clear()
        lastVisiblePages = emptySet()
        renderRetryScheduled = false
        this.engine = engine
        this.scope = scope
        this.displayMode = initialViewport?.displayMode ?: mode
        this.coverPage = initialViewport?.coverPage ?: coverPage
        this.rotationDeg = initialViewport?.rotationDeg ?: 0
        this.zoom = PdfViewportMath.FIT_ZOOM
        this.scrollXf = 0f
        this.scrollYf = 0f
        this.scrollerOffsetX = 0f
        this.scrollerOffsetY = 0f
        this.zoomAnimOffsetY = 0f
        this.gestureState = GestureState.IDLE
        val startPage = (initialViewport?.pageIndex ?: initialPage).coerceIn(0, engine.pageCount - 1)
        this.currentPageIndex = startPage
        this.pendingInitialPage = startPage
        this.pendingViewportSnapshot = initialViewport
        this.searchMatchesByPage = emptyMap()
        this.activeMatch = null
        this.textSelection = null

        if (width > 0 && height > 0) {
            rebuildLayout()
            applyInitialViewportOrPage()
        }
        startBackgroundPageMeasurement(engine, scope)
        invalidate()
    }

    private fun applyInitialViewportOrPage() {
        val eng = engine ?: return
        val snap = pendingViewportSnapshot
        val target = pendingInitialPage ?: currentPageIndex
        pendingViewportSnapshot = null
        pendingInitialPage = null
        if (snap != null) {
            val sameDims = snap.viewportWidth == width && snap.viewportHeight == height && width > 0 && height > 0
            if (sameDims) {
                zoom = snap.zoom.coerceIn(minZoom, maxZoom)
                scrollXf = snap.scrollX
                scrollYf = snap.scrollY
                clampScroll()
                currentPageIndex = snap.pageIndex.coerceIn(0, eng.pageCount - 1)
                listener?.onPageChanged(currentPageIndex, eng.pageCount, computeScrollFraction(), false)
                requestVisiblePages()
                scheduleTileRender(debounceMs = 50L)
                invalidate()
                return
            }
            if (snap.anchor != null) {
                restoreAnchor(snap.anchor)
                if (!isVerticalScrollMode && zoom <= 1.02f) {
                    scrollXf = spreadScrollX(spreadIndexForPage(snap.anchor.pageIndex))
                    clampScroll()
                }
                currentPageIndex = snap.anchor.pageIndex.coerceIn(0, eng.pageCount - 1)
                listener?.onPageChanged(currentPageIndex, eng.pageCount, computeScrollFraction(), false)
                requestVisiblePages()
                scheduleTileRender(debounceMs = 50L)
                invalidate()
                return
            }
        }
        jumpToPage(target, notifyUserScroll = false)
    }

    fun setDisplayMode(mode: PdfDisplayMode, coverPage: Boolean) {
        if (this.displayMode == mode && this.coverPage == coverPage) return
        val keepPage = currentPageIndex
        this.displayMode = mode
        this.coverPage = coverPage
        this.zoom = PdfViewportMath.FIT_ZOOM
        releaseAllTileBoards()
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
        zoom = PdfViewportMath.FIT_ZOOM
        releaseAllTileBoards()
        clearTextSelection()
        if (engine != null && width > 0 && height > 0) {
            rebuildLayout()
            jumpToPage(keepPage, notifyUserScroll = false)
        }
        invalidate()
        return rotationDeg
    }

    fun getCurrentPageIndex(): Int = currentPageIndex

    fun getCurrentZoom(): Float = zoom

    fun jumpToPage(
        pageIndex: Int,
        notifyUserScroll: Boolean = false,
        targetYFraction: Float? = null
    ) {
        val eng = engine ?: return
        if (pageDocRects.isEmpty() || width == 0 || height == 0) {
            pendingInitialPage = pageIndex.coerceIn(0, eng.pageCount - 1)
            return
        }
        scroller.forceFinished(true)
        scrollerOffsetX = 0f
        scrollerOffsetY = 0f
        snapAnimator?.cancel()
        zoomAnimator?.cancel()
        zoomAnimOffsetY = 0f
        pendingSnapTargetSpread = null
        gestureState = GestureState.IDLE

        val idx = pageIndex.coerceIn(0, eng.pageCount - 1)
        val r = pageDocRects[idx]
        when (displayMode) {
            PdfDisplayMode.VERTICAL_CONTINUOUS, PdfDisplayMode.DOUBLE_PAGE -> {
                val sIdx = spreadIndexForPage(idx)
                val pair = spreads.getOrNull(sIdx).orEmpty()
                val rowTop = pair.minOfOrNull { pageDocRects[it].top } ?: r.top
                scrollYf = when {
                    targetYFraction != null -> {
                        val docY = r.top + r.height() * targetYFraction.coerceIn(0f, 1f)
                        docY * zoom - topPaddingDoc
                    }
                    sIdx == 0 -> 0f
                    else -> rowTop * zoom - topPaddingDoc
                }
                scrollXf = if (zoom <= 1.02f) {
                    0f
                } else {
                    r.centerX() * zoom - width / 2f
                }
            }
            PdfDisplayMode.HORIZONTAL_PAGER -> {
                val sIdx = spreadIndexForPage(idx)
                scrollXf = if (zoom <= 1.02f) {
                    spreadScrollX(sIdx)
                } else {
                    r.centerX() * zoom - width / 2f
                }
                scrollYf = if (targetYFraction != null) {
                    val docY = r.top + r.height() * targetYFraction.coerceIn(0f, 1f)
                    docY * zoom - topPaddingDoc
                } else {
                    0f
                }
            }
        }
        clampScroll()
        currentPageIndex = idx
        listener?.onPageChanged(idx, eng.pageCount, computeScrollFraction(), notifyUserScroll)
        requestVisiblePages()
        scheduleTileRender(debounceMs = 50L)
        invalidate()
    }

    fun scrubToFraction(fraction: Float) {
        val eng = engine ?: return
        if (pageDocRects.isEmpty()) return
        scroller.forceFinished(true)
        scrollerOffsetX = 0f
        scrollerOffsetY = 0f
        snapAnimator?.cancel()
        zoomAnimator?.cancel()
        zoomAnimOffsetY = 0f
        gestureState = GestureState.IDLE

        val f = fraction.coerceIn(0f, 1f)
        val bounds = currentScrollBounds()
        if (isVerticalScrollMode) {
            scrollYf = bounds.minY + f * (bounds.maxY - bounds.minY)
        } else if (zoom > 1.02f) {
            scrollXf = bounds.minX + f * (bounds.maxX - bounds.minX)
        } else {
            val sIdx = (f * max(0, spreads.lastIndex)).roundToInt().coerceIn(0, spreads.lastIndex)
            scrollXf = spreadScrollX(sIdx)
        }
        clampScroll()
        updateCurrentPage(fromUserScroll = true)
        requestVisiblePages()
        scheduleTileRender(debounceMs = 90L)
        invalidate()
    }

    fun setSearchResults(
        matches: List<PdfSearchMatch>,
        active: PdfSearchMatch?,
        scrollToActive: Boolean = true
    ) {
        setSearchResultsMap(matches.groupBy { it.pageIndex }, active, scrollToActive)
    }

    fun setSearchResultsMap(
        matchesByPage: Map<Int, List<PdfSearchMatch>>,
        active: PdfSearchMatch?,
        scrollToActive: Boolean = true
    ) {
        searchMatchesByPage = matchesByPage
        activeMatch = active
        if (active != null && scrollToActive) {
            scrollToMatch(active)
        }
        invalidate()
    }

    fun selectAllOnCurrentPage() {
        val eng = engine ?: return
        val sc = scope ?: return
        if (!eng.supportsSelection) return
        val pageIdx = textSelection?.pageIndex ?: currentPageIndex
        selectionJob?.cancel()
        selectionInFlight = false
        pendingSelectionRequest = null
        selectionJob = sc.launch {
            val sel = eng.selectAllOnPage(pageIdx)
            textSelection = sel
            listener?.onTextSelectionChanged(sel)
            invalidate()
        }
    }

    fun clearTextSelection() {
        selectionJob?.cancel()
        selectionInFlight = false
        pendingSelectionRequest = null
        draggingHandle = DragHandle.NONE
        selectionAnchorPoint = null
        activeSelectionPointerId = MotionEvent.INVALID_POINTER_ID
        if (textSelection != null) {
            textSelection = null
            listener?.onTextSelectionChanged(null)
            invalidate()
        }
    }

    fun isBoundTo(target: PdfDocumentEngine): Boolean = engine === target && !target.isClosed

    fun onResumeVisible() {
        val eng = engine ?: return
        if (eng.isClosed || width <= 0 || height <= 0 || pageDocRects.isEmpty()) return
        requestVisiblePages()
        scheduleTileRender(debounceMs = 50L)
        invalidate()
    }

    fun onTrimMemory(aggressive: Boolean) {
        releaseAllTileBoards()
        if (aggressive) {
            pinnedPages.clear()
        } else {
            prunePinnedPages(collectVisiblePages())
        }
        engine?.trimMemory(aggressive)
        invalidate()
    }

    fun release() {
        cancelAllJobs()
        releaseAllTileBoards()
        pinnedPages.clear()
        failedPageRetries.clear()
        lastVisiblePages = emptySet()
        renderRetryScheduled = false
        pageDocRects = emptyArray()
        searchMatchesByPage = emptyMap()
        activeMatch = null
        pendingInitialPage = null
        pendingViewportSnapshot = null
        textSelection = null
        draggingHandle = DragHandle.NONE
        selectionAnchorPoint = null
        activeSelectionPointerId = MotionEvent.INVALID_POINTER_ID
        ignoringSystemEdgeGesture = false
        edgeTop.finish()
        edgeBottom.finish()
        edgeLeft.finish()
        edgeRight.finish()
        engine = null
        scope = null
        invalidate()
    }

    private fun cancelAllJobs() {
        renderLoopJob?.cancel()
        renderLoopJob = null
        bgMeasureJob?.cancel()
        bgMeasureJob = null
        tileScheduleJob?.cancel()
        tileScheduleJob = null
        selectionJob?.cancel()
        selectionJob = null
        selectionInFlight = false
        pendingSelectionRequest = null
        zoomAnimator?.cancel()
        zoomAnimOffsetY = 0f
        snapAnimator?.cancel()
        scroller.forceFinished(true)
        scrollerOffsetX = 0f
        scrollerOffsetY = 0f
    }

    private fun cancelPendingTileJobs() {
        for (board in tileBoards.values) {
            board.cancelPendingJobs()
        }
    }

    private fun releaseAllTileBoards() {
        tileScheduleJob?.cancel()
        tileScheduleJob = null
        for (board in tileBoards.values) {
            board.release()
        }
        tileBoards.clear()
    }

    private fun scrollToMatch(match: PdfSearchMatch) {
        if (match.pageIndex !in pageDocRects.indices || width == 0 || height == 0) return
        scroller.forceFinished(true)
        scrollerOffsetX = 0f
        scrollerOffsetY = 0f
        snapAnimator?.cancel()
        zoomAnimator?.cancel()
        zoomAnimOffsetY = 0f
        gestureState = GestureState.IDLE

        val firstBox = match.bounds.firstOrNull()
        if (firstBox != null && (isVerticalScrollMode || zoom > 1.05f)) {
            buildPdfToDocMatrix(match.pageIndex, tmpMatrix)
            tmpMatrix.mapRect(tmpMappedRect, firstBox)
            scrollXf = tmpMappedRect.centerX() * zoom - width / 2f
            scrollYf = tmpMappedRect.centerY() * zoom - height / 2f
            clampScroll()
            updateCurrentPage(fromUserScroll = false)
            requestVisiblePages()
            scheduleTileRender(debounceMs = 50L)
            invalidate()
            return
        }
        jumpToPage(match.pageIndex, notifyUserScroll = false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0 || engine == null) return

        val isFirstLayout = pendingInitialPage != null || pendingViewportSnapshot != null ||
            oldw <= 0 || oldh <= 0 || pageDocRects.isEmpty()
        if (isFirstLayout) {
            releaseAllTileBoards()
            rebuildLayout()
            applyInitialViewportOrPage()
            return
        }

        // Rotation or split-screen resize: preserve exact reading paragraph AND zoom level!
        val anchor = captureCurrentAnchor(oldw.toFloat(), oldh.toFloat())
        scroller.forceFinished(true)
        scrollerOffsetX = 0f
        scrollerOffsetY = 0f
        zoomAnimator?.cancel()
        zoomAnimOffsetY = 0f
        snapAnimator?.cancel()
        gestureState = GestureState.IDLE
        releaseAllTileBoards()
        rebuildLayout()
        if (anchor != null) {
            restoreAnchor(anchor)
            if (!isVerticalScrollMode && zoom <= 1.02f) {
                scrollXf = spreadScrollX(spreadIndexForPage(anchor.pageIndex))
                clampScroll()
            }
            val eng = engine
            if (eng != null) {
                currentPageIndex = anchor.pageIndex.coerceIn(0, eng.pageCount - 1)
                listener?.onPageChanged(currentPageIndex, eng.pageCount, computeScrollFraction(), false)
            }
            requestVisiblePages()
            scheduleTileRender(debounceMs = 60L)
            invalidate()
        } else {
            jumpToPage(currentPageIndex, notifyUserScroll = false)
        }
    }

    private fun captureCurrentAnchor(
        vw: Float = width.toFloat(),
        vh: Float = height.toFloat()
    ): PdfViewportMath.ReadingAnchor? {
        if (pageDocRects.isEmpty() || vw <= 0f || vh <= 0f) return null
        val idx = currentPageIndex.coerceIn(0, pageDocRects.lastIndex)
        val r = pageDocRects[idx]
        return PdfViewportMath.captureAnchor(
            pageIndex = idx,
            pageRect = PdfViewportMath.RectBounds(r.left, r.top, r.right, r.bottom),
            scrollX = scrollXf,
            scrollY = scrollYf,
            viewportWidth = vw,
            viewportHeight = vh,
            zoom = zoom
        )
    }

    private fun restoreAnchor(anchor: PdfViewportMath.ReadingAnchor) {
        if (pageDocRects.isEmpty() || width <= 0 || height <= 0) return
        val idx = anchor.pageIndex.coerceIn(0, pageDocRects.lastIndex)
        val r = pageDocRects[idx]
        val restored = PdfViewportMath.restoreAnchor(
            anchor = anchor,
            newPageRect = PdfViewportMath.RectBounds(r.left, r.top, r.right, r.bottom),
            docWidth = docWidth,
            docHeight = docHeight,
            viewportWidth = width.toFloat(),
            viewportHeight = height.toFloat(),
            minZoom = minZoom,
            maxZoom = maxZoom,
            centerVertically = true
        )
        zoom = restored.zoom
        scrollXf = restored.scrollX
        scrollYf = restored.scrollY
    }

    private fun rebuildLayout() {
        val eng = engine ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return
        val count = eng.pageCount
        val rects = Array(count) { RectF() }
        val swapAxes = rotationDeg == 90 || rotationDeg == 270
        val startMargin = pageMarginH + leftPaddingDoc
        val endMargin = pageMarginH + rightPaddingDoc

        when (displayMode) {
            PdfDisplayMode.VERTICAL_CONTINUOUS -> {
                val availW = max(100f, vw - startMargin - endMargin)
                var y = topPaddingDoc
                for (i in 0..<count) {
                    val sz = eng.getPageSizeSnapshot(i)
                    val effW = (if (swapAxes) sz.heightPt else sz.widthPt).toFloat()
                    val effH = (if (swapAxes) sz.widthPt else sz.heightPt).toFloat()
                    val h = availW * (effH / max(1f, effW))
                    rects[i].set(startMargin, y, startMargin + availW, y + h)
                    y += h + pageGapVertical
                }
                docWidth = vw
                docHeight = max(vh, y - pageGapVertical + bottomPaddingDoc)
                spreads = (0..<count).map { listOf(it) }
            }
            PdfDisplayMode.HORIZONTAL_PAGER -> {
                val availW = max(100f, vw - startMargin - endMargin)
                val availH = max(100f, vh - topPaddingDoc - bottomPaddingDoc)
                val step = vw + slotGapHorizontal
                val slotCenterOffset = startMargin + availW * 0.5f
                for (i in 0..<count) {
                    val sz = eng.getPageSizeSnapshot(i)
                    val effW = (if (swapAxes) sz.heightPt else sz.widthPt).toFloat()
                    val effH = (if (swapAxes) sz.widthPt else sz.heightPt).toFloat()
                    val scale = min(availW / max(1f, effW), availH / max(1f, effH))
                    val rw = effW * scale
                    val rh = effH * scale
                    val cx = i * step + slotCenterOffset
                    val cy = topPaddingDoc + availH * 0.5f
                    rects[i].set(cx - rw * 0.5f, cy - rh * 0.5f, cx + rw * 0.5f, cy + rh * 0.5f)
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
                val availW = max(100f, vw - startMargin - endMargin)
                val halfW = (availW - doublePageInnerGap) * 0.5f
                var y = topPaddingDoc

                for (pair in builtSpreads) {
                    if (pair.size == 1) {
                        val p = pair[0]
                        val sz = eng.getPageSizeSnapshot(p)
                        val effW = (if (swapAxes) sz.heightPt else sz.widthPt).toFloat()
                        val effH = (if (swapAxes) sz.widthPt else sz.heightPt).toFloat()
                        val rh = halfW * (effH / max(1f, effW))
                        val left = startMargin + (availW - halfW) * 0.5f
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
                        val top0 = y + (rowH - rh0) * 0.5f
                        val top1 = y + (rowH - rh1) * 0.5f
                        rects[p0].set(startMargin, top0, startMargin + halfW, top0 + rh0)
                        rects[p1].set(
                            startMargin + halfW + doublePageInnerGap,
                            top1,
                            startMargin + halfW * 2f + doublePageInnerGap,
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
        val tops = FloatArray(count)
        val bottoms = FloatArray(count)
        if (displayMode == PdfDisplayMode.DOUBLE_PAGE) {
            // Store strictly monotonic row envelopes in pageTops/pageBottoms so binary search
            // never drops a taller page paired with a shorter landscape page in the same row.
            for (pair in spreads) {
                var rowTop = Float.MAX_VALUE
                var rowBottom = -Float.MAX_VALUE
                for (p in pair) {
                    if (rects[p].top < rowTop) rowTop = rects[p].top
                    if (rects[p].bottom > rowBottom) rowBottom = rects[p].bottom
                }
                for (p in pair) {
                    tops[p] = rowTop
                    bottoms[p] = rowBottom
                }
            }
        } else {
            for (i in 0..<count) {
                tops[i] = rects[i].top
                bottoms[i] = rects[i].bottom
            }
        }
        pageTops = tops
        pageBottoms = bottoms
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
            val prevX = scrollXf
            val prevY = scrollYf
            val bounds = currentScrollBounds()
            val rawX = scroller.currX.toFloat() + scrollerOffsetX
            val rawY = scroller.currY.toFloat() + scrollerOffsetY
            scrollXf = bounds.clampX(rawX)
            scrollYf = bounds.clampY(rawY)

            val vel = scroller.currVelocity.roundToInt().coerceAtLeast(1)
            if (bounds.maxY > bounds.minY) {
                if (prevY > bounds.minY && scrollYf <= bounds.minY && edgeTop.isFinished) {
                    edgeTop.onAbsorb(vel)
                } else if (prevY < bounds.maxY && scrollYf >= bounds.maxY && edgeBottom.isFinished) {
                    edgeBottom.onAbsorb(vel)
                }
            }
            if (bounds.maxX > bounds.minX) {
                if (prevX > bounds.minX && scrollXf <= bounds.minX && edgeLeft.isFinished) {
                    edgeLeft.onAbsorb(vel)
                } else if (prevX < bounds.maxX && scrollXf >= bounds.maxX && edgeRight.isFinished) {
                    edgeRight.onAbsorb(vel)
                }
            }

            // Gently reveal top bar if a vertical fling reaches the very top of page 1.
            if (isVerticalScrollMode && scrollYf <= bounds.minY + topPaddingDoc * 0.35f && prevY > scrollYf) {
                listener?.onScrollDirectionChanged(scrollingDown = false)
            }

            updateCurrentPage(fromUserScroll = true)
            requestVisiblePages()

            if (scroller.isFinished) {
                scrollerOffsetX = 0f
                scrollerOffsetY = 0f
                gestureState = GestureState.IDLE
                requestVisiblePages()
                scheduleTileRender(debounceMs = 35L)
            }
            postInvalidateOnAnimation()
        }
    }

    private fun visibleCandidateRange(): IntRange {
        val count = pageDocRects.size
        if (count == 0 || width <= 0 || height <= 0) return IntRange.EMPTY
        return if (isVerticalScrollMode) {
            val docVisTop = (scrollYf - 2f) / zoom
            val docVisBottom = (scrollYf + height + 2f) / zoom
            val slack = if (displayMode == PdfDisplayMode.DOUBLE_PAGE) 2 else 1
            PdfViewportMath.findVisibleVerticalRange(pageTops, pageBottoms, docVisTop, docVisBottom, slack)
        } else {
            val step = max(1f, width + slotGapHorizontal)
            val docVisLeft = (scrollXf - 2f) / zoom
            val docVisRight = (scrollXf + width + 2f) / zoom
            val first = (floor(docVisLeft / step).toInt() - 1).coerceIn(0, count - 1)
            val last = (ceil(docVisRight / step).toInt() + 1).coerceIn(first, count - 1)
            first..last
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val eng = engine ?: return
        if (eng.isClosed || pageDocRects.isEmpty() || width == 0 || height == 0) return

        val vw = width.toFloat()
        val vh = height.toFloat()
        val cornerPx = pageCornerRadius * min(zoom, 1.5f)
        val targetW = computeTargetPageWidth()
        var hasMissingVisiblePage = false
        val range = visibleCandidateRange()

        for (i in range) {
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
                    val curPinned = pinnedPages[i]
                    if (curPinned == null || curPinned.bitmap !== fullCached || curPinned.requestedWidthPx < targetW) {
                        pinnedPages[i] = PinnedPage(targetW, fullCached)
                    }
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

            // Tier 1: retained base page bitmap (guarantees zero white flash during zoom/pan)
            if (baseBmp != null && !baseBmp.isRecycled) {
                tmpBmpMatrix.setScale(pw / baseBmp.width, ph / baseBmp.height)
                tmpBmpMatrix.postConcat(tmpMatrix)
                canvas.drawBitmap(baseBmp, tmpBmpMatrix, bitmapPaint)
            }

            // Tier 2: spatial 800x800 px tile grid (`PdfPageTileBoard`) over base page
            val board = tileBoards[i]
            if (board != null) {
                for (entry in board.drawablesSnapshot()) {
                    val bmp = entry.bitmap ?: continue
                    if (bmp.isRecycled) continue
                    val c = entry.pdfCropRect
                    tmpBmpMatrix.setScale(c.width() / bmp.width, c.height() / bmp.height)
                    tmpBmpMatrix.postTranslate(c.left, c.top)
                    tmpBmpMatrix.postConcat(tmpMatrix)
                    canvas.drawBitmap(bmp, tmpBmpMatrix, bitmapPaint)
                }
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
        // When system bars are hidden in immersive mode, decline touches starting in the bottom or
        // top system-bar edge zone so swiping up from the bottom pulls up Android's Home/nav UI
        // without scrolling the PDF underneath.
        val sel = textSelection
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hitsSelectionHandle = sel != null &&
                    hitTestSelectionHandle(sel, event.x, event.y) != DragHandle.NONE
                if (!hitsSelectionHandle &&
                    PdfViewportMath.isInSystemBarEdgeGuard(
                        x = event.x,
                        y = event.y,
                        viewWidth = width,
                        viewHeight = height,
                        topGuardPx = topSystemEdgeGuardPx,
                        bottomGuardPx = bottomSystemEdgeGuardPx,
                        leftGuardPx = leftSystemEdgeGuardPx,
                        rightGuardPx = rightSystemEdgeGuardPx,
                        systemBarsHidden = isSystemBarsHidden
                    )
                ) {
                    ignoringSystemEdgeGesture = true
                    return false
                }
                ignoringSystemEdgeGesture = false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (ignoringSystemEdgeGesture) {
                    ignoringSystemEdgeGesture = false
                    return false
                }
            }
            else -> {
                if (ignoringSystemEdgeGesture) {
                    return false
                }
            }
        }

        // Intercept draggable text selection handles first with fixed anchor + conflated updates.
        if (sel != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val h = hitTestSelectionHandle(sel, event.x, event.y)
                    if (h != DragHandle.NONE) {
                        draggingHandle = h
                        activeSelectionPointerId = event.getPointerId(0)
                        selectionAnchorPoint = if (h == DragHandle.START) sel.stopPoint else sel.startPoint
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (draggingHandle != DragHandle.NONE) {
                        val pIdx = event.findPointerIndex(activeSelectionPointerId)
                        if (pIdx >= 0) {
                            val rawX = event.getX(pIdx)
                            val rawY = event.getY(pIdx)
                            // Compensate exact visual handle offset (both X and Y) so text never jumps.
                            val adjX = rawX + if (draggingHandle == DragHandle.START) {
                                handleRadiusPx * 0.5f
                            } else {
                                -handleRadiusPx * 0.5f
                            }
                            val adjY = rawY - handleRadiusPx * 1.1f
                            val movingPt = screenToPagePdfPoint(sel.pageIndex, adjX, adjY)
                            val anchor = selectionAnchorPoint ?: movingPt
                            val start = if (draggingHandle == DragHandle.START) movingPt else anchor
                            val stop = if (draggingHandle == DragHandle.STOP) movingPt else anchor
                            requestThrottledTextSelection(sel.pageIndex, start, stop)
                        }
                        return true
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (draggingHandle != DragHandle.NONE) {
                        val upId = event.getPointerId(event.actionIndex)
                        if (upId == activeSelectionPointerId) {
                            finishSelectionDrag()
                        }
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (draggingHandle != DragHandle.NONE) {
                        finishSelectionDrag()
                        return true
                    }
                }
            }
        }

        return gestureTracker.feed(event)
    }

    private fun finishSelectionDrag() {
        draggingHandle = DragHandle.NONE
        selectionAnchorPoint = null
        activeSelectionPointerId = MotionEvent.INVALID_POINTER_ID
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if ((event.source and InputDevice.SOURCE_CLASS_POINTER) != 0 &&
            event.action == MotionEvent.ACTION_SCROLL &&
            pageDocRects.isNotEmpty()
        ) {
            val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (vScroll != 0f) {
                val ctrlPressed = (event.metaState and KeyEvent.META_CTRL_ON) != 0
                if (ctrlPressed) {
                    val factor = if (vScroll > 0f) 1.15f else 1f / 1.15f
                    val res = PdfViewportMath.zoomAndPan(
                        oldZoom = zoom,
                        requestedZoom = zoom * factor,
                        oldScrollX = scrollXf,
                        oldScrollY = scrollYf,
                        prevFocusX = event.x,
                        prevFocusY = event.y,
                        curFocusX = event.x,
                        curFocusY = event.y,
                        docWidth = docWidth,
                        docHeight = docHeight,
                        viewportWidth = width.toFloat(),
                        viewportHeight = height.toFloat(),
                        minZoom = minZoom,
                        maxZoom = maxZoom,
                        centerVertically = true
                    )
                    zoom = res.zoom
                    scrollXf = res.scrollX
                    scrollYf = res.scrollY
                    listener?.onZoomChanged(zoom, fromUserGesture = true)
                    updateCurrentPage(fromUserScroll = false)
                    requestVisiblePages()
                    scheduleTileRender(debounceMs = 80L)
                    invalidate()
                } else {
                    val stepPx = 72f * density
                    if (isVerticalScrollMode) {
                        scrollYf -= vScroll * stepPx
                    } else {
                        scrollXf -= vScroll * stepPx
                    }
                    clampScroll()
                    updateCurrentPage(fromUserScroll = true)
                    requestVisiblePages()
                    scheduleTileRender(debounceMs = 90L)
                    invalidate()
                }
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    fun zoomByFactor(factor: Float) {
        if (engine == null || pageDocRects.isEmpty() || width == 0 || height == 0) return
        animateZoomTo((zoom * factor).coerceIn(minZoom, maxZoom), width * 0.5f, height * 0.5f)
    }

    fun resetZoomToFit() {
        if (engine == null || pageDocRects.isEmpty() || width == 0 || height == 0) return
        animateZoomTo(PdfViewportMath.FIT_ZOOM, width * 0.5f, height * 0.5f)
    }

    fun stepPageBy(delta: Int): Boolean {
        val eng = engine ?: return false
        if (pageDocRects.isEmpty() || eng.pageCount <= 0) return false
        if (displayMode == PdfDisplayMode.DOUBLE_PAGE && spreads.isNotEmpty()) {
            val curSpread = spreadIndexForPage(currentPageIndex)
            val nextSpread = (curSpread + delta).coerceIn(0, spreads.lastIndex)
            if (nextSpread == curSpread) return false
            val targetPage = spreads[nextSpread].firstOrNull() ?: return false
            jumpToPage(targetPage, notifyUserScroll = true)
            return true
        }
        val next = (currentPageIndex + delta).coerceIn(0, eng.pageCount - 1)
        if (next == currentPageIndex) return false
        jumpToPage(next, notifyUserScroll = true)
        return true
    }

    fun scrollByKeyboardFraction(fractionY: Float): Boolean {
        if (engine == null || pageDocRects.isEmpty() || width == 0 || height == 0) return false
        scrollYf += height * fractionY
        clampScroll()
        updateCurrentPage(fromUserScroll = true)
        requestVisiblePages()
        scheduleTileRender(debounceMs = 80L)
        invalidate()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val eng = engine ?: return super.onKeyDown(keyCode, event)
        if (pageDocRects.isEmpty() || width == 0 || height == 0) return super.onKeyDown(keyCode, event)
        return when (keyCode) {
            KeyEvent.KEYCODE_PAGE_DOWN -> {
                stepPageBy(1)
                true
            }
            KeyEvent.KEYCODE_PAGE_UP -> {
                stepPageBy(-1)
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (displayMode == PdfDisplayMode.HORIZONTAL_PAGER || displayMode == PdfDisplayMode.DOUBLE_PAGE) {
                    stepPageBy(1)
                    true
                } else {
                    super.onKeyDown(keyCode, event)
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (displayMode == PdfDisplayMode.HORIZONTAL_PAGER || displayMode == PdfDisplayMode.DOUBLE_PAGE) {
                    stepPageBy(-1)
                    true
                } else {
                    super.onKeyDown(keyCode, event)
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> scrollByKeyboardFraction(0.25f)
            KeyEvent.KEYCODE_DPAD_UP -> scrollByKeyboardFraction(-0.25f)
            KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_NUMPAD_ADD -> {
                zoomByFactor(1.25f)
                true
            }
            KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> {
                zoomByFactor(0.8f)
                true
            }
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> {
                resetZoomToFit()
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    private fun hitTestSelectionHandle(sel: PdfTextSelectionResult, sx: Float, sy: Float): DragHandle {
        val hitDist = 26f * density
        buildPdfToScreenMatrix(sel.pageIndex, tmpMatrix)
        var dStart = Float.MAX_VALUE
        var dStop = Float.MAX_VALUE
        sel.startPoint?.let {
            tmpPts[0] = it.x.toFloat(); tmpPts[1] = it.y.toFloat()
            tmpMatrix.mapPoints(tmpPts)
            val cx = tmpPts[0] - handleRadiusPx * 0.5f
            val cy = tmpPts[1] + handleRadiusPx * 1.1f
            dStart = hypot(sx - cx, sy - cy)
        }
        sel.stopPoint?.let {
            tmpPts[0] = it.x.toFloat(); tmpPts[1] = it.y.toFloat()
            tmpMatrix.mapPoints(tmpPts)
            val cx = tmpPts[0] + handleRadiusPx * 0.5f
            val cy = tmpPts[1] + handleRadiusPx * 1.1f
            dStop = hypot(sx - cx, sy - cy)
        }
        return when {
            dStart <= hitDist && dStart <= dStop -> DragHandle.START
            dStop <= hitDist -> DragHandle.STOP
            else -> DragHandle.NONE
        }
    }

    private fun handleLinkTap(sx: Float, sy: Float): Boolean {
        val eng = engine ?: return false
        if (!eng.supportsLinks) return false
        val hit = hitTestPagePdfPoint(sx, sy) ?: return false
        val (pageIdx, pt) = hit
        val links = eng.getCachedLinks(pageIdx) ?: return false
        val fx = pt.x.toFloat()
        val fy = pt.y.toFloat()

        // Scale hit slop from 8dp screen tolerance into PDF points so links stay accurate at 0.5x..25x.
        val sz = eng.getPageSizeSnapshot(pageIdx)
        val r = pageDocRects[pageIdx]
        val swapAxes = rotationDeg == 90 || rotationDeg == 270
        val pageScreenW = max(1f, r.width() * zoom)
        val effPdfW = max(1, if (swapAxes) sz.heightPt else sz.widthPt).toFloat()
        val slop = (8f * density * (effPdfW / pageScreenW)).coerceIn(1.5f, 18f)

        for (goto in links.gotoLinks) {
            if (goto.bounds.any { fx >= it.left - slop && fx <= it.right + slop && fy >= it.top - slop && fy <= it.bottom + slop }) {
                if (hapticEnabled) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val destPage = goto.targetPage.coerceIn(0, eng.pageCount - 1)
                val destSize = eng.getPageSizeSnapshot(destPage)
                val yFraction = goto.destinationY?.let { dy ->
                    (dy / max(1, destSize.heightPt).toFloat()).coerceIn(0f, 1f)
                }
                jumpToPage(destPage, notifyUserScroll = true, targetYFraction = yFraction)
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
        for (i in visibleCandidateRange()) {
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

    private fun startTextSelection(
        pageIndex: Int,
        startPt: Point,
        stopPt: Point,
        hapticOnSuccess: Boolean = false
    ) {
        val eng = engine ?: return
        val sc = scope ?: return
        selectionJob?.cancel()
        selectionInFlight = false
        pendingSelectionRequest = null
        selectionJob = sc.launch {
            val result = eng.selectText(pageIndex, startPt, stopPt)
            if (result != null) {
                if (hapticOnSuccess && hapticEnabled) {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
                textSelection = result
                listener?.onTextSelectionChanged(result)
                invalidate()
            }
        }
    }

    private fun requestThrottledTextSelection(pageIndex: Int, startPt: Point, stopPt: Point) {
        if (selectionInFlight) {
            pendingSelectionRequest = Triple(pageIndex, startPt, stopPt)
            return
        }
        val eng = engine ?: return
        val sc = scope ?: return
        selectionInFlight = true
        selectionJob = sc.launch {
            var next: Triple<Int, Point, Point>? = Triple(pageIndex, startPt, stopPt)
            try {
                while (next != null) {
                    val (pIdx, sPt, ePt) = next
                    pendingSelectionRequest = null
                    val result = eng.selectText(pIdx, sPt, ePt)
                    if (result != null) {
                        textSelection = result
                        listener?.onTextSelectionChanged(result)
                        invalidate()
                    }
                    next = pendingSelectionRequest
                }
            } finally {
                selectionInFlight = false
            }
        }
    }

    private fun animateZoomTo(targetZoom: Float, focusX: Float, focusY: Float) {
        if (width <= 0 || height <= 0 || pageDocRects.isEmpty()) return
        zoomAnimator?.cancel()
        scroller.forceFinished(true)
        scrollerOffsetX = 0f
        scrollerOffsetY = 0f
        zoomAnimOffsetY = 0f
        snapAnimator?.cancel()
        tileScheduleJob?.cancel()
        cancelPendingTileJobs()

        val startZoom = zoom
        val startScrollX = scrollXf
        val startScrollY = scrollYf
        // Pre-clamp end coordinates BEFORE animating so the view zooms directly to its final
        // position without sliding sideways along a viewport boundary at the end.
        val endState = PdfViewportMath.zoomAndPan(
            oldZoom = startZoom,
            requestedZoom = targetZoom,
            oldScrollX = startScrollX,
            oldScrollY = startScrollY,
            prevFocusX = focusX,
            prevFocusY = focusY,
            curFocusX = focusX,
            curFocusY = focusY,
            docWidth = docWidth,
            docHeight = docHeight,
            viewportWidth = width.toFloat(),
            viewportHeight = height.toFloat(),
            minZoom = minZoom,
            maxZoom = maxZoom,
            centerVertically = true
        )

        gestureState = GestureState.SETTLING
        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = DOUBLE_TAP_ANIM_DURATION_MS
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                zoom = startZoom + (endState.zoom - startZoom) * t
                scrollXf = startScrollX + (endState.scrollX - startScrollX) * t
                scrollYf = startScrollY + (endState.scrollY - startScrollY) * t + zoomAnimOffsetY
                clampScroll()
                postInvalidateOnAnimation()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                    zoomAnimOffsetY = 0f
                }
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    val extraY = zoomAnimOffsetY
                    zoomAnimOffsetY = 0f
                    zoom = endState.zoom
                    scrollXf = endState.scrollX
                    scrollYf = endState.scrollY + extraY
                    clampScroll()
                    gestureState = GestureState.IDLE
                    listener?.onZoomChanged(zoom, fromUserGesture = true)
                    updateCurrentPage(fromUserScroll = false)
                    if (zoom <= 1.02f && !anyVisiblePageNeedsTallTiling()) {
                        releaseAllTileBoards()
                    }
                    if (zoom <= 1.02f && !isVerticalScrollMode) {
                        snapToNearestSpread()
                    } else {
                        scheduleTileRender(debounceMs = 35L)
                    }
                    requestVisiblePages()
                    invalidate()
                }
            })
            start()
        }
    }

    private fun spreadIndexForPage(pageIndex: Int): Int {
        for (i in spreads.indices) {
            if (pageIndex in spreads[i]) return i
        }
        return 0
    }

    private fun spreadScrollX(spreadIndex: Int): Float {
        if (spreads.isEmpty() || width <= 0) return 0f
        val idx = spreadIndex.coerceIn(0, spreads.lastIndex)
        val step = width + slotGapHorizontal
        val rawX = if (zoom in 0.98f..1.02f) {
            // Preserve horizontal safe-area cutout alignment at fit-to-width zoom.
            idx * step * zoom
        } else {
            // Center the slot cleanly when zoomed out (< 1x) or zoomed in.
            val slotCenterDoc = idx * step + width * 0.5f
            slotCenterDoc * zoom - width * 0.5f
        }
        return currentScrollBounds().clampX(rawX)
    }

    private fun nearestSpreadIndex(): Int {
        if (spreads.isEmpty() || width == 0) return 0
        val step = max(1f, width + slotGapHorizontal)
        return if (zoom in 0.98f..1.02f) {
            (scrollXf / max(1f, step * zoom)).roundToInt().coerceIn(0, spreads.lastIndex)
        } else {
            val centerDocX = (scrollXf + width * 0.5f) / max(0.01f, zoom)
            ((centerDocX - width * 0.5f) / step).roundToInt().coerceIn(0, spreads.lastIndex)
        }
    }

    private fun snapToNearestSpread() {
        animateToSpread(nearestSpreadIndex(), triggerHaptic = false)
    }

    private fun animateToSpread(spreadIndex: Int, triggerHaptic: Boolean = false) {
        if (spreads.isEmpty() || width == 0) return
        val clampedIdx = spreadIndex.coerceIn(0, spreads.lastIndex)
        snapAnimator?.cancel()
        pendingSnapTargetSpread = clampedIdx
        gestureState = GestureState.SETTLING
        if (triggerHaptic && hapticEnabled) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        val targetX = spreadScrollX(clampedIdx)
        val startX = scrollXf
        val distRatio = abs(targetX - startX) / max(1f, width.toFloat())
        val durMs = (distRatio * 230f).roundToInt().coerceIn(120, 230).toLong()
        snapAnimator = ValueAnimator.ofFloat(startX, targetX).apply {
            duration = durMs
            interpolator = pagerInterpolator
            addUpdateListener {
                scrollXf = it.animatedValue as Float
                clampScroll()
                updateCurrentPage(fromUserScroll = true)
                requestVisiblePages()
                postInvalidateOnAnimation()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    pendingSnapTargetSpread = null
                    if (!cancelled) {
                        gestureState = GestureState.IDLE
                        requestVisiblePages()
                        scheduleTileRender(debounceMs = 40L)
                    }
                }
            })
            start()
        }
    }

    private fun currentScrollBounds(): PdfViewportMath.ScrollBounds =
        PdfViewportMath.computeScrollBounds(
            docWidth = docWidth,
            docHeight = docHeight,
            viewportWidth = width.toFloat(),
            viewportHeight = height.toFloat(),
            zoom = zoom,
            centerVertically = true
        )

    private fun clampScroll() {
        val bounds = currentScrollBounds()
        scrollXf = bounds.clampX(scrollXf)
        scrollYf = bounds.clampY(scrollYf)
    }

    private fun computeScrollFraction(): Float {
        val bounds = currentScrollBounds()
        return if (isVerticalScrollMode) {
            val rangeY = bounds.maxY - bounds.minY
            if (rangeY <= 0.5f) 0f else ((scrollYf - bounds.minY) / rangeY).coerceIn(0f, 1f)
        } else {
            val rangeX = bounds.maxX - bounds.minX
            if (rangeX <= 0.5f) {
                val denom = max(1, spreads.lastIndex)
                (spreadIndexForPage(currentPageIndex).toFloat() / denom).coerceIn(0f, 1f)
            } else {
                ((scrollXf - bounds.minX) / rangeX).coerceIn(0f, 1f)
            }
        }
    }

    private fun updateCurrentPage(fromUserScroll: Boolean) {
        val eng = engine ?: return
        if (pageDocRects.isEmpty() || width == 0 || height == 0) return
        val centerDocX = (scrollXf + width * 0.5f) / zoom
        val centerDocY = (scrollYf + height * 0.5f) / zoom

        val bestIdx = if (isVerticalScrollMode) {
            val approx = PdfViewportMath.findNearestVerticalPage(pageTops, pageBottoms, centerDocY)
            val start = (approx - 2).coerceAtLeast(0)
            val end = (approx + 2).coerceAtMost(pageDocRects.lastIndex)
            var chosen = approx
            var bestDy = Float.MAX_VALUE
            var bestDx = Float.MAX_VALUE
            for (i in start..end) {
                val r = pageDocRects[i]
                val dy = when {
                    centerDocY in r.top..r.bottom -> 0f
                    centerDocY < r.top -> r.top - centerDocY
                    else -> centerDocY - r.bottom
                }
                val dx = when {
                    zoom <= 1.05f -> i.toFloat() // At fit zoom, prefer left page of double-page row
                    centerDocX in r.left..r.right -> 0f
                    centerDocX < r.left -> r.left - centerDocX
                    else -> centerDocX - r.right
                }
                if (dy < bestDy || (dy == bestDy && dx < bestDx)) {
                    bestDy = dy
                    bestDx = dx
                    chosen = i
                }
            }
            chosen
        } else {
            val step = max(1f, width + slotGapHorizontal)
            val approx = (centerDocX / step).toInt().coerceIn(0, pageDocRects.lastIndex)
            val start = (approx - 1).coerceAtLeast(0)
            val end = (approx + 1).coerceAtMost(pageDocRects.lastIndex)
            var chosen = approx
            var bestDx = Float.MAX_VALUE
            for (i in start..end) {
                val dx = abs(pageDocRects[i].centerX() - centerDocX)
                if (dx < bestDx) {
                    bestDx = dx
                    chosen = i
                }
            }
            chosen
        }

        currentPageIndex = bestIdx
        listener?.onPageChanged(bestIdx, eng.pageCount, computeScrollFraction(), fromUserScroll)
    }

    private fun computeTargetPageWidth(): Int {
        if (width <= 0) return 720
        val avail = max(320f, width - pageMarginH * 2f - leftPaddingDoc - rightPaddingDoc)
        return when (displayMode) {
            PdfDisplayMode.DOUBLE_PAGE -> max(448, min(1024, (avail * 0.68f).roundToInt()))
            else -> max(480, min(1440, avail.roundToInt()))
        }
    }

    private fun collectVisiblePages(): List<Int> {
        if (pageDocRects.isEmpty() || width == 0 || height == 0) return emptyList()
        val vw = width.toFloat()
        val vh = height.toFloat()
        val result = ArrayList<Int>(4)
        for (i in visibleCandidateRange()) {
            val dr = pageDocRects[i]
            val sl = dr.left * zoom - scrollXf
            val st = dr.top * zoom - scrollYf
            val sr = dr.right * zoom - scrollXf
            val sb = dr.bottom * zoom - scrollYf
            if (sr >= -2f && sl <= vw + 2f && sb >= -2f && st <= vh + 2f) {
                result += i
            }
        }
        // Reset retry counter for pages that left viewport so transient OOMs recover cleanly.
        if (lastVisiblePages.isNotEmpty() && failedPageRetries.isNotEmpty()) {
            for (prev in lastVisiblePages) {
                if (prev !in result) {
                    failedPageRetries.remove(prev)
                }
            }
        }
        lastVisiblePages = if (result.isEmpty()) emptySet() else result.toHashSet()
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

        // During fast flings/zoom animations, do NOT waste PdfRendererThread on off-screen prefetch.
        if (gestureState == GestureState.SETTLING || gestureTracker.isScaling) {
            return null
        }

        // Priority 2: immediate neighbor row (1 page each side in single mode, 2 in double-page mode).
        val firstVis = visible.first()
        val lastVis = visible.last()
        val nearNeighbors = if (displayMode == PdfDisplayMode.DOUBLE_PAGE) {
            listOf(lastVis + 1, lastVis + 2, firstVis - 1, firstVis - 2)
        } else {
            listOf(lastVis + 1, firstVis - 1)
        }
        nearNeighbors.firstOrNull(::needsRender)?.let { return it }

        // Priority 3: second neighbor row only when idle and LRU cache comfortably has headroom.
        if (gestureState == GestureState.IDLE && eng.hasPrefetchCacheHeadroom()) {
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
                            applyLazyPageSizeUpdate(eng)
                        }

                        if (nextPage in freshVisible) {
                            postInvalidateOnAnimation()
                            if (pageNeedsTiling(nextPage, eng)) {
                                scheduleTileRender(debounceMs = 50L)
                            }
                        }
                    } else {
                        val attempts = (failedPageRetries[nextPage] ?: 0) + 1
                        failedPageRetries[nextPage] = attempts
                    }
                    continue
                }

                // Priority 4: load clickable links for visible pages ONLY when idle & bitmaps painted.
                if (gestureState == GestureState.IDLE && eng.supportsLinks) {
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

    private fun startBackgroundPageMeasurement(eng: PdfDocumentEngine, sc: CoroutineScope) {
        bgMeasureJob?.cancel()
        if (!eng.hasUnmeasuredPages()) return
        bgMeasureJob = sc.launch {
            delay(350L)
            while (engine === eng && eng.hasUnmeasuredPages()) {
                while (engine === eng && (gestureState != GestureState.IDLE || renderLoopJob?.isActive == true)) {
                    delay(180L)
                }
                if (engine !== eng) break
                val changed = eng.measureNextUnmeasuredBatch(currentPageIndex, batchSize = 12)
                if (engine !== eng) break
                if (changed && pageDocRects.isNotEmpty()) {
                    applyLazyPageSizeUpdate(eng)
                    postInvalidateOnAnimation()
                }
                delay(70L)
            }
        }
    }

    private fun applyLazyPageSizeUpdate(eng: PdfDocumentEngine) {
        if (pageDocRects.isEmpty() || width <= 0 || height <= 0) return
        val anchorIdx = currentPageIndex.coerceIn(0, pageDocRects.lastIndex)
        val anchorTopBefore = pageDocRects[anchorIdx].top
        rebuildLayout()
        if (isVerticalScrollMode && anchorIdx in pageDocRects.indices) {
            val deltaY = (pageDocRects[anchorIdx].top - anchorTopBefore) * zoom
            if (abs(deltaY) > 0.01f) {
                scrollYf += deltaY
                if (!scroller.isFinished) {
                    scrollerOffsetY += deltaY
                }
                if (zoomAnimator?.isRunning == true) {
                    zoomAnimOffsetY += deltaY
                }
            }
        }
        // Invalidate any tile board whose page dimensions changed during lazy measurement.
        val iter = tileBoards.entries.iterator()
        while (iter.hasNext()) {
            val (pIdx, board) = iter.next()
            val sz = eng.getPageSizeSnapshot(pIdx)
            if (abs(board.pageWidthPt - max(1, sz.widthPt).toFloat()) >= 0.5f ||
                abs(board.pageHeightPt - max(1, sz.heightPt).toFloat()) >= 0.5f
            ) {
                board.release()
                iter.remove()
            }
        }
        clampScroll()
        listener?.onPageChanged(currentPageIndex, eng.pageCount, computeScrollFraction(), false)
    }

    private fun pageNeedsTiling(pageIndex: Int, eng: PdfDocumentEngine): Boolean {
        if (zoom > 1.08f) return true
        if (pageIndex !in pageDocRects.indices) return false
        val baseBmp = eng.getAnyCachedPageBitmap(pageIndex) ?: pinnedPages[pageIndex]?.bitmap ?: return false
        if (baseBmp.isRecycled) return false
        val dr = pageDocRects[pageIndex]
        val swapAxes = rotationDeg == 90 || rotationDeg == 270
        val screenPdfW = (if (swapAxes) dr.height() else dr.width()) * zoom
        // Very tall pages capped by MAX_BASE_PAGE_HEIGHT have lower horizontal resolution at 1x -> tile them!
        return baseBmp.width < screenPdfW * 0.80f
    }

    private fun anyVisiblePageNeedsTallTiling(): Boolean {
        val eng = engine ?: return false
        val vis = collectVisiblePages()
        return vis.any { pageNeedsTiling(it, eng) }
    }

    private fun scheduleTileRender(debounceMs: Long = 55L) {
        tileScheduleJob?.cancel()
        val eng = engine ?: return
        val sc = scope ?: return
        if (pageDocRects.isEmpty() || width == 0 || height == 0) return
        if (gestureState == GestureState.SETTLING || gestureTracker.isScaling) return

        tileScheduleJob = sc.launch {
            if (debounceMs > 0L) delay(debounceMs)
            if (engine !== eng || width == 0 || height == 0) return@launch
            if (gestureState == GestureState.SETTLING || gestureTracker.isScaling) return@launch

            val visible = collectVisiblePages()
            if (visible.isEmpty()) {
                releaseAllTileBoards()
                return@launch
            }

            val swapAxes = rotationDeg == 90 || rotationDeg == 270
            val candidates = visible.mapNotNull { pageIdx ->
                if (!pageNeedsTiling(pageIdx, eng)) return@mapNotNull null
                val dr = pageDocRects[pageIdx]
                val sl = max(0f, dr.left * zoom - scrollXf)
                val st = max(0f, dr.top * zoom - scrollYf)
                val sr = min(width.toFloat(), dr.right * zoom - scrollXf)
                val sb = min(height.toFloat(), dr.bottom * zoom - scrollYf)
                val visW = sr - sl
                val visH = sb - st
                if (visW < 16f || visH < 16f) null else Triple(pageIdx, RectF(sl, st, sr, sb), visW * visH)
            }.sortedByDescending { it.third }.take(MAX_ACTIVE_TILE_BOARDS)

            val wantedPages = candidates.mapTo(HashSet(candidates.size * 2)) { it.first }
            val iter = tileBoards.entries.iterator()
            while (iter.hasNext()) {
                val (pIdx, board) = iter.next()
                if (pIdx !in wantedPages) {
                    board.release()
                    iter.remove()
                }
            }
            if (candidates.isEmpty()) return@launch

            val m = Matrix()
            val inv = Matrix()
            val pdfVisRect = RectF()

            for ((pageIdx, visScreen, _) in candidates) {
                val dr = pageDocRects[pageIdx]
                val sz = eng.getPageSizeSnapshot(pageIdx)
                val pw = max(1, sz.widthPt).toFloat()
                val ph = max(1, sz.heightPt).toFloat()

                val screenPageW = dr.width() * zoom
                val screenPageH = dr.height() * zoom
                val scaledPdfW = if (swapAxes) screenPageH else screenPageW
                val scaledPdfH = if (swapAxes) screenPageW else screenPageH
                val targetScale = scaledPdfW / pw

                var board = tileBoards[pageIdx]
                if (board == null || !board.matches(pw, ph, targetScale)) {
                    board?.release()
                    board = PdfPageTileBoard.create(
                        pageIndex = pageIdx,
                        pageWidthPt = pw,
                        pageHeightPt = ph,
                        screenPageWidthPx = scaledPdfW,
                        screenPageHeightPx = scaledPdfH
                    )
                    tileBoards[pageIdx] = board
                }

                buildPdfToScreenMatrix(pageIdx, m)
                if (!m.invert(inv)) continue
                inv.mapRect(pdfVisRect, visScreen)
                if (!pdfVisRect.intersect(0f, 0f, pw, ph)) continue

                val visLeftPx = (pdfVisRect.left / pw) * board.scaledPageWidthPx
                val visTopPx = (pdfVisRect.top / ph) * board.scaledPageHeightPx
                val visRightPx = (pdfVisRect.right / pw) * board.scaledPageWidthPx
                val visBottomPx = (pdfVisRect.bottom / ph) * board.scaledPageHeightPx

                board.updateVisibleRegion(
                    visLeftPx = visLeftPx,
                    visTopPx = visTopPx,
                    visRightPx = visRightPx,
                    visBottomPx = visBottomPx,
                    overscanPx = PdfViewportMath.TILE_SIZE_PX * 0.25f,
                    engine = eng,
                    scope = sc,
                    onTileReady = { postInvalidateOnAnimation() }
                )
            }
        }
    }

    private fun resolveAttrColor(attr: Int, fallback: Int): Int {
        val ta = context.obtainStyledAttributes(intArrayOf(attr))
        return try {
            ta.getColor(0, fallback)
        } finally {
            ta.recycle()
        }
    }

    companion object {
        private const val MAX_PAGE_RENDER_RETRIES = 2
        private const val MAX_ACTIVE_TILE_BOARDS = 3
        private const val DOUBLE_TAP_ANIM_DURATION_MS = 200L
        private const val INT_SCROLL_MIN = Int.MIN_VALUE / 4
        private const val INT_SCROLL_MAX = Int.MAX_VALUE / 4
    }
}
