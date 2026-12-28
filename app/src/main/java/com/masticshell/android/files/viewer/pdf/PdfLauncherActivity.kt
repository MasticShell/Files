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
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.provider.DocumentsContract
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
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.PdfLauncherActivityBinding
import com.masticshell.android.files.databinding.PdfLauncherItemBinding
import com.masticshell.android.files.logging.AppLogStore
import com.masticshell.android.files.viewer.DocumentTabLogic
import com.masticshell.android.files.viewer.DocumentTaskKeyLogic
import com.masticshell.android.files.viewer.DocumentTaskRouter
import com.masticshell.android.files.viewer.DocumentViewerFamily
import com.masticshell.android.files.viewer.MultiTabRouteDecision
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
 * Strictly read-only on PdfReadingStateStore; expired external content:// URIs are resolved
 * cleanly to local copies when available (with fallback reading-state key preservation) or
 * omitted to prevent SecurityException crashes.
 */
class PdfLauncherActivity : AppCompatActivity() {

    private lateinit var runtimeConfig: PdfViewerRuntimeConfig
    private lateinit var binding: PdfLauncherActivityBinding
    private lateinit var adapter: PdfListAdapter

    private var allRecent: List<PdfEntry> = emptyList()
    private var allDevice: List<PdfEntry> = emptyList()
    private var lastDeviceByPath: Map<String, PdfResolvedEntry> = emptyMap()
    private var searchOpen = false
    private var query = ""
    private var loadJob: Job? = null
    private var restoreCheckJob: Job? = null
    private var pendingRestoreCount = 0

    private lateinit var searchBackCallback: OnBackPressedCallback

    private val ownAuthority: String
        get() = "$packageName.file_provider"

    private val pickFromFilesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val uri = data.data ?: return@registerForActivityResult
        val localPath = PdfLauncherLogic.extractLocalFilePath(uri.toString(), ownAuthority)
        val localFile = localPath?.let(::File)?.takeIf { it.isFile }
        launchViewer(
            uri = uri,
            displayName = localFile?.name,
            displayPath = localFile?.absolutePath,
            fileSize = localFile?.length() ?: -1L,
            fallbackStateKey = null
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
        launchViewer(
            uri = uri,
            displayName = null,
            displayPath = null,
            fileSize = -1L,
            fallbackStateKey = null
        )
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
            launchViewer(
                uri = entry.uri,
                displayName = entry.name,
                displayPath = entry.displayPath,
                fileSize = entry.sizeBytes,
                fallbackStateKey = entry.fallbackStateKey,
                sourceEntry = entry
            )
        }
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter

        binding.openPdfFab.setOnClickListener {
            openBuiltInFilesPicker()
        }

