/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.home

import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.file.loadFileItem
import com.masticshell.android.files.trash.TrashManager
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Loads the 50 most recently modified non-hidden local files (all types, no date cutoff),
 * strictly excluding Trash, hidden files/folders, `.nomedia`, and `Android/{data,obb}`.
 */
object RecentFilesLoader {
    const val MAX_RECENTS = 50
    const val CAROUSEL_LIMIT = 15

    suspend fun load(context: Context, limit: Int = MAX_RECENTS): List<FileItem> =
        withContext(Dispatchers.IO) {
            val candidates = LinkedHashMap<String, Pair<File, Long>>()
            val noMediaCache = HashMap<String, Boolean>()

            // 1. Fast indexed query via MediaStore
            try {
                val uri = MediaStore.Files.getContentUri("external")
                @Suppress("DEPRECATION")
                val dataCol = MediaStore.Files.FileColumns.DATA
                val modCol = MediaStore.Files.FileColumns.DATE_MODIFIED
                val sizeCol = MediaStore.Files.FileColumns.SIZE
                val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    arrayOf(dataCol, modCol, sizeCol, MediaStore.Files.FileColumns.IS_PENDING)
                } else {
                    arrayOf(dataCol, modCol, sizeCol)
                }
                val selection = "$sizeCol > 0"
                val sortOrder = "$modCol DESC"
                context.contentResolver.query(uri, projection, selection, null, sortOrder)?.use { cursor ->
                    val iData = cursor.getColumnIndex(dataCol)
                    val iMod = cursor.getColumnIndex(modCol)
                    val iPending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        cursor.getColumnIndex(MediaStore.Files.FileColumns.IS_PENDING)
                    } else -1

                    var scanned = 0
                    while (cursor.moveToNext() && candidates.size < limit * 2 && scanned < 600) {
                        scanned++
                        if (iPending >= 0 && cursor.getInt(iPending) != 0) continue
                        val rawPath = if (iData >= 0) cursor.getString(iData) else null
                        if (rawPath.isNullOrBlank() || isExcludedPath(rawPath)) continue
                        val f = File(rawPath)
                        if (!f.isFile || f.length() <= 0L) continue
                        val parent = f.parentFile
                        if (parent != null && isInsideNoMediaDir(parent, noMediaCache)) continue
                        val modMs = f.lastModified().takeIf { it > 0L }
                            ?: ((if (iMod >= 0) cursor.getLong(iMod) else 0L) * 1000L)
                        candidates[f.absolutePath] = f to modMs
                    }
                }
            } catch (_: Exception) {
                // Fallback to direct folder scan below.
            }

            // 2. Quick shallow scan of common user directories so freshly saved files not yet
            //    indexed by MediaStore (e.g. PDFs, downloads, documents) still show immediately.
            @Suppress("DEPRECATION")
            val primary = Environment.getExternalStorageDirectory()
            val quickDirs = listOf(
                File(primary, Environment.DIRECTORY_DOWNLOADS),
                File(primary, Environment.DIRECTORY_DOCUMENTS),
                File(primary, Environment.DIRECTORY_DCIM),
                File(primary, Environment.DIRECTORY_PICTURES),
                File(primary, Environment.DIRECTORY_MOVIES),
                File(primary, Environment.DIRECTORY_MUSIC)
            )
            for (dir in quickDirs) {
                if (dir.isDirectory) {
                    collectShallow(dir, depth = 0, maxDepth = 2, out = candidates, noMediaCache = noMediaCache)
                }
            }

            val topFiles = candidates.values
                .sortedByDescending { it.second }
                .take(limit)

            val items = ArrayList<FileItem>(topFiles.size)
            for ((file, _) in topFiles) {
                try {
                    items += Paths.get(file.absolutePath).loadFileItem()
                } catch (_: Exception) {
                }
            }
            items
        }

    private fun collectShallow(
        dir: File,
        depth: Int,
        maxDepth: Int,
        out: MutableMap<String, Pair<File, Long>>,
        noMediaCache: MutableMap<String, Boolean>
    ) {
        if (depth > maxDepth) return
        if (isInsideNoMediaDir(dir, noMediaCache)) return
        val children = dir.listFiles() ?: return
        for (c in children) {
            val name = c.name
            if (name.startsWith(".") || name == TrashManager.TRASH_DIR_NAME) continue
            if (c.isDirectory) {
                if (depth < maxDepth && !isExcludedPath(c.absolutePath)) {
                    collectShallow(c, depth + 1, maxDepth, out, noMediaCache)
                }
            } else if (c.isFile && c.length() > 0L) {
                val path = c.absolutePath
                if (!isExcludedPath(path) && path !in out) {
                    out[path] = c to c.lastModified()
                }
            }
        }
    }

    private fun isInsideNoMediaDir(dir: File, cache: MutableMap<String, Boolean>): Boolean {
        var cur: File? = dir
        var steps = 0
        val visited = mutableListOf<String>()
        while (cur != null && steps < 8) {
            val path = cur.absolutePath
            if (path == "/" || path == "/storage" || path == "/storage/emulated" ||
                path == "/storage/emulated/0"
            ) {
                break
            }
            cache[path]?.let { cached ->
                for (v in visited) cache[v] = cached
                return cached
            }
            visited += path
            if (File(cur, ".nomedia").exists()) {
                for (v in visited) cache[v] = true
                return true
            }
            cur = cur.parentFile
            steps++
        }
        for (v in visited) cache[v] = false
        return false
    }

    private fun isExcludedPath(path: String): Boolean {
        if (TrashManager.isInsideTrash(path)) return true
        if (path.contains("/Android/data/") || path.contains("/Android/obb/") ||
            path.contains("/Android/media/") && path.contains("/.Statuses/")
        ) {
            return true
        }
        val segments = path.split('/')
        for (seg in segments) {
            if (seg.startsWith(".") && seg.length > 1) return true
        }
        return false
    }
}
