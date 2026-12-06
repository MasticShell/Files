/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.os.AsyncTask
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import com.masticshell.android.files.app.application
import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.file.loadFileItem
import com.masticshell.android.files.provider.archive.isArchivePath
import com.masticshell.android.files.provider.common.search
import com.masticshell.android.files.provider.linux.isLinuxPath
import com.masticshell.android.files.trash.TrashManager
import com.masticshell.android.files.util.CloseableLiveData
import com.masticshell.android.files.util.Failure
import com.masticshell.android.files.util.Loading
import com.masticshell.android.files.util.Stateful
import com.masticshell.android.files.util.Success
import com.masticshell.android.files.util.valueCompat
import java8.nio.file.Path
import java8.nio.file.Paths
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

/**
 * Hybrid fast search:
 * - On local Linux storage: Pass 1 queries Android's indexed MediaStore immediately (tens of ms),
 *   followed by Pass 2 shallow/deep directory walk catching unindexed, hidden, or .nomedia files.
 * - On remote filesystems (SMB/FTP/SFTP/WebDAV) and archives: delegates to provider search.
 */
class SearchFileListLiveData(
    private val path: Path,
    private val query: String
) : CloseableLiveData<Stateful<List<FileItem>>>() {
    private var future: Future<Unit>? = null

    init {
        loadValue()
    }

    fun loadValue() {
        future?.cancel(true)
        value = Loading(emptyList())
        future = (AsyncTask.THREAD_POOL_EXECUTOR as ExecutorService).submit<Unit> {
            val fileList = mutableListOf<FileItem>()
            try {
                if (path.isLinuxPath && !path.isArchivePath) {
                    runHybridLocalSearch(fileList)
                } else {
                    path.search(query, INTERVAL_MILLIS) { paths: List<Path> ->
                        for (p in paths) {
                            if (Thread.currentThread().isInterrupted) return@search
                            val fileItem = try {
                                p.loadFileItem()
                            } catch (e: IOException) {
                                continue
                            }
                            fileList.add(fileItem)
                        }
                        postValue(Loading(sortedNewestFirst(fileList)))
                    }
                }
                if (!Thread.currentThread().isInterrupted) {
                    postValue(Success(sortedNewestFirst(fileList)))
                }
            } catch (_: InterruptedException) {
                // Cancelled cleanly.
            } catch (e: Exception) {
                if (!Thread.currentThread().isInterrupted) {
                    postValue(Failure(valueCompat.value, e))
                }
            }
        }
    }

    private fun runHybridLocalSearch(fileList: MutableList<FileItem>) {
        val needle = query.trim()
        if (needle.isEmpty()) return
        val rootPath = path.toString().trimEnd('/').ifEmpty { "/" }
        val rootPrefix = if (rootPath == "/") "/" else "$rootPath/"
        val insideTrash = TrashManager.isInsideTrash(rootPath)
        val seen = HashSet<String>(128)

        // Pass 1: Instant indexed query via MediaStore.Files for external storage paths.
        if (rootPath.startsWith("/storage/")) {
            try {
                val uri = MediaStore.Files.getContentUri("external")
                @Suppress("DEPRECATION")
                val dataCol = MediaStore.Files.FileColumns.DATA
                val escapedQuery = escapeSqlLike(needle)
                val escapedRoot = escapeSqlLike(rootPrefix)
                val selection = "$dataCol LIKE ? ESCAPE '\\' AND " +
                    "(${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? ESCAPE '\\' OR $dataCol LIKE ? ESCAPE '\\')"
                val selectionArgs = arrayOf("$escapedRoot%", "%$escapedQuery%", "%/$escapedQuery%")
                application.contentResolver.query(
                    uri,
                    arrayOf(dataCol),
                    selection,
                    selectionArgs,
                    "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val iData = cursor.getColumnIndex(dataCol)
                    var lastPostMs = System.currentTimeMillis()
                    while (cursor.moveToNext() && !Thread.currentThread().isInterrupted) {
                        val raw = if (iData >= 0) cursor.getString(iData) else null
                        if (raw.isNullOrEmpty()) continue
                        if (!raw.startsWith(rootPrefix)) continue
                        if (!insideTrash && TrashManager.isInsideTrash(raw)) continue
                        val file = File(raw)
                        if (!file.name.contains(needle, ignoreCase = true)) continue
                        if (!file.exists()) continue
                        if (!seen.add(raw)) continue
                        val item = try {
                            Paths.get(raw).loadFileItem()
                        } catch (_: Exception) {
                            continue
                        }
                        fileList.add(item)
                        val now = System.currentTimeMillis()
                        if (fileList.size == 12 || now - lastPostMs >= FAST_POST_INTERVAL_MS) {
                            postValue(Loading(sortedNewestFirst(fileList)))
                            lastPostMs = now
                        }
                        if (fileList.size >= MAX_RESULTS) break
                    }
                }
                if (fileList.isNotEmpty() && !Thread.currentThread().isInterrupted) {
                    postValue(Loading(sortedNewestFirst(fileList)))
                }
            } catch (_: Exception) {
                // Fall through cleanly to direct walk.
            }
        }

        if (Thread.currentThread().isInterrupted || fileList.size >= MAX_RESULTS) return

        // Pass 2: Fast BFS directory walk catching unindexed, brand-new, hidden, and .nomedia files.
        val rootDir = File(rootPath)
        if (!rootDir.isDirectory) return
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.addLast(rootDir to 0)
        var lastPostMs = System.currentTimeMillis()
        var dirty = false

        while (queue.isNotEmpty() && !Thread.currentThread().isInterrupted && fileList.size < MAX_RESULTS) {
            val (dir, depth) = queue.removeFirst()
            if (depth > MAX_WALK_DEPTH) continue
            val children = dir.listFiles() ?: continue
            for (child in children) {
                if (Thread.currentThread().isInterrupted) return
                val name = child.name
                if (!insideTrash && name == TrashManager.TRASH_DIR_NAME) continue
                val abs = child.absolutePath
                if (name.contains(needle, ignoreCase = true) && seen.add(abs)) {
                    try {
                        fileList.add(Paths.get(abs).loadFileItem())
                        dirty = true
                        if (fileList.size >= MAX_RESULTS) break
                    } catch (_: Exception) {
                    }
                }
                if (depth < MAX_WALK_DEPTH && child.isDirectory && !isSymlinkFast(abs)) {
                    // Skip unbrowsable /proc, /sys, /dev virtual pseudo-filesystems when searching from /
                    if (rootPath == "/" && depth == 0 &&
                        (name == "proc" || name == "sys" || name == "dev" || name == "acct")
                    ) {
                        continue
                    }
                    queue.addLast(child to (depth + 1))
                }
            }
            val now = System.currentTimeMillis()
            if (dirty && now - lastPostMs >= INTERVAL_MILLIS) {
                postValue(Loading(sortedNewestFirst(fileList)))
                lastPostMs = now
                dirty = false
            }
        }
    }

    override fun close() {
        future?.cancel(true)
    }

    companion object {
        private const val FAST_POST_INTERVAL_MS = 140L
        private const val INTERVAL_MILLIS = 300L
        private const val MAX_WALK_DEPTH = 18
        private const val MAX_RESULTS = 2000

        private fun sortedNewestFirst(items: List<FileItem>): List<FileItem> =
            items.sortedByDescending { it.attributes.lastModifiedTime().toMillis() }

        private fun escapeSqlLike(input: String): String =
            input.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

        private fun isSymlinkFast(absPath: String): Boolean = try {
            OsConstants.S_ISLNK(Os.lstat(absPath).st_mode)
        } catch (_: Exception) {
            false
        }
    }
}
