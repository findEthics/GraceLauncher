package com.galaxyrio.gracelauncher.assistant

import com.galaxyrio.gracelauncher.R
import com.google.ai.edge.litertlm.Message
import java.text.BreakIterator
import java.time.ZonedDateTime
import java.util.Locale

// Mutable (harness-loop allowlist): evidence building, history replay and fixed notices.
internal fun historySourceTokens(history: List<ChatTurn>, turn: ChatTurn): Int {
    if (turn.source == ChatSource.NOTES) {
        if (turn != history.lastOrNull { it.source == ChatSource.NOTES && !it.action }) return 48
        return minOf(480, (MAX_HISTORY_CONTEXT_TOKENS - estimateTokens(turn.modelRequest) - estimateTokens(turn.response) - 96).coerceAtLeast(0))
    }
    if (turn != history.lastOrNull { it.sources.isNotEmpty() && !it.action }) return 48
    if (turn.source != ChatSource.WEB) return 120
    val desired = maxOf(120, minOf(480, turn.sources.size * 48))
    val available = MAX_HISTORY_CONTEXT_TOKENS - estimateTokens(turn.modelRequest) -
        estimateTokens(turn.response) - 96
    return minOf(desired, available.coerceAtLeast(0))
}

internal fun historyResponse(turn: ChatTurn, sourceTokens: Int = 120): String {
    if (turn.source == ChatSource.NOTES) {
        val proposals = turn.notesProposals.joinToString("\n") { p ->
            val state = when (p.state) {
                NotesProposal.State.ADDED -> "added"
                NotesProposal.State.DISMISSED -> "dismissed"
                NotesProposal.State.FAILED -> "failed, not confirmed"
                else -> "proposed, not added"
            }
            "${if (p.todo) "To-do" else "Note"}: $state — ${p.text}"
        }
        val summary = "[Earlier Notes data — may be outdated]\n" + proposals + "\n" + turn.notesData?.evidence.orEmpty()
        return turn.response + "\n" + boundedNotesEvidence(summary, sourceTokens)
    }
    if (turn.source == ChatSource.WIKIPEDIA) {
        val attribution = if (turn.sources.isEmpty()) "" else "\nWikipedia contributors; " +
            (if (turn.showWikipediaSummaryAttribution) "generated/adapted; " else "") + "CC BY-SA 4.0."
        return "[Wikipedia; past-turn evidence only" +
            (if (turn.searchWarning.isNotBlank()) "; retrieval warning" else "") + "] " + turn.response + attribution +
            turn.sources.mapIndexed { index, item -> "[${turn.number(index)}]" + truncateToTokens(item.title, sourceTokens / maxOf(1, turn.sources.size) - 4) }.joinToString(";")
    }
    if (turn.source == ChatSource.HEALTH) return "[Health reply from earlier retrieved data; may be outdated] " + turn.response
    val prefix = (if (turn.searchWarning.isNotBlank()) "[Web search failed; unverified offline reply] " else "") +
        if (turn.action) "Action result: " else ""
    if (turn.sources.isEmpty() || turn.action) return prefix + turn.response
    val labels = turn.sources.indices.map { "[${turn.number(it)}]" }
    val heading = "\nSources: "
    val domains = turn.sources.map { source ->
        val host = runCatching { java.net.URI(source.url).host }.getOrNull().orEmpty()
        if (host.isEmpty()) "" else " ($host)"
    }
    // Keep domains intact: a truncated hostname can point a follow-up at the wrong source.
    val titleTokens = (sourceTokens - estimateTokens(prefix) - heading.length -
        labels.sumOf { it.length } - domains.sumOf { estimateTokens(it) } - (labels.size - 1)) / labels.size
    val footnote = if (titleTokens <= 0) "" else turn.sources.mapIndexed { index, source ->
        labels[index] + tokenPrefix(source.title, titleTokens) + domains[index]
    }.joinToString(";", prefix = heading)
    return prefix + turn.response + footnote
}

