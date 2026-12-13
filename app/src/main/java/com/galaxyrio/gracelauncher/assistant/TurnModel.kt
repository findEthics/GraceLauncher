package com.galaxyrio.gracelauncher.assistant

import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Message

/** Engine context size in tokens. Frozen: the loop must not change it. */
internal const val CONTEXT_TOKENS = 4096

/** An open, tool-free attachment conversation: [tokenCount] includes the system text and replayed history. */
internal interface AttachmentSession {
    fun tokenCount(): Int
    /** Streams one reply to [contents]; partial text goes to [onResponse]. Returns the raw reply (the caller cleans it). */
    suspend fun send(contents: List<Content>, onResponse: suspend (String) -> Unit): String
}

/**
 * The inference shapes of one assistant turn. Implementations must keep: topK 1, topP 1.0, temperature 0, seed 0; context 4,096;
 * `automaticToolCalling=false`; camel-to-snake tool schema conversion disabled; Qwen3 `enable_thinking=false`; the Gemma4E4B
 * vision flag. Frozen port (harness-loop): no Android types here.
 */
internal interface TurnModel {
    /** One Web/Wikipedia/Notes pass; tools exist only when [PassSpec.allowSearch]. Output is buffered, never streamed. */
    suspend fun pass(spec: PassSpec): Message
    /** Tool-free chat. Partial text goes to [onResponse] (an initial "" first). Returns the raw reply (the caller cleans it). */
    suspend fun chat(system: String, history: List<ChatTurn>, text: String, onResponse: suspend (String) -> Unit): String
    /** Tool-free answer from saved text; returns the raw reply (the caller cleans it). */
    suspend fun savedText(system: String, history: List<ChatTurn>, content: String): String
    /** Fresh tool-free attachment conversation; [vision] selects the lazy CPU+vision engine. */
    suspend fun attachment(system: String, history: List<ChatTurn>, vision: Boolean, block: suspend (AttachmentSession) -> Unit)
}

/** Leaked tool-call markup in a tool-free reply fails closed (generic failure, never shown). */
internal suspend fun TurnModel.chatReply(system: String, history: List<ChatTurn>, text: String, onResponse: suspend (String) -> Unit): String {
    val cleaned = requireNotNull(cleanModelText(chat(system, history, text, onResponse))) { "Chat produced tool-call text" }
    onResponse(cleaned)
    return cleaned
}
