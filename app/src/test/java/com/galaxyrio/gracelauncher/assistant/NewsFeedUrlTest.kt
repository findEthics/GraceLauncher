package com.galaxyrio.gracelauncher.assistant

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NewsFeedUrlTest {
    private fun valid(u: String) = NewsFeedUrl.validate(u) is NewsFeedUrl.Result.Valid
    private fun err(u: String) = (NewsFeedUrl.validate(u) as NewsFeedUrl.Result.Invalid).error

    @Test fun acceptsNormalHttps() {
        assertTrue(valid("https://example.com/feed.xml")); assertTrue(valid("  https://www.scmp.com/rss/91/feed/  "))
        assertTrue(valid("https://8.8.8.8/rss")); assertTrue(valid("https://example.com:8443/rss?x=1"))
    }
    @Test fun rejectsBadSchemesHostsAndSizes() {
        assertEquals(NewsFeedUrl.Error.NOT_HTTPS, err("http://example.com/rss")); assertEquals(NewsFeedUrl.Error.NOT_HTTPS, err("ftp://example.com/rss"))
        assertEquals(NewsFeedUrl.Error.INVALID, err("https:///rss")); assertEquals(NewsFeedUrl.Error.INVALID, err("example.com/rss"))
        assertEquals(NewsFeedUrl.Error.INVALID, err("https://user:pw@example.com/rss")); assertEquals(NewsFeedUrl.Error.INVALID, err("https://user@example.com/rss"))
        assertEquals(NewsFeedUrl.Error.INVALID, err("https://example.com/" + "a".repeat(2048))); assertEquals(NewsFeedUrl.Error.INVALID, err(""))
        assertEquals(NewsFeedUrl.Error.INVALID, err("https://exa mple.com/"))
    }
    @Test fun rejectsLocalNamesAndPrivateLiterals() {
        for (u in listOf("https://localhost/rss", "https://a.localhost/rss", "https://x.local/rss", "https://127.0.0.1/rss", "https://10.1.2.3/rss",
            "https://172.16.0.1/rss", "https://172.31.255.1/rss", "https://192.168.1.1/rss", "https://169.254.1.1/rss", "https://0.0.0.0/rss",
            "https://[::1]/rss", "https://[fe80::1]/rss", "https://[fc00::1]/rss", "https://[::ffff:10.0.0.1]/rss"))
            assertEquals(u, NewsFeedUrl.Error.LOCAL, err(u))
        assertTrue(valid("https://172.32.0.1/rss")); assertTrue(valid("https://[2606:4700::1111]/rss"))
        assertEquals(NewsFeedUrl.Error.INVALID, err("https://2130706433/rss"))
    }
    @Test fun normalizationIgnoresCaseDefaultPortFragmentAndTrailingSlash() {
        val a = NewsFeedUrl.normalize("HTTPS://Example.COM:443/Feed/#top")
        assertEquals(a, NewsFeedUrl.normalize("https://example.com/Feed")); assertNotEquals(a, NewsFeedUrl.normalize("https://example.com/feed"))
        assertNotEquals(NewsFeedUrl.normalize("https://example.com:8443/x"), NewsFeedUrl.normalize("https://example.com/x"))
    }

    // --- probe ---
    private val rss = NewsFixtures.rss(NewsFixtures.T0, Triple("T", "d", 1)).replace("<channel>", "<channel><title>My &amp; Feed</title>")
    private fun probe(url: String, vararg responses: Pair<String, RawResponse>): Pair<NewsProbe, List<String>> = runBlocking {
        val seen = mutableListOf<String>(); val map = responses.toMap()
        probeFeed(url, NewsFixtures.T0) { u -> seen += u; map[u] ?: throw java.io.IOException("down") } to seen
    }
    @Test fun probeSucceedsWithTitleFromFeed() {
        val (r, _) = probe("https://f.example/rss", "https://f.example/rss" to RawResponse(200, null, rss))
        assertEquals(NewsProbe.Success("https://f.example/rss", "My & Feed"), r)
    }
    @Test fun probeTitleFallsBackToHost() {
        val (r, _) = probe("https://f.example/rss", "https://f.example/rss" to RawResponse(200, null, NewsFixtures.rss(NewsFixtures.T0, Triple("T", "d", 1))))
        assertEquals(NewsProbe.Success("https://f.example/rss", "f.example"), r)
    }
    @Test fun probeFollowsOneValidatedRedirectAndSavesFinalUrl() {
        val (r, seen) = probe("https://f.example/rss", "https://f.example/rss" to RawResponse(301, "https://g.example/new.xml", null), "https://g.example/new.xml" to RawResponse(200, null, rss))
        assertEquals(NewsProbe.Success("https://g.example/new.xml", "My & Feed"), r); assertEquals(2, seen.size)
        val (rel, _) = probe("https://f.example/a/rss", "https://f.example/a/rss" to RawResponse(302, "/b/rss", null), "https://f.example/b/rss" to RawResponse(200, null, rss))
        assertEquals("https://f.example/b/rss", (rel as NewsProbe.Success).url)
    }
    @Test fun probeRejectsUnsafeOrSecondRedirects() {
        val (http, seen1) = probe("https://f.example/rss", "https://f.example/rss" to RawResponse(307, "http://g.example/x", null))
        assertEquals(NewsProbe.Failure(NewsProbe.Reason.NOT_HTTPS), http); assertEquals(1, seen1.size)
        assertEquals(NewsProbe.Failure(NewsProbe.Reason.LOCAL), probe("https://f.example/rss", "https://f.example/rss" to RawResponse(308, "https://10.0.0.1/x", null)).first)
        val (second, seen2) = probe("https://f.example/rss", "https://f.example/rss" to RawResponse(301, "https://g.example/x", null), "https://g.example/x" to RawResponse(301, "https://h.example/x", null))
        assertEquals(NewsProbe.Failure(NewsProbe.Reason.FETCH_FAILED), second); assertEquals(2, seen2.size)
    }
    @Test fun probeRejectsNonFeedsAndFailuresWithoutNetworkForInvalidUrls() {
        assertEquals(NewsProbe.Failure(NewsProbe.Reason.NOT_A_FEED), probe("https://f.example/x", "https://f.example/x" to RawResponse(200, null, "<html>hi</html>")).first)
        assertEquals(NewsProbe.Failure(NewsProbe.Reason.NOT_A_FEED), probe("https://f.example/x", "https://f.example/x" to RawResponse(200, null, "<rss><channel><title>t</title></channel></rss>")).first)
        assertEquals(NewsProbe.Failure(NewsProbe.Reason.FETCH_FAILED), probe("https://f.example/x", "https://f.example/x" to RawResponse(500, null, null)).first)
        assertEquals(NewsProbe.Failure(NewsProbe.Reason.FETCH_FAILED), probe("https://f.example/x").first)
        val (bad, seen) = probe("http://f.example/x"); assertEquals(NewsProbe.Failure(NewsProbe.Reason.NOT_HTTPS), bad); assertTrue(seen.isEmpty())
    }
}
