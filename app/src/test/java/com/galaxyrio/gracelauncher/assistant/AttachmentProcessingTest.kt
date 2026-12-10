package com.galaxyrio.gracelauncher.assistant

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class AttachmentProcessingTest {
    @Test fun stagedBinDocumentsUseValidatedKindNotProviderNameOrExtension() {
        val file = Files.createTempFile("staged-", ".bin").toFile()
        try {
            file.writeText("local document")
            assertEquals("local document", AttachmentDocumentText.prepare(file, AttachmentKind.TXT).text)
            assertEquals("local document", AttachmentDocumentText.prepare(file, AttachmentKind.MARKDOWN).text)
        } finally { file.delete() }
    }

    private fun pdf(vararg pages: PdfPageData) = PdfPreparation.Ready(12, PdfPageRange(3, 2 + pages.size), pages.toList())
    private fun text(number: Int, value: String) = PdfPageData.OcrText(number, PdfRasterSize(1684, 1178), value)

    @Test fun canonicalTranscriptKeepsPageNumbersAndCoverage() = runBlocking {
        val result = preparePdfAnswer(pdf(text(3, "alpha"), text(4, "beta")))
        assertEquals("Page 3:\nalpha\n\nPage 4:\nbeta", result.text)
        assertEquals(listOf(3, 4), result.coverage!!.used)
        assertTrue(result.coverage!!.notice().contains("Selected pages: 3–4 of 12"))
    }

    @Test fun noTextFailedAndOverLimitPagesRejectTheWholeRangeWithDistinctNotices() = runBlocking {
        val range = PdfPageRange(3, 5)
        val noText = rejection { preparePdfAnswer(PdfPreparation.Ready(12, range, listOf(
            text(3, "covered"), PdfPageData.NoTextRecognized(4, PdfRasterSize(1684, 1178)), text(5, "more"),
        ))) }
        assertTrue(noText.contains("No text recognized"))
        assertTrue(noText.contains("No answer generated"))

        val failed = rejection { preparePdfAnswer(PdfPreparation.Ready(12, range, listOf(
            text(3, "covered"), PdfPageData.OcrFailed(4, PdfRasterSize(1684, 1178)), text(5, "more"),
        ))) }
        assertTrue(failed.contains("OCR failed"))
        assertTrue(failed.contains("Failed pages: 4"))

        val overLimit = rejection { preparePdfAnswer(PdfPreparation.Ready(12, PdfPageRange(3, 3), listOf(
            PdfPageData.OcrOverLimit(3, PdfRasterSize(1684, 1178)),
        ))) }
        assertTrue(overLimit.contains("OCR output exceeded"))
    }

    @Test fun failedPreflightAndOversizedTranscriptNeverBecomePartialAnswers() = runBlocking {
        val range = rejection { preparePdfAnswer(PdfPreparation.Failed(PdfProblem.RANGE_REQUIRED, 12)) }
        assertTrue(range.contains("12")); assertTrue(range.contains("five"))
        val sdk = rejection { preparePdfAnswer(PdfPreparation.Failed(PdfProblem.ANDROID_15_REQUIRED)) }
        assertTrue(sdk.contains("Android 15"))

        val budget = rejection { preparePdfAnswer(pdf(text(3, "x".repeat(5_500)))) }
        assertTrue(budget.contains("budget"))
        assertTrue(budget.contains("No answer generated"))
    }

    @Test fun lockedAndUnavailableOcrFailuresGiveSafeNextActions() = runBlocking {
        val locked = rejection { preparePdfAnswer(PdfPreparation.Failed(PdfProblem.LOCKED)) }
        assertTrue(locked.contains("Encrypted PDFs are unsupported"))
        val unavailable = rejection { preparePdfAnswer(PdfPreparation.Failed(PdfProblem.OCR_UNAVAILABLE)) }
        assertTrue(unavailable.contains("Bundled PDF OCR"))
    }

    @Test fun cancellationPropagatesBeforeACompleteTranscriptCanBeReturned() = runBlocking {
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Job().also { it.cancel() }) {
                preparePdfAnswer(pdf(text(3, "complete")))
            }
            fail("must cancel")
        } catch (_: CancellationException) { }
    }

    @Test fun missingOrReorderedPageEntriesAreNotReportedAsCovered() = runBlocking {
        val invalid = PdfPreparation.Ready(12, PdfPageRange(3, 4), listOf(text(3, "only one")))
        rejection { preparePdfAnswer(invalid) }
        val reordered = PdfPreparation.Ready(12, PdfPageRange(3, 4), listOf(text(4, "four"), text(3, "three")))
        rejection { preparePdfAnswer(reordered) }
        Unit
    }

    private suspend fun rejection(block: suspend () -> PreparedAttachmentAnswer): String {
        try { block(); fail("must reject") } catch (e: AttachmentProcessingException) { return e.notice }
        error("unreachable")
    }
}
