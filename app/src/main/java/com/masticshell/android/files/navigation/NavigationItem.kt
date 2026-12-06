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
import com.masticshell.android.files.filelist.ExplorerDestination

abstract class NavigationItem {
    abstract val id: Long

    fun getIcon(context: Context): Drawable = context.getDrawableCompat(iconRes!!)

    @get:DrawableRes
    protected abstract val iconRes: Int?

    abstract fun getTitle(context: Context): String

    open fun getSubtitle(context: Context): String? = null

    open fun isChecked(listener: Listener): Boolean = false

    abstract fun onClick(listener: Listener)

    open fun onLongClick(listener: Listener): Boolean = false

    interface Listener {
        val currentPath: Path
        val currentDestination: ExplorerDestination
        fun navigateTo(path: Path)
        fun navigateToRoot(path: Path)
        fun navigateToHome()
        fun navigateToFavorites()
        fun navigateToTrash()
        fun launchIntent(intent: Intent)
        fun onRemovableVolumeLongClick(volume: StorageVolume) {}
        fun closeNavigationDrawer()
    }
}
