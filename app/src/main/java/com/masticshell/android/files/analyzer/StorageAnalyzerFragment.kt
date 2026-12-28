/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.analyzer

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Environment
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.google.android.material.card.MaterialCardView
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.StorageAnalyzerFragmentBinding
import com.masticshell.android.files.databinding.StorageBigFileItemBinding
import com.masticshell.android.files.file.MimeType
import com.masticshell.android.files.file.asFileSize
import com.masticshell.android.files.file.asMimeTypeOrNull
import com.masticshell.android.files.file.fileProviderUri
import com.masticshell.android.files.file.iconRes
import com.masticshell.android.files.filelist.FileListActivity
import com.masticshell.android.files.logging.AppLogStore
import com.masticshell.android.files.settings.DefaultAppCategory
import com.masticshell.android.files.settings.DefaultAppRule
import com.masticshell.android.files.settings.DefaultAppsStore
import com.masticshell.android.files.settings.Settings
import com.masticshell.android.files.util.withChooser
import com.masticshell.android.files.trash.TrashManager
import com.masticshell.android.files.trash.TrashUndoPillController
import com.masticshell.android.files.util.createViewIntent
import com.masticshell.android.files.util.extraPath
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.showToast
import com.masticshell.android.files.util.startActivitySafe
import com.masticshell.android.files.util.valueCompat
import com.masticshell.android.files.viewer.image.ImageViewerActivity
import com.masticshell.android.files.viewer.pdf.PdfViewerContract
import com.masticshell.android.files.viewer.text.TextEditorActivity
import com.masticshell.android.files.viewer.text.TextEditorContract
import com.masticshell.android.files.viewer.text.TextFileFormatHelper
import java8.nio.file.Paths
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class StorageAnalyzerFragment : Fragment() {
    private lateinit var binding: StorageAnalyzerFragmentBinding
    private lateinit var undoPillController: TrashUndoPillController
    private lateinit var filesAdapter: BigFilesAdapter

    private var volumePath: String = ""
    private var volumeTitle: String? = null
    private var scanJob: Job? = null
    private var currentResult: StorageScanResult? = null
    private var selectedCategory: StorageCategory? = null
    private val legendCards = mutableMapOf<StorageCategory, MaterialCardView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setHasOptionsMenu(true)
        @Suppress("DEPRECATION")
        val fallback = Environment.getExternalStorageDirectory().absolutePath
        volumePath = arguments?.getString(ARG_VOLUME_PATH) ?: fallback
        volumeTitle = arguments?.getString(ARG_VOLUME_TITLE)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = StorageAnalyzerFragmentBinding.inflate(inflater, container, false)
        .also { binding = it }
        .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.title = getString(R.string.storage_analyzer_title)
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar?.setDisplayHomeAsUpEnabled(true)
        if (!volumeTitle.isNullOrBlank()) {
            binding.toolbar.subtitle = volumeTitle
        }

        undoPillController = TrashUndoPillController(view.findViewById(R.id.trashUndoPill))
        filesAdapter = BigFilesAdapter(
            volumePath = volumePath,
            isDark = binding.donutChart.isDarkMode(),
            onOpenFile = { openScannedFile(it) },
            onOpenFolder = { openParentFolder(it) },
            onTrashFile = { trashScannedFile(it) }
        )
        binding.filesRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.filesRecyclerView.adapter = filesAdapter

        binding.clearFilterButton.setOnClickListener {
            selectCategory(null)
        }

        startScan(animateChart = true)
    }

    override fun onDestroyView() {
        scanJob?.cancel()
        scanJob = null
        undoPillController.dismiss(immediate = true)
        super.onDestroyView()
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)
        menu.add(0, MENU_REFRESH, 0, R.string.storage_analyzer_refresh)
            .setIcon(R.drawable.reset_icon_white_24dp)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.findItem(MENU_REFRESH)?.icon?.setTint(
            resolveAttrColor(androidx.appcompat.R.attr.colorControlNormal)
        )
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            MENU_REFRESH -> {
                startScan(animateChart = true)
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun startScan(animateChart: Boolean) {
        scanJob?.cancel()
        if (currentResult == null) {
            binding.loadingLayout.isVisible = true
            binding.contentScrollView.isVisible = false
        }
        val appCtx = requireContext().applicationContext
        var animatedOnce = false
        scanJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = StorageScanner.scanHybrid(appCtx, volumePath) { partial ->
                currentResult = partial
                binding.loadingLayout.isVisible = false
                binding.contentScrollView.isVisible = true
                binding.toolbar.subtitle = getString(R.string.storage_analyzer_refining)
                renderResult(partial, animateChart = animateChart && !animatedOnce)
                animatedOnce = true
            }
            currentResult = result
            binding.loadingLayout.isVisible = false
            binding.contentScrollView.isVisible = true
            binding.toolbar.subtitle = volumeTitle?.takeIf { it.isNotBlank() }
            renderResult(result, animateChart = animateChart && !animatedOnce)
        }
    }

    private fun renderResult(result: StorageScanResult, animateChart: Boolean) {
        val context = requireContext()
        val isDark = binding.donutChart.isDarkMode()

        val usedStr = result.usedBytes.asFileSize().formatHumanReadable(context)
        val totalStr = result.totalBytes.asFileSize().formatHumanReadable(context)
        val freeStr = result.freeBytes.asFileSize().formatHumanReadable(context)
        binding.summaryText.text = getString(R.string.storage_analyzer_used_format, usedStr, totalStr)
        binding.freeText.text = "${getString(R.string.storage_analyzer_cat_free)} : $freeStr"

        val slices = StorageCategory.entries.map { cat ->
            StorageDonutChartView.Slice(
                category = cat,
                bytes = result.categoryBytes[cat] ?: 0L,
                color = cat.color(isDark)
            )
        }
        val (primary, secondary) = centerLabelsFor(result, selectedCategory)
        binding.donutChart.setData(
            slices = slices,
            totalBytes = result.totalBytes,
            primaryText = primary,
            secondaryText = secondary,
            animate = animateChart
        )

        buildLegend(result, isDark)
        applyCategoryFilter(result)
    }

    private fun centerLabelsFor(
        result: StorageScanResult,
        category: StorageCategory?
    ): Pair<String, String> {
        val context = requireContext()
        return if (category == null) {
            val pct = if (result.totalBytes > 0L) {
                ((result.usedBytes * 100.0) / result.totalBytes).roundToInt().coerceIn(0, 100)
            } else 0
            getString(R.string.storage_analyzer_percent_format, pct) to
                getString(R.string.storage_analyzer_used_label)
        } else {
            val bytes = result.categoryBytes[category] ?: 0L
            bytes.asFileSize().formatHumanReadable(context) to getString(category.labelRes)
        }
    }

    private fun buildLegend(result: StorageScanResult, isDark: Boolean) {
        val context = requireContext()
        val d = resources.displayMetrics.density
        val container = binding.legendContainer
        container.removeAllViews()
        legendCards.clear()

        val items = StorageCategory.entries
        var i = 0
        while (i < items.size) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (6 * d).toInt()
                }
            }
            for (col in 0..1) {
                val idx = i + col
                if (idx >= items.size) {
                    val spacer = View(context)
                    spacer.layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply {
                        marginStart = (3 * d).toInt()
                    }
                    row.addView(spacer)
                    continue
                }
                val cat = items[idx]
                val bytes = result.categoryBytes[cat] ?: 0L
                val card = MaterialCardView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (col == 0) marginEnd = (3 * d).toInt() else marginStart = (3 * d).toInt()
                    }
                    radius = 14f * d
                    cardElevation = 0f
                    strokeWidth = 0
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        selectCategory(if (selectedCategory == cat) null else cat)
                    }
                }
                val inner = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
                }
                val dot = View(context).apply {
                    val s = (10 * d).toInt()
                    layoutParams = LinearLayout.LayoutParams(s, s)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(cat.color(isDark))
                    }
                }
                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = (8 * d).toInt()
                    }
                }
                val labelView = TextView(context).apply {
                    text = getString(cat.labelRes)
                    textSize = 12.5f
                    setTextColor(resolveAttrColor(android.R.attr.textColorPrimary))
                    maxLines = 1
                }
                val sizeView = TextView(context).apply {
                    text = bytes.asFileSize().formatHumanReadable(context)
                    textSize = 11.5f
                    setTextColor(resolveAttrColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
                    maxLines = 1
                }
                textCol.addView(labelView)
                textCol.addView(sizeView)
                inner.addView(dot)
                inner.addView(textCol)
                card.addView(inner)
                row.addView(card)
                legendCards[cat] = card
            }
            container.addView(row)
            i += 2
        }
        updateLegendSelectionStyles()
    }

    private fun updateLegendSelectionStyles() {
        val selectedBg = resolveAttrColor(com.google.android.material.R.attr.colorSecondaryContainer)
        val defaultBg = resolveAttrColor(com.google.android.material.R.attr.colorSurfaceContainerHigh)
        for ((cat, card) in legendCards) {
            card.setCardBackgroundColor(if (cat == selectedCategory) selectedBg else defaultBg)
        }
    }

    private fun selectCategory(category: StorageCategory?) {
        selectedCategory = category
        val result = currentResult ?: return
        val (primary, secondary) = centerLabelsFor(result, category)
        binding.donutChart.setSelectedCategory(category, primary, secondary)
        updateLegendSelectionStyles()
        applyCategoryFilter(result)
    }

    private fun applyCategoryFilter(result: StorageScanResult) {
        val cat = selectedCategory
        val list = if (cat == null) {
            result.largestFiles
        } else {
            result.largestByCategory[cat].orEmpty()
        }
        filesAdapter.submitList(list)
        binding.clearFilterButton.isVisible = cat != null
        binding.largeFilesTitle.text = if (cat == null) {
            getString(R.string.storage_analyzer_large_files_title)
        } else {
            "${getString(R.string.storage_analyzer_large_files_title)} • ${getString(cat.labelRes)}"
        }
        binding.emptyCategoryText.isVisible = list.isEmpty()
        binding.filesRecyclerView.isVisible = list.isNotEmpty()
    }

    private fun openScannedFile(item: ScannedFile) {
        val ctx = requireContext()
        val path = Paths.get(item.file.absolutePath)
        val mimeType = guessMimeType(item.extension)
        val rule = DefaultAppsStore.resolveRule(ctx, mimeType, item.extension)
        val useBuiltInPdf = mimeType == MimeType.PDF &&
            (rule == DefaultAppRule.BuiltIn ||
                (rule == DefaultAppRule.Default && Settings.USE_BUILT_IN_PDF_VIEWER.valueCompat))
        if (useBuiltInPdf) {
            PdfViewerContract.launchOrFocus(
                activity = requireActivity(),
                uri = path.fileProviderUri,
                displayName = item.name,
                displayPath = item.file.absolutePath,
                fileSize = item.sizeBytes,
                onLaunch = { startActivitySafe(it) }
            )
            return
        }
        val category = DefaultAppCategory.fromMimeAndExt(mimeType, item.extension)
        val isTextLike = category == DefaultAppCategory.TEXT ||
            TextFileFormatHelper.isEditableTextFileName(item.name)
        val intent = path.fileProviderUri.createViewIntent(mimeType)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            .apply {
                if (mimeType != MimeType.PDF) {
                    extraPath = path
                }
                when (rule) {
                    DefaultAppRule.BuiltIn -> {
                        when (category) {
                            DefaultAppCategory.IMAGES ->
                                setClass(ctx, ImageViewerActivity::class.java)
                            DefaultAppCategory.TEXT ->
                                setClass(ctx, TextEditorActivity::class.java)
                            else -> if (isTextLike) {
                                setClass(ctx, TextEditorActivity::class.java)
                            }
                        }
                    }
                    DefaultAppRule.Default -> {
                        if (isTextLike) {
                            val resolved = try {
                                @Suppress("DEPRECATION")
                                ctx.packageManager.resolveActivity(
                                    this,
                                    PackageManager.MATCH_DEFAULT_ONLY
                                )?.activityInfo
                            } catch (_: Exception) {
                                null
                            }
                            if (resolved?.packageName == ctx.packageName &&
                                resolved.name == TextEditorActivity::class.java.name
                            ) {
                                setClass(ctx, TextEditorActivity::class.java)
                            }
                        }
                    }
                    is DefaultAppRule.ExternalApp -> {
                        if (DefaultAppsStore.isComponentInstalled(ctx, rule)) {
                            component = ComponentName(rule.packageName, rule.activityName)
                        }
                    }
                    else -> {}
                }
            }
            .let { if (rule == DefaultAppRule.AlwaysAsk) it.withChooser() else it }
        if (rule != DefaultAppRule.AlwaysAsk &&
            intent.component?.className == TextEditorActivity::class.java.name
        ) {
            TextEditorContract.launchOrFocusIntent(
                activity = requireActivity(),
                intent = intent,
                onLaunch = { startActivitySafe(it) }
            )
            return
        }
        startActivitySafe(intent)
    }

    private fun openParentFolder(item: ScannedFile) {
        val parent = item.file.parentFile ?: return
        val parentPath = Paths.get(parent.absolutePath)
        val filePath = Paths.get(item.file.absolutePath)
        AppLogStore.logActivity(
            requireContext(),
            "ANALYZER",
            "Open parent folder: ${parent.absolutePath} (highlight=${item.file.absolutePath})"
        )
        startActivitySafe(
            FileListActivity.createViewIntent(
                path = parentPath,
                highlightPath = filePath,
                returnToCaller = true
            )
        )
    }

    private fun trashScannedFile(item: ScannedFile) {
        val ctx = requireContext().applicationContext
        val mime = guessMimeType(item.extension).value
        // Optimistic instant removal on frame 1.
        applyLocalRemoval(item)
        viewLifecycleOwner.lifecycleScope.launch {
            val moved = TrashManager.moveLocalFileToTrash(ctx, item.file, mime)
            if (moved == null) {
                if (item.file.exists()) {
                    applyLocalRestore(item)
                    showToast(R.string.trash_move_failed)
                }
                return@launch
            }
            val msg = getString(R.string.trash_moved_single, moved.displayName)
            undoPillController.show(msg, listOf(moved)) { entries ->
                // Optimistic instant restore on frame 1.
                applyLocalRestore(item)
                viewLifecycleOwner.lifecycleScope.launch {
                    val restored = TrashManager.restore(ctx, entries)
                    if (restored > 0) {
                        showToast(
                            resources.getQuantityString(
                                R.plurals.trash_restored_format, restored, restored
                            )
                        )
                    } else {
                        startScan(animateChart = false)
                    }
                }
            }
        }
    }

    private fun applyLocalRemoval(removed: ScannedFile) {
        val old = currentResult ?: return
        val newCatBytes = old.categoryBytes.toMutableMap()
        newCatBytes[removed.category] =
            ((newCatBytes[removed.category] ?: 0L) - removed.sizeBytes).coerceAtLeast(0L)
        val newByCat = old.largestByCategory.mapValues { (_, list) ->
            list.filterNot { it.file.absolutePath == removed.file.absolutePath }
        }
        val updated = old.copy(
            categoryBytes = newCatBytes,
            largestFiles = old.largestFiles.filterNot {
                it.file.absolutePath == removed.file.absolutePath
            },
            largestByCategory = newByCat
        )
        currentResult = updated
        renderResult(updated, animateChart = false)
    }

    private fun applyLocalRestore(restored: ScannedFile) {
        val old = currentResult ?: return
        val targetPath = restored.file.absolutePath
        if (old.largestFiles.any { it.file.absolutePath == targetPath } &&
            old.largestByCategory[restored.category]?.any { it.file.absolutePath == targetPath } == true
        ) {
            return
        }
        val newCatBytes = old.categoryBytes.toMutableMap()
        newCatBytes[restored.category] = (newCatBytes[restored.category] ?: 0L) + restored.sizeBytes
        val newLargest = if (old.largestFiles.none { it.file.absolutePath == targetPath }) {
            (old.largestFiles + restored).sortedByDescending { it.sizeBytes }
        } else {
            old.largestFiles
        }
        val newByCat = old.largestByCategory.toMutableMap()
        val catList = newByCat[restored.category].orEmpty()
        if (catList.none { it.file.absolutePath == targetPath }) {
            newByCat[restored.category] = (catList + restored).sortedByDescending { it.sizeBytes }
        }
        val updated = old.copy(
            categoryBytes = newCatBytes,
            largestFiles = newLargest,
            largestByCategory = newByCat
        )
        currentResult = updated
        renderResult(updated, animateChart = false)
    }

    private fun resolveAttrColor(@AttrRes attr: Int): Int =
        requireContext().getColorByAttr(attr)

    private class BigFilesAdapter(
        private val volumePath: String,
        private val isDark: Boolean,
        private val onOpenFile: (ScannedFile) -> Unit,
        private val onOpenFolder: (ScannedFile) -> Unit,
        private val onTrashFile: (ScannedFile) -> Unit
    ) : ListAdapter<ScannedFile, BigFilesAdapter.ViewHolder>(DIFF) {

        private val cleanRoot = volumePath.trimEnd('/')

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = StorageBigFileItemBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = getItem(position)
            val b = holder.binding
            val context = b.root.context

            b.nameText.text = item.name
            val sizeStr = item.sizeBytes.asFileSize().formatHumanReadable(context)
            val rawParent = item.file.parent ?: "/"
            val relParent = when {
                rawParent == cleanRoot -> "/"
                rawParent.startsWith("$cleanRoot/") -> rawParent.removePrefix("$cleanRoot/")
                else -> rawParent
            }
            b.subtitleText.text = "$sizeStr • $relParent"

            val mime = guessMimeType(item.extension)
            b.iconImage.setImageResource(mime.iconRes)
            b.iconImage.imageTintList = ColorStateList.valueOf(item.category.color(isDark))
            b.iconImage.isVisible = true

            b.thumbnailImage.dispose()
            b.thumbnailImage.setImageDrawable(null)
            if (item.category == StorageCategory.IMAGES) {
                b.thumbnailImage.isVisible = true
                b.thumbnailImage.load(item.file) {
                    crossfade(false)
                    size(120, 120)
                    listener(
                        onSuccess = { _, _ -> b.iconImage.isVisible = false },
                        onError = { _, _ -> b.thumbnailImage.isVisible = false }
                    )
                }
            } else {
                b.thumbnailImage.isVisible = false
            }

            b.card.setOnClickListener { onOpenFile(item) }
            b.openFolderButton.setOnClickListener { onOpenFolder(item) }
            b.trashButton.setOnClickListener { onTrashFile(item) }
        }

        class ViewHolder(val binding: StorageBigFileItemBinding) : RecyclerView.ViewHolder(binding.root)

        companion object {
            private val DIFF = object : DiffUtil.ItemCallback<ScannedFile>() {
                override fun areItemsTheSame(oldItem: ScannedFile, newItem: ScannedFile): Boolean =
                    oldItem.file.absolutePath == newItem.file.absolutePath

                override fun areContentsTheSame(oldItem: ScannedFile, newItem: ScannedFile): Boolean =
                    oldItem == newItem
            }
        }
    }

    companion object {
        private const val ARG_VOLUME_PATH = "volume_path"
        private const val ARG_VOLUME_TITLE = "volume_title"
        private const val MENU_REFRESH = 101

        private fun guessMimeType(extension: String): MimeType {
            if (extension.isBlank()) return MimeType.GENERIC
            val lower = extension.lowercase(java.util.Locale.ROOT)
            if (lower == "pdf") return MimeType.PDF
            if (lower == "apk") return MimeType.APK
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(lower)
                ?.asMimeTypeOrNull() ?: MimeType.GENERIC
        }

        fun newInstance(volumePath: String, volumeTitle: String?): StorageAnalyzerFragment =
            StorageAnalyzerFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_VOLUME_PATH, volumePath)
                    if (volumeTitle != null) putString(ARG_VOLUME_TITLE, volumeTitle)
                }
            }
    }
}
