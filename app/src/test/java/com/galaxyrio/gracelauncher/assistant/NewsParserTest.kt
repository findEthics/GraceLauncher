package com.galaxyrio.gracelauncher.assistant

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class NewsParserTest {
    private fun fixture(name: String) = checkNotNull(javaClass.getResourceAsStream("/news/$name")).readBytes().toString(Charsets.UTF_8)
    private fun feed(id: String = "f") = NewsFeed(id, "Pub $id", "https://example.com/$id")
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()
    private val fetched = ms("2026-12-01T00:00:00Z")

    @Test fun rssFixtureParsesItemsAndFields() {
        val items = NewsParser.parse(fixture("bbc-world.xml"), feed("bbc"), fetched)
        assertEquals(31, items.size)
        val first = items.first()
        assertEquals("Zelensky criticises 'strange' Trump-Putin friendship in BBC interview", first.title)
        assertTrue(first.link.startsWith("https://www.bbc.co.uk/news/articles/c820q9wgrpyyo"))
        assertTrue(first.description.startsWith("Ukraine's president voices frustration"))
        assertEquals(ms("2026-11-27T09:07:48Z"), first.publishedAtMs)
        assertEquals("Pub bbc", first.publisher); assertEquals("bbc", first.feedId); assertEquals(fetched, first.fetchedAtMs)
        assertTrue(items.none { it.title.isBlank() || !it.link.startsWith("http") })
    }

    @Test fun rssWithoutCdataAndEntities() {
        val items = NewsParser.parse(fixture("dw-germany.xml"), feed("dw"), fetched)
        assertEquals(12, items.size)
        assertEquals("Historic €550,000 ruling: German court holds Catholic Church liable for priest's abuse", items.first().title)
        assertEquals(ms("2026-11-27T10:08:00Z"), items.first().publishedAtMs)
    }

    @Test fun atomFixtureUsesAlternateLinkSummaryAndIsoDate() {
        val items = NewsParser.parse(fixture("verge-atom.xml"), feed("verge"), fetched)
        assertEquals(10, items.size)
        val first = items.first()
        assertEquals("Our favorite headphones and earbuds are cheaper than ever ahead of Black Friday", first.title)
        assertEquals("https://www.theverge.com/gadgets/1040292/best-black-friday-headphone-earbud-deals-2026", first.link)
        assertTrue(first.description.startsWith("If you haven’t already caved"))
        assertEquals(ms("2026-11-27T10:30:00Z"), first.publishedAtMs)
    }

    @Test fun sportFixtureParses() = assertTrue(NewsParser.parse(fixture("bbc-sport.xml"), feed("s"), 0).size >= 50)

    @Test fun htmlDescriptionBecomesPlainText() {
        val xml = """<rss><channel><item><title>T</title><link>https://a.com/x</link>
            <description><![CDATA[<p>Hello <b>big</b>   world</p><img src="x.png"/>]]></description>
            <pubDate>Fri, 27 Nov 2026 09:07:48 GMT</pubDate></item></channel></rss>"""
        assertEquals("Hello big world", NewsParser.parse(xml, feed(), 0).single().description)
    }

    @Test fun datesRfc1123SingleDigitDayNamedZoneAndMissing() {
        fun one(date: String?) = NewsParser.parse("""<rss><channel><item><title>T</title><link>https://a.com/x</link>
            ${date?.let { "<pubDate>$it</pubDate>" } ?: ""}</item></channel></rss>""", feed(), fetched).single().publishedAtMs
        assertEquals(ms("2026-11-03T09:07:48Z"), one("Tue, 3 Nov 2026 09:07:48 GMT"))
        assertEquals(ms("2026-11-27T09:07:48Z"), one("Fri, 27 Nov 2026 10:07:48 +0100"))
        assertEquals(fetched, one(null)) // undated → fetch time
        assertEquals(fetched, one("not a date"))
    }

    @Test fun invalidItemsAreDropped() {
        val xml = """<rss><channel>
            <item><title></title><link>https://a.com/1</link></item>
            <item><title>No link</title></item>
            <item><title>Bad scheme</title><link>javascript:alert(1)</link></item>
            <item><title>Ftp</title><link>ftp://a.com/x</link></item>
            <item><title>Good</title><link>https://a.com/ok</link></item></channel></rss>"""
        assertEquals(listOf("Good"), NewsParser.parse(xml, feed(), 0).map { it.title })
    }

    @Test fun garbageNeverThrows() {
        for (s in listOf("", "not xml at all", "<rss><channel><item><title>x", "<html><body>404</body></html>", "\u0000\u0001"))
            assertTrue(s, NewsParser.parse(s, feed(), 0).isEmpty())
    }

    @Test fun externalEntitiesAreNotResolved() {
        val xml = """<?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]>
            <rss><channel><item><title>&x;</title><link>https://a.com/1</link></item></channel></rss>"""
        assertFalse(NewsParser.parse(xml, feed(), 0).any { it.title.contains("root:") })
    }

    @Test fun hugeTitleIsCappedAtValidUtf8Boundary() {
        val xml = """<rss><channel><item><title>${"é".repeat(200_000)}</title><link>https://a.com/x</link></item></channel></rss>"""
        val title = NewsParser.parse(xml, feed(), 0).single().title
        assertTrue(title.toByteArray(Charsets.UTF_8).size <= 300); assertTrue(title.isNotEmpty()); assertTrue(title.all { it == 'é' })
    }

    @Test fun futureDatedItemsUseFetchTimeBeyondOneHour() {
        fun one(iso: String) = NewsParser.parse("""<rss><channel><item><title>T</title><link>https://a.com/x</link>
            <pubDate>$iso</pubDate></item></channel></rss>""", feed(), ms("2026-11-27T10:00:00Z")).single().publishedAtMs
        assertEquals(ms("2026-11-27T10:00:00Z"), one("2099-01-01T00:00:00Z"))
        assertEquals(ms("2026-11-27T10:30:00Z"), one("2026-11-27T10:30:00Z"))
    }

    @Test fun descriptionEntitiesAreDecodedAndWhitespaceNormalized() {
        val xml = """<rss><channel><item><title>T</title><link>https://a.com/x</link>
            <description>Fish &amp;amp; chips&amp;#10;second line &amp;lt;b&amp;gt;</description></item></channel></rss>"""
        val d = NewsParser.parse(xml, feed(), 0).single().description
        assertFalse(d, d.contains("&#10;")); assertFalse(d, d.contains("&amp;"))
    }

    @Test fun feedTitleFromRssAndAtom() {
        assertEquals("BBC News", NewsParser.feedTitle(fixture("bbc-world.xml")))
        assertEquals("The Verge", NewsParser.feedTitle(fixture("verge-atom.xml")))
    }

    @Test fun feedTitleDecodesTrimsAndCaps() {
        assertEquals("Tom & Jerry's", NewsParser.feedTitle("<rss><channel><title>  Tom &amp; Jerry's \n</title><item><title>x</title></item></channel></rss>"))
        assertEquals(80, NewsParser.feedTitle("<rss><channel><title>${"x".repeat(200)}</title></channel></rss>")!!.length)
        assertNull(NewsParser.feedTitle("<rss><channel><item><title>x</title></item></channel></rss>"))
        assertNull(NewsParser.feedTitle("not xml"))
    }
}
