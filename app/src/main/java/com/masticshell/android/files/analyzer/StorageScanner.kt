/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.analyzer

import android.content.Context
import android.os.StatFs
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import androidx.annotation.ColorInt
import androidx.annotation.StringRes
import com.masticshell.android.files.R
import com.masticshell.android.files.trash.TrashManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

enum class StorageCategory(
    @StringRes val labelRes: Int,
    @ColorInt val colorLight: Int,
    @ColorInt val colorDark: Int
) {
    IMAGES(R.string.storage_analyzer_cat_images, 0xFF3B82F6.toInt(), 0xFF60A5FA.toInt()),
    VIDEOS(R.string.storage_analyzer_cat_videos, 0xFFEF4444.toInt(), 0xFFF87171.toInt()),
    AUDIO(R.string.storage_analyzer_cat_audio, 0xFF8B5CF6.toInt(), 0xFFA78BFA.toInt()),
    DOCUMENTS(R.string.storage_analyzer_cat_documents, 0xFFF59E0B.toInt(), 0xFFFBBF24.toInt()),
    ARCHIVES(R.string.storage_analyzer_cat_archives, 0xFF10B981.toInt(), 0xFF34D399.toInt()),
    APKS(R.string.storage_analyzer_cat_apks, 0xFF14B8A6.toInt(), 0xFF2DD4BF.toInt()),
    OTHER(R.string.storage_analyzer_cat_other, 0xFF64748B.toInt(), 0xFF94A3B8.toInt());

    fun color(isDark: Boolean): Int = if (isDark) colorDark else colorLight
}

data class ScannedFile(
    val file: File,
    val name: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val category: StorageCategory,
    val extension: String
)

data class StorageScanResult(
    val volumePath: String,
    val totalBytes: Long,
    val freeBytes: Long,
    val usedBytes: Long,
    val categoryBytes: Map<StorageCategory, Long>,
    val largestFiles: List<ScannedFile>,
    val largestByCategory: Map<StorageCategory, List<ScannedFile>>,
    val isPartial: Boolean = false
)

/**
 * Hybrid fast storage scanner:
 * - Pass 1: instant MediaStore.Files indexed aggregation (~30-150 ms) delivered via onPartial.
 * - Pass 2: bounded parallel directory walk (4 workers on Dispatchers.IO) using single-syscall
 *   Os.lstat symlink detection (no slow canonicalPath calls) to capture unindexed / .nomedia files.
 */
object StorageScanner {
    const val TOP_FILES_LIMIT = 50
    private const val MAX_DEPTH = 20
    private const val WORKER_COUNT = 4

