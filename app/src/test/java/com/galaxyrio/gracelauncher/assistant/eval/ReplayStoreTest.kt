package com.galaxyrio.gracelauncher.assistant.eval

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplayStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun req(query: String, max: Int = 20, extra: String = "") =
        """{"query":"$query","search_depth":"basic","max_results":$max,"chunks_per_source":2,"include_answer":false,"include_raw_content":false$extra}"""

    private fun body(n: Int) = JSONObject().put("results", org.json.JSONArray().also { a ->
        repeat(n) { a.put(JSONObject().put("title", "t$it").put("url", "https://e.example/$it").put("content", "c$it")) }
    }).toString()

    private class Live(val tavilyBody: String = """{"results":[]}""", val wikiBody: String = "{}") : LiveFetcher {
        val tavilyCalls = mutableListOf<String>()
        val wikiCalls = mutableListOf<String>()
        override suspend fun tavily(requestJson: String): String { tavilyCalls += requestJson; return tavilyBody }
        override suspend fun wikipedia(url: String, maxDecodedBytes: Int): String { wikiCalls += url; return wikiBody }
    }

    @Test fun tavilyKeyIgnoresCaseWhitespaceAndFieldOrderAndMaxResults() {
        val a = ReplayKeys.tavily(req("Who  won the   Cup?"))
        val b = ReplayKeys.tavily("""{"max_results":3,"include_answer":false,"chunks_per_source":2,"search_depth":"basic","query":" who won the cup? "}""")
        assertEquals(a, b)
    }

    @Test fun tavilyKeyChangesWithEveryCoveredParameter() {
        val base = ReplayKeys.tavily(req("q"))
        assertNotEquals(base, ReplayKeys.tavily(req("q", extra = ""","topic":"news"""")))
        assertNotEquals(base, ReplayKeys.tavily(req("q", extra = ""","time_range":"day"""")))
        assertNotEquals(base, ReplayKeys.tavily(req("q", extra = ""","country":"germany"""")))
        assertNotEquals(base, ReplayKeys.tavily(req("q").replace("basic", "advanced")))
        assertNotEquals(base, ReplayKeys.tavily(req("q").replace("\"chunks_per_source\":2", "\"chunks_per_source\":3")))
        assertNotEquals(base, ReplayKeys.tavily(req("q").replace("\"include_answer\":false", "\"include_answer\":true")))
        assertNotEquals(base, ReplayKeys.tavily(req("other")))
    }

    /** Same vectors as tools/harness-eval/tests/test_replay.py: the Python and Kotlin keys must agree. */
    @Test fun keysMatchThePythonScorerVectors() {
        assertEquals("e417adeaaf86a2a4ce6c3d9743858b55306d89b250f72eef9994a1ebd26153ad", ReplayKeys.tavily(
            """{"query":"  Who  won the Cup? ","search_depth":"basic","max_results":20,"chunks_per_source":2,"include_answer":false,"topic":"news"}"""))
        assertEquals("931764c20eb927f4bd3bb9d5f5e789ba2f14b2db793beb620688850a40e7a9d9",
            ReplayKeys.wikipedia("HTTPS://EN.Wikipedia.org/w/api.php?titles=Ada&format=json&action=query#x"))
    }

    @Test fun wikipediaKeyNormalizesHostFragmentAndParameterOrder() {
        val a = ReplayKeys.wikipedia("https://en.wikipedia.org/w/api.php?action=query&format=json&titles=Ada#x")
        val b = ReplayKeys.wikipedia("HTTPS://EN.Wikipedia.org/w/api.php?titles=Ada&format=json&action=query")
        assertEquals(a, b)
        assertNotEquals(a, ReplayKeys.wikipedia("https://en.wikipedia.org/w/api.php?action=query&format=json&titles=Bob"))
    }

    @Test fun smallerMaxResultsIsServedByTruncatingALargerRecording() = runBlocking {
        val frozen = ReplayLayer().apply { putTavily(req("q", 20), body(8)) }
        val store = ReplayStore(frozen)
        val served = JSONObject(store.tavily(req("q", 3))).getJSONArray("results")
        assertEquals(3, served.length())
        assertEquals("t0", served.getJSONObject(0).getString("title"))
        assertEquals(8, JSONObject(store.tavily(req("q", 20))).getJSONArray("results").length())
    }

    @Test fun largerRequestThanRecordedIsAMiss() {
        val store = ReplayStore(ReplayLayer().apply { putTavily(req("q", 5), body(5)) })
        assertThrows(ReplayMissException::class.java) { runBlocking { store.tavily(req("q", 20)) } }
        assertEquals(1, store.misses)
    }

    @Test fun missWithoutLiveBudgetIsAnInfraError() {
        val live = Live()
        val store = ReplayStore(ReplayLayer(), live = live, liveBudget = 0)
        assertThrows(ReplayMissException::class.java) { runBlocking { store.tavily(req("q")) } }
        assertTrue(live.tavilyCalls.isEmpty())
    }

    @Test fun liveFetchRecordsToOverlayLedgersAndConsumesBudget() = runBlocking {
        val dir = tmp.newFolder("overlay")
        val live = Live(tavilyBody = body(4))
        val ledger = mutableListOf<LedgerEntry>()
        val store = ReplayStore(ReplayLayer(), ReplayLayer(), dir, live, liveBudget = 1, ledger = ledger::add)
        store.tavily(req("q"))
        store.tavily(req("q")) // now replayed from the overlay, no second credit
        assertEquals(1, live.tavilyCalls.size)
        assertEquals(1, store.liveTavilyCalls)
        assertEquals(listOf(LedgerEntry("tavily", ReplayKeys.tavily(req("q")), 1)), ledger)
        assertThrows(ReplayMissException::class.java) { runBlocking { store.tavily(req("another")) } } // budget exhausted
        // persisted: a fresh store over the same overlay dir replays without live access
        val again = ReplayStore(ReplayLayer(), ReplayFiles.load(dir))
        assertEquals(4, JSONObject(again.tavily(req("q"))).getJSONArray("results").length())
    }

    @Test fun frozenWinsOverOverlay() = runBlocking {
        val frozen = ReplayLayer().apply { putTavily(req("q"), """{"results":[{"title":"frozen","url":"https://e.example/f","content":"c"}]}""") }
        val overlay = ReplayLayer().apply { putTavily(req("q"), """{"results":[{"title":"overlay","url":"https://e.example/o","content":"c"}]}""") }
        val got = JSONObject(ReplayStore(frozen, overlay).tavily(req("q"))).getJSONArray("results").getJSONObject(0).getString("title")
        assertEquals("frozen", got)
    }

    @Test fun wikipediaReplaysAndRecordsLive() = runBlocking {
        val live = Live(wikiBody = """{"parse":{}}""")
        val ledger = mutableListOf<LedgerEntry>()
        val store = ReplayStore(ReplayLayer(), ReplayLayer(), null, live, liveBudget = 0, ledger = ledger::add)
        assertEquals("""{"parse":{}}""", store.wikipedia("https://en.wikipedia.org/w/api.php?a=1", 65_536))
        assertEquals("""{"parse":{}}""", store.wikipedia("https://EN.wikipedia.org/w/api.php?a=1", 65_536))
        assertEquals(1, live.wikiCalls.size)
        assertEquals(0, ledger.single().credits) // Wikipedia is free
        assertEquals(0, store.liveTavilyCalls)
    }

    @Test fun wikipediaMissWithoutLiveAccessIsAnInfraError() {
        assertThrows(ReplayMissException::class.java) { runBlocking { ReplayStore(ReplayLayer()).wikipedia("https://en.wikipedia.org/w/api.php?a=1", 65_536) } }
    }
}
