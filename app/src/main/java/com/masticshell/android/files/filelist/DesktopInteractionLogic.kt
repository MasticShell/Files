/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import java.io.ByteArrayOutputStream
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin decision logic for desktop mouse/touch/stylus interaction, keyboard shortcut gating,
 * progressive column layout, drag-and-drop validation, interactive path resolution, and status bar math.
 * Zero Android dependencies so every invariant is deterministically verified on JVM.
 */
object DesktopInteractionLogic {
    const val TOOL_TYPE_UNKNOWN = 0
    const val TOOL_TYPE_FINGER = 1
    const val TOOL_TYPE_STYLUS = 2
    const val TOOL_TYPE_MOUSE = 3
    const val SOURCE_MOUSE = 0x00002002

    private val NON_FILE_URI_SCHEME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")

    enum class PointerClickAction {
        OPEN,
        SELECT_SINGLE,
        TOGGLE_ITEM,
        SELECT_RANGE
    }

    data class DesktopColumnVisibility(
        val showSize: Boolean,
        val showModified: Boolean,
        val showType: Boolean
    )

    enum class DesktopToolbarMode {
        FULL,
        STANDARD,
        COMPACT,
        ULTRA_COMPACT
    }

    enum class ExplorerShortcutAction {
        COPY,
        CUT,
        PASTE,
        SELECT_ALL,
        RENAME,
        TRASH_OR_DELETE,
        PERMANENT_DELETE,
        NEW_FOLDER,
        NEW_TAB,
        CLOSE_TAB,
        NEXT_TAB,
        PREV_TAB,
        SEARCH,
        EDIT_PATH,
        REFRESH,
        TOGGLE_HIDDEN,
        TOGGLE_SIDEBAR,
        TOGGLE_DUAL_PANE,
        SWITCH_ACTIVE_PANE,
        COPY_TO_OTHER_PANE,
        MOVE_TO_OTHER_PANE,
        SWAP_PANES,
        MIRROR_PANE,
        COMPARE_PANES,
        HISTORY_BACK,
        HISTORY_FORWARD,
        NAVIGATE_UP,
        OPEN_SELECTED,
        ESCAPE
    }

    data class ShortcutContext(
        val destination: ExplorerDestination,
        val isPickMode: Boolean = false,
        val allowPickMultiple: Boolean = false,
        val isCurrentDirReadOnly: Boolean = false,
        val selectedCount: Int = 0,
        val anySelectedReadOnly: Boolean = false,
        val hasPasteFiles: Boolean = false,
        val tabCount: Int = 1,
        val isTabsVisible: Boolean = true,
        val isTextFieldFocused: Boolean = false,
        val isFocusInListOrRoot: Boolean = true,
        val isDualPaneEnabled: Boolean = false
    )

    data class DragSourceItem(
        val normalizedPath: String,
        val parentPath: String?,
        val volumeKey: String,
        val isDirectory: Boolean,
        val isReadOnly: Boolean,
        val isArchive: Boolean,
        val canTrash: Boolean
    )

    enum class DropOperation {
        MOVE,
        COPY,
        TRASH,
        REJECT_INVALID,
        REJECT_READ_ONLY,
        REJECT_UNTRASHABLE,
        NO_OP
    }

    data class DropDecision(
        val operation: DropOperation,
        val actionablePaths: List<String> = emptyList()
    )

    data class ToolbarActionState(
        val showDirectActions: Boolean,
        val newFolderEnabled: Boolean,
        val cutEnabled: Boolean,
        val copyEnabled: Boolean,
        val copyIsExtract: Boolean,
        val pasteEnabled: Boolean,
        val deleteEnabled: Boolean
    )

    data class TabStripMetrics(
        val tabWidthPx: Int,
        val tabsMaxMeasureWidthPx: Int,
        val addButtonStartPx: Int,
        val isOverflowing: Boolean
    )

    const val STORAGE_USAGE_WARNING_THRESHOLD = 0.85f

    /**
     * Keeps FINGER and STYLUS on single-tap touch ergonomics; classifies MOUSE (or UNKNOWN tool
     * emitted from SOURCE_MOUSE) as desktop pointer.
     */
    fun isDesktopPointer(toolType: Int, source: Int): Boolean =
        toolType == TOOL_TYPE_MOUSE ||
            (toolType == TOOL_TYPE_UNKNOWN && (source and SOURCE_MOUSE) == SOURCE_MOUSE)

