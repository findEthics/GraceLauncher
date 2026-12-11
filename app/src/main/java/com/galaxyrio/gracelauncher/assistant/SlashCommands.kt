package com.galaxyrio.gracelauncher.assistant

import java.util.Locale

/** Rows of the chat `/` popup, in display order. Aliases match but never get their own row. */
internal enum class SlashCommand(val token: String, val aliases: List<String>) {
    WEB("web", emptyList()), PHOTOS("photos", emptyList()), NEWS("news", emptyList()),
    WORLD_NEWS("world-news", emptyList()), USA_NEWS("usa-news", emptyList()), EU_NEWS("eu-news", emptyList()), INDIA_NEWS("india-news", emptyList()),
    WIKIPEDIA("wikipedia", listOf("wiki")), HEALTH("health", emptyList()),
    NOTES("notes-read", emptyList()), TODO("todo", emptyList()), NOTE("note", emptyList()),
    REMEMBER("remember", listOf("save")), RECALL("recall", emptyList()),
    FORGET("forget", listOf("delete")), PURGE("purge", listOf("erase")), HISTORY("history", emptyList()), CLEAR("clear", emptyList()),
}

private val TRIGGER = Regex("^/[A-Za-z-]*$")

/** Rows for the popup, or empty when it must be hidden (anything but a lone `/word` composer text). */
internal fun slashSuggestions(input: String, healthAvailable: Boolean, notesAvailable: Boolean = false): List<SlashCommand> {
    if (!TRIGGER.matches(input)) return emptyList()
    val prefix = input.drop(1).lowercase(Locale.ROOT)
    return SlashCommand.entries.filter { c ->
        (c != SlashCommand.NOTES || notesAvailable) && (c != SlashCommand.HEALTH || healthAvailable) && (listOf(c.token) + c.aliases).any { it.startsWith(prefix) }
    }.sortedBy { if (it.token == prefix || prefix in it.aliases) 0 else 1 }
}

internal fun isClearCommand(input: String): Boolean = input.trim().equals("/clear", ignoreCase = true)

private val SOURCE_PREFIX = Regex("^/(\\S+)\\s+(.*)$", RegexOption.DOT_MATCHES_ALL)

/** Leading source command + whitespace + rest → (source, rest); unavailable sources are rejected. */
internal fun parseSourcePrefix(input: String, healthAvailable: Boolean, notesAvailable: Boolean = false): Pair<ChatSource, String>? {
    val m = SOURCE_PREFIX.matchEntire(input.trimStart()) ?: return null
    val source = when (m.groupValues[1].lowercase(Locale.ROOT)) {
        "web" -> ChatSource.WEB
        "photos" -> ChatSource.PHOTOS
        "news" -> ChatSource.NEWS
        "wikipedia", "wiki" -> ChatSource.WIKIPEDIA
        "health" -> if (healthAvailable) ChatSource.HEALTH else return null
        "notes-read" -> if (notesAvailable) ChatSource.NOTES else return null
        else -> return null
    }
    return source to m.groupValues[2].trim()
}

/** Regional News aliases: the source each pins, and what [parseRegionalNews] recognizes. */
internal val SlashCommand.regionalSource: ChatSource? get() = when (this) {
    SlashCommand.WORLD_NEWS -> ChatSource.NEWS_WORLD; SlashCommand.USA_NEWS -> ChatSource.NEWS_USA
    SlashCommand.EU_NEWS -> ChatSource.NEWS_EU; SlashCommand.INDIA_NEWS -> ChatSource.NEWS_INDIA
    else -> null
}

private val REGIONAL_NEWS = Regex("^/(world-news|usa-news|eu-news|india-news)(?:\\s+(.*))?$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

/** A whole regional alias (case-insensitive, at end of input or before whitespace) → (source, rest); rest is the News question and may be blank. */
internal fun parseRegionalNews(input: String): Pair<ChatSource, String>? {
    val m = REGIONAL_NEWS.matchEntire(input.trimStart()) ?: return null
    val command = SlashCommand.entries.first { it.token == m.groupValues[1].lowercase(Locale.ROOT) }
    return command.regionalSource!! to m.groupValues[2].trim()
}
