package com.galaxyrio.gracelauncher.assistant

import android.util.AtomicFile
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Rolling 72 h headline archive (RAM value; persisted by a [NewsStore]). */
/** [feedIds]: the active feed ids at the last completed refresh (null = unknown, e.g. an older file). */
internal data class NewsArchive(val items: List<NewsItem>, val lastRefreshMs: Long, val feedIds: Set<String>? = null) {
    /** Newer fetches overwrite; items older than 72 h are pruned; newest 3,000 kept. */
    fun merge(fresh: List<NewsItem>, nowMs: Long): NewsArchive {
        val byLink = LinkedHashMap<String, NewsItem>()
        for (item in items) byLink[normalizeLink(item.link)] = item
        for (item in fresh) {
            val key = normalizeLink(item.link)
            // An undated item is stamped with its fetch time; keep its first-seen time so it does not look new on every refresh.
            val old = byLink[key]
            byLink[key] = if (old != null && item.publishedAtMs == item.fetchedAtMs) item.copy(publishedAtMs = old.publishedAtMs) else item
        }
        val kept = byLink.values.filter { it.publishedAtMs >= nowMs - MAX_AGE_MS }.sortedByDescending { it.publishedAtMs }.take(MAX_ITEMS)
        return NewsArchive(kept, nowMs, feedIds)
    }

    fun toJson(): String = JSONObject().put("lastRefreshMs", lastRefreshMs).apply { feedIds?.let { put("ids", JSONArray(it.toList())) } }.put("items", JSONArray().also { array ->
        items.forEach { array.put(JSONObject().put("f", it.feedId).put("p", it.publisher).put("t", it.title)
            .put("l", it.link).put("d", it.description).put("pa", it.publishedAtMs).put("fa", it.fetchedAtMs)) }
    }).toString()

    companion object {
        const val MAX_AGE_MS = 72 * 3_600_000L
        const val MAX_ITEMS = 3000
        val EMPTY = NewsArchive(emptyList(), 0)

        fun fromJson(json: String): NewsArchive = try {
            val root = JSONObject(json)
            val array = root.getJSONArray("items")
            NewsArchive((0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                NewsItem(o.getString("f"), o.getString("p"), o.getString("t"), o.getString("l"), o.getString("d"),
                    o.getLong("pa"), o.getLong("fa"))
            }, root.getLong("lastRefreshMs"), root.optJSONArray("ids")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() })
        } catch (_: Exception) { EMPTY }

        private val LINK = Regex("^(https?)://([^/?#]+)([^?#]*)(?:\\?([^#]*))?(?:#.*)?$", RegexOption.IGNORE_CASE)
        private val TRACKING = Regex("^(utm_.*|at_.*|maca)$", RegexOption.IGNORE_CASE)

        /** Lowercase scheme/host, no fragment, tracking params (utm_*, BBC at_*, DW maca) or trailing slash. */
        fun normalizeLink(link: String): String {
            val m = LINK.matchEntire(link.trim()) ?: return link.trim()
            val path = m.groupValues[3].trimEnd('/').ifEmpty { "/" }
            val query = m.groupValues[4].split('&').filter { it.isNotEmpty() && !TRACKING.matches(it.substringBefore('=')) }
            return m.groupValues[1].lowercase(Locale.ROOT) + "://" + m.groupValues[2].lowercase(Locale.ROOT) + path +
                (if (query.isEmpty()) "" else "?" + query.joinToString("&"))
        }
    }
}

internal interface NewsStore {
    suspend fun read(): NewsArchive
    suspend fun write(archive: NewsArchive)
}

/** `noBackupFilesDir/news/archive.json`, atomic writes; a corrupt or missing file reads as empty. */
internal class FileNewsStore(file: File) : NewsStore {
    private val atomic = AtomicFile(file)
    private val mutex = Mutex()
    override suspend fun read(): NewsArchive = withContext(Dispatchers.IO) {
        mutex.withLock { runCatching { NewsArchive.fromJson(atomic.readFully().toString(Charsets.UTF_8)) }.getOrDefault(NewsArchive.EMPTY) }
    }
    override suspend fun write(archive: NewsArchive) = withContext(Dispatchers.IO) {
        mutex.withLock {
            atomic.baseFile.parentFile?.mkdirs()
            val out = atomic.startWrite()
            try { out.write(archive.toJson().toByteArray(Charsets.UTF_8)); atomic.finishWrite(out) } catch (e: Exception) { atomic.failWrite(out); throw e }
        }
    }
}
