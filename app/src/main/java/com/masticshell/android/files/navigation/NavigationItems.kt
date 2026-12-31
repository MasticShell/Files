/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.navigation

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.storage.StorageVolume
import androidx.annotation.DrawableRes
import androidx.annotation.Size
import androidx.annotation.StringRes
import java8.nio.file.Path
import java8.nio.file.Paths
import com.masticshell.android.files.R
import com.masticshell.android.files.about.AboutActivity
import com.masticshell.android.files.app.application
import com.masticshell.android.files.compat.getDescriptionCompat
import com.masticshell.android.files.compat.isPrimaryCompat
import com.masticshell.android.files.compat.pathCompat
import com.masticshell.android.files.file.JavaFile
import com.masticshell.android.files.file.asFileSize
import com.masticshell.android.files.file.storageVolume
import com.masticshell.android.files.filelist.ExplorerDestination
import com.masticshell.android.files.ftpserver.FtpServerActivity
import com.masticshell.android.files.settings.Settings
import com.masticshell.android.files.settings.SettingsActivity
import com.masticshell.android.files.settings.StandardDirectoryListActivity
import com.masticshell.android.files.storage.AddStorageDialogActivity
import com.masticshell.android.files.storage.DocumentTree
import com.masticshell.android.files.storage.FileSystemRoot
import com.masticshell.android.files.storage.FtpServer
import com.masticshell.android.files.storage.RemovableVolumePrefsStore
import com.masticshell.android.files.storage.SftpServer
import com.masticshell.android.files.storage.SmbServer
import com.masticshell.android.files.storage.Storage
import com.masticshell.android.files.storage.StorageVolumeListLiveData
import com.masticshell.android.files.storage.WebDavServer
import com.masticshell.android.files.util.createIntent
import com.masticshell.android.files.util.isMounted
import com.masticshell.android.files.util.putArgs
import com.masticshell.android.files.util.supportsExternalStorageManager
import com.masticshell.android.files.util.valueCompat

val navigationItems: List<NavigationItem?>
    get() =
        mutableListOf<NavigationItem?>().apply {
            add(FavoritesDestinationItem())
            add(TrashDestinationItem())
            add(null)
            addAll(storageItems)
            if (Environment::class.supportsExternalStorageManager()) {
                // Starting with R, we can get read/write access to non-primary storage volumes with
                // MANAGE_EXTERNAL_STORAGE. However before R, we only have read-only access to them
                // and need to use the Storage Access Framework instead, so hide them in this case
                // to avoid confusion.
                addAll(storageVolumeItems)
            }
            add(AddStorageItem())
            val standardDirectoryItems = standardDirectoryItems
            if (standardDirectoryItems.isNotEmpty()) {
                add(null)
                addAll(standardDirectoryItems)
            }
            val bookmarkDirectoryItems = bookmarkDirectoryItems
            if (bookmarkDirectoryItems.isNotEmpty()) {
                add(null)
                addAll(bookmarkDirectoryItems)
            }
        }

private val storageItems: List<NavigationItem>
    @Size(min = 0)
    get() =
        Settings.STORAGES.valueCompat.filter { it.isVisible }.map {
            if (it.path != null) PathStorageItem(it) else IntentStorageItem(it)
        }

internal class HomeDestinationItem : NavigationItem() {
    override val id: Long = -1001L

    override val openInOtherPaneDestination: ExplorerDestination = ExplorerDestination.HOME

    @DrawableRes
    override val iconRes: Int = R.drawable.ic_home_24dp

    override fun getTitle(context: Context): String = context.getString(R.string.home_title)

    override fun isChecked(listener: Listener): Boolean =
        listener.currentDestination == ExplorerDestination.HOME ||
            listener.currentDestination == ExplorerDestination.RECENTS

    override fun onClick(listener: Listener) {
        listener.navigateToHome()
        listener.closeNavigationDrawer()
    }
}

