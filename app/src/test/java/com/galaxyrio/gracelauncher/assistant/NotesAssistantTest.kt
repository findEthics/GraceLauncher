package com.galaxyrio.gracelauncher.assistant

import com.galaxyrio.gracelauncher.platform.SelectedNote
import org.junit.Assert.*
import org.junit.Test

class NotesAssistantTest {
    @Test fun listedTitlesFormatEmptyAndTrimWithoutBodies() {
        assertEquals("No notes found.", listedNotes(emptyList()).text)
        val read = listedNotes((1L..10L).map { SelectedNote(it, "Trip $it") })
        assertEquals(5, read.listed)
        assertEquals((1..5).map { "Trip $it" }, read.titles)
        assertTrue(read.text.startsWith("Notes (5 most recent titles):"))
        assertTrue(read.text.contains("Titles only; call search_notes"))
        assertTrue(read.text.contains("1. \"Trip 1\""))
        assertFalse(read.text.contains("Trip 6"))
        val bounded = boundedNotesEvidence(read.text, 40)
        assertTrue(estimateTokens(bounded) <= 40)
        assertTrue(bounded.endsWith("…"))
    }
    @Test fun availabilityOnlyResetsTheMissingNotesSource() {
        val chat = AssistantChatState()
        chat.source = ChatSource.NOTES
        chat.notesAvailability(true)
        assertEquals(ChatSource.NOTES, chat.source)
        chat.notesAvailability(false)
        assertEquals(ChatSource.NONE, chat.source)
        chat.source = ChatSource.HEALTH
        chat.notesAvailability(false)
        assertEquals(ChatSource.HEALTH, chat.source)
    }
    @Test fun slashAvailabilityAndExactNotePrecedence() {
        assertTrue(slashSuggestions("/notes-read", false, false).isEmpty())
        assertEquals(listOf(SlashCommand.NOTES), slashSuggestions("/notes-read", false, true))
        assertEquals(SlashCommand.NOTE, slashSuggestions("/note", false, true).first())
        assertEquals(ChatSource.NOTES to "question", parseSourcePrefix("/notes-read question", false, true))
        assertNull(parseSourcePrefix("/notes-read question", false, false))
        assertNull(parseSourcePrefix("/notes question", false, true))
        assertNull(parseSourcePrefix("/note text", false, true))
        assertEquals(NotesSlash(false, "x"), parseNotesSlash("/note x"))
        assertEquals(NotesSlash(true, "x"), parseNotesSlash("/todo x"))
        assertEquals(NotesSlash(false, ""), parseNotesSlash("/note"))
        assertNull(parseNotesSlash("/notes"))
    }
    @Test fun keywordGateMatchesEnglishWordsAndGermanCompounds() {
        for (term in listOf("to-do", "todo", "to do", "todos", "to-dos", "task", "tasks", "list", "note", "notes",
            "aufgabe", "aufgaben", "notiz", "notizen", "liste", "Einkaufsliste", "listen", "Tagesaufgaben")) {
            assertTrue(term, notesKeywordMatch("About $term?"))
            assertTrue(term.uppercase(), notesKeywordMatch(term.uppercase(java.util.Locale.ROOT)))
        }
        for (text in listOf("notebook", "noteworthy", "taskbar", "playlist", "énotesé", "tell me a joke", ""))
            assertFalse(text, notesKeywordMatch(text))
    }
    @Test fun spacedPluralTodosReachNotesWithoutMatchingUnrelatedWords() {
        for (text in listOf("what are my to dos", "my To-Dos", "todos", "to do list")) {
            assertTrue(text, notesKeywordMatch(text))
            assertEquals(text, ChatSource.NOTES, notesTurnSource(ChatSource.NONE, true, text, null))
        }
        assertFalse(notesKeywordMatch("tomato dose"))
    }
    @Test fun routingOnlyOffersNotesForAvailableKeywordNoneTurns() {
        assertEquals(ChatSource.NOTES, notesTurnSource(ChatSource.NONE, true, "my to do list?", null))
        assertEquals(ChatSource.NOTES, notesTurnSource(ChatSource.NONE, true, "and the second one?", "my tasks"))
        assertEquals(ChatSource.NONE, notesTurnSource(ChatSource.NONE, true, "joke", "hello"))
        assertEquals(ChatSource.NONE, notesTurnSource(ChatSource.NONE, false, "my tasks", "notes"))
        for (source in listOf(ChatSource.WEB, ChatSource.WIKIPEDIA, ChatSource.HEALTH, ChatSource.NOTES))
            assertEquals(source, notesTurnSource(source, true, "my notes", "tasks"))
    }
    @Test fun routedTurnKeepsNotesAttributionWithoutSelectingTheChip() {
        val chat = AssistantChatState().apply { source = ChatSource.NONE }
        chat.begin("my tasks", false, source = notesTurnSource(chat.source, true, "my tasks", null))
        assertEquals(ChatSource.NONE, chat.source)
        assertEquals(ChatSource.NOTES, chat.turns.last().source)
        chat.begin("and the second one?", false,
            source = notesTurnSource(chat.source, true, "and the second one?", chat.turns.last().request))
        assertEquals(ChatSource.NOTES, chat.turns.last().source)
        chat.begin("hello", false, source = notesTurnSource(chat.source, true, "hello", chat.turns.last().request))
        assertEquals(ChatSource.NONE, chat.turns.last().source)
        assertEquals(ChatSource.NONE, chat.source)
    }
    @Test fun toolValidationIsExactAndBounded() {
        assertTrue(validateNotesCall("list_tasks", mapOf("include_completed" to false)))
        assertTrue(validateNotesCall("search_notes", mapOf("query" to " trip ")))
        assertTrue(validateNotesCall("add_todo", mapOf("text" to "milk")))
        assertTrue(validateNotesCall("add_note", mapOf("text" to "milk")))
        assertTrue(validateNotesCall("add_note", mapOf("text" to "milk", "append_to_title" to "")))
        for ((name, args) in listOf("insert_task" to mapOf("text" to "x"),
            "list_tasks" to mapOf("include_completed" to "true"), "search_notes" to mapOf("query" to " "),
            "search_notes" to mapOf("query" to "x".repeat(201)), "add_todo" to mapOf("text" to "x".repeat(1001)),
            "add_todo" to mapOf("text" to "x", "extra" to "x"), "add_note" to mapOf("text" to "x", "append_to_title" to 1)))
            assertFalse(name, validateNotesCall(name, args))
    }
    @Test fun appendPrefersExactThenFirstAndHandlesEmpty() {
        val notes = listOf(SelectedNote(1, "Trip plan"), SelectedNote(2, "TRIP"))
        assertEquals(notes[1], notesAppendTarget("trip", notes))
        assertEquals(notes[0], notesAppendTarget("unknown", notes))
        assertNull(notesAppendTarget("trip", emptyList()))
    }
    @Test fun doubleAddAndTerminalStatesCannotWriteAgain() {
        val p = NotesProposal(1, true, "milk")
        val adding = requireNotNull(p.start())
        assertEquals(NotesProposal.State.ADDING, adding.state)
        assertNull(adding.start())
        assertNull(p.copy(state = NotesProposal.State.ADDED).start())
        assertNull(p.copy(state = NotesProposal.State.DISMISSED).start())
        assertNull(p.copy(text = " ").start())
        assertNull(p.copy(text = "x".repeat(1001)).start())
        assertNotNull(p.copy(state = NotesProposal.State.FAILED).start())
    }
    @Test fun evidenceKeepsWholeLinesThenMarksTruncation() {
        val text = "To-dos:\n- [ ] milk\n- [x] " + "x".repeat(1000)
        assertEquals(text, boundedNotesEvidence(text, 2000))
        val bounded = boundedNotesEvidence(text, 30)
        assertTrue(bounded.startsWith("To-dos:\n- [ ] milk"))
        assertTrue(bounded.endsWith("…"))
        assertTrue(estimateTokens(bounded) <= 30)
    }
    @Test fun historyLabelsEarlierDataAndBoundsOldTurnsAndProposalStates() {
        val old = ChatTurn(1, "list", false, "milk", complete = true, inContext = true, source = ChatSource.NOTES,
            notesData = NotesData(true, 1, evidence = "milk ".repeat(500)),
            notesProposals = listOf(NotesProposal(1, true, "call mom")))
        val latest = old.copy(id = 2)
        assertEquals(48, AssistantController.historySourceTokens(listOf(old, latest), old))
        val budget = AssistantController.historySourceTokens(listOf(old, latest), latest)
        assertTrue(budget > 48 && budget <= 480)
        val history = AssistantController.historyResponse(old, 120)
        assertTrue(history.contains("Earlier Notes data — may be outdated"))
        assertTrue(history.contains("proposed, not added"))
        assertTrue(estimateTokens(history.removePrefix("milk\n")) <= 120)
        val added = old.copy(notesProposals = old.notesProposals.map { it.copy(state = NotesProposal.State.ADDED) })
        assertTrue(AssistantController.historyResponse(added, 120).contains("added"))
    }
}
