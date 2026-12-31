/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.ui

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.SwitchCompat
import androidx.core.graphics.ColorUtils
import androidx.core.widget.NestedScrollView
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.masticshell.android.files.R
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Centered Material Design 3 floating card menu dialog inspired by the Google Play Store popup.
 * Self-contained (no dependency on AppProvider, Settings, or PDF classes) so it can be shared
 * identically by the main app process and the isolated :pdf_viewer process.
 */
class Md3ActionSheetDialog private constructor(private val context: Context) {

    data class PillOption(
        val label: CharSequence,
        @DrawableRes val iconRes: Int,
        val selected: Boolean,
        val onSelect: () -> Unit
    )

    sealed class Row {
        data class Action(
            val title: CharSequence,
            val subtitle: CharSequence? = null,
            @DrawableRes val iconRes: Int = 0,
            val enabled: Boolean = true,
            val destructive: Boolean = false,
            val showChevron: Boolean = false,
            val dismissOnClick: Boolean = true,
            val onClick: () -> Unit
        ) : Row()

        data class Toggle(
            val title: CharSequence,
            val subtitle: CharSequence? = null,
            @DrawableRes val iconRes: Int = 0,
            val checked: Boolean,
            val enabled: Boolean = true,
            val haptic: Boolean = true,
            val onCheckedChange: (Boolean) -> Unit
        ) : Row()

        data class Radio(
            val title: CharSequence,
            val subtitle: CharSequence? = null,
            @DrawableRes val iconRes: Int = 0,
            val checked: Boolean,
            val dismissOnSelect: Boolean = false,
            val onSelect: () -> Unit
        ) : Row()
    }

    private sealed class Block {
        data class Section(val title: CharSequence) : Block()
        data class Pills(val options: List<PillOption>) : Block()
        data class Group(val rows: List<Row>, val scrollToChecked: Boolean = false) : Block()
    }

    private var titleText: CharSequence = ""
    private var subtitleText: CharSequence? = null
    private val blocks = mutableListOf<Block>()

    fun title(text: CharSequence) = apply { titleText = text }
    fun title(@StringRes resId: Int) = apply { titleText = context.getString(resId) }

    fun subtitle(text: CharSequence?) = apply {
        subtitleText = text?.takeIf { it.isNotBlank() }
    }

    fun section(title: CharSequence) = apply { blocks += Block.Section(title) }
    fun section(@StringRes resId: Int) = apply { blocks += Block.Section(context.getString(resId)) }

    fun pills(vararg options: PillOption) = apply {
        if (options.isNotEmpty()) blocks += Block.Pills(options.toList())
    }

    fun group(scrollToChecked: Boolean = false, build: GroupBuilder.() -> Unit) = apply {
        val builder = GroupBuilder(context)
        builder.build()
        if (builder.rows.isNotEmpty()) {
            blocks += Block.Group(builder.rows, scrollToChecked)
        }
    }

    class GroupBuilder(private val context: Context) {
        internal val rows = mutableListOf<Row>()

        fun action(
            @StringRes titleRes: Int,
            subtitle: CharSequence? = null,
            @DrawableRes iconRes: Int = 0,
            enabled: Boolean = true,
            destructive: Boolean = false,
            showChevron: Boolean = false,
            dismissOnClick: Boolean = true,
            onClick: () -> Unit
        ) {
            rows += Row.Action(
                title = context.getString(titleRes),
                subtitle = subtitle,
                iconRes = iconRes,
                enabled = enabled,
                destructive = destructive,
                showChevron = showChevron,
                dismissOnClick = dismissOnClick,
                onClick = onClick
            )
        }

        fun action(
            title: CharSequence,
            subtitle: CharSequence? = null,
            @DrawableRes iconRes: Int = 0,
            enabled: Boolean = true,
            destructive: Boolean = false,
            showChevron: Boolean = false,
            dismissOnClick: Boolean = true,
            onClick: () -> Unit
        ) {
            rows += Row.Action(
                title = title,
                subtitle = subtitle,
                iconRes = iconRes,
                enabled = enabled,
                destructive = destructive,
                showChevron = showChevron,
                dismissOnClick = dismissOnClick,
                onClick = onClick
            )
        }

        fun toggle(
            @StringRes titleRes: Int,
            subtitle: CharSequence? = null,
            @DrawableRes iconRes: Int = 0,
            checked: Boolean,
            enabled: Boolean = true,
            haptic: Boolean = true,
            onCheckedChange: (Boolean) -> Unit
        ) {
            rows += Row.Toggle(
                title = context.getString(titleRes),
                subtitle = subtitle,
                iconRes = iconRes,
                checked = checked,
                enabled = enabled,
                haptic = haptic,
                onCheckedChange = onCheckedChange
            )
        }

