package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class NewsArchiveTest {
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L
    private fun item(link: String, title: String = "T", ageH: Long = 1, desc: String = "d", feed: String = "f") =
        NewsItem(feed, "general", "P", title, link, desc, now - ageH * hour, now)

    @Test fun normalizeLinkStripsNoiseAndCase() {
        val a = NewsArchive.normalizeLink("HTTPS://WWW.Example.com/a/b/?utm_source=x&id=7&utm_medium=y#frag")
        assertEquals("https://www.example.com/a/b?id=7", a)
        assertEquals(NewsArchive.normalizeLink("https://www.bbc.co.uk/news/articles/c1?at_medium=RSS&at_campaign=rss"),
            NewsArchive.normalizeLink("https://www.bbc.co.uk/news/articles/c1"))
        assertEquals("https://a.com/", NewsArchive.normalizeLink("https://a.com"))
    }

    @Test fun mergeDedupesByNormalizedLinkAndNewerWins() {
        val old = NewsArchive.EMPTY.merge(listOf(item("https://a.com/x/", "Old", desc = "old")), now)
        val merged = old.merge(listOf(item("https://A.com/x?utm_source=z", "New", desc = "new")), now + 1)
        assertEquals(1, merged.items.size)
        assertEquals("New", merged.items.single().title); assertEquals("new", merged.items.single().description)
        assertEquals(now + 1, merged.lastRefreshMs)
    }

    @Test fun prunesOlderThan72h() {
        val a = NewsArchive.EMPTY.merge(listOf(item("https://a.com/new", ageH = 71), item("https://a.com/old", ageH = 73)), now)
        assertEquals(listOf("https://a.com/new"), a.items.map { it.link })
        val later = a.merge(emptyList(), now + 2 * hour) // 73 h now
        assertTrue(later.items.isEmpty())
    }

    @Test fun capsAt3000KeepingNewest() {
        val many = (0 until 3100).map { item("https://a.com/$it", ageH = 0).copy(publishedAtMs = now - it * 1000L) }
        val a = NewsArchive.EMPTY.merge(many, now)
        assertEquals(3000, a.items.size)
        assertEquals("https://a.com/0", a.items.first().link)
        assertTrue(a.items.none { it.link == "https://a.com/3099" })
    }

    @Test fun jsonRoundTrip() {
        val a = NewsArchive.EMPTY.merge(listOf(item("https://a.com/1", "Ünïcode \"q\" é", desc = "line\nbreak")), now)
        assertEquals(a, NewsArchive.fromJson(a.toJson()))
    }

    @Test fun corruptJsonIsEmpty() {
        for (s in listOf("", "{", "[]", "null", "{\"items\":5}", "garbage")) assertEquals(s, NewsArchive.EMPTY, NewsArchive.fromJson(s))
    }
}
