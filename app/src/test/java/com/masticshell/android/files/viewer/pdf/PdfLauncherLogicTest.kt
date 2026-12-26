/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.net.URLDecoder
import java.text.Normalizer

class PdfLauncherLogicTest {

    private val ownAuthority = "com.masticshell.android.files.file_provider"
    private val primaryRoot = "/storage/emulated/0"

    private fun formatParent(parent: String?): String? {
        if (parent.isNullOrBlank()) return null
        return when {
            parent == primaryRoot -> "/"
            parent.startsWith("$primaryRoot/") -> parent.removePrefix("$primaryRoot/")
            else -> parent
        }
    }

    private fun deviceEntry(
        path: String,
        size: Long = 1000L,
        modMs: Long = 1_000_000L,
        uriString: String = "content://media/external/file/${path.hashCode().and(0xFFFF)}"
    ): PdfResolvedEntry {
        val name = path.substringAfterLast('/')
        val parent = path.substringBeforeLast('/', "")
        return PdfResolvedEntry(
            uriString = uriString,
            name = name,
            displayPath = path,
            parentLabel = formatParent(parent),
            sizeBytes = size,
            lastModifiedMs = modMs,
            lastPageIndex = -1,
            lastOpenedAt = 0L
        )
    }

    @Test
    fun buildFileProviderUri_roundTripsSpacesSpecialCharsAndUnicodeLikeFileProvider() {
        val trickyPaths = listOf(
            "/storage/emulated/0/Download/sample brochure final v3.0.pdf",
            "/storage/emulated/0/Download/report #1?v=2&x=100% [final]+copy.pdf",
            "/storage/emulated/0/Download/café naïve — résumé 2026.pdf"
        )
        for (path in trickyPaths) {
            val uriStr = PdfLauncherLogic.buildFileProviderUriString(path, ownAuthority)
            assertTrue("Must start with content://$ownAuthority/", uriStr.startsWith("content://$ownAuthority/"))

            // Simulate Android Uri.getPath() (decodes once) + FileProvider.fileProviderPath (decodes again + URI.create)
            val encodedPath = uriStr.removePrefix("content://$ownAuthority")
            assertTrue(encodedPath.startsWith("/"))
            val androidUriPath = percentDecodeUtf8(encodedPath)
            val fileProviderDecoded = percentDecodeUtf8(androidUriPath).substring(1)
            assertTrue(
                "Decoded FileProvider URI must start with file:/// : $fileProviderDecoded",
                fileProviderDecoded.startsWith("file:///")
            )
            val parsedFileUri = URI.create(fileProviderDecoded)
            assertEquals(path, parsedFileUri.path)

            // And our own extractor must recover the exact path
            assertEquals(path, PdfLauncherLogic.extractLocalFilePath(uriStr, ownAuthority))
        }
    }

    @Test
    fun extractLocalFilePath_handlesHashQuestionLegacySingleSlashAndRejectsRemoteOrForeignAuthority() {
        val specialPath = "/storage/emulated/0/Docs/invoice #2?copy=1.pdf"
        val validFp = PdfLauncherLogic.buildFileProviderUriString(specialPath, ownAuthority)
        assertEquals(specialPath, PdfLauncherLogic.extractLocalFilePath(validFp, ownAuthority))

        // Legacy single-slash URI written by earlier builds
        val legacyFp = "content://$ownAuthority/file%3A%2Fstorage%2Femulated%2F0%2FDownload%2Fmy%2520doc.pdf"
        assertEquals(
            "/storage/emulated/0/Download/my doc.pdf",
            PdfLauncherLogic.extractLocalFilePath(legacyFp, ownAuthority)
        )

        // Direct file:// URI
        assertEquals(
            "/storage/emulated/0/Download/a b.pdf",
            PdfLauncherLogic.extractLocalFilePath("file:///storage/emulated/0/Download/a%20b.pdf", ownAuthority)
        )

        // Remote SMB URI wrapped in own FileProvider must return null (not a local file!)
        val smbFp = "content://$ownAuthority/smb%253A%252F%252F192.168.1.10%252Fshare%252Fdoc.pdf"
        assertNull(PdfLauncherLogic.extractLocalFilePath(smbFp, ownAuthority))

        // Different app's .file_provider authority must NOT be accepted
        val foreignFp = PdfLauncherLogic.buildFileProviderUriString(
            specialPath,
            "com.other.example.file_provider"
        )
        assertNull(PdfLauncherLogic.extractLocalFilePath(foreignFp, ownAuthority))
    }

