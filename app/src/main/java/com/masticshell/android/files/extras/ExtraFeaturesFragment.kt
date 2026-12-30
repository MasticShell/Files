/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.extras

import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.AttrRes
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.masticshell.android.files.R
import com.masticshell.android.files.analyzer.StorageAnalyzerActivity
import com.masticshell.android.files.databinding.ExtraFeaturesFragmentBinding
import com.masticshell.android.files.file.JavaFile
import com.masticshell.android.files.file.asFileSize
import com.masticshell.android.files.ftpserver.FtpServerActivity
import com.masticshell.android.files.ftpserver.FtpServerService
import com.masticshell.android.files.util.createIntent
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.startActivitySafe

class ExtraFeaturesFragment : Fragment() {
    private lateinit var binding: ExtraFeaturesFragmentBinding

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = ExtraFeaturesFragmentBinding.inflate(inflater, container, false)
        .also { binding = it }
        .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.setTitle(R.string.extra_features_title)
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.storageAnalyzerCard.setOnClickListener {
            startActivitySafe(StorageAnalyzerActivity.createIntent(requireContext()))
        }
        binding.ftpServerCard.setOnClickListener {
            startActivitySafe(FtpServerActivity::class.createIntent())
        }

        FtpServerService.stateLiveData.observe(viewLifecycleOwner) { state ->
            val running = state == FtpServerService.State.RUNNING ||
                state == FtpServerService.State.STARTING
            binding.ftpStateText.setText(
                if (running) R.string.extra_features_ftp_running
                else R.string.extra_features_ftp_stopped
            )
            binding.ftpStateBadge.setCardBackgroundColor(
                resolveAttrColor(
                    if (running) com.google.android.material.R.attr.colorPrimaryContainer
                    else com.google.android.material.R.attr.colorSurfaceContainerHighest
                )
            )
            binding.ftpStateText.setTextColor(
                resolveAttrColor(
                    if (running) com.google.android.material.R.attr.colorOnPrimaryContainer
                    else com.google.android.material.R.attr.colorOnSurfaceVariant
                )
            )
        }
    }

    override fun onResume() {
        super.onResume()
        updateStorageSummary()
    }

    private fun updateStorageSummary() {
        val context = requireContext()
        @Suppress("DEPRECATION")
        val primary = Environment.getExternalStorageDirectory().absolutePath
        val total = JavaFile.getTotalSpace(primary)
        if (total > 0L) {
            val free = JavaFile.getFreeSpace(primary)
            val freeStr = free.asFileSize().formatHumanReadable(context)
            val totalStr = total.asFileSize().formatHumanReadable(context)
            binding.storageAnalyzerSubtitle.text =
                getString(R.string.home_storage_subtitle_format, freeStr, totalStr)
        } else {
            binding.storageAnalyzerSubtitle.setText(R.string.extra_features_storage_analyzer_summary)
        }
    }

    private fun resolveAttrColor(@AttrRes attr: Int): Int =
        requireContext().getColorByAttr(attr)
}
