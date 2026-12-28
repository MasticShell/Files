/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager
import com.google.android.material.color.DynamicColors
import com.masticshell.android.files.R
import com.masticshell.android.files.theme.custom.ThemeColor
import org.json.JSONObject

data class PdfViewerRuntimeConfig(
    val isMaterial3: Boolean = true,
    val isDynamicColor: Boolean = true,
    val themeColorIndex: Int = 0,
    val nightModeIndex: Int = 0,
    val isBlackNightMode: Boolean = false,
    val isSecureScreen: Boolean = false,
    val isHapticFeedbackEnabled: Boolean = true,
    val openInNewWindow: Boolean = false
)

/**
 * Self-contained theme & config loader for the isolated :pdf_viewer process.
 * Does NOT touch AppProvider.application or Settings LiveData.
 */
object PdfViewerThemeHelper {
    fun loadConfig(context: Context): PdfViewerRuntimeConfig {
        val file = PdfViewerContract.configFile(context)
        if (file.exists()) {
            try {
                val json = JSONObject(file.readText(Charsets.UTF_8))
                return PdfViewerRuntimeConfig(
                    isMaterial3 = json.optBoolean("material_design_3", true),
                    isDynamicColor = json.optBoolean("dynamic_color", true),
                    themeColorIndex = json.optString("theme_color", "0").toIntOrNull() ?: 0,
                    nightModeIndex = json.optString("night_mode", "0").toIntOrNull() ?: 0,
                    isBlackNightMode = json.optBoolean("black_night_mode", false),
                    isSecureScreen = json.optBoolean("secure_screen", false),
                    isHapticFeedbackEnabled = json.optBoolean("haptic_feedback", true),
                    openInNewWindow = json.optBoolean("open_in_new_window", false)
                )
            } catch (_: Exception) {
                // Fall back to SharedPreferences below.
            }
        }
        return try {
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            PdfViewerRuntimeConfig(
                isMaterial3 = prefs.getBoolean("key_material_design_3", true),
                isDynamicColor = prefs.getBoolean("key_dynamic_color", true),
                themeColorIndex = prefs.getString("key_theme_color", "0")?.toIntOrNull() ?: 0,
                nightModeIndex = prefs.getString("key_night_mode", "0")?.toIntOrNull() ?: 0,
                isBlackNightMode = prefs.getBoolean("key_black_night_mode", false),
                isSecureScreen = prefs.getBoolean("key_pdf_viewer_secure_screen", false),
                isHapticFeedbackEnabled = prefs.getBoolean("key_pdf_viewer_haptic_feedback", true),
                openInNewWindow = prefs.getBoolean("key_pdf_open_in_new_window", false)
            )
        } catch (_: Exception) {
            PdfViewerRuntimeConfig()
        }
    }

    fun applyNightMode(delegate: AppCompatDelegate, config: PdfViewerRuntimeConfig) {
        @Suppress("DEPRECATION")
        val mode = when (config.nightModeIndex) {
            1 -> AppCompatDelegate.MODE_NIGHT_NO
            2 -> AppCompatDelegate.MODE_NIGHT_YES
            3 -> AppCompatDelegate.MODE_NIGHT_AUTO_TIME
            4 -> AppCompatDelegate.MODE_NIGHT_AUTO_BATTERY
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        delegate.localNightMode = mode
    }

    fun applyTheme(activity: AppCompatActivity, config: PdfViewerRuntimeConfig) {
        val resources = activity.resources
        val colorEntries = ThemeColor.entries
        val themeColor = colorEntries.getOrElse(config.themeColorIndex) { ThemeColor.COLOR_PRIMARY }
        val colorName = resources.getResourceEntryName(themeColor.resourceId)
        val suffix = if (config.isBlackNightMode) ".Black" else ""

        if (config.isMaterial3) {
            val baseName = "Theme.MaterialFiles.Material3$suffix"
            val styleId = resources.getIdentifier(baseName, "style", activity.packageName)
            activity.setTheme(if (styleId != 0) styleId else R.style.Theme_MaterialFiles_Material3)
            if (config.isDynamicColor && DynamicColors.isDynamicColorAvailable()) {
                DynamicColors.applyToActivityIfAvailable(activity)
            } else if (themeColor != ThemeColor.COLOR_PRIMARY) {
                val overlayId = resources.getIdentifier(
                    "ThemeOverlay.MaterialFiles.Material3.$colorName",
                    "style",
                    activity.packageName
                )
                if (overlayId != 0) {
                    activity.theme.applyStyle(overlayId, true)
                }
            }
            if (config.isBlackNightMode) {
                activity.theme.applyStyle(R.style.ThemeOverlay_MaterialFiles_Material3_Black, true)
            }
        } else {
            val baseName = "Theme.MaterialFiles.$colorName$suffix"
            val styleId = resources.getIdentifier(baseName, "style", activity.packageName)
            activity.setTheme(if (styleId != 0) styleId else R.style.Theme_MaterialFiles)
        }
    }
}
