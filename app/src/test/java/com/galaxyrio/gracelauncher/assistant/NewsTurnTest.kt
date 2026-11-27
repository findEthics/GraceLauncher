package com.galaxyrio.gracelauncher.assistant

import com.galaxyrio.gracelauncher.assistant.NewsFixtures.T0
import com.galaxyrio.gracelauncher.assistant.NewsFixtures.feedA
import com.galaxyrio.gracelauncher.assistant.NewsFixtures.feedB
import java.io.IOException
import java.time.ZoneId
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class NewsTurnTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun stop() = scope.cancel()

    private inner class Harness(
        var fetch: suspend (NewsFeed) -> String = { f ->
            if (f.id == "a") NewsFixtures.rss(T0, Triple("Ukraine talks resume in Geneva", "Negotiators met", 30), Triple("Markets rise on rate hopes", "Stocks up", 10), tag = "a")
            else NewsFixtures.rss(T0, Triple("Ukraine ceasefire hopes grow", "Leaders speak", 50), Triple("New phone launched", "Gadget news", 5), tag = "b")
        },
        var tavily: suspend (String) -> List<WebSource> = { listOf(WebSource("Web result", "https://w.example/1", "Web excerpt", "2026-11-27"), WebSource("Web two", "https://w.example/2", "Excerpt two")) },
        val store: NewsFixtures.MemoryStore = NewsFixtures.MemoryStore(),
        deadlineMs: Long = NewsRepository.FEED_DEADLINE_MS,
    ) {
        var now = T0
        val fetches = mutableListOf<String>(); val queries = mutableListOf<String>()
        val systems = mutableListOf<String>(); val inputs = mutableListOf<String>()
        val shown = mutableListOf<List<WebSource>>(); val statuses = mutableListOf<NewsStatus>(); val empties = mutableListOf<String>()
        val repo = NewsRepository(store, listOf(feedA, feedB), { f -> fetches += f.url; fetch(f) }, { now }, scope, deadlineMs)
        suspend fun ask(q: String, memory: String = ""): Boolean = NewsTurn(repo, { queries += it; tavily(it) }, { now }, ZoneId.of("UTC"), "NO NEWS")
            .run(q, 2_000, { s, st -> shown += s; statuses += st }, { sys, input -> systems += sys + memory; inputs += input }, { empties += it })
    }

    @Test fun headlineQuestionRunsOneInferenceFromArchiveWithFreshStatus() = runBlocking {
        val h = Harness()
        assertTrue(h.ask("What's the latest news?"))
        assertEquals(1, h.inputs.size); assertTrue(h.queries.isEmpty())
        assertEquals(NewsStatus.Fresh(T0), h.statuses.single())
        assertTrue(h.inputs.single().startsWith("Question: What's the latest news?"))
        assertTrue(h.inputs.single().contains("[1] Headline:")); assertTrue(h.inputs.single().contains("Pub "))
        assertEquals(4, h.shown.single().size); assertTrue(h.shown.single().all { it.provider == ChatSource.NEWS })
        assertTrue(h.shown.single().all { WebSource.safeUrl(it.url) && it.publishedDate != null })
        assertTrue(h.systems.single().contains("2027-01-15")) // current date for relative wording
    }

    @Test fun coldArchiveWithOneHungFeedIsStillFreshWithOneInference() = runBlocking {
        val h = Harness(deadlineMs = 300, fetch = { f -> if (f.id == "a") awaitCancellation() else NewsFixtures.rss(T0, Triple("Ukraine ceasefire hopes grow", "Leaders speak", 50), tag = "b") })
        assertTrue(h.ask("What's the latest news?"))
        assertEquals(1, h.inputs.size); assertEquals(NewsStatus.Fresh(T0), h.statuses.single())
    }

    @Test fun topicWithTwoHitsUsesArchiveOnly() = runBlocking {
        val h = Harness(); h.ask("latest on Ukraine")
        assertTrue(h.queries.isEmpty())
        assertEquals(setOf("Ukraine talks resume in Geneva", "Ukraine ceasefire hopes grow"), h.shown.single().map { it.title }.toSet())
    }

    @Test fun topicWithFewHitsCallsTavilyOnceWithQuestion() = runBlocking {
        val h = Harness()
        assertTrue(h.ask("latest on Brexit negotiations"))
        assertEquals(listOf("latest on Brexit negotiations"), h.queries)
        assertEquals(NewsStatus.WebFallback, h.statuses.single())
        assertEquals(1, h.inputs.size)
        assertTrue(h.shown.single().all { it.provider == ChatSource.WEB })
    }

    @Test fun overlongQuestionFallsBackToKeywordQueryWithin256Bytes() = runBlocking {
        val h = Harness()
        val q = (1..60).joinToString(" ") { "zzquux$it" } // 400+ bytes, no archive hits
        h.ask(q)
        val sent = h.queries.single()
        assertTrue(sent.isNotBlank()); assertTrue(sent.toByteArray().size <= 256); assertTrue(sent.startsWith("zzquux1 "))
    }

    @Test fun tavilyFailureWithOneArchiveHitStillAnswersFromArchive() = runBlocking {
        val h = Harness(tavily = { throw WebSearchFailure(WebSearchFailure.Reason.NETWORK) })
        assertTrue(h.ask("news about geneva"))
        assertEquals(1, h.inputs.size); assertEquals(NewsStatus.Fresh(T0), h.statuses.single())
        assertEquals(listOf("Ukraine talks resume in Geneva"), h.shown.single().map { it.title })
    }

    @Test fun offlineEmptyArchiveAndTavilyFailureGivesFixedMessageWithoutInference() = runBlocking {
        val h = Harness(fetch = { throw IOException("offline") }, tavily = { throw WebSearchFailure(WebSearchFailure.Reason.NETWORK) })
        assertFalse(h.ask("What's the news?"))
        assertEquals(listOf("NO NEWS"), h.empties); assertTrue(h.inputs.isEmpty()); assertTrue(h.shown.isEmpty()); assertTrue(h.statuses.isEmpty())
        assertEquals(1, h.queries.size)
    }

    @Test fun offlineWithArchiveIsCachedStatus() = runBlocking {
        val h = Harness(); h.ask("news")
        h.fetch = { throw IOException("offline") }; h.now += 3 * 3_600_000L
        h.ask("latest news please")
        assertEquals(NewsStatus.Cached(T0), h.statuses.last()); assertEquals(2, h.inputs.size)
        assertTrue(h.inputs.last().contains("3 h ago") || h.inputs.last().contains("4 h ago"))
    }

    @Test fun offlineEmptyArchiveWithWorkingTavilyFallsBack() = runBlocking {
        val h = Harness(fetch = { throw IOException("offline") })
        assertTrue(h.ask("What's the news?"))
        assertEquals(NewsStatus.WebFallback, h.statuses.single())
    }

    @Test fun memoryReachesOnlyTheInferenceSystemNeverFetchOrTavily() = runBlocking {
        val h = Harness()
        h.ask("latest on Brexit", memory = "\nMEMSECRET-lives-in-Berlin")
        assertTrue(h.systems.single().contains("MEMSECRET"))
        assertTrue((h.fetches + h.queries).none { it.contains("MEMSECRET") || it.contains("Berlin") })
    }

    @Test fun evidenceDropsTrailingItemsToFitBudgetAndCardsMatch() {
        val items = (1..8).map { NewsEvidence.Entry(WebSource("Headline number $it about something", "https://n.example/$it", "x".repeat(400), "2026-11-27", ChatSource.NEWS), "Pub", T0 - it * 60_000L) }
        val e = NewsEvidence.build(items, T0, 250, ZoneId.of("UTC"))
        assertTrue(estimateTokens(e.text) <= 250); assertTrue(e.sources.size in 1 until 8)
        assertEquals(e.sources.size, Regex("(?m)^\\[\\d+] Headline:").findAll(e.text).count())
        assertTrue(Regex("\\[\\d+] Headline: .{1,96}").containsMatchIn(e.text))
    }
}
