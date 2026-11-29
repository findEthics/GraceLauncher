package com.galaxyrio.gracelauncher

import com.galaxyrio.gracelauncher.ring.*
import org.junit.Assert.*
import org.junit.Test

class RingColorTest {
    private val white = 0xFFFFFFFF.toInt()
    private val red = 0xFFFF0000.toInt()
    private fun ch(c: Int, shift: Int) = (c shr shift) and 0xFF

    @Test fun coloredSymbolIsDetectedFromEveryThirdOpaqueSample() {
        assertTrue(ringSymbolIsColored(intArrayOf(red)))
        assertFalse(ringSymbolIsColored(intArrayOf(white, white, white)))
        assertFalse(ringSymbolIsColored(intArrayOf(white, red, red))) // indexes 1,2 are not sampled
        assertTrue(ringSymbolIsColored(intArrayOf(white, red, red, red)))
        assertFalse(ringSymbolIsColored(intArrayOf(0x00FF0000))) // alpha < 128 ignored
        assertFalse(ringSymbolIsColored(intArrayOf(0x7FFF0000)))
        assertTrue(ringSymbolIsColored(intArrayOf(0x80FF0000.toInt())))
        assertFalse(ringSymbolIsColored(intArrayOf(0xFFEBFFFF.toInt()))) // saturation 0.078 <= 0.12
    }

    @Test fun accentMustBeOpaqueSaturatedAndNotNearBlack() {
        assertTrue(ringAccentValid(red))
        assertFalse(ringAccentValid(0xF0FF0000.toInt())) // alpha < 250
        assertTrue(ringAccentValid(0xFAFF0000.toInt()))
        assertFalse(ringAccentValid(0xFF808080.toInt())) // gray
        assertFalse(ringAccentValid(0xFFFFDADA.toInt())) // saturation 0.145
        assertFalse(ringAccentValid(0xFF110000.toInt())) // value 0.067
        assertTrue(ringAccentValid(0xFF1F0000.toInt())) // value 0.1216
    }

    @Test fun dominantColorUsesTheHeaviestHueBucketAndEnhancesIt() {
        val c = ringDominantColor(IntArray(8) { 0xFF336699.toInt() })
        assertEquals(13f, ch(c, 16).toFloat(), 3f); assertEquals(107f, ch(c, 8).toFloat(), 3f); assertEquals(201f, ch(c, 0).toFloat(), 3f)
        assertEquals(0xFF, c ushr 24)
        // 5 bright reds (weight ~.88 each) lose to 20 mid greens (weight ~.5 each); pure red is too bright (v > .97) to count
        val mixed = IntArray(5) { 0xFFE00000.toInt() } + IntArray(20) { 0xFF008000.toInt() }
        assertEquals(RING_CYAN, ringDominantColor(IntArray(5) { red }))
        assertTrue(ch(ringDominantColor(mixed), 8) > ch(ringDominantColor(mixed), 16))
    }

    @Test fun dominantColorFallsBackToCyanWithoutAQualifyingPixel() {
        assertEquals(RING_CYAN, ringDominantColor(IntArray(0)))
        assertEquals(RING_CYAN, ringDominantColor(intArrayOf(0xFF808080.toInt(), 0xFF050505.toInt(), 0xFFFF8080.toInt(), 0x40FF0000.toInt(), 0xFF2A2020.toInt())))
        assertEquals(0xFF00E5FF.toInt(), RING_CYAN)
    }

    @Test fun monochromeSymbolUsesValidAccentWithAValueFloor() {
        val tint = ringSymbolTint(intArrayOf(white, white, white), 0xFF102030.toInt()) { error("artwork not needed") }!!
        assertEquals(140f, ch(tint, 0).toFloat(), 2f); assertEquals(47f, ch(tint, 16).toFloat(), 2f)
        val bright = ringSymbolTint(intArrayOf(white), 0xFFFF0000.toInt()) { null }
        assertEquals(red, bright)
    }

    @Test fun coloredSymbolKeepsItsOwnColors() {
        assertNull(ringSymbolTint(intArrayOf(red), 0xFF00FF00.toInt()) { error("not needed") })
    }

    @Test fun invalidAccentUsesArtworkDominantColorElseCyan() {
        val artwork = IntArray(4) { 0xFF0000C8.toInt() }
        val tint = ringSymbolTint(intArrayOf(white), 0, { artwork })!!
        assertNotEquals(RING_CYAN, tint); assertTrue(ch(tint, 0) > ch(tint, 16))
        assertEquals(RING_CYAN, ringSymbolTint(intArrayOf(white), 0) { null })
        assertEquals(RING_CYAN, ringSymbolTint(intArrayOf(white), 0) { IntArray(3) { 0xFF808080.toInt() } })
    }

    @Test fun tintReplacesRgbAndKeepsGlyphAlpha() {
        assertArrayEquals(intArrayOf(0x80123456.toInt(), 0x00123456, 0xFF123456.toInt()),
            ringTintPixels(intArrayOf(0x80FFFFFF.toInt(), 0x00000000, 0xFF000000.toInt()), 0xFF123456.toInt()))
    }

    @Test fun valueFloorOnlyRaises() {
        assertEquals(0xFF8C8C8C.toInt(), ringRaiseValue(0xFF404040.toInt()))
        assertEquals(0xFFFFFFFF.toInt(), ringRaiseValue(white))
    }

    @Test fun whiteIsTheReferenceGrayscaleWithAlphaKept() {
        // W = clamp(0.85 * (.213R + .715G + .072B) + 40); R'=G'=B'=W; alpha untouched
        fun w(c: Int) = ringWhitePixels(intArrayOf(c))[0]
        assertEquals(0xFF282828.toInt(), w(0xFF000000.toInt())) // black -> 40
        assertEquals(white, w(white)) // 256.75 clamps to 255
        assertEquals(0xFF565656.toInt(), w(red)) // 86
        assertEquals(0xFFC3C3C3.toInt(), w(0xFF00FF00.toInt())) // 195
        assertEquals(0xFF383838.toInt(), w(0xFF0000FF.toInt())) // 56
        val gray = w(0xFF808080.toInt()); assertEquals(ch(gray, 16), ch(gray, 8)); assertEquals(ch(gray, 8), ch(gray, 0))
        assertEquals(0.85 * 128 + 40, ch(gray, 0).toDouble(), 1.0)
    }

    @Test fun whiteKeepsEveryAlphaAndNeverMakesAFlatSilhouette() {
        val out = ringWhitePixels(intArrayOf(0x00FF0000, 0x80FF0000.toInt(), 0xFFFF0000.toInt(), 0xFF000000.toInt()))
        assertEquals(listOf(0x00, 0x80, 0xFF, 0xFF), out.map { it ushr 24 })
        assertEquals(0x56, ch(out[2], 0)); assertEquals(0x28, ch(out[3], 0)) // different inputs stay different
        for (p in out) { assertEquals(ch(p, 16), ch(p, 8)); assertEquals(ch(p, 8), ch(p, 0)) }
    }

    @Test fun colorModeDefaultsToWhiteWhenMissingOrInvalid() {
        assertEquals(RingColorMode.White, RingColorMode.fromStored(null))
        assertEquals(RingColorMode.White, RingColorMode.fromStored("bogus"))
        assertEquals(RingColorMode.White, RingColorMode.fromStored(""))
        assertEquals(RingColorMode.White, RingColorMode.fromStored("White"))
        assertEquals(RingColorMode.Color, RingColorMode.fromStored("Color"))
    }
}
