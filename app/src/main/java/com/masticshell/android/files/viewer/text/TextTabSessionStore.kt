/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.DocumentsContract
import com.masticshell.android.files.viewer.DocumentTabLogic
import com.masticshell.android.files.viewer.DocumentTaskKeyLogic
import com.masticshell.android.files.viewer.DocumentTaskRouter
import com.masticshell.android.files.viewer.DocumentViewerFamily
import com.masticshell.android.files.viewer.pdf.PdfLauncherLogic
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Callable
import java.util.concurrent.Executors

data class SavedTextTabEntry(
    val pathUriString: String,
    val displayPath: String?,
    val displayName: String,
    val mimeType: String?,
    val encodingName: String,
    val canonicalKey: String
)

data class SavedTextTabSession(
    val entries: List<SavedTextTabEntry>,
    val activeIndex: Int,
    val activeCanonicalKey: String?,
    val savedAtMs: Long
)

/**
 * Atomic, FIFO-serialized storage for the Primary Text Editor window's saved-file tab session.
 * Blank unsaved drafts are intentionally excluded before writing.
 */
object TextTabSessionStore {
    private const val SESSION_FILE = "text_tab_session.json"
    private const val SESSION_LOCK = "text_tab_session.lock"

    private val lockMonitor = Any()
    private val fifoExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "TextTabSessionIO").apply { isDaemon = true }
    }

    fun saveSessionAsync(
        context: Context,
        entries: List<SavedTextTabEntry>,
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

    fun clearSessionIfNoLivePrimaryAsync(context: Context) {
        if (!DocumentTaskRouter.hasLivePrimaryWindow(context, DocumentViewerFamily.TEXT)) {
            clearSessionAsync(context)
        }
    }

    fun loadValidatedSession(context: Context): SavedTextTabSession? {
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

    private fun filterValidEntries(appCtx: Context, raw: SavedTextTabSession): SavedTextTabSession? {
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
        val valid = ArrayList<SavedTextTabEntry>(raw.entries.size)
        val seenKeys = HashSet<String>(raw.entries.size)
        for (entry in raw.entries) {
            val key = entry.canonicalKey.ifBlank {
                DocumentTaskKeyLogic.computeCanonicalKey(
                    uriString = null,
                    displayPath = entry.displayPath,
                    extraPathUri = entry.pathUriString,
                    ownAuthority = ownAuthority,
                    primaryRoot = DocumentTaskRouter.primaryRoot()
                ).canonicalKey
            }
            if (key.isBlank() || key.startsWith("draft:") || !seenKeys.add(key)) continue
            if (isEntryAccessible(entry, ownAuthority, persistedReadUris)) {
                valid += entry.copy(canonicalKey = key)
            }
        }
        if (valid.isEmpty()) return null
        val matchedIndex = raw.activeCanonicalKey?.takeIf { it.isNotBlank() }?.let { ak ->
            valid.indexOfFirst { it.canonicalKey == ak }
        } ?: -1
        val clampedIndex = if (matchedIndex >= 0) matchedIndex else raw.activeIndex.coerceIn(0, valid.lastIndex)
        return SavedTextTabSession(
            entries = valid,
            activeIndex = clampedIndex,
            activeCanonicalKey = valid[clampedIndex].canonicalKey,
            savedAtMs = raw.savedAtMs
        )
    }

    private fun isEntryAccessible(
        entry: SavedTextTabEntry,
        ownAuthority: String,
        persistedReadUris: Set<String>
    ): Boolean {
        val path = entry.displayPath
        if (!path.isNullOrBlank() && PdfLauncherLogic.isLocalPosixPath(path)) {
            val f = File(path)
            return f.isFile && f.canRead()
        }
        val uriStr = entry.pathUriString
        val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return false
        return when (uri.scheme?.lowercase()) {
            "file" -> {
                val f = uri.path?.let(::File) ?: return false
                f.isFile && f.canRead()
            }
            "content" -> {
                if (uri.authority == ownAuthority) {
                    val localFromFp = PdfLauncherLogic.extractLocalFilePath(uriStr, ownAuthority)
                    if (localFromFp != null) {
                        val f = File(localFromFp)
                        f.isFile && f.canRead()
                    } else {
                        true
                    }
                } else {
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
                    PdfLauncherLogic.isPersistedReadUri(uriStr, persistedReadUris, treeUriStr)
                }
            }
            "document", "smb", "sftp", "ftp", "ftps", "ftpes", "dav", "davs" -> true
            else -> false
        }
    }

    private fun readSessionFileLocked(appCtx: Context): SavedTextTabSession? = withLock(appCtx) {
        val file = File(appCtx.noBackupFilesDir, SESSION_FILE)
        if (!file.isFile) return@withLock null
        val root = try {
            JSONObject(file.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            return@withLock null
        }
        val arr = root.optJSONArray("tabs") ?: return@withLock null
        val list = ArrayList<SavedTextTabEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val pathUri = obj.optString("pathUri", "")
            if (pathUri.isBlank()) continue
            list += SavedTextTabEntry(
                pathUriString = pathUri,
                displayPath = obj.optString("path", "").takeIf { it.isNotEmpty() },
                displayName = obj.optString("name", "note.txt").ifBlank { "note.txt" },
                mimeType = obj.optString("mime", "").takeIf { it.isNotEmpty() },
                encodingName = obj.optString("encoding", "UTF-8").ifBlank { "UTF-8" },
                canonicalKey = obj.optString("key", "")
            )
        }
        if (list.isEmpty()) return@withLock null
        SavedTextTabSession(
            entries = list,
            activeIndex = root.optInt("activeIndex", 0).coerceIn(0, list.lastIndex),
            activeCanonicalKey = root.optString("activeKey", "").takeIf { it.isNotEmpty() },
            savedAtMs = root.optLong("ts", 0L)
        )
    }

    private fun writeSessionFileLocked(
        appCtx: Context,
        entries: List<SavedTextTabEntry>,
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
                    put("pathUri", e.pathUriString)
                    if (!e.displayPath.isNullOrBlank()) put("path", e.displayPath)
                    put("name", e.displayName)
                    if (!e.mimeType.isNullOrBlank()) put("mime", e.mimeType)
                    put("encoding", e.encodingName)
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