    fun isDoubleClick(
        prevKey: String?,
        prevTimeMs: Long,
        prevX: Float,
        prevY: Float,
        currentKey: String,
        currentTimeMs: Long,
        currentX: Float,
        currentY: Float,
        timeoutMs: Long,
        slopPx: Float
    ): Boolean {
        if (prevKey == null || prevKey != currentKey) return false
        val elapsed = currentTimeMs - prevTimeMs
        if (elapsed < 0L || elapsed > timeoutMs) return false
        val dist = hypot((currentX - prevX).toDouble(), (currentY - prevY).toDouble())
        return dist <= slopPx.toDouble()
    }

    fun resolveItemClickAction(
        isDesktopPointer: Boolean,
        hasExistingSelection: Boolean,
        isCtrlPressed: Boolean,
        isShiftPressed: Boolean,
        isDoubleClick: Boolean
    ): PointerClickAction {
        if (!isDesktopPointer) {
            return if (hasExistingSelection) {
                PointerClickAction.TOGGLE_ITEM
            } else {
                PointerClickAction.OPEN
            }
        }
        return when {
            isShiftPressed -> PointerClickAction.SELECT_RANGE
            isCtrlPressed -> PointerClickAction.TOGGLE_ITEM
            isDoubleClick -> PointerClickAction.OPEN
            else -> PointerClickAction.SELECT_SINGLE
        }
    }

    fun computeShiftRangeSelection(
        orderedKeys: List<String>,
        anchorKey: String?,
        clickedKey: String
    ): Set<String> {
        val clickedIdx = orderedKeys.indexOf(clickedKey)
        if (clickedIdx < 0) return emptySet()
        val anchorIdx = if (anchorKey != null) orderedKeys.indexOf(anchorKey) else -1
        if (anchorIdx < 0) return setOf(clickedKey)
        val start = min(anchorIdx, clickedIdx)
        val end = max(anchorIdx, clickedIdx)
        return orderedKeys.subList(start, end + 1).toSet()
    }

    fun computeColumnVisibility(paneWidthDp: Int): DesktopColumnVisibility =
        DesktopColumnVisibility(
            showSize = paneWidthDp >= 320,
            showModified = paneWidthDp >= 460,
            showType = paneWidthDp >= 680
        )

    fun computeDesktopGridSpanCount(paneWidthDp: Int): Int =
        when {
            paneWidthDp < 240 -> 1
            paneWidthDp < 420 -> 2
            else -> (paneWidthDp / 168).coerceIn(3, 8)
        }

    fun computePhoneGridSpanCount(paneWidthDp: Int): Int =
        when {
            paneWidthDp < 300 -> 1
            paneWidthDp < 500 -> 2
            else -> (paneWidthDp / 168).coerceIn(3, 6)
        }

    fun computeHomeFolderSpanCount(paneWidthDp: Int): Int =
        when {
            paneWidthDp >= 760 -> 4
            paneWidthDp >= 520 -> 3
            else -> 2
        }

    fun shouldUseTwoColumnHomeStorages(paneWidthDp: Int): Boolean = paneWidthDp >= 640

