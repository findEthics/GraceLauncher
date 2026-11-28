package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class NewsQueryTest {
    @Test fun topHeadlinesIsHeadlineNoCategory() {
        val q = NewsQuery.parse("What are the top news headlines today?")
        assertTrue(q.keywords.isEmpty()); assertNull(q.region); assertNull(q.topic); assertFalse(q.hasKeywords)
    }
    @Test fun techNews() {
        val q = NewsQuery.parse("What's the latest tech news?")
        assertEquals(NewsTopic.TECH, q.topic); assertFalse(q.hasKeywords)
    }
    @Test fun germanyNews() {
        val q = NewsQuery.parse("Any news from Germany today?")
        assertEquals(NewsRegion.EU, q.region); assertEquals(listOf("germany"), q.keywords) // kept as keyword
    }
    @Test fun sportsNews() {
        val q = NewsQuery.parse("sports news")
        assertEquals(NewsTopic.SPORTS, q.topic); assertFalse(q.hasKeywords)
    }
    @Test fun latestOnTopicHasKeyword() {
        val q = NewsQuery.parse("latest on Ukraine")
        assertEquals(listOf("ukraine"), q.keywords); assertNull(q.region); assertNull(q.topic)
        assertEquals(listOf("ukraine"), NewsQuery.parse("What's the latest news about Ukraine?").keywords)
    }
    @Test fun brandWordsSelectCategoryAndStayKeywords() {
        val q = NewsQuery.parse("latest Apple news")
        assertEquals(NewsTopic.TECH, q.topic); assertEquals(listOf("apple"), q.keywords)
        assertEquals(NewsTopic.SPORTS, NewsQuery.parse("nba results").topic)
        assertEquals(listOf("nba", "results"), NewsQuery.parse("nba results").keywords)
    }
    @Test fun germanNewsWordsStillHeadlineMode() {
        val q = NewsQuery.parse("Nachrichten heute")
        assertFalse(q.hasKeywords); assertNull(q.region); assertNull(q.topic)
        assertFalse(NewsQuery.parse("Was sind die neuesten Nachrichten?").hasKeywords)
    }
    @Test fun punctuationAndCaseAreIgnored() = assertEquals(listOf("climate", "summit"), NewsQuery.parse("Climate-summit!!").keywords)

    @Test fun regionAndTopicTogether() {
        val q = NewsQuery.parse("/news india markets".removePrefix("/news "))
        assertEquals(NewsRegion.INDIA, q.region); assertEquals(NewsTopic.BUSINESS, q.topic); assertFalse(q.hasKeywords)
    }
    @Test fun usUppercaseNamesRegionButLowercaseUsDoesNot() {
        assertEquals(NewsRegion.USA, NewsQuery.parse("US politics").region); assertEquals(NewsTopic.POLITICS, NewsQuery.parse("US politics").topic)
        assertNull(NewsQuery.parse("tell us the news").region)
        assertNull(NewsQuery.parse("tell us the news").topic); assertFalse(NewsQuery.parse("tell us the news").hasKeywords)
        assertEquals(NewsRegion.USA, NewsQuery.parse("news from the U.S.").region)
        assertNull(NewsQuery.parse("what about usual suspects").region)
    }
    @Test fun worldIsRegionAndTopic() {
        val q = NewsQuery.parse("world news"); assertEquals(NewsRegion.WORLD, q.region); assertEquals(NewsTopic.WORLD, q.topic); assertFalse(q.hasKeywords)
    }
    @Test fun germanWordsAndGermanyStaysKeyword() {
        val q = NewsQuery.parse("Wirtschaft Indien"); assertEquals(NewsRegion.INDIA, q.region); assertEquals(NewsTopic.BUSINESS, q.topic); assertFalse(q.hasKeywords)
        assertEquals(NewsTopic.SPORTS, NewsQuery.parse("Sport Nachrichten").topic)
        val g = NewsQuery.parse("Germany election"); assertEquals(NewsRegion.EU, g.region); assertEquals(NewsTopic.POLITICS, g.topic)
        assertEquals(listOf("germany", "election"), g.keywords)
    }
    @Test fun otherRegionsAndTopics() {
        assertEquals(NewsRegion.JAPAN, NewsQuery.parse("japan news").region)
        assertEquals(NewsRegion.UK, NewsQuery.parse("Britain health").region); assertEquals(NewsTopic.HEALTH, NewsQuery.parse("Britain health").topic)
        assertEquals(NewsTopic.ENTERTAINMENT, NewsQuery.parse("movies").topic); assertEquals(NewsTopic.SCIENCE, NewsQuery.parse("science news").topic)
    }
}
