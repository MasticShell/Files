/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.navigation

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.os.storage.StorageVolume
import android.view.DragEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.masticshell.android.files.R
import com.masticshell.android.files.about.AboutActivity
import com.masticshell.android.files.databinding.NavigationFragmentBinding
import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.file.JavaFile
import com.masticshell.android.files.filejob.FileJobService
import com.masticshell.android.files.filelist.DesktopChromeColors
import com.masticshell.android.files.filelist.DesktopDragPayload
import com.masticshell.android.files.filelist.ExplorerDestination
import com.masticshell.android.files.settings.SettingsActivity
import com.masticshell.android.files.storage.FileSystemRoot
import com.masticshell.android.files.storage.RemovableVolumePrefsStore
import com.masticshell.android.files.util.createIntent
import com.masticshell.android.files.util.dpToDimensionPixelSize
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.startActivitySafe

class NavigationFragment : Fragment(), NavigationItem.Listener {
    private lateinit var binding: NavigationFragmentBinding

    private lateinit var adapter: NavigationListAdapter

    lateinit var listener: Listener

    private var isDesktopSplitLayout: Boolean = false
    private var desktopFooterCardBg: Int = 0
    private var latestRawItems: List<NavigationItem?> = emptyList()
    private var isTrashDragHovered: Boolean = false
    private var lastJobsWereActive: Boolean = false
    private var lastStatsRefreshAtMs: Long = 0L
    private var storageStatsJob: Job? = null
    private var cachedStorageStats: Map<String, StorageSpaceStats> = emptyMap()
    private var activePopupMenu: androidx.appcompat.widget.PopupMenu? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        NavigationFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        val context = requireContext()
        isDesktopSplitLayout = resources.getBoolean(R.bool.is_desktop_split_layout)
        val pickMode = listener.isPickMode

        binding.desktopSidebarHeader.isVisible = isDesktopSplitLayout
        binding.brandHeader.isVisible = !isDesktopSplitLayout
        binding.footerLayout.isVisible = true

        if (isDesktopSplitLayout) {
            desktopFooterCardBg = DesktopChromeColors.resolve(context).inactiveTabHoverSurface
            binding.settingsButton.setCardBackgroundColor(desktopFooterCardBg)
            binding.desktopHomeHeaderButton.isInvisible = pickMode && !listener.allowPickOnHome
            binding.trashFooterButton.isVisible = !pickMode
            binding.desktopFooterSpace.isVisible = !pickMode
            binding.aboutButton.isVisible = false
            binding.phoneFooterSpace.isVisible = false
        } else {
            binding.trashFooterButton.isVisible = false
            binding.desktopFooterSpace.isVisible = false
            binding.aboutButton.isVisible = true
            binding.phoneFooterSpace.isVisible = true
        }

        val baseHeaderTop = context.dpToDimensionPixelSize(10)
        val baseFooterStart = binding.footerLayout.paddingStart
        val baseFooterTop = binding.footerLayout.paddingTop
        val baseFooterEnd = binding.footerLayout.paddingEnd
        val baseFooterBottom = context.dpToDimensionPixelSize(12)
        val baseDesktopHeaderStart = binding.desktopSidebarHeader.paddingStart
        val baseDesktopHeaderTop = binding.desktopSidebarHeader.paddingTop
        val baseDesktopHeaderEnd = binding.desktopSidebarHeader.paddingEnd
        val baseDesktopHeaderBottom = binding.desktopSidebarHeader.paddingBottom
        val baseDesktopHeaderMinHeight = binding.desktopSidebarHeader.minimumHeight
        val baseDesktopListTop = binding.recyclerView.paddingTop
        val baseDesktopListEnd = binding.recyclerView.paddingEnd
        val baseDesktopListBottom = context.dpToDimensionPixelSize(8)

