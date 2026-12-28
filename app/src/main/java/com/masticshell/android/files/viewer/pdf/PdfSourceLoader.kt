/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Collections
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

data class LoadedPdfSource(
    val originalUri: Uri,
    val displayName: String,
    val displayPath: String?,
    val fileSize: Long,
    val cachedFile: File?,
    val pfdProvider: () -> ParcelFileDescriptor
) : Closeable {
    override fun close() {
        cachedFile?.let { file ->
            PdfSourceLoader.unmarkActiveCacheFile(file)
            PdfSourceLoader.deleteCacheFileAsync(file)
        }
    }
}

object PdfSourceLoader {
    private const val CACHE_SUBDIR = "pdf_viewer"
    private const val STALE_AGE_MS = 12L * 60L * 60L * 1000L
    private const val BUFFER_SIZE = 64 * 1024
    private const val PROGRESS_THROTTLE_MS = 100L
    private const val MIN_FREE_HEADROOM_BYTES = 32L * 1024L * 1024L

    private val activeCachePaths = Collections.synchronizedSet(HashSet<String>())
    private val cleanupExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PdfCacheCleanup").apply { isDaemon = true }
    }

    internal fun registerActiveCachePath(path: String) {
        if (path.isNotBlank()) {
            activeCachePaths.add(path)
        }
    }

    internal fun unmarkActiveCacheFile(file: File) {
        activeCachePaths.remove(file.absolutePath)
    }

    internal fun deleteCacheFileAsync(file: File) {
        cleanupExecutor.execute {
            try {
                if (file.exists()) file.delete()
            } catch (_: Throwable) {
            }
        }
    }

    fun cleanupStaleCacheFiles(context: Context) {
        val dir = File(context.cacheDir, CACHE_SUBDIR)
        if (!dir.isDirectory) return
        val cutoff = System.currentTimeMillis() - STALE_AGE_MS
        dir.listFiles()?.forEach { file ->
            if (file.isFile &&
                file.absolutePath !in activeCachePaths &&
                file.lastModified() < cutoff
            ) {
                file.delete()
            }
        }
    }

    suspend fun load(
        context: Context,
        uri: Uri,
        extraDisplayName: String?,
        extraDisplayPath: String?,
        extraFileSize: Long,
        resultSlot: AtomicReference<LoadedPdfSource?>? = null,
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit
    ): LoadedPdfSource = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        cleanupStaleCacheFiles(appCtx)

        var displayName = extraDisplayName?.takeIf { it.isNotBlank() }
        var fileSize = extraFileSize
        val resolvedPath = extraDisplayPath?.takeIf { it.isNotBlank() }
            ?: if (uri.scheme == "file") uri.path else null

        // Ultra-fast direct path BEFORE touching ContentResolver IPC: open local files directly
        // inside :pdf_viewer (zero-copy, instant even for 2 GB+ files, never wakes main process).
        if (resolvedPath != null) {
            val localFile = File(resolvedPath)
            if (localFile.isFile && localFile.canRead() && localFile.length() > 0L) {
                return@withContext LoadedPdfSource(
                    originalUri = uri,
                    displayName = displayName ?: localFile.name,
                    displayPath = resolvedPath,
                    fileSize = localFile.length(),
                    cachedFile = null,
                    pfdProvider = {
                        ParcelFileDescriptor.open(localFile, ParcelFileDescriptor.MODE_READ_ONLY)
                    }
                )
            }
        }

        if (uri.scheme == "content" && (displayName == null || fileSize < 0L)) {
            try {
                appCtx.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        if (displayName == null) {
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) displayName = cursor.getString(idx)
                        }
                        if (fileSize < 0L) {
                            val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (idx >= 0 && !cursor.isNull(idx)) {
                                fileSize = cursor.getLong(idx)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Fallback to URI last path segment.
            }
        } else if (uri.scheme == "file") {
            val file = uri.path?.let(::File)
            if (file != null) {
                if (displayName == null) displayName = file.name
                if (fileSize < 0L && file.exists()) fileSize = file.length()
            }
        }

        val resolvedName = displayName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "document.pdf"

        // Fast path: direct seekable regular file descriptor (local disk, zero copy, single stat).
        val directStatSize = probeDirectRegularFileSize(appCtx, uri)
        if (directStatSize > 0L) {
            return@withContext LoadedPdfSource(
                originalUri = uri,
                displayName = resolvedName,
                displayPath = resolvedPath,
                fileSize = if (fileSize > 0L) fileSize else directStatSize,
                cachedFile = null,
                pfdProvider = {
                    openPfd(appCtx, uri)
                }
            )
        }

        // Streaming path: SMB, SFTP, FTP, WebDAV, FUSE proxy FDs, pipes, external streams.
        val cacheDir = File(appCtx.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
        if (fileSize > 0L) {
            val usable = cacheDir.usableSpace
            if (usable > 0L && (usable <= MIN_FREE_HEADROOM_BYTES || fileSize > usable - MIN_FREE_HEADROOM_BYTES)) {
                throw IOException("Not enough free storage space to cache this PDF")
            }
        }
        val tempFile = File(cacheDir, "${UUID.randomUUID()}.pdf")
        activeCachePaths.add(tempFile.absolutePath)
        try {
            val input = appCtx.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to open PDF input stream")
            var totalCopied = 0L
            var lastProgressMs = 0L
            onProgress(0L, fileSize)
            input.use { src ->
                FileOutputStream(tempFile).use { dst ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = src.read(buffer)
                        if (read <= 0) break
                        dst.write(buffer, 0, read)
                        totalCopied += read
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastProgressMs >= PROGRESS_THROTTLE_MS) {
                            lastProgressMs = now
                            onProgress(totalCopied, fileSize)
                        }
                    }
                    dst.flush()
                }
            }
            onProgress(totalCopied, fileSize)
            if (totalCopied == 0L) {
                throw IOException("PDF file is empty")
            }
            if (!coroutineContext.isActive) {
                throw CancellationException("PDF load cancelled")
            }
            LoadedPdfSource(
                originalUri = uri,
                displayName = resolvedName,
                displayPath = resolvedPath,
                fileSize = if (fileSize > 0L) fileSize else totalCopied,
                cachedFile = tempFile,
                pfdProvider = {
                    ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
                }
            ).also { resultSlot?.set(it) }
        } catch (t: Throwable) {
            activeCachePaths.remove(tempFile.absolutePath)
            tempFile.delete()
            throw t
        }
    }

    /**
     * Defense-in-depth helper: copies a non-local transient content:// URI into private cache so
     * detaching/reintegrating remains readable even if a third-party provider denies URI re-grant.
     */
    suspend fun copyUriToPrivateCache(
        context: Context,
        uri: Uri,
        displayName: String,
        displayPath: String?,
        fileSize: Long
    ): LoadedPdfSource = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        val cacheDir = File(appCtx.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
        if (fileSize > 0L) {
            val usable = cacheDir.usableSpace
            if (usable > 0L && (usable <= MIN_FREE_HEADROOM_BYTES || fileSize > usable - MIN_FREE_HEADROOM_BYTES)) {
                throw IOException("Not enough free storage space to cache this PDF")
            }
        }
        val tempFile = File(cacheDir, "${UUID.randomUUID()}.pdf")
        activeCachePaths.add(tempFile.absolutePath)
        try {
            val input = appCtx.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to open PDF input stream")
            var totalCopied = 0L
            input.use { src ->
                FileOutputStream(tempFile).use { dst ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = src.read(buffer)
                        if (read <= 0) break
                        dst.write(buffer, 0, read)
                        totalCopied += read
                    }
                    dst.flush()
                }
            }
            if (totalCopied == 0L) throw IOException("PDF file is empty")
            if (!coroutineContext.isActive) {
                throw CancellationException("PDF cache copy cancelled")
            }
            LoadedPdfSource(
                originalUri = uri,
                displayName = displayName,
                displayPath = displayPath,
                fileSize = if (fileSize > 0L) fileSize else totalCopied,
                cachedFile = tempFile,
                pfdProvider = {
                    ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
                }
            )
        } catch (t: Throwable) {
            activeCachePaths.remove(tempFile.absolutePath)
            tempFile.delete()
            throw t
        }
    }

    private fun openPfd(context: Context, uri: Uri): ParcelFileDescriptor {
        if (uri.scheme == "file") {
            val path = uri.path ?: throw IOException("Invalid file URI")
            return ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
        }
        return context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("Unable to open PDF file descriptor")
    }

    private fun probeDirectRegularFileSize(context: Context, uri: Uri): Long {
        val ownAuthority = "${context.packageName}.file_provider"
        // Skip opening remote (SMB/SFTP/FTP/WebDAV/archive) own-FileProvider URIs twice.
        if (uri.scheme == "content" && uri.authority == ownAuthority &&
            PdfLauncherLogic.extractLocalFilePath(uri.toString(), ownAuthority) == null
        ) {
            return -1L
        }
        return try {
            openPfd(context, uri).use { pfd ->
                val fd = pfd.fileDescriptor
                val stat = Os.fstat(fd)
                if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size <= 0L) {
                    return -1L
                }
                Os.lseek(fd, 0L, OsConstants.SEEK_CUR)
                stat.st_size
            }
        } catch (e: SecurityException) {
            throw e
        } catch (_: Exception) {
            -1L
        }
    }
}
