/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.app.Activity
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.storage.StorageVolume
import android.text.TextUtils
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePaddingRelative
import androidx.fragment.app.Fragment
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.leinardi.android.speeddial.SpeedDialView
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.parcelize.Parcelize
import com.masticshell.android.files.R
import com.masticshell.android.files.analyzer.StorageAnalyzerActivity
import com.masticshell.android.files.app.application
import com.masticshell.android.files.app.clipboardManager
import com.masticshell.android.files.compat.checkSelfPermissionCompat
import com.masticshell.android.files.databinding.DualPaneCompareBannerIncludeBinding
import com.masticshell.android.files.databinding.FileListFragmentAppBarIncludeBinding
import com.masticshell.android.files.databinding.FileListFragmentBinding
import com.masticshell.android.files.databinding.FileListFragmentBottomBarIncludeBinding
import com.masticshell.android.files.databinding.FileListFragmentContentIncludeBinding
import com.masticshell.android.files.databinding.FileListFragmentDesktopChromeIncludeBinding
import com.masticshell.android.files.databinding.FileListFragmentIncludeBinding
import com.masticshell.android.files.databinding.FileListFragmentPhoneDualHeaderIncludeBinding
import com.masticshell.android.files.databinding.FileListFragmentSpeedDialIncludeBinding
import com.masticshell.android.files.databinding.HomeDashboardIncludeBinding
import com.masticshell.android.files.databinding.TrashViewIncludeBinding
import com.masticshell.android.files.extras.ExtraFeaturesActivity
import com.masticshell.android.files.favorites.FavoritesStore
import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.file.MimeType
import com.masticshell.android.files.file.asFileSize
import com.masticshell.android.files.file.asMimeTypeOrNull
import com.masticshell.android.files.file.extension
import com.masticshell.android.files.file.fileProviderUri
import com.masticshell.android.files.file.isApk
import com.masticshell.android.files.provider.document.isDocumentPath
import com.masticshell.android.files.provider.document.resolver.DocumentResolver
import com.masticshell.android.files.provider.linux.isLinuxPath
import com.masticshell.android.files.provider.smb.SmbPath
import com.masticshell.android.files.file.isImage
import com.masticshell.android.files.filejob.FileJobService
import com.masticshell.android.files.filejob.FileJobSnapshot
import com.masticshell.android.files.filejob.FileJobsDialog
import com.masticshell.android.files.filelist.FileSortOptions.By
import com.masticshell.android.files.filelist.FileSortOptions.Order
import com.masticshell.android.files.fileproperties.FilePropertiesDialogFragment
import com.masticshell.android.files.home.HomeDashboardController
import com.masticshell.android.files.home.RecentFilesLoader
import com.masticshell.android.files.logging.AppLogStore
import com.masticshell.android.files.navigation.BookmarkDirectories
import com.masticshell.android.files.navigation.BookmarkDirectory
import com.masticshell.android.files.navigation.EditBookmarkDirectoryDialogActivity
import com.masticshell.android.files.navigation.EditBookmarkDirectoryDialogFragment
import com.masticshell.android.files.navigation.NavigationRootMapLiveData
import com.masticshell.android.files.navigation.StandardDirectoriesLiveData
import com.masticshell.android.files.provider.archive.createArchiveRootPath
import com.masticshell.android.files.provider.archive.isArchivePath
import com.masticshell.android.files.settings.DefaultAppCategory
import com.masticshell.android.files.settings.DefaultAppRule
import com.masticshell.android.files.settings.DefaultAppsStore
import com.masticshell.android.files.settings.Settings
import com.masticshell.android.files.settings.SettingsActivity
import com.masticshell.android.files.settings.StandardDirectoryListActivity
import com.masticshell.android.files.storage.RemovableVolumePrefsStore
import com.masticshell.android.files.storage.Storage
import com.masticshell.android.files.storage.StorageVolumeListLiveData
import com.masticshell.android.files.terminal.Terminal
import com.masticshell.android.files.trash.TrashEntry
import com.masticshell.android.files.trash.TrashListAdapter
import com.masticshell.android.files.trash.TrashManager
import com.masticshell.android.files.trash.TrashUndoPillController
import com.masticshell.android.files.ui.AdaptiveTabLayoutManager
import com.masticshell.android.files.ui.AppBarLayoutExpandHackListener
import com.masticshell.android.files.ui.ChromeTabStripDecoration
import com.masticshell.android.files.ui.CoordinatorAppBarLayout
import com.masticshell.android.files.ui.CoordinatorScrollingFrameLayout
import com.masticshell.android.files.ui.DesktopContentCardLayout
import com.masticshell.android.files.ui.DesktopRightPaneLayout
import com.masticshell.android.files.ui.DesktopTabStripLayout
import com.masticshell.android.files.ui.FixQueryChangeSearchView
import com.masticshell.android.files.ui.OverlayToolbarActionMode
import com.masticshell.android.files.ui.PersistentBarLayout
import com.masticshell.android.files.ui.PersistentBarLayoutToolbarActionMode
import com.masticshell.android.files.ui.ScrollingViewOnApplyWindowInsetsListener
import com.masticshell.android.files.ui.ThemedFastScroller
import com.masticshell.android.files.ui.ToolbarActionMode
import com.masticshell.android.files.util.DebouncedRunnable
import com.masticshell.android.files.util.Failure
import com.masticshell.android.files.util.Loading
import com.masticshell.android.files.util.ParcelableArgs
import com.masticshell.android.files.util.Stateful
import com.masticshell.android.files.util.Success
import com.masticshell.android.files.util.addOnBackPressedCallback
import com.masticshell.android.files.util.args
import com.masticshell.android.files.util.asFileName
import com.masticshell.android.files.util.asFileNameOrNull
import com.masticshell.android.files.util.checkSelfPermission
import com.masticshell.android.files.util.copyText
import com.masticshell.android.files.util.create
import com.masticshell.android.files.util.createInstallPackageIntent
import com.masticshell.android.files.util.createIntent
import com.masticshell.android.files.util.createManageAppAllFilesAccessPermissionIntent
import com.masticshell.android.files.util.createSendStreamIntent
import com.masticshell.android.files.util.createViewIntent
import com.masticshell.android.files.util.extraPath
import com.masticshell.android.files.util.extraPathList
import com.masticshell.android.files.util.fadeToVisibilityUnsafe
import com.masticshell.android.files.util.getDimensionDp
import com.masticshell.android.files.util.getQuantityString
import com.masticshell.android.files.util.putArgs
import com.masticshell.android.files.util.setOnEditorConfirmActionListener
import com.masticshell.android.files.util.showToast
import com.masticshell.android.files.util.startActivitySafe
import com.masticshell.android.files.util.supportsExternalStorageManager
import com.masticshell.android.files.util.takeIfNotEmpty
import com.masticshell.android.files.util.valueCompat
import com.masticshell.android.files.util.viewModels
import com.masticshell.android.files.util.withChooser
import com.masticshell.android.files.viewer.image.ImageViewerActivity
import com.masticshell.android.files.viewer.text.TextEditorActivity
import com.masticshell.android.files.viewer.text.TextEditorContract
import com.masticshell.android.files.viewer.text.TextFileFormatHelper
import java.io.File

