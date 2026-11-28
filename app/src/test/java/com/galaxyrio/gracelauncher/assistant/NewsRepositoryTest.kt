package com.galaxyrio.gracelauncher.assistant

import com.galaxyrio.gracelauncher.assistant.NewsFixtures.T0
import com.galaxyrio.gracelauncher.assistant.NewsFixtures.feedA
import com.galaxyrio.gracelauncher.assistant.NewsFixtures.feedB
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class NewsRepositoryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var now = T0
    private val calls = AtomicInteger()
    private val store = NewsFixtures.MemoryStore()
    private var fetch: suspend (NewsFeed) -> String = { f ->
        NewsFixtures.rss(now, Triple("Story from ${f.id}", "desc", 5), tag = f.id)
    }
    private fun repo(deadlineMs: Long = NewsRepository.FEED_DEADLINE_MS) =
        NewsRepository(store, { listOf(feedA, feedB) }, { f -> calls.incrementAndGet(); fetch(f) }, { now }, scope, deadlineMs)
    @After fun stop() = scope.cancel()

    @Test fun emptyArchiveRefreshesAllFeedsOnceAndIsFresh() = runBlocking {
        val r = repo().ensureFresh(1_000)
        assertEquals(2, calls.get()); assertTrue(r.fresh); assertEquals(T0, r.updatedAtMs)
        assertEquals(setOf("Story from a", "Story from b"), r.items.map { it.title }.toSet())
        assertEquals(1, store.writes)
    }

    @Test fun ttlSkipsFetchWhenFreshThenRefetchesAfter30Min() = runBlocking {
        val repo = repo(); repo.ensureFresh(1_000)
        now += 29 * 60_000; repo.ensureFresh(1_000); assertEquals(2, calls.get())
        now += 2 * 60_000; repo.ensureFresh(1_000); assertEquals(4, calls.get())
    }

    @Test fun concurrentEnsureAndPrefetchShareOneRefresh() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        fetch = { f -> gate.await(); NewsFixtures.rss(now, Triple("S ${f.id}", "d", 1), tag = f.id) }
        val repo = repo()
        repo.prefetchIfStale()
        val a = async(Dispatchers.Default) { repo.ensureFresh(5_000) }
        val b = async(Dispatchers.Default) { repo.ensureFresh(5_000) }
        delay(100); gate.complete(Unit)
        assertTrue(a.await().fresh); assertTrue(b.await().fresh)
        assertEquals(2, calls.get()) // one fetch per feed, not per caller
    }

    @Test fun partialFailureStillRefreshes() = runBlocking {
        fetch = { f -> if (f.id == "a") throw IOException("down") else NewsFixtures.rss(now, Triple("Only B", "d", 1), tag = "b") }
        val r = repo().ensureFresh(1_000)
        assertTrue(r.fresh); assertEquals(listOf("Only B"), r.items.map { it.title })
        assertEquals(1, r.feedsFailed); assertEquals(1, r.feedsOk)
    }

    @Test fun totalFailureKeepsOldArchiveAsCached() = runBlocking {
        val repo = repo(); repo.ensureFresh(1_000)
        fetch = { throw IOException("offline") }; now += 40 * 60_000
        val r = repo.ensureFresh(1_000)
        assertFalse(r.fresh); assertEquals(T0, r.updatedAtMs); assertEquals(2, r.items.size)
        assertEquals(1, store.writes) // nothing new persisted
    }

    @Test fun totalFailureWithEmptyArchiveIsEmptyNotFresh() = runBlocking {
        fetch = { throw IOException("offline") }
        val r = repo().ensureFresh(1_000)
        assertFalse(r.fresh); assertTrue(r.items.isEmpty())
    }

    @Test fun slowRefreshIsNotWaitedForBeyondMaxWait() = runBlocking {
        fetch = { awaitCancellation() }
        val started = System.nanoTime()
        val r = repo().ensureFresh(150)
        assertFalse(r.fresh)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
    }

    @Test fun archiveLoadsFromStoreAndIsFreshWithoutFetch() = runBlocking {
        store.archive = NewsArchive.EMPTY.merge(listOf(NewsItem("a", "P", "T", "https://x.example/1", "d", T0, T0)), T0)
        val r = repo().ensureFresh(1_000)
        assertTrue(r.fresh); assertEquals(0, calls.get()); assertEquals(1, r.items.size)
    }

    @Test fun cancelledWaiterDoesNotCancelSharedRefresh() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        fetch = { f -> gate.await(); NewsFixtures.rss(now, Triple("S", "d", 1), tag = f.id) }
        val repo = repo()
        val waiter = launch(Dispatchers.Default) { repo.ensureFresh(10_000) }
        delay(100); waiter.cancelAndJoin(); gate.complete(Unit)
        val r = repo.ensureFresh(5_000)
        assertTrue(r.fresh); assertEquals(2, calls.get())
    }

    @Test fun feedBlockedInNonCancellableIoStillTimesOutAtDeadline() = runBlocking {
        fetch = { f -> if (f.id == "a") withContext(Dispatchers.IO) { Thread.sleep(3_000); "<rss/>" } else NewsFixtures.rss(now, Triple("Only B", "d", 1), tag = "b") }
        val started = System.nanoTime()
        val repo = repo(deadlineMs = 300); val r = repo.ensureFresh(5_000)
        assertTrue("took ${(System.nanoTime() - started) / 1_000_000} ms", (System.nanoTime() - started) / 1_000_000 < 1_500)
        assertTrue(r.fresh); assertEquals("TIMEOUT", repo.lastOutcomes.first { it.feedId == "a" }.reason)
    }

    @Test fun feedDeadlineIs3500Ms() = assertEquals(3_500L, NewsRepository.FEED_DEADLINE_MS)

    @Test fun hungFeedTimesOutWhileOthersMergeAndRefreshIsFresh() = runBlocking {
        fetch = { f -> if (f.id == "a") awaitCancellation() else NewsFixtures.rss(now, Triple("Only B", "d", 1), tag = "b") }
        val repo = repo(deadlineMs = 300)
        val started = System.nanoTime()
        val r = repo.ensureFresh(5_000)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
        assertTrue(r.fresh); assertEquals(listOf("Only B"), r.items.map { it.title })
        val out = repo.lastOutcomes.associateBy { it.feedId }
        assertEquals("TIMEOUT", out.getValue("a").reason); assertNull(out.getValue("b").reason)
        assertTrue(out.getValue("a").durationMs >= 250)
    }

    @Test fun failureReasonsAreRecordedPerFeedAndReplacedByNextRefresh() = runBlocking {
        val repo = repo()
        fetch = { f -> if (f.id == "a") throw NewsFetchException("HTTP_503") else "<html>not a feed</html>" }
        repo.ensureFresh(1_000)
        assertEquals(mapOf("a" to "HTTP_503", "b" to "PARSE"), repo.lastOutcomes.associate { it.feedId to it.reason })
        now += 40 * 60_000
        fetch = { f -> if (f.id == "a") "<rss><channel></channel></rss>" else throw java.net.SocketTimeoutException() }
        repo.ensureFresh(1_000)
        assertEquals(mapOf("a" to "EMPTY", "b" to "TIMEOUT"), repo.lastOutcomes.associate { it.feedId to it.reason })
        now += 40 * 60_000
        fetch = { f -> NewsFixtures.rss(now, Triple("S", "d", 1), tag = f.id) }
        repo.ensureFresh(1_000)
        assertTrue(repo.lastOutcomes.all { it.reason == null }); assertEquals(2, repo.lastOutcomes.size)
    }

    @Test fun archiveItemsOlderThan72hAreNotReturnedEvenWhenRefreshFails() = runBlocking {
        val old = NewsItem("a", "P", "Old", "https://x.example/old", "d", T0 - 10 * 86_400_000L, T0 - 10 * 86_400_000L)
        val recent = NewsItem("a", "P", "Recent", "https://x.example/new", "d", T0 - 3_600_000L, T0 - 3_600_000L)
        store.archive = NewsArchive(listOf(old, recent), T0 - 3_600_000L)
        fetch = { throw IOException("offline") }
        val r = repo().ensureFresh(1_000)
        assertEquals(listOf("Recent"), r.items.map { it.title })
    }

    @Test fun atMost8FeedsAreFetchedConcurrently() = runBlocking {
        val many = (1..20).map { NewsFeed("f$it", "P$it", "https://f$it.example/rss") }
        val running = AtomicInteger(); val peak = AtomicInteger()
        val r = NewsRepository(store, { many }, { f ->
            peak.accumulateAndGet(running.incrementAndGet()) { a, b -> maxOf(a, b) }
            delay(50); running.decrementAndGet()
            NewsFixtures.rss(now, Triple("S ${f.id}", "d", 1), tag = f.id)
        }, { now }, scope)
        val res = r.ensureFresh(10_000)
        assertEquals(20, res.items.size); assertTrue("peak ${peak.get()}", peak.get() in 2..8)
    }

    @Test fun itemsMergeIncrementallyAndWaiterGetsPartialWhileRefreshContinues() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        fetch = { f -> if (f.id == "b") { gate.await() }; NewsFixtures.rss(now, Triple("S ${f.id}", "d", 1), tag = f.id) }
        val repo = repo()
        val partial = repo.ensureFresh(300)
        assertEquals(listOf("S a"), partial.items.map { it.title }); assertFalse(partial.fresh) // answered before the refresh finished
        gate.complete(Unit)
        val done = repo.ensureFresh(5_000)
        assertTrue(done.fresh); assertEquals(setOf("S a", "S b"), done.items.map { it.title }.toSet())
        assertEquals(2, calls.get()); assertEquals(1, store.writes) // one persisted write, shared refresh was not cancelled
    }

    @Test fun activeSetChangeMakesArchiveStaleAndInactiveFeedItemsAreFiltered() = runBlocking {
        var active = listOf(feedA, feedB)
        val repo = NewsRepository(store, { active }, { f -> calls.incrementAndGet(); fetch(f) }, { now }, scope)
        repo.ensureFresh(1_000); assertEquals(2, calls.get())
        repo.ensureFresh(1_000); assertEquals(2, calls.get()) // unchanged set: fresh
        active = listOf(feedA)
        val r = repo.ensureFresh(1_000)
        assertEquals(3, calls.get()) // refreshed because the active set changed
        assertEquals(listOf("Story from a"), r.items.map { it.title }); assertTrue(r.fresh)
    }

    @Test fun inactiveFeedItemsAreExcludedBeforeAnyRefresh() = runBlocking {
        val gate = CompletableDeferred<Unit>(); fetch = { gate.await(); "" }
        store.archive = NewsArchive(listOf(NewsItem("a", "P", "A", "https://x.example/1", "d", T0, T0), NewsItem("zz", "P", "Z", "https://x.example/2", "d", T0, T0)), T0, setOf("a", "zz"))
        val r = repo().ensureFresh(100)
        assertEquals(listOf("A"), r.items.map { it.title }); assertFalse(r.fresh)
        gate.complete(Unit); Unit
    }

    @Test fun oneOffFeedsAreFetchedForThisCallOnlyAndDoNotStampTheArchive() = runBlocking {
        val jp = NewsFeed("jp", "JP", "https://jp.example/rss", NewsRegion.JAPAN, setOf(NewsTopic.TOP), true)
        val repo = repo(); repo.ensureFresh(1_000); val before = calls.get()
        val r = repo.ensureFresh(1_000, listOf(jp))
        assertEquals(before + 1, calls.get()); assertTrue(r.items.any { it.feedId == "jp" }); assertTrue(jp.id in r.feeds)
        assertTrue(repo.ensureFresh(1_000).items.none { it.feedId == "jp" }) // not active, so excluded later
    }
}
