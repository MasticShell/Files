/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import androidx.annotation.Dimension
import androidx.appcompat.graphics.drawable.AnimatedStateListDrawableCompat
import com.masticshell.android.files.util.asColor
import com.masticshell.android.files.util.dpToDimension
import com.masticshell.android.files.util.dpToDimensionPixelOffset
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.isMaterial3Theme
import com.masticshell.android.files.util.shortAnimTime
import com.masticshell.android.files.util.withModulatedAlpha

object CheckableItemBackground {
    private class NoPaddingInsetDrawable(
        drawable: Drawable,
        insetLeft: Int,
        insetTop: Int,
        insetRight: Int,
        insetBottom: Int
    ) : InsetDrawable(drawable, insetLeft, insetTop, insetRight, insetBottom) {
        override fun getPadding(padding: Rect): Boolean = false
    }

    private fun wrapInset(
        drawable: Drawable,
        insetH: Int,
        insetV: Int,
        applyPadding: Boolean
    ): Drawable = if (insetH > 0 || insetV > 0) {
        if (applyPadding) {
            InsetDrawable(drawable, insetH, insetV, insetH, insetV)
        } else {
            NoPaddingInsetDrawable(drawable, insetH, insetV, insetH, insetV)
        }
    } else {
        drawable
    }

    @SuppressLint("RestrictedApi")
    fun create(
        @Dimension(unit = Dimension.DP) insetDp: Float,
        @Dimension(unit = Dimension.DP) cornerSizeDp: Float,
        context: Context,
        @Dimension(unit = Dimension.DP) horizontalInsetDp: Float = insetDp,
        tonalDefaultBackground: Boolean = false,
        applyPadding: Boolean = true
    ): Drawable =
        AnimatedStateListDrawableCompat().apply {
            val shortAnimTime = context.shortAnimTime
            setEnterFadeDuration(shortAnimTime)
            setExitFadeDuration(shortAnimTime)
            val radius = context.dpToDimension(cornerSizeDp)
            val insetH = context.dpToDimensionPixelOffset(horizontalInsetDp)
            val insetV = context.dpToDimensionPixelOffset(insetDp)
            val checkedColor = if (context.isMaterial3Theme) {
                context.getColorByAttr(com.google.android.material.R.attr.colorPrimaryContainer)
            } else {
                context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
                    .asColor().withModulatedAlpha(0.12f).value
            }
            val checkedShape = GradientDrawable().apply {
                cornerRadius = radius
                setColor(checkedColor)
            }
            addState(
                intArrayOf(android.R.attr.state_checked),
                wrapInset(checkedShape, insetH, insetV, applyPadding)
            )
            val hoveredColor = if (context.isMaterial3Theme) {
                context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface)
                    .asColor().withModulatedAlpha(0.08f).value
            } else {
                context.getColorByAttr(android.R.attr.textColorPrimary)
                    .asColor().withModulatedAlpha(0.06f).value
            }
            val hoveredShape = GradientDrawable().apply {
                cornerRadius = radius
                setColor(hoveredColor)
            }
            addState(
                intArrayOf(android.R.attr.state_hovered),
                wrapInset(hoveredShape, insetH, insetV, applyPadding)
            )
            val defaultDrawable: Drawable = if (tonalDefaultBackground && context.isMaterial3Theme) {
                val baseShape = GradientDrawable().apply {
                    cornerRadius = radius
                    setColor(
                        context.getColorByAttr(
                            com.google.android.material.R.attr.colorSurfaceContainerLow
                        )
                    )
                }
                wrapInset(baseShape, insetH, insetV, applyPadding)
            } else {
                ColorDrawable(Color.TRANSPARENT)
            }
            addState(intArrayOf(), defaultDrawable)
        }
}
