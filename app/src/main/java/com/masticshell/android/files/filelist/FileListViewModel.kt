/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.os.Parcelable
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.map
import java8.nio.file.Path
import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.filelist.FileSortOptions.By
import com.masticshell.android.files.filelist.FileSortOptions.Order
import com.masticshell.android.files.provider.archive.archiveRefresh
import com.masticshell.android.files.provider.archive.isArchivePath
import com.masticshell.android.files.util.CloseableLiveData
import com.masticshell.android.files.util.Loading
import com.masticshell.android.files.util.Stateful
import com.masticshell.android.files.util.valueCompat
import java.io.Closeable

// TODO: Use SavedStateHandle to save state.
class FileListViewModel : ViewModel() {
    private val trailLiveData = TrailLiveData()
    val hasTrail: Boolean
        get() = trailLiveData.value != null
    val currentTrailData: TrailData?
        get() = trailLiveData.currentTrailData
    val pendingState: Parcelable?
        get() = trailLiveData.valueCompat.pendingState

    private val _destinationLiveData = MutableLiveData(ExplorerDestination.DIRECTORY)
    val destinationLiveData: LiveData<ExplorerDestination> = _destinationLiveData
    val destination: ExplorerDestination
        get() = _destinationLiveData.valueCompat

    fun setDestination(
        destination: ExplorerDestination,
        canReturnHomeOnBack: Boolean? = null,
        entryTrailIndex: Int? = null,
        returnDestination: ExplorerDestination? = null,
        clearReturnDestination: Boolean = false,
        returnToCallerOnBack: Boolean? = null
    ) {
        if (_destinationLiveData.value != destination) {
            _destinationLiveData.value = destination
        }
        val active = activeTabOrNull()
        if (active != null) {
            active.destination = destination
            if (canReturnHomeOnBack != null) {
                active.canReturnHomeOnBack = canReturnHomeOnBack
            }
            if (entryTrailIndex != null) {
                active.entryTrailIndex = entryTrailIndex
            }
            when {
                destination == ExplorerDestination.HOME || clearReturnDestination ->
                    active.returnDestination = null
                returnDestination != null -> active.returnDestination = returnDestination
            }
            if (returnToCallerOnBack != null) {
                active.returnToCallerOnBack = returnToCallerOnBack
            }
            publishTabs()
        }
    }

    private var nextTabId = 1L
    private val tabs = mutableListOf<ExplorerTab>()
    private val _tabsLiveData = MutableLiveData<List<ExplorerTab>>(emptyList())
    val tabsLiveData: LiveData<List<ExplorerTab>> = _tabsLiveData
    private val _activeTabIndexLiveData = MutableLiveData(0)
    val activeTabIndexLiveData: LiveData<Int> = _activeTabIndexLiveData

    var isSwitchingTab: Boolean = false
        private set

    val activeTabIndex: Int
        get() = _activeTabIndexLiveData.valueCompat

    val activeTabCanReturnHome: Boolean
        get() = activeTabOrNull()?.canReturnHomeOnBack == true

    val activeTabEntryTrailIndex: Int
        get() = activeTabOrNull()?.entryTrailIndex ?: -1

    val activeTabReturnDestination: ExplorerDestination?
        get() = activeTabOrNull()?.returnDestination

    val activeTabReturnToCaller: Boolean
        get() = activeTabOrNull()?.returnToCallerOnBack == true

    fun setActiveTabCanReturnHome(canReturn: Boolean) {
        activeTabOrNull()?.canReturnHomeOnBack = canReturn
    }

    fun setActiveTabEntryTrailIndex(index: Int) {
        activeTabOrNull()?.entryTrailIndex = index
    }

    /**
     * True when Back should climb one directory up (never walking above the visible breadcrumb
     * root into /storage/emulated, /storage, or /, and respecting Home folder entry points).
     */
    val canNavigateUpWithinTab: Boolean
        get() {
            if (!canNavigateUpBreadcrumb) return false
            val trail = trailLiveData.currentTrailData ?: return false
            val entryIdx = activeTabEntryTrailIndex
            if (entryIdx >= 0 && trail.currentIndex <= entryIdx) {
                return false
            }
            return true
        }