    fun isShortcutAllowed(action: ExplorerShortcutAction, ctx: ShortcutContext): Boolean {
        when (action) {
            ExplorerShortcutAction.ESCAPE,
            ExplorerShortcutAction.EDIT_PATH,
            ExplorerShortcutAction.SEARCH,
            ExplorerShortcutAction.TOGGLE_SIDEBAR -> return true
            ExplorerShortcutAction.NEW_TAB -> return !ctx.isPickMode && ctx.isTabsVisible
            ExplorerShortcutAction.CLOSE_TAB,
            ExplorerShortcutAction.NEXT_TAB,
            ExplorerShortcutAction.PREV_TAB ->
                return !ctx.isPickMode && ctx.isTabsVisible && ctx.tabCount > 1
            else -> Unit
        }
        if (ctx.isTextFieldFocused) return false

        val isFileListDest = ctx.destination == ExplorerDestination.DIRECTORY ||
            ctx.destination == ExplorerDestination.RECENTS ||
            ctx.destination == ExplorerDestination.FAVORITES

        return when (action) {
            ExplorerShortcutAction.SELECT_ALL ->
                isFileListDest && (!ctx.isPickMode || ctx.allowPickMultiple)
            ExplorerShortcutAction.COPY ->
                !ctx.isPickMode && isFileListDest && ctx.selectedCount > 0
            ExplorerShortcutAction.CUT ->
                !ctx.isPickMode && isFileListDest && ctx.selectedCount > 0 && !ctx.anySelectedReadOnly
            ExplorerShortcutAction.PASTE ->
                !ctx.isPickMode && ctx.destination == ExplorerDestination.DIRECTORY &&
                    !ctx.isCurrentDirReadOnly && ctx.hasPasteFiles
            ExplorerShortcutAction.RENAME ->
                !ctx.isPickMode && isFileListDest && ctx.selectedCount == 1 && !ctx.anySelectedReadOnly
            ExplorerShortcutAction.TRASH_OR_DELETE,
            ExplorerShortcutAction.PERMANENT_DELETE ->
                !ctx.isPickMode && isFileListDest && ctx.selectedCount > 0 && !ctx.anySelectedReadOnly
            ExplorerShortcutAction.NEW_FOLDER ->
                !ctx.isPickMode && ctx.destination == ExplorerDestination.DIRECTORY &&
                    !ctx.isCurrentDirReadOnly
            ExplorerShortcutAction.REFRESH -> true
            ExplorerShortcutAction.TOGGLE_HIDDEN ->
                ctx.destination == ExplorerDestination.DIRECTORY
            ExplorerShortcutAction.HISTORY_BACK,
            ExplorerShortcutAction.HISTORY_FORWARD -> true
            ExplorerShortcutAction.NAVIGATE_UP ->
                ctx.destination == ExplorerDestination.DIRECTORY
            ExplorerShortcutAction.OPEN_SELECTED ->
                isFileListDest && ctx.selectedCount == 1 && ctx.isFocusInListOrRoot
            ExplorerShortcutAction.TOGGLE_DUAL_PANE ->
                !ctx.isPickMode
            ExplorerShortcutAction.SWITCH_ACTIVE_PANE ->
                ctx.isDualPaneEnabled && !ctx.isPickMode && ctx.isFocusInListOrRoot
            ExplorerShortcutAction.COPY_TO_OTHER_PANE,
            ExplorerShortcutAction.MOVE_TO_OTHER_PANE,
            ExplorerShortcutAction.SWAP_PANES,
            ExplorerShortcutAction.MIRROR_PANE,
            ExplorerShortcutAction.COMPARE_PANES ->
                ctx.isDualPaneEnabled && !ctx.isPickMode
            ExplorerShortcutAction.ESCAPE,
            ExplorerShortcutAction.EDIT_PATH,
            ExplorerShortcutAction.SEARCH,
            ExplorerShortcutAction.TOGGLE_SIDEBAR,
            ExplorerShortcutAction.NEW_TAB,
            ExplorerShortcutAction.CLOSE_TAB,
            ExplorerShortcutAction.NEXT_TAB,
            ExplorerShortcutAction.PREV_TAB -> true
        }
    }

    fun isSelfOrDescendant(ancestorPath: String, candidatePath: String): Boolean {
        val a = stripTrailingSlashes(ancestorPath)
        val c = stripTrailingSlashes(candidatePath)
        if (a == c) return true
        if (a == "/") return c.startsWith("/")
        return c.startsWith("$a/")
    }

    private val TOP_LEVEL_PARTITIONS = setOf(
        "data", "system", "vendor", "product", "cache", "odm", "apex", "system_ext"
    )

