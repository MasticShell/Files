/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer

import com.masticshell.android.files.viewer.pdf.PdfLauncherLogic
import java.io.ByteArrayOutputStream
import java.net.URI

data class DocumentInode(
    val dev: Long,
    val ino: Long
)

data class DocumentIdentity(
    val canonicalKey: String,
    val localPosixPath: String?,
    val inode: DocumentInode? = null
)

data class LiveDocumentRecord(
    val taskId: Int,
    val viewerClassName: String,
    val canonicalKey: String,
    val inode: DocumentInode? = null,
    val fallbackStateKey: String? = null,
    val healthy: Boolean = true,
    val updatedAtMs: Long = 0L
)

data class AppTaskCandidate(
    val taskId: Int,
    val componentClassName: String?,
    val intentIdentifier: String?,
    val dataUriString: String?,
    val extraCanonicalKey: String?,
    val extraDisplayPath: String?,
    val extraPathUri: String?,
    val isAlive: Boolean
)

enum class DedupAction {
    NONE,
    BRING_EXISTING_TO_FRONT,
    REMOVE_DEAD_AND_LAUNCH
}

data class DedupDecision(
    val action: DedupAction,
    val taskId: Int = -1
)

/**
 * Pure-Kotlin canonical document identity and multi-window task deduplication logic.
 * Zero android.* imports so every edge case is verified deterministically on JVM.
 */
object DocumentTaskKeyLogic {

    private const val EXTERNAL_STORAGE_DOCS_PREFIX =
        "content://com.android.externalstorage.documents/"
    private const val DRAFT_URI_PREFIX = "masticshell-draft://"
    private val MULTI_SLASH_REGEX = Regex("/+")
    private val SCHEME_PREFIX_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:.*")

    fun normalizeLocalPosixPath(rawPath: String, primaryRoot: String): String {
        val cleanRoot = primaryRoot.replace(MULTI_SLASH_REGEX, "/").trimEnd('/').ifEmpty { "/" }
        var p = rawPath.trim().replace(MULTI_SLASH_REGEX, "/")
        if (p.length > 1 && p.endsWith("/")) {
            p = p.trimEnd('/')
        }
        val aliases = arrayOf("/storage/self/primary", "/mnt/sdcard", "/sdcard")
        for (alias in aliases) {
            if (p == alias) return cleanRoot
            if (p.startsWith("$alias/")) {
                return cleanRoot + p.substring(alias.length)
            }
        }
        return p
    }

    fun extractLocalPathFromExternalStorageSafUri(uriString: String, primaryRoot: String): String? {
        if (!uriString.startsWith(EXTERNAL_STORAGE_DOCS_PREFIX, ignoreCase = true)) return null
        val docMarker = "/document/"
        val idx = uriString.lastIndexOf(docMarker)
        if (idx < 0) return null
        var rawDocId = uriString.substring(idx + docMarker.length)
        val qIdx = rawDocId.indexOf('?')
        if (qIdx >= 0) rawDocId = rawDocId.substring(0, qIdx)
        val hashIdx = rawDocId.indexOf('#')
        if (hashIdx >= 0) rawDocId = rawDocId.substring(0, hashIdx)
        if (rawDocId.isBlank()) return null

        val decoded = percentDecodeUtf8(rawDocId)
        val colonIdx = decoded.indexOf(':')
        if (colonIdx <= 0) return null
        val volume = decoded.substring(0, colonIdx)
        val relPath = decoded.substring(colonIdx + 1).trimStart('/')
        return when {
            volume.equals("primary", ignoreCase = true) -> {
                val joined = if (relPath.isEmpty()) primaryRoot else "$primaryRoot/$relPath"
                normalizeLocalPosixPath(joined, primaryRoot)
            }
            '/' !in volume && volume.isNotBlank() -> {
                val joined = if (relPath.isEmpty()) "/storage/$volume" else "/storage/$volume/$relPath"
                normalizeLocalPosixPath(joined, primaryRoot)
            }
            else -> null
        }
    }