    fun navigateUpSafely(respectEntryPoint: Boolean = true): Boolean {
        if (!canNavigateUpBreadcrumb) return false
        val trail = trailLiveData.currentTrailData ?: return false
        if (respectEntryPoint) {
            val entryIdx = activeTabEntryTrailIndex
            if (entryIdx >= 0 && trail.currentIndex <= entryIdx) {
                return false
            }
        }
        return trailLiveData.navigateUp().also { moved ->
            if (moved) {
                activeTabOrNull()?.let { tab ->
                    trailLiveData.currentTrailData?.let { newTrail ->
                        tab.trailData = newTrail
                        if (tab.entryTrailIndex >= 0 && newTrail.currentIndex < tab.entryTrailIndex) {
                            tab.entryTrailIndex = newTrail.currentIndex
                        }
                    }
                    publishTabs()
                }
            }
        }
    }

    fun ensureInitialTab(
        initialDestination: ExplorerDestination,
        initialPath: Path,
        title: String,
        canReturnHome: Boolean,
        entryTrailIndex: Int = -1,
        returnToCallerOnBack: Boolean = false
    ) {
        if (tabs.isNotEmpty()) return
        val trail = trailLiveData.currentTrailData ?: TrailData.of(initialPath).also {
            trailLiveData.setTrailData(it)
        }
        tabs += ExplorerTab(
            id = nextTabId++,
            destination = initialDestination,
            trailData = trail,
            title = title,
            canReturnHomeOnBack = canReturnHome,
            entryTrailIndex = entryTrailIndex,
            returnToCallerOnBack = returnToCallerOnBack
        )
        _activeTabIndexLiveData.value = 0
        _destinationLiveData.value = initialDestination
        publishTabs()
    }

    fun openNewTab(
        destination: ExplorerDestination,
        path: Path,
        title: String,
        currentScrollState: Parcelable?,
        canReturnHome: Boolean = destination != ExplorerDestination.HOME
    ): Boolean {
        if (tabs.size >= MAX_TABS) return false
        snapshotActiveTab(currentScrollState)
        val trail = TrailData.of(path)
        val newTab = ExplorerTab(
            id = nextTabId++,
            destination = destination,
            trailData = trail,
            title = title,
            canReturnHomeOnBack = canReturnHome
        )
        tabs += newTab
        activateTab(tabs.lastIndex, newTab)
        return true
    }

    fun switchTab(index: Int, currentScrollState: Parcelable?): Parcelable? {
        if (index !in tabs.indices || index == activeTabIndex) return null
        snapshotActiveTab(currentScrollState)
        val target = tabs[index]
        activateTab(index, target)
        return target.scrollState
    }

    fun closeTab(index: Int): Parcelable? {
        if (tabs.size <= 1 || index !in tabs.indices) return null
        val wasActive = index == activeTabIndex
        tabs.removeAt(index)
        val newActive = when {
            index < activeTabIndex -> activeTabIndex - 1
            activeTabIndex >= tabs.size -> tabs.lastIndex
            else -> activeTabIndex
        }
        if (wasActive) {
            val target = tabs[newActive]
            activateTab(newActive, target)
            return target.scrollState
        }
        _activeTabIndexLiveData.value = newActive
        publishTabs()
        return null
    }

    private fun activateTab(index: Int, target: ExplorerTab) {
        val targetDestination = target.destination
        val targetTrail = target.trailData
        isSwitchingTab = true
        try {
            _activeTabIndexLiveData.value = index
            if (targetDestination == ExplorerDestination.DIRECTORY) {
                trailLiveData.setTrailData(targetTrail)
                if (_destinationLiveData.value != targetDestination) {
                    _destinationLiveData.value = targetDestination
                }
            } else {
                if (_destinationLiveData.value != targetDestination) {
                    _destinationLiveData.value = targetDestination
                }
                trailLiveData.setTrailData(targetTrail)
            }
        } finally {
            isSwitchingTab = false
        }
        publishTabs()
    }

