/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import java.io.ByteArrayOutputStream
import java.net.URI
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

enum class PdfContentUriAccess {
    /** Own FileProvider (SMB/SFTP/FTP/WebDAV/archive) or persisted SAF document/tree permission. */
    OWN_OR_PERSISTED,
    /** Temporary grant still currently held by this process (e.g. WhatsApp/Gmail still alive). */
    TRANSIENT_GRANT,
    /** Expired or denied permission. */
    DENIED
}

data class PdfLocalFileSnapshot(
    val absolutePath: String,
    val name: String,
    val parentPath: String?,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

data class PdfResolvedEntry(
    val uriString: String,
    val name: String,
    val displayPath: String?,
    val parentLabel: String?,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val lastPageIndex: Int,
    val lastOpenedAt: Long,
    val fallbackStateKey: String? = null
)

data class PdfSectionsResult(
    val recents: List<PdfResolvedEntry>,
    val deviceOnly: List<PdfResolvedEntry>
)

/**
 * Pure-Kotlin PDF launcher URI, path, permission, and recents resolution logic.
 * Zero android.* imports so every edge case is verified deterministically on JVM.
 */
object PdfLauncherLogic {
    const val DEFAULT_MAX_RECENTS = 20

    private val HEX_DIGITS = "0123456789ABCDEF".toCharArray()

    fun buildCanonicalFileUriString(absolutePath: String): String =
        URI("file", "", absolutePath, null, null).toASCIIString()

    /**
     * Produces a content URI matching FileProvider.kt:
     *   val uriPath = Uri.encode(toUri().toString())
     *   Uri.Builder().scheme("content").authority(authority).path(uriPath).build()
     * so FileProvider's double-decode (Uri.getPath() -> Uri.decode().substring(1) -> URI.create())
     * round-trips spaces, '#', '?', '%', brackets, and Unicode without IllegalArgumentException.
     */
    fun buildFileProviderUriString(absolutePath: String, authority: String): String {
        val fileUri = buildCanonicalFileUriString(absolutePath)
        val onceEncoded = percentEncode(fileUri, allow = "")
        val twiceEncoded = percentEncode(onceEncoded, allow = "/")
        return "content://$authority/$twiceEncoded"
    }

    /**
     * Extracts a local POSIX file path from either a file: URI or an exact own-authority
     * FileProvider content:// URI (handling both current double-encoded file:/// URIs and
     * legacy single-slash file:/ URIs). Returns null for remote (smb/sftp/ftp/dav/archive)
     * URIs and any foreign authority.
     */
    fun extractLocalFilePath(uriString: String, ownAuthority: String): String? {
        if (uriString.startsWith("file:", ignoreCase = true)) {
            return parseFileUriPath(uriString)
        }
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

        // First decode matches Android Uri.getPath().
        val rawPath = percentDecodeUtf8(encodedPath)
        val d0 = rawPath.trimStart('/')
        if (d0.startsWith("file:/", ignoreCase = true)) {
            return parseFileUriPath(d0)
        }
        // Second decode matches FileProvider.kt (Uri.decode(path).substring(1)).
        val d1 = percentDecodeUtf8(rawPath).trimStart('/')
        if (d1.startsWith("file:/", ignoreCase = true)) {
            return parseFileUriPath(d1)
        }
        return null
    }

    fun isLocalPosixPath(displayPath: String?): Boolean =
        displayPath != null && displayPath.startsWith("/")

    fun isExcludedPath(path: String): Boolean =
        path.contains("/.masticshell_trash/", ignoreCase = true) ||
            path.endsWith("/.masticshell_trash", ignoreCase = true) ||
            path.contains("/android/data/", ignoreCase = true) ||
            path.endsWith("/android/data", ignoreCase = true) ||
            path.contains("/android/obb/", ignoreCase = true) ||
            path.endsWith("/android/obb", ignoreCase = true)

    fun isExcludedDir(path: String): Boolean =
        path.endsWith("/.masticshell_trash", ignoreCase = true) ||
            path.endsWith("/android/data", ignoreCase = true) ||
            path.endsWith("/android/obb", ignoreCase = true)

    fun normalizeNameForMatch(name: String): String =
        Normalizer.normalize(name.trim(), Normalizer.Form.NFC).lowercase(Locale.ROOT)

    fun isPersistedReadUri(
        uriString: String,
        persistedReadUris: Set<String>,
        treeUriString: String?
    ): Boolean {
        if (uriString in persistedReadUris) return true
        if (treeUriString != null && treeUriString in persistedReadUris) return true
        return false
    }

    fun pickBestSavedState(
        primary: PdfReadingState,
        fallback: PdfReadingState?
    ): PdfReadingState {
        if (fallback != null && fallback.lastOpenedAt > primary.lastOpenedAt) {
            return fallback
        }
        return primary
    }

    fun resolveSections(
        stateByKey: Map<String, PdfReadingState>,
        deviceByPath: Map<String, PdfResolvedEntry>,
        ownAuthority: String,
        maxRecents: Int = DEFAULT_MAX_RECENTS,
        probeLocalFile: (path: String) -> PdfLocalFileSnapshot?,
        classifyContentUri: (uriString: String) -> PdfContentUriAccess,
        formatParent: (parent: String?) -> String?
    ): PdfSectionsResult {
        val recentList = mutableListOf<PdfResolvedEntry>()
        val recentPaths = HashSet<String>()
        val recentUris = HashSet<String>()

        // Pre-index discovered local PDFs by (normalizedName, sizeBytes) for O(1) exact rematching.
        val localCandidatesByNameSize = HashMap<Pair<String, Long>, MutableList<PdfResolvedEntry>>()
        for (entry in deviceByPath.values) {
            if (entry.sizeBytes > 0L && entry.displayPath != null) {
                val key = normalizeNameForMatch(entry.name) to entry.sizeBytes
                localCandidatesByNameSize.getOrPut(key) { mutableListOf() }.add(entry)
            }
        }

        // Pre-index latest local state by path (including unwrapped own-FileProvider states)
        // for O(1) deviceOnly page badge restoration and deterministic rematch tie-breaking.
        val latestLocalStateByPath = HashMap<String, Pair<String, PdfReadingState>>()
        for ((k, st) in stateByKey) {
            if (st.lastOpenedAt <= 0L) continue
            val p = when {
                isLocalPosixPath(st.displayPath) -> st.displayPath
                st.displayPath == null && st.uriString != null ->
                    extractLocalFilePath(st.uriString, ownAuthority)
                else -> null
            } ?: continue
            val prev = latestLocalStateByPath[p]
            if (prev == null || st.lastOpenedAt > prev.second.lastOpenedAt) {
                latestLocalStateByPath[p] = k to st
            }
        }

        val sortedStates = stateByKey.entries
            .asSequence()
            .filter { (_, st) ->
                st.lastOpenedAt > 0L &&
                    (!st.displayPath.isNullOrEmpty() || !st.uriString.isNullOrEmpty())
            }
            .sortedByDescending { it.value.lastOpenedAt }

        for ((stateKey, st) in sortedStates) {
            if (recentList.size >= maxRecents) break

            val localPath = when {
                isLocalPosixPath(st.displayPath) -> st.displayPath
                st.displayPath == null && st.uriString != null ->
                    extractLocalFilePath(st.uriString, ownAuthority)
                else -> null
            }

            if (localPath != null) {
                if (isExcludedPath(localPath)) continue
                val matched = deviceByPath[localPath]
                val snap = if (matched == null) probeLocalFile(localPath) else null
                if (matched == null && snap == null) continue
                if (!recentPaths.add(localPath)) continue

                val resolvedUri = matched?.uriString
                    ?: buildFileProviderUriString(localPath, ownAuthority)
                recentUris.add(resolvedUri)

                val actualSize = matched?.sizeBytes ?: snap!!.sizeBytes
                val actualMod = matched?.lastModifiedMs ?: snap!!.lastModifiedMs
                val actualName = st.displayName?.takeIf { it.isNotBlank() }
                    ?: matched?.name
                    ?: snap!!.name
                val actualParent = matched?.parentLabel ?: formatParent(snap?.parentPath)
                val pageIdx = if (st.fileSize > 0L && actualSize > 0L && st.fileSize != actualSize) {
                    -1
                } else {
                    st.lastPageIndex
                }
                val fallbackKey = if (st.displayPath == null && pageIdx >= 0) stateKey else null

                recentList += PdfResolvedEntry(
                    uriString = resolvedUri,
                    name = actualName,
                    displayPath = localPath,
                    parentLabel = actualParent,
                    sizeBytes = actualSize,
                    lastModifiedMs = actualMod,
                    lastPageIndex = pageIdx,
                    lastOpenedAt = st.lastOpenedAt,
                    fallbackStateKey = fallbackKey
                )
                continue
            }

            val rawUri = st.uriString ?: continue
            if (!rawUri.startsWith("content://", ignoreCase = true)) continue

            when (classifyContentUri(rawUri)) {
                PdfContentUriAccess.OWN_OR_PERSISTED -> {
                    // Valid remote (SMB/SFTP/WebDAV/archive) or persisted SAF document/tree:
                    // never hijack to a local copy.
                    if (recentUris.add(rawUri)) {
                        val name = st.displayName?.takeIf { it.isNotBlank() }
                            ?: rawUri.substringAfterLast('/').takeIf { it.isNotBlank() }
                            ?: "PDF"
                        recentList += PdfResolvedEntry(
                            uriString = rawUri,
                            name = name,
                            displayPath = st.displayPath,
                            parentLabel = null,
                            sizeBytes = st.fileSize,
                            lastModifiedMs = st.lastOpenedAt,
                            lastPageIndex = st.lastPageIndex,
                            lastOpenedAt = st.lastOpenedAt,
                            fallbackStateKey = null
                        )
                    }
                }

                PdfContentUriAccess.TRANSIENT_GRANT -> {
                    // Temporary external grant (e.g. WhatsApp/Gmail still active in this process):
                    // if an exact local copy exists on disk, prefer it so we avoid duplicate rows
                    // in "On this device" and eliminate TOCTOU crashes once the grant expires.
                    if (st.displayPath == null && st.fileSize > 0L && !st.displayName.isNullOrBlank()) {
                        val rematched = tryRematchLocalEntry(
                            stateKey = stateKey,
                            st = st,
                            rawUri = rawUri,
                            localCandidatesByNameSize = localCandidatesByNameSize,
                            latestLocalStateByPath = latestLocalStateByPath,
                            recentPaths = recentPaths,
                            recentUris = recentUris
                        )
                        if (rematched != null) {
                            recentList += rematched
                            continue
                        }
                        val candidates = localCandidatesByNameSize[
                            normalizeNameForMatch(st.displayName) to st.fileSize
                        ]
                        if (candidates != null && candidates.any { it.displayPath != null && it.displayPath in recentPaths }) {
                            continue
                        }
                    }
                    if (recentUris.add(rawUri)) {
                        val name = st.displayName?.takeIf { it.isNotBlank() }
                            ?: rawUri.substringAfterLast('/').takeIf { it.isNotBlank() }
                            ?: "PDF"
                        recentList += PdfResolvedEntry(
                            uriString = rawUri,
                            name = name,
                            displayPath = st.displayPath,
                            parentLabel = null,
                            sizeBytes = st.fileSize,
                            lastModifiedMs = st.lastOpenedAt,
                            lastPageIndex = st.lastPageIndex,
                            lastOpenedAt = st.lastOpenedAt,
                            fallbackStateKey = null
                        )
                    }
                }

                PdfContentUriAccess.DENIED -> {
                    // Expired/unreadable external content:// URI: only rematch when displayPath == null
                    // and both displayName and positive fileSize match a local file on disk.
                    if (st.displayPath == null && st.fileSize > 0L && !st.displayName.isNullOrBlank()) {
                        val rematched = tryRematchLocalEntry(
                            stateKey = stateKey,
                            st = st,
                            rawUri = rawUri,
                            localCandidatesByNameSize = localCandidatesByNameSize,
                            latestLocalStateByPath = latestLocalStateByPath,
                            recentPaths = recentPaths,
                            recentUris = recentUris
                        )
                        if (rematched != null) {
                            recentList += rematched
                        }
                    }
                }
            }
        }

        // Restore saved page badges on remaining "On this device" entries (items #21..#200 in LRU).
        val deviceOnly = deviceByPath.values
            .asSequence()
            .filter { it.displayPath !in recentPaths }
            .map { entry ->
                val p = entry.displayPath
                val savedPair = if (p != null) latestLocalStateByPath[p] else null
                if (savedPair != null) {
                    val (savedKey, saved) = savedPair
                    val sizeMatches = saved.fileSize <= 0L || entry.sizeBytes <= 0L || saved.fileSize == entry.sizeBytes
                    if (sizeMatches) {
                        entry.copy(
                            lastPageIndex = saved.lastPageIndex,
                            lastOpenedAt = saved.lastOpenedAt,
                            fallbackStateKey = if (saved.displayPath == null && saved.lastPageIndex >= 0) savedKey else null
                        )
                    } else {
                        entry
                    }
                } else {
                    entry
                }
            }
            .sortedByDescending { it.lastModifiedMs }
            .toList()

        return PdfSectionsResult(recents = recentList, deviceOnly = deviceOnly)
    }

    private fun tryRematchLocalEntry(
        stateKey: String,
        st: PdfReadingState,
        rawUri: String,
        localCandidatesByNameSize: Map<Pair<String, Long>, List<PdfResolvedEntry>>,
        latestLocalStateByPath: Map<String, Pair<String, PdfReadingState>>,
        recentPaths: MutableSet<String>,
        recentUris: MutableSet<String>
    ): PdfResolvedEntry? {
        val displayName = st.displayName ?: return null
        val candidates = localCandidatesByNameSize[
            normalizeNameForMatch(displayName) to st.fileSize
        ] ?: return null
        if (candidates.isEmpty()) return null
        if (candidates.any { it.displayPath != null && it.displayPath in recentPaths }) {
            return null
        }
        val best = selectBestLocalMatch(
            candidates = candidates,
            externalUri = rawUri,
            lastOpenedAt = st.lastOpenedAt,
            latestLocalStateByPath = latestLocalStateByPath
        )
        val bestPath = best.displayPath ?: return null
        if (!recentPaths.add(bestPath)) return null
        recentUris.add(best.uriString)
        return PdfResolvedEntry(
            uriString = best.uriString,
            name = best.name,
            displayPath = bestPath,
            parentLabel = best.parentLabel,
            sizeBytes = best.sizeBytes,
            lastModifiedMs = best.lastModifiedMs,
            lastPageIndex = st.lastPageIndex,
            lastOpenedAt = st.lastOpenedAt,
            fallbackStateKey = stateKey
        )
    }

    private fun selectBestLocalMatch(
        candidates: List<PdfResolvedEntry>,
        externalUri: String,
        lastOpenedAt: Long,
        latestLocalStateByPath: Map<String, Pair<String, PdfReadingState>>
    ): PdfResolvedEntry {
        if (candidates.size == 1) return candidates[0]
        val isWhatsApp = externalUri.contains("whatsapp", ignoreCase = true)
        return candidates.minWith(
            compareBy<PdfResolvedEntry>(
                // 1. Prefer a path that already has saved state (most recent first -> negated)
                { -(latestLocalStateByPath[it.displayPath]?.second?.lastOpenedAt ?: 0L) },
                // 2. If source URI is WhatsApp, prefer received WhatsApp folder (non-Sent, non-Private)
                { c ->
                    val p = c.displayPath.orEmpty()
                    when {
                        isWhatsApp && p.contains("whatsapp", ignoreCase = true) && !isSecondarySubdir(p) -> 0
                        !isSecondarySubdir(p) -> 1
                        isWhatsApp && p.contains("whatsapp", ignoreCase = true) -> 2
                        else -> 3
                    }
                },
                // 3. Closest modification time to lastOpenedAt
                { c -> abs(c.lastModifiedMs - lastOpenedAt) },
                // 4. Deterministic lexicographical path tie-breaker
                { c -> c.displayPath.orEmpty() }
            )
        )
    }

    private fun isSecondarySubdir(path: String): Boolean =
        path.contains("/sent/", ignoreCase = true) ||
            path.contains("/private/", ignoreCase = true)

    private fun parseFileUriPath(fileUri: String): String? =
        runCatching { URI.create(fileUri).path?.takeIf { it.startsWith("/") } }.getOrNull()

    private fun percentEncode(input: String, allow: String): String {
        val out = StringBuilder(input.length + 16)
        var i = 0
        while (i < input.length) {
            val cp = input.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (cp < 128 && isUriUnreservedOrAllowed(cp.toChar(), allow)) {
                out.append(cp.toChar())
            } else {
                val bytes = input.substring(i, i + charCount).toByteArray(Charsets.UTF_8)
                for (b in bytes) {
                    val v = b.toInt() and 0xFF
                    out.append('%')
                    out.append(HEX_DIGITS[v ushr 4])
                    out.append(HEX_DIGITS[v and 0x0F])
                }
            }
            i += charCount
        }
        return out.toString()
    }

    private fun isUriUnreservedOrAllowed(c: Char, allow: String): Boolean =
        (c in 'A'..'Z') ||
            (c in 'a'..'z') ||
            (c in '0'..'9') ||
            "_-!.~'()*".indexOf(c) >= 0 ||
            allow.indexOf(c) >= 0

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
