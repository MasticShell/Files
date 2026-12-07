/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.shape.CornerFamily
import com.google.android.material.shape.ShapeAppearanceModel
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.PdfThumbnailItemBinding
import com.masticshell.android.files.databinding.PdfThumbnailsBottomSheetBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Shows a responsive, inset Material 3 BottomSheet grid of PDF page thumbnails with
 * 28dp rounded top corners, horizontal side breathing room, deterministic height (no top jump),
 * cancelable lazy rendering, and a tonal pill indicator for the current page.
 */
object PdfThumbnailsSheet {
    fun show(
        context: Context,
        engine: PdfDocumentEngine,
        scope: CoroutineScope,
        currentPageIndex: Int,
        onPageSelected: (Int) -> Unit
    ): BottomSheetDialog {
        val dm = context.resources.displayMetrics
        val density = dm.density
        val isNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val isLandscape = context.resources.configuration.orientation ==
            Configuration.ORIENTATION_LANDSCAPE

        // Fixed deterministic height computed from full edge-to-edge window bounds BEFORE show()
        // so BottomSheetBehavior extends seamlessly behind the gesture bar with zero top jump.
        val fullHeightPx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            (context as? Activity)?.windowManager?.currentWindowMetrics?.bounds?.height()
                ?: dm.heightPixels
        } else {
            dm.heightPixels
        }
        val sheetHeight = (fullHeightPx * if (isLandscape) 0.86f else 0.78f).roundToInt()

        val dialog = BottomSheetDialog(context)
        val hostFlags = (context as? Activity)?.window?.attributes?.flags ?: 0
        dialog.window?.let { win ->
            if ((hostFlags and WindowManager.LayoutParams.FLAG_SECURE) != 0) {
                win.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            WindowCompat.setDecorFitsSystemWindows(win, false)
            @Suppress("DEPRECATION")
            win.statusBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            win.navigationBarColor = Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                win.isNavigationBarContrastEnforced = false
            }
            WindowInsetsControllerCompat(win, win.decorView).apply {
                isAppearanceLightStatusBars = !isNight
                isAppearanceLightNavigationBars = !isNight
            }
        }

        val binding = PdfThumbnailsBottomSheetBinding.inflate(LayoutInflater.from(context))

        // Rounded 28dp TOP corners only, flush with the bottom, inset 10dp on left & right.
        val topCornerPx = 28f * density
        binding.sheetCard.shapeAppearanceModel = ShapeAppearanceModel.builder()
            .setTopLeftCorner(CornerFamily.ROUNDED, topCornerPx)
            .setTopRightCorner(CornerFamily.ROUNDED, topCornerPx)
            .setBottomLeftCorner(CornerFamily.ROUNDED, 0f)
            .setBottomRightCorner(CornerFamily.ROUNDED, 0f)
            .build()

