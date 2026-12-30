/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import androidx.annotation.AttrRes
import androidx.annotation.StyleRes
import androidx.core.content.res.use
import androidx.core.view.ViewCompat
import androidx.core.view.children
import androidx.core.view.isInvisible
import androidx.customview.widget.ViewDragHelper
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.masticshell.android.files.filelist.DesktopInteractionLogic
import com.masticshell.android.files.util.layoutInStatusBar
import kotlin.math.abs
import kotlin.math.roundToInt

class PersistentDrawerLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    @AttrRes defStyleAttr: Int = 0,
    @StyleRes defStyleRes: Int = 0
) : ViewGroup(context, attrs, defStyleAttr, defStyleRes) {
    private val leftDragger = ViewDragHelper.create(this, ViewDragCallback(Gravity.LEFT))
    private val rightDragger = ViewDragHelper.create(this, ViewDragCallback(Gravity.RIGHT))

    private var lastInsets: WindowInsets? = null

    var isTouchSwipeEnabled: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            updateSystemGestureExclusion()
        }

    var edgeOpenInsetPx: Int = 0
        set(value) {
            val clamped = value.coerceAtLeast(0)
            if (field == clamped) return
            field = clamped
            updateSystemGestureExclusion()
        }

    /**
     * Invoked with the primary drawer's live offset (0f..1f) immediately BEFORE
     * [measureContentViews] runs, allowing the caller to mutate content view layout margins
     * in-place without triggering a redundant requestLayout() pass.
     */
    var onBeforeContentMeasure: ((Float) -> Unit)? = null

    /**
     * Invoked after a tactile drag or smooth settle finishes with the final drawer open state.
     */
    var onDrawerOpenStateSettled: ((Boolean) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val edgeOpenWidthPx = 32f * density
    private val innerCloseStripPx = 24f * density
    private val flingVelocityThresholdPx = 600f * density
    private val gestureExclusionHeightPx = (160f * density).roundToInt()

    private var settleAnimator: ValueAnimator? = null
    private var suppressDraggerSettleCallback: Boolean = false
    private var isSettlingEndInProgress: Boolean = false
    private var isTouchDragging: Boolean = false
    private var isUnableToDrag: Boolean = false
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var dragStartX: Float = 0f
    private var dragStartOffset: Float = 0f
    private var dragWasInitiallyOpen: Boolean = false
    private var velocityTracker: VelocityTracker? = null
    private val exclusionRect = Rect()

    val isDraggingOrSettling: Boolean
        get() = isTouchDragging ||
            isSettlingEndInProgress ||
            settleAnimator?.isRunning == true ||
            leftDragger.viewDragState != ViewDragHelper.STATE_IDLE ||
            rightDragger.viewDragState != ViewDragHelper.STATE_IDLE

    val startDrawerOffset: Float
        get() {
            val drawer = findStartDrawerView() ?: return 0f
            return (drawer.layoutParams as LayoutParams).offset
        }

    init {
        if (fitsSystemWindows) {
            layoutInStatusBar = true
        }
    }

    override fun onDetachedFromWindow() {
        cancelTouchDrag()
        cancelSettleAnimator()
        super.onDetachedFromWindow()
    }

    override fun dispatchApplyWindowInsets(insets: WindowInsets): WindowInsets {
        if (!fitsSystemWindows) {
            return super.dispatchApplyWindowInsets(insets)
        }
        for (child in children) {
            if (isDrawerView(child)) {
                if (isLeftDrawerView(child)) {
                    child.dispatchApplyWindowInsets(
                        insets.replaceSystemWindowInsets(
                            insets.systemWindowInsetLeft, insets.systemWindowInsetTop, 0,
                            insets.systemWindowInsetBottom
                        )
                    )
                } else {
                    child.dispatchApplyWindowInsets(
                        insets.replaceSystemWindowInsets(
                            0,
                            insets.systemWindowInsetTop, insets.systemWindowInsetRight,
                            insets.systemWindowInsetBottom
                        )
                    )
                }
            } else if (isFillView(child)) {
                child.dispatchApplyWindowInsets(insets)
            }
        }
        lastInsets = insets
        updateContentViewsWindowInsets()
        return insets.consumeSystemWindowInsets()
    }

    private fun updateContentViewsWindowInsets() {
        var contentInsets = lastInsets ?: return
        for (child in children) {
            if (isDrawerView(child)) {
                val childLayoutParams = child.layoutParams as LayoutParams
                val childRange = (childLayoutParams.leftMargin + child.measuredWidth
                    + childLayoutParams.rightMargin)
                val childConsumedInset = (childRange * childLayoutParams.offset).toInt()
                contentInsets = if (isLeftDrawerView(child)) {
                    contentInsets.replaceSystemWindowInsets(
                        (contentInsets.systemWindowInsetLeft - childConsumedInset).coerceAtLeast(0),
                        contentInsets.systemWindowInsetTop,
                        contentInsets.systemWindowInsetRight,
                        contentInsets.systemWindowInsetBottom
                    )
                } else {
                    contentInsets.replaceSystemWindowInsets(
                        contentInsets.systemWindowInsetLeft,
                        contentInsets.systemWindowInsetTop,
                        (contentInsets.systemWindowInsetRight - childConsumedInset)
                            .coerceAtLeast(0),
                        contentInsets.systemWindowInsetBottom
                    )
                }
            }
        }
        for (child in children) {
            if (isContentView(child)) {
                child.dispatchApplyWindowInsets(contentInsets)
            }
        }
    }

    override fun computeScroll() {
        val leftSettling = leftDragger.continueSettling(true)
        val rightSettling = rightDragger.continueSettling(true)
        if (leftSettling || rightSettling) {
            postInvalidateOnAnimation()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        var widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        var heightSize = MeasureSpec.getSize(heightMeasureSpec)
        if (widthMode != MeasureSpec.EXACTLY || heightMode != MeasureSpec.EXACTLY) {
            if (isInEditMode) {
                if (widthMode == MeasureSpec.UNSPECIFIED) {
                    widthSize = 300
                }
                if (heightMode == MeasureSpec.UNSPECIFIED) {
                    heightSize = 300
                }
            } else {
                throw IllegalArgumentException(
                    "DrawerLayout must be measured with MeasureSpec.EXACTLY"
                )
            }
        }
        setMeasuredDimension(widthSize, heightSize)
        var hasLeftDrawer = false
        var hasRightDrawer = false
        for (child in children) {
            if (child.visibility == View.GONE) {
                continue
            }
            val isDrawer = isDrawerView(child)
            if (isDrawer || isFillView(child)) {
                if (isDrawer) {
                    val isLeftDrawer = isLeftDrawerView(child)
                    check(!((isLeftDrawer && hasLeftDrawer) || (!isLeftDrawer && hasRightDrawer))) {
                        ("Child $child is a second ${if (isLeftDrawer) "left" else "right"} drawer")
                    }
                    if (isLeftDrawer) {
                        hasLeftDrawer = true
                    } else {
                        hasRightDrawer = true
                    }
                }
                val childLayoutParams = child.layoutParams as LayoutParams
                val childWidthSpec = getChildMeasureSpec(
                    widthMeasureSpec, childLayoutParams.leftMargin + childLayoutParams.rightMargin,
                    childLayoutParams.width
                )
                val childHeightSpec = getChildMeasureSpec(
                    heightMeasureSpec, childLayoutParams.topMargin + childLayoutParams.bottomMargin,
                    childLayoutParams.height
                )
                child.measure(childWidthSpec, childHeightSpec)
            } else check(isContentView(child)) {
                ("Child $child does not have a valid layout_gravity - must be Gravity.LEFT,"
                    + " Gravity.RIGHT, Gravity.NO_GRAVITY or Gravity.FILL")
            }
        }
        updateContentViewsWindowInsets()
        notifyBeforeContentMeasure()
        measureContentViews()
    }

    private fun notifyBeforeContentMeasure() {
        val cb = onBeforeContentMeasure ?: return
        cb.invoke(startDrawerOffset)
    }

    private fun measureContentViews() {
        var contentWidth = measuredWidth
        val contentHeight = measuredHeight
        for (child in children) {
            if (child.visibility == View.GONE) {
                continue
            }
            if (isDrawerView(child)) {
                val childLayoutParams = child.layoutParams as LayoutParams
                val childRange = (childLayoutParams.leftMargin + child.measuredWidth
                    + childLayoutParams.rightMargin)
                contentWidth -= (childRange * childLayoutParams.offset).toInt()
            }
        }
        for (child in children) {
            if (child.visibility == View.GONE) {
                continue
            }
            if (isContentView(child)) {
                val childLayoutParams = child.layoutParams as LayoutParams
                val childWidthSpec = MeasureSpec.makeMeasureSpec(
                    (contentWidth - childLayoutParams.leftMargin - childLayoutParams.rightMargin)
                        .coerceAtLeast(0),
                    MeasureSpec.EXACTLY
                )
                val contentHeightSpec = MeasureSpec.makeMeasureSpec(
                    (contentHeight - childLayoutParams.topMargin - childLayoutParams.bottomMargin)
                        .coerceAtLeast(0),
                    MeasureSpec.EXACTLY
                )
                child.measure(childWidthSpec, contentHeightSpec)
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (child in children) {
            if (child.visibility == View.GONE) {
                continue
            }
            if (isDrawerView(child)) {
                val childWidth = child.measuredWidth
                val childHeight = child.measuredHeight
                val childLayoutParams = child.layoutParams as LayoutParams
                val childLeft = computeDrawerViewLeft(child)
                val childVerticalGravity = (childLayoutParams.gravity
                    and Gravity.VERTICAL_GRAVITY_MASK)
                val height = bottom - top
                when (childVerticalGravity) {
                    Gravity.TOP -> child.layout(
                        childLeft, childLayoutParams.topMargin, childLeft + childWidth,
                        childLayoutParams.topMargin + childHeight
                    )
                    Gravity.BOTTOM -> {
                        val childBottom = height - childLayoutParams.bottomMargin
                        child.layout(
                            childLeft, childBottom - childHeight, childLeft + childWidth,
                            childBottom
                        )
                    }
                    Gravity.CENTER_VERTICAL -> {
                        val childTop = ((height - childHeight) / 2 + childLayoutParams.topMargin
                            - childLayoutParams.bottomMargin)
                        child.layout(
                            childLeft, childTop, childLeft + childWidth, childTop + childHeight
                        )
                    }
                    else -> child.layout(
                        childLeft, childLayoutParams.topMargin, childLeft + childWidth,
                        childLayoutParams.topMargin + childHeight
                    )
                }
                child.isInvisible = childLayoutParams.offset <= 0
            } else if (isFillView(child)) {
                val childLayoutParams = child.layoutParams as LayoutParams
                child.layout(
                    childLayoutParams.leftMargin, childLayoutParams.topMargin,
                    childLayoutParams.leftMargin + child.measuredWidth,
                    childLayoutParams.topMargin + child.measuredHeight
                )
            }
        }
        layoutContentViews()
        updateSystemGestureExclusion()
    }

    private fun computeDrawerViewLeft(drawerView: View): Int {
        val childLayoutParams = drawerView.layoutParams as LayoutParams
        val childRange = (childLayoutParams.leftMargin + drawerView.measuredWidth
            + childLayoutParams.rightMargin)
        return if (isLeftDrawerView(drawerView)) {
            (-childRange + (childRange * childLayoutParams.offset).toInt()
                + childLayoutParams.leftMargin)
        } else {
            (measuredWidth - (childRange * childLayoutParams.offset).toInt()
                + childLayoutParams.leftMargin)
        }
    }

    private fun layoutContentViews() {
        var contentLeft = 0
        for (child in children) {
            if (child.visibility == View.GONE) {
                continue
            }
            if (isDrawerView(child)) {
                if (isLeftDrawerView(child)) {
                    val childLayoutParams = child.layoutParams as LayoutParams
                    contentLeft = child.right + childLayoutParams.rightMargin
                }
            }
        }
        for (child in children) {
            if (child.visibility == View.GONE) {
                continue
            }
            if (isContentView(child)) {
                val childLayoutParams = child.layoutParams as LayoutParams
                val childLeft = contentLeft + childLayoutParams.leftMargin
                child.layout(
                    childLeft, childLayoutParams.topMargin, childLeft + child.measuredWidth,
                    childLayoutParams.topMargin + child.measuredHeight
                )
            }
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isTouchSwipeEnabled || !isLaidOut) {
            return super.onInterceptTouchEvent(ev)
        }
        val drawer = findStartDrawerView() ?: return super.onInterceptTouchEvent(ev)
        if (DesktopInteractionLogic.isDesktopPointer(ev.getToolType(0), ev.source)) {
            return false
        }

        val action = ev.actionMasked
        if (ev.pointerCount > 1 && !isTouchDragging) {
            isUnableToDrag = true
            return false
        }

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = ev.getPointerId(0)
                downX = ev.x
                downY = ev.y
                isTouchDragging = false
                isUnableToDrag = false

                val lp = drawer.layoutParams as LayoutParams
                val isLeft = isLeftDrawerView(drawer)
                val open = lp.offset > 0.05f
                val inSwipeZone = if (open) {
                    if (isLeft) {
                        downX <= drawer.right + innerCloseStripPx
                    } else {
                        downX >= drawer.left - innerCloseStripPx
                    }
                } else {
                    val edgeReach = edgeOpenInsetPx + edgeOpenWidthPx
                    if (isLeft) {
                        downX <= edgeReach
                    } else {
                        downX >= width - edgeReach
                    }
                }
                if (!inSwipeZone) {
                    isUnableToDrag = true
                    return false
                }
                dragWasInitiallyOpen = lp.isOpen
                initOrResetVelocityTracker(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                if (isUnableToDrag || activePointerId == MotionEvent.INVALID_POINTER_ID) {
                    return false
                }
                val idx = ev.findPointerIndex(activePointerId)
                if (idx < 0) return false
                val x = ev.getX(idx)
                val y = ev.getY(idx)
                val dx = x - downX
                val dy = y - downY
                velocityTracker?.addMovement(ev)

                val absDx = abs(dx)
                val absDy = abs(dy)
                if (absDy > touchSlop && absDy >= absDx) {
                    isUnableToDrag = true
                    return false
                }
                if (absDx > touchSlop && absDx > absDy * 1.25f) {
                    val lp = drawer.layoutParams as LayoutParams
                    val isLeft = isLeftDrawerView(drawer)
                    val open = lp.offset > 0.05f
                    val signedDx = if (isLeft) dx else -dx
                    val matchesDirection = if (open) signedDx < 0f else signedDx > 0f
                    if (!matchesDirection) {
                        isUnableToDrag = true
                        return false
                    }
                    // Respect horizontally scrollable descendants at the original touch-down point
                    if (canDescendantScrollHorizontally(this, false, (-dx).roundToInt(), downX.roundToInt(), downY.roundToInt())) {
                        isUnableToDrag = true
                        return false
                    }
                    beginTouchDrag(drawer, x)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                isUnableToDrag = false
                recycleVelocityTracker()
            }
        }
        return isTouchDragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!isTouchSwipeEnabled || !isTouchDragging) {
            return super.onTouchEvent(ev)
        }
        val drawer = findStartDrawerView() ?: run {
            isTouchDragging = false
            recycleVelocityTracker()
            return false
        }
        velocityTracker?.addMovement(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val idx = ev.findPointerIndex(activePointerId)
                if (idx >= 0) {
                    val x = ev.getX(idx)
                    val range = getDrawerDragRange(drawer)
                    if (range > 0) {
                        val isLeft = isLeftDrawerView(drawer)
                        val deltaX = x - dragStartX
                        val signedDelta = if (isLeft) deltaX else -deltaX
                        val nextOffset = (dragStartOffset + signedDelta / range.toFloat()).coerceIn(0f, 1f)
                        applyLiveDrawerOffset(drawer, nextOffset)
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val pointerIdx = ev.actionIndex
                if (ev.getPointerId(pointerIdx) == activePointerId) {
                    val newIdx = if (pointerIdx == 0) 1 else 0
                    if (newIdx < ev.pointerCount) {
                        activePointerId = ev.getPointerId(newIdx)
                        dragStartX = ev.getX(newIdx)
                        dragStartOffset = (drawer.layoutParams as LayoutParams).offset
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val cancelled = ev.actionMasked == MotionEvent.ACTION_CANCEL
                val isLeft = isLeftDrawerView(drawer)
                val signedVelocity = if (cancelled) {
                    0f
                } else {
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = velocityTracker?.getXVelocity(activePointerId) ?: 0f
                    if (isLeft) vx else -vx
                }
                val currentOffset = (drawer.layoutParams as LayoutParams).offset
                val targetOpen = DesktopInteractionLogic.computeSidebarSwipeCommit(
                    offset = currentOffset,
                    velocityPxPerSec = signedVelocity,
                    flingThresholdPxPerSec = flingVelocityThresholdPx,
                    wasInitiallyOpen = dragWasInitiallyOpen,
                    cancelled = cancelled
                )
                isTouchDragging = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                isUnableToDrag = false
                recycleVelocityTracker()
                animateDrawerToState(drawer, targetOpen)
            }
        }
        return true
    }

    private fun beginTouchDrag(drawer: View, startX: Float) {
        cancelSettleAnimator()
        abortDraggers()
        isTouchDragging = true
        dragStartX = startX
        val lp = drawer.layoutParams as LayoutParams
        dragStartOffset = lp.offset
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun applyLiveDrawerOffset(drawer: View, offset: Float) {
        val clamped = offset.coerceIn(0f, 1f)
        val lp = drawer.layoutParams as LayoutParams
        if (abs(lp.offset - clamped) < 0.0005f) return
        moveDrawerToOffset(drawer, clamped)
        updateContentViewsWindowInsets()
        notifyBeforeContentMeasure()
        measureContentViews()
        layoutContentViews()
        invalidate()
    }

    private fun animateDrawerToState(drawer: View, targetOpen: Boolean) {
        cancelSettleAnimator()
        abortDraggers()
        val lp = drawer.layoutParams as LayoutParams
        val startOffset = lp.offset
        val targetOffset = if (targetOpen) 1f else 0f
        lp.isOpen = targetOpen

        if (abs(targetOffset - startOffset) < 0.001f) {
            isSettlingEndInProgress = true
            try {
                moveDrawerToOffset(drawer, targetOffset)
                updateContentViewsWindowInsets()
                notifyBeforeContentMeasure()
                measureContentViews()
                layoutContentViews()
                updateSystemGestureExclusion()
            } finally {
                isSettlingEndInProgress = false
            }
            onDrawerOpenStateSettled?.invoke(targetOpen)
            invalidate()
            return
        }

        val fraction = abs(targetOffset - startOffset)
        val durationMs = (160f + 80f * fraction).roundToInt().toLong()
        settleAnimator = ValueAnimator.ofFloat(startOffset, targetOffset).apply {
            duration = durationMs
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener { anim ->
                applyLiveDrawerOffset(drawer, anim.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var wasCancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    wasCancelled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    settleAnimator = null
                    if (!wasCancelled) {
                        isSettlingEndInProgress = true
                        try {
                            val finalLp = drawer.layoutParams as LayoutParams
                            finalLp.isOpen = targetOpen
                            moveDrawerToOffset(drawer, targetOffset)
                            updateContentViewsWindowInsets()
                            notifyBeforeContentMeasure()
                            measureContentViews()
                            layoutContentViews()
                            updateSystemGestureExclusion()
                        } finally {
                            isSettlingEndInProgress = false
                        }
                        onDrawerOpenStateSettled?.invoke(targetOpen)
                    }
                }
            })
            start()
        }
    }

    private fun cancelTouchDrag() {
        isTouchDragging = false
        isUnableToDrag = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        recycleVelocityTracker()
    }

    private fun cancelSettleAnimator() {
        settleAnimator?.let { anim ->
            settleAnimator = null
            anim.cancel()
        }
    }

    private fun abortDraggers() {
        suppressDraggerSettleCallback = true
        leftDragger.abort()
        rightDragger.abort()
        suppressDraggerSettleCallback = false
    }

    private fun initOrResetVelocityTracker(ev: MotionEvent) {
        val vt = velocityTracker ?: VelocityTracker.obtain().also { velocityTracker = it }
        vt.clear()
        vt.addMovement(ev)
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun getDrawerDragRange(drawer: View): Int {
        val lp = drawer.layoutParams as LayoutParams
        return lp.leftMargin + drawer.measuredWidth + lp.rightMargin
    }

    private fun canDescendantScrollHorizontally(
        view: View,
        checkSelf: Boolean,
        dx: Int,
        x: Int,
        y: Int
    ): Boolean {
        if (view is ViewGroup) {
            val scrollX = view.scrollX
            val scrollY = view.scrollY
            for (i in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(i)
                if (child.visibility != View.VISIBLE) continue
                val childX = x + scrollX - child.left
                val childY = y + scrollY - child.top
                if (childX >= 0 && childX < child.width && childY >= 0 && childY < child.height) {
                    if (canDescendantScrollHorizontally(child, true, dx, childX, childY)) {
                        return true
                    }
                }
            }
        }
        return checkSelf && view.canScrollHorizontally(dx)
    }

    private fun updateSystemGestureExclusion() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val drawer = findStartDrawerView()
        if (!isTouchSwipeEnabled || drawer == null || width <= 0 || height <= 0) {
            ViewCompat.setSystemGestureExclusionRects(this, emptyList())
            return
        }
        val lp = drawer.layoutParams as LayoutParams
        if (lp.isOpen || lp.offset > 0.1f) {
            ViewCompat.setSystemGestureExclusionRects(this, emptyList())
            return
        }
        val isLeft = isLeftDrawerView(drawer)
        val stripWidth = (edgeOpenInsetPx + edgeOpenWidthPx.roundToInt()).coerceAtMost(width)
        val halfH = (gestureExclusionHeightPx / 2).coerceAtMost(height / 2)
        val centerY = height / 2
        if (isLeft) {
            exclusionRect.set(0, (centerY - halfH).coerceAtLeast(0), stripWidth, (centerY + halfH).coerceAtMost(height))
        } else {
            exclusionRect.set(width - stripWidth, (centerY - halfH).coerceAtLeast(0), width, (centerY + halfH).coerceAtMost(height))
        }
        ViewCompat.setSystemGestureExclusionRects(this, listOf(exclusionRect))
    }

    override fun generateLayoutParams(attrs: AttributeSet?): ViewGroup.LayoutParams =
        LayoutParams(context, attrs)

    override fun generateLayoutParams(
        layoutParams: ViewGroup.LayoutParams
    ): ViewGroup.LayoutParams =
        when (layoutParams) {
            is LayoutParams -> LayoutParams(layoutParams)
            is MarginLayoutParams -> LayoutParams(layoutParams)
            else -> LayoutParams(layoutParams)
        }

    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams =
        LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    override fun checkLayoutParams(layoutParams: ViewGroup.LayoutParams): Boolean =
        layoutParams is LayoutParams && super.checkLayoutParams(layoutParams)

    fun isDrawerOpen(drawerView: View): Boolean {
        require(isDrawerView(drawerView)) { "View $drawerView is not a drawer" }
        val childLayoutParams = drawerView.layoutParams as LayoutParams
        return childLayoutParams.isOpen
    }

    fun isDrawerOpen(gravity: Int): Boolean {
        val drawerView = findDrawerView(gravity)
            ?: throw IllegalArgumentException("No drawer view found with gravity $gravity")
        return isDrawerOpen(drawerView)
    }

    fun openDrawer(drawerView: View, animate: Boolean = true) {
        require(isDrawerView(drawerView)) { "View $drawerView is not a drawer" }
        cancelTouchDrag()
        cancelSettleAnimator()
        val childLayoutParams = drawerView.layoutParams as LayoutParams
        if (childLayoutParams.isOpen && childLayoutParams.offset == 1f) {
            return
        }
        childLayoutParams.isOpen = true
        if (!isLaidOut) {
            childLayoutParams.offset = 1f
        } else if (animate) {
            if (isLeftDrawerView(drawerView)) {
                leftDragger.smoothSlideViewTo(drawerView, 0, drawerView.top)
            } else {
                rightDragger.smoothSlideViewTo(
                    drawerView, width - drawerView.width - childLayoutParams.rightMargin,
                    drawerView.top
                )
            }
        } else {
            abortDraggers()
            moveDrawerToOffset(drawerView, 1f)
            updateContentViewsWindowInsets()
            notifyBeforeContentMeasure()
            measureContentViews()
            layoutContentViews()
            updateSystemGestureExclusion()
        }
        invalidate()
    }

    fun openDrawer(gravity: Int, animate: Boolean = true) {
        val drawerView = findDrawerView(gravity)
            ?: throw IllegalArgumentException("No drawer view found with gravity $gravity")
        openDrawer(drawerView, animate)
    }

    fun closeDrawer(drawerView: View, animate: Boolean = true) {
        require(isDrawerView(drawerView)) { "View $drawerView is not a drawer" }
        cancelTouchDrag()
        cancelSettleAnimator()
        val childLayoutParams = drawerView.layoutParams as LayoutParams
        if (!childLayoutParams.isOpen && childLayoutParams.offset == 0f) {
            return
        }
        childLayoutParams.isOpen = false
        if (!isLaidOut) {
            childLayoutParams.offset = 0f
        } else if (animate) {
            if (isLeftDrawerView(drawerView)) {
                leftDragger.smoothSlideViewTo(
                    drawerView, -drawerView.width - childLayoutParams.rightMargin, drawerView.top
                )
            } else {
                rightDragger.smoothSlideViewTo(drawerView, width, drawerView.top)
            }
        } else {
            abortDraggers()
            moveDrawerToOffset(drawerView, 0f)
            updateContentViewsWindowInsets()
            notifyBeforeContentMeasure()
            measureContentViews()
            layoutContentViews()
            updateSystemGestureExclusion()
        }
        invalidate()
    }

    fun closeDrawer(gravity: Int, animate: Boolean = true) {
        val drawerView = findDrawerView(gravity)
            ?: throw IllegalArgumentException("No drawer view found with gravity $gravity")
        closeDrawer(drawerView, animate)
    }

    private fun moveDrawerToOffset(drawerView: View, offset: Float) {
        val childLayoutParams = drawerView.layoutParams as LayoutParams
        if (childLayoutParams.offset == offset) {
            return
        }
        childLayoutParams.offset = offset
        val oldChildLeft = drawerView.left
        val newChildLeft = computeDrawerViewLeft(drawerView)
        drawerView.offsetLeftAndRight(newChildLeft - oldChildLeft)
        drawerView.isInvisible = offset <= 0
    }

    fun toggleDrawer(drawerView: View) {
        if (isDrawerOpen(drawerView)) {
            closeDrawer(drawerView)
        } else {
            openDrawer(drawerView)
        }
    }

    fun toggleDrawer(gravity: Int) {
        val drawerView = findDrawerView(gravity)
            ?: throw IllegalArgumentException("No drawer view found with gravity $gravity")
        toggleDrawer(drawerView)
    }

    private fun findStartDrawerView(): View? = findDrawerView(Gravity.START)

    private fun findDrawerView(gravity: Int): View? {
        val horizontalGravity = (Gravity.getAbsoluteGravity(gravity, layoutDirection)
            and Gravity.HORIZONTAL_GRAVITY_MASK)
        for (child in children) {
            val childHorizontalGravity = getChildAbsoluteHorizontalGravity(child)
            if (childHorizontalGravity == horizontalGravity) {
                return child
            }
        }
        return null
    }

    private fun isDrawerView(child: View): Boolean {
        val horizontalGravity = getChildAbsoluteHorizontalGravity(child)
        return horizontalGravity == Gravity.LEFT || horizontalGravity == Gravity.RIGHT
    }

    private fun isLeftDrawerView(drawerView: View): Boolean {
        val horizontalGravity = getChildAbsoluteHorizontalGravity(drawerView)
        return horizontalGravity == Gravity.LEFT
    }

    private fun isContentView(child: View): Boolean {
        return getChildGravity(child) == Gravity.NO_GRAVITY
    }

    private fun isFillView(child: View): Boolean {
        return getChildGravity(child) == Gravity.FILL
    }

    private fun getChildGravity(child: View): Int {
        return (child.layoutParams as LayoutParams).gravity
    }

    private fun getChildAbsoluteHorizontalGravity(child: View): Int {
        return (Gravity.getAbsoluteGravity(getChildGravity(child), layoutDirection)
            and Gravity.HORIZONTAL_GRAVITY_MASK)
    }

    private inner class ViewDragCallback(private val gravity: Int) : ViewDragHelper.Callback() {
        override fun tryCaptureView(child: View, pointerId: Int): Boolean = false

        override fun onViewDragStateChanged(state: Int) {
            if (state == ViewDragHelper.STATE_IDLE && !suppressDraggerSettleCallback) {
                updateSystemGestureExclusion()
                val startDrawer = findStartDrawerView() ?: return
                val isOpen = (startDrawer.layoutParams as LayoutParams).isOpen
                onDrawerOpenStateSettled?.invoke(isOpen)
            }
        }

        override fun onViewPositionChanged(
            changedView: View, left: Int, top: Int, dx: Int, dy: Int
        ) {
            val childRange = getViewHorizontalDragRange(changedView)
            if (childRange <= 0) return
            val childLayoutParams = changedView.layoutParams as LayoutParams
            if (isLeftDrawerView(changedView)) {
                childLayoutParams.offset = ((left - childLayoutParams.leftMargin + childRange)
                    .toFloat() / childRange).coerceIn(0f, 1f)
            } else {
                val width = width
                childLayoutParams.offset = (((childLayoutParams.leftMargin + width - left).toFloat()
                    / childRange)).coerceIn(0f, 1f)
            }
            changedView.isInvisible = childLayoutParams.offset <= 0
            updateContentViewsWindowInsets()
            notifyBeforeContentMeasure()
            measureContentViews()
            layoutContentViews()
        }

        override fun onViewCaptured(capturedChild: View, activePointerId: Int) {
            closeOtherDrawer()
        }

        private fun closeOtherDrawer() {
            val otherGravity = if (gravity == Gravity.LEFT) Gravity.RIGHT else Gravity.LEFT
            val otherDrawer = findDrawerView(otherGravity)
            otherDrawer?.let { closeDrawer(it) }
        }

        override fun getViewHorizontalDragRange(child: View): Int {
            if (!isDrawerView(child)) {
                return 0
            }
            val childLayoutParams = child.layoutParams as LayoutParams
            return childLayoutParams.leftMargin + child.width + childLayoutParams.rightMargin
        }

        override fun clampViewPositionHorizontal(child: View, left: Int, dx: Int): Int =
            if (isLeftDrawerView(child)) {
                left.coerceIn(-getViewHorizontalDragRange(child)..0)
            } else {
                val width = width
                left.coerceIn(width - getViewHorizontalDragRange(child)..width)
            }

        override fun clampViewPositionVertical(child: View, top: Int, dy: Int): Int = child.top
    }

    class LayoutParams : MarginLayoutParams {
        var gravity = Gravity.NO_GRAVITY
        var offset = 0f
        var isOpen = false

        constructor(context: Context, attrs: AttributeSet?) : super(context, attrs) {
            gravity = context.obtainStyledAttributes(attrs, ATTRS)
                .use { it.getInt(0, Gravity.NO_GRAVITY) }
        }

        constructor(width: Int, height: Int) : super(width, height)

        constructor(width: Int, height: Int, gravity: Int) : this(width, height) {
            this.gravity = gravity
        }

        constructor(source: LayoutParams) : super(source) {
            gravity = source.gravity
            offset = source.offset
            isOpen = source.isOpen
        }

        constructor(source: MarginLayoutParams) : super(source)

        constructor(source: ViewGroup.LayoutParams) : super(source)

        companion object {
            private val ATTRS = intArrayOf(android.R.attr.layout_gravity)
        }
    }
}
