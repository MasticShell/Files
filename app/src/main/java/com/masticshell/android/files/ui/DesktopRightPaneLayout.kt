/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.ui

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.widget.LinearLayout

/**
 * Right-pane vertical container on w720dp+ that draws child[1] (DesktopContentCardLayout) BEFORE
 * child[0] (tabBarContainer) so sculpted Chrome active-tab concave fillets seamlessly overlay
 * the 1dp negative-margin seam onto the card's top border.
 */
class DesktopRightPaneLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    var onBeforeDraw: (() -> Unit)? = null

    init {
        isChildrenDrawingOrderEnabled = true
    }

    override fun dispatchDraw(canvas: Canvas) {
        onBeforeDraw?.invoke()
        super.dispatchDraw(canvas)
    }

    override fun getChildDrawingOrder(childCount: Int, drawingPosition: Int): Int {
        if (childCount == 2) {
            return if (drawingPosition == 0) 1 else 0
        }
        return super.getChildDrawingOrder(childCount, drawingPosition)
    }
}
