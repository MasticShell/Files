/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.storage

import android.content.Context
import android.content.Intent
import android.os.storage.StorageVolume
import android.provider.Settings as AndroidSettings
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.masticshell.android.files.R
import com.masticshell.android.files.compat.getDescriptionCompat
import com.masticshell.android.files.compat.pathCompat
import com.masticshell.android.files.compat.uuidCompat
import com.masticshell.android.files.ui.Md3ActionSheetDialog
import org.json.JSONObject
import java.io.File
import java.util.Locale

enum class VolumeIconType(val id: String) {
    AUTO("auto"),
    USB("usb"),
    SD("sd"),
    HDD("hdd");

    companion object {
        fun fromId(id: String?): VolumeIconType =
            entries.find { it.id == id } ?: AUTO
    }
}

data class RemovableVolumePref(
    val customName: String? = null,
    val iconType: VolumeIconType = VolumeIconType.AUTO
)

/**
 * Local JSON store for removable USB drive / SD card custom names & icon overrides,
 * plus automatic USB vs SD detection and safe-eject system settings shortcut.
 */
object RemovableVolumePrefsStore {
    const val FILE_NAME = "removable_volumes.json"
    private val lock = Any()

    @Volatile
    private var initialized = false
    private val prefs = LinkedHashMap<String, RemovableVolumePref>()

    private val _prefsLiveData = MutableLiveData<Map<String, RemovableVolumePref>>(emptyMap())
    val prefsLiveData: LiveData<Map<String, RemovableVolumePref>> = _prefsLiveData

    fun storeFile(context: Context): File = File(context.noBackupFilesDir, FILE_NAME)

