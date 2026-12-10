package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.*
import org.junit.Test

class AssistantChatStateTest {
    @Test fun freshChatHasNoSource() {
        val chat = AssistantChatState()
        chat.open()
        assertEquals(ChatSource.NONE, chat.source)
        assertFalse(chat.webSearchEnabled)
        chat.begin("hello", false)
        assertEquals(ChatSource.NONE, chat.turns.single().source)
    }

    @Test fun clearResetsEverySelectedSourceToNone() {
        for (source in ChatSource.entries) {
            val chat = AssistantChatState().apply { this.source = source }
            chat.begin("old", false)
            chat.clear(); chat.open()
            assertEquals(source.name, ChatSource.NONE, chat.source)
            assertTrue(chat.turns.isEmpty())
        }
    }

    @Test fun freshSharedBlockAfterClearHasNoSource() {
        val chat = AssistantChatState().apply { source = ChatSource.WEB }
        chat.begin("old", false)
        chat.clear(); chat.open(); chat.show(SharedBlock("shared text", false))
        assertEquals(ChatSource.NONE, chat.source)
        assertEquals("shared text", chat.sharedBlock?.text)
        assertTrue(chat.turns.isEmpty())
    }

    @Test fun healthRemovalOnlyResetsTheSelectedHealthSourceToNone() {
        val chat = AssistantChatState().apply { source = ChatSource.HEALTH }
        chat.healthAvailability(true)
        assertEquals(ChatSource.HEALTH, chat.source)
        chat.healthAvailability(false)
        assertEquals(ChatSource.NONE, chat.source)
        for (source in ChatSource.entries.filter { it != ChatSource.HEALTH }) {
            chat.source = source
            chat.healthAvailability(false)
            assertEquals(source, chat.source)
        }
    }

