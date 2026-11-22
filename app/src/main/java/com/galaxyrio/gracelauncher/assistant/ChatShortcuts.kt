package com.galaxyrio.gracelauncher.assistant

import android.view.KeyEvent

internal enum class ChatShortcut { TOOLS, CLEAR_CHIPS }

/** Matches by physical key (never unicodeChar, which Ctrl alters); Shift/CapsLock are irrelevant. */
internal fun chatShortcut(keyCode: Int, ctrl: Boolean, alt: Boolean, meta: Boolean): ChatShortcut? =
    if (!ctrl || alt || meta) null else when (keyCode) {
        KeyEvent.KEYCODE_O -> ChatShortcut.TOOLS
        KeyEvent.KEYCODE_I -> ChatShortcut.CLEAR_CHIPS
        else -> null
    }
