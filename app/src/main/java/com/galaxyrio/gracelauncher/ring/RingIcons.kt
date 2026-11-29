package com.galaxyrio.gracelauncher.ring

import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.UserHandle

/**
 * Resolves one tray symbol per [RingItem] into a small bitmap (RAM only, rebuilt per eligible set, never per frame).
 * Stock icons only (no customized launcher artwork, no URI/file/network loading); any failure omits that icon.
 * shortcut: runs on the caller's (main) thread with a <=256 px raster, upgrade to a background loader if icon sets grow.
 */
class RingIconCache(private val context: Context) {
    private data class Key(val user: UserHandle, val pkg: String, val resId: Int?, val accent: Int, val colorMode: RingColorMode)
    private var cache = HashMap<Key, Bitmap?>()

    /** Bitmaps for [items] in order (null = unresolvable); entries for items no longer present are evicted. */
    fun resolve(items: List<RingItem<UserHandle>>, sizePx: Int, colorMode: RingColorMode): List<Bitmap?> {
        val work = sizePx.coerceIn(MIN_WORK, MAX_WORK)
        val next = HashMap<Key, Bitmap?>()
        val out = items.map { item ->
            val key = Key(item.user, item.packageName, item.icon?.resId, item.accent, colorMode)
            next.getOrPut(key) { if (cache.containsKey(key)) cache[key] else runCatching { load(item, work, colorMode) }.getOrNull() }
        }
        cache = next
        return out
    }

    fun clear() { cache = HashMap() }

    private fun load(item: RingItem<UserHandle>, work: Int, colorMode: RingColorMode): Bitmap? {
        // shortcut: a work-profile notification's resource cannot be loaded without cross-user permission, so it uses its badged app artwork.
        val own = item.user == Process.myUserHandle()
        val symbol = if (own) item.icon?.let { icon ->
            runCatching { context.createPackageContext(icon.packageName, 0).getDrawable(icon.resId) }.getOrNull()
        } else null
        if (colorMode == RingColorMode.White) { // raw symbol or badged artwork, no accent/dominant-color work
            val raw = symbol ?: artwork(item, true) ?: return null
            return white(raster(raw, work))
        }
        if (symbol != null) {
            val pixels = pixels(raster(symbol, work))
            val tint = ringSymbolTint(pixels, item.accent) { artwork(item, false)?.let { pixels(raster(it, MIN_WORK)) } }
            return if (tint == null) raster(symbol, work) else bitmapOf(ringTintPixels(pixels, tint), work)
        }
        return artwork(item, true)?.let { raster(it, work) }
    }

    /** Stock app artwork; badged for non-owner profiles when [badged]. */
    private fun artwork(item: RingItem<UserHandle>, badged: Boolean): Drawable? {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val activity = launcherApps?.getActivityList(item.packageName, item.user)?.firstOrNull()
        if (activity != null) return if (badged) activity.getBadgedIcon(0) else activity.getIcon(0)
        if (item.user != Process.myUserHandle()) return null
        return context.packageManager.getApplicationIcon(item.packageName)
    }

    private fun raster(d: Drawable, px: Int): Bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also {
        val c = Canvas(it); d.mutate().setBounds(0, 0, px, px); d.draw(c)
    }

    private fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    private fun white(b: Bitmap) = bitmapOf(ringWhitePixels(pixels(b)), b.width)

    private fun bitmapOf(px: IntArray, w: Int) = Bitmap.createBitmap(px, w, px.size / w, Bitmap.Config.ARGB_8888)

    private companion object { const val MIN_WORK = 96; const val MAX_WORK = 256 }
}
