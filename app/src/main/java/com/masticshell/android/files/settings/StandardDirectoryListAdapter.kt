/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.settings

import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.CompoundButton
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.h6ah4i.android.widget.advrecyclerview.draggable.DraggableItemAdapter
import com.h6ah4i.android.widget.advrecyclerview.draggable.ItemDraggableRange
import com.h6ah4i.android.widget.advrecyclerview.utils.AbstractDraggableItemViewHolder
import com.masticshell.android.files.compat.foregroundCompat
import com.masticshell.android.files.compat.isTransformedTouchPointInViewCompat
import com.masticshell.android.files.databinding.StandardDirectoryItemBinding
import com.masticshell.android.files.navigation.StandardDirectory
import com.masticshell.android.files.navigation.getExternalStorageDirectory
import com.masticshell.android.files.ui.SimpleAdapter
import com.masticshell.android.files.util.isMaterial3Theme
import com.masticshell.android.files.util.layoutInflater

class StandardDirectoryListAdapter(
    private val listener: Listener
) : SimpleAdapter<StandardDirectory, StandardDirectoryListAdapter.ViewHolder>(),
    DraggableItemAdapter<StandardDirectoryListAdapter.ViewHolder> {

    override val hasStableIds: Boolean
        get() = true

    override fun getItemId(position: Int): Long = getItem(position).id

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val ctx = parent.context
        val binding = StandardDirectoryItemBinding.inflate(ctx.layoutInflater, parent, false)
        val switchView: CompoundButton = if (ctx.isMaterial3Theme) {
            MaterialSwitch(ctx)
        } else {
            SwitchCompat(ctx)
        }.apply {
            background = null
            isClickable = false
            isFocusable = false
        }
        binding.switchContainer.addView(switchView)
        return ViewHolder(binding, switchView)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val dir = getItem(position)
        val b = holder.binding
        val ctx = b.root.context
        b.root.foregroundCompat?.mutate()?.setVisible(!holder.dragState.isActive, false)
        b.iconImage.setImageResource(dir.iconRes)
        b.nameText.text = dir.getTitle(ctx)
        b.pathText.text = getExternalStorageDirectory(dir.relativePath)
        holder.switchView.isChecked = dir.isEnabled
        b.root.setOnClickListener {
            listener.toggleStandardDirectory(dir, !dir.isEnabled)
        }
        b.root.setOnLongClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos >= 0) {
                listener.showReorderMenu(dir, pos, itemCount)
                true
            } else {
                false
            }
        }
        // D-pad support for Android TV on the drag handle.
        b.dragHandleView.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val pos = holder.bindingAdapterPosition
            if (pos < 0) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    listener.showReorderMenu(dir, pos, itemCount)
                    true
                }
                else -> false
            }
        }
    }

    override fun onCheckCanStartDrag(holder: ViewHolder, position: Int, x: Int, y: Int): Boolean =
        (holder.binding.root as ViewGroup).isTransformedTouchPointInViewCompat(
            x.toFloat(), y.toFloat(), holder.binding.dragHandleView, null
        )

    override fun onGetItemDraggableRange(holder: ViewHolder, position: Int): ItemDraggableRange? =
        null

    override fun onCheckCanDrop(draggingPosition: Int, dropPosition: Int): Boolean = true

    override fun onItemDragStarted(position: Int) {
        notifyDataSetChanged()
    }

    override fun onItemDragFinished(fromPosition: Int, toPosition: Int, result: Boolean) {
        notifyDataSetChanged()
    }

    override fun onMoveItem(fromPosition: Int, toPosition: Int) {
        if (fromPosition == toPosition) return
        listener.moveStandardDirectory(fromPosition, toPosition)
    }

    class ViewHolder(
        val binding: StandardDirectoryItemBinding,
        val switchView: CompoundButton
    ) : AbstractDraggableItemViewHolder(binding.root)

    interface Listener {
        fun toggleStandardDirectory(directory: StandardDirectory, enabled: Boolean)
        fun moveStandardDirectory(fromPosition: Int, toPosition: Int)
        fun showReorderMenu(directory: StandardDirectory, position: Int, totalCount: Int)
    }
}
