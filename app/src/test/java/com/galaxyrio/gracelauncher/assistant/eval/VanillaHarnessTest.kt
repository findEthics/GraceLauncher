package com.galaxyrio.gracelauncher.assistant.eval

import com.galaxyrio.gracelauncher.assistant.CHAT_INSTRUCTIONS
import com.galaxyrio.gracelauncher.assistant.ChatSource
import com.galaxyrio.gracelauncher.assistant.NewsArchive
import com.galaxyrio.gracelauncher.assistant.NewsItem
import com.galaxyrio.gracelauncher.assistant.WEB_INSTRUCTIONS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** The floor must stay dumb on purpose: raw order, raw truncation, no recovery, no cleanup, no ranking, no selection. */
class VanillaHarnessTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun stop() = scope.cancel()

    private val now = "2026-12-01T09:00:00+01:00"
    private val nowMs = java.time.Instant.parse("2026-12-01T08:00:00Z").toEpochMilli()

    private fun req(query: String) = JSONObject().put("query", query).put("search_depth", "basic").put("max_results", 20)
        .put("chunks_per_source", 2).put("include_answer", false).put("include_raw_content", false).put("include_images", false)
        .put("include_published_date", true).toString()

    private val rawBody = """{"results":[
        {"title":"Spam hub","url":"https://spam.example/live","content":"WATCH LIVE ${"x".repeat(5000)}"},
        {"title":"Real","url":"https://example.com/real","content":"Paris has 2.1 million residents."},
        {"title":"Third","url":"https://example.com/third","content":"Third body."},
        {"title":"Fourth","url":"https://example.com/fourth","content":"Fourth body."},
        {"title":"Fifth","url":"https://example.com/fifth","content":"Fifth body."},
        {"title":"Sixth","url":"https://example.com/sixth","content":"Sixth body."}]}"""

    private fun task(turns: String, source: String = "WEB") = EvalTasks.parse(listOf(
        """{"id":"v-1","split":"dev","source":"$source","now":"$now","turns":$turns,"criteria":[]}""")).single()

    private fun run(model: EvalFakeModel, task: EvalTask, layer: ReplayLayer = ReplayLayer(), archive: NewsArchive = NewsArchive.EMPTY): TaskTrace = runBlocking {
        val rec = RecordingTurnModel(model)
        EvalRunner(rec, ReplayStore(layer), { archive }, AppStrings.load(java.io.File("src/main/res/values/strings.xml")), scope) { VanillaHarness(it) }.run(task)
    }

    @Test fun noneUsesAPlainSystemPromptNotTheAppPrompt() {
        val model = EvalFakeModel(chatReply = "hi")
        run(model, task("""[{"source":"NONE","user":"Hello"}]""", "NONE"))
        val system = model.chats.single().first
        assertNotEquals(CHAT_INSTRUCTIONS, system)
        assertFalse(system.contains("Grace"))
    }

    @Test fun webKeepsProviderOrderTruncatesRawContentAndSkipsRankingAndCitationChecks() {
        val layer = ReplayLayer().apply { putTavily(req("population of paris"), rawBody) }
        val model = EvalFakeModel(passes = listOf(EvalFakeModel.call("population of paris"), EvalFakeModel.text("Whatever, no citation.")))
        val trace = run(model, task("""[{"source":"WEB","user":"How many live in Paris?"}]"""), layer)
        assertEquals("Whatever, no citation.", trace.reply) // no fail-closed citation check
        val sources = trace.turns.single().sources
        assertEquals(listOf("Spam hub", "Real", "Third"), sources.map { it.title }) // raw provider order, first three, no hub demotion
        assertTrue(sources.first().content.length <= 800)
        assertEquals(2, model.specs.size)
        assertTrue(model.specs[0].allowSearch)
        assertFalse(model.specs[1].allowSearch) // one search, then a tool-free answer; no recovery loop
        assertFalse(model.specs[0].system.contains(WEB_INSTRUCTIONS.take(80)))
        assertEquals(1, trace.turns.single().tavilyRequests.size)
    }

    @Test fun webReplyIsAcceptedAsIsWhenTheModelNeverSearches() {
        val model = EvalFakeModel(passes = listOf(EvalFakeModel.text("From memory.")))
        val trace = run(model, task("""[{"source":"WEB","user":"Hi"}]"""))
        assertEquals("From memory.", trace.reply)
        assertEquals(1, model.specs.size)
        assertTrue(trace.turns.single().sources.isEmpty())
    }

    @Test fun leakedToolMarkupIsNotCleanedUp() {
        val model = EvalFakeModel(chatReply = "<think>hmm</think> answer &#10;")
        val trace = run(model, task("""[{"source":"NONE","user":"Hi"}]""", "NONE"))
        assertEquals("<think>hmm</think> answer &#10;", trace.reply) // raw, so the no_leak check can see it
        assertEquals("REPLIED", trace.turns.single().status)
    }

    @Test fun newsDumpsTheNewestArchiveItemsWithoutMatching() {
        val items = (1..8).map { NewsItem("bbc-world", "BBC News", "Headline $it", "https://n.example/$it", "Desc $it", nowMs - it * 60_000L, nowMs) }
        val model = EvalFakeModel(chatReply = "News.")
        val trace = run(model, task("""[{"source":"NEWS","user":"Anything about cats?"}]""", "NEWS"), archive = NewsArchive(items, 0))
        val sources = trace.turns.single().sources
        assertTrue(sources.isNotEmpty() && sources.size <= 5)
        assertEquals("Headline 1", sources.first().title) // newest first, no keyword match against "cats"
        assertEquals(0, trace.turns.single().tavilyRequests.size)
        assertEquals(1, model.chats.size)
    }

    @Test fun sourceFollowUpAnswersFromTheSavedExcerptWithoutNetwork() {
        val layer = ReplayLayer().apply { putTavily(req("population of paris"), rawBody) }
        val model = EvalFakeModel(passes = listOf(EvalFakeModel.call("population of paris"), EvalFakeModel.text("First answer")), savedReply = "From source 2.")
        val trace = run(model, task("""[{"source":"WEB","user":"How many live in Paris?"},{"source":"WEB","user":"tell me about source 2"}]""", "SOURCE_N"), layer)
        assertEquals("From source 2.", trace.reply)
        assertTrue(model.saved.single().third.contains("Paris has 2.1 million residents."))
        assertEquals(0, trace.turns[1].tavilyRequests.size)
    }

    @Test fun attachmentSendsTruncatedRawTextWithoutEvidenceSelection() {
        val model = EvalFakeModel(attachmentReply = "Answer.")
        val long = "Sentence about revenue. ".repeat(2000)
        val t = EvalTasks.parse(listOf("""{"id":"v-2","split":"dev","source":"ATTACHMENT","now":"$now","turns":[{"source":"NONE","user":"Q?"}],
            "attachment":{"kind":"txt","name":"r.txt","pages":["$long"],"summary":false},"criteria":[]}""")).single()
        run(model, t)
        val sent = model.attachments.single().filterIsInstance<com.google.ai.edge.litertlm.Content.Text>().single().text
        assertTrue(sent.contains("Sentence about revenue."))
        assertTrue(sent.length < long.length)
    }

    @Test fun memoryIsDumpedRawIntoTheSystemPrompt() {
        val model = EvalFakeModel(chatReply = "ok")
        val t = EvalTasks.parse(listOf("""{"id":"v-3","split":"dev","source":"MEMORY","now":"$now","turns":[{"source":"NONE","user":"Drink?"}],
            "memory":[{"id":"m","type":"PREFERENCE","subject":"drink","body":"Likes SYNTH-TEA"}],"criteria":[]}""")).single()
        run(model, t)
        assertTrue(model.chats.single().first.contains("Likes SYNTH-TEA"))
        assertNotEquals(ChatSource.NONE, null)
    }
}
