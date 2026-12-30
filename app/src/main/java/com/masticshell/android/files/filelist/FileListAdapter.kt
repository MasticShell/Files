/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.DragEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import java8.nio.file.Path
import me.zhanghai.android.fastscroll.PopupTextProvider
import com.masticshell.android.files.R
import com.masticshell.android.files.coil.AppIconPackageName
import com.masticshell.android.files.compat.foregroundCompat
import com.masticshell.android.files.compat.getDrawableCompat
import com.masticshell.android.files.compat.isSingleLineCompat
import com.masticshell.android.files.databinding.FileItemGridBinding
import com.masticshell.android.files.databinding.FileItemGridDesktopBinding
import com.masticshell.android.files.databinding.FileItemListBinding
import com.masticshell.android.files.databinding.FileItemListDesktopBinding
import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.file.fileSize
import com.masticshell.android.files.file.formatShort
import com.masticshell.android.files.file.iconRes
import com.masticshell.android.files.file.isApk
import com.masticshell.android.files.file.isAudio
import com.masticshell.android.files.file.isImage
import com.masticshell.android.files.file.isPdf
import com.masticshell.android.files.file.isVideo
import com.masticshell.android.files.provider.archive.isArchivePath
import com.masticshell.android.files.provider.common.isEncrypted
import com.masticshell.android.files.settings.Settings
import com.masticshell.android.files.ui.AnimatedListAdapter
import com.masticshell.android.files.ui.CheckableForegroundLinearLayout
import com.masticshell.android.files.ui.CheckableItemBackground
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.isMaterial3Theme
import com.masticshell.android.files.util.layoutInflater
import com.masticshell.android.files.util.valueCompat
import java.util.Locale
import kotlin.math.hypot

