/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.filelist.DualPaneLogic.PaneId

/**
 * In-process Drag & Drop payload attached via [androidx.core.view.ViewCompat.startDragAndDrop]'s
 * localState. Never crosses binder IPC (avoiding TransactionTooLargeException on large
 * multi-selections) and carries [sourcePaneId] + [isTouchDrag] so cross-pane & Trash drops clean
 * up the exact source pane and present Solid Explorer-style touch confirmation sheets.
 */
data class DesktopDragPayload(
    val files: List<FileItem>,
    val sourceDestination: ExplorerDestination,
    val sourcePaneId: PaneId = PaneId.PRIMARY,
    val isTouchDrag: Boolean = false
)
