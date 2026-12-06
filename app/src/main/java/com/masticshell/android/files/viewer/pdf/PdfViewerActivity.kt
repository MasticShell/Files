/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.print.PrintManager
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.format.Formatter
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.View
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
import androidx.core.view.updatePadding
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.PdfDisplayModeDialogBinding
import com.masticshell.android.files.databinding.PdfTextInputDialogBinding
import com.masticshell.android.files.databinding.PdfViewerActivityBinding
import com.masticshell.android.files.logging.AppLogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Standalone, strictly lazy-loaded PDF Viewer running in isolated process android:process=":pdf_viewer".
 * Extends AppCompatActivity directly (NOT AppActivity) so AppProvider / FileSystemProviders / jcifs / Coil
 * are never started inside the PDF viewer process, and closing the viewer cleanly frees all PDF memory.
 */
class PdfViewerActivity : AppCompatActivity(), PdfReaderView.Listener {

    private lateinit var binding: PdfViewerActivityBinding
    private lateinit var runtimeConfig: PdfViewerRuntimeConfig

    private var sourceUri: Uri? = null
    private var loadedSource: LoadedPdfSource? = null
    private var engine: PdfDocumentEngine? = null
    private var stateKey: String? = null

    private var currentDisplayMode = PdfDisplayMode.VERTICAL_CONTINUOUS
    private var currentCoverPage = false
    private var currentPageIndex = 0

    private var isChromeVisible = true
    private var isSpeedDialOpen = false
    private var isSearchMode = false

    private var statusBarInsetTop = 0
    private var navBarInsetBottom = 0

    private var searchJob: Job? = null
    private var searchMatches: List<PdfSearchMatch> = emptyList()
    private var activeMatchIndex = -1
    private var currentSelection: PdfTextSelectionResult? = null
    private var resumeAnimator: ObjectAnimator? = null
    private var saveStateJob: Job? = null

    private val saveAsLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { destUri ->
        if (destUri != null) {
            copyPdfToUri(destUri)
        }
    }

    override fun attachBaseContext(newBase: Context) {
        runtimeConfig = PdfViewerThemeHelper.loadConfig(newBase)
        PdfViewerThemeHelper.applyNightMode(super.getDelegate(), runtimeConfig)
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (!::runtimeConfig.isInitialized) {
            runtimeConfig = PdfViewerThemeHelper.loadConfig(this)
        }
        PdfViewerThemeHelper.applyTheme(this, runtimeConfig)
        super.onCreate(savedInstanceState)
        AppLogStore.initialize(applicationContext, isPdfProcess = true)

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

        updateSystemBarAppearance()
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Reload disk snapshot so changes to FLAG_SECURE or haptic feedback in Settings apply live.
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
        persistReadingStateNow()
    }

    override fun onDestroy() {
        resumeAnimator?.cancel()
        searchJob?.cancel()
        saveStateJob?.cancel()
        persistReadingStateNow()
        binding.pdfReaderView.release()
        engine?.close()
        engine = null
        loadedSource?.close()
        loadedSource = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyAmoledViewerBackground()
        updateSystemBarAppearance()
    }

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

