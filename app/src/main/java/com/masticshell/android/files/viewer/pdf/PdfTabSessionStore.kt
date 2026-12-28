/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.DocumentsContract
import com.masticshell.android.files.viewer.DocumentTabLogic
import com.masticshell.android.files.viewer.DocumentTaskKeyLogic
import com.masticshell.android.files.viewer.DocumentTaskRouter
import com.masticshell.android.files.viewer.DocumentViewerFamily
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Callable
import java.util.concurrent.Executors

data class SavedPdfTabEntry(
    val uriString: String,
    val displayPath: String?,
    val displayName: String,
    val fileSize: Long,
    val fallbackStateKey: String?,
    val canonicalKey: String
)

data class SavedPdfTabSession(
    val entries: List<SavedPdfTabEntry>,
    val activeIndex: Int,
    val activeCanonicalKey: String?,
    val savedAtMs: Long
)

/**
 * Atomic, FIFO-serialized, cross-process-safe storage for the Primary PDF window's tab session.
 * All save/clear/load operations serialize on a single FIFO executor + dedicated FileLock so
 * explicit last-tab close immediately followed by PdfLauncherActivity.onResume() never races.
 * Strictly isolated from AppProvider / java8.nio.file.Path.
 */
object PdfTabSessionStore {
    private const val SESSION_FILE = "pdf_tab_session.json"
    private const val SESSION_LOCK = "pdf_tab_session.lock"

