/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files.viewer.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextFileFormatHelperTest {

    @Test
    fun resolveBadgeLabel_knownExtensionsAndSpecialFileNames() {
        assertEquals("JSON", TextFileFormatHelper.resolveBadgeLabel("config.json"))
        assertEquals("TXT", TextFileFormatHelper.resolveBadgeLabel("notes.txt"))
        assertEquals("MD", TextFileFormatHelper.resolveBadgeLabel("README.md"))
        assertEquals("YAML", TextFileFormatHelper.resolveBadgeLabel("docker-compose.yml"))
        assertEquals("KT", TextFileFormatHelper.resolveBadgeLabel("MainActivity.kt"))
        assertEquals("C++", TextFileFormatHelper.resolveBadgeLabel("native.cpp"))
        assertEquals("SH", TextFileFormatHelper.resolveBadgeLabel("deploy.bash"))
        assertEquals("XML", TextFileFormatHelper.resolveBadgeLabel("AndroidManifest.xml"))
        assertEquals("MAKE", TextFileFormatHelper.resolveBadgeLabel("Makefile"))
        assertEquals("DOCKER", TextFileFormatHelper.resolveBadgeLabel("Dockerfile"))
        assertEquals("GIT", TextFileFormatHelper.resolveBadgeLabel(".gitignore"))
        assertEquals("ENV", TextFileFormatHelper.resolveBadgeLabel(".env"))
        assertEquals("TXT", TextFileFormatHelper.resolveBadgeLabel("LICENSE"))
    }

    @Test
    fun resolveBadgeLabel_unknownShortExtensionAndMimeFallback() {
        assertEquals("NIX", TextFileFormatHelper.resolveBadgeLabel("flake.nix"))
        assertEquals("JSON", TextFileFormatHelper.resolveBadgeLabel("noext", "application/json; charset=utf-8"))
        assertEquals("XML", TextFileFormatHelper.resolveBadgeLabel(null, "text/xml"))
        assertEquals("TXT", TextFileFormatHelper.resolveBadgeLabel("document_without_ext"))
        assertEquals("TXT", TextFileFormatHelper.resolveBadgeLabel("archive.verylongextension"))
    }

    @Test
    fun isEditableTextFileName_filtersTextVsBinaryCleanly() {
        assertTrue(TextFileFormatHelper.isEditableTextFileName("notes.txt"))
        assertTrue(TextFileFormatHelper.isEditableTextFileName("data.JSON"))
        assertTrue(TextFileFormatHelper.isEditableTextFileName("Makefile"))
        assertTrue(TextFileFormatHelper.isEditableTextFileName(".gitignore"))
        assertFalse(TextFileFormatHelper.isEditableTextFileName("photo.jpg"))
        assertFalse(TextFileFormatHelper.isEditableTextFileName("book.pdf"))
        assertFalse(TextFileFormatHelper.isEditableTextFileName("video.mp4"))
        assertFalse(TextFileFormatHelper.isEditableTextFileName("app-release.apk"))
    }
}
