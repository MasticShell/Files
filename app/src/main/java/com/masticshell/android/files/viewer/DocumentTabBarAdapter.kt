/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer

import android.content.Context
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.AttrRes
import androidx.annotation.DrawableRes
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.DocumentTabItemBinding

data class DocumentTabUiItem(
    val tabId: String,
    val title: String,
    @DrawableRes val iconRes: Int,
    val isActive: Boolean,
    val isModified: Boolean = false
)

/**
 * Shared MD3 pill tab-bar adapter modeled 1:1 on the File Explorer's TabBarAdapter.
 * Intentionally avoids referencing AppProvider or java8.nio.file.Path so it can be reused
 * identically in both the isolated :pdf_viewer process and the main-process Text Editor.
 */
class DocumentTabBarAdapter(
    private val floatingOverCanvas: Boolean,
    private val onSelectTab: (tabId: String) -> Unit,
    private val onCloseTab: (tabId: String) -> Unit,
    private val onLongClickTab: (tabId: String) -> Unit
) : ListAdapter<DocumentTabUiItem, DocumentTabBarAdapter.ViewHolder>(DIFF_CALLBACK) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = DocumentTabItemBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        val b = holder.binding
        val context = b.root.context
        val density = context.resources.displayMetrics.density

        val targetHeight = context.resources.getDimensionPixelSize(R.dimen.document_tab_item_height)
        val targetRadius = context.resources.getDimension(R.dimen.document_tab_item_corner_radius)
        val lp = b.tabCard.layoutParams
        if (lp != null && lp.height != targetHeight) {
            lp.height = targetHeight
            b.tabCard.layoutParams = lp
        }
        if (b.tabCard.radius != targetRadius) {
            b.tabCard.radius = targetRadius
        }

        b.tabTitle.text = if (item.isModified) "*${item.title}" else item.title
        b.tabIcon.setImageResource(item.iconRes)

        val bgColor = resolveAttrColor(
            context,
            if (item.isActive) {
                com.google.android.material.R.attr.colorSecondaryContainer
            } else {
                com.google.android.material.R.attr.colorSurfaceContainerHigh
            }
        )
        val fgColor = resolveAttrColor(
            context,
            if (item.isActive) {
                com.google.android.material.R.attr.colorOnSecondaryContainer
            } else {
                com.google.android.material.R.attr.colorOnSurfaceVariant
            }
        )

        b.tabCard.setCardBackgroundColor(bgColor)
        b.tabTitle.setTextColor(fgColor)
        b.tabIcon.imageTintList = ColorStateList.valueOf(fgColor)
        b.tabCloseButton.imageTintList = ColorStateList.valueOf(fgColor)

        if (floatingOverCanvas) {
            b.tabCard.cardElevation = (if (item.isActive) 3f else 2f) * density
            if (item.isActive) {
                b.tabCard.strokeWidth = 0
            } else {
                b.tabCard.strokeWidth = (1f * density).toInt().coerceAtLeast(1)
                b.tabCard.strokeColor = resolveAttrColor(
                    context,
                    com.google.android.material.R.attr.colorOutlineVariant
                )
            }
        } else {
            b.tabCard.cardElevation = 0f
            b.tabCard.strokeWidth = 0
        }

        b.tabCard.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onSelectTab(getItem(pos).tabId)
            }
        }
        b.tabCard.setOnLongClickListener { view ->
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLongClickTab(getItem(pos).tabId)
                true
            } else {
                false
            }
        }
        b.tabCloseButton.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onCloseTab(getItem(pos).tabId)
            }
        }
    }

    class ViewHolder(val binding: DocumentTabItemBinding) : RecyclerView.ViewHolder(binding.root)

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<DocumentTabUiItem>() {
            override fun areItemsTheSame(oldItem: DocumentTabUiItem, newItem: DocumentTabUiItem): Boolean =
                oldItem.tabId == newItem.tabId

            override fun areContentsTheSame(oldItem: DocumentTabUiItem, newItem: DocumentTabUiItem): Boolean =
                oldItem == newItem
        }

        private fun resolveAttrColor(context: Context, @AttrRes attr: Int): Int {
            val tv = TypedValue()
            return if (context.theme.resolveAttribute(attr, tv, true)) {
                if (tv.resourceId != 0) context.getColor(tv.resourceId) else tv.data
            } else {
                0xFF888888.toInt()
            }
        }
    }
}
