package com.galaxyrio.gracelauncher.assistant.eval

import com.galaxyrio.gracelauncher.assistant.AssistantModel
import com.galaxyrio.gracelauncher.assistant.HostTurnModel
import com.galaxyrio.gracelauncher.assistant.NewsArchive
import com.galaxyrio.gracelauncher.assistant.httpWikipediaTransport
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeNotNull
import org.junit.Test

/**
 * Opt-in host runner (evidence, not CI): skipped unless `-PharnessEval=<split dir>` is passed. Layout of the split dir:
 * `tasks.jsonl`, `fixtures/` (frozen news archives), `replay/` (frozen recordings). Other properties:
 * `hostModelPath`, `hostBackend` (cpu|gpu), `evalOut`, `evalHarness` (current|vanilla), `evalTasks` (comma ids),
 * `evalOverlay` (writable replay dir), `evalLiveBudget` (Tavily credits; the key comes only from env `TAVILY_API_KEY`).
 */
class HostEvalTest {
    @Test fun run() {
        val splitDir = System.getProperty("harnessEval")?.let(::File)
        assumeNotNull(splitDir)
        splitDir!!
        val bundle = File(requireNotNull(System.getProperty("hostModelPath")) { "hostModelPath is required" })
        val gpu = System.getProperty("hostBackend") == "gpu"
        val out = File(requireNotNull(System.getProperty("evalOut")) { "evalOut is required" }).apply { mkdirs() }
        val model = AssistantModel.entries.first { bundle.name.endsWith(it.filename) }
        val ids = System.getProperty("evalTasks")?.split(',')?.filter { it.isNotBlank() }?.toSet()
        val tasks = EvalTasks.parse(File(splitDir, "tasks.jsonl").readLines()).let { if (ids == null) it else EvalTasks.select(it, ids) }
        val budget = System.getProperty("evalLiveBudget")?.toInt() ?: 0
        val overlayDir = System.getProperty("evalOverlay")?.let(::File)?.also { it.mkdirs() }
        val ledger = File(out, "ledger.jsonl")
        val replay = ReplayStore(
            frozen = File(splitDir, "replay").takeIf { it.isDirectory }?.let(ReplayFiles::load) ?: ReplayLayer(),
            overlay = overlayDir?.let(ReplayFiles::load) ?: ReplayLayer(), overlayDir = overlayDir,
            live = if (budget > 0) LiveHttp(requireNotNull(System.getenv("TAVILY_API_KEY")) { "TAVILY_API_KEY is required for a live budget" }) else null,
            liveBudget = budget,
            ledger = { ledger.appendText(JSONObject().put("kind", it.kind).put("key", it.key).put("credits", it.credits).toString() + "\n") },
        )
        val strings = AppStrings.load(File("src/main/res/values/strings.xml"))
        val harnessName = System.getProperty("evalHarness") ?: "current"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val cache = File(bundle.parentFile.parentFile, "cache/${model.name}-${if (gpu) "gpu" else "cpu"}")
        HostTurnModel(model, bundle, gpu, cache).use { host ->
            val runner = EvalRunner(RecordingTurnModel(host), replay, { task ->
                task.newsArchive?.let { NewsArchive.fromJson(File(splitDir, "fixtures/$it").readText()) } ?: NewsArchive.EMPTY
            }, strings, scope, model, harness = if (harnessName == "vanilla") ({ c -> VanillaHarness(c) }) else ({ c -> EngineHarness(c) }))
            runBlocking {
                for (task in tasks) EvalOutput.writeTrace(out, runner.run(task))
            }
        }
        scope.cancel()
        File(out, "run.json").writeText(EvalOutput.meta(tasks.map { it.id }, harnessName, model.name, if (gpu) "gpu" else "cpu")
            .put("tavily_live_calls", replay.liveTavilyCalls).put("replay_misses", replay.misses).toString(2))
    }

    /** The only place the Tavily key is used; it is never written anywhere. */
    private class LiveHttp(private val key: String) : LiveFetcher {
        override suspend fun tavily(requestJson: String): String {
            val c = URL("https://api.tavily.com/search").openConnection() as HttpURLConnection
            try {
                c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10_000; c.readTimeout = 20_000
                c.setRequestProperty("Authorization", "Bearer $key"); c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(requestJson.toByteArray()) }
                check(c.responseCode == 200) { "Tavily HTTP ${c.responseCode}" }
                return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }.let(::bmpOnly)
            } finally { c.disconnect() }
        }
        override suspend fun wikipedia(url: String, maxDecodedBytes: Int) = bmpOnly(httpWikipediaTransport(url, maxDecodedBytes))

        /** litertlm-jvm aborts the process on a non-BMP character (e.g. an emoji) in a prompt; recordings drop them so host and device see the same text. */
        private fun bmpOnly(text: String) = text.filter { !it.isSurrogate() }.replace(Regex("\\\\u[dD][89a-fA-F][0-9a-fA-F]{2}"), "")
    }
}