    fun syncActiveTab(title: String) {
        if (isSwitchingTab) return
        val active = activeTabOrNull() ?: return
        val currentTrail = trailLiveData.currentTrailData
        var changed = false
        if (currentTrail != null && active.trailData !== currentTrail) {
            active.trailData = currentTrail
            changed = true
        }
        if (active.destination != destination) {
            active.destination = destination
            changed = true
        }
        if (active.title != title) {
            active.title = title
            changed = true
        }
        if (changed) {
            publishTabs()
        }
    }

    private fun snapshotActiveTab(scrollState: Parcelable?) {
        val active = activeTabOrNull() ?: return
        trailLiveData.currentTrailData?.let { active.trailData = it }
        active.destination = destination
        active.scrollState = scrollState
    }

    private fun activeTabOrNull(): ExplorerTab? = tabs.getOrNull(activeTabIndex)

    private fun publishTabs() {
        _tabsLiveData.value = tabs.toList()
    }

    var cachedRecents: List<FileItem> = emptyList()
    var cachedFavorites: List<FileItem> = emptyList()
    var lastDirectoryPath: Path? = null
    var lastDirectoryFiles: List<FileItem>? = null

    fun navigateTo(lastState: Parcelable, path: Path) {
        trailLiveData.navigateTo(lastState, path)
        if (_destinationLiveData.value != ExplorerDestination.DIRECTORY) {
            _destinationLiveData.value = ExplorerDestination.DIRECTORY
        }
        activeTabOrNull()?.let { tab ->
            trailLiveData.currentTrailData?.let { newTrail ->
                tab.trailData = newTrail
                // If user manually tapped an ancestor in breadcrumb above entryTrailIndex,
                // adjust entryTrailIndex down so Back behaves naturally from there.
                if (tab.entryTrailIndex >= 0 && newTrail.currentIndex < tab.entryTrailIndex) {
                    tab.entryTrailIndex = newTrail.currentIndex
                }
            }
            tab.destination = ExplorerDestination.DIRECTORY
            publishTabs()
        }
    }

    fun resetTo(path: Path) {
        trailLiveData.resetTo(path)
        activeTabOrNull()?.let { tab ->
            trailLiveData.currentTrailData?.let { tab.trailData = it }
            publishTabs()
        }
    }

    fun navigateUp(): Boolean = trailLiveData.navigateUp()

    val currentPathLiveData = trailLiveData.map { it.currentPath }
    val currentPath: Path
        get() = currentPathLiveData.valueCompat

    private val _searchStateLiveData = MutableLiveData(SearchState(false, ""))
    val searchStateLiveData: LiveData<SearchState> = _searchStateLiveData
    val searchState: SearchState
        get() = _searchStateLiveData.valueCompat

    fun search(query: String) {
        val searchState = _searchStateLiveData.valueCompat
        if (searchState.isSearching && searchState.query == query) {
            return
        }
        _searchStateLiveData.value = SearchState(true, query)
    }

    fun stopSearching() {
        val searchState = _searchStateLiveData.valueCompat
        if (!searchState.isSearching) {
            return
        }
        _searchStateLiveData.value = SearchState(false, "")
    }

    private val _fileListLiveData =
        FileListSwitchMapLiveData(currentPathLiveData, _searchStateLiveData, _destinationLiveData)
    val fileListLiveData: LiveData<Stateful<List<FileItem>>>
        get() = _fileListLiveData
    val fileListStateful: Stateful<List<FileItem>>
        get() = _fileListLiveData.value ?: Loading(emptyList())

    fun reload() {
        val path = currentPath
        if (path.isArchivePath) {
            path.archiveRefresh()
        }
        _fileListLiveData.reload()
    }

