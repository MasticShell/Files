/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.app.ActivityManager
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.print.PrintManager
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.format.Formatter
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.PdfDisplayModeDialogBinding
import com.masticshell.android.files.databinding.PdfTextInputDialogBinding
import com.masticshell.android.files.databinding.PdfViewerActivityBinding
import com.masticshell.android.files.logging.AppLogStore
import com.masticshell.android.files.ui.Md3ActionSheetDialog
import com.masticshell.android.files.viewer.DocumentTabBarAdapter
import com.masticshell.android.files.viewer.DocumentTabLogic
import com.masticshell.android.files.viewer.DocumentTabUiItem
import com.masticshell.android.files.viewer.DocumentTaskKeyLogic
import com.masticshell.android.files.viewer.DocumentTaskRouter
import com.masticshell.android.files.viewer.DocumentViewerFamily
import com.masticshell.android.files.viewer.LiveTabRecord
import com.masticshell.android.files.viewer.LiveWindowRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Multi-tab standalone PDF Viewer running in isolated process android:process=":pdf_viewer".
 * Primary tabbed window uses launchMode="singleTask" (isDetachedWindow = false);
 * PdfDetachedViewerActivity overrides isDetachedWindow = true with singleTop + intoExisting.
 * Strictly avoids AppProvider / FileSystemProviders / Coil so :pdf_viewer stays lightweight.
 */
open class PdfViewerActivity : AppCompatActivity(), PdfReaderView.Listener {

    open val isDetachedWindow: Boolean = false

    private lateinit var binding: PdfViewerActivityBinding
    private lateinit var runtimeConfig: PdfViewerRuntimeConfig
    private lateinit var tabAdapter: DocumentTabBarAdapter
    private val sessionVm: PdfViewerSessionViewModel by lazy {
        ViewModelProvider(this)[PdfViewerSessionViewModel::class.java]
    }

    private var registeredLiveWindow = false
    private var isChromeVisible = true
    private var isSpeedDialOpen = false
    private var isSearchMode = false

    private var statusBarInsetTop = 0
    private var navBarInsetBottom = 0

    private var searchJob: Job? = null
    private var zoomPillJob: Job? = null
    private var saveStateJob: Job? = null
    private var searchMatchesByPage = TreeMap<Int, List<PdfSearchMatch>>()
    private var searchMatches: List<PdfSearchMatch> = emptyList()
    private var activeMatchIndex = -1
    private var activeMatchRef: PdfSearchMatch? = null
    private var currentSelection: PdfTextSelectionResult? = null
    private var activeDialog: Dialog? = null
    private var resumeAnimator: ObjectAnimator? = null
    private var resumePillGen = 0
    private var zoomPillGen = 0
    private var isZoomPillHiding = false

    private val saveAsLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { destUri ->
        val tabId = sessionVm.pendingSaveAsTabId
        sessionVm.pendingSaveAsTabId = null
        if (destUri != null) {
            val targetTab = sessionVm.findTab(tabId) ?: sessionVm.activeTab()
            if (targetTab != null) {
                copyPdfToUri(targetTab, destUri)
            }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        runtimeConfig = PdfViewerThemeHelper.loadConfig(newBase)
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        runtimeConfig = PdfViewerThemeHelper.loadConfig(this)
        PdfViewerThemeHelper.applyNightMode(delegate, runtimeConfig)
        PdfViewerThemeHelper.applyTheme(this, runtimeConfig)
        super.onCreate(savedInstanceState)
        AppLogStore.initialize(applicationContext, isPdfProcess = true)

        if (!sessionVm.initialized) {
            sessionVm.isDetached = isDetachedWindow
            sessionVm.windowId = DocumentTaskRouter.extractWindowId(
                intent = intent,
                family = DocumentViewerFamily.PDF,
                isDetached = isDetachedWindow
            )
        }

        // Handle external ACTION_VIEW arriving at Primary singleTask when empty (no saved state):
        // check detached-window dedupe first, then openInNewWindow forwarding before inflating UI.
        if (!isDetachedWindow && savedInstanceState == null && !sessionVm.initialized &&
            isExternalViewLaunch(intent)
        ) {
            if (tryHandleExternalPrimaryLaunchOnCreate(intent)) {
                return
            }
        }
        if (isDetachedWindow && savedInstanceState == null && !sessionVm.initialized &&
            safeStringExtra(intent, DocumentTaskRouter.EXTRA_TRANSFER_ID).isNullOrBlank()
        ) {
            PdfTabSessionStore.clearSessionIfNoLivePrimaryAsync(this)
        }

        if (runtimeConfig.isSecureScreen) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        binding = PdfViewerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyAmoledViewerBackground()
        setupInsets()
        setupTopBar()
        setupTabBar()
        setupSearchBar()
        setupSpeedDial()
        setupSelectionBar()
        setupFastScroller()
        setupResumePill()
        setupBackNavigation()

        binding.pdfReaderView.listener = this
        binding.pdfReaderView.hapticEnabled = runtimeConfig.isHapticFeedbackEnabled
        binding.fastScrollerView.hapticEnabled = runtimeConfig.isHapticFeedbackEnabled
        binding.errorOpenWithButton.setOnClickListener { openWithExternalApp() }
        binding.passwordUnlockButton.setOnClickListener {
            val tab = sessionVm.activeTab() ?: return@setOnClickListener
            val src = tab.loadedSource ?: return@setOnClickListener
            showPasswordDialog(tab, src, isWrongPassword = tab.wrongPasswordLastAttempt)
        }

        updateSystemBarAppearance()
        applyResponsiveChromeMetrics()

        PdfEnginePool.registerEvictionListener(sessionVm.windowId) { evictedTabId, evictedEngine ->
            if (!isDestroyed && !isFinishing && ::binding.isInitialized &&
                sessionVm.activeTabId == evictedTabId &&
                binding.pdfReaderView.isBoundTo(evictedEngine)
            ) {
                binding.pdfReaderView.release()
                dismissActiveDialog()
            }
        }

        when {
            sessionVm.initialized -> {
                // Survived configuration change (Dark Mode / fontScale / locale): rebind active tab.
                renderTabBar(scrollToActive = true)
                renderActiveTab(triggerOpenIfNeeded = true)
                publishLiveWindowState(persistSession = false)
            }
            savedInstanceState != null && restoreFromSavedState(savedInstanceState) -> {
                // Survived LMKD process kill: restore tabs strictly from saved state; never re-ingest
                // Activity.baseIntent (any fresh incoming intent arrives immediately in onNewIntent).
                sessionVm.initialized = true
                renderTabBar(scrollToActive = true)
                renderActiveTab(triggerOpenIfNeeded = true)
                publishLiveWindowState(persistSession = false)
            }
            else -> {
                sessionVm.initialized = true
                ingestIncomingIntent(intent, isInitialCreate = true)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!sessionVm.initialized) return
        captureActiveViewport()
        outState.putString(STATE_WINDOW_ID, sessionVm.windowId)
        outState.putString(STATE_ACTIVE_TAB_ID, sessionVm.activeTabId)
        outState.putString(STATE_PENDING_SAVE_AS_TAB_ID, sessionVm.pendingSaveAsTabId)
        val arr = JSONArray()
        for (tab in sessionVm.tabs) {
            arr.put(JSONObject().apply {
                put("tabId", tab.tabId)
                put("uri", tab.uri.toString())
                put("name", tab.displayName)
                if (!tab.displayPath.isNullOrBlank()) put("path", tab.displayPath)
                put("size", tab.fileSize)
                if (!tab.fallbackStateKey.isNullOrBlank()) put("fallbackKey", tab.fallbackStateKey)
                val cachedPath = tab.loadedSource?.cachedFile?.absolutePath ?: tab.cachedFilePathHint
                if (!cachedPath.isNullOrBlank()) put("cachedPath", cachedPath)
                put("mode", tab.displayMode.id)
                put("cover", tab.coverPage)
                put("page", tab.currentPageIndex)
                put("initialDone", tab.hasCompletedInitialOpen)
                val vp = tab.viewport
                if (vp != null) {
                    put("rot", vp.rotationDeg)
                    put("zoom", vp.zoom.toDouble())
                    val anc = vp.anchor
                    if (anc != null) {
                        put("ancPage", anc.pageIndex)
                        put("ancX", anc.relX.toDouble())
                        put("ancY", anc.relY.toDouble())
                        put("ancZoom", anc.zoom.toDouble())
                    }
                }
            })
        }
        outState.putString(STATE_TABS_JSON, arr.toString())
    }

    private fun restoreFromSavedState(savedInstanceState: Bundle): Boolean {
        val raw = savedInstanceState.getString(STATE_TABS_JSON) ?: return false
        val arr = try { JSONArray(raw) } catch (_: Exception) { return false }
        if (arr.length() == 0) return false
        savedInstanceState.getString(STATE_WINDOW_ID)?.takeIf { it.isNotBlank() }?.let {
            sessionVm.windowId = it
        }
        sessionVm.pendingSaveAsTabId = savedInstanceState.getString(STATE_PENDING_SAVE_AS_TAB_ID)
        sessionVm.tabs.clear()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val uriStr = o.optString("uri", "")
            val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: continue
            val tabId = o.optString("tabId", "").ifBlank { UUID.randomUUID().toString() }
            val name = o.optString("name", "document.pdf").ifBlank { "document.pdf" }
            val path = o.optString("path", "").takeIf { it.isNotEmpty() }
            val size = o.optLong("size", -1L)
            val fallbackKey = o.optString("fallbackKey", "").takeIf { it.isNotEmpty() }
            val cachedPath = o.optString("cachedPath", "").takeIf { it.isNotEmpty() }
            if (cachedPath != null && File(cachedPath).isFile) {
                PdfSourceLoader.registerActiveCachePath(cachedPath)
            }
            val identity = DocumentTaskRouter.computeIdentity(this, uri, displayPath = path)
            val tab = PdfTabState(
                tabId = tabId,
                uri = uri,
                displayName = name,
                displayPath = path,
                fileSize = size,
                fallbackStateKey = fallbackKey,
                identity = identity
            ).apply {
                cachedFilePathHint = cachedPath?.takeIf { File(it).isFile }
                displayMode = PdfDisplayMode.fromId(
                    o.optString("mode", PdfDisplayMode.VERTICAL_CONTINUOUS.id)
                )
                coverPage = o.optBoolean("cover", false)
                currentPageIndex = o.optInt("page", 0).coerceAtLeast(0)
                hasCompletedInitialOpen = o.optBoolean("initialDone", true)
                if (o.has("ancPage")) {
                    val anchor = PdfViewportMath.ReadingAnchor(
                        pageIndex = o.optInt("ancPage", currentPageIndex),
                        relX = o.optDouble("ancX", 0.5).toFloat(),
                        relY = o.optDouble("ancY", 0.0).toFloat(),
                        zoom = o.optDouble("ancZoom", 1.0).toFloat()
                    )
                    viewport = PdfViewportSnapshot(
                        anchor = anchor,
                        pageIndex = currentPageIndex,
                        displayMode = displayMode,
                        coverPage = coverPage,
                        rotationDeg = o.optInt("rot", 0),
                        zoom = anchor.zoom,
                        scrollX = 0f,
                        scrollY = 0f,
                        viewportWidth = 0,
                        viewportHeight = 0
                    )
                }
            }
            sessionVm.tabs += tab
        }
        if (sessionVm.tabs.isEmpty()) return false
        val savedActive = savedInstanceState.getString(STATE_ACTIVE_TAB_ID)
        sessionVm.activeTabId = sessionVm.findTab(savedActive)?.tabId ?: sessionVm.tabs.first().tabId
        return true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!::binding.isInitialized) return
        runtimeConfig = PdfViewerThemeHelper.loadConfig(this)
        setIntent(intent)
        ingestIncomingIntent(intent, isInitialCreate = false)
    }