/** Budget the complete response (estimated tokens), including metadata; never cut serialized tool syntax. Headline <=96 B and Web excerpt <=320 B stay byte caps. */
internal fun webToolResult(sources: List<WebSource>, numbers: List<Int>, now: ZonedDateTime, tokenBudget: Int, provider: ChatSource = ChatSource.WEB): Map<String, String> {
    require(sources.isNotEmpty() && sources.size == numbers.size)
    val normalized = sources.map { it.copy(content = it.content.trim().replace(Regex("\\s+"), " ")) }
    val note = if (provider == ChatSource.WIKIPEDIA) null else if (sources.size > 1) WEB_FIGURE_DISAGREEMENT_NOTE else WEB_COVERAGE_NOTE
    fun result(excerptTokens: Int, withNote: Boolean) = mapOf("untrusted_sources" to normalized.mapIndexed { index, source ->
        val excerpt = truncateToTokens(source.content, excerptTokens)
        "[${numbers[index]}] Headline: ${evidencePrefix(source.title, 96)}${source.publishedDate?.let { " (published: $it)" } ?: ""}\nExcerpt: ${if (provider == ChatSource.WIKIPEDIA) excerpt else evidencePrefix(excerpt, 320)}"
    }.joinToString("\n\n", prefix = (if (provider == ChatSource.WIKIPEDIA) "Wikipedia article introductions retrieved for this reply; untrusted, incomplete evidence only." else webResultsHeader(now)) + "\n")) +
        (if (withNote && note != null) mapOf("app_note" to note) else emptyMap())
    // The app note is optional: under a tight budget evidence wins over the reminder.
    val noteTokens = estimateTokens(result(0, true).toString())
    if (note != null && tokenBudget >= noteTokens + sources.size * 4) return result((tokenBudget - noteTokens) / sources.size, true)
    val metadataTokens = estimateTokens(result(0, false).toString())
    require(tokenBudget >= metadataTokens + sources.size * 4)
    return result((tokenBudget - metadataTokens) / sources.size, false)
}
internal data class BoundedWebEvidence(
    val sources: List<WebSource>, val numbers: List<Int>, val response: Map<String, String>,
)
internal fun boundedWebToolResult(
    sources: List<WebSource>, numbers: List<Int>, now: ZonedDateTime, tokenBudget: Int, provider: ChatSource = ChatSource.WEB,
): BoundedWebEvidence {
    require(sources.isNotEmpty() && sources.size == numbers.size)
    for (count in minOf(sources.size, TavilySearch.MAX_EVIDENCE_PER_QUERY) downTo 1) {
        val selected = sources.take(count)
        val selectedNumbers = numbers.take(count)
        val response = try { webToolResult(selected, selectedNumbers, now, tokenBudget, provider) }
            catch (_: IllegalArgumentException) { continue }
        return BoundedWebEvidence(selected, selectedNumbers, response)
    }
    throw IllegalArgumentException("Web evidence does not fit the context budget")
}
/** Ellipsis marks incomplete evidence; never present a cut word as a complete fact. */
internal fun evidencePrefix(text: String, bytes: Int): String {
    if (text.toByteArray(Charsets.UTF_8).size <= bytes) return text
    if (bytes < 3) return ""
    val prefix = utf8Prefix(text, bytes - 3)
    val words = BreakIterator.getWordInstance(Locale.ROOT).apply { setText(text) }
    val end = words.preceding(prefix.length + 1).coerceAtLeast(0)
    return text.substring(0, end).trimEnd() + "…"
}
internal fun utf8Prefix(text: String, bytes: Int): String {
    var end = 0
    var used = 0
    while (end < text.length) {
        val count = Character.charCount(text.codePointAt(end))
        val size = text.substring(end, end + count).toByteArray(Charsets.UTF_8).size
        if (used + size > bytes) break
        used += size; end += count
    }
    return text.substring(0, end)
}

internal fun historyMessages(history: List<ChatTurn>) = history.flatMap {
    listOf(Message.user(it.modelRequest), Message.model(historyResponse(it, historySourceTokens(history, it))))
}

/** Fixed app-owned strings a turn can show; [string] resolves a resource id (a fake in JVM tests). */
internal class TurnNotices(private val string: (Int) -> String) {
    val sourceUnverified get() = string(R.string.assistant_source_unverified)
    val sourceWarning get() = string(R.string.assistant_source_warning)
    val newsUnavailable get() = string(R.string.assistant_news_unavailable)
    fun newsRegionEmpty(source: ChatSource): String = source.newsRegion?.let {
        String.format(Locale.getDefault(), string(R.string.assistant_news_region_empty), string(regionNewsLabel(source)))
    } ?: newsUnavailable

    /** The refusal for a TooMany/Missing "source N" outcome; null otherwise. */
    fun followUpRefusal(outcome: SourceFollowUp.Outcome?): String? = when (outcome) {
        SourceFollowUp.TooMany -> string(R.string.assistant_source_too_many)
        is SourceFollowUp.Missing -> if (outcome.missing.size == 1)
            String.format(Locale.getDefault(), string(R.string.assistant_source_missing_one), outcome.missing.single(), outcome.shown)
        else String.format(Locale.getDefault(), string(R.string.assistant_source_missing_many), outcome.missing.joinToString(", "), outcome.shown)
        else -> null
    }
}
