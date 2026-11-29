package com.galaxyrio.gracelauncher.assistant

import org.junit.Assert.assertEquals
import org.junit.Test

class ComposerTrailingTest {
    @Test fun busyAlwaysShowsStopRegardlessOfSendSetting() {
        assertEquals(ComposerTrailing.STOP, composerTrailing(busy = true, showSend = true))
        assertEquals(ComposerTrailing.STOP, composerTrailing(busy = true, showSend = false))
    }

    @Test fun idleShowsSendOnlyWhenEnabled() {
        assertEquals(ComposerTrailing.SEND, composerTrailing(busy = false, showSend = true))
        assertEquals(ComposerTrailing.NONE, composerTrailing(busy = false, showSend = false))
    }
}
