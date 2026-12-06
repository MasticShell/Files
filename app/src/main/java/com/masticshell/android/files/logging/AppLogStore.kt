/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.logging

import android.content.Context
import android.os.Build
import com.masticshell.android.files.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

enum class LogKind {
    ACTIVITY,
    ERROR
}

data class LogRecord(
    val timestampMs: Long,
    val tag: String,
    val message: String,
    val detail: String? = null
)

/**
 * Lightweight, strictly local, zero-telemetry rolling log store.
 * - Activity log: detailed actions + full paths, auto-pruned after 6 hours.
 * - Error log: caught errors & uncaught crashes, auto-pruned after 6 months (180 days).
 * - Automatically wiped on every app version update.
 * - Cross-process safe (separate files per process suffix so :pdf_viewer stays isolated).
 */
object AppLogStore {
    private const val DIR_NAME = "logs"
    private const val SHARE_CACHE_DIR = "shared_logs"
    private const val VERSION_FILE = "version.txt"
    private const val CONFIG_FILE = "config.json"
    private const val HOUR_MS = 60L * 60L * 1000L
    private const val DAY_MS = 24L * HOUR_MS
    private const val PRUNE_THROTTLE_MS = 30L * 60L * 1000L
    private const val CONFIG_RELOAD_THROTTLE_MS = 15L * 1000L
    private const val SHARE_CACHE_TTL_MS = 2L * HOUR_MS

    const val DEFAULT_ACTIVITY_HOURS = 6
    const val DEFAULT_ERROR_DAYS = 180

