/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.settings

import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.color.DynamicColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.masticshell.android.files.R
import com.masticshell.android.files.theme.custom.CustomThemeHelper
import com.masticshell.android.files.theme.custom.ThemeColor
import com.masticshell.android.files.theme.custom.ThemeColorPreference
import com.masticshell.android.files.theme.night.NightMode
import com.masticshell.android.files.theme.night.NightModeHelper
import com.masticshell.android.files.ui.PreferenceFragmentCompat
import com.masticshell.android.files.util.valueCompat
import com.masticshell.android.files.viewer.pdf.PdfViewerContract

class SettingsPreferenceFragment : PreferenceFragmentCompat() {
    private lateinit var localePreference: LocalePreference
    private lateinit var themeColorPreference: ThemeColorPreference
    private lateinit var dynamicColorPreference: SwitchPreferenceCompat

    override fun onCreatePreferencesFix(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.settings)

        localePreference = preferenceScreen.findPreference(getString(R.string.pref_key_locale))!!
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            localePreference.setApplicationLocalesPre33 = { locales ->
                val activity = requireActivity() as SettingsActivity
                activity.setApplicationLocalesPre33(locales)
            }
        }
        themeColorPreference =
            preferenceScreen.findPreference(getString(R.string.pref_key_theme_color))!!
        dynamicColorPreference =
            preferenceScreen.findPreference(getString(R.string.pref_key_dynamic_color))!!
        dynamicColorPreference.isVisible = DynamicColors.isDynamicColorAvailable()
        updateThemeColorPreferenceState()

        preferenceScreen.findPreference<Preference>(
            getString(R.string.pref_key_pdf_viewer_clear_history)
        )?.setOnPreferenceClickListener {
            confirmClearPdfHistory()
            true
        }
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        val viewLifecycleOwner = viewLifecycleOwner
        // Always use an instance method reference so different lifecycles don't share one lambda.
        // https://stackoverflow.com/a/27524543
        Settings.THEME_COLOR.observe(viewLifecycleOwner, this::onThemeColorChanged)
        Settings.MATERIAL_DESIGN_3.observe(viewLifecycleOwner, this::onMaterialDesign3Changed)
        Settings.DYNAMIC_COLOR.observe(viewLifecycleOwner, this::onDynamicColorChanged)
        Settings.NIGHT_MODE.observe(viewLifecycleOwner, this::onNightModeChanged)
        Settings.BLACK_NIGHT_MODE.observe(viewLifecycleOwner, this::onBlackNightModeChanged)
        Settings.PDF_VIEWER_SECURE_SCREEN.observe(viewLifecycleOwner, this::onPdfPrefChanged)
        Settings.PDF_VIEWER_HAPTIC_FEEDBACK.observe(viewLifecycleOwner, this::onPdfPrefChanged)
    }

    private fun onThemeColorChanged(themeColor: ThemeColor) {
        PdfViewerContract.syncConfigSnapshot(requireContext())
        CustomThemeHelper.sync()
    }

    private fun onMaterialDesign3Changed(isMaterialDesign3: Boolean) {
        PdfViewerContract.syncConfigSnapshot(requireContext())
        updateThemeColorPreferenceState()
        CustomThemeHelper.sync()
    }

    private fun onDynamicColorChanged(isDynamicColor: Boolean) {
        PdfViewerContract.syncConfigSnapshot(requireContext())
        updateThemeColorPreferenceState()
        CustomThemeHelper.sync()
    }

    private fun onNightModeChanged(nightMode: NightMode) {
        PdfViewerContract.syncConfigSnapshot(requireContext())
        NightModeHelper.sync()
    }

    private fun onBlackNightModeChanged(blackNightMode: Boolean) {
        PdfViewerContract.syncConfigSnapshot(requireContext())
        CustomThemeHelper.sync()
    }

    private fun onPdfPrefChanged(enabled: Boolean) {
        PdfViewerContract.syncConfigSnapshot(requireContext())
    }

    private fun confirmClearPdfHistory() {
        val ctx = requireContext()
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.settings_pdf_viewer_clear_history_title)
            .setMessage(R.string.settings_pdf_viewer_clear_history_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.settings_pdf_viewer_clear_history_confirm) { _, _ ->
                PdfViewerContract.clearReadingHistory(ctx)
                Toast.makeText(
                    ctx,
                    R.string.settings_pdf_viewer_clear_history_done,
                    Toast.LENGTH_SHORT
                ).show()
            }
            .show()
    }

    private fun updateThemeColorPreferenceState() {
        val isDynamicColorActive = Settings.MATERIAL_DESIGN_3.valueCompat &&
            Settings.DYNAMIC_COLOR.valueCompat &&
            DynamicColors.isDynamicColorAvailable()
        themeColorPreference.isEnabled = !isDynamicColorActive
        themeColorPreference.setSummary(
            if (isDynamicColorActive) {
                R.string.settings_theme_color_summary_dynamic_color
            } else {
                R.string.settings_theme_color_summary
            }
        )
    }

    override fun onResume() {
        super.onResume()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Refresh locale preference summary because we aren't notified for an external change
            // between system default and the locale that's the current system default.
            localePreference.notifyChanged()
        }
    }
}
