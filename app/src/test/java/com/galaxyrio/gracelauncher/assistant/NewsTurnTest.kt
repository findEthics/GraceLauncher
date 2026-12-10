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
        val repo = NewsRepository(store, { listOf(feedA, feedB) }, { f -> fetches += f.url; fetch(f) }, { now }, scope, deadlineMs)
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

    @Test fun unselectedRegionTriggersOneOffFetchOfAtMost4CatalogFeedsWithoutChangingSettings() = runBlocking {
        val jp = (1..6).map { NewsFeed("jp$it", "JP$it", "https://jp$it.example/rss", NewsRegion.JAPAN, setOf(NewsTopic.TOP), it <= 5) }
        val fetched = java.util.Collections.synchronizedList(mutableListOf<String>())
        val repo = NewsRepository(NewsFixtures.MemoryStore(), { listOf(feedA, feedB) },
            { f -> fetched += f.id; NewsFixtures.rss(T0, Triple("Tokyo budget approved", "Japan cabinet", 5), Triple("Osaka rail opens", "Japan", 8), tag = f.id) }, { T0 }, scope)
        val shown = mutableListOf<List<WebSource>>()
        val turn = NewsTurn(repo, { emptyList() }, { T0 }, ZoneId.of("UTC"), "NO NEWS") { region, topic -> oneOffFeeds(region, topic, jp) }
        assertTrue(turn.run("japan news", 2_000, { s, _ -> shown += s }, { _, _ -> }, { }))
        assertEquals(listOf("a", "b"), fetched.filter { !it.startsWith("jp") }.sorted())
        val oneOff = fetched.filter { it.startsWith("jp") }
        assertEquals(4, oneOff.size); assertTrue(oneOff.all { it != "jp6" }) // max 4, defaultOn preferred
        assertTrue(shown.single().any { it.title.contains("Tokyo") })
        assertEquals(listOf("a", "b"), repo.activeFeedList().map { it.id }) // settings untouched
    }

    @Test fun oneOffFailureFallsBackToTavily() = runBlocking {
        val jp = listOf(NewsFeed("jp1", "JP", "https://jp1.example/rss", NewsRegion.JAPAN, setOf(NewsTopic.TOP), true))
        val repo = NewsRepository(NewsFixtures.MemoryStore(), { listOf(feedA, feedB) }, { f -> if (f.id.startsWith("jp")) throw IOException("x") else NewsFixtures.rss(T0, Triple("Other story", "d", 5), tag = f.id) }, { T0 }, scope)
        val statuses = mutableListOf<NewsStatus>(); val queries = mutableListOf<String>()
        val turn = NewsTurn(repo, { queries += it; listOf(WebSource("Web result", "https://w.example/1", "Web excerpt", "2026-11-27"), WebSource("Web two", "https://w.example/2", "Excerpt two")) },
            { T0 }, ZoneId.of("UTC"), "NO NEWS") { region, topic -> oneOffFeeds(region, topic, jp) }
        turn.run("japan economy", 2_000, { _, st -> statuses += st }, { _, _ -> }, { })
        assertEquals(NewsStatus.WebFallback, statuses.single()); assertEquals(1, queries.size)
    }

    // ---- regional (pinned) turns ----
    private fun nf(id: String, region: NewsRegion?, vararg topics: NewsTopic) = NewsFeed(id, "Pub $id", "https://$id.example/rss", region, topics.toSet())
    private fun item(feed: String, title: String, ageMin: Int = 10, desc: String = "") =
        NewsItem(feed, "Pub $feed", title, "https://n.example/$feed/${title.hashCode()}", desc, T0 - ageMin * 60_000L, T0)

    private inner class Regional(items: List<NewsItem>, var active: List<NewsFeed>, ageMs: Long = 0) {
        val store = NewsFixtures.MemoryStore(NewsArchive(items, T0 - ageMs, null))
        val fetches = mutableListOf<String>(); val queries = mutableListOf<String>(); val oneOffs = mutableListOf<NewsRegion>()
        val repo = NewsRepository(store, { active }, { f -> fetches += f.id; "<rss><channel></channel></rss>" }, { T0 }, scope)
        val shown = mutableListOf<List<WebSource>>(); val inputs = mutableListOf<String>(); val empties = mutableListOf<String>(); val statuses = mutableListOf<NewsStatus>()
        suspend fun ask(q: String, region: NewsRegion?) = NewsTurn(repo, { queries += it; listOf(WebSource("Web", "https://w.example/1", "x", "2026-11-27"), WebSource("Web2", "https://w.example/2", "y")) },
            { T0 }, ZoneId.of("UTC"), "NO NEWS", oneOff = { r, _ -> oneOffs += r; emptyList() })
            .run(q, 2_000, { s, st -> shown += s; statuses += st }, { _, i -> inputs += i }, { empties += it }, region)
        suspend fun cardsOnly(q: String, region: NewsRegion) = NewsTurn(repo, { queries += it; emptyList() },
            { T0 }, ZoneId.of("UTC"), "NO NEWS", oneOff = { r, _ -> oneOffs += r; emptyList() })
            .runRegionalCardsOnly(q, region, 2_000, { s, st -> shown += s; statuses += st }, { empties += it })
        val titles get() = shown.flatten().map { it.title }
    }
    private val usaTop = nf("usa-top", NewsRegion.USA, NewsTopic.TOP); private val usaTech = nf("usa-tech", NewsRegion.USA, NewsTopic.TECH)
    private val euTop = nf("eu-top", NewsRegion.EU, NewsTopic.TOP); private val wTop = nf("w-top", NewsRegion.WORLD, NewsTopic.TOP)
    private val wTech = nf("w-tech", NewsRegion.WORLD, NewsTopic.TECH); private val indiaTop = nf("india-top", NewsRegion.INDIA, NewsTopic.TOP); private val custom = nf("custom", null)
    private val allActive = listOf(usaTop, usaTech, euTop, wTop, wTech, custom)
    private fun archive() = listOf(item("usa-top", "US budget vote"), item("usa-tech", "US chip rules", 20), item("eu-top", "EU summit opens"),
        item("w-top", "World leaders meet"), item("w-tech", "Global AI pact", 30), item("india-top", "India budget approved"), item("custom", "Custom blog post"), item("off-usa", "Disabled USA feed story", 5), item("oneoff-in", "Old one-off India story", 5))

    @Test fun regionalCardsOnlyShowsEachRegionsCardsAndStatusWithoutInferenceOrFallback() = runBlocking {
        val expected = mapOf(
            NewsRegion.WORLD to "World leaders meet", NewsRegion.USA to "US budget vote",
            NewsRegion.EU to "EU summit opens", NewsRegion.INDIA to "India budget approved",
        )
        for ((region, title) in expected) {
            val r = Regional(archive(), allActive + indiaTop)
            assertTrue("$region", r.cardsOnly("Latest news today", region))
            assertTrue(r.titles.contains(title))
            assertEquals(NewsStatus.Fresh(T0), r.statuses.single())
            assertTrue(r.inputs.isEmpty())
            assertTrue(r.queries.isEmpty() && r.oneOffs.isEmpty())
        }
    }

    @Test fun regionalCardsOnlyKeepsExtraTextAsTheScopedNewsQuery() = runBlocking {
        val cases = listOf(
            NewsRegion.WORLD to (wTech to "Global AI pact"),
            NewsRegion.USA to (usaTech to "US chip rules"),
            NewsRegion.EU to (nf("eu-tech", NewsRegion.EU, NewsTopic.TECH) to "EU AI policy"),
            NewsRegion.INDIA to (nf("india-tech", NewsRegion.INDIA, NewsTopic.TECH) to "India tech bill"),
        )
        for ((region, fixture) in cases) {
            val (feed, title) = fixture
            val r = Regional(listOf(item(feed.id, title)), listOf(feed))
            assertTrue("$region", r.cardsOnly("tech", region))
            assertEquals(listOf(title), r.titles)
            assertTrue(r.inputs.isEmpty() && r.queries.isEmpty())
        }
    }

    @Test fun regionalCardsOnlyEmptyResultIsTerminalWithoutTavilyOrInference() = runBlocking {
        val r = Regional(archive(), listOf(usaTop, euTop, custom))
        assertFalse(r.cardsOnly("Latest news today", NewsRegion.INDIA))
        assertEquals(listOf("NO NEWS"), r.empties)
        assertTrue(r.shown.isEmpty() && r.statuses.isEmpty() && r.inputs.isEmpty())
        assertTrue(r.queries.isEmpty() && r.oneOffs.isEmpty())
    }

    @Test fun regionalHeadlinesUseOnlyEnabledFeedsWithTheExactRegionTag() = runBlocking {
        val r = Regional(archive(), allActive)
        assertTrue(r.ask("Latest news today", NewsRegion.USA))
        assertEquals(setOf("US budget vote", "US chip rules"), r.titles.toSet())
        assertTrue(r.shown.single().all { it.provider == ChatSource.NEWS })
        assertTrue(r.queries.isEmpty() && r.oneOffs.isEmpty() && r.fetches.isEmpty()); assertEquals(NewsStatus.Fresh(T0), r.statuses.single())
    }

    @Test fun worldRegionMeansWorldTaggedFeedsAcrossTopicsNotTheWorldTopic() = runBlocking {
        val r = Regional(archive(), allActive)
        assertTrue(r.ask("Latest news today", NewsRegion.WORLD))
        assertEquals(setOf("World leaders meet", "Global AI pact"), r.titles.toSet()) // TOP and TECH feeds, no forced WORLD topic
    }

    @Test fun pinnedRegionBeatsRegionNamedInTheQuestionAndNeverLoosensEligibility() = runBlocking {
        val r = Regional(archive(), allActive)
        assertTrue(r.ask("what about EU and Europe?", NewsRegion.USA))
        assertTrue(r.titles.all { it.startsWith("US") }); assertTrue(r.queries.isEmpty())
    }

    @Test fun topicSuffixStaysInsideTheRegion() = runBlocking {
        val r = Regional(archive(), allActive)
        assertTrue(r.ask("tech", NewsRegion.USA))
        assertEquals(listOf("US chip rules"), r.titles) // single genuine match is kept, no padding with other USA/other regions
    }

    @Test fun noRegionalMatchGivesFixedMessageWithoutInferenceOneOffOrTavily() = runBlocking {
        val r = Regional(archive(), listOf(usaTop, euTop, custom))
        assertFalse(r.ask("Latest news today", NewsRegion.INDIA))
        assertEquals(listOf("NO NEWS"), r.empties); assertTrue(r.inputs.isEmpty() && r.shown.isEmpty())
        assertTrue(r.queries.isEmpty()); assertTrue(r.oneOffs.isEmpty())
    }

    @Test fun keywordMissInsideRegionDoesNotFallBackToOtherRegionsOrTavily() = runBlocking {
        val r = Regional(archive(), allActive)
        assertFalse(r.ask("quantum", NewsRegion.EU)); assertEquals(listOf("NO NEWS"), r.empties)
        assertTrue(r.queries.isEmpty() && r.inputs.isEmpty())
    }

    @Test fun regionalTopicPlusKeywordKeepsTopicFilterWithOneOrZeroInTopicHits() = runBlocking {
        val off = item("usa-top", "Apple Apple stock falls on budget", 1)
        val one = Regional(listOf(item("usa-tech", "Apple unveils chip", 20), off), allActive)
        assertTrue(one.ask("tech Apple", NewsRegion.USA))
        assertEquals(listOf("Apple unveils chip"), one.titles) // single in-topic hit as-is; no out-of-topic padding
        val zero = Regional(listOf(item("usa-tech", "US chip rules", 20), off), allActive)
        assertFalse(zero.ask("tech Apple", NewsRegion.USA)); assertEquals(listOf("NO NEWS"), zero.empties)
        assertTrue(zero.inputs.isEmpty() && zero.queries.isEmpty())
    }

    @Test fun disablingTheRegionsFeedsAffectsTheNextTurnImmediately() = runBlocking {
        val r = Regional(archive(), allActive)
        assertTrue(r.ask("Latest news today", NewsRegion.USA))
        r.active = listOf(euTop, wTop)
        assertFalse(r.ask("Latest news today", NewsRegion.USA)); assertEquals(listOf("NO NEWS"), r.empties)
    }

    @Test fun plainNewsStillFallsBackAndUsesOneOffsForUnselectedRegion() = runBlocking {
        val r = Regional(archive(), allActive)
        assertTrue(r.ask("latest on Brexit negotiations", null)); assertEquals(1, r.queries.size)
        assertTrue(r.ask("india news", null)); assertEquals(listOf(NewsRegion.INDIA), r.oneOffs)
    }
}
