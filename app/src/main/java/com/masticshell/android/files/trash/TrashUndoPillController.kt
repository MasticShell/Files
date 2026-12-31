/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.trash

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.masticshell.android.files.R

/**
 * Controls the 5-second floating Undo pill shown right after moving local files to Trash.
 * Auto-dismiss is driven by an explicit main-looper Handler timer (independent of system
 * animator_duration_scale so Accessibility "Remove animations" or battery saver never
 * dismiss the pill on frame 0), paired with a monotonic generation token.
 */
class TrashUndoPillController(private val pillView: View) {
    private val messageText: TextView = pillView.findViewById(R.id.trashUndoMessage)
    private val undoButton: View = pillView.findViewById(R.id.trashUndoButton)
    private val countdownBar: View = pillView.findViewById(R.id.trashUndoCountdownBar)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var dismissRunnable: Runnable? = null
    private var countdownAnimator: ObjectAnimator? = null
    private var pendingEntries: List<TrashEntry> = emptyList()
    private var undoAction: ((List<TrashEntry>) -> Unit)? = null
    private var generation: Int = 0

    var isShowing: Boolean = false
        private set

    var onVisibilityChanged: ((Boolean) -> Unit)? = null

    init {
        undoButton.setOnClickListener {
            val entries = pendingEntries
            val action = undoAction
            dismiss(immediate = false)
            if (entries.isNotEmpty()) {
                action?.invoke(entries)
            }
        }
        pillView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                cancelPendingDismiss()
                countdownAnimator?.removeAllListeners()
                countdownAnimator?.cancel()
                countdownAnimator = null
            }
        })
    }

    private fun cancelPendingDismiss() {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissRunnable = null
    }

    private fun setShowing(showing: Boolean) {
        if (isShowing == showing) return
        isShowing = showing
        onVisibilityChanged?.invoke(showing)
    }

    fun show(
        message: CharSequence,
        entries: List<TrashEntry>,
        onUndo: (List<TrashEntry>) -> Unit
    ) {
        val currentGen = ++generation
        cancelPendingDismiss()
        countdownAnimator?.removeAllListeners()
        countdownAnimator?.cancel()
        countdownAnimator = null

        pillView.animate().setListener(null).withEndAction(null).cancel()

        pendingEntries = entries
        undoAction = onUndo
        messageText.text = message

        pillView.isVisible = true
        pillView.bringToFront()
        setShowing(true)

        val animatorsEnabled = ValueAnimator.areAnimatorsEnabled()
        if (animatorsEnabled) {
            pillView.alpha = 0f
            pillView.translationY = pillView.resources.displayMetrics.density * 24f
            pillView.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(170L)
                .setInterpolator(FastOutSlowInInterpolator())
                .setListener(null)
                .withEndAction {
                    if (generation == currentGen) {
                        pillView.isVisible = true
                        pillView.alpha = 1f
                        pillView.translationY = 0f
                    }
                }
                .start()
        } else {
            pillView.alpha = 1f
            pillView.translationY = 0f
        }

        countdownBar.pivotX = 0f
        countdownBar.scaleX = 1f
        countdownBar.isVisible = animatorsEnabled
        if (animatorsEnabled) {
            countdownAnimator = ObjectAnimator.ofFloat(countdownBar, View.SCALE_X, 1f, 0f).apply {
                duration = DURATION_MS
                interpolator = LinearInterpolator()
                start()
            }
        }

        val runnable = Runnable {
            if (generation == currentGen) {
                dismiss(immediate = false)
            }
        }
        dismissRunnable = runnable
        mainHandler.postDelayed(runnable, DURATION_MS)
    }

    fun dismiss(immediate: Boolean = false) {
        val currentGen = ++generation
        cancelPendingDismiss()
        countdownAnimator?.removeAllListeners()
        countdownAnimator?.cancel()
        countdownAnimator = null
        pendingEntries = emptyList()
        undoAction = null
        pillView.animate().setListener(null).withEndAction(null).cancel()

        if (immediate || !pillView.isVisible || !ValueAnimator.areAnimatorsEnabled()) {
            pillView.isVisible = false
            pillView.alpha = 1f
            pillView.translationY = 0f
            setShowing(false)
            return
        }
        val offset = pillView.resources.displayMetrics.density * 20f
        pillView.animate()
            .alpha(0f)
            .translationY(offset)
            .setDuration(140L)
            .setInterpolator(FastOutSlowInInterpolator())
            .setListener(null)
            .withEndAction {
                if (generation == currentGen) {
                    pillView.isVisible = false
                    pillView.alpha = 1f
                    pillView.translationY = 0f
                    setShowing(false)
                }
            }
            .start()
    }

    companion object {
        internal const val DURATION_MS = 5000L
    }
}
