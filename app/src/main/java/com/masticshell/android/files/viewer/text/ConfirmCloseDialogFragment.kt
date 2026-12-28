/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.masticshell.android.files.R
import com.masticshell.android.files.util.ParcelableArgs
import com.masticshell.android.files.util.args
import com.masticshell.android.files.util.putArgs
import com.masticshell.android.files.util.show
import kotlinx.parcelize.Parcelize

class ConfirmCloseDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    private val listener: Listener
        get() = requireParentFragment() as Listener

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val message = if (args.fileName.isNotBlank()) {
            getString(R.string.text_editor_unsaved_changes_file_message, args.fileName)
        } else {
            getString(R.string.text_editor_unsaved_changes_message)
        }
        return MaterialAlertDialogBuilder(requireContext(), theme)
            .setMessage(message)
            .setPositiveButton(R.string.save) { _, _ -> listener.saveAndCloseTab(args.tabId) }
            .setNeutralButton(R.string.keep_editing, null)
            .setNegativeButton(R.string.discard) { _, _ -> listener.discardAndCloseTab(args.tabId) }
            .create()
    }

    companion object {
        fun show(tabId: String, fileName: String, fragment: Fragment) {
            if (fragment.childFragmentManager.findFragmentByTag(ConfirmCloseDialogFragment::class.java.name) != null) {
                return
            }
            ConfirmCloseDialogFragment().putArgs(Args(tabId, fileName)).show(fragment)
        }
    }

    @Parcelize
    class Args(val tabId: String, val fileName: String) : ParcelableArgs

    interface Listener {
        fun saveAndCloseTab(tabId: String)
        fun discardAndCloseTab(tabId: String)
    }
}
