package com.galaxyrio.gracelauncher.assistant.memory

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PendingSuggestionStoreTest {
    private val dir = java.nio.file.Files.createTempDirectory("pss").toFile()
    private val file = File(dir, "sub/pending.json")
    private val store = PendingSuggestionStore(file)
    private fun d(subject: String, body: String = "body of $subject", at: Long? = null) = MemoryDraft(MemoryType.FACT, subject, body, at)

    @Test fun roundTripKeepsFieldsAndOrder() {
        store.merge(listOf(d("a", at = 5L), MemoryDraft(MemoryType.EVENT, "b", "x", 7L)), now = 100)
        val out = PendingSuggestionStore(file).take(200)
        assertEquals(listOf("a", "b"), out.map { it.subject }); assertEquals(5L, out[0].occurredAt); assertEquals(MemoryType.EVENT, out[1].type)
        assertFalse(File(file.path + ".tmp").exists())
    }

    @Test fun expiryBoundary() {
        store.merge(listOf(d("a")), now = 1_000)
        assertEquals(1, store.take(1_000 + PENDING_TTL_MS).size)
        store.merge(listOf(d("a")), now = 1_000)
        assertTrue(store.take(1_000 + PENDING_TTL_MS + 1).isEmpty())
    }

    @Test fun corruptOrMissingIsEmptyAndCorruptIsDeleted() {
        assertTrue(store.take(1).isEmpty())
        file.parentFile.mkdirs(); file.writeText("{not json")
        assertTrue(store.take(1).isEmpty()); assertFalse(file.exists())
        file.parentFile.mkdirs(); file.writeText("""{"v":1,"cards":[{"type":"zzz","subject":"a","body":"b","createdAt":1}]}""")
        assertTrue(store.take(1).isEmpty()); assertFalse(file.exists())
    }

    @Test fun mergeDedupesCapsAndPutsNewestFirst() {
        store.merge(listOf(d("a"), d("b")), now = 1)
        store.merge(listOf(d("c"), d("A", "body of a"), d("d")), now = 2) // "A" duplicates "a" after normalization
        assertEquals(listOf("c", "A", "d"), store.take(3).map { it.subject })
    }

    @Test fun takeReturnsCardsOnceAndDeletesFile() {
        store.merge(listOf(d("a"), d("b")), now = 1)
        assertEquals(listOf("a", "b"), store.take(2).map { it.subject }); assertFalse(file.exists())
        assertTrue(store.take(2).isEmpty())
    }

    @Test fun clearDeletesFile() {
        store.merge(listOf(d("a")), now = 1); store.clear()
        assertFalse(file.exists())
    }
}
