package com.galaxyrio.gracelauncher.assistant

import java.util.Locale

/** [region]/[topic] narrow the feeds; [keywords] (possibly empty = headline mode) are matched on device. */
internal data class NewsQuery(val region: NewsRegion?, val topic: NewsTopic?, val keywords: List<String>) {
    val hasKeywords get() = keywords.isNotEmpty()

    companion object {
        // Generic region/topic words are consumed; specific place/brand/sport words also pick a region/topic but stay keywords so they score inside it.
        private fun regionWords(region: NewsRegion, vararg w: String) = w.associateWith { region }
        private fun topicWords(topic: NewsTopic, vararg w: String) = w.associateWith { topic }
        private val consumedRegions: Map<String, NewsRegion> =
            regionWords(NewsRegion.UK, "uk", "britain", "british", "großbritannien") + regionWords(NewsRegion.EU, "eu", "europe", "european", "europa") +
            regionWords(NewsRegion.USA, "usa", "america", "american", "amerika") + regionWords(NewsRegion.INDIA, "india", "indian", "indien") +
            regionWords(NewsRegion.AUSTRALIA, "australia", "australian", "australien") + regionWords(NewsRegion.JAPAN, "japan", "japanese", "japanisch") +
            regionWords(NewsRegion.CHINA, "china", "chinese", "chinesisch") + regionWords(NewsRegion.WORLD, "world", "global", "international", "welt")
        private val keptRegions: Map<String, NewsRegion> =
            regionWords(NewsRegion.UK, "england", "scotland", "wales", "london") +
            regionWords(NewsRegion.EU, "brussels", "germany", "german", "deutschland", "france", "french", "berlin", "bundestag") +
            regionWords(NewsRegion.USA, "washington") + regionWords(NewsRegion.INDIA, "delhi", "mumbai") + regionWords(NewsRegion.AUSTRALIA, "sydney", "melbourne") +
            regionWords(NewsRegion.JAPAN, "tokyo") + regionWords(NewsRegion.CHINA, "beijing")
        private val consumedTopics: Map<String, NewsTopic> =
            topicWords(NewsTopic.POLITICS, "politics", "political", "politik") + topicWords(NewsTopic.BUSINESS, "business", "markets", "wirtschaft") +
            topicWords(NewsTopic.TECH, "tech", "technology", "gadget", "gadgets", "technik", "technologie") +
            topicWords(NewsTopic.SCIENCE, "science", "wissenschaft") + topicWords(NewsTopic.HEALTH, "health", "gesundheit") +
            topicWords(NewsTopic.SPORTS, "sport", "sports") + topicWords(NewsTopic.ENTERTAINMENT, "entertainment", "culture", "unterhaltung", "kultur") +
            topicWords(NewsTopic.WORLD, "world", "global", "international", "welt")
        private val keptTopics: Map<String, NewsTopic> =
            topicWords(NewsTopic.POLITICS, "election", "parliament", "government", "wahl") +
            topicWords(NewsTopic.BUSINESS, "market", "stocks", "stock", "shares", "economy", "finance", "sensex", "nifty", "ftse", "dow", "nasdaq", "börse", "aktien") +
            topicWords(NewsTopic.TECH, "ai", "apple", "google", "android", "iphone", "software") +
            topicWords(NewsTopic.SCIENCE, "space", "climate", "research") + topicWords(NewsTopic.HEALTH, "medical", "medicine") +
            topicWords(NewsTopic.SPORTS, "football", "soccer", "nba", "nfl", "tennis", "f1", "cricket", "rugby", "golf") +
            topicWords(NewsTopic.ENTERTAINMENT, "movies", "film", "music", "celebrity", "tv")
        // English filler + news words, plus a few German news words so "Nachrichten heute" still reaches headline mode. "us" is a stop word; only uppercase "US" names a region.
        private val stop = ("a an the of in on at to for from about with by and or is are was were be what whats which who tell me show give any some there " +
            "new top latest today todays tonight news headline headlines breaking update updates happening current recent now this that it its my i you us we " +
            "please can could do does more also stories story nachrichten neueste neuesten neues heute aktuelle aktuell was sind die der das und " +
            "von aus zu im den dem").split(' ').toSet()
        private val UPPER_US = Regex("(?<![\\p{L}\\p{N}])US(?![\\p{L}\\p{N}])")
        private val DOTTED_US = Regex("\\bu\\.s\\.", RegexOption.IGNORE_CASE)

        fun parse(question: String): NewsQuery {
            var region: NewsRegion? = if (UPPER_US.containsMatchIn(question)) NewsRegion.USA else null
            var topic: NewsTopic? = null
            val tokens = question.replace(DOTTED_US, "usa").lowercase(Locale.ROOT).replace("'", "").replace("’", "")
                .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
            val keywords = mutableListOf<String>()
            for (t in tokens) {
                var consumed = false
                consumedRegions[t]?.let { if (region == null) region = it; consumed = true }
                consumedTopics[t]?.let { if (topic == null) topic = it; consumed = true }
                if (consumed) continue
                if (t in stop) continue
                keptRegions[t]?.let { if (region == null) region = it }
                keptTopics[t]?.let { if (topic == null) topic = it }
                if (t !in keywords) keywords += t
            }
            return NewsQuery(region, topic, keywords)
        }
    }
}

