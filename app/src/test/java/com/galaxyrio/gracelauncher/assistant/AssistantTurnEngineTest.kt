package com.galaxyrio.gracelauncher.assistant

import com.galaxyrio.gracelauncher.assistant.NewsFixtures.T0
import com.galaxyrio.gracelauncher.assistant.memory.MemoryEntry
import com.galaxyrio.gracelauncher.assistant.memory.MemoryType
import com.galaxyrio.gracelauncher.assistant.memory.subjectKey
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ToolCall
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/**
 * Invariants of the Android-free turn engine with a scripted fake model and fake transports; no engine, no network.
 * No wording pins: existing tests pin wording, so this file stays frozen for the harness loop.
 */
class AssistantTurnEngineTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun stop() = scope.cancel()

    private val secretMemory = "SECRET-TEA"
    private val secretHistory = "SECRET-HISTORY-PLAN"
    private val memory = listOf(MemoryEntry("p1", MemoryType.PREFERENCE, "drink", subjectKey("drink"), secretMemory, validFrom = 1L))

    private fun call(q: String) = Message.model(Contents.of(emptyList()), listOf(ToolCall("search_web", mapOf("query" to q))))
    private fun text(t: String) = Message.model(Contents.of(listOf(Content.Text(t))), emptyList())
    private fun wikiQuery() = Message.model(Contents.of(emptyList()),
        listOf(ToolCall("query_wikipedia", mapOf("topic" to "Ada", "lang" to "en", "focus" to "Results"))))

    private val tavilyBody = """{"results":[{"title":"Title","url":"https://example.com/a","content":"Body text that is long enough to be evidence for the answer.","published_date":"2026-01-01"}]}"""

    private class FakeModel(
        private val passes: List<Message> = emptyList(), private val chatReply: String = "plain reply", private val savedReply: String = "Saved reply [1].",
        private val attachmentReply: String = "attachment reply",
    ) : TurnModel {
        val specs = mutableListOf<PassSpec>()
        val chats = mutableListOf<Triple<String, List<ChatTurn>, String>>()
        val saved = mutableListOf<Triple<String, List<ChatTurn>, String>>()
        val attachments = mutableListOf<List<Content>>()
        override suspend fun pass(spec: PassSpec): Message { specs += spec; return passes[specs.size - 1] }
        override suspend fun chat(system: String, history: List<ChatTurn>, text: String, onResponse: suspend (String) -> Unit): String {
            chats += Triple(system, history, text); onResponse(""); onResponse(chatReply); return chatReply
        }
        override suspend fun savedText(system: String, history: List<ChatTurn>, content: String): String {
            saved += Triple(system, history, content); return savedReply
        }
        override suspend fun attachment(system: String, history: List<ChatTurn>, vision: Boolean, block: suspend (AttachmentSession) -> Unit) {
            block(object : AttachmentSession {
                override fun tokenCount() = 0
                override suspend fun send(contents: List<Content>, onResponse: suspend (String) -> Unit): String {
                    attachments += contents; onResponse(attachmentReply); return attachmentReply
                }
            })
        }
    }

    private class Sink : TurnSink {
        val responses = mutableListOf<String>()
        val details = mutableListOf<Pair<List<WebSource>, String>>()
        var memoryUsed = false
        override suspend fun onResponse(text: String) { responses += text }
        override suspend fun onDetails(sources: List<WebSource>, warning: String) { details += sources to warning }
        override suspend fun onMemoryUsed() { memoryUsed = true }
    }

    private inner class Rig(val model: FakeModel, val store: NewsFixtures.MemoryStore = NewsFixtures.MemoryStore(),
        selected: AssistantModel = AssistantModel.Gemma4E4B) {
        val tavilyRequests = mutableListOf<String>()
        val wikiUrls = mutableListOf<String>()
        val feedFetches = mutableListOf<String>()
        val repo = NewsRepository(store, { listOf(NewsFixtures.feedA) },
            { f -> feedFetches += f.url; NewsFixtures.rss(T0, Triple("Ukraine talks resume in Geneva", "Negotiators met", 30),
                Triple("Markets rise on rate hopes", "Stocks up", 10), Triple("New phone launched", "Gadget news", 5),
                Triple("Storm hits the coast", "Coastal towns flooded", 20), tag = "a") },
            { T0 }, scope)
        val engine = AssistantTurnEngine(model,
            tavily = { json -> tavilyRequests += json; tavilyBody },
            wikipedia = { url, _ -> wikiUrls += url; wikiBody(url) },
            news = repo, string = { "string-$it" }, clock = { T0 }, zone = ZoneId.of("UTC"), selected = selected)
        val sink = Sink()
        fun run(request: TurnRequest) = runBlocking { engine.run(request, sink) }
        val transportCalls get() = tavilyRequests.size + wikiUrls.size
    }

    private fun wikiBody(url: String) = when {
        url.contains("generator=search") -> """{"query":{"pages":[{"pageid":1,"index":1,"ns":0,"title":"Ada","fullurl":"https://en.wikipedia.org/wiki/Ada","extract":"Ada Lovelace was an English mathematician and writer, chiefly known for her work on Charles Babbage's proposed mechanical general-purpose computer, the Analytical Engine, and for publishing the first algorithm intended for a machine."}]}}"""
        url.contains("prop=sections") -> """{"parse":{"pageid":1,"revid":42,"sections":[{"index":"1","line":"Results","anchor":"Results","level":"2"}]}}"""
        else -> """{"parse":{"pageid":1,"revid":42,"text":"<h2>Results</h2><p>The result was published in 1843.</p>"}}"""
    }

    private fun turn(id: Long, request: String, response: String, source: ChatSource = ChatSource.NONE, attachment: Boolean = false) =
        ChatTurn(id, request, false, response, complete = true, inContext = true, source = source, attachmentOrigin = attachment)

    @Test fun webTurnMakesAtMostThreeModelPassesAndTwoSearches() {
        val rig = Rig(FakeModel(passes = listOf(call("a"), call("b"), text("Final answer [1]"))))
        val result = rig.run(TurnRequest(ChatSource.WEB, "What is new?"))
        assertTrue(rig.model.specs.size <= 3)
        assertTrue(rig.tavilyRequests.size <= 2)
        assertEquals(TurnStatus.REPLIED, result.status)
        assertEquals("Final answer [1]", rig.sink.responses.last())
        assertTrue(rig.sink.details.isNotEmpty())
        assertFalse(rig.model.specs.last().allowSearch) // the third pass is tool-free
    }

    @Test fun wikipediaTurnMakesAtMostThreePassesAndNoTavilyCall() {
        val rig = Rig(FakeModel(passes = listOf(wikiQuery(), text("Ada was a mathematician [1]."))))
        val result = rig.run(TurnRequest(ChatSource.WIKIPEDIA, "Who was Ada Lovelace?"))
        assertTrue(rig.model.specs.size <= 3)
        assertTrue(rig.tavilyRequests.isEmpty())
        assertTrue(rig.wikiUrls.isNotEmpty())
        assertTrue(result.wikipediaSummaryGenerated)
    }

    @Test fun noneTurnWithMemoryMakesNoTransportCallAndUsesTheBlockToolFree() {
        val rig = Rig(FakeModel())
        val result = rig.run(TurnRequest(ChatSource.NONE, "What do I like to drink?", memory = memory))
        assertEquals(0, rig.transportCalls)
        assertTrue(rig.model.specs.isEmpty())
        assertTrue(rig.model.chats.single().first.contains(secretMemory))
        assertTrue(rig.sink.memoryUsed)
        assertEquals(TurnStatus.REPLIED, result.status)
    }

    @Test fun attachmentTurnMakesNoTransportCallAndSendsOnlyAttachmentOriginHistory() {
        val rig = Rig(FakeModel())
        val prepared = PreparedAttachmentAnswer(text = "The report says revenue grew 12 percent.")
        val input = AttachmentAnswerInput("report.txt", false, { prepared })
        val history = listOf(turn(1, "earlier chat", "earlier reply"), turn(2, "about the file", "file reply", attachment = true))
        rig.run(TurnRequest(ChatSource.NONE, "How much did revenue grow?", history = history, memory = memory,
            attachment = input))
        assertEquals(0, rig.transportCalls)
        assertEquals(1, rig.model.attachments.size)
        assertTrue(rig.model.attachments.single().filterIsInstance<Content.Text>().single().text.contains("revenue grew 12 percent"))
        assertFalse(rig.model.attachments.single().filterIsInstance<Content.Text>().single().text.contains(secretMemory))
    }

    @Test fun historyAndMemoryNeverEnterNetworkQueriesOrToolPasses() {
        val history = listOf(turn(1, secretHistory, "ok", ChatSource.NONE).copy(usedMemory = true), turn(2, "Hello there", "Hi"))
        val rig = Rig(FakeModel(passes = listOf(call("population of Paris"), text("DRAFT"), text("Final with memory"))))
        rig.run(TurnRequest(ChatSource.WEB, "How many people live in Paris?", history = history, memory = memory))
        rig.tavilyRequests.forEach { assertFalse(it.contains(secretMemory)); assertFalse(it.contains(secretHistory)) }
        rig.model.specs.filter { it.allowSearch }.forEach { spec ->
            val all = spec.system + spec.transcript.joinToString { it.toString() } + spec.next
            assertFalse("tool-enabled pass saw memory", all.contains(secretMemory))
            assertFalse("tool-enabled pass saw a memory-derived turn", all.contains(secretHistory))
        }
        assertTrue(rig.model.specs.last().system.contains(secretMemory)) // the discarded draft is answered tool-free with the block
    }

    @Test fun attachmentTextNeverReachesTheNetworkInAFollowingWebTurn() {
        val history = listOf(turn(1, "SECRET-ATTACHMENT question", "SECRET-ATTACHMENT answer", attachment = true))
        val rig = Rig(FakeModel(passes = listOf(call("capital of France"), text("Paris [1]"))))
        assertThrows(IllegalStateException::class.java) { rig.run(TurnRequest(ChatSource.WEB, "Capital of France?", history = history)) }
        assertEquals(0, rig.transportCalls)
    }

    @Test fun toolCallTextInToolFreeChatFailsClosed() {
        val rig = Rig(FakeModel(chatReply = "<tool_call>call:search_web{query:x}</tool_call>"))
        assertThrows(IllegalArgumentException::class.java) { rig.run(TurnRequest(ChatSource.NONE, "Hello")) }
        // Partial streaming is unchanged; the throw is what makes the controller replace it with the fixed failure notice.
        assertEquals(0, rig.transportCalls)
    }

    @Test fun toolCallTextInSavedSourceReplyFailsClosed() {
        val earlier = turn(1, "q", "a", ChatSource.WEB).copy(sources = listOf(WebSource("Title", "https://example.com/a", "Body text.")))
        val rig = Rig(FakeModel(savedReply = "<tool_call>x</tool_call>"))
        assertThrows(IllegalArgumentException::class.java) { rig.run(TurnRequest(ChatSource.WEB, "tell me about source 1", history = listOf(earlier))) }
        assertEquals(0, rig.transportCalls)
    }

    @Test fun sourceFollowUpIsAnsweredFromSavedExcerptsWithoutNetworkOrTools() {
        val earlier = turn(1, "q", "a [1]", ChatSource.WEB).copy(sources = listOf(WebSource("Title", "https://example.com/a", "Body text that is long enough.")))
        val rig = Rig(FakeModel(savedReply = "Title: Body text [1]."))
        val result = rig.run(TurnRequest(ChatSource.WEB, "tell me about source 1", history = listOf(earlier)))
        assertEquals(0, rig.transportCalls)
        assertTrue(rig.model.specs.isEmpty())
        assertEquals(1, rig.model.saved.size)
        assertEquals(TurnStatus.REPLIED, result.status)
    }

    @Test fun missingSourceNumberRefusesWithoutAnyModelOrNetworkCall() {
        val earlier = turn(1, "q", "a", ChatSource.WEB).copy(sources = listOf(WebSource("Title", "https://example.com/a", "Body.")))
        val rig = Rig(FakeModel())
        val result = rig.run(TurnRequest(ChatSource.NONE, "what about source 7", history = listOf(earlier)))
        assertEquals(TurnStatus.NOTICE, result.status)
        assertTrue(rig.model.chats.isEmpty() && rig.model.specs.isEmpty() && rig.model.saved.isEmpty())
        assertEquals(0, rig.transportCalls)
    }

    @Test fun oversizedMessageStopsBeforeAnyModelPass() {
        val rig = Rig(FakeModel())
        val result = rig.run(TurnRequest(ChatSource.NONE, "word ".repeat(5_000)))
        assertEquals(TurnStatus.NOTICE, result.status)
        assertTrue(rig.model.chats.isEmpty() && rig.model.specs.isEmpty())
    }

    @Test fun newsTurnUsesTheArchiveWithOneToolFreePassAndNoTransport() {
        val rig = Rig(FakeModel())
        val result = rig.run(TurnRequest(ChatSource.NEWS, "What's the latest news?", memory = memory))
        assertEquals(0, rig.transportCalls)
        assertEquals(1, rig.model.chats.size)
        assertTrue(rig.model.specs.isEmpty())
        assertEquals(TurnStatus.REPLIED, result.status)
        assertTrue(result.sources.isNotEmpty())
    }

    @Test fun tavilyRequestJsonCarriesNoCredential() {
        val rig = Rig(FakeModel(passes = listOf(call("paris"), text("Final [1]"))))
        rig.run(TurnRequest(ChatSource.WEB, "Paris?"))
        assertTrue(rig.tavilyRequests.isNotEmpty())
        rig.tavilyRequests.forEach { assertFalse(it.contains("Bearer", ignoreCase = true)); assertFalse(it.contains("api_key", ignoreCase = true)) }
    }

    @Test fun contextRollsOldestTurnsAndReportsTheirIds() {
        val long = "x ".repeat(900)
        val history = (1L..6L).map { turn(it, "q$it $long", "a$it $long") }
        val rolled = mutableListOf<Set<Long>>()
        val rig = Rig(FakeModel())
        val sink = object : TurnSink {
            override suspend fun onResponse(text: String) {}
            override suspend fun onContextRolled(ids: Set<Long>) { rolled += ids }
        }
        runBlocking { rig.engine.run(TurnRequest(ChatSource.NONE, "hello", history = history), sink) }
        assertTrue(rolled.single().isNotEmpty())
        assertTrue(1L in rolled.single())
        assertTrue(rig.model.chats.single().second.none { it.id in rolled.single() })
    }
}
