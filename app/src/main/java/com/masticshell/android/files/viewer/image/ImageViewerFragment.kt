/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.image

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnPreDraw
import androidx.fragment.app.Fragment
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.widget.ViewPager2
import dev.chrisbanes.insetter.applySystemWindowInsetsToPadding
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.ImageViewerFragmentBinding
import com.masticshell.android.files.file.fileProviderUri
import com.masticshell.android.files.file.loadFileItem
import com.masticshell.android.files.filelist.toUserFriendlyString
import com.masticshell.android.files.provider.common.delete
import com.masticshell.android.files.trash.TrashManager
import com.masticshell.android.files.ui.DepthPageTransformer
import com.masticshell.android.files.ui.Md3ActionSheetDialog
import com.masticshell.android.files.util.ParcelableArgs
import com.masticshell.android.files.util.ParcelableListParceler
import com.masticshell.android.files.util.ParcelableState
import com.masticshell.android.files.util.args
import com.masticshell.android.files.util.createSendImageIntent
import com.masticshell.android.files.util.extraPath
import com.masticshell.android.files.util.extraPathList
import com.masticshell.android.files.util.finish
import com.masticshell.android.files.util.getState
import com.masticshell.android.files.util.mediumAnimTime
import com.masticshell.android.files.util.putState
import com.masticshell.android.files.util.showToast
import com.masticshell.android.files.util.startActivitySafe
import com.masticshell.android.files.util.withChooser
import me.zhanghai.android.systemuihelper.SystemUiHelper
import java.io.IOException

class ImageViewerFragment : Fragment(), ConfirmDeleteDialogFragment.Listener {
    private val args by args<Args>()
    private val argsPaths by lazy { args.intent.extraPathList }

    private lateinit var paths: MutableList<Path>

    private lateinit var binding: ImageViewerFragmentBinding

    private lateinit var systemUiHelper: SystemUiHelper

    private lateinit var adapter: ImageViewerAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        paths = (savedInstanceState?.getState<State>()?.paths ?: argsPaths).toMutableList()

        setHasOptionsMenu(true)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        ImageViewerFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        if (paths.isEmpty()) {
            // TODO: Show a toast.
            finish()
            return
        }

        val activity = activity as AppCompatActivity
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        // Our app bar will draw the status bar background.
        activity.window.statusBarColor = Color.TRANSPARENT
        binding.appBarLayout.applySystemWindowInsetsToPadding(left = true, top = true, right = true)
        systemUiHelper = SystemUiHelper(
            activity, SystemUiHelper.LEVEL_IMMERSIVE, SystemUiHelper.FLAG_IMMERSIVE_STICKY
        ) { visible: Boolean ->
            binding.appBarLayout.animate()
                .alpha(if (visible) 1f else 0f)
                .translationY(if (visible) 0f else -binding.appBarLayout.bottom.toFloat())
                .setDuration(mediumAnimTime.toLong())
                .setInterpolator(FastOutSlowInInterpolator())
                .start()
        }
        // This will set up window flags.
        systemUiHelper.show()
        adapter = ImageViewerAdapter(viewLifecycleOwner) { systemUiHelper.toggle() }.apply {
            replace(paths)
        }
        binding.viewPager.apply {
            // 1 is the default for the old androidx.viewpager.widget.ViewPager.
            offscreenPageLimit = 1
            adapter = this@ImageViewerFragment.adapter
            // ViewPager saves its position and will restore it later.
            setCurrentItem(args.position, false)
            setPageTransformer(DepthPageTransformer)
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    updateTitle()
                }
            })
        }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)

        if (paths.isEmpty()) {
            // We did finish the activity in onActivityCreated(), however we will still be called
            // here before the activity is actually finished.
            return
        }

        updateTitle()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putState(State(paths))
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        inflater.inflate(R.menu.image_viewer, menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_more_options -> {
                showMoreOptionsDialog()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun showMoreOptionsDialog() {
        val path = currentPath
        val sub = if (paths.size > 1) {
            getString(R.string.image_viewer_subtitle_format, binding.viewPager.currentItem + 1, paths.size)
        } else {
            null
        }
        Md3ActionSheetDialog.builder(requireContext())
            .title(path.fileName?.toString() ?: path.toUserFriendlyString())
            .subtitle(sub)
            .group {
                action(
                    titleRes = R.string.share,
                    iconRes = R.drawable.ic_pdf_share_24dp,
                    onClick = { share() }
                )
            }
            .group {
                action(
                    titleRes = R.string.delete,
                    iconRes = R.drawable.delete_icon_control_normal_24dp,
                    destructive = true,
                    onClick = { confirmDelete() }
                )
            }
            .show()
    }

    private fun confirmDelete() {
        ConfirmDeleteDialogFragment.show(currentPath, this)
    }

    override fun delete(path: Path) {
        val appCtx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                try {
                    if (TrashManager.canTrash(path)) {
                        val fileItem = runCatching { path.loadFileItem() }.getOrNull()
                        if (fileItem != null) {
                            val res = TrashManager.moveToTrash(appCtx, listOf(fileItem))
                            if (res.moved.isNotEmpty()) {
                                return@withContext Result.success(true)
                            }
                        }
                    }
                    path.delete()
                    Result.success(false)
                } catch (e: IOException) {
                    Result.failure(e)
                }
            }
            if (!isAdded || view == null) return@launch
            outcome.onFailure { e ->
                e.printStackTrace()
                showToast(R.string.file_delete_error_generic)
                return@launch
            }
            if (outcome.getOrNull() == true) {
                val displayName = path.fileName?.toString() ?: path.toUserFriendlyString()
                showToast(getString(R.string.trash_moved_single, displayName))
            }
            paths.removeAll(listOf(path))
            if (paths.isEmpty()) {
                finish()
                return@launch
            }
            adapter.replace(paths)
            // ViewPager only asynchronously sets current item to 0, which isn't a desirable behavior
            // for us and will make updateTitle() crash for index out of bounds.
            if (binding.viewPager.currentItem > paths.lastIndex) {
                binding.viewPager.currentItem = paths.lastIndex
            }
            updateTitle()
            // Work around blank screen due to ViewPager2.PageTransformer not being called (and thus the
            // next item keeps its 0 alpha) when we have offscreenPageLimit = 1.
            binding.viewPager.doOnPreDraw { binding.viewPager.requestTransform() }
        }
    }

    private fun updateTitle() {
        val path = currentPath
        requireActivity().title = path.fileName?.toString() ?: path.toUserFriendlyString()
        val size = paths.size
        binding.toolbar.subtitle = if (size > 1) {
            getString(
                R.string.image_viewer_subtitle_format, binding.viewPager.currentItem + 1, size
            )
        } else {
            null
        }
    }

    private fun share() {
        val path = currentPath
        val intent = path.fileProviderUri.createSendImageIntent()
            .apply { extraPath = path }
            .withChooser()
        startActivitySafe(intent)
    }

    private val currentPath: Path
        get() = paths[binding.viewPager.currentItem]

    @Parcelize
    class Args(val intent: Intent, val position: Int) : ParcelableArgs

    @Parcelize
    private class State(val paths: @WriteWith<ParcelableListParceler> List<Path>) : ParcelableState
}
