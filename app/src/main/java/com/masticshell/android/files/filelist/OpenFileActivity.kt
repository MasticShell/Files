/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.content.Intent
import android.os.Bundle
import java8.nio.file.Path
import com.masticshell.android.files.app.AppActivity
import com.masticshell.android.files.app.application
import com.masticshell.android.files.file.MimeType
import com.masticshell.android.files.file.asMimeTypeOrNull
import com.masticshell.android.files.file.fileProviderUri
import com.masticshell.android.files.filejob.FileJobService
import com.masticshell.android.files.provider.archive.isArchivePath
import com.masticshell.android.files.util.createViewIntent
import com.masticshell.android.files.util.extraPath
import com.masticshell.android.files.util.startActivitySafe

class OpenFileActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val intent = intent
        val path = intent.extraPath
        val mimeType = intent.type?.asMimeTypeOrNull()
        if (path != null && mimeType != null) {
            openFile(path, mimeType)
        }
        finish()
    }

    private fun openFile(path: Path, mimeType: MimeType) {
        if (path.isArchivePath) {
            FileJobService.open(path, mimeType, false, this)
        } else if (mimeType == MimeType.PDF &&
            com.masticshell.android.files.settings.Settings.USE_BUILT_IN_PDF_VIEWER.value
                == true
        ) {
            val intent = com.masticshell.android.files.viewer.pdf.PdfViewerContract
                .createLaunchIntent(
                    context = this,
                    uri = path.fileProviderUri,
                    displayName = path.fileName?.toString()
                )
            startActivitySafe(intent)
        } else {
            val intent = path.fileProviderUri.createViewIntent(mimeType)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                .apply {
                    if (mimeType != MimeType.PDF) {
                        extraPath = path
                    }
                }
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
