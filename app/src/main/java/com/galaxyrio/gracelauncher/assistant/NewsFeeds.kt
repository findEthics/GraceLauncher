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

/** [region] null and empty [topics] mark a user-added custom feed. [defaultOn] only matters while the feed's region and a topic are selected. */
internal data class NewsFeed(
    val id: String, val publisher: String, val url: String,
    val region: NewsRegion? = null, val topics: Set<NewsTopic> = emptySet(), val defaultOn: Boolean = false,
)

/** Curated English publisher feeds (live-verified 2026-11-27). Personal use: always show publisher + link, never fetch article bodies. */
internal object NewsFeeds {
    val ALL = listOf(
        NewsFeed("bbc-world", "BBC News", "https://feeds.bbci.co.uk/news/world/rss.xml", NewsRegion.WORLD, setOf(NewsTopic.TOP, NewsTopic.WORLD), true),
        NewsFeed("guardian-world", "The Guardian", "https://www.theguardian.com/world/rss", NewsRegion.WORLD, setOf(NewsTopic.TOP, NewsTopic.WORLD), false),
        NewsFeed("aljazeera", "Al Jazeera", "https://www.aljazeera.com/xml/rss/all.xml", NewsRegion.WORLD, setOf(NewsTopic.TOP, NewsTopic.WORLD), true),
        NewsFeed("npr-world", "NPR", "https://feeds.npr.org/1004/rss.xml", NewsRegion.WORLD, setOf(NewsTopic.WORLD), false),
        NewsFeed("dw-en", "DW", "https://rss.dw.com/xml/rss-en-all", NewsRegion.WORLD, setOf(NewsTopic.TOP, NewsTopic.WORLD), true),
        NewsFeed("bbc-business", "BBC News", "https://feeds.bbci.co.uk/news/business/rss.xml", NewsRegion.WORLD, setOf(NewsTopic.BUSINESS), true),
        NewsFeed("cnbc-world", "CNBC", "https://www.cnbc.com/id/100727362/device/rss/rss.html", NewsRegion.WORLD, setOf(NewsTopic.BUSINESS), false),
        NewsFeed("verge", "The Verge", "https://www.theverge.com/rss/index.xml", NewsRegion.WORLD, setOf(NewsTopic.TECH), true),
        NewsFeed("ars", "Ars Technica", "https://feeds.arstechnica.com/arstechnica/index", NewsRegion.WORLD, setOf(NewsTopic.TECH), true),
        NewsFeed("engadget", "Engadget", "https://www.engadget.com/rss.xml", NewsRegion.WORLD, setOf(NewsTopic.TECH), false),
        NewsFeed("sciencedaily", "ScienceDaily", "https://www.sciencedaily.com/rss/top/science.xml", NewsRegion.WORLD, setOf(NewsTopic.SCIENCE), false),
        NewsFeed("bbc-science", "BBC News", "https://feeds.bbci.co.uk/news/science_and_environment/rss.xml", NewsRegion.WORLD, setOf(NewsTopic.SCIENCE), false),
        NewsFeed("bbc-health", "BBC News", "https://feeds.bbci.co.uk/news/health/rss.xml", NewsRegion.WORLD, setOf(NewsTopic.HEALTH), false),
        NewsFeed("yahoo-sports", "Yahoo Sports", "https://sports.yahoo.com/rss/", NewsRegion.WORLD, setOf(NewsTopic.SPORTS), false),
        NewsFeed("variety", "Variety", "https://variety.com/feed/", NewsRegion.WORLD, setOf(NewsTopic.ENTERTAINMENT), false),
        NewsFeed("bbc-entertainment", "BBC News", "https://feeds.bbci.co.uk/news/entertainment_and_arts/rss.xml", NewsRegion.WORLD, setOf(NewsTopic.ENTERTAINMENT), false),
        NewsFeed("bbc-top", "BBC News", "https://feeds.bbci.co.uk/news/rss.xml", NewsRegion.UK, setOf(NewsTopic.TOP), true),
        NewsFeed("bbc-uk", "BBC News", "https://feeds.bbci.co.uk/news/uk/rss.xml", NewsRegion.UK, setOf(NewsTopic.TOP), false),
        NewsFeed("guardian-uk", "The Guardian", "https://www.theguardian.com/uk-news/rss", NewsRegion.UK, setOf(NewsTopic.TOP), true),
        NewsFeed("sky-home", "Sky News", "https://feeds.skynews.com/feeds/rss/home.xml", NewsRegion.UK, setOf(NewsTopic.TOP), false),
        NewsFeed("bbc-politics", "BBC News", "https://feeds.bbci.co.uk/news/politics/rss.xml", NewsRegion.UK, setOf(NewsTopic.POLITICS), false),
        NewsFeed("guardian-politics", "The Guardian", "https://www.theguardian.com/politics/rss", NewsRegion.UK, setOf(NewsTopic.POLITICS), false),
        NewsFeed("guardian-business", "The Guardian", "https://www.theguardian.com/uk/business/rss", NewsRegion.UK, setOf(NewsTopic.BUSINESS), true),
        NewsFeed("sky-business", "Sky News", "https://feeds.skynews.com/feeds/rss/business.xml", NewsRegion.UK, setOf(NewsTopic.BUSINESS), false),
        NewsFeed("bbc-tech", "BBC News", "https://feeds.bbci.co.uk/news/technology/rss.xml", NewsRegion.UK, setOf(NewsTopic.TECH), true),
        NewsFeed("guardian-tech", "The Guardian", "https://www.theguardian.com/uk/technology/rss", NewsRegion.UK, setOf(NewsTopic.TECH), false),
        NewsFeed("guardian-science", "The Guardian", "https://www.theguardian.com/science/rss", NewsRegion.UK, setOf(NewsTopic.SCIENCE), false),
        NewsFeed("bbc-sport", "BBC Sport", "https://feeds.bbci.co.uk/sport/rss.xml", NewsRegion.UK, setOf(NewsTopic.SPORTS), true),
        NewsFeed("guardian-sport", "The Guardian", "https://www.theguardian.com/uk/sport/rss", NewsRegion.UK, setOf(NewsTopic.SPORTS), false),
        NewsFeed("guardian-culture", "The Guardian", "https://www.theguardian.com/uk/culture/rss", NewsRegion.UK, setOf(NewsTopic.ENTERTAINMENT), false),
        NewsFeed("euronews", "Euronews", "https://www.euronews.com/rss", NewsRegion.EU, setOf(NewsTopic.TOP), true),
        NewsFeed("politico-eu", "Politico Europe", "https://www.politico.eu/feed/", NewsRegion.EU, setOf(NewsTopic.TOP), false),
        NewsFeed("guardian-europe", "The Guardian", "https://www.theguardian.com/world/europe-news/rss", NewsRegion.EU, setOf(NewsTopic.TOP), false),
        NewsFeed("dw-eu", "DW", "https://rss.dw.com/xml/rss-en-eu", NewsRegion.EU, setOf(NewsTopic.TOP), true),
        NewsFeed("dw-germany", "DW", "https://rss.dw.com/xml/rss-en-ger", NewsRegion.EU, setOf(NewsTopic.TOP), true),
        NewsFeed("local-de", "The Local Germany", "https://feeds.thelocal.com/rss/de", NewsRegion.EU, setOf(NewsTopic.TOP), true),
        NewsFeed("local-fr", "The Local France", "https://feeds.thelocal.com/rss/fr", NewsRegion.EU, setOf(NewsTopic.TOP), false),
        NewsFeed("dw-business", "DW", "https://rss.dw.com/xml/rss-en-bus", NewsRegion.EU, setOf(NewsTopic.BUSINESS), true),
        NewsFeed("euronews-business", "Euronews", "https://www.euronews.com/rss?level=vertical&name=business", NewsRegion.EU, setOf(NewsTopic.BUSINESS), false),
        NewsFeed("euronews-next", "Euronews Next", "https://www.euronews.com/rss?level=vertical&name=next", NewsRegion.EU, setOf(NewsTopic.TECH), true),
        NewsFeed("dw-science", "DW", "https://rss.dw.com/xml/rss_en_science", NewsRegion.EU, setOf(NewsTopic.SCIENCE), false),
        NewsFeed("politico-eu-politics", "Politico Europe", "https://www.politico.eu/section/politics/feed/", NewsRegion.EU, setOf(NewsTopic.POLITICS), false),
        NewsFeed("npr-top", "NPR", "https://feeds.npr.org/1001/rss.xml", NewsRegion.USA, setOf(NewsTopic.TOP), true),
        NewsFeed("nyt-home", "The New York Times", "https://rss.nytimes.com/services/xml/rss/nyt/HomePage.xml", NewsRegion.USA, setOf(NewsTopic.TOP), true),
        NewsFeed("nyt-us", "The New York Times", "https://rss.nytimes.com/services/xml/rss/nyt/US.xml", NewsRegion.USA, setOf(NewsTopic.TOP), false),
        NewsFeed("abc-us", "ABC News", "https://abcnews.com/abcnews/usheadlines", NewsRegion.USA, setOf(NewsTopic.TOP), false),
        NewsFeed("npr-politics", "NPR", "https://feeds.npr.org/1014/rss.xml", NewsRegion.USA, setOf(NewsTopic.POLITICS), false),
        NewsFeed("nyt-politics", "The New York Times", "https://rss.nytimes.com/services/xml/rss/nyt/Politics.xml", NewsRegion.USA, setOf(NewsTopic.POLITICS), false),
        NewsFeed("npr-business", "NPR", "https://feeds.npr.org/1006/rss.xml", NewsRegion.USA, setOf(NewsTopic.BUSINESS), false),
        NewsFeed("cnbc-us", "CNBC", "https://www.cnbc.com/id/100003114/device/rss/rss.html", NewsRegion.USA, setOf(NewsTopic.BUSINESS), true),
        NewsFeed("marketwatch", "MarketWatch", "https://feeds.content.dowjones.io/public/rss/mw_topstories", NewsRegion.USA, setOf(NewsTopic.BUSINESS), true),
        NewsFeed("nyt-business", "The New York Times", "https://rss.nytimes.com/services/xml/rss/nyt/Business.xml", NewsRegion.USA, setOf(NewsTopic.BUSINESS), false),
        NewsFeed("nyt-tech", "The New York Times", "https://rss.nytimes.com/services/xml/rss/nyt/Technology.xml", NewsRegion.USA, setOf(NewsTopic.TECH), true),
        NewsFeed("npr-tech", "NPR", "https://feeds.npr.org/1019/rss.xml", NewsRegion.USA, setOf(NewsTopic.TECH), false),
        NewsFeed("npr-science", "NPR", "https://feeds.npr.org/1007/rss.xml", NewsRegion.USA, setOf(NewsTopic.SCIENCE), false),
        NewsFeed("nyt-science", "The New York Times", "https://rss.nytimes.com/services/xml/rss/nyt/Science.xml", NewsRegion.USA, setOf(NewsTopic.SCIENCE), false),
        NewsFeed("npr-health", "NPR", "https://feeds.npr.org/1128/rss.xml", NewsRegion.USA, setOf(NewsTopic.HEALTH), false),
        NewsFeed("nyt-health", "The New York Times", "https://rss.nytimes.com/services/xml/rss/nyt/Health.xml", NewsRegion.USA, setOf(NewsTopic.HEALTH), false),
        NewsFeed("espn", "ESPN", "https://www.espn.com/espn/rss/news", NewsRegion.USA, setOf(NewsTopic.SPORTS), true),
        NewsFeed("nyt-arts", "The New York Times", "https://rss.nytimes.com/services/xml/rss/nyt/Arts.xml", NewsRegion.USA, setOf(NewsTopic.ENTERTAINMENT), false),
        NewsFeed("hindu-national", "The Hindu", "https://www.thehindu.com/news/national/feeder/default.rss", NewsRegion.INDIA, setOf(NewsTopic.TOP), true),
        NewsFeed("indian-express", "The Indian Express", "https://indianexpress.com/feed/", NewsRegion.INDIA, setOf(NewsTopic.TOP), true),
        NewsFeed("toi-top", "The Times of India", "https://timesofindia.indiatimes.com/rssfeedstopstories.cms", NewsRegion.INDIA, setOf(NewsTopic.TOP), false),
        NewsFeed("ndtv-top", "NDTV", "https://feeds.feedburner.com/ndtvnews-top-stories", NewsRegion.INDIA, setOf(NewsTopic.TOP), false),
        NewsFeed("et-markets", "The Economic Times", "https://m.economictimes.com/markets/rssfeeds/1977021501.cms", NewsRegion.INDIA, setOf(NewsTopic.BUSINESS), true),
        NewsFeed("mint-markets", "Mint", "https://www.livemint.com/rss/markets", NewsRegion.INDIA, setOf(NewsTopic.BUSINESS), true),
        NewsFeed("hindu-business", "The Hindu", "https://www.thehindu.com/business/feeder/default.rss", NewsRegion.INDIA, setOf(NewsTopic.BUSINESS), false),
        NewsFeed("hindu-tech", "The Hindu", "https://www.thehindu.com/sci-tech/technology/feeder/default.rss", NewsRegion.INDIA, setOf(NewsTopic.TECH), true),
        NewsFeed("mint-tech", "Mint", "https://www.livemint.com/rss/technology", NewsRegion.INDIA, setOf(NewsTopic.TECH), false),
        NewsFeed("hindu-science", "The Hindu", "https://www.thehindu.com/sci-tech/science/feeder/default.rss", NewsRegion.INDIA, setOf(NewsTopic.SCIENCE), false),
        NewsFeed("hindu-health", "The Hindu", "https://www.thehindu.com/sci-tech/health/feeder/default.rss", NewsRegion.INDIA, setOf(NewsTopic.HEALTH), false),
        NewsFeed("ie-politics", "The Indian Express", "https://indianexpress.com/section/political-pulse/feed/", NewsRegion.INDIA, setOf(NewsTopic.POLITICS), false),
        NewsFeed("hindu-sport", "The Hindu", "https://www.thehindu.com/sport/feeder/default.rss", NewsRegion.INDIA, setOf(NewsTopic.SPORTS), true),
        NewsFeed("hindu-entertainment", "The Hindu", "https://www.thehindu.com/entertainment/feeder/default.rss", NewsRegion.INDIA, setOf(NewsTopic.ENTERTAINMENT), false),
        NewsFeed("guardian-au", "The Guardian Australia", "https://www.theguardian.com/australia-news/rss", NewsRegion.AUSTRALIA, setOf(NewsTopic.TOP), true),
        NewsFeed("abc-au-top", "ABC News (AU)", "https://www.abc.net.au/news/feed/51120/rss.xml", NewsRegion.AUSTRALIA, setOf(NewsTopic.TOP), true),
        NewsFeed("abc-au-business", "ABC News (AU)", "https://www.abc.net.au/news/feed/51892/rss.xml", NewsRegion.AUSTRALIA, setOf(NewsTopic.BUSINESS), true),
        NewsFeed("guardian-au-tech", "The Guardian Australia", "https://www.theguardian.com/au/technology/rss", NewsRegion.AUSTRALIA, setOf(NewsTopic.TECH), true),
        NewsFeed("guardian-au-politics", "The Guardian Australia", "https://www.theguardian.com/australia-news/australian-politics/rss", NewsRegion.AUSTRALIA, setOf(NewsTopic.POLITICS), true),
        NewsFeed("abc-au-sport", "ABC News (AU)", "https://www.abc.net.au/news/feed/45924/rss.xml", NewsRegion.AUSTRALIA, setOf(NewsTopic.SPORTS), true),
        NewsFeed("japantoday", "Japan Today", "https://japantoday.com/feed", NewsRegion.JAPAN, setOf(NewsTopic.TOP), true),
        NewsFeed("japantimes", "The Japan Times", "https://www.japantimes.co.jp/feed/", NewsRegion.JAPAN, setOf(NewsTopic.TOP), true),
        NewsFeed("japantimes-business", "The Japan Times", "https://www.japantimes.co.jp/business/feed/", NewsRegion.JAPAN, setOf(NewsTopic.BUSINESS), true),
        NewsFeed("japantimes-sports", "The Japan Times", "https://www.japantimes.co.jp/sports/feed/", NewsRegion.JAPAN, setOf(NewsTopic.SPORTS), true),
        NewsFeed("guardian-china", "The Guardian", "https://www.theguardian.com/world/china/rss", NewsRegion.CHINA, setOf(NewsTopic.TOP), true),
        NewsFeed("scmp-china", "South China Morning Post", "https://www.scmp.com/rss/91/feed/", NewsRegion.CHINA, setOf(NewsTopic.TOP), true),
        NewsFeed("bbc-china", "BBC News", "https://feeds.bbci.co.uk/news/world/asia/china/rss.xml", NewsRegion.CHINA, setOf(NewsTopic.TOP), false),
        NewsFeed("cgtn-china", "CGTN", "https://www.cgtn.com/subscribe/rss/section/china.xml", NewsRegion.CHINA, setOf(NewsTopic.TOP), false),
        NewsFeed("scmp-business", "South China Morning Post", "https://www.scmp.com/rss/92/feed/", NewsRegion.CHINA, setOf(NewsTopic.BUSINESS), true),
        NewsFeed("scmp-tech", "South China Morning Post", "https://www.scmp.com/rss/36/feed/", NewsRegion.CHINA, setOf(NewsTopic.TECH), true),
        NewsFeed("scmp-politics", "South China Morning Post", "https://www.scmp.com/rss/318198/feed/", NewsRegion.CHINA, setOf(NewsTopic.POLITICS), true),
        NewsFeed("scmp-sport", "South China Morning Post", "https://www.scmp.com/rss/95/feed/", NewsRegion.CHINA, setOf(NewsTopic.SPORTS), true),
    )
}