internal class SectionHeaderItem(
    val section: DesktopSidebarSection,
    val isCollapsed: Boolean
) : NavigationItem() {
    override val id: Long = when (section) {
        DesktopSidebarSection.FOLDERS -> -2001L
        DesktopSidebarSection.STORAGES -> -2002L
        DesktopSidebarSection.NETWORK -> -2003L
        DesktopSidebarSection.TOP -> -2004L
    }

    override val iconRes: Int? = null

    override fun getTitle(context: Context): String = when (section) {
        DesktopSidebarSection.FOLDERS -> context.getString(R.string.desktop_sidebar_section_folders)
        DesktopSidebarSection.STORAGES -> context.getString(R.string.desktop_sidebar_section_storages)
        DesktopSidebarSection.NETWORK -> context.getString(R.string.desktop_sidebar_section_network)
        DesktopSidebarSection.TOP -> ""
    }

    override fun onClick(listener: Listener) {
        listener.onToggleDesktopSection(section)
    }
}

private class FavoritesDestinationItem : NavigationItem() {
    override val id: Long = -1002L

    override val desktopSection: DesktopSidebarSection = DesktopSidebarSection.TOP

    override val openInOtherPaneDestination: ExplorerDestination = ExplorerDestination.FAVORITES

    @DrawableRes
    override val iconRes: Int = R.drawable.ic_star_white_24dp

    override fun getTitle(context: Context): String = context.getString(R.string.favorites_title)

    override fun isChecked(listener: Listener): Boolean =
        listener.currentDestination == ExplorerDestination.FAVORITES

    override fun onClick(listener: Listener) {
        listener.navigateToFavorites()
        listener.closeNavigationDrawer()
    }
}

private class TrashDestinationItem : NavigationItem() {
    override val id: Long = -1003L

    override val openInOtherPaneDestination: ExplorerDestination = ExplorerDestination.TRASH

    @DrawableRes
    override val iconRes: Int = R.drawable.ic_trash_white_24dp

    override fun getTitle(context: Context): String = context.getString(R.string.trash_title)

    override val isTrashDropTarget: Boolean = true

    override fun isChecked(listener: Listener): Boolean =
        listener.currentDestination == ExplorerDestination.TRASH

    override fun onClick(listener: Listener) {
        listener.navigateToTrash()
        listener.closeNavigationDrawer()
    }
}

private abstract class PathItem(val path: Path) : NavigationItem() {
    override val dropTargetPath: Path
        get() = path
    override fun isChecked(listener: Listener): Boolean =
        listener.currentDestination == ExplorerDestination.DIRECTORY &&
            listener.currentPath == path

    override fun onClick(listener: Listener) {
        if (this is NavigationRoot) {
            listener.navigateToRoot(path)
        } else {
            listener.navigateTo(path)
        }
        listener.closeNavigationDrawer()
    }
}

private class PathStorageItem(
    private val storage: Storage
) : PathItem(storage.path!!), NavigationRoot {
    init {
        require(storage.isVisible)
    }

    override val id: Long
        get() = storage.id

    override val iconRes: Int
        @DrawableRes
        get() = storage.iconRes

    override val desktopSection: DesktopSidebarSection
        get() = if (storage is SmbServer || storage is SftpServer ||
            storage is FtpServer || storage is WebDavServer
        ) {
            DesktopSidebarSection.NETWORK
        } else {
            DesktopSidebarSection.STORAGES
        }

    override val storageLinuxPath: String?
        get() = storage.linuxPath

    override val showStorageGauge: Boolean
        get() = storage.linuxPath != null && storage !is FileSystemRoot

    override val isDesktopStorageCard: Boolean
        get() = desktopSection == DesktopSidebarSection.STORAGES

    override val isRemovableVolume: Boolean
        @SuppressLint("NewApi")
        get() = storage is DocumentTree &&
            !Environment::class.supportsExternalStorageManager() &&
            storage.uri.storageVolume?.let { !it.isPrimaryCompat } == true

    override fun getTitle(context: Context): String = storage.getName(context)

    override fun getSubtitle(context: Context): String? =
        storage.linuxPath?.let { getStorageSubtitle(it, context) }

    override val hasEditAction: Boolean = true

    override fun onLongClick(listener: Listener): Boolean {
        listener.launchIntent(storage.createEditIntent())
        return true
    }

    override fun getName(context: Context): String = getTitle(context)
}

