/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabNavigationHistoryTest {

    @Test
    fun pushBackForwardAndTruncateForwardStack() {
        val history = TabNavigationHistory<String>()
        assertFalse(history.canGoBack)
        assertFalse(history.canGoForward)

        history.push(ExplorerDestination.HOME, null, null, "Home")
        history.push(ExplorerDestination.DIRECTORY, "/storage/emulated/0", "/storage/emulated/0", "Internal")
        history.push(ExplorerDestination.DIRECTORY, "/storage/emulated/0/Docs", "/storage/emulated/0/Docs", "Docs")

        assertEquals(3, history.size)
        assertTrue(history.canGoBack)
        assertFalse(history.canGoForward)
        assertEquals("Docs", history.current?.displayTitle)

        val back1 = history.goBack()
        assertEquals("/storage/emulated/0", back1?.payload)
        assertTrue(history.canGoBack)
        assertTrue(history.canGoForward)

        val back2 = history.goBack()
        assertEquals(ExplorerDestination.HOME, back2?.destination)
        assertFalse(history.canGoBack)
        assertTrue(history.canGoForward)

        val fwd1 = history.goForward()
        assertEquals("/storage/emulated/0", fwd1?.pathKey)

        // Pushing a new destination truncates the forward branch ("Docs")
        history.push(ExplorerDestination.FAVORITES, null, null, "Favorites")
        assertFalse(history.canGoForward)
        assertEquals(3, history.size)
        assertEquals(ExplorerDestination.FAVORITES, history.current?.destination)
    }

    @Test
    fun deduplicatesConsecutiveIdenticalEntriesAndUpdatesPayload() {
        val history = TabNavigationHistory<String>()
        val first = history.push(ExplorerDestination.DIRECTORY, "/a", "live1", "A")
        val second = history.push(ExplorerDestination.DIRECTORY, "/a", "live2", "A Renamed")

        assertEquals(1, history.size)
        assertEquals(first.id, second.id)
        assertEquals("live2", history.current?.payload)
        assertEquals("A Renamed", history.current?.displayTitle)
    }

    @Test
    fun syncBackIfMatchesMovesCursorWithoutDestroyingForwardStack() {
        val history = TabNavigationHistory<String>()
        history.push(ExplorerDestination.HOME, null, null, "Home")
        history.push(ExplorerDestination.DIRECTORY, "/a", "/a", "A")
        history.push(ExplorerDestination.DIRECTORY, "/a/b", "/a/b", "B")

        assertEquals(ExplorerDestination.DIRECTORY, history.goBack()?.destination)
        assertEquals("/a", history.current?.pathKey)
        assertTrue(history.canGoForward)

        // System Back from /a to Home matches peekBack() -> moves cursor cleanly & preserves /a/b forward!
        assertTrue(history.syncBackIfMatches(ExplorerDestination.HOME, null))
        assertEquals(ExplorerDestination.HOME, history.current?.destination)
        assertTrue(history.canGoForward)
        assertEquals("/a", history.peekForward()?.pathKey)

        // Non-matching target returns false and leaves cursor unchanged
        assertFalse(history.syncBackIfMatches(ExplorerDestination.TRASH, null))
        assertEquals(ExplorerDestination.HOME, history.current?.destination)
    }

    @Test
    fun enforcesMaxEntriesCapAndKeepsValidCursor() {
        val history = TabNavigationHistory<Int>(maxEntries = 4)
        for (i in 1..6) {
            history.push(ExplorerDestination.DIRECTORY, "/d$i", i, "D$i")
        }
        assertEquals(4, history.size)
        assertEquals("/d6", history.current?.pathKey)
        assertEquals("/d5", history.goBack()?.pathKey)
        assertEquals("/d4", history.goBack()?.pathKey)
        assertEquals("/d3", history.goBack()?.pathKey)
        assertNull(history.goBack())
    }

    @Test
    fun copyCreatesIndependentDeepClone() {
        val original = TabNavigationHistory<String>()
        original.push(ExplorerDestination.HOME, null, null, "Home")
        original.push(ExplorerDestination.DIRECTORY, "/docs", "/docs", "Docs")

        val clone = original.copy()
        clone.goBack()
        clone.push(ExplorerDestination.TRASH, null, null, "Trash")

        assertEquals("/docs", original.current?.pathKey)
        assertEquals(ExplorerDestination.TRASH, clone.current?.destination)
        assertNotEquals(original.current?.destination, clone.current?.destination)
    }

    @Test
    fun replaceCurrentOverwritesCurrentWithoutGrowingStack() {
        val history = TabNavigationHistory<String>()
        history.push(ExplorerDestination.HOME, null, null, "Home")
        history.push(ExplorerDestination.DIRECTORY, "/old", "/old", "Old")

        history.replaceCurrent(ExplorerDestination.DIRECTORY, "/new", "/new", "New")
        assertEquals(2, history.size)
        assertEquals("/new", history.current?.pathKey)
        assertEquals(ExplorerDestination.HOME, history.goBack()?.destination)
    }

    @Test
    fun syncBackOnEmptyOrRootAndAllEntryIdsEvictionWorkCleanly() {
        val history = TabNavigationHistory<String>(maxEntries = 3)
        assertFalse(history.syncBackIfMatches(ExplorerDestination.HOME, null))
        val e1 = history.push(ExplorerDestination.HOME, null, null, "Home")
        assertFalse(history.syncBackIfMatches(ExplorerDestination.HOME, null))
        val e2 = history.push(ExplorerDestination.DIRECTORY, "/a", "/a", "A")
        val e3 = history.push(ExplorerDestination.DIRECTORY, "/b", "/b", "B")
        val e4 = history.push(ExplorerDestination.DIRECTORY, "/c", "/c", "C")
        // e1 evicted by maxEntries = 3
        assertEquals(setOf(e2.id, e3.id, e4.id), history.allEntryIds())
        // Go back to /a, push /d -> e4 evicted by forward truncation
        history.goBack()
        history.goBack()
        val e5 = history.push(ExplorerDestination.DIRECTORY, "/d", "/d", "D")
        assertEquals(setOf(e2.id, e5.id), history.allEntryIds())
    }
}
