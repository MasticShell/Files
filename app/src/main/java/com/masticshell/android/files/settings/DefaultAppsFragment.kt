/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.settings

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.masticshell.android.files.R
import com.masticshell.android.files.databinding.DefaultAppsFragmentBinding
import com.masticshell.android.files.ui.Md3ActionSheetDialog
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.showToast
import java.util.Locale

class DefaultAppsFragment : Fragment() {
    private lateinit var binding: DefaultAppsFragmentBinding
    private var detailedExpanded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setHasOptionsMenu(true)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = DefaultAppsFragmentBinding.inflate(inflater, container, false)
        .also { binding = it }
        .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.setTitle(R.string.settings_default_apps_title)
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.detailedToggleCard.setOnClickListener {
            detailedExpanded = !detailedExpanded
            updateDetailedVisibility()
        }
        binding.addExtensionButton.setOnClickListener {
            showAddExtensionDialog()
        }

        renderCategories()
        updateDetailedVisibility()
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)
        menu.add(0, MENU_RESET, 0, R.string.default_apps_reset_all)
            .setIcon(R.drawable.reset_icon_white_24dp)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.findItem(MENU_RESET)?.icon?.setTint(
            resolveColor(androidx.appcompat.R.attr.colorControlNormal)
        )
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            MENU_RESET -> {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.default_apps_reset_all)
                    .setMessage(R.string.default_apps_reset_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.volume_default_reset) { _, _ ->
                        DefaultAppsStore.clearAll(requireContext().applicationContext)
                        renderCategories()
                        if (detailedExpanded) renderExtensions()
                    }
                    .show()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun updateDetailedVisibility() {
        binding.extensionsContainer.isVisible = detailedExpanded
        binding.addExtensionButton.isVisible = detailedExpanded
        binding.detailedToggleSubtitle.setText(
            if (detailedExpanded) R.string.default_apps_detailed_toggle_hide
            else R.string.default_apps_detailed_toggle_show
        )
        if (detailedExpanded) {
            renderExtensions()
        }
    }

    private fun renderCategories() {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val container = binding.categoriesContainer
        container.removeAllViews()

        for (cat in DefaultAppCategory.entries) {
            val rule = DefaultAppsStore.getCategoryRule(ctx, cat)
            val isCustomized = rule != DefaultAppRule.Default
            val card = MaterialCardView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * d).toInt() }
                radius = 18f * d
                cardElevation = 0f
                strokeWidth = 0
                isClickable = true
                isFocusable = true
                setCardBackgroundColor(
                    resolveColor(com.google.android.material.R.attr.colorSurfaceContainerLow)
                )
                setOnClickListener { showCategoryPicker(cat) }
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (64 * d).toInt()
                setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
            }
            val badge = MaterialCardView(ctx).apply {
                val sz = (40 * d).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz)
                radius = 12f * d
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(
                    resolveColor(
                        if (isCustomized) com.google.android.material.R.attr.colorPrimaryContainer
                        else com.google.android.material.R.attr.colorSecondaryContainer
                    )
                )
                addView(ImageView(ctx).apply {
                    val isz = (20 * d).toInt()
                    layoutParams = FrameLayout.LayoutParams(isz, isz, Gravity.CENTER)
                    setImageResource(cat.iconRes)
                    imageTintList = ColorStateList.valueOf(
                        resolveColor(
                            if (isCustomized) com.google.android.material.R.attr.colorOnPrimaryContainer
                            else com.google.android.material.R.attr.colorOnSecondaryContainer
                        )
                    )
                })
            }
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (12 * d).toInt()
                }
                addView(TextView(ctx).apply {
                    text = getString(cat.labelRes)
                    textSize = 14.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(resolveColor(android.R.attr.textColorPrimary))
                })
                addView(TextView(ctx).apply {
                    text = DefaultAppsStore.formatRuleLabel(ctx, rule, isExtension = false)
                    textSize = 12.5f
                    setTextColor(
                        resolveColor(
                            if (isCustomized) androidx.appcompat.R.attr.colorPrimary
                            else com.google.android.material.R.attr.colorOnSurfaceVariant
                        )
                    )
                    setPadding(0, (2 * d).toInt(), 0, 0)
                })
            }
            row.addView(badge)
            row.addView(col)
            card.addView(row)
            container.addView(card)
        }
    }

    private fun renderExtensions() {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val container = binding.extensionsContainer
        container.removeAllViews()

        val all = DefaultAppsStore.allDisplayedExtensions(ctx)
        for (ext in all) {
            val rule = DefaultAppsStore.getExtensionRule(ctx, ext)
            val isCustomized = rule != DefaultAppRule.Default
            val card = MaterialCardView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (6 * d).toInt() }
                radius = 15f * d
                cardElevation = 0f
                strokeWidth = 0
                isClickable = true
                isFocusable = true
                setCardBackgroundColor(
                    resolveColor(com.google.android.material.R.attr.colorSurfaceContainerLow)
                )
                setOnClickListener { showExtensionPicker(ext) }
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (50 * d).toInt()
                setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
            }
            val extPill = MaterialCardView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (28 * d).toInt()
                )
                radius = 9f * d
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(
                    resolveColor(
                        if (isCustomized) com.google.android.material.R.attr.colorPrimaryContainer
                        else com.google.android.material.R.attr.colorSurfaceContainerHighest
                    )
                )
                addView(TextView(ctx).apply {
                    text = ".${ext.uppercase(Locale.ROOT)}"
                    textSize = 11.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    gravity = Gravity.CENTER
                    setPadding((9 * d).toInt(), 0, (9 * d).toInt(), 0)
                    setTextColor(
                        resolveColor(
                            if (isCustomized) com.google.android.material.R.attr.colorOnPrimaryContainer
                            else com.google.android.material.R.attr.colorOnSurfaceVariant
                        )
                    )
                })
            }
            val ruleText = TextView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (12 * d).toInt()
                }
                text = DefaultAppsStore.formatRuleLabel(ctx, rule, isExtension = true)
                textSize = 13f
                setTextColor(
                    resolveColor(
                        if (isCustomized) androidx.appcompat.R.attr.colorPrimary
                        else com.google.android.material.R.attr.colorOnSurfaceVariant
                    )
                )
                maxLines = 1
            }
            row.addView(extPill)
            row.addView(ruleText)
            if (ext !in DefaultAppsStore.PRESET_EXTENSIONS) {
                val deleteBtn = ImageButton(ctx).apply {
                    val sz = (36 * d).toInt()
                    layoutParams = LinearLayout.LayoutParams(sz, sz)
                    val out = TypedValue()
                    ctx.theme.resolveAttribute(
                        android.R.attr.selectableItemBackgroundBorderless, out, true
                    )
                    setBackgroundResource(out.resourceId)
                    setPadding((7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt())
                    setImageResource(R.drawable.ic_trash_white_24dp)
                    imageTintList = ColorStateList.valueOf(
                        resolveColor(androidx.appcompat.R.attr.colorError)
                    )
                    contentDescription = getString(R.string.default_apps_remove_extension)
                    setOnClickListener {
                        DefaultAppsStore.removeCustomExtension(ctx, ext)
                        renderExtensions()
                    }
                }
                row.addView(deleteBtn)
            }
            card.addView(row)
            container.addView(card)
        }
    }

    private fun showCategoryPicker(cat: DefaultAppCategory) {
        val ctx = requireContext()
        val current = DefaultAppsStore.getCategoryRule(ctx, cat)
        val apps = DefaultAppsStore.queryExternalApps(ctx, cat.sampleMime)
        Md3ActionSheetDialog.builder(ctx)
            .title(cat.labelRes)
            .group {
                radio(
                    titleRes = R.string.default_apps_mode_default,
                    checked = current == DefaultAppRule.Default,
                    onSelect = {
                        DefaultAppsStore.setCategoryRule(ctx, cat, DefaultAppRule.Default)
                        renderCategories()
                    }
                )
                if (cat.supportsBuiltInViewer) {
                    radio(
                        titleRes = R.string.default_apps_mode_builtin,
                        checked = current == DefaultAppRule.BuiltIn,
                        onSelect = {
                            DefaultAppsStore.setCategoryRule(ctx, cat, DefaultAppRule.BuiltIn)
                            renderCategories()
                        }
                    )
                }
                radio(
                    titleRes = R.string.default_apps_mode_ask,
                    checked = current == DefaultAppRule.AlwaysAsk,
                    onSelect = {
                        DefaultAppsStore.setCategoryRule(ctx, cat, DefaultAppRule.AlwaysAsk)
                        renderCategories()
                    }
                )
                for (app in apps) {
                    val isSelected = current is DefaultAppRule.ExternalApp &&
                        current.packageName == app.packageName &&
                        current.activityName == app.activityName
                    radio(
                        title = app.label,
                        subtitle = app.packageName,
                        checked = isSelected,
                        onSelect = {
                            DefaultAppsStore.setCategoryRule(
                                ctx,
                                cat,
                                DefaultAppRule.ExternalApp(app.packageName, app.activityName, app.label)
                            )
                            renderCategories()
                        }
                    )
                }
            }
            .show()
    }

    private fun showExtensionPicker(ext: String) {
        val ctx = requireContext()
        val current = DefaultAppsStore.getExtensionRule(ctx, ext)
        val mime = DefaultAppsStore.mimeForExtension(ext)
        val supportsBuiltIn = DefaultAppsStore.supportsBuiltInForExtension(ext)
        val isCustom = ext !in DefaultAppsStore.PRESET_EXTENSIONS
        val apps = DefaultAppsStore.queryExternalApps(ctx, mime)

        Md3ActionSheetDialog.builder(ctx)
            .title(".${ext.uppercase(Locale.ROOT)}")
            .subtitle(mime)
            .group {
                radio(
                    titleRes = R.string.default_apps_mode_inherit_category,
                    checked = current == DefaultAppRule.Default,
                    onSelect = {
                        DefaultAppsStore.setExtensionRule(ctx, ext, DefaultAppRule.Default)
                        renderExtensions()
                    }
                )
                if (supportsBuiltIn) {
                    radio(
                        titleRes = R.string.default_apps_mode_builtin,
                        checked = current == DefaultAppRule.BuiltIn,
                        onSelect = {
                            DefaultAppsStore.setExtensionRule(ctx, ext, DefaultAppRule.BuiltIn)
                            renderExtensions()
                        }
                    )
                }
                radio(
                    titleRes = R.string.default_apps_mode_ask,
                    checked = current == DefaultAppRule.AlwaysAsk,
                    onSelect = {
                        DefaultAppsStore.setExtensionRule(ctx, ext, DefaultAppRule.AlwaysAsk)
                        renderExtensions()
                    }
                )
                for (app in apps) {
                    val isSelected = current is DefaultAppRule.ExternalApp &&
                        current.packageName == app.packageName &&
                        current.activityName == app.activityName
                    radio(
                        title = app.label,
                        subtitle = app.packageName,
                        checked = isSelected,
                        onSelect = {
                            DefaultAppsStore.setExtensionRule(
                                ctx,
                                ext,
                                DefaultAppRule.ExternalApp(app.packageName, app.activityName, app.label)
                            )
                            renderExtensions()
                        }
                    )
                }
                if (isCustom) {
                    action(
                        titleRes = R.string.default_apps_remove_extension,
                        iconRes = R.drawable.ic_trash_white_24dp,
                        onClick = {
                            DefaultAppsStore.removeCustomExtension(ctx, ext)
                            renderExtensions()
                        }
                    )
                }
            }
            .show()
    }

    private fun showAddExtensionDialog() {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val input = EditText(ctx).apply {
            hint = getString(R.string.default_apps_add_extension_hint)
            isSingleLine = true
        }
        val box = FrameLayout(ctx).apply {
            setPadding((22 * d).toInt(), (10 * d).toInt(), (22 * d).toInt(), 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.default_apps_add_extension)
            .setView(box)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val added = DefaultAppsStore.addCustomExtension(ctx, input.text?.toString().orEmpty())
                if (added == null) {
                    showToast(R.string.default_apps_add_extension_invalid)
                } else {
                    renderExtensions()
                    showExtensionPicker(added)
                }
            }
            .show()
    }

    private fun resolveColor(@AttrRes attr: Int): Int =
        requireContext().getColorByAttr(attr)

    companion object {
        private const val MENU_RESET = 201
    }
}
