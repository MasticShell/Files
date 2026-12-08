/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java8.nio.file.Path
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.TextEditorFragmentBinding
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
import com.masticshell.android.files.util.isReady
import com.masticshell.android.files.util.showToast
import com.masticshell.android.files.util.viewModels
import java.nio.charset.Charset

class TextEditorFragment : Fragment(), ConfirmReloadDialogFragment.Listener,
    ConfirmCloseDialogFragment.Listener {
    private val args by args<Args>()
    private val initialArgsFile: Path? by lazy {
        runCatching { args.intent.extraPath }.getOrNull()
    }
    private val isNewDocument: Boolean by lazy {
        runCatching {
            args.intent.getBooleanExtra(TextEditorContract.EXTRA_NEW_DOCUMENT, false)
        }.getOrDefault(false)
    }
    private val returnToFilesIfTaskRoot: Boolean by lazy {
        runCatching {
            args.intent.getBooleanExtra(TextEditorContract.EXTRA_RETURN_TO_FILES, false)
        }.getOrDefault(false)
    }
    private val returnToEditorHubIfTaskRoot: Boolean by lazy {
        runCatching {
            args.intent.getBooleanExtra(TextEditorContract.EXTRA_RETURN_TO_EDITOR_HUB, false)
        }.getOrDefault(false)
    }

    private lateinit var binding: TextEditorFragmentBinding

    private lateinit var menuBinding: MenuBinding

    private val viewModel by viewModels { { TextEditorViewModel(initialArgsFile) } }

    private val onBackPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            handleNavigateBack()
        }
    }

    private val saveAsWithFilesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            viewModel.pendingCloseAfterSave = false
            return@registerForActivityResult
        }
        val data = result.data
        val targetPath = data?.extraPath ?: data?.data?.let { Intent().setData(it).extraPath }
        if (targetPath == null) {
            viewModel.pendingCloseAfterSave = false
            showToast(R.string.text_editor_launcher_create_failed)
            return@registerForActivityResult
        }
        writeToPath(targetPath)
    }

    private val fallbackSaveAsLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri == null) {
            viewModel.pendingCloseAfterSave = false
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
        if (targetPath == null) {
            viewModel.pendingCloseAfterSave = false
            showToast(R.string.text_editor_launcher_create_failed)
            return@registerForActivityResult
        }
        writeToPath(targetPath)
    }

    private var isSettingText = false
    private var pendingCursorScroll = false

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

        if (initialArgsFile == null && !isNewDocument) {
            // TODO: Show a toast.
            requireActivity().finish()
            return
        }

        val activity = requireActivity() as AppCompatActivity
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { handleNavigateBack() }

        updateTitle()
        updateFormatBadge()
        binding.formatBadgeCard.setOnClickListener { showEncodingDialog() }
        recordRecentFileIfLocal()

        activity.onBackPressedDispatcher.addCallback(viewLifecycleOwner, onBackPressedCallback)
        updateBackPressedCallbackEnabled()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.file.collect { onFileChanged() } }
                launch { viewModel.encoding.collect { onEncodingChanged(it) } }
                launch { viewModel.textState.collect { onTextStateChanged(it) } }
                launch { viewModel.isTextChanged.collect { onIsTextChangedChanged(it) } }
                launch { viewModel.writeFileState.collect { onWriteFileStateChanged(it) } }
            }
        }

        // TODO: Move reload-prevent here so that we can also handle save-as, etc. Or maybe just get
        //  rid of the mPathLiveData in TextEditorViewModel.
        ThemedFastScroller.create(binding.scrollView)
        // Manually save and restore state in view model to avoid TransactionTooLargeException.
        binding.textEdit.isSaveEnabled = false
        val textEditSavedState = viewModel.removeEditTextSavedState()
        if (textEditSavedState != null) {
            binding.textEdit.onRestoreInstanceState(textEditSavedState)
        }
        binding.textEdit.doAfterTextChanged {
            if (isSettingText) {
                return@doAfterTextChanged
            }
            // Might happen if the animation is running and user is quick enough.
            if (viewModel.textState.value !is DataState.Success) {
                return@doAfterTextChanged
            }
            viewModel.isTextChanged.value = true
            // Automatically scroll back to the active editing cursor whenever the user types or
            // edits via keyboard (even if they scrolled elsewhere in the file first).
            if (binding.textEdit.hasFocus()) {
                scheduleCursorScrollIntoView()
            }
        }
        binding.textEdit.onSelectionChangedListener = { _, _ ->
            if (!isSettingText &&
                viewModel.textState.value is DataState.Success &&
                binding.textEdit.hasFocus()
            ) {
                scheduleCursorScrollIntoView()
            }
        }

        if (savedInstanceState == null && viewModel.file.value == null) {
            binding.textEdit.post {
                if (!isAdded || this.view == null) return@post
                binding.textEdit.requestFocus()
                showKeyboard()
            }
        }

        // TODO: Request storage permission if not granted.
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        if (this::binding.isInitialized) {
            viewModel.setEditTextSavedState(binding.textEdit.onSaveInstanceState())
        }
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        menuBinding = MenuBinding.inflate(menu, inflater)
    }

    override fun onPrepareOptionsMenu(menu: Menu) {
        super.onPrepareOptionsMenu(menu)

        updateSaveMenuItem()
        updateEncodingMenuItems()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_save -> {
                save()
                true
            }
            R.id.action_more_options -> {
                showMoreOptionsDialog()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun showMoreOptionsDialog() {
        val currentFile = viewModel.file.value
        val currentCharset = viewModel.encoding.value
        Md3ActionSheetDialog.builder(requireContext())
            .title(currentFile?.fileName?.toString() ?: getString(R.string.text_editor_untitled))
            .group {
                action(
                    titleRes = R.string.text_editor_save_as,
                    iconRes = R.drawable.save_icon_control_normal_24dp,
                    enabled = viewModel.writeFileState.value.isReady,
                    onClick = { launchSaveAs(closeAfterSave = false) }
                )
                if (currentFile != null) {
                    action(
                        titleRes = R.string.reload,
                        iconRes = R.drawable.reset_icon_white_24dp,
                        onClick = { onReload() }
                    )
                }
                action(
                    titleRes = R.string.text_editor_encoding,
                    subtitle = currentCharset.displayName(),
                    iconRes = R.drawable.text_file_icon_white_24dp,
                    showChevron = true,
                    onClick = { showEncodingDialog() }
                )
            }
            .show()
    }

    private fun showEncodingDialog() {
        val currentName = viewModel.encoding.value.name()
        val charsets = Charset.availableCharsets().entries.toList()
        Md3ActionSheetDialog.builder(requireContext())
            .title(R.string.text_editor_encoding)
            .subtitle(viewModel.encoding.value.displayName())
            .group(scrollToChecked = true) {
                for ((charsetName, charset) in charsets) {
                    radio(
                        title = charset.displayName(),
                        checked = charsetName == currentName,
                        dismissOnSelect = true,
                        onSelect = { viewModel.encoding.value = Charset.forName(charsetName) }
                    )
                }
            }
            .show()
    }

    fun handleNavigateBack() {
        hideKeyboard()
        if (viewModel.isTextChanged.value) {
            ConfirmCloseDialogFragment.show(this)
            return
        }
        finish()
    }

    private fun shouldRestoreCallerTaskOnFinish(): Boolean {
        val activity = activity ?: return false
        return activity.isTaskRoot && (returnToFilesIfTaskRoot || returnToEditorHubIfTaskRoot)
    }

    private fun updateBackPressedCallbackEnabled() {
        onBackPressedCallback.isEnabled =
            viewModel.isTextChanged.value || shouldRestoreCallerTaskOnFinish()
    }

    override fun saveAndClose() {
        val currentFile = viewModel.file.value
        if (currentFile != null) {
            viewModel.pendingCloseAfterSave = true
            writeToPath(currentFile)
        } else {
            launchSaveAs(closeAfterSave = true)
        }
    }

    override fun finish() {
        hideKeyboard()
        val activity = requireActivity()
        if (activity.isTaskRoot) {
            when {
                returnToEditorHubIfTaskRoot -> {
                    startActivity(
                        Intent(activity, TextEditorLauncherActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                returnToFilesIfTaskRoot -> {
                    startActivity(
                        Intent(activity, FileListActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
        activity.finish()
    }

    private fun showKeyboard() {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE)
            as? InputMethodManager ?: return
        @Suppress("DEPRECATION")
        imm.showSoftInput(binding.textEdit, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        if (!this::binding.isInitialized) return
        val imm = context?.getSystemService(Context.INPUT_METHOD_SERVICE)
            as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(binding.textEdit.windowToken, 0)
    }

    private fun onFileChanged() {
        updateTitle()
        updateFormatBadge()
    }

    private fun onEncodingChanged(encoding: Charset) {
        updateEncodingMenuItems()
    }

    private fun updateEncodingMenuItems() {
        // Encoding selection is rendered dynamically inside Md3ActionSheetDialog.
    }

    private fun onTextStateChanged(state: DataState<String>) {
        updateTitle()
        when (state) {
            is DataState.Loading -> {
                binding.progress.fadeInUnsafe()
                binding.errorText.fadeOutUnsafe()
                binding.textEdit.fadeOutUnsafe()
            }
            is DataState.Success -> {
                binding.progress.fadeOutUnsafe()
                binding.errorText.fadeOutUnsafe()
                binding.textEdit.fadeInUnsafe()
                if (!viewModel.isTextChanged.value) {
                    setText(state.data)
                }
            }
            is DataState.Error -> {
                state.throwable.printStackTrace()
                binding.progress.fadeOutUnsafe()
                binding.errorText.fadeInUnsafe()
                binding.errorText.text = state.throwable.toString()
                binding.textEdit.fadeOutUnsafe()
            }
        }
    }

    private fun setText(text: String?) {
        // This is also called after saving because we'll be updating our state of the unchanged
        // text, but we don't want to call TextView.setText() again which resets things like cursor
        // position.
        if (binding.textEdit.text.toString() != text) {
            isSettingText = true
            binding.textEdit.setText(text)
            isSettingText = false
        }
        viewModel.isTextChanged.value = false
    }

    private fun onIsTextChangedChanged(changed: Boolean) {
        updateBackPressedCallbackEnabled()
        updateTitle()
    }

    private fun updateFormatBadge() {
        val currentFile = viewModel.file.value
        val fileName = currentFile?.fileName?.toString()
        val mimeFallback = when {
            fileName == null -> "text/plain"
            currentFile == initialArgsFile -> args.intent.type
            else -> null
        }
        val label = TextFileFormatHelper.resolveBadgeLabel(
            fileName = fileName,
            mimeType = mimeFallback
        )
        binding.formatBadgeText.text = label
        binding.formatBadgeCard.isVisible = label.isNotEmpty()
    }

    private fun recordRecentFileIfLocal() {
        val currentFile = viewModel.file.value ?: return
        if (!currentFile.isLinuxPath) return
        val localFile = java.io.File(currentFile.toString())
        TextEditorContract.recordRecentFileAsync(
            context = requireContext(),
            path = localFile.absolutePath,
            displayName = currentFile.fileName?.toString() ?: localFile.name,
            sizeBytes = if (localFile.isFile) localFile.length() else -1L
        )
    }

    private fun scheduleCursorScrollIntoView() {
        if (pendingCursorScroll) return
        pendingCursorScroll = true
        val edit = binding.textEdit
        val scroll = binding.scrollView
        if (edit.isLayoutRequested || scroll.isLayoutRequested) {
            scroll.doOnNextLayout {
                pendingCursorScroll = false
                scrollCursorIntoView()
            }
        } else {
            edit.post {
                pendingCursorScroll = false
                scrollCursorIntoView()
            }
        }
    }

    private fun scrollCursorIntoView() {
        if (!isAdded || view == null) return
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

        // Compute true unobstructed viewport above IME and system bars using window coordinates
        // (avoids double-subtracting IME height when CoordinatorScrollingFrameLayout applies bottom padding).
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

    private fun updateTitle() {
        val fileName = viewModel.file.value?.fileName?.toString()
            ?: getString(R.string.text_editor_untitled)
        val changed = viewModel.isTextChanged.value
        requireActivity().title = getString(
            if (changed) {
                R.string.text_editor_title_changed_format
            } else {
                R.string.text_editor_title_format
            }, fileName
        )
    }

    private fun onReload() {
        if (viewModel.file.value == null) return
        if (viewModel.isTextChanged.value) {
            ConfirmReloadDialogFragment.show(this)
        } else {
            reload()
        }
    }

    override fun reload() {
        if (viewModel.file.value == null) return
        viewModel.isTextChanged.value = false
        viewModel.reload()
    }

    private fun save() {
        val currentFile = viewModel.file.value
        if (currentFile != null) {
            viewModel.pendingCloseAfterSave = false
            writeToPath(currentFile)
        } else {
            launchSaveAs(closeAfterSave = false)
        }
    }

    private fun launchSaveAs(closeAfterSave: Boolean) {
        if (!viewModel.writeFileState.value.isReady) {
            return
        }
        viewModel.pendingCloseAfterSave = closeAfterSave
        val suggestedName = viewModel.file.value?.fileName?.toString()
            ?.takeIf { it.isNotBlank() } ?: "note.txt"
        val mime = args.intent.type?.takeIf { it.isNotBlank() && it != "*/*" } ?: "text/plain"
        val intent = FileListActivity.createPickCreateDocumentIntent(mime, suggestedName)
        try {
            saveAsWithFilesLauncher.launch(intent)
        } catch (_: Exception) {
            fallbackSaveAsLauncher.launch(suggestedName)
        }
    }

    private fun writeToPath(targetPath: Path) {
        val text = binding.textEdit.text.toString()
        viewModel.writeFile(targetPath, text, requireContext())
    }

    private fun onWriteFileStateChanged(state: ActionState<Pair<Path, String>, Unit>) {
        when (state) {
            is ActionState.Ready, is ActionState.Running -> updateSaveMenuItem()
            is ActionState.Success -> {
                showToast(R.string.text_editor_save_success)
                updateTitle()
                updateFormatBadge()
                recordRecentFileIfLocal()
                val stillMatchesSavedText =
                    binding.textEdit.text.toString() == state.argument.second
                val shouldClose = viewModel.pendingCloseAfterSave && stillMatchesSavedText
                viewModel.pendingCloseAfterSave = false
                viewModel.finishWritingFile()
                if (stillMatchesSavedText) {
                    viewModel.isTextChanged.value = false
                }
                if (shouldClose) {
                    finish()
                }
            }
            // The error will be toasted by service so we should never show it in UI.
            is ActionState.Error -> {
                viewModel.pendingCloseAfterSave = false
                viewModel.finishWritingFile()
            }
        }
    }

    private fun updateSaveMenuItem() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        menuBinding.saveItem.isEnabled = viewModel.writeFileState.value.isReady
    }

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
}
