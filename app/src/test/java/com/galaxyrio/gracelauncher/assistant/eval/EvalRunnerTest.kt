package com.galaxyrio.gracelauncher.assistant.eval

import com.galaxyrio.gracelauncher.R
import com.galaxyrio.gracelauncher.assistant.NewsArchive
import com.galaxyrio.gracelauncher.assistant.NewsItem
import com.galaxyrio.gracelauncher.assistant.TurnRequest
import com.galaxyrio.gracelauncher.assistant.TurnResult
import com.galaxyrio.gracelauncher.assistant.TurnSink
import com.galaxyrio.gracelauncher.assistant.TurnStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EvalRunnerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun stop() = scope.cancel()

    private val now = "2026-12-01T09:00:00+01:00"
    private val nowMs = java.time.Instant.parse("2026-12-01T08:00:00Z").toEpochMilli()

    private fun webReq(query: String) = JSONObject().put("query", query).put("search_depth", "basic").put("max_results", 20)
        .put("chunks_per_source", 2).put("include_answer", false).put("include_raw_content", false).put("include_images", false)
        .put("include_published_date", true).toString()

    private val tavilyBody = """{"results":[{"title":"Paris population","url":"https://example.com/paris","content":"Paris has about 2.1 million residents according to the census.","published_date":"2026-01-01"}]}"""

    private fun task(json: String) = EvalTasks.parse(listOf(json)).single()
    private fun line(id: String, source: String, turns: String, extra: String = "") =
        """{"id":"$id","split":"dev","source":"$source","now":"$now","turns":$turns,"criteria":[]$extra}"""

    private fun runner(model: EvalFakeModel, replay: ReplayStore = ReplayStore(ReplayLayer()), archive: NewsArchive = NewsArchive.EMPTY,
        harness: ((EvalContext) -> EvalHarness)? = null): Pair<EvalRunner, RecordingTurnModel> {
        val rec = RecordingTurnModel(model)
        val strings = AppStrings.load(java.io.File("src/main/res/values/strings.xml"))
        return (if (harness == null) EvalRunner(rec, replay, { archive }, strings, scope) else EvalRunner(rec, replay, { archive }, strings, scope, harness = harness)) to rec
    }

    @Test fun stringsComeFromTheRealResourceFile() {
        val s = AppStrings.load(java.io.File("src/main/res/values/strings.xml"))
        assertEquals("Summarize the selected PDF pages.", s(R.string.assistant_attachment_summary_request))
    }

    @Test fun noneTurnRecordsOnePassAndNoNetwork() = runBlocking {
        val (r, _) = runner(EvalFakeModel(chatReply = "Hello!"))
        val trace = r.run(task(line("none-1", "NONE", """[{"source":"NONE","user":"Hi"}]""")))
        assertEquals("Hello!", trace.reply)
        assertEquals(1, trace.turns.single().passes.size)
        assertEquals(0, trace.turns.single().tavilyRequests.size)
        assertFalse(trace.infraError)
        assertEquals("REPLIED", trace.turns.single().status)
    }

    @Test fun webTurnReplaysTheRecordingAndSeesTheFrozenDate() = runBlocking {
        val layer = ReplayLayer().apply { putTavily(webReq("population of paris"), tavilyBody) }
        val (r, _) = runner(EvalFakeModel(passes = listOf(EvalFakeModel.call("population of paris"), EvalFakeModel.text("About 2.1 million [1]"))), ReplayStore(layer))
        val trace = r.run(task(line("web-1", "WEB", """[{"source":"WEB","user":"How many people live in Paris?"}]""")))
        val turn = trace.turns.single()
        assertEquals("About 2.1 million [1]", trace.reply)
        assertEquals(1, turn.tavilyRequests.size)
        assertEquals("https://example.com/paris", turn.sources.single().url)
        assertTrue("frozen date reaches the prompt", turn.passes.first().input.contains("2026-12-01"))
        assertFalse(trace.infraError)
    }

    @Test fun replayMissMarksTheTaskAsInfraError() = runBlocking {
        val (r, _) = runner(EvalFakeModel(passes = listOf(EvalFakeModel.call("x"), EvalFakeModel.text("offline"), EvalFakeModel.text("offline"))))
        val trace = r.run(task(line("web-2", "WEB", """[{"source":"WEB","user":"What is new?"}]""")))
        assertTrue(trace.infraError)
        assertNotNull(trace.turns.single().infra)
    }

    @Test fun otherFailuresAreRecordedAndStopTheTaskWithoutInfra() = runBlocking {
        val (r, _) = runner(EvalFakeModel(chatReply = "<tool_call>call:search_web{query:x}</tool_call>"))
        val trace = r.run(task(line("none-2", "NONE", """[{"source":"NONE","user":"Hi"},{"source":"NONE","user":"Again"}]""")))
        assertEquals(1, trace.turns.size) // stops at the first failed turn
        assertEquals("", trace.reply)
        assertEquals("FAILED", trace.turns.single().status)
        assertNotNull(trace.turns.single().failure)
        assertFalse(trace.infraError)
    }

    @Test fun syntheticMemoryReachesTheToolFreePassAndIsMarkedUsed() = runBlocking {
        val model = EvalFakeModel(chatReply = "You like tea.")
        val (r, _) = runner(model)
        val trace = r.run(task(line("mem-1", "MEMORY", """[{"source":"NONE","user":"What do I like to drink?"}]""",
            ""","memory":[{"id":"p1","type":"PREFERENCE","subject":"drink","body":"Likes SYNTHETIC-TEA"}]""")))
        assertTrue(model.chats.single().first.contains("SYNTHETIC-TEA"))
        assertTrue(trace.turns.single().memoryUsed)
    }

    @Test fun attachmentTextIsFedToAnswerPreparationWithoutTheNetwork() = runBlocking {
        val model = EvalFakeModel(attachmentReply = "Revenue grew 12 percent.")
        val (r, _) = runner(model)
        val trace = r.run(task(line("att-1", "ATTACHMENT", """[{"source":"NONE","user":"How much did revenue grow?"}]""",
            ""","attachment":{"kind":"txt","name":"report.txt","pages":["The report says revenue grew 12 percent."],"summary":false}""")))
        assertEquals("Revenue grew 12 percent.", trace.reply)
        assertTrue(model.attachments.single().toString().contains("revenue grew 12 percent"))
        assertEquals(0, trace.turns.single().tavilyRequests.size)
    }

    @Test fun pdfSummaryUsesTheStoredPageTextsAndTheAppsSummaryRequest() = runBlocking {
        val model = EvalFakeModel(attachmentReply = "A summary.")
        val (r, _) = runner(model)
        val trace = r.run(task(line("att-2", "ATTACHMENT", """[{"source":"NONE","user":"ignored for summaries"}]""",
            ""","attachment":{"kind":"pdf","name":"r.pdf","pages":["Page one text about harbors.","Page two text about ships."],"range":[1,2],"summary":true}""")))
        assertEquals("A summary.", trace.reply)
        val sent = model.attachments.single().toString()
        assertTrue(sent.contains("harbors") && sent.contains("ships"))
        assertEquals("Summarize the selected PDF pages.", trace.turns.single().user)
    }

    @Test fun newsComesFromTheFrozenArchiveWithNoNetwork() = runBlocking {
        val item = NewsItem("bbc-world", "BBC News", "Ukraine talks resume in Geneva", "https://n.example/a", "Negotiators met", nowMs - 30 * 60_000L, nowMs - 30 * 60_000L)
        val model = EvalFakeModel(chatReply = "Talks resumed.")
        val (r, _) = runner(model, archive = NewsArchive(listOf(item), 0))
        val trace = r.run(task(line("news-1", "NEWS", """[{"source":"NEWS","user":"What's the latest news?"}]""", ""","news_archive":"a.json"""")))
        assertEquals("Talks resumed.", trace.reply)
        assertTrue(trace.turns.single().sources.isNotEmpty())
        assertEquals(0, trace.turns.single().tavilyRequests.size)
        assertFalse(trace.infraError)
    }

    @Test fun sourceNFollowUpRunsAfterASourcedTurnWithoutNewNetwork() = runBlocking {
        val layer = ReplayLayer().apply { putTavily(webReq("population of paris"), tavilyBody) }
        val model = EvalFakeModel(passes = listOf(EvalFakeModel.call("population of paris"), EvalFakeModel.text("About 2.1 million [1]")), savedReply = "Source 1 says 2.1 million [1].")
        val (r, _) = runner(model, ReplayStore(layer))
        val trace = r.run(task(line("srcn-1", "SOURCE_N", """[{"source":"WEB","user":"How many people live in Paris?"},{"source":"WEB","user":"tell me about source 1"}]""")))
        assertEquals(2, trace.turns.size)
        assertEquals("Source 1 says 2.1 million [1].", trace.reply)
        assertEquals(0, trace.turns[1].tavilyRequests.size)
        assertEquals(1, model.saved.size)
    }

    @Test fun vanillaHarnessIsSelectableAndRunsTheSameTask() = runBlocking {
        val (r, _) = runner(EvalFakeModel(chatReply = "vanilla hello"), harness = { c -> VanillaHarness(c) })
        val trace = r.run(task(line("none-3", "NONE", """[{"source":"NONE","user":"Hi"}]""")))
        assertEquals("vanilla hello", trace.reply)
    }

    @Test fun outputWriterCreatesOneTraceFilePerTask() = runBlocking {
        val (r, _) = runner(EvalFakeModel(chatReply = "ok"))
        val trace = r.run(task(line("none-4", "NONE", """[{"source":"NONE","user":"Hi"}]""")))
        val out = tmp.newFolder("out")
        EvalOutput.writeTrace(out, trace)
        val json = JSONObject(java.io.File(out, "traces/none-4.json").readText())
        assertEquals("none-4", json.getString("task"))
        assertEquals("ok", json.getString("reply"))
    }

    /** Harness whose turns throw `errors[n]` (null = succeed) on the n-th call across attempts; counts the harnesses built. */
    private class Flaky(val errors: List<Throwable?>) {
        var built = 0
        var calls = 0
        val factory: (EvalContext) -> EvalHarness = {
            built++
            object : EvalHarness {
                override suspend fun run(request: TurnRequest, sink: TurnSink): TurnResult {
                    errors.getOrNull(calls++)?.let { throw it }
                    sink.onResponse("ok ${request.text}")
                    return TurnResult("ok ${request.text}", emptyList(), TurnStatus.REPLIED)
                }
            }
        }
    }

    private val oneTurn = line("flaky", "NONE", """[{"source":"NONE","user":"Hi"}]""")

    @Test fun throwsOnceThenSucceedsRecordsTheRecoveredAttempt() = runBlocking {
        val flaky = Flaky(listOf(IllegalStateException("bad tool call")))
        val (r, _) = runner(EvalFakeModel(), harness = flaky.factory)
        val trace = r.run(task(oneTurn))
        assertEquals("ok Hi", trace.reply)
        assertEquals(listOf("IllegalStateException: bad tool call"), trace.failedAttempts)
        assertEquals("REPLIED", trace.turns.single().status)
        assertEquals(2, flaky.built) // each attempt starts from a fresh harness
        assertFalse(trace.infraError)
        assertEquals(1, trace.toJson().getJSONArray("failed_attempts").length())
    }

    @Test fun alwaysThrowingStopsAfterThreeAttemptsAndKeepsClassAndMessage() = runBlocking {
        val flaky = Flaky(List(5) { IllegalStateException("boom $it") })
        val (r, _) = runner(EvalFakeModel(), harness = flaky.factory)
        val trace = r.run(task(oneTurn))
        assertEquals(3, flaky.calls)
        val turn = trace.turns.single()
        assertEquals("FAILED", turn.status)
        assertEquals("", turn.reply)
        assertEquals("IllegalStateException: boom 2", turn.failure)
        assertEquals(listOf("IllegalStateException: boom 0", "IllegalStateException: boom 1", "IllegalStateException: boom 2"), trace.failedAttempts)
        assertFalse(trace.infraError)
    }

    @Test fun messageIsCutAt300CharsAndAMissingMessageKeepsTheClass() {
        assertEquals("IllegalStateException: " + "x".repeat(300), describe(IllegalStateException("x".repeat(400))))
        assertEquals("IllegalStateException", describe(IllegalStateException()))
    }

    @Test fun cancellationPropagatesWithoutARerun() {
        val flaky = Flaky(listOf(CancellationException("stop")))
        val (r, _) = runner(EvalFakeModel(), harness = flaky.factory)
        assertThrows(CancellationException::class.java) { runBlocking { r.run(task(oneTurn)) } }
        assertEquals(1, flaky.calls)
    }

    @Test fun aRerunRestartsAtTurnOneWithAFreshConversation() = runBlocking {
        val flaky = Flaky(listOf(null, IllegalStateException("late")))
        val (r, _) = runner(EvalFakeModel(), harness = flaky.factory)
        val trace = r.run(task(line("flaky-2", "NONE", """[{"source":"NONE","user":"One"},{"source":"NONE","user":"Two"}]""")))
        assertEquals(listOf("IllegalStateException: late"), trace.failedAttempts)
        assertEquals(listOf("One", "Two"), trace.turns.map { it.user }) // the rerun's own turns, from turn 1
        assertEquals("ok Two", trace.reply)
        assertEquals(4, flaky.calls)
    }

    @Test fun replayMissIsInfraAndNeverRerun() = runBlocking {
        val (r, _) = runner(EvalFakeModel(passes = listOf(EvalFakeModel.call("x"), EvalFakeModel.text("offline"), EvalFakeModel.text("offline"))))
        val trace = r.run(task(line("web-miss", "WEB", """[{"source":"WEB","user":"What is new?"}]""")))
        assertTrue(trace.infraError)
        assertTrue(trace.failedAttempts.isEmpty())
    }

    @Test fun aCleanRunHasNoFailedAttemptsField() = runBlocking {
        val (r, _) = runner(EvalFakeModel(chatReply = "ok"))
        val trace = r.run(task(oneTurn))
        assertTrue(trace.failedAttempts.isEmpty())
        assertFalse(trace.toJson().has("failed_attempts"))
    }
}
