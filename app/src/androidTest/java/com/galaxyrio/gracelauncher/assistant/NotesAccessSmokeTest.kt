package com.galaxyrio.gracelauncher.assistant

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.galaxyrio.gracelauncher.R
import com.galaxyrio.gracelauncher.platform.NotesCaptureContract
import com.galaxyrio.gracelauncher.platform.NotesStatus
import com.google.ai.edge.litertlm.ToolCall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opt-in live E4B smoke. No screenshots, memory Save taps, model changes or user data cleanup. */
class NotesAccessSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var assistant: AssistantController
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun slashReadSearchAndConfirmedProposal() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("notesAccess") == "true")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            compose.runOnIdle {
                assistant = AssistantController(context, scope)
                assertEquals("Do not change the retained model", AssistantModel.Gemma4E4B, assistant.selected)
                assertTrue("Model must already be ready", assistant.ready())
                assertTrue("Assistant must already be enabled", assistant.enabled)
                assertEquals(NotesStatus.OK, NotesCaptureContract.verify(context))
                assistant.openChat()
            }
            compose.setContent { MaterialTheme { AssistantChat(assistant) } }
            send("/todo GRACE-TEST buy milk")
            compose.runOnIdle { assertEquals(context.getString(R.string.notes_todo_added), assistant.chat.turns.last().response) }
            send("/note GRACE-TEST alpha beta")
            compose.runOnIdle { assertEquals(context.getString(R.string.notes_note_added), assistant.chat.turns.last().response) }
            send("/notes-read what's on my to-do list?")
            compose.runOnIdle {
                val turn = assistant.chat.turns.last()
                assertTrue("Expected successful Notes retrieval", turn.notesData?.successful == true)
                assertTrue("Expected the seeded to-do in the reply", turn.response.contains("milk", true))
            }
            var turnId = 0L
            compose.runOnIdle { turnId = assistant.chat.turns.last().id }
            compose.onNodeWithTag("assistant_notes_card:$turnId").assertExists()
            send("what did I note about alpha?")
            compose.runOnIdle {
                val turn = assistant.chat.turns.last()
                assertTrue("Expected a note search hit", turn.notesData?.titles?.isNotEmpty() == true)
                assertTrue("Expected the seeded note in the reply", turn.response.contains("alpha", true) || turn.response.contains("beta", true))
            }
            val before = taskCount()
            send("add a to-do GRACE-TEST call mom")
            var proposalId = 0L
            compose.runOnIdle {
                val turn = assistant.chat.turns.last(); turnId = turn.id
                val p = requireNotNull(turn.notesProposals.firstOrNull { it.todo }) { "Expected a pending to-do proposal" }
                proposalId = p.id
                assertEquals(NotesProposal.State.PENDING, p.state)
            }
            assertEquals("No write before Add", before, taskCount())
            // Keep the approved test prefix even if the model drops it from its proposal.
            compose.onNodeWithTag("assistant_notes_text:$turnId:$proposalId").performScrollTo().performTextReplacement("GRACE-TEST call mom")
            compose.onNodeWithTag("assistant_notes_add:$turnId:$proposalId").performScrollTo().performClick()
            compose.waitUntil(15_000) { assistant.chat.notesProposal(turnId, proposalId)?.state != NotesProposal.State.ADDING }
            compose.runOnIdle { assertEquals(NotesProposal.State.ADDED, assistant.chat.notesProposal(turnId, proposalId)?.state) }
            assertEquals("Exactly one confirmed write", before + 1, taskCount())
            send("what's on my to-do list now?")
            compose.runOnIdle {
                assertTrue("Follow-up must retrieve the confirmed task", assistant.chat.turns.last().notesData?.evidence?.contains("call mom", true) == true)
            }
        } finally {
            if (::assistant.isInitialized) compose.runOnIdle { assistant.close() }
            scope.cancel()
        }
    }

    @Test fun noSourceKeywordReadsAndProposesWithoutWriting() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("notesAccessFollowup1") == "true")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            compose.runOnIdle {
                assistant = AssistantController(context, scope)
                assertEquals(AssistantModel.Gemma4E4B, assistant.selected)
                assertTrue(assistant.ready())
                assertTrue(assistant.enabled)
                assertEquals(NotesStatus.OK, NotesCaptureContract.verify(context))
                assistant.openChat()
            }
            compose.setContent { MaterialTheme { AssistantChat(assistant) } }
            // Follow-up 1 checks removal of an explicitly selected source.
            compose.onNodeWithTag("assistant_chat_input").performTextReplacement("/web")
            compose.onNodeWithTag("assistant_chat_input").performImeAction()
            compose.onNodeWithTag("assistant_web_chip").performClick()
            compose.runOnIdle { assertEquals(ChatSource.NONE, assistant.chat.source) }
            // Start without a previous keyword turn: the immediately previous message also gates tools.
            send("tell me a joke")
            compose.runOnIdle {
                val turn = assistant.chat.turns.last()
                assertEquals(ChatSource.NONE, turn.source)
                assertNull(turn.notesData)
                assertTrue(turn.notesProposals.isEmpty())
                assertTrue(turn.response.isNotBlank())
            }
            send("what is on my to do list?")
            var turnId = 0L
            compose.runOnIdle {
                val turn = assistant.chat.turns.last(); turnId = turn.id
                assertEquals(ChatSource.NONE, assistant.chat.source)
                assertEquals(ChatSource.NOTES, turn.source)
                assertTrue("Expected successful Notes read", turn.notesData?.successful == true)
                assertTrue("Expected retained test items", turn.notesData?.evidence?.contains("GRACE-TEST") == true)
                assertTrue("Expected a retained test item in the reply", turn.response.contains("milk", true) || turn.response.contains("call mom", true))
            }
            compose.onNodeWithTag("assistant_notes_card:$turnId").assertExists()
            val before = taskCount()
            send("Add a to-do GRACE-TEST wa3")
            compose.runOnIdle {
                val turn = assistant.chat.turns.last()
                assertEquals(ChatSource.NONE, assistant.chat.source)
                assertEquals(ChatSource.NOTES, turn.source)
                assertTrue("Expected pending proposal", turn.notesProposals.any { it.todo && it.state == NotesProposal.State.PENDING })
            }
            assertEquals("No write from a model proposal", before, taskCount())
            compose.onNodeWithTag("assistant_chat_input").performTextReplacement("/notes-r")
            compose.onNodeWithTag("assistant_slash_row_notes-read").assertExists()
            compose.onNodeWithTag("assistant_chat_input").performTextReplacement("/notes-read")
            compose.onNodeWithTag("assistant_chat_input").performImeAction()
            compose.runOnIdle { assertEquals(ChatSource.NOTES, assistant.chat.source) }
        } finally {
            if (::assistant.isInitialized) compose.runOnIdle { assistant.close() }
            scope.cancel()
        }
    }

    @Test fun noDefaultSourceAndExplicitWebSelection() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("notesAccessFollowup2") == "true")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            stage("Open fresh chat")
            compose.runOnIdle {
                assistant = AssistantController(context, scope)
                assertEquals(AssistantModel.Gemma4E4B, assistant.selected)
                assertTrue(assistant.ready())
                assertTrue(assistant.enabled)
                assertEquals(NotesStatus.OK, NotesCaptureContract.verify(context))
                assistant.openChat()
                assertEquals(ChatSource.NONE, assistant.chat.source)
            }
            compose.setContent { MaterialTheme { AssistantChat(assistant) } }
            compose.onNodeWithTag("assistant_web_chip").assertDoesNotExist()
            val before = taskCount()
            stage("Read Notes with default source")
            send("what is on my to do list?")
            var turnId = 0L
            compose.runOnIdle {
                val turn = assistant.chat.turns.last(); turnId = turn.id
                assertEquals(ChatSource.NONE, assistant.chat.source)
                assertEquals(ChatSource.NOTES, turn.source)
                assertTrue("Expected successful Notes read", turn.notesData?.successful == true)
                assertTrue("Expected retained test items", turn.notesData?.evidence?.contains("GRACE-TEST") == true)
                assertTrue("Expected a retained item in the reply", turn.response.contains("milk", true) || turn.response.contains("call mom", true))
            }
            compose.onNodeWithTag("assistant_notes_card:$turnId").assertExists()
            // Clear the keyword follow-up gate before checking ordinary chat.
            // Isolate source reset from the separate opt-in Back-close memory-suggestion pass.
            stage("Clear chat state")
            compose.runOnIdle {
                assistant.chat.clear(); assistant.openChat()
                assertEquals(ChatSource.NONE, assistant.chat.source)
                assertTrue(assistant.chat.turns.isEmpty())
            }
            compose.onNodeWithTag("assistant_web_chip").assertDoesNotExist()
            stage("Plain chat with default source")
            send("tell me a joke")
            compose.runOnIdle {
                val turn = assistant.chat.turns.last()
                assertEquals(ChatSource.NONE, turn.source)
                assertNull(turn.notesData)
                assertTrue(turn.notesProposals.isEmpty())
                assertTrue(turn.response.isNotBlank())
            }
            stage("Select Web via slash and popup")
            compose.onNodeWithTag("assistant_chat_input").performTextReplacement("/web")
            compose.onNodeWithTag("assistant_chat_input").performImeAction()
            compose.runOnIdle { assertEquals(ChatSource.WEB, assistant.chat.source) }
            compose.onNodeWithTag("assistant_web_chip").assertExists()
            compose.onNodeWithTag("assistant_web_chip").performClick()
            compose.onNodeWithTag("assistant_tools").performClick()
            compose.onNodeWithTag("assistant_web_search_option").assertIsOff().performClick()
            stage("Minimize and Ask Grace reset")
            compose.runOnIdle {
                assistant.chat.minimize(); assistant.openChat()
                assertEquals(ChatSource.WEB, assistant.chat.source)
                // Real Ask Grace entry must discard the explicit Web selection, not just old turns.
                assistant.receiveShared("GRACE-TEST shared text")
                assertEquals(ChatSource.NONE, assistant.chat.source)
                assertTrue(assistant.chat.turns.isEmpty())
                assertEquals("GRACE-TEST shared text", assistant.chat.sharedBlock?.text)
            }
            compose.onNodeWithTag("assistant_web_chip").assertDoesNotExist()
            assertEquals("No Notes writes during smoke", before, taskCount())
            stage("Smoke assertions complete")
        } finally {
            if (::assistant.isInitialized) compose.runOnIdle { assistant.close() }
            scope.cancel()
        }
    }

    @Test fun noSourceListsNotesSearchesAndReadsTasks() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("notesAccessFollowup4") == "true")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            compose.runOnIdle {
                assistant = AssistantController(context, scope)
                assertEquals(AssistantModel.Gemma4E4B, assistant.selected)
                assertTrue(assistant.ready()); assertTrue(assistant.enabled)
                assistant.openChat()
                assertEquals(ChatSource.NONE, assistant.chat.source)
            }
            compose.setContent { MaterialTheme { AssistantChat(assistant) } }
            val before = taskCount()
            send("what are my notes?")
            var turnId = 0L
            var listedTitleInReply = false
            var listedTitles = emptyList<String>()
            compose.runOnIdle {
                val turn = assistant.chat.turns.last(); turnId = turn.id
                assertEquals(ChatSource.NONE, assistant.chat.source)
                assertTrue("list_notes must have succeeded", (turn.notesData?.listed ?: 0) > 0)
                assertTrue("Listed titles in attribution", turn.notesData!!.titles.isNotEmpty())
                assertTrue("At most five listed notes", turn.notesData.listed!! <= 5)
                listedTitles = turn.notesData.titles
                assertTrue("At most five card titles", listedTitles.size <= 5)
                listedTitleInReply = turn.notesData.titles.any { turn.response.contains(it, true) }
                assertTrue("No warning on successful read", turn.searchWarning.isBlank())
            }
            compose.onNodeWithTag("assistant_notes_card:$turnId").assertExists()
            listedTitles.forEach { title ->
                compose.onNode(hasText(title, substring = false) and hasAnyAncestor(hasTestTag("assistant_notes_card:$turnId")),
                    useUnmergedTree = true).assertExists()
            }
            stage("Follow-up 4 list_notes succeeded; card titles=${listedTitles.size}; title_in_reply=$listedTitleInReply")
            compose.runOnIdle { assistant.chat.clear(); assistant.openChat() }
            send("what did I note about alpha?")
            compose.runOnIdle {
                val turn = assistant.chat.turns.last()
                assertTrue("search_notes evidence", turn.notesData?.evidence?.contains("Notes matching") == true)
                assertTrue("Search hit", turn.notesData?.titles?.isNotEmpty() == true)
                assertTrue("Search reply", turn.response.contains("alpha", true) || turn.response.contains("beta", true))
            }
            compose.runOnIdle { assistant.chat.clear(); assistant.openChat() }
            send("what are my to dos")
            var tasksRead = false
            var taskInReply = false
            compose.runOnIdle {
                val turn = assistant.chat.turns.last()
                tasksRead = turn.notesData?.tasksRead == true
                taskInReply = turn.response.contains("milk", true) || turn.response.contains("call mom", true)
            }
            assertEquals("No Notes writes", before, taskCount())
            stage("Follow-up 4 search_notes PASS; tasks_read=$tasksRead; task_in_reply=$taskInReply; no Notes writes")
            assertTrue("Tasks read=$tasksRead; task in reply=$taskInReply", tasksRead && taskInReply)
        } finally {
            if (::assistant.isInitialized) compose.runOnIdle { assistant.close() }
            scope.cancel()
        }
    }

    private fun stage(label: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
            putString("stream", "\nNotes source-default smoke: $label\n")
        })
    }

    private fun send(text: String) {
        compose.onNodeWithTag("assistant_chat_input").performTextReplacement(text)
        compose.onNodeWithTag("assistant_chat_input").performImeAction()
        compose.waitUntil(360_000) { !assistant.busy }
        compose.runOnIdle { assertTrue("Expected a completed turn", assistant.chat.turns.last().complete) }
    }
    private fun taskCount(): Int = runBlocking {
        val data = readNotes(context, ToolCall("list_tasks", mapOf("include_completed" to false)))
        requireNotNull(data.open)
    }
}
