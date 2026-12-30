/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.os.Parcelable
import java8.nio.file.Path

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
    var entryTrailIndex: Int = -1,
    var returnDestination: ExplorerDestination? = null,
    var returnToCallerOnBack: Boolean = false,
    val history: TabNavigationHistory<Path> = TabNavigationHistory(),
    val historyScrollStates: MutableMap<Long, Parcelable> = mutableMapOf()
)
