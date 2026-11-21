package com.galaxyrio.gracelauncher.assistant.memory

import com.galaxyrio.gracelauncher.assistant.ChatTurn
import com.galaxyrio.gracelauncher.assistant.estimateTokens
import com.galaxyrio.gracelauncher.assistant.parseSourcePrefix
import com.galaxyrio.gracelauncher.assistant.tokenPrefix
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// Opt-in "suggest memories when chat closes": the model only proposes; every card still needs the user's Save.

private const val INPUT_TOKENS = 1_500
private const val MIN_CHARS = 20
private const val MAX_SUGGESTIONS = 3
private const val FIELD_MAX = 200
private const val GROUNDED_RATIO = 0.6
private val SLASH_ONLY = Regex("^/\\S*$")

/** The user's own plain messages (newest within the token budget, chronological). Empty when too little text for a pass. */
internal fun suggestionTexts(turns: List<ChatTurn>): List<String> {
    val eligible = turns.asSequence()
        .filter { !it.action && it.memoryCard == null && it.shared?.typed != false } // chip-only shared turns carry no user text
        .map { it.request.trim().let { r -> parseSourcePrefix(r, true)?.second ?: r }.trim() }
        .filter { it.isNotEmpty() && !SLASH_ONLY.matches(it) && parseMemoryCommand(it) == null }
        .toList()
    val kept = ArrayDeque<String>()
    var used = 0
    for (text in eligible.asReversed()) {
        val cost = estimateTokens(text) + 4
        if (used + cost > INPUT_TOKENS) {
            if (kept.isEmpty()) kept.addFirst(tokenPrefix(text, INPUT_TOKENS - 4))
            break
        }
        kept.addFirst(text); used += cost
    }
    return if (kept.sumOf { it.length } < MIN_CHARS) emptyList() else kept.toList()
}

internal fun suggestionPrompt(texts: List<String>): String =
    "From the user's messages below, extract durable facts, preferences, places, plans or events the user stated about themselves. " +
        "Reply with only a JSON array of at most 3 flat objects: " +
        """{"type":"fact|preference|event|place|note","subject":"at most 6 words","body":"short first-person statement, at most 200 characters, in the user's language","date":"YYYY-MM-DD, events only, optional"}. """ +
        "Use only what the user wrote; never guess or add facts. Reply [] if nothing qualifies. Output only JSON.\n" +
        "User messages:\n" + texts.joinToString("\n") { "- " + it.replace(Regex("\\s+"), " ") }

private val ITEM_KEYS = setOf("type", "subject", "body", "date")

/** A syntactically valid array is required (else empty); an invalid/unknown-key item is dropped alone. */
internal fun parseSuggestions(raw: String, zone: ZoneId): List<MemoryDraft> {
    val items = parseTolerantJsonArray(raw.trim()) ?: return emptyList()
    return items.mapNotNull { m ->
        if (m == null || !ITEM_KEYS.containsAll(m.keys)) return@mapNotNull null
        val type = MemoryType.fromWire(m["type"]) ?: return@mapNotNull null
        val subject = m["subject"]?.trim().orEmpty()
        val body = m["body"]?.trim().orEmpty()
        if (subject.isEmpty() || subject.length > FIELD_MAX || subject.any { it < ' ' } || subject.split(Regex("\\s+")).size > 6) return@mapNotNull null
        if (body.isEmpty() || body.length > FIELD_MAX || body.any { it < ' ' }) return@mapNotNull null
        val at = if (type == MemoryType.EVENT) m["date"]?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() else null
        MemoryDraft(type, subject, body, at)
    }
}

/** ≥60% of the body's content words (≥3 chars, EN+DE stopwords out) must occur in the user's text. */
private fun grounded(body: String, userTerms: Set<String>): Boolean {
    val words = contentWords(body).map(::foldText).filter { it.length >= 3 }.toSet()
    return words.isNotEmpty() && words.count { it in userTerms } >= GROUNDED_RATIO * words.size
}

