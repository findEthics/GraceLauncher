package com.galaxyrio.gracelauncher

import com.galaxyrio.gracelauncher.ring.*
import org.junit.Assert.*
import org.junit.Test

class RingIndicatorCacheTest {
    private fun item(user: String = "owner", pkg: String = "app", accent: Int = 0, res: Int = 1) =
        RingItem("$user:$pkg:$res", user, pkg, RingIconSource(pkg, res), accent, 1L)

    @Test fun stockResultsIncludingAbsenceSurviveGlyphChangesAndSessionClosePerProfile() {
        val loads = mutableListOf<Pair<String, String>>()
        val cache = RingIndicatorCache<String, IntArray>(
            stock = { loads += it.user to it.packageName; if (it.packageName == "app") 0xFFFF0000.toInt() else null },
            glyph = { _, _ -> intArrayOf(-1) }, white = { _, _ -> error("not White") }, bitmap = { p, _ -> p },
        )
        fun resolve(vararg items: RingItem<String>) = cache.prepare(items.toList(), 1, RingColorMode.Color).render { 0xFF123456.toInt() }
        resolve(item(), item(pkg = "neutral"))
        cache.clearRendered()
        resolve(item(res = 2), item(pkg = "neutral", accent = 0xFF0000FF.toInt(), res = 2))
        resolve(item(user = "work"))
        assertEquals(listOf("owner" to "app", "owner" to "neutral", "work" to "app"), loads)
        cache.clear()
        resolve(item())
        assertEquals(4, loads.size)
    }

    @Test fun nextEvaluationRefreshesOnlyThemeEntriesWithoutReloadingStockOrGlyph() {
        var stockLoads = 0; var glyphLoads = 0; var themeReads = 0
        val cache = RingIndicatorCache<String, IntArray>(stock = { stockLoads++; if (it.packageName == "stock") 0xFFFF0000.toInt() else null },
            glyph = { _, _ -> glyphLoads++; intArrayOf(0x80FF00FF.toInt()) }, white = { _, _ -> null }, bitmap = { p, _ -> p })
        val items = listOf(item(pkg = "stock"), item(pkg = "accent", accent = 0xFF0000FF.toInt()), item(pkg = "theme"), item(pkg = "theme2"))
        val first = cache.prepare(items, 1, RingColorMode.Color).render { themeReads++; 0xFF102030.toInt() }
        val next = cache.prepare(items, 1, RingColorMode.Color).render { themeReads++; 0xFF040506.toInt() }
        assertSame(first[0], next[0]); assertSame(first[1], next[1])
        assertNotSame(first[2], next[2]); assertNotSame(first[3], next[3])
        assertEquals(0x80040506.toInt(), next[2]!![0])
        assertEquals(4, stockLoads); assertEquals(4, glyphLoads); assertEquals(2, themeReads)
        assertSame(next[2], cache.prepare(items, 1, RingColorMode.Color).render { 0xFF040506.toInt() }[2])
    }

    @Test fun whiteAndEmptyEvaluationsNeverLoadStockOrReadTheme() {
        val white = intArrayOf(-1)
        val cache = RingIndicatorCache<String, IntArray>(stock = { error("stock") }, glyph = { _, _ -> error("glyph") },
            white = { _, _ -> white }, bitmap = { _, _ -> error("bitmap") })
        assertTrue(cache.prepare(emptyList(), 1, RingColorMode.Color).render { error("theme") }.isEmpty())
        assertSame(white, cache.prepare(listOf(item()), 1, RingColorMode.White).render { error("theme") }.single())
    }

    @Test fun stockAndAccentEntriesNeverReadThemeAndUnloadableGlyphsUseDots() {
        val red = 0xFFFF0000.toInt(); val blue = 0xFF0000FF.toInt()
        val cache = RingIndicatorCache<String, IntArray>(stock = { if (it.user == "work") red else null },
            glyph = { _, _ -> error("resource unavailable") }, white = { _, _ -> null }, bitmap = { p, _ -> p })
        val out = cache.prepare(listOf(item(user = "work", accent = blue), item(accent = blue)), 96, RingColorMode.Color)
        assertFalse(out.needsTheme)
        val dots = out.render { error("theme not needed") }
        assertEquals(red, dots[0]!![48 * 96 + 48]); assertEquals(blue, dots[1]!![48 * 96 + 48])
        assertEquals(0, dots[0]!!.first() ushr 24)
    }

    @Test fun boundedStockCacheEvictsOldResultsAndSizeRemainsARenderInput() {
        var loads = 0
        val cache = RingIndicatorCache<String, IntArray>(stock = { loads++; null }, glyph = { _, size -> IntArray(size * size) { -1 } },
            white = { _, _ -> null }, bitmap = { p, _ -> p })
        fun resolve(pkg: String, size: Int = 1) = cache.prepare(listOf(item(pkg = pkg)), size, RingColorMode.Color).render { -1 }.single()!!
        assertEquals(1, resolve("first").size)
        assertEquals(4, resolve("first", 2).size)
        assertEquals(1, loads)
        repeat(64) { resolve("other$it") }
        resolve("first")
        assertEquals(66, loads)
    }
}
