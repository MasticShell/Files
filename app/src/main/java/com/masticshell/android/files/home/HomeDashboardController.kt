/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.home

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Environment
import android.os.storage.StorageVolume
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.AttrRes
import androidx.annotation.DrawableRes
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.masticshell.android.files.R
import com.masticshell.android.files.compat.getDescriptionCompat
import com.masticshell.android.files.compat.isPrimaryCompat
import com.masticshell.android.files.compat.pathCompat
import com.masticshell.android.files.databinding.HomeDashboardIncludeBinding
import com.masticshell.android.files.databinding.HomeRecentItemBinding
import com.masticshell.android.files.databinding.HomeStorageItemBinding
import com.masticshell.android.files.databinding.HomeTileItemBinding
import com.masticshell.android.files.file.FileItem
import com.masticshell.android.files.file.JavaFile
import com.masticshell.android.files.file.asFileSize
import com.masticshell.android.files.file.fileSize
import com.masticshell.android.files.file.iconRes
import com.masticshell.android.files.filelist.DesktopInteractionLogic
import com.masticshell.android.files.filelist.extension
import com.masticshell.android.files.filelist.name
import com.masticshell.android.files.filelist.supportsThumbnail
import com.masticshell.android.files.navigation.BookmarkDirectory
import com.masticshell.android.files.navigation.StandardDirectoriesLiveData
import com.masticshell.android.files.navigation.getExternalStorageDirectory
import com.masticshell.android.files.settings.Settings
import com.masticshell.android.files.storage.FileSystemRoot
import com.masticshell.android.files.storage.RemovableVolumePrefsStore
import com.masticshell.android.files.storage.Storage
import com.masticshell.android.files.storage.StorageVolumeListLiveData
import com.masticshell.android.files.util.getColorByAttr
import com.masticshell.android.files.util.isMounted
import com.masticshell.android.files.util.supportsExternalStorageManager
import com.masticshell.android.files.util.valueCompat
import java8.nio.file.Path
import java8.nio.file.Paths
import java.util.Locale

