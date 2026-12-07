/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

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
 * Reads directly from JSON on disk so clearing history from Settings takes effect immediately.
 */
object PdfReadingStateStore {
    private const val MAX_ENTRIES = 200
    private val lock = Any()

    fun computeKey(uri: Uri, displayPath: String?, fileSize: Long): String {
        val raw = "${displayPath ?: uri.normalizeScheme().toString()}|$fileSize"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    fun load(context: Context, key: String): PdfReadingState = synchronized(lock) {
        val root = readRoot(context)
        val entry = root.optJSONObject(key) ?: return PdfReadingState()
        PdfReadingState(
            lastPageIndex = entry.optInt("page", 0).coerceAtLeast(0),
            displayMode = PdfDisplayMode.fromId(entry.optString("mode", "")),
            coverPage = entry.optBoolean("cover", false),
            lastOpenedAt = entry.optLong("ts", 0L),
            displayName = entry.optString("name", "").takeIf { it.isNotEmpty() },
            displayPath = entry.optString("path", "").takeIf { it.isNotEmpty() },
            uriString = entry.optString("uri", "").takeIf { it.isNotEmpty() },
            fileSize = entry.optLong("size", -1L)
        )
    }

    fun loadAllByKey(context: Context): Map<String, PdfReadingState> = synchronized(lock) {
        val root = readRoot(context)
        val out = LinkedHashMap<String, PdfReadingState>(root.length())
        val iter = root.keys()
        while (iter.hasNext()) {
            val k = iter.next()
            val entry = root.optJSONObject(k) ?: continue
            out[k] = PdfReadingState(
                lastPageIndex = entry.optInt("page", 0).coerceAtLeast(0),
                displayMode = PdfDisplayMode.fromId(entry.optString("mode", "")),
                coverPage = entry.optBoolean("cover", false),
                lastOpenedAt = entry.optLong("ts", 0L),
                displayName = entry.optString("name", "").takeIf { it.isNotEmpty() },
                displayPath = entry.optString("path", "").takeIf { it.isNotEmpty() },
                uriString = entry.optString("uri", "").takeIf { it.isNotEmpty() },
                fileSize = entry.optLong("size", -1L)
            )
        }
        out
    }

    fun save(context: Context, key: String, state: PdfReadingState) = synchronized(lock) {
        val root = readRoot(context)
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
        trimLru(root)
        writeRoot(context, root)
    }

    private fun trimLru(root: JSONObject) {
        if (root.length() <= MAX_ENTRIES) return
        val keys = mutableListOf<Pair<String, Long>>()
        val iter = root.keys()
        while (iter.hasNext()) {
            val k = iter.next()
            val ts = root.optJSONObject(k)?.optLong("ts", 0L) ?: 0L
            keys += k to ts
        }
        keys.sortBy { it.second }
        val toRemove = keys.size - MAX_ENTRIES
        for (i in 0..<toRemove) {
            root.remove(keys[i].first)
        }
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
        try {
            val file = PdfViewerContract.stateFile(context)
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.${android.os.Process.myPid()}.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
            // Non-fatal persistence failure.
        }
    }
}