    fun reloadFromDisk(context: Context) {
        synchronized(lock) { initialized = false }
        ensureLoaded(context)
    }

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            prefs.clear()
            val file = storeFile(context)
            if (file.exists()) {
                try {
                    val root = JSONObject(file.readText(Charsets.UTF_8))
                    val keys = root.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val o = root.optJSONObject(k) ?: continue
                        prefs[k] = RemovableVolumePref(
                            customName = o.optString("name", "").takeIf { it.isNotBlank() },
                            iconType = VolumeIconType.fromId(o.optString("icon", "auto"))
                        )
                    }
                } catch (_: Exception) {
                    prefs.clear()
                }
            }
            initialized = true
            _prefsLiveData.postValue(prefs.toMap())
        }
    }

    fun volumeKey(volume: StorageVolume): String =
        volume.uuidCompat?.takeIf { it.isNotBlank() } ?: volume.pathCompat

    fun get(context: Context, volume: StorageVolume): RemovableVolumePref {
        ensureLoaded(context)
        val key = volumeKey(volume)
        return synchronized(lock) { prefs[key] ?: RemovableVolumePref() }
    }

    fun setCustomName(context: Context, volume: StorageVolume, name: String?) {
        ensureLoaded(context)
        val key = volumeKey(volume)
        val clean = name?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            val prev = prefs[key] ?: RemovableVolumePref()
            val next = prev.copy(customName = clean)
            if (next.customName == null && next.iconType == VolumeIconType.AUTO) {
                prefs.remove(key)
            } else {
                prefs[key] = next
            }
            persistLocked(context)
            _prefsLiveData.postValue(prefs.toMap())
        }
    }

    fun setIconType(context: Context, volume: StorageVolume, iconType: VolumeIconType) {
        ensureLoaded(context)
        val key = volumeKey(volume)
        synchronized(lock) {
            val prev = prefs[key] ?: RemovableVolumePref()
            val next = prev.copy(iconType = iconType)
            if (next.customName == null && next.iconType == VolumeIconType.AUTO) {
                prefs.remove(key)
            } else {
                prefs[key] = next
            }
            persistLocked(context)
            _prefsLiveData.postValue(prefs.toMap())
        }
    }

    fun isLikelyUsb(context: Context, volume: StorageVolume): Boolean {
        val desc = volume.getDescriptionCompat(context).lowercase(Locale.ROOT)
        val path = volume.pathCompat.lowercase(Locale.ROOT)
        return desc.contains("usb") || desc.contains("otg") || desc.contains("flash") ||
            desc.contains("pendrive") || desc.contains("mass storage") ||
            desc.contains("ssd") || desc.contains("hdd") || desc.contains("clé") ||
            path.contains("usb") || path.contains("otg")
    }

    fun resolveDisplayName(context: Context, volume: StorageVolume): String =
        get(context, volume).customName ?: volume.getDescriptionCompat(context)

    @DrawableRes
    fun resolveIconRes(context: Context, volume: StorageVolume): Int =
        when (get(context, volume).iconType) {
            VolumeIconType.USB -> R.drawable.ic_usb_white_24dp
            VolumeIconType.SD -> R.drawable.sd_card_icon_white_24dp
            VolumeIconType.HDD -> R.drawable.ic_hard_drive_white_24dp
            VolumeIconType.AUTO -> if (isLikelyUsb(context, volume)) {
                R.drawable.ic_usb_white_24dp
            } else {
                R.drawable.sd_card_icon_white_24dp
            }
        }

    fun showOptionsSheet(context: Context, volume: StorageVolume) {
        val title = resolveDisplayName(context, volume)
        Md3ActionSheetDialog.builder(context)
            .title(title)
            .subtitle(volume.pathCompat)
            .group {
                action(
                    titleRes = R.string.volume_rename,
                    iconRes = R.drawable.document_icon_white_24dp,
                    onClick = { showRenameDialog(context, volume) }
                )
                action(
                    titleRes = R.string.volume_change_icon,
                    iconRes = resolveIconRes(context, volume),
                    onClick = { showIconPickerDialog(context, volume) }
                )
                action(
                    titleRes = R.string.volume_eject,
                    iconRes = R.drawable.ic_eject_white_24dp,
                    onClick = { ejectVolume(context) }
                )
            }
            .show()
    }

    private fun showRenameDialog(context: Context, volume: StorageVolume) {
        val d = context.resources.displayMetrics.density
        val current = get(context, volume).customName.orEmpty()
        val input = EditText(context).apply {
            hint = context.getString(R.string.volume_rename_hint)
            setText(current)
            setSelection(current.length)
            isSingleLine = true
        }
        val box = FrameLayout(context).apply {
            setPadding((22 * d).toInt(), (10 * d).toInt(), (22 * d).toInt(), 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.volume_rename)
            .setView(box)
            .setNeutralButton(R.string.volume_default_reset) { _, _ ->
                setCustomName(context, volume, null)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                setCustomName(context, volume, input.text?.toString())
            }
            .show()
    }

    private fun showIconPickerDialog(context: Context, volume: StorageVolume) {
        val current = get(context, volume).iconType
        Md3ActionSheetDialog.builder(context)
            .title(R.string.volume_change_icon)
            .group {
                radio(
                    titleRes = R.string.volume_icon_auto,
                    iconRes = if (isLikelyUsb(context, volume)) R.drawable.ic_usb_white_24dp
                    else R.drawable.sd_card_icon_white_24dp,
                    checked = current == VolumeIconType.AUTO,
                    onSelect = { setIconType(context, volume, VolumeIconType.AUTO) }
                )
                radio(
                    titleRes = R.string.volume_icon_usb,
                    iconRes = R.drawable.ic_usb_white_24dp,
                    checked = current == VolumeIconType.USB,
                    onSelect = { setIconType(context, volume, VolumeIconType.USB) }
                )
                radio(
                    titleRes = R.string.volume_icon_sd,
                    iconRes = R.drawable.sd_card_icon_white_24dp,
                    checked = current == VolumeIconType.SD,
                    onSelect = { setIconType(context, volume, VolumeIconType.SD) }
                )
                radio(
                    titleRes = R.string.volume_icon_hdd,
                    iconRes = R.drawable.ic_hard_drive_white_24dp,
                    checked = current == VolumeIconType.HDD,
                    onSelect = { setIconType(context, volume, VolumeIconType.HDD) }
                )
            }
            .show()
    }

    fun ejectVolume(context: Context) {
        Toast.makeText(context, R.string.volume_eject_opening_settings, Toast.LENGTH_SHORT).show()
        val intents = listOf(
            Intent(AndroidSettings.ACTION_INTERNAL_STORAGE_SETTINGS),
            Intent(AndroidSettings.ACTION_MEMORY_CARD_SETTINGS),
            Intent(AndroidSettings.ACTION_SETTINGS)
        )
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
    }

    private fun persistLocked(context: Context) {
        try {
            val root = JSONObject()
            for ((k, v) in prefs) {
                root.put(k, JSONObject().apply {
                    if (!v.customName.isNullOrBlank()) put("name", v.customName)
                    put("icon", v.iconType.id)
                })
            }
            val file = storeFile(context)
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }
}
