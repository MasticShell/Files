/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.navigation

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.DragEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.annotation.Px
import androidx.annotation.StyleRes
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePaddingRelative
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import com.masticshell.android.files.R
import com.masticshell.android.files.compat.foregroundCompat
import com.masticshell.android.files.compat.getDrawableCompat
import com.masticshell.android.files.compat.obtainStyledAttributesCompat
import com.masticshell.android.files.compat.setTextAppearanceCompat
import com.masticshell.android.files.compat.use
import com.masticshell.android.files.databinding.NavigationDividerItemBinding
import com.masticshell.android.files.databinding.NavigationItemBinding
import com.masticshell.android.files.databinding.NavigationSectionHeaderBinding
import com.masticshell.android.files.databinding.NavigationStorageItemDesktopBinding
import com.masticshell.android.files.file.asFileSize
import com.masticshell.android.files.filelist.DesktopDragPayload
import com.masticshell.android.files.filelist.DesktopInteractionLogic
import com.masticshell.android.files.ui.AutoMirrorDrawable
import com.masticshell.android.files.ui.SimpleAdapter
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.getColorStateListByAttr
import com.masticshell.android.files.util.layoutInflater

class NavigationListAdapter(
    private val listener: NavigationItem.Listener,
    context: Context,
    private val isDesktopSplitLayout: Boolean = false
) : SimpleAdapter<NavigationItem?, RecyclerView.ViewHolder>() {
    private val adapterContext: Context = context
    @SuppressLint("PrivateResource", "RestrictedApi")
    private val viewAttributes = context.obtainStyledAttributesCompat(
        null, com.google.android.material.R.styleable.NavigationView,
        com.google.android.material.R.attr.navigationViewStyle,
        com.google.android.material.R.style.Widget_MaterialComponents_NavigationView
    ).use { a ->
        val itemShapeAppearance = a.getResourceId(
            com.google.android.material.R.styleable.NavigationView_itemShapeAppearance, 0
        )
        val itemShapeAppearanceOverlay = a.getResourceId(
            com.google.android.material.R.styleable.NavigationView_itemShapeAppearanceOverlay, 0
        )
        val itemShapeFillColor = a.getColorStateList(
            com.google.android.material.R.styleable.NavigationView_itemShapeFillColor
        )
        val itemShapeInsetStart = a.getDimensionPixelSize(
            com.google.android.material.R.styleable.NavigationView_itemShapeInsetStart, 0
        )
        val itemShapeInsetEnd = a.getDimensionPixelSize(
            com.google.android.material.R.styleable.NavigationView_itemShapeInsetEnd, 0
        )
        val itemShapeInsetTop = a.getDimensionPixelSize(
            com.google.android.material.R.styleable.NavigationView_itemShapeInsetTop, 0
        )
        val itemShapeInsetBottom = a.getDimensionPixelSize(
            com.google.android.material.R.styleable.NavigationView_itemShapeInsetBottom, 0
        )
        val itemBackground = createItemShapeDrawable(
            itemShapeAppearance, itemShapeAppearanceOverlay, itemShapeFillColor,
            itemShapeInsetStart, itemShapeInsetEnd, itemShapeInsetTop, itemShapeInsetBottom, context
        )
        val controlHighlightColor = context.getColorStateListByAttr(
            androidx.appcompat.R.attr.colorControlHighlight
        )
        val itemForegroundMaskFillColor = ColorStateList.valueOf(Color.WHITE)
        val itemForegroundMask = createItemShapeDrawable(
            itemShapeAppearance, itemShapeAppearanceOverlay, itemForegroundMaskFillColor,
            itemShapeInsetStart, itemShapeInsetEnd, itemShapeInsetTop, itemShapeInsetBottom, context
        )
        val itemForeground = RippleDrawable(controlHighlightColor, null, itemForegroundMask)
        context.obtainStyledAttributesCompat(
            null, R.styleable.NavigationViewExtra,
            com.google.android.material.R.attr.navigationViewStyle, 0
        ).use { a2 ->
            ViewAttributes(
                a.getDimensionPixelSize(
                    com.google.android.material.R.styleable.NavigationView_itemHorizontalPadding, 0
                ),
                a.getDimensionPixelSize(
                    com.google.android.material.R.styleable.NavigationView_itemVerticalPadding, 0
                ),
                itemBackground,
                itemForeground,
                a.getDimensionPixelSize(
                    com.google.android.material.R.styleable.NavigationView_itemIconSize, 0
                ),
                a.getColorStateList(
                    com.google.android.material.R.styleable.NavigationView_itemIconTint
                ),
                a.getDimensionPixelSize(
                    com.google.android.material.R.styleable.NavigationView_itemIconPadding, 0
                ),
                a.getResourceId(
                    com.google.android.material.R.styleable.NavigationView_itemTextAppearance,
                    ResourcesCompat.ID_NULL
                ),
                a.getColorStateList(
                    com.google.android.material.R.styleable.NavigationView_itemTextColor
                ),
                a2.getResourceId(
                    R.styleable.NavigationViewExtra_itemSubtitleTextAppearance,
                    ResourcesCompat.ID_NULL
                ),
                a2.getColorStateList(R.styleable.NavigationViewExtra_itemSubtitleTextColor),
                a2.getDimension(R.styleable.NavigationViewExtra_itemSubtitleTextSize, 0f),
                a.getDimensionPixelSize(
                    com.google.android.material.R.styleable.NavigationView_dividerInsetStart, 0
                ),
                a.getDimensionPixelSize(
                    com.google.android.material.R.styleable.NavigationView_dividerInsetEnd, 0
                ),
                a2.getDimensionPixelSize(R.styleable.NavigationViewExtra_dividerVerticalPadding, 0)
            )
        }
    }

    private val gaugeRadiusPx = 2f * context.resources.displayMetrics.density
    private val gaugeTrackColor = ColorUtils.setAlphaComponent(
        context.getColorByAttr(com.google.android.material.R.attr.colorOutlineVariant),
        110
    )
    private val gaugePrimaryColor = context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
    private val gaugeErrorColor = context.getColorByAttr(androidx.appcompat.R.attr.colorError)
    private val ejectCheckedTint = viewAttributes.itemIconTint?.let { csl ->
        ColorStateList.valueOf(
            csl.getColorForState(intArrayOf(android.R.attr.state_checked), csl.defaultColor)
        )
    }
    private val ejectNormalTint = viewAttributes.itemIconTint?.let { csl ->
        ColorStateList.valueOf(csl.defaultColor)
    }

    // @see com.google.android.material.navigation.NavigationView#createDefaultItemBackground
    private fun createItemShapeDrawable(
        @StyleRes shapeAppearance: Int,
        @StyleRes shapeAppearanceOverlay: Int,
        fillColor: ColorStateList?,
        @Px insetStart: Int,
        @Px insetEnd: Int,
        @Px insetTop: Int,
        @Px insetBottom: Int,
        context: Context
    ): Drawable {
        val shapeAppearanceModel =
            ShapeAppearanceModel.builder(context, shapeAppearance, shapeAppearanceOverlay).build()
        val materialShapeDrawable = MaterialShapeDrawable(shapeAppearanceModel)
            .apply { this.fillColor = fillColor }
        return AutoMirrorDrawable(
            InsetDrawable(materialShapeDrawable, insetStart, insetTop, insetEnd, insetBottom)
        )
    }

    private var dragHoveredItemId: Long? = null
    private var storageStatsByPath: Map<String, StorageSpaceStats> = emptyMap()
    private var activePopupMenu: androidx.appcompat.widget.PopupMenu? = null

    fun dismissActivePopup() {
        activePopupMenu?.dismiss()
        activePopupMenu = null
    }

    fun notifyCheckedChanged() {
        notifyItemRangeChanged(0, itemCount, PAYLOAD_CHECKED_CHANGED)
    }

    fun updateStorageStats(stats: Map<String, StorageSpaceStats>) {
        if (storageStatsByPath == stats) return
        storageStatsByPath = stats
        if (!isDesktopSplitLayout) return
        for (i in 0 until itemCount) {
            if (getItem(i)?.isDesktopStorageCard == true) {
                notifyItemChanged(i, PAYLOAD_STORAGE_SPACE_CHANGED)
            }
        }
    }

    fun submitDiff(newList: List<NavigationItem?>) {
        val oldList = list.toList()
        replaceWithDiff(newList, object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newList.size

            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                val oldItem = oldList[oldPos]
                val newItem = newList[newPos]
                if (oldItem == null && newItem == null) {
                    return oldList.subList(0, oldPos).count { it == null } ==
                        newList.subList(0, newPos).count { it == null }
                }
                return oldItem != null && newItem != null && oldItem.id == newItem.id
            }

            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                val oldItem = oldList[oldPos]
                val newItem = newList[newPos]
                if (oldItem == null && newItem == null) return true
                if (oldItem == null || newItem == null) return false
                if (oldItem is SectionHeaderItem && newItem is SectionHeaderItem) {
                    return oldItem.section == newItem.section &&
                        oldItem.isCollapsed == newItem.isCollapsed
                }
                return oldItem.javaClass == newItem.javaClass &&
                    oldItem.id == newItem.id &&
                    oldItem.iconResValue == newItem.iconResValue &&
                    oldItem.getTitle(adapterContext) == newItem.getTitle(adapterContext) &&
                    oldItem.dropTargetPath == newItem.dropTargetPath &&
                    oldItem.isDesktopStorageCard == newItem.isDesktopStorageCard &&
                    oldItem.isRemovableVolume == newItem.isRemovableVolume &&
                    oldItem.showStorageGauge == newItem.showStorageGauge &&
                    oldItem.storageLinuxPath == newItem.storageLinuxPath
            }

            override fun getChangePayload(oldPos: Int, newPos: Int): Any? {
                val oldItem = oldList[oldPos]
                val newItem = newList[newPos]
                if (oldItem is SectionHeaderItem && newItem is SectionHeaderItem &&
                    oldItem.isCollapsed != newItem.isCollapsed
                ) {
                    return PAYLOAD_SECTION_COLLAPSED
                }
                return null
            }
        })
    }

    private fun setDragHoveredItemId(itemId: Long?) {
        val prev = dragHoveredItemId
        if (prev == itemId) return
        dragHoveredItemId = itemId
        if (prev != null) {
            val prevIdx = list.indexOfFirst { it?.id == prev }
            if (prevIdx >= 0) notifyItemChanged(prevIdx, PAYLOAD_CHECKED_CHANGED)
        }
        if (itemId != null) {
            val newIdx = list.indexOfFirst { it?.id == itemId }
            if (newIdx >= 0) notifyItemChanged(newIdx, PAYLOAD_CHECKED_CHANGED)
        }
    }

    private fun applyItemPadding(view: View) {
        view.updatePaddingRelative(
            viewAttributes.itemHorizontalPadding,
            viewAttributes.itemVerticalPadding,
            viewAttributes.itemHorizontalPadding,
            viewAttributes.itemVerticalPadding
        )
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        if (holder is ItemHolder && holder.wasDragHovered) {
            holder.wasDragHovered = false
            holder.binding.itemLayout.background =
                viewAttributes.itemBackground?.constantState?.newDrawable()
            applyItemPadding(holder.binding.itemLayout)
        } else if (holder is StorageDesktopHolder && holder.wasDragHovered) {
            holder.wasDragHovered = false
            holder.binding.storageItemLayout.background =
                viewAttributes.itemBackground?.constantState?.newDrawable()
            applyItemPadding(holder.binding.storageItemLayout)
        } else if (holder is SectionHeaderHolder) {
            holder.binding.sectionChevronImage.animate().cancel()
            holder.boundSection = null
            holder.lastCollapsed = null
        }
    }

    override val hasStableIds: Boolean
        get() = true

    override fun getItemId(position: Int): Long =
        getItem(position)?.id ?: list.subList(0, position).count { it == null }.toLong()

    override fun getItemViewType(position: Int): Int {
        val item = getItem(position)
        val viewType = when {
            item == null -> ViewType.DIVIDER
            isDesktopSplitLayout && item is SectionHeaderItem -> ViewType.SECTION_HEADER
            isDesktopSplitLayout && item.isDesktopStorageCard -> ViewType.STORAGE_DESKTOP
            else -> ViewType.ITEM
        }
        return viewType.ordinal
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (ViewType.entries[viewType]) {
            ViewType.ITEM ->
                ItemHolder(
                    NavigationItemBinding.inflate(parent.context.layoutInflater, parent, false)
                ).apply {
                    binding.itemLayout.background =
                        viewAttributes.itemBackground?.constantState?.newDrawable()
                    applyItemPadding(binding.itemLayout)
                    binding.itemLayout.foregroundCompat =
                        viewAttributes.itemForeground?.constantState?.newDrawable()
                    binding.iconImage.updateLayoutParams {
                        width = viewAttributes.itemIconSize
                        height = viewAttributes.itemIconSize
                    }
                    binding.iconImage.imageTintList = viewAttributes.itemIconTint
                    binding.textLayout.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                        marginStart = viewAttributes.itemIconPadding
                    }
                    if (viewAttributes.itemTextAppearance != ResourcesCompat.ID_NULL) {
                        binding.titleText.setTextAppearanceCompat(viewAttributes.itemTextAppearance)
                    }
                    binding.titleText.setTextColor(viewAttributes.itemTextColor)
                    if (viewAttributes.itemSubtitleTextAppearance != ResourcesCompat.ID_NULL) {
                        binding.subtitleText.setTextAppearanceCompat(
                            viewAttributes.itemSubtitleTextAppearance
                        )
                    }
                    binding.subtitleText.setTextSize(
                        TypedValue.COMPLEX_UNIT_PX, viewAttributes.itemSubtitleTextSize
                    )
                    binding.subtitleText.setTextColor(viewAttributes.itemSubtitleTextColor)
                }
            ViewType.DIVIDER ->
                DividerHolder(
                    NavigationDividerItemBinding.inflate(
                        parent.context.layoutInflater, parent, false
                    )
                ).apply {
                    binding.root.updatePaddingRelative(
                        viewAttributes.dividerInsetStart,
                        viewAttributes.dividerVerticalPadding,
                        viewAttributes.dividerInsetEnd,
                        viewAttributes.dividerVerticalPadding
                    )
                }
            ViewType.SECTION_HEADER ->
                SectionHeaderHolder(
                    NavigationSectionHeaderBinding.inflate(
                        parent.context.layoutInflater, parent, false
                    )
                )
            ViewType.STORAGE_DESKTOP ->
                StorageDesktopHolder(
                    NavigationStorageItemDesktopBinding.inflate(
                        parent.context.layoutInflater, parent, false
                    )
                ).apply {
                    binding.storageItemLayout.background =
                        viewAttributes.itemBackground?.constantState?.newDrawable()
                    applyItemPadding(binding.storageItemLayout)
                    binding.storageItemLayout.foregroundCompat =
                        viewAttributes.itemForeground?.constantState?.newDrawable()
                    binding.storageIconImage.imageTintList = viewAttributes.itemIconTint
                    binding.storageTitleText.setTextColor(viewAttributes.itemTextColor)
                    binding.storageSubtitleText.setTextColor(viewAttributes.itemSubtitleTextColor)
                    binding.storageGaugeContainer.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = gaugeRadiusPx
                        setColor(gaugeTrackColor)
                    }
                    binding.storageGaugeFill.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = gaugeRadiusPx
                        setColor(gaugePrimaryColor)
                    }
                }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        throw UnsupportedOperationException()
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: List<Any>
    ) {
        when (ViewType.entries[getItemViewType(position)]) {
            ViewType.ITEM -> bindStandardItem(holder as ItemHolder, getItem(position)!!, payloads)
            ViewType.DIVIDER -> {}
            ViewType.SECTION_HEADER -> bindSectionHeader(
                holder as SectionHeaderHolder,
                getItem(position) as SectionHeaderItem,
                payloads
            )
            ViewType.STORAGE_DESKTOP -> bindStorageDesktopItem(
                holder as StorageDesktopHolder,
                getItem(position)!!,
                payloads
            )
        }
    }

    private fun bindSectionHeader(
        holder: SectionHeaderHolder,
        item: SectionHeaderItem,
        payloads: List<Any>
    ) {
        val binding = holder.binding
        val isRtl = binding.root.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val targetRotation = if (item.isCollapsed) (if (isRtl) 90f else -90f) else 0f
        val shouldAnimate = holder.boundSection == item.section &&
            holder.lastCollapsed != null &&
            holder.lastCollapsed != item.isCollapsed

        holder.boundSection = item.section
        holder.lastCollapsed = item.isCollapsed

        binding.sectionChevronImage.animate().cancel()
        if (shouldAnimate) {
            binding.sectionChevronImage.animate()
                .rotation(targetRotation)
                .setDuration(180L)
                .setInterpolator(FastOutSlowInInterpolator())
                .start()
        } else {
            binding.sectionChevronImage.rotation = targetRotation
        }

        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_SECTION_COLLAPSED || it == PAYLOAD_CHECKED_CHANGED }) {
            return
        }

        binding.sectionTitleText.text = item.getTitle(binding.sectionTitleText.context)
        binding.sectionHeaderRoot.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            val current = if (pos != RecyclerView.NO_POSITION) getItem(pos) else item
            current?.onClick(listener)
        }
    }

    private fun bindStorageDesktopItem(
        holder: StorageDesktopHolder,
        item: NavigationItem,
        payloads: List<Any>
    ) {
        val binding = holder.binding
        val isChecked = item.isChecked(listener)
        binding.storageItemLayout.isChecked = isChecked
        if (item.isRemovableVolume) {
            binding.storageEjectButton.imageTintList =
                if (isChecked) ejectCheckedTint else ejectNormalTint
        }
        val isDragHovered = dragHoveredItemId == item.id
        if (isDragHovered != holder.wasDragHovered) {
            holder.wasDragHovered = isDragHovered
            binding.storageItemLayout.background = if (isDragHovered) {
                binding.storageItemLayout.context.getDrawableCompat(R.drawable.desktop_drop_target_bg)
            } else {
                viewAttributes.itemBackground?.constantState?.newDrawable()
            }
            applyItemPadding(binding.storageItemLayout)
        }

        if (payloads.isNotEmpty()) {
            if (payloads.contains(PAYLOAD_STORAGE_SPACE_CHANGED)) {
                bindStorageGaugeAndSubtitle(binding, item)
            }
            return
        }

        binding.storageIconImage.setImageDrawable(item.getIcon(binding.storageIconImage.context))
        binding.storageTitleText.text = item.getTitle(binding.storageTitleText.context)
        bindStorageGaugeAndSubtitle(binding, item)

        binding.storageEjectButton.isVisible = item.isRemovableVolume
        if (item.isRemovableVolume) {
            binding.storageEjectButton.setOnClickListener {
                listener.onEjectRemovableVolume()
            }
        } else {
            binding.storageEjectButton.setOnClickListener(null)
        }

        binding.storageItemLayout.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            val current = if (pos != RecyclerView.NO_POSITION) getItem(pos) else item
            current?.onClick(listener)
        }
        binding.storageItemLayout.setOnLongClickListener { view ->
            val pos = holder.bindingAdapterPosition
            val current = if (pos != RecyclerView.NO_POSITION) getItem(pos) else item
            current?.let { handleSidebarContextTrigger(view, it) } ?: false
        }
        attachRightClickContextMenu(binding.storageItemLayout, holder, item)
        attachItemDragListener(binding.storageItemLayout, holder, item)
    }

    private fun bindStorageGaugeAndSubtitle(
        binding: NavigationStorageItemDesktopBinding,
        item: NavigationItem
    ) {
        val ctx = binding.root.context
        val stats = item.storageLinuxPath?.let { storageStatsByPath[it] }
        if (stats != null && stats.totalBytes > 0L) {
            val freeStr = stats.freeBytes.asFileSize().formatHumanReadable(ctx)
            val totalStr = stats.totalBytes.asFileSize().formatHumanReadable(ctx)
            binding.storageSubtitleText.text =
                ctx.getString(R.string.navigation_storage_subtitle_format, freeStr, totalStr)
            binding.storageSubtitleText.isVisible = true

            val fraction = if (item.showStorageGauge) {
                DesktopInteractionLogic.computeStorageUsageFraction(stats.freeBytes, stats.totalBytes)
            } else {
                null
            }
            if (fraction != null) {
                binding.storageGaugeContainer.isVisible = true
                val clamped = fraction.coerceIn(0f, 1f)
                (binding.storageGaugeFill.layoutParams as LinearLayout.LayoutParams).weight = clamped
                (binding.storageGaugeRemainder.layoutParams as LinearLayout.LayoutParams).weight =
                    (1f - clamped).coerceAtLeast(0f)
                val fillColor = if (DesktopInteractionLogic.isStorageUsageWarning(clamped)) {
                    gaugeErrorColor
                } else {
                    gaugePrimaryColor
                }
                (binding.storageGaugeFill.background as? GradientDrawable)?.setColor(fillColor)
                binding.storageGaugeFill.requestLayout()
            } else {
                binding.storageGaugeContainer.isVisible = false
            }
        } else {
            binding.storageGaugeContainer.isVisible = false
            binding.storageSubtitleText.isVisible = false
        }
    }

    private fun bindStandardItem(
        itemHolder: ItemHolder,
        item: NavigationItem,
        payloads: List<Any>
    ) {
        val binding = itemHolder.binding
        binding.itemLayout.isChecked = item.isChecked(listener)
        val isDragHovered = dragHoveredItemId == item.id
        if (isDragHovered != itemHolder.wasDragHovered) {
            itemHolder.wasDragHovered = isDragHovered
            binding.itemLayout.background = if (isDragHovered) {
                binding.itemLayout.context.getDrawableCompat(R.drawable.desktop_drop_target_bg)
            } else {
                viewAttributes.itemBackground?.constantState?.newDrawable()
            }
            applyItemPadding(binding.itemLayout)
        }
        if (payloads.isNotEmpty()) {
            return
        }
        binding.itemLayout.setOnClickListener {
            val pos = itemHolder.bindingAdapterPosition
            val current = if (pos != RecyclerView.NO_POSITION) getItem(pos) else item
            current?.onClick(listener)
        }
        binding.itemLayout.setOnLongClickListener { view ->
            val pos = itemHolder.bindingAdapterPosition
            val current = if (pos != RecyclerView.NO_POSITION) getItem(pos) else item
            current?.let { handleSidebarContextTrigger(view, it) } ?: false
        }
        attachRightClickContextMenu(binding.itemLayout, itemHolder, item)
        attachItemDragListener(binding.itemLayout, itemHolder, item)
        binding.iconImage.setImageDrawable(item.getIcon(binding.iconImage.context))
        binding.titleText.text = item.getTitle(binding.titleText.context)
        binding.subtitleText.text = item.getSubtitle(binding.subtitleText.context)
    }

    private fun attachItemDragListener(
        targetView: View,
        holder: RecyclerView.ViewHolder,
        fallbackItem: NavigationItem
    ) {
        targetView.setOnDragListener { _, event ->
            val payload = event.localState as? DesktopDragPayload ?: return@setOnDragListener false
            if (event.action == DragEvent.ACTION_DRAG_ENDED) {
                setDragHoveredItemId(null)
                return@setOnDragListener true
            }
            val pos = holder.bindingAdapterPosition
            val current = (if (pos != RecyclerView.NO_POSITION) getItem(pos) else fallbackItem)
                ?: return@setOnDragListener false
            val targetPath = current.dropTargetPath
            val isTrash = current.isTrashDropTarget
            if (targetPath == null && !isTrash) return@setOnDragListener false
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENTERED -> {
                    val acceptable = if (isTrash) {
                        listener.canAcceptDropOnTrash(payload.files)
                    } else {
                        listener.canAcceptDropOnDirectory(payload.files, targetPath!!)
                    }
                    if (acceptable) {
                        setDragHoveredItemId(current.id)
                    }
                    true
                }
                DragEvent.ACTION_DRAG_EXITED -> {
                    if (dragHoveredItemId == current.id) setDragHoveredItemId(null)
                    true
                }
                DragEvent.ACTION_DROP -> {
                    setDragHoveredItemId(null)
                    if (isTrash) {
                        listener.onDropFilesOnTrash(payload)
                    } else {
                        listener.onDropFilesOnDirectory(payload, targetPath!!)
                    }
                    true
                }
                else -> true
            }
        }
    }

    private fun attachRightClickContextMenu(
        targetView: View,
        holder: RecyclerView.ViewHolder,
        fallbackItem: NavigationItem
    ) {
        targetView.setOnGenericMotionListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_BUTTON_PRESS -> {
                    if (event.actionButton == android.view.MotionEvent.BUTTON_SECONDARY ||
                        event.actionButton == android.view.MotionEvent.BUTTON_STYLUS_PRIMARY
                    ) {
                        val pos = holder.bindingAdapterPosition
                        val current = (if (pos != RecyclerView.NO_POSITION) getItem(pos) else fallbackItem)
                            ?: return@setOnGenericMotionListener false
                        handleSidebarContextTrigger(v, current)
                    } else {
                        false
                    }
                }
                android.view.MotionEvent.ACTION_BUTTON_RELEASE ->
                    event.actionButton == android.view.MotionEvent.BUTTON_SECONDARY ||
                        event.actionButton == android.view.MotionEvent.BUTTON_STYLUS_PRIMARY
                else -> false
            }
        }
    }

    private fun handleSidebarContextTrigger(anchor: View, item: NavigationItem): Boolean {
        val targetPath = item.dropTargetPath
        val targetDest = item.openInOtherPaneDestination
        val canOpenInOther = !listener.isPickMode && (targetPath != null || targetDest != null)
        if (!canOpenInOther) {
            return item.onLongClick(listener)
        }
        activePopupMenu?.dismiss()
        val popup = androidx.appcompat.widget.PopupMenu(anchor.context, anchor)
        activePopupMenu = popup
        val openLabelRes = if (listener.isDualPaneEnabled) {
            R.string.dual_pane_open_in_other
        } else {
            R.string.dual_pane_open_in_dual
        }
        popup.menu.add(android.view.Menu.NONE, MENU_OPEN_OTHER_PANE, 0, openLabelRes)
        if (item.hasEditAction) {
            popup.menu.add(android.view.Menu.NONE, MENU_EDIT_ITEM, 1, R.string.edit)
        }
        popup.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                MENU_OPEN_OTHER_PANE -> {
                    if (targetPath != null) {
                        listener.openPathInOtherPane(targetPath)
                    } else if (targetDest != null) {
                        listener.openDestinationInOtherPane(targetDest)
                    }
                    listener.closeNavigationDrawer()
                    true
                }
                MENU_EDIT_ITEM -> {
                    item.onLongClick(listener)
                    true
                }
                else -> false
            }
        }
        popup.setOnDismissListener {
            if (activePopupMenu === popup) activePopupMenu = null
        }
        popup.show()
        return true
    }

    companion object {
        private const val MENU_OPEN_OTHER_PANE = 1
        private const val MENU_EDIT_ITEM = 2
        private val PAYLOAD_CHECKED_CHANGED = Any()
        private val PAYLOAD_SECTION_COLLAPSED = Any()
        private val PAYLOAD_STORAGE_SPACE_CHANGED = Any()
    }

    private class ViewAttributes(
        @Px val itemHorizontalPadding: Int,
        @Px val itemVerticalPadding: Int,
        val itemBackground: Drawable?,
        val itemForeground: Drawable?,
        @Px val itemIconSize: Int,
        val itemIconTint: ColorStateList?,
        @Px val itemIconPadding: Int,
        @StyleRes val itemTextAppearance: Int,
        val itemTextColor: ColorStateList?,
        @StyleRes val itemSubtitleTextAppearance: Int,
        val itemSubtitleTextColor: ColorStateList?,
        @Px val itemSubtitleTextSize: Float,
        @Px val dividerInsetStart: Int,
        @Px val dividerInsetEnd: Int,
        @Px val dividerVerticalPadding: Int
    )

    private enum class ViewType {
        ITEM,
        DIVIDER,
        SECTION_HEADER,
        STORAGE_DESKTOP
    }

    private class ItemHolder(
        val binding: NavigationItemBinding,
        var wasDragHovered: Boolean = false
    ) : RecyclerView.ViewHolder(
        binding.root
    )

    private class DividerHolder(
        val binding: NavigationDividerItemBinding
    ) : RecyclerView.ViewHolder(binding.root)

    private class SectionHeaderHolder(
        val binding: NavigationSectionHeaderBinding,
        var boundSection: DesktopSidebarSection? = null,
        var lastCollapsed: Boolean? = null
    ) : RecyclerView.ViewHolder(binding.root)

    private class StorageDesktopHolder(
        val binding: NavigationStorageItemDesktopBinding,
        var wasDragHovered: Boolean = false
    ) : RecyclerView.ViewHolder(binding.root)
}
