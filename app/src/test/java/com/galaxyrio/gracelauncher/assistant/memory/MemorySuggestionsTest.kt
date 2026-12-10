package com.galaxyrio.gracelauncher.assistant.memory

import com.galaxyrio.gracelauncher.assistant.ChatTurn
import com.galaxyrio.gracelauncher.assistant.AssistantChatState
import com.galaxyrio.gracelauncher.assistant.clearChatState
import java.io.File
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

    private val dir = java.nio.file.Files.createTempDirectory("pending").toFile()
    private val file = File(dir, "memory/pending-suggestions.json")
    private val outcomes = mutableListOf<PassResult>()
    private var now = 1_000L

    private fun make(timeoutMs: Long = 45_000, f: File = file) = MemorySuggestions(scope, { turns }, { p -> prompts += p; reply(p) },
        { open }, { delivered += it }, timeoutMs, PendingSuggestionStore(f), { outcomes += it }, { now }, Dispatchers.Unconfined)

    private fun last() = outcomes.last().outcome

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

    @Test fun submitCancelsRunningPassAndKeepsStoredCards() {
        val s0 = make(); s0.onClose(snapshot(), true); idle(s0) // stores 2 cards
        val gate = CompletableDeferred<String?>()
        reply = { gate.await() }
        val s = make(); s.onClose(snapshot("My sister Anna lives in Hamburg"), true)
        assertTrue(s.running)
        s.onSubmit(); idle(s)
        assertFalse(s.running); assertEquals(PassOutcome.CANCELLED_SUBMIT, last())
        gate.complete(GOOD); s.onOpen()
        assertEquals(2, delivered.single().size) // the older stored cards survive
    }

    @Test fun clearCancelsOutstandingDatabaseCompletionAndKeepsStoredCards() {
        outcomes.clear()
        val pending = PendingSuggestionStore(file)
        val saved = MemoryDraft(MemoryType.PREFERENCE, "tea", "I prefer tea over coffee", null)
        pending.merge(listOf(saved), now)

        val databaseStarted = CountDownLatch(1)
        val finishDatabase = CountDownLatch(1)
        val blockedStore = object : MemoryLocalStore by store {
            override fun entries(): List<MemoryEntry> {
                databaseStarted.countDown()
                check(finishDatabase.await(5, TimeUnit.SECONDS))
                return store.entries()
            }
        }
        val blockedTurns = MemoryTurns(blockedStore, MemorySync(blockedStore, { null }, { now }), { now }, ZoneId.of("UTC"), { "id" })
        val chat = AssistantChatState()
        val s = MemorySuggestions(scope, { blockedTurns }, { GOOD }, { chat.visible },
            { cards -> chat.suggestions(cards, "notice", "hint") }, store = pending,
            onOutcome = { outcomes += it }, clock = { now }, io = Dispatchers.IO)

        s.onClose(snapshot(), true)
        val completion = requireNotNull(s.job)
        try {
            assertTrue("suggestion pass reached its database read", databaseStarted.await(5, TimeUnit.SECONDS))
            chat.open() // reopen while the close-time pass is still in database work
            chat.draft = "/clear"
            clearChatState(chat, s)
        } finally {
            finishDatabase.countDown()
        }
        runBlocking { completion.join() }

        assertTrue("the cleared chat must not receive the old pass's cards", chat.turns.isEmpty())
        assertEquals(PassOutcome.CANCELLED_SUBMIT, last())
        assertEquals(saved, pending.take(now).single()) // clearing the chat does not clear stored suggestions
    }

    @Test fun passSurvivesLeavingTheLauncher() { // there is no pause hook any more: HOME leaves the pass running
        val gate = CompletableDeferred<String?>()
        reply = { gate.await() }
        val s = make(); s.onClose(snapshot(), true)
        s.onEnd(ChatEnd.HOME, emptyList(), false)
        assertTrue(s.running)
        gate.complete(GOOD); idle(s)
        assertEquals(PassOutcome.CARDS, last()); assertTrue(file.exists())
    }

    @Test fun timeoutGivesNoCards() {
        reply = { CompletableDeferred<String?>().await() }
        val s = make(timeoutMs = 30); s.onClose(snapshot(), true); idle(s)
        s.onOpen(); assertTrue(delivered.isEmpty()); assertEquals(PassOutcome.TIMEOUT, last())
    }

    @Test fun defaultSuggestionTimeoutIs45Seconds() {
        val s = MemorySuggestions(scope, { turns }, { null }, { false }, {}, store = PendingSuggestionStore(file))
        val field = MemorySuggestions::class.java.getDeclaredField("timeoutMs").apply { isAccessible = true }
        assertEquals(45_000L, field.getLong(s))
    }

    @Test fun everyOutcomeIsMapped() {
        fun run(text: String = "I live in Berlin and I like green tea", r: suspend (String) -> String?): PassOutcome {
            outcomes.clear(); reply = r
            val s = make(timeoutMs = 50); s.onClose(snapshot(text), true); idle(s); return last()
        }
        assertEquals(PassOutcome.TOO_SHORT, run("hi") { GOOD })
        assertEquals(PassOutcome.MODEL_UNAVAILABLE, run { null })
        assertEquals(PassOutcome.ERROR, run { error("boom") })
        assertEquals(PassOutcome.TIMEOUT, run { CompletableDeferred<String?>().await() })
        assertEquals(PassOutcome.PARSE_FAILED, run { "garbage" })
        assertEquals(PassOutcome.EMPTY, run { "[]" })
        assertEquals(PassOutcome.ALL_FILTERED, run { """[{"type":"fact","subject":"moon","body":"I own a spaceship on mars"}]""" })
        assertEquals(PassOutcome.ALL_FILTERED, run { """[{"type":"bogus","subject":"a","body":"b"}]""" })
        assertEquals(PassOutcome.CARDS, run { GOOD }); assertEquals(2, outcomes.last().count)
    }

    @Test fun cancelAndSupersedeOutcomes() {
        fun hang() { reply = { CompletableDeferred<String?>().await() } }
        for ((reason, expected) in listOf(ChatEnd.MODEL_SWITCH to PassOutcome.CANCELLED_SWITCH, ChatEnd.DISABLE to PassOutcome.CANCELLED_DISABLE,
            ChatEnd.DISPOSE to PassOutcome.CANCELLED_DISPOSE)) {
            outcomes.clear(); hang()
            val s = make(); s.onClose(snapshot(), true); s.onEnd(reason, emptyList(), false)
            assertEquals(expected, last()); assertEquals(1, outcomes.size)
        }
        outcomes.clear(); hang()
        val s = make(); s.onClose(snapshot(), true); s.onClose(snapshot(), true)
        assertEquals(PassOutcome.SUPERSEDED, last())
    }

    @Test fun ineligibleCloseKeepsRunningPass() {
        val gate = CompletableDeferred<String?>()
        reply = { gate.await() }
        val s = make(); s.onClose(snapshot(), true)
        s.onClose(emptyList(), true)
        assertTrue(s.running); assertEquals(PassOutcome.TOO_SHORT, last())
        gate.complete(GOOD); idle(s)
        assertEquals(PassOutcome.CARDS, last()); s.onOpen()
        assertEquals(2, delivered.single().size)
    }

    @Test fun toggleOffRecordsNoOutcomeAndLaterFinishedPassIsNotRecordedTwice() {
        val s = make(); s.onClose(snapshot(), false); idle(s); assertTrue(outcomes.isEmpty())
        s.onClose(snapshot(), true); idle(s); s.onSubmit(); s.onClose(snapshot(), false)
        assertEquals(1, outcomes.size)
    }

    @Test fun nullThrowAndInvalidGiveNoCards() {
        for (r in listOf<suspend (String) -> String?>({ null }, { error("boom") }, { "garbage" }, { "[]" })) {
            reply = r
            val s = make(); s.onClose(snapshot(), true); idle(s)
            s.onOpen()
        }
        assertTrue(delivered.isEmpty())
    }

    @Test fun emptyOrFailedPassKeepsStoredCards() {
        val s = make(); s.onClose(snapshot(), true); idle(s)
        for (r in listOf<suspend (String) -> String?>({ "[]" }, { "garbage" }, { null })) {
            reply = r; s.onClose(snapshot("My sister Anna lives in Hamburg"), true); idle(s)
        }
        s.onClose(snapshot("hi"), true); idle(s)
        assertTrue("Anna" in prompts[1]); assertFalse("Berlin" in prompts[1])
        s.onOpen(); assertEquals(2, delivered.single().size)
    }

    @Test fun cardsMergeDedupeNewestFirstCappedAtThree() {
        val s = make(); s.onClose(snapshot(), true); idle(s)
        reply = { """[{"type":"fact","subject":"sister","body":"My sister Anna lives in Hamburg"},
            {"type":"fact","subject":"home city","body":"I live in Berlin"}]""" }
        s.onClose(snapshot("My sister Anna lives in Hamburg and I live in Berlin"), true); idle(s)
        s.onOpen()
        val subjects = delivered.single().map { it.draft.subject }
        assertEquals(listOf("sister", "home city", "tea"), subjects) // newest first, duplicate once, cap 3
    }

    @Test fun freshInstanceDeliversPersistedCardsOnceAndDeletesFile() {
        make().also { it.onClose(snapshot(), true); idle(it) }
        assertTrue(file.exists())
        val fresh = make() // process death
        fresh.onOpen()
        assertEquals(2, delivered.single().size); assertFalse(file.exists())
        fresh.onOpen(); assertEquals(1, delivered.size)
    }

    @Test fun deliverySkipsCardsSavedSinceTheyWereStored() {
        val s = make(); s.onClose(snapshot(), true); idle(s)
        store.entries["a"] = MemoryEntry("a", MemoryType.PREFERENCE, "tea", subjectKey("tea"), "I like green tea", validFrom = 1)
        s.onOpen()
        assertEquals(listOf("home city"), delivered.single().map { it.draft.subject })
    }

    @Test fun disableClearsButDisposeAndSwitchKeepFile() {
        for (reason in listOf(ChatEnd.DISPOSE, ChatEnd.MODEL_SWITCH)) {
            val s = make(); s.onClose(snapshot(), true); idle(s)
            s.onEnd(reason, emptyList(), false); assertTrue(reason.name, file.exists())
        }
        make().onEnd(ChatEnd.DISABLE, emptyList(), false); assertFalse(file.exists())
        make().also { it.onClose(snapshot(), true); idle(it) }.clearPending() // purge / toggle-off path
        assertFalse(file.exists())
    }

    @Test fun finishingWhileOpenDoesNotWriteFile() {
        open = true
        val s = make(); s.onClose(snapshot(), true); idle(s)
        assertEquals(1, delivered.size); assertFalse(file.exists())
    }

    @Test fun expiredStoredCardsAreNeverDelivered() {
        val s = make(); s.onClose(snapshot(), true); idle(s)
        now += PENDING_TTL_MS + 1
        s.onOpen(); assertTrue(delivered.isEmpty())
    }

    @Test fun closeWithToggleOffCancelsPreviousPass() {
        val gate = CompletableDeferred<String?>()
        reply = { gate.await() }
        val s = make(); s.onClose(snapshot(), true)
        s.onClose(snapshot(), false)
        assertFalse(s.running)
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

    @Test fun switchDisableAndDisposeCancelRunningPass() {
        for (reason in listOf(ChatEnd.MODEL_SWITCH, ChatEnd.DISABLE, ChatEnd.DISPOSE)) {
            delivered.clear(); file.delete()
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
