/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.text.Editable
import android.text.TextWatcher
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.masticshell.android.files.R
import com.masticshell.android.files.app.AppActivity
import com.masticshell.android.files.databinding.TextEditorLauncherActivityBinding
import com.masticshell.android.files.databinding.TextEditorLauncherItemBinding
import com.masticshell.android.files.filelist.FileListActivity
import com.masticshell.android.files.util.extraPath
import com.masticshell.android.files.viewer.DocumentTabLogic
import com.masticshell.android.files.viewer.DocumentTaskRouter
import com.masticshell.android.files.viewer.DocumentViewerFamily
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * Standalone toggleable "Editor" ("Éditeur") hub launched from the optional app launcher icon,
 * modeled directly on the standalone PDF hub:
 * - Two-pass hybrid text/code discovery (MediaStore + fast storage walk)
 * - Recently edited files section with discreet format badges (TXT, JSON, MD, XML, ...)
 * - Instant accent-insensitive search, built-in Files picker to open existing files,
 *   and instant blank draft creation with Save-As only when saving.
 */
class TextEditorLauncherActivity : AppActivity() {

    private lateinit var binding: TextEditorLauncherActivityBinding
    private lateinit var adapter: TextFileAdapter

    private var allRecent: List<TextEntry> = emptyList()
    private var allDevice: List<TextEntry> = emptyList()
    private var searchOpen = false
    private var query = ""
    private var loadJob: Job? = null
    private var restoreCheckJob: Job? = null
    private var pendingRestoreCount = 0

    private lateinit var searchBackCallback: OnBackPressedCallback

