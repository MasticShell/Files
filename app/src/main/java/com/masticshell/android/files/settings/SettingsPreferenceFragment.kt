/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.settings

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.color.DynamicColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.masticshell.android.files.BuildConfig
import com.masticshell.android.files.R
import com.masticshell.android.files.about.AboutActivity
import com.masticshell.android.files.analyzer.StorageAnalyzerActivity
import com.masticshell.android.files.file.JavaFile
import com.masticshell.android.files.file.asFileSize
import com.masticshell.android.files.filelist.FileListActivity
import com.masticshell.android.files.provider.linux.isLinuxPath
import com.masticshell.android.files.util.createIntent
import com.masticshell.android.files.util.extraPath
import com.masticshell.android.files.util.startActivitySafe
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.masticshell.android.files.theme.custom.CustomThemeHelper
import com.masticshell.android.files.theme.custom.ThemeColor
import com.masticshell.android.files.theme.custom.ThemeColorPreference
import com.masticshell.android.files.theme.night.NightMode
import com.masticshell.android.files.theme.night.NightModeHelper
import com.masticshell.android.files.ui.PreferenceFragmentCompat
import com.masticshell.android.files.util.valueCompat
import com.masticshell.android.files.viewer.pdf.PdfViewerContract
import com.masticshell.android.files.viewer.text.TextEditorContract

class SettingsPreferenceFragment : PreferenceFragmentCompat() {
    private lateinit var localePreference: LocalePreference
    private lateinit var themeColorPreference: ThemeColorPreference
    private lateinit var dynamicColorPreference: SwitchPreferenceCompat
    private var storageAnalyzerPreference: Preference? = null
    private var pdfLauncherIconPreference: SwitchPreferenceCompat? = null
    private var textEditorLauncherIconPreference: SwitchPreferenceCompat? = null
    private var pendingExportPassword: String? = null

