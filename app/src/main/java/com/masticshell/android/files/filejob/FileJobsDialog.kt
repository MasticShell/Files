/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.filejob

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import com.google.android.material.card.MaterialCardView
import com.masticshell.android.files.R
import com.masticshell.android.files.util.getColorByAttr
import kotlin.math.min

/**
 * Centered Material 3 floating dialog listing active file transfers (copy, move, archive, etc.)
 * with live in-place progress updates, Pause / Resume, and Cancel pill buttons.
 */
object FileJobsDialog {

    private class ActionPill(
        val card: MaterialCardView,
        val icon: ImageView,
        val label: TextView
    )

    private class JobViewHolder(
        val jobId: Int,
        val card: MaterialCardView,
        val title: TextView,
        val pctView: TextView,
        val statusView: TextView,
        val bar: ProgressBar,
        val btnRow: LinearLayout,
        val pausePill: ActionPill,
        val cancelPill: ActionPill
    ) {
        fun bind(context: Context, job: FileJobSnapshot) {
            if (title.text.toString() != job.title) {
                title.text = job.title
            }
            val pct = job.percent
            if (pct >= 0) {
                pctView.isVisible = true
                val pctStr = "$pct%"
                if (pctView.text.toString() != pctStr) {
                    pctView.text = pctStr
                }
            } else {
                pctView.isVisible = false
            }

            val statusParts = mutableListOf<String>()
            if (job.isPaused) {
                statusParts += context.getString(R.string.transfers_paused_status)
            }
            if (!job.text.isNullOrBlank()) {
                statusParts += job.text
            }
            if (statusParts.isNotEmpty()) {
                statusView.isVisible = true
                val statusStr = statusParts.joinToString(" • ")
                if (statusView.text.toString() != statusStr) {
                    statusView.text = statusStr
                }
            } else {
                statusView.isVisible = false
            }

            val wantIndeterminate = job.indeterminate && !job.isPaused
            if (bar.isIndeterminate != wantIndeterminate) {
                bar.isIndeterminate = wantIndeterminate
            }
            if (!job.indeterminate && job.max > 0) {
                if (bar.max != job.max) bar.max = job.max
                if (bar.progress != job.progress) bar.progress = job.progress
            }

            btnRow.isVisible = job.showCancel
            if (job.showCancel) {
                val wantIcon = if (job.isPaused) {
                    R.drawable.ic_play_arrow_white_24dp
                } else {
                    R.drawable.ic_pause_white_24dp
                }
                if (pausePill.icon.tag != wantIcon) {
                    pausePill.icon.setImageResource(wantIcon)
                    pausePill.icon.tag = wantIcon
                }
                val wantLabel = context.getString(
                    if (job.isPaused) R.string.transfers_resume else R.string.transfers_pause
                )
                if (pausePill.label.text.toString() != wantLabel) {
                    pausePill.label.text = wantLabel
                }
            }
        }
    }

    fun show(context: Context, lifecycleOwner: LifecycleOwner): Dialog {
        val d = context.resources.displayMetrics.density
        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val rootCard = MaterialCardView(context).apply {
            radius = 28f * d
            cardElevation = 8f * d
            strokeWidth = (1f * d).toInt()
            strokeColor = resolveColor(context, com.google.android.material.R.attr.colorOutlineVariant)
            setCardBackgroundColor(
                resolveColor(context, com.google.android.material.R.attr.colorSurfaceContainerHigh)
            )
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (18 * d).toInt(), (18 * d).toInt(), (18 * d).toInt())
        }

