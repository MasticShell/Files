/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.TooltipCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.PointerIconCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.masticshell.android.files.R
import com.masticshell.android.files.filelist.DesktopChromeColors
import com.masticshell.android.files.filelist.DualPaneLogic
import com.masticshell.android.files.filelist.DualPaneLogic.TransferArrowDirection
import com.masticshell.android.files.util.dpToDimensionPixelSize
import com.masticshell.android.files.util.getColorByAttr
import kotlin.math.roundToInt

/**
 * Adaptive Material Design 3 center action & resize rail separating the two panels:
 * - Vertical (44dp wide) on Tablet / Chromebook / PC and Phone Landscape: pure vector circular
 *   MD3 icons (ZERO "F5"/"F6" text clutter; shortcuts strictly in hover tooltips).
 * - Horizontal (56dp tall) on Phone Portrait Stacked Top / Bottom: matches approved mockup
 *   with centered resize handle pill above left-aligned "Copier ↓ / Déplacer ↓" MD3 pills
 *   and right-aligned Swap / Mirror / Compare circular buttons.
 */
class DualPaneActionRailView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    interface Listener {
        fun onCopyToOppositeClicked()
        fun onMoveToOppositeClicked()
        fun onSwapPanesClicked()
        fun onMirrorPaneClicked()
        fun onToggleCompareClicked()
        fun onExitDualPaneClicked()
    }

    var listener: Listener? = null

    private val density = resources.displayMetrics.density
    private val visualCirclePx = context.dpToDimensionPixelSize(36f)
    private val phoneCirclePx = context.dpToDimensionPixelSize(34f)
    private val hitWidthVerticalPx = context.dpToDimensionPixelSize(44f)
    private val hitHeightVerticalPx = context.dpToDimensionPixelSize(46f)
    private val phoneHitCircleW = context.dpToDimensionPixelSize(44f)
    private val phoneHitCircleH = context.dpToDimensionPixelSize(44f)
    private val btnGapPx = context.dpToDimensionPixelSize(2f)
    private val visualIconPadPx = context.dpToDimensionPixelSize(8f)
    private val phoneIconPadPx = context.dpToDimensionPixelSize(8f)

    private var activePopupMenu: PopupMenu? = null

    // Vertical (Tablet/PC/Landscape) views
    private val verticalContainer: LinearLayout
    private val gripViewV: View
    private val copyButtonV: ImageButton
    private val moveButtonV: ImageButton
    private val dividerViewV: View
    private val swapButtonV: ImageButton
    private val mirrorButtonV: ImageButton
    private val compareButtonV: ImageButton
    private val exitButtonV: ImageButton
    private val overflowButtonV: ImageButton

    // Horizontal (Phone Portrait Stacked — exact mockup layout) views
    private val horizontalContainer: LinearLayout
    private val gripViewH: View
    private val copyPillH: TextView
    private val movePillH: TextView
    private val swapButtonH: ImageButton
    private val mirrorButtonH: ImageButton
    private val compareButtonH: ImageButton

    private val verticalInteractiveButtons: List<View>
    private val horizontalInteractiveButtons: List<View>

    private var isHorizontalBar = false
    private var showExitButton = true
    private var isCompactMode = false
    private var copyActionEnabled = false
    private var moveActionEnabled = false
    private var isCompareActive = false
    private var currentDirection = TransferArrowDirection.RIGHT

    private var colorPrimary = 0
    private var colorOnPrimary = 0
    private var colorPrimaryContainer = 0
    private var colorOnPrimaryContainer = 0
    private var colorNeutralBg = 0
    private var colorNeutralIcon = 0
    private var colorRestingFg = 0
    private var colorOutline = 0
    private var colorRipple = 0

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = false
        contentDescription = context.getString(R.string.dual_pane_resize_handle)

        resolveThemeColors()

        // --- Vertical Rail (Tablet / PC / Phone Landscape) ---
        verticalContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        gripViewV = View(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 2f * density
                setColor(ColorUtils.setAlphaComponent(colorNeutralIcon, 115))
            }
            layoutParams = LayoutParams((4f * density).roundToInt(), (26f * density).roundToInt()).apply {
                bottomMargin = (6f * density).roundToInt()
            }
        }
        copyButtonV = createVerticalCircleButton(
            R.drawable.ic_copy_arrow_right_24dp,
            R.string.dual_pane_copy_to_other
        ) { listener?.onCopyToOppositeClicked() }
        moveButtonV = createVerticalCircleButton(
            R.drawable.ic_move_arrow_right_24dp,
            R.string.dual_pane_move_to_other
        ) { listener?.onMoveToOppositeClicked() }
        dividerViewV = View(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setBackgroundColor(ColorUtils.setAlphaComponent(colorOutline, 135))
            layoutParams = LayoutParams((18f * density).roundToInt(), (1f * density).roundToInt().coerceAtLeast(1)).apply {
                topMargin = (4f * density).roundToInt()
                bottomMargin = (4f * density).roundToInt()
            }
        }
        swapButtonV = createVerticalCircleButton(
            R.drawable.ic_swap_horiz_24dp,
            R.string.dual_pane_swap
        ) { listener?.onSwapPanesClicked() }
        mirrorButtonV = createVerticalCircleButton(
            R.drawable.ic_equal_pane_24dp,
            R.string.dual_pane_mirror
        ) { listener?.onMirrorPaneClicked() }
        compareButtonV = createVerticalCircleButton(
            R.drawable.ic_compare_folders_24dp,
            R.string.dual_pane_compare
        ) { listener?.onToggleCompareClicked() }
        exitButtonV = createVerticalCircleButton(
            R.drawable.ic_dual_pane_24dp,
            R.string.dual_pane_exit
        ) { listener?.onExitDualPaneClicked() }
        overflowButtonV = createVerticalCircleButton(
            R.drawable.more_vertical_icon_control_normal_24dp,
            R.string.menu_more_options
        ) { showCompactOverflowMenu(it) }

        verticalInteractiveButtons = listOf(
            copyButtonV, moveButtonV, swapButtonV, mirrorButtonV, compareButtonV, exitButtonV, overflowButtonV
        )

        verticalContainer.addView(gripViewV)
        verticalContainer.addView(copyButtonV)
        verticalContainer.addView(moveButtonV)
        verticalContainer.addView(dividerViewV)
        verticalContainer.addView(swapButtonV)
        verticalContainer.addView(mirrorButtonV)
        verticalContainer.addView(compareButtonV)
        verticalContainer.addView(exitButtonV)
        verticalContainer.addView(overflowButtonV)

        // --- Horizontal Rail (Phone Portrait Stacked — Mockup-Faithful) ---
        horizontalContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            setPadding(0, (4f * density).roundToInt(), 0, (4f * density).roundToInt())
            visibility = View.GONE
        }
        gripViewH = View(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 2f * density
                setColor(ColorUtils.setAlphaComponent(colorNeutralIcon, 125))
            }
            layoutParams = LayoutParams((36f * density).roundToInt(), (4f * density).roundToInt()).apply {
                bottomMargin = (4f * density).roundToInt()
            }
        }
        val rowH = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            setPadding((2f * density).roundToInt(), 0, (2f * density).roundToInt(), 0)
        }
        copyPillH = createPhoneActionPill(R.string.dual_pane_copy_to_other) {
            listener?.onCopyToOppositeClicked()
        }
        movePillH = createPhoneActionPill(R.string.dual_pane_move_to_other) {
            listener?.onMoveToOppositeClicked()
        }.apply {
            (layoutParams as LayoutParams).marginStart = (6f * density).roundToInt()
        }
        val spacerH = View(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LayoutParams(0, 1, 1f)
        }
        swapButtonH = createPhoneCircleButton(
            R.drawable.ic_swap_horiz_24dp,
            R.string.dual_pane_swap
        ) { listener?.onSwapPanesClicked() }
        mirrorButtonH = createPhoneCircleButton(
            R.drawable.ic_equal_pane_24dp,
            R.string.dual_pane_mirror
        ) { listener?.onMirrorPaneClicked() }
        compareButtonH = createPhoneCircleButton(
            R.drawable.ic_compare_folders_24dp,
            R.string.dual_pane_compare
        ) { listener?.onToggleCompareClicked() }

        horizontalInteractiveButtons = listOf(
            copyPillH, movePillH, swapButtonH, mirrorButtonH, compareButtonH
        )

        rowH.addView(copyPillH)
        rowH.addView(movePillH)
        rowH.addView(spacerH)
        rowH.addView(swapButtonH)
        rowH.addView(mirrorButtonH)
        rowH.addView(compareButtonH)

        horizontalContainer.addView(gripViewH)
        horizontalContainer.addView(rowH)

        addView(verticalContainer)
        addView(horizontalContainer)

        applyOrientationLayout()
        applyVisualStates()
        updateCompactVisibility()
    }

    private fun resolveThemeColors() {
        val chrome = DesktopChromeColors.resolve(context)
        colorPrimary = context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
        colorOnPrimary = context.getColorByAttr(com.google.android.material.R.attr.colorOnPrimary)
        colorPrimaryContainer = context.getColorByAttr(
            com.google.android.material.R.attr.colorPrimaryContainer
        )
        colorOnPrimaryContainer = context.getColorByAttr(
            com.google.android.material.R.attr.colorOnPrimaryContainer
        )
        colorNeutralBg = chrome.inactiveTabHoverSurface
        colorNeutralIcon = context.getColorByAttr(
            com.google.android.material.R.attr.colorOnSurfaceVariant
        )
        val colorOnSurface = context.getColorByAttr(android.R.attr.textColorPrimary)
        // High-legibility resting foreground (>= 4.5:1 on surfaceContainerHigh in Light, Dark & AMOLED)
        colorRestingFg = ColorUtils.setAlphaComponent(colorOnSurface, 185)
        colorOutline = context.getColorByAttr(
            com.google.android.material.R.attr.colorOutlineVariant
        )
        colorRipple = ColorUtils.setAlphaComponent(colorNeutralIcon, 36)
    }

    private fun createVerticalCircleButton(
        iconRes: Int,
        tooltipRes: Int,
        onClick: (View) -> Unit
    ): ImageButton =
        ImageButton(context).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val label = context.getString(tooltipRes)
            contentDescription = label
            TooltipCompat.setTooltipText(this, label)
            imageTintList = ColorStateList.valueOf(colorNeutralIcon)
            layoutParams = LayoutParams(hitWidthVerticalPx, hitHeightVerticalPx).apply {
                topMargin = btnGapPx / 2
                bottomMargin = btnGapPx / 2
            }
            setVerticalCircleBackground(this, colorNeutralBg)
            setOnClickListener(onClick)
        }

    private fun createPhoneCircleButton(
        iconRes: Int,
        tooltipRes: Int,
        onClick: (View) -> Unit
    ): ImageButton =
        ImageButton(context).apply {
            setImageResource(iconRes)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val label = context.getString(tooltipRes)
            contentDescription = label
            TooltipCompat.setTooltipText(this, label)
            imageTintList = ColorStateList.valueOf(colorNeutralIcon)
            layoutParams = LayoutParams(phoneHitCircleW, phoneHitCircleH).apply {
                marginStart = (2f * density).roundToInt()
            }
            setPhoneCircleBackground(this, colorNeutralBg)
            setOnClickListener(onClick)
        }

    private fun createPhoneActionPill(
        tooltipRes: Int,
        onClick: (View) -> Unit
    ): TextView =
        TextView(context).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            contentDescription = context.getString(tooltipRes)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, (42f * density).roundToInt())
            isClickable = true
            isFocusable = true
            setPhonePillBackground(this, colorNeutralBg, bordered = true)
            setOnClickListener(onClick)
        }

    /**
     * Applies InsetDrawable ripple background AND immediately restores padding (because
     * View.setBackground(InsetDrawable) resets view padding to the drawable's own insets).
     */
    private fun setVerticalCircleBackground(btn: ImageButton, @ColorInt fillColor: Int) {
        val hInset = ((hitWidthVerticalPx - visualCirclePx) / 2).coerceAtLeast(0)
        val vInset = ((hitHeightVerticalPx - visualCirclePx) / 2).coerceAtLeast(0)
        btn.background = buildRoundedRipple(fillColor, visualCirclePx / 2f, hInset, vInset)
        btn.setPadding(
            hInset + visualIconPadPx,
            vInset + visualIconPadPx,
            hInset + visualIconPadPx,
            vInset + visualIconPadPx
        )
    }

    private fun setPhoneCircleBackground(btn: ImageButton, @ColorInt fillColor: Int) {
        val hInset = ((phoneHitCircleW - phoneCirclePx) / 2).coerceAtLeast(0)
        val vInset = ((phoneHitCircleH - phoneCirclePx) / 2).coerceAtLeast(0)
        btn.background = buildRoundedRipple(fillColor, phoneCirclePx / 2f, hInset, vInset)
        btn.setPadding(
            hInset + phoneIconPadPx,
            vInset + phoneIconPadPx,
            hInset + phoneIconPadPx,
            vInset + phoneIconPadPx
        )
    }

    private fun setPhonePillBackground(
        tv: TextView,
        @ColorInt fillColor: Int,
        bordered: Boolean = false
    ) {
        val vInset = (3f * density).roundToInt()
        val radius = 18f * density
        tv.background = buildRoundedRipple(fillColor, radius, 0, vInset, bordered)
        val hPad = (13f * density).roundToInt()
        tv.setPadding(hPad, 0, hPad, 0)
    }

    /**
     * API 23-28 safe bounded ripple: cornerRadius is configured BEFORE setColor(#FEFFFFFF)
     * so Huawei Android 8/9 never falls back to a rectangular highlight.
     */
    private fun buildRoundedRipple(
        @ColorInt fillColor: Int,
        radius: Float,
        hInset: Int,
        vInset: Int,
        bordered: Boolean = false
    ): Drawable {
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(fillColor)
            if (bordered) {
                setStroke(
                    (1f * density).roundToInt().coerceAtLeast(1),
                    ColorUtils.setAlphaComponent(colorOutline, 150)
                )
            }
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(0xFEFFFFFF.toInt())
        }
        val ripple = RippleDrawable(ColorStateList.valueOf(colorRipple), content, mask)
        return if (hInset > 0 || vInset > 0) {
            InsetDrawable(ripple, hInset, vInset, hInset, vInset)
        } else {
            ripple
        }
    }

    fun setShowExitButton(show: Boolean) {
        if (showExitButton == show) return
        showExitButton = show
        updateCompactVisibility()
    }

    fun setOrientationHorizontal(horizontal: Boolean) {
        if (isHorizontalBar == horizontal) return
        isHorizontalBar = horizontal
        applyOrientationLayout()
        applyVisualStates()
        updateCompactVisibility()
    }

    private fun applyOrientationLayout() {
        val pointerType = if (isHorizontalBar) {
            PointerIconCompat.TYPE_VERTICAL_DOUBLE_ARROW
        } else {
            PointerIconCompat.TYPE_HORIZONTAL_DOUBLE_ARROW
        }
        ViewCompat.setPointerIcon(this, PointerIconCompat.getSystemIcon(context, pointerType))
        verticalContainer.isVisible = !isHorizontalBar
        horizontalContainer.isVisible = isHorizontalBar
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        resolveThemeColors()
        applyVisualStates()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        resolveThemeColors()
        applyVisualStates()
    }

    fun updateState(
        direction: TransferArrowDirection,
        selectedCount: Int,
        compareActive: Boolean,
        copyEnabled: Boolean = selectedCount > 0,
        moveEnabled: Boolean = selectedCount > 0
    ) {
        val nextCopy = selectedCount > 0 && copyEnabled
        val nextMove = selectedCount > 0 && moveEnabled
        if (currentDirection == direction &&
            copyActionEnabled == nextCopy &&
            moveActionEnabled == nextMove &&
            isCompareActive == compareActive
        ) {
            return
        }
        currentDirection = direction
        copyActionEnabled = nextCopy
        moveActionEnabled = nextMove
        isCompareActive = compareActive
        applyVisualStates()
    }

    private fun applyVisualStates() {
        // 1. Vertical Rail (pure vector icons, symmetrical Copy + Move arrows)
        val copyRes = when (currentDirection) {
            TransferArrowDirection.RIGHT -> R.drawable.ic_copy_arrow_right_24dp
            TransferArrowDirection.LEFT -> R.drawable.ic_copy_arrow_left_24dp
            TransferArrowDirection.DOWN -> R.drawable.ic_copy_arrow_down_24dp
            TransferArrowDirection.UP -> R.drawable.ic_copy_arrow_up_24dp
        }
        val moveRes = when (currentDirection) {
            TransferArrowDirection.RIGHT -> R.drawable.ic_move_arrow_right_24dp
            TransferArrowDirection.LEFT -> R.drawable.ic_move_arrow_left_24dp
            TransferArrowDirection.DOWN -> R.drawable.ic_move_arrow_down_24dp
            TransferArrowDirection.UP -> R.drawable.ic_move_arrow_up_24dp
        }
        copyButtonV.setImageResource(copyRes)
        moveButtonV.setImageResource(moveRes)

        copyButtonV.isEnabled = copyActionEnabled
        moveButtonV.isEnabled = moveActionEnabled
        copyButtonV.alpha = 1f
        moveButtonV.alpha = 1f

        setVerticalCircleBackground(
            copyButtonV,
            if (copyActionEnabled) colorPrimary else colorNeutralBg
        )
        copyButtonV.imageTintList = ColorStateList.valueOf(
            if (copyActionEnabled) colorOnPrimary else colorRestingFg
        )

        setVerticalCircleBackground(
            moveButtonV,
            if (moveActionEnabled) colorPrimaryContainer else colorNeutralBg
        )
        moveButtonV.imageTintList = ColorStateList.valueOf(
            if (moveActionEnabled) colorOnPrimaryContainer else colorRestingFg
        )

        setVerticalCircleBackground(swapButtonV, colorNeutralBg)
        setVerticalCircleBackground(mirrorButtonV, colorNeutralBg)
        setVerticalCircleBackground(exitButtonV, colorNeutralBg)
        setVerticalCircleBackground(overflowButtonV, colorNeutralBg)
        setVerticalCircleBackground(
            compareButtonV,
            if (isCompareActive) colorPrimaryContainer else colorNeutralBg
        )
        compareButtonV.imageTintList = ColorStateList.valueOf(
            if (isCompareActive) colorOnPrimaryContainer else colorNeutralIcon
        )

        // 2. Horizontal Phone Portrait Rail (Mockup pills: "Copier ↓", "Déplacer ↓" + Swap / = / Compare)
        val arrowGlyph = when (currentDirection) {
            TransferArrowDirection.DOWN -> "↓"
            TransferArrowDirection.UP -> "↑"
            TransferArrowDirection.RIGHT -> "→"
            TransferArrowDirection.LEFT -> "←"
        }
        copyPillH.text = "${context.getString(R.string.dual_pane_copy_short)} $arrowGlyph"
        movePillH.text = "${context.getString(R.string.dual_pane_move_short)} $arrowGlyph"
        copyPillH.isEnabled = copyActionEnabled
        movePillH.isEnabled = moveActionEnabled
        copyPillH.alpha = 1f
        movePillH.alpha = 1f

        setPhonePillBackground(
            copyPillH,
            if (copyActionEnabled) colorPrimary else colorNeutralBg,
            bordered = !copyActionEnabled
        )
        copyPillH.setTextColor(if (copyActionEnabled) colorOnPrimary else colorRestingFg)

        setPhonePillBackground(
            movePillH,
            if (moveActionEnabled) colorPrimaryContainer else colorNeutralBg,
            bordered = !moveActionEnabled
        )
        movePillH.setTextColor(if (moveActionEnabled) colorOnPrimaryContainer else colorRestingFg)

        setPhoneCircleBackground(swapButtonH, colorNeutralBg)
        setPhoneCircleBackground(mirrorButtonH, colorNeutralBg)
        setPhoneCircleBackground(
            compareButtonH,
            if (isCompareActive) colorPrimaryContainer else colorNeutralBg
        )
        compareButtonH.imageTintList = ColorStateList.valueOf(
            if (isCompareActive) colorOnPrimaryContainer else colorNeutralIcon
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (isHorizontalBar) {
            if (isCompactMode) {
                isCompactMode = false
                post { updateCompactVisibility() }
            }
            return
        }
        val axisDp = (h / density).roundToInt()
        val nextCompact = h > 0 && DualPaneLogic.isRailCompactMode(axisDp)
        if (nextCompact != isCompactMode) {
            isCompactMode = nextCompact
            post { updateCompactVisibility() }
        }
    }

    private fun updateCompactVisibility() {
        swapButtonV.isVisible = !isCompactMode
        mirrorButtonV.isVisible = !isCompactMode
        compareButtonV.isVisible = !isCompactMode
        exitButtonV.isVisible = !isCompactMode && showExitButton
        overflowButtonV.isVisible = isCompactMode
        dividerViewV.isVisible = true
    }

    override fun onDetachedFromWindow() {
        activePopupMenu?.dismiss()
        activePopupMenu = null
        super.onDetachedFromWindow()
    }

    private fun showCompactOverflowMenu(anchor: View) {
        activePopupMenu?.dismiss()
        val popup = PopupMenu(context, anchor)
        activePopupMenu = popup
        popup.menu.add(Menu.NONE, ID_SWAP, 0, R.string.dual_pane_swap_short)
        popup.menu.add(Menu.NONE, ID_MIRROR, 1, R.string.dual_pane_mirror_short)
        popup.menu.add(Menu.NONE, ID_COMPARE, 2, R.string.dual_pane_compare_short).apply {
            isCheckable = true
            isChecked = isCompareActive
        }
        if (showExitButton) {
            popup.menu.add(Menu.NONE, ID_EXIT, 3, R.string.dual_pane_exit)
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                ID_SWAP -> { listener?.onSwapPanesClicked(); true }
                ID_MIRROR -> { listener?.onMirrorPaneClicked(); true }
                ID_COMPARE -> { listener?.onToggleCompareClicked(); true }
                ID_EXIT -> { listener?.onExitDualPaneClicked(); true }
                else -> false
            }
        }
        popup.setOnDismissListener {
            if (activePopupMenu === popup) activePopupMenu = null
        }
        popup.show()
    }

    fun isPointOverInteractiveButton(localX: Float, localY: Float): Boolean {
        val candidates = if (isHorizontalBar) horizontalInteractiveButtons else verticalInteractiveButtons
        val myLoc = IntArray(2)
        val btnLoc = IntArray(2)
        getLocationOnScreen(myLoc)
        val screenX = myLoc[0] + localX
        val screenY = myLoc[1] + localY
        return candidates.any { btn ->
            if (btn.visibility != View.VISIBLE) return@any false
            btn.getLocationOnScreen(btnLoc)
            screenX >= btnLoc[0] && screenX <= btnLoc[0] + btn.width &&
                screenY >= btnLoc[1] && screenY <= btnLoc[1] + btn.height
        }
    }

    companion object {
        private const val ID_SWAP = 1
        private const val ID_MIRROR = 2
        private const val ID_COMPARE = 3
        private const val ID_EXIT = 4
    }
}
