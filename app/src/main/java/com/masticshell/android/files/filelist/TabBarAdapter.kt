/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.content.Context
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.AttrRes
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.TabBarItemBinding
import com.masticshell.android.files.util.getColorByAttr

class TabBarAdapter(
    private val onSelectTab: (Int) -> Unit,
    private val onCloseTab: (Int) -> Unit
) : RecyclerView.Adapter<TabBarAdapter.ViewHolder>() {

    private var tabs: List<ExplorerTab> = emptyList()
    private var activeIndex: Int = 0

    fun submit(tabs: List<ExplorerTab>, activeIndex: Int) {
        this.tabs = tabs
        this.activeIndex = activeIndex
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = tabs.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = TabBarItemBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val tab = tabs[position]
        val isActive = position == activeIndex
        val b = holder.binding
        val context = b.root.context

        b.tabTitle.text = tab.title.ifBlank {
            when (tab.destination) {
                ExplorerDestination.HOME -> context.getString(R.string.home_title)
                ExplorerDestination.RECENTS -> context.getString(R.string.home_recents_title)
                ExplorerDestination.FAVORITES -> context.getString(R.string.favorites_title)
                ExplorerDestination.TRASH -> context.getString(R.string.trash_title)
                ExplorerDestination.DIRECTORY -> tab.trailData.currentPath.name
            }
        }

        val iconRes = when (tab.destination) {
            ExplorerDestination.HOME -> R.drawable.ic_home_24dp
            ExplorerDestination.RECENTS -> R.drawable.file_icon_white_24dp
            ExplorerDestination.FAVORITES -> R.drawable.ic_star_white_24dp
            ExplorerDestination.TRASH -> R.drawable.ic_trash_white_24dp
            ExplorerDestination.DIRECTORY -> R.drawable.directory_icon_white_24dp
        }
        b.tabIcon.setImageResource(iconRes)

        val bgColor = resolveAttrColor(
            context,
            if (isActive) {
                com.google.android.material.R.attr.colorSecondaryContainer
            } else {
                com.google.android.material.R.attr.colorSurfaceContainerHigh
            }
        )
        val fgColor = resolveAttrColor(
            context,
            if (isActive) {
                com.google.android.material.R.attr.colorOnSecondaryContainer
            } else {
                com.google.android.material.R.attr.colorOnSurfaceVariant
            }
        )
        b.tabCard.setCardBackgroundColor(bgColor)
        b.tabTitle.setTextColor(fgColor)
        b.tabIcon.imageTintList = ColorStateList.valueOf(fgColor)
        b.tabCloseButton.imageTintList = ColorStateList.valueOf(fgColor)

        val showClose = tabs.size > 1
        b.tabCloseButton.isVisible = showClose
        val endPadPx = ((if (showClose) 6f else 12f) * context.resources.displayMetrics.density).toInt()
        val inner = b.tabCard.getChildAt(0)
        inner.setPaddingRelative(inner.paddingStart, inner.paddingTop, endPadPx, inner.paddingBottom)

        b.tabCard.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onSelectTab(pos)
        }
        b.tabCloseButton.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onCloseTab(pos)
        }
    }

    class ViewHolder(val binding: TabBarItemBinding) : RecyclerView.ViewHolder(binding.root)

    companion object {
        private fun resolveAttrColor(context: Context, @AttrRes attr: Int): Int =
            context.getColorByAttr(attr)
    }
}
