/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentTabLogicTest {

    @Test
    fun detachedWindowUri_buildsAndParsesPerFamilyStrictly() {
        val pdfUri = DocumentTabLogic.buildDetachedWindowUri(DocumentViewerFamily.PDF, "win-123")
        val textUri = DocumentTabLogic.buildDetachedWindowUri(DocumentViewerFamily.TEXT, "win-456")

        assertEquals("masticshell-window://pdf/win-123", pdfUri)
        assertEquals("masticshell-window://text/win-456", textUri)
        assertEquals("win-123", DocumentTabLogic.parseDetachedWindowId(pdfUri, DocumentViewerFamily.PDF))
        assertEquals("win-456", DocumentTabLogic.parseDetachedWindowId(textUri, DocumentViewerFamily.TEXT))
        assertNull(DocumentTabLogic.parseDetachedWindowId(pdfUri, DocumentViewerFamily.TEXT))
        assertNull(DocumentTabLogic.parseDetachedWindowId("content://example/file", DocumentViewerFamily.PDF))
        assertNull(DocumentTabLogic.parseDetachedWindowId("masticshell-window://pdf/", DocumentViewerFamily.PDF))
    }

    @Test
    fun decideMultiTabRoute_deduplicatesGloballyAcrossPrimaryAndDetachedWindowsEvenInNewWindowMode() {
        val docA = DocumentIdentity("local:/storage/emulated/0/a.pdf", "/storage/emulated/0/a.pdf", DocumentInode(1, 10))
        val docB = DocumentIdentity("local:/storage/emulated/0/b.pdf", "/storage/emulated/0/b.pdf", DocumentInode(1, 20))
        val docC = DocumentIdentity("local:/storage/emulated/0/c.pdf", "/storage/emulated/0/c.pdf", DocumentInode(1, 30))

        val candidates = listOf(
            MultiTabTaskCandidate(taskId = 10, windowId = "primary", isPrimary = true, hasActivities = true, isRunning = true),
            MultiTabTaskCandidate(taskId = 11, windowId = "det-1", isPrimary = false, hasActivities = true, isRunning = false) // LMKD-retained!
        )
        val live = mapOf(
            10 to LiveWindowRecord(
                taskId = 10,
                windowId = "primary",
                family = DocumentViewerFamily.PDF,
                isPrimary = true,
                activeTabId = "tab-a",
                tabs = listOf(
                    LiveTabRecord("tab-a", docA.canonicalKey, docA.inode, healthy = true)
                )
            ),
            11 to LiveWindowRecord(
                taskId = 11,
                windowId = "det-1",
                family = DocumentViewerFamily.PDF,
                isPrimary = false,
                activeTabId = "tab-b",
                tabs = listOf(
                    LiveTabRecord("tab-b", docB.canonicalKey, docB.inode, healthy = true)
                )
            )
        )

        // Reopening B while openInNewWindow=true MUST still focus detached window det-1 (LMKD-retained is still valid!)
        val hitDetached = DocumentTabLogic.decideMultiTabRoute(
            family = DocumentViewerFamily.PDF,
            target = docB,
            targetFallbackStateKey = null,
            isDraft = false,
            openInNewWindow = true,
            candidates = candidates,
            liveWindowsByTaskId = live
        )
        assertEquals(
            MultiTabRouteDecision.FocusExistingTab(11, "det-1", isPrimary = false, tabId = "tab-b", healthy = true),
            hitDetached
        )

        // Opening new doc C with openInNewWindow=false routes to Primary
        val newTabMode = DocumentTabLogic.decideMultiTabRoute(
            family = DocumentViewerFamily.PDF,
            target = docC,
            targetFallbackStateKey = null,
            isDraft = false,
            openInNewWindow = false,
            candidates = candidates,
            liveWindowsByTaskId = live
        )
        assertEquals(MultiTabRouteDecision.OpenInPrimaryWindow, newTabMode)

        // Opening new doc C with openInNewWindow=true routes to New Detached
        val newWinMode = DocumentTabLogic.decideMultiTabRoute(
            family = DocumentViewerFamily.PDF,
            target = docC,
            targetFallbackStateKey = null,
            isDraft = false,
            openInNewWindow = true,
            candidates = candidates,
            liveWindowsByTaskId = live
        )
        assertEquals(MultiTabRouteDecision.OpenInNewDetachedWindow, newWinMode)
    }

    @Test
    fun decideMultiTabRoute_routesUnhealthyTabForInPlaceRetryAndPrefersHealthyOverUnhealthy() {
        val doc = DocumentIdentity("local:/storage/emulated/0/x.pdf", "/storage/emulated/0/x.pdf")
        val candidates = listOf(
            MultiTabTaskCandidate(taskId = 20, windowId = "primary", isPrimary = true, hasActivities = true, isRunning = true),
            MultiTabTaskCandidate(taskId = 21, windowId = "det-2", isPrimary = false, hasActivities = true, isRunning = true)
        )
        val unhealthyOnly = mapOf(
            20 to LiveWindowRecord(
                taskId = 20,
                windowId = "primary",
                family = DocumentViewerFamily.PDF,
                isPrimary = true,
                activeTabId = "tab-err",
                tabs = listOf(LiveTabRecord("tab-err", doc.canonicalKey, healthy = false))
            )
        )
        val decisionErr = DocumentTabLogic.decideMultiTabRoute(
            family = DocumentViewerFamily.PDF,
            target = doc,
            targetFallbackStateKey = null,
            isDraft = false,
            openInNewWindow = false,
            candidates = candidates,
            liveWindowsByTaskId = unhealthyOnly
        )
        assertEquals(
            MultiTabRouteDecision.FocusExistingTab(20, "primary", isPrimary = true, tabId = "tab-err", healthy = false),
            decisionErr
        )

        val both = unhealthyOnly + (
            21 to LiveWindowRecord(
                taskId = 21,
                windowId = "det-2",
                family = DocumentViewerFamily.PDF,
                isPrimary = false,
                activeTabId = "tab-ok",
                tabs = listOf(LiveTabRecord("tab-ok", doc.canonicalKey, healthy = true))
            )
        )
        val decisionHealthy = DocumentTabLogic.decideMultiTabRoute(
            family = DocumentViewerFamily.PDF,
            target = doc,
            targetFallbackStateKey = null,
            isDraft = false,
            openInNewWindow = false,
            candidates = candidates,
            liveWindowsByTaskId = both
        )
        assertEquals(
            MultiTabRouteDecision.FocusExistingTab(21, "det-2", isPrimary = false, tabId = "tab-ok", healthy = true),
            decisionHealthy
        )
    }

    @Test
    fun decideMultiTabRoute_respectsExcludeWindowIdAndDraftsNeverDeduplicate() {
        val doc = DocumentIdentity("local:/storage/emulated/0/a.txt", "/storage/emulated/0/a.txt")
        val candidates = listOf(
            MultiTabTaskCandidate(taskId = 30, windowId = "primary", isPrimary = true, hasActivities = true, isRunning = true)
        )
        val live = mapOf(
            30 to LiveWindowRecord(
                taskId = 30,
                windowId = "primary",
                family = DocumentViewerFamily.TEXT,
                isPrimary = true,
                activeTabId = "t1",
                tabs = listOf(LiveTabRecord("t1", doc.canonicalKey, healthy = true))
            )
        )
        // Excluding primary allows Primary itself to inspect only detached windows
        val excluded = DocumentTabLogic.decideMultiTabRoute(
            family = DocumentViewerFamily.TEXT,
            target = doc,
            targetFallbackStateKey = null,
            isDraft = false,
            openInNewWindow = true,
            candidates = candidates,
            liveWindowsByTaskId = live,
            excludeWindowId = "primary"
        )
        assertEquals(MultiTabRouteDecision.OpenInNewDetachedWindow, excluded)

        // Blank drafts follow openInNewWindow directly
        val draftTab = DocumentTabLogic.decideMultiTabRoute(
            family = DocumentViewerFamily.TEXT,
            target = DocumentIdentity("draft:u1", null),
            targetFallbackStateKey = null,
            isDraft = true,
            openInNewWindow = false,
            candidates = candidates,
            liveWindowsByTaskId = live
        )
        assertEquals(MultiTabRouteDecision.OpenInPrimaryWindow, draftTab)
    }

    @Test
    fun computeNextActiveIndexAfterClose_clampsAndShiftsCorrectly() {
        assertEquals(-1, DocumentTabLogic.computeNextActiveIndexAfterClose(size = 1, closingIndex = 0, currentActiveIndex = 0))
        // Closing active tab at end -> moves to new last index
        assertEquals(1, DocumentTabLogic.computeNextActiveIndexAfterClose(size = 3, closingIndex = 2, currentActiveIndex = 2))
        // Closing active middle tab -> keeps same index (now right neighbor)
        assertEquals(1, DocumentTabLogic.computeNextActiveIndexAfterClose(size = 3, closingIndex = 1, currentActiveIndex = 1))
        // Closing inactive tab BEFORE active -> active shifts left by 1
        assertEquals(1, DocumentTabLogic.computeNextActiveIndexAfterClose(size = 3, closingIndex = 0, currentActiveIndex = 2))
        // Closing inactive tab AFTER active -> active stays unchanged
        assertEquals(0, DocumentTabLogic.computeNextActiveIndexAfterClose(size = 3, closingIndex = 2, currentActiveIndex = 0))
    }

    @Test
    fun partitionCloseOtherTabs_separatesWritingCleanAndDirtySafely() {
        val tabs = listOf(
            TabCloseDescriptor("t0", "keep.txt", isModified = true, isWriting = false),
            TabCloseDescriptor("t1", "clean1.txt", isModified = false, isWriting = false),
            TabCloseDescriptor("t2", "dirty1.txt", isModified = true, isWriting = false),
            TabCloseDescriptor("t3", "saving.txt", isModified = true, isWriting = true),
            TabCloseDescriptor("t4", "clean2.txt", isModified = false, isWriting = false)
        )
        val plan = DocumentTabLogic.partitionCloseOtherTabs(tabs, keepTabId = "t0")
        assertEquals(listOf("t3"), plan.keepWritingIds)
        assertEquals(listOf("t1", "t4"), plan.otherCleanIds)
        assertEquals(listOf("t2"), plan.otherDirtyIds)
        assertEquals(listOf("dirty1.txt"), plan.otherDirtyNames)
    }

    @Test
    fun formatWindowRecentsLabel_formatsSingleAndMultiTabWithDirtyPrefix() {
        assertEquals("notes.txt", DocumentTabLogic.formatWindowRecentsLabel("notes.txt", false, 1))
        assertEquals("*notes.txt", DocumentTabLogic.formatWindowRecentsLabel("notes.txt", true, 1))
        assertEquals("notes.txt (+2)", DocumentTabLogic.formatWindowRecentsLabel("notes.txt", false, 3))
        assertEquals("*notes.txt (+2)", DocumentTabLogic.formatWindowRecentsLabel("notes.txt", true, 3))
    }

    @Test
    fun evaluateRestoreSession_requiresNoLiveTaskAndAtLeastTwoValidEntriesAndPreservesActiveFile() {
        // Live task exists -> never show pill
        val liveExists = DocumentTabLogic.evaluateRestoreSession(
            hasAnyViewerTaskInRecents = true,
            validCanonicalKeys = listOf("local:/a.pdf", "local:/b.pdf"),
            savedActiveCanonicalKey = "local:/b.pdf",
            savedActiveIndex = 1
        )
        assertFalse(liveExists.shouldShowPill)

        // Only 1 valid file left after filtering deleted/drafts -> never show pill
        val onlyOne = DocumentTabLogic.evaluateRestoreSession(
            hasAnyViewerTaskInRecents = false,
            validCanonicalKeys = listOf("local:/a.pdf"),
            savedActiveCanonicalKey = "local:/a.pdf",
            savedActiveIndex = 0
        )
        assertFalse(onlyOne.shouldShowPill)

        // 2 valid files left after first file was deleted -> active file shifted from index 2 to index 1
        val shifted = DocumentTabLogic.evaluateRestoreSession(
            hasAnyViewerTaskInRecents = false,
            validCanonicalKeys = listOf("local:/b.txt", "local:/c.txt"),
            savedActiveCanonicalKey = "local:/c.txt",
            savedActiveIndex = 2
        )
        assertTrue(shifted.shouldShowPill)
        assertEquals(2, shifted.validCount)
        assertEquals(1, shifted.restoredActiveIndex)

        // Active file was deleted -> clamps savedActiveIndex safely
        val deletedActive = DocumentTabLogic.evaluateRestoreSession(
            hasAnyViewerTaskInRecents = false,
            validCanonicalKeys = listOf("local:/a.txt", "local:/b.txt"),
            savedActiveCanonicalKey = "local:/deleted.txt",
            savedActiveIndex = 5
        )
        assertTrue(deletedActive.shouldShowPill)
        assertEquals(1, deletedActive.restoredActiveIndex)
    }

    @Test
    fun selectPdfEnginesToEvict_enforcesGlobalCapOfTwoWhileProtectingPinnedActiveEngine() {
        val toEvict = DocumentTabLogic.selectPdfEnginesToEvict(
            lruKeysOldestFirst = listOf("primary:t1", "det1:t2", "primary:t3"),
            pinnedKey = "primary:t1",
            maxOpenEngines = 2
        )
        // Must skip pinned primary:t1 and evict next oldest det1:t2
        assertEquals(listOf("det1:t2"), toEvict)

        val noEvict = DocumentTabLogic.selectPdfEnginesToEvict(
            lruKeysOldestFirst = listOf("primary:t1", "primary:t2"),
            pinnedKey = "primary:t2",
            maxOpenEngines = 2
        )
        assertTrue(noEvict.isEmpty())

        // Split-screen: two visible windows pin two active engines; opening a 3rd tab in Window B
        // evicts Window B's inactive tab and NEVER evicts Window A's visible active engine!
        val splitEvict = DocumentTabLogic.selectPdfEnginesToEvict(
            lruKeysOldestFirst = listOf("primary:a1", "det1:b1", "det1:b2"),
            pinnedKeys = setOf("primary:a1", "det1:b2"),
            maxOpenEngines = 2
        )
        assertEquals(listOf("det1:b1"), splitEvict)

        // 3 simultaneous visible freeform windows -> effective cap expands to protect all 3 active engines
        val threeVisible = DocumentTabLogic.selectPdfEnginesToEvict(
            lruKeysOldestFirst = listOf("primary:a1", "det1:b1", "det2:c1"),
            pinnedKeys = setOf("primary:a1", "det1:b1", "det2:c1"),
            maxOpenEngines = 2
        )
        assertTrue(threeVisible.isEmpty())
    }

    @Test
    fun selectCleanTextBuffersToEvict_onlyEvictsOldestCleanInactiveTabsBeyondCap() {
        val lru = (1..12).map { "t$it" }
        val dirty = setOf("t1", "t3")
        val evicted = DocumentTabLogic.selectCleanTextBuffersToEvict(
            lruTabIdsOldestFirst = lru,
            activeTabId = "t2",
            dirtyTabIds = dirty,
            maxRetainedClean = 8
        )
        // Clean inactive tabs: t4..t12 (9 tabs) + t2 active clean -> 10 clean total -> must evict oldest 2 clean inactive: t4, t5
        assertEquals(setOf("t4", "t5"), evicted)
        assertFalse("t1" in evicted)
        assertFalse("t2" in evicted)
        assertFalse("t3" in evicted)
    }
}
