/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import com.masticshell.android.files.file.fileProviderUri
import com.masticshell.android.files.provider.linux.isLinuxPath
import com.masticshell.android.files.util.extraPath
import com.masticshell.android.files.viewer.DocumentTaskRouter
import com.masticshell.android.files.viewer.DocumentViewerFamily
import com.masticshell.android.files.viewer.MultiTabRouteDecision
import java8.nio.file.Path
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors

data class RecentTextFile(
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val lastOpenedAt: Long
)

/**
 * Manages the optional standalone "Editor" launcher shortcut, multi-tab routing, and its
 * lightweight disk-backed LRU list of recently edited text files.
 */
object TextEditorContract {
    const val LAUNCHER_ALIAS_CLASS_NAME =
        "com.masticshell.android.files.viewer.text.TextEditorLauncherAlias"
    const val EXTRA_NEW_DOCUMENT =
        "com.masticshell.android.files.text.extra.NEW_DOCUMENT"

    fun createNewDocumentIntent(
        context: Context,
        forceNewDetachedWindow: Boolean = false
    ): Intent {
        val draftId = UUID.randomUUID().toString()
        val draftUri = Uri.parse("${DocumentTaskRouter.DRAFT_URI_SCHEME}://$draftId")
        val openInNewWindow = forceNewDetachedWindow ||
            DocumentTaskRouter.isTextEditorOpenInNewWindow(context)
        TextTabSessionStore.clearSessionIfNoLivePrimaryAsync(context)
        val intent = if (openInNewWindow) {
            DocumentTaskRouter.buildDetachedWindowIntent(
                context = context,
                family = DocumentViewerFamily.TEXT,
                windowId = UUID.randomUUID().toString()
            )
        } else {
            DocumentTaskRouter.buildPrimaryWindowIntent(
                context = context,
                family = DocumentViewerFamily.TEXT,
                action = DocumentTaskRouter.ACTION_PRIMARY_COMMAND
            )
        }
        return intent
            .putExtra(EXTRA_NEW_DOCUMENT, true)
            .putExtra(DocumentTaskRouter.EXTRA_DRAFT_ID, draftId)
            .putExtra(DocumentTaskRouter.EXTRA_DOCUMENT_URI, draftUri.toString())
            .putExtra(DocumentTaskRouter.EXTRA_CANONICAL_DOC_KEY, "draft:$draftId")
    }

    fun launchOrCreateDraft(
        activity: Activity,
        onLaunch: (Intent) -> Unit = { activity.startActivity(it) }
    ) {
        onLaunch(createNewDocumentIntent(activity))
    }

    fun createRestoreSessionIntent(context: Context): Intent =
        DocumentTaskRouter.buildPrimaryWindowIntent(
            context = context,
            family = DocumentViewerFamily.TEXT,
            action = DocumentTaskRouter.ACTION_PRIMARY_COMMAND
        ).putExtra(DocumentTaskRouter.EXTRA_RESTORE_SESSION, true)

    fun createOpenPathIntent(
        context: Context,
        path: Path,
        mimeType: String = "text/plain",
        forceNewDetachedWindow: Boolean = false
    ): Intent {
        val uri = runCatching { path.fileProviderUri }.getOrNull()
        val displayPath = if (path.isLinuxPath) path.toFile().absolutePath else null
        val pathUriStr = runCatching { path.toUri().toString() }.getOrElse { path.toString() }
        val identity = DocumentTaskRouter.computeIdentity(
            context = context,
            uri = uri,
            displayPath = displayPath,
            extraPathUri = pathUriStr
        )
        val openInNewWindow = forceNewDetachedWindow ||
            DocumentTaskRouter.isTextEditorOpenInNewWindow(context)
        val decision = if (forceNewDetachedWindow) {
            MultiTabRouteDecision.OpenInNewDetachedWindow
        } else {
            DocumentTaskRouter.decideRoute(
                context = context,
                family = DocumentViewerFamily.TEXT,
                identity = identity,
                isDraft = false,
                openInNewWindow = openInNewWindow
            )
        }
        if (decision !is MultiTabRouteDecision.FocusExistingTab) {
            TextTabSessionStore.clearSessionIfNoLivePrimaryAsync(context)
        }
        return buildRoutedIntent(
            context = context,
            decision = decision,
            docUri = uri,
            path = path,
            mimeType = mimeType,
            canonicalKey = identity.canonicalKey
        )
    }

