/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.content.ClipData
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.google.android.material.card.MaterialCardView
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.FileListFragmentDesktopChromeIncludeBinding
import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.filejob.FileJobSnapshot
import com.masticshell.android.files.provider.archive.isArchivePath
import com.masticshell.android.files.util.dpToDimensionPixelSize
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.getDrawableByAttr

/**
 * Encapsulates all w720dp Nautilus-style MD3 desktop right-pane chrome:
 * back/forward history, softened interactive Ctrl+L path pill, transfers progress pill,
 * smart PC direct action icons (New Folder, Cut, Copy/Extract, Paste, Delete),
 * inline search, conditional selection bar (Pick & Search selection), progressive sortable
 * column headers, GNOME Nautilus floating status/selection capsule, and cursor-anchored context menu.
 */
class DesktopChromeController(
    val binding: FileListFragmentDesktopChromeIncludeBinding,
    private val rootOverlayHost: FrameLayout,
    private val contextMenuAnchor: View,
    private val nautilusPill: MaterialCardView,
    private val nautilusText: TextView,
    private val nautilusClearButton: ImageButton,
    private val colors: DesktopChromeColors,
    private val listener: Listener
) {
    interface Listener {
        fun onOpenSidebarClicked()
        fun onHistoryBackClicked()
        fun onHistoryForwardClicked()
        fun onSubmitPathInput(rawPath: String)
        fun onPathEditStateChanged(editing: Boolean)
        fun onCreateDirectoryClicked()
        fun onCreateFileClicked()
        fun onPasteClicked()
        fun onClearPasteStateClicked()
        fun onTransfersClicked()
        fun onSearchButtonClicked()
        fun onSearchQueryChanged(query: String)
        fun onSearchSubmitted(query: String)
        fun onSearchClosed()
        fun onToggleViewTypeClicked()
        fun onSortButtonClicked()
        fun onToggleDualPaneClicked()
        fun onMoreButtonClicked()
        fun onColumnHeaderClicked(by: FileSortOptions.By)
        fun onSelectionCloseClicked()
        fun onSelectionPickConfirmClicked()
        fun onSelectionFavoriteClicked()
        fun onSelectionCutClicked()
        fun onSelectionCopyOrExtractClicked()
        fun onSelectionRenameClicked()
        fun onSelectionDeleteClicked()
        fun onSelectionSelectAllClicked()
        fun onSelectionMoreClicked()
    }

    var isPathEditActive: Boolean = false
        private set

    var isValidatingPath: Boolean = false

    var isSearchBarVisible: Boolean = false
        private set

    var hasActiveTransfers: Boolean = false
        private set

    private var suppressSearchWatcher: Boolean = false
    private val transfersPillView: View
    private var hasPasteFilesForLongClick: Boolean = false
    private var lastPasteHighlighted: Boolean? = null
    private var activePopupMenu: PopupMenu? = null

    fun dismissActivePopup() {
        activePopupMenu?.dismiss()
        activePopupMenu = null
    }

    private var isNautilusLogicalVisible: Boolean = false
    private var isNautilusSelectionMode: Boolean = false
    private var isNautilusSuppressedForUndo: Boolean = false
    private var nautilusSuppressGeneration: Int = 0

    private val ctx: Context = binding.desktopToolbar.context
    private val normalIconTint = ColorStateList.valueOf(
        ctx.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
    )
    private val pasteActiveTint = ColorStateList.valueOf(
        ctx.getColorByAttr(com.google.android.material.R.attr.colorOnPrimaryContainer)
    )
    private val nautilusIdleTextColor = ctx.getColorByAttr(
        com.google.android.material.R.attr.colorOnSurfaceVariant
    )
    private val nautilusSelectedBg = ctx.getColorByAttr(
        com.google.android.material.R.attr.colorPrimaryContainer
    )
    private val nautilusSelectedTextColor = ctx.getColorByAttr(
        com.google.android.material.R.attr.colorOnPrimaryContainer
    )
    private val nautilusStrokePx = ctx.dpToDimensionPixelSize(1f).coerceAtLeast(1)

    init {
        // Apply theme-adaptive surfaces from DesktopChromeColors
        binding.desktopPathPillCard.setCardBackgroundColor(colors.pathPillSurface)
        binding.desktopPathPillCard.strokeWidth = 0
        binding.desktopColumnHeaderContainer.setBackgroundColor(colors.columnHeaderSurface)
        binding.desktopSearchBar.setBackgroundColor(colors.columnHeaderSurface)

        transfersPillView = LayoutInflater.from(ctx)
            .inflate(R.layout.toolbar_transfers_action, binding.desktopTransfersContainer, false)
        binding.desktopTransfersContainer.addView(transfersPillView)
        transfersPillView.findViewById<View>(R.id.transfersPillButton)?.setOnClickListener {
            listener.onTransfersClicked()
        }

        binding.desktopOpenSidebarButton.setOnClickListener { listener.onOpenSidebarClicked() }
        binding.desktopNavBackButton.setOnClickListener { listener.onHistoryBackClicked() }
        binding.desktopNavForwardButton.setOnClickListener { listener.onHistoryForwardClicked() }

        binding.desktopEditPathButton.setOnClickListener { listener.onPathEditStateChanged(true) }
        binding.desktopVirtualTitleText.setOnClickListener { listener.onPathEditStateChanged(true) }
        binding.breadcrumbLayout.onEmptyAreaClick = { listener.onPathEditStateChanged(true) }
        binding.desktopPathEditCloseButton.setOnClickListener { exitPathEditMode() }

        binding.desktopPathEditText.setOnEditorActionListener { v, actionId, event ->
            val isEnter = actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.action == KeyEvent.ACTION_DOWN &&
                    (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER))
            if (isEnter) {
                listener.onSubmitPathInput(v.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }
        binding.desktopPathEditText.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && isPathEditActive && !isValidatingPath) {
                exitPathEditMode()
            }
        }

        // Smart PC direct action icons
        binding.desktopNewFolderButton.setOnClickListener {
            listener.onCreateDirectoryClicked()
        }
        binding.desktopNewFolderButton.setOnLongClickListener { anchor ->
            if (!anchor.isEnabled) return@setOnLongClickListener false
            activePopupMenu?.dismiss()
            val popup = PopupMenu(anchor.context, anchor)
            activePopupMenu = popup
            popup.menu.add(Menu.NONE, MENU_NEW_FOLDER, 0, R.string.desktop_context_new_folder)
            popup.menu.add(Menu.NONE, MENU_NEW_FILE, 1, R.string.desktop_context_new_file)
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_NEW_FOLDER -> {
                        listener.onCreateDirectoryClicked()
                        true
                    }
                    MENU_NEW_FILE -> {
                        listener.onCreateFileClicked()
                        true
                    }
                    else -> false
                }
            }
            popup.setOnDismissListener { if (activePopupMenu === popup) activePopupMenu = null }
            popup.show()
            true
        }
        binding.desktopCutButton.setOnClickListener { listener.onSelectionCutClicked() }
        binding.desktopCopyButton.setOnClickListener { listener.onSelectionCopyOrExtractClicked() }
        binding.desktopPasteButton.setOnClickListener { listener.onPasteClicked() }
        binding.desktopPasteButton.setOnLongClickListener { anchor ->
            if (!hasPasteFilesForLongClick) return@setOnLongClickListener false
            activePopupMenu?.dismiss()
            val popup = PopupMenu(anchor.context, anchor)
            activePopupMenu = popup
            popup.menu.add(Menu.NONE, MENU_CLEAR_CLIPBOARD, 0, R.string.desktop_clear_clipboard)
            popup.setOnMenuItemClickListener { item ->
                if (item.itemId == MENU_CLEAR_CLIPBOARD) {
                    listener.onClearPasteStateClicked()
                    true
                } else {
                    false
                }
            }
            popup.setOnDismissListener { if (activePopupMenu === popup) activePopupMenu = null }
            popup.show()
            true
        }
        binding.desktopDeleteButton.setOnClickListener { listener.onSelectionDeleteClicked() }

        binding.desktopSearchButton.setOnClickListener { listener.onSearchButtonClicked() }
        binding.desktopViewToggleButton.setOnClickListener { listener.onToggleViewTypeClicked() }
        binding.desktopSortButton.setOnClickListener { listener.onSortButtonClicked() }
        binding.desktopDualPaneButton.setOnClickListener { listener.onToggleDualPaneClicked() }
        androidx.appcompat.widget.TooltipCompat.setTooltipText(
            binding.desktopDualPaneButton,
            ctx.getString(R.string.dual_pane_toggle)
        )
        binding.desktopMoreButton.setOnClickListener { listener.onMoreButtonClicked() }

        binding.desktopSearchCloseButton.setOnClickListener {
            closeSearch(notifyListener = true)
        }
        binding.desktopSearchClearButton.setOnClickListener {
            binding.desktopSearchEditText.setText("")
            binding.desktopSearchEditText.requestFocus()
        }
        binding.desktopSearchEditText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                binding.desktopSearchClearButton.isVisible = query.isNotEmpty()
                if (!suppressSearchWatcher && isSearchBarVisible) {
                    listener.onSearchQueryChanged(query)
                }
            }
        })
        binding.desktopSearchEditText.setOnEditorActionListener { v, actionId, event ->
            val isSearch = actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.action == KeyEvent.ACTION_DOWN &&
                    (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER))
            if (isSearch) {
                listener.onSearchSubmitted(v.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }

        binding.desktopSelectionCloseButton.setOnClickListener { listener.onSelectionCloseClicked() }
        binding.desktopSelectionPickConfirmButton.setOnClickListener { listener.onSelectionPickConfirmClicked() }
        binding.desktopSelectionFavoriteButton.setOnClickListener { listener.onSelectionFavoriteClicked() }
        binding.desktopSelectionCutButton.setOnClickListener { listener.onSelectionCutClicked() }
        binding.desktopSelectionCopyButton.setOnClickListener { listener.onSelectionCopyOrExtractClicked() }
        binding.desktopSelectionRenameButton.setOnClickListener { listener.onSelectionRenameClicked() }
        binding.desktopSelectionDeleteButton.setOnClickListener { listener.onSelectionDeleteClicked() }
        binding.desktopSelectionSelectAllButton.setOnClickListener { listener.onSelectionSelectAllClicked() }
        binding.desktopSelectionMoreButton.setOnClickListener { listener.onSelectionMoreClicked() }

        binding.colNameHeader.setOnClickListener { listener.onColumnHeaderClicked(FileSortOptions.By.NAME) }
        binding.colSizeHeader.setOnClickListener { listener.onColumnHeaderClicked(FileSortOptions.By.SIZE) }
        binding.colModifiedHeader.setOnClickListener { listener.onColumnHeaderClicked(FileSortOptions.By.LAST_MODIFIED) }
        binding.colTypeHeader.setOnClickListener { listener.onColumnHeaderClicked(FileSortOptions.By.TYPE) }

        nautilusClearButton.setOnClickListener { listener.onSelectionCloseClicked() }
    }

    private var allowSidebarToggleButton: Boolean = true
    private var allowTransfersPill: Boolean = true
    private var allowDualPaneToggleButton: Boolean = true
    private var lastAllowViewSort: Boolean = true
    private var lastToolbarMode: DesktopInteractionLogic.DesktopToolbarMode =
        DesktopInteractionLogic.DesktopToolbarMode.FULL

    fun setPaneChromeCapabilities(
        allowSidebarToggle: Boolean,
        allowTransfers: Boolean,
        allowDualPaneToggle: Boolean
    ) {
        allowSidebarToggleButton = allowSidebarToggle
        allowTransfersPill = allowTransfers
        allowDualPaneToggleButton = allowDualPaneToggle
        if (!allowSidebarToggle) {
            binding.desktopOpenSidebarButton.isVisible = false
        }
        if (!allowTransfers) {
            binding.desktopTransfersContainer.isVisible = false
        }
        applyToolbarModeVisibility()
    }

    fun setActivePaneVisual(active: Boolean) {
        binding.desktopToolbar.alpha = if (active) 1f else 0.78f
    }

    fun updateNautilusPillMaxWidth(paneWidthPx: Int) {
        if (paneWidthPx <= 0) return
        val d = ctx.resources.displayMetrics.density
        val marginReserve = (48f * d).toInt()
        val minW = (120f * d).toInt()
        nautilusText.maxWidth = (paneWidthPx - marginReserve).coerceAtLeast(minW)
    }

    fun setSidebarOpen(open: Boolean) {
        binding.desktopOpenSidebarButton.isVisible = allowSidebarToggleButton && !open
    }

    fun updateHistoryButtons(canGoBack: Boolean, canGoForward: Boolean) {
        binding.desktopNavBackButton.isEnabled = canGoBack
        binding.desktopNavBackButton.alpha = if (canGoBack) 1f else 0.34f
        binding.desktopNavForwardButton.isEnabled = canGoForward
        binding.desktopNavForwardButton.alpha = if (canGoForward) 1f else 0.34f
    }

    fun updateDestinationHeader(
        destination: ExplorerDestination,
        virtualTitle: String?,
        pickOptions: PickOptions?,
        viewType: FileViewType
    ) {
        val isDir = destination == ExplorerDestination.DIRECTORY
        binding.breadcrumbLayout.isVisible = isDir
        binding.desktopVirtualTitleText.isVisible = !isDir
        if (!isDir) {
            binding.desktopVirtualTitleText.text = virtualTitle.orEmpty()
        }

        val allowViewSort = destination == ExplorerDestination.DIRECTORY ||
            destination == ExplorerDestination.FAVORITES
        lastAllowViewSort = allowViewSort
        applyToolbarModeVisibility()

        val isGrid = viewType == FileViewType.GRID
        binding.desktopViewToggleButton.setImageResource(
            if (isGrid) R.drawable.ic_menu_view_list_24dp else R.drawable.ic_pdf_grid_view_24dp
        )
        binding.desktopViewToggleButton.contentDescription = ctx.getString(
            if (isGrid) R.string.desktop_toggle_view_list else R.string.desktop_toggle_view_grid
        )

        if (pickOptions != null) {
            binding.desktopPickBanner.isVisible = true
            binding.desktopPickBannerText.text = when (pickOptions.mode) {
                PickOptions.Mode.OPEN_FILE -> ctx.resources.getQuantityString(
                    R.plurals.file_list_title_open_file,
                    if (pickOptions.allowMultiple) 2 else 1
                )
                PickOptions.Mode.CREATE_FILE -> ctx.getString(R.string.file_list_title_create_file)
                PickOptions.Mode.OPEN_DIRECTORY -> ctx.resources.getQuantityString(
                    R.plurals.file_list_title_open_directory,
                    1
                )
            }
        } else {
            binding.desktopPickBanner.isVisible = false
        }
    }

    fun updateToolbarActions(
        state: DesktopInteractionLogic.ToolbarActionState,
        mode: DesktopInteractionLogic.DesktopToolbarMode,
        hasPasteFiles: Boolean
    ) {
        hasPasteFilesForLongClick = hasPasteFiles
        lastToolbarMode = mode
        applyToolbarModeVisibility()

        if (!state.showDirectActions ||
            mode == DesktopInteractionLogic.DesktopToolbarMode.COMPACT ||
            mode == DesktopInteractionLogic.DesktopToolbarMode.ULTRA_COMPACT
        ) {
            binding.desktopNewFolderButton.isVisible = false
            binding.desktopCutButton.isVisible = false
            binding.desktopCopyButton.isVisible = false
            binding.desktopPasteButton.isVisible = false
            binding.desktopDeleteButton.isVisible = false
            binding.desktopToolbarActionsDivider.isVisible = false
            return
        }

        val showFullDirectActions = mode == DesktopInteractionLogic.DesktopToolbarMode.FULL
        binding.desktopToolbarActionsDivider.isVisible = true
        binding.desktopNewFolderButton.isVisible = true
        applyActionEnabled(binding.desktopNewFolderButton, state.newFolderEnabled)

        if (showFullDirectActions) {
            binding.desktopCutButton.isVisible = true
            binding.desktopCopyButton.isVisible = true
            binding.desktopPasteButton.isVisible = true
            binding.desktopDeleteButton.isVisible = true

            applyActionEnabled(binding.desktopCutButton, state.cutEnabled)
            applyActionEnabled(binding.desktopCopyButton, state.copyEnabled)
            applyActionEnabled(binding.desktopDeleteButton, state.deleteEnabled)
            binding.desktopCopyButton.setImageResource(
                if (state.copyIsExtract) R.drawable.extract_icon_control_normal_24dp
                else R.drawable.copy_icon_control_normal_24dp
            )
            binding.desktopCopyButton.contentDescription = ctx.getString(
                if (state.copyIsExtract) R.string.file_list_select_action_extract else R.string.copy
            )
        } else {
            binding.desktopCutButton.isVisible = false
            binding.desktopCopyButton.isVisible = false
            binding.desktopDeleteButton.isVisible = false
            binding.desktopPasteButton.isVisible = state.pasteEnabled
        }

        // Highlight Paste button with a soft MD3 tonal pill when clipboard is ready to paste
        binding.desktopPasteButton.isEnabled = state.pasteEnabled
        binding.desktopPasteButton.alpha = if (state.pasteEnabled) 1f else 0.34f
        if (lastPasteHighlighted != state.pasteEnabled) {
            lastPasteHighlighted = state.pasteEnabled
            if (state.pasteEnabled) {
                binding.desktopPasteButton.imageTintList = pasteActiveTint
                binding.desktopPasteButton.background = createTonalActiveButtonDrawable()
            } else {
                binding.desktopPasteButton.imageTintList = normalIconTint
                binding.desktopPasteButton.background = ctx.getDrawableByAttr(
                    androidx.appcompat.R.attr.selectableItemBackgroundBorderless
                )
            }
        }
    }

    private fun applyToolbarModeVisibility() {
        val isCompactOrUltra = lastToolbarMode == DesktopInteractionLogic.DesktopToolbarMode.COMPACT ||
            lastToolbarMode == DesktopInteractionLogic.DesktopToolbarMode.ULTRA_COMPACT
        val isUltra = lastToolbarMode == DesktopInteractionLogic.DesktopToolbarMode.ULTRA_COMPACT
        binding.desktopNavForwardButton.isVisible = !isCompactOrUltra
        binding.desktopSearchButton.isVisible = !isUltra
        binding.desktopViewToggleButton.isVisible = lastAllowViewSort && !isCompactOrUltra
        binding.desktopSortButton.isVisible = lastAllowViewSort && !isCompactOrUltra
        binding.desktopDualPaneButton.isVisible = allowDualPaneToggleButton && !isCompactOrUltra
    }

    private fun applyActionEnabled(button: ImageButton, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.34f
    }

    private fun createTonalActiveButtonDrawable(): RippleDrawable {
        val d = ctx.resources.displayMetrics.density
        val r = 16f * d
        val rippleColor = ColorStateList.valueOf(
            ctx.getColorByAttr(androidx.appcompat.R.attr.colorControlHighlight)
        )
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(ctx.getColorByAttr(com.google.android.material.R.attr.colorPrimaryContainer))
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(0xFEFFFFFF.toInt())
        }
        return RippleDrawable(rippleColor, content, mask)
    }

    fun enterPathEditMode(initialPathText: String) {
        if (isSearchBarVisible) {
            closeSearch(notifyListener = true)
        }
        isPathEditActive = true
        binding.desktopPathDisplayRow.isVisible = false
        binding.desktopPathEditRow.isVisible = true
        binding.desktopPathEditText.setText(initialPathText)
        binding.desktopPathEditText.requestFocus()
        binding.desktopPathEditText.selectAll()
        showKeyboard(binding.desktopPathEditText)
    }

    fun exitPathEditMode() {
        if (!isPathEditActive) return
        isPathEditActive = false
        isValidatingPath = false
        hideKeyboard(binding.desktopPathEditText)
        binding.desktopPathEditText.clearFocus()
        binding.desktopPathEditRow.isVisible = false
        binding.desktopPathDisplayRow.isVisible = true
        listener.onPathEditStateChanged(false)
    }

    fun openSearch(initialQuery: String) {
        if (isPathEditActive) {
            exitPathEditMode()
        }
        isSearchBarVisible = true
        binding.desktopSearchBar.isVisible = true
        suppressSearchWatcher = true
        binding.desktopSearchEditText.setText(initialQuery)
        binding.desktopSearchEditText.setSelection(initialQuery.length)
        suppressSearchWatcher = false
        binding.desktopSearchClearButton.isVisible = initialQuery.isNotEmpty()
        binding.desktopSearchEditText.requestFocus()
        showKeyboard(binding.desktopSearchEditText)
    }

    fun closeSearch(notifyListener: Boolean) {
        if (!isSearchBarVisible) return
        isSearchBarVisible = false
        hideKeyboard(binding.desktopSearchEditText)
        binding.desktopSearchEditText.clearFocus()
        suppressSearchWatcher = true
        binding.desktopSearchEditText.setText("")
        suppressSearchWatcher = false
        binding.desktopSearchBar.isVisible = false
        if (notifyListener) {
            listener.onSearchClosed()
        }
    }

    fun updateTransfers(jobs: List<FileJobSnapshot>) {
        val hasJobs = jobs.isNotEmpty()
        hasActiveTransfers = allowTransfersPill && hasJobs
        binding.desktopTransfersContainer.isVisible = allowTransfersPill && hasJobs
        if (!allowTransfersPill || !hasJobs) return
        val spinner = transfersPillView.findViewById<View>(R.id.transfersSpinner)
        val pausedIcon = transfersPillView.findViewById<ImageView>(R.id.transfersPausedIcon)
        val label = transfersPillView.findViewById<TextView>(R.id.transfersLabel)
        val allPaused = jobs.all { it.isPaused }
        spinner?.isVisible = !allPaused
        pausedIcon?.isVisible = allPaused
        label?.text = if (jobs.size == 1 && jobs[0].percent >= 0) {
            "${jobs[0].percent}%"
        } else {
            jobs.size.toString()
        }
    }

    fun updateSelectionBar(
        selectedFiles: FileItemSet,
        pickOptions: PickOptions?,
        allFavorites: Boolean
    ) {
        val hasSelection = selectedFiles.isNotEmpty()
        // Normal browsing uses the smart PC toolbar + Nautilus pill (no jarring toolbar swap!).
        // Keep the contextual selection bar ONLY for Pick Mode confirmation or Search-result selection
        // (where desktopSearchBar covers the normal toolbar).
        val showBar = hasSelection && (pickOptions != null || isSearchBarVisible)
        binding.desktopSelectionBar.isVisible = showBar
        if (!showBar) return

        binding.desktopSelectionCountText.text = ctx.getString(
            R.string.file_list_select_title_format,
            selectedFiles.size
        )

        if (pickOptions != null) {
            binding.desktopSelectionPickConfirmButton.isVisible = true
            val isCreate = pickOptions.mode == PickOptions.Mode.CREATE_FILE
            binding.desktopSelectionPickConfirmText.setText(
                if (isCreate) R.string.save else R.string.select
            )
            binding.desktopSelectionFavoriteButton.isVisible = false
            binding.desktopSelectionCutButton.isVisible = false
            binding.desktopSelectionCopyButton.isVisible = false
            binding.desktopSelectionRenameButton.isVisible = false
            binding.desktopSelectionDeleteButton.isVisible = false
            binding.desktopSelectionSelectAllButton.isVisible = pickOptions.allowMultiple
            binding.desktopSelectionMoreButton.isVisible = false
        } else {
            binding.desktopSelectionPickConfirmButton.isVisible = false
            val anyReadOnly = selectedFiles.any { it.path.fileSystem.isReadOnly }
            val allArchives = selectedFiles.all { it.path.isArchivePath }
            binding.desktopSelectionFavoriteButton.isVisible = true
            binding.desktopSelectionFavoriteButton.setImageResource(
                if (allFavorites) R.drawable.ic_star_filled_control_normal_24dp
                else R.drawable.ic_star_outline_control_normal_24dp
            )
            binding.desktopSelectionCutButton.isVisible = !anyReadOnly
            binding.desktopSelectionCopyButton.isVisible = true
            binding.desktopSelectionCopyButton.setImageResource(
                if (allArchives) R.drawable.extract_icon_control_normal_24dp
                else R.drawable.copy_icon_control_normal_24dp
            )
            binding.desktopSelectionCopyButton.contentDescription = ctx.getString(
                if (allArchives) R.string.file_list_select_action_extract else R.string.copy
            )
            binding.desktopSelectionRenameButton.isVisible =
                selectedFiles.size == 1 && !anyReadOnly
            binding.desktopSelectionDeleteButton.isVisible = !anyReadOnly
            binding.desktopSelectionSelectAllButton.isVisible = true
            binding.desktopSelectionMoreButton.isVisible = true
        }
    }

    fun updateColumnHeaders(
        visible: Boolean,
        sortOptions: FileSortOptions,
        visibility: DesktopInteractionLogic.DesktopColumnVisibility,
        sortable: Boolean
    ) {
        binding.desktopColumnHeaderContainer.isVisible = visible
        if (!visible) return

        binding.colSizeHeader.isVisible = visibility.showSize
        binding.colModifiedHeader.isVisible = visibility.showModified
        binding.colTypeHeader.isVisible = visibility.showType

        val primary = ctx.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
        val secondary = ctx.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val arrow = if (sortOptions.order == FileSortOptions.Order.ASCENDING) " ▴" else " ▾"

        fun styleHeader(tv: TextView, labelRes: Int, by: FileSortOptions.By) {
            val base = ctx.getString(labelRes)
            val isActive = sortable && sortOptions.by == by
            tv.text = if (isActive) "$base$arrow" else base
            tv.setTextColor(if (isActive) primary else secondary)
            tv.isClickable = sortable
        }

        styleHeader(binding.colNameHeader, R.string.desktop_col_name, FileSortOptions.By.NAME)
        styleHeader(binding.colSizeHeader, R.string.desktop_col_size, FileSortOptions.By.SIZE)
        styleHeader(binding.colModifiedHeader, R.string.desktop_col_modified, FileSortOptions.By.LAST_MODIFIED)
        styleHeader(binding.colTypeHeader, R.string.desktop_col_type, FileSortOptions.By.TYPE)
    }

    fun updateNautilusPill(visible: Boolean, text: String, isSelectionMode: Boolean) {
        isNautilusLogicalVisible = visible && text.isNotBlank()
        isNautilusSelectionMode = isSelectionMode

        if (!isNautilusLogicalVisible) {
            nautilusPill.animate().cancel()
            nautilusPill.isVisible = false
            nautilusPill.isClickable = false
            nautilusClearButton.isClickable = false
            return
        }

        nautilusText.text = text
        if (isSelectionMode) {
            nautilusPill.setCardBackgroundColor(nautilusSelectedBg)
            nautilusPill.strokeWidth = 0
            nautilusText.setTextColor(nautilusSelectedTextColor)
            nautilusText.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            nautilusClearButton.isVisible = true
        } else {
            nautilusPill.setCardBackgroundColor(colors.nautilusPillSurface)
            nautilusPill.strokeWidth = nautilusStrokePx
            nautilusPill.strokeColor = colors.cardBorder
            nautilusText.setTextColor(nautilusIdleTextColor)
            nautilusText.typeface = Typeface.DEFAULT
            nautilusClearButton.isVisible = false
        }

        if (isNautilusSuppressedForUndo) {
            nautilusPill.animate().cancel()
            nautilusPill.isInvisible = true
            nautilusPill.alpha = 0f
            nautilusPill.isClickable = false
            nautilusClearButton.isClickable = false
        } else {
            val isMidFadeIn = nautilusPill.isVisible && nautilusPill.alpha < 1f
            if (!isMidFadeIn) {
                nautilusPill.animate().cancel()
                nautilusPill.isVisible = true
                nautilusPill.isInvisible = false
                nautilusPill.alpha = 1f
            }
            nautilusPill.isClickable = isSelectionMode
            nautilusClearButton.isClickable = isSelectionMode
        }
    }

    fun setNautilusPillSuppressedForUndo(suppressed: Boolean) {
        if (isNautilusSuppressedForUndo == suppressed) return
        isNautilusSuppressedForUndo = suppressed
        val gen = ++nautilusSuppressGeneration
        nautilusPill.animate().cancel()

        if (!isNautilusLogicalVisible) {
            nautilusPill.isVisible = false
            return
        }

        if (suppressed) {
            nautilusPill.isClickable = false
            nautilusClearButton.isClickable = false
            nautilusPill.animate()
                .alpha(0f)
                .setDuration(120L)
                .setInterpolator(FastOutSlowInInterpolator())
                .withEndAction {
                    if (nautilusSuppressGeneration == gen && isNautilusSuppressedForUndo && isNautilusLogicalVisible) {
                        nautilusPill.isInvisible = true
                    }
                }
                .start()
        } else {
            nautilusPill.isVisible = true
            nautilusPill.isInvisible = false
            nautilusPill.isClickable = isNautilusSelectionMode
            nautilusClearButton.isClickable = isNautilusSelectionMode
            nautilusPill.animate()
                .alpha(1f)
                .setDuration(150L)
                .setInterpolator(FastOutSlowInInterpolator())
                .start()
        }
    }

    /**
     * Positions the reusable 1x1 invisible anchor view at screen coordinates (rawX, rawY) inside
     * [rootOverlayHost] and returns a PopupMenu cleanly anchored to the cursor without restricted APIs.
     */
    fun createCursorAnchoredPopupMenu(rawX: Float, rawY: Float): PopupMenu {
        activePopupMenu?.dismiss()
        val loc = IntArray(2)
        rootOverlayHost.getLocationOnScreen(loc)
        val localX = (rawX - loc[0]).toInt().coerceIn(0, (rootOverlayHost.width - 1).coerceAtLeast(0))
        val localY = (rawY - loc[1]).toInt().coerceIn(0, (rootOverlayHost.height - 1).coerceAtLeast(0))
        contextMenuAnchor.translationX = localX.toFloat()
        contextMenuAnchor.translationY = localY.toFloat()
        val popup = PopupMenu(rootOverlayHost.context, contextMenuAnchor, Gravity.START)
        activePopupMenu = popup
        popup.setOnDismissListener { if (activePopupMenu === popup) activePopupMenu = null }
        return popup
    }

    private fun showKeyboard(view: View) {
        val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard(view: View) {
        val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    companion object {
        private const val MENU_NEW_FOLDER = 1
        private const val MENU_NEW_FILE = 2
        private const val MENU_CLEAR_CLIPBOARD = 3

        fun createDragShadow(
            context: Context,
            files: List<FileItem>,
            isTouchDrag: Boolean = false
        ): View.DragShadowBuilder {
            val d = context.resources.displayMetrics.density
            val label = if (files.size == 1) {
                files.single().name
            } else {
                context.getString(R.string.desktop_drag_items_count, files.size)
            }
            val pill = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 18 * d
                    setColor(context.getColorByAttr(com.google.android.material.R.attr.colorPrimaryContainer))
                    setStroke((1 * d).toInt().coerceAtLeast(1), context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary))
                }
                val tv = TextView(context).apply {
                    text = label
                    maxLines = 1
                    maxWidth = (220 * d).toInt()
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnPrimaryContainer))
                    textSize = 13f
                }
                addView(tv)
            }
            val wSpec = View.MeasureSpec.makeMeasureSpec((260 * d).toInt(), View.MeasureSpec.AT_MOST)
            val hSpec = View.MeasureSpec.makeMeasureSpec((48 * d).toInt(), View.MeasureSpec.AT_MOST)
            pill.measure(wSpec, hSpec)
            pill.layout(0, 0, pill.measuredWidth, pill.measuredHeight)
            val touchLiftPx = if (isTouchDrag) (34 * d).toInt() else 0
            return object : View.DragShadowBuilder(pill) {
                override fun onProvideShadowMetrics(outShadowSize: Point, outShadowTouchPoint: Point) {
                    val totalH = pill.measuredHeight + touchLiftPx
                    outShadowSize.set(pill.measuredWidth, totalH)
                    if (isTouchDrag) {
                        // Place touch point near bottom of padded shadow so pill floats cleanly above fingertip.
                        outShadowTouchPoint.set(
                            pill.measuredWidth / 2,
                            (totalH - (6 * d).toInt()).coerceIn(0, totalH)
                        )
                    } else {
                        outShadowTouchPoint.set(
                            (18 * d).toInt().coerceAtMost(pill.measuredWidth / 2),
                            pill.measuredHeight / 2
                        )
                    }
                }

                override fun onDrawShadow(canvas: Canvas) {
                    pill.draw(canvas)
                }
            }
        }

        fun createLightweightDragClipData(files: List<FileItem>): ClipData {
            val label = if (files.size == 1) files[0].name else "${files.size} items"
            return ClipData.newPlainText(label, files.take(10).joinToString("\n") { it.name })
        }
    }
}
