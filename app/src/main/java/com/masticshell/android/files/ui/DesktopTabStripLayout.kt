/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.ui

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.masticshell.android.files.filelist.DesktopInteractionLogic
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Browser-style tab strip container: dynamically computes adaptive Chrome-style tab widths via
 * [AdaptiveTabLayoutManager] (zero adapter mutation during measure) and places the trailing "+"
 * button tucked ~5dp beside the last tab (preserving the 12dp bottom concave fillet unclipped)
 * while pinning it cleanly at the trailing edge with a clear gap on horizontal overflow.
 * Expects 2 visible children: child[0] = tabs RecyclerView, child[1] = new-tab button.
 */
class DesktopTabStripLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ViewGroup(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val visualGapPx = (5f * density).roundToInt()
    private val defaultMinTabWidthPx = (112f * density).roundToInt()
    private val defaultMaxTabWidthPx = (188f * density).roundToInt()
    private val compactMinTabWidthPx = (80f * density).roundToInt()
    private val compactMaxTabWidthPx = (148f * density).roundToInt()
    private var minTabWidthPx = defaultMinTabWidthPx
    private var maxTabWidthPx = defaultMaxTabWidthPx
    private val touchExpandStartPx = (2f * density).roundToInt()
    private val touchExpandEndPx = (8f * density).roundToInt()

    fun setCompactTabMode(compact: Boolean) {
        val nextMin = if (compact) compactMinTabWidthPx else defaultMinTabWidthPx
        val nextMax = if (compact) compactMaxTabWidthPx else defaultMaxTabWidthPx
        if (minTabWidthPx == nextMin && maxTabWidthPx == nextMax) return
        minTabWidthPx = nextMin
        maxTabWidthPx = nextMax
        requestLayout()
    }

    private val addButtonHitRect = Rect()
    private val lastDelegatedRect = Rect()
    private var lastDelegatedView: View? = null

    private var lastMetrics = DesktopInteractionLogic.TabStripMetrics(
        tabWidthPx = minTabWidthPx,
        tabsMaxMeasureWidthPx = 0,
        addButtonStartPx = 0,
        isOverflowing = false
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalWidth = MeasureSpec.getSize(widthMeasureSpec)
        val availWidth = (totalWidth - paddingStart - paddingEnd).coerceAtLeast(0)
        val heightSize = MeasureSpec.getSize(heightMeasureSpec)
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val availHeight = (heightSize - paddingTop - paddingBottom).coerceAtLeast(0)

        val tabsView = if (childCount > 0) getChildAt(0) else null
        val addButton = if (childCount > 1) getChildAt(1) else null

        val parentHSpec = MeasureSpec.makeMeasureSpec(
            availHeight,
            if (heightMode == MeasureSpec.UNSPECIFIED) MeasureSpec.UNSPECIFIED else MeasureSpec.AT_MOST
        )

        var btnW = 0
        var btnH = 0
        if (addButton != null && addButton.visibility != View.GONE) {
            val btnWSpec = getChildMeasureSpec(
                MeasureSpec.makeMeasureSpec(availWidth, MeasureSpec.AT_MOST),
                0,
                addButton.layoutParams.width
            )
            val btnHSpec = getChildMeasureSpec(parentHSpec, 0, addButton.layoutParams.height)
            addButton.measure(btnWSpec, btnHSpec)
            btnW = addButton.measuredWidth
            btnH = addButton.measuredHeight
        }

        var tabsH = 0
        if (tabsView != null && tabsView.visibility != View.GONE) {
            val filletPadEndPx = tabsView.paddingEnd
            val rv = tabsView as? RecyclerView
            val adaptiveLm = rv?.layoutManager as? AdaptiveTabLayoutManager
            val tabCount = rv?.adapter?.itemCount ?: 0

            val metrics = DesktopInteractionLogic.computeTabStripMetrics(
                stripContentWidthPx = availWidth,
                tabCount = tabCount,
                minTabWidthPx = minTabWidthPx,
                maxTabWidthPx = maxTabWidthPx,
                filletPadEndPx = filletPadEndPx,
                visualGapPx = visualGapPx,
                addButtonWidthPx = btnW
            )
            lastMetrics = metrics

            if (adaptiveLm != null && metrics.tabWidthPx > 0 && adaptiveLm.tabWidthPx != metrics.tabWidthPx) {
                adaptiveLm.tabWidthPx = metrics.tabWidthPx
                rv.forceLayout()
            }

            val tabsHSpec = getChildMeasureSpec(parentHSpec, 0, tabsView.layoutParams.height)
            tabsView.measure(
                MeasureSpec.makeMeasureSpec(metrics.tabsMaxMeasureWidthPx, MeasureSpec.AT_MOST),
                tabsHSpec
            )
            tabsH = tabsView.measuredHeight
        } else {
            lastMetrics = DesktopInteractionLogic.TabStripMetrics(0, 0, 0, false)
        }

        val desiredHeight = paddingTop + paddingBottom + max(tabsH, btnH)
        val finalHeight = when (heightMode) {
            MeasureSpec.EXACTLY -> heightSize
            MeasureSpec.AT_MOST -> desiredHeight.coerceAtMost(heightSize)
            else -> desiredHeight
        }
        setMeasuredDimension(totalWidth, finalHeight)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val isRtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        val width = r - l
        val height = b - t
        val contentTop = paddingTop
        val contentHeight = (height - paddingTop - paddingBottom).coerceAtLeast(0)

        val tabsView = if (childCount > 0) getChildAt(0) else null
        val addButton = if (childCount > 1) getChildAt(1) else null

        var tabsWidth = 0
        var tabsPaddingStart = 0
        var tabsPaddingEnd = 0
        if (tabsView != null && tabsView.visibility != View.GONE) {
            tabsWidth = tabsView.measuredWidth
            tabsPaddingStart = tabsView.paddingStart
            tabsPaddingEnd = tabsView.paddingEnd
            val top = contentTop + (contentHeight - tabsView.measuredHeight)
            val left = if (!isRtl) paddingStart else width - paddingStart - tabsWidth
            tabsView.layout(left, top, left + tabsWidth, top + tabsView.measuredHeight)
        }

        if (addButton != null && addButton.visibility != View.GONE) {
            val btnW = addButton.measuredWidth
            val btnH = addButton.measuredHeight
            val availWidth = (width - paddingStart - paddingEnd).coerceAtLeast(0)
            val maxStartOffset = (availWidth - btnW).coerceAtLeast(0)

            val startOffset = if (lastMetrics.isOverflowing) {
                lastMetrics.addButtonStartPx.coerceIn(0, maxStartOffset)
            } else {
                val trailingEdge = (tabsWidth - tabsPaddingEnd).coerceAtLeast(0)
                if (trailingEdge > tabsPaddingStart) {
                    (trailingEdge + visualGapPx).coerceIn(0, maxStartOffset)
                } else {
                    0
                }
            }

            // Slightly raise the circular "+" button by 1dp inside the 32dp strip so it visually
            // balances with tab labels while maximizing clearance above any trailing concave fillet.
            val top = (contentTop + (contentHeight - btnH) / 2 - (1f * density).roundToInt())
                .coerceAtLeast(contentTop)
            val left = if (!isRtl) {
                paddingStart + startOffset
            } else {
                width - paddingStart - startOffset - btnW
            }
            val right = left + btnW
            val bottom = top + btnH
            addButton.layout(left, top, right, bottom)

            // Expand "+" touch area to full strip height + trailing slack without biting into last tab's close button.
            if (!isRtl) {
                addButtonHitRect.set(
                    (left - touchExpandStartPx).coerceAtLeast(0),
                    0,
                    (right + touchExpandEndPx).coerceAtMost(width),
                    height
                )
            } else {
                addButtonHitRect.set(
                    (left - touchExpandEndPx).coerceAtLeast(0),
                    0,
                    (right + touchExpandStartPx).coerceAtMost(width),
                    height
                )
            }
            if (lastDelegatedView !== addButton || lastDelegatedRect != addButtonHitRect) {
                lastDelegatedView = addButton
                lastDelegatedRect.set(addButtonHitRect)
                touchDelegate = TouchDelegate(Rect(addButtonHitRect), addButton)
            }
        } else if (lastDelegatedView != null) {
            lastDelegatedView = null
            lastDelegatedRect.setEmpty()
            touchDelegate = null
        }
    }
}
