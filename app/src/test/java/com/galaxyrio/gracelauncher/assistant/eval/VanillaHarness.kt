package com.galaxyrio.gracelauncher.assistant.eval

import com.galaxyrio.gracelauncher.assistant.ChatSource
import com.galaxyrio.gracelauncher.assistant.ChatTurn
import com.galaxyrio.gracelauncher.assistant.NewsStatus
import com.galaxyrio.gracelauncher.assistant.PassSpec
import com.galaxyrio.gracelauncher.assistant.PdfPageData
import com.galaxyrio.gracelauncher.assistant.PdfPreparation
import com.galaxyrio.gracelauncher.assistant.SourceFollowUp
import com.galaxyrio.gracelauncher.assistant.TavilySearch
import com.galaxyrio.gracelauncher.assistant.TurnRequest
import com.galaxyrio.gracelauncher.assistant.TurnResult
import com.galaxyrio.gracelauncher.assistant.TurnSink
import com.galaxyrio.gracelauncher.assistant.TurnStatus
import com.galaxyrio.gracelauncher.assistant.WebSource
import com.galaxyrio.gracelauncher.assistant.WikipediaReader
import com.galaxyrio.gracelauncher.assistant.estimateTokens
import com.galaxyrio.gracelauncher.assistant.historyMessages
import com.galaxyrio.gracelauncher.assistant.truncateToTokens
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ToolCall
import java.time.Instant
import org.json.JSONObject

/**
 * Eval-only floor (never shipped): a plain system prompt, raw provider-order evidence cut to a fixed size, the same tools,
 * one search then one tool-free answer. No recovery, text cleanup, ranking, keyword matching, citation check or evidence
 * selection: whatever the model writes is the reply. Any harness worth shipping must beat this.
 */
internal class VanillaHarness(private val c: EvalContext) : EvalHarness {
    private fun system(extra: String = "") =
        "You are a helpful assistant. Today is ${Instant.ofEpochMilli(c.clock()).atZone(c.zone).toLocalDate()}.$extra"

