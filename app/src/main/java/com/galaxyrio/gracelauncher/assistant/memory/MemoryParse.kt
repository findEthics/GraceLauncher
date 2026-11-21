package com.galaxyrio.gracelauncher.assistant.memory

import com.katoaapps.openminilaunch.features.calendar.engine.CalendarPhraseEngine
import com.katoaapps.openminilaunch.features.calendar.model.CalendarParseRequest
import com.katoaapps.openminilaunch.features.calendar.model.CalendarParseResult
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal data class RuleResult(val type: MemoryType, val occurredAt: Long?)

private val PREFERENCE_CUES = Regex(
    "\\b(?:i\\s+(?:like|prefer|hate|love|dislike)|ich\\s+(?:mag|bevorzuge|liebe|hasse))\\b",
    RegexOption.IGNORE_CASE,
)
private val PLACE_CUES = Regex(
    "\\b(?:is\\s+at|parked|located|lives?\\s+in|liegt|liegen|steht|stehen|parkt|parken)\\b",
    RegexOption.IGNORE_CASE,
)

/** Rules only. A "when" from CalendarPhraseEngine (English only, approved) → event with the full resolved instant. */
internal fun classifyMemory(text: String, now: ZonedDateTime): RuleResult {
    val parsed = CalendarPhraseEngine.parse(
        CalendarParseRequest(text = text, defaultTitle = text, languageTag = "en-US", now = now),
    )
    val start = (parsed as? CalendarParseResult.Success)?.draft?.startMillis
    if (start != null) return RuleResult(MemoryType.EVENT, start)
    return when {
        PREFERENCE_CUES.containsMatchIn(text) -> RuleResult(MemoryType.PREFERENCE, null)
        PLACE_CUES.containsMatchIn(text) -> RuleResult(MemoryType.PLACE, null)
        else -> RuleResult(MemoryType.FACT, null)
    }
}

internal data class SubjectJson(val subject: String, val type: MemoryType?)

private val MODEL_TYPES = setOf(MemoryType.FACT, MemoryType.PREFERENCE, MemoryType.PLACE, MemoryType.NOTE)

/** Strict: only `subject` (≤6 words, ≤200 chars, no control chars) and, for rule-type FACT, `type`. Nothing else. */
internal fun validateSubjectJson(raw: String, rulesType: MemoryType): SubjectJson? {
    val map = parseFlatStringJson(raw) ?: return null
    if (!setOf("subject", "type").containsAll(map.keys)) return null
    val subject = map["subject"]?.trim() ?: return null
    if (subject.isEmpty() || subject.length > 200 || subject.any { it < ' ' }) return null
    if (subject.split(Regex("\\s+")).size > 6) return null
    val type = if (rulesType == MemoryType.FACT && "type" in map) {
        MemoryType.fromWire(map["type"])?.takeIf { it in MODEL_TYPES } ?: return null
    } else null
    return SubjectJson(subject, type)
}

/** First 4 content words (EN+DE stopwords removed); never blank. */
internal fun fallbackSubject(text: String): String =
    contentWords(text).take(4).joinToString(" ").ifEmpty { "note" }

internal fun subjectPrompt(text: String, askType: Boolean): String =
    "Give a short subject (at most 6 words) for this note. " +
        (if (askType) "Also give its type: fact, preference or place. " else "") +
        "Reply with only JSON: " + (if (askType) """{"subject":"...","type":"..."}""" else """{"subject":"..."}""") +
        "\nNote: $text"