        ViewCompat.setOnApplyWindowInsetsListener(binding.drawerRoot) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            if (isDesktopSplitLayout) {
                val isRtl = binding.drawerRoot.layoutDirection == View.LAYOUT_DIRECTION_RTL
                val leadingBar = if (isRtl) bars.right else bars.left
                binding.desktopSidebarHeader.setPaddingRelative(
                    baseDesktopHeaderStart + leadingBar,
                    baseDesktopHeaderTop + bars.top,
                    baseDesktopHeaderEnd,
                    baseDesktopHeaderBottom
                )
                binding.desktopSidebarHeader.minimumHeight = baseDesktopHeaderMinHeight + bars.top
                binding.recyclerView.setPaddingRelative(
                    leadingBar,
                    baseDesktopListTop,
                    baseDesktopListEnd,
                    baseDesktopListBottom
                )
                binding.footerLayout.setPaddingRelative(
                    baseFooterStart + leadingBar,
                    baseFooterTop,
                    baseFooterEnd,
                    baseFooterBottom + bars.bottom
                )
            } else {
                binding.brandHeader.updatePadding(top = baseHeaderTop + bars.top)
                binding.footerLayout.updatePadding(bottom = baseFooterBottom + bars.bottom)
            }
            insets
        }

        binding.desktopSidebarToggleButton.setOnClickListener {
            listener.toggleDesktopSidebar()
        }
        binding.desktopHomeHeaderButton.setOnClickListener {
            navigateToHome()
            closeNavigationDrawer()
        }
        attachDestinationContextMenu(binding.desktopHomeHeaderButton, ExplorerDestination.HOME)
        binding.homeHeaderButton.setOnClickListener {
            navigateToHome()
            closeNavigationDrawer()
        }
        attachDestinationContextMenu(binding.homeHeaderButton, ExplorerDestination.HOME)
        binding.trashFooterButton.setOnClickListener {
            navigateToTrash()
            closeNavigationDrawer()
        }
        attachDestinationContextMenu(binding.trashFooterButton, ExplorerDestination.TRASH)
        binding.settingsButton.setOnClickListener {
            launchIntent(SettingsActivity::class.createIntent())
            closeNavigationDrawer()
        }
        binding.aboutButton.setOnClickListener {
            launchIntent(AboutActivity::class.createIntent())
            closeNavigationDrawer()
        }

        if (isDesktopSplitLayout) {
            setupTrashFooterDragTarget()
        }

        binding.recyclerView.setHasFixedSize(true)
        binding.recyclerView.layoutManager = LinearLayoutManager(context)
        adapter = NavigationListAdapter(this, context, isDesktopSplitLayout)
        binding.recyclerView.adapter = adapter

        val viewLifecycleOwner = viewLifecycleOwner
        NavigationItemListLiveData.observe(viewLifecycleOwner) { onNavigationItemsChanged(it) }
        listener.observeCurrentPath(viewLifecycleOwner) { onCurrentPathChanged(it) }
        listener.observeCurrentDestination(viewLifecycleOwner) {
            updateHomeHeaderCheckedState()
            updateTrashFooterState()
            adapter.notifyCheckedChanged()
        }
        if (isDesktopSplitLayout) {
            FileJobService.activeJobsLiveData.observe(viewLifecycleOwner) { jobs ->
                val active = jobs.isNotEmpty()
                if (lastJobsWereActive && !active) {
                    refreshStorageStatsAsync(force = true)
                }
                lastJobsWereActive = active
            }
        }
        updateHomeHeaderCheckedState()
        updateTrashFooterState()
    }

    override fun onResume() {
        super.onResume()
        if (isDesktopSplitLayout) {
            refreshStorageStatsAsync(force = false)
        }
    }

    override fun onDestroyView() {
        activePopupMenu?.dismiss()
        activePopupMenu = null
        if (this::adapter.isInitialized) {
            adapter.dismissActivePopup()
        }
        storageStatsJob?.cancel()
        storageStatsJob = null
        super.onDestroyView()
    }

    private fun setupTrashFooterDragTarget() {
        binding.trashFooterButton.setOnDragListener { _, event ->
            if (listener.isPickMode) return@setOnDragListener false
            val payload = event.localState as? DesktopDragPayload ?: return@setOnDragListener false
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> {
                    if (listener.canAcceptDropOnTrash(payload.files)) {
                        if (!isTrashDragHovered) {
                            isTrashDragHovered = true
                            updateTrashFooterState()
                        }
                    }
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    if (isTrashDragHovered) {
                        isTrashDragHovered = false
                        updateTrashFooterState()
                    }
                    true
                }
                DragEvent.ACTION_DROP -> {
                    if (isTrashDragHovered) {
                        isTrashDragHovered = false
                        updateTrashFooterState()
                    }
                    listener.onDropFilesOnTrash(payload)
                    true
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    if (isTrashDragHovered) {
                        isTrashDragHovered = false
                        updateTrashFooterState()
                    }
                    true
                }
                else -> true
            }
        }
    }

    private fun updateHomeHeaderCheckedState() {
        val ctx = context ?: return
        val isHome = listener.currentDestination == ExplorerDestination.HOME ||
            listener.currentDestination == ExplorerDestination.RECENTS
        if (isDesktopSplitLayout) {
            val bgColor = if (isHome) {
                ctx.getColorByAttr(com.google.android.material.R.attr.colorPrimaryContainer)
            } else {
                Color.TRANSPARENT
            }
            val textColor = ctx.getColorByAttr(
                if (isHome) {
                    com.google.android.material.R.attr.colorOnPrimaryContainer
                } else {
                    android.R.attr.textColorPrimary
                }
            )
            binding.desktopHomeHeaderButton.setCardBackgroundColor(bgColor)
            binding.desktopHomeHeaderTitle.setTextColor(textColor)
        } else {
            val bgColor = if (isHome) {
                ctx.getColorByAttr(com.google.android.material.R.attr.colorSecondaryContainer)
            } else {
                Color.TRANSPARENT
            }
            val textColor = ctx.getColorByAttr(
                if (isHome) {
                    com.google.android.material.R.attr.colorOnSecondaryContainer
                } else {
                    android.R.attr.textColorPrimary
                }
            )
            binding.homeHeaderButton.setCardBackgroundColor(bgColor)
            binding.homeHeaderTitle.setTextColor(textColor)
        }
    }

    private fun updateTrashFooterState() {
        if (!isDesktopSplitLayout) return
        val ctx = context ?: return
        val isTrashActive = listener.currentDestination == ExplorerDestination.TRASH
        val card = binding.trashFooterButton
        val icon = binding.trashFooterIcon
        val text = binding.trashFooterText

        when {
            isTrashDragHovered -> {
                card.setCardBackgroundColor(
                    ctx.getColorByAttr(com.google.android.material.R.attr.colorSecondaryContainer)
                )
                card.strokeWidth = ctx.dpToDimensionPixelSize(1.5f)
                card.strokeColor = ctx.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
                val fg = ctx.getColorByAttr(
                    com.google.android.material.R.attr.colorOnSecondaryContainer
                )
                icon.imageTintList = ColorStateList.valueOf(fg)
                text.setTextColor(fg)
            }
            isTrashActive -> {
                card.setCardBackgroundColor(
                    ctx.getColorByAttr(com.google.android.material.R.attr.colorPrimaryContainer)
                )
                card.strokeWidth = 0
                val fg = ctx.getColorByAttr(
                    com.google.android.material.R.attr.colorOnPrimaryContainer
                )
                icon.imageTintList = ColorStateList.valueOf(fg)
                text.setTextColor(fg)
            }
            else -> {
                card.setCardBackgroundColor(
                    desktopFooterCardBg.takeIf { it != 0 }
                        ?: ctx.getColorByAttr(com.google.android.material.R.attr.colorSurfaceContainerHigh)
                )
                card.strokeWidth = 0
                icon.imageTintList = ColorStateList.valueOf(
                    ctx.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
                )
                text.setTextColor(ctx.getColorByAttr(android.R.attr.textColorPrimary))
            }
        }
    }

    private fun onNavigationItemsChanged(navigationItems: List<NavigationItem?>) {
        latestRawItems = navigationItems
        if (isDesktopSplitLayout) {
            adapter.submitDiff(buildDesktopNavigationItems(navigationItems))
            refreshStorageStatsAsync(force = true)
        } else {
            val pickMode = listener.isPickMode
            val filtered = if (pickMode) {
                // Hide Favorites & Trash in Pick mode so pick sessions stay cleanly in browseable folders
                val cleaned = navigationItems.filter { item ->
                    item == null || (item.id != -1002L && !item.isTrashDropTarget)
                }
                cleaned.dropWhile { it == null }
            } else {
                navigationItems
            }
            adapter.replace(filtered)
        }
    }

    private fun buildDesktopNavigationItems(rawItems: List<NavigationItem?>): List<NavigationItem?> {
        val ctx = context ?: return emptyList()
        val pickMode = listener.isPickMode

        val topItems = mutableListOf<NavigationItem>()
        val folderItems = mutableListOf<NavigationItem>()
        val storageItems = mutableListOf<NavigationItem>()
        val networkItems = mutableListOf<NavigationItem>()

        for (item in rawItems) {
            if (item == null) continue
            if (item.isTrashDropTarget) continue
            if (pickMode && item.id == -1002L) continue
            when (item.desktopSection) {
                DesktopSidebarSection.TOP -> topItems.add(item)
                DesktopSidebarSection.FOLDERS -> folderItems.add(item)
                DesktopSidebarSection.STORAGES -> storageItems.add(item)
                DesktopSidebarSection.NETWORK -> networkItems.add(item)
                null -> Unit
            }
        }

        return mutableListOf<NavigationItem?>().apply {
            addAll(topItems)

            if (folderItems.isNotEmpty()) {
                val collapsed = SidebarSectionPrefs.isCollapsed(ctx, DesktopSidebarSection.FOLDERS)
                add(SectionHeaderItem(DesktopSidebarSection.FOLDERS, collapsed))
                if (!collapsed) addAll(folderItems)
            }

            if (storageItems.isNotEmpty()) {
                val collapsed = SidebarSectionPrefs.isCollapsed(ctx, DesktopSidebarSection.STORAGES)
                add(SectionHeaderItem(DesktopSidebarSection.STORAGES, collapsed))
                if (!collapsed) addAll(storageItems)
            }

            if (networkItems.isNotEmpty()) {
                val collapsed = SidebarSectionPrefs.isCollapsed(ctx, DesktopSidebarSection.NETWORK)
                add(SectionHeaderItem(DesktopSidebarSection.NETWORK, collapsed))
                if (!collapsed) addAll(networkItems)
            }
        }
    }

    private fun refreshStorageStatsAsync(force: Boolean) {
        if (!isDesktopSplitLayout || !isAdded) return
        if (!force && storageStatsJob?.isActive == true) return
        val now = SystemClock.elapsedRealtime()
        if (!force && cachedStorageStats.isNotEmpty() && now - lastStatsRefreshAtMs < STORAGE_STATS_TTL_MS) {
            adapter.updateStorageStats(cachedStorageStats)
            return
        }
        val linuxPaths = latestRawItems
            .mapNotNull { item ->
                if (item != null && item.isDesktopStorageCard) item.storageLinuxPath else null
            }
            .distinct()
        if (linuxPaths.isEmpty()) return

        storageStatsJob?.cancel()
        storageStatsJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val map = LinkedHashMap<String, StorageSpaceStats>(linuxPaths.size)
                for (path in linuxPaths) {
                    val stats = withTimeoutOrNull(STORAGE_STAT_TIMEOUT_MS) {
                        queryLinuxSpaceStats(path)
                    }
                    if (stats != null) {
                        map[path] = stats
                    }
                }
                map
            }
            if (!isAdded) return@launch
            lastStatsRefreshAtMs = SystemClock.elapsedRealtime()
            cachedStorageStats = result
            adapter.updateStorageStats(result)
        }
    }

    private fun queryLinuxSpaceStats(linuxPath: String): StorageSpaceStats? {
        return try {
            var total = JavaFile.getTotalSpace(linuxPath)
            val free = when {
                total > 0L -> JavaFile.getFreeSpace(linuxPath)
                linuxPath == FileSystemRoot.LINUX_PATH -> {
                    val sysPath = Environment.getRootDirectory().path
                    total = JavaFile.getTotalSpace(sysPath)
                    JavaFile.getFreeSpace(sysPath)
                }
                else -> 0L
            }
            if (total > 0L) StorageSpaceStats(freeBytes = free, totalBytes = total) else null
        } catch (_: Exception) {
            null
        }
    }

    private fun onCurrentPathChanged(path: Path) {
        adapter.notifyCheckedChanged()
    }

    override val currentPath: Path
        get() = listener.currentPath

    override val currentDestination: ExplorerDestination
        get() = listener.currentDestination

    override val isPickMode: Boolean
        get() = listener.isPickMode

    override fun navigateTo(path: Path) {
        listener.navigateTo(path)
    }

    override fun navigateToRoot(path: Path) {
        listener.navigateToRoot(path)
    }

    override fun navigateToHome() {
        listener.navigateToHome()
    }

    override fun navigateToFavorites() {
        listener.navigateToFavorites()
    }

    override fun navigateToTrash() {
        listener.navigateToTrash()
    }

    override fun launchIntent(intent: Intent) {
        startActivitySafe(intent)
    }

    override fun onRemovableVolumeLongClick(volume: StorageVolume) {
        RemovableVolumePrefsStore.showOptionsSheet(requireContext(), volume)
    }

    override fun onEjectRemovableVolume() {
        RemovableVolumePrefsStore.ejectVolume(requireContext())
    }

    private fun attachDestinationContextMenu(view: View, destination: ExplorerDestination) {
        view.setOnLongClickListener { v -> showDestinationOpenInOtherPanePopup(v, destination) }
        view.setOnGenericMotionListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_BUTTON_PRESS -> {
                    if (event.actionButton == android.view.MotionEvent.BUTTON_SECONDARY ||
                        event.actionButton == android.view.MotionEvent.BUTTON_STYLUS_PRIMARY
                    ) {
                        showDestinationOpenInOtherPanePopup(v, destination)
                    } else {
                        false
                    }
                }
                android.view.MotionEvent.ACTION_BUTTON_RELEASE ->
                    event.actionButton == android.view.MotionEvent.BUTTON_SECONDARY ||
                        event.actionButton == android.view.MotionEvent.BUTTON_STYLUS_PRIMARY
                else -> false
            }
        }
    }

    private fun showDestinationOpenInOtherPanePopup(
        anchor: View,
        destination: ExplorerDestination
    ): Boolean {
        if (listener.isPickMode) return false
        activePopupMenu?.dismiss()
        val popup = androidx.appcompat.widget.PopupMenu(anchor.context, anchor)
        activePopupMenu = popup
        val labelRes = if (listener.isDualPaneEnabled) {
            R.string.dual_pane_open_in_other
        } else {
            R.string.dual_pane_open_in_dual
        }
        popup.menu.add(android.view.Menu.NONE, 1, 0, labelRes)
        popup.setOnMenuItemClickListener {
            listener.openDestinationInOtherPane(destination)
            closeNavigationDrawer()
            true
        }
        popup.setOnDismissListener {
            if (activePopupMenu === popup) activePopupMenu = null
        }
        popup.show()
        return true
    }

    override val isDualPaneEnabled: Boolean
        get() = listener.isDualPaneEnabled

    override fun openPathInOtherPane(path: Path) {
        listener.openPathInOtherPane(path)
    }

    override fun openDestinationInOtherPane(destination: ExplorerDestination) {
        listener.openDestinationInOtherPane(destination)
    }

    override fun onToggleDesktopSection(section: DesktopSidebarSection) {
        val ctx = context ?: return
        val nextCollapsed = !SidebarSectionPrefs.isCollapsed(ctx, section)
        SidebarSectionPrefs.setCollapsed(ctx, section, nextCollapsed)
        adapter.submitDiff(buildDesktopNavigationItems(latestRawItems))
    }

    override fun closeNavigationDrawer() {
        listener.closeNavigationDrawer()
    }

    override fun toggleDesktopSidebar() {
        listener.toggleDesktopSidebar()
    }

    override fun canAcceptDropOnDirectory(files: List<FileItem>, targetPath: Path): Boolean =
        listener.canAcceptDropOnDirectory(files, targetPath)

    override fun canAcceptDropOnTrash(files: List<FileItem>): Boolean =
        listener.canAcceptDropOnTrash(files)

    override fun onDropFilesOnDirectory(payload: DesktopDragPayload, targetPath: Path) {
        listener.onDropFilesOnDirectory(payload, targetPath)
    }

    override fun onDropFilesOnTrash(payload: DesktopDragPayload) {
        listener.onDropFilesOnTrash(payload)
    }

    interface Listener {
        val currentPath: Path
        val currentDestination: ExplorerDestination
        val isPickMode: Boolean get() = false
        val allowPickOnHome: Boolean get() = false
        val isDualPaneEnabled: Boolean get() = false
        fun navigateTo(path: Path)
        fun navigateToRoot(path: Path)
        fun navigateToHome()
        fun navigateToFavorites()
        fun navigateToTrash()
        fun navigateToDefaultRoot()
        fun openPathInOtherPane(path: Path) {}
        fun openDestinationInOtherPane(destination: ExplorerDestination) {}
        fun observeCurrentPath(owner: LifecycleOwner, observer: (Path) -> Unit)
        fun observeCurrentDestination(owner: LifecycleOwner, observer: (ExplorerDestination) -> Unit)
        fun closeNavigationDrawer()
        fun toggleDesktopSidebar() {}
        fun canAcceptDropOnDirectory(files: List<FileItem>, targetPath: Path): Boolean = false
        fun canAcceptDropOnTrash(files: List<FileItem>): Boolean = false
        fun onDropFilesOnDirectory(payload: DesktopDragPayload, targetPath: Path) {}
        fun onDropFilesOnTrash(payload: DesktopDragPayload) {}
    }

    companion object {
        private const val STORAGE_STATS_TTL_MS = 15_000L
        private const val STORAGE_STAT_TIMEOUT_MS = 1_500L
    }
}
