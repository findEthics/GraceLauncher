package com.galaxyrio.gracelauncher.assistant.memory

import com.galaxyrio.gracelauncher.assistant.ChatTurn
import com.galaxyrio.gracelauncher.assistant.estimateTokens
import com.galaxyrio.gracelauncher.assistant.parseSourcePrefix
import com.galaxyrio.gracelauncher.assistant.tokenPrefix
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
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
internal fun parseSuggestions(raw: String, zone: ZoneId): List<MemoryDraft> =
    parseTolerantJsonArray(raw.trim())?.let { draftsFrom(it, zone) } ?: emptyList()

private fun draftsFrom(items: List<Map<String, String>?>, zone: ZoneId): List<MemoryDraft> =
    items.mapNotNull { m ->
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

/** ≥60% of the body's content words (≥3 chars, EN+DE stopwords out) must occur in the user's text. */
private fun grounded(body: String, userTerms: Set<String>): Boolean {
    val words = contentWords(body).map(::foldText).filter { it.length >= 3 }.toSet()
    return words.isNotEmpty() && words.count { it in userTerms } >= GROUNDED_RATIO * words.size
}

internal fun dedupeKey(subject: String, body: String) = subjectKey(subject) + "\u0000" + foldText(body).replace(Regex("\\s+"), " ").trim()

private val ISO_DATE = Regex("\\b\\d{4}-\\d{2}-\\d{2}\\b")

/** An event without a date takes the single distinct valid ISO date across its body and the user's text; none or several → undated. */
private fun withFallbackDate(d: MemoryDraft, userText: String, zone: ZoneId): MemoryDraft {
    if (d.type != MemoryType.EVENT || d.occurredAt != null) return d
    val dates = ISO_DATE.findAll(d.body + "\n" + userText).mapNotNull { runCatching { LocalDate.parse(it.value) }.getOrNull() }.toSet()
    return if (dates.size == 1) d.copy(occurredAt = dates.single().atStartOfDay(zone).toInstant().toEpochMilli()) else d
}

/** Why a pass produced (or did not produce) cards. Content-free; persisted as the last outcome. */
internal enum class PassOutcome {
    CARDS, EMPTY, PARSE_FAILED, ALL_FILTERED, TOO_SHORT, MODEL_UNAVAILABLE, TIMEOUT, ERROR,
    CANCELLED_SUBMIT, CANCELLED_SWITCH, CANCELLED_DISABLE, CANCELLED_DISPOSE, SUPERSEDED,
}

internal class PassResult(val outcome: PassOutcome, val count: Int, val elapsedMs: Long, val at: Long)

internal class SuggestionResult(val drafts: List<MemoryDraft>, val outcome: PassOutcome)

internal fun activeDedupeKeys(active: List<MemoryEntry>): MutableSet<String> =
    active.filter { it.status == MemoryStatus.ACTIVE }.map { dedupeKey(it.subject, it.body) }.toMutableSet()

/** Parse → grounding → drop duplicates of active memories and of each other → first 3; says why nothing came out. */
internal fun suggestionResult(raw: String, userText: String, active: List<MemoryEntry>, zone: ZoneId): SuggestionResult {
    val items = parseTolerantJsonArray(raw.trim()) ?: return SuggestionResult(emptyList(), PassOutcome.PARSE_FAILED)
    if (items.isEmpty()) return SuggestionResult(emptyList(), PassOutcome.EMPTY)
    val userTerms = contentTerms(userText)
    val seen = activeDedupeKeys(active)
    val drafts = draftsFrom(items, zone).map { withFallbackDate(it, userText, zone) }
        .filter { grounded(it.body, userTerms) && seen.add(dedupeKey(it.subject, it.body)) }
        .take(MAX_SUGGESTIONS)
    return SuggestionResult(drafts, if (drafts.isEmpty()) PassOutcome.ALL_FILTERED else PassOutcome.CARDS)
}

internal fun suggestionDrafts(raw: String, userText: String, active: List<MemoryEntry>, zone: ZoneId): List<MemoryDraft> =
    suggestionResult(raw, userText, active, zone).drafts

/** Why chat went away; only [BACK] starts a suggestion pass, [HOME] merely minimizes, the rest cancel it. */
internal enum class ChatEnd { BACK, HOME, MODEL_SWITCH, DISABLE, DISPOSE, SHARE }

/** Only submits that use the engine cancel a running pass; recall/forget/purge/history are app-only. `/remember` may infer a subject. */
internal fun submitCancelsSuggestions(command: MemoryCommand?): Boolean = command == null || command is MemoryCommand.Remember

/**
 * Close-time pass owner. [infer] is the tool-free greedy local call (null = unavailable). Drafts are delivered as cards
 * immediately when the chat is open, otherwise merged into [store] and delivered once at the next [onOpen].
 * Every pass reports exactly one [PassOutcome] via [onOutcome] (content-free). Leaving the launcher does not cancel a pass.
 */
internal class MemorySuggestions(
    private val scope: CoroutineScope,
    private val turns: () -> MemoryTurns,
    private val infer: suspend (String) -> String?,
    private val isOpen: () -> Boolean,
    private val deliver: (List<MemoryCard.Save>) -> Unit,
    private val timeoutMs: Long = 45_000, // covers engine mutex wait, native drain (≤3s) and a cold init
    private val store: PendingSuggestionStore,
    private val onOutcome: (PassResult) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private inner class Pass {
        val start = clock()
        private val done = AtomicBoolean()
        fun finish(outcome: PassOutcome, count: Int = 0) {
            if (done.compareAndSet(false, true)) onOutcome(PassResult(outcome, count, clock() - start, clock()))
        }
    }

    internal var job: Job? = null; private set
    private var pass: Pass? = null
    val running get() = job?.isActive == true

    /** [snapshot] = transcript taken before it was cleared. Replaces any running pass; stored pending cards are left alone. */
    fun onClose(snapshot: List<ChatTurn>, enabled: Boolean) {
        if (!enabled) { cancelJob(PassOutcome.SUPERSEDED); return }
        // An ineligible transcript must not cancel a still-running earlier pass (Back → quick reopen → Back).
        val texts = suggestionTexts(snapshot).ifEmpty { Pass().finish(PassOutcome.TOO_SHORT); return }
        cancelJob(PassOutcome.SUPERSEDED)
        val p = Pass()
        val userText = texts.joinToString("\n")
        pass = p
        job = scope.launch {
            try {
                var timedOut = true
                val raw = withTimeoutOrNull(timeoutMs) { infer(suggestionPrompt(texts)).also { timedOut = false } }
                    ?: return@launch p.finish(if (timedOut) PassOutcome.TIMEOUT else PassOutcome.MODEL_UNAVAILABLE)
                val result = withContext(io) { turns().suggest(raw, userText) }
                if (result.drafts.isEmpty()) return@launch p.finish(result.outcome)
                if (isOpen()) deliver(withContext(io) { turns().cards(result.drafts) })
                else withContext(io) { store.merge(result.drafts, clock()) }
                p.finish(PassOutcome.CARDS, result.drafts.size)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { p.finish(PassOutcome.ERROR) } // never log model output
        }
    }

    fun onEnd(reason: ChatEnd, snapshot: List<ChatTurn>, enabled: Boolean) = when (reason) {
        ChatEnd.BACK -> onClose(snapshot, enabled)
        ChatEnd.HOME, ChatEnd.SHARE -> Unit // SHARE: a fresh shared chat leaves any running/pending pass to deliver as usual
        ChatEnd.MODEL_SWITCH -> cancelJob(PassOutcome.CANCELLED_SWITCH) // stored cards don't depend on the model
        ChatEnd.DISABLE -> { cancelJob(PassOutcome.CANCELLED_DISABLE); clearPending() }
        ChatEnd.DISPOSE -> cancelJob(PassOutcome.CANCELLED_DISPOSE)
    }

    /** Delivers stored cards once (expired dropped, active-memory duplicates skipped) and deletes the file. */
    fun onOpen() {
        scope.launch {
            val cards = withContext(io) {
                runCatching {
                    val drafts = store.take(clock())
                    if (drafts.isEmpty()) emptyList() else turns().cards(drafts)
                }.getOrDefault(emptyList())
            }
            if (cards.isNotEmpty()) deliver(cards)
        }
    }

    fun onSubmit() = cancelJob(PassOutcome.CANCELLED_SUBMIT)
    fun clearPending() { scope.launch(io) { store.clear() } }
    private fun cancelJob(reason: PassOutcome) {
        val p = pass; pass = null
        job?.cancel(); job = null
        p?.finish(reason)
    }
}