/** One HTTP response; [body] is read only for 200. */
internal class RawResponse(val code: Int, val location: String?, val body: String?)

/** HTTPS only, no redirects, 4 s timeouts, 512 KB cap; never logs URLs or bodies. Over-cap or non-200 is a failure, not a partial parse. */
internal object HttpNewsFetcher {
    const val MAX_BYTES = 512 * 1024
    private const val TIMEOUT_MS = 4_000

    suspend fun fetch(feed: NewsFeed): String {
        val response = get(feed.url)
        if (response.code != 200) throw NewsFetchException(if (response.code in 300..399) "REDIRECT" else "HTTP_${response.code}")
        return response.body.orEmpty()
    }

    /** A single request without following redirects (the Add probe follows one validated hop itself). */
    suspend fun get(url: String): RawResponse = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://")) throw IOException("HTTPS only")
        val connection = URL(url).openConnection() as HttpURLConnection
        coroutineScope {
            // Interrupt an in-flight socket on cancellation, as TavilySearch does.
            val cancellation = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { connection.disconnect() } }
            try {
                connection.apply {
                    instanceFollowRedirects = false; connectTimeout = TIMEOUT_MS; readTimeout = TIMEOUT_MS
                    setRequestProperty("User-Agent", "GraceLauncher/${BuildConfig.VERSION_NAME}")
                }
                val code = connection.responseCode
                if (code != 200) return@coroutineScope RawResponse(code, connection.getHeaderField("Location"), null)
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
                RawResponse(code, null, String(bytes, Charsets.UTF_8))
            } finally { cancellation.cancel(); connection.disconnect() }
        }
    }
}
