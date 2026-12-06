/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.graphics.pdf.RenderParams
import android.graphics.pdf.models.selection.SelectionBoundary
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import android.util.Log
import android.util.LruCache
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt

class PdfPasswordRequiredException(
    val isWrongPassword: Boolean,
    cause: Throwable? = null
) : IOException("PDF is password protected", cause)

data class PdfPageSize(val widthPt: Int, val heightPt: Int, val measured: Boolean)

data class PdfSearchMatch(
    val pageIndex: Int,
    val matchIndexInPage: Int,
    val bounds: List<RectF>
)

data class PdfExternalLink(val uri: Uri, val bounds: List<RectF>)

data class PdfGotoLink(val targetPage: Int, val bounds: List<RectF>)

data class PdfPageLinks(
    val externalLinks: List<PdfExternalLink> = emptyList(),
    val gotoLinks: List<PdfGotoLink> = emptyList()
)

data class PdfTextSelectionResult(
    val pageIndex: Int,
    val text: String,
    val bounds: List<RectF>,
    val startPoint: Point?,
    val stopPoint: Point?
)

data class PdfDocumentMetadata(
    val pageCount: Int,
    val isLinearized: Boolean?,
    val formTypeLabel: String?,
    val supportsAdvancedFeatures: Boolean
)

/**
 * Thread-safe, zero-dependency PDF engine backed by AOSP android.graphics.pdf.PdfRenderer
 * (API 35+ full features, Android 11–14 PdfRendererPreV when S-extension >= 13, and legacy fallback).
 */
