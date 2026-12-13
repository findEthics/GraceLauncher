package com.galaxyrio.gracelauncher.assistant.eval

import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Never a silent fallback: a miss without live access is an infra error that invalidates the evaluation. */
internal class ReplayMissException(val kind: String, val key: String) : Exception("replay miss: $kind $key")

/** One Tavily credit per live search (current requests are `search_depth=basic`); Wikipedia is free (0). */
internal data class LedgerEntry(val kind: String, val key: String, val credits: Int)

/** Network behind a replay store. Only handed in by a live-budget run; the Tavily key stays inside the implementation. */
internal interface LiveFetcher {
    suspend fun tavily(requestJson: String): String
    suspend fun wikipedia(url: String, maxDecodedBytes: Int): String
}

internal object ReplayKeys {
    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun norm(text: String) = text.trim().replace(Regex("\\s+"), " ").lowercase()

    /** Query + topic + time_range + country + search_depth + chunks_per_source + include_answer; `max_results` is not part of the key. */
    fun tavily(requestJson: String): String {
        val o = JSONObject(requestJson)
        fun field(name: String) = if (o.has(name)) norm(o.get(name).toString()) else "-"
        return sha(listOf("query", "topic", "time_range", "country", "search_depth", "chunks_per_source", "include_answer")
            .joinToString("|") { if (it == "query") norm(o.optString("query")) else field(it) })
    }

    fun maxResults(requestJson: String): Int = JSONObject(requestJson).optInt("max_results", Int.MAX_VALUE)

    /** Lowercase scheme and host, no fragment, sorted query parameters. */
    fun wikipedia(url: String): String {
        val noFragment = url.trim().substringBefore('#')
        val base = noFragment.substringBefore('?')
        val query = noFragment.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.sorted().joinToString("&")
        val scheme = base.substringBefore("://").lowercase()
        val rest = base.substringAfter("://")
        val host = rest.substringBefore('/').lowercase()
        return sha("$scheme://$host/${rest.substringAfter('/', "")}?$query")
    }
}

internal class RecordedSearch(val maxResults: Int, val body: String)

/** In-memory recordings of one replay store (frozen or overlay). */
internal class ReplayLayer {
    val tavily = HashMap<String, RecordedSearch>()
    val wikipedia = HashMap<String, String>()

    fun putTavily(requestJson: String, body: String) {
        val key = ReplayKeys.tavily(requestJson)
        val max = ReplayKeys.maxResults(requestJson)
        if ((tavily[key]?.maxResults ?: -1) <= max) tavily[key] = RecordedSearch(max, body)
    }

    fun putWikipedia(url: String, body: String) { wikipedia[ReplayKeys.wikipedia(url)] = body }

    /** A smaller `max_results` is served by truncating a larger recording; a larger one is a miss. */
    fun getTavily(requestJson: String): String? {
        val recorded = tavily[ReplayKeys.tavily(requestJson)] ?: return null
        val wanted = ReplayKeys.maxResults(requestJson)
        if (wanted > recorded.maxResults) return null
        val root = JSONObject(recorded.body)
        val results = root.optJSONArray("results") ?: return recorded.body
        if (wanted >= results.length()) return recorded.body
        root.put("results", JSONArray().also { out -> for (i in 0 until wanted) out.put(results.get(i)) })
        return root.toString()
    }

    fun getWikipedia(url: String): String? = wikipedia[ReplayKeys.wikipedia(url)]
}

/** On-disk layer: `tavily/<key>.json` ({max_results, body}) and `wikipedia/<key>.json` ({body}). */
internal object ReplayFiles {
    fun load(dir: File): ReplayLayer = ReplayLayer().also { layer ->
        File(dir, "tavily").listFiles { f -> f.extension == "json" }?.forEach {
            val o = JSONObject(it.readText())
            layer.tavily[it.nameWithoutExtension] = RecordedSearch(o.getInt("max_results"), o.getString("body"))
        }
        File(dir, "wikipedia").listFiles { f -> f.extension == "json" }?.forEach {
            layer.wikipedia[it.nameWithoutExtension] = JSONObject(it.readText()).getString("body")
        }
    }

    fun writeTavily(dir: File, key: String, maxResults: Int, body: String) = write(File(dir, "tavily"), key,
        JSONObject().put("max_results", maxResults).put("body", body))

    fun writeWikipedia(dir: File, key: String, body: String) = write(File(dir, "wikipedia"), key, JSONObject().put("body", body))

    private fun write(folder: File, key: String, json: JSONObject) {
        folder.mkdirs()
        val tmp = File(folder, "$key.tmp")
        tmp.writeText(json.toString())
        tmp.renameTo(File(folder, "$key.json"))
    }
}

/**
 * Frozen recordings win over the overlay; a miss is fetched live (and recorded) only for a Tavily call within [liveBudget]
 * or any Wikipedia call when [live] is passed. Everything else throws [ReplayMissException].
 */
internal class ReplayStore(
    private val frozen: ReplayLayer,
    val overlay: ReplayLayer = ReplayLayer(),
    private val overlayDir: File? = null,
    private val live: LiveFetcher? = null,
    private val liveBudget: Int = 0,
    private val ledger: (LedgerEntry) -> Unit = {},
) {
    var misses = 0; private set
    var liveTavilyCalls = 0; private set

    suspend fun tavily(requestJson: String): String {
        frozen.getTavily(requestJson)?.let { return it }
        overlay.getTavily(requestJson)?.let { return it }
        val key = ReplayKeys.tavily(requestJson)
        if (live == null || liveTavilyCalls >= liveBudget) { misses++; throw ReplayMissException("tavily", key) }
        liveTavilyCalls++
        val body = live.tavily(requestJson)
        overlay.putTavily(requestJson, body)
        overlayDir?.let { ReplayFiles.writeTavily(it, key, ReplayKeys.maxResults(requestJson), body) }
        ledger(LedgerEntry("tavily", key, 1))
        return body
    }

    suspend fun wikipedia(url: String, maxDecodedBytes: Int): String {
        frozen.getWikipedia(url)?.let { return it }
        overlay.getWikipedia(url)?.let { return it }
        val key = ReplayKeys.wikipedia(url)
        if (live == null) { misses++; throw ReplayMissException("wikipedia", key) }
        val body = live.wikipedia(url, maxDecodedBytes)
        overlay.putWikipedia(url, body)
        overlayDir?.let { ReplayFiles.writeWikipedia(it, key, body) }
        ledger(LedgerEntry("wikipedia", key, 0))
        return body
    }
}