    val searchViewExpandedLiveData = MutableLiveData(false)
    var isSearchViewExpanded: Boolean
        get() = searchViewExpandedLiveData.valueCompat
        set(value) {
            if (searchViewExpandedLiveData.valueCompat == value) {
                return
            }
            searchViewExpandedLiveData.value = value
        }

    private val _searchViewQueryLiveData = MutableLiveData("")
    var searchViewQuery: String
        get() = _searchViewQueryLiveData.valueCompat
        set(value) {
            if (_searchViewQueryLiveData.valueCompat == value) {
                return
            }
            _searchViewQueryLiveData.value = value
        }

    val breadcrumbLiveData: LiveData<BreadcrumbData> = BreadcrumbLiveData(trailLiveData)
    val canNavigateUpBreadcrumb: Boolean
        get() = breadcrumbLiveData.valueCompat.selectedIndex > 0

    private val _viewTypeLiveData = FileViewTypeLiveData(currentPathLiveData)
    val viewTypeLiveData: LiveData<FileViewType> = _viewTypeLiveData
    var viewType: FileViewType
        get() = _viewTypeLiveData.valueCompat
        set(value) {
            _viewTypeLiveData.putValue(value)
        }

    private val _sortOptionsLiveData = FileSortOptionsLiveData(currentPathLiveData)
    val sortOptionsLiveData: LiveData<FileSortOptions> = _sortOptionsLiveData
    val sortOptions: FileSortOptions
        get() = _sortOptionsLiveData.valueCompat

    fun setSortBy(by: By) = _sortOptionsLiveData.putBy(by)

    fun setSortOrder(order: Order) = _sortOptionsLiveData.putOrder(order)

    fun setSortDirectoriesFirst(isDirectoriesFirst: Boolean) =
        _sortOptionsLiveData.putIsDirectoriesFirst(isDirectoriesFirst)

    private val _viewSortPathSpecificLiveData =
        FileViewSortPathSpecificLiveData(currentPathLiveData)
    val viewSortPathSpecificLiveData: LiveData<Boolean>
        get() = _viewSortPathSpecificLiveData
    var isViewSortPathSpecific: Boolean
        get() = _viewSortPathSpecificLiveData.valueCompat
        set(value) {
            _viewSortPathSpecificLiveData.putValue(value)
        }

    private val _pickOptionsLiveData = MutableLiveData<PickOptions?>()
    val pickOptionsLiveData: LiveData<PickOptions?>
        get() = _pickOptionsLiveData
    var pickOptions: PickOptions?
        get() = _pickOptionsLiveData.value
        set(value) {
            _pickOptionsLiveData.value = value
        }

    var isCreateFileNameEditInitialized: Boolean = false

    private val _selectedFilesLiveData = MutableLiveData(fileItemSetOf())
    val selectedFilesLiveData: LiveData<FileItemSet>
        get() = _selectedFilesLiveData
    val selectedFiles: FileItemSet
        get() = _selectedFilesLiveData.valueCompat

    fun selectFile(file: FileItem, selected: Boolean) {
        selectFiles(fileItemSetOf(file), selected)
    }

    fun selectFiles(files: FileItemSet, selected: Boolean) {
        val selectedFiles = _selectedFilesLiveData.valueCompat
        if (selectedFiles === files) {
            if (!selected && selectedFiles.isNotEmpty()) {
                selectedFiles.clear()
                _selectedFilesLiveData.value = selectedFiles
            }
            return
        }
        var changed = false
        for (file in files) {
            changed = changed or if (selected) {
                selectedFiles.add(file)
            } else {
                selectedFiles.remove(file)
            }
        }
        if (changed) {
            _selectedFilesLiveData.value = selectedFiles
        }
    }

