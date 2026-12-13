package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class WebFollowUpTest {
    @Test fun shortFollowUpRetainsPreviousAnswerAndNumberedSources() {
        val chat = AssistantChatState().apply { source = ChatSource.WEB }
        val id = chat.begin("what's the population of Tokyo", false)
        chat.searchDetails(id, listOf(WebSource("Tokyo Population", "https://example.org/tokyo", "evidence")), "")
        chat.update(id, "Tokyo has a large metropolitan population. ".repeat(5), complete = true, inContext = true)
        val inputTokens = estimateTokens("tell me more about the first source")
        val history = chat.context(historyContextTokens(inputTokens, true))
        assertEquals(id, history.single().id)
        assertFalse(chat.contextDropped)
        assertTrue(historyResponse(history.single()).contains("Sources: [1]Tokyo Population"))
        assertTrue(historyResponse(history.single()).contains("(example.org)"))
        val used = usedHistoryTokens(history)
        val webBudget = minOf(MAX_WEB_CONTEXT_TOKENS, CHAT_INPUT_TOKENS - inputTokens - used)
        assertTrue(webBudget >= WEB_CONTEXT_TOKENS)
        assertTrue(inputTokens + used + webBudget <= CHAT_INPUT_TOKENS)
    }

    @Test fun historyBudgetAlwaysReservesWebMinimumAndKeepsOfflineBudget() {
        for (inputTokens in 0..CHAT_INPUT_TOKENS - WEB_CONTEXT_TOKENS) {
            val historyTokens = historyContextTokens(inputTokens, true)
            assertTrue(historyTokens in 0..900)
            assertTrue(inputTokens + historyTokens + WEB_CONTEXT_TOKENS <= CHAT_INPUT_TOKENS)
            assertEquals(CHAT_INPUT_TOKENS - inputTokens, historyContextTokens(inputTokens, false))
        }
    }

    @Test fun tenDisplayedSourcesKeepTheirNumberAndDomainMappingForFollowUps() {
        val chat = AssistantChatState().apply { source = ChatSource.WEB }
        val id = chat.begin("news today", false)
        val sources = List(10) { index -> WebSource("Story $index", "https://source$index.example/story", "evidence") }
        chat.searchDetails(id, sources, "")
        chat.update(id, "A concise answer [1].", complete = true, inContext = true)

        val inputTokens = estimateTokens("tell me more about source [10]")
        val history = chat.context(historyContextTokens(inputTokens, true))
        val turn = history.single()
        val sourceTokens = historySourceTokens(history, turn)
        val replay = historyResponse(turn, sourceTokens)

        assertEquals(480, sourceTokens)
        for (index in sources.indices) {
            assertTrue(replay.contains("[${index + 1}]Story $index (source$index.example)"))
        }
        assertTrue(estimateTokens(replay) <= estimateTokens(turn.response) + sourceTokens)
        assertFalse(chat.contextDropped)
    }
}