        // Rounded pill drag handle
        val handleColor = resolveAttr(
            context,
            com.google.android.material.R.attr.colorOutlineVariant,
            if (isNight) 0xFF494D57.toInt() else 0xFFC4C7C5.toInt()
        )
        binding.dragHandle.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(handleColor)
            cornerRadius = 2f * density
        }

        // Circular tonal close button matching Md3ActionSheetDialog
        val closeBg = resolveAttr(
            context,
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
            if (isNight) 0xFF282D37.toInt() else 0xFFE3EBF6.toInt()
        )
        val textPrimary = resolveAttr(
            context,
            android.R.attr.textColorPrimary,
            if (isNight) 0xFFE3E2E6.toInt() else 0xFF1B1B1F.toInt()
        )
        val rippleColor = ColorUtils.setAlphaComponent(textPrimary, if (isNight) 34 else 22)
        val circleBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(closeBg)
        }
        val circleMask = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        binding.thumbnailsCloseButton.background =
            RippleDrawable(ColorStateList.valueOf(rippleColor), circleBg, circleMask)

        val baseBottomPad = (20f * density).roundToInt()
        dialog.setContentView(
            binding.root,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, sheetHeight)
        )

        fun applyBottomInsetsOnlyToList(insets: WindowInsetsCompat) {
            val nav = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.thumbnailsRecyclerView.updatePadding(bottom = baseBottomPad + nav.bottom)
        }

        var insetsWired = false
        fun configureSheetContainer() {
            dialog.window?.let { win ->
                WindowCompat.setDecorFitsSystemWindows(win, false)
                win.setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            // Strip fitsSystemWindows & bottom padding from BottomSheetDialog's wrappers so
            // sheetCard reaches the very bottom pixel behind the navigation gesture bar.
            dialog.findViewById<View>(com.google.android.material.R.id.container)?.let { c ->
                c.fitsSystemWindows = false
                c.setPadding(0, 0, 0, 0)
                if (!insetsWired) {
                    ViewCompat.setOnApplyWindowInsetsListener(c) { v, insets ->
                        v.setPadding(0, 0, 0, 0)
                        applyBottomInsetsOnlyToList(insets)
                        insets
                    }
                }
            }
            dialog.findViewById<View>(com.google.android.material.R.id.coordinator)?.let { coord ->
                coord.fitsSystemWindows = false
                coord.setPadding(0, 0, 0, 0)
                if (!insetsWired) {
                    ViewCompat.setOnApplyWindowInsetsListener(coord) { v, insets ->
                        v.setPadding(0, 0, 0, 0)
                        applyBottomInsetsOnlyToList(insets)
                        insets
                    }
                }
            }
            val sheet = dialog.findViewById<View>(
                com.google.android.material.R.id.design_bottom_sheet
            ) ?: return
            sheet.fitsSystemWindows = false
            sheet.background = null
            sheet.elevation = 0f
            sheet.setPadding(0, 0, 0, 0)
            // Replace BottomSheetBehavior's paddingBottomSystemWindowInsets listener once.
            if (!insetsWired) {
                ViewCompat.setOnApplyWindowInsetsListener(sheet) { v, insets ->
                    v.setPadding(0, 0, 0, 0)
                    applyBottomInsetsOnlyToList(insets)
                    insets
                }
                insetsWired = true
            }
            val lp = sheet.layoutParams
            if (lp.height != sheetHeight) {
                lp.height = sheetHeight
                sheet.layoutParams = lp
            }
            val behavior = BottomSheetBehavior.from(sheet)
            behavior.isGestureInsetBottomIgnored = true
            behavior.isFitToContents = true
            behavior.skipCollapsed = true
            behavior.peekHeight = sheetHeight
            behavior.maxHeight = sheetHeight
            behavior.isDraggable = true
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            ViewCompat.getRootWindowInsets(sheet)?.let(::applyBottomInsetsOnlyToList)
            sheet.requestLayout()
        }
        configureSheetContainer()

        val spanCount = if (isLandscape) 5 else 3
        val gridLayoutManager = GridLayoutManager(context, spanCount)
        binding.thumbnailsRecyclerView.layoutManager = gridLayoutManager
        binding.thumbnailsRecyclerView.setHasFixedSize(true)
        binding.thumbnailsTitle.text = context.getString(
            R.string.pdf_viewer_thumbnails_title_format,
            engine.pageCount
        )

        // Adapt thumbnail height to the document's page aspect ratio so landscape PDFs look crisp too.
        val firstSz = engine.getPageSizeSnapshot(currentPageIndex.coerceIn(0, engine.pageCount - 1))
        val innerWidthPx = (dm.widthPixels - (40f * density)).coerceAtLeast(240f)
        val cellWidthPx = (innerWidthPx / spanCount) - (12f * density)
        val ratio = firstSz.heightPt.toFloat() / max(1, firstSz.widthPt).toFloat()
        val thumbHeightPx = (cellWidthPx * ratio).roundToInt()
            .coerceIn((88f * density).roundToInt(), (176f * density).roundToInt())
        val thumbWidthPx = cellWidthPx.roundToInt().coerceIn(140, 340)

        val activeJobs = mutableSetOf<Job>()
        val adapter = ThumbnailAdapter(
            context = context,
            engine = engine,
            scope = scope,
            thumbWidthPx = thumbWidthPx,
            thumbHeightPx = thumbHeightPx,
            currentPageIndex = currentPageIndex,
            activeJobs = activeJobs,
            onClick = { pageIdx ->
                dialog.dismiss()
                onPageSelected(pageIdx)
            }
        )
        binding.thumbnailsRecyclerView.adapter = adapter
        val targetPos = currentPageIndex.coerceIn(0, engine.pageCount - 1)
        gridLayoutManager.scrollToPositionWithOffset(targetPos, (32f * density).roundToInt())
        binding.thumbnailsCloseButton.setOnClickListener { dialog.dismiss() }

        dialog.setOnDismissListener {
            // Snapshot before cancelling because invokeOnCompletion mutates activeJobs synchronously.
            activeJobs.toList().forEach { it.cancel() }
            activeJobs.clear()
        }
        dialog.setOnShowListener {
            configureSheetContainer()
            binding.root.post { configureSheetContainer() }
        }
        dialog.show()
        return dialog
    }

    private fun resolveAttr(context: Context, attr: Int, fallback: Int): Int {
        val ta = context.obtainStyledAttributes(intArrayOf(attr))
        return try {
            ta.getColor(0, fallback)
        } finally {
            ta.recycle()
        }
    }

    private class ThumbnailAdapter(
        context: Context,
        private val engine: PdfDocumentEngine,
        private val scope: CoroutineScope,
        private val thumbWidthPx: Int,
        private val thumbHeightPx: Int,
        private val currentPageIndex: Int,
        private val activeJobs: MutableSet<Job>,
        private val onClick: (Int) -> Unit
    ) : RecyclerView.Adapter<ThumbnailAdapter.VH>() {

        private val density = context.resources.displayMetrics.density
        private val colorPrimary = resolveAttr(
            context, androidx.appcompat.R.attr.colorPrimary, 0xFF0B57D0.toInt()
        )
        private val colorSecondaryContainer = resolveAttr(
            context, com.google.android.material.R.attr.colorSecondaryContainer, 0xFFC2E7FF.toInt()
        )
        private val colorOnSecondaryContainer = resolveAttr(
            context, com.google.android.material.R.attr.colorOnSecondaryContainer, 0xFF001D35.toInt()
        )
        private val colorOutline = resolveAttr(
            context, com.google.android.material.R.attr.colorOutlineVariant, 0xFFC4C7C5.toInt()
        )
        private val colorOnSurfaceVar = resolveAttr(
            context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF5F6368.toInt()
        )

        class VH(val binding: PdfThumbnailItemBinding) : RecyclerView.ViewHolder(binding.root) {
            var renderJob: Job? = null
            var boundPage: Int = -1
        }

        override fun getItemCount(): Int = engine.pageCount

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val binding = PdfThumbnailItemBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            binding.thumbImage.layoutParams = binding.thumbImage.layoutParams.apply {
                height = thumbHeightPx
            }
            return VH(binding)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.renderJob?.cancel()
            holder.boundPage = position
            val isCurrent = position == currentPageIndex
            holder.binding.thumbPageNumber.text = (position + 1).toString()
            if (isCurrent) {
                holder.binding.thumbPageNumber.setTextColor(colorOnSecondaryContainer)
                holder.binding.thumbPageNumber.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(colorSecondaryContainer)
                    cornerRadius = 10f * density
                }
            } else {
                holder.binding.thumbPageNumber.setTextColor(colorOnSurfaceVar)
                holder.binding.thumbPageNumber.background = null
            }
            holder.binding.thumbCard.strokeWidth =
                ((if (isCurrent) 2.5f else 0.75f) * density).roundToInt().coerceAtLeast(1)
            holder.binding.thumbCard.strokeColor = if (isCurrent) colorPrimary else colorOutline
            holder.binding.root.setOnClickListener { onClick(position) }

            // Never bind multi-megabyte full-resolution pageCache bitmaps into small thumbnail cells.
            val cached = engine.getCachedThumbnail(position)
            if (cached != null && !cached.isRecycled) {
                holder.binding.thumbImage.setImageBitmap(cached)
            } else {
                holder.binding.thumbImage.setImageDrawable(null)
                holder.binding.thumbImage.setBackgroundColor(Color.WHITE)
                val job = scope.launch {
                    val bmp = engine.renderThumbnail(position, thumbWidthPx)
                    if (bmp != null && !bmp.isRecycled && holder.boundPage == position) {
                        holder.binding.thumbImage.setImageBitmap(bmp)
                    }
                }
                holder.renderJob = job
                activeJobs += job
                job.invokeOnCompletion { activeJobs -= job }
            }
        }

        override fun onViewRecycled(holder: VH) {
            super.onViewRecycled(holder)
            holder.renderJob?.cancel()
            holder.renderJob = null
            holder.boundPage = -1
            holder.binding.thumbImage.setImageDrawable(null)
        }
    }
}
