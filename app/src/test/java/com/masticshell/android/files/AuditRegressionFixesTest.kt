/*
 * Copyright (c) 2026 MasticShell
 * All Rights Reserved.
 */

package com.masticshell.android.files

import com.masticshell.android.files.file.decodeFileProviderUri
import com.masticshell.android.files.trash.TrashUndoPillController
import com.masticshell.android.files.viewer.image.ImageViewerAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException

class AuditRegressionFixesTest {

    @Test
    fun imageViewerLargeImageCheckAvoids32BitIntegerOverflowOnHugeImages() {
        // 25000 x 25000 x 4 = 2,500,000,000 > Int.MAX_VALUE (would overflow to negative in 32-bit Int!)
        assertTrue(ImageViewerAdapter.shouldUseLargeImageView(25_000, 25_000, isGif = false))
        assertTrue(ImageViewerAdapter.shouldUseLargeImageView(24_000, 24_000, isGif = false))
        // Normal photo under 100MB & square-ish aspect stays on standard ImageView
        assertFalse(ImageViewerAdapter.shouldUseLargeImageView(1920, 1080, isGif = false))
        // GIFs never use SubsamplingScaleImageView
        assertFalse(ImageViewerAdapter.shouldUseLargeImageView(25_000, 25_000, isGif = true))
        // Zero/negative dimensions stay safe
        assertFalse(ImageViewerAdapter.shouldUseLargeImageView(0, 100, isGif = false))
        assertFalse(ImageViewerAdapter.shouldUseLargeImageView(-1, -1, isGif = false))
    }

    @Test
    fun fileProviderDecoderDecodesValidPathsAndThrowsFileNotFoundOnMalformedInputs() {
        val valid = decodeFileProviderUri("/file%3A%2F%2F%2Fstorage%2Femulated%2F0%2Fa%2Bb.txt")
        assertEquals("file", valid.scheme)
        assertEquals("/storage/emulated/0/a+b.txt", valid.path)

        val malformedInputs = listOf(null, "", "/", "no-leading-slash", "/not a valid [uri]")
        for (bad in malformedInputs) {
            var threw = false
            try {
                decodeFileProviderUri(bad)
            } catch (e: FileNotFoundException) {
                threw = true
            }
            assertTrue("Expected FileNotFoundException for input: $bad", threw)
        }
    }

    @Test
    fun trashUndoPillDurationMatchesFiveSecondContract() {
        assertEquals(5000L, TrashUndoPillController.DURATION_MS)
    }
}