    private fun setupInsets() {
        val density = resources.displayMetrics.density
        val baseTopPad = (8 * density).roundToInt()
        val baseBottomPad = (16 * density).roundToInt()
        val pillHeight = (56 * density).roundToInt()

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            statusBarInsetTop = bars.top
            navBarInsetBottom = bars.bottom

            binding.topBarWrapper.updatePadding(top = bars.top + baseTopPad)
            binding.fabSpeedDialContainer.updatePadding(bottom = bars.bottom + baseBottomPad)

            val resumeLp = binding.resumePillCard.layoutParams as android.widget.FrameLayout.LayoutParams
            resumeLp.bottomMargin = bars.bottom + (20 * density).roundToInt()
            binding.resumePillCard.layoutParams = resumeLp

            val selLp = binding.selectionActionCard.layoutParams as android.widget.FrameLayout.LayoutParams
            selLp.bottomMargin = bars.bottom + (88 * density).roundToInt()
            binding.selectionActionCard.layoutParams = selLp

            val docTop = bars.top + pillHeight + (20 * density).roundToInt()
            val docBottom = bars.bottom + (28 * density).roundToInt()
            binding.pdfReaderView.setDocumentPadding(docTop, docBottom)
            binding.fastScrollerView.setTrackInsets(
                bars.top + pillHeight + (24 * density).roundToInt(),
                bars.bottom + (92 * density).roundToInt()
            )
            insets
        }
    }

    private fun setupTopBar() {
        binding.backButton.setOnClickListener { finish() }
        binding.shareButton.setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.VIRTUAL_KEY)
            sharePdf()
        }
        binding.moreButton.setOnClickListener {
            showOverflowActionSheet()
        }
    }

    private fun showOverflowActionSheet() {
        val src = loadedSource
        val eng = engine
        val hasDoc = eng != null
        val sub = if (eng != null && src != null) {
            val parts = mutableListOf(
                getString(R.string.pdf_viewer_subtitle_page_format, currentPageIndex + 1, eng.pageCount)
            )
            if (src.fileSize > 0L) {
                parts += Formatter.formatShortFileSize(this, src.fileSize)
            }
            parts.joinToString(" · ")
        } else {
            null
        }
        com.masticshell.android.files.ui.Md3ActionSheetDialog.builder(this)
            .title(src?.displayName ?: binding.titleText.text.ifBlank { getString(R.string.menu_more_options) })
            .subtitle(sub)
            .group {
                action(
                    titleRes = R.string.pdf_viewer_action_open_with,
                    iconRes = R.drawable.ic_pdf_open_in_new_24dp,
                    onClick = { openWithExternalApp() }
                )
                action(
                    titleRes = R.string.pdf_viewer_action_save_as,
                    iconRes = R.drawable.save_icon_control_normal_24dp,
                    enabled = src != null,
                    onClick = {
                        val name = src?.displayName ?: "document.pdf"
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
            .show()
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
        binding.speedDialScrim.setOnClickListener {
            setSpeedDialOpen(false)
        }
        binding.sdActionSearch.setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.VIRTUAL_KEY)
            setSpeedDialOpen(false)
            enterSearchMode()
        }
        binding.sdActionThumbnails.setOnClickListener {
            triggerHaptic(HapticFeedbackConstants.VIRTUAL_KEY)
            setSpeedDialOpen(false)
            val eng = engine ?: return@setOnClickListener
            PdfThumbnailsSheet.show(this, eng, lifecycleScope, currentPageIndex) { pageIdx ->
                binding.pdfReaderView.jumpToPage(pageIdx, notifyUserScroll = true)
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
            Toast.makeText(
                this,
                getString(R.string.pdf_viewer_rotated_format, deg),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun speedDialItems(): List<View> {
        val list = mutableListOf<View>()
        if (engine?.supportsSearch == true) {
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
        if (open && engine == null) return
        isSpeedDialOpen = open
        val density = resources.displayMetrics.density
        val items = speedDialItems()
        val interp = FastOutSlowInInterpolator()

        // Ensure chrome is visible when opening
        if (open) setChromeVisible(true)

        // Rotate main FAB icon (+ <-> x) & swap tonal background smoothly
        binding.mainFabIcon.animate()
            .rotation(if (open) 45f else 0f)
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

        // Scrim fade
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

        // Google Keep staggered vertical animation (bottom-to-top on open, top-to-bottom on close)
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
                    if (!cancelled) dismissResumePill(immediate = false)
                }
            })
            start()
        }
    }

    private fun dismissResumePill(immediate: Boolean) {
        resumeAnimator?.cancel()
        resumeAnimator = null
        if (!binding.resumePillCard.isVisible) return
        if (immediate) {
            binding.resumePillCard.visibility = View.GONE
            return
        }
        binding.resumePillCard.animate()
            .alpha(0f)
            .translationY(16f * resources.displayMetrics.density)
            .setDuration(200L)
            .withEndAction { binding.resumePillCard.visibility = View.GONE }
            .start()
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    isSpeedDialOpen -> setSpeedDialOpen(false)
                    currentSelection != null -> binding.pdfReaderView.clearTextSelection()
                    isSearchMode -> exitSearchMode()
                    else -> finish()
                }
            }
        })
    }

    private fun handleIncomingIntent(intent: Intent) {
        val uri = intent.data
        if (uri == null) {
            showError(getString(R.string.pdf_viewer_error_invalid_uri))
            return
        }
        sourceUri = uri

        // Extract primitive extras safely (avoid crashing if an external app sent an unknown Parcelable).
        val extraName = try { intent.getStringExtra(PdfViewerContract.EXTRA_DISPLAY_NAME) } catch (_: Throwable) { null }
        val extraPath = try { intent.getStringExtra(PdfViewerContract.EXTRA_DISPLAY_PATH) } catch (_: Throwable) { null }
        val extraSize = try { intent.getLongExtra(PdfViewerContract.EXTRA_FILE_SIZE, -1L) } catch (_: Throwable) { -1L }

        val preliminaryName = extraName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: getString(R.string.pdf_viewer_title)
        binding.titleText.text = preliminaryName
        binding.subtitleText.isVisible = false
        updateTaskLabel(preliminaryName)

        // Reset previous document if reloaded via onNewIntent
        setSpeedDialOpen(false)
        dismissResumePill(immediate = true)
        binding.pdfReaderView.release()
        engine?.close()
        engine = null
        loadedSource?.close()
        loadedSource = null

        binding.errorContainer.isVisible = false
        binding.loadingContainer.isVisible = true
        binding.loadingProgressBar.isVisible = false
        binding.loadingText.text = getString(R.string.pdf_viewer_loading)
        binding.mainFabCard.isVisible = false

        lifecycleScope.launch {
            try {
                val source = PdfSourceLoader.load(
                    context = this@PdfViewerActivity,
                    uri = uri,
                    extraDisplayName = extraName,
                    extraDisplayPath = extraPath,
                    extraFileSize = extraSize,
                    onProgress = { read, total ->
                        runOnUiThread {
                            binding.loadingProgressBar.isVisible = true
                            if (total > 0L) {
                                binding.loadingProgressBar.isIndeterminate = false
                                binding.loadingProgressBar.max = 1000
                                binding.loadingProgressBar.progress =
                                    ((read * 1000L) / total).toInt().coerceIn(0, 1000)
                                val pct = ((read * 100L) / total).toInt().coerceIn(0, 100)
                                binding.loadingText.text = getString(
                                    R.string.pdf_viewer_downloading_percent_format,
                                    pct
                                )
                            } else {
                                binding.loadingProgressBar.isIndeterminate = true
                                binding.loadingText.text = getString(
                                    R.string.pdf_viewer_downloading_bytes_format,
                                    Formatter.formatShortFileSize(this@PdfViewerActivity, read)
                                )
                            }
                        }
                    }
                )
                loadedSource = source
                binding.titleText.text = source.displayName
                updateTaskLabel(source.displayName)
                openDocumentWithPassword(source, password = null)
            } catch (e: Exception) {
                AppLogStore.logError(
                    this@PdfViewerActivity,
                    "PDF",
                    "Failed to load PDF: ${extraPath ?: uri}",
                    e
                )
                showError(e.localizedMessage ?: getString(R.string.pdf_viewer_error_open_failed))
            }
        }
    }

    private fun openDocumentWithPassword(source: LoadedPdfSource, password: String?) {
        binding.loadingContainer.isVisible = true
        binding.loadingProgressBar.isVisible = false
        binding.loadingText.text = getString(R.string.pdf_viewer_loading)
        binding.errorContainer.isVisible = false

        lifecycleScope.launch {
            try {
                val opened = withContext(Dispatchers.IO) {
                    PdfDocumentEngine.open(source.pfdProvider, password)
                }
                engine = opened
                val key = PdfReadingStateStore.computeKey(
                    source.originalUri,
                    source.displayPath,
                    source.fileSize
                )
                stateKey = key
                val saved = withContext(Dispatchers.IO) {
                    PdfReadingStateStore.load(this@PdfViewerActivity, key)
                }
                currentDisplayMode = saved.displayMode
                currentCoverPage = saved.coverPage
                val initialPage = saved.lastPageIndex.coerceIn(0, opened.pageCount - 1)
                currentPageIndex = initialPage

                binding.loadingContainer.isVisible = false
                binding.mainFabCard.isVisible = true
                updateSubtitle(opened.pageCount, source.fileSize, initialPage)

                binding.pdfReaderView.bind(
                    engine = opened,
                    scope = lifecycleScope,
                    mode = currentDisplayMode,
                    coverPage = currentCoverPage,
                    initialPage = initialPage
                )
                binding.fastScrollerView.updatePosition(
                    scrollFraction = if (opened.pageCount > 1) {
                        initialPage.toFloat() / (opened.pageCount - 1)
                    } else 0f,
                    pageOneBased = initialPage + 1,
                    pageCount = opened.pageCount,
                    show = opened.pageCount > 1
                )

                if (initialPage > 0) {
                    showResumePill(initialPage + 1)
                }
                AppLogStore.logActivity(
                    this@PdfViewerActivity,
                    "PDF",
                    "Opened PDF (${opened.pageCount} pages): ${source.displayPath ?: source.displayName}"
                )
            } catch (e: PdfPasswordRequiredException) {
                binding.loadingContainer.isVisible = false
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                    showError(getString(R.string.pdf_viewer_error_password_unsupported))
                } else {
                    showPasswordDialog(source, isWrongPassword = e.isWrongPassword)
                }
            } catch (e: Exception) {
                AppLogStore.logError(
                    this@PdfViewerActivity,
                    "PDF",
                    "Failed to open PDF: ${source.displayPath ?: source.originalUri}",
                    e
                )
                showError(e.localizedMessage ?: getString(R.string.pdf_viewer_error_open_failed))
            }
        }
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

    private fun updateTaskLabel(title: String) {
        try {
            @Suppress("DEPRECATION")
            val td = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ActivityManager.TaskDescription.Builder().setLabel(title).build()
            } else {
                ActivityManager.TaskDescription(title)
            }
            setTaskDescription(td)
        } catch (_: Throwable) {
        }
    }

    private fun showError(message: String) {
        binding.loadingContainer.isVisible = false
        binding.mainFabCard.isVisible = false
        binding.errorText.text = message
        binding.errorContainer.isVisible = true
        setChromeVisible(true)
    }

    // region PdfReaderView.Listener

    override fun onPageChanged(
        pageIndex: Int,
        pageCount: Int,
        scrollFraction: Float,
        fromUserScroll: Boolean
    ) {
        currentPageIndex = pageIndex
        val fileSize = loadedSource?.fileSize ?: -1L
        updateSubtitle(pageCount, fileSize, pageIndex)
        binding.fastScrollerView.updatePosition(
            scrollFraction = scrollFraction,
            pageOneBased = pageIndex + 1,
            pageCount = pageCount,
            show = fromUserScroll
        )
        if (fromUserScroll) {
            scheduleSaveReadingState()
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
        if (isSearchMode || isSpeedDialOpen || engine == null) return
        if (scrollingDown && isChromeVisible) {
            setChromeVisible(false)
        } else if (!scrollingDown && !isChromeVisible) {
            setChromeVisible(true)
        }
    }

    override fun onExternalLinkClicked(uri: Uri) {
        val urlText = uri.toString()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_open_link_title)
            .setMessage(urlText)
            .setNeutralButton(R.string.copy) { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("URL", urlText))
                Toast.makeText(this, R.string.pdf_viewer_link_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.pdf_viewer_open_link_confirm) { _, _ ->
                val intent = Intent(Intent.ACTION_VIEW, uri)
                startActivitySafe(intent)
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
            controller.show(WindowInsetsCompat.Type.systemBars())
            binding.topBarWrapper.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(220L)
                .setInterpolator(interp)
                .withStartAction { binding.topBarWrapper.isVisible = true }
                .start()
            if (engine != null) {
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
            controller.hide(WindowInsetsCompat.Type.systemBars())
            val topShift = -(binding.topBarWrapper.height.takeIf { it > 0 } ?: 240).toFloat()
            binding.topBarWrapper.animate()
                .translationY(topShift)
                .alpha(0f)
                .setDuration(200L)
                .setInterpolator(interp)
                .withEndAction { if (!isChromeVisible) binding.topBarWrapper.isVisible = false }
                .start()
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
        val eng = engine ?: return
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
        imm.showSoftInput(binding.searchEditText, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun exitSearchMode() {
        isSearchMode = false
        hideKeyboard()
        binding.searchEditText.text?.clear()
        clearSearchResults()
        binding.searchPillCard.isVisible = false
        binding.titlePillCard.isVisible = true
    }

    private fun clearSearchResults() {
        searchJob?.cancel()
        searchMatches = emptyList()
        activeMatchIndex = -1
        binding.searchProgress.isVisible = false
        binding.searchCounterText.isVisible = false
        binding.pdfReaderView.setSearchResults(emptyList(), null)
    }

    private fun scheduleSearch(query: String) {
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            clearSearchResults()
            return
        }
        val eng = engine ?: return
        searchJob = lifecycleScope.launch {
            delay(240L)
            binding.searchProgress.isVisible = true
            binding.searchCounterText.isVisible = false
            val found = mutableListOf<PdfSearchMatch>()
            var jumped = false
            for (page in 0..<eng.pageCount) {
                if (!isActive) return@launch
                val pageMatches = eng.searchPage(page, trimmed)
                if (pageMatches.isNotEmpty()) {
                    found += pageMatches
                    searchMatches = found.toList()
                    if (!jumped) {
                        val firstFromHere = found.indexOfFirst { it.pageIndex >= currentPageIndex }
                        activeMatchIndex = if (firstFromHere >= 0) firstFromHere else 0
                        jumped = true
                        binding.pdfReaderView.setSearchResults(
                            searchMatches,
                            searchMatches[activeMatchIndex]
                        )
                    } else {
                        binding.pdfReaderView.setSearchResults(
                            searchMatches,
                            searchMatches.getOrNull(activeMatchIndex)
                        )
                    }
                    updateSearchCounter()
                }
            }
            binding.searchProgress.isVisible = false
            searchMatches = found
            if (found.isEmpty()) {
                activeMatchIndex = -1
                binding.pdfReaderView.setSearchResults(emptyList(), null)
            }
            updateSearchCounter()
        }
    }

    private fun navigateSearchResult(delta: Int) {
        if (searchMatches.isEmpty()) return
        activeMatchIndex = (activeMatchIndex + delta + searchMatches.size) % searchMatches.size
        binding.pdfReaderView.setSearchResults(searchMatches, searchMatches[activeMatchIndex])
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

    private fun showPasswordDialog(source: LoadedPdfSource, isWrongPassword: Boolean) {
        val dlgBinding = PdfTextInputDialogBinding.inflate(layoutInflater)
        dlgBinding.inputLayout.hint = getString(R.string.pdf_viewer_password_hint)
        dlgBinding.inputLayout.endIconMode =
            com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
        dlgBinding.editText.inputType =
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        if (isWrongPassword) {
            dlgBinding.inputLayout.error = getString(R.string.pdf_viewer_password_wrong)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_password_title)
            .setView(dlgBinding.root)
            .setCancelable(false)
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // Never persist PDF passwords on disk.
                val pw = dlgBinding.editText.text?.toString().orEmpty()
                openDocumentWithPassword(source, pw)
            }
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        dlgBinding.editText.requestFocus()
    }

    private fun showGoToPageDialog() {
        val eng = engine ?: return
        val dlgBinding = PdfTextInputDialogBinding.inflate(layoutInflater)
        dlgBinding.inputLayout.hint = getString(
            R.string.pdf_viewer_go_to_page_hint_format,
            eng.pageCount
        )
        dlgBinding.editText.inputType = InputType.TYPE_CLASS_NUMBER
        dlgBinding.editText.setText((currentPageIndex + 1).toString())
        dlgBinding.editText.selectAll()

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_action_go_to_page)
            .setView(dlgBinding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()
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
                    binding.pdfReaderView.jumpToPage(input - 1, notifyUserScroll = true)
                }
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        dlgBinding.editText.requestFocus()
    }

    private fun showDisplayModeDialog() {
        val dlgBinding = PdfDisplayModeDialogBinding.inflate(layoutInflater)
        when (currentDisplayMode) {
            PdfDisplayMode.VERTICAL_CONTINUOUS -> dlgBinding.modeVerticalRadio.isChecked = true
            PdfDisplayMode.HORIZONTAL_PAGER -> dlgBinding.modeHorizontalRadio.isChecked = true
            PdfDisplayMode.DOUBLE_PAGE -> dlgBinding.modeDoubleRadio.isChecked = true
        }
        dlgBinding.coverPageCheckBox.isChecked = currentCoverPage
        dlgBinding.coverPageCheckBox.isEnabled = currentDisplayMode == PdfDisplayMode.DOUBLE_PAGE
        dlgBinding.displayModeGroup.setOnCheckedChangeListener { _, checkedId ->
            dlgBinding.coverPageCheckBox.isEnabled = checkedId == R.id.modeDoubleRadio
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_action_display_mode)
            .setView(dlgBinding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val newMode = when (dlgBinding.displayModeGroup.checkedRadioButtonId) {
                    R.id.modeHorizontalRadio -> PdfDisplayMode.HORIZONTAL_PAGER
                    R.id.modeDoubleRadio -> PdfDisplayMode.DOUBLE_PAGE
                    else -> PdfDisplayMode.VERTICAL_CONTINUOUS
                }
                val newCover = dlgBinding.coverPageCheckBox.isChecked
                currentDisplayMode = newMode
                currentCoverPage = newCover
                binding.pdfReaderView.setDisplayMode(newMode, newCover)
                persistReadingStateNow()
            }
            .show()
    }

    private fun showPropertiesDialog() {
        val eng = engine ?: return
        val src = loadedSource ?: return
        val pageSize = eng.getPageSizeSnapshot(currentPageIndex)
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

        MaterialAlertDialogBuilder(this)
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

    // region External actions (Share, Open with, Save as, Print)

    private fun sharePdf() {
        val uri = sourceUri ?: return
        val name = loadedSource?.displayName ?: "document.pdf"
        val sendIntent = Intent(Intent.ACTION_SEND)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TITLE, name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        sendIntent.clipData = ClipData.newUri(contentResolver, name, uri)
        startActivitySafe(Intent.createChooser(sendIntent, getString(R.string.share)))
    }

    private fun openWithExternalApp() {
        val uri = sourceUri ?: return
        val viewIntent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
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

    private fun copyPdfToUri(destUri: Uri) {
        val src = loadedSource ?: return
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val input = if (src.cachedFile != null && src.cachedFile.exists()) {
                        FileInputStream(src.cachedFile)
                    } else {
                        contentResolver.openInputStream(src.originalUri)
                    } ?: throw IllegalStateException("Cannot read PDF")
                    val output = contentResolver.openOutputStream(destUri)
                        ?: throw IllegalStateException("Cannot write destination file")
                    input.use { i -> output.use { o -> i.copyTo(o, 64 * 1024) } }
                }
                Toast.makeText(this@PdfViewerActivity, R.string.pdf_viewer_saved, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(
                    this@PdfViewerActivity,
                    e.localizedMessage ?: getString(R.string.pdf_viewer_save_failed),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun printPdf() {
        val src = loadedSource ?: return
        val eng = engine ?: return
        val printManager = getSystemService(Context.PRINT_SERVICE) as PrintManager
        val adapter = PdfFilePrintDocumentAdapter(
            context = this,
            documentName = src.displayName,
            pageCount = eng.pageCount,
            cachedFile = src.cachedFile,
            sourceUri = src.originalUri
        )
        printManager.print(src.displayName, adapter, null)
    }

    // endregion

    // region Persistence & utilities

    private fun scheduleSaveReadingState() {
        saveStateJob?.cancel()
        saveStateJob = lifecycleScope.launch {
            delay(400L)
            persistReadingStateNow()
        }
    }

    private fun persistReadingStateNow() {
        val key = stateKey ?: return
        if (engine == null) return
        val src = loadedSource
        val state = PdfReadingState(
            lastPageIndex = currentPageIndex,
            displayMode = currentDisplayMode,
            coverPage = currentCoverPage,
            displayName = src?.displayName?.takeIf { it.isNotBlank() }
                ?: intent?.getStringExtra(PdfViewerContract.EXTRA_DISPLAY_NAME),
            displayPath = src?.displayPath
                ?: intent?.getStringExtra(PdfViewerContract.EXTRA_DISPLAY_PATH),
            uriString = (src?.originalUri ?: sourceUri ?: intent?.data)?.toString(),
            fileSize = src?.fileSize
                ?: (intent?.getLongExtra(PdfViewerContract.EXTRA_FILE_SIZE, -1L) ?: -1L)
        )
        PdfReadingStateStore.save(this, key, state)
    }

    private fun triggerHaptic(constant: Int) {
        if (runtimeConfig.isHapticFeedbackEnabled) {
            binding.root.performHapticFeedback(constant)
        }
    }

    private fun startActivitySafe(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(
                this,
                e.localizedMessage ?: getString(R.string.pdf_viewer_no_app_found),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun resolveAttrColor(attr: Int, fallback: Int): Int {
        val tv = TypedValue()
        return if (theme.resolveAttribute(attr, tv, true)) tv.data else fallback
    }

    // endregion
}
