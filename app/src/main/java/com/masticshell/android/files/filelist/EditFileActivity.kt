/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.filelist

import android.os.Bundle
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import com.masticshell.android.files.app.AppActivity
import com.masticshell.android.files.file.MimeType
import com.masticshell.android.files.file.fileProviderUri
import com.masticshell.android.files.util.ParcelableArgs
import com.masticshell.android.files.util.ParcelableParceler
import com.masticshell.android.files.util.args
import com.masticshell.android.files.util.createEditIntent
import com.masticshell.android.files.util.startActivitySafe

// Use a trampoline activity so that we can have a proper icon and title.
class EditFileActivity : AppActivity() {
    private val args by args<Args>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        startActivitySafe(args.path.fileProviderUri.createEditIntent(args.mimeType))
        finish()
    }

    @Parcelize
    class Args(
        val path: @WriteWith<ParcelableParceler> Path,
        val mimeType: MimeType
    ) : ParcelableArgs
}
