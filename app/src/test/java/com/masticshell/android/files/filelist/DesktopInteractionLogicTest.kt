/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import com.masticshell.android.files.filelist.DesktopInteractionLogic.DragSourceItem
import com.masticshell.android.files.filelist.DesktopInteractionLogic.DropOperation
import com.masticshell.android.files.filelist.DesktopInteractionLogic.ExplorerShortcutAction
import com.masticshell.android.files.filelist.DesktopInteractionLogic.PointerClickAction
import com.masticshell.android.files.filelist.DesktopInteractionLogic.ShortcutContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopInteractionLogicTest {

    @Test
    fun pointerClassificationKeepsFingerAndStylusTouchAndMouseDesktop() {
        assertTrue(DesktopInteractionLogic.isDesktopPointer(DesktopInteractionLogic.TOOL_TYPE_MOUSE, 0))
        assertTrue(
            DesktopInteractionLogic.isDesktopPointer(
                DesktopInteractionLogic.TOOL_TYPE_UNKNOWN,
                DesktopInteractionLogic.SOURCE_MOUSE
            )
        )
        assertFalse(DesktopInteractionLogic.isDesktopPointer(DesktopInteractionLogic.TOOL_TYPE_FINGER, 0))
        assertFalse(DesktopInteractionLogic.isDesktopPointer(DesktopInteractionLogic.TOOL_TYPE_STYLUS, 0))
        assertFalse(
            DesktopInteractionLogic.isDesktopPointer(
                DesktopInteractionLogic.TOOL_TYPE_FINGER,
                DesktopInteractionLogic.SOURCE_MOUSE
            )
        )
    }

    @Test
    fun doubleClickMatchesByIdentityTimeAndSlop() {
        assertTrue(
            DesktopInteractionLogic.isDoubleClick(
                prevKey = "/a.pdf", prevTimeMs = 1000L, prevX = 100f, prevY = 200f,
                currentKey = "/a.pdf", currentTimeMs = 1220L, currentX = 104f, currentY = 203f,
                timeoutMs = 300L, slopPx = 24f
            )
        )
        // Different file key (even if same adapter position after sort/diff) must NOT double-click
        assertFalse(
            DesktopInteractionLogic.isDoubleClick(
                prevKey = "/a.pdf", prevTimeMs = 1000L, prevX = 100f, prevY = 200f,
                currentKey = "/b.pdf", currentTimeMs = 1150L, currentX = 100f, currentY = 200f,
                timeoutMs = 300L, slopPx = 24f
            )
        )
        // Too slow
        assertFalse(
            DesktopInteractionLogic.isDoubleClick(
                prevKey = "/a.pdf", prevTimeMs = 1000L, prevX = 100f, prevY = 200f,
                currentKey = "/a.pdf", currentTimeMs = 1350L, currentX = 100f, currentY = 200f,
                timeoutMs = 300L, slopPx = 24f
            )
        )
        // Moved beyond slop
        assertFalse(
            DesktopInteractionLogic.isDoubleClick(
                prevKey = "/a.pdf", prevTimeMs = 1000L, prevX = 100f, prevY = 200f,
                currentKey = "/a.pdf", currentTimeMs = 1100L, currentX = 150f, currentY = 200f,
                timeoutMs = 300L, slopPx = 24f
            )
        )
    }

    @Test
    fun clickActionDistinguishesTouchVsMouseCtrlShiftDoubleClick() {
        // Touch: single tap opens when no selection, toggles when selection exists
        assertEquals(
            PointerClickAction.OPEN,
            DesktopInteractionLogic.resolveItemClickAction(
                isDesktopPointer = false, hasExistingSelection = false,
                isCtrlPressed = false, isShiftPressed = false, isDoubleClick = false
            )
        )
        assertEquals(
            PointerClickAction.TOGGLE_ITEM,
            DesktopInteractionLogic.resolveItemClickAction(
                isDesktopPointer = false, hasExistingSelection = true,
                isCtrlPressed = false, isShiftPressed = false, isDoubleClick = false
            )
        )
        // Mouse: plain single click selects single, double click opens, Ctrl toggles, Shift selects range
        assertEquals(
            PointerClickAction.SELECT_SINGLE,
            DesktopInteractionLogic.resolveItemClickAction(
                isDesktopPointer = true, hasExistingSelection = false,
                isCtrlPressed = false, isShiftPressed = false, isDoubleClick = false
            )
        )
        assertEquals(
            PointerClickAction.OPEN,
            DesktopInteractionLogic.resolveItemClickAction(
                isDesktopPointer = true, hasExistingSelection = true,
                isCtrlPressed = false, isShiftPressed = false, isDoubleClick = true
            )
        )
        assertEquals(
            PointerClickAction.TOGGLE_ITEM,
            DesktopInteractionLogic.resolveItemClickAction(
                isDesktopPointer = true, hasExistingSelection = true,
                isCtrlPressed = true, isShiftPressed = false, isDoubleClick = false
            )
        )
        assertEquals(
            PointerClickAction.SELECT_RANGE,
            DesktopInteractionLogic.resolveItemClickAction(
                isDesktopPointer = true, hasExistingSelection = true,
                isCtrlPressed = false, isShiftPressed = true, isDoubleClick = false
            )
        )
    }

    @Test
    fun shiftRangeSelectionHandlesForwardBackwardAndMissingAnchor() {
        val ordered = listOf("a", "b", "c", "d", "e")
        assertEquals(setOf("b", "c", "d"), DesktopInteractionLogic.computeShiftRangeSelection(ordered, "b", "d"))
        assertEquals(setOf("b", "c", "d"), DesktopInteractionLogic.computeShiftRangeSelection(ordered, "d", "b"))
        assertEquals(setOf("c"), DesktopInteractionLogic.computeShiftRangeSelection(ordered, "deleted_key", "c"))
        assertEquals(setOf("a"), DesktopInteractionLogic.computeShiftRangeSelection(ordered, null, "a"))
    }

    @Test
    fun progressiveColumnVisibilityAndResponsiveSpans() {
        val narrow = DesktopInteractionLogic.computeColumnVisibility(420)
        assertTrue(narrow.showSize)
        assertFalse(narrow.showModified)
        assertFalse(narrow.showType)

        val medium = DesktopInteractionLogic.computeColumnVisibility(560)
        assertTrue(medium.showSize)
        assertTrue(medium.showModified)
        assertFalse(medium.showType)

        val wide = DesktopInteractionLogic.computeColumnVisibility(720)
        assertTrue(wide.showSize)
        assertTrue(wide.showModified)
        assertTrue(wide.showType)

        assertEquals(3, DesktopInteractionLogic.computeDesktopGridSpanCount(467))
        assertEquals(6, DesktopInteractionLogic.computeDesktopGridSpanCount(1028))
        assertEquals(2, DesktopInteractionLogic.computeHomeFolderSpanCount(467))
        assertEquals(3, DesktopInteractionLogic.computeHomeFolderSpanCount(600))
        assertEquals(4, DesktopInteractionLogic.computeHomeFolderSpanCount(800))
        assertFalse(DesktopInteractionLogic.shouldUseTwoColumnHomeStorages(560))
        assertTrue(DesktopInteractionLogic.shouldUseTwoColumnHomeStorages(680))
    }

    @Test
    fun shortcutPermissionMatrixGuardsEditTextHomeTrashPickAndEmptyClipboard() {
        // EditText focused blocks Ctrl+A/C/X/V/Del/F2/Enter, but allows Esc/Ctrl+L/Ctrl+F/F9
        val editCtx = ShortcutContext(
            destination = ExplorerDestination.DIRECTORY,
            selectedCount = 1,
            hasPasteFiles = true,
            isTextFieldFocused = true
        )
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.SELECT_ALL, editCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.COPY, editCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.PASTE, editCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.TRASH_OR_DELETE, editCtx))
        assertTrue(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.ESCAPE, editCtx))
        assertTrue(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.EDIT_PATH, editCtx))
        assertTrue(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.SEARCH, editCtx))
        assertTrue(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.TOGGLE_SIDEBAR, editCtx))

        // HOME & TRASH block Ctrl+A, Ctrl+V, Ctrl+Shift+N
        val homeCtx = ShortcutContext(destination = ExplorerDestination.HOME, hasPasteFiles = true)
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.SELECT_ALL, homeCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.PASTE, homeCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.NEW_FOLDER, homeCtx))

        // Empty clipboard blocks Ctrl+V
        val emptyClipCtx = ShortcutContext(destination = ExplorerDestination.DIRECTORY, hasPasteFiles = false)
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.PASTE, emptyClipCtx))

        // Read-only blocks Cut, Rename, Delete, Paste, New Folder, allows Copy
        val roCtx = ShortcutContext(
            destination = ExplorerDestination.DIRECTORY,
            isCurrentDirReadOnly = true,
            selectedCount = 1,
            anySelectedReadOnly = true,
            hasPasteFiles = true
        )
        assertTrue(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.COPY, roCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.CUT, roCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.RENAME, roCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.TRASH_OR_DELETE, roCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.PASTE, roCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.NEW_FOLDER, roCtx))

        // Pick mode blocks tabs, copy/cut/paste/delete, allows SelectAll only if allowPickMultiple
        val pickSingleCtx = ShortcutContext(
            destination = ExplorerDestination.DIRECTORY,
            isPickMode = true,
            allowPickMultiple = false,
            tabCount = 2
        )
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.NEW_TAB, pickSingleCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.CLOSE_TAB, pickSingleCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.SELECT_ALL, pickSingleCtx))
        assertTrue(
            DesktopInteractionLogic.isShortcutAllowed(
                ExplorerShortcutAction.SELECT_ALL,
                pickSingleCtx.copy(allowPickMultiple = true)
            )
        )
    }

    @Test
    fun dragAndDropValidationHandlesVolumeKeysSegmentPrefixMultiParentAndTrash() {
        // Strict segment-boundary descendant check: /Doc is NOT ancestor of /Doc2!
        assertTrue(DesktopInteractionLogic.isSelfOrDescendant("/storage/emulated/0/Doc", "/storage/emulated/0/Doc"))
        assertTrue(DesktopInteractionLogic.isSelfOrDescendant("/storage/emulated/0/Doc", "/storage/emulated/0/Doc/sub"))
        assertFalse(DesktopInteractionLogic.isSelfOrDescendant("/storage/emulated/0/Doc", "/storage/emulated/0/Doc2"))

        // Linux volume keys distinguish Internal vs SD card vs Root
        assertEquals(
            "linux:/storage/emulated/0",
            DesktopInteractionLogic.normalizeLinuxVolumeKey("/storage/emulated/0/Documents/a.txt")
        )
        assertEquals(
            "linux:/storage/ABCD-1234",
            DesktopInteractionLogic.normalizeLinuxVolumeKey("/storage/ABCD-1234/DCIM/img.jpg")
        )
        assertEquals("linux:/data", DesktopInteractionLogic.normalizeLinuxVolumeKey("/data/local/tmp"))
        assertEquals("linux:/", DesktopInteractionLogic.normalizeLinuxVolumeKey("/"))

        val internalFile = DragSourceItem(
            normalizedPath = "/storage/emulated/0/Download/a.pdf",
            parentPath = "/storage/emulated/0/Download",
            volumeKey = "linux:/storage/emulated/0",
            isDirectory = false,
            isReadOnly = false,
            isArchive = false,
            canTrash = true
        )
        val internalFolder = DragSourceItem(
            normalizedPath = "/storage/emulated/0/Doc",
            parentPath = "/storage/emulated/0",
            volumeKey = "linux:/storage/emulated/0",
            isDirectory = true,
            isReadOnly = false,
            isArchive = false,
            canTrash = true
        )

        // Same volume -> MOVE
        val moveDecision = DesktopInteractionLogic.validateDirectoryDrop(
            items = listOf(internalFile),
            targetPath = "/storage/emulated/0/Documents",
            targetVolumeKey = "linux:/storage/emulated/0",
            targetIsReadOnly = false
        )
        assertEquals(DropOperation.MOVE, moveDecision.operation)
        assertEquals(listOf(internalFile.normalizedPath), moveDecision.actionablePaths)

        // Cross volume (Internal -> SD card) -> COPY (never destructive move!)
        val copyDecision = DesktopInteractionLogic.validateDirectoryDrop(
            items = listOf(internalFile),
            targetPath = "/storage/ABCD-1234/Backup",
            targetVolumeKey = "linux:/storage/ABCD-1234",
            targetIsReadOnly = false
        )
        assertEquals(DropOperation.COPY, copyDecision.operation)

        // Drop folder onto itself or descendant -> REJECT_INVALID; onto sibling /Doc2 -> MOVE
        assertEquals(
            DropOperation.REJECT_INVALID,
            DesktopInteractionLogic.validateDirectoryDrop(
                listOf(internalFolder), "/storage/emulated/0/Doc/Child", "linux:/storage/emulated/0", false
            ).operation
        )
        assertEquals(
            DropOperation.MOVE,
            DesktopInteractionLogic.validateDirectoryDrop(
                listOf(internalFolder), "/storage/emulated/0/Doc2", "linux:/storage/emulated/0", false
            ).operation
        )

        // Drop onto exact same parent -> NO_OP; mixed RECENTS parents -> filters out already-in-target item
        assertEquals(
            DropOperation.NO_OP,
            DesktopInteractionLogic.validateDirectoryDrop(
                listOf(internalFile), "/storage/emulated/0/Download", "linux:/storage/emulated/0", false
            ).operation
        )
        val mixedDecision = DesktopInteractionLogic.validateDirectoryDrop(
            items = listOf(internalFile, internalFolder),
            targetPath = "/storage/emulated/0/Download",
            targetVolumeKey = "linux:/storage/emulated/0",
            targetIsReadOnly = false
        )
        assertEquals(DropOperation.MOVE, mixedDecision.operation)
        assertEquals(listOf(internalFolder.normalizedPath), mixedDecision.actionablePaths)

        // Trash rejects non-trashable (SMB/Archive/Root) files cleanly
        val smbFile = internalFile.copy(
            normalizedPath = "smb://nas/share/a.pdf",
            volumeKey = "smb://nas/share",
            canTrash = false
        )
        assertEquals(DropOperation.TRASH, DesktopInteractionLogic.validateTrashDrop(listOf(internalFile)).operation)
        assertEquals(
            DropOperation.REJECT_UNTRASHABLE,
            DesktopInteractionLogic.validateTrashDrop(listOf(internalFile, smbFile)).operation
        )
        // Read-only or archive source on the SAME volumeKey must still COPY (never destructive MOVE)
        val roSameVol = internalFile.copy(isReadOnly = true)
        assertEquals(
            DropOperation.COPY,
            DesktopInteractionLogic.validateDirectoryDrop(
                listOf(roSameVol), "/storage/emulated/0/Documents", "linux:/storage/emulated/0", false
            ).operation
        )
        assertEquals(
            DropOperation.REJECT_UNTRASHABLE,
            DesktopInteractionLogic.validateTrashDrop(listOf(roSameVol)).operation
        )
        assertEquals(
            DropOperation.REJECT_INVALID,
            DesktopInteractionLogic.validateTrashDrop(emptyList()).operation
        )
    }

    @Test
    fun pathInputResolutionHandlesTildeQuotesFileUriRelativeAndNormalize() {
        val root = "/storage/emulated/0"
        assertEquals("/storage/emulated/0", DesktopInteractionLogic.resolvePathInput("~", null, false, root))
        assertEquals("/storage/emulated/0/Docs", DesktopInteractionLogic.resolvePathInput("~/Docs/", null, false, root))
        assertEquals(
            "/storage/emulated/0/My Folder",
            DesktopInteractionLogic.resolvePathInput("\"file:///storage/emulated/0/My%20Folder\"", null, false, root)
        )
        assertEquals(
            "/storage/emulated/0/Music",
            DesktopInteractionLogic.resolvePathInput("../Music", "/storage/emulated/0/Docs", true, root)
        )
        // Relative path from HOME resolves against internalStorageRoot, NOT stale currentDirPath!
        assertEquals(
            "/storage/emulated/0/Downloads",
            DesktopInteractionLogic.resolvePathInput("Downloads", "/some/stale/dir", false, root)
        )
        // Non-file URI preserved verbatim and relative input inside remote URI keeps scheme+authority
        assertEquals(
            "smb://nas.local/Share/Docs",
            DesktopInteractionLogic.resolvePathInput("smb://nas.local/Share/Docs", null, false, root)
        )
        assertEquals(
            "smb://nas.local/Share/Invoices",
            DesktopInteractionLogic.resolvePathInput("Invoices", "smb://nas.local/Share", true, root)
        )
        assertEquals(
            "smb://nas.local/Share/Other",
            DesktopInteractionLogic.resolvePathInput("../Other", "smb://nas.local/Share/Docs", true, root)
        )
        assertNull(DesktopInteractionLogic.resolvePathInput("   ", null, false, root))
    }

    @Test
    fun normalizeLinuxVolumeKeyDistinguishesSdcardAliasesAndPartitions() {
        assertEquals(
            "linux:/storage/emulated/0",
            DesktopInteractionLogic.normalizeLinuxVolumeKey("/sdcard/Download/a.pdf")
        )
        assertEquals(
            "linux:/storage/emulated/0",
            DesktopInteractionLogic.normalizeLinuxVolumeKey("/mnt/sdcard/Docs")
        )
        assertEquals(
            "linux:/storage/emulated/0",
            DesktopInteractionLogic.normalizeLinuxVolumeKey("/storage/self/primary/Pictures")
        )
        assertEquals(
            "linux:/storage/ABCD-1234",
            DesktopInteractionLogic.normalizeLinuxVolumeKey("/storage/ABCD-1234/Music")
        )
        assertEquals(
            "linux:/data",
            DesktopInteractionLogic.normalizeLinuxVolumeKey("/data/local/tmp")
        )
        assertEquals(
            "linux:/system",
            DesktopInteractionLogic.normalizeLinuxVolumeKey("/system/etc")
        )
        assertEquals(
            "linux:/",
            DesktopInteractionLogic.normalizeLinuxVolumeKey("/")
        )
    }

    @Test
    fun statusBarSelectedBytesExcludesDirectoryInodeSizes() {
        assertNull(DesktopInteractionLogic.computeSelectedRegularFileBytes(emptyList()))
        assertNull(
            DesktopInteractionLogic.computeSelectedRegularFileBytes(
                listOf(4096L to true, 4096L to true)
            )
        )
        assertEquals(
            3500L,
            DesktopInteractionLogic.computeSelectedRegularFileBytes(
                listOf(4096L to true, 1500L to false, 2000L to false)
            )
        )
    }

    @Test
    fun adaptiveTabWidthCapsAtMaxShrinksProportionallyAndClampsAtMin() {
        // Reserve = 44 (12 fillet + 4 gap + 28 add button); strip = 844 -> avail = 800
        assertEquals(
            188,
            DesktopInteractionLogic.computeAdaptiveTabWidthPx(
                stripContentWidthPx = 844,
                tabCount = 1,
                minTabWidthPx = 112,
                maxTabWidthPx = 188,
                addButtonReservePx = 44
            )
        )
        assertEquals(
            188,
            DesktopInteractionLogic.computeAdaptiveTabWidthPx(
                stripContentWidthPx = 844,
                tabCount = 3,
                minTabWidthPx = 112,
                maxTabWidthPx = 188,
                addButtonReservePx = 44
            )
        )
        // 5 tabs in 800 avail -> 160 each (between 112 and 188)
        assertEquals(
            160,
            DesktopInteractionLogic.computeAdaptiveTabWidthPx(
                stripContentWidthPx = 844,
                tabCount = 5,
                minTabWidthPx = 112,
                maxTabWidthPx = 188,
                addButtonReservePx = 44
            )
        )
        // 10 tabs in 800 avail -> 80 < min 112 -> clamped at 112 (triggers horizontal scroll)
        assertEquals(
            112,
            DesktopInteractionLogic.computeAdaptiveTabWidthPx(
                stripContentWidthPx = 844,
                tabCount = 10,
                minTabWidthPx = 112,
                maxTabWidthPx = 188,
                addButtonReservePx = 44
            )
        )
        // Zero tabs falls back safely to minTabWidthPx
        assertEquals(
            112,
            DesktopInteractionLogic.computeAdaptiveTabWidthPx(
                stripContentWidthPx = 844,
                tabCount = 0,
                minTabWidthPx = 112,
                maxTabWidthPx = 188,
                addButtonReservePx = 44
            )
        )
        // Ultra narrow strip where avail < minTabWidthPx clamps to avail
        assertEquals(
            80,
            DesktopInteractionLogic.computeAdaptiveTabWidthPx(
                stripContentWidthPx = 124,
                tabCount = 1,
                minTabWidthPx = 112,
                maxTabWidthPx = 188,
                addButtonReservePx = 44
            )
        )
        // Zero/negative avail returns 0 safely
        assertEquals(
            0,
            DesktopInteractionLogic.computeAdaptiveTabWidthPx(
                stripContentWidthPx = 30,
                tabCount = 2,
                minTabWidthPx = 112,
                maxTabWidthPx = 188,
                addButtonReservePx = 44
            )
        )
    }

    @Test
    fun toolbarActionStateReflectsDestinationSelectionReadOnlyArchiveClipboardAndPickMode() {
        // Home with no selection, clipboard populated: everything disabled (cannot paste/create on Home)
        val homeState = DesktopInteractionLogic.computeToolbarActionState(
            destination = ExplorerDestination.HOME,
            isPickMode = false,
            isCurrentDirReadOnly = false,
            selectedCount = 0,
            anySelectedReadOnly = false,
            allSelectedArchivePaths = false,
            hasPasteFiles = true
        )
        assertTrue(homeState.showDirectActions)
        assertFalse(homeState.newFolderEnabled)
        assertFalse(homeState.cutEnabled)
        assertFalse(homeState.copyEnabled)
        assertFalse(homeState.pasteEnabled)
        assertFalse(homeState.deleteEnabled)

        // Writable dir with 2 writable files selected & active clipboard
        val dirSelected = DesktopInteractionLogic.computeToolbarActionState(
            destination = ExplorerDestination.DIRECTORY,
            isPickMode = false,
            isCurrentDirReadOnly = false,
            selectedCount = 2,
            anySelectedReadOnly = false,
            allSelectedArchivePaths = false,
            hasPasteFiles = true
        )
        assertTrue(dirSelected.newFolderEnabled)
        assertTrue(dirSelected.cutEnabled)
        assertTrue(dirSelected.copyEnabled)
        assertFalse(dirSelected.copyIsExtract)
        assertTrue(dirSelected.pasteEnabled)
        assertTrue(dirSelected.deleteEnabled)

        // Read-only archive dir with selected archive entries: only Copy (as Extract) enabled
        val archiveSelected = DesktopInteractionLogic.computeToolbarActionState(
            destination = ExplorerDestination.DIRECTORY,
            isPickMode = false,
            isCurrentDirReadOnly = true,
            selectedCount = 2,
            anySelectedReadOnly = true,
            allSelectedArchivePaths = true,
            hasPasteFiles = true
        )
        assertFalse(archiveSelected.newFolderEnabled)
        assertFalse(archiveSelected.cutEnabled)
        assertTrue(archiveSelected.copyEnabled)
        assertTrue(archiveSelected.copyIsExtract)
        assertFalse(archiveSelected.pasteEnabled)
        assertFalse(archiveSelected.deleteEnabled)

        // Trash destination disables New Folder / Cut / Copy / Paste / Delete from PC toolbar
        val trashSelected = DesktopInteractionLogic.computeToolbarActionState(
            destination = ExplorerDestination.TRASH,
            isPickMode = false,
            isCurrentDirReadOnly = false,
            selectedCount = 1,
            anySelectedReadOnly = false,
            allSelectedArchivePaths = false,
            hasPasteFiles = true
        )
        assertFalse(trashSelected.newFolderEnabled)
        assertFalse(trashSelected.cutEnabled)
        assertFalse(trashSelected.copyEnabled)
        assertFalse(trashSelected.pasteEnabled)
        assertFalse(trashSelected.deleteEnabled)

        // Pick mode hides all direct actions and disables them
        val pickState = DesktopInteractionLogic.computeToolbarActionState(
            destination = ExplorerDestination.DIRECTORY,
            isPickMode = true,
            isCurrentDirReadOnly = false,
            selectedCount = 1,
            anySelectedReadOnly = false,
            allSelectedArchivePaths = false,
            hasPasteFiles = true
        )
        assertFalse(pickState.showDirectActions)
        assertFalse(pickState.newFolderEnabled)
        assertFalse(pickState.cutEnabled)
        assertFalse(pickState.copyEnabled)
        assertFalse(pickState.pasteEnabled)
        assertFalse(pickState.deleteEnabled)
    }

    @Test
    fun toolbarActionVisibilityAccountsForPaneWidthSidebarButtonAndActiveTransfers() {
        // Sidebar open, idle transfers: 570dp threshold
        assertFalse(DesktopInteractionLogic.computeToolbarActionVisibility(569, isSidebarOpen = true, hasActiveTransfers = false))
        assertTrue(DesktopInteractionLogic.computeToolbarActionVisibility(570, isSidebarOpen = true, hasActiveTransfers = false))

        // Sidebar closed adds 34dp open-sidebar button -> 600dp effective is 566 (< 570), 604dp effective is 570
        assertFalse(DesktopInteractionLogic.computeToolbarActionVisibility(600, isSidebarOpen = false, hasActiveTransfers = false))
        assertTrue(DesktopInteractionLogic.computeToolbarActionVisibility(604, isSidebarOpen = false, hasActiveTransfers = false))

        // Active transfers pill subtracts 84dp -> 650dp with sidebar open -> 566 (< 570); 654dp -> 570
        assertFalse(DesktopInteractionLogic.computeToolbarActionVisibility(650, isSidebarOpen = true, hasActiveTransfers = true))
        assertTrue(DesktopInteractionLogic.computeToolbarActionVisibility(654, isSidebarOpen = true, hasActiveTransfers = true))

        // Typical 10" landscape tablet (1024 - 252 = 772dp) shows full direct actions even during transfers
        assertTrue(DesktopInteractionLogic.computeToolbarActionVisibility(772, isSidebarOpen = true, hasActiveTransfers = true))
    }

    @Test
    fun storageUsageFractionHandlesInvalidBoundsNormalAndWarningThreshold() {
        assertNull(DesktopInteractionLogic.computeStorageUsageFraction(freeBytes = 0L, totalBytes = 0L))
        assertNull(DesktopInteractionLogic.computeStorageUsageFraction(freeBytes = 100L, totalBytes = -1L))
        // free > total clamps safely to 0f
        assertEquals(0f, DesktopInteractionLogic.computeStorageUsageFraction(freeBytes = 120L, totalBytes = 100L)!!, 0.0001f)
        // free < 0 clamps safely to 1f
        assertEquals(1f, DesktopInteractionLogic.computeStorageUsageFraction(freeBytes = -10L, totalBytes = 100L)!!, 0.0001f)
        // Normal usage (40% used) -> not warning
        val normal = DesktopInteractionLogic.computeStorageUsageFraction(freeBytes = 60L, totalBytes = 100L)!!
        assertEquals(0.4f, normal, 0.0001f)
        assertFalse(DesktopInteractionLogic.isStorageUsageWarning(normal))
        // Warning threshold exactly 85% and above -> warning
        val boundary = DesktopInteractionLogic.computeStorageUsageFraction(freeBytes = 15L, totalBytes = 100L)!!
        assertEquals(0.85f, boundary, 0.0001f)
        assertTrue(DesktopInteractionLogic.isStorageUsageWarning(boundary))
        assertFalse(DesktopInteractionLogic.isStorageUsageWarning(0.849f))
    }

    @Test
    fun sidebarSwipeCommitHandlesSlowDragFastFlingAndCancelledSnapBack() {
        val fling = 600f
        // Slow drag from open: crosses midpoint (< 0.5) closes, above stays open
        assertTrue(DesktopInteractionLogic.computeSidebarSwipeCommit(0.6f, 0f, fling, wasInitiallyOpen = true))
        assertFalse(DesktopInteractionLogic.computeSidebarSwipeCommit(0.4f, 0f, fling, wasInitiallyOpen = true))
        // Slow drag from closed: crosses midpoint (>= 0.5) opens, below stays closed
        assertTrue(DesktopInteractionLogic.computeSidebarSwipeCommit(0.5f, 0f, fling, wasInitiallyOpen = false))
        assertFalse(DesktopInteractionLogic.computeSidebarSwipeCommit(0.35f, 0f, fling, wasInitiallyOpen = false))
        // Fast fling toward close overrides high offset
        assertFalse(DesktopInteractionLogic.computeSidebarSwipeCommit(0.85f, -750f, fling, wasInitiallyOpen = true))
        // Fast fling toward open overrides low offset
        assertTrue(DesktopInteractionLogic.computeSidebarSwipeCommit(0.15f, 750f, fling, wasInitiallyOpen = false))
        // ACTION_CANCEL ALWAYS snaps back to wasInitiallyOpen regardless of offset or velocity
        assertTrue(
            DesktopInteractionLogic.computeSidebarSwipeCommit(
                offset = 0.05f,
                velocityPxPerSec = -1200f,
                flingThresholdPxPerSec = fling,
                wasInitiallyOpen = true,
                cancelled = true
            )
        )
        assertFalse(
            DesktopInteractionLogic.computeSidebarSwipeCommit(
                offset = 0.95f,
                velocityPxPerSec = 1200f,
                flingThresholdPxPerSec = fling,
                wasInitiallyOpen = false,
                cancelled = true
            )
        )
    }

    @Test
    fun tabStripMetricsPlaceAddButtonCloseToLastTabAndPinCleanlyOnOverflow() {
        // 1 tab in 800px strip: tabWidth=188, filletPad=12, gap=5, btn=28
        // Add button sits 5px after last tab (193), NOT 16px after (204), while tabsView retains 12px fillet room (200)
        val oneTab = DesktopInteractionLogic.computeTabStripMetrics(
            stripContentWidthPx = 800,
            tabCount = 1,
            minTabWidthPx = 112,
            maxTabWidthPx = 188,
            filletPadEndPx = 12,
            visualGapPx = 5,
            addButtonWidthPx = 28
        )
        assertEquals(188, oneTab.tabWidthPx)
        assertFalse(oneTab.isOverflowing)
        assertEquals(200, oneTab.tabsMaxMeasureWidthPx)
        assertEquals(193, oneTab.addButtonStartPx)

        // 5 tabs in 800px strip: usable = 800 - 33 = 767 -> tabWidth = 153, content = 765 <= 767 (non-overflowing)
        val fiveTabs = DesktopInteractionLogic.computeTabStripMetrics(
            stripContentWidthPx = 800,
            tabCount = 5,
            minTabWidthPx = 112,
            maxTabWidthPx = 188,
            filletPadEndPx = 12,
            visualGapPx = 5,
            addButtonWidthPx = 28
        )
        assertEquals(153, fiveTabs.tabWidthPx)
        assertFalse(fiveTabs.isOverflowing)
        assertEquals(777, fiveTabs.tabsMaxMeasureWidthPx)
        assertEquals(770, fiveTabs.addButtonStartPx)

        // 10 tabs in 800px strip: clamped to 112 each -> 1120 > 767 (overflowing)
        // tabsView stops at 767 (5px gap before pinned + button at 772) so scrolling tabs never collide with +
        val tenTabs = DesktopInteractionLogic.computeTabStripMetrics(
            stripContentWidthPx = 800,
            tabCount = 10,
            minTabWidthPx = 112,
            maxTabWidthPx = 188,
            filletPadEndPx = 12,
            visualGapPx = 5,
            addButtonWidthPx = 28
        )
        assertEquals(112, tenTabs.tabWidthPx)
        assertTrue(tenTabs.isOverflowing)
        assertEquals(767, tenTabs.tabsMaxMeasureWidthPx)
        assertEquals(772, tenTabs.addButtonStartPx)

        // Zero tabs: button at start (0)
        val zeroTabs = DesktopInteractionLogic.computeTabStripMetrics(
            stripContentWidthPx = 800,
            tabCount = 0,
            minTabWidthPx = 112,
            maxTabWidthPx = 188,
            filletPadEndPx = 12,
            visualGapPx = 5,
            addButtonWidthPx = 28
        )
        assertFalse(zeroTabs.isOverflowing)
        assertEquals(0, zeroTabs.addButtonStartPx)

        // Ultra-narrow strip smaller than button width stays clamped safely >= 0
        val tinyStrip = DesktopInteractionLogic.computeTabStripMetrics(
            stripContentWidthPx = 20,
            tabCount = 1,
            minTabWidthPx = 112,
            maxTabWidthPx = 188,
            filletPadEndPx = 12,
            visualGapPx = 5,
            addButtonWidthPx = 28
        )
        assertEquals(0, tinyStrip.tabsMaxMeasureWidthPx)
        assertEquals(0, tinyStrip.addButtonStartPx)

        // 3 tabs in 800px: capped at 188 each (content = 564, fillet = 576, + at 569)
        val threeTabs = DesktopInteractionLogic.computeTabStripMetrics(
            stripContentWidthPx = 800,
            tabCount = 3,
            minTabWidthPx = 112,
            maxTabWidthPx = 188,
            filletPadEndPx = 12,
            visualGapPx = 5,
            addButtonWidthPx = 28
        )
        assertEquals(188, threeTabs.tabWidthPx)
        assertFalse(threeTabs.isOverflowing)
        assertEquals(576, threeTabs.tabsMaxMeasureWidthPx)
        assertEquals(569, threeTabs.addButtonStartPx)

        // Exact overflow boundary in 800px (usable = 767): 6 tabs fit (127*6 = 762), 7 tabs overflow (112*7 = 784 > 767)
        val sixTabs = DesktopInteractionLogic.computeTabStripMetrics(
            stripContentWidthPx = 800,
            tabCount = 6,
            minTabWidthPx = 112,
            maxTabWidthPx = 188,
            filletPadEndPx = 12,
            visualGapPx = 5,
            addButtonWidthPx = 28
        )
        assertEquals(127, sixTabs.tabWidthPx)
        assertFalse(sixTabs.isOverflowing)
        assertEquals(774, sixTabs.tabsMaxMeasureWidthPx)
        assertEquals(767, sixTabs.addButtonStartPx)

        val sevenTabs = DesktopInteractionLogic.computeTabStripMetrics(
            stripContentWidthPx = 800,
            tabCount = 7,
            minTabWidthPx = 112,
            maxTabWidthPx = 188,
            filletPadEndPx = 12,
            visualGapPx = 5,
            addButtonWidthPx = 28
        )
        assertEquals(112, sevenTabs.tabWidthPx)
        assertTrue(sevenTabs.isOverflowing)
        assertEquals(767, sevenTabs.tabsMaxMeasureWidthPx)
        assertEquals(772, sevenTabs.addButtonStartPx)

        // Hidden + button (addButtonWidthPx = 0) still reserves filletPadEndPx so last tab is never clipped
        val noAddBtn = DesktopInteractionLogic.computeTabStripMetrics(
            stripContentWidthPx = 800,
            tabCount = 5,
            minTabWidthPx = 112,
            maxTabWidthPx = 188,
            filletPadEndPx = 12,
            visualGapPx = 5,
            addButtonWidthPx = 0
        )
        assertEquals(157, noAddBtn.tabWidthPx)
        assertFalse(noAddBtn.isOverflowing)
        assertEquals(797, noAddBtn.tabsMaxMeasureWidthPx)

        // Defensive edge cases: min > max, negative bounds, Int.MAX_VALUE never throw or overflow
        val invertedBounds = DesktopInteractionLogic.computeTabStripMetrics(
            stripContentWidthPx = 800,
            tabCount = 2,
            minTabWidthPx = 200,
            maxTabWidthPx = 100,
            filletPadEndPx = -5,
            visualGapPx = -3,
            addButtonWidthPx = 28
        )
        assertEquals(200, invertedBounds.tabWidthPx)
        assertTrue(invertedBounds.addButtonStartPx >= 0)

        val negativeMin = DesktopInteractionLogic.computeAdaptiveTabWidthPx(
            stripContentWidthPx = 800,
            tabCount = 0,
            minTabWidthPx = -50,
            maxTabWidthPx = 188,
            addButtonReservePx = 33
        )
        assertEquals(0, negativeMin)

        val extremeOverflow = DesktopInteractionLogic.computeTabStripMetrics(
            stripContentWidthPx = 800,
            tabCount = Int.MAX_VALUE,
            minTabWidthPx = 112,
            maxTabWidthPx = 188,
            filletPadEndPx = 12,
            visualGapPx = 5,
            addButtonWidthPx = Int.MAX_VALUE
        )
        assertEquals(0, extremeOverflow.tabsMaxMeasureWidthPx)
        assertEquals(0, extremeOverflow.addButtonStartPx)
    }

    @Test
    fun narrowDualPaneColumnsGridSpansAndToolbarModesProtect204dpPanes() {
        // Under 320dp (e.g. 204dp tablet dual-pane with sidebar open): hide Size so filename stays >= 110dp
        val ultraNarrow = DesktopInteractionLogic.computeColumnVisibility(204)
        assertFalse(ultraNarrow.showSize)
        assertFalse(ultraNarrow.showModified)
        assertFalse(ultraNarrow.showType)

        // At 320dp: Size returns
        assertTrue(DesktopInteractionLogic.computeColumnVisibility(320).showSize)

        // Adaptive desktop grid spans down to 1/2 columns on narrow dual panes
        assertEquals(1, DesktopInteractionLogic.computeDesktopGridSpanCount(204))
        assertEquals(2, DesktopInteractionLogic.computeDesktopGridSpanCount(340))
        assertEquals(3, DesktopInteractionLogic.computeDesktopGridSpanCount(467))

        // Phone / sw600dp side-by-side portrait dual-pane (~270dp/pane) MUST use 1 spacious column
        // instead of squashing 2-3 mobile grid tiles (which each need >=150dp for icon+name+menu)
        assertEquals(1, DesktopInteractionLogic.computePhoneGridSpanCount(270))
        assertEquals(2, DesktopInteractionLogic.computePhoneGridSpanCount(360))
        assertEquals(2, DesktopInteractionLogic.computePhoneGridSpanCount(412))
        assertEquals(3, DesktopInteractionLogic.computePhoneGridSpanCount(540))

        // Progressive desktop toolbar modes
        assertEquals(
            DesktopInteractionLogic.DesktopToolbarMode.ULTRA_COMPACT,
            DesktopInteractionLogic.computeDesktopToolbarMode(
                paneWidthDp = 204, isSidebarOpen = true, hasActiveTransfers = false
            )
        )
        assertEquals(
            DesktopInteractionLogic.DesktopToolbarMode.COMPACT,
            DesktopInteractionLogic.computeDesktopToolbarMode(
                paneWidthDp = 320, isSidebarOpen = true, hasActiveTransfers = false
            )
        )
        // 410dp landscape dual-pane MUST stay COMPACT whether sidebar is open or closed so breadcrumb never crushes
        assertEquals(
            DesktopInteractionLogic.DesktopToolbarMode.COMPACT,
            DesktopInteractionLogic.computeDesktopToolbarMode(
                paneWidthDp = 410, isSidebarOpen = true, hasActiveTransfers = false
            )
        )
        assertEquals(
            DesktopInteractionLogic.DesktopToolbarMode.COMPACT,
            DesktopInteractionLogic.computeDesktopToolbarMode(
                paneWidthDp = 459, isSidebarOpen = true, hasActiveTransfers = false
            )
        )
        assertEquals(
            DesktopInteractionLogic.DesktopToolbarMode.STANDARD,
            DesktopInteractionLogic.computeDesktopToolbarMode(
                paneWidthDp = 460, isSidebarOpen = true, hasActiveTransfers = false
            )
        )
        assertEquals(
            DesktopInteractionLogic.DesktopToolbarMode.FULL,
            DesktopInteractionLogic.computeDesktopToolbarMode(
                paneWidthDp = 620, isSidebarOpen = true, hasActiveTransfers = false
            )
        )
    }

    @Test
    fun dualPaneShortcutGatingEnforcesPickModeEditTextAndDualPaneState() {
        val singleCtx = ShortcutContext(
            destination = ExplorerDestination.DIRECTORY,
            selectedCount = 1,
            isDualPaneEnabled = false
        )
        assertTrue(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.TOGGLE_DUAL_PANE, singleCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.SWITCH_ACTIVE_PANE, singleCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.COPY_TO_OTHER_PANE, singleCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.MOVE_TO_OTHER_PANE, singleCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.SWAP_PANES, singleCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.MIRROR_PANE, singleCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.COMPARE_PANES, singleCtx))

        val pickCtx = singleCtx.copy(isPickMode = true)
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.TOGGLE_DUAL_PANE, pickCtx))

        val dualCtx = singleCtx.copy(isDualPaneEnabled = true)
        assertTrue(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.SWITCH_ACTIVE_PANE, dualCtx))
        assertTrue(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.COPY_TO_OTHER_PANE, dualCtx))
        assertTrue(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.MOVE_TO_OTHER_PANE, dualCtx))
        assertTrue(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.SWAP_PANES, dualCtx))
        assertTrue(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.MIRROR_PANE, dualCtx))
        assertTrue(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.COMPARE_PANES, dualCtx))

        // EditText focus blocks all dual-pane shortcuts
        val dualEditCtx = dualCtx.copy(isTextFieldFocused = true)
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.TOGGLE_DUAL_PANE, dualEditCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.SWITCH_ACTIVE_PANE, dualEditCtx))
        assertFalse(DesktopInteractionLogic.isShortcutAllowed(ExplorerShortcutAction.SWAP_PANES, dualEditCtx))
    }
}
