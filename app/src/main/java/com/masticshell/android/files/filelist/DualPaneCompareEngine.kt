/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import java.util.Locale
import kotlin.math.abs

/**
 * Pure Kotlin directory comparison engine for Dual-Panel Compare Folders (Shift+F2).
 * Handles FAT/exFAT 2-second timestamp tolerance, matching directories (always IDENTICAL),
 * dir-vs-file collisions (TYPE_MISMATCH, excluded from sync selection), zero remote/archive
 * timestamps (safe fallback to byte-size comparison), and intra-pane case collisions.
 */
object DualPaneCompareEngine {
    const val FAT_TIMESTAMP_TOLERANCE_MS = 2_000L

    enum class CompareStatus {
        UNIQUE,
        NEWER,
        OLDER,
        DIFFERENT_SIZE,
        TYPE_MISMATCH,
        IDENTICAL
    }

    data class ComparableEntry(
        val key: String,
        val name: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val lastModifiedMs: Long
    )

    data class ComparePaneSummary(
        val statusByKey: Map<String, CompareStatus>,
        val uniqueCount: Int,
        val newerCount: Int,
        val olderCount: Int,
        val differentSizeCount: Int,
        val typeMismatchCount: Int,
        val identicalCount: Int
    ) {
        val totalActionableDiffs: Int
            get() = uniqueCount + newerCount + differentSizeCount
    }

    data class DualPaneCompareResult(
        val primary: ComparePaneSummary,
        val secondary: ComparePaneSummary
    )

    fun compare(
        primaryEntries: List<ComparableEntry>,
        secondaryEntries: List<ComparableEntry>,
        caseInsensitive: Boolean = false,
        timestampToleranceMs: Long = FAT_TIMESTAMP_TOLERANCE_MS
    ): DualPaneCompareResult {
        val tolerance = timestampToleranceMs.coerceAtLeast(0L)
        val primaryGroups = groupByNormalizedName(primaryEntries, caseInsensitive)
        val secondaryGroups = groupByNormalizedName(secondaryEntries, caseInsensitive)

        val primarySummary = evaluateSide(primaryEntries, secondaryGroups, caseInsensitive, tolerance)
        val secondarySummary = evaluateSide(secondaryEntries, primaryGroups, caseInsensitive, tolerance)
        return DualPaneCompareResult(primary = primarySummary, secondary = secondarySummary)
    }

    fun selectDifferenceKeys(summary: ComparePaneSummary): Set<String> =
        summary.statusByKey.entries
            .asSequence()
            .filter { (_, status) ->
                status == CompareStatus.UNIQUE ||
                    status == CompareStatus.NEWER ||
                    status == CompareStatus.DIFFERENT_SIZE
            }
            .map { it.key }
            .toSet()

    fun shouldUseCaseInsensitiveMatching(primaryPath: String, secondaryPath: String): Boolean =
        isCaseInsensitivePath(primaryPath) || isCaseInsensitivePath(secondaryPath)

    private fun isCaseInsensitivePath(path: String): Boolean {
        val lower = path.lowercase(Locale.ROOT)
        return lower.startsWith("/storage/emulated/") ||
            lower == "/storage/emulated" ||
            lower.startsWith("/storage/") ||
            lower.startsWith("/sdcard") ||
            lower.startsWith("/mnt/sdcard") ||
            lower.startsWith("file:///storage/emulated/") ||
            lower == "file:///storage/emulated" ||
            lower.startsWith("file:///storage/") ||
            lower.startsWith("file:///sdcard") ||
            lower.startsWith("file:///mnt/sdcard") ||
            lower.startsWith("content://") ||
            lower.startsWith("smb://")
    }

    private fun groupByNormalizedName(
        entries: List<ComparableEntry>,
        caseInsensitive: Boolean
    ): Map<String, List<ComparableEntry>> {
        val map = LinkedHashMap<String, MutableList<ComparableEntry>>(entries.size)
        for (entry in entries) {
            val lookup = normalizeName(entry.name, caseInsensitive)
            map.getOrPut(lookup) { mutableListOf() }.add(entry)
        }
        return map
    }

    private fun evaluateSide(
        entries: List<ComparableEntry>,
        oppositeGroups: Map<String, List<ComparableEntry>>,
        caseInsensitive: Boolean,
        toleranceMs: Long
    ): ComparePaneSummary {
        val statuses = LinkedHashMap<String, CompareStatus>(entries.size)
        var uniqueCount = 0
        var newerCount = 0
        var olderCount = 0
        var diffSizeCount = 0
        var mismatchCount = 0
        var identicalCount = 0

        for (entry in entries) {
            val lookup = normalizeName(entry.name, caseInsensitive)
            val candidates = oppositeGroups[lookup]
            val status = if (candidates.isNullOrEmpty()) {
                CompareStatus.UNIQUE
            } else {
                compareAgainstCandidates(entry, candidates, toleranceMs)
            }
            statuses[entry.key] = status
            when (status) {
                CompareStatus.UNIQUE -> uniqueCount++
                CompareStatus.NEWER -> newerCount++
                CompareStatus.OLDER -> olderCount++
                CompareStatus.DIFFERENT_SIZE -> diffSizeCount++
                CompareStatus.TYPE_MISMATCH -> mismatchCount++
                CompareStatus.IDENTICAL -> identicalCount++
            }
        }
        return ComparePaneSummary(
            statusByKey = statuses,
            uniqueCount = uniqueCount,
            newerCount = newerCount,
            olderCount = olderCount,
            differentSizeCount = diffSizeCount,
            typeMismatchCount = mismatchCount,
            identicalCount = identicalCount
        )
    }

    private fun compareAgainstCandidates(
        entry: ComparableEntry,
        candidates: List<ComparableEntry>,
        toleranceMs: Long
    ): CompareStatus {
        // Prefer exact-case match when multiple case-colliding entries exist on the opposite side;
        // otherwise pick the newest same-type candidate so newer collisions are never masked.
        val bestMatch = candidates.firstOrNull { it.name == entry.name }
            ?: candidates
                .filter { it.isDirectory == entry.isDirectory }
                .maxWithOrNull(compareBy<ComparableEntry> { it.lastModifiedMs }.thenBy { it.sizeBytes })
            ?: candidates.first()

        if (entry.isDirectory != bestMatch.isDirectory) {
            return CompareStatus.TYPE_MISMATCH
        }
        if (entry.isDirectory && bestMatch.isDirectory) {
            return CompareStatus.IDENTICAL
        }

        // File vs File: if both timestamps are valid (> 0) and differ beyond FAT tolerance,
        // pick NEWER / OLDER before size comparison so older pane never overwrites newer pane.
        if (entry.lastModifiedMs > 0L && bestMatch.lastModifiedMs > 0L) {
            val delta = entry.lastModifiedMs - bestMatch.lastModifiedMs
            if (abs(delta) > toleranceMs) {
                return if (delta > 0L) CompareStatus.NEWER else CompareStatus.OLDER
            }
        }
        if (entry.sizeBytes != bestMatch.sizeBytes) {
            return CompareStatus.DIFFERENT_SIZE
        }
        return CompareStatus.IDENTICAL
    }

    private fun normalizeName(name: String, caseInsensitive: Boolean): String =
        if (caseInsensitive) name.lowercase(Locale.ROOT) else name
}
