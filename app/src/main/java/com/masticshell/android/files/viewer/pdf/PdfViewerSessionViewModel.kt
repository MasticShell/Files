/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.net.Uri
import androidx.lifecycle.ViewModel
import com.masticshell.android.files.viewer.DocumentIdentity
import com.masticshell.android.files.viewer.DocumentTabLogic
import kotlinx.coroutines.Job
import java.util.UUID

class PdfTabState(
    val tabId: String = UUID.randomUUID().toString(),
    var uri: Uri,
    var displayName: String,
    var displayPath: String?,
    var fileSize: Long,
    var fallbackStateKey: String?,
    var identity: DocumentIdentity
) {
    var loadedSource: LoadedPdfSource? = null
    var cachedFilePathHint: String? = null
    var stateKey: String? = null
    var supersedeStateKey: String? = null
    var viewport: PdfViewportSnapshot? = null
    var unlockedPassword: String? = null

    var displayMode: PdfDisplayMode = PdfDisplayMode.VERTICAL_CONTINUOUS
    var coverPage: Boolean = false
    var currentPageIndex: Int = 0
    var pageCount: Int = 0
    var hasCompletedInitialOpen: Boolean = false

    var isLoading: Boolean = false
    var downloadBytesRead: Long = 0L
    var downloadTotalBytes: Long = -1L

    var isHealthy: Boolean = true
    var isPermissionError: Boolean = false
    var errorMessage: String? = null
    var canOpenWithOnError: Boolean = true

    var awaitingPassword: Boolean = false
    var wrongPasswordLastAttempt: Boolean = false

    var loadGen: Int = 0
    var loadJob: Job? = null
    var openJob: Job? = null

    fun cancelAsyncJobs() {
        ++loadGen
        loadJob?.cancel()
        loadJob = null
        openJob?.cancel()
        openJob = null
        isLoading = false
    }

    fun closeResources(windowId: String, releaseCachedSource: Boolean) {
        cancelAsyncJobs()
        PdfEnginePool.closeTab(windowId, tabId)
        if (releaseCachedSource) {
            try { loadedSource?.close() } catch (_: Throwable) {}
        }
        loadedSource = null
        unlockedPassword = null
        awaitingPassword = false
        wrongPasswordLastAttempt = false
    }
}

/**
 * Pure androidx.lifecycle.ViewModel scoped to PdfViewerActivity / PdfDetachedViewerActivity.
 * Survives configuration changes (Dark Mode, fontScale, locale) without touching AppProvider.
 */
class PdfViewerSessionViewModel : ViewModel() {
    var windowId: String = DocumentTabLogic.WINDOW_ID_PRIMARY
    var isDetached: Boolean = false
    var initialized: Boolean = false
    var pendingSaveAsTabId: String? = null
    var preserveCachedFilesOnClear: Boolean = false

    val tabs: MutableList<PdfTabState> = mutableListOf()
    var activeTabId: String? = null

    fun activeTab(): PdfTabState? =
        activeTabId?.let { id -> tabs.firstOrNull { it.tabId == id } } ?: tabs.firstOrNull()

    fun findTab(tabId: String?): PdfTabState? =
        if (tabId == null) null else tabs.firstOrNull { it.tabId == tabId }

    fun activeIndex(): Int {
        val id = activeTabId ?: return if (tabs.isEmpty()) -1 else 0
        val idx = tabs.indexOfFirst { it.tabId == id }
        return if (idx >= 0) idx else if (tabs.isEmpty()) -1 else 0
    }

    override fun onCleared() {
        val wid = windowId
        val releaseFiles = !preserveCachedFilesOnClear
        for (tab in tabs) {
            tab.closeResources(wid, releaseCachedSource = releaseFiles)
        }
        tabs.clear()
        PdfEnginePool.closeWindow(wid)
        super.onCleared()
    }
}
