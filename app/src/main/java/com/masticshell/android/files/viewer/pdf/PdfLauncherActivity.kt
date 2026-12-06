/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.app.Activity
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.text.Editable
import android.text.TextWatcher
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.PdfLauncherActivityBinding
import com.masticshell.android.files.databinding.PdfLauncherItemBinding
import com.masticshell.android.files.logging.AppLogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * Self-contained standalone PDF hub launched from the optional "PDF" app launcher icon.
 * Runs exclusively inside the isolated :pdf_viewer process and does not touch AppProvider.
 *
 * Uses two-pass hybrid PDF discovery:
 * - Pass 1 (instant): MediaStore.Files query (up to 2000 PDFs).
 * - Pass 2 (background): fast local storage walk catching unindexed, brand-new, or .nomedia PDFs.
 *
 * The "Open a PDF" button opens MasticShell Files itself directly on its Home screen.
 */
class PdfLauncherActivity : AppCompatActivity() {

    private lateinit var runtimeConfig: PdfViewerRuntimeConfig
    private lateinit var binding: PdfLauncherActivityBinding
    private lateinit var adapter: PdfListAdapter

    private var allRecent: List<PdfEntry> = emptyList()
    private var allDevice: List<PdfEntry> = emptyList()
    private var searchOpen = false
    private var query = ""
    private var loadJob: Job? = null

    private lateinit var searchBackCallback: OnBackPressedCallback