    private val imageExt = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "svg", "dng", "raw",
        "tif", "tiff", "ico"
    )
    private val videoExt = setOf(
        "mp4", "mkv", "avi", "mov", "webm", "flv", "wmv", "m4v", "3gp", "ts", "mts", "m2ts"
    )
    private val audioExt = setOf(
        "mp3", "flac", "wav", "ogg", "opus", "m4a", "aac", "wma", "mid", "midi", "amr", "aiff"
    )
    private val docExt = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "txt", "md",
        "csv", "rtf", "epub", "mobi", "html", "htm", "xml", "json", "yaml", "yml", "log"
    )
    private val archiveExt = setOf(
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst", "lzma", "cab", "iso", "tgz"
    )
    private val apkExt = setOf("apk", "apks", "apkm", "xapk", "obb")

    fun categorize(extension: String): StorageCategory = when (extension.lowercase(Locale.ROOT)) {
        in imageExt -> StorageCategory.IMAGES
        in videoExt -> StorageCategory.VIDEOS
        in audioExt -> StorageCategory.AUDIO
        in docExt -> StorageCategory.DOCUMENTS
        in archiveExt -> StorageCategory.ARCHIVES
        in apkExt -> StorageCategory.APKS
        else -> StorageCategory.OTHER
    }

    suspend fun scanHybrid(
        context: Context,
        volumePath: String,
        onPartial: suspend (StorageScanResult) -> Unit
    ): StorageScanResult = withContext(Dispatchers.IO) {
        val (totalBytes, freeBytes, usedBytes) = readStatFs(volumePath)

        // Pass 1: Fast MediaStore aggregation so the user sees the chart right away.
        val quick = queryMediaStorePass(context, volumePath, totalBytes, freeBytes, usedBytes)
        if (quick != null) {
            withContext(Dispatchers.Main) {
                onPartial(quick)
            }
        }

        coroutineContext.ensureActive()

        // Pass 2: Exact parallel filesystem scan (no canonicalPath overhead).
        scanParallelWalk(volumePath, totalBytes, freeBytes, usedBytes)
    }

    private fun readStatFs(volumePath: String): Triple<Long, Long, Long> {
        val stat = try {
            StatFs(volumePath)
        } catch (_: Exception) {
            null
        }
        val total = stat?.totalBytes ?: 0L
        val free = stat?.availableBytes ?: 0L
        val used = (total - free).coerceAtLeast(0L)
        return Triple(total, free, used)
    }

    private fun queryMediaStorePass(
        context: Context,
        volumePath: String,
        totalBytes: Long,
        freeBytes: Long,
        usedBytes: Long
    ): StorageScanResult? {
        val cleanRoot = volumePath.trimEnd('/')
        if (!cleanRoot.startsWith("/storage/")) return null
        val prefix = "$cleanRoot/"
        val acc = LocalAccumulator()
        var matchedAny = false

        try {
            val uri = MediaStore.Files.getContentUri("external")
            @Suppress("DEPRECATION")
            val dataCol = MediaStore.Files.FileColumns.DATA
            val sizeCol = MediaStore.Files.FileColumns.SIZE
            val modCol = MediaStore.Files.FileColumns.DATE_MODIFIED
            val selection = "$sizeCol > 0 AND $dataCol LIKE ?"
            val args = arrayOf("$prefix%")
            context.contentResolver.query(
                uri,
                arrayOf(dataCol, sizeCol, modCol),
                selection,
                args,
                null
            )?.use { cursor ->
                val iData = cursor.getColumnIndex(dataCol)
                val iSize = cursor.getColumnIndex(sizeCol)
                val iMod = cursor.getColumnIndex(modCol)
                while (cursor.moveToNext()) {
                    val path = if (iData >= 0) cursor.getString(iData) else null
                    if (path.isNullOrEmpty() || !path.startsWith(prefix)) continue
                    if (TrashManager.isInsideTrash(path)) continue
                    val size = if (iSize >= 0) cursor.getLong(iSize) else 0L
                    if (size <= 0L) continue
                    val slash = path.lastIndexOf('/')
                    val name = if (slash >= 0) path.substring(slash + 1) else path
                    val modMs = (if (iMod >= 0) cursor.getLong(iMod) else 0L) * 1000L
                    acc.recordPath(path, name, size, modMs)
                    matchedAny = true
                }
            }
        } catch (_: Exception) {
            return null
        }

        if (!matchedAny) return null
        return buildResult(volumePath, totalBytes, freeBytes, usedBytes, acc, isPartial = true)
    }

    private suspend fun scanParallelWalk(
        volumePath: String,
        totalBytes: Long,
        freeBytes: Long,
        usedBytes: Long
    ): StorageScanResult = coroutineScope {
        val root = File(volumePath)
        val merged = LocalAccumulator()
        if (!root.isDirectory) {
            return@coroutineScope buildResult(volumePath, totalBytes, freeBytes, usedBytes, merged, false)
        }

        val workQueue = ConcurrentLinkedQueue<Pair<File, Int>>()
        val topChildren = root.listFiles()
        if (topChildren != null) {
            for (child in topChildren) {
                val name = child.name
                if (name == TrashManager.TRASH_DIR_NAME) continue
                if (child.isDirectory) {
                    if (!isSymlinkFast(child.absolutePath)) {
                        // Fan out second-level folders too so one huge folder (e.g. DCIM/Download)
                        // doesn't bottleneck a single worker.
                        val sub = child.listFiles()
                        if (sub != null) {
                            for (s in sub) {
                                val sn = s.name
                                if (sn == TrashManager.TRASH_DIR_NAME) continue
                                if (s.isDirectory) {
                                    if (!isSymlinkFast(s.absolutePath)) {
                                        workQueue.add(s to 2)
                                    }
                                } else if (s.isFile) {
                                    val sz = s.length()
                                    if (sz > 0L) merged.recordFile(s, sn, sz, s.lastModified())
                                }
                            }
                        }
                    }
                } else if (child.isFile) {
                    val sz = child.length()
                    if (sz > 0L) merged.recordFile(child, name, sz, child.lastModified())
                }
            }
        }

        val workerCount = WORKER_COUNT.coerceAtMost(workQueue.size.coerceAtLeast(1))
        val deferred = (0 until workerCount).map {
            async(Dispatchers.IO) {
                val local = LocalAccumulator()
                val stack = ArrayDeque<Pair<File, Int>>(64)
                var tick = 0
                while (true) {
                    val seed = workQueue.poll() ?: break
                    stack.addLast(seed)
                    while (stack.isNotEmpty()) {
                        if (++tick and 63 == 0) {
                            coroutineContext.ensureActive()
                        }
                        val (dir, depth) = stack.removeLast()
                        val children = dir.listFiles() ?: continue
                        for (c in children) {
                            val name = c.name
                            if (name == TrashManager.TRASH_DIR_NAME) continue
                            if (c.isDirectory) {
                                if (depth < MAX_DEPTH && !isSymlinkFast(c.absolutePath)) {
                                    stack.addLast(c to (depth + 1))
                                }
                            } else if (c.isFile) {
                                val size = c.length()
                                if (size > 0L) {
                                    local.recordFile(c, name, size, c.lastModified())
                                }
                            }
                        }
                    }
                }
                local
            }
        }

        for (partial in deferred.awaitAll()) {
            merged.mergeFrom(partial)
        }
        buildResult(volumePath, totalBytes, freeBytes, usedBytes, merged, isPartial = false)
    }

    private fun buildResult(
        volumePath: String,
        totalBytes: Long,
        freeBytes: Long,
        usedBytes: Long,
        acc: LocalAccumulator,
        isPartial: Boolean
    ): StorageScanResult {
        val scannedSum = acc.totals.sum()
        if (usedBytes > scannedSum) {
            acc.totals[StorageCategory.OTHER.ordinal] += (usedBytes - scannedSum)
        }
        val map = LinkedHashMap<StorageCategory, Long>()
        val byCat = LinkedHashMap<StorageCategory, List<ScannedFile>>()
        for (cat in StorageCategory.entries) {
            map[cat] = acc.totals[cat.ordinal]
            byCat[cat] = acc.catHeaps[cat.ordinal].sortedByDescending { it.sizeBytes }
        }
        return StorageScanResult(
            volumePath = volumePath,
            totalBytes = totalBytes.coerceAtLeast(scannedSum),
            freeBytes = freeBytes,
            usedBytes = usedBytes.coerceAtLeast(scannedSum),
            categoryBytes = map,
            largestFiles = acc.topHeap.sortedByDescending { it.sizeBytes },
            largestByCategory = byCat,
            isPartial = isPartial
        )
    }

    private fun isSymlinkFast(absPath: String): Boolean = try {
        OsConstants.S_ISLNK(Os.lstat(absPath).st_mode)
    } catch (_: Exception) {
        false
    }

    private fun extractExt(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot in 1 until name.lastIndex) name.substring(dot + 1) else ""
    }

    private class LocalAccumulator {
        val totals = LongArray(StorageCategory.entries.size)
        val topHeap = PriorityQueue<ScannedFile>(TOP_FILES_LIMIT + 1, compareBy { it.sizeBytes })
        val catHeaps = Array(StorageCategory.entries.size) {
            PriorityQueue<ScannedFile>(TOP_FILES_LIMIT + 1, compareBy { it.sizeBytes })
        }

        fun recordFile(file: File, name: String, size: Long, lastModified: Long) {
            val ext = extractExt(name)
            val cat = categorize(ext)
            val ord = cat.ordinal
            totals[ord] += size
            val needsTop = topHeap.size < TOP_FILES_LIMIT || size > topHeap.peek()!!.sizeBytes
            val ch = catHeaps[ord]
            val needsCat = ch.size < TOP_FILES_LIMIT || size > ch.peek()!!.sizeBytes
            if (needsTop || needsCat) {
                val sf = ScannedFile(file, name, size, lastModified, cat, ext)
                if (needsTop) {
                    if (topHeap.size >= TOP_FILES_LIMIT) topHeap.poll()
                    topHeap.add(sf)
                }
                if (needsCat) {
                    if (ch.size >= TOP_FILES_LIMIT) ch.poll()
                    ch.add(sf)
                }
            }
        }

        fun recordPath(absPath: String, name: String, size: Long, lastModified: Long) {
            val ext = extractExt(name)
            val cat = categorize(ext)
            val ord = cat.ordinal
            totals[ord] += size
            val needsTop = topHeap.size < TOP_FILES_LIMIT || size > topHeap.peek()!!.sizeBytes
            val ch = catHeaps[ord]
            val needsCat = ch.size < TOP_FILES_LIMIT || size > ch.peek()!!.sizeBytes
            if (needsTop || needsCat) {
                val file = File(absPath)
                if (!file.isFile) return
                val sf = ScannedFile(file, name, size, lastModified, cat, ext)
                if (needsTop) {
                    if (topHeap.size >= TOP_FILES_LIMIT) topHeap.poll()
                    topHeap.add(sf)
                }
                if (needsCat) {
                    if (ch.size >= TOP_FILES_LIMIT) ch.poll()
                    ch.add(sf)
                }
            }
        }

        fun mergeFrom(other: LocalAccumulator) {
            for (i in totals.indices) {
                totals[i] += other.totals[i]
                val dst = catHeaps[i]
                for (sf in other.catHeaps[i]) {
                    if (dst.size < TOP_FILES_LIMIT) {
                        dst.add(sf)
                    } else if (sf.sizeBytes > dst.peek()!!.sizeBytes) {
                        dst.poll()
                        dst.add(sf)
                    }
                }
            }
            for (sf in other.topHeap) {
                if (topHeap.size < TOP_FILES_LIMIT) {
                    topHeap.add(sf)
                } else if (sf.sizeBytes > topHeap.peek()!!.sizeBytes) {
                    topHeap.poll()
                    topHeap.add(sf)
                }
            }
        }
    }
}
