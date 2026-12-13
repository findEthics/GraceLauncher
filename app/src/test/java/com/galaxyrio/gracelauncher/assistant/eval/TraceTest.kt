package com.galaxyrio.gracelauncher.assistant.eval

import com.galaxyrio.gracelauncher.assistant.ChatSource
import com.galaxyrio.gracelauncher.assistant.ChatTurn
import com.galaxyrio.gracelauncher.assistant.PassSpec
import com.galaxyrio.gracelauncher.assistant.WebSource
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Message
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TraceTest {
    private val rig = { EvalFakeModel(passes = listOf(EvalFakeModel.text("final [1]")), chatReply = "hi there") }

    @Test fun recordingModelCapturesEveryShapeWithoutChangingResults() = runBlocking {
        val fake = EvalFakeModel(passes = listOf(EvalFakeModel.call("q")), chatReply = "chat out", savedReply = "saved out", attachmentReply = "att out")
        val rec = RecordingTurnModel(fake)
        val spec = PassSpec(true, false, true, "SYS", emptyList(), Message.user("question"))
        assertEquals("q", rec.pass(spec).toolCalls.single().arguments["query"])
        val history = listOf(ChatTurn(1, "earlier q", false, "earlier a", complete = true, inContext = true))
        assertEquals("chat out", rec.chat("CSYS", history, "now?") {})
        assertEquals("saved out", rec.savedText("SSYS", emptyList(), "content"))
        rec.attachment("ASYS", emptyList(), false) { it.send(listOf(Content.Text("doc + q"))) {} }

        val passes = rec.drain()
        assertEquals(listOf("pass", "chat", "savedText", "attachment"), passes.map { it.kind })
        assertTrue(passes[0].input.contains("SYS") && passes[0].input.contains("question"))
        assertTrue(passes[0].output.contains("search_web") && passes[0].toolCalls.single().contains("q"))
        assertTrue(passes[1].input.contains("CSYS") && passes[1].input.contains("earlier a") && passes[1].input.contains("now?"))
        assertEquals("chat out", passes[1].output)
        assertTrue(passes[3].input.contains("ASYS") && passes[3].input.contains("doc + q"))
        assertEquals("att out", passes[3].output)
        assertTrue(passes.all { it.millis >= 0 })
        assertTrue(rec.drain().isEmpty()) // drained
    }

    @Test fun taskTraceJsonCarriesPassesCountsSourcesAndFailures() {
        val turn = TurnTrace(
            user = "u", source = "WEB", reply = "answer [1]", status = "REPLIED",
            sources = listOf(WebSource("T", "https://e.example/a", "body", "2026-01-01")), warning = "", newsStatus = null, memoryUsed = false,
            passes = listOf(PassTrace("pass", "in", "out", 12, listOf("search_web{query=q}"))),
            tavilyRequests = listOf("""{"query":"q"}"""), wikipediaUrls = emptyList(), millis = 34, failure = null, infra = null,
        )
        val trace = TaskTrace("web-1", "2026-12-01T09:00:00+01:00", listOf(turn))
        val json = JSONObject(trace.toJson().toString())
        assertEquals("web-1", json.getString("task"))
        assertEquals("answer [1]", json.getString("reply"))
        assertEquals(1, json.getInt("model_calls"))
        assertEquals(1, json.getInt("tavily_calls"))
        val t = json.getJSONArray("turns").getJSONObject(0)
        assertEquals("https://e.example/a", t.getJSONArray("sources").getJSONObject(0).getString("url"))
        assertEquals("in", t.getJSONArray("passes").getJSONObject(0).getString("input"))
        assertTrue(t.isNull("failure") && t.isNull("infra"))
        assertFalse(json.getBoolean("infra_error"))
    }

    @Test fun lastTurnReplyAndInfraFlagComeFromTheTurns() {
        val ok = TurnTrace("a", "NONE", "first", "REPLIED", emptyList(), "", null, false, emptyList(), emptyList(), emptyList(), 1, null, null)
        val bad = TurnTrace("b", "NONE", "", "FAILED", emptyList(), "", null, false, emptyList(), emptyList(), emptyList(), 1, "IllegalStateException", "replay miss")
        val trace = TaskTrace("t", "now", listOf(ok, bad))
        assertEquals("", trace.reply)
        assertTrue(trace.infraError)
        assertEquals(2, trace.toJson().getJSONArray("turns").length())
    }
}
