/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.annotation.ColorInt
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Floating MD3 rounded right-pane card on w720dp+ with API 23-36 safe mixed-corner clipping
 * (via Canvas.clipPath instead of ViewOutlineProvider.setPath which fails to clip on API 23-32)
 * and a continuous 1dp perimeter stroke interrupted strictly along [gapStartPx, gapEndPx] where
 * the active Chrome tab merges into the card.
 */
class DesktopContentCardLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    val cornerRadiusPx: Float = 16f * density
    private val defaultStrokeWidthPx: Int = max(1, (1f * density + 0.5f).toInt())
    private val activeStrokeWidthPx: Int = max(defaultStrokeWidthPx, (1.5f * density + 0.5f).toInt())
    var strokeWidthPx: Int = defaultStrokeWidthPx
        private set

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx.toFloat()
        strokeCap = Paint.Cap.BUTT
        strokeJoin = Paint.Join.ROUND
        color = Color.GRAY
    }

    private val clipPath = Path()
    private val borderPath = Path()
    private val tempRect = RectF()
    private val arcRect = RectF()

    private var hasCutout: Boolean = false
    private var topLeftRadiusPx: Float = cornerRadiusPx
    private var topRightRadiusPx: Float = cornerRadiusPx
    private var gapStartPx: Float = 0f
    private var gapEndPx: Float = 0f
    private var pathsDirty: Boolean = true

    init {
        setWillNotDraw(false)
    }

    fun setCardColors(@ColorInt surfaceColor: Int, @ColorInt borderColor: Int) {
        if (fillPaint.color == surfaceColor && borderPaint.color == borderColor) return
        fillPaint.color = surfaceColor
        borderPaint.color = borderColor
        invalidate()
    }

    /**
     * Updates active-pane border emphasis (1.5dp primary accent vs 1dp neutral hairline).
     * Callers synchronize [ChromeTabStripDecoration.setActiveBorderStyle] + topMargin in lockstep
     * so the concave Chrome tab fillet joint never shows a step or color seam (MAJ-5).
     */
    fun setActiveBorderStyle(active: Boolean, @ColorInt borderColor: Int): Boolean {
        val nextWidth = if (active) activeStrokeWidthPx else defaultStrokeWidthPx
        if (borderPaint.color == borderColor && strokeWidthPx == nextWidth) return false
        borderPaint.color = borderColor
        strokeWidthPx = nextWidth
        borderPaint.strokeWidth = nextWidth.toFloat()
        pathsDirty = true
        invalidate()
        return true
    }

    fun setActiveTabCutout(
        hasCutout: Boolean,
        topLeftRadiusPx: Float,
        topRightRadiusPx: Float,
        gapStartPx: Float,
        gapEndPx: Float
    ) {
        val clampedTL = topLeftRadiusPx.coerceIn(0f, cornerRadiusPx)
        val clampedTR = topRightRadiusPx.coerceIn(0f, cornerRadiusPx)
        if (this.hasCutout == hasCutout &&
            abs(this.topLeftRadiusPx - clampedTL) < 0.25f &&
            abs(this.topRightRadiusPx - clampedTR) < 0.25f &&
            abs(this.gapStartPx - gapStartPx) < 0.25f &&
            abs(this.gapEndPx - gapEndPx) < 0.25f
        ) {
            return
        }
        this.hasCutout = hasCutout
        this.topLeftRadiusPx = clampedTL
        this.topRightRadiusPx = clampedTR
        this.gapStartPx = gapStartPx
        this.gapEndPx = gapEndPx
        pathsDirty = true
        invalidate()
    }

    fun clearActiveTabCutout() {
        setActiveTabCutout(
            hasCutout = false,
            topLeftRadiusPx = cornerRadiusPx,
            topRightRadiusPx = cornerRadiusPx,
            gapStartPx = 0f,
            gapEndPx = 0f
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        pathsDirty = true
    }

    private fun rebuildPathsIfNeeded() {
        if (!pathsDirty) return
        pathsDirty = false
        clipPath.reset()
        borderPath.reset()

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val maxR = min(w / 2f, h / 2f)
        val cTL = if (hasCutout) topLeftRadiusPx.coerceAtMost(maxR) else cornerRadiusPx.coerceAtMost(maxR)
        val cTR = if (hasCutout) topRightRadiusPx.coerceAtMost(maxR) else cornerRadiusPx.coerceAtMost(maxR)
        val cBR = cornerRadiusPx.coerceAtMost(maxR)
        val cBL = cornerRadiusPx.coerceAtMost(maxR)

        tempRect.set(0f, 0f, w, h)
        clipPath.addRoundRect(
            tempRect,
            floatArrayOf(cTL, cTL, cTR, cTR, cBR, cBR, cBL, cBL),
            Path.Direction.CW
        )

        val hs = strokeWidthPx / 2f
        val left = hs
        val top = hs
        val right = (w - hs).coerceAtLeast(left)
        val bottom = (h - hs).coerceAtLeast(top)
        val innerMaxR = min((right - left) / 2f, (bottom - top) / 2f).coerceAtLeast(0f)

        val rTL = (cTL - hs).coerceIn(0f, innerMaxR)
        val rTR = (cTR - hs).coerceIn(0f, innerMaxR)
        val rBR = (cBR - hs).coerceIn(0f, innerMaxR)
        val rBL = (cBL - hs).coerceIn(0f, innerMaxR)

        if (!hasCutout || gapEndPx <= gapStartPx) {
            tempRect.set(left, top, right, bottom)
            borderPath.addRoundRect(
                tempRect,
                floatArrayOf(rTL, rTL, rTR, rTR, rBR, rBR, rBL, rBL),
                Path.Direction.CW
            )
            return
        }

        val cutStart = if (cTL <= 0.5f) {
            left
        } else {
            gapStartPx.coerceIn(left + rTL, right - rTR)
        }
        val cutEnd = if (cTR <= 0.5f) {
            right
        } else {
            gapEndPx.coerceIn(cutStart, right - rTR)
        }

        // Start clockwise at the trailing edge of the active-tab cutout on the top border
        borderPath.moveTo(cutEnd, top)
        if (right - rTR > cutEnd) {
            borderPath.lineTo(right - rTR, top)
        }
        if (rTR > 0.25f) {
            arcRect.set(right - 2f * rTR, top, right, top + 2f * rTR)
            borderPath.arcTo(arcRect, -90f, 90f, false)
        }
        borderPath.lineTo(right, bottom - rBR)
        if (rBR > 0.25f) {
            arcRect.set(right - 2f * rBR, bottom - 2f * rBR, right, bottom)
            borderPath.arcTo(arcRect, 0f, 90f, false)
        }
        borderPath.lineTo(left + rBL, bottom)
        if (rBL > 0.25f) {
            arcRect.set(left, bottom - 2f * rBL, left + 2f * rBL, bottom)
            borderPath.arcTo(arcRect, 90f, 90f, false)
        }
        borderPath.lineTo(left, top + rTL)
        if (rTL > 0.25f) {
            arcRect.set(left, top, left + 2f * rTL, top + 2f * rTL)
            borderPath.arcTo(arcRect, 180f, 90f, false)
        }
        if (cutStart > left + rTL) {
            borderPath.lineTo(cutStart, top)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        rebuildPathsIfNeeded()
        if (width <= 0 || height <= 0) {
            super.dispatchDraw(canvas)
            return
        }
        canvas.drawPath(clipPath, fillPaint)
        val saveCount = canvas.save()
        canvas.clipPath(clipPath)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(saveCount)
        canvas.drawPath(borderPath, borderPaint)
    }
}
