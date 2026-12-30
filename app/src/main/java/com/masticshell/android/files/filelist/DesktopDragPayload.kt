/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import com.masticshell.android.files.file.FileItem

/**
 * In-process Drag & Drop payload attached via [android.view.View.startDragAndDrop]'s localState.
 * Never crosses binder IPC (avoiding TransactionTooLargeException on large multi-selections).
 */
data class DesktopDragPayload(
    val files: List<FileItem>,
    val sourceDestination: ExplorerDestination
)