    @Test
    fun isExcludedPath_excludesTrashDataObbCaseInsensitiveButAllowsAndroidMediaWhatsApp() {
        assertTrue(PdfLauncherLogic.isExcludedPath("/storage/emulated/0/.masticshell_trash/a.pdf"))
        assertTrue(PdfLauncherLogic.isExcludedPath("/storage/emulated/0/Android/data/com.foo/a.pdf"))
        assertTrue(PdfLauncherLogic.isExcludedPath("/storage/emulated/0/android/OBB/com.foo/a.pdf"))
        assertTrue(PdfLauncherLogic.isExcludedDir("/storage/emulated/0/Android/Data"))
        assertFalse(
            PdfLauncherLogic.isExcludedPath(
                "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents/a.pdf"
            )
        )
        assertFalse(
            PdfLauncherLogic.isExcludedDir("/storage/emulated/0/Android/media/com.whatsapp")
        )
    }

    @Test
    fun resolveSections_dropsExpiredWhatsAppUriWhenNoLocalCopyExists() {
        val stateByKey = mapOf(
            "wa_key" to PdfReadingState(
                lastPageIndex = 7,
                lastOpenedAt = 5000L,
                displayName = "sample brochure final v3.0.pdf",
                displayPath = null,
                uriString = "content://com.whatsapp.provider.media/item/00000000-0000-0000-0000-000000000001",
                fileSize = 2_500_000L
            )
        )

        val result = PdfLauncherLogic.resolveSections(
            stateByKey = stateByKey,
            deviceByPath = emptyMap(),
            ownAuthority = ownAuthority,
            probeLocalFile = { null },
            classifyContentUri = { PdfContentUriAccess.DENIED },
            formatParent = ::formatParent
        )

        assertTrue(result.recents.isEmpty())
        assertTrue(result.deviceOnly.isEmpty())
    }

    @Test
    fun resolveSections_rematchesExpiredWhatsAppUriToLocalWhatsAppCopyWithFallbackStateKeyAndDedups() {
        val waPath = "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents/café brochure v3.0.pdf"
        val local = deviceEntry(waPath, size = 2_500_000L, modMs = 4900L)
        // Simulate NFD filename from external provider vs NFC on disk
        val nfdName = Normalizer.normalize("café brochure v3.0.pdf", Normalizer.Form.NFD)
        val stateByKey = mapOf(
            "wa_key" to PdfReadingState(
                lastPageIndex = 12,
                lastOpenedAt = 5000L,
                displayName = nfdName,
                displayPath = null,
                uriString = "content://com.whatsapp.provider.media/item/00000000-0000-0000-0000-000000000002",
                fileSize = 2_500_000L
            )
        )

        val result = PdfLauncherLogic.resolveSections(
            stateByKey = stateByKey,
            deviceByPath = mapOf(waPath to local),
            ownAuthority = ownAuthority,
            probeLocalFile = { null },
            classifyContentUri = { PdfContentUriAccess.DENIED },
            formatParent = ::formatParent
        )

        assertEquals(1, result.recents.size)
        val r = result.recents[0]
        assertEquals(local.uriString, r.uriString)
        assertEquals(waPath, r.displayPath)
        assertEquals(12, r.lastPageIndex)
        assertEquals(5000L, r.lastOpenedAt)
        assertEquals("wa_key", r.fallbackStateKey)
        assertTrue("Rematched file must be deduplicated out of deviceOnly", result.deviceOnly.isEmpty())
    }

