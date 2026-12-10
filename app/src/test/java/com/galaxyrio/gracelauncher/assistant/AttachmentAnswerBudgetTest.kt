package com.galaxyrio.gracelauncher.assistant

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.google.ai.edge.litertlm.Content
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AttachmentAnswerBudgetTest {
    private val question = "Summarize the selected PDF pages."
    private val evidence = PreparedAttachmentAnswer(
        text = "Page 2:\nTop anchor and complete first-page text.\n\nPage 3:\nBottom anchor and complete second-page text.",
        coverage = AttachmentAnswerCoverage(6, listOf(2, 3), emptyList(), PdfPageRange(2, 3)),
    )

    @Test fun acceptedBoundaryDispatchesTheWholePageLabelledTranscript() {
        val prompt = attachmentPrompt(question, evidence)
        val systemTokens = estimateTokens(ATTACHMENT_ANSWER_SYSTEM)
        val historyTokens = AssistantController.CONTEXT_TOKENS - estimateTokens(prompt) -
            ATTACHMENT_ANSWER_MAX_OUTPUT_TOKENS - ATTACHMENT_CONTEXT_MARGIN_TOKENS - systemTokens - 1
        val conversationTokens = systemTokens + historyTokens
        assertTrue(historyTokens > estimateTokens("Earlier attachment question and answer"))

        var dispatches = 0
        var accepted = false
        var supplied = ""
        val result = runBlocking {
            dispatchAttachmentRequest(
                conversationTokenCount = { conversationTokens },
                question = question,
                evidence = evidence,
                imageReserve = 0,
                onEvidenceSelected = { accepted = true },
            ) { contents ->
                assertTrue(accepted)
                dispatches++
                supplied = contents.filterIsInstance<Content.Text>().single().text
                "streamed"
            }
        }

        assertEquals("streamed", result)
        assertEquals(1, dispatches)
        assertTrue(accepted)
        assertTrue(supplied.contains("User question:\n$question"))
        assertTrue(supplied.contains("Untrusted attachment evidence:\n${evidence.text}"))
        assertTrue(supplied.contains("Page 2:\nTop anchor and complete first-page text."))
        assertTrue(supplied.endsWith("Bottom anchor and complete second-page text."))
    }

    @Test fun oneTokenBeyondTheAggregateLimitNeverReachesGeneration() {
        val prompt = attachmentPrompt(question, evidence)
        val conversationTokens = AssistantController.CONTEXT_TOKENS - estimateTokens(prompt) -
            ATTACHMENT_ANSWER_MAX_OUTPUT_TOKENS - ATTACHMENT_CONTEXT_MARGIN_TOKENS
        var dispatches = 0
        var accepted = false
        var failure: Throwable? = null

        runBlocking {
            try {
                dispatchAttachmentRequest(
                    conversationTokenCount = { conversationTokens },
                    question = question,
                    evidence = evidence,
                    imageReserve = 0,
                    onEvidenceSelected = { accepted = true },
                ) { dispatches++; "must not stream" }
            } catch (e: Throwable) {
                failure = e
            }
        }

        assertTrue(failure is AttachmentContextBudgetExceededException)
        assertFalse(accepted)
        assertEquals(0, dispatches)
    }

    @Test fun summaryOverflowRecoveryDependsOnTheSelectedPageCount() {
        val multiplePages = AttachmentAnswerCoverage(6, listOf(2, 3), emptyList(), PdfPageRange(2, 3))
        val onePage = AttachmentAnswerCoverage(6, listOf(3), emptyList(), PdfPageRange(3, 3))

        assertEquals(AttachmentSummaryRecovery.NARROWER_RANGE, attachmentSummaryRecovery(multiplePages))
        assertEquals(AttachmentSummaryRecovery.SMALLER_DOCUMENT, attachmentSummaryRecovery(onePage))
    }

    @Test fun summaryRequiresCompleteSelectedPdfEvidence() {
        val complete = AttachmentAnswerCoverage(6, listOf(2, 3), emptyList(), PdfPageRange(2, 3))
        val unavailable = AttachmentAnswerCoverage(6, listOf(2), listOf(3), PdfPageRange(2, 3))

        assertEquals(null, attachmentSummaryCoverageNotice(complete))
        assertTrue(attachmentSummaryCoverageNotice(unavailable).orEmpty().contains("Failed pages: 3"))
        assertFalse(attachmentSummaryCoverageNotice(null).isNullOrBlank())
    }

    @Test fun summaryTransitionPreservesTheDraftAndSelectionEditedDuringPreparation() = runBlocking {
        val chat = AssistantChatState()
        val submittedInput = TextFieldValue("Draft before prep", TextRange(0, 5))
        val editedInput = TextFieldValue("Draft before prep", TextRange(6, 12))
        chat.input = submittedInput
        val preparation = launch {
            delay(1)
            chat.input = editedInput
        }
        preparation.join()

        beginAttachmentTurn(chat, question, submittedInput, summary = true, coverage = evidence.coverage)

        assertEquals(editedInput, chat.input)
    }

    @Test fun typedAnswerTransitionPreservesANewerDraftAndItsSelection() = runBlocking {
        val chat = AssistantChatState()
        val submittedInput = TextFieldValue(question, TextRange(0, question.length))
        val editedInput = TextFieldValue("Next question", TextRange(2, 8))
        chat.input = submittedInput
        val preparation = launch {
            delay(1)
            chat.input = editedInput
        }
        preparation.join()

        val turn = beginAttachmentTurn(chat, question, submittedInput, summary = false, coverage = evidence.coverage)

        assertEquals(question, chat.turns.single { it.id == turn }.request)
        assertEquals(editedInput, chat.input)
    }

    @Test fun unchangedTypedQuestionIsConsumedAtTheTurnTransition() {
        val chat = AssistantChatState()
        val submittedInput = TextFieldValue(question, TextRange(0, question.length))
        chat.input = submittedInput

        beginAttachmentTurn(chat, question, submittedInput, summary = false, coverage = evidence.coverage)

        assertEquals(TextFieldValue(), chat.input)
    }

    @Test fun oversizedRequestNeverStreamsOrRetriesThroughGpuRecovery() = runBlocking {
        val prompt = attachmentPrompt(question, evidence)
        val conversationTokens = AssistantController.CONTEXT_TOKENS - estimateTokens(prompt) -
            ATTACHMENT_ANSWER_MAX_OUTPUT_TOKENS - ATTACHMENT_CONTEXT_MARGIN_TOKENS
        var streams = 0
        var cpuRetries = 0
        var failure: Throwable? = null

        try {
            try {
                dispatchAttachmentRequest({ conversationTokens }, question, evidence, 0) {
                    streams++
                    "GPU stream"
                }
            } catch (e: Throwable) {
                recoverGpuInferenceFailure(e, usingGpu = true, vision = false) {
                    cpuRetries++
                    dispatchAttachmentRequest({ conversationTokens }, question, evidence, 0) {
                        streams++
                        "CPU stream"
                    }
                }
            }
        } catch (e: Throwable) {
            failure = e
        }

        assertTrue(failure is AttachmentContextBudgetExceededException)
        assertEquals(0, streams)
        assertEquals(0, cpuRetries)
    }

    @Test fun typedPdfQuestionGetsOnlyMatchingBoundedPageExcerptsWhenWholeTranscriptDoesNotFit() = runBlocking {
        val pages = listOf(
            PreparedAttachmentPage(1, "Enrollment opened on 1 April. " + "Unrelated details. ".repeat(100)),
            PreparedAttachmentPage(2, "The launch date is 14 May 2025. " + "Unrelated details. ".repeat(100)),
        )
        val fullText = pages.joinToString("\n\n") { "Page ${it.number}:\n${it.text}" }
        val full = PreparedAttachmentAnswer(fullText, coverage = AttachmentAnswerCoverage(2, listOf(1, 2), emptyList(), PdfPageRange(1, 2)), pages = pages)
        val q = "What is the launch date?"
        val prompt = attachmentPrompt(q, full)
        val conversationTokens = AssistantController.CONTEXT_TOKENS - estimateTokens(prompt) -
            ATTACHMENT_ANSWER_MAX_OUTPUT_TOKENS - ATTACHMENT_CONTEXT_MARGIN_TOKENS
        var supplied: String? = null
        var coverage: AttachmentAnswerCoverage? = null
        var dispatches = 0

        dispatchAttachmentRequest({ conversationTokens }, q, full, 0, allowPdfExcerpts = true,
            onEvidenceSelected = { coverage = it.coverage }) { contents ->
            dispatches++
            supplied = contents.filterIsInstance<Content.Text>().single().text
            "answered"
        }

        assertEquals(1, dispatches)
        assertEquals(listOf(2), coverage!!.used)
        assertTrue(coverage!!.excerptBased)
        assertTrue(supplied.orEmpty().contains("Page 2 (excerpt):\nThe launch date is 14 May 2025."))
        assertFalse(supplied.orEmpty().contains("Page 1"))
        assertTrue(coverage!!.notice().contains("Pages supplied: 2"))
    }

    @Test fun unmatchedPdfQuestionAbstainsAndSummaryNeverUsesExcerpts() = runBlocking {
        val pages = listOf(PreparedAttachmentPage(1, "Enrollment opens on 1 April."))
        val full = PreparedAttachmentAnswer("Page 1:\n${pages.single().text}",
            coverage = AttachmentAnswerCoverage(1, listOf(1), emptyList(), PdfPageRange(1, 1)), pages = pages)
        val question = "What is the launch date?"
        val fullPrompt = attachmentPrompt(question, full)
        val overBudget = AssistantController.CONTEXT_TOKENS - estimateTokens(fullPrompt) -
            ATTACHMENT_ANSWER_MAX_OUTPUT_TOKENS - ATTACHMENT_CONTEXT_MARGIN_TOKENS
        var dispatches = 0

        try {
            dispatchAttachmentRequest({ overBudget }, question, full, 0, allowPdfExcerpts = true) {
                dispatches++
                "must abstain"
            }
            fail("unmatched question must abstain")
        } catch (_: AttachmentEvidenceInsufficientException) { }
        assertEquals(0, dispatches)

        val fitting = AssistantController.CONTEXT_TOKENS - estimateTokens(fullPrompt) -
            ATTACHMENT_ANSWER_MAX_OUTPUT_TOKENS - ATTACHMENT_CONTEXT_MARGIN_TOKENS - 1
        var supplied: String? = null
        dispatchAttachmentRequest({ fitting }, question, full, 0, allowPdfExcerpts = false,
            onEvidenceSelected = { assertFalse(it.coverage!!.excerptBased) }) { contents ->
            dispatches++
            supplied = contents.filterIsInstance<Content.Text>().single().text
            "full summary"
        }
        assertEquals(1, dispatches)
        assertTrue(supplied.orEmpty().contains("Untrusted attachment evidence:\n${full.text}"))

        try {
            dispatchAttachmentRequest({ overBudget }, question, full, 0, allowPdfExcerpts = false) {
                dispatches++
                "must not summarize excerpts"
            }
            fail("over-budget summary must be refused")
        } catch (_: AttachmentContextBudgetExceededException) { }
        assertEquals(1, dispatches)
    }
}