    private fun text(m: Message) = m.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }

    /** Newest complete turns that fit [HISTORY_TOKENS]; older ones are dropped, never summarized. */
    private fun history(request: TurnRequest): List<ChatTurn> {
        val eligible = request.history.filter { it.complete && it.inContext }
        var used = 0
        return eligible.reversed().takeWhile { used += estimateTokens(it.request) + estimateTokens(it.response); used <= HISTORY_TOKENS }.reversed()
    }

    private fun memoryBlock(request: TurnRequest) = if (request.memory.isEmpty()) "" else
        truncateToTokens("\nNotes about the user:\n" + request.memory.joinToString("\n") { "- ${it.subject}: ${it.body}" }, MEMORY_TOKENS)

    override suspend fun run(request: TurnRequest, sink: TurnSink): TurnResult {
        request.attachment?.let { return attachment(request, it, sink) }
        val past = history(request)
        if (request.allowSourceFollowUp) {
            val resolved = SourceFollowUp.resolve(request.text, request.history) as? SourceFollowUp.Resolved
            if (resolved != null) {
                val evidence = SourceFollowUp.evidence(resolved.sources, resolved.numbers, EVIDENCE_TOKENS)
                sink.onResolved(resolved.type, resolved.sources, resolved.numbers)
                return done(c.model.savedText(system(), past, "$evidence\n\nQuestion: ${request.text}"), resolved.sources, sink)
            }
        }
        return when {
            request.source == ChatSource.WEB -> web(request, past, sink)
            request.source == ChatSource.WIKIPEDIA -> wikipedia(request, past, sink)
            request.source.name.startsWith("NEWS") -> news(request, past, sink)
            else -> {
                val memory = memoryBlock(request)
                if (memory.isNotEmpty()) sink.onMemoryUsed()
                done(c.model.chat(system(memory), past, request.text) { sink.onResponse(it) }, emptyList(), sink)
            }
        }
    }

    private suspend fun done(reply: String, sources: List<WebSource>, sink: TurnSink): TurnResult {
        sink.onResponse(reply)
        return TurnResult(reply, sources, TurnStatus.REPLIED)
    }

    private fun toolMessage(calls: List<ToolCall>, result: String) =
        Message.tool(Contents.of(calls.map { Content.ToolResponse(it.name, mapOf("results" to result)) }))

    private suspend fun web(request: TurnRequest, past: List<ChatTurn>, sink: TurnSink): TurnResult {
        val sys = system(" You can search the web with search_web when you need current or external facts.")
        val first = c.model.pass(PassSpec(true, false, true, sys, historyMessages(past), Message.user(request.text)))
        val call = first.toolCalls.firstOrNull { it.name == "search_web" }
        if (call == null) return done(text(first), emptyList(), sink)
        val query = call.arguments["query"]?.toString().orEmpty()
        val sources = rawResults(query)
        sink.onDetails(sources, "")
        val evidence = sources.mapIndexed { i, s -> "[${i + 1}] ${s.title} (${s.url})\n${s.content}" }.joinToString("\n\n")
        val last = c.model.pass(PassSpec(false, false, false, sys, historyMessages(past) + Message.user(request.text) + first,
            toolMessage(first.toolCalls, truncateToTokens(evidence, EVIDENCE_TOKENS))))
        return done(text(last), sources, sink)
    }

    /** The request is built like the app's so the recorded replay keys match; the results are NOT ranked, filtered or cleaned. */
    private suspend fun rawResults(query: String): List<WebSource> {
        val request = JSONObject().put("query", query).put("search_depth", "basic").put("max_results", TavilySearch.MAX_PROVIDER_RESULTS)
            .put("chunks_per_source", 2).put("include_answer", false).put("include_raw_content", false).put("include_images", false)
            .put("include_published_date", true)
        val params = TavilySearch.resolveSearchParams(query)
        params.topic?.let { request.put("topic", it) }
        params.timeRange?.let { request.put("time_range", it) }
        params.country?.let { request.put("country", it) }
        val results = JSONObject(c.tavily(request.toString())).optJSONArray("results") ?: return emptyList()
        return (0 until minOf(results.length(), RESULTS)).map { i ->
            val r = results.getJSONObject(i)
            WebSource(r.optString("title"), r.optString("url"), r.optString("content").take(CONTENT_CHARS), r.optString("published_date").ifBlank { null })
        }
    }

    private suspend fun wikipedia(request: TurnRequest, past: List<ChatTurn>, sink: TurnSink): TurnResult {
        val sys = system(" Use the Wikipedia tools to look up facts before answering.")
        val reader = WikipediaReader(c.wikipedia)
        val transcript = historyMessages(past).toMutableList()
        var next = Message.user(request.text)
        var first = true
        var page: com.galaxyrio.gracelauncher.assistant.WikipediaPage? = null
        val sources = mutableListOf<WebSource>()
        repeat(2) {
            val reply = c.model.pass(PassSpec(true, true, first, sys, transcript.toList(), next))
            val call = reply.toolCalls.firstOrNull() ?: return done(text(reply), sources, sink)
            transcript += next; transcript += reply
            val evidence = try {
                if (call.name == "query_wikipedia") {
                    val d = reader.discover(call.arguments["topic"].toString(), call.arguments["lang"].toString(), call.arguments["focus"].toString())
                    page = d.page
                    d.lead?.let { sources += it }
                    (listOfNotNull(d.lead?.content) + d.headings.map { "section ${it.id}: ${it.title}" }).joinToString("\n")
                } else {
                    val ids = (call.arguments["sections"] as? List<*>)?.map { it.toString() }.orEmpty()
                    val read = reader.read(requireNotNull(page), ids, call.arguments["focus"].toString(), EVIDENCE_TOKENS)
                    read.mapNotNull { it.source }.also { sources += it }.joinToString("\n\n") { it.content }
                }
            } catch (e: com.galaxyrio.gracelauncher.assistant.WebSearchFailure) { "Lookup failed." }
            sink.onDetails(sources.toList(), "")
            next = toolMessage(reply.toolCalls, truncateToTokens(evidence, EVIDENCE_TOKENS))
            first = false
        }
        val last = c.model.pass(PassSpec(false, true, false, sys, transcript.toList(), next))
        return done(text(last), sources, sink)
    }

    /** No matching: the newest archive items, as they are. */
    private suspend fun news(request: TurnRequest, past: List<ChatTurn>, sink: TurnSink): TurnResult {
        val result = c.news.ensureFresh(0)
        val items = result.items.sortedByDescending { it.publishedAtMs }.take(NEWS_ITEMS)
        val sources = items.map { WebSource(it.title, it.link, it.description, provider = request.source) }
        sink.onNews(sources, NewsStatus.Cached(result.updatedAtMs))
        val evidence = items.mapIndexed { i, n -> "[${i + 1}] ${n.title} (${n.publisher})\n${n.description}" }.joinToString("\n\n")
        return done(c.model.chat(system(), past, "News items:\n$evidence\n\nQuestion: ${request.text}") { sink.onResponse(it) }, sources, sink)
    }

    private suspend fun attachment(request: TurnRequest, input: com.galaxyrio.gracelauncher.assistant.AttachmentAnswerInput, sink: TurnSink): TurnResult {
        val prepared = request.prepared ?: input.prepare()
        var reply = ""
        try {
            val pdf = prepared.pdf as? PdfPreparation.Ready
            val body = pdf?.pages?.filterIsInstance<PdfPageData.OcrText>()?.joinToString("\n\n") { "Page ${it.number}:\n${it.text}" } ?: prepared.text
            val document = truncateToTokens(body, DOCUMENT_TOKENS)
            c.model.attachment(system(), emptyList(), false) { session ->
                reply = session.send(listOf(Content.Text("Document:\n$document\n\nRequest: ${request.text}"))) { sink.onResponse(it) }
            }
        } finally { if (request.prepared == null) prepared.close() }
        return done(reply, emptyList(), sink)
    }

    private companion object {
        const val HISTORY_TOKENS = 1000
        const val MEMORY_TOKENS = 400
        const val EVIDENCE_TOKENS = 1400
        const val DOCUMENT_TOKENS = 1500
        const val RESULTS = 3
        const val CONTENT_CHARS = 800
        const val NEWS_ITEMS = 5
    }
}
