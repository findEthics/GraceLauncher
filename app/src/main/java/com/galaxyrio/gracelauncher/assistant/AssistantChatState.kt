package com.galaxyrio.gracelauncher.assistant

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** The `NEWS_*` regional variants pin a News turn to one region's enabled feeds (RAM only, like every source). */
enum class ChatSource { WEB, WIKIPEDIA, NONE, HEALTH, NOTES, NEWS, NEWS_WORLD, NEWS_USA, NEWS_EU, NEWS_INDIA, PHOTOS }

/** Any News-family source (plain or regional). */
internal val ChatSource.isNews get() = this == ChatSource.NEWS || newsRegion != null

/** The region a regional News source is pinned to; null for plain News and every other source. */
internal val ChatSource.newsRegion: NewsRegion? get() = when (this) {
    ChatSource.NEWS_WORLD -> NewsRegion.WORLD; ChatSource.NEWS_USA -> NewsRegion.USA
    ChatSource.NEWS_EU -> NewsRegion.EU; ChatSource.NEWS_INDIA -> NewsRegion.INDIA
    else -> null
}

internal data class ChatTurn(
    val id: Long, val request: String, val action: Boolean,
    val response: String = "", val complete: Boolean = false, val inContext: Boolean = false,
    val source: ChatSource = ChatSource.NONE, val sources: List<WebSource> = emptyList(), val searchWarning: String = "",
    val wikipediaSummaryGenerated: Boolean = false,
    /** Displayed number per source; null means 1..n. Set when a "source N" follow-up re-shows earlier cards. */
    val sourceNumbers: List<Int>? = null,
    /** App-rendered freshness card of a Health turn (RAM only). */
    val healthCard: HealthCard? = null,
    /** App-rendered freshness line of a News turn (RAM only). */
    val newsStatus: NewsStatus? = null,
    /** App-rendered memory card (RAM only; never part of model context). */
    val memoryCard: com.galaxyrio.gracelauncher.assistant.memory.MemoryCard? = null,
    /** Ask Grace turn: [request] is only the label/question; the model sees [SharedTurn.prompt]. */
    val shared: SharedTurn? = null,
    val notesData: NotesData? = null,
    val notesProposals: List<NotesProposal> = emptyList(),
    /** The model saw a non-empty memory block for this turn, so its answer may repeat saved facts (RAM only). */
    val usedMemory: Boolean = false,
    val attachmentOrigin: Boolean = false,
    val attachmentCoverage: AttachmentAnswerCoverage? = null,
) {
    /** What the model was actually sent for this turn (history replay and budgets). */
    val modelRequest get() = shared?.prompt ?: request
    fun number(index: Int) = sourceNumbers?.getOrNull(index) ?: (index + 1)
    val webSearch get() = source == ChatSource.WEB
    /** Web-style rich source cards: Web, and News (whose Tavily fallback cards are Web results). */
    val richSources get() = source == ChatSource.WEB || source.isNews
    val showWikipediaSummaryAttribution get() = source == ChatSource.WIKIPEDIA && sources.isNotEmpty() &&
        complete && response.isNotBlank() && wikipediaSummaryGenerated
}

/** Text shared from another app, shown above the composer until an action consumes it (RAM only). */
internal data class SharedBlock(val text: String, val linkOnly: Boolean)

/** [typed] = the turn's request is the user's own question (eligible for memory suggestions); chip labels are not. */
internal data class SharedTurn(val prompt: String, val quote: String, val typed: Boolean, val usedChars: Int, val truncated: Boolean)

