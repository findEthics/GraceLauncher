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
 * Stock icons only (no customized launcher artwork, no URI/file/network loading).
 * shortcut: runs on the caller's (main) thread with a <=256 px raster, upgrade to a background loader if icon sets grow.
 */
internal class RingIconCache(private val context: Context) {
    private val cache = RingIndicatorCache<UserHandle, Bitmap>(
        stock = { item ->
            artwork(item, false)?.let { drawable ->
                val sample = raster(drawable, MIN_WORK)
                try { ringDominantColor(pixels(sample)) } finally { sample.recycle() }
            }
        },
        glyph = { item, size -> symbol(item)?.let { drawable ->
            val sample = raster(drawable, size)
            try { pixels(sample) } finally { sample.recycle() }
        } },
        white = { item, size -> runCatching {
            val raw = symbol(item) ?: artwork(item, true) ?: return@runCatching null
            white(raster(raw, size))
        }.getOrNull() },
        bitmap = ::bitmapOf,
    )

    /** Only pass eligible, freshly profile-validated notification items. */
    fun prepare(items: List<RingItem<UserHandle>>, sizePx: Int, colorMode: RingColorMode) =
        cache.prepare(items, sizePx.coerceIn(MIN_WORK, MAX_WORK), colorMode)

    fun clearRendered() = cache.clearRendered()
    fun clear() = cache.clear()

    private fun symbol(item: RingItem<UserHandle>): Drawable? {
        // Cross-user resources need permission we do not request; Color uses a dot, White keeps badged artwork.
        val own = item.user == Process.myUserHandle()
        return if (own) item.icon?.let { icon ->
            runCatching { context.createPackageContext(icon.packageName, 0).getDrawable(icon.resId) }.getOrNull()
        } else null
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