    fun unwrapOwnFileProviderInnerUri(uriString: String, ownAuthority: String): String? {
        if (!uriString.startsWith("content://", ignoreCase = true)) return null
        val withoutScheme = uriString.substring("content://".length)
        val slashIdx = withoutScheme.indexOf('/')
        if (slashIdx <= 0) return null
        val authority = withoutScheme.substring(0, slashIdx)
        if (authority != ownAuthority) return null
        var encodedPath = withoutScheme.substring(slashIdx)
        val qIdx = encodedPath.indexOf('?')
        if (qIdx >= 0) encodedPath = encodedPath.substring(0, qIdx)
        val hashIdx = encodedPath.indexOf('#')
        if (hashIdx >= 0) encodedPath = encodedPath.substring(0, hashIdx)

        val rawPath = percentDecodeUtf8(encodedPath)
        val d0 = rawPath.trimStart('/')
        if (SCHEME_PREFIX_REGEX.matches(d0)) return d0
        val d1 = percentDecodeUtf8(rawPath).trimStart('/')
        if (SCHEME_PREFIX_REGEX.matches(d1)) return d1
        return null
    }

    fun computeCanonicalKey(
        uriString: String?,
        displayPath: String?,
        extraPathUri: String?,
        ownAuthority: String,
        primaryRoot: String,
        draftId: String? = null
    ): DocumentIdentity {
        if (!draftId.isNullOrBlank()) {
            return DocumentIdentity("draft:${draftId.trim()}", null, null)
        }
        if (!uriString.isNullOrBlank() && uriString.startsWith(DRAFT_URI_PREFIX, ignoreCase = true)) {
            val id = uriString.substring(DRAFT_URI_PREFIX.length).trim()
            if (id.isNotEmpty()) {
                return DocumentIdentity("draft:$id", null, null)
            }
        }

        // 1. Resolve local POSIX file path from any representation (displayPath, uriString,
        //    unwrapped own-FileProvider inner URI, or extraPathUri).
        val unwrappedUri = uriString?.takeIf { it.isNotBlank() }?.let {
            unwrapOwnFileProviderInnerUri(it, ownAuthority)
        }
        val localRaw =
            displayPath?.takeIf { PdfLauncherLogic.isLocalPosixPath(it) }
                ?: extraPathUri?.takeIf { it.startsWith("file:", ignoreCase = true) }?.let {
                    runCatching { URI.create(it).path?.takeIf { p -> p.startsWith("/") } }.getOrNull()
                }
                ?: uriString?.takeIf { it.isNotBlank() }?.let {
                    PdfLauncherLogic.extractLocalFilePath(it, ownAuthority)
                        ?: extractLocalPathFromExternalStorageSafUri(it, primaryRoot)
                }
                ?: unwrappedUri?.let {
                    extractLocalPathFromExternalStorageSafUri(it, primaryRoot)
                }
                ?: extraPathUri?.takeIf { it.isNotBlank() }?.let {
                    PdfLauncherLogic.extractLocalFilePath(it, ownAuthority)
                        ?: extractLocalPathFromExternalStorageSafUri(it, primaryRoot)
                }
        if (localRaw != null) {
            val normalized = normalizeLocalPosixPath(localRaw, primaryRoot)
            return DocumentIdentity(
                canonicalKey = "local:$normalized",
                localPosixPath = normalized,
                inode = null
            )
        }

        // 2. Remote path from displayPath (smb://, sftp://, ftp://, dav://, document://, etc.)
        if (!displayPath.isNullOrBlank()) {
            return DocumentIdentity("remote:${displayPath.trim()}", null, null)
        }

        // 3. Inner URI wrapped inside own FileProvider
        if (unwrappedUri != null) {
            val prefix = if (unwrappedUri.startsWith("content://", ignoreCase = true)) "uri:" else "remote:"
            return DocumentIdentity("$prefix$unwrappedUri", null, null)
        }

        // 4. Extra path URI (non-file scheme, e.g. smb://, sftp://, content://)
        if (!extraPathUri.isNullOrBlank()) {
            val trimmed = extraPathUri.trim()
            val prefix = if (trimmed.startsWith("content://", ignoreCase = true)) "uri:" else "remote:"
            return DocumentIdentity("$prefix$trimmed", null, null)
        }

        // 5. Fallback opaque content:// or external URI
        if (!uriString.isNullOrBlank()) {
            return DocumentIdentity("uri:${uriString.trim()}", null, null)
        }

        return DocumentIdentity("", null, null)
    }

