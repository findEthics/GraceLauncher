package com.galaxyrio.gracelauncher.ring

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Pure ARGB-int helpers (no android.graphics, so JVM tests exercise the real decisions). HSV: h 0..360, s/v 0..1.
private fun hsv(c: Int): FloatArray {
    val r = (c shr 16 and 0xFF) / 255f; val g = (c shr 8 and 0xFF) / 255f; val b = (c and 0xFF) / 255f
    val mx = max(r, max(g, b)); val d = mx - min(r, min(g, b))
    val h = when {
        d == 0f -> 0f
        mx == r -> 60f * (((g - b) / d + 6f) % 6f)
        mx == g -> 60f * ((b - r) / d + 2f)
        else -> 60f * ((r - g) / d + 4f)
    }
    return floatArrayOf(h, if (mx == 0f) 0f else d / mx, mx)
}

private fun fromHsv(h: Float, s: Float, v: Float, alpha: Int = 0xFF): Int {
    fun f(n: Int): Int { val k = (n + h / 60f) % 6f; return ((v - v * s * max(0f, min(min(k, 4f - k), 1f))) * 255f).roundToInt() }
    return alpha shl 24 or (f(5) shl 16) or (f(3) shl 8) or f(1)
}

private fun alpha(c: Int) = c ushr 24

/** Notification.color is usable only when opaque, saturated and not near-black. */
fun ringAccentValid(color: Int): Boolean = alpha(color) >= 250 && hsv(color).let { it[1] >= 0.15f && it[2] >= 0.12f }

/** Heaviest of 12 hue buckets (weight s*v), averaged and brightened; null when no pixel qualifies. */
fun ringDominantColor(pixels: IntArray): Int? {
    val weight = DoubleArray(12); val r = DoubleArray(12); val g = DoubleArray(12); val b = DoubleArray(12)
    for (p in pixels) {
        if (alpha(p) < 128) continue
        val (h, s, v) = hsv(p).let { Triple(it[0], it[1], it[2]) }
        if (s < 0.25f || v < 0.20f) continue
        val i = min(11, floor(h / 30f).toInt()); val w = (s * v).toDouble()
        weight[i] += w; r[i] += w * (p shr 16 and 0xFF); g[i] += w * (p shr 8 and 0xFF); b[i] += w * (p and 0xFF)
    }
    val best = weight.indices.maxByOrNull { weight[it] } ?: return null
    if (weight[best] <= 0.0) return null
    val avg = 0xFF shl 24 or ((r[best] / weight[best]).roundToInt() shl 16) or ((g[best] / weight[best]).roundToInt() shl 8) or (b[best] / weight[best]).roundToInt()
    val (h, s, v) = hsv(avg).let { Triple(it[0], it[1], it[2]) }
    return fromHsv(h, min(1f, s * 1.25f + 0.10f), min(1f, v * 1.15f + 0.10f))
}

/** Lifts HSV value to at least 0.55 so a monochrome glyph stays visible on black. */
fun ringRaiseValue(color: Int): Int = hsv(color).let { if (it[2] >= 0.55f) color else fromHsv(it[0], it[1], 0.55f, alpha(color)) }

data class RingTint(val color: Int, val fromTheme: Boolean)

/** Null requests the current Material primary, supplied lazily once per evaluation. */
fun ringSymbolTint(stock: Int?, accent: Int): RingTint? = when {
    stock != null -> RingTint(stock, false)
    ringAccentValid(accent) -> RingTint(ringRaiseValue(accent), false)
    else -> null
}

/** Replaces glyph RGB, keeping each pixel's alpha. */
fun ringTintPixels(pixels: IntArray, tint: Int): IntArray = IntArray(pixels.size) { (pixels[it] and 0xFF000000.toInt()) or (tint and 0xFFFFFF) }

/** Every glyph is a mask in Color mode; unavailable glyphs use a centered, antialiased dot. */
fun ringColorPixels(symbol: IntArray?, size: Int, tint: Int): IntArray {
    if (symbol != null) return ringTintPixels(symbol, tint)
    val radius = size / 8f
    return IntArray(size * size) { i ->
        val x = i % size + 0.5f - size / 2f; val y = i / size + 0.5f - size / 2f
        val a = ((radius + 0.5f - sqrt(x * x + y * y)).coerceIn(0f, 1f) * 255).roundToInt()
        (a shl 24) or (tint and 0xFFFFFF)
    }
}

/** Reference grayscale/brightness (zoff99/aod AppIconCache): W = clamp(0.85 * (.213R + .715G + .072B) + 40); RGB = W, alpha kept. */
fun ringWhitePixels(pixels: IntArray): IntArray = IntArray(pixels.size) {
    val p = pixels[it]
    val w = (0.85 * (0.213 * (p shr 16 and 0xFF) + 0.715 * (p shr 8 and 0xFF) + 0.072 * (p and 0xFF)) + 40).roundToInt().coerceIn(0, 255)
    (p and 0xFF000000.toInt()) or (w shl 16) or (w shl 8) or w
}
