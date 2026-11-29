package com.galaxyrio.gracelauncher.ring

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Current display size in dp plus its Surface.ROTATION_* (0..3). */
data class RingFrame(val width: Float, val height: Float, val rotation: Int) {
    val naturalWidth get() = if (rotation % 2 == 1) height else width
    val naturalHeight get() = if (rotation % 2 == 1) width else height
}

data class DpRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
}

/** Auto-detected anchor, in natural-display dp. */
data class RingDefaults(val centerX: Float, val centerY: Float, val diameter: Int)

/** Saved geometry; a null diameter follows the detected default. Natural-display dp. */
data class RingCalibration(val offsetX: Int = 0, val offsetY: Int = 0, val diameter: Int? = null, val thickness: Int = 3) {
    companion object {
        val RESET = RingCalibration()
        fun fromStored(offsetX: Int?, offsetY: Int?, diameter: Int?, thickness: Int?) = RingCalibration(
            (offsetX ?: 0).coerceIn(-RingGeometry.MAX_OFFSET, RingGeometry.MAX_OFFSET),
            (offsetY ?: 0).coerceIn(-RingGeometry.MAX_OFFSET, RingGeometry.MAX_OFFSET),
            diameter?.coerceIn(RingGeometry.MIN_DIAMETER, RingGeometry.MAX_DIAMETER),
            (thickness ?: 3).coerceIn(RingGeometry.MIN_THICKNESS, RingGeometry.MAX_THICKNESS),
        )
    }
}

data class RingResolved(val offsetX: Int, val offsetY: Int, val diameter: Int, val thickness: Int)

/** Outer diameter/thickness in dp; centre in the current (rotated) frame. */
data class RingPlacement(val centerX: Float, val centerY: Float, val outer: Float, val thickness: Float)

/** Typed numeric input: a finite number, rounded to whole dp; anything else is rejected. */
fun parseRingDp(text: String, range: IntRange? = null): Int? =
    text.trim().toDoubleOrNull()?.takeIf { it.isFinite() && abs(it) < Int.MAX_VALUE }?.roundToInt()?.takeIf { range == null || it in range }

object RingGeometry {
    const val MIN_DIAMETER = 12
    const val MAX_DIAMETER = 120
    const val MIN_THICKNESS = 1
    const val MAX_THICKNESS = 12
    const val MAX_OFFSET = 5000
    private const val OPENING = 2
    private const val FALLBACK_TOP = 24
    private const val FALLBACK_DIAMETER = 32

    /** Thickness cannot leave less than a 2 dp inner opening. */
    fun maxThickness(diameter: Int) = min(MAX_THICKNESS, max(MIN_THICKNESS, (diameter - OPENING) / 2))

    /** Rectangles are not lens detection: pick the smallest cutout (then top-left) so the choice is deterministic. */
    fun pickCutout(rects: List<DpRect>): DpRect? = rects.filter { it.width > 0f && it.height > 0f }
        .minWithOrNull(compareBy({ it.width * it.height }, { it.top }, { it.left }))

    fun defaults(frame: RingFrame, cutout: DpRect?): RingDefaults {
        val w = frame.naturalWidth
        if (cutout == null) return RingDefaults(w / 2f, FALLBACK_TOP.toFloat(), FALLBACK_DIAMETER)
        val (x, y) = toNatural(frame, (cutout.left + cutout.right) / 2f, (cutout.top + cutout.bottom) / 2f)
        return RingDefaults(x, y, (max(cutout.width, cutout.height) + 8f).roundToInt().coerceIn(MIN_DIAMETER, MAX_DIAMETER))
    }

    fun resolve(cal: RingCalibration, defaults: RingDefaults, naturalWidth: Float, naturalHeight: Float): RingResolved {
        val diameter = (cal.diameter ?: defaults.diameter).coerceIn(MIN_DIAMETER, MAX_DIAMETER)
        val mx = naturalWidth.toInt().coerceIn(0, MAX_OFFSET); val my = naturalHeight.toInt().coerceIn(0, MAX_OFFSET)
        return RingResolved(cal.offsetX.coerceIn(-mx, mx), cal.offsetY.coerceIn(-my, my), diameter,
            cal.thickness.coerceIn(MIN_THICKNESS, maxThickness(diameter)))
    }

    /** Natural-display coordinates -> the current frame, then kept fully visible without touching saved values. */
    fun place(frame: RingFrame, defaults: RingDefaults, r: RingResolved): RingPlacement {
        val (x, y) = fromNatural(frame, defaults.centerX + r.offsetX, defaults.centerY + r.offsetY)
        val half = r.diameter / 2f
        return RingPlacement(x.coerceIn(half, max(half, frame.width - half)), y.coerceIn(half, max(half, frame.height - half)),
            r.diameter.toFloat(), r.thickness.toFloat())
    }

    private fun fromNatural(f: RingFrame, x: Float, y: Float) = when (f.rotation) {
        1 -> y to f.naturalWidth - x
        2 -> f.naturalWidth - x to f.naturalHeight - y
        3 -> f.naturalHeight - y to x
        else -> x to y
    }

    private fun toNatural(f: RingFrame, x: Float, y: Float) = when (f.rotation) {
        1 -> f.naturalWidth - y to x
        2 -> f.naturalWidth - x to f.naturalHeight - y
        3 -> y to f.naturalHeight - x
        else -> x to y
    }
}
