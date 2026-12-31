/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import com.masticshell.android.files.filelist.DesktopInteractionLogic.DragSourceItem
import kotlin.math.roundToInt

/**
 * Pure Kotlin decision logic for Dual-Panel mode: split mode resolution across phone/tablet/PC,
 * divider clamping and pixel sizing, smart transfer source resolution (MAJ-1), symmetrical arrow
 * direction (LTR/RTL & horizontal/vertical), alias path canonicalization (/sdcard -> emulated/0),
 * cross-pane transfer validation, spring-loaded folder hover guards, and rail compact folding.
 * Zero Android dependencies so every invariant is deterministically verified on JVM.
 */
object DualPaneLogic {
    const val DEFAULT_SPLIT_RATIO = 0.5f
    const val MIN_SPLIT_RATIO = 0.25f
    const val MAX_SPLIT_RATIO = 0.75f
    const val SPRING_LOAD_HOVER_DELAY_MS = 800L
    const val SPRING_LOAD_COOLDOWN_MS = 600L
    const val TAB_HOVER_SWITCH_DELAY_MS = 600L
    const val RAIL_COMPACT_THRESHOLD_DP = 340

    enum class PaneId {
        PRIMARY,
        SECONDARY;

        fun opposite(): PaneId = when (this) {
            PRIMARY -> SECONDARY
            SECONDARY -> PRIMARY
        }
    }

    enum class PhoneDualPaneLayout {
        SPLIT_VERTICAL,
        SINGLE_SWITCH
    }

    enum class ResolvedSplitMode {
        SINGLE,
        SPLIT_HORIZONTAL,
        SPLIT_VERTICAL,
        SINGLE_SWITCH
    }

    enum class TransferArrowDirection {
        RIGHT,
        LEFT,
        DOWN,
        UP
    }

    data class TransferDirection(
        val sourcePane: PaneId,
        val targetPane: PaneId,
        val selectedCount: Int
    )

    enum class CrossPaneTransferRejection {
        NONE,
        NO_SELECTION,
        TARGET_NOT_DIRECTORY,
        TARGET_READ_ONLY,
        SAME_DIRECTORY,
        SELF_OR_DESCENDANT,
        SOURCE_READ_ONLY_FOR_MOVE,
        SOURCE_ARCHIVE_FOR_MOVE
    }

    data class CrossPaneTransferDecision(
        val allowed: Boolean,
        val rejection: CrossPaneTransferRejection,
        val actionablePaths: List<String> = emptyList()
    )

    fun resolveSplitMode(
        isDualPaneEnabled: Boolean,
        isDesktopSplitLayout: Boolean,
        screenWidthDp: Int,
        isLandscape: Boolean,
        phonePortraitLayout: PhoneDualPaneLayout
    ): ResolvedSplitMode {
        if (!isDualPaneEnabled) return ResolvedSplitMode.SINGLE
        if (isDesktopSplitLayout || isLandscape || screenWidthDp >= 600) {
            return ResolvedSplitMode.SPLIT_HORIZONTAL
        }
        return when (phonePortraitLayout) {
            PhoneDualPaneLayout.SINGLE_SWITCH -> ResolvedSplitMode.SINGLE_SWITCH
            PhoneDualPaneLayout.SPLIT_VERTICAL -> ResolvedSplitMode.SPLIT_VERTICAL
        }
    }

    fun clampSplitRatio(
        ratio: Float,
        minRatio: Float = MIN_SPLIT_RATIO,
        maxRatio: Float = MAX_SPLIT_RATIO
    ): Float {
        if (ratio.isNaN() || ratio.isInfinite()) return DEFAULT_SPLIT_RATIO
        val lo = minRatio.coerceIn(0.1f, 0.9f)
        val hi = maxRatio.coerceIn(lo, 0.9f)
        return ratio.coerceIn(lo, hi)
    }

