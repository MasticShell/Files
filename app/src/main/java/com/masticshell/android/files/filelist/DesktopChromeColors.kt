/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.content.Context
import android.graphics.Color
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.isLightTheme

/**
 * Resolves theme-adaptive surface and hairline colors for the w720dp+ desktop/tablet chrome
 * across MD3 Light, MD3 Dark, Dynamic Color, AMOLED Pure Black, and MD2 Light/Dark/Black.
 * Border colors are pre-composited to opaque ARGB so tab-to-card joints never double-blend.
 */
data class DesktopChromeColors(
    @ColorInt val windowBackdrop: Int,
    @ColorInt val cardSurface: Int,
    @ColorInt val cardBorder: Int,
    @ColorInt val pathPillSurface: Int,
    @ColorInt val columnHeaderSurface: Int,
    @ColorInt val nautilusPillSurface: Int,
    @ColorInt val inactiveTabHoverSurface: Int,
    @ColorInt val inactiveTabSeparator: Int
) {
    companion object {
        private const val AMOLED_BACKDROP = 0xFF0D1015.toInt()
        private const val AMOLED_COLUMN_HEADER = 0xFF08090C.toInt()
        private const val AMOLED_TAB_HOVER = 0xFF171B23.toInt()
        private const val AMOLED_OUTLINE_BASE = 0xFF2C313B.toInt()

        private const val MD2_DARK_BACKDROP = 0xFF2C2F36.toInt()
        private const val MD2_DARK_COLUMN_HEADER = 0xFF25282F.toInt()
        private const val MD2_DARK_NAUTILUS_PILL = 0xFF282B32.toInt()
        private const val MD2_DARK_TAB_HOVER = 0xFF363A43.toInt()

        fun resolve(context: Context): DesktopChromeColors {
            val colorSurface = context.getColorByAttr(com.google.android.material.R.attr.colorSurface)
            val isLight = context.isLightTheme
            val isAmoledBlack = (colorSurface and 0x00FFFFFF) == 0 && !isLight

            if (isAmoledBlack) {
                val border = ColorUtils.compositeColors(
                    ColorUtils.setAlphaComponent(AMOLED_OUTLINE_BASE, 217),
                    AMOLED_BACKDROP
                )
                return DesktopChromeColors(
                    windowBackdrop = AMOLED_BACKDROP,
                    cardSurface = Color.BLACK,
                    cardBorder = border,
                    pathPillSurface = AMOLED_BACKDROP,
                    columnHeaderSurface = AMOLED_COLUMN_HEADER,
                    nautilusPillSurface = AMOLED_BACKDROP,
                    inactiveTabHoverSurface = AMOLED_TAB_HOVER,
                    inactiveTabSeparator = ColorUtils.setAlphaComponent(AMOLED_OUTLINE_BASE, 140)
                )
            }

            val surfaceContainer = context.getColorByAttr(
                com.google.android.material.R.attr.colorSurfaceContainer
            )
            val surfaceContainerLow = context.getColorByAttr(
                com.google.android.material.R.attr.colorSurfaceContainerLow
            )
            val surfaceContainerHigh = context.getColorByAttr(
                com.google.android.material.R.attr.colorSurfaceContainerHigh
            )
            val outlineVariant = context.getColorByAttr(
                com.google.android.material.R.attr.colorOutlineVariant
            )

            // MD2 Dark guard: colorSurface (#202124) vs colorSurfaceContainer (#1E222A) has < 1.06
            // contrast, making the floating card and active tab indistinguishable unless boosted.
            if (!isLight && ColorUtils.calculateContrast(surfaceContainer, colorSurface) < 1.06) {
                val border = ColorUtils.compositeColors(
                    ColorUtils.setAlphaComponent(outlineVariant, 166),
                    colorSurface
                )
                return DesktopChromeColors(
                    windowBackdrop = MD2_DARK_BACKDROP,
                    cardSurface = colorSurface,
                    cardBorder = border,
                    pathPillSurface = MD2_DARK_BACKDROP,
                    columnHeaderSurface = MD2_DARK_COLUMN_HEADER,
                    nautilusPillSurface = MD2_DARK_NAUTILUS_PILL,
                    inactiveTabHoverSurface = MD2_DARK_TAB_HOVER,
                    inactiveTabSeparator = ColorUtils.setAlphaComponent(outlineVariant, 140)
                )
            }

            val border = ColorUtils.compositeColors(
                ColorUtils.setAlphaComponent(outlineVariant, 115),
                colorSurface
            )
            return DesktopChromeColors(
                windowBackdrop = surfaceContainer,
                cardSurface = colorSurface,
                cardBorder = border,
                pathPillSurface = surfaceContainer,
                columnHeaderSurface = surfaceContainerLow,
                nautilusPillSurface = surfaceContainerLow,
                inactiveTabHoverSurface = surfaceContainerHigh,
                inactiveTabSeparator = ColorUtils.setAlphaComponent(outlineVariant, 115)
            )
        }
    }
}
