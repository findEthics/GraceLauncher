package com.galaxyrio.gracelauncher.assistant

import com.google.ai.edge.litertlm.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NotesTurnTest {
    @Test fun listedCardTitlesComeFirstInProviderOrderRegardlessOfReplyOrCallOrder() = runBlocking {
        for (listFirst in listOf(true, false)) {
            var passes = 0; var data = NotesData(); var answer = ""
            val listed = (1L..10L).map { com.galaxyrio.gracelauncher.platform.SelectedNote(it, "Title $it") }
            runNotesTurn("my notes", emptyList(), 1800, "", pass = { spec ->
                assertTrue(spec.system.contains("When list_notes returns titles, list them in your answer."))
                when (++passes) {
                    1 -> call(if (listFirst) "list_notes" else "search_notes", if (listFirst) emptyMap() else mapOf("query" to "other"))
                    2 -> call(if (listFirst) "search_notes" else "list_notes", if (listFirst) mapOf("query" to "other") else emptyMap())
                    else -> Message.model("Here are your notes.")
                }
            }, read = {
                if (it.name == "list_notes") listedNotes(listed)
                else NotesRead("Search", titles = listOf("Other 1", "Title 2", "Other 2"))
            }, propose = { _, _ -> error("No write") }, details = { d, _, _ -> data = d }, response = { answer = it })
            assertEquals(5, data.listed)
            assertEquals((1..5).map { "Title $it" } + "Other 1", data.titles)
            assertTrue(data.titles.size <= 8)
            assertFalse(data.titles.any { answer.contains(it) })
        }
    }
    @Test fun listNotesValidatesNoArgumentsAndRecoversEnvelope() {
        assertTrue(validateNotesCall("list_notes", emptyMap()))
        assertFalse(validateNotesCall("list_notes", mapOf("query" to "")))
        assertNotNull(recoveredNotesCall("<|tool_call>call:list_notes>{}"))
        assertNull(recoveredNotesCall("<|tool_call>call:list_notes>{\"extra\":1}"))
        assertNotNull(NotesTools::class.java.declaredMethods.singleOrNull { it.name == "list_notes" && it.parameterCount == 0 })
    }
    @Test fun listThenSearchConsumesBothRetrievalsAndCarriesTitlesIntoCardAndHistory() = runBlocking {
        var passes = 0; val reads = mutableListOf<String>(); var data = NotesData()
        runNotesTurn("my notes", emptyList(), 1800, "", pass = {
            when (++passes) {
                1 -> call("list_notes", emptyMap())
                2, 3 -> call("search_notes", mapOf("query" to "Trip"))
                else -> Message.model("Trip plan")
            }
        }, read = {
            reads += it.name
            NotesRead("Notes titles: Trip plan", titles = listOf("Trip plan"))
        }, propose = { _, _ -> error("No write") }, details = { d, _, _ -> data = d }, response = {})
        assertEquals(listOf("list_notes", "search_notes"), reads)
        assertEquals(listOf("Trip plan"), data.titles)
        val turn = ChatTurn(1, "notes", false, "Trip", source = ChatSource.NOTES, notesData = data)
        assertTrue(AssistantController.historyResponse(turn, 120).contains("Trip plan"))
    }
    @Test fun invalidReadSetsExistingWarningWithoutExecuting() = runBlocking {
        var passes = 0; var warning = ""
        runNotesTurn("notes", emptyList(), 1800, "", pass = {
            if (++passes == 1) call("search_notes", emptyMap()) else Message.model("Unable")
        }, read = { error("Must not execute") }, propose = { _, _ -> error("No write") },
            details = { _, _, w -> warning = w }, response = {})
        assertTrue(warning.isNotBlank())
    }
    private fun call(name: String, args: Map<String, Any?>) = Message.model(Contents.of(emptyList()), listOf(ToolCall(name, args)))
    @Test fun fourthProposalIsDroppedAndSixthPassIsToolFree() = runBlocking {
        var passes = 0; var proposals = 0; var reads = 0; var final = ""; var limited = false
        runNotesTurn("x", emptyList(), 1800, "private-memory", pass = { spec ->
            passes++
            if (spec.next.contents.contents.filterIsInstance<Content.ToolResponse>().any { it.response.toString().contains("Proposal limit reached") }) limited = true
            if (passes <= 5) {
                assertTrue(spec.allowSearch); assertFalse(spec.system.contains("private-memory"))
                if (passes <= 4) call("add_todo", mapOf("text" to "milk")) else call("list_tasks", mapOf("include_completed" to false))
            } else { assertFalse(spec.allowSearch); assertTrue(spec.system.contains("private-memory")); Message.model("Awaiting confirmation") }
        }, read = { reads++; NotesRead("To-dos: milk", 1) },
            propose = { _, id -> proposals++; NotesProposal(id, true, "milk") }, details = { _, _, _ -> }, response = { final = it })
        assertEquals(6, passes); assertEquals(3, proposals); assertEquals(1, reads)
        assertTrue(limited); assertEquals("Awaiting confirmation", final)
    }
    @Test fun retrievalLimitDoesNotConsumeProposalBudget() = runBlocking {
        var passes = 0; var reads = 0; var proposals = 0
        runNotesTurn("x", emptyList(), 1800, "", pass = {
            passes++
            when (passes) {
                1, 2, 3 -> call("list_tasks", mapOf("include_completed" to false))
                4, 5 -> call("add_note", mapOf("text" to "Trip plan", "append_to_title" to ""))
                else -> Message.model("Awaiting confirmation")
            }
        }, read = { reads++; NotesRead("To-dos: empty", 0) },
            propose = { _, id -> proposals++; NotesProposal(id, false, "Trip plan") }, details = { _, _, _ -> }, response = {})
        assertEquals(2, reads); assertEquals(2, proposals); assertEquals(6, passes)
    }
    @Test fun malformedMixedOutputNeverExecutes() = runBlocking {
        var dispatched = false; var warning = ""
        runNotesTurn("x", emptyList(), 1800, "", pass = {
            Message.model(Contents.of(listOf(Content.Text("Added!"))), listOf(ToolCall("add_todo", mapOf("text" to "x"))))
        }, read = { dispatched = true; NotesRead("") }, propose = { _, id -> dispatched = true; NotesProposal(id, true, "x") },
            details = { _, _, w -> warning = w }, response = {})
        assertFalse(dispatched); assertTrue(warning.isNotBlank())
    }
    @Test fun failedReadIsNotRetriedAndAllowsAnOfflineAnswer() = runBlocking {
        var reads = 0; var passes = 0; var warning = ""; var answer = ""
        runNotesTurn("x", emptyList(), 1800, "", pass = { spec ->
            passes++
            if (passes == 1) call("search_notes", mapOf("query" to "trip"))
            else { assertFalse(spec.allowSearch); Message.model("Notes unavailable; offline answer") }
        }, read = { reads++; throw NotesFailure("Update Notes to let Grace read it") },
            propose = { _, _ -> error("No proposal expected") }, details = { _, _, w -> warning = w }, response = { answer = it })
        assertEquals(1, reads); assertEquals(2, passes)
        assertEquals("Update Notes to let Grace read it", warning)
        assertEquals("Notes unavailable; offline answer", answer)
    }
    @Test fun recoveryRejectsMixedAndUnknownArguments() {
        assertNotNull(recoveredNotesCall("<|tool_call>call:add_todo>{\"text\":\"milk\"}"))
        assertNull(recoveredNotesCall("Sure <|tool_call>call:add_todo>{\"text\":\"milk\"}"))
        assertNull(recoveredNotesCall("<|tool_call>call:add_todo>{\"text\":\"milk\",\"extra\":1}"))
    }
}
