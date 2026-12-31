/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.view.LayoutInflater
import android.view.Menu
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.TabBarItemBinding
import com.masticshell.android.files.databinding.TabBarItemDesktopBinding
import com.masticshell.android.files.ui.ChromeTabItemView
import com.masticshell.android.files.util.getColorByAttr
import kotlin.math.roundToInt

class TabBarAdapter(
    private val isDesktopStyle: Boolean = false,
    private val isPhoneDualCompactStyle: Boolean = false,
    private val onSelectTab: (Int) -> Unit,
    private val onActiveTabClicked: ((View) -> Unit)? = null,
    private val onCloseTab: (Int) -> Unit,
    private val onDuplicateTab: ((Int) -> Unit)? = null,
    private val onCloseOtherTabs: ((Int) -> Unit)? = null,
    private val onDesktopTabHoverChanged: ((Int, Boolean) -> Unit)? = null,
    @ColorInt private var desktopInactiveHoverColor: Int = Color.TRANSPARENT
) : ListAdapter<TabBarAdapter.TabRowModel, TabBarAdapter.ViewHolder>(DIFF_CALLBACK) {

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        holder.isContainerHovered = false
        holder.isCloseButtonHovered = false
        holder.ignoringNonPrimaryDown = false
        holder.tabContainer.isActivated = false
        holder.tabContainer.isPressed = false
        holder.tabContainer.jumpDrawablesToCurrentState()
    }

    data class TabRowModel(
        val id: Long,
        val destination: ExplorerDestination,
        val title: String,
        val fallbackName: String,
        val isActive: Boolean,
        val totalCount: Int
    )

    init {
        setHasStableIds(true)
    }

    fun submit(
        tabs: List<ExplorerTab>,
        activeIndex: Int,
        commitCallback: (() -> Unit)? = null
    ) {
        val models = tabs.mapIndexed { index, tab ->
            TabRowModel(
                id = tab.id,
                destination = tab.destination,
                title = tab.title,
                fallbackName = tab.trailData.currentPath.name,
                isActive = index == activeIndex,
                totalCount = tabs.size
            )
        }
        submitList(models, commitCallback)
    }

    override fun getItemId(position: Int): Long = getItem(position).id

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val holder = if (isDesktopStyle) {
            val b = TabBarItemDesktopBinding.inflate(inflater, parent, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                b.tabCloseButton.defaultFocusHighlightEnabled = false
            }
            ViewHolder(
                rootView = b.root,
                cardView = null,
                tabContainer = b.tabCard,
                tabIcon = b.tabIcon,
                tabTitle = b.tabTitle,
                tabCloseButton = b.tabCloseButton
            )
        } else {
            val b = TabBarItemBinding.inflate(inflater, parent, false)
            if (isPhoneDualCompactStyle) {
                val d = parent.context.resources.displayMetrics.density
                b.tabCard.layoutParams = (b.tabCard.layoutParams as ViewGroup.MarginLayoutParams).apply {
                    height = (28f * d).roundToInt()
                    marginEnd = (4f * d).roundToInt()
                    topMargin = (2f * d).roundToInt()
                    bottomMargin = (2f * d).roundToInt()
                }
                b.tabCard.radius = 14f * d
                b.tabIcon.layoutParams = b.tabIcon.layoutParams.apply {
                    width = (14f * d).roundToInt()
                    height = (14f * d).roundToInt()
                }
                b.tabTitle.textSize = 11.5f
                b.tabTitle.maxWidth = (118f * d).roundToInt()
                b.tabCloseButton.layoutParams = b.tabCloseButton.layoutParams.apply {
                    width = (20f * d).roundToInt()
                    height = (20f * d).roundToInt()
                }
                (b.tabCard.getChildAt(0))?.setPaddingRelative((8f * d).roundToInt(), 0, (6f * d).roundToInt(), 0)
            }
            ViewHolder(
                rootView = b.root,
                cardView = b.tabCard,
                tabContainer = b.tabCard,
                tabIcon = b.tabIcon,
                tabTitle = b.tabTitle,
                tabCloseButton = b.tabCloseButton
            )
        }

        holder.tabContainer.setOnClickListener { v ->
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                if (isPhoneDualCompactStyle && pos in currentList.indices && currentList[pos].isActive && onActiveTabClicked != null) {
                    onActiveTabClicked.invoke(v)
                } else {
                    onSelectTab(pos)
                }
            }
        }
        holder.tabCloseButton.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onCloseTab(pos)
        }

        if (isDesktopStyle) {
            holder.tabContainer.setOnHoverListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> {
                        holder.isContainerHovered = true
                        dispatchHover(holder)
                    }
                    MotionEvent.ACTION_HOVER_EXIT -> {
                        holder.isContainerHovered = false
                        dispatchHover(holder)
                    }
                }
                false
            }
            holder.tabCloseButton.setOnHoverListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> {
                        holder.isCloseButtonHovered = true
                        dispatchHover(holder)
                    }
                    MotionEvent.ACTION_HOVER_EXIT -> {
                        holder.isCloseButtonHovered = false
                        dispatchHover(holder)
                    }
                }
                false
            }
            holder.tabContainer.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val nonPrimary = (event.buttonState and NON_PRIMARY_BUTTON_MASK) != 0
                        holder.ignoringNonPrimaryDown = nonPrimary
                        nonPrimary
                    }
                    MotionEvent.ACTION_MOVE -> holder.ignoringNonPrimaryDown
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val consumed = holder.ignoringNonPrimaryDown
                        holder.ignoringNonPrimaryDown = false
                        consumed
                    }
                    else -> false
                }
            }
            holder.tabContainer.setOnGenericMotionListener { v, event ->
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnGenericMotionListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_BUTTON_PRESS -> {
                        when (event.actionButton) {
                            MotionEvent.BUTTON_TERTIARY -> {
                                if (currentList.size > 1) onCloseTab(pos)
                                true
                            }
                            MotionEvent.BUTTON_SECONDARY -> {
                                showTabContextMenu(holder, v, pos)
                                true
                            }
                            else -> false
                        }
                    }
                    MotionEvent.ACTION_BUTTON_RELEASE -> {
                        event.actionButton == MotionEvent.BUTTON_TERTIARY ||
                            event.actionButton == MotionEvent.BUTTON_SECONDARY
                    }
                    else -> false
                }
            }
            holder.tabContainer.setOnContextClickListener { v ->
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) showTabContextMenu(holder, v, pos)
                true
            }
            holder.tabContainer.setOnLongClickListener { v ->
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) showTabContextMenu(holder, v, pos)
                true
            }
        }

        return holder
    }

    private fun dispatchHover(holder: ViewHolder) {
        val pos = holder.bindingAdapterPosition
        val anyHovered = holder.isContainerHovered || holder.isCloseButtonHovered
        if (pos != RecyclerView.NO_POSITION) {
            val isActiveNow = pos in currentList.indices && currentList[pos].isActive
            holder.tabContainer.isActivated = anyHovered && !isActiveNow
            onDesktopTabHoverChanged?.invoke(pos, anyHovered)
        } else {
            holder.tabContainer.isActivated = false
        }
    }

    private fun clearHoverAndPressedState(holder: ViewHolder, fallbackPosition: Int) {
        holder.isContainerHovered = false
        holder.isCloseButtonHovered = false
        holder.tabContainer.isActivated = false
        holder.tabContainer.isPressed = false
        val pos = holder.bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }
            ?: fallbackPosition
        if (pos != RecyclerView.NO_POSITION) {
            onDesktopTabHoverChanged?.invoke(pos, false)
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val row = getItem(position)
        val context = holder.rootView.context

        holder.tabTitle.text = row.title.ifBlank {
            when (row.destination) {
                ExplorerDestination.HOME -> context.getString(R.string.home_title)
                ExplorerDestination.RECENTS -> context.getString(R.string.home_recents_title)
                ExplorerDestination.FAVORITES -> context.getString(R.string.favorites_title)
                ExplorerDestination.TRASH -> context.getString(R.string.trash_title)
                ExplorerDestination.DIRECTORY -> row.fallbackName
            }
        }

        val iconRes = when (row.destination) {
            ExplorerDestination.HOME -> R.drawable.ic_home_24dp
            ExplorerDestination.RECENTS -> R.drawable.file_icon_white_24dp
            ExplorerDestination.FAVORITES -> R.drawable.ic_star_white_24dp
            ExplorerDestination.TRASH -> R.drawable.ic_trash_white_24dp
            ExplorerDestination.DIRECTORY -> R.drawable.directory_icon_white_24dp
        }
        holder.tabIcon.setImageResource(iconRes)

        if (isDesktopStyle) {
            val fgColor = resolveAttrColor(
                context,
                if (row.isActive) android.R.attr.textColorPrimary
                else com.google.android.material.R.attr.colorOnSurfaceVariant
            )
            val iconColor = resolveAttrColor(
                context,
                if (row.isActive) androidx.appcompat.R.attr.colorPrimary
                else com.google.android.material.R.attr.colorOnSurfaceVariant
            )
            if (holder.boundDesktopActive != row.isActive || holder.tabContainer.background == null) {
                holder.boundDesktopActive = row.isActive
                // Clear transient pressed state before swapping RippleDrawable so a quick tap
                // (< 64ms UnsetPressedState window) never triggers a second centered flash.
                holder.tabContainer.isPressed = false
                holder.tabContainer.background = if (row.isActive) {
                    createActiveTabRippleDrawable(context)
                } else {
                    createInactiveTabRippleDrawable(context)
                }
                holder.tabContainer.jumpDrawablesToCurrentState()
            }
            holder.tabTitle.setTextColor(fgColor)
            holder.tabIcon.imageTintList = ColorStateList.valueOf(iconColor)
            holder.tabCloseButton.imageTintList = ColorStateList.valueOf(fgColor)
            val showClose = row.totalCount > 1
            holder.tabCloseButton.isVisible = showClose
            val endPadPx = ((if (showClose) 6f else 11f) * context.resources.displayMetrics.density).roundToInt()
            holder.tabContainer.setPaddingRelative(
                holder.tabContainer.paddingStart,
                holder.tabContainer.paddingTop,
                endPadPx,
                holder.tabContainer.paddingBottom
            )
            holder.isContainerHovered = false
            holder.isCloseButtonHovered = false
            holder.tabContainer.isActivated = false
        } else {
            val activeBgAttr = com.google.android.material.R.attr.colorPrimaryContainer
            val activeFgAttr = com.google.android.material.R.attr.colorOnPrimaryContainer
            val bgColor = resolveAttrColor(
                context,
                if (row.isActive) activeBgAttr
                else com.google.android.material.R.attr.colorSurfaceContainerHigh
            )
            val fgColor = resolveAttrColor(
                context,
                if (row.isActive) activeFgAttr
                else com.google.android.material.R.attr.colorOnSurfaceVariant
            )
            holder.cardView?.setCardBackgroundColor(bgColor)
            holder.tabTitle.setTextColor(fgColor)
            holder.tabIcon.imageTintList = ColorStateList.valueOf(fgColor)
            holder.tabCloseButton.imageTintList = ColorStateList.valueOf(fgColor)
            val showClose = row.totalCount > 1
            holder.tabCloseButton.isVisible = showClose
            val endPadPx = ((if (showClose) (if (isPhoneDualCompactStyle) 4f else 6f) else (if (isPhoneDualCompactStyle) 9f else 12f)) * context.resources.displayMetrics.density).roundToInt()
            val inner = holder.cardView?.getChildAt(0)
            inner?.setPaddingRelative(inner.paddingStart, inner.paddingTop, endPadPx, inner.paddingBottom)
        }
    }

    private fun showTabContextMenu(holder: ViewHolder, anchor: View, position: Int) {
        val popup = PopupMenu(anchor.context, anchor)
        if (onDuplicateTab != null) {
            popup.menu.add(Menu.NONE, MENU_DUPLICATE, 0, R.string.desktop_tab_duplicate)
        }
        if (currentList.size > 1) {
            popup.menu.add(Menu.NONE, MENU_CLOSE, 1, R.string.desktop_tab_close)
            if (onCloseOtherTabs != null) {
                popup.menu.add(Menu.NONE, MENU_CLOSE_OTHERS, 2, R.string.desktop_tab_close_others)
            }
        }
        if (popup.menu.size() == 0) return
        clearHoverAndPressedState(holder, position)
        popup.setOnDismissListener {
            clearHoverAndPressedState(holder, position)
        }
        popup.setOnMenuItemClickListener { item ->
            val currentPos = holder.bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }
                ?: position
            when (item.itemId) {
                MENU_DUPLICATE -> {
                    onDuplicateTab?.invoke(currentPos)
                    true
                }
                MENU_CLOSE -> {
                    onCloseTab(currentPos)
                    true
                }
                MENU_CLOSE_OTHERS -> {
                    onCloseOtherTabs?.invoke(currentPos)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun createActiveTabRippleDrawable(context: Context): Drawable {
        val d = context.resources.displayMetrics.density
        val r = ChromeTabItemView.PILL_CORNER_RADIUS_DP * d
        val insetH = (ChromeTabItemView.PILL_INSET_H_DP * d).roundToInt()
        val insetTop = (ChromeTabItemView.PILL_INSET_TOP_DP * d).roundToInt()
        val insetBottom = (ChromeTabItemView.PILL_INSET_BOTTOM_DP * d).roundToInt()
        val rippleColor = ColorStateList.valueOf(
            resolveAttrColor(context, androidx.appcompat.R.attr.colorControlHighlight)
        )
        // Set cornerRadius BEFORE translucent mask color (alpha 254) to prevent AOSP API 23-28
        // from classifying the mask as PixelFormat.OPAQUE (MASK_NONE rectangular fallback).
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(RIPPLE_MASK_COLOR)
        }
        return RippleDrawable(rippleColor, null, mask).apply {
            val maskIdx = findIndexByLayerId(android.R.id.mask)
            if (maskIdx >= 0) {
                setLayerInset(maskIdx, insetH, insetTop, insetH, insetBottom)
            }
        }
    }

    private fun createInactiveTabRippleDrawable(context: Context): Drawable {
        val d = context.resources.displayMetrics.density
        val r = ChromeTabItemView.PILL_CORNER_RADIUS_DP * d
        val insetH = (ChromeTabItemView.PILL_INSET_H_DP * d).roundToInt()
        val insetTop = (ChromeTabItemView.PILL_INSET_TOP_DP * d).roundToInt()
        val insetBottom = (ChromeTabItemView.PILL_INSET_BOTTOM_DP * d).roundToInt()
        val rippleColor = ColorStateList.valueOf(
            resolveAttrColor(context, androidx.appcompat.R.attr.colorControlHighlight)
        )
        val hoverColor = if (desktopInactiveHoverColor != Color.TRANSPARENT) {
            desktopInactiveHoverColor
        } else {
            resolveAttrColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh)
        }
        val hoveredShape = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(hoverColor)
        }
        val content = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_hovered), hoveredShape)
            addState(intArrayOf(android.R.attr.state_activated), hoveredShape)
            addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT) })
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(RIPPLE_MASK_COLOR)
        }
        return RippleDrawable(rippleColor, content, mask).apply {
            setLayerInset(0, insetH, insetTop, insetH, insetBottom)
            val maskIdx = findIndexByLayerId(android.R.id.mask)
            if (maskIdx >= 0) {
                setLayerInset(maskIdx, insetH, insetTop, insetH, insetBottom)
            }
        }
    }

    class ViewHolder(
        val rootView: View,
        val cardView: MaterialCardView?,
        val tabContainer: View,
        val tabIcon: ImageView,
        val tabTitle: TextView,
        val tabCloseButton: ImageButton,
        var ignoringNonPrimaryDown: Boolean = false,
        var boundDesktopActive: Boolean? = null,
        var isContainerHovered: Boolean = false,
        var isCloseButtonHovered: Boolean = false
    ) : RecyclerView.ViewHolder(rootView)

    companion object {
        private const val RIPPLE_MASK_COLOR = 0xFEFFFFFF.toInt()
        private const val NON_PRIMARY_BUTTON_MASK =
            MotionEvent.BUTTON_SECONDARY or
                MotionEvent.BUTTON_TERTIARY or
                MotionEvent.BUTTON_STYLUS_PRIMARY or
                MotionEvent.BUTTON_BACK or
                MotionEvent.BUTTON_FORWARD
        private const val MENU_DUPLICATE = 1
        private const val MENU_CLOSE = 2
        private const val MENU_CLOSE_OTHERS = 3

        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<TabRowModel>() {
            override fun areItemsTheSame(oldItem: TabRowModel, newItem: TabRowModel): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: TabRowModel, newItem: TabRowModel): Boolean =
                oldItem == newItem
        }

        private fun resolveAttrColor(context: Context, @AttrRes attr: Int): Int =
            context.getColorByAttr(attr)
    }
}
