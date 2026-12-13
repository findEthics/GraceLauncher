package com.galaxyrio.gracelauncher.assistant.eval

import com.galaxyrio.gracelauncher.assistant.AttachmentSession
import com.galaxyrio.gracelauncher.assistant.ChatTurn
import com.galaxyrio.gracelauncher.assistant.PassSpec
import com.galaxyrio.gracelauncher.assistant.TurnModel
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ToolCall

/** Scripted [TurnModel] for the eval JVM tests: no engine, no network. */
internal class EvalFakeModel(
    private val passes: List<Message> = emptyList(), private val chatReply: String = "plain reply",
    private val savedReply: String = "Saved reply [1].", private val attachmentReply: String = "attachment reply",
) : TurnModel {
    val specs = mutableListOf<PassSpec>()
    val chats = mutableListOf<Triple<String, List<ChatTurn>, String>>()
    val saved = mutableListOf<Triple<String, List<ChatTurn>, String>>()
    val attachments = mutableListOf<List<Content>>()

    override suspend fun pass(spec: PassSpec): Message { specs += spec; return passes[specs.size - 1] }
    override suspend fun chat(system: String, history: List<ChatTurn>, text: String, onResponse: suspend (String) -> Unit): String {
        chats += Triple(system, history, text); onResponse(""); onResponse(chatReply); return chatReply
    }
    override suspend fun savedText(system: String, history: List<ChatTurn>, content: String): String {
        saved += Triple(system, history, content); return savedReply
    }
    override suspend fun attachment(system: String, history: List<ChatTurn>, vision: Boolean, block: suspend (AttachmentSession) -> Unit) {
        block(object : AttachmentSession {
            override fun tokenCount() = 0
            override suspend fun send(contents: List<Content>, onResponse: suspend (String) -> Unit): String {
                attachments += contents; onResponse(attachmentReply); return attachmentReply
            }
        })
    }

    companion object {
        fun call(query: String) = Message.model(Contents.of(emptyList()), listOf(ToolCall("search_web", mapOf("query" to query))))
        fun text(t: String) = Message.model(Contents.of(listOf(Content.Text(t))), emptyList())
        fun wikiQuery(topic: String = "Ada") = Message.model(Contents.of(emptyList()),
            listOf(ToolCall("query_wikipedia", mapOf("topic" to topic, "lang" to "en", "focus" to "Results"))))
    }
}
