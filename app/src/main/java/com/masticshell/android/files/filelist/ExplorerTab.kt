/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.os.Parcelable

enum class ExplorerDestination {
    HOME,
    RECENTS,
    FAVORITES,
    TRASH,
    DIRECTORY
}

data class ExplorerTab(
    val id: Long,
    var destination: ExplorerDestination,
    var trailData: TrailData,
    var title: String = "",
    var scrollState: Parcelable? = null,
    var canReturnHomeOnBack: Boolean = false,
    /**
     * Trail index at which the user entered DIRECTORY from Home (e.g. Download or a bookmark).
     * Pressing Back returns directly to Home when reaching this index instead of climbing into
     * Internal storage, /storage/emulated, /storage, or /.
     */
    var entryTrailIndex: Int = -1,
    /**
     * Previous in-app virtual destination to return to when pressing Back at [entryTrailIndex]
     * (e.g. RECENTS or FAVORITES after tapping "Open containing folder").
     */
    var returnDestination: ExplorerDestination? = null,
    /**
     * When true (e.g. opened from Storage Analyzer to inspect a file's parent folder), pressing
     * Back at [entryTrailIndex] finishes the Activity to return straight to the caller screen
     * instead of climbing into Internal storage or jumping to Home.
     */
    var returnToCallerOnBack: Boolean = false
)
