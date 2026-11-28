package com.galaxyrio.gracelauncher.assistant

import android.content.SharedPreferences
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal enum class NewsRegion { WORLD, UK, EU, USA, INDIA, AUSTRALIA, JAPAN, CHINA }
internal enum class NewsTopic { TOP, WORLD, POLITICS, BUSINESS, TECH, SCIENCE, HEALTH, SPORTS, ENTERTAINMENT }

internal const val MAX_ACTIVE_FEEDS = 40
internal const val MAX_CUSTOM_FEEDS = 20

internal data class CustomFeed(val id: String, val url: String, val title: String)

/** Result of a selection change; anything but [Ok] leaves the saved selection untouched. */
internal sealed interface NewsEdit {
    data class Ok(val selection: NewsSelection) : NewsEdit
    /** The change would make [count] feeds active (> [MAX_ACTIVE_FEEDS]). */
    data class OverCap(val count: Int) : NewsEdit
    data object TooManyCustom : NewsEdit
    data object Duplicate : NewsEdit
}

/** User choice of regions × topics, per-feed overrides and own feeds. [enabledIds]/[disabledIds] override a catalog feed's `defaultOn`. */
internal data class NewsSelection(
    val regions: Set<NewsRegion>,
    val topics: Set<NewsTopic>,
    val enabledIds: Set<String>,
    val disabledIds: Set<String>,
    val custom: List<CustomFeed>,
) {
    fun visibleCatalog(catalog: List<NewsFeed> = NewsFeeds.ALL) =
        catalog.filter { it.region in regions && it.topics.any { t -> t in topics } }

    fun isChecked(feed: NewsFeed) = feed.id in enabledIds || (feed.defaultOn && feed.id !in disabledIds)

    fun activeFeeds(catalog: List<NewsFeed> = NewsFeeds.ALL): List<NewsFeed> =
        visibleCatalog(catalog).filter(::isChecked) + custom.map { NewsFeed(it.id, it.title, it.url) }

    fun toggleRegion(region: NewsRegion, catalog: List<NewsFeed> = NewsFeeds.ALL) =
        change(copy(regions = regions.toggle(region)), catalog)

    fun toggleTopic(topic: NewsTopic, catalog: List<NewsFeed> = NewsFeeds.ALL) =
        change(copy(topics = topics.toggle(topic)), catalog)

    fun setChecked(feed: NewsFeed, checked: Boolean, catalog: List<NewsFeed> = NewsFeeds.ALL) = change(
        if (checked) copy(enabledIds = enabledIds + feed.id, disabledIds = disabledIds - feed.id)
        else copy(enabledIds = enabledIds - feed.id, disabledIds = disabledIds + feed.id), catalog)

    /** [feed.url] is the final URL as fetched; duplicates are compared by [NewsFeedUrl.normalize] against catalog and custom feeds. */
    fun addCustom(feed: CustomFeed, catalog: List<NewsFeed> = NewsFeeds.ALL): NewsEdit {
        val key = NewsFeedUrl.normalize(feed.url)
        if (custom.size >= MAX_CUSTOM_FEEDS) return NewsEdit.TooManyCustom
        if (catalog.any { NewsFeedUrl.normalize(it.url) == key } || custom.any { NewsFeedUrl.normalize(it.url) == key }) return NewsEdit.Duplicate
        return change(copy(custom = custom + feed), catalog)
    }

    fun removeCustom(id: String) = copy(custom = custom.filterNot { it.id == id })

    fun isDuplicate(url: String, catalog: List<NewsFeed> = NewsFeeds.ALL): Boolean {
        val key = NewsFeedUrl.normalize(url)
        return catalog.any { NewsFeedUrl.normalize(it.url) == key } || custom.any { NewsFeedUrl.normalize(it.url) == key }
    }

    /** Removing is always allowed; a change that adds feeds past the cap is rejected. */
    private fun change(next: NewsSelection, catalog: List<NewsFeed>): NewsEdit {
        val count = next.activeFeeds(catalog).size
        return if (count > MAX_ACTIVE_FEEDS && count > activeFeeds(catalog).size) NewsEdit.OverCap(count) else NewsEdit.Ok(next)
    }

    companion object {
        val DEFAULT = NewsSelection(
            setOf(NewsRegion.WORLD, NewsRegion.UK, NewsRegion.EU, NewsRegion.USA, NewsRegion.INDIA),
            setOf(NewsTopic.TOP, NewsTopic.WORLD, NewsTopic.BUSINESS, NewsTopic.TECH, NewsTopic.SPORTS),
            emptySet(), emptySet(), emptyList(),
        )
    }
}

