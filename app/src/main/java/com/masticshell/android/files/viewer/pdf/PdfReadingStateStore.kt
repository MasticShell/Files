/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors

data class PdfReadingState(
    val lastPageIndex: Int = 0,
    val displayMode: PdfDisplayMode = PdfDisplayMode.VERTICAL_CONTINUOUS,
    val coverPage: Boolean = false,
    val lastOpenedAt: Long = 0L,
    val displayName: String? = null,
    val displayPath: String? = null,
    val uriString: String? = null,
    val fileSize: Long = -1L
)

/**
 * Disk-backed LRU (200 documents) reading state store safe across :pdf_viewer and main process.
 * Serializes all reads and writes on a single FIFO queue inside :pdf_viewer and coordinates with
 * Settings clear-history in the main process via a cross-process FileLock.
 */
object PdfReadingStateStore {
    private const val MAX_ENTRIES = 200

    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PdfStateStore").apply { isDaemon = false }
    }

    fun computeKey(uri: Uri, displayPath: String?, fileSize: Long): String {
        val raw = "${displayPath ?: uri.normalizeScheme().toString()}|$fileSize"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    fun load(context: Context, key: String): PdfReadingState {
        val appCtx = context.applicationContext
        return runSerialized {
            PdfViewerContract.withStateFileLock(appCtx) {
                val root = readRoot(appCtx)
                val entry = root.optJSONObject(key) ?: return@withStateFileLock PdfReadingState()
                parseEntry(entry)
            }
        }
    }

    fun loadAllByKey(context: Context): Map<String, PdfReadingState> {
        val appCtx = context.applicationContext
        return runSerialized {
            PdfViewerContract.withStateFileLock(appCtx) {
                val root = readRoot(appCtx)
                val out = LinkedHashMap<String, PdfReadingState>(root.length())
                val iter = root.keys()
                while (iter.hasNext()) {
                    val k = iter.next()
                    val entry = root.optJSONObject(k) ?: continue
                    out[k] = parseEntry(entry)
                }
                out
            }
        }
    }

    fun saveAsync(
        context: Context,
        key: String,
        state: PdfReadingState,
        supersedeKey: String? = null
    ) {
        val appCtx = context.applicationContext
        ioExecutor.execute {
            saveInternal(appCtx, key, state, supersedeKey)
        }
    }

    fun save(
        context: Context,
        key: String,
        state: PdfReadingState,
        supersedeKey: String? = null
    ) {
        val appCtx = context.applicationContext
        runSerialized {
            saveInternal(appCtx, key, state, supersedeKey)
        }
    }

    private fun saveInternal(
        appCtx: Context,
        key: String,
        state: PdfReadingState,
        supersedeKey: String?
    ) {
        PdfViewerContract.withStateFileLock(appCtx) {
            val root = readRoot(appCtx)
            val prev = root.optJSONObject(key)
            val obj = JSONObject().apply {
                put("page", state.lastPageIndex.coerceAtLeast(0))
                put("mode", state.displayMode.id)
                put("cover", state.coverPage)
                put("ts", System.currentTimeMillis())
                val name = state.displayName ?: prev?.optString("name", "")?.takeIf { it.isNotEmpty() }
                val path = state.displayPath ?: prev?.optString("path", "")?.takeIf { it.isNotEmpty() }
                val uri = state.uriString ?: prev?.optString("uri", "")?.takeIf { it.isNotEmpty() }
                val size = if (state.fileSize >= 0L) state.fileSize else prev?.optLong("size", -1L) ?: -1L
                if (name != null) put("name", name)
                if (path != null) put("path", path)
                if (uri != null) put("uri", uri)
                if (size >= 0L) put("size", size)
            }
            root.put(key, obj)
            if (supersedeKey != null && supersedeKey != key) {
                root.remove(supersedeKey)
            }
            trimLru(appCtx, root)
            writeRoot(appCtx, root)
        }
    }

    private fun <T> runSerialized(task: () -> T): T =
        ioExecutor.submit(Callable { task() }).get()

    private fun parseEntry(entry: JSONObject): PdfReadingState = PdfReadingState(
        lastPageIndex = entry.optInt("page", 0).coerceAtLeast(0),
        displayMode = PdfDisplayMode.fromId(entry.optString("mode", "")),
        coverPage = entry.optBoolean("cover", false),
        lastOpenedAt = entry.optLong("ts", 0L),
        displayName = entry.optString("name", "").takeIf { it.isNotEmpty() },
        displayPath = entry.optString("path", "").takeIf { it.isNotEmpty() },
        uriString = entry.optString("uri", "").takeIf { it.isNotEmpty() },
        fileSize = entry.optLong("size", -1L)
    )

    /**
     * Two-tier LRU eviction when exceeding [MAX_ENTRIES]: evicts stale/unpersisted external
     * content:// entries and missing local files before evicting active local/persisted PDFs.
     */
    private fun trimLru(context: Context, root: JSONObject) {
        if (root.length() <= MAX_ENTRIES) return
        val ownAuthority = "${context.packageName}.file_provider"
        val persistedReadUris = runCatching {
            context.contentResolver.persistedUriPermissions
                .filter { it.isReadPermission }
                .mapTo(HashSet()) { it.uri.toString() }
        }.getOrDefault(emptySet())
        val hasAllFiles = Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            Environment.isExternalStorageManager()

        data class ScoredKey(val key: String, val tier: Int, val ts: Long)

        val entries = ArrayList<ScoredKey>(root.length())
        val iter = root.keys()
        while (iter.hasNext()) {
            val k = iter.next()
            val obj = root.optJSONObject(k)
            val ts = obj?.optLong("ts", 0L) ?: 0L
            val path = obj?.optString("path", "")?.takeIf { it.isNotEmpty() }
            val uri = obj?.optString("uri", "")?.takeIf { it.isNotEmpty() }
            val tier = when {
                PdfLauncherLogic.isLocalPosixPath(path) -> {
                    if (!hasAllFiles || File(path!!).isFile) 1 else 0
                }
                uri != null && uri.startsWith("content://$ownAuthority/", ignoreCase = true) -> {
                    val unwrapped = PdfLauncherLogic.extractLocalFilePath(uri, ownAuthority)
                    if (unwrapped != null && hasAllFiles && !File(unwrapped).isFile) 0 else 1
                }
                uri != null && isPersistedSafUri(uri, persistedReadUris) -> 1
                else -> 0
            }
            entries += ScoredKey(k, tier, ts)
        }
        entries.sortWith(compareBy<ScoredKey>({ it.tier }, { it.ts }))
        val toRemove = entries.size - MAX_ENTRIES
        for (i in 0 until toRemove) {
            root.remove(entries[i].key)
        }
    }

    private fun isPersistedSafUri(uriString: String, persistedReadUris: Set<String>): Boolean {
        val treeUriStr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                val parsed = Uri.parse(uriString)
                if (DocumentsContract.isTreeUri(parsed)) {
                    DocumentsContract.buildTreeDocumentUri(
                        parsed.authority,
                        DocumentsContract.getTreeDocumentId(parsed)
                    ).toString()
                } else {
                    null
                }
            }.getOrNull()
        } else {
            null
        }
        return PdfLauncherLogic.isPersistedReadUri(uriString, persistedReadUris, treeUriStr)
    }

    private fun readRoot(context: Context): JSONObject {
        val file = PdfViewerContract.stateFile(context)
        if (!file.exists()) return JSONObject()
        return try {
            JSONObject(file.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun writeRoot(context: Context, root: JSONObject) {
        val file = PdfViewerContract.stateFile(context)
        val tmp = File(file.parentFile, "${file.name}.${android.os.Process.myPid()}.tmp")
        try {
            file.parentFile?.mkdirs()
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (tmp.renameTo(file)) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    Files.move(
                        tmp.toPath(),
                        file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                    return
                } catch (_: Exception) {
                }
            }
            // Never overwrite the live file non-atomically; discard temp on rename failure.
            tmp.delete()
        } catch (_: Exception) {
            try { tmp.delete() } catch (_: Exception) {}
        }
    }
}
