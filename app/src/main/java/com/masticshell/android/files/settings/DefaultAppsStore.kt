/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.settings

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.webkit.MimeTypeMap
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.masticshell.android.files.R
import com.masticshell.android.files.file.MimeType
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

enum class DefaultAppCategory(
    val id: String,
    @StringRes val labelRes: Int,
    @DrawableRes val iconRes: Int,
    val sampleMime: String,
    val supportsBuiltInViewer: Boolean
) {
    IMAGES("images", R.string.default_apps_cat_images, R.drawable.image_icon_white_24dp, "image/*", true),
    AUDIO("audio", R.string.default_apps_cat_audio, R.drawable.audio_icon_white_24dp, "audio/*", false),
    VIDEO("video", R.string.default_apps_cat_video, R.drawable.video_icon_white_24dp, "video/*", false),
    PDF("pdf", R.string.default_apps_cat_pdf, R.drawable.document_icon_white_24dp, "application/pdf", true),
    TEXT("text", R.string.default_apps_cat_text, R.drawable.text_file_icon_white_24dp, "text/plain", true);

    companion object {
        fun fromId(id: String): DefaultAppCategory? = entries.find { it.id == id }

        fun fromMimeAndExt(mime: MimeType, extension: String): DefaultAppCategory? {
            val ext = extension.lowercase(Locale.ROOT)
            if (mime == MimeType.PDF || ext == "pdf") return PDF
            return when (mime.type) {
                "image" -> IMAGES
                "audio" -> AUDIO
                "video" -> VIDEO
                "text" -> TEXT
                else -> when (ext) {
                    "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "svg", "avif" -> IMAGES
                    "mp3", "flac", "ogg", "opus", "m4a", "wav", "aac" -> AUDIO
                    "mp4", "mkv", "webm", "avi", "mov", "m4v", "3gp" -> VIDEO
                    "txt", "md", "json", "xml", "yaml", "yml", "csv", "html", "htm", "js", "ts", "sh", "log" -> TEXT
                    else -> null
                }
            }
        }
    }
}

sealed class DefaultAppRule {
    data object Default : DefaultAppRule()
    data object AlwaysAsk : DefaultAppRule()
    data object BuiltIn : DefaultAppRule()
    data class ExternalApp(
        val packageName: String,
        val activityName: String,
        val label: String
    ) : DefaultAppRule()

    fun toJson(): JSONObject = JSONObject().apply {
        when (this@DefaultAppRule) {
            Default -> put("mode", "default")
            AlwaysAsk -> put("mode", "ask")
            BuiltIn -> put("mode", "builtin")
            is ExternalApp -> {
                put("mode", "app")
                put("pkg", packageName)
                put("cls", activityName)
                put("label", label)
            }
        }
    }

    companion object {
        fun fromJson(obj: JSONObject?): DefaultAppRule {
            obj ?: return Default
            return when (obj.optString("mode", "default")) {
                "ask" -> AlwaysAsk
                "builtin" -> BuiltIn
                "app" -> {
                    val pkg = obj.optString("pkg", "")
                    val cls = obj.optString("cls", "")
                    val label = obj.optString("label", pkg)
                    if (pkg.isNotEmpty() && cls.isNotEmpty()) {
                        ExternalApp(pkg, cls, label)
                    } else Default
                }
                else -> Default
            }
        }
    }
}

data class InstalledViewerApp(
    val packageName: String,
    val activityName: String,
    val label: String
)

/**
 * Local zero-maintenance store for default apps per file category AND per exact extension.
 * Priority when opening a file: exact extension override -> category override -> Default.
 */
object DefaultAppsStore {
    const val FILE_NAME = "default_apps.json"
    private val lock = Any()

    val PRESET_EXTENSIONS: List<String> = listOf(
        "jpg", "jpeg", "png", "webp", "gif", "svg",
        "mp3", "flac", "ogg", "opus", "m4a", "wav",
        "mp4", "mkv", "webm", "avi", "mov",
        "pdf",
        "txt", "md", "json", "xml", "csv", "html",
        "zip", "7z", "rar"
    )

