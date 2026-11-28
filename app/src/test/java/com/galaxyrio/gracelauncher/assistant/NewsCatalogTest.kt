package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class NewsCatalogTest {
    private val all = NewsFeeds.ALL
    @Test fun idsAreUniqueAndUrlsAreHttps() {
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertEquals(all.size, all.map { it.url }.toSet().size)
        assertTrue(all.all { it.url.startsWith("https://") && NewsFeedUrl.validate(it.url) is NewsFeedUrl.Result.Valid })
        assertTrue(all.all { it.region != null && it.topics.isNotEmpty() })
        assertEquals(92, all.size)
    }
    @Test fun everyRegionHasATopFeed() {
        for (r in NewsRegion.entries) assertTrue(r.name, all.any { it.region == r && NewsTopic.TOP in it.topics })
    }
    @Test fun defaultSelectionActivatesExactly29Feeds() {
        val active = NewsSelection.DEFAULT.activeFeeds()
        assertEquals(29, active.size); assertTrue(active.size <= MAX_ACTIVE_FEEDS)
        assertEquals(setOf("bbc-world", "aljazeera", "dw-en", "bbc-business", "verge", "ars", "bbc-top", "guardian-uk", "guardian-business", "bbc-tech", "bbc-sport",
            "euronews", "dw-eu", "dw-germany", "local-de", "dw-business", "euronews-next", "npr-top", "nyt-home", "cnbc-us", "marketwatch", "nyt-tech", "espn",
            "hindu-national", "indian-express", "et-markets", "mint-markets", "hindu-tech", "hindu-sport"), active.map { it.id }.toSet())
    }
    @Test fun selectingEveryRegionAndTopicNeverTrapsUsersAtDefault() {
        // each non-default region yields a sensible default set on its own
        for (r in listOf(NewsRegion.AUSTRALIA, NewsRegion.JAPAN, NewsRegion.CHINA))
            assertTrue(r.name, NewsSelection.DEFAULT.copy(regions = setOf(r)).activeFeeds().isNotEmpty())
    }
}
