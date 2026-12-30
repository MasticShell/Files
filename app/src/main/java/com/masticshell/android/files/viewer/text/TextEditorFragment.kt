/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.TextEditorFragmentBinding
import com.masticshell.android.files.file.fileProviderUri
import com.masticshell.android.files.filelist.FileListActivity
import com.masticshell.android.files.provider.linux.isLinuxPath
import com.masticshell.android.files.ui.Md3ActionSheetDialog
import com.masticshell.android.files.ui.ThemedFastScroller
import com.masticshell.android.files.util.ActionState
import com.masticshell.android.files.util.DataState
import com.masticshell.android.files.util.ParcelableArgs
import com.masticshell.android.files.util.args
import com.masticshell.android.files.util.extraPath
import com.masticshell.android.files.util.fadeInUnsafe
import com.masticshell.android.files.util.fadeOutUnsafe
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.isReady
import com.masticshell.android.files.util.showToast
import com.masticshell.android.files.util.startActivitySafe
import com.masticshell.android.files.viewer.DocumentIdentity
import com.masticshell.android.files.viewer.DocumentTabBarAdapter
import com.masticshell.android.files.viewer.DocumentTabLogic
import com.masticshell.android.files.viewer.DocumentTabUiItem
import com.masticshell.android.files.viewer.DocumentTaskKeyLogic
import com.masticshell.android.files.viewer.DocumentTaskRouter
import com.masticshell.android.files.viewer.DocumentViewerFamily
import com.masticshell.android.files.viewer.LiveTabRecord
import com.masticshell.android.files.viewer.LiveWindowRecord
import com.masticshell.android.files.viewer.MultiTabRouteDecision
import com.masticshell.android.files.viewer.TabCloseDescriptor
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.UUID