    @Test fun searchSelectionIsSessionScopedAndBangIsOrdinaryChat() {
        val chat = AssistantChatState()
        assertFalse(chat.webSearchEnabled)
        chat.webSearchEnabled = true
        val first = chat.begin("news", false)
        chat.searchDetails(first, listOf(WebSource("Source", "https://example.org", "text")), "warning")
        chat.update(first, "answer", complete = true, inContext = true)
        chat.open(); chat.minimize(); chat.open()
        assertTrue(chat.webSearchEnabled)
        assertTrue(chat.turns.first().webSearch)
        chat.begin("!timer 10m", false)
        assertTrue(chat.turns.last().webSearch)
        assertTrue(chat.webSearchEnabled)
        chat.webSearchEnabled = false
        chat.begin("offline", false)
        assertFalse(chat.turns.last().webSearch)
        chat.minimize(); chat.open()
        assertFalse(chat.webSearchEnabled)
        chat.clear()
        chat.searchDetails(first, emptyList(), "late")
        assertFalse(chat.webSearchEnabled)
        assertTrue(chat.turns.isEmpty())
    }
    @Test fun sourceLinksAndQueriesAreValidatedAndUnicodeBoundsPreserveCharacters() {
        for (url in listOf("javascript:alert(1)", "file:///etc/passwd", "intent://example", "https://user:pass@example.org", "https:///broken"))
            assertFalse(WebSource.safeUrl(url))
        assertTrue(WebSource.safeUrl("https://example.org/page?q=test"))
        for (query in listOf("", "x".repeat(257), "news\nnow")) {
            try { TavilySearch.validateQuery(query); fail("Invalid query accepted") } catch (_: WebSearchFailure) { }
        }
        TavilySearch.validateQuery("current Android news")
        assertEquals("é😀", AssistantController.utf8Prefix("é😀x", 6))
        assertEquals("é", AssistantController.utf8Prefix("é😀x", 5))
        val excerpt = AssistantController.utf8Prefix("é😀".repeat(200), 320)
        assertEquals(320, excerpt.toByteArray(Charsets.UTF_8).size)
        assertEquals("é😀".repeat(53) + "é", excerpt)
    }
    @Test fun actionBodiesRemainSingleLineAndBounded() {
        for (text in listOf("", " ", "Turn on\nthe flashlight", "Call\rJohn Smith", "\tCall John Smith", "x".repeat(1001))) {
            try { AssistantChatState.validateActionRequest(text); fail("Invalid action accepted") }
            catch (_: IllegalArgumentException) { }
        }
        AssistantChatState.validateActionRequest("Turn on the flashlight")
        AssistantChatState.validateActionRequest("x".repeat(1000))
    }
    @Test fun openingChatPreservesDraftAndNeverSeedsAPrefix() {
        val chat = AssistantChatState()
        chat.open()
        assertEquals("", chat.draft)
        chat.draft = "!timer 10m"
        chat.open()
        assertEquals("!timer 10m", chat.draft)
        assertEquals(chat.draft.length, chat.input.selection.end)
    }
    @Test fun minimizeRetainsButCloseClearsAndLateResultsCannotEnterNextSession() {
        val chat = AssistantChatState()
        val old = chat.begin("Earlier question", false)
        chat.draft = "unsent draft"
        chat.open(); chat.minimize()
        assertFalse(chat.visible)
        assertEquals("unsent draft", chat.draft)
        assertEquals(1, chat.turns.size)
        chat.clear(); chat.open()
        val fresh = chat.begin("hello", false)
        chat.update(old, "old reply", complete = true, inContext = true)
        assertEquals(listOf(fresh), chat.turns.map { it.id })
        assertEquals("", chat.turns.single().response)
        assertEquals("", chat.draft)
    }
    @Test fun clearAndOpenLeavesFreshVisibleChatAndDropsLateReplyAndSourceResults() {
        val chat = AssistantChatState().apply {
            source = ChatSource.WEB
            memoryChip = com.galaxyrio.gracelauncher.assistant.memory.MemoryChip.SAVE
            sharedBlock = SharedBlock("shared", false)
            toolsMenuOpen = true
            open()
        }
        val earlier = chat.begin("Earlier question", false)
        chat.update(earlier, "Earlier reply", complete = true, inContext = true)
        chat.draft = "unsent draft"
        chat.context(0)
        assertTrue(chat.contextDropped)
        val old = chat.begin("In-flight question", false)
        chat.update(old, "partial reply", inContext = true)
        chat.clearAndOpen()
        assertTrue(chat.visible)
        assertEquals("", chat.draft)
        assertEquals(ChatSource.NONE, chat.source)
        assertNull(chat.memoryChip)
        assertNull(chat.sharedBlock)
        assertFalse(chat.toolsMenuOpen)
        assertTrue(chat.turns.isEmpty())
        assertTrue(chat.context(1000).isEmpty())
        assertFalse(chat.contextDropped)
        val fresh = chat.begin("new", false)
        chat.update(old, "late reply", complete = true, inContext = true)
        chat.searchDetails(old, listOf(WebSource("Late", "https://example.org", "late")), "late source")
        assertEquals(listOf(fresh), chat.turns.map { it.id })
        assertEquals("", chat.turns.single().response)
        assertTrue(chat.turns.single().sources.isEmpty())
    }
    @Test fun rollingDropsCompleteOldTurnsNotCurrentOrFailedTurns() {
        val chat = AssistantChatState()
        val first = chat.begin("old", false)
        chat.update(first, "reply", complete = true, inContext = true)
        val second = chat.begin("new", false)
        chat.update(second, "reply", complete = true, inContext = true)
        val failed = chat.begin("Failed question", false)
        chat.update(failed, "Nothing executed", complete = true)
        chat.begin("current", false)
        assertEquals(listOf(second), chat.context(72).map { it.id })
        assertTrue(chat.contextDropped)
        assertEquals(4, chat.turns.size) // Transcript remains visible, but is not saved.
        assertEquals(listOf(second), chat.context(1000).map { it.id }) // Dropped context never silently returns.
    }
    @Test fun webBudgetPreservesInputCapacityAndRollsCompleteHistory() {
        assertEquals(1272, AssistantController.CHAT_INPUT_TOKENS - AssistantController.WEB_CONTEXT_TOKENS)
        assertEquals(2860, AssistantController.webContextTokens(32))
        assertEquals(1800, AssistantController.webContextTokens(1272))
        val chat = AssistantChatState()
        val old = chat.begin("old", false)
        chat.update(old, "x".repeat(300), complete = true, inContext = true)
        chat.begin("x".repeat(1272), false)
        assertTrue(chat.context(AssistantController.CHAT_INPUT_TOKENS - 1272 - AssistantController.webContextTokens(1272)).isEmpty())
        assertTrue(chat.contextDropped)
        assertEquals(2, chat.turns.size)
        assertFalse(chat.turns.last().complete)
        try { AssistantController.webContextTokens(1273); fail("Oversize web input accepted") }
        catch (_: IllegalArgumentException) { }
    }
    @Test fun webRuntimeGuardKeepsStrictContextAndOutputAllowance() {
        AssistantController.requireWebContextFits(1000, 2519)
        for (bytes in listOf(2520, 2521)) {
            try { AssistantController.requireWebContextFits(1000, bytes); fail("Full context accepted") }
            catch (_: IllegalArgumentException) { }
        }
    }
    @Test fun completeDatedToolEvidenceFitsDynamicBudgetsWithoutCuttingUnicode() {
        val now = java.time.ZonedDateTime.parse("2026-11-03T12:00:00Z")
        val sources = List(3) { WebSource("t".repeat(60), "https://example.org/$it", "é😀".repeat(200), "d".repeat(40)) }
        for (inputBytes in listOf(32, 1272)) {
            val reserve = AssistantController.webContextTokens(inputBytes)
            val result = AssistantController.webToolResult(sources, listOf(4, 5, 6), now, reserve / 2)
            assertTrue(2 * estimateTokens(result.toString()) <= reserve)
            val lines = result.getValue("untrusted_sources").split("\n", limit = 2)
            val blocks = lines[1].split("\n\n")
            assertEquals(3, blocks.size)
            assertEquals(AssistantController.webResultsHeader(now), lines.first())
            for (index in 1..3) {
                assertTrue(blocks[index - 1].startsWith("[${index + 3}] Headline: ${sources[index - 1].title} (published: ${sources[index - 1].publishedDate})\nExcerpt: "))
                val excerpt = blocks[index - 1].substringAfter("\nExcerpt: ")
                assertTrue(excerpt.endsWith("…"))
                assertTrue(sources[index - 1].content.startsWith(excerpt.removeSuffix("…")))
                assertFalse(excerpt.contains('\uFFFD'))
                assertTrue(excerpt.toByteArray(Charsets.UTF_8).size >= 100)
                assertTrue(excerpt.toByteArray(Charsets.UTF_8).size <= 320)
            }
        }
        val typical = sources.map { it.copy(publishedDate = "2026-11-03") }
        val result = AssistantController.webToolResult(typical, listOf(1, 2, 3), now, 1430)
        assertTrue(result.getValue("untrusted_sources").lines().drop(1).all {
            if (it.startsWith("Excerpt: ")) it.removePrefix("Excerpt: ").toByteArray(Charsets.UTF_8).size in 315..320 else true
        })
    }
    @Test fun maximalHeadlinesAndDatesKeepAllThreeEvidenceBlocksAtFullInputCapacity() {
        val now = java.time.ZonedDateTime.parse("2026-11-03T12:00:00Z")
        val sources = List(3) { WebSource("H".repeat(96), "https://example.org/$it", "Known complete fact. ".repeat(30), "d".repeat(40)) }
        for (inputBytes in listOf(32, 1272)) {
            val budget = AssistantController.webContextTokens(inputBytes) / 2
            val result = AssistantController.webToolResult(sources, listOf(1, 2, 3), now, budget)
            val tokens = estimateTokens(result.toString())
            assertTrue(tokens <= budget)
            val blocks = result.getValue("untrusted_sources").substringAfter("\n").split("\n\n")
            assertEquals(3, blocks.size)
            for ((index, block) in blocks.withIndex()) {
                assertTrue(block.startsWith("[${index + 1}] Headline: ${sources[index].title}"))
                assertTrue(block.contains("(published: ${sources[index].publishedDate})\nExcerpt: "))
                val excerpt = block.substringAfter("\nExcerpt: ")
                assertTrue(excerpt.endsWith("…"))
                assertTrue(excerpt.length > 3)
                assertTrue(sources[index].content.startsWith(excerpt.removeSuffix("…")))
            }
            println("Evidence budget=$budget, complete map=$tokens est. tokens, excerpt=" + blocks.first().substringAfter("\nExcerpt: "))
        }
    }
    @Test fun boundedWebEvidenceUsesAtMostThreeSourcesAndTheirDisplayedNumbers() {
        val now = java.time.ZonedDateTime.parse("2026-11-03T12:00:00Z")
        val sources = List(5) { index -> WebSource("Story $index", "https://example$index.org/$index", "Complete fact $index.") }

        val selected = AssistantController.boundedWebToolResult(sources, listOf(1, 3, 4, 6, 9), now, 2860)

        assertEquals(sources.take(3), selected.sources)
        assertEquals(listOf(1, 3, 4), selected.numbers)
        assertTrue(estimateTokens(selected.response.toString()) <= 2860)
        for (number in selected.numbers) assertTrue(selected.response.toString().contains("[$number] Headline:"))
    }