    @Test
    fun resolveSections_deduplicatesActiveTransientExternalGrantAgainstLocalCopyOnDisk() {
        val waPath = "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents/live_grant.pdf"
        val local = deviceEntry(waPath, size = 123_456L, modMs = 9000L)
        val stateByKey = mapOf(
            "wa_live" to PdfReadingState(
                lastPageIndex = 4,
                lastOpenedAt = 9500L,
                displayName = "live_grant.pdf",
                displayPath = null,
                uriString = "content://com.whatsapp.provider.media/item/00000000-0000-0000-0000-000000000003",
                fileSize = 123_456L
            )
        )

        val result = PdfLauncherLogic.resolveSections(
            stateByKey = stateByKey,
            deviceByPath = mapOf(waPath to local),
            ownAuthority = ownAuthority,
            probeLocalFile = { null },
            classifyContentUri = { PdfContentUriAccess.TRANSIENT_GRANT },
            formatParent = ::formatParent
        )

        assertEquals(1, result.recents.size)
        assertEquals(waPath, result.recents[0].displayPath)
        assertEquals("wa_live", result.recents[0].fallbackStateKey)
        assertTrue("Active transient grant with local copy must not duplicate into deviceOnly", result.deviceOnly.isEmpty())
    }

    @Test
    fun resolveSections_neverMatchesExternalUriWhenSizeUnknownOrMismatched() {
        val localPath = "/storage/emulated/0/Download/document.pdf"
        val local = deviceEntry(localPath, size = 99_000L)
        val stateByKey = mapOf(
            "unknown_size" to PdfReadingState(
                lastPageIndex = 3,
                lastOpenedAt = 6000L,
                displayName = "document.pdf",
                displayPath = null,
                uriString = "content://com.example.mail/item/1",
                fileSize = -1L
            ),
            "wrong_size" to PdfReadingState(
                lastPageIndex = 4,
                lastOpenedAt = 5000L,
                displayName = "document.pdf",
                displayPath = null,
                uriString = "content://com.example.mail/item/2",
                fileSize = 42_000L
            )
        )

        val result = PdfLauncherLogic.resolveSections(
            stateByKey = stateByKey,
            deviceByPath = mapOf(localPath to local),
            ownAuthority = ownAuthority,
            probeLocalFile = { null },
            classifyContentUri = { PdfContentUriAccess.DENIED },
            formatParent = ::formatParent
        )

        assertTrue(result.recents.isEmpty())
        assertEquals(1, result.deviceOnly.size)
    }

    @Test
    fun resolveSections_ranksWhatsAppReceivedOverSentAndSuppressesDuplicateWhenLocalCopyAlreadyInRecents() {
        val sentPath = "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents/Sent/brochure.pdf"
        val recvPath = "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents/brochure.pdf"
        val dlPath = "/storage/emulated/0/Download/brochure.pdf"
        val deviceMap = linkedMapOf(
            sentPath to deviceEntry(sentPath, size = 50_000L, modMs = 9000L),
            dlPath to deviceEntry(dlPath, size = 50_000L, modMs = 8000L),
            recvPath to deviceEntry(recvPath, size = 50_000L, modMs = 7000L)
        )

        // Part 1: WhatsApp received folder should win over Sent and Download for WhatsApp URI
        val waOnly = PdfLauncherLogic.resolveSections(
            stateByKey = mapOf(
                "wa" to PdfReadingState(
                    lastPageIndex = 5,
                    lastOpenedAt = 10_000L,
                    displayName = "brochure.pdf",
                    displayPath = null,
                    uriString = "content://com.whatsapp.provider.media/item/00000000-0000-0000-0000-000000000004",
                    fileSize = 50_000L
                )
            ),
            deviceByPath = deviceMap,
            ownAuthority = ownAuthority,
            probeLocalFile = { null },
            classifyContentUri = { PdfContentUriAccess.DENIED },
            formatParent = ::formatParent
        )
        assertEquals(1, waOnly.recents.size)
        assertEquals(recvPath, waOnly.recents[0].displayPath)

        // Part 2: When Download/brochure.pdf was opened MORE recently locally, older WhatsApp entry must NOT duplicate Sent or Recv
        val withNewerLocal = PdfLauncherLogic.resolveSections(
            stateByKey = mapOf(
                "loc" to PdfReadingState(
                    lastPageIndex = 20,
                    lastOpenedAt = 20_000L,
                    displayName = "brochure.pdf",
                    displayPath = dlPath,
                    uriString = PdfLauncherLogic.buildFileProviderUriString(dlPath, ownAuthority),
                    fileSize = 50_000L
                ),
                "wa" to PdfReadingState(
                    lastPageIndex = 5,
                    lastOpenedAt = 10_000L,
                    displayName = "brochure.pdf",
                    displayPath = null,
                    uriString = "content://com.whatsapp.provider.media/item/00000000-0000-0000-0000-000000000004",
                    fileSize = 50_000L
                )
            ),
            deviceByPath = deviceMap,
            ownAuthority = ownAuthority,
            probeLocalFile = { p ->
                deviceMap[p]?.let {
                    PdfLocalFileSnapshot(p, it.name, p.substringBeforeLast('/'), it.sizeBytes, it.lastModifiedMs)
                }
            },
            classifyContentUri = { PdfContentUriAccess.DENIED },
            formatParent = ::formatParent
        )
        assertEquals(1, withNewerLocal.recents.size)
        assertEquals(dlPath, withNewerLocal.recents[0].displayPath)
        assertEquals(20, withNewerLocal.recents[0].lastPageIndex)
    }

