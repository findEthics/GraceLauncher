package com.galaxyrio.gracelauncher.assistant

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class PdfPreparationTest {
    private fun preparePdfPages(doc: PdfDocumentSource, range: PdfPageRange?) =
        preparePdfPages(doc, range, textTokenBudget = 65_536)

    private class Document(
        override val pageCount: Int = 3,
        private val recognizedText: Map<Int, String> = emptyMap(),
        private val failingPages: Set<Int> = emptySet(),
        private val outputLimitedPages: Set<Int> = emptySet(),
    ) : PdfDocumentSource {
        val opened = mutableListOf<Int>()
        val recognized = mutableListOf<Int>()
        val sizes = mutableListOf<PdfRasterSize>()

        override fun page(number: Int): PdfSourcePage {
            opened += number
            return object : PdfSourcePage {
                override val width = 4000
                override val height = 2800
                override fun recognize(size: PdfRasterSize): String {
                    recognized += number
                    sizes += size
                    if (number in failingPages) throw IOException("hidden page error")
                    if (number in outputLimitedPages) throw BundledPdfOcrOutputLimitException()
                    return recognizedText[number] ?: "page-$number"
                }
                override fun close() = Unit
            }
        }
    }

    @Test fun pdfOnlyRequiresAndroid35BeforeOpeningAnything() {
        for (api in 28..34) assertFalse(pdfPlatformAvailable(api))
        assertTrue(pdfPlatformAvailable(35))
    }

    @Test fun wholeSmallDocumentIsSelectedButLongDocumentNeedsExplicitRange() {
        assertEquals(PdfPageRange(1, 3), (preparePdfPages(Document(), null) as PdfPreparation.Ready).selected)
        assertEquals(PdfProblem.RANGE_REQUIRED, (preparePdfPages(Document(6), null) as PdfPreparation.Failed).problem)
        val result = preparePdfPages(Document(500), PdfPageRange(496, 500)) as PdfPreparation.Ready
        assertEquals((496..500).toList(), result.pages.map { it.number })
        assertEquals(500, result.totalPages)
    }

    @Test fun invalidAndOverCapRangesNeverOpenOrRunOcr() {
        for (range in listOf(PdfPageRange(0, 1), PdfPageRange(2, 1), PdfPageRange(1, 7), PdfPageRange(1, 6))) {
            val doc = Document(6)
            assertTrue(preparePdfPages(doc, range) is PdfPreparation.Failed)
            assertTrue(doc.opened.isEmpty())
            assertTrue(doc.recognized.isEmpty())
        }
        assertEquals(PdfProblem.PAGE_LIMIT, (preparePdfPages(Document(501), PdfPageRange(1, 1)) as PdfPreparation.Failed).problem)
        assertTrue(preparePdfPages(Document(0), null) is PdfPreparation.Failed)
    }

    @Test fun everySelectedPageIsOcredAtTheSingleBoundedResolution() {
        val doc = Document(3, mapOf(1 to "digital page", 2 to "hybrid page", 3 to "scanned page"))
        val result = preparePdfPages(doc, PdfPageRange(1, 3)) as PdfPreparation.Ready

        assertEquals(listOf(1, 2, 3), doc.opened)
        assertEquals(listOf(1, 2, 3), doc.recognized)
        assertEquals(List(3) { PdfRasterSize(1684, 1178) }, doc.sizes)
        assertEquals(listOf("digital page", "hybrid page", "scanned page"),
            result.pages.map { (it as PdfPageData.OcrText).text })
        assertEquals(listOf(1, 2, 3), result.preparedPages)
    }

    @Test fun blankFailedAndOverLimitOcrOutcomesRemainTypedAndPageNumbered() {
        val doc = Document(3,
            recognizedText = mapOf(1 to " \n\t", 2 to "x".repeat(PDF_MAX_PAGE_TEXT_CHARS + 1)),
            failingPages = setOf(3),
        )
        val result = preparePdfPages(doc, null) as PdfPreparation.Ready

        assertEquals(listOf(1, 2, 3), result.pages.map { it.number })
        assertTrue(result.pages[0] is PdfPageData.NoTextRecognized)
        assertTrue(result.pages[1] is PdfPageData.OcrOverLimit)
        assertTrue(result.pages[2] is PdfPageData.OcrFailed)
        assertEquals(emptyList<Int>(), result.preparedPages)
        assertEquals(listOf(1, 2, 3), result.failedPages)
    }

    @Test fun nativeOcrOutputLimitIsNotCollapsedIntoGenericFailure() {
        val result = preparePdfPages(Document(1, outputLimitedPages = setOf(1)), null) as PdfPreparation.Ready
        assertTrue(result.pages.single() is PdfPageData.OcrOverLimit)
        assertEquals(emptyList<Int>(), result.preparedPages)
        assertEquals(listOf(1), result.failedPages)
    }

    @Test fun totalTextBudgetIsCheckedOnlyAfterEverySelectedPageWasOcred() {
        val doc = Document(3, mapOf(1 to "first ".repeat(30), 2 to "second ".repeat(30), 3 to "third ".repeat(30)))
        val result = preparePdfPages(doc, PdfPageRange(1, 3), textTokenBudget = 1) as PdfPreparation.Failed
        assertEquals(PdfProblem.TEXT_BUDGET, result.problem)
        assertEquals(PdfPageRange(1, 3), result.selected)
        assertEquals(listOf(1, 2, 3), doc.recognized)
    }

    @Test fun exactPerPageTextCapIsAcceptedAndOneOverIsNotTruncated() {
        val doc = Document(1, mapOf(1 to "x".repeat(PDF_MAX_PAGE_TEXT_CHARS)))
        assertTrue((preparePdfPages(doc, null) as PdfPreparation.Ready).pages.single() is PdfPageData.OcrText)
        val over = Document(1, mapOf(1 to "x".repeat(PDF_MAX_PAGE_TEXT_CHARS + 1)))
        assertTrue((preparePdfPages(over, null) as PdfPreparation.Ready).pages.single() is PdfPageData.OcrOverLimit)
    }

    @Test fun wireRoundTripPreservesTypedOcrResultsAndRejectsTruncationAndTrailingData() {
        val result = PdfPreparation.Ready(4, PdfPageRange(2, 4), listOf(
            PdfPageData.OcrText(2, PdfRasterSize(1684, 1178), "page two"),
            PdfPageData.NoTextRecognized(3, PdfRasterSize(1684, 1178)),
            PdfPageData.OcrFailed(4, PdfRasterSize(1684, 1178)),
        ))
        val results = listOf(
            result,
            PdfPreparation.Failed(PdfProblem.LOCKED),
            PdfPreparation.Failed(PdfProblem.CORRUPT),
            PdfPreparation.Failed(PdfProblem.OCR_UNAVAILABLE),
        )
        for (expected in results) {
            val out = ByteArrayOutputStream()
            writePdfPreparation(out, expected)
            val bytes = out.toByteArray()
            assertEquals(expected, readPdfPreparation(ByteArrayInputStream(bytes)))
            assertThrows(IOException::class.java) { readPdfPreparation(ByteArrayInputStream(bytes.copyOf(bytes.size - 1))) }
            assertThrows(IOException::class.java) { readPdfPreparation(ByteArrayInputStream(bytes + byteArrayOf(0))) }
        }
    }

    @Test fun wireRejectsInvalidPageKindBlankTextOverflowAndIncompleteCoverage() {
        val valid = PdfPreparation.Ready(1, PdfPageRange(1, 1), listOf(
            PdfPageData.OcrText(1, PdfRasterSize(100, 80), "x"),
        ))
        val bytes = ByteArrayOutputStream().also { writePdfPreparation(it, valid) }.toByteArray()

        assertThrows(IOException::class.java) {
            readPdfPreparation(ByteArrayInputStream(bytes.copyOf().also { ByteBuffer.wrap(it).putInt(24, 99) }))
        }
        assertThrows(IOException::class.java) {
            readPdfPreparation(ByteArrayInputStream(bytes.copyOf().also { it[it.lastIndex] = ' '.code.toByte() }))
        }
        assertThrows(IOException::class.java) {
            readPdfPreparation(ByteArrayInputStream(bytes.copyOf().also { ByteBuffer.wrap(it).putInt(36, PDF_MAX_PAGE_TEXT_CHARS * 4 + 1) }))
        }
        assertThrows(IOException::class.java) {
            writePdfPreparation(ByteArrayOutputStream(), valid.copy(pages = listOf(
                PdfPageData.OcrText(1, PdfRasterSize(100, 80), "x".repeat(PDF_MAX_PAGE_TEXT_CHARS + 1)),
            )))
        }
        assertThrows(IOException::class.java) {
            writePdfPreparation(ByteArrayOutputStream(), valid.copy(pages = emptyList()))
        }
    }

    @Test fun resultWireIsBoundedOnBothWriteAndRead() {
        assertThrows(IOException::class.java) {
            PdfBoundedOutput(ByteArrayOutputStream(), 3).write(byteArrayOf(1, 2, 3, 4))
        }
        val valid = ByteArrayOutputStream().also {
            writePdfPreparation(it, PdfPreparation.Failed(PdfProblem.CORRUPT))
        }.toByteArray()
        assertThrows(IOException::class.java) {
            readPdfPreparation(ByteArrayInputStream(valid + ByteArray(PDF_MAX_RESULT_BYTES.toInt())))
        }
    }

    @Test fun rasterDimensionsUse1684LongEdgeAndRemainWithinPixelCap() {
        assertEquals(PdfRasterSize(100, 50), pdfRasterSize(100, 50))
        assertEquals(PdfRasterSize(1684, 1178), pdfRasterSize(4000, 2800))
        for ((w, h) in listOf(4000 to 4000, Int.MAX_VALUE to 1, 1000 to 10000)) {
            val size = pdfRasterSize(w, h)
            assertTrue(size.width in 1..1684 && size.height in 1..1684)
            assertTrue(size.width.toLong() * size.height <= PDF_MAX_PAGE_PIXELS)
        }
        assertThrows(IOException::class.java) { pdfRasterSize(0, 1) }
    }

    @Test fun modelSliceValidationRejectsNegativeEmptyOverflowAndOutOfFileRanges() {
        assertTrue(validPdfOcrModelSlice(2, 8, 10))
        assertTrue(validPdfOcrModelSlice(10, 1, 11))
        assertFalse(validPdfOcrModelSlice(-1, 1, 10))
        assertFalse(validPdfOcrModelSlice(0, 0, 10))
        assertFalse(validPdfOcrModelSlice(Long.MAX_VALUE, 2, Long.MAX_VALUE))
        assertFalse(validPdfOcrModelSlice(9, 2, 10))
        assertFalse(validPdfOcrModelSlice(0, PDF_MAX_OCR_MODEL_BYTES + 1, PDF_MAX_OCR_MODEL_BYTES + 1))
    }

    @Test fun encryptionMarkersIncludingEscapedNamesAreConservativelyRejected() {
        for (marker in listOf("/Encrypt", "/E#6ecrypt", "/#45#6E#63#72#79#70#74")) {
            for (padding in listOf(0, 8190, 8191, 8192)) {
                assertTrue(pdfHasEncryptionMarker(ByteArrayInputStream((" ".repeat(padding) + marker).toByteArray())))
            }
        }
        assertFalse(pdfHasEncryptionMarker(ByteArrayInputStream("%PDF-1.7\n/Type /Page".toByteArray())))
    }
}