    fun matchesIdentity(
        targetKey: String,
        targetInode: DocumentInode?,
        targetFallbackStateKey: String?,
        existingKey: String,
        existingInode: DocumentInode?,
        existingFallbackStateKey: String?
    ): Boolean {
        if (targetKey.isBlank() || existingKey.isBlank()) return false
        if (targetKey.startsWith("draft:") || existingKey.startsWith("draft:")) {
            return targetKey == existingKey
        }
        if (targetKey == existingKey) {
            if (targetInode != null && existingInode != null && targetInode != existingInode) {
                return false
            }
            return true
        }
        if (!targetFallbackStateKey.isNullOrBlank() &&
            !existingFallbackStateKey.isNullOrBlank() &&
            targetFallbackStateKey == existingFallbackStateKey
        ) {
            return true
        }
        return false
    }

    fun decideTaskAction(
        viewerClassName: String,
        target: DocumentIdentity,
        targetFallbackStateKey: String?,
        appTasks: List<AppTaskCandidate>,
        liveRecordsByTaskId: Map<Int, LiveDocumentRecord>,
        ownAuthority: String,
        primaryRoot: String,
        excludeTaskId: Int = -1
    ): DedupDecision {
        if (target.canonicalKey.isBlank()) return DedupDecision(DedupAction.NONE)
        var firstDeadTaskId = -1

        for (task in appTasks) {
            if (task.taskId == excludeTaskId) continue
            if (task.componentClassName != viewerClassName) continue

            val live = liveRecordsByTaskId[task.taskId]
            if (live != null) {
                // Trust live record exclusively over immutable baseIntent (handles Save of draft & Save-As).
                if (live.viewerClassName == viewerClassName &&
                    matchesIdentity(
                        targetKey = target.canonicalKey,
                        targetInode = target.inode,
                        targetFallbackStateKey = targetFallbackStateKey,
                        existingKey = live.canonicalKey,
                        existingInode = live.inode,
                        existingFallbackStateKey = live.fallbackStateKey
                    )
                ) {
                    if (task.isAlive && live.healthy) {
                        return DedupDecision(DedupAction.BRING_EXISTING_TO_FRONT, task.taskId)
                    } else if (firstDeadTaskId < 0) {
                        firstDeadTaskId = task.taskId
                    }
                }
                continue
            }

            val existingKey = resolveCandidateKey(task, ownAuthority, primaryRoot)
            if (matchesIdentity(
                    targetKey = target.canonicalKey,
                    targetInode = target.inode,
                    targetFallbackStateKey = targetFallbackStateKey,
                    existingKey = existingKey,
                    existingInode = null,
                    existingFallbackStateKey = null
                )
            ) {
                if (task.isAlive) {
                    return DedupDecision(DedupAction.BRING_EXISTING_TO_FRONT, task.taskId)
                } else if (firstDeadTaskId < 0) {
                    firstDeadTaskId = task.taskId
                }
            }
        }

        return if (firstDeadTaskId >= 0) {
            DedupDecision(DedupAction.REMOVE_DEAD_AND_LAUNCH, firstDeadTaskId)
        } else {
            DedupDecision(DedupAction.NONE)
        }
    }

    fun formatRecentsLabel(fileName: String, isModified: Boolean): String {
        val clean = fileName.trim().ifEmpty { "Document" }
        return if (isModified) "*$clean" else clean
    }

    private fun resolveCandidateKey(
        task: AppTaskCandidate,
        ownAuthority: String,
        primaryRoot: String
    ): String {
        val id = task.intentIdentifier?.trim()
        if (!id.isNullOrEmpty() && hasKnownKeyPrefix(id)) return id
        val extraKey = task.extraCanonicalKey?.trim()
        if (!extraKey.isNullOrEmpty() && hasKnownKeyPrefix(extraKey)) return extraKey
        return computeCanonicalKey(
            uriString = task.dataUriString,
            displayPath = task.extraDisplayPath,
            extraPathUri = task.extraPathUri,
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        ).canonicalKey
    }

    private fun hasKnownKeyPrefix(key: String): Boolean =
        key.startsWith("local:") ||
            key.startsWith("remote:") ||
            key.startsWith("uri:") ||
            key.startsWith("draft:")

    private fun percentDecodeUtf8(input: String): String {
        if (input.indexOf('%') < 0) return input
        val bytes = ByteArrayOutputStream(input.length)
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (c == '%' && i + 2 < input.length) {
                val hi = Character.digit(input[i + 1], 16)
                val lo = Character.digit(input[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    bytes.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val cp = input.codePointAt(i)
            val charCount = Character.charCount(cp)
            val utf8 = input.substring(i, i + charCount).toByteArray(Charsets.UTF_8)
            bytes.write(utf8)
            i += charCount
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }
}
