package com.galaxyrio.gracelauncher

import com.galaxyrio.gracelauncher.ring.*
import org.junit.Assert.*
import org.junit.Test

class NotificationRingGeometryTest {
    private val portrait = RingFrame(400f, 900f, 0)

    @Test fun fallbackAnchorsTopCenterWithDefaultSize() {
        val d = RingGeometry.defaults(portrait, null)
        assertEquals(200f, d.centerX, 0.01f); assertEquals(24f, d.centerY, 0.01f); assertEquals(32, d.diameter)
    }

    @Test fun detectedCutoutCentersAndAddsEightDp() {
        val d = RingGeometry.defaults(portrait, DpRect(190f, 10f, 210f, 26f))
        assertEquals(200f, d.centerX, 0.01f); assertEquals(18f, d.centerY, 0.01f); assertEquals(28, d.diameter)
    }

    @Test fun detectedDiameterIsBounded() {
        assertEquals(120, RingGeometry.defaults(portrait, DpRect(0f, 0f, 300f, 5f)).diameter)
        assertEquals(12, RingGeometry.defaults(portrait, DpRect(0f, 0f, 1f, 1f)).diameter)
    }

    @Test fun deterministicCutoutIsSmallestThenTopLeft() {
        val notch = DpRect(100f, 0f, 300f, 30f); val hole = DpRect(10f, 5f, 30f, 25f)
        assertEquals(hole, RingGeometry.pickCutout(listOf(notch, hole)))
        assertEquals(hole, RingGeometry.pickCutout(listOf(hole, notch)))
        assertNull(RingGeometry.pickCutout(emptyList()))
        assertNull(RingGeometry.pickCutout(listOf(DpRect(0f, 0f, 0f, 10f))))
    }

    @Test fun thicknessKeepsTwoDpOpening() {
        assertEquals(5, RingGeometry.maxThickness(12))
        assertEquals(12, RingGeometry.maxThickness(120))
        val r = RingGeometry.resolve(RingCalibration(diameter = 12, thickness = 12), RingGeometry.defaults(portrait, null), 400f, 900f)
        assertEquals(5, r.thickness); assertEquals(12, r.diameter)
    }

    @Test fun resolveClampsEverything() {
        val r = RingGeometry.resolve(RingCalibration(offsetX = 99999, offsetY = -99999, diameter = 1000, thickness = 0), RingGeometry.defaults(portrait, null), 400f, 900f)
        assertEquals(400, r.offsetX); assertEquals(-900, r.offsetY); assertEquals(120, r.diameter); assertEquals(1, r.thickness)
    }

    @Test fun storedValuesAreValidated() {
        val c = RingCalibration.fromStored(offsetX = Int.MAX_VALUE, offsetY = null, diameter = -5, thickness = 99)
        assertEquals(RingGeometry.MAX_OFFSET, c.offsetX); assertEquals(0, c.offsetY); assertEquals(12, c.diameter); assertEquals(12, c.thickness)
        assertNull(RingCalibration.fromStored(null, null, null, null).diameter)
    }

    @Test fun typedInputMustBeFiniteNumber() {
        assertEquals(12, parseRingDp("12")); assertEquals(-7, parseRingDp(" -7 ")); assertEquals(13, parseRingDp("12.6"))
        assertNull(parseRingDp("")); assertNull(parseRingDp("abc")); assertNull(parseRingDp("NaN")); assertNull(parseRingDp("Infinity"))
    }

    @Test fun typedInputIsRangeChecked() {
        assertEquals(12, parseRingDp("12", 12..120)); assertNull(parseRingDp("11", 12..120)); assertNull(parseRingDp("121", 12..120))
        assertEquals(-5, parseRingDp("-5", -400..400)); assertNull(parseRingDp("x", 1..12))
    }

    @Test fun placementRotatesWholeGeometry() {
        val d = RingDefaults(centerX = 200f, centerY = 24f, diameter = 32)
        val cal = RingResolved(0, 0, 32, 3)
        // natural 400x900; rotation 90 -> current frame 900x400, natural top-center is left-center
        val p90 = RingGeometry.place(RingFrame(900f, 400f, 1), d, cal)
        assertEquals(24f, p90.centerX, 0.01f); assertEquals(200f, p90.centerY, 0.01f); assertEquals(32f, p90.outer, 0.01f)
        val p270 = RingGeometry.place(RingFrame(900f, 400f, 3), d, cal)
        assertEquals(876f, p270.centerX, 0.01f); assertEquals(200f, p270.centerY, 0.01f)
        val p180 = RingGeometry.place(RingFrame(400f, 900f, 2), d, cal)
        assertEquals(200f, p180.centerX, 0.01f); assertEquals(876f, p180.centerY, 0.01f)
    }

    @Test fun cutoutDetectedInLandscapeMapsBackToNaturalDefaults() {
        // rotation 90 puts natural top-center at the left edge
        val d = RingGeometry.defaults(RingFrame(900f, 400f, 1), DpRect(8f, 190f, 28f, 210f))
        assertEquals(200f, d.centerX, 0.01f); assertEquals(18f, d.centerY, 0.01f)
    }

    @Test fun placementStaysVisibleWithoutChangingSavedValues() {
        val d = RingDefaults(200f, 24f, 32)
        val cal = RingResolved(-5000, -5000, 100, 3)
        val p = RingGeometry.place(RingFrame(400f, 900f, 0), d, cal.copy(offsetX = -400, offsetY = -900))
        assertEquals(50f, p.centerX, 0.01f); assertEquals(50f, p.centerY, 0.01f)
        assertEquals(-5000, cal.offsetX)
    }

    @Test fun resetKeepsNothingButDefaults() {
        assertEquals(RingCalibration(), RingCalibration.RESET)
        assertNull(RingCalibration.RESET.diameter); assertEquals(3, RingCalibration.RESET.thickness)
    }
}
