/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.filejob

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.masticshell.android.files.app.application

class FileJobReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val jobId = intent.getIntExtra(EXTRA_JOB_ID, 0)
        when (val action = intent.action) {
            ACTION_CANCEL -> FileJobService.cancelJob(jobId)
            ACTION_TOGGLE_PAUSE -> FileJobService.togglePauseJob(jobId)
            else -> throw IllegalArgumentException(action)
        }
    }

    companion object {
        private const val ACTION_CANCEL = "cancel"
        private const val ACTION_TOGGLE_PAUSE = "toggle_pause"

        private const val EXTRA_JOB_ID = "jobId"

        fun createIntent(jobId: Int): Intent =
            Intent(application, FileJobReceiver::class.java)
                .setAction(ACTION_CANCEL)
                .putExtra(EXTRA_JOB_ID, jobId)

        fun createTogglePauseIntent(jobId: Int): Intent =
            Intent(application, FileJobReceiver::class.java)
                .setAction(ACTION_TOGGLE_PAUSE)
                .putExtra(EXTRA_JOB_ID, jobId)
    }
}
