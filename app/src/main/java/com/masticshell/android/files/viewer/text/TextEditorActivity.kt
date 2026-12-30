/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import androidx.fragment.app.commitNow
import androidx.lifecycle.lifecycleScope
import com.masticshell.android.files.R
import com.masticshell.android.files.app.AppActivity
import com.masticshell.android.files.util.extraPath
import com.masticshell.android.files.util.putArgs
import com.masticshell.android.files.util.startActivitySafe
import com.masticshell.android.files.viewer.DocumentTabLogic
import com.masticshell.android.files.viewer.DocumentTaskRouter
import com.masticshell.android.files.viewer.DocumentViewerFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Multi-tab Text Editor window.
 * Primary tabbed window uses launchMode="singleTask" (isDetachedWindow = false);
 * TextEditorDetachedActivity overrides isDetachedWindow = true with singleTop + intoExisting.
 */
open class TextEditorActivity : AppActivity() {
    open val isDetachedWindow: Boolean = false

    private lateinit var fragment: TextEditorFragment
    private var forwardedOnCreate = false
    private var pendingExternalForwards: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Handle external ACTION_VIEW arriving directly at empty Primary singleTask:
        // check detached-window dedupe first, then openInNewWindow forwarding before creating UI.
        if (!isDetachedWindow && savedInstanceState == null && isExternalViewLaunch(intent)) {
            if (tryHandleExternalPrimaryLaunchOnCreate(intent)) {
                forwardedOnCreate = true
                return
            }
        }

