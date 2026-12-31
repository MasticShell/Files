/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.navigation

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.storage.StorageVolume
import androidx.annotation.DrawableRes
import java8.nio.file.Path
import com.masticshell.android.files.compat.getDrawableCompat
import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.filelist.DesktopDragPayload
import com.masticshell.android.files.filelist.ExplorerDestination

enum class DesktopSidebarSection {
    TOP,
    FOLDERS,
    STORAGES,
    NETWORK
}

data class StorageSpaceStats(
    val freeBytes: Long,
    val totalBytes: Long
)

abstract class NavigationItem {
    abstract val id: Long

    fun getIcon(context: Context): Drawable = context.getDrawableCompat(iconRes!!)

    @get:DrawableRes
    protected abstract val iconRes: Int?

    internal val iconResValue: Int?
        get() = iconRes

    abstract fun getTitle(context: Context): String

    open fun getSubtitle(context: Context): String? = null

    open fun isChecked(listener: Listener): Boolean = false

    abstract fun onClick(listener: Listener)

    open fun onLongClick(listener: Listener): Boolean = false

    open val dropTargetPath: Path? get() = null

    open val openInOtherPaneDestination: ExplorerDestination? get() = null

    open val hasEditAction: Boolean get() = false

    open val isTrashDropTarget: Boolean get() = false

    open val desktopSection: DesktopSidebarSection? get() = null

    open val storageLinuxPath: String? get() = null

    open val isRemovableVolume: Boolean get() = false

    open val showStorageGauge: Boolean get() = false

    open val isDesktopStorageCard: Boolean get() = false

    interface Listener {
        val currentPath: Path
        val currentDestination: ExplorerDestination
        val isPickMode: Boolean get() = false
        val isDualPaneEnabled: Boolean get() = false
        fun navigateTo(path: Path)
        fun navigateToRoot(path: Path)
        fun navigateToHome()
        fun navigateToFavorites()
        fun navigateToTrash()
        fun openPathInOtherPane(path: Path) {}
        fun openDestinationInOtherPane(destination: ExplorerDestination) {}
        fun launchIntent(intent: Intent)
        fun onRemovableVolumeLongClick(volume: StorageVolume) {}
        fun onEjectRemovableVolume() {}
        fun onToggleDesktopSection(section: DesktopSidebarSection) {}
        fun closeNavigationDrawer()
        fun toggleDesktopSidebar() {}
        fun canAcceptDropOnDirectory(files: List<FileItem>, targetPath: Path): Boolean = false
        fun canAcceptDropOnTrash(files: List<FileItem>): Boolean = false
        fun onDropFilesOnDirectory(payload: DesktopDragPayload, targetPath: Path) {}
        fun onDropFilesOnTrash(payload: DesktopDragPayload) {}
    }
}
