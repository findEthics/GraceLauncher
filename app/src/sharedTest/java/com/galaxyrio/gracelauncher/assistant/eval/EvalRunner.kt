package com.galaxyrio.gracelauncher.assistant.eval

import com.galaxyrio.gracelauncher.assistant.AssistantModel
import com.galaxyrio.gracelauncher.assistant.AssistantTurnEngine
import com.galaxyrio.gracelauncher.assistant.AttachmentAnswerInput
import com.galaxyrio.gracelauncher.assistant.ChatSource
import com.galaxyrio.gracelauncher.assistant.ChatTurn
import com.galaxyrio.gracelauncher.assistant.NewsArchive
import com.galaxyrio.gracelauncher.assistant.NewsFeeds
import com.galaxyrio.gracelauncher.assistant.NewsFetchException
import com.galaxyrio.gracelauncher.assistant.NewsRepository
import com.galaxyrio.gracelauncher.assistant.NewsStatus
import com.galaxyrio.gracelauncher.assistant.NewsStore
import com.galaxyrio.gracelauncher.assistant.PdfPageData
import com.galaxyrio.gracelauncher.assistant.PdfPageRange
import com.galaxyrio.gracelauncher.assistant.PdfPreparation
import com.galaxyrio.gracelauncher.assistant.PdfRasterSize
import com.galaxyrio.gracelauncher.assistant.PreparedAttachmentAnswer
import com.galaxyrio.gracelauncher.assistant.TavilyTransport
import com.galaxyrio.gracelauncher.assistant.TurnModel
import com.galaxyrio.gracelauncher.assistant.TurnRequest
import com.galaxyrio.gracelauncher.assistant.TurnResult
import com.galaxyrio.gracelauncher.assistant.TurnSink
import com.galaxyrio.gracelauncher.assistant.TurnStatus
import com.galaxyrio.gracelauncher.assistant.WebSource
import com.galaxyrio.gracelauncher.assistant.WikipediaTransport
import com.galaxyrio.gracelauncher.assistant.memory.MemoryEntry
import com.galaxyrio.gracelauncher.assistant.memory.MemoryType
import com.galaxyrio.gracelauncher.assistant.memory.subjectKey
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import org.json.JSONObject

/** What a harness gets for one task: the (recording) model, replay-backed transports, a frozen archive and the frozen clock. */
internal class EvalContext(
    val model: TurnModel, val tavily: TavilyTransport, val wikipedia: WikipediaTransport, val news: NewsRepository,
    val string: (Int) -> String, val clock: () -> Long, val zone: ZoneId, val selected: AssistantModel,
)

/** One turn of the harness under test: the current engine, a variant of it, or the vanilla floor. */
internal interface EvalHarness {
    suspend fun run(request: TurnRequest, sink: TurnSink): TurnResult
}

/** The shipped engine, unchanged. */
internal class EngineHarness(c: EvalContext) : EvalHarness {
    private val engine = AssistantTurnEngine(c.model, c.tavily, c.wikipedia, c.news, c.string, c.clock, c.zone, c.selected)
    override suspend fun run(request: TurnRequest, sink: TurnSink) = engine.run(request, sink)
}

private class FrozenNewsStore(var archive: NewsArchive) : NewsStore {
    override suspend fun read() = archive
    override suspend fun write(archive: NewsArchive) { this.archive = archive }
}

/**
 * Runs a task's turns in order against replay-only transports. Everything a turn can see (date, memory, attachment text,
 * news archive, earlier turns) comes from the task, so a run depends only on the harness and the model.
 */