    fun replaceSelectedFiles(files: FileItemSet) {
        val selectedFiles = _selectedFilesLiveData.valueCompat
        if (selectedFiles == files) {
            return
        }
        selectedFiles.clear()
        selectedFiles.addAll(files)
        _selectedFilesLiveData.value = selectedFiles
    }

    fun clearSelectedFiles() {
        val selectedFiles = _selectedFilesLiveData.valueCompat
        if (selectedFiles.isEmpty()) {
            return
        }
        selectedFiles.clear()
        _selectedFilesLiveData.value = selectedFiles
    }

    val pasteStateLiveData: LiveData<PasteState> = _pasteStateLiveData
    val pasteState: PasteState
        get() = _pasteStateLiveData.valueCompat

    fun addToPasteState(copy: Boolean, files: FileItemSet) {
        val pasteState = _pasteStateLiveData.valueCompat
        var changed = false
        if (pasteState.copy != copy) {
            changed = pasteState.files.isNotEmpty()
            pasteState.files.clear()
            pasteState.copy = copy
        }
        changed = changed or pasteState.files.addAll(files)
        if (changed) {
            _pasteStateLiveData.value = pasteState
        }
    }

    fun clearPasteState() {
        val pasteState = _pasteStateLiveData.valueCompat
        if (pasteState.files.isEmpty()) {
            return
        }
        pasteState.files.clear()
        _pasteStateLiveData.value = pasteState
    }

    private val _isRequestingStorageAccessLiveData = MutableLiveData(false)
    var isStorageAccessRequested: Boolean
        get() = _isRequestingStorageAccessLiveData.valueCompat
        set(value) {
            _isRequestingStorageAccessLiveData.value = value
        }

    private val _isRequestingNotificationPermissionLiveData = MutableLiveData(false)
    var isNotificationPermissionRequested: Boolean
        get() = _isRequestingNotificationPermissionLiveData.valueCompat
        set(value) {
            _isRequestingNotificationPermissionLiveData.value = value
        }

    override fun onCleared() {
        _fileListLiveData.close()
    }

    companion object {
        const val MAX_TABS = 10
        private val _pasteStateLiveData = MutableLiveData(PasteState())
    }

    private class FileListSwitchMapLiveData(
        private val pathLiveData: LiveData<Path>,
        private val searchStateLiveData: LiveData<SearchState>,
        private val destinationLiveData: LiveData<ExplorerDestination>
    ) : MediatorLiveData<Stateful<List<FileItem>>>(), Closeable {
        private var liveData: CloseableLiveData<Stateful<List<FileItem>>>? = null
        private var activePath: Path? = null
        private var activeSearch: SearchState? = null

        init {
            addSource(pathLiveData) { updateSource() }
            addSource(searchStateLiveData) { updateSource() }
            addSource(destinationLiveData) { updateSource() }
        }

        private fun updateSource() {
            val dest = destinationLiveData.value ?: ExplorerDestination.DIRECTORY
            val searchState = searchStateLiveData.value ?: SearchState(false, "")
            val needsLoader = dest == ExplorerDestination.DIRECTORY ||
                (dest == ExplorerDestination.HOME && searchState.isSearching)
            if (!needsLoader) {
                return
            }
            val path = pathLiveData.value ?: return
            if (liveData != null && activePath == path && activeSearch == searchState) {
                return
            }
            liveData?.let {
                removeSource(it)
                it.close()
            }
            activePath = path
            activeSearch = searchState
            val newLiveData = if (searchState.isSearching) {
                SearchFileListLiveData(path, searchState.query)
            } else {
                FileListLiveData(path)
            }
            this.liveData = newLiveData
            addSource(newLiveData) { value = it }
        }

        fun reload() {
            when (val liveData = liveData) {
                is FileListLiveData -> liveData.loadValue()
                is SearchFileListLiveData -> liveData.loadValue()
            }
        }

        override fun close() {
            liveData?.let {
                removeSource(it)
                it.close()
                this.liveData = null
                activePath = null
                activeSearch = null
            }
        }
    }
}
