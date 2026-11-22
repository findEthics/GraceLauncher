package com.galaxyrio.gracelauncher.assistant

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatShortcutsTest {
    @Test
    fun ctrlOAndCtrlIMapToShortcuts() {
        assertEquals(ChatShortcut.TOOLS, chatShortcut(KeyEvent.KEYCODE_O, ctrl = true, alt = false, meta = false))
        assertEquals(ChatShortcut.CLEAR_CHIPS, chatShortcut(KeyEvent.KEYCODE_I, ctrl = true, alt = false, meta = false))
    }

    @Test
    fun otherCombinationsPassThrough() {
        assertNull(chatShortcut(KeyEvent.KEYCODE_O, ctrl = false, alt = false, meta = false))
        assertNull(chatShortcut(KeyEvent.KEYCODE_O, ctrl = true, alt = true, meta = false))
        assertNull(chatShortcut(KeyEvent.KEYCODE_I, ctrl = true, alt = false, meta = true))
        assertNull(chatShortcut(KeyEvent.KEYCODE_P, ctrl = true, alt = false, meta = false))
    }

    @Test
    fun applyShortcutTogglesMenuAndClearsChipsKeepingDraft() {
        val chat = AssistantChatState()
        chat.draft = "hello"
        chat.source = ChatSource.WEB
        chat.applyShortcut(ChatShortcut.TOOLS)
        assertEquals(true, chat.toolsMenuOpen)
        chat.applyShortcut(ChatShortcut.TOOLS)
        assertEquals(false, chat.toolsMenuOpen)
        chat.applyShortcut(ChatShortcut.TOOLS)
        chat.applyShortcut(ChatShortcut.CLEAR_CHIPS)
        assertEquals(ChatSource.NONE, chat.source)
        assertNull(chat.memoryChip)
        assertEquals(false, chat.toolsMenuOpen)
        assertEquals("hello", chat.draft)
    }
}
