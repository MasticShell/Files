/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer

enum class DocumentViewerFamily(val uriHost: String) {
    PDF("pdf"),
    TEXT("text")
}

data class LiveTabRecord(
    val tabId: String,
    val canonicalKey: String,
    val inode: DocumentInode? = null,
    val fallbackStateKey: String? = null,
    val healthy: Boolean = true
)

data class LiveWindowRecord(
    val taskId: Int,
    val windowId: String,
    val family: DocumentViewerFamily,
    val isPrimary: Boolean,
    val activeTabId: String?,
    val tabs: List<LiveTabRecord>,
    val updatedAtMs: Long = 0L
)

data class MultiTabTaskCandidate(
    val taskId: Int,
    val windowId: String,
    val isPrimary: Boolean,
    val hasActivities: Boolean,
    val isRunning: Boolean
)

sealed class MultiTabRouteDecision {
    data class FocusExistingTab(
        val taskId: Int,
        val windowId: String,
        val isPrimary: Boolean,
        val tabId: String,
        val healthy: Boolean
    ) : MultiTabRouteDecision()

    data object OpenInPrimaryWindow : MultiTabRouteDecision()
    data object OpenInNewDetachedWindow : MultiTabRouteDecision()
}

data class TabCloseDescriptor(
    val tabId: String,
    val displayName: String,
    val isModified: Boolean,
    val isWriting: Boolean
)

data class CloseOthersPlan(
    val keepWritingIds: List<String>,
    val otherCleanIds: List<String>,
    val otherDirtyIds: List<String>,
    val otherDirtyNames: List<String>
)

data class RestoreSessionPlan(
    val shouldShowPill: Boolean,
    val validCount: Int,
    val restoredActiveIndex: Int
)

/**
 * Pure-Kotlin multi-tab window state, routing, eviction, and session-restore eligibility logic.
 * Zero android.* imports so every invariant is deterministically unit-tested on JVM.
 */
object DocumentTabLogic {
    const val MAX_TABS_PER_WINDOW = 20
    const val MAX_OPEN_PDF_ENGINES = 2
    const val MAX_RETAINED_CLEAN_TEXT_BUFFERS = 8
    const val WINDOW_ID_PRIMARY = "primary"
    const val DETACHED_URI_SCHEME = "masticshell-window"

    fun buildDetachedWindowUri(family: DocumentViewerFamily, windowId: String): String {
        val cleanId = windowId.trim()
        return "$DETACHED_URI_SCHEME://${family.uriHost}/$cleanId"
    }

    fun parseDetachedWindowId(uriString: String?, family: DocumentViewerFamily): String? {
        if (uriString.isNullOrBlank()) return null
        val prefix = "$DETACHED_URI_SCHEME://${family.uriHost}/"
        if (!uriString.startsWith(prefix, ignoreCase = true)) return null
        val id = uriString.substring(prefix.length).trim()
        if (id.isEmpty() || '/' in id || '?' in id || '#' in id) return null
        return id
    }

    fun decideMultiTabRoute(
        family: DocumentViewerFamily,
        target: DocumentIdentity,
        targetFallbackStateKey: String?,
        isDraft: Boolean,
        openInNewWindow: Boolean,
        candidates: List<MultiTabTaskCandidate>,
        liveWindowsByTaskId: Map<Int, LiveWindowRecord>,
        excludeWindowId: String? = null
    ): MultiTabRouteDecision {
        // Priority 1: global deduplication across ALL live or LMKD-retained windows (Primary + Detached).
        if (!isDraft && target.canonicalKey.isNotBlank()) {
            var unhealthyFallback: MultiTabRouteDecision.FocusExistingTab? = null
            for (cand in candidates) {
                if (!cand.hasActivities) continue
                if (excludeWindowId != null && cand.windowId == excludeWindowId) continue
                val live = liveWindowsByTaskId[cand.taskId] ?: continue
                if (live.family != family) continue
                if (excludeWindowId != null && live.windowId == excludeWindowId) continue
                for (tab in live.tabs) {
                    if (DocumentTaskKeyLogic.matchesIdentity(
                            targetKey = target.canonicalKey,
                            targetInode = target.inode,
                            targetFallbackStateKey = targetFallbackStateKey,
                            existingKey = tab.canonicalKey,
                            existingInode = tab.inode,
                            existingFallbackStateKey = tab.fallbackStateKey
                        )
                    ) {
                        val hit = MultiTabRouteDecision.FocusExistingTab(
                            taskId = cand.taskId,
                            windowId = live.windowId,
                            isPrimary = live.isPrimary,
                            tabId = tab.tabId,
                            healthy = tab.healthy
                        )
                        if (tab.healthy) {
                            return hit
                        } else if (unhealthyFallback == null) {
                            unhealthyFallback = hit
                        }
                    }
                }
            }
            if (unhealthyFallback != null) {
                return unhealthyFallback
            }
        }

        // Priority 2: per-app New Tab vs New Window setting.
        return if (openInNewWindow) {
            MultiTabRouteDecision.OpenInNewDetachedWindow
        } else {
            MultiTabRouteDecision.OpenInPrimaryWindow
        }
    }