class FileListAdapter(
    private val listener: Listener
) : AnimatedListAdapter<FileItem, FileListAdapter.ViewHolder>(CALLBACK), PopupTextProvider {

    internal enum class InternalViewType {
        LIST_MOBILE,
        GRID_MOBILE,
        LIST_DESKTOP,
        GRID_DESKTOP
    }

    internal data class PointerUpSnapshot(
        val toolType: Int,
        val source: Int,
        val metaState: Int,
        val eventTime: Long,
        val rawX: Float,
        val rawY: Float
    )

    private var isSearching = false

    var isDesktopLayout: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (list.isNotEmpty()) {
                    super.replace(list, true)
                }
            }
        }

    var desktopColumns: DesktopInteractionLogic.DesktopColumnVisibility =
        DesktopInteractionLogic.DesktopColumnVisibility(showSize = true, showModified = true, showType = true)
        set(value) {
            if (field != value) {
                field = value
                notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
            }
        }

    private var _viewType: FileViewType = FileViewType.LIST
    var viewType: FileViewType
        get() = _viewType
        set(value) {
            if (_viewType == value) return
            _viewType = value
            super.replace(list, true)
        }

    private var _sortOptions: FileSortOptions = FileSortOptions(
        FileSortOptions.By.NAME,
        FileSortOptions.Order.ASCENDING,
        true
    )
    var sortOptions: FileSortOptions
        get() = _sortOptions
        set(value) {
            _sortOptions = value
            if (!isSearching) {
                val sortedList = list.sortedWith(value.createComparator())
                super.replace(sortedList, true)
                rebuildFilePositionMap()
            }
        }

    var pickOptions: PickOptions? = null
        set(value) {
            field = value
            notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
        }

    var favoriteUris: Set<String> = emptySet()
        set(value) {
            if (field != value) {
                field = value
                notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
            }
        }

    var showOpenInNewTab: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
            }
        }

    var showOpenLocation: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
            }
        }

    var preserveOrder: Boolean = false

    var selectionAnchorPath: Path? = null

    private var lastMouseClickKey: String? = null
    private var lastMouseClickTimeMs: Long = 0L
    private var lastMouseClickX: Float = 0f
    private var lastMouseClickY: Float = 0f

    private var dragHoveredPath: Path? = null

    private var highlightPath: Path? = null
    private var highlightStartElapsedMs: Long = 0L

    fun findFilePosition(path: Path): Int = filePositionMap[path] ?: -1

    fun resetMouseClickTracking() {
        lastMouseClickKey = null
        selectionAnchorPath = null
    }

    fun triggerHighlight(path: Path) {
        val prev = highlightPath
        highlightPath = path
        highlightStartElapsedMs = SystemClock.elapsedRealtime()
        if (prev != null && prev != path) {
            filePositionMap[prev]?.let { notifyItemChanged(it, PAYLOAD_HIGHLIGHT) }
        }
        filePositionMap[path]?.let { notifyItemChanged(it, PAYLOAD_HIGHLIGHT) }
    }

    private fun setDragHoveredPath(path: Path?) {
        val prev = dragHoveredPath
        if (prev == path) return
        dragHoveredPath = path
        if (prev != null) {
            filePositionMap[prev]?.let { notifyItemChanged(it, PAYLOAD_STATE_CHANGED) }
        }
        if (path != null) {
            filePositionMap[path]?.let { notifyItemChanged(it, PAYLOAD_STATE_CHANGED) }
        }
    }

    private val selectedFiles = fileItemSetOf()

    private val filePositionMap = mutableMapOf<Path, Int>()

    private var _nameEllipsize: TextUtils.TruncateAt = TextUtils.TruncateAt.END
    var nameEllipsize: TextUtils.TruncateAt
        get() = _nameEllipsize
        set(value) {
            _nameEllipsize = value
            notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
        }

    fun replaceSelectedFiles(files: FileItemSet) {
        if (files.isEmpty()) {
            selectionAnchorPath = null
        }
        val changedFiles = fileItemSetOf()
        val iterator = selectedFiles.iterator()
        while (iterator.hasNext()) {
            val file = iterator.next()
            if (file !in files) {
                iterator.remove()
                changedFiles.add(file)
            }
        }
        for (file in files) {
            if (file !in selectedFiles) {
                selectedFiles.add(file)
                changedFiles.add(file)
            }
        }
        for (file in changedFiles) {
            val position = filePositionMap[file.path]
            position?.let { notifyItemChanged(it, PAYLOAD_STATE_CHANGED) }
        }
    }

    private fun selectFile(file: FileItem) {
        if (!isFileSelectable(file)) {
            return
        }
        val selected = file in selectedFiles
        val pickOptions = pickOptions
        if (!selected && pickOptions != null && !pickOptions.allowMultiple) {
            listener.clearSelectedFiles()
        }
        listener.selectFile(file, !selected)
        if (!selected) {
            selectionAnchorPath = file.path
        }
    }

    private fun selectSingleExclusive(file: FileItem) {
        if (!isFileSelectable(file)) {
            if (selectedFiles.isNotEmpty()) {
                listener.clearSelectedFiles()
            }
            selectionAnchorPath = file.path
            return
        }
        listener.replaceSelectedFiles(fileItemSetOf(file))
        selectionAnchorPath = file.path
    }

    private fun selectRangeTo(file: FileItem) {
        val pick = pickOptions
        if (pick != null && !pick.allowMultiple) {
            selectSingleExclusive(file)
            return
        }
        val preservedAnchor = selectionAnchorPath ?: file.path
        val orderedKeys = list.map { it.path.toUri().toString() }
        val anchorKey = selectionAnchorPath?.toUri()?.toString()
        val clickedKey = file.path.toUri().toString()
        val rangeKeys = DesktopInteractionLogic.computeShiftRangeSelection(
            orderedKeys = orderedKeys,
            anchorKey = anchorKey,
            clickedKey = clickedKey
        )
        val rangeFiles = fileItemSetOf()
        for (item in list) {
            if (item.path.toUri().toString() in rangeKeys && isFileSelectable(item)) {
                rangeFiles.add(item)
            }
        }
        listener.replaceSelectedFiles(rangeFiles)
        selectionAnchorPath = preservedAnchor
    }

    fun selectAllFiles() {
        val files = fileItemSetOf()
        for (index in 0..<itemCount) {
            val file = getItem(index)
            if (isFileSelectable(file)) {
                files.add(file)
            }
        }
        listener.selectFiles(files, true)
    }

    fun isFileSelectable(file: FileItem): Boolean {
        val pickOptions = pickOptions ?: return true
        return when (pickOptions.mode) {
            PickOptions.Mode.OPEN_FILE, PickOptions.Mode.CREATE_FILE ->
                !file.attributes.isDirectory &&
                    pickOptions.mimeTypes.any { it.match(file.mimeType) }
            PickOptions.Mode.OPEN_DIRECTORY -> file.attributes.isDirectory
        }
    }

    override fun clear() {
        super.clear()
        rebuildFilePositionMap()
    }

    @Deprecated("", ReplaceWith("replaceListAndSearching(list, searching)"))
    override fun replace(list: List<FileItem>, clear: Boolean) {
        throw UnsupportedOperationException()
    }

    fun replaceListAndIsSearching(list: List<FileItem>, isSearching: Boolean) {
        val clear = this.isSearching != isSearching
        this.isSearching = isSearching
        val sortedList = if (!isSearching && !preserveOrder) {
            list.sortedWith(sortOptions.createComparator())
        } else {
            list
        }
        super.replace(sortedList, clear)
        rebuildFilePositionMap()
    }

    fun removeItemsByPaths(paths: Set<Path>): List<FileItem> {
        if (paths.isEmpty()) return list
        val filtered = list.filterNot { it.path in paths }
        if (filtered.size != list.size) {
            super.replace(filtered, false)
            rebuildFilePositionMap()
        }
        return list
    }

    fun insertItemsOptimistically(items: List<FileItem>): List<FileItem> {
        if (items.isEmpty()) return list
        val existing = list.mapTo(HashSet(list.size)) { it.path }
        val toAdd = items.filter { it.path !in existing }
        if (toAdd.isEmpty()) return list
        val merged = ArrayList<FileItem>(list.size + toAdd.size).apply {
            addAll(list)
            addAll(toAdd)
        }
        val ordered = if (!isSearching && !preserveOrder) {
            merged.sortedWith(sortOptions.createComparator())
        } else {
            merged.sortedByDescending { it.attributes.lastModifiedTime().toMillis() }
        }
        super.replace(ordered, false)
        rebuildFilePositionMap()
        return list
    }

    private fun rebuildFilePositionMap() {
        filePositionMap.clear()
        for (index in 0..<itemCount) {
            val file = getItem(index)
            filePositionMap[file.path] = index
        }
    }

    override fun getItemViewType(position: Int): Int {
        val type = when {
            isDesktopLayout && viewType == FileViewType.LIST -> InternalViewType.LIST_DESKTOP
            isDesktopLayout && viewType == FileViewType.GRID -> InternalViewType.GRID_DESKTOP
            viewType == FileViewType.LIST -> InternalViewType.LIST_MOBILE
            else -> InternalViewType.GRID_MOBILE
        }
        return type.ordinal
    }

    private fun createDefaultItemBackground(context: Context, internalType: InternalViewType) =
        when {
            (internalType == InternalViewType.GRID_MOBILE || internalType == InternalViewType.GRID_DESKTOP) &&
                context.isMaterial3Theme ->
                CheckableItemBackground.create(
                    insetDp = 4f,
                    cornerSizeDp = 16f,
                    context = context,
                    tonalDefaultBackground = true
                )
            internalType == InternalViewType.LIST_DESKTOP && context.isMaterial3Theme ->
                CheckableItemBackground.create(
                    insetDp = 1f,
                    cornerSizeDp = 12f,
                    context = context,
                    horizontalInsetDp = 8f,
                    applyPadding = false
                )
            internalType == InternalViewType.LIST_MOBILE && context.isMaterial3Theme ->
                CheckableItemBackground.create(
                    insetDp = 2f,
                    cornerSizeDp = 16f,
                    context = context,
                    horizontalInsetDp = 8f
                )
            else -> CheckableItemBackground.create(0f, 0f, context)
        }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val internalType = InternalViewType.entries[viewType]
        val isGrid = internalType == InternalViewType.GRID_MOBILE ||
            internalType == InternalViewType.GRID_DESKTOP
        val inflater = parent.context.layoutInflater
        val holder = when (internalType) {
            InternalViewType.LIST_MOBILE -> ViewHolder(FileItemListBinding.inflate(inflater, parent, false), internalType)
            InternalViewType.GRID_MOBILE -> ViewHolder(FileItemGridBinding.inflate(inflater, parent, false), internalType)
            InternalViewType.LIST_DESKTOP -> ViewHolder(FileItemListDesktopBinding.inflate(inflater, parent, false), internalType)
            InternalViewType.GRID_DESKTOP -> ViewHolder(FileItemGridDesktopBinding.inflate(inflater, parent, false), internalType)
        }
        return holder.apply {
            val ctx = itemLayout.context
            itemLayout.apply {
                val isMaterial3Theme = ctx.isMaterial3Theme
                if (isMaterial3Theme) {
                    foregroundCompat = ctx.getDrawableCompat(
                        when {
                            isGrid -> R.drawable.file_item_grid_foreground_material3
                            internalType == InternalViewType.LIST_DESKTOP ->
                                R.drawable.file_item_list_desktop_foreground_material3
                            else -> R.drawable.file_item_list_foreground_material3
                        }
                    )
                }
                background = createDefaultItemBackground(ctx, internalType)
            }
            thumbnailOutlineView?.apply {
                if (ctx.isMaterial3Theme) {
                    background = ctx.getDrawableCompat(
                        R.drawable.file_item_grid_thumbnail_outline_material3
                    )
                }
            }
            popupMenu = PopupMenu(menuButton.context, menuButton)
                .apply { inflate(R.menu.file_item) }
            menuButton.setOnClickListener { popupMenu.show() }

            val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop
            val nonPrimaryButtonMask = MotionEvent.BUTTON_SECONDARY or
                MotionEvent.BUTTON_TERTIARY or
                MotionEvent.BUTTON_STYLUS_PRIMARY or
                MotionEvent.BUTTON_BACK or
                MotionEvent.BUTTON_FORWARD

            fun attachPointerAndDragTouchListener(
                target: View,
                onUp: (PointerUpSnapshot) -> Unit,
                onCancel: () -> Unit
            ) {
                var downX = 0f
                var downY = 0f
                var trackingMouseDrag = false
                var ignoringNonPrimary = false

                target.setOnTouchListener { _, event ->
                    val toolType = event.getToolType(0)
                    val source = event.source
                    val isDesktopPtr = DesktopInteractionLogic.isDesktopPointer(toolType, source)
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            onCancel()
                            if ((event.buttonState and nonPrimaryButtonMask) != 0) {
                                ignoringNonPrimary = true
                                trackingMouseDrag = false
                                return@setOnTouchListener true
                            }
                            ignoringNonPrimary = false
                            if (isDesktopPtr &&
                                (event.buttonState and MotionEvent.BUTTON_PRIMARY) != 0 &&
                                pickOptions == null &&
                                listener.isDragAndDropAllowed()
                            ) {
                                downX = event.rawX
                                downY = event.rawY
                                trackingMouseDrag = true
                            } else {
                                trackingMouseDrag = false
                            }
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (ignoringNonPrimary) return@setOnTouchListener true
                            if (trackingMouseDrag &&
                                (event.buttonState and MotionEvent.BUTTON_PRIMARY) != 0 &&
                                hypot((event.rawX - downX).toDouble(), (event.rawY - downY).toDouble()) > touchSlop
                            ) {
                                trackingMouseDrag = false
                                val pos = bindingAdapterPosition
                                if (pos != RecyclerView.NO_POSITION) {
                                    val file = getItem(pos)
                                    val dragFiles = if (file in selectedFiles && selectedFiles.isNotEmpty()) {
                                        selectedFiles.toList()
                                    } else {
                                        listOf(file)
                                    }
                                    val payload = DesktopDragPayload(
                                        files = dragFiles,
                                        sourceDestination = listener.currentDragSourceDestination()
                                    )
                                    val clip = DesktopChromeController.createLightweightDragClipData(dragFiles)
                                    val shadow = DesktopChromeController.createDragShadow(itemLayout.context, dragFiles)
                                    ViewCompat.startDragAndDrop(itemLayout, clip, shadow, payload, 0)
                                    return@setOnTouchListener true
                                }
                            }
                        }
                        MotionEvent.ACTION_UP -> {
                            trackingMouseDrag = false
                            if (ignoringNonPrimary) {
                                ignoringNonPrimary = false
                                return@setOnTouchListener true
                            }
                            onUp(
                                PointerUpSnapshot(
                                    toolType = toolType,
                                    source = source,
                                    metaState = event.metaState,
                                    eventTime = event.eventTime,
                                    rawX = event.rawX,
                                    rawY = event.rawY
                                )
                            )
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            val wasIgnoring = ignoringNonPrimary
                            ignoringNonPrimary = false
                            trackingMouseDrag = false
                            onCancel()
                            if (wasIgnoring) return@setOnTouchListener true
                        }
                    }
                    false
                }
            }

            attachPointerAndDragTouchListener(
                target = itemLayout,
                onUp = { pendingPointerUp = it },
                onCancel = { pendingPointerUp = null }
            )

            itemLayout.setOnGenericMotionListener { _, event ->
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnGenericMotionListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_BUTTON_PRESS -> {
                        when (event.actionButton) {
                            MotionEvent.BUTTON_SECONDARY, MotionEvent.BUTTON_STYLUS_PRIMARY -> {
                                if (!listener.onItemContextClick(getItem(pos), event.rawX, event.rawY)) {
                                    popupMenu.show()
                                }
                                true
                            }
                            MotionEvent.BUTTON_TERTIARY -> {
                                val target = getItem(pos)
                                if (target.attributes.isDirectory && pickOptions == null && showOpenInNewTab) {
                                    listener.openInNewTab(target)
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    MotionEvent.ACTION_BUTTON_RELEASE -> {
                        event.actionButton == MotionEvent.BUTTON_SECONDARY ||
                            event.actionButton == MotionEvent.BUTTON_STYLUS_PRIMARY ||
                            event.actionButton == MotionEvent.BUTTON_TERTIARY
                    }
                    else -> false
                }
            }

            itemLayout.setOnContextClickListener { v ->
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnContextClickListener false
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                if (!listener.onItemContextClick(
                        getItem(pos),
                        loc[0] + v.width * 0.5f,
                        loc[1] + v.height * 0.5f
                    )
                ) {
                    popupMenu.show()
                }
                true
            }

            itemLayout.setOnClickListener { v ->
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                val file = getItem(pos)
                val up = pendingPointerUp
                pendingPointerUp = null
                handleItemClick(v.context, file, up)
            }

            itemLayout.setOnLongClickListener {
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnLongClickListener false
                val file = getItem(pos)
                if (selectedFiles.isEmpty()) {
                    selectFile(file)
                } else {
                    listener.openFile(file)
                }
                true
            }

            // On touch, tapping the icon quickly toggles selection (mobile convenience).
            // On mouse, route clicks and drag-start on the icon uniformly through row mouse logic.
            var iconPointerUp: PointerUpSnapshot? = null
            attachPointerAndDragTouchListener(
                target = iconLayout,
                onUp = { iconPointerUp = it },
                onCancel = { iconPointerUp = null }
            )
            iconLayout.setOnClickListener { v ->
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                val file = getItem(pos)
                val up = iconPointerUp
                iconPointerUp = null
                if (up != null && DesktopInteractionLogic.isDesktopPointer(up.toolType, up.source)) {
                    handleItemClick(v.context, file, up)
                } else {
                    selectFile(file)
                }
            }

            itemLayout.setOnDragListener { _, event ->
                val payload = event.localState as? DesktopDragPayload ?: return@setOnDragListener false
                if (event.action == DragEvent.ACTION_DRAG_ENDED) {
                    setDragHoveredPath(null)
                    return@setOnDragListener true
                }
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnDragListener false
                val target = getItem(pos)
                if (!target.attributes.isDirectory) return@setOnDragListener false
                when (event.action) {
                    DragEvent.ACTION_DRAG_STARTED -> true
                    DragEvent.ACTION_DRAG_ENTERED -> {
                        if (listener.canAcceptDropOnDirectory(payload.files, target.path)) {
                            setDragHoveredPath(target.path)
                        }
                        true
                    }
                    DragEvent.ACTION_DRAG_EXITED -> {
                        if (dragHoveredPath == target.path) setDragHoveredPath(null)
                        true
                    }
                    DragEvent.ACTION_DROP -> {
                        setDragHoveredPath(null)
                        listener.onDropFilesOnDirectory(payload.files, target.path)
                        true
                    }
                    else -> true
                }
            }
        }
    }

    private fun handleItemClick(context: Context, file: FileItem, up: PointerUpSnapshot?) {
        // Keyboard / TalkBack activation (no MotionEvent) opens directly when unselected.
        if (up == null) {
            if (selectedFiles.isEmpty()) {
                listener.openFile(file)
            } else {
                selectFile(file)
            }
            return
        }
        val isDesktopPtr = DesktopInteractionLogic.isDesktopPointer(up.toolType, up.source)
        val fileKey = file.path.toUri().toString()
        val isCtrl = (up.metaState and KeyEvent.META_CTRL_ON) != 0
        val isShift = (up.metaState and KeyEvent.META_SHIFT_ON) != 0
        val isDblClick = if (isDesktopPtr && !isCtrl && !isShift) {
            DesktopInteractionLogic.isDoubleClick(
                prevKey = lastMouseClickKey,
                prevTimeMs = lastMouseClickTimeMs,
                prevX = lastMouseClickX,
                prevY = lastMouseClickY,
                currentKey = fileKey,
                currentTimeMs = up.eventTime,
                currentX = up.rawX,
                currentY = up.rawY,
                timeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong(),
                slopPx = ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat()
            )
        } else {
            false
        }

        if (isDesktopPtr && !isCtrl && !isShift) {
            if (isDblClick) {
                lastMouseClickKey = null
            } else {
                lastMouseClickKey = fileKey
                lastMouseClickTimeMs = up.eventTime
                lastMouseClickX = up.rawX
                lastMouseClickY = up.rawY
            }
        }

        when (
            DesktopInteractionLogic.resolveItemClickAction(
                isDesktopPointer = isDesktopPtr,
                hasExistingSelection = selectedFiles.isNotEmpty(),
                isCtrlPressed = isCtrl,
                isShiftPressed = isShift,
                isDoubleClick = isDblClick
            )
        ) {
            DesktopInteractionLogic.PointerClickAction.OPEN -> {
                if (isDesktopPtr && pickOptions != null && isFileSelectable(file) && !file.attributes.isDirectory) {
                    listener.onMouseDoubleClickPickableFile(file)
                } else {
                    if (isDesktopPtr && selectedFiles.isNotEmpty()) {
                        listener.clearSelectedFiles()
                    }
                    listener.openFile(file)
                }
            }
            DesktopInteractionLogic.PointerClickAction.SELECT_SINGLE -> selectSingleExclusive(file)
            DesktopInteractionLogic.PointerClickAction.TOGGLE_ITEM -> selectFile(file)
            DesktopInteractionLogic.PointerClickAction.SELECT_RANGE -> selectRangeTo(file)
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        throw UnsupportedOperationException()
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: List<Any>) {
        val file = getItem(position)
        val isDirectory = file.attributes.isDirectory
        val isEnabled = isFileSelectable(file) || isDirectory
        holder.itemLayout.isEnabled = isEnabled
        holder.menuButton.isEnabled = isEnabled
        val menu = holder.popupMenu.menu
        val path = file.path
        val hasPickOptions = pickOptions != null
        val isReadOnly = path.fileSystem.isReadOnly
        menu.findItem(R.id.action_cut).isVisible = !hasPickOptions && !isReadOnly
        menu.findItem(R.id.action_copy).isVisible = !hasPickOptions
        val isFavorite = path.toUri().toString() in favoriteUris
        holder.favoriteBadge.isVisible = isFavorite
        menu.findItem(R.id.action_toggle_favorite)?.apply {
            isVisible = !hasPickOptions
            setTitle(if (isFavorite) R.string.action_remove_favorite else R.string.action_add_favorite)
        }
        menu.findItem(R.id.action_open_in_new_tab)?.isVisible =
            !hasPickOptions && showOpenInNewTab && isDirectory
        menu.findItem(R.id.action_open_location)?.isVisible =
            !hasPickOptions && showOpenLocation && path.parent != null
        val checked = file in selectedFiles
        holder.itemLayout.isChecked = checked

        // Sync drag-over drop highlight cleanly from adapter state
        val isDragHovered = dragHoveredPath == path
        if (isDragHovered != holder.wasDragHovered) {
            holder.wasDragHovered = isDragHovered
            holder.itemLayout.background = if (isDragHovered) {
                holder.itemLayout.context.getDrawableCompat(R.drawable.desktop_drop_target_bg)
            } else {
                createDefaultItemBackground(holder.itemLayout.context, holder.internalType)
            }
        }

        // Progressive desktop columns visibility
        holder.sizeText?.isVisible = desktopColumns.showSize
        holder.modifiedText?.isVisible = desktopColumns.showModified
        holder.typeText?.isVisible = desktopColumns.showType

        holder.nameText.apply {
            if (isSingleLineCompat) {
                val nameEllipsize = nameEllipsize
                ellipsize = nameEllipsize
                isSelected = nameEllipsize == TextUtils.TruncateAt.MARQUEE
            }
        }
        bindHighlightOverlay(holder, path)
        if (payloads.isNotEmpty()) {
            return
        }
        bindViewHolderAnimation(holder)

        val iconRes = file.mimeType.iconRes
        holder.iconImage.apply {
            isVisible = true
            setImageResource(iconRes)
        }
        holder.directoryThumbnailImage?.isVisible = isDirectory
        holder.thumbnailOutlineView?.isVisible = !isDirectory
        val supportsThumbnail = file.supportsThumbnail
        val shouldLoadThumbnailIcon = supportsThumbnail && holder.thumbnailIconImage != null &&
            file.mimeType.isApk
        val attributes = file.attributes
        holder.thumbnailIconImage?.apply {
            dispose()
            isVisible = !isDirectory
            setImageResource(iconRes)
            if (shouldLoadThumbnailIcon) {
                load(path to attributes)
            }
        }
        holder.thumbnailImage.apply {
            dispose()
            setImageDrawable(null)
            val shouldLoadThumbnail = supportsThumbnail && !shouldLoadThumbnailIcon
            isVisible = shouldLoadThumbnail
            if (shouldLoadThumbnail) {
                load(path to attributes) {
                    listener { _, _ ->
                        val iconImage = holder.thumbnailIconImage ?: holder.iconImage
                        iconImage.isVisible = false
                    }
                }
            }
        }
        holder.appIconBadgeImage.apply {
            dispose()
            setImageDrawable(null)
            val appDirectoryPackageName = file.appDirectoryPackageName
            val hasAppIconBadge = appDirectoryPackageName != null
            isVisible = hasAppIconBadge
            if (hasAppIconBadge) {
                load(AppIconPackageName(appDirectoryPackageName!!))
            }
        }
        holder.badgeImage.apply {
            val badgeIconRes = if (file.attributesNoFollowLinks.isSymbolicLink) {
                if (file.isSymbolicLinkBroken) {
                    R.drawable.error_badge_icon_18dp
                } else {
                    R.drawable.symbolic_link_badge_icon_18dp
                }
            } else if (file.attributesNoFollowLinks.isEncrypted()) {
                R.drawable.encrypted_badge_icon_18dp
            } else {
                null
            }
            val hasBadge = badgeIconRes != null
            isVisible = hasBadge
            if (hasBadge) {
                setImageResource(badgeIconRes!!)
            } else {
                setImageDrawable(null)
            }
        }
        holder.nameText.text = file.name
        if (holder.internalType == InternalViewType.LIST_DESKTOP) {
            val ctx = holder.itemLayout.context
            holder.sizeText?.text = if (isDirectory) {
                "—"
            } else {
                attributes.fileSize.formatHumanReadable(ctx)
            }
            holder.modifiedText?.text = attributes.lastModifiedTime().toInstant().formatShort(ctx)
            holder.typeText?.text = formatShortFileType(ctx, file)
        } else {
            holder.descriptionText?.text = if (isDirectory) {
                if (showOpenLocation) path.parent?.fileName?.toString() else null
            } else {
                val context = holder.descriptionText!!.context
                val lastModificationTime = attributes.lastModifiedTime().toInstant()
                    .formatShort(context)
                val size = attributes.fileSize.formatHumanReadable(context)
                val descriptionSeparator = context.getString(R.string.file_item_description_separator)
                val parts = if (showOpenLocation) {
                    listOfNotNull(path.parent?.fileName?.toString(), size, lastModificationTime)
                } else {
                    listOf(lastModificationTime, size)
                }
                parts.joinToString(descriptionSeparator)
            }
        }

        val isArchivePath = path.isArchivePath
        menu.findItem(R.id.action_copy)
            .setTitle(if (isArchivePath) R.string.file_item_action_extract else R.string.copy)
        menu.findItem(R.id.action_delete).isVisible = !isReadOnly
        menu.findItem(R.id.action_rename).isVisible = !isReadOnly
        menu.findItem(R.id.action_extract).isVisible = file.isArchiveFile
        menu.findItem(R.id.action_archive).isVisible = !isArchivePath
        menu.findItem(R.id.action_add_bookmark).isVisible = isDirectory
        holder.popupMenu.setOnMenuItemClickListener {
            val pos = holder.bindingAdapterPosition
            val currentFile = if (pos != RecyclerView.NO_POSITION) getItem(pos) else file
            when (it.itemId) {
                R.id.action_open_with -> {
                    listener.openFileWith(currentFile)
                    true
                }
                R.id.action_open_in_new_tab -> {
                    listener.openInNewTab(currentFile)
                    true
                }
                R.id.action_open_location -> {
                    listener.openFileLocation(currentFile)
                    true
                }
                R.id.action_toggle_favorite -> {
                    listener.toggleFavorite(currentFile)
                    true
                }
                R.id.action_cut -> {
                    listener.cutFile(currentFile)
                    true
                }
                R.id.action_copy -> {
                    listener.copyFile(currentFile)
                    true
                }
                R.id.action_delete -> {
                    listener.confirmDeleteFile(currentFile)
                    true
                }
                R.id.action_rename -> {
                    listener.showRenameFileDialog(currentFile)
                    true
                }
                R.id.action_extract -> {
                    listener.extractFile(currentFile)
                    true
                }
                R.id.action_archive -> {
                    listener.showCreateArchiveDialog(currentFile)
                    true
                }
                R.id.action_share -> {
                    listener.shareFile(currentFile)
                    true
                }
                R.id.action_copy_path -> {
                    listener.copyPath(currentFile)
                    true
                }
                R.id.action_add_bookmark -> {
                    listener.addBookmark(currentFile)
                    true
                }
                R.id.action_create_shortcut -> {
                    listener.createShortcut(currentFile)
                    true
                }
                R.id.action_properties -> {
                    listener.showPropertiesDialog(currentFile)
                    true
                }
                else -> false
            }
        }
    }

    override fun getPopupText(view: View, position: Int): CharSequence {
        val file = getItem(position)
        return when (sortOptions.by) {
            FileSortOptions.By.NAME -> file.name.take(1).uppercase(Locale.getDefault())
            FileSortOptions.By.TYPE -> file.extension.uppercase(Locale.getDefault())
            FileSortOptions.By.SIZE -> file.attributes.fileSize.formatHumanReadable(view.context)
            FileSortOptions.By.LAST_MODIFIED ->
                file.attributes.lastModifiedTime().toInstant().formatShort(view.context)
        }
    }

    private fun bindHighlightOverlay(holder: ViewHolder, path: Path) {
        holder.clearHighlight()
        val target = highlightPath ?: return
        if (target != path) return
        val elapsed = SystemClock.elapsedRealtime() - highlightStartElapsedMs
        val totalDuration = HIGHLIGHT_HOLD_MS + HIGHLIGHT_FADE_MS
        if (elapsed >= totalDuration) {
            highlightPath = null
            return
        }
        val view = holder.itemLayout
        val ctx = view.context
        val d = ctx.resources.displayMetrics.density
        val primaryColor = ctx.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
        val isGrid = viewType == FileViewType.GRID
        val hInset = ((if (isGrid) 4f else 8f) * d).toInt()
        val vInset = ((if (isGrid) 4f else 2f) * d).toInt()
        val cornerPx = if (ctx.isMaterial3Theme) 14f * d else 0f

        val drawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerPx
            setColor(ColorUtils.setAlphaComponent(primaryColor, 58))
            setStroke((2f * d).toInt().coerceAtLeast(1), ColorUtils.setAlphaComponent(primaryColor, 195))
        }

        val applyBounds = {
            if (view.width > 0 && view.height > 0) {
                drawable.setBounds(
                    hInset,
                    vInset,
                    (view.width - hInset).coerceAtLeast(hInset),
                    (view.height - vInset).coerceAtLeast(vInset)
                )
            }
        }
        applyBounds()
        val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applyBounds()
        }
        view.addOnLayoutChangeListener(layoutListener)
        view.overlay.add(drawable)
        holder.highlightDrawable = drawable
        holder.highlightLayoutListener = layoutListener

        val startFadeDelay = (HIGHLIGHT_HOLD_MS - elapsed).coerceAtLeast(0L)
        val alreadyFaded = (elapsed - HIGHLIGHT_HOLD_MS).coerceAtLeast(0L)
        val remainingFade = (HIGHLIGHT_FADE_MS - alreadyFaded).coerceAtLeast(1L)
        val initialFraction = 1f - (alreadyFaded.toFloat() / HIGHLIGHT_FADE_MS.toFloat())
        drawable.alpha = (255f * initialFraction).toInt().coerceIn(0, 255)

        val animator = ValueAnimator.ofFloat(initialFraction, 0f).apply {
            startDelay = startFadeDelay
            duration = remainingFade
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                drawable.alpha = (255f * f).toInt().coerceIn(0, 255)
                view.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) {
                        holder.clearHighlight()
                        if (highlightPath == path) {
                            highlightPath = null
                        }
                    }
                }
            })
            start()
        }
        holder.highlightAnimator = animator
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.clearHighlight()
        holder.pendingPointerUp = null
        if (holder.wasDragHovered) {
            holder.wasDragHovered = false
            holder.itemLayout.background =
                createDefaultItemBackground(holder.itemLayout.context, holder.internalType)
        }
        super.onViewRecycled(holder)
    }

    override val isAnimationEnabled: Boolean
        get() = Settings.FILE_LIST_ANIMATION.valueCompat

    companion object {
        private val PAYLOAD_STATE_CHANGED = Any()
        private val PAYLOAD_HIGHLIGHT = Any()
        private const val HIGHLIGHT_HOLD_MS = 1000L
        private const val HIGHLIGHT_FADE_MS = 2000L

        private val CALLBACK = object : DiffUtil.ItemCallback<FileItem>() {
            override fun areItemsTheSame(oldItem: FileItem, newItem: FileItem): Boolean =
                oldItem.path == newItem.path

            override fun areContentsTheSame(oldItem: FileItem, newItem: FileItem): Boolean =
                oldItem == newItem
        }

        private fun formatShortFileType(context: Context, file: FileItem): String {
            if (file.attributes.isDirectory) return context.getString(R.string.desktop_type_folder)
            val mime = file.mimeType
            val ext = file.extension.uppercase(Locale.ROOT)
            return when {
                mime.isPdf -> context.getString(R.string.desktop_type_pdf)
                mime.isApk -> context.getString(R.string.desktop_type_apk)
                mime.isImage -> if (ext.isNotEmpty()) "${context.getString(R.string.desktop_type_image)} $ext"
                else context.getString(R.string.desktop_type_image)
                mime.isVideo -> if (ext.isNotEmpty()) "${context.getString(R.string.desktop_type_video)} $ext"
                else context.getString(R.string.desktop_type_video)
                mime.isAudio -> if (ext.isNotEmpty()) "${context.getString(R.string.desktop_type_audio)} $ext"
                else context.getString(R.string.desktop_type_audio)
                file.isArchiveFile ->
                    if (ext.isNotEmpty()) "${context.getString(R.string.desktop_type_archive)} $ext"
                    else context.getString(R.string.desktop_type_archive)
                mime.type == "text" -> if (ext.isNotEmpty() && ext.length <= 6) ext
                else context.getString(R.string.desktop_type_text)
                ext.isNotEmpty() && ext.length <= 8 -> ext
                else -> context.getString(R.string.desktop_type_file)
            }
        }
    }

    class ViewHolder private constructor(
        root: View,
        internal val internalType: InternalViewType,
        val itemLayout: CheckableForegroundLinearLayout,
        val iconLayout: View,
        val iconImage: ImageView,
        val directoryThumbnailImage: ImageView?,
        val thumbnailOutlineView: View?,
        val thumbnailIconImage: ImageView?,
        val thumbnailImage: ImageView,
        val appIconBadgeImage: ImageView,
        val badgeImage: ImageView,
        val favoriteBadge: ImageView,
        val nameText: TextView,
        val descriptionText: TextView?,
        val sizeText: TextView?,
        val modifiedText: TextView?,
        val typeText: TextView?,
        val menuButton: ImageButton
    ) : RecyclerView.ViewHolder(root) {
        internal constructor(binding: FileItemListBinding, type: InternalViewType) : this(
            binding.root,
            type,
            binding.itemLayout,
            binding.iconLayout,
            binding.iconImage,
            null,
            null,
            null,
            binding.thumbnailImage,
            binding.appIconBadgeImage,
            binding.badgeImage,
            binding.favoriteBadge,
            binding.nameText,
            binding.descriptionText,
            null,
            null,
            null,
            binding.menuButton
        )

        internal constructor(binding: FileItemGridBinding, type: InternalViewType) : this(
            binding.root,
            type,
            binding.itemLayout,
            binding.iconLayout,
            binding.iconImage,
            binding.directoryThumbnailImage,
            binding.thumbnailOutlineView,
            binding.thumbnailIconImage,
            binding.thumbnailImage,
            binding.appIconBadgeImage,
            binding.badgeImage,
            binding.favoriteBadge,
            binding.nameText,
            null,
            null,
            null,
            null,
            binding.menuButton
        )

        internal constructor(binding: FileItemListDesktopBinding, type: InternalViewType) : this(
            binding.root,
            type,
            binding.itemLayout,
            binding.iconLayout,
            binding.iconImage,
            null,
            null,
            null,
            binding.thumbnailImage,
            binding.appIconBadgeImage,
            binding.badgeImage,
            binding.favoriteBadge,
            binding.nameText,
            null,
            binding.sizeText,
            binding.modifiedText,
            binding.typeText,
            binding.menuButton
        )

        internal constructor(binding: FileItemGridDesktopBinding, type: InternalViewType) : this(
            binding.root,
            type,
            binding.itemLayout,
            binding.iconLayout,
            binding.iconImage,
            binding.directoryThumbnailImage,
            binding.thumbnailOutlineView,
            binding.thumbnailIconImage,
            binding.thumbnailImage,
            binding.appIconBadgeImage,
            binding.badgeImage,
            binding.favoriteBadge,
            binding.nameText,
            null,
            null,
            null,
            null,
            binding.menuButton
        )

        lateinit var popupMenu: PopupMenu
        var highlightDrawable: GradientDrawable? = null
        var highlightAnimator: ValueAnimator? = null
        var highlightLayoutListener: View.OnLayoutChangeListener? = null
        internal var pendingPointerUp: PointerUpSnapshot? = null
        var wasDragHovered: Boolean = false

        fun clearHighlight() {
            highlightAnimator?.removeAllListeners()
            highlightAnimator?.cancel()
            highlightAnimator = null
            highlightLayoutListener?.let { itemLayout.removeOnLayoutChangeListener(it) }
            highlightLayoutListener = null
            highlightDrawable?.let { itemLayout.overlay.remove(it) }
            highlightDrawable = null
        }
    }

    interface Listener {
        fun clearSelectedFiles()
        fun selectFile(file: FileItem, selected: Boolean)
        fun selectFiles(files: FileItemSet, selected: Boolean)
        fun replaceSelectedFiles(files: FileItemSet)
        fun openFile(file: FileItem)
        fun openFileWith(file: FileItem)
        fun toggleFavorite(file: FileItem) {}
        fun openInNewTab(file: FileItem) {}
        fun openFileLocation(file: FileItem) {}
        fun cutFile(file: FileItem)
        fun copyFile(file: FileItem)
        fun confirmDeleteFile(file: FileItem)
        fun showRenameFileDialog(file: FileItem)
        fun extractFile(file: FileItem)
        fun showCreateArchiveDialog(file: FileItem)
        fun shareFile(file: FileItem)
        fun copyPath(file: FileItem)
        fun addBookmark(file: FileItem)
        fun createShortcut(file: FileItem)
        fun showPropertiesDialog(file: FileItem)
        fun onItemContextClick(file: FileItem, rawX: Float, rawY: Float): Boolean = false
        fun onMouseDoubleClickPickableFile(file: FileItem) { openFile(file) }
        fun isDragAndDropAllowed(): Boolean = false
        fun currentDragSourceDestination(): ExplorerDestination = ExplorerDestination.DIRECTORY
        fun canAcceptDropOnDirectory(files: List<FileItem>, targetPath: Path): Boolean = false
        fun onDropFilesOnDirectory(files: List<FileItem>, targetPath: Path) {}
    }
}
