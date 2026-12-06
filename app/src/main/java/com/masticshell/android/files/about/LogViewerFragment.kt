/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.about

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.masticshell.android.files.R
import com.masticshell.android.files.app.clipboardManager
import com.masticshell.android.files.databinding.LogViewerFragmentBinding
import com.masticshell.android.files.file.MimeType
import com.masticshell.android.files.file.fileProviderUri
import com.masticshell.android.files.filelist.FileListActivity
import com.masticshell.android.files.logging.AppLogStore
import com.masticshell.android.files.logging.LogKind
import com.masticshell.android.files.logging.LogRecord
import com.masticshell.android.files.util.copyText
import com.masticshell.android.files.util.createSendStreamIntent
import com.masticshell.android.files.util.extraPath
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.startActivitySafe
import com.masticshell.android.files.util.withChooser
import java8.nio.file.Paths
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LogViewerFragment : Fragment() {
    private lateinit var binding: LogViewerFragmentBinding
    private lateinit var adapter: LogRecordAdapter

    private var activeKind: LogKind = LogKind.ACTIVITY
    private var currentRecords: List<LogRecord> = emptyList()

    private val exportWithFilesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        exportLogToResult(data.data, data.extraPath?.toString())
    }

    private val fallbackExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        exportLogToResult(uri, null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val raw = arguments?.getString(ARG_KIND)
        activeKind = runCatching { LogKind.valueOf(raw ?: "") }.getOrDefault(LogKind.ACTIVITY)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = LogViewerFragmentBinding.inflate(inflater, container, false)
        .also { binding = it }
        .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.setTitle(R.string.log_viewer_title)
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar?.setDisplayHomeAsUpEnabled(true)

        adapter = LogRecordAdapter { rec ->
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            val txt = buildString {
                append('[')
                append(fmt.format(Date(rec.timestampMs)))
                append("] [")
                append(rec.tag)
                append("] ")
                append(rec.message)
                if (!rec.detail.isNullOrBlank()) {
                    append('\n').append(rec.detail)
                }
            }
            clipboardManager.copyText(txt, requireContext())
            Toast.makeText(requireContext(), R.string.log_viewer_entry_copied, Toast.LENGTH_SHORT)
                .show()
        }
        binding.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerView.adapter = adapter

        binding.activityTabPill.setOnClickListener { switchKind(LogKind.ACTIVITY) }
        binding.errorsTabPill.setOnClickListener { switchKind(LogKind.ERROR) }
        binding.durationButton.setOnClickListener { showRetentionDialog() }

        binding.copyButton.setOnClickListener {
            if (currentRecords.isEmpty()) {
                Toast.makeText(requireContext(), R.string.log_viewer_share_empty, Toast.LENGTH_SHORT)
                    .show()
                return@setOnClickListener
            }
            val ctx = requireContext()
            val text = AppLogStore.formatAsPlainText(ctx, activeKind, currentRecords)
            clipboardManager.copyText(text, ctx)
            Toast.makeText(ctx, R.string.log_viewer_copied, Toast.LENGTH_SHORT).show()
        }
        binding.shareButton.setOnClickListener {
            shareLogAsTxtFile(this, activeKind, currentRecords)
        }
        binding.exportButton.setOnClickListener {
            val fileName = AppLogStore.suggestedExportFileName(requireContext(), activeKind)
            val intent = FileListActivity.createPickCreateDocumentIntent("text/plain", fileName)
            try {
                exportWithFilesLauncher.launch(intent)
            } catch (_: Exception) {
                fallbackExportLauncher.launch(fileName)
            }
        }
        binding.clearButton.setOnClickListener {
            if (currentRecords.isEmpty()) return@setOnClickListener
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.log_viewer_clear_confirm_title)
                .setMessage(R.string.log_viewer_clear_confirm_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.log_viewer_action_clear) { _, _ ->
                    val ctx = requireContext().applicationContext
                    viewLifecycleOwner.lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            AppLogStore.clear(ctx, activeKind)
                        }
                        Toast.makeText(ctx, R.string.log_viewer_cleared, Toast.LENGTH_SHORT).show()
                        loadRecords()
                    }
                }
                .show()
        }

        updateTabStyles()
        loadRecords()
    }

    private fun switchKind(kind: LogKind) {
        if (activeKind == kind) return
        activeKind = kind
        updateTabStyles()
        loadRecords()
    }

    private fun updateTabStyles() {
        val ctx = requireContext()
        val activeBg = ctx.getColorByAttr(com.google.android.material.R.attr.colorSecondaryContainer)
        val activeFg = ctx.getColorByAttr(com.google.android.material.R.attr.colorOnSecondaryContainer)
        val inactiveBg = ctx.getColorByAttr(com.google.android.material.R.attr.colorSurfaceContainerHigh)
        val inactiveFg = ctx.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)

        val actHours = AppLogStore.getActivityRetentionHours(ctx)
        val errDays = AppLogStore.getErrorRetentionDays(ctx)
        val actShort = formatActivityDuration(ctx, actHours, short = true)
        val actFull = formatActivityDuration(ctx, actHours, short = false)
        val errShort = formatErrorDuration(ctx, errDays, short = true)
        val errFull = formatErrorDuration(ctx, errDays, short = false)

        val isActivity = activeKind == LogKind.ACTIVITY
        binding.activityTabText.text = getString(R.string.log_viewer_tab_activity_format, actShort)
        binding.errorsTabText.text = getString(R.string.log_viewer_tab_errors_format, errShort)
        binding.activityTabPill.setCardBackgroundColor(if (isActivity) activeBg else inactiveBg)
        binding.activityTabText.setTextColor(if (isActivity) activeFg else inactiveFg)
        binding.errorsTabPill.setCardBackgroundColor(if (!isActivity) activeBg else inactiveBg)
        binding.errorsTabText.setTextColor(if (!isActivity) activeFg else inactiveFg)
        binding.infoText.text = when {
            isActivity -> getString(R.string.log_viewer_activity_info_format, actFull)
            errDays <= 0 -> getString(R.string.log_viewer_errors_info_unlimited)
            else -> getString(R.string.log_viewer_errors_info_format, errFull)
        }
        binding.durationButtonText.text = getString(
            R.string.log_viewer_duration_pill_format,
            if (isActivity) actShort else errShort
        )
    }

    private fun showRetentionDialog() {
        val ctx = requireContext()
        val appCtx = ctx.applicationContext
        val kind = activeKind
        if (kind == LogKind.ACTIVITY) {
            val options = AppLogStore.ACTIVITY_HOUR_OPTIONS
            val current = AppLogStore.getActivityRetentionHours(appCtx)
            val checkedIdx = options.indexOf(current).coerceAtLeast(0)
            val labels = Array(options.size) { i ->
                val h = options[i]
                val base = formatActivityDuration(ctx, h, short = false)
                if (h == AppLogStore.DEFAULT_ACTIVITY_HOURS) {
                    getString(R.string.log_viewer_duration_default_suffix, base)
                } else {
                    base
                }
            }
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.log_viewer_duration_dialog_activity_title)
                .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                    val chosen = options[which]
                    dialog.dismiss()
                    viewLifecycleOwner.lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            AppLogStore.setActivityRetentionHours(appCtx, chosen)
                        }
                        if (!isAdded) return@launch
                        val label = formatActivityDuration(requireContext(), chosen, short = false)
                        Toast.makeText(
                            appCtx,
                            getString(R.string.log_viewer_duration_updated, label),
                            Toast.LENGTH_SHORT
                        ).show()
                        updateTabStyles()
                        loadRecords()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        } else {
            val options = AppLogStore.ERROR_DAY_OPTIONS
            val current = AppLogStore.getErrorRetentionDays(appCtx)
            val checkedIdx = options.indexOf(current).coerceAtLeast(0)
            val labels = Array(options.size) { i ->
                val d = options[i]
                val base = formatErrorDuration(ctx, d, short = false)
                if (d == AppLogStore.DEFAULT_ERROR_DAYS) {
                    getString(R.string.log_viewer_duration_default_suffix, base)
                } else {
                    base
                }
            }
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.log_viewer_duration_dialog_errors_title)
                .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                    val chosen = options[which]
                    dialog.dismiss()
                    viewLifecycleOwner.lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            AppLogStore.setErrorRetentionDays(appCtx, chosen)
                        }
                        if (!isAdded) return@launch
                        val label = formatErrorDuration(requireContext(), chosen, short = false)
                        Toast.makeText(
                            appCtx,
                            getString(R.string.log_viewer_duration_updated, label),
                            Toast.LENGTH_SHORT
                        ).show()
                        updateTabStyles()
                        loadRecords()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun loadRecords() {
        val kind = activeKind
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) {
                AppLogStore.readRecords(ctx, kind)
            }
            if (activeKind != kind) return@launch
            currentRecords = list
            adapter.submit(list)
            val isEmpty = list.isEmpty()
            binding.emptyText.text = if (kind == LogKind.ACTIVITY) {
                val h = AppLogStore.getActivityRetentionHours(ctx)
                getString(
                    R.string.log_viewer_empty_activity_format,
                    formatActivityDuration(requireContext(), h, short = false)
                )
            } else {
                getString(R.string.log_viewer_empty_errors)
            }
            binding.emptyText.isVisible = isEmpty
            binding.recyclerView.isVisible = !isEmpty
            binding.toolbar.subtitle = if (isEmpty) {
                getString(R.string.about_log_empty_count)
            } else {
                resources.getQuantityString(R.plurals.about_log_count_format, list.size, list.size)
            }
        }
    }

    private fun exportLogToResult(uri: Uri?, directPath: String?) {
        val ctx = requireContext().applicationContext
        val kind = activeKind
        val snapshot = currentRecords
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val text = AppLogStore.formatAsPlainText(ctx, kind, snapshot)
                try {
                    if (directPath != null && directPath.startsWith("/")) {
                        val file = File(directPath)
                        file.parentFile?.mkdirs()
                        file.writeText(text, Charsets.UTF_8)
                        true
                    } else if (uri != null) {
                        ctx.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                            out.write(text.toByteArray(Charsets.UTF_8))
                            out.flush()
                        } != null
                    } else {
                        false
                    }
                } catch (e: Exception) {
                    AppLogStore.logError(ctx, "LOG_EXPORT", "Failed exporting log", e)
                    false
                }
            }
            Toast.makeText(
                ctx,
                if (ok) R.string.log_viewer_exported else R.string.log_viewer_export_failed,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private class LogRecordAdapter(
        private val onClick: (LogRecord) -> Unit
    ) : RecyclerView.Adapter<LogRecordAdapter.VH>() {

        private val dateFormat = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault())
        private var items: List<LogRecord> = emptyList()

        fun submit(newItems: List<LogRecord>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ctx = parent.context
            val d = ctx.resources.displayMetrics.density
            val card = MaterialCardView(ctx).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (6 * d).toInt()
                }
                radius = 14f * d
                cardElevation = 0f
                strokeWidth = 0
                isClickable = true
                isFocusable = true
                setCardBackgroundColor(
                    ctx.getColorByAttr(com.google.android.material.R.attr.colorSurfaceContainerLow)
                )
            }
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((12 * d).toInt(), (9 * d).toInt(), (12 * d).toInt(), (9 * d).toInt())
            }
            val meta = TextView(ctx).apply {
                textSize = 11f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            val msg = TextView(ctx).apply {
                textSize = 12.5f
                setTextColor(ctx.getColorByAttr(android.R.attr.textColorPrimary))
                setPadding(0, (2 * d).toInt(), 0, 0)
            }
            val det = TextView(ctx).apply {
                textSize = 10.5f
                typeface = Typeface.MONOSPACE
                setTextColor(
                    ctx.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
                )
                setPadding(0, (5 * d).toInt(), 0, 0)
                maxLines = 8
            }
            col.addView(meta)
            col.addView(msg)
            col.addView(det)
            card.addView(col)
            return VH(card, meta, msg, det)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val r = items[position]
            val ctx = holder.card.context
            val isErr = r.tag.startsWith("CRASH") || r.tag.startsWith("ERROR")
            holder.meta.text = "${dateFormat.format(Date(r.timestampMs))}  •  ${r.tag}"
            holder.meta.setTextColor(
                ctx.getColorByAttr(
                    if (isErr) androidx.appcompat.R.attr.colorError
                    else androidx.appcompat.R.attr.colorPrimary
                )
            )
            holder.msg.text = r.message
            holder.det.isVisible = !r.detail.isNullOrBlank()
            holder.det.text = r.detail.orEmpty()
            holder.card.setOnClickListener { onClick(r) }
        }

        class VH(
            val card: MaterialCardView,
            val meta: TextView,
            val msg: TextView,
            val det: TextView
        ) : RecyclerView.ViewHolder(card)
    }

    companion object {
        private const val ARG_KIND = "kind"

        fun newInstance(kind: LogKind): LogViewerFragment = LogViewerFragment().apply {
            arguments = Bundle().apply { putString(ARG_KIND, kind.name) }
        }

        fun formatActivityDuration(context: Context, hours: Int, short: Boolean): String = when {
            hours == 1 -> if (short) {
                context.getString(R.string.log_duration_hours_short, 1)
            } else {
                context.getString(R.string.log_duration_hours_1)
            }
            hours in 2..<24 || hours % 24 != 0 -> if (short) {
                context.getString(R.string.log_duration_hours_short, hours)
            } else {
                context.getString(R.string.log_duration_hours_many, hours)
            }
            hours == 24 -> if (short) {
                context.getString(R.string.log_duration_hours_short, 24)
            } else {
                context.getString(R.string.log_duration_hours_many, 24)
            }
            else -> {
                val days = hours / 24
                if (short) {
                    context.getString(R.string.log_duration_days_short, days)
                } else {
                    context.getString(R.string.log_duration_days_many, days)
                }
            }
        }

        fun formatErrorDuration(context: Context, days: Int, short: Boolean): String = when {
            days <= 0 -> context.getString(
                if (short) R.string.log_duration_unlimited_short else R.string.log_duration_unlimited
            )
            days == 1 -> if (short) {
                context.getString(R.string.log_duration_days_short, 1)
            } else {
                context.getString(R.string.log_duration_days_1)
            }
            days == 365 -> context.getString(R.string.log_duration_years_1)
            days == 30 -> context.getString(R.string.log_duration_months_1)
            days % 30 == 0 -> context.getString(R.string.log_duration_months_many, days / 30)
            else -> if (short) {
                context.getString(R.string.log_duration_days_short, days)
            } else {
                context.getString(R.string.log_duration_days_many, days)
            }
        }

        fun shareLogAsTxtFile(
            fragment: Fragment,
            kind: LogKind,
            preloadedRecords: List<LogRecord>? = null
        ) {
            val ctx = fragment.context ?: return
            val appCtx = ctx.applicationContext
            fragment.viewLifecycleOwner.lifecycleScope.launch {
                val file = withContext(Dispatchers.IO) {
                    val records = preloadedRecords ?: AppLogStore.readRecords(appCtx, kind)
                    if (records.isEmpty()) {
                        null to true
                    } else {
                        AppLogStore.writeShareTempFile(appCtx, kind, records) to false
                    }
                }
                val (tempFile, wasEmpty) = file
                if (wasEmpty) {
                    Toast.makeText(appCtx, R.string.log_viewer_share_empty, Toast.LENGTH_SHORT)
                        .show()
                    return@launch
                }
                if (tempFile == null) {
                    Toast.makeText(appCtx, R.string.log_viewer_share_failed, Toast.LENGTH_SHORT)
                        .show()
                    return@launch
                }
                if (!fragment.isAdded) return@launch
                val uri = Paths.get(tempFile.absolutePath).fileProviderUri
                val sendIntent = uri.createSendStreamIntent(MimeType.TEXT_PLAIN).apply {
                    putExtra(Intent.EXTRA_SUBJECT, tempFile.name)
                }.withChooser(fragment.getString(R.string.log_viewer_action_share))
                fragment.startActivitySafe(sendIntent)
            }
        }
    }
}