        // Header row
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((4 * d).toInt(), 0, 0, (12 * d).toInt())
        }
        val titleView = TextView(context).apply {
            text = context.getString(R.string.transfers_title)
            textSize = 18f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(resolveColor(context, android.R.attr.textColorPrimary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeCard = MaterialCardView(context).apply {
            val sz = (36 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            radius = sz / 2f
            cardElevation = 0f
            strokeWidth = 0
            isClickable = true
            isFocusable = true
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setCardBackgroundColor(
                resolveColor(context, com.google.android.material.R.attr.colorSurfaceContainerHighest)
            )
            setOnClickListener { dialog.dismiss() }
            addView(ImageView(context).apply {
                val isz = (18 * d).toInt()
                layoutParams = FrameLayout.LayoutParams(isz, isz, Gravity.CENTER)
                setImageResource(R.drawable.close_icon_control_normal_24dp)
                isClickable = false
                isFocusable = false
            })
        }
        header.addView(titleView)
        header.addView(closeCard)
        container.addView(header)

        val scroll = NestedScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val listLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(listLayout)
        container.addView(scroll)

        val emptyText = TextView(context).apply {
            text = context.getString(R.string.transfers_empty)
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(resolveColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(0, (24 * d).toInt(), 0, (24 * d).toInt())
            isVisible = false
        }
        container.addView(emptyText)

        rootCard.addView(container)
        dialog.setContentView(rootCard)

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val dm = context.resources.displayMetrics
            val maxW = min((dm.widthPixels * 0.92f).toInt(), (420 * d).toInt())
            setLayout(maxW, WindowManager.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
            setDimAmount(0.45f)
        }

        // Update job cards IN PLACE so live progress ticks never destroy pill buttons mid-tap.
        val holders = LinkedHashMap<Int, JobViewHolder>()
        val observer = Observer<List<FileJobSnapshot>> { jobs ->
            emptyText.isVisible = jobs.isEmpty()
            scroll.isVisible = jobs.isNotEmpty()
            val activeIds = jobs.mapTo(HashSet(jobs.size)) { it.id }
            val iter = holders.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.key !in activeIds) {
                    listLayout.removeView(entry.value.card)
                    iter.remove()
                }
            }
            for (job in jobs) {
                val existing = holders[job.id]
                if (existing != null) {
                    existing.bind(context, job)
                } else {
                    val created = createJobViewHolder(context, job, d)
                    created.bind(context, job)
                    holders[job.id] = created
                    listLayout.addView(created.card)
                }
            }
        }
        FileJobService.activeJobsLiveData.observe(lifecycleOwner, observer)
        dialog.setOnDismissListener {
            FileJobService.activeJobsLiveData.removeObserver(observer)
            holders.clear()
        }

        dialog.show()
        return dialog
    }

    private fun createJobViewHolder(
        context: Context,
        job: FileJobSnapshot,
        d: Float
    ): JobViewHolder {
        val card = MaterialCardView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * d).toInt()
            }
            radius = 18f * d
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(
                resolveColor(context, com.google.android.material.R.attr.colorSurfaceContainerLow)
            )
        }

        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(context).apply {
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(resolveColor(context, android.R.attr.textColorPrimary))
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topRow.addView(title)

        val pctView = TextView(context).apply {
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(resolveColor(context, androidx.appcompat.R.attr.colorPrimary))
            setPadding((8 * d).toInt(), 0, 0, 0)
            isVisible = false
        }
        topRow.addView(pctView)
        inner.addView(topRow)

        val statusView = TextView(context).apply {
            textSize = 12f
            setTextColor(
                resolveColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant)
            )
            setPadding(0, (3 * d).toInt(), 0, 0)
            isVisible = false
        }
        inner.addView(statusView)

        val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (10 * d).toInt()
            ).apply {
                topMargin = (8 * d).toInt()
            }
            progressTintList = ColorStateList.valueOf(
                resolveColor(context, androidx.appcompat.R.attr.colorPrimary)
            )
            indeterminateTintList = ColorStateList.valueOf(
                resolveColor(context, androidx.appcompat.R.attr.colorPrimary)
            )
        }
        inner.addView(bar)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (12 * d).toInt()
            }
        }

        val jobId = job.id
        val pausePill = buildActionPill(
            context = context,
            d = d,
            iconRes = if (job.isPaused) R.drawable.ic_play_arrow_white_24dp
            else R.drawable.ic_pause_white_24dp,
            labelText = context.getString(
                if (job.isPaused) R.string.transfers_resume else R.string.transfers_pause
            ),
            bgAttr = com.google.android.material.R.attr.colorSecondaryContainer,
            fgAttr = com.google.android.material.R.attr.colorOnSecondaryContainer
        ) {
            FileJobService.togglePauseJob(jobId)
        }
        (pausePill.card.layoutParams as LinearLayout.LayoutParams).marginEnd = (8 * d).toInt()

        val cancelPill = buildActionPill(
            context = context,
            d = d,
            iconRes = R.drawable.close_icon_white_24dp,
            labelText = context.getString(android.R.string.cancel),
            bgAttr = com.google.android.material.R.attr.colorSurfaceContainerHighest,
            fgAttr = android.R.attr.textColorPrimary
        ) {
            FileJobService.cancelJob(jobId)
        }

        btnRow.addView(pausePill.card)
        btnRow.addView(cancelPill.card)
        inner.addView(btnRow)

        card.addView(inner)
        return JobViewHolder(
            jobId = jobId,
            card = card,
            title = title,
            pctView = pctView,
            statusView = statusView,
            bar = bar,
            btnRow = btnRow,
            pausePill = pausePill,
            cancelPill = cancelPill
        )
    }

    private fun buildActionPill(
        context: Context,
        d: Float,
        iconRes: Int,
        labelText: String,
        @AttrRes bgAttr: Int,
        @AttrRes fgAttr: Int,
        onClick: () -> Unit
    ): ActionPill {
        val fg = resolveColor(context, fgAttr)
        val iconView = ImageView(context).apply {
            val s = (18 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(s, s)
            setImageResource(iconRes)
            tag = iconRes
            imageTintList = ColorStateList.valueOf(fg)
            isClickable = false
            isFocusable = false
        }
        val labelView = TextView(context).apply {
            text = labelText
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(fg)
            setPadding((7 * d).toInt(), 0, 0, 0)
            isSingleLine = true
            isClickable = false
            isFocusable = false
            setTextIsSelectable(false)
        }
        val contentRow = LinearLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding((15 * d).toInt(), 0, (17 * d).toInt(), 0)
            isClickable = false
            isFocusable = false
            addView(iconView)
            addView(labelView)
        }
        val card = MaterialCardView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                (42 * d).toInt()
            )
            minimumWidth = (96 * d).toInt()
            radius = 21f * d
            cardElevation = 0f
            strokeWidth = 0
            isClickable = true
            isFocusable = true
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setCardBackgroundColor(resolveColor(context, bgAttr))
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(fg, 44))
            setOnClickListener { onClick() }
            addView(contentRow)
        }
        return ActionPill(card, iconView, labelView)
    }

    private fun resolveColor(context: Context, @AttrRes attr: Int): Int =
        context.getColorByAttr(attr)
}