class FileListFragment : Fragment(), BreadcrumbLayout.Listener, FileListAdapter.Listener,
    ConfirmReplaceFileDialogFragment.Listener, OpenApkDialogFragment.Listener,
    ConfirmDeleteFilesDialogFragment.Listener, CreateArchiveDialogFragment.Listener,
    RenameFileDialogFragment.Listener, CreateFileDialogFragment.Listener,
    CreateDirectoryDialogFragment.Listener, NavigateToPathDialogFragment.Listener,
    ShowRequestAllFilesAccessRationaleDialogFragment.Listener,
    ShowRequestNotificationPermissionRationaleDialogFragment.Listener,
    ShowRequestNotificationPermissionInSettingsRationaleDialogFragment.Listener,
    ShowRequestStoragePermissionRationaleDialogFragment.Listener,
    ShowRequestStoragePermissionInSettingsRationaleDialogFragment.Listener {
    private val requestAllFilesAccessLauncher = registerForActivityResult(
        RequestAllFilesAccessContract(), this::onRequestAllFilesAccessResult
    )
    private val requestStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(), this::onRequestStoragePermissionResult
    )
    private val requestStoragePermissionInSettingsLauncher = registerForActivityResult(
        RequestPermissionInSettingsContract(android.Manifest.permission.WRITE_EXTERNAL_STORAGE),
        this::onRequestStoragePermissionInSettingsResult
    )
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(), this::onRequestNotificationPermissionResult
    )
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private val requestNotificationPermissionInSettingsLauncher = registerForActivityResult(
        RequestPermissionInSettingsContract(android.Manifest.permission.POST_NOTIFICATIONS),
        this::onRequestNotificationPermissionInSettingsResult
    )

    private val args by args<Args>()
    private val argsPath by lazy { args.intent.extraPath }
    private val paneId: DualPaneLogic.PaneId get() = args.paneId
    private val isPrimaryPane: Boolean get() = paneId == DualPaneLogic.PaneId.PRIMARY
    private val dualPaneHost: DualPaneHost? get() = activity as? DualPaneHost
    private val isDualPaneActive: Boolean
        get() = dualPaneHost?.dualPaneViewModel?.isDualPaneEnabled == true
    private val isActivePane: Boolean
        get() = !isDualPaneActive || dualPaneHost?.dualPaneViewModel?.activePane == paneId

    private val viewModel by viewModels { { FileListViewModel() } }

    private lateinit var binding: Binding

    private var menuBinding: MenuBinding? = null

    private var overlayActionMode: ToolbarActionMode? = null

    private var desktopChrome: DesktopChromeController? = null

    private var desktopChromeColors: DesktopChromeColors? = null

    private var chromeTabStripDecoration: ChromeTabStripDecoration? = null

    private var phoneCompactTabAdapter: TabBarAdapter? = null

    private var isDesktopSplitLayout: Boolean = false

    private var suppressPasteClearOnFinish: Boolean = false

    private var initialPhoneRecyclerBottomPaddingPx: Int = 0

    private var phoneFastScrollerInsetsListener: ScrollingViewOnApplyWindowInsetsListener? = null

    private var phoneFastScroller: me.zhanghai.android.fastscroll.FastScroller? = null

    private var lastCompareJumpCursor: Int = -1

    private var activePopupMenu: androidx.appcompat.widget.PopupMenu? = null

    private var hasSyncedInitialSidebarState: Boolean = false

    private var lastMeasuredDesktopPaneWidthDp: Int = 0

    private var lastMeasuredSidebarOpen: Boolean? = null

    private var isChromeCompactForIme: Boolean = false

    private var pendingDesktopMetricsRunnable: Runnable? = null

    private var pendingDesktopMetricsAfterSettle: Boolean = false

    private var desktopLeadingBarPx: Int = 0

    private var desktopTrailingBarPx: Int = 0

    private var desktopTopBarPx: Int = 0

    private var desktopBottomInsetPx: Int = 0

    private var lastDesktopVolumeSpaceText: String = ""

    private var lastDesktopVisibleFileCount: Int = 0

    private var isDesktopListLoadingEmpty: Boolean = false

    private var isDesktopListFailedEmpty: Boolean = false

    private var volumeSpaceJob: Job? = null

    private var pathResolveJob: Job? = null

    private val volumeSpaceCache = HashMap<String, Pair<Long, String>>()

    private var lastSubtitleText: CharSequence? = null

    private var lastTitleText: CharSequence? = null

    private var pendingHistoryFailureToast: Boolean = false

    private lateinit var bottomActionMode: ToolbarActionMode

    private lateinit var layoutManager: GridLayoutManager

    private lateinit var adapter: FileListAdapter

    private lateinit var homeController: HomeDashboardController
    private lateinit var trashAdapter: TrashListAdapter
    private lateinit var trashUndoPillController: TrashUndoPillController
    private lateinit var tabBarAdapter: TabBarAdapter
    private var lastBottomSystemInsetPx: Int = 0
    private var recentsJob: Job? = null
    private var favoritesJob: Job? = null
    private var trashRefreshJob: Job? = null
    private var pendingHighlightPath: Path? = null
    val allowPickOnHome: Boolean
        get() = args.intent.getBooleanExtra(FileListActivity.EXTRA_PICK_START_ON_HOME, false)
    private val optimisticallyHiddenPaths = mutableSetOf<Path>()
    private val optimisticallyRestoredItems = LinkedHashMap<Path, FileItem>()
    private val optimisticallyHiddenTrashIds = mutableSetOf<String>()

    private val isTabBarVisible: Boolean
        get() = viewModel.pickOptions == null &&
            (resources.getBoolean(R.bool.is_tablet_or_desktop_width) ||
                Settings.SHOW_TABS_ON_PHONE.valueCompat)

    private val debouncedSearchRunnable = DebouncedRunnable(Handler(Looper.getMainLooper()), 280) {
        if (!isResumed || !viewModel.isSearchViewExpanded) {
            return@DebouncedRunnable
        }
        val query = viewModel.searchViewQuery
        when (viewModel.destination) {
            ExplorerDestination.RECENTS, ExplorerDestination.FAVORITES -> {
                updateVirtualFileListView()
                return@DebouncedRunnable
            }
            ExplorerDestination.TRASH -> {
                updateTrashListUi(TrashManager.entriesLiveData.value.orEmpty())
                return@DebouncedRunnable
            }
            ExplorerDestination.HOME -> {
                if (query.isEmpty()) {
                    if (viewModel.searchState.isSearching) {
                        stopSearchAndRestoreImmediately()
                    }
                    return@DebouncedRunnable
                }
                AppLogStore.logActivity(
                    requireContext(),
                    "SEARCH",
                    "Query=\"$query\" in HOME (${viewModel.currentPath.toUserFriendlyString()})"
                )
                viewModel.search(query)
                applyDestinationUi()
                return@DebouncedRunnable
            }
            ExplorerDestination.DIRECTORY -> {
                if (query.isEmpty()) {
                    if (viewModel.searchState.isSearching) {
                        stopSearchAndRestoreImmediately()
                    }
                    return@DebouncedRunnable
                }
                AppLogStore.logActivity(
                    requireContext(),
                    "SEARCH",
                    "Query=\"$query\" in ${viewModel.currentPath.toUserFriendlyString()}"
                )
                viewModel.search(query)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        isDesktopSplitLayout = resources.getBoolean(R.bool.is_desktop_split_layout)
        setHasOptionsMenu(isPrimaryPane && !isDesktopSplitLayout && !isDualPaneActive)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        Binding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        isDesktopSplitLayout = resources.getBoolean(R.bool.is_desktop_split_layout)
        hasSyncedInitialSidebarState = false
        val activity = requireActivity() as AppCompatActivity
        if (isPrimaryPane) {
            activity.setTitle(R.string.file_list_title)
        }

        if (!isDesktopSplitLayout) {
            val mobileToolbar = binding.toolbar!!
            val mobileOverlayToolbar = binding.overlayToolbar!!
            val mobileAppBar = binding.appBarLayout!!
            if (isPrimaryPane && !isDualPaneActive) {
                activity.setSupportActionBar(mobileToolbar)
            }
            mobileToolbar.isBackInvokedCallbackEnabled = false
            overlayActionMode = OverlayToolbarActionMode(mobileOverlayToolbar, mobileToolbar)
            val contentLayoutInitialPaddingBottom = binding.contentLayout.paddingBottom
            mobileAppBar.addOnOffsetChangedListener { _, verticalOffset ->
                if (!isDualPaneActive) {
                    binding.contentLayout.updatePaddingRelative(
                        bottom = contentLayoutInitialPaddingBottom +
                            mobileAppBar.totalScrollRange + verticalOffset
                    )
                }
            }
            mobileAppBar.syncBackgroundColorTo(mobileOverlayToolbar)
            setupPhoneCompactDualHeader()
        } else {
            overlayActionMode = null
            binding.bottomBarLayout.fitsSystemWindows = false
            val colors = DesktopChromeColors.resolve(requireContext()).also {
                desktopChromeColors = it
            }
            binding.desktopContentCardLayout?.setCardColors(colors.cardSurface, colors.cardBorder)
            (binding.newTabButton as? MaterialCardView)
                ?.setCardBackgroundColor(colors.inactiveTabHoverSurface)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                binding.newTabButton.defaultFocusHighlightEnabled = false
            }
            val hostOverlay = dualPaneHost?.sharedDesktopRootOverlayHost
                ?: (requireActivity().findViewById<View>(android.R.id.content) as FrameLayout)
            val hostAnchor = dualPaneHost?.sharedDesktopContextMenuAnchor ?: binding.root
            desktopChrome = DesktopChromeController(
                binding = binding.desktopChromeBinding!!,
                rootOverlayHost = hostOverlay,
                contextMenuAnchor = hostAnchor,
                nautilusPill = binding.desktopNautilusPill!!,
                nautilusText = binding.desktopNautilusText!!,
                nautilusClearButton = binding.desktopNautilusClearButton!!,
                colors = colors,
                listener = createDesktopChromeListener()
            )
            binding.breadcrumbLayout.canAcceptDropOnBreadcrumb = { files, targetPath ->
                canAcceptDropOnDirectory(files, targetPath)
            }
            binding.breadcrumbLayout.onDropFilesOnBreadcrumb = { payload, targetPath ->
                onDropFilesOnDirectoryFromHost(payload, targetPath)
            }
        }
        setupCompareBannerUi()

        bottomActionMode = PersistentBarLayoutToolbarActionMode(
            binding.persistentBarLayout, binding.bottomBarLayout, binding.bottomToolbar
        )
        binding.breadcrumbLayout.setListener(this)
        if (!isDesktopSplitLayout) {
            binding.swipeRefreshLayout.setProgressViewEndTarget(
                true, binding.swipeRefreshLayout.progressViewEndOffset
            )
        }
        binding.swipeRefreshLayout.setOnRefreshListener { this.refresh() }
        layoutManager = GridLayoutManager(activity, 1)
        binding.recyclerView.layoutManager = layoutManager
        adapter = FileListAdapter(this).apply {
            isDesktopLayout = isDesktopSplitLayout
        }
        binding.recyclerView.adapter = adapter
        val fastScroller = ThemedFastScroller.create(binding.recyclerView)
        if (!isDesktopSplitLayout) {
            phoneFastScroller = fastScroller
            initialPhoneRecyclerBottomPaddingPx = binding.recyclerView.paddingBottom
            val listener = ScrollingViewOnApplyWindowInsetsListener(binding.recyclerView, fastScroller)
            phoneFastScrollerInsetsListener = listener
            binding.recyclerView.setOnApplyWindowInsetsListener(listener)
            val widthListener = View.OnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                if ((right - left) != (oldRight - oldLeft) &&
                    isAdded &&
                    view != null &&
                    viewModel.viewType == FileViewType.GRID
                ) {
                    updateSpanCount()
                }
            }
            phoneRecyclerWidthListener = widthListener
            binding.recyclerView.addOnLayoutChangeListener(widthListener)
        }
        setupDesktopEmptySpacePointerHandlers()
        setupPaneContainerDragDrop()
        binding.speedDialView?.let { speedDial ->
            speedDial.inflate(R.menu.file_list_speed_dial)
            speedDial.setOnActionSelectedListener {
                when (it.id) {
                    R.id.action_create_file -> showCreateFileDialog()
                    R.id.action_create_directory -> showCreateDirectoryDialog()
                }
                speedDial.close()
                true
            }
        }

        // Home dashboard, Trash view, 5s Undo pill, and Multi-Tab bar.
        val appContext = requireContext().applicationContext
        FavoritesStore.ensureLoaded(appContext)
        TrashManager.ensureLoaded(appContext)

        homeController = HomeDashboardController(
            binding.homeBinding,
            object : HomeDashboardController.Listener {
                override fun onOpenRecentFile(file: FileItem) = openFile(file)
                override fun onSeeAllRecents() = navigateToRecents()
                override fun onOpenFavorites() = navigateToFavorites()
                override fun onOpenTrash() = navigateToTrash()
                override fun onOpenDirectory(path: Path, asRoot: Boolean) {
                    collapseSearchView()
                    viewModel.clearSelectedFiles()
                    viewModel.resetTo(path)
                    val entryIdx = viewModel.currentTrailData?.currentIndex ?: -1
                    viewModel.setDestination(
                        ExplorerDestination.DIRECTORY,
                        canReturnHomeOnBack = true,
                        entryTrailIndex = entryIdx,
                        clearReturnDestination = true,
                        returnToCallerOnBack = false
                    )
                    syncCurrentTabTitle()
                }
                override fun onEditStandardDirectories() {
                    startActivitySafe(StandardDirectoryListActivity::class.createIntent())
                }
                override fun onEditBookmark(bookmark: BookmarkDirectory) {
                    startActivitySafe(
                        EditBookmarkDirectoryDialogActivity::class.createIntent()
                            .putArgs(EditBookmarkDirectoryDialogFragment.Args(bookmark))
                    )
                }
                override fun onEditStorage(storage: Storage) {
                    startActivitySafe(storage.createEditIntent())
                }
                override fun onEditRemovableVolume(volume: StorageVolume) {
                    RemovableVolumePrefsStore.showOptionsSheet(requireContext(), volume)
                }
                override fun onEjectRemovableVolume(volume: StorageVolume) {
                    RemovableVolumePrefsStore.ejectVolume(requireContext())
                }
                override fun onAnalyzeStorage(volumePath: String, title: String) {
                    startActivitySafe(
                        StorageAnalyzerActivity.createIntent(requireContext(), volumePath, title)
                    )
                }
                override fun onLaunchIntent(intent: Intent) {
                    startActivitySafe(intent)
                }
                override fun onRefreshHome() {
                    loadRecents(showSpinner = true)
                    homeController.refreshFolders()
                    homeController.refreshStorages()
                }
            }
        )

        trashUndoPillController = TrashUndoPillController(binding.trashUndoPill).apply {
            if (isDesktopSplitLayout) {
                onVisibilityChanged = { updateNautilusPillCoexistence() }
            }
        }
        trashAdapter = TrashListAdapter(object : TrashListAdapter.Listener {
            override fun onRestore(entry: TrashEntry) = restoreTrashEntry(entry)
            override fun onDeleteForever(entry: TrashEntry) = confirmDeleteTrashForever(entry)
            override fun onItemClick(entry: TrashEntry) = showTrashItemSheet(entry)
        })
        binding.trashBinding.trashRecyclerView.layoutManager = LinearLayoutManager(activity)
        binding.trashBinding.trashRecyclerView.adapter = trashAdapter
        binding.trashBinding.emptyTrashButton.setOnClickListener { confirmEmptyTrash() }

        tabBarAdapter = TabBarAdapter(
            isDesktopStyle = isDesktopSplitLayout,
            onSelectTab = { index -> onTabSelected(index) },
            onCloseTab = { index -> onTabClosed(index) },
            onDuplicateTab = if (isDesktopSplitLayout) { index -> onTabDuplicated(index) } else null,
            onCloseOtherTabs = if (isDesktopSplitLayout) { index -> onCloseOtherTabs(index) } else null,
            onDesktopTabHoverChanged = if (isDesktopSplitLayout) { pos, hovered ->
                val dec = chromeTabStripDecoration
                if (dec != null) {
                    val nextHover = if (hovered) pos else if (dec.hoveredPosition == pos) RecyclerView.NO_POSITION else dec.hoveredPosition
                    if (dec.hoveredPosition != nextHover) {
                        dec.hoveredPosition = nextHover
                        binding.tabBarRecyclerView.invalidateItemDecorations()
                    }
                }
            } else null,
            desktopInactiveHoverColor = desktopChromeColors?.inactiveTabHoverSurface ?: 0
        )
        if (isDesktopSplitLayout) {
            binding.tabBarRecyclerView.layoutManager = AdaptiveTabLayoutManager(activity)
            binding.tabBarRecyclerView.itemAnimator = null
            val colors = desktopChromeColors ?: DesktopChromeColors.resolve(requireContext())
            val decoration = ChromeTabStripDecoration(
                context = requireContext(),
                colors = colors,
                cardWidthProvider = {
                    binding.desktopRightPane?.width?.takeIf { it > 0 }
                        ?: binding.desktopContentCardLayout?.width ?: 0
                },
                rvOffsetInCardProvider = { binding.tabBarRecyclerView.left },
                onCutoutChanged = { hasCutout, topLeftR, topRightR, gapStart, gapEnd ->
                    if (binding.tabBarContainer.isVisible) {
                        binding.desktopContentCardLayout?.setActiveTabCutout(
                            hasCutout, topLeftR, topRightR, gapStart, gapEnd
                        )
                    } else {
                        binding.desktopContentCardLayout?.clearActiveTabCutout()
                    }
                }
            )
            chromeTabStripDecoration = decoration
            binding.tabBarRecyclerView.addItemDecoration(decoration)
            binding.desktopRightPane?.onBeforeDraw = { syncDesktopActiveTabCutout() }
            binding.desktopContentCardLayout?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                syncDesktopActiveTabCutout()
            }
            binding.tabBarRecyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    syncDesktopActiveTabCutout()
                }
            })
            binding.tabBarRecyclerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                syncDesktopActiveTabCutout()
            }
        } else {
            binding.tabBarRecyclerView.layoutManager =
                LinearLayoutManager(activity, LinearLayoutManager.HORIZONTAL, false)
        }
        binding.tabBarRecyclerView.adapter = tabBarAdapter
        setupTabStripDragHover(binding.tabBarRecyclerView)
        binding.newTabButton.setOnClickListener { openNewHomeTab() }

        if (isDesktopSplitLayout) {
            setupDesktopPaneLayoutObserver()
        } else {
            ViewCompat.setOnApplyWindowInsetsListener(binding.contentLayout) { _, insets ->
                val sysBottom = if (isDualPaneActive) {
                    0
                } else {
                    insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
                }
                lastBottomSystemInsetPx = sysBottom
                val d = resources.displayMetrics.density
                homeController.setBottomPadding(
                    ((if (isDualPaneActive) 12 else 32) * d).roundToInt() + sysBottom
                )
                binding.trashBinding.trashRecyclerView.updatePaddingRelative(
                    bottom = ((if (isDualPaneActive) 12 else 32) * d).roundToInt() + sysBottom
                )
                updateUndoPillMargins()
                insets
            }
        }

        val viewLifecycleOwner = viewLifecycleOwner
        // Back dispatch is owned centrally by FileListActivity (BLK-8) — zero competing callbacks!
        viewModel.breadcrumbLiveData.observe(viewLifecycleOwner) { updateBackCallbackEnabled() }
        viewModel.searchStateLiveData.observe(viewLifecycleOwner) { updateBackCallbackEnabled() }

        if (!viewModel.hasTrail) {
            var path = argsPath
            val intent = args.intent
            val requestedDest = intent.getStringExtra(FileListActivity.EXTRA_DESTINATION)
                ?.let { runCatching { ExplorerDestination.valueOf(it) }.getOrNull() }
            val pickStartOnHome =
                intent.getBooleanExtra(FileListActivity.EXTRA_PICK_START_ON_HOME, false)
            val returnToCaller =
                intent.getBooleanExtra(FileListActivity.EXTRA_RETURN_TO_CALLER, false)
            pendingHighlightPath = intent.getStringExtra(FileListActivity.EXTRA_HIGHLIGHT_PATH)
                ?.let { runCatching { Paths.get(java.net.URI.create(it)) }.getOrNull() }
            var isExplicitNavigation = path != null || intent.action == Intent.ACTION_VIEW
            var pickOptions: PickOptions? = null
            when (val action = intent.action) {
                Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT,
                Intent.ACTION_CREATE_DOCUMENT -> {
                    isExplicitNavigation = true
                    val mode = if (action == Intent.ACTION_CREATE_DOCUMENT) {
                        PickOptions.Mode.CREATE_FILE
                    } else {
                        PickOptions.Mode.OPEN_FILE
                    }
                    val mimeType = intent.type?.asMimeTypeOrNull() ?: MimeType.ANY
                    val fileName = if (mode == PickOptions.Mode.CREATE_FILE) {
                        intent.getStringExtra(Intent.EXTRA_TITLE)?.asFileNameOrNull()?.value
                            ?: mimeType.extension?.let { "file.$it" } ?: "file"
                    } else {
                        null
                    }
                    val readOnly = action == Intent.ACTION_GET_CONTENT
                    val extraMimeTypes = if (mode == PickOptions.Mode.OPEN_FILE) {
                        intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)
                            ?.mapNotNull { it.asMimeTypeOrNull() }?.takeIfNotEmpty()
                    } else {
                        null
                    }
                    val mimeTypes = extraMimeTypes ?: listOf(mimeType)
                    val localOnly = intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false)
                    val allowMultiple = mode != PickOptions.Mode.CREATE_FILE &&
                        intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
                    pickOptions =
                        PickOptions(mode, fileName, readOnly, mimeTypes, localOnly, allowMultiple)
                }
                Intent.ACTION_OPEN_DOCUMENT_TREE -> {
                    isExplicitNavigation = true
                    val localOnly = intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false)
                    pickOptions = PickOptions(
                        PickOptions.Mode.OPEN_DIRECTORY, null, false, emptyList(), localOnly, false
                    )
                }
                ACTION_VIEW_DOWNLOADS -> {
                    isExplicitNavigation = true
                    path = Paths.get(
                        Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS
                        ).path
                    )
                }
                else ->
                    if (path != null) {
                        val mimeType = intent.type?.asMimeTypeOrNull()
                        if (mimeType != null && path.isArchiveFile(mimeType)) {
                            path = path.createArchiveRootPath()
                        }
                    }
            }
            if (path == null) {
                path = Settings.FILE_LIST_DEFAULT_DIRECTORY.valueCompat
            }
            viewModel.resetTo(path)
            if (pickOptions != null) {
                viewModel.pickOptions = pickOptions
            }
            val initialDest = when {
                pickOptions != null -> if (pickStartOnHome) {
                    ExplorerDestination.HOME
                } else {
                    ExplorerDestination.DIRECTORY
                }
                requestedDest != null -> requestedDest
                !isExplicitNavigation && Settings.START_ON_HOME.valueCompat -> ExplorerDestination.HOME
                else -> ExplorerDestination.DIRECTORY
            }
            val initialTitle = computeTabTitle(initialDest, path)
            val initialEntryIdx = if (returnToCaller) {
                viewModel.currentTrailData?.currentIndex ?: -1
            } else {
                -1
            }
            val canReturnHome = !returnToCaller &&
                initialDest != ExplorerDestination.HOME &&
                requestedDest != null && Settings.START_ON_HOME.valueCompat
            viewModel.ensureInitialTab(
                initialDestination = initialDest,
                initialPath = path,
                title = initialTitle,
                canReturnHome = canReturnHome,
                entryTrailIndex = initialEntryIdx,
                returnToCallerOnBack = returnToCaller
            )
        }
        // Activate viewTypeLiveData and sortOptionsLiveData first so their path-specific values
        // are loaded before currentPathLiveData / persistentDrawer observers read viewModel.viewType
        // or viewModel.sortOptions on w720dp desktop cold start.
        viewModel.viewTypeLiveData.observe(viewLifecycleOwner) { onViewTypeChanged(it) }
        viewModel.sortOptionsLiveData.observe(viewLifecycleOwner) { onSortOptionsChanged(it) }
        viewModel.currentPathLiveData.observe(viewLifecycleOwner) { onCurrentPathChanged(it) }
        viewModel.searchViewExpandedLiveData.observe(viewLifecycleOwner) {
            onSearchViewExpandedChanged(it)
        }
        viewModel.breadcrumbLiveData.observe(viewLifecycleOwner) {
            binding.breadcrumbLayout.setData(it)
        }
        dualPaneHost?.dualPaneViewModel?.let { dpVm ->
            if (isDesktopSplitLayout) {
                dpVm.isDesktopSidebarOpenLiveData.observe(viewLifecycleOwner) {
                    onPersistentDrawerOpenChanged(it)
                }
                dpVm.desktopViewportStateLiveData.observe(viewLifecycleOwner) { vp ->
                    val compactChanged = vp.isChromeCompactForIme != isChromeCompactForIme
                    isChromeCompactForIme = vp.isChromeCompactForIme
                    if (compactChanged && desktopChrome != null) {
                        updateDesktopChromeHeaderAndColumns()
                        updateDesktopNautilusPill()
                    }
                    if (!vp.isLayoutDragInProgress && pendingDesktopMetricsAfterSettle) {
                        onDesktopLayoutSettled()
                    }
                }
            }
            dpVm.isDualPaneEnabledLiveData.observe(viewLifecycleOwner) { enabled ->
                applyDualPaneVisualState(enabled)
            }
            dpVm.activePaneLiveData.observe(viewLifecycleOwner) {
                applyActivePaneVisualState()
                updateBottomToolbar()
                updateCompareBannerUi()
            }
            dpVm.isCompareModeLiveData.observe(viewLifecycleOwner) { compareOn ->
                if (compareOn) {
                    pushCompareEntriesToHost()
                } else {
                    adapter.updateCompareStatuses(emptyMap())
                    lastCompareJumpCursor = -1
                }
                updateCompareBannerUi()
            }
            dpVm.compareResultLiveData.observe(viewLifecycleOwner) { result ->
                val summary = if (paneId == DualPaneLogic.PaneId.PRIMARY) {
                    result?.primary
                } else {
                    result?.secondary
                }
                adapter.updateCompareStatuses(summary?.statusByKey.orEmpty())
                updateCompareBannerUi()
            }
        }
        viewModel.viewSortPathSpecificLiveData.observe(viewLifecycleOwner) {
            onViewSortPathSpecificChanged(it)
        }
        viewModel.pickOptionsLiveData.observe(viewLifecycleOwner) { onPickOptionsChanged(it) }
        viewModel.selectedFilesLiveData.observe(viewLifecycleOwner) { onSelectedFilesChanged(it) }
        viewModel.pasteStateLiveData.observe(viewLifecycleOwner) { onPasteStateChanged(it) }
        Settings.FILE_NAME_ELLIPSIZE.observe(viewLifecycleOwner) { onFileNameEllipsizeChanged(it) }
        viewModel.fileListLiveData.observe(viewLifecycleOwner) { onFileListChanged(it) }
        Settings.FILE_LIST_SHOW_HIDDEN_FILES.observe(viewLifecycleOwner) {
            onShowHiddenFilesChanged(it)
        }
        Settings.SHOW_PDF_THUMBNAIL.observe(viewLifecycleOwner) {
            if (adapter.itemCount > 0) {
                adapter.notifyItemRangeChanged(0, adapter.itemCount)
            }
            if (viewModel.destination == ExplorerDestination.HOME) {
                homeController.setRecents(viewModel.cachedRecents)
            }
        }
        viewModel.destinationLiveData.observe(viewLifecycleOwner) { onDestinationChanged(it) }
        viewModel.tabsLiveData.observe(viewLifecycleOwner) { tabs ->
            val idx = viewModel.activeTabIndex
            chromeTabStripDecoration?.hoveredPosition = RecyclerView.NO_POSITION
            chromeTabStripDecoration?.activePosition = idx
            if (isDesktopSplitLayout) {
                syncDesktopActiveTabCutout()
            }
            tabBarAdapter.submit(tabs, idx) {
                if (isAdded && idx in 0 until tabBarAdapter.itemCount) {
                    binding.tabBarRecyclerView.scrollToPosition(idx)
                }
                if (isAdded && isDesktopSplitLayout) {
                    syncDesktopActiveTabCutout()
                    binding.tabBarRecyclerView.invalidateItemDecorations()
                    binding.tabBarRecyclerView.post {
                        if (isAdded) syncDesktopActiveTabCutout()
                    }
                }
            }
            phoneCompactTabAdapter?.submit(tabs, idx) {
                if (isAdded && idx in 0 until (phoneCompactTabAdapter?.itemCount ?: 0)) {
                    binding.phoneDualHeaderBinding?.paneCompactTabsRecyclerView?.scrollToPosition(idx)
                }
            }
            binding.phoneDualHeaderBinding?.paneCompactTabsRecyclerView?.isVisible =
                !isDesktopSplitLayout && isDualPaneActive
            desktopChrome?.updateHistoryButtons(
                viewModel.canGoBackInHistory,
                viewModel.canGoForwardInHistory
            )
            publishPaneSnapshotToHost()
        }
        viewModel.activeTabIndexLiveData.observe(viewLifecycleOwner) { idx ->
            chromeTabStripDecoration?.activePosition = idx
            if (isDesktopSplitLayout) {
                syncDesktopActiveTabCutout()
            }
            val curTabs = viewModel.tabsLiveData.value.orEmpty()
            tabBarAdapter.submit(curTabs, idx) {
                if (isAdded && idx in 0 until tabBarAdapter.itemCount) {
                    binding.tabBarRecyclerView.scrollToPosition(idx)
                }
                if (isAdded && isDesktopSplitLayout) {
                    syncDesktopActiveTabCutout()
                    binding.tabBarRecyclerView.invalidateItemDecorations()
                    binding.tabBarRecyclerView.post {
                        if (isAdded) syncDesktopActiveTabCutout()
                    }
                }
            }
            phoneCompactTabAdapter?.submit(curTabs, idx) {
                if (isAdded && idx in 0 until (phoneCompactTabAdapter?.itemCount ?: 0)) {
                    binding.phoneDualHeaderBinding?.paneCompactTabsRecyclerView?.scrollToPosition(idx)
                }
            }
            desktopChrome?.updateHistoryButtons(
                viewModel.canGoBackInHistory,
                viewModel.canGoForwardInHistory
            )
            publishPaneSnapshotToHost()
        }
        Settings.SHOW_TABS_ON_PHONE.observe(viewLifecycleOwner) { updateTabBarVisibility() }
        FavoritesStore.urisLiveData.observe(viewLifecycleOwner) { uris ->
            adapter.favoriteUris = uris
            homeController.setFavoriteUris(uris)
            if (viewModel.selectedFiles.isNotEmpty()) {
                updateOverlayToolbar()
            }
            if (viewModel.destination == ExplorerDestination.FAVORITES) {
                loadFavorites(showSpinner = false)
            }
        }
        TrashManager.entriesLiveData.observe(viewLifecycleOwner) { entries ->
            val totalSize = entries.sumOf { it.sizeBytes.coerceAtLeast(0L) }
            homeController.setTrashSummary(entries.size, totalSize)
            if (viewModel.destination == ExplorerDestination.TRASH) {
                updateTrashListUi(entries)
            } else if (viewModel.destination == ExplorerDestination.DIRECTORY) {
                volumeSpaceCache.clear()
                refreshDesktopVolumeSpace()
            }
        }
        Settings.TRASH_RETENTION_DAYS.observe(viewLifecycleOwner) {
            val days = Settings.getTrashRetentionDaysValue()
            trashAdapter.retentionDays = days
            updateTrashBannerText(days)
        }
        StandardDirectoriesLiveData.observe(viewLifecycleOwner) {
            homeController.refreshFolders()
        }
        Settings.BOOKMARK_DIRECTORIES.observe(viewLifecycleOwner) {
            homeController.refreshFolders()
        }
        Settings.STORAGES.observe(viewLifecycleOwner) {
            homeController.refreshStorages()
        }
        StorageVolumeListLiveData.observe(viewLifecycleOwner) {
            homeController.refreshStorages()
        }
        RemovableVolumePrefsStore.prefsLiveData.observe(viewLifecycleOwner) {
            homeController.refreshStorages()
        }
        FileJobService.activeJobsLiveData.observe(viewLifecycleOwner) { jobs ->
            updateTransfersActionItem(jobs)
            if (jobs.isEmpty()) {
                volumeSpaceCache.clear()
                refreshDesktopVolumeSpace()
            }
        }
        updateTabBarVisibility()
        applyDualPaneVisualState(isDualPaneActive)
        applyActivePaneVisualState()
        if (isDesktopSplitLayout && viewModel.isSearchViewExpanded) {
            desktopChrome?.openSearch(viewModel.searchViewQuery)
        }

        // Lazy, throttled Trash purge strictly on PRIMARY pane (BLK-7).
        if (isPrimaryPane) {
            viewLifecycleOwner.lifecycleScope.launch {
                TrashManager.purgeExpiredIfNeeded(appContext, Settings.getTrashRetentionDaysValue())
            }
        }
        publishPaneSnapshotToHost()
    }

    override fun onDestroyView() {
        debouncedSearchRunnable.cancel()
        cancelPaneDragHover()
        activePopupMenu?.dismiss()
        activePopupMenu = null
        desktopChrome?.dismissActivePopup()
        pendingDesktopMetricsRunnable?.let { binding.desktopRightPane?.removeCallbacks(it) }
        pendingDesktopMetricsRunnable = null
        pendingDesktopMetricsAfterSettle = false
        lastMeasuredDesktopPaneWidthDp = 0
        lastMeasuredSidebarOpen = null
        isChromeCompactForIme = false
        isDesktopListLoadingEmpty = false
        isDesktopListFailedEmpty = false
        recentsJob?.cancel()
        favoritesJob?.cancel()
        trashRefreshJob?.cancel()
        volumeSpaceJob?.cancel()
        pathResolveJob?.cancel()
        binding.desktopRightPane?.onBeforeDraw = null
        binding.tabBarRecyclerView.setOnDragListener(null)
        binding.phoneDualHeaderBinding?.paneCompactTabsRecyclerView?.setOnDragListener(null)
        binding.contentLayout.setOnDragListener(null)
        ViewCompat.setOnApplyWindowInsetsListener(binding.contentLayout, null)
        binding.breadcrumbLayout.onEmptyAreaClick = null
        binding.breadcrumbLayout.canAcceptDropOnBreadcrumb = null
        binding.breadcrumbLayout.onDropFilesOnBreadcrumb = null
        binding.recyclerView.adapter = null
        binding.tabBarRecyclerView.adapter = null
        binding.phoneDualHeaderBinding?.paneCompactTabsRecyclerView?.adapter = null
        appBarExpandHackListener?.let { binding.appBarLayout?.removeOnOffsetChangedListener(it) }
        appBarExpandHackListener = null
        chromeTabStripDecoration = null
        desktopChromeColors = null
        desktopChrome = null
        phoneCompactTabAdapter = null
        phoneFastScrollerInsetsListener = null
        phoneRecyclerWidthListener?.let { binding.recyclerView.removeOnLayoutChangeListener(it) }
        phoneRecyclerWidthListener = null
        phoneFastScroller = null
        menuBinding = null
        overlayActionMode = null
        if (this::trashUndoPillController.isInitialized) {
            trashUndoPillController.onVisibilityChanged = null
            trashUndoPillController.dismiss(immediate = true)
        }
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()

        // Single-owner permission requests strictly on PRIMARY pane (BLK-7).
        if (isPrimaryPane) {
            if (!viewModel.isNotificationPermissionRequested) {
                ensureStorageAccess()
            }
            if (!viewModel.isStorageAccessRequested) {
                ensureNotificationPermission()
            }
        }
        updateTabBarVisibility()
        when (viewModel.destination) {
            ExplorerDestination.HOME -> {
                homeController.refreshStorages()
                loadRecents(showSpinner = false)
            }
            ExplorerDestination.RECENTS -> loadRecents(showSpinner = false)
            ExplorerDestination.FAVORITES -> loadFavorites(showSpinner = false)
            ExplorerDestination.TRASH -> refreshTrash()
            ExplorerDestination.DIRECTORY -> {}
        }
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)
        if (isDesktopSplitLayout || !isPrimaryPane || isDualPaneActive) return

        menuBinding = MenuBinding.inflate(menu, inflater)
        setUpSearchView()
        setUpTransfersActionView()
        updateTransfersActionItem(FileJobService.activeJobsLiveData.value.orEmpty())
        updateDualPaneMenuItemVisibility()
    }

    private fun setUpTransfersActionView() {
        val actionView = menuBinding?.transfersItem?.actionView ?: return
        actionView.findViewById<View>(R.id.transfersPillButton)?.setOnClickListener {
            FileJobsDialog.show(requireContext(), viewLifecycleOwner)
        }
    }

    private fun updateTransfersActionItem(jobs: List<FileJobSnapshot>) {
        desktopChrome?.updateTransfers(jobs)
        if (isDesktopSplitLayout) {
            updateDesktopToolbarActions()
        }
        val mb = menuBinding ?: return
        val hasJobs = jobs.isNotEmpty()
        mb.transfersItem.isVisible = hasJobs
        updateDualPaneMenuItemVisibility()
        if (!hasJobs) return
        val actionView = mb.transfersItem.actionView ?: return
        val spinner = actionView.findViewById<View>(R.id.transfersSpinner)
        val pausedIcon = actionView.findViewById<ImageView>(R.id.transfersPausedIcon)
        val label = actionView.findViewById<TextView>(R.id.transfersLabel)
        val allPaused = jobs.all { it.isPaused }
        spinner?.isVisible = !allPaused
        pausedIcon?.isVisible = allPaused
        label?.text = if (jobs.size == 1 && jobs[0].percent >= 0) {
            "${jobs[0].percent}%"
        } else {
            jobs.size.toString()
        }
    }

    private fun setUpSearchView() {
        val mb = menuBinding ?: return
        val searchView = mb.searchItem.actionView as FixQueryChangeSearchView
        // MenuItem.OnActionExpandListener.onMenuItemActionExpand() is called before SearchView
        // resets the query.
        searchView.setOnSearchClickListener {
            viewModel.isSearchViewExpanded = true
            searchView.setQuery(viewModel.searchViewQuery, false)
            debouncedSearchRunnable()
        }
        // SearchView.OnCloseListener.onClose() is not always called.
        mb.searchItem.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean {
                viewModel.isSearchViewExpanded = true
                return true
            }

            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                debouncedSearchRunnable.cancel()
                viewModel.isSearchViewExpanded = false
                viewModel.searchViewQuery = ""
                stopSearchAndRestoreImmediately()
                updateBackCallbackEnabled()
                return true
            }
        })
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                submitSearchQuery(query)
                return true
            }

            override fun onQueryTextChange(query: String): Boolean {
                if (searchView.shouldIgnoreQueryChange) {
                    return false
                }
                handleSearchQueryChanged(query)
                return false
            }
        })
        if (viewModel.isSearchViewExpanded) {
            mb.searchItem.expandActionView()
        }
    }

    private fun submitSearchQuery(query: String) {
        debouncedSearchRunnable.cancel()
        viewModel.searchViewQuery = query
        hideSoftKeyboard()
        when (viewModel.destination) {
            ExplorerDestination.RECENTS, ExplorerDestination.FAVORITES ->
                updateVirtualFileListView()
            ExplorerDestination.TRASH ->
                updateTrashListUi(TrashManager.entriesLiveData.value.orEmpty())
            ExplorerDestination.HOME -> {
                if (query.isNotBlank()) {
                    AppLogStore.logActivity(
                        requireContext(),
                        "SEARCH",
                        "Submit=\"$query\" in HOME (${viewModel.currentPath.toUserFriendlyString()})"
                    )
                    viewModel.search(query)
                    applyDestinationUi()
                } else if (viewModel.searchState.isSearching) {
                    stopSearchAndRestoreImmediately()
                }
            }
            ExplorerDestination.DIRECTORY -> {
                if (query.isNotBlank()) {
                    AppLogStore.logActivity(
                        requireContext(),
                        "SEARCH",
                        "Submit=\"$query\" in ${viewModel.currentPath.toUserFriendlyString()}"
                    )
                    viewModel.search(query)
                } else if (viewModel.searchState.isSearching) {
                    stopSearchAndRestoreImmediately()
                }
            }
        }
    }

    private fun handleSearchQueryChanged(query: String) {
        viewModel.searchViewQuery = query
        when (viewModel.destination) {
            ExplorerDestination.RECENTS, ExplorerDestination.FAVORITES ->
                updateVirtualFileListView()
            ExplorerDestination.TRASH ->
                updateTrashListUi(TrashManager.entriesLiveData.value.orEmpty())
            else -> debouncedSearchRunnable()
        }
    }

    private fun collapseSearchView() {
        debouncedSearchRunnable.cancel()
        val mb = menuBinding
        if (mb != null && mb.searchItem.isActionViewExpanded) {
            mb.searchItem.collapseActionView()
        } else if (desktopChrome?.isSearchBarVisible == true) {
            desktopChrome?.closeSearch(notifyListener = true)
        } else if (viewModel.isSearchViewExpanded || viewModel.searchState.isSearching) {
            viewModel.isSearchViewExpanded = false
            viewModel.searchViewQuery = ""
            stopSearchAndRestoreImmediately()
            updateBackCallbackEnabled()
        }
        dualPaneHost?.onFragmentSearchCollapsed(paneId)
    }

    fun isSearchExpandedOrSearching(): Boolean = isSearchActive()

    private fun stopSearchAndRestoreImmediately() {
        val wasSearching = viewModel.searchState.isSearching
        isDesktopListLoadingEmpty = false
        isDesktopListFailedEmpty = false
        viewModel.stopSearching()
        when (viewModel.destination) {
            ExplorerDestination.HOME -> applyDestinationUi()
            ExplorerDestination.RECENTS, ExplorerDestination.FAVORITES ->
                updateVirtualFileListView()
            ExplorerDestination.TRASH ->
                updateTrashListUi(TrashManager.entriesLiveData.value.orEmpty())
            ExplorerDestination.DIRECTORY -> {
                if (wasSearching && viewModel.lastDirectoryPath == viewModel.currentPath) {
                    val cached = viewModel.lastDirectoryFiles
                    if (cached != null) {
                        val visible = filterDirectoryFiles(cached)
                        adapter.preserveOrder = false
                        adapter.showOpenLocation = false
                        adapter.showOpenInNewTab = isTabBarVisible
                        adapter.replaceListAndIsSearching(visible, false)
                        setChromeSubtitle(getSubtitle(visible))
                        updateDesktopStatusLeft(visible)
                        binding.emptyView.setText(R.string.file_list_empty)
                        binding.emptyView.isVisible = visible.isEmpty()
                        binding.progress.isVisible = false
                        binding.swipeRefreshLayout.isRefreshing = false
                        if (dualPaneHost?.dualPaneViewModel?.isCompareMode == true) {
                            pushCompareEntriesToHost()
                        }
                    }
                }
            }
        }
        updateDesktopColumnHeaders()
    }

    private fun isSearchActive(): Boolean =
        viewModel.isSearchViewExpanded ||
            (menuBinding?.searchItem?.isActionViewExpanded == true) ||
            (desktopChrome?.isSearchBarVisible == true) ||
            viewModel.searchState.isSearching

    private fun isImeVisible(): Boolean {
        val root = view ?: return false
        return ViewCompat.getRootWindowInsets(root)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
    }

    private fun hideSoftKeyboard() {
        val act = activity ?: return
        val root = view ?: return
        WindowInsetsControllerCompat(act.window, root).hide(WindowInsetsCompat.Type.ime())
        menuBinding?.searchItem?.actionView?.clearFocus()
    }

    override fun onPrepareOptionsMenu(menu: Menu) {
        super.onPrepareOptionsMenu(menu)

        updateViewSortMenuItems()
        updateSelectAllMenuItem()
        updateShowHiddenFilesMenuItem()
        updateDualPaneMenuItemVisibility()
    }

    private fun updateDualPaneMenuItemVisibility() {
        val mb = menuBinding ?: return
        val hasJobs = FileJobService.activeJobsLiveData.value.orEmpty().isNotEmpty()
        val widthDp = resources.configuration.screenWidthDp
        mb.dualPaneItem.isVisible = viewModel.pickOptions == null &&
            !hasJobs &&
            !viewModel.isSearchViewExpanded &&
            widthDp >= 340
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                if (isDesktopSplitLayout) {
                    dualPaneHost?.toggleDesktopSidebar()
                } else {
                    dualPaneHost?.openMobileDrawer()
                }
                true
            }
            R.id.action_transfers -> {
                dualPaneHost?.openTransfersDialog()
                true
            }
            R.id.action_dual_pane -> {
                dualPaneHost?.toggleDualPane()
                true
            }
            R.id.action_view_sort -> {
                showViewSortDialog()
                true
            }
            R.id.action_more_options -> {
                showMoreOptionsDialog()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun showViewSortDialog() {
        val currentView = viewModel.viewType
        val sortOptions = viewModel.sortOptions
        com.masticshell.android.files.ui.Md3ActionSheetDialog.builder(requireContext())
            .title(R.string.file_list_action_view_sort)
            .section(R.string.file_list_menu_view_section)
            .pills(
                com.masticshell.android.files.ui.Md3ActionSheetDialog.PillOption(
                    label = getString(R.string.file_list_action_view_list),
                    iconRes = R.drawable.ic_menu_view_list_24dp,
                    selected = currentView == FileViewType.LIST,
                    onSelect = { viewModel.viewType = FileViewType.LIST }
                ),
                com.masticshell.android.files.ui.Md3ActionSheetDialog.PillOption(
                    label = getString(R.string.file_list_action_view_grid),
                    iconRes = R.drawable.ic_pdf_grid_view_24dp,
                    selected = currentView == FileViewType.GRID,
                    onSelect = { viewModel.viewType = FileViewType.GRID }
                )
            )
            .section(R.string.file_list_menu_sort_section)
            .group {
                radio(
                    titleRes = R.string.file_list_action_sort_by_name,
                    checked = sortOptions.by == By.NAME,
                    onSelect = { viewModel.setSortBy(By.NAME) }
                )
                radio(
                    titleRes = R.string.file_list_action_sort_by_type,
                    checked = sortOptions.by == By.TYPE,
                    onSelect = { viewModel.setSortBy(By.TYPE) }
                )
                radio(
                    titleRes = R.string.file_list_action_sort_by_size,
                    checked = sortOptions.by == By.SIZE,
                    onSelect = { viewModel.setSortBy(By.SIZE) }
                )
                radio(
                    titleRes = R.string.file_list_action_sort_by_last_modified,
                    checked = sortOptions.by == By.LAST_MODIFIED,
                    onSelect = { viewModel.setSortBy(By.LAST_MODIFIED) }
                )
            }
            .section(R.string.file_list_menu_options_section)
            .group {
                toggle(
                    titleRes = R.string.file_list_action_sort_order_ascending,
                    checked = sortOptions.order == Order.ASCENDING,
                    onCheckedChange = { checked ->
                        viewModel.setSortOrder(if (checked) Order.ASCENDING else Order.DESCENDING)
                    }
                )
                toggle(
                    titleRes = R.string.file_list_action_sort_directories_first,
                    checked = sortOptions.isDirectoriesFirst,
                    onCheckedChange = { checked -> viewModel.setSortDirectoriesFirst(checked) }
                )
                toggle(
                    titleRes = R.string.file_list_action_view_sort_path_specific,
                    checked = viewModel.isViewSortPathSpecific,
                    onCheckedChange = { checked -> viewModel.isViewSortPathSpecific = checked }
                )
            }
            .show()
    }

    private fun showMoreOptionsDialog() {
        when (viewModel.destination) {
            ExplorerDestination.HOME -> {
                if (!viewModel.searchState.isSearching) {
                    showHomeMoreOptionsDialog()
                    return
                }
            }
            ExplorerDestination.RECENTS, ExplorerDestination.FAVORITES -> {
                showVirtualListMoreOptionsDialog()
                return
            }
            ExplorerDestination.TRASH -> {
                showTrashMoreOptionsDialog()
                return
            }
            ExplorerDestination.DIRECTORY -> {}
        }
        val pickOptions = viewModel.pickOptions
        val canSelectAll = pickOptions == null || pickOptions.allowMultiple
        val showHidden = Settings.FILE_LIST_SHOW_HIDDEN_FILES.valueCompat
        val isDesktopCompactToolbar = isDesktopSplitLayout &&
            DesktopInteractionLogic.computeDesktopToolbarMode(
                paneWidthDp = computeEstimatedDesktopPaneWidthDp(dualPaneHost?.isDesktopSidebarOpen() ?: true),
                isSidebarOpen = if (isPrimaryPane) (dualPaneHost?.isDesktopSidebarOpen() ?: true) else true,
                hasActiveTransfers = desktopChrome?.hasActiveTransfers == true
            ).let {
                it == DesktopInteractionLogic.DesktopToolbarMode.COMPACT ||
                    it == DesktopInteractionLogic.DesktopToolbarMode.ULTRA_COMPACT
            }
        val title = lastTitleText?.takeIf { it.isNotBlank() }
            ?: getString(R.string.menu_more_options)
        com.masticshell.android.files.ui.Md3ActionSheetDialog.builder(requireContext())
            .title(title)
            .subtitle(lastSubtitleText)
            .section(R.string.file_list_menu_navigation_section)
            .group {
                action(
                    titleRes = R.string.refresh,
                    iconRes = R.drawable.reset_icon_white_24dp,
                    onClick = { refresh() }
                )
                action(
                    titleRes = R.string.file_list_action_navigate_up,
                    iconRes = R.drawable.ic_pdf_arrow_up_24dp,
                    onClick = { navigateUp() }
                )
                action(
                    titleRes = R.string.file_list_action_navigate_to,
                    iconRes = R.drawable.directory_icon_white_24dp,
                    onClick = { showNavigateToPathDialog() }
                )
                action(
                    titleRes = R.string.file_list_action_new_task,
                    iconRes = R.drawable.ic_pdf_open_in_new_24dp,
                    onClick = { newTask() }
                )
                if (pickOptions == null) {
                    action(
                        titleRes = if (isDualPaneActive) R.string.dual_pane_exit else R.string.dual_pane_toggle_short,
                        iconRes = R.drawable.ic_dual_pane_24dp,
                        onClick = { dualPaneHost?.toggleDualPane() }
                    )
                }
                if ((!isDesktopSplitLayout && isDualPaneActive) || isDesktopCompactToolbar) {
                    action(
                        titleRes = R.string.file_list_action_view_sort,
                        iconRes = R.drawable.sort_icon_control_normal_24dp,
                        onClick = { showViewSortDialog() }
                    )
                }
            }
            .section(R.string.file_list_menu_selection_section)
            .group {
                if (canSelectAll) {
                    action(
                        titleRes = R.string.select_all,
                        iconRes = R.drawable.ic_pdf_select_all_24dp,
                        onClick = { selectAllFiles() }
                    )
                }
                toggle(
                    titleRes = R.string.file_list_action_show_hidden_files,
                    iconRes = R.drawable.ic_menu_visibility_24dp,
                    checked = showHidden,
                    onCheckedChange = { checked -> setShowHiddenFiles(checked) }
                )
            }
            .section(R.string.file_list_menu_folder_section)
            .group {
                if ((isDesktopSplitLayout || isDualPaneActive) && pickOptions == null &&
                    viewModel.destination == ExplorerDestination.DIRECTORY &&
                    !viewModel.currentPath.fileSystem.isReadOnly
                ) {
                    if (isDesktopCompactToolbar && viewModel.pasteState.files.isNotEmpty()) {
                        action(
                            titleRes = R.string.paste,
                            iconRes = R.drawable.paste_icon_control_normal_24dp,
                            onClick = { pasteFiles(viewModel.currentPath) }
                        )
                    }
                    action(
                        titleRes = R.string.desktop_context_new_folder,
                        iconRes = R.drawable.ic_create_new_folder_24dp,
                        onClick = { showCreateDirectoryDialog() }
                    )
                    action(
                        titleRes = R.string.desktop_context_new_file,
                        iconRes = R.drawable.add_icon_white_24dp,
                        onClick = { showCreateFileDialog() }
                    )
                }
                action(
                    titleRes = R.string.share,
                    iconRes = R.drawable.ic_pdf_share_24dp,
                    onClick = { share() }
                )
                action(
                    titleRes = R.string.file_list_action_copy_path,
                    iconRes = R.drawable.copy_icon_control_normal_24dp,
                    onClick = { copyPath() }
                )
                action(
                    titleRes = R.string.file_list_action_add_bookmark,
                    iconRes = R.drawable.ic_menu_bookmark_24dp,
                    onClick = { addBookmark() }
                )
                action(
                    titleRes = R.string.file_list_action_create_shortcut,
                    iconRes = R.drawable.add_icon_white_24dp,
                    onClick = { createShortcut() }
                )
                action(
                    titleRes = R.string.file_list_action_open_in_terminal,
                    iconRes = R.drawable.ic_menu_terminal_24dp,
                    onClick = { openInTerminal() }
                )
            }
            .show()
    }

    private fun showOverlayMoreOptionsDialog() {
        val files = viewModel.selectedFiles
        val pickOptions = viewModel.pickOptions
        val ctx = requireContext()
        val title = getString(R.string.file_list_select_title_format, files.size)
        com.masticshell.android.files.ui.Md3ActionSheetDialog.builder(ctx)
            .title(title)
            .group {
                if (pickOptions != null) {
                    if (pickOptions.allowMultiple) {
                        action(
                            titleRes = R.string.select_all,
                            iconRes = R.drawable.ic_pdf_select_all_24dp,
                            onClick = { selectAllFiles() }
                        )
                    }
                } else {
                    if (files.isNotEmpty() && (isDualPaneActive || isDesktopSplitLayout)) {
                        val allFav = FavoritesStore.areAllFavorites(ctx, files)
                        action(
                            titleRes = if (allFav) R.string.action_remove_favorite else R.string.action_add_favorite,
                            iconRes = if (allFav) R.drawable.ic_star_filled_control_normal_24dp else R.drawable.ic_star_outline_control_normal_24dp,
                            onClick = { toggleFavoritesForSelection(viewModel.selectedFiles) }
                        )
                    }
                    if (files.size == 1 && !files.single().path.fileSystem.isReadOnly) {
                        action(
                            titleRes = R.string.rename,
                            iconRes = R.drawable.edit_icon,
                            onClick = { viewModel.selectedFiles.singleOrNull()?.let { showRenameFileDialog(it) } }
                        )
                    }
                    if (files.all { it.isArchiveFile }) {
                        action(
                            titleRes = R.string.file_list_select_action_extract,
                            iconRes = R.drawable.extract_icon_control_normal_24dp,
                            onClick = { extractFiles(viewModel.selectedFiles) }
                        )
                    }
                    if (viewModel.destination == ExplorerDestination.DIRECTORY &&
                        !viewModel.currentPath.fileSystem.isReadOnly
                    ) {
                        action(
                            titleRes = R.string.file_list_select_action_archive,
                            iconRes = R.drawable.file_icon_white_24dp,
                            onClick = { showCreateArchiveDialog(viewModel.selectedFiles) }
                        )
                    }
                    action(
                        titleRes = R.string.share,
                        iconRes = R.drawable.ic_pdf_share_24dp,
                        onClick = { shareFiles(viewModel.selectedFiles) }
                    )
                    if (files.size == 1) {
                        action(
                            titleRes = R.string.file_item_action_properties,
                            iconRes = R.drawable.about_icon_white_24dp,
                            onClick = { viewModel.selectedFiles.singleOrNull()?.let { showPropertiesDialog(it) } }
                        )
                    }
                    action(
                        titleRes = R.string.select_all,
                        iconRes = R.drawable.ic_pdf_select_all_24dp,
                        onClick = { selectAllFiles() }
                    )
                }
            }
            .show()
    }

    private fun showDesktopSelectionMoreOptionsDialog() {
        val files = viewModel.selectedFiles
        if (files.isEmpty()) {
            showMoreOptionsDialog()
            return
        }
        val ctx = requireContext()
        val anyReadOnly = files.any { it.path.fileSystem.isReadOnly }
        val allArchivePaths = files.all { it.path.isArchivePath }
        val allFavorites = FavoritesStore.areAllFavorites(ctx, files)
        val writableDir = viewModel.destination == ExplorerDestination.DIRECTORY &&
            viewModel.hasTrail && !viewModel.currentPath.fileSystem.isReadOnly
        val hasPaste = viewModel.pasteState.files.isNotEmpty()
        val title = getString(R.string.file_list_select_title_format, files.size)
        com.masticshell.android.files.ui.Md3ActionSheetDialog.builder(ctx)
            .title(title)
            .group {
                if (!anyReadOnly) {
                    action(
                        titleRes = R.string.cut,
                        iconRes = R.drawable.cut_icon_control_normal_24dp,
                        onClick = { cutFiles(viewModel.selectedFiles) }
                    )
                }
                action(
                    titleRes = if (allArchivePaths) R.string.file_list_select_action_extract else R.string.copy,
                    iconRes = if (allArchivePaths) R.drawable.extract_icon_control_normal_24dp else R.drawable.copy_icon_control_normal_24dp,
                    onClick = { copyFiles(viewModel.selectedFiles) }
                )
                if (writableDir && hasPaste) {
                    action(
                        titleRes = R.string.paste,
                        iconRes = R.drawable.paste_icon_control_normal_24dp,
                        onClick = { pasteFiles(viewModel.currentPath) }
                    )
                }
                if (files.size == 1 && !anyReadOnly) {
                    action(
                        titleRes = R.string.rename,
                        iconRes = R.drawable.edit_icon,
                        onClick = { viewModel.selectedFiles.singleOrNull()?.let { showRenameFileDialog(it) } }
                    )
                }
                if (!anyReadOnly) {
                    action(
                        titleRes = R.string.delete,
                        iconRes = R.drawable.delete_icon_control_normal_24dp,
                        onClick = { confirmDeleteFiles(viewModel.selectedFiles) }
                    )
                }
            }
            .group {
                action(
                    titleRes = if (allFavorites) R.string.action_remove_favorite else R.string.action_add_favorite,
                    iconRes = if (allFavorites) R.drawable.ic_star_filled_control_normal_24dp else R.drawable.ic_star_outline_control_normal_24dp,
                    onClick = { toggleFavoritesForSelection(viewModel.selectedFiles) }
                )
                if (files.all { it.isArchiveFile } && !allArchivePaths) {
                    action(
                        titleRes = R.string.file_list_select_action_extract,
                        iconRes = R.drawable.extract_icon_control_normal_24dp,
                        onClick = { extractFiles(viewModel.selectedFiles) }
                    )
                }
                if (writableDir) {
                    action(
                        titleRes = R.string.file_list_select_action_archive,
                        iconRes = R.drawable.file_icon_white_24dp,
                        onClick = { showCreateArchiveDialog(viewModel.selectedFiles) }
                    )
                }
                action(
                    titleRes = R.string.share,
                    iconRes = R.drawable.ic_pdf_share_24dp,
                    onClick = { shareFiles(viewModel.selectedFiles) }
                )
                if (files.size == 1) {
                    action(
                        titleRes = R.string.file_item_action_properties,
                        iconRes = R.drawable.about_icon_white_24dp,
                        onClick = { viewModel.selectedFiles.singleOrNull()?.let { showPropertiesDialog(it) } }
                    )
                }
            }
            .group {
                action(
                    titleRes = R.string.select_all,
                    iconRes = R.drawable.ic_pdf_select_all_24dp,
                    onClick = { selectAllFiles() }
                )
                action(
                    titleRes = R.string.desktop_clear_selection,
                    iconRes = R.drawable.close_icon_control_normal_24dp,
                    onClick = { viewModel.clearSelectedFiles() }
                )
            }
            .show()
    }

    fun handleDesktopGenericMotionEvent(event: MotionEvent): Boolean {
        if (!isAdded || view == null || !this::binding.isInitialized || !this::layoutManager.isInitialized) {
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS -> {
                return when (event.actionButton) {
                    MotionEvent.BUTTON_BACK -> {
                        navigateHistoryBack()
                        true
                    }
                    MotionEvent.BUTTON_FORWARD -> {
                        navigateHistoryForward()
                        true
                    }
                    else -> false
                }
            }
            MotionEvent.ACTION_BUTTON_RELEASE -> {
                return event.actionButton == MotionEvent.BUTTON_BACK ||
                    event.actionButton == MotionEvent.BUTTON_FORWARD
            }
            else -> return false
        }
    }

    fun handleDesktopKeyEvent(event: KeyEvent): Boolean {
        if (!isAdded || view == null || !this::binding.isInitialized || !this::layoutManager.isInitialized) {
            return false
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (event.repeatCount > 0) return false
        val focused = activity?.currentFocus
        val isEditTextFocused = focused is EditText
        val isFocusInListOrRoot = focused == null ||
            focused === binding.recyclerView ||
            isDescendantOf(focused, binding.recyclerView)
        val hasCtrlOnly = event.hasModifiers(KeyEvent.META_CTRL_ON)
        val hasCtrlShift = event.hasModifiers(KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
        val hasAltOnly = event.hasModifiers(KeyEvent.META_ALT_ON)
        val hasShiftOnly = event.hasModifiers(KeyEvent.META_SHIFT_ON)
        val hasNoMods = event.hasNoModifiers()

        val action: DesktopInteractionLogic.ExplorerShortcutAction = when {
            event.keyCode == KeyEvent.KEYCODE_ESCAPE && hasNoMods ->
                DesktopInteractionLogic.ExplorerShortcutAction.ESCAPE
            event.keyCode == KeyEvent.KEYCODE_L && hasCtrlOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.EDIT_PATH
            event.keyCode == KeyEvent.KEYCODE_F && hasCtrlOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.SEARCH
            (event.keyCode == KeyEvent.KEYCODE_F9 && hasNoMods) ||
                (event.keyCode == KeyEvent.KEYCODE_B && hasCtrlOnly) ->
                DesktopInteractionLogic.ExplorerShortcutAction.TOGGLE_SIDEBAR
            event.keyCode == KeyEvent.KEYCODE_T && hasCtrlOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.NEW_TAB
            event.keyCode == KeyEvent.KEYCODE_W && hasCtrlOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.CLOSE_TAB
            event.keyCode == KeyEvent.KEYCODE_TAB && hasCtrlOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.NEXT_TAB
            event.keyCode == KeyEvent.KEYCODE_TAB && hasCtrlShift ->
                DesktopInteractionLogic.ExplorerShortcutAction.PREV_TAB
            event.keyCode == KeyEvent.KEYCODE_N && hasCtrlShift ->
                DesktopInteractionLogic.ExplorerShortcutAction.NEW_FOLDER
            event.keyCode == KeyEvent.KEYCODE_A && hasCtrlOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.SELECT_ALL
            event.keyCode == KeyEvent.KEYCODE_C && hasCtrlOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.COPY
            event.keyCode == KeyEvent.KEYCODE_X && hasCtrlOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.CUT
            event.keyCode == KeyEvent.KEYCODE_V && hasCtrlOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.PASTE
            event.keyCode == KeyEvent.KEYCODE_R && hasCtrlOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.REFRESH
            event.keyCode == KeyEvent.KEYCODE_F5 && hasNoMods ->
                DesktopInteractionLogic.ExplorerShortcutAction.REFRESH
            event.keyCode == KeyEvent.KEYCODE_H && hasCtrlOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.TOGGLE_HIDDEN
            event.keyCode == KeyEvent.KEYCODE_F2 && hasNoMods ->
                DesktopInteractionLogic.ExplorerShortcutAction.RENAME
            event.keyCode == KeyEvent.KEYCODE_FORWARD_DEL && hasShiftOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.PERMANENT_DELETE
            event.keyCode == KeyEvent.KEYCODE_FORWARD_DEL && hasNoMods ->
                DesktopInteractionLogic.ExplorerShortcutAction.TRASH_OR_DELETE
            event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && hasAltOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.HISTORY_BACK
            event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && hasAltOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.HISTORY_FORWARD
            event.keyCode == KeyEvent.KEYCODE_DPAD_UP && hasAltOnly ->
                DesktopInteractionLogic.ExplorerShortcutAction.NAVIGATE_UP
            (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                hasNoMods ->
                DesktopInteractionLogic.ExplorerShortcutAction.OPEN_SELECTED
            else -> return false
        }

        val selected = viewModel.selectedFiles
        val pick = viewModel.pickOptions
        val ctx = DesktopInteractionLogic.ShortcutContext(
            destination = viewModel.destination,
            isPickMode = pick != null,
            allowPickMultiple = pick?.allowMultiple == true,
            isCurrentDirReadOnly = viewModel.hasTrail && viewModel.currentPath.fileSystem.isReadOnly,
            selectedCount = selected.size,
            anySelectedReadOnly = selected.any { it.path.fileSystem.isReadOnly },
            hasPasteFiles = viewModel.pasteState.files.isNotEmpty(),
            tabCount = viewModel.tabsLiveData.value?.size ?: 1,
            isTabsVisible = isTabBarVisible,
            isTextFieldFocused = isEditTextFocused,
            isFocusInListOrRoot = isFocusInListOrRoot
        )
        if (!DesktopInteractionLogic.isShortcutAllowed(action, ctx)) {
            return false
        }
        return executeDesktopShortcut(action)
    }

    private fun executeDesktopShortcut(action: DesktopInteractionLogic.ExplorerShortcutAction): Boolean {
        val selected = viewModel.selectedFiles
        return when (action) {
            DesktopInteractionLogic.ExplorerShortcutAction.ESCAPE -> {
                when {
                    desktopChrome?.isPathEditActive == true -> {
                        desktopChrome?.exitPathEditMode()
                        updateBackCallbackEnabled()
                        true
                    }
                    selected.isNotEmpty() -> {
                        viewModel.clearSelectedFiles()
                        true
                    }
                    isSearchActive() -> {
                        collapseSearchView()
                        true
                    }
                    else -> false
                }
            }
            DesktopInteractionLogic.ExplorerShortcutAction.EDIT_PATH -> {
                if (desktopChrome != null) {
                    openDesktopPathEditor()
                } else {
                    showNavigateToPathDialog()
                }
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.SEARCH -> {
                if (desktopChrome != null) {
                    openDesktopSearch(viewModel.searchViewQuery)
                } else {
                    menuBinding?.searchItem?.expandActionView()
                }
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.TOGGLE_SIDEBAR -> {
                if (isDesktopSplitLayout) {
                    dualPaneHost?.toggleDesktopSidebar()
                    true
                } else {
                    val host = dualPaneHost ?: return false
                    if (host.isMobileDrawerOpen()) {
                        host.closeMobileDrawer()
                    } else {
                        host.openMobileDrawer()
                    }
                    true
                }
            }
            DesktopInteractionLogic.ExplorerShortcutAction.NEW_TAB -> {
                openNewHomeTab()
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.CLOSE_TAB -> {
                onTabClosed(viewModel.activeTabIndex)
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.NEXT_TAB -> {
                val count = viewModel.tabsLiveData.value?.size ?: 1
                if (count > 1) onTabSelected((viewModel.activeTabIndex + 1) % count)
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.PREV_TAB -> {
                val count = viewModel.tabsLiveData.value?.size ?: 1
                if (count > 1) onTabSelected((viewModel.activeTabIndex - 1 + count) % count)
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.SELECT_ALL -> {
                selectAllFiles()
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.COPY -> {
                copyFiles(selected)
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.CUT -> {
                cutFiles(selected)
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.PASTE -> {
                pasteFiles(currentPath)
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.RENAME -> {
                selected.singleOrNull()?.let { showRenameFileDialog(it) }
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.TRASH_OR_DELETE -> {
                confirmDeleteFiles(selected)
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.PERMANENT_DELETE -> {
                ConfirmDeleteFilesDialogFragment.show(selected, this)
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.NEW_FOLDER -> {
                showCreateDirectoryDialog()
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.REFRESH -> {
                refresh()
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.TOGGLE_HIDDEN -> {
                setShowHiddenFiles(!Settings.FILE_LIST_SHOW_HIDDEN_FILES.valueCompat)
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.HISTORY_BACK -> {
                navigateHistoryBack()
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.HISTORY_FORWARD -> {
                navigateHistoryForward()
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.NAVIGATE_UP -> {
                navigateUp()
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.OPEN_SELECTED -> {
                val item = selected.singleOrNull() ?: return false
                viewModel.clearSelectedFiles()
                openFile(item)
                true
            }
            DesktopInteractionLogic.ExplorerShortcutAction.TOGGLE_DUAL_PANE,
            DesktopInteractionLogic.ExplorerShortcutAction.SWITCH_ACTIVE_PANE,
            DesktopInteractionLogic.ExplorerShortcutAction.COPY_TO_OTHER_PANE,
            DesktopInteractionLogic.ExplorerShortcutAction.MOVE_TO_OTHER_PANE,
            DesktopInteractionLogic.ExplorerShortcutAction.SWAP_PANES,
            DesktopInteractionLogic.ExplorerShortcutAction.MIRROR_PANE,
            DesktopInteractionLogic.ExplorerShortcutAction.COMPARE_PANES -> false
        }
    }

    fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (!isAdded || view == null || !this::binding.isInitialized ||
            !this::bottomActionMode.isInitialized
        ) {
            return false
        }
        if (activity?.currentFocus is EditText) return false
        if (bottomActionMode.isActive) {
            val menu = bottomActionMode.menu
            menu.setQwertyMode(
                KeyCharacterMap.load(event.deviceId).keyboardType != KeyCharacterMap.NUMERIC
            )
            if (menu.performShortcut(keyCode, event, 0)) {
                return true
            }
        }
        val activeOverlay = overlayActionMode
        if (activeOverlay != null && activeOverlay.isActive) {
            val menu = activeOverlay.menu
            menu.setQwertyMode(
                KeyCharacterMap.load(event.deviceId).keyboardType != KeyCharacterMap.NUMERIC
            )
            if (menu.performShortcut(keyCode, event, 0)) {
                return true
            }
        }
        return false
    }

    private fun onPersistentDrawerOpenChanged(open: Boolean) {
        hasSyncedInitialSidebarState = true
        desktopChrome?.setSidebarOpen(open)
        if (this::homeController.isInitialized) {
            homeController.setCollectionsVisible(!isDesktopSplitLayout || !open)
            val widthDp = computeEstimatedDesktopPaneWidthDp(open)
            homeController.updateDesktopMetrics(widthDp)
        }
        updateSpanCount(targetSidebarOpen = open)
        updateDesktopToolbarActions()
        updateNautilusPillCoexistence()
    }

    private fun onCurrentPathChanged(path: Path) {
        if (!viewModel.isNavigatingHistory) {
            pendingHistoryFailureToast = false
        }
        if (dualPaneHost?.dualPaneViewModel?.isCompareMode == true) {
            dualPaneHost?.dualPaneViewModel?.clearPaneCompareEntries(paneId)
        }
        updateOverlayToolbar()
        updateBottomToolbar()
        syncCurrentTabTitle()
        if (!viewModel.isSwitchingTab && !viewModel.isNavigatingHistory &&
            viewModel.destination == ExplorerDestination.DIRECTORY
        ) {
            viewModel.recordCurrentInHistory(
                title = computeTabTitle(ExplorerDestination.DIRECTORY, path),
                scrollStateToSaveOnPrevious = layoutManager.onSaveInstanceState()
            )
        }
        updateBackCallbackEnabled()
        updateDesktopChromeHeaderAndColumns()
        refreshDesktopVolumeSpace()
        if (!viewModel.isSwitchingTab && viewModel.destination == ExplorerDestination.DIRECTORY) {
            AppLogStore.logActivity(
                requireContext(),
                "DIR",
                "Opened folder: ${path.toUserFriendlyString()}"
            )
        }
        publishPaneSnapshotToHost()
    }

    private fun onSearchViewExpandedChanged(expanded: Boolean) {
        updateViewSortMenuItems()
        updateDualPaneMenuItemVisibility()
        updateBackCallbackEnabled()
        publishPaneSnapshotToHost()
    }

    private fun onFileListChanged(stateful: Stateful<List<FileItem>>) {
        val dest = viewModel.destination
        val isHomeSearching = dest == ExplorerDestination.HOME && viewModel.searchState.isSearching
        if (dest != ExplorerDestination.DIRECTORY && !isHomeSearching) {
            return
        }
        val files = stateful.value
        val isSearching = viewModel.searchState.isSearching
        if (stateful is Success && !isSearching && dest == ExplorerDestination.DIRECTORY && files != null) {
            viewModel.lastDirectoryPath = viewModel.currentPath
            viewModel.lastDirectoryFiles = files
        }
        val keepCachedUnfiltered = stateful is Loading && !isSearching && files == null &&
            dest == ExplorerDestination.DIRECTORY &&
            viewModel.lastDirectoryPath == viewModel.currentPath &&
            viewModel.lastDirectoryFiles != null
        if (keepCachedUnfiltered) {
            isDesktopListLoadingEmpty = false
            isDesktopListFailedEmpty = false
            val cachedVisible = filterDirectoryFiles(viewModel.lastDirectoryFiles!!)
            setChromeSubtitle(getSubtitle(cachedVisible))
            updateDesktopStatusLeft(cachedVisible)
            binding.progress.isVisible = false
            binding.errorText.isVisible = false
            binding.emptyView.setText(R.string.file_list_empty)
            binding.emptyView.isVisible = cachedVisible.isEmpty()
            adapter.preserveOrder = false
            adapter.showOpenLocation = false
            adapter.showOpenInNewTab = isTabBarVisible
            adapter.replaceListAndIsSearching(cachedVisible, false)
            return
        }
        val visibleFiles = files?.let { filterDirectoryFiles(it) }
        val hasFiles = !visibleFiles.isNullOrEmpty()
        isDesktopListLoadingEmpty = stateful is Loading && !hasFiles && !isSearching
        isDesktopListFailedEmpty = stateful is Failure && !hasFiles
        when {
            stateful is Failure -> {
                if (dualPaneHost?.dualPaneViewModel?.isCompareMode == true) {
                    dualPaneHost?.dualPaneViewModel?.clearPaneCompareEntries(paneId)
                }
                setChromeSubtitle(getString(R.string.error))
                updateDesktopStatusLeft(visibleFiles.orEmpty())
                if (pendingHistoryFailureToast) {
                    pendingHistoryFailureToast = false
                    showToast(R.string.desktop_history_target_unavailable)
                }
            }
            stateful is Loading && !isSearching -> {
                setChromeSubtitle(getString(R.string.loading))
                updateDesktopNautilusPill()
            }
            else -> {
                val safeFiles = visibleFiles.orEmpty()
                setChromeSubtitle(getSubtitle(safeFiles))
                updateDesktopStatusLeft(safeFiles)
            }
        }
        binding.swipeRefreshLayout.isRefreshing = stateful is Loading && (hasFiles || isSearching)
        binding.progress.fadeToVisibilityUnsafe(stateful is Loading && !(hasFiles || isSearching))
        binding.errorText.fadeToVisibilityUnsafe(stateful is Failure && !hasFiles)
        val throwable = (stateful as? Failure)?.throwable
        if (throwable != null) {
            throwable.printStackTrace()
            AppLogStore.logError(
                requireContext(),
                "DIR",
                "Failed listing ${viewModel.currentPath.toUserFriendlyString()}",
                throwable
            )
            val detail = throwable.localizedMessage?.takeIf { it.isNotBlank() }
                ?: throwable.javaClass.simpleName
            val error = getString(R.string.file_job_error_generic, detail)
            if (hasFiles) {
                showToast(error)
            } else {
                binding.errorText.text = error
            }
        }
        binding.emptyView.setText(R.string.file_list_empty)
        binding.emptyView.fadeToVisibilityUnsafe(stateful is Success && !hasFiles)
        if (files != null) {
            updateAdapterFileList()
        } else {
            // This resets animation as well.
            adapter.clear()
        }
        if (stateful is Success && dest == ExplorerDestination.DIRECTORY) {
            pendingHistoryFailureToast = false
            val highlight = pendingHighlightPath
            val histScroll = viewModel.pendingHistoryScrollState
            viewModel.pendingHistoryScrollState = null
            if (highlight != null) {
                val pos = adapter.findFilePosition(highlight)
                if (pos >= 0) {
                    pendingHighlightPath = null
                    binding.recyclerView.post {
                        if (!isAdded) return@post
                        val offset = (binding.recyclerView.height / 3).coerceAtLeast(0)
                        layoutManager.scrollToPositionWithOffset(pos, offset)
                        binding.recyclerView.post {
                            if (isAdded) {
                                adapter.triggerHighlight(highlight)
                            }
                        }
                    }
                } else {
                    pendingHighlightPath = null
                    (histScroll ?: viewModel.pendingState)?.let { layoutManager.onRestoreInstanceState(it) }
                }
            } else {
                (histScroll ?: viewModel.pendingState)?.let { layoutManager.onRestoreInstanceState(it) }
            }
        }
        publishPaneSnapshotToHost()
        if (stateful is Success && dualPaneHost?.dualPaneViewModel?.isCompareMode == true) {
            pushCompareEntriesToHost()
        }
    }

    private fun getSubtitle(files: List<FileItem>): String {
        val directoryCount = files.count { it.attributes.isDirectory }
        val fileCount = files.size - directoryCount
        val directoryCountText = if (directoryCount > 0) {
            getQuantityString(
                R.plurals.file_list_subtitle_directory_count_format, directoryCount, directoryCount
            )
        } else {
            null
        }
        val fileCountText = if (fileCount > 0) {
            getQuantityString(
                R.plurals.file_list_subtitle_file_count_format, fileCount, fileCount
            )
        } else {
            null
        }
        return when {
            !directoryCountText.isNullOrEmpty() && !fileCountText.isNullOrEmpty() ->
                (directoryCountText + getString(R.string.file_list_subtitle_separator)
                    + fileCountText)
            !directoryCountText.isNullOrEmpty() -> directoryCountText
            !fileCountText.isNullOrEmpty() -> fileCountText
            else -> getString(R.string.empty)
        }
    }

    private fun onViewTypeChanged(viewType: FileViewType) {
        updateSpanCount()
        adapter.viewType = viewType
        updateViewSortMenuItems()
        updateDesktopChromeHeaderAndColumns()
    }

    private fun updateSpanCount(
        targetSidebarOpen: Boolean = dualPaneHost?.isDesktopSidebarOpen() ?: true
    ) {
        val targetSpans = when (viewModel.viewType) {
            FileViewType.LIST -> 1
            FileViewType.GRID -> {
                if (isDesktopSplitLayout) {
                    val widthDp = computeEstimatedDesktopPaneWidthDp(targetSidebarOpen)
                    DesktopInteractionLogic.computeDesktopGridSpanCount(widthDp)
                } else {
                    val measuredPx = binding.recyclerView.width
                    val widthDp = if (measuredPx > 0) {
                        (measuredPx / resources.displayMetrics.density).roundToInt()
                    } else {
                        val screenDp = resources.configuration.screenWidthDp
                        val isSideBySide = isDualPaneActive &&
                            (resources.configuration.orientation ==
                                android.content.res.Configuration.ORIENTATION_LANDSCAPE ||
                                screenDp >= 600)
                        if (isSideBySide) {
                            ((screenDp - 60) / 2).coerceAtLeast(180)
                        } else {
                            screenDp
                        }
                    }
                    DesktopInteractionLogic.computePhoneGridSpanCount(widthDp)
                }
            }
        }
        if (layoutManager.spanCount != targetSpans) {
            binding.recyclerView.post {
                if (isAdded && layoutManager.spanCount != targetSpans) {
                    layoutManager.spanCount = targetSpans
                }
            }
        }
    }

    private fun onSortOptionsChanged(sortOptions: FileSortOptions) {
        adapter.sortOptions = sortOptions
        updateViewSortMenuItems()
        updateDesktopColumnHeaders()
    }

    private fun onViewSortPathSpecificChanged(pathSpecific: Boolean) {
        updateViewSortMenuItems()
    }

    private fun updateViewSortMenuItems() {
        val mb = menuBinding ?: return
        val dest = viewModel.destination
        val allowViewSort = dest == ExplorerDestination.DIRECTORY ||
            dest == ExplorerDestination.FAVORITES
        mb.viewSortItem.isVisible = allowViewSort && !viewModel.isSearchViewExpanded
    }

    private fun navigateUp() {
        collapseSearchView()
        if (!viewModel.navigateUpSafely(respectEntryPoint = false)) {
            if (viewModel.activeTabReturnToCaller) {
                requireActivity().finish()
            } else if (returnToPreviousDestinationIfSet()) {
                return
            } else if (viewModel.activeTabCanReturnHome || Settings.START_ON_HOME.valueCompat) {
                if (viewModel.syncHistoryBackIfMatches(ExplorerDestination.HOME, null)) {
                    navigateToDestinationWithoutHistoryPush(ExplorerDestination.HOME)
                } else {
                    navigateToHome()
                }
            }
        }
    }

    private fun showNavigateToPathDialog() {
        NavigateToPathDialogFragment.show(currentPath, this)
    }

    private fun newTask() {
        openInNewTask(currentPath)
    }

    private fun refresh() {
        reloadCurrentDestination(showSpinner = true)
    }

    private fun setShowHiddenFiles(showHiddenFiles: Boolean) {
        Settings.FILE_LIST_SHOW_HIDDEN_FILES.putValue(showHiddenFiles)
    }

    private fun onShowHiddenFilesChanged(showHiddenFiles: Boolean) {
        if (viewModel.destination == ExplorerDestination.DIRECTORY ||
            (viewModel.destination == ExplorerDestination.HOME && viewModel.searchState.isSearching)
        ) {
            updateAdapterFileList()
        }
        updateShowHiddenFilesMenuItem()
    }

    private fun filterDirectoryFiles(rawFiles: List<FileItem>): List<FileItem> {
        var files = rawFiles
        if (optimisticallyHiddenPaths.isNotEmpty()) {
            files = files.filterNot { it.path in optimisticallyHiddenPaths }
        }
        if (!viewModel.searchState.isSearching && optimisticallyRestoredItems.isNotEmpty()) {
            val curDir = viewModel.currentPath
            val present = files.mapTo(HashSet(files.size)) { it.path }
            val extra = optimisticallyRestoredItems.values.filter {
                it.path !in present && it.path !in optimisticallyHiddenPaths && it.path.parent == curDir
            }
            if (extra.isNotEmpty()) {
                files = files + extra
            }
        }
        val insideTrash = TrashManager.isInsideTrash(viewModel.currentPath.toString())
        if (!insideTrash) {
            files = files.filterNot { TrashManager.isTrashDirectory(it) }
        }
        if (!Settings.FILE_LIST_SHOW_HIDDEN_FILES.valueCompat) {
            files = files.filterNot { it.isHidden }
        }
        return files
    }

    private fun updateAdapterFileList() {
        val raw = viewModel.fileListStateful.value ?: return
        val files = filterDirectoryFiles(raw)
        adapter.preserveOrder = false
        adapter.showOpenLocation = false
        adapter.showOpenInNewTab = isTabBarVisible
        adapter.replaceListAndIsSearching(files, viewModel.searchState.isSearching)
        setChromeSubtitle(getSubtitle(files))
        updateDesktopStatusLeft(files)
        binding.emptyView.isVisible = files.isEmpty() && !binding.progress.isVisible
        if (dualPaneHost?.dualPaneViewModel?.isCompareMode == true &&
            viewModel.destination == ExplorerDestination.DIRECTORY &&
            !viewModel.searchState.isSearching
        ) {
            pushCompareEntriesToHost()
        }
    }

    private fun updateShowHiddenFilesMenuItem() {
        // Rendered dynamically inside Md3ActionSheetDialog.
    }

    private fun share() {
        shareFile(currentPath, MimeType.DIRECTORY)
    }

    private fun copyPath() {
        copyPath(currentPath)
    }

    private fun openInTerminal() {
        val path = currentPath
        if (path.isLinuxPath) {
            Terminal.open(path.toFile().path, requireContext())
        } else {
            // TODO
        }
    }

    override fun navigateTo(path: Path) {
        collapseSearchView()
        viewModel.clearSelectedFiles()
        val wasNonDirectory = viewModel.destination != ExplorerDestination.DIRECTORY
        if (wasNonDirectory) {
            viewModel.resetTo(path)
            val entryIdx = viewModel.currentTrailData?.currentIndex ?: -1
            viewModel.setDestination(
                ExplorerDestination.DIRECTORY,
                canReturnHomeOnBack = true,
                entryTrailIndex = entryIdx
            )
        } else {
            val state = layoutManager.onSaveInstanceState()
            viewModel.navigateTo(state, path)
        }
        syncCurrentTabTitle()
    }

    override fun copyPath(path: Path) {
        clipboardManager.copyText(path.toUserFriendlyString(), requireContext())
    }

    override fun openInNewTask(path: Path) {
        val intent = FileListActivity.createViewIntent(path)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        startActivitySafe(intent)
    }

    private fun onPickOptionsChanged(pickOptions: PickOptions?) {
        val title = if (pickOptions == null) {
            getString(R.string.file_list_title)
        } else {
            val count = if (pickOptions.allowMultiple) Int.MAX_VALUE else 1
            when (pickOptions.mode) {
                PickOptions.Mode.OPEN_FILE ->
                    getQuantityString(R.plurals.file_list_title_open_file, count)
                PickOptions.Mode.CREATE_FILE -> getString(R.string.file_list_title_create_file)
                PickOptions.Mode.OPEN_DIRECTORY ->
                    getQuantityString(R.plurals.file_list_title_open_directory, count)
            }
        }
        requireActivity().title = title
        updateSelectAllMenuItem()
        updateDualPaneMenuItemVisibility()
        updateOverlayToolbar()
        updateBottomToolbar()
        adapter.pickOptions = pickOptions
        updateTabBarVisibility()
        applyDestinationUi()
    }

    private fun updateSelectAllMenuItem() {
        // Rendered dynamically inside Md3ActionSheetDialog.
    }

    private fun pickFiles(files: FileItemSet) {
        pickPaths(files.mapTo(linkedSetOf()) { it.path })
    }

    private fun pickPaths(paths: LinkedHashSet<Path>) {
        val intent = Intent().apply {
            val pickOptions = viewModel.pickOptions!!
            if (paths.size == 1) {
                val path = paths.single()
                data = path.fileProviderUri
                extraPath = path
            } else {
                val mimeTypes = pickOptions.mimeTypes.map { it.value }
                val items = paths.map { ClipData.Item(it.fileProviderUri) }
                clipData = ClipData::class.create(null, mimeTypes, items)
                extraPathList = paths.toList()
            }
            var flags =
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            if (!pickOptions.readOnly) {
                flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            }
            if (pickOptions.mode == PickOptions.Mode.OPEN_DIRECTORY) {
                flags = flags or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            }
            addFlags(flags)
        }
        requireActivity().run {
            setResult(Activity.RESULT_OK, intent)
            finish()
        }
    }

    private fun onSelectedFilesChanged(files: FileItemSet) {
        updateOverlayToolbar()
        adapter.replaceSelectedFiles(files)
        updateDesktopToolbarActions()
        updateDesktopStatusLeftFromCurrentView()
        publishPaneSnapshotToHost()
        updateBackCallbackEnabled()
    }

    private fun updateOverlayToolbar() {
        val files = viewModel.selectedFiles
        val pickOptions = viewModel.pickOptions
        if (isDesktopSplitLayout) {
            val allFavorites = files.isNotEmpty() && pickOptions == null &&
                FavoritesStore.areAllFavorites(requireContext(), files)
            desktopChrome?.updateSelectionBar(files, pickOptions, allFavorites)
            return
        }
        // In Phone Dual-Panel, FileListActivity renders the unified contextual selection bar (BLK-2).
        if (isDualPaneActive) {
            val activeOverlay = overlayActionMode
            if (activeOverlay != null && activeOverlay.isActive) {
                activeOverlay.finish()
            }
            return
        }
        val activeOverlay = overlayActionMode ?: return
        if (files.isEmpty()) {
            if (activeOverlay.isActive) {
                activeOverlay.finish()
            }
            return
        }
        if (pickOptions != null) {
            activeOverlay.title = getString(R.string.file_list_select_title_format, files.size)
            activeOverlay.setMenuResource(R.menu.file_list_pick)
            val menu = activeOverlay.menu
            val isOpen = when (pickOptions.mode) {
                PickOptions.Mode.OPEN_FILE, PickOptions.Mode.OPEN_DIRECTORY -> true
                PickOptions.Mode.CREATE_FILE -> false
            }
            menu.findItem(R.id.action_open).isVisible = isOpen
            menu.findItem(R.id.action_create).isVisible = !isOpen
            menu.findItem(R.id.action_more_options).isVisible = pickOptions.allowMultiple
        } else {
            activeOverlay.title = getString(R.string.file_list_select_title_format, files.size)
            activeOverlay.setMenuResource(R.menu.file_list_select)
            val menu = activeOverlay.menu
            val allFavorites = FavoritesStore.areAllFavorites(requireContext(), files)
            menu.findItem(R.id.action_favorite)?.apply {
                setIcon(
                    if (allFavorites) {
                        R.drawable.ic_star_filled_control_normal_24dp
                    } else {
                        R.drawable.ic_star_outline_control_normal_24dp
                    }
                )
                setTitle(
                    if (allFavorites) {
                        R.string.action_remove_favorite
                    } else {
                        R.string.action_add_favorite
                    }
                )
            }
            val isAnyFileReadOnly = files.any { it.path.fileSystem.isReadOnly }
            menu.findItem(R.id.action_cut).isVisible = !isAnyFileReadOnly
            val areAllFilesArchivePaths = files.all { it.path.isArchivePath }
            menu.findItem(R.id.action_copy)
                .setIcon(
                    if (areAllFilesArchivePaths) {
                        R.drawable.extract_icon_control_normal_24dp
                    } else {
                        R.drawable.copy_icon_control_normal_24dp
                    }
                )
                .setTitle(
                    if (areAllFilesArchivePaths) {
                        R.string.file_list_select_action_extract
                    } else {
                        R.string.copy
                    }
                )
            menu.findItem(R.id.action_delete).isVisible = !isAnyFileReadOnly
        }
        if (!activeOverlay.isActive) {
            binding.appBarLayout?.let { appBar ->
                appBar.setExpanded(true)
                appBarExpandHackListener?.let { appBar.removeOnOffsetChangedListener(it) }
                val hackListener = AppBarLayoutExpandHackListener(binding.recyclerView)
                appBarExpandHackListener = hackListener
                appBar.addOnOffsetChangedListener(hackListener)
            }
            activeOverlay.start(object : ToolbarActionMode.Callback {
                override fun onToolbarActionModeMenuItemClicked(
                    toolbarActionMode: ToolbarActionMode,
                    item: MenuItem
                ): Boolean = onOverlayActionModeMenuItemClicked(item)

                override fun onToolbarActionModeFinished(toolbarActionMode: ToolbarActionMode) {
                    onOverlayActionModeFinished()
                }
            })
        }
    }

    private fun onOverlayActionModeMenuItemClicked(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_open -> {
                pickFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_create -> {
                confirmReplaceFile(viewModel.selectedFiles.single())
                true
            }
            R.id.action_favorite -> {
                toggleFavoritesForSelection(viewModel.selectedFiles)
                true
            }
            R.id.action_cut -> {
                cutFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_copy -> {
                copyFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_delete -> {
                confirmDeleteFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_more_options -> {
                showOverlayMoreOptionsDialog()
                true
            }
            else -> false
        }

    private fun onOverlayActionModeFinished() {
        viewModel.clearSelectedFiles()
    }

    private fun confirmReplaceFile(file: FileItem, setFileName: Boolean = true) {
        if (setFileName) {
            val fileName = file.name
            binding.bottomCreateFileNameEdit.setText(fileName)
            binding.bottomCreateFileNameEdit.setSelection(
                0, fileName.asFileName().baseName.length
            )
        }
        ConfirmReplaceFileDialogFragment.show(file, this)
    }

    override fun replaceFile(file: FileItem) {
        pickFiles(fileItemSetOf(file))
    }

    private fun cutFiles(files: FileItemSet) {
        viewModel.addToPasteState(false, files)
        viewModel.selectFiles(files, false)
    }

    private fun copyFiles(files: FileItemSet) {
        viewModel.addToPasteState(true, files)
        viewModel.selectFiles(files, false)
    }

    private fun toggleFavoritesForSelection(files: FileItemSet) {
        if (files.isEmpty()) return
        val snapshot = files.toList()
        val added = FavoritesStore.toggleAll(requireContext().applicationContext, snapshot)
        AppLogStore.logActivity(
            requireContext(),
            "FAVORITES",
            "${if (added) "Added" else "Removed"} ${snapshot.size} favorite(s)",
            snapshot.joinToString("\n") { it.path.toUserFriendlyString() }
        )
        showToast(
            getQuantityString(
                if (added) R.plurals.favorites_added_count else R.plurals.favorites_removed_count,
                snapshot.size,
                snapshot.size
            )
        )
        viewModel.selectFiles(files, false)
    }

    private fun confirmDeleteFiles(files: FileItemSet) {
        val snapshot = files.toList()
        if (snapshot.isEmpty()) return
        val appCtx = requireContext().applicationContext
        val hostRef = dualPaneHost

        // Zero-I/O structural split on the UI thread; live exists()/canWrite() runs strictly on Dispatchers.IO.
        val trashCandidates = mutableListOf<FileItem>()
        val nonTrashable = fileItemSetOf()
        for (item in snapshot) {
            if (TrashManager.isTrashablePathFast(item.path)) {
                trashCandidates += item
            } else {
                nonTrashable += item
            }
        }

        if (trashCandidates.isEmpty()) {
            ConfirmDeleteFilesDialogFragment.show(nonTrashable, this)
            return
        }

        // Remember virtual-list membership so Undo restores items cleanly in exact lists.
        val prevRecentsPaths = viewModel.cachedRecents.mapTo(HashSet()) { it.path }
        val prevFavoritesPaths = viewModel.cachedFavorites.mapTo(HashSet()) { it.path }
        val originDest = viewModel.destination
        val originDirPath = viewModel.currentPath
        val wasSearching = viewModel.searchState.isSearching

        // Clear selection and remove local trash candidates from UI IMMEDIATELY (frame 1, 0 ms perceived latency).
        viewModel.clearSelectedFiles()
        val instantRemovePaths = HashSet<Path>(trashCandidates.size)
        for (item in trashCandidates) {
            instantRemovePaths.add(item.path)
            optimisticallyHiddenPaths.add(item.path)
            optimisticallyRestoredItems.remove(item.path)
        }
        applyOptimisticRemovalUi(instantRemovePaths)

        val trashRunner: (suspend () -> Unit) -> Unit = { block ->
            val dpVm = hostRef?.dualPaneViewModel
            if (dpVm != null) {
                dpVm.launchProtectedTrashOperation(block)
            } else {
                viewLifecycleOwner.lifecycleScope.launch { block() }
            }
        }
        trashRunner {
            val (missing, trashable, fallbackNonTrashable) = withContext(Dispatchers.IO) {
                val m = mutableListOf<FileItem>()
                val t = mutableListOf<FileItem>()
                val nt = mutableListOf<FileItem>()
                for (item in trashCandidates) {
                    if (item.path.isLinuxPath && !File(item.path.toString()).exists()) {
                        m += item
                    } else if (TrashManager.canTrash(item)) {
                        t += item
                    } else {
                        nt += item
                    }
                }
                Triple(m, t, nt)
            }

            if (missing.isNotEmpty()) {
                for (item in missing) optimisticallyHiddenPaths.remove(item.path)
                AppLogStore.logActivity(
                    appCtx,
                    "DELETE",
                    "Removed ${missing.size} stale missing item(s) from view",
                    missing.joinToString("\n") { it.path.toUserFriendlyString() }
                )
            }

            if (fallbackNonTrashable.isNotEmpty()) {
                for (item in fallbackNonTrashable) optimisticallyHiddenPaths.remove(item.path)
                if (isAdded && view != null) {
                    applyOptimisticRestoreUi(
                        items = fallbackNonTrashable,
                        prevRecentsPaths = prevRecentsPaths,
                        prevFavoritesPaths = prevFavoritesPaths,
                        originDest = originDest,
                        originDirPath = originDirPath,
                        wasSearching = wasSearching
                    )
                    val combinedNonTrash = fileItemSetOf().apply {
                        addAll(nonTrashable)
                        addAll(fallbackNonTrashable)
                    }
                    ConfirmDeleteFilesDialogFragment.show(combinedNonTrash, this)
                }
            }

            if (trashable.isNotEmpty()) {
                val result = TrashManager.moveToTrash(appCtx, trashable)
                for (item in trashable) {
                    optimisticallyHiddenPaths.remove(item.path)
                }
                val movedAbsPaths = result.moved.mapTo(HashSet(result.moved.size)) { it.originalPath }
                val movedOriginals = trashable.filter {
                    File(it.path.toString()).absolutePath in movedAbsPaths
                }
                val failedOriginals = withContext(Dispatchers.IO) {
                    trashable.filter {
                        val f = File(it.path.toString())
                        f.absolutePath !in movedAbsPaths && f.exists()
                    }
                }
                if (!isAdded || view == null) {
                    // Secondary pane was closed mid-operation: delegate Undo pill to PRIMARY / Activity!
                    if (result.moved.isNotEmpty()) {
                        val msg = if (result.moved.size == 1) {
                            appCtx.getString(R.string.trash_moved_single, result.moved[0].displayName)
                        } else {
                            appCtx.resources.getQuantityString(
                                R.plurals.trash_moved_multiple,
                                result.moved.size,
                                result.moved.size
                            )
                        }
                        hostRef?.showFallbackTrashUndo(msg, result.moved)
                    }
                    return@trashRunner
                }
                if (failedOriginals.isNotEmpty()) {
                    applyOptimisticRestoreUi(
                        items = failedOriginals,
                        prevRecentsPaths = prevRecentsPaths,
                        prevFavoritesPaths = prevFavoritesPaths,
                        originDest = originDest,
                        originDirPath = originDirPath,
                        wasSearching = wasSearching
                    )
                    AppLogStore.logError(
                        appCtx,
                        "DELETE",
                        "Failed to trash ${failedOriginals.size} item(s): " +
                            failedOriginals.joinToString(", ") { it.path.toString() }
                    )
                    showToast(R.string.file_delete_error_generic)
                } else if (result.failedNames.isNotEmpty()) {
                    showToast(R.string.file_delete_error_generic)
                }

                if (result.moved.isNotEmpty()) {
                    val msg = if (result.moved.size == 1) {
                        getString(R.string.trash_moved_single, result.moved[0].displayName)
                    } else {
                        getQuantityString(
                            R.plurals.trash_moved_multiple,
                            result.moved.size,
                            result.moved.size
                        )
                    }
                    updateUndoPillMargins()
                    trashUndoPillController.show(msg, result.moved) { undone ->
                        // Instant optimistic Undo on frame 1 (0 ms perceived latency).
                        for (item in movedOriginals) {
                            optimisticallyHiddenPaths.remove(item.path)
                            optimisticallyRestoredItems[item.path] = item
                        }
                        applyOptimisticRestoreUi(
                            items = movedOriginals,
                            prevRecentsPaths = prevRecentsPaths,
                            prevFavoritesPaths = prevFavoritesPaths,
                            originDest = originDest,
                            originDirPath = originDirPath,
                            wasSearching = wasSearching
                        )
                        viewLifecycleOwner.lifecycleScope.launch {
                            val restored = TrashManager.restore(appCtx, undone)
                            for (item in movedOriginals) {
                                optimisticallyRestoredItems.remove(item.path)
                            }
                            if (restored > 0) {
                                showToast(
                                    getQuantityString(
                                        R.plurals.trash_restored_format,
                                        restored,
                                        restored
                                    )
                                )
                            }
                            // For DIRECTORY reload silently from filesystem; for RECENTS/FAVORITES
                            // keep optimistic cache so slow MediaStore re-indexing never flickers items out.
                            if (viewModel.destination == ExplorerDestination.DIRECTORY ||
                                (viewModel.destination == ExplorerDestination.HOME &&
                                    viewModel.searchState.isSearching) ||
                                restored < undone.size
                            ) {
                                reloadCurrentDestination(showSpinner = false)
                            }
                        }
                    }
                }
            }
        }

        if (nonTrashable.isNotEmpty()) {
            ConfirmDeleteFilesDialogFragment.show(nonTrashable, this)
        }
    }

    fun showExternalTrashUndo(message: CharSequence, entries: List<TrashEntry>) {
        if (!isAdded || view == null || !this::trashUndoPillController.isInitialized || entries.isEmpty()) {
            return
        }
        val appCtx = requireContext().applicationContext
        updateUndoPillMargins()
        trashUndoPillController.show(message, entries) { undone ->
            viewLifecycleOwner.lifecycleScope.launch {
                val restored = TrashManager.restore(appCtx, undone)
                if (restored > 0 && isAdded) {
                    showToast(getQuantityString(R.plurals.trash_restored_format, restored, restored))
                    reloadCurrentDestination(showSpinner = false)
                }
            }
        }
    }

    private fun applyOptimisticRemovalUi(paths: Set<Path>) {
        if (paths.isEmpty()) return
        if (viewModel.cachedRecents.isNotEmpty()) {
            val updatedRecents = viewModel.cachedRecents.filterNot { it.path in paths }
            if (updatedRecents.size != viewModel.cachedRecents.size) {
                viewModel.cachedRecents = updatedRecents
                homeController.setRecents(updatedRecents)
            }
        }
        if (viewModel.cachedFavorites.isNotEmpty()) {
            val updatedFavs = viewModel.cachedFavorites.filterNot { it.path in paths }
            if (updatedFavs.size != viewModel.cachedFavorites.size) {
                viewModel.cachedFavorites = updatedFavs
            }
        }
        viewModel.lastDirectoryFiles?.let { cachedDir ->
            val updatedDir = cachedDir.filterNot { it.path in paths }
            if (updatedDir.size != cachedDir.size) {
                viewModel.lastDirectoryFiles = updatedDir
            }
        }
        val dest = viewModel.destination
        val showingAdapter = dest == ExplorerDestination.DIRECTORY ||
            dest == ExplorerDestination.RECENTS ||
            dest == ExplorerDestination.FAVORITES ||
            (dest == ExplorerDestination.HOME && viewModel.searchState.isSearching)
        if (showingAdapter) {
            val remaining = adapter.removeItemsByPaths(paths)
            setChromeSubtitle(getSubtitle(remaining))
            updateDesktopStatusLeft(remaining)
            binding.emptyView.isVisible = remaining.isEmpty() && !binding.progress.isVisible
            if (dualPaneHost?.dualPaneViewModel?.isCompareMode == true &&
                dest == ExplorerDestination.DIRECTORY &&
                !viewModel.searchState.isSearching
            ) {
                pushCompareEntriesToHost()
            }
        }
    }

    private fun applyOptimisticRestoreUi(
        items: List<FileItem>,
        prevRecentsPaths: Set<Path>,
        prevFavoritesPaths: Set<Path>,
        originDest: ExplorerDestination,
        originDirPath: Path,
        wasSearching: Boolean
    ) {
        if (items.isEmpty()) return
        val toRecents = items.filter { originDest == ExplorerDestination.RECENTS || it.path in prevRecentsPaths }
        if (toRecents.isNotEmpty()) {
            val existing = viewModel.cachedRecents.mapTo(HashSet()) { it.path }
            val add = toRecents.filter { it.path !in existing }
            if (add.isNotEmpty()) {
                val merged = (viewModel.cachedRecents + add)
                    .sortedByDescending { it.attributes.lastModifiedTime().toMillis() }
                viewModel.cachedRecents = merged
                homeController.setRecents(merged)
            }
        }
        val toFavorites = items.filter { originDest == ExplorerDestination.FAVORITES || it.path in prevFavoritesPaths }
        if (toFavorites.isNotEmpty()) {
            val existing = viewModel.cachedFavorites.mapTo(HashSet()) { it.path }
            val add = toFavorites.filter { it.path !in existing }
            if (add.isNotEmpty()) {
                viewModel.cachedFavorites = viewModel.cachedFavorites + add
            }
        }
        val cachedDirPath = viewModel.lastDirectoryPath
        val cachedDir = viewModel.lastDirectoryFiles
        if (cachedDirPath != null && cachedDir != null) {
            val existing = cachedDir.mapTo(HashSet()) { it.path }
            val add = items.filter { it.path.parent == cachedDirPath && it.path !in existing }
            if (add.isNotEmpty()) {
                viewModel.lastDirectoryFiles = cachedDir + add
            }
        }
        val curDest = viewModel.destination
        val itemsForCurrentView = when {
            curDest == ExplorerDestination.RECENTS -> {
                val q = if (viewModel.isSearchViewExpanded) viewModel.searchViewQuery.trim() else ""
                toRecents.filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
            }
            curDest == ExplorerDestination.FAVORITES -> {
                val q = if (viewModel.isSearchViewExpanded) viewModel.searchViewQuery.trim() else ""
                toFavorites.filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
            }
            curDest == ExplorerDestination.DIRECTORY && viewModel.searchState.isSearching && wasSearching ->
                items
            curDest == ExplorerDestination.DIRECTORY && !viewModel.searchState.isSearching -> {
                val curPath = viewModel.currentPath
                val showHidden = Settings.FILE_LIST_SHOW_HIDDEN_FILES.valueCompat
                items.filter {
                    (it.path.parent == curPath || (originDest == ExplorerDestination.DIRECTORY && curPath == originDirPath && it.path.parent == originDirPath)) &&
                        (showHidden || !it.isHidden)
                }
            }
            curDest == ExplorerDestination.HOME && viewModel.searchState.isSearching && wasSearching ->
                items
            else -> emptyList()
        }
        if (itemsForCurrentView.isNotEmpty()) {
            val nowList = adapter.insertItemsOptimistically(itemsForCurrentView)
            setChromeSubtitle(getSubtitle(nowList))
            updateDesktopStatusLeft(nowList)
            binding.emptyView.isVisible = nowList.isEmpty() && !binding.progress.isVisible
            if (dualPaneHost?.dualPaneViewModel?.isCompareMode == true &&
                curDest == ExplorerDestination.DIRECTORY &&
                !viewModel.searchState.isSearching
            ) {
                pushCompareEntriesToHost()
            }
        }
    }

    override fun deleteFiles(files: FileItemSet) {
        val paths = makePathListForJob(files)
        AppLogStore.logActivity(
            requireContext(),
            "DELETE",
            "Permanent delete job (${paths.size} item(s))",
            paths.joinToString("\n") { it.toUserFriendlyString() }
        )
        FileJobService.delete(paths, requireContext())
        applyOptimisticRemovalUi(paths.toHashSet())
        viewModel.selectFiles(files, false)
    }

    private fun extractFiles(files: FileItemSet) {
        copyFiles(files.mapTo(fileItemSetOf()) { it.createDummyArchiveRoot() })
        viewModel.selectFiles(files, false)
    }

    private fun showCreateArchiveDialog(files: FileItemSet) {
        CreateArchiveDialogFragment.show(files, this)
    }

    override fun archive(
        files: FileItemSet,
        name: String,
        format: Int,
        filter: Int,
        password: String?
    ) {
        val archiveFile = viewModel.currentPath.resolve(name)
        val sourcePaths = makePathListForJob(files)
        AppLogStore.logActivity(
            requireContext(),
            "ARCHIVE",
            "Create archive: ${archiveFile.toUserFriendlyString()} (${sourcePaths.size} item(s))",
            sourcePaths.joinToString("\n") { it.toUserFriendlyString() }
        )
        FileJobService.archive(
            sourcePaths, archiveFile, format, filter, password, requireContext()
        )
        viewModel.selectFiles(files, false)
    }

    private fun shareFiles(files: FileItemSet) {
        shareFiles(files.map { it.path }, files.map { it.mimeType })
        viewModel.selectFiles(files, false)
    }

    private fun selectAllFiles() {
        adapter.selectAllFiles()
    }

    private fun onPasteStateChanged(pasteState: PasteState) {
        updateBottomToolbar()
        updateDesktopToolbarActions()
    }

    private fun updateBottomToolbar() {
        val pickOptions = viewModel.pickOptions
        if (pickOptions != null) {
            bottomActionMode.setMenuResource(R.menu.file_list_pick_bottom)
            val menu = bottomActionMode.menu
            when (pickOptions.mode) {
                PickOptions.Mode.CREATE_FILE -> {
                    val isInDirectory = viewModel.destination == ExplorerDestination.DIRECTORY
                    val createMenuItem = menu.findItem(R.id.action_create)
                    menu.findItem(R.id.action_open).isVisible = false
                    if (!isInDirectory) {
                        bottomActionMode.title = getString(R.string.pick_choose_folder_hint)
                        binding.bottomCreateFileNameEdit.isVisible = false
                        createMenuItem.isVisible = false
                    } else {
                        bottomActionMode.title = null
                        binding.bottomCreateFileNameEdit.isVisible = true
                        binding.bottomCreateFileNameEdit.setOnEditorConfirmActionListener {
                            onBottomActionModeMenuItemClicked(createMenuItem)
                        }
                        if (!viewModel.isCreateFileNameEditInitialized) {
                            val fileName = pickOptions.fileName!!
                            binding.bottomCreateFileNameEdit.setText(fileName)
                            binding.bottomCreateFileNameEdit.setSelection(
                                0, fileName.asFileName().baseName.length
                            )
                            viewModel.isCreateFileNameEditInitialized = true
                        }
                        createMenuItem.isVisible = true
                    }
                }
                PickOptions.Mode.OPEN_DIRECTORY -> {
                    val isInDirectory = viewModel.destination == ExplorerDestination.DIRECTORY
                    val path = viewModel.currentPath
                    val navigationRoot = NavigationRootMapLiveData.valueCompat[path]
                    val name = navigationRoot?.getName(requireContext()) ?: path.name
                    bottomActionMode.title = if (isInDirectory) {
                        getString(R.string.file_list_open_current_directory_format, name)
                    } else {
                        getString(R.string.pick_choose_folder_hint)
                    }
                    binding.bottomCreateFileNameEdit.isVisible = false
                    menu.findItem(R.id.action_open).isVisible = isInDirectory
                    menu.findItem(R.id.action_create).isVisible = false
                }
                else -> {
                    if (bottomActionMode.isActive) {
                        bottomActionMode.finish()
                    }
                    return
                }
            }
        } else {
            // Suppress duplicate paste bars: Phone Dual-Panel uses Activity bar; Desktop shows on active pane only (MAJ-3).
            val suppressPasteBarForDual = isDualPaneActive && (!isDesktopSplitLayout || !isActivePane)
            val pasteState = viewModel.pasteState
            val files = pasteState.files
            if (files.isEmpty() || suppressPasteBarForDual) {
                if (bottomActionMode.isActive) {
                    suppressPasteClearOnFinish = suppressPasteBarForDual
                    try {
                        bottomActionMode.finish()
                    } finally {
                        suppressPasteClearOnFinish = false
                    }
                }
                return
            }
            val areAllFilesArchivePaths = files.all { it.path.isArchivePath }
            bottomActionMode.title = getString(
                if (pasteState.copy) {
                    if (areAllFilesArchivePaths) {
                        R.string.file_list_paste_extract_title_format
                    } else {
                        R.string.file_list_paste_copy_title_format
                    }
                } else {
                    R.string.file_list_paste_move_title_format
                }, files.size
            )
            binding.bottomCreateFileNameEdit.isVisible = false
            bottomActionMode.setMenuResource(R.menu.file_list_paste)
            val isCurrentPathReadOnly = viewModel.currentPath.fileSystem.isReadOnly
            bottomActionMode.menu.findItem(R.id.action_paste)
                .setTitle(
                    if (areAllFilesArchivePaths) R.string.file_list_paste_action_extract_here else R.string.paste
                )
                .isEnabled = viewModel.destination == ExplorerDestination.DIRECTORY &&
                !isCurrentPathReadOnly
        }
        if (!bottomActionMode.isActive) {
            bottomActionMode.start(object : ToolbarActionMode.Callback {
                override fun onToolbarNavigationIconClicked(toolbarActionMode: ToolbarActionMode) {
                    onBottomToolbarNavigationIconClicked()
                }

                override fun onToolbarActionModeMenuItemClicked(
                    toolbarActionMode: ToolbarActionMode,
                    item: MenuItem
                ): Boolean = onBottomActionModeMenuItemClicked(item)

                override fun onToolbarActionModeFinished(toolbarActionMode: ToolbarActionMode) {
                    onBottomActionModeFinished()
                }
            })
        }
    }

    private fun onBottomToolbarNavigationIconClicked() {
        val pickOptions = viewModel.pickOptions
        if (pickOptions != null) {
            requireActivity().finish()
        } else {
            bottomActionMode.finish()
        }
    }

    private fun onBottomActionModeMenuItemClicked(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_open -> {
                pickPaths(linkedSetOf(viewModel.currentPath))
                true
            }
            R.id.action_create -> {
                val fileName = binding.bottomCreateFileNameEdit.text.toString()
                if (fileName.isEmpty()) {
                    showToast(R.string.file_list_create_file_name_error_empty)
                } else if (fileName.asFileNameOrNull() == null) {
                    showToast(R.string.file_list_create_file_name_error_invalid)
                } else {
                    val file = getFileWithName(fileName)
                    if (file != null) {
                        confirmReplaceFile(file, false)
                    } else {
                        val path = viewModel.currentPath.resolve(fileName)
                        pickPaths(linkedSetOf(path))
                    }
                }
                true
            }
            R.id.action_paste -> {
                pasteFiles(currentPath)
                true
            }
            else -> false
        }

    private fun onBottomActionModeFinished() {
        val pickOptions = viewModel.pickOptions
        if (pickOptions == null && !suppressPasteClearOnFinish) {
            viewModel.clearPasteState()
        }
    }

    private fun pasteFiles(targetDirectory: Path) {
        val pasteState = viewModel.pasteState
        if (pasteState.files.isEmpty()) return
        val sourcePaths = makePathListForJob(pasteState.files)
        val isCopy = viewModel.pasteState.copy
        AppLogStore.logActivity(
            requireContext(),
            if (isCopy) "COPY" else "MOVE",
            "${if (isCopy) "Copy" else "Move"} ${sourcePaths.size} item(s) -> ${targetDirectory.toUserFriendlyString()}",
            sourcePaths.joinToString("\n") { it.toUserFriendlyString() }
        )
        if (isCopy) {
            FileJobService.copy(sourcePaths, targetDirectory, requireContext())
        } else {
            FileJobService.move(sourcePaths, targetDirectory, requireContext())
        }
        viewModel.clearPasteState()
    }

    private fun makePathListForJob(files: FileItemSet): List<Path> =
        files.map { it.path }.sortedBy { it.toUri() }

    private fun onFileNameEllipsizeChanged(fileNameEllipsize: TextUtils.TruncateAt) {
        adapter.nameEllipsize = fileNameEllipsize
    }

    override fun clearSelectedFiles() {
        viewModel.clearSelectedFiles()
    }

    override fun selectFile(file: FileItem, selected: Boolean) {
        viewModel.selectFile(file, selected)
    }

    override fun selectFiles(files: FileItemSet, selected: Boolean) {
        viewModel.selectFiles(files, selected)
    }

    override fun replaceSelectedFiles(files: FileItemSet) {
        viewModel.replaceSelectedFiles(files)
    }

    override fun openFile(file: FileItem) {
        val pickOptions = viewModel.pickOptions
        if (pickOptions != null) {
            if (file.attributes.isDirectory) {
                navigateTo(file.path)
            } else {
                when (pickOptions.mode) {
                    PickOptions.Mode.OPEN_FILE -> pickFiles(fileItemSetOf(file))
                    PickOptions.Mode.CREATE_FILE -> confirmReplaceFile(file)
                    PickOptions.Mode.OPEN_DIRECTORY -> {}
                }
            }
            return
        }
        if (file.mimeType.isApk) {
            openApk(file)
            return
        }
        if (file.isListable) {
            navigateTo(file.listablePath)
            return
        }
        openFileWithIntent(file, false)
    }

    private fun openApk(file: FileItem) {
        if (!file.isListable) {
            installApk(file)
            return
        }
        when (Settings.OPEN_APK_DEFAULT_ACTION.valueCompat) {
            OpenApkDefaultAction.INSTALL -> installApk(file)
            OpenApkDefaultAction.VIEW -> viewApk(file)
            OpenApkDefaultAction.ASK -> OpenApkDialogFragment.show(file, this)
        }
    }

    override fun installApk(file: FileItem) {
        val path = file.path
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if (!path.isArchivePath) path.fileProviderUri else null
        } else {
            // PackageInstaller only supports file URI before N.
            if (path.isLinuxPath) Uri.fromFile(path.toFile()) else null
        }
        if (uri != null) {
            startActivitySafe(uri.createInstallPackageIntent())
        } else {
            FileJobService.installApk(path, requireContext())
        }
    }

    override fun viewApk(file: FileItem) {
        navigateTo(file.listablePath)
    }

    override fun openFileWith(file: FileItem) {
        openFileWithIntent(file, true)
    }

    override fun toggleFavorite(file: FileItem) {
        val added = FavoritesStore.toggle(requireContext().applicationContext, file)
        AppLogStore.logActivity(
            requireContext(),
            "FAVORITES",
            "${if (added) "Added" else "Removed"} favorite: ${file.path.toUserFriendlyString()}"
        )
        showToast(if (added) R.string.favorite_added else R.string.favorite_removed)
    }

    override fun openInNewTab(file: FileItem) {
        if (!file.attributes.isDirectory) return
        if (viewModel.tabsLiveData.value.orEmpty().size >= FileListViewModel.MAX_TABS) {
            showToast(getString(R.string.tab_limit_reached, FileListViewModel.MAX_TABS))
            return
        }
        resetTransientTabUiState()
        val opened = viewModel.openNewTab(
            destination = ExplorerDestination.DIRECTORY,
            path = file.path,
            title = file.name,
            currentScrollState = layoutManager.onSaveInstanceState(),
            canReturnHome = false
        )
        if (!opened) {
            showToast(getString(R.string.tab_limit_reached, FileListViewModel.MAX_TABS))
        }
    }

    override fun openFileLocation(file: FileItem) {
        val parent = file.path.parent ?: return
        val originDest = viewModel.destination
        pendingHighlightPath = file.path
        AppLogStore.logActivity(
            requireContext(),
            "DIR",
            "Open containing folder: ${parent.toUserFriendlyString()} (highlight=${file.path.toUserFriendlyString()})"
        )
        collapseSearchView()
        viewModel.clearSelectedFiles()
        if (originDest == ExplorerDestination.RECENTS || originDest == ExplorerDestination.FAVORITES) {
            viewModel.resetTo(parent)
            val entryIdx = viewModel.currentTrailData?.currentIndex ?: -1
            viewModel.setDestination(
                ExplorerDestination.DIRECTORY,
                canReturnHomeOnBack = true,
                entryTrailIndex = entryIdx,
                returnDestination = originDest,
                returnToCallerOnBack = false
            )
            syncCurrentTabTitle()
        } else {
            navigateTo(parent)
        }
    }

    private fun openFileWithIntent(file: FileItem, withChooser: Boolean) {
        val ctx = requireContext()
        val path = file.path
        val mimeType = file.mimeType
        AppLogStore.logActivity(
            ctx,
            "OPEN",
            "Open file (${mimeType.value}${if (withChooser) ", chooser" else ""}): ${path.toUserFriendlyString()}"
        )
        if (path.isArchivePath) {
            FileJobService.open(path, mimeType, withChooser, ctx)
            return
        }
        val rule = if (withChooser) {
            DefaultAppRule.AlwaysAsk
        } else {
            DefaultAppsStore.resolveRule(ctx, mimeType, file.extension)
        }
        val useBuiltInPdf = mimeType == MimeType.PDF &&
            (rule == DefaultAppRule.BuiltIn ||
                (rule == DefaultAppRule.Default && Settings.USE_BUILT_IN_PDF_VIEWER.valueCompat))
        if (useBuiltInPdf) {
            com.masticshell.android.files.viewer.pdf.PdfViewerContract.launchOrFocus(
                activity = requireActivity(),
                uri = path.fileProviderUri,
                displayName = file.name,
                displayPath = path.toUserFriendlyString(),
                fileSize = file.attributes.size(),
                onLaunch = { startActivitySafe(it) }
            )
            return
        }
        val effectiveChooser = withChooser || rule == DefaultAppRule.AlwaysAsk
        val category = DefaultAppCategory.fromMimeAndExt(mimeType, file.extension)
        val isTextLike = category == DefaultAppCategory.TEXT ||
            TextFileFormatHelper.isEditableTextFileName(file.name)
        val intent = path.fileProviderUri.createViewIntent(mimeType)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            .apply {
                if (mimeType != MimeType.PDF) {
                    extraPath = path
                }
                maybeAddImageViewerActivityExtras(this, path, mimeType)
                when (rule) {
                    DefaultAppRule.BuiltIn -> {
                        when (category) {
                            DefaultAppCategory.IMAGES ->
                                setClass(ctx, ImageViewerActivity::class.java)
                            DefaultAppCategory.TEXT ->
                                setClass(ctx, TextEditorActivity::class.java)
                            else -> if (isTextLike) {
                                setClass(ctx, TextEditorActivity::class.java)
                            }
                        }
                    }
                    DefaultAppRule.Default -> {
                        if (!effectiveChooser && isTextLike) {
                            val resolved = try {
                                @Suppress("DEPRECATION")
                                ctx.packageManager.resolveActivity(
                                    this,
                                    PackageManager.MATCH_DEFAULT_ONLY
                                )?.activityInfo
                            } catch (_: Exception) {
                                null
                            }
                            if (resolved?.packageName == ctx.packageName &&
                                resolved.name == TextEditorActivity::class.java.name
                            ) {
                                setClass(ctx, TextEditorActivity::class.java)
                            }
                        }
                    }
                    is DefaultAppRule.ExternalApp -> {
                        if (DefaultAppsStore.isComponentInstalled(ctx, rule)) {
                            component = ComponentName(rule.packageName, rule.activityName)
                        }
                    }
                    else -> {}
                }
            }
            .let {
                if (effectiveChooser) {
                    it.withChooser(
                        EditFileActivity::class.createIntent()
                            .putArgs(EditFileActivity.Args(path, mimeType)),
                        OpenFileAsDialogActivity::class.createIntent()
                            .putArgs(OpenFileAsDialogFragment.Args(path))
                    )
                } else {
                    it
                }
            }
        if (!effectiveChooser &&
            intent.component?.className == TextEditorActivity::class.java.name
        ) {
            TextEditorContract.launchOrFocusIntent(
                activity = requireActivity(),
                intent = intent,
                onLaunch = { startActivitySafe(it) }
            )
            return
        }
        startActivitySafe(intent)
    }

    private fun maybeAddImageViewerActivityExtras(intent: Intent, path: Path, mimeType: MimeType) {
        if (!mimeType.isImage) {
            return
        }
        var paths = mutableListOf<Path>()
        // We need the ordered list from our adapter instead of the list from FileListLiveData.
        for (index in 0..<adapter.itemCount) {
            val file = adapter.getItem(index)
            val filePath = file.path
            if (file.mimeType.isImage || filePath == path) {
                paths.add(filePath)
            }
        }
        var position = paths.indexOf(path)
        if (position == -1) {
            return
        }
        // HACK: Don't send too many paths to avoid TransactionTooLargeException.
        if (paths.size > IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX) {
            val start = (position - IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX / 2)
                .coerceIn(0, paths.size - IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX)
            paths = paths.subList(start, start + IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX)
            position -= start
        }
        ImageViewerActivity.putExtras(intent, paths, position)
    }

    override fun cutFile(file: FileItem) {
        cutFiles(fileItemSetOf(file))
    }

    override fun copyFile(file: FileItem) {
        copyFiles(fileItemSetOf(file))
    }

    override fun confirmDeleteFile(file: FileItem) {
        confirmDeleteFiles(fileItemSetOf(file))
    }

    override fun showRenameFileDialog(file: FileItem) {
        RenameFileDialogFragment.show(file, this)
    }

    override fun hasFileWithName(name: String): Boolean = getFileWithName(name) != null

    private fun getFileWithName(name: String): FileItem? {
        val fileListData = viewModel.fileListStateful
        if (fileListData !is Success) {
            return null
        }
        return fileListData.value.find { it.name == name }
    }

    override fun renameFile(file: FileItem, newName: String) {
        AppLogStore.logActivity(
            requireContext(),
            "RENAME",
            "${file.path.toUserFriendlyString()} -> $newName"
        )
        FileJobService.rename(file.path, newName, requireContext())
        viewModel.selectFile(file, false)
    }

    override fun extractFile(file: FileItem) {
        copyFile(file.createDummyArchiveRoot())
    }

    override fun showCreateArchiveDialog(file: FileItem) {
        showCreateArchiveDialog(fileItemSetOf(file))
    }

    override fun shareFile(file: FileItem) {
        shareFile(file.path, file.mimeType)
    }

    private fun shareFile(path: Path, mimeType: MimeType) {
        shareFiles(listOf(path), listOf(mimeType))
    }

    private fun shareFiles(paths: List<Path>, mimeTypes: List<MimeType>) {
        val uris = paths.map { it.fileProviderUri }
        val intent = uris.createSendStreamIntent(mimeTypes)
            .withChooser()
        startActivitySafe(intent)
    }

    override fun copyPath(file: FileItem) {
        copyPath(file.path)
    }

    override fun addBookmark(file: FileItem) {
        addBookmark(file.path)
    }

    private fun addBookmark() {
        addBookmark(currentPath)
    }

    private fun addBookmark(path: Path) {
        BookmarkDirectories.add(BookmarkDirectory(null, path))
        showToast(R.string.file_add_bookmark_success)
    }

    override fun createShortcut(file: FileItem) {
        createShortcut(file.path, file.mimeType)
    }

    private fun createShortcut() {
        createShortcut(currentPath, MimeType.DIRECTORY)
    }

    private fun createShortcut(path: Path, mimeType: MimeType) {
        val context = requireContext()
        val isDirectory = mimeType == MimeType.DIRECTORY
        val shortcutInfo = ShortcutInfoCompat.Builder(context, path.toString())
            .setShortLabel(path.name)
            .setIntent(
                if (isDirectory) {
                    FileListActivity.createViewIntent(path)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                } else {
                    OpenFileActivity.createIntent(path, mimeType)
                }
            )
            .setIcon(
                IconCompat.createWithResource(
                    context, if (isDirectory) {
                        R.mipmap.directory_shortcut_icon
                    } else {
                        R.mipmap.file_shortcut_icon
                    }
                )
            )
            .build()
        ShortcutManagerCompat.requestPinShortcut(context, shortcutInfo, null)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            showToast(R.string.shortcut_created)
        }
    }

    override fun showPropertiesDialog(file: FileItem) {
        FilePropertiesDialogFragment.show(file, this)
    }

    private fun showCreateFileDialog() {
        CreateFileDialogFragment.show(this)
    }

    override fun createFile(name: String) {
        val path = currentPath.resolve(name)
        AppLogStore.logActivity(requireContext(), "CREATE", "Create file: ${path.toUserFriendlyString()}")
        FileJobService.create(path, false, requireContext())
    }

    private fun showCreateDirectoryDialog() {
        CreateDirectoryDialogFragment.show(this)
    }

    override fun createDirectory(name: String) {
        val path = currentPath.resolve(name)
        AppLogStore.logActivity(requireContext(), "CREATE", "Create folder: ${path.toUserFriendlyString()}")
        FileJobService.create(path, true, requireContext())
    }

    val currentPath: Path
        get() = viewModel.currentPath

    val currentDestination: ExplorerDestination
        get() = viewModel.destination

    val isPickMode: Boolean
        get() = viewModel.pickOptions != null

    fun toggleDesktopSidebar() {
        dualPaneHost?.toggleDesktopSidebar()
    }

    fun navigateToRoot(path: Path) {
        collapseSearchView()
        viewModel.clearSelectedFiles()
        viewModel.resetTo(path)
        val entryIdx = viewModel.currentTrailData?.currentIndex ?: -1
        viewModel.setDestination(
            ExplorerDestination.DIRECTORY,
            canReturnHomeOnBack = Settings.START_ON_HOME.valueCompat,
            entryTrailIndex = entryIdx,
            clearReturnDestination = true,
            returnToCallerOnBack = false
        )
        syncCurrentTabTitle()
    }

    fun navigateToHome() {
        collapseSearchView()
        viewModel.clearSelectedFiles()
        viewModel.setDestination(
            ExplorerDestination.HOME,
            canReturnHomeOnBack = false,
            entryTrailIndex = -1,
            clearReturnDestination = true,
            returnToCallerOnBack = false
        )
        syncCurrentTabTitle()
    }

    private fun navigateToRecents() {
        collapseSearchView()
        viewModel.clearSelectedFiles()
        viewModel.setDestination(
            ExplorerDestination.RECENTS,
            canReturnHomeOnBack = true,
            clearReturnDestination = true,
            returnToCallerOnBack = false
        )
        syncCurrentTabTitle()
    }

    fun navigateToFavorites() {
        if (viewModel.pickOptions != null) return
        collapseSearchView()
        viewModel.clearSelectedFiles()
        viewModel.setDestination(
            ExplorerDestination.FAVORITES,
            canReturnHomeOnBack = true,
            clearReturnDestination = true,
            returnToCallerOnBack = false
        )
        syncCurrentTabTitle()
    }

    fun navigateToTrash() {
        if (viewModel.pickOptions != null) return
        collapseSearchView()
        viewModel.clearSelectedFiles()
        viewModel.setDestination(
            ExplorerDestination.TRASH,
            canReturnHomeOnBack = true,
            clearReturnDestination = true,
            returnToCallerOnBack = false
        )
        syncCurrentTabTitle()
    }

    fun navigateToDefaultRoot() {
        navigateToRoot(Settings.FILE_LIST_DEFAULT_DIRECTORY.valueCompat)
    }

    fun observeCurrentPath(owner: LifecycleOwner, observer: (Path) -> Unit) {
        viewModel.currentPathLiveData.observe(owner, observer)
    }

    fun observeCurrentDestination(
        owner: LifecycleOwner,
        observer: (ExplorerDestination) -> Unit
    ) {
        viewModel.destinationLiveData.observe(owner, observer)
    }

    fun closeNavigationDrawer() {
        dualPaneHost?.closeMobileDrawer()
    }

    fun handleExternalIntent(intent: Intent) {
        if (intent.getBooleanExtra(FileListActivity.EXTRA_OPEN_TRANSFERS, false)) {
            FileJobsDialog.show(requireContext(), viewLifecycleOwner)
            return
        }
        val requestedDest = intent.getStringExtra(FileListActivity.EXTRA_DESTINATION)
            ?.let { runCatching { ExplorerDestination.valueOf(it) }.getOrNull() }
        when (requestedDest) {
            ExplorerDestination.HOME -> navigateToHome()
            ExplorerDestination.RECENTS -> navigateToRecents()
            ExplorerDestination.FAVORITES -> navigateToFavorites()
            ExplorerDestination.TRASH -> navigateToTrash()
            ExplorerDestination.DIRECTORY, null -> {
                val path = intent.extraPath
                if (path != null) {
                    pendingHighlightPath =
                        intent.getStringExtra(FileListActivity.EXTRA_HIGHLIGHT_PATH)
                            ?.let { runCatching { Paths.get(java.net.URI.create(it)) }.getOrNull() }
                    val returnToCaller =
                        intent.getBooleanExtra(FileListActivity.EXTRA_RETURN_TO_CALLER, false)
                    collapseSearchView()
                    viewModel.clearSelectedFiles()
                    viewModel.resetTo(path)
                    val entryIdx = viewModel.currentTrailData?.currentIndex ?: -1
                    viewModel.setDestination(
                        ExplorerDestination.DIRECTORY,
                        canReturnHomeOnBack = !returnToCaller && Settings.START_ON_HOME.valueCompat,
                        entryTrailIndex = entryIdx,
                        clearReturnDestination = true,
                        returnToCallerOnBack = returnToCaller
                    )
                    syncCurrentTabTitle()
                }
            }
        }
    }

    private fun onDestinationChanged(destination: ExplorerDestination) {
        if (!viewModel.isNavigatingHistory) {
            pendingHistoryFailureToast = false
        }
        if (destination != ExplorerDestination.DIRECTORY &&
            dualPaneHost?.dualPaneViewModel?.isCompareMode == true
        ) {
            dualPaneHost?.dualPaneViewModel?.clearPaneCompareEntries(paneId)
        }
        isDesktopListLoadingEmpty = false
        isDesktopListFailedEmpty = false
        adapter.resetMouseClickTracking()
        applyDestinationUi()
        updateBackCallbackEnabled()
        updateViewSortMenuItems()
        updateBottomToolbar()
        syncCurrentTabTitle()
        if (!viewModel.isSwitchingTab && !viewModel.isNavigatingHistory && viewModel.hasTrail) {
            viewModel.recordCurrentInHistory(
                title = computeTabTitle(destination, viewModel.currentPath),
                scrollStateToSaveOnPrevious = layoutManager.onSaveInstanceState()
            )
        }
        updateDesktopChromeHeaderAndColumns()
        refreshDesktopVolumeSpace()
        when (destination) {
            ExplorerDestination.HOME -> {
                homeController.refreshFolders()
                homeController.refreshStorages()
                homeController.setFavoriteUris(FavoritesStore.urisLiveData.value.orEmpty())
                val (count, size) = TrashManager.getSummary(requireContext().applicationContext)
                homeController.setTrashSummary(count, size)
                loadRecents(showSpinner = false)
                updateDesktopStatusLeftForVirtualDestination()
            }
            ExplorerDestination.RECENTS -> loadRecents(showSpinner = viewModel.cachedRecents.isEmpty())
            ExplorerDestination.FAVORITES -> loadFavorites(showSpinner = viewModel.cachedFavorites.isEmpty())
            ExplorerDestination.TRASH -> refreshTrash()
            ExplorerDestination.DIRECTORY -> {
                viewModel.fileListLiveData.value?.let { onFileListChanged(it) }
            }
        }
        publishPaneSnapshotToHost()
    }

    private fun applyDestinationUi() {
        val dest = viewModel.destination
        val isHomeSearching = dest == ExplorerDestination.HOME && viewModel.searchState.isSearching
        val showDirectoryLike = dest == ExplorerDestination.DIRECTORY || isHomeSearching
        val showVirtualList = dest == ExplorerDestination.RECENTS || dest == ExplorerDestination.FAVORITES

        binding.homeBinding.homeSwipeRefreshLayout.isVisible =
            dest == ExplorerDestination.HOME && !isHomeSearching
        binding.trashBinding.trashContainer.isVisible = dest == ExplorerDestination.TRASH
        binding.swipeRefreshLayout.isVisible = showDirectoryLike || showVirtualList
        binding.breadcrumbLayout.isVisible = dest == ExplorerDestination.DIRECTORY
        binding.speedDialView?.let { speedDial ->
            speedDial.isVisible =
                dest == ExplorerDestination.DIRECTORY && viewModel.pickOptions == null && !isDualPaneActive
            if (!speedDial.isVisible) {
                speedDial.close()
            }
        }

        if (dest == ExplorerDestination.HOME && !isHomeSearching) {
            binding.progress.isVisible = false
            binding.errorText.isVisible = false
            binding.emptyView.isVisible = false
            setChromeTitle(getString(R.string.app_name))
            setChromeSubtitle(null)
        } else if (dest == ExplorerDestination.TRASH) {
            binding.progress.isVisible = false
            binding.errorText.isVisible = false
            binding.emptyView.isVisible = false
            setChromeTitle(getString(R.string.trash_title))
            val days = Settings.getTrashRetentionDaysValue()
            trashAdapter.retentionDays = days
            updateTrashBannerText(days)
            updateTrashListUi(TrashManager.entriesLiveData.value.orEmpty())
        } else if (dest == ExplorerDestination.RECENTS) {
            binding.errorText.isVisible = false
            setChromeTitle(getString(R.string.home_recents_title))
            updateVirtualFileListView()
        } else if (dest == ExplorerDestination.FAVORITES) {
            binding.errorText.isVisible = false
            setChromeTitle(getString(R.string.favorites_title))
            updateVirtualFileListView()
        } else {
            val pickOptions = viewModel.pickOptions
            if (pickOptions == null) {
                setChromeTitle(getString(R.string.file_list_title))
            }
            binding.emptyView.setText(R.string.file_list_empty)
            if (isHomeSearching) {
                viewModel.fileListLiveData.value?.let { onFileListChanged(it) }
            }
        }
        updateUndoPillMargins()
        updateDesktopChromeHeaderAndColumns()
    }

    private fun updateUndoPillMargins() {
        val d = resources.displayMetrics.density
        if (isDesktopSplitLayout) {
            binding.trashUndoPill.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = (12 * d).roundToInt()
            }
            return
        }
        val fabVisible = binding.speedDialView?.isVisible == true
        val extraBottom = if (fabVisible) (82 * d).roundToInt() else (16 * d).roundToInt()
        binding.trashUndoPill.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            bottomMargin = lastBottomSystemInsetPx + extraBottom
        }
    }

    private fun updateTabBarVisibility() {
        val visible = isTabBarVisible
        binding.tabBarContainer.isVisible = visible
        adapter.showOpenInNewTab = visible &&
            (viewModel.destination == ExplorerDestination.DIRECTORY ||
                viewModel.destination == ExplorerDestination.FAVORITES)
        if (isDesktopSplitLayout) {
            binding.desktopContentCardLayout?.let { card ->
                val targetTopMargin = if (visible) -card.strokeWidthPx else 0
                val lp = card.layoutParams as? ViewGroup.MarginLayoutParams
                if (lp != null && lp.topMargin != targetTopMargin) {
                    lp.topMargin = targetTopMargin
                    card.layoutParams = lp
                }
                if (!visible) {
                    card.clearActiveTabCutout()
                } else {
                    syncDesktopActiveTabCutout()
                }
            }
            dualPaneHost?.onDesktopTabBarVisibilityChanged()
        }
    }

    private fun resetTransientTabUiState() {
        pathResolveJob?.cancel()
        desktopChrome?.exitPathEditMode()
        collapseSearchView()
        viewModel.clearSelectedFiles()
        adapter.resetMouseClickTracking()
        updateBackCallbackEnabled()
    }

    private fun openNewHomeTab() {
        if (viewModel.tabsLiveData.value.orEmpty().size >= FileListViewModel.MAX_TABS) {
            showToast(getString(R.string.tab_limit_reached, FileListViewModel.MAX_TABS))
            return
        }
        resetTransientTabUiState()
        val defaultPath = Settings.FILE_LIST_DEFAULT_DIRECTORY.valueCompat
        val opened = viewModel.openNewTab(
            destination = ExplorerDestination.HOME,
            path = defaultPath,
            title = getString(R.string.home_title),
            currentScrollState = layoutManager.onSaveInstanceState(),
            canReturnHome = false
        )
        if (!opened) {
            showToast(getString(R.string.tab_limit_reached, FileListViewModel.MAX_TABS))
        }
    }

    private fun onTabSelected(index: Int) {
        if (index == viewModel.activeTabIndex) return
        resetTransientTabUiState()
        viewModel.switchTab(index, layoutManager.onSaveInstanceState())
    }

    private fun onTabClosed(index: Int) {
        val isClosingActive = index == viewModel.activeTabIndex
        if (isClosingActive) {
            resetTransientTabUiState()
        }
        viewModel.closeTab(index)
    }

    private fun onTabDuplicated(index: Int) {
        if (viewModel.tabsLiveData.value.orEmpty().size >= FileListViewModel.MAX_TABS) {
            showToast(getString(R.string.tab_limit_reached, FileListViewModel.MAX_TABS))
            return
        }
        resetTransientTabUiState()
        val ok = viewModel.duplicateTab(index, layoutManager.onSaveInstanceState())
        if (!ok) {
            showToast(getString(R.string.tab_limit_reached, FileListViewModel.MAX_TABS))
        }
    }

    private fun onCloseOtherTabs(keepIndex: Int) {
        val switching = keepIndex != viewModel.activeTabIndex
        if (switching) {
            resetTransientTabUiState()
        }
        viewModel.closeOtherTabs(keepIndex, layoutManager.onSaveInstanceState())
    }

    private fun computeTabTitle(dest: ExplorerDestination, path: Path): String = when (dest) {
        ExplorerDestination.HOME -> getString(R.string.home_title)
        ExplorerDestination.RECENTS -> getString(R.string.home_recents_title)
        ExplorerDestination.FAVORITES -> getString(R.string.favorites_title)
        ExplorerDestination.TRASH -> getString(R.string.trash_title)
        ExplorerDestination.DIRECTORY -> {
            val navRoot = NavigationRootMapLiveData.value?.get(path)
            navRoot?.getName(requireContext()) ?: path.name.ifBlank { "/" }
        }
    }

    private fun syncCurrentTabTitle() {
        if (!viewModel.hasTrail) return
        viewModel.syncActiveTab(computeTabTitle(viewModel.destination, viewModel.currentPath))
    }

    private fun canReturnHomeFromDirectory(): Boolean {
        if (viewModel.activeTabReturnToCaller) return false
        return (viewModel.pickOptions == null || allowPickOnHome) &&
            (viewModel.activeTabCanReturnHome || Settings.START_ON_HOME.valueCompat)
    }

    private fun returnToPreviousDestinationIfSet(): Boolean {
        val dest = viewModel.activeTabReturnDestination ?: return false
        if (dest == ExplorerDestination.DIRECTORY) return false
        if (viewModel.syncHistoryBackIfMatches(dest, null)) {
            navigateToDestinationWithoutHistoryPush(dest)
            return true
        }
        return when (dest) {
            ExplorerDestination.RECENTS -> {
                navigateToRecents()
                true
            }
            ExplorerDestination.FAVORITES -> {
                navigateToFavorites()
                true
            }
            ExplorerDestination.TRASH -> {
                navigateToTrash()
                true
            }
            ExplorerDestination.HOME -> {
                navigateToHome()
                true
            }
            ExplorerDestination.DIRECTORY -> false
        }
    }

    private fun updateBackCallbackEnabled() {
        dualPaneHost?.notifyBackStateChanged()
    }

    fun canHandleBackPress(): Boolean {
        if (!isAdded || view == null || !this::binding.isInitialized) return false
        if (binding.speedDialView?.isOpen == true) return true
        if (desktopChrome?.isPathEditActive == true) return true
        if (isSearchActive()) return true
        if (viewModel.selectedFiles.isNotEmpty()) return true
        return when (viewModel.destination) {
            ExplorerDestination.HOME -> false
            ExplorerDestination.RECENTS, ExplorerDestination.FAVORITES, ExplorerDestination.TRASH -> true
            ExplorerDestination.DIRECTORY ->
                viewModel.canNavigateUpWithinTab ||
                    viewModel.activeTabReturnDestination != null ||
                    canReturnHomeFromDirectory()
        }
    }

    fun handleBackPress(): Boolean {
        if (!canHandleBackPress()) return false
        binding.speedDialView?.let { sd ->
            if (sd.isOpen) {
                sd.close()
                return true
            }
        }
        if (desktopChrome?.isPathEditActive == true) {
            desktopChrome?.exitPathEditMode()
            return true
        }
        if (isSearchActive()) {
            if (isImeVisible()) {
                hideSoftKeyboard()
            } else {
                collapseSearchView()
            }
            return true
        }
        if (viewModel.selectedFiles.isNotEmpty()) {
            viewModel.clearSelectedFiles()
            return true
        }
        handleNavigationBack()
        return true
    }

    private fun handleNavigationBack() {
        if (desktopChrome?.isPathEditActive == true) {
            desktopChrome?.exitPathEditMode()
            updateBackCallbackEnabled()
            return
        }
        if (isSearchActive()) {
            if (isImeVisible()) {
                // 1st Back: close soft keyboard only, keeping search bar & filtered results active.
                hideSoftKeyboard()
            } else {
                // 2nd Back: close search and restore the same folder unfiltered immediately.
                collapseSearchView()
            }
            return
        }
        when (viewModel.destination) {
            ExplorerDestination.RECENTS, ExplorerDestination.FAVORITES, ExplorerDestination.TRASH -> {
                if (viewModel.syncHistoryBackIfMatches(ExplorerDestination.HOME, null)) {
                    navigateToDestinationWithoutHistoryPush(ExplorerDestination.HOME)
                } else {
                    navigateToHome()
                }
            }
            ExplorerDestination.DIRECTORY -> {
                val curTrail = viewModel.currentTrailData
                val parentPath = if (curTrail != null && curTrail.currentIndex > 0) {
                    curTrail.trail.getOrNull(curTrail.currentIndex - 1)
                } else {
                    null
                }
                if (parentPath != null && viewModel.canNavigateUpWithinTab) {
                    if (viewModel.peekHistoryBackMatches(ExplorerDestination.DIRECTORY, parentPath)) {
                        navigateHistoryBack()
                    } else {
                        viewModel.navigateUpSafely(respectEntryPoint = true)
                    }
                } else if (!returnToPreviousDestinationIfSet() && canReturnHomeFromDirectory()) {
                    if (viewModel.syncHistoryBackIfMatches(ExplorerDestination.HOME, null)) {
                        navigateToDestinationWithoutHistoryPush(ExplorerDestination.HOME)
                    } else {
                        navigateToHome()
                    }
                }
            }
            ExplorerDestination.HOME -> {}
        }
    }

    fun handleTvKeyEvent(event: KeyEvent): Boolean {
        if (!isAdded || view == null || !this::binding.isInitialized || !this::layoutManager.isInitialized) {
            return false
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                if (isDesktopSplitLayout && viewModel.selectedFiles.isNotEmpty() && viewModel.pickOptions == null) {
                    showDesktopSelectionMoreOptionsDialog()
                } else if (overlayActionMode?.isActive == true ||
                    (isDesktopSplitLayout && viewModel.selectedFiles.isNotEmpty())
                ) {
                    showOverlayMoreOptionsDialog()
                } else {
                    showMoreOptionsDialog()
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                val host = dualPaneHost ?: return false
                if (isDesktopSplitLayout || host.isMobileDrawerOpen()) return false
                val focused = activity?.currentFocus ?: return false
                if (focused is EditText) return false
                if (isDescendantOf(focused, binding.homeBinding.homeRecentsRecyclerView) ||
                    isDescendantOf(focused, binding.tabBarRecyclerView) ||
                    isDescendantOf(focused, binding.breadcrumbLayout)
                ) {
                    return false
                }
                if (focused.focusSearch(View.FOCUS_LEFT) == null) {
                    host.openMobileDrawer()
                    true
                } else {
                    false
                }
            }
            else -> false
        }
    }

    private fun isDescendantOf(view: View, ancestor: View): Boolean {
        var cur: View? = view
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent as? View
        }
        return false
    }

    private fun reloadCurrentDestination(showSpinner: Boolean) {
        when (viewModel.destination) {
            ExplorerDestination.HOME -> {
                if (viewModel.searchState.isSearching) {
                    viewModel.reload()
                } else {
                    loadRecents(showSpinner)
                    homeController.refreshFolders()
                    homeController.refreshStorages()
                }
            }
            ExplorerDestination.RECENTS -> loadRecents(showSpinner)
            ExplorerDestination.FAVORITES -> loadFavorites(showSpinner)
            ExplorerDestination.TRASH -> refreshTrash()
            ExplorerDestination.DIRECTORY -> viewModel.reload()
        }
    }

    private fun loadRecents(showSpinner: Boolean) {
        recentsJob?.cancel()
        val appCtx = requireContext().applicationContext
        if (showSpinner && viewModel.destination == ExplorerDestination.HOME) {
            homeController.setRefreshing(true)
        } else if (showSpinner && viewModel.destination == ExplorerDestination.RECENTS) {
            binding.progress.isVisible = viewModel.cachedRecents.isEmpty()
            binding.swipeRefreshLayout.isRefreshing = viewModel.cachedRecents.isNotEmpty()
            if (binding.progress.isVisible) {
                binding.emptyView.isVisible = false
                updateDesktopNautilusPill()
            }
        }
        recentsJob = viewLifecycleOwner.lifecycleScope.launch {
            val loaded = RecentFilesLoader.load(appCtx, RecentFilesLoader.MAX_RECENTS)
            val pick = viewModel.pickOptions
            val mimeFiltered = if (pick != null && pick.mode == PickOptions.Mode.OPEN_FILE &&
                pick.mimeTypes.isNotEmpty()
            ) {
                loaded.filter { item -> pick.mimeTypes.any { it.match(item.mimeType) } }
            } else {
                loaded
            }
            val visibleRecents = if (optimisticallyHiddenPaths.isNotEmpty()) {
                mimeFiltered.filterNot { it.path in optimisticallyHiddenPaths }
            } else {
                mimeFiltered
            }
            viewModel.cachedRecents = visibleRecents
            homeController.setRefreshing(false)
            homeController.setRecents(visibleRecents)
            if (viewModel.destination == ExplorerDestination.RECENTS) {
                binding.progress.isVisible = false
                binding.swipeRefreshLayout.isRefreshing = false
                updateVirtualFileListView()
            }
        }
    }

    private fun loadFavorites(showSpinner: Boolean) {
        favoritesJob?.cancel()
        val appCtx = requireContext().applicationContext
        if (showSpinner && viewModel.destination == ExplorerDestination.FAVORITES) {
            binding.progress.isVisible = viewModel.cachedFavorites.isEmpty()
            binding.swipeRefreshLayout.isRefreshing = viewModel.cachedFavorites.isNotEmpty()
            if (binding.progress.isVisible) {
                binding.emptyView.isVisible = false
                updateDesktopNautilusPill()
            }
        }
        favoritesJob = viewLifecycleOwner.lifecycleScope.launch {
            val trashed = TrashManager.getTrashedOriginalPaths(appCtx)
            val loaded = FavoritesStore.loadFileItems(appCtx, trashed)
            viewModel.cachedFavorites = if (optimisticallyHiddenPaths.isNotEmpty()) {
                loaded.filterNot { it.path in optimisticallyHiddenPaths }
            } else {
                loaded
            }
            if (viewModel.destination == ExplorerDestination.FAVORITES) {
                binding.progress.isVisible = false
                binding.swipeRefreshLayout.isRefreshing = false
                updateVirtualFileListView()
            }
        }
    }

    private fun updateVirtualFileListView() {
        val dest = viewModel.destination
        if (dest != ExplorerDestination.RECENTS && dest != ExplorerDestination.FAVORITES) return
        val rawBase = if (dest == ExplorerDestination.RECENTS) {
            viewModel.cachedRecents
        } else {
            viewModel.cachedFavorites
        }
        val base = if (optimisticallyHiddenPaths.isNotEmpty()) {
            rawBase.filterNot { it.path in optimisticallyHiddenPaths }
        } else {
            rawBase
        }
        val query = if (viewModel.isSearchViewExpanded) viewModel.searchViewQuery.trim() else ""
        val filtered = if (query.isNotEmpty()) {
            base.filter { it.name.contains(query, ignoreCase = true) }
        } else {
            base
        }
        adapter.preserveOrder = dest == ExplorerDestination.RECENTS
        adapter.showOpenLocation = true
        adapter.showOpenInNewTab = dest == ExplorerDestination.FAVORITES && isTabBarVisible
        adapter.replaceListAndIsSearching(filtered, false)
        setChromeSubtitle(getSubtitle(filtered))
        updateDesktopStatusLeft(filtered)
        binding.emptyView.setText(
            if (dest == ExplorerDestination.RECENTS) R.string.home_recents_empty
            else R.string.favorites_empty
        )
        binding.emptyView.isVisible = filtered.isEmpty() && !binding.progress.isVisible
        val pendingScroll = viewModel.pendingHistoryScrollState
        if (pendingScroll != null && !binding.progress.isVisible) {
            viewModel.pendingHistoryScrollState = null
            layoutManager.onRestoreInstanceState(pendingScroll)
        }
    }

    private fun refreshTrash() {
        trashRefreshJob?.cancel()
        val appCtx = requireContext().applicationContext
        trashRefreshJob = viewLifecycleOwner.lifecycleScope.launch {
            val items = TrashManager.refreshExisting(appCtx)
            if (viewModel.destination == ExplorerDestination.TRASH) {
                updateTrashListUi(items)
            }
        }
    }

    private fun updateTrashBannerText(retentionDays: Int) {
        binding.trashBinding.trashBannerText.text = if (retentionDays <= 0) {
            getString(R.string.trash_retention_never_banner)
        } else {
            getString(R.string.trash_retention_banner_format, retentionDays)
        }
    }

    private fun updateTrashListUi(allEntries: List<TrashEntry>) {
        val visibleAll = if (optimisticallyHiddenTrashIds.isNotEmpty()) {
            allEntries.filterNot { it.id in optimisticallyHiddenTrashIds }
        } else {
            allEntries
        }
        val query = if (viewModel.isSearchViewExpanded) viewModel.searchViewQuery.trim() else ""
        val filtered = if (query.isNotEmpty()) {
            visibleAll.filter { it.displayName.contains(query, ignoreCase = true) }
        } else {
            visibleAll
        }
        trashAdapter.submitList(filtered)
        binding.trashBinding.emptyTrashButton.isVisible = visibleAll.isNotEmpty()
        binding.trashBinding.trashEmptyView.isVisible = filtered.isEmpty()
        binding.trashBinding.trashRecyclerView.isVisible = filtered.isNotEmpty()
        if (viewModel.destination == ExplorerDestination.TRASH) {
            val summaryList = if (query.isNotEmpty()) filtered else visibleAll
            val sub = if (summaryList.isEmpty()) {
                getString(R.string.empty)
            } else {
                val totalSize = summaryList.sumOf { it.sizeBytes.coerceAtLeast(0L) }
                val sizeStr = totalSize.asFileSize().formatHumanReadable(requireContext())
                getQuantityString(R.plurals.home_trash_subtitle_format, summaryList.size, summaryList.size, sizeStr)
            }
            setChromeSubtitle(sub)
            updateDesktopNautilusPill(trashSummaryText = if (summaryList.isEmpty()) "" else sub)
        }
    }

    private fun showTrashItemSheet(entry: TrashEntry) {
        com.masticshell.android.files.ui.Md3ActionSheetDialog.builder(requireContext())
            .title(entry.displayName)
            .subtitle(entry.originalParent)
            .group {
                action(
                    titleRes = R.string.trash_restore,
                    iconRes = R.drawable.ic_restore_white_24dp,
                    onClick = { restoreTrashEntry(entry) }
                )
                action(
                    titleRes = R.string.trash_delete_forever,
                    iconRes = R.drawable.ic_trash_white_24dp,
                    onClick = { confirmDeleteTrashForever(entry) }
                )
            }
            .show()
    }

    private fun restoreTrashEntry(entry: TrashEntry) {
        val appCtx = requireContext().applicationContext
        optimisticallyHiddenTrashIds += entry.id
        updateTrashListUi(TrashManager.entriesLiveData.value.orEmpty())
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val restored = TrashManager.restore(appCtx, listOf(entry))
                if (restored > 0) {
                    showToast(getQuantityString(R.plurals.trash_restored_format, restored, restored))
                }
            } finally {
                optimisticallyHiddenTrashIds.remove(entry.id)
                if (viewModel.destination == ExplorerDestination.TRASH) {
                    updateTrashListUi(TrashManager.entriesLiveData.value.orEmpty())
                }
            }
        }
    }

    private fun confirmDeleteTrashForever(entry: TrashEntry) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.trash_delete_forever_confirm_title)
            .setMessage(getString(R.string.trash_delete_forever_confirm_message, entry.displayName))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                val appCtx = requireContext().applicationContext
                optimisticallyHiddenTrashIds += entry.id
                updateTrashListUi(TrashManager.entriesLiveData.value.orEmpty())
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        TrashManager.deletePermanently(appCtx, listOf(entry))
                        showToast(R.string.trash_deleted_forever)
                    } finally {
                        optimisticallyHiddenTrashIds.remove(entry.id)
                        if (viewModel.destination == ExplorerDestination.TRASH) {
                            updateTrashListUi(TrashManager.entriesLiveData.value.orEmpty())
                        }
                    }
                }
            }
            .show()
    }

    private fun confirmEmptyTrash() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.trash_empty_confirm_title)
            .setMessage(R.string.trash_empty_confirm_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.trash_empty_action) { _, _ ->
                val appCtx = requireContext().applicationContext
                val snapshotIds = TrashManager.entriesLiveData.value.orEmpty().map { it.id }
                optimisticallyHiddenTrashIds.addAll(snapshotIds)
                updateTrashListUi(TrashManager.entriesLiveData.value.orEmpty())
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        TrashManager.emptyTrash(appCtx)
                        showToast(R.string.trash_emptied)
                    } finally {
                        optimisticallyHiddenTrashIds.removeAll(snapshotIds.toSet())
                        if (viewModel.destination == ExplorerDestination.TRASH) {
                            updateTrashListUi(TrashManager.entriesLiveData.value.orEmpty())
                        }
                    }
                }
            }
            .show()
    }

    private fun showHomeMoreOptionsDialog() {
        com.masticshell.android.files.ui.Md3ActionSheetDialog.builder(requireContext())
            .title(R.string.home_title)
            .group {
                action(
                    titleRes = R.string.refresh,
                    iconRes = R.drawable.reset_icon_white_24dp,
                    onClick = { refresh() }
                )
                action(
                    titleRes = R.string.file_list_action_navigate_to,
                    iconRes = R.drawable.directory_icon_white_24dp,
                    onClick = { showNavigateToPathDialog() }
                )
                if (viewModel.pickOptions == null) {
                    action(
                        titleRes = if (isDualPaneActive) R.string.dual_pane_exit else R.string.dual_pane_toggle_short,
                        iconRes = R.drawable.ic_dual_pane_24dp,
                        onClick = { dualPaneHost?.toggleDualPane() }
                    )
                    action(
                        titleRes = R.string.extra_features_title,
                        iconRes = R.drawable.ic_extras_white_24dp,
                        onClick = { startActivitySafe(ExtraFeaturesActivity::class.createIntent()) }
                    )
                }
                action(
                    titleRes = R.string.navigation_settings,
                    iconRes = R.drawable.settings_icon_white_24dp,
                    onClick = { startActivitySafe(SettingsActivity::class.createIntent()) }
                )
            }
            .show()
    }

    private fun showVirtualListMoreOptionsDialog() {
        val titleRes = if (viewModel.destination == ExplorerDestination.RECENTS) {
            R.string.home_recents_title
        } else {
            R.string.favorites_title
        }
        val isFavorites = viewModel.destination == ExplorerDestination.FAVORITES
        com.masticshell.android.files.ui.Md3ActionSheetDialog.builder(requireContext())
            .title(titleRes)
            .subtitle(lastSubtitleText)
            .group {
                action(
                    titleRes = R.string.refresh,
                    iconRes = R.drawable.reset_icon_white_24dp,
                    onClick = { refresh() }
                )
                if (viewModel.pickOptions == null) {
                    action(
                        titleRes = if (isDualPaneActive) R.string.dual_pane_exit else R.string.dual_pane_toggle_short,
                        iconRes = R.drawable.ic_dual_pane_24dp,
                        onClick = { dualPaneHost?.toggleDualPane() }
                    )
                }
                if (isFavorites && isDualPaneActive) {
                    action(
                        titleRes = R.string.file_list_action_view_sort,
                        iconRes = R.drawable.sort_icon_control_normal_24dp,
                        onClick = { showViewSortDialog() }
                    )
                }
                if (adapter.itemCount > 0) {
                    action(
                        titleRes = R.string.select_all,
                        iconRes = R.drawable.ic_pdf_select_all_24dp,
                        onClick = { selectAllFiles() }
                    )
                }
            }
            .show()
    }

    private fun showTrashMoreOptionsDialog() {
        val hasItems = !TrashManager.entriesLiveData.value.isNullOrEmpty()
        com.masticshell.android.files.ui.Md3ActionSheetDialog.builder(requireContext())
            .title(R.string.trash_title)
            .subtitle(lastSubtitleText)
            .group {
                action(
                    titleRes = R.string.refresh,
                    iconRes = R.drawable.reset_icon_white_24dp,
                    onClick = { refreshTrash() }
                )
                if (viewModel.pickOptions == null) {
                    action(
                        titleRes = if (isDualPaneActive) R.string.dual_pane_exit else R.string.dual_pane_toggle_short,
                        iconRes = R.drawable.ic_dual_pane_24dp,
                        onClick = { dualPaneHost?.toggleDualPane() }
                    )
                }
                if (hasItems) {
                    action(
                        titleRes = R.string.trash_empty_action,
                        iconRes = R.drawable.ic_trash_white_24dp,
                        onClick = { confirmEmptyTrash() }
                    )
                }
                action(
                    titleRes = R.string.navigation_settings,
                    iconRes = R.drawable.settings_icon_white_24dp,
                    onClick = { startActivitySafe(SettingsActivity::class.createIntent()) }
                )
            }
            .show()
    }

    private fun ensureStorageAccess() {
        if (viewModel.isStorageAccessRequested) {
            return
        }
        if (Environment::class.supportsExternalStorageManager()) {
            if (!Environment.isExternalStorageManager()) {
                ShowRequestAllFilesAccessRationaleDialogFragment.show(this)
                viewModel.isStorageAccessRequested = true
            }
        } else if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            if (shouldShowRequestPermissionRationale(
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                )) {
                ShowRequestStoragePermissionRationaleDialogFragment.show(this)
            } else {
                requestStoragePermission()
            }
            viewModel.isStorageAccessRequested = true
        }
    }

    override fun onShowRequestAllFilesAccessRationaleResult(shouldRequest: Boolean) {
        if (shouldRequest) {
            requestAllFilesAccess()
        } else {
            viewModel.isStorageAccessRequested = false
            // This isn't an onActivityResult() callback so it's not delivered before calling
            // onResume(), and we need to do this manually.
            ensureNotificationPermission()
        }
    }

    private fun requestAllFilesAccess() {
        requestAllFilesAccessLauncher.launch(Unit)
    }

    private fun onRequestAllFilesAccessResult(isGranted: Boolean) {
        viewModel.isStorageAccessRequested = false
        if (isGranted) {
            refresh()
        }
    }

    override fun onShowRequestStoragePermissionRationaleResult(shouldRequest: Boolean) {
        if (shouldRequest) {
            requestStoragePermission()
        } else {
            viewModel.isStorageAccessRequested = false
        }
    }

    private fun requestStoragePermission() {
        requestStoragePermissionLauncher.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    private fun onRequestStoragePermissionResult(isGranted: Boolean) {
        if (isGranted) {
            viewModel.isStorageAccessRequested = false
            refresh()
        } else if (shouldShowRequestPermissionRationale(
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE
        )) {
            ShowRequestStoragePermissionRationaleDialogFragment.show(this)
        } else {
            ShowRequestStoragePermissionInSettingsRationaleDialogFragment.show(this)
        }
    }

    override fun onShowRequestStoragePermissionInSettingsRationaleResult(shouldRequest: Boolean) {
        if (shouldRequest) {
            requestStoragePermissionInSettings()
        } else {
            viewModel.isStorageAccessRequested = false
        }
    }

    private fun requestStoragePermissionInSettings() {
        requestStoragePermissionInSettingsLauncher.launch(Unit)
    }

    private fun onRequestStoragePermissionInSettingsResult(isGranted: Boolean) {
        viewModel.isStorageAccessRequested = false
        if (isGranted) {
            refresh()
        }
    }

    private fun ensureNotificationPermission() {
        if (viewModel.isNotificationPermissionRequested) {
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED) {
                if (shouldShowRequestPermissionRationale(
                        android.Manifest.permission.POST_NOTIFICATIONS
                    )) {
                    ShowRequestNotificationPermissionRationaleDialogFragment.show(this)
                } else {
                    requestNotificationPermission()
                }
                viewModel.isNotificationPermissionRequested = true
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onShowRequestNotificationPermissionRationaleResult(shouldRequest: Boolean) {
        if (shouldRequest) {
            requestNotificationPermission()
        } else {
            viewModel.isNotificationPermissionRequested = false
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun requestNotificationPermission() {
        requestNotificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun onRequestNotificationPermissionResult(isGranted: Boolean) {
        if (isGranted) {
            viewModel.isNotificationPermissionRequested = false
        } else if (shouldShowRequestPermissionRationale(
            android.Manifest.permission.POST_NOTIFICATIONS
        )) {
            ShowRequestNotificationPermissionRationaleDialogFragment.show(this)
        } else {
            ShowRequestNotificationPermissionInSettingsRationaleDialogFragment.show(this)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onShowRequestNotificationPermissionInSettingsRationaleResult(
        shouldRequest: Boolean
    ) {
        if (shouldRequest) {
            requestNotificationPermissionInSettings()
        } else {
            viewModel.isNotificationPermissionRequested = false
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun requestNotificationPermissionInSettings() {
        requestNotificationPermissionInSettingsLauncher.launch(Unit)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun onRequestNotificationPermissionInSettingsResult(isGranted: Boolean) {
        if (isGranted) {
            viewModel.isNotificationPermissionRequested = false
        }
    }

    companion object {
        private const val ACTION_VIEW_DOWNLOADS =
            "com.masticshell.android.files.intent.action.VIEW_DOWNLOADS"

        private const val IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX = 1000

        private const val VOLUME_SPACE_CACHE_TTL_MS = 20_000L
        private const val CTX_OPEN = 1
        private const val CTX_OPEN_WITH = 2
        private const val CTX_NEW_TAB = 3
        private const val CTX_OPEN_LOCATION = 4
        private const val CTX_CUT = 5
        private const val CTX_COPY = 6
        private const val CTX_RENAME = 7
        private const val CTX_FAVORITE = 8
        private const val CTX_EXTRACT = 9
        private const val CTX_ARCHIVE = 10
        private const val CTX_SHARE = 11
        private const val CTX_COPY_PATH = 12
        private const val CTX_BOOKMARK = 13
        private const val CTX_DELETE = 14
        private const val CTX_PROPERTIES = 15
        private const val CTX_PICK_CONFIRM = 16
        private const val CTX_EMPTY_NEW_FOLDER = 20
        private const val CTX_EMPTY_NEW_FILE = 21
        private const val CTX_EMPTY_PASTE = 22
        private const val CTX_EMPTY_REFRESH = 23
        private const val CTX_EMPTY_SELECT_ALL = 24
        private const val CTX_OPEN_OTHER_PANE = 25
    }

    private class RequestAllFilesAccessContract : ActivityResultContract<Unit, Boolean>() {
        @RequiresApi(Build.VERSION_CODES.R)
        override fun createIntent(context: Context, input: Unit): Intent =
            Environment::class.createManageAppAllFilesAccessPermissionIntent(context.packageName)

        @RequiresApi(Build.VERSION_CODES.R)
        override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
            Environment.isExternalStorageManager()
    }

    private class RequestPermissionInSettingsContract(private val permissionName: String)
        : ActivityResultContract<Unit, Boolean>() {
        override fun createIntent(context: Context, input: Unit): Intent =
            Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            )

        override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
            application.checkSelfPermissionCompat(permissionName) ==
                PackageManager.PERMISSION_GRANTED
    }

    // region Desktop Nautilus MD3 Chrome, History, Path Edit, Status Bar, Context Menu & Drag-and-Drop

    private fun setChromeTitle(title: CharSequence?) {
        lastTitleText = title
        binding.toolbar?.title = title
    }

    private fun setChromeSubtitle(subtitle: CharSequence?) {
        lastSubtitleText = subtitle
        binding.toolbar?.subtitle = subtitle
    }

    private fun computeEstimatedDesktopPaneWidthDp(sidebarOpen: Boolean): Int {
        val measuredPx = binding.desktopRightPane?.width ?: 0
        if (measuredPx > 0) {
            return (measuredPx / resources.displayMetrics.density).roundToInt()
        }
        if (lastMeasuredDesktopPaneWidthDp > 0 && lastMeasuredSidebarOpen == sidebarOpen) {
            return lastMeasuredDesktopPaneWidthDp
        }
        val totalDp = resources.configuration.screenWidthDp
        val sidebarDp = if (sidebarOpen) getDimensionDp(R.dimen.desktop_sidebar_width).roundToInt() else 0
        val availDp = (totalDp - sidebarDp - 16).coerceAtLeast(200)
        if (isDualPaneActive) {
            val ratio = dualPaneHost?.dualPaneViewModel?.splitRatio ?: DualPaneLogic.DEFAULT_SPLIT_RATIO
            val (p1, p2) = DualPaneLogic.computeSplitSizesPx(availDp, 44, ratio, 180)
            return if (isPrimaryPane) p1.coerceAtLeast(180) else p2.coerceAtLeast(180)
        }
        return availDp.coerceAtLeast(320)
    }

    private fun syncDesktopActiveTabCutout() {
        if (!isDesktopSplitLayout || !isAdded) return
        val dec = chromeTabStripDecoration ?: return
        if (!binding.tabBarContainer.isVisible) {
            binding.desktopContentCardLayout?.clearActiveTabCutout()
            return
        }
        dec.syncCutout(binding.tabBarRecyclerView)
    }

    private fun flushDesktopMetrics(widthDp: Int, isOpen: Boolean) {
        if (!isAdded || view == null || desktopChrome == null) return
        val colVis = DesktopInteractionLogic.computeColumnVisibility(widthDp)
        adapter.desktopColumns = colVis
        updateDesktopColumnHeaders()
        homeController.setCollectionsVisible(!isOpen)
        homeController.updateDesktopMetrics(widthDp)
        updateSpanCount(targetSidebarOpen = isOpen)
        updateDesktopToolbarActions()
        val px = binding.desktopRightPane?.width ?: 0
        if (px > 0) {
            desktopChrome?.updateNautilusPillMaxWidth(px)
        }
        updateDesktopNautilusPill()
        updateNautilusPillCoexistence()
        updateCompareBannerUi()
        syncDesktopActiveTabCutout()
    }

    fun onDesktopLayoutSettled() {
        if (!isAdded || view == null || desktopChrome == null) return
        val rightPane = binding.desktopRightPane ?: return
        pendingDesktopMetricsRunnable?.let { rightPane.removeCallbacks(it) }
        pendingDesktopMetricsRunnable = null
        pendingDesktopMetricsAfterSettle = false
        val isOpen = dualPaneHost?.isDesktopSidebarOpen() ?: true
        desktopChrome?.setSidebarOpen(isOpen)
        val widthDp = rightPane.width
            .takeIf { it > 0 }
            ?.let { (it / rightPane.resources.displayMetrics.density).roundToInt() }
            ?: computeEstimatedDesktopPaneWidthDp(isOpen)
        lastMeasuredDesktopPaneWidthDp = widthDp
        lastMeasuredSidebarOpen = isOpen
        flushDesktopMetrics(widthDp, isOpen)
    }

    private fun setupDesktopPaneLayoutObserver() {
        val rightPane = binding.desktopRightPane ?: return
        val d = resources.displayMetrics.density
        homeController.setBottomPadding((20 * d).roundToInt())
        binding.trashBinding.trashRecyclerView.updatePaddingRelative(
            bottom = (56 * d).roundToInt()
        )
        lastBottomSystemInsetPx = 0
        updateUndoPillMargins()

        rightPane.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (!isAdded || view == null) return@addOnLayoutChangeListener
            if (dualPaneHost?.isLayoutDragInProgress() == true) {
                pendingDesktopMetricsAfterSettle = true
                return@addOnLayoutChangeListener
            }
            val widthPx = v.width
            if (widthPx <= 0) return@addOnLayoutChangeListener
            val widthDp = (widthPx / v.resources.displayMetrics.density).roundToInt()
            val curOpen = dualPaneHost?.isDesktopSidebarOpen() ?: true
            if (widthDp == lastMeasuredDesktopPaneWidthDp &&
                curOpen == lastMeasuredSidebarOpen &&
                !pendingDesktopMetricsAfterSettle
            ) {
                return@addOnLayoutChangeListener
            }
            pendingDesktopMetricsAfterSettle = false
            lastMeasuredDesktopPaneWidthDp = widthDp
            lastMeasuredSidebarOpen = curOpen
            pendingDesktopMetricsRunnable?.let { v.removeCallbacks(it) }
            val runnable = Runnable {
                pendingDesktopMetricsRunnable = null
                flushDesktopMetrics(widthDp, dualPaneHost?.isDesktopSidebarOpen() ?: true)
            }
            pendingDesktopMetricsRunnable = runnable
            v.post(runnable)
        }
    }

    private fun setupDesktopEmptySpacePointerHandlers() {
        val rv = binding.recyclerView
        rv.setOnGenericMotionListener { view, event ->
            val child = rv.findChildViewUnder(event.x, event.y)
            if (child != null) return@setOnGenericMotionListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_BUTTON_PRESS -> {
                    if (event.actionButton == MotionEvent.BUTTON_SECONDARY ||
                        event.actionButton == MotionEvent.BUTTON_STYLUS_PRIMARY
                    ) {
                        showDesktopEmptyAreaContextMenu(event.rawX, event.rawY)
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_BUTTON_RELEASE -> {
                    event.actionButton == MotionEvent.BUTTON_SECONDARY ||
                        event.actionButton == MotionEvent.BUTTON_STYLUS_PRIMARY
                }
                else -> false
            }
        }
        rv.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_UP &&
                DesktopInteractionLogic.isDesktopPointer(event.getToolType(0), event.source) &&
                rv.findChildViewUnder(event.x, event.y) == null &&
                viewModel.selectedFiles.isNotEmpty()
            ) {
                viewModel.clearSelectedFiles()
            }
            false
        }
        binding.emptyView.setOnGenericMotionListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_BUTTON_PRESS -> {
                    if (event.actionButton == MotionEvent.BUTTON_SECONDARY ||
                        event.actionButton == MotionEvent.BUTTON_STYLUS_PRIMARY
                    ) {
                        showDesktopEmptyAreaContextMenu(event.rawX, event.rawY)
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_BUTTON_RELEASE -> {
                    event.actionButton == MotionEvent.BUTTON_SECONDARY ||
                        event.actionButton == MotionEvent.BUTTON_STYLUS_PRIMARY
                }
                else -> false
            }
        }
    }

    private fun createDesktopChromeListener(): DesktopChromeController.Listener =
        object : DesktopChromeController.Listener {
            override fun onOpenSidebarClicked() {
                dualPaneHost?.dualPaneViewModel?.setDesktopSidebarOpen(true)
            }

            override fun onHistoryBackClicked() {
                navigateHistoryBack()
            }

            override fun onHistoryForwardClicked() {
                navigateHistoryForward()
            }

            override fun onSubmitPathInput(rawPath: String) {
                submitDesktopPathInput(rawPath)
            }

            override fun onPathEditStateChanged(editing: Boolean) {
                if (editing) {
                    openDesktopPathEditor()
                } else {
                    pathResolveJob?.cancel()
                    if (desktopChrome?.isPathEditActive == true) {
                        desktopChrome?.exitPathEditMode()
                    }
                    updateBackCallbackEnabled()
                }
            }

            override fun onCreateDirectoryClicked() {
                showCreateDirectoryDialog()
            }

            override fun onCreateFileClicked() {
                showCreateFileDialog()
            }

            override fun onPasteClicked() {
                if (viewModel.destination == ExplorerDestination.DIRECTORY &&
                    viewModel.hasTrail &&
                    !viewModel.currentPath.fileSystem.isReadOnly &&
                    viewModel.pasteState.files.isNotEmpty()
                ) {
                    pasteFiles(viewModel.currentPath)
                }
            }

            override fun onClearPasteStateClicked() {
                viewModel.clearPasteState()
            }

            override fun onTransfersClicked() {
                FileJobsDialog.show(requireContext(), viewLifecycleOwner)
            }

            override fun onSearchButtonClicked() {
                openDesktopSearch("")
            }

            override fun onSearchQueryChanged(query: String) {
                viewModel.isSearchViewExpanded = true
                handleSearchQueryChanged(query)
                updateBackCallbackEnabled()
            }

            override fun onSearchSubmitted(query: String) {
                submitSearchQuery(query)
            }

            override fun onSearchClosed() {
                debouncedSearchRunnable.cancel()
                viewModel.isSearchViewExpanded = false
                viewModel.searchViewQuery = ""
                stopSearchAndRestoreImmediately()
                updateOverlayToolbar()
                updateDesktopNautilusPill()
                updateBackCallbackEnabled()
            }

            override fun onToggleViewTypeClicked() {
                val next = if (viewModel.viewType == FileViewType.LIST) {
                    FileViewType.GRID
                } else {
                    FileViewType.LIST
                }
                viewModel.viewType = next
            }

            override fun onSortButtonClicked() {
                showViewSortDialog()
            }

            override fun onToggleDualPaneClicked() {
                dualPaneHost?.toggleDualPane()
            }

            override fun onMoreButtonClicked() {
                if (viewModel.selectedFiles.isNotEmpty() && viewModel.pickOptions == null) {
                    showDesktopSelectionMoreOptionsDialog()
                } else {
                    showMoreOptionsDialog()
                }
            }

            override fun onColumnHeaderClicked(by: FileSortOptions.By) {
                val dest = viewModel.destination
                val sortable = (dest == ExplorerDestination.DIRECTORY && !viewModel.searchState.isSearching) ||
                    dest == ExplorerDestination.FAVORITES
                if (!sortable) return
                val cur = viewModel.sortOptions
                if (cur.by == by) {
                    viewModel.setSortOrder(
                        if (cur.order == FileSortOptions.Order.ASCENDING) {
                            FileSortOptions.Order.DESCENDING
                        } else {
                            FileSortOptions.Order.ASCENDING
                        }
                    )
                } else {
                    viewModel.setSortBy(by)
                }
            }

            override fun onSelectionCloseClicked() {
                viewModel.clearSelectedFiles()
            }

            override fun onSelectionPickConfirmClicked() {
                val pick = viewModel.pickOptions ?: return
                val selected = viewModel.selectedFiles
                if (selected.isEmpty()) return
                if (pick.mode == PickOptions.Mode.CREATE_FILE) {
                    selected.singleOrNull()?.let { confirmReplaceFile(it) }
                } else {
                    pickFiles(selected)
                }
            }

            override fun onSelectionFavoriteClicked() {
                toggleFavoritesForSelection(viewModel.selectedFiles)
            }

            override fun onSelectionCutClicked() {
                cutFiles(viewModel.selectedFiles)
            }

            override fun onSelectionCopyOrExtractClicked() {
                copyFiles(viewModel.selectedFiles)
            }

            override fun onSelectionRenameClicked() {
                viewModel.selectedFiles.singleOrNull()?.let { showRenameFileDialog(it) }
            }

            override fun onSelectionDeleteClicked() {
                confirmDeleteFiles(viewModel.selectedFiles)
            }

            override fun onSelectionSelectAllClicked() {
                selectAllFiles()
            }

            override fun onSelectionMoreClicked() {
                showOverlayMoreOptionsDialog()
            }
        }

    private fun updateDesktopChromeHeaderAndColumns() {
        val dc = desktopChrome ?: return
        val dest = viewModel.destination
        val virtualTitle = when (dest) {
            ExplorerDestination.HOME -> getString(R.string.home_title)
            ExplorerDestination.RECENTS -> getString(R.string.home_recents_title)
            ExplorerDestination.FAVORITES -> getString(R.string.favorites_title)
            ExplorerDestination.TRASH -> getString(R.string.trash_title)
            ExplorerDestination.DIRECTORY -> null
        }
        dc.updateDestinationHeader(
            destination = dest,
            virtualTitle = virtualTitle,
            pickOptions = viewModel.pickOptions,
            viewType = viewModel.viewType
        )
        if (isChromeCompactForIme) {
            dc.binding.desktopPickBanner.isVisible = false
        }
        dc.updateHistoryButtons(viewModel.canGoBackInHistory, viewModel.canGoForwardInHistory)
        updateDesktopToolbarActions()
        updateDesktopColumnHeaders()
    }

    private fun updateDesktopToolbarActions() {
        val dc = desktopChrome ?: return
        val dest = viewModel.destination
        val isPick = viewModel.pickOptions != null
        val isCurrentDirReadOnly = viewModel.hasTrail && viewModel.currentPath.fileSystem.isReadOnly
        val selected = viewModel.selectedFiles
        val anySelectedReadOnly = selected.any { it.path.fileSystem.isReadOnly }
        val allSelectedArchivePaths = selected.isNotEmpty() && selected.all { it.path.isArchivePath }
        val hasPasteFiles = viewModel.pasteState.files.isNotEmpty()
        val actionState = DesktopInteractionLogic.computeToolbarActionState(
            destination = dest,
            isPickMode = isPick,
            isCurrentDirReadOnly = isCurrentDirReadOnly,
            selectedCount = selected.size,
            anySelectedReadOnly = anySelectedReadOnly,
            allSelectedArchivePaths = allSelectedArchivePaths,
            hasPasteFiles = hasPasteFiles
        )
        val sidebarOpen = dualPaneHost?.isDesktopSidebarOpen() ?: true
        val paneWidthDp = computeEstimatedDesktopPaneWidthDp(sidebarOpen)
        // Compute symmetrical desktop toolbar mode across BOTH panes when Dual-Panel is active
        // so closing the sidebar never makes PRIMARY COMPACT while SECONDARY jumps to STANDARD.
        val effectiveSidebarOpen = if (isDualPaneActive) sidebarOpen else (if (isPrimaryPane) sidebarOpen else true)
        val toolbarMode = DesktopInteractionLogic.computeDesktopToolbarMode(
            paneWidthDp = paneWidthDp,
            isSidebarOpen = effectiveSidebarOpen,
            hasActiveTransfers = dc.hasActiveTransfers
        )
        dc.updateToolbarActions(actionState, toolbarMode, hasPasteFiles)
    }

    private fun updateNautilusPillCoexistence() {
        if (!isDesktopSplitLayout || !this::trashUndoPillController.isInitialized) return
        val paneWidthDp = computeEstimatedDesktopPaneWidthDp(dualPaneHost?.isDesktopSidebarOpen() ?: true)
        desktopChrome?.setNautilusPillSuppressedForUndo(
            trashUndoPillController.isShowing && paneWidthDp < 560
        )
    }

    private fun updateDesktopColumnHeaders() {
        val dc = desktopChrome ?: return
        val dest = viewModel.destination
        val isHomeSearching = dest == ExplorerDestination.HOME && viewModel.searchState.isSearching
        val showColumns = !isChromeCompactForIme &&
            viewModel.viewType == FileViewType.LIST &&
            (dest == ExplorerDestination.DIRECTORY ||
                dest == ExplorerDestination.RECENTS ||
                dest == ExplorerDestination.FAVORITES ||
                isHomeSearching)
        val sortable = (dest == ExplorerDestination.DIRECTORY && !viewModel.searchState.isSearching) ||
            dest == ExplorerDestination.FAVORITES
        val widthDp = computeEstimatedDesktopPaneWidthDp(dualPaneHost?.isDesktopSidebarOpen() ?: true)
        val colVis = DesktopInteractionLogic.computeColumnVisibility(widthDp)
        adapter.desktopPaneWidthDp = widthDp
        adapter.desktopColumns = colVis
        dc.updateColumnHeaders(
            visible = showColumns,
            sortOptions = viewModel.sortOptions,
            visibility = colVis,
            sortable = sortable
        )
    }

    private fun openDesktopSearch(initialQuery: String) {
        val dc = desktopChrome ?: return
        if (viewModel.selectedFiles.isNotEmpty()) {
            viewModel.clearSelectedFiles()
        }
        viewModel.isSearchViewExpanded = true
        dc.openSearch(initialQuery)
        updateOverlayToolbar()
        updateBackCallbackEnabled()
    }

    private fun openDesktopPathEditor() {
        val dc = desktopChrome ?: return
        if (viewModel.selectedFiles.isNotEmpty()) {
            viewModel.clearSelectedFiles()
        }
        val initial = if (viewModel.destination == ExplorerDestination.DIRECTORY && viewModel.hasTrail) {
            viewModel.currentPath.toUserFriendlyString()
        } else {
            Settings.FILE_LIST_DEFAULT_DIRECTORY.valueCompat.toUserFriendlyString()
        }
        dc.enterPathEditMode(initial)
        updateBackCallbackEnabled()
    }

    private fun submitDesktopPathInput(rawInput: String) {
        val dc = desktopChrome ?: return
        val internalRoot = Environment.getExternalStorageDirectory().absolutePath
        val curDir = if (viewModel.destination == ExplorerDestination.DIRECTORY && viewModel.hasTrail) {
            viewModel.currentPath.toUserFriendlyString()
        } else {
            null
        }
        val resolved = DesktopInteractionLogic.resolvePathInput(
            rawInput = rawInput,
            currentDirPath = curDir,
            isDirectoryDestination = viewModel.destination == ExplorerDestination.DIRECTORY,
            internalStorageRoot = internalRoot
        )
        if (resolved == null) {
            dc.exitPathEditMode()
            return
        }
        pathResolveJob?.cancel()
        val submittedTabId = viewModel.activeTabId
        dc.isValidatingPath = true
        pathResolveJob = viewLifecycleOwner.lifecycleScope.launch {
            val targetPath = withContext(Dispatchers.IO) {
                withTimeoutOrNull(2500L) {
                    runCatching {
                        if (resolved.contains("://")) {
                            Paths.get(java.net.URI.create(resolved))
                        } else {
                            Paths.get(resolved)
                        }
                    }.getOrNull()
                }
            }
            if (!isActive || !isAdded || desktopChrome == null || viewModel.activeTabId != submittedTabId) {
                return@launch
            }
            if (targetPath == null) {
                dc.isValidatingPath = false
                showToast(R.string.desktop_path_not_found)
                return@launch
            }
            if (targetPath.isLinuxPath) {
                val probe = withContext(Dispatchers.IO) {
                    runCatching {
                        val file = File(targetPath.toString())
                        when {
                            file.isDirectory -> 1
                            file.isFile -> 2
                            else -> 0
                        }
                    }.getOrDefault(0)
                }
                if (!isActive || !isAdded || desktopChrome == null || viewModel.activeTabId != submittedTabId) {
                    return@launch
                }
                when (probe) {
                    0 -> {
                        dc.isValidatingPath = false
                        showToast(R.string.desktop_path_not_found)
                        return@launch
                    }
                    2 -> {
                        dc.exitPathEditMode()
                        val ext = targetPath.toString().substringAfterLast('.', "").lowercase()
                        if (ext in setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "jar", "apk")) {
                            navigateToRoot(targetPath.createArchiveRootPath())
                        } else {
                            val parent = targetPath.parent
                            if (parent != null) {
                                if (viewModel.destination == ExplorerDestination.DIRECTORY &&
                                    !viewModel.searchState.isSearching &&
                                    viewModel.currentPath == parent
                                ) {
                                    val pos = adapter.findFilePosition(targetPath)
                                    if (pos >= 0) {
                                        val offset = (binding.recyclerView.height / 3).coerceAtLeast(0)
                                        layoutManager.scrollToPositionWithOffset(pos, offset)
                                        binding.recyclerView.post {
                                            if (isAdded) adapter.triggerHighlight(targetPath)
                                        }
                                    } else {
                                        pendingHighlightPath = targetPath
                                        viewModel.reload()
                                    }
                                } else {
                                    pendingHighlightPath = targetPath
                                    navigateToRoot(parent)
                                }
                            } else {
                                showToast(R.string.desktop_path_not_found)
                            }
                        }
                        return@launch
                    }
                }
            }
            dc.exitPathEditMode()
            navigateToRoot(targetPath)
        }
    }

    private fun navigateToDestinationWithoutHistoryPush(dest: ExplorerDestination) {
        collapseSearchView()
        viewModel.clearSelectedFiles()
        viewModel.setDestinationSilentlyFromHistory(dest)
        syncCurrentTabTitle()
    }

    private fun navigateHistoryBack() {
        if (!viewModel.canGoBackInHistory) return
        resetTransientTabUiState()
        val peekDest = viewModel.peekHistoryBackDestination()
        pendingHistoryFailureToast = peekDest == ExplorerDestination.DIRECTORY
        val target = viewModel.navigateHistoryBack(layoutManager.onSaveInstanceState())
        if (target == null || target.destination != ExplorerDestination.DIRECTORY) {
            pendingHistoryFailureToast = false
        }
        if (target == null) return
        updateDesktopChromeHeaderAndColumns()
        refreshDesktopVolumeSpace()
    }

    private fun navigateHistoryForward() {
        if (!viewModel.canGoForwardInHistory) return
        resetTransientTabUiState()
        val peekDest = viewModel.peekHistoryForwardDestination()
        pendingHistoryFailureToast = peekDest == ExplorerDestination.DIRECTORY
        val target = viewModel.navigateHistoryForward(layoutManager.onSaveInstanceState())
        if (target == null || target.destination != ExplorerDestination.DIRECTORY) {
            pendingHistoryFailureToast = false
        }
        if (target == null) return
        updateDesktopChromeHeaderAndColumns()
        refreshDesktopVolumeSpace()
    }

    private fun updateDesktopStatusLeftFromCurrentView() {
        if (desktopChrome == null) return
        when (viewModel.destination) {
            ExplorerDestination.HOME -> {
                if (viewModel.searchState.isSearching) {
                    updateDesktopStatusLeft(adapter.list)
                } else {
                    updateDesktopStatusLeftForVirtualDestination()
                }
            }
            ExplorerDestination.TRASH -> {
                updateTrashListUi(TrashManager.entriesLiveData.value.orEmpty())
            }
            else -> updateDesktopStatusLeft(adapter.list)
        }
    }

    private fun updateDesktopStatusLeftForVirtualDestination() {
        if (desktopChrome == null) return
        isDesktopListLoadingEmpty = false
        isDesktopListFailedEmpty = false
        updateDesktopNautilusPill()
    }

    private fun updateDesktopStatusLeft(visibleFiles: List<FileItem>) {
        if (desktopChrome == null) return
        lastDesktopVisibleFileCount = visibleFiles.size
        updateDesktopNautilusPill()
    }

    private fun updateDesktopNautilusPill(trashSummaryText: String? = null) {
        val dc = desktopChrome ?: return
        val dest = viewModel.destination
        val isSearching = viewModel.searchState.isSearching

        val hideForEmptyState = when {
            dest == ExplorerDestination.DIRECTORY || (dest == ExplorerDestination.HOME && isSearching) ->
                isDesktopListLoadingEmpty || isDesktopListFailedEmpty
            dest == ExplorerDestination.RECENTS || dest == ExplorerDestination.FAVORITES ->
                binding.progress.isVisible && lastDesktopVisibleFileCount == 0
            else -> false
        }
        if (isChromeCompactForIme ||
            (dest == ExplorerDestination.HOME && !isSearching) ||
            hideForEmptyState
        ) {
            dc.updateNautilusPill(visible = false, text = "", isSelectionMode = false)
            return
        }

        if (dest == ExplorerDestination.TRASH) {
            val summary = trashSummaryText ?: run {
                val visibleAll = TrashManager.entriesLiveData.value.orEmpty().let { all ->
                    if (optimisticallyHiddenTrashIds.isNotEmpty()) {
                        all.filterNot { it.id in optimisticallyHiddenTrashIds }
                    } else {
                        all
                    }
                }
                if (visibleAll.isEmpty()) "" else {
                    val totalSize = visibleAll.sumOf { it.sizeBytes.coerceAtLeast(0L) }
                    val sizeStr = totalSize.asFileSize().formatHumanReadable(requireContext())
                    getQuantityString(R.plurals.home_trash_subtitle_format, visibleAll.size, visibleAll.size, sizeStr)
                }
            }
            dc.updateNautilusPill(visible = summary.isNotEmpty(), text = summary, isSelectionMode = false)
            return
        }

        val selected = viewModel.selectedFiles
        if (selected.isNotEmpty()) {
            val regularBytes = DesktopInteractionLogic.computeSelectedRegularFileBytes(
                selected.map { it.attributes.size() to it.attributes.isDirectory }
            )
            val selText = if (regularBytes != null) {
                "${getString(R.string.desktop_status_selected_only, selected.size)} · ${regularBytes.asFileSize().formatHumanReadable(requireContext())}"
            } else {
                getString(R.string.desktop_status_selected_only, selected.size)
            }
            dc.updateNautilusPill(visible = true, text = selText, isSelectionMode = true)
            return
        }

        val count = lastDesktopVisibleFileCount
        val base = if (isSearching) {
            getQuantityString(R.plurals.desktop_status_search_results, count, count)
        } else {
            getQuantityString(R.plurals.desktop_status_items_count, count, count)
        }
        val paneWidthDp = computeEstimatedDesktopPaneWidthDp(dualPaneHost?.isDesktopSidebarOpen() ?: true)
        val spacePart = if (dest == ExplorerDestination.DIRECTORY && !isSearching && paneWidthDp >= 340) {
            lastDesktopVolumeSpaceText
        } else {
            ""
        }
        val combined = if (spacePart.isNotEmpty()) "$base · $spacePart" else base
        dc.updateNautilusPill(visible = true, text = combined, isSelectionMode = false)
    }

    private fun refreshDesktopVolumeSpace() {
        if (desktopChrome == null) return
        volumeSpaceJob?.cancel()
        if (viewModel.destination != ExplorerDestination.DIRECTORY || !viewModel.hasTrail) {
            lastDesktopVolumeSpaceText = ""
            updateDesktopNautilusPill()
            return
        }
        val requestedPath = viewModel.currentPath
        if (requestedPath.isArchivePath) {
            lastDesktopVolumeSpaceText = getString(R.string.desktop_status_archive_readonly)
            updateDesktopNautilusPill()
            return
        }
        if (!requestedPath.isLinuxPath) {
            lastDesktopVolumeSpaceText = ""
            updateDesktopNautilusPill()
            return
        }
        val linuxStr = requestedPath.toString()
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath
        val volumeKey = DesktopInteractionLogic.normalizeLinuxVolumeKey(linuxStr, primaryRoot)
        val now = SystemClock.elapsedRealtime()
        val cached = volumeSpaceCache[volumeKey]
        if (cached != null && (now - cached.first) < VOLUME_SPACE_CACHE_TTL_MS) {
            lastDesktopVolumeSpaceText = cached.second
            updateDesktopNautilusPill()
            return
        }
        lastDesktopVolumeSpaceText = ""
        updateDesktopNautilusPill()
        val appCtx = requireContext().applicationContext
        volumeSpaceJob = viewLifecycleOwner.lifecycleScope.launch {
            val formatted = withContext(Dispatchers.IO) {
                withTimeoutOrNull(2500L) {
                    runCatching {
                        val probePath = if (linuxStr == "/") {
                            Environment.getRootDirectory().path
                        } else {
                            linuxStr
                        }
                        val f = File(probePath)
                        val total = f.totalSpace
                        if (total <= 0L) return@runCatching ""
                        val free = f.freeSpace.coerceAtLeast(0L)
                        appCtx.getString(
                            R.string.desktop_status_free_compact,
                            free.asFileSize().formatHumanReadable(appCtx)
                        )
                    }.getOrDefault("")
                }.orEmpty()
            }
            if (!isActive || !isAdded || desktopChrome == null) return@launch
            if (viewModel.destination != ExplorerDestination.DIRECTORY ||
                viewModel.currentPath != requestedPath
            ) {
                return@launch
            }
            if (formatted.isNotEmpty()) {
                volumeSpaceCache[volumeKey] = SystemClock.elapsedRealtime() to formatted
            }
            lastDesktopVolumeSpaceText = formatted
            updateDesktopNautilusPill()
        }
    }

    override fun onMouseDoubleClickPickableFile(file: FileItem) {
        val pick = viewModel.pickOptions ?: run {
            openFile(file)
            return
        }
        when (pick.mode) {
            PickOptions.Mode.OPEN_FILE -> pickFiles(fileItemSetOf(file))
            PickOptions.Mode.CREATE_FILE -> confirmReplaceFile(file)
            PickOptions.Mode.OPEN_DIRECTORY -> openFile(file)
        }
    }

    override fun onItemContextClick(file: FileItem, rawX: Float, rawY: Float): Boolean {
        val dc = desktopChrome ?: return false
        val pick = viewModel.pickOptions
        val selected = viewModel.selectedFiles
        val isMulti = selected.size > 1 && file in selected
        if (!isMulti && pick == null) {
            if (adapter.isFileSelectable(file)) {
                viewModel.replaceSelectedFiles(fileItemSetOf(file))
                adapter.selectionAnchorPath = file.path
            } else {
                viewModel.clearSelectedFiles()
            }
        }
        val popup = dc.createCursorAnchoredPopupMenu(rawX, rawY)
        val menu = popup.menu
        if (pick != null) {
            if (file.attributes.isDirectory) {
                menu.add(Menu.NONE, CTX_OPEN, 0, R.string.desktop_context_open)
            } else if (adapter.isFileSelectable(file)) {
                menu.add(
                    Menu.NONE,
                    CTX_PICK_CONFIRM,
                    0,
                    if (pick.mode == PickOptions.Mode.CREATE_FILE) R.string.save else R.string.select
                )
            }
            if (menu.size() == 0) return true
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    CTX_OPEN -> { openFile(file); true }
                    CTX_PICK_CONFIRM -> { onMouseDoubleClickPickableFile(file); true }
                    else -> false
                }
            }
            popup.show()
            return true
        }

        val canArchiveHere = viewModel.destination == ExplorerDestination.DIRECTORY &&
            !viewModel.currentPath.fileSystem.isReadOnly

        if (isMulti) {
            val targets = viewModel.selectedFiles.toCollection(fileItemSetOf())
            val anyRo = targets.any { it.path.fileSystem.isReadOnly }
            val allArchives = targets.all { it.path.isArchivePath }
            val allFav = FavoritesStore.areAllFavorites(requireContext(), targets)
            if (!anyRo) menu.add(Menu.NONE, CTX_CUT, 1, R.string.cut)
            menu.add(
                Menu.NONE,
                CTX_COPY,
                2,
                if (allArchives) R.string.file_list_select_action_extract else R.string.copy
            )
            menu.add(
                Menu.NONE,
                CTX_FAVORITE,
                3,
                if (allFav) R.string.action_remove_favorite else R.string.action_add_favorite
            )
            if (canArchiveHere && !allArchives) {
                menu.add(Menu.NONE, CTX_ARCHIVE, 4, R.string.file_item_action_archive)
            }
            menu.add(Menu.NONE, CTX_SHARE, 5, R.string.share)
            if (!anyRo) menu.add(Menu.NONE, CTX_DELETE, 6, R.string.delete)
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    CTX_CUT -> { cutFiles(targets); true }
                    CTX_COPY -> { copyFiles(targets); true }
                    CTX_FAVORITE -> { toggleFavoritesForSelection(targets); true }
                    CTX_ARCHIVE -> { showCreateArchiveDialog(targets); true }
                    CTX_SHARE -> { shareFiles(targets); true }
                    CTX_DELETE -> { confirmDeleteFiles(targets); true }
                    else -> false
                }
            }
            popup.show()
            return true
        }

        val isDir = file.attributes.isDirectory
        val isRo = file.path.fileSystem.isReadOnly
        val isArchive = file.path.isArchivePath
        val isFav = file.path.toUri().toString() in FavoritesStore.urisLiveData.value.orEmpty()
        menu.add(Menu.NONE, CTX_OPEN, 0, R.string.desktop_context_open)
        if (!isDir) menu.add(Menu.NONE, CTX_OPEN_WITH, 1, R.string.file_item_action_open_with)
        if (isDir && isTabBarVisible) menu.add(Menu.NONE, CTX_NEW_TAB, 2, R.string.action_open_in_new_tab)
        if (isDir && viewModel.pickOptions == null) {
            menu.add(
                Menu.NONE,
                CTX_OPEN_OTHER_PANE,
                2,
                if (isDualPaneActive) R.string.dual_pane_open_in_other else R.string.dual_pane_open_in_dual
            )
        }
        if (adapter.showOpenLocation && file.path.parent != null) {
            menu.add(Menu.NONE, CTX_OPEN_LOCATION, 3, R.string.action_open_location)
        }
        if (!isRo) menu.add(Menu.NONE, CTX_CUT, 4, R.string.cut)
        menu.add(Menu.NONE, CTX_COPY, 5, if (isArchive) R.string.file_item_action_extract else R.string.copy)
        if (!isRo) menu.add(Menu.NONE, CTX_RENAME, 6, R.string.rename)
        menu.add(Menu.NONE, CTX_FAVORITE, 7, if (isFav) R.string.action_remove_favorite else R.string.action_add_favorite)
        if (file.isArchiveFile) menu.add(Menu.NONE, CTX_EXTRACT, 8, R.string.file_item_action_extract)
        if (canArchiveHere && !isArchive) {
            menu.add(Menu.NONE, CTX_ARCHIVE, 9, R.string.file_item_action_archive)
        }
        menu.add(Menu.NONE, CTX_SHARE, 10, R.string.share)
        menu.add(Menu.NONE, CTX_COPY_PATH, 11, R.string.file_item_action_copy_path)
        if (isDir) menu.add(Menu.NONE, CTX_BOOKMARK, 12, R.string.file_item_action_add_bookmark)
        if (!isRo) menu.add(Menu.NONE, CTX_DELETE, 13, R.string.delete)
        menu.add(Menu.NONE, CTX_PROPERTIES, 14, R.string.file_item_action_properties)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                CTX_OPEN -> { viewModel.clearSelectedFiles(); openFile(file); true }
                CTX_OPEN_WITH -> { openFileWith(file); true }
                CTX_NEW_TAB -> { openInNewTab(file); true }
                CTX_OPEN_OTHER_PANE -> { openInOtherPane(file); true }
                CTX_OPEN_LOCATION -> { openFileLocation(file); true }
                CTX_CUT -> { cutFile(file); true }
                CTX_COPY -> { copyFile(file); true }
                CTX_RENAME -> { showRenameFileDialog(file); true }
                CTX_FAVORITE -> { toggleFavorite(file); true }
                CTX_EXTRACT -> { extractFile(file); true }
                CTX_ARCHIVE -> { showCreateArchiveDialog(file); true }
                CTX_SHARE -> { shareFile(file); true }
                CTX_COPY_PATH -> { copyPath(file); true }
                CTX_BOOKMARK -> { addBookmark(file); true }
                CTX_DELETE -> { confirmDeleteFile(file); true }
                CTX_PROPERTIES -> { showPropertiesDialog(file); true }
                else -> false
            }
        }
        popup.show()
        return true
    }

    private fun showDesktopEmptyAreaContextMenu(rawX: Float, rawY: Float) {
        val dc = desktopChrome ?: return
        if (viewModel.destination != ExplorerDestination.DIRECTORY || viewModel.searchState.isSearching) {
            return
        }
        if (viewModel.selectedFiles.isNotEmpty()) {
            viewModel.clearSelectedFiles()
        }
        val pick = viewModel.pickOptions
        val isRo = viewModel.currentPath.fileSystem.isReadOnly
        val popup = dc.createCursorAnchoredPopupMenu(rawX, rawY)
        val menu = popup.menu
        if (pick == null && !isRo) {
            menu.add(Menu.NONE, CTX_EMPTY_NEW_FOLDER, 0, R.string.desktop_context_new_folder)
            menu.add(Menu.NONE, CTX_EMPTY_NEW_FILE, 1, R.string.desktop_context_new_file)
            if (viewModel.pasteState.files.isNotEmpty()) {
                menu.add(Menu.NONE, CTX_EMPTY_PASTE, 2, R.string.desktop_context_paste)
            }
        }
        menu.add(Menu.NONE, CTX_EMPTY_REFRESH, 3, R.string.desktop_context_refresh)
        if (adapter.itemCount > 0 && (pick == null || pick.allowMultiple)) {
            menu.add(Menu.NONE, CTX_EMPTY_SELECT_ALL, 4, R.string.desktop_context_select_all)
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                CTX_EMPTY_NEW_FOLDER -> { showCreateDirectoryDialog(); true }
                CTX_EMPTY_NEW_FILE -> { showCreateFileDialog(); true }
                CTX_EMPTY_PASTE -> { pasteFiles(currentPath); true }
                CTX_EMPTY_REFRESH -> { refresh(); true }
                CTX_EMPTY_SELECT_ALL -> { selectAllFiles(); true }
                else -> false
            }
        }
        popup.show()
    }

    override fun isDragAndDropAllowed(): Boolean =
        viewModel.pickOptions == null &&
            (viewModel.destination == ExplorerDestination.DIRECTORY ||
                viewModel.destination == ExplorerDestination.RECENTS ||
                viewModel.destination == ExplorerDestination.FAVORITES)

    override fun currentDragSourceDestination(): ExplorerDestination = viewModel.destination

    override fun currentPaneId(): DualPaneLogic.PaneId = paneId

    override fun isDualPaneEnabledForMenu(): Boolean = isDualPaneActive

    override fun openInOtherPane(file: FileItem) {
        if (!file.attributes.isDirectory || viewModel.pickOptions != null) return
        dualPaneHost?.openPathInOtherPane(file.path, fromPane = paneId)
    }

    override fun onSpringLoadedFolderHoverOpen(file: FileItem) {
        if (!isAdded || view == null || !file.attributes.isDirectory) return
        dualPaneHost?.requestActivatePane(paneId)
        navigateTo(file.path)
    }

    private fun computePathVolumeKey(path: Path): String = when {
        path.isArchivePath -> "archive:${path.fileSystem}"
        path.isLinuxPath -> DesktopInteractionLogic.normalizeLinuxVolumeKey(
            path.toString(),
            Environment.getExternalStorageDirectory().absolutePath
        )
        path.isDocumentPath -> "document:${(path as? DocumentResolver.Path)?.treeUri ?: path.fileSystem}"
        path is SmbPath -> {
            val share = path.sharePath?.name.orEmpty()
            "smb:${path.authority}/$share"
        }
        else -> {
            val uri = runCatching { path.toUri() }.getOrNull()
            val authority = uri?.authority?.takeIf { it.isNotEmpty() } ?: path.fileSystem
            "${uri?.scheme ?: "other"}:$authority"
        }
    }

    // Zero-I/O pure string alias normalization for 60/120fps ACTION_DRAG_LOCATION hover paths (BLK-1).
    private fun fastNormalizedPathString(path: Path): String {
        if (path.isLinuxPath) {
            val extRoot = Environment.getExternalStorageDirectory().absolutePath
            return DualPaneLogic.normalizeAliasPath(path.toString(), extRoot)
        }
        return path.toUri().toString()
    }

    // Real canonical symlink resolution reserved strictly for final drop / cross-pane transfer execution.
    private fun canonicalPathString(path: Path): String {
        val extRoot = Environment.getExternalStorageDirectory().absolutePath
        if (path.isLinuxPath) {
            val real = runCatching { File(path.toString()).canonicalPath }.getOrNull()
            return DualPaneLogic.normalizeAliasPath(real ?: path.toString(), extRoot)
        }
        return path.toUri().toString()
    }

    private fun toDragSourceItems(
        files: List<FileItem>,
        includeTrashCheck: Boolean = false,
        resolveSymlinks: Boolean = false
    ): List<DesktopInteractionLogic.DragSourceItem> =
        files.map { file ->
            val p = file.path
            val norm = if (resolveSymlinks) canonicalPathString(p) else fastNormalizedPathString(p)
            val parentNorm = p.parent?.let {
                if (resolveSymlinks) canonicalPathString(it) else fastNormalizedPathString(it)
            }
            DesktopInteractionLogic.DragSourceItem(
                normalizedPath = norm,
                parentPath = parentNorm,
                volumeKey = computePathVolumeKey(p),
                isDirectory = file.attributes.isDirectory,
                isReadOnly = p.fileSystem.isReadOnly,
                isArchive = p.isArchivePath,
                canTrash = if (includeTrashCheck) TrashManager.isTrashablePathFast(p) else false
            )
        }

    fun buildFastDragSourceItems(files: List<FileItem>): List<DesktopInteractionLogic.DragSourceItem> =
        toDragSourceItems(files, includeTrashCheck = false, resolveSymlinks = false)

    fun buildCanonicalDragSourceItems(files: List<FileItem>): List<DesktopInteractionLogic.DragSourceItem> =
        toDragSourceItems(files, includeTrashCheck = false, resolveSymlinks = true)

    fun fastNormalizedDirectoryPathStringOrNull(): String? =
        currentDirectoryPathOrNull()?.let { fastNormalizedPathString(it) }

    override fun canAcceptDropOnDirectory(files: List<FileItem>, targetPath: Path): Boolean {
        if (viewModel.pickOptions != null || files.isEmpty()) return false
        val decision = DesktopInteractionLogic.validateDirectoryDrop(
            items = toDragSourceItems(files, includeTrashCheck = false, resolveSymlinks = false),
            targetPath = fastNormalizedPathString(targetPath),
            targetVolumeKey = computePathVolumeKey(targetPath),
            targetIsReadOnly = targetPath.fileSystem.isReadOnly
        )
        return decision.operation == DesktopInteractionLogic.DropOperation.MOVE ||
            decision.operation == DesktopInteractionLogic.DropOperation.COPY
    }

    fun canAcceptDropOnTrash(files: List<FileItem>): Boolean {
        if (viewModel.pickOptions != null || files.isEmpty()) return false
        return DesktopInteractionLogic.validateTrashDrop(
            toDragSourceItems(files, includeTrashCheck = true, resolveSymlinks = false)
        ).operation == DesktopInteractionLogic.DropOperation.TRASH
    }

    override fun onDropFilesOnDirectory(files: List<FileItem>, targetPath: Path) {
        onDropFilesOnDirectoryFromHost(
            DesktopDragPayload(files = files, sourceDestination = viewModel.destination, sourcePaneId = paneId, isTouchDrag = false),
            targetPath
        )
    }

    fun onDropFilesOnDirectoryFromHost(payload: DesktopDragPayload, targetPath: Path) {
        val files = payload.files
        if (viewModel.pickOptions != null || files.isEmpty()) return
        viewLifecycleOwner.lifecycleScope.launch {
            val (sourceItems, canonicalTarget) = withContext(Dispatchers.IO) {
                toDragSourceItems(files, includeTrashCheck = false, resolveSymlinks = true) to
                    canonicalPathString(targetPath)
            }
            if (!isAdded || view == null) return@launch
            val decision = DesktopInteractionLogic.validateDirectoryDrop(
                items = sourceItems,
                targetPath = canonicalTarget,
                targetVolumeKey = computePathVolumeKey(targetPath),
                targetIsReadOnly = targetPath.fileSystem.isReadOnly
            )
            when (decision.operation) {
                DesktopInteractionLogic.DropOperation.REJECT_READ_ONLY -> {
                    showToast(R.string.desktop_drop_readonly)
                }
                DesktopInteractionLogic.DropOperation.REJECT_INVALID -> {
                    showToast(R.string.desktop_drop_invalid)
                }
                DesktopInteractionLogic.DropOperation.MOVE,
                DesktopInteractionLogic.DropOperation.COPY -> {
                    val allowedSet = decision.actionablePaths.toHashSet()
                    val actionableFiles = files.filterIndexed { i, _ ->
                        sourceItems.getOrNull(i)?.normalizedPath in allowedSet
                    }
                    if (actionableFiles.isEmpty()) return@launch
                    val canMove = actionableFiles.none { it.path.fileSystem.isReadOnly || it.path.isArchivePath }
                    if (payload.isTouchDrag) {
                        showTouchDropConfirmationSheet(
                            actionableFiles = actionableFiles,
                            targetPath = targetPath,
                            canMove = canMove,
                            sourcePaneId = payload.sourcePaneId
                        )
                        return@launch
                    }
                    val hostCtrl = dualPaneHost?.isCtrlKeyHeld() == true
                    val hostShift = dualPaneHost?.isShiftKeyHeld() == true
                    val isMove = when {
                        hostCtrl -> false
                        hostShift && canMove -> true
                        else -> decision.operation == DesktopInteractionLogic.DropOperation.MOVE
                    }
                    executeDropJob(actionableFiles, targetPath, isMove, payload.sourcePaneId)
                }
                else -> Unit
            }
        }
    }

    private fun showTouchDropConfirmationSheet(
        actionableFiles: List<FileItem>,
        targetPath: Path,
        canMove: Boolean,
        sourcePaneId: DualPaneLogic.PaneId
    ) {
        val targetName = targetPath.name.takeIf { it.isNotBlank() } ?: targetPath.toUserFriendlyString()
        com.masticshell.android.files.ui.Md3ActionSheetDialog.builder(requireContext())
            .title(getString(R.string.dual_pane_drop_sheet_title, actionableFiles.size, targetName))
            .group {
                action(
                    titleRes = R.string.dual_pane_drop_copy_here,
                    iconRes = R.drawable.copy_icon_control_normal_24dp,
                    onClick = { executeDropJob(actionableFiles, targetPath, isMove = false, sourcePaneId) }
                )
                if (canMove) {
                    action(
                        titleRes = R.string.dual_pane_drop_move_here,
                        iconRes = R.drawable.cut_icon_control_normal_24dp,
                        onClick = { executeDropJob(actionableFiles, targetPath, isMove = true, sourcePaneId) }
                    )
                }
            }
            .show()
    }

    private fun executeDropJob(
        actionableFiles: List<FileItem>,
        targetPath: Path,
        isMove: Boolean,
        sourcePaneId: DualPaneLogic.PaneId
    ) {
        val sourcePaths = makePathListForJob(actionableFiles.toCollection(fileItemSetOf()))
        AppLogStore.logActivity(
            requireContext(),
            if (isMove) "DND_MOVE" else "DND_COPY",
            "${if (isMove) "Move" else "Copy"} ${sourcePaths.size} item(s) -> ${targetPath.toUserFriendlyString()}"
        )
        if (isMove) {
            FileJobService.move(sourcePaths, targetPath, requireContext())
        } else {
            FileJobService.copy(sourcePaths, targetPath, requireContext())
        }
        dualPaneHost?.clearSelectionInPane(sourcePaneId) ?: viewModel.clearSelectedFiles()
    }

    fun onDropFilesOnTrashFromHost(files: List<FileItem>) {
        if (viewModel.pickOptions != null || files.isEmpty()) return
        val decision = DesktopInteractionLogic.validateTrashDrop(
            toDragSourceItems(files, includeTrashCheck = true)
        )
        when (decision.operation) {
            DesktopInteractionLogic.DropOperation.TRASH -> {
                confirmDeleteFiles(files.toCollection(fileItemSetOf()))
            }
            DesktopInteractionLogic.DropOperation.REJECT_UNTRASHABLE -> {
                showToast(R.string.desktop_drop_trash_local_only)
            }
            else -> Unit
        }
    }

    // region Dual-Panel Pane Integration, Compact Header, Compare & Container Drag/Drop

    private val paneDragHandler = Handler(Looper.getMainLooper())
    private var springLoadRunnable: Runnable? = null
    private var pendingSpringHoverPath: Path? = null
    private var lastAutoOpenedPathStr: String? = null
    private var lastAutoOpenedElapsedMs: Long = 0L
    private var lastAutoOpenedDragX: Float = Float.NaN
    private var lastAutoOpenedDragY: Float = Float.NaN
    private var pointerMovedSinceAutoOpen: Boolean = true
    private var isPaneDropBorderHighlighted: Boolean = false

    private fun setupPaneContainerDragDrop() {
        val touchSlopPx = android.view.ViewConfiguration.get(requireContext()).scaledTouchSlop.toFloat()
        val autoScrollZonePx = (48f * resources.displayMetrics.density).roundToInt()
        val autoScrollStepPx = (14f * resources.displayMetrics.density).roundToInt()

        binding.contentLayout.setOnDragListener { _, event ->
            val payload = event.localState as? DesktopDragPayload ?: return@setOnDragListener false
            if (viewModel.pickOptions != null) return@setOnDragListener false
            when (event.action) {
                android.view.DragEvent.ACTION_DRAG_STARTED -> {
                    lastAutoOpenedPathStr = null
                    pointerMovedSinceAutoOpen = true
                    true
                }
                android.view.DragEvent.ACTION_DRAG_LOCATION -> {
                    if (viewModel.destination != ExplorerDestination.DIRECTORY) {
                        cancelPaneDragHover()
                        setPaneDropBorderHighlight(false)
                        return@setOnDragListener true
                    }
                    if (!pointerMovedSinceAutoOpen && !lastAutoOpenedDragX.isNaN()) {
                        val dist = kotlin.math.hypot(
                            (event.x - lastAutoOpenedDragX).toDouble(),
                            (event.y - lastAutoOpenedDragY).toDouble()
                        )
                        if (dist > touchSlopPx) {
                            pointerMovedSinceAutoOpen = true
                        }
                    }

                    val rv = binding.recyclerView
                    val rvX = event.x - binding.swipeRefreshLayout.left - rv.left
                    val rvY = event.y - binding.swipeRefreshLayout.top - rv.top

                    // Smooth edge auto-scroll during drag
                    if (rv.height > autoScrollZonePx * 2) {
                        if (rvY in 0f..autoScrollZonePx.toFloat() && rv.canScrollVertically(-1)) {
                            rv.scrollBy(0, -autoScrollStepPx)
                        } else if (rvY >= rv.height - autoScrollZonePx && rvY <= rv.height && rv.canScrollVertically(1)) {
                            rv.scrollBy(0, autoScrollStepPx)
                        }
                    }

                    val child = rv.findChildViewUnder(rvX, rvY)
                    val hoveredFile = child?.let {
                        val pos = rv.getChildAdapterPosition(it)
                        if (pos != RecyclerView.NO_POSITION && pos in adapter.list.indices) {
                            adapter.list[pos]
                        } else {
                            null
                        }
                    }

                    if (hoveredFile != null && hoveredFile.attributes.isDirectory &&
                        canAcceptDropOnDirectory(payload.files, hoveredFile.path)
                    ) {
                        setPaneDropBorderHighlight(false)
                        adapter.setExternalDragHoveredPath(hoveredFile.path)
                        armSpringLoadedHoverIfAllowed(hoveredFile, payload, event.x, event.y)
                    } else {
                        cancelPaneDragHover()
                        val curDir = currentDirectoryPathOrNull()
                        val canDropOnPaneDir = curDir != null && canAcceptDropOnDirectory(payload.files, curDir)
                        setPaneDropBorderHighlight(canDropOnPaneDir)
                    }
                    true
                }
                android.view.DragEvent.ACTION_DRAG_EXITED -> {
                    cancelPaneDragHover()
                    setPaneDropBorderHighlight(false)
                    true
                }
                android.view.DragEvent.ACTION_DROP -> {
                    val hoveredPath = pendingSpringHoverPath ?: adapter.currentDragHoveredPath()
                    cancelPaneDragHover()
                    setPaneDropBorderHighlight(false)
                    if (viewModel.destination != ExplorerDestination.DIRECTORY) return@setOnDragListener false
                    val targetPath = hoveredPath ?: currentDirectoryPathOrNull() ?: return@setOnDragListener false
                    dualPaneHost?.requestActivatePane(paneId)
                    onDropFilesOnDirectoryFromHost(payload, targetPath)
                    true
                }
                android.view.DragEvent.ACTION_DRAG_ENDED -> {
                    cancelPaneDragHover()
                    setPaneDropBorderHighlight(false)
                    lastAutoOpenedPathStr = null
                    pointerMovedSinceAutoOpen = true
                    true
                }
                else -> true
            }
        }
    }

    private fun armSpringLoadedHoverIfAllowed(
        folder: FileItem,
        payload: DesktopDragPayload,
        dragX: Float,
        dragY: Float
    ) {
        if (pendingSpringHoverPath == folder.path) return
        springLoadRunnable?.let { paneDragHandler.removeCallbacks(it) }
        springLoadRunnable = null
        pendingSpringHoverPath = folder.path

        val draggedDirs = payload.files
            .filter { it.attributes.isDirectory }
            .map { fastNormalizedPathString(it.path) }
        val elapsed = SystemClock.elapsedRealtime() - lastAutoOpenedElapsedMs
        val hoveredFast = fastNormalizedPathString(folder.path)
        val allowed = DualPaneLogic.shouldAutoOpenHoverFolder(
            hoveredPath = hoveredFast,
            isDirectory = true,
            draggedDirectoryPaths = draggedDirs,
            lastAutoOpenedPath = lastAutoOpenedPathStr,
            elapsedSinceLastAutoOpenMs = elapsed,
            pointerMovedSinceLastAutoOpen = pointerMovedSinceAutoOpen
        )
        if (!allowed) return

        val runnable = Runnable {
            springLoadRunnable = null
            if (!isAdded || view == null || pendingSpringHoverPath != folder.path) return@Runnable
            lastAutoOpenedPathStr = hoveredFast
            lastAutoOpenedElapsedMs = SystemClock.elapsedRealtime()
            lastAutoOpenedDragX = dragX
            lastAutoOpenedDragY = dragY
            pointerMovedSinceAutoOpen = false
            pendingSpringHoverPath = null
            adapter.setExternalDragHoveredPath(null)
            onSpringLoadedFolderHoverOpen(folder)
        }
        springLoadRunnable = runnable
        paneDragHandler.postDelayed(runnable, DualPaneLogic.SPRING_LOAD_HOVER_DELAY_MS)
    }

    private fun cancelPaneDragHover() {
        cancelTabHoverSwitch()
        springLoadRunnable?.let { paneDragHandler.removeCallbacks(it) }
        springLoadRunnable = null
        pendingSpringHoverPath = null
        if (this::adapter.isInitialized) {
            adapter.setExternalDragHoveredPath(null)
        }
    }

    private fun setPaneDropBorderHighlight(highlighted: Boolean) {
        if (isPaneDropBorderHighlighted == highlighted) return
        isPaneDropBorderHighlighted = highlighted
        applyActivePaneVisualState()
    }

    private fun setupPhoneCompactDualHeader() {
        val header = binding.phoneDualHeaderBinding ?: return
        header.paneCompactUpButton.setOnClickListener {
            dualPaneHost?.requestActivatePane(paneId)
            navigateUp()
        }
        header.paneCompactNewTabButton.setOnClickListener {
            dualPaneHost?.requestActivatePane(paneId)
            openNewHomeTab()
        }
        header.paneCompactMoreButton.setOnClickListener {
            dualPaneHost?.requestActivatePane(paneId)
            showMoreOptionsDialog()
        }
        val compactAdapter = TabBarAdapter(
            isDesktopStyle = false,
            isPhoneDualCompactStyle = true,
            onSelectTab = { idx ->
                dualPaneHost?.requestActivatePane(paneId)
                onTabSelected(idx)
            },
            onActiveTabClicked = { anchor ->
                dualPaneHost?.requestActivatePane(paneId)
                showCompactPathJumpMenu(anchor)
            },
            onCloseTab = { idx ->
                dualPaneHost?.requestActivatePane(paneId)
                onTabClosed(idx)
            },
            onDuplicateTab = { idx ->
                dualPaneHost?.requestActivatePane(paneId)
                onTabDuplicated(idx)
            },
            onCloseOtherTabs = { idx ->
                dualPaneHost?.requestActivatePane(paneId)
                onCloseOtherTabs(idx)
            }
        )
        phoneCompactTabAdapter = compactAdapter
        header.paneCompactTabsRecyclerView.layoutManager =
            LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        header.paneCompactTabsRecyclerView.adapter = compactAdapter
        setupTabStripDragHover(header.paneCompactTabsRecyclerView)
        expandTouchTargetMin48dp(header.paneCompactNewTabButton)
    }

    private fun expandTouchTargetMin48dp(target: View) {
        val parent = target.parent as? View ?: return
        val minPx = (48f * resources.displayMetrics.density).roundToInt()
        parent.post {
            if (!isAdded || !target.isAttachedToWindow) return@post
            val rect = android.graphics.Rect()
            target.getHitRect(rect)
            val dx = ((minPx - rect.width()) / 2).coerceAtLeast(0)
            val dy = ((minPx - rect.height()) / 2).coerceAtLeast(0)
            if (dx > 0 || dy > 0) {
                rect.inset(-dx, -dy)
                parent.touchDelegate = android.view.TouchDelegate(rect, target)
            }
        }
    }

    private var appBarExpandHackListener: AppBarLayoutExpandHackListener? = null
    private var phoneRecyclerWidthListener: View.OnLayoutChangeListener? = null
    private var tabHoverSwitchRunnable: Runnable? = null
    private var pendingHoverTabIndex: Int = RecyclerView.NO_POSITION

    private fun setupTabStripDragHover(tabRv: RecyclerView) {
        tabRv.setOnDragListener { _, event ->
            val payload = event.localState as? DesktopDragPayload ?: return@setOnDragListener false
            if (viewModel.pickOptions != null) return@setOnDragListener false
            when (event.action) {
                android.view.DragEvent.ACTION_DRAG_STARTED -> true
                android.view.DragEvent.ACTION_DRAG_LOCATION -> {
                    val child = tabRv.findChildViewUnder(event.x, event.y)
                    val pos = child?.let { tabRv.getChildAdapterPosition(it) } ?: RecyclerView.NO_POSITION
                    if (pos != RecyclerView.NO_POSITION && pos != viewModel.activeTabIndex) {
                        if (pendingHoverTabIndex != pos) {
                            cancelTabHoverSwitch()
                            pendingHoverTabIndex = pos
                            val r = Runnable {
                                tabHoverSwitchRunnable = null
                                val targetIdx = pendingHoverTabIndex
                                pendingHoverTabIndex = RecyclerView.NO_POSITION
                                if (isAdded && view != null && targetIdx != RecyclerView.NO_POSITION) {
                                    dualPaneHost?.requestActivatePane(paneId)
                                    onTabSelected(targetIdx)
                                }
                            }
                            tabHoverSwitchRunnable = r
                            paneDragHandler.postDelayed(r, DualPaneLogic.TAB_HOVER_SWITCH_DELAY_MS)
                        }
                    } else {
                        cancelTabHoverSwitch()
                    }
                    true
                }
                android.view.DragEvent.ACTION_DROP -> {
                    val child = tabRv.findChildViewUnder(event.x, event.y)
                    val pos = child?.let { tabRv.getChildAdapterPosition(it) } ?: RecyclerView.NO_POSITION
                    cancelTabHoverSwitch()
                    if (pos != RecyclerView.NO_POSITION) {
                        dualPaneHost?.onPaneDragDroppedOnTab(paneId, pos, payload)
                        true
                    } else {
                        false
                    }
                }
                android.view.DragEvent.ACTION_DRAG_EXITED,
                android.view.DragEvent.ACTION_DRAG_ENDED -> {
                    cancelTabHoverSwitch()
                    true
                }
                else -> true
            }
        }
    }

    private fun cancelTabHoverSwitch() {
        tabHoverSwitchRunnable?.let { paneDragHandler.removeCallbacks(it) }
        tabHoverSwitchRunnable = null
        pendingHoverTabIndex = RecyclerView.NO_POSITION
    }

    private fun showCompactPathJumpMenu(anchor: View) {
        val trail = viewModel.currentTrailData
        if (viewModel.destination != ExplorerDestination.DIRECTORY || trail == null) {
            showNavigateToPathDialog()
            return
        }
        activePopupMenu?.dismiss()
        val popup = androidx.appcompat.widget.PopupMenu(anchor.context, anchor)
        activePopupMenu = popup
        val rootMap = NavigationRootMapLiveData.value.orEmpty()
        trail.trail.forEachIndexed { idx, path ->
            val label = rootMap[path]?.getName(anchor.context) ?: path.name.ifBlank { "/" }
            popup.menu.add(Menu.NONE, idx, idx, label)
        }
        popup.setOnMenuItemClickListener { item ->
            trail.trail.getOrNull(item.itemId)?.let { navigateTo(it) }
            true
        }
        popup.setOnDismissListener { if (activePopupMenu === popup) activePopupMenu = null }
        popup.show()
    }

    private fun updatePhoneCompactDualHeader() {
        val header = binding.phoneDualHeaderBinding ?: return
        val canUp = when (viewModel.destination) {
            ExplorerDestination.HOME -> false
            ExplorerDestination.RECENTS, ExplorerDestination.FAVORITES, ExplorerDestination.TRASH -> true
            ExplorerDestination.DIRECTORY -> viewModel.canNavigateUpBreadcrumb || canReturnHomeFromDirectory()
        }
        header.paneCompactUpButton.isEnabled = canUp
        header.paneCompactUpButton.alpha = if (canUp) 1f else 0.34f
        header.paneCompactTabsRecyclerView.isVisible = isDualPaneActive
    }

    private fun setupCompareBannerUi() {
        val banner = binding.compareBannerBinding ?: return
        banner.dualPaneCompareSelectDiffsButton.setOnClickListener {
            dualPaneHost?.requestSelectCompareDifferences(paneId)
        }
        banner.dualPaneCompareNextDiffButton.setOnClickListener {
            dualPaneHost?.requestJumpNextCompareDifference(paneId)
        }
        banner.dualPaneCompareCloseButton.setOnClickListener {
            dualPaneHost?.dualPaneViewModel?.setCompareMode(false)
        }
        expandTouchTargetMin48dp(banner.dualPaneCompareCloseButton)
    }

    private fun updateCompareBannerUi() {
        val banner = binding.compareBannerBinding ?: return
        val dpVm = dualPaneHost?.dualPaneViewModel
        // Keep Compare banner consistently visible on BOTH panes while Compare Mode is active
        // (slightly dimmed on inactive pane) so tapping the inactive pane never causes a jump (MAJ-9).
        val show = isDualPaneActive && dpVm?.isCompareMode == true
        banner.dualPaneCompareBanner.isVisible = show
        if (!show) return
        banner.dualPaneCompareBanner.alpha = if (isActivePane) 1f else 0.72f

        // Single 40dp row on normal phones & wide panes (>=320dp); compact 2-row only on narrow <320dp desktop panes.
        val isNarrowPane = isDesktopSplitLayout &&
            computeEstimatedDesktopPaneWidthDp(dualPaneHost?.isDesktopSidebarOpen() ?: true) < 320
        val actionsRow = banner.dualPaneCompareActionsRow
        if (isNarrowPane) {
            if (actionsRow.parent !== banner.dualPaneCompareWrappedHost) {
                (actionsRow.parent as? ViewGroup)?.removeView(actionsRow)
                banner.dualPaneCompareWrappedHost.addView(actionsRow)
            }
            banner.dualPaneCompareWrappedHost.isVisible = true
        } else {
            if (actionsRow.parent !== banner.dualPaneCompareTopRow) {
                (actionsRow.parent as? ViewGroup)?.removeView(actionsRow)
                val closeIdx = banner.dualPaneCompareTopRow.indexOfChild(banner.dualPaneCompareCloseButton)
                val insertIdx = if (closeIdx >= 0) closeIdx else banner.dualPaneCompareTopRow.childCount
                banner.dualPaneCompareTopRow.addView(actionsRow, insertIdx)
            }
            banner.dualPaneCompareWrappedHost.isVisible = false
        }

        val result = dpVm.compareResult
        val summary = if (isPrimaryPane) result?.primary else result?.secondary
        if (summary == null) {
            banner.dualPaneCompareSummaryText.setText(R.string.dual_pane_compare_short)
            banner.dualPaneCompareSelectDiffsButton.isVisible = false
            banner.dualPaneCompareNextDiffButton.isVisible = false
            banner.dualPaneCompareWrappedHost.isVisible = false
            return
        }
        val diffs = summary.totalActionableDiffs
        val otherDiffs = summary.differentSizeCount + summary.typeMismatchCount
        if (diffs == 0 && summary.typeMismatchCount == 0) {
            banner.dualPaneCompareSummaryText.setText(R.string.dual_pane_compare_summary_identical)
        } else {
            val parts = ArrayList<String>(3)
            if (summary.uniqueCount > 0) {
                parts += getQuantityString(
                    R.plurals.dual_pane_compare_unique_count,
                    summary.uniqueCount,
                    summary.uniqueCount
                )
            }
            if (summary.newerCount > 0) {
                parts += getQuantityString(
                    R.plurals.dual_pane_compare_newer_count,
                    summary.newerCount,
                    summary.newerCount
                )
            }
            if (otherDiffs > 0) {
                parts += getQuantityString(
                    R.plurals.dual_pane_compare_diff_count,
                    otherDiffs,
                    otherDiffs
                )
            }
            banner.dualPaneCompareSummaryText.text = parts.joinToString(" · ")
        }
        val hasButtons = diffs > 0 || summary.typeMismatchCount > 0
        banner.dualPaneCompareSelectDiffsButton.isVisible = diffs > 0
        banner.dualPaneCompareNextDiffButton.isVisible = hasButtons
        if (!hasButtons) {
            banner.dualPaneCompareWrappedHost.isVisible = false
        }
    }

    private fun applyDualPaneVisualState(enabled: Boolean) {
        if (!isAdded || view == null || !this::binding.isInitialized) return
        if (isDesktopSplitLayout) {
            binding.desktopTabStrip?.setCompactTabMode(enabled)
            desktopChrome?.setPaneChromeCapabilities(
                allowSidebarToggle = isPrimaryPane,
                allowTransfers = isPrimaryPane,
                allowDualPaneToggle = isPrimaryPane && !enabled && viewModel.pickOptions == null
            )
            desktopChrome?.setSidebarOpen(dualPaneHost?.isDesktopSidebarOpen() ?: true)
            updateDesktopToolbarActions()
        } else {
            binding.appBarLayout?.isVisible = !enabled
            binding.phoneDualHeaderBinding?.phoneDualPaneHeader?.isVisible = enabled
            if (this::adapter.isInitialized) {
                adapter.isCompactDualPaneMobile = enabled
            }
            if (enabled) {
                val colors = desktopChromeColors ?: DesktopChromeColors.resolve(requireContext()).also {
                    desktopChromeColors = it
                }
                binding.phonePaneCard?.apply {
                    radius = 16f * resources.displayMetrics.density
                    setCardBackgroundColor(colors.cardSurface)
                }
                binding.phoneDualHeaderBinding?.phoneDualPaneHeader
                    ?.setBackgroundColor(colors.columnHeaderSurface)
                binding.speedDialView?.close(false)
                binding.speedDialView?.isVisible = false
                binding.persistentBarLayout.fitsSystemWindows = false
                binding.coordinatorLayout?.fitsSystemWindows = false
                (binding.contentLayout as? CoordinatorScrollingFrameLayout)?.handleWindowInsets = false
                // Detach AppBarLayout.ScrollingViewBehavior while appBarLayout is GONE so CoordinatorLayout
                // does not preserve the old 540px single-pane AppBar top offset inside PRIMARY!
                (binding.contentLayout.layoutParams as? androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams)?.let { lp ->
                    if (lp.behavior != null) {
                        lp.behavior = null
                        binding.contentLayout.layoutParams = lp
                    }
                }
                binding.contentLayout.translationY = 0f
                binding.recyclerView.setOnApplyWindowInsetsListener(null)
                lastBottomSystemInsetPx = 0
                val pad8 = (8f * resources.displayMetrics.density).roundToInt()
                binding.recyclerView.updatePaddingRelative(bottom = pad8)
                phoneFastScroller?.setPadding(0, 0, 0, 0)
                binding.contentLayout.updatePaddingRelative(top = 0, bottom = 0)
                binding.contentLayout.requestLayout()
                if (this::homeController.isInitialized) {
                    homeController.setBottomPadding(pad8)
                }
                binding.trashBinding.trashRecyclerView.updatePaddingRelative(bottom = pad8)
                updateUndoPillMargins()
            } else {
                binding.phonePaneCard?.apply {
                    radius = 0f
                    strokeWidth = 0
                    setCardBackgroundColor(Color.TRANSPARENT)
                }
                binding.persistentBarLayout.fitsSystemWindows = true
                binding.coordinatorLayout?.fitsSystemWindows = true
                (binding.contentLayout as? CoordinatorScrollingFrameLayout)?.handleWindowInsets = true
                (binding.contentLayout.layoutParams as? androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams)?.let { lp ->
                    if (lp.behavior == null) {
                        lp.behavior = (binding.contentLayout as? CoordinatorScrollingFrameLayout)?.behavior
                            ?: com.google.android.material.appbar.AppBarLayout.ScrollingViewBehavior()
                        binding.contentLayout.layoutParams = lp
                    }
                }
                binding.appBarLayout?.setExpanded(true, false)
                phoneFastScrollerInsetsListener?.let {
                    binding.recyclerView.setOnApplyWindowInsetsListener(it)
                }
                binding.recyclerView.updatePaddingRelative(bottom = initialPhoneRecyclerBottomPaddingPx)
                val showFab = viewModel.pickOptions == null &&
                    viewModel.destination == ExplorerDestination.DIRECTORY
                binding.speedDialView?.isVisible = showFab
                binding.contentLayout.requestLayout()
                ViewCompat.requestApplyInsets(binding.contentLayout)
                ViewCompat.requestApplyInsets(binding.recyclerView)
            }
            setHasOptionsMenu(isPrimaryPane && !enabled)
            if (isPrimaryPane && !enabled) {
                binding.toolbar?.let { (activity as? AppCompatActivity)?.setSupportActionBar(it) }
            }
            updatePhoneCompactDualHeader()
            updateOverlayToolbar()
            updateBottomToolbar()
        }
        if (this::adapter.isInitialized && adapter.itemCount > 0) {
            adapter.notifyItemRangeChanged(0, adapter.itemCount, FileListAdapter.PAYLOAD_STATE_CHANGED)
        }
        applyActivePaneVisualState()
        updateCompareBannerUi()
        updateSpanCount()
        publishPaneSnapshotToHost()
    }

    private fun applyActivePaneVisualState() {
        if (!isAdded || view == null || !this::binding.isInitialized) return
        val active = isActivePane
        val dualOn = isDualPaneActive
        if (isDesktopSplitLayout) {
            val colors = desktopChromeColors ?: return
            val highlightBorder = (dualOn && active) || isPaneDropBorderHighlighted
            val borderColor = if (highlightBorder) colors.activePaneBorder else colors.cardBorder
            val card = binding.desktopContentCardLayout
            if (card != null) {
                card.setActiveBorderStyle(highlightBorder, borderColor)
                chromeTabStripDecoration?.setActiveBorderStyle(highlightBorder, borderColor)
                val targetTopMargin = if (binding.tabBarContainer.isVisible) -card.strokeWidthPx else 0
                val lp = card.layoutParams as? ViewGroup.MarginLayoutParams
                if (lp != null && lp.topMargin != targetTopMargin) {
                    lp.topMargin = targetTopMargin
                    card.layoutParams = lp
                }
                syncDesktopActiveTabCutout()
                binding.tabBarRecyclerView.invalidateItemDecorations()
            }
            desktopChrome?.setActivePaneVisual(!dualOn || active)
        } else {
            val card = binding.phonePaneCard
            if (dualOn && card != null) {
                val colors = desktopChromeColors ?: DesktopChromeColors.resolve(requireContext()).also {
                    desktopChromeColors = it
                }
                val d = resources.displayMetrics.density
                val highlight = active || isPaneDropBorderHighlighted
                card.strokeWidth = if (highlight) {
                    (1.5f * d).roundToInt().coerceAtLeast(2)
                } else {
                    (1f * d).roundToInt().coerceAtLeast(1)
                }
                card.strokeColor = if (highlight) colors.activePaneBorder else colors.cardBorder
            }
            binding.phoneDualHeaderBinding?.phoneDualPaneHeader?.alpha = if (active) 1f else 0.78f
        }
    }

    private fun computeDisplayTitleForCurrent(): String = when (viewModel.destination) {
        ExplorerDestination.HOME -> getString(R.string.home_title)
        ExplorerDestination.RECENTS -> getString(R.string.home_recents_title)
        ExplorerDestination.FAVORITES -> getString(R.string.favorites_title)
        ExplorerDestination.TRASH -> getString(R.string.trash_title)
        ExplorerDestination.DIRECTORY -> {
            if (viewModel.hasTrail) {
                val p = viewModel.currentPath
                NavigationRootMapLiveData.value?.get(p)?.getName(requireContext())
                    ?: p.name.ifBlank { p.toUserFriendlyString() }
            } else {
                getString(R.string.file_list_title)
            }
        }
    }

    private fun publishPaneSnapshotToHost() {
        val dpVm = dualPaneHost?.dualPaneViewModel ?: return
        if (!isAdded || view == null) return
        val dest = viewModel.destination
        val path = if (viewModel.hasTrail) viewModel.currentPath else null
        val selected = viewModel.selectedFiles
        val snapshot = DualPaneViewModel.PaneStateSnapshot(
            paneId = paneId,
            destination = dest,
            currentPath = path,
            displayTitle = computeDisplayTitleForCurrent(),
            isCurrentDirReadOnly = path?.fileSystem?.isReadOnly == true,
            isLoading = viewModel.fileListLiveData.value is Loading && dest == ExplorerDestination.DIRECTORY,
            isSearching = viewModel.searchState.isSearching,
            searchQuery = viewModel.searchViewQuery,
            selectedCount = selected.size,
            anySelectedReadOnly = selected.any { it.path.fileSystem.isReadOnly },
            allSelectedArchive = selected.isNotEmpty() && selected.all { it.path.isArchivePath },
            canNavigateUp = dest != ExplorerDestination.HOME &&
                (viewModel.canNavigateUpBreadcrumb || canReturnHomeFromDirectory()),
            tabCount = viewModel.tabsLiveData.value?.size ?: 1
        )
        dpVm.updatePaneSnapshot(snapshot)
        if (!isDesktopSplitLayout && isDualPaneActive) {
            updatePhoneCompactDualHeader()
        }
    }

    fun pushCompareEntriesToHost() {
        val dpVm = dualPaneHost?.dualPaneViewModel ?: return
        if (!dpVm.isCompareMode || !isAdded || view == null || !viewModel.hasTrail) return
        if (viewModel.destination != ExplorerDestination.DIRECTORY || viewModel.searchState.isSearching) {
            return
        }
        val pathUri = viewModel.currentPath.toUri().toString()
        val entries = adapter.list.map { item ->
            val isDir = item.attributes.isDirectory
            val size = if (isDir) 0L else runCatching { item.attributes.size() }.getOrDefault(0L)
            val mtime = if (isDir) 0L else runCatching {
                item.attributes.lastModifiedTime().toMillis()
            }.getOrDefault(0L)
            DualPaneCompareEngine.ComparableEntry(
                key = item.path.toUri().toString(),
                name = item.name,
                isDirectory = isDir,
                sizeBytes = size,
                lastModifiedMs = mtime
            )
        }
        dpVm.updatePaneCompareEntries(paneId, pathUri, entries)
    }

    fun selectCompareDifferencesInPane() {
        val result = dualPaneHost?.dualPaneViewModel?.compareResult ?: return
        val summary = if (isPrimaryPane) result.primary else result.secondary
        val diffKeys = DualPaneCompareEngine.selectDifferenceKeys(summary)
        if (diffKeys.isEmpty()) {
            showToast(R.string.dual_pane_compare_no_diffs)
            return
        }
        val matching = adapter.list.filter { it.path.toUri().toString() in diffKeys }
        if (matching.isEmpty()) {
            showToast(R.string.dual_pane_compare_no_diffs)
            return
        }
        viewModel.replaceSelectedFiles(matching.toCollection(fileItemSetOf()))
    }

    fun jumpToNextCompareDifferenceInPane() {
        val result = dualPaneHost?.dualPaneViewModel?.compareResult ?: return
        val summary = if (isPrimaryPane) result.primary else result.secondary
        val diffPositions = adapter.list.mapIndexedNotNull { idx, item ->
            val st = summary.statusByKey[item.path.toUri().toString()]
            if (st == DualPaneCompareEngine.CompareStatus.UNIQUE ||
                st == DualPaneCompareEngine.CompareStatus.NEWER ||
                st == DualPaneCompareEngine.CompareStatus.DIFFERENT_SIZE ||
                st == DualPaneCompareEngine.CompareStatus.TYPE_MISMATCH
            ) idx else null
        }
        if (diffPositions.isEmpty()) {
            showToast(R.string.dual_pane_compare_no_diffs)
            return
        }
        val nextPos = diffPositions.firstOrNull { it > lastCompareJumpCursor } ?: diffPositions.first()
        lastCompareJumpCursor = nextPos
        val offset = (binding.recyclerView.height / 4).coerceAtLeast(0)
        layoutManager.scrollToPositionWithOffset(nextPos, offset)
        adapter.list.getOrNull(nextPos)?.let { adapter.triggerHighlight(it.path) }
    }

    fun prepareForDualPaneModeTransition(enteringDualPane: Boolean) {
        if (!isAdded || view == null) return
        collapseSearchView()
        if (!isDesktopSplitLayout) {
            overlayActionMode?.let { if (it.isActive) it.finish() }
        }
        if (bottomActionMode.isActive && viewModel.pickOptions == null) {
            suppressPasteClearOnFinish = true
            try {
                bottomActionMode.finish()
            } finally {
                suppressPasteClearOnFinish = false
            }
        }
    }

    fun resetTransientUiForHostSwap() {
        if (!isAdded || view == null) return
        resetTransientTabUiState()
    }

    fun exportTabsForHostTransfer(): FileListViewModel.TabsTransferSnapshot =
        viewModel.exportTabsSnapshot(layoutManager.onSaveInstanceState())

    fun importTabsFromHostTransfer(
        snapshot: FileListViewModel.TabsTransferSnapshot,
        clearReturnToCaller: Boolean
    ) {
        val scrollState = viewModel.importTabsSnapshot(snapshot, clearReturnToCaller)
        if (scrollState != null) {
            layoutManager.onRestoreInstanceState(scrollState)
        }
        updateDesktopChromeHeaderAndColumns()
        updatePhoneCompactDualHeader()
        publishPaneSnapshotToHost()
    }

    fun navigateToDestinationFromHost(destination: ExplorerDestination) {
        when (destination) {
            ExplorerDestination.HOME -> navigateToHome()
            ExplorerDestination.RECENTS -> navigateToRecents()
            ExplorerDestination.FAVORITES -> navigateToFavorites()
            ExplorerDestination.TRASH -> navigateToTrash()
            ExplorerDestination.DIRECTORY -> navigateToDefaultRoot()
        }
    }

    fun reloadCurrentDirectorySilently() {
        if (viewModel.destination == ExplorerDestination.DIRECTORY && !viewModel.searchState.isSearching) {
            viewModel.reload()
        }
    }

    fun currentDirectoryPathOrNull(): Path? =
        if (viewModel.destination == ExplorerDestination.DIRECTORY && viewModel.hasTrail) {
            viewModel.currentPath
        } else {
            null
        }

    fun canonicalDirectoryPathStringOrNull(): String? =
        currentDirectoryPathOrNull()?.let { canonicalPathString(it) }

    fun getSelectedFilesList(): List<FileItem> = viewModel.selectedFiles.toList()

    fun handleDropOnTab(tabIndex: Int, payload: DesktopDragPayload) {
        val tab = viewModel.tabsLiveData.value.orEmpty().getOrNull(tabIndex) ?: return
        if (tab.destination != ExplorerDestination.DIRECTORY) {
            showToast(R.string.dual_pane_err_target_not_dir)
            return
        }
        dualPaneHost?.requestActivatePane(paneId)
        onDropFilesOnDirectoryFromHost(payload, tab.trailData.currentPath)
    }

    fun currentSearchQuery(): String = viewModel.searchViewQuery

    fun onExternalSearchQueryChanged(query: String) {
        viewModel.isSearchViewExpanded = true
        handleSearchQueryChanged(query)
        updateBackCallbackEnabled()
    }

    fun onExternalSearchSubmitted(query: String) {
        submitSearchQuery(query)
    }

    fun onExternalSearchClosed() {
        debouncedSearchRunnable.cancel()
        viewModel.isSearchViewExpanded = false
        viewModel.searchViewQuery = ""
        stopSearchAndRestoreImmediately()
        publishPaneSnapshotToHost()
        updateBackCallbackEnabled()
    }

    fun triggerCutSelected() {
        if (viewModel.selectedFiles.isNotEmpty()) cutFiles(viewModel.selectedFiles)
    }

    fun triggerCopyOrExtractSelected() {
        if (viewModel.selectedFiles.isNotEmpty()) copyFiles(viewModel.selectedFiles)
    }

    fun triggerDeleteSelected() {
        if (viewModel.selectedFiles.isNotEmpty()) confirmDeleteFiles(viewModel.selectedFiles)
    }

    fun triggerSelectAll() {
        selectAllFiles()
    }

    fun showSelectionOverflowPopup(anchor: View) {
        showOverlayMoreOptionsDialog()
    }

    fun clearSharedClipboard() {
        viewModel.clearPasteState()
    }

    fun pasteIntoCurrentDirectory() {
        if (viewModel.destination == ExplorerDestination.DIRECTORY &&
            viewModel.hasTrail &&
            !viewModel.currentPath.fileSystem.isReadOnly
        ) {
            pasteFiles(viewModel.currentPath)
        }
    }

    fun requestFocusOnList() {
        if (isAdded && view != null) {
            binding.recyclerView.requestFocus()
        }
    }

    // endregion

    @Parcelize
    class Args(
        val intent: Intent,
        val paneId: DualPaneLogic.PaneId = DualPaneLogic.PaneId.PRIMARY
    ) : ParcelableArgs

    private class Binding private constructor(
        val root: View,
        val desktopRightPane: DesktopRightPaneLayout? = null,
        val desktopTabStrip: DesktopTabStripLayout? = null,
        val desktopContentCardLayout: DesktopContentCardLayout? = null,
        val desktopChromeBinding: FileListFragmentDesktopChromeIncludeBinding? = null,
        val phoneDualHeaderBinding: FileListFragmentPhoneDualHeaderIncludeBinding? = null,
        val compareBannerBinding: DualPaneCompareBannerIncludeBinding? = null,
        val desktopNautilusPill: MaterialCardView? = null,
        val desktopNautilusText: TextView? = null,
        val desktopNautilusClearButton: ImageButton? = null,
        val phonePaneCard: MaterialCardView? = null,
        val persistentBarLayout: PersistentBarLayout,
        val coordinatorLayout: androidx.coordinatorlayout.widget.CoordinatorLayout? = null,
        val appBarLayout: CoordinatorAppBarLayout? = null,
        val toolbar: Toolbar? = null,
        val overlayToolbar: Toolbar? = null,
        val tabBarContainer: View,
        val tabBarRecyclerView: RecyclerView,
        val newTabButton: View,
        val breadcrumbLayout: BreadcrumbLayout,
        val contentLayout: ViewGroup,
        val progress: ProgressBar,
        val errorText: TextView,
        val emptyView: TextView,
        val swipeRefreshLayout: SwipeRefreshLayout,
        val recyclerView: RecyclerView,
        val homeBinding: HomeDashboardIncludeBinding,
        val trashBinding: TrashViewIncludeBinding,
        val trashUndoPill: View,
        val bottomBarLayout: ViewGroup,
        val bottomToolbar: Toolbar,
        val bottomCreateFileNameEdit: EditText,
        val speedDialView: SpeedDialView? = null
    ) {
        companion object {
            fun inflate(
                inflater: LayoutInflater,
                root: ViewGroup?,
                attachToRoot: Boolean
            ): Binding {
                val binding = FileListFragmentBinding.inflate(inflater, root, attachToRoot)
                val bindingRoot = binding.root
                val isDesktop = inflater.context.resources.getBoolean(R.bool.is_desktop_split_layout)
                val includeBinding = FileListFragmentIncludeBinding.bind(bindingRoot)
                val contentBinding = FileListFragmentContentIncludeBinding.bind(bindingRoot)
                val bottomBarBinding = FileListFragmentBottomBarIncludeBinding.bind(bindingRoot)
                val compareBannerBinding = DualPaneCompareBannerIncludeBinding.bind(bindingRoot)
                val homeBinding = HomeDashboardIncludeBinding.bind(
                    bindingRoot.findViewById(R.id.homeSwipeRefreshLayout)
                )
                val trashBinding = TrashViewIncludeBinding.bind(
                    bindingRoot.findViewById(R.id.trashContainer)
                )
                val trashUndoPill: View = bindingRoot.findViewById(R.id.trashUndoPill)

                return if (isDesktop) {
                    val desktopChrome = FileListFragmentDesktopChromeIncludeBinding.bind(bindingRoot)
                    Binding(
                        root = bindingRoot,
                        desktopRightPane = includeBinding.desktopRightPane,
                        desktopTabStrip = includeBinding.desktopTabStrip,
                        desktopContentCardLayout = includeBinding.desktopContentCardLayout,
                        desktopChromeBinding = desktopChrome,
                        phoneDualHeaderBinding = null,
                        compareBannerBinding = compareBannerBinding,
                        desktopNautilusPill = contentBinding.desktopNautilusPill,
                        desktopNautilusText = contentBinding.desktopNautilusText,
                        desktopNautilusClearButton = contentBinding.desktopNautilusClearButton,
                        phonePaneCard = null,
                        persistentBarLayout = includeBinding.persistentBarLayout,
                        coordinatorLayout = null,
                        appBarLayout = null,
                        toolbar = null,
                        overlayToolbar = null,
                        tabBarContainer = includeBinding.tabBarContainer!!,
                        tabBarRecyclerView = includeBinding.tabBarRecyclerView!!,
                        newTabButton = includeBinding.newTabButton!!,
                        breadcrumbLayout = desktopChrome.breadcrumbLayout,
                        contentLayout = contentBinding.contentLayout as ViewGroup,
                        progress = contentBinding.progress,
                        errorText = contentBinding.errorText,
                        emptyView = contentBinding.emptyView,
                        swipeRefreshLayout = contentBinding.swipeRefreshLayout,
                        recyclerView = contentBinding.recyclerView,
                        homeBinding = homeBinding,
                        trashBinding = trashBinding,
                        trashUndoPill = trashUndoPill,
                        bottomBarLayout = bottomBarBinding.bottomBarLayout,
                        bottomToolbar = bottomBarBinding.bottomToolbar,
                        bottomCreateFileNameEdit = bottomBarBinding.bottomCreateFileNameEdit,
                        speedDialView = null
                    )
                } else {
                    val appBarBinding = FileListFragmentAppBarIncludeBinding.bind(bindingRoot)
                    val speedDialBinding = FileListFragmentSpeedDialIncludeBinding.bind(bindingRoot)
                    val phoneDualHeader = FileListFragmentPhoneDualHeaderIncludeBinding.bind(bindingRoot)
                    Binding(
                        root = bindingRoot,
                        desktopRightPane = null,
                        desktopTabStrip = null,
                        desktopContentCardLayout = null,
                        desktopChromeBinding = null,
                        phoneDualHeaderBinding = phoneDualHeader,
                        compareBannerBinding = compareBannerBinding,
                        phonePaneCard = includeBinding.phonePaneCard,
                        persistentBarLayout = includeBinding.persistentBarLayout,
                        coordinatorLayout = includeBinding.coordinatorLayout,
                        appBarLayout = appBarBinding.appBarLayout,
                        toolbar = appBarBinding.toolbar,
                        overlayToolbar = appBarBinding.overlayToolbar,
                        tabBarContainer = appBarBinding.tabBarContainer,
                        tabBarRecyclerView = appBarBinding.tabBarRecyclerView,
                        newTabButton = appBarBinding.newTabButton,
                        breadcrumbLayout = appBarBinding.breadcrumbLayout,
                        contentLayout = contentBinding.contentLayout as ViewGroup,
                        progress = contentBinding.progress,
                        errorText = contentBinding.errorText,
                        emptyView = contentBinding.emptyView,
                        swipeRefreshLayout = contentBinding.swipeRefreshLayout,
                        recyclerView = contentBinding.recyclerView,
                        homeBinding = homeBinding,
                        trashBinding = trashBinding,
                        trashUndoPill = trashUndoPill,
                        bottomBarLayout = bottomBarBinding.bottomBarLayout,
                        bottomToolbar = bottomBarBinding.bottomToolbar,
                        bottomCreateFileNameEdit = bottomBarBinding.bottomCreateFileNameEdit,
                        speedDialView = speedDialBinding.speedDialView
                    )
                }
            }
        }
    }

    private class MenuBinding private constructor(
        val menu: Menu,
        val transfersItem: MenuItem,
        val dualPaneItem: MenuItem,
        val searchItem: MenuItem,
        val viewSortItem: MenuItem,
        val moreOptionsItem: MenuItem
    ) {
        companion object {
            fun inflate(menu: Menu, inflater: MenuInflater): MenuBinding {
                inflater.inflate(R.menu.file_list, menu)
                return MenuBinding(
                    menu,
                    menu.findItem(R.id.action_transfers),
                    menu.findItem(R.id.action_dual_pane),
                    menu.findItem(R.id.action_search),
                    menu.findItem(R.id.action_view_sort),
                    menu.findItem(R.id.action_more_options)
                )
            }
        }
    }
}