    fun createRoutedIntentFromRaw(
        context: Context,
        rawIntent: Intent,
        forceNewDetachedWindow: Boolean = false
    ): Intent {
        val isDraft = runCatching {
            rawIntent.getBooleanExtra(EXTRA_NEW_DOCUMENT, false)
        }.getOrDefault(false)
        if (isDraft) {
            return createNewDocumentIntent(context, forceNewDetachedWindow)
        }
        val path = runCatching { rawIntent.extraPath }.getOrNull()
        val mime = rawIntent.type?.takeIf { it.isNotBlank() } ?: "text/plain"
        if (path != null) {
            return createOpenPathIntent(context, path, mime, forceNewDetachedWindow)
        }
        val docUri = DocumentTaskRouter.extractDocumentUri(rawIntent)
        val identity = DocumentTaskRouter.computeIdentityFromIntent(context, rawIntent)
        val openInNewWindow = forceNewDetachedWindow ||
            DocumentTaskRouter.isTextEditorOpenInNewWindow(context)
        val decision = if (forceNewDetachedWindow) {
            MultiTabRouteDecision.OpenInNewDetachedWindow
        } else {
            DocumentTaskRouter.decideRoute(
                context = context,
                family = DocumentViewerFamily.TEXT,
                identity = identity,
                isDraft = false,
                openInNewWindow = openInNewWindow
            )
        }
        if (decision !is MultiTabRouteDecision.FocusExistingTab) {
            TextTabSessionStore.clearSessionIfNoLivePrimaryAsync(context)
        }
        return buildRoutedIntent(
            context = context,
            decision = decision,
            docUri = docUri,
            path = null,
            mimeType = mime,
            canonicalKey = identity.canonicalKey
        )
    }

    fun launchOrFocusPath(
        activity: Activity,
        path: Path,
        mimeType: String = "text/plain",
        onLaunch: (Intent) -> Unit = { activity.startActivity(it) }
    ): Boolean {
        onLaunch(createOpenPathIntent(activity, path, mimeType))
        return true
    }

    fun launchOrFocusIntent(
        activity: Activity,
        intent: Intent,
        onLaunch: (Intent) -> Unit = { activity.startActivity(it) }
    ): Boolean {
        onLaunch(createRoutedIntentFromRaw(activity, intent))
        return true
    }

    private fun buildRoutedIntent(
        context: Context,
        decision: MultiTabRouteDecision,
        docUri: Uri?,
        path: Path?,
        mimeType: String,
        canonicalKey: String
    ): Intent {
        val intent = when (decision) {
            is MultiTabRouteDecision.FocusExistingTab -> {
                if (decision.isPrimary) {
                    DocumentTaskRouter.buildPrimaryWindowIntent(
                        context = context,
                        family = DocumentViewerFamily.TEXT,
                        action = DocumentTaskRouter.ACTION_PRIMARY_COMMAND
                    )
                } else {
                    DocumentTaskRouter.buildDetachedWindowIntent(
                        context = context,
                        family = DocumentViewerFamily.TEXT,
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
                    family = DocumentViewerFamily.TEXT,
                    action = if (docUri != null) Intent.ACTION_VIEW else DocumentTaskRouter.ACTION_PRIMARY_COMMAND
                ).apply {
                    if (docUri != null) {
                        setDataAndType(docUri, mimeType)
                    }
                }
            }
            MultiTabRouteDecision.OpenInNewDetachedWindow -> {
                DocumentTaskRouter.buildDetachedWindowIntent(
                    context = context,
                    family = DocumentViewerFamily.TEXT,
                    windowId = UUID.randomUUID().toString()
                )
            }
        }
        if (docUri != null) {
            intent.putExtra(DocumentTaskRouter.EXTRA_DOCUMENT_URI, docUri.toString())
        }
        intent.putExtra(DocumentTaskRouter.EXTRA_MIME_TYPE, mimeType)
        if (canonicalKey.isNotBlank()) {
            intent.putExtra(DocumentTaskRouter.EXTRA_CANONICAL_DOC_KEY, canonicalKey)
        }
        if (path != null) {
            intent.extraPath = path
        }
        DocumentTaskRouter.attachContentUriGrant(context, intent, docUri, includeWrite = true)
        return intent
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

    private fun recentFile(context: Context): File =
        File(context.noBackupFilesDir, RECENT_FILE_NAME)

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
                val list = readRecentLocked(appCtx).filterNot { it.path == path }.toMutableList()
                list.add(
                    0,
                    RecentTextFile(
                        path = path,
                        name = displayName.ifBlank { File(path).name },
                        sizeBytes = sizeBytes,
                        lastOpenedAt = now
                    )
                )
                writeRecentLocked(appCtx, list.take(MAX_RECENT_FILES))
            }
        }
    }

    fun loadRecentFiles(context: Context): List<RecentTextFile> {
        val appCtx = context.applicationContext ?: context
        return try {
            ioExecutor.submit(Callable {
                synchronized(lock) { readRecentLocked(appCtx) }
            }).get()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun readRecentLocked(context: Context): List<RecentTextFile> {
        val file = recentFile(context)
        if (!file.isFile) return emptyList()
        return try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val out = ArrayList<RecentTextFile>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val p = o.optString("path", "")
                if (p.isBlank()) continue
                out += RecentTextFile(
                    path = p,
                    name = o.optString("name", File(p).name),
                    sizeBytes = o.optLong("size", -1L),
                    lastOpenedAt = o.optLong("ts", 0L)
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeRecentLocked(context: Context, list: List<RecentTextFile>) {
        val file = recentFile(context)
        val arr = JSONArray()
        for (item in list) {
            arr.put(JSONObject().apply {
                put("path", item.path)
                put("name", item.name)
                put("size", item.sizeBytes)
                put("ts", item.lastOpenedAt)
            })
        }
        val tmp = File(file.parentFile, "${file.name}.${Process.myPid()}.tmp")
        try {
            file.parentFile?.mkdirs()
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
            try { tmp.delete() } catch (_: Exception) {}
        }
    }
}