class TextEditorFragment : Fragment(), ConfirmReloadDialogFragment.Listener,
    ConfirmCloseDialogFragment.Listener {
    private val args by args<Args>()

    private lateinit var binding: TextEditorFragmentBinding
    private lateinit var tabAdapter: DocumentTabBarAdapter
    private var menuBinding: MenuBinding? = null

    private val sessionVm: TextEditorSessionViewModel by lazy {
        ViewModelProvider(requireActivity())[TextEditorSessionViewModel::class.java]
    }

    private val isDetachedWindow: Boolean
        get() = (activity as? TextEditorActivity)?.isDetachedWindow == true

    private val pendingIncomingIntents = mutableListOf<Intent>()
    private var lastBoundTabId: String? = null
    private var lastRenderedStateHash: Int = 0
    private var editorRenderGen: Int = 0
    private var isSettingText = false
    private var suppressCursorScroll = false
    private var pendingCursorScroll = false

    private val onBackPressedCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            handleNavigateBack()
        }
    }

    private val openExistingWithFilesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val data = result.data ?: return@registerForActivityResult
        val pickedPath = data.extraPath
        if (pickedPath != null) {
            openPickedFileInCurrentOrExistingWindow(pickedPath, data.type)
        } else {
            data.data?.let { uri ->
                val resolved = Intent().setData(uri).extraPath
                if (resolved != null) {
                    openPickedFileInCurrentOrExistingWindow(resolved, data.type)
                }
            }
        }
    }

    private val fallbackOpenExistingLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        try {
            requireContext().contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) {
            try {
                requireContext().contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
        }
        val resolved = Intent().setData(uri).extraPath ?: return@registerForActivityResult
        openPickedFileInCurrentOrExistingWindow(resolved, requireContext().contentResolver.getType(uri))
    }

    private val saveAsWithFilesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val tabId = sessionVm.pendingSaveAsTabId
        val closeAfter = sessionVm.pendingSaveAsCloseAfterSave
        sessionVm.pendingSaveAsTabId = null
        sessionVm.pendingSaveAsCloseAfterSave = false
        val tab = sessionVm.findTab(tabId)
        if (result.resultCode != Activity.RESULT_OK) {
            tab?.pendingCloseAfterSave = false
            return@registerForActivityResult
        }
        val data = result.data
        val targetPath = data?.extraPath ?: data?.data?.let { Intent().setData(it).extraPath }
        if (targetPath == null || tab == null || tab.textState !is DataState.Success) {
            tab?.pendingCloseAfterSave = false
            showToast(R.string.text_editor_launcher_create_failed)
            return@registerForActivityResult
        }
        tab.pendingCloseAfterSave = closeAfter
        confirmAndWriteTabToPath(tab, targetPath)
    }

    private val fallbackSaveAsLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        val tabId = sessionVm.pendingSaveAsTabId
        val closeAfter = sessionVm.pendingSaveAsCloseAfterSave
        sessionVm.pendingSaveAsTabId = null
        sessionVm.pendingSaveAsCloseAfterSave = false
        val tab = sessionVm.findTab(tabId)
        if (uri == null) {
            tab?.pendingCloseAfterSave = false
            return@registerForActivityResult
        }
        try {
            requireContext().contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
        val targetPath = Intent().setData(uri).extraPath
        if (targetPath == null || tab == null || tab.textState !is DataState.Success) {
            tab?.pendingCloseAfterSave = false
            showToast(R.string.text_editor_launcher_create_failed)
            return@registerForActivityResult
        }
        tab.pendingCloseAfterSave = closeAfter
        confirmAndWriteTabToPath(tab, targetPath)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setHasOptionsMenu(true)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        TextEditorFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val act = requireActivity() as AppCompatActivity
        act.setSupportActionBar(binding.toolbar)
        act.supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { handleNavigateBack() }

        setupTabBar()
        binding.formatBadgeCard.setOnClickListener { showEncodingDialog() }
        ThemedFastScroller.create(binding.scrollView)
        binding.textEdit.isSaveEnabled = false

        binding.textEdit.doAfterTextChanged { editable ->
            if (isSettingText) return@doAfterTextChanged
            val tab = sessionVm.activeTab() ?: return@doAfterTextChanged
            if (tab.textState !is DataState.Success) return@doAfterTextChanged
            tab.draftText = editable?.toString().orEmpty()
            val wasDirty = tab.isTextChanged
            tab.isTextChanged = true
            if (!wasDirty) {
                renderTabBar(scrollToActive = false)
                updateTitleAndRecents()
                updateBackPressedCallbackEnabled()
            }
            if (binding.textEdit.hasFocus() && !suppressCursorScroll) {
                scheduleCursorScrollIntoView()
            }
        }
        binding.textEdit.onSelectionChangedListener = { start, end ->
            if (!isSettingText && !suppressCursorScroll) {
                val tab = sessionVm.activeTab()
                if (tab != null && tab.textState is DataState.Success) {
                    tab.selectionStart = start.coerceAtLeast(0)
                    tab.selectionEnd = end.coerceAtLeast(0)
                    if (binding.textEdit.hasFocus()) {
                        scheduleCursorScrollIntoView()
                    }
                }
            }
        }

        act.onBackPressedDispatcher.addCallback(viewLifecycleOwner, onBackPressedCallback)

        if (!sessionVm.initialized) {
            sessionVm.isDetached = isDetachedWindow
            sessionVm.windowId = DocumentTaskRouter.extractWindowId(
                intent = args.intent,
                family = DocumentViewerFamily.TEXT,
                isDetached = isDetachedWindow
            )
        }

        when {
            sessionVm.initialized -> {
                // Survived configuration change: rebind active tab cleanly.
                renderTabBar(scrollToActive = true)
                bindActiveTabToEditor(forceRebind = true)
                publishLiveWindowState(persistSession = false)
            }
            savedInstanceState != null && restoreFromSavedState(savedInstanceState) -> {
                // Survived LMKD kill: restore strictly from saved tab descriptors; never re-ingest args.intent.
                sessionVm.initialized = true
                renderTabBar(scrollToActive = true)
                bindActiveTabToEditor(forceRebind = true)
                publishLiveWindowState(persistSession = false)
            }
            else -> {
                sessionVm.initialized = true
                ingestIncomingIntent(args.intent, isInitialCreate = true)
            }
        }
        // Register in bridge AFTER restoreFromSavedState has restored sessionVm.windowId!
        TextTabWindowBridge.register(sessionVm.windowId, this)

        if (pendingIncomingIntents.isNotEmpty()) {
            val queued = pendingIncomingIntents.toList()
            pendingIncomingIntents.clear()
            for (q in queued) {
                ingestIncomingIntent(q, isInitialCreate = false)
            }
        }

        updateBackPressedCallbackEnabled()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    sessionVm.stateVersion.collect {
                        onSessionStateChanged()
                    }
                }
                launch {
                    sessionVm.writeCompletions.collect { completion ->
                        onTabWriteCompleted(completion)
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!sessionVm.initialized) return
        snapshotActiveTabEditorState()
        outState.putString(STATE_WINDOW_ID, sessionVm.windowId)
        outState.putString(STATE_ACTIVE_TAB_ID, sessionVm.activeTabId)
        outState.putString(STATE_PENDING_SAVE_AS_TAB_ID, sessionVm.pendingSaveAsTabId)
        outState.putBoolean(STATE_PENDING_SAVE_AS_CLOSE, sessionVm.pendingSaveAsCloseAfterSave)
        val arr = JSONArray()
        for (tab in sessionVm.tabs) {
            arr.put(JSONObject().apply {
                put("tabId", tab.tabId)
                tab.file?.toUri()?.toString()?.let { put("fileUri", it) }
                tab.draftId?.let { put("draftId", it) }
                put("name", tab.displayName)
                tab.mimeType?.let { put("mime", it) }
                put("encoding", tab.encoding.name())
            })
        }
        outState.putString(STATE_TABS_JSON, arr.toString())
    }

    private fun restoreFromSavedState(savedInstanceState: Bundle): Boolean {
        val raw = savedInstanceState.getString(STATE_TABS_JSON) ?: return false
        val arr = try { JSONArray(raw) } catch (_: Exception) { return false }
        if (arr.length() == 0) return false
        val act = activity ?: return false
        savedInstanceState.getString(STATE_WINDOW_ID)?.takeIf { it.isNotBlank() }?.let {
            sessionVm.windowId = it
        }
        sessionVm.pendingSaveAsTabId = savedInstanceState.getString(STATE_PENDING_SAVE_AS_TAB_ID)
        sessionVm.pendingSaveAsCloseAfterSave = savedInstanceState.getBoolean(STATE_PENDING_SAVE_AS_CLOSE, false)
        sessionVm.tabs.clear()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val tabId = o.optString("tabId", "").ifBlank { UUID.randomUUID().toString() }
            val fileUriStr = o.optString("fileUri", "").takeIf { it.isNotEmpty() }
            val path = fileUriStr?.let { runCatching { Paths.get(URI.create(it)) }.getOrNull() }
            val draftId = o.optString("draftId", "").takeIf { it.isNotEmpty() }
                ?: if (path == null) UUID.randomUUID().toString() else null
            val name = o.optString("name", "").ifBlank {
                path?.fileName?.toString() ?: getString(R.string.text_editor_untitled)
            }
            val mime = o.optString("mime", "").takeIf { it.isNotEmpty() }
            val charset = runCatching {
                Charset.forName(o.optString("encoding", "UTF-8"))
            }.getOrDefault(StandardCharsets.UTF_8)
            val identity = computeTabIdentity(act, path, draftId)
            val tab = TextTabState(
                tabId = tabId,
                file = path,
                draftId = draftId,
                displayName = name,
                mimeType = mime,
                identity = identity
            ).apply {
                encoding = charset
            }
            sessionVm.tabs += tab
        }
        if (sessionVm.tabs.isEmpty()) return false
        val savedActive = savedInstanceState.getString(STATE_ACTIVE_TAB_ID)
        sessionVm.activeTabId = sessionVm.findTab(savedActive)?.tabId ?: sessionVm.tabs.first().tabId
        return true
    }

    override fun onPause() {
        super.onPause()
        snapshotActiveTabEditorState()
    }

    override fun onDestroyView() {
        isSettingText = false
        suppressCursorScroll = false
        pendingCursorScroll = false
        lastBoundTabId = null
        lastRenderedStateHash = 0
        if (sessionVm.initialized) {
            TextTabWindowBridge.unregister(sessionVm.windowId, this)
        }
        super.onDestroyView()
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)
        menuBinding = MenuBinding.inflate(menu, inflater)
    }

    override fun onPrepareOptionsMenu(menu: Menu) {
        super.onPrepareOptionsMenu(menu)
        updateSaveMenuItem()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_save -> {
                saveActiveTab()
                true
            }
            R.id.action_more_options -> {
                showMoreOptionsDialog()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    fun handleDesktopKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return false
        if (!isAdded || view == null || !this::binding.isInitialized) return false
        val hasCtrlShift = event.hasModifiers(KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
        val hasCtrlOnly = event.hasModifiers(KeyEvent.META_CTRL_ON)
        // Check Ctrl+Shift+S strictly BEFORE Ctrl+S; never intercept EditText Ctrl+A/C/X/V/Z/Y.
        return when {
            event.keyCode == KeyEvent.KEYCODE_S && hasCtrlShift -> {
                val tab = sessionVm.activeTab() ?: return false
                if (tab.textState is DataState.Success && tab.writeFileState.isReady) {
                    launchSaveAs(tab, closeAfterSave = false)
                }
                true
            }
            event.keyCode == KeyEvent.KEYCODE_S && hasCtrlOnly -> {
                saveActiveTab()
                true
            }
            (event.keyCode == KeyEvent.KEYCODE_N || event.keyCode == KeyEvent.KEYCODE_T) && hasCtrlOnly -> {
                addNewBlankDraftTab(draftId = UUID.randomUUID().toString(), focusKeyboard = true)
                true
            }
            event.keyCode == KeyEvent.KEYCODE_W && hasCtrlOnly -> {
                val tab = sessionVm.activeTab() ?: return false
                requestCloseTab(tab.tabId)
                true
            }
            event.keyCode == KeyEvent.KEYCODE_TAB && (hasCtrlOnly || hasCtrlShift) -> {
                if (sessionVm.tabs.size > 1) {
                    val idx = sessionVm.activeIndex()
                    val delta = if (hasCtrlShift) -1 else 1
                    val nextIdx = (idx + delta + sessionVm.tabs.size) % sessionVm.tabs.size
                    selectTab(sessionVm.tabs[nextIdx].tabId)
                }
                true
            }
            else -> false
        }
    }

    fun enqueueIncomingIntent(intent: Intent) {
        if (isAdded && view != null && this::binding.isInitialized && sessionVm.initialized) {
            ingestIncomingIntent(intent, isInitialCreate = false)
        } else {
            pendingIncomingIntents += intent
        }
    }

    // region Intent ingestion & session restore

    private fun ingestIncomingIntent(incoming: Intent, isInitialCreate: Boolean) {
        val act = activity ?: return

        // 1. Atomic Session Restore
        if (safeBoolExtra(incoming, DocumentTaskRouter.EXTRA_RESTORE_SESSION, false)) {
            restoreSavedSessionAtomically()
            return
        }

        // 2. RAM Transfer (Detach / Reintegrate / Promote)
        val transferId = safeStringExtra(incoming, DocumentTaskRouter.EXTRA_TRANSFER_ID)
        if (!transferId.isNullOrBlank()) {
            val claimed = TextTabTransferStore.claim(transferId)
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
                if (retryUnhealthy && target.textState is DataState.Error) {
                    val freshPath = extractPathFromIntent(incoming)
                    if (freshPath != null) target.file = freshPath
                    sessionVm.ensureTabLoaded(target, forceReload = true)
                }
                if (sessionVm.activeTabId != target.tabId) {
                    selectTab(target.tabId)
                } else if (retryUnhealthy) {
                    bindActiveTabToEditor(forceRebind = true)
                }
                return
            }
        }

        // 4. Blank new draft
        val isNewDoc = safeBoolExtra(incoming, TextEditorContract.EXTRA_NEW_DOCUMENT, false)
        if (isNewDoc) {
            val draftId = safeStringExtra(incoming, DocumentTaskRouter.EXTRA_DRAFT_ID)
                ?: UUID.randomUUID().toString()
            addNewBlankDraftTab(draftId = draftId, focusKeyboard = true)
            return
        }

        // 5. Normal file open
        val path = extractPathFromIntent(incoming)
        if (path == null) {
            if (sessionVm.tabs.isEmpty()) {
                closeWindowWithoutClearingSession()
            }
            return
        }
        val mime = safeStringExtra(incoming, DocumentTaskRouter.EXTRA_MIME_TYPE)
            ?: incoming.type?.takeIf { it.isNotBlank() }
        val identity = computeTabIdentity(act, path, draftId = null)

        // Check local window dedupe first!
        val localMatch = findMatchingLocalTab(identity)
        if (localMatch != null) {
            if (localMatch.textState is DataState.Error) {
                localMatch.file = path
                sessionVm.ensureTabLoaded(localMatch, forceReload = true)
            }
            if (sessionVm.activeTabId != localMatch.tabId) {
                selectTab(localMatch.tabId)
            } else {
                bindActiveTabToEditor(forceRebind = false)
            }
            return
        }

        // External ACTION_VIEW arriving at Primary via onNewIntent: check detached dedupe & toggle
        val hostAct = act as? TextEditorActivity
        if (!isInitialCreate && !isDetachedWindow && hostAct != null &&
            hostAct.isExternalViewLaunch(incoming)
        ) {
            val otherHit = DocumentTaskRouter.findExistingTabInOtherWindows(
                context = act,
                family = DocumentViewerFamily.TEXT,
                identity = identity,
                excludeWindowId = sessionVm.windowId
            )
            if (otherHit != null && !otherHit.isPrimary) {
                val docUri = DocumentTaskRouter.extractDocumentUri(incoming)
                val focusIntent = DocumentTaskRouter.buildDetachedWindowIntent(
                    context = act,
                    family = DocumentViewerFamily.TEXT,
                    windowId = otherHit.windowId
                ).apply {
                    putExtra(DocumentTaskRouter.EXTRA_FOCUS_TAB_ID, otherHit.tabId)
                    if (!otherHit.healthy) {
                        putExtra(DocumentTaskRouter.EXTRA_RETRY_IF_UNHEALTHY, true)
                    }
                    if (docUri != null) {
                        putExtra(DocumentTaskRouter.EXTRA_DOCUMENT_URI, docUri.toString())
                    }
                    extraPath = path
                    DocumentTaskRouter.attachContentUriGrant(act, this, docUri, includeWrite = true)
                }
                startActivitySafe(focusIntent)
                return
            }
            if (DocumentTaskRouter.isTextEditorOpenInNewWindow(act)) {
                hostAct.forwardExternalIntentToDetached(incoming, finishSelf = false)
                return
            }
        }

        if (sessionVm.tabs.size >= DocumentTabLogic.MAX_TABS_PER_WINDOW) {
            showToast(getString(R.string.tab_limit_reached, DocumentTabLogic.MAX_TABS_PER_WINDOW))
            return
        }

        val displayName = path.fileName?.toString()?.takeIf { it.isNotBlank() }
            ?: getString(R.string.text_editor_untitled)
        val newTab = TextTabState(
            file = path,
            draftId = null,
            displayName = displayName,
            mimeType = mime,
            identity = identity
        )
        addAndActivateTab(newTab, focusKeyboard = false, persistSession = true)
        recordRecentFileIfLocal(newTab)
    }

    private fun restoreSavedSessionAtomically() {
        val act = activity ?: return
        if (sessionVm.tabs.isNotEmpty()) return
        viewLifecycleOwner.lifecycleScope.launch {
            val session = withContext(Dispatchers.IO) {
                TextTabSessionStore.loadValidatedSession(act)
            }
            if (!isAdded || view == null || sessionVm.tabs.isNotEmpty()) return@launch
            if (session == null || session.entries.isEmpty()) {
                closeWindowWithoutClearingSession()
                return@launch
            }
            sessionVm.tabs.clear()
            for (entry in session.entries) {
                val path = runCatching { Paths.get(URI.create(entry.pathUriString)) }.getOrNull()
                    ?: entry.displayPath?.let { runCatching { Paths.get(it) }.getOrNull() }
                    ?: continue
                val charset = runCatching { Charset.forName(entry.encodingName) }
                    .getOrDefault(StandardCharsets.UTF_8)
                val identity = computeTabIdentity(act, path, draftId = null)
                sessionVm.tabs += TextTabState(
                    file = path,
                    draftId = null,
                    displayName = entry.displayName,
                    mimeType = entry.mimeType,
                    identity = identity
                ).apply {
                    encoding = charset
                }
            }
            if (sessionVm.tabs.isEmpty()) {
                closeWindowWithoutClearingSession()
                return@launch
            }
            val matchedByKey = session.activeCanonicalKey?.takeIf { it.isNotBlank() }?.let { ak ->
                sessionVm.tabs.indexOfFirst { it.identity.canonicalKey == ak }
            } ?: -1
            val idx = if (matchedByKey >= 0) {
                matchedByKey
            } else {
                session.activeIndex.coerceIn(0, sessionVm.tabs.lastIndex)
            }
            sessionVm.activeTabId = sessionVm.tabs[idx].tabId
            renderTabBar(scrollToActive = true)
            bindActiveTabToEditor(forceRebind = true)
            publishLiveWindowState(persistSession = true)
        }
    }

    private fun ingestTransferredPayloads(payloads: List<TextTabTransferPayload>, activeIdx: Int) {
        val act = activity ?: return
        var targetFocusId: String? = null
        val addedIds = mutableListOf<String>()
        for ((index, payload) in payloads.withIndex()) {
            val identity = computeTabIdentity(act, payload.file, payload.draftId)
            val existing = if (payload.file != null) findMatchingLocalTab(identity) else null
            if (existing != null) {
                if (index == activeIdx) targetFocusId = existing.tabId
                continue
            }
            if (sessionVm.tabs.size >= DocumentTabLogic.MAX_TABS_PER_WINDOW) {
                showToast(getString(R.string.tab_limit_reached, DocumentTabLogic.MAX_TABS_PER_WINDOW))
                continue
            }
            val tab = TextTabState(
                file = payload.file,
                draftId = payload.draftId,
                displayName = payload.displayName,
                mimeType = payload.mimeType,
                identity = identity
            ).apply {
                encoding = payload.encoding
                draftText = payload.draftText
                isTextChanged = payload.isTextChanged
                selectionStart = payload.selectionStart
                selectionEnd = payload.selectionEnd
                scrollY = payload.scrollY
                if (payload.loadState == TransferredTextLoadState.LOADED) {
                    val bytes = payload.rawBytes ?: payload.draftText.toByteArray(payload.encoding)
                    bytesPayload = TextBytesPayload(
                        bytes = bytes,
                        predecodedText = if (!payload.isTextChanged) payload.draftText else null,
                        predecodedEncoding = if (!payload.isTextChanged) payload.encoding else null
                    )
                    textState = DataState.Success(payload.draftText)
                } else {
                    textState = DataState.Loading()
                }
            }
            sessionVm.tabs += tab
            if (payload.file != null && payload.loadState == TransferredTextLoadState.LOADED) {
                sessionVm.touchTabLru(tab.tabId)
            }
            addedIds += tab.tabId
            if (index == activeIdx) targetFocusId = tab.tabId
        }
        val focusId = targetFocusId ?: addedIds.lastOrNull() ?: sessionVm.activeTabId
        if (focusId == null) {
            if (sessionVm.tabs.isEmpty()) closeWindowWithoutClearingSession()
            return
        }
        if (sessionVm.activeTabId != null && sessionVm.activeTabId != focusId) {
            snapshotActiveTabEditorState()
        }
        sessionVm.activeTabId = focusId
        renderTabBar(scrollToActive = true)
        bindActiveTabToEditor(forceRebind = true)
        publishLiveWindowState(persistSession = true)
    }

    // endregion

    // region Tab bar setup, `+` action, long-press menu, detach/reintegrate, close

    private fun setupTabBar() {
        tabAdapter = DocumentTabBarAdapter(
            floatingOverCanvas = false,
            onSelectTab = { tabId -> selectTab(tabId) },
            onCloseTab = { tabId -> requestCloseTab(tabId) },
            onLongClickTab = { tabId -> showTabLongPressSheet(tabId) }
        )
        binding.tabBarRecyclerView.layoutManager =
            LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        (binding.tabBarRecyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        binding.tabBarRecyclerView.adapter = tabAdapter
        binding.newTabButton.setOnClickListener { showNewTabActionSheet() }
    }

    private fun showNewTabActionSheet() {
        hideKeyboard()
        Md3ActionSheetDialog.builder(requireContext())
            .title(R.string.text_editor_new_tab_title)
            .group {
                action(
                    titleRes = R.string.text_editor_new_blank_file,
                    iconRes = R.drawable.add_icon_white_24dp,
                    onClick = { addNewBlankDraftTab(draftId = UUID.randomUUID().toString(), focusKeyboard = true) }
                )
                action(
                    titleRes = R.string.text_editor_open_existing_file,
                    iconRes = R.drawable.ic_folder_open_white_24dp,
                    onClick = { launchOpenExistingPicker() }
                )
            }
            .show()
    }

    private fun launchOpenExistingPicker() {
        val mimes = arrayOf("text/*", "application/json", "application/xml", "*/*")
        val intent = FileListActivity.createPickOpenDocumentIntent(mimes)
        try {
            openExistingWithFilesLauncher.launch(intent)
        } catch (_: Exception) {
            fallbackOpenExistingLauncher.launch(mimes)
        }
    }

    private fun openPickedFileInCurrentOrExistingWindow(path: Path, mimeType: String?) {
        val act = activity ?: return
        val identity = computeTabIdentity(act, path, draftId = null)
        // 1. Already in THIS window? Focus it (retrying if unhealthy)!
        val local = findMatchingLocalTab(identity)
        if (local != null) {
            if (local.textState is DataState.Error) {
                local.file = path
                sessionVm.ensureTabLoaded(local, forceReload = true)
            }
            if (sessionVm.activeTabId != local.tabId) {
                selectTab(local.tabId)
            } else {
                bindActiveTabToEditor(forceRebind = true)
            }
            return
        }
        // 2. Already in ANOTHER window? Focus that window + tab (global dedupe)!
        val otherHit = DocumentTaskRouter.findExistingTabInOtherWindows(
            context = act,
            family = DocumentViewerFamily.TEXT,
            identity = identity,
            excludeWindowId = sessionVm.windowId
        )
        if (otherHit != null) {
            val targetIntent = if (otherHit.isPrimary) {
                DocumentTaskRouter.buildPrimaryWindowIntent(
                    context = act,
                    family = DocumentViewerFamily.TEXT,
                    action = DocumentTaskRouter.ACTION_PRIMARY_COMMAND
                )
            } else {
                DocumentTaskRouter.buildDetachedWindowIntent(
                    context = act,
                    family = DocumentViewerFamily.TEXT,
                    windowId = otherHit.windowId
                )
            }.apply {
                putExtra(DocumentTaskRouter.EXTRA_FOCUS_TAB_ID, otherHit.tabId)
                if (!otherHit.healthy) {
                    putExtra(DocumentTaskRouter.EXTRA_RETRY_IF_UNHEALTHY, true)
                    extraPath = path
                }
            }
            startActivitySafe(targetIntent)
            return
        }
        // 3. Open as a new tab inside THIS window
        if (sessionVm.tabs.size >= DocumentTabLogic.MAX_TABS_PER_WINDOW) {
            showToast(getString(R.string.tab_limit_reached, DocumentTabLogic.MAX_TABS_PER_WINDOW))
            return
        }
        val displayName = path.fileName?.toString()?.takeIf { it.isNotBlank() }
            ?: getString(R.string.text_editor_untitled)
        val newTab = TextTabState(
            file = path,
            draftId = null,
            displayName = displayName,
            mimeType = mimeType,
            identity = identity
        )
        addAndActivateTab(newTab, focusKeyboard = false, persistSession = true)
        recordRecentFileIfLocal(newTab)
    }

    private fun addNewBlankDraftTab(draftId: String, focusKeyboard: Boolean) {
        val act = activity ?: return
        if (sessionVm.tabs.size >= DocumentTabLogic.MAX_TABS_PER_WINDOW) {
            showToast(getString(R.string.tab_limit_reached, DocumentTabLogic.MAX_TABS_PER_WINDOW))
            return
        }
        val tab = TextTabState(
            file = null,
            draftId = draftId,
            displayName = getString(R.string.text_editor_untitled),
            mimeType = "text/plain",
            identity = computeTabIdentity(act, null, draftId)
        )
        addAndActivateTab(tab, focusKeyboard = focusKeyboard, persistSession = true)
    }

    private fun addAndActivateTab(newTab: TextTabState, focusKeyboard: Boolean, persistSession: Boolean) {
        if (sessionVm.activeTabId != null) {
            snapshotActiveTabEditorState()
        }
        sessionVm.tabs += newTab
        sessionVm.activeTabId = newTab.tabId
        sessionVm.touchTabLru(newTab.tabId)
        renderTabBar(scrollToActive = true)
        bindActiveTabToEditor(forceRebind = true)
        publishLiveWindowState(persistSession = persistSession)
        updateBackPressedCallbackEnabled()
        if (focusKeyboard && newTab.file == null) {
            binding.textEdit.post {
                if (!isAdded || view == null || sessionVm.activeTabId != newTab.tabId) return@post
                binding.textEdit.requestFocus()
                showKeyboard()
            }
        }
    }

    private fun selectTab(tabId: String) {
        if (sessionVm.activeTabId == tabId) return
        val target = sessionVm.findTab(tabId) ?: return
        snapshotActiveTabEditorState()
        sessionVm.activeTabId = target.tabId
        sessionVm.touchTabLru(target.tabId)
        renderTabBar(scrollToActive = true)
        bindActiveTabToEditor(forceRebind = true)
        publishLiveWindowState(persistSession = true)
    }

    private fun showTabLongPressSheet(tabId: String) {
        val tab = sessionVm.findTab(tabId) ?: return
        val act = activity ?: return
        hideKeyboard()

        val isWriting = !tab.writeFileState.isReady
        val subParts = mutableListOf<String>()
        if (tab.isTextChanged) subParts += getString(R.string.text_editor_modified_badge)
        subParts += tab.encoding.displayName()
        val showMultiTab = sessionVm.tabs.size >= 2
        val showReintegrate = isDetachedWindow &&
            DocumentTaskRouter.hasLivePrimaryWindow(act, DocumentViewerFamily.TEXT)

        val builder = Md3ActionSheetDialog.builder(requireContext())
            .title(tab.displayName)
            .subtitle(subParts.joinToString(" · "))

        if (showMultiTab || showReintegrate) {
            builder.group {
                if (showMultiTab) {
                    action(
                        titleRes = R.string.doc_tab_open_in_new_window,
                        subtitle = if (isWriting) getString(R.string.text_editor_tab_saving_wait) else null,
                        iconRes = R.drawable.ic_pdf_open_in_new_24dp,
                        enabled = !isWriting,
                        onClick = { transferTabToTarget(tab.tabId, toPrimary = false) }
                    )
                }
                if (showReintegrate) {
                    action(
                        titleRes = R.string.doc_tab_reintegrate_primary,
                        subtitle = if (isWriting) getString(R.string.text_editor_tab_saving_wait) else null,
                        iconRes = R.drawable.ic_pdf_arrow_back_24dp,
                        enabled = !isWriting,
                        onClick = { reintegrateTabToPrimary(tab.tabId) }
                    )
                }
            }
        }
        builder.group {
            action(
                titleRes = R.string.doc_tab_close_this,
                iconRes = R.drawable.close_icon_control_normal_24dp,
                enabled = !isWriting,
                onClick = { requestCloseTab(tab.tabId) }
            )
            if (showMultiTab) {
                action(
                    titleRes = R.string.doc_tab_close_others,
                    iconRes = R.drawable.close_icon_control_normal_24dp,
                    onClick = { requestCloseOtherTabs(tab.tabId) }
                )
            }
        }
        builder.show()
    }

    private fun requestCloseTab(tabId: String) {
        val tab = sessionVm.findTab(tabId) ?: return
        if (!tab.writeFileState.isReady) {
            showToast(R.string.text_editor_tab_saving_wait)
            return
        }
        if (sessionVm.activeTabId == tabId) {
            snapshotActiveTabEditorState()
        }
        if (tab.isTextChanged) {
            hideKeyboard()
            ConfirmCloseDialogFragment.show(tab.tabId, tab.displayName, this)
            return
        }
        closeTabImmediately(tab.tabId, explicitLastTabClose = true)
    }

    override fun saveAndCloseTab(tabId: String) {
        val tab = sessionVm.findTab(tabId) ?: return
        if (sessionVm.activeTabId == tabId) {
            snapshotActiveTabEditorState()
        }
        val currentFile = tab.file
        if (currentFile != null) {
            tab.pendingCloseAfterSave = true
            writeTabToPath(tab, currentFile)
        } else {
            launchSaveAs(tab, closeAfterSave = true)
        }
    }

    override fun discardAndCloseTab(tabId: String) {
        closeTabImmediately(tabId, explicitLastTabClose = true)
    }

    private fun requestCloseOtherTabs(keepTabId: String) {
        snapshotActiveTabEditorState()
        val descriptors = sessionVm.tabs.map { tab ->
            TabCloseDescriptor(
                tabId = tab.tabId,
                displayName = tab.displayName,
                isModified = tab.isTextChanged,
                isWriting = !tab.writeFileState.isReady
            )
        }
        val plan = DocumentTabLogic.partitionCloseOtherTabs(descriptors, keepTabId)
        if (plan.keepWritingIds.isNotEmpty()) {
            showToast(R.string.text_editor_tab_saving_wait)
        }
        if (plan.otherDirtyIds.isEmpty()) {
            closeTabIdList(plan.otherCleanIds, keepTabId)
            return
        }
        if (plan.otherDirtyIds.size == 1 && plan.otherCleanIds.isEmpty()) {
            val dirtyId = plan.otherDirtyIds.first()
            val dirtyName = plan.otherDirtyNames.firstOrNull().orEmpty()
            ConfirmCloseDialogFragment.show(dirtyId, dirtyName, this)
            return
        }
        // Single MD3 sheet for multiple dirty tabs (zero stacked dialogs, zero accidental loss)
        val builder = Md3ActionSheetDialog.builder(requireContext())
            .title(R.string.text_editor_close_others_dirty_title)
            .subtitle(getString(R.string.text_editor_close_others_dirty_message, plan.otherDirtyIds.size))
            .group {
                if (plan.otherCleanIds.isNotEmpty()) {
                    action(
                        titleRes = R.string.text_editor_close_others_clean_only,
                        iconRes = R.drawable.close_icon_control_normal_24dp,
                        onClick = { closeTabIdList(plan.otherCleanIds, keepTabId) }
                    )
                }
                action(
                    titleRes = R.string.text_editor_close_others_discard_all,
                    iconRes = R.drawable.ic_trash_white_24dp,
                    destructive = true,
                    onClick = { closeTabIdList(plan.otherCleanIds + plan.otherDirtyIds, keepTabId) }
                )
            }
        builder.show()
    }

    private fun closeTabIdList(idsToClose: List<String>, preferredActiveId: String) {
        if (idsToClose.isEmpty()) return
        val closeSet = idsToClose.toSet()
        val wasActiveClosed = sessionVm.activeTabId in closeSet
        val iter = sessionVm.tabs.iterator()
        while (iter.hasNext()) {
            val tab = iter.next()
            if (tab.tabId in closeSet) {
                if (!tab.writeFileState.isReady) continue
                tab.cancelLoadJob()
                sessionVm.removeTabFromLru(tab.tabId)
                iter.remove()
            }
        }
        if (sessionVm.tabs.isEmpty()) {
            closeWindowAfterLastTab(clearPrimarySession = !isDetachedWindow)
            return
        }
        if (wasActiveClosed || sessionVm.findTab(sessionVm.activeTabId) == null) {
            sessionVm.activeTabId = sessionVm.findTab(preferredActiveId)?.tabId
                ?: sessionVm.tabs.first().tabId
            bindActiveTabToEditor(forceRebind = true)
        }
        renderTabBar(scrollToActive = true)
        updateTitleAndRecents()
        updateBackPressedCallbackEnabled()
        publishLiveWindowState(persistSession = true)
    }

    private fun closeTabImmediately(tabId: String, explicitLastTabClose: Boolean) {
        val idx = sessionVm.tabs.indexOfFirst { it.tabId == tabId }
        if (idx < 0) return
        val closing = sessionVm.tabs[idx]
        val wasActive = sessionVm.activeTabId == tabId
        val nextIdx = DocumentTabLogic.computeNextActiveIndexAfterClose(
            size = sessionVm.tabs.size,
            closingIndex = idx,
            currentActiveIndex = sessionVm.activeIndex()
        )
        closing.cancelLoadJob()
        sessionVm.removeTabFromLru(tabId)
        sessionVm.tabs.removeAt(idx)

        if (nextIdx < 0 || sessionVm.tabs.isEmpty()) {
            closeWindowAfterLastTab(clearPrimarySession = explicitLastTabClose && !isDetachedWindow)
            return
        }
        sessionVm.activeTabId = sessionVm.tabs[nextIdx].tabId
        renderTabBar(scrollToActive = true)
        if (wasActive) {
            bindActiveTabToEditor(forceRebind = true)
        } else {
            updateTitleAndRecents()
        }
        updateBackPressedCallbackEnabled()
        publishLiveWindowState(persistSession = true)
    }

    private fun reintegrateTabToPrimary(tabId: String) {
        val act = activity ?: return
        if (!isDetachedWindow) return
        val primaryAlive = DocumentTaskRouter.hasLivePrimaryWindow(act, DocumentViewerFamily.TEXT)
        transferTabToTarget(tabId, toPrimary = true, promotedNotice = !primaryAlive)
    }

    private fun transferTabToTarget(tabId: String, toPrimary: Boolean, promotedNotice: Boolean = false) {
        val act = activity ?: return
        val tab = sessionVm.findTab(tabId) ?: return
        if (!tab.writeFileState.isReady) {
            showToast(R.string.text_editor_tab_saving_wait)
            return
        }
        if (sessionVm.activeTabId == tabId) {
            snapshotActiveTabEditorState()
        }
        val loadState = if (tab.evictedCleanBuffer) {
            TransferredTextLoadState.LOADING
        } else {
            when (tab.textState) {
                is DataState.Success -> TransferredTextLoadState.LOADED
                is DataState.Error -> TransferredTextLoadState.ERROR
                is DataState.Loading -> TransferredTextLoadState.LOADING
            }
        }
        tab.cancelLoadJob()

        val payload = TextTabTransferPayload(
            file = tab.file,
            draftId = tab.draftId,
            displayName = tab.displayName,
            mimeType = tab.mimeType,
            draftText = if (loadState == TransferredTextLoadState.LOADED) tab.draftText else "",
            rawBytes = tab.bytesPayload?.bytes,
            encoding = tab.encoding,
            isTextChanged = tab.isTextChanged,
            selectionStart = tab.selectionStart,
            selectionEnd = tab.selectionEnd,
            scrollY = tab.scrollY,
            loadState = loadState
        )
        val transferId = TextTabTransferStore.putSingle(payload)
        val docUri = tab.file?.let { runCatching { it.fileProviderUri }.getOrNull() }
        val detachedWindowId = if (toPrimary) null else UUID.randomUUID().toString()
        fun buildDestIntent(attachGrant: Boolean): Intent = if (toPrimary) {
            DocumentTaskRouter.buildPrimaryWindowIntent(
                context = act,
                family = DocumentViewerFamily.TEXT,
                action = DocumentTaskRouter.ACTION_PRIMARY_COMMAND
            )
        } else {
            DocumentTaskRouter.buildDetachedWindowIntent(
                context = act,
                family = DocumentViewerFamily.TEXT,
                windowId = detachedWindowId!!
            )
        }.apply {
            putExtra(DocumentTaskRouter.EXTRA_TRANSFER_ID, transferId)
            if (docUri != null) {
                putExtra(DocumentTaskRouter.EXTRA_DOCUMENT_URI, docUri.toString())
            }
            tab.file?.let { extraPath = it }
            if (attachGrant) {
                DocumentTaskRouter.attachContentUriGrant(act, this, docUri, includeWrite = true)
            }
        }

        // Start destination BEFORE finishing source so URI grant transfers cleanly;
        // NEVER close the source tab if launching the destination fails!
        var launched = false
        var lastError: Throwable? = null
        try {
            startActivity(buildDestIntent(attachGrant = docUri != null))
            launched = true
        } catch (e: SecurityException) {
            lastError = e
            // Same-process Text Editor activities share TextTabTransferPayload (Path + draftText + rawBytes):
            // retry cleanly without ClipData / URI grant flags.
            try {
                startActivity(buildDestIntent(attachGrant = false))
                launched = true
            } catch (e2: Exception) {
                lastError = e2
            }
        } catch (e: Exception) {
            lastError = e
        }

        if (!launched) {
            // Reclaim and discard unused transfer; keep source tab completely intact.
            TextTabTransferStore.claim(transferId)
            val msg = lastError?.localizedMessage?.takeIf { it.isNotBlank() }
                ?: getString(R.string.activity_not_found)
            showToast(msg)
            return
        }

        if (promotedNotice) {
            showToast(R.string.doc_tab_promoted_primary)
        }
        // Detaching / reintegrating a Detached window's last tab MUST NOT clear Primary's session!
        closeTabImmediately(tab.tabId, explicitLastTabClose = false)
    }

    private fun closeWindowAfterLastTab(clearPrimarySession: Boolean) {
        hideKeyboard()
        val act = activity ?: return
        sessionVm.hostTaskId = -1
        TextTabWindowBridge.unregister(sessionVm.windowId, this)
        DocumentTaskRouter.unregisterMainLiveWindow(act.taskId)
        if (clearPrimarySession) {
            TextTabSessionStore.clearSessionAsync(act)
        }
        if (act.isTaskRoot) act.finishAndRemoveTask() else act.finish()
    }

    private fun closeWindowWithoutClearingSession() {
        closeWindowAfterLastTab(clearPrimarySession = false)
    }

    // endregion

    // region Save-As collision helpers (called via TextTabWindowBridge)

    fun findMatchingTabsForSaveAs(
        targetIdentity: DocumentIdentity,
        excludeTabId: String?
    ): List<TextSaveAsConflict> {
        val out = mutableListOf<TextSaveAsConflict>()
        for (tab in sessionVm.tabs) {
            if (tab.tabId == excludeTabId) continue
            if (tab.file == null) continue
            if (DocumentTaskKeyLogic.matchesIdentity(
                    targetKey = targetIdentity.canonicalKey,
                    targetInode = targetIdentity.inode,
                    targetFallbackStateKey = null,
                    existingKey = tab.identity.canonicalKey,
                    existingInode = tab.identity.inode,
                    existingFallbackStateKey = null
                )
            ) {
                out += TextSaveAsConflict(
                    windowId = sessionVm.windowId,
                    tabId = tab.tabId,
                    displayName = tab.displayName,
                    isModified = tab.isTextChanged,
                    isWriting = !tab.writeFileState.isReady
                )
            }
        }
        return out
    }

    fun closeTabSilentlyFromConflict(tabId: String) {
        if (!isAdded || view == null) return
        val tab = sessionVm.findTab(tabId) ?: return
        if (!tab.writeFileState.isReady) return
        closeTabImmediately(tabId, explicitLastTabClose = false)
    }

    // endregion

    // region Back navigation

    fun handleNavigateBack() {
        hideKeyboard()
        snapshotActiveTabEditorState()
        val act = activity ?: return
        if (act.isTaskRoot) {
            // Keep open tabs alive in Recents and return cleanly to the immediately preceding screen.
            // If moveTaskToBack returns false (split-screen/freeform/DeX), keep window safely open.
            act.moveTaskToBack(true)
            return
        }
        // Stacked inside a 3rd-party task (!isTaskRoot): guard writing and dirty tabs before finish().
        if (sessionVm.tabs.any { !it.writeFileState.isReady }) {
            showToast(R.string.text_editor_tab_saving_wait)
            return
        }
        val dirtyTab = sessionVm.tabs.firstOrNull { it.isTextChanged }
        if (dirtyTab != null) {
            if (sessionVm.activeTabId != dirtyTab.tabId) {
                selectTab(dirtyTab.tabId)
            }
            ConfirmCloseDialogFragment.show(dirtyTab.tabId, dirtyTab.displayName, this)
            return
        }
        act.finish()
    }

    private fun updateBackPressedCallbackEnabled() {
        val isRoot = activity?.isTaskRoot == true
        onBackPressedCallback.isEnabled = isRoot ||
            sessionVm.hasAnyDirtyTab() ||
            sessionVm.tabs.any { !it.writeFileState.isReady }
    }

    // endregion

    // region Editor binding, cursor & scroll isolation

    private fun snapshotActiveTabEditorState() {
        if (!this::binding.isInitialized) return
        val tab = sessionVm.activeTab() ?: return
        if (tab.textState !is DataState.Success) return
        tab.draftText = binding.textEdit.text?.toString().orEmpty()
        tab.selectionStart = binding.textEdit.selectionStart.coerceAtLeast(0)
        tab.selectionEnd = binding.textEdit.selectionEnd.coerceAtLeast(0)
        tab.scrollY = binding.scrollView.scrollY.coerceAtLeast(0)
    }

    private fun onSessionStateChanged() {
        if (!isAdded || view == null) return
        renderTabBar(scrollToActive = false)
        bindActiveTabToEditor(forceRebind = false)
        publishLiveWindowState(persistSession = false)
        updateBackPressedCallbackEnabled()
    }

    private fun bindActiveTabToEditor(forceRebind: Boolean) {
        val tab = sessionVm.activeTab() ?: return
        val switchedTab = forceRebind || lastBoundTabId != tab.tabId
        if (tab.file != null && (tab.evictedCleanBuffer ||
                (tab.textState is DataState.Loading && tab.loadJob?.isActive != true))
        ) {
            sessionVm.ensureTabLoaded(tab, forceReload = false)
        }

        val stateHash = when (val st = tab.textState) {
            is DataState.Loading -> 1 xor tab.contentRevision.hashCode()
            is DataState.Error -> 2 xor tab.contentRevision.hashCode() xor st.throwable.hashCode()
            is DataState.Success -> 3 xor tab.contentRevision.hashCode() xor
                tab.encoding.hashCode() xor (if (tab.isTextChanged) 31 else 0) xor st.data.hashCode()
        }

        if (switchedTab) {
            ++editorRenderGen
            pendingCursorScroll = false
            binding.appBarLayout.setExpanded(true, false)
        }

        updateTitleAndRecents()
        updateFormatBadge()
        updateSaveMenuItem()

        if (!switchedTab && stateHash == lastRenderedStateHash) {
            return
        }
        lastBoundTabId = tab.tabId
        lastRenderedStateHash = stateHash

        when (val st = tab.textState) {
            is DataState.Loading -> {
                binding.progress.fadeInUnsafe()
                binding.errorText.fadeOutUnsafe()
                binding.textEdit.fadeOutUnsafe()
                if (switchedTab) {
                    setEditorTextSafely("", 0, 0, 0)
                }
            }
            is DataState.Error -> {
                st.throwable.printStackTrace()
                binding.progress.fadeOutUnsafe()
                binding.errorText.fadeInUnsafe()
                binding.errorText.text = st.throwable.toString()
                binding.textEdit.fadeOutUnsafe()
                if (switchedTab) {
                    setEditorTextSafely("", 0, 0, 0)
                }
            }
            is DataState.Success -> {
                binding.progress.fadeOutUnsafe()
                binding.errorText.fadeOutUnsafe()
                binding.textEdit.fadeInUnsafe()
                val textToDisplay = if (tab.isTextChanged) tab.draftText else st.data
                if (switchedTab || (!tab.isTextChanged && binding.textEdit.text.toString() != textToDisplay)) {
                    setEditorTextSafely(
                        text = textToDisplay,
                        selStart = tab.selectionStart,
                        selEnd = tab.selectionEnd,
                        targetScrollY = tab.scrollY
                    )
                }
            }
        }
    }

    private fun setEditorTextSafely(text: String, selStart: Int, selEnd: Int, targetScrollY: Int) {
        val gen = ++editorRenderGen
        pendingCursorScroll = false
        isSettingText = true
        suppressCursorScroll = true
        try {
            binding.textEdit.clearComposingText()
            val imm = context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.restartInput(binding.textEdit)
            binding.textEdit.setText(text)
            val len = binding.textEdit.length()
            val clampedStart = selStart.coerceIn(0, len)
            val clampedEnd = selEnd.coerceIn(0, len)
            binding.textEdit.setSelection(clampedStart, clampedEnd)
        } finally {
            isSettingText = false
        }
        val scrollView = binding.scrollView
        val applyScrollAndUnsuppress = {
            // Never clear suppressCursorScroll if a newer render superseded this callback!
            if (isAdded && view != null && editorRenderGen == gen) {
                scrollView.scrollTo(0, targetScrollY.coerceAtLeast(0))
                suppressCursorScroll = false
            }
        }
        if (binding.textEdit.isLayoutRequested || scrollView.isLayoutRequested || !scrollView.isLaidOut) {
            scrollView.doOnNextLayout { applyScrollAndUnsuppress() }
        } else {
            scrollView.post { applyScrollAndUnsuppress() }
        }
    }

    private fun scheduleCursorScrollIntoView() {
        if (pendingCursorScroll) return
        pendingCursorScroll = true
        val gen = editorRenderGen
        val edit = binding.textEdit
        val scroll = binding.scrollView
        if (edit.isLayoutRequested || scroll.isLayoutRequested) {
            scroll.doOnNextLayout {
                pendingCursorScroll = false
                if (editorRenderGen == gen) scrollCursorIntoView()
            }
        } else {
            edit.post {
                pendingCursorScroll = false
                if (editorRenderGen == gen) scrollCursorIntoView()
            }
        }
    }

    private fun scrollCursorIntoView() {
        if (!isAdded || view == null || suppressCursorScroll) return
        val edit = binding.textEdit
        val scroll = binding.scrollView
        if (!edit.hasFocus()) return
        val layout = edit.layout ?: return
        val sel = edit.selectionEnd.takeIf { it >= 0 } ?: edit.selectionStart
        if (sel < 0) return
        val offset = sel.coerceIn(0, edit.length())
        val line = layout.getLineForOffset(offset)
        val lineTop = edit.top + edit.totalPaddingTop + layout.getLineTop(line)
        val lineBottom = edit.top + edit.totalPaddingTop + layout.getLineBottom(line)

        val loc = IntArray(2)
        scroll.getLocationInWindow(loc)
        val bottomInset = ViewCompat.getRootWindowInsets(scroll)
            ?.getInsets(WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.systemBars())
            ?.bottom ?: 0
        val rootHeight = scroll.rootView.height
        val windowVisibleBottom = if (rootHeight > 0) rootHeight - bottomInset else loc[1] + scroll.height
        val visibleHeight = minOf(loc[1] + scroll.height, windowVisibleBottom) - loc[1] - scroll.paddingTop
        if (visibleHeight <= 0) return

        val marginPx = (28f * resources.displayMetrics.density).toInt()
        val visTop = scroll.scrollY
        val visBottom = visTop + visibleHeight
        val targetY = when {
            lineTop - marginPx < visTop -> (lineTop - marginPx).coerceAtLeast(0)
            lineBottom + marginPx > visBottom -> (lineBottom + marginPx - visibleHeight).coerceAtLeast(0)
            else -> return
        }
        scroll.smoothScrollTo(scroll.scrollX, targetY)
    }

    // endregion

    // region Overflow Menu, Encoding, Save & Write Completion

    private fun showMoreOptionsDialog() {
        val tab = sessionVm.activeTab() ?: return
        val act = activity ?: return
        hideKeyboard()
        val canSaveAs = tab.textState is DataState.Success && tab.writeFileState.isReady
        val showReintegrate = isDetachedWindow &&
            DocumentTaskRouter.hasLivePrimaryWindow(act, DocumentViewerFamily.TEXT)

        Md3ActionSheetDialog.builder(requireContext())
            .title(tab.displayName)
            .group {
                if (showReintegrate) {
                    action(
                        titleRes = R.string.doc_tab_reintegrate_primary,
                        subtitle = if (!tab.writeFileState.isReady) getString(R.string.text_editor_tab_saving_wait) else null,
                        iconRes = R.drawable.ic_pdf_arrow_back_24dp,
                        enabled = tab.writeFileState.isReady,
                        onClick = { reintegrateTabToPrimary(tab.tabId) }
                    )
                }
                action(
                    titleRes = R.string.text_editor_save_as,
                    iconRes = R.drawable.save_icon_control_normal_24dp,
                    enabled = canSaveAs,
                    onClick = { launchSaveAs(tab, closeAfterSave = false) }
                )
                if (tab.file != null) {
                    action(
                        titleRes = R.string.reload,
                        iconRes = R.drawable.reset_icon_white_24dp,
                        enabled = tab.writeFileState.isReady,
                        onClick = { onReloadTab(tab) }
                    )
                }
                action(
                    titleRes = R.string.text_editor_encoding,
                    subtitle = tab.encoding.displayName(),
                    iconRes = R.drawable.text_file_icon_white_24dp,
                    enabled = tab.writeFileState.isReady,
                    showChevron = true,
                    onClick = { showEncodingDialog() }
                )
            }
            .show()
    }

    private fun showEncodingDialog() {
        val tab = sessionVm.activeTab() ?: return
        if (!tab.writeFileState.isReady) {
            showToast(R.string.text_editor_tab_saving_wait)
            return
        }
        val targetTabId = tab.tabId
        val currentName = tab.encoding.name()
        val charsets = Charset.availableCharsets().entries.toList()
        Md3ActionSheetDialog.builder(requireContext())
            .title(R.string.text_editor_encoding)
            .subtitle(tab.encoding.displayName())
            .group(scrollToChecked = true) {
                for ((charsetName, charset) in charsets) {
                    radio(
                        title = charset.displayName(),
                        checked = charsetName == currentName,
                        dismissOnSelect = true,
                        onSelect = {
                            val current = sessionVm.findTab(targetTabId) ?: return@radio
                            if (sessionVm.activeTabId == targetTabId) {
                                snapshotActiveTabEditorState()
                            }
                            sessionVm.changeEncoding(current, Charset.forName(charsetName))
                        }
                    )
                }
            }
            .show()
    }

    private fun onReloadTab(tab: TextTabState) {
        if (tab.file == null) return
        if (tab.isTextChanged) {
            ConfirmReloadDialogFragment.show(tab.tabId, tab.displayName, this)
        } else {
            reloadTab(tab.tabId)
        }
    }

    override fun reloadTab(tabId: String) {
        val tab = sessionVm.findTab(tabId) ?: return
        if (tab.file == null || !tab.writeFileState.isReady) return
        tab.isTextChanged = false
        tab.contentRevision++
        sessionVm.ensureTabLoaded(tab, forceReload = true)
    }

    private fun saveActiveTab() {
        val tab = sessionVm.activeTab() ?: return
        if (tab.textState !is DataState.Success || !tab.writeFileState.isReady) return
        snapshotActiveTabEditorState()
        val currentFile = tab.file
        if (currentFile != null) {
            tab.pendingCloseAfterSave = false
            writeTabToPath(tab, currentFile)
        } else {
            launchSaveAs(tab, closeAfterSave = false)
        }
    }

    private fun launchSaveAs(tab: TextTabState, closeAfterSave: Boolean) {
        if (tab.textState !is DataState.Success || !tab.writeFileState.isReady) return
        if (sessionVm.activeTabId == tab.tabId) {
            snapshotActiveTabEditorState()
        }
        sessionVm.pendingSaveAsTabId = tab.tabId
        sessionVm.pendingSaveAsCloseAfterSave = closeAfterSave
        val suggestedName = tab.file?.fileName?.toString()?.takeIf { it.isNotBlank() } ?: "note.txt"
        val mime = tab.mimeType?.takeIf { it.isNotBlank() && it != "*/*" } ?: "text/plain"
        val intent = FileListActivity.createPickCreateDocumentIntent(mime, suggestedName)
        try {
            saveAsWithFilesLauncher.launch(intent)
        } catch (_: Exception) {
            fallbackSaveAsLauncher.launch(suggestedName)
        }
    }

    private fun confirmAndWriteTabToPath(tab: TextTabState, targetPath: Path) {
        val act = activity ?: return
        val targetIdentity = computeTabIdentity(act, targetPath, draftId = null)
        val conflicts = TextTabWindowBridge.findSaveAsConflicts(
            targetIdentity = targetIdentity,
            excludeWindowId = sessionVm.windowId,
            excludeTabId = tab.tabId
        )
        if (conflicts.any { it.isWriting }) {
            tab.pendingCloseAfterSave = false
            showToast(R.string.text_editor_save_as_conflict_writing)
            return
        }
        val dirtyConflict = conflicts.firstOrNull { it.isModified }
        val conflictPairs = conflicts.map { it.windowId to it.tabId }
        if (dirtyConflict != null) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.text_editor_save_as_conflict_dirty_title)
                .setMessage(
                    getString(
                        R.string.text_editor_save_as_conflict_dirty_message,
                        dirtyConflict.displayName
                    )
                )
                .setNegativeButton(android.R.string.cancel) { _, _ ->
                    tab.pendingCloseAfterSave = false
                }
                .setOnCancelListener {
                    tab.pendingCloseAfterSave = false
                }
                .setPositiveButton(R.string.text_editor_save_as_conflict_replace) { _, _ ->
                    val latestConflicts = TextTabWindowBridge.findSaveAsConflicts(
                        targetIdentity = targetIdentity,
                        excludeWindowId = sessionVm.windowId,
                        excludeTabId = tab.tabId
                    )
                    if (latestConflicts.any { it.isWriting }) {
                        tab.pendingCloseAfterSave = false
                        showToast(R.string.text_editor_save_as_conflict_writing)
                        return@setPositiveButton
                    }
                    writeTabToPath(tab, targetPath, latestConflicts.map { it.windowId to it.tabId })
                }
                .show()
            return
        }
        writeTabToPath(tab, targetPath, conflictPairs)
    }

    private fun writeTabToPath(
        tab: TextTabState,
        targetPath: Path,
        conflictsToClose: List<Pair<String, String>> = emptyList()
    ) {
        val text = if (sessionVm.activeTabId == tab.tabId && this::binding.isInitialized) {
            binding.textEdit.text.toString().also { tab.draftText = it }
        } else {
            tab.draftText
        }
        sessionVm.writeTab(tab, targetPath, text, requireContext(), conflictsToClose)
    }

    private fun onTabWriteCompleted(completion: TextTabWriteCompletion) {
        val tab = sessionVm.findTab(completion.tabId) ?: return
        if (!completion.successful) {
            tab.pendingCloseAfterSave = false
            updateSaveMenuItem()
            return
        }
        val act = activity
        if (act != null) {
            tab.identity = computeTabIdentity(act, completion.savedPath, draftId = null)
        }
        // Close any clean/confirmed conflicting Save-As tabs in this or other windows (skip if writing)!
        for ((wid, tid) in completion.conflictsToClose) {
            if (wid == sessionVm.windowId) {
                val c = sessionVm.findTab(tid)
                if (c != null && c.writeFileState.isReady) {
                    closeTabImmediately(tid, explicitLastTabClose = false)
                }
            } else {
                TextTabWindowBridge.closeConflictingTabSilently(wid, tid)
            }
        }

        showToast(R.string.text_editor_save_success)
        recordRecentFileIfLocal(tab)

        // Compare against TARGET tab's text & encoding (never blindly binding.textEdit if user switched tabs!)
        val currentTargetText = if (sessionVm.activeTabId == tab.tabId && this::binding.isInitialized) {
            binding.textEdit.text.toString()
        } else {
            tab.draftText
        }
        val stillMatches = currentTargetText == completion.savedText &&
            tab.encoding == completion.savedEncoding
        val shouldClose = tab.pendingCloseAfterSave && stillMatches
        tab.pendingCloseAfterSave = false
        if (stillMatches) {
            tab.isTextChanged = false
        }

        renderTabBar(scrollToActive = false)
        updateTitleAndRecents()
        updateFormatBadge()
        updateSaveMenuItem()
        updateBackPressedCallbackEnabled()
        publishLiveWindowState(persistSession = true)

        if (shouldClose) {
            closeTabImmediately(tab.tabId, explicitLastTabClose = true)
        }
    }

    // endregion

    // region Chrome, Tab Bar, Identity & Session Publishing

    private fun renderTabBar(scrollToActive: Boolean) {
        if (!this::tabAdapter.isInitialized) return
        val activeId = sessionVm.activeTabId
        val items = sessionVm.tabs.map { tab ->
            DocumentTabUiItem(
                tabId = tab.tabId,
                title = tab.displayName,
                iconRes = R.drawable.text_file_icon_white_24dp,
                isActive = tab.tabId == activeId,
                isModified = tab.isTextChanged
            )
        }
        tabAdapter.submitList(items) {
            if (scrollToActive && isAdded && view != null && this::binding.isInitialized) {
                val idx = sessionVm.activeIndex()
                if (idx in items.indices) {
                    binding.tabBarRecyclerView.smoothScrollToPosition(idx)
                }
            }
        }
    }

    private fun updateTitleAndRecents() {
        val act = activity ?: return
        val tab = sessionVm.activeTab() ?: return
        val fileName = tab.displayName
        val changed = tab.isTextChanged
        // Toolbar shows active filename (with * if modified), no (+N) since tabs are visible below.
        act.title = getString(
            if (changed) R.string.text_editor_title_changed_format else R.string.text_editor_title_format,
            fileName
        )
        try {
            val recentsLabel = DocumentTabLogic.formatWindowRecentsLabel(
                activeFileName = fileName,
                isActiveModified = changed,
                tabCount = sessionVm.tabs.size
            )
            val surfaceColor = act.getColorByAttr(com.google.android.material.R.attr.colorSurface)
            val opaqueColor = if (surfaceColor != 0) surfaceColor or (0xFF shl 24) else Color.WHITE
            @Suppress("DEPRECATION")
            val td = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    ActivityManager.TaskDescription.Builder()
                        .setLabel(recentsLabel)
                        .setIcon(R.drawable.text_editor_launcher_icon)
                        .setPrimaryColor(opaqueColor)
                        .build()
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ->
                    ActivityManager.TaskDescription(
                        recentsLabel,
                        R.drawable.text_editor_launcher_icon,
                        opaqueColor
                    )
                else ->
                    ActivityManager.TaskDescription(recentsLabel, null, opaqueColor)
            }
            act.setTaskDescription(td)
        } catch (_: Throwable) {
        }
    }

    private fun updateFormatBadge() {
        val tab = sessionVm.activeTab() ?: return
        val fileName = tab.file?.fileName?.toString()
        val mimeFallback = if (fileName == null) "text/plain" else tab.mimeType
        val label = TextFileFormatHelper.resolveBadgeLabel(
            fileName = fileName,
            mimeType = mimeFallback
        )
        binding.formatBadgeText.text = label
        binding.formatBadgeCard.isVisible = label.isNotEmpty()
    }

    private fun updateSaveMenuItem() {
        val mb = menuBinding ?: return
        val tab = sessionVm.activeTab()
        mb.saveItem.isEnabled = tab != null &&
            tab.textState is DataState.Success &&
            tab.writeFileState.isReady
    }

    private fun publishLiveWindowState(persistSession: Boolean) {
        val act = activity ?: return
        sessionVm.hostTaskId = act.taskId
        val liveTabs = sessionVm.tabs.mapNotNull { tab ->
            val key = tab.identity.canonicalKey
            if (key.isBlank()) null
            else LiveTabRecord(
                tabId = tab.tabId,
                canonicalKey = key,
                inode = tab.identity.inode,
                fallbackStateKey = null,
                healthy = tab.textState !is DataState.Error
            )
        }
        if (liveTabs.isNotEmpty()) {
            DocumentTaskRouter.registerMainLiveWindow(
                LiveWindowRecord(
                    taskId = act.taskId,
                    windowId = sessionVm.windowId,
                    family = DocumentViewerFamily.TEXT,
                    isPrimary = !isDetachedWindow,
                    activeTabId = sessionVm.activeTabId,
                    tabs = liveTabs,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
        if (persistSession && !isDetachedWindow) {
            // Exclude blank unsaved drafts (file == null) from persisted restore session!
            val savedEntries = mutableListOf<SavedTextTabEntry>()
            val activeId = sessionVm.activeTabId
            var activeSavedIndex = 0
            var activeSavedKey: String? = null
            for (tab in sessionVm.tabs) {
                val path = tab.file ?: continue
                val displayPath = if (path.isLinuxPath) path.toFile().absolutePath else null
                val pathUriStr = runCatching { path.toUri().toString() }.getOrElse { path.toString() }
                val entry = SavedTextTabEntry(
                    pathUriString = pathUriStr,
                    displayPath = displayPath,
                    displayName = tab.displayName,
                    mimeType = tab.mimeType,
                    encodingName = tab.encoding.name(),
                    canonicalKey = tab.identity.canonicalKey
                )
                if (tab.tabId == activeId) {
                    activeSavedIndex = savedEntries.size
                    activeSavedKey = entry.canonicalKey
                }
                savedEntries += entry
            }
            TextTabSessionStore.saveSessionAsync(act, savedEntries, activeSavedIndex, activeSavedKey)
        }
    }

    private fun computeTabIdentity(context: Context, path: Path?, draftId: String?): DocumentIdentity =
        if (path != null) {
            val displayPath = if (path.isLinuxPath) path.toFile().absolutePath else null
            val providerUri = if (!path.isLinuxPath) {
                runCatching { path.fileProviderUri }.getOrNull()
            } else {
                null
            }
            val pathUriStr = runCatching { path.toUri().toString() }.getOrElse { path.toString() }
            DocumentTaskRouter.computeIdentity(
                context = context,
                uri = providerUri,
                displayPath = displayPath,
                extraPathUri = pathUriStr
            )
        } else {
            val id = draftId ?: UUID.randomUUID().toString()
            DocumentTaskRouter.computeIdentity(
                context = context,
                uri = Uri.parse("${DocumentTaskRouter.DRAFT_URI_SCHEME}://$id"),
                draftId = id
            )
        }

    private fun extractPathFromIntent(intent: Intent): Path? {
        runCatching { intent.extraPath }.getOrNull()?.let { return it }
        val docUri = DocumentTaskRouter.extractDocumentUri(intent) ?: return null
        return runCatching { Intent().setData(docUri).extraPath }.getOrNull()
    }

    private fun findMatchingLocalTab(identity: DocumentIdentity): TextTabState? {
        if (identity.canonicalKey.isBlank() || identity.canonicalKey.startsWith("draft:")) return null
        return sessionVm.tabs.firstOrNull { tab ->
            DocumentTaskKeyLogic.matchesIdentity(
                targetKey = identity.canonicalKey,
                targetInode = identity.inode,
                targetFallbackStateKey = null,
                existingKey = tab.identity.canonicalKey,
                existingInode = tab.identity.inode,
                existingFallbackStateKey = null
            )
        }
    }

    private fun recordRecentFileIfLocal(tab: TextTabState) {
        val currentFile = tab.file ?: return
        if (!currentFile.isLinuxPath) return
        val ctx = context ?: return
        val localFile = File(currentFile.toString())
        if (localFile.absolutePath.contains("/open_cache/")) return
        TextEditorContract.recordRecentFileAsync(
            context = ctx,
            path = localFile.absolutePath,
            displayName = currentFile.fileName?.toString() ?: localFile.name,
            sizeBytes = if (localFile.isFile) localFile.length() else -1L
        )
    }

    private fun showKeyboard() {
        val imm = context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        @Suppress("DEPRECATION")
        imm.showSoftInput(binding.textEdit, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        if (!this::binding.isInitialized) return
        val imm = context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(binding.textEdit.windowToken, 0)
    }

    private fun safeStringExtra(intent: Intent, key: String): String? =
        try { intent.getStringExtra(key) } catch (_: Throwable) { null }

    private fun safeBoolExtra(intent: Intent, key: String, default: Boolean): Boolean =
        try { intent.getBooleanExtra(key, default) } catch (_: Throwable) { default }

    // endregion

    @Parcelize
    class Args(val intent: Intent) : ParcelableArgs

    private class MenuBinding private constructor(
        val menu: Menu,
        val saveItem: MenuItem
    ) {
        companion object {
            fun inflate(menu: Menu, inflater: MenuInflater): MenuBinding {
                inflater.inflate(R.menu.text_editor, menu)
                return MenuBinding(menu, menu.findItem(R.id.action_save))
            }
        }
    }

    companion object {
        private const val STATE_WINDOW_ID = "text_state_window_id"
        private const val STATE_ACTIVE_TAB_ID = "text_state_active_tab_id"
        private const val STATE_PENDING_SAVE_AS_TAB_ID = "text_state_pending_save_as_tab_id"
        private const val STATE_PENDING_SAVE_AS_CLOSE = "text_state_pending_save_as_close"
        private const val STATE_TABS_JSON = "text_state_tabs_json"
    }
}