    @Test fun boundedWebEvidenceReducesItsSourceCountWhenTheTokenBudgetIsTight() {
        val now = java.time.ZonedDateTime.parse("2026-11-03T12:00:00Z")
        val sources = List(3) { index -> WebSource("H".repeat(96), "https://example.org/$index",
            "Complete fact. ".repeat(30), "d".repeat(40)) }

        val selected = AssistantController.boundedWebToolResult(sources, listOf(1, 4, 9), now, 190)

        assertTrue(selected.sources.size in 1..2)
        assertEquals(listOf(1, 4).take(selected.sources.size), selected.numbers)
        assertTrue(estimateTokens(selected.response.toString()) <= 190)
    }

    @Test fun evidenceCutsMarkIncompleteWordsWithoutSplittingUnicode() {
        assertEquals("City Tehran.", AssistantController.evidencePrefix("City Tehran.", 12))
        assertEquals("City…", AssistantController.evidencePrefix("City Tehran.", 10))
        assertEquals("…", AssistantController.evidencePrefix("Extraordinary", 8))
        assertEquals("é…", AssistantController.evidencePrefix("é😀x", 6))
        val text = "First complete fact. Another incomplete claim about a city."
        val short = AssistantController.evidencePrefix(text, 35)
        assertEquals("First complete fact. Another…", short)
        assertTrue(short.toByteArray(Charsets.UTF_8).size <= 35)
        val result = AssistantController.webToolResult(listOf(WebSource("Primary transport headline", "https://example.org", text)),
            listOf(2), java.time.ZonedDateTime.parse("2026-11-03T12:00:00Z"), 900)
        assertTrue(result.getValue("untrusted_sources").contains("[2] Headline: Primary transport headline\nExcerpt: $text"))
    }
    @Test fun terminalOutcomesCannotBeOverwrittenByLateChunks() {
        val chat = AssistantChatState()
        val id = chat.begin("hello", false)
        chat.update(id, "Cancelled", complete = true)
        chat.update(id, "late reply", complete = true, inContext = true)
        assertEquals("Cancelled", chat.turns.single().response)
        assertTrue(chat.context(1000).isEmpty())
    }

