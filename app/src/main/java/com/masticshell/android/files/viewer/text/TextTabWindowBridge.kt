/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import com.masticshell.android.files.viewer.DocumentIdentity
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

data class TextSaveAsConflict(
    val windowId: String,
    val tabId: String,
    val displayName: String,
    val isModified: Boolean,
    val isWriting: Boolean
)

/**
 * Lightweight main-process observer bridge across live TextEditor windows.
 * Used strictly for cross-window Save-As collision detection & clean tab closure
 * (never used for Activity launching or moveToFront).
 */
object TextTabWindowBridge {
    private val windows = ConcurrentHashMap<String, WeakReference<TextEditorFragment>>()

    fun register(windowId: String, fragment: TextEditorFragment) {
        if (windowId.isBlank()) return
        windows[windowId] = WeakReference(fragment)
    }

    fun unregister(windowId: String, fragment: TextEditorFragment) {
        val ref = windows[windowId]
        if (ref != null && (ref.get() === fragment || ref.get() == null)) {
            windows.remove(windowId, ref)
        }
    }

    fun findSaveAsConflicts(
        targetIdentity: DocumentIdentity,
        excludeWindowId: String,
        excludeTabId: String
    ): List<TextSaveAsConflict> {
        if (targetIdentity.canonicalKey.isBlank()) return emptyList()
        val out = mutableListOf<TextSaveAsConflict>()
        val iter = windows.entries.iterator()
        while (iter.hasNext()) {
            val (wid, ref) = iter.next()
            val frag = ref.get()
            if (frag == null || !frag.isAdded) {
                iter.remove()
                continue
            }
            out += frag.findMatchingTabsForSaveAs(
                targetIdentity = targetIdentity,
                excludeTabId = if (wid == excludeWindowId) excludeTabId else null
            )
        }
        return out
    }

    fun closeConflictingTabSilently(windowId: String, tabId: String) {
        val frag = windows[windowId]?.get() ?: return
        if (frag.isAdded) {
            frag.closeTabSilentlyFromConflict(tabId)
        }
    }
}
