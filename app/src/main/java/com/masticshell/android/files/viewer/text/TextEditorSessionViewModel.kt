/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.masticshell.android.files.file.fileProviderUri
import com.masticshell.android.files.filejob.FileJobService
import com.masticshell.android.files.provider.common.readAllBytes
import com.masticshell.android.files.provider.common.size
import com.masticshell.android.files.provider.linux.isLinuxPath
import com.masticshell.android.files.util.ActionState
import com.masticshell.android.files.util.DataState
import com.masticshell.android.files.util.isReady
import com.masticshell.android.files.viewer.DocumentIdentity
import com.masticshell.android.files.viewer.DocumentTabLogic
import com.masticshell.android.files.viewer.DocumentTaskRouter
import com.masticshell.android.files.viewer.DocumentViewerFamily
import com.masticshell.android.files.viewer.LiveTabRecord
import com.masticshell.android.files.viewer.LiveWindowRecord
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.UUID

class TextBytesPayload(
    val bytes: ByteArray,
    val predecodedText: String? = null,
    val predecodedEncoding: Charset? = null
)

class TextTabState(
    val tabId: String = UUID.randomUUID().toString(),
    var file: Path?,
    var draftId: String?,
    var displayName: String,
    var mimeType: String?,
    var identity: DocumentIdentity
) {
    var bytesPayload: TextBytesPayload? = if (file == null) {
        TextBytesPayload(ByteArray(0), "", StandardCharsets.UTF_8)
    } else {
        null
    }
    var encoding: Charset = StandardCharsets.UTF_8
    var textState: DataState<String> = if (file == null) {
        DataState.Success("")
    } else {
        DataState.Loading()
    }
    var draftText: String = ""
    var isTextChanged: Boolean = false
    var selectionStart: Int = 0
    var selectionEnd: Int = 0
    var scrollY: Int = 0
    var writeFileState: ActionState<Pair<Path, String>, Unit> = ActionState.Ready()
    var pendingCloseAfterSave: Boolean = false
    var pendingSaveAsConflictsToClose: List<Pair<String, String>> = emptyList()
    var evictedCleanBuffer: Boolean = false
    var contentRevision: Long = 0L
    var loadJob: Job? = null

    fun cancelLoadJob() {
        loadJob?.cancel()
        loadJob = null
    }
}

data class TextTabWriteCompletion(
    val tabId: String,
    val savedPath: Path,
    val savedText: String,
    val savedEncoding: Charset,
    val successful: Boolean,
    val conflictsToClose: List<Pair<String, String>>
)

/**
 * Multi-tab ViewModel scoped to TextEditorActivity / TextEditorDetachedActivity.
 * Strictly isolates load jobs, write jobs, encoding, cursor, scroll, and dirty state per tabId,
 * and caps retained clean byte buffers to [DocumentTabLogic.MAX_RETAINED_CLEAN_TEXT_BUFFERS] (8).
 */
class TextEditorSessionViewModel : ViewModel() {
    var windowId: String = DocumentTabLogic.WINDOW_ID_PRIMARY
    var isDetached: Boolean = false
    var initialized: Boolean = false
    var hostTaskId: Int = -1
    var pendingSaveAsTabId: String? = null
    var pendingSaveAsCloseAfterSave: Boolean = false

    val tabs: MutableList<TextTabState> = mutableListOf()
    private val lruOrder: MutableList<String> = mutableListOf()
    var activeTabId: String? = null

    private val _stateVersion = MutableStateFlow(0L)
    val stateVersion = _stateVersion.asStateFlow()

    private val _writeCompletions = Channel<TextTabWriteCompletion>(Channel.UNLIMITED)
    val writeCompletions = _writeCompletions.receiveAsFlow()

    fun notifyChanged() {
        _stateVersion.value = _stateVersion.value + 1L
    }

    fun activeTab(): TextTabState? =
        activeTabId?.let { id -> tabs.firstOrNull { it.tabId == id } } ?: tabs.firstOrNull()

    fun findTab(tabId: String?): TextTabState? =
        if (tabId == null) null else tabs.firstOrNull { it.tabId == tabId }