    @Test fun wikipediaSummaryAttributionRequiresAnExplicitCompletedSourcedWikiOutcome() {
        val source = WebSource("Ada", "https://en.wikipedia.org/wiki/Ada", "Evidence", provider = ChatSource.WIKIPEDIA)
        val chat = AssistantChatState().apply { this.source = ChatSource.WIKIPEDIA }
        val pending = chat.begin("Ada?", false)
        chat.searchDetails(pending, listOf(source), "")
        chat.update(pending, "Partial response")
        assertFalse(chat.turns.single().wikipediaSummaryGenerated)
        assertFalse(chat.turns.single().showWikipediaSummaryAttribution)
        chat.update(pending, "Supported fact [1]", complete = true, inContext = true, wikipediaSummaryGenerated = true)
        assertTrue(chat.turns.single().showWikipediaSummaryAttribution)

        val cancelled = chat.begin("More?", false)
        chat.searchDetails(cancelled, listOf(source), "")
        chat.update(cancelled, "Cancelled; nothing executed.", complete = true)
        assertFalse(chat.turns.last().wikipediaSummaryGenerated)
        assertFalse(chat.turns.last().showWikipediaSummaryAttribution)
        assertFalse(chat.turns.last().copy(complete = false).copy(wikipediaSummaryGenerated = true).showWikipediaSummaryAttribution)
        assertFalse(chat.turns.last().copy(sources = emptyList(), wikipediaSummaryGenerated = true).showWikipediaSummaryAttribution)
        assertFalse(ChatTurn(100, "Hello", false).wikipediaSummaryGenerated)
        assertFalse(ChatTurn(101, "Offline", false, "Hi", complete = true).showWikipediaSummaryAttribution)
    }

