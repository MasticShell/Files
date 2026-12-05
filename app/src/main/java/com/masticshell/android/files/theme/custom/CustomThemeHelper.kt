/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.theme.custom

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.annotation.StyleRes
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.color.DynamicColors
import com.masticshell.android.files.R
import com.masticshell.android.files.compat.recreateCompat
import com.masticshell.android.files.compat.setThemeCompat
import com.masticshell.android.files.compat.themeResIdCompat
import com.masticshell.android.files.settings.Settings
import com.masticshell.android.files.theme.night.NightModeHelper
import com.masticshell.android.files.util.SimpleActivityLifecycleCallbacks
import com.masticshell.android.files.util.valueCompat

object CustomThemeHelper {
    private data class AppliedTheme(
        @StyleRes val baseThemeRes: Int,
        @StyleRes val customThemeRes: Int,
        val isMaterial3: Boolean,
        val isDynamicColor: Boolean,
        val themeColor: ThemeColor,
        val isBlackNightMode: Boolean
    )

    private val activityThemes = mutableMapOf<Activity, AppliedTheme>()

    fun initialize(application: Application) {
        application.registerActivityLifecycleCallbacks(object : SimpleActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                check(activityThemes.containsKey(activity)) {
                    "Activity must extend AppActivity: $activity"
                }
            }

            override fun onActivityDestroyed(activity: Activity) {
                activityThemes.remove(activity)
            }
        })
    }

    fun apply(activity: Activity) {
        val baseThemeRes = activity.themeResIdCompat
        val desired = resolveDesiredTheme(baseThemeRes, activity)
        activityThemes[activity] = desired
        activity.setThemeCompat(desired.customThemeRes)
        if (desired.isMaterial3) {
            if (desired.isDynamicColor) {
                DynamicColors.applyToActivityIfAvailable(activity)
            } else if (desired.themeColor != ThemeColor.COLOR_PRIMARY) {
                val overlayRes = getMaterial3ColorOverlayRes(
                    baseThemeRes, desired.themeColor, activity
                )
                if (overlayRes != 0) {
                    activity.theme.applyStyle(overlayRes, true)
                }
            }
            if (desired.isBlackNightMode) {
                val blackOverlayRes = when (baseThemeRes) {
                    R.style.Theme_MaterialFiles_Translucent ->
                        R.style.ThemeOverlay_MaterialFiles_Material3_Translucent_Black
                    R.style.Theme_MaterialFiles_Immersive ->
                        R.style.ThemeOverlay_MaterialFiles_Material3_Immersive_Black
                    else -> R.style.ThemeOverlay_MaterialFiles_Material3_Black
                }
                activity.theme.applyStyle(blackOverlayRes, true)
            }
        }
    }

    fun sync() {
        for ((activity, applied) in activityThemes.toMap()) {
            val desired = resolveDesiredTheme(applied.baseThemeRes, activity)
            if (applied != desired) {
                // Ignore ".Black" theme changes when not in night mode.
                val onlyBlackChanged = applied.copy(isBlackNightMode = desired.isBlackNightMode) ==
                    desired
                if (onlyBlackChanged &&
                    !NightModeHelper.isInNightMode(activity as AppCompatActivity)) {
                    continue
                }
                if (activity is OnThemeChangedListener) {
                    (activity as OnThemeChangedListener).onThemeChanged(desired.customThemeRes)
                } else {
                    activity.recreateCompat()
                }
            }
        }
    }

    private fun resolveDesiredTheme(@StyleRes baseThemeRes: Int, context: Context): AppliedTheme {
        val isMaterial3 = Settings.MATERIAL_DESIGN_3.valueCompat
        val isDynamicColor = isMaterial3 &&
            Settings.DYNAMIC_COLOR.valueCompat &&
            DynamicColors.isDynamicColorAvailable()
        val themeColor = Settings.THEME_COLOR.valueCompat
        val isBlackNightMode = Settings.BLACK_NIGHT_MODE.valueCompat
        val customThemeRes = getCustomThemeRes(
            baseThemeRes, isMaterial3, themeColor, isBlackNightMode, context
        )
        return AppliedTheme(
            baseThemeRes = baseThemeRes,
            customThemeRes = customThemeRes,
            isMaterial3 = isMaterial3,
            isDynamicColor = isDynamicColor,
            themeColor = themeColor,
            isBlackNightMode = isBlackNightMode
        )
    }

    @StyleRes
    private fun getCustomThemeRes(
        @StyleRes baseThemeRes: Int,
        isMaterial3: Boolean,
        themeColor: ThemeColor,
        isBlackNightMode: Boolean,
        context: Context
    ): Int {
        val resources = context.resources
        val baseThemeName = resources.getResourceName(baseThemeRes)
        val customThemeName = if (isMaterial3) {
            val defaultThemeName = resources.getResourceEntryName(R.style.Theme_MaterialFiles)
            val material3ThemeName =
                resources.getResourceEntryName(R.style.Theme_MaterialFiles_Material3)
            baseThemeName.replace(defaultThemeName, material3ThemeName)
        } else {
            val themeColorName = resources.getResourceEntryName(themeColor.resourceId)
            "$baseThemeName.$themeColorName"
        } + if (isBlackNightMode) ".Black" else ""
        return resources.getIdentifier(customThemeName, null, null)
    }

    @StyleRes
    private fun getMaterial3ColorOverlayRes(
        @StyleRes baseThemeRes: Int,
        themeColor: ThemeColor,
        context: Context
    ): Int {
        val resources = context.resources
        val colorName = resources.getResourceEntryName(themeColor.resourceId)
        val prefix = if (baseThemeRes == R.style.Theme_MaterialFiles_Immersive) {
            "ThemeOverlay.MaterialFiles.Material3.Dark."
        } else {
            "ThemeOverlay.MaterialFiles.Material3."
        }
        return resources.getIdentifier("$prefix$colorName", "style", context.packageName)
    }

    interface OnThemeChangedListener {
        fun onThemeChanged(@StyleRes theme: Int)
    }
}