    @Test
    fun resolveSections_preservesRemoteSmbAndSafRecentsWithoutHijackingToLocalCopy() {
        val localPath = "/storage/emulated/0/Download/shared.pdf"
        val local = deviceEntry(localPath, size = 12_345L)
        val smbUri = "content://$ownAuthority/smb%253A%252F%252Fnas%252Fdocs%252Fshared.pdf"
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3ADocs/document/primary%3ADocs%2Fshared.pdf"

        val stateByKey = mapOf(
            "smb" to PdfReadingState(
                lastPageIndex = 9,
                lastOpenedAt = 20_000L,
                displayName = "shared.pdf",
                displayPath = "smb://nas/docs/shared.pdf",
                uriString = smbUri,
                fileSize = 12_345L
            ),
            "saf" to PdfReadingState(
                lastPageIndex = 4,
                lastOpenedAt = 15_000L,
                displayName = "shared.pdf",
                displayPath = "document:///content%3A%2F%2F...",
                uriString = safUri,
                fileSize = 12_345L
            )
        )

        val result = PdfLauncherLogic.resolveSections(
            stateByKey = stateByKey,
            deviceByPath = mapOf(localPath to local),
            ownAuthority = ownAuthority,
            probeLocalFile = { null },
            classifyContentUri = { uri ->
                if (uri == smbUri || uri == safUri) PdfContentUriAccess.OWN_OR_PERSISTED
                else PdfContentUriAccess.DENIED
            },
            formatParent = ::formatParent
        )

        assertEquals(2, result.recents.size)
        assertEquals(smbUri, result.recents[0].uriString)
        assertEquals("smb://nas/docs/shared.pdf", result.recents[0].displayPath)
        assertEquals(safUri, result.recents[1].uriString)
        assertEquals(1, result.deviceOnly.size)
        assertEquals(localPath, result.deviceOnly[0].displayPath)
    }

    @Test
    fun resolveSections_doesNotResurrectDeletedOrTrashedLocalPdfViaContentUriFallthrough() {
        val deletedPath = "/storage/emulated/0/Download/deleted.pdf"
        val trashedPath = "/storage/emulated/0/.masticshell_trash/trashed.pdf"
        val stateByKey = mapOf(
            "del" to PdfReadingState(
                lastPageIndex = 2,
                lastOpenedAt = 9000L,
                displayName = "deleted.pdf",
                displayPath = deletedPath,
                uriString = "content://media/external/file/555",
                fileSize = 1000L
            ),
            "trash" to PdfReadingState(
                lastPageIndex = 3,
                lastOpenedAt = 8000L,
                displayName = "trashed.pdf",
                displayPath = trashedPath,
                uriString = PdfLauncherLogic.buildFileProviderUriString(trashedPath, ownAuthority),
                fileSize = 1000L
            )
        )

        val result = PdfLauncherLogic.resolveSections(
            stateByKey = stateByKey,
            deviceByPath = emptyMap(),
            ownAuthority = ownAuthority,
            probeLocalFile = { p ->
                if (p == trashedPath) PdfLocalFileSnapshot(p, "trashed.pdf", p.substringBeforeLast('/'), 1000L, 100L)
                else null
            },
            classifyContentUri = { PdfContentUriAccess.OWN_OR_PERSISTED },
            formatParent = ::formatParent
        )

        assertTrue(result.recents.isEmpty())
    }

