/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.navigation

import android.content.Context

/**
 * Lightweight SharedPreferences persistence for collapsed/expanded state of the RustyFiles-style
 * collapsible sidebar sections on w720dp+ screens. All sections default to expanded (false).
 */
object SidebarSectionPrefs {
    private const val PREFS_NAME = "desktop_sidebar_sections"

    private fun keyFor(section: DesktopSidebarSection): String = when (section) {
        DesktopSidebarSection.FOLDERS -> "collapsed_folders"
        DesktopSidebarSection.STORAGES -> "collapsed_storages"
        DesktopSidebarSection.NETWORK -> "collapsed_network"
        DesktopSidebarSection.TOP -> "collapsed_top"
    }

    fun isCollapsed(context: Context, section: DesktopSidebarSection): Boolean {
        if (section == DesktopSidebarSection.TOP) return false
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(keyFor(section), false)
    }

    fun setCollapsed(context: Context, section: DesktopSidebarSection, collapsed: Boolean) {
        if (section == DesktopSidebarSection.TOP) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(keyFor(section), collapsed)
            .apply()
    }
}