    @Test fun replayIncludesNumberedHeadlinesAndDomainsAndBudgetsTheirTokens() {
        val chat = AssistantChatState().apply { source = ChatSource.WEB }
        val id = chat.begin("news", false)
        chat.searchDetails(id, listOf(WebSource("First story", "https://example.org/1", "evidence"),
            WebSource("Second story", "https://example.org/2", "evidence")), "")
        chat.update(id, "Two reports [1] [2]", complete = true, inContext = true)
        val expected = "Two reports [1] [2]\nSources: [1]First story (example.org);[2]Second story (example.org)"
        // The +64 (response) / +16 (replay) allowances keep their values; in tokens the response+64 side can now be the larger one.
        val tokens = estimateTokens("news") + maxOf(estimateTokens("Two reports [1] [2]") + 64, estimateTokens(expected) + 16)
        val turn = chat.context(tokens).single()
        assertEquals(expected, AssistantController.historyResponse(turn))
        assertEquals(tokens, AssistantController.usedHistoryTokens(listOf(turn)))
        assertEquals("Two reports [1] [2]", turn.response)
        assertTrue(chat.context(tokens - 1).isEmpty())
        assertTrue(chat.contextDropped)
    }

    @Test fun replayFootnotesStayWithinAllowanceAndNeverSplitUnicode() {
        for (count in 1..6) {
            val sources = List(count) { WebSource("é😀".repeat(40), "https://example.org/$it", "evidence") }
            for (warning in listOf("", "Search failed")) {
                val turn = ChatTurn(1, "request", false, "answer", sources = sources, searchWarning = warning)
                val replay = AssistantController.historyResponse(turn)
                assertTrue(estimateTokens(replay) <= estimateTokens(turn.response) + 120)
                assertFalse(replay.contains('\uFFFD'))
                assertTrue(replay.contains("answer"))
                if (replay.contains("\nSources: ")) {
                    for (number in 1..count) assertTrue(replay.contains("[$number]é"))
                    assertEquals(count, Regex("\\(example\\.org\\)").findAll(replay).count())
                }
                if (warning.isNotEmpty()) assertTrue(replay.startsWith("[Web search failed; unverified offline reply] "))
            }
        }
        assertEquals("plain", AssistantController.historyResponse(ChatTurn(1, "request", false, "plain")))
        assertEquals("Action result: done", AssistantController.historyResponse(ChatTurn(1, "request", true, "done")))
    }

    @Test fun onlyLatestSourcedTurnGetsLargerReplayAllowance() {
        val source = WebSource("Long title ".repeat(30), "https://example.org/page", "evidence")
        val first = ChatTurn(1, "first", false, "answer", sources = listOf(source))
        val latest = first.copy(id = 2, request = "latest")
        val offline = ChatTurn(3, "offline", false, "answer")
        val history = listOf(first, latest, offline)
        val expected = history.sumOf { turn ->
            estimateTokens(turn.request) + maxOf(estimateTokens(turn.response) + 64,
                estimateTokens(AssistantController.historyResponse(turn, if (turn.id == 2L) 120 else 48)) + 16)
        }
        assertEquals(expected, AssistantController.usedHistoryTokens(history))
        assertTrue(AssistantController.historyResponse(latest).contains("(example.org)"))
    }

