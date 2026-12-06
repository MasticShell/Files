/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.favorites

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.file.loadFileItem
import com.masticshell.android.files.provider.linux.isLinuxPath
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI

data class FavoriteEntry(
    val uri: String,
    val name: String,
    val isDirectory: Boolean,
    val addedAt: Long
)

/**
 * Lightweight atomic JSON store for starred favorite files and folders.
 * Completely independent from folder bookmarks.
 */
object FavoritesStore {
    private const val FILE_NAME = "favorites.json"
    private val lock = Any()

    @Volatile
    private var initialized = false
    private val entries = mutableListOf<FavoriteEntry>()

    private val _entriesLiveData = MutableLiveData<List<FavoriteEntry>>(emptyList())
    val entriesLiveData: LiveData<List<FavoriteEntry>> = _entriesLiveData

    private val _urisLiveData = MutableLiveData<Set<String>>(emptySet())
    val urisLiveData: LiveData<Set<String>> = _urisLiveData

    fun reloadFromDisk(context: Context) {
        synchronized(lock) {
            initialized = false
        }
        ensureLoaded(context)
    }

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val file = storeFile(context)
            entries.clear()
            if (file.exists()) {
                try {
                    val arr = JSONArray(file.readText(Charsets.UTF_8))
                    for (i in 0..<arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val uri = obj.optString("uri", "")
                        if (uri.isEmpty()) continue
                        entries += FavoriteEntry(
                            uri = uri,
                            name = obj.optString("name", ""),
                            isDirectory = obj.optBoolean("isDir", false),
                            addedAt = obj.optLong("ts", 0L)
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

    fun keyFor(path: Path): String = path.toUri().toString()

    fun isFavorite(context: Context, path: Path): Boolean {
        ensureLoaded(context)
        val key = keyFor(path)
        return synchronized(lock) { entries.any { it.uri == key } }
    }

    fun areAllFavorites(context: Context, files: Collection<FileItem>): Boolean {
        if (files.isEmpty()) return false
        ensureLoaded(context)
        return synchronized(lock) {
            val set = entries.mapTo(HashSet(entries.size)) { it.uri }
            files.all { keyFor(it.path) in set }
        }
    }

    fun toggle(context: Context, file: FileItem): Boolean {
        ensureLoaded(context)
        val key = keyFor(file.path)
        val added: Boolean
        synchronized(lock) {
            val idx = entries.indexOfFirst { it.uri == key }
            if (idx >= 0) {
                entries.removeAt(idx)
                added = false
            } else {
                entries.add(
                    0,
                    FavoriteEntry(
                        uri = key,
                        name = file.path.fileName?.toString() ?: file.path.toString(),
                        isDirectory = file.attributes.isDirectory,
                        addedAt = System.currentTimeMillis()
                    )
                )
                added = true
            }
            persistLocked(context)
            publishLocked()
        }
        return added
    }

    /**
     * If all [files] are already starred, removes them all; otherwise adds the missing ones.
     * Returns true if files were added to favorites, false if removed.
     */
    fun toggleAll(context: Context, files: Collection<FileItem>): Boolean {
        if (files.isEmpty()) return false
        ensureLoaded(context)
        val added: Boolean
        synchronized(lock) {
            val existing = entries.mapTo(HashSet(entries.size)) { it.uri }
            val allStarred = files.all { keyFor(it.path) in existing }
            if (allStarred) {
                val toRemove = files.mapTo(HashSet(files.size)) { keyFor(it.path) }
                entries.removeAll { it.uri in toRemove }
                added = false
            } else {
                val now = System.currentTimeMillis()
                for (file in files) {
                    val key = keyFor(file.path)
                    if (key !in existing) {
                        entries.add(
                            0,
                            FavoriteEntry(
                                uri = key,
                                name = file.path.fileName?.toString() ?: file.path.toString(),
                                isDirectory = file.attributes.isDirectory,
                                addedAt = now
                            )
                        )
                        existing += key
                    }
                }
                added = true
            }
            persistLocked(context)
            publishLocked()
        }
        return added
    }

    fun removeByPaths(context: Context, paths: Collection<String>) {
        if (paths.isEmpty()) return
        ensureLoaded(context)
        synchronized(lock) {
            val uris = paths.mapNotNull { raw ->
                try {
                    Paths.get(raw).toUri().toString()
                } catch (_: Exception) {
                    null
                }
            }.toSet()
            if (entries.removeAll { it.uri in uris }) {
                persistLocked(context)
                publishLocked()
            }
        }
    }

    fun removeUri(context: Context, uri: String) {
        ensureLoaded(context)
        synchronized(lock) {
            if (entries.removeAll { it.uri == uri }) {
                persistLocked(context)
                publishLocked()
            }
        }
    }

    fun count(context: Context): Int {
        ensureLoaded(context)
        return synchronized(lock) { entries.size }
    }

    /**
     * Resolves existing FileItems for display in the Favorites view.
     * Local files that no longer exist (and are not temporarily sitting in Trash) are pruned cleanly.
     */
    suspend fun loadFileItems(
        context: Context,
        trashedOriginalPaths: Set<String>
    ): List<FileItem> = withContext(Dispatchers.IO) {
        ensureLoaded(context)
        val snapshot = synchronized(lock) { entries.toList() }
        val result = ArrayList<FileItem>(snapshot.size)
        val toPrune = mutableSetOf<String>()

        for (entry in snapshot) {
            try {
                val path = Paths.get(URI.create(entry.uri))
                if (path.isLinuxPath) {
                    val localFile = File(path.toString())
                    if (!localFile.exists()) {
                        if (localFile.absolutePath !in trashedOriginalPaths) {
                            toPrune += entry.uri
                        }
                        continue
                    }
                }
                result += path.loadFileItem()
            } catch (_: Exception) {
                // Skip temporarily unreachable remote items without deleting them.
            }
        }

        if (toPrune.isNotEmpty()) {
            synchronized(lock) {
                if (entries.removeAll { it.uri in toPrune }) {
                    persistLocked(context)
                    publishLocked()
                }
            }
        }
        result
    }

    private fun storeFile(context: Context): File = File(context.noBackupFilesDir, FILE_NAME)

    private fun persistLocked(context: Context) {
        try {
            val arr = JSONArray()
            for (e in entries) {
                arr.put(JSONObject().apply {
                    put("uri", e.uri)
                    put("name", e.name)
                    put("isDir", e.isDirectory)
                    put("ts", e.addedAt)
                })
            }
            val file = storeFile(context)
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun publishLocked() {
        val listCopy = entries.toList()
        val uriSet = listCopy.mapTo(HashSet(listCopy.size)) { it.uri }
        _entriesLiveData.postValue(listCopy)
        _urisLiveData.postValue(uriSet)
    }
}
