/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.DragEvent
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.viewModels
import androidx.appcompat.widget.TooltipCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.commit
import androidx.fragment.app.commitNow
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.masticshell.android.files.trash.TrashEntry
import com.masticshell.android.files.R
import com.masticshell.android.files.app.AppActivity
import com.masticshell.android.files.databinding.FileListActivityBinding
import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.file.MimeType
import com.masticshell.android.files.filejob.FileJobService
import com.masticshell.android.files.filejob.FileJobSnapshot
import com.masticshell.android.files.filejob.FileJobsDialog
import com.masticshell.android.files.filelist.DualPaneLogic.PaneId
import com.masticshell.android.files.filelist.DualPaneLogic.PhoneDualPaneLayout
import com.masticshell.android.files.filelist.DualPaneLogic.ResolvedSplitMode
import com.masticshell.android.files.navigation.NavigationFragment
import com.masticshell.android.files.provider.linux.isLinuxPath
import com.masticshell.android.files.settings.Settings
import com.masticshell.android.files.ui.DualPaneActionRailView
import com.masticshell.android.files.ui.NavigationFrameLayout
import com.masticshell.android.files.ui.PersistentDrawerLayout
import com.masticshell.android.files.util.createIntent
import com.masticshell.android.files.util.dpToDimensionPixelSize
import com.masticshell.android.files.util.extraPath
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.isLightTheme
import com.masticshell.android.files.util.putArgs
import com.masticshell.android.files.util.showToast
import com.masticshell.android.files.util.valueCompat
import kotlin.math.roundToInt

