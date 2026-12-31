/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.ui

import android.content.Context
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import com.masticshell.android.files.filelist.DualPaneLogic
import com.masticshell.android.files.filelist.DualPaneLogic.PaneId
import com.masticshell.android.files.filelist.DualPaneLogic.ResolvedSplitMode
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * High-performance 60/120fps dual-pane container hosting:
 *  - child[0]: Primary pane container
 *  - child[1]: Adaptive center action & resize rail ([DualPaneActionRailView])
 *  - child[2]: Secondary pane container
 *
 * Supports SINGLE, SPLIT_HORIZONTAL (side-by-side with RTL support), SPLIT_VERTICAL (stacked
 * top/bottom), and SINGLE_SWITCH (full-screen active pane switcher). Passively observes
 * ACTION_DOWN on inactive panes without consuming touches (zero dead-clicks, MAJ-9), and
 * smoothly resizes panels on rail drags with double-tap reset to 50/50.
 */
class DualPaneSplitLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ViewGroup(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val doubleTapTimeoutMs = maxOf(ViewConfiguration.getDoubleTapTimeout().toLong(), 350L)
    private val minHorizontalPanePx = (180f * density).roundToInt()
    private val minVerticalPanePx = (150f * density).roundToInt()
    private val verticalRailWidthPx = (44f * density).roundToInt()
    private val horizontalRailHeightPx = (60f * density).roundToInt()

    var splitMode: ResolvedSplitMode = ResolvedSplitMode.SINGLE
        set(value) {
            if (field == value) return
            field = value
            cancelDividerDrag()
            syncChildVisibilities()
            requestLayout()
        }

    var activePane: PaneId = PaneId.PRIMARY
        set(value) {
            if (field == value) return
            field = value
            if (splitMode == ResolvedSplitMode.SINGLE_SWITCH) {
                syncChildVisibilities()
                requestLayout()
            }
        }

    var splitRatio: Float = DualPaneLogic.DEFAULT_SPLIT_RATIO
        set(value) {
            val clamped = DualPaneLogic.clampSplitRatio(value)
            if (abs(field - clamped) < 0.0005f) return
            field = clamped
            requestLayout()
        }

    var isDividerDragging: Boolean = false
        private set

    var onPaneTouched: ((PaneId) -> Unit)? = null
    var onSplitRatioChanged: ((Float) -> Unit)? = null
    var onSplitRatioResetRequested: (() -> Unit)? = null
    var onDividerDragStateChanged: ((Boolean) -> Unit)? = null

    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var downOnRail = false
    private var downOnRailChildButton = false
    private var lastRailTapTimeMs = 0L

    private fun primaryChild(): View? = if (childCount > 0) getChildAt(0) else null
    private fun railChild(): View? = if (childCount > 1) getChildAt(1) else null
    private fun secondaryChild(): View? = if (childCount > 2) getChildAt(2) else null

    override fun onFinishInflate() {
        super.onFinishInflate()
        syncChildVisibilities()
    }

    override fun onDetachedFromWindow() {
        cancelDividerDrag()
        super.onDetachedFromWindow()
    }

    private fun syncChildVisibilities() {
        val primary = primaryChild()
        val rail = railChild()
        val secondary = secondaryChild()
        when (splitMode) {
            ResolvedSplitMode.SINGLE -> {
                primary?.visibility = View.VISIBLE
                rail?.visibility = View.GONE
                secondary?.visibility = View.GONE
            }
            ResolvedSplitMode.SPLIT_HORIZONTAL,
            ResolvedSplitMode.SPLIT_VERTICAL -> {
                primary?.visibility = View.VISIBLE
                rail?.visibility = View.VISIBLE
                secondary?.visibility = View.VISIBLE
                (rail as? DualPaneActionRailView)?.setOrientationHorizontal(
                    splitMode == ResolvedSplitMode.SPLIT_VERTICAL
                )
            }
            ResolvedSplitMode.SINGLE_SWITCH -> {
                primary?.visibility = if (activePane == PaneId.PRIMARY) View.VISIBLE else View.GONE
                rail?.visibility = View.GONE
                secondary?.visibility = if (activePane == PaneId.SECONDARY) View.VISIBLE else View.GONE
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val contentW = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val contentH = (height - paddingTop - paddingBottom).coerceAtLeast(0)

        val primary = primaryChild()
        val rail = railChild()
        val secondary = secondaryChild()

        when (splitMode) {
            ResolvedSplitMode.SINGLE -> {
                measureExact(primary, contentW, contentH)
            }
            ResolvedSplitMode.SINGLE_SWITCH -> {
                val visible = if (activePane == PaneId.PRIMARY) primary else secondary
                measureExact(visible, contentW, contentH)
            }
            ResolvedSplitMode.SPLIT_HORIZONTAL -> {
                val railW = verticalRailWidthPx.coerceAtMost(contentW)
                val (p1W, p2W) = DualPaneLogic.computeSplitSizesPx(
                    totalPx = contentW,
                    dividerPx = railW,
                    splitRatio = splitRatio,
                    minPanePx = minHorizontalPanePx
                )
                measureExact(primary, p1W, contentH)
                measureExact(rail, railW, contentH)
                measureExact(secondary, p2W, contentH)
            }
            ResolvedSplitMode.SPLIT_VERTICAL -> {
                val railH = horizontalRailHeightPx.coerceAtMost(contentH)
                val (p1H, p2H) = DualPaneLogic.computeSplitSizesPx(
                    totalPx = contentH,
                    dividerPx = railH,
                    splitRatio = splitRatio,
                    minPanePx = minVerticalPanePx
                )
                measureExact(primary, contentW, p1H)
                measureExact(rail, contentW, railH)
                measureExact(secondary, contentW, p2H)
            }
        }
        setMeasuredDimension(width, height)
    }

    private fun measureExact(child: View?, w: Int, h: Int) {
        if (child == null || child.visibility == View.GONE) return
        child.measure(
            MeasureSpec.makeMeasureSpec(w.coerceAtLeast(0), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h.coerceAtLeast(0), MeasureSpec.EXACTLY)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val left = paddingLeft
        val top = paddingTop
        val right = (r - l) - paddingRight
        val bottom = (b - t) - paddingBottom

        val primary = primaryChild()
        val rail = railChild()
        val secondary = secondaryChild()

        when (splitMode) {
            ResolvedSplitMode.SINGLE -> {
                layoutView(primary, left, top)
            }
            ResolvedSplitMode.SINGLE_SWITCH -> {
                val visible = if (activePane == PaneId.PRIMARY) primary else secondary
                layoutView(visible, left, top)
            }
            ResolvedSplitMode.SPLIT_HORIZONTAL -> {
                val isRtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
                if (!isRtl) {
                    var x = left
                    x = layoutViewH(primary, x, top)
                    x = layoutViewH(rail, x, top)
                    layoutViewH(secondary, x, top)
                } else {
                    var x = right
                    x = layoutViewHRtl(primary, x, top)
                    x = layoutViewHRtl(rail, x, top)
                    layoutViewHRtl(secondary, x, top)
                }
            }
            ResolvedSplitMode.SPLIT_VERTICAL -> {
                var y = top
                y = layoutViewV(primary, left, y)
                y = layoutViewV(rail, left, y)
                layoutViewV(secondary, left, y)
            }
        }
    }

    private fun layoutView(v: View?, x: Int, y: Int) {
        if (v == null || v.visibility == View.GONE) return
        v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
    }

    private fun layoutViewH(v: View?, x: Int, y: Int): Int {
        if (v == null || v.visibility == View.GONE) return x
        v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        return x + v.measuredWidth
    }

    private fun layoutViewHRtl(v: View?, rightEdge: Int, y: Int): Int {
        if (v == null || v.visibility == View.GONE) return rightEdge
        val x = rightEdge - v.measuredWidth
        v.layout(x, y, rightEdge, y + v.measuredHeight)
        return x
    }

    private fun layoutViewV(v: View?, x: Int, y: Int): Int {
        if (v == null || v.visibility == View.GONE) return y
        v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        return y + v.measuredHeight
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            if (splitMode == ResolvedSplitMode.SPLIT_HORIZONTAL ||
                splitMode == ResolvedSplitMode.SPLIT_VERTICAL
            ) {
                val p = primaryChild()
                val s = secondaryChild()
                val r = railChild()
                val x = ev.x
                val y = ev.y
                when {
                    isPointInside(p, x, y) -> {
                        downOnRail = false
                        onPaneTouched?.invoke(PaneId.PRIMARY)
                        return false
                    }
                    isPointInside(s, x, y) -> {
                        downOnRail = false
                        onPaneTouched?.invoke(PaneId.SECONDARY)
                        return false
                    }
                    isPointInside(r, x, y) -> {
                        activePointerId = ev.getPointerId(0)
                        downX = x
                        downY = y
                        downOnRail = true
                        downOnRailChildButton = (r as? DualPaneActionRailView)
                            ?.isPointOverInteractiveButton(x - r.left, y - r.top) == true
                        // Prevent FullDraggableContainer on phones from stealing horizontal rail gestures.
                        if (splitMode == ResolvedSplitMode.SPLIT_HORIZONTAL) {
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        return false
                    }
                    else -> {
                        downOnRail = false
                        return false
                    }
                }
            }
            return false
        }

        if (!downOnRail) return false

        when (action) {
            MotionEvent.ACTION_MOVE -> {
                val idx = ev.findPointerIndex(activePointerId)
                if (idx < 0) return false
                val dx = abs(ev.getX(idx) - downX)
                val dy = abs(ev.getY(idx) - downY)
                val movedAlongSplitAxis = when (splitMode) {
                    ResolvedSplitMode.SPLIT_HORIZONTAL -> dx > touchSlop && dx >= dy
                    ResolvedSplitMode.SPLIT_VERTICAL -> dy > touchSlop && dy >= dx
                    else -> false
                }
                if (movedAlongSplitAxis) {
                    beginDividerDrag()
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!isDividerDragging && !downOnRailChildButton) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastRailTapTimeMs <= doubleTapTimeoutMs) {
                        lastRailTapTimeMs = 0L
                        onSplitRatioResetRequested?.invoke()
                    } else {
                        lastRailTapTimeMs = now
                    }
                }
                downOnRail = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
            MotionEvent.ACTION_CANCEL -> {
                downOnRail = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
        return isDividerDragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isDividerDragging && !downOnRail) {
            return super.onTouchEvent(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                if (!isDividerDragging) {
                    val moved = when (splitMode) {
                        ResolvedSplitMode.SPLIT_HORIZONTAL -> abs(x - downX) > touchSlop
                        ResolvedSplitMode.SPLIT_VERTICAL -> abs(y - downY) > touchSlop
                        else -> false
                    }
                    if (moved) beginDividerDrag()
                }
                if (isDividerDragging) {
                    updateRatioFromPointer(x, y)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasDragging = isDividerDragging
                if (!wasDragging && event.actionMasked == MotionEvent.ACTION_UP && !downOnRailChildButton) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastRailTapTimeMs <= doubleTapTimeoutMs) {
                        lastRailTapTimeMs = 0L
                        onSplitRatioResetRequested?.invoke()
                    } else {
                        lastRailTapTimeMs = now
                    }
                }
                endDividerDrag()
                return true
            }
        }
        return true
    }

    private fun beginDividerDrag() {
        if (isDividerDragging) return
        isDividerDragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        onDividerDragStateChanged?.invoke(true)
    }

    private fun endDividerDrag() {
        val wasDragging = isDividerDragging
        isDividerDragging = false
        downOnRail = false
        downOnRailChildButton = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        if (wasDragging) {
            onDividerDragStateChanged?.invoke(false)
        }
    }

    private fun cancelDividerDrag() {
        if (isDividerDragging) {
            endDividerDrag()
        } else {
            downOnRail = false
            downOnRailChildButton = false
            activePointerId = MotionEvent.INVALID_POINTER_ID
        }
    }

    private fun updateRatioFromPointer(x: Float, y: Float) {
        val ratio = when (splitMode) {
            ResolvedSplitMode.SPLIT_HORIZONTAL -> {
                val contentW = (width - paddingLeft - paddingRight).coerceAtLeast(1)
                val relX = (x - paddingLeft).coerceIn(0f, contentW.toFloat())
                val raw = relX / contentW.toFloat()
                if (layoutDirection == View.LAYOUT_DIRECTION_RTL) 1f - raw else raw
            }
            ResolvedSplitMode.SPLIT_VERTICAL -> {
                val contentH = (height - paddingTop - paddingBottom).coerceAtLeast(1)
                val relY = (y - paddingTop).coerceIn(0f, contentH.toFloat())
                relY / contentH.toFloat()
            }
            else -> return
        }
        val clamped = DualPaneLogic.clampSplitRatio(ratio)
        if (abs(clamped - splitRatio) >= 0.002f) {
            splitRatio = clamped
            onSplitRatioChanged?.invoke(clamped)
        }
    }

    fun paneAtScreenPoint(rawX: Float, rawY: Float): PaneId? {
        val loc = IntArray(2)
        val p = primaryChild()
        if (p != null && p.visibility == View.VISIBLE) {
            p.getLocationOnScreen(loc)
            if (rawX >= loc[0] && rawX <= loc[0] + p.width &&
                rawY >= loc[1] && rawY <= loc[1] + p.height
            ) {
                return PaneId.PRIMARY
            }
        }
        val s = secondaryChild()
        if (s != null && s.visibility == View.VISIBLE) {
            s.getLocationOnScreen(loc)
            if (rawX >= loc[0] && rawX <= loc[0] + s.width &&
                rawY >= loc[1] && rawY <= loc[1] + s.height
            ) {
                return PaneId.SECONDARY
            }
        }
        return null
    }

    private fun isPointInside(v: View?, x: Float, y: Float): Boolean {
        if (v == null || v.visibility != View.VISIBLE) return false
        return x >= v.left && x <= v.right && y >= v.top && y <= v.bottom
    }
}
