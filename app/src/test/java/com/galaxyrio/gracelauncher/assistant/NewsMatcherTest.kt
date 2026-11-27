package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class NewsMatcherTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L
    private var n = 0
    private fun item(title: String, feed: String = "f1", cat: String = "general", ageMin: Long = 10, desc: String = "") =
        NewsItem(feed, cat, "P $feed", title, "https://a.com/${n++}", desc, now - ageMin * min, now)
    private val none = NewsQuery(emptySet(), emptyList())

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
    @Test fun headlineCategoryFilterAndDedupeByTitle() {
        val items = listOf(item("A", cat = "tech"), item("B", cat = "sports"), item("a ", feed = "f2", cat = "tech", ageMin = 20), item("C", cat = "general"))
        val s = NewsMatcher.select(items, NewsQuery(setOf("tech"), emptyList()), now)
        assertEquals(listOf("A"), s.items.map { it.title })
    }
    @Test fun emptyHeadlineSetNeedsFallback() = assertTrue(NewsMatcher.select(emptyList(), none, now).needsFallback)

    @Test fun topicScoresTitleOverDescriptionAndPrefixMatches() {
        val items = listOf(
            item("Quiet day", desc = "Ukraine mentioned in passing", ageMin = 800),
            item("Ukrainian forces advance", feed = "f2", ageMin = 600),
            item("Ukraine talks resume", feed = "f3", ageMin = 600),
            item("Weather in Paris", feed = "f4"),
        )
        val s = NewsMatcher.select(items, NewsQuery(emptySet(), listOf("ukraine")), now)
        assertTrue(s.topic); assertFalse(s.needsFallback)
        assertEquals(setOf("Ukrainian forces advance", "Ukraine talks resume"), s.items.map { it.title }.toSet())
        assertTrue("desc-only hit (1) below threshold", s.items.none { it.title == "Quiet day" })
    }
    @Test fun recencyBoostLetsDescriptionHitPassAndRanksFirst() {
        val items = listOf(item("Markets update", desc = "Ukraine grain deal", ageMin = 30), item("Ukraine ceasefire", feed = "f2", ageMin = 700))
        val s = NewsMatcher.select(items, NewsQuery(emptySet(), listOf("ukraine")), now)
        assertEquals(2, s.items.size)
        assertEquals("Ukraine ceasefire", s.items[0].title) // title hit outranks the newer description hit
    }
    @Test fun fewerThanTwoTopicHitsFlagFallback() {
        val s = NewsMatcher.select(listOf(item("Ukraine talks"), item("Other")), NewsQuery(emptySet(), listOf("ukraine")), now)
        assertEquals(1, s.items.size); assertTrue(s.needsFallback)
        assertTrue(NewsMatcher.select(listOf(item("Other")), NewsQuery(emptySet(), listOf("ukraine")), now).needsFallback)
    }
    @Test fun topicMax6AndMax2PerFeedAndCategoryScoped() {
        val items = (0 until 20).map { item("Climate story $it", feed = "f${it % 4}", cat = if (it % 2 == 0) "tech" else "general", ageMin = it.toLong()) }
        val s = NewsMatcher.select(items, NewsQuery(emptySet(), listOf("climate")), now)
        assertEquals(6, s.items.size); assertTrue(s.items.groupBy { it.feedId }.values.all { it.size <= 2 })
        val tech = NewsMatcher.select(items, NewsQuery(setOf("tech"), listOf("climate")), now)
        assertTrue(tech.items.all { it.category == "tech" })
    }
    @Test fun shortKeywordsNeedExactMatch() {
        val items = listOf(item("Warsaw summit"), item("War ends", feed = "f2"), item("War again", feed = "f3"))
        val s = NewsMatcher.select(items, NewsQuery(emptySet(), listOf("war")), now)
        assertEquals(setOf("War ends", "War again"), s.items.map { it.title }.toSet())
    }
}
