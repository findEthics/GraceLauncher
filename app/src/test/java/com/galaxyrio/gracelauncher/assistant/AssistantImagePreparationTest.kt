package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AssistantImagePreparationTest {
    @Test fun writesUncompressedTopLeft24BitBgrTga() {
        val tga = AssistantImagePreparation.encodeTga(
            2, 2,
            intArrayOf(argb(0x11, 0x22, 0x33), argb(0x44, 0x55, 0x66),
                argb(0x77, 0x88, 0x99), argb(0xAA, 0xBB, 0xCC)),
        )

        assertEquals(30, tga.size)
        assertEquals(2, unsigned(tga[2]))
        assertEquals(2, littleEndian16(tga, 12))
        assertEquals(2, littleEndian16(tga, 14))
        assertEquals(24, unsigned(tga[16]))
        assertEquals(0x20, unsigned(tga[17])) // top-left origin
        assertEquals(
            listOf(0x33, 0x22, 0x11, 0x66, 0x55, 0x44, 0x99, 0x88, 0x77, 0xCC, 0xBB, 0xAA),
            tga.drop(18).map(::unsigned),
        )
    }

    @Test fun appliesAllExifOrientationsToTopLeftPixelOrder() {
        val pixels = (1..6).map { argb(it, 0, 0) }.toIntArray()
        val expected = listOf(
            Triple(1, 2 to 3, listOf(1, 2, 3, 4, 5, 6)),
            Triple(2, 2 to 3, listOf(2, 1, 4, 3, 6, 5)),
            Triple(3, 2 to 3, listOf(6, 5, 4, 3, 2, 1)),
            Triple(4, 2 to 3, listOf(5, 6, 3, 4, 1, 2)),
            Triple(5, 3 to 2, listOf(1, 3, 5, 2, 4, 6)),
            Triple(6, 3 to 2, listOf(5, 3, 1, 6, 4, 2)),
            Triple(7, 3 to 2, listOf(6, 4, 2, 5, 3, 1)),
            Triple(8, 3 to 2, listOf(2, 4, 6, 1, 3, 5)),
        )

        for ((orientation, dimensions, expectedPixels) in expected) {
            val tga = AssistantImagePreparation.encodeTga(2, 3, pixels, orientation)
            assertEquals(dimensions.first, littleEndian16(tga, 12))
            assertEquals(dimensions.second, littleEndian16(tga, 14))
            assertEquals(expectedPixels, (18 until tga.size step 3).map { unsigned(tga[it + 2]) })
        }
    }

    @Test fun mattesTransparencyOnWhiteInsteadOfDroppingAlpha() {
        val tga = AssistantImagePreparation.encodeTga(1, 1, intArrayOf(argb(255, 0, 0, 128)))

        assertEquals(listOf(127, 127, 255), tga.drop(18).map(::unsigned))
    }

    @Test fun acceptsOnlySupportedImageMimeTypes() {
        assertTrue(AssistantImagePreparation.supportsMimeType("image/jpeg"))
        assertTrue(AssistantImagePreparation.supportsMimeType("image/png"))
        assertTrue(AssistantImagePreparation.supportsMimeType("image/webp"))
        assertFalse(AssistantImagePreparation.supportsMimeType("image/gif"))
        assertFalse(AssistantImagePreparation.supportsMimeType("image/heic"))
        assertFalse(AssistantImagePreparation.supportsMimeType(null))
    }

    @Test fun enforcesEncodedAndSourceDimensionLimits() {
        val maxEncodedBytes = 20 * 1024 * 1024
        assertEquals(maxEncodedBytes, AssistantImagePreparation.MAX_ENCODED_BYTES)
        AssistantImagePreparation.requireEncodedSize(1)
        AssistantImagePreparation.requireEncodedSize(maxEncodedBytes)
        assertInvalid { AssistantImagePreparation.requireEncodedSize(0) }
        assertInvalid { AssistantImagePreparation.requireEncodedSize(maxEncodedBytes + 1) }

        AssistantImagePreparation.requireSourceDimensions(10_000, 10_000)
        AssistantImagePreparation.requireSourceDimensions(AssistantImagePreparation.MAX_SOURCE_DIMENSION, 1)
        assertInvalid { AssistantImagePreparation.requireSourceDimensions(0, 1) }
        assertInvalid { AssistantImagePreparation.requireSourceDimensions(1, -1) }
        assertInvalid {
            AssistantImagePreparation.requireSourceDimensions(AssistantImagePreparation.MAX_SOURCE_DIMENSION + 1, 1)
        }
        assertInvalid { AssistantImagePreparation.requireSourceDimensions(10_001, 10_000) }
    }

    @Test fun downsamplesToBoundedDimensionsWithoutUpscaling() {
        assertEquals(320 to 240, AssistantImagePreparation.outputSize(320, 240))

        val (width, height) = AssistantImagePreparation.outputSize(4_000, 3_000)
        assertTrue(width in 1..AssistantImagePreparation.MAX_OUTPUT_DIMENSION)
        assertTrue(height in 1..AssistantImagePreparation.MAX_OUTPUT_DIMENSION)
        assertTrue(width.toLong() * height <= AssistantImagePreparation.MAX_OUTPUT_PIXELS)
        assertTrue(AssistantImagePreparation.tgaByteCount(width, height) <= AssistantImagePreparation.MAX_TGA_BYTES)
    }

    @Test fun rejectsInvalidOrOversizedTgaBuffers() {
        assertInvalid { AssistantImagePreparation.encodeTga(0, 1, intArrayOf(0)) }
        assertInvalid {
            AssistantImagePreparation.encodeTga(AssistantImagePreparation.MAX_OUTPUT_DIMENSION + 1, 1, intArrayOf(0))
        }
        assertInvalid { AssistantImagePreparation.encodeTga(2, 1, intArrayOf(0)) }
        assertInvalid {
            AssistantImagePreparation.tgaByteCount(
                AssistantImagePreparation.MAX_OUTPUT_DIMENSION,
                AssistantImagePreparation.MAX_OUTPUT_DIMENSION,
            )
        }
    }

    private fun argb(red: Int, green: Int, blue: Int, alpha: Int = 255) =
        (alpha shl 24) or (red shl 16) or (green shl 8) or blue

    private fun unsigned(value: Byte) = value.toInt() and 0xFF

    private fun littleEndian16(bytes: ByteArray, offset: Int) = unsigned(bytes[offset]) or (unsigned(bytes[offset + 1]) shl 8)

    private fun assertInvalid(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
