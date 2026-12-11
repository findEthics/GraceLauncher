package com.galaxyrio.gracelauncher.assistant

import com.galaxyrio.gracelauncher.assistant.SlashCommand.*
import org.junit.Assert.*
import org.junit.Test

class SlashCommandsTest {
    private val all = listOf(WEB, PHOTOS, NEWS, WORLD_NEWS, USA_NEWS, EU_NEWS, INDIA_NEWS, WIKIPEDIA, HEALTH, TODO, NOTE, REMEMBER, RECALL, FORGET, PURGE, HISTORY, CLEAR)

    @Test fun loneSlashShowsAllRowsInFixedOrder() = assertEquals(all, slashSuggestions("/", true))
    @Test fun healthRowOnlyWithToken() = assertEquals(all - HEALTH, slashSuggestions("/", false))
    @Test fun prefixMatches() {
        assertEquals(listOf(WEB, WORLD_NEWS, WIKIPEDIA), slashSuggestions("/w", true))
        assertEquals(listOf(NEWS), slashSuggestions("/ne", true))
        assertEquals(listOf(NEWS), slashSuggestions("/NEWS", false))
        assertEquals(listOf(WIKIPEDIA), slashSuggestions("/wi", true))
        assertEquals(listOf(FORGET), slashSuggestions("/del", true))
        assertEquals(listOf(PURGE), slashSuggestions("/er", true))
        assertEquals(listOf(REMEMBER), slashSuggestions("/sa", true))
        assertEquals(listOf(WIKIPEDIA), slashSuggestions("/wiki", true))
        assertEquals(listOf(RECALL, REMEMBER).sortedBy { all.indexOf(it) }, slashSuggestions("/re", true))
    }
    @Test fun caseInsensitive() = assertEquals(listOf(HISTORY), slashSuggestions("/HIS", true))
    @Test fun clearRowIsDiscoverable() = assertTrue(slashSuggestions("/cl", true).any { it.token == "clear" })
    @Test fun clearOnlyMatchesTheBareCommand() {
        for (input in listOf("/clear", " /CLEAR ")) assertTrue(isClearCommand(input))
        for (input in listOf("clear", "/cleared", "/clear now", "hello /clear")) assertFalse(isClearCommand(input))
    }
    @Test fun onlyClearCanSubmitWhileBusy() {
        assertTrue(canSubmitAssistantInput("/clear ", busy = true, recall = false))
        assertFalse(canSubmitAssistantInput("hello", busy = true, recall = false))
        assertFalse(canSubmitAssistantInput("", busy = true, recall = true))
        assertTrue(canSubmitAssistantInput("hello", busy = false, recall = false))
        assertTrue(canSubmitAssistantInput("", busy = false, recall = true))
    }
    @Test fun clearPopupSelectionPreparesCommandBeforeBusySubmit() {
        val chat = AssistantChatState()
        var sends = 0
        applySlash(chat, CLEAR, busy = true) { sends++ }
        assertEquals("/clear ", chat.draft)
        assertEquals(0, sends)
        assertTrue(canSubmitAssistantInput(chat.draft, busy = true, recall = false))
    }
    @Test fun hyphenatedNotesReadHasNoLegacySourceAlias() {
        assertEquals("notes-read", NOTES.token)
        for (prefix in listOf("/notes-", "/notes-r", "/notes-read", "/NOTES-READ"))
            assertEquals(listOf(NOTES), slashSuggestions(prefix, false, true))
        assertEquals(ChatSource.NOTES to "question", parseSourcePrefix("/notes-read question", false, true))
        assertNull(parseSourcePrefix("/notes question", false, true))
        assertEquals(NOTE, slashSuggestions("/note", false, true).first())
        assertEquals(NotesSlash(false, "x"), parseNotesSlash("/note x"))
    }
    @Test fun healthHiddenWhenNoTokenEvenOnExactPrefix() = assertTrue(slashSuggestions("/hea", false).isEmpty())
    @Test fun noMatchOrNonTriggerIsEmpty() {
        for (s in listOf("/xyz", "", "hello", "/web ", "/web x", "/\n", "/ ", " /", "/w\n", "/1", "x/web"))
            assertTrue("'$s'", slashSuggestions(s, true).isEmpty())
    }