    fun normalizeLinuxVolumeKey(
        linuxPath: String,
        primaryExternalRoot: String = "/storage/emulated/0"
    ): String {
        val p = stripTrailingSlashes(linuxPath)
        val normalizedPrimary = stripTrailingSlashes(primaryExternalRoot)
        if (p == normalizedPrimary || p.startsWith("$normalizedPrimary/") ||
            p == "/sdcard" || p.startsWith("/sdcard/") ||
            p == "/mnt/sdcard" || p.startsWith("/mnt/sdcard/") ||
            p == "/storage/self/primary" || p.startsWith("/storage/self/primary/")
        ) {
            return "linux:$normalizedPrimary"
        }
        if (p == "/storage/emulated" || p.startsWith("/storage/emulated/")) {
            val parts = p.split('/').filter { it.isNotEmpty() }
            if (parts.size >= 3) {
                return "linux:/${parts[0]}/${parts[1]}/${parts[2]}"
            }
        }
        if (p.startsWith("/storage/")) {
            val parts = p.split('/').filter { it.isNotEmpty() }
            if (parts.size >= 2 && parts[1] != "emulated" && parts[1] != "self") {
                return "linux:/${parts[0]}/${parts[1]}"
            }
        }
        if (p.startsWith("/mnt/media_rw/")) {
            val parts = p.split('/').filter { it.isNotEmpty() }
            if (parts.size >= 3) {
                return "linux:/${parts[0]}/${parts[1]}/${parts[2]}"
            }
        }
        if (p.startsWith("/")) {
            val firstSegment = p.split('/').firstOrNull { it.isNotEmpty() }
            if (firstSegment != null && firstSegment in TOP_LEVEL_PARTITIONS) {
                return "linux:/$firstSegment"
            }
        }
        return "linux:/"
    }

    fun validateDirectoryDrop(
        items: List<DragSourceItem>,
        targetPath: String,
        targetVolumeKey: String,
        targetIsReadOnly: Boolean
    ): DropDecision {
        if (items.isEmpty()) return DropDecision(DropOperation.REJECT_INVALID)
        if (targetIsReadOnly) return DropDecision(DropOperation.REJECT_READ_ONLY)
        val normalizedTarget = stripTrailingSlashes(targetPath)
        for (item in items) {
            if (item.isDirectory && isSelfOrDescendant(item.normalizedPath, normalizedTarget)) {
                return DropDecision(DropOperation.REJECT_INVALID)
            }
        }
        val actionable = items.filter { item ->
            val parent = item.parentPath?.let { stripTrailingSlashes(it) }
            parent == null || parent != normalizedTarget
        }
        if (actionable.isEmpty()) {
            return DropDecision(DropOperation.NO_OP)
        }
        val canMoveAll = actionable.all { item ->
            !item.isReadOnly && !item.isArchive && item.volumeKey == targetVolumeKey
        }
        return DropDecision(
            operation = if (canMoveAll) DropOperation.MOVE else DropOperation.COPY,
            actionablePaths = actionable.map { it.normalizedPath }
        )
    }

    fun validateTrashDrop(items: List<DragSourceItem>): DropDecision {
        if (items.isEmpty()) return DropDecision(DropOperation.REJECT_INVALID)
        if (items.any { !it.canTrash || it.isReadOnly || it.isArchive }) {
            return DropDecision(DropOperation.REJECT_UNTRASHABLE)
        }
        return DropDecision(
            operation = DropOperation.TRASH,
            actionablePaths = items.map { it.normalizedPath }
        )
    }

    fun resolvePathInput(
        rawInput: String,
        currentDirPath: String?,
        isDirectoryDestination: Boolean,
        internalStorageRoot: String
    ): String? {
        var s = rawInput.trim()
        if (s.isEmpty()) return null
        if ((s.startsWith("\"") && s.endsWith("\"") && s.length >= 2) ||
            (s.startsWith("'") && s.endsWith("'") && s.length >= 2)
        ) {
            s = s.substring(1, s.length - 1).trim()
        }
        if (s.isEmpty()) return null

        if (s.startsWith("file://", ignoreCase = true)) {
            val decoded = percentDecodeUtf8(s.substring(7))
            return normalizePosixPath(if (decoded.startsWith("/")) decoded else "/$decoded")
        }
        if (NON_FILE_URI_SCHEME_REGEX.matches(s)) {
            return s
        }
        if (s == "~") {
            return normalizePosixPath(internalStorageRoot)
        }
        if (s.startsWith("~/")) {
            val root = stripTrailingSlashes(internalStorageRoot)
            return normalizePosixPath("$root/${s.substring(2)}")
        }
        if (s.startsWith("/")) {
            return normalizePosixPath(s)
        }
        val base = if (isDirectoryDestination && !currentDirPath.isNullOrBlank()) {
            currentDirPath
        } else {
            internalStorageRoot
        }
        if (NON_FILE_URI_SCHEME_REGEX.matches(base)) {
            val schemeEnd = base.indexOf("://")
            val pathStart = base.indexOf('/', schemeEnd + 3)
            val schemeAndAuthority = if (pathStart >= 0) base.substring(0, pathStart) else base
            val basePath = if (pathStart >= 0) base.substring(pathStart) else "/"
            val normalizedPath = normalizePosixPath("${stripTrailingSlashes(basePath)}/$s")
            return "$schemeAndAuthority$normalizedPath"
        }
        return normalizePosixPath("${stripTrailingSlashes(base)}/$s")
    }

