package com.galaxyrio.gracelauncher.assistant

import java.util.Locale

/** [categories] narrow the feeds; [keywords] (possibly empty = headline mode) are matched on device. */
internal data class NewsQuery(val categories: Set<String>, val keywords: List<String>) {
    val hasKeywords get() = keywords.isNotEmpty()

    companion object {
        // Generic category words are consumed; brand/sport/city words also pick a category but stay keywords so they score inside it.
        private val consumed = mapOf("tech" to "tech", "technology" to "tech", "gadget" to "tech", "gadgets" to "tech",
            "sport" to "sports", "sports" to "sports", "germany" to "germany", "german" to "germany")
        private val kept = mapOf("ai" to "tech", "apple" to "tech", "google" to "tech", "android" to "tech", "iphone" to "tech", "software" to "tech",
            "football" to "sports", "soccer" to "sports", "nba" to "sports", "nfl" to "sports", "tennis" to "sports", "f1" to "sports",
            "cricket" to "sports", "rugby" to "sports", "golf" to "sports", "berlin" to "germany", "bundestag" to "germany")
        // English filler + news words, plus a few German news words so "Nachrichten heute" still reaches headline mode.
        private val stop = ("a an the of in on at to for from about with by and or is are was were be what whats which who tell me show give any some there " +
            "new top latest today todays tonight news headline headlines breaking update updates happening current recent now this that it its my i you " +
            "please can could do does more also stories story nachrichten neueste neuesten neues heute aktuelle aktuell was sind die der das und " +
            "von aus zu im den dem").split(' ').toSet()

        fun parse(question: String): NewsQuery {
            val tokens = question.lowercase(Locale.ROOT).replace("'", "").replace("’", "")
                .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
            val categories = mutableSetOf<String>()
            val keywords = mutableListOf<String>()
            for (t in tokens) {
                consumed[t]?.let { categories += it; continue }
                if (t in stop) continue
                kept[t]?.let { categories += it }
                if (t !in keywords) keywords += t
            }
            return NewsQuery(categories, keywords)
        }
    }
}

internal data class NewsSelection(val items: List<NewsItem>, val topic: Boolean, val needsFallback: Boolean)

internal object NewsMatcher {
    const val HEADLINES = 8
    const val TOPIC_ITEMS = 6
    private const val PER_FEED = 2
    private const val FRESH_MS = 12 * 3_600_000L

    fun select(archive: List<NewsItem>, query: NewsQuery, nowMs: Long): NewsSelection {
        val scoped = archive.filter { query.categories.isEmpty() || it.category in query.categories }
        return if (!query.hasKeywords) {
            val items = capPerFeed(scoped.sortedByDescending { it.publishedAtMs }.distinctBy(::titleKey), HEADLINES)
            NewsSelection(items, topic = false, needsFallback = items.isEmpty())
        } else {
            val scored = scoped.mapNotNull { item ->
                val title = words(item.title); val body = words(item.description)
                val hits = query.keywords.sumOf { k -> if (title.any { matches(k, it) }) 2 else if (body.any { matches(k, it) }) 1 else 0 }
                val score = if (hits > 0 && nowMs - item.publishedAtMs < FRESH_MS) hits + 1 else hits
                if (score >= 2) score to item else null
            }.sortedWith(compareByDescending<Pair<Int, NewsItem>> { it.first }.thenByDescending { it.second.publishedAtMs }).map { it.second }
            val items = capPerFeed(scored.distinctBy(::titleKey), TOPIC_ITEMS)
            NewsSelection(items, topic = true, needsFallback = items.size < 2)
        }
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
