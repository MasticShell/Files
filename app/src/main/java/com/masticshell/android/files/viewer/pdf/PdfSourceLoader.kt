/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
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
        cachedFile?.delete()
    }
}

object PdfSourceLoader {
    private const val CACHE_SUBDIR = "pdf_viewer"
    private const val STALE_AGE_MS = 12L * 60L * 60L * 1000L
    private const val BUFFER_SIZE = 64 * 1024

    fun cleanupStaleCacheFiles(context: Context) {
        val dir = File(context.cacheDir, CACHE_SUBDIR)
        if (!dir.isDirectory) return
        val cutoff = System.currentTimeMillis() - STALE_AGE_MS
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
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
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit
    ): LoadedPdfSource = withContext(Dispatchers.IO) {
        cleanupStaleCacheFiles(context)

        var displayName = extraDisplayName?.takeIf { it.isNotBlank() }
        var fileSize = extraFileSize

        if (uri.scheme == "content" && (displayName == null || fileSize < 0L)) {
            try {
                context.contentResolver.query(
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
        val resolvedPath = extraDisplayPath?.takeIf { it.isNotBlank() }
            ?: if (uri.scheme == "file") uri.path else null

        // Ultra-fast direct path: when we have a readable local file path, open it directly
        // inside :pdf_viewer without waking the main process or triggering ContentProvider IPC.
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

        // Fast path: direct seekable regular file descriptor (local disk, zero copy).
        if (canOpenDirectlyAsRegularFile(context, uri)) {
            val directSize = if (fileSize >= 0L) fileSize else tryStatSize(context, uri)
            return@withContext LoadedPdfSource(
                originalUri = uri,
                displayName = resolvedName,
                displayPath = resolvedPath,
                fileSize = directSize,
                cachedFile = null,
                pfdProvider = {
                    openPfd(context, uri)
                }
            )
        }

        // Streaming path: SMB, SFTP, FTP, WebDAV, FUSE proxy FDs, pipes, external streams.
        val cacheDir = File(context.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
        val tempFile = File(cacheDir, "${UUID.randomUUID()}.pdf")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to open PDF input stream")
            var totalCopied = 0L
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
                        onProgress(totalCopied, fileSize)
                    }
                    dst.flush()
                }
            }
            if (totalCopied == 0L) {
                throw IOException("PDF file is empty")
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
            )
        } catch (t: Throwable) {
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

    private fun tryStatSize(context: Context, uri: Uri): Long =
        try {
            openPfd(context, uri).use { it.statSize }
        } catch (_: Exception) {
            -1L
        }

    private fun canOpenDirectlyAsRegularFile(context: Context, uri: Uri): Boolean {
        return try {
            openPfd(context, uri).use { pfd ->
                val fd = pfd.fileDescriptor
                val stat = Os.fstat(fd)
                if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size <= 0L) {
                    return false
                }
                // Detect FUSE proxy descriptors used for remote SMB/SFTP/WebDAV by FileProvider:
                // check that seeking succeeds cleanly AND readlink isn't a socket/pipe/proxy.
                Os.lseek(fd, 0L, OsConstants.SEEK_CUR)
                if (uri.scheme == "content" && uri.authority?.endsWith(".file_provider") == true) {
                    // FileProvider encodes toUri() with Uri.encode() inside Uri.Builder.path(),
                    // which double-encodes '%' in uri.toString(). Decode uri.path cleanly.
                    val rawPath = uri.path.orEmpty()
                    val decodedOnce = Uri.decode(rawPath).trimStart('/')
                    val decodedTwice = Uri.decode(decodedOnce).trimStart('/')
                    if (!decodedOnce.startsWith("file://", ignoreCase = true) &&
                        !decodedTwice.startsWith("file://", ignoreCase = true)
                    ) {
                        return false
                    }
                }
                true
            }
        } catch (_: Exception) {
            false
        }
    }
}