    fun computeNextActiveIndexAfterClose(
        size: Int,
        closingIndex: Int,
        currentActiveIndex: Int
    ): Int {
        if (size <= 1) return -1
        if (closingIndex < 0 || closingIndex >= size) {
            return currentActiveIndex.coerceIn(0, size - 1)
        }
        val newSize = size - 1
        return when {
            closingIndex < currentActiveIndex -> (currentActiveIndex - 1).coerceIn(0, newSize - 1)
            closingIndex == currentActiveIndex -> closingIndex.coerceIn(0, newSize - 1)
            else -> currentActiveIndex.coerceIn(0, newSize - 1)
        }
    }

    fun partitionCloseOtherTabs(
        tabs: List<TabCloseDescriptor>,
        keepTabId: String
    ): CloseOthersPlan {
        val keepWriting = mutableListOf<String>()
        val clean = mutableListOf<String>()
        val dirty = mutableListOf<String>()
        val dirtyNames = mutableListOf<String>()
        for (tab in tabs) {
            if (tab.tabId == keepTabId) continue
            when {
                tab.isWriting -> keepWriting += tab.tabId
                tab.isModified -> {
                    dirty += tab.tabId
                    dirtyNames += tab.displayName
                }
                else -> clean += tab.tabId
            }
        }
        return CloseOthersPlan(
            keepWritingIds = keepWriting,
            otherCleanIds = clean,
            otherDirtyIds = dirty,
            otherDirtyNames = dirtyNames
        )
    }

    fun formatWindowRecentsLabel(
        activeFileName: String,
        isActiveModified: Boolean,
        tabCount: Int
    ): String {
        val base = DocumentTaskKeyLogic.formatRecentsLabel(activeFileName, isActiveModified)
        return if (tabCount > 1) "$base (+${tabCount - 1})" else base
    }

    fun evaluateRestoreSession(
        hasAnyViewerTaskInRecents: Boolean,
        validCanonicalKeys: List<String>,
        savedActiveCanonicalKey: String?,
        savedActiveIndex: Int
    ): RestoreSessionPlan {
        val count = validCanonicalKeys.size
        if (hasAnyViewerTaskInRecents || count < 2) {
            return RestoreSessionPlan(
                shouldShowPill = false,
                validCount = count,
                restoredActiveIndex = 0
            )
        }
        val matchedIndex = if (!savedActiveCanonicalKey.isNullOrBlank()) {
            validCanonicalKeys.indexOfFirst { it == savedActiveCanonicalKey }
        } else {
            -1
        }
        val resolvedIndex = if (matchedIndex >= 0) {
            matchedIndex
        } else {
            savedActiveIndex.coerceIn(0, count - 1)
        }
        return RestoreSessionPlan(
            shouldShowPill = true,
            validCount = count,
            restoredActiveIndex = resolvedIndex
        )
    }

    fun selectPdfEnginesToEvict(
        lruKeysOldestFirst: List<String>,
        pinnedKeys: Set<String>,
        maxOpenEngines: Int = MAX_OPEN_PDF_ENGINES
    ): List<String> {
        val limit = maxOf(maxOpenEngines.coerceAtLeast(1), pinnedKeys.size)
        val excess = lruKeysOldestFirst.size - limit
        if (excess <= 0) return emptyList()
        val evict = ArrayList<String>(excess)
        for (key in lruKeysOldestFirst) {
            if (evict.size >= excess) break
            if (key in pinnedKeys) continue
            evict += key
        }
        return evict
    }

    fun selectPdfEnginesToEvict(
        lruKeysOldestFirst: List<String>,
        pinnedKey: String?,
        maxOpenEngines: Int = MAX_OPEN_PDF_ENGINES
    ): List<String> = selectPdfEnginesToEvict(
        lruKeysOldestFirst = lruKeysOldestFirst,
        pinnedKeys = if (pinnedKey != null) setOf(pinnedKey) else emptySet(),
        maxOpenEngines = maxOpenEngines
    )

    fun selectCleanTextBuffersToEvict(
        lruTabIdsOldestFirst: List<String>,
        activeTabId: String?,
        dirtyTabIds: Set<String>,
        maxRetainedClean: Int = MAX_RETAINED_CLEAN_TEXT_BUFFERS
    ): Set<String> {
        val limit = maxRetainedClean.coerceAtLeast(1)
        val cleanAll = lruTabIdsOldestFirst.filter { it !in dirtyTabIds }
        val excess = cleanAll.size - limit
        if (excess <= 0) return emptySet()
        val evicted = LinkedHashSet<String>(excess)
        for (id in cleanAll) {
            if (evicted.size >= excess) break
            if (id == activeTabId) continue
            evicted += id
        }
        return evicted
    }
}
