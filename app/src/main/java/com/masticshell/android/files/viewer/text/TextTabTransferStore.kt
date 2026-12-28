/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import android.os.SystemClock
import java8.nio.file.Path
import java.nio.charset.Charset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class TransferredTextLoadState {
    LOADING,
    LOADED,
    ERROR
}

data class TextTabTransferPayload(
    val file: Path?,
    val draftId: String?,
    val displayName: String,
    val mimeType: String?,
    val draftText: String,
    val rawBytes: ByteArray?,
    val encoding: Charset,
    val isTextChanged: Boolean,
    val selectionStart: Int,
    val selectionEnd: Int,
    val scrollY: Int,
    val loadState: TransferredTextLoadState
)

/**
 * In-process (main process) RAM handoff store for detaching / reintegrating / promoting text tabs
 * without ever pushing large text bodies into an Intent Bundle (avoids TransactionTooLargeException).
 */
object TextTabTransferStore {
    private const val TTL_MS = 30_000L

    private class Entry(
        val payloads: List<TextTabTransferPayload>,
        val activeIndex: Int,
        val createdElapsedMs: Long
    )

    private val store = ConcurrentHashMap<String, Entry>()
    private val reaper = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "TextTabTransferReaper").apply { isDaemon = true }
    }

    fun putSingle(payload: TextTabTransferPayload): String =
        putBatch(listOf(payload), activeIndex = 0)

    fun putBatch(payloads: List<TextTabTransferPayload>, activeIndex: Int): String {
        val id = UUID.randomUUID().toString()
        store[id] = Entry(
            payloads = payloads,
            activeIndex = activeIndex.coerceIn(0, (payloads.size - 1).coerceAtLeast(0)),
            createdElapsedMs = SystemClock.elapsedRealtime()
        )
        reaper.schedule({ store.remove(id) }, TTL_MS, TimeUnit.MILLISECONDS)
        return id
    }

    fun claim(transferId: String?): Pair<List<TextTabTransferPayload>, Int>? {
        if (transferId.isNullOrBlank()) return null
        val entry = store.remove(transferId) ?: return null
        return entry.payloads to entry.activeIndex
    }
}
