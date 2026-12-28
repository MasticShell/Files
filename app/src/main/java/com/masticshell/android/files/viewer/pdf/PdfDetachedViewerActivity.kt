/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

/**
 * Isolated detached PDF viewer window (singleTop + documentLaunchMode="intoExisting",
 * keyed by masticshell-window://pdf/<windowId>). Shares all UI and logic with PdfViewerActivity.
 */
class PdfDetachedViewerActivity : PdfViewerActivity() {
    override val isDetachedWindow: Boolean = true
}
