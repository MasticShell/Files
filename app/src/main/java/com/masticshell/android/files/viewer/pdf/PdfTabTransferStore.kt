/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.net.Uri
import android.os.SystemClock
import com.masticshell.android.files.viewer.DocumentIdentity
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class PdfViewportSnapshot(
    val anchor: PdfViewportMath.ReadingAnchor?,
    val pageIndex: Int,
    val displayMode: PdfDisplayMode,
    val coverPage: Boolean,
    val rotationDeg: Int,
    val zoom: Float,
    val scrollX: Float,
    val scrollY: Float,
    val viewportWidth: Int,
    val viewportHeight: Int
)

data class PdfTabTransferPayload(
    val uri: Uri,
    val displayName: String,
    val displayPath: String?,
    val fileSize: Long,
    val fallbackStateKey: String?,
    val stateKey: String?,
    val identity: DocumentIdentity,
    val loadedSource: LoadedPdfSource?,
    val viewport: PdfViewportSnapshot?,
    val unlockedPassword: String?,
    val hasCompletedInitialOpen: Boolean
)

/**
 * In-process (:pdf_viewer) RAM handoff store for detaching / reintegrating / promoting PDF tabs.
 * Never persists passwords to disk; expires unclaimed payloads after 30s and closes any orphaned
 * LoadedPdfSource cached file lease so temp files never leak.
 */
object PdfTabTransferStore {
    private const val TTL_MS = 30_000L

    private class Entry(
        val payloads: List<PdfTabTransferPayload>,
        val activeIndex: Int,
        val createdElapsedMs: Long
    )

    private val store = ConcurrentHashMap<String, Entry>()
    private val reaper = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "PdfTabTransferReaper").apply { isDaemon = true }
    }

    fun putSingle(payload: PdfTabTransferPayload): String =
        putBatch(listOf(payload), activeIndex = 0)

    fun putBatch(payloads: List<PdfTabTransferPayload>, activeIndex: Int): String {
        val id = UUID.randomUUID().toString()
        val entry = Entry(
            payloads = payloads,
            activeIndex = activeIndex.coerceIn(0, (payloads.size - 1).coerceAtLeast(0)),
            createdElapsedMs = SystemClock.elapsedRealtime()
        )
        store[id] = entry
        reaper.schedule({ expireIfUnclaimed(id) }, TTL_MS, TimeUnit.MILLISECONDS)
        return id
    }

    fun claim(transferId: String?): Pair<List<PdfTabTransferPayload>, Int>? {
        if (transferId.isNullOrBlank()) return null
        val entry = store.remove(transferId) ?: return null
        return entry.payloads to entry.activeIndex
    }

    private fun expireIfUnclaimed(id: String) {
        val expired = store.remove(id) ?: return
        for (payload in expired.payloads) {
            try {
                payload.loadedSource?.close()
            } catch (_: Throwable) {
            }
        }
    }
}
