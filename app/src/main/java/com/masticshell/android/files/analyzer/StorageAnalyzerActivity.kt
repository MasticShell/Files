/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.analyzer

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.view.View
import androidx.fragment.app.commit
import com.masticshell.android.files.app.AppActivity

class StorageAnalyzerActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        findViewById<View>(android.R.id.content)
        if (savedInstanceState == null) {
            @Suppress("DEPRECATION")
            val defaultPath = Environment.getExternalStorageDirectory().absolutePath
            val volumePath = intent.getStringExtra(EXTRA_VOLUME_PATH) ?: defaultPath
            val volumeTitle = intent.getStringExtra(EXTRA_VOLUME_TITLE)
            val fragment = StorageAnalyzerFragment.newInstance(volumePath, volumeTitle)
            supportFragmentManager.commit { add(android.R.id.content, fragment) }
        }
    }

    companion object {
        private const val EXTRA_VOLUME_PATH =
            "com.masticshell.android.files.intent.extra.VOLUME_PATH"
        private const val EXTRA_VOLUME_TITLE =
            "com.masticshell.android.files.intent.extra.VOLUME_TITLE"

        fun createIntent(
            context: Context,
            volumePath: String? = null,
            volumeTitle: String? = null
        ): Intent = Intent(context, StorageAnalyzerActivity::class.java).apply {
            if (volumePath != null) putExtra(EXTRA_VOLUME_PATH, volumePath)
            if (volumeTitle != null) putExtra(EXTRA_VOLUME_TITLE, volumeTitle)
        }
    }
}
