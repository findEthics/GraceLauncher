package com.galaxyrio.gracelauncher.assistant

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal object NewsFixtures {
    const val T0 = 1_800_000_000_000L
    val feedA = NewsFeed("a", "Pub A", "https://a.example/rss", NewsRegion.UK, setOf(NewsTopic.TOP))
    val feedB = NewsFeed("b", "Pub B", "https://b.example/rss", NewsRegion.USA, setOf(NewsTopic.TECH))

    /** items = (title, description, minutes ago at [now]). */
    fun rss(now: Long, vararg items: Triple<String, String, Int>, tag: String = "x") = items.mapIndexed { i, (t, d, ago) ->
        "<item><title>$t</title><link>https://n.example/$tag/$i</link><description>$d</description>" +
            "<pubDate>${DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(now - ago * 60_000L).atOffset(ZoneOffset.UTC))}</pubDate></item>"
    }.joinToString("", "<rss><channel>", "</channel></rss>")

    class MemoryStore(var archive: NewsArchive = NewsArchive.EMPTY) : NewsStore {
        var writes = 0
        override suspend fun read() = archive
        override suspend fun write(archive: NewsArchive) { this.archive = archive; writes++ }
    }
}
