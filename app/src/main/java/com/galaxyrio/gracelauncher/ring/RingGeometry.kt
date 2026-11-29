package com.galaxyrio.gracelauncher.ring

import kotlin.math.abs
import kotlin.math.floor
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

/** Auto-detected anchor in natural-display dp: row centre X, row top Y, default icon size. */
data class RingDefaults(val centerX: Float, val top: Float, val size: Int)

/** Saved geometry; a null size follows the detected default. Natural-display dp. The stored key stays "diameter". */
data class RingCalibration(val offsetX: Int = 0, val offsetY: Int = 0, val size: Int? = null) {
    companion object {
        val RESET = RingCalibration()
        fun fromStored(offsetX: Int?, offsetY: Int?, size: Int?) = RingCalibration(
            (offsetX ?: 0).coerceIn(-RingGeometry.MAX_OFFSET, RingGeometry.MAX_OFFSET),
            (offsetY ?: 0).coerceIn(-RingGeometry.MAX_OFFSET, RingGeometry.MAX_OFFSET),
            size?.coerceIn(RingGeometry.MIN_SIZE, RingGeometry.MAX_SIZE),
        )
    }
}

data class RingResolved(val offsetX: Int, val offsetY: Int, val size: Int)

/** A horizontal row of [count] square icons in the current (rotated) frame, dp. */
data class RingRow(val left: Float, val top: Float, val size: Float, val count: Int) {
    fun leftOf(index: Int) = left + index * (size + RingGeometry.GAP)
}

/** Typed numeric input: a finite number, rounded to whole dp; anything else is rejected. */
fun parseRingDp(text: String, range: IntRange? = null): Int? =
    text.trim().toDoubleOrNull()?.takeIf { it.isFinite() && abs(it) < Int.MAX_VALUE }?.roundToInt()?.takeIf { range == null || it in range }

object RingGeometry {
    const val MIN_SIZE = 12
    const val MAX_SIZE = 120
    const val MAX_OFFSET = 5000
    const val GAP = 12f
    private const val CUTOUT_CLEARANCE = 8f
    private const val FALLBACK_TOP = 8f
    private const val FALLBACK_SIZE = 32

    /** Rectangles are not lens detection: pick the smallest cutout (then top-left) so the choice is deterministic. */
    fun pickCutout(rects: List<DpRect>): DpRect? = rects.filter { it.width > 0f && it.height > 0f }
        .minWithOrNull(compareBy({ it.width * it.height }, { it.top }, { it.left }))

    /** Row top sits 8 dp below the cutout; no cutout keeps the old top-centre spot (centre 24 dp down, 32 dp icons). */
    fun defaults(frame: RingFrame, cutout: DpRect?): RingDefaults {
        if (cutout == null) return RingDefaults(frame.naturalWidth / 2f, FALLBACK_TOP, FALLBACK_SIZE)
        val a = toNatural(frame, cutout.left, cutout.top); val b = toNatural(frame, cutout.right, cutout.bottom)
        return RingDefaults((a.first + b.first) / 2f, max(a.second, b.second) + CUTOUT_CLEARANCE,
            (max(cutout.width, cutout.height) + 8f).roundToInt().coerceIn(MIN_SIZE, MAX_SIZE))
    }

    fun resolve(cal: RingCalibration, defaults: RingDefaults, naturalWidth: Float, naturalHeight: Float): RingResolved {
        val mx = naturalWidth.toInt().coerceIn(0, MAX_OFFSET); val my = naturalHeight.toInt().coerceIn(0, MAX_OFFSET)
        return RingResolved(cal.offsetX.coerceIn(-mx, mx), cal.offsetY.coerceIn(-my, my), (cal.size ?: defaults.size).coerceIn(MIN_SIZE, MAX_SIZE))
    }

    /** How many icons of [size] dp fit across [width] dp with 12 dp gaps. */
    fun fitCount(width: Float, size: Int): Int = floor((width + GAP) / (size + GAP)).toInt().coerceAtLeast(0)

    /** Natural-display centre -> current frame, centred as a row, then kept fully visible without touching saved values. */
    fun place(frame: RingFrame, defaults: RingDefaults, r: RingResolved, count: Int): RingRow {
        val (cx, cy) = fromNatural(frame, defaults.centerX + r.offsetX, defaults.top + r.size / 2f + r.offsetY)
        val width = if (count > 0) count * r.size + (count - 1) * GAP else 0f
        return RingRow((cx - width / 2f).coerceIn(0f, max(0f, frame.width - width)),
            (cy - r.size / 2f).coerceIn(0f, max(0f, frame.height - r.size)), r.size.toFloat(), count)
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
