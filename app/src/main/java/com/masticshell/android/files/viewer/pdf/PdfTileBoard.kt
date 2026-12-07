/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.graphics.Bitmap
import android.graphics.RectF
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Spatial 800x800 px tile grid for a single zoomed PDF page, modeled on AndroidX `TileBoard`
 * (`androidx.pdf.view.BitmapFetcher`):
 * - Instantiates and caches ONLY the tiles intersecting the visible viewport (+ small overscan).
 * - Preserves already-rendered tiles during zoomed panning (only renders newly exposed edges!).
 * - Immediately cancels jobs and releases bitmaps for tiles that scroll off-screen.
 * - Enforces a strict per-page tile cap so 25x vector zoom stays sharp with bounded memory.
 */
internal class PdfPageTileBoard(
    val pageIndex: Int,
    val pageWidthPt: Float,
    val pageHeightPt: Float,
    val scaledPageWidthPx: Int,
    val scaledPageHeightPx: Int,
    val renderedScale: Float
) {
    class TileEntry(
        val cell: PdfViewportMath.TileCell,
        val pdfCropRect: RectF,
        var bitmap: Bitmap? = null,
        var job: Job? = null
    )

    private val entries = LinkedHashMap<Long, TileEntry>()

    fun matches(pageWidthPt: Float, pageHeightPt: Float, targetScale: Float): Boolean =
        kotlin.math.abs(this.pageWidthPt - pageWidthPt) < 0.5f &&
            kotlin.math.abs(this.pageHeightPt - pageHeightPt) < 0.5f &&
            renderedScale > 0f &&
            kotlin.math.abs(renderedScale - targetScale) / renderedScale < 0.08f

    fun drawablesSnapshot(): Collection<TileEntry> = entries.values

    fun updateVisibleRegion(
        visLeftPx: Float,
        visTopPx: Float,
        visRightPx: Float,
        visBottomPx: Float,
        overscanPx: Float,
        engine: PdfDocumentEngine,
        scope: CoroutineScope,
        onTileReady: () -> Unit
    ) {
        val cells = PdfViewportMath.computeVisibleTiles(
            pageWidthPx = scaledPageWidthPx,
            pageHeightPx = scaledPageHeightPx,
            visLeftPx = visLeftPx,
            visTopPx = visTopPx,
            visRightPx = visRightPx,
            visBottomPx = visBottomPx,
            tileSizePx = PdfViewportMath.TILE_SIZE_PX,
            overscanPx = overscanPx,
            maxTiles = MAX_TILES_PER_PAGE
        )
        val wantedKeys = HashSet<Long>(cells.size * 2)
        for (c in cells) wantedKeys.add(c.key)

        // Immediately cancel and release tiles that left the visible + overscan zone.
        val iter = entries.entries.iterator()
        while (iter.hasNext()) {
            val (key, entry) = iter.next()
            if (key !in wantedKeys) {
                entry.job?.cancel()
                entry.job = null
                entry.bitmap = null
                iter.remove()
            }
        }

        val safeW = max(1f, scaledPageWidthPx.toFloat())
        val safeH = max(1f, scaledPageHeightPx.toFloat())

        // Sequence newly requested tiles from viewport center outward so the text under the user's
        // eyes sharpens first without flooding PdfRendererThread.
        var prevJob: Job? = null
        for (cell in cells) {
            val existing = entries[cell.key]
            if (existing != null) {
                if (existing.bitmap != null && !existing.bitmap!!.isRecycled) continue
                if (existing.job?.isActive == true) {
                    prevJob = existing.job
                    continue
                }
            }

            val pdfCrop = RectF(
                (cell.leftPx / safeW) * pageWidthPt,
                (cell.topPx / safeH) * pageHeightPt,
                ((cell.leftPx + cell.widthPx) / safeW) * pageWidthPt,
                ((cell.topPx + cell.heightPx) / safeH) * pageHeightPt
            )
            if (pdfCrop.width() <= 0.02f || pdfCrop.height() <= 0.02f) continue

            val entry = existing ?: TileEntry(cell, pdfCrop).also { entries[cell.key] = it }
            val waitJob = prevJob
            val job = scope.launch {
                waitJob?.join()
                val bmp = engine.renderTile(
                    pageIndex = pageIndex,
                    pdfCropRect = pdfCrop,
                    outWidthPx = cell.widthPx,
                    outHeightPx = cell.heightPx
                )
                if (bmp != null && !bmp.isRecycled && entries[cell.key] === entry) {
                    entry.bitmap = bmp
                    entry.job = null
                    onTileReady()
                } else if (entries[cell.key] === entry) {
                    entry.job = null
                }
            }
            entry.job = job
            prevJob = job
        }
    }

    fun cancelPendingJobs() {
        for (entry in entries.values) {
            entry.job?.cancel()
            entry.job = null
        }
    }

    fun release() {
        for (entry in entries.values) {
            entry.job?.cancel()
            entry.job = null
            entry.bitmap = null
        }
        entries.clear()
    }

    companion object {
        private const val MAX_TILES_PER_PAGE = 12
        private const val MAX_SCALED_PAGE_DIM = 1_000_000

        fun create(
            pageIndex: Int,
            pageWidthPt: Float,
            pageHeightPt: Float,
            screenPageWidthPx: Float,
            screenPageHeightPx: Float
        ): PdfPageTileBoard {
            val sw = screenPageWidthPx.roundToInt().coerceIn(64, MAX_SCALED_PAGE_DIM)
            val sh = screenPageHeightPx.roundToInt().coerceIn(64, MAX_SCALED_PAGE_DIM)
            val scale = sw.toFloat() / max(1f, pageWidthPt)
            return PdfPageTileBoard(
                pageIndex = pageIndex,
                pageWidthPt = pageWidthPt,
                pageHeightPt = pageHeightPt,
                scaledPageWidthPx = sw,
                scaledPageHeightPx = sh,
                renderedScale = scale
            )
        }
    }
}
