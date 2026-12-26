/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.preference.PreferenceManager
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * Lightweight contract shared with the main process.
 * Intentionally avoids referencing PdfViewerActivity::class or android.graphics.pdf
 * so opening Files without opening a PDF never loads any PDF viewer class.
 */
object PdfViewerContract {
    const val ACTIVITY_CLASS_NAME = "com.masticshell.android.files.viewer.pdf.PdfViewerActivity"
    const val LAUNCHER_ALIAS_CLASS_NAME = "com.masticshell.android.files.viewer.pdf.PdfLauncherAlias"
    const val EXTRA_DISPLAY_NAME = "com.masticshell.android.files.pdf.extra.DISPLAY_NAME"
    const val EXTRA_DISPLAY_PATH = "com.masticshell.android.files.pdf.extra.DISPLAY_PATH"
    const val EXTRA_FILE_SIZE = "com.masticshell.android.files.pdf.extra.FILE_SIZE"
    const val EXTRA_FALLBACK_STATE_KEY = "com.masticshell.android.files.pdf.extra.FALLBACK_STATE_KEY"

    private const val STATE_FILE_NAME = "pdf_viewer_state.json"
    private const val STATE_LOCK_FILE_NAME = "pdf_viewer_state.lock"
    private const val CONFIG_FILE_NAME = "pdf_viewer_config.json"

    private val stateLockMonitor = Any()

    fun stateFile(context: Context): File = File(context.noBackupFilesDir, STATE_FILE_NAME)

    fun stateLockFile(context: Context): File = File(context.noBackupFilesDir, STATE_LOCK_FILE_NAME)

    /**
     * Serializes access to [stateFile] both within the current JVM process (avoiding
     * OverlappingFileLockException) and across processes (:pdf_viewer vs main process Settings).
     */
    internal inline fun <T> withStateFileLock(context: Context, block: () -> T): T =
        synchronized(stateLockMonitor) {
            val lockFile = stateLockFile(context)
            var raf: RandomAccessFile? = null
            var lock: java.nio.channels.FileLock? = null
            try {
                lockFile.parentFile?.mkdirs()
                raf = RandomAccessFile(lockFile, "rw")
                lock = raf.channel.lock()
            } catch (_: Exception) {
                // Fall back to in-process lock if filesystem locking is unavailable.
            }
            try {
                block()
            } finally {
                try { lock?.release() } catch (_: Exception) {}
                try { raf?.close() } catch (_: Exception) {}
            }
        }

    fun configFile(context: Context): File = File(context.noBackupFilesDir, CONFIG_FILE_NAME)

    fun createLaunchIntent(
        context: Context,
        uri: Uri,
        displayName: String? = null,
        displayPath: String? = null,
        fileSize: Long = -1L
    ): Intent {
        syncConfigSnapshot(context)
        return Intent(Intent.ACTION_VIEW)
            .setComponent(ComponentName(context.packageName, ACTIVITY_CLASS_NAME))
            .setDataAndType(uri, "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply {
                if (!displayName.isNullOrBlank()) putExtra(EXTRA_DISPLAY_NAME, displayName)
                if (!displayPath.isNullOrBlank()) putExtra(EXTRA_DISPLAY_PATH, displayPath)
                if (fileSize >= 0L) putExtra(EXTRA_FILE_SIZE, fileSize)
            }
    }

    /**
     * Writes a fresh JSON snapshot of theme & PDF viewer prefs so the isolated :pdf_viewer process
     * always reads up-to-date settings directly from disk even if cached in RAM.
     */
    fun syncConfigSnapshot(context: Context) {
        try {
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            val json = JSONObject().apply {
                put("material_design_3", prefs.getBoolean("key_material_design_3", true))
                put("dynamic_color", prefs.getBoolean("key_dynamic_color", true))
                put("theme_color", prefs.getString("key_theme_color", "0") ?: "0")
                put("night_mode", prefs.getString("key_night_mode", "0") ?: "0")
                put("black_night_mode", prefs.getBoolean("key_black_night_mode", false))
                put("secure_screen", prefs.getBoolean("key_pdf_viewer_secure_screen", false))
                put("haptic_feedback", prefs.getBoolean("key_pdf_viewer_haptic_feedback", true))
            }
            val file = configFile(context)
            val tmp = File(file.parentFile, "$CONFIG_FILE_NAME.tmp")
            tmp.writeText(json.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(json.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
            // Best-effort snapshot; :pdf_viewer falls back to SharedPreferences.
        }
    }

    fun clearReadingHistory(context: Context): Boolean = withStateFileLock(context) {
        val file = stateFile(context)
        !file.exists() || file.delete()
    }

    fun setLauncherIconEnabled(context: Context, enabled: Boolean) {
        syncConfigSnapshot(context)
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
}
