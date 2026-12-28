/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

/**
 * Isolated detached Text Editor window (singleTop + documentLaunchMode="intoExisting",
 * keyed by masticshell-window://text/<windowId>). Shares all UI and logic with TextEditorActivity.
 */
class TextEditorDetachedActivity : TextEditorActivity() {
    override val isDetachedWindow: Boolean = true
}