    @Test
    fun resolveSections_prefersLocalFileProviderUriOverStaleStateUriWhenNotInPass1Map() {
        val localPath = "/storage/emulated/0/Download/unindexed file.pdf"
        val staleExternalUri = "content://com.whatsapp.provider.media/item/00000000-0000-0000-0000-000000000005"
        val stateByKey = mapOf(
            "k" to PdfReadingState(
                lastPageIndex = 6,
                lastOpenedAt = 5000L,
                displayName = "unindexed file.pdf",
                displayPath = localPath,
                uriString = staleExternalUri,
                fileSize = 4096L
            )
        )

        val result = PdfLauncherLogic.resolveSections(
            stateByKey = stateByKey,
            deviceByPath = emptyMap(),
            ownAuthority = ownAuthority,
            probeLocalFile = {
                PdfLocalFileSnapshot(localPath, "unindexed file.pdf", "/storage/emulated/0/Download", 4096L, 2000L)
            },
            classifyContentUri = { PdfContentUriAccess.DENIED },
            formatParent = ::formatParent
        )

        assertEquals(1, result.recents.size)
        val expectedFp = PdfLauncherLogic.buildFileProviderUriString(localPath, ownAuthority)
        assertEquals(expectedFp, result.recents[0].uriString)
        assertEquals(6, result.recents[0].lastPageIndex)
    }

    @Test
    fun resolveSections_clearsStalePageBadgeWhenLocalFileSizeChangedAfterEdit() {
        val localPath = "/storage/emulated/0/Download/edited.pdf"
        val local = deviceEntry(localPath, size = 9000L)
        val stateByKey = mapOf(
            "k" to PdfReadingState(
                lastPageIndex = 14,
                lastOpenedAt = 5000L,
                displayName = "edited.pdf",
                displayPath = localPath,
                uriString = local.uriString,
                fileSize = 4000L
            )
        )

        val result = PdfLauncherLogic.resolveSections(
            stateByKey = stateByKey,
            deviceByPath = mapOf(localPath to local),
            ownAuthority = ownAuthority,
            probeLocalFile = { null },
            classifyContentUri = { PdfContentUriAccess.OWN_OR_PERSISTED },
            formatParent = ::formatParent
        )

        assertEquals(1, result.recents.size)
        assertEquals(-1, result.recents[0].lastPageIndex)
        assertEquals(9000L, result.recents[0].sizeBytes)
    }

    @Test
    fun resolveSections_fillsUpTo20ValidRecentsAndPreservesPageBadgesOnRemainingDeviceOnlyItems() {
        val states = LinkedHashMap<String, PdfReadingState>()
        // 25 newest states are expired external URIs
        for (i in 0 until 25) {
            states["exp_$i"] = PdfReadingState(
                lastPageIndex = 1,
                lastOpenedAt = 100_000L - i,
                displayName = "wa_$i.pdf",
                displayPath = null,
                uriString = "content://com.whatsapp.provider.media/item/00000000-0000-0000-0000-0000000001%02d".format(i),
                fileSize = 1000L + i
            )
        }
        val deviceMap = LinkedHashMap<String, PdfResolvedEntry>()
        // 25 older valid local PDFs
        for (i in 0 until 25) {
            val path = "/storage/emulated/0/Download/local_$i.pdf"
            deviceMap[path] = deviceEntry(path, size = 5000L + i, modMs = 20_000L - i)
            states["loc_$i"] = PdfReadingState(
                lastPageIndex = i,
                lastOpenedAt = 50_000L - i,
                displayName = "local_$i.pdf",
                displayPath = path,
                uriString = deviceMap[path]!!.uriString,
                fileSize = 5000L + i
            )
        }

        val result = PdfLauncherLogic.resolveSections(
            stateByKey = states,
            deviceByPath = deviceMap,
            ownAuthority = ownAuthority,
            maxRecents = 20,
            probeLocalFile = { null },
            classifyContentUri = { PdfContentUriAccess.DENIED },
            formatParent = ::formatParent
        )

        assertEquals(20, result.recents.size)
        assertEquals("/storage/emulated/0/Download/local_0.pdf", result.recents.first().displayPath)
        assertEquals("/storage/emulated/0/Download/local_19.pdf", result.recents.last().displayPath)
        assertEquals(5, result.deviceOnly.size)
        // Items #20..#24 in deviceOnly must retain their saved page badges!
        assertEquals(20, result.deviceOnly.first().lastPageIndex)
        assertEquals(24, result.deviceOnly.last().lastPageIndex)
    }

