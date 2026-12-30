/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

/**
 * Pure Kotlin per-tab back/forward navigation history (zero Android dependencies).
 * Keeps live path payloads in memory without URI round-trip loss, deduplicates consecutive
 * identical targets, truncates forward branch on new navigation, and supports lockstep sync
 * with Android system Back.
 */
class TabNavigationHistory<P>(
    private val maxEntries: Int = MAX_ENTRIES
) {
    data class HistoryEntry<P>(
        val id: Long,
        val destination: ExplorerDestination,
        val pathKey: String?,
        val payload: P?,
        val displayTitle: String
    )

    private val entries = mutableListOf<HistoryEntry<P>>()
    private var cursor: Int = -1
    private var nextEntryId: Long = 1L

    val canGoBack: Boolean
        get() = cursor > 0

    val canGoForward: Boolean
        get() = cursor in 0 until (entries.size - 1)

    val size: Int
        get() = entries.size

    val currentIndex: Int
        get() = cursor

    val current: HistoryEntry<P>?
        get() = entries.getOrNull(cursor)

    fun peekBack(): HistoryEntry<P>? =
        if (cursor > 0) entries[cursor - 1] else null

    fun peekForward(): HistoryEntry<P>? =
        if (cursor in 0 until (entries.size - 1)) entries[cursor + 1] else null

    fun push(
        destination: ExplorerDestination,
        pathKey: String?,
        payload: P?,
        displayTitle: String
    ): HistoryEntry<P> {
        val cur = current
        if (cur != null && cur.destination == destination && cur.pathKey == pathKey) {
            val updated = cur.copy(payload = payload, displayTitle = displayTitle)
            entries[cursor] = updated
            return updated
        }
        while (entries.size - 1 > cursor) {
            entries.removeAt(entries.lastIndex)
        }
        val entry = HistoryEntry(
            id = nextEntryId++,
            destination = destination,
            pathKey = pathKey,
            payload = payload,
            displayTitle = displayTitle
        )
        entries += entry
        cursor = entries.lastIndex
        val cap = maxEntries.coerceAtLeast(1)
        if (entries.size > cap) {
            val overflow = entries.size - cap
            repeat(overflow) { entries.removeAt(0) }
            cursor = (cursor - overflow).coerceAtLeast(0)
        }
        return entry
    }

    fun replaceCurrent(
        destination: ExplorerDestination,
        pathKey: String?,
        payload: P?,
        displayTitle: String
    ): HistoryEntry<P> {
        val cur = current ?: return push(destination, pathKey, payload, displayTitle)
        val sameTarget = cur.destination == destination && cur.pathKey == pathKey
        val entry = HistoryEntry(
            id = if (sameTarget) cur.id else nextEntryId++,
            destination = destination,
            pathKey = pathKey,
            payload = payload,
            displayTitle = displayTitle
        )
        entries[cursor] = entry
        return entry
    }

    fun goBack(): HistoryEntry<P>? {
        if (!canGoBack) return null
        cursor -= 1
        return entries[cursor]
    }

    fun goForward(): HistoryEntry<P>? {
        if (!canGoForward) return null
        cursor += 1
        return entries[cursor]
    }

    /**
     * Synchronizes the history cursor backward when Android system Back navigates to the same
     * entry as [peekBack], preserving the forward stack and avoiding Back loops.
     */
    fun syncBackIfMatches(destination: ExplorerDestination, pathKey: String?): Boolean {
        val prev = peekBack() ?: return false
        if (prev.destination == destination && prev.pathKey == pathKey) {
            cursor -= 1
            return true
        }
        return false
    }

    fun copy(): TabNavigationHistory<P> =
        TabNavigationHistory<P>(maxEntries).also { clone ->
            clone.entries.addAll(entries)
            clone.cursor = cursor
            clone.nextEntryId = nextEntryId
        }

    fun allEntryIds(): Set<Long> =
        entries.mapTo(HashSet(entries.size)) { it.id }

    companion object {
        const val MAX_ENTRIES = 64
    }
}
