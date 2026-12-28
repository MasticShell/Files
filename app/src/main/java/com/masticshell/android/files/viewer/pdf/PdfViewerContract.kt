/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import androidx.preference.PreferenceManager
import com.masticshell.android.files.viewer.DocumentTabLogic
import com.masticshell.android.files.viewer.DocumentTaskRouter
import com.masticshell.android.files.viewer.DocumentViewerFamily
import com.masticshell.android.files.viewer.MultiTabRouteDecision
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/**
 * Lightweight contract shared with the main process.
 * Intentionally avoids referencing PdfViewerActivity::class or android.graphics.pdf
 * so opening Files without opening a PDF never loads any PDF viewer class.
 */
object PdfViewerContract {
    const val ACTIVITY_CLASS_NAME = DocumentTaskRouter.PDF_VIEWER_CLASS
    const val DETACHED_ACTIVITY_CLASS_NAME = DocumentTaskRouter.PDF_DETACHED_VIEWER_CLASS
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
            }
            try {
                block()
            } finally {
                try { lock?.release() } catch (_: Exception) {}
                try { raf?.close() } catch (_: Exception) {}
            }
        }

    fun configFile(context: Context): File = File(context.noBackupFilesDir, CONFIG_FILE_NAME)

    /**
     * Builds a fully routed Intent (usable from Activity, Service, or Notification PendingIntent)
     * that honors global cross-window deduplication AND the "Open in new window" setting.
     */
    fun createLaunchIntent(
        context: Context,
        uri: Uri,
        displayName: String? = null,
        displayPath: String? = null,
        fileSize: Long = -1L,
        fallbackStateKey: String? = null,
        forceNewDetachedWindow: Boolean = false
    ): Intent {
        syncConfigSnapshot(context)
        val identity = DocumentTaskRouter.computeIdentity(
            context = context,
            uri = uri,
            displayPath = displayPath
        )
        val effectiveDisplayPath = displayPath?.takeIf { it.isNotBlank() }
            ?: identity.localPosixPath
        val openInNewWindow = forceNewDetachedWindow || DocumentTaskRouter.isPdfOpenInNewWindow(context)
        val decision = if (forceNewDetachedWindow) {
            MultiTabRouteDecision.OpenInNewDetachedWindow
        } else {
            DocumentTaskRouter.decideRoute(
                context = context,
                family = DocumentViewerFamily.PDF,
                identity = identity,
                fallbackStateKey = fallbackStateKey,
                isDraft = false,
                openInNewWindow = openInNewWindow
            )
        }
        return buildRoutedIntent(
            context = context,
            decision = decision,
            uri = uri,
            displayName = displayName,
            effectiveDisplayPath = effectiveDisplayPath,
            fileSize = fileSize,
            fallbackStateKey = fallbackStateKey,
            canonicalKey = identity.canonicalKey
        )
    }

    fun launchOrFocus(
        activity: Activity,
        uri: Uri,
        displayName: String? = null,
        displayPath: String? = null,
        fileSize: Long = -1L,
        fallbackStateKey: String? = null,
        onLaunch: (Intent) -> Unit = { activity.startActivity(it) }
    ): Boolean {
        val intent = createLaunchIntent(
            context = activity,
            uri = uri,
            displayName = displayName,
            displayPath = displayPath,
            fileSize = fileSize,
            fallbackStateKey = fallbackStateKey
        )
        onLaunch(intent)
        return true
    }

    fun createRestoreSessionIntent(context: Context): Intent =
        DocumentTaskRouter.buildPrimaryWindowIntent(
            context = context,
            family = DocumentViewerFamily.PDF,
            action = DocumentTaskRouter.ACTION_PRIMARY_COMMAND
        ).putExtra(DocumentTaskRouter.EXTRA_RESTORE_SESSION, true)

    internal fun buildRoutedIntent(
        context: Context,
        decision: MultiTabRouteDecision,
        uri: Uri,
        displayName: String?,
        effectiveDisplayPath: String?,
        fileSize: Long,
        fallbackStateKey: String?,
        canonicalKey: String
    ): Intent {
        val intent = when (decision) {
            is MultiTabRouteDecision.FocusExistingTab -> {
                if (decision.isPrimary) {
                    DocumentTaskRouter.buildPrimaryWindowIntent(
                        context = context,
                        family = DocumentViewerFamily.PDF,
                        action = DocumentTaskRouter.ACTION_PRIMARY_COMMAND
                    )
                } else {
                    DocumentTaskRouter.buildDetachedWindowIntent(
                        context = context,
                        family = DocumentViewerFamily.PDF,
                        windowId = decision.windowId
                    )
                }.apply {
                    putExtra(DocumentTaskRouter.EXTRA_FOCUS_TAB_ID, decision.tabId)
                    if (!decision.healthy) {
                        putExtra(DocumentTaskRouter.EXTRA_RETRY_IF_UNHEALTHY, true)
                    }
                }
            }
            MultiTabRouteDecision.OpenInPrimaryWindow -> {
                DocumentTaskRouter.buildPrimaryWindowIntent(
                    context = context,
                    family = DocumentViewerFamily.PDF,
                    action = Intent.ACTION_VIEW
                ).setDataAndType(uri, "application/pdf")
            }
            MultiTabRouteDecision.OpenInNewDetachedWindow -> {
                DocumentTaskRouter.buildDetachedWindowIntent(
                    context = context,
                    family = DocumentViewerFamily.PDF,
                    windowId = UUID.randomUUID().toString()
                )
            }
        }
        intent.putExtra(DocumentTaskRouter.EXTRA_DOCUMENT_URI, uri.toString())
        intent.putExtra(DocumentTaskRouter.EXTRA_MIME_TYPE, "application/pdf")
        if (canonicalKey.isNotBlank()) {
            intent.putExtra(DocumentTaskRouter.EXTRA_CANONICAL_DOC_KEY, canonicalKey)
        }
        if (!displayName.isNullOrBlank()) intent.putExtra(EXTRA_DISPLAY_NAME, displayName)
        if (!effectiveDisplayPath.isNullOrBlank()) intent.putExtra(EXTRA_DISPLAY_PATH, effectiveDisplayPath)
        if (fileSize >= 0L) intent.putExtra(EXTRA_FILE_SIZE, fileSize)
        if (!fallbackStateKey.isNullOrBlank()) intent.putExtra(EXTRA_FALLBACK_STATE_KEY, fallbackStateKey)
        DocumentTaskRouter.attachContentUriGrant(context, intent, uri, includeWrite = false)
        return intent
    }

    private fun isPdfViewerProcess(): Boolean {
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { Application.getProcessName() }.getOrNull()
        } else {
            runCatching {
                File("/proc/self/cmdline").readText(Charsets.UTF_8).trim('\u0000', ' ', '\n')
            }.getOrNull()
        }
        return name?.endsWith(":pdf_viewer") == true
    }

    /**
     * Writes a fresh JSON snapshot of theme & PDF viewer prefs from the main process so the
     * isolated :pdf_viewer process always reads up-to-date settings directly from disk.
     * No-ops inside :pdf_viewer so stale cross-process SharedPreferences never overwrite Settings.
     */
    fun syncConfigSnapshot(context: Context) {
        if (isPdfViewerProcess()) return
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
                put("open_in_new_window", prefs.getBoolean("key_pdf_open_in_new_window", false))
            }
            val file = configFile(context)
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "$CONFIG_FILE_NAME.${Process.myPid()}.tmp")
            tmp.writeText(json.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(json.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    fun clearReadingHistory(context: Context): Boolean {
        PdfTabSessionStore.clearSessionSync(context)
        return withStateFileLock(context) {
            val file = stateFile(context)
            !file.exists() || file.delete()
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
}
