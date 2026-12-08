/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.about

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.AboutFragmentBinding
import com.masticshell.android.files.logging.AppLogStore
import com.masticshell.android.files.logging.LogKind
import com.masticshell.android.files.settings.Settings
import com.masticshell.android.files.ui.LicensesDialogFragment
import com.masticshell.android.files.util.createViewIntent
import com.masticshell.android.files.util.isMaterial3Theme
import com.masticshell.android.files.util.startActivitySafe
import com.masticshell.android.files.viewer.pdf.PdfViewerContract
import com.masticshell.android.files.viewer.text.TextEditorContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AboutFragment : Fragment() {
    private lateinit var binding: AboutFragmentBinding
    private lateinit var pdfSubAppSwitch: CompoundButton
    private lateinit var editorSubAppSwitch: CompoundButton

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        AboutFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        binding.gitHubLayout.setOnClickListener { startActivitySafe(GITHUB_URI.createViewIntent()) }
        binding.licensesLayout.setOnClickListener { LicensesDialogFragment.show(this) }
        binding.authorGitHubLayout.setOnClickListener {
            startActivitySafe(AUTHOR_GITHUB_URI.createViewIntent())
        }
        setupSubAppSwitches()
        binding.activityLogLayout.setOnClickListener {
            startActivitySafe(LogViewerActivity.createIntent(requireContext(), LogKind.ACTIVITY))
        }
        binding.activityLogShareButton.setOnClickListener {
            LogViewerFragment.shareLogAsTxtFile(this, LogKind.ACTIVITY)
        }
        binding.errorLogLayout.setOnClickListener {
            startActivitySafe(LogViewerActivity.createIntent(requireContext(), LogKind.ERROR))
        }
        binding.errorLogShareButton.setOnClickListener {
            LogViewerFragment.shareLogAsTxtFile(this, LogKind.ERROR)
        }
    }

    override fun onResume() {
        super.onResume()
        val ctx = requireContext().applicationContext
        if (this::pdfSubAppSwitch.isInitialized) {
            pdfSubAppSwitch.isChecked = PdfViewerContract.isLauncherIconEnabled(ctx)
        }
        if (this::editorSubAppSwitch.isInitialized) {
            editorSubAppSwitch.isChecked = TextEditorContract.isLauncherIconEnabled(ctx)
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val stats = withContext(Dispatchers.IO) {
                Quad(
                    AppLogStore.countRecords(ctx, LogKind.ACTIVITY),
                    AppLogStore.countRecords(ctx, LogKind.ERROR),
                    AppLogStore.getActivityRetentionHours(ctx),
                    AppLogStore.getErrorRetentionDays(ctx)
                )
            }
            if (!isAdded) return@launch
            val uiCtx = requireContext()
            val actLabel = LogViewerFragment.formatActivityDuration(uiCtx, stats.actHours, short = false)
            val errLabel = LogViewerFragment.formatErrorDuration(uiCtx, stats.errDays, short = false)
            binding.activityLogTitle.text = getString(R.string.about_activity_log_title_format, actLabel)
            binding.errorLogTitle.text = getString(R.string.about_error_log_title_format, errLabel)

            val actBaseSummary = getString(R.string.about_activity_log_summary_format, actLabel)
            binding.activityLogSummary.text = if (stats.actCount == 0) {
                actBaseSummary
            } else {
                val c = resources.getQuantityString(R.plurals.about_log_count_format, stats.actCount, stats.actCount)
                "$c • $actBaseSummary"
            }

            val errBaseSummary = if (stats.errDays <= 0) {
                getString(R.string.about_error_log_summary_unlimited)
            } else {
                getString(R.string.about_error_log_summary_format, errLabel)
            }
            binding.errorLogSummary.text = if (stats.errCount == 0) {
                errBaseSummary
            } else {
                val c = resources.getQuantityString(R.plurals.about_log_count_format, stats.errCount, stats.errCount)
                "$c • $errBaseSummary"
            }
        }
    }

    private fun setupSubAppSwitches() {
        val ctx = requireContext()
        fun createSwitch(): CompoundButton = (
            if (ctx.isMaterial3Theme) MaterialSwitch(ctx) else SwitchCompat(ctx)
        ).apply {
            background = null
            isClickable = false
            isFocusable = false
        }

        pdfSubAppSwitch = createSwitch().also {
            binding.pdfSubAppSwitchContainer.removeAllViews()
            binding.pdfSubAppSwitchContainer.addView(it)
            it.isChecked = PdfViewerContract.isLauncherIconEnabled(ctx)
        }
        binding.pdfSubAppLayout.setOnClickListener {
            val enabled = !pdfSubAppSwitch.isChecked
            pdfSubAppSwitch.isChecked = enabled
            PdfViewerContract.setLauncherIconEnabled(ctx, enabled)
            Settings.PDF_LAUNCHER_ICON.putValue(enabled)
        }

        editorSubAppSwitch = createSwitch().also {
            binding.editorSubAppSwitchContainer.removeAllViews()
            binding.editorSubAppSwitchContainer.addView(it)
            it.isChecked = TextEditorContract.isLauncherIconEnabled(ctx)
        }
        binding.editorSubAppLayout.setOnClickListener {
            val enabled = !editorSubAppSwitch.isChecked
            editorSubAppSwitch.isChecked = enabled
            TextEditorContract.setLauncherIconEnabled(ctx, enabled)
            Settings.TEXT_EDITOR_LAUNCHER_ICON.putValue(enabled)
        }
    }

    private data class Quad(
        val actCount: Int,
        val errCount: Int,
        val actHours: Int,
        val errDays: Int
    )

    companion object {
        private val GITHUB_URI = Uri.parse("https://github.com/MasticShell/Files")
        private val AUTHOR_GITHUB_URI = Uri.parse("https://github.com/MasticShell")
    }
}
