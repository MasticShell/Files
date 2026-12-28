/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import androidx.core.view.ViewCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Hardware-accelerated Google Drive style Material 3 right-edge fast scroller with:
 * - Immediate appearance on the very first scroll frame (never cancelled by rapid 120Hz updates)
 * - Exact Material 3 pill styling matching the bottom resume-page pill across Light, Dark, AMOLED,
 *   and Dynamic Color themes (?colorSurfaceContainerHighest, ?colorOutlineVariant, ?colorPrimary)
 * - Relative grab offset (never jumps when touching thumb edge)
 * - Android 10+ system gesture exclusion rects around the visible thumb (no accidental Back swipe)
 * - Attached clickable page badge pill ("3 / 24")
 */
class PdfFastScrollerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onScrubFraction: ((Float) -> Unit)? = null
    var onPageBadgeClick: (() -> Unit)? = null
    var hapticEnabled: Boolean = true

    private val density = resources.displayMetrics.density
    private val spScale = resources.displayMetrics.scaledDensity

    private val handleWidth = 22f * density
    private val handleHeight = 48f * density
    private val handleRadius = 24f * density
    private val gripWidth = 3f * density
    private val gripHeight = 16f * density

    private val badgeHeight = 32f * density
    private val badgePadH = 12f * density
    private val badgeGap = 8f * density
    private val borderWidth = 1f * density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val showInterpolator = DecelerateInterpolator()

    private var trackTopInset = 92f * density
    private var trackBottomInset = 96f * density
    private var trackEndInset = 0f

    private var fraction = 0f
    private var currentPage = 1
    private var totalPages = 1
    private var isDragging = false
    private var isDownOnBadge = false
    private var isShowing = false
    private var isHiding = false
    private var downX = 0f
    private var downY = 0f
    private var dragOffsetY = 0f
    private var lastHapticPage = -1

    private val handleRect = RectF()
    private val badgeRect = RectF()
    private val shadowRect = RectF()
    private val gestureExclusionRect = Rect()
    private val gestureExclusionList = listOf(gestureExclusionRect)

    private val shadowOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x12000000
        style = Paint.Style.FILL
    }
    private val shadowInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x22000000
        style = Paint.Style.FILL
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidth
    }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12.5f * spScale
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }

    private val hideRunnable = Runnable {
        if (!isDragging) {
            isShowing = false
            isHiding = true
            animate().cancel()
            animate()
                .alpha(0f)
                .translationX(12f * density)
                .setDuration(180L)
                .withEndAction {
                    isHiding = false
                    if (!isDragging && !isShowing && alpha <= 0.01f) {
                        visibility = INVISIBLE
                        updateSystemGestureExclusion()
                    }
                }
                .start()
        }
    }

    init {
        alpha = 0f
        visibility = INVISIBLE
        refreshThemeColors()
    }

    /**
     * Applies the exact same Material 3 surface/outline/accent color tokens as the bottom
     * resume-reading timer pill so the scroller stays crisp and cohesive in Light, Dark, AMOLED,
     * and Material You themes.
     */
    fun refreshThemeColors() {
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val pillFill = resolveAttrColor(
            com.google.android.material.R.attr.colorSurfaceContainerHighest,
            if (isNight) 0xFF333945.toInt() else 0xFFE6ECF5.toInt()
        )
        val strokeColor = resolveAttrColor(
            com.google.android.material.R.attr.colorOutlineVariant,
            if (isNight) 0xFF494F5C.toInt() else 0xFFC4C7C5.toInt()
        )
        val labelColor = resolveAttrColor(
            android.R.attr.textColorPrimary,
            if (isNight) 0xFFE8EAED.toInt() else 0xFF1F1F1F.toInt()
        )
        val gripColor = resolveAttrColor(
            androidx.appcompat.R.attr.colorPrimary,
            if (isNight) 0xFFA8C7FA.toInt() else 0xFF0B57D0.toInt()
        )

        handlePaint.color = pillFill
        badgePaint.color = pillFill
        borderPaint.color = strokeColor
        textPaint.color = labelColor
        gripPaint.color = gripColor
        invalidate()
    }

    fun setTrackInsets(topPx: Int, bottomPx: Int, endPx: Int = 0) {
        trackTopInset = max(topPx.toFloat(), 16f * density)
        trackBottomInset = max(bottomPx.toFloat(), 24f * density)
        trackEndInset = max(endPx.toFloat(), 0f)
        updateGeometry()
        invalidate()
    }

    fun updatePosition(scrollFraction: Float, pageOneBased: Int, pageCount: Int, show: Boolean) {
        totalPages = max(1, pageCount)
        val clampedPage = pageOneBased.coerceIn(1, totalPages)
        if (isDragging && clampedPage != lastHapticPage) {
            lastHapticPage = clampedPage
            if (hapticEnabled) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
        }
        currentPage = clampedPage
        if (!isDragging) {
            fraction = scrollFraction.coerceIn(0f, 1f)
        }
        updateGeometry()
        if (show && totalPages > 1) {
            showTemporarily()
        }
        invalidate()
    }

    fun resetAndHide() {
        removeCallbacks(hideRunnable)
        animate().cancel()
        isDragging = false
        isShowing = false
        isHiding = false
        totalPages = 1
        currentPage = 1
        fraction = 0f
        lastHapticPage = -1
        alpha = 0f
        translationX = 0f
        visibility = INVISIBLE
        updateSystemGestureExclusion()
        invalidate()
    }

    fun showTemporarily() {
        if (totalPages <= 1) return
        removeCallbacks(hideRunnable)
        // Never cancel an already-running fade-in or steady visible state on 120Hz scroll frames!
        if (visibility == VISIBLE && (isShowing || alpha >= 0.99f) && !isHiding) {
            scheduleHide()
            return
        }
        isHiding = false
        isShowing = true
        animate().cancel()
        if (visibility != VISIBLE) {
            visibility = VISIBLE
            alpha = 0.25f
            translationX = 4f * density
            updateSystemGestureExclusion()
        }
        animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(90L)
            .setInterpolator(showInterpolator)
            .withEndAction {
                isShowing = false
            }
            .start()
        scheduleHide()
    }

    private fun scheduleHide() {
        removeCallbacks(hideRunnable)
        if (!isDragging) {
            postDelayed(hideRunnable, 900L)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGeometry()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateSystemGestureExclusion()
    }

    private fun updateGeometry() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val usableH = max(1f, h - trackTopInset - trackBottomInset - handleHeight)
        val top = trackTopInset + fraction * usableH
        val right = w - trackEndInset
        val left = right - handleWidth
        // Only extend past right edge to form a flush half-pill when flush against the screen edge.
        val rightEdge = if (trackEndInset <= 0.5f) right + handleRadius * 0.5f else right
        handleRect.set(left, top, rightEdge, top + handleHeight)

        val label = "$currentPage / $totalPages"
        val textW = textPaint.measureText(label)
        val bWidth = textW + badgePadH * 2f
        val bRight = left - badgeGap
        val bTop = top + (handleHeight - badgeHeight) * 0.5f
        badgeRect.set(bRight - bWidth, bTop, bRight, bTop + badgeHeight)

        updateSystemGestureExclusion()
    }

    private fun updateSystemGestureExclusion() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (visibility == VISIBLE && totalPages > 1 && width > 0 && height > 0) {
            val pad = (12f * density).roundToInt()
            gestureExclusionRect.set(
                (handleRect.left - pad).roundToInt().coerceAtLeast(0),
                (handleRect.top - pad).roundToInt().coerceAtLeast(0),
                width,
                (handleRect.bottom + pad).roundToInt().coerceAtMost(height)
            )
            ViewCompat.setSystemGestureExclusionRects(this, gestureExclusionList)
        } else {
            ViewCompat.setSystemGestureExclusionRects(this, emptyList())
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (totalPages <= 1 || width == 0 || height == 0) return

        // Hardware-accelerated soft drop shadows + subtle rim (zero software layer allocation).
        drawSoftShadow(canvas, handleRect, handleRadius)
        canvas.drawRoundRect(handleRect, handleRadius, handleRadius, handlePaint)
        canvas.drawRoundRect(handleRect, handleRadius, handleRadius, borderPaint)

        val gripCx = (width - trackEndInset) - handleWidth * 0.48f
        val gripCy = handleRect.centerY()
        canvas.drawRoundRect(
            gripCx - gripWidth * 0.5f,
            gripCy - gripHeight * 0.5f,
            gripCx + gripWidth * 0.5f,
            gripCy + gripHeight * 0.5f,
            gripWidth * 0.5f,
            gripWidth * 0.5f,
            gripPaint
        )

        // Attached clickable page badge ("3 / 24")
        val badgeRadius = badgeHeight * 0.5f
        drawSoftShadow(canvas, badgeRect, badgeRadius)
        canvas.drawRoundRect(badgeRect, badgeRadius, badgeRadius, badgePaint)
        canvas.drawRoundRect(badgeRect, badgeRadius, badgeRadius, borderPaint)
        val label = "$currentPage / $totalPages"
        val baseline = badgeRect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f
        canvas.drawText(label, badgeRect.centerX(), baseline, textPaint)
    }

    private fun drawSoftShadow(canvas: Canvas, rect: RectF, radius: Float) {
        shadowRect.set(
            rect.left - 1f * density,
            rect.top + 1f * density,
            rect.right + 1f * density,
            rect.bottom + 3f * density
        )
        canvas.drawRoundRect(shadowRect, radius + density, radius + density, shadowOuterPaint)
        shadowRect.set(
            rect.left,
            rect.top + 0.5f * density,
            rect.right,
            rect.bottom + 1.5f * density
        )
        canvas.drawRoundRect(shadowRect, radius, radius, shadowInnerPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isDragging && !isDownOnBadge && (visibility != VISIBLE || alpha < 0.15f || totalPages <= 1)) {
            return false
        }
        val x = event.x
        val y = event.y
        val pad = 12f * density

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hitHandle = x >= handleRect.left - pad && y >= handleRect.top - pad &&
                    y <= handleRect.bottom + pad
                val hitBadge = x >= badgeRect.left - pad && x <= badgeRect.right + pad * 0.5f &&
                    y >= badgeRect.top - pad && y <= badgeRect.bottom + pad
                if (!hitHandle && !hitBadge) return false
                downX = x
                downY = y
                removeCallbacks(hideRunnable)
                isShowing = false
                isHiding = false
                animate().cancel()
                alpha = 1f
                translationX = 0f
                if (hitHandle) {
                    isDragging = true
                    isDownOnBadge = false
                    dragOffsetY = y - handleRect.centerY()
                    lastHapticPage = currentPage
                    if (hapticEnabled) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                if (hitBadge) {
                    isDownOnBadge = true
                    isDragging = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDownOnBadge && abs(y - downY) > touchSlop) {
                    isDownOnBadge = false
                    isDragging = true
                    dragOffsetY = downY - handleRect.centerY()
                    lastHapticPage = currentPage
                }
                if (isDragging) {
                    scrubToY(y - dragOffsetY)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasBadgeTap = isDownOnBadge && event.actionMasked == MotionEvent.ACTION_UP &&
                    abs(x - downX) <= touchSlop && abs(y - downY) <= touchSlop
                isDragging = false
                isDownOnBadge = false
                dragOffsetY = 0f
                parent?.requestDisallowInterceptTouchEvent(false)
                scheduleHide()
                if (wasBadgeTap) {
                    if (hapticEnabled) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onPageBadgeClick?.invoke()
                }
                return true
            }
        }
        return isDragging || isDownOnBadge
    }

    private fun scrubToY(centerY: Float) {
        val usableH = max(1f, height - trackTopInset - trackBottomInset - handleHeight)
        fraction = ((centerY - trackTopInset - handleHeight * 0.5f) / usableH).coerceIn(0f, 1f)
        updateGeometry()
        invalidate()
        onScrubFraction?.invoke(fraction)
    }

    private fun resolveAttrColor(attr: Int, fallback: Int): Int {
        val ta = context.obtainStyledAttributes(intArrayOf(attr))
        return try {
            ta.getColor(0, fallback)
        } finally {
            ta.recycle()
        }
    }
}
