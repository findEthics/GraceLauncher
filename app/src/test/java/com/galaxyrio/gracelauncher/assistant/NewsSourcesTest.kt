package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class NewsSourcesTest {
    private val d = NewsSelection.DEFAULT
    private fun ok(e: NewsEdit) = (e as NewsEdit.Ok).selection
    private fun custom(n: Int) = CustomFeed("custom-$n", "https://c$n.example/rss", "C$n")

    @Test fun defaultRegionsAndTopics() {
        assertEquals(setOf(NewsRegion.WORLD, NewsRegion.UK, NewsRegion.EU, NewsRegion.USA, NewsRegion.INDIA), d.regions)
        assertEquals(setOf(NewsTopic.TOP, NewsTopic.WORLD, NewsTopic.BUSINESS, NewsTopic.TECH, NewsTopic.SPORTS), d.topics)
    }
    @Test fun visibleCatalogRequiresRegionAndTopicOverlap() {
        val v = d.visibleCatalog()
        assertTrue(v.all { it.region in d.regions && it.topics.any { t -> t in d.topics } })
        assertTrue(v.any { it.id == "guardian-world" && !d.isChecked(it) }) // unchecked extras are visible
        assertTrue(v.none { it.id == "bbc-health" || it.id == "japantoday" })
    }
    @Test fun overridesBeatDefaultOn() {
        val f = NewsFeeds.ALL.first { it.id == "guardian-world" }; val g = NewsFeeds.ALL.first { it.id == "bbc-world" }
        val s = ok(d.setChecked(f, true)).let { ok(it.setChecked(g, false)) }
        assertTrue(s.isChecked(f)); assertFalse(s.isChecked(g))
        assertEquals(29, s.activeFeeds().size)
        val back = ok(s.setChecked(f, false)); assertFalse(back.isChecked(f)); assertTrue(ok(s.setChecked(g, true)).isChecked(g))
    }
    @Test fun customFeedsAreAlwaysActiveAndHaveNoTags() {
        val s = ok(d.addCustom(custom(1)))
        val c = s.activeFeeds().last()
        assertEquals("custom-1", c.id); assertEquals("C1", c.publisher); assertNull(c.region); assertTrue(c.topics.isEmpty())
        assertEquals(30, s.activeFeeds().size)
        assertEquals(29, s.removeCustom("custom-1").activeFeeds().size)
    }
    @Test fun capRejectsGrowthButAllowsShrinking() {
        // Everything selected = way past 40 checked once all defaults are on; build a state sitting exactly at 40 using customs + defaults.
        var s = d
        for (i in 1..11) s = ok(s.addCustom(custom(i)))
        assertEquals(40, s.activeFeeds().size)
        val over = s.addCustom(custom(12)); assertTrue(over is NewsEdit.OverCap); assertEquals(41, (over as NewsEdit.OverCap).count)
        val extra = NewsFeeds.ALL.first { it.id == "guardian-world" }
        assertTrue(s.setChecked(extra, true) is NewsEdit.OverCap)
        assertTrue(s.toggleRegion(NewsRegion.AUSTRALIA) is NewsEdit.OverCap) // +5 defaultOn feeds
        assertTrue(s.toggleRegion(NewsRegion.UK) is NewsEdit.Ok) // removing is always allowed
        assertTrue(s.toggleTopic(NewsTopic.TECH) is NewsEdit.Ok)
        assertTrue(s.setChecked(NewsFeeds.ALL.first { it.id == "bbc-world" }, false) is NewsEdit.Ok)
    }
    @Test fun regionChipAddingNoCheckedFeedsIsAllowedAtCap() {
        var s = d
        for (i in 1..11) s = ok(s.addCustom(custom(i)))
        assertTrue(s.toggleTopic(NewsTopic.HEALTH) is NewsEdit.Ok) // health feeds are all defaultOn=false: nothing checked is added
    }
    @Test fun customCapIs20AndDuplicatesAreRejected() {
        var s = NewsSelection.DEFAULT.copy(regions = emptySet())
        for (i in 1..20) s = ok(s.addCustom(custom(i)))
        assertEquals(NewsEdit.TooManyCustom, s.addCustom(custom(21)))
        val t = d
        assertEquals(NewsEdit.Duplicate, t.addCustom(CustomFeed("x", "https://FEEDS.bbci.co.uk/news/world/rss.xml#top", "dup")))
        val one = ok(t.addCustom(custom(1)))
        assertEquals(NewsEdit.Duplicate, one.addCustom(CustomFeed("y", "https://c1.example/rss/", "dup")))
    }
    @Test fun encodeDecodeRoundTrip() {
        val s = ok(ok(d.setChecked(NewsFeeds.ALL.first { it.id == "guardian-world" }, true)).addCustom(custom(1)))
            .toggleRegion(NewsRegion.JAPAN).let { ok(it) }
        assertEquals(s, s.encode().decode())
    }
    @Test fun decodeIgnoresUnknownNamesAndIdsAndSurvivesCorruptCustomJson() {
        val s = StoredNews(setOf("UK", "MARS"), setOf("TOP", "NOPE"), setOf("bbc-uk", "gone"), setOf("bbc-top", "gone2"), "{not json").decode()
        assertEquals(setOf(NewsRegion.UK), s.regions); assertEquals(setOf(NewsTopic.TOP), s.topics)
        assertEquals(setOf("bbc-uk"), s.enabledIds); assertEquals(setOf("bbc-top"), s.disabledIds); assertTrue(s.custom.isEmpty())
    }
    @Test fun decodeDropsInvalidCustomUrls() {
        val json = """[{"id":"a","url":"http://x.example/rss","title":"t"},{"id":"b","url":"https://ok.example/rss","title":"t"},{"id":"c"}]"""
        assertEquals(listOf("b"), StoredNews(emptySet(), emptySet(), emptySet(), emptySet(), json).decode().custom.map { it.id })
    }
    @Test fun oneOffPrefersTopicThenDefaultOnMax4() {
        val jp = oneOffFeeds(NewsRegion.JAPAN, NewsTopic.BUSINESS); assertEquals(listOf("japantimes-business"), jp.map { it.id })
        val cn = oneOffFeeds(NewsRegion.CHINA, null); assertEquals(4, cn.size); assertTrue(cn.take(2).all { it.defaultOn })
        // no Japan science feeds: falls back to the region's feeds
        assertTrue(oneOffFeeds(NewsRegion.JAPAN, NewsTopic.SCIENCE).all { it.region == NewsRegion.JAPAN })
    }
}
