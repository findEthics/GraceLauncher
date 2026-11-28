package com.galaxyrio.gracelauncher.assistant

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock

/** [fresh]: the archive was refreshed within the TTL; otherwise [items] are whatever the archive holds (possibly none). */
internal data class NewsResult(
    val items: List<NewsItem>, val updatedAtMs: Long, val fresh: Boolean, val feedsOk: Int, val feedsFailed: Int,
    /** Feed id → feed for every feed whose items are in [items] (active + one-off), for region/topic tags. */
    val feeds: Map<String, NewsFeed> = emptyMap(),
)

/** [reason] is null on success, else `TIMEOUT`, `HTTP_<code>`, `REDIRECT`, `TOO_LARGE`, `PARSE`, `EMPTY` or `NETWORK`. In-memory only. */
internal data class FeedOutcome(val feedId: String, val reason: String?, val durationMs: Long)

/** Fetch failure with a stable [reason] (see [FeedOutcome]). */
internal class NewsFetchException(val reason: String) : java.io.IOException(reason)

/**
 * Archive + refresh-if-stale. One refresh runs at a time in [scope] (prefetch and queries share it); a waiter that is
 * cancelled or times out leaves the refresh running so its result is still persisted.
 */
internal class NewsRepository(
    private val store: NewsStore,
    /** Read at refresh start so settings changes (another activity) take effect. */
    private val activeFeeds: () -> List<NewsFeed>,
    private val fetch: suspend (NewsFeed) -> String,
    private val now: () -> Long,
    private val scope: CoroutineScope,
    private val feedDeadlineMs: Long = FEED_DEADLINE_MS,
) {
    private val lock = Mutex()
    private var archive: NewsArchive? = null
    private var inFlight: Deferred<Unit>? = null
    /** Per-feed outcomes of the latest refresh (replaced each time). */
    @Volatile internal var lastOutcomes: List<FeedOutcome> = emptyList(); private set
    internal val lastOk get() = lastOutcomes.count { it.reason == null }
    internal val lastFailed get() = lastOutcomes.size - lastOk

    private fun activeIds() = activeFeeds().map { it.id }.toSet()
    private fun isFresh(a: NewsArchive) = now() - a.lastRefreshMs in 0 until TTL_MS
    /** Fresh and refreshed for the current feed selection (an archive without a recorded set is trusted). */
    private fun isCurrent(a: NewsArchive) = isFresh(a) && (a.feedIds == null || a.feedIds == activeIds())
    private suspend fun loadedLocked(): NewsArchive = archive ?: store.read().also { archive = it }
    private suspend fun loaded(): NewsArchive = lock.withLock { loadedLocked() }

    /** Benchmark hook: makes the in-RAM archive look stale without touching its items. */
    internal suspend fun forceStale() { lock.withLock { archive = loadedLocked().copy(lastRefreshMs = 0) } }

    /** Fire-and-forget (chip/slash selection): refreshes only a stale archive. */
    fun prefetchIfStale() { scope.launch { startRefreshIfStale() } }

    internal fun activeFeedList() = activeFeeds()

    /** The running refresh, a new one if the archive is stale, or null when fresh. */
    private suspend fun startRefreshIfStale(): Deferred<Unit>? = lock.withLock {
        if (isCurrent(loadedLocked())) return@withLock null
        inFlight?.takeIf { it.isActive } ?: scope.async(Dispatchers.Default) { refresh() }.also { inFlight = it }
    }

    /**
     * Waits up to [maxWaitMs] for a refresh. [oneOff] catalog feeds (a region the user has not selected) are fetched for this call only
     * and their items are included in the result; the selection is not changed.
     */
    suspend fun ensureFresh(maxWaitMs: Long, oneOff: List<NewsFeed> = emptyList()): NewsResult {
        val refresh = startRefreshIfStale()
        withTimeoutOrNull(maxWaitMs) {
            coroutineScope {
                val extra = if (oneOff.isEmpty()) null else async { runCatching { fetchOneOff(oneOff) }.onFailure { if (it is CancellationException) throw it } }
                refresh?.let { runCatching { it.await() }.onFailure { e -> if (e is CancellationException) throw e } }
                extra?.await()
            }
        }
        val a = loaded()
        val feeds = (activeFeeds() + oneOff).associateBy { it.id }
        val items = a.items.filter { it.publishedAtMs >= now() - NewsArchive.MAX_AGE_MS && it.feedId in feeds } // stale or no-longer-active items must not be matched
        return NewsResult(items, a.lastRefreshMs, isCurrent(a), lastOk, lastFailed, feeds)
    }

    private suspend fun fetchOneOff(feeds: List<NewsFeed>) {
        val at = now()
        val parsed = coroutineScope { feeds.map { f -> async(Dispatchers.IO) { fetchOne(f, at).second } }.awaitAll() }.filterNotNull().flatten()
        if (parsed.isEmpty()) return
        lock.withLock {
            val old = loadedLocked()
            val merged = old.merge(parsed, at).copy(lastRefreshMs = old.lastRefreshMs, feedIds = old.feedIds)
            archive = merged
            runCatching { store.write(merged) }
        }
    }

    private suspend fun refresh() {
        val at = now()
        val feeds = activeFeeds()
        val gate = Semaphore(MAX_CONCURRENT)
        val results = coroutineScope {
            feeds.map { feed ->
                async(Dispatchers.IO) {
                    val result = gate.withPermit { fetchOne(feed, at) }
                    // Merge as each feed lands so a waiting turn can answer with what has arrived; the TTL stamp and the write come at the end.
                    result.second?.let { items ->
                        lock.withLock { val old = loadedLocked(); archive = old.merge(items, at).copy(lastRefreshMs = old.lastRefreshMs, feedIds = old.feedIds) }
                    }
                    result.first
                }
            }.awaitAll()
        }
        lastOutcomes = results
        if (lastOk == 0) return // keep the old archive and its old refresh time: it is shown as cached
        lock.withLock {
            val done = loadedLocked().copy(lastRefreshMs = at, feedIds = feeds.map { it.id }.toSet())
            archive = done
            runCatching { store.write(done) } // a write failure must not hide data already in RAM
        }
    }

    /** One feed under a hard total deadline (connect + read + parse); a late feed counts as failed for this refresh. */
    private suspend fun fetchOne(feed: NewsFeed, at: Long): Pair<FeedOutcome, List<NewsItem>?> {
        val start = System.nanoTime()
        var items: List<NewsItem>? = null
        val reason = try {
            // Detached on [scope] so the deadline holds even when a blocking connect/DNS call ignores cancellation; the abandoned job is cancelled and its result dropped.
            // runCatching keeps a failing feed from cancelling a non-supervisor parent scope; the exception is rethrown at the await below.
            val job = scope.async(Dispatchers.IO) { runCatching { fetch(feed).let { it to NewsParser.parse(it, feed, at) } } }
            val body = try { withTimeoutOrNull(feedDeadlineMs) { job.await() }?.getOrThrow() } finally { if (job.isActive) job.cancel() }
            when {
                body == null -> "TIMEOUT"
                body.second.isNotEmpty() -> { items = body.second; null }
                Regex("<(rss|feed|rdf:RDF)\\b", RegexOption.IGNORE_CASE).containsMatchIn(body.first) -> "EMPTY" // valid feed, no usable items
                else -> "PARSE"
            }
        } catch (e: CancellationException) { throw e }
        catch (e: NewsFetchException) { e.reason }
        catch (_: java.net.SocketTimeoutException) { "TIMEOUT" }
        catch (_: Exception) { "NETWORK" }
        return FeedOutcome(feed.id, reason, (System.nanoTime() - start) / 1_000_000) to items
    }

    companion object { const val TTL_MS = 30 * 60_000L; const val FEED_DEADLINE_MS = 3_500L; const val MAX_CONCURRENT = 8 }
}