    fun computeSplitSizesPx(
        totalPx: Int,
        dividerPx: Int,
        splitRatio: Float,
        minPanePx: Int
    ): Pair<Int, Int> {
        val available = (totalPx - dividerPx.coerceAtLeast(0)).coerceAtLeast(0)
        if (available <= 0) return 0 to 0
        val safeMin = minPanePx.coerceAtLeast(0)
        if (available < safeMin * 2) {
            val first = available / 2
            return first to (available - first)
        }
        val ratio = clampSplitRatio(splitRatio)
        val rawFirst = (available * ratio).roundToInt()
        val first = rawFirst.coerceIn(safeMin, available - safeMin)
        return first to (available - first)
    }

    /**
     * MAJ-1: Smart Transfer Source Resolution.
     * If the active pane has a selection, transfer Active -> Opposite.
     * If the active pane has NO selection (e.g., user selected files in Pane 1 then tapped Pane 2
     * to browse the destination folder) and the opposite pane DOES have a selection, automatically
     * orient Opposite -> Active so Copy/Move remain immediately usable.
     */
    fun resolveTransferDirection(
        activePane: PaneId,
        primarySelectedCount: Int,
        secondarySelectedCount: Int
    ): TransferDirection {
        val pCount = primarySelectedCount.coerceAtLeast(0)
        val sCount = secondarySelectedCount.coerceAtLeast(0)
        val activeCount = if (activePane == PaneId.PRIMARY) pCount else sCount
        val opposite = activePane.opposite()
        val oppositeCount = if (opposite == PaneId.PRIMARY) pCount else sCount
        return when {
            activeCount > 0 -> TransferDirection(activePane, opposite, activeCount)
            oppositeCount > 0 -> TransferDirection(opposite, activePane, oppositeCount)
            else -> TransferDirection(activePane, opposite, 0)
        }
    }

    fun resolveTransferArrowDirection(
        sourcePane: PaneId,
        splitMode: ResolvedSplitMode,
        isRtl: Boolean
    ): TransferArrowDirection =
        when (splitMode) {
            ResolvedSplitMode.SPLIT_VERTICAL -> {
                if (sourcePane == PaneId.PRIMARY) {
                    TransferArrowDirection.DOWN
                } else {
                    TransferArrowDirection.UP
                }
            }
            ResolvedSplitMode.SPLIT_HORIZONTAL,
            ResolvedSplitMode.SINGLE_SWITCH,
            ResolvedSplitMode.SINGLE -> {
                val pointsToEnd = sourcePane == PaneId.PRIMARY
                if (isRtl) {
                    if (pointsToEnd) TransferArrowDirection.LEFT else TransferArrowDirection.RIGHT
                } else {
                    if (pointsToEnd) TransferArrowDirection.RIGHT else TransferArrowDirection.LEFT
                }
            }
        }

    fun normalizeAliasPath(
        rawPath: String,
        primaryExternalRoot: String = "/storage/emulated/0"
    ): String {
        val stripped = stripTrailingSlashes(rawPath)
        val canonicalRoot = stripTrailingSlashes(primaryExternalRoot)
        val aliases = listOf("/sdcard", "/mnt/sdcard", "/storage/self/primary")
        for (alias in aliases) {
            if (stripped == alias) return canonicalRoot
            if (stripped.startsWith("$alias/")) {
                return "$canonicalRoot${stripped.substring(alias.length)}"
            }
        }
        return stripped
    }

    /**
     * Checks whether two directory paths resolve to the same physical directory, accounting
     * for Android external storage aliases (/sdcard, /mnt/sdcard, /storage/self/primary) on
     * Linux filesystems while comparing exact URIs for non-Linux providers (SAF/SMB/FTP/Archive).
     */
    fun areSameDirectory(
        firstPath: String,
        firstUri: String,
        firstIsLinux: Boolean,
        secondPath: String,
        secondUri: String,
        secondIsLinux: Boolean,
        primaryExternalRoot: String = "/storage/emulated/0"
    ): Boolean =
        if (firstIsLinux && secondIsLinux) {
            normalizeAliasPath(firstPath, primaryExternalRoot) ==
                normalizeAliasPath(secondPath, primaryExternalRoot)
        } else {
            firstUri == secondUri
        }