    fun computeSelectedRegularFileBytes(sizesAndIsDir: List<Pair<Long, Boolean>>): Long? {
        var total = 0L
        var foundRegular = false
        for ((size, isDir) in sizesAndIsDir) {
            if (!isDir) {
                foundRegular = true
                total += size.coerceAtLeast(0L)
            }
        }
        return if (foundRegular) total else null
    }

    fun computeAdaptiveTabWidthPx(
        stripContentWidthPx: Int,
        tabCount: Int,
        minTabWidthPx: Int,
        maxTabWidthPx: Int,
        addButtonReservePx: Int
    ): Int {
        val safeMin = minTabWidthPx.coerceAtLeast(0)
        val safeMax = maxTabWidthPx.coerceAtLeast(safeMin)
        val avail = (stripContentWidthPx.coerceAtLeast(0) - addButtonReservePx.coerceAtLeast(0))
            .coerceAtLeast(0)
        if (avail <= 0) return 0
        if (tabCount <= 0) return safeMin.coerceAtMost(avail)
        if (avail < safeMin) return avail
        val ideal = avail / tabCount
        return ideal.coerceIn(safeMin, safeMax)
    }

    fun computeTabStripMetrics(
        stripContentWidthPx: Int,
        tabCount: Int,
        minTabWidthPx: Int,
        maxTabWidthPx: Int,
        filletPadEndPx: Int,
        visualGapPx: Int,
        addButtonWidthPx: Int
    ): TabStripMetrics {
        val safeStrip = stripContentWidthPx.coerceAtLeast(0)
        val safeMin = minTabWidthPx.coerceAtLeast(0)
        val safeMax = maxTabWidthPx.coerceAtLeast(safeMin)
        val safeBtn = addButtonWidthPx.coerceAtLeast(0)
        val safeGap = if (safeBtn > 0) visualGapPx.coerceAtLeast(0) else 0
        val safeFillet = filletPadEndPx.coerceAtLeast(0)
        val maxAddStart = (safeStrip - safeBtn).coerceAtLeast(0)
        val reserveLong = maxOf(safeBtn.toLong() + safeGap.toLong(), safeFillet.toLong())
        val usableTabsWidth = (safeStrip.toLong() - reserveLong).coerceAtLeast(0L).toInt()

        if (usableTabsWidth <= 0 || tabCount <= 0) {
            return TabStripMetrics(
                tabWidthPx = if (usableTabsWidth <= 0) 0 else safeMin.coerceAtMost(usableTabsWidth),
                tabsMaxMeasureWidthPx = usableTabsWidth,
                addButtonStartPx = 0,
                isOverflowing = false
            )
        }

        val tabWidth = computeAdaptiveTabWidthPx(
            stripContentWidthPx = safeStrip,
            tabCount = tabCount,
            minTabWidthPx = safeMin,
            maxTabWidthPx = safeMax,
            addButtonReservePx = reserveLong.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        )
        val rawContentWidth = tabWidth.toLong() * tabCount.toLong()
        val isOverflowing = rawContentWidth > usableTabsWidth.toLong()

        return if (isOverflowing) {
            TabStripMetrics(
                tabWidthPx = tabWidth,
                tabsMaxMeasureWidthPx = usableTabsWidth,
                addButtonStartPx = maxAddStart,
                isOverflowing = true
            )
        } else {
            val tabsMaxW = (rawContentWidth + safeFillet.toLong())
                .coerceAtMost(safeStrip.toLong())
                .toInt()
            val addStart = (rawContentWidth + safeGap.toLong())
                .coerceIn(0L, maxAddStart.toLong())
                .toInt()
            TabStripMetrics(
                tabWidthPx = tabWidth,
                tabsMaxMeasureWidthPx = tabsMaxW,
                addButtonStartPx = addStart,
                isOverflowing = false
            )
        }
    }

