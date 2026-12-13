package com.galaxyrio.gracelauncher.assistant

import com.galaxyrio.gracelauncher.assistant.memory.MEMORY_BLOCK_MAX_TOKENS
import com.galaxyrio.gracelauncher.assistant.memory.MemoryEntry
import com.galaxyrio.gracelauncher.assistant.memory.buildMemoryBlock
import com.galaxyrio.gracelauncher.assistant.memory.systemWithMemory
import com.google.ai.edge.litertlm.Message
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** Which sources a turn uses; derived from the chip and any "source N" follow-up. */
internal class TurnFlags(val health: Boolean, val news: Boolean, val web: Boolean) {
    /** Health and News evidence (<=1,800 / <=2,860 tokens) share the Web reserve. */
    val reserve get() = web || health || news

    companion object {
        fun of(source: ChatSource, followUp: SourceFollowUp.Outcome?) = TurnFlags(
            health = source == ChatSource.HEALTH && followUp !is SourceFollowUp.Resolved,
            news = source.isNews && followUp !is SourceFollowUp.Resolved,
            web = (source != ChatSource.NONE && source != ChatSource.HEALTH && !source.isNews) || followUp is SourceFollowUp.Resolved,
        )
    }
}

/**
 * One in-scope turn. [history] is every chat turn, oldest first: the engine rolls the eligible ones into the context budget.
 * For an attachment turn it is the already rolled context. [memory] is the saved entries; [memoryQuery] is the label the recall
 * block matches (defaults to [text]).
 */
internal class TurnRequest(
    val source: ChatSource,
    val text: String,
    val history: List<ChatTurn> = emptyList(),
    val memory: List<MemoryEntry> = emptyList(),
    val memoryQuery: String = text,
    val attachment: AttachmentAnswerInput? = null,
    val prepared: PreparedAttachmentAnswer? = null,
    val summary: Boolean = false,
    val allowSourceFollowUp: Boolean = true,
    val skipContext: Boolean = false,
)

/** Everything a turn shows or changes outside the model; implementations decide threading and staleness checks. */
internal interface TurnSink {
    suspend fun onResponse(text: String)
    suspend fun onDetails(sources: List<WebSource>, warning: String) {}
    /** A "source N" follow-up re-shows saved cards under their original [numbers]. */
    suspend fun onResolved(provider: ChatSource, sources: List<WebSource>, numbers: List<Int>) {}
    suspend fun onNews(sources: List<WebSource>, status: NewsStatus) {}
    suspend fun onNewsEmpty(message: String) {}
    suspend fun onMemoryUsed() {}
    suspend fun onContextRolled(ids: Set<Long>) {}
    fun onEvidenceSelected(supplied: PreparedAttachmentAnswer) {}
}

/** REPLIED: the final text went through [TurnSink.onResponse]. NOTICE: [TurnResult.reply] is a fixed refusal. HANDLED: the sink already got the outcome. */
internal enum class TurnStatus { REPLIED, NOTICE, HANDLED }

internal class TurnResult(
    val reply: String, val sources: List<WebSource>, val status: TurnStatus, val wikipediaSummaryGenerated: Boolean = false,
)

internal class TurnPlan(val history: List<ChatTurn>, val block: String, val webBudget: Int)

/** History a network-tool (Web/Wikipedia) pass may see: no Notes turns, no turns whose answer may repeat saved memory. */
internal fun networkHistory(history: List<ChatTurn>) = history.filter { it.source != ChatSource.NOTES && !it.usedMemory && !it.attachmentOrigin }

/**
 * Android-free runner of one in-scope turn (NONE chat, Web, Wikipedia, News, "source N", memory-aware replies, attachment Q&A).
 * Network is reachable only through [tavily] and [wikipedia], only for an explicitly selected Web/Wikipedia/News source, and the
 * query built from the request never contains history, memory or attachment text. Frozen port (harness-loop).
 */
