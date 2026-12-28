/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import com.masticshell.android.files.app.AppActivity
import com.masticshell.android.files.app.application
import com.masticshell.android.files.file.MimeType
import com.masticshell.android.files.file.asMimeTypeOrNull
import com.masticshell.android.files.file.fileProviderUri
import com.masticshell.android.files.filejob.FileJobService
import com.masticshell.android.files.provider.archive.isArchivePath
import com.masticshell.android.files.provider.linux.isLinuxPath
import com.masticshell.android.files.settings.DefaultAppCategory
import com.masticshell.android.files.settings.DefaultAppRule
import com.masticshell.android.files.settings.DefaultAppsStore
import com.masticshell.android.files.settings.Settings
import com.masticshell.android.files.util.createIntent
import com.masticshell.android.files.util.createViewIntent
import com.masticshell.android.files.util.extraPath
import com.masticshell.android.files.util.putArgs
import com.masticshell.android.files.util.startActivitySafe
import com.masticshell.android.files.util.withChooser
import com.masticshell.android.files.viewer.image.ImageViewerActivity
import com.masticshell.android.files.viewer.pdf.PdfViewerContract
import com.masticshell.android.files.viewer.text.TextEditorActivity
import com.masticshell.android.files.viewer.text.TextEditorContract
import com.masticshell.android.files.viewer.text.TextFileFormatHelper
import java8.nio.file.Path

class OpenFileActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val intent = intent
        val path = intent.extraPath
        val mimeType = intent.type?.asMimeTypeOrNull()
        if (path != null && mimeType != null) {
            openFile(path, mimeType)
        }
        finishAndRemoveTask()
    }

    private fun openFile(path: Path, mimeType: MimeType) {
        if (path.isArchivePath) {
            FileJobService.open(path, mimeType, false, this)
            return
        }
        val fileName = path.fileName?.toString().orEmpty()
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val rule = DefaultAppsStore.resolveRule(this, mimeType, ext)

        val useBuiltInPdf = mimeType == MimeType.PDF &&
            (rule == DefaultAppRule.BuiltIn ||
                (rule == DefaultAppRule.Default && Settings.USE_BUILT_IN_PDF_VIEWER.value == true))
        if (useBuiltInPdf) {
            val localFile = if (path.isLinuxPath) path.toFile() else null
            PdfViewerContract.launchOrFocus(
                activity = this,
                uri = path.fileProviderUri,
                displayName = path.fileName?.toString(),
                displayPath = localFile?.absolutePath ?: path.toUserFriendlyString(),
                fileSize = localFile?.takeIf { it.isFile }?.length() ?: -1L,
                onLaunch = { startActivitySafe(it) }
            )
            return
        }

        val effectiveChooser = rule == DefaultAppRule.AlwaysAsk
        val category = DefaultAppCategory.fromMimeAndExt(mimeType, ext)
        val isTextLike = category == DefaultAppCategory.TEXT ||
            TextFileFormatHelper.isEditableTextFileName(fileName)
        val intent = path.fileProviderUri.createViewIntent(mimeType)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            .apply {
                if (mimeType != MimeType.PDF) {
                    extraPath = path
                }
                when (rule) {
                    DefaultAppRule.BuiltIn -> {
                        when {
                            category == DefaultAppCategory.IMAGES ->
                                setClass(this@OpenFileActivity, ImageViewerActivity::class.java)
                            category == DefaultAppCategory.TEXT || isTextLike ->
                                setClass(this@OpenFileActivity, TextEditorActivity::class.java)
                        }
                    }
                    DefaultAppRule.Default -> {
                        if (!effectiveChooser && isTextLike) {
                            val resolved = try {
                                @Suppress("DEPRECATION")
                                packageManager.resolveActivity(
                                    this,
                                    PackageManager.MATCH_DEFAULT_ONLY
                                )?.activityInfo
                            } catch (_: Exception) {
                                null
                            }
                            if (resolved?.packageName == packageName &&
                                resolved.name == TextEditorActivity::class.java.name
                            ) {
                                setClass(this@OpenFileActivity, TextEditorActivity::class.java)
                            }
                        }
                    }
                    is DefaultAppRule.ExternalApp -> {
                        if (DefaultAppsStore.isComponentInstalled(this@OpenFileActivity, rule)) {
                            component = ComponentName(rule.packageName, rule.activityName)
                        }
                    }
                    else -> {}
                }
            }
            .let {
                if (effectiveChooser) {
                    it.withChooser(
                        OpenFileAsDialogActivity::class.createIntent()
                            .putArgs(OpenFileAsDialogFragment.Args(path))
                    )
                } else {
                    it
                }
            }
        if (!effectiveChooser && intent.component?.className == TextEditorActivity::class.java.name) {
            TextEditorContract.launchOrFocusIntent(this, intent) { startActivitySafe(it) }
        } else {
            startActivitySafe(intent)
        }
    }

    companion object {
        private const val ACTION_OPEN_FILE = "com.masticshell.android.files.intent.action.OPEN_FILE"

        fun createIntent(path: Path, mimeType: MimeType): Intent =
            Intent(ACTION_OPEN_FILE)
                .setPackage(application.packageName)
                .setType(mimeType.value)
                .apply { extraPath = path }
    }
}
