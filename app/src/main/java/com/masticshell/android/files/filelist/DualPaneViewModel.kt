/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.os.Environment
import android.os.Parcelable
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.masticshell.android.files.filelist.DualPaneCompareEngine.ComparableEntry
import com.masticshell.android.files.filelist.DualPaneCompareEngine.DualPaneCompareResult
import com.masticshell.android.files.filelist.DualPaneLogic.PaneId
import com.masticshell.android.files.filelist.DualPaneLogic.PhoneDualPaneLayout
import com.masticshell.android.files.filelist.DualPaneLogic.TransferDirection
import com.masticshell.android.files.provider.linux.isLinuxPath

/**
 * Activity-scoped Dual-Panel coordinator surviving rotation & configuration changes via
 * [SavedStateHandle]. Cold launches always initialize [isDualPaneEnabled] to false (per A2),
 * while configuration changes and process death reconcile cleanly without zombie fragments.
 */
class DualPaneViewModel(
    private val savedStateHandle: SavedStateHandle
) : ViewModel() {

    data class DesktopViewportState(
        val isChromeCompactForIme: Boolean = false,
        val isSidebarDraggingOrSettling: Boolean = false,
        val isDividerDragging: Boolean = false
    ) {
        val isLayoutDragInProgress: Boolean
            get() = isSidebarDraggingOrSettling || isDividerDragging
    }

    data class PaneStateSnapshot(
        val paneId: PaneId,
        val destination: ExplorerDestination,
        val currentPath: Path?,
        val displayTitle: String,
        val isCurrentDirReadOnly: Boolean,
        val isLoading: Boolean,
        val isSearching: Boolean,
        val searchQuery: String,
        val selectedCount: Int,
        val anySelectedReadOnly: Boolean,
        val allSelectedArchive: Boolean,
        val canNavigateUp: Boolean,
        val tabCount: Int
    )

    private val _isDualPaneEnabledLiveData =
        savedStateHandle.getLiveData(KEY_DUAL_PANE_ENABLED, false)
    val isDualPaneEnabledLiveData: LiveData<Boolean> = _isDualPaneEnabledLiveData
    val isDualPaneEnabled: Boolean
        get() = _isDualPaneEnabledLiveData.value == true

    private val _activePaneNameLiveData =
        savedStateHandle.getLiveData(KEY_ACTIVE_PANE, PaneId.PRIMARY.name)
    private val _activePaneLiveData = MediatorLiveData<PaneId>().apply {
        value = parsePaneId(_activePaneNameLiveData.value)
        addSource(_activePaneNameLiveData) {
            val next = parsePaneId(it)
            if (value != next) value = next
        }
    }
    val activePaneLiveData: LiveData<PaneId> = _activePaneLiveData
    val activePane: PaneId
        get() = _activePaneLiveData.value ?: PaneId.PRIMARY

    private val _splitRatioLiveData =
        savedStateHandle.getLiveData(KEY_SPLIT_RATIO, DualPaneLogic.DEFAULT_SPLIT_RATIO)
    val splitRatioLiveData: LiveData<Float> = _splitRatioLiveData
    val splitRatio: Float
        get() = DualPaneLogic.clampSplitRatio(_splitRatioLiveData.value ?: DualPaneLogic.DEFAULT_SPLIT_RATIO)

    private val _phonePortraitLayoutNameLiveData =
        savedStateHandle.getLiveData(KEY_PHONE_PORTRAIT_LAYOUT, PhoneDualPaneLayout.SPLIT_VERTICAL.name)
    private val _phonePortraitLayoutLiveData = MediatorLiveData<PhoneDualPaneLayout>().apply {
        value = parsePhoneLayout(_phonePortraitLayoutNameLiveData.value)
        addSource(_phonePortraitLayoutNameLiveData) {
            val next = parsePhoneLayout(it)
            if (value != next) value = next
        }
    }
    val phonePortraitLayoutLiveData: LiveData<PhoneDualPaneLayout> = _phonePortraitLayoutLiveData
    val phonePortraitLayout: PhoneDualPaneLayout
        get() = _phonePortraitLayoutLiveData.value ?: PhoneDualPaneLayout.SPLIT_VERTICAL

    // Single source of truth for w720dp desktop sidebar open state (untouched by dual-pane toggles per A5).
    private val _isDesktopSidebarOpenLiveData =
        savedStateHandle.getLiveData(KEY_DESKTOP_SIDEBAR_OPEN, true)
    val isDesktopSidebarOpenLiveData: LiveData<Boolean> = _isDesktopSidebarOpenLiveData
    val isDesktopSidebarOpen: Boolean
        get() = _isDesktopSidebarOpenLiveData.value != false

    private val _isCompareModeLiveData =
        savedStateHandle.getLiveData(KEY_COMPARE_MODE, false)
    val isCompareModeLiveData: LiveData<Boolean> = _isCompareModeLiveData
    val isCompareMode: Boolean
        get() = _isCompareModeLiveData.value == true

    // Persisted across rotation so Phone Dual-Panel inline search never strands the active pane.
    private val _isPhoneSearchOverlayVisibleLiveData =
        savedStateHandle.getLiveData(KEY_PHONE_SEARCH_OVERLAY, false)
    val isPhoneSearchOverlayVisibleLiveData: LiveData<Boolean> = _isPhoneSearchOverlayVisibleLiveData
    var isPhoneSearchOverlayVisible: Boolean
        get() = _isPhoneSearchOverlayVisibleLiveData.value == true
        set(value) {
            if (_isPhoneSearchOverlayVisibleLiveData.value != value) {
                _isPhoneSearchOverlayVisibleLiveData.value = value
            }
        }

    private val _desktopViewportStateLiveData = MutableLiveData(DesktopViewportState())
    val desktopViewportStateLiveData: LiveData<DesktopViewportState> = _desktopViewportStateLiveData
    val desktopViewportState: DesktopViewportState
        get() = _desktopViewportStateLiveData.value ?: DesktopViewportState()

    private val _primarySnapshotLiveData = MutableLiveData<PaneStateSnapshot?>(null)
    val primarySnapshotLiveData: LiveData<PaneStateSnapshot?> = _primarySnapshotLiveData
    val primarySnapshot: PaneStateSnapshot?
        get() = _primarySnapshotLiveData.value

    private val _secondarySnapshotLiveData = MutableLiveData<PaneStateSnapshot?>(null)
    val secondarySnapshotLiveData: LiveData<PaneStateSnapshot?> = _secondarySnapshotLiveData
    val secondarySnapshot: PaneStateSnapshot?
        get() = _secondarySnapshotLiveData.value

    val pasteStateLiveData: LiveData<PasteState> = FileListViewModel.sharedPasteStateLiveData

    private val _compareResultLiveData = MutableLiveData<DualPaneCompareResult?>(null)
    val compareResultLiveData: LiveData<DualPaneCompareResult?> = _compareResultLiveData
    val compareResult: DualPaneCompareResult?
        get() = _compareResultLiveData.value

    // Live compare entry caches — populated ONLY when isCompareMode == true (zero overhead when off).
    private var primaryCompareEntries: List<ComparableEntry> = emptyList()
    private var primaryComparePathUri: String? = null
    private var secondaryCompareEntries: List<ComparableEntry> = emptyList()
    private var secondaryComparePathUri: String? = null
    private var compareJob: Job? = null

    val activeNavigationPathLiveData: LiveData<Path?> = MediatorLiveData<Path?>().apply {
        fun sync() {
            val snap = snapshotFor(activePane)
            val next = snap?.currentPath
            if (value != next) value = next
        }
        addSource(_activePaneLiveData) { sync() }
        addSource(_primarySnapshotLiveData) { sync() }
        addSource(_secondarySnapshotLiveData) { sync() }
    }

    val activeNavigationDestinationLiveData: LiveData<ExplorerDestination> =
        MediatorLiveData<ExplorerDestination>().apply {
            value = ExplorerDestination.HOME
            fun sync() {
                val snap = snapshotFor(activePane)
                val next = snap?.destination ?: ExplorerDestination.HOME
                if (value != next) value = next
            }
            addSource(_activePaneLiveData) { sync() }
            addSource(_primarySnapshotLiveData) { sync() }
            addSource(_secondarySnapshotLiveData) { sync() }
        }

    fun snapshotFor(paneId: PaneId): PaneStateSnapshot? = when (paneId) {
        PaneId.PRIMARY -> _primarySnapshotLiveData.value
        PaneId.SECONDARY -> _secondarySnapshotLiveData.value
    }

    fun resolveTransferDirection(): TransferDirection =
        DualPaneLogic.resolveTransferDirection(
            activePane = activePane,
            primarySelectedCount = _primarySnapshotLiveData.value?.selectedCount ?: 0,
            secondarySelectedCount = _secondarySnapshotLiveData.value?.selectedCount ?: 0
        )

    fun setDualPaneEnabled(enabled: Boolean) {
        if (isDualPaneEnabled == enabled) return
        if (!enabled) {
            isPhoneSearchOverlayVisible = false
            setCompareMode(false)
            setActivePane(PaneId.PRIMARY)
            clearSecondaryState()
        }
        _isDualPaneEnabledLiveData.value = enabled
    }

    fun setActivePane(paneId: PaneId) {
        val effective = if (isDualPaneEnabled) paneId else PaneId.PRIMARY
        if (_activePaneNameLiveData.value != effective.name) {
            _activePaneNameLiveData.value = effective.name
        }
    }

    fun setSplitRatio(ratio: Float) {
        val clamped = DualPaneLogic.clampSplitRatio(ratio)
        if (_splitRatioLiveData.value != clamped) {
            _splitRatioLiveData.value = clamped
        }
    }

    fun resetSplitRatio() {
        setSplitRatio(DualPaneLogic.DEFAULT_SPLIT_RATIO)
    }

    fun togglePhonePortraitLayout() {
        val next = when (phonePortraitLayout) {
            PhoneDualPaneLayout.SPLIT_VERTICAL -> PhoneDualPaneLayout.SINGLE_SWITCH
            PhoneDualPaneLayout.SINGLE_SWITCH -> PhoneDualPaneLayout.SPLIT_VERTICAL
        }
        _phonePortraitLayoutNameLiveData.value = next.name
    }

    fun setDesktopSidebarOpen(open: Boolean) {
        if (isDesktopSidebarOpen != open) {
            _isDesktopSidebarOpenLiveData.value = open
        }
    }

    fun toggleDesktopSidebar() {
        setDesktopSidebarOpen(!isDesktopSidebarOpen)
    }

    fun updateDesktopViewportState(
        isChromeCompactForIme: Boolean = desktopViewportState.isChromeCompactForIme,
        isSidebarDraggingOrSettling: Boolean = desktopViewportState.isSidebarDraggingOrSettling,
        isDividerDragging: Boolean = desktopViewportState.isDividerDragging
    ) {
        val next = DesktopViewportState(
            isChromeCompactForIme = isChromeCompactForIme,
            isSidebarDraggingOrSettling = isSidebarDraggingOrSettling,
            isDividerDragging = isDividerDragging
        )
        if (_desktopViewportStateLiveData.value != next) {
            _desktopViewportStateLiveData.value = next
        }
    }

    fun updatePaneSnapshot(snapshot: PaneStateSnapshot) {
        when (snapshot.paneId) {
            PaneId.PRIMARY -> {
                if (_primarySnapshotLiveData.value != snapshot) {
                    _primarySnapshotLiveData.value = snapshot
                }
            }
            PaneId.SECONDARY -> {
                if (_secondarySnapshotLiveData.value != snapshot) {
                    _secondarySnapshotLiveData.value = snapshot
                }
            }
        }
        if (isCompareMode) {
            scheduleCompareRecompute()
        }
    }

    fun updatePaneCompareEntries(
        paneId: PaneId,
        pathUri: String,
        entries: List<ComparableEntry>
    ) {
        if (!isCompareMode) return
        when (paneId) {
            PaneId.PRIMARY -> {
                primaryComparePathUri = pathUri
                primaryCompareEntries = entries
            }
            PaneId.SECONDARY -> {
                secondaryComparePathUri = pathUri
                secondaryCompareEntries = entries
            }
        }
        scheduleCompareRecompute()
    }

    fun clearPaneCompareEntries(paneId: PaneId) {
        when (paneId) {
            PaneId.PRIMARY -> {
                primaryComparePathUri = null
                primaryCompareEntries = emptyList()
            }
            PaneId.SECONDARY -> {
                secondaryComparePathUri = null
                secondaryCompareEntries = emptyList()
            }
        }
        compareJob?.cancel()
        compareJob = null
        if (_compareResultLiveData.value != null) {
            _compareResultLiveData.value = null
        }
    }

    fun setCompareMode(enabled: Boolean) {
        if (!enabled) {
            compareJob?.cancel()
            compareJob = null
            primaryComparePathUri = null
            primaryCompareEntries = emptyList()
            secondaryComparePathUri = null
            secondaryCompareEntries = emptyList()
            if (_compareResultLiveData.value != null) {
                _compareResultLiveData.value = null
            }
            if (_isCompareModeLiveData.value != false) {
                _isCompareModeLiveData.value = false
            }
            return
        }
        if (!isDualPaneEnabled) return
        if (_isCompareModeLiveData.value != true) {
            _isCompareModeLiveData.value = true
        }
        scheduleCompareRecompute()
    }

    fun clearSecondaryState() {
        secondaryComparePathUri = null
        secondaryCompareEntries = emptyList()
        _secondarySnapshotLiveData.value = null
    }

    fun scheduleCompareRecompute() {
        compareJob?.cancel()
        if (!isCompareMode || !isDualPaneEnabled) {
            if (_compareResultLiveData.value != null) {
                _compareResultLiveData.value = null
            }
            return
        }
        val pSnap = _primarySnapshotLiveData.value
        val sSnap = _secondarySnapshotLiveData.value
        if (pSnap == null || sSnap == null) return
        if (pSnap.isLoading || sSnap.isLoading) return
        if (pSnap.isSearching || sSnap.isSearching) {
            if (_compareResultLiveData.value != null) {
                _compareResultLiveData.value = null
            }
            return
        }
        if (pSnap.destination != ExplorerDestination.DIRECTORY ||
            sSnap.destination != ExplorerDestination.DIRECTORY
        ) {
            if (_compareResultLiveData.value != null) {
                _compareResultLiveData.value = null
            }
            return
        }
        val pPath = pSnap.currentPath ?: return
        val sPath = sSnap.currentPath ?: return
        val pPathStr = pPath.toUri().toString()
        val sPathStr = sPath.toUri().toString()
        val extRoot = runCatching { Environment.getExternalStorageDirectory().absolutePath }
            .getOrDefault("/storage/emulated/0")
        if (DualPaneLogic.areSameDirectory(
                firstPath = pPath.toString(),
                firstUri = pPathStr,
                firstIsLinux = pPath.isLinuxPath,
                secondPath = sPath.toString(),
                secondUri = sPathStr,
                secondIsLinux = sPath.isLinuxPath,
                primaryExternalRoot = extRoot
            )
        ) {
            if (_compareResultLiveData.value != null) {
                _compareResultLiveData.value = null
            }
            return
        }
        // Guard against stale compare entries while either pane is transitioning directories.
        if (primaryComparePathUri != pPathStr || secondaryComparePathUri != sPathStr) {
            if (_compareResultLiveData.value != null) {
                _compareResultLiveData.value = null
            }
            return
        }

        val leftCopy = primaryCompareEntries.toList()
        val rightCopy = secondaryCompareEntries.toList()
        val caseInsensitive = DualPaneCompareEngine.shouldUseCaseInsensitiveMatching(
            pPathStr,
            sPathStr
        )
        compareJob = viewModelScope.launch {
            delay(COMPARE_DEBOUNCE_MS)
            val result = withContext(Dispatchers.Default) {
                DualPaneCompareEngine.compare(
                    primaryEntries = leftCopy,
                    secondaryEntries = rightCopy,
                    caseInsensitive = caseInsensitive
                )
            }
            if (isCompareMode && isDualPaneEnabled &&
                primaryComparePathUri == pPathStr &&
                secondaryComparePathUri == sPathStr
            ) {
                _compareResultLiveData.value = result
            }
        }
    }

    /**
     * Runs Trash mutations on an Activity-scoped NonCancellable coroutine so closing Dual-Panel
     * mid-operation cannot cancel or corrupt an in-flight move-to-trash job (BLK-7).
     */
    fun launchProtectedTrashOperation(block: suspend () -> Unit) {
        viewModelScope.launch {
            withContext(NonCancellable) {
                block()
            }
        }
    }

    override fun onCleared() {
        compareJob?.cancel()
        super.onCleared()
    }

    private fun parsePaneId(raw: String?): PaneId =
        runCatching { if (raw != null) PaneId.valueOf(raw) else PaneId.PRIMARY }
            .getOrDefault(PaneId.PRIMARY)

    private fun parsePhoneLayout(raw: String?): PhoneDualPaneLayout =
        runCatching {
            if (raw != null) PhoneDualPaneLayout.valueOf(raw)
            else PhoneDualPaneLayout.SPLIT_VERTICAL
        }.getOrDefault(PhoneDualPaneLayout.SPLIT_VERTICAL)

    companion object {
        private const val KEY_DUAL_PANE_ENABLED = "dual_pane_enabled"
        private const val KEY_ACTIVE_PANE = "dual_pane_active_pane"
        private const val KEY_SPLIT_RATIO = "dual_pane_split_ratio"
        private const val KEY_PHONE_PORTRAIT_LAYOUT = "dual_pane_phone_portrait_layout"
        private const val KEY_DESKTOP_SIDEBAR_OPEN = "dual_pane_desktop_sidebar_open"
        private const val KEY_COMPARE_MODE = "dual_pane_compare_mode"
        private const val KEY_PHONE_SEARCH_OVERLAY = "dual_pane_phone_search_overlay"
        private const val COMPARE_DEBOUNCE_MS = 150L
    }
}