    val ACTIVITY_HOUR_OPTIONS = intArrayOf(1, 3, 6, 12, 24, 72, 168)
    val ERROR_DAY_OPTIONS = intArrayOf(7, 30, 90, 180, 365, 0)

    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MasticShellLogWriter").apply { isDaemon = true }
    }
    private val lock = Any()

    @Volatile
    private var initialized = false

    @Volatile
    private var crashHandlerInstalled = false

    @Volatile
    private var lastPruneMs = 0L

    @Volatile
    private var lastConfigLoadMs = 0L

    @Volatile
    private var cachedActivityHours = DEFAULT_ACTIVITY_HOURS

    @Volatile
    private var cachedErrorDays = DEFAULT_ERROR_DAYS

    @Volatile
    private var processSuffix: String = "main"

    fun initialize(context: Context, isPdfProcess: Boolean = false) {
        val appCtx = context.applicationContext ?: context
        processSuffix = if (isPdfProcess) "pdf" else "main"
        if (!crashHandlerInstalled) {
            crashHandlerInstalled = true
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    writeRecordSync(
                        appCtx,
                        LogKind.ERROR,
                        LogRecord(
                            timestampMs = System.currentTimeMillis(),
                            tag = if (isPdfProcess) "CRASH:PDF" else "CRASH",
                            message = "Uncaught exception on thread ${thread.name}: ${throwable.javaClass.simpleName}: ${throwable.message.orEmpty()}",
                            detail = formatThrowable(throwable, maxChars = 4000)
                        )
                    )
                } catch (_: Throwable) {
                }
                previous?.uncaughtException(thread, throwable)
            }
        }
        if (!initialized) {
            initialized = true
            ioExecutor.execute {
                synchronized(lock) {
                    loadConfigLocked(appCtx, force = true)
                    ensureVersionFreshLocked(appCtx)
                    pruneIfNeededLocked(appCtx, force = false)
                }
            }
        }
    }

    fun getActivityRetentionHours(context: Context): Int {
        val appCtx = context.applicationContext ?: context
        synchronized(lock) {
            loadConfigLocked(appCtx, force = false)
            return cachedActivityHours
        }
    }

    fun setActivityRetentionHours(context: Context, hours: Int) {
        val normalized = if (hours in ACTIVITY_HOUR_OPTIONS) hours else DEFAULT_ACTIVITY_HOURS
        val appCtx = context.applicationContext ?: context
        synchronized(lock) {
            loadConfigLocked(appCtx, force = false)
            cachedActivityHours = normalized
            saveConfigLocked(appCtx)
            pruneKindLocked(appCtx, LogKind.ACTIVITY, System.currentTimeMillis())
        }
    }

    fun getErrorRetentionDays(context: Context): Int {
        val appCtx = context.applicationContext ?: context
        synchronized(lock) {
            loadConfigLocked(appCtx, force = false)
            return cachedErrorDays
        }
    }

    fun setErrorRetentionDays(context: Context, days: Int) {
        val normalized = if (days in ERROR_DAY_OPTIONS) days else DEFAULT_ERROR_DAYS
        val appCtx = context.applicationContext ?: context
        synchronized(lock) {
            loadConfigLocked(appCtx, force = false)
            cachedErrorDays = normalized
            saveConfigLocked(appCtx)
            pruneKindLocked(appCtx, LogKind.ERROR, System.currentTimeMillis())
        }
    }

    fun logActivity(context: Context, tag: String, message: String, detail: String? = null) {
        val appCtx = context.applicationContext ?: context
        val record = LogRecord(
            timestampMs = System.currentTimeMillis(),
            tag = tag,
            message = message,
            detail = detail?.take(2000)
        )
        ioExecutor.execute {
            writeRecordSync(appCtx, LogKind.ACTIVITY, record)
        }
    }

    fun logError(
        context: Context,
        tag: String,
        message: String,
        throwable: Throwable? = null
    ) {
        val appCtx = context.applicationContext ?: context
        val detail = throwable?.let { formatThrowable(it, maxChars = 3500) }
        val fullMsg = if (throwable != null && !message.contains(throwable.javaClass.simpleName)) {
            "$message (${throwable.javaClass.simpleName}: ${throwable.message ?: "no message"})"
        } else {
            message
        }
        val record = LogRecord(
            timestampMs = System.currentTimeMillis(),
            tag = tag,
            message = fullMsg,
            detail = detail
        )
        ioExecutor.execute {
            writeRecordSync(appCtx, LogKind.ERROR, record)
            // Also mirror concise entry in 6h activity timeline for chronological context.
            writeRecordSync(
                appCtx,
                LogKind.ACTIVITY,
                LogRecord(record.timestampMs, "ERROR/$tag", fullMsg, null)
            )
        }
    }

    fun readRecords(context: Context, kind: LogKind): List<LogRecord> {
        val appCtx = context.applicationContext ?: context
        return synchronized(lock) {
            loadConfigLocked(appCtx, force = true)
            ensureVersionFreshLocked(appCtx)
            val cutoff = cutoffForLocked(kind, System.currentTimeMillis())
            val files = allFilesFor(appCtx, kind)
            val result = ArrayList<LogRecord>(128)
            for (file in files) {
                if (!file.isFile) continue
                val keptLines = ArrayList<String>()
                var droppedAny = false
                try {
                    file.forEachLine(Charsets.UTF_8) { line ->
                        if (line.isBlank()) return@forEachLine
                        val parsed = parseLine(line)
                        if (parsed != null && (cutoff <= 0L || parsed.timestampMs >= cutoff)) {
                            result += parsed
                            keptLines += line
                        } else {
                            droppedAny = true
                        }
                    }
                    if (droppedAny) {
                        rewriteLinesAtomic(file, keptLines)
                    }
                } catch (_: Exception) {
                }
            }
            result.sortByDescending { it.timestampMs }
            result
        }
    }

    fun countRecords(context: Context, kind: LogKind): Int = readRecords(context, kind).size

    fun clear(context: Context, kind: LogKind) {
        val appCtx = context.applicationContext ?: context
        synchronized(lock) {
            for (file in allFilesFor(appCtx, kind)) {
                try {
                    if (file.exists()) file.delete()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun suggestedExportFileName(context: Context, kind: LogKind): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val tag = if (kind == LogKind.ACTIVITY) {
            val h = getActivityRetentionHours(context)
            if (h >= 24 && h % 24 == 0) "activity-${h / 24}d" else "activity-${h}h"
        } else {
            val d = getErrorRetentionDays(context)
            when {
                d <= 0 -> "errors-all"
                d % 365 == 0 -> "errors-${d / 365}y"
                d % 30 == 0 -> "errors-${d / 30}m"
                else -> "errors-${d}d"
            }
        }
        return "files-$tag-$stamp.txt"
    }

    fun writeShareTempFile(
        context: Context,
        kind: LogKind,
        records: List<LogRecord>
    ): File? = try {
        val appCtx = context.applicationContext ?: context
        val dir = File(appCtx.cacheDir, SHARE_CACHE_DIR)
        dir.mkdirs()
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { child ->
            if (now - child.lastModified() > SHARE_CACHE_TTL_MS) {
                child.delete()
            }
        }
        val target = File(dir, suggestedExportFileName(appCtx, kind))
        target.writeText(formatAsPlainText(appCtx, kind, records), Charsets.UTF_8)
        target
    } catch (e: Exception) {
        logError(context, "LOG_SHARE", "Failed preparing temp share file", e)
        null
    }

    fun formatAsPlainText(context: Context, kind: LogKind, records: List<LogRecord>): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val sb = StringBuilder(records.size * 120 + 256)
        val label = if (kind == LogKind.ACTIVITY) {
            val h = getActivityRetentionHours(context)
            val span = if (h >= 24 && h % 24 == 0) "${h / 24}d" else "${h}h"
            "Activity log ($span)"
        } else {
            val d = getErrorRetentionDays(context)
            val span = when {
                d <= 0 -> "unlimited until update"
                d == 365 -> "1 year"
                d % 30 == 0 -> "${d / 30} months"
                else -> "${d}d"
            }
            "Error log ($span)"
        }
        sb.append("MasticShell Files ")
            .append(BuildConfig.VERSION_NAME)
            .append(" (")
            .append(BuildConfig.VERSION_CODE)
            .append(") — ")
            .append(label)
            .append('\n')
        sb.append("Android ")
            .append(Build.VERSION.RELEASE)
            .append(" (API ")
            .append(Build.VERSION.SDK_INT)
            .append(") — ")
            .append(Build.MANUFACTURER)
            .append(' ')
            .append(Build.MODEL)
            .append('\n')
        sb.append("Exported: ").append(fmt.format(Date())).append('\n')
        sb.append("Entries: ").append(records.size).append("\n\n")

        for (r in records) {
            sb.append('[')
                .append(fmt.format(Date(r.timestampMs)))
                .append("] [")
                .append(r.tag)
                .append("] ")
                .append(r.message)
                .append('\n')
            if (!r.detail.isNullOrBlank()) {
                sb.append(r.detail.trimEnd()).append("\n\n")
            }
        }
        return sb.toString()
    }

    private fun writeRecordSync(context: Context, kind: LogKind, record: LogRecord) {
        synchronized(lock) {
            try {
                loadConfigLocked(context, force = false)
                ensureVersionFreshLocked(context)
                val file = ownFileFor(context, kind)
                file.parentFile?.mkdirs()
                val json = JSONObject().apply {
                    put("ts", record.timestampMs)
                    put("tag", record.tag)
                    put("msg", record.message)
                    if (!record.detail.isNullOrBlank()) put("det", record.detail)
                }
                file.appendText(json.toString() + "\n", Charsets.UTF_8)
                val maxBytes = maxBytesForLocked(kind)
                if (file.length() > maxBytes) {
                    trimFileLocked(
                        file,
                        cutoffForLocked(kind, System.currentTimeMillis()),
                        maxBytes * 3 / 4
                    )
                } else {
                    pruneIfNeededLocked(context, force = false)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun ensureVersionFreshLocked(context: Context) {
        val dir = logsDir(context)
        val marker = File(dir, VERSION_FILE)
        val current = "${BuildConfig.VERSION_CODE}|${BuildConfig.VERSION_NAME}"
        val stored = if (marker.isFile) {
            runCatching { marker.readText(Charsets.UTF_8).trim() }.getOrNull()
        } else {
            null
        }
        if (stored != current) {
            dir.listFiles()?.forEach { child ->
                if (child.name != VERSION_FILE && child.name != CONFIG_FILE) {
                    child.delete()
                }
            }
            dir.mkdirs()
            runCatching { marker.writeText(current, Charsets.UTF_8) }
        }
    }

    private fun pruneIfNeededLocked(context: Context, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPruneMs < PRUNE_THROTTLE_MS) return
        lastPruneMs = now
        for (kind in LogKind.entries) {
            val file = ownFileFor(context, kind)
            if (file.isFile) {
                trimFileLocked(file, cutoffForLocked(kind, now), maxBytesForLocked(kind))
            }
        }
    }

    private fun pruneKindLocked(context: Context, kind: LogKind, now: Long) {
        val cutoff = cutoffForLocked(kind, now)
        val maxBytes = maxBytesForLocked(kind)
        for (file in allFilesFor(context, kind)) {
            if (file.isFile) {
                trimFileLocked(file, cutoff, maxBytes)
            }
        }
    }

    private fun trimFileLocked(file: File, cutoffMs: Long, targetMaxBytes: Long) {
        try {
            val kept = ArrayList<String>()
            var changed = false
            file.forEachLine(Charsets.UTF_8) { line ->
                if (line.isBlank()) return@forEachLine
                val r = parseLine(line)
                if (r != null && (cutoffMs <= 0L || r.timestampMs >= cutoffMs)) {
                    kept += line
                } else {
                    changed = true
                }
            }
            var totalBytes = kept.sumOf { it.length.toLong() + 1L }
            var dropCount = 0
            while (totalBytes > targetMaxBytes && dropCount < kept.size) {
                totalBytes -= (kept[dropCount].length.toLong() + 1L)
                dropCount++
            }
            if (dropCount > 0) {
                changed = true
                rewriteLinesAtomic(file, kept.subList(dropCount, kept.size))
            } else if (changed) {
                rewriteLinesAtomic(file, kept)
            }
        } catch (_: Exception) {
        }
    }

    private fun rewriteLinesAtomic(file: File, lines: List<String>) {
        if (lines.isEmpty()) {
            file.delete()
            return
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.bufferedWriter(Charsets.UTF_8).use { w ->
            for (l in lines) {
                w.write(l)
                w.newLine()
            }
        }
        if (!tmp.renameTo(file)) {
            file.writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun parseLine(line: String): LogRecord? = try {
        val o = JSONObject(line)
        LogRecord(
            timestampMs = o.optLong("ts", 0L),
            tag = o.optString("tag", "APP"),
            message = o.optString("msg", ""),
            detail = o.optString("det", "").takeIf { it.isNotEmpty() }
        )
    } catch (_: Exception) {
        null
    }

    private fun formatThrowable(t: Throwable, maxChars: Int): String {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        val raw = sw.toString()
        return if (raw.length > maxChars) raw.substring(0, maxChars) + "\n…" else raw
    }

    private fun loadConfigLocked(context: Context, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && lastConfigLoadMs > 0L && now - lastConfigLoadMs < CONFIG_RELOAD_THROTTLE_MS) {
            return
        }
        lastConfigLoadMs = now
        val cfg = File(logsDir(context), CONFIG_FILE)
        if (!cfg.isFile) return
        try {
            val o = JSONObject(cfg.readText(Charsets.UTF_8))
            val h = o.optInt("activityHours", DEFAULT_ACTIVITY_HOURS)
            val d = o.optInt("errorDays", DEFAULT_ERROR_DAYS)
            cachedActivityHours = if (h in ACTIVITY_HOUR_OPTIONS) h else DEFAULT_ACTIVITY_HOURS
            cachedErrorDays = if (d in ERROR_DAY_OPTIONS) d else DEFAULT_ERROR_DAYS
        } catch (_: Exception) {
        }
    }

    private fun saveConfigLocked(context: Context) {
        try {
            val dir = logsDir(context)
            dir.mkdirs()
            val cfg = File(dir, CONFIG_FILE)
            val tmp = File(dir, "$CONFIG_FILE.tmp")
            val json = JSONObject().apply {
                put("activityHours", cachedActivityHours)
                put("errorDays", cachedErrorDays)
            }.toString()
            tmp.writeText(json, Charsets.UTF_8)
            if (!tmp.renameTo(cfg)) {
                cfg.writeText(json, Charsets.UTF_8)
                tmp.delete()
            }
            lastConfigLoadMs = System.currentTimeMillis()
        } catch (_: Exception) {
        }
    }

    private fun cutoffForLocked(kind: LogKind, nowMs: Long): Long = if (kind == LogKind.ACTIVITY) {
        nowMs - cachedActivityHours.toLong() * HOUR_MS
    } else {
        if (cachedErrorDays <= 0) 0L else nowMs - cachedErrorDays.toLong() * DAY_MS
    }

    private fun maxBytesForLocked(kind: LogKind): Long = if (kind == LogKind.ACTIVITY) {
        when {
            cachedActivityHours <= 12 -> 1_500_000L
            cachedActivityHours <= 24 -> 3_000_000L
            else -> 5_000_000L
        }
    } else {
        if (cachedErrorDays <= 0 || cachedErrorDays >= 365) 4_000_000L else 2_000_000L
    }

    private fun logsDir(context: Context): File = File(context.noBackupFilesDir, DIR_NAME)

    private fun ownFileFor(context: Context, kind: LogKind): File {
        val base = if (kind == LogKind.ACTIVITY) "activity" else "errors"
        return File(logsDir(context), "${base}_$processSuffix.jsonl")
    }

    private fun allFilesFor(context: Context, kind: LogKind): List<File> {
        val base = if (kind == LogKind.ACTIVITY) "activity" else "errors"
        val dir = logsDir(context)
        return listOf(
            File(dir, "${base}_main.jsonl"),
            File(dir, "${base}_pdf.jsonl")
        )
    }
}
