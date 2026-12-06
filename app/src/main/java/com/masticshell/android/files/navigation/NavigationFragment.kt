/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.navigation

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.storage.StorageVolume
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.LifecycleOwner
import androidx.recyclerview.widget.LinearLayoutManager
import java8.nio.file.Path
import com.masticshell.android.files.about.AboutActivity
import com.masticshell.android.files.databinding.NavigationFragmentBinding
import com.masticshell.android.files.extras.ExtraFeaturesActivity
import com.masticshell.android.files.filelist.ExplorerDestination
import com.masticshell.android.files.settings.SettingsActivity
import com.masticshell.android.files.storage.RemovableVolumePrefsStore
import com.masticshell.android.files.util.createIntent
import com.masticshell.android.files.util.dpToDimensionPixelSize
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.startActivitySafe

class NavigationFragment : Fragment(), NavigationItem.Listener {
    private lateinit var binding: NavigationFragmentBinding

    private lateinit var adapter: NavigationListAdapter

    lateinit var listener: Listener

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        NavigationFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        val context = requireContext()
        val baseHeaderTop = context.dpToDimensionPixelSize(10)
        val baseFooterBottom = context.dpToDimensionPixelSize(12)
        ViewCompat.setOnApplyWindowInsetsListener(binding.drawerRoot) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.brandHeader.updatePadding(top = baseHeaderTop + sysBars.top)
            binding.footerLayout.updatePadding(bottom = baseFooterBottom + sysBars.bottom)
            insets
        }

        binding.homeHeaderButton.setOnClickListener {
            navigateToHome()
            closeNavigationDrawer()
        }
        binding.extraFeaturesButton.setOnClickListener {
            launchIntent(ExtraFeaturesActivity::class.createIntent())
            closeNavigationDrawer()
        }
        binding.settingsButton.setOnClickListener {
            launchIntent(SettingsActivity::class.createIntent())
            closeNavigationDrawer()
        }
        binding.aboutButton.setOnClickListener {
            launchIntent(AboutActivity::class.createIntent())
            closeNavigationDrawer()
        }

        binding.recyclerView.setHasFixedSize(true)
        binding.recyclerView.layoutManager = LinearLayoutManager(context)
        adapter = NavigationListAdapter(this, context)
        binding.recyclerView.adapter = adapter

        val viewLifecycleOwner = viewLifecycleOwner
        NavigationItemListLiveData.observe(viewLifecycleOwner) { onNavigationItemsChanged(it) }
        listener.observeCurrentPath(viewLifecycleOwner) { onCurrentPathChanged(it) }
        listener.observeCurrentDestination(viewLifecycleOwner) {
            updateHomeHeaderCheckedState()
            adapter.notifyCheckedChanged()
        }
        updateHomeHeaderCheckedState()
    }

    private fun updateHomeHeaderCheckedState() {
        val isHome = listener.currentDestination == ExplorerDestination.HOME ||
            listener.currentDestination == ExplorerDestination.RECENTS
        val ctx = requireContext()
        val bgColor = if (isHome) {
            ctx.getColorByAttr(com.google.android.material.R.attr.colorSecondaryContainer)
        } else {
            Color.TRANSPARENT
        }
        val textColor = ctx.getColorByAttr(
            if (isHome) {
                com.google.android.material.R.attr.colorOnSecondaryContainer
            } else {
                android.R.attr.textColorPrimary
            }
        )
        binding.homeHeaderButton.setCardBackgroundColor(bgColor)
        binding.homeHeaderTitle.setTextColor(textColor)
    }

    private fun onNavigationItemsChanged(navigationItems: List<NavigationItem?>) {
        adapter.replace(navigationItems)
    }

    private fun onCurrentPathChanged(path: Path) {
        adapter.notifyCheckedChanged()
    }

    override val currentPath: Path
        get() = listener.currentPath

    override val currentDestination: ExplorerDestination
        get() = listener.currentDestination

    override fun navigateTo(path: Path) {
        listener.navigateTo(path)
    }

    override fun navigateToRoot(path: Path) {
        listener.navigateToRoot(path)
    }

    override fun navigateToHome() {
        listener.navigateToHome()
    }

    override fun navigateToFavorites() {
        listener.navigateToFavorites()
    }

    override fun navigateToTrash() {
        listener.navigateToTrash()
    }

    override fun launchIntent(intent: Intent) {
        startActivitySafe(intent)
    }

    override fun onRemovableVolumeLongClick(volume: StorageVolume) {
        RemovableVolumePrefsStore.showOptionsSheet(requireContext(), volume)
    }

    override fun closeNavigationDrawer() {
        listener.closeNavigationDrawer()
    }

    interface Listener {
        val currentPath: Path
        val currentDestination: ExplorerDestination
        fun navigateTo(path: Path)
        fun navigateToRoot(path: Path)
        fun navigateToHome()
        fun navigateToFavorites()
        fun navigateToTrash()
        fun navigateToDefaultRoot()
        fun observeCurrentPath(owner: LifecycleOwner, observer: (Path) -> Unit)
        fun observeCurrentDestination(owner: LifecycleOwner, observer: (ExplorerDestination) -> Unit)
        fun closeNavigationDrawer()
    }
}
