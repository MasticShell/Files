/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer

import com.masticshell.android.files.viewer.pdf.PdfLauncherLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentTaskKeyLogicTest {

    private val ownAuthority = "com.masticshell.android.files.file_provider"
    private val primaryRoot = "/storage/emulated/0"
    private val pdfClass = "com.masticshell.android.files.viewer.pdf.PdfViewerActivity"
    private val textClass = "com.masticshell.android.files.viewer.text.TextEditorActivity"

    @Test
    fun normalizeLocalPosixPath_unifiesSdcardAndPrimaryAliasesAndDuplicateSlashes() {
        assertEquals(
            "/storage/emulated/0/Download/note.txt",
            DocumentTaskKeyLogic.normalizeLocalPosixPath("/sdcard/Download/note.txt", primaryRoot)
        )
        assertEquals(
            "/storage/emulated/0/Download/note.txt",
            DocumentTaskKeyLogic.normalizeLocalPosixPath("/mnt/sdcard/Download//note.txt", primaryRoot)
        )
        assertEquals(
            "/storage/emulated/0/Download/note.txt",
            DocumentTaskKeyLogic.normalizeLocalPosixPath("/storage/self/primary/Download/note.txt", primaryRoot)
        )
        assertEquals(
            "/storage/1234-5678/Docs/a.pdf",
            DocumentTaskKeyLogic.normalizeLocalPosixPath("/storage/1234-5678/Docs/a.pdf", primaryRoot)
        )
    }

    @Test
    fun computeCanonicalKey_producesIdenticalKeyAcrossMediaStoreFileProviderSafAndExtraPath() {
        val absPath = "/storage/emulated/0/Download/sample notes #1.txt"
        val fpUri = PdfLauncherLogic.buildFileProviderUriString(absPath, ownAuthority)
        val safUri = "content://com.android.externalstorage.documents/document/primary%3ADownload%2Fsample%20notes%20%231.txt"
        val safTreeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload/document/primary%3ADownload%2Fsample%20notes%20%231.txt"
        val fileUri = PdfLauncherLogic.buildCanonicalFileUriString(absPath)

        // 1. From FileListFragment (FileProvider URI + extraPath)
        val k1 = DocumentTaskKeyLogic.computeCanonicalKey(fpUri, null, fileUri, ownAuthority, primaryRoot)
        // 2. From TextEditorLauncherActivity (data=null, extraPath only)
        val k2 = DocumentTaskKeyLogic.computeCanonicalKey(null, null, fileUri, ownAuthority, primaryRoot)
        // 3. From PdfLauncherActivity Pass 1 (MediaStore URI + displayPath)
        val k3 = DocumentTaskKeyLogic.computeCanonicalKey("content://media/external/file/42", absPath, null, ownAuthority, primaryRoot)
        // 4. From system OpenDocument SAF single document URI
        val k4 = DocumentTaskKeyLogic.computeCanonicalKey(safUri, null, null, ownAuthority, primaryRoot)
        // 5. From SAF tree document URI
        val k5 = DocumentTaskKeyLogic.computeCanonicalKey(safTreeUri, null, null, ownAuthority, primaryRoot)
        // 6. From /sdcard alias
        val k6 = DocumentTaskKeyLogic.computeCanonicalKey(null, "/sdcard/Download/sample notes #1.txt", null, ownAuthority, primaryRoot)

        assertEquals("local:$absPath", k1.canonicalKey)
        assertEquals(k1.canonicalKey, k2.canonicalKey)
        assertEquals(k1.canonicalKey, k3.canonicalKey)
        assertEquals(k1.canonicalKey, k4.canonicalKey)
        assertEquals(k1.canonicalKey, k5.canonicalKey)
        assertEquals(k1.canonicalKey, k6.canonicalKey)
        assertEquals(absPath, k4.localPosixPath)
        assertEquals(absPath, k5.localPosixPath)
    }

    @Test
    fun computeCanonicalKey_handlesRemoteSmbAndUniqueBlankDraftsWithoutCollision() {
        val smbFpUri = "content://$ownAuthority/smb%253A%252F%252Fnas%252Fshare%252Fdoc.pdf"
        val kRemote1 = DocumentTaskKeyLogic.computeCanonicalKey(
            smbFpUri,
            "smb://nas/share/doc.pdf",
            null,
            ownAuthority,
            primaryRoot
        )
        val kRemote2 = DocumentTaskKeyLogic.computeCanonicalKey(
            smbFpUri,
            null,
            null,
            ownAuthority,
            primaryRoot
        )
        assertEquals("remote:smb://nas/share/doc.pdf", kRemote1.canonicalKey)
        assertEquals(kRemote1.canonicalKey, kRemote2.canonicalKey)
        assertNull(kRemote1.localPosixPath)

        val draft1 = DocumentTaskKeyLogic.computeCanonicalKey(
            "masticshell-draft://uuid-1", null, null, ownAuthority, primaryRoot, draftId = "uuid-1"
        )
        val draft2 = DocumentTaskKeyLogic.computeCanonicalKey(
            "masticshell-draft://uuid-2", null, null, ownAuthority, primaryRoot, draftId = "uuid-2"
        )
        assertEquals("draft:uuid-1", draft1.canonicalKey)
        assertEquals("draft:uuid-2", draft2.canonicalKey)
        assertFalse(
            DocumentTaskKeyLogic.matchesIdentity(
                draft1.canonicalKey, null, null,
                draft2.canonicalKey, null, null
            )
        )
    }

    @Test
    fun decideTaskAction_bringsExistingLiveEditorWindowToFrontAcrossEntryPoints() {
        val path = "/storage/emulated/0/Documents/todo.txt"
        val target = DocumentIdentity("local:$path", path, DocumentInode(10L, 200L))
        val tasks = listOf(
            AppTaskCandidate(
                taskId = 77,
                componentClassName = textClass,
                intentIdentifier = "local:$path",
                dataUriString = PdfLauncherLogic.buildFileProviderUriString(path, ownAuthority),
                extraCanonicalKey = "local:$path",
                extraDisplayPath = null,
                extraPathUri = PdfLauncherLogic.buildCanonicalFileUriString(path),
                isAlive = true
            )
        )
        val live = mapOf(
            77 to LiveDocumentRecord(
                taskId = 77,
                viewerClassName = textClass,
                canonicalKey = "local:$path",
                inode = DocumentInode(10L, 200L),
                healthy = true
            )
        )

        val decision = DocumentTaskKeyLogic.decideTaskAction(
            viewerClassName = textClass,
            target = target,
            targetFallbackStateKey = null,
            appTasks = tasks,
            liveRecordsByTaskId = live,
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        )
        assertEquals(DedupAction.BRING_EXISTING_TO_FRONT, decision.action)
        assertEquals(77, decision.taskId)
    }

    @Test
    fun decideTaskAction_trustsLiveRegistryAfterSaveAsPreventingFalseLockoutAndDuplicates() {
        val pathA = "/storage/emulated/0/Download/a.txt"
        val pathB = "/storage/emulated/0/Download/b.txt"
        // Task 42 originally opened a.txt (immutable baseIntent!), then user did Save As -> b.txt
        val task42 = AppTaskCandidate(
            taskId = 42,
            componentClassName = textClass,
            intentIdentifier = "local:$pathA",
            dataUriString = PdfLauncherLogic.buildFileProviderUriString(pathA, ownAuthority),
            extraCanonicalKey = "local:$pathA",
            extraDisplayPath = null,
            extraPathUri = PdfLauncherLogic.buildCanonicalFileUriString(pathA),
            isAlive = true
        )
        val live = mapOf(
            42 to LiveDocumentRecord(
                taskId = 42,
                viewerClassName = textClass,
                canonicalKey = "local:$pathB",
                inode = DocumentInode(1L, 999L),
                healthy = true
            )
        )

        // Opening a.txt MUST NOT hijack to Task 42 (which now holds b.txt!)
        val openA = DocumentTaskKeyLogic.decideTaskAction(
            viewerClassName = textClass,
            target = DocumentIdentity("local:$pathA", pathA, DocumentInode(1L, 111L)),
            targetFallbackStateKey = null,
            appTasks = listOf(task42),
            liveRecordsByTaskId = live,
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        )
        assertEquals(DedupAction.NONE, openA.action)

        // Opening b.txt MUST focus Task 42 (no duplicate!)
        val openB = DocumentTaskKeyLogic.decideTaskAction(
            viewerClassName = textClass,
            target = DocumentIdentity("local:$pathB", pathB, DocumentInode(1L, 999L)),
            targetFallbackStateKey = null,
            appTasks = listOf(task42),
            liveRecordsByTaskId = live,
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        )
        assertEquals(DedupAction.BRING_EXISTING_TO_FRONT, openB.action)
        assertEquals(42, openB.taskId)
    }

    @Test
    fun decideTaskAction_trustsLiveRegistryAfterBlankDraftSavedToFile() {
        val savedPath = "/storage/emulated/0/Documents/notes.txt"
        val draftTask = AppTaskCandidate(
            taskId = 55,
            componentClassName = textClass,
            intentIdentifier = "draft:abc-123",
            dataUriString = "masticshell-draft://abc-123",
            extraCanonicalKey = "draft:abc-123",
            extraDisplayPath = null,
            extraPathUri = null,
            isAlive = true
        )
        val live = mapOf(
            55 to LiveDocumentRecord(
                taskId = 55,
                viewerClassName = textClass,
                canonicalKey = "local:$savedPath",
                inode = DocumentInode(2L, 300L),
                healthy = true
            )
        )

        val decision = DocumentTaskKeyLogic.decideTaskAction(
            viewerClassName = textClass,
            target = DocumentIdentity("local:$savedPath", savedPath, DocumentInode(2L, 300L)),
            targetFallbackStateKey = null,
            appTasks = listOf(draftTask),
            liveRecordsByTaskId = live,
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        )
        assertEquals(DedupAction.BRING_EXISTING_TO_FRONT, decision.action)
        assertEquals(55, decision.taskId)
    }

    @Test
    fun decideTaskAction_doesNotDeduplicateWhenFileAtSamePathHasDifferentInode() {
        val path = "/storage/emulated/0/Download/report.pdf"
        val oldTask = AppTaskCandidate(
            taskId = 88,
            componentClassName = pdfClass,
            intentIdentifier = "local:$path",
            dataUriString = PdfLauncherLogic.buildFileProviderUriString(path, ownAuthority),
            extraCanonicalKey = "local:$path",
            extraDisplayPath = path,
            extraPathUri = null,
            isAlive = true
        )
        val live = mapOf(
            88 to LiveDocumentRecord(
                taskId = 88,
                viewerClassName = pdfClass,
                canonicalKey = "local:$path",
                inode = DocumentInode(10L, 1001L), // Old unlinked/renamed inode
                healthy = true
            )
        )

        // New file created at same path has inode 2002
        val decision = DocumentTaskKeyLogic.decideTaskAction(
            viewerClassName = pdfClass,
            target = DocumentIdentity("local:$path", path, DocumentInode(10L, 2002L)),
            targetFallbackStateKey = null,
            appTasks = listOf(oldTask),
            liveRecordsByTaskId = live,
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        )
        assertEquals(DedupAction.NONE, decision.action)
    }

    @Test
    fun decideTaskAction_removesDeadOrUnhealthyMatchingTaskInsteadOfMovingToFront() {
        val path = "/storage/emulated/0/Download/book.pdf"
        val deadTask = AppTaskCandidate(
            taskId = 91,
            componentClassName = pdfClass,
            intentIdentifier = "local:$path",
            dataUriString = PdfLauncherLogic.buildFileProviderUriString(path, ownAuthority),
            extraCanonicalKey = "local:$path",
            extraDisplayPath = path,
            extraPathUri = null,
            isAlive = false // Process killed by LMKD
        )
        val decisionDead = DocumentTaskKeyLogic.decideTaskAction(
            viewerClassName = pdfClass,
            target = DocumentIdentity("local:$path", path),
            targetFallbackStateKey = null,
            appTasks = listOf(deadTask),
            liveRecordsByTaskId = emptyMap(),
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        )
        assertEquals(DedupAction.REMOVE_DEAD_AND_LAUNCH, decisionDead.action)
        assertEquals(91, decisionDead.taskId)

        // Live but unhealthy (e.g. showing permission error screen)
        val unhealthyTask = deadTask.copy(taskId = 92, isAlive = true)
        val liveUnhealthy = mapOf(
            92 to LiveDocumentRecord(
                taskId = 92,
                viewerClassName = pdfClass,
                canonicalKey = "local:$path",
                healthy = false
            )
        )
        val decisionUnhealthy = DocumentTaskKeyLogic.decideTaskAction(
            viewerClassName = pdfClass,
            target = DocumentIdentity("local:$path", path),
            targetFallbackStateKey = null,
            appTasks = listOf(unhealthyTask),
            liveRecordsByTaskId = liveUnhealthy,
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        )
        assertEquals(DedupAction.REMOVE_DEAD_AND_LAUNCH, decisionUnhealthy.action)
        assertEquals(92, decisionUnhealthy.taskId)
    }

    @Test
    fun decideTaskAction_matchesWhatsAppPdfViaFallbackStateKeyAndRespectsExcludeTaskId() {
        val localPath = "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents/doc.pdf"
        val waTask = AppTaskCandidate(
            taskId = 60,
            componentClassName = pdfClass,
            intentIdentifier = null,
            dataUriString = "content://com.whatsapp.provider.media/item/00000000-0000-0000-0000-000000000010",
            extraCanonicalKey = null,
            extraDisplayPath = null,
            extraPathUri = null,
            isAlive = true
        )
        val live = mapOf(
            60 to LiveDocumentRecord(
                taskId = 60,
                viewerClassName = pdfClass,
                canonicalKey = "uri:content://com.whatsapp.provider.media/item/00000000-0000-0000-0000-000000000010",
                fallbackStateKey = "wa_state_key_abc",
                healthy = true
            )
        )

        val matched = DocumentTaskKeyLogic.decideTaskAction(
            viewerClassName = pdfClass,
            target = DocumentIdentity("local:$localPath", localPath),
            targetFallbackStateKey = "wa_state_key_abc",
            appTasks = listOf(waTask),
            liveRecordsByTaskId = live,
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot,
            excludeTaskId = 61
        )
        assertEquals(DedupAction.BRING_EXISTING_TO_FRONT, matched.action)
        assertEquals(60, matched.taskId)

        // When excluding its own taskId (self-dedup in onCreate), must return NONE
        val excluded = DocumentTaskKeyLogic.decideTaskAction(
            viewerClassName = pdfClass,
            target = DocumentIdentity("local:$localPath", localPath),
            targetFallbackStateKey = "wa_state_key_abc",
            appTasks = listOf(waTask),
            liveRecordsByTaskId = live,
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot,
            excludeTaskId = 60
        )
        assertEquals(DedupAction.NONE, excluded.action)
    }

    @Test
    fun formatRecentsLabel_marksDirtyDocumentsWithAsterisk() {
        assertEquals("notes.txt", DocumentTaskKeyLogic.formatRecentsLabel("notes.txt", isModified = false))
        assertEquals("*notes.txt", DocumentTaskKeyLogic.formatRecentsLabel("notes.txt", isModified = true))
        assertTrue(DocumentTaskKeyLogic.formatRecentsLabel("  ", isModified = false).isNotBlank())
    }

    @Test
    fun computeCanonicalKey_unifiesSafContentPathAndOwnFileProviderWrappedSaf() {
        val expected = "local:/storage/emulated/0/Documents/notes.txt"
        val rawSaf = "content://com.android.externalstorage.documents/document/primary%3ADocuments%2Fnotes.txt"
        val treeSaf = "content://com.android.externalstorage.documents/tree/primary%3ADocuments/document/primary%3ADocuments%2Fnotes.txt"
        val wrappedSaf = "content://$ownAuthority/content%3A%2F%2Fcom.android.externalstorage.documents%2Fdocument%2Fprimary%253ADocuments%252Fnotes.txt"

        // Opened via ContentPath where extraPathUri carries the raw SAF URI and uri is wrapped
        val fromContentPath = DocumentTaskKeyLogic.computeCanonicalKey(
            uriString = wrappedSaf,
            displayPath = null,
            extraPathUri = rawSaf,
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        )
        // Opened via ContentPath where uriString is null and extraPathUri carries raw SAF URI
        val fromExtraOnly = DocumentTaskKeyLogic.computeCanonicalKey(
            uriString = null,
            displayPath = null,
            extraPathUri = rawSaf,
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        )
        // Opened via DocumentPath where fileProviderUri returns tree SAF URI and extraPathUri is document://
        val fromDocumentPath = DocumentTaskKeyLogic.computeCanonicalKey(
            uriString = treeSaf,
            displayPath = null,
            extraPathUri = "document://com.android.externalstorage.documents/primary%3ADocuments%2Fnotes.txt",
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        )

        assertEquals(expected, fromContentPath.canonicalKey)
        assertEquals(expected, fromExtraOnly.canonicalKey)
        assertEquals(expected, fromDocumentPath.canonicalKey)
    }

    @Test
    fun computeCanonicalKey_unifiesOpaqueContentUriWhetherRawOrWrappedInOwnFileProvider() {
        val rawOpaque = "content://com.example.messaging.provider/media/item-42"
        val wrappedOpaque = "content://$ownAuthority/content%3A%2F%2Fcom.example.messaging.provider%2Fmedia%2Fitem-42"

        val fromExternal = DocumentTaskKeyLogic.computeCanonicalKey(
            uriString = rawOpaque,
            displayPath = null,
            extraPathUri = null,
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        )
        val fromEditorFragment = DocumentTaskKeyLogic.computeCanonicalKey(
            uriString = wrappedOpaque,
            displayPath = null,
            extraPathUri = rawOpaque,
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        )

        assertEquals("uri:$rawOpaque", fromExternal.canonicalKey)
        assertEquals(fromExternal.canonicalKey, fromEditorFragment.canonicalKey)
    }

    @Test
    fun computeCanonicalKey_fallsBackToUriStringWhenFileExtraPathUriIsMalformed() {
        val expected = "local:/storage/emulated/0/Documents/hello world.txt"
        val fpUri = PdfLauncherLogic.buildFileProviderUriString(
            "/storage/emulated/0/Documents/hello world.txt",
            ownAuthority
        )
        val identity = DocumentTaskKeyLogic.computeCanonicalKey(
            uriString = fpUri,
            displayPath = null,
            extraPathUri = "file:///storage/emulated/0/Documents/hello world.txt", // unencoded space -> URI.create fails
            ownAuthority = ownAuthority,
            primaryRoot = primaryRoot
        )
        assertEquals(expected, identity.canonicalKey)
    }
}