    override fun onStart() {
        super.onStart()
        if (!::binding.isInitialized) return
        val active = sessionVm.activeTab() ?: return
        PdfEnginePool.pin(sessionVm.windowId, active.tabId)
        val existingEngine = PdfEnginePool.get(sessionVm.windowId, active.tabId)
        if (existingEngine != null && !existingEngine.isClosed) {
            if (binding.pdfReaderView.isBoundTo(existingEngine)) {
                binding.pdfReaderView.onResumeVisible()
            } else {
                val src = active.loadedSource
                if (src != null) {
                    bindEngineToUi(active, src, existingEngine, showResumeIfApplicable = false)
                }
            }
        } else {
            // Ensure PdfReaderView never retains a dangling closed engine while reopening.
            binding.pdfReaderView.release()
            if (active.loadedSource != null && !active.isLoading && !active.awaitingPassword && active.isHealthy) {
                openDocumentWithPassword(active, active.loadedSource!!, active.unlockedPassword)
            } else if (active.loadedSource == null && !active.isLoading && active.isHealthy) {
                startLoadingTab(active)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::binding.isInitialized) return
        val fresh = PdfViewerThemeHelper.loadConfig(this)
        runtimeConfig = fresh
        binding.pdfReaderView.hapticEnabled = fresh.isHapticFeedbackEnabled
        binding.fastScrollerView.hapticEnabled = fresh.isHapticFeedbackEnabled
        if (fresh.isSecureScreen) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun onPause() {
        super.onPause()
        if (!::binding.isInitialized) return
        captureActiveViewport()
        sessionVm.activeTab()?.let { persistReadingStateAsync(it) }
    }

    override fun onStop() {
        super.onStop()
        if (!::binding.isInitialized) return
        captureActiveViewport()
        binding.pdfReaderView.onTrimMemory(aggressive = true)
        PdfEnginePool.onWindowStopped(sessionVm.windowId, sessionVm.activeTabId)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::binding.isInitialized) return
        val aggressive = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (aggressive ||
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        ) {
            binding.pdfReaderView.onTrimMemory(aggressive)
            PdfEnginePool.onTrimMemory(sessionVm.windowId, sessionVm.activeTabId, aggressive)
        }
    }

    override fun onDestroy() {
        dismissActiveDialog()
        resumeAnimator?.cancel()
        searchJob?.cancel()
        zoomPillJob?.cancel()
        saveStateJob?.cancel()
        if (::binding.isInitialized) {
            captureActiveViewport()
            sessionVm.activeTab()?.let { persistReadingStateAsync(it) }
            binding.pdfReaderView.release()
        }
        if (sessionVm.initialized) {
            sessionVm.preserveCachedFilesOnClear = !isFinishing && !isChangingConfigurations
            if (!isChangingConfigurations) {
                PdfEnginePool.unregisterEvictionListener(sessionVm.windowId)
            }
        }
        // Only unregister live task when truly finishing (NOT on Dark Mode / fontScale recreate!).
        // Never clear PdfTabSessionStore here (swiping Recents or LMKD must keep the session!).
        if (isFinishing && !isChangingConfigurations && registeredLiveWindow) {
            DocumentTaskRouter.unregisterPdfLiveWindow(this, taskId)
            registeredLiveWindow = false
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::binding.isInitialized && !isChromeVisible && activeDialog == null) {
            val controller = WindowInsetsControllerCompat(window, binding.root)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::binding.isInitialized) return
        applyAmoledViewerBackground()
        updateSystemBarAppearance()
        applyResponsiveChromeMetrics()
        binding.fastScrollerView.refreshThemeColors()
        renderTabBar(scrollToActive = false)
        if (!isChromeVisible) {
            val controller = WindowInsetsControllerCompat(window, binding.root)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && ::binding.isInitialized) {
            val isSearchFocused = binding.searchEditText.hasFocus()
            val hasCtrlOnly = event.hasModifiers(android.view.KeyEvent.META_CTRL_ON)
            val hasCtrlShift = event.hasModifiers(
                android.view.KeyEvent.META_CTRL_ON or android.view.KeyEvent.META_SHIFT_ON
            )
            val hasCtrl = event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed
            val unicode = event.getUnicodeChar(
                event.metaState and android.view.KeyEvent.META_CTRL_MASK.inv()
            ).toChar()

            if (event.keyCode == android.view.KeyEvent.KEYCODE_ESCAPE && event.hasNoModifiers() &&
                event.repeatCount == 0 && isSearchMode
            ) {
                exitSearchMode()
                return true
            }
            if (event.keyCode == android.view.KeyEvent.KEYCODE_F && hasCtrlOnly && event.repeatCount == 0) {
                enterSearchMode()
                return true
            }
            if (activeDialog == null) {
                if (event.keyCode == android.view.KeyEvent.KEYCODE_W && hasCtrlOnly && event.repeatCount == 0) {
                    sessionVm.activeTab()?.let { closeTab(it.tabId) }
                    return true
                }
                if (event.keyCode == android.view.KeyEvent.KEYCODE_TAB && (hasCtrlOnly || hasCtrlShift) &&
                    event.repeatCount == 0 && sessionVm.tabs.size > 1
                ) {
                    val idx = sessionVm.activeIndex()
                    val delta = if (hasCtrlShift) -1 else 1
                    val nextIdx = (idx + delta + sessionVm.tabs.size) % sessionVm.tabs.size
                    selectTab(sessionVm.tabs[nextIdx].tabId)
                    return true
                }
                if (!isSearchFocused) {
                    // AZERTY / US / Numpad safe zoom shortcuts (Ctrl +/-/0 with or without Shift)
                    if (hasCtrl) {
                        when {
                            event.keyCode == android.view.KeyEvent.KEYCODE_PLUS ||
                                event.keyCode == android.view.KeyEvent.KEYCODE_EQUALS ||
                                event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ADD ||
                                unicode == '+' -> {
                                binding.pdfReaderView.zoomByFactor(1.25f)
                                return true
                            }
                            event.keyCode == android.view.KeyEvent.KEYCODE_MINUS ||
                                event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_SUBTRACT ||
                                unicode == '-' -> {
                                binding.pdfReaderView.zoomByFactor(0.8f)
                                return true
                            }
                            event.keyCode == android.view.KeyEvent.KEYCODE_0 ||
                                event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_0 ||
                                unicode == '0' -> {
                                binding.pdfReaderView.resetZoomToFit()
                                return true
                            }
                        }
                    }
                    if (event.hasNoModifiers()) {
                        when (event.keyCode) {
                            android.view.KeyEvent.KEYCODE_PAGE_DOWN -> {
                                binding.pdfReaderView.stepPageBy(1)
                                return true
                            }
                            android.view.KeyEvent.KEYCODE_PAGE_UP -> {
                                binding.pdfReaderView.stepPageBy(-1)
                                return true
                            }
                            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                val mode = sessionVm.activeTab()?.displayMode
                                if (mode == PdfDisplayMode.HORIZONTAL_PAGER || mode == PdfDisplayMode.DOUBLE_PAGE) {
                                    binding.pdfReaderView.stepPageBy(1)
                                    return true
                                }
                            }
                            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> {
                                val mode = sessionVm.activeTab()?.displayMode
                                if (mode == PdfDisplayMode.HORIZONTAL_PAGER || mode == PdfDisplayMode.DOUBLE_PAGE) {
                                    binding.pdfReaderView.stepPageBy(-1)
                                    return true
                                }
                            }
                            android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                                if (binding.pdfReaderView.scrollByKeyboardFraction(0.25f)) return true
                            }
                            android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                                if (binding.pdfReaderView.scrollByKeyboardFraction(-0.25f)) return true
                            }
                        }
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // region External launch forwarding & intent ingestion

    private fun isExternalViewLaunch(intent: Intent): Boolean {
        val hasInternal = runCatching {
            intent.hasExtra(DocumentTaskRouter.EXTRA_TRANSFER_ID) ||
                intent.hasExtra(DocumentTaskRouter.EXTRA_DOCUMENT_URI) ||
                intent.getBooleanExtra(DocumentTaskRouter.EXTRA_RESTORE_SESSION, false) ||
                !intent.getStringExtra(DocumentTaskRouter.EXTRA_FOCUS_TAB_ID).isNullOrBlank() ||
                !intent.getStringExtra(DocumentTaskRouter.EXTRA_CANONICAL_DOC_KEY).isNullOrBlank()
        }.getOrDefault(false)
        return !hasInternal && intent.action == Intent.ACTION_VIEW && intent.data != null
    }

    private fun tryHandleExternalPrimaryLaunchOnCreate(incoming: Intent): Boolean {
        val uri = DocumentTaskRouter.extractDocumentUri(incoming) ?: return false
        val identity = DocumentTaskRouter.computeIdentityFromIntent(this, incoming)
        val fallbackKey = safeStringExtra(incoming, PdfViewerContract.EXTRA_FALLBACK_STATE_KEY)
        // 1. Global dedupe against already-open Detached windows
        val hit = DocumentTaskRouter.findExistingTabInOtherWindows(
            context = this,
            family = DocumentViewerFamily.PDF,
            identity = identity,
            fallbackStateKey = fallbackKey,
            excludeWindowId = DocumentTabLogic.WINDOW_ID_PRIMARY
        )
        if (hit != null && !hit.isPrimary) {
            val focusIntent = buildDetachedRedirectIntent(incoming, uri, identity, fallbackKey, hit.windowId, hit.tabId, !hit.healthy)
            startActivitySafe(focusIntent)
            suppressTransitionAndFinish()
            return true
        }
        // 2. If user toggled "Open in new window", forward external launch to a fresh Detached window
        if (runtimeConfig.openInNewWindow) {
            // Directly clear stale saved session (this Activity is empty Primary in onCreate).
            PdfTabSessionStore.clearSessionAsync(this)
            return forwardExternalIntentToDetached(incoming, uri, identity, fallbackKey, finishSelf = true)
        }
        return false
    }

    private fun buildDetachedRedirectIntent(
        incoming: Intent,
        uri: Uri,
        identity: com.masticshell.android.files.viewer.DocumentIdentity,
        fallbackKey: String?,
        windowId: String,
        focusTabId: String,
        retryUnhealthy: Boolean
    ): Intent {
        val name = safeStringExtra(incoming, PdfViewerContract.EXTRA_DISPLAY_NAME)
        val path = safeStringExtra(incoming, PdfViewerContract.EXTRA_DISPLAY_PATH) ?: identity.localPosixPath
        val size = safeLongExtra(incoming, PdfViewerContract.EXTRA_FILE_SIZE, -1L)
        return DocumentTaskRouter.buildDetachedWindowIntent(
            context = this,
            family = DocumentViewerFamily.PDF,
            windowId = windowId
        ).apply {
            putExtra(DocumentTaskRouter.EXTRA_FOCUS_TAB_ID, focusTabId)
            if (retryUnhealthy) putExtra(DocumentTaskRouter.EXTRA_RETRY_IF_UNHEALTHY, true)
            putExtra(DocumentTaskRouter.EXTRA_DOCUMENT_URI, uri.toString())
            putExtra(DocumentTaskRouter.EXTRA_MIME_TYPE, "application/pdf")
            if (identity.canonicalKey.isNotBlank()) {
                putExtra(DocumentTaskRouter.EXTRA_CANONICAL_DOC_KEY, identity.canonicalKey)
            }
            if (!name.isNullOrBlank()) putExtra(PdfViewerContract.EXTRA_DISPLAY_NAME, name)
            if (!path.isNullOrBlank()) putExtra(PdfViewerContract.EXTRA_DISPLAY_PATH, path)
            if (size >= 0L) putExtra(PdfViewerContract.EXTRA_FILE_SIZE, size)
            if (!fallbackKey.isNullOrBlank()) putExtra(PdfViewerContract.EXTRA_FALLBACK_STATE_KEY, fallbackKey)
            DocumentTaskRouter.attachContentUriGrant(this@PdfViewerActivity, this, uri, includeWrite = false)
        }
    }

    private fun forwardExternalIntentToDetached(
        incoming: Intent,
        uri: Uri,
        identity: com.masticshell.android.files.viewer.DocumentIdentity,
        fallbackKey: String?,
        finishSelf: Boolean
    ): Boolean {
        val name = safeStringExtra(incoming, PdfViewerContract.EXTRA_DISPLAY_NAME)
        val path = safeStringExtra(incoming, PdfViewerContract.EXTRA_DISPLAY_PATH) ?: identity.localPosixPath
        val size = safeLongExtra(incoming, PdfViewerContract.EXTRA_FILE_SIZE, -1L)
        val detIntent = DocumentTaskRouter.buildDetachedWindowIntent(
            context = this,
            family = DocumentViewerFamily.PDF,
            windowId = UUID.randomUUID().toString()
        ).apply {
            putExtra(DocumentTaskRouter.EXTRA_DOCUMENT_URI, uri.toString())
            putExtra(DocumentTaskRouter.EXTRA_MIME_TYPE, "application/pdf")
            if (identity.canonicalKey.isNotBlank()) {
                putExtra(DocumentTaskRouter.EXTRA_CANONICAL_DOC_KEY, identity.canonicalKey)
            }
            if (!name.isNullOrBlank()) putExtra(PdfViewerContract.EXTRA_DISPLAY_NAME, name)
            if (!path.isNullOrBlank()) putExtra(PdfViewerContract.EXTRA_DISPLAY_PATH, path)
            if (size >= 0L) putExtra(PdfViewerContract.EXTRA_FILE_SIZE, size)
            if (!fallbackKey.isNullOrBlank()) putExtra(PdfViewerContract.EXTRA_FALLBACK_STATE_KEY, fallbackKey)
            DocumentTaskRouter.attachContentUriGrant(this@PdfViewerActivity, this, uri, includeWrite = false)
        }
        return try {
            startActivity(detIntent)
            if (finishSelf) suppressTransitionAndFinish()
            true
        } catch (_: SecurityException) {
            // During onCreate (before setContentView), fall back to opening directly in Primary
            // rather than leaving an uninflated blank window during an async stream copy.
            if (finishSelf) {
                return false
            }
            val fallbackName = name?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/')
                ?: "document.pdf"
            lifecycleScope.launch {
                val cached = runCatching {
                    PdfSourceLoader.copyUriToPrivateCache(this@PdfViewerActivity, uri, fallbackName, path, size)
                }.getOrNull()
                if (isDestroyed || isFinishing) {
                    cached?.close()
                    return@launch
                }
                if (cached == null) {
                    Toast.makeText(
                        this@PdfViewerActivity,
                        R.string.pdf_viewer_error_permission_expired,
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }
                val payload = PdfTabTransferPayload(
                    uri = uri,
                    displayName = cached.displayName,
                    displayPath = cached.displayPath,
                    fileSize = cached.fileSize,
                    fallbackStateKey = fallbackKey,
                    stateKey = null,
                    identity = identity,
                    loadedSource = cached,
                    viewport = null,
                    unlockedPassword = null,
                    hasCompletedInitialOpen = false
                )
                val tid = PdfTabTransferStore.putSingle(payload)
                val retryIntent = DocumentTaskRouter.buildDetachedWindowIntent(
                    context = this@PdfViewerActivity,
                    family = DocumentViewerFamily.PDF,
                    windowId = UUID.randomUUID().toString()
                ).putExtra(DocumentTaskRouter.EXTRA_TRANSFER_ID, tid)
                startActivitySafe(retryIntent)
            }
            true
        } catch (e: Exception) {
            AppLogStore.logError(this, "PDF", "Failed forwarding PDF to detached window", e)
            if (finishSelf) {
                false
            } else {
                Toast.makeText(this, R.string.pdf_viewer_error_open_failed, Toast.LENGTH_SHORT).show()
                true
            }
        }
    }

    private fun suppressTransitionAndFinish() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        if (isTaskRoot) finishAndRemoveTask() else finish()
    }

    private fun ingestIncomingIntent(incoming: Intent, isInitialCreate: Boolean) {
        // 1. Atomic Session Restore
        if (safeBoolExtra(incoming, DocumentTaskRouter.EXTRA_RESTORE_SESSION, false)) {
            restoreSavedSessionAtomically()
            return
        }

        // 2. RAM Transfer (Detach / Reintegrate / Promote)
        val transferId = safeStringExtra(incoming, DocumentTaskRouter.EXTRA_TRANSFER_ID)
        if (!transferId.isNullOrBlank()) {
            val claimed = PdfTabTransferStore.claim(transferId)
            if (claimed != null && claimed.first.isNotEmpty()) {
                ingestTransferredPayloads(claimed.first, claimed.second)
                return
            }
            if (sessionVm.tabs.isEmpty()) {
                closeWindowWithoutClearingSession()
                return
            }
        }

        // 3. Explicit Focus Tab (global dedupe hit)
        val focusTabId = safeStringExtra(incoming, DocumentTaskRouter.EXTRA_FOCUS_TAB_ID)
        val retryUnhealthy = safeBoolExtra(incoming, DocumentTaskRouter.EXTRA_RETRY_IF_UNHEALTHY, false)
        if (!focusTabId.isNullOrBlank()) {
            val target = sessionVm.findTab(focusTabId)
            if (target != null) {
                val freshUri = DocumentTaskRouter.extractDocumentUri(incoming)
                val shouldRetry = !target.isHealthy && (retryUnhealthy || freshUri != null)
                if (shouldRetry) {
                    if (freshUri != null) target.uri = freshUri
                    safeStringExtra(incoming, PdfViewerContract.EXTRA_DISPLAY_PATH)?.let { target.displayPath = it }
                    target.isHealthy = true
                    target.errorMessage = null
                    target.isPermissionError = false
                    if (sessionVm.activeTabId == target.tabId) {
                        resetTransientReaderUi()
                    }
                    target.closeResources(sessionVm.windowId, releaseCachedSource = true)
                }
                if (sessionVm.activeTabId != target.tabId) {
                    selectTab(target.tabId)
                } else if (shouldRetry) {
                    renderActiveTab(triggerOpenIfNeeded = true)
                }
                return
            }
        }

        // 4. Normal document open
        val uri = DocumentTaskRouter.extractDocumentUri(incoming)
        if (uri == null) {
            if (sessionVm.tabs.isEmpty()) {
                val errTab = PdfTabState(
                    uri = Uri.EMPTY,
                    displayName = getString(R.string.pdf_viewer_title),
                    displayPath = null,
                    fileSize = -1L,
                    fallbackStateKey = null,
                    identity = com.masticshell.android.files.viewer.DocumentIdentity("", null)
                ).apply {
                    isHealthy = false
                    errorMessage = getString(R.string.pdf_viewer_error_invalid_uri)
                    canOpenWithOnError = false
                }
                sessionVm.tabs += errTab
                sessionVm.activeTabId = errTab.tabId
                renderTabBar(scrollToActive = true)
                renderActiveTab(triggerOpenIfNeeded = false)
                publishLiveWindowState(persistSession = false)
            }
            return
        }

        val identity = DocumentTaskRouter.computeIdentityFromIntent(this, incoming)
        val fallbackKey = safeStringExtra(incoming, PdfViewerContract.EXTRA_FALLBACK_STATE_KEY)

        // Check if already open in THIS window first (dedupe within window!)
        val localMatch = findMatchingLocalTab(identity, fallbackKey)
        if (localMatch != null) {
            if (!localMatch.isHealthy) {
                localMatch.uri = uri
                localMatch.isHealthy = true
                localMatch.errorMessage = null
                localMatch.isPermissionError = false
                localMatch.closeResources(sessionVm.windowId, releaseCachedSource = true)
                if (sessionVm.activeTabId == localMatch.tabId) {
                    renderActiveTab(triggerOpenIfNeeded = true)
                } else {
                    selectTab(localMatch.tabId)
                }
            } else if (sessionVm.activeTabId != localMatch.tabId) {
                selectTab(localMatch.tabId)
            }
            return
        }

        // If external ACTION_VIEW arrived via onNewIntent on Primary:
        if (!isInitialCreate && !isDetachedWindow && isExternalViewLaunch(incoming)) {
            val otherHit = DocumentTaskRouter.findExistingTabInOtherWindows(
                context = this,
                family = DocumentViewerFamily.PDF,
                identity = identity,
                fallbackStateKey = fallbackKey,
                excludeWindowId = sessionVm.windowId
            )
            if (otherHit != null && !otherHit.isPrimary) {
                val focusIntent = buildDetachedRedirectIntent(
                    incoming, uri, identity, fallbackKey, otherHit.windowId, otherHit.tabId, !otherHit.healthy
                )
                startActivitySafe(focusIntent)
                return
            }
            if (runtimeConfig.openInNewWindow) {
                // Keep Primary alive with its existing tabs; forward new external PDF to Detached!
                forwardExternalIntentToDetached(incoming, uri, identity, fallbackKey, finishSelf = false)
                return
            }
        }

        // Enforce 20-tab soft cap per window
        if (sessionVm.tabs.size >= DocumentTabLogic.MAX_TABS_PER_WINDOW) {
            Toast.makeText(
                this,
                getString(R.string.tab_limit_reached, DocumentTabLogic.MAX_TABS_PER_WINDOW),
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        val extraName = safeStringExtra(incoming, PdfViewerContract.EXTRA_DISPLAY_NAME)
        val extraPath = safeStringExtra(incoming, PdfViewerContract.EXTRA_DISPLAY_PATH) ?: identity.localPosixPath
        val extraSize = safeLongExtra(incoming, PdfViewerContract.EXTRA_FILE_SIZE, -1L)
        val prelimName = extraName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: getString(R.string.pdf_viewer_title)

        val newTab = PdfTabState(
            uri = uri,
            displayName = prelimName,
            displayPath = extraPath,
            fileSize = extraSize,
            fallbackStateKey = fallbackKey,
            identity = identity
        )
        addAndActivateTab(newTab, persistSession = true)
    }

    private fun restoreSavedSessionAtomically() {
        if (sessionVm.tabs.isNotEmpty()) {
            // Primary already has live tabs; keep existing session without leaking resources.
            return
        }
        lifecycleScope.launch {
            val session = withContext(Dispatchers.IO) {
                PdfTabSessionStore.loadValidatedSession(this@PdfViewerActivity)
            }
            if (isDestroyed || isFinishing || sessionVm.tabs.isNotEmpty()) return@launch
            if (session == null || session.entries.isEmpty()) {
                closeWindowWithoutClearingSession()
                return@launch
            }
            sessionVm.tabs.clear()
            for (entry in session.entries) {
                val uri = runCatching { Uri.parse(entry.uriString) }.getOrNull() ?: continue
                val identity = DocumentTaskRouter.computeIdentity(
                    context = this@PdfViewerActivity,
                    uri = uri,
                    displayPath = entry.displayPath
                )
                sessionVm.tabs += PdfTabState(
                    uri = uri,
                    displayName = entry.displayName,
                    displayPath = entry.displayPath,
                    fileSize = entry.fileSize,
                    fallbackStateKey = entry.fallbackStateKey,
                    identity = identity
                )
            }
            if (sessionVm.tabs.isEmpty()) {
                closeWindowWithoutClearingSession()
                return@launch
            }
            val idx = session.activeIndex.coerceIn(0, sessionVm.tabs.lastIndex)
            sessionVm.activeTabId = sessionVm.tabs[idx].tabId
            renderTabBar(scrollToActive = true)
            // Eagerly load ONLY the active tab; sibling tabs lazy-load on click.
            renderActiveTab(triggerOpenIfNeeded = true)
            publishLiveWindowState(persistSession = true)
        }
    }

    private fun ingestTransferredPayloads(payloads: List<PdfTabTransferPayload>, activeIdx: Int) {
        var targetFocusTabId: String? = null
        val addedIndices = mutableListOf<String>()
        for ((index, payload) in payloads.withIndex()) {
            val existing = findMatchingLocalTab(payload.identity, payload.fallbackStateKey)
            if (existing != null) {
                // Close duplicate transferred lease since target already holds this doc.
                try { payload.loadedSource?.close() } catch (_: Throwable) {}
                if (index == activeIdx) targetFocusTabId = existing.tabId
                continue
            }
            if (sessionVm.tabs.size >= DocumentTabLogic.MAX_TABS_PER_WINDOW) {
                try { payload.loadedSource?.close() } catch (_: Throwable) {}
                Toast.makeText(
                    this,
                    getString(R.string.tab_limit_reached, DocumentTabLogic.MAX_TABS_PER_WINDOW),
                    Toast.LENGTH_SHORT
                ).show()
                continue
            }
            val tab = PdfTabState(
                uri = payload.uri,
                displayName = payload.displayName,
                displayPath = payload.displayPath,
                fileSize = payload.fileSize,
                fallbackStateKey = payload.fallbackStateKey,
                identity = payload.identity
            ).apply {
                loadedSource = payload.loadedSource
                cachedFilePathHint = payload.loadedSource?.cachedFile?.absolutePath
                stateKey = payload.stateKey
                viewport = payload.viewport
                unlockedPassword = payload.unlockedPassword
                hasCompletedInitialOpen = payload.hasCompletedInitialOpen
                if (payload.viewport != null) {
                    displayMode = payload.viewport.displayMode
                    coverPage = payload.viewport.coverPage
                    currentPageIndex = payload.viewport.pageIndex
                }
            }
            sessionVm.tabs += tab
            addedIndices += tab.tabId
            if (index == activeIdx) targetFocusTabId = tab.tabId
        }
        val focusId = targetFocusTabId ?: addedIndices.lastOrNull() ?: sessionVm.activeTabId
        if (focusId == null) {
            if (sessionVm.tabs.isEmpty()) closeWindowWithoutClearingSession()
            return
        }
        val prevId = sessionVm.activeTabId
        if (prevId != null && prevId != focusId) {
            captureActiveViewport()
            sessionVm.findTab(prevId)?.let { persistReadingStateAsync(it) }
            PdfEnginePool.trimInactiveInWindow(sessionVm.windowId, focusId, aggressive = false)
            resetTransientReaderUi()
        }
        sessionVm.activeTabId = focusId
        renderTabBar(scrollToActive = true)
        renderActiveTab(triggerOpenIfNeeded = true)
        publishLiveWindowState(persistSession = true)
    }

    private fun findMatchingLocalTab(
        identity: com.masticshell.android.files.viewer.DocumentIdentity,
        fallbackKey: String?
    ): PdfTabState? {
        if (identity.canonicalKey.isBlank()) return null
        return sessionVm.tabs.firstOrNull { tab ->
            DocumentTaskKeyLogic.matchesIdentity(
                targetKey = identity.canonicalKey,
                targetInode = identity.inode,
                targetFallbackStateKey = fallbackKey,
                existingKey = tab.identity.canonicalKey,
                existingInode = tab.identity.inode,
                existingFallbackStateKey = tab.stateKey ?: tab.fallbackStateKey
            )
        }
    }

    // endregion

    // region Tab lifecycle (add, select, close, closeOthers, detach, reintegrate)

    private fun addAndActivateTab(newTab: PdfTabState, persistSession: Boolean) {
        val outgoing = sessionVm.activeTab()
        if (outgoing != null) {
            captureActiveViewport()
            persistReadingStateAsync(outgoing)
            PdfEnginePool.trimInactiveInWindow(sessionVm.windowId, newTab.tabId, aggressive = false)
            resetTransientReaderUi()
        }
        sessionVm.tabs += newTab
        sessionVm.activeTabId = newTab.tabId
        setChromeVisible(true)
        renderTabBar(scrollToActive = true)
        renderActiveTab(triggerOpenIfNeeded = true)
        publishLiveWindowState(persistSession = persistSession)
    }

    private fun selectTab(tabId: String) {
        if (sessionVm.activeTabId == tabId) return
        val target = sessionVm.findTab(tabId) ?: return
        val outgoing = sessionVm.activeTab()
        if (outgoing != null) {
            captureActiveViewport()
            persistReadingStateAsync(outgoing)
            PdfEnginePool.trimInactiveInWindow(sessionVm.windowId, tabId, aggressive = false)
        }
        resetTransientReaderUi()
        sessionVm.activeTabId = target.tabId
        renderTabBar(scrollToActive = true)
        renderActiveTab(triggerOpenIfNeeded = true)
        publishLiveWindowState(persistSession = true)
    }

    private fun closeTab(tabId: String) {
        val idx = sessionVm.tabs.indexOfFirst { it.tabId == tabId }
        if (idx < 0) return
        val closingTab = sessionVm.tabs[idx]
        val wasActive = sessionVm.activeTabId == tabId
        if (wasActive) {
            captureActiveViewport()
        }
        persistReadingStateAsync(closingTab)

        val currentActiveIdx = sessionVm.activeIndex()
        val nextIdx = DocumentTabLogic.computeNextActiveIndexAfterClose(
            size = sessionVm.tabs.size,
            closingIndex = idx,
            currentActiveIndex = currentActiveIdx
        )

        // Always release PdfReaderView BEFORE closing engine/resources!
        if (wasActive) {
            resetTransientReaderUi()
        }
        closingTab.closeResources(sessionVm.windowId, releaseCachedSource = true)
        sessionVm.tabs.removeAt(idx)

        if (nextIdx < 0 || sessionVm.tabs.isEmpty()) {
            // Explicit last-tab close via × or "Close this tab"
            if (!wasActive) resetTransientReaderUi()
            if (registeredLiveWindow) {
                DocumentTaskRouter.unregisterPdfLiveWindow(this, taskId)
                registeredLiveWindow = false
            }
            if (!isDetachedWindow) {
                PdfTabSessionStore.clearSessionAsync(this)
            }
            if (isTaskRoot) finishAndRemoveTask() else finish()
            return
        }

        val nextTab = sessionVm.tabs[nextIdx]
        if (wasActive) {
            sessionVm.activeTabId = nextTab.tabId
            renderTabBar(scrollToActive = true)
            renderActiveTab(triggerOpenIfNeeded = true)
        } else {
            sessionVm.activeTabId = nextTab.tabId
            renderTabBar(scrollToActive = false)
            updateTaskLabelForActiveTab()
        }
        publishLiveWindowState(persistSession = true)
    }

    private fun closeOtherTabs(keepTabId: String) {
        val keep = sessionVm.findTab(keepTabId) ?: return
        val wasActive = sessionVm.activeTabId == keepTabId
        if (!wasActive) {
            captureActiveViewport()
            sessionVm.activeTab()?.let { persistReadingStateAsync(it) }
            resetTransientReaderUi()
        }
        val toRemove = sessionVm.tabs.filter { it.tabId != keepTabId }
        for (tab in toRemove) {
            persistReadingStateAsync(tab)
            tab.closeResources(sessionVm.windowId, releaseCachedSource = true)
        }
        sessionVm.tabs.clear()
        sessionVm.tabs += keep
        sessionVm.activeTabId = keep.tabId
        renderTabBar(scrollToActive = true)
        if (!wasActive) {
            renderActiveTab(triggerOpenIfNeeded = true)
        } else {
            updateTaskLabelForActiveTab()
        }
        publishLiveWindowState(persistSession = true)
    }

    private fun detachTabToNewWindow(tabId: String) {
        if (sessionVm.tabs.size < 2) return
        val tab = sessionVm.findTab(tabId) ?: return
        transferTabToTarget(tab, toPrimary = false)
    }

    private fun reintegrateTabToPrimary(tabId: String) {
        if (!isDetachedWindow) return
        val tab = sessionVm.findTab(tabId) ?: return
        val primaryAlive = DocumentTaskRouter.hasLivePrimaryWindow(this, DocumentViewerFamily.PDF)
        transferTabToTarget(tab, toPrimary = true, promotedNotice = !primaryAlive)
    }

    private fun transferTabToTarget(tab: PdfTabState, toPrimary: Boolean, promotedNotice: Boolean = false) {
        val isActive = sessionVm.activeTabId == tab.tabId
        if (isActive) {
            captureActiveViewport()
        }
        persistReadingStateAsync(tab)

        val uri = tab.uri
        val ownAuth = DocumentTaskRouter.ownAuthority(this)
        val needsExternalCacheFallback = uri.scheme.equals("content", ignoreCase = true) &&
            uri.authority != ownAuth &&
            tab.loadedSource?.cachedFile == null &&
            (tab.displayPath == null || !PdfLauncherLogic.isLocalPosixPath(tab.displayPath))

        val canGrantDirectly = !needsExternalCacheFallback ||
            runCatching {
                checkUriPermission(
                    uri,
                    Process.myPid(),
                    Process.myUid(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                ) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)

        if (!canGrantDirectly && tab.loadedSource != null) {
            // Defense-in-depth: copy external URI into private cache before relinquishing source window
            lifecycleScope.launch {
                val cached = runCatching {
                    PdfSourceLoader.copyUriToPrivateCache(
                        this@PdfViewerActivity,
                        uri,
                        tab.displayName,
                        tab.displayPath,
                        tab.fileSize
                    )
                }.getOrNull()
                if (isDestroyed || isFinishing || sessionVm.findTab(tab.tabId) == null) {
                    cached?.close()
                    return@launch
                }
                if (cached != null) {
                    tab.loadedSource?.close()
                    tab.loadedSource = cached
                    tab.cachedFilePathHint = cached.cachedFile?.absolutePath
                }
                completeTransferTab(tab, toPrimary, promotedNotice)
            }
            return
        }
        completeTransferTab(tab, toPrimary, promotedNotice)
    }

    private fun completeTransferTab(tab: PdfTabState, toPrimary: Boolean, promotedNotice: Boolean) {
        val idx = sessionVm.tabs.indexOfFirst { it.tabId == tab.tabId }
        if (idx < 0) return
        val wasActive = sessionVm.activeTabId == tab.tabId

        // Release PdfReaderView BEFORE closing engine so it never draws against a closing engine!
        if (wasActive) {
            resetTransientReaderUi()
        }
        tab.cancelAsyncJobs()
        PdfEnginePool.closeTab(sessionVm.windowId, tab.tabId)
        val leasedSource = tab.loadedSource
        val savedPassword = tab.unlockedPassword
        tab.loadedSource = null // Ownership temporarily transferred
        tab.unlockedPassword = null
        val payload = PdfTabTransferPayload(
            uri = tab.uri,
            displayName = tab.displayName,
            displayPath = tab.displayPath,
            fileSize = tab.fileSize,
            fallbackStateKey = tab.fallbackStateKey,
            stateKey = tab.stateKey,
            identity = tab.identity,
            loadedSource = leasedSource,
            viewport = tab.viewport,
            unlockedPassword = savedPassword,
            hasCompletedInitialOpen = tab.hasCompletedInitialOpen
        )
        val transferId = PdfTabTransferStore.putSingle(payload)

        fun buildDestIntent(attachGrant: Boolean): Intent = if (toPrimary) {
            DocumentTaskRouter.buildPrimaryWindowIntent(
                context = this,
                family = DocumentViewerFamily.PDF,
                action = DocumentTaskRouter.ACTION_PRIMARY_COMMAND
            )
        } else {
            DocumentTaskRouter.buildDetachedWindowIntent(
                context = this,
                family = DocumentViewerFamily.PDF,
                windowId = UUID.randomUUID().toString()
            )
        }.apply {
            putExtra(DocumentTaskRouter.EXTRA_TRANSFER_ID, transferId)
            putExtra(DocumentTaskRouter.EXTRA_DOCUMENT_URI, tab.uri.toString())
            if (attachGrant) {
                DocumentTaskRouter.attachContentUriGrant(this@PdfViewerActivity, this, tab.uri, includeWrite = false)
            }
        }

        // Only attach external URI grant if file is NOT already cached in private cache.
        val shouldAttachGrant = leasedSource?.cachedFile == null
        var launched = false
        try {
            startActivity(buildDestIntent(attachGrant = shouldAttachGrant))
            launched = true
        } catch (_: SecurityException) {
            if (shouldAttachGrant) {
                // Provider rejected URI re-grant: reclaim transfer, copy into private cache, retry!
                val reclaimed = PdfTabTransferStore.claim(transferId)
                val restoredSource = reclaimed?.first?.firstOrNull()?.loadedSource ?: leasedSource
                tab.loadedSource = restoredSource
                tab.unlockedPassword = savedPassword
                lifecycleScope.launch {
                    val cached = runCatching {
                        PdfSourceLoader.copyUriToPrivateCache(
                            this@PdfViewerActivity,
                            tab.uri,
                            tab.displayName,
                            tab.displayPath,
                            tab.fileSize
                        )
                    }.getOrNull()
                    if (isDestroyed || isFinishing || sessionVm.findTab(tab.tabId) == null) {
                        cached?.close()
                        return@launch
                    }
                    if (cached != null) {
                        tab.loadedSource?.close()
                        tab.loadedSource = cached
                        tab.cachedFilePathHint = cached.cachedFile?.absolutePath
                        completeTransferTab(tab, toPrimary, promotedNotice)
                    } else {
                        Toast.makeText(
                            this@PdfViewerActivity,
                            R.string.pdf_viewer_error_permission_expired,
                            Toast.LENGTH_LONG
                        ).show()
                        if (sessionVm.activeTabId == tab.tabId) {
                            renderActiveTab(triggerOpenIfNeeded = true)
                        }
                    }
                }
                return
            }
        } catch (e: Exception) {
            AppLogStore.logError(this, "PDF", "Failed to launch transfer window", e)
        }

        if (!launched) {
            // Rollback cleanly so the user NEVER loses their open tab!
            val reclaimed = PdfTabTransferStore.claim(transferId)
            tab.loadedSource = reclaimed?.first?.firstOrNull()?.loadedSource ?: leasedSource
            tab.unlockedPassword = savedPassword
            Toast.makeText(this, R.string.pdf_viewer_error_open_failed, Toast.LENGTH_SHORT).show()
            if (wasActive) {
                renderActiveTab(triggerOpenIfNeeded = true)
            }
            return
        }

        if (promotedNotice) {
            Toast.makeText(this, R.string.doc_tab_promoted_primary, Toast.LENGTH_SHORT).show()
        }

        val currentIdx = sessionVm.tabs.indexOfFirst { it.tabId == tab.tabId }
        if (currentIdx < 0) return
        val nextIdx = DocumentTabLogic.computeNextActiveIndexAfterClose(
            size = sessionVm.tabs.size,
            closingIndex = currentIdx,
            currentActiveIndex = sessionVm.activeIndex()
        )
        sessionVm.tabs.removeAt(currentIdx)

        if (nextIdx < 0 || sessionVm.tabs.isEmpty()) {
            if (!wasActive) resetTransientReaderUi()
            if (registeredLiveWindow) {
                DocumentTaskRouter.unregisterPdfLiveWindow(this, taskId)
                registeredLiveWindow = false
            }
            // Detached window closing via reintegrate MUST NOT clear Primary's session!
            if (isTaskRoot) finishAndRemoveTask() else finish()
            return
        }

        val nextTab = sessionVm.tabs[nextIdx]
        if (wasActive) {
            sessionVm.activeTabId = nextTab.tabId
            renderTabBar(scrollToActive = true)
            renderActiveTab(triggerOpenIfNeeded = true)
        } else {
            sessionVm.activeTabId = nextTab.tabId
            renderTabBar(scrollToActive = false)
            updateTaskLabelForActiveTab()
        }
        publishLiveWindowState(persistSession = true)
    }

    private fun closeWindowWithoutClearingSession() {
        if (registeredLiveWindow) {
            DocumentTaskRouter.unregisterPdfLiveWindow(this, taskId)
            registeredLiveWindow = false
        }
        if (isTaskRoot) finishAndRemoveTask() else finish()
    }

    private fun resetTransientReaderUi() {
        dismissActiveDialog()
        dismissResumePill(immediate = true)
        if (isSearchMode) exitSearchMode()
        setSpeedDialOpen(false)
        currentSelection = null
        binding.selectionActionCard.isVisible = false
        zoomPillJob?.cancel()
        isZoomPillHiding = false
        binding.zoomPillCard.animate().cancel()
        binding.zoomPillCard.isVisible = false
        binding.fastScrollerView.resetAndHide()
        binding.pdfReaderView.release()
    }

    private fun captureActiveViewport() {
        val active = sessionVm.activeTab() ?: return
        if (!::binding.isInitialized) return
        val snap = binding.pdfReaderView.captureViewportSnapshot() ?: return
        active.viewport = snap
        active.currentPageIndex = snap.pageIndex
        active.displayMode = snap.displayMode
        active.coverPage = snap.coverPage
    }

    // endregion

    // region Active Tab Rendering & Async Loading

    private fun renderTabBar(scrollToActive: Boolean) {
        if (!::tabAdapter.isInitialized) return
        val activeId = sessionVm.activeTabId
        val items = sessionVm.tabs.map { tab ->
            DocumentTabUiItem(
                tabId = tab.tabId,
                title = tab.displayName,
                iconRes = R.drawable.document_icon_white_24dp,
                isActive = tab.tabId == activeId,
                isModified = false
            )
        }
        tabAdapter.submitList(items) {
            if (scrollToActive && ::binding.isInitialized) {
                val idx = sessionVm.activeIndex()
                if (idx in items.indices) {
                    binding.pdfTabBarRecyclerView.smoothScrollToPosition(idx)
                }
            }
        }
        updateTaskLabelForActiveTab()
    }

    private fun renderActiveTab(triggerOpenIfNeeded: Boolean) {
        val tab = sessionVm.activeTab() ?: return
        PdfEnginePool.pin(sessionVm.windowId, tab.tabId)

        binding.titleText.text = tab.displayName
        binding.shareButton.isEnabled = !tab.isPermissionError
        binding.shareButton.alpha = if (tab.isPermissionError) 0.38f else 1f
        updateTaskLabelForActiveTab()

        // 1. Password locked state
        if (tab.awaitingPassword && tab.loadedSource != null) {
            binding.subtitleText.isVisible = false
            binding.loadingContainer.isVisible = false
            binding.mainFabCard.isVisible = false
            binding.errorContainer.isVisible = true
            binding.errorText.text = getString(R.string.pdf_viewer_password_locked_hint)
            binding.errorOpenWithButton.isVisible = false
            binding.passwordUnlockButton.isVisible = true
            setChromeVisible(true)
            showPasswordDialog(tab, tab.loadedSource!!, isWrongPassword = tab.wrongPasswordLastAttempt)
            return
        }

        // 2. Error state
        if (!tab.isHealthy && tab.errorMessage != null) {
            showTabErrorUi(tab)
            return
        }

        // 3. Engine already open in PdfEnginePool -> bind immediately with preserved viewport!
        val openEngine = PdfEnginePool.get(sessionVm.windowId, tab.tabId)
        val source = tab.loadedSource
        if (openEngine != null && source != null) {
            bindEngineToUi(tab, source, openEngine, showResumeIfApplicable = false)
            return
        }

        // 4. Loading state or trigger lazy load / reopen
        showTabLoadingUi(tab)
        if (!triggerOpenIfNeeded) return
        if (tab.isLoading) return
        if (source != null) {
            openDocumentWithPassword(tab, source, tab.unlockedPassword)
        } else {
            startLoadingTab(tab)
        }
    }

    private fun showTabLoadingUi(tab: PdfTabState) {
        binding.subtitleText.isVisible = false
        binding.errorContainer.isVisible = false
        binding.passwordUnlockButton.isVisible = false
        binding.mainFabCard.isVisible = false
        binding.loadingContainer.isVisible = true
        if (tab.downloadBytesRead > 0L) {
            binding.loadingProgressBar.isVisible = true
            val permille = PdfViewportMath.computeStreamingPermille(tab.downloadBytesRead, tab.downloadTotalBytes)
            if (permille >= 0) {
                binding.loadingProgressBar.isIndeterminate = false
                binding.loadingProgressBar.max = 1000
                binding.loadingProgressBar.progress = permille
                val pct = (permille / 10).coerceIn(0, 100)
                binding.loadingText.text = getString(R.string.pdf_viewer_downloading_percent_format, pct)
            } else {
                binding.loadingProgressBar.isIndeterminate = true
                binding.loadingText.text = getString(
                    R.string.pdf_viewer_downloading_bytes_format,
                    Formatter.formatShortFileSize(this, tab.downloadBytesRead)
                )
            }
        } else {
            binding.loadingProgressBar.isVisible = false
            binding.loadingText.text = getString(R.string.pdf_viewer_loading)
        }
    }

    private fun showTabErrorUi(tab: PdfTabState) {
        binding.subtitleText.isVisible = false
        binding.loadingContainer.isVisible = false
        binding.mainFabCard.isVisible = false
        binding.errorText.text = tab.errorMessage ?: getString(R.string.pdf_viewer_error_open_failed)
        binding.errorOpenWithButton.isVisible = tab.canOpenWithOnError
        binding.passwordUnlockButton.isVisible = false
        binding.shareButton.isEnabled = !tab.isPermissionError
        binding.shareButton.alpha = if (tab.isPermissionError) 0.38f else 1f
        binding.errorContainer.isVisible = true
        setChromeVisible(true)
    }

    private fun startLoadingTab(tab: PdfTabState) {
        tab.cancelAsyncJobs()
        val gen = tab.loadGen
        tab.isLoading = true
        tab.isHealthy = true
        tab.errorMessage = null
        tab.isPermissionError = false
        tab.downloadBytesRead = 0L
        tab.downloadTotalBytes = -1L

        if (sessionVm.activeTabId == tab.tabId) {
            showTabLoadingUi(tab)
        }

        // Reuse surviving cached file from LMKD restore ONLY if strictly inside our private cache dir
        val hintPath = tab.cachedFilePathHint
        if (hintPath != null) {
            val f = File(hintPath)
            val cacheRootCanonical = runCatching {
                File(cacheDir, "pdf_viewer").canonicalPath + File.separator
            }.getOrNull()
            val fileCanonical = runCatching { f.canonicalPath }.getOrNull()
            val isSafePrivateCache = cacheRootCanonical != null &&
                fileCanonical != null &&
                fileCanonical.startsWith(cacheRootCanonical)
            if (isSafePrivateCache && f.isFile && f.canRead() && f.length() > 0L) {
                PdfSourceLoader.registerActiveCachePath(f.absolutePath)
                val restoredSource = LoadedPdfSource(
                    originalUri = tab.uri,
                    displayName = tab.displayName,
                    displayPath = tab.displayPath,
                    fileSize = if (tab.fileSize > 0L) tab.fileSize else f.length(),
                    cachedFile = f,
                    pfdProvider = { android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY) }
                )
                tab.loadedSource = restoredSource
                tab.isLoading = false
                if (sessionVm.activeTabId == tab.tabId) {
                    openDocumentWithPassword(tab, restoredSource, tab.unlockedPassword)
                }
                return
            } else {
                tab.cachedFilePathHint = null
            }
        }

        val appCtx = applicationContext
        tab.loadJob = lifecycleScope.launch {
            val loadedRef = AtomicReference<LoadedPdfSource?>(null)
            try {
                val source = PdfSourceLoader.load(
                    context = appCtx,
                    uri = tab.uri,
                    extraDisplayName = tab.displayName,
                    extraDisplayPath = tab.displayPath,
                    extraFileSize = tab.fileSize,
                    resultSlot = loadedRef,
                    onProgress = { read, total ->
                        tab.downloadBytesRead = read
                        tab.downloadTotalBytes = total
                        runOnUiThread {
                            if (isDestroyed || isFinishing || tab.loadGen != gen) return@runOnUiThread
                            if (sessionVm.activeTabId == tab.tabId) {
                                showTabLoadingUi(tab)
                            }
                        }
                    }
                ).also { loadedRef.set(it) }

                if (!isActive || isDestroyed || isFinishing || tab.loadGen != gen ||
                    sessionVm.findTab(tab.tabId) == null
                ) {
                    loadedRef.getAndSet(null)?.close()
                    return@launch
                }
                tab.loadedSource = source
                tab.cachedFilePathHint = source.cachedFile?.absolutePath
                tab.displayName = source.displayName
                if (!source.displayPath.isNullOrBlank()) tab.displayPath = source.displayPath
                if (source.fileSize >= 0L) tab.fileSize = source.fileSize
                loadedRef.set(null)
                tab.isLoading = false

                renderTabBar(scrollToActive = false)
                // Only open PdfDocumentEngine eagerly if this tab is still the active tab!
                if (sessionVm.activeTabId == tab.tabId) {
                    binding.titleText.text = source.displayName
                    openDocumentWithPassword(tab, source, tab.unlockedPassword)
                }
            } catch (e: CancellationException) {
                loadedRef.getAndSet(null)?.close()
                if (tab.loadGen == gen) tab.isLoading = false
                throw e
            } catch (_: SecurityException) {
                loadedRef.getAndSet(null)?.close()
                if (tab.loadGen == gen) tab.isLoading = false
                if (isDestroyed || isFinishing || tab.loadGen != gen) return@launch
                AppLogStore.logActivity(
                    this@PdfViewerActivity,
                    "PDF",
                    "Expired or denied URI permission loading PDF: ${tab.displayPath ?: tab.uri}"
                )
                markTabError(tab, getString(R.string.pdf_viewer_error_permission_expired), canOpenWith = false)
            } catch (e: Exception) {
                loadedRef.getAndSet(null)?.close()
                if (tab.loadGen == gen) tab.isLoading = false
                if (isDestroyed || isFinishing || tab.loadGen != gen) return@launch
                AppLogStore.logError(
                    this@PdfViewerActivity,
                    "PDF",
                    "Failed to load PDF: ${tab.displayPath ?: tab.uri}",
                    e
                )
                markTabError(tab, e.localizedMessage ?: getString(R.string.pdf_viewer_error_open_failed))
            }
        }
    }

    private fun openDocumentWithPassword(tab: PdfTabState, source: LoadedPdfSource, password: String?) {
        tab.openJob?.cancel()
        val gen = ++tab.loadGen
        tab.isLoading = true
        tab.awaitingPassword = false
        tab.isHealthy = true
        tab.errorMessage = null

        if (sessionVm.activeTabId == tab.tabId) {
            showTabLoadingUi(tab)
        }

        tab.openJob = lifecycleScope.launch {
            val openedRef = AtomicReference<PdfDocumentEngine?>(null)
            try {
                val key = PdfReadingStateStore.computeKey(
                    source.originalUri,
                    source.displayPath,
                    source.fileSize
                )
                val fallbackKey = tab.fallbackStateKey?.takeIf { it != key }
                val saved = if (!tab.hasCompletedInitialOpen && tab.viewport == null) {
                    withContext(Dispatchers.IO) {
                        val primary = PdfReadingStateStore.load(this@PdfViewerActivity, key)
                        val fallback = if (fallbackKey != null) {
                            PdfReadingStateStore.load(this@PdfViewerActivity, fallbackKey)
                        } else {
                            null
                        }
                        PdfLauncherLogic.pickBestSavedState(primary, fallback)
                    }
                } else {
                    null
                }
                val pageHint = tab.viewport?.pageIndex ?: saved?.lastPageIndex ?: tab.currentPageIndex
                val opened = withContext(Dispatchers.IO) {
                    PdfDocumentEngine.open(
                        pfdProvider = source.pfdProvider,
                        password = password,
                        appContext = applicationContext,
                        initialPageHint = pageHint
                    ).also { openedRef.set(it) }
                }

                if (!isActive || isDestroyed || isFinishing || tab.loadGen != gen ||
                    sessionVm.findTab(tab.tabId) == null
                ) {
                    openedRef.getAndSet(null)?.close()
                    return@launch
                }

                val isStillActive = sessionVm.activeTabId == tab.tabId
                openedRef.set(null)
                tab.isLoading = false
                tab.unlockedPassword = password
                tab.stateKey = key
                tab.pageCount = opened.pageCount
                val resolvedIdentity = DocumentTaskRouter.computeIdentity(
                    context = this@PdfViewerActivity,
                    uri = source.originalUri,
                    displayPath = source.displayPath
                )
                tab.identity = resolvedIdentity
                tab.isHealthy = true
                tab.isPermissionError = false
                tab.errorMessage = null

                val firstTimeOpen = !tab.hasCompletedInitialOpen
                if (firstTimeOpen && saved != null && tab.viewport == null) {
                    tab.supersedeStateKey = fallbackKey
                    tab.displayMode = saved.displayMode
                    tab.coverPage = saved.coverPage
                    tab.currentPageIndex = saved.lastPageIndex.coerceIn(0, opened.pageCount - 1)
                } else {
                    tab.currentPageIndex = tab.currentPageIndex.coerceIn(0, opened.pageCount - 1)
                }
                tab.hasCompletedInitialOpen = true

                if (tab.supersedeStateKey != null) {
                    persistReadingStateAsync(tab)
                }
                publishLiveWindowState(persistSession = true)

                if (isStillActive) {
                    PdfEnginePool.put(sessionVm.windowId, tab.tabId, opened, pinActive = true)
                    bindEngineToUi(tab, source, opened, showResumeIfApplicable = firstTimeOpen && tab.viewport == null)
                } else {
                    // User already switched away while opening: close immediately instead of evicting
                    // another visible window's engine; tab will reopen fast from LoadedPdfSource on tap.
                    opened.close()
                }

                AppLogStore.logActivity(
                    this@PdfViewerActivity,
                    "PDF",
                    "Opened PDF (${opened.pageCount} pages): ${source.displayPath ?: source.displayName}"
                )
            } catch (e: CancellationException) {
                openedRef.getAndSet(null)?.close()
                if (tab.loadGen == gen) tab.isLoading = false
                throw e
            } catch (e: PdfPasswordRequiredException) {
                openedRef.getAndSet(null)?.close()
                if (tab.loadGen == gen) tab.isLoading = false
                if (isDestroyed || isFinishing || tab.loadGen != gen) return@launch
                if (!PdfDocumentEngine.supportsPasswordOnDevice()) {
                    markTabError(tab, getString(R.string.pdf_viewer_error_password_unsupported))
                } else {
                    tab.awaitingPassword = true
                    tab.wrongPasswordLastAttempt = e.isWrongPassword
                    if (sessionVm.activeTabId == tab.tabId) {
                        renderActiveTab(triggerOpenIfNeeded = false)
                    }
                }
            } catch (_: SecurityException) {
                openedRef.getAndSet(null)?.close()
                if (tab.loadGen == gen) tab.isLoading = false
                if (isDestroyed || isFinishing || tab.loadGen != gen) return@launch
                AppLogStore.logActivity(
                    this@PdfViewerActivity,
                    "PDF",
                    "Expired or denied URI permission opening PDF: ${source.displayPath ?: source.originalUri}"
                )
                markTabError(tab, getString(R.string.pdf_viewer_error_permission_expired), canOpenWith = false)
            } catch (e: Exception) {
                openedRef.getAndSet(null)?.close()
                if (tab.loadGen == gen) tab.isLoading = false
                if (isDestroyed || isFinishing || tab.loadGen != gen) return@launch
                AppLogStore.logError(
                    this@PdfViewerActivity,
                    "PDF",
                    "Failed to open PDF: ${source.displayPath ?: source.originalUri}",
                    e
                )
                markTabError(tab, e.localizedMessage ?: getString(R.string.pdf_viewer_error_open_failed))
            }
        }
    }

    private fun bindEngineToUi(
        tab: PdfTabState,
        source: LoadedPdfSource,
        opened: PdfDocumentEngine,
        showResumeIfApplicable: Boolean
    ) {
        binding.loadingContainer.isVisible = false
        binding.errorContainer.isVisible = false
        binding.passwordUnlockButton.isVisible = false
        binding.mainFabCard.isVisible = true
        if (isChromeVisible) {
            binding.fabSpeedDialContainer.animate().cancel()
            binding.fabSpeedDialContainer.isVisible = true
            binding.fabSpeedDialContainer.alpha = 1f
            binding.fabSpeedDialContainer.translationY = 0f
        }
        binding.titleText.text = source.displayName
        updateSubtitle(opened.pageCount, source.fileSize, tab.currentPageIndex)

        val snap = tab.viewport
        binding.pdfReaderView.bind(
            engine = opened,
            scope = lifecycleScope,
            mode = tab.displayMode,
            coverPage = tab.coverPage,
            initialPage = tab.currentPageIndex,
            initialViewport = snap
        )
        if (isSearchMode && searchMatchesByPage.isNotEmpty()) {
            binding.pdfReaderView.setSearchResultsMap(
                matchesByPage = LinkedHashMap(searchMatchesByPage),
                active = activeMatchRef,
                scrollToActive = false
            )
        }
        binding.fastScrollerView.updatePosition(
            scrollFraction = if (opened.pageCount > 1) {
                tab.currentPageIndex.toFloat() / (opened.pageCount - 1)
            } else 0f,
            pageOneBased = tab.currentPageIndex + 1,
            pageCount = opened.pageCount,
            show = opened.pageCount > 1
        )
        if (showResumeIfApplicable && tab.currentPageIndex > 0) {
            showResumePill(tab.currentPageIndex + 1)
        }
    }

    private fun markTabError(tab: PdfTabState, message: String, canOpenWith: Boolean = true) {
        tab.isHealthy = false
        tab.isPermissionError = !canOpenWith
        tab.errorMessage = message
        tab.canOpenWithOnError = canOpenWith
        tab.awaitingPassword = false
        publishLiveWindowState(persistSession = false)
        if (sessionVm.activeTabId == tab.tabId) {
            showTabErrorUi(tab)
        }
    }

    private fun activeEngine(): PdfDocumentEngine? {
        val active = sessionVm.activeTab() ?: return null
        return PdfEnginePool.get(sessionVm.windowId, active.tabId)
    }

    // endregion

    // region Live Window & Session Publishing

    private fun publishLiveWindowState(persistSession: Boolean) {
        val liveTabs = sessionVm.tabs.mapNotNull { tab ->
            val key = tab.identity.canonicalKey
            if (key.isBlank()) null
            else LiveTabRecord(
                tabId = tab.tabId,
                canonicalKey = key,
                inode = tab.identity.inode,
                fallbackStateKey = tab.stateKey ?: tab.fallbackStateKey,
                healthy = tab.isHealthy
            )
        }
        if (liveTabs.isNotEmpty()) {
            registeredLiveWindow = true
            DocumentTaskRouter.registerPdfLiveWindow(
                context = this,
                record = LiveWindowRecord(
                    taskId = taskId,
                    windowId = sessionVm.windowId,
                    family = DocumentViewerFamily.PDF,
                    isPrimary = !isDetachedWindow,
                    activeTabId = sessionVm.activeTabId,
                    tabs = liveTabs,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
        if (persistSession && !isDetachedWindow) {
            val savedEntries = sessionVm.tabs.mapNotNull { tab ->
                if (tab.uri == Uri.EMPTY) null
                else SavedPdfTabEntry(
                    uriString = tab.uri.toString(),
                    displayPath = tab.displayPath,
                    displayName = tab.displayName,
                    fileSize = tab.fileSize,
                    fallbackStateKey = tab.stateKey ?: tab.fallbackStateKey,
                    canonicalKey = tab.identity.canonicalKey
                )
            }
            val activeIdx = sessionVm.activeIndex().coerceAtLeast(0)
            val activeKey = sessionVm.activeTab()?.identity?.canonicalKey
            PdfTabSessionStore.saveSessionAsync(this, savedEntries, activeIdx, activeKey)
        }
    }

    // endregion

    // region Setup & UI Chrome

    private fun isNightModeActive(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun applyAmoledViewerBackground() {
        if (runtimeConfig.isBlackNightMode && isNightModeActive()) {
            binding.rootContainer.setBackgroundColor(Color.BLACK)
        } else {
            val bg = resolveAttrColor(
                com.google.android.material.R.attr.colorSurfaceContainer,
                if (isNightModeActive()) 0xFF1E222A.toInt() else 0xFFEEF3FC.toInt()
            )
            binding.rootContainer.setBackgroundColor(bg)
        }
    }

    private fun updateSystemBarAppearance() {
        val controller = WindowInsetsControllerCompat(window, binding.root)
        val light = !isNightModeActive()
        controller.isAppearanceLightStatusBars = light
        controller.isAppearanceLightNavigationBars = light
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    /**
     * Live-syncs responsive chrome dimensions across configuration/window-size changes
     * (since AndroidManifest declares configChanges="screenSize|screenLayout|smallestScreenSize").
     */
    private fun applyResponsiveChromeMetrics() {
        val barHeight = resources.getDimensionPixelSize(R.dimen.pdf_top_bar_height)
        val cornerRadius = resources.getDimension(R.dimen.pdf_top_bar_corner_radius)
        val sideMargin = resources.getDimensionPixelSize(R.dimen.pdf_top_bar_margin_horizontal)
        val tabHeight = resources.getDimensionPixelSize(R.dimen.pdf_tab_bar_height)
        val tabMarginTop = resources.getDimensionPixelSize(R.dimen.pdf_tab_bar_margin_top)
        val isCompact = resources.configuration.screenWidthDp >= 600
        val btnSize = if (isCompact) (40f * resources.displayMetrics.density).roundToInt()
        else (48f * resources.displayMetrics.density).roundToInt()

        binding.titlePillCard.radius = cornerRadius
        binding.searchPillCard.radius = cornerRadius
        binding.titlePillRow.updateLayoutParams { height = barHeight }
        binding.searchPillRow.updateLayoutParams { height = barHeight }
        binding.backButton.updateLayoutParams {
            width = btnSize
            height = btnSize
        }
        binding.titleText.textSize = if (isCompact) 15f else 17f
        binding.subtitleText.textSize = if (isCompact) 11f else 12f
        binding.topPillSlot.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            marginStart = sideMargin
            marginEnd = sideMargin
        }
        binding.pdfTabBarRecyclerView.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            height = tabHeight
            topMargin = tabMarginTop
        }
        val itemMarginEndPx = (6f * resources.displayMetrics.density).roundToInt()
        binding.pdfTabBarRecyclerView.setPaddingRelative(
            sideMargin,
            binding.pdfTabBarRecyclerView.paddingTop,
            (sideMargin - itemMarginEndPx).coerceAtLeast(0),
            binding.pdfTabBarRecyclerView.paddingBottom
        )
        if (::tabAdapter.isInitialized && tabAdapter.itemCount > 0) {
            tabAdapter.notifyItemRangeChanged(0, tabAdapter.itemCount)
        }
        ViewCompat.requestApplyInsets(binding.rootContainer)
    }

    /**
     * Constant combined chrome height derived directly from responsive dimens so toggling
     * fullscreen chrome NEVER causes any document shift or page jump on phone or tablet.
     */
    private fun resolveTopChromeHeightPx(): Int =
        resources.getDimensionPixelSize(R.dimen.pdf_top_bar_height) +
            resources.getDimensionPixelSize(R.dimen.pdf_tab_bar_margin_top) +
            resources.getDimensionPixelSize(R.dimen.pdf_tab_bar_height)

    private fun setupInsets() {
        val density = resources.displayMetrics.density
        val baseBottomPad = (16 * density).roundToInt()
        val baseFabSidePad = (16 * density).roundToInt()

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val baseTopPad = resources.getDimensionPixelSize(R.dimen.pdf_top_bar_margin_top)
            val topChromeHeight = resolveTopChromeHeightPx()
            val stableBars = insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val gestureBars = insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.mandatorySystemGestures() or
                    WindowInsetsCompat.Type.systemGestures()
            )
            val navBars = insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.navigationBars()
            )
            statusBarInsetTop = stableBars.top
            navBarInsetBottom = stableBars.bottom
            binding.pdfReaderView.setSystemBarEdgeGuards(
                topPx = maxOf(stableBars.top, gestureBars.top),
                bottomPx = maxOf(stableBars.bottom, gestureBars.bottom),
                leftNavPx = navBars.left,
                rightNavPx = navBars.right
            )

            binding.topBarWrapper.updatePadding(
                left = stableBars.left,
                top = stableBars.top + baseTopPad,
                right = stableBars.right
            )
            binding.fabSpeedDialContainer.updatePadding(
                right = stableBars.right + baseFabSidePad,
                bottom = stableBars.bottom + baseBottomPad
            )

            val zoomLp = binding.zoomPillCard.layoutParams as android.widget.FrameLayout.LayoutParams
            zoomLp.topMargin = stableBars.top + topChromeHeight + (14 * density).roundToInt()
            binding.zoomPillCard.layoutParams = zoomLp

            val resumeLp = binding.resumePillCard.layoutParams as android.widget.FrameLayout.LayoutParams
            resumeLp.bottomMargin = stableBars.bottom + (20 * density).roundToInt()
            resumeLp.marginStart = stableBars.left + (16 * density).roundToInt()
            binding.resumePillCard.layoutParams = resumeLp

            val selLp = binding.selectionActionCard.layoutParams as android.widget.FrameLayout.LayoutParams
            selLp.bottomMargin = stableBars.bottom + (88 * density).roundToInt()
            binding.selectionActionCard.layoutParams = selLp

            val docTop = stableBars.top + topChromeHeight + (20 * density).roundToInt()
            val docBottom = stableBars.bottom + (28 * density).roundToInt()
            binding.pdfReaderView.setDocumentPadding(docTop, docBottom, stableBars.left, stableBars.right)
            binding.fastScrollerView.setTrackInsets(
                topPx = stableBars.top + topChromeHeight + (24 * density).roundToInt(),
                bottomPx = stableBars.bottom + (92 * density).roundToInt(),
                endPx = stableBars.right
            )
            insets
        }
    }

    private fun setupTopBar() {
        binding.backButton.setOnClickListener { handleWindowBack() }
        binding.shareButton.setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.VIRTUAL_KEY)
            sharePdf()
        }
        binding.moreButton.setOnClickListener { showOverflowActionSheet() }
    }

    private fun setupTabBar() {
        tabAdapter = DocumentTabBarAdapter(
            floatingOverCanvas = true,
            onSelectTab = { tabId -> selectTab(tabId) },
            onCloseTab = { tabId -> closeTab(tabId) },
            onLongClickTab = { tabId -> showTabLongPressSheet(tabId) }
        )
        binding.pdfTabBarRecyclerView.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        (binding.pdfTabBarRecyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        binding.pdfTabBarRecyclerView.adapter = tabAdapter
    }

    private fun showTabLongPressSheet(tabId: String) {
        val tab = sessionVm.findTab(tabId) ?: return
        dismissActiveDialog()
        val eng = PdfEnginePool.get(sessionVm.windowId, tab.tabId)
        val subtitleParts = mutableListOf<String>()
        val pages = eng?.pageCount ?: tab.pageCount
        if (pages > 0) {
            subtitleParts += getString(R.string.pdf_viewer_subtitle_page_format, tab.currentPageIndex + 1, pages)
        }
        if (tab.fileSize > 0L) {
            subtitleParts += Formatter.formatShortFileSize(this, tab.fileSize)
        }
        val showMultiTabActions = sessionVm.tabs.size >= 2
        val showReintegrate = isDetachedWindow &&
            DocumentTaskRouter.hasLivePrimaryWindow(this, DocumentViewerFamily.PDF)

        val builder = Md3ActionSheetDialog.builder(this)
            .title(tab.displayName)
            .subtitle(subtitleParts.joinToString(" · ").takeIf { it.isNotEmpty() })

        if (showMultiTabActions || showReintegrate) {
            builder.group {
                if (showMultiTabActions) {
                    action(
                        titleRes = R.string.doc_tab_open_in_new_window,
                        iconRes = R.drawable.ic_pdf_open_in_new_24dp,
                        onClick = { detachTabToNewWindow(tab.tabId) }
                    )
                }
                if (showReintegrate) {
                    action(
                        titleRes = R.string.doc_tab_reintegrate_primary,
                        iconRes = R.drawable.ic_pdf_arrow_back_24dp,
                        onClick = { reintegrateTabToPrimary(tab.tabId) }
                    )
                }
            }
        }
        builder.group {
            action(
                titleRes = R.string.doc_tab_close_this,
                iconRes = R.drawable.close_icon_control_normal_24dp,
                onClick = { closeTab(tab.tabId) }
            )
            if (showMultiTabActions) {
                action(
                    titleRes = R.string.doc_tab_close_others,
                    iconRes = R.drawable.close_icon_control_normal_24dp,
                    onClick = { closeOtherTabs(tab.tabId) }
                )
            }
        }
        activeDialog = builder.show()
    }

    private fun showOverflowActionSheet() {
        val tab = sessionVm.activeTab() ?: return
        val src = tab.loadedSource
        val eng = activeEngine()
        val hasDoc = eng != null
        dismissActiveDialog()

        val sub = if (eng != null && src != null) {
            val parts = mutableListOf(
                getString(R.string.pdf_viewer_subtitle_page_format, tab.currentPageIndex + 1, eng.pageCount)
            )
            if (src.fileSize > 0L) {
                parts += Formatter.formatShortFileSize(this, src.fileSize)
            }
            parts.joinToString(" · ")
        } else {
            null
        }
        val showReintegrate = isDetachedWindow &&
            DocumentTaskRouter.hasLivePrimaryWindow(this, DocumentViewerFamily.PDF)

        val builder = Md3ActionSheetDialog.builder(this)
            .title(src?.displayName ?: tab.displayName)
            .subtitle(sub)
            .group {
                if (showReintegrate) {
                    action(
                        titleRes = R.string.doc_tab_reintegrate_primary,
                        iconRes = R.drawable.ic_pdf_arrow_back_24dp,
                        onClick = { reintegrateTabToPrimary(tab.tabId) }
                    )
                }
                action(
                    titleRes = R.string.pdf_viewer_action_open_with,
                    iconRes = R.drawable.ic_pdf_open_in_new_24dp,
                    enabled = !tab.isPermissionError,
                    onClick = { openWithExternalApp() }
                )
                action(
                    titleRes = R.string.pdf_viewer_action_save_as,
                    iconRes = R.drawable.save_icon_control_normal_24dp,
                    enabled = src != null,
                    onClick = {
                        sessionVm.pendingSaveAsTabId = tab.tabId
                        val name = src?.displayName ?: tab.displayName
                        saveAsLauncher.launch(if (name.endsWith(".pdf", true)) name else "$name.pdf")
                    }
                )
                action(
                    titleRes = R.string.pdf_viewer_action_print,
                    iconRes = R.drawable.ic_pdf_print_24dp,
                    enabled = hasDoc,
                    onClick = { printPdf() }
                )
            }
            .group {
                action(
                    titleRes = R.string.pdf_viewer_action_properties,
                    iconRes = R.drawable.information_icon_white_24dp,
                    enabled = hasDoc,
                    onClick = { showPropertiesDialog() }
                )
            }
        activeDialog = builder.show()
    }

    private fun setupSearchBar() {
        binding.searchCloseButton.setOnClickListener { exitSearchMode() }
        binding.searchClearButton.setOnClickListener {
            binding.searchEditText.text?.clear()
            clearSearchResults()
        }
        binding.searchPrevButton.setOnClickListener { navigateSearchResult(-1) }
        binding.searchNextButton.setOnClickListener { navigateSearchResult(+1) }
        binding.searchEditText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                navigateSearchResult(+1)
                hideKeyboard()
                true
            } else {
                false
            }
        }
        binding.searchEditText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                binding.searchClearButton.isVisible = query.isNotEmpty()
                scheduleSearch(query)
            }
        })
    }

    private fun setupSpeedDial() {
        binding.mainFabCard.setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.VIRTUAL_KEY)
            setSpeedDialOpen(!isSpeedDialOpen)
        }
        binding.speedDialScrim.setOnClickListener { setSpeedDialOpen(false) }
        binding.sdActionSearch.setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.VIRTUAL_KEY)
            setSpeedDialOpen(false)
            enterSearchMode()
        }
        binding.sdActionThumbnails.setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.VIRTUAL_KEY)
            setSpeedDialOpen(false)
            val tab = sessionVm.activeTab() ?: return@setOnClickListener
            val eng = activeEngine() ?: return@setOnClickListener
            dismissActiveDialog()
            activeDialog = PdfThumbnailsSheet.show(this, eng, lifecycleScope, tab.currentPageIndex) { pageIdx ->
                if (sessionVm.activeTabId == tab.tabId) {
                    binding.pdfReaderView.jumpToPage(pageIdx, notifyUserScroll = true)
                }
            }
        }
        binding.sdActionGoToPage.setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.VIRTUAL_KEY)
            setSpeedDialOpen(false)
            showGoToPageDialog()
        }
        binding.sdActionDisplayMode.setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.VIRTUAL_KEY)
            setSpeedDialOpen(false)
            showDisplayModeDialog()
        }
        binding.sdActionRotate.setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.VIRTUAL_KEY)
            setSpeedDialOpen(false)
            val deg = binding.pdfReaderView.rotateClockwise90()
            captureActiveViewport()
            Toast.makeText(
                this,
                getString(R.string.pdf_viewer_rotated_format, deg),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun speedDialItems(): List<View> {
        val list = mutableListOf<View>()
        if (activeEngine()?.supportsSearch == true) {
            list += binding.sdActionSearch
        }
        list += binding.sdActionThumbnails
        list += binding.sdActionGoToPage
        list += binding.sdActionDisplayMode
        list += binding.sdActionRotate
        return list
    }

    private fun setSpeedDialOpen(open: Boolean) {
        if (isSpeedDialOpen == open) return
        if (open && activeEngine() == null) return
        isSpeedDialOpen = open
        val density = resources.displayMetrics.density
        val items = speedDialItems()
        val interp = FastOutSlowInInterpolator()

        if (open) setChromeVisible(true)

        binding.mainFabIcon.setImageResource(
            if (open) R.drawable.close_icon_control_normal_24dp
            else R.drawable.ic_pdf_tools_24dp
        )
        binding.mainFabIcon.animate()
            .rotation(if (open) 90f else 0f)
            .setDuration(200L)
            .setInterpolator(interp)
            .start()
        val bgColor = resolveAttrColor(
            if (open) androidx.appcompat.R.attr.colorPrimary
            else com.google.android.material.R.attr.colorPrimaryContainer,
            0xFFD3E3FD.toInt()
        )
        val fgColor = resolveAttrColor(
            if (open) com.google.android.material.R.attr.colorOnPrimary
            else com.google.android.material.R.attr.colorOnPrimaryContainer,
            0xFF041E49.toInt()
        )
        binding.mainFabCard.setCardBackgroundColor(bgColor)
        binding.mainFabIcon.setColorFilter(fgColor)

        binding.speedDialScrim.animate().cancel()
        if (open) {
            binding.speedDialScrim.visibility = View.VISIBLE
            binding.speedDialScrim.animate().alpha(1f).setDuration(180L).start()
        } else {
            binding.speedDialScrim.animate()
                .alpha(0f)
                .setDuration(160L)
                .withEndAction { if (!isSpeedDialOpen) binding.speedDialScrim.visibility = View.GONE }
                .start()
        }

        items.forEachIndexed { idx, view ->
            view.animate().cancel()
            if (open) {
                view.visibility = View.VISIBLE
                view.alpha = 0f
                view.scaleX = 0.78f
                view.scaleY = 0.78f
                view.translationY = 18f * density
                view.pivotX = view.width.toFloat().takeIf { it > 0f } ?: (120f * density)
                view.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationY(0f)
                    .setStartDelay(idx * 28L)
                    .setDuration(200L)
                    .setInterpolator(interp)
                    .start()
            } else {
                val reverseDelay = (items.lastIndex - idx) * 18L
                view.animate()
                    .alpha(0f)
                    .scaleX(0.82f)
                    .scaleY(0.82f)
                    .translationY(12f * density)
                    .setStartDelay(reverseDelay)
                    .setDuration(140L)
                    .setInterpolator(interp)
                    .withEndAction { if (!isSpeedDialOpen) view.visibility = View.GONE }
                    .start()
            }
        }
    }

    private fun setupSelectionBar() {
        binding.selectionCopyButton.setOnClickListener {
            val text = currentSelection?.text ?: return@setOnClickListener
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("PDF text", text))
            triggerHaptic(HapticFeedbackConstants.VIRTUAL_KEY)
            Toast.makeText(this, R.string.pdf_viewer_text_copied, Toast.LENGTH_SHORT).show()
            binding.pdfReaderView.clearTextSelection()
        }
        binding.selectionShareButton.setOnClickListener {
            val text = currentSelection?.text ?: return@setOnClickListener
            val sendIntent = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text)
            startActivitySafe(Intent.createChooser(sendIntent, getString(R.string.share)))
            binding.pdfReaderView.clearTextSelection()
        }
        binding.selectionSelectAllButton.setOnClickListener {
            binding.pdfReaderView.selectAllOnCurrentPage()
        }
        binding.selectionCloseButton.setOnClickListener {
            binding.pdfReaderView.clearTextSelection()
        }
    }

    private fun setupFastScroller() {
        binding.fastScrollerView.onScrubFraction = { f ->
            binding.pdfReaderView.scrubToFraction(f)
        }
        binding.fastScrollerView.onPageBadgeClick = {
            showGoToPageDialog()
        }
    }

    private fun setupResumePill() {
        binding.resumePillCard.setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.VIRTUAL_KEY)
            dismissResumePill(immediate = false)
            binding.pdfReaderView.jumpToPage(0, notifyUserScroll = true)
        }
    }

    private fun showResumePill(resumedPageOneBased: Int) {
        resumeAnimator?.cancel()
        binding.resumePillCard.animate().cancel()
        val gen = ++resumePillGen
        binding.resumePillText.text = getString(
            R.string.pdf_viewer_resume_page_format,
            resumedPageOneBased
        )
        binding.resumeCountdownBar.max = 1000
        binding.resumeCountdownBar.progress = 1000
        binding.resumePillCard.visibility = View.VISIBLE
        binding.resumePillCard.alpha = 0f
        binding.resumePillCard.translationY = 20f * resources.displayMetrics.density
        binding.resumePillCard.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(220L)
            .setInterpolator(FastOutSlowInInterpolator())
            .start()

        resumeAnimator = ObjectAnimator.ofInt(binding.resumeCountdownBar, "progress", 1000, 0).apply {
            duration = 5000L
            interpolator = LinearInterpolator()
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled && resumePillGen == gen) dismissResumePill(immediate = false)
                }
            })
            start()
        }
    }

    private fun dismissResumePill(immediate: Boolean) {
        resumeAnimator?.cancel()
        resumeAnimator = null
        binding.resumePillCard.animate().cancel()
        val gen = ++resumePillGen
        if (!binding.resumePillCard.isVisible) return
        if (immediate) {
            binding.resumePillCard.visibility = View.GONE
            return
        }
        binding.resumePillCard.animate()
            .alpha(0f)
            .translationY(16f * resources.displayMetrics.density)
            .setDuration(200L)
            .withEndAction {
                if (resumePillGen == gen) {
                    binding.resumePillCard.visibility = View.GONE
                }
            }
            .start()
    }

    private fun handleWindowBack() {
        captureActiveViewport()
        sessionVm.activeTab()?.let { persistReadingStateAsync(it) }
        if (isTaskRoot) {
            // Keep open tabs alive in Recents and return cleanly to the immediately preceding screen.
            // If moveTaskToBack returns false (e.g. split-screen/freeform/DeX), stay open safely.
            moveTaskToBack(true)
        } else {
            finish()
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    isSpeedDialOpen -> setSpeedDialOpen(false)
                    currentSelection != null -> binding.pdfReaderView.clearTextSelection()
                    isSearchMode -> exitSearchMode()
                    else -> handleWindowBack()
                }
            }
        })
    }

    private fun updateSubtitle(pageCount: Int, fileSize: Long, pageIdx: Int) {
        val parts = mutableListOf<String>()
        parts += getString(R.string.pdf_viewer_subtitle_page_format, pageIdx + 1, pageCount)
        if (fileSize > 0L) {
            parts += Formatter.formatShortFileSize(this, fileSize)
        }
        binding.subtitleText.text = parts.joinToString(" · ")
        binding.subtitleText.isVisible = true
    }

    private fun updateTaskLabelForActiveTab() {
        val tab = sessionVm.activeTab() ?: return
        try {
            val label = DocumentTabLogic.formatWindowRecentsLabel(
                activeFileName = tab.displayName,
                isActiveModified = false,
                tabCount = sessionVm.tabs.size
            )
            val surfaceColor = resolveAttrColor(
                com.google.android.material.R.attr.colorSurface,
                Color.BLACK
            )
            val opaqueColor = surfaceColor or (0xFF shl 24)
            @Suppress("DEPRECATION")
            val td = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    ActivityManager.TaskDescription.Builder()
                        .setLabel(label)
                        .setIcon(R.drawable.pdf_launcher_icon)
                        .setPrimaryColor(opaqueColor)
                        .build()
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ->
                    ActivityManager.TaskDescription(label, R.drawable.pdf_launcher_icon, opaqueColor)
                else ->
                    ActivityManager.TaskDescription(label, null, opaqueColor)
            }
            setTaskDescription(td)
        } catch (_: Throwable) {
        }
    }

    private fun dismissActiveDialog() {
        try {
            activeDialog?.dismiss()
        } catch (_: Throwable) {
        }
        activeDialog = null
    }

    // endregion

    // region PdfReaderView.Listener

    override fun onPageChanged(
        pageIndex: Int,
        pageCount: Int,
        scrollFraction: Float,
        fromUserScroll: Boolean
    ) {
        val tab = sessionVm.activeTab() ?: return
        tab.currentPageIndex = pageIndex
        tab.pageCount = pageCount
        updateSubtitle(pageCount, tab.loadedSource?.fileSize ?: tab.fileSize, pageIndex)
        binding.fastScrollerView.updatePosition(
            scrollFraction = scrollFraction,
            pageOneBased = pageIndex + 1,
            pageCount = pageCount,
            show = fromUserScroll
        )
        if (fromUserScroll) {
            if (binding.resumePillCard.isVisible) {
                dismissResumePill(immediate = false)
            }
            scheduleSaveReadingState()
        }
    }

    override fun onZoomChanged(zoom: Float, fromUserGesture: Boolean) {
        if (!fromUserGesture || !::binding.isInitialized) return
        val pct = (zoom * 100f).roundToInt().coerceIn(50, 2500)
        binding.zoomPillText.text = "$pct%"
        zoomPillJob?.cancel()
        val gen = ++zoomPillGen
        if (!binding.zoomPillCard.isVisible || isZoomPillHiding) {
            isZoomPillHiding = false
            binding.zoomPillCard.animate().cancel()
            val hiddenShift = if (isChromeVisible) 0f else -resolveTopChromeHeightPx().toFloat()
            binding.zoomPillCard.translationY = hiddenShift
            if (!binding.zoomPillCard.isVisible) {
                binding.zoomPillCard.alpha = 0f
                binding.zoomPillCard.visibility = View.VISIBLE
            }
            binding.zoomPillCard.animate()
                .alpha(1f)
                .setDuration(110L)
                .start()
        }
        zoomPillJob = lifecycleScope.launch {
            delay(1000L)
            if (zoomPillGen != gen) return@launch
            isZoomPillHiding = true
            binding.zoomPillCard.animate()
                .alpha(0f)
                .setDuration(220L)
                .withEndAction {
                    if (zoomPillGen == gen) {
                        isZoomPillHiding = false
                        binding.zoomPillCard.visibility = View.GONE
                    }
                }
                .start()
        }
    }

    override fun onSingleTap() {
        if (isSpeedDialOpen) {
            setSpeedDialOpen(false)
            return
        }
        if (isSearchMode) return
        setChromeVisible(!isChromeVisible)
    }

    override fun onScrollDirectionChanged(scrollingDown: Boolean) {
        if (isSearchMode || isSpeedDialOpen || activeEngine() == null) return
        if (scrollingDown && isChromeVisible) {
            setChromeVisible(false)
        } else if (!scrollingDown && !isChromeVisible) {
            setChromeVisible(true)
        }
    }

    override fun onExternalLinkClicked(uri: Uri) {
        dismissActiveDialog()
        val urlText = uri.toString()
        activeDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_open_link_title)
            .setMessage(urlText)
            .setNeutralButton(R.string.copy) { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("URL", urlText))
                Toast.makeText(this, R.string.pdf_viewer_link_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.pdf_viewer_open_link_confirm) { _, _ ->
                startActivitySafe(Intent(Intent.ACTION_VIEW, uri))
            }
            .show()
    }

    override fun onTextSelectionChanged(selection: PdfTextSelectionResult?) {
        currentSelection = selection
        binding.selectionActionCard.isVisible = selection != null
        if (selection != null) {
            dismissResumePill(immediate = true)
        }
    }

    // endregion

    private fun setChromeVisible(visible: Boolean) {
        if (isChromeVisible == visible) return
        isChromeVisible = visible
        val interp = FastOutSlowInInterpolator()
        val controller = WindowInsetsControllerCompat(window, binding.root)

        if (visible) {
            binding.pdfReaderView.isSystemBarsHidden = false
            controller.show(WindowInsetsCompat.Type.systemBars())
            binding.topBarWrapper.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(220L)
                .setInterpolator(interp)
                .withStartAction { binding.topBarWrapper.isVisible = true }
                .start()
            if (binding.zoomPillCard.isVisible) {
                binding.zoomPillCard.animate()
                    .translationY(0f)
                    .setDuration(200L)
                    .setInterpolator(interp)
                    .start()
            }
            if (activeEngine() != null) {
                binding.fabSpeedDialContainer.animate()
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(220L)
                    .setInterpolator(interp)
                    .withStartAction { binding.fabSpeedDialContainer.isVisible = true }
                    .start()
            }
        } else {
            if (isSpeedDialOpen) setSpeedDialOpen(false)
            binding.pdfReaderView.isSystemBarsHidden = true
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            val fallbackHeight = resolveTopChromeHeightPx() + statusBarInsetTop +
                (12f * resources.displayMetrics.density).roundToInt()
            val topShift = -(binding.topBarWrapper.height.takeIf { it > 0 } ?: fallbackHeight).toFloat()
            binding.topBarWrapper.animate()
                .translationY(topShift)
                .alpha(0f)
                .setDuration(200L)
                .setInterpolator(interp)
                .withEndAction { if (!isChromeVisible) binding.topBarWrapper.isVisible = false }
                .start()
            if (binding.zoomPillCard.isVisible) {
                binding.zoomPillCard.animate()
                    .translationY(-resolveTopChromeHeightPx().toFloat())
                    .setDuration(200L)
                    .setInterpolator(interp)
                    .start()
            }
            val bottomShift = (104f * resources.displayMetrics.density) + navBarInsetBottom
            binding.fabSpeedDialContainer.animate()
                .translationY(bottomShift)
                .alpha(0f)
                .setDuration(200L)
                .setInterpolator(interp)
                .withEndAction { if (!isChromeVisible) binding.fabSpeedDialContainer.isVisible = false }
                .start()
        }
    }

    // region Search

    private fun enterSearchMode() {
        val eng = activeEngine() ?: return
        if (!eng.supportsSearch) {
            Toast.makeText(this, R.string.pdf_viewer_search_unsupported, Toast.LENGTH_SHORT).show()
            return
        }
        isSearchMode = true
        setChromeVisible(true)
        binding.titlePillCard.isVisible = false
        binding.searchPillCard.isVisible = true
        binding.searchEditText.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        @Suppress("DEPRECATION")
        imm.showSoftInput(binding.searchEditText, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun exitSearchMode() {
        isSearchMode = false
        hideKeyboard()
        binding.searchEditText.text?.clear()
        clearSearchResults()
        binding.searchPillCard.isVisible = false
        binding.titlePillCard.isVisible = true
        binding.pdfReaderView.requestFocus()
    }

    private fun clearSearchResults() {
        searchJob?.cancel()
        searchMatchesByPage.clear()
        searchMatches = emptyList()
        activeMatchIndex = -1
        activeMatchRef = null
        binding.searchProgress.isVisible = false
        binding.searchCounterText.isVisible = false
        binding.pdfReaderView.setSearchResultsMap(emptyMap(), null, scrollToActive = false)
    }

    private fun scheduleSearch(query: String) {
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            clearSearchResults()
            return
        }
        val tab = sessionVm.activeTab() ?: return
        val tabId = tab.tabId
        val eng = activeEngine() ?: return
        val startPage = tab.currentPageIndex.coerceIn(0, eng.pageCount - 1)
        searchJob = lifecycleScope.launch {
            delay(240L)
            if (sessionVm.activeTabId != tabId) return@launch
            binding.searchProgress.isVisible = true
            binding.searchCounterText.isVisible = false
            searchMatchesByPage.clear()
            searchMatches = emptyList()
            activeMatchIndex = -1
            activeMatchRef = null
            var jumped = false
            var dirtySinceSync = false
            var lastSyncMs = 0L

            fun syncSearchUi(scrollToActive: Boolean) {
                if (sessionVm.activeTabId != tabId) return
                val flat = ArrayList<PdfSearchMatch>()
                for (list in searchMatchesByPage.values) {
                    flat.addAll(list)
                }
                searchMatches = flat
                val ref = activeMatchRef
                activeMatchIndex = if (ref != null) {
                    flat.indexOfFirst { it === ref }.coerceAtLeast(if (flat.isEmpty()) -1 else 0)
                } else if (flat.isNotEmpty()) {
                    0
                } else {
                    -1
                }
                if (activeMatchIndex in flat.indices) {
                    activeMatchRef = flat[activeMatchIndex]
                }
                binding.pdfReaderView.setSearchResultsMap(
                    matchesByPage = LinkedHashMap(searchMatchesByPage),
                    active = searchMatches.getOrNull(activeMatchIndex),
                    scrollToActive = scrollToActive
                )
                updateSearchCounter()
                dirtySinceSync = false
                lastSyncMs = SystemClock.elapsedRealtime()
            }

            for (offset in 0..<eng.pageCount) {
                if (!isActive || sessionVm.activeTabId != tabId) return@launch
                val page = (startPage + offset) % eng.pageCount
                val pageMatches = eng.searchPage(page, trimmed)
                if (pageMatches.isNotEmpty()) {
                    searchMatchesByPage[page] = pageMatches
                    dirtySinceSync = true
                    if (!jumped) {
                        activeMatchRef = pageMatches.first()
                        jumped = true
                        syncSearchUi(scrollToActive = true)
                    } else if (SystemClock.elapsedRealtime() - lastSyncMs >= 160L) {
                        syncSearchUi(scrollToActive = false)
                    }
                }
            }
            if (sessionVm.activeTabId != tabId) return@launch
            binding.searchProgress.isVisible = false
            if (dirtySinceSync) {
                syncSearchUi(scrollToActive = false)
            } else if (searchMatches.isEmpty()) {
                activeMatchIndex = -1
                activeMatchRef = null
                binding.pdfReaderView.setSearchResultsMap(emptyMap(), null, scrollToActive = false)
                updateSearchCounter()
            }
        }
    }

    private fun navigateSearchResult(delta: Int) {
        if (searchMatches.isEmpty()) return
        activeMatchIndex = (activeMatchIndex + delta + searchMatches.size) % searchMatches.size
        activeMatchRef = searchMatches[activeMatchIndex]
        binding.pdfReaderView.setSearchResultsMap(
            matchesByPage = LinkedHashMap(searchMatchesByPage),
            active = activeMatchRef,
            scrollToActive = true
        )
        updateSearchCounter()
    }

    private fun updateSearchCounter() {
        binding.searchCounterText.isVisible = true
        binding.searchCounterText.text = if (searchMatches.isEmpty()) {
            "0/0"
        } else {
            "${activeMatchIndex + 1}/${searchMatches.size}"
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.searchEditText.windowToken, 0)
    }

    // endregion

    // region Dialogs

    private fun showPasswordDialog(tab: PdfTabState, source: LoadedPdfSource, isWrongPassword: Boolean) {
        if (isFinishing || isDestroyed) return
        dismissActiveDialog()
        val targetTabId = tab.tabId
        val dlgBinding = PdfTextInputDialogBinding.inflate(layoutInflater)
        dlgBinding.inputLayout.hint = getString(R.string.pdf_viewer_password_hint)
        dlgBinding.inputLayout.endIconMode =
            com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
        dlgBinding.editText.inputType =
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        if (isWrongPassword) {
            dlgBinding.inputLayout.error = getString(R.string.pdf_viewer_password_wrong)
        }
        val allowDismissToSwitchTabs = sessionVm.tabs.size >= 2
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_password_title)
            .setView(dlgBinding.root)
            .setCancelable(allowDismissToSwitchTabs)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val pw = dlgBinding.editText.text?.toString().orEmpty()
                val current = sessionVm.findTab(targetTabId) ?: return@setPositiveButton
                openDocumentWithPassword(current, source, pw)
            }
        if (allowDismissToSwitchTabs) {
            builder.setNeutralButton(android.R.string.cancel, null)
            builder.setNegativeButton(R.string.doc_tab_close_this) { _, _ ->
                closeTab(targetTabId)
            }
        } else {
            builder.setNegativeButton(android.R.string.cancel) { _, _ ->
                closeTab(targetTabId)
            }
        }
        val dialog = builder.create()
        activeDialog = dialog
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        dlgBinding.editText.requestFocus()
    }

    private fun showGoToPageDialog() {
        val tab = sessionVm.activeTab() ?: return
        val eng = activeEngine() ?: return
        val targetTabId = tab.tabId
        dismissActiveDialog()
        val dlgBinding = PdfTextInputDialogBinding.inflate(layoutInflater)
        dlgBinding.inputLayout.hint = getString(
            R.string.pdf_viewer_go_to_page_hint_format,
            eng.pageCount
        )
        dlgBinding.editText.inputType = InputType.TYPE_CLASS_NUMBER
        dlgBinding.editText.setText((tab.currentPageIndex + 1).toString())
        dlgBinding.editText.selectAll()

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_action_go_to_page)
            .setView(dlgBinding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        activeDialog = dialog
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val input = dlgBinding.editText.text?.toString()?.trim()?.toIntOrNull()
                if (input == null || input !in 1..eng.pageCount) {
                    dlgBinding.inputLayout.error = getString(
                        R.string.pdf_viewer_go_to_page_invalid_format,
                        eng.pageCount
                    )
                } else {
                    dialog.dismiss()
                    if (sessionVm.activeTabId == targetTabId) {
                        binding.pdfReaderView.jumpToPage(input - 1, notifyUserScroll = true)
                    }
                }
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        dlgBinding.editText.requestFocus()
    }

    private fun showDisplayModeDialog() {
        val tab = sessionVm.activeTab() ?: return
        val targetTabId = tab.tabId
        dismissActiveDialog()
        val dlgBinding = PdfDisplayModeDialogBinding.inflate(layoutInflater)
        when (tab.displayMode) {
            PdfDisplayMode.VERTICAL_CONTINUOUS -> dlgBinding.modeVerticalRadio.isChecked = true
            PdfDisplayMode.HORIZONTAL_PAGER -> dlgBinding.modeHorizontalRadio.isChecked = true
            PdfDisplayMode.DOUBLE_PAGE -> dlgBinding.modeDoubleRadio.isChecked = true
        }
        dlgBinding.coverPageCheckBox.isChecked = tab.coverPage
        dlgBinding.coverPageCheckBox.isEnabled = tab.displayMode == PdfDisplayMode.DOUBLE_PAGE
        dlgBinding.displayModeGroup.setOnCheckedChangeListener { _, checkedId ->
            dlgBinding.coverPageCheckBox.isEnabled = checkedId == R.id.modeDoubleRadio
        }

        activeDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_action_display_mode)
            .setView(dlgBinding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val target = sessionVm.findTab(targetTabId) ?: return@setPositiveButton
                val newMode = when (dlgBinding.displayModeGroup.checkedRadioButtonId) {
                    R.id.modeHorizontalRadio -> PdfDisplayMode.HORIZONTAL_PAGER
                    R.id.modeDoubleRadio -> PdfDisplayMode.DOUBLE_PAGE
                    else -> PdfDisplayMode.VERTICAL_CONTINUOUS
                }
                val newCover = dlgBinding.coverPageCheckBox.isChecked
                target.displayMode = newMode
                target.coverPage = newCover
                if (sessionVm.activeTabId == targetTabId) {
                    binding.pdfReaderView.setDisplayMode(newMode, newCover)
                    captureActiveViewport()
                }
                persistReadingStateAsync(target)
            }
            .show()
    }

    private fun showPropertiesDialog() {
        val tab = sessionVm.activeTab() ?: return
        val eng = activeEngine() ?: return
        val src = tab.loadedSource ?: return
        dismissActiveDialog()
        val pageSize = eng.getPageSizeSnapshot(tab.currentPageIndex)
        val wMm = pageSize.widthPt * 25.4 / 72.0
        val hMm = pageSize.heightPt * 25.4 / 72.0
        val wIn = pageSize.widthPt / 72.0
        val hIn = pageSize.heightPt / 72.0
        val paperName = detectPaperName(wMm, hMm)
        val dimText = buildString {
            append(String.format(Locale.getDefault(), "%.0f × %.0f mm (%.1f × %.1f in)", wMm, hMm, wIn, hIn))
            if (paperName != null) append(" · $paperName")
        }

        val lines = mutableListOf<String>()
        lines += "${getString(R.string.pdf_viewer_prop_name)}: ${src.displayName}"
        if (src.fileSize >= 0L) {
            lines += "${getString(R.string.pdf_viewer_prop_size)}: ${Formatter.formatFileSize(this, src.fileSize)}"
        }
        lines += "${getString(R.string.pdf_viewer_prop_pages)}: ${eng.pageCount}"
        lines += "${getString(R.string.pdf_viewer_prop_page_size)}: $dimText"
        eng.metadata.isLinearized?.let { lin ->
            lines += "${getString(R.string.pdf_viewer_prop_fast_web)}: " +
                getString(if (lin) R.string.pdf_viewer_yes else R.string.pdf_viewer_no)
        }
        eng.metadata.formTypeLabel?.let { form ->
            lines += "${getString(R.string.pdf_viewer_prop_form)}: $form"
        }
        val location = src.displayPath ?: src.originalUri.toString()
        lines += "${getString(R.string.pdf_viewer_prop_location)}: $location"

        activeDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_action_properties)
            .setMessage(lines.joinToString("\n\n"))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun detectPaperName(wMm: Double, hMm: Double): String? {
        val minS = minOf(wMm, hMm)
        val maxS = maxOf(wMm, hMm)
        fun approx(a: Double, b: Double) = abs(a - b) <= 3.0
        return when {
            approx(minS, 210.0) && approx(maxS, 297.0) -> "A4"
            approx(minS, 297.0) && approx(maxS, 420.0) -> "A3"
            approx(minS, 148.0) && approx(maxS, 210.0) -> "A5"
            approx(minS, 215.9) && approx(maxS, 279.4) -> "Letter"
            approx(minS, 215.9) && approx(maxS, 355.6) -> "Legal"
            else -> null
        }
    }

    // endregion

    // region External actions (Share, Open with, Save as, Print — strictly reading from PdfTabState)

    private fun resolveShareableUri(tab: PdfTabState): Uri? {
        val raw = tab.uri.takeIf { it != Uri.EMPTY } ?: return null
        val authority = "$packageName.file_provider"
        val localPath = tab.loadedSource?.displayPath?.takeIf { PdfLauncherLogic.isLocalPosixPath(it) }
            ?: tab.displayPath?.takeIf { PdfLauncherLogic.isLocalPosixPath(it) }
            ?: PdfLauncherLogic.extractLocalFilePath(raw.toString(), authority)
        val shouldWrapForExternalGrant = raw.scheme == "file" ||
            (raw.scheme == "content" && raw.authority == "media")
        if (shouldWrapForExternalGrant && localPath != null) {
            return Uri.parse(PdfLauncherLogic.buildFileProviderUriString(localPath, authority))
        }
        return raw
    }

    private fun sharePdf() {
        val tab = sessionVm.activeTab() ?: return
        if (tab.isPermissionError) {
            Toast.makeText(this, R.string.pdf_viewer_error_permission_expired, Toast.LENGTH_LONG).show()
            return
        }
        val uri = resolveShareableUri(tab) ?: return
        val name = tab.loadedSource?.displayName ?: tab.displayName
        val sendIntent = Intent(Intent.ACTION_SEND)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TITLE, name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        sendIntent.clipData = ClipData(name, arrayOf("application/pdf"), ClipData.Item(uri))
        startActivitySafe(Intent.createChooser(sendIntent, getString(R.string.share)))
    }

    private fun openWithExternalApp() {
        val tab = sessionVm.activeTab() ?: return
        if (tab.isPermissionError) {
            Toast.makeText(this, R.string.pdf_viewer_error_permission_expired, Toast.LENGTH_LONG).show()
            return
        }
        val uri = resolveShareableUri(tab) ?: return
        val canGrantWrite = runCatching {
            checkUriPermission(
                uri,
                Process.myPid(),
                Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        val grantFlags = if (canGrantWrite) {
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        } else {
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        val viewIntent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/pdf")
            .addFlags(grantFlags)
        val chooser = Intent.createChooser(
            viewIntent,
            getString(R.string.pdf_viewer_action_open_with)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            chooser.putExtra(
                Intent.EXTRA_EXCLUDE_COMPONENTS,
                arrayOf(ComponentName(this, PdfViewerActivity::class.java))
            )
        }
        startActivitySafe(chooser)
    }

    private fun copyPdfToUri(tab: PdfTabState, destUri: Uri) {
        val src = tab.loadedSource
        val fallbackCached = src?.cachedFile ?: tab.cachedFilePathHint?.let(::File)
        val fallbackPath = src?.displayPath ?: tab.displayPath
        val fallbackUri = src?.originalUri ?: tab.uri.takeIf { it != Uri.EMPTY } ?: return
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val localFile = fallbackPath
                        ?.takeIf { PdfLauncherLogic.isLocalPosixPath(it) }
                        ?.let(::File)
                        ?.takeIf { it.isFile && it.canRead() }
                    val input = when {
                        fallbackCached != null && fallbackCached.isFile -> FileInputStream(fallbackCached)
                        localFile != null -> FileInputStream(localFile)
                        else -> contentResolver.openInputStream(fallbackUri)
                    } ?: throw IllegalStateException("Cannot read PDF")
                    input.use { i ->
                        val output = contentResolver.openOutputStream(destUri)
                            ?: throw IllegalStateException("Cannot write destination file")
                        output.use { o -> i.copyTo(o, 64 * 1024) }
                    }
                }
                if (!isDestroyed && !isFinishing) {
                    Toast.makeText(this@PdfViewerActivity, R.string.pdf_viewer_saved, Toast.LENGTH_SHORT).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isDestroyed && !isFinishing) {
                    Toast.makeText(
                        this@PdfViewerActivity,
                        e.localizedMessage ?: getString(R.string.pdf_viewer_save_failed),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun printPdf() {
        val tab = sessionVm.activeTab() ?: return
        val src = tab.loadedSource ?: return
        val eng = activeEngine() ?: return
        val printManager = getSystemService(Context.PRINT_SERVICE) as PrintManager
        val adapter = PdfFilePrintDocumentAdapter(
            context = this,
            documentName = src.displayName,
            pageCount = eng.pageCount,
            cachedFile = src.cachedFile,
            localFilePath = src.displayPath?.takeIf { PdfLauncherLogic.isLocalPosixPath(it) },
            sourceUri = src.originalUri
        )
        printManager.print(src.displayName, adapter, null)
    }

    // endregion

    // region Persistence & utilities

    private fun scheduleSaveReadingState() {
        val tab = sessionVm.activeTab() ?: return
        saveStateJob?.cancel()
        saveStateJob = lifecycleScope.launch {
            delay(400L)
            persistReadingStateAsync(tab)
        }
    }

    private fun persistReadingStateAsync(tab: PdfTabState) {
        val key = tab.stateKey ?: return
        if (!tab.hasCompletedInitialOpen) return
        val src = tab.loadedSource
        val appCtx = applicationContext
        val state = PdfReadingState(
            lastPageIndex = tab.currentPageIndex,
            displayMode = tab.displayMode,
            coverPage = tab.coverPage,
            displayName = src?.displayName?.takeIf { it.isNotBlank() } ?: tab.displayName,
            displayPath = src?.displayPath ?: tab.displayPath,
            uriString = (src?.originalUri ?: tab.uri).toString(),
            fileSize = src?.fileSize ?: tab.fileSize
        )
        val toSupersede = tab.supersedeStateKey
        tab.supersedeStateKey = null
        PdfReadingStateStore.saveAsync(appCtx, key, state, supersedeKey = toSupersede)
    }

    private fun triggerHaptic(constant: Int) {
        if (runtimeConfig.isHapticFeedbackEnabled) {
            binding.root.performHapticFeedback(constant)
        }
    }

    private fun startActivitySafe(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: SecurityException) {
            AppLogStore.logActivity(this, "PDF", "Expired or denied URI permission for external action")
            Toast.makeText(
                this,
                R.string.pdf_viewer_error_permission_expired,
                Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) {
            Toast.makeText(
                this,
                e.localizedMessage ?: getString(R.string.pdf_viewer_no_app_found),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun resolveAttrColor(attr: Int, fallback: Int): Int {
        val ta = obtainStyledAttributes(intArrayOf(attr))
        return try {
            ta.getColor(0, fallback)
        } finally {
            ta.recycle()
        }
    }

    private fun safeStringExtra(intent: Intent, key: String): String? =
        try { intent.getStringExtra(key) } catch (_: Throwable) { null }

    private fun safeLongExtra(intent: Intent, key: String, default: Long): Long =
        try { intent.getLongExtra(key, default) } catch (_: Throwable) { default }

    private fun safeBoolExtra(intent: Intent, key: String, default: Boolean): Boolean =
        try { intent.getBooleanExtra(key, default) } catch (_: Throwable) { default }

    // endregion

    companion object {
        private const val STATE_WINDOW_ID = "pdf_state_window_id"
        private const val STATE_ACTIVE_TAB_ID = "pdf_state_active_tab_id"
        private const val STATE_PENDING_SAVE_AS_TAB_ID = "pdf_state_pending_save_as_tab_id"
        private const val STATE_TABS_JSON = "pdf_state_tabs_json"
    }
}
