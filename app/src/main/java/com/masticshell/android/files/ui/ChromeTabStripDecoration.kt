/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import com.masticshell.android.files.filelist.DesktopChromeColors
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the sculpted Chrome-style desktop tab strip beneath item views:
 * - Subtle 1dp x 16dp vertical separators between adjacent inactive, non-hovered tabs.
 * - Sculpted active tab surface with 12dp top corners, inverted 12dp concave bottom fillets,
 *   and continuous 1dp perimeter stroke (never drawn across the bottom edge).
 *
 * Also computes exact physical left/right cutout coordinates and corner radii so
 * [DesktopContentCardLayout] interrupts its top border to the exact subpixel.
 */
class ChromeTabStripDecoration(
    context: Context,
    colors: DesktopChromeColors,
    private val cardWidthProvider: () -> Int,
    private val rvOffsetInCardProvider: () -> Int,
    private val onCutoutChanged: (
        hasCutout: Boolean,
        topLeftRadiusPx: Float,
        topRightRadiusPx: Float,
        gapStartPx: Float,
        gapEndPx: Float
    ) -> Unit
) : RecyclerView.ItemDecoration() {

    private val density = context.resources.displayMetrics.density
    private val defaultStrokeWidthPx = max(1, (1f * density + 0.5f).toInt())
    private val activeStrokeWidthPx = max(defaultStrokeWidthPx, (1.5f * density + 0.5f).toInt())
    private var strokeWidthPx = defaultStrokeWidthPx
    private val topRadiusPx = 12f * density
    private val filletRadiusPx = 12f * density
    private val cardCornerPx = 16f * density
    private val separatorWidthPx = max(1f, 1f * density)
    private val separatorHeightPx = 16f * density

    private val activeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val activeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx.toFloat()
        strokeCap = Paint.Cap.BUTT
        strokeJoin = Paint.Join.ROUND
    }
    private val separatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val fillPath = Path()
    private val strokePath = Path()
    private val arcRect = RectF()

    var activePosition: Int = RecyclerView.NO_POSITION
    var hoveredPosition: Int = RecyclerView.NO_POSITION

    init {
        updateColors(colors)
    }

    fun updateColors(colors: DesktopChromeColors) {
        activeFillPaint.color = colors.cardSurface
        activeBorderPaint.color = colors.cardBorder
        separatorPaint.color = colors.inactiveTabSeparator
    }

    fun setActiveBorderStyle(active: Boolean, @androidx.annotation.ColorInt borderColor: Int) {
        val nextWidth = if (active) activeStrokeWidthPx else defaultStrokeWidthPx
        if (activeBorderPaint.color == borderColor && strokeWidthPx == nextWidth) return
        activeBorderPaint.color = borderColor
        strokeWidthPx = nextWidth
        activeBorderPaint.strokeWidth = nextWidth.toFloat()
    }

    /**
     * Recomputes the active tab's cutout geometry against [DesktopContentCardLayout] outside of
     * onDraw (for example after submitList commits, scroll, or layout changes).
     */
    fun syncCutout(parent: RecyclerView) {
        val g = computeActiveGeometry(parent)
        if (g == null) {
            onCutoutChanged(false, cardCornerPx, cardCornerPx, 0f, 0f)
        } else {
            onCutoutChanged(true, g.topLeftRadius, g.topRightRadius, g.gapStartInCard, g.gapEndInCard)
        }
    }

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val itemCount = parent.adapter?.itemCount ?: 0
        if (itemCount <= 0) {
            onCutoutChanged(false, cardCornerPx, cardCornerPx, 0f, 0f)
            return
        }

        drawInactiveSeparators(canvas, parent, itemCount)

        val g = computeActiveGeometry(parent)
        if (g == null) {
            onCutoutChanged(false, cardCornerPx, cardCornerPx, 0f, 0f)
            return
        }

        onCutoutChanged(true, g.topLeftRadius, g.topRightRadius, g.gapStartInCard, g.gapEndInCard)
        drawActiveTab(canvas, parent.height.toFloat(), parent.width.toFloat(), g)
    }

    private fun drawInactiveSeparators(canvas: Canvas, parent: RecyclerView, itemCount: Int) {
        val isRtl = parent.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val h = parent.height.toFloat()
        val sepTop = (h - separatorHeightPx) / 2f
        val sepBottom = sepTop + separatorHeightPx
        val halfSep = separatorWidthPx / 2f

        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val pos = parent.getChildAdapterPosition(child)
            if (pos == RecyclerView.NO_POSITION || pos >= itemCount - 1) continue
            if (pos == activePosition || pos + 1 == activePosition) continue
            if (pos == hoveredPosition || pos + 1 == hoveredPosition) continue

            val edgeX = if (!isRtl) child.right.toFloat() else child.left.toFloat()
            if (edgeX <= 0f || edgeX >= parent.width.toFloat()) continue
            canvas.drawRect(edgeX - halfSep, sepTop, edgeX + halfSep, sepBottom, separatorPaint)
        }
    }

    private fun drawActiveTab(canvas: Canvas, h: Float, rvW: Float, g: ActiveTabGeometry) {
        val hs = strokeWidthPx / 2f
        val topY = hs
        val botY = (h - hs).coerceAtLeast(topY)
        val xL = g.visLeftInRv
        val xR = g.visRightInRv
        val tabW = (xR - xL).coerceAtLeast(0f)
        if (tabW <= strokeWidthPx) return

        val omitLeftWall = g.clippedLeft && g.topLeftRadius > 0.5f
        val omitRightWall = g.clippedRight && g.topRightRadius > 0.5f

        val maxTopR = min(tabW / 2f - hs, (botY - topY) / 2f).coerceAtLeast(0f)
        val rTL = if (g.clippedLeft) 0f else min(topRadiusPx, maxTopR)
        val rTR = if (g.clippedRight) 0f else min(topRadiusPx, maxTopR)
        val effectiveLf = if (!omitLeftWall && g.leftFillet > 0.25f) g.leftFillet else 0f
        val effectiveRf = if (!omitRightWall && g.rightFillet > 0.25f) g.rightFillet else 0f

        val leftStrokeX = xL + hs
        val rightStrokeX = xR - hs
        val fillLeftX = if (omitLeftWall) xL else leftStrokeX
        val fillRightX = if (omitRightWall) xR else rightStrokeX

        // 1. Clean closed fill path (zero 1px bleed over card border; full coverage up to clipped xL/xR)
        fillPath.reset()
        if (effectiveLf > 0f) {
            fillPath.moveTo(leftStrokeX - effectiveLf, h)
            fillPath.lineTo(leftStrokeX - effectiveLf, botY)
            arcRect.set(
                leftStrokeX - 2f * effectiveLf,
                botY - 2f * effectiveLf,
                leftStrokeX,
                botY
            )
            fillPath.arcTo(arcRect, 90f, -90f, false)
        } else {
            fillPath.moveTo(fillLeftX, h)
        }
        if (!omitLeftWall && rTL > 0.25f) {
            fillPath.lineTo(leftStrokeX, topY + rTL)
            arcRect.set(leftStrokeX, topY, leftStrokeX + 2f * rTL, topY + 2f * rTL)
            fillPath.arcTo(arcRect, 180f, 90f, false)
        } else {
            fillPath.lineTo(fillLeftX, topY)
        }
        if (!omitRightWall && rTR > 0.25f) {
            fillPath.lineTo(rightStrokeX - rTR, topY)
            arcRect.set(rightStrokeX - 2f * rTR, topY, rightStrokeX, topY + 2f * rTR)
            fillPath.arcTo(arcRect, 270f, 90f, false)
        } else {
            fillPath.lineTo(fillRightX, topY)
        }
        if (effectiveRf > 0f) {
            fillPath.lineTo(rightStrokeX, botY - effectiveRf)
            arcRect.set(
                rightStrokeX,
                botY - 2f * effectiveRf,
                rightStrokeX + 2f * effectiveRf,
                botY
            )
            fillPath.arcTo(arcRect, 180f, -90f, false)
            fillPath.lineTo(rightStrokeX + effectiveRf, h)
        } else {
            fillPath.lineTo(fillRightX, h)
        }
        fillPath.close()

        // 2. Continuous opaque stroke path with 1px joint overlap & open clipped trailing wall
        strokePath.reset()
        if (omitLeftWall) {
            strokePath.moveTo(xL, topY)
        } else {
            if (effectiveLf > 0f) {
                val extL = max(0f, leftStrokeX - effectiveLf - 1f)
                strokePath.moveTo(extL, botY)
                if (extL < leftStrokeX - effectiveLf) {
                    strokePath.lineTo(leftStrokeX - effectiveLf, botY)
                }
                arcRect.set(
                    leftStrokeX - 2f * effectiveLf,
                    botY - 2f * effectiveLf,
                    leftStrokeX,
                    botY
                )
                strokePath.arcTo(arcRect, 90f, -90f, false)
            } else {
                strokePath.moveTo(leftStrokeX, h)
            }
            if (rTL > 0.25f) {
                strokePath.lineTo(leftStrokeX, topY + rTL)
                arcRect.set(leftStrokeX, topY, leftStrokeX + 2f * rTL, topY + 2f * rTL)
                strokePath.arcTo(arcRect, 180f, 90f, false)
            } else {
                strokePath.lineTo(leftStrokeX, topY)
            }
        }

        if (omitRightWall) {
            strokePath.lineTo(xR, topY)
        } else {
            if (rTR > 0.25f) {
                strokePath.lineTo(rightStrokeX - rTR, topY)
                arcRect.set(rightStrokeX - 2f * rTR, topY, rightStrokeX, topY + 2f * rTR)
                strokePath.arcTo(arcRect, 270f, 90f, false)
            } else {
                strokePath.lineTo(rightStrokeX, topY)
            }
            if (effectiveRf > 0f) {
                strokePath.lineTo(rightStrokeX, botY - effectiveRf)
                arcRect.set(
                    rightStrokeX,
                    botY - 2f * effectiveRf,
                    rightStrokeX + 2f * effectiveRf,
                    botY
                )
                strokePath.arcTo(arcRect, 180f, -90f, false)
                val extR = min(rvW, rightStrokeX + effectiveRf + 1f)
                if (extR > rightStrokeX + effectiveRf) {
                    strokePath.lineTo(extR, botY)
                }
            } else {
                strokePath.lineTo(rightStrokeX, h)
            }
        }

        canvas.drawPath(fillPath, activeFillPaint)
        canvas.drawPath(strokePath, activeBorderPaint)
    }

    private fun computeActiveGeometry(parent: RecyclerView): ActiveTabGeometry? {
        if (activePosition == RecyclerView.NO_POSITION) return null
        val holder = parent.findViewHolderForAdapterPosition(activePosition) ?: return null
        val view = holder.itemView
        val rvW = parent.width.toFloat()
        if (rvW <= 0f) return null

        val rawLeft = view.left.toFloat()
        val rawRight = view.right.toFloat()
        if (rawRight <= 0f || rawLeft >= rvW) return null

        val hs = strokeWidthPx / 2f
        val rvOffsetX = rvOffsetInCardProvider().toFloat()
        val cardW = cardWidthProvider().toFloat().coerceAtLeast(rvOffsetX + rvW)

        val visLeftInRv = rawLeft.coerceAtLeast(0f)
        val visRightInRv = rawRight.coerceAtMost(rvW)
        if (visRightInRv - visLeftInRv <= strokeWidthPx) return null

        val visLeftInCard = rvOffsetX + visLeftInRv
        val visRightInCard = rvOffsetX + visRightInRv

        val clippedLeft = rawLeft < -0.5f
        val clippedRight = rawRight > rvW + 0.5f

        val topLeftRadius: Float
        val leftFillet: Float
        val gapStartInCard: Float
        when {
            visLeftInCard <= 1f -> {
                topLeftRadius = 0f
                leftFillet = 0f
                gapStartInCard = hs
            }
            visLeftInCard < cardCornerPx -> {
                topLeftRadius = visLeftInCard
                leftFillet = 0f
                gapStartInCard = visLeftInCard + hs
            }
            else -> {
                topLeftRadius = cardCornerPx
                val maxFromCorner = (visLeftInCard + hs - cardCornerPx).coerceAtLeast(0f)
                val maxFromRvStart = visLeftInRv.coerceAtLeast(0f)
                leftFillet = min(maxFromCorner, maxFromRvStart).coerceIn(0f, filletRadiusPx)
                gapStartInCard = visLeftInCard + hs - leftFillet
            }
        }

        val distFromCardRight = cardW - visRightInCard
        val distFromRvRight = rvW - visRightInRv
        val topRightRadius: Float
        val rightFillet: Float
        val gapEndInCard: Float
        when {
            distFromCardRight <= 1f -> {
                topRightRadius = 0f
                rightFillet = 0f
                gapEndInCard = cardW - hs
            }
            distFromCardRight < cardCornerPx -> {
                topRightRadius = distFromCardRight
                rightFillet = 0f
                gapEndInCard = visRightInCard - hs
            }
            else -> {
                topRightRadius = cardCornerPx
                val maxFromCorner = (distFromCardRight + hs - cardCornerPx).coerceAtLeast(0f)
                val maxFromRvEnd = distFromRvRight.coerceAtLeast(0f)
                rightFillet = min(maxFromCorner, maxFromRvEnd).coerceIn(0f, filletRadiusPx)
                gapEndInCard = visRightInCard - hs + rightFillet
            }
        }

        return ActiveTabGeometry(
            visLeftInRv = visLeftInRv,
            visRightInRv = visRightInRv,
            clippedLeft = clippedLeft,
            clippedRight = clippedRight,
            leftFillet = leftFillet,
            rightFillet = rightFillet,
            topLeftRadius = topLeftRadius,
            topRightRadius = topRightRadius,
            gapStartInCard = gapStartInCard,
            gapEndInCard = gapEndInCard
        )
    }

    private data class ActiveTabGeometry(
        val visLeftInRv: Float,
        val visRightInRv: Float,
        val clippedLeft: Boolean,
        val clippedRight: Boolean,
        val leftFillet: Float,
        val rightFillet: Float,
        val topLeftRadius: Float,
        val topRightRadius: Float,
        val gapStartInCard: Float,
        val gapEndInCard: Float
    )
}
