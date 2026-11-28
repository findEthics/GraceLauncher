package com.galaxyrio.gracelauncher.assistant

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

internal data class NewsItem(
    val feedId: String, val publisher: String, val title: String, val link: String,
    val description: String, val publishedAtMs: Long, val fetchedAtMs: Long,
)

/** RSS 2.0 and Atom via Jsoup's XML parser (no entity resolution, same behavior on JVM and device). Never throws. */
internal object NewsParser {
    private const val MAX_DESCRIPTION_BYTES = 800
    private const val MAX_TITLE_BYTES = 300
    private const val MAX_FUTURE_MS = 3_600_000L
    private val fallbackDates = listOf("EEE, d MMM yyyy HH:mm:ss z", "d MMM yyyy HH:mm:ss z", "EEE, d MMM yyyy HH:mm z")
        .map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }

    fun parse(xml: String, feed: NewsFeed, fetchedAtMs: Long): List<NewsItem> = runCatching {
        Jsoup.parse(xml, "", Parser.xmlParser()).select("item, entry").mapNotNull { e ->
            val title = text(e, "title")
            val link = link(e)
            if (title.isBlank() || !WebSource.safeUrl(link)) return@mapNotNull null
            val description = Jsoup.parse(text(e, "description", "summary", "content")).text().replace(Regex("\\s+"), " ").trim()
            val date = text(e, "pubDate", "published", "updated", "dc:date")
            // A date more than 1 h ahead of the fetch is a feed error: use the fetch time so it cannot pin itself to the top.
            val published = parseDate(date)?.takeIf { it <= fetchedAtMs + MAX_FUTURE_MS } ?: fetchedAtMs
            NewsItem(feed.id, feed.publisher, AssistantController.utf8Prefix(title, MAX_TITLE_BYTES), link,
                AssistantController.utf8Prefix(description, MAX_DESCRIPTION_BYTES), published, fetchedAtMs)
        }
    }.getOrDefault(emptyList())

    /** The feed's own title (RSS `channel > title`, Atom `feed > title`), trimmed to 80 chars; null when absent. */
    fun feedTitle(xml: String): String? = runCatching {
        val root = Jsoup.parse(xml, "", Parser.xmlParser())
        val container = root.select("channel, feed").firstOrNull() ?: return null
        text(container, "title").takeIf { it.isNotEmpty() }?.let { if (it.length > 80) it.take(80).trim() else it }
    }.getOrNull()

    private fun child(e: Element, name: String) = e.children().firstOrNull { it.tagName() == name }
    private fun text(e: Element, vararg names: String): String =
        names.firstNotNullOfOrNull { n -> child(e, n)?.text()?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() } }.orEmpty()

    private fun link(e: Element): String {
        val links = e.children().filter { it.tagName() == "link" }
        links.firstOrNull { !it.hasAttr("href") }?.text()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it } // RSS
        return links.firstOrNull { it.attr("rel").let { rel -> rel.isEmpty() || rel == "alternate" } && it.hasAttr("href") }?.attr("href")?.trim().orEmpty() // Atom
    }

    internal fun parseDate(value: String): Long? {
        if (value.isBlank()) return null
        runCatching { return OffsetDateTime.parse(value).toInstant().toEpochMilli() }
        runCatching { return Instant.parse(value).toEpochMilli() }
        runCatching { return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
        for (f in fallbackDates) runCatching { return ZonedDateTime.parse(value, f).toInstant().toEpochMilli() }
        return null
    }
}
