package com.galaxyrio.gracelauncher.assistant

import android.app.Activity
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.galaxyrio.gracelauncher.BuildConfig
import com.galaxyrio.gracelauncher.MainActivity
import com.galaxyrio.gracelauncher.ui.LauncherViewModel
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opt-in (-e newsLatency true) live Web vs News latency benchmark: live model + network, fixed questions, no answer text stored. */
class NewsLatencyTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private var scenario: ActivityScenario<out Activity>? = null
    private lateinit var assistant: AssistantController
    private val questions = listOf("What are the top news headlines today?", "What's the latest tech news?",
        "What's the latest news about Ukraine?", "Any news from Germany today?")
    private val runs = JSONArray()

    @Test fun webVersusNews() {
        assumeTrue("Opt-in live benchmark", InstrumentationRegistry.getArguments().getString("newsLatency") == "true")
        assertTrue("Web is unavailable in this debug build", BuildConfig.TAVILY_API_KEY.isNotBlank())
        scenario = ActivityScenario.launch(MainActivity::class.java).also { s -> s.onActivity { assistant = ViewModelProvider(it)[LauncherViewModel::class.java].assistant } }
        try {
            assertTrue("Assistant must be enabled with its model ready", compose.runOnIdle { assistant.enabled && assistant.ready() })
            assertEquals("Gemma4E4B must be selected", AssistantModel.Gemma4E4B, compose.runOnIdle { assistant.selected })
            val repo = assistant.newsRepository
            runBlocking { repo.ensureFresh(15_000) } // warm archive, not timed
            val warm = runBlocking { repo.ensureFresh(1_000) }
            record("warmup", -1, "News", 0, 0, 0, "-", warm.feedsOk, warm.feedsFailed, warm.items.size)
            for (round in 1..2) for ((index, q) in questions.withIndex()) {
                for (source in listOf(ChatSource.WEB, ChatSource.NEWS)) timed("round$round", index, source, q, cold = false)
            }
            runBlocking { repo.forceStale() }
            timed("cold", 0, ChatSource.NEWS, questions[0], cold = true)
        } finally {
            scenario?.close()
            val dir = File(context.filesDir, "news-latency").apply { mkdirs() }
            File(dir, "latest.json").writeText(JSONObject().put("runs", runs).toString(2))
        }
        fun median(label: String) = runs.let { r -> (0 until r.length()).map(r::getJSONObject) }
            .filter { it.getString("phase").startsWith("round") && it.getString("source") == label }.map { it.getLong("totalMs") }.sorted().let { (it[3] + it[4]) / 2.0 }
        val web = median("WEB"); val news = median("NEWS")
        android.util.Log.w("NewsLatency", "medianWebMs=$web medianNewsMs=$news ratio=${news / web}")
    }

    private fun timed(phase: String, index: Int, source: ChatSource, question: String, cold: Boolean) {
        fresh(source)
        val before = compose.runOnIdle { assistant.chat.turns.lastOrNull()?.id ?: 0 }
        compose.onNodeWithTag("assistant_chat_input").performTextReplacement(question)
        val start = SystemClock.elapsedRealtime()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        var firstToken = -1L
        compose.waitUntil(10 * 60_000L) {
            val turn = assistant.chat.turns.lastOrNull()?.takeIf { it.id > before }
            if (turn != null && firstToken < 0 && turn.response.isNotBlank()) firstToken = SystemClock.elapsedRealtime() - start
            turn != null && turn.complete && !assistant.busy
        }
        val total = SystemClock.elapsedRealtime() - start
        val turn = compose.runOnIdle { assistant.chat.turns.last() }
        // Mode: News turns report archive/web; the keyword/headline split follows from the fixed question list.
        val mode = when {
            source == ChatSource.WEB -> "web"
            turn.newsStatus == NewsStatus.WebFallback -> "fallback"
            index == 2 -> "topic" else -> "headline"
        }
        record(phase, index, source.name, total, if (firstToken < 0) total else firstToken, if (cold) 1 else 0, mode + ":" + (turn.newsStatus?.javaClass?.simpleName ?: "-"),
            assistant.newsRepository.lastOk, assistant.newsRepository.lastFailed, turn.sources.size, turn.response.isNotBlank())
    }

    private fun record(phase: String, index: Int, source: String, total: Long, first: Long, cold: Int, mode: String, ok: Int, failed: Int, cards: Int, replied: Boolean = true) {
        runs.put(JSONObject().put("phase", phase).put("q", index).put("source", source).put("totalMs", total).put("firstTokenMs", first)
            .put("cold", cold).put("mode", mode).put("feedsOk", ok).put("feedsFailed", failed).put("cards", cards).put("replied", replied)
            .put("feeds", JSONArray().also { a -> assistant.newsRepository.lastOutcomes.forEach { a.put(JSONObject().put("id", it.feedId).put("reason", it.reason ?: "OK").put("ms", it.durationMs)) } }))
    }

    private fun fresh(source: ChatSource) {
        if (compose.runOnIdle { assistant.chat.visible }) {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            if (compose.runOnIdle { assistant.chat.visible }) instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        }
        compose.waitUntil(10_000) { assistant.homeShortcutEligible }
        compose.onNodeWithTag("assistant_chat_button").performClick()
        compose.onNodeWithTag("assistant_tools").performClick()
        compose.onNodeWithTag(if (source == ChatSource.NEWS) "assistant_news_option" else "assistant_web_search_option").performClick()
    }
}
