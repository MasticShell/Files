/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.trash

import android.os.Environment
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.TrashItemBinding
import com.masticshell.android.files.file.asFileSize
import com.masticshell.android.files.file.asMimeTypeOrNull
import com.masticshell.android.files.file.iconRes
import java.io.File

class TrashListAdapter(
    private val listener: Listener
) : ListAdapter<TrashEntry, TrashListAdapter.ViewHolder>(DIFF_CALLBACK) {

    var retentionDays: Int = 30
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = TrashItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val entry = getItem(position)
        val binding = holder.binding
        val context = binding.root.context

        binding.nameText.text = entry.displayName
        binding.originText.text = formatOrigin(entry.originalParent)

        val sizeText = entry.sizeBytes.asFileSize().formatHumanReadable(context)
        val daysLeft = entry.daysRemaining(retentionDays)
        val expiryText = when {
            daysLeft < 0 -> null
            daysLeft == 0 -> context.getString(R.string.trash_expires_today)
            else -> context.resources.getQuantityString(
                R.plurals.trash_days_left_format, daysLeft, daysLeft
            )
        }
        binding.metaText.text = if (expiryText != null) "$sizeText • $expiryText" else sizeText

        val iconRes = if (entry.isDirectory) {
            R.drawable.directory_icon_white_24dp
        } else {
            entry.mimeType.asMimeTypeOrNull()?.iconRes ?: R.drawable.file_icon_white_24dp
        }
        binding.iconImage.setImageResource(iconRes)
        binding.iconImage.isVisible = true
        binding.thumbnailImage.dispose()
        binding.thumbnailImage.setImageDrawable(null)
        val isPreviewableImage = !entry.isDirectory && entry.mimeType.startsWith("image/")
        if (isPreviewableImage) {
            val file = File(entry.trashPath)
            if (file.isFile) {
                binding.thumbnailImage.isVisible = true
                binding.thumbnailImage.load(file) {
                    crossfade(false)
                    size(128, 128)
                    listener(
                        onSuccess = { _, _ -> binding.iconImage.isVisible = false },
                        onError = { _, _ -> binding.thumbnailImage.isVisible = false }
                    )
                }
            } else {
                binding.thumbnailImage.isVisible = false
            }
        } else {
            binding.thumbnailImage.isVisible = false
        }

        binding.restoreButton.setOnClickListener { listener.onRestore(entry) }
        binding.deleteButton.setOnClickListener { listener.onDeleteForever(entry) }
        binding.card.setOnClickListener { listener.onItemClick(entry) }
    }

    private fun formatOrigin(parent: String): String {
        @Suppress("DEPRECATION")
        val primary = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        return when {
            parent == primary -> "/"
            parent.startsWith("$primary/") -> parent.removePrefix("$primary/")
            else -> parent
        }
    }

    class ViewHolder(val binding: TrashItemBinding) : RecyclerView.ViewHolder(binding.root)

    interface Listener {
        fun onRestore(entry: TrashEntry)
        fun onDeleteForever(entry: TrashEntry)
        fun onItemClick(entry: TrashEntry)
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<TrashEntry>() {
            override fun areItemsTheSame(oldItem: TrashEntry, newItem: TrashEntry): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: TrashEntry, newItem: TrashEntry): Boolean =
                oldItem == newItem
        }
    }
}
