package com.galaxyrio.gracelauncher

import com.galaxyrio.gracelauncher.ring.*
import org.junit.Assert.*
import org.junit.Test

class NotificationRingGeometryTest {
    private val portrait = RingFrame(400f, 900f, 0)

    @Test fun fallbackAnchorsTopCenterWithDefaultSize() {
        val d = RingGeometry.defaults(portrait, null)
        assertEquals(200f, d.centerX, 0.01f); assertEquals(8f, d.top, 0.01f); assertEquals(32, d.size)
        assertEquals(24f, d.top + d.size / 2f, 0.01f) // same centre as the old fallback ring
    }

    @Test fun rowTopSitsEightDpBelowTheCutout() {
        val d = RingGeometry.defaults(portrait, DpRect(190f, 10f, 210f, 26f))
        assertEquals(200f, d.centerX, 0.01f); assertEquals(34f, d.top, 0.01f); assertEquals(28, d.size)
    }

    @Test fun defaultSizeIsBounded() {
        assertEquals(120, RingGeometry.defaults(portrait, DpRect(0f, 0f, 300f, 5f)).size)
        assertEquals(12, RingGeometry.defaults(portrait, DpRect(0f, 0f, 1f, 1f)).size)
    }

    @Test fun deterministicCutoutIsSmallestThenTopLeft() {
        val notch = DpRect(100f, 0f, 300f, 30f); val hole = DpRect(10f, 5f, 30f, 25f)
        assertEquals(hole, RingGeometry.pickCutout(listOf(notch, hole)))
        assertEquals(hole, RingGeometry.pickCutout(listOf(hole, notch)))
        assertNull(RingGeometry.pickCutout(emptyList()))
        assertNull(RingGeometry.pickCutout(listOf(DpRect(0f, 0f, 0f, 10f))))
    }

    @Test fun resolveClampsOffsetsAndSize() {
        val r = RingGeometry.resolve(RingCalibration(offsetX = 99999, offsetY = -99999, size = 1000), RingGeometry.defaults(portrait, null), 400f, 900f)
        assertEquals(400, r.offsetX); assertEquals(-900, r.offsetY); assertEquals(120, r.size)
        assertEquals(32, RingGeometry.resolve(RingCalibration(), RingGeometry.defaults(portrait, null), 400f, 900f).size)
    }

    @Test fun storedValuesAreValidated() {
        val c = RingCalibration.fromStored(offsetX = Int.MAX_VALUE, offsetY = null, size = -5)
        assertEquals(RingGeometry.MAX_OFFSET, c.offsetX); assertEquals(0, c.offsetY); assertEquals(12, c.size)
        assertNull(RingCalibration.fromStored(null, null, null).size)
    }

    @Test fun typedInputMustBeFiniteNumber() {
        assertEquals(12, parseRingDp("12")); assertEquals(-7, parseRingDp(" -7 ")); assertEquals(13, parseRingDp("12.6"))
        assertNull(parseRingDp("")); assertNull(parseRingDp("abc")); assertNull(parseRingDp("NaN")); assertNull(parseRingDp("Infinity"))
    }

    @Test fun typedInputIsRangeChecked() {
        assertEquals(12, parseRingDp("12", 12..120)); assertNull(parseRingDp("11", 12..120)); assertNull(parseRingDp("121", 12..120))
        assertEquals(-5, parseRingDp("-5", -400..400)); assertNull(parseRingDp("x", 1..12))
    }

    @Test fun fitCountUsesTwelveDpGaps() {
        assertEquals(9, RingGeometry.fitCount(400f, 32)) // 9*32 + 8*12 = 384 <= 400 < 10*32 + 9*12
        assertEquals(3, RingGeometry.fitCount(400f, 120)) // 3*120 + 24 = 384
        assertEquals(0, RingGeometry.fitCount(50f, 60))
    }

    @Test fun rowIsCentredWithFixedGaps() {
        val d = RingDefaults(200f, 8f, 32)
        val row = RingGeometry.place(portrait, d, RingResolved(0, 0, 32), 3)
        assertEquals(140f, row.left, 0.01f); assertEquals(8f, row.top, 0.01f); assertEquals(32f, row.size, 0.01f); assertEquals(3, row.count)
        assertEquals(140f, row.leftOf(0), 0.01f); assertEquals(184f, row.leftOf(1), 0.01f); assertEquals(228f, row.leftOf(2), 0.01f)
    }

    @Test fun offsetsMoveTheWholeRowCentre() {
        val row = RingGeometry.place(portrait, RingDefaults(200f, 8f, 32), RingResolved(10, 20, 32), 1)
        assertEquals(194f, row.left, 0.01f); assertEquals(28f, row.top, 0.01f)
    }

    @Test fun placementRotatesTheCentreButKeepsTheRowHorizontal() {
        val d = RingDefaults(200f, 8f, 32)
        val r = RingResolved(0, 0, 32)
        val p90 = RingGeometry.place(RingFrame(900f, 400f, 1), d, r, 1)
        assertEquals(8f, p90.left, 0.01f); assertEquals(184f, p90.top, 0.01f)
        val p270 = RingGeometry.place(RingFrame(900f, 400f, 3), d, r, 1)
        assertEquals(860f, p270.left, 0.01f); assertEquals(184f, p270.top, 0.01f)
        val p180 = RingGeometry.place(RingFrame(400f, 900f, 2), d, r, 1)
        assertEquals(184f, p180.left, 0.01f); assertEquals(860f, p180.top, 0.01f)
    }

    @Test fun cutoutDetectedInLandscapeMapsBackToNaturalDefaults() {
        val d = RingGeometry.defaults(RingFrame(900f, 400f, 1), DpRect(8f, 190f, 28f, 210f))
        assertEquals(200f, d.centerX, 0.01f); assertEquals(36f, d.top, 0.01f)
    }

    @Test fun rowStaysVisibleWithoutChangingSavedValues() {
        val d = RingDefaults(200f, 8f, 32)
        val saved = RingCalibration(offsetX = -400, offsetY = -900, size = 100)
        val r = RingGeometry.resolve(saved, d, 400f, 900f)
        val row = RingGeometry.place(portrait, d, r, 2)
        assertEquals(0f, row.left, 0.01f); assertEquals(0f, row.top, 0.01f)
        assertEquals(-400, saved.offsetX)
        val edge = RingGeometry.place(portrait, d, RingResolved(400, 900, 100), 2)
        assertEquals(400f - (2 * 100f + 12f), edge.left, 0.01f); assertEquals(800f, edge.top, 0.01f)
    }

    @Test fun resetKeepsNothingButDefaults() {
        assertEquals(RingCalibration(), RingCalibration.RESET); assertNull(RingCalibration.RESET.size)
    }
}