class HomeDashboardController(
    private val binding: HomeDashboardIncludeBinding,
    private val listener: Listener
) {
    private val recentsAdapter = RecentsCarouselAdapter(
        onClick = { listener.onOpenRecentFile(it) }
    )
    private val foldersAdapter = FolderTilesAdapter(
        onClick = { tile ->
            when (tile) {
                is FolderTile.Standard -> listener.onOpenDirectory(tile.path, false)
                is FolderTile.Bookmark -> listener.onOpenDirectory(tile.bookmark.path, false)
            }
        },
        onLongClick = { tile ->
            when (tile) {
                is FolderTile.Standard -> {
                    listener.onEditStandardDirectories()
                    true
                }
                is FolderTile.Bookmark -> {
                    listener.onEditBookmark(tile.bookmark)
                    true
                }
            }
        }
    )

    private val foldersLayoutManager = GridLayoutManager(binding.root.context, 2)
    private var useTwoColumnStorages: Boolean = false

    init {
        val context = binding.root.context
        binding.homeSwipeRefreshLayout.setOnRefreshListener { listener.onRefreshHome() }
        binding.homeSeeAllRecentsButton.setOnClickListener { listener.onSeeAllRecents() }
        binding.homeFavoritesTile.setOnClickListener { listener.onOpenFavorites() }
        binding.homeTrashTile.setOnClickListener { listener.onOpenTrash() }

        binding.homeRecentsRecyclerView.layoutManager =
            LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        binding.homeRecentsRecyclerView.adapter = recentsAdapter

        binding.homeFoldersRecyclerView.layoutManager = foldersLayoutManager
        binding.homeFoldersRecyclerView.adapter = foldersAdapter

        updateDesktopMetrics(context.resources.configuration.screenWidthDp)
    }

    fun setCollectionsVisible(visible: Boolean) {
        binding.homeCollectionsSection.isVisible = visible
    }

    fun updateFolderSpanCount(widthDp: Int) {
        val spans = DesktopInteractionLogic.computeHomeFolderSpanCount(widthDp)
        if (foldersLayoutManager.spanCount != spans) {
            foldersLayoutManager.spanCount = spans
        }
    }

    fun updateDesktopMetrics(paneWidthDp: Int) {
        updateFolderSpanCount(paneWidthDp)
        val wantTwoCols = DesktopInteractionLogic.shouldUseTwoColumnHomeStorages(paneWidthDp)
        if (wantTwoCols != useTwoColumnStorages) {
            useTwoColumnStorages = wantTwoCols
            if (binding.homeStoragesContainer.childCount > 0) {
                refreshStorages()
            }
        }
    }

    fun setBottomPadding(paddingBottomPx: Int) {
        val sv = binding.homeScrollView
        sv.setPadding(sv.paddingLeft, sv.paddingTop, sv.paddingRight, paddingBottomPx)
    }

    fun setRefreshing(refreshing: Boolean) {
        binding.homeSwipeRefreshLayout.isRefreshing = refreshing
    }

    fun setRecents(items: List<FileItem>) {
        val carousel = items.take(RecentFilesLoader.CAROUSEL_LIMIT)
        recentsAdapter.submitList(carousel)
        val hasItems = carousel.isNotEmpty()
        binding.homeRecentsRecyclerView.isVisible = hasItems
        binding.homeRecentsEmptyText.isVisible = !hasItems
        binding.homeSeeAllRecentsButton.isVisible = hasItems
    }

    fun setFavoriteUris(uris: Set<String>) {
        recentsAdapter.favoriteUris = uris
        val context = binding.root.context
        val count = uris.size
        binding.homeFavoritesSubtitle.text = if (count == 0) {
            context.getString(R.string.home_favorites_empty_subtitle)
        } else {
            context.resources.getQuantityString(R.plurals.home_favorites_count_format, count, count)
        }
    }

    fun setTrashSummary(count: Int, totalSizeBytes: Long) {
        val context = binding.root.context
        binding.homeTrashSubtitle.text = if (count == 0) {
            context.getString(R.string.home_trash_empty_subtitle)
        } else {
            val sizeStr = totalSizeBytes.asFileSize().formatHumanReadable(context)
            context.resources.getQuantityString(
                R.plurals.home_trash_subtitle_format, count, count, sizeStr
            )
        }
    }

    fun refreshFolders() {
        val context = binding.root.context
        val tiles = mutableListOf<FolderTile>()
        val enabledStandard = StandardDirectoriesLiveData.valueCompat.filter { it.isEnabled }
        for (dir in enabledStandard) {
            tiles += FolderTile.Standard(
                id = "std_${dir.id}",
                title = dir.getTitle(context),
                iconRes = dir.iconRes,
                path = Paths.get(getExternalStorageDirectory(dir.relativePath))
            )
        }
        val bookmarks = Settings.BOOKMARK_DIRECTORIES.valueCompat
        for (bm in bookmarks) {
            tiles += FolderTile.Bookmark(
                id = "bm_${bm.id}",
                bookmark = bm
            )
        }
        foldersAdapter.submitList(tiles)
        val visible = tiles.isNotEmpty()
        binding.homeFoldersHeader.isVisible = visible
        binding.homeFoldersRecyclerView.isVisible = visible
    }

    fun refreshStorages() {
        val context = binding.root.context
        val inflater = LayoutInflater.from(context)
        val container = binding.homeStoragesContainer
        container.removeAllViews()

        val cardViews = mutableListOf<View>()
        val storages = Settings.STORAGES.valueCompat.filter { it.isVisible }
        for (storage in storages) {
            val itemBinding = HomeStorageItemBinding.inflate(inflater, container, false)
            val title = storage.getName(context)
            itemBinding.iconImage.setImageResource(storage.iconRes)
            itemBinding.titleText.text = title

            val linuxPath = storage.linuxPath
            val isAnalyzable = linuxPath != null && linuxPath != FileSystemRoot.LINUX_PATH
            bindStorageSpace(context, itemBinding, linuxPath, isAnalyzable)

            if (linuxPath != null && linuxPath != FileSystemRoot.LINUX_PATH) {
                itemBinding.analyzeButton.isVisible = true
                itemBinding.analyzeButton.setOnClickListener {
                    listener.onAnalyzeStorage(linuxPath, title)
                }
            }
            itemBinding.card.setOnClickListener {
                val path = storage.path
                if (path != null) {
                    listener.onOpenDirectory(path, true)
                } else {
                    storage.createIntent()?.let { listener.onLaunchIntent(it) }
                }
            }
            itemBinding.card.setOnLongClickListener {
                listener.onEditStorage(storage)
                true
            }
            cardViews += itemBinding.root
        }

        if (Environment::class.supportsExternalStorageManager()) {
            val volumes = StorageVolumeListLiveData.valueCompat
                .filter { !it.isPrimaryCompat && it.isMounted }
            for (vol in volumes) {
                val itemBinding = HomeStorageItemBinding.inflate(inflater, container, false)
                val volPath = vol.pathCompat
                val title = RemovableVolumePrefsStore.resolveDisplayName(context, vol)
                itemBinding.iconImage.setImageResource(
                    RemovableVolumePrefsStore.resolveIconRes(context, vol)
                )
                itemBinding.titleText.text = title
                bindStorageSpace(context, itemBinding, volPath, showBar = true)
                itemBinding.ejectButton.isVisible = true
                itemBinding.ejectButton.setOnClickListener {
                    listener.onEjectRemovableVolume(vol)
                }
                itemBinding.analyzeButton.isVisible = true
                itemBinding.analyzeButton.setOnClickListener {
                    listener.onAnalyzeStorage(volPath, title)
                }
                itemBinding.card.setOnClickListener {
                    listener.onOpenDirectory(Paths.get(volPath), true)
                }
                itemBinding.card.setOnLongClickListener {
                    listener.onEditRemovableVolume(vol)
                    true
                }
                cardViews += itemBinding.root
            }
        }

        if (useTwoColumnStorages && cardViews.size > 1) {
            val gapPx = (8f * context.resources.displayMetrics.density).toInt()
            var i = 0
            while (i < cardViews.size) {
                val row = android.widget.LinearLayout(context).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = gapPx
                    }
                }
                val first = cardViews[i]
                val lp1 = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginEnd = gapPx / 2
                }
                first.layoutParams = lp1
                row.addView(first)
                if (i + 1 < cardViews.size) {
                    val second = cardViews[i + 1]
                    val lp2 = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        marginStart = gapPx / 2
                    }
                    second.layoutParams = lp2
                    row.addView(second)
                } else {
                    val spacer = View(context).apply {
                        layoutParams = android.widget.LinearLayout.LayoutParams(0, 0, 1f).apply {
                            marginStart = gapPx / 2
                        }
                    }
                    row.addView(spacer)
                }
                container.addView(row)
                i += 2
            }
        } else {
            for (card in cardViews) {
                container.addView(card)
            }
        }

        val hasAny = cardViews.isNotEmpty()
        binding.homeStoragesHeader.isVisible = hasAny
        container.isVisible = hasAny
    }

    private fun bindStorageSpace(
        context: Context,
        itemBinding: HomeStorageItemBinding,
        linuxPath: String?,
        showBar: Boolean
    ) {
        if (linuxPath == null) {
            itemBinding.subtitleText.isVisible = false
            itemBinding.progressTrack.isVisible = false
            return
        }
        var totalSpace = JavaFile.getTotalSpace(linuxPath)
        val freeSpace: Long = when {
            totalSpace != 0L -> JavaFile.getFreeSpace(linuxPath)
            linuxPath == FileSystemRoot.LINUX_PATH -> {
                val sysPath = Environment.getRootDirectory().path
                totalSpace = JavaFile.getTotalSpace(sysPath)
                JavaFile.getFreeSpace(sysPath)
            }
            else -> 0L
        }
        if (totalSpace <= 0L) {
            itemBinding.subtitleText.isVisible = false
            itemBinding.progressTrack.isVisible = false
            return
        }
        val freeStr = freeSpace.asFileSize().formatHumanReadable(context)
        val totalStr = totalSpace.asFileSize().formatHumanReadable(context)
        itemBinding.subtitleText.text =
            context.getString(R.string.home_storage_subtitle_format, freeStr, totalStr)
        itemBinding.subtitleText.isVisible = true

        if (showBar) {
            val usedRatio = ((totalSpace - freeSpace).toFloat() / totalSpace.toFloat())
                .coerceIn(0.02f, 1f)
            itemBinding.progressTrack.isVisible = true
            itemBinding.progressFill.pivotX = 0f
            itemBinding.progressFill.scaleX = usedRatio
        } else {
            itemBinding.progressTrack.isVisible = false
        }
    }

    sealed class FolderTile {
        abstract val id: String

        data class Standard(
            override val id: String,
            val title: String,
            @DrawableRes val iconRes: Int,
            val path: Path
        ) : FolderTile()

        data class Bookmark(
            override val id: String,
            val bookmark: BookmarkDirectory
        ) : FolderTile()
    }

    private class RecentsCarouselAdapter(
        private val onClick: (FileItem) -> Unit
    ) : ListAdapter<FileItem, RecentsCarouselAdapter.ViewHolder>(FILE_DIFF) {

        var favoriteUris: Set<String> = emptySet()
            set(value) {
                if (field != value) {
                    field = value
                    notifyDataSetChanged()
                }
            }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = HomeRecentItemBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val file = getItem(position)
            val b = holder.binding
            val context = b.root.context

            b.nameText.text = file.name
            val sizeStr = file.attributes.fileSize.formatHumanReadable(context)
            val parentName = file.path.parent?.fileName?.toString()
            b.subtitleText.text = if (!parentName.isNullOrBlank()) "$sizeStr • $parentName" else sizeStr

            val ext = file.extension.uppercase(Locale.ROOT)
            if (ext.isNotEmpty() && ext.length <= 5) {
                b.typeBadge.text = ext
                b.typeBadge.isVisible = true
            } else {
                b.typeBadge.isVisible = false
            }

            b.favoriteBadge.isVisible = file.path.toUri().toString() in favoriteUris

            b.iconImage.setImageResource(file.mimeType.iconRes)
            b.iconPill.isVisible = true
            b.thumbnailImage.dispose()
            b.thumbnailImage.setImageDrawable(null)
            if (file.supportsThumbnail) {
                b.thumbnailImage.isVisible = true
                b.thumbnailImage.load(file.path to file.attributes) {
                    crossfade(false)
                    listener(
                        onSuccess = { _, _ -> b.iconPill.isVisible = false },
                        onError = { _, _ -> b.thumbnailImage.isVisible = false }
                    )
                }
            } else {
                b.thumbnailImage.isVisible = false
            }

            b.card.setOnClickListener { onClick(file) }
        }

        class ViewHolder(val binding: HomeRecentItemBinding) : RecyclerView.ViewHolder(binding.root)

        companion object {
            private val FILE_DIFF = object : DiffUtil.ItemCallback<FileItem>() {
                override fun areItemsTheSame(oldItem: FileItem, newItem: FileItem): Boolean =
                    oldItem.path == newItem.path

                override fun areContentsTheSame(oldItem: FileItem, newItem: FileItem): Boolean =
                    oldItem == newItem
            }
        }
    }

    private class FolderTilesAdapter(
        private val onClick: (FolderTile) -> Unit,
        private val onLongClick: (FolderTile) -> Boolean
    ) : ListAdapter<FolderTile, FolderTilesAdapter.ViewHolder>(TILE_DIFF) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = HomeTileItemBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val tile = getItem(position)
            val b = holder.binding
            val context = b.root.context
            when (tile) {
                is FolderTile.Standard -> {
                    b.titleText.text = tile.title
                    b.subtitleText.isVisible = false
                    b.iconImage.setImageResource(tile.iconRes)
                    b.iconBadge.setCardBackgroundColor(
                        resolveAttrColor(context, com.google.android.material.R.attr.colorSecondaryContainer)
                    )
                    b.iconImage.imageTintList = ColorStateList.valueOf(
                        resolveAttrColor(context, com.google.android.material.R.attr.colorOnSecondaryContainer)
                    )
                }
                is FolderTile.Bookmark -> {
                    b.titleText.text = tile.bookmark.name
                    b.subtitleText.setText(R.string.home_bookmark_subtitle)
                    b.subtitleText.isVisible = true
                    b.iconImage.setImageResource(R.drawable.ic_menu_bookmark_24dp)
                    b.iconBadge.setCardBackgroundColor(
                        resolveAttrColor(context, com.google.android.material.R.attr.colorPrimaryContainer)
                    )
                    b.iconImage.imageTintList = ColorStateList.valueOf(
                        resolveAttrColor(context, com.google.android.material.R.attr.colorOnPrimaryContainer)
                    )
                }
            }
            b.card.setOnClickListener { onClick(tile) }
            b.card.setOnLongClickListener { onLongClick(tile) }
        }

        class ViewHolder(val binding: HomeTileItemBinding) : RecyclerView.ViewHolder(binding.root)

        companion object {
            private val TILE_DIFF = object : DiffUtil.ItemCallback<FolderTile>() {
                override fun areItemsTheSame(oldItem: FolderTile, newItem: FolderTile): Boolean =
                    oldItem.id == newItem.id

                override fun areContentsTheSame(oldItem: FolderTile, newItem: FolderTile): Boolean =
                    oldItem == newItem
            }

            private fun resolveAttrColor(context: Context, @AttrRes attr: Int): Int =
                context.getColorByAttr(attr)
        }
    }

    interface Listener {
        fun onOpenRecentFile(file: FileItem)
        fun onSeeAllRecents()
        fun onOpenFavorites()
        fun onOpenTrash()
        fun onOpenDirectory(path: Path, asRoot: Boolean)
        fun onEditStandardDirectories()
        fun onEditBookmark(bookmark: BookmarkDirectory)
        fun onEditStorage(storage: Storage)
        fun onEditRemovableVolume(volume: StorageVolume)
        fun onEjectRemovableVolume(volume: StorageVolume)
        fun onAnalyzeStorage(volumePath: String, title: String)
        fun onLaunchIntent(intent: Intent)
        fun onRefreshHome()
    }
}
