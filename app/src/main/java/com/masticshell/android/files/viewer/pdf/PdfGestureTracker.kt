/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.content.Context
import android.graphics.PointF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Three-detector gesture state machine directly modeled on Google Drive / AndroidX
 * `androidx.pdf.view.GestureTracker`:
 * - `moveDetector` (without double-tap listener) enables simultaneous 2-finger pinch + pan.
 * - `zoomDetector` supports both 2-finger pinch and 1-finger quick-scale (double-tap + drag),
 *   with an anti-accidental-quick-scale guard after rapid consecutive scroll swipes.
 * - `doubleTapDetector` defers double-tap execution until ACTION_UP so double-tap-and-drag
 *   cleanly upgrades into 1-finger quick-scale without triggering a double-tap zoom jump.
 * - Suppresses phantom velocity/flings when transitioning from 2 fingers down to 1 finger.
 */
internal class PdfGestureTracker(context: Context) {

    enum class Gesture {
        TOUCH,
        FIRST_TAP,
        SINGLE_TAP,
        DOUBLE_TAP,
        LONG_PRESS,
        DRAG,
        DRAG_X,
        DRAG_Y,
        FLING,
        ZOOM;

        fun supersedes(other: Gesture?): Boolean {
            if (other == this) return false
            if (other == null || other == TOUCH) return true
            if (other == FIRST_TAP) return this != TOUCH
            if (other == DOUBLE_TAP) {
                return this == DRAG || this == DRAG_X || this == DRAG_Y || this == ZOOM
            }
            return when (this) {
                FLING, ZOOM -> true
                else -> other == LONG_PRESS
            }
        }
    }

    interface Delegate {
        fun onGestureStart(event: MotionEvent) {}
        fun onGestureEnd(gesture: Gesture?) {}
        fun onDown(event: MotionEvent): Boolean = true
        fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean = false
        fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean = false
        fun onSingleTapConfirmed(event: MotionEvent): Boolean = false
        fun onDoubleTapConfirmed(event: MotionEvent): Boolean = false
        fun onLongPress(event: MotionEvent) {}
        fun onScaleBegin(detector: ScaleGestureDetector, isQuickScale: Boolean): Boolean = true
        fun onScale(detector: ScaleGestureDetector, isQuickScale: Boolean): Boolean = true
        fun onScaleEnd(detector: ScaleGestureDetector, isQuickScale: Boolean) {}
    }

    var delegate: Delegate? = null

    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private val internalListener = InternalListener()
    private val zoomDetector = ScaleGestureDetector(context, internalListener).apply {
        isQuickScaleEnabled = true
    }
    private val moveDetector = GestureDetector(context, internalListener).apply {
        setOnDoubleTapListener(null)
    }
    private val doubleTapDetector = GestureDetector(context, GestureDetector.SimpleOnGestureListener()).apply {
        setOnDoubleTapListener(internalListener)
    }

    private var tracking = false
    private val touchDown = PointF()
    private var lastUpTimeMs = 0L
    private var lastUpGesture: Gesture? = null
    private var detectedGesture: Gesture? = null
    private var lastPointerCount = 0
    private var currentPointerCount = 0
    private var suppressNextMoveScroll = false

    var isScaling: Boolean = false
        private set
    var isQuickScaleActive: Boolean = false
        private set
    var hadScalingInGesture: Boolean = false
        private set
    var hadMultiTouchInGesture: Boolean = false
        private set

    fun feed(event: MotionEvent): Boolean {
        val action = event.actionMasked
        currentPointerCount = event.pointerCount

        if (action == MotionEvent.ACTION_DOWN) {
            tracking = true
            touchDown.set(event.x, event.y)
            detectedGesture = Gesture.TOUCH
            isScaling = false
            isQuickScaleActive = false
            hadScalingInGesture = false
            hadMultiTouchInGesture = false
            suppressNextMoveScroll = false
            lastPointerCount = 1
            delegate?.onGestureStart(event)
        } else if (!tracking) {
            tracking = true
            touchDown.set(event.x, event.y)
            detectedGesture = Gesture.TOUCH
            isScaling = false
            isQuickScaleActive = false
            hadScalingInGesture = false
            hadMultiTouchInGesture = false
            suppressNextMoveScroll = false
            delegate?.onGestureStart(event)
        }

        if (event.pointerCount >= 2) {
            if (!hadMultiTouchInGesture) {
                hadMultiTouchInGesture = true
                // Cancel any pending single-finger double-tap/long-press timers inside doubleTapDetector.
                val cancelEvent = MotionEvent.obtain(event)
                cancelEvent.action = MotionEvent.ACTION_CANCEL
                doubleTapDetector.onTouchEvent(cancelEvent)
                cancelEvent.recycle()
            }
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            suppressNextMoveScroll = true
        }

        // Feed zoom detector FIRST (skip only on rapid consecutive scroll swipes that could
        // falsely trigger Android's quick-scale detector).
        if (!shouldSkipZoomDetector(event)) {
            zoomDetector.onTouchEvent(event)
        }

        if (isScaling) {
            suppressNextMoveScroll = true
        }

        // Feed move detector: skip during active scaling (2-finger pan is handled cleanly inside
        // onScale with exact prevFocus -> curFocus delta, preventing velocity accumulation and
        // 2->1 finger lift jumps!). Feed ACTION_POINTER_UP so GestureDetector resets its internal
        // focal coordinates cleanly while suppressNextMoveScroll absorbs any transition delta.
        if (!isScaling) {
            moveDetector.onTouchEvent(event)
        }

        // Separate double-tap detector (only meaningful for single-finger gestures).
        if (!hadMultiTouchInGesture) {
            doubleTapDetector.onTouchEvent(event)
        }

        if (action == MotionEvent.ACTION_UP) {
            if (detectedGesture == Gesture.DOUBLE_TAP && !hadScalingInGesture && !hadMultiTouchInGesture) {
                delegate?.onDoubleTapConfirmed(event)
            }
            lastUpTimeMs = event.eventTime
            lastUpGesture = detectedGesture
            endGesture()
        } else if (action == MotionEvent.ACTION_CANCEL) {
            isScaling = false
            isQuickScaleActive = false
            endGesture()
        }

        lastPointerCount = event.pointerCount
        return true
    }

