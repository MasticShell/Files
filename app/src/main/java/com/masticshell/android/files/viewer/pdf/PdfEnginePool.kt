/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import android.os.Handler
import android.os.Looper
import com.masticshell.android.files.viewer.DocumentTabLogic
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-wide (:pdf_viewer) LRU pool of open PdfDocumentEngine instances across all Primary and
 * Detached PDF windows.
 * - Enforces a cap of [DocumentTabLogic.MAX_OPEN_PDF_ENGINES] (2) while protecting every currently
 *   started/visible window's active tab (split-screen / freeform / DeX safe!).
 * - Notifies owning windows on the main thread whenever an engine is evicted so PdfReaderView
 *   never retains a dangling closed engine reference.
 */
object PdfEnginePool {
    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val engines = LinkedHashMap<String, PdfDocumentEngine>(4, 0.75f, true)
    private val startedWindowActiveKeys = HashMap<String, String>()
    private val evictionListeners = ConcurrentHashMap<String, (tabId: String, engine: PdfDocumentEngine) -> Unit>()

    fun keyOf(windowId: String, tabId: String): String = "$windowId:$tabId"

    fun registerEvictionListener(
        windowId: String,
        listener: (tabId: String, engine: PdfDocumentEngine) -> Unit
    ) {
        evictionListeners[windowId] = listener
    }

    fun unregisterEvictionListener(windowId: String) {
        evictionListeners.remove(windowId)
    }

    fun pin(windowId: String, tabId: String?) {
        synchronized(lock) {
            if (tabId != null) {
                startedWindowActiveKeys[windowId] = keyOf(windowId, tabId)
            } else {
                startedWindowActiveKeys.remove(windowId)
            }
        }
    }

    fun unpin(windowId: String) {
        synchronized(lock) {
            startedWindowActiveKeys.remove(windowId)
        }
    }

    fun get(windowId: String, tabId: String): PdfDocumentEngine? = synchronized(lock) {
        engines[keyOf(windowId, tabId)]?.takeIf { !it.isClosed }
    }

    fun put(windowId: String, tabId: String, engine: PdfDocumentEngine, pinActive: Boolean) {
        val evicted = ArrayList<Pair<String, PdfDocumentEngine>>()
        synchronized(lock) {
            val k = keyOf(windowId, tabId)
            val prev = engines.put(k, engine)
            if (prev != null && prev !== engine) {
                evicted += k to prev
            }
            if (pinActive) {
                startedWindowActiveKeys[windowId] = k
            }
            val pinned = startedWindowActiveKeys.values.toSet()
            val evictKeys = DocumentTabLogic.selectPdfEnginesToEvict(
                lruKeysOldestFirst = engines.keys.toList(),
                pinnedKeys = pinned,
                maxOpenEngines = DocumentTabLogic.MAX_OPEN_PDF_ENGINES
            )
            for (ev in evictKeys) {
                engines.remove(ev)?.let { evicted += ev to it }
            }
        }
        closeAndNotifyEvicted(evicted)
    }

    fun trimInactiveInWindow(windowId: String, activeTabId: String?, aggressive: Boolean) {
        val prefix = "$windowId:"
        val activeKey = activeTabId?.let { keyOf(windowId, it) }
        val targets = synchronized(lock) {
            engines.entries.filter { it.key.startsWith(prefix) && it.key != activeKey }.map { it.value }
        }
        for (eng in targets) {
            try { eng.trimMemory(aggressive) } catch (_: Throwable) {}
        }
    }

    fun onWindowStopped(windowId: String, activeTabId: String?) {
        val prefix = "$windowId:"
        val activeKey = activeTabId?.let { keyOf(windowId, it) }
        val toClose = ArrayList<Pair<String, PdfDocumentEngine>>()
        var activeEngine: PdfDocumentEngine? = null
        synchronized(lock) {
            startedWindowActiveKeys.remove(windowId)
            val iter = engines.entries.iterator()
            while (iter.hasNext()) {
                val e = iter.next()
                if (!e.key.startsWith(prefix)) continue
                if (e.key == activeKey) {
                    activeEngine = e.value
                } else {
                    toClose += e.key to e.value
                    iter.remove()
                }
            }
        }
        closeAndNotifyEvicted(toClose)
        try { activeEngine?.trimMemory(aggressive = true) } catch (_: Throwable) {}
    }

    fun onTrimMemory(windowId: String, activeTabId: String?, aggressive: Boolean) {
        val prefix = "$windowId:"
        val activeKey = activeTabId?.let { keyOf(windowId, it) }
        val toClose = ArrayList<Pair<String, PdfDocumentEngine>>()
        var activeEngine: PdfDocumentEngine? = null
        synchronized(lock) {
            val iter = engines.entries.iterator()
            while (iter.hasNext()) {
                val e = iter.next()
                if (!e.key.startsWith(prefix)) continue
                if (e.key == activeKey) {
                    activeEngine = e.value
                } else {
                    toClose += e.key to e.value
                    iter.remove()
                }
            }
        }
        closeAndNotifyEvicted(toClose)
        try { activeEngine?.trimMemory(aggressive = aggressive) } catch (_: Throwable) {}
    }

    fun closeTab(windowId: String, tabId: String) {
        val k = keyOf(windowId, tabId)
        val removed = synchronized(lock) {
            if (startedWindowActiveKeys[windowId] == k) {
                startedWindowActiveKeys.remove(windowId)
            }
            engines.remove(k)
        }
        try { removed?.close() } catch (_: Throwable) {}
    }

    fun closeWindow(windowId: String) {
        val prefix = "$windowId:"
        val toClose = ArrayList<PdfDocumentEngine>()
        synchronized(lock) {
            startedWindowActiveKeys.remove(windowId)
            val iter = engines.entries.iterator()
            while (iter.hasNext()) {
                val e = iter.next()
                if (e.key.startsWith(prefix)) {
                    toClose += e.value
                    iter.remove()
                }
            }
        }
        evictionListeners.remove(windowId)
        for (eng in toClose) {
            try { eng.close() } catch (_: Throwable) {}
        }
    }

    private fun closeAndNotifyEvicted(evicted: List<Pair<String, PdfDocumentEngine>>) {
        if (evicted.isEmpty()) return
        for ((key, eng) in evicted) {
            val sep = key.indexOf(':')
            val listener = if (sep > 0) evictionListeners[key.substring(0, sep)] else null
            val tid = if (sep > 0) key.substring(sep + 1) else ""
            if (listener != null) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    runCatching { listener(tid, eng) }
                    try { eng.close() } catch (_: Throwable) {}
                } else {
                    mainHandler.post {
                        runCatching { listener(tid, eng) }
                        try { eng.close() } catch (_: Throwable) {}
                    }
                }
            } else {
                try { eng.close() } catch (_: Throwable) {}
            }
        }
    }
}
