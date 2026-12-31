/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.view.DragEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.annotation.AttrRes
import androidx.annotation.StyleRes
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import java8.nio.file.Path
import com.masticshell.android.files.R
import com.masticshell.android.files.compat.getDrawableCompat
import com.masticshell.android.files.databinding.BreadcrumbItemBinding
import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.getDimensionPixelSize
import com.masticshell.android.files.util.getResourceIdByAttr
import com.masticshell.android.files.util.layoutInflater
import com.masticshell.android.files.util.withTheme
import kotlin.math.hypot

class BreadcrumbLayout : HorizontalScrollView {
    private val tabLayoutHeight = context.getDimensionPixelSize(R.dimen.tab_layout_height)
    // Using a color state list resource somehow results in red color in dark mode on API 21.
    // Run `git revert 5bb2fd1` once we no longer support API 21.
    private val itemColor =
        ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_activated), intArrayOf()),
            intArrayOf(
                context.getColorByAttr(android.R.attr.textColorPrimary),
                context.getColorByAttr(android.R.attr.textColorSecondary)
            )
        )
    private val popupContext = context.withTheme(
        context.getResourceIdByAttr(androidx.appcompat.R.attr.actionBarPopupTheme)
    )

    private val itemsLayout: LinearLayout

    private lateinit var listener: Listener
    private lateinit var data: BreadcrumbData

    private var isLayoutDirty = true
    private var isScrollToSelectedItemPending = false
    private var isFirstScroll = true
    private var lastLayoutWidth = -1
    private var emptyDownX = 0f
    private var emptyDownY = 0f
    private var trackingEmptyTap = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    var onEmptyAreaClick: (() -> Unit)? = null
    var canAcceptDropOnBreadcrumb: ((List<FileItem>, Path) -> Boolean)? = null
    var onDropFilesOnBreadcrumb: ((DesktopDragPayload, Path) -> Unit)? = null

    constructor(context: Context) : super(context)

    constructor(context: Context, attrs: AttributeSet?) : super(
        context, attrs
    )

    constructor(context: Context, attrs: AttributeSet?, @AttrRes defStyleAttr: Int) : super(
        context, attrs, defStyleAttr
    )

    constructor(
        context: Context,
        attrs: AttributeSet?,
        @AttrRes defStyleAttr: Int,
        @StyleRes defStyleRes: Int
    ) : super(context, attrs, defStyleAttr, defStyleRes)

    init {
        isHorizontalScrollBarEnabled = false
        itemsLayout = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        itemsLayout.setPaddingRelative(paddingStart, paddingTop, paddingEnd, paddingBottom)
        setPaddingRelative(0, 0, 0, 0)
        addView(itemsLayout, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    override fun jumpDrawablesToCurrentState() {
        // HACK: AppBarLayout.updateAppBarLayoutDrawableState() calls
        // CoordinatorLayout.jumpDrawablesToCurrentState() to fix a pre-N visual bug according to a
        // comment in AppBarLayout.BaseBehavior.onLayoutChild(), however that results in our ripple
        // disappearing. One way to ignore that call path is to skip when we are in layout, so that
        // we at least preserve the other call path upon being attached to window.
        if (isInLayout) {
            return
        }
        super.jumpDrawablesToCurrentState()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val newHeightMeasureSpec = if (heightMode != MeasureSpec.EXACTLY) {
            val maximumHeight = if (heightMode == MeasureSpec.AT_MOST) {
                MeasureSpec.getSize(heightMeasureSpec)
            } else {
                Int.MAX_VALUE
            }
            val height = tabLayoutHeight.coerceAtMost(maximumHeight)
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        } else {
            heightMeasureSpec
        }
        super.onMeasure(widthMeasureSpec, newHeightMeasureSpec)
    }

    override fun requestLayout() {
        isLayoutDirty = true

        super.requestLayout()
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val handled = super.onTouchEvent(ev)
        if (onEmptyAreaClick != null) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (ev.buttonState == 0 || (ev.buttonState and MotionEvent.BUTTON_PRIMARY) != 0) {
                        emptyDownX = ev.x
                        emptyDownY = ev.y
                        trackingEmptyTap = true
                        return true
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (trackingEmptyTap &&
                        hypot((ev.x - emptyDownX).toDouble(), (ev.y - emptyDownY).toDouble()) > touchSlop
                    ) {
                        trackingEmptyTap = false
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (trackingEmptyTap) {
                        trackingEmptyTap = false
                        onEmptyAreaClick?.invoke()
                        return true
                    }
                }
                MotionEvent.ACTION_CANCEL -> trackingEmptyTap = false
            }
        }
        return handled
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)

        isLayoutDirty = false
        val currentWidth = right - left
        val widthChanged = changed && currentWidth > 0 && currentWidth != lastLayoutWidth
        if (currentWidth > 0) {
            lastLayoutWidth = currentWidth
        }
        if (isScrollToSelectedItemPending) {
            scrollToSelectedItem(immediate = false)
            isScrollToSelectedItemPending = false
        } else if (widthChanged && this::data.isInitialized) {
            post {
                if (isAttachedToWindow && this::data.isInitialized) {
                    scrollToSelectedItem(immediate = true)
                }
            }
        }
    }

    fun setListener(listener: Listener) {
        this.listener = listener
    }

    fun setData(data: BreadcrumbData) {
        if (this::data.isInitialized && this.data == data) {
            return
        }
        this.data = data
        inflateItemViews()
        bindItemViews()
        scrollToSelectedItem(immediate = false)
    }

    private fun scrollToSelectedItem(immediate: Boolean = false) {
        if (isLayoutDirty) {
            isScrollToSelectedItemPending = true
            return
        }
        val selectedItemView = itemsLayout.getChildAt(data.selectedIndex) ?: return
        val availableWidth = width
        val scrollX = if (layoutDirection == View.LAYOUT_DIRECTION_LTR) {
            val alignEnd = (selectedItemView.right + itemsLayout.paddingEnd - availableWidth).coerceAtLeast(0)
            val alignStart = (selectedItemView.left - itemsLayout.paddingStart).coerceAtLeast(0)
            minOf(alignStart, alignEnd)
        } else {
            val alignEnd = (selectedItemView.left - itemsLayout.paddingEnd).coerceAtLeast(0)
            val alignStart = (selectedItemView.right - availableWidth + itemsLayout.paddingStart).coerceAtLeast(0)
            maxOf(alignStart, alignEnd)
        }
        if (!immediate && !isFirstScroll && isShown) {
            smoothScrollTo(scrollX, 0)
        } else {
            scrollTo(scrollX, 0)
        }
        isFirstScroll = false
    }

    private fun inflateItemViews() {
        // HACK: Remove/add views at the front so that ripple remains correct, as we are potentially
        // collapsing/expanding breadcrumbs at the front.
        for (index in data.paths.size..<itemsLayout.childCount) {
            itemsLayout.removeViewAt(0)
        }
        for (index in itemsLayout.childCount..<data.paths.size) {
            val binding = BreadcrumbItemBinding.inflate(context.layoutInflater, itemsLayout, false)
            val menu = PopupMenu(popupContext, binding.root)
                .apply { inflate(R.menu.file_list_breadcrumb) }
            binding.root.setOnLongClickListener {
                menu.show()
                true
            }
            binding.text.setTextColor(itemColor)
            binding.arrowImage.imageTintList = itemColor
            binding.root.tag = ItemTag(binding, menu, binding.root.background)
            itemsLayout.addView(binding.root, 0)
        }
    }

    private fun bindItemViews() {
        for (index in data.paths.indices) {
            val tag = itemsLayout.getChildAt(index).tag as ItemTag
            val binding = tag.binding
            val menu = tag.menu
            val defaultBg = tag.defaultBackground
            binding.root.background = defaultBg
            binding.text.text = data.nameProducers[index](binding.text.context)
            binding.arrowImage.isVisible = index != data.paths.size - 1
            binding.root.isActivated = index == data.selectedIndex
            val path = data.paths[index]
            binding.root.setOnClickListener {
                if (data.selectedIndex == index) {
                    scrollToSelectedItem()
                } else {
                    listener.navigateTo(path)
                }
            }
            binding.root.setOnDragListener { v, event ->
                val payload = event.localState as? DesktopDragPayload ?: return@setOnDragListener false
                when (event.action) {
                    DragEvent.ACTION_DRAG_STARTED -> true
                    DragEvent.ACTION_DRAG_ENTERED -> {
                        if (canAcceptDropOnBreadcrumb?.invoke(payload.files, path) == true) {
                            v.background = v.context.getDrawableCompat(R.drawable.desktop_drop_target_bg)
                        }
                        true
                    }
                    DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> {
                        v.background = defaultBg
                        true
                    }
                    DragEvent.ACTION_DROP -> {
                        v.background = defaultBg
                        onDropFilesOnBreadcrumb?.invoke(payload, path)
                        true
                    }
                    else -> true
                }
            }
            menu.setOnMenuItemClickListener {
                when (it.itemId) {
                    R.id.action_copy_path -> {
                        listener.copyPath(path)
                        true
                    }
                    R.id.action_open_in_new_task -> {
                        listener.openInNewTask(path)
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private class ItemTag(
        val binding: BreadcrumbItemBinding,
        val menu: PopupMenu,
        val defaultBackground: android.graphics.drawable.Drawable?
    )

    interface Listener {
        fun navigateTo(path: Path)
        fun copyPath(path: Path)
        fun openInNewTask(path: Path)
    }
}
