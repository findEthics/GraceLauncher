package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

/** Memory-derived answers, and Notes turns, must never feed a network-tool (Web/Wikipedia) pass. */
class NetworkHistoryTest {
    private fun turn(id: Long, source: ChatSource = ChatSource.NONE) = ChatTurn(id, "q$id", false, "a$id", complete = true, inContext = true, source = source)

    @Test fun markedMemoryTurnIsDroppedFromNetworkHistoryOthersKept() {
        val chat = AssistantChatState()
        val first = chat.begin("Where do I live?", false)
        chat.markMemoryUsed(first)
        chat.update(first, "You live at 12 Elm Street", complete = true, inContext = true)
        val second = chat.begin("What is 2+2?", false)
        chat.update(second, "4", complete = true, inContext = true)
        val history = AssistantController.networkHistory(chat.context(10_000))
        assertEquals(listOf(second), history.map { it.id })
    }

    @Test fun notesTurnsStillExcluded() =
        assertEquals(listOf(1L, 3L), AssistantController.networkHistory(listOf(turn(1), turn(2, ChatSource.NOTES), turn(3))).map { it.id })

    @Test fun clearForgetsMarks() {
        val chat = AssistantChatState()
        val id = chat.begin("q", false); chat.markMemoryUsed(id); chat.clear()
        val next = chat.begin("q", false)
        chat.update(next, "a", complete = true, inContext = true)
        assertFalse(chat.turns.single().usedMemory)
    }
}