    fun evaluateCrossPaneTransfer(
        sources: List<DragSourceItem>,
        targetDestination: ExplorerDestination,
        targetPath: String?,
        targetIsReadOnly: Boolean,
        isMove: Boolean,
        primaryExternalRoot: String = "/storage/emulated/0"
    ): CrossPaneTransferDecision {
        if (sources.isEmpty()) {
            return CrossPaneTransferDecision(false, CrossPaneTransferRejection.NO_SELECTION)
        }
        if (targetDestination != ExplorerDestination.DIRECTORY || targetPath.isNullOrBlank()) {
            return CrossPaneTransferDecision(false, CrossPaneTransferRejection.TARGET_NOT_DIRECTORY)
        }
        if (targetIsReadOnly) {
            return CrossPaneTransferDecision(false, CrossPaneTransferRejection.TARGET_READ_ONLY)
        }
        if (isMove) {
            if (sources.any { it.isArchive }) {
                return CrossPaneTransferDecision(false, CrossPaneTransferRejection.SOURCE_ARCHIVE_FOR_MOVE)
            }
            if (sources.any { it.isReadOnly }) {
                return CrossPaneTransferDecision(false, CrossPaneTransferRejection.SOURCE_READ_ONLY_FOR_MOVE)
            }
        }

        val canonicalTarget = normalizeAliasPath(targetPath, primaryExternalRoot)
        for (item in sources) {
            if (item.isDirectory) {
                val canonicalSource = normalizeAliasPath(item.normalizedPath, primaryExternalRoot)
                if (DesktopInteractionLogic.isSelfOrDescendant(canonicalSource, canonicalTarget)) {
                    return CrossPaneTransferDecision(false, CrossPaneTransferRejection.SELF_OR_DESCENDANT)
                }
            }
        }

        val actionable = sources.filter { item ->
            val canonicalParent = item.parentPath?.let { normalizeAliasPath(it, primaryExternalRoot) }
            canonicalParent == null || canonicalParent != canonicalTarget
        }
        if (actionable.isEmpty()) {
            return CrossPaneTransferDecision(false, CrossPaneTransferRejection.SAME_DIRECTORY)
        }
        return CrossPaneTransferDecision(
            allowed = true,
            rejection = CrossPaneTransferRejection.NONE,
            actionablePaths = actionable.map { it.normalizedPath }
        )
    }

    fun shouldAutoOpenHoverFolder(
        hoveredPath: String?,
        isDirectory: Boolean,
        draggedDirectoryPaths: List<String>,
        lastAutoOpenedPath: String?,
        elapsedSinceLastAutoOpenMs: Long,
        pointerMovedSinceLastAutoOpen: Boolean,
        primaryExternalRoot: String = "/storage/emulated/0"
    ): Boolean {
        if (!isDirectory || hoveredPath.isNullOrBlank()) return false
        val canonicalHovered = normalizeAliasPath(hoveredPath, primaryExternalRoot)
        if (lastAutoOpenedPath != null) {
            val canonicalLast = normalizeAliasPath(lastAutoOpenedPath, primaryExternalRoot)
            if (canonicalHovered == canonicalLast) return false
            if (!pointerMovedSinceLastAutoOpen) return false
            if (elapsedSinceLastAutoOpenMs < SPRING_LOAD_COOLDOWN_MS) return false
        }
        for (dirPath in draggedDirectoryPaths) {
            val canonicalDragged = normalizeAliasPath(dirPath, primaryExternalRoot)
            if (DesktopInteractionLogic.isSelfOrDescendant(canonicalDragged, canonicalHovered)) {
                return false
            }
        }
        return true
    }

    fun isRailCompactMode(axisDp: Int): Boolean = axisDp < RAIL_COMPACT_THRESHOLD_DP

    fun computeNextTabIdAfterImport(currentNextId: Long, importedIds: List<Long>): Long {
        val maxImported = importedIds.maxOrNull() ?: 0L
        return maxOf(currentNextId, maxImported + 1L, 1L)
    }

    private fun stripTrailingSlashes(path: String): String {
        if (path.isEmpty()) return path
        var end = path.length
        while (end > 1 && path[end - 1] == '/') {
            end--
        }
        return path.substring(0, end)
    }
}
