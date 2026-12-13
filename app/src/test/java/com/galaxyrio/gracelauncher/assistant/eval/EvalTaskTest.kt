package com.galaxyrio.gracelauncher.assistant.eval

import org.junit.Assert.*
import org.junit.Test

class EvalTaskTest {
    private val webTask = """{"id": "web-017", "split": "dev", "source": "WEB", "now": "2026-12-01T09:00:00+01:00",
 "turns": [{"source": "WEB", "user": "Who won the cup?"}], "memory": [], "attachment": null,
 "criteria": [{"id": "answer", "kind": "contains_any", "values": ["x"]}, {"id": "j", "kind": "judge", "rubric": "r"}]}"""

    @Test fun loadsTheSpecExample() {
        val task = EvalTasks.parse(listOf(webTask)).single()
        assertEquals("web-017", task.id)
        assertEquals("dev", task.split)
        assertEquals("WEB", task.source)
        assertEquals("Who won the cup?", task.turns.single().user)
        assertEquals("WEB", task.turns.single().source)
        assertEquals(2, task.criteria.size)
        assertNull(task.attachment)
        assertEquals(java.time.ZoneOffset.ofHours(1), task.zone)
        assertEquals(java.time.Instant.parse("2026-12-01T08:00:00Z").toEpochMilli(), task.nowMs)
    }

    @Test fun loadsMemoryAttachmentAndNewsFields() {
        val line = """{"id":"a-1","split":"dev","source":"ATTACHMENT","now":"2026-12-01T09:00:00Z",
 "turns":[{"source":"NONE","user":"Summarize."}],
 "memory":[{"id":"m1","type":"PREFERENCE","subject":"drink","body":"Likes tea"}],
 "attachment":{"kind":"pdf","name":"r.pdf","pages":["page one","page two"],"range":[1,2],"summary":true},
 "news_archive":"news/a.json","criteria":[]}"""
        val task = EvalTasks.parse(listOf(line)).single()
        assertEquals("Likes tea", task.memory.single().body)
        assertEquals("pdf", task.attachment!!.kind)
        assertEquals(listOf("page one", "page two"), task.attachment!!.pages)
        assertEquals(1..2, task.attachment!!.range)
        assertTrue(task.attachment!!.summary)
        assertEquals("news/a.json", task.newsArchive)
    }

    @Test fun skipsBlankLinesAndKeepsOrder() {
        val second = webTask.replace("web-017", "web-018")
        assertEquals(listOf("web-017", "web-018"), EvalTasks.parse(listOf(webTask, "", "  ", second)).map { it.id })
    }

    @Test fun rejectsDuplicateIdsBadNowAndEmptyTurns() {
        assertThrows(IllegalArgumentException::class.java) { EvalTasks.parse(listOf(webTask, webTask)) }
        assertThrows(IllegalArgumentException::class.java) { EvalTasks.parse(listOf(webTask.replace("2026-12-01T09:00:00+01:00", "yesterday"))) }
        assertThrows(IllegalArgumentException::class.java) { EvalTasks.parse(listOf(webTask.replace("""[{"source": "WEB", "user": "Who won the cup?"}]""", "[]"))) }
        assertThrows(IllegalArgumentException::class.java) { EvalTasks.parse(listOf("""{"id":"x"}""")) }
    }

    @Test fun rejectsAnUnknownSourceAndSplit() {
        assertThrows(IllegalArgumentException::class.java) { EvalTasks.parse(listOf(webTask.replace("\"WEB\", \"now\"", "\"BOGUS\", \"now\""))) }
        assertThrows(IllegalArgumentException::class.java) { EvalTasks.parse(listOf(webTask.replace("\"dev\"", "\"test\""))) }
    }

    @Test fun idFilterKeepsTheRequestedOrderFromTheFile() {
        val tasks = EvalTasks.parse(listOf(webTask, webTask.replace("web-017", "web-018")))
        assertEquals(listOf("web-018"), EvalTasks.select(tasks, setOf("web-018")).map { it.id })
        assertThrows(IllegalArgumentException::class.java) { EvalTasks.select(tasks, setOf("nope")) }
    }
}