class FileListActivity : AppActivity(), DualPaneHost, NavigationFragment.Listener,
    DualPaneActionRailView.Listener {

    override val dualPaneViewModel: DualPaneViewModel by viewModels()

    private lateinit var binding: FileListActivityBinding
    private lateinit var navigationFragment: NavigationFragment
    private var primaryFragment: FileListFragment? = null
    private var secondaryFragment: FileListFragment? = null

    private var isDesktopSplitLayout: Boolean = false
    private var desktopLeadingBarPx: Int = 0
    private var desktopFloatingMarginPx: Int = 0
    private var desktopBaseSidebarWidthPx: Int = 0
    private var hasSyncedInitialSidebarState: Boolean = false

    private var isCtrlHeld: Boolean = false
    private var isShiftHeld: Boolean = false
    private var lastJobsWereActive: Boolean = false

    private var phoneDualTransfersView: View? = null
    private var suppressPhoneSearchWatcher: Boolean = false
    private var initialPhoneSoftInputMode: Int = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingSegmentHoverRunnable: Runnable? = null
    private var pendingSegmentHoverPane: PaneId? = null

    override val isActivityPickMode: Boolean
        get() = isPickAction(intent?.action)

    override val isPickMode: Boolean
        get() = isActivityPickMode

    override val allowPickOnHome: Boolean
        get() = intent?.getBooleanExtra(EXTRA_PICK_START_ON_HOME, false) == true

    override val isDualPaneEnabled: Boolean
        get() = dualPaneViewModel.isDualPaneEnabled

    override val sharedDesktopRootOverlayHost: FrameLayout?
        get() = if (this::binding.isInitialized) binding.desktopRootOverlayHost else null

    override val sharedDesktopContextMenuAnchor: View?
        get() = if (this::binding.isInitialized) binding.desktopContextMenuAnchor else null

    private val coordinatedBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            handleCoordinatedBackPressed()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Attach NavigationFragment.Listener BEFORE super.onCreate restores fragments (BLK-6).
        supportFragmentManager.addFragmentOnAttachListener { _, fragment ->
            if (fragment is NavigationFragment) {
                fragment.listener = this
            }
        }
        super.onCreate(savedInstanceState)

        isDesktopSplitLayout = resources.getBoolean(R.bool.is_desktop_split_layout)
        binding = FileListActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setTitle(R.string.file_list_title)

        // Ensure Pick Mode never restores Dual-Panel.
        if (isActivityPickMode && dualPaneViewModel.isDualPaneEnabled) {
            dualPaneViewModel.setDualPaneEnabled(false)
        }

        setupFragments(savedInstanceState)
        setupSplitContainerAndRail()
        if (isDesktopSplitLayout) {
            setupDesktopShell()
        } else {
            setupPhoneShell()
        }
        setupObservers()

        onBackPressedDispatcher.addCallback(this, coordinatedBackCallback)
        updateCoordinatedBackEnabled()

        consumeOpenTransfersExtraIfNeeded(intent)
    }

    private fun setupFragments(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) {
            navigationFragment = NavigationFragment()
            val primary = FileListFragment().putArgs(
                FileListFragment.Args(intent = intent, paneId = PaneId.PRIMARY)
            )
            primaryFragment = primary
            supportFragmentManager.commit {
                add(R.id.navigationFragment, navigationFragment, TAG_NAVIGATION)
                add(R.id.primaryPaneContainer, primary, TAG_PRIMARY)
            }
        } else {
            val existingNav = supportFragmentManager.findFragmentByTag(TAG_NAVIGATION)
                as? NavigationFragment
            navigationFragment = existingNav ?: NavigationFragment().also {
                supportFragmentManager.commitNow(allowStateLoss = true) {
                    add(R.id.navigationFragment, it, TAG_NAVIGATION)
                }
            }
            navigationFragment.listener = this

            primaryFragment = (supportFragmentManager.findFragmentByTag(TAG_PRIMARY)
                as? FileListFragment) ?: FileListFragment().putArgs(
                FileListFragment.Args(intent = intent, paneId = PaneId.PRIMARY)
            ).also {
                supportFragmentManager.commitNow(allowStateLoss = true) {
                    add(R.id.primaryPaneContainer, it, TAG_PRIMARY)
                }
            }

            val restoredSecondary = supportFragmentManager.findFragmentByTag(TAG_SECONDARY)
                as? FileListFragment
            if (dualPaneViewModel.isDualPaneEnabled && !isActivityPickMode) {
                if (restoredSecondary == null) {
                    // Process-death defensive reset: newly recreated secondary pane starts on HOME,
                    // so reset stale activePane/Compare state cleanly.
                    dualPaneViewModel.setCompareMode(false)
                    dualPaneViewModel.setActivePane(PaneId.PRIMARY)
                }
                secondaryFragment = restoredSecondary ?: createSecondaryFragment(
                    initialDestination = ExplorerDestination.HOME,
                    initialPath = null
                ).also {
                    supportFragmentManager.commitNow(allowStateLoss = true) {
                        add(R.id.secondaryPaneContainer, it, TAG_SECONDARY)
                    }
                }
            } else {
                // Reconcile process-death zombie Secondary fragment immediately (BLK-7).
                if (restoredSecondary != null) {
                    supportFragmentManager.commitNow(allowStateLoss = true) {
                        remove(restoredSecondary)
                    }
                }
                secondaryFragment = null
            }
        }
    }

    private fun createSecondaryFragment(
        initialDestination: ExplorerDestination,
        initialPath: Path?
    ): FileListFragment {
        val cleanIntent = Intent(Intent.ACTION_VIEW).apply {
            if (initialDestination == ExplorerDestination.DIRECTORY && initialPath != null) {
                extraPath = initialPath
            } else {
                putExtra(EXTRA_DESTINATION, initialDestination.name)
            }
        }
        return FileListFragment().putArgs(
            FileListFragment.Args(intent = cleanIntent, paneId = PaneId.SECONDARY)
        )
    }

    private fun setupSplitContainerAndRail() {
        binding.dualPaneActionRail.listener = this
        binding.dualPaneActionRail.setShowExitButton(isDesktopSplitLayout)

        binding.dualPaneSplitLayout.onPaneTouched = { paneId ->
            requestActivatePane(paneId)
        }
        binding.dualPaneSplitLayout.onSplitRatioChanged = { ratio ->
            dualPaneViewModel.setSplitRatio(ratio)
        }
        binding.dualPaneSplitLayout.onSplitRatioResetRequested = {
            dualPaneViewModel.resetSplitRatio()
        }
        binding.dualPaneSplitLayout.onDividerDragStateChanged = { dragging ->
            setDrawerDragLocked(dragging)
            dualPaneViewModel.updateDesktopViewportState(isDividerDragging = dragging)
        }
    }

    private fun setupDesktopShell() {
        val colors = DesktopChromeColors.resolve(this)
        val drawer = binding.persistentDrawerLayout ?: return
        val splitHost = binding.dualPaneSplitLayout

        binding.desktopRootOverlayHost?.setBackgroundColor(colors.windowBackdrop)
        drawer.setBackgroundColor(colors.windowBackdrop)
        (binding.navigationFragment as? NavigationFrameLayout)?.setSurfaceColor(colors.windowBackdrop)

        // API 23-36 edge-to-edge backdrop strictly gated to w720dp+ desktop layout (MIN-1).
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val isLight = isLightTheme
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = isLight
            isAppearanceLightNavigationBars = isLight
        }

        val d = resources.displayMetrics.density
        desktopFloatingMarginPx = (8f * d).roundToInt()
        desktopBaseSidebarWidthPx = resources.getDimensionPixelSize(R.dimen.desktop_sidebar_width)

        drawer.isTouchSwipeEnabled = true
        drawer.onBeforeContentMeasure = { offset ->
            applyDesktopContentLeadingMargin(offset)
        }
        drawer.onDrawerOpenStateSettled = { isOpen ->
            dualPaneViewModel.setDesktopSidebarOpen(isOpen)
            dualPaneViewModel.updateDesktopViewportState(isSidebarDraggingOrSettling = false)
            primaryFragment?.onDesktopLayoutSettled()
            secondaryFragment?.onDesktopLayoutSettled()
        }

        ViewCompat.setOnApplyWindowInsetsListener(drawer) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val isRtl = ViewCompat.getLayoutDirection(drawer) == ViewCompat.LAYOUT_DIRECTION_RTL
            val leadingBar = if (isRtl) bars.right else bars.left
            val trailingBar = if (isRtl) bars.left else bars.right

            desktopLeadingBarPx = leadingBar
            drawer.edgeOpenInsetPx = leadingBar

            val targetSidebarW = desktopBaseSidebarWidthPx + leadingBar
            if (binding.navigationFragment.layoutParams.width != targetSidebarW) {
                binding.navigationFragment.updateLayoutParams { width = targetSidebarW }
            }

            val imeVisible = ime.bottom > 0
            val viewportH = drawer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            val nextCompactIme = imeVisible && ((viewportH - bars.top - ime.bottom) / d) < 240f
            dualPaneViewModel.updateDesktopViewportState(isChromeCompactForIme = nextCompactIme)

            val showTabBar = !isActivityPickMode
            val targetTopMargin = bars.top + if (showTabBar) 0 else desktopFloatingMarginPx
            val targetBottomMargin = maxOf(bars.bottom, ime.bottom) +
                if (nextCompactIme) 0 else desktopFloatingMarginPx
            val targetTrailingMargin = trailingBar + desktopFloatingMarginPx

            val lp = splitHost.layoutParams as? PersistentDrawerLayout.LayoutParams
            if (lp != null) {
                var changed = false
                if (lp.topMargin != targetTopMargin) {
                    lp.topMargin = targetTopMargin
                    changed = true
                }
                if (lp.bottomMargin != targetBottomMargin) {
                    lp.bottomMargin = targetBottomMargin
                    changed = true
                }
                if (isRtl) {
                    if (lp.leftMargin != targetTrailingMargin) {
                        lp.leftMargin = targetTrailingMargin
                        changed = true
                    }
                } else {
                    if (lp.rightMargin != targetTrailingMargin) {
                        lp.rightMargin = targetTrailingMargin
                        changed = true
                    }
                }
                val prevLeading = if (isRtl) lp.rightMargin else lp.leftMargin
                applyDesktopContentLeadingMargin(drawer.startDrawerOffset)
                val nextLeading = if (isRtl) lp.rightMargin else lp.leftMargin
                if (changed || prevLeading != nextLeading) {
                    splitHost.requestLayout()
                }
            }

            ViewCompat.dispatchApplyWindowInsets(binding.navigationFragment, insets)
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(drawer)
    }

    private fun applyDesktopContentLeadingMargin(drawerOffset: Float) {
        val drawer = binding.persistentDrawerLayout ?: return
        val splitHost = binding.dualPaneSplitLayout
        val lp = splitHost.layoutParams as? PersistentDrawerLayout.LayoutParams ?: return
        val isRtl = ViewCompat.getLayoutDirection(drawer) == ViewCompat.LAYOUT_DIRECTION_RTL
        val closedMargin = desktopLeadingBarPx + desktopFloatingMarginPx
        val leadingMargin = (closedMargin * (1f - drawerOffset.coerceIn(0f, 1f))).roundToInt()
        if (isRtl) {
            lp.rightMargin = leadingMargin
        } else {
            lp.leftMargin = leadingMargin
        }
    }

    private fun setupPhoneShell() {
        val mainColumn = binding.activityMainColumn ?: return
        initialPhoneSoftInputMode = window.attributes.softInputMode
        val drawer = binding.drawerLayout

        drawer?.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerOpened(drawerView: View) {
                updateCoordinatedBackEnabled()
            }

            override fun onDrawerClosed(drawerView: View) {
                updateCoordinatedBackEnabled()
            }
        })

        // Clean inset boundary on < w720dp: untouched in single-pane; owned by Activity in dual-pane (BLK-2).
        ViewCompat.setOnApplyWindowInsetsListener(mainColumn) { _, insets ->
            if (!dualPaneViewModel.isDualPaneEnabled) {
                if (mainColumn.paddingLeft != 0 || mainColumn.paddingTop != 0 ||
                    mainColumn.paddingRight != 0 || mainColumn.paddingBottom != 0
                ) {
                    mainColumn.setPadding(0, 0, 0, 0)
                }
                return@setOnApplyWindowInsetsListener insets
            }
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottom = maxOf(bars.bottom, ime.bottom)
            mainColumn.setPadding(bars.left, bars.top, bars.right, bottom)
            WindowInsetsCompat.CONSUMED
        }

        // Wire Phone Dual-Panel Top Bar controls
        binding.phoneDualDrawerButton?.setOnClickListener { openMobileDrawer() }
        binding.phoneDualLayoutToggleButton?.setOnClickListener {
            dualPaneViewModel.togglePhonePortraitLayout()
        }
        binding.phoneDualSearchButton?.setOnClickListener { openPhoneDualSearch() }
        binding.phoneDualExitButton?.setOnClickListener { toggleDualPane() }

        binding.phoneDualTransfersContainer?.let { container ->
            val pill = LayoutInflater.from(this).inflate(R.layout.toolbar_transfers_action, container, false)
            container.addView(pill)
            pill.findViewById<View>(R.id.transfersPillButton)?.setOnClickListener {
                openTransfersDialog()
            }
            phoneDualTransfersView = pill
        }

        // Inline Phone Dual-Panel Search
        binding.phoneDualSearchCloseButton?.setOnClickListener { closePhoneDualSearch(clearQuery = true) }
        binding.phoneDualSearchClearButton?.setOnClickListener {
            binding.phoneDualSearchEditText?.setText("")
            binding.phoneDualSearchEditText?.requestFocus()
        }
        binding.phoneDualSearchEditText?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                binding.phoneDualSearchClearButton?.isVisible = query.isNotEmpty()
                if (!suppressPhoneSearchWatcher && dualPaneViewModel.isPhoneSearchOverlayVisible) {
                    activePaneFragment()?.onExternalSearchQueryChanged(query)
                }
            }
        })
        binding.phoneDualSearchEditText?.setOnEditorActionListener { v, actionId, event ->
            val isSearch = actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.action == KeyEvent.ACTION_DOWN &&
                    (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER))
            if (isSearch) {
                activePaneFragment()?.onExternalSearchSubmitted(v.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }

        // Contextual Phone Dual-Panel Selection Bar (replaces hidden overlayToolbar)
        binding.phoneDualSelCloseButton?.setOnClickListener {
            selectedPaneFragment()?.clearSelectedFiles()
        }
        binding.phoneDualSelCutButton?.setOnClickListener {
            selectedPaneFragment()?.triggerCutSelected()
        }
        binding.phoneDualSelCopyButton?.setOnClickListener {
            selectedPaneFragment()?.triggerCopyOrExtractSelected()
        }
        binding.phoneDualSelDeleteButton?.setOnClickListener {
            selectedPaneFragment()?.triggerDeleteSelected()
        }
        binding.phoneDualSelSelectAllButton?.setOnClickListener {
            selectedPaneFragment()?.triggerSelectAll()
        }
        binding.phoneDualSelMoreButton?.setOnClickListener { anchor ->
            selectedPaneFragment()?.showSelectionOverflowPopup(anchor)
        }

        // Phone Portrait SINGLE_SWITCH Segmented Switcher + 600ms hover-to-switch-pane drag support
        binding.phoneSolidSegmentPrimary?.setOnClickListener { requestActivatePane(PaneId.PRIMARY) }
        binding.phoneSolidSegmentSecondary?.setOnClickListener { requestActivatePane(PaneId.SECONDARY) }
        binding.phoneSolidSegmentPrimary?.let { attachSegmentDragSwitchListener(it, PaneId.PRIMARY) }
        binding.phoneSolidSegmentSecondary?.let { attachSegmentDragSwitchListener(it, PaneId.SECONDARY) }
        binding.phoneSolidSwapButton?.setOnClickListener { requestSwapPanes() }
        binding.phoneSolidMirrorButton?.setOnClickListener { requestMirrorPane() }
        binding.phoneSolidCompareButton?.setOnClickListener { requestToggleCompareMode() }
        binding.phoneSolidCopyButton?.setOnClickListener { requestCopySelectedToOppositePane() }
        binding.phoneSolidMoveButton?.setOnClickListener { requestMoveSelectedToOppositePane() }

        // Single Activity-level Paste bar for Phone Dual-Panel
        binding.phoneDualPasteCloseButton?.setOnClickListener {
            primaryFragment?.clearSharedClipboard()
        }
        binding.phoneDualPasteActionButton?.setOnClickListener {
            activePaneFragment()?.pasteIntoCurrentDirectory()
        }

        binding.phoneDualLayoutToggleButton?.let {
            TooltipCompat.setTooltipText(it, getString(R.string.dual_pane_switch_to_single_view))
        }
        binding.phoneDualExitButton?.let {
            TooltipCompat.setTooltipText(it, getString(R.string.dual_pane_exit))
        }
    }

    private fun attachSegmentDragSwitchListener(segmentView: View, paneId: PaneId) {
        segmentView.setOnDragListener { _, event ->
            if (event.localState !is DesktopDragPayload) return@setOnDragListener false
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> {
                    if (dualPaneViewModel.activePane != paneId) {
                        cancelPendingSegmentHover()
                        pendingSegmentHoverPane = paneId
                        val r = Runnable {
                            pendingSegmentHoverRunnable = null
                            pendingSegmentHoverPane = null
                            if (!isFinishing && dualPaneViewModel.isDualPaneEnabled) {
                                requestActivatePane(paneId)
                            }
                        }
                        pendingSegmentHoverRunnable = r
                        mainHandler.postDelayed(r, DualPaneLogic.TAB_HOVER_SWITCH_DELAY_MS)
                    }
                    true
                }
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DROP, DragEvent.ACTION_DRAG_ENDED -> {
                    if (pendingSegmentHoverPane == paneId || event.action == DragEvent.ACTION_DRAG_ENDED) {
                        cancelPendingSegmentHover()
                    }
                    true
                }
                else -> true
            }
        }
    }

    private fun cancelPendingSegmentHover() {
        pendingSegmentHoverRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSegmentHoverRunnable = null
        pendingSegmentHoverPane = null
    }

    private fun setupObservers() {
        dualPaneViewModel.isDualPaneEnabledLiveData.observe(this) { enabled ->
            reconcileDualPaneUi(enabled)
        }
        dualPaneViewModel.activePaneLiveData.observe(this) { active ->
            binding.dualPaneSplitLayout.activePane = active
            updateRailAndPhoneChrome()
            updateCoordinatedBackEnabled()
        }
        dualPaneViewModel.splitRatioLiveData.observe(this) { ratio ->
            binding.dualPaneSplitLayout.splitRatio = ratio
        }
        dualPaneViewModel.phonePortraitLayoutLiveData.observe(this) {
            reconcileDualPaneUi(dualPaneViewModel.isDualPaneEnabled)
        }
        dualPaneViewModel.isDesktopSidebarOpenLiveData.observe(this) { open ->
            val animate = hasSyncedInitialSidebarState
            hasSyncedInitialSidebarState = true
            binding.persistentDrawerLayout?.let { drawer ->
                if (open) {
                    drawer.openDrawer(GravityCompat.START, animate)
                } else {
                    drawer.closeDrawer(GravityCompat.START, animate)
                }
                ViewCompat.requestApplyInsets(drawer)
            }
        }
        dualPaneViewModel.primarySnapshotLiveData.observe(this) {
            updateRailAndPhoneChrome()
            updateCoordinatedBackEnabled()
        }
        dualPaneViewModel.secondarySnapshotLiveData.observe(this) {
            updateRailAndPhoneChrome()
            updateCoordinatedBackEnabled()
        }
        dualPaneViewModel.isCompareModeLiveData.observe(this) {
            updateRailAndPhoneChrome()
        }
        dualPaneViewModel.isPhoneSearchOverlayVisibleLiveData.observe(this) { visible ->
            if (!isDesktopSplitLayout && visible && dualPaneViewModel.isDualPaneEnabled) {
                binding.phoneDualSearchEditText?.post {
                    if (!isFinishing && dualPaneViewModel.isPhoneSearchOverlayVisible) {
                        val query = activePaneFragment()?.currentSearchQuery().orEmpty()
                        val et = binding.phoneDualSearchEditText
                        if (et != null && et.text?.toString() != query) {
                            suppressPhoneSearchWatcher = true
                            et.setText(query)
                            et.setSelection(query.length)
                            suppressPhoneSearchWatcher = false
                        }
                        binding.phoneDualSearchClearButton?.isVisible = query.isNotEmpty()
                    }
                }
            }
            updateRailAndPhoneChrome()
            updateCoordinatedBackEnabled()
        }
        dualPaneViewModel.pasteStateLiveData.observe(this) {
            updatePhoneDualPasteBar()
        }
        FileJobService.activeJobsLiveData.observe(this) { jobs ->
            val active = jobs.isNotEmpty()
            updatePhoneDualTransfersPill(jobs)
            // Reload remote/SAF/archive panes automatically when a transfer finishes (BLK-4).
            if (lastJobsWereActive && !active) {
                reloadIfNonLinux(primaryFragment)
                reloadIfNonLinux(secondaryFragment)
            }
            lastJobsWereActive = active
        }
    }

    private fun reloadIfNonLinux(fragment: FileListFragment?) {
        if (fragment == null || !fragment.isAdded || fragment.view == null) return
        val path = fragment.currentDirectoryPathOrNull() ?: return
        if (!path.isLinuxPath) {
            fragment.reloadCurrentDirectorySilently()
        }
    }

    private fun resolveCurrentSplitMode(enabled: Boolean = dualPaneViewModel.isDualPaneEnabled): ResolvedSplitMode {
        val cfg = resources.configuration
        return DualPaneLogic.resolveSplitMode(
            isDualPaneEnabled = enabled && !isActivityPickMode,
            isDesktopSplitLayout = isDesktopSplitLayout,
            screenWidthDp = cfg.screenWidthDp,
            isLandscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE,
            phonePortraitLayout = dualPaneViewModel.phonePortraitLayout
        )
    }

    private fun reconcileDualPaneUi(enabled: Boolean) {
        val mode = resolveCurrentSplitMode(enabled)
        binding.dualPaneSplitLayout.splitMode = mode
        binding.dualPaneSplitLayout.activePane = dualPaneViewModel.activePane
        binding.dualPaneSplitLayout.splitRatio = dualPaneViewModel.splitRatio

        if (!isDesktopSplitLayout) {
            binding.phoneDualPaneTopBarHost?.isVisible = enabled
            @Suppress("DEPRECATION")
            window.setSoftInputMode(
                if (enabled) WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                else initialPhoneSoftInputMode
            )
            val mainCol = binding.activityMainColumn
            if (enabled) {
                val colors = DesktopChromeColors.resolve(this)
                val d = resources.displayMetrics.density
                val pad8 = (8f * d).roundToInt()
                val pad6 = (6f * d).roundToInt()
                val stroke1 = (1f * d).roundToInt().coerceAtLeast(1)
                mainCol?.setBackgroundColor(colors.windowBackdrop)
                binding.dualPaneSplitLayout.setPadding(pad8, 0, pad8, pad6)
                binding.phoneDualPaneTopBar?.apply {
                    setCardBackgroundColor(colors.cardSurface)
                    strokeWidth = stroke1
                    strokeColor = colors.cardBorder
                }
                binding.phoneSolidTransferBar?.apply {
                    setCardBackgroundColor(colors.cardSurface)
                    strokeWidth = stroke1
                    strokeColor = colors.cardBorder
                }
                // Sync phone search overlay if shrinking from w720dp desktop with search already active.
                if (!dualPaneViewModel.isPhoneSearchOverlayVisible &&
                    activePaneFragment()?.isSearchExpandedOrSearching() == true
                ) {
                    dualPaneViewModel.isPhoneSearchOverlayVisible = true
                }
            } else {
                closePhoneDualSearch(clearQuery = false)
                mainCol?.background = null
                binding.dualPaneSplitLayout.setPadding(0, 0, 0, 0)
            }
            if (mainCol != null) {
                ViewCompat.requestApplyInsets(mainCol)
            }
        } else {
            binding.persistentDrawerLayout?.let { ViewCompat.requestApplyInsets(it) }
        }

        updateRailAndPhoneChrome()
        updatePhoneDualPasteBar()
        updateCoordinatedBackEnabled()
    }

    private fun updateRailAndPhoneChrome() {
        val enabled = dualPaneViewModel.isDualPaneEnabled
        val mode = resolveCurrentSplitMode(enabled)
        val isRtl = ViewCompat.getLayoutDirection(binding.dualPaneSplitLayout) ==
            ViewCompat.LAYOUT_DIRECTION_RTL
        val transfer = dualPaneViewModel.resolveTransferDirection()
        val arrowDir = DualPaneLogic.resolveTransferArrowDirection(
            sourcePane = transfer.sourcePane,
            splitMode = mode,
            isRtl = isRtl
        )

        // Zero-I/O live transfer target validation so rail & Solid Copy/Move buttons disable clearly
        // on illegal targets (Home, Trash, Same Dir, Read-only, Self/Descendant, Archive Move).
        var canCopyToOther = false
        var canMoveToOther = false
        if (enabled && transfer.selectedCount > 0) {
            val srcFrag = fragmentFor(transfer.sourcePane)
            val dstFrag = fragmentFor(transfer.targetPane)
            val dstSnap = dualPaneViewModel.snapshotFor(transfer.targetPane)
            if (srcFrag != null && dstFrag != null && dstSnap != null) {
                val fastSources = srcFrag.buildFastDragSourceItems(srcFrag.getSelectedFilesList())
                val fastTargetPath = dstFrag.fastNormalizedDirectoryPathStringOrNull()
                val extRoot = Environment.getExternalStorageDirectory().absolutePath
                canCopyToOther = DualPaneLogic.evaluateCrossPaneTransfer(
                    sources = fastSources,
                    targetDestination = dstSnap.destination,
                    targetPath = fastTargetPath,
                    targetIsReadOnly = dstSnap.isCurrentDirReadOnly,
                    isMove = false,
                    primaryExternalRoot = extRoot
                ).allowed
                canMoveToOther = DualPaneLogic.evaluateCrossPaneTransfer(
                    sources = fastSources,
                    targetDestination = dstSnap.destination,
                    targetPath = fastTargetPath,
                    targetIsReadOnly = dstSnap.isCurrentDirReadOnly,
                    isMove = true,
                    primaryExternalRoot = extRoot
                ).allowed
            }
        }

        binding.dualPaneActionRail.updateState(
            direction = arrowDir,
            selectedCount = transfer.selectedCount,
            compareActive = dualPaneViewModel.isCompareMode,
            copyEnabled = canCopyToOther,
            moveEnabled = canMoveToOther
        )

        if (!isDesktopSplitLayout && enabled) {
            val isPortraitPhone = mode == ResolvedSplitMode.SPLIT_VERTICAL ||
                mode == ResolvedSplitMode.SINGLE_SWITCH
            binding.phoneDualLayoutToggleButton?.isVisible = isPortraitPhone
            val isSingleSwitch = mode == ResolvedSplitMode.SINGLE_SWITCH
            binding.phoneDualLayoutToggleButton?.setImageResource(
                if (isSingleSwitch) R.drawable.ic_dual_pane_stack_24dp
                else R.drawable.ic_dual_pane_single_24dp
            )
            val toggleDesc = getString(
                if (isSingleSwitch) R.string.dual_pane_switch_to_stacked_view
                else R.string.dual_pane_switch_to_single_view
            )
            binding.phoneDualLayoutToggleButton?.contentDescription = toggleDesc
            binding.phoneDualLayoutToggleButton?.let { TooltipCompat.setTooltipText(it, toggleDesc) }

            // Contextual selection bar takes precedence over both normal top pill and inline search bar
            // so selecting search results immediately reveals selection actions (MAJ-5).
            val selSnap = dualPaneViewModel.snapshotFor(transfer.sourcePane)
            val searchOverlayOpen = dualPaneViewModel.isPhoneSearchOverlayVisible
            val showSelectionBar = transfer.selectedCount > 0
            binding.phoneDualPaneSelectionBar?.isVisible = showSelectionBar
            binding.phoneDualPaneSearchBar?.isVisible = searchOverlayOpen && !showSelectionBar
            binding.phoneDualPaneTopBar?.isVisible = !showSelectionBar && !searchOverlayOpen
            if (showSelectionBar && selSnap != null) {
                val paneNum = if (selSnap.paneId == PaneId.PRIMARY) "1" else "2"
                binding.phoneDualSelCountText?.text = "${selSnap.selectedCount} · P$paneNum"
                binding.phoneDualSelCutButton?.isVisible = !selSnap.anySelectedReadOnly
                binding.phoneDualSelDeleteButton?.isVisible = !selSnap.anySelectedReadOnly
                binding.phoneDualSelCopyButton?.setImageResource(
                    if (selSnap.allSelectedArchive) R.drawable.extract_icon_control_normal_24dp
                    else R.drawable.copy_icon_control_normal_24dp
                )
            }

            // Phone Portrait SINGLE_SWITCH Segmented Switcher & Bottom Transfer Bar
            binding.phoneSolidSwitcherContainer?.isVisible = isSingleSwitch
            if (isSingleSwitch) {
                val pTitle = dualPaneViewModel.primarySnapshot?.displayTitle
                    ?.takeIf { it.isNotBlank() } ?: getString(R.string.home_title)
                val sTitle = dualPaneViewModel.secondarySnapshot?.displayTitle
                    ?.takeIf { it.isNotBlank() } ?: getString(R.string.home_title)
                binding.phoneSolidSegmentPrimaryText?.text =
                    getString(R.string.dual_pane_pane_one_prefix, pTitle)
                binding.phoneSolidSegmentSecondaryText?.text =
                    getString(R.string.dual_pane_pane_two_prefix, sTitle)

                val pActive = dualPaneViewModel.activePane == PaneId.PRIMARY
                val colors = DesktopChromeColors.resolve(this)
                val activeBg = getColorByAttr(com.google.android.material.R.attr.colorPrimaryContainer)
                val activeFg = getColorByAttr(com.google.android.material.R.attr.colorOnPrimaryContainer)
                val inactiveFg = getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
                val restingFg = ColorUtils.setAlphaComponent(
                    getColorByAttr(android.R.attr.textColorPrimary),
                    185
                )
                val stroke1 = (1f * resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
                val restingStrokeColor = ColorUtils.setAlphaComponent(
                    getColorByAttr(com.google.android.material.R.attr.colorOutlineVariant),
                    150
                )
                binding.phoneSolidSegmentPrimary?.setCardBackgroundColor(
                    if (pActive) activeBg else Color.TRANSPARENT
                )
                binding.phoneSolidSegmentPrimaryText?.setTextColor(if (pActive) activeFg else inactiveFg)
                binding.phoneSolidSegmentSecondary?.setCardBackgroundColor(
                    if (!pActive) activeBg else Color.TRANSPARENT
                )
                binding.phoneSolidSegmentSecondaryText?.setTextColor(if (!pActive) activeFg else inactiveFg)

                val cmpTint = if (dualPaneViewModel.isCompareMode) {
                    getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
                } else {
                    inactiveFg
                }
                binding.phoneSolidCompareButton?.imageTintList = ColorStateList.valueOf(cmpTint)

                val targetTitle = dualPaneViewModel.snapshotFor(transfer.targetPane)?.displayTitle
                    ?.takeIf { it.isNotBlank() } ?: getString(R.string.dual_pane_title)
                binding.phoneSolidTransferBar?.isVisible = true
                binding.phoneSolidCopyButton?.apply {
                    isEnabled = canCopyToOther
                    alpha = 1f
                    setCardBackgroundColor(
                        if (canCopyToOther) getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
                        else colors.inactiveTabHoverSurface
                    )
                    strokeWidth = if (canCopyToOther) 0 else stroke1
                    strokeColor = restingStrokeColor
                }
                binding.phoneSolidCopyText?.apply {
                    text = getString(R.string.dual_pane_copy_to_named, targetTitle)
                    setTextColor(
                        if (canCopyToOther) getColorByAttr(com.google.android.material.R.attr.colorOnPrimary)
                        else restingFg
                    )
                }
                binding.phoneSolidMoveButton?.apply {
                    isEnabled = canMoveToOther
                    alpha = 1f
                    setCardBackgroundColor(
                        if (canMoveToOther) getColorByAttr(com.google.android.material.R.attr.colorPrimaryContainer)
                        else colors.inactiveTabHoverSurface
                    )
                    strokeWidth = if (canMoveToOther) 0 else stroke1
                    strokeColor = restingStrokeColor
                }
                binding.phoneSolidMoveText?.apply {
                    text = getString(R.string.dual_pane_move_to_named, targetTitle)
                    setTextColor(
                        if (canMoveToOther) getColorByAttr(com.google.android.material.R.attr.colorOnPrimaryContainer)
                        else restingFg
                    )
                }
            } else {
                binding.phoneSolidTransferBar?.isVisible = false
            }
        } else {
            binding.phoneSolidSwitcherContainer?.isVisible = false
            binding.phoneSolidTransferBar?.isVisible = false
        }
    }

    private fun updatePhoneDualPasteBar() {
        if (isDesktopSplitLayout) return
        val enabled = dualPaneViewModel.isDualPaneEnabled
        val pasteState = dualPaneViewModel.pasteStateLiveData.value
        val activeSnap = dualPaneViewModel.snapshotFor(dualPaneViewModel.activePane)
        val canPaste = enabled &&
            pasteState != null &&
            pasteState.files.isNotEmpty() &&
            activeSnap?.destination == ExplorerDestination.DIRECTORY &&
            !activeSnap.isCurrentDirReadOnly
        binding.phoneDualPanePasteBar?.isVisible = canPaste
        if (canPaste && pasteState != null) {
            val count = pasteState.files.size
            binding.phoneDualPasteTitleText?.text = getString(
                if (pasteState.copy) R.string.file_list_paste_copy_title_format
                else R.string.file_list_paste_move_title_format,
                count
            )
        }
    }

    private fun updatePhoneDualTransfersPill(jobs: List<FileJobSnapshot>) {
        if (isDesktopSplitLayout) return
        val hasJobs = jobs.isNotEmpty()
        binding.phoneDualTransfersContainer?.isVisible = hasJobs
        if (!hasJobs) return
        val view = phoneDualTransfersView ?: return
        val spinner = view.findViewById<View>(R.id.transfersSpinner)
        val pausedIcon = view.findViewById<ImageView>(R.id.transfersPausedIcon)
        val label = view.findViewById<TextView>(R.id.transfersLabel)
        val allPaused = jobs.all { it.isPaused }
        spinner?.isVisible = !allPaused
        pausedIcon?.isVisible = allPaused
        label?.text = if (jobs.size == 1 && jobs[0].percent >= 0) {
            "${jobs[0].percent}%"
        } else {
            jobs.size.toString()
        }
    }

    private fun openPhoneDualSearch() {
        dualPaneViewModel.isPhoneSearchOverlayVisible = true
        val initialQuery = activePaneFragment()?.currentSearchQuery().orEmpty()
        suppressPhoneSearchWatcher = true
        binding.phoneDualSearchEditText?.setText(initialQuery)
        binding.phoneDualSearchEditText?.setSelection(initialQuery.length)
        suppressPhoneSearchWatcher = false
        binding.phoneDualSearchClearButton?.isVisible = initialQuery.isNotEmpty()
        updateRailAndPhoneChrome()
        updateCoordinatedBackEnabled()
        binding.phoneDualSearchEditText?.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        binding.phoneDualSearchEditText?.let { imm?.showSoftInput(it, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun closePhoneDualSearch(clearQuery: Boolean) {
        if (!dualPaneViewModel.isPhoneSearchOverlayVisible) return
        dualPaneViewModel.isPhoneSearchOverlayVisible = false
        binding.phoneDualSearchEditText?.let { et ->
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(et.windowToken, 0)
            et.clearFocus()
            suppressPhoneSearchWatcher = true
            et.setText("")
            suppressPhoneSearchWatcher = false
        }
        if (clearQuery) {
            activePaneFragment()?.onExternalSearchClosed()
        }
        updateRailAndPhoneChrome()
        updateCoordinatedBackEnabled()
    }

    private fun fragmentFor(paneId: PaneId): FileListFragment? = when (paneId) {
        PaneId.PRIMARY -> primaryFragment?.takeIf { it.isAdded && it.view != null }
        PaneId.SECONDARY -> secondaryFragment?.takeIf { it.isAdded && it.view != null }
    }

    private fun activePaneFragment(): FileListFragment? =
        fragmentFor(dualPaneViewModel.activePane) ?: fragmentFor(PaneId.PRIMARY)

    private fun selectedPaneFragment(): FileListFragment? {
        val dir = dualPaneViewModel.resolveTransferDirection()
        return fragmentFor(dir.sourcePane) ?: activePaneFragment()
    }

    // region DualPaneHost

    override fun isLayoutDragInProgress(): Boolean =
        binding.persistentDrawerLayout?.isDraggingOrSettling == true ||
            binding.dualPaneSplitLayout.isDividerDragging

    override fun openMobileDrawer() {
        binding.drawerLayout?.openDrawer(GravityCompat.START)
    }

    override fun closeMobileDrawer() {
        binding.drawerLayout?.closeDrawer(GravityCompat.START)
    }

    override fun isMobileDrawerOpen(): Boolean =
        binding.drawerLayout?.isDrawerOpen(GravityCompat.START) == true

    override fun setDrawerDragLocked(locked: Boolean) {
        val drawer = binding.drawerLayout ?: return
        if (locked && !drawer.isDrawerOpen(GravityCompat.START)) {
            drawer.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED, GravityCompat.START)
        } else {
            drawer.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED, GravityCompat.START)
        }
    }

    override fun toggleDesktopSidebar() {
        dualPaneViewModel.toggleDesktopSidebar()
    }

    override fun isDesktopSidebarOpen(): Boolean = dualPaneViewModel.isDesktopSidebarOpen

    override fun onDesktopTabBarVisibilityChanged() {
        binding.persistentDrawerLayout?.let { ViewCompat.requestApplyInsets(it) }
    }

    override fun requestActivatePane(paneId: PaneId) {
        if (!dualPaneViewModel.isDualPaneEnabled && paneId == PaneId.SECONDARY) return
        if (dualPaneViewModel.activePane != paneId) {
            if (dualPaneViewModel.isPhoneSearchOverlayVisible) {
                closePhoneDualSearch(clearQuery = true)
            }
            dualPaneViewModel.setActivePane(paneId)
        }
    }

    override fun toggleDualPane() {
        if (isActivityPickMode || supportFragmentManager.isStateSaved) return
        if (!dualPaneViewModel.isDualPaneEnabled) {
            enableDualPaneWithInitialTarget(initialDestination = null, initialPath = null)
        } else {
            disableDualPane()
        }
    }

    private fun enableDualPaneWithInitialTarget(
        initialDestination: ExplorerDestination?,
        initialPath: Path?
    ) {
        if (isActivityPickMode || supportFragmentManager.isStateSaved) return
        val primary = primaryFragment
        primary?.prepareForDualPaneModeTransition(enteringDualPane = true)

        val dest: ExplorerDestination
        val path: Path?
        when {
            initialPath != null -> {
                dest = ExplorerDestination.DIRECTORY
                path = initialPath
            }
            initialDestination != null -> {
                dest = initialDestination
                path = null
            }
            else -> {
                val pSnap = dualPaneViewModel.primarySnapshot
                if (pSnap?.destination == ExplorerDestination.DIRECTORY && pSnap.currentPath != null) {
                    dest = ExplorerDestination.DIRECTORY
                    path = pSnap.currentPath
                } else {
                    dest = ExplorerDestination.HOME
                    path = null
                }
            }
        }

        if (!isDesktopSplitLayout) {
            setSupportActionBar(null)
        }
        // Flip Dual-Panel flag BEFORE committing SECONDARY so SECONDARY initializes natively
        // in dual-pane mode (never running single-pane AppBar / statusBarColor setup, MAJ-1).
        dualPaneViewModel.setDualPaneEnabled(true)

        if (secondaryFragment == null) {
            val sec = createSecondaryFragment(dest, path)
            secondaryFragment = sec
            supportFragmentManager.commitNow {
                add(R.id.secondaryPaneContainer, sec, TAG_SECONDARY)
            }
        } else if (initialPath != null) {
            secondaryFragment?.navigateTo(initialPath)
        } else if (initialDestination != null) {
            secondaryFragment?.navigateToDestinationFromHost(initialDestination)
        }
        invalidateOptionsMenu()
    }

    private fun disableDualPane() {
        if (supportFragmentManager.isStateSaved) return
        val primary = primaryFragment
        val secondary = secondaryFragment

        primary?.prepareForDualPaneModeTransition(enteringDualPane = false)
        secondary?.prepareForDualPaneModeTransition(enteringDualPane = false)

        // If Secondary was active on exit, seamlessly promote its tab stack into Primary (MAJ-8).
        if (dualPaneViewModel.activePane == PaneId.SECONDARY &&
            primary != null && secondary != null && primary.isAdded && secondary.isAdded
        ) {
            val secSnapshot = secondary.exportTabsForHostTransfer()
            primary.importTabsFromHostTransfer(secSnapshot, clearReturnToCaller = false)
        }

        dualPaneViewModel.setDualPaneEnabled(false)
        if (secondary != null) {
            supportFragmentManager.commitNow {
                remove(secondary)
            }
            secondaryFragment = null
        }
        invalidateOptionsMenu()
    }

    override fun openPathInOtherPane(path: Path, fromPane: PaneId?) {
        if (isActivityPickMode || supportFragmentManager.isStateSaved) return
        if (!dualPaneViewModel.isDualPaneEnabled) {
            enableDualPaneWithInitialTarget(
                initialDestination = ExplorerDestination.DIRECTORY,
                initialPath = path
            )
            return
        }
        val targetPane = (fromPane ?: dualPaneViewModel.activePane).opposite()
        fragmentFor(targetPane)?.navigateTo(path)
    }

    override fun openDestinationInOtherPane(destination: ExplorerDestination, fromPane: PaneId?) {
        if (isActivityPickMode || supportFragmentManager.isStateSaved) return
        if (!dualPaneViewModel.isDualPaneEnabled) {
            enableDualPaneWithInitialTarget(initialDestination = destination, initialPath = null)
            return
        }
        val targetPane = (fromPane ?: dualPaneViewModel.activePane).opposite()
        fragmentFor(targetPane)?.navigateToDestinationFromHost(destination)
    }

    override fun requestCopySelectedToOppositePane(preferredSource: PaneId?) {
        executeCrossPaneTransfer(isMove = false, preferredSource = preferredSource)
    }

    override fun requestMoveSelectedToOppositePane(preferredSource: PaneId?) {
        executeCrossPaneTransfer(isMove = true, preferredSource = preferredSource)
    }

    private fun executeCrossPaneTransfer(isMove: Boolean, preferredSource: PaneId?) {
        if (!dualPaneViewModel.isDualPaneEnabled) return
        val dir = if (preferredSource != null) {
            val count = dualPaneViewModel.snapshotFor(preferredSource)?.selectedCount ?: 0
            DualPaneLogic.TransferDirection(preferredSource, preferredSource.opposite(), count)
        } else {
            dualPaneViewModel.resolveTransferDirection()
        }
        val srcFrag = fragmentFor(dir.sourcePane) ?: return
        val dstFrag = fragmentFor(dir.targetPane) ?: return
        val dstSnap = dualPaneViewModel.snapshotFor(dir.targetPane)

        val selectedFiles = srcFrag.getSelectedFilesList()
        val targetPath = dstFrag.currentDirectoryPathOrNull()
        val targetDest = dstSnap?.destination ?: ExplorerDestination.HOME
        val targetReadOnly = dstSnap?.isCurrentDirReadOnly == true
        lifecycleScope.launch {
            val (dragSources, canonicalTargetStr) = withContext(Dispatchers.IO) {
                srcFrag.buildCanonicalDragSourceItems(selectedFiles) to
                    dstFrag.canonicalDirectoryPathStringOrNull()
            }
            if (isFinishing || !dualPaneViewModel.isDualPaneEnabled) return@launch
            val decision = DualPaneLogic.evaluateCrossPaneTransfer(
                sources = dragSources,
                targetDestination = targetDest,
                targetPath = canonicalTargetStr,
                targetIsReadOnly = targetReadOnly,
                isMove = isMove
            )
            if (!decision.allowed) {
                showToast(mapRejectionToMessageRes(decision.rejection))
                return@launch
            }
            if (targetPath == null) {
                showToast(R.string.dual_pane_err_target_not_dir)
                return@launch
            }
            val actionableSet = decision.actionablePaths.toHashSet()
            val filesToTransfer = selectedFiles.filterIndexed { index, _ ->
                dragSources.getOrNull(index)?.normalizedPath in actionableSet
            }
            if (filesToTransfer.isEmpty()) {
                showToast(R.string.dual_pane_err_same_dir)
                return@launch
            }
            val paths = filesToTransfer.map { it.path }.sortedBy { it.toUri() }
            if (isMove) {
                FileJobService.move(paths, targetPath, this@FileListActivity)
            } else {
                FileJobService.copy(paths, targetPath, this@FileListActivity)
            }
            srcFrag.clearSelectedFiles()
        }
    }

    private fun mapRejectionToMessageRes(rejection: DualPaneLogic.CrossPaneTransferRejection): Int =
        when (rejection) {
            DualPaneLogic.CrossPaneTransferRejection.NO_SELECTION -> R.string.dual_pane_err_no_selection
            DualPaneLogic.CrossPaneTransferRejection.TARGET_NOT_DIRECTORY -> R.string.dual_pane_err_target_not_dir
            DualPaneLogic.CrossPaneTransferRejection.TARGET_READ_ONLY -> R.string.dual_pane_err_target_readonly
            DualPaneLogic.CrossPaneTransferRejection.SAME_DIRECTORY -> R.string.dual_pane_err_same_dir
            DualPaneLogic.CrossPaneTransferRejection.SELF_OR_DESCENDANT -> R.string.dual_pane_err_self_descendant
            DualPaneLogic.CrossPaneTransferRejection.SOURCE_READ_ONLY_FOR_MOVE -> R.string.dual_pane_err_source_readonly
            DualPaneLogic.CrossPaneTransferRejection.SOURCE_ARCHIVE_FOR_MOVE -> R.string.dual_pane_err_source_archive
            DualPaneLogic.CrossPaneTransferRejection.NONE -> R.string.dual_pane_err_no_selection
        }

    override fun requestSwapPanes() {
        if (!dualPaneViewModel.isDualPaneEnabled) return
        val p = fragmentFor(PaneId.PRIMARY) ?: return
        val s = fragmentFor(PaneId.SECONDARY) ?: return
        p.resetTransientUiForHostSwap()
        s.resetTransientUiForHostSwap()
        val pSnap = p.exportTabsForHostTransfer()
        val sSnap = s.exportTabsForHostTransfer()
        p.importTabsFromHostTransfer(sSnap, clearReturnToCaller = false)
        s.importTabsFromHostTransfer(pSnap, clearReturnToCaller = true)
        dualPaneViewModel.scheduleCompareRecompute()
    }

    override fun requestMirrorPane(fromPane: PaneId?) {
        if (!dualPaneViewModel.isDualPaneEnabled) return
        val sourceId = fromPane ?: dualPaneViewModel.activePane
        val targetId = sourceId.opposite()
        val srcSnap = dualPaneViewModel.snapshotFor(sourceId) ?: return
        val dstFrag = fragmentFor(targetId) ?: return
        if (srcSnap.destination == ExplorerDestination.DIRECTORY && srcSnap.currentPath != null) {
            dstFrag.navigateTo(srcSnap.currentPath)
        } else {
            dstFrag.navigateToDestinationFromHost(srcSnap.destination)
        }
    }

    override fun requestToggleCompareMode() {
        if (!dualPaneViewModel.isDualPaneEnabled) return
        if (dualPaneViewModel.isCompareMode) {
            dualPaneViewModel.setCompareMode(false)
            return
        }
        val pSnap = dualPaneViewModel.primarySnapshot
        val sSnap = dualPaneViewModel.secondarySnapshot
        if (pSnap == null || sSnap == null ||
            pSnap.destination != ExplorerDestination.DIRECTORY ||
            sSnap.destination != ExplorerDestination.DIRECTORY ||
            pSnap.currentPath == null || sSnap.currentPath == null
        ) {
            showToast(R.string.dual_pane_compare_need_dirs)
            return
        }
        if (pSnap.isSearching || sSnap.isSearching) {
            showToast(R.string.dual_pane_compare_not_during_search)
            return
        }
        val extRoot = Environment.getExternalStorageDirectory().absolutePath
        val pPath = pSnap.currentPath
        val sPath = sSnap.currentPath
        val pFrag = fragmentFor(PaneId.PRIMARY)
        val sFrag = fragmentFor(PaneId.SECONDARY)
        lifecycleScope.launch {
            val (pCanonical, sCanonical) = withContext(Dispatchers.IO) {
                (pFrag?.canonicalDirectoryPathStringOrNull() ?: pPath.toString()) to
                    (sFrag?.canonicalDirectoryPathStringOrNull() ?: sPath.toString())
            }
            if (isFinishing || !dualPaneViewModel.isDualPaneEnabled) return@launch
            if (DualPaneLogic.areSameDirectory(
                    firstPath = pCanonical,
                    firstUri = pPath.toUri().toString(),
                    firstIsLinux = pPath.isLinuxPath,
                    secondPath = sCanonical,
                    secondUri = sPath.toUri().toString(),
                    secondIsLinux = sPath.isLinuxPath,
                    primaryExternalRoot = extRoot
                )
            ) {
                showToast(R.string.dual_pane_compare_same_dir)
                return@launch
            }
            dualPaneViewModel.setCompareMode(true)
            fragmentFor(PaneId.PRIMARY)?.pushCompareEntriesToHost()
            fragmentFor(PaneId.SECONDARY)?.pushCompareEntriesToHost()
        }
    }

    override fun requestSelectCompareDifferences(paneId: PaneId) {
        fragmentFor(paneId)?.selectCompareDifferencesInPane()
    }

    override fun requestJumpNextCompareDifference(paneId: PaneId) {
        fragmentFor(paneId)?.jumpToNextCompareDifferenceInPane()
    }

    override fun onPaneDragDroppedOnTab(
        targetPane: PaneId,
        tabIndex: Int,
        payload: DesktopDragPayload
    ) {
        fragmentFor(targetPane)?.handleDropOnTab(tabIndex, payload)
    }

    override fun clearSelectionInPane(paneId: PaneId) {
        fragmentFor(paneId)?.clearSelectedFiles()
    }

    override fun handlePaneTrashDrop(payload: DesktopDragPayload) {
        val srcFrag = fragmentFor(payload.sourcePaneId) ?: activePaneFragment() ?: return
        srcFrag.onDropFilesOnTrashFromHost(payload.files)
    }

    override fun isCtrlKeyHeld(): Boolean = isCtrlHeld

    override fun isShiftKeyHeld(): Boolean = isShiftHeld

    override fun notifyBackStateChanged() {
        updateCoordinatedBackEnabled()
    }

    override fun openTransfersDialog() {
        FileJobsDialog.show(this, this)
    }

    override fun onFragmentSearchCollapsed(paneId: PaneId) {
        if (!isDesktopSplitLayout &&
            dualPaneViewModel.isDualPaneEnabled &&
            dualPaneViewModel.activePane == paneId &&
            dualPaneViewModel.isPhoneSearchOverlayVisible
        ) {
            closePhoneDualSearch(clearQuery = false)
        }
    }

    override fun showFallbackTrashUndo(message: CharSequence, entries: List<TrashEntry>) {
        if (isFinishing || entries.isEmpty()) return
        primaryFragment?.showExternalTrashUndo(message, entries)
    }

    // endregion

    // region DualPaneActionRailView.Listener

    override fun onCopyToOppositeClicked() {
        requestCopySelectedToOppositePane()
    }

    override fun onMoveToOppositeClicked() {
        requestMoveSelectedToOppositePane()
    }

    override fun onSwapPanesClicked() {
        requestSwapPanes()
    }

    override fun onMirrorPaneClicked() {
        requestMirrorPane()
    }

    override fun onToggleCompareClicked() {
        requestToggleCompareMode()
    }

    override fun onExitDualPaneClicked() {
        if (dualPaneViewModel.isDualPaneEnabled) {
            toggleDualPane()
        }
    }

    // endregion

    // region NavigationFragment.Listener (Activity-hosted shared sidebar)

    override val currentPath: Path
        get() = dualPaneViewModel.snapshotFor(dualPaneViewModel.activePane)?.currentPath
            ?: dualPaneViewModel.primarySnapshot?.currentPath
            ?: intent?.extraPath
            ?: Settings.FILE_LIST_DEFAULT_DIRECTORY.valueCompat

    override val currentDestination: ExplorerDestination
        get() = dualPaneViewModel.snapshotFor(dualPaneViewModel.activePane)?.destination
            ?: ExplorerDestination.HOME

    override fun navigateTo(path: Path) {
        activePaneFragment()?.navigateTo(path)
    }

    override fun navigateToRoot(path: Path) {
        activePaneFragment()?.navigateToRoot(path)
    }

    override fun navigateToHome() {
        activePaneFragment()?.navigateToHome()
    }

    override fun navigateToFavorites() {
        activePaneFragment()?.navigateToFavorites()
    }

    override fun navigateToTrash() {
        activePaneFragment()?.navigateToTrash()
    }

    override fun navigateToDefaultRoot() {
        activePaneFragment()?.navigateToDefaultRoot()
    }

    override fun openPathInOtherPane(path: Path) {
        openPathInOtherPane(path, fromPane = null)
    }

    override fun openDestinationInOtherPane(destination: ExplorerDestination) {
        openDestinationInOtherPane(destination, fromPane = null)
    }

    override fun observeCurrentPath(owner: LifecycleOwner, observer: (Path) -> Unit) {
        dualPaneViewModel.activeNavigationPathLiveData.observe(owner) { path ->
            if (path != null) observer(path)
        }
    }

    override fun observeCurrentDestination(
        owner: LifecycleOwner,
        observer: (ExplorerDestination) -> Unit
    ) {
        dualPaneViewModel.activeNavigationDestinationLiveData.observe(owner, observer)
    }

    override fun closeNavigationDrawer() {
        closeMobileDrawer()
    }

    override fun canAcceptDropOnDirectory(files: List<FileItem>, targetPath: Path): Boolean =
        activePaneFragment()?.canAcceptDropOnDirectory(files, targetPath) == true

    override fun canAcceptDropOnTrash(files: List<FileItem>): Boolean =
        activePaneFragment()?.canAcceptDropOnTrash(files) == true

    override fun onDropFilesOnDirectory(payload: DesktopDragPayload, targetPath: Path) {
        val src = fragmentFor(payload.sourcePaneId) ?: activePaneFragment() ?: return
        src.onDropFilesOnDirectoryFromHost(payload, targetPath)
    }

    override fun onDropFilesOnTrash(payload: DesktopDragPayload) {
        handlePaneTrashDrop(payload)
    }

    // endregion

    // region Back, Intents, Keyboard & Pointer Dispatch

    private fun updateCoordinatedBackEnabled() {
        val active = activePaneFragment()
        val hasDualSelection = dualPaneViewModel.isDualPaneEnabled &&
            dualPaneViewModel.resolveTransferDirection().selectedCount > 0
        val enabled = isMobileDrawerOpen() ||
            hasDualSelection ||
            dualPaneViewModel.isPhoneSearchOverlayVisible ||
            (active != null && active.canHandleBackPress())
        coordinatedBackCallback.isEnabled = enabled
    }

    private fun handleCoordinatedBackPressed() {
        if (isMobileDrawerOpen()) {
            closeMobileDrawer()
            return
        }
        if (dualPaneViewModel.isDualPaneEnabled) {
            val transfer = dualPaneViewModel.resolveTransferDirection()
            if (transfer.selectedCount > 0) {
                fragmentFor(transfer.sourcePane)?.clearSelectedFiles()
                updateCoordinatedBackEnabled()
                return
            }
        }
        if (dualPaneViewModel.isPhoneSearchOverlayVisible) {
            closePhoneDualSearch(clearQuery = true)
            return
        }
        val active = activePaneFragment()
        if (active != null && active.handleBackPress()) {
            updateCoordinatedBackEnabled()
            return
        }
        coordinatedBackCallback.isEnabled = false
        onBackPressedDispatcher.onBackPressed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (consumeOpenTransfersExtraIfNeeded(intent)) {
            return
        }
        activePaneFragment()?.handleExternalIntent(intent)
    }

    private fun consumeOpenTransfersExtraIfNeeded(intent: Intent?): Boolean {
        if (intent?.getBooleanExtra(EXTRA_OPEN_TRANSFERS, false) == true) {
            intent.removeExtra(EXTRA_OPEN_TRANSFERS)
            window.decorView.post {
                if (!isFinishing && !isDestroyed) {
                    openTransfersDialog()
                }
            }
            return true
        }
        return false
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            isCtrlHeld = false
            isShiftHeld = false
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Track live Ctrl/Shift state for desktop mouse drop modifiers (BLK-3).
        if (event.keyCode == KeyEvent.KEYCODE_CTRL_LEFT || event.keyCode == KeyEvent.KEYCODE_CTRL_RIGHT) {
            isCtrlHeld = event.action == KeyEvent.ACTION_DOWN
        } else if (event.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || event.keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
            isShiftHeld = event.action == KeyEvent.ACTION_DOWN
        } else if (event.action == KeyEvent.ACTION_DOWN) {
            isCtrlHeld = event.isCtrlPressed
            isShiftHeld = event.isShiftPressed
        }

        if (handleActivityDualPaneKeyEvent(event)) {
            return true
        }
        val active = activePaneFragment()
        if (active != null && active.handleDesktopKeyEvent(event)) {
            return true
        }
        if (active != null && active.handleTvKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleActivityDualPaneKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val isEditTextFocused = currentFocus is EditText
        val hasNoMods = !event.isCtrlPressed && !event.isAltPressed && !event.isShiftPressed && !event.isMetaPressed
        val hasCtrlOnly = event.isCtrlPressed && !event.isAltPressed && !event.isShiftPressed && !event.isMetaPressed
        val hasShiftOnly = event.isShiftPressed && !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed
        val hasAltOnly = event.isAltPressed && !event.isCtrlPressed && !event.isShiftPressed && !event.isMetaPressed

        // F3 -> Toggle Dual-Panel
        if (event.keyCode == KeyEvent.KEYCODE_F3 && hasNoMods) {
            if (isEditTextFocused || isActivityPickMode) return false
            toggleDualPane()
            return true
        }
        if (!dualPaneViewModel.isDualPaneEnabled) return false

        // Tab (no mods) -> Switch active pane (strictly when focus is not in text field, drawer closed, and not navigating sidebar)
        if (event.keyCode == KeyEvent.KEYCODE_TAB && hasNoMods) {
            val focused = currentFocus
            if (isEditTextFocused || isMobileDrawerOpen() ||
                (focused != null && isViewDescendantOf(focused, binding.navigationFragment))
            ) {
                return false
            }
            val next = dualPaneViewModel.activePane.opposite()
            requestActivatePane(next)
            fragmentFor(next)?.requestFocusOnList()
            return true
        }

        if (isEditTextFocused) return false

        // F5 -> Copy to opposite pane when Smart Transfer Source has selection; otherwise falls through to Refresh!
        if (event.keyCode == KeyEvent.KEYCODE_F5 && hasNoMods) {
            val transfer = dualPaneViewModel.resolveTransferDirection()
            if (transfer.selectedCount > 0) {
                requestCopySelectedToOppositePane()
                return true
            }
            return false
        }
        // F6 -> Move to opposite pane
        if (event.keyCode == KeyEvent.KEYCODE_F6 && hasNoMods) {
            requestMoveSelectedToOppositePane()
            return true
        }
        // Ctrl+U -> Swap panes
        if (event.keyCode == KeyEvent.KEYCODE_U && hasCtrlOnly) {
            requestSwapPanes()
            return true
        }
        // Alt+O or Ctrl+= (AZERTY-safe: strip Ctrl meta mask when resolving unicodeChar) -> Mirror active folder
        val unctrlChar = event.getUnicodeChar(
            event.metaState and (KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or KeyEvent.META_CTRL_RIGHT_ON).inv()
        )
        if ((event.keyCode == KeyEvent.KEYCODE_O && hasAltOnly) ||
            (event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed &&
                (event.keyCode == KeyEvent.KEYCODE_EQUALS || unctrlChar == '='.code))
        ) {
            requestMirrorPane()
            return true
        }
        // Shift+F2 -> Toggle Compare Folders
        if (event.keyCode == KeyEvent.KEYCODE_F2 && hasShiftOnly) {
            requestToggleCompareMode()
            return true
        }
        return false
    }

    private fun isViewDescendantOf(view: View, ancestor: View): Boolean {
        var cur: View? = view
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent as? View
        }
        return false
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        // Activate hit pane BEFORE child dispatch on mouse clicks so right-clicking an inactive
        // pane activates it seamlessly without a dead click (MAJ-9).
        if (dualPaneViewModel.isDualPaneEnabled &&
            event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS
        ) {
            binding.dualPaneSplitLayout.paneAtScreenPoint(event.rawX, event.rawY)?.let { hit ->
                requestActivatePane(hit)
            }
        }
        val active = activePaneFragment()
        if (active != null && active.handleDesktopGenericMotionEvent(event)) {
            return true
        }
        if (super.dispatchGenericMotionEvent(event)) {
            return true
        }
        val action = event.actionMasked
        if ((action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) &&
            event.actionButton == MotionEvent.BUTTON_SECONDARY
        ) {
            return true
        }
        return false
    }

    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        val active = activePaneFragment()
        if (active != null && active.onKeyShortcut(keyCode, event)) {
            return true
        }
        return super.onKeyShortcut(keyCode, event)
    }

    override fun onDestroy() {
        cancelPendingSegmentHover()
        super.onDestroy()
    }

    // endregion

    companion object {
        private const val TAG_NAVIGATION = "explorer_navigation"
        private const val TAG_PRIMARY = "explorer_pane_primary"
        private const val TAG_SECONDARY = "explorer_pane_secondary"

        const val EXTRA_DESTINATION =
            "com.masticshell.android.files.intent.extra.DESTINATION"
        const val EXTRA_OPEN_TRANSFERS =
            "com.masticshell.android.files.intent.extra.OPEN_TRANSFERS"
        const val EXTRA_HIGHLIGHT_PATH =
            "com.masticshell.android.files.intent.extra.HIGHLIGHT_PATH"
        const val EXTRA_PICK_START_ON_HOME =
            "com.masticshell.android.files.intent.extra.PICK_START_ON_HOME"
        const val EXTRA_RETURN_TO_CALLER =
            "com.masticshell.android.files.intent.extra.RETURN_TO_CALLER"

        private fun isPickAction(action: String?): Boolean =
            action == Intent.ACTION_GET_CONTENT ||
                action == Intent.ACTION_OPEN_DOCUMENT ||
                action == Intent.ACTION_CREATE_DOCUMENT ||
                action == Intent.ACTION_OPEN_DOCUMENT_TREE

        fun createViewIntent(
            path: Path,
            highlightPath: Path? = null,
            returnToCaller: Boolean = false
        ): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_VIEW)
                .apply {
                    extraPath = path
                    if (highlightPath != null) {
                        putExtra(EXTRA_HIGHLIGHT_PATH, highlightPath.toUri().toString())
                    }
                    if (returnToCaller) {
                        putExtra(EXTRA_RETURN_TO_CALLER, true)
                    }
                }

        fun createPickCreateDocumentIntent(mimeType: String, fileName: String): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_CREATE_DOCUMENT)
                .setType(mimeType)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_TITLE, fileName)
                .putExtra(EXTRA_PICK_START_ON_HOME, true)

        fun createPickOpenDocumentIntent(mimeTypes: Array<String>): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_OPEN_DOCUMENT)
                .setType(MimeType.ANY.value)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
                .putExtra(EXTRA_PICK_START_ON_HOME, true)

        fun createOpenTransfersIntent(): Intent =
            FileListActivity::class.createIntent()
                .putExtra(EXTRA_OPEN_TRANSFERS, true)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
    }

    class OpenFileContract : ActivityResultContract<List<MimeType>, Path?>() {
        override fun createIntent(context: Context, input: List<MimeType>): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_OPEN_DOCUMENT)
                .setType(MimeType.ANY.value)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_MIME_TYPES, input.map { it.value }.toTypedArray())

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            if (resultCode == RESULT_OK) intent?.extraPath else null
    }

    class CreateFileContract : ActivityResultContract<Triple<MimeType, String?, Path?>, Path?>() {
        override fun createIntent(
            context: Context,
            input: Triple<MimeType, String?, Path?>
        ): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_CREATE_DOCUMENT)
                .setType(input.first.value)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .apply {
                    input.second?.let { putExtra(Intent.EXTRA_TITLE, it) }
                    input.third?.let { extraPath = it }
                }

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            if (resultCode == RESULT_OK) intent?.extraPath else null
    }

    class OpenDirectoryContract : ActivityResultContract<Path?, Path?>() {
        override fun createIntent(context: Context, input: Path?): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .apply { input?.let { extraPath = it } }

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            if (resultCode == RESULT_OK) intent?.extraPath else null
    }
}
