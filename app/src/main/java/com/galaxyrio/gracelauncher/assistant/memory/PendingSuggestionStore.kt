package com.galaxyrio.gracelauncher.assistant.memory

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_PENDING = 3
internal const val PENDING_TTL_MS = 7L * 24 * 60 * 60 * 1000

/**
 * Suggestion cards waiting for the next chat open: one small JSON file (≤3 short user facts) in app-private no-backup storage.
 * Blocking file I/O: call off the main thread. A missing/corrupt file reads as empty and never throws.
 */
internal class PendingSuggestionStore(private val file: File) {
    private class Pending(val draft: MemoryDraft, val createdAt: Long)

    /** Unexpired drafts, newest first; the file is deleted in the same locked step so cards are delivered once. */
    @Synchronized fun take(now: Long): List<MemoryDraft> = read(now).map { it.draft }.also { file.delete() }

    /** New drafts first, deduped on subject+body, capped at 3, atomically written. Call only when a pass produced cards. */
    @Synchronized fun merge(drafts: List<MemoryDraft>, now: Long) {
        val seen = HashSet<String>()
        val merged = (drafts.map { Pending(it, now) } + read(now))
            .filter { seen.add(dedupeKey(it.draft.subject, it.draft.body)) }.take(MAX_PENDING)
        val json = JSONObject().put("v", 1).put("cards", JSONArray().also { arr ->
            for (p in merged) arr.put(JSONObject().put("type", p.draft.type.wire).put("subject", p.draft.subject)
                .put("body", p.draft.body).put("createdAt", p.createdAt).apply { p.draft.occurredAt?.let { put("date", it) } })
        })
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(file)) { tmp.delete(); error("pending write failed") }
    }

    @Synchronized fun clear() { file.delete() }

    private fun read(now: Long): List<Pending> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONObject(file.readText()).getJSONArray("cards")
            (0 until arr.length()).map { arr.getJSONObject(it) }.mapNotNull { o ->
                val created = o.getLong("createdAt")
                if (now - created > PENDING_TTL_MS) return@mapNotNull null
                val type = MemoryType.fromWire(o.getString("type")) ?: error("type")
                Pending(MemoryDraft(type, o.getString("subject"), o.getString("body"), if (o.has("date")) o.getLong("date") else null), created)
            }
        } catch (_: Exception) { file.delete(); emptyList() }
    }
}
