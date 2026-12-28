/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer

import android.app.Activity
import android.app.ActivityManager
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.Settings
import android.system.Os
import androidx.preference.PreferenceManager
import com.masticshell.android.files.viewer.pdf.PdfViewerContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Multi-tab & multi-window task router for both PDF Viewer (:pdf_viewer) and Text Editor (main).
 *
 * Uses the Two-Activity Manifest Architecture:
 * - Primary tabbed window: PdfViewerActivity / TextEditorActivity (singleTask, documentLaunchMode=never)
 * - Detached isolated windows: PdfDetachedViewerActivity / TextEditorDetachedActivity
 *   (singleTop, documentLaunchMode=intoExisting, data=masticshell-window://<family>/<windowId>)
 *
 * Strictly avoids referencing AppProvider, java8.nio.file.Path, PdfViewerActivity::class, or
 * android.graphics.pdf so it remains 100% safe to invoke from both main and :pdf_viewer processes.
 */
object DocumentTaskRouter {
    const val PDF_VIEWER_CLASS = "com.masticshell.android.files.viewer.pdf.PdfViewerActivity"
    const val PDF_DETACHED_VIEWER_CLASS = "com.masticshell.android.files.viewer.pdf.PdfDetachedViewerActivity"
    const val TEXT_EDITOR_CLASS = "com.masticshell.android.files.viewer.text.TextEditorActivity"
    const val TEXT_DETACHED_EDITOR_CLASS = "com.masticshell.android.files.viewer.text.TextEditorDetachedActivity"

    const val ACTION_DETACHED_WINDOW = "com.masticshell.android.files.action.DETACHED_DOCUMENT_WINDOW"
    const val ACTION_PRIMARY_COMMAND = "com.masticshell.android.files.action.PRIMARY_DOCUMENT_COMMAND"

    const val EXTRA_CANONICAL_DOC_KEY = "com.masticshell.android.files.extra.CANONICAL_DOC_KEY"
    const val EXTRA_DRAFT_ID = "com.masticshell.android.files.extra.DRAFT_ID"
    const val EXTRA_DOCUMENT_URI = "com.masticshell.android.files.extra.DOCUMENT_URI"
    const val EXTRA_MIME_TYPE = "com.masticshell.android.files.extra.DOCUMENT_MIME_TYPE"
    const val EXTRA_FOCUS_TAB_ID = "com.masticshell.android.files.extra.FOCUS_TAB_ID"
    const val EXTRA_RETRY_IF_UNHEALTHY = "com.masticshell.android.files.extra.RETRY_IF_UNHEALTHY"
    const val EXTRA_TRANSFER_ID = "com.masticshell.android.files.extra.TRANSFER_ID"
    const val EXTRA_RESTORE_SESSION = "com.masticshell.android.files.extra.RESTORE_SESSION"
    const val EXTRA_DETACHED_WINDOW_ID = "com.masticshell.android.files.extra.DETACHED_WINDOW_ID"

    const val DRAFT_URI_SCHEME = "masticshell-draft"

    private const val LIVE_PDF_WINDOWS_FILE = "live_pdf_tasks.json"
    private const val LIVE_PDF_WINDOWS_LOCK = "live_pdf_tasks.lock"

    private val inProcessWindows = ConcurrentHashMap<Int, LiveWindowRecord>()
    private val removedPdfTaskIds = java.util.Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>())
    private val pdfFileLockMonitor = Any()
    private val pdfRegistryIo = Executors.newSingleThreadExecutor { r ->
        Thread(r, "DocTaskRegistryIO").apply { isDaemon = true }
    }

    fun ownAuthority(context: Context): String = "${context.packageName}.file_provider"

    @Suppress("DEPRECATION")
    fun primaryRoot(): String =
        Environment.getExternalStorageDirectory().absolutePath.trimEnd('/').ifEmpty { "/storage/emulated/0" }

    fun primaryClassName(family: DocumentViewerFamily): String = when (family) {
        DocumentViewerFamily.PDF -> PDF_VIEWER_CLASS
        DocumentViewerFamily.TEXT -> TEXT_EDITOR_CLASS
    }

    fun detachedClassName(family: DocumentViewerFamily): String = when (family) {
        DocumentViewerFamily.PDF -> PDF_DETACHED_VIEWER_CLASS
        DocumentViewerFamily.TEXT -> TEXT_DETACHED_EDITOR_CLASS
    }

    fun isPdfOpenInNewWindow(context: Context): Boolean {
        val cfgFile = PdfViewerContract.configFile(context)
        if (cfgFile.isFile) {
            try {
                val json = JSONObject(cfgFile.readText(Charsets.UTF_8))
                if (json.has("open_in_new_window")) {
                    return json.optBoolean("open_in_new_window", false)
                }
            } catch (_: Exception) {
            }
        }
        return try {
            PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean("key_pdf_open_in_new_window", false)
        } catch (_: Exception) {
            false
        }
    }

    fun isTextEditorOpenInNewWindow(context: Context): Boolean = try {
        PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean("key_text_editor_open_in_new_window", false)
    } catch (_: Exception) {
        false
    }

    fun statInode(localPosixPath: String?): DocumentInode? {
        if (localPosixPath.isNullOrBlank()) return null
        return try {
            val st = Os.stat(localPosixPath)
            DocumentInode(st.st_dev, st.st_ino)
        } catch (_: Throwable) {
            null
        }
    }

    fun computeIdentity(
        context: Context,
        uri: Uri?,
        displayPath: String? = null,
        extraPathUri: String? = null,
        draftId: String? = null
    ): DocumentIdentity {
        val base = DocumentTaskKeyLogic.computeCanonicalKey(
            uriString = uri?.toString(),
            displayPath = displayPath,
            extraPathUri = extraPathUri,
            ownAuthority = ownAuthority(context),
            primaryRoot = primaryRoot(),
            draftId = draftId
        )
        val inode = statInode(base.localPosixPath)
        return if (inode != null) base.copy(inode = inode) else base
    }

    fun extractDocumentUri(intent: Intent?): Uri? {
        if (intent == null) return null
        val extra = runCatching { intent.getStringExtra(EXTRA_DOCUMENT_URI) }.getOrNull()
        if (!extra.isNullOrBlank()) {
            return runCatching { Uri.parse(extra) }.getOrNull()
        }
        val data = intent.data
        if (data != null && data.scheme.equals(DocumentTabLogic.DETACHED_URI_SCHEME, ignoreCase = true)) {
            return null
        }
        return data
    }

    fun extractWindowId(intent: Intent?, family: DocumentViewerFamily, isDetached: Boolean): String {
        if (!isDetached) return DocumentTabLogic.WINDOW_ID_PRIMARY
        val fromUri = DocumentTabLogic.parseDetachedWindowId(intent?.dataString, family)
        if (!fromUri.isNullOrBlank()) return fromUri
        val fromExtra = runCatching { intent?.getStringExtra(EXTRA_DETACHED_WINDOW_ID) }.getOrNull()
        if (!fromExtra.isNullOrBlank()) return fromExtra
        return UUID.randomUUID().toString()
    }

    fun computeIdentityFromIntent(context: Context, intent: Intent): DocumentIdentity {
        val draftId = runCatching { intent.getStringExtra(EXTRA_DRAFT_ID) }.getOrNull()
        val displayPath = runCatching {
            intent.getStringExtra(PdfViewerContract.EXTRA_DISPLAY_PATH)
        }.getOrNull()
        val pathUriExtraName = "${context.packageName}.extra.PATH_URI"
        val extraPathUri = runCatching { intent.getStringExtra(pathUriExtraName) }.getOrNull()
        val docUri = extractDocumentUri(intent)
        return computeIdentity(
            context = context,
            uri = docUri,
            displayPath = displayPath,
            extraPathUri = extraPathUri,
            draftId = draftId
        )
    }

    /**
     * Attaches URI permission grants safely via ClipData (which Android's Intent.filterEquals()
     * ignores) so Detached/Primary intents forward external content:// grants reliably without
     * breaking documentLaunchMode="intoExisting" window matching.
     */
    fun attachContentUriGrant(
        context: Context,
        intent: Intent,
        docUri: Uri?,
        includeWrite: Boolean
    ) {
        if (docUri == null || !docUri.scheme.equals("content", ignoreCase = true)) return
        val ownAuth = ownAuthority(context)
        if (docUri.authority == ownAuth) {
            intent.clipData = ClipData.newRawUri("", docUri)
            var flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            if (includeWrite) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            intent.addFlags(flags)
            return
        }
        var grantFlags = 0
        val pid = Process.myPid()
        val uid = Process.myUid()
        val hasRead = runCatching {
            context.checkUriPermission(docUri, pid, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (hasRead) {
            grantFlags = grantFlags or Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        if (includeWrite) {
            val hasWrite = runCatching {
                context.checkUriPermission(docUri, pid, uid, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) ==
                    PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
            if (hasWrite) {
                grantFlags = grantFlags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            }
        }
        // Only attach ClipData + grant flags when caller actually holds permission on this foreign
        // authority; forcing FLAG_GRANT_READ without permission triggers SecurityException in ATMS!
        if (grantFlags != 0) {
            intent.clipData = ClipData.newRawUri("", docUri)
            intent.addFlags(grantFlags)
        }
    }

    /**
     * Builds a Detached window Intent adhering strictly to the 7-field Intent.filterEquals()
     * invariant (ACTION_DETACHED_WINDOW, data=masticshell-window://<family>/<windowId>,
     * type=null, identifier=null, explicit component, no categories, NEW_DOCUMENT | SINGLE_TOP).
     */
    fun buildDetachedWindowIntent(
        context: Context,
        family: DocumentViewerFamily,
        windowId: String
    ): Intent {
        val windowUri = Uri.parse(DocumentTabLogic.buildDetachedWindowUri(family, windowId))
        return Intent(ACTION_DETACHED_WINDOW, windowUri)
            .setComponent(ComponentName(context.packageName, detachedClassName(family)))
            .putExtra(EXTRA_DETACHED_WINDOW_ID, windowId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply {
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
    }

    fun buildPrimaryWindowIntent(
        context: Context,
        family: DocumentViewerFamily,
        action: String = ACTION_PRIMARY_COMMAND
    ): Intent = Intent(action)
        .setComponent(ComponentName(context.packageName, primaryClassName(family)))
        .apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

    // region Live Window Registry (in-process for Text Editor, cross-process JSON for :pdf_viewer)

    fun registerMainLiveWindow(record: LiveWindowRecord) {
        if (record.taskId < 0) return
        inProcessWindows[record.taskId] = record
    }

    fun unregisterMainLiveWindow(taskId: Int) {
        if (taskId >= 0) {
            inProcessWindows.remove(taskId)
        }
    }

    fun registerPdfLiveWindow(context: Context, record: LiveWindowRecord) {
        if (record.taskId < 0) return
        removedPdfTaskIds.remove(record.taskId)
        inProcessWindows[record.taskId] = record
        val appCtx = context.applicationContext ?: context
        val bootCount = currentBootCount(appCtx)
        pdfRegistryIo.execute {
            updatePdfLiveWindowsFile(appCtx) { root ->
                root.put(record.taskId.toString(), serializeWindowRecord(record, bootCount))
            }
        }
    }

    fun unregisterPdfLiveWindow(context: Context, taskId: Int) {
        if (taskId < 0) return
        removedPdfTaskIds.add(taskId)
        inProcessWindows.remove(taskId)
        val appCtx = context.applicationContext ?: context
        pdfRegistryIo.execute {
            updatePdfLiveWindowsFile(appCtx) { root ->
                root.remove(taskId.toString())
            }
        }
    }

    // endregion

    // region Task Inspection & Routing

    fun hasAnyLiveViewerTask(context: Context, family: DocumentViewerFamily): Boolean =
        snapshotMultiTabTasks(context, family).any { it.hasActivities }

    fun hasLivePrimaryWindow(context: Context, family: DocumentViewerFamily): Boolean =
        snapshotMultiTabTasks(context, family).any { it.isPrimary && it.hasActivities }

    fun decideRoute(
        context: Context,
        family: DocumentViewerFamily,
        identity: DocumentIdentity,
        fallbackStateKey: String? = null,
        isDraft: Boolean = false,
        openInNewWindow: Boolean,
        excludeWindowId: String? = null
    ): MultiTabRouteDecision {
        val candidates = snapshotMultiTabTasks(context, family)
        val activeTaskIds = candidates.asSequence()
            .filter { it.hasActivities }
            .map { it.taskId }
            .toSet()
        val liveMap = if (activeTaskIds.isNotEmpty()) {
            collectLiveWindows(context, family, activeTaskIds)
        } else {
            emptyMap()
        }
        return DocumentTabLogic.decideMultiTabRoute(
            family = family,
            target = identity,
            targetFallbackStateKey = fallbackStateKey,
            isDraft = isDraft,
            openInNewWindow = openInNewWindow,
            candidates = candidates,
            liveWindowsByTaskId = liveMap,
            excludeWindowId = excludeWindowId
        )
    }

    /**
     * Checks global deduplication across all other windows (excluding [excludeWindowId]) so an
     * external ACTION_VIEW arriving at Primary can redirect to a Detached window holding the file.
     */
    fun findExistingTabInOtherWindows(
        context: Context,
        family: DocumentViewerFamily,
        identity: DocumentIdentity,
        fallbackStateKey: String? = null,
        excludeWindowId: String
    ): MultiTabRouteDecision.FocusExistingTab? {
        val decision = decideRoute(
            context = context,
            family = family,
            identity = identity,
            fallbackStateKey = fallbackStateKey,
            isDraft = false,
            openInNewWindow = false,
            excludeWindowId = excludeWindowId
        )
        return decision as? MultiTabRouteDecision.FocusExistingTab
    }

    private fun snapshotMultiTabTasks(
        context: Context,
        family: DocumentViewerFamily
    ): List<MultiTabTaskCandidate> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return emptyList()
        val rawTasks = runCatching { am.appTasks }.getOrNull().orEmpty()
        if (rawTasks.isEmpty()) return emptyList()

        val primaryCls = primaryClassName(family)
        val detachedCls = detachedClassName(family)
        val result = ArrayList<MultiTabTaskCandidate>(rawTasks.size)

        for (appTask in rawTasks) {
            val info = runCatching { appTask.taskInfo }.getOrNull() ?: continue
            val taskId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.taskId
            } else {
                @Suppress("DEPRECATION")
                info.persistentId
            }
            if (taskId < 0) continue
            val baseIntent = info.baseIntent
            // Filter strictly by component class FIRST before touching extras/data.
            val compClass = baseIntent.component?.className ?: continue
            val isPrimary = when (compClass) {
                primaryCls -> true
                detachedCls -> false
                else -> continue
            }
            val windowId = if (isPrimary) {
                DocumentTabLogic.WINDOW_ID_PRIMARY
            } else {
                DocumentTabLogic.parseDetachedWindowId(baseIntent.dataString, family)
                    ?: runCatching { baseIntent.getStringExtra(EXTRA_DETACHED_WINDOW_ID) }.getOrNull()
                    ?: "task-$taskId"
            }
            val hasActivities = info.numActivities > 0
            val isRunning = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isRunning && hasActivities
            } else {
                hasActivities && info.topActivity != null
            }
            result += MultiTabTaskCandidate(
                taskId = taskId,
                windowId = windowId,
                isPrimary = isPrimary,
                hasActivities = hasActivities,
                isRunning = isRunning
            )
        }
        return result
    }

    private fun collectLiveWindows(
        context: Context,
        family: DocumentViewerFamily,
        activeTaskIds: Set<Int>
    ): Map<Int, LiveWindowRecord> {
        val out = HashMap<Int, LiveWindowRecord>()
        if (family == DocumentViewerFamily.PDF) {
            if (removedPdfTaskIds.size > 64) {
                val iter = removedPdfTaskIds.iterator()
                while (iter.hasNext()) {
                    if (iter.next() !in activeTaskIds) iter.remove()
                }
            }
            val disk = readPdfLiveWindowsFile(context.applicationContext ?: context, activeTaskIds)
            for ((tid, rec) in disk) {
                if (tid !in removedPdfTaskIds) {
                    out[tid] = rec
                }
            }
        }
        for ((tid, rec) in inProcessWindows) {
            if (rec.family == family && tid in activeTaskIds) {
                out[tid] = rec
            }
        }
        return out
    }

    // endregion

    // region Cross-Process PDF Window JSON Store

    private fun currentBootCount(appCtx: Context): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                Settings.Global.getInt(appCtx.contentResolver, Settings.Global.BOOT_COUNT, -1)
            }.getOrDefault(-1)
        } else {
            -1
        }

    private fun serializeWindowRecord(record: LiveWindowRecord, bootCount: Int): JSONObject =
        JSONObject().apply {
            put("windowId", record.windowId)
            put("isPrimary", record.isPrimary)
            put("activeTabId", record.activeTabId ?: "")
            put("pid", Process.myPid())
            put("boot", bootCount)
            put("ts", record.updatedAtMs)
            val tabsArr = JSONArray()
            for (tab in record.tabs) {
                tabsArr.put(JSONObject().apply {
                    put("tabId", tab.tabId)
                    put("key", tab.canonicalKey)
                    put("healthy", tab.healthy)
                    if (tab.inode != null) {
                        put("dev", tab.inode.dev)
                        put("ino", tab.inode.ino)
                    }
                    if (!tab.fallbackStateKey.isNullOrBlank()) {
                        put("fallbackKey", tab.fallbackStateKey)
                    }
                })
            }
            put("tabs", tabsArr)
        }

    private fun readPdfLiveWindowsFile(
        appCtx: Context,
        activeTaskIds: Set<Int>
    ): Map<Int, LiveWindowRecord> = withPdfRegistryLock(appCtx) {
        val file = File(appCtx.noBackupFilesDir, LIVE_PDF_WINDOWS_FILE)
        if (!file.isFile) return@withPdfRegistryLock emptyMap()
        val root = try {
            JSONObject(file.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            return@withPdfRegistryLock emptyMap()
        }
        val currentBoot = currentBootCount(appCtx)
        val out = HashMap<Int, LiveWindowRecord>()
        val iter = root.keys()
        while (iter.hasNext()) {
            val k = iter.next()
            val tid = k.toIntOrNull() ?: continue
            if (tid !in activeTaskIds) continue
            val obj = root.optJSONObject(k) ?: continue
            val entryBoot = obj.optInt("boot", -1)
            if (currentBoot >= 0 && entryBoot != currentBoot) continue
            val tabsArr = obj.optJSONArray("tabs") ?: continue
            val tabs = ArrayList<LiveTabRecord>(tabsArr.length())
            for (i in 0 until tabsArr.length()) {
                val t = tabsArr.optJSONObject(i) ?: continue
                val tabId = t.optString("tabId", "")
                val key = t.optString("key", "")
                if (tabId.isBlank() || key.isBlank()) continue
                val inode = if (t.has("dev") && t.has("ino")) {
                    DocumentInode(t.optLong("dev"), t.optLong("ino"))
                } else {
                    null
                }
                tabs += LiveTabRecord(
                    tabId = tabId,
                    canonicalKey = key,
                    inode = inode,
                    fallbackStateKey = t.optString("fallbackKey", "").takeIf { it.isNotEmpty() },
                    healthy = t.optBoolean("healthy", true)
                )
            }
            if (tabs.isEmpty()) continue
            val isPrimary = obj.optBoolean("isPrimary", false)
            val windowId = obj.optString("windowId", "").ifBlank {
                if (isPrimary) DocumentTabLogic.WINDOW_ID_PRIMARY else "task-$tid"
            }
            out[tid] = LiveWindowRecord(
                taskId = tid,
                windowId = windowId,
                family = DocumentViewerFamily.PDF,
                isPrimary = isPrimary,
                activeTabId = obj.optString("activeTabId", "").takeIf { it.isNotEmpty() },
                tabs = tabs,
                updatedAtMs = obj.optLong("ts", 0L)
            )
        }
        out
    }

    private fun updatePdfLiveWindowsFile(appCtx: Context, mutator: (JSONObject) -> Unit) {
        withPdfRegistryLock(appCtx) {
            val file = File(appCtx.noBackupFilesDir, LIVE_PDF_WINDOWS_FILE)
            val root = if (file.isFile) {
                try {
                    JSONObject(file.readText(Charsets.UTF_8))
                } catch (_: Exception) {
                    JSONObject()
                }
            } else {
                JSONObject()
            }
            mutator(root)
            if (root.length() > 64) {
                val keys = mutableListOf<Pair<String, Long>>()
                val it = root.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    keys += k to (root.optJSONObject(k)?.optLong("ts", 0L) ?: 0L)
                }
                keys.sortBy { it.second }
                for (i in 0 until (keys.size - 64)) {
                    root.remove(keys[i].first)
                }
            }
            val tmp = File(file.parentFile, "${file.name}.${Process.myPid()}.tmp")
            try {
                file.parentFile?.mkdirs()
                tmp.writeText(root.toString(), Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(root.toString(), Charsets.UTF_8)
                    tmp.delete()
                }
            } catch (_: Exception) {
                try { tmp.delete() } catch (_: Exception) {}
            }
        }
    }

    private inline fun <T> withPdfRegistryLock(appCtx: Context, block: () -> T): T =
        synchronized(pdfFileLockMonitor) {
            val lockFile = File(appCtx.noBackupFilesDir, LIVE_PDF_WINDOWS_LOCK)
            var raf: RandomAccessFile? = null
            var lock: java.nio.channels.FileLock? = null
            try {
                lockFile.parentFile?.mkdirs()
                raf = RandomAccessFile(lockFile, "rw")
                lock = raf.channel.lock()
            } catch (_: Exception) {
            }
            try {
                block()
            } finally {
                try { lock?.release() } catch (_: Exception) {}
                try { raf?.close() } catch (_: Exception) {}
            }
        }

    // endregion
}
