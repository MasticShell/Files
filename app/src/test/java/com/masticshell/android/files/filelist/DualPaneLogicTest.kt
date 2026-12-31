/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import com.masticshell.android.files.filelist.DesktopInteractionLogic.DragSourceItem
import com.masticshell.android.files.filelist.DualPaneLogic.CrossPaneTransferRejection
import com.masticshell.android.files.filelist.DualPaneLogic.PaneId
import com.masticshell.android.files.filelist.DualPaneLogic.PhoneDualPaneLayout
import com.masticshell.android.files.filelist.DualPaneLogic.ResolvedSplitMode
import com.masticshell.android.files.filelist.DualPaneLogic.TransferArrowDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualPaneLogicTest {

    @Test
    fun paneIdOppositeFlipsSymmetrically() {
        assertEquals(PaneId.SECONDARY, PaneId.PRIMARY.opposite())
        assertEquals(PaneId.PRIMARY, PaneId.SECONDARY.opposite())
    }

    @Test
    fun resolveSplitModeHandlesSinglePortraitLandscapeTabletAnd600dp() {
        // Disabled -> always SINGLE
        assertEquals(
            ResolvedSplitMode.SINGLE,
            DualPaneLogic.resolveSplitMode(
                isDualPaneEnabled = false,
                isDesktopSplitLayout = true,
                screenWidthDp = 1280,
                isLandscape = true,
                phonePortraitLayout = PhoneDualPaneLayout.SPLIT_VERTICAL
            )
        )
        // Phone portrait default -> SPLIT_VERTICAL
        assertEquals(
            ResolvedSplitMode.SPLIT_VERTICAL,
            DualPaneLogic.resolveSplitMode(
                isDualPaneEnabled = true,
                isDesktopSplitLayout = false,
                screenWidthDp = 360,
                isLandscape = false,
                phonePortraitLayout = PhoneDualPaneLayout.SPLIT_VERTICAL
            )
        )
        // Phone portrait Solid Explorer toggle -> SINGLE_SWITCH
        assertEquals(
            ResolvedSplitMode.SINGLE_SWITCH,
            DualPaneLogic.resolveSplitMode(
                isDualPaneEnabled = true,
                isDesktopSplitLayout = false,
                screenWidthDp = 360,
                isLandscape = false,
                phonePortraitLayout = PhoneDualPaneLayout.SINGLE_SWITCH
            )
        )
        // Phone landscape -> SPLIT_HORIZONTAL even when portrait layout is SINGLE_SWITCH
        assertEquals(
            ResolvedSplitMode.SPLIT_HORIZONTAL,
            DualPaneLogic.resolveSplitMode(
                isDualPaneEnabled = true,
                isDesktopSplitLayout = false,
                screenWidthDp = 640,
                isLandscape = true,
                phonePortraitLayout = PhoneDualPaneLayout.SINGLE_SWITCH
            )
        )
        // 600dp foldable / small tablet portrait -> SPLIT_HORIZONTAL
        assertEquals(
            ResolvedSplitMode.SPLIT_HORIZONTAL,
            DualPaneLogic.resolveSplitMode(
                isDualPaneEnabled = true,
                isDesktopSplitLayout = false,
                screenWidthDp = 600,
                isLandscape = false,
                phonePortraitLayout = PhoneDualPaneLayout.SPLIT_VERTICAL
            )
        )
        // 720dp+ desktop/tablet -> SPLIT_HORIZONTAL
        assertEquals(
            ResolvedSplitMode.SPLIT_HORIZONTAL,
            DualPaneLogic.resolveSplitMode(
                isDualPaneEnabled = true,
                isDesktopSplitLayout = true,
                screenWidthDp = 720,
                isLandscape = false,
                phonePortraitLayout = PhoneDualPaneLayout.SINGLE_SWITCH
            )
        )
    }

    @Test
    fun splitRatioClampAndPixelSizesProtectNarrowBounds() {
        assertEquals(0.25f, DualPaneLogic.clampSplitRatio(-1f), 0.0001f)
        assertEquals(0.75f, DualPaneLogic.clampSplitRatio(2f), 0.0001f)
        assertEquals(0.5f, DualPaneLogic.clampSplitRatio(Float.NaN), 0.0001f)
        assertEquals(0.6f, DualPaneLogic.clampSplitRatio(0.6f), 0.0001f)

        // Standard 1000px with 44px divider at 50/50
        val (p1, p2) = DualPaneLogic.computeSplitSizesPx(1000, 44, 0.5f, 180)
        assertEquals(478, p1)
        assertEquals(478, p2)
        assertEquals(956, p1 + p2)

        // Extreme drag clamped to minPanePx = 180
        val (clamped1, clamped2) = DualPaneLogic.computeSplitSizesPx(500, 44, 0.1f, 180)
        assertEquals(180, clamped1)
        assertEquals(276, clamped2)

        // Ultra narrow (total available < 2 * minPanePx) falls back cleanly to 50/50 without negative sizes
        val (narrow1, narrow2) = DualPaneLogic.computeSplitSizesPx(340, 44, 0.75f, 180)
        assertEquals(148, narrow1)
        assertEquals(148, narrow2)

        // Zero / negative bounds never throw
        assertEquals(0 to 0, DualPaneLogic.computeSplitSizesPx(0, 44, 0.5f, 180))
        assertEquals(0 to 0, DualPaneLogic.computeSplitSizesPx(30, 44, 0.5f, 180))
    }

    @Test
    fun smartTransferSourceResolvesActiveOrOppositeWithSelection() {
        // Active has selection -> Active -> Opposite
        val activeSelected = DualPaneLogic.resolveTransferDirection(
            activePane = PaneId.PRIMARY,
            primarySelectedCount = 2,
            secondarySelectedCount = 0
        )
        assertEquals(PaneId.PRIMARY, activeSelected.sourcePane)
        assertEquals(PaneId.SECONDARY, activeSelected.targetPane)
        assertEquals(2, activeSelected.selectedCount)

        // User selected in PRIMARY, then tapped SECONDARY to browse destination -> PRIMARY -> SECONDARY!
        val browsedTarget = DualPaneLogic.resolveTransferDirection(
            activePane = PaneId.SECONDARY,
            primarySelectedCount = 3,
            secondarySelectedCount = 0
        )
        assertEquals(PaneId.PRIMARY, browsedTarget.sourcePane)
        assertEquals(PaneId.SECONDARY, browsedTarget.targetPane)
        assertEquals(3, browsedTarget.selectedCount)

        // Both have selections -> activePane wins
        val bothSelected = DualPaneLogic.resolveTransferDirection(
            activePane = PaneId.SECONDARY,
            primarySelectedCount = 1,
            secondarySelectedCount = 4
        )
        assertEquals(PaneId.SECONDARY, bothSelected.sourcePane)
        assertEquals(PaneId.PRIMARY, bothSelected.targetPane)
        assertEquals(4, bothSelected.selectedCount)

        // Neither selected -> points away from activePane with count 0
        val noneSelected = DualPaneLogic.resolveTransferDirection(
            activePane = PaneId.SECONDARY,
            primarySelectedCount = 0,
            secondarySelectedCount = 0
        )
        assertEquals(PaneId.SECONDARY, noneSelected.sourcePane)
        assertEquals(PaneId.PRIMARY, noneSelected.targetPane)
        assertEquals(0, noneSelected.selectedCount)
    }

    @Test
    fun transferArrowDirectionFlipsForBothAxesAndRtl() {
        // Horizontal LTR
        assertEquals(
            TransferArrowDirection.RIGHT,
            DualPaneLogic.resolveTransferArrowDirection(PaneId.PRIMARY, ResolvedSplitMode.SPLIT_HORIZONTAL, isRtl = false)
        )
        assertEquals(
            TransferArrowDirection.LEFT,
            DualPaneLogic.resolveTransferArrowDirection(PaneId.SECONDARY, ResolvedSplitMode.SPLIT_HORIZONTAL, isRtl = false)
        )
        // Horizontal RTL reverses arrows
        assertEquals(
            TransferArrowDirection.LEFT,
            DualPaneLogic.resolveTransferArrowDirection(PaneId.PRIMARY, ResolvedSplitMode.SPLIT_HORIZONTAL, isRtl = true)
        )
        assertEquals(
            TransferArrowDirection.RIGHT,
            DualPaneLogic.resolveTransferArrowDirection(PaneId.SECONDARY, ResolvedSplitMode.SPLIT_HORIZONTAL, isRtl = true)
        )
        // Vertical stacked (Primary = Top, Secondary = Bottom)
        assertEquals(
            TransferArrowDirection.DOWN,
            DualPaneLogic.resolveTransferArrowDirection(PaneId.PRIMARY, ResolvedSplitMode.SPLIT_VERTICAL, isRtl = false)
        )
        assertEquals(
            TransferArrowDirection.UP,
            DualPaneLogic.resolveTransferArrowDirection(PaneId.SECONDARY, ResolvedSplitMode.SPLIT_VERTICAL, isRtl = false)
        )
    }

    @Test
    fun aliasNormalizationAndCrossPaneTransferValidationEnforceAllGuards() {
        assertEquals(
            "/storage/emulated/0/Documents",
            DualPaneLogic.normalizeAliasPath("/sdcard/Documents/", "/storage/emulated/0")
        )
        assertEquals(
            "/storage/emulated/0/DCIM",
            DualPaneLogic.normalizeAliasPath("/mnt/sdcard/DCIM", "/storage/emulated/0")
        )
        assertEquals(
            "/storage/emulated/0",
            DualPaneLogic.normalizeAliasPath("/storage/self/primary", "/storage/emulated/0")
        )
        assertEquals(
            "/storage/ABCD-1234/Music",
            DualPaneLogic.normalizeAliasPath("/storage/ABCD-1234/Music/", "/storage/emulated/0")
        )

        val fileInDownload = DragSourceItem(
            normalizedPath = "/sdcard/Download/a.pdf",
            parentPath = "/sdcard/Download",
            volumeKey = "linux:/storage/emulated/0",
            isDirectory = false,
            isReadOnly = false,
            isArchive = false,
            canTrash = true
        )
        val dirInSdcard = DragSourceItem(
            normalizedPath = "/sdcard/Work",
            parentPath = "/sdcard",
            volumeKey = "linux:/storage/emulated/0",
            isDirectory = true,
            isReadOnly = false,
            isArchive = false,
            canTrash = true
        )
        val archiveItem = DragSourceItem(
            normalizedPath = "archive:///storage/emulated/0/a.zip/doc.txt",
            parentPath = "archive:///storage/emulated/0/a.zip",
            volumeKey = "archive:a.zip",
            isDirectory = false,
            isReadOnly = true,
            isArchive = true,
            canTrash = false
        )

        // Empty selection rejected
        assertEquals(
            CrossPaneTransferRejection.NO_SELECTION,
            DualPaneLogic.evaluateCrossPaneTransfer(
                sources = emptyList(),
                targetDestination = ExplorerDestination.DIRECTORY,
                targetPath = "/storage/emulated/0/Documents",
                targetIsReadOnly = false,
                isMove = false
            ).rejection
        )

        // Non-directory target (Home/Trash/Recents) rejected
        assertEquals(
            CrossPaneTransferRejection.TARGET_NOT_DIRECTORY,
            DualPaneLogic.evaluateCrossPaneTransfer(
                sources = listOf(fileInDownload),
                targetDestination = ExplorerDestination.HOME,
                targetPath = null,
                targetIsReadOnly = false,
                isMove = false
            ).rejection
        )

        // Read-only target rejected
        assertEquals(
            CrossPaneTransferRejection.TARGET_READ_ONLY,
            DualPaneLogic.evaluateCrossPaneTransfer(
                sources = listOf(fileInDownload),
                targetDestination = ExplorerDestination.DIRECTORY,
                targetPath = "/system/app",
                targetIsReadOnly = true,
                isMove = false
            ).rejection
        )

        // Alias /sdcard/Download -> /storage/emulated/0/Download rejected as SAME_DIRECTORY
        assertEquals(
            CrossPaneTransferRejection.SAME_DIRECTORY,
            DualPaneLogic.evaluateCrossPaneTransfer(
                sources = listOf(fileInDownload),
                targetDestination = ExplorerDestination.DIRECTORY,
                targetPath = "/storage/emulated/0/Download",
                targetIsReadOnly = false,
                isMove = true
            ).rejection
        )

        // Alias /sdcard/Work -> /storage/emulated/0/Work/Sub rejected as SELF_OR_DESCENDANT
        assertEquals(
            CrossPaneTransferRejection.SELF_OR_DESCENDANT,
            DualPaneLogic.evaluateCrossPaneTransfer(
                sources = listOf(dirInSdcard),
                targetDestination = ExplorerDestination.DIRECTORY,
                targetPath = "/storage/emulated/0/Work/Sub",
                targetIsReadOnly = false,
                isMove = false
            ).rejection
        )

        // Archive source blocks MOVE, allows COPY (extract)
        assertEquals(
            CrossPaneTransferRejection.SOURCE_ARCHIVE_FOR_MOVE,
            DualPaneLogic.evaluateCrossPaneTransfer(
                sources = listOf(archiveItem),
                targetDestination = ExplorerDestination.DIRECTORY,
                targetPath = "/storage/emulated/0/Documents",
                targetIsReadOnly = false,
                isMove = true
            ).rejection
        )
        assertTrue(
            DualPaneLogic.evaluateCrossPaneTransfer(
                sources = listOf(archiveItem),
                targetDestination = ExplorerDestination.DIRECTORY,
                targetPath = "/storage/emulated/0/Documents",
                targetIsReadOnly = false,
                isMove = false
            ).allowed
        )

        // Multi-parent selection (e.g. Recents): filters out item already in target, keeps others!
        val fileInDocuments = fileInDownload.copy(
            normalizedPath = "/storage/emulated/0/Documents/b.pdf",
            parentPath = "/storage/emulated/0/Documents"
        )
        val multiParent = DualPaneLogic.evaluateCrossPaneTransfer(
            sources = listOf(fileInDownload, fileInDocuments),
            targetDestination = ExplorerDestination.DIRECTORY,
            targetPath = "/storage/emulated/0/Documents",
            targetIsReadOnly = false,
            isMove = true
        )
        assertTrue(multiParent.allowed)
        assertEquals(listOf("/sdcard/Download/a.pdf"), multiParent.actionablePaths)
    }

    @Test
    fun springLoadedHoverGuardsAgainstSelfDescendantAndChainDive() {
        val draggedDirs = listOf("/sdcard/Photos")
        // Non-directory blocked
        assertFalse(
            DualPaneLogic.shouldAutoOpenHoverFolder(
                hoveredPath = "/storage/emulated/0/Documents/a.pdf",
                isDirectory = false,
                draggedDirectoryPaths = draggedDirs,
                lastAutoOpenedPath = null,
                elapsedSinceLastAutoOpenMs = 5000L,
                pointerMovedSinceLastAutoOpen = true
            )
        )
        // Self or descendant via /sdcard alias blocked
        assertFalse(
            DualPaneLogic.shouldAutoOpenHoverFolder(
                hoveredPath = "/storage/emulated/0/Photos/2026",
                isDirectory = true,
                draggedDirectoryPaths = draggedDirs,
                lastAutoOpenedPath = null,
                elapsedSinceLastAutoOpenMs = 5000L,
                pointerMovedSinceLastAutoOpen = true
            )
        )
        // Stationary finger right after previous auto-open blocked (prevents infinite chain-dive!)
        assertFalse(
            DualPaneLogic.shouldAutoOpenHoverFolder(
                hoveredPath = "/storage/emulated/0/Documents/SubB",
                isDirectory = true,
                draggedDirectoryPaths = draggedDirs,
                lastAutoOpenedPath = "/storage/emulated/0/Documents",
                elapsedSinceLastAutoOpenMs = 1000L,
                pointerMovedSinceLastAutoOpen = false
            )
        )
        // Cooldown not elapsed even with slight movement blocked
        assertFalse(
            DualPaneLogic.shouldAutoOpenHoverFolder(
                hoveredPath = "/storage/emulated/0/Documents/SubB",
                isDirectory = true,
                draggedDirectoryPaths = draggedDirs,
                lastAutoOpenedPath = "/storage/emulated/0/Documents",
                elapsedSinceLastAutoOpenMs = 300L,
                pointerMovedSinceLastAutoOpen = true
            )
        )
        // Valid unrelated directory after cooldown & movement allowed
        assertTrue(
            DualPaneLogic.shouldAutoOpenHoverFolder(
                hoveredPath = "/storage/emulated/0/Documents/SubB",
                isDirectory = true,
                draggedDirectoryPaths = draggedDirs,
                lastAutoOpenedPath = "/storage/emulated/0/Documents",
                elapsedSinceLastAutoOpenMs = 700L,
                pointerMovedSinceLastAutoOpen = true
            )
        )
    }

    @Test
    fun railCompactThresholdProtectsShortLandscapeRails() {
        assertFalse(DualPaneLogic.isRailCompactMode(480))
        assertFalse(DualPaneLogic.isRailCompactMode(340))
        assertTrue(DualPaneLogic.isRailCompactMode(288))
    }

    @Test
    fun computeNextTabIdAfterImportPreventsStableIdCollisions() {
        assertEquals(6L, DualPaneLogic.computeNextTabIdAfterImport(2L, listOf(1L, 3L, 5L)))
        assertEquals(10L, DualPaneLogic.computeNextTabIdAfterImport(10L, listOf(1L, 2L)))
        assertEquals(1L, DualPaneLogic.computeNextTabIdAfterImport(0L, emptyList()))
    }

    @Test
    fun areSameDirectoryDetectsLinuxAliasesAndIsolatesNonLinuxUris() {
        // /sdcard alias vs /storage/emulated/0 MUST be treated as the same directory even though raw URIs differ!
        assertTrue(
            DualPaneLogic.areSameDirectory(
                firstPath = "/sdcard/Download/",
                firstUri = "file:///sdcard/Download",
                firstIsLinux = true,
                secondPath = "/storage/emulated/0/Download",
                secondUri = "file:///storage/emulated/0/Download",
                secondIsLinux = true,
                primaryExternalRoot = "/storage/emulated/0"
            )
        )
        assertTrue(
            DualPaneLogic.areSameDirectory(
                firstPath = "/mnt/sdcard/DCIM",
                firstUri = "file:///mnt/sdcard/DCIM",
                firstIsLinux = true,
                secondPath = "/storage/self/primary/DCIM/",
                secondUri = "file:///storage/self/primary/DCIM",
                secondIsLinux = true,
                primaryExternalRoot = "/storage/emulated/0"
            )
        )
        // Distinct Linux directories stay distinct
        assertFalse(
            DualPaneLogic.areSameDirectory(
                firstPath = "/storage/emulated/0/Download",
                firstUri = "file:///storage/emulated/0/Download",
                firstIsLinux = true,
                secondPath = "/storage/emulated/0/Documents",
                secondUri = "file:///storage/emulated/0/Documents",
                secondIsLinux = true,
                primaryExternalRoot = "/storage/emulated/0"
            )
        )
        // Non-Linux providers (e.g. SMB servers with same share path) compare strictly by full URI
        assertFalse(
            DualPaneLogic.areSameDirectory(
                firstPath = "/docs",
                firstUri = "smb://serverA/share/docs",
                firstIsLinux = false,
                secondPath = "/docs",
                secondUri = "smb://serverB/share/docs",
                secondIsLinux = false,
                primaryExternalRoot = "/storage/emulated/0"
            )
        )
        assertTrue(
            DualPaneLogic.areSameDirectory(
                firstPath = "/docs",
                firstUri = "smb://serverA/share/docs",
                firstIsLinux = false,
                secondPath = "/docs",
                secondUri = "smb://serverA/share/docs",
                secondIsLinux = false,
                primaryExternalRoot = "/storage/emulated/0"
            )
        )
        // Mixed Linux vs Archive never falsely match
        assertFalse(
            DualPaneLogic.areSameDirectory(
                firstPath = "/storage/emulated/0/Download",
                firstUri = "file:///storage/emulated/0/Download",
                firstIsLinux = true,
                secondPath = "/storage/emulated/0/Download",
                secondUri = "archive:///storage/emulated/0/a.zip/Download",
                secondIsLinux = false,
                primaryExternalRoot = "/storage/emulated/0"
            )
        )
    }
}
