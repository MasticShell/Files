/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.ui

import android.content.Context
import android.graphics.Outline
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import kotlin.math.roundToInt

/**
 * Desktop Chrome tab item container clipped natively on the GPU via [ViewOutlineProvider] to a
 * symmetric inset rounded pill (4dp H, 3dp top/bottom, 9dp radius — concentric with the 12dp
 * active tab top corners and clear of both the 1dp border and concave bottom fillets).
 * Uses analytic hardware outline anti-aliasing across API 23-36 (no jagged 1-bit stencil clipPath)
 * and disables Android 8+'s rectangular default focus highlight.
 */
class ChromeTabItemView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    val pillInsetHPx: Int = (PILL_INSET_H_DP * density).roundToInt()
    val pillInsetTopPx: Int = (PILL_INSET_TOP_DP * density).roundToInt()
    val pillInsetBottomPx: Int = (PILL_INSET_BOTTOM_DP * density).roundToInt()
    val pillCornerRadiusPx: Float = PILL_CORNER_RADIUS_DP * density

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            defaultFocusHighlightEnabled = false
        }
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val w = view.width
                val h = view.height
                if (w <= 0 || h <= 0) {
                    outline.setEmpty()
                    return
                }
                val left = pillInsetHPx.coerceAtMost(w / 2)
                val right = (w - pillInsetHPx).coerceAtLeast(left)
                val top = pillInsetTopPx.coerceAtMost(h / 2)
                val bottom = (h - pillInsetBottomPx).coerceAtLeast(top)
                val radius = pillCornerRadiusPx
                    .coerceAtMost((right - left) / 2f)
                    .coerceAtMost((bottom - top) / 2f)
                outline.setRoundRect(left, top, right, bottom, radius)
            }
        }
        clipToOutline = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        invalidateOutline()
    }

    companion object {
        const val PILL_INSET_H_DP = 4f
        const val PILL_INSET_TOP_DP = 3f
        const val PILL_INSET_BOTTOM_DP = 3f
        const val PILL_CORNER_RADIUS_DP = 9f
    }
}