private class IntentStorageItem(
    private val storage: Storage
) : NavigationItem() {
    init {
        require(storage.isVisible)
    }

    override val id: Long
        get() = storage.id

    override val desktopSection: DesktopSidebarSection = DesktopSidebarSection.STORAGES

    override val iconRes: Int
        @DrawableRes
        get() = storage.iconRes

    override fun getTitle(context: Context): String = storage.getName(context)

    override fun onClick(listener: Listener) {
        listener.launchIntent(storage.createIntent()!!)
        listener.closeNavigationDrawer()
    }

    override val hasEditAction: Boolean = true

    override fun onLongClick(listener: Listener): Boolean {
        listener.launchIntent(storage.createEditIntent())
        return true
    }
}

private val storageVolumeItems: List<NavigationItem>
    @Size(min = 0)
    get() =
        StorageVolumeListLiveData.valueCompat.filter { !it.isPrimaryCompat && it.isMounted }
            .map { StorageVolumeItem(it) }

private class StorageVolumeItem(
    private val storageVolume: StorageVolume
) : PathItem(Paths.get(storageVolume.pathCompat)), NavigationRoot {
    private val customName: String? =
        RemovableVolumePrefsStore.get(application, storageVolume).customName

    override val id: Long
        get() = storageVolume.hashCode().toLong()

    override val desktopSection: DesktopSidebarSection = DesktopSidebarSection.STORAGES

    override val storageLinuxPath: String
        get() = storageVolume.pathCompat

    override val isRemovableVolume: Boolean = true

    override val showStorageGauge: Boolean = true

    override val isDesktopStorageCard: Boolean = true

    @DrawableRes
    override val iconRes: Int =
        RemovableVolumePrefsStore.resolveIconRes(application, storageVolume)

    override fun getTitle(context: Context): String =
        customName ?: storageVolume.getDescriptionCompat(context)

    override fun getSubtitle(context: Context): String? =
        getStorageSubtitle(storageVolume.pathCompat, context)

    override val hasEditAction: Boolean = true

    override fun onLongClick(listener: Listener): Boolean {
        listener.onRemovableVolumeLongClick(storageVolume)
        return true
    }

    override fun getName(context: Context): String = getTitle(context)
}

private fun getStorageSubtitle(linuxPath: String, context: Context): String? {
    var totalSpace = JavaFile.getTotalSpace(linuxPath)
    val freeSpace: Long
    when {
        totalSpace != 0L -> freeSpace = JavaFile.getFreeSpace(linuxPath)
        linuxPath == FileSystemRoot.LINUX_PATH -> {
            // Root directory may not be an actual partition on legacy Android versions (can be
            // a ramdisk instead). On modern Android the system partition will be mounted as
            // root instead so let's try with the system partition again.
            // @see https://source.android.com/devices/bootloader/system-as-root
            val systemPath = Environment.getRootDirectory().path
            totalSpace = JavaFile.getTotalSpace(systemPath)
            freeSpace = JavaFile.getFreeSpace(systemPath)
        }
        else -> freeSpace = 0
    }
    if (totalSpace == 0L) {
        return null
    }
    val freeSpaceString = freeSpace.asFileSize().formatHumanReadable(context)
    val totalSpaceString = totalSpace.asFileSize().formatHumanReadable(context)
    return context.getString(
        R.string.navigation_storage_subtitle_format, freeSpaceString, totalSpaceString
    )
}

private class AddStorageItem : NavigationItem() {
    override val id: Long = R.string.navigation_add_storage.toLong()

    override val desktopSection: DesktopSidebarSection = DesktopSidebarSection.STORAGES

    @DrawableRes
    override val iconRes: Int = R.drawable.add_icon_white_24dp

    override fun getTitle(context: Context): String =
        context.getString(R.string.navigation_add_storage)