    @Volatile
    private var initialized = false
    private val categoryRules = LinkedHashMap<DefaultAppCategory, DefaultAppRule>()
    private val extensionRules = LinkedHashMap<String, DefaultAppRule>()
    private val customExtensions = LinkedHashSet<String>()

    fun storeFile(context: Context): File = File(context.noBackupFilesDir, FILE_NAME)

    fun reloadFromDisk(context: Context) {
        synchronized(lock) { initialized = false }
        ensureLoaded(context)
    }

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            categoryRules.clear()
            extensionRules.clear()
            customExtensions.clear()
            val file = storeFile(context)
            if (file.exists()) {
                try {
                    val root = JSONObject(file.readText(Charsets.UTF_8))
                    root.optJSONObject("categories")?.let { cats ->
                        val it = cats.keys()
                        while (it.hasNext()) {
                            val k = it.next()
                            val cat = DefaultAppCategory.fromId(k) ?: continue
                            val rule = DefaultAppRule.fromJson(cats.optJSONObject(k))
                            if (rule != DefaultAppRule.Default) {
                                categoryRules[cat] = rule
                            }
                        }
                    }
                    root.optJSONArray("customExtensions")?.let { arr ->
                        for (i in 0..<arr.length()) {
                            val ext = normalizeExtension(arr.optString(i, ""))
                            if (ext.isNotEmpty() && ext !in PRESET_EXTENSIONS) {
                                customExtensions += ext
                            }
                        }
                    }
                    root.optJSONObject("extensions")?.let { exts ->
                        val it = exts.keys()
                        while (it.hasNext()) {
                            val k = normalizeExtension(it.next())
                            if (k.isEmpty()) continue
                            val rule = DefaultAppRule.fromJson(exts.optJSONObject(k))
                            if (rule != DefaultAppRule.Default) {
                                extensionRules[k] = rule
                                if (k !in PRESET_EXTENSIONS) customExtensions += k
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
            initialized = true
        }
    }

    fun getCategoryRule(context: Context, category: DefaultAppCategory): DefaultAppRule {
        ensureLoaded(context)
        return synchronized(lock) { categoryRules[category] ?: DefaultAppRule.Default }
    }

    fun setCategoryRule(context: Context, category: DefaultAppCategory, rule: DefaultAppRule) {
        ensureLoaded(context)
        synchronized(lock) {
            if (rule == DefaultAppRule.Default) {
                categoryRules.remove(category)
            } else {
                categoryRules[category] = rule
            }
            persistLocked(context)
        }
    }

    fun getExtensionRule(context: Context, extension: String): DefaultAppRule {
        ensureLoaded(context)
        val ext = normalizeExtension(extension)
        return synchronized(lock) { extensionRules[ext] ?: DefaultAppRule.Default }
    }

    fun setExtensionRule(context: Context, extension: String, rule: DefaultAppRule) {
        ensureLoaded(context)
        val ext = normalizeExtension(extension)
        if (ext.isEmpty()) return
        synchronized(lock) {
            if (rule == DefaultAppRule.Default) {
                extensionRules.remove(ext)
            } else {
                extensionRules[ext] = rule
                if (ext !in PRESET_EXTENSIONS) customExtensions += ext
            }
            persistLocked(context)
        }
    }

    fun addCustomExtension(context: Context, raw: String): String? {
        val ext = normalizeExtension(raw)
        if (ext.isEmpty() || ext.length > 16 || !ext.all { it.isLetterOrDigit() || it == '_' || it == '-' }) {
            return null
        }
        ensureLoaded(context)
        synchronized(lock) {
            if (ext !in PRESET_EXTENSIONS && customExtensions.add(ext)) {
                persistLocked(context)
            }
        }
        return ext
    }

    fun removeCustomExtension(context: Context, extension: String) {
        val ext = normalizeExtension(extension)
        ensureLoaded(context)
        synchronized(lock) {
            extensionRules.remove(ext)
            customExtensions.remove(ext)
            persistLocked(context)
        }
    }

    fun allDisplayedExtensions(context: Context): List<String> {
        ensureLoaded(context)
        return synchronized(lock) {
            customExtensions.toList() + PRESET_EXTENSIONS
        }
    }

    fun clearAll(context: Context) {
        ensureLoaded(context)
        synchronized(lock) {
            categoryRules.clear()
            extensionRules.clear()
            customExtensions.clear()
            persistLocked(context)
        }
    }

    /**
     * Effective rule for opening a file: exact extension override first, then category rule.
     */
    fun resolveRule(context: Context, mimeType: MimeType, extension: String): DefaultAppRule {
        ensureLoaded(context)
        val ext = normalizeExtension(extension)
        return synchronized(lock) {
            if (ext.isNotEmpty()) {
                extensionRules[ext]?.let { return@synchronized it }
            }
            val cat = DefaultAppCategory.fromMimeAndExt(mimeType, ext)
            if (cat != null) {
                categoryRules[cat]?.let { return@synchronized it }
            }
            DefaultAppRule.Default
        }
    }

    fun supportsBuiltInForExtension(extension: String): Boolean {
        val ext = normalizeExtension(extension)
        val mimeStr = mimeForExtension(ext)
        val mime = MimeType(if (mimeStr.contains('/')) mimeStr else "application/octet-stream")
        return DefaultAppCategory.fromMimeAndExt(mime, ext)?.supportsBuiltInViewer == true
    }

    fun mimeForExtension(extension: String): String {
        val ext = normalizeExtension(extension)
        return when (ext) {
            "pdf" -> "application/pdf"
            "md" -> "text/markdown"
            "json" -> "application/json"
            "xml" -> "application/xml"
            "csv" -> "text/csv"
            "mkv" -> "video/x-matroska"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            "7z" -> "application/x-7z-compressed"
            "rar" -> "application/vnd.rar"
            "zip" -> "application/zip"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        }
    }

    fun queryExternalApps(context: Context, mimeType: String): List<InstalledViewerApp> {
        val pm = context.packageManager
        val probe = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse("content://${context.packageName}.file_provider/probe"), mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val flags = PackageManager.MATCH_DEFAULT_ONLY or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PackageManager.MATCH_ALL else 0
        val resolved = try {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(probe, flags)
        } catch (_: Exception) {
            emptyList()
        }
        val ownPkg = context.packageName
        val seen = HashSet<String>()
        val result = mutableListOf<InstalledViewerApp>()
        for (ri in resolved) {
            val ai = ri.activityInfo ?: continue
            if (!ai.exported || ai.packageName == ownPkg) continue
            val key = "${ai.packageName}/${ai.name}"
            if (!seen.add(key)) continue
            val label = try {
                ri.loadLabel(pm).toString().takeIf { it.isNotBlank() } ?: ai.packageName
            } catch (_: Exception) {
                ai.packageName
            }
            result += InstalledViewerApp(ai.packageName, ai.name, label)
        }
        return result.sortedBy { it.label.lowercase(Locale.getDefault()) }
    }

    fun isComponentInstalled(context: Context, rule: DefaultAppRule.ExternalApp): Boolean = try {
        @Suppress("DEPRECATION")
        context.packageManager.getActivityInfo(ComponentName(rule.packageName, rule.activityName), 0)
        true
    } catch (_: Exception) {
        false
    }

    fun normalizeExtension(raw: String): String =
        raw.trim().trimStart('.').lowercase(Locale.ROOT)

    fun formatRuleLabel(context: Context, rule: DefaultAppRule, isExtension: Boolean): String =
        when (rule) {
            DefaultAppRule.Default -> context.getString(
                if (isExtension) R.string.default_apps_mode_inherit_category
                else R.string.default_apps_mode_default
            )
            DefaultAppRule.AlwaysAsk -> context.getString(R.string.default_apps_mode_ask)
            DefaultAppRule.BuiltIn -> context.getString(R.string.default_apps_mode_builtin)
            is DefaultAppRule.ExternalApp -> rule.label
        }

    private fun persistLocked(context: Context) {
        try {
            val cats = JSONObject()
            for ((k, v) in categoryRules) cats.put(k.id, v.toJson())
            val exts = JSONObject()
            for ((k, v) in extensionRules) exts.put(k, v.toJson())
            val customArr = JSONArray()
            for (c in customExtensions) customArr.put(c)
            val root = JSONObject().apply {
                put("categories", cats)
                put("extensions", exts)
                put("customExtensions", customArr)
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
