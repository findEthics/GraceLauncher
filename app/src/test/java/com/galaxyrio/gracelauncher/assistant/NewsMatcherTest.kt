package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class NewsMatcherTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L
    private var n = 0
    private fun item(title: String, feed: String = "f1", ageMin: Long = 10, desc: String = "") =
        NewsItem(feed, "P $feed", title, "https://a.com/${n++}", desc, now - ageMin * min, now)
    private val none = NewsQuery(null, null, emptyList())

    @Test fun headlineIsNewestFirstMax8AndMax2PerFeed() {
        val items = (0 until 30).map { item("Story $it", feed = "f${it % 3}", ageMin = it.toLong()) }
        val s = NewsMatcher.select(items, none, now)
        assertFalse(s.topic); assertFalse(s.needsFallback)
        assertEquals(6, s.items.size) // 3 feeds × 2
        assertTrue(s.items.groupBy { it.feedId }.values.all { it.size <= 2 })
        assertEquals(s.items.sortedByDescending { it.publishedAtMs }, s.items)
        val many = (0 until 40).map { item("S$it", feed = "g${it % 10}", ageMin = it.toLong()) }
        assertEquals(8, NewsMatcher.select(many, none, now).items.size)
    }
    private fun f(id: String, region: NewsRegion?, vararg topics: NewsTopic) = id to NewsFeed(id, "P $id", "https://$id.example/rss", region, topics.toSet())
    private val feeds = mapOf(f("tech", NewsRegion.USA, NewsTopic.TECH), f("sports", NewsRegion.UK, NewsTopic.SPORTS), f("gen", NewsRegion.USA, NewsTopic.TOP),
        f("in-biz", NewsRegion.INDIA, NewsTopic.BUSINESS), f("in-top", NewsRegion.INDIA, NewsTopic.TOP))
    @Test fun headlineTopicFilterAndDedupeByTitle() {
        val items = listOf(item("A", feed = "tech"), item("B", feed = "sports"), item("a ", feed = "gen", ageMin = 20), item("C", feed = "gen"))
        val s = NewsMatcher.select(items, NewsQuery(null, NewsTopic.TECH, emptyList()), now, feeds)
        assertEquals(listOf("A"), s.items.map { it.title })
    }
    @Test fun headlineRegionPrefersRegionFeedsAndCustomFeedsAreOnlyInGeneralPool() {
        val items = listOf(item("US one", feed = "gen"), item("India one", feed = "in-top"), item("Custom one", feed = "custom-1"))
        assertEquals(listOf("India one"), NewsMatcher.select(items, NewsQuery(NewsRegion.INDIA, null, emptyList()), now, feeds).items.map { it.title })
        assertEquals(3, NewsMatcher.select(items, none, now, feeds).items.size) // plain headlines: all active feeds, custom included
    }
    @Test fun regionAndTopicPreferIndiaBusinessThenFallBackToWholePool() {
        val items = listOf(item("Sensex jumps on rally", feed = "in-biz"), item("Sensex hits record", feed = "in-biz", ageMin = 20),
            item("Sensex rally in US stocks", feed = "gen"), item("Sensex weekly wrap", feed = "tech"))
        val q = NewsQuery(NewsRegion.INDIA, NewsTopic.BUSINESS, listOf("sensex"))
        assertEquals(setOf("Sensex jumps on rally", "Sensex hits record"), NewsMatcher.select(items, q, now, feeds).items.map { it.title }.toSet())
        val thin = listOf(item("Sensex jumps on rally", feed = "in-biz"), item("Sensex rally in US", feed = "gen"), item("Sensex weekly wrap", feed = "custom-1"))
        assertEquals(3, NewsMatcher.select(thin, q, now, feeds).items.size) // subset has 1 hit (< 2): whole pool incl. custom
    }
    @Test fun emptyHeadlineSetNeedsFallback() = assertTrue(NewsMatcher.select(emptyList(), none, now).needsFallback)

    @Test fun topicScoresTitleOverDescriptionAndPrefixMatches() {
        val items = listOf(
            item("Quiet day", desc = "Ukraine mentioned in passing", ageMin = 800),
            item("Ukrainian forces advance", feed = "f2", ageMin = 600),
            item("Ukraine talks resume", feed = "f3", ageMin = 600),
            item("Weather in Paris", feed = "f4"),
        )
        val s = NewsMatcher.select(items, NewsQuery(null, null, listOf("ukraine")), now)
        assertTrue(s.topic); assertFalse(s.needsFallback)
        assertEquals(setOf("Ukrainian forces advance", "Ukraine talks resume"), s.items.map { it.title }.toSet())
        assertTrue("desc-only hit (1) below threshold", s.items.none { it.title == "Quiet day" })
    }
    @Test fun recencyBoostLetsDescriptionHitPassAndRanksFirst() {
        val items = listOf(item("Markets update", desc = "Ukraine grain deal", ageMin = 30), item("Ukraine ceasefire", feed = "f2", ageMin = 700))
        val s = NewsMatcher.select(items, NewsQuery(null, null, listOf("ukraine")), now)
        assertEquals(2, s.items.size)
        assertEquals("Ukraine ceasefire", s.items[0].title) // title hit outranks the newer description hit
    }
    @Test fun fewerThanTwoTopicHitsFlagFallback() {
        val s = NewsMatcher.select(listOf(item("Ukraine talks"), item("Other")), NewsQuery(null, null, listOf("ukraine")), now)
        assertEquals(1, s.items.size); assertTrue(s.needsFallback)
        assertTrue(NewsMatcher.select(listOf(item("Other")), NewsQuery(null, null, listOf("ukraine")), now).needsFallback)
    }
    @Test fun topicMax6AndMax2PerFeedAndTopicScoped() {
        val items = (0 until 20).map { item("Climate story $it", feed = if (it % 2 == 0) "tech" else "gen", ageMin = it.toLong()) }
        val s = NewsMatcher.select(items, NewsQuery(null, null, listOf("climate")), now, feeds)
        assertEquals(4, s.items.size); assertTrue(s.items.groupBy { it.feedId }.values.all { it.size <= 2 })
        val tech = NewsMatcher.select(items, NewsQuery(null, NewsTopic.TECH, listOf("climate")), now, feeds)
        assertTrue(tech.items.all { it.feedId == "tech" })
    }
    @Test fun shortKeywordsNeedExactMatch() {
        val items = listOf(item("Warsaw summit"), item("War ends", feed = "f2"), item("War again", feed = "f3"))
        val s = NewsMatcher.select(items, NewsQuery(null, null, listOf("war")), now)
        assertEquals(setOf("War ends", "War again"), s.items.map { it.title }.toSet())
    }
}