class PdfDocumentEngine private constructor(
    private val backend: Backend,
    private val pfd: ParcelFileDescriptor,
    val pageCount: Int,
    val metadata: PdfDocumentMetadata,
    private val initialPageSizes: Array<PdfPageSize>
) : Closeable {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PdfRendererThread").apply { priority = Thread.NORM_PRIORITY }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val closed = AtomicBoolean(false)

    private val pageSizes = initialPageSizes

    private data class CachedPage(val widthPx: Int, val bitmap: Bitmap)

    private val pageCache: LruCache<Int, CachedPage> = run {
        // Isolated :pdf_viewer process: safely allocate up to 1/3 of heap (32–128 MB)
        // so visible + immediate neighbor pages never thrash.
        val maxKb = ((Runtime.getRuntime().maxMemory() / 1024L) / 3L)
            .coerceIn(32L * 1024L, 128L * 1024L).toInt()
        object : LruCache<Int, CachedPage>(maxKb) {
            override fun sizeOf(key: Int, value: CachedPage): Int =
                max(1, value.bitmap.allocationByteCount / 1024)
        }
    }

    private val thumbnailCache: LruCache<Int, Bitmap> = run {
        object : LruCache<Int, Bitmap>(12 * 1024) {
            override fun sizeOf(key: Int, value: Bitmap): Int =
                max(1, value.allocationByteCount / 1024)
        }
    }

    private val linkCache = LruCache<Int, PdfPageLinks>(40)

    val supportsSearch: Boolean get() = backend.supportsAdvanced
    val supportsSelection: Boolean get() = backend.supportsAdvanced
    val supportsLinks: Boolean get() = backend.supportsAdvanced

    fun getPageSizeSnapshot(pageIndex: Int): PdfPageSize =
        synchronized(pageSizes) { pageSizes[pageIndex.coerceIn(0, pageCount - 1)] }

    /**
     * O(1) lookup that refreshes LRU recency so currently visible pages are never evicted first.
     */
    fun getCachedPageBitmap(pageIndex: Int, bucketWidthPx: Int): Bitmap? {
        val wantW = quantizeWidth(bucketWidthPx)
        val entry = pageCache.get(pageIndex) ?: return null
        if (entry.bitmap.isRecycled) return null
        return if (entry.widthPx >= wantW - 64) entry.bitmap else null
    }

    /**
     * Returns the best available cached bitmap for [pageIndex] (refreshing LRU recency),
     * falling back to thumbnail cache for instant preview while full-res renders.
     */
    fun getAnyCachedPageBitmap(pageIndex: Int): Bitmap? {
        val entry = pageCache.get(pageIndex)
        if (entry != null && !entry.bitmap.isRecycled) {
            return entry.bitmap
        }
        return thumbnailCache.get(pageIndex)?.takeIf { !it.isRecycled }
    }

    fun hasPrefetchCacheHeadroom(): Boolean =
        pageCache.size() < (pageCache.maxSize() * 0.78f).roundToInt()

    fun getCachedThumbnail(pageIndex: Int): Bitmap? = thumbnailCache.get(pageIndex)

    fun getCachedLinks(pageIndex: Int): PdfPageLinks? = linkCache.get(pageIndex)

    suspend fun ensurePageSize(pageIndex: Int): PdfPageSize {
        if (closed.get() || pageIndex !in 0..<pageCount) {
            return PdfPageSize(595, 842, false)
        }
        val current = getPageSizeSnapshot(pageIndex)
        if (current.measured) return current
        return withContext(dispatcher) {
            if (closed.get()) return@withContext current
            val again = getPageSizeSnapshot(pageIndex)
            if (again.measured) return@withContext again
            val measured = backend.measurePage(pageIndex)
            synchronized(pageSizes) { pageSizes[pageIndex] = measured }
            measured
        }
    }

    suspend fun renderBasePage(pageIndex: Int, targetWidthPx: Int): Bitmap? {
        if (closed.get() || pageIndex !in 0..<pageCount) return null
        val bucketW = quantizeWidth(targetWidthPx)
        getCachedPageBitmap(pageIndex, bucketW)?.let { return it }

        return withContext(dispatcher) {
            if (closed.get()) return@withContext null
            getCachedPageBitmap(pageIndex, bucketW)?.let { return@withContext it }
            try {
                val (bmp, measured) = renderWithOomRetry(pageIndex, bucketW)
                bmp.prepareToDraw()
                synchronized(pageSizes) { pageSizes[pageIndex] = measured }
                if (!closed.get()) {
                    pageCache.put(pageIndex, CachedPage(bucketW, bmp))
                }
                bmp
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to render PDF page $pageIndex at width $bucketW", t)
                null
            }
        }
    }

    private fun renderWithOomRetry(pageIndex: Int, widthPx: Int): Pair<Bitmap, PdfPageSize> {
        return try {
            backend.renderFullPage(pageIndex, widthPx)
        } catch (_: OutOfMemoryError) {
            pageCache.trimToSize(pageCache.size() / 2)
            thumbnailCache.trimToSize(thumbnailCache.size() / 2)
            val reducedW = max(320, (widthPx * 0.72f).roundToInt())
            backend.renderFullPage(pageIndex, reducedW)
        }
    }

    suspend fun renderTile(
        pageIndex: Int,
        pdfCropRect: RectF,
        outWidthPx: Int,
        outHeightPx: Int
    ): Bitmap? {
        if (closed.get() || pageIndex !in 0..<pageCount) return null
        if (outWidthPx < 8 || outHeightPx < 8 || pdfCropRect.width() <= 0f || pdfCropRect.height() <= 0f) {
            return null
        }
        // Guard bitmap allocation (max 2400px side for crisp 1:1 tiles on FHD+ displays).
        val maxSide = 2400
        var w = outWidthPx
        var h = outHeightPx
        val longest = max(w, h)
        if (longest > maxSide) {
            val factor = maxSide.toFloat() / longest
            w = max(8, (w * factor).roundToInt())
            h = max(8, (h * factor).roundToInt())
        }
        return withContext(dispatcher) {
            if (closed.get()) return@withContext null
            try {
                backend.renderRegion(pageIndex, pdfCropRect, w, h).also { it.prepareToDraw() }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to render HD tile for page $pageIndex (${w}x${h})", t)
                null
            }
        }
    }

    suspend fun renderThumbnail(pageIndex: Int, widthPx: Int): Bitmap? {
        if (closed.get() || pageIndex !in 0..<pageCount) return null
        thumbnailCache.get(pageIndex)?.takeIf { !it.isRecycled }?.let { return it }
        return withContext(dispatcher) {
            if (closed.get()) return@withContext null
            thumbnailCache.get(pageIndex)?.takeIf { !it.isRecycled }?.let { return@withContext it }
            try {
                val clampedW = widthPx.coerceIn(120, 420)
                val (bmp, measured) = backend.renderFullPage(pageIndex, clampedW)
                synchronized(pageSizes) {
                    if (!pageSizes[pageIndex].measured) pageSizes[pageIndex] = measured
                }
                if (!closed.get()) {
                    thumbnailCache.put(pageIndex, bmp)
                }
                bmp
            } catch (_: Throwable) {
                null
            }
        }
    }

    suspend fun loadLinks(pageIndex: Int): PdfPageLinks {
        if (closed.get() || !backend.supportsAdvanced || pageIndex !in 0..<pageCount) {
            return PdfPageLinks()
        }
        linkCache.get(pageIndex)?.let { return it }
        return withContext(dispatcher) {
            if (closed.get()) return@withContext PdfPageLinks()
            linkCache.get(pageIndex)?.let { return@withContext it }
            val links = try {
                backend.getLinks(pageIndex)
            } catch (_: Throwable) {
                PdfPageLinks()
            }
            linkCache.put(pageIndex, links)
            links
        }
    }

    suspend fun searchPage(pageIndex: Int, query: String): List<PdfSearchMatch> {
        if (closed.get() || !backend.supportsAdvanced || query.isBlank() || pageIndex !in 0..<pageCount) {
            return emptyList()
        }
        return withContext(dispatcher) {
            if (closed.get()) return@withContext emptyList()
            try {
                backend.searchPage(pageIndex, query)
            } catch (_: Throwable) {
                emptyList()
            }
        }
    }

    suspend fun selectText(
        pageIndex: Int,
        startPt: Point,
        stopPt: Point
    ): PdfTextSelectionResult? {
        if (closed.get() || !backend.supportsAdvanced || pageIndex !in 0..<pageCount) return null
        return withContext(dispatcher) {
            if (closed.get()) return@withContext null
            try {
                backend.selectText(pageIndex, startPt, stopPt)
            } catch (_: Throwable) {
                null
            }
        }
    }

    suspend fun selectAllOnPage(pageIndex: Int): PdfTextSelectionResult? {
        if (closed.get() || !backend.supportsAdvanced || pageIndex !in 0..<pageCount) return null
        return withContext(dispatcher) {
            if (closed.get()) return@withContext null
            try {
                backend.selectAllOnPage(pageIndex)
            } catch (_: Throwable) {
                null
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        executor.execute {
            try {
                pageCache.evictAll()
                thumbnailCache.evictAll()
                linkCache.evictAll()
                backend.close()
            } catch (_: Throwable) {
            }
            try {
                pfd.close()
            } catch (_: Throwable) {
            }
            executor.shutdown()
        }
    }

    private fun quantizeWidth(w: Int): Int {
        val clamped = w.coerceIn(240, 1600)
        return ((clamped + 63) / 64) * 64
    }

    private interface Backend : Closeable {
        val supportsAdvanced: Boolean
        val pageCount: Int
        fun buildMetadata(): PdfDocumentMetadata
        fun measurePage(index: Int): PdfPageSize
        fun renderFullPage(index: Int, widthPx: Int): Pair<Bitmap, PdfPageSize>
        fun renderRegion(index: Int, cropPt: RectF, outW: Int, outH: Int): Bitmap
        fun searchPage(index: Int, query: String): List<PdfSearchMatch>
        fun getLinks(index: Int): PdfPageLinks
        fun selectText(index: Int, startPt: Point, stopPt: Point): PdfTextSelectionResult?
        fun selectAllOnPage(index: Int): PdfTextSelectionResult?
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private class Api35Backend(private val renderer: PdfRenderer) : Backend {
        override val supportsAdvanced: Boolean = true
        override val pageCount: Int = renderer.pageCount

        private val renderParams: RenderParams = try {
            RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
                .setRenderFlags(
                    RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or
                        RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS or
                        RenderParams.FLAG_RENDER_FREETEXT_ANNOTATIONS or
                        RenderParams.FLAG_RENDER_STAMP_ANNOTATIONS
                )
                .setRenderFormContentMode(RenderParams.RENDER_FORM_CONTENT_ENABLED)
                .build()
        } catch (_: Throwable) {
            RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
                .setRenderFlags(
                    RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or
                        RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS
                )
                .build()
        }

        override fun buildMetadata(): PdfDocumentMetadata {
            val lin = renderer.documentLinearizationType ==
                PdfRenderer.DOCUMENT_LINEARIZED_TYPE_LINEARIZED
            val form = when (renderer.pdfFormType) {
                PdfRenderer.PDF_FORM_TYPE_ACRO_FORM -> "AcroForm"
                PdfRenderer.PDF_FORM_TYPE_XFA_FULL -> "XFA"
                PdfRenderer.PDF_FORM_TYPE_XFA_FOREGROUND -> "XFA Foreground"
                else -> null
            }
            return PdfDocumentMetadata(pageCount, lin, form, true)
        }

        override fun measurePage(index: Int): PdfPageSize =
            renderer.openPage(index).use { p ->
                PdfPageSize(max(1, p.width), max(1, p.height), true)
            }

        private val basicRenderParams: RenderParams =
            RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY).build()

        override fun renderFullPage(index: Int, widthPx: Int): Pair<Bitmap, PdfPageSize> =
            renderer.openPage(index).use { page ->
                val pw = max(1, page.width)
                val ph = max(1, page.height)
                val outH = max(1, (widthPx.toFloat() * ph / pw).roundToInt()).coerceAtMost(MAX_BASE_PAGE_HEIGHT)
                val outW = max(1, (outH.toFloat() * pw / ph).roundToInt())
                val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                try {
                    page.render(bmp, null, null, renderParams)
                } catch (t: Throwable) {
                    Log.w(TAG, "Api35 renderParams fallback on page $index", t)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, basicRenderParams)
                }
                bmp to PdfPageSize(pw, ph, true)
            }

        override fun renderRegion(index: Int, cropPt: RectF, outW: Int, outH: Int): Bitmap =
            renderer.openPage(index).use { page ->
                val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                val clip = Rect(0, 0, outW, outH)
                val matrix = Matrix().apply {
                    postTranslate(-cropPt.left, -cropPt.top)
                    postScale(outW / cropPt.width(), outH / cropPt.height())
                }
                try {
                    page.render(bmp, clip, matrix, renderParams)
                } catch (t: Throwable) {
                    Log.w(TAG, "Api35 tile renderParams fallback on page $index", t)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, clip, matrix, basicRenderParams)
                }
                bmp
            }

        override fun searchPage(index: Int, query: String): List<PdfSearchMatch> =
            renderer.openPage(index).use { page ->
                page.searchText(query).mapIndexed { i, match ->
                    PdfSearchMatch(index, i, match.bounds)
                }
            }

        override fun getLinks(index: Int): PdfPageLinks =
            renderer.openPage(index).use { page ->
                val ext = page.linkContents.map { PdfExternalLink(it.uri, it.bounds) }
                val goto = page.gotoLinks.map {
                    PdfGotoLink(it.destination.pageNumber, it.bounds)
                }
                PdfPageLinks(ext, goto)
            }

        override fun selectText(index: Int, startPt: Point, stopPt: Point): PdfTextSelectionResult? =
            renderer.openPage(index).use { page ->
                val sel = page.selectContent(
                    SelectionBoundary(startPt),
                    SelectionBoundary(stopPt)
                ) ?: return@use null
                val contents = sel.selectedTextContents
                val text = contents.joinToString("\n") { it.text }.trim()
                val rects = contents.flatMap { it.bounds }
                if (text.isEmpty() || rects.isEmpty()) return@use null
                PdfTextSelectionResult(index, text, rects, sel.start.point, sel.stop.point)
            }

        override fun selectAllOnPage(index: Int): PdfTextSelectionResult? =
            renderer.openPage(index).use { page ->
                val sel = page.selectContent(
                    SelectionBoundary(0),
                    SelectionBoundary(Int.MAX_VALUE)
                ) ?: return@use null
                val contents = sel.selectedTextContents
                val text = contents.joinToString("\n") { it.text }.trim()
                val rects = contents.flatMap { it.bounds }
                if (text.isEmpty() || rects.isEmpty()) return@use null
                PdfTextSelectionResult(index, text, rects, sel.start.point, sel.stop.point)
            }

        override fun close() = renderer.close()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    @RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
    private class PreVBackend(private val renderer: PdfRendererPreV) : Backend {
        override val supportsAdvanced: Boolean = true
        override val pageCount: Int = renderer.pageCount

        private val renderParams: RenderParams = try {
            RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
                .setRenderFlags(
                    RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or
                        RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS
                )
                .setRenderFormContentMode(RenderParams.RENDER_FORM_CONTENT_ENABLED)
                .build()
        } catch (_: Throwable) {
            RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
                .setRenderFlags(
                    RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or
                        RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS
                )
                .build()
        }

        override fun buildMetadata(): PdfDocumentMetadata {
            val lin = renderer.documentLinearizationType ==
                PdfRendererPreV.DOCUMENT_LINEARIZED_TYPE_LINEARIZED
            val form = when (renderer.pdfFormType) {
                PdfRendererPreV.PDF_FORM_TYPE_ACRO_FORM -> "AcroForm"
                PdfRendererPreV.PDF_FORM_TYPE_XFA_FULL -> "XFA"
                PdfRendererPreV.PDF_FORM_TYPE_XFA_FOREGROUND -> "XFA Foreground"
                else -> null
            }
            return PdfDocumentMetadata(pageCount, lin, form, true)
        }

        override fun measurePage(index: Int): PdfPageSize =
            renderer.openPage(index).use { p ->
                PdfPageSize(max(1, p.width), max(1, p.height), true)
            }

        private val basicRenderParams: RenderParams =
            RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY).build()

        override fun renderFullPage(index: Int, widthPx: Int): Pair<Bitmap, PdfPageSize> =
            renderer.openPage(index).use { page ->
                val pw = max(1, page.width)
                val ph = max(1, page.height)
                val outH = max(1, (widthPx.toFloat() * ph / pw).roundToInt()).coerceAtMost(MAX_BASE_PAGE_HEIGHT)
                val outW = max(1, (outH.toFloat() * pw / ph).roundToInt())
                val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                try {
                    page.render(bmp, null, null, renderParams)
                } catch (t: Throwable) {
                    Log.w(TAG, "Api35 renderParams fallback on page $index", t)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, basicRenderParams)
                }
                bmp to PdfPageSize(pw, ph, true)
            }

        override fun renderRegion(index: Int, cropPt: RectF, outW: Int, outH: Int): Bitmap =
            renderer.openPage(index).use { page ->
                val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                val clip = Rect(0, 0, outW, outH)
                val matrix = Matrix().apply {
                    postTranslate(-cropPt.left, -cropPt.top)
                    postScale(outW / cropPt.width(), outH / cropPt.height())
                }
                try {
                    page.render(bmp, clip, matrix, renderParams)
                } catch (t: Throwable) {
                    Log.w(TAG, "Api35 tile renderParams fallback on page $index", t)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, clip, matrix, basicRenderParams)
                }
                bmp
            }

        override fun searchPage(index: Int, query: String): List<PdfSearchMatch> =
            renderer.openPage(index).use { page ->
                page.searchText(query).mapIndexed { i, match ->
                    PdfSearchMatch(index, i, match.bounds)
                }
            }

        override fun getLinks(index: Int): PdfPageLinks =
            renderer.openPage(index).use { page ->
                val ext = page.linkContents.map { PdfExternalLink(it.uri, it.bounds) }
                val goto = page.gotoLinks.map {
                    PdfGotoLink(it.destination.pageNumber, it.bounds)
                }
                PdfPageLinks(ext, goto)
            }

        override fun selectText(index: Int, startPt: Point, stopPt: Point): PdfTextSelectionResult? =
            renderer.openPage(index).use { page ->
                val sel = page.selectContent(
                    SelectionBoundary(startPt),
                    SelectionBoundary(stopPt)
                ) ?: return@use null
                val contents = sel.selectedTextContents
                val text = contents.joinToString("\n") { it.text }.trim()
                val rects = contents.flatMap { it.bounds }
                if (text.isEmpty() || rects.isEmpty()) return@use null
                PdfTextSelectionResult(index, text, rects, sel.start.point, sel.stop.point)
            }

        override fun selectAllOnPage(index: Int): PdfTextSelectionResult? =
            renderer.openPage(index).use { page ->
                val sel = page.selectContent(
                    SelectionBoundary(0),
                    SelectionBoundary(Int.MAX_VALUE)
                ) ?: return@use null
                val contents = sel.selectedTextContents
                val text = contents.joinToString("\n") { it.text }.trim()
                val rects = contents.flatMap { it.bounds }
                if (text.isEmpty() || rects.isEmpty()) return@use null
                PdfTextSelectionResult(index, text, rects, sel.start.point, sel.stop.point)
            }

        override fun close() = renderer.close()
    }

    private class LegacyBackend(private val renderer: PdfRenderer) : Backend {
        override val supportsAdvanced: Boolean = false
        override val pageCount: Int = renderer.pageCount

        override fun buildMetadata(): PdfDocumentMetadata =
            PdfDocumentMetadata(pageCount, null, null, false)

        override fun measurePage(index: Int): PdfPageSize =
            renderer.openPage(index).use { p ->
                PdfPageSize(max(1, p.width), max(1, p.height), true)
            }

        override fun renderFullPage(index: Int, widthPx: Int): Pair<Bitmap, PdfPageSize> =
            renderer.openPage(index).use { page ->
                val pw = max(1, page.width)
                val ph = max(1, page.height)
                val outH = max(1, (widthPx.toFloat() * ph / pw).roundToInt()).coerceAtMost(MAX_BASE_PAGE_HEIGHT)
                val outW = max(1, (outH.toFloat() * pw / ph).roundToInt())
                val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp to PdfPageSize(pw, ph, true)
            }

        override fun renderRegion(index: Int, cropPt: RectF, outW: Int, outH: Int): Bitmap =
            renderer.openPage(index).use { page ->
                val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                val matrix = Matrix().apply {
                    postTranslate(-cropPt.left, -cropPt.top)
                    postScale(outW / cropPt.width(), outH / cropPt.height())
                }
                page.render(bmp, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }

        override fun searchPage(index: Int, query: String): List<PdfSearchMatch> = emptyList()
        override fun getLinks(index: Int): PdfPageLinks = PdfPageLinks()
        override fun selectText(index: Int, startPt: Point, stopPt: Point): PdfTextSelectionResult? = null
        override fun selectAllOnPage(index: Int): PdfTextSelectionResult? = null
        override fun close() = renderer.close()
    }

    companion object {
        private const val TAG = "PdfDocumentEngine"
        private const val EAGER_MEASURE_LIMIT = 40
        private const val MAX_BASE_PAGE_HEIGHT = 2800

        @SuppressLint("NewApi")
        fun open(
            pfdProvider: () -> ParcelFileDescriptor,
            password: String? = null
        ): PdfDocumentEngine {
            val pfd = pfdProvider()
            try {
                val backend: Backend = when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> {
                        val renderer = if (password != null) {
                            PdfRenderer(pfd, LoadParams.Builder().setPassword(password).build())
                        } else {
                            PdfRenderer(pfd)
                        }
                        Api35Backend(renderer)
                    }
                    hasPreVExtension() -> {
                        val renderer = if (password != null) {
                            PdfRendererPreV(pfd, LoadParams.Builder().setPassword(password).build())
                        } else {
                            PdfRendererPreV(pfd)
                        }
                        PreVBackend(renderer)
                    }
                    else -> {
                        LegacyBackend(PdfRenderer(pfd))
                    }
                }
                val count = backend.pageCount
                if (count <= 0) {
                    backend.close()
                    throw IOException("PDF contains no pages")
                }
                val eagerCount = minOf(count, EAGER_MEASURE_LIMIT)
                val firstSize = backend.measurePage(0)
                val sizes = Array(count) { idx ->
                    when {
                        idx == 0 -> firstSize
                        idx < eagerCount -> backend.measurePage(idx)
                        else -> PdfPageSize(firstSize.widthPt, firstSize.heightPt, false)
                    }
                }
                return PdfDocumentEngine(
                    backend = backend,
                    pfd = pfd,
                    pageCount = count,
                    metadata = backend.buildMetadata(),
                    initialPageSizes = sizes
                )
            } catch (e: SecurityException) {
                try { pfd.close() } catch (_: Throwable) {}
                throw PdfPasswordRequiredException(isWrongPassword = password != null, cause = e)
            } catch (t: Throwable) {
                try { pfd.close() } catch (_: Throwable) {}
                throw t
            }
        }

        private fun hasPreVExtension(): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13
    }
}
