/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.about

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.fragment.app.commit
import com.masticshell.android.files.app.AppActivity
import com.masticshell.android.files.logging.LogKind

class LogViewerActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        findViewById<View>(android.R.id.content)
        if (savedInstanceState == null) {
            val raw = intent.getStringExtra(EXTRA_KIND)
            val kind = runCatching { LogKind.valueOf(raw ?: "") }.getOrDefault(LogKind.ACTIVITY)
            supportFragmentManager.commit {
                add(android.R.id.content, LogViewerFragment.newInstance(kind))
            }
        }
    }

    companion object {
        private const val EXTRA_KIND = "com.masticshell.android.files.intent.extra.LOG_KIND"

        fun createIntent(context: Context, kind: LogKind): Intent =
            Intent(context, LogViewerActivity::class.java)
                .putExtra(EXTRA_KIND, kind.name)
    }
}
