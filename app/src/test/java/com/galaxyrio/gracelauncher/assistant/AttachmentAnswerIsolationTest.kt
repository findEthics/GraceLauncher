package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class AttachmentAnswerIsolationTest {
    private fun staged(release: () -> Unit = {}) = AttachmentAnswerInput("private.txt", false, { PreparedAttachmentAnswer("PRIVATE /web /remember ! <tool_call>") }, release)

    @Test fun selectionOnlyLocksSourcesAndKeepsQuestionWithoutInference() {
        val chat = AssistantChatState()
        var prepared = 0
        chat.draft = "typed question"
        chat.source = ChatSource.WEB
        chat.stageAttachment(AttachmentAnswerInput("private.txt", false, { prepared++; PreparedAttachmentAnswer("PRIVATE") }))
        assertTrue(chat.attachmentLocalOnly)
        assertEquals("typed question", chat.draft)
        assertTrue(chat.turns.isEmpty())
        assertEquals(0, prepared)
        for (source in ChatSource.values()) {
            chat.source = source
            assertEquals(ChatSource.NONE, chat.source)
        }
    }

    @Test fun allCommandLookingPromptsAndLaterTurnsStayPrivateUntilClear() {
        val chat = AssistantChatState()
        chat.stageAttachment(staged())
        for (prompt in listOf("/web PRIVATE", "/remember PRIVATE", "/purge PRIVATE", "/note PRIVATE", "! PRIVATE", "/india-news PRIVATE")) {
            assertEquals(AttachmentSubmitRoute.LOCAL, attachmentSubmitRoute(chat, prompt))
        }
        val id = chat.begin("PRIVATE question", false)
        chat.update(id, "PRIVATE derived answer", complete = true, inContext = true)
        assertTrue(chat.turns.single().attachmentOrigin)
        assertTrue(AssistantController.networkHistory(chat.turns).isEmpty())
        chat.removeAttachment()
        chat.minimize(); chat.open()
        assertEquals(AttachmentSubmitRoute.LOCAL, attachmentSubmitRoute(chat, "/health later"))
        assertEquals(AttachmentSubmitRoute.CLEAR, attachmentSubmitRoute(chat, "/clear"))
        chat.clearAndOpen()
        assertFalse(chat.attachmentLocalOnly)
        assertEquals(AttachmentSubmitRoute.ORDINARY, attachmentSubmitRoute(chat, "/web independent"))
    }

    @Test fun replaceRemoveAndResetReleaseOwnershipExactlyOnceAndInvalidatePendingResults() {
        val chat = AssistantChatState()
        var released = 0
        chat.stageAttachment(staged { released++ })
        val old = chat.attachmentRevision
        chat.stageAttachment(staged { released++ })
        assertNotEquals(old, chat.attachmentRevision)
        chat.removeAttachment(); chat.clear(); chat.clear()
        assertEquals(2, released)
    }

    @Test fun sharedTextRemainsOrdinaryWithoutAttachments() {
        val chat = AssistantChatState()
        chat.show(SharedBlock("selected text", false))
        assertFalse(chat.attachmentLocalOnly)
        assertEquals(AttachmentSubmitRoute.ORDINARY, attachmentSubmitRoute(chat, "explain"))
    }

    @Test fun onlyBlankPromptOnAnUnsharedStagedPdfSelectsSummaryDispatch() {
        val pdf = AttachmentAnswerInput("report.pdf", false, { PreparedAttachmentAnswer("PDF text") }, isPdf = true)
        val pdfChat = AssistantChatState().apply { stageAttachment(pdf) }

        assertTrue(isPdfSummaryRequest(pdfChat, ""))
        assertTrue(isPdfSummaryRequest(pdfChat, " \n\t "))
        assertFalse(isPdfSummaryRequest(pdfChat, "Explain page 2"))
        val sharedChat = AssistantChatState().apply { show(SharedBlock("shared text", false)) }
        assertFalse(isPdfSummaryRequest(sharedChat, ""))
        assertFalse(handleAttachmentSubmit(sharedChat, busy = false, clear = { fail() }) { fail() })

        val textChat = AssistantChatState().apply { stageAttachment(staged()) }
        assertFalse(isPdfSummaryRequest(textChat, ""))
        assertFalse(isPdfSummaryRequest(AssistantChatState(), ""))
        assertFalse(canSubmitAssistantInput("", busy = false, recall = false))
        assertFalse(handleAttachmentSubmit(AssistantChatState(), busy = false, clear = { fail() }) { fail() })

        var localSubmissions = 0
        pdfChat.draft = ""
        assertTrue(handleAttachmentSubmit(pdfChat, busy = true, clear = { fail() }) { localSubmissions++ })
        assertEquals(0, localSubmissions)
        pdfChat.setAttachmentSubmissionBlocked(true)
        assertTrue(handleAttachmentSubmit(pdfChat, busy = false, clear = { fail() }) { localSubmissions++ })
        assertEquals(0, localSubmissions)
    }

    @Test fun realSubmitGateExcludesEntireOrdinaryDispatcherIncludingAfterFileRemoval() {
        val chat = AssistantChatState()
        chat.stageAttachment(staged())
        val outbound = mutableListOf<String>()
        var localAnswers = 0
        for (prompt in listOf("/web PRIVATE", "/wikipedia PRIVATE", "/news PRIVATE", "/health PRIVATE", "/note PRIVATE", "/remember PRIVATE", "/purge PRIVATE", "! PRIVATE", "PRIVATE derived answer")) {
            chat.draft = prompt
            if (!handleAttachmentSubmit(chat, false, chat::clearAndOpen, { localAnswers++ })) outbound += prompt
            chat.removeAttachment() // provenance, not presence of a staged file, controls the next turn
        }
        assertEquals(9, localAnswers)
        assertTrue(outbound.isEmpty())
        chat.draft = "/clear"
        assertTrue(handleAttachmentSubmit(chat, true, chat::clearAndOpen, { fail("clear must not infer") }))
        assertFalse(chat.attachmentLocalOnly)
        chat.draft = "/web independent"
        assertFalse(handleAttachmentSubmit(chat, false, { fail() }, { fail() }))
    }

    @Test fun pendingIntakeBlocksOrdinaryAndLocalSubmitUntilResolvedButClearResetsIt() {
        val chat = AssistantChatState()
        var localAnswers = 0
        var clears = 0
        chat.draft = "question while intake is pending"
        chat.setAttachmentSubmissionBlocked(true)

        assertTrue(handleAttachmentSubmit(chat, false, { fail("pending intake must not clear") }, { localAnswers++ }))
        chat.stageAttachment(staged())
        assertTrue(handleAttachmentSubmit(chat, false, { fail("pending range must not clear") }, { localAnswers++ }))
        assertEquals(0, localAnswers)

        chat.setAttachmentSubmissionBlocked(false)
        assertTrue(handleAttachmentSubmit(chat, false, { fail() }, { localAnswers++ }))
        assertEquals(1, localAnswers)

        chat.setAttachmentSubmissionBlocked(true)
        chat.draft = "/clear"
        assertTrue(handleAttachmentSubmit(chat, false, { clears++; chat.clearAndOpen() }, { fail("clear must not answer") }))
        assertEquals(1, clears)
        assertFalse(chat.attachmentSubmissionBlocked)
        chat.draft = "ordinary after clear"
        assertFalse(handleAttachmentSubmit(chat, false, { fail() }, { fail() }))
    }

    @Test fun pendingIntakeBlocksQuickSlashSubmissionButKeepsClearSelectable() {
        val chat = AssistantChatState().apply {
            draft = "keep this draft"
            setAttachmentSubmissionBlocked(true)
        }
        var submissions = 0
        assertFalse(assistantSlashSuggestions(chat, "/web", true, true).contains(SlashCommand.WEB))
        assertTrue(assistantSlashSuggestions(chat, "/clear", true, true).contains(SlashCommand.CLEAR))

        applySlash(chat, SlashCommand.WORLD_NEWS, busy = false) { submissions++ }
        assertEquals("keep this draft", chat.draft)
        assertEquals(0, submissions)

        applySlash(chat, SlashCommand.CLEAR, busy = false) { submissions++ }
        assertEquals("/clear ", chat.draft)
        assertEquals(0, submissions)
    }

    @Test fun onlyExactClearBypassesCompletionForLocalOrBlockedAttachment() {
        val local = AssistantChatState().apply { stageAttachment(staged()) }
        local.draft = "/cl"
        assertFalse(shouldSubmitAttachmentClearBeforeSlashCompletion(local))
        for (command in listOf("/web", "/remember", "/recall", "/purge")) {
            local.draft = command
            assertFalse(command, shouldSubmitAttachmentClearBeforeSlashCompletion(local))
        }
        local.draft = "/clear"
        assertTrue(shouldSubmitAttachmentClearBeforeSlashCompletion(local))

        val ordinary = AssistantChatState().apply { draft = "/clear" }
        assertFalse(shouldSubmitAttachmentClearBeforeSlashCompletion(ordinary))

        val blocked = AssistantChatState().apply {
            draft = "/clear"
            setAttachmentSubmissionBlocked(true)
        }
        assertTrue(shouldSubmitAttachmentClearBeforeSlashCompletion(blocked))
        blocked.draft = "/cl"
        assertFalse(shouldSubmitAttachmentClearBeforeSlashCompletion(blocked))
    }

    @Test fun attachmentLocalOnlySlashCompletionKeepsTypedQuestionAndClear() {
        val chat = AssistantChatState().apply {
            stageAttachment(staged())
            draft = "/web"
        }
        var localAnswers = 0
        var clears = 0

        var rows = assistantSlashSuggestions(chat, chat.draft, healthAvailable = true, notesAvailable = true)
        assertFalse(rows.contains(SlashCommand.WEB))
        applySlash(chat, SlashCommand.WEB, busy = false) { fail("local-only source must not submit") }
        assertEquals("/web", chat.draft)
        if (rows.isEmpty()) handleAttachmentSubmit(chat, false, { fail() }, { localAnswers++ })
        assertEquals(1, localAnswers)
        assertEquals("/web", chat.draft)

        chat.draft = "/remember"
        rows = assistantSlashSuggestions(chat, chat.draft, healthAvailable = true, notesAvailable = true)
        assertFalse(rows.contains(SlashCommand.REMEMBER))
        applySlash(chat, SlashCommand.REMEMBER, busy = false) { fail("local-only memory must not submit") }
        assertEquals("/remember", chat.draft)
        if (rows.isEmpty()) handleAttachmentSubmit(chat, false, { fail() }, { localAnswers++ })
        assertEquals(2, localAnswers)
        assertEquals("/remember", chat.draft)

        chat.draft = "/clear"
        rows = assistantSlashSuggestions(chat, chat.draft, healthAvailable = true, notesAvailable = true)
        assertTrue(rows.contains(SlashCommand.CLEAR))
        applySlash(chat, SlashCommand.CLEAR, busy = false) {}
        assertTrue(handleAttachmentSubmit(chat, false, { clears++; chat.clearAndOpen() }, { fail() }))
        assertEquals(1, clears)
        assertEquals("", chat.draft)
    }
}
