/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.filejob

import com.masticshell.android.files.R
import com.masticshell.android.files.logging.AppLogStore
import com.masticshell.android.files.util.showToast
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Random

data class FileJobSnapshot(
    val id: Int,
    val title: String,
    val text: String?,
    val subText: String?,
    val info: String?,
    val max: Int,
    val progress: Int,
    val indeterminate: Boolean,
    val showCancel: Boolean,
    val isPaused: Boolean
) {
    val percent: Int
        get() = if (!indeterminate && max > 0) {
            ((progress.toLong() * 100L) / max.toLong()).toInt().coerceIn(0, 100)
        } else {
            -1
        }
}

abstract class FileJob {
    val id = Random().nextInt()

    internal lateinit var service: FileJobService
        private set

    private val pauseLock = Object()

    @Volatile
    var isPaused: Boolean = false
        private set

    @Volatile
    internal var lastSnapshot: FileJobSnapshot? = null

    fun setPaused(paused: Boolean) {
        synchronized(pauseLock) {
            if (isPaused == paused) return
            isPaused = paused
            if (!paused) {
                pauseLock.notifyAll()
            }
        }
        val prev = lastSnapshot
        if (prev != null && this::service.isInitialized) {
            val updated = prev.copy(isPaused = paused)
            lastSnapshot = updated
            service.updateJobSnapshot(updated)
            repostNotificationFromSnapshot(updated)
        }
    }

    fun togglePaused() {
        setPaused(!isPaused)
    }

    /**
     * Cooperative pause checkpoint called during scans and every ProgressCopyOption chunk.
     * Unblocks immediately on resume, or throws InterruptedIOException if cancelled while paused.
     */
    @Throws(InterruptedIOException::class)
    fun awaitIfPaused() {
        if (!isPaused) return
        synchronized(pauseLock) {
            while (isPaused) {
                try {
                    pauseLock.wait()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Job cancelled while paused")
                }
            }
        }
    }

    fun runOn(service: FileJobService) {
        this.service = service
        try {
            run()
        } catch (e: InterruptedIOException) {
            e.printStackTrace()
        } catch (e: Exception) {
            e.printStackTrace()
            AppLogStore.logError(service, "FILE_JOB", "${javaClass.simpleName} failed", e)
            val detail = e.localizedMessage?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            service.showToast(service.getString(R.string.file_job_error_generic, detail))
        } finally {
            setPaused(false)
            service.removeJobSnapshot(id)
            service.notificationManager.cancel(id)
        }
    }

    @Throws(IOException::class)
    protected abstract fun run()
}