    fun activeIndex(): Int {
        val id = activeTabId ?: return if (tabs.isEmpty()) -1 else 0
        val idx = tabs.indexOfFirst { it.tabId == id }
        return if (idx >= 0) idx else if (tabs.isEmpty()) -1 else 0
    }

    fun hasAnyDirtyTab(): Boolean = tabs.any { it.isTextChanged }

    fun touchTabLru(tabId: String) {
        lruOrder.remove(tabId)
        lruOrder.add(tabId)
        enforceCleanBufferCap()
    }

    fun removeTabFromLru(tabId: String) {
        lruOrder.remove(tabId)
    }

    private fun enforceCleanBufferCap() {
        val dirtyIds = tabs.asSequence().filter { it.isTextChanged }.map { it.tabId }.toSet()
        // Only count file-backed tabs that still hold a decoded buffer in RAM (exclude blank drafts & already evicted).
        val loadedFileLru = lruOrder.filter { id ->
            val t = findTab(id)
            t != null && t.file != null && t.bytesPayload != null
        }
        val toEvict = DocumentTabLogic.selectCleanTextBuffersToEvict(
            lruTabIdsOldestFirst = loadedFileLru,
            activeTabId = activeTabId,
            dirtyTabIds = dirtyIds,
            maxRetainedClean = DocumentTabLogic.MAX_RETAINED_CLEAN_TEXT_BUFFERS
        )
        for (id in toEvict) {
            val tab = findTab(id) ?: continue
            if (tab.file != null && !tab.isTextChanged && tab.writeFileState.isReady && tab.bytesPayload != null) {
                tab.bytesPayload = null
                tab.draftText = ""
                tab.textState = DataState.Loading()
                tab.evictedCleanBuffer = true
                tab.contentRevision++
                lruOrder.remove(id)
            }
        }
    }

    fun ensureTabLoaded(tab: TextTabState, forceReload: Boolean = false) {
        val file = tab.file ?: return
        if (!forceReload && !tab.evictedCleanBuffer &&
            (tab.textState is DataState.Success || tab.loadJob?.isActive == true)
        ) {
            return
        }
        tab.cancelLoadJob()
        tab.evictedCleanBuffer = false
        tab.textState = DataState.Loading()
        notifyChanged()

        val targetId = tab.tabId
        val targetEncoding = tab.encoding
        tab.loadJob = viewModelScope.launch {
            try {
                val bytes = runInterruptible(Dispatchers.IO) {
                    val size = file.size()
                    if (size > MAX_FILE_SIZE) {
                        throw IOException("File size $size is too large")
                    }
                    file.readAllBytes()
                }
                currentCoroutineContext().ensureActive()
                val decoded = withContext(Dispatchers.Default) {
                    String(bytes, targetEncoding)
                }
                currentCoroutineContext().ensureActive()
                val current = findTab(targetId) ?: return@launch
                current.bytesPayload = TextBytesPayload(bytes, decoded, targetEncoding)
                current.draftText = decoded
                current.isTextChanged = false
                current.textState = DataState.Success(decoded)
                current.contentRevision++
                current.loadJob = null
                touchTabLru(targetId)
                notifyChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val current = findTab(targetId) ?: return@launch
                current.textState = DataState.Error(null, e)
                current.contentRevision++
                current.loadJob = null
                notifyChanged()
            }
        }
    }

    fun changeEncoding(tab: TextTabState, newCharset: Charset) {
        if (!tab.writeFileState.isReady) return
        if (tab.encoding == newCharset) return
        tab.encoding = newCharset
        // If tab has unsaved edits, preserve draftText in-place without bouncing through Loading!
        if (tab.isTextChanged) {
            notifyChanged()
            return
        }
        val payload = tab.bytesPayload
        if (payload == null) {
            if (tab.file != null) {
                ensureTabLoaded(tab, forceReload = true)
            } else {
                notifyChanged()
            }
            return
        }
        if (payload.predecodedText != null && payload.predecodedEncoding == newCharset) {
            tab.draftText = payload.predecodedText
            tab.textState = DataState.Success(payload.predecodedText)
            tab.contentRevision++
            notifyChanged()
            return
        }
        tab.cancelLoadJob()
        tab.textState = DataState.Loading()
        notifyChanged()
        val targetId = tab.tabId
        tab.loadJob = viewModelScope.launch {
            try {
                val decoded = withContext(Dispatchers.Default) {
                    String(payload.bytes, newCharset)
                }
                currentCoroutineContext().ensureActive()
                val current = findTab(targetId) ?: return@launch
                current.bytesPayload = TextBytesPayload(payload.bytes, decoded, newCharset)
                current.draftText = decoded
                current.textState = DataState.Success(decoded)
                current.contentRevision++
                current.loadJob = null
                notifyChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val current = findTab(targetId) ?: return@launch
                current.textState = DataState.Error(null, e)
                current.contentRevision++
                current.loadJob = null
                notifyChanged()
            }
        }
    }

