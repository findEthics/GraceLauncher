package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class NewsQueryTest {
    @Test fun topHeadlinesIsHeadlineNoCategory() {
        val q = NewsQuery.parse("What are the top news headlines today?")
        assertTrue(q.keywords.isEmpty()); assertTrue(q.categories.isEmpty()); assertFalse(q.hasKeywords)
    }
    @Test fun techNews() {
        val q = NewsQuery.parse("What's the latest tech news?")
        assertEquals(setOf("tech"), q.categories); assertFalse(q.hasKeywords)
    }
    @Test fun germanyNews() {
        val q = NewsQuery.parse("Any news from Germany today?")
        assertEquals(setOf("germany"), q.categories); assertFalse(q.hasKeywords)
    }
    @Test fun sportsNews() {
        val q = NewsQuery.parse("sports news")
        assertEquals(setOf("sports"), q.categories); assertFalse(q.hasKeywords)
    }
    @Test fun latestOnTopicHasKeyword() {
        val q = NewsQuery.parse("latest on Ukraine")
        assertEquals(listOf("ukraine"), q.keywords); assertTrue(q.categories.isEmpty())
        assertEquals(listOf("ukraine"), NewsQuery.parse("What's the latest news about Ukraine?").keywords)
    }
    @Test fun brandWordsSelectCategoryAndStayKeywords() {
        val q = NewsQuery.parse("latest Apple news")
        assertEquals(setOf("tech"), q.categories); assertEquals(listOf("apple"), q.keywords)
        assertEquals(setOf("sports"), NewsQuery.parse("nba results").categories)
        assertEquals(listOf("nba", "results"), NewsQuery.parse("nba results").keywords)
    }
    @Test fun germanNewsWordsStillHeadlineMode() {
        val q = NewsQuery.parse("Nachrichten heute")
        assertFalse(q.hasKeywords); assertTrue(q.categories.isEmpty())
        assertFalse(NewsQuery.parse("Was sind die neuesten Nachrichten?").hasKeywords)
    }
    @Test fun punctuationAndCaseAreIgnored() = assertEquals(listOf("climate", "summit"), NewsQuery.parse("Climate-summit!!").keywords)
}
