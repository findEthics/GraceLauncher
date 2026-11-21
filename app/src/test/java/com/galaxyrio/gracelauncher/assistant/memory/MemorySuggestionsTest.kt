package com.galaxyrio.gracelauncher.assistant.memory

import com.galaxyrio.gracelauncher.assistant.ChatTurn
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MemorySuggestionsTest {
    private val store = FakeStore()
    private val turns = MemoryTurns(store, MemorySync(store, { null }, { 1L }), { 1L }, ZoneId.of("UTC"), { "id" })
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private var open = false
    private val prompts = mutableListOf<String>()
    private val delivered = mutableListOf<List<MemoryCard.Save>>()
    private var reply: suspend (String) -> String? = { GOOD }

    private fun make(timeoutMs: Long = 20_000) = MemorySuggestions(scope, { turns }, { p -> prompts += p; reply(p) },
        { open }, { delivered += it }, timeoutMs)

    private fun snapshot(text: String = "I live in Berlin and I like green tea") =
        listOf(ChatTurn(1, text, false, "assistant reply", complete = true, inContext = true))

    private fun idle(s: MemorySuggestions) = runBlocking { s.job?.join() }

    @Test fun toggleOffNeverInfers() {
        val s = make(); s.onClose(snapshot(), enabled = false); idle(s)
        assertTrue(prompts.isEmpty()); assertTrue(delivered.isEmpty())
    }

    @Test fun tooLittleTextNeverInfers() {
        val s = make(); s.onClose(snapshot("hi"), enabled = true); idle(s)
        assertTrue(prompts.isEmpty())
    }

    @Test fun closeThenOpenDeliversPending() {
        val s = make(); s.onClose(snapshot(), true); idle(s)
        assertEquals(1, prompts.size)
        assertTrue("Berlin" in prompts.single()); assertFalse("assistant reply" in prompts.single())
        assertTrue(delivered.isEmpty())
        s.onOpen()
        assertEquals(1, delivered.size); assertEquals(2, delivered.single().size)
        s.onOpen(); assertEquals(1, delivered.size) // delivered once
    }

    @Test fun finishingWhileOpenDeliversImmediately() {
        val gate = CompletableDeferred<String?>()
        reply = { gate.await() }
        val s = make(); s.onClose(snapshot(), true)
        open = true; s.onOpen(); assertTrue(delivered.isEmpty())
        gate.complete(GOOD); idle(s)
        assertEquals(1, delivered.size)
    }

    @Test fun submitAndPauseCancelRunningPass() {
        for (cancel in listOf<(MemorySuggestions) -> Unit>({ it.onSubmit() }, { it.onPause() })) {
            delivered.clear()
            val gate = CompletableDeferred<String?>()
            reply = { gate.await() }
            val s = make(); s.onClose(snapshot(), true)
            assertTrue(s.running)
            cancel(s); idle(s)
            assertFalse(s.running)
            gate.complete(GOOD); s.onOpen()
            assertTrue(delivered.isEmpty())
        }
    }

    @Test fun timeoutGivesNoCards() {
        reply = { CompletableDeferred<String?>().await() }
        val s = make(timeoutMs = 30); s.onClose(snapshot(), true); idle(s)
        s.onOpen(); assertTrue(delivered.isEmpty())
    }

    @Test fun nullThrowAndInvalidGiveNoCards() {
        for (r in listOf<suspend (String) -> String?>({ null }, { error("boom") }, { "garbage" }, { "[]" })) {
            reply = r
            val s = make(); s.onClose(snapshot(), true); idle(s)
            s.onOpen()
        }
        assertTrue(delivered.isEmpty())
    }

    @Test fun secondCloseDropsPendingAndReadsOnlyNewSession() {
        val s = make(); s.onClose(snapshot(), true); idle(s)
        reply = { "[]" }
        s.onClose(snapshot("My sister Anna lives in Hamburg"), true); idle(s)
        assertEquals(2, prompts.size)
        assertTrue("Anna" in prompts[1]); assertFalse("Berlin" in prompts[1])
        s.onOpen(); assertTrue(delivered.isEmpty())
    }

    @Test fun closeWithToggleOffCancelsPreviousPass() {
        val gate = CompletableDeferred<String?>()
        reply = { gate.await() }
        val s = make(); s.onClose(snapshot(), true)
        s.onClose(snapshot(), false)
        assertFalse(s.running)
    }

    @Test fun cancelDropsPending() {
        val s = make(); s.onClose(snapshot(), true); idle(s)
        s.cancel(); s.onOpen()
        assertTrue(delivered.isEmpty())
    }

    @Test fun cardsComeFromSavePathWithReplaceCandidates() {
        store.entries["a"] = MemoryEntry("a", MemoryType.FACT, "home city", subjectKey("home city"), "I lived in Munich", validFrom = 1)
        val s = make(); s.onClose(snapshot(), true); idle(s); s.onOpen()
        val card = delivered.single().first { it.draft.subject == "home city" }
        assertTrue(card.candidates.any { it.entry.id == "a" })
        assertTrue(store.entries.size == 1) // nothing saved without the user
    }

    @Test fun onlyModelUsingSubmitsCancel() {
        fun cancels(text: String, chip: MemoryChip? = null) = submitCancelsSuggestions(parseMemoryCommand(text, chip))
        // Model-using: ordinary chat, /remember and Save chip (subject inference).
        assertTrue(cancels("what is the weather")); assertTrue(cancels("/remember I like tea")); assertTrue(cancels("/save x"))
        assertTrue(cancels("I like tea", MemoryChip.SAVE)); assertTrue(cancels("/unknown thing"))
        // App-only memory commands, aliases and chips never touch the engine.
        for (t in listOf("/recall tea", "/recall", "/forget 1", "/delete tea", "/purge 2", "/erase tea", "/history", "/history 3"))
            assertFalse(t, cancels(t))
        assertFalse(cancels("tea", MemoryChip.RECALL)); assertFalse(cancels("", MemoryChip.RECALL))
        assertFalse(cancels("1", MemoryChip.DELETE)); assertFalse(cancels("1", MemoryChip.PURGE))
    }

    @Test fun onlyBackClosesStartAPass() {
        for (reason in ChatEnd.values()) {
            prompts.clear()
            val s = make(); s.onEnd(reason, snapshot(), true); idle(s)
            assertEquals(reason.name, if (reason == ChatEnd.BACK) 1 else 0, prompts.size)
        }
    }

    @Test fun shareStartsNoPassAndLeavesRunningPassAlone() {
        val s = make(); s.onEnd(ChatEnd.SHARE, snapshot(), true); idle(s)
        assertTrue(prompts.isEmpty())
        val gate = CompletableDeferred<String?>()
        reply = { gate.await() }
        s.onClose(snapshot(), true)
        s.onEnd(ChatEnd.SHARE, snapshot(), true)
        assertTrue(s.running); assertEquals(1, prompts.size)
    }

    @Test fun shareLeavesPendingForNextOpen() {
        val s = make(); s.onClose(snapshot(), true); idle(s)
        s.onEnd(ChatEnd.SHARE, emptyList(), false)
        s.onOpen()
        assertEquals(1, delivered.size)
    }

    @Test fun homeMinimizeLeavesPassAlone() {
        val gate = CompletableDeferred<String?>()
        reply = { gate.await() }
        val s = make(); s.onClose(snapshot(), true)
        s.onEnd(ChatEnd.HOME, snapshot(), true)
        assertTrue(s.running); assertEquals(1, prompts.size)
    }

    @Test fun switchDisableAndDisposeCancelRunningPassAndDropPending() {
        for (reason in listOf(ChatEnd.MODEL_SWITCH, ChatEnd.DISABLE, ChatEnd.DISPOSE)) {
            delivered.clear()
            val gate = CompletableDeferred<String?>()
            reply = { gate.await() }
            val s = make(); s.onClose(snapshot(), true)
            s.onEnd(reason, snapshot(), true); idle(s)
            assertFalse(reason.name, s.running)
            gate.complete(GOOD); s.onOpen()
            assertTrue(reason.name, delivered.isEmpty())
        }
    }

    private companion object {
        const val GOOD = """[{"type":"fact","subject":"home city","body":"I live in Berlin"},
            {"type":"preference","subject":"tea","body":"I like green tea"}]"""
    }
}
