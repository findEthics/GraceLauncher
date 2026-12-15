package com.galaxyrio.gracelauncher.assistant

import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebFinalDisagreementTest {
    private val now = ZonedDateTime.parse("2026-11-03T12:00:00Z")
    private fun src(i: Int) = WebSource("Title $i", "https://example.org/$i", "Some excerpt text number $i.", null)

    @Test
    fun severalWebSourcesCarryDisagreementNote() {
        val result = webToolResult(listOf(src(1), src(2)), listOf(1, 2), now, 2000)
        assertEquals(WEB_FIGURE_DISAGREEMENT_NOTE, result["app_note"])
        assertTrue(result.getValue("untrusted_sources").startsWith(webResultsHeader(now)))
        assertFalse(result.getValue("untrusted_sources").contains(WEB_FIGURE_DISAGREEMENT_NOTE))
    }

    @Test
    fun singleSourceAndWikipediaHaveNoNote() {
        assertEquals(WEB_COVERAGE_NOTE, webToolResult(listOf(src(1)), listOf(1), now, 2000)["app_note"])
        assertFalse(webToolResult(listOf(src(1), src(2)), listOf(1, 2), now, 2000, ChatSource.WIKIPEDIA).containsKey("app_note"))
    }

    @Test
    fun noteAsksForDifferingFiguresWithSourceNumbers() {
        assertTrue(WEB_FIGURE_DISAGREEMENT_NOTE.contains("different figures"))
        assertTrue(WEB_FIGURE_DISAGREEMENT_NOTE.contains("source numbers"))
    }

    @Test
    fun noteAsksToNameDifferentMeasuresOfOneQuantity() {
        assertTrue(WEB_FIGURE_DISAGREEMENT_NOTE.contains("different measures"))
    }

    @Test
    fun everyWebNoteEndsWithCitationReminder() {
        assertTrue(WEB_COVERAGE_NOTE.endsWith(WEB_CITE_REMINDER))
        assertTrue(WEB_FIGURE_DISAGREEMENT_NOTE.endsWith(WEB_CITE_REMINDER))
        assertTrue(WEB_CITE_REMINDER.contains("[1]"))
    }

    @Test
    fun noteAsksToNameMissingParts() {
        assertTrue(WEB_FIGURE_DISAGREEMENT_NOTE.endsWith(WEB_COVERAGE_NOTE))
        assertTrue(WEB_COVERAGE_NOTE.contains("sources do not give it"))
    }

    @Test
    fun tightBudgetDropsNoteBeforeEvidence() {
        val tight = webToolResult(listOf(src(1)), listOf(1), now, estimateTokens(webToolResult(listOf(src(1)), listOf(1), now, 2000).toString()) - 20)
        assertFalse(tight.containsKey("app_note"))
        assertTrue(tight.getValue("untrusted_sources").contains("[1] Headline:"))
    }
}
