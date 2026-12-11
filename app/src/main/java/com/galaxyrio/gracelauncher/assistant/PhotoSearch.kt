package com.galaxyrio.gracelauncher.assistant

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicLong

internal class PhotoRow(val handle: String, val jpeg: ByteArray)
internal class PhotoReply(val status: String, val rows: List<PhotoRow> = emptyList())

/** Separate from ChatTurn: private photo data never enters inference/history/memory/source-N. */
internal class PhotoSession {
    var rows by mutableStateOf<List<PhotoRow>>(emptyList()); private set
    var status by mutableStateOf("ready"); private set
    var busy by mutableStateOf(false); private set
    private var generation = 0L
    private var received = 0L
    var onInvalidate: ((Long) -> Unit)? = null
    fun begin(): Long {
        invalidate()
        generation = ids.incrementAndGet()
        busy = true; status = "searching"
        return generation
    }
    fun complete(id: Long, reply: PhotoReply): Boolean {
        if (id != generation || !busy) return false
        rows = reply.rows; status = reply.status; busy = false; received = System.nanoTime()
        return true
    }
    fun canOpen(row: PhotoRow) = row in rows && System.nanoTime() - received < 600_000_000_000L
    fun invalidate() {
        val old = generation
        generation = 0; rows = emptyList(); status = "ready"; busy = false
        if (old > 0) onInvalidate?.invoke(old)
    }
    companion object { private val ids = AtomicLong(System.currentTimeMillis()) }
}

/** Selected Photos treats every typed follow-up literally, except the global clear command. */
internal fun handlePhotoSubmit(chat: AssistantChatState, busy: Boolean, search: (String) -> Unit): Boolean {
    if (isClearCommand(chat.draft)) return false
    val explicit = chat.draft.trim().equals("/photos", true) ||
        (chat.source != ChatSource.PHOTOS && parseSourcePrefix(chat.draft, false)?.first == ChatSource.PHOTOS)
    if (chat.source != ChatSource.PHOTOS && !explicit) return false
    if (busy || chat.photos.busy) return true
    val query = if (explicit) chat.draft.trim().drop(7).trim() else chat.draft.trim()
    chat.source = ChatSource.PHOTOS
    chat.memoryChip = null; chat.sharedBlock = null; chat.draft = ""
    if (query.isNotEmpty()) search(query)
    return true
}

internal object PhotoWire {
    const val RELEASE = "192a6647c62baae90a5b47eec3aa22d2ffc84ff956e935ebcafb8a2beedae945"
    const val DEBUG = "f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2"
    val statuses = setOf("ok", "ready", "busy", "denied", "invalid_request", "unsupported_version", "missing_permissions", "missing_model", "indexing", "failure", "cancelled")
    fun trusted(owner: String?, signers: List<String>?, debug: Boolean) = owner == "app.lumen" && signers?.size == 1 &&
        (signers.single() == RELEASE || debug && signers.single() == DEBUG)
    fun parse(values: Map<String, Any?>, request: Long, parcelBytes: Int): PhotoReply {
        fun invalid() = PhotoReply("failure")
        if (parcelBytes !in 1..300 * 1024 || values["v"] !is Int || values["v"] != 1) return invalid()
        val status = values["status"] as? String ?: return invalid()
        if (status !in statuses || values.keys.any { it !in setOf("v", "status", "request_id", "results") }) return invalid()
        if (values.containsKey("request_id") && (values["request_id"] !is Long || values["request_id"] != request)) return invalid()
        if (status != "ok") return if (values.containsKey("results")) invalid() else PhotoReply(status)
        if (values["request_id"] != request) return invalid()
        val rows = values["results"] as? List<*> ?: return invalid()
        if (rows.size > 12) return invalid()
        val seen = mutableSetOf<String>()
        val parsed = rows.map { value ->
            val row = value as? Map<*, *> ?: return invalid()
            if (row.keys != setOf("handle", "jpeg")) return invalid()
            val handle = row["handle"] as? String ?: return invalid()
            val jpeg = row["jpeg"] as? ByteArray ?: return invalid()
            if (!handle.matches(Regex("[0-9a-f]{32}")) || !seen.add(handle) || jpeg.size !in 1..24 * 1024) return invalid()
            PhotoRow(handle, jpeg)
        }
        return PhotoReply(status, parsed)
    }
}
