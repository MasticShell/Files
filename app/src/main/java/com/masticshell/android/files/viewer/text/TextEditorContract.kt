/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors

data class RecentTextFile(
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val lastOpenedAt: Long
)

/**
 * Manages the optional standalone "Editor" launcher shortcut and its lightweight
 * disk-backed LRU list of recently edited text files.
 */
object TextEditorContract {
    const val LAUNCHER_ALIAS_CLASS_NAME =
        "com.masticshell.android.files.viewer.text.TextEditorLauncherAlias"
    const val EXTRA_NEW_DOCUMENT =
        "com.masticshell.android.files.text.extra.NEW_DOCUMENT"
    const val EXTRA_RETURN_TO_FILES =
        "com.masticshell.android.files.text.extra.RETURN_TO_FILES"
    const val EXTRA_RETURN_TO_EDITOR_HUB =
        "com.masticshell.android.files.text.extra.RETURN_TO_EDITOR_HUB"

    fun createNewDocumentIntent(
        context: Context,
        returnToEditorHub: Boolean = false
    ): Intent =
        Intent(Intent.ACTION_VIEW)
            .setClass(context, TextEditorActivity::class.java)
            .putExtra(EXTRA_NEW_DOCUMENT, true)
            .apply {
                if (returnToEditorHub) {
                    putExtra(EXTRA_RETURN_TO_EDITOR_HUB, true)
                }
            }

    private const val RECENT_FILE_NAME = "text_editor_recent.json"
    private const val MAX_RECENT_FILES = 25

    private val lock = Any()
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "TextEditorRecentIO").apply { isDaemon = true }
    }

    fun setLauncherIconEnabled(context: Context, enabled: Boolean) {
        val component = ComponentName(context.packageName, LAUNCHER_ALIAS_CLASS_NAME)
        val state = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        try {
            context.packageManager.setComponentEnabledSetting(
                component,
                state,
                PackageManager.DONT_KILL_APP
            )
        } catch (_: Exception) {
        }
    }

    fun isLauncherIconEnabled(context: Context): Boolean {
        val component = ComponentName(context.packageName, LAUNCHER_ALIAS_CLASS_NAME)
        return try {
            context.packageManager.getComponentEnabledSetting(component) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } catch (_: Exception) {
            false
        }
    }

    fun recordRecentFileAsync(
        context: Context,
        path: String,
        displayName: String,
        sizeBytes: Long
    ) {
        if (path.isBlank()) return
        val appCtx = context.applicationContext ?: context
        val now = System.currentTimeMillis()
        ioExecutor.execute {
            synchronized(lock) {
                val existing = loadRecentFilesLocked(appCtx).toMutableList()
                existing.removeAll { it.path == path }
                existing.add(
                    0,
                    RecentTextFile(
                        path = path,
                        name = displayName.ifBlank { File(path).name },
                        sizeBytes = sizeBytes,
                        lastOpenedAt = now
                    )
                )
                val trimmed = if (existing.size > MAX_RECENT_FILES) {
                    existing.subList(0, MAX_RECENT_FILES)
                } else {
                    existing
                }
                writeRecentFilesLocked(appCtx, trimmed)
            }
        }
    }

    fun loadRecentFiles(context: Context): List<RecentTextFile> {
        val appCtx = context.applicationContext ?: context
        return try {
            ioExecutor.submit(Callable {
                synchronized(lock) { loadRecentFilesLocked(appCtx) }
            }).get()
        } catch (_: Exception) {
            synchronized(lock) { loadRecentFilesLocked(appCtx) }
        }
    }

    private fun recentFile(context: Context): File =
        File(context.noBackupFilesDir, RECENT_FILE_NAME)

    private fun loadRecentFilesLocked(context: Context): List<RecentTextFile> {
        val file = recentFile(context)
        if (!file.isFile) return emptyList()
        return try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val out = ArrayList<RecentTextFile>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val path = o.optString("path", "")
                if (path.isBlank()) continue
                out += RecentTextFile(
                    path = path,
                    name = o.optString("name", "").ifBlank { File(path).name },
                    sizeBytes = o.optLong("size", -1L),
                    lastOpenedAt = o.optLong("ts", 0L)
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeRecentFilesLocked(context: Context, items: List<RecentTextFile>) {
        try {
            val file = recentFile(context)
            file.parentFile?.mkdirs()
            val arr = JSONArray()
            for (item in items) {
                arr.put(
                    JSONObject().apply {
                        put("path", item.path)
                        put("name", item.name)
                        put("size", item.sizeBytes)
                        put("ts", item.lastOpenedAt)
                    }
                )
            }
            val tmp = File(file.parentFile, "${file.name}.${Process.myPid()}.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }
}
