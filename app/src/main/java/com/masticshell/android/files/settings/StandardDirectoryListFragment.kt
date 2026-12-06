/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.settings

import android.graphics.drawable.NinePatchDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.h6ah4i.android.widget.advrecyclerview.animator.DraggableItemAnimator
import com.h6ah4i.android.widget.advrecyclerview.draggable.RecyclerViewDragDropManager
import com.h6ah4i.android.widget.advrecyclerview.utils.WrapperAdapterUtils
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.StandardDirectoryListFragmentBinding
import com.masticshell.android.files.navigation.StandardDirectoriesLiveData
import com.masticshell.android.files.navigation.StandardDirectory
import com.masticshell.android.files.ui.Md3ActionSheetDialog
import com.masticshell.android.files.ui.ScrollingViewOnApplyWindowInsetsListener
import com.masticshell.android.files.util.getDrawable
import com.masticshell.android.files.util.valueCompat

class StandardDirectoryListFragment : Fragment(), StandardDirectoryListAdapter.Listener {
    private lateinit var binding: StandardDirectoryListFragmentBinding
    private lateinit var adapter: StandardDirectoryListAdapter
    private lateinit var dragDropManager: RecyclerViewDragDropManager
    private lateinit var wrappedAdapter: RecyclerView.Adapter<*>

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = StandardDirectoryListFragmentBinding.inflate(inflater, container, false)
        .also { binding = it }
        .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)

        binding.recyclerView.layoutManager =
            LinearLayoutManager(activity, RecyclerView.VERTICAL, false)
        adapter = StandardDirectoryListAdapter(this)
        dragDropManager = RecyclerViewDragDropManager().apply {
            setDraggingItemShadowDrawable(
                getDrawable(
                    com.h6ah4i.android.materialshadowninepatch.R.drawable.ms9_composite_shadow_z2
                ) as NinePatchDrawable
            )
        }
        wrappedAdapter = dragDropManager.createWrappedAdapter(adapter)
        binding.recyclerView.adapter = wrappedAdapter
        binding.recyclerView.itemAnimator = DraggableItemAnimator()
        dragDropManager.attachRecyclerView(binding.recyclerView)
        binding.recyclerView.setOnApplyWindowInsetsListener(
            ScrollingViewOnApplyWindowInsetsListener(binding.recyclerView)
        )

        StandardDirectoriesLiveData.observe(viewLifecycleOwner) { list ->
            adapter.replace(list)
        }
    }

    override fun onPause() {
        super.onPause()
        dragDropManager.cancelDrag()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        dragDropManager.release()
        WrapperAdapterUtils.releaseAll(wrappedAdapter)
    }

    override fun toggleStandardDirectory(directory: StandardDirectory, enabled: Boolean) {
        val settingsList = Settings.STANDARD_DIRECTORY_SETTINGS.valueCompat.toMutableList()
        val index = settingsList.indexOfFirst { it.id == directory.key }
        if (index != -1) {
            settingsList[index] = settingsList[index].copy(isEnabled = enabled)
        } else {
            settingsList += directory.toSettings().copy(isEnabled = enabled)
        }
        Settings.STANDARD_DIRECTORY_SETTINGS.putValue(settingsList)
    }

    override fun moveStandardDirectory(fromPosition: Int, toPosition: Int) {
        val current = StandardDirectoriesLiveData.valueCompat.toMutableList()
        if (fromPosition !in current.indices || toPosition !in current.indices) return
        val moved = current.removeAt(fromPosition)
        current.add(toPosition, moved)
        Settings.STANDARD_DIRECTORY_ORDER.putValue(current.joinToString("|") { it.key })
    }

    override fun showReorderMenu(directory: StandardDirectory, position: Int, totalCount: Int) {
        Md3ActionSheetDialog.builder(requireContext())
            .title(directory.getTitle(requireContext()))
            .group {
                if (position > 0) {
                    action(
                        titleRes = R.string.settings_standard_directory_move_up,
                        iconRes = R.drawable.ic_pdf_arrow_up_24dp,
                        onClick = { moveStandardDirectory(position, position - 1) }
                    )
                }
                if (position < totalCount - 1) {
                    action(
                        titleRes = R.string.settings_standard_directory_move_down,
                        iconRes = R.drawable.download_icon_white_24dp,
                        onClick = { moveStandardDirectory(position, position + 1) }
                    )
                }
            }
            .show()
    }
}