    private val lockMonitor = Any()
    private val fifoExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PdfTabSessionIO").apply { isDaemon = true }
    }

    fun saveSessionAsync(
        context: Context,
        entries: List<SavedPdfTabEntry>,
        activeIndex: Int,
        activeCanonicalKey: String?
    ) {
        val appCtx = context.applicationContext ?: context
        val snapshot = entries.toList()
        fifoExecutor.execute {
            if (snapshot.isEmpty()) {
                deleteSessionFileLocked(appCtx)
            } else {
                writeSessionFileLocked(appCtx, snapshot, activeIndex, activeCanonicalKey)
            }
        }
    }

    fun clearSessionAsync(context: Context) {
        val appCtx = context.applicationContext ?: context
        fifoExecutor.execute {
            deleteSessionFileLocked(appCtx)
        }
    }

    fun clearSessionSync(context: Context) {
        val appCtx = context.applicationContext ?: context
        try {
            fifoExecutor.submit { deleteSessionFileLocked(appCtx) }.get()
        } catch (_: Exception) {
            deleteSessionFileLocked(appCtx)
        }
    }

    fun clearSessionIfNoLivePrimaryAsync(context: Context) {
        if (!DocumentTaskRouter.hasLivePrimaryWindow(context, DocumentViewerFamily.PDF)) {
            clearSessionAsync(context)
        }
    }

    /**
     * Loads and validates saved PDF tabs on the FIFO executor, filtering out deleted local files
     * and expired transient content:// URIs while preserving persisted SAF documents/trees and
     * own-FileProvider (remote/SMB/SFTP) entries.
     */
    fun loadValidatedSession(context: Context): SavedPdfTabSession? {
        val appCtx = context.applicationContext ?: context
        return try {
            fifoExecutor.submit(Callable {
                val raw = readSessionFileLocked(appCtx) ?: return@Callable null
                filterValidEntries(appCtx, raw)
            }).get()
        } catch (_: Exception) {
            null
        }
    }

    private fun filterValidEntries(appCtx: Context, raw: SavedPdfTabSession): SavedPdfTabSession? {
        if (raw.entries.isEmpty()) return null
        val ownAuthority = DocumentTaskRouter.ownAuthority(appCtx)
        val persistedReadUris = try {
            appCtx.contentResolver.persistedUriPermissions
                .asSequence()
                .filter { it.isReadPermission }
                .map { it.uri.toString() }
                .toSet()
        } catch (_: Exception) {
            emptySet()
        }
        val valid = ArrayList<SavedPdfTabEntry>(raw.entries.size)
        val seenKeys = HashSet<String>(raw.entries.size)
        for (entry in raw.entries) {
            val key = entry.canonicalKey.ifBlank {
                DocumentTaskKeyLogic.computeCanonicalKey(
                    uriString = entry.uriString,
                    displayPath = entry.displayPath,
                    extraPathUri = null,
                    ownAuthority = ownAuthority,
                    primaryRoot = DocumentTaskRouter.primaryRoot()
                ).canonicalKey
            }
            if (key.isBlank() || !seenKeys.add(key)) continue
            if (isEntryAccessible(entry, ownAuthority, persistedReadUris)) {
                valid += entry.copy(canonicalKey = key)
            }
        }
        if (valid.isEmpty()) return null
        val matchedIndex = raw.activeCanonicalKey?.takeIf { it.isNotBlank() }?.let { ak ->
            valid.indexOfFirst { it.canonicalKey == ak }
        } ?: -1
        val clampedIndex = if (matchedIndex >= 0) matchedIndex else raw.activeIndex.coerceIn(0, valid.lastIndex)
        return SavedPdfTabSession(
            entries = valid,
            activeIndex = clampedIndex,
            activeCanonicalKey = valid[clampedIndex].canonicalKey,
            savedAtMs = raw.savedAtMs
        )
    }

    private fun isEntryAccessible(
        entry: SavedPdfTabEntry,
        ownAuthority: String,
        persistedReadUris: Set<String>
    ): Boolean {
        val path = entry.displayPath
        if (!path.isNullOrBlank() && PdfLauncherLogic.isLocalPosixPath(path)) {
            val f = File(path)
            return f.isFile && f.canRead() && f.length() > 0L
        }
        val uri = runCatching { Uri.parse(entry.uriString) }.getOrNull() ?: return false
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val f = uri.path?.let(::File) ?: return false
            return f.isFile && f.canRead() && f.length() > 0L
        }
        if (uri.scheme.equals("content", ignoreCase = true)) {
            if (uri.authority == ownAuthority) {
                val localFromFp = PdfLauncherLogic.extractLocalFilePath(entry.uriString, ownAuthority)
                if (localFromFp != null) {
                    val f = File(localFromFp)
                    return f.isFile && f.canRead() && f.length() > 0L
                }
                // Remote own-FileProvider URI (SMB/SFTP/FTP/WebDAV)
                return true
            }
            // External content:// URI: only restore if persisted (SAF document or SAF tree)
            val treeUriStr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                DocumentsContract.isTreeUri(uri)
            ) {
                runCatching {
                    DocumentsContract.buildTreeDocumentUri(
                        uri.authority,
                        DocumentsContract.getTreeDocumentId(uri)
                    ).toString()
                }.getOrNull()
            } else {
                null
            }
            return PdfLauncherLogic.isPersistedReadUri(entry.uriString, persistedReadUris, treeUriStr)
        }
        return false
    }

    private fun readSessionFileLocked(appCtx: Context): SavedPdfTabSession? = withLock(appCtx) {
        val file = File(appCtx.noBackupFilesDir, SESSION_FILE)
        if (!file.isFile) return@withLock null
        val root = try {
            JSONObject(file.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            return@withLock null
        }
        val arr = root.optJSONArray("tabs") ?: return@withLock null
        val list = ArrayList<SavedPdfTabEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val uriStr = obj.optString("uri", "")
            if (uriStr.isBlank()) continue
            list += SavedPdfTabEntry(
                uriString = uriStr,
                displayPath = obj.optString("path", "").takeIf { it.isNotEmpty() },
                displayName = obj.optString("name", "document.pdf").ifBlank { "document.pdf" },
                fileSize = obj.optLong("size", -1L),
                fallbackStateKey = obj.optString("fallbackKey", "").takeIf { it.isNotEmpty() },
                canonicalKey = obj.optString("key", "")
            )
        }
        if (list.isEmpty()) return@withLock null
        SavedPdfTabSession(
            entries = list,
            activeIndex = root.optInt("activeIndex", 0).coerceIn(0, list.lastIndex),
            activeCanonicalKey = root.optString("activeKey", "").takeIf { it.isNotEmpty() },
            savedAtMs = root.optLong("ts", 0L)
        )
    }

    private fun writeSessionFileLocked(
        appCtx: Context,
        entries: List<SavedPdfTabEntry>,
        activeIndex: Int,
        activeCanonicalKey: String?
    ) = withLock(appCtx) {
        val file = File(appCtx.noBackupFilesDir, SESSION_FILE)
        val limited = entries.take(DocumentTabLogic.MAX_TABS_PER_WINDOW)
        val clampedIdx = activeIndex.coerceIn(0, (limited.size - 1).coerceAtLeast(0))
        val root = JSONObject().apply {
            put("activeIndex", clampedIdx)
            put("activeKey", activeCanonicalKey ?: limited.getOrNull(clampedIdx)?.canonicalKey.orEmpty())
            put("ts", System.currentTimeMillis())
            val arr = JSONArray()
            for (e in limited) {
                arr.put(JSONObject().apply {
                    put("uri", e.uriString)
                    if (!e.displayPath.isNullOrBlank()) put("path", e.displayPath)
                    put("name", e.displayName)
                    put("size", e.fileSize)
                    if (!e.fallbackStateKey.isNullOrBlank()) put("fallbackKey", e.fallbackStateKey)
                    put("key", e.canonicalKey)
                })
            }
            put("tabs", arr)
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

    private fun deleteSessionFileLocked(appCtx: Context) = withLock(appCtx) {
        try {
            val file = File(appCtx.noBackupFilesDir, SESSION_FILE)
            if (file.exists()) file.delete()
        } catch (_: Exception) {
        }
    }

    private inline fun <T> withLock(appCtx: Context, block: () -> T): T =
        synchronized(lockMonitor) {
            val lockFile = File(appCtx.noBackupFilesDir, SESSION_LOCK)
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
}