internal data class NewsPick(val items: List<NewsItem>, val topic: Boolean, val needsFallback: Boolean)

internal object NewsMatcher {
    const val HEADLINES = 8
    const val TOPIC_ITEMS = 6
    private const val PER_FEED = 2
    private const val FRESH_MS = 12 * 3_600_000L

    /** [broaden] false (regional turns) keeps the region/topic filter even with < 2 keyword hits. [feeds] maps feed id → feed for region/topic tags; a feed missing from it (custom) matches neither tag but stays in the general pool. */
    fun select(archive: List<NewsItem>, query: NewsQuery, nowMs: Long, feeds: Map<String, NewsFeed> = emptyMap(), broaden: Boolean = true): NewsPick {
        val tagged = query.region != null || query.topic != null
        val subset = if (!tagged) archive else archive.filter { item ->
            val f = feeds[item.feedId]
            f != null && (query.region == null || f.region == query.region) && (query.topic == null || query.topic in f.topics)
        }
        if (!query.hasKeywords) {
            val items = capPerFeed(subset.sortedByDescending { it.publishedAtMs }.distinctBy(::titleKey), HEADLINES)
            return NewsPick(items, topic = false, needsFallback = items.isEmpty())
        }
        val preferred = score(subset, query, nowMs)
        val items = if (broaden && tagged && preferred.size < 2) score(archive, query, nowMs) else preferred
        return NewsPick(items, topic = true, needsFallback = items.size < 2)
    }

    private fun score(pool: List<NewsItem>, query: NewsQuery, nowMs: Long): List<NewsItem> {
        val scored = pool.mapNotNull { item ->
            val title = words(item.title); val body = words(item.description)
            val hits = query.keywords.sumOf { k -> if (title.any { matches(k, it) }) 2 else if (body.any { matches(k, it) }) 1 else 0 }
            val score = if (hits > 0 && nowMs - item.publishedAtMs < FRESH_MS) hits + 1 else hits
            if (score >= 2) score to item else null
        }.sortedWith(compareByDescending<Pair<Int, NewsItem>> { it.first }.thenByDescending { it.second.publishedAtMs }).map { it.second }
        return capPerFeed(scored.distinctBy(::titleKey), TOPIC_ITEMS)
    }

    private fun titleKey(item: NewsItem) = item.title.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
    private fun capPerFeed(items: List<NewsItem>, max: Int): List<NewsItem> {
        val perFeed = HashMap<String, Int>()
        return items.filter { (perFeed.merge(it.feedId, 1, Int::plus) ?: 1) <= PER_FEED }.take(max)
    }
    private fun words(text: String) = text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    /** Exact, or (both >= 4 chars) a shared stem within 2 chars of the shorter word, so "ukraine" ~ "ukrainian". */
    private fun matches(keyword: String, token: String): Boolean {
        if (token == keyword) return true
        if (keyword.length < 4 || token.length < 4) return false
        val common = keyword.commonPrefixWith(token).length
        return common >= 4 && common >= minOf(keyword.length, token.length) - 2
    }
}
