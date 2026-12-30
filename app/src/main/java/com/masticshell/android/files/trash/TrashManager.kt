/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.trash

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.masticshell.android.files.favorites.FavoritesStore
import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.logging.AppLogStore
import com.masticshell.android.files.provider.linux.isLinuxPath
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class TrashEntry(
    val id: String,
    val originalPath: String,
    val trashPath: String,
    val displayName: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val mimeType: String,
    val deletedAt: Long,
    val volumeRoot: String
) {
    val originalParent: String
        get() = File(originalPath).parent ?: "/"

    fun daysRemaining(retentionDays: Int, nowMs: Long = System.currentTimeMillis()): Int {
        if (retentionDays <= 0) return -1
        val expiryMs = deletedAt + retentionDays * DAY_MS
        val diff = expiryMs - nowMs
        if (diff <= 0L) return 0
        return ((diff + DAY_MS - 1L) / DAY_MS).toInt()
    }

    companion object {
        private const val DAY_MS = 24L * 60L * 60L * 1000L
    }
}

data class TrashMoveResult(
    val moved: List<TrashEntry>,
    val failedNames: List<String>
)

/**
 * Zero-copy local Trash manager.
 * Moves local files/directories instantaneously into `<volumeRoot>/.masticshell_trash/`
 * (with a `.nomedia` file so gallery apps ignore trashed media).
 */
object TrashManager {
    const val TRASH_DIR_NAME = ".masticshell_trash"
    private const val INDEX_FILE_NAME = "trash_index.json"
    private const val PURGE_INTERVAL_MS = 6L * 60L * 60L * 1000L
    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val MAX_SIZE_WALK_NODES = 4000

    private val lock = Any()

    @Volatile
    private var initialized = false

    @Volatile
    private var lastPurgeCheckMs = 0L

    private val entries = mutableListOf<TrashEntry>()