    private val pickOpenWithFilesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val pickedPath = data.extraPath
        if (pickedPath != null) {
            launchEditorForPath(pickedPath)
        } else {
            data.data?.let(::launchEditorForUri)
        }
    }

    private val fallbackOpenDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
        }
        launchEditorForUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = TextEditorLauncherActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)

        searchBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                toggleSearch(false)
            }
        }
        onBackPressedDispatcher.addCallback(this, searchBackCallback)

        adapter = TextFileAdapter { entry ->
            launchEditorForPath(Paths.get(entry.displayPath))
        }
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter

        binding.openFileFab.setOnClickListener { openBuiltInFilesPicker() }
        binding.newFileButton.setOnClickListener { createNewTextFile() }
        binding.searchButton.setOnClickListener { toggleSearch(!searchOpen) }
        setupSessionRestorePill()

        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                query = s?.toString().orEmpty().trim()
                renderFiltered()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    override fun onResume() {
        super.onResume()
        loadTextFileLists()
        refreshSessionRestorePill()
    }

    override fun onDestroy() {
        loadJob?.cancel()
        loadJob = null
        restoreCheckJob?.cancel()
        restoreCheckJob = null
        super.onDestroy()
    }

    private fun setupSessionRestorePill() {
        val pill = binding.sessionRestorePillInclude
        pill.sessionRestoreIcon.setImageResource(R.drawable.text_file_icon_white_24dp)
        pill.sessionRestorePositiveButton.setOnClickListener {
            hideRestorePillUi(clearPendingCount = true)
            startActivity(TextEditorContract.createRestoreSessionIntent(this))
        }
        pill.sessionRestoreNegativeButton.setOnClickListener {
            hideRestorePillUi(clearPendingCount = true)
            TextTabSessionStore.clearSessionAsync(this)
        }
    }

    private fun refreshSessionRestorePill() {
        restoreCheckJob?.cancel()
        restoreCheckJob = lifecycleScope.launch {
            val hasAnyLive = DocumentTaskRouter.hasAnyLiveViewerTask(
                this@TextEditorLauncherActivity,
                DocumentViewerFamily.TEXT
            )
            if (hasAnyLive) {
                hideRestorePillUi(clearPendingCount = true)
                return@launch
            }
            val session = withContext(Dispatchers.IO) {
                TextTabSessionStore.loadValidatedSession(this@TextEditorLauncherActivity)
            }
            if (isDestroyed || isFinishing) return@launch
            val plan = DocumentTabLogic.evaluateRestoreSession(
                hasAnyViewerTaskInRecents = DocumentTaskRouter.hasAnyLiveViewerTask(
                    this@TextEditorLauncherActivity,
                    DocumentViewerFamily.TEXT
                ),
                validCanonicalKeys = session?.entries?.map { it.canonicalKey }.orEmpty(),
                savedActiveCanonicalKey = session?.activeCanonicalKey,
                savedActiveIndex = session?.activeIndex ?: 0
            )
            if (plan.shouldShowPill) {
                pendingRestoreCount = plan.validCount
                updateRestorePillVisibility()
            } else {
                hideRestorePillUi(clearPendingCount = true)
            }
        }
    }

    private fun updateRestorePillVisibility() {
        val pill = binding.sessionRestorePillInclude.sessionRestorePill
        val show = pendingRestoreCount >= 2 && !searchOpen
        if (show) {
            binding.sessionRestorePillInclude.sessionRestoreMessage.text =
                getString(R.string.session_restore_pill_message, pendingRestoreCount)
        }
        pill.isVisible = show
        val d = resources.displayMetrics.density
        val bottomPad = ((if (show) 168f else 96f) * d).toInt()
        binding.recyclerView.setPadding(
            binding.recyclerView.paddingLeft,
            binding.recyclerView.paddingTop,
            binding.recyclerView.paddingRight,
            bottomPad
        )
    }

    private fun hideRestorePillUi(clearPendingCount: Boolean) {
        if (clearPendingCount) pendingRestoreCount = 0
        if (this::binding.isInitialized) {
            updateRestorePillVisibility()
        }
    }

    private fun openBuiltInFilesPicker() {
        val mimes = arrayOf("text/*", "application/json", "application/xml", "*/*")
        val intent = FileListActivity.createPickOpenDocumentIntent(mimes)
        try {
            pickOpenWithFilesLauncher.launch(intent)
        } catch (_: Exception) {
            fallbackOpenDocumentLauncher.launch(mimes)
        }
    }

    private fun createNewTextFile() {
        hideRestorePillUi(clearPendingCount = true)
        TextEditorContract.launchOrCreateDraft(this)
    }

    private fun toggleSearch(open: Boolean) {
        searchOpen = open
        searchBackCallback.isEnabled = open
        binding.titleText.isVisible = !open
        binding.newFileButton.isVisible = !open
        binding.searchInput.isVisible = open
        binding.searchButton.setImageResource(
            if (open) R.drawable.close_icon_control_normal_24dp
            else R.drawable.search_icon_control_normal_24dp
        )
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (open) {
            binding.searchInput.requestFocus()
            @Suppress("DEPRECATION")
            imm?.showSoftInput(binding.searchInput, InputMethodManager.SHOW_IMPLICIT)
        } else {
            binding.searchInput.setText("")
            query = ""
            imm?.hideSoftInputFromWindow(binding.searchInput.windowToken, 0)
            renderFiltered()
        }
        updateRestorePillVisibility()
    }

    private fun loadTextFileLists() {
        loadJob?.cancel()
        binding.progressBar.isVisible = allRecent.isEmpty() && allDevice.isEmpty()
        loadJob = lifecycleScope.launch {
            val recentsRaw = withContext(Dispatchers.IO) {
                TextEditorContract.loadRecentFiles(this@TextEditorLauncherActivity)
            }
            val pass1Map = withContext(Dispatchers.IO) {
                queryMediaStoreTextFiles()
            }
            val (recents1, device1) = withContext(Dispatchers.IO) {
                buildSections(recentsRaw, pass1Map)
            }
            allRecent = recents1
            allDevice = device1
            binding.progressBar.isVisible = false
            renderFiltered()

            val mergedMap = withContext(Dispatchers.IO) {
                val merged = LinkedHashMap(pass1Map)
                walkDiskForTextFiles(merged)
                merged
            }
            if (mergedMap.size != pass1Map.size) {
                val (recents2, device2) = withContext(Dispatchers.IO) {
                    buildSections(recentsRaw, mergedMap)
                }
                allRecent = recents2
                allDevice = device2
                renderFiltered()
            }
        }
    }

    private fun queryMediaStoreTextFiles(): LinkedHashMap<String, TextEntry> {
        val byPath = LinkedHashMap<String, TextEntry>()
        @Suppress("DEPRECATION")
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')

        try {
            val externalUri = MediaStore.Files.getContentUri("external")
            @Suppress("DEPRECATION")
            val dataCol = MediaStore.Files.FileColumns.DATA
            val nameCol = MediaStore.Files.FileColumns.DISPLAY_NAME
            val sizeCol = MediaStore.Files.FileColumns.SIZE
            val modCol = MediaStore.Files.FileColumns.DATE_MODIFIED
            val mimeCol = MediaStore.Files.FileColumns.MIME_TYPE

            val selection =
                "($mimeCol LIKE ? OR $mimeCol IN (?, ?, ?, ?, ?)) AND $sizeCol >= 0 AND $sizeCol <= ?"
            val args = arrayOf(
                "text/%",
                "application/json",
                "application/xml",
                "application/javascript",
                "application/x-sh",
                "application/yaml",
                MAX_EDITOR_FILE_BYTES.toString()
            )
            contentResolver.query(
                externalUri,
                arrayOf(dataCol, nameCol, sizeCol, modCol),
                selection,
                args,
                "$modCol DESC"
            )?.use { cursor ->
                val iData = cursor.getColumnIndex(dataCol)
                val iName = cursor.getColumnIndex(nameCol)
                val iSize = cursor.getColumnIndex(sizeCol)
                val iMod = cursor.getColumnIndex(modCol)
                while (cursor.moveToNext() && byPath.size < MAX_MEDIASTORE_RESULTS) {
                    val path = if (iData >= 0) cursor.getString(iData) else null
                    if (path.isNullOrBlank() || isExcludedPath(path)) continue
                    val file = File(path)
                    if (!file.isFile) continue
                    val name = (if (iName >= 0) cursor.getString(iName) else null)
                        ?.takeIf { it.isNotBlank() } ?: file.name
                    if (!TextFileFormatHelper.isEditableTextFileName(name)) continue
                    val size = file.length()
                    if (size > MAX_EDITOR_FILE_BYTES) continue
                    val modMs = file.lastModified().takeIf { it > 0L }
                        ?: ((if (iMod >= 0) cursor.getLong(iMod) else 0L) * 1000L)
                    val parentRel = formatParent(file.parent, primaryRoot)
                    val badge = TextFileFormatHelper.resolveBadgeLabel(name)
                    byPath[path] = TextEntry(
                        name = name,
                        displayPath = path,
                        parentLabel = parentRel,
                        formatBadge = badge,
                        sizeBytes = size,
                        lastModifiedMs = modMs,
                        searchText = normalizeSearch("$name $badge ${parentRel.orEmpty()}")
                    )
                }
            }
        } catch (_: Exception) {
        }
        return byPath
    }

    private suspend fun walkDiskForTextFiles(outByPath: LinkedHashMap<String, TextEntry>) {
        @Suppress("DEPRECATION")
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        val roots = LinkedHashSet<File>()
        val primary = File(primaryRoot)
        if (primary.isDirectory) roots += primary

        File("/storage").listFiles()?.forEach { child ->
            val n = child.name
            if (n != "emulated" && n != "self" && child.isDirectory && child.canRead()) {
                roots += child
            }
        }

        val stack = ArrayDeque<Pair<File, Int>>(64)
        for (r in roots) stack.addLast(r to 0)

        var tick = 0
        while (stack.isNotEmpty() && outByPath.size < MAX_TOTAL_FILES) {
            if (++tick and 63 == 0) {
                kotlin.coroutines.coroutineContext.ensureActive()
            }
            val (dir, depth) = stack.removeLast()
            val children = dir.listFiles() ?: continue
            for (c in children) {
                val name = c.name
                if (name == ".masticshell_trash" || name == ".nomedia") continue
                val abs = c.absolutePath
                if (c.isDirectory) {
                    if (depth < MAX_WALK_DEPTH && !isExcludedDir(abs) && !isSymlinkFast(abs)) {
                        stack.addLast(c to (depth + 1))
                    }
                } else if (c.isFile && TextFileFormatHelper.isEditableTextFileName(name)) {
                    if (abs in outByPath) continue
                    val size = c.length()
                    if (size > MAX_EDITOR_FILE_BYTES) continue
                    val parentRel = formatParent(c.parent, primaryRoot)
                    val badge = TextFileFormatHelper.resolveBadgeLabel(name)
                    outByPath[abs] = TextEntry(
                        name = name,
                        displayPath = abs,
                        parentLabel = parentRel,
                        formatBadge = badge,
                        sizeBytes = size,
                        lastModifiedMs = c.lastModified(),
                        searchText = normalizeSearch("$name $badge ${parentRel.orEmpty()}")
                    )
                    if (outByPath.size >= MAX_TOTAL_FILES) break
                }
            }
        }
    }

    private fun buildSections(
        recentsRaw: List<RecentTextFile>,
        deviceByPath: Map<String, TextEntry>
    ): Pair<List<TextEntry>, List<TextEntry>> {
        @Suppress("DEPRECATION")
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        val recentList = mutableListOf<TextEntry>()
        val recentPaths = HashSet<String>()

        for (item in recentsRaw) {
            val f = File(item.path)
            if (!f.isFile || isExcludedPath(item.path)) continue
            if (!recentPaths.add(item.path)) continue
            val name = item.name.ifBlank { f.name }
            val parentRel = formatParent(f.parent, primaryRoot)
            val badge = TextFileFormatHelper.resolveBadgeLabel(name)
            recentList += TextEntry(
                name = name,
                displayPath = item.path,
                parentLabel = parentRel,
                formatBadge = badge,
                sizeBytes = f.length(),
                lastModifiedMs = f.lastModified(),
                searchText = normalizeSearch("$name $badge ${parentRel.orEmpty()}")
            )
        }

        val deviceOnly = deviceByPath.values
            .filter { it.displayPath !in recentPaths }
            .sortedByDescending { it.lastModifiedMs }
        return recentList to deviceOnly
    }

    private fun renderFiltered() {
        val tokens = normalizeSearch(query)
            .split(' ')
            .filter { it.isNotEmpty() }

        val recents = if (tokens.isEmpty()) {
            allRecent
        } else {
            allRecent.filter { entry -> tokens.all { t -> entry.searchText.contains(t) } }
        }
        val device = if (tokens.isEmpty()) {
            allDevice
        } else {
            allDevice.filter { entry -> tokens.all { t -> entry.searchText.contains(t) } }
        }
        val rows = mutableListOf<Row>()
        if (recents.isNotEmpty()) {
            rows += Row.Header(getString(R.string.pdf_launcher_recent_section))
            recents.forEach { rows += Row.Item(it) }
        }
        if (device.isNotEmpty()) {
            rows += Row.Header(getString(R.string.pdf_launcher_device_section))
            device.forEach { rows += Row.Item(it) }
        }
        adapter.submit(rows)
        val isEmpty = rows.isEmpty() && !binding.progressBar.isVisible
        binding.emptyView.isVisible = isEmpty
        binding.recyclerView.isVisible = !isEmpty
    }

    private fun launchEditorForPath(path: Path) {
        hideRestorePillUi(clearPendingCount = true)
        TextEditorContract.launchOrFocusPath(this, path)
    }

    private fun launchEditorForUri(uri: Uri) {
        hideRestorePillUi(clearPendingCount = true)
        val mime = try {
            contentResolver.getType(uri)
        } catch (_: Exception) {
            null
        } ?: "text/plain"
        val canGrantWrite = runCatching {
            checkUriPermission(
                uri,
                Process.myPid(),
                Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        val grantFlags = if (canGrantWrite) {
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        } else {
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setClass(this, TextEditorActivity::class.java)
            .setDataAndType(uri, mime)
            .addFlags(grantFlags)
        try {
            TextEditorContract.launchOrFocusIntent(this, intent) { startActivity(it) }
        } catch (_: SecurityException) {
            Toast.makeText(
                this,
                R.string.file_access_permission_denied,
                Toast.LENGTH_LONG
            ).show()
        } catch (_: Exception) {
            Toast.makeText(
                this,
                R.string.file_access_permission_denied,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun formatParent(parent: String?, primaryRoot: String): String? {
        if (parent.isNullOrBlank()) return null
        return when {
            parent == primaryRoot -> "/"
            parent.startsWith("$primaryRoot/") -> parent.removePrefix("$primaryRoot/")
            else -> parent
        }
    }

    private data class TextEntry(
        val name: String,
        val displayPath: String,
        val parentLabel: String?,
        val formatBadge: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val searchText: String
    )

    private sealed class Row {
        data class Header(val title: String) : Row()
        data class Item(val entry: TextEntry) : Row()
    }

    private class TextFileAdapter(
        private val onClick: (TextEntry) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private var rows: List<Row> = emptyList()

        fun submit(newRows: List<Row>) {
            rows = newRows
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = rows.size

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is Row.Header -> TYPE_HEADER
            is Row.Item -> TYPE_ITEM
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val ctx = parent.context
            return if (viewType == TYPE_HEADER) {
                val d = ctx.resources.displayMetrics.density
                val ta = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary))
                val primaryColor = try {
                    ta.getColor(0, Color.DKGRAY)
                } finally {
                    ta.recycle()
                }
                val tv = TextView(ctx).apply {
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    setPadding((18 * d).toInt(), (14 * d).toInt(), (18 * d).toInt(), (6 * d).toInt())
                    textSize = 14.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(primaryColor)
                }
                HeaderVH(tv)
            } else {
                ItemVH(TextEditorLauncherItemBinding.inflate(LayoutInflater.from(ctx), parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Header -> (holder as HeaderVH).textView.text = row.title
                is Row.Item -> {
                    val e = row.entry
                    val b = (holder as ItemVH).binding
                    val ctx = b.root.context
                    b.nameText.text = e.name
                    val parts = mutableListOf<String>()
                    if (e.sizeBytes >= 0L) {
                        parts += Formatter.formatShortFileSize(ctx, e.sizeBytes)
                    }
                    if (!e.parentLabel.isNullOrBlank()) {
                        parts += e.parentLabel
                    }
                    b.subtitleText.text = parts.joinToString(" • ")
                    b.subtitleText.isVisible = parts.isNotEmpty()
                    b.formatBadgeText.text = e.formatBadge
                    b.card.setOnClickListener { onClick(e) }
                }
            }
        }

        private class HeaderVH(val textView: TextView) : RecyclerView.ViewHolder(textView)
        private class ItemVH(val binding: TextEditorLauncherItemBinding) : RecyclerView.ViewHolder(binding.root)

        companion object {
            private const val TYPE_HEADER = 0
            private const val TYPE_ITEM = 1
        }
    }

    companion object {
        private const val MAX_EDITOR_FILE_BYTES = 1024L * 1024L
        private const val MAX_MEDIASTORE_RESULTS = 2000
        private const val MAX_TOTAL_FILES = 4000
        private const val MAX_WALK_DEPTH = 14
        private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")

        private fun normalizeSearch(input: String): String {
            if (input.isEmpty()) return ""
            val nfd = Normalizer.normalize(input, Normalizer.Form.NFD)
            return DIACRITICS_REGEX.replace(nfd, "").lowercase(Locale.ROOT).trim()
        }

        private fun isExcludedPath(path: String): Boolean =
            path.contains("/.masticshell_trash/") ||
                path.endsWith("/.masticshell_trash") ||
                path.contains("/Android/data/") ||
                path.contains("/Android/obb/") ||
                path.contains("/.git/")

        private fun isExcludedDir(path: String): Boolean =
            path.endsWith("/.masticshell_trash") ||
                path.endsWith("/Android/data") ||
                path.endsWith("/Android/obb") ||
                path.endsWith("/.git")

        private fun isSymlinkFast(absPath: String): Boolean = try {
            OsConstants.S_ISLNK(Os.lstat(absPath).st_mode)
        } catch (_: Exception) {
            false
        }
    }
}