    override fun onClick(listener: Listener) {
        listener.launchIntent(AddStorageDialogActivity::class.createIntent())
    }
}

private val standardDirectoryItems: List<NavigationItem>
    @Size(min = 0)
    get() =
        StandardDirectoriesLiveData.valueCompat
            .filter { it.isEnabled }
            .map { StandardDirectoryItem(it) }

private class StandardDirectoryItem(
    private val standardDirectory: StandardDirectory
) : PathItem(Paths.get(getExternalStorageDirectory(standardDirectory.relativePath))) {
    init {
        require(standardDirectory.isEnabled)
    }

    override val id: Long
        get() = standardDirectory.id

    override val desktopSection: DesktopSidebarSection = DesktopSidebarSection.FOLDERS

    override val iconRes: Int
        @DrawableRes
        get() = standardDirectory.iconRes

    override fun getTitle(context: Context): String = standardDirectory.getTitle(context)

    override val hasEditAction: Boolean = true

    override fun onLongClick(listener: Listener): Boolean {
        listener.launchIntent(StandardDirectoryListActivity::class.createIntent())
        return true
    }
}

val standardDirectories: List<StandardDirectory>
    get() {
        val settingsMap = Settings.STANDARD_DIRECTORY_SETTINGS.valueCompat.associateBy { it.id }
        val configured = defaultStandardDirectories.map {
            val settings = settingsMap[it.key]
            if (settings != null) it.withSettings(settings) else it
        }
        val orderRaw = Settings.STANDARD_DIRECTORY_ORDER.value.orEmpty()
        if (orderRaw.isBlank()) return configured
        val orderMap = orderRaw.split('|')
            .filter { it.isNotEmpty() }
            .withIndex()
            .associate { it.value to it.index }
        return configured.sortedBy { orderMap[it.key] ?: Int.MAX_VALUE }
    }

private const val relativePathSeparator = ":"

private val defaultStandardDirectories: List<StandardDirectory>
    // HACK: Show QQ, TIM and WeChat standard directories based on whether the directory exists.
    get() =
        DEFAULT_STANDARD_DIRECTORIES.mapNotNull {
            when (it.iconRes) {
                R.drawable.qq_icon_white_24dp, R.drawable.tim_icon_white_24dp,
                R.drawable.wechat_icon_white_24dp -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        // Direct access to Android/data is blocked since Android 11.
                        null
                    } else {
                        for (relativePath in it.relativePath.split(relativePathSeparator)) {
                            val path = getExternalStorageDirectory(relativePath)
                            if (JavaFile.isDirectory(path)) {
                                return@mapNotNull it.copy(relativePath = relativePath)
                            }
                        }
                        null
                    }
                }
                else -> it
            }
        }

