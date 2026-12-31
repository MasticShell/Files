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
    @ColorInt val activePaneBorder: Int,
    @ColorInt val pathPillSurface: Int,
    @ColorInt val columnHeaderSurface: Int,
    @ColorInt val nautilusPillSurface: Int,
    @ColorInt val inactiveTabHoverSurface: Int,
    @ColorInt val inactiveTabSeparator: Int,
    @ColorInt val compareUniqueBg: Int,
    @ColorInt val compareUniqueFg: Int,
    @ColorInt val compareNewerBg: Int,
    @ColorInt val compareNewerFg: Int,
    @ColorInt val compareOlderBg: Int,
    @ColorInt val compareOlderFg: Int,
    @ColorInt val compareDiffSizeBg: Int,
    @ColorInt val compareDiffSizeFg: Int,
    @ColorInt val compareMismatchBg: Int,
    @ColorInt val compareMismatchFg: Int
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

        // Distinct WCAG >= 4.5:1 semantic Compare badge palettes (zero hue collision across
        // warm/cool Material You themes, and distinct from colorPrimaryContainer row selection!).
        private const val LIGHT_UNIQUE_BG = 0xFFDCE8FF.toInt()
        private const val LIGHT_UNIQUE_FG = 0xFF1449A8.toInt()
        private const val DARK_UNIQUE_BG = 0xFF1A3159.toInt()
        private const val DARK_UNIQUE_FG = 0xFFA8C8FF.toInt()

        private const val LIGHT_NEWER_BG = 0xFFD3F2DC.toInt()
        private const val LIGHT_NEWER_FG = 0xFF0F5E34.toInt()
        private const val DARK_NEWER_BG = 0xFF143D27.toInt()
        private const val DARK_NEWER_FG = 0xFFA9EBC0.toInt()

        private const val LIGHT_OLDER_BG = 0xFFE9ECF0.toInt()
        private const val LIGHT_OLDER_FG = 0xFF4B5563.toInt()
        private const val DARK_OLDER_BG = 0xFF2C323B.toInt()
        private const val DARK_OLDER_FG = 0xFFCBD5E1.toInt()

        private const val LIGHT_DIFF_BG = 0xFFFFE5C2.toInt()
        private const val LIGHT_DIFF_FG = 0xFF9A4600.toInt()
        private const val DARK_DIFF_BG = 0xFF523009.toInt()
        private const val DARK_DIFF_FG = 0xFFFFCA80.toInt()

        private const val LIGHT_MISMATCH_BG = 0xFFFADBD8.toInt()
        private const val LIGHT_MISMATCH_FG = 0xFF9E1A16.toInt()
        private const val DARK_MISMATCH_BG = 0xFF571917.toInt()
        private const val DARK_MISMATCH_FG = 0xFFFFB4AB.toInt()

        fun resolve(context: Context): DesktopChromeColors {
            val colorSurface = context.getColorByAttr(com.google.android.material.R.attr.colorSurface)
            val colorPrimary = context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
            val isLight = context.isLightTheme
            val isAmoledBlack = (colorSurface and 0x00FFFFFF) == 0 && !isLight

            val uniqueBg = if (isLight) LIGHT_UNIQUE_BG else DARK_UNIQUE_BG
            val uniqueFg = if (isLight) LIGHT_UNIQUE_FG else DARK_UNIQUE_FG
            val newerBg = if (isLight) LIGHT_NEWER_BG else DARK_NEWER_BG
            val newerFg = if (isLight) LIGHT_NEWER_FG else DARK_NEWER_FG
            val olderBg = if (isLight) LIGHT_OLDER_BG else DARK_OLDER_BG
            val olderFg = if (isLight) LIGHT_OLDER_FG else DARK_OLDER_FG
            val diffBg = if (isLight) LIGHT_DIFF_BG else DARK_DIFF_BG
            val diffFg = if (isLight) LIGHT_DIFF_FG else DARK_DIFF_FG
            val mismatchBg = if (isLight) LIGHT_MISMATCH_BG else DARK_MISMATCH_BG
            val mismatchFg = if (isLight) LIGHT_MISMATCH_FG else DARK_MISMATCH_FG

            if (isAmoledBlack) {
                val border = ColorUtils.compositeColors(
                    ColorUtils.setAlphaComponent(AMOLED_OUTLINE_BASE, 217),
                    AMOLED_BACKDROP
                )
                val activeBorder = ColorUtils.compositeColors(
                    ColorUtils.setAlphaComponent(colorPrimary, 217),
                    AMOLED_BACKDROP
                )
                return DesktopChromeColors(
                    windowBackdrop = AMOLED_BACKDROP,
                    cardSurface = Color.BLACK,
                    cardBorder = border,
                    activePaneBorder = activeBorder,
                    pathPillSurface = AMOLED_BACKDROP,
                    columnHeaderSurface = AMOLED_COLUMN_HEADER,
                    nautilusPillSurface = AMOLED_BACKDROP,
                    inactiveTabHoverSurface = AMOLED_TAB_HOVER,
                    inactiveTabSeparator = ColorUtils.setAlphaComponent(AMOLED_OUTLINE_BASE, 140),
                    compareUniqueBg = uniqueBg,
                    compareUniqueFg = uniqueFg,
                    compareNewerBg = newerBg,
                    compareNewerFg = newerFg,
                    compareOlderBg = olderBg,
                    compareOlderFg = olderFg,
                    compareDiffSizeBg = diffBg,
                    compareDiffSizeFg = diffFg,
                    compareMismatchBg = mismatchBg,
                    compareMismatchFg = mismatchFg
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
                val activeBorder = ColorUtils.compositeColors(
                    ColorUtils.setAlphaComponent(colorPrimary, 210),
                    colorSurface
                )
                return DesktopChromeColors(
                    windowBackdrop = MD2_DARK_BACKDROP,
                    cardSurface = colorSurface,
                    cardBorder = border,
                    activePaneBorder = activeBorder,
                    pathPillSurface = MD2_DARK_BACKDROP,
                    columnHeaderSurface = MD2_DARK_COLUMN_HEADER,
                    nautilusPillSurface = MD2_DARK_NAUTILUS_PILL,
                    inactiveTabHoverSurface = MD2_DARK_TAB_HOVER,
                    inactiveTabSeparator = ColorUtils.setAlphaComponent(outlineVariant, 140),
                    compareUniqueBg = uniqueBg,
                    compareUniqueFg = uniqueFg,
                    compareNewerBg = newerBg,
                    compareNewerFg = newerFg,
                    compareOlderBg = olderBg,
                    compareOlderFg = olderFg,
                    compareDiffSizeBg = diffBg,
                    compareDiffSizeFg = diffFg,
                    compareMismatchBg = mismatchBg,
                    compareMismatchFg = mismatchFg
                )
            }

            val border = ColorUtils.compositeColors(
                ColorUtils.setAlphaComponent(outlineVariant, 115),
                colorSurface
            )
            val activeBorder = ColorUtils.compositeColors(
                ColorUtils.setAlphaComponent(colorPrimary, if (isLight) 190 else 210),
                colorSurface
            )
            return DesktopChromeColors(
                windowBackdrop = surfaceContainer,
                cardSurface = colorSurface,
                cardBorder = border,
                activePaneBorder = activeBorder,
                pathPillSurface = surfaceContainer,
                columnHeaderSurface = surfaceContainerLow,
                nautilusPillSurface = surfaceContainerLow,
                inactiveTabHoverSurface = surfaceContainerHigh,
                inactiveTabSeparator = ColorUtils.setAlphaComponent(outlineVariant, 115),
                compareUniqueBg = uniqueBg,
                compareUniqueFg = uniqueFg,
                compareNewerBg = newerBg,
                compareNewerFg = newerFg,
                compareOlderBg = olderBg,
                compareOlderFg = olderFg,
                compareDiffSizeBg = diffBg,
                compareDiffSizeFg = diffFg,
                compareMismatchBg = mismatchBg,
                compareMismatchFg = mismatchFg
            )
        }
    }
}
