package com.galaxyrio.gracelauncher.ring

/** Prepared rendering policy shared by live AOD and preview; platform loading stays at the boundary. */
internal class RingIndicatorCache<U, T>(
    private val stock: (RingItem<U>) -> Int?,
    private val glyph: (RingItem<U>, Int) -> IntArray?,
    private val white: (RingItem<U>, Int) -> T?,
    private val bitmap: (IntArray, Int) -> T,
) {
    private data class App<U>(val user: U, val pkg: String)
    private data class Key<U>(val app: App<U>, val icon: RingIconSource?, val accent: Int, val size: Int, val mode: RingColorMode)
    internal class Entry<T>(val pixels: IntArray?, var tint: RingTint?, var bitmap: T?)
    // shortcut: no package/profile invalidation callback in this owner; stock results expire at 64 LRU entries or owner disposal.
    private val stocks = object : LinkedHashMap<App<U>, Int?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<App<U>, Int?>) = size > 64
    }
    private var rendered = HashMap<Key<U>, Entry<T>>()

    inner class Prepared internal constructor(private val entries: List<Pair<Int, Entry<T>>>) {
        val needsTheme: Boolean get() = entries.any { it.second.tint?.fromTheme != false }

        fun render(themeAccent: () -> Int): List<T?> {
            val theme by lazy(themeAccent)
            return entries.map { (size, entry) ->
                if (entry.tint?.fromTheme == true || entry.tint == null && entry.bitmap == null) {
                    val tint = RingTint(theme, true)
                    if (entry.tint != tint || entry.bitmap == null) {
                        entry.bitmap = bitmap(ringColorPixels(entry.pixels, size, tint.color), size)
                        entry.tint = tint
                    }
                }
                entry.bitmap
            }
        }
    }

    fun prepare(items: List<RingItem<U>>, size: Int, mode: RingColorMode): Prepared {
        val next = HashMap<Key<U>, Entry<T>>()
        val entries = items.map { item ->
            val app = App(item.user, item.packageName)
            val key = Key(app, item.icon, item.accent, size, mode)
            val entry = next.getOrPut(key) {
                rendered[key] ?: if (mode == RingColorMode.White) Entry(null, RingTint(0, false), white(item, size)) else {
                    val color = if (stocks.containsKey(app)) stocks[app] else runCatching { stock(item) }.getOrNull().also { stocks[app] = it }
                    val tint = ringSymbolTint(color, item.accent)
                    val pixels = runCatching { glyph(item, size) }.getOrNull()
                    Entry(if (tint == null) pixels else null, tint,
                        tint?.let { bitmap(ringColorPixels(pixels, size, it.color), size) })
                }
            }
            size to entry
        }
        // Keep the current evaluation stable even when there are more than 64 distinct notifications.
        rendered = HashMap(next.entries.take(64).associate { it.toPair() })
        return Prepared(entries)
    }

    fun clearRendered() { rendered.clear() }
    fun clear() { clearRendered(); stocks.clear() }
}