// @see android.os.Environment#STANDARD_DIRECTORIES
private val DEFAULT_STANDARD_DIRECTORIES = listOf(
    StandardDirectory(
        R.drawable.alarm_icon_white_24dp, R.string.navigation_standard_directory_alarms,
        Environment.DIRECTORY_ALARMS, false
    ),
    StandardDirectory(
        R.drawable.camera_icon_white_24dp, R.string.navigation_standard_directory_dcim,
        Environment.DIRECTORY_DCIM, true
    ),
    StandardDirectory(
        R.drawable.document_icon_white_24dp, R.string.navigation_standard_directory_documents,
        Environment.DIRECTORY_DOCUMENTS, true
    ),
    StandardDirectory(
        R.drawable.download_icon_white_24dp, R.string.navigation_standard_directory_downloads,
        Environment.DIRECTORY_DOWNLOADS, true
    ),
    StandardDirectory(
        R.drawable.video_icon_white_24dp, R.string.navigation_standard_directory_movies,
        Environment.DIRECTORY_MOVIES, true
    ),
    StandardDirectory(
        R.drawable.audio_icon_white_24dp, R.string.navigation_standard_directory_music,
        Environment.DIRECTORY_MUSIC, true
    ),
    StandardDirectory(
        R.drawable.notification_icon_white_24dp,
        R.string.navigation_standard_directory_notifications, Environment.DIRECTORY_NOTIFICATIONS,
        false
    ),
    StandardDirectory(
        R.drawable.image_icon_white_24dp, R.string.navigation_standard_directory_pictures,
        Environment.DIRECTORY_PICTURES, true
    ),
    StandardDirectory(
        R.drawable.podcast_icon_white_24dp, R.string.navigation_standard_directory_podcasts,
        Environment.DIRECTORY_PODCASTS, false
    ),
    StandardDirectory(
        R.drawable.ringtone_icon_white_24dp, R.string.navigation_standard_directory_ringtones,
        Environment.DIRECTORY_RINGTONES, false
    ),
    StandardDirectory(
        R.drawable.qq_icon_white_24dp, R.string.navigation_standard_directory_qq,
        listOf("Android/data/com.tencent.mobileqq/Tencent/QQfile_recv", "Tencent/QQfile_recv")
            .joinToString(relativePathSeparator), true
    ),
    StandardDirectory(
        R.drawable.tim_icon_white_24dp, R.string.navigation_standard_directory_tim,
        listOf("Android/data/com.tencent.tim/Tencent/TIMfile_recv", "Tencent/TIMfile_recv")
            .joinToString(relativePathSeparator), true
    ),
    StandardDirectory(
        R.drawable.wechat_icon_white_24dp, R.string.navigation_standard_directory_wechat,
        listOf("Android/data/com.tencent.mm/MicroMsg/Download", "Tencent/MicroMsg/Download")
            .joinToString(relativePathSeparator), true
    )
)

internal fun getExternalStorageDirectory(relativePath: String): String =
    @Suppress("DEPRECATION")
    Environment.getExternalStoragePublicDirectory(relativePath).path

private val bookmarkDirectoryItems: List<NavigationItem>
    @Size(min = 0)
    get() = Settings.BOOKMARK_DIRECTORIES.valueCompat.map { BookmarkDirectoryItem(it) }

private class BookmarkDirectoryItem(
    private val bookmarkDirectory: BookmarkDirectory
) : PathItem(bookmarkDirectory.path) {
    // We cannot simply use super.getId() because different bookmark directories may have
    // the same path.
    override val id: Long
        get() = bookmarkDirectory.id

    override val desktopSection: DesktopSidebarSection = DesktopSidebarSection.FOLDERS

    @DrawableRes
    override val iconRes: Int = R.drawable.ic_menu_bookmark_24dp

    override fun getTitle(context: Context): String = bookmarkDirectory.name

    override val hasEditAction: Boolean = true

    override fun onLongClick(listener: Listener): Boolean {
        listener.launchIntent(
            EditBookmarkDirectoryDialogActivity::class.createIntent()
                .putArgs(EditBookmarkDirectoryDialogFragment.Args(bookmarkDirectory))
        )
        return true
    }
}

private val menuItems: List<NavigationItem>
    @Size(3)
    get() = listOf(
        IntentMenuItem(
            R.drawable.shared_directory_icon_white_24dp, R.string.navigation_ftp_server,
            FtpServerActivity::class.createIntent()
        ),
        IntentMenuItem(
            R.drawable.settings_icon_white_24dp, R.string.navigation_settings,
            SettingsActivity::class.createIntent()
        ),
        IntentMenuItem(
            R.drawable.about_icon_white_24dp, R.string.navigation_about,
            AboutActivity::class.createIntent()
        )
    )

private abstract class MenuItem(
    @DrawableRes override val iconRes: Int,
    @StringRes val titleRes: Int
) : NavigationItem() {
    override fun getTitle(context: Context): String = context.getString(titleRes)
}

private class IntentMenuItem(
    @DrawableRes iconRes: Int,
    @StringRes titleRes: Int,
    private val intent: Intent
) : MenuItem(iconRes, titleRes) {
    override val id: Long
        get() = intent.component.hashCode().toLong()

    override fun onClick(listener: Listener) {
        listener.launchIntent(intent)
        listener.closeNavigationDrawer()
    }
}