/** Body stays verbatim. [infer] is the tool-free, greedy local-model call; null/invalid/timeout/throw → fallback subject. */
internal suspend fun parseRemember(
    text: String,
    now: ZonedDateTime,
    infer: suspend (String) -> String?,
    timeoutMs: Long = 8_000,
): MemoryDraft {
    val rules = classifyMemory(text, now)
    val reply = try {
        withTimeoutOrNull(timeoutMs) { infer(subjectPrompt(text, rules.type == MemoryType.FACT)) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    val valid = reply?.let { validateSubjectJson(it, rules.type) }
    return MemoryDraft(valid?.type ?: rules.type, valid?.subject ?: fallbackSubject(text), text, rules.occurredAt)
}

/** Scanner for flat `{"k":"v",...}` objects of strings only; any deviation (non-string, dup key, bad escape) → null. */
private class FlatJson(private val raw: String) {
    var i = 0
    fun ws() { while (i < raw.length && raw[i] in " \t\r\n") i++ }
    fun atEnd(): Boolean { ws(); return i == raw.length }
    private fun str(): String? {
        if (raw.getOrNull(i) != '"') return null
        i++
        val sb = StringBuilder()
        while (i < raw.length) {
            val c = raw[i++]
            when {
                c == '"' -> return sb.toString()
                c < ' ' -> return null
                c != '\\' -> sb.append(c)
                else -> when (val e = raw.getOrNull(i++)) {
                    '"', '\\', '/' -> sb.append(e)
                    'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                    'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                    'u' -> {
                        val hex = raw.substring(i, minOf(i + 4, raw.length))
                        if (hex.length < 4) return null
                        sb.append((hex.toIntOrNull(16) ?: return null).toChar()); i += 4
                    }
                    else -> return null
                }
            }
        }
        return null
    }
    fun obj(): Map<String, String>? {
        ws()
        if (raw.getOrNull(i) != '{') return null
        i++
        val out = LinkedHashMap<String, String>()
        ws()
        if (raw.getOrNull(i) == '}') i++ else while (true) {
            ws(); val k = str() ?: return null
            ws(); if (raw.getOrNull(i) != ':') return null
            i++; ws(); val v = str() ?: return null
            if (out.put(k, v) != null) return null
            ws()
            val c = raw.getOrNull(i++)
            if (c == '}') break
            if (c != ',') return null
        }
        return out
    }
    /** Consumes any JSON value syntactically; false on a syntax error. Numbers are matched loosely: items holding them are dropped anyway. */
    private fun skip(depth: Int = 0): Boolean {
        if (depth > 8) return false
        ws()
        when (raw.getOrNull(i)) {
            '"' -> return str() != null
            '{' -> {
                i++; ws()
                if (raw.getOrNull(i) == '}') { i++; return true }
                while (true) {
                    ws(); if (str() == null) return false
                    ws(); if (raw.getOrNull(i++) != ':') return false
                    if (!skip(depth + 1)) return false
                    ws()
                    when (raw.getOrNull(i++)) { '}' -> return true; ',' -> Unit; else -> return false }
                }
            }
            '[' -> {
                i++; ws()
                if (raw.getOrNull(i) == ']') { i++; return true }
                while (true) {
                    if (!skip(depth + 1)) return false
                    ws()
                    when (raw.getOrNull(i++)) { ']' -> return true; ',' -> Unit; else -> return false }
                }
            }
            else -> {
                val m = LITERAL.matcher(raw).region(i, raw.length)
                if (!m.lookingAt()) return false
                i = m.end()
                return true
            }
        }
    }

    /** [Item.map] null = well-formed JSON but not a usable item (non-object, non-string/non-null member, duplicate key). Syntax error → null. */
    private class Item(val map: Map<String, String>?)

    private fun item(): Item? {
        ws()
        if (raw.getOrNull(i) != '{') return if (skip()) Item(null) else null
        i++
        val out = LinkedHashMap<String, String>()
        val seen = HashSet<String>()
        var ok = true
        ws()
        if (raw.getOrNull(i) == '}') { i++; return Item(out) }
        while (true) {
            ws(); val k = str() ?: return null
            ws(); if (raw.getOrNull(i) != ':') return null
            i++; ws()
            if (!seen.add(k)) ok = false
            if (raw.getOrNull(i) == '"') { val v = str() ?: return null; out[k] = v }
            else {
                val start = i
                if (!skip(1)) return null
                if (raw.substring(start, i) != "null") ok = false // JSON null = absent
            }
            ws()
            val c = raw.getOrNull(i++)
            if (c == '}') break
            if (c != ',') return null
        }
        return Item(out.takeIf { ok })
    }

    /** `[ item, ... ]`: null on a syntax error, else one entry per item (null entry = unusable item). */
    fun items(): List<Map<String, String>?>? {
        ws()
        if (raw.getOrNull(i) != '[') return null
        i++
        val out = mutableListOf<Map<String, String>?>()
        ws()
        if (raw.getOrNull(i) == ']') { i++; return out }
        while (true) {
            out += (item() ?: return null).map
            ws()
            val c = raw.getOrNull(i++)
            if (c == ']') return out
            if (c != ',') return null
        }
    }
}

private val LITERAL = java.util.regex.Pattern.compile("-?\\d+(\\.\\d+)?([eE][+-]?\\d+)?|true|false|null")

/** Flat object of strings only; any deviation (trailing text, non-string, dup key) → null. */
private fun parseFlatStringJson(raw: String): Map<String, String>? =
    FlatJson(raw).run { obj()?.takeIf { atEnd() } }

/** Array of items; JSON null members count as absent, unusable items are null entries; syntax errors → null. */
internal fun parseTolerantJsonArray(raw: String): List<Map<String, String>?>? =
    FlatJson(raw).run { items()?.takeIf { atEnd() } }
