/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.settings

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.preference.PreferenceManager
import com.masticshell.android.files.favorites.FavoritesStore
import com.masticshell.android.files.logging.AppLogStore
import com.masticshell.android.files.storage.FileSystemRoot
import com.masticshell.android.files.storage.PrimaryStorageVolume
import com.masticshell.android.files.storage.RemovableVolumePrefsStore
import com.masticshell.android.files.util.valueCompat
import com.masticshell.android.files.viewer.pdf.PdfViewerContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Local backup & restore for settings, favorites, bookmarks, standard folder order,
 * default apps, removable volume names/icons, and configured network servers.
 * Optional strong local encryption: PBKDF2WithHmacSHA256 (120k iter) + AES-256-GCM.
 */
object SettingsBackupManager {
    private const val FORMAT_ID = "masticshell-files-backup"
    private const val FORMAT_VERSION = 1
    private const val PBKDF2_ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    sealed class ImportOutcome {
        data object Success : ImportOutcome()
        data object PasswordRequired : ImportOutcome()
        data object WrongPassword : ImportOutcome()
        data object InvalidFile : ImportOutcome()
    }

    fun suggestedFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        return "masticshell-files-backup-$stamp.json"
    }

    fun hasNetworkServers(context: Context): Boolean {
        val storages = Settings.STORAGES.valueCompat
        val hasRemote = storages.any {
            it !is FileSystemRoot && it !is PrimaryStorageVolume
        }
        val ftpPwd = Settings.FTP_SERVER_PASSWORD.value.orEmpty()
        val ftpAnon = Settings.FTP_SERVER_ANONYMOUS_LOGIN.value ?: true
        return hasRemote || (!ftpAnon && ftpPwd.isNotEmpty())
    }

    fun exportToFile(context: Context, file: File, password: String?): Boolean {
        return try {
            val payload = buildPlainPayload(context)
            val encrypted = !password.isNullOrEmpty()
            val outputJson = if (encrypted) {
                encryptPayload(payload.toString(), password.toCharArray())
            } else {
                payload
            }
            writeAtomic(file, outputJson.toString(2))
            AppLogStore.logActivity(
                context,
                "BACKUP",
                "Exported backup (encrypted=$encrypted): ${file.absolutePath}"
            )
            true
        } catch (e: Exception) {
            AppLogStore.logError(context, "BACKUP", "Export to file failed: ${file.absolutePath}", e)
            false
        }
    }

    fun exportToUri(context: Context, uri: Uri, password: String?): Boolean {
        return try {
            val payload = buildPlainPayload(context)
            val encrypted = !password.isNullOrEmpty()
            val outputJson = if (encrypted) {
                encryptPayload(payload.toString(), password.toCharArray())
            } else {
                payload
            }
            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(outputJson.toString(2).toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: return false
            AppLogStore.logActivity(
                context,
                "BACKUP",
                "Exported backup (encrypted=$encrypted): $uri"
            )
            true
        } catch (e: Exception) {
            AppLogStore.logError(context, "BACKUP", "Export to URI failed: $uri", e)
            false
        }
    }

    fun readRawTextFromFile(context: Context, file: File): String? = try {
        file.readText(Charsets.UTF_8)
    } catch (e: Exception) {
        AppLogStore.logError(context, "BACKUP", "Read backup file failed: ${file.absolutePath}", e)
        null
    }

    fun readRawText(context: Context, uri: Uri): String? = try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            input.bufferedReader(Charsets.UTF_8).readText()
        }
    } catch (e: Exception) {
        AppLogStore.logError(context, "BACKUP", "Read backup URI failed: $uri", e)
        null
    }

    fun importFromText(context: Context, rawText: String, password: String?): ImportOutcome {
        val root = try {
            JSONObject(rawText)
        } catch (_: Exception) {
            return ImportOutcome.InvalidFile
        }
        if (root.optString("format") != FORMAT_ID) {
            return ImportOutcome.InvalidFile
        }
        val payload = if (root.optBoolean("encrypted", false)) {
            if (password.isNullOrEmpty()) {
                return ImportOutcome.PasswordRequired
            }
            val decrypted = decryptPayload(root, password.toCharArray())
                ?: return ImportOutcome.WrongPassword
            try {
                JSONObject(decrypted)
            } catch (_: Exception) {
                return ImportOutcome.WrongPassword
            }
        } else {
            root
        }
        return if (applyPlainPayload(context, payload)) {
            AppLogStore.logActivity(
                context,
                "BACKUP",
                "Imported backup successfully (encrypted=${root.optBoolean("encrypted", false)})"
            )
            ImportOutcome.Success
        } else {
            AppLogStore.logError(context, "BACKUP", "Failed to apply imported backup payload")
            ImportOutcome.InvalidFile
        }
    }

    private fun buildPlainPayload(context: Context): JSONObject {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val prefsArray = JSONArray()
        for ((k, v) in prefs.all) {
            val item = JSONObject().put("k", k)
            when (v) {
                is Boolean -> item.put("t", "bool").put("v", v)
                is Int -> item.put("t", "int").put("v", v)
                is Long -> item.put("t", "long").put("v", v)
                is Float -> item.put("t", "float").put("v", v.toDouble())
                is String -> item.put("t", "str").put("v", v)
                is Set<*> -> {
                    val arr = JSONArray()
                    v.filterIsInstance<String>().forEach { arr.put(it) }
                    item.put("t", "set").put("v", arr)
                }
                else -> continue
            }
            prefsArray.put(item)
        }

        val favFile = File(context.noBackupFilesDir, "favorites.json")
        val favoritesJson = if (favFile.exists()) {
            runCatching { JSONArray(favFile.readText(Charsets.UTF_8)) }.getOrNull()
        } else null

        val defFile = DefaultAppsStore.storeFile(context)
        val defaultAppsJson = if (defFile.exists()) {
            runCatching { JSONObject(defFile.readText(Charsets.UTF_8)) }.getOrNull()
        } else null

        val volFile = RemovableVolumePrefsStore.storeFile(context)
        val volumesJson = if (volFile.exists()) {
            runCatching { JSONObject(volFile.readText(Charsets.UTF_8)) }.getOrNull()
        } else null

        return JSONObject().apply {
            put("format", FORMAT_ID)
            put("version", FORMAT_VERSION)
            put("encrypted", false)
            put("exportedAt", System.currentTimeMillis())
            put("prefs", prefsArray)
            if (favoritesJson != null) put("favorites", favoritesJson)
            if (defaultAppsJson != null) put("defaultApps", defaultAppsJson)
            if (volumesJson != null) put("removableVolumes", volumesJson)
        }
    }

    private fun applyPlainPayload(context: Context, payload: JSONObject): Boolean {
        return try {
            val prefsArray = payload.optJSONArray("prefs") ?: return false
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            val editor = prefs.edit()
            for (i in 0..<prefsArray.length()) {
                val item = prefsArray.optJSONObject(i) ?: continue
                val key = item.optString("k", "")
                if (key.isEmpty()) continue
                when (item.optString("t")) {
                    "bool" -> editor.putBoolean(key, item.getBoolean("v"))
                    "int" -> editor.putInt(key, item.getInt("v"))
                    "long" -> editor.putLong(key, item.getLong("v"))
                    "float" -> editor.putFloat(key, item.getDouble("v").toFloat())
                    "str" -> editor.putString(key, item.getString("v"))
                    "set" -> {
                        val arr = item.getJSONArray("v")
                        val set = LinkedHashSet<String>(arr.length())
                        for (j in 0..<arr.length()) set += arr.getString(j)
                        editor.putStringSet(key, set)
                    }
                }
            }
            editor.commit()

            payload.optJSONArray("favorites")?.let { fav ->
                writeAtomic(File(context.noBackupFilesDir, "favorites.json"), fav.toString())
                FavoritesStore.reloadFromDisk(context)
            }
            payload.optJSONObject("defaultApps")?.let { da ->
                writeAtomic(DefaultAppsStore.storeFile(context), da.toString())
                DefaultAppsStore.reloadFromDisk(context)
            }
            payload.optJSONObject("removableVolumes")?.let { rv ->
                writeAtomic(RemovableVolumePrefsStore.storeFile(context), rv.toString())
                RemovableVolumePrefsStore.reloadFromDisk(context)
            }

            PdfViewerContract.syncConfigSnapshot(context)
            val pdfIconEnabled = prefs.getBoolean("key_pdf_launcher_icon", false)
            PdfViewerContract.setLauncherIconEnabled(context, pdfIconEnabled)
            val editorIconEnabled = prefs.getBoolean("key_text_editor_launcher_icon", false)
            com.masticshell.android.files.viewer.text.TextEditorContract
                .setLauncherIconEnabled(context, editorIconEnabled)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun encryptPayload(plaintext: String, password: CharArray): JSONObject {
        val rng = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
        val (key, kdfName) = deriveKey(password, salt, PBKDF2_ITERATIONS, null)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return JSONObject().apply {
            put("format", FORMAT_ID)
            put("version", FORMAT_VERSION)
            put("encrypted", true)
            put("kdf", kdfName)
            put("iter", PBKDF2_ITERATIONS)
            put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            put("data", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
        }
    }

    private fun decryptPayload(envelope: JSONObject, password: CharArray): String? {
        return try {
            val iter = envelope.optInt("iter", PBKDF2_ITERATIONS).coerceIn(10_000, 1_000_000)
            val kdf = envelope.optString("kdf", "pbkdf2-sha256")
            val salt = Base64.decode(envelope.getString("salt"), Base64.NO_WRAP)
            val iv = Base64.decode(envelope.getString("iv"), Base64.NO_WRAP)
            val data = Base64.decode(envelope.getString("data"), Base64.NO_WRAP)
            val (key, _) = deriveKey(password, salt, iter, kdf)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(data), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun deriveKey(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        requestedKdf: String?
    ): Pair<SecretKeySpec, String> {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        if (requestedKdf == "pbkdf2-sha1") {
            val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            return SecretKeySpec(skf.generateSecret(spec).encoded, "AES") to "pbkdf2-sha1"
        }
        return try {
            val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            SecretKeySpec(skf.generateSecret(spec).encoded, "AES") to "pbkdf2-sha256"
        } catch (_: Exception) {
            val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            SecretKeySpec(skf.generateSecret(spec).encoded, "AES") to "pbkdf2-sha1"
        }
    }

    private fun writeAtomic(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }
}