    @Test fun sourcePrefix() {
        assertEquals(ChatSource.WEB to "tokyo weather", parseSourcePrefix("/web tokyo weather", true))
        assertEquals(ChatSource.WIKIPEDIA to "Tokyo", parseSourcePrefix("/wikipedia Tokyo", false))
        assertEquals(ChatSource.WIKIPEDIA to "Tokyo", parseSourcePrefix("/wiki Tokyo", false))
        assertEquals(ChatSource.HEALTH to "how am I", parseSourcePrefix("/health how am I", true))
        assertEquals(ChatSource.WEB to "a\nb", parseSourcePrefix("/WEB   a\nb", true))
        assertEquals(ChatSource.NEWS to "latest tech news", parseSourcePrefix("/news latest tech news", false))
        assertEquals(ChatSource.NEWS to "x", parseSourcePrefix("/NEWS  x", true))
    }
    @Test fun sourcePrefixRejects() {
        assertNull(parseSourcePrefix("/health x", false))
        assertNull(parseSourcePrefix("/web", true))
        assertNull(parseSourcePrefix("/webx foo", true))
        assertNull(parseSourcePrefix("hello /web x", true))
        assertNull(parseSourcePrefix("/remember milk", true))
    }
    @Test fun bareSourceCommandWithTrailingSpaceHasNoRest() {
        assertEquals(ChatSource.WEB to "", parseSourcePrefix("/web  ", true))
    }

    @Test fun regionalRowsFollowNewsAndFilterByTheirOwnPrefix() {
        assertEquals(listOf(WORLD_NEWS), slashSuggestions("/world", true))
        assertEquals(listOf(USA_NEWS), slashSuggestions("/US", true))
        assertEquals(listOf(EU_NEWS), slashSuggestions("/eu-n", true))
        assertEquals(listOf(INDIA_NEWS), slashSuggestions("/india-news", true))
        assertEquals(listOf(NEWS), slashSuggestions("/news", true)) // plain /news does not pick up the regional rows
        assertEquals(listOf(INDIA_NEWS), slashSuggestions("/i", true))
    }
    @Test fun regionalAliasMapsToItsRegionAndRestIsTheNewsQuestion() {
        assertEquals(ChatSource.NEWS_WORLD to "", parseRegionalNews("/world-news"))
        assertEquals(ChatSource.NEWS_USA to "", parseRegionalNews("/usa-news  "))
        assertEquals(ChatSource.NEWS_EU to "", parseRegionalNews("  /EU-News"))
        assertEquals(ChatSource.NEWS_INDIA to "markets", parseRegionalNews("/india-news markets"))
        assertEquals(ChatSource.NEWS_INDIA to "/remember x\nsource 2", parseRegionalNews("/INDIA-NEWS   /remember x\nsource 2"))
        assertEquals(NewsRegion.INDIA, ChatSource.NEWS_INDIA.newsRegion); assertEquals(NewsRegion.WORLD, ChatSource.NEWS_WORLD.newsRegion)
        assertEquals(NewsRegion.USA, ChatSource.NEWS_USA.newsRegion); assertEquals(NewsRegion.EU, ChatSource.NEWS_EU.newsRegion)
        assertNull(ChatSource.NEWS.newsRegion); assertTrue(ChatSource.NEWS.isNews); assertTrue(ChatSource.NEWS_EU.isNews); assertFalse(ChatSource.WEB.isNews)
    }
    @Test fun everyRegionalCommandRetainsItsOptionalNewsQuery() {
        val regions = listOf(
            "/world-news" to ChatSource.NEWS_WORLD,
            "/usa-news" to ChatSource.NEWS_USA,
            "/eu-news" to ChatSource.NEWS_EU,
            "/india-news" to ChatSource.NEWS_INDIA,
        )
        for ((command, source) in regions) {
            assertEquals(source to "", parseRegionalNews(command))
            assertEquals(source to "markets", parseRegionalNews("$command markets"))
        }
    }
    @Test fun tappingAnyRegionalSlashRowSubmitsItsBareCommand() {
        for (command in listOf(WORLD_NEWS, USA_NEWS, EU_NEWS, INDIA_NEWS)) {
            val chat = AssistantChatState()
            var sends = 0
            applySlash(chat, command, busy = false) { sends++ }
            assertEquals("/${command.token}", chat.draft)
            assertEquals(1, sends)
        }
    }
    @Test fun regionalAliasRejectsLookalikesAndOtherCommands() {
        for (s in listOf("/india-newsx", "/india-news-x", "/india-news.", "/india", "/news", "/news india", "/usa-new", "x /usa-news", "/uk-news"))
            assertNull(s, parseRegionalNews(s))
        assertNull(parseSourcePrefix("/india-news markets", true)) // not a plain source prefix; the controller routes aliases first
    }
}
