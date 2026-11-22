package com.galaxyrio.gracelauncher.assistant

import java.util.Locale

private val NOTES_KEYWORDS = Regex("(?<![\\p{L}])(?:(?:to-do|todo|to do)s?|task|tasks|list|note|notes)(?![\\p{L}])|aufgabe|notiz|liste")

internal fun notesKeywordMatch(text: String): Boolean = NOTES_KEYWORDS.containsMatchIn(text.lowercase(Locale.ROOT))

internal fun notesTurnSource(source: ChatSource, available: Boolean, text: String, previous: String?): ChatSource =
    if (source == ChatSource.NONE && available && (notesKeywordMatch(text) || notesKeywordMatch(previous.orEmpty())))
        ChatSource.NOTES else source
