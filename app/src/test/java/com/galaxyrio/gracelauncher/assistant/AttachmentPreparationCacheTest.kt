package com.galaxyrio.gracelauncher.assistant

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AttachmentPreparationCacheTest {
    private fun ready(range: PdfPageRange, text: String) = PdfPreparation.Ready(
        totalPages = 5,
        selected = range,
        pages = (range.first..range.last).map { PdfPageData.OcrText(it, PdfRasterSize(1684, 1178), text) },
    )

    private fun input(range: PdfPageRange, prepare: suspend () -> PreparedAttachmentAnswer) = AttachmentAnswerInput(
        displayName = "private.pdf",
        requiresVision = false,
        prepare = prepare,
        pdfRange = range,
        isPdf = true,
    )

    @Test fun reusesOnlyTheSameAttachmentRangeModelAndRevision() = runBlocking {
        val range = PdfPageRange(2, 2)
        var prepares = 0
        val staged = input(range) { prepares++; PreparedAttachmentAnswer(pdf = ready(range, "anchor")) }
        val cache = PreparedPdfAnswerCache()

        val first = prepareAttachmentAnswer(staged, AssistantModel.Gemma4, 7, cache) { true }
        val followUp = prepareAttachmentAnswer(staged, AssistantModel.Gemma4, 7, cache) { true }

        assertSame(first, followUp)
        assertEquals(1, prepares)
        assertNull(cache.get(staged, AssistantModel.Gemma4, 8))
        assertNull(cache.get(staged, AssistantModel.Gemma4E4B, 7))

        val changedRange = PdfPageRange(3, 3)
        val replacement = input(changedRange) { prepares++; PreparedAttachmentAnswer(pdf = ready(changedRange, "new range")) }
        val changed = prepareAttachmentAnswer(replacement, AssistantModel.Gemma4, 8, cache) { true }

        assertEquals("Page 3:\nnew range", changed.text)
        assertEquals(2, prepares)
    }

    @Test fun failedPageResultsAreNotCached() = runBlocking {
        val range = PdfPageRange(2, 2)
        var prepares = 0
        var dispatches = 0
        val staged = input(range) {
            prepares++
            PreparedAttachmentAnswer(pdf = PdfPreparation.Ready(5, range,
                listOf(PdfPageData.NoTextRecognized(2, PdfRasterSize(1684, 1178)))))
        }
        val cache = PreparedPdfAnswerCache()

        repeat(2) {
            try {
                val prepared = prepareAttachmentAnswer(staged, AssistantModel.Gemma4, 7, cache) { true }
                dispatchAttachmentRequest({ 0 }, "question", prepared, 0) {
                    dispatches++
                    "must not answer"
                }
                fail("unavailable page must fail closed")
            } catch (e: AttachmentProcessingException) {
                assertTrue(e.notice.contains("No text recognized on pages 2"))
            }
        }

        assertEquals(2, prepares)
        assertEquals(0, dispatches)
        assertNull(cache.get(staged, AssistantModel.Gemma4, 7))
    }

    @Test fun staleCompletionAndCancellationCannotPopulateTheCache() = runBlocking {
        val range = PdfPageRange(2, 2)
        val cache = PreparedPdfAnswerCache()
        val staged = input(range) { PreparedAttachmentAnswer(pdf = ready(range, "late result")) }

        try {
            prepareAttachmentAnswer(staged, AssistantModel.Gemma4, 7, cache) { false }
            fail("stale results must be rejected")
        } catch (_: CancellationException) { }
        assertNull(cache.get(staged, AssistantModel.Gemma4, 7))

        val cancelled = input(range) { throw CancellationException("cancelled OCR") }
        try {
            prepareAttachmentAnswer(cancelled, AssistantModel.Gemma4, 8, cache) { true }
            fail("cancelled preparation must propagate")
        } catch (_: CancellationException) { }
        assertNull(cache.get(cancelled, AssistantModel.Gemma4, 8))
    }

    @Test fun incomingAttachmentShareClearsTheCurrentSessionCache() = runBlocking {
        val range = PdfPageRange(2, 2)
        val staged = input(range) { PreparedAttachmentAnswer(pdf = ready(range, "cached private text")) }
        val cache = PreparedPdfAnswerCache()
        prepareAttachmentAnswer(staged, AssistantModel.Gemma4, 7, cache) { true }
        val chat = AssistantChatState().apply { stageAttachment(staged) }

        clearIncomingAttachmentChat(chat, cache)

        assertNull(chat.attachment)
        assertNull(cache.get(staged, AssistantModel.Gemma4, 7))
    }
}
