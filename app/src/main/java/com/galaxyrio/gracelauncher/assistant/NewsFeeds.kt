package com.galaxyrio.gracelauncher.assistant

import com.galaxyrio.gracelauncher.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class NewsFeed(val id: String, val category: String, val publisher: String, val url: String)

/** Hard-coded publisher feeds (English; Germany via English sources). Personal use: always show publisher + link, never fetch article bodies. */
internal object NewsFeeds {
    val ALL = listOf(
        NewsFeed("bbc-top", "general", "BBC News", "https://feeds.bbci.co.uk/news/rss.xml"),
        NewsFeed("bbc-world", "general", "BBC News", "https://feeds.bbci.co.uk/news/world/rss.xml"),
        NewsFeed("bbc-business", "general", "BBC News", "https://feeds.bbci.co.uk/news/business/rss.xml"),
        NewsFeed("guardian-world", "general", "The Guardian", "https://www.theguardian.com/world/rss"),
        NewsFeed("dw-en", "general", "DW", "https://rss.dw.com/xml/rss-en-all"),
        NewsFeed("dw-germany", "germany", "DW", "https://rss.dw.com/xml/rss-en-ger"),
        NewsFeed("local-de", "germany", "The Local Germany", "https://feeds.thelocal.com/rss/de"),
        NewsFeed("bbc-tech", "tech", "BBC News", "https://feeds.bbci.co.uk/news/technology/rss.xml"),
        NewsFeed("verge", "tech", "The Verge", "https://www.theverge.com/rss/index.xml"),
        NewsFeed("ars", "tech", "Ars Technica", "https://feeds.arstechnica.com/arstechnica/index"),
        NewsFeed("engadget", "tech", "Engadget", "https://www.engadget.com/rss.xml"),
        NewsFeed("nyt-tech", "tech", "The New York Times", "https://rss.nytimes.com/services/xml/rss/nyt/Technology.xml"),
        NewsFeed("bbc-sport", "sports", "BBC Sport", "https://feeds.bbci.co.uk/sport/rss.xml"),
        NewsFeed("guardian-sport", "sports", "The Guardian", "https://www.theguardian.com/uk/sport/rss"),
        NewsFeed("espn", "sports", "ESPN", "https://www.espn.com/espn/rss/news"),
        NewsFeed("yahoo-sports", "sports", "Yahoo Sports", "https://sports.yahoo.com/rss/"),
    )
}

/** HTTPS only, no redirects, 4 s timeouts, 512 KB cap; never logs URLs or bodies. Over-cap or non-200 is a failure, not a partial parse. */
internal object HttpNewsFetcher {
    const val MAX_BYTES = 512 * 1024
    private const val TIMEOUT_MS = 4_000

    suspend fun fetch(feed: NewsFeed): String = withContext(Dispatchers.IO) {
        if (!feed.url.startsWith("https://")) throw IOException("HTTPS only")
        val connection = URL(feed.url).openConnection() as HttpURLConnection
        coroutineScope {
            // Interrupt an in-flight socket on cancellation, as TavilySearch does.
            val cancellation = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { connection.disconnect() } }
            try {
                connection.apply {
                    instanceFollowRedirects = false; connectTimeout = TIMEOUT_MS; readTimeout = TIMEOUT_MS
                    setRequestProperty("User-Agent", "GraceLauncher/${BuildConfig.VERSION_NAME}")
                }
                connection.responseCode.let { if (it != 200) throw NewsFetchException(if (it in 300..399) "REDIRECT" else "HTTP_$it") }
                val bytes = connection.inputStream.use { input ->
                    val buffer = ByteArray(MAX_BYTES + 1)
                    var size = 0
                    while (size < buffer.size) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer, size, buffer.size - size)
                        if (count < 0) break
                        size += count
                    }
                    buffer.copyOf(size)
                }
                if (bytes.size > MAX_BYTES) throw NewsFetchException("TOO_LARGE")
                String(bytes, Charsets.UTF_8)
            } finally { cancellation.cancel(); connection.disconnect() }
        }
    }
}
