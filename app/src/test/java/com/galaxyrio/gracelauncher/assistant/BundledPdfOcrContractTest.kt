package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BundledPdfOcrContractTest {
    @Test fun acceptsExactModelWindowAtAnUnalignedAssetOffset() {
        val offset = 4096L + 37L

        validateBundledPdfOcrModelRange(
            offset = offset,
            length = BUNDLED_PDF_OCR_MODEL_BYTES,
            fileSize = offset + BUNDLED_PDF_OCR_MODEL_BYTES,
        )
    }

    @Test fun rejectsInvalidModelLengthsAndNegativeOffsets() {
        assertThrows(IllegalArgumentException::class.java) {
            validateBundledPdfOcrModelRange(-1L, BUNDLED_PDF_OCR_MODEL_BYTES, Long.MAX_VALUE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateBundledPdfOcrModelRange(0L, BUNDLED_PDF_OCR_MODEL_BYTES - 1L, Long.MAX_VALUE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateBundledPdfOcrModelRange(0L, BUNDLED_PDF_OCR_MODEL_BYTES, BUNDLED_PDF_OCR_MODEL_BYTES - 1L)
        }
    }

    @Test fun rejectsModelWindowsPastTheBackingFileWithoutOverflow() {
        assertThrows(IllegalArgumentException::class.java) {
            validateBundledPdfOcrModelRange(1L, BUNDLED_PDF_OCR_MODEL_BYTES, BUNDLED_PDF_OCR_MODEL_BYTES)
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateBundledPdfOcrModelRange(Long.MAX_VALUE - 10L, BUNDLED_PDF_OCR_MODEL_BYTES, Long.MAX_VALUE)
        }
    }

    @Test fun decodesBoundedUtf8WithoutChangingUnicode() {
        val text = "café — 東京"

        assertEquals(text, decodeBundledPdfOcrText(text.toByteArray(Charsets.UTF_8)))
        val maxText = "x".repeat(PDF_MAX_PAGE_TEXT_CHARS)
        assertEquals(maxText, decodeBundledPdfOcrText(maxText.toByteArray(Charsets.UTF_8)))
    }

    @Test fun rejectsOversizedOcrOutputRatherThanTruncatingIt() {
        assertThrows(BundledPdfOcrOutputLimitException::class.java) {
            decodeBundledPdfOcrText("x".repeat(PDF_MAX_PAGE_TEXT_CHARS + 1).toByteArray(Charsets.UTF_8))
        }
        assertThrows(BundledPdfOcrOutputLimitException::class.java) {
            decodeBundledPdfOcrText(ByteArray(BUNDLED_PDF_OCR_MAX_OUTPUT_BYTES + 1))
        }
    }
}