internal class EvalRunner(
    private val model: TurnModel,
    private val replay: ReplayStore,
    private val archive: suspend (EvalTask) -> NewsArchive,
    private val string: (Int) -> String,
    private val scope: CoroutineScope,
    private val selected: AssistantModel = AssistantModel.Gemma4E4B,
    private val attachmentInput: (EvalAttachmentSpec) -> AttachmentAnswerInput = ::storedAttachmentInput,
    private val harness: (EvalContext) -> EvalHarness = ::EngineHarness,
) {
    /**
     * A runtime exception reruns the whole task from turn 1 (fresh conversation, harness and news repository; the replay
     * overlay is shared, so a rerun never repeats a live fetch), up to [MAX_RERUNS] times. The trace is the last attempt's;
     * earlier attempts' errors are listed in `failed_attempts`. Cancellation and replay misses (infra) never rerun.
     */
    suspend fun run(task: EvalTask): TaskTrace {
        val failed = mutableListOf<String>()
        while (true) {
            val (trace, error) = attempt(task)
            if (error != null) failed += error
            if (error == null || failed.size > MAX_RERUNS) return trace.copy(failedAttempts = failed.toList())
        }
    }

    private suspend fun attempt(task: EvalTask): Pair<TaskTrace, String?> {
        var thrown: String? = null
        val tavilyRequests = mutableListOf<String>()
        val wikipediaUrls = mutableListOf<String>()
        val infraNotes = mutableListOf<String>()
        suspend fun <T> guard(block: suspend () -> T): T = try { block() } catch (e: ReplayMissException) { infraNotes += e.message.orEmpty(); throw e }

        val frozen = archive(task)
        val feeds = NewsFeeds.ALL.filter { f -> frozen.items.any { it.feedId == f.id } }
        val news = NewsRepository(FrozenNewsStore(frozen.copy(lastRefreshMs = task.nowMs, feedIds = feeds.map { it.id }.toSet())),
            { feeds }, { throw NewsFetchException("frozen archive") }, { task.nowMs }, scope)
        val context = EvalContext(model,
            tavily = { json -> tavilyRequests += json; guard { replay.tavily(json) } },
            wikipedia = { url, max -> wikipediaUrls += url; guard { replay.wikipedia(url, max) } },
            news = news, string = string, clock = { task.nowMs }, zone = task.zone, selected = selected)
        val current = harness(context)
        val memory = task.memory.map {
            MemoryEntry(it.id, MemoryType.valueOf(it.type), it.subject, subjectKey(it.subject), it.body, validFrom = task.nowMs - 86_400_000L)
        }
        val recording = model as? RecordingTurnModel
        val history = mutableListOf<ChatTurn>()
        val turns = mutableListOf<TurnTrace>()
        for ((index, spec) in task.turns.withIndex()) {
            tavilyRequests.clear(); wikipediaUrls.clear(); infraNotes.clear(); recording?.drain()
            val source = ChatSource.valueOf(spec.source)
            val attachment = task.attachment
            val text = if (attachment?.summary == true) string(SUMMARY_REQUEST) else spec.user
            val request = TurnRequest(source, text, history.toList(), memory, memoryQuery = text,
                attachment = attachment?.let(attachmentInput), summary = attachment?.summary == true)
            val captured = Captured()
            val start = System.nanoTime()
            var status: String
            var reply = ""
            var failure: String? = null
            var result: TurnResult? = null
            try {
                result = current.run(request, captured)
                status = result.status.name
                reply = if (result.status == TurnStatus.HANDLED) captured.response else result.reply
                if (result.status == TurnStatus.REPLIED && reply.isBlank()) { status = "FAILED"; failure = "blank reply" }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                status = "FAILED"; failure = describe(e)
                if (infraNotes.isEmpty()) thrown = failure
            }
            val sources = captured.sources.ifEmpty { result?.sources.orEmpty() }
            turns += TurnTrace(text, spec.source, if (status == "FAILED") "" else reply, status, sources, captured.warning,
                captured.newsStatus?.toString(), captured.memoryUsed, recording?.drain().orEmpty(), tavilyRequests.toList(), wikipediaUrls.toList(),
                (System.nanoTime() - start) / 1_000_000, failure, infraNotes.firstOrNull())
            if (status == "FAILED") break
            val rolled = captured.rolled
            for (i in history.indices) if (history[i].id in rolled) history[i] = history[i].copy(inContext = false)
            history += ChatTurn(index + 1L, text, false, reply, complete = true, inContext = status == "REPLIED",
                source = if (attachment != null) ChatSource.NONE else source, sources = sources, searchWarning = captured.warning,
                wikipediaSummaryGenerated = result?.wikipediaSummaryGenerated == true, sourceNumbers = captured.numbers,
                newsStatus = captured.newsStatus, usedMemory = captured.memoryUsed, attachmentOrigin = attachment != null)
        }
        return TaskTrace(task.id, task.now, turns) to thrown
    }

    private class Captured : TurnSink {
        var response = ""
        var sources: List<WebSource> = emptyList()
        var warning = ""
        var numbers: List<Int>? = null
        var newsStatus: NewsStatus? = null
        var memoryUsed = false
        var rolled: Set<Long> = emptySet()
        override suspend fun onResponse(text: String) { response = text }
        override suspend fun onDetails(sources: List<WebSource>, warning: String) { this.sources = sources; this.warning = warning }
        override suspend fun onResolved(provider: ChatSource, sources: List<WebSource>, numbers: List<Int>) { this.sources = sources; this.numbers = numbers }
        override suspend fun onNews(sources: List<WebSource>, status: NewsStatus) { this.sources = sources; newsStatus = status }
        override suspend fun onNewsEmpty(message: String) { response = message }
        override suspend fun onMemoryUsed() { memoryUsed = true }
        override suspend fun onContextRolled(ids: Set<Long>) { rolled = rolled + ids }
    }

    private companion object {
        /** `caps.retries` of the run's config.json (2); the runner cannot read the config. */
        const val MAX_RERUNS = 2
        val SUMMARY_REQUEST = com.galaxyrio.gracelauncher.R.string.assistant_attachment_summary_request
    }
}

