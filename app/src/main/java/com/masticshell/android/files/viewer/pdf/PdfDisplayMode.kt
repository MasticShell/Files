/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

enum class PdfDisplayMode(val id: String) {
    VERTICAL_CONTINUOUS("vertical"),
    HORIZONTAL_PAGER("horizontal"),
    DOUBLE_PAGE("double");

    companion object {
        fun fromId(id: String?): PdfDisplayMode =
            entries.firstOrNull { it.id == id } ?: VERTICAL_CONTINUOUS
    }
}