    private val _entriesLiveData = MutableLiveData<List<TrashEntry>>(emptyList())
    val entriesLiveData: LiveData<List<TrashEntry>> = _entriesLiveData

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val file = indexFile(context)
            entries.clear()
            if (file.exists()) {
                try {
                    val arr = JSONArray(file.readText(Charsets.UTF_8))
                    for (i in 0..<arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("id", "")
                        val trashPath = o.optString("trash", "")
                        val origPath = o.optString("orig", "")
                        if (id.isEmpty() || trashPath.isEmpty() || origPath.isEmpty()) continue
                        entries += TrashEntry(
                            id = id,
                            originalPath = origPath,
                            trashPath = trashPath,
                            displayName = o.optString("name", File(origPath).name),
                            isDirectory = o.optBoolean("isDir", false),
                            sizeBytes = o.optLong("size", 0L),
                            mimeType = o.optString("mime", "*/*"),
                            deletedAt = o.optLong("ts", 0L),
                            volumeRoot = o.optString("vol", "")
                        )
                    }
                } catch (_: Exception) {
                    entries.clear()
                }
            }
            initialized = true
            publishLocked()
        }
    }

    fun isInsideTrash(pathString: String): Boolean =
        pathString.contains("/$TRASH_DIR_NAME/") || pathString.endsWith("/$TRASH_DIR_NAME")

    fun isTrashDirectory(file: FileItem): Boolean =
        file.attributes.isDirectory && file.path.fileName?.toString() == TRASH_DIR_NAME

    fun canTrash(file: FileItem): Boolean = canTrash(file.path)

    /**
     * Zero-I/O structural check suitable for high-frequency drag-hover validation on the UI thread.
     * Actual trash execution still validates live existence and permissions via [canTrash].
     */
    fun isTrashablePathFast(path: Path): Boolean {
        if (!path.isLinuxPath || path.fileSystem.isReadOnly) return false
        val raw = path.toString()
        if (isInsideTrash(raw)) return false
        val absPath = File(raw).absolutePath
        val volRoot = resolveVolumeRoot(absPath) ?: return false
        return absPath != volRoot
    }

    fun canTrash(path: Path): Boolean {
        if (!path.isLinuxPath) return false
        val raw = path.toString()
        if (isInsideTrash(raw)) return false
        val file = File(raw)
        val volRoot = resolveVolumeRoot(file.absolutePath) ?: return false
        if (file.absolutePath == volRoot) return false
        val parent = file.parentFile ?: return false
        return file.exists() && parent.canWrite()
    }

    fun getTrashedOriginalPaths(context: Context): Set<String> {
        ensureLoaded(context)
        return synchronized(lock) {
            entries.mapTo(HashSet(entries.size)) { it.originalPath }
        }
    }

    fun getSummary(context: Context): Pair<Int, Long> {
        ensureLoaded(context)
        return synchronized(lock) {
            var total = 0L
            for (e in entries) total += e.sizeBytes.coerceAtLeast(0L)
            entries.size to total
        }
    }

    suspend fun refreshExisting(context: Context): List<TrashEntry> = withContext(Dispatchers.IO) {
        ensureLoaded(context)
        synchronized(lock) {
            val changed = entries.removeAll { !File(it.trashPath).exists() }
            if (changed) {
                persistLocked(context)
            }
            publishLocked()
            entries.toList()
        }
    }

    suspend fun moveToTrash(
        context: Context,
        files: Collection<FileItem>
    ): TrashMoveResult = withContext(Dispatchers.IO) {
        ensureLoaded(context)
        val moved = mutableListOf<TrashEntry>()
        val failed = mutableListOf<String>()
        val scanPaths = mutableListOf<String>()
        val now = System.currentTimeMillis()

        for (item in files) {
            val srcPath = item.path.toString()
            val src = File(srcPath)
            val name = src.name
            if (!src.exists()) {
                // Stale entry (e.g. from cached Recents): skip gracefully instead of raising an error.
                AppLogStore.logActivity(context, "TRASH", "Skipped already-missing file: ${src.absolutePath}")
                continue
            }
            val volRoot = resolveVolumeRoot(src.absolutePath)
            if (volRoot == null || isInsideTrash(src.absolutePath)) {
                failed += name
                AppLogStore.logError(context, "TRASH", "Cannot resolve trash volume for: ${src.absolutePath}")
                continue
            }
            val trashDir = ensureTrashDir(volRoot)
            if (trashDir == null) {
                failed += name
                AppLogStore.logError(context, "TRASH", "Cannot create trash dir in: $volRoot")
                continue
            }
            val id = UUID.randomUUID().toString()
            val safeName = name.replace('/', '_')
            val dst = File(trashDir, "${id}_$safeName")
            val isDir = src.isDirectory
            val fileLen = if (isDir) 0L else src.length().coerceAtLeast(0L)

            if (src.renameTo(dst)) {
                val size = if (isDir) computeSizeSafe(dst, 0, intArrayOf(0)) else fileLen
                val entry = TrashEntry(
                    id = id,
                    originalPath = src.absolutePath,
                    trashPath = dst.absolutePath,
                    displayName = name,
                    isDirectory = isDir,
                    sizeBytes = size,
                    mimeType = item.mimeType.value,
                    deletedAt = now,
                    volumeRoot = volRoot
                )
                moved += entry
                scanPaths += src.absolutePath
            } else {
                failed += name
                AppLogStore.logError(
                    context,
                    "TRASH",
                    "Failed to move to trash: ${src.absolutePath} -> ${dst.absolutePath}"
                )
            }
        }

        if (moved.isNotEmpty()) {
            synchronized(lock) {
                entries.addAll(0, moved)
                persistLocked(context)
                publishLocked()
            }
            scanMedia(context, scanPaths)
            if (moved.size == 1) {
                AppLogStore.logActivity(
                    context,
                    "TRASH",
                    "Moved to trash: ${moved[0].originalPath}",
                    "trash=${moved[0].trashPath}"
                )
            } else {
                AppLogStore.logActivity(
                    context,
                    "TRASH",
                    "Moved ${moved.size} items to trash",
                    moved.joinToString("\n") { it.originalPath }
                )
            }
        }
        TrashMoveResult(moved, failed)
    }

    suspend fun moveLocalFileToTrash(
        context: Context,
        file: File,
        mimeType: String = "*/*"
    ): TrashEntry? = withContext(Dispatchers.IO) {
        ensureLoaded(context)
        val volRoot = resolveVolumeRoot(file.absolutePath) ?: return@withContext null
        if (!file.exists() || isInsideTrash(file.absolutePath)) return@withContext null
        val trashDir = ensureTrashDir(volRoot) ?: return@withContext null
        val id = UUID.randomUUID().toString()
        val dst = File(trashDir, "${id}_${file.name.replace('/', '_')}")
        val isDir = file.isDirectory
        val fileLen = if (isDir) 0L else file.length().coerceAtLeast(0L)
        if (!file.renameTo(dst)) {
            AppLogStore.logError(
                context,
                "TRASH",
                "Failed to move local file to trash: ${file.absolutePath}"
            )
            return@withContext null
        }
        val size = if (isDir) computeSizeSafe(dst, 0, intArrayOf(0)) else fileLen
        val entry = TrashEntry(
            id = id,
            originalPath = file.absolutePath,
            trashPath = dst.absolutePath,
            displayName = file.name,
            isDirectory = isDir,
            sizeBytes = size,
            mimeType = mimeType,
            deletedAt = System.currentTimeMillis(),
            volumeRoot = volRoot
        )
        synchronized(lock) {
            entries.add(0, entry)
            persistLocked(context)
            publishLocked()
        }
        scanMedia(context, listOf(file.absolutePath))
        AppLogStore.logActivity(
            context,
            "TRASH",
            "Moved to trash: ${entry.originalPath}",
            "trash=${entry.trashPath}"
        )
        entry
    }

    suspend fun restore(
        context: Context,
        items: Collection<TrashEntry>
    ): Int = withContext(Dispatchers.IO) {
        ensureLoaded(context)
        val restoredIds = mutableSetOf<String>()
        val scanPaths = mutableListOf<String>()

        for (entry in items) {
            val src = File(entry.trashPath)
            if (!src.exists()) {
                restoredIds += entry.id
                continue
            }
            val orig = File(entry.originalPath)
            orig.parentFile?.mkdirs()
            val target = resolveUniqueTarget(orig)
            if (src.renameTo(target)) {
                restoredIds += entry.id
                scanPaths += target.absolutePath
            } else {
                AppLogStore.logError(
                    context,
                    "TRASH",
                    "Failed to restore: ${entry.trashPath} -> ${target.absolutePath}"
                )
            }
        }

        if (restoredIds.isNotEmpty()) {
            synchronized(lock) {
                entries.removeAll { it.id in restoredIds }
                persistLocked(context)
                publishLocked()
            }
            scanMedia(context, scanPaths)
            if (scanPaths.size == 1) {
                AppLogStore.logActivity(context, "TRASH", "Restored: ${scanPaths[0]}")
            } else if (scanPaths.isNotEmpty()) {
                AppLogStore.logActivity(
                    context,
                    "TRASH",
                    "Restored ${scanPaths.size} items",
                    scanPaths.joinToString("\n")
                )
            }
        }
        scanPaths.size
    }

    suspend fun deletePermanently(
        context: Context,
        items: Collection<TrashEntry>
    ): Int = withContext(Dispatchers.IO) {
        ensureLoaded(context)
        val removedIds = mutableSetOf<String>()
        val removedOrigPaths = mutableListOf<String>()

        for (entry in items) {
            val f = File(entry.trashPath)
            val ok = !f.exists() || deleteRecursive(f)
            if (ok) {
                removedIds += entry.id
                removedOrigPaths += entry.originalPath
            } else {
                AppLogStore.logError(
                    context,
                    "TRASH",
                    "Failed permanent delete: ${entry.trashPath} (orig=${entry.originalPath})"
                )
            }
        }

        if (removedIds.isNotEmpty()) {
            synchronized(lock) {
                entries.removeAll { it.id in removedIds }
                persistLocked(context)
                publishLocked()
            }
            FavoritesStore.removeByPaths(context, removedOrigPaths)
            if (removedOrigPaths.size == 1) {
                AppLogStore.logActivity(
                    context,
                    "TRASH",
                    "Deleted permanently: ${removedOrigPaths[0]}"
                )
            } else {
                AppLogStore.logActivity(
                    context,
                    "TRASH",
                    "Deleted ${removedOrigPaths.size} items permanently",
                    removedOrigPaths.joinToString("\n")
                )
            }
        }
        removedIds.size
    }

    suspend fun emptyTrash(context: Context): Int {
        ensureLoaded(context)
        val all = synchronized(lock) { entries.toList() }
        if (all.isNotEmpty()) {
            AppLogStore.logActivity(context, "TRASH", "Emptying trash (${all.size} items)")
        }
        return deletePermanently(context, all)
    }

    /**
     * Lazy, throttled expiration purge: returns immediately with zero IO when index is missing.
     */
    suspend fun purgeExpiredIfNeeded(context: Context, retentionDays: Int) {
        if (retentionDays <= 0) return
        val now = System.currentTimeMillis()
        if (now - lastPurgeCheckMs < PURGE_INTERVAL_MS) return
        val idxFile = indexFile(context)
        if (!idxFile.exists()) {
            lastPurgeCheckMs = now
            return
        }
        withContext(Dispatchers.IO) {
            lastPurgeCheckMs = System.currentTimeMillis()
            ensureLoaded(context)
            val cutoff = lastPurgeCheckMs - retentionDays * DAY_MS
            val expired = synchronized(lock) { entries.filter { it.deletedAt in 1..<cutoff } }
            if (expired.isNotEmpty()) {
                AppLogStore.logActivity(
                    context,
                    "TRASH",
                    "Auto-purging ${expired.size} expired trash items (retention=${retentionDays}d)"
                )
                deletePermanently(context, expired)
            }
        }
    }

    private fun resolveVolumeRoot(absPath: String): String? {
        @Suppress("DEPRECATION")
        val primary = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        if (absPath == primary || absPath.startsWith("$primary/")) {
            return primary
        }
        if (absPath.startsWith("/storage/")) {
            val parts = absPath.removePrefix("/storage/").split('/')
            if (parts.isNotEmpty() && parts[0].isNotEmpty() && parts[0] != "emulated") {
                return "/storage/${parts[0]}"
            }
            if (parts.size >= 2 && parts[0] == "emulated") {
                return "/storage/emulated/${parts[1]}"
            }
        }
        return null
    }

    private fun ensureTrashDir(volumeRoot: String): File? {
        val dir = File(volumeRoot, TRASH_DIR_NAME)
        if (!dir.exists() && !dir.mkdirs()) return null
        if (!dir.isDirectory) return null
        val nomedia = File(dir, ".nomedia")
        if (!nomedia.exists()) {
            try {
                nomedia.createNewFile()
            } catch (_: Exception) {
            }
        }
        return dir
    }

    private fun resolveUniqueTarget(desired: File): File {
        if (!desired.exists()) return desired
        val parent = desired.parentFile ?: return desired
        val name = desired.name
        val dot = if (desired.isDirectory) -1 else name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var counter = 1
        while (counter < 10_000) {
            val candidate = File(parent, "$base ($counter)$ext")
            if (!candidate.exists()) return candidate
            counter++
        }
        return File(parent, "${base}_${System.currentTimeMillis()}$ext")
    }

    private fun computeSizeSafe(file: File, depth: Int, visited: IntArray): Long {
        if (depth > 24 || visited[0] >= MAX_SIZE_WALK_NODES) return 0L
        visited[0]++
        if (!file.isDirectory) return file.length().coerceAtLeast(0L)
        // Skip symlinks to prevent cycles.
        try {
            if (file.canonicalPath != file.absolutePath && depth > 0) return 0L
        } catch (_: Exception) {
            return 0L
        }
        var sum = 0L
        val children = file.listFiles() ?: return 0L
        for (c in children) {
            if (visited[0] >= MAX_SIZE_WALK_NODES) break
            sum += computeSizeSafe(c, depth + 1, visited)
        }
        return sum
    }

    private fun deleteRecursive(file: File): Boolean {
        if (file.isDirectory) {
            file.listFiles()?.forEach { child -> deleteRecursive(child) }
        }
        return file.delete() || !file.exists()
    }

    private fun scanMedia(context: Context, paths: List<String>) {
        if (paths.isEmpty()) return
        try {
            MediaScannerConnection.scanFile(
                context.applicationContext,
                paths.toTypedArray(),
                null,
                null
            )
        } catch (_: Exception) {
        }
    }

    private fun indexFile(context: Context): File = File(context.noBackupFilesDir, INDEX_FILE_NAME)

    private fun persistLocked(context: Context) {
        try {
            val arr = JSONArray()
            for (e in entries) {
                arr.put(JSONObject().apply {
                    put("id", e.id)
                    put("orig", e.originalPath)
                    put("trash", e.trashPath)
                    put("name", e.displayName)
                    put("isDir", e.isDirectory)
                    put("size", e.sizeBytes)
                    put("mime", e.mimeType)
                    put("ts", e.deletedAt)
                    put("vol", e.volumeRoot)
                })
            }
            val file = indexFile(context)
            val tmp = File(file.parentFile, "$INDEX_FILE_NAME.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun publishLocked() {
        _entriesLiveData.postValue(entries.toList())
    }
}