private fun <T> Set<T>.toggle(v: T) = if (v in this) this - v else this + v

/** Up to 4 catalog feeds of [region] for a one-off reply (topic-matching first, `defaultOn` preferred); settings are not touched. */
internal fun oneOffFeeds(region: NewsRegion, topic: NewsTopic?, catalog: List<NewsFeed> = NewsFeeds.ALL): List<NewsFeed> {
    val inRegion = catalog.filter { it.region == region }
    val pool = topic?.let { t -> inRegion.filter { t in it.topics } }?.takeIf { it.isNotEmpty() } ?: inRegion
    return pool.sortedByDescending { it.defaultOn }.take(4)
}

/** Strict HTTPS rules for user-added feed URLs (trust boundary). */
internal object NewsFeedUrl {
    enum class Error { INVALID, NOT_HTTPS, LOCAL }
    sealed interface Result { data class Valid(val url: String) : Result; data class Invalid(val error: Error) : Result }

    private const val MAX_LENGTH = 2048
    private val DOTTED_QUAD = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    // shortcut: only IP literals/local names are blocked, no DNS-resolution check; upgrade if feeds can be added from untrusted sources.
    fun validate(raw: String): Result {
        val text = raw.trim()
        if (text.isEmpty() || text.length > MAX_LENGTH) return Result.Invalid(Error.INVALID)
        val uri = try { URI(text) } catch (_: Exception) { return Result.Invalid(Error.INVALID) }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return Result.Invalid(Error.INVALID)
        if (scheme != "https") return Result.Invalid(Error.NOT_HTTPS)
        if (uri.rawUserInfo != null) return Result.Invalid(Error.INVALID)
        val host = uri.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return Result.Invalid(Error.INVALID)
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return Result.Invalid(Error.LOCAL)
        return when {
            host.startsWith("[") -> if (localIpv6(host.trim('[', ']'))) Result.Invalid(Error.LOCAL) else Result.Valid(text)
            DOTTED_QUAD.matches(host) -> when (localIpv4(host)) { null -> Result.Invalid(Error.INVALID); true -> Result.Invalid(Error.LOCAL); false -> Result.Valid(text) }
            host.substringAfterLast('.').all { it.isDigit() } -> Result.Invalid(Error.INVALID) // "127.1" / "2130706433" forms resolve to IPs
            else -> Result.Valid(text)
        }
    }

    /** null = malformed. */
    private fun localIpv4(host: String): Boolean? {
        val parts = host.split('.')
        if (parts.any { it.length > 1 && it.startsWith("0") }) return null // octal-looking
        val o = parts.map { it.toInt() }
        if (o.any { it > 255 }) return null
        return o[0] == 0 || o[0] == 10 || o[0] == 127 || o[0] >= 224 || (o[0] == 169 && o[1] == 254) ||
            (o[0] == 172 && o[1] in 16..31) || (o[0] == 192 && o[1] == 168) || (o[0] == 100 && o[1] in 64..127)
    }

    /** Literal only (contains ':'), so no DNS lookup happens. */
    private fun localIpv6(literal: String): Boolean = try {
        val a = InetAddress.getByName(literal)
        a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress ||
            (a.address.size == 16 && (a.address[0].toInt() and 0xFE) == 0xFC) ||
            (a.address.size == 4 && localIpv4(a.hostAddress.orEmpty()) != false)
    } catch (_: Exception) { true }

    /** Comparison key only: lowercase scheme/host, no default port, no fragment, no trailing slash. Never used as the stored URL. */
    fun normalize(url: String): String = try {
        val u = URI(url.trim())
        val port = u.port.takeIf { it != -1 && !(u.scheme.equals("https", true) && it == 443) }
        u.scheme.lowercase(Locale.ROOT) + "://" + u.host.lowercase(Locale.ROOT) + (port?.let { ":$it" } ?: "") +
            u.rawPath.orEmpty().trimEnd('/') + (u.rawQuery?.let { "?$it" } ?: "")
    } catch (_: Exception) { url.trim() }

    fun customId(url: String) = "custom-" + Integer.toHexString(normalize(url).hashCode())
}

/** Outcome of probing a user-supplied feed URL. */
internal sealed interface NewsProbe {
    data class Success(val url: String, val title: String) : NewsProbe
    data class Failure(val reason: Reason) : NewsProbe
    enum class Reason { INVALID, NOT_HTTPS, LOCAL, NOT_A_FEED, FETCH_FAILED }
}