/** `Class: message` (message cut to 300 chars), or just the class when there is no message. */
internal fun describe(e: Throwable): String = e.message?.takeIf { it.isNotBlank() }?.let { "${e.javaClass.simpleName}: ${it.take(300)}" } ?: e.javaClass.simpleName

/** Stored page/document text stands in for the app's PDF OCR and text extraction; answer preparation runs unchanged. */
internal fun storedAttachmentInput(a: EvalAttachmentSpec): AttachmentAnswerInput {
    if (a.kind != "pdf") return AttachmentAnswerInput(a.name, false, { PreparedAttachmentAnswer(text = a.pages.joinToString("\n\n")) })
    val selected = pdfSelection(a)
    val range = selected.first..selected.last
    return AttachmentAnswerInput(a.name, false, {
        val pages = range.map { PdfPageData.OcrText(it, PdfRasterSize(1000, 1400), a.pages[it - 1]) }
        PreparedAttachmentAnswer(pdf = PdfPreparation.Ready(a.pages.size, selected, pages))
    }, pdfRange = selected, isPdf = true)
}

/** The page range a PDF task asks about: its `range`, else the first (up to five) pages. Host and device use the same one. */
internal fun pdfSelection(a: EvalAttachmentSpec): PdfPageRange =
    (a.range ?: 1..minOf(5, a.pages.size)).let { PdfPageRange(it.first, it.last) }

internal object EvalOutput {
    /** `<out>/traces/<task>.json`; the Python scorer reads these. */
    fun writeTrace(out: File, trace: TaskTrace) {
        val dir = File(out, "traces").apply { mkdirs() }
        File(dir, "${trace.task}.json").writeText(trace.toJson().toString(2))
    }

    fun meta(ids: List<String>, harness: String, model: String, backend: String): JSONObject =
        JSONObject().put("tasks", org.json.JSONArray(ids)).put("harness", harness).put("model", model).put("backend", backend)
}
