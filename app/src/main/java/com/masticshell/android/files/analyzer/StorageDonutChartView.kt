/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.analyzer

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.annotation.AttrRes
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.masticshell.android.files.util.getColorByAttr
import kotlin.math.min

/**
 * Native Canvas animated Material 3 donut chart for storage breakdown (+0 MB dependencies).
 */
class StorageDonutChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class Slice(
        val category: StorageCategory,
        val bytes: Long,
        val color: Int
    )

    private val density = resources.displayMetrics.density
    private val baseStrokePx = 22f * density
    private val selectedStrokePx = 27f * density
    private val arcRect = RectF()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = baseStrokePx
        strokeCap = Paint.Cap.BUTT
    }

    private val slicePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val centerPrimaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = 30f * density
    }

    private val centerSecondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textSize = 12.5f * density
    }

    private var slices: List<Slice> = emptyList()
    private var totalBytes: Long = 1L
    private var selectedCategory: StorageCategory? = null
    private var centerPrimaryText: String = "0%"
    private var centerSecondaryText: String = ""

    private var animProgress = 1f
    private var animator: ValueAnimator? = null

    init {
        refreshThemeColors()
    }

    fun refreshThemeColors() {
        trackPaint.color = resolveAttrColor(
            com.google.android.material.R.attr.colorSurfaceContainerHighest
        )
        centerPrimaryPaint.color = resolveAttrColor(android.R.attr.textColorPrimary)
        centerSecondaryPaint.color = resolveAttrColor(
            com.google.android.material.R.attr.colorOnSurfaceVariant
        )
    }

    fun isDarkMode(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    fun setData(
        slices: List<Slice>,
        totalBytes: Long,
        primaryText: String,
        secondaryText: String,
        animate: Boolean = true
    ) {
        this.slices = slices.filter { it.bytes > 0L }
        this.totalBytes = totalBytes.coerceAtLeast(1L)
        this.centerPrimaryText = primaryText
        this.centerSecondaryText = secondaryText
        refreshThemeColors()

        animator?.cancel()
        if (animate) {
            animProgress = 0f
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 550L
                interpolator = FastOutSlowInInterpolator()
                addUpdateListener {
                    animProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            animProgress = 1f
            invalidate()
        }
    }

    fun setSelectedCategory(category: StorageCategory?, primaryText: String, secondaryText: String) {
        selectedCategory = category
        centerPrimaryText = primaryText
        centerSecondaryText = secondaryText
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val size = min(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom)
        if (size <= 0) return

        val cx = width / 2f
        val cy = height / 2f
        val radius = (size / 2f) - selectedStrokePx / 2f - 4f * density
        if (radius <= 0f) return

        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        // Background track representing full capacity / free space.
        canvas.drawArc(arcRect, 0f, 360f, false, trackPaint)

        val visibleSlices = slices
        val gapDeg = if (visibleSlices.size > 1) 4.5f else 0f
        var startAngle = -90f

        for (slice in visibleSlices) {
            val rawSweep = (slice.bytes.toFloat() / totalBytes.toFloat()) * 360f
            if (rawSweep < 0.8f) continue
            val animatedSweep = rawSweep * animProgress
            val drawSweep = (animatedSweep - gapDeg).coerceAtLeast(1.2f * animProgress)

            val isSelected = selectedCategory == slice.category
            val isDimmed = selectedCategory != null && !isSelected

            slicePaint.color = slice.color
            slicePaint.alpha = if (isDimmed) 72 else 255
            slicePaint.strokeWidth = if (isSelected) selectedStrokePx else baseStrokePx
            slicePaint.strokeCap = if (drawSweep > 8f) Paint.Cap.ROUND else Paint.Cap.BUTT

            val insetAngle = if (slicePaint.strokeCap == Paint.Cap.ROUND) {
                (slicePaint.strokeWidth / (2f * radius)) * (180f / Math.PI.toFloat())
            } else {
                0f
            }
            val effectiveSweep = (drawSweep - insetAngle * 1.4f).coerceAtLeast(1f)
            val effectiveStart = startAngle + (gapDeg / 2f) + insetAngle * 0.7f

            canvas.drawArc(arcRect, effectiveStart, effectiveSweep, false, slicePaint)
            startAngle += animatedSweep
        }

        // Center labels
        val primaryHeight = centerPrimaryPaint.descent() - centerPrimaryPaint.ascent()
        val primaryBaseline = if (centerSecondaryText.isNotEmpty()) {
            cy - 4f * density
        } else {
            cy + primaryHeight / 2f - centerPrimaryPaint.descent()
        }
        canvas.drawText(centerPrimaryText, cx, primaryBaseline, centerPrimaryPaint)

        if (centerSecondaryText.isNotEmpty()) {
            canvas.drawText(centerSecondaryText, cx, cy + 18f * density, centerSecondaryPaint)
        }
    }

    private fun resolveAttrColor(@AttrRes attr: Int): Int =
        context.getColorByAttr(attr)
}