    @Test
    fun resolveSections_unwrapsOwnFileProviderLocalUriWithoutDisplayPathAndDropsIfDeleted() {
        val existingPath = "/storage/emulated/0/Download/from_shortcut.pdf"
        val deletedCachePath = "/storage/emulated/0/Android/data/com.masticshell.android.files/cache/open_cache/temp.pdf"
        val existingUri = PdfLauncherLogic.buildFileProviderUriString(existingPath, ownAuthority)
        val deletedUri = PdfLauncherLogic.buildFileProviderUriString(deletedCachePath, ownAuthority)

        val stateByKey = mapOf(
            "shortcut" to PdfReadingState(
                lastPageIndex = 8,
                lastOpenedAt = 9000L,
                displayName = "from_shortcut.pdf",
                displayPath = null,
                uriString = existingUri,
                fileSize = 3000L
            ),
            "evicted_zip_cache" to PdfReadingState(
                lastPageIndex = 2,
                lastOpenedAt = 8000L,
                displayName = "temp.pdf",
                displayPath = null,
                uriString = deletedUri,
                fileSize = 2000L
            )
        )
        val local = deviceEntry(existingPath, size = 3000L)

        val result = PdfLauncherLogic.resolveSections(
            stateByKey = stateByKey,
            deviceByPath = mapOf(existingPath to local),
            ownAuthority = ownAuthority,
            probeLocalFile = { null },
            classifyContentUri = { PdfContentUriAccess.OWN_OR_PERSISTED },
            formatParent = ::formatParent
        )

        assertEquals(1, result.recents.size)
        assertEquals(existingPath, result.recents[0].displayPath)
        assertEquals("shortcut", result.recents[0].fallbackStateKey)
        assertTrue(result.deviceOnly.isEmpty())
    }

    @Test
    fun isPersistedReadUri_matchesExactUriAndSafTreeUri() {
        val exact = "content://com.android.externalstorage.documents/document/primary%3ADownload%2Fa.pdf"
        val tree = "content://com.android.externalstorage.documents/tree/primary%3ADocs"
        val treeDoc = "content://com.android.externalstorage.documents/tree/primary%3ADocs/document/primary%3ADocs%2Fa.pdf"

        val persisted = setOf(exact, tree)
        assertTrue(PdfLauncherLogic.isPersistedReadUri(exact, persisted, null))
        assertTrue(PdfLauncherLogic.isPersistedReadUri(treeDoc, persisted, tree))
        assertFalse(
            PdfLauncherLogic.isPersistedReadUri(
                "content://com.whatsapp.provider.media/item/00000000-0000-0000-0000-000000000009",
                persisted,
                null
            )
        )
    }

    @Test
    fun pickBestSavedState_prefersNewerTimestampBetweenPrimaryAndFallback() {
        val olderLocal = PdfReadingState(lastPageIndex = 5, lastOpenedAt = 1000L, displayMode = PdfDisplayMode.VERTICAL_CONTINUOUS)
        val newerWhatsApp = PdfReadingState(lastPageIndex = 12, lastOpenedAt = 2000L, displayMode = PdfDisplayMode.HORIZONTAL_PAGER, coverPage = true)

        val picked1 = PdfLauncherLogic.pickBestSavedState(primary = olderLocal, fallback = newerWhatsApp)
        assertEquals(12, picked1.lastPageIndex)
        assertEquals(PdfDisplayMode.HORIZONTAL_PAGER, picked1.displayMode)
        assertTrue(picked1.coverPage)

        val newerLocal = PdfReadingState(lastPageIndex = 20, lastOpenedAt = 3000L)
        val picked2 = PdfLauncherLogic.pickBestSavedState(primary = newerLocal, fallback = newerWhatsApp)
        assertEquals(20, picked2.lastPageIndex)
    }

    private fun percentDecodeUtf8(s: String): String {
        return URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    }
}