private fun dedupeKey(subject: String, body: String) = subjectKey(subject) + "\u0000" + foldText(body).replace(Regex("\\s+"), " ").trim()

private val ISO_DATE = Regex("\\b\\d{4}-\\d{2}-\\d{2}\\b")

/** An event without a date takes the single distinct valid ISO date across its body and the user's text; none or several → undated. */
private fun withFallbackDate(d: MemoryDraft, userText: String, zone: ZoneId): MemoryDraft {
    if (d.type != MemoryType.EVENT || d.occurredAt != null) return d
    val dates = ISO_DATE.findAll(d.body + "\n" + userText).mapNotNull { runCatching { LocalDate.parse(it.value) }.getOrNull() }.toSet()
    return if (dates.size == 1) d.copy(occurredAt = dates.single().atStartOfDay(zone).toInstant().toEpochMilli()) else d
}

/** Parse → grounding → drop duplicates of active memories and of each other → first 3. */
internal fun suggestionDrafts(raw: String, userText: String, active: List<MemoryEntry>, zone: ZoneId): List<MemoryDraft> {
    val userTerms = contentTerms(userText)
    val seen = active.filter { it.status == MemoryStatus.ACTIVE }.map { dedupeKey(it.subject, it.body) }.toMutableSet()
    return parseSuggestions(raw, zone).map { withFallbackDate(it, userText, zone) }
        .filter { grounded(it.body, userTerms) && seen.add(dedupeKey(it.subject, it.body)) }
        .take(MAX_SUGGESTIONS)
}

/** Why chat went away; only [BACK] starts a suggestion pass, [HOME] merely minimizes, the rest cancel it. */
internal enum class ChatEnd { BACK, HOME, MODEL_SWITCH, DISABLE, DISPOSE, SHARE }

/** Only submits that use the engine cancel a running pass; recall/forget/purge/history are app-only. `/remember` may infer a subject. */
internal fun submitCancelsSuggestions(command: MemoryCommand?): Boolean = command == null || command is MemoryCommand.Remember

/**
 * Close-time pass owner (RAM only). [infer] is the tool-free greedy local call (null = unavailable); cards are delivered
 * immediately when the chat is open, otherwise held until [onOpen]. Any failure is silent.
 */
internal class MemorySuggestions(
    private val scope: CoroutineScope,
    private val turns: () -> MemoryTurns,
    private val infer: suspend (String) -> String?,
    private val isOpen: () -> Boolean,
    private val deliver: (List<MemoryCard.Save>) -> Unit,
    private val timeoutMs: Long = 20_000,
) {
    internal var job: Job? = null; private set
    private var pending: List<MemoryCard.Save>? = null
    val running get() = job?.isActive == true

    /** [snapshot] = transcript taken before it was cleared. Replaces any earlier pass/pending. */
    fun onClose(snapshot: List<ChatTurn>, enabled: Boolean) {
        cancel()
        if (!enabled) return
        val texts = suggestionTexts(snapshot).ifEmpty { return }
        val userText = texts.joinToString("\n")
        job = scope.launch {
            try {
                val raw = withTimeoutOrNull(timeoutMs) { infer(suggestionPrompt(texts)) } ?: return@launch
                val cards = withContext(Dispatchers.IO) { turns().suggest(raw, userText) }
                if (cards.isEmpty()) return@launch
                if (isOpen()) deliver(cards) else pending = cards
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { } // silent by design; never log model output
        }
    }

    fun onEnd(reason: ChatEnd, snapshot: List<ChatTurn>, enabled: Boolean) = when (reason) {
        ChatEnd.BACK -> onClose(snapshot, enabled)
        ChatEnd.HOME, ChatEnd.SHARE -> Unit // SHARE: a fresh shared chat leaves any running/pending pass to deliver as usual
        else -> cancel()
    }

    fun onOpen() { pending?.let { pending = null; deliver(it) } }
    fun onSubmit() = cancelJob()
    fun onPause() = cancelJob()
    fun cancel() { cancelJob(); pending = null }
    private fun cancelJob() { job?.cancel(); job = null }
}
