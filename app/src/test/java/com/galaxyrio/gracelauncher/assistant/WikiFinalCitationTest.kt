package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.assertTrue
import org.junit.Test

class WikiFinalCitationTest {
    @Test
    fun finalWikiSuffixAsksForNumberedCitations() {
        assertTrue(NO_SEARCH_WIKI.contains("[1]"))
        assertTrue(NO_SEARCH_WIKI.contains("source number"))
    }

    @Test
    fun finalWikiSuffixKeepsNoOfflineKnowledgeRule() {
        assertTrue(NO_SEARCH_WIKI.contains("Never use offline knowledge."))
    }
}