/** One test fetch; follows at most one validated 301/302/307/308 hop and saves that final URL. */
internal suspend fun probeFeed(raw: String, now: Long, get: suspend (String) -> RawResponse): NewsProbe {
    fun fail(e: NewsFeedUrl.Error) = NewsProbe.Failure(when (e) {
        NewsFeedUrl.Error.INVALID -> NewsProbe.Reason.INVALID; NewsFeedUrl.Error.NOT_HTTPS -> NewsProbe.Reason.NOT_HTTPS; NewsFeedUrl.Error.LOCAL -> NewsProbe.Reason.LOCAL
    })
    var url = when (val v = NewsFeedUrl.validate(raw)) { is NewsFeedUrl.Result.Valid -> v.url; is NewsFeedUrl.Result.Invalid -> return fail(v.error) }
    var response = try { get(url) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { return NewsProbe.Failure(NewsProbe.Reason.FETCH_FAILED) }
    if (response.code in listOf(301, 302, 307, 308)) {
        val next = response.location?.let { loc -> runCatching { URI(url).resolve(loc.trim()).toString() }.getOrNull() }
            ?: return NewsProbe.Failure(NewsProbe.Reason.FETCH_FAILED)
        url = when (val v = NewsFeedUrl.validate(next)) { is NewsFeedUrl.Result.Valid -> v.url; is NewsFeedUrl.Result.Invalid -> return fail(v.error) }
        response = try { get(url) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { return NewsProbe.Failure(NewsProbe.Reason.FETCH_FAILED) }
    }
    val body = response.body.takeIf { response.code == 200 } ?: return NewsProbe.Failure(NewsProbe.Reason.FETCH_FAILED)
    val stub = NewsFeed("probe", "probe", url)
    if (NewsParser.parse(body, stub, now).isEmpty()) return NewsProbe.Failure(NewsProbe.Reason.NOT_A_FEED)
    return NewsProbe.Success(url, NewsParser.feedTitle(body) ?: URI(url).host)
}

/** Pure encoding of [NewsSelection] for `SharedPreferences` (unit-tested without Android). */
internal data class StoredNews(val regions: Set<String>, val topics: Set<String>, val enabled: Set<String>, val disabled: Set<String>, val custom: String)

internal fun NewsSelection.encode() = StoredNews(
    regions.map { it.name }.toSet(), topics.map { it.name }.toSet(), enabledIds, disabledIds,
    JSONArray().also { a -> custom.forEach { a.put(JSONObject().put("id", it.id).put("url", it.url).put("title", it.title)) } }.toString())

internal fun StoredNews.decode(catalog: List<NewsFeed> = NewsFeeds.ALL): NewsSelection {
    val ids = catalog.map { it.id }.toSet()
    val customFeeds = try {
        val a = JSONArray(custom)
        (0 until a.length()).mapNotNull { i ->
            runCatching {
                val o = a.getJSONObject(i)
                val url = o.getString("url")
                if (NewsFeedUrl.validate(url) !is NewsFeedUrl.Result.Valid) null else CustomFeed(o.getString("id"), url, o.getString("title"))
            }.getOrNull()
        }.take(MAX_CUSTOM_FEEDS)
    } catch (_: Exception) { emptyList() }
    return NewsSelection(
        regions.mapNotNull { n -> NewsRegion.entries.firstOrNull { it.name == n } }.toSet(),
        topics.mapNotNull { n -> NewsTopic.entries.firstOrNull { it.name == n } }.toSet(),
        enabled.filter { it in ids }.toSet(), disabled.filter { it in ids }.toSet(), customFeeds)
}

/** `news_sources` prefs, separate from `offline_assistant`. Read fresh on every use: Advanced and HOME are different activities. */
internal class NewsSourcesStore(private val prefs: SharedPreferences) {
    fun read(): NewsSelection {
        if (!prefs.contains("version")) return NewsSelection.DEFAULT
        return StoredNews(prefs.getStringSet("regions", emptySet()).orEmpty(), prefs.getStringSet("topics", emptySet()).orEmpty(),
            prefs.getStringSet("enabled_ids", emptySet()).orEmpty(), prefs.getStringSet("disabled_ids", emptySet()).orEmpty(),
            prefs.getString("custom", "[]").orEmpty()).decode()
    }

    fun write(selection: NewsSelection) {
        val s = selection.encode()
        prefs.edit().putInt("version", 1).putStringSet("regions", s.regions).putStringSet("topics", s.topics)
            .putStringSet("enabled_ids", s.enabled).putStringSet("disabled_ids", s.disabled).putString("custom", s.custom).apply()
    }

    fun reset() { prefs.edit().clear().apply() }
}
