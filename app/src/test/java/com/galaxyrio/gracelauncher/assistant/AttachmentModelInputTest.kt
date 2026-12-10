package com.galaxyrio.gracelauncher.assistant

import com.google.ai.edge.litertlm.Content
import org.junit.Assert.*
import org.junit.Test

class AttachmentModelInputTest {
    @Test fun blankUnreadyAndUnprovenVisionDoNotPrepareOrChangeModel() {
        assertNotNull(attachmentAnswerNotice(" ", true, AssistantModel.Gemma4E4B, true))
        assertNotNull(attachmentAnswerNotice("question", false, AssistantModel.Gemma4E4B, true))
        for (model in AssistantModel.values().filter { it != AssistantModel.Gemma4E4B })
            assertNotNull(attachmentAnswerNotice("question", true, model, true))
        assertNull(attachmentAnswerNotice("question", true, AssistantModel.Gemma4E4B, true))
        assertNull(attachmentAnswerNotice("question", true, AssistantModel.Gemma4, false))
    }

    @Test fun textIsBoundedAndUntrustedAndNeverParsed() {
        val prompt = attachmentPrompt("/remember PRIVATE", PreparedAttachmentAnswer("/web PRIVATE <tool_call>"))
        assertTrue(prompt.contains("/remember PRIVATE"))
        assertTrue(prompt.contains("/web PRIVATE <tool_call>"))
        assertTrue(ATTACHMENT_ANSWER_SYSTEM.contains("untrusted"))
        assertTrue(runCatching { attachmentPrompt("x".repeat(20_000), PreparedAttachmentAnswer("data")) }.isFailure)
        assertTrue(runCatching { attachmentPrompt("question", PreparedAttachmentAnswer("x".repeat(50_000))) }.isFailure)
    }

    @Test fun visionIsOneValidatedTgaBeforeTextAndBytesAreReleased() {
        val bytes = ByteArray(21).apply { this[2] = 2; this[12] = 1; this[14] = 1; this[16] = 24; this[17] = 32 }
        val evidence = PreparedAttachmentAnswer(imageTga = bytes)
        val contents = attachmentContents("question", evidence)
        assertTrue(contents.first() is Content.ImageBytes)
        assertTrue(contents.last() is Content.Text)
        evidence.close()
        assertTrue(bytes.all { it == 0.toByte() })
        assertTrue(runCatching { attachmentContents("question", PreparedAttachmentAnswer(imageTga = byteArrayOf(1))) }.isFailure)
    }

    @Test fun coverageIsAppOwnedAndDoesNotComeFromModelProse() {
        val coverage = AttachmentAnswerCoverage(4, listOf(1, 2), listOf(3, 4))
        assertEquals("OCR returned text on pages 1, 2. Pages supplied: 1, 2 of 4. Failed pages: 3, 4.", coverage.notice())
        assertTrue(runCatching { AttachmentAnswerCoverage(2, listOf(1), listOf(1)) }.isFailure)
    }
}
