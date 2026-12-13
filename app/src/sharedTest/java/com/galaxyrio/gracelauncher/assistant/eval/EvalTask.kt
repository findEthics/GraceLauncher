package com.galaxyrio.gracelauncher.assistant.eval

import com.galaxyrio.gracelauncher.assistant.ChatSource
import java.time.ZoneId
import java.time.ZonedDateTime
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class EvalTurnSpec(val source: String, val user: String)
internal class EvalMemorySpec(val id: String, val type: String, val subject: String, val body: String)

/** Stored document text: one entry per PDF page (OCR text), or a single entry for TXT/DOCX. */
internal class EvalAttachmentSpec(
    val kind: String, val name: String, val pages: List<String>, val range: IntRange?, val summary: Boolean,
    /** Optional source file under the split's `fixtures/`; only the device runner opens it (the host uses [pages]). */
    val file: String? = null,
)

/** [raw] keeps the full criterion for the Python scorer; the Kotlin runners never score. */
internal class EvalCriterion(val id: String, val kind: String, val raw: JSONObject)

internal class EvalTask(
    val id: String, val split: String, val source: String, val now: String, val turns: List<EvalTurnSpec>,
    val memory: List<EvalMemorySpec>, val attachment: EvalAttachmentSpec?, val newsArchive: String?, val criteria: List<EvalCriterion>,
) {
    private val zoned: ZonedDateTime = try { ZonedDateTime.parse(now) } catch (e: Exception) { throw IllegalArgumentException("Bad now for $id") }
    val nowMs: Long get() = zoned.toInstant().toEpochMilli()
    val zone: ZoneId get() = zoned.zone
}

internal object EvalTasks {
    private val categories = setOf("NONE", "WEB", "WIKIPEDIA", "NEWS", "SOURCE_N", "MEMORY", "ATTACHMENT")
    private val splits = setOf("dev", "heldout")

    /** One JSON task per non-blank line, in file order. Any malformed line is an IllegalArgumentException. */
    fun parse(lines: List<String>): List<EvalTask> {
        val tasks = lines.filter { it.isNotBlank() }.map(::task)
        require(tasks.map { it.id }.toSet().size == tasks.size) { "Duplicate task ids" }
        return tasks
    }

    /** Tasks with the requested ids, in file order; an unknown id is an error. */
    fun select(tasks: List<EvalTask>, ids: Set<String>): List<EvalTask> {
        val missing = ids - tasks.map { it.id }.toSet()
        require(missing.isEmpty()) { "Unknown task ids: $missing" }
        return tasks.filter { it.id in ids }
    }

    private fun task(line: String): EvalTask = try {
        val o = JSONObject(line)
        val split = o.getString("split").also { require(it in splits) { "Bad split $it" } }
        val source = o.getString("source").also { require(it in categories) { "Bad source $it" } }
        val turns = o.getJSONArray("turns").objects().map { t ->
            EvalTurnSpec(t.getString("source").also { ChatSource.valueOf(it) }, t.getString("user").also { require(it.isNotBlank()) })
        }
        require(turns.isNotEmpty()) { "Task has no turns" }
        EvalTask(
            id = o.getString("id").also { require(it.isNotBlank()) }, split = split, source = source, now = o.getString("now"), turns = turns,
            memory = o.optJSONArray("memory")?.objects()?.map { EvalMemorySpec(it.getString("id"), it.getString("type"), it.getString("subject"), it.getString("body")) }.orEmpty(),
            attachment = o.optJSONObject("attachment")?.let(::attachment),
            newsArchive = o.optString("news_archive", "").ifBlank { null },
            criteria = o.optJSONArray("criteria")?.objects()?.map { EvalCriterion(it.getString("id"), it.getString("kind"), it) }.orEmpty(),
        )
    } catch (e: JSONException) { throw IllegalArgumentException("Malformed task: ${e.message}") }

    private fun attachment(o: JSONObject): EvalAttachmentSpec {
        val pages = o.getJSONArray("pages").let { a -> (0 until a.length()).map { a.getString(it) } }
        require(pages.isNotEmpty()) { "Attachment has no text" }
        val range = o.optJSONArray("range")?.let { it.getInt(0)..it.getInt(1) }
        return EvalAttachmentSpec(o.getString("kind"), o.optString("name", "document"), pages, range, o.optBoolean("summary", false),
            o.optString("file", "").ifBlank { null })
    }

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
}