/** RAM only: never use a saved-state registry, preferences, or a database for this state. */
class AssistantChatState {
    internal val photos = PhotoSession()
    var visible by mutableStateOf(false); private set
    internal var input by mutableStateOf(TextFieldValue())
    var draft: String
        get() = input.text
        set(value) { input = TextFieldValue(value, TextRange(value.length)) }
    internal var turns by mutableStateOf<List<ChatTurn>>(emptyList()); private set
    var contextDropped by mutableStateOf(false); private set
    internal var attachment by mutableStateOf<AttachmentAnswerInput?>(null); private set
    internal var attachmentLocalOnly by mutableStateOf(false); private set
    internal var attachmentRevision = 0L; private set
    internal var attachmentSubmissionBlocked by mutableStateOf(false); private set
    internal fun setAttachmentSubmissionBlocked(blocked: Boolean) { attachmentSubmissionBlocked = blocked }
    internal fun stageAttachment(input: AttachmentAnswerInput) {
        removeAttachment()
        attachment = input
        attachmentLocalOnly = true
        source = ChatSource.NONE; memoryChip = null; sharedBlock = null; toolsMenuOpen = false
    }
    internal fun removeAttachment() {
        val old = attachment
        attachment = null
        attachmentRevision++
        runCatching { old?.release?.invoke() }
        // Removing the file must not make its derived transcript eligible for tools or memory.
    }
    private var selectedSource by mutableStateOf(ChatSource.NONE)
    /** Called when News becomes the selected source (chip, `/news`, popup) so the archive can refresh while the user types. */
    internal var onNewsSelected: (() -> Unit)? = null
    var source: ChatSource
        get() = selectedSource
        set(value) {
            if (attachmentLocalOnly && value != ChatSource.NONE) return
            val changed = value != selectedSource
            if (changed && (value == ChatSource.PHOTOS || selectedSource == ChatSource.PHOTOS)) {
                photos.invalidate(); draft = ""; memoryChip = null; sharedBlock = null
            }
            selectedSource = value
            if (changed && value.isNews) onNewsSelected?.invoke()
        }
    /** One-shot memory action mode (separate from [source]); applies to the next submit only. */
    internal var memoryChip by mutableStateOf<com.galaxyrio.gracelauncher.assistant.memory.MemoryChip?>(null)
    /** The + tools menu; hoisted so the Activity-level Ctrl+O fallback can toggle it (RAM only). */
    internal var toolsMenuOpen by mutableStateOf(false)
    /** Ask Grace: text shared from another app, held (RAM only) until a chip or typed question consumes it. */
    internal var sharedBlock by mutableStateOf<SharedBlock?>(null)
    var webSearchEnabled: Boolean
        get() = source == ChatSource.WEB
        set(value) { source = if (value) ChatSource.WEB else ChatSource.NONE }
    /** Registered by the visible composer so the Activity-level Enter fallback runs the same slash-or-send logic. */
    internal var onEnter: (() -> Unit)? = null
    private var nextId = 0L // Never reuse an id after Close; late completions cannot enter the new chat.

