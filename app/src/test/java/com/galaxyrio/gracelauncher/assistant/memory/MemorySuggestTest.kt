package com.galaxyrio.gracelauncher.assistant.memory

import com.galaxyrio.gracelauncher.assistant.ChatTurn
import com.galaxyrio.gracelauncher.assistant.SharedTurn
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class MemorySuggestTest {
    private val utc: ZoneId = ZoneOffset.UTC
    private fun turn(id: Long, request: String, response: String = "ok", card: MemoryCard? = null) =
        ChatTurn(id, request, false, response, complete = true, inContext = true, memoryCard = card)

    private fun entry(subject: String, body: String, status: MemoryStatus = MemoryStatus.ACTIVE) =
        MemoryEntry("e-$subject", MemoryType.FACT, subject, subjectKey(subject), body, validFrom = 1, status = status)

    // ---- eligibility + prompt ----

    @Test fun onlyUserTextOfPlainTurnsIsEligible() {
        val turns = listOf(
            turn(1, "I live in Berlin and I like green tea", response = "SECRET-REPLY"),
            turn(2, "/remember my car is blue"),
            turn(3, "save this note please", card = MemoryCard.Note(NoteKind.SAVED)),
            turn(4, "   "),
            turn(5, "/unknown"),
            turn(6, "/forget tea"),
            turn(7, "My sister is called Anna"),
        )
        assertEquals(listOf("I live in Berlin and I like green tea", "My sister is called Anna"), suggestionTexts(turns))
        val prompt = suggestionPrompt(suggestionTexts(turns))
        assertTrue("Anna" in prompt); assertFalse("SECRET-REPLY" in prompt); assertFalse("blue" in prompt)
    }

    @Test fun sharedTextIsExcludedButTypedQuestionIsKept() {
        val chip = ChatTurn(1, "Summarize", false, "reply", complete = true, inContext = true,
            shared = SharedTurn("Summarize...<shared_text>I live in Paris and love coffee a lot</shared_text>", "q", typed = false, 10, false))
        val typed = ChatTurn(2, "My sister Anna lives in Rome, what is the weather", false, "reply", complete = true, inContext = true,
            shared = SharedTurn("My sister ...<shared_text>SHARED-SECRET-TEXT</shared_text>", "q", typed = true, 10, false))
        val texts = suggestionTexts(listOf(chip, typed))
        assertEquals(listOf("My sister Anna lives in Rome, what is the weather"), texts)
        val prompt = suggestionPrompt(texts)
        assertFalse("SHARED-SECRET" in prompt); assertFalse("Paris" in prompt); assertFalse("Summarize" in prompt)
    }

    @Test fun sourcePrefixIsStrippedAndHealthUserTextCounts() {
        val turns = listOf(
            ChatTurn(1, "/web who won the match yesterday", false, complete = true),
            ChatTurn(2, "I sleep badly since monday", false, complete = true, source = com.galaxyrio.gracelauncher.assistant.ChatSource.HEALTH),
        )
        assertEquals(listOf("who won the match yesterday", "I sleep badly since monday"), suggestionTexts(turns))
    }

    @Test fun belowTwentyCharsMeansNoPass() {
        assertTrue(suggestionTexts(listOf(turn(1, "I like tea"), turn(2, "hi"))).isEmpty())
    }

    @Test fun tokenBudgetKeepsNewestInChronologicalOrder() {
        val old = "old ".repeat(300) // ~400 tokens each
        val turns = (1..6).map { turn(it.toLong(), "m$it $old") }
        val kept = suggestionTexts(turns)
        assertTrue(kept.size in 1..5)
        assertTrue(kept.last().startsWith("m6"))
        assertEquals(kept.map { it.take(2) }, kept.map { it.take(2) }.sorted())
        assertFalse(kept.any { it.startsWith("m1") })
    }

    // ---- parser ----

    private fun parse(raw: String) = parseSuggestions(raw, utc)

    @Test fun validArrayParses() {
        val d = parse("""[{"type":"fact","subject":"home city","body":"I live in Berlin"},
            {"type":"event","subject":"dentist","body":"Dentist visit","date":"2026-12-03"}]""")
        assertEquals(2, d.size)
        assertEquals(MemoryType.FACT, d[0].type); assertNull(d[0].occurredAt)
        assertEquals(MemoryType.EVENT, d[1].type)
        assertEquals(java.time.LocalDate.of(2026, 12, 3).atStartOfDay(utc).toInstant().toEpochMilli(), d[1].occurredAt)
    }

    @Test fun emptyAndInvalidJsonGiveNothing() {
        assertTrue(parse("[]").isEmpty())
        assertTrue(parse("").isEmpty())
        assertTrue(parse("not json").isEmpty())
        assertTrue(parse("""{"type":"fact","subject":"a","body":"b"}""").isEmpty())
        assertTrue(parse("""[{"type":"fact","subject":"a","body":"b"}] trailing""").isEmpty())
        assertTrue(parse("""[{"type":"fact","subject":"a","subject":"c","body":"b"}]""").isEmpty())
        assertTrue(parse("""[{"type":"fact","subject":"a","body":3}]""").isEmpty())
        assertTrue(parse("""[{"type":"fact","subject":"a","body":"b"},]""").isEmpty())
    }

    @Test fun unknownKeyDropsOnlyThatItem() {
        val d = parse("""[{"type":"fact","subject":"a","body":"b","extra":"x"},{"type":"fact","subject":"c","body":"d"}]""")
        assertEquals(listOf("c"), d.map { it.subject })
    }

    @Test fun fieldValidation() {
        assertTrue(parse("""[{"type":"mood","subject":"a","body":"b"}]""").isEmpty())
        assertTrue(parse("""[{"type":"fact","subject":" ","body":"b"}]""").isEmpty())
        assertTrue(parse("""[{"type":"fact","subject":"${"s".repeat(201)}","body":"b"}]""").isEmpty())
        assertTrue(parse("""[{"type":"fact","subject":"one two three four five six seven","body":"b"}]""").isEmpty())
        assertTrue(parse("""[{"type":"fact","subject":"a","body":"${"b".repeat(201)}"}]""").isEmpty())
        assertTrue(parse("""[{"type":"fact","subject":"a","body":" "}]""").isEmpty())
    }

    @Test fun dateOnlyForEventsAndOnlyIfValid() {
        assertNull(parse("""[{"type":"fact","subject":"a","body":"b","date":"2026-12-03"}]""").single().occurredAt)
        val bad = parse("""[{"type":"event","subject":"a","body":"b","date":"2026-02-30"}]""").single()
        assertEquals(MemoryType.EVENT, bad.type); assertNull(bad.occurredAt)
        assertNull(parse("""[{"type":"event","subject":"a","body":"b","date":"soon"}]""").single().occurredAt)
    }

    // ---- grounding / dedupe / cap ----

    private fun drafts(raw: String, user: String, active: List<MemoryEntry> = emptyList()) =
        suggestionDrafts(raw, user, active, utc)

    @Test fun groundingEnglish() {
        val user = "I live in Berlin and I prefer green tea"
        assertEquals(1, drafts("""[{"type":"fact","subject":"home","body":"I live in Berlin"}]""", user).size)
        assertTrue(drafts("""[{"type":"fact","subject":"home","body":"I own a yacht in Monaco"}]""", user).isEmpty())
    }

    @Test fun groundingGerman() {
        val user = "Ich wohne in München und mag grünen Tee"
        assertEquals(1, drafts("""[{"type":"preference","subject":"Tee","body":"Ich mag grünen Tee"}]""", user).size)
        assertTrue(drafts("""[{"type":"fact","subject":"Auto","body":"Ich fahre einen roten Porsche"}]""", user).isEmpty())
    }

    @Test fun stopwordOnlyBodyIsDropped() {
        assertTrue(drafts("""[{"type":"fact","subject":"x","body":"I and my the"}]""", "I and my the thing is here").isEmpty())
    }

    @Test fun dedupeAgainstActiveAndWithinList() {
        val user = "I live in Berlin and I like green tea"
        val raw = """[{"type":"fact","subject":"Home","body":"I live in Berlin"},
            {"type":"fact","subject":"home","body":"i  live in berlin"},
            {"type":"preference","subject":"tea","body":"I like green tea"}]"""
        assertEquals(listOf("tea"), drafts(raw, user, listOf(entry("home", "I live in Berlin"))).map { it.subject })
        assertEquals(listOf("Home", "tea"), drafts(raw, user).map { it.subject })
        // a superseded/invalid entry is not an active duplicate
        assertEquals(2, drafts(raw, user, listOf(entry("home", "I live in Berlin", MemoryStatus.SUPERSEDED))).size)
    }

    // ---- follow-up 2: device shapes ----

    private fun day(s: String) = java.time.LocalDate.parse(s).atStartOfDay(utc).toInstant().toEpochMilli()

    @Test fun nullDateIsAbsentVegetarianMeetings() {
        val raw = "[\n  {\n    \"type\": \"preference\",\n    \"subject\": \"dietary preference\",\n    \"body\": \"I'm vegetarian\",\n    \"date\": null\n  },\n" +
            "  {\n    \"type\": \"preference\",\n    \"subject\": \"meeting time preference\",\n    \"body\": \"I hate meetings before 10am\",\n    \"date\": null\n  }\n]"
        val d = drafts(raw, "I'm vegetarian and I hate meetings before 10am")
        assertEquals(listOf("dietary preference", "meeting time preference"), d.map { it.subject })
        assertTrue(d.all { it.occurredAt == null })
    }

    @Test fun nullDateIsAbsentBicycleSpareKey() {
        val raw = """[{"type":"fact","subject":"bicycle location","body":"My bicycle is in the basement behind the washing machine.","date":null},
            {"type":"fact","subject":"spare key location","body":"The spare key is in my blue kitchen drawer.","date":null}]"""
        val user = "My bicycle is in the basement behind the washing machine. The spare key is in my blue kitchen drawer."
        assertEquals(2, drafts(raw, user).size)
    }

    @Test fun eventDateFallsBackToBodyThenUserText() {
        val raw = """[{"type":"event","subject":"dentist appointment","body":"My dentist appointment is on 2026-12-03."}]"""
        val user = "My dentist appointment is on 2026-12-03."
        assertEquals(day("2026-12-03"), drafts(raw, user).single().occurredAt)
        val fromUser = """[{"type":"event","subject":"dentist appointment","body":"My dentist appointment is soon","date":null}]"""
        assertEquals(day("2026-12-03"), drafts(fromUser, "My dentist appointment is soon, 2026-12-03 at ten").single().occurredAt)
    }

    @Test fun eventWithSeveralDistinctDatesGetsNone() {
        val raw = """[{"type":"event","subject":"dentist","body":"My dentist appointment is on 2026-12-03 or 2026-12-04"}]"""
        assertNull(drafts(raw, "My dentist appointment is on 2026-12-03 or 2026-12-04").single().occurredAt)
        assertNull(drafts("""[{"type":"event","subject":"dentist","body":"My dentist appointment is soon"}]""", "dentist appointment soon, 2026-12-03 or 2026-12-05").single().occurredAt)
    }

    @Test fun invalidCalendarDateIsNotAFallback() {
        val raw = """[{"type":"event","subject":"dentist","body":"My dentist appointment is on 2026-02-30"}]"""
        assertNull(drafts(raw, "My dentist appointment is on 2026-02-30").single().occurredAt)
    }

    @Test fun modelDateWinsOverFallback() {
        val raw = """[{"type":"event","subject":"dentist","body":"Dentist visit 2026-12-05","date":"2026-12-03"}]"""
        assertEquals(day("2026-12-03"), drafts(raw, "Dentist visit 2026-12-05").single().occurredAt)
    }

    @Test fun nonEventNeverGetsFallbackDate() {
        val raw = """[{"type":"fact","subject":"dentist","body":"My dentist appointment is on 2026-12-03","date":"2026-12-03"}]"""
        assertNull(drafts(raw, "My dentist appointment is on 2026-12-03").single().occurredAt)
    }

    @Test fun invalidItemsDropOnlyThemselves() {
        val raw = """[{"type":"fact","subject":"home","body":"I live in Berlin"},
            {"type":"fact","subject":"age","body":"I am forty","date":3},
            {"type":"fact","subject":"x","body":"y","mood":"z"},
            {"type":"fact","subject":"nest","body":{"a":[1,2,{"b":null}]}},
            {"type":"fact","subject":"flag","body":true},
            42,
            {"type":"fact","subject":"tea","body":"I like green tea"}]"""
        assertEquals(listOf("home", "tea"), drafts(raw, "I live in Berlin and I like green tea").map { it.subject })
    }

    @Test fun syntaxErrorsStillGiveNothing() {
        assertTrue(parse("""[{"type":"fact","subject":"a","body":"b"},{"type":"fact","subject":"c","body":"d"""").isEmpty())
        assertTrue(parse("""[{"type":"fact","subject":"a","body":"b"}] {"x":1}""").isEmpty())
        assertTrue(parse("""[{"type":"fact","subject":"a","body":nope}]""").isEmpty())
        assertTrue(parse("""[{"type":"fact","subject":"a","body":"b"},,]""").isEmpty())
    }

    @Test fun capsAtThree() {
        val user = "alpha beta gamma delta epsilon"
        val raw = listOf("alpha", "beta", "gamma", "delta", "epsilon").joinToString(",", "[", "]") {
            """{"type":"note","subject":"$it","body":"$it"}"""
        }
        assertEquals(listOf("alpha", "beta", "gamma"), drafts(raw, user).map { it.subject })
    }
}
