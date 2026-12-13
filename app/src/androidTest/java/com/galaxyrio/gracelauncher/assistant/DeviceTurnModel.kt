package com.galaxyrio.gracelauncher.assistant

import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.tool
import java.io.File
import kotlinx.coroutines.flow.collect

/**
 * Device [TurnModel] for the harness eval on emulator-5590: the same sampler, context, tool and extraContext settings as
 * [AssistantController], on the production emulator path (CPU backend, [AssistantController.resolveEngineCacheDir]). It builds
 * its own engine, so no controller, preference, Room or Notes state is touched. One engine, closed by [close].
 */
@OptIn(ExperimentalApi::class)
internal class DeviceTurnModel(private val model: AssistantModel, bundle: File, noBackupDir: File) : TurnModel, AutoCloseable {
    private val engine: Engine
    var lastTokenCount = 0; private set

    init {
        ExperimentalFlags.convertCamelToSnakeCaseInToolDescription = false
        engine = Engine(AssistantController.engineConfig(bundle.absolutePath, false, false, AssistantController.resolveEngineCacheDir(noBackupDir, false)))
        engine.initialize()
    }

    private fun sampler() = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 0)
    private fun texts(m: Message) = m.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }

    private suspend fun <T> conversation(config: ConversationConfig, block: suspend (Conversation, Generation) -> T): T {
        val current = engine.createConversation(config)
        val gen = Generation()
        try { return block(current, gen) } finally {
            if (gen.inFlight) runCatching { current.cancelProcess() }
            runCatching { current.close() }
        }
    }

    override suspend fun pass(spec: PassSpec): Message = conversation(ConversationConfig(
        tools = if (!spec.allowSearch) emptyList() else if (spec.notes) listOf(tool(NotesTools()))
            else if (spec.wiki) listOf(tool(WikipediaSearch.tools(firstLookup = spec.firstLookup))) else listOf(tool(WebSearchTools())),
        automaticToolCalling = false, systemInstruction = Contents.of(listOf(Content.Text(spec.system))),
        initialMessages = spec.transcript, maxOutputToken = CHAT_OUTPUT_TOKENS, extraContext = model.extraContext, samplerConfig = sampler(),
    )) { current, gen ->
        val incoming = spec.next.contents.contents.filterIsInstance<Content.Text>().sumOf { estimateTokens(it.text) } +
            spec.next.contents.contents.filterIsInstance<Content.ToolResponse>().sumOf { estimateTokens(it.response.toString()) }
        requireWebContextFits(current.getTokenCount(), incoming)
        val response = WebReplyBuffer()
        val calls = mutableListOf<ToolCall>()
        current.stream(spec.next, gen).collect { message -> calls += message.toolCalls; response.append(texts(message)) }
        lastTokenCount = current.getTokenCount()
        Message.model(Contents.of(listOf(Content.Text(stripThinking(response.result())))), calls)
    }

    override suspend fun chat(system: String, history: List<ChatTurn>, text: String, onResponse: suspend (String) -> Unit): String =
        conversation(ConversationConfig(
            tools = emptyList(), automaticToolCalling = false, systemInstruction = Contents.of(listOf(Content.Text(system))),
            initialMessages = historyMessages(history), maxOutputToken = CHAT_OUTPUT_TOKENS, extraContext = model.extraContext, samplerConfig = sampler(),
        )) { current, gen ->
            require(current.getTokenCount() + estimateTokens(text) + CHAT_OUTPUT_TOKENS + 64 < CONTEXT_TOKENS)
            var response = ""
            onResponse(response)
            current.stream(Message.user(text), gen).collect { message ->
                require(message.toolCalls.isEmpty()) { "Chat cannot call tools" }
                response += texts(message)
                onResponse(stripThinking(response))
            }
            lastTokenCount = current.getTokenCount()
            response
        }

    override suspend fun savedText(system: String, history: List<ChatTurn>, content: String): String = conversation(ConversationConfig(
        tools = emptyList(), automaticToolCalling = false, systemInstruction = Contents.of(listOf(Content.Text(system))),
        initialMessages = historyMessages(history), maxOutputToken = CHAT_OUTPUT_TOKENS, extraContext = model.extraContext, samplerConfig = sampler(),
    )) { current, gen ->
        requireWebContextFits(current.getTokenCount(), estimateTokens(content))
        val reply = WebReplyBuffer()
        current.stream(Message.user(content), gen).collect { message ->
            require(message.toolCalls.isEmpty()) { "Saved-source chat cannot call tools" }
            reply.append(texts(message))
        }
        lastTokenCount = current.getTokenCount()
        reply.result()
    }

    /** Text only: the eval has no vision backend (stored or OCR text). */
    override suspend fun attachment(system: String, history: List<ChatTurn>, vision: Boolean, block: suspend (AttachmentSession) -> Unit) {
        require(!vision) { "Eval model has no vision backend" }
        conversation(ConversationConfig(
            tools = emptyList(), automaticToolCalling = false, systemInstruction = Contents.of(listOf(Content.Text(system))),
            initialMessages = historyMessages(history), maxOutputToken = ATTACHMENT_ANSWER_MAX_OUTPUT_TOKENS, extraContext = model.extraContext, samplerConfig = sampler(),
        )) { current, gen ->
            block(object : AttachmentSession {
                override fun tokenCount() = current.getTokenCount()
                override suspend fun send(contents: List<Content>, onResponse: suspend (String) -> Unit): String {
                    var response = ""
                    onResponse("")
                    current.stream(Message.user(Contents.of(contents)), gen).collect { message ->
                        require(message.toolCalls.isEmpty())
                        response += texts(message)
                        require(response.length <= 8192)
                        onResponse(stripThinking(response))
                    }
                    return response
                }
            })
            lastTokenCount = current.getTokenCount()
        }
    }

    override fun close() = engine.close()
}