        // Calls ensureSubDecor().
        findViewById<View>(android.R.id.content)
        if (savedInstanceState == null) {
            fragment = TextEditorFragment().putArgs(TextEditorFragment.Args(intent))
            supportFragmentManager.commitNow { add(android.R.id.content, fragment) }
        } else {
            val existing = supportFragmentManager.findFragmentById(android.R.id.content)
                as? TextEditorFragment
            if (existing != null) {
                fragment = existing
            } else {
                fragment = TextEditorFragment().putArgs(TextEditorFragment.Args(intent))
                supportFragmentManager.commitNow { add(android.R.id.content, fragment) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (forwardedOnCreate && !this::fragment.isInitialized) {
            if (isExternalViewLaunch(intent) && tryHandleExternalPrimaryLaunchOnCreate(intent)) {
                return
            }
            forwardedOnCreate = false
            findViewById<View>(android.R.id.content)
            fragment = TextEditorFragment().putArgs(TextEditorFragment.Args(intent))
            supportFragmentManager.commitNow { add(android.R.id.content, fragment) }
            return
        }
        if (this::fragment.isInitialized) {
            fragment.enqueueIncomingIntent(intent)
        }
    }

    override fun onDestroy() {
        if (isFinishing && !isChangingConfigurations && !forwardedOnCreate) {
            DocumentTaskRouter.unregisterMainLiveWindow(taskId)
        }
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (this::fragment.isInitialized && fragment.handleDesktopKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onSupportNavigateUp(): Boolean {
        if (this::fragment.isInitialized) {
            fragment.handleNavigateBack()
            return true
        }
        if (isTaskRoot) {
            moveTaskToBack(true)
        } else {
            finish()
        }
        return true
    }

    internal fun isExternalViewLaunch(incoming: Intent): Boolean {
        val hasInternal = runCatching {
            incoming.hasExtra(DocumentTaskRouter.EXTRA_TRANSFER_ID) ||
                incoming.hasExtra(DocumentTaskRouter.EXTRA_DOCUMENT_URI) ||
                incoming.getBooleanExtra(DocumentTaskRouter.EXTRA_RESTORE_SESSION, false) ||
                incoming.getBooleanExtra(TextEditorContract.EXTRA_NEW_DOCUMENT, false) ||
                !incoming.getStringExtra(DocumentTaskRouter.EXTRA_FOCUS_TAB_ID).isNullOrBlank() ||
                !incoming.getStringExtra(DocumentTaskRouter.EXTRA_CANONICAL_DOC_KEY).isNullOrBlank()
        }.getOrDefault(false)
        return !hasInternal && incoming.action == Intent.ACTION_VIEW &&
            (incoming.data != null || runCatching { incoming.extraPath }.getOrNull() != null)
    }

    private fun tryHandleExternalPrimaryLaunchOnCreate(incoming: Intent): Boolean {
        val identity = DocumentTaskRouter.computeIdentityFromIntent(this, incoming)
        val docUri = DocumentTaskRouter.extractDocumentUri(incoming)
        val hit = DocumentTaskRouter.findExistingTabInOtherWindows(
            context = this,
            family = DocumentViewerFamily.TEXT,
            identity = identity,
            excludeWindowId = DocumentTabLogic.WINDOW_ID_PRIMARY
        )
        if (hit != null && !hit.isPrimary) {
            val focusIntent = DocumentTaskRouter.buildDetachedWindowIntent(
                context = this,
                family = DocumentViewerFamily.TEXT,
                windowId = hit.windowId
            ).apply {
                putExtra(DocumentTaskRouter.EXTRA_FOCUS_TAB_ID, hit.tabId)
                if (!hit.healthy && docUri != null) {
                    putExtra(DocumentTaskRouter.EXTRA_RETRY_IF_UNHEALTHY, true)
                    putExtra(DocumentTaskRouter.EXTRA_DOCUMENT_URI, docUri.toString())
                    runCatching { incoming.extraPath }.getOrNull()?.let { extraPath = it }
                    DocumentTaskRouter.attachContentUriGrant(this@TextEditorActivity, this, docUri, includeWrite = true)
                }
            }
            startActivitySafe(focusIntent)
            if (pendingExternalForwards == 0) suppressTransitionAndFinish()
            return true
        }
        if (DocumentTaskRouter.isTextEditorOpenInNewWindow(this)) {
            // Directly clear stale saved session (this Activity is empty Primary in onCreate).
            TextTabSessionStore.clearSessionAsync(this)
            forwardExternalIntentToDetached(incoming, finishSelf = true)
            return true
        }
        return false
    }

    internal fun forwardExternalIntentToDetached(incoming: Intent, finishSelf: Boolean) {
        val docUri = DocumentTaskRouter.extractDocumentUri(incoming)
        val path = runCatching { incoming.extraPath }.getOrNull()
        val mime = incoming.type?.takeIf { it.isNotBlank() } ?: "text/plain"
        val identity = DocumentTaskRouter.computeIdentityFromIntent(this, incoming)
        val detIntent = DocumentTaskRouter.buildDetachedWindowIntent(
            context = this,
            family = DocumentViewerFamily.TEXT,
            windowId = UUID.randomUUID().toString()
        ).apply {
            if (docUri != null) putExtra(DocumentTaskRouter.EXTRA_DOCUMENT_URI, docUri.toString())
            putExtra(DocumentTaskRouter.EXTRA_MIME_TYPE, mime)
            if (identity.canonicalKey.isNotBlank()) {
                putExtra(DocumentTaskRouter.EXTRA_CANONICAL_DOC_KEY, identity.canonicalKey)
            }
            if (path != null) extraPath = path
            DocumentTaskRouter.attachContentUriGrant(this@TextEditorActivity, this, docUri, includeWrite = true)
        }
        try {
            startActivity(detIntent)
            if (finishSelf && pendingExternalForwards == 0) suppressTransitionAndFinish()
        } catch (_: SecurityException) {
            // Provider rejected re-granting external content:// URI: read bytes into RAM transfer.
            if (docUri == null) {
                if (finishSelf && pendingExternalForwards == 0) suppressTransitionAndFinish()
                return
            }
            ++pendingExternalForwards
            lifecycleScope.launch {
                try {
                    val bytes = withContext(Dispatchers.IO) {
                        runCatching {
                            contentResolver.openInputStream(docUri)?.use { input ->
                                val out = java.io.ByteArrayOutputStream()
                                val buf = ByteArray(16 * 1024)
                                var total = 0
                                while (true) {
                                    val read = input.read(buf)
                                    if (read <= 0) break
                                    total += read
                                    if (total > MAX_EXTERNAL_FALLBACK_BYTES) return@use null
                                    out.write(buf, 0, read)
                                }
                                out.toByteArray()
                            }
                        }.getOrNull()
                    }
                    if (isDestroyed || isFinishing) return@launch
                    if (bytes != null) {
                        val decoded = String(bytes, StandardCharsets.UTF_8)
                        val displayName = path?.fileName?.toString()
                            ?: docUri.lastPathSegment?.substringAfterLast('/')
                            ?: getString(R.string.text_editor_untitled)
                        val payload = TextTabTransferPayload(
                            file = path,
                            draftId = if (path == null) UUID.randomUUID().toString() else null,
                            displayName = displayName,
                            mimeType = mime,
                            draftText = decoded,
                            rawBytes = bytes,
                            encoding = StandardCharsets.UTF_8,
                            isTextChanged = false,
                            selectionStart = 0,
                            selectionEnd = 0,
                            scrollY = 0,
                            loadState = TransferredTextLoadState.LOADED
                        )
                        val tid = TextTabTransferStore.putSingle(payload)
                        val retry = DocumentTaskRouter.buildDetachedWindowIntent(
                            context = this@TextEditorActivity,
                            family = DocumentViewerFamily.TEXT,
                            windowId = UUID.randomUUID().toString()
                        ).putExtra(DocumentTaskRouter.EXTRA_TRANSFER_ID, tid)
                        startActivitySafe(retry)
                    }
                } finally {
                    pendingExternalForwards = (pendingExternalForwards - 1).coerceAtLeast(0)
                    if (finishSelf && pendingExternalForwards == 0 &&
                        !isFinishing && !isDestroyed && !this@TextEditorActivity::fragment.isInitialized
                    ) {
                        suppressTransitionAndFinish()
                    }
                }
            }
        }
    }

    private fun suppressTransitionAndFinish() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        if (isTaskRoot) finishAndRemoveTask() else finish()
    }

    companion object {
        private const val MAX_EXTERNAL_FALLBACK_BYTES = 1024 * 1024
    }
}
