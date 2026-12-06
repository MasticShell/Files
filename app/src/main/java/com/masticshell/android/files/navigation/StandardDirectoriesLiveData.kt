/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.navigation

import androidx.lifecycle.MediatorLiveData
import com.masticshell.android.files.settings.Settings

object StandardDirectoriesLiveData : MediatorLiveData<List<StandardDirectory>>() {
    init {
        // Initialize value before we have any active observer.
        loadValue()
        addSource(Settings.STANDARD_DIRECTORY_SETTINGS) { loadValue() }
        addSource(Settings.STANDARD_DIRECTORY_ORDER) { loadValue() }
    }

    private fun loadValue() {
        value = standardDirectories
    }
}