    private val pickFromFilesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val uri = data.data ?: return@registerForActivityResult
        val localPath = extractLocalFilePath(uri)
        val localFile = localPath?.let(::File)?.takeIf { it.isFile }
        launchViewer(
            uri = uri,
            displayName = localFile?.name,
            displayPath = localFile?.absolutePath,
            fileSize = localFile?.length() ?: -1L
        )
    }

    private val fallbackSystemPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
        launchViewer(uri, displayName = null, displayPath = null, fileSize = -1L)
    }

    override fun attachBaseContext(newBase: Context) {
        runtimeConfig = PdfViewerThemeHelper.loadConfig(newBase)
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        PdfViewerThemeHelper.applyNightMode(delegate, runtimeConfig)
        PdfViewerThemeHelper.applyTheme(this, runtimeConfig)
        super.onCreate(savedInstanceState)
        AppLogStore.initialize(applicationContext, isPdfProcess = true)

        if (runtimeConfig.isSecureScreen) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

        binding = PdfLauncherActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)

        searchBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                toggleSearch(false)
            }
        }
        onBackPressedDispatcher.addCallback(this, searchBackCallback)

        adapter = PdfListAdapter { entry ->
            launchViewer(entry.uri, entry.name, entry.displayPath, entry.sizeBytes)
        }
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter

        binding.openPdfFab.setOnClickListener {
            openBuiltInFilesPicker()
        }

        binding.searchButton.setOnClickListener {
            toggleSearch(!searchOpen)
        }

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
        loadPdfLists()
    }

    override fun onDestroy() {
        loadJob?.cancel()
        loadJob = null
        super.onDestroy()
    }

    private fun openBuiltInFilesPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            component = ComponentName(packageName, FILES_ACTIVITY_CLASS_NAME)
            type = "application/pdf"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(EXTRA_PICK_START_ON_HOME, true)
        }
        try {
            pickFromFilesLauncher.launch(intent)
        } catch (_: Exception) {
            fallbackSystemPickerLauncher.launch(arrayOf("application/pdf"))
        }
    }

    private fun toggleSearch(open: Boolean) {
        searchOpen = open
        searchBackCallback.isEnabled = open
        binding.titleText.isVisible = !open
        binding.searchInput.isVisible = open
        binding.searchButton.setImageResource(
            if (open) R.drawable.close_icon_control_normal_24dp
            else R.drawable.search_icon_control_normal_24dp
        )
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (open) {
            binding.searchInput.requestFocus()
            imm?.showSoftInput(binding.searchInput, InputMethodManager.SHOW_IMPLICIT)
        } else {
            binding.searchInput.setText("")
            query = ""
            imm?.hideSoftInputFromWindow(binding.searchInput.windowToken, 0)
            renderFiltered()
        }
    }

    private fun loadPdfLists() {
        loadJob?.cancel()
        binding.progressBar.isVisible = allRecent.isEmpty() && allDevice.isEmpty()
        loadJob = lifecycleScope.launch {
            val stateByKey = withContext(Dispatchers.IO) {
                PdfReadingStateStore.loadAllByKey(this@PdfLauncherActivity)
            }
            // Pass 1: fast indexed MediaStore scan
            val pass1Map = withContext(Dispatchers.IO) {
                queryMediaStorePdfs(stateByKey)
            }
            val (recents1, device1) = withContext(Dispatchers.IO) {
                buildSections(stateByKey, pass1Map)
            }
            allRecent = recents1
            allDevice = device1
            binding.progressBar.isVisible = false
            renderFiltered()

            // Pass 2: fast background disk walk to catch unindexed / fresh / .nomedia PDFs
            val mergedMap = withContext(Dispatchers.IO) {
                val merged = LinkedHashMap(pass1Map)
                walkDiskForPdfs(stateByKey, merged)
                merged
            }
            if (mergedMap.size != pass1Map.size) {
                val (recents2, device2) = withContext(Dispatchers.IO) {
                    buildSections(stateByKey, mergedMap)
                }
                allRecent = recents2
                allDevice = device2
                renderFiltered()
            }
        }
    }

    private fun queryMediaStorePdfs(
        stateByKey: Map<String, PdfReadingState>
    ): LinkedHashMap<String, PdfEntry> {
        val deviceByPath = LinkedHashMap<String, PdfEntry>()
        @Suppress("DEPRECATION")
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')

        try {
            val externalUri = MediaStore.Files.getContentUri("external")
            @Suppress("DEPRECATION")
            val dataCol = MediaStore.Files.FileColumns.DATA
            val idCol = MediaStore.Files.FileColumns._ID
            val nameCol = MediaStore.Files.FileColumns.DISPLAY_NAME
            val sizeCol = MediaStore.Files.FileColumns.SIZE
            val modCol = MediaStore.Files.FileColumns.DATE_MODIFIED
            val mimeCol = MediaStore.Files.FileColumns.MIME_TYPE

            val selection = "($mimeCol = ? OR LOWER($dataCol) LIKE ? OR LOWER($nameCol) LIKE ?) AND $sizeCol > 0"
            val args = arrayOf("application/pdf", "%.pdf", "%.pdf")
            contentResolver.query(
                externalUri,
                arrayOf(idCol, dataCol, nameCol, sizeCol, modCol),
                selection,
                args,
                "$modCol DESC"
            )?.use { cursor ->
                val iId = cursor.getColumnIndex(idCol)
                val iData = cursor.getColumnIndex(dataCol)
                val iName = cursor.getColumnIndex(nameCol)
                val iSize = cursor.getColumnIndex(sizeCol)
                val iMod = cursor.getColumnIndex(modCol)
                while (cursor.moveToNext() && deviceByPath.size < MAX_MEDIASTORE_RESULTS) {
                    val path = if (iData >= 0) cursor.getString(iData) else null
                    if (path.isNullOrBlank() || isExcludedPath(path)) continue
                    val file = File(path)
                    if (!file.isFile) continue
                    val id = if (iId >= 0) cursor.getLong(iId) else -1L
                    val contentUri = if (id >= 0L) {
                        ContentUris.withAppendedId(externalUri, id)
                    } else {
                        buildFileProviderUri(file)
                    }
                    val size = file.length().takeIf { it > 0L }
                        ?: (if (iSize >= 0) cursor.getLong(iSize) else 0L)
                    val name = (if (iName >= 0) cursor.getString(iName) else null)
                        ?.takeIf { it.isNotBlank() } ?: file.name
                    val modMs = file.lastModified().takeIf { it > 0L }
                        ?: ((if (iMod >= 0) cursor.getLong(iMod) else 0L) * 1000L)
                    val saved = findSavedState(stateByKey, contentUri, path, size)
                    val parentRel = formatParent(file.parent, primaryRoot)
                    deviceByPath[path] = PdfEntry(
                        uri = contentUri,
                        name = name,
                        displayPath = path,
                        parentLabel = parentRel,
                        sizeBytes = size,
                        lastModifiedMs = modMs,
                        lastPageIndex = saved?.lastPageIndex ?: -1,
                        lastOpenedAt = saved?.lastOpenedAt ?: 0L,
                        searchText = normalizeSearch("$name ${parentRel.orEmpty()}")
                    )
                }
            }
        } catch (_: Exception) {
        }
        return deviceByPath
    }

    private suspend fun walkDiskForPdfs(
        stateByKey: Map<String, PdfReadingState>,
        outByPath: LinkedHashMap<String, PdfEntry>
    ) {
        @Suppress("DEPRECATION")
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        val roots = LinkedHashSet<File>()
        val primary = File(primaryRoot)
        if (primary.isDirectory) roots += primary

        // Also include mounted secondary external storage volumes (SD cards / USB drives).
        File("/storage").listFiles()?.forEach { child ->
            val n = child.name
            if (n != "emulated" && n != "self" && child.isDirectory && child.canRead()) {
                roots += child
            }
        }

        val stack = ArrayDeque<Pair<File, Int>>(64)
        for (r in roots) stack.addLast(r to 0)

        var tick = 0
        while (stack.isNotEmpty() && outByPath.size < MAX_TOTAL_PDFS) {
            if (++tick and 63 == 0) {
                kotlin.coroutines.coroutineContext.ensureActive()
            }
            val (dir, depth) = stack.removeLast()
            val children = dir.listFiles() ?: continue
            for (c in children) {
                val name = c.name
                if (name == ".masticshell_trash") continue
                val abs = c.absolutePath
                if (c.isDirectory) {
                    if (depth < MAX_WALK_DEPTH && !isExcludedDir(abs) && !isSymlinkFast(abs)) {
                        stack.addLast(c to (depth + 1))
                    }
                } else if (name.endsWith(".pdf", ignoreCase = true) && c.isFile) {
                    if (abs in outByPath) continue
                    val size = c.length()
                    if (size <= 0L) continue
                    val fpUri = buildFileProviderUri(c)
                    val saved = findSavedState(stateByKey, fpUri, abs, size)
                    val parentRel = formatParent(c.parent, primaryRoot)
                    outByPath[abs] = PdfEntry(
                        uri = fpUri,
                        name = name,
                        displayPath = abs,
                        parentLabel = parentRel,
                        sizeBytes = size,
                        lastModifiedMs = c.lastModified(),
                        lastPageIndex = saved?.lastPageIndex ?: -1,
                        lastOpenedAt = saved?.lastOpenedAt ?: 0L,
                        searchText = normalizeSearch("$name ${parentRel.orEmpty()}")
                    )
                    if (outByPath.size >= MAX_TOTAL_PDFS) break
                }
            }
        }
    }

    private fun buildSections(
        stateByKey: Map<String, PdfReadingState>,
        deviceByPath: Map<String, PdfEntry>
    ): Pair<List<PdfEntry>, List<PdfEntry>> {
        @Suppress("DEPRECATION")
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        val recentList = mutableListOf<PdfEntry>()
        val recentPaths = HashSet<String>()
        val recentUris = HashSet<String>()

        val sortedStates = stateByKey.values
            .filter {
                it.lastOpenedAt > 0L &&
                    (!it.displayPath.isNullOrEmpty() || !it.uriString.isNullOrEmpty())
            }
            .sortedByDescending { it.lastOpenedAt }
            .take(20)

        for (st in sortedStates) {
            val path = st.displayPath
            if (path != null) {
                val f = File(path)
                if (f.isFile && !isExcludedPath(path)) {
                    val matched = deviceByPath[path]
                    val uri = matched?.uri
                        ?: st.uriString?.let { runCatching { Uri.parse(it) }.getOrNull() }
                        ?: buildFileProviderUri(f)
                    if (recentPaths.add(path)) {
                        recentUris.add(uri.toString())
                        val name = st.displayName ?: f.name
                        val parentRel = formatParent(f.parent, primaryRoot)
                        recentList += PdfEntry(
                            uri = uri,
                            name = name,
                            displayPath = path,
                            parentLabel = parentRel,
                            sizeBytes = f.length(),
                            lastModifiedMs = f.lastModified(),
                            lastPageIndex = st.lastPageIndex,
                            lastOpenedAt = st.lastOpenedAt,
                            searchText = normalizeSearch("$name ${parentRel.orEmpty()}")
                        )
                    }
                    continue
                }
            }
            val rawUri = st.uriString ?: continue
            if (rawUri.startsWith("content://") && recentUris.add(rawUri)) {
                val parsed = runCatching { Uri.parse(rawUri) }.getOrNull() ?: continue
                val name = st.displayName ?: parsed.lastPathSegment ?: "PDF"
                recentList += PdfEntry(
                    uri = parsed,
                    name = name,
                    displayPath = path,
                    parentLabel = null,
                    sizeBytes = st.fileSize,
                    lastModifiedMs = st.lastOpenedAt,
                    lastPageIndex = st.lastPageIndex,
                    lastOpenedAt = st.lastOpenedAt,
                    searchText = normalizeSearch(name)
                )
            }
        }

        for (entry in deviceByPath.values) {
            if (entry.lastOpenedAt > 0L && entry.displayPath != null &&
                entry.displayPath !in recentPaths && recentList.size < 20
            ) {
                recentPaths.add(entry.displayPath)
                recentList += entry
            }
        }
        recentList.sortByDescending { it.lastOpenedAt }

        val deviceOnly = deviceByPath.values
            .filter { it.displayPath !in recentPaths }
            .sortedByDescending { it.lastModifiedMs }
        return recentList to deviceOnly
    }

    private fun findSavedState(
        stateByKey: Map<String, PdfReadingState>,
        uri: Uri,
        path: String,
        size: Long
    ): PdfReadingState? {
        val key = PdfReadingStateStore.computeKey(uri, path, size)
        stateByKey[key]?.let { return it }
        return stateByKey.values.find { it.displayPath == path }
    }

    private fun buildFileProviderUri(file: File): Uri =
        Uri.Builder()
            .scheme("content")
            .authority("$packageName.file_provider")
            .appendPath(file.toURI().toString())
            .build()

    private fun extractLocalFilePath(uri: Uri): String? {
        if (uri.scheme == "file") return uri.path
        if (uri.scheme == "content" && uri.authority?.endsWith(".file_provider") == true) {
            val raw = uri.path.orEmpty()
            val d1 = Uri.decode(raw).trimStart('/')
            val d2 = Uri.decode(d1).trimStart('/')
            val candidate = when {
                d2.startsWith("file://", ignoreCase = true) -> d2
                d1.startsWith("file://", ignoreCase = true) -> d1
                else -> null
            }
            if (candidate != null) {
                return runCatching { Uri.parse(candidate).path }.getOrNull()
            }
        }
        return null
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

    private fun launchViewer(
        uri: Uri,
        displayName: String?,
        displayPath: String?,
        fileSize: Long
    ) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setClass(this, PdfViewerActivity::class.java)
            .setDataAndType(uri, "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply {
                if (!displayName.isNullOrBlank()) {
                    putExtra(PdfViewerContract.EXTRA_DISPLAY_NAME, displayName)
                }
                if (!displayPath.isNullOrBlank()) {
                    putExtra(PdfViewerContract.EXTRA_DISPLAY_PATH, displayPath)
                }
                if (fileSize >= 0L) {
                    putExtra(PdfViewerContract.EXTRA_FILE_SIZE, fileSize)
                }
            }
        startActivity(intent)
    }

    private fun formatParent(parent: String?, primaryRoot: String): String? {
        if (parent.isNullOrBlank()) return null
        return when {
            parent == primaryRoot -> "/"
            parent.startsWith("$primaryRoot/") -> parent.removePrefix("$primaryRoot/")
            else -> parent
        }
    }

    private data class PdfEntry(
        val uri: Uri,
        val name: String,
        val displayPath: String?,
        val parentLabel: String?,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val lastPageIndex: Int,
        val lastOpenedAt: Long,
        val searchText: String
    )

    private sealed class Row {
        data class Header(val title: String) : Row()
        data class Item(val entry: PdfEntry) : Row()
    }

    private class PdfListAdapter(
        private val onClick: (PdfEntry) -> Unit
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
                val primaryColor = ta.getColor(0, Color.DKGRAY)
                ta.recycle()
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
                ItemVH(PdfLauncherItemBinding.inflate(LayoutInflater.from(ctx), parent, false))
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
                    if (e.sizeBytes > 0L) {
                        parts += Formatter.formatShortFileSize(ctx, e.sizeBytes)
                    }
                    if (!e.parentLabel.isNullOrBlank()) {
                        parts += e.parentLabel
                    }
                    b.subtitleText.text = parts.joinToString(" • ")
                    b.subtitleText.isVisible = parts.isNotEmpty()
                    if (e.lastPageIndex >= 0) {
                        b.pageBadge.isVisible = true
                        b.pageBadgeText.text =
                            ctx.getString(R.string.pdf_launcher_last_page_format, e.lastPageIndex + 1)
                    } else {
                        b.pageBadge.isVisible = false
                    }
                    b.card.setOnClickListener { onClick(e) }
                }
            }
        }

        private class HeaderVH(val textView: TextView) : RecyclerView.ViewHolder(textView)
        private class ItemVH(val binding: PdfLauncherItemBinding) : RecyclerView.ViewHolder(binding.root)

        companion object {
            private const val TYPE_HEADER = 0
            private const val TYPE_ITEM = 1
        }
    }

    companion object {
        private const val FILES_ACTIVITY_CLASS_NAME =
            "com.masticshell.android.files.filelist.FileListActivity"
        private const val EXTRA_PICK_START_ON_HOME =
            "com.masticshell.android.files.intent.extra.PICK_START_ON_HOME"
        private const val MAX_MEDIASTORE_RESULTS = 2000
        private const val MAX_TOTAL_PDFS = 4000
        private const val MAX_WALK_DEPTH = 16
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
                path.contains("/Android/obb/")

        private fun isExcludedDir(path: String): Boolean =
            path.endsWith("/.masticshell_trash") ||
                path.endsWith("/Android/data") ||
                path.endsWith("/Android/obb")

        private fun isSymlinkFast(absPath: String): Boolean = try {
            OsConstants.S_ISLNK(Os.lstat(absPath).st_mode)
        } catch (_: Exception) {
            false
        }
    }
}