    fun writeTab(
        tab: TextTabState,
        targetPath: Path,
        text: String,
        context: Context,
        conflictsToClose: List<Pair<String, String>> = emptyList()
    ) {
        if (!tab.writeFileState.isReady) return
        if (tab.textState !is DataState.Success) return
        val targetId = tab.tabId
        val argument = targetPath to text
        val usedEncoding = tab.encoding
        tab.writeFileState = ActionState.Running(argument)
        tab.pendingSaveAsConflictsToClose = conflictsToClose
        notifyChanged()

        val appCtx = context.applicationContext ?: context
        viewModelScope.launch {
            val bytes = withContext(Dispatchers.Default) {
                text.toByteArray(usedEncoding)
            }
            FileJobService.write(targetPath, bytes, appCtx) { successful ->
                val current = findTab(targetId)
                if (current != null) {
                    if (successful) {
                        current.cancelLoadJob()
                        current.file = targetPath
                        current.draftId = null
                        current.displayName = targetPath.fileName?.toString()?.takeIf { it.isNotBlank() }
                            ?: current.displayName
                        current.identity = computeSavedPathIdentity(appCtx, targetPath)
                        current.bytesPayload = TextBytesPayload(bytes, text, usedEncoding)
                        current.textState = DataState.Success(text)
                        current.evictedCleanBuffer = false
                        refreshLiveWindowInRouter()
                    }
                    val conflicts = current.pendingSaveAsConflictsToClose
                    current.pendingSaveAsConflictsToClose = emptyList()
                    current.writeFileState = ActionState.Ready()
                    notifyChanged()
                    _writeCompletions.trySend(
                        TextTabWriteCompletion(
                            tabId = targetId,
                            savedPath = targetPath,
                            savedText = text,
                            savedEncoding = usedEncoding,
                            successful = successful,
                            conflictsToClose = if (successful) conflicts else emptyList()
                        )
                    )
                }
            }
        }
    }

    private fun computeSavedPathIdentity(context: Context, path: Path): DocumentIdentity {
        val displayPath = if (path.isLinuxPath) path.toFile().absolutePath else null
        val providerUri = if (!path.isLinuxPath) {
            runCatching { path.fileProviderUri }.getOrNull()
        } else {
            null
        }
        val pathUriStr = runCatching { path.toUri().toString() }.getOrElse { path.toString() }
        return DocumentTaskRouter.computeIdentity(
            context = context,
            uri = providerUri,
            displayPath = displayPath,
            extraPathUri = pathUriStr
        )
    }

    private fun refreshLiveWindowInRouter() {
        val tid = hostTaskId
        if (tid < 0) return
        val liveTabs = tabs.mapNotNull { tab ->
            val key = tab.identity.canonicalKey
            if (key.isBlank()) null
            else LiveTabRecord(
                tabId = tab.tabId,
                canonicalKey = key,
                inode = tab.identity.inode,
                fallbackStateKey = null,
                healthy = tab.textState !is DataState.Error
            )
        }
        if (liveTabs.isNotEmpty()) {
            DocumentTaskRouter.registerMainLiveWindow(
                LiveWindowRecord(
                    taskId = tid,
                    windowId = windowId,
                    family = DocumentViewerFamily.TEXT,
                    isPrimary = !isDetached,
                    activeTabId = activeTabId,
                    tabs = liveTabs,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    override fun onCleared() {
        for (tab in tabs) {
            tab.cancelLoadJob()
        }
        tabs.clear()
        lruOrder.clear()
        super.onCleared()
    }

    companion object {
        private const val MAX_FILE_SIZE = 1024L * 1024L
    }
}
