/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import com.masticshell.android.files.filelist.DualPaneCompareEngine.ComparableEntry
import com.masticshell.android.files.filelist.DualPaneCompareEngine.CompareStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualPaneCompareEngineTest {

    @Test
    fun comparesUniqueNewerOlderDifferentSizeAndIdenticalWithFatTolerance() {
        val left = listOf(
            ComparableEntry("l1", "OnlyLeft.pdf", false, 1000L, 10_000L),
            ComparableEntry("l2", "Report.docx", false, 2048L, 25_000L),
            ComparableEntry("l3", "SameFat.jpg", false, 5000L, 10_000L),
            ComparableEntry("l4", "DiffSize.bin", false, 4096L, 10_000L),
            ComparableEntry("l5", "Older.txt", false, 100L, 5_000L)
        )
        val right = listOf(
            ComparableEntry("r1", "OnlyRight.pdf", false, 1500L, 10_000L),
            ComparableEntry("r2", "Report.docx", false, 1900L, 20_000L),
            ComparableEntry("r3", "SameFat.jpg", false, 5000L, 11_900L), // 1.9s within 2s FAT tolerance
            ComparableEntry("r4", "DiffSize.bin", false, 8192L, 10_500L), // same mtime within tolerance, different size
            ComparableEntry("r5", "Older.txt", false, 100L, 9_000L)
        )

        val result = DualPaneCompareEngine.compare(left, right)

        assertEquals(CompareStatus.UNIQUE, result.primary.statusByKey["l1"])
        assertEquals(CompareStatus.NEWER, result.primary.statusByKey["l2"])
        assertEquals(CompareStatus.IDENTICAL, result.primary.statusByKey["l3"])
        assertEquals(CompareStatus.DIFFERENT_SIZE, result.primary.statusByKey["l4"])
        assertEquals(CompareStatus.OLDER, result.primary.statusByKey["l5"])

        assertEquals(CompareStatus.UNIQUE, result.secondary.statusByKey["r1"])
        assertEquals(CompareStatus.OLDER, result.secondary.statusByKey["r2"])
        assertEquals(CompareStatus.IDENTICAL, result.secondary.statusByKey["r3"])
        assertEquals(CompareStatus.DIFFERENT_SIZE, result.secondary.statusByKey["r4"])
        assertEquals(CompareStatus.NEWER, result.secondary.statusByKey["r5"])

        assertEquals(1, result.primary.uniqueCount)
        assertEquals(1, result.primary.newerCount)
        assertEquals(1, result.primary.differentSizeCount)
        assertEquals(1, result.primary.identicalCount)

        // selectDifferenceKeys picks UNIQUE + NEWER + DIFFERENT_SIZE, never OLDER or IDENTICAL
        assertEquals(
            setOf("l1", "l2", "l4"),
            DualPaneCompareEngine.selectDifferenceKeys(result.primary)
        )
        assertEquals(
            setOf("r1", "r4", "r5"),
            DualPaneCompareEngine.selectDifferenceKeys(result.secondary)
        )
    }

    @Test
    fun matchingDirectoriesAreAlwaysIdenticalRegardlessOfSizeOrMtime() {
        val left = listOf(
            ComparableEntry("ld1", "Photos", true, 4096L, 50_000L),
            ComparableEntry("ld2", "OnlyLeftDir", true, 4096L, 10_000L)
        )
        val right = listOf(
            ComparableEntry("rd1", "Photos", true, 0L, 1_000L) // SMB/FAT dir reports 0 bytes & different mtime
        )

        val result = DualPaneCompareEngine.compare(left, right)
        assertEquals(CompareStatus.IDENTICAL, result.primary.statusByKey["ld1"])
        assertEquals(CompareStatus.IDENTICAL, result.secondary.statusByKey["rd1"])
        assertEquals(CompareStatus.UNIQUE, result.primary.statusByKey["ld2"])
    }

    @Test
    fun directoryVsFileSameNameReportsTypeMismatchAndIsExcludedFromSyncSelection() {
        val left = listOf(ComparableEntry("l1", "Backup", true, 4096L, 20_000L))
        val right = listOf(ComparableEntry("r1", "Backup", false, 512L, 10_000L))

        val result = DualPaneCompareEngine.compare(left, right)
        assertEquals(CompareStatus.TYPE_MISMATCH, result.primary.statusByKey["l1"])
        assertEquals(CompareStatus.TYPE_MISMATCH, result.secondary.statusByKey["r1"])
        assertEquals(1, result.primary.typeMismatchCount)
        assertTrue(DualPaneCompareEngine.selectDifferenceKeys(result.primary).isEmpty())
        assertTrue(DualPaneCompareEngine.selectDifferenceKeys(result.secondary).isEmpty())
    }

    @Test
    fun zeroRemoteOrArchiveMtimeFallsBackToSizeComparisonInsteadOfFalseNewer() {
        val left = listOf(
            ComparableEntry("l1", "Same.zip", false, 1024L, 50_000L),
            ComparableEntry("l2", "Changed.zip", false, 2048L, 50_000L)
        )
        val right = listOf(
            ComparableEntry("r1", "Same.zip", false, 1024L, 0L),
            ComparableEntry("r2", "Changed.zip", false, 1024L, 0L)
        )

        val result = DualPaneCompareEngine.compare(left, right)
        assertEquals(CompareStatus.IDENTICAL, result.primary.statusByKey["l1"])
        assertEquals(CompareStatus.IDENTICAL, result.secondary.statusByKey["r1"])
        assertEquals(CompareStatus.DIFFERENT_SIZE, result.primary.statusByKey["l2"])
        assertEquals(CompareStatus.DIFFERENT_SIZE, result.secondary.statusByKey["r2"])
    }

    @Test
    fun caseInsensitiveGroupingHandlesIntraPaneCaseCollisionsWithoutDroppingEntries() {
        val left = listOf(
            ComparableEntry("l1", "Readme.md", false, 100L, 10_000L),
            ComparableEntry("l2", "readme.md", false, 200L, 20_000L)
        )
        val right = listOf(
            ComparableEntry("r1", "README.MD", false, 100L, 10_000L)
        )

        val result = DualPaneCompareEngine.compare(left, right, caseInsensitive = true)
        assertEquals(2, result.primary.statusByKey.size)
        assertEquals(CompareStatus.IDENTICAL, result.primary.statusByKey["l1"])
        assertEquals(CompareStatus.NEWER, result.primary.statusByKey["l2"])
        assertEquals(CompareStatus.OLDER, result.secondary.statusByKey["r1"])
    }

    @Test
    fun shouldUseCaseInsensitiveMatchingDetectsExternalStorageSafAndSmb() {
        assertTrue(DualPaneCompareEngine.shouldUseCaseInsensitiveMatching("/storage/emulated/0/Download", "/data/tmp"))
        assertTrue(DualPaneCompareEngine.shouldUseCaseInsensitiveMatching("file:///storage/emulated/0/Download", "file:///data/tmp"))
        assertTrue(DualPaneCompareEngine.shouldUseCaseInsensitiveMatching("/data/tmp", "/storage/ABCD-1234/Photos"))
        assertTrue(DualPaneCompareEngine.shouldUseCaseInsensitiveMatching("file:///data/tmp", "file:///storage/ABCD-1234/Photos"))
        assertTrue(DualPaneCompareEngine.shouldUseCaseInsensitiveMatching("content://com.android.externalstorage/tree/1", "/tmp"))
        assertTrue(DualPaneCompareEngine.shouldUseCaseInsensitiveMatching("smb://nas/share", "/tmp"))
        assertFalse(DualPaneCompareEngine.shouldUseCaseInsensitiveMatching("/data/local/tmp", "/system/etc"))
        assertFalse(DualPaneCompareEngine.shouldUseCaseInsensitiveMatching("archive:///storage/emulated/0/a.zip", "file:///data/tmp"))
    }
}
