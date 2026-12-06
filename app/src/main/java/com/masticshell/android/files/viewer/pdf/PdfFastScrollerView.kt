/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.max

/**
 * Google Drive style Material 3 right-edge fast scroller with the clickable page badge pill
 * ("3 / 24") attached directly to the left of the scrubber handle.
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
    private val handleMarginEnd = 0f
    private val gripWidth = 3f * density
    private val gripHeight = 16f * density

    private val badgeHeight = 32f * density
    private val badgePadH = 12f * density
    private val badgeGap = 8f * density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var trackTopInset = 84f * density
    private var trackBottomInset = 96f * density

    private var fraction = 0f
    private var currentPage = 1
    private var totalPages = 1
    private var isDragging = false
    private var isDownOnBadge = false
    private var downX = 0f
    private var downY = 0f
    private var lastHapticPage = -1

    private val handleRect = RectF()
    private val badgeRect = RectF()

    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = resolveAttrColor(com.google.android.material.R.attr.colorSecondaryContainer, 0xFFC2E7FF.toInt())
        setShadowLayer(4f * density, 0f, 1.5f * density, 0x33000000)
    }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = resolveAttrColor(com.google.android.material.R.attr.colorOnSecondaryContainer, 0xFF001D35.toInt())
        alpha = 180
    }
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = resolveAttrColor(com.google.android.material.R.attr.colorSecondaryContainer, 0xFFC2E7FF.toInt())
        setShadowLayer(4f * density, 0f, 1.5f * density, 0x33000000)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = resolveAttrColor(com.google.android.material.R.attr.colorOnSecondaryContainer, 0xFF001D35.toInt())
        textSize = 12.5f * spScale
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }

    private val hideRunnable = Runnable {
        if (!isDragging) {
            animate()
                .alpha(0f)
                .translationX(12f * density)
                .setDuration(220L)
                .withEndAction {
                    if (!isDragging && alpha == 0f) {
                        visibility = INVISIBLE
                    }
                }
                .start()
        }
    }

    init {
        alpha = 0f
        visibility = INVISIBLE
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    fun setTrackInsets(topPx: Int, bottomPx: Int) {
        trackTopInset = max(topPx.toFloat(), 16f * density)
        trackBottomInset = max(bottomPx.toFloat(), 24f * density)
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

    fun showTemporarily() {
        if (totalPages <= 1) return
        removeCallbacks(hideRunnable)
        animate().cancel()
        if (visibility != VISIBLE) {
            visibility = VISIBLE
            translationX = 8f * density
        }
        animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(150L)
            .start()
        scheduleHide()
    }

    private fun scheduleHide() {
        removeCallbacks(hideRunnable)
        if (!isDragging) {
            postDelayed(hideRunnable, 1600L)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGeometry()
    }

    private fun updateGeometry() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val usableH = max(1f, h - trackTopInset - trackBottomInset - handleHeight)
        val top = trackTopInset + fraction * usableH
        val right = w - handleMarginEnd
        val left = right - handleWidth
        handleRect.set(left, top, right + handleRadius / 2f, top + handleHeight)

        val label = "$currentPage / $totalPages"
        val textW = textPaint.measureText(label)
        val bWidth = textW + badgePadH * 2f
        val bRight = left - badgeGap
        val bTop = top + (handleHeight - badgeHeight) / 2f
        badgeRect.set(bRight - bWidth, bTop, bRight, bTop + badgeHeight)
    }

    override fun onDraw(canvas: Canvas) {
        if (totalPages <= 1 || width == 0 || height == 0) return
        // Draw pill thumb rounded on the left side, flush on right screen edge.
        canvas.drawRoundRect(handleRect, handleRadius, handleRadius, handlePaint)
        val gripCx = width - handleWidth * 0.48f
        val gripCy = handleRect.centerY()
        canvas.drawRoundRect(
            gripCx - gripWidth / 2f,
            gripCy - gripHeight / 2f,
            gripCx + gripWidth / 2f,
            gripCy + gripHeight / 2f,
            gripWidth / 2f,
            gripWidth / 2f,
            gripPaint
        )

        // Attached clickable page badge ("3 / 24")
        val badgeRadius = badgeHeight / 2f
        canvas.drawRoundRect(badgeRect, badgeRadius, badgeRadius, badgePaint)
        val label = "$currentPage / $totalPages"
        val baseline = badgeRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(label, badgeRect.centerX(), baseline, textPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (visibility != VISIBLE || alpha < 0.15f || totalPages <= 1) return false
        val x = event.x
        val y = event.y
        val pad = 12f * density

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hitHandle = x >= handleRect.left - pad && y >= handleRect.top - pad &&
                    y <= handleRect.bottom + pad
                val hitBadge = x >= badgeRect.left - pad && x <= badgeRect.right + pad / 2f &&
                    y >= badgeRect.top - pad && y <= badgeRect.bottom + pad
                if (!hitHandle && !hitBadge) return false
                downX = x
                downY = y
                removeCallbacks(hideRunnable)
                if (hitHandle) {
                    isDragging = true
                    isDownOnBadge = false
                    lastHapticPage = currentPage
                    if (hapticEnabled) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    scrubToY(y)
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
                }
                if (isDragging) {
                    scrubToY(y)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasBadgeTap = isDownOnBadge && event.actionMasked == MotionEvent.ACTION_UP &&
                    abs(x - downX) <= touchSlop && abs(y - downY) <= touchSlop
                isDragging = false
                isDownOnBadge = false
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

    private fun scrubToY(y: Float) {
        val usableH = max(1f, height - trackTopInset - trackBottomInset - handleHeight)
        fraction = ((y - trackTopInset - handleHeight / 2f) / usableH).coerceIn(0f, 1f)
        updateGeometry()
        invalidate()
        onScrubFraction?.invoke(fraction)
    }

    private fun resolveAttrColor(attr: Int, fallback: Int): Int {
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(attr, tv, true)) tv.data else fallback
    }
}
