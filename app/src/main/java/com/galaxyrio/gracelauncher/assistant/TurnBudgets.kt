package com.galaxyrio.gracelauncher.assistant

import com.google.ai.edge.litertlm.ToolCall

// Mutable (harness-loop allowlist): turn budgets and context rolling. All budgets are estimated tokens.
// CONTEXT_TOKENS (engine context size) is frozen in TurnModel.kt.
internal const val CHAT_OUTPUT_TOKENS = 512
internal const val CHAT_INPUT_TOKENS = CONTEXT_TOKENS - CHAT_OUTPUT_TOKENS - 512
internal const val WEB_CONTEXT_TOKENS = 1800
internal const val MAX_WEB_CONTEXT_TOKENS = 2860
internal const val MAX_HISTORY_CONTEXT_TOKENS = 900
// All budgets below are cautious estimated tokens (estimateTokens), not UTF-8 bytes.
internal fun wikipediaContextTokens(text: String, history: List<ChatTurn>, requested: Int): Int =
    minOf(requested, MAX_WEB_CONTEXT_TOKENS, CHAT_INPUT_TOKENS - estimateTokens(text) - usedHistoryTokens(history) - 512)
internal fun wikipediaCallTokens(call: ToolCall): Int =
    estimateTokens(call.name) + estimateTokens(call.arguments.toString()) + 128
internal fun historyContextTokens(inputTokens: Int, webSearch: Boolean): Int =
    if (webSearch) minOf(MAX_HISTORY_CONTEXT_TOKENS, CHAT_INPUT_TOKENS - inputTokens - WEB_CONTEXT_TOKENS)
    else CHAT_INPUT_TOKENS - inputTokens
internal fun usedHistoryTokens(history: List<ChatTurn>): Int = history.sumOf {
    val responseTokens = estimateTokens(it.response)
    estimateTokens(it.modelRequest) + maxOf(responseTokens + 64,
        estimateTokens(historyResponse(it, historySourceTokens(history, it))) + 16)
}
internal fun requireWebContextFits(tokenCount: Int, incomingTokens: Int) {
    if (tokenCount + incomingTokens + CHAT_OUTPUT_TOKENS + 64 >= CONTEXT_TOKENS)
        throw IllegalArgumentException("Web context exceeds the local context budget")
}
internal fun webContextTokens(inputTokens: Int): Int {
    require(inputTokens in 0..CHAT_INPUT_TOKENS - WEB_CONTEXT_TOKENS)
    return minOf(MAX_WEB_CONTEXT_TOKENS, CHAT_INPUT_TOKENS - inputTokens)
}

/** Fixed notice when the user's message cannot fit the local context. */
internal const val MESSAGE_TOO_LONG = "Message is too long for the local context. Shorten it and send again. No action performed."

/** Drops the oldest complete turns until [turns] fit [tokenBudget]; returns the kept turns and the dropped ids. */
internal fun rollContext(turns: List<ChatTurn>, tokenBudget: Int): Pair<List<ChatTurn>, Set<Long>> {
    val eligible = turns.toMutableList()
    var tokens = usedHistoryTokens(eligible)
    val removed = mutableSetOf<Long>()
    while (tokens > tokenBudget && eligible.isNotEmpty()) {
        val old = eligible.removeAt(0)
        tokens = usedHistoryTokens(eligible)
        removed += old.id
    }
    return eligible to removed
}