    fun open() { visible = true }
    internal fun healthAvailability(available: Boolean) {
        if (!available && source == ChatSource.HEALTH) source = ChatSource.NONE
    }
    internal fun notesAvailability(available: Boolean) {
        if (!available && source == ChatSource.NOTES) source = ChatSource.NONE
    }
    internal fun notesDetails(id: Long, data: NotesData, proposals: List<NotesProposal>, warning: String) {
        turns = turns.map { if (it.id == id && !it.complete) it.copy(notesData = data,
            notesProposals = proposals.map { p -> it.notesProposals.firstOrNull { old -> old.id == p.id } ?: p }, searchWarning = warning) else it }
    }
    internal fun notesProposal(turn: Long, id: Long) = turns.firstOrNull { it.id == turn }?.notesProposals?.firstOrNull { it.id == id }
    internal fun notesProposal(turn: Long, proposal: NotesProposal) {
        turns = turns.map { if (it.id == turn) it.copy(notesProposals = it.notesProposals.map { p -> if (p.id == proposal.id) proposal else p }) else it }
    }
    fun minimize() { visible = false }
    fun clear() { reset(); visible = false }
    internal fun clearAndOpen() { reset(); visible = true }
    private fun reset() { removeAttachment(); attachmentSubmissionBlocked = false; attachmentLocalOnly = false; draft = ""; turns = emptyList(); contextDropped = false; source = ChatSource.NONE; memoryChip = null; sharedBlock = null; toolsMenuOpen = false }
    internal fun applyShortcut(shortcut: ChatShortcut) = when (shortcut) {
        ChatShortcut.TOOLS -> toolsMenuOpen = !toolsMenuOpen
        ChatShortcut.CLEAR_CHIPS -> { source = ChatSource.NONE; memoryChip = null; toolsMenuOpen = false }
    }
    internal fun show(block: SharedBlock) { sharedBlock = block }
    internal fun begin(request: String, action: Boolean, memory: Boolean = false, shared: SharedTurn? = null,
        source: ChatSource = this.source, attachmentCoverage: AttachmentAnswerCoverage? = null): Long {
        val turn = ChatTurn(++nextId, request, action, source = if (action || memory || attachmentLocalOnly) ChatSource.NONE else source, shared = shared,
            attachmentOrigin = attachmentLocalOnly, attachmentCoverage = attachmentCoverage)
        turns = turns + turn
        draft = ""
        if (shared != null) sharedBlock = null // consumed by this turn
        return turn.id
    }
    internal fun update(id: Long, response: String, complete: Boolean = false, inContext: Boolean = false,
        wikipediaSummaryGenerated: Boolean = false) {
        turns = turns.map { if (it.id == id && !it.complete) it.copy(response = response, complete = complete,
            inContext = inContext, wikipediaSummaryGenerated = wikipediaSummaryGenerated) else it }
    }
    internal fun markMemoryUsed(id: Long) { turns = turns.map { if (it.id == id) it.copy(usedMemory = true) else it } }
    internal fun newsStatus(id: Long, status: NewsStatus) {
        turns = turns.map { if (it.id == id && !it.complete) it.copy(newsStatus = status) else it }
    }
    internal fun healthCard(id: Long, card: HealthCard) {
        turns = turns.map { if (it.id == id && !it.complete) it.copy(healthCard = card) else it }
    }
    internal fun response(id: Long) = turns.firstOrNull { it.id == id }?.response.orEmpty()
    /** Memory turns stay interactive after completion (Save/pick/confirm replace the card); never in model context. */
    internal fun memory(id: Long, card: com.galaxyrio.gracelauncher.assistant.memory.MemoryCard, response: String) {
        turns = turns.map { if (it.id == id) it.copy(memoryCard = card, response = response, complete = true, inContext = false) else it }
    }
    /** Suggested-memory Save cards: blank request (no user bubble), [notice] heads the first; the draft is untouched and none enter context. */
    internal fun suggestions(cards: List<com.galaxyrio.gracelauncher.assistant.memory.MemoryCard.Save>, notice: String, hint: String) {
        if (attachmentLocalOnly) return
        turns = turns + cards.mapIndexed { i, card ->
            ChatTurn(++nextId, "", false, if (i == 0) "$notice\n$hint" else hint, complete = true, inContext = false, memoryCard = card)
        }
    }
    internal fun memoryCard(id: Long) = turns.firstOrNull { it.id == id }?.memoryCard
    /** [numbers]/[provider] are only passed when earlier cards are re-shown under their original numbers; null keeps the turn's own. */
    internal fun searchDetails(id: Long, sources: List<WebSource>, warning: String,
        numbers: List<Int>? = null, provider: ChatSource? = null) {
        turns = turns.map {
            if (it.id == id && !it.complete) it.copy(sources = sources, searchWarning = warning,
                sourceNumbers = numbers ?: it.sourceNumbers, source = provider ?: it.source) else it
        }
    }

    /** Marks [ids] as rolled out of the model context (the engine decided which); the Home notice then shows. */
    internal fun dropFromContext(ids: Set<Long>) {
        turns = turns.map { if (it.id in ids) it.copy(inContext = false) else it }
        contextDropped = true
    }

    internal fun context(tokenBudget: Int): List<ChatTurn> {
        val eligible = turns.filter { it.complete && it.inContext }.toMutableList()
        // Cautious token estimate (estimateTokens) plus template allowance; the SDK has no public text tokenizer.
        var tokens = usedHistoryTokens(eligible)
        val removed = mutableSetOf<Long>()
        while (tokens > tokenBudget && eligible.isNotEmpty()) {
            val old = eligible.removeAt(0)
            tokens = usedHistoryTokens(eligible)
            removed += old.id
        }
        if (removed.isNotEmpty()) {
            turns = turns.map { if (it.id in removed) it.copy(inContext = false) else it }
            contextDropped = true
        }
        return eligible
    }

    companion object {
        internal fun validateActionRequest(request: String) {
            require(request.isNotBlank() && request.length <= 1000 && request.none(Char::isISOControl)) {
                "Use one complete single-line action, at most 1,000 characters. Nothing executed."
            }
        }
    }
}
