/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.ui

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager

/**
 * Horizontal LinearLayoutManager for the Chrome-style desktop tab strip. Assigns the dynamically
 * computed adaptive tab width directly during child measurement so [DesktopTabStripLayout] can
 * resize all tabs smoothly at 120fps during sidebar drags without mutating the RecyclerView adapter.
 */
class AdaptiveTabLayoutManager(context: Context) : LinearLayoutManager(context, HORIZONTAL, false) {
    var tabWidthPx: Int = 0

    override fun measureChildWithMargins(child: View, widthUsed: Int, heightUsed: Int) {
        if (tabWidthPx > 0) {
            val lp = child.layoutParams
            if (lp.width != tabWidthPx) {
                lp.width = tabWidthPx
            }
        }
        super.measureChildWithMargins(child, widthUsed, heightUsed)
    }
}
