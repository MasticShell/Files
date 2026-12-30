/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.util.AttributeSet
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.widget.FrameLayout
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt
import androidx.annotation.StyleRes
import androidx.drawerlayout.widget.DrawerLayout
import com.google.android.material.shape.CornerFamily
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.MaterialShapeUtils
import com.google.android.material.shape.ShapeAppearanceModel
import com.masticshell.android.files.R
import com.masticshell.android.files.util.displayWidth
import com.masticshell.android.files.util.dpToDimension
import com.masticshell.android.files.util.getDimensionPixelSize
import com.masticshell.android.files.util.getDimensionPixelSizeByAttr
import com.masticshell.android.files.util.isLayoutDirectionRtl
import com.masticshell.android.files.util.isMaterial3Theme

class NavigationFrameLayout : FrameLayout {
    private val actionBarSize =
        context.getDimensionPixelSizeByAttr(androidx.appcompat.R.attr.actionBarSize)
    private val maxWidth = context.getDimensionPixelSize(R.dimen.navigation_max_width)
    private var shapeDrawable: MaterialShapeDrawable? = null

    constructor(context: Context) : super(context)

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)

    constructor(context: Context, attrs: AttributeSet?, @AttrRes defStyleAttr: Int) : super(
        context, attrs, defStyleAttr
    )

    constructor(
        context: Context,
        attrs: AttributeSet?,
        @AttrRes defStyleAttr: Int,
        @StyleRes defStyleRes: Int
    ) : super(context, attrs, defStyleAttr, defStyleRes)

    init {
        val bg = background
        if (bg is ColorDrawable) {
            val drawable = MaterialShapeDrawable().apply {
                fillColor = ColorStateList.valueOf(bg.color)
                initializeElevationOverlay(context)
                elevation = this@NavigationFrameLayout.elevation
            }
            shapeDrawable = drawable
            this.background = drawable
        }
    }

    fun setSurfaceColor(@ColorInt color: Int) {
        val drawable = shapeDrawable
        if (drawable != null) {
            drawable.fillColor = ColorStateList.valueOf(color)
        } else {
            setBackgroundColor(color)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()

        updateCornerShape()
        MaterialShapeUtils.setParentAbsoluteElevation(this)
    }

    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)

        updateCornerShape()
    }

    private fun updateCornerShape() {
        val drawable = shapeDrawable ?: return
        val isModalDrawer = parent is DrawerLayout
        if (context.isMaterial3Theme && isModalDrawer) {
            val radius = context.dpToDimension(28)
            val isRtl = isLayoutDirectionRtl
            drawable.shapeAppearanceModel = ShapeAppearanceModel.builder()
                .setTopLeftCorner(CornerFamily.ROUNDED, if (isRtl) radius else 0f)
                .setBottomLeftCorner(CornerFamily.ROUNDED, if (isRtl) radius else 0f)
                .setTopRightCorner(CornerFamily.ROUNDED, if (isRtl) 0f else radius)
                .setBottomRightCorner(CornerFamily.ROUNDED, if (isRtl) 0f else radius)
                .build()
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        } else {
            drawable.shapeAppearanceModel = ShapeAppearanceModel.builder().build()
            clipToOutline = false
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var newWidthSpec = widthMeasureSpec
        val targetWidth = (context.displayWidth - actionBarSize).coerceIn(0..maxWidth)
        when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.AT_MOST -> {
                val width = targetWidth.coerceAtMost(MeasureSpec.getSize(widthMeasureSpec))
                newWidthSpec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
            }
            MeasureSpec.UNSPECIFIED -> {
                newWidthSpec = MeasureSpec.makeMeasureSpec(targetWidth, MeasureSpec.EXACTLY)
            }
            MeasureSpec.EXACTLY -> {}
        }
        super.onMeasure(newWidthSpec, heightMeasureSpec)
    }

    override fun setElevation(elevation: Float) {
        super.setElevation(elevation)

        MaterialShapeUtils.setElevation(this, elevation)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        for (i in 0..<childCount) {
            getChildAt(i).dispatchApplyWindowInsets(insets)
        }
        return insets
    }
}