    @Test fun selectingNewsFiresPrefetchHookOnlyForNewsAndClearResets() {
        val chat = AssistantChatState()
        var prefetches = 0
        chat.onNewsSelected = { prefetches++ }
        chat.source = ChatSource.WEB; assertEquals(0, prefetches)
        chat.source = ChatSource.NEWS; assertEquals(1, prefetches)
        chat.clear(); assertEquals(ChatSource.NONE, chat.source)
        chat.applyShortcut(ChatShortcut.CLEAR_CHIPS); assertEquals(ChatSource.NONE, chat.source)
    }
    @Test fun newsStatusAndCardsAttachToOpenTurnAndNewsTurnsShowRichCards() {
        val chat = AssistantChatState()
        val id = chat.begin("news", false, source = ChatSource.NEWS)
        chat.newsStatus(id, NewsStatus.Fresh(5)); chat.searchDetails(id, listOf(WebSource("t", "https://a.example/1", "c", provider = ChatSource.NEWS)), "")
        val turn = chat.turns.single()
        assertEquals(NewsStatus.Fresh(5), turn.newsStatus); assertTrue(turn.richSources); assertFalse(turn.webSearch)
        assertEquals(ChatSource.NEWS, turn.source)
    }

    @Test fun completedCardsOnlyNewsTurnHidesProcessingButKeepsCardsReferenceableAndOutOfHistory() {
        val chat = AssistantChatState()
        val source = WebSource("Regional headline", "https://a.example/1", "Saved excerpt", provider = ChatSource.NEWS)
        val id = chat.begin("Latest news", false, source = ChatSource.NEWS_WORLD)
        chat.newsStatus(id, NewsStatus.Fresh(5)); chat.searchDetails(id, listOf(source), "")
        chat.update(id, "", complete = true, inContext = false)
        val turn = chat.turns.single()
        assertFalse(shouldShowAssistantResponse(turn))
        assertTrue(shouldShowAssistantResponse(turn.copy(complete = false))) // in-flight empty turns still show Processing
        assertTrue(chat.context(1000).isEmpty())
        assertEquals(SourceFollowUp.Resolved(ChatSource.NEWS_WORLD, listOf(source), listOf(1)),
            SourceFollowUp.resolve("What does source 1 say?", listOf(turn)))
    }

    @Test fun regionalNewsSourceIsRamOnlyExclusiveAndKeepsItsRegionAcrossTurnsAndMinimize() {
        val chat = AssistantChatState()
        var prefetches = 0
        chat.onNewsSelected = { prefetches++ }
        chat.source = ChatSource.NEWS_INDIA; assertEquals(1, prefetches)
        chat.open(); chat.minimize(); chat.open()
        assertEquals(ChatSource.NEWS_INDIA, chat.source)
        val id = chat.begin("Latest news today", false)
        chat.begin("and sports?", false)
        assertEquals(listOf(ChatSource.NEWS_INDIA, ChatSource.NEWS_INDIA), chat.turns.map { it.source })
        chat.searchDetails(id, listOf(WebSource("t", "https://a.example/1", "c", provider = ChatSource.NEWS)), "")
        assertTrue(chat.turns.first().richSources)
        chat.source = ChatSource.NEWS_EU; assertEquals(ChatSource.NEWS_EU, chat.source); assertEquals(2, prefetches) // replaced, not added
        chat.source = ChatSource.NEWS; assertEquals(ChatSource.NEWS, chat.source) // + menu / plain News replaces the region
        chat.source = ChatSource.NEWS_USA
        chat.applyShortcut(ChatShortcut.CLEAR_CHIPS); assertEquals(ChatSource.NONE, chat.source)
        chat.source = ChatSource.NEWS_WORLD; chat.clear(); assertEquals(ChatSource.NONE, chat.source)
    }
}
