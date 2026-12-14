package com.galaxyrio.gracelauncher.assistant.eval

import com.galaxyrio.gracelauncher.assistant.AttachmentSession
import com.galaxyrio.gracelauncher.assistant.ChatTurn
import com.galaxyrio.gracelauncher.assistant.PassSpec
import com.galaxyrio.gracelauncher.assistant.TurnModel
import com.galaxyrio.gracelauncher.assistant.WebSource
import com.galaxyrio.gracelauncher.assistant.historyMessages
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Message
import org.json.JSONArray
import org.json.JSONObject

/** One model pass as the scorer sees it: the full input text, the raw output text, tool calls and wall time. */
internal class PassTrace(val kind: String, val input: String, val output: String, val millis: Long, val toolCalls: List<String>)

internal class TurnTrace(
    val user: String, val source: String, val reply: String, val status: String, val sources: List<WebSource>, val warning: String,
    val newsStatus: String?, val memoryUsed: Boolean, val passes: List<PassTrace>, val tavilyRequests: List<String>,
    val wikipediaUrls: List<String>, val millis: Long, val failure: String?, val infra: String?,
)

/** [failedAttempts]: `Class: message` of each earlier attempt that threw (the task was rerun); empty for a first-try run. */
internal data class TaskTrace(val task: String, val now: String, val turns: List<TurnTrace>, val failedAttempts: List<String> = emptyList()) {
    /** Multi-turn tasks are scored on the last turn. */
    val reply get() = turns.lastOrNull()?.reply.orEmpty()
    val infraError get() = turns.any { it.infra != null }

    fun toJson(): JSONObject = JSONObject().put("task", task).put("now", now).put("reply", reply)
        .put("model_calls", turns.sumOf { it.passes.size }).put("tavily_calls", turns.sumOf { it.tavilyRequests.size })
        .put("wikipedia_calls", turns.sumOf { it.wikipediaUrls.size }).put("infra_error", infraError)
        .put("turns", JSONArray(turns.map(::turnJson)))
        .apply { if (failedAttempts.isNotEmpty()) put("failed_attempts", JSONArray(failedAttempts)) }

    private fun turnJson(t: TurnTrace) = JSONObject().put("user", t.user).put("source", t.source).put("reply", t.reply).put("status", t.status)
        .put("sources", JSONArray(t.sources.map { s ->
            JSONObject().put("title", s.title).put("url", s.url).put("content", s.content).put("published", s.publishedDate ?: JSONObject.NULL)
                .put("provider", s.provider.name)
        }))
        .put("warning", t.warning).put("news_status", t.newsStatus ?: JSONObject.NULL).put("memory_used", t.memoryUsed)
        .put("passes", JSONArray(t.passes.map { p ->
            JSONObject().put("kind", p.kind).put("input", p.input).put("output", p.output).put("millis", p.millis)
                .put("tool_calls", JSONArray(p.toolCalls))
        }))
        .put("tavily_requests", JSONArray(t.tavilyRequests)).put("wikipedia_urls", JSONArray(t.wikipediaUrls))
        .put("millis", t.millis).put("failure", t.failure ?: JSONObject.NULL).put("infra", t.infra ?: JSONObject.NULL)
}

private fun Message.render(): String = "${role}: " + contents.contents.joinToString("") {
    when (it) { is Content.Text -> it.text; is Content.ToolResponse -> "[tool ${it.name}] ${it.response}"; else -> "" }
} + toolCalls.joinToString("") { "\n[call ${it.name}${it.arguments}]" }

private fun List<Content>.text() = filterIsInstance<Content.Text>().joinToString("\n") { it.text }

/**
 * Eval-only decorator: records every pass's full input/output text and timing without changing any result. Frozen
 * eval code: the scorer's token meter reads these traces, so harness edits cannot change what is measured.
 */
internal class RecordingTurnModel(private val inner: TurnModel) : TurnModel {
    private val recorded = mutableListOf<PassTrace>()

    fun drain(): List<PassTrace> = recorded.toList().also { recorded.clear() }

    private suspend fun <T> record(kind: String, input: String, output: (T) -> String, calls: (T) -> List<String> = { emptyList() }, block: suspend () -> T): T {
        val start = System.nanoTime()
        var result: T? = null
        try { return block().also { result = it } } finally {
            val r = result
            recorded += PassTrace(kind, input, if (r == null) "" else output(r), (System.nanoTime() - start) / 1_000_000, if (r == null) emptyList() else calls(r))
        }
    }

    override suspend fun pass(spec: PassSpec): Message = record("pass",
        "SYSTEM: ${spec.system}\n" + (spec.transcript + spec.next).joinToString("\n") { it.render() },
        { m -> m.contents.contents.text() + m.toolCalls.joinToString("") { "\n[call ${it.name}${it.arguments}]" } },
        { m -> m.toolCalls.map { "${it.name}${it.arguments}" } }) { inner.pass(spec) }

    override suspend fun chat(system: String, history: List<ChatTurn>, text: String, onResponse: suspend (String) -> Unit): String =
        record("chat", "SYSTEM: $system\n" + historyMessages(history).joinToString("\n") { it.render() } + "\nuser: $text", { it }) {
            inner.chat(system, history, text, onResponse)
        }

    override suspend fun savedText(system: String, history: List<ChatTurn>, content: String): String =
        record("savedText", "SYSTEM: $system\n" + historyMessages(history).joinToString("\n") { it.render() } + "\nuser: $content", { it }) {
            inner.savedText(system, history, content)
        }

    override suspend fun attachment(system: String, history: List<ChatTurn>, vision: Boolean, block: suspend (AttachmentSession) -> Unit) {
        val prior = historyMessages(history).joinToString("\n") { it.render() }
        inner.attachment(system, history, vision) { session ->
            block(object : AttachmentSession {
                override fun tokenCount() = session.tokenCount()
                override suspend fun send(contents: List<Content>, onResponse: suspend (String) -> Unit): String =
                    record("attachment", "SYSTEM: $system\n$prior\nuser: ${contents.text()}", { it }) { session.send(contents, onResponse) }
            })
        }
    }
}
