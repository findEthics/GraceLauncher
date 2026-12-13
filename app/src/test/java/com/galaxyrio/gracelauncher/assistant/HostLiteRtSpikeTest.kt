package com.galaxyrio.gracelauncher.assistant

import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeNotNull
import org.junit.Test

/**
 * G0 spike (opt-in, evidence not CI): loads a real bundle through `litertlm-jvm` on the host.
 * Run: `-PhostModelPath=<bundle> [-PhostBackend=cpu|gpu] --rerun`. Skipped when the property is absent.
 * E4B runs 5 prompts x 2 and must repeat identically; other models run one prompt once.
 */
@OptIn(ExperimentalApi::class)
class HostLiteRtSpikeTest {
    private val prompts = listOf(
        "What is 17 plus 25?",
        "Name the capital of Australia in one sentence.",
        "Give me two tips for a good night's sleep.",
        "Explain what a prime number is in one sentence.",
        "Write one short sentence about the sea.",
    )

    @Test fun hostEngineLoadsAndRepeats() {
        val path = System.getProperty("hostModelPath")
        assumeNotNull(path)
        val backend = System.getProperty("hostBackend") ?: "cpu"
        val file = File(path!!)
        val model = AssistantModel.entries.first { file.name.endsWith(it.filename) }
        val e4b = model == AssistantModel.Gemma4E4B
        val cache = File(file.parentFile.parentFile, "cache/${model.name}-$backend").apply { mkdirs() }
        ExperimentalFlags.convertCamelToSnakeCaseInToolDescription = false
        ExperimentalFlags.enableBenchmark = true

        val loadStart = System.nanoTime()
        val engine = Engine(AssistantController.engineConfig(file.absolutePath, backend == "gpu", false, cache.absolutePath))
        engine.initialize()
        val loadSeconds = (System.nanoTime() - loadStart) / 1e9

        val runs = JSONArray()
        val outputs = HashMap<String, MutableList<String>>()
        try {
            val selected = if (e4b) prompts else prompts.take(1)
            repeat(if (e4b) 2 else 1) { run ->
                for (prompt in selected) {
                    val conversation = engine.createConversation(ConversationConfig(
                        tools = emptyList(), automaticToolCalling = false,
                        systemInstruction = Contents.of(listOf(Content.Text(CHAT_INSTRUCTIONS))),
                        maxOutputToken = 128, extraContext = model.extraContext,
                        samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 0),
                    ))
                    val start = System.nanoTime()
                    val text = conversation.use {
                        val reply = it.sendMessage(Message.user(prompt))
                        val info = it.getBenchmarkInfo()
                        val wall = (System.nanoTime() - start) / 1e9
                        runs.put(JSONObject()
                            .put("run", run).put("prompt", prompt).put("wallSeconds", wall)
                            .put("prefillTokens", info.lastPrefillTokenCount).put("decodeTokens", info.lastDecodeTokenCount)
                            .put("prefillTokPerSec", info.lastPrefillTokensPerSecond)
                            .put("decodeTokPerSec", info.lastDecodeTokensPerSecond)
                            .put("ttftSeconds", info.timeToFirstTokenInSecond))
                        reply.contents.contents.filterIsInstance<Content.Text>().joinToString("") { c -> c.text }
                    }
                    outputs.getOrPut(prompt) { mutableListOf() }.add(text)
                }
            }
        } finally { engine.close() }

        val identical = outputs.values.all { it.size < 2 || it.toSet().size == 1 }
        val report = JSONObject().put("model", model.name).put("backend", backend).put("loadSeconds", loadSeconds)
            .put("identicalAcrossRuns", identical).put("runs", runs)
            .put("outputs", JSONObject(outputs.mapValues { JSONArray(it.value) }))
        val out = File("build/reports/harness-eval/g0/${model.name}-$backend.json")
        out.parentFile.mkdirs()
        out.writeText(report.toString(2))
        if (e4b) assertEquals("outputs differ between runs", true, identical)
    }
}