    private val exportBackupWithFilesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val pwd = pendingExportPassword
        pendingExportPassword = null
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val directFile = data.extraPath?.takeIf { it.isLinuxPath }?.toString()?.let(::File)
        val uri = data.data
        performBackupExport(uri, directFile, pwd)
    }

    private val fallbackExportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        val pwd = pendingExportPassword
        pendingExportPassword = null
        uri ?: return@registerForActivityResult
        performBackupExport(uri, null, pwd)
    }

    private val importBackupWithFilesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val directFile = data.extraPath?.takeIf { it.isLinuxPath }?.toString()?.let(::File)
            ?.takeIf { it.isFile }
        performBackupImport(data.data, directFile)
    }

    private val fallbackImportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        performBackupImport(uri, null)
    }

    private fun performBackupExport(uri: Uri?, directFile: File?, password: String?) {
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                when {
                    directFile != null -> SettingsBackupManager.exportToFile(ctx, directFile, password)
                    uri != null -> SettingsBackupManager.exportToUri(ctx, uri, password)
                    else -> false
                }
            }
            Toast.makeText(
                ctx,
                if (ok) R.string.backup_export_success else R.string.backup_export_failed,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun performBackupImport(uri: Uri?, directFile: File?) {
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val raw = withContext(Dispatchers.IO) {
                when {
                    directFile != null -> SettingsBackupManager.readRawTextFromFile(ctx, directFile)
                    uri != null -> SettingsBackupManager.readRawText(ctx, uri)
                    else -> null
                }
            }
            if (raw == null) {
                Toast.makeText(ctx, R.string.backup_import_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            attemptImportBackup(raw, null)
        }
    }

    private fun launchExportPicker() {
        val fileName = SettingsBackupManager.suggestedFileName()
        val intent = FileListActivity.createPickCreateDocumentIntent("application/json", fileName)
        try {
            exportBackupWithFilesLauncher.launch(intent)
        } catch (_: Exception) {
            fallbackExportBackupLauncher.launch(fileName)
        }
    }

    private fun launchImportPicker() {
        val mimes = arrayOf("application/json", "text/plain", "*/*")
        val intent = FileListActivity.createPickOpenDocumentIntent(mimes)
        try {
            importBackupWithFilesLauncher.launch(intent)
        } catch (_: Exception) {
            fallbackImportBackupLauncher.launch(mimes)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val rv = listView ?: return
        val baseStart = rv.paddingStart
        val baseEnd = rv.paddingEnd
        rv.clipToPadding = false
        rv.scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
        val maxColWidthPx = (720f * resources.displayMetrics.density).toInt()
        val applyCenteredPadding = { widthPx: Int ->
            val extraSide = if (resources.configuration.screenWidthDp >= 720 && widthPx > maxColWidthPx) {
                (widthPx - maxColWidthPx) / 2
            } else {
                0
            }
            if (rv.paddingStart != baseStart + extraSide || rv.paddingEnd != baseEnd + extraSide) {
                rv.setPaddingRelative(baseStart + extraSide, rv.paddingTop, baseEnd + extraSide, rv.paddingBottom)
            }
        }
        rv.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            v.post {
                if (isAdded) applyCenteredPadding(v.width)
            }
        }
        if (rv.width > 0) {
            applyCenteredPadding(rv.width)
        }
    }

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

        storageAnalyzerPreference = preferenceScreen.findPreference<Preference>(
            getString(R.string.pref_key_storage_analyzer)
        )?.apply {
            setOnPreferenceClickListener {
                startActivitySafe(StorageAnalyzerActivity.createIntent(requireContext()))
                true
            }
        }
        updateStorageAnalyzerSummary()

        preferenceScreen.findPreference<Preference>(
            getString(R.string.pref_key_default_apps)
        )?.setOnPreferenceClickListener {
            startActivitySafe(DefaultAppsActivity::class.createIntent())
            true
        }

        pdfLauncherIconPreference = preferenceScreen.findPreference<SwitchPreferenceCompat>(
            getString(R.string.pref_key_pdf_launcher_icon)
        )?.apply {
            val actual = PdfViewerContract.isLauncherIconEnabled(requireContext())
            isChecked = actual
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: false
                PdfViewerContract.setLauncherIconEnabled(requireContext(), enabled)
                true
            }
        }

        textEditorLauncherIconPreference = preferenceScreen.findPreference<SwitchPreferenceCompat>(
            getString(R.string.pref_key_text_editor_launcher_icon)
        )?.apply {
            val actual = TextEditorContract.isLauncherIconEnabled(requireContext())
            isChecked = actual
            setOnPreferenceChangeListener { _, newValue ->
                val enabled = newValue as? Boolean ?: false
                TextEditorContract.setLauncherIconEnabled(requireContext(), enabled)
                true
            }
        }

        preferenceScreen.findPreference<Preference>(
            getString(R.string.pref_key_backup_export)
        )?.setOnPreferenceClickListener {
            showExportPasswordDialog()
            true
        }

        preferenceScreen.findPreference<Preference>(
            getString(R.string.pref_key_backup_import)
        )?.setOnPreferenceClickListener {
            launchImportPicker()
            true
        }

        preferenceScreen.findPreference<Preference>(
            getString(R.string.pref_key_about)
        )?.apply {
            summary = "v${BuildConfig.VERSION_NAME}"
            setOnPreferenceClickListener {
                startActivitySafe(AboutActivity::class.createIntent())
                true
            }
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
        Settings.PDF_OPEN_IN_NEW_WINDOW.observe(viewLifecycleOwner, this::onPdfPrefChanged)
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
                val appCtx = ctx.applicationContext
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        PdfViewerContract.clearReadingHistory(appCtx)
                    }
                    if (isAdded) {
                        Toast.makeText(
                            requireContext(),
                            R.string.settings_pdf_viewer_clear_history_done,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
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

        updateStorageAnalyzerSummary()
        pdfLauncherIconPreference?.isChecked =
            PdfViewerContract.isLauncherIconEnabled(requireContext())
        textEditorLauncherIconPreference?.isChecked =
            TextEditorContract.isLauncherIconEnabled(requireContext())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Refresh locale preference summary because we aren't notified for an external change
            // between system default and the locale that's the current system default.
            localePreference.notifyChanged()
        }
    }

    private fun showExportPasswordDialog() {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * d).toInt(), (10 * d).toInt(), (22 * d).toInt(), 0)
        }
        val pwdInput = EditText(ctx).apply {
            hint = getString(R.string.backup_password_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
        }
        val confirmInput = EditText(ctx).apply {
            hint = getString(R.string.backup_password_confirm_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
        }
        layout.addView(pwdInput)
        layout.addView(confirmInput)

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.backup_password_dialog_title)
            .setMessage(R.string.backup_password_dialog_message)
            .setView(layout)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.backup_export_action) { _, _ ->
                val pwd = pwdInput.text?.toString().orEmpty()
                val confirm = confirmInput.text?.toString().orEmpty()
                if (pwd.isNotEmpty() && pwd != confirm) {
                    Toast.makeText(ctx, R.string.backup_password_mismatch, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (pwd.isEmpty() && SettingsBackupManager.hasNetworkServers(ctx)) {
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle(R.string.backup_plaintext_warning_title)
                        .setMessage(R.string.backup_plaintext_warning_message)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.backup_plaintext_export_anyway) { _, _ ->
                            pendingExportPassword = null
                            launchExportPicker()
                        }
                        .show()
                } else {
                    pendingExportPassword = pwd.ifEmpty { null }
                    launchExportPicker()
                }
            }
            .show()
    }

    private fun attemptImportBackup(rawText: String, password: String?) {
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                SettingsBackupManager.importFromText(ctx, rawText, password)
            }
            when (outcome) {
                SettingsBackupManager.ImportOutcome.Success -> {
                    Toast.makeText(ctx, R.string.backup_import_success, Toast.LENGTH_SHORT).show()
                    activity?.recreate()
                }
                SettingsBackupManager.ImportOutcome.PasswordRequired -> {
                    showImportPasswordDialog(rawText, wrongPrevious = false)
                }
                SettingsBackupManager.ImportOutcome.WrongPassword -> {
                    Toast.makeText(ctx, R.string.backup_import_wrong_password, Toast.LENGTH_SHORT)
                        .show()
                    showImportPasswordDialog(rawText, wrongPrevious = true)
                }
                SettingsBackupManager.ImportOutcome.InvalidFile -> {
                    Toast.makeText(ctx, R.string.backup_import_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showImportPasswordDialog(rawText: String, wrongPrevious: Boolean) {
        val ctx = context ?: return
        val d = resources.displayMetrics.density
        val input = EditText(ctx).apply {
            hint = getString(R.string.backup_password_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
            if (wrongPrevious) {
                error = getString(R.string.backup_import_wrong_password)
            }
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * d).toInt(), (10 * d).toInt(), (22 * d).toInt(), 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.backup_import_password_title)
            .setMessage(R.string.backup_import_password_message)
            .setView(box)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.backup_import_action) { _, _ ->
                attemptImportBackup(rawText, input.text?.toString())
            }
            .show()
    }

    private fun updateStorageAnalyzerSummary() {
        val pref = storageAnalyzerPreference ?: return
        val ctx = context ?: return
        @Suppress("DEPRECATION")
        val primary = Environment.getExternalStorageDirectory().absolutePath
        val total = JavaFile.getTotalSpace(primary)
        if (total > 0L) {
            val free = JavaFile.getFreeSpace(primary)
            val freeStr = free.asFileSize().formatHumanReadable(ctx)
            val totalStr = total.asFileSize().formatHumanReadable(ctx)
            pref.summary = getString(R.string.home_storage_subtitle_format, freeStr, totalStr)
        } else {
            pref.setSummary(R.string.extra_features_storage_analyzer_summary)
        }
    }
}
