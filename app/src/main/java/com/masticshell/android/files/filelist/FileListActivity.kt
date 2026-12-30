/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.result.contract.ActivityResultContract
import androidx.fragment.app.commit
import java8.nio.file.Path
import com.masticshell.android.files.app.AppActivity
import com.masticshell.android.files.file.MimeType
import com.masticshell.android.files.util.createIntent
import com.masticshell.android.files.util.extraPath
import com.masticshell.android.files.util.putArgs

class FileListActivity : AppActivity() {
    private lateinit var fragment: FileListFragment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Calls ensureSubDecor().
        findViewById<View>(android.R.id.content)
        if (savedInstanceState == null) {
            fragment = FileListFragment().putArgs(FileListFragment.Args(intent))
            supportFragmentManager.commit { add(android.R.id.content, fragment) }
        } else {
            fragment = supportFragmentManager.findFragmentById(android.R.id.content)
                as FileListFragment
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (this::fragment.isInitialized) {
            fragment.handleExternalIntent(intent)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (this::fragment.isInitialized && fragment.handleDesktopKeyEvent(event)) {
            return true
        }
        if (this::fragment.isInitialized && fragment.handleTvKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (this::fragment.isInitialized && fragment.handleDesktopGenericMotionEvent(event)) {
            return true
        }
        if (super.dispatchGenericMotionEvent(event)) {
            return true
        }
        // Suppress Android's synthesized KEYCODE_BACK on unconsumed right-click (secondary button)
        // anywhere in the explorer chrome/empty areas without blocking child listeners.
        val action = event.actionMasked
        if ((action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) &&
            event.actionButton == MotionEvent.BUTTON_SECONDARY
        ) {
            return true
        }
        return false
    }

    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (this::fragment.isInitialized && fragment.onKeyShortcut(keyCode, event)) {
            return true
        }
        return super.onKeyShortcut(keyCode, event)
    }

    companion object {
        const val EXTRA_DESTINATION =
            "com.masticshell.android.files.intent.extra.DESTINATION"
        const val EXTRA_OPEN_TRANSFERS =
            "com.masticshell.android.files.intent.extra.OPEN_TRANSFERS"
        const val EXTRA_HIGHLIGHT_PATH =
            "com.masticshell.android.files.intent.extra.HIGHLIGHT_PATH"
        const val EXTRA_PICK_START_ON_HOME =
            "com.masticshell.android.files.intent.extra.PICK_START_ON_HOME"
        const val EXTRA_RETURN_TO_CALLER =
            "com.masticshell.android.files.intent.extra.RETURN_TO_CALLER"

        fun createViewIntent(
            path: Path,
            highlightPath: Path? = null,
            returnToCaller: Boolean = false
        ): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_VIEW)
                .apply {
                    extraPath = path
                    if (highlightPath != null) {
                        putExtra(EXTRA_HIGHLIGHT_PATH, highlightPath.toUri().toString())
                    }
                    if (returnToCaller) {
                        putExtra(EXTRA_RETURN_TO_CALLER, true)
                    }
                }

        fun createPickCreateDocumentIntent(mimeType: String, fileName: String): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_CREATE_DOCUMENT)
                .setType(mimeType)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_TITLE, fileName)
                .putExtra(EXTRA_PICK_START_ON_HOME, true)

        fun createPickOpenDocumentIntent(mimeTypes: Array<String>): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_OPEN_DOCUMENT)
                .setType(MimeType.ANY.value)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
                .putExtra(EXTRA_PICK_START_ON_HOME, true)

        fun createOpenTransfersIntent(): Intent =
            FileListActivity::class.createIntent()
                .putExtra(EXTRA_OPEN_TRANSFERS, true)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
    }

    class OpenFileContract : ActivityResultContract<List<MimeType>, Path?>() {
        override fun createIntent(context: Context, input: List<MimeType>): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_OPEN_DOCUMENT)
                .setType(MimeType.ANY.value)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_MIME_TYPES, input.map { it.value }.toTypedArray())

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            if (resultCode == RESULT_OK) intent?.extraPath else null
    }

    class CreateFileContract : ActivityResultContract<Triple<MimeType, String?, Path?>, Path?>() {
        override fun createIntent(
            context: Context,
            input: Triple<MimeType, String?, Path?>
        ): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_CREATE_DOCUMENT)
                .setType(input.first.value)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .apply {
                    input.second?.let { putExtra(Intent.EXTRA_TITLE, it) }
                    input.third?.let { extraPath = it }
                }

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            if (resultCode == RESULT_OK) intent?.extraPath else null
    }

    class OpenDirectoryContract : ActivityResultContract<Path?, Path?>() {
        override fun createIntent(context: Context, input: Path?): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .apply { input?.let { extraPath = it } }

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            if (resultCode == RESULT_OK) intent?.extraPath else null
    }
}