        fun radio(
            @StringRes titleRes: Int,
            subtitle: CharSequence? = null,
            @DrawableRes iconRes: Int = 0,
            checked: Boolean,
            dismissOnSelect: Boolean = false,
            onSelect: () -> Unit
        ) {
            rows += Row.Radio(
                title = context.getString(titleRes),
                subtitle = subtitle,
                iconRes = iconRes,
                checked = checked,
                dismissOnSelect = dismissOnSelect,
                onSelect = onSelect
            )
        }

        fun radio(
            title: CharSequence,
            subtitle: CharSequence? = null,
            @DrawableRes iconRes: Int = 0,
            checked: Boolean,
            dismissOnSelect: Boolean = false,
            onSelect: () -> Unit
        ) {
            rows += Row.Radio(
                title = title,
                subtitle = subtitle,
                iconRes = iconRes,
                checked = checked,
                dismissOnSelect = dismissOnSelect,
                onSelect = onSelect
            )
        }
    }

    fun show(): Dialog {
        val dm = context.resources.displayMetrics
        val d = dm.density
        fun dp(v: Float): Int = (v * d).roundToInt()
        fun dpf(v: Float): Float = v * d

        val isNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val supportsM3Switch = hasAttr(com.google.android.material.R.attr.colorOutline)

        val outerBg = resolveColor(
            com.google.android.material.R.attr.colorSurfaceContainer,
            if (isNight) 0xFF1E222A.toInt() else 0xFFEEF3FC.toInt()
        )
        val rowBg = if (isNight) {
            resolveColor(
                com.google.android.material.R.attr.colorSurfaceContainerHigh,
                0xFF282D37.toInt()
            )
        } else {
            resolveColor(
                com.google.android.material.R.attr.colorSurfaceContainerLowest,
                0xFFFFFFFF.toInt()
            )
        }
        val closeBg = resolveColor(
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
            if (isNight) 0xFF2B303B.toInt() else 0xFFE3EBF6.toInt()
        )
        val selectedBg = resolveColor(
            com.google.android.material.R.attr.colorPrimaryContainer,
            if (isNight) 0xFF004A77.toInt() else 0xFFC2E7FF.toInt()
        )
        val selectedFg = resolveColor(
            com.google.android.material.R.attr.colorOnPrimaryContainer,
            if (isNight) 0xFFC2E7FF.toInt() else 0xFF001D35.toInt()
        )
        val primaryColor = resolveColor(
            androidx.appcompat.R.attr.colorPrimary,
            if (isNight) 0xFFA8C7FA.toInt() else 0xFF0B57D0.toInt()
        )
        val textPrimary = resolveColor(
            android.R.attr.textColorPrimary,
            if (isNight) 0xFFE3E2E6.toInt() else 0xFF1B1B1F.toInt()
        )
        val textSecondary = resolveColor(
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            if (isNight) 0xFFC4C6D0.toInt() else 0xFF44474F.toInt()
        )
        val errorColor = resolveColor(
            androidx.appcompat.R.attr.colorError,
            if (isNight) 0xFFF2B8B5.toInt() else 0xFFB3261E.toInt()
        )
        val rippleColor = ColorUtils.setAlphaComponent(textPrimary, if (isNight) 34 else 22)
        val mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(true)

        val card = MaterialCardView(context).apply {
            radius = dpf(28f)
            cardElevation = dpf(8f)
            strokeWidth = 0
            setCardBackgroundColor(outerBg)
            useCompatPadding = false
            preventCornerOverlap = false
        }

        val rootColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Header (title + optional subtitle + circular tonal close button)
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22f), dp(18f), dp(16f), dp(10f))
        }

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12f)
            }
        }
        titleCol.addView(TextView(context).apply {
            text = titleText
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = mediumTypeface
            letterSpacing = -0.01f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        subtitleText?.let { sub ->
            titleCol.addView(TextView(context).apply {
                text = sub
                setTextColor(textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setPadding(0, dp(2f), 0, 0)
            })
        }
        header.addView(titleCol)

        val closeBtn = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(36f), dp(36f))
            background = createRoundedRipple(closeBg, rippleColor, dpf(18f), dpf(18f), dpf(18f), dpf(18f))
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.close)
            setOnClickListener { dialog.dismiss() }
            addView(ImageView(context).apply {
                layoutParams = FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER)
                setImageDrawable(AppCompatResources.getDrawable(context, R.drawable.close_icon_control_normal_24dp))
                imageTintList = ColorStateList.valueOf(textSecondary)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        }
        header.addView(closeBtn)
        rootColumn.addView(header)

        // Scrollable content body
        val maxBodyHeight = (dm.heightPixels * 0.72f).roundToInt()
        val scrollView = object : NestedScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val capped = MeasureSpec.makeMeasureSpec(maxBodyHeight, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, capped)
            }
        }.apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = true
            clipToPadding = false
            setPadding(dp(14f), dp(2f), dp(14f), dp(16f))
        }

        val bodyColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        var scrollTargetView: View? = null
        val outerR = dpf(18f)
        val innerR = dpf(6f)
        val rowGap = dp(2.5f)

        blocks.forEachIndexed { blockIdx, block ->
            when (block) {
                is Block.Section -> {
                    bodyColumn.addView(TextView(context).apply {
                        text = block.title
                        setTextColor(primaryColor)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = mediumTypeface
                        letterSpacing = 0.02f
                        setPadding(
                            dp(10f),
                            if (blockIdx == 0) dp(4f) else dp(12f),
                            dp(10f),
                            dp(6f)
                        )
                    })
                }

                is Block.Pills -> {
                    val pillRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            if (blockIdx > 0 && blocks[blockIdx - 1] !is Block.Section) {
                                topMargin = dp(10f)
                            }
                        }
                    }

                    val pillViews = mutableListOf<Triple<LinearLayout, ImageView, TextView>>()
                    var selectedIdx = block.options.indexOfFirst { it.selected }

                    fun refreshPills() {
                        pillViews.forEachIndexed { idx, (container, icon, label) ->
                            val isSel = idx == selectedIdx
                            val bgColor = if (isSel) selectedBg else rowBg
                            val fgColor = if (isSel) selectedFg else textPrimary
                            val icColor = if (isSel) selectedFg else textSecondary
                            container.background = createRoundedRipple(
                                bgColor, rippleColor, dpf(16f), dpf(16f), dpf(16f), dpf(16f)
                            )
                            label.setTextColor(fgColor)
                            icon.imageTintList = ColorStateList.valueOf(icColor)
                        }
                    }

                    block.options.forEachIndexed { idx, opt ->
                        val container = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER
                            minimumHeight = dp(48f)
                            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                            isClickable = true
                            isFocusable = true
                            layoutParams = LinearLayout.LayoutParams(
                                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                            ).apply {
                                if (idx > 0) marginStart = dp(8f)
                            }
                        }
                        val icon = ImageView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f)).apply {
                                marginEnd = dp(8f)
                            }
                            setImageDrawable(AppCompatResources.getDrawable(context, opt.iconRes))
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        }
                        val label = TextView(context).apply {
                            text = opt.label
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            typeface = mediumTypeface
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        }
                        container.addView(icon)
                        container.addView(label)
                        container.setOnClickListener {
                            if (selectedIdx != idx) {
                                selectedIdx = idx
                                refreshPills()
                                container.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                opt.onSelect()
                            }
                        }
                        pillViews += Triple(container, icon, label)
                        pillRow.addView(container)
                    }
                    refreshPills()
                    bodyColumn.addView(pillRow)
                }

                is Block.Group -> {
                    val groupCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            if (blockIdx > 0 && blocks[blockIdx - 1] !is Block.Section) {
                                topMargin = dp(10f)
                            }
                        }
                    }

                    val count = block.rows.size
                    val radioHolders = mutableListOf<RadioRowHolder>()
                    var selectedRadioIdx = block.rows.indexOfFirst { it is Row.Radio && it.checked }

                    fun updateRadioVisuals() {
                        radioHolders.forEach { h ->
                            val isSel = h.index == selectedRadioIdx
                            val bg = if (isSel) selectedBg else rowBg
                            val fg = if (isSel) selectedFg else textPrimary
                            val ic = if (isSel) selectedFg else textSecondary
                            h.container.background = createRoundedRipple(
                                bg, rippleColor, h.topR, h.topR, h.botR, h.botR
                            )
                            h.titleView.setTextColor(fg)
                            h.iconView?.imageTintList = ColorStateList.valueOf(ic)
                            h.checkView.visibility = if (isSel) View.VISIBLE else View.INVISIBLE
                            h.checkView.imageTintList = ColorStateList.valueOf(selectedFg)
                        }
                    }

                    block.rows.forEachIndexed { idx, row ->
                        val topR = if (idx == 0) outerR else innerR
                        val botR = if (idx == count - 1) outerR else innerR

                        val container = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            minimumHeight = dp(50f)
                            setPadding(dp(16f), dp(10f), dp(14f), dp(10f))
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply {
                                if (idx > 0) topMargin = rowGap
                            }
                        }

                        when (row) {
                            is Row.Action -> {
                                container.background = createRoundedRipple(
                                    rowBg, rippleColor, topR, topR, botR, botR
                                )
                                container.isEnabled = row.enabled
                                container.isClickable = row.enabled
                                container.isFocusable = row.enabled
                                container.alpha = if (row.enabled) 1f else 0.42f

                                val fgTitle = if (row.destructive) errorColor else textPrimary
                                val fgIcon = if (row.destructive) errorColor else textSecondary

                                if (row.iconRes != 0) {
                                    container.addView(ImageView(context).apply {
                                        layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f)).apply {
                                            marginEnd = dp(14f)
                                        }
                                        setImageDrawable(AppCompatResources.getDrawable(context, row.iconRes))
                                        imageTintList = ColorStateList.valueOf(fgIcon)
                                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                    })
                                }

                                val textCol = LinearLayout(context).apply {
                                    orientation = LinearLayout.VERTICAL
                                    layoutParams = LinearLayout.LayoutParams(
                                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                                    )
                                }
                                textCol.addView(TextView(context).apply {
                                    text = row.title
                                    setTextColor(fgTitle)
                                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                                    typeface = mediumTypeface
                                    maxLines = 1
                                    ellipsize = TextUtils.TruncateAt.END
                                })
                                if (!row.subtitle.isNullOrBlank()) {
                                    textCol.addView(TextView(context).apply {
                                        text = row.subtitle
                                        setTextColor(textSecondary)
                                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                                        maxLines = 1
                                        ellipsize = TextUtils.TruncateAt.END
                                        setPadding(0, dp(1f), 0, 0)
                                    })
                                }
                                container.addView(textCol)

                                if (row.showChevron) {
                                    container.addView(ImageView(context).apply {
                                        layoutParams = LinearLayout.LayoutParams(dp(18f), dp(18f)).apply {
                                            marginStart = dp(8f)
                                        }
                                        setImageDrawable(
                                            AppCompatResources.getDrawable(
                                                context, R.drawable.arrow_end_icon_white_24dp
                                            )
                                        )
                                        imageTintList = ColorStateList.valueOf(textSecondary)
                                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                    })
                                }

                                if (row.enabled) {
                                    container.setOnClickListener {
                                        if (row.dismissOnClick) dialog.dismiss()
                                        row.onClick()
                                    }
                                }
                            }

                            is Row.Toggle -> {
                                container.background = createRoundedRipple(
                                    rowBg, rippleColor, topR, topR, botR, botR
                                )
                                container.isEnabled = row.enabled
                                container.isClickable = row.enabled
                                container.isFocusable = row.enabled
                                container.alpha = if (row.enabled) 1f else 0.42f

                                if (row.iconRes != 0) {
                                    container.addView(ImageView(context).apply {
                                        layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f)).apply {
                                            marginEnd = dp(14f)
                                        }
                                        setImageDrawable(AppCompatResources.getDrawable(context, row.iconRes))
                                        imageTintList = ColorStateList.valueOf(textSecondary)
                                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                    })
                                }

                                val textCol = LinearLayout(context).apply {
                                    orientation = LinearLayout.VERTICAL
                                    layoutParams = LinearLayout.LayoutParams(
                                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                                    ).apply {
                                        marginEnd = dp(10f)
                                    }
                                }
                                textCol.addView(TextView(context).apply {
                                    text = row.title
                                    setTextColor(textPrimary)
                                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                                    typeface = mediumTypeface
                                    maxLines = 2
                                    ellipsize = TextUtils.TruncateAt.END
                                })
                                if (!row.subtitle.isNullOrBlank()) {
                                    textCol.addView(TextView(context).apply {
                                        text = row.subtitle
                                        setTextColor(textSecondary)
                                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                                        maxLines = 2
                                        ellipsize = TextUtils.TruncateAt.END
                                    })
                                }
                                container.addView(textCol)

                                val switchView: SwitchCompat = if (supportsM3Switch) {
                                    MaterialSwitch(context)
                                } else {
                                    SwitchCompat(context)
                                }.apply {
                                    isChecked = row.checked
                                    isClickable = false
                                    isFocusable = false
                                    minHeight = 0
                                    minimumHeight = 0
                                }
                                container.addView(switchView)

                                if (row.enabled) {
                                    container.setOnClickListener {
                                        val next = !switchView.isChecked
                                        switchView.isChecked = next
                                        if (row.haptic) {
                                            container.performHapticFeedback(
                                                HapticFeedbackConstants.CLOCK_TICK
                                            )
                                        }
                                        row.onCheckedChange(next)
                                    }
                                }
                            }

                            is Row.Radio -> {
                                container.isClickable = true
                                container.isFocusable = true

                                val iconView = if (row.iconRes != 0) {
                                    ImageView(context).apply {
                                        layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f)).apply {
                                            marginEnd = dp(14f)
                                        }
                                        setImageDrawable(AppCompatResources.getDrawable(context, row.iconRes))
                                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                    }.also { container.addView(it) }
                                } else null

                                val textCol = LinearLayout(context).apply {
                                    orientation = LinearLayout.VERTICAL
                                    layoutParams = LinearLayout.LayoutParams(
                                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                                    )
                                }
                                val titleView = TextView(context).apply {
                                    text = row.title
                                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                                    typeface = mediumTypeface
                                    maxLines = 1
                                    ellipsize = TextUtils.TruncateAt.END
                                }
                                textCol.addView(titleView)
                                if (!row.subtitle.isNullOrBlank()) {
                                    textCol.addView(TextView(context).apply {
                                        text = row.subtitle
                                        setTextColor(textSecondary)
                                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                                        maxLines = 1
                                        ellipsize = TextUtils.TruncateAt.END
                                    })
                                }
                                container.addView(textCol)

                                val checkView = ImageView(context).apply {
                                    layoutParams = LinearLayout.LayoutParams(dp(20f), dp(20f)).apply {
                                        marginStart = dp(10f)
                                    }
                                    setImageDrawable(
                                        AppCompatResources.getDrawable(
                                            context, R.drawable.check_icon_control_normal_24dp
                                        )
                                    )
                                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                }
                                container.addView(checkView)

                                radioHolders += RadioRowHolder(
                                    index = idx,
                                    container = container,
                                    iconView = iconView,
                                    titleView = titleView,
                                    checkView = checkView,
                                    topR = topR,
                                    botR = botR
                                )
                                if (block.scrollToChecked && row.checked) {
                                    scrollTargetView = container
                                }

                                container.setOnClickListener {
                                    selectedRadioIdx = idx
                                    updateRadioVisuals()
                                    container.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    if (row.dismissOnSelect) dialog.dismiss()
                                    row.onSelect()
                                }
                            }
                        }

                        groupCol.addView(container)
                    }

                    if (radioHolders.isNotEmpty()) {
                        updateRadioVisuals()
                    }
                    bodyColumn.addView(groupCol)
                }
            }
        }

        scrollView.addView(bodyColumn)
        rootColumn.addView(scrollView)
        card.addView(rootColumn)

        val wrapper = FrameLayout(context).apply {
            addView(
                card,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        dialog.setContentView(wrapper)

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.42f)
            val horizontalMargin = dp(44f)
            val desiredWidth = min(dm.widthPixels - horizontalMargin, dp(400f))
            setLayout(desiredWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        // Subtle Play Store-style scale + fade entrance
        card.alpha = 0f
        card.scaleX = 0.94f
        card.scaleY = 0.94f
        dialog.show()
        card.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(190L)
            .setInterpolator(FastOutSlowInInterpolator())
            .start()

        scrollTargetView?.let { target ->
            scrollView.post {
                val y = (target.top - dp(96f)).coerceAtLeast(0)
                scrollView.scrollTo(0, y)
            }
        }

        return dialog
    }

    private data class RadioRowHolder(
        val index: Int,
        val container: LinearLayout,
        val iconView: ImageView?,
        val titleView: TextView,
        val checkView: ImageView,
        val topR: Float,
        val botR: Float
    )

    private fun createRoundedRipple(
        fillColor: Int,
        rippleColor: Int,
        tl: Float,
        tr: Float,
        br: Float,
        bl: Float
    ): RippleDrawable {
        val radii = floatArrayOf(tl, tl, tr, tr, br, br, bl, bl)
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = radii
            setColor(fillColor)
        }
        // API 23-28 (Huawei Android 8/9) requires cornerRadii BEFORE non-opaque mask color so
        // GradientDrawable is never classified PixelFormat.OPAQUE (which renders a rectangular ripple).
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = radii
            setColor(0xFEFFFFFF.toInt())
        }
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    private fun resolveColor(attr: Int, fallback: Int): Int {
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(attr, tv, true)) {
            if (tv.resourceId != 0) context.getColor(tv.resourceId) else tv.data
        } else {
            fallback
        }
    }

    private fun hasAttr(attr: Int): Boolean {
        val tv = TypedValue()
        return context.theme.resolveAttribute(attr, tv, true)
    }

    companion object {
        fun builder(context: Context): Md3ActionSheetDialog = Md3ActionSheetDialog(context)
    }
}