        setupSessionRestorePill()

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
        runtimeConfig = PdfViewerThemeHelper.loadConfig(this)
        if (runtimeConfig.isSecureScreen) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        loadPdfLists()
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
        pill.sessionRestoreIcon.setImageResource(R.drawable.document_icon_white_24dp)
        pill.sessionRestorePositiveButton.setOnClickListener {
            hideRestorePillUi(clearPendingCount = true)
            startActivity(PdfViewerContract.createRestoreSessionIntent(this))
        }
        pill.sessionRestoreNegativeButton.setOnClickListener {
            hideRestorePillUi(clearPendingCount = true)
            PdfTabSessionStore.clearSessionAsync(this)
        }
    }

    private fun refreshSessionRestorePill() {
        restoreCheckJob?.cancel()
        restoreCheckJob = lifecycleScope.launch {
            val hasAnyLive = DocumentTaskRouter.hasAnyLiveViewerTask(
                this@PdfLauncherActivity,
                DocumentViewerFamily.PDF
            )
            if (hasAnyLive) {
                hideRestorePillUi(clearPendingCount = true)
                return@launch
            }
            val session = withContext(Dispatchers.IO) {
                PdfTabSessionStore.loadValidatedSession(this@PdfLauncherActivity)
            }
            if (isDestroyed || isFinishing) return@launch
            val plan = DocumentTabLogic.evaluateRestoreSession(
                hasAnyViewerTaskInRecents = DocumentTaskRouter.hasAnyLiveViewerTask(
                    this@PdfLauncherActivity,
                    DocumentViewerFamily.PDF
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

    private fun loadPdfLists() {
        loadJob?.cancel()
        val hasWarmSnapshot = lastDeviceByPath.isNotEmpty()
        binding.progressBar.isVisible = allRecent.isEmpty() && allDevice.isEmpty()
        loadJob = lifecycleScope.launch {
            val stateByKey = withContext(Dispatchers.IO) {
                PdfReadingStateStore.loadAllByKey(this@PdfLauncherActivity)
            }

            // When returning to the PDF hub, immediately prune any deleted/trashed files from the
            // warm snapshot and refresh page badges + recents order without flickering .nomedia PDFs.
            if (hasWarmSnapshot) {
                val (liveWarmMap, warmRecents, warmDevice) = withContext(Dispatchers.IO) {
                    val live = LinkedHashMap<String, PdfResolvedEntry>(lastDeviceByPath.size)
                    for ((p, entry) in lastDeviceByPath) {
                        val f = File(p)
                        if (f.isFile && f.length() > 0L) {
                            live[p] = entry
                        }
                    }
                    val (r, d) = buildSections(stateByKey, live)
                    Triple(live, r, d)
                }
                lastDeviceByPath = liveWarmMap
                if (warmRecents != allRecent || warmDevice != allDevice) {
                    allRecent = warmRecents
                    allDevice = warmDevice
                    binding.progressBar.isVisible = false
                    renderFiltered()
                }
            }

            // Pass 1: fast indexed MediaStore scan
            val pass1Map = withContext(Dispatchers.IO) {
                queryMediaStorePdfs()
            }
            if (!hasWarmSnapshot) {
                val (recents1, device1) = withContext(Dispatchers.IO) {
                    buildSections(stateByKey, pass1Map)
                }
                allRecent = recents1
                allDevice = device1
                binding.progressBar.isVisible = false
                renderFiltered()
            }

            // Pass 2: fast background disk walk to catch unindexed / fresh / .nomedia PDFs
            val mergedMap = withContext(Dispatchers.IO) {
                val merged = LinkedHashMap(pass1Map)
                walkDiskForPdfs(merged)
                merged
            }
            lastDeviceByPath = mergedMap
            val (recents2, device2) = withContext(Dispatchers.IO) {
                buildSections(stateByKey, mergedMap)
            }
            if (recents2 != allRecent || device2 != allDevice || binding.progressBar.isVisible) {
                allRecent = recents2
                allDevice = device2
                binding.progressBar.isVisible = false
                renderFiltered()
            }
        }
    }

    private fun queryMediaStorePdfs(): LinkedHashMap<String, PdfResolvedEntry> {
        val deviceByPath = LinkedHashMap<String, PdfResolvedEntry>()
        @Suppress("DEPRECATION")
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        val authority = ownAuthority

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
                    if (path.isNullOrBlank() || PdfLauncherLogic.isExcludedPath(path)) continue
                    val file = File(path)
                    if (!file.isFile) continue
                    val id = if (iId >= 0) cursor.getLong(iId) else -1L
                    val contentUriString = if (id >= 0L) {
                        ContentUris.withAppendedId(externalUri, id).toString()
                    } else {
                        PdfLauncherLogic.buildFileProviderUriString(file.absolutePath, authority)
                    }
                    val size = file.length().takeIf { it > 0L }
                        ?: (if (iSize >= 0) cursor.getLong(iSize) else 0L)
                    val name = (if (iName >= 0) cursor.getString(iName) else null)
                        ?.takeIf { it.isNotBlank() } ?: file.name
                    val modMs = file.lastModified().takeIf { it > 0L }
                        ?: ((if (iMod >= 0) cursor.getLong(iMod) else 0L) * 1000L)
                    val parentRel = formatParent(file.parent, primaryRoot)
                    deviceByPath[path] = PdfResolvedEntry(
                        uriString = contentUriString,
                        name = name,
                        displayPath = path,
                        parentLabel = parentRel,
                        sizeBytes = size,
                        lastModifiedMs = modMs,
                        lastPageIndex = -1,
                        lastOpenedAt = 0L
                    )
                }
            }
        } catch (_: Exception) {
        }
        return deviceByPath
    }

    private suspend fun walkDiskForPdfs(
        outByPath: LinkedHashMap<String, PdfResolvedEntry>
    ) {
        @Suppress("DEPRECATION")
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        val authority = ownAuthority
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
                if (name.equals(".masticshell_trash", ignoreCase = true)) continue
                val abs = c.absolutePath
                if (c.isDirectory) {
                    if (depth < MAX_WALK_DEPTH && !PdfLauncherLogic.isExcludedDir(abs) && !isSymlinkFast(abs)) {
                        stack.addLast(c to (depth + 1))
                    }
                } else if (name.endsWith(".pdf", ignoreCase = true) && c.isFile) {
                    if (abs in outByPath) continue
                    val size = c.length()
                    if (size <= 0L) continue
                    val fpUriString = PdfLauncherLogic.buildFileProviderUriString(abs, authority)
                    val parentRel = formatParent(c.parent, primaryRoot)
                    outByPath[abs] = PdfResolvedEntry(
                        uriString = fpUriString,
                        name = name,
                        displayPath = abs,
                        parentLabel = parentRel,
                        sizeBytes = size,
                        lastModifiedMs = c.lastModified(),
                        lastPageIndex = -1,
                        lastOpenedAt = 0L
                    )
                    if (outByPath.size >= MAX_TOTAL_PDFS) break
                }
            }
        }
    }

    private fun buildSections(
        stateByKey: Map<String, PdfReadingState>,
        deviceByPath: Map<String, PdfResolvedEntry>
    ): Pair<List<PdfEntry>, List<PdfEntry>> {
        @Suppress("DEPRECATION")
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        val authority = ownAuthority

        // Hoist persisted URI permissions once (zero wake-up of main or third-party providers).
        val persistedReadUris = runCatching {
            contentResolver.persistedUriPermissions
                .filter { it.isReadPermission }
                .mapTo(HashSet()) { it.uri.toString() }
        }.getOrDefault(emptySet())

        val myPid = Process.myPid()
        val myUid = Process.myUid()

        val result = PdfLauncherLogic.resolveSections(
            stateByKey = stateByKey,
            deviceByPath = deviceByPath,
            ownAuthority = authority,
            probeLocalFile = { path ->
                val f = File(path)
                val size = if (f.isFile) f.length() else 0L
                if (size > 0L) {
                    PdfLocalFileSnapshot(
                        absolutePath = f.absolutePath,
                        name = f.name,
                        parentPath = f.parent,
                        sizeBytes = size,
                        lastModifiedMs = f.lastModified()
                    )
                } else {
                    null
                }
            },
            classifyContentUri = { uriStr ->
                classifyContentUri(uriStr, authority, persistedReadUris, myPid, myUid)
            },
            formatParent = { parent -> formatParent(parent, primaryRoot) }
        )

        return result.recents.mapNotNull(::toPdfEntry) to result.deviceOnly.mapNotNull(::toPdfEntry)
    }

    private fun classifyContentUri(
        uriStr: String,
        authority: String,
        persistedReadUris: Set<String>,
        pid: Int,
        uid: Int
    ): PdfContentUriAccess {
        val parsed = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return PdfContentUriAccess.DENIED
        if (parsed.scheme != "content") return PdfContentUriAccess.DENIED
        val uriAuthority = parsed.authority.orEmpty()
        // Own FileProvider (SMB, SFTP, FTP, WebDAV, archive): never probe provider I/O.
        if (uriAuthority == authority) return PdfContentUriAccess.OWN_OR_PERSISTED
        // Persisted SAF document or SAF document-tree URI.
        val treeUriStr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                if (DocumentsContract.isTreeUri(parsed)) {
                    DocumentsContract.buildTreeDocumentUri(
                        uriAuthority,
                        DocumentsContract.getTreeDocumentId(parsed)
                    ).toString()
                } else {
                    null
                }
            }.getOrNull()
        } else {
            null
        }
        if (PdfLauncherLogic.isPersistedReadUri(uriStr, persistedReadUris, treeUriStr)) {
            return PdfContentUriAccess.OWN_OR_PERSISTED
        }
        // Active grant check via system_server (guarded against cross-user SecurityException
        // from Dual Apps / Work Profile / Private Space).
        val granted = runCatching {
            checkUriPermission(parsed, pid, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        return if (granted) PdfContentUriAccess.TRANSIENT_GRANT else PdfContentUriAccess.DENIED
    }

    private fun toPdfEntry(resolved: PdfResolvedEntry): PdfEntry? {
        val uri = runCatching { Uri.parse(resolved.uriString) }.getOrNull() ?: return null
        return PdfEntry(
            uri = uri,
            name = resolved.name,
            displayPath = resolved.displayPath,
            parentLabel = resolved.parentLabel,
            sizeBytes = resolved.sizeBytes,
            lastModifiedMs = resolved.lastModifiedMs,
            lastPageIndex = resolved.lastPageIndex,
            lastOpenedAt = resolved.lastOpenedAt,
            fallbackStateKey = resolved.fallbackStateKey,
            searchText = normalizeSearch("${resolved.name} ${resolved.parentLabel.orEmpty()}")
        )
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
        adapter.submitList(rows)
        val isEmpty = rows.isEmpty() && !binding.progressBar.isVisible
        binding.emptyView.isVisible = isEmpty
        binding.recyclerView.isVisible = !isEmpty
    }

    private fun launchViewer(
        uri: Uri,
        displayName: String?,
        displayPath: String?,
        fileSize: Long,
        fallbackStateKey: String?,
        sourceEntry: PdfEntry? = null
    ) {
        var canonicalUri = uri
        if (displayPath != null && PdfLauncherLogic.isLocalPosixPath(displayPath)) {
            val localFile = File(displayPath)
            if (!localFile.isFile || localFile.length() <= 0L) {
                AppLogStore.logActivity(this, "PDF", "Skipped missing or trashed PDF: $displayPath")
                Toast.makeText(
                    this,
                    R.string.pdf_launcher_file_not_found,
                    Toast.LENGTH_SHORT
                ).show()
                removeEntryFromLists(sourceEntry, displayPath)
                return
            }
            // Use canonical own-FileProvider URI for readable local PDFs so Android's
            // documentLaunchMode="intoExisting" matches FileListFragment's URI byte-for-byte
            // (never wakes main process because PdfSourceLoader opens displayPath via POSIX).
            if (localFile.canRead()) {
                val normalizedPath = DocumentTaskKeyLogic.normalizeLocalPosixPath(
                    localFile.absolutePath,
                    DocumentTaskRouter.primaryRoot()
                )
                canonicalUri = Uri.parse(
                    PdfLauncherLogic.buildFileProviderUriString(normalizedPath, ownAuthority)
                )
            }
        }
        // Reload config fresh so toggles made in Files -> Settings take effect immediately.
        runtimeConfig = PdfViewerThemeHelper.loadConfig(this)
        hideRestorePillUi(clearPendingCount = true)
        val identity = DocumentTaskRouter.computeIdentity(
            context = this,
            uri = canonicalUri,
            displayPath = displayPath
        )
        val decision = DocumentTaskRouter.decideRoute(
            context = this,
            family = DocumentViewerFamily.PDF,
            identity = identity,
            fallbackStateKey = fallbackStateKey,
            isDraft = false,
            openInNewWindow = runtimeConfig.openInNewWindow
        )
        if (decision !is MultiTabRouteDecision.FocusExistingTab) {
            PdfTabSessionStore.clearSessionIfNoLivePrimaryAsync(this)
        }
        fun buildViewIntent(u: Uri): Intent = PdfViewerContract.buildRoutedIntent(
            context = this,
            decision = decision,
            uri = u,
            displayName = displayName,
            effectiveDisplayPath = displayPath ?: identity.localPosixPath,
            fileSize = fileSize,
            fallbackStateKey = fallbackStateKey,
            canonicalKey = identity.canonicalKey
        )
        try {
            startActivity(buildViewIntent(canonicalUri))
        } catch (_: SecurityException) {
            // If a local file still exists on disk but its MediaStore URI changed/expired, retry
            // seamlessly with our own FileProvider URI.
            if (displayPath != null && PdfLauncherLogic.isLocalPosixPath(displayPath) &&
                canonicalUri.authority != ownAuthority && File(displayPath).isFile
            ) {
                val fpUri = Uri.parse(
                    PdfLauncherLogic.buildFileProviderUriString(displayPath, ownAuthority)
                )
                try {
                    startActivity(buildViewIntent(fpUri))
                    return
                } catch (_: Exception) {
                }
            }
            // Expired external URI grant is an expected Android lifecycle event, not an app error.
            AppLogStore.logActivity(
                this,
                "PDF",
                "Expired URI permission in PDF launcher: ${displayPath ?: uri}"
            )
            Toast.makeText(
                this,
                R.string.pdf_viewer_error_permission_expired,
                Toast.LENGTH_LONG
            ).show()
            removeEntryFromLists(sourceEntry, displayPath)
        } catch (e: Exception) {
            AppLogStore.logError(this, "PDF", "Failed to launch PDF viewer: ${displayPath ?: uri}", e)
            Toast.makeText(
                this,
                R.string.pdf_viewer_error_open_failed,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun removeEntryFromLists(sourceEntry: PdfEntry?, displayPath: String?) {
        val stableId = sourceEntry?.stableId
        if (stableId != null) {
            allRecent = allRecent.filterNot { it.stableId == stableId }
            allDevice = allDevice.filterNot { it.stableId == stableId }
        }
        if (displayPath != null && displayPath in lastDeviceByPath) {
            lastDeviceByPath = lastDeviceByPath.filterKeys { it != displayPath }
        }
        if (stableId != null || displayPath != null) {
            renderFiltered()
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

    private data class PdfEntry(
        val uri: Uri,
        val name: String,
        val displayPath: String?,
        val parentLabel: String?,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val lastPageIndex: Int,
        val lastOpenedAt: Long,
        val fallbackStateKey: String?,
        val searchText: String
    ) {
        val stableId: String
            get() = displayPath ?: uri.toString()
    }

    private sealed class Row {
        data class Header(val title: String) : Row()
        data class Item(val entry: PdfEntry) : Row()
    }

    private class PdfListAdapter(
        private val onClick: (PdfEntry) -> Unit
    ) : ListAdapter<Row, RecyclerView.ViewHolder>(ROW_DIFF) {

        override fun getItemViewType(position: Int): Int = when (getItem(position)) {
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
            when (val row = getItem(position)) {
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

            private val ROW_DIFF = object : DiffUtil.ItemCallback<Row>() {
                override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean = when {
                    oldItem is Row.Header && newItem is Row.Header -> oldItem.title == newItem.title
                    oldItem is Row.Item && newItem is Row.Item -> oldItem.entry.stableId == newItem.entry.stableId
                    else -> false
                }

                override fun areContentsTheSame(oldItem: Row, newItem: Row): Boolean =
                    oldItem == newItem
            }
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

        private fun isSymlinkFast(absPath: String): Boolean = try {
            OsConstants.S_ISLNK(Os.lstat(absPath).st_mode)
        } catch (_: Exception) {
            false
        }
    }
}