    private fun endGesture() {
        val finished = detectedGesture
        tracking = false
        isScaling = false
        isQuickScaleActive = false
        delegate?.onGestureEnd(finished)
    }

    private fun markDetected(gesture: Gesture) {
        if (gesture.supersedes(detectedGesture)) {
            detectedGesture = gesture
        }
    }

    /**
     * Exact androidx.pdf guard: two quick scroll swipes starting near the same spot within
     * [doubleTapTimeout] can trick Android's ScaleGestureDetector into entering quick-scale.
     */
    private fun shouldSkipZoomDetector(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_DOWN) return false
        val prev = lastUpGesture ?: return false
        if (prev !in SCROLL_GESTURES) return false
        return (event.eventTime - lastUpTimeMs) < doubleTapTimeout
    }

    private inner class InternalListener :
        GestureDetector.SimpleOnGestureListener(),
        ScaleGestureDetector.OnScaleGestureListener {

        override fun onDown(e: MotionEvent): Boolean = delegate?.onDown(e) ?: true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (!hadScalingInGesture && !hadMultiTouchInGesture) {
                markDetected(Gesture.FIRST_TAP)
            }
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (tracking || lastUpGesture != Gesture.FIRST_TAP || hadScalingInGesture || hadMultiTouchInGesture) {
                return false
            }
            lastUpGesture = Gesture.SINGLE_TAP
            return delegate?.onSingleTapConfirmed(e) ?: false
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (!hadMultiTouchInGesture && !hadScalingInGesture) {
                markDetected(Gesture.DOUBLE_TAP)
            }
            return true
        }

        override fun onScroll(
            e1: MotionEvent?,
            e2: MotionEvent,
            distanceX: Float,
            distanceY: Float
        ): Boolean {
            if (isScaling) return false
            // Never leak scroll deltas during 1-finger quick-scale entry or when reversing
            // back across ScaleGestureDetector's ±touchSlop band.
            if (detectedGesture == Gesture.DOUBLE_TAP || (hadScalingInGesture && !hadMultiTouchInGesture)) {
                return false
            }
            // Absorb the single transition frame after pointer count changes or pinch ends
            // so GestureDetector's focal reset never causes a 2->1 finger jump.
            if (suppressNextMoveScroll) {
                suppressNextMoveScroll = false
                return false
            }
            val dx = abs(e2.x - touchDown.x)
            val dy = abs(e2.y - touchDown.y)
            when {
                dx > touchSlop && dx > dy -> markDetected(Gesture.DRAG_X)
                dy > touchSlop && dy > 3f * dx -> markDetected(Gesture.DRAG_Y)
                hypot(dx.toDouble(), dy.toDouble()) > touchSlop -> markDetected(Gesture.DRAG)
            }
            return delegate?.onScroll(e1, e2, distanceX, distanceY) ?: false
        }

        override fun onFling(
            e1: MotionEvent?,
            e2: MotionEvent,
            velocityX: Float,
            velocityY: Float
        ): Boolean {
            // Never launch a phantom fling right after a 2-finger pinch or 1-finger quick-scale!
            if (isScaling || hadScalingInGesture || hadMultiTouchInGesture) {
                return false
            }
            markDetected(Gesture.FLING)
            return delegate?.onFling(e1, e2, velocityX, velocityY) ?: false
        }

        override fun onLongPress(e: MotionEvent) {
            if (isScaling || hadScalingInGesture || hadMultiTouchInGesture || detectedGesture == Gesture.DOUBLE_TAP) {
                return
            }
            markDetected(Gesture.LONG_PRESS)
            delegate?.onLongPress(e)
        }

        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            val quickScale = currentPointerCount == 1 && !hadMultiTouchInGesture
            isScaling = true
            isQuickScaleActive = quickScale
            hadScalingInGesture = true
            markDetected(Gesture.ZOOM)
            return delegate?.onScaleBegin(detector, quickScale) ?: true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            return delegate?.onScale(detector, isQuickScaleActive) ?: true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            val wasQuick = isQuickScaleActive
            isScaling = false
            isQuickScaleActive = false
            suppressNextMoveScroll = true
            delegate?.onScaleEnd(detector, wasQuick)
        }
    }

    companion object {
        private val SCROLL_GESTURES = setOf(
            Gesture.DRAG,
            Gesture.DRAG_X,
            Gesture.DRAG_Y,
            Gesture.FLING
        )
    }
}