internal class AssistantTurnEngine(
    private val model: TurnModel,
    private val tavily: TavilyTransport,
    private val wikipedia: WikipediaTransport,
    private val news: NewsRepository,
    private val string: (Int) -> String,
    private val clock: () -> Long,
    private val zone: ZoneId,
    private val selected: AssistantModel,
) {
    private val notices = TurnNotices(string)
    private val search: suspend (String) -> List<WebSource> = { query -> TavilySearch.search(query, tavily) }

    /** The shared budget plan (also used by the controller for Health, Notes and regional cards). Null = the message cannot fit. */
    suspend fun plan(request: TurnRequest, flags: TurnFlags, sink: TurnSink): TurnPlan? {
        val inputBudget = CHAT_INPUT_TOKENS - if (flags.reserve) WEB_CONTEXT_TOKENS else 0
        val inputTokens = estimateTokens(request.text)
        if (inputTokens > inputBudget) return null
        // The prefetch block (<=400 tokens) comes out of the history share; evidence budgets are unchanged.
        val historyBudget = historyContextTokens(inputTokens, flags.reserve)
        val block = if (request.skipContext) "" else memoryBlock(request, minOf(MEMORY_BLOCK_MAX_TOKENS, historyBudget / 2))
        val blockTokens = estimateTokens(block)
        if (blockTokens > 0) sink.onMemoryUsed()
        val history = if (request.skipContext) emptyList() else {
            val (kept, removed) = rollContext(request.history.filter { it.complete && it.inContext }, historyBudget - blockTokens)
            if (removed.isNotEmpty()) sink.onContextRolled(removed)
            kept
        }
        val webBudget = if (flags.web || flags.news) minOf(MAX_WEB_CONTEXT_TOKENS,
            CHAT_INPUT_TOKENS - inputTokens - usedHistoryTokens(history) - blockTokens) else 0
        return TurnPlan(history, block, webBudget)
    }

    /** Prefetch block for tool-free passes; "" on any failure so memory can never break a reply. Built fresh per turn, never stored. */
    private fun memoryBlock(request: TurnRequest, maxTokens: Int): String =
        if (maxTokens <= 0) "" else runCatching { buildMemoryBlock(request.memoryQuery, request.memory, clock(), zone, maxTokens) }.getOrDefault("")

    suspend fun run(request: TurnRequest, sink: TurnSink): TurnResult {
        val out = RecordingSink(sink)
        request.attachment?.let { return runAttachment(request, it, out) }
        require(request.source != ChatSource.PHOTOS)
        // "source N" is resolved here from RAM, never by Gemma: no search, no network, whatever the chip says.
        val followUp = if (request.allowSourceFollowUp) SourceFollowUp.resolve(request.text, request.history) else null
        notices.followUpRefusal(followUp)?.let { return TurnResult(it, emptyList(), TurnStatus.NOTICE) }
        require(followUp != null || (request.source != ChatSource.HEALTH && request.source != ChatSource.NOTES)) { "Out-of-scope source" }
        val flags = TurnFlags.of(request.source, followUp)
        val plan = plan(request, flags, out) ?: return TurnResult(MESSAGE_TOO_LONG, emptyList(), TurnStatus.NOTICE)
        var wikipediaSummaryGenerated = false
        if (followUp is SourceFollowUp.Resolved) {
            wikipediaSummaryGenerated = SourceFollowUp.answer(
                request.text, plan.history, followUp, plan.webBudget,
                unverifiedReply = notices.sourceUnverified, unverifiedWarning = notices.sourceWarning,
                infer = { system, h, content ->
                    requireNotNull(cleanModelText(model.savedText(systemWithMemory(modelSavedInstructions(selected, system), plan.block), h, content))) {
                        "Chat produced tool-call text"
                    }
                },
                onResolved = out::onResolved, onDetails = out::onDetails, onResponse = out::onResponse,
            )
        } else if (flags.news) {
            val newsTurn = NewsTurn(news, search, clock, zone, noNewsMessage = notices.newsUnavailable,
                noRegionMessage = notices.newsRegionEmpty(request.source))
            val ran = newsTurn.run(request.text, plan.webBudget, out::onNews,
                { system, evidence -> model.chatReply(systemWithMemory(modelNewsInstructions(selected, system), plan.block), plan.history, evidence, out::onResponse) },
                out::onNewsEmpty, request.source.newsRegion)
            if (!ran) return TurnResult("", out.sources, TurnStatus.HANDLED)
        } else if (flags.web) {
            wikipediaSummaryGenerated = webTurn(request.text, plan.history, search, out::onDetails, plan.webBudget, request.source,
                { WikipediaReader(wikipedia) }, plan.block, out::onResponse)
        } else {
            model.chatReply(systemWithMemory(CHAT_INSTRUCTIONS, plan.block), plan.history, request.text, out::onResponse)
        }
        return TurnResult(out.reply, out.sources, TurnStatus.REPLIED, wikipediaSummaryGenerated)
    }

    /**
     * Web/Wikipedia manual tool loop ([runWebTurn]). [memoryBlock] reaches only tool-free passes.
     * True means a nonblank final Wikipedia response with current-turn sources.
     */
    suspend fun webTurn(
        text: String, history: List<ChatTurn>, search: suspend (String) -> List<WebSource>,
        onDetails: suspend (List<WebSource>, String) -> Unit, webBudget: Int, source: ChatSource,
        wikipediaReader: () -> WikipediaReader, memoryBlock: String, onResponse: suspend (String) -> Unit,
    ): Boolean {
        check(history.none { it.attachmentOrigin })
        return runWebTurn(
            WebTurnEnv(selected, string, { ZonedDateTime.ofInstant(Instant.ofEpochMilli(clock()), zone) }, model::pass),
            // Notes and memory-derived history must not influence a third-party search query.
            text, history, historyMessages(networkHistory(history)), search, onDetails, webBudget, source, wikipediaReader, memoryBlock, onResponse,
        )
    }

    /** Fresh tool-free conversation; no raw evidence in replay. Never any network. */
    private suspend fun runAttachment(request: TurnRequest, input: AttachmentAnswerInput, sink: RecordingSink): TurnResult {
        val owned = request.prepared == null
        val prepared = request.prepared ?: prepareAttachmentAnswer(input, selected, 0, PreparedPdfAnswerCache()) { true }
        try {
            attachmentContents(request.text, prepared)
            val history = if (prepared.imageTga != null) emptyList() else request.history.filter { it.attachmentOrigin }
            model.attachment(ATTACHMENT_ANSWER_SYSTEM, history, vision = prepared.imageTga != null) { session ->
                val imageReserve = if (prepared.imageTga != null) 1024 else 0
                dispatchAttachmentRequest(session::tokenCount, request.text, prepared, imageReserve,
                    allowPdfExcerpts = !request.summary, onEvidenceSelected = sink::onEvidenceSelected) { contents ->
                    sink.onResponse(requireNotNull(cleanModelText(session.send(contents, sink::onResponse))))
                }
            }
        } finally { if (owned) prepared.close() }
        return TurnResult(sink.reply, sink.sources, TurnStatus.REPLIED)
    }

    /** Remembers the last response and card list for [TurnResult]; forwards everything unchanged. */
    private class RecordingSink(private val sink: TurnSink) : TurnSink {
        var reply = ""
        var sources: List<WebSource> = emptyList()
        override suspend fun onResponse(text: String) { reply = text; sink.onResponse(text) }
        override suspend fun onDetails(sources: List<WebSource>, warning: String) { this.sources = sources; sink.onDetails(sources, warning) }
        override suspend fun onResolved(provider: ChatSource, sources: List<WebSource>, numbers: List<Int>) { this.sources = sources; sink.onResolved(provider, sources, numbers) }
        override suspend fun onNews(sources: List<WebSource>, status: NewsStatus) { this.sources = sources; sink.onNews(sources, status) }
        override suspend fun onNewsEmpty(message: String) = sink.onNewsEmpty(message)
        override suspend fun onMemoryUsed() = sink.onMemoryUsed()
        override suspend fun onContextRolled(ids: Set<Long>) = sink.onContextRolled(ids)
        override fun onEvidenceSelected(supplied: PreparedAttachmentAnswer) = sink.onEvidenceSelected(supplied)
    }
}
