/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.view.View
import android.widget.FrameLayout
import java8.nio.file.Path
import com.masticshell.android.files.filelist.DualPaneLogic.PaneId
import com.masticshell.android.files.trash.TrashEntry

/**
 * Contract implemented by [FileListActivity] so Primary and Secondary [FileListFragment] panes
 * coordinate cleanly with the shared navigation drawer/sidebar, center action rail, Compare mode,
 * keyboard modifiers, and cross-pane Drag & Drop without coupling panes directly to each other.
 */
interface DualPaneHost {
    val dualPaneViewModel: DualPaneViewModel
    val isActivityPickMode: Boolean
    val sharedDesktopRootOverlayHost: FrameLayout?
    val sharedDesktopContextMenuAnchor: View?

    fun isLayoutDragInProgress(): Boolean
    fun openMobileDrawer()
    fun closeMobileDrawer()
    fun isMobileDrawerOpen(): Boolean
    fun setDrawerDragLocked(locked: Boolean)

    fun toggleDesktopSidebar()
    fun isDesktopSidebarOpen(): Boolean
    fun onDesktopTabBarVisibilityChanged()

    fun requestActivatePane(paneId: PaneId)
    fun toggleDualPane()
    fun openPathInOtherPane(path: Path, fromPane: PaneId?)
    fun openDestinationInOtherPane(destination: ExplorerDestination, fromPane: PaneId?)

    fun requestCopySelectedToOppositePane(preferredSource: PaneId? = null)
    fun requestMoveSelectedToOppositePane(preferredSource: PaneId? = null)
    fun requestSwapPanes()
    fun requestMirrorPane(fromPane: PaneId? = null)
    fun requestToggleCompareMode()
    fun requestSelectCompareDifferences(paneId: PaneId)
    fun requestJumpNextCompareDifference(paneId: PaneId)

    fun onPaneDragDroppedOnTab(targetPane: PaneId, tabIndex: Int, payload: DesktopDragPayload)
    fun clearSelectionInPane(paneId: PaneId)
    fun handlePaneTrashDrop(payload: DesktopDragPayload)

    fun isCtrlKeyHeld(): Boolean
    fun isShiftKeyHeld(): Boolean
    fun notifyBackStateChanged()
    fun openTransfersDialog()
    fun onFragmentSearchCollapsed(paneId: PaneId)
    fun showFallbackTrashUndo(message: CharSequence, entries: List<TrashEntry>)
}