    fun computeToolbarActionState(
        destination: ExplorerDestination,
        isPickMode: Boolean,
        isCurrentDirReadOnly: Boolean,
        selectedCount: Int,
        anySelectedReadOnly: Boolean,
        allSelectedArchivePaths: Boolean,
        hasPasteFiles: Boolean
    ): ToolbarActionState {
        if (isPickMode) {
            return ToolbarActionState(
                showDirectActions = false,
                newFolderEnabled = false,
                cutEnabled = false,
                copyEnabled = false,
                copyIsExtract = false,
                pasteEnabled = false,
                deleteEnabled = false
            )
        }
        val isFileListDest = destination == ExplorerDestination.DIRECTORY ||
            destination == ExplorerDestination.RECENTS ||
            destination == ExplorerDestination.FAVORITES
        val isWritableDirectory = destination == ExplorerDestination.DIRECTORY && !isCurrentDirReadOnly
        val hasSelection = isFileListDest && selectedCount > 0
        return ToolbarActionState(
            showDirectActions = true,
            newFolderEnabled = isWritableDirectory,
            cutEnabled = hasSelection && !anySelectedReadOnly,
            copyEnabled = hasSelection,
            copyIsExtract = hasSelection && allSelectedArchivePaths,
            pasteEnabled = isWritableDirectory && hasPasteFiles,
            deleteEnabled = hasSelection && !anySelectedReadOnly
        )
    }

    fun computeDesktopToolbarMode(
        paneWidthDp: Int,
        isSidebarOpen: Boolean,
        hasActiveTransfers: Boolean
    ): DesktopToolbarMode {
        val effectiveWidthDp = paneWidthDp -
            (if (hasActiveTransfers) 84 else 0) -
            (if (!isSidebarOpen) 34 else 0)
        return when {
            effectiveWidthDp >= 570 -> DesktopToolbarMode.FULL
            effectiveWidthDp >= 460 -> DesktopToolbarMode.STANDARD
            effectiveWidthDp >= 260 -> DesktopToolbarMode.COMPACT
            else -> DesktopToolbarMode.ULTRA_COMPACT
        }
    }

    fun computeToolbarActionVisibility(
        paneWidthDp: Int,
        isSidebarOpen: Boolean,
        hasActiveTransfers: Boolean
    ): Boolean = computeDesktopToolbarMode(
        paneWidthDp, isSidebarOpen, hasActiveTransfers
    ) == DesktopToolbarMode.FULL

    fun computeStorageUsageFraction(freeBytes: Long, totalBytes: Long): Float? {
        if (totalBytes <= 0L) return null
        val used = (totalBytes - freeBytes).coerceIn(0L, totalBytes)
        return (used.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    fun isStorageUsageWarning(usageFraction: Float): Boolean =
        usageFraction >= STORAGE_USAGE_WARNING_THRESHOLD

    fun computeSidebarSwipeCommit(
        offset: Float,
        velocityPxPerSec: Float,
        flingThresholdPxPerSec: Float,
        wasInitiallyOpen: Boolean,
        cancelled: Boolean = false
    ): Boolean {
        if (cancelled) return wasInitiallyOpen
        return when {
            velocityPxPerSec >= flingThresholdPxPerSec -> true
            velocityPxPerSec <= -flingThresholdPxPerSec -> false
            else -> offset >= 0.5f
        }
    }

    private fun stripTrailingSlashes(path: String): String {
        if (path.isEmpty()) return path
        var end = path.length
        while (end > 1 && path[end - 1] == '/') {
            end--
        }
        return path.substring(0, end)
    }

    private fun normalizePosixPath(path: String): String {
        val stack = ArrayDeque<String>()
        for (seg in path.split('/')) {
            when {
                seg.isEmpty() || seg == "." -> Unit
                seg == ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(seg)
            }
        }
        return if (stack.isEmpty()) "/" else "/" + stack.joinToString("/")
    }

    private fun percentDecodeUtf8(input: String): String {
        val out = ByteArrayOutputStream(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '%' && i + 2 < input.length) {
                val hi = Character.digit(input[i + 1], 16)
                val lo = Character.digit(input[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val bytes = ch.toString().toByteArray(Charsets.UTF_8)
            out.write(bytes)
            i++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
